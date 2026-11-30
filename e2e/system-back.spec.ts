import { expect, test, type Page } from '@playwright/test';

// Match the cancelable event dispatched by MainActivity after the IME closes.
async function pressSystemBack(page: Page): Promise<boolean> {
  return page.evaluate(() => !window.dispatchEvent(new Event('medbox:system-back', { cancelable: true })));
}

test('returns to the referring page, then Today, before yielding to Android', async ({ page }) => {
  await page.goto('/#/settings');
  await page.getByRole('button', { name: /打卡记录/ }).click();
  await expect(page).toHaveURL(/#\/history$/);
  await expect(page.getByRole('heading', { level: 1, name: '用药日历' })).toBeVisible();

  expect(await pressSystemBack(page)).toBe(true);
  await expect(page).toHaveURL(/#\/settings$/);
  await expect(page.getByRole('heading', { level: 1, name: '我的' })).toBeVisible();

  expect(await pressSystemBack(page)).toBe(true);
  await expect(page).toHaveURL(/#\/today$/);
  expect(await pressSystemBack(page)).toBe(false);
});

test('returns to the local parent when opening a history deep link directly', async ({ page }) => {
  await page.goto('/#/history');
  await expect(page.getByRole('heading', { level: 1, name: '用药日历' })).toBeVisible();

  expect(await pressSystemBack(page)).toBe(true);
  await expect(page).toHaveURL(/#\/settings$/);
});

test('returns from a medication link to the canonical version of a legacy route', async ({ page }) => {
  await page.goto('/#/medications');
  const medicationPage = page.getByRole('heading', { level: 1, name: '药品' });
  await expect(medicationPage).toBeVisible({ timeout: 15_000 });
  await expect(page).toHaveURL(/#\/meds$/);
  await page.evaluate(() => { location.hash = '#/meds/create'; });
  await expect(page.getByPlaceholder('例如：阿司匹林肠溶片')).toBeVisible();

  expect(await pressSystemBack(page)).toBe(true);
  await expect(page).toHaveURL(/#\/meds$/);
  await expect(medicationPage).toBeVisible();
});

test('dismisses the assistant menu before the assistant itself', async ({ page }) => {
  await page.goto('/#/today');
  await page.getByRole('button', { name: '打开 AI 助手' }).click();
  const assistant = page.getByRole('dialog', { name: '小助手', exact: true });
  await expect(assistant).toBeVisible();
  await assistant.getByRole('button', { name: '更多操作' }).click();
  const menu = page.getByRole('dialog', { name: '小助手更多操作' });
  await expect(menu).toBeVisible();

  expect(await pressSystemBack(page)).toBe(true);
  await expect(menu).toBeHidden();
  await expect(assistant).toBeVisible();

  expect(await pressSystemBack(page)).toBe(true);
  await expect(assistant).toBeHidden();
  await expect(page).toHaveURL(/#\/today$/);
});

test('returns to the previous medication step with the draft in place', async ({ page }) => {
  await page.goto('/#/meds/create');
  const name = page.getByPlaceholder('例如：阿司匹林肠溶片');
  await name.fill('测试药片');
  await page.getByRole('button', { name: '下一步' }).click();
  await expect(name).toBeHidden();

  expect(await pressSystemBack(page)).toBe(true);
  await expect(name).toBeVisible();
  await expect(name).toHaveValue('测试药片');
  await expect(page).toHaveURL(/#\/meds\/create$/);

  expect(await pressSystemBack(page)).toBe(true);
  await expect(page).toHaveURL(/#\/meds$/);
});

test('closes the camera, then returns to the Scan home, then Today', async ({ page }) => {
  await page.addInitScript(() => {
    Object.defineProperty(navigator, 'mediaDevices', {
      configurable: true,
      value: { getUserMedia: async () => new MediaStream() },
    });
    Object.defineProperty(HTMLMediaElement.prototype, 'play', {
      configurable: true,
      value: async () => undefined,
    });
  });
  await page.goto('/#/scan');
  const shortcut = page.locator('.scan-quick-card', { hasText: '快速数药片' });
  await shortcut.click();
  await expect(page.locator('.camera-capture-card')).toBeVisible();

  expect(await pressSystemBack(page)).toBe(true);
  await expect(page.getByRole('button', { name: '打开相机' })).toBeVisible();
  await expect(page).toHaveURL(/#\/scan$/);

  expect(await pressSystemBack(page)).toBe(true);
  await expect(shortcut).toBeVisible();
  await expect(page).toHaveURL(/#\/scan$/);

  expect(await pressSystemBack(page)).toBe(true);
  await expect(page).toHaveURL(/#\/today$/);
});
