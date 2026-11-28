// 同步可选内容：药品照片 + API 配置 + 共用库存 + 时段提醒设置。
// 独立于 CRDT snapshot，作为 extras 字段附在 join/result 消息里。
// 照片/库存/时段设置均为 per-entity last-write-wins；API 配置支持多服务商合并且保护本机已有密钥。
import { z } from 'zod';
import {
  deletePhotosByMed,
  getPhotosByMed,
  listMeds,
  notifyDataChanged,
  openMedboxDatabase,
  putPhoto,
  uid,
} from '../../db/local';
import type { LocalDate, ReminderPeriodSetting, Slot } from '../../db/schema';
import {
  getLlmConfig,
  getLlmProviderSet,
  setLlmConfig,
  setLlmProviderSet,
  type LlmProvider,
} from '../../ai/llmConfig';

// ---- 常量 ----

/** 单次同步最多传输的 AI 服务商数量（与 llmConfig.MAX_LLM_PROVIDERS 对齐） */
const SYNC_MAX_LLM_PROVIDERS = 8;

/** 单次同步最多传输的照片数量 */
export const SYNC_MAX_PHOTOS = 30;
/** 单张照片 base64 最大长度（约 400KB 原始 → 533KB base64） */
const MAX_PHOTO_BASE64_LENGTH = 600_000;
/** 单次同步所有照片 base64 总预算（约 10MB，确保整帧远低于 16MB 明文上限） */
export const SYNC_MAX_PHOTOS_TOTAL_BASE64 = 10 * 1024 * 1024;
/** 单次最多同步的库存条目数 */
export const SYNC_MAX_INVENTORY_ITEMS = 500;
/** 单次最多同步的时段提醒配置数 */
export const SYNC_MAX_REMINDER_PERIODS = 20;

const MED_ID_PATTERN = /^[A-Za-z0-9][A-Za-z0-9._:-]{0,79}$/;
const TIME_LOCAL_PATTERN = /^(?:[01]\d|2[0-3]):[0-5]\d$/;

// ---- 类型 & Schema ----

const syncPhotoEntry = z.object({
  medId: z.string().regex(MED_ID_PATTERN),
  base64: z.string().max(MAX_PHOTO_BASE64_LENGTH),
  at: z.number().finite().nonnegative(),
}).strict();

const syncLlmProvider = z.object({
  id: z.string().min(1).max(80),
  label: z.string().max(80),
  baseUrl: z.string().max(2048),
  apiKey: z.string().max(512),
  model: z.string().max(256),
}).strict();

// 只同步用户自己配置的 LLM 供应商（单供应商 llm + 多供应商 providerSet）。
// 旧版已退役的 agnes 分支必须继续被 strict schema 拒绝，防止明文密钥写盘。
const syncApiConfig = z.object({
  llm: z.object({
    baseUrl: z.string().max(2048),
    apiKey: z.string().max(512),
    model: z.string().max(256),
  }).strict().optional(),
  providerSet: z.object({
    providers: z.array(syncLlmProvider).min(1).max(SYNC_MAX_LLM_PROVIDERS),
    activeId: z.string().min(1).max(80),
    failover: z.boolean(),
  }).strict().optional(),
}).strict();

const syncInventoryEntry = z.object({
  medId: z.string().regex(MED_ID_PATTERN),
  inventory: z.object({
    remaining: z.number().finite().nonnegative(),
    unit: z.string().min(1).max(40),
    packageQuantity: z.number().finite().positive().optional(),
    lowThreshold: z.number().finite().nonnegative().optional(),
    sourceNote: z.string().max(200).optional(),
  }).strict(),
  preDeduction: z.object({
    localDate: z.string().regex(/^\d{4}-\d{2}-\d{2}$/),
    occurrenceIds: z.array(z.string().max(120)).max(64),
    totalDose: z.number().finite().nonnegative(),
    doseUnit: z.string().min(1).max(40),
    updatedAt: z.number().finite().nonnegative(),
  }).strict().optional(),
  lastPreDeductedAt: z.number().finite().nonnegative().optional(),
  updatedAt: z.number().finite().nonnegative(),
}).strict();

