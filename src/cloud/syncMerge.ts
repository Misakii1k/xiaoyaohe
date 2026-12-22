import type {
  AssistantChatRecord,
  IntakeLog,
  InventoryOperationLog,
  MedIdentity,
  Medication,
  MedicationInventory,
  MedicationPreDeductionEntry,
  MedicationScheduleRevision,
  ReminderPeriodSetting,
  ReminderRule,
} from '../db/schema';
import type { LlmProvider, LlmProviderSet } from '../ai/llmConfig';
import type { ThemePreference } from '../ui/theme';
import { canonicalLanJson } from '../sync/lan/entities';
import { areDoseUnitsCompatible, roundStock } from '../features/inventory';

export interface MedicineBundle {
  meds: Medication[];
  rules: ReminderRule[];
  logs: IntakeLog[];
  inventoryLogs: InventoryOperationLog[];
  scheduleRevisions: MedicationScheduleRevision[];
}

/** 保留类型导出以兼容历史引用；智能合并路径已自动收敛，不再抛出阻塞式手动冲突。 */
export class SyncConflict extends Error {}

export function equal(a: unknown, b: unknown): boolean {
  return canonicalLanJson(a) === canonicalLanJson(b);
}

/**
 * 确定性取新比较器（满足交换律与幂等律）：
 * 优先按最新更新时间胜出；若时间戳完全相同，则按规范化 JSON 字典序确定性决胜，
 * 确保任意两台设备按任意顺序合并都能收敛到字节级一致的结果。
 */
export function pickNewer<T>(left: T, right: T, leftTime = 0, rightTime = 0): T {
  if (equal(left, right)) return left;
  if (leftTime !== rightTime) return leftTime > rightTime ? left : right;
  return canonicalLanJson(left) >= canonicalLanJson(right) ? left : right;
}

/**
 * 智能三路选择：
 * - 单端改动直接保留改动方；
 * - 双端同时改动（或无基准）按最新更新时间自动选择，零手动确认。
 */
export function choose<T>(base: T, local: T, remote: T, localTime = 0, remoteTime = 0): T {
  if (equal(local, remote) || equal(remote, base)) return local;
  if (equal(local, base)) return remote;
  return pickNewer(local, remote, localTime, remoteTime);
}

function mergeStringSet(base: readonly string[] | undefined, local: readonly string[], remote: readonly string[]): string[] {
  if (equal(local, remote)) return [...local];
  if (base !== undefined) {
    if (equal(remote, base)) return [...local];
    if (equal(local, base)) return [...remote];
  }
  return [...new Set([...local, ...remote])].sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));
}

function mergeIdentity(
  base: MedIdentity | undefined,
  local: MedIdentity,
  remote: MedIdentity,
): MedIdentity {
  if (equal(local, remote)) return local;
  if (base) {
    if (equal(remote, base)) return local;
    if (equal(local, base)) return remote;
  }
  return {
    gtins: mergeStringSet(base?.gtins, local.gtins ?? [], remote.gtins ?? []),
    rawCodes: mergeStringSet(base?.rawCodes, local.rawCodes ?? [], remote.rawCodes ?? []),
    ocrNames: mergeStringSet(base?.ocrNames, local.ocrNames ?? [], remote.ocrNames ?? []),
    photoHashes: mergeStringSet(base?.photoHashes, local.photoHashes ?? [], remote.photoHashes ?? []),
  };
}

function mergePlainObject<T extends object>(
  base: T | undefined,
  local: T,
  remote: T,
  localTime: number,
  remoteTime: number,
  excludeKeys: ReadonlySet<string> = new Set(),
): T {
  const keys = new Set([
    ...(base ? Object.keys(base) : []),
    ...Object.keys(local),
    ...Object.keys(remote),
  ]);
  const out: Record<string, unknown> = {};
  const bRec = base as Record<string, unknown> | undefined;
  const lRec = local as Record<string, unknown>;
  const rRec = remote as Record<string, unknown>;
  for (const key of keys) {
    if (excludeKeys.has(key)) continue;
    const lv = lRec[key];
    const rv = rRec[key];
    if (equal(lv, rv)) {
      if (lv !== undefined) out[key] = lv;
      continue;
    }
    let chosen: unknown;
    if (bRec) {
      const bv = bRec[key];
      if (equal(rv, bv)) chosen = lv;
      else if (equal(lv, bv)) chosen = rv;
      else chosen = pickNewer(lv, rv, localTime, remoteTime);
    } else if (lv === undefined) {
      // 无共同基准时，一端缺失可选字段而另一端已填，保留非空值避免丢失补充信息
      chosen = rv;
    } else if (rv === undefined) {
      chosen = lv;
    } else {
      chosen = pickNewer(lv, rv, localTime, remoteTime);
    }
    if (chosen !== undefined) out[key] = chosen;
  }
  return out as T;
}

