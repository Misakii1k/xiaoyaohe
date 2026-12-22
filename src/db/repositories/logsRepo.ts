import type { IDBPTransaction } from 'idb';
import { openMedboxDatabase as db, uid, type MedboxDB } from '../connection';
import { notifyDataChanged } from '../databaseEvents';
import {
  addLocalDays,
  createScheduleRevision,
  getMedicationExpiryLocalDate,
  isMedicationExpiredOn,
  toLocalDate,
} from '../../domain/medicationSchedule';
import {
  areDoseUnitsCompatible,
  deductInventory,
  estimateDaysLeft,
  getConfirmedDose,
  isLowStock,
  roundStock,
} from '../../features/inventory';
import type {
  IntakeLog,
  InventoryOperationLog,
  InventorySource,
  LocalDate,
  Medication,
  MedicationOccurrence,
  MedicationPreDeductionEntry,
  MedicationScheduleRevision,
  ReminderRule,
  StructuredDose,
} from '../schema';
import { normalizeMedication } from '../normalization';
import { listRulesByMed } from './rulesRepo';
import { MedicationIntakeError, type MedicationIntakeErrorCode } from '../errors';
import {
  effectiveInventoryLogs,
  nextInventoryOperationTimestamp,
} from '../inventoryHelpers';

export { MedicationIntakeError, type MedicationIntakeErrorCode };

export async function listLogsByDay(dayStartMs: number, dayEndMs: number): Promise<IntakeLog[]> {
  const d = await db();
  const range = IDBKeyRange.bound(dayStartMs, dayEndMs);
  return d.getAllFromIndex('logs', 'byDue', range);
}

export async function listLogsByRange(start: number, end: number): Promise<IntakeLog[]> {
  const d = await db();
  const range = IDBKeyRange.bound(start, end);
  const all = await d.getAllFromIndex('logs', 'byDue', range);
  return all
    .filter((l) => !(l as { deleted?: boolean }).deleted)
    .sort((a, b) => a.dueAt - b.dueAt);
}

export async function listLogs(): Promise<IntakeLog[]> {
  return (await db()).getAll('logs');
}

export async function getLog(id: string): Promise<IntakeLog | undefined> {
  return (await db()).get('logs', id);
}

export async function getLogForOccurrence(
  occurrence: MedicationOccurrence,
): Promise<IntakeLog | undefined> {
  const d = await db();
  const [current, legacy] = await Promise.all([
    d.get('logs', occurrence.id),
    d.get('logs', occurrence.legacyLogId),
  ]);
  if (!current) return legacy;
  if (!legacy) return current;
  return current.updatedAt >= legacy.updatedAt ? current : legacy;
}

export async function putLog(log: IntakeLog): Promise<void> {
  log.updatedAt = Date.now();
  await (await db()).put('logs', log);
  notifyDataChanged('logs');
}

export type IntakeAction = 'taken' | 'skipped';

export interface IntakeMutationResult {
  med: Medication;
  log?: IntakeLog;
  inventoryChanged: boolean;
  lowStock: boolean;
  lowStockMessage?: string;
}

export interface IntakeInventoryEffectAccess {
  getMedication: (medId: string) => Promise<Medication | undefined>;
  putMedication: (med: Medication) => Promise<unknown>;
  getInventoryLog: (logId: string) => Promise<InventoryOperationLog | undefined>;
  listMedicationInventoryLogs: (medId: string) => Promise<InventoryOperationLog[]>;
  putInventoryLog: (log: InventoryOperationLog) => Promise<unknown>;
}

export interface IntakeInventoryEffectRevertResult {
  restored: boolean;
  conflict?: string;
  med?: Medication;
  auditLog?: InventoryOperationLog;
}

/**
 * Reverts a device-local intake inventory effect only when every durable link
 * and current-state invariant still matches. Legacy deltas without a linked
 * operation are deliberately not restored because their stock baseline cannot
 * be verified.
 */
