import { expect, test } from '@playwright/test';
import { seedVisualFixtures } from './visual-fixtures';

test('平板旋转后主导航、二级页和底部操作对齐', async ({ page }) => {
  test.setTimeout(60000);
  await page.emulateMedia({ reducedMotion: 'reduce' });
  await seedVisualFixtures(page);
  for (const [route, selector, hasRail] of [
    ['today', '.today-page', true],
    ['meds', '.medication-list-page', true],
    ['meds/inventory', '.inventory-page', true],
    ['meds/new', '.medication-batch-page', true],
    ['meds/create', '.medication-edit-page', false],
    ['history', '.history-page', true],
    ['scan', '.scan-workbench', true],
    ['settings', '.profile-page', true],
    ['settings/ai', '.settings-model-section', false],
    ['settings/ai/image-gen', '.settings-subpage', false],
    ['settings/sync', '.settings-subpage', false],
  ] as const) {
    await page.goto('/#/' + route);
    await expect(page.locator(selector).first()).toBeVisible();
    const shell = page.locator('.app-shell:visible').last();
    for (const [width, height] of [[768, 1024], [1024, 768], [1200, 800], [1280, 800]]) {
      await page.setViewportSize({ width, height });
      await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))));
      const metrics = await shell.evaluate(root => {
        const main = root.querySelector<HTMLElement>('.app-main')!;
        const rail = root.querySelector('.app-navigation')?.getBoundingClientRect();
        const rect = main.getBoundingClientRect();
        const dock = root.querySelector('.action-dock')?.getBoundingClientRect();
        return {
          overflow: main.scrollWidth - main.clientWidth,
          rail: rail?.width ?? 0,
          offset: rect.left + rect.right - (rail?.right ?? 0) - innerWidth,
          overlap: rect.bottom - (dock?.top ?? innerHeight),
        };
      });
      const label = route + ' ' + width;
      expect(metrics.overflow, label).toBeLessThanOrEqual(1);
      expect(metrics.rail > 0, label).toBe(hasRail);
      expect(Math.abs(metrics.offset), label).toBeLessThanOrEqual(1);
      expect(metrics.overlap, label).toBeLessThanOrEqual(1);
    }
  }
});

test('重开家庭同步偏好后记住增减的项目和手输间隔', async ({ page }) => {
  await page.goto('/#/settings/sync');
  const open = () => page.getByText('同步偏好设置', { exact: true }).first().click();
  await open();
  const extras = page.locator('.lan-sync-extras input');
  const minutes = page.getByRole('spinbutton', { name: '自动同步间隔' });
  await expect(minutes).toHaveValue('10');
  const checked = () => extras.evaluateAll(nodes => nodes.map(n => (n as HTMLInputElement).checked));
  expect(await checked()).toEqual([false, true, false, false]);
  for (const box of await extras.all()) await box.click();
  await minutes.fill('3');
  await page.getByRole('button', { name: '完成', exact: true }).click();
  await page.reload();
  await open();
  await expect(minutes).toHaveValue('3');
  expect(await checked()).toEqual([true, false, true, true]);
  await minutes.fill('0');
  await minutes.blur();
  await expect(minutes).toHaveValue('1');
});
