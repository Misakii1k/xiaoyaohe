import { openDB } from 'idb';
import { api } from './api';
import { getSession } from './auth';
import { hashLanPayload } from '../sync/lan/entities';
import { applyChanges, collect, decode, encode, type Category, type Change, type Doc, type Options } from './syncData';
import { choose, equal, mergeBundle, SyncConflict } from './syncMerge';

type Account = NonNullable<Awaited<ReturnType<typeof getSession>>>;
type RecordVersion = { id: string; data: string; rev: number };
type Page = { cursor: number; more: boolean; items: RecordVersion[] };
type Payload = { kind: Category; doc?: Doc };
type State = { cursor: number; remote: Record<string, RecordVersion>; base: Record<string, string> };
export type Resolution = { id: string; rev: number; localHash: string; keepLocal: boolean };
export interface Conflict {
  local?: Doc;
  remote?: Doc;
  reason: string;
  version: Omit<Resolution, 'keepLocal'>;
}
export interface Listing {
  items: { id: string; time: number }[];
  used: number;
  limit: number;
}

const encoder = new TextEncoder();
const owner = 'medbox.sync.owner';

export function optionsFor(user: Account): Options {
  return {
    auto: true, daily: true, wifi: false, medicine: true, periods: true, photos: true, profile: true,
    appearance: false, chats: false, providers: false, secrets: false,
    ...JSON.parse(localStorage.getItem('medbox.sync.options.' + user.id) ?? '{}'),
  };
}

export function waitForWifi(options: Options): boolean {
  if (!options.wifi || !options.photos) return false;
  const network = (navigator as Navigator & { connection?: { type?: string } }).connection;
  return network?.type !== 'wifi';
}

async function check(user: Account, options: Options) {
  if ((await getSession())?.token !== user.token || !equal(options, optionsFor(user))) {
    throw new Error('账号或设置已改变，请重新同步');
  }
  const previous = localStorage.getItem(owner);
  if (previous && previous !== user.id) throw new Error('本机药箱已关联其他账号，请先切回原账号');
  localStorage.setItem(owner, user.id);
}

export async function cipher(user: Pick<Account, 'key' | 'id'>) {
  const key = await crypto.subtle.importKey('raw', decode(user.key), 'AES-GCM', false, ['encrypt', 'decrypt']);
  const aad = (id: string) => encoder.encode(JSON.stringify(['medbox.sync.v1', user.id, id]));
  return {
    async seal(id: string, value: unknown) {
      let bytes: Uint8Array<ArrayBuffer> = encoder.encode(JSON.stringify(value));
      if (bytes.length > 2048 && typeof CompressionStream !== 'undefined' && typeof DecompressionStream !== 'undefined') {
        const compressed = new Blob([bytes]).stream().pipeThrough(new CompressionStream('gzip'));
        bytes = new Uint8Array(await new Response(compressed).arrayBuffer());
      }
      const iv = crypto.getRandomValues(new Uint8Array(12));
      const encrypted = await crypto.subtle.encrypt({ name: 'AES-GCM', iv, additionalData: aad(id) }, key, bytes);
      const packed = new Uint8Array(12 + encrypted.byteLength);
      packed.set(iv);
      packed.set(new Uint8Array(encrypted), 12);
      if (packed.length > 14_900_000) throw new Error('单次上传超过 20 MB，请先减少照片或对话数量');
      return encode(packed).replaceAll('+', '-').replaceAll('/', '_').replace(/=+$/, '');
    },
    async open<T>(id: string, data: string): Promise<T> {
      const bytes = decode(data);
      const plain = await crypto.subtle.decrypt({
        name: 'AES-GCM', iv: bytes.slice(0, 12), additionalData: aad(id),
      }, key, bytes.slice(12));
      const raw = new Uint8Array(plain);
      if (raw[0] === 31 && raw[1] === 139) {
        const inflated = new Blob([plain]).stream().pipeThrough(new DecompressionStream('gzip'));
        return new Response(inflated).json();
      }
      return JSON.parse(new TextDecoder().decode(plain));
    },
  };
}

async function keys(docs: Doc[]) {
  return new Map(await Promise.all(docs.map(async doc => {
    const id = (await hashLanPayload([doc.kind, doc.id])).slice(7);
    return [id, doc] as const;
  })));
}

export function reconcile(base: Doc | undefined, local: Doc | undefined, remote: Doc | undefined) {
  if (equal(local, remote) || equal(local, base) || equal(remote, base)) return choose(base, local, remote);
  if (local?.kind === 'medicine' && remote?.kind === 'medicine') {
    const value = mergeBundle(base?.kind === 'medicine' ? base.value : undefined, local.value, remote.value);
    return { ...local, value };
  }
  if (!base && local?.kind === 'periods' && remote?.kind === 'periods') {
    return local.value.updatedAt > remote.value.updatedAt ? local : remote;
  }
  return choose(base, local, remote);
}