function mergeRows<T extends { id: string }>(
  base: T[],
  local: T[],
  remote: T[],
  resolve: (before: T | undefined, left: T | undefined, right: T | undefined) => T | undefined,
): T[] {
  const index = (rows: T[]) => new Map(rows.map(row => [row.id, row]));
  const before = index(base);
  const here = index(local);
  const there = index(remote);
  const result: T[] = [];
  for (const id of new Set([...here.keys(), ...there.keys()])) {
    const row = resolve(before.get(id), here.get(id), there.get(id));
    if (row) result.push(row);
  }
  return result.sort((a, b) => (a.id < b.id ? -1 : a.id > b.id ? 1 : 0));
}

function intakeTime(log: IntakeLog | undefined): number {
  if (!log) return 0;
  return Math.max(log.updatedAt ?? 0, log.ackAt ?? 0);
}

const STATUS_RANK: Record<IntakeLog['status'], number> = {
  taken: 2,
  skipped: 1,
  pending: 0,
};

function mergePreDeduction(
  base: MedicationPreDeductionEntry | undefined,
  local: MedicationPreDeductionEntry | undefined,
  remote: MedicationPreDeductionEntry | undefined,
): MedicationPreDeductionEntry | undefined {
  if (equal(local, remote)) return local;
  if (base) {
    if (equal(remote, base)) return local;
    if (equal(local, base)) return remote;
  }
  if (!local) return remote;
  if (!remote) return local;
  if (local.localDate === remote.localDate && areDoseUnitsCompatible(local.doseUnit, remote.doseUnit)) {
    const newer = pickNewer(local, remote, local.updatedAt, remote.updatedAt);
    const occurrenceIds = mergeStringSet(base?.occurrenceIds, local.occurrenceIds, remote.occurrenceIds);
    const doses: Record<string, number> = {
      ...(remote.dosesByOccurrenceId ?? {}),
      ...(local.dosesByOccurrenceId ?? {}),
    };
    if (remote.updatedAt > local.updatedAt && remote.dosesByOccurrenceId) {
      Object.assign(doses, remote.dosesByOccurrenceId);
    }
    for (const key of Object.keys(doses)) {
      const lv = local.dosesByOccurrenceId?.[key];
      const rv = remote.dosesByOccurrenceId?.[key];
      if (lv !== undefined && rv !== undefined) {
        doses[key] = Math.max(lv, rv);
      }
    }
    const totalDose = Object.keys(doses).length > 0
      ? roundStock(Object.values(doses).reduce((sum, v) => sum + v, 0))
      : Math.max(local.totalDose, remote.totalDose);
    return {
      ...newer,
      occurrenceIds,
      totalDose,
      updatedAt: Math.max(local.updatedAt, remote.updatedAt),
      ...(Object.keys(doses).length > 0 ? { dosesByOccurrenceId: doses } : {}),
    };
  }
  return pickNewer(local, remote, local.updatedAt, remote.updatedAt);
}

function collectPreDeductionMap(med: Medication | undefined): Record<string, MedicationPreDeductionEntry> {
  if (!med) return {};
  const map: Record<string, MedicationPreDeductionEntry> = {};
  if (med.preDeductionsByDate) {
    for (const [date, entry] of Object.entries(med.preDeductionsByDate)) {
      if (entry && entry.localDate) map[date] = entry;
    }
  }
  if (med.preDeduction?.localDate && !map[med.preDeduction.localDate]) {
    map[med.preDeduction.localDate] = med.preDeduction;
  }
  return map;
}

