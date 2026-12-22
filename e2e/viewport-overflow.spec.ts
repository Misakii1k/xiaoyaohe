import { expect, test, type Page } from '@playwright/test';
import { seedVisualFixtures } from './visual-fixtures';

/**
 * 移动端视口守卫：B 方案验收清单「移动端」三项的常态化回归防护。
 *
 * 覆盖 320x700 / 390x844 / 430x932 三个视口：
 *   1. 无水平滚动（页面级）
 *   2. 药品名 / 时段标签 / 状态胶囊不发生中文竖排折行
 *   3. 主 CTA 触控高度 >= 48px（var(--tap)）
 *
 * 视口在文件内用 test.use 覆盖，因此不会改动 playwright.config.ts 的既有 project，
 * 也不会让其他 spec 多跑额外视口。
 */

const VIEWPORTS: Array<{ name: string; width: number; height: number }> = [
  { name: '320x700', width: 320, height: 700 },
  { name: '390x844', width: 390, height: 844 },
  { name: '430x932', width: 430, height: 932 },
];

const ROUTES: Array<{ name: string; path: string; needsSeed: boolean }> = [
  { name: '今日', path: '/#/today', needsSeed: true },
  { name: '药品', path: '/#/meds', needsSeed: true },
];

async function openPage(page: Page, path: string, needsSeed: boolean): Promise<void> {
  if (needsSeed) await seedVisualFixtures(page);
  await page.goto(path);
  await page.waitForTimeout(900);
}

test('primary routes keep visible interactive controls at least 48px in both themes', async ({ page }) => {
  await seedVisualFixtures(page);
  const routes = ['/today', '/meds', '/scan', '/inventory', '/history', '/settings', '/settings/appearance', '/settings/reminders', '/settings/ai', '/settings/sync'];
  const failures: string[] = [];

  for (const theme of ['light', 'dark']) {
    for (const route of routes) {
      await page.goto(`/#${route}`);
      await page.waitForTimeout(250);
      await page.evaluate((value) => { document.documentElement.dataset.theme = value; }, theme);
      const undersized = await page.evaluate(() => {
        const result: string[] = [];
        const nodes = document.querySelectorAll<HTMLElement>('button:not([hidden]), [role="button"]:not([hidden]), summary:not([hidden])');
        for (const node of nodes) {
          const style = getComputedStyle(node);
          if (style.display === 'none' || style.visibility === 'hidden' || !node.getClientRects().length) continue;
          const rect = node.getBoundingClientRect();
          if (rect.width < 47.5 || rect.height < 47.5) result.push(`${node.className || node.tagName} ${rect.width.toFixed(1)}x${rect.height.toFixed(1)}`);
        }
        return result;
      });
      failures.push(...undersized.map((item) => `${theme} ${route}: ${item}`));
    }
  }

  expect(failures, failures.join('\n')).toEqual([]);
});

for (const vp of VIEWPORTS) {
  test.describe(`viewport ${vp.name}`, () => {
    test.use({ viewport: { width: vp.width, height: vp.height } });

    for (const route of ROUTES) {
      test(`${route.name}页 无横向溢出`, async ({ page }: { page: Page }) => {
        const errors: string[] = [];
        page.on('pageerror', (e: Error) => errors.push(String(e)));
        await openPage(page, route.path, route.needsSeed);

        const m = await page.evaluate(() => ({
          docScroll: document.documentElement.scrollWidth,
          docClient: document.documentElement.clientWidth,
          bodyScroll: document.body.scrollWidth,
          bodyClient: document.body.clientWidth,
        }));

        expect(m.docScroll, `html scrollWidth(${m.docScroll}) > clientWidth(${m.docClient})`).toBeLessThanOrEqual(m.docClient);
        expect(m.bodyScroll, `body scrollWidth(${m.bodyScroll}) > clientWidth(${m.bodyClient})`).toBeLessThanOrEqual(m.bodyClient);
        expect(errors, `未处理异常: ${errors.join(' | ')}`).toHaveLength(0);
      });
    }

    test('药品页 无中文竖排折行', async ({ page }: { page: Page }) => {
      await openPage(page, '/#/meds', true);

      const offenders = await page.evaluate(() => {
        const sels = ['.med-item-name', '.tag', '.med-stock-pill', '.med-item-spec'];
        const bad: string[] = [];
        for (const sel of sels) {
          for (const el of Array.from(document.querySelectorAll(sel))) {
            const node = el as HTMLElement;
            const cs = getComputedStyle(node);
            if (cs.display === 'none' || cs.visibility === 'hidden') continue;
            const lh = parseFloat(cs.lineHeight) || parseFloat(cs.fontSize);
            const lines = Math.round(node.scrollHeight / lh);
            // 竖排折行的特征：多行，且单行宽度接近一个字宽（元素很窄）
            const isNarrow = node.clientWidth > 0 && node.clientWidth < parseFloat(cs.fontSize) * 1.6;
            if (lines > 1 && isNarrow && cs.whiteSpace !== 'nowrap') {
              bad.push(`${sel} w=${node.clientWidth} lines=${lines} fs=${cs.fontSize}`);
            }
          }
        }
        return bad;
      });

      expect(offenders, `疑似竖排折行: ${offenders.join('; ')}`).toHaveLength(0);
    });

    test('今日页可见按钮触控高度 >= 48px', async ({ page }: { page: Page }) => {
      await openPage(page, '/#/today', true);

      const small = await page.evaluate(() => {
        const bad: string[] = [];
        const controls = document.querySelectorAll<HTMLElement>('button:not([hidden]), [role="button"]:not([hidden]), summary:not([hidden])');
        for (const node of controls) {
          const cs = getComputedStyle(node);
          if (cs.display === 'none' || cs.visibility === 'hidden') continue;
          const rect = node.getBoundingClientRect();
          if (rect.width < 47.5 || rect.height < 47.5) {
            bad.push(`${node.className || node.tagName} ${rect.width.toFixed(1)}x${rect.height.toFixed(1)}`);
          }
        }
        return bad;
      });

      expect(small, `触控高度不足 48px: ${small.join('; ')}`).toHaveLength(0);
    });
  });
}

