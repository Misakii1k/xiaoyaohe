import { expect, test, type Page } from '@playwright/test';
import { readFileSync } from 'node:fs';
import { DatabaseSync } from 'node:sqlite';
import worker from '../cloud/worker';
import { forwardCloud } from '../functions/api/cloud/[[path]]';
import { API } from '../src/cloud/api';

// Exercise the Worker and its SQL in memory. No requests or test records reach production.
function localCloud(db: DatabaseSync) {
  for (const schema of ['auth', 'sync', 'family']) db.exec(readFileSync('cloud/' + schema + '.sql', 'utf8'));
  function prepare(query: string, ...args: (number | string)[]) {
    const statement = db.prepare(query);
    function run() {
      if (statement.columns().length) return { results: statement.all(...args) };
      return { meta: statement.run(...args), results: [] };
    }
    return {
      bind: (...values: (number | string)[]) => prepare(query, ...values),
      first: () => statement.get(...args) ?? null,
      all: run, run,
      raw: () => statement.all(...args).map(row => Object.values(row)),
    };
  }
  const DB = {
    prepare,
    batch(statements: ReturnType<typeof prepare>[]) {
      db.exec('BEGIN');
      try {
        const results = statements.map(s => s.run());
        db.exec('COMMIT');
        return results;
      } catch (error) {
        db.exec('ROLLBACK');
        throw error;
      }
    },
  };
  const LIVE = { idFromName: String, get: () => ({ fetch: async () => new Response() }) };
  const env = {
    DB,
    LIVE,
    RESEND_API_KEY: 're_local_test',
    EMAIL_FROM: '小药盒 <noreply@example.test>',
  } as unknown as Parameters<typeof worker.fetch>[1];
  return { env };
}

test('两人通过邮箱验证码注册，加入家庭、换机同步恢复并互发提醒', async ({ browser }) => {
  test.setTimeout(60_000);
  const db = new DatabaseSync(':memory:');
  const { env } = localCloud(db);
  const sentCodes = new Map<string, string>();
  const originalFetch = globalThis.fetch;
  globalThis.fetch = (async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = typeof input === 'string' ? input : input instanceof URL ? input.href : input.url;
    if (url === 'https://api.resend.com/emails') {
      const payload = JSON.parse(String(init?.body ?? '{}')) as { to?: string[]; text?: string };
      const recipient = payload.to?.[0] ?? '';
      const code = /(\d{6})/.exec(payload.text ?? '')?.[1] ?? '';
      if (recipient && code) sentCodes.set(recipient, code);
      return new Response(JSON.stringify({ id: 'local_email_ok' }), { status: 200 });
    }
    return originalFetch(input, init);
  }) as typeof fetch;

  const pages: Page[] = [];
  const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true });

  async function enter(email: string, register: boolean, seedNickname = false) {
    const page = await browser.newPage({ serviceWorkers: 'block' });
    pages.push(page);
    await page.routeWebSocket('**/live', () => {});
    await page.route(API + '/**', async route => {
      const request = route.request();
      const body = request.postDataBuffer() ?? Buffer.from('{}');
      const headers = { ...request.headers(), origin: 'https://localhost', 'content-length': String(body.length) };
      const response = await forwardCloud(
        new Request(request.url(), { method: 'POST', headers, body }),
        upstream => worker.fetch(upstream as Request, env, { waitUntil() {} } as Parameters<typeof worker.fetch>[2]),
      );
      await route.fulfill({
        status: response.status,
        body: await response.text(),
        contentType: 'application/json',
        headers: { 'access-control-allow-origin': '*' },
      });
    });

    await page.goto('/#/settings');
    if (seedNickname) await page.evaluate(() => localStorage.setItem('medbox_user_profile_name', '同步样例'));
    await page.getByTestId('settings-entry-cloud').click();

    if (register) {
      await page.getByRole('group', { name: '账号登录或注册' }).getByRole('button', { name: '注册', exact: true }).click();
      await page.getByPlaceholder('请输入常用邮箱').fill(email);
      await button(page, '发送验证码').click();
      await expect.poll(() => sentCodes.get(email)).toMatch(/^\d{6}$/);
      await page.getByPlaceholder('6 位数字验证码').fill(sentCodes.get(email)!);
      await page.getByPlaceholder('至少 10 位字符').fill('local-test-only-123');
      await page.getByPlaceholder('请再次输入密码').fill('local-test-only-123');
      await button(page, '下一步，生成恢复码').click();
      await page.getByRole('checkbox', { name: '我已将这串恢复码单独保存到安全位置' }).check();
      await button(page, '完成注册').click();
    } else {
      await page.getByPlaceholder('请输入邮箱或已有用户名').fill(email);
      await page.getByPlaceholder('请输入密码（至少 10 位）').fill('local-test-only-123');
      await button(page, '登录').last().click();
    }
    await expect(button(page, '立即同步')).toBeVisible();
    return page;
  }

  try {
    const owner = await enter('owner@example.test', true, true);
    // 1. 立即同步并在加密备份抽屉确认生成了备份
    await button(owner, '立即同步').click();
    await expect(owner.getByTestId('cloud-row-backups')).toContainText('1 份备份');

    // 2. 在家庭成员与药箱抽屉里创建家庭并生成家庭邀请码
    await owner.getByTestId('cloud-row-family-members').click();
    await button(owner, '创建家庭').click();
    await owner.getByPlaceholder('例如：爸妈家、我的小家（1～24 字）').fill('测试之家');
    await button(owner, '创建').click();
    await expect(owner.getByText('测试之家')).toBeVisible();
    await button(owner, '邀请家人').click();
    const familyCode = await owner.getByText(/^[a-f0-9-]{36}$/).innerText();

    // 3. 家人通过邮箱验证码免邀请码注册，再凭家庭邀请码加入家庭
    const peer = await enter('peer@example.test', true);
    await peer.getByTestId('cloud-row-family-members').click();
    await button(peer, '加入家庭').click();
    await peer.getByPlaceholder('粘贴家人发来的家庭邀请码').fill(familyCode);
    await button(peer, '加入').click();
    await expect(button(peer, 'owner@example.test 的药箱')).toBeVisible();

    // 4. 换设备登录 owner，拉取昵称并测试从加密备份抽屉恢复
    const tablet = await enter('owner@example.test', false);
    await button(tablet, '立即同步').click();
    await expect.poll(() => tablet.evaluate(() => localStorage.getItem('medbox_user_profile_name'))).toBe('同步样例');
    await tablet.getByRole('switch', { name: /自动同步/ }).uncheck();
    await tablet.evaluate(() => localStorage.setItem('medbox_user_profile_name', '待恢复'));
    await tablet.getByTestId('cloud-row-backups').click();
    await tablet.getByRole('button', { name: /^恢复 / }).first().click();
    await button(tablet, '恢复备份').click();
    await expect.poll(() => tablet.evaluate(() => localStorage.getItem('medbox_user_profile_name'))).toBe('同步样例');
    await button(tablet, '关闭').click();

    // 5. 家人发送提醒，owner 在家庭消息抽屉收到
    await button(peer, 'owner@example.test 的药箱').click();
    await button(peer, '提醒 owner@example.test 查看用药安排').click();
    await expect(peer.getByText('已发送', { exact: true })).toBeVisible();

    await tablet.getByTestId('cloud-row-family-inbox').click();
    await expect(tablet.getByText('请查看今天的用药安排')).toBeVisible();
  } finally {
    globalThis.fetch = originalFetch;
    await Promise.all(pages.map(page => page.close()));
    db.close();
  }
});