const syncReminderPeriodEntry = z.object({
  slot: z.string().min(1).max(40),
  name: z.string().max(60).optional(),
  timeLocal: z.string().regex(TIME_LOCAL_PATTERN),
  extraTimes: z.array(z.string().regex(TIME_LOCAL_PATTERN)).max(12).optional(),
  enabled: z.boolean().optional(),
  isCustom: z.boolean().optional(),
  mode: z.enum(['strong', 'fullscreen-short', 'fullscreen-persistent']),
  escalate: z.object({
    repeatEveryMin: z.number().int().min(1).max(1440),
    maxRepeats: z.number().int().min(0).max(50),
    notifyCaregiverAfterMin: z.number().int().min(0).max(1440),
  }).strict(),
  updatedAt: z.number().finite().nonnegative(),
}).strict();

export const syncExtrasSchema = z.object({
  photos: z.array(syncPhotoEntry).max(SYNC_MAX_PHOTOS).optional(),
  apiConfig: syncApiConfig.optional(),
  inventory: z.array(syncInventoryEntry).max(SYNC_MAX_INVENTORY_ITEMS).optional(),
  reminderPeriods: z.array(syncReminderPeriodEntry).max(SYNC_MAX_REMINDER_PERIODS).optional(),
}).strict();

export type SyncPhotoEntry = z.infer<typeof syncPhotoEntry>;
export type SyncApiConfig = z.infer<typeof syncApiConfig>;
export type SyncInventoryEntry = z.infer<typeof syncInventoryEntry>;
export type SyncReminderPeriodEntry = z.infer<typeof syncReminderPeriodEntry>;
export type SyncExtras = z.infer<typeof syncExtrasSchema>;

// ---- 用户勾选选项 ----

export interface LanSyncContentOptions {
  /** 同步药品照片（含缩略图） */
  photos?: boolean;
  /** 同步 AI 接口配置 */
  apiConfig?: boolean;
  /** 共用药品库存（同一使用人/共用同一药箱时开启） */
  inventory?: boolean;
  /** 同步各时段整体提醒时间与方式 */
  reminderPeriods?: boolean;
}

// ---- 照片收集 & 应用 ----

/**
 * 从 IndexedDB 收集药品照片，转为 base64 条目。
 * 按药逐条查询、每种药只取最新一张；受数量上限 SYNC_MAX_PHOTOS 与总字节预算双重约束。
 */
export async function collectSyncPhotos(): Promise<SyncPhotoEntry[]> {
  const meds = await listMeds();
  const candidates: Array<{ medId: string; blob: Blob; at: number }> = [];
  for (const med of meds) {
    const photos = await getPhotosByMed(med.id);
    const first = photos[0];
    if (!first) continue;
    const latest = photos.reduce((best, photo) => (photo.at > best.at ? photo : best), first);
    candidates.push({ medId: med.id, blob: latest.blob, at: latest.at });
  }
  // 按时间倒序取前 N 张，并严格控制总 base64 字节预算
  const entries = candidates
    .sort((a, b) => b.at - a.at)
    .slice(0, SYNC_MAX_PHOTOS);

  const result: SyncPhotoEntry[] = [];
  let totalBase64Length = 0;
  for (const { medId, blob, at } of entries) {
    try {
      const base64 = await blobToBase64(blob);
      if (base64.length > MAX_PHOTO_BASE64_LENGTH) continue;
      if (totalBase64Length + base64.length > SYNC_MAX_PHOTOS_TOTAL_BASE64) continue;
      result.push({ medId, base64, at });
      totalBase64Length += base64.length;
    } catch {
      // 单张失败不阻塞整体
    }
  }
  return result;
}

/**
 * 将收到的照片条目写入本地 IndexedDB。
 * per-medId last-write-wins：只覆盖比本地图更旧的。
 * 返回实际写入的数量。
 */
export async function applySyncPhotos(photos: SyncPhotoEntry[]): Promise<number> {
  let applied = 0;
  for (const entry of photos) {
    try {
      const blob = base64ToBlob(entry.base64, 'image/jpeg');
      const existing = await getPhotosByMed(entry.medId);
      if (existing.length > 0) {
        const latestAt = Math.max(...existing.map((p) => p.at));
        if (latestAt >= entry.at) continue; // 本地更新，跳过
      }
      await deletePhotosByMed(entry.medId);
      await putPhoto({ id: uid(), medId: entry.medId, blob, at: entry.at });
      applied += 1;
    } catch {
      // 单张失败继续
    }
  }
  return applied;
}

