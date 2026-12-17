import type { Env } from './types';
import { notify } from './live';

interface Entry { rev: number; stamp: string; size: number; id: string }
const fail = (error: string, status = 400) => Response.json({ error }, { status });
const chunkSize = 800000;
const lifetime = 30 * 86400000;

export async function handleSync(request: Request, env: Env, owner: string, ctx: ExecutionContext) {
  const path = new URL(request.url).pathname;
  const { id, rev, data, cursor, skipRevs } = await request.json<Record<string, unknown>>();
  const db = env.DB;
  const sql = (query: string, ...args: (number | string)[]) => db.prepare(query).bind(...args);
  const cutoff = Date.now() - lifetime;
  const expire = sql('DELETE FROM sync_records WHERE backup=1 AND time<?', cutoff);
  async function read(entry: Entry) {
    const parts = await sql('SELECT data FROM sync_chunks WHERE stamp=? ORDER BY part', entry.stamp).raw<[string]>();
    const value = parts.flat().join('');
    if (value.length !== entry.size) throw new Error('revision_changed');
    return value;
  }
  if (path === '/sync/pull') {
    if (typeof cursor !== 'number' || !Number.isSafeInteger(cursor) || cursor < 0) return fail('进度无效');
    const skip = new Set<number>();
    if (Array.isArray(skipRevs)) {
      for (const value of skipRevs.slice(0, 200)) {
        if (typeof value === 'number' && Number.isSafeInteger(value) && value > cursor) skip.add(value);
      }
    }
    const rows = await sql('SELECT rev,id,stamp,size FROM sync_records WHERE owner=? AND backup=0 AND rev>? ORDER BY rev LIMIT 41',
      owner, cursor).all<Entry>();
    const items = [];
    let bytes = 0;
    let scanned = 0;
    let nextCursor = cursor;
    for (const row of rows.results) {
      if (scanned === 40) break;
      if (skip.has(row.rev)) {
        scanned += 1;
        nextCursor = row.rev;
        continue;
      }
      if (items.length === 20 || (bytes && bytes + row.size > 2000000)) break;
      items.push({ rev: row.rev, id: row.id, data: await read(row) });
      bytes += row.size;
      scanned += 1;
      nextCursor = row.rev;
    }
    return Response.json({ items, cursor: nextCursor, more: rows.results.length > scanned });
  }
  if (path === '/sync/list') {
    await expire.run();
    const items = await sql('SELECT id,time FROM sync_records WHERE owner=? AND backup=1 ORDER BY time DESC', owner).all();
    const stats = await sql(`SELECT COALESCE(SUM(size),0) AS used,
      COALESCE((SELECT capacity FROM sync_limits WHERE owner=?),50000000) AS capacity FROM sync_records WHERE owner=?`,
      owner, owner).first<{used:number;capacity:number}>();
    return Response.json({ items: items.results, used: stats!.used, limit: stats!.capacity });
  }
  if (path === '/sync/restore' || path === '/sync/delete') {
    if (typeof id !== 'string') return fail('请选择备份');
    if (path === '/sync/delete') {
      await sql('DELETE FROM sync_records WHERE owner=? AND backup=1 AND id=?', owner, id).run();
      return Response.json({ ok: true });
    }
    const row = await sql('SELECT * FROM sync_records WHERE owner=? AND backup=1 AND id=? AND time>=?', owner, id, cutoff).first<Entry>();
    return row ? Response.json({ data: await read(row) }) : fail('备份已失效', 404);
  }
  const backup = path === '/sync/backup';
  if (!backup && path !== '/sync/push') return fail('未知操作', 404);
  if (typeof data !== 'string' || data.length > 20000000 || data.length < 38 || /[^a-zA-Z0-9_-]/.test(data)) {
    return fail('密文无效或超过 20 MB');
  }
  const key = backup ? crypto.randomUUID() : id;
  const version = backup ? 0 : rev;
  if (typeof key !== 'string' || (!backup && !/^[a-f0-9]{64}$/.test(key)) ||
      typeof version !== 'number' || !Number.isSafeInteger(version) || version < 0) return fail('记录无效');
  const stamp = crypto.randomUUID();
  // Conditional insert and all chunks commit together. A stale writer inserts nothing.
  const statements = [expire, sql(`INSERT INTO sync_records(owner,id,backup,size,time,stamp)
    SELECT ?,?,?,?,?,? WHERE COALESCE((SELECT rev FROM sync_records WHERE owner=? AND id=?),0)=? RETURNING rev`,
    owner, key, Number(backup), data.length, Date.now(), stamp, owner, key, version)];
  for (let offset = 0; offset < data.length; offset += chunkSize) {
    statements.push(sql(`INSERT INTO sync_chunks(stamp,part,data)
      SELECT stamp,?,? FROM sync_records WHERE stamp=?`, offset / chunkSize, data.slice(offset, offset + chunkSize), stamp));
  }
  const result = await db.batch<{rev:number}>(statements);
  const written = result[1].results[0];
  if (!written) return Response.json({ conflict: true, rev: version });
  if (backup) return Response.json({ id: key });
  ctx.waitUntil(notify(env, owner, 'sync'));
  return Response.json({ conflict: false, rev: written.rev });
}
