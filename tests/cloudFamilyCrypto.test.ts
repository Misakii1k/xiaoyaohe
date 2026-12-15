import { expect, it, vi } from 'vitest';
import { api } from '../src/cloud/api';
import {
  decode,
  isQuiet,
  send,
  snapshot,
  type Member,
  type Post,
  type Session,
} from '../src/cloud/familyData';
import { listLogsByRange } from '../src/db/local';
vi.mock('../src/cloud/api', () => ({ api: vi.fn() }));
vi.mock('../src/db/local', () => ({
  listMeds: async () => [
    { id: 'a', name: '共享', amountPerDose: '1片' },
    { id: 'b', name: '私有', amountPerDose: '3粒' },
  ],
  listLogsByDay: async () => [],
  listScheduleRevisions: async () => [],
  listLogsByRange: vi.fn(async () => [
    { medId: 'a', status: 'taken', dueAt: 10 },
    { medId: 'b', status: 'skipped', dueAt: 20 },
  ]),
}));
vi.mock('../src/ai/secretStore', () => ({}));
it('默认不读取历史，允许后仅分享选中药品的历史记录', async () => {
  expect((await snapshot(['a'])).meds[0]?.history).toBeUndefined();
  expect(listLogsByRange).not.toHaveBeenCalled();
  const card = await snapshot(['a'], true);
  expect(card.meds).toHaveLength(1);
  expect(card.meds[0]?.history).toEqual([{ due: 10, state: 'taken' }]);
});
async function account(id: string): Promise<Session> {
  const pair = await crypto.subtle.generateKey({ name: 'ECDH', namedCurve: 'P-256' }, true, ['deriveBits']);
  return {
    id,
    username: id,
    admin: false,
    key: '',
    token: 'test',
    publicKey: Buffer.from(await crypto.subtle.exportKey('raw', pair.publicKey)).toString('base64url'),
    privateKey: Buffer.from(await crypto.subtle.exportKey('pkcs8', pair.privateKey)).toString('base64url'),
  };
}
function member(person: Session): Member {
  return {
    uid: person.id,
    username: person.username,
    publicKey: person.publicKey,
    scope: 'scope',
    family: 'family',
    name: '家庭',
    owner: 'a',
    rights: 1,
  };
}
it('家庭消息只能由对应成员在原家庭按原消息类型解密', async () => {
  const [a, b, c] = await Promise.all(['a', 'b', 'c'].map(account));
  const content = { text: '仅收件人可见' };
  await send(a, member(b), 'nudge', content);
  const post = vi.mocked(api).mock.calls[0]![1] as Post;
  expect(post.body).not.toContain(content.text);
  expect(await decode(b, member(a), post)).toEqual(content);
  await expect(decode(c, member(a), post)).rejects.toThrow();
  await expect(decode(b, { ...member(a), family: 'other' }, post)).rejects.toThrow();
  await expect(decode(b, member(a), { ...post, kind: 'taken' })).rejects.toThrow();
});
it('免打扰支持跨天和同日，截止时间恢复通知', () => {
  expect(isQuiet('23:00', '22:00', '08:00')).toBe(true);
  expect(isQuiet('07:59', '22:00', '08:00')).toBe(true);
  expect(isQuiet('08:00', '22:00', '08:00')).toBe(false);
  expect(isQuiet('13:00', '12:00', '14:00')).toBe(true);
  expect(isQuiet('13:00', '12:00', '12:00')).toBe(false);
});