// ---- 库存收集 & 应用（仅用户勾选共用库存时启用） ----

export async function collectSyncInventory(): Promise<SyncInventoryEntry[]> {
  const meds = await listMeds();
  const entries: SyncInventoryEntry[] = [];
  for (const med of meds) {
    if (med.deleted || !med.inventory) continue;
    if (!MED_ID_PATTERN.test(med.id)) continue;
    const inv = med.inventory;
    if (!Number.isFinite(inv.remaining) || inv.remaining < 0 || !inv.unit?.trim()) continue;
    entries.push({
      medId: med.id,
      inventory: {
        remaining: inv.remaining,
        unit: inv.unit.trim().slice(0, 40),
        ...(Number.isFinite(inv.packageQuantity) && (inv.packageQuantity ?? 0) > 0
          ? { packageQuantity: inv.packageQuantity }
          : {}),
        ...(Number.isFinite(inv.lowThreshold) && (inv.lowThreshold ?? -1) >= 0
          ? { lowThreshold: inv.lowThreshold }
          : {}),
        ...(inv.sourceNote ? { sourceNote: inv.sourceNote.slice(0, 200) } : {}),
      },
      ...(med.preDeduction ? {
        preDeduction: {
          localDate: med.preDeduction.localDate,
          occurrenceIds: med.preDeduction.occurrenceIds.slice(0, 64),
          totalDose: Math.max(0, med.preDeduction.totalDose),
          doseUnit: med.preDeduction.doseUnit.slice(0, 40),
          updatedAt: med.preDeduction.updatedAt,
        },
      } : {}),
      ...(med.lastPreDeductedAt !== undefined && Number.isFinite(med.lastPreDeductedAt)
        ? { lastPreDeductedAt: Math.max(0, med.lastPreDeductedAt) }
        : {}),
      updatedAt: Math.max(0, med.updatedAt ?? 0),
    });
    if (entries.length >= SYNC_MAX_INVENTORY_ITEMS) break;
  }
  return entries;
}

export async function applySyncInventory(items: SyncInventoryEntry[]): Promise<number> {
  if (items.length === 0) return 0;
  const db = await openMedboxDatabase();
  const tx = db.transaction('meds', 'readwrite');
  let applied = 0;
  try {
    for (const item of items) {
      const current = await tx.store.get(item.medId);
      if (!current || current.deleted) continue;
      // 本机原本无库存，或对方更新时间更新时才采用对方库存
      const localHasInventory = Boolean(current.inventory);
      if (localHasInventory && (current.updatedAt ?? 0) >= item.updatedAt) {
        continue;
      }
      const next = {
        ...current,
        inventory: {
          ...item.inventory,
          ...(current.inventory?.lastReminderAt !== undefined
            ? { lastReminderAt: current.inventory.lastReminderAt }
            : {}),
        },
        ...(item.preDeduction ? {
          preDeduction: {
            ...item.preDeduction,
            localDate: item.preDeduction.localDate as LocalDate,
          },
        } : {}),
        ...(item.lastPreDeductedAt !== undefined ? { lastPreDeductedAt: item.lastPreDeductedAt } : {}),
        updatedAt: Math.max(current.updatedAt ?? 0, item.updatedAt),
      };
      await tx.store.put(next);
      applied += 1;
    }
    await tx.done;
  } catch (error) {
    try { tx.abort(); } catch { /* ignore */ }
    await tx.done.catch(() => undefined);
    throw error;
  }
  if (applied > 0) {
    notifyDataChanged('inventory');
  }
  return applied;
}

// ---- 时段提醒设置收集 & 应用 ----

