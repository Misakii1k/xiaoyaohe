import type { Env } from './types';

interface Account { id: string; username: string; admin: boolean; sessionId: string }
const validSecret = /^[\w-]{43}$/;
const error = (message: string, status = 400) => Response.json({ error: message }, { status });
const denied = () => error('凭据无效或已过期，请重新登录。', 401);

async function hash(value: string) {
  const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(value));
  return btoa(String.fromCharCode(...new Uint8Array(digest))).replaceAll('+', '-').replaceAll('/', '_').slice(0, -1);
}

function bearer(request: Request) {
  return /^Bearer ([\w-]{43})$/.exec(request.headers.get('Authorization') ?? '')?.[1];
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
  const username = field('username');
  const device = field('device').slice(0, 50) || '其他设备';
  const proof = field('proof');
  const recovery = field('recovery');
  const wrapped = field('wrapped');
  const token = field('token');
  const response = (payload: unknown) => Response.json(payload);
  const sessionId = crypto.randomUUID();

  if (action === 'claim') {
    const key = bearer(request);
    if (!key) return denied();
    const digest = await hash(key);
    // Consume the one-time transfer and activate the new session atomically.
    const [pending] = await db.batch([
      db.prepare(`SELECT u.id,u.username,u.admin,u.public_key AS publicKey,s.grant_box AS wrapped
        FROM auth_sessions s JOIN auth_users u ON u.id=s.user_id
        WHERE s.hash=? AND s.expires>unixepoch() AND s.grant_box IS NOT NULL`).bind(digest),
      db.prepare(`UPDATE auth_sessions SET grant_box=NULL,expires=unixepoch()+2592000
        WHERE hash=? AND expires>unixepoch() AND grant_box IS NOT NULL`).bind(digest),
    ]);
    return response(pending!.results[0] ?? { pending: true });
  }

  if (['register', 'login', 'recover', 'reset'].includes(action ?? '')) {
    if (!/^[\p{L}\p{N}_.-]{3,32}$/u.test(username)) return error('用户名限 3 至 32 个文字、数字、点、横线或下划线');
    const source = await hash(request.headers.get('CF-Connecting-IP') ?? 'local');
    const hits = await db.prepare(`INSERT INTO auth_attempts VALUES (?,1,unixepoch()+600)
      ON CONFLICT(source) DO UPDATE SET count=IIF(expires<=unixepoch(),1,count+1),
      expires=IIF(expires<=unixepoch(),unixepoch()+600,expires) RETURNING count`).bind(source).first<{ count: number }>();
    if (!hits || hits.count > 30) return error('尝试过多，十分钟后再试。', 429);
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
      const invite = field('invite').trim();
      if (invite.length < 16 || invite.length > 100 || !field('publicKey') || !wrapped ||
          !field('recoveryBox') || !validSecret.test(recovery)) return error('请核对邀请码和注册资料。');
      const user = await db.prepare(`INSERT OR IGNORE INTO auth_users
        (id,username,admin,public_key,verifier,wrapped,recovery_hash,recovery_box,invite_hash)
        SELECT ?,?,admin,?,?,?,?,?,hash FROM auth_invites
        WHERE hash=? AND remaining>0 AND expires>unixepoch()
        AND (SELECT value FROM auth_config WHERE name='register')=1 RETURNING id`)
        .bind(crypto.randomUUID(), username, field('publicKey'), verifier, wrapped, await hash(recovery),
          field('recoveryBox'), await hash(invite)).first();
      if (!user) return error('用户名已使用、邀请码失效或已暂停注册。');
    }
    const [issued, user] = await db.batch([
      db.prepare(`INSERT OR IGNORE INTO auth_sessions(hash,id,user_id,device,expires)
        SELECT ?,?,id,?,unixepoch()+2592000 FROM auth_users WHERE username=? AND verifier=? RETURNING id`)
        .bind(await hash(token), sessionId, device, username, verifier),
      db.prepare(`SELECT id,username,admin,public_key AS publicKey,wrapped FROM auth_users
        WHERE username=? AND verifier=?`).bind(username, verifier),
      db.prepare('DELETE FROM auth_attempts WHERE expires<=unixepoch()'),
      db.prepare('DELETE FROM auth_sessions WHERE user_id=(SELECT id FROM auth_users WHERE username=?) AND expires<=unixepoch()').bind(username),
    ]);
    return issued!.results[0] ? response(user!.results[0]) : denied();
  }

  const account = await authenticate(request, env);
  if (!account) return denied();
  switch (action) {
    case 'delete': {
      if (username !== account.username || !validSecret.test(proof) || data.confirm !== true) {
        return error('请输入当前用户名和密码，确认注销。');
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
      const devices = await db.prepare(`SELECT id,device,created,expires FROM auth_sessions
        WHERE user_id=? AND expires>unixepoch() ORDER BY created DESC`).bind(account.id).all();
      const enabled = account.admin && await db.prepare("SELECT value FROM auth_config WHERE name='register'").first<{ value: number }>();
      return response({ devices: devices.results, current: account.sessionId, enabled: Boolean(enabled && enabled.value) });
    }
    case 'revoke':
      await db.prepare('DELETE FROM auth_sessions WHERE user_id=? AND id=?')
        .bind(account.id, field('id') || account.sessionId).run();
      break;
    case 'approve': {
      if (!validSecret.test(field('digest')) || !wrapped) return denied();
      const inserted = await db.prepare(`INSERT OR IGNORE INTO auth_sessions(hash,id,user_id,device,expires,grant_box)
        SELECT ?,?,user_id,?,unixepoch()+120,? FROM auth_sessions WHERE id=? AND expires>unixepoch() RETURNING id`)
        .bind(field('digest'), sessionId, device, wrapped, account.sessionId).first();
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
    case 'registration':
      if (!account.admin) return error('仅管理员可修改。', 403);
      await db.prepare("UPDATE auth_config SET value=? WHERE name='register'").bind(data.enabled === true ? 1 : 0).run();
      break;
    default: return error('未知操作', 404);
  }
  return response({ ok: true });
}
