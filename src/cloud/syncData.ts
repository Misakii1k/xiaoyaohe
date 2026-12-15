import { openMedboxDatabase, notifyDataChanged, type MedboxDB } from '../db/local';
import type { PhotoBlob } from '../db/schema';
import { assertSafeBackupPayload } from '../security/validation';
import { getLlmProviderSet, setLlmProviderSet, type LlmProviderSet } from '../ai/llmConfig';
import { isCareModeEnabled, setCareModeEnabled } from '../features/careMode';
import { compressBoxPhoto } from '../features/medPhotos';
import { getThemePreference, setThemePreference, type ThemePreference } from '../ui/theme';
import { equal, type MedicineBundle } from './syncMerge';
import { rescheduleMedicationReminders } from '../features/reminderScheduler';

export const labels = {
  medicine: '药品、用药计划、打卡与库存',
  periods: '提醒时段',
  photos: '药盒照片',
  profile: '昵称和头像',
  appearance: '界面主题和关怀大字',
  chats: '助手对话',
  providers: '助手模型和服务商',
  secrets: '助手密钥',
};
export type Category = keyof typeof labels;
export type Options = Record<Category, boolean> & { auto: boolean; daily: boolean; wifi: boolean };
export type Doc =
  | { kind: 'medicine'; id: string; value: MedicineBundle }
  | { kind: 'periods'; id: string; value: MedboxDB['reminderPeriods']['value'] }
  | { kind: 'chats'; id: string; value: MedboxDB['assistantMessages']['value'] }
  | { kind: 'photos'; id: string; value: Omit<PhotoBlob, 'blob' | 'originalBlob'> & { blob: string; originalBlob?: string } }
  | { kind: 'profile'; id: string; value: { name: string | null; avatar: string | null } }
  | { kind: 'appearance'; id: string; value: { theme: ThemePreference; care: boolean } }
  | { kind: 'providers'; id: string; value: LlmProviderSet }
  | { kind: 'secrets'; id: string; value: { id: string; baseUrl: string; apiKey: string }[] };

export function encode(bytes: Uint8Array): string {
  let s = '';
  for (let i = 0; i < bytes.length; i += 16384) s += String.fromCharCode(...bytes.subarray(i, i + 16384));
  return btoa(s);
}

export function decode(value: string) {
  return Uint8Array.from(atob(value.replaceAll('-', '+').replaceAll('_', '/')), c => c.charCodeAt(0));
}

async function image(blob: Blob) {
  if (blob.size > 300_000) {
    const compressed = await compressBoxPhoto(blob, { maxEdge: 1600, targetBytes: 250_000 });
    if (compressed.size < blob.size) blob = compressed;
  }
  return blob.type + ',' + encode(new Uint8Array(await blob.arrayBuffer()));
}

function toBlob(value: string) {
  const [type, content] = value.split(',');
  if (!content || !type || !/^image\/(jpeg|png|webp|avif|gif|jpg)$/i.test(type)) throw new Error('照片格式有误');
  return new Blob([decode(content)], { type });
}

const clinical = ['meds', 'rules', 'logs', 'inventoryLogs', 'scheduleRevisions'] as const;
const stores = [...clinical, 'reminderPeriods', 'assistantMessages', 'photos'] as const;
const nickname = 'medbox_user_profile_name';
const avatarId = 'medbox_user_avatar_id';

export async function collect(options: Options): Promise<Doc[]> {
  const db = await openMedboxDatabase();
  const transaction = db.transaction(stores);
  const docs: Doc[] = [];
  if (options.medicine) {
    const byMed = new Map<string, MedicineBundle>();
    const bundle = (id: string) => {
      if (!byMed.has(id)) byMed.set(id, { meds: [], rules: [], logs: [], inventoryLogs: [], scheduleRevisions: [] });
      return byMed.get(id)!;
    };
    for (const med of await transaction.objectStore('meds').getAll()) bundle(med.id).meds.push(med);
    for (const store of ['rules', 'logs', 'inventoryLogs', 'scheduleRevisions'] as const) {
      for (const row of await transaction.objectStore(store).getAll()) {
        const rows: MedboxDB[typeof store]['value'][] = bundle(row.medId)[store];
        rows.push(row);
      }
    }
    for (const [id, value] of byMed) docs.push({ kind: 'medicine', id, value });
  }
  if (options.periods) {
    for (const value of await transaction.objectStore('reminderPeriods').getAll()) {
      docs.push({ kind: 'periods', id: value.slot, value });
    }
  }
  if (options.chats) {
    for (const value of await transaction.objectStore('assistantMessages').getAll()) {
      docs.push({ kind: 'chats', id: value.id, value });
    }
  }
  if (options.photos) {
    for (const { blob, originalBlob, ...row } of await transaction.objectStore('photos').getAll()) {
      docs.push({ kind: 'photos', id: row.id, value: {
        ...row, blob: await image(blob), originalBlob: originalBlob && await image(originalBlob),
      } });
    }
  }
  const name = localStorage.getItem(nickname);
  const avatar = localStorage.getItem(avatarId);
  if (options.profile && (name || avatar)) docs.push({ kind: 'profile', id: 'me', value: { name, avatar } });
  if (options.appearance) docs.push({ kind: 'appearance', id: 'theme', value: {
    theme: getThemePreference(), care: isCareModeEnabled(),
  } });
  if (options.providers || options.secrets) {
    const { providers, activeId, failover } = getLlmProviderSet();
    if (options.providers) docs.push({ kind: 'providers', id: 'ai', value: {
      providers: providers.map(({ id, baseUrl, label, model, protocol }) => ({ id, baseUrl, label, model, protocol, apiKey: '' })),
      activeId, failover,
    } });
    const keys = providers.filter(p => p.apiKey).map(({ id, baseUrl, apiKey }) => ({ id, baseUrl, apiKey }));
    if (options.secrets && keys.length) docs.push({ kind: 'secrets', id: 'keys', value: keys });
  }
  return docs;
}