export async function collectSyncReminderPeriods(): Promise<SyncReminderPeriodEntry[]> {
  const db = await openMedboxDatabase();
  const stored = await db.getAll('reminderPeriods');
  const entries: SyncReminderPeriodEntry[] = [];
  for (const item of stored) {
    if (!TIME_LOCAL_PATTERN.test(item.timeLocal)) continue;
    entries.push({
      slot: item.slot,
      ...(item.name !== undefined ? { name: item.name.slice(0, 60) } : {}),
      timeLocal: item.timeLocal,
      ...(item.extraTimes?.length
        ? { extraTimes: item.extraTimes.filter((t) => TIME_LOCAL_PATTERN.test(t)).slice(0, 12) }
        : {}),
      ...(item.enabled !== undefined ? { enabled: item.enabled } : {}),
      ...(item.isCustom !== undefined ? { isCustom: item.isCustom } : {}),
      mode: item.mode,
      escalate: {
        repeatEveryMin: Math.max(1, Math.min(1440, Math.floor(item.escalate.repeatEveryMin || 15))),
        maxRepeats: Math.max(0, Math.min(50, Math.floor(item.escalate.maxRepeats || 0))),
        notifyCaregiverAfterMin: Math.max(0, Math.min(1440, Math.floor(item.escalate.notifyCaregiverAfterMin || 0))),
      },
      updatedAt: Math.max(0, item.updatedAt ?? 0),
    });
    if (entries.length >= SYNC_MAX_REMINDER_PERIODS) break;
  }
  return entries;
}

export async function applySyncReminderPeriods(items: SyncReminderPeriodEntry[]): Promise<number> {
  if (items.length === 0) return 0;
  const db = await openMedboxDatabase();
  const tx = db.transaction('reminderPeriods', 'readwrite');
  let applied = 0;
  try {
    for (const item of items) {
      const existing = await tx.store.get(item.slot as Slot);
      if (existing && (existing.updatedAt ?? 0) >= item.updatedAt) {
        continue;
      }
      const next: ReminderPeriodSetting = {
        slot: item.slot as Slot,
        ...(item.name !== undefined ? { name: item.name } : {}),
        timeLocal: item.timeLocal,
        ...(item.extraTimes !== undefined ? { extraTimes: [...item.extraTimes] } : {}),
        ...(item.enabled !== undefined ? { enabled: item.enabled } : {}),
        ...(item.isCustom !== undefined ? { isCustom: item.isCustom } : {}),
        mode: item.mode,
        escalate: { ...item.escalate },
        state: existing?.state ?? 'active',
        updatedAt: item.updatedAt,
      };
      await tx.store.put(next);
      applied += 1;
    }
    await tx.done;
  } catch (error) {
    try { tx.abort(); } catch { /* ignore */ }
    await tx.done.catch(() => undefined);
    throw error;
  }
  if (applied > 0) {
    notifyDataChanged('rules');
  }
  return applied;
}

// ---- API 配置收集 & 应用 ----

/**
 * 收集本机的 LLM 配置（兼容单供应商 llm + 完整多服务商 providerSet）。
 * 密钥经 LanSync 会话密钥加密后随 join/result 消息传输，落盘仍走 secretStore。
 */
export function collectSyncApiConfig(): SyncApiConfig {
  const config: SyncApiConfig = {};

  const llm = getLlmConfig();
  if (llm.baseUrl && llm.apiKey) {
    config.llm = { baseUrl: llm.baseUrl, apiKey: llm.apiKey, model: llm.model };
  }

  const set = getLlmProviderSet();
  const configuredProviders = set.providers.filter((p) => Boolean(p.baseUrl && p.apiKey));
  if (configuredProviders.length > 0) {
    config.providerSet = {
      providers: set.providers.slice(0, SYNC_MAX_LLM_PROVIDERS).map((p) => ({
        id: p.id,
        label: p.label,
        baseUrl: p.baseUrl,
        apiKey: p.apiKey,
        model: p.model,
      })),
      activeId: set.activeId,
      failover: set.failover,
    };
  }

  return config;
}

/**
 * 将收到的 API 配置写入本机。
 * - 若收到 providerSet，按 id/baseUrl 合并供应商，本机已有非空密钥时优先保留本机密钥。
 * - 若仅收到旧版 llm 字段，则沿用单供应商合并规则。
 */