function mergePreDeductionsByDate(
  base: Medication | undefined,
  local: Medication,
  remote: Medication,
): {
  preDeduction: MedicationPreDeductionEntry | undefined;
  preDeductionsByDate: Record<string, MedicationPreDeductionEntry> | undefined;
} {
  const baseMap = collectPreDeductionMap(base);
  const localMap = collectPreDeductionMap(local);
  const remoteMap = collectPreDeductionMap(remote);
  const dates = [...new Set([...Object.keys(localMap), ...Object.keys(remoteMap)])].sort();
  if (dates.length === 0) {
    return { preDeduction: undefined, preDeductionsByDate: undefined };
  }
  const mergedMap: Record<string, MedicationPreDeductionEntry> = {};
  for (const date of dates) {
    const entry = mergePreDeduction(baseMap[date], localMap[date], remoteMap[date]);
    if (entry && entry.occurrenceIds.length > 0) {
      mergedMap[date] = entry;
    }
  }
  const mergedDates = Object.keys(mergedMap).sort();
  if (mergedDates.length === 0) {
    return { preDeduction: undefined, preDeductionsByDate: undefined };
  }
  // 保持单日 preDeduction 字段指向最近更新（同时间取最晚日期）的条目，向下兼容旧端。
  let latestEntry = mergedMap[mergedDates[mergedDates.length - 1]!]!;
  for (const date of mergedDates) {
    const candidate = mergedMap[date]!;
    if (
      candidate.updatedAt > latestEntry.updatedAt
      || (candidate.updatedAt === latestEntry.updatedAt && candidate.localDate > latestEntry.localDate)
    ) {
      latestEntry = candidate;
    }
  }
  const hasExplicitMap = Boolean(
    local.preDeductionsByDate
    || remote.preDeductionsByDate
    || base?.preDeductionsByDate
    || mergedDates.length > 1,
  );
  return {
    preDeduction: latestEntry,
    preDeductionsByDate: hasExplicitMap ? mergedMap : undefined,
  };
}

function inventoryCore(inv: MedicationInventory | undefined): Omit<MedicationInventory, 'lastReminderAt' | 'updatedAt'> | undefined {
  if (!inv) return undefined;
  const { lastReminderAt: _r, updatedAt: _u, ...rest } = inv;
  return rest;
}

function mergeInventoryMetadata(
  base: MedicationInventory | undefined,
  local: MedicationInventory,
  remote: MedicationInventory,
  localTime: number,
  remoteTime: number,
): Omit<MedicationInventory, 'remaining'> {
  const merged = mergePlainObject(
    base,
    local,
    remote,
    localTime,
    remoteTime,
    new Set(['remaining', 'lastReminderAt', 'updatedAt']),
  ) as Omit<MedicationInventory, 'remaining'>;
  const maxReminder = Math.max(local.lastReminderAt ?? 0, remote.lastReminderAt ?? 0);
  if (maxReminder > 0) merged.lastReminderAt = maxReminder;
  const maxUpdated = Math.max(local.updatedAt ?? 0, remote.updatedAt ?? 0);
  if (maxUpdated > 0) merged.updatedAt = maxUpdated;
  return merged;
}

function latestInventoryTime(
  med: Medication,
  ops: readonly InventoryOperationLog[],
  baseInventory?: MedicationInventory,
): number {
  let maxOp = 0;
  for (const op of ops) {
    if (op.medId === med.id && op.timestamp > maxOp) maxOp = op.timestamp;
  }
  const explicitInvTime = med.inventory?.updatedAt ?? 0;
  if (maxOp > 0 || explicitInvTime > 0) {
    return Math.max(maxOp, explicitInvTime);
  }
  // 兼容旧版数据（尚未记录 inventory.updatedAt 且无流水）：
  // 仅当库存核心字段相对基准确实发生变动或无基准时，才回退到 med.updatedAt，避免仅刷新 lastReminderAt 或资料编辑误盖库存。
  if (baseInventory && equal(inventoryCore(med.inventory), inventoryCore(baseInventory))) {
    return 0;
  }
  return med.updatedAt ?? 0;
}

function isCommutativeInventoryOp(op: InventoryOperationLog): boolean {
  return (
    op.action === 'add'
    || op.action === 'deduct'
    || op.action === 'batch_deduct'
    || op.action === 'undo'
  );
}

