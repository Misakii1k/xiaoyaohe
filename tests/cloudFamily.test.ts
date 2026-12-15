import { readFileSync } from 'node:fs';
import { DatabaseSync } from 'node:sqlite';
import { describe, expect, it, vi } from 'vitest';
import { handleFamily } from '../cloud/family';
import type { Env } from '../cloud/types';

vi.mock('../cloud/live', () => ({ notify: async () => {} }));

function fixture() {
  const db = new DatabaseSync(':memory:');
  db.exec(readFileSync('cloud/auth.sql', 'utf8'));
  db.exec(readFileSync('cloud/family.sql', 'utf8'));
  const register = (id: string, hash = '') =>
    db
      .prepare(
        "INSERT INTO auth_users (id,username,admin,public_key,verifier,wrapped,recovery_hash,recovery_box,invite_hash) VALUES (?,?,0,'pk','verifier','box','rh','rb',?)",
      )
      .run(id, id, hash);
  for (const id of ['owner', 'peer', 'other']) register(id);
  const env = {
    DB: {
      prepare: (query: string) => ({
        bind: (...args: string[]) => ({
          run: () => ({ meta: db.prepare(query).run(...args) }),
          first: () => db.prepare(query).get(...args),
          all: () => ({ results: db.prepare(query).all(...args) }),
        }),
      }),
      batch: (statements: { run: () => unknown }[]) => statements.map((s) => s.run()),
    },
  } as unknown as Env;
  const call = (id: string, path: string, body = {}) =>
    handleFamily(
      new Request('https://example.test/family/' + path, { method: 'POST', body: JSON.stringify(body) }),
      env,
      { id },
    );
  return { db, call, register };
}

describe('家庭云端访问控制', () => {
  it('邀请码只可用一次，代打卡需授权，撤销成员会清理消息和未用邀请', async () => {
    const { db, call } = fixture();
    expect((await call('owner', 'create', { name: '一家人' })).ok).toBe(true);
    const { members } = await (await call('owner', 'list')).json();
    const family = members[0].family;
    const { invite: code } = await (await call('owner', 'invite', { family })).json();
    expect((await call('peer', 'join', { code })).ok).toBe(true);
    expect((await call('other', 'join', { code })).ok).toBe(false);
    const peers = await (await call('peer', 'list')).json();
    const scope = peers.members.find((m: { uid: string }) => m.uid === 'owner').scope;
    const msg = { family, recipient: 'owner', scope, kind: 'taken', body: 'a'.repeat(60) };
    expect((await call('peer', 'send', msg)).status).toBe(403);
    const member = { family, recipient: 'peer', rights: 6 };
    expect((await call('peer', 'grant', member)).ok).toBe(false);
    expect((await call('owner', 'grant', member)).ok).toBe(true);
    expect((await call('peer', 'send', msg)).ok).toBe(true);
    expect((await call('other', 'send', msg)).ok).toBe(false);
    expect((await call('peer', 'invite', { family })).ok).toBe(true);
    expect((await call('owner', 'remove', member)).ok).toBe(true);
    expect(db.prepare('SELECT * FROM auth_invites').all()).toHaveLength(0);
    expect(db.prepare('SELECT * FROM family_posts').all()).toHaveLength(0);
    const invitation = await (await call('owner', 'invite', { family })).json();
    await call('peer', 'join', { code: invitation.invite });
    await call('owner', 'grant', member);
    expect((await call('peer', 'send', msg)).status).toBe(403);
    db.close();
  });
  it('注册邀请原子加入家庭并只授权发送提醒', async () => {
    const { db, call, register } = fixture();
    await call('owner', 'create', { name: '家庭' });
    const family = db.prepare('SELECT id FROM families').get()?.id;
    await call('owner', 'invite', { family });
    const hash = db.prepare('SELECT hash FROM auth_invites').get()?.hash;
    register('new', String(hash));
    expect(db.prepare('SELECT rights FROM family_members WHERE uid=?').get('new')?.rights).toBe(1);
    expect(db.prepare('SELECT * FROM family_invites').all()).toHaveLength(0);
    db.close();
  });
});
