import { expect, test } from '@playwright/test';
import { seedVisualFixtures } from './visual-fixtures';

test.use({ timezoneId: 'Asia/Hong_Kong' });

test('loads historical sorting records by date and shows the unit stored with the record', async ({ page }) => {
  await page.clock.setFixedTime(new Date('2026-11-29T13:15:00+08:00'));
  await seedVisualFixtures(page);
  await page.evaluate(async () => {
    const path = '/src/db/local.ts';
    const { logInventoryOperation } = await import(path);
    const dates = ['2026-11-29', '2026-11-28', '2026-11-25', '2026-10-28', '2026-09-25', '2026-07-29'];
    for (const [index, date] of dates.entries()) {
      await logInventoryOperation({
        medId: `sort-med-${index}`,
        medName: index === 5 ? '数月前分装的药品' : '维生素 D3 滴剂',
        action: 'deduct',
        previousRemaining: 7,
        newRemaining: 5.5,
        delta: -1.5,
        unit: '毫升',
        source: 'wizard',
        timestamp: new Date(`${date}T09:15:00`).getTime(),
        canUndo: false,
      });
    }
  });

  await page.goto('/#/scan');
  const history = page.getByRole('region', { name: '历史分药记录' });
  await expect(history.getByRole('heading', { name: '今天 · 2026-11-29' })).toBeVisible();
  await expect(history.getByRole('heading', { name: '昨天 · 2026-11-28' })).toBeVisible();
  await expect(history.getByText('1.5毫升')).toHaveCount(5);
  await expect(history.getByText('数月前分装的药品')).toHaveCount(0);
  await history.getByRole('button', { name: '查看更多分药记录' }).click();
  await expect(history.getByRole('heading', { name: '2026-07-29' })).toBeVisible();
  await expect(history.getByText('数月前分装的药品')).toBeVisible();
  await expect(history.getByRole('button', { name: '查看更多分药记录' })).toBeHidden();
});

test('keeps calendar selection in place and uses the selected date’s historical plan', async ({ page }) => {
  await page.clock.setFixedTime(new Date('2026-11-29T13:15:00+08:00'));
  await seedVisualFixtures(page);
  await page.evaluate(async () => {
    const path = '/src/db/local.ts';
    const { openMedboxDatabase } = await import(path);
    const db = await openMedboxDatabase();
    const revision = await db.get('scheduleRevisions', 'visual-revision-1');
    await db.put('scheduleRevisions', {
      ...revision,
      id: 'old-visual-revision-1',
      effectiveDate: '2026-11-27',
      createdAt: new Date('2026-11-27T08:00:00').getTime(),
      timeLocal: '09:40',
      doseQuantity: 0.5,
      doseUnit: '片',
    });
  });

  await page.goto('/#/history');
  await expect(page.getByRole('heading', { name: '用药日历' })).toBeVisible();
  const calendar = page.getByRole('region', { name: '按日期查看用药' });
  const previousDay = calendar.getByRole('button', { name: /^2026-11-28/ });
  await previousDay.click();
  await expect(previousDay).toBeFocused();
  await expect(previousDay).toHaveAttribute('aria-pressed', 'true');
  const records = page.getByRole('region', { name: /^11月28日/ });
  await expect(records.getByText('09:40', { exact: true })).toBeVisible();
  await expect(records.getByText('0.5片 · 餐后', { exact: true })).toBeVisible();
  await records.getByRole('button', { name: /^补卡/ }).click();
  await expect(records.getByText('已服', { exact: true })).toBeVisible();
  await expect(records.getByText(/^打卡 11月29日/)).toBeVisible();

  await records.getByRole('button', { name: /^撤销/ }).click();
  await expect(records.getByText('漏服', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: '今天', exact: true }).click();
  await expect(calendar.getByRole('button', { name: /^2026-11-29/ })).toHaveAttribute('aria-pressed', 'true');
  await calendar.getByRole('button', { name: '上一月' }).click();
  await expect(calendar.getByRole('heading', { name: '2026年10月' })).toBeVisible();
  await expect(page.getByText('该日暂无用药安排')).toBeVisible();
});
