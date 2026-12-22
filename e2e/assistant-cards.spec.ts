import { expect, test } from '@playwright/test';

/**
 * 小助手面板的首次冷启动预算。
 */
const PANEL_BOOT_TIMEOUT = 25_000;

test('renders assistant card variants, tool trace and code copy without overflowing narrow panels', async ({ page }, testInfo) => {
  await page.goto('/?assistant-preview=1#/settings');
  const panel = page.locator('.ai-panel');
  await expect(page.locator('.ai-root.is-open .ai-panel')).toBeVisible({ timeout: PANEL_BOOT_TIMEOUT });
  await expect(panel).toHaveClass(/is-fullscreen/);
  await expect(panel.locator('.ai-trace')).toBeVisible();
  await expect(panel.locator('.ai-code-copy-btn')).toBeVisible();
  await expect(panel.locator('.ai-content-card.is-medication')).toBeVisible();
  await expect(panel.locator('.ai-content-card.is-medication .ai-card-item')).toHaveCount(3);
  await expect(panel.locator('.ai-content-card.is-inventory')).toBeVisible();
  await expect(panel.locator('.ai-content-card.is-stats')).toBeVisible();
  await expect(panel.locator('.ai-content-card.is-search')).toBeVisible();
  const sourceLinkTargets = await panel.locator('.ai-content-card.is-search > .ai-markdown a').evaluateAll((links) =>
    links.map((link) => {
      const rect = link.getBoundingClientRect();
      const target = getComputedStyle(link, '::after');
      return rect.height + Math.abs(parseFloat(target.insetBlockStart)) + Math.abs(parseFloat(target.insetBlockEnd));
    }),
  );
  expect(sourceLinkTargets.length).toBeGreaterThan(0);
  expect(sourceLinkTargets.every((height) => height >= 47.5)).toBe(true);
  await expect(panel.locator('.ai-bubble .ai-content-card')).toHaveCount(0);

  const layout = await page.evaluate(() => {
    const panelBox = document.querySelector<HTMLElement>('.ai-panel')!.getBoundingClientRect();
    const cards = [...document.querySelectorAll<HTMLElement>('.ai-content-card')].map((card) => {
      const box = card.getBoundingClientRect();
      return { right: box.right, width: box.width, height: box.height };
    });
    return {
      bodyWidth: document.body.scrollWidth,
      viewportWidth: window.innerWidth,
      panelRight: panelBox.right,
      cards,
    };
  });

  expect(layout.bodyWidth).toBeLessThanOrEqual(layout.viewportWidth);
  expect(layout.cards.length).toBeGreaterThanOrEqual(4);
  expect(layout.cards.every((card) => card.right <= layout.panelRight + 1)).toBe(true);
  expect(layout.cards.every((card) => card.width > 0 && card.height > 0)).toBe(true);
  await testInfo.attach(`${testInfo.project.name}-assistant-cards`, {
    body: await page.screenshot({ fullPage: false }),
    contentType: 'image/png',
  });
});

test('focuses the composer on the opening click and keeps it above an overlay keyboard in pure full-screen mode', async ({ page }) => {
  await page.goto('/#/today');
  const opener = page.locator('.today-ai-btn');
  await opener.evaluate((button) => {
    button.addEventListener('click', () => {
      button.dataset.focusedOnClick = String(document.activeElement?.classList.contains('ai-input'));
    }, { once: true });
  });
  await opener.click();
  const panel = page.locator('.ai-panel');
  const input = panel.locator('.ai-input');
  await expect(panel).toHaveClass(/is-fullscreen/);
  await expect(opener).toHaveAttribute('data-focused-on-click', 'true');
  await expect(input).toBeFocused();
  await input.fill('过一会儿继续');

  await page.evaluate(() => {
    const visualViewport = window.visualViewport!;
    Object.defineProperty(visualViewport, 'height', {
      configurable: true,
      get: () => window.innerHeight - 240,
    });
    visualViewport.dispatchEvent(new Event('resize'));
  });
  await expect(page.locator('.ai-root')).toHaveClass(/is-keyboard/);
  await expect.poll(() => input.evaluate((el) =>
    el.getBoundingClientRect().bottom <= window.innerHeight - 240,
  )).toBe(true);

  await panel.getByRole('button', { name: '收起小助手' }).click();
  await expect(opener).toBeFocused();
  await opener.click();
  await expect(input).toHaveValue('过一会儿继续');
});

