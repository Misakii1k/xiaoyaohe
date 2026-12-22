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
import type {
  InventoryActionType,
  InventoryOperationLog,
  InventorySource,
  LocalDate,
  MedicationPreDeductionEntry,
  ReminderPeriodSetting,
  Slot,
} from '../../db/schema';
import { roundStock } from '../../features/inventory';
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
/** 单药最多附带的最近库存流水条数（保持局域网与云同步账本一致） */
const SYNC_MAX_RECENT_INVENTORY_LOGS_PER_MED = 30;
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

const syncPreDeductionEntry = z.object({
  localDate: z.string().regex(/^\d{4}-\d{2}-\d{2}$/),
  occurrenceIds: z.array(z.string().max(120)).max(64),
  totalDose: z.number().finite().nonnegative(),
  doseUnit: z.string().min(1).max(40),
  updatedAt: z.number().finite().nonnegative(),
  dosesByOccurrenceId: z.record(z.string().max(120), z.number().finite().nonnegative()).optional(),
}).strict();

const syncInventoryOpLogEntry = z.object({
  id: z.string().min(1).max(120),
  medId: z.string().regex(MED_ID_PATTERN),
  medName: z.string().max(120),
  action: z.enum(['set', 'add', 'deduct', 'mark_empty', 'batch_deduct', 'undo']),
  previousRemaining: z.number().finite().nonnegative(),
  newRemaining: z.number().finite().nonnegative(),
  delta: z.number().finite(),
  unit: z.string().min(1).max(40),
  source: z.enum(['manual', 'ai', 'intake', 'wizard', 'batch', 'undo']),
  sourceNote: z.string().max(240).optional(),
  timestamp: z.number().finite().nonnegative(),
  canUndo: z.boolean().optional(),
  undoneLogId: z.string().max(120).optional(),
  intakeLogId: z.string().max(120).optional(),
  occurrenceIds: z.array(z.string().max(120)).max(256).optional(),
}).strict();

