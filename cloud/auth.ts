import type { Env } from './types';

interface Account { id: string; username: string; admin: boolean; sessionId: string }
const validSecret = /^[\w-]{43}$/;
const validLegacyUsername = /^[\p{L}\p{N}_.-]{3,32}$/u;
const validEmail = /^[^\s@]+@[^\s@]+\.[^\s@]{2,}$/;
const validOtp = /^\d{6}$/;
const validDeviceId = /^[A-Za-z0-9._-]{8,80}$/;
const EMAIL_CODE_TTL = 600;
const EMAIL_CODE_COOLDOWN = 60;
const EMAIL_CODE_MAX_ATTEMPTS = 5;

const error = (message: string, status = 400) => Response.json({ error: message }, { status });
const denied = () => error('凭据无效或已过期，请重新登录。', 401);

function normalizeDeviceId(raw: string): string {
  const trimmed = raw.trim();
  return validDeviceId.test(trimmed) ? trimmed : '';
}

function extractClientIp(request: Request): string {
  return (
    request.headers.get('X-Medbox-Client-IP')?.trim()
    || request.headers.get('CF-Connecting-IP')?.trim()
    || request.headers.get('X-Forwarded-For')?.split(',')[0]?.trim()
    || ''
  );
}

async function resolveClientIpHash(request: Request): Promise<string> {
  const ip = extractClientIp(request);
  return ip ? hash('ip:' + ip) : '';
}

function normalizeAccount(raw: string): string {
  const trimmed = raw.trim();
  return trimmed.includes('@') ? trimmed.toLowerCase() : trimmed;
}

function isValidEmail(value: string): boolean {
  return value.length >= 5 && value.length <= 120 && validEmail.test(value);
}

function isValidAccount(value: string): boolean {
  return isValidEmail(value) || validLegacyUsername.test(value);
}

function generateSixDigitCode(): string {
  const buf = new Uint32Array(1);
  crypto.getRandomValues(buf);
  return String(buf[0]! % 1000000).padStart(6, '0');
}

async function hash(value: string) {
  const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(value));
  return btoa(String.fromCharCode(...new Uint8Array(digest))).replaceAll('+', '-').replaceAll('/', '_').slice(0, -1);
}

function bearer(request: Request) {
  return /^Bearer ([\w-]{43})$/.exec(request.headers.get('Authorization') ?? '')?.[1];
}