export async function revertLinkedIntakeInventoryEffect(
  intake: IntakeLog,
  access: IntakeInventoryEffectAccess,
  options: { conflict: 'throw' | 'detach'; now?: number } = { conflict: 'throw' },
): Promise<IntakeInventoryEffectRevertResult> {
  if (intake.status !== 'taken' || intake.preDeducted) return { restored: false };
  const hasDelta = Number.isFinite(intake.inventoryDelta) && (intake.inventoryDelta ?? 0) > 0;
  const linkedLogId = intake.inventoryOperationLogId;
  if (!hasDelta && !linkedLogId) return { restored: false };

  const linkedLog = linkedLogId ? await access.getInventoryLog(linkedLogId) : undefined;
  const med = await access.getMedication(intake.medId);
  const medLogs = linkedLog ? await access.listMedicationInventoryLogs(intake.medId) : [];
  let conflict: string | undefined;
  if (!hasDelta || !linkedLogId || !linkedLog) {
    conflict = '关联的库存日志不存在，无法确认当前库存状态';
  } else if (!linkedLog.canUndo) {
    conflict = '关联的库存操作已失效或已撤回';
  } else if (
    linkedLog.intakeLogId !== intake.id
    || linkedLog.medId !== intake.medId
    || linkedLog.action !== 'deduct'
    || roundStock(-linkedLog.delta) !== roundStock(intake.inventoryDelta!)
    || roundStock(linkedLog.previousRemaining - linkedLog.newRemaining) !== roundStock(intake.inventoryDelta!)
  ) {
    conflict = '服药记录与库存日志的双向关联不一致';
  } else if (effectiveInventoryLogs(medLogs)[0]?.id !== linkedLog.id) {
    conflict = '关联的库存扣减不是该药最近仍有效的库存操作';
  } else if (!med?.inventory) {
    conflict = '药品当前未设置库存';
  } else if (!areDoseUnitsCompatible(med.inventory.unit, linkedLog.unit)) {
    conflict = `当前库存单位为 ${med.inventory.unit}，日志单位为 ${linkedLog.unit}`;
  } else if (roundStock(med.inventory.remaining) !== roundStock(linkedLog.newRemaining)) {
    conflict = `当前库存为 ${med.inventory.remaining}${med.inventory.unit}，与日志记录的 ${linkedLog.newRemaining}${linkedLog.unit} 不一致`;
  }

  if (conflict) {
    if (options.conflict === 'throw') {
      throw new MedicationIntakeError('inventory-effect-conflict', `库存恢复冲突：${conflict}`);
    }
    // A LAN status still wins, but this phone must drop the unverifiable local
    // effect and make any surviving linked operation non-undoable.
    delete intake.inventoryDelta;
    delete intake.inventoryOperationLogId;
    if (linkedLog?.canUndo) {
      linkedLog.canUndo = false;
      await access.putInventoryLog(linkedLog);
    }
    return { restored: false, conflict };
  }

  const currentMed = med!;
  const currentInventory = currentMed.inventory!;
  const previousRemaining = currentInventory.remaining;
  const effectiveNow = options.now ?? Date.now();
  currentInventory.remaining = roundStock(linkedLog!.previousRemaining);
  currentInventory.updatedAt = effectiveNow;
  currentMed.updatedAt = effectiveNow;
  linkedLog!.canUndo = false;
  const auditLog: InventoryOperationLog = {
    id: uid(),
    medId: currentMed.id,
    medName: currentMed.name,
    action: 'undo',
    previousRemaining,
    newRemaining: currentInventory.remaining,
    delta: roundStock(currentInventory.remaining - previousRemaining),
    unit: currentInventory.unit,
    source: 'undo',
    sourceNote: '取消服药记录，恢复对应库存扣减',
    timestamp: nextInventoryOperationTimestamp(medLogs, options.now),
    canUndo: false,
    undoneLogId: linkedLog!.id,
    intakeLogId: intake.id,
  };
  delete intake.inventoryDelta;
  delete intake.inventoryOperationLogId;
  await access.putMedication(currentMed);
  await access.putInventoryLog(linkedLog!);
  await access.putInventoryLog(auditLog);
  return { restored: true, med: currentMed, auditLog };
}

/**
 * Applies one occurrence action and its inventory delta in the same IndexedDB
 * transaction. Passing undefined removes the action (derived pending state).
 */
export async function setOccurrenceAction(
  occurrence: MedicationOccurrence,
  action: IntakeAction | undefined,
  options: { ackAt?: number; confirmedDose?: StructuredDose; source?: InventorySource } = {},
): Promise<IntakeMutationResult> {
  const d = await db();
  const tx = d.transaction(['meds', 'rules', 'scheduleRevisions', 'logs', 'inventoryLogs'], 'readwrite');
  try {
    const result = await applyOccurrenceAction(buildOccurrenceActionAccess(tx), occurrence, action, options);
    await tx.done;
    notifyDataChanged('logs');
    if (result.inventoryChanged) notifyDataChanged('inventory');
    return result;
  } catch (error) {
    try { tx.abort(); } catch { /* Transaction may already be closed. */ }
    await tx.done.catch(() => undefined);
    throw error;
  }
}

/**
 * 批量版本：同一事务内逐条应用（供“全部已服用”等场景），任一条失败则整批回滚。
 * 同一药品的多条 occurrence 在事务内共享同一条最新药品记录（库存/剂量逐条生效）。
 */
export async function setOccurrenceActions(
  occurrences: readonly MedicationOccurrence[],
  action: IntakeAction | undefined,
  options: { ackAt?: number; confirmedDose?: StructuredDose; source?: InventorySource } = {},
): Promise<IntakeMutationResult[]> {
  if (occurrences.length === 0) return [];
  const d = await db();
  const tx = d.transaction(['meds', 'rules', 'scheduleRevisions', 'logs', 'inventoryLogs'], 'readwrite');
  try {
    const access = buildOccurrenceActionAccess(tx);
    const results: IntakeMutationResult[] = [];
    for (const occurrence of occurrences) {
      results.push(await applyOccurrenceAction(access, occurrence, action, options));
    }
    await tx.done;
    notifyDataChanged('logs');
    if (results.some((r) => r.inventoryChanged)) notifyDataChanged('inventory');
    return results;
  } catch (error) {
    try { tx.abort(); } catch { /* Transaction may already be closed. */ }
    await tx.done.catch(() => undefined);
    throw error;
  }
}

