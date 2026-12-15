import { test, expect } from '@playwright/test';
import { API } from '../src/cloud/api';

test('云账号入口、邮箱验证两步注册与找回密码适配窄屏', async ({ page }) => {
  await page.route(API + '/auth/policy', async route => {
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ registerEnabled: true, emailVerify: true, inviteRequired: false }),
    });
  });
  await page.route(API + '/auth/send-code', async route => {
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ ok: true, cooldown: 60, expiresIn: 600 }),
    });
  });

  await page.goto('/#/settings');
  await expect(page.getByTestId('settings-entry-cloud')).toContainText('未登录', { timeout: 15_000 });
  await page.getByTestId('settings-entry-cloud').click();

  // 登录态切换为「注册」标签，默认走邮箱验证且无邀请码输入框
  const modeGroup = page.getByRole('group', { name: '账号登录或注册' });
  await modeGroup.getByRole('button', { name: '注册', exact: true }).click();
  await expect(page.getByPlaceholder('请输入常用邮箱')).toBeVisible();
  await expect(page.getByPlaceholder('6 位数字验证码')).toBeVisible();
  await expect(page.getByPlaceholder('请输入注册邀请码或家庭邀请码')).toHaveCount(0);
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);

  // 发送验证码并走两步注册展示恢复码
  await page.getByPlaceholder('请输入常用邮箱').fill('test-user@example.com');
  await page.getByRole('button', { name: '发送验证码', exact: true }).click();
  await expect(page.getByRole('button', { name: /^\d+s 后重发$/ })).toBeVisible();
  await page.getByPlaceholder('6 位数字验证码').fill('123456');
  await page.getByPlaceholder('至少 10 位字符').fill('local-test-only-123');
  await page.getByPlaceholder('请再次输入密码').fill('local-test-only-123');
  await page.getByRole('button', { name: '下一步，生成恢复码', exact: true }).click();
  await expect(page.getByTestId('cloud-recovery-code')).toBeVisible();
  await expect(page.getByRole('button', { name: '复制恢复码', exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: '完成注册', exact: true })).toBeDisabled();
  await page.getByRole('checkbox', { name: '我已将这串恢复码单独保存到安全位置' }).check();
  await expect(page.getByRole('button', { name: '完成注册', exact: true })).toBeEnabled();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);

  // 切回登录并验证「忘记密码」抽屉
  await modeGroup.getByRole('button', { name: '登录', exact: true }).click();
  await page.getByRole('button', { name: '忘记密码', exact: true }).click();
  await expect(page.getByPlaceholder('粘贴注册时保存的恢复码')).toBeVisible();
});