test.describe('关怀大字模式与分药播报交互回归', () => {
  for (const vp of VIEWPORTS.slice(0, 2)) {
    test.describe(`care-mode ${vp.name}`, () => {
      test.use({ viewport: { width: vp.width, height: vp.height } });

      test('开启关怀大字后，我的/今日/药品/库存/分药弹窗均无横向溢出且布局适配到位', async ({ page }: { page: Page }) => {
        const errors: string[] = [];
        page.on('pageerror', (e: Error) => errors.push(String(e)));

        await seedVisualFixtures(page);

        // 1. 进入设置页 -> 外观与播报二级页，开启关怀大字模式 & 检查语音播报控件同页直出
        await page.goto('/#/settings');
        await page.waitForTimeout(600);
        await page.getByRole('button', { name: /外观与播报/ }).click();
        await expect(page).toHaveURL(/#\/settings\/appearance$/);
        const careSwitch = page.getByRole('switch', { name: '开启关怀大字模式' });
        await expect(careSwitch).toBeVisible();
        await careSwitch.click();

        await expect.poll(() =>
          page.evaluate(() => document.documentElement.dataset.care),
        ).toBe('on');

        await expect(page.getByRole('switch', { name: '分药时自动语音播报' })).toBeVisible();
        await expect(page.getByRole('button', { name: '试听示例' })).toBeVisible();

        // 2. 今日页（重载验证冷启动恢复 data-care 且加载预置药品）：无横向溢出 + 52px 触控基线 + 药名 20px 加大
        await page.goto('/#/today');
        await page.reload();
        await page.waitForTimeout(800);
        await expect.poll(() =>
          page.evaluate(() => document.documentElement.dataset.care),
        ).toBe('on');
        await expect(page.locator('.today-batch-take-btn, .today-primary-btn, .btn.primary').first()).toBeVisible({ timeout: 3_000 });
        const todayMetrics = await page.evaluate(() => {
          const cta = document.querySelector<HTMLElement>('.today-batch-take-btn, .today-primary-btn, .btn.primary');
          const medName = document.querySelector<HTMLElement>('.today-medication-name');
          const tapToken = parseFloat(getComputedStyle(document.documentElement).getPropertyValue('--tap') || '0');
          return {
            docScroll: document.documentElement.scrollWidth,
            docClient: document.documentElement.clientWidth,
            tapToken,
            ctaHeight: cta?.getBoundingClientRect().height ?? 0,
            medNameFontSize: medName ? parseFloat(getComputedStyle(medName).fontSize) : 0,
          };
        });
        expect(todayMetrics.docScroll).toBeLessThanOrEqual(todayMetrics.docClient);
        expect(todayMetrics.tapToken).toBeGreaterThanOrEqual(52);
        expect(todayMetrics.ctaHeight).toBeGreaterThanOrEqual(52);
        expect(todayMetrics.medNameFontSize).toBeGreaterThanOrEqual(20);

        // 3. 药品页：单列全宽排列 + 无横向溢出 + 无竖排断字
        await page.goto('/#/meds');
        await page.waitForTimeout(700);
        const medsMetrics = await page.evaluate(() => {
          const list = document.querySelector<HTMLElement>('.med-card-list');
          const cols = list ? getComputedStyle(list).gridTemplateColumns.trim().split(/\s+/).length : 0;
          const badChips: string[] = [];
          for (const el of Array.from(document.querySelectorAll('.tag, .med-stock-pill'))) {
            const node = el as HTMLElement;
            const cs = getComputedStyle(node);
            if (cs.display === 'none' || cs.visibility === 'hidden') continue;
            const lh = parseFloat(cs.lineHeight) || parseFloat(cs.fontSize);
            if (Math.round(node.scrollHeight / lh) > 1 && node.clientWidth < parseFloat(cs.fontSize) * 1.6) {
              badChips.push(`${node.className} w=${node.clientWidth}`);
            }
          }
          return {
            docScroll: document.documentElement.scrollWidth,
            docClient: document.documentElement.clientWidth,
            cols,
            badChips,
          };
        });
        expect(medsMetrics.docScroll).toBeLessThanOrEqual(medsMetrics.docClient);
        expect(medsMetrics.cols).toBe(1);
        expect(medsMetrics.badChips).toHaveLength(0);

        // 4. 库存页：无横向溢出
        await page.goto('/#/meds/inventory');
        await page.waitForTimeout(700);
        const invMetrics = await page.evaluate(() => ({
          docScroll: document.documentElement.scrollWidth,
          docClient: document.documentElement.clientWidth,
        }));
        expect(invMetrics.docScroll).toBeLessThanOrEqual(invMetrics.docClient);

        // 5. 分药页打开分药向导：静音图标键与重听按钮可见、无横向溢出、退出收起干净
        await page.goto('/#/scan');
        await page.waitForTimeout(700);
        await page.locator('.scan-hero-card.blue').click();
        const rangeDialog = page.getByRole('dialog', { name: '选择分药范围' });
        await expect(rangeDialog).toBeVisible();
        await page.waitForTimeout(320);
        const rangeMetrics = await page.evaluate(() => ({
          docScroll: document.documentElement.scrollWidth,
          docClient: document.documentElement.clientWidth,
        }));
        expect(rangeMetrics.docScroll).toBeLessThanOrEqual(rangeMetrics.docClient);
        await rangeDialog.locator('.sort-range-preset-btn', { hasText: '今天' }).click();
        const dialog = page.getByRole('dialog', { name: '按顺序分药' });
        await expect(dialog).toBeVisible();
        await expect(dialog.getByRole('button', { name: '关闭分药语音播报' })).toBeVisible();
        await expect(dialog.getByRole('button', { name: /重听/ })).toBeVisible();
        // 等待底部弹卡入场动画（320ms）彻底落地，避免 translateY 途中产生 float32 ULP 亚像素误差
        await page.waitForTimeout(380);

        const wizardMetrics = await page.evaluate(() => {
          const replayBtn = document.querySelector<HTMLElement>('.med-wizard-host .med-wizard-repeat-btn');
          const primaryAction = document.querySelector<HTMLElement>('.med-wizard-host .med-wizard-actions .ui-button');
          const slotsEl = document.querySelector<HTMLElement>('.med-wizard-host .med-wizard-slots');
          const slotCols = slotsEl ? getComputedStyle(slotsEl).gridTemplateColumns.trim().split(/\s+/).length : 0;
          return {
            docScroll: document.documentElement.scrollWidth,
            docClient: document.documentElement.clientWidth,
            replayVisibleHeight: replayBtn?.getBoundingClientRect().height ?? 0,
            primaryHeight: primaryAction?.getBoundingClientRect().height ?? 0,
            slotCols,
          };
        });
        expect(wizardMetrics.docScroll).toBeLessThanOrEqual(wizardMetrics.docClient);
        expect(wizardMetrics.replayVisibleHeight).toBeGreaterThanOrEqual(32);
        expect(wizardMetrics.primaryHeight).toBeGreaterThanOrEqual(52);
        expect(wizardMetrics.slotCols).toBe(2);

        await dialog.getByRole('button', { name: '先不分了' }).click();
        await expect(dialog).toBeHidden();
        expect(errors, `未处理异常: ${errors.join(' | ')}`).toHaveLength(0);
      });
    });
  }
});

test.describe('设置分层页防截断与防重叠回归', () => {
  test.use({ viewport: { width: 360, height: 800 } });

  test('设置首页与家庭同步页标题不截断、设备 IP 与操作按钮不重叠、卡片有间距', async ({ page }: { page: Page }) => {
    await page.goto('/#/settings');
    await expect(page.getByRole('heading', { level: 1, name: '我的' })).toBeVisible({ timeout: 15_000 });

    // 1. 设置首页 8 个入口标题均完整显示不被截断，且无横向溢出
    const homeCheck = await page.evaluate(() => {
      const truncated = Array.from(document.querySelectorAll<HTMLElement>('.settings-nav-title'))
        .filter((el) => el.scrollWidth > el.clientWidth + 1)
        .map((el) => el.textContent);
      return {
        truncated,
        docScroll: document.documentElement.scrollWidth,
        docClient: document.documentElement.clientWidth,
      };
    });
    expect(homeCheck.truncated).toEqual([]);
    expect(homeCheck.docScroll).toBeLessThanOrEqual(homeCheck.docClient);

    // 2. 注入两台已配对设备并打开家庭同步二级页
    await page.evaluate(() => {
      localStorage.setItem('medbox.lan-sync.peers.v1', JSON.stringify([
        {
          deviceId: 'peer-1',
          deviceName: '我的手机',
          ownerName: '爸爸',
          ownerAvatarId: 'father',
          host: '192.168.1.113',
          port: 38472,
          pairingSessionId: 'session-peer-000000001',
          pairingSecretB64: 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA',
          shareInventory: true,
          lastSeenAt: Date.now(),
        },
        {
          deviceId: 'peer-2',
          deviceName: '我的手机',
          ownerName: '爸爸',
          ownerAvatarId: 'father',
          host: '192.168.1.107',
          port: 38472,
          pairingSessionId: 'session-peer-000000002',
          pairingSecretB64: 'BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB',
          shareInventory: true,
          lastSeenAt: Date.now(),
        },
      ]));
    });

    await page.getByRole('button', { name: /家庭同步/ }).click();
    await expect(page).toHaveURL(/#\/settings\/sync$/);
    await expect(page.locator('.lan-sync-peer-row')).toHaveCount(2);

    const syncCheck = await page.evaluate(() => {
      // 左侧标题不可被右侧状态挤截断
      const truncatedTitles = Array.from(document.querySelectorAll<HTMLElement>('.settings-nav-title'))
        .filter((el) => el.scrollWidth > el.clientWidth + 1)
        .map((el) => el.textContent);

      // 每台已配对设备：IP 地址与共用库存按钮不能相交重叠
      const overlaps: string[] = [];
      const undersizedShares: string[] = [];
      for (const row of Array.from(document.querySelectorAll<HTMLElement>('.lan-sync-peer-row'))) {
        const addr = row.querySelector<HTMLElement>('.lan-sync-peer-addr')?.getBoundingClientRect();
        const pill = row.querySelector<HTMLElement>('.lan-sync-share-pill')?.getBoundingClientRect();
        if (addr && pill) {
          if (pill.width < 47.5 || pill.height < 47.5) {
            undersizedShares.push(`${pill.width.toFixed(1)}x${pill.height.toFixed(1)}`);
          }
          const hitX = addr.right > pill.left - 2 && addr.left < pill.right;
          const hitY = addr.bottom > pill.top && addr.top < pill.bottom;
          if (hitX && hitY) overlaps.push(`addr.right=${addr.right} pill.left=${pill.left}`);
        }
      }

      // 顶部说明文字与「显示连接码」按钮之间必须有 >= 8px 间距
      const descRect = document.querySelector<HTMLElement>('.lan-sync-short-desc')?.getBoundingClientRect();
      const actionsRect = document.querySelector<HTMLElement>('.lan-sync-actions')?.getBoundingClientRect();
      const descToBtnGap = descRect && actionsRect ? actionsRect.top - descRect.bottom : 99;

      return {
        truncatedTitles,
        overlaps,
        undersizedShares,
        descToBtnGap,
        docScroll: document.documentElement.scrollWidth,
        docClient: document.documentElement.clientWidth,
      };
    });

    expect(syncCheck.truncatedTitles).toEqual([]);
    expect(syncCheck.overlaps).toEqual([]);
    expect(syncCheck.undersizedShares).toEqual([]);
    expect(syncCheck.descToBtnGap).toBeGreaterThanOrEqual(8);
    expect(syncCheck.docScroll).toBeLessThanOrEqual(syncCheck.docClient);
  });
});