export async function applySyncApiConfig(config: SyncApiConfig): Promise<void> {
  if (config.providerSet && config.providerSet.providers.length > 0) {
    const localSet = getLlmProviderSet();
    const localById = new Map(localSet.providers.map((p) => [p.id, p]));
    const localByUrl = new Map(localSet.providers.map((p) => [p.baseUrl, p]));

    const merged: LlmProvider[] = [];
    const seenIds = new Set<string>();

    for (const remote of config.providerSet.providers) {
      const localMatch = localById.get(remote.id) ?? localByUrl.get(remote.baseUrl);
      const id = localMatch?.id ?? remote.id;
      if (seenIds.has(id)) continue;
      seenIds.add(id);
      merged.push({
        id,
        label: remote.label || localMatch?.label || '服务商',
        baseUrl: remote.baseUrl,
        apiKey: localMatch?.apiKey || remote.apiKey,
        model: remote.model || localMatch?.model || 'gpt-4o-mini',
      });
    }

    for (const local of localSet.providers) {
      if (seenIds.has(local.id)) continue;
      if (merged.length >= SYNC_MAX_LLM_PROVIDERS) break;
      // 保留本机已经配置了密钥但对方没有的服务商
      if (local.apiKey) {
        seenIds.add(local.id);
        merged.push(local);
      }
    }

    if (merged.length > 0) {
      const activeId = merged.some((p) => p.id === config.providerSet!.activeId)
        ? config.providerSet.activeId
        : merged.some((p) => p.id === localSet.activeId)
          ? localSet.activeId
          : merged[0]!.id;
      await setLlmProviderSet({
        providers: merged.slice(0, SYNC_MAX_LLM_PROVIDERS),
        activeId,
        failover: config.providerSet.failover,
      });
      return;
    }
  }

  if (config.llm && config.llm.baseUrl && config.llm.apiKey) {
    const local = getLlmConfig();
    await setLlmConfig({
      baseUrl: config.llm.baseUrl,
      apiKey: local.apiKey || config.llm.apiKey,
      model: config.llm.model || 'gpt-4o-mini',
    });
  }
}

// ---- 统一入口 ----

/**
 * 根据用户勾选收集 extras。
 */
export async function collectSyncExtras(options: LanSyncContentOptions): Promise<SyncExtras | undefined> {
  const extras: SyncExtras = {};
  if (options.photos) {
    const photos = await collectSyncPhotos();
    if (photos.length > 0) extras.photos = photos;
  }
  if (options.apiConfig) {
    const apiConfig = collectSyncApiConfig();
    if (apiConfig.llm || apiConfig.providerSet) extras.apiConfig = apiConfig;
  }
  if (options.inventory) {
    const inventory = await collectSyncInventory();
    if (inventory.length > 0) extras.inventory = inventory;
  }
  if (options.reminderPeriods) {
    const reminderPeriods = await collectSyncReminderPeriods();
    if (reminderPeriods.length > 0) extras.reminderPeriods = reminderPeriods;
  }
  if (
    !extras.photos?.length &&
    !extras.apiConfig &&
    !extras.inventory?.length &&
    !extras.reminderPeriods?.length
  ) {
    return undefined;
  }
  return extras;
}

/**
 * 应用收到的 extras。返回描述性统计。
 */
export async function applySyncExtras(
  extras: SyncExtras | undefined,
  options: { allowInventory?: boolean } = {},
): Promise<{ photos: number; apiConfig: boolean; inventory: number; reminderPeriods: number }> {
  if (!extras) return { photos: 0, apiConfig: false, inventory: 0, reminderPeriods: 0 };
  let photos = 0;
  let apiConfig = false;
  let inventory = 0;
  let reminderPeriods = 0;
  if (extras.photos?.length) {
    photos = await applySyncPhotos(extras.photos);
  }
  if (extras.apiConfig) {
    await applySyncApiConfig(extras.apiConfig);
    apiConfig = true;
  }
  if (options.allowInventory !== false && extras.inventory?.length) {
    inventory = await applySyncInventory(extras.inventory);
  }
  if (extras.reminderPeriods?.length) {
    reminderPeriods = await applySyncReminderPeriods(extras.reminderPeriods);
  }
  return { photos, apiConfig, inventory, reminderPeriods };
}

// ---- 工具函数 ----

function blobToBase64(blob: Blob): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => {
      const dataUrl = reader.result as string;
      // 去掉 data:image/jpeg;base64, 前缀
      const index = dataUrl.indexOf(',');
      resolve(index >= 0 ? dataUrl.slice(index + 1) : dataUrl);
    };
    reader.onerror = () => reject(new Error('Failed to read blob'));
    reader.readAsDataURL(blob);
  });
}

function base64ToBlob(base64: string, type: string): Blob {
  const binary = atob(base64);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i += 1) {
    bytes[i] = binary.charCodeAt(i);
  }
  return new Blob([bytes], { type });
}