function mergeMedicine(
  base: Medication | undefined,
  local: Medication,
  remote: Medication,
  localOps: InventoryOperationLog[],
  remoteOps: InventoryOperationLog[],
  mergedOps: InventoryOperationLog[],
  localActivityTime: number,
  remoteActivityTime: number,
): Medication {
  const localTime = local.updatedAt ?? 0;
  const remoteTime = remote.updatedAt ?? 0;
  const medLocalOps = localOps.filter((op) => op.medId === local.id);
  const medRemoteOps = remoteOps.filter((op) => op.medId === local.id);
  const medMergedOps = mergedOps.filter((op) => op.medId === local.id);
  const hasBothSideOps = Boolean(base?.inventory && local.inventory && remote.inventory && medLocalOps.length && medRemoteOps.length);

  // 删除 vs 编辑/打卡：必须先于单条 med 相等短路判断，以便识别同组新增打卡（log.updatedAt）晚于软删除
  if (Boolean(local.deleted) !== Boolean(remote.deleted)) {
    const localEffective = local.deleted ? localTime : Math.max(localTime, localActivityTime);
    const remoteEffective = remote.deleted ? remoteTime : Math.max(remoteTime, remoteActivityTime);
    const winner = pickNewer(local, remote, localEffective, remoteEffective);
    if (winner.deleted) {
      return { ...winner, updatedAt: Math.max(localTime, remoteTime) };
    }
  } else if (!hasBothSideOps) {
    if (equal(local, remote)) return local;
    if (base) {
      if (equal(remote, base)) return local;
      if (equal(local, base)) return remote;
    }
  }

  const excluded = new Set(['inventory', 'updatedAt', 'identity', 'preDeduction', 'preDeductionsByDate', 'deleted']);
  const fields = mergePlainObject(base, local, remote, localTime, remoteTime, excluded);
  const identity = mergeIdentity(base?.identity, local.identity, remote.identity);
  const { preDeduction, preDeductionsByDate } = mergePreDeductionsByDate(base, local, remote);

  // 合并库存：优先采用可交换加减流水重放（涵盖补货、服药扣减、分药预扣 wizard、批量扣减与撤回），
  // 并隔离 lastReminderAt 与非库存资料更新，杜绝旧设备反杀覆盖新库存。
  const before = base?.inventory;
  const left = local.inventory;
  const right = remote.inventory;
  const beforeCore = inventoryCore(before);
  const leftCore = inventoryCore(left);
  const rightCore = inventoryCore(right);
  let inventory: Medication['inventory'];

  const leftInvTime = latestInventoryTime(local, medLocalOps, before);
  const rightInvTime = latestInventoryTime(remote, medRemoteOps, before);

  if (before && left && right && medLocalOps.length && medRemoteOps.length) {
    const valid = (ops: InventoryOperationLog[], stock: MedicationInventory) =>
      ops.every(op => areDoseUnitsCompatible(op.unit, before.unit) && isCommutativeInventoryOp(op))
      && Math.abs(ops.reduce((n, op) => n + op.delta, before.remaining) - stock.remaining) < 1e-7;
    if (
      valid(medLocalOps, left)
      && valid(medRemoteOps, right)
      && areDoseUnitsCompatible(left.unit, before.unit)
      && areDoseUnitsCompatible(right.unit, before.unit)
    ) {
      let remaining = before.remaining;
      for (const op of medMergedOps.sort((a, b) => a.timestamp - b.timestamp || a.id.localeCompare(b.id))) {
        op.previousRemaining = remaining;
        remaining = Math.max(0, roundStock(remaining + op.delta));
        op.newRemaining = remaining;
      }
      const meta = mergeInventoryMetadata(before, left, right, leftInvTime, rightInvTime);
      const maxInvUpdated = Math.max(meta.updatedAt ?? 0, leftInvTime, rightInvTime);
      inventory = {
        ...meta,
        remaining,
        ...(maxInvUpdated > 0 ? { updatedAt: maxInvUpdated } : {}),
      };
    } else {
      const winner = pickNewer(left, right, leftInvTime, rightInvTime);
      if (areDoseUnitsCompatible(left.unit, right.unit)) {
        const meta = mergeInventoryMetadata(before, left, right, leftInvTime, rightInvTime);
        inventory = { ...meta, remaining: winner.remaining };
      } else {
        const maxReminder = Math.max(left.lastReminderAt ?? 0, right.lastReminderAt ?? 0);
        inventory = maxReminder > 0 ? { ...winner, lastReminderAt: maxReminder } : winner;
      }
    }
  } else if (equal(leftCore, rightCore)) {
    if (left && right) {
      inventory = { ...mergeInventoryMetadata(before, left, right, leftInvTime, rightInvTime), remaining: left.remaining };
    } else {
      inventory = left;
    }
  } else if (base && equal(rightCore, beforeCore)) {
    if (left && right) {
      const maxReminder = Math.max(left.lastReminderAt ?? 0, right.lastReminderAt ?? 0);
      inventory = maxReminder > 0 ? { ...left, lastReminderAt: maxReminder } : left;
    } else {
      inventory = left;
    }
  } else if (base && equal(leftCore, beforeCore)) {
    if (left && right) {
      const maxReminder = Math.max(left.lastReminderAt ?? 0, right.lastReminderAt ?? 0);
      inventory = maxReminder > 0 ? { ...right, lastReminderAt: maxReminder } : right;
    } else {
      inventory = right;
    }
  } else if (left && right) {
    const winner = pickNewer(left, right, leftInvTime, rightInvTime);
    if (areDoseUnitsCompatible(left.unit, right.unit)) {
      const meta = mergeInventoryMetadata(before, left, right, leftInvTime, rightInvTime);
      inventory = { ...meta, remaining: winner.remaining };
    } else {
      const maxReminder = Math.max(left.lastReminderAt ?? 0, right.lastReminderAt ?? 0);
      inventory = maxReminder > 0 ? { ...winner, lastReminderAt: maxReminder } : winner;
    }
  } else {
    inventory = pickNewer(left, right, leftInvTime, rightInvTime);
  }

  const deleted = local.deleted && remote.deleted ? true : undefined;
  return {
    ...fields,
    identity,
    ...(inventory !== undefined ? { inventory } : {}),
    ...(preDeduction !== undefined ? { preDeduction } : {}),
    ...(preDeductionsByDate !== undefined ? { preDeductionsByDate } : {}),
    ...(deleted ? { deleted: true } : {}),
    updatedAt: Math.max(localTime, remoteTime),
  };
}

