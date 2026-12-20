import { openDB } from 'idb';
import { api } from './api';
import { getSession } from './auth';
import { hashLanPayload } from '../sync/lan/entities';
import {
  applyChanges,
  collect,
  decode,
  encode,
  resolveDocUpdatedAt,
  type Category,
  type Change,
  type Doc,
  type Options,
} from './syncData';
import {
  choose,
  equal,
  mergeAppearance,
  mergeBundle,
  mergeChat,
  mergePeriod,
  mergeProfile,
  mergeProviders,
  mergeSecrets,
  pickNewer,
} from './syncMerge';

type Account = NonNullable<Awaited<ReturnType<typeof getSession>>>;
type RecordVersion = { id: string; data: string; rev: number };
type Page = { cursor: number; more: boolean; items: RecordVersion[] };
type Payload = { kind: Category; doc?: Doc; updatedAt?: number };
type State = {
  cursor: number;
  remote: Record<string, RecordVersion>;
  base: Record<string, string>;
  localHashes?: Record<string, string>;
  pushedRevs?: number[];
};

export type Resolution = { id: string; rev: number; localHash: string; keepLocal: boolean };
export interface Conflict {
  local?: Doc;
  remote?: Doc;
  reason: string;
  version: Omit<Resolution, 'keepLocal'>;
}
export interface SyncProgress {
  phase: 'pull' | 'merge' | 'push' | 'apply';
  processed: number;
  total: number;
}
export interface SyncHooks {
  onProgress?: (progress: SyncProgress) => void;
  onAutoMerged?: (count: number) => void;
}
export interface Listing {
  items: { id: string; time: number }[];
  used: number;
  limit: number;
}

const encoder = new TextEncoder();
const owner = 'medbox.sync.owner';
const REMOTE_REF = '@remote';
const MAX_SYNC_ROUNDS = 3;
const PUSH_CONCURRENCY = 4;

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

export interface ReconcileMeta {
  localUpdatedAt?: number;
  remoteUpdatedAt?: number;
}

/**
 * 智能三路自动合并：
 * - 单端改动保留改动端；
 * - 双端同时改动或无共同基准时，按字段级三路合并 + 最新时间戳自动收敛，不再抛出阻塞冲突。
 */
export function reconcile(
  base: Doc | undefined,
  local: Doc | undefined,
  remote: Doc | undefined,
  meta?: ReconcileMeta,
): Doc | undefined {
  if (equal(local, remote) || equal(remote, base)) return local;
  if (equal(local, base)) return remote;

  // 一端彻底删除（undefined）、另一端同时修改：优先保留未软删除的修改，避免意外丢数据
  if (!local || !remote) {
    const surviving = local ?? remote;
    if (!surviving) return undefined;
    if (surviving.kind === 'medicine' && surviving.value.meds.every(m => m.deleted)) {
      return undefined;
    }
    return surviving;
  }

  const localTime = meta?.localUpdatedAt ?? resolveDocUpdatedAt(local);
  const remoteTime = meta?.remoteUpdatedAt ?? resolveDocUpdatedAt(remote);

  if (local.kind !== remote.kind) {
    return pickNewer(local, remote, localTime, remoteTime);
  }

  switch (local.kind) {
    case 'medicine':
      return {
        ...local,
        value: mergeBundle(
          base?.kind === 'medicine' ? base.value : undefined,
          local.value,
          (remote as Extract<Doc, { kind: 'medicine' }>).value,
        ),
      };
    case 'periods':
      return {
        ...local,
        value: mergePeriod(
          base?.kind === 'periods' ? base.value : undefined,
          local.value,
          (remote as Extract<Doc, { kind: 'periods' }>).value,
        ),
      };
    case 'photos': {
      const rem = remote as Extract<Doc, { kind: 'photos' }>;
      return pickNewer(local, rem, local.value.at, rem.value.at);
    }
    case 'chats':
      return {
        ...local,
        value: mergeChat(
          base?.kind === 'chats' ? base.value : undefined,
          local.value,
          (remote as Extract<Doc, { kind: 'chats' }>).value,
        ),
      };
    case 'profile':
      return {
        ...local,
        value: mergeProfile(
          base?.kind === 'profile' ? base.value : undefined,
          local.value,
          (remote as Extract<Doc, { kind: 'profile' }>).value,
          localTime,
          remoteTime,
        ),
      };
    case 'appearance':
      return {
        ...local,
        value: mergeAppearance(
          base?.kind === 'appearance' ? base.value : undefined,
          local.value,
          (remote as Extract<Doc, { kind: 'appearance' }>).value,
          localTime,
          remoteTime,
        ),
      };
    case 'providers':
      return {
        ...local,
        value: mergeProviders(
          base?.kind === 'providers' ? base.value : undefined,
          local.value,
          (remote as Extract<Doc, { kind: 'providers' }>).value,
          localTime,
          remoteTime,
        ),
      };
    case 'secrets':
      return {
        ...local,
        value: mergeSecrets(
          base?.kind === 'secrets' ? base.value : undefined,
          local.value,
          (remote as Extract<Doc, { kind: 'secrets' }>).value,
          localTime,
          remoteTime,
        ),
      };
    default:
      return choose(base, local, remote, localTime, remoteTime);
  }
}

