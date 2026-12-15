import { expect, test, type Page } from '@playwright/test';
import { createHash, randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { DatabaseSync } from 'node:sqlite';
import worker from '../cloud/worker';
import { forwardCloud } from '../functions/api/cloud/[[path]]';
import { API } from '../src/cloud/api';

// Exercise the Worker and its SQL in memory. No requests or test records reach production.
function localCloud(db: DatabaseSync) {
  for (const schema of ['auth', 'sync', 'family']) db.exec(readFileSync('cloud/' + schema + '.sql', 'utf8'));
  const invite = randomUUID();
  db.prepare('INSERT INTO auth_invites VALUES (?,1,1,unixepoch()+600)')
    .run(createHash('sha256').update(invite).digest('base64url'));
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
  return { invite, env: { DB, LIVE } as unknown as Parameters<typeof worker.fetch>[1] };
}

test('两人通过家庭邀请注册，换设备登录后可查看家庭和备份', async ({ browser }) => {
  test.setTimeout(60_000);
  const db = new DatabaseSync(':memory:');
  const { invite, env } = localCloud(db);
  const pages: Page[] = [];
  const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true });
  async function enter(name: string, code?: string) {
    const page = await browser.newPage({ serviceWorkers: 'block' });
    pages.push(page);
    await page.routeWebSocket('**/live', () => {});
    await page.route(API + '/**', async route => {
      const request = route.request();
      const body = request.postDataBuffer()!;
      const headers = { ...request.headers(), origin: 'https://localhost', 'content-length': String(body.length) };
      const response = await forwardCloud(new Request(request.url(), { method: 'POST', headers, body }),
        upstream => worker.fetch(upstream as Request, env, { waitUntil() {} } as Parameters<typeof worker.fetch>[2]));
      await route.fulfill({ status: response.status, body: await response.text(), contentType: 'application/json',
        headers: { 'access-control-allow-origin': '*' } });
    });
    await page.goto('/#/settings');
    if (code === invite) await page.evaluate(() => localStorage.setItem('medbox_user_profile_name', '同步样例'));
    await page.getByTestId('settings-entry-cloud').click();
    if (code) {
      await button(page, '邀请注册').click();
      await page.getByPlaceholder('邀请码', { exact: true }).fill(code);
    }
    await page.getByPlaceholder('用户名', { exact: true }).fill(name);
    await page.getByPlaceholder('密码，至少 10 位').fill('local-test-only-123');
    await button(page, code ? '已保存恢复码，注册' : '登录').click();
    await expect(button(page, '立即同步')).toBeVisible();
    return page;
  }
  try {
    const owner = await enter('小药盒甲', invite);
    await owner.getByPlaceholder('家庭名称').fill('测试之家');
    await button(owner, '创建').click();
    await button(owner, '立即同步').click();
    await expect(owner.getByRole('button', { name: /^恢复 / }).first()).toBeVisible();
    await button(owner, '生成邀请，替换上次邀请码').click();
    const code = await owner.getByText(/^[a-f0-9-]{36}$/).innerText();
    const peer = await enter('小药盒乙', code);
    await expect(button(peer, '小药盒甲 的药箱')).toBeVisible();
    const tablet = await enter('小药盒甲');
    await expect(button(tablet, '小药盒乙 的药箱')).toBeVisible();
    await expect(tablet.getByRole('button', { name: /^恢复 / }).first()).toBeVisible();
    await button(tablet, '立即同步').click();
    await expect.poll(() => tablet.evaluate(() => localStorage.getItem('medbox_user_profile_name'))).toBe('同步样例');
    await tablet.getByRole('switch', { name: '自动同步' }).uncheck();
    await tablet.evaluate(() => localStorage.setItem('medbox_user_profile_name', '待恢复'));
    await tablet.getByRole('button', { name: /^恢复 / }).first().click();
    await button(tablet, '恢复备份').click();
    await expect.poll(() => tablet.evaluate(() => localStorage.getItem('medbox_user_profile_name'))).toBe('同步样例');
    await button(peer, '小药盒甲 的药箱').click();
    await button(peer, '提醒 小药盒甲 查看用药安排').click();
    await expect(peer.getByText('已发送', { exact: true })).toBeVisible();
    await button(tablet, '消息中心').click();
    await expect(tablet.getByText('请查看今天的用药安排')).toBeVisible();
  } finally {
    await Promise.all(pages.map(page => page.close()));
    db.close();
  }
});