/** 单个事务内对药品/日志/库存等 store 的访问器（单条与批量动作共用）。 */
interface OccurrenceActionAccess {
  getMedication(medId: string): Promise<Medication | undefined>;
  putMedication(value: Medication): Promise<void>;
  getLog(logId: string): Promise<IntakeLog | undefined>;
  putLog(value: IntakeLog): Promise<void>;
  deleteLog(logId: string): Promise<void>;
  getInventoryLog(logId: string): Promise<InventoryOperationLog | undefined>;
  listMedicationInventoryLogs(medId: string): Promise<InventoryOperationLog[]>;
  putInventoryLog(value: InventoryOperationLog): Promise<void>;
  listRulesByMed(medId: string): Promise<ReminderRule[]>;
  putScheduleRevision(value: MedicationScheduleRevision): Promise<void>;
  abort(): void;
}

function buildOccurrenceActionAccess(
  tx: IDBPTransaction<MedboxDB, ['meds', 'rules', 'scheduleRevisions', 'logs', 'inventoryLogs'], 'readwrite'>,
): OccurrenceActionAccess {
  const medStore = tx.objectStore('meds');
  const logStore = tx.objectStore('logs');
  const inventoryLogStore = tx.objectStore('inventoryLogs');
  const rulesStore = tx.objectStore('rules');
  const revisionsStore = tx.objectStore('scheduleRevisions');
  return {
    getMedication: async (medId) => {
      const value = await medStore.get(medId);
      return value ? normalizeMedication(value) : undefined;
    },
    putMedication: async (value) => { await medStore.put(value); },
    getLog: (logId) => logStore.get(logId),
    putLog: async (value) => { await logStore.put(value); },
    deleteLog: (logId) => logStore.delete(logId),
    getInventoryLog: (logId) => inventoryLogStore.get(logId),
    listMedicationInventoryLogs: (medId) => inventoryLogStore.index('byMed').getAll(medId),
    putInventoryLog: async (value) => { await inventoryLogStore.put(value); },
    listRulesByMed: (medId) => rulesStore.index('byMed').getAll(medId),
    putScheduleRevision: async (value) => { await revisionsStore.put(value); },
    abort: () => { try { tx.abort(); } catch { /* Transaction may already be closed. */ } },
  };
}