test('keeps the full-screen assistant inside injected system safe areas', async ({ page }) => {
  await page.goto('/?assistant-preview=1#/settings');
  await expect(page.locator('.ai-root.is-open .ai-panel')).toBeVisible({ timeout: PANEL_BOOT_TIMEOUT });
  await page.evaluate(() => {
    document.documentElement.style.setProperty('--safe-area-inset-top', '32px');
    document.documentElement.style.setProperty('--safe-area-inset-right', '24px');
    document.documentElement.style.setProperty('--safe-area-inset-left', '20px');
  });

  const panel = page.locator('.ai-panel');
  const header = panel.locator('.ai-panel-header');
  await expect(panel).toHaveClass(/is-fullscreen/);

  const layout = await header.evaluate((element) => {
    const box = element.getBoundingClientRect();
    const style = getComputedStyle(element);
    return {
      top: box.top,
      left: box.left,
      right: box.right,
      paddingTop: Number.parseFloat(style.paddingTop),
      paddingLeft: Number.parseFloat(style.paddingLeft),
      paddingRight: Number.parseFloat(style.paddingRight),
      viewportWidth: window.innerWidth,
      bodyWidth: document.body.scrollWidth,
    };
  });

  expect(layout.top).toBe(0);
  expect(layout.paddingTop).toBeGreaterThanOrEqual(32);
  expect(layout.paddingLeft).toBeGreaterThanOrEqual(20);
  expect(layout.paddingRight).toBeGreaterThanOrEqual(24);
  expect(layout.left).toBe(0);
  expect(layout.right).toBe(layout.viewportWidth);
  expect(layout.bodyWidth).toBeLessThanOrEqual(layout.viewportWidth);
});

test('places the unified AI assistant pill at the top-right across all primary tabs and AI settings, and shows dynamic welcome + history sheet', async ({ page }) => {
  const routes: Array<{ hash: string; heading: RegExp }> = [
    { hash: '/#/today', heading: /(早上好|中午好|下午好|晚上好)/ },
    { hash: '/#/meds', heading: /^药品$/ },
    { hash: '/#/scan', heading: /^分药$/ },
    { hash: '/#/meds/inventory', heading: /^库存$/ },
    { hash: '/#/settings', heading: /^我的$/ },
    { hash: '/#/settings/ai', heading: /^AI 助手$/ },
  ];
  for (const { hash, heading } of routes) {
    await page.goto(hash);
    const activeHeading = page.getByRole('heading', { level: 1, name: heading });
    await expect(activeHeading, `页面标题应在 ${hash} 可见`).toBeVisible({ timeout: 10_000 });
    const activeTopbar = page.locator('.topbar', { has: activeHeading }).first();
    const aiPill = activeTopbar.locator('.topbar-ai-pill');
    await expect(aiPill, `AI 助手按钮应在 ${hash} 顶栏可见`).toBeVisible({ timeout: 10_000 });
    // 等待子页推入转场动画落定后再测量真实落定坐标
    await expect.poll(() => page.evaluate(() =>
      document.getAnimations().every((anim) => anim.playState !== 'running'),
    ), { timeout: 5_000 }).toBe(true);

    const metrics = await activeTopbar.evaluate((topbar) => {
      const pill = topbar.querySelector<HTMLElement>('.topbar-ai-pill');
      if (!pill) return null;
      const pillRect = pill.getBoundingClientRect();
      const topbarRect = topbar.getBoundingClientRect();
      const siblingButtons = [...topbar.querySelectorAll<HTMLElement>('button')]
        .filter((el) => el.offsetParent !== null);
      const maxRight = Math.max(...siblingButtons.map((b) => b.getBoundingClientRect().right));
      return {
        pillRight: pillRect.right,
        pillTop: pillRect.top,
        pillHeight: pillRect.height,
        maxRight,
        topbarRight: topbarRect.right,
        viewportWidth: window.innerWidth,
        bodyWidth: document.body.scrollWidth,
        launcherCount: document.querySelectorAll('.ai-launcher').length,
      };
    });

    expect(metrics).not.toBeNull();
    // AI 助手必须是顶栏中最靠右的按钮，且无横向溢出、无旧悬浮球
    expect(metrics!.pillRight).toBeGreaterThanOrEqual(metrics!.maxRight - 1);
    expect(metrics!.pillRight).toBeLessThanOrEqual(metrics!.viewportWidth + 1);
    expect(metrics!.pillHeight).toBeGreaterThanOrEqual(48);
    expect(metrics!.bodyWidth).toBeLessThanOrEqual(metrics!.viewportWidth);
    expect(metrics!.launcherCount).toBe(0);
  }

  // 在 AI 设置页点右上角 AI 助手，校验动态欢迎页 2×2 引导卡与历史会话抽屉
  const aiSettingsHeading = page.getByRole('heading', { level: 1, name: /^AI 助手$/ });
  const aiSettingsPill = page.locator('.topbar', { has: aiSettingsHeading }).first().locator('.topbar-ai-pill');
  await aiSettingsPill.click();
  const panel = page.locator('.ai-panel');
  await expect(panel).toBeVisible();
  await expect(panel.locator('.ai-guide-card')).toHaveCount(4);

  await panel.getByRole('button', { name: '历史对话' }).click();
  const historyDialog = page.getByRole('dialog', { name: '历史对话' });
  await expect(historyDialog).toBeVisible();
  await historyDialog.getByRole('button', { name: '新建对话' }).click();
  await expect(historyDialog).toBeHidden();
});