const syncInventoryEntry = z.object({
  medId: z.string().regex(MED_ID_PATTERN),
  inventory: z.object({
    remaining: z.number().finite().nonnegative(),
    unit: z.string().min(1).max(40),
    packageQuantity: z.number().finite().positive().optional(),
    packageUnit: z.string().min(1).max(16).optional(),
    lowThreshold: z.number().finite().nonnegative().optional(),
    sourceNote: z.string().max(200).optional(),
    updatedAt: z.number().finite().nonnegative().optional(),
  }).strict(),
  preDeduction: syncPreDeductionEntry.optional(),
  preDeductionsByDate: z.record(z.string().regex(/^\d{4}-\d{2}-\d{2}$/), syncPreDeductionEntry).optional(),
  lastPreDeductedAt: z.number().finite().nonnegative().optional(),
  recentLogs: z.array(syncInventoryOpLogEntry).max(SYNC_MAX_RECENT_INVENTORY_LOGS_PER_MED).optional(),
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

/** 在执行 applySnapshot 之前记录本机每味药的原始时间戳，防止 applyMedication 刷新 updatedAt 误拦截对端新库存。 */
export async function snapshotLocalMedUpdatedAt(): Promise<Map<string, number>> {
  const meds = await listMeds(true);
  const map = new Map<string, number>();
  for (const med of meds) {
    map.set(med.id, Math.max(0, med.updatedAt ?? 0));
  }
  return map;
}

function serializePreDeduction(entry: MedicationPreDeductionEntry): z.infer<typeof syncPreDeductionEntry> {
  const doses: Record<string, number> = {};
  if (entry.dosesByOccurrenceId) {
    for (const [k, v] of Object.entries(entry.dosesByOccurrenceId)) {
      if (k && k.length <= 120 && Number.isFinite(v) && v >= 0) {
        doses[k] = roundStock(v);
      }
    }
  }
  return {
    localDate: entry.localDate,
    occurrenceIds: entry.occurrenceIds.slice(0, 64),
    totalDose: Math.max(0, entry.totalDose),
    doseUnit: entry.doseUnit.slice(0, 40),
    updatedAt: Math.max(0, entry.updatedAt),
    ...(Object.keys(doses).length > 0 ? { dosesByOccurrenceId: doses } : {}),
  };
}

function deserializePreDeduction(entry: z.infer<typeof syncPreDeductionEntry>): MedicationPreDeductionEntry {
  return {
    localDate: entry.localDate as LocalDate,
    occurrenceIds: [...entry.occurrenceIds],
    totalDose: Math.max(0, entry.totalDose),
    doseUnit: entry.doseUnit,
    updatedAt: Math.max(0, entry.updatedAt),
    ...(entry.dosesByOccurrenceId ? { dosesByOccurrenceId: { ...entry.dosesByOccurrenceId } } : {}),
  };
}

function mergeLanPreDeductionEntry(
  local: MedicationPreDeductionEntry | undefined,
  remote: MedicationPreDeductionEntry | undefined,
): MedicationPreDeductionEntry | undefined {
  if (!local) return remote ? structuredClone(remote) : undefined;
  if (!remote) return structuredClone(local);
  if (local.localDate !== remote.localDate) {
    return remote.updatedAt >= local.updatedAt ? structuredClone(remote) : structuredClone(local);
  }
  const occurrenceIds = [...new Set([...local.occurrenceIds, ...remote.occurrenceIds])];
  const doses: Record<string, number> = {
    ...(local.dosesByOccurrenceId ?? {}),
    ...(remote.dosesByOccurrenceId ?? {}),
  };
  for (const id of Object.keys(doses)) {
    const lv = local.dosesByOccurrenceId?.[id];
    const rv = remote.dosesByOccurrenceId?.[id];
    if (lv !== undefined && rv !== undefined) doses[id] = Math.max(lv, rv);
  }
  const totalDose = Object.keys(doses).length > 0
    ? roundStock(Object.values(doses).reduce((sum, v) => sum + v, 0))
    : Math.max(local.totalDose, remote.totalDose);
  const newer = remote.updatedAt >= local.updatedAt ? remote : local;
  return {
    localDate: newer.localDate,
    occurrenceIds,
    totalDose,
    doseUnit: newer.doseUnit,
    updatedAt: Math.max(local.updatedAt, remote.updatedAt),
    ...(Object.keys(doses).length > 0 ? { dosesByOccurrenceId: doses } : {}),
  };
}

export async function collectSyncInventory(): Promise<SyncInventoryEntry[]> {
  const db = await openMedboxDatabase();
  const [meds, allLogs] = await Promise.all([listMeds(), db.getAll('inventoryLogs')]);
  const logsByMed = new Map<string, InventoryOperationLog[]>();
  for (const log of allLogs) {
    const bucket = logsByMed.get(log.medId);
    if (bucket) bucket.push(log);
    else logsByMed.set(log.medId, [log]);
  }
  const entries: SyncInventoryEntry[] = [];
  for (const med of meds) {
    if (med.deleted || !med.inventory) continue;
    if (!MED_ID_PATTERN.test(med.id)) continue;
    const inv = med.inventory;
    if (!Number.isFinite(inv.remaining) || inv.remaining < 0 || !inv.unit?.trim()) continue;
    const medLogs = (logsByMed.get(med.id) ?? [])
      .filter((log) => Number.isFinite(log.timestamp) && log.unit?.trim())
      .sort((a, b) => b.timestamp - a.timestamp || b.id.localeCompare(a.id))
      .slice(0, SYNC_MAX_RECENT_INVENTORY_LOGS_PER_MED);
    const maxLogTs = medLogs.reduce((max, log) => Math.max(max, log.timestamp), 0);
    const invUpdatedAt = Math.max(inv.updatedAt ?? 0, maxLogTs, med.preDeduction?.updatedAt ?? 0);
    const preMap: Record<string, z.infer<typeof syncPreDeductionEntry>> = {};
    if (med.preDeductionsByDate) {
      const dates = Object.keys(med.preDeductionsByDate).sort().slice(-30);
      for (const date of dates) {
        const entry = med.preDeductionsByDate[date];
        if (entry && entry.localDate) preMap[date] = serializePreDeduction(entry);
      }
    }
    const recentLogs = medLogs.map((log) => ({
      id: log.id.slice(0, 120),
      medId: med.id,
      medName: (log.medName || med.name).slice(0, 120),
      action: log.action as InventoryActionType,
      previousRemaining: Math.max(0, Number.isFinite(log.previousRemaining) ? log.previousRemaining : 0),
      newRemaining: Math.max(0, Number.isFinite(log.newRemaining) ? log.newRemaining : 0),
      delta: Number.isFinite(log.delta) ? log.delta : 0,
      unit: log.unit.trim().slice(0, 40),
      source: log.source as InventorySource,
      ...(log.sourceNote ? { sourceNote: log.sourceNote.slice(0, 240) } : {}),
      timestamp: Math.max(0, log.timestamp),
      ...(log.canUndo !== undefined ? { canUndo: Boolean(log.canUndo) } : {}),
      ...(log.undoneLogId ? { undoneLogId: log.undoneLogId.slice(0, 120) } : {}),
      ...(log.intakeLogId ? { intakeLogId: log.intakeLogId.slice(0, 120) } : {}),
      ...(log.occurrenceIds?.length ? { occurrenceIds: log.occurrenceIds.slice(0, 256) } : {}),
    }));
    entries.push({
      medId: med.id,
      inventory: {
        remaining: inv.remaining,
        unit: inv.unit.trim().slice(0, 40),
        ...(Number.isFinite(inv.packageQuantity) && (inv.packageQuantity ?? 0) > 0
          ? { packageQuantity: inv.packageQuantity }
          : {}),
        ...(inv.packageUnit?.trim() ? { packageUnit: inv.packageUnit.trim().slice(0, 16) } : {}),
        ...(Number.isFinite(inv.lowThreshold) && (inv.lowThreshold ?? -1) >= 0
          ? { lowThreshold: inv.lowThreshold }
          : {}),
        ...(inv.sourceNote ? { sourceNote: inv.sourceNote.slice(0, 200) } : {}),
        ...(invUpdatedAt > 0 ? { updatedAt: invUpdatedAt } : {}),
      },
      ...(med.preDeduction ? { preDeduction: serializePreDeduction(med.preDeduction) } : {}),
      ...(Object.keys(preMap).length > 0 ? { preDeductionsByDate: preMap } : {}),
      ...(med.lastPreDeductedAt !== undefined && Number.isFinite(med.lastPreDeductedAt)
        ? { lastPreDeductedAt: Math.max(0, med.lastPreDeductedAt) }
        : {}),
      ...(recentLogs.length > 0 ? { recentLogs } : {}),
      updatedAt: invUpdatedAt > 0 ? invUpdatedAt : Math.max(0, med.updatedAt ?? 0),
    });
    if (entries.length >= SYNC_MAX_INVENTORY_ITEMS) break;
  }
  return entries;
}

export async function applySyncInventory(
  items: SyncInventoryEntry[],
  options: { localUpdatedAtBeforeSnapshot?: ReadonlyMap<string, number> } = {},
): Promise<number> {
  if (items.length === 0) return 0;
  const db = await openMedboxDatabase();
  const tx = db.transaction(['meds', 'inventoryLogs'], 'readwrite');
  const medStore = tx.objectStore('meds');
  const logStore = tx.objectStore('inventoryLogs');
  let applied = 0;
  try {
    for (const item of items) {
      const current = await medStore.get(item.medId);
      if (!current || current.deleted) continue;

      const existingLogs = await logStore.index('byMed').getAll(item.medId);
      const existingLogIds = new Set(existingLogs.map((l) => l.id));
      const localMaxLogTs = existingLogs.reduce((max, log) => Math.max(max, Number.isFinite(log.timestamp) ? log.timestamp : 0), 0);
      const remoteMaxLogTs = (item.recentLogs ?? []).reduce((max, log) => Math.max(max, log.timestamp), 0);

      // 使用独立库存时间戳判定新旧，避开 applyMedication 刷新 med.updatedAt 造成的误跳过；
      // 仅当旧端未传 inventory.updatedAt 且无流水时，才回退到 applySnapshot 之前的 med.updatedAt。
      const preSnapshotUpdatedAt = options.localUpdatedAtBeforeSnapshot?.get(item.medId);
      const localExplicitInvTime = Math.max(
        current.inventory?.updatedAt ?? 0,
        localMaxLogTs,
        current.preDeduction?.updatedAt ?? 0,
      );
      const localInvTime = localExplicitInvTime > 0
        ? localExplicitInvTime
        : Math.max(0, preSnapshotUpdatedAt ?? current.updatedAt ?? 0);
      const remoteInvTime = Math.max(
        item.inventory.updatedAt ?? 0,
        remoteMaxLogTs,
        item.preDeduction?.updatedAt ?? 0,
        item.updatedAt,
      );

      // 补齐对端携带的缺失库存流水，确保双开局域网同步 + 云同步时流水账本一致。
      let logsAdded = 0;
      if (item.recentLogs?.length) {
        for (const remoteLog of item.recentLogs) {
          if (existingLogIds.has(remoteLog.id)) continue;
          await logStore.put({ ...remoteLog });
          existingLogIds.add(remoteLog.id);
          logsAdded += 1;
        }
      }

      // 合并多日预扣账本（取并集，不因一端较旧而丢掉另一端提前分好的日期）。
      const mergedPreMap: Record<string, MedicationPreDeductionEntry> = {};
      if (current.preDeductionsByDate) {
        for (const [d, entry] of Object.entries(current.preDeductionsByDate)) {
          if (entry?.localDate) mergedPreMap[d] = structuredClone(entry);
        }
      }
      if (current.preDeduction?.localDate && !mergedPreMap[current.preDeduction.localDate]) {
        mergedPreMap[current.preDeduction.localDate] = structuredClone(current.preDeduction);
      }
      const incomingPreMap: Record<string, MedicationPreDeductionEntry> = {};
      if (item.preDeductionsByDate) {
        for (const [d, entry] of Object.entries(item.preDeductionsByDate)) {
          incomingPreMap[d] = deserializePreDeduction(entry);
        }
      }
      if (item.preDeduction && !incomingPreMap[item.preDeduction.localDate]) {
        incomingPreMap[item.preDeduction.localDate] = deserializePreDeduction(item.preDeduction);
      }
      let preChanged = false;
      for (const [date, remoteEntry] of Object.entries(incomingPreMap)) {
        const before = mergedPreMap[date];
        const merged = mergeLanPreDeductionEntry(before, remoteEntry);
        if (merged && JSON.stringify(before) !== JSON.stringify(merged)) {
          mergedPreMap[date] = merged;
          preChanged = true;
        }
      }
      const mergedDates = Object.keys(mergedPreMap).sort();
      let latestPre = current.preDeduction;
      if (mergedDates.length > 0) {
        latestPre = mergedPreMap[mergedDates[mergedDates.length - 1]!]!;
        for (const date of mergedDates) {
          const candidate = mergedPreMap[date]!;
          if (
            candidate.updatedAt > latestPre.updatedAt
            || (candidate.updatedAt === latestPre.updatedAt && candidate.localDate > latestPre.localDate)
          ) {
            latestPre = candidate;
          }
        }
      }

      const localHasInventory = Boolean(current.inventory);
      const adoptRemoteStock = !localHasInventory || remoteInvTime > localInvTime;
      if (!adoptRemoteStock && !preChanged && logsAdded === 0) {
        continue;
      }

      if (adoptRemoteStock || preChanged) {
        const nextInventory = adoptRemoteStock
          ? {
              ...item.inventory,
              updatedAt: remoteInvTime,
              ...(current.inventory?.lastReminderAt !== undefined
                ? { lastReminderAt: current.inventory.lastReminderAt }
                : {}),
            }
          : current.inventory;
        const next = {
          ...current,
          ...(nextInventory ? { inventory: nextInventory } : {}),
          ...(latestPre ? { preDeduction: latestPre } : {}),
          ...(mergedDates.length > 0 ? { preDeductionsByDate: mergedPreMap } : {}),
          ...(item.lastPreDeductedAt !== undefined
            ? { lastPreDeductedAt: Math.max(current.lastPreDeductedAt ?? 0, item.lastPreDeductedAt) }
            : {}),
          updatedAt: Math.max(current.updatedAt ?? 0, remoteInvTime),
        };
        await medStore.put(next);
      }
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
  options: { allowInventory?: boolean; localUpdatedAtBeforeSnapshot?: ReadonlyMap<string, number> } = {},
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
    inventory = await applySyncInventory(extras.inventory, {
      localUpdatedAtBeforeSnapshot: options.localUpdatedAtBeforeSnapshot,
    });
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