export async function synchronize(user: Account, options: Options, decision?: Resolution) {
  await check(user, options);
  const secret = await cipher(user);
  const cache = await openDB('medbox-sync-v1', 1, { upgrade(db) { db.createObjectStore('accounts'); } });
  try {
    const state: State = await cache.get('accounts', user.id) ?? { cursor: 0, remote: {}, base: {} };
    for (;;) {
      const page = await api<Page>('/sync/pull', { cursor: state.cursor }, user.token);
      for (const item of page.items) {
        if (!/^[a-f0-9]{64}$/.test(item.id)) throw new Error('云端记录编号有误');
        if ((state.remote[item.id]?.rev ?? 0) < item.rev) state.remote[item.id] = item;
      }
      if (page.more && page.cursor <= state.cursor) throw new Error('同步进度异常');
      state.cursor = page.cursor;
      if (!page.more) break;
    }
    await cache.put('accounts', state, user.id);
    const active = waitForWifi(options) ? { ...options, photos: false } : options;
    const docs = await keys(await collect(active));
    const conflicts: Conflict[] = [];
    const changes: Change[] = [];
    const nextBase = { ...state.base };
    for (const id of new Set([...docs.keys(), ...Object.keys(state.remote)])) {
      const record = state.remote[id];
      const rev = record?.rev ?? 0;
      const local = docs.get(id);
      const envelope = record && await secret.open<Payload>(id, record.data);
      const kind = local?.kind ?? envelope?.kind;
      if (!kind || !active[kind]) continue;
      const remote = envelope?.doc;
      const previous = state.base[id];
      const base = previous ? (await secret.open<Payload>(id, previous)).doc : undefined;
      const deciding = decision?.id === id && decision.rev === rev && decision.localHash === await hashLanPayload(local ?? null);
      let merged: Doc | undefined;
      try {
        merged = deciding ? (decision.keepLocal ? local : remote) : reconcile(base, local, remote);
      } catch (error) {
        if (!(error instanceof SyncConflict)) throw error;
        conflicts.push({ local, remote, reason: error.message,
          version: { id, rev, localHash: await hashLanPayload(local ?? null) } });
        continue;
      }
      if (!equal(merged, remote)) {
        await check(user, options);
        if (kind === 'photos' && waitForWifi(options)) throw new Error('照片等待 Wi-Fi 连接');
        const data = await secret.seal(id, { kind, doc: merged });
        const result = await api<{ rev: number; conflict: boolean }>('/sync/push', { id, rev, data }, user.token);
        if (result.conflict) throw new Error('云端刚有更新，请再次同步');
        state.remote[id] = { id, data, rev: result.rev };
        nextBase[id] = data;
      } else if (record) nextBase[id] = record.data;
      if (!equal(merged, local)) changes.push({ before: local, after: merged });
    }
    await check(user, options);
    await applyChanges(changes);
    state.base = nextBase;
    await cache.put('accounts', state, user.id);
    return conflicts;
  } finally {
    cache.close();
  }
}

export async function backup(user: Account, options: Options, docs?: Doc[]) {
  await check(user, options);
  if (waitForWifi(options)) throw new Error('含照片的备份等待 Wi-Fi 连接');
  const records = docs ?? await collect(options);
  if (!records.length) return false;
  const key = 'medbox.sync.last.' + user.id;
  const fingerprint = await hashLanPayload(records);
  const previous = JSON.parse(localStorage.getItem(key) ?? 'null');
  if (previous?.fingerprint === fingerprint) {
    const list = await api<Listing>('/sync/list', {}, user.token);
    if (list.items.some(item => item.id === previous.id && Date.now() - item.time < 27 * 86400000)) {
      localStorage.setItem('medbox.sync.backup.' + user.id, String(Date.now()));
      return false;
    }
  }
  const data = await (await cipher(user)).seal('backup', records);
  await check(user, options);
  if (waitForWifi(options)) throw new Error('含照片的备份等待 Wi-Fi 连接');
  const { id } = await api<{ id: string }>('/sync/backup', { data }, user.token);
  localStorage.setItem(key, JSON.stringify({ id, fingerprint }));
  localStorage.setItem('medbox.sync.backup.' + user.id, String(Date.now()));
  return true;
}

export async function restore(user: Account, options: Options, id: string) {
  await check(user, options);
  const { data } = await api<{ data: string }>('/sync/restore', { id }, user.token);
  const restored = await (await cipher(user)).open<Doc[]>('backup', data);
  const now = await collect(options);
  const current = await keys(now);
  const changes: Change[] = [];
  for (const [key, after] of await keys(restored.filter(doc => options[doc.kind]))) {
    const before = current.get(key);
    if (!equal(before, after)) changes.push({ before, after });
  }
  if (!changes.length) return;
  await backup(user, options, now);
  await check(user, options);
  await applyChanges(changes);
}
