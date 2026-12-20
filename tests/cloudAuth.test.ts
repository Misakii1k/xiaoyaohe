import { createHash, randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { DatabaseSync } from 'node:sqlite';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { handleAuth } from '../cloud/auth';
import type { Env } from '../cloud/types';

function createAuthFixture(opts?: {
  seedNewConfig?: boolean;
  resendKey?: string;
  emailFrom?: string;
  emailBinding?: { send: (msg: unknown) => Promise<unknown> };
  webhookUrl?: string;
  webhookSecret?: string;
}) {
  const db = new DatabaseSync(':memory:');
  db.exec(readFileSync('cloud/auth.sql', 'utf8'));
  db.exec(readFileSync('cloud/family.sql', 'utf8'));
  if (opts?.seedNewConfig === false) {
    db.prepare("DELETE FROM auth_config WHERE name IN ('invite_required','email_verify')").run();
  }
  function prepare(query: string, ...args: (string | number)[]) {
    const stmt = db.prepare(query);
    const run = () => {
      if (stmt.columns().length) return { results: stmt.all(...args) };
      return { meta: stmt.run(...args), results: [] };
    };
    return {
      bind: (...values: (string | number)[]) => prepare(query, ...values),
      first: () => stmt.get(...args) ?? null,
      all: run,
      run,
    };
  }
  const env = {
    DB: {
      prepare,
      batch: (statements: ReturnType<typeof prepare>[]) => statements.map(s => s.run()),
    },
    EMAIL: opts?.emailBinding,
    RESEND_API_KEY: opts?.resendKey,
    EMAIL_FROM: opts?.emailFrom,
    EMAIL_WEBHOOK_URL: opts?.webhookUrl,
    EMAIL_WEBHOOK_SECRET: opts?.webhookSecret,
  } as unknown as Env;

  const call = (action: string, body: Record<string, unknown> = {}, token?: string, extraHeaders: Record<string, string> = {}) =>
    handleAuth(
      new Request('https://example.test/auth/' + action, {
        method: 'POST',
        headers: {
          ...(token ? { Authorization: 'Bearer ' + token } : {}),
          ...extraHeaders,
        },
        body: JSON.stringify(body),
      }),
      env,
    );

  const secret = (ch: string) => ch.repeat(43);
  const registerPayload = (username: string, extra: Record<string, unknown> = {}) => ({
    username,
    proof: secret('p'),
    token: secret(username[0] || 't'),
    device: '测试设备',
    publicKey: 'pk-' + username,
    wrapped: 'iv.cipher',
    recovery: secret('r'),
    recoveryBox: 'iv.rec',
    ...extra,
  });

  return { db, call, registerPayload, secret };
}

afterEach(() => {
  vi.restoreAllMocks();
});

describe('云账号邮箱验证与注册策略', () => {
  it('默认策略开启邮箱验证且不要求邀请码，未配置发信密钥时返回 503', async () => {
    const { db, call, registerPayload } = createAuthFixture();
    const policyRes = await call('policy');
    expect(policyRes.ok).toBe(true);
    expect(await policyRes.json()).toEqual({
      registerEnabled: true,
      emailVerify: true,
      inviteRequired: false,
    });

    // 未配置 RESEND_API_KEY 时发码返回 503
    const sendRes = await call('send-code', { email: 'alice@example.com' });
    expect(sendRes.status).toBe(503);
    expect((await sendRes.json()).error).toContain('邮件发信服务尚未配置');

    // 未填验证码无法注册
    const regNoCode = await call('register', registerPayload('alice@example.com'));
    expect(regNoCode.status).toBe(400);
    expect((await regNoCode.json()).error).toContain('6 位邮箱验证码');
    db.close();
  });

  it('通过 Resend 发送 6 位验证码完成注册，校验冷却、错码限次与防复用', async () => {
    let sentCode = '';
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockImplementation(async (_url, init) => {
      const payload = JSON.parse(String(init?.body ?? '{}')) as { text?: string; to?: string[]; from?: string };
      expect(payload.from).toBe('小药盒 <noreply@example.com>');
      expect(payload.to).toEqual(['alice@example.com']);
      sentCode = /(\d{6})/.exec(payload.text ?? '')?.[1] ?? '';
      return new Response(JSON.stringify({ id: 'msg_1' }), { status: 200 });
    });

    const { db, call, registerPayload } = createAuthFixture({
      resendKey: 're_test_key',
      emailFrom: '小药盒 <noreply@example.com>',
    });

    const sendRes = await call('send-code', { email: 'Alice@Example.com' });
    expect(sendRes.ok).toBe(true);
    expect(sentCode).toMatch(/^\d{6}$/);
    expect(fetchMock).toHaveBeenCalledTimes(1);

    // 60 秒冷却内重发被拒绝
    const tooFast = await call('send-code', { email: 'alice@example.com' });
    expect(tooFast.status).toBe(429);

    // 错码报错
    const wrongCode = sentCode === '000000' ? '111111' : '000000';
    const badReg = await call('register', registerPayload('alice@example.com', { emailCode: wrongCode }));
    expect(badReg.status).toBe(400);
    expect((await badReg.json()).error).toContain('验证码错误');

    // 正确验证码注册成功（大小写归一）
    const okReg = await call('register', registerPayload('ALICE@Example.com', { emailCode: sentCode }));
    expect(okReg.ok).toBe(true);
    const user = await okReg.json();
    expect(user.username).toBe('alice@example.com');
    expect(Boolean(user.admin)).toBe(false);

    // 验证码已消费且邮箱已注册，再次发码提示直接登录
    const resendAfterReg = await call('send-code', { email: 'alice@example.com' });
    expect(resendAfterReg.status).toBe(400);
    expect((await resendAfterReg.json()).error).toContain('已注册');

    // 邮箱 + 密码登录成功
    const loginRes = await call('login', {
      username: 'Alice@Example.com',
      proof: 'p'.repeat(43),
      token: 'l'.repeat(43),
      device: '手机',
    });
    expect(loginRes.ok).toBe(true);
    db.close();
  });

  it('优先通过 Cloudflare 原生 EMAIL 绑定发送 6 位验证码并完成注册', async () => {
    let sentCode = '';
    const sendMock = vi.fn(async (msg: { from: { email: string; name: string }; to: string; text: string }) => {
      expect(msg.from).toEqual({ email: 'noreply@xiaoyaohe.zuotiba.cc.cd', name: '小药盒' });
      expect(msg.to).toBe('native@example.com');
      sentCode = /(\d{6})/.exec(msg.text)?.[1] ?? '';
      return { messageId: 'cf-msg-1' };
    });

    const { db, call, registerPayload } = createAuthFixture({
      emailBinding: { send: sendMock as unknown as (msg: unknown) => Promise<unknown> },
      emailFrom: 'noreply@xiaoyaohe.zuotiba.cc.cd',
    });

    const sendRes = await call('send-code', { email: 'native@example.com' });
    expect(sendRes.ok).toBe(true);
    expect(sendMock).toHaveBeenCalledTimes(1);
    expect(sentCode).toMatch(/^\d{6}$/);

    const regRes = await call('register', registerPayload('native@example.com', { emailCode: sentCode }));
    expect(regRes.ok).toBe(true);
    db.close();
  });

  it('原生发信因免费套餐受限失败时：已配 Resend 自动回退，未配则给出明确受限提示', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => undefined);
    const restrictedSend = vi.fn(async () => {
      throw new Error('email.sending.error.email.recipient_plan_restricted [code: 10208]');
    });

    // 1. 未配 Resend 时返回 502 并给出明确套餐受限提示
    const noFallback = createAuthFixture({
      emailBinding: { send: restrictedSend },
      emailFrom: 'noreply@xiaoyaohe.zuotiba.cc.cd',
    });
    const restrictedRes = await noFallback.call('send-code', { email: 'user@example.com' });
    expect(restrictedRes.status).toBe(502);
    expect((await restrictedRes.json()).error).toContain('受限于套餐');
    noFallback.db.close();

    // 2. 已配 Resend 时自动回退成功发码
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockResolvedValue(
      new Response(JSON.stringify({ id: 'msg_fallback' }), { status: 200 }),
    );
    const withFallback = createAuthFixture({
      emailBinding: { send: restrictedSend },
      resendKey: 're_fallback_key',
      emailFrom: 'noreply@xiaoyaohe.zuotiba.cc.cd',
    });
    const fallbackRes = await withFallback.call('send-code', { email: 'user@example.com' });
    expect(fallbackRes.ok).toBe(true);
    expect(fetchMock).toHaveBeenCalledTimes(1);
    withFallback.db.close();
  });

  it('配置 EMAIL_WEBHOOK_URL（如 Google Apps Script）时优先通过 Webhook 发码并校验结果', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => undefined);
    let sentCode = '';
    const nativeSend = vi.fn(async () => ({ messageId: 'should-not-call' }));
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
      expect(url).toBe('https://script.google.com/macros/s/test-deploy/exec');
      const payload = JSON.parse(String(init?.body ?? '{}')) as {
        secret?: string;
        to?: string;
        name?: string;
        text?: string;
      };
      expect(payload.secret).toBe('my-secret-token');
      expect(payload.to).toBe('gas@example.com');
      expect(payload.name).toBe('小药盒');
      sentCode = /(\d{6})/.exec(payload.text ?? '')?.[1] ?? '';
      return new Response(JSON.stringify({ ok: true }), { status: 200 });
    });

    const { db, call, registerPayload } = createAuthFixture({
      emailBinding: { send: nativeSend },
      emailFrom: 'noreply@xiaoyaohe.zuotiba.cc.cd',
      webhookUrl: 'https://script.google.com/macros/s/test-deploy/exec',
      webhookSecret: 'my-secret-token',
    });

    const sendRes = await call('send-code', { email: 'gas@example.com' });
    expect(sendRes.ok).toBe(true);
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(nativeSend).not.toHaveBeenCalled();
    expect(sentCode).toMatch(/^\d{6}$/);

    const regRes = await call('register', registerPayload('gas@example.com', { emailCode: sentCode }));
    expect(regRes.ok).toBe(true);

    // Webhook 返回 ok:false 时应报错 502
    fetchMock.mockResolvedValueOnce(new Response(JSON.stringify({ ok: false, error: 'bad secret' }), { status: 200 }));
    const failRes = await call('send-code', { email: 'gas2@example.com' });
    expect(failRes.status).toBe(502);
    db.close();
  });

  it('兼容已有老用户名账号登录，且管理员可在线切换邮箱验证与邀请码开关', async () => {
    const { db, call, registerPayload, secret } = createAuthFixture({ seedNewConfig: false });
    // 旧库无新配置行时默认 emailVerify=true, inviteRequired=false
    expect(await (await call('policy')).json()).toEqual({
      registerEnabled: true,
      emailVerify: true,
      inviteRequired: false,
    });

    // 种子管理员账号（模拟已存在老用户名管理员）
    const adminInvite = randomUUID();
    const adminInviteHash = createHash('sha256').update(adminInvite).digest('base64url');
    db.prepare('INSERT INTO auth_invites VALUES (?,1,1,unixepoch()+600)').run(adminInviteHash);
    // 临时关闭邮箱验证让老用户名管理员落地，或直接写库模拟存量管理员
    db.prepare("INSERT INTO auth_config(name,value) VALUES('email_verify',0)").run();
    const adminToken = secret('A');
    const adminReg = await call('register', registerPayload('legacy_admin', { invite: adminInvite, token: adminToken }));
    expect(adminReg.ok).toBe(true);
    expect(Boolean((await adminReg.json()).admin)).toBe(true);

    // 管理员开启邮箱验证 + 邀请码要求
    expect((await call('registration', { emailVerify: true, inviteRequired: true }, adminToken)).ok).toBe(true);
    const devicesPayload = await (await call('devices', {}, adminToken)).json();
    expect(devicesPayload.enabled).toBe(true);
    expect(devicesPayload.emailVerify).toBe(true);
    expect(devicesPayload.inviteRequired).toBe(true);

    // 开启邮箱验证后，老用户名管理员仍可正常登录
    const legacyLogin = await call('login', {
      username: 'legacy_admin',
      proof: secret('p'),
      token: secret('L'),
      device: '旧设备',
    });
    expect(legacyLogin.ok).toBe(true);

    // 管理员关闭邮箱验证并开启邀请码后，无邀请码被拒、有邀请码可通过
    expect((await call('registration', { emailVerify: false, inviteRequired: true }, adminToken)).ok).toBe(true);
    const blocked = await call('register', registerPayload('bob@example.com', { token: secret('B') }));
    expect(blocked.status).toBe(400);
    expect((await blocked.json()).error).toContain('邀请码');

    const { invite } = await (await call('invite', { days: 7, uses: 1 }, adminToken)).json();
    const okWithInvite = await call('register', registerPayload('bob@example.com', { invite, token: secret('B') }));
    expect(okWithInvite.ok).toBe(true);

    // 普通用户无权修改注册策略
    expect((await call('registration', { enabled: false }, secret('B'))).status).toBe(403);
    db.close();
  });

  it('扫码授权与密码登录按 deviceId 和同 IP 同设备去重，过滤未认领记录且保护授权方', async () => {
    const { db, call, registerPayload, secret } = createAuthFixture();
    db.prepare("UPDATE auth_config SET value=0 WHERE name='email_verify'").run();

    const phoneToken = secret('P');
    const phoneIp = { 'X-Medbox-Client-IP': '203.0.113.10' };
    const regRes = await call(
      'register',
      registerPayload('dedup@example.com', {
        token: phoneToken,
        device: 'Android 小药盒',
        deviceId: 'device-phone-001',
      }),
      undefined,
      phoneIp,
    );
    expect(regRes.ok).toBe(true);

    // 1. 授权方扫码授权电脑浏览器（同一家庭 Wi-Fi 同 IP）
    const webToken1 = secret('1');
    const webDigest1 = createHash('sha256').update(webToken1).digest('base64url');

    // 未授权前轮询 claim 返回 pending: true
    const beforeApprove = await call('claim', { device: 'Windows · Edge', deviceId: 'device-web-001' }, webToken1, phoneIp);
    expect(beforeApprove.ok).toBe(true);
    expect(await beforeApprove.json()).toEqual({ pending: true });

    const approve1 = await call(
      'approve',
      { digest: webDigest1, device: 'Windows · Edge', deviceId: 'device-web-001', wrapped: 'iv.grant1' },
      phoneToken,
      phoneIp,
    );
    expect(approve1.ok).toBe(true);

    // 尚未认领前，/auth/devices 不应把未认领的临时授权算作已登录设备
    const beforeClaimList = await (await call('devices', {}, phoneToken, phoneIp)).json();
    expect(beforeClaimList.devices).toHaveLength(1);

    // 新设备自动认领成功，且同一 Wi-Fi 下的手机（授权方）保持在线不被误删
    const claim1 = await call('claim', { device: 'Windows · Edge', deviceId: 'device-web-001' }, webToken1, phoneIp);
    expect(claim1.ok).toBe(true);
    expect((await claim1.json()).wrapped).toBe('iv.grant1');

    // 二次重复 claim 不再重复下发
    const claim1Again = await call('claim', { device: 'Windows · Edge', deviceId: 'device-web-001' }, webToken1, phoneIp);
    expect(await claim1Again.json()).toEqual({ pending: true });

    const listAfterFirst = await (await call('devices', {}, phoneToken, phoneIp)).json();
    expect(listAfterFirst.devices).toHaveLength(2);

    // 2. 同一浏览器关掉标签页再扫码（相同 deviceId，即使切换网络换了 IP），旧记录被替换不叠加
    const webToken2 = secret('2');
    const webDigest2 = createHash('sha256').update(webToken2).digest('base64url');
    await call(
      'approve',
      { digest: webDigest2, device: 'Windows · Edge', deviceId: 'device-web-001', wrapped: 'iv.grant2' },
      phoneToken,
      phoneIp,
    );
    const claim2 = await call(
      'claim',
      { device: 'Windows · Edge', deviceId: 'device-web-001' },
      webToken2,
      { 'X-Medbox-Client-IP': '198.51.100.22' },
    );
    expect((await claim2.json()).wrapped).toBe('iv.grant2');

    const listAfterSameDevice = await (await call('devices', {}, phoneToken, phoneIp)).json();
    expect(listAfterSameDevice.devices).toHaveLength(2);
    // 旧的 webToken1 已被替换失效
    expect((await call('devices', {}, webToken1)).status).toBe(401);

    // 3. 同一 IP 下清缓存/无痕模式产生新 deviceId（同 IP + 同设备名），旧浏览器会话被替换且手机不受影响
    const webToken3 = secret('3');
    const webDigest3 = createHash('sha256').update(webToken3).digest('base64url');
    await call(
      'approve',
      { digest: webDigest3, device: 'Windows · Edge', deviceId: 'device-web-cleared', wrapped: 'iv.grant3' },
      phoneToken,
      phoneIp,
    );
    await call(
      'claim',
      { device: 'Windows · Edge', deviceId: 'device-web-cleared' },
      webToken3,
      { 'X-Medbox-Client-IP': '198.51.100.22' },
    );
    const listAfterSameIp = await (await call('devices', {}, phoneToken, phoneIp)).json();
    expect(listAfterSameIp.devices).toHaveLength(2);

    // 4. 同一 IP 下授权第二台同型号 Android 手机：授权方自身受 approver_id 保护，不会被误删
    const phone2Token = secret('4');
    const phone2Digest = createHash('sha256').update(phone2Token).digest('base64url');
    await call(
      'approve',
      { digest: phone2Digest, device: 'Android 小药盒', deviceId: 'device-phone-002', wrapped: 'iv.grant4' },
      phoneToken,
      phoneIp,
    );
    await call('claim', { device: 'Android 小药盒', deviceId: 'device-phone-002' }, phone2Token, phoneIp);
    const listWithTwoPhones = await (await call('devices', {}, phoneToken, phoneIp)).json();
    expect(listWithTwoPhones.devices).toHaveLength(3);

    // 5. 密码重复登录同设备也不增加记录
    const reloginToken = secret('5');
    const relogin = await call(
      'login',
      {
        username: 'dedup@example.com',
        proof: secret('p'),
        token: reloginToken,
        device: 'Android 小药盒',
        deviceId: 'device-phone-002',
      },
      undefined,
      phoneIp,
    );
    expect(relogin.ok).toBe(true);
    const listAfterRelogin = await (await call('devices', {}, reloginToken, phoneIp)).json();
    expect(listAfterRelogin.devices).toHaveLength(3);
    db.close();
  });
});