test('扫码授权仅授权方确认即自动登录，重复扫码不增加重复设备且并发修改智能同步', async ({ browser }) => {
  test.setTimeout(60_000);
  const db = new DatabaseSync(':memory:');
  const { env } = localCloud(db);
  db.prepare("UPDATE auth_config SET value=0 WHERE name='email_verify'").run();

  const pages: Page[] = [];
  const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true });

  async function mountCloudRoute(page: Page, clientIp: string) {
    await page.routeWebSocket('**/live', () => {});
    await page.route(API + '/**', async route => {
      const request = route.request();
      const body = request.postDataBuffer() ?? Buffer.from('{}');
      const headers = {
        ...request.headers(),
        origin: 'https://localhost',
        'content-length': String(body.length),
        'cf-connecting-ip': clientIp,
      };
      const response = await forwardCloud(
        new Request(request.url(), { method: 'POST', headers, body }),
        upstream => worker.fetch(upstream as Request, env, { waitUntil() {} } as Parameters<typeof worker.fetch>[2]),
      );
      await route.fulfill({
        status: response.status,
        body: await response.text(),
        contentType: 'application/json',
        headers: { 'access-control-allow-origin': '*' },
      });
    });
  }

  try {
    // 1. 授权方设备注册登录
    const phone = await browser.newPage({ serviceWorkers: 'block' });
    pages.push(phone);
    await mountCloudRoute(phone, '203.0.113.50');
    await phone.goto('/#/settings');
    await phone.evaluate(() => localStorage.setItem('medbox_user_profile_name', '主设备昵称'));
    await phone.getByTestId('settings-entry-cloud').click();
    await phone.getByRole('group', { name: '账号登录或注册' }).getByRole('button', { name: '注册', exact: true }).click();
    await phone.getByPlaceholder('请输入邮箱或 3～32 位用户名').fill('qr-owner@example.test');
    await phone.getByPlaceholder('至少 10 位字符').fill('local-test-only-123');
    await phone.getByPlaceholder('请再次输入密码').fill('local-test-only-123');
    await button(phone, '下一步，生成恢复码').click();
    await phone.getByRole('checkbox', { name: '我已将这串恢复码单独保存到安全位置' }).check();
    await button(phone, '完成注册').click();
    await expect(button(phone, '立即同步')).toBeVisible();
    await button(phone, '立即同步').click();

    // 2. 新设备打开「扫码登录」抽屉：不应有手动确认按钮，展示二维码并自动轮询
    const desktopCtx = await browser.newContext({ serviceWorkers: 'block' });
    const desktop = await desktopCtx.newPage();
    pages.push(desktop);
    await mountCloudRoute(desktop, '203.0.113.50');
    await desktop.goto('/#/settings/cloud');
    await button(desktop, '扫码登录').click();
    const qrBox = desktop.getByTestId('cloud-qr-login-box');
    await expect(qrBox).toBeVisible();
    await expect(desktop.getByRole('button', { name: '已授权，完成登录' })).toHaveCount(0);
    const qr1 = await qrBox.getAttribute('data-qr');
    expect(qr1).toMatch(/^xyh-login:/);

    // 3. 授权方确认授权：调用同一 approveDevice 路径（模拟扫码后点确认）
    await phone.evaluate(async (qrValue: string) => {
      const [{ approveDevice, getSession }] = await Promise.all([import('/src/cloud/auth.ts')]);
      const session = await getSession();
      if (!session) throw new Error('no session');
      await approveDevice(session, qrValue);
    }, qr1!);

    // 4. 被授权方无需点击任何按钮，自动完成登录并同步主设备昵称
    await expect(button(desktop, '立即同步')).toBeVisible({ timeout: 10_000 });
    await expect.poll(() => desktop.evaluate(() => localStorage.getItem('medbox_user_profile_name'))).toBe('主设备昵称');

    // 5. 模拟同一浏览器新开标签页（sessionStorage 清空但同 deviceId + 同 IP）再次扫码登录
    const desktop2 = await desktopCtx.newPage();
    pages.push(desktop2);
    await mountCloudRoute(desktop2, '203.0.113.50');
    await desktop2.goto('/#/settings/cloud');
    await button(desktop2, '扫码登录').click();
    const qrBox2 = desktop2.getByTestId('cloud-qr-login-box');
    await expect(qrBox2).toBeVisible();
    const qr2 = await qrBox2.getAttribute('data-qr');
    await phone.evaluate(async (qrValue: string) => {
      const [{ approveDevice, getSession }] = await Promise.all([import('/src/cloud/auth.ts')]);
      const session = await getSession();
      if (!session) throw new Error('no session');
      await approveDevice(session, qrValue);
    }, qr2!);
    await expect(button(desktop2, '立即同步')).toBeVisible({ timeout: 10_000 });

    // 6. 检查授权方「登录设备与扫码授权」抽屉：同设备重复扫码后仍只有 2 台设备（本机 + 1 台浏览器），无重复记录
    await phone.getByTestId('cloud-row-devices').click();
    await expect(phone.getByText('本机', { exact: true })).toBeVisible();
    const revokeBtns = phone.getByRole('button', { name: '撤销', exact: true });
    await expect(revokeBtns).toHaveCount(1);
    await button(phone, '关闭').click();

    // 7. 双端并发修改个人资料，智能同步自动合并，零手动冲突确认
    const maxRevBefore = Number((db.prepare('SELECT COALESCE(MAX(rev), 0) AS r FROM sync_records WHERE backup=0').get() as { r: number }).r);
    await phone.evaluate(() => localStorage.setItem('medbox_user_profile_name', '手机更新名'));
    await button(phone, '立即同步').click();
    await expect.poll(() => Number((db.prepare('SELECT COALESCE(MAX(rev), 0) AS r FROM sync_records WHERE backup=0').get() as { r: number }).r))
      .toBeGreaterThan(maxRevBefore);
    await expect(phone.getByTestId('cloud-hero-card').getByText('已同步', { exact: true })).toBeVisible();

    await desktop2.evaluate(() => localStorage.setItem('medbox_user_avatar_id', 'cat'));
    await button(desktop2, '立即同步').click();
    await expect(desktop2.getByTestId('cloud-conflicts')).toBeHidden();
    await expect.poll(() => desktop2.evaluate(() => localStorage.getItem('medbox_user_profile_name'))).toBe('手机更新名');
    await expect.poll(() => desktop2.evaluate(() => localStorage.getItem('medbox_user_avatar_id'))).toBe('cat');

    await desktopCtx.close();
  } finally {
    await Promise.all(pages.map(page => page.close().catch(() => undefined)));
    db.close();
  }
});