export interface Change {
  before?: Doc;
  after?: Doc;
}

function changed(): never {
  throw new Error('同步时本机有新操作，请再次同步');
}

// Compare the original rows inside the same transaction as the replacement.
// This also guards simultaneous tabs and edits while the network was slow.
export async function applyChanges(changes: Change[]) {
  if (!changes.length) return;
  const db = await openMedboxDatabase();
  const tx = db.transaction(stores, 'readwrite');
  const logs = new Map<string, MedboxDB['logs']['value'][]>();
  let reschedule = false;
  try {
    if (changes.some(change => (change.after ?? change.before)?.kind === 'medicine')) {
      for (const row of await tx.objectStore('logs').getAll()) {
        if (!logs.has(row.medId)) logs.set(row.medId, []);
        logs.get(row.medId)!.push(row);
      }
    }
    for (const { before, after } of changes) {
      const doc = after ?? before!;
      if (doc.kind === 'medicine') {
        if (after) assertSafeBackupPayload(after.value);
        for (const store of clinical) {
          const table = tx.objectStore(store);
          const rows = store === 'meds' ? [await table.get(doc.id)].filter(Boolean)
            : store === 'logs' ? logs.get(doc.id) ?? []
            : await tx.objectStore(store).index('byMed').getAll(doc.id);
          const original = before?.kind === 'medicine' ? before.value[store] : [];
          if (!equal(rows, original)) changed();
          const next = after?.kind === 'medicine' ? after.value[store] : [];
          const keep = new Set(next.map(row => row.id));
          const previous = new Map(original.map(row => [row.id, row] as const));
          for (const row of original) if (!keep.has(row.id)) await table.delete(row.id);
          for (const row of next) {
            if (('medId' in row ? row.medId : row.id) !== doc.id) changed();
            if (equal(previous.get(row.id), row)) continue;
            if (!previous.has(row.id) && await table.get(row.id)) changed();
            await table.put(row);
          }
        }
        reschedule = true;
      } else if (doc.kind === 'periods' || doc.kind === 'chats') {
        const table = tx.objectStore(doc.kind === 'periods' ? 'reminderPeriods' : 'assistantMessages');
        if (!equal(await table.get(doc.id), before?.value)) changed();
        if (!after) await table.delete(doc.id);
        else {
          if (('slot' in doc.value ? doc.value.slot : doc.value.id) !== doc.id) changed();
          await table.put(doc.value);
        }
        if (doc.kind === 'periods') reschedule = true;
      } else if (doc.kind === 'photos') {
        const table = tx.objectStore('photos');
        const current = await table.get(doc.id);
        if (current?.at !== (before?.kind === 'photos' ? before.value.at : undefined)) changed();
        if (!after) await table.delete(doc.id);
        else {
          if (doc.id !== doc.value.id) changed();
          await table.put({ ...doc.value, blob: toBlob(doc.value.blob),
            originalBlob: doc.value.originalBlob ? toBlob(doc.value.originalBlob) : undefined });
        }
      }
    }
    await tx.done;
  } catch (error) {
    try { tx.abort(); } catch { /* already aborted */ }
    await tx.done.catch(() => undefined);
    throw error;
  }
  notifyDataChanged();
  if (reschedule) await rescheduleMedicationReminders();
  for (const { before, after } of changes) {
    if (before?.kind === 'profile' && !after) {
      localStorage.removeItem(nickname);
      localStorage.removeItem(avatarId);
    }
    if (after?.kind === 'profile') {
      if (after.value.name) localStorage.setItem(nickname, after.value.name);
      else localStorage.removeItem(nickname);
      if (after.value.avatar) localStorage.setItem(avatarId, after.value.avatar);
      else localStorage.removeItem(avatarId);
    }
    if (after?.kind === 'appearance') {
      setThemePreference(after.value.theme);
      await setCareModeEnabled(after.value.care);
    }
  }
  const providers = changes.find(c => c.after?.kind === 'providers')?.after;
  const secrets = changes.find(c => c.after?.kind === 'secrets' || c.before?.kind === 'secrets');
  if (providers || secrets) {
    const local = getLlmProviderSet();
    const settings = providers?.kind === 'providers' ? providers.value : local;
    const keys = secrets ? (secrets.after?.kind === 'secrets' ? secrets.after.value : []) : local.providers;
    if (secrets && keys.some(key => !settings.providers.some(p => key.id === p.id && key.baseUrl === p.baseUrl))) {
      throw new Error('请先同步助手模型和服务商，再同步密钥');
    }
    await setLlmProviderSet({
      ...settings,
      providers: settings.providers.map(p => ({
        ...p, apiKey: keys.find(key => key.id === p.id && key.baseUrl === p.baseUrl)?.apiKey ?? '',
      })),
    });
  }
}