export function bundleUpdatedAt(value: MedicineBundle | undefined): number {
  if (!value) return 0;
  let max = 0;
  for (const med of value.meds) if (med.updatedAt > max) max = med.updatedAt;
  for (const rule of value.rules) if (rule.updatedAt > max) max = rule.updatedAt;
  for (const log of value.logs) {
    const t = intakeTime(log);
    if (t > max) max = t;
  }
  for (const op of value.inventoryLogs) if (op.timestamp > max) max = op.timestamp;
  for (const rev of value.scheduleRevisions) if (rev.createdAt > max) max = rev.createdAt;
  return max;
}

export function mergeBundle(
  base: MedicineBundle | undefined,
  local: MedicineBundle,
  remote: MedicineBundle,
): MedicineBundle {
  if (equal(local, remote)) return local;
  if (base) {
    if (equal(remote, base)) return local;
    if (equal(local, base)) return remote;
  }

  const duplicateIds = new Set<string>();
  const logs = mergeRows(base?.logs ?? [], local.logs, remote.logs, (before, left, right) => {
    if (equal(left, right)) return left;
    if (before) {
      if (equal(right, before)) return left;
      if (equal(left, before)) return right;
    }
    if (!left) return right;
    if (!right) return left;
    if (
      !before
      && left.status === right.status
      && left.medId === right.medId
      && left.dueAt === right.dueAt
      && left.slot === right.slot
      && !!left.preDeducted === !!right.preDeducted
      && left.inventoryDelta === right.inventoryDelta
    ) {
      // 同一次服药在双端重复打卡：确定性选出唯一一条并去重重复库存流水（保持交换律）
      const leftOpId = left.inventoryOperationLogId ?? '';
      const rightOpId = right.inventoryOperationLogId ?? '';
      const keepLeft = leftOpId === rightOpId
        ? pickNewer(left, right, intakeTime(left), intakeTime(right)) === left
        : leftOpId < rightOpId;
      const winner = keepLeft ? left : right;
      const loser = keepLeft ? right : left;
      if (loser.inventoryOperationLogId && loser.inventoryOperationLogId !== winner.inventoryOperationLogId) {
        duplicateIds.add(loser.inventoryOperationLogId);
      }
      return winner;
    }
    const lt = intakeTime(left);
    const rt = intakeTime(right);
    if (lt !== rt) return lt > rt ? left : right;
    if (STATUS_RANK[left.status] !== STATUS_RANK[right.status]) {
      return STATUS_RANK[left.status] > STATUS_RANK[right.status] ? left : right;
    }
    return pickNewer(left, right, lt, rt);
  });

  const oldOps = new Set(base?.inventoryLogs.map(op => op.id));
  const fresh = (op: InventoryOperationLog) => !oldOps.has(op.id);
  const localOps = local.inventoryLogs.filter(fresh);
  const remoteOps = remote.inventoryLogs.filter(fresh);

  // 去重双端离线重复执行同一批服药时段的分药/批量预扣流水（保持交换律）
  const preDeductKey = (op: InventoryOperationLog): string | undefined => {
    if ((op.source !== 'wizard' && op.source !== 'batch') || !op.occurrenceIds?.length) return undefined;
    return `${op.medId}\0${op.source}\0${roundStock(op.delta)}\0${[...op.occurrenceIds].sort().join(',')}`;
  };
  const localPreKeys = new Map<string, InventoryOperationLog>();
  for (const op of localOps) {
    const key = preDeductKey(op);
    if (key) localPreKeys.set(key, op);
  }
  for (const rOp of remoteOps) {
    const key = preDeductKey(rOp);
    if (!key) continue;
    const lOp = localPreKeys.get(key);
    if (lOp && lOp.id !== rOp.id && areDoseUnitsCompatible(lOp.unit, rOp.unit)) {
      const loser = lOp.id < rOp.id ? rOp : lOp;
      duplicateIds.add(loser.id);
    }
  }

  const inventoryLogs = mergeRows(
    base?.inventoryLogs ?? [],
    local.inventoryLogs,
    remote.inventoryLogs,
    (before, left, right) => {
      if (equal(left, right)) return left;
      if (before) {
        if (equal(right, before)) return left;
        if (equal(left, before)) return right;
      }
      if (!left) return right;
      if (!right) return left;
      // 重试丢包应答时可能已包含重算后的余额
      if (
        !before
        && base?.meds[0]?.inventory
        && local.meds[0]?.inventory
        && remote.meds[0]?.inventory
        && equal({ ...left, previousRemaining: right.previousRemaining, newRemaining: right.newRemaining }, right)
      ) {
        return pickNewer(left, right, left.timestamp, right.timestamp);
      }
      return pickNewer(left, right, left.timestamp, right.timestamp);
    },
  )
    .filter(op => !duplicateIds.has(op.id))
    .map(op => (fresh(op) ? { ...op } : op));

  const localActivity = bundleUpdatedAt(local);
  const remoteActivity = bundleUpdatedAt(remote);
  const meds = mergeRows(base?.meds ?? [], local.meds, remote.meds, (before, left, right) => {
    if (left && right) {
      return mergeMedicine(
        before,
        left,
        right,
        localOps,
        remoteOps,
        inventoryLogs.filter(fresh),
        localActivity,
        remoteActivity,
      );
    }
    return choose(before, left, right, left?.updatedAt ?? 0, right?.updatedAt ?? 0);
  });

  const rules = mergeRows(base?.rules ?? [], local.rules, remote.rules, (before, left, right) => {
    if (equal(left, right)) return left;
    if (before) {
      if (equal(right, before)) return left;
      if (equal(left, before)) return right;
    }
    if (left && right) {
      const merged = mergePlainObject(before, left, right, left.updatedAt, right.updatedAt, new Set(['updatedAt']));
      return { ...merged, updatedAt: Math.max(left.updatedAt, right.updatedAt) };
    }
    return choose(before, left, right, left?.updatedAt ?? 0, right?.updatedAt ?? 0);
  });

  const scheduleRevisions = mergeRows(
    base?.scheduleRevisions ?? [],
    local.scheduleRevisions,
    remote.scheduleRevisions,
    (before, left, right) => choose(before, left, right, left?.createdAt ?? 0, right?.createdAt ?? 0),
  );

  return {
    meds,
    logs,
    rules,
    scheduleRevisions,
    inventoryLogs,
  };
}