async function runPool<T>(items: T[], concurrency: number, worker: (item: T) => Promise<void>) {
  if (!items.length) return;
  let index = 0;
  const count = Math.min(concurrency, items.length);
  const runners = Array.from({ length: count }, async () => {
    while (index < items.length) {
      const current = items[index++]!;
      await worker(current);
    }
  });
  await Promise.all(runners);
}

function isHooks(arg: Resolution | SyncHooks | undefined): arg is SyncHooks {
  return Boolean(arg && typeof arg === 'object' && ('onProgress' in arg || 'onAutoMerged' in arg));
}

export async function synchronize(
  user: Account,
  options: Options,
  hooksOrDecision?: Resolution | SyncHooks,
): Promise<Conflict[]> {
  const hooks = isHooks(hooksOrDecision) ? hooksOrDecision : undefined;
  await check(user, options);
  const secret = await cipher(user);
  const cache = await openDB('medbox-sync-v1', 1, { upgrade(db) { db.createObjectStore('accounts'); } });
  let totalAutoMerged = 0;

  try {
    const stored: State | undefined = await cache.get('accounts', user.id);
    const state: State = {
      cursor: stored?.cursor ?? 0,
      remote: stored?.remote ? { ...stored.remote } : {},
      base: stored?.base ? { ...stored.base } : {},
      localHashes: stored?.localHashes ? { ...stored.localHashes } : {},
      pushedRevs: stored?.pushedRevs ? [...stored.pushedRevs] : [],
    };

    for (let round = 0; round < MAX_SYNC_ROUNDS; round++) {
      // 1. 拉取远端增量（附带本机已上传的 skipRevs，避免刚传上去又原样拉回）
      hooks?.onProgress?.({ phase: 'pull', processed: 0, total: 0 });
      for (;;) {
        const skipRevs = (state.pushedRevs ?? []).filter(r => r > state.cursor).slice(-200);
        const page = await api<Page>(
          '/sync/pull',
          skipRevs.length ? { cursor: state.cursor, skipRevs } : { cursor: state.cursor },
          user.token,
        );
        for (const item of page.items) {
          if (!/^[a-f0-9]{64}$/.test(item.id)) throw new Error('云端记录编号有误');
          const previous = state.remote[item.id];
          if ((previous?.rev ?? 0) < item.rev) {
            // 覆盖远端快照前，将指向旧快照的 @remote 引用物化为真实共同基准，防止三路合并误判远端未变
            if (previous && state.base[item.id] === REMOTE_REF) {
              state.base[item.id] = previous.data;
            }
            state.remote[item.id] = item;
          }
        }
        if (page.more && page.cursor <= state.cursor) throw new Error('同步进度异常');
        state.cursor = page.cursor;
        if (!page.more) break;
      }
      state.pushedRevs = (state.pushedRevs ?? []).filter(r => r > state.cursor);
      await cache.put('accounts', state, user.id);

      // 2. 收集本机启用类别的文档并计算需要处理的集合
      const active = waitForWifi(options) ? { ...options, photos: false } : options;
      const docs = await keys(await collect(active));
      const allIds = [...new Set([...docs.keys(), ...Object.keys(state.remote)])];

      const changes: Change[] = [];
      const nextBase: Record<string, string> = { ...state.base };
      const nextHashes: Record<string, string> = { ...(state.localHashes ?? {}) };
      interface PushJob {
        id: string;
        rev: number;
        kind: Category;
        merged: Doc | undefined;
        mergedUpdatedAt: number;
        mergedHash: string;
      }
      const pushJobs: PushJob[] = [];
      let roundAutoMerged = 0;

      hooks?.onProgress?.({ phase: 'merge', processed: 0, total: allIds.length });
      for (let i = 0; i < allIds.length; i++) {
        const id = allIds[i]!;
        const record = state.remote[id];
        const rev = record?.rev ?? 0;
        const local = docs.get(id);
        const localHash = await hashLanPayload(local ?? null);
        const rawBase = state.base[id];
        const baseMatchesRemote = Boolean(record && (rawBase === REMOTE_REF || rawBase === record.data));

        // O(1) 快速跳过：远端密文与本地指纹均无变动，免解密、免解压、免上传
        if (baseMatchesRemote && state.localHashes?.[id] === localHash) {
          nextBase[id] = REMOTE_REF;
          nextHashes[id] = localHash;
          continue;
        }

        const envelope = record ? await secret.open<Payload>(id, record.data) : undefined;
        const kind = local?.kind ?? envelope?.kind;
        if (!kind || !active[kind]) continue;

        const remote = envelope?.doc;
        let base: Doc | undefined;
        if (baseMatchesRemote) {
          base = remote;
        } else if (rawBase && rawBase !== REMOTE_REF) {
          base = (await secret.open<Payload>(id, rawBase)).doc;
        }

        const localUpdatedAt = resolveDocUpdatedAt(local);
        const remoteUpdatedAt = envelope?.updatedAt ?? resolveDocUpdatedAt(remote);
        const merged = reconcile(base, local, remote, { localUpdatedAt, remoteUpdatedAt });

        if (!equal(local, remote) && !equal(local, base) && !equal(remote, base)) {
          roundAutoMerged += 1;
        }

        const mergedHash = equal(merged, local) ? localHash : await hashLanPayload(merged ?? null);
        const mergedUpdatedAt = Math.max(localUpdatedAt, remoteUpdatedAt, resolveDocUpdatedAt(merged));

        if (!equal(merged, remote)) {
          if (kind === 'photos' && waitForWifi(options)) throw new Error('照片等待 Wi-Fi 连接');
          pushJobs.push({ id, rev, kind, merged, mergedUpdatedAt, mergedHash });
        } else if (record) {
          nextBase[id] = REMOTE_REF;
          nextHashes[id] = mergedHash;
        } else {
          delete nextBase[id];
          delete nextHashes[id];
        }

        if (!equal(merged, local)) {
          changes.push({ before: local, after: merged, updatedAt: mergedUpdatedAt });
        }
      }

      // 3. 并发推送变更（4 路受控并发），保留已成功项进度，遇服务端并发冲突自动重试
      let serverConflict = false;
      let pushedCount = 0;
      let anyPushed = false;
      if (pushJobs.length) {
        hooks?.onProgress?.({ phase: 'push', processed: 0, total: pushJobs.length });
        try {
          await runPool(pushJobs, PUSH_CONCURRENCY, async job => {
            await check(user, options);
            if (job.kind === 'photos' && waitForWifi(options)) throw new Error('照片等待 Wi-Fi 连接');
            const data = await secret.seal(job.id, {
              kind: job.kind,
              doc: job.merged,
              updatedAt: job.mergedUpdatedAt,
            });
            const result = await api<{ rev: number; conflict: boolean }>(
              '/sync/push',
              { id: job.id, rev: job.rev, data },
              user.token,
            );
            pushedCount += 1;
            hooks?.onProgress?.({ phase: 'push', processed: pushedCount, total: pushJobs.length });
            if (result.conflict) {
              serverConflict = true;
              return;
            }
            anyPushed = true;
            state.remote[job.id] = { id: job.id, data, rev: result.rev };
            nextBase[job.id] = REMOTE_REF;
            nextHashes[job.id] = job.mergedHash;
            state.pushedRevs = [...(state.pushedRevs ?? []), result.rev].slice(-200);
          });
        } catch (error) {
          if (anyPushed) {
            await cache.put('accounts', state, user.id).catch(() => undefined);
          }
          throw error;
        }
      }

      if (serverConflict) {
        if (anyPushed) {
          await cache.put('accounts', state, user.id);
        }
        if (round < MAX_SYNC_ROUNDS - 1) continue;
        throw new Error('云端刚有更新，请稍后重试');
      }

      // 4. 事务落库（若同步期间本机恰有新操作，自动重拉重合并而非直接报错）
      await check(user, options);
      if (changes.length) {
        hooks?.onProgress?.({ phase: 'apply', processed: changes.length, total: changes.length });
      }
      try {
        await applyChanges(changes);
      } catch (error) {
        const isLocalRace = error instanceof Error && error.message.includes('本机有新操作');
        if (isLocalRace && round < MAX_SYNC_ROUNDS - 1) {
          if (anyPushed) await cache.put('accounts', state, user.id);
          continue;
        }
        throw error;
      }

      totalAutoMerged += roundAutoMerged;
      state.base = nextBase;
      state.localHashes = nextHashes;
      await cache.put('accounts', state, user.id);
      if (totalAutoMerged > 0) hooks?.onAutoMerged?.(totalAutoMerged);
      return [];
    }

    return [];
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