/** 单条 occurrence 动作的事务内实现（单条与批量共用）。失败时回滚整个事务并抛出。 */
async function applyOccurrenceAction(
  access: OccurrenceActionAccess,
  occurrence: MedicationOccurrence,
  action: IntakeAction | undefined,
  options: { ackAt?: number; confirmedDose?: StructuredDose; source?: InventorySource } = {},
): Promise<IntakeMutationResult> {
  const med = await access.getMedication(occurrence.medId);
  if (!med) {
    access.abort();
    throw new MedicationIntakeError('medication-not-found', '找不到对应药品');
  }
  const [currentLog, legacyLog] = await Promise.all([
    access.getLog(occurrence.id),
    access.getLog(occurrence.legacyLogId),
  ]);
  const previous = currentLog && legacyLog
    ? currentLog.updatedAt >= legacyLog.updatedAt
      ? currentLog
      : legacyLog
    : currentLog ?? legacyLog;
  const now = options.ackAt ?? Date.now();
  let inventoryChanged = false;
  let inventoryDelta: number | undefined;
  let inventoryOperationLogId: string | undefined;
  let lowStock = false;
  let lowStockMessage: string | undefined;
  // 只对分药向导实际包含的服药时段跳过扣减；同日后补的新时段仍会正常扣库存。
  const occurrencePreDeducted = isOccurrencePreDeducted(med, occurrence);

  if (options.confirmedDose) {
    const quantity = options.confirmedDose.quantity;
    const unit = options.confirmedDose.unit.trim();
    if (Number.isFinite(quantity) && quantity > 0 && unit) {
      med.doseQuantity = quantity;
      med.doseUnit = unit;
      med.doseSourceText = med.amountPerDose;
      med.doseReviewRequired = false;
      delete med.doseMigrationSuggestion;
    }
  }

  const occurrenceDose =
    Number.isFinite(options.confirmedDose?.quantity) && (options.confirmedDose?.quantity ?? 0) > 0 && options.confirmedDose?.unit.trim()
      ? { quantity: options.confirmedDose!.quantity, unit: options.confirmedDose!.unit.trim() }
      : Number.isFinite(occurrence.doseQuantity) && (occurrence.doseQuantity ?? 0) > 0 && occurrence.doseUnit?.trim()
        ? { quantity: occurrence.doseQuantity as number, unit: occurrence.doseUnit.trim() }
        : getConfirmedDose(med);

  if (action === 'taken' && previous?.status !== 'taken') {
    if (isMedicationExpiredOn(med, occurrence.localDate)) {
      access.abort();
      throw new MedicationIntakeError(
        'expired',
        `${med.name} 已于 ${getMedicationExpiryLocalDate(med) ?? '此前'} 过期，不能记录服用`,
      );
    }
    if (med.inventory && !occurrencePreDeducted) {
      // A legacy free-text dose must never block an intake record or be used
      // to guess an inventory delta. Structured but incompatible doses still
      // fail atomically so inventory cannot become inconsistent.
      if (occurrenceDose) {
        const inventoryResult = deductInventory(med, occurrenceDose, { allowPartial: true });
        if (inventoryResult.reviewRequired) {
          access.abort();
          throw new MedicationIntakeError(
            'dose-review-required',
            inventoryResult.message ?? `${med.name} 的剂量需要复核`,
          );
        }
        // 库存不足时不再阻塞：allowPartial 已将库存扣至 0，继续记录服药。
        inventoryChanged = inventoryResult.changed;
        inventoryDelta = inventoryResult.changed
          ? (inventoryResult.deductedQuantity ?? occurrenceDose.quantity)
          : undefined;
        lowStock = inventoryResult.low;
        lowStockMessage = inventoryResult.message;
      }
    }
  } else if (previous?.status === 'taken' && action !== 'taken') {
    // 预扣标记的记录撤销时不回滚库存（药仍分装在药盒格中）。
    if (!previous.preDeducted && (previous.inventoryDelta != null || previous.inventoryOperationLogId)) {
      try {
        const reverted = await revertLinkedIntakeInventoryEffect(previous, {
          getMedication: access.getMedication,
          putMedication: access.putMedication,
          getInventoryLog: access.getInventoryLog,
          listMedicationInventoryLogs: access.listMedicationInventoryLogs,
          putInventoryLog: access.putInventoryLog,
        }, { conflict: 'throw', now });
        inventoryChanged = reverted.restored;
        // revert 已把恢复后的库存写入 store；同步本地快照，避免下面
        // 统一 putMedication(med) 把撤销前的旧剩余量回写回去。
        if (inventoryChanged) {
          const fresh = await access.getMedication(med.id);
          if (fresh?.inventory) med.inventory = fresh.inventory;
        }
      } catch (error) {
        access.abort();
        throw error;
      }
    }
  }

  if (inventoryChanged || options.confirmedDose) {
    const prevStock = roundStock((med.inventory?.remaining ?? 0) + (action === 'taken' ? (inventoryDelta ?? 0) : 0));
    if (inventoryChanged && med.inventory) {
      med.inventory.updatedAt = now;
    }
    med.updatedAt = now;
    await access.putMedication(med);
    if (inventoryChanged && med.inventory && action === 'taken') {
      const medLogs = await access.listMedicationInventoryLogs(med.id);
      const operationId = uid();
      await access.putInventoryLog({
        id: operationId,
        medId: med.id,
        medName: med.name,
        action: 'deduct',
        previousRemaining: prevStock,
        newRemaining: med.inventory.remaining,
        delta: roundStock(-(inventoryDelta ?? 0)),
        unit: med.inventory.unit || '片',
        source: options.source ?? 'intake',
        sourceNote: `服药打卡减掉 (${occurrence.localDate} ${occurrence.timeLocal})`,
        timestamp: nextInventoryOperationTimestamp(medLogs),
        canUndo: true,
        intakeLogId: occurrence.id,
      });
      inventoryOperationLogId = operationId;
    }
    if (options.confirmedDose) {
      const rules = await access.listRulesByMed(med.id);
      for (const rule of rules) {
        await access.putScheduleRevision(
          createScheduleRevision(med, rule, {
            effectiveDate: occurrence.localDate,
            createdAt: now,
          }),
        );
      }
    }
  }

  if (currentLog) await access.deleteLog(currentLog.id);
  if (legacyLog && legacyLog.id !== currentLog?.id) await access.deleteLog(legacyLog.id);

  let nextLog: IntakeLog | undefined;
  if (action) {
    nextLog = {
      id: occurrence.id,
      occurrenceId: occurrence.id,
      scheduleRevisionId: occurrence.scheduleRevisionId,
      sourceRuleId: occurrence.sourceRuleId,
      medId: occurrence.medId,
      slot: occurrence.slot,
      dueAt: occurrence.dueAt,
      status: action,
      ackAt: now,
      inventoryDelta:
        action === 'taken'
          ? previous?.status === 'taken'
            ? previous.inventoryDelta
            : inventoryDelta
          : undefined,
      inventoryOperationLogId:
        action === 'taken'
          ? previous?.status === 'taken'
            ? previous.inventoryOperationLogId
            : inventoryOperationLogId
          : undefined,
      // 若该具体时段已通过分药向导预扣，撤销时不回滚库存；重复确认已服时保留原 preDeducted 归因。
      preDeducted: action === 'taken'
        ? (previous?.status === 'taken' ? previous.preDeducted : occurrencePreDeducted)
        : undefined,
      updatedAt: now,
    };
    await access.putLog(nextLog);
  }
  return { med, log: nextLog, inventoryChanged, lowStock, lowStockMessage };
}

const PRE_DEDUCTION_RETENTION_PAST_DAYS = 14;