async function sendVerificationEmail(env: Env, to: string, code: string): Promise<{ ok: true } | { ok: false; status: number; message: string }> {
  const from = env.EMAIL_FROM?.trim();
  const fromName = env.EMAIL_FROM_NAME?.trim() || '小药盒';
  const subject = `小药盒注册验证码：${code}`;
  const text = `您的「小药盒」注册验证码为：${code}，10 分钟内有效。如非本人操作，请忽略此邮件。`;
  const html = `<div style="font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;max-width:460px;margin:0 auto;padding:24px;color:#202e2b;">
        <h2 style="margin:0 0 12px;font-size:18px;color:#236a55;">小药盒邮箱验证</h2>
        <p style="margin:0 0 16px;font-size:14px;line-height:1.6;">您正在注册小药盒云端账号，请输入下方 6 位验证码完成验证：</p>
        <div style="font-size:28px;font-weight:700;letter-spacing:6px;padding:14px 18px;border-radius:12px;background:#f2f6f4;color:#202e2b;text-align:center;">${code}</div>
        <p style="margin:16px 0 0;font-size:12px;color:#67736e;line-height:1.6;">验证码 10 分钟内有效，请勿泄露给他人。如非本人操作，请忽略本邮件。</p>
      </div>`;

  const webhookUrl = env.EMAIL_WEBHOOK_URL?.trim();
  const webhookSecret = env.EMAIL_WEBHOOK_SECRET?.trim() || '';
  if (webhookUrl) {
    try {
      const res = await fetch(webhookUrl, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        redirect: 'follow',
        body: JSON.stringify({
          secret: webhookSecret,
          to,
          name: fromName,
          subject,
          text,
          html,
        }),
      });
      if (!res.ok) {
        const body = await res.text().catch(() => '');
        console.error('[auth/send-code] webhook failed:', res.status, body.slice(0, 300));
        return { ok: false, status: 502, message: '验证码邮件发送失败，请稍后重试。' };
      }
      const raw = await res.text().catch(() => '');
      if (raw) {
        try {
          const parsed = JSON.parse(raw) as { ok?: boolean; error?: string };
          if (parsed && parsed.ok === false) {
            console.error('[auth/send-code] webhook rejected:', parsed.error ?? raw.slice(0, 200));
            return { ok: false, status: 502, message: '验证码邮件发送失败，请稍后重试。' };
          }
        } catch {
          // 非 JSON 响应且 HTTP 2xx 视为已接收
        }
      }
      return { ok: true };
    } catch (err) {
      console.error('[auth/send-code] webhook error:', err instanceof Error ? err.message : String(err));
      return { ok: false, status: 502, message: '验证码邮件发送失败，请稍后重试。' };
    }
  }

  const apiKey = env.RESEND_API_KEY?.trim();

  // 优先使用 Cloudflare 原生 Email Sending 绑定（零第三方密钥）；
  // 若受限于免费版套餐（如 recipient_plan_restricted / 10208）或临时异常，
  // 且已配置 RESEND_API_KEY，则自动回退到 Resend 通道，避免直接失败。
  let nativePlanRestricted = false;
  if (env.EMAIL && from) {
    const match = /<([^<>]+)>/.exec(from);
    const emailAddress = (match ? match[1]! : from).trim();
    try {
      await env.EMAIL.send({
        from: { email: emailAddress, name: fromName },
        to,
        subject,
        text,
        html,
      });
      return { ok: true };
    } catch (err) {
      const detail = err instanceof Error ? err.message : String(err);
      console.error('[auth/send-code] cloudflare email send failed:', detail);
      nativePlanRestricted = /recipient_plan_restricted|10208/i.test(detail);
      if (!apiKey) {
        return {
          ok: false,
          status: 502,
          message: nativePlanRestricted
            ? '当前发信通道受限于套餐，暂不支持向未验证邮箱发送，请联系管理员配置发信密钥或升级套餐。'
            : '验证码邮件发送失败，请稍后重试。',
        };
      }
    }
  }

  // 备选通道：Resend HTTP API
  if (!apiKey || !from) {
    return { ok: false, status: 503, message: '邮件发信服务尚未配置，请联系管理员配置发信密钥。' };
  }
  const response = await fetch('https://api.resend.com/emails', {
    method: 'POST',
    headers: {
      Authorization: 'Bearer ' + apiKey,
      'Content-Type': 'application/json',
    },
    body: JSON.stringify({
      from: from.includes('<') ? from : `${fromName} <${from}>`,
      to: [to],
      subject,
      text,
      html,
    }),
  });
  if (!response.ok) {
    const body = await response.text().catch(() => '');
    console.error('[auth/send-code] resend send failed:', response.status, body.slice(0, 300));
    return { ok: false, status: 502, message: '验证码邮件发送失败，请稍后重试。' };
  }
  return { ok: true };
}

export async function authenticate(request: Request, env: Env): Promise<Account | null> {
  const token = bearer(request);
  if (!token) return null;
  const row = await env.DB.prepare(`SELECT u.id,u.username,u.admin,s.id AS sessionId
    FROM auth_sessions s JOIN auth_users u ON u.id=s.user_id
    WHERE s.hash=? AND s.expires>unixepoch() AND s.grant_box IS NULL`)
    .bind(await hash(token)).first<Account>();
  return row && { ...row, admin: Boolean(row.admin) };
}

