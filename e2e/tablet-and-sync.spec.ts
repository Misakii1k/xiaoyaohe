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

test('横屏分药同时展示药盒、四个时段和确认按钮', async ({ page }) => {
  await page.emulateMedia({ reducedMotion: 'reduce' });
  await seedVisualFixtures(page);
  await page.goto('/#/scan');
  await page.locator('.scan-hero-card.blue').click();
  const rangeDialog = page.getByRole('dialog', { name: '选择分药范围' });
  await expect(rangeDialog).toBeVisible();
  await rangeDialog.locator('.sort-range-preset-btn', { hasText: '今天' }).click();
  const dialog = page.getByRole('dialog', { name: '按顺序分药' });
  await expect(dialog.locator('.med-wizard-slot')).toHaveCount(4);
  for (const [width, height] of [[768, 500], [960, 600], [1024, 768], [1280, 800]]) {
    await page.setViewportSize({ width, height });
    await page.evaluate(care => { document.documentElement.dataset.care = care; }, height >= 600 ? 'on' : 'off');
    // 旋转时浏览器会分帧刷新动态视口和安全区，检查落定后的实际几何尺寸。
    await expect(async () => {
      const layout = await dialog.evaluate(root => {
        const rect = (selector: string) => root.querySelector(selector)!.getBoundingClientRect();
        const stage = root.querySelector('.med-wizard-stage')!;
        return {
          horizontalGap: rect('.med-wizard-slots').left - rect('.med-wizard-photo').right,
          outside: rect('.med-wizard-actions').bottom - innerHeight,
          overflow: Math.max(stage.scrollHeight - stage.clientHeight, stage.scrollWidth - stage.clientWidth),
        };
      });
      expect(layout.horizontalGap, String(width)).toBeGreaterThan(0);
      expect(layout.outside, String(width)).toBeLessThan(0);
      expect(layout.overflow, String(width)).toBeLessThanOrEqual(1);
    }).toPass({ timeout: 1500, intervals: [50, 100, 200] });
  }
  await dialog.locator('.med-wizard-actions button').last().click();
  await expect(dialog.locator('.med-wizard-summary')).toBeVisible();
  await expect(dialog.getByRole('button', { name: '完成', exact: true })).toBeInViewport();
});