export function mergePeriod(
  base: ReminderPeriodSetting | undefined,
  local: ReminderPeriodSetting,
  remote: ReminderPeriodSetting,
): ReminderPeriodSetting {
  if (equal(local, remote)) return local;
  if (base) {
    if (equal(remote, base)) return local;
    if (equal(local, base)) return remote;
  }
  const merged = mergePlainObject(base, local, remote, local.updatedAt, remote.updatedAt, new Set(['updatedAt']));
  return { ...merged, updatedAt: Math.max(local.updatedAt, remote.updatedAt) };
}

export function mergeChat(
  base: AssistantChatRecord | undefined,
  local: AssistantChatRecord,
  remote: AssistantChatRecord,
): AssistantChatRecord {
  if (equal(local, remote)) return local;
  if (base) {
    if (equal(remote, base)) return local;
    if (equal(local, base)) return remote;
  }
  return pickNewer(local, remote, local.createdAt, remote.createdAt);
}

export function mergeProfile(
  base: { name: string | null; avatar: string | null } | undefined,
  local: { name: string | null; avatar: string | null },
  remote: { name: string | null; avatar: string | null },
  localTime = 0,
  remoteTime = 0,
): { name: string | null; avatar: string | null } {
  return mergePlainObject(base, local, remote, localTime, remoteTime);
}