function normalizePreDeductionEntry(
  raw: unknown,
  fallbackDate?: LocalDate,
): MedicationPreDeductionEntry | undefined {
  if (!raw || typeof raw !== 'object') return undefined;
  const obj = raw as Record<string, unknown>;
  const localDate = (typeof obj.localDate === 'string' && obj.localDate
    ? obj.localDate
    : typeof obj.date === 'string' && obj.date
      ? obj.date
      : fallbackDate) as LocalDate | undefined;
  if (!localDate) return undefined;
  const rawIds = Array.isArray(obj.occurrenceIds) ? obj.occurrenceIds.filter((x): x is string => typeof x === 'string' && x.length > 0) : [];
  const rawDoses = obj.dosesByOccurrenceId && typeof obj.dosesByOccurrenceId === 'object'
    ? (obj.dosesByOccurrenceId as Record<string, unknown>)
    : undefined;
  const dosesByOccurrenceId: Record<string, number> = {};
  if (rawDoses) {
    for (const [k, v] of Object.entries(rawDoses)) {
      if (typeof v === 'number' && Number.isFinite(v) && v > 0) dosesByOccurrenceId[k] = roundStock(v);
    }
  }
  const occurrenceIds = [...new Set([...rawIds, ...Object.keys(dosesByOccurrenceId)])];
  const totalDose = typeof obj.totalDose === 'number' && Number.isFinite(obj.totalDose)
    ? roundStock(obj.totalDose)
    : roundStock(Object.values(dosesByOccurrenceId).reduce((sum, v) => sum + v, 0));
  const updatedAt = typeof obj.updatedAt === 'number' && Number.isFinite(obj.updatedAt)
    ? obj.updatedAt
    : typeof obj.deductedAt === 'number' && Number.isFinite(obj.deductedAt)
      ? obj.deductedAt
      : 0;
  const entry: MedicationPreDeductionEntry = {
    localDate,
    occurrenceIds,
    totalDose,
    doseUnit: typeof obj.doseUnit === 'string' ? obj.doseUnit.trim() : '',
    updatedAt,
  };
  if (Object.keys(dosesByOccurrenceId).length > 0) {
    entry.dosesByOccurrenceId = dosesByOccurrenceId;
  }
  return entry;
}

function collectPreDeductionMap(med: Medication): Record<string, MedicationPreDeductionEntry> {
  const map: Record<string, MedicationPreDeductionEntry> = {};
  const add = (entry: MedicationPreDeductionEntry | undefined) => {
    if (!entry || entry.occurrenceIds.length === 0) return;
    const prev = map[entry.localDate];
    if (!prev || entry.updatedAt >= prev.updatedAt) {
      map[entry.localDate] = structuredClone(entry);
    }
  };
  if (med.preDeduction) {
    const rawPre = med.preDeduction as unknown as Record<string, unknown>;
    const otherDays = rawPre.otherDays;
    if (otherDays && typeof otherDays === 'object') {
      for (const [d, item] of Object.entries(otherDays as Record<string, unknown>)) {
        add(normalizePreDeductionEntry(item, d as LocalDate));
      }
    }
    add(normalizePreDeductionEntry(med.preDeduction));
  }
  if (med.preDeductionsByDate) {
    for (const [d, entry] of Object.entries(med.preDeductionsByDate)) {
      add(normalizePreDeductionEntry(entry, d as LocalDate));
    }
  }
  return map;
}

/** 获取药品在指定日期的预扣账本（兼容多日表 preDeductionsByDate、原生 otherDays 及单日 preDeduction）。 */
export function getPreDeductionForDate(
  med: Medication,
  localDate: LocalDate,
): MedicationPreDeductionEntry | undefined {
  const fromMap = med.preDeductionsByDate?.[localDate];
  if (fromMap) {
    const normalized = normalizePreDeductionEntry(fromMap, localDate);
    if (normalized?.localDate === localDate) return normalized;
  }
  if (med.preDeduction) {
    const root = normalizePreDeductionEntry(med.preDeduction);
    if (root?.localDate === localDate) return root;
    const otherDays = (med.preDeduction as unknown as { otherDays?: Record<string, unknown> }).otherDays;
    if (otherDays && otherDays[localDate]) {
      const fromOther = normalizePreDeductionEntry(otherDays[localDate], localDate);
      if (fromOther?.localDate === localDate) return fromOther;
    }
  }
  return undefined;
}

/** 写入或更新多日预扣账本，自动保留近 14 天与所有未来已分日期，并同步单日 preDeduction 兼容字段。 */
export function upsertPreDeductionEntries(
  med: Medication,
  updates: readonly MedicationPreDeductionEntry[],
  referenceDate: LocalDate,
): void {
  const map = collectPreDeductionMap(med);
  for (const entry of updates) {
    if (entry.occurrenceIds.length > 0) {
      map[entry.localDate] = structuredClone(entry);
    } else {
      delete map[entry.localDate];
    }
  }
  const cutoff = addLocalDays(referenceDate, -PRE_DEDUCTION_RETENTION_PAST_DAYS);
  for (const date of Object.keys(map)) {
    if (date < cutoff) delete map[date];
  }
  const remainingDates = Object.keys(map).sort();
  if (remainingDates.length === 0) {
    delete med.preDeductionsByDate;
    delete med.preDeduction;
    return;
  }
  med.preDeductionsByDate = map;
  let latest = map[remainingDates[remainingDates.length - 1]!]!;
  for (const date of remainingDates) {
    const candidate = map[date]!;
    if (
      candidate.updatedAt > latest.updatedAt
      || (candidate.updatedAt === latest.updatedAt && candidate.localDate > latest.localDate)
    ) {
      latest = candidate;
    }
  }
  med.preDeduction = structuredClone(latest);
}