export async function handleAuth(request: Request, env: Env): Promise<Response> {
  if (request.method !== 'POST') return error('请使用 POST', 405);
  const action = new URL(request.url).pathname.split('/').pop();
  const db = env.DB;
  const raw = await request.text();
  if (raw.length > 8192) return error('请求过大', 413);
  let data: Record<string, unknown>;
  try {
    data = JSON.parse(raw);
    if (!data || typeof data !== 'object') return error('请求格式错误');
  } catch { return error('请求格式错误'); }
  const field = (name: string) => typeof data[name] === 'string' ? data[name] as string : '';
  const username = normalizeAccount(field('username'));
  const device = field('device').replaceAll(':', ' ').trim().slice(0, 50) || '其他设备';
  const deviceId = normalizeDeviceId(field('deviceId'));
  const proof = field('proof');
  const recovery = field('recovery');
  const wrapped = field('wrapped');
  const token = field('token');
  const response = (payload: unknown) => Response.json(payload);
  const sessionId = crypto.randomUUID();

  const readPolicy = async () => {
    const rows = await db
      .prepare("SELECT name,value FROM auth_config WHERE name IN ('register','email_verify','invite_required')")
      .all<{ name: string; value: number }>();
    const map = new Map(rows.results.map(r => [r.name, Boolean(r.value)]));
    return {
      registerEnabled: map.get('register') ?? true,
      emailVerify: map.get('email_verify') ?? true,
      inviteRequired: map.get('invite_required') ?? false,
    };
  };

  const bumpRateLimit = async (limit = 30) => {
    const source = await hash(request.headers.get('CF-Connecting-IP') ?? 'local');
    const hits = await db.prepare(`INSERT INTO auth_attempts VALUES (?,1,unixepoch()+600)
      ON CONFLICT(source) DO UPDATE SET count=IIF(expires<=unixepoch(),1,count+1),
      expires=IIF(expires<=unixepoch(),unixepoch()+600,expires) RETURNING count`).bind(source).first<{ count: number }>();
    return Boolean(hits && hits.count <= limit);
  };

  if (action === 'policy') {
    return response(await readPolicy());
  }

  if (action === 'send-code') {
    const email = field('email').trim().toLowerCase();
    if (!isValidEmail(email)) return error('请输入正确的邮箱地址。');
    if (!await bumpRateLimit(20)) return error('尝试过多，十分钟后再试。', 429);
    const policy = await readPolicy();
    if (!policy.registerEnabled) return error('当前已暂停新账号注册。');

    const exists = await db.prepare('SELECT 1 AS found FROM auth_users WHERE username=?').bind(email).first();
    if (exists) return error('该邮箱已注册，请直接登录。');

    const existingCode = await db
      .prepare('SELECT sent_at AS sentAt FROM auth_email_codes WHERE email=?')
      .bind(email)
      .first<{ sentAt: number }>();
    const now = Math.floor(Date.now() / 1000);
    if (existingCode && now - existingCode.sentAt < EMAIL_CODE_COOLDOWN) {
      const wait = EMAIL_CODE_COOLDOWN - (now - existingCode.sentAt);
      return error(`发送过于频繁，请 ${wait} 秒后再试。`, 429);
    }

    const code = generateSixDigitCode();
    const sent = await sendVerificationEmail(env, email, code);
    if (!sent.ok) return error(sent.message, sent.status);

    const codeHash = await hash('otp:' + email + ':' + code);
    await db.batch([
      db.prepare(`INSERT INTO auth_email_codes(email,code_hash,expires,sent_at,attempts)
        VALUES(?,?,unixepoch()+?,unixepoch(),0)
        ON CONFLICT(email) DO UPDATE SET code_hash=excluded.code_hash,expires=excluded.expires,
        sent_at=excluded.sent_at,attempts=0`).bind(email, codeHash, EMAIL_CODE_TTL),
      db.prepare('DELETE FROM auth_email_codes WHERE expires<=unixepoch()'),
    ]);
    return response({ ok: true, cooldown: EMAIL_CODE_COOLDOWN, expiresIn: EMAIL_CODE_TTL });
  }

  if (action === 'claim') {
    const key = bearer(request);
    if (!key) return denied();
    const digest = await hash(key);
    // 轻量只读探测：等待授权期间零写入，避免轮询产生额外数据库写开销。
    const pending = await db.prepare(`SELECT u.id,u.username,u.admin,u.public_key AS publicKey,
      s.grant_box AS wrapped,s.device,s.device_id AS deviceId,s.approver_id AS approverId
      FROM auth_sessions s JOIN auth_users u ON u.id=s.user_id
      WHERE s.hash=? AND s.expires>unixepoch() AND s.grant_box IS NOT NULL`)
      .bind(digest)
      .first<{
        id: string;
        username: string;
        admin: number;
        publicKey: string;
        wrapped: string;
        device: string;
        deviceId: string | null;
        approverId: string | null;
      }>();
    if (!pending) return response({ pending: true });

    const claimedDeviceId = normalizeDeviceId(pending.deviceId ?? '') || deviceId;
    const claimedDevice = pending.device || device;
    const ipHash = await resolveClientIpHash(request);
    const approverId = pending.approverId ?? '';

    const statements: D1PreparedStatement[] = [
      db.prepare(`UPDATE auth_sessions
        SET grant_box=NULL,expires=unixepoch()+2592000,created=unixepoch(),
            ip_hash=?,device_id=CASE WHEN ?<>'' THEN ? ELSE device_id END
        WHERE hash=? AND expires>unixepoch() AND grant_box IS NOT NULL RETURNING id`)
        .bind(ipHash, claimedDeviceId, claimedDeviceId, digest),
    ];

    // 两层去重策略：
    // 1. 若该 device_id 已有历史会话，仅替换同一 device_id 的旧会话（绝不误伤同 IP 下其他已注册 device_id 的真机）；
    // 2. 若该 device_id 为首次出现（新设备、清缓存/无痕浏览器或旧版客户端），再回落按 (ip_hash, device) 去重，同时保护授权方自身。
    if (claimedDeviceId || ipHash) {
      if (claimedDeviceId && ipHash) {
        statements.push(
          db.prepare(`DELETE FROM auth_sessions
            WHERE user_id=? AND hash<>? AND grant_box IS NULL
              AND EXISTS(SELECT 1 FROM auth_sessions WHERE hash=? AND grant_box IS NULL)
              AND (
                (device_id<>'' AND device_id=?)
                OR (
                  NOT EXISTS(
                    SELECT 1 FROM auth_sessions
                    WHERE user_id=? AND hash<>? AND grant_box IS NULL AND device_id<>'' AND device_id=?
                  )
                  AND ip_hash<>'' AND ip_hash=? AND device=? AND id<>?
                )
              )`)
            .bind(
              pending.id, digest, digest,
              claimedDeviceId,
              pending.id, digest, claimedDeviceId,
              ipHash, claimedDevice, approverId,
            ),
        );
      } else if (claimedDeviceId) {
        statements.push(
          db.prepare(`DELETE FROM auth_sessions
            WHERE user_id=? AND hash<>? AND grant_box IS NULL
              AND EXISTS(SELECT 1 FROM auth_sessions WHERE hash=? AND grant_box IS NULL)
              AND device_id<>'' AND device_id=?`)
            .bind(pending.id, digest, digest, claimedDeviceId),
        );
      } else {
        statements.push(
          db.prepare(`DELETE FROM auth_sessions
            WHERE user_id=? AND hash<>? AND grant_box IS NULL
              AND EXISTS(SELECT 1 FROM auth_sessions WHERE hash=? AND grant_box IS NULL)
              AND ip_hash<>'' AND ip_hash=? AND device=? AND id<>?`)
            .bind(pending.id, digest, digest, ipHash, claimedDevice, approverId),
        );
      }
    }
    statements.push(
      db.prepare('DELETE FROM auth_sessions WHERE user_id=? AND expires<=unixepoch()').bind(pending.id),
    );

    const [activated] = await db.batch<{ id: string }>(statements);
    if (!activated?.results[0]) return response({ pending: true });
    return response({
      id: pending.id,
      username: pending.username,
      admin: pending.admin,
      publicKey: pending.publicKey,
      wrapped: pending.wrapped,
    });
  }

  if (['register', 'login', 'recover', 'reset'].includes(action ?? '')) {
    if (!isValidAccount(username)) return error('请输入正确的邮箱地址或 3 至 32 位用户名。');
    if (!await bumpRateLimit(30)) return error('尝试过多，十分钟后再试。', 429);

    if (action === 'recover' || action === 'reset') {
      if (!validSecret.test(recovery)) return denied();
      const recoveryHash = await hash(recovery);
      if (action === 'recover') {
        const row = await db.prepare('SELECT recovery_box AS wrapped FROM auth_users WHERE username=? AND recovery_hash=?')
          .bind(username, recoveryHash).first();
        return row ? response(row) : denied();
      }
      if (!wrapped || !validSecret.test(proof)) return denied();
      const reset = await db.prepare('UPDATE auth_users SET verifier=?,wrapped=? WHERE username=? AND recovery_hash=? RETURNING id')
        .bind(await hash(proof), wrapped, username, recoveryHash).first();
      return reset ? response({ ok: true }) : denied();
    }
    if (!validSecret.test(proof) || !validSecret.test(token)) return denied();
    const verifier = await hash(proof);

    if (action === 'register') {
      const policy = await readPolicy();
      if (!policy.registerEnabled) return error('当前已暂停新账号注册。');
      if (!field('publicKey') || !wrapped || !field('recoveryBox') || !validSecret.test(recovery)) {
        return error('请核对注册资料。');
      }

      const invite = field('invite').trim();
      const emailCode = field('emailCode').trim();

      // 邮箱验证开启时（默认），注册账号必须是有效邮箱并通过 6 位验证码校验
      let consumedEmail: string | null = null;
      if (policy.emailVerify) {
        if (!isValidEmail(username)) return error('请使用有效的邮箱地址注册。');
        if (!validOtp.test(emailCode)) return error('请输入 6 位邮箱验证码。');
        const codeRow = await db
          .prepare('SELECT code_hash AS codeHash,expires,attempts FROM auth_email_codes WHERE email=?')
          .bind(username)
          .first<{ codeHash: string; expires: number; attempts: number }>();
        const now = Math.floor(Date.now() / 1000);
        if (!codeRow || codeRow.expires <= now) {
          return error('验证码无效或已过期，请重新获取。');
        }
        if (codeRow.attempts >= EMAIL_CODE_MAX_ATTEMPTS) {
          return error('验证码错误次数过多，请重新获取验证码。', 429);
        }
        const expectedHash = await hash('otp:' + username + ':' + emailCode);
        if (codeRow.codeHash !== expectedHash) {
          await db.prepare('UPDATE auth_email_codes SET attempts=attempts+1 WHERE email=?').bind(username).run();
          return error('验证码错误，请核对后重试。');
        }
        consumedEmail = username;
      }

      if (invite) {
        if (invite.length < 16 || invite.length > 100) return error('请核对邀请码和注册资料。');
        const user = await db.prepare(`INSERT OR IGNORE INTO auth_users
          (id,username,admin,public_key,verifier,wrapped,recovery_hash,recovery_box,invite_hash)
          SELECT ?,?,admin,?,?,?,?,?,hash FROM auth_invites
          WHERE hash=? AND remaining>0 AND expires>unixepoch()
          AND (SELECT value FROM auth_config WHERE name='register')=1 RETURNING id`)
          .bind(crypto.randomUUID(), username, field('publicKey'), verifier, wrapped, await hash(recovery),
            field('recoveryBox'), await hash(invite)).first();
        if (!user) return error('该邮箱已注册、邀请码失效或已暂停注册。');
      } else {
        if (policy.inviteRequired) return error('当前需要邀请码才能注册。');
        const user = await db.prepare(`INSERT OR IGNORE INTO auth_users
          (id,username,admin,public_key,verifier,wrapped,recovery_hash,recovery_box,invite_hash)
          SELECT ?,?,0,?,?,?,?,?,''
          WHERE (SELECT value FROM auth_config WHERE name='register')=1
          AND COALESCE((SELECT value FROM auth_config WHERE name='invite_required'),0)=0 RETURNING id`)
          .bind(crypto.randomUUID(), username, field('publicKey'), verifier, wrapped, await hash(recovery),
            field('recoveryBox')).first();
        if (!user) {
          const latest = await readPolicy();
          if (!latest.registerEnabled) return error('当前已暂停新账号注册。');
          if (latest.inviteRequired) return error('当前需要邀请码才能注册。');
          return error(isValidEmail(username) ? '该邮箱已注册，请直接登录。' : '用户名已被使用，请换一个再试。');
        }
      }

      if (consumedEmail) {
        await db.prepare('DELETE FROM auth_email_codes WHERE email=?').bind(consumedEmail).run();
      }
    }

    const tokenHash = await hash(token);
    const ipHash = await resolveClientIpHash(request);
    const loginStatements: D1PreparedStatement[] = [
      db.prepare(`INSERT OR IGNORE INTO auth_sessions(hash,id,user_id,device,device_id,ip_hash,expires)
        SELECT ?,?,id,?,?,?,unixepoch()+2592000 FROM auth_users WHERE username=? AND verifier=? RETURNING id`)
        .bind(tokenHash, sessionId, device, deviceId, ipHash, username, verifier),
      db.prepare(`SELECT id,username,admin,public_key AS publicKey,wrapped FROM auth_users
        WHERE username=? AND verifier=?`).bind(username, verifier),
    ];

    if (deviceId && ipHash) {
      loginStatements.push(
        db.prepare(`DELETE FROM auth_sessions
          WHERE user_id=(SELECT id FROM auth_users WHERE username=?)
            AND hash<>? AND grant_box IS NULL
            AND EXISTS(SELECT 1 FROM auth_sessions WHERE hash=?)
            AND (
              (device_id<>'' AND device_id=?)
              OR (
                NOT EXISTS(
                  SELECT 1 FROM auth_sessions
                  WHERE user_id=(SELECT id FROM auth_users WHERE username=?)
                    AND hash<>? AND grant_box IS NULL AND device_id<>'' AND device_id=?
                )
                AND ip_hash<>'' AND ip_hash=? AND device=?
              )
            )`)
          .bind(username, tokenHash, tokenHash, deviceId, username, tokenHash, deviceId, ipHash, device),
      );
    } else if (deviceId) {
      loginStatements.push(
        db.prepare(`DELETE FROM auth_sessions
          WHERE user_id=(SELECT id FROM auth_users WHERE username=?)
            AND hash<>? AND grant_box IS NULL
            AND EXISTS(SELECT 1 FROM auth_sessions WHERE hash=?)
            AND device_id<>'' AND device_id=?`)
          .bind(username, tokenHash, tokenHash, deviceId),
      );
    } else if (ipHash) {
      loginStatements.push(
        db.prepare(`DELETE FROM auth_sessions
          WHERE user_id=(SELECT id FROM auth_users WHERE username=?)
            AND hash<>? AND grant_box IS NULL
            AND EXISTS(SELECT 1 FROM auth_sessions WHERE hash=?)
            AND ip_hash<>'' AND ip_hash=? AND device=?`)
          .bind(username, tokenHash, tokenHash, ipHash, device),
      );
    }
    loginStatements.push(
      db.prepare('DELETE FROM auth_attempts WHERE expires<=unixepoch()'),
      db.prepare('DELETE FROM auth_sessions WHERE user_id=(SELECT id FROM auth_users WHERE username=?) AND expires<=unixepoch()').bind(username),
    );
    const [issued, user] = await db.batch(loginStatements);
    return issued!.results[0] ? response(user!.results[0]) : denied();
  }

  const account = await authenticate(request, env);
  if (!account) return denied();
  switch (action) {
    case 'delete': {
      if (username !== account.username || !validSecret.test(proof) || data.confirm !== true) {
        return error('请输入当前账号和密码，确认注销。');
      }
      const removed = await db.prepare(`DELETE FROM auth_users WHERE id=? AND verifier=?
        AND EXISTS(SELECT 1 FROM auth_sessions WHERE id=? AND expires>unixepoch()) RETURNING id`)
        .bind(account.id, await hash(proof), account.sessionId).first();
      return removed ? response({ ok: true }) : error('密码错误或登录已过期。', 403);
    }
    case 'rotate': {
      if (!validSecret.test(proof) || !validSecret.test(recovery) || !wrapped || !field('recoveryBox')) {
        return error('新凭据格式错误。');
      }
      // The verifier update trigger also signs out every existing device.
      const changed = await db.prepare(`UPDATE auth_users SET verifier=?,wrapped=?,recovery_hash=?,recovery_box=?
        WHERE id=? AND EXISTS(SELECT 1 FROM auth_sessions WHERE id=? AND expires>unixepoch()) RETURNING id`)
        .bind(await hash(proof), wrapped, await hash(recovery), field('recoveryBox'), account.id, account.sessionId).first();
      return changed ? response({ ok: true }) : denied();
    }
    case 'devices': {
      const devices = await db.prepare(`SELECT id,device,device_id AS deviceId,created,expires FROM auth_sessions
        WHERE user_id=? AND expires>unixepoch() AND grant_box IS NULL ORDER BY created DESC`).bind(account.id).all();
      const policy = account.admin ? await readPolicy() : { registerEnabled: false, emailVerify: true, inviteRequired: false };
      return response({
        devices: devices.results,
        current: account.sessionId,
        enabled: policy.registerEnabled,
        emailVerify: policy.emailVerify,
        inviteRequired: policy.inviteRequired,
      });
    }
    case 'revoke':
      await db.prepare('DELETE FROM auth_sessions WHERE user_id=? AND id=?')
        .bind(account.id, field('id') || account.sessionId).run();
      break;
    case 'approve': {
      if (!validSecret.test(field('digest')) || !wrapped) return denied();
      const approveStatements: D1PreparedStatement[] = [
        db.prepare('DELETE FROM auth_sessions WHERE user_id=? AND expires<=unixepoch()').bind(account.id),
      ];
      if (deviceId) {
        approveStatements.push(
          db.prepare(`DELETE FROM auth_sessions WHERE user_id=? AND grant_box IS NOT NULL AND device_id=?`)
            .bind(account.id, deviceId),
        );
      }
      approveStatements.push(
        db.prepare(`INSERT OR IGNORE INTO auth_sessions(hash,id,user_id,device,device_id,approver_id,expires,grant_box)
          SELECT ?,?,user_id,?,?,?,unixepoch()+120,? FROM auth_sessions WHERE id=? AND expires>unixepoch() RETURNING id`)
          .bind(field('digest'), sessionId, device, deviceId, account.sessionId, wrapped, account.sessionId),
      );
      const results = await db.batch<{ id: string }>(approveStatements);
      const inserted = results.at(-1)?.results[0];
      if (!inserted) return error('此设备已授权或会话过期。');
      break;
    }
    case 'invite': {
      if (!account.admin) return error('仅管理员可邀请注册。', 403);
      const days = Number(data.days);
      const uses = Number(data.uses);
      if (!Number.isInteger(days) || days < 1 || days > 30 || !Number.isInteger(uses) || uses < 1 || uses > 50) {
        return error('有效期为 1～30 天，可用次数为 1～50 次。');
      }
      const invite = crypto.randomUUID();
      await db.prepare('INSERT INTO auth_invites(hash,remaining,expires) VALUES(?,?,unixepoch()+?)')
        .bind(await hash(invite), uses, days * 86400).run();
      return response({ invite });
    }
    case 'registration': {
      if (!account.admin) return error('仅管理员可修改。', 403);
      const statements: D1PreparedStatement[] = [];
      if (typeof data.enabled === 'boolean') {
        statements.push(db.prepare("INSERT INTO auth_config(name,value) VALUES('register',?) ON CONFLICT(name) DO UPDATE SET value=excluded.value").bind(data.enabled ? 1 : 0));
      }
      if (typeof data.emailVerify === 'boolean') {
        statements.push(db.prepare("INSERT INTO auth_config(name,value) VALUES('email_verify',?) ON CONFLICT(name) DO UPDATE SET value=excluded.value").bind(data.emailVerify ? 1 : 0));
      }
      if (typeof data.inviteRequired === 'boolean') {
        statements.push(db.prepare("INSERT INTO auth_config(name,value) VALUES('invite_required',?) ON CONFLICT(name) DO UPDATE SET value=excluded.value").bind(data.inviteRequired ? 1 : 0));
      }
      if (!statements.length) return error('请指定需要修改的注册设置。');
      await db.batch(statements);
      break;
    }
    default: return error('未知操作', 404);
  }
  return response({ ok: true });
}