export function mergeAppearance(
  base: { theme: ThemePreference; care: boolean } | undefined,
  local: { theme: ThemePreference; care: boolean },
  remote: { theme: ThemePreference; care: boolean },
  localTime = 0,
  remoteTime = 0,
): { theme: ThemePreference; care: boolean } {
  return mergePlainObject(base, local, remote, localTime, remoteTime);
}

export function mergeProviders(
  base: LlmProviderSet | undefined,
  local: LlmProviderSet,
  remote: LlmProviderSet,
  localTime = 0,
  remoteTime = 0,
): LlmProviderSet {
  if (equal(local, remote)) return local;
  if (base) {
    if (equal(remote, base)) return local;
    if (equal(local, base)) return remote;
  }
  const baseById = new Map((base?.providers ?? []).map(p => [p.id, p]));
  const localById = new Map(local.providers.map(p => [p.id, p]));
  const remoteById = new Map(remote.providers.map(p => [p.id, p]));
  const preferLocalOrder = localTime !== remoteTime
    ? localTime > remoteTime
    : canonicalLanJson(local) >= canonicalLanJson(remote);
  const primaryOrder = preferLocalOrder ? local.providers : remote.providers;
  const secondaryOrder = preferLocalOrder ? remote.providers : local.providers;
  const orderedIds = [...new Set([...primaryOrder.map(p => p.id), ...secondaryOrder.map(p => p.id)])];
  const providers: LlmProvider[] = [];
  for (const id of orderedIds) {
    const b = baseById.get(id);
    const l = localById.get(id);
    const r = remoteById.get(id);
    if (l && r) {
      providers.push(mergePlainObject(b, l, r, localTime, remoteTime));
    } else {
      const picked = choose(b, l, r, localTime, remoteTime);
      if (picked) providers.push(picked);
    }
  }
  const activeCandidate = choose(base?.activeId, local.activeId, remote.activeId, localTime, remoteTime) ?? local.activeId;
  const activeId = providers.some(p => p.id === activeCandidate)
    ? activeCandidate
    : (providers[0]?.id ?? activeCandidate);
  const failover = choose(base?.failover, local.failover, remote.failover, localTime, remoteTime) ?? local.failover;
  return { providers, activeId, failover };
}

export interface SecretEntry {
  id: string;
  baseUrl: string;
  apiKey: string;
}

export function mergeSecrets(
  base: SecretEntry[] | undefined,
  local: SecretEntry[],
  remote: SecretEntry[],
  localTime = 0,
  remoteTime = 0,
): SecretEntry[] {
  if (equal(local, remote)) return local;
  if (base) {
    if (equal(remote, base)) return local;
    if (equal(local, base)) return remote;
  }
  const keyOf = (entry: SecretEntry) => `${entry.id}\0${entry.baseUrl}`;
  const bMap = new Map((base ?? []).map(e => [keyOf(e), e]));
  const lMap = new Map(local.map(e => [keyOf(e), e]));
  const rMap = new Map(remote.map(e => [keyOf(e), e]));
  const out: SecretEntry[] = [];
  for (const key of new Set([...lMap.keys(), ...rMap.keys()])) {
    const picked = choose(bMap.get(key), lMap.get(key), rMap.get(key), localTime, remoteTime);
    if (picked) out.push(picked);
  }
  return out.sort((a, b) => keyOf(a).localeCompare(keyOf(b)));
}