/** 从预扣账本中移除指定 occurrenceIds（供批量扣减撤回时还原未预扣状态）。 */
export function prunePreDeductionOccurrenceIds(
  med: Medication,
  occurrenceIdsToRemove: readonly string[],
): boolean {
  if (occurrenceIdsToRemove.length === 0) return false;
  const removeSet = new Set(occurrenceIdsToRemove);
  const map = collectPreDeductionMap(med);
  let changed = false;
  for (const [date, entry] of Object.entries(map)) {
    const filteredIds = entry.occurrenceIds.filter((id) => !removeSet.has(id));
    if (filteredIds.length === entry.occurrenceIds.length) continue;
    changed = true;
    if (filteredIds.length === 0) {
      delete map[date];
      continue;
    }
    const nextDoses: Record<string, number> = {};
    if (entry.dosesByOccurrenceId) {
      for (const id of filteredIds) {
        if (entry.dosesByOccurrenceId[id] !== undefined) {
          nextDoses[id] = entry.dosesByOccurrenceId[id]!;
        }
      }
    }
    const nextTotal = Object.keys(nextDoses).length > 0
      ? roundStock(Object.values(nextDoses).reduce((sum, v) => sum + v, 0))
      : entry.totalDose;
    map[date] = {
      ...entry,
      occurrenceIds: filteredIds,
      totalDose: nextTotal,
      updatedAt: Date.now(),
      ...(Object.keys(nextDoses).length > 0 ? { dosesByOccurrenceId: nextDoses } : { dosesByOccurrenceId: undefined }),
    };
  }
  if (!changed) return false;
  const remainingDates = Object.keys(map).sort();
  if (remainingDates.length === 0) {
    delete med.preDeductionsByDate;
    delete med.preDeduction;
  } else {
    med.preDeductionsByDate = map;
    med.preDeduction = structuredClone(map[remainingDates[remainingDates.length - 1]!]!);
  }
  return true;
}

/**
 * 判断药品是否在指定日期存在成功的分药预扣。
 * preDeductionsByDate / preDeduction 是按时段记录；lastPreDeductedAt 仅兼容旧版整日标记。
 */
export function isPreDeductedToday(med: Medication, localDate: LocalDate): boolean {
  const entry = getPreDeductionForDate(med, localDate);
  if (entry && entry.occurrenceIds.length > 0) return true;
  return !med.preDeductionsByDate && !med.preDeduction && !!med.lastPreDeductedAt && toLocalDate(new Date(med.lastPreDeductedAt)) === localDate;
}

export function isOccurrencePreDeducted(
  med: Medication,
  occurrence: Pick<MedicationOccurrence, 'id' | 'localDate'>,
): boolean {
  const entry = getPreDeductionForDate(med, occurrence.localDate);
  if (entry) {
    return entry.occurrenceIds.includes(occurrence.id);
  }
  // 兼容 0.9.1 当天已经产生的整日预扣，避免升级后重复扣一次。
  return !med.preDeduction && !med.preDeductionsByDate && isPreDeductedToday(med, occurrence.localDate);
}

export interface PreDeductionEntry {
  occurrenceId: string;
  /** 可选：该时段所属本地日期；缺省使用 recordPreDeduction 第三参数 localDate。 */
  localDate?: LocalDate;
  quantity: number;
  unit: string;
}

export interface PreDeductionResult {
  med: Medication;
  deducted: number;
  deductedOccurrences: number;
  skippedOccurrences: number;
  remaining: number;
  skipped: boolean;
  lowStock: boolean;
  lowStockMessage?: string;
  adviceMessage?: string;
  /** 本次被跳过的具体原因（不含正常的“已预扣不重复扣”），用于分药完成页显性提醒用户。 */
  skipReasons?: string[];
}

/**
 * 按具体服药时段预扣库存（支持单日与多日/一周连续分药原子落账）。
 * 具备智能差额处理与药片守恒：
 * - 首次预扣全额扣减；
 * - 重复运行时若时段剂量未变，跳过重复扣减；
 * - 若同日修改剂量调大，自动补扣差额并记录库存流水；
 * - 若同日修改剂量调小，不自动加回库存（保留已扣基线防改回原剂量时重复扣减），并给出放回药瓶提示。
 */
