import { expect, test, type Page } from '@playwright/test';

async function waitForTransition(page: Page, destination: string, back = false) {
  return page.evaluate(({ destination, back }) => {
    return new Promise<Array<{ start: string; end: string; duration: number | string | null }>>((resolve) => {
      const observer = new MutationObserver(() => {
        const incoming = document.querySelector<HTMLElement>(`[data-route-path="${destination}"][data-motion-layer]`);
        const outgoing = document.querySelector<HTMLElement>(`[data-motion-layer][aria-hidden="true"]`);
        if (!incoming || !outgoing) return;
        observer.disconnect();
        resolve([outgoing, incoming].map((surface) => {
          const effect = surface.getAnimations()[0]?.effect as KeyframeEffect;
          const frames = effect.getKeyframes();
          return {
            start: String(frames[0]?.transform),
            end: String(frames.at(-1)?.transform),
            duration: effect.getTiming().duration,
          };
        }));
      });
      observer.observe(document.getElementById('app')!, { subtree: true, attributes: true });
      if (back) history.back();
      else location.hash = destination;
    });
  }, { destination, back });
}

test('moves both pages forward and reverses the transition on back', async ({ page }) => {
  await page.goto('/#/scan');
  const scanPage = page.getByRole('heading', { level: 1, name: '分药' });
  await expect(scanPage).toBeVisible({ timeout: 20_000 });
  const wide = await page.evaluate(() => matchMedia('(min-width: 768px) and (min-height: 600px)').matches);
  const rearOffset = wide ? '-12px' : '-16%';
  const frontOffset = wide ? '36px' : '100%';
  const forward = await waitForTransition(page, '/meds/create');
  expect(forward[0]?.end).toContain(rearOffset);
  expect(forward[1]?.start).toContain(frontOffset);
  expect(forward[0]?.duration).toBe(forward[1]?.duration);
  await expect(page.getByPlaceholder('例如：阿司匹林肠溶片')).toBeVisible();

  const back = await waitForTransition(page, '/scan', true);
  expect(back[0]?.end).toContain(frontOffset);
  expect(back[1]?.start).toContain(rearOffset);
  expect(back[0]?.duration).toBe(back[1]?.duration);
  expect(Number(back[0]?.duration)).toBeLessThan(Number(forward[0]?.duration));
  await expect(page.locator('.tab-keepalive-subpage')).toHaveCount(1);
  await expect(scanPage).toBeFocused();
});

test('keeps the current page visible until the next one is ready, even with reduced motion', async ({ page }) => {
  await page.emulateMedia({ reducedMotion: 'reduce' });
  await page.goto('/#/scan');
  await expect(page.getByRole('heading', { level: 1, name: '分药' })).toBeVisible({ timeout: 20_000 });

  let releaseEditModule!: () => void;
  const editModuleGate = new Promise<void>((resolve) => { releaseEditModule = resolve; });
  await page.route('**/src/pages/MedEdit.ts*', async (request) => {
    await editModuleGate;
    await request.continue();
  });
  await page.evaluate(() => { location.hash = '/meds/create'; });

  const staged = page.locator('[data-route-staged]');
  await expect(staged).toHaveCount(1);
  await expect(staged).toHaveCSS('opacity', '0');
  await expect(page.locator('[data-route-path="/scan"]')).toHaveCSS('opacity', '1');
  await page.evaluate(() => { location.hash = '/history'; });
  await expect(page.getByRole('heading', { name: '用药日历' })).toBeVisible();

  const editModuleResponse = page.waitForResponse('**/src/pages/MedEdit.ts*');
  releaseEditModule();
  await editModuleResponse;
  await expect(staged).toHaveCount(0);
  await expect(page.getByPlaceholder('例如：阿司匹林肠溶片')).toHaveCount(0);
  await expect(page.locator('[data-motion-layer]')).toHaveCount(0);
});

test('a cancelled first tab load cannot bring a stale surface back', async ({ page }) => {
  await page.emulateMedia({ reducedMotion: 'reduce' });
  await page.goto('/#/today');
  await expect(page.locator('.today-page')).toBeVisible();
  let resume!: () => void;
  const gate = new Promise<void>(resolve => { resume = resolve; });
  await page.route('**/src/pages/MedHistory.ts*', async route => {
    await gate;
    await route.continue();
  });
  await page.evaluate(() => { location.hash = '/history'; });
  const staged = page.locator('[data-route-staged]');
  await expect(staged).toHaveCount(1);
  await expect(page.locator('.today-page')).toBeVisible();
  await page.evaluate(() => { location.hash = '/settings'; });
  await expect(page.locator('.profile-page')).toBeVisible();
  const loaded = page.waitForResponse('**/src/pages/MedHistory.ts*');
  resume();
  await loaded;
  await expect(staged).toHaveCount(0);
  await expect(page.locator('.app-shell:visible')).toHaveCount(1);
  await expect(page.locator('.profile-page')).toBeVisible();
  await page.evaluate(() => { location.hash = '/history'; });
  await expect(page.locator('.history-page')).toBeVisible();
  await expect(page.locator('.app-shell:visible')).toHaveCount(1);
});
