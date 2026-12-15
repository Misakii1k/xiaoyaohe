import type { Env } from './types';
import { notify } from './live';

const reject = (error: string, status = 400) => Response.json({ error }, { status });
const forbidden = () => reject('家庭权限不足或成员已退出', 403);
const success = () => Response.json({ ok: true });

async function digest(code: string) {
  const bytes = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(code));
  return btoa(String.fromCharCode(...new Uint8Array(bytes)))
    .replaceAll('+', '-')
    .replaceAll('/', '_')
    .replace(/=+$/, '');
}

// rights bits: reminders, delegated check-ins, invitation management. Only the owner can grant rights.
export async function handleFamily(request: Request, env: Env, user: { id: string }) {
  const path = new URL(request.url).pathname.split('/').pop();
  const uid = user.id;
  const db = env.DB;
  const sql = (query: string, ...args: (string | number)[]) => db.prepare(query).bind(...args);
  const data = await request.json<Record<string, unknown>>().catch(() => null);
  if (!data || typeof data !== 'object') return reject('请求无效');
  const { family, recipient, name, rights, kind, body, code } = data;
  if (path === 'list') {
    const members = await sql(
      `SELECT f.id family, f.name, f.owner, m.uid, m.rights, u.username, u.public_key publicKey,
      a.epoch || b.epoch scope
      FROM family_members mine JOIN families f ON mine.family=f.id JOIN family_members m ON m.family=f.id
      JOIN family_grants a ON a.family=f.id AND a.uid=mine.uid
      JOIN family_grants b ON b.family=f.id AND b.uid=m.uid
      JOIN auth_users u ON m.uid=u.id WHERE mine.uid=? ORDER BY f.id,m.uid`,
      uid,
    ).all();
    return Response.json({ members: members.results });
  }
  if (path === 'inbox') {
    const posts = await sql(
      `SELECT seq,family,sender,kind,body,created FROM family_posts
      WHERE recipient=? AND kind!='share' ORDER BY seq DESC LIMIT 60`,
      uid,
    ).all();
    return Response.json({ posts: posts.results });
  }
  if (path === 'create') {
    if (typeof name !== 'string' || !name.trim() || name.length > 24) return reject('家庭名限 1 至 24 字');
    const id = crypto.randomUUID();
    const result = await db.batch([
      sql(
        'INSERT INTO families SELECT ?,?,? WHERE (SELECT count(*) FROM family_members WHERE uid=?)<10',
        id,
        uid,
        name.trim(),
        uid,
      ),
      sql('INSERT INTO family_members SELECT id,owner,7 FROM families WHERE id=?', id),
    ]);
    return result[0]?.meta.changes ? success() : reject('最多可加入 10 个家庭');
  }
  if (path === 'join') {
    if (typeof code !== 'string' || code.length > 100) return reject('邀请码无效');
    const hash = await digest(code.trim());
    const [joined] = await db.batch([
      sql(
        `INSERT OR IGNORE INTO family_members(family,uid)
        SELECT i.family,? FROM family_invites i JOIN family_members m ON m.family=i.family AND m.uid=i.issuer
        WHERE i.hash=? AND i.expires>unixepoch() AND (m.rights & 4)!=0
        AND (SELECT count(*) FROM family_members WHERE family=i.family)<20
        AND (SELECT count(*) FROM family_members WHERE uid=?)<10`,
        uid,
        hash,
        uid,
      ),
      sql('DELETE FROM family_invites WHERE hash=? AND changes()=1', hash),
    ]);
    return joined?.meta.changes ? success() : reject('邀请失效、已加入或成员已满');
  }
  if (typeof family !== 'string') return forbidden();
  const access = await sql(
    `SELECT f.owner,m.rights FROM families f JOIN family_members m ON f.id=m.family
    WHERE f.id=? AND m.uid=?`,
    family,
    uid,
  ).first<{ owner: string; rights: number }>();
  if (!access) return forbidden();
  if (path === 'invite') {
    if (!(access.rights & 4)) return forbidden();
    const invite = crypto.randomUUID();
    const hash = await digest(invite);
    await db.batch([
      sql('DELETE FROM family_invites WHERE family=? AND issuer=?', family, uid),
      sql(
        `INSERT INTO family_invites SELECT ?,family,uid,unixepoch()+604800 FROM family_members
        WHERE family=? AND uid=? AND (rights & 4)!=0`,
        hash,
        family,
        uid,
      ),
      sql(
        `INSERT INTO auth_invites(hash,admin,remaining,expires)
        SELECT hash,0,1,expires FROM family_invites WHERE hash=?`,
        hash,
      ),
    ]);
    return Response.json({ invite });
  }
  if (path === 'dissolve' && access.owner === uid) {
    await sql('DELETE FROM families WHERE id=? AND owner=?', family, uid).run();
    return success();
  }
  if (typeof recipient !== 'string' || recipient.length > 100) return reject('未选择成员');
  if (path === 'remove' && recipient !== access.owner && (uid === access.owner || uid === recipient)) {
    await sql('DELETE FROM family_members WHERE family=? AND uid=?', family, recipient).run();
    return success();
  }
  if (path === 'grant' && uid === access.owner && recipient !== uid) {
    if (typeof rights !== 'number' || !Number.isInteger(rights) || rights < 0 || rights > 7)
      return reject('权限无效');
    await db.batch([
      sql('UPDATE family_members SET rights=? WHERE family=? AND uid=?', rights, family, recipient),
      sql('DELETE FROM family_invites WHERE family=? AND issuer=? AND (? & 4)=0', family, recipient, rights),
    ]);
    return success();
  }
  if (recipient === uid) return forbidden();
  if (path === 'view') {
    const post = await sql(
      `SELECT seq,family,sender,kind,body,created FROM family_posts
      WHERE family=? AND sender=? AND recipient=? AND kind='share'`,
      family,
      recipient,
      uid,
    ).first();
    return Response.json({ post });
  }
  const removeShare = sql(
    `DELETE FROM family_posts WHERE family=? AND sender=? AND recipient=? AND kind='share'`,
    family,
    uid,
    recipient,
  );
  if (path === 'unshare') {
    await removeShare.run();
    return success();
  }
  if (
    path !== 'send' ||
    typeof kind !== 'string' ||
    !['share', 'nudge', 'taken', 'reply'].includes(kind) ||
    typeof body !== 'string' ||
    body.length > (kind === 'share' ? 100000 : 2000) ||
    !/^[A-Za-z0-9_=-]{40,}$/.test(body)
  ) {
    return reject('消息格式或长度有误');
  }
  const required = kind === 'taken' ? 2 : kind === 'nudge' ? 1 : 0;
  if ((access.rights & required) !== required) return forbidden();
  const insert = sql(
    `INSERT INTO family_posts(family,sender,recipient,kind,body)
    SELECT family,uid,?,?,? FROM family_members WHERE family=? AND uid=? AND (rights & ?)=?
    AND EXISTS(SELECT 1 FROM family_grants a JOIN family_grants b ON a.family=b.family
      WHERE a.family=? AND a.uid=? AND b.uid=? AND (a.epoch || b.epoch)=?)`,
    recipient,
    kind,
    body,
    family,
    uid,
    required,
    required,
    family,
    uid,
    recipient,
    typeof data.scope === 'string' ? data.scope : '',
  );
  const trim = sql(
    `DELETE FROM family_posts WHERE seq IN
    (SELECT seq FROM family_posts WHERE recipient=? AND kind!='share' ORDER BY seq DESC LIMIT -1 OFFSET 60)`,
    recipient,
  );
  const result = await db.batch(kind === 'share' ? [removeShare, insert] : [insert, trim]);
  if (!result[kind === 'share' ? 1 : 0]?.meta.changes) return forbidden();
  if (kind !== 'share') await notify(env, recipient, 'family').catch(() => {});
  return success();
}
