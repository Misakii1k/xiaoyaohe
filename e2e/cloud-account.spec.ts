import { test, expect } from '@playwright/test';

test('云账号入口、邀请注册和恢复码适配窄屏', async ({ page }) => {
  await page.goto('/#/settings');
  await page.getByTestId('settings-entry-cloud').click();
  await page.getByRole('button', { name: '邀请注册' }).click();
  await expect(page.getByPlaceholder('邀请码')).toBeVisible();
  await expect(page.getByRole('button', { name: '复制恢复码' })).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  await page.getByRole('button', { name: '返回登录' }).click();
  await page.getByRole('button', { name: '忘记密码' }).click();
  await expect(page.getByPlaceholder('恢复码')).toBeVisible();
});
