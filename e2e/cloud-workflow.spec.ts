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