export async function recordPreDeduction(
  med: Medication,
  entries: readonly PreDeductionEntry[],
  localDate: LocalDate,
): Promise<PreDeductionResult> {
  const skippedResult = (
    current: Medication,
    skippedOccurrences = entries.length,
    lowStockMessage?: string,
    adviceMessage?: string,
    skipReasons?: string[],
  ): PreDeductionResult => ({
    med: current,
    deducted: 0,
    deductedOccurrences: 0,
    skippedOccurrences,
    remaining: current.inventory?.remaining ?? 0,
    skipped: true,
    lowStock: lowStockMessage ? true : isLowStock(current),
    lowStockMessage,
    adviceMessage,
    ...(skipReasons && skipReasons.length > 0 ? { skipReasons } : {}),
  });
  if (!med.inventory) {
    return skippedResult(med, entries.length, undefined, undefined, entries.length > 0 ? [`${med.name} 尚未设置库存，未自动扣减`] : undefined);
  }
  if (entries.length === 0) return skippedResult(med);

  const d = await db();
  const tx = d.transaction(['meds', 'logs', 'inventoryLogs'], 'readwrite');
  const medStore = tx.objectStore('meds');
  const logStore = tx.objectStore('logs');
  const inventoryLogStore = tx.objectStore('inventoryLogs');
  const fresh = await medStore.get(med.id);
  if (!fresh) {
    tx.abort();
    void tx.done.catch(() => undefined);
    throw new MedicationIntakeError('medication-not-found', '找不到对应药品');
  }
  const latest = normalizeMedication(fresh);
  if (!latest.inventory) {
    tx.abort();
    void tx.done.catch(() => undefined);
    return skippedResult(latest, entries.length, undefined, undefined, [`${latest.name} 尚未设置库存，未自动扣减`]);
  }

  // 按日期分组（兼容单日调用与多日一周分药调用）
  const entriesByDate = new Map<LocalDate, PreDeductionEntry[]>();
  for (const entry of entries) {
    const entryDate = entry.localDate ?? localDate;
    const bucket = entriesByDate.get(entryDate);
    if (bucket) bucket.push(entry);
    else entriesByDate.set(entryDate, [entry]);
  }
  const sortedDates = [...entriesByDate.keys()].sort();

  const inventoryUnit = latest.inventory.unit?.trim();
  let baselineUnit = inventoryUnit || '';

  interface PendingDifferential {
    entry: PreDeductionEntry;
    entryDate: LocalDate;
    delta: number;
  }
  interface DateWorkingState {
    date: LocalDate;
    existing: MedicationPreDeductionEntry | undefined;
    updatedDoses: Record<string, number>;
    committedOccurrenceIds: Set<string>;
    addedDose: number;
  }

  const dateStates = new Map<LocalDate, DateWorkingState>();
  const pending: PendingDifferential[] = [];
  const skipReasons = new Set<string>();
  let hasReducedDose = false;
  let anySupplement = false;

  for (const date of sortedDates) {
    const existing = getPreDeductionForDate(latest, date);
    // 兼容旧版只有整日时间戳的数据；仅影响升级当天。
    if (
      !existing
      && !latest.preDeduction
      && !latest.preDeductionsByDate
      && latest.lastPreDeductedAt
      && toLocalDate(new Date(latest.lastPreDeductedAt)) === date
    ) {
      continue;
    }
    if (existing && existing.occurrenceIds.length > 0) anySupplement = true;

    const previousDoses: Record<string, number> = { ...(existing?.dosesByOccurrenceId ?? {}) };
    if (existing?.occurrenceIds && Object.keys(previousDoses).length === 0 && existing.occurrenceIds.length > 0) {
      const avg = roundStock(existing.totalDose / existing.occurrenceIds.length);
      for (const id of existing.occurrenceIds) {
        previousDoses[id] = avg;
      }
    }

    const work: DateWorkingState = {
      date,
      existing,
      updatedDoses: { ...previousDoses },
      committedOccurrenceIds: new Set(existing?.occurrenceIds ?? []),
      addedDose: 0,
    };
    dateStates.set(date, work);

    const seenIds = new Set<string>();
    for (const entry of entriesByDate.get(date) ?? []) {
      const unit = entry.unit.trim();
      if (!entry.occurrenceId || seenIds.has(entry.occurrenceId)) continue;
      seenIds.add(entry.occurrenceId);
      if (!Number.isFinite(entry.quantity) || entry.quantity <= 0 || !unit) {
        skipReasons.add(`${latest.name} 每次用量未明确，未自动扣减`);
        continue;
      }
      if (!baselineUnit) baselineUnit = unit;
      if (!areDoseUnitsCompatible(baselineUnit, unit)) {
        skipReasons.add(`${latest.name} 用量单位「${unit}」与库存单位「${baselineUnit}」不一致，未自动扣减`);
        continue;
      }

      // 若该时段当天已通过「确认服药」扣过库存，分药时不再重复扣减，且不写入 preDeduction。
      const existingIntake = await logStore.get(entry.occurrenceId);
      if (
        existingIntake?.status === 'taken'
        && !existingIntake.preDeducted
        && Number.isFinite(existingIntake.inventoryDelta)
        && (existingIntake.inventoryDelta ?? 0) > 0
      ) {
        continue;
      }

      const prevDose = previousDoses[entry.occurrenceId] ?? 0;
      const currentDose = entry.quantity;
      const diff = roundStock(currentDose - prevDose);

      if (diff > 0) {
        pending.push({ entry, entryDate: date, delta: diff });
        work.updatedDoses[entry.occurrenceId] = currentDose;
        work.committedOccurrenceIds.add(entry.occurrenceId);
        work.addedDose = roundStock(work.addedDose + diff);
      } else if (diff < 0) {
        hasReducedDose = true;
        // 守恒保护：账面未自动加回库存时，已预扣基线保持较高值，防止之后改回原剂量触发二次重复扣减。
        work.updatedDoses[entry.occurrenceId] = prevDose;
        work.committedOccurrenceIds.add(entry.occurrenceId);
      } else if (prevDose > 0) {
        work.updatedDoses[entry.occurrenceId] = prevDose;
        work.committedOccurrenceIds.add(entry.occurrenceId);
      }
    }
  }

  const adviceMessage = hasReducedDose
    ? `${latest.name} 剂量调小，建议从药盒取出放回药瓶，保持物理药盒与账面一致`
    : undefined;
  const skipReasonList = [...skipReasons];

  if (pending.length === 0) {
    await tx.done;
    return skippedResult(latest, entries.length, undefined, adviceMessage, skipReasonList);
  }

  const totalDose = roundStock(pending.reduce((sum, item) => sum + item.delta, 0));
  const skippedOccurrences = entries.length - pending.length;
  const firstPending = pending[0];
  if (!firstPending) return skippedResult(latest, entries.length, undefined, adviceMessage, skipReasonList);
  const doseUnit = baselineUnit || firstPending.entry.unit.trim();

  if (latest.inventory.remaining < totalDose) {
    tx.abort();
    void tx.done.catch(() => undefined);
    return skippedResult(
      latest,
      entries.length,
      `${latest.name} 库存不足（本次需${anySupplement ? '补扣' : ''} ${totalDose}${doseUnit}，剩余 ${latest.inventory.remaining}${doseUnit}），未执行预扣`,
      adviceMessage,
      skipReasonList,
    );
  }

  const now = Date.now();
  const previousRemaining = latest.inventory.remaining;
  latest.inventory.remaining = roundStock(latest.inventory.remaining - totalDose);
  if (!latest.inventory.unit) latest.inventory.unit = doseUnit;
  latest.inventory.updatedAt = now;

  const updatedEntries: MedicationPreDeductionEntry[] = [];
  for (const work of dateStates.values()) {
    if (work.committedOccurrenceIds.size === 0) continue;
    const totalForDate = Object.keys(work.updatedDoses).length > 0
      ? roundStock(Object.values(work.updatedDoses).reduce((sum, v) => sum + v, 0))
      : roundStock((work.existing?.totalDose ?? 0) + work.addedDose);
    updatedEntries.push({
      localDate: work.date,
      occurrenceIds: [...work.committedOccurrenceIds],
      totalDose: totalForDate,
      doseUnit,
      dosesByOccurrenceId: work.updatedDoses,
      updatedAt: now,
    });
  }
  upsertPreDeductionEntries(latest, updatedEntries, sortedDates[0] ?? localDate);
  latest.lastPreDeductedAt = now;
  latest.updatedAt = now;
  await medStore.put(latest);

  const dateLabel = sortedDates.length > 1
    ? `${sortedDates[0]} ~ ${sortedDates[sortedDates.length - 1]}`
    : (sortedDates[0] ?? localDate);
  const medLogs = await inventoryLogStore.index('byMed').getAll(latest.id);
  await inventoryLogStore.put({
    id: uid(),
    medId: latest.id,
    medName: latest.name,
    action: 'deduct',
    previousRemaining,
    newRemaining: latest.inventory.remaining,
    delta: roundStock(-totalDose),
    unit: doseUnit,
    source: 'wizard',
    sourceNote: anySupplement
      ? `分药向导补扣差额 ${dateLabel}（${pending.length} 个时段）`
      : `分药向导预扣 ${dateLabel}（${pending.length} 个时段）`,
    timestamp: nextInventoryOperationTimestamp(medLogs),
    // 已取出的药仍在药盒格中，不能通过库存历史撤回后再由打卡恢复。
    canUndo: false,
    occurrenceIds: pending.map((item) => item.entry.occurrenceId),
  });
  await tx.done;
  notifyDataChanged('inventory');
  notifyDataChanged('meds');

  // 展示层早就按「还够吃几天」判断需不需要补货；提醒必须用同一把尺子，
  // 否则 20 片只够 2 天的药在库存页是红的，却永远不提醒。
  const rules = await listRulesByMed(latest.id);
  const daysLeft = estimateDaysLeft(latest, rules);
  const countLow = isLowStock(latest);
  const lowStock = countLow || latest.inventory.remaining <= 0 || (daysLeft != null && daysLeft <= 7);
  const lowStockMessage = !lowStock
    ? undefined
    : latest.inventory.remaining <= 0
      ? `${latest.name} 已无库存`
      : !countLow && daysLeft != null
        ? `${latest.name} 约剩 ${daysLeft} 天用量`
        : `${latest.name} 仅剩 ${latest.inventory.remaining}${doseUnit}`;
  return {
    med: latest,
    deducted: totalDose,
    deductedOccurrences: pending.length,
    skippedOccurrences,
    remaining: latest.inventory.remaining,
    skipped: false,
    lowStock,
    lowStockMessage,
    adviceMessage,
    ...(skipReasonList.length > 0 ? { skipReasons: skipReasonList } : {}),
  };
}
