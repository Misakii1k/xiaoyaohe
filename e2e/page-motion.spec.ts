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
  await expect(scanPage).toBeVisible();
  const forward = await waitForTransition(page, '/meds/create');
  expect(forward[0]?.end).toContain('-16%');
  expect(forward[1]?.start).toContain('100%');
  expect(forward[0]?.duration).toBe(forward[1]?.duration);
  await expect(page.getByPlaceholder('例如：阿司匹林肠溶片')).toBeVisible();

  const back = await waitForTransition(page, '/scan', true);
  expect(back[0]?.end).toContain('100%');
  expect(back[1]?.start).toContain('-16%');
  expect(back[0]?.duration).toBe(back[1]?.duration);
  await expect(page.locator('.tab-keepalive-subpage')).toHaveCount(1);
  await expect(scanPage).toBeFocused();
});

test('keeps the current page visible until the next one is ready, even with reduced motion', async ({ page }) => {
  await page.emulateMedia({ reducedMotion: 'reduce' });
  await page.goto('/#/scan');
  await expect(page.getByRole('heading', { level: 1, name: '分药' })).toBeVisible();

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
