import type { IntakeLog, InventoryOperationLog, Medication, MedicationScheduleRevision, ReminderRule } from '../db/schema';
import { canonicalLanJson } from '../sync/lan/entities';
import { roundStock } from '../features/inventory';

export interface MedicineBundle {
  meds: Medication[];
  rules: ReminderRule[];
  logs: IntakeLog[];
  inventoryLogs: InventoryOperationLog[];
  scheduleRevisions: MedicationScheduleRevision[];
}

export class SyncConflict extends Error {}

export function equal(a: unknown, b: unknown): boolean {
  return canonicalLanJson(a) === canonicalLanJson(b);
}

// Three-way comparison also handles a missing item (a local or remote deletion).
export function choose<T>(base: T, local: T, remote: T): T {
  if (equal(local, remote) || equal(remote, base)) return local;
  if (equal(local, base)) return remote;
  throw new SyncConflict('两台设备都修改了同一条记录');
}

function mergeRows<T extends { id: string }>(
  base: T[], local: T[], remote: T[],
  resolve = choose<T | undefined>,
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
  return result.sort((a, b) => a.id < b.id ? -1 : a.id > b.id ? 1 : 0);
}

function clinicalFields({ inventory, updatedAt, ...rest }: Medication) {
  return rest;
}

function metadata(stock: Medication['inventory']) {
  if (!stock) return undefined;
  const { remaining, lastReminderAt, ...settings } = stock;
  return settings;
}

function mergeMedicine(base: Medication | undefined, local: Medication, remote: Medication,
  localOps: InventoryOperationLog[], remoteOps: InventoryOperationLog[], mergedOps: InventoryOperationLog[]): Medication {
  if (!base) return choose(undefined, local, remote)!;
  if (local.deleted !== remote.deleted && !equal(base, local) && !equal(base, remote)) {
    throw new SyncConflict('一端已删除，另一端仍在修改');
  }
  const fields = choose(clinicalFields(base), clinicalFields(local), clinicalFields(remote));
  const before = base.inventory;
  const left = local.inventory;
  const right = remote.inventory;
  let inventory: Medication['inventory'];
  if (before && left && right && localOps.length && remoteOps.length) {
    const valid = (ops: InventoryOperationLog[], stock: typeof before) =>
      ops.every(op => op.unit === before.unit && (op.action === 'add' || op.source === 'intake')) &&
      Math.abs(ops.reduce((n, op) => n + op.delta, before.remaining) - stock.remaining) < 1e-7;
    if (!valid(localOps, left) || !valid(remoteOps, right) ||
        left.unit !== before.unit || right.unit !== before.unit) {
      throw new SyncConflict('两台设备都调整了库存，请确认余量');
    }
    // Replay in the order used by effectiveInventoryLogs. Undo relies on the
    // latest operation's balances matching the merged medication balance.
    let remaining = before.remaining;
    for (const op of mergedOps.sort((a, b) => a.timestamp - b.timestamp || a.id.localeCompare(b.id))) {
      op.previousRemaining = remaining;
      remaining = roundStock(remaining + op.delta);
      if (remaining < 0) throw new SyncConflict('合并后库存不足');
      op.newRemaining = remaining;
    }
    inventory = { ...choose(metadata(before), metadata(left), metadata(right))!, remaining };
  } else {
    inventory = choose(before, left, right);
  }
  return { ...fields, inventory, updatedAt: Math.max(local.updatedAt, remote.updatedAt) };
}

export function mergeBundle(base: MedicineBundle | undefined, local: MedicineBundle, remote: MedicineBundle): MedicineBundle {
  if (base && Boolean(local.meds[0]?.deleted) !== Boolean(remote.meds[0]?.deleted)
      && !equal(base, local) && !equal(base, remote)) {
    throw new SyncConflict('一端已删除，另一端仍在修改');
  }
  const duplicateIds = new Set<string>();
  const logs = mergeRows(base?.logs ?? [], local.logs, remote.logs, (before, left, right) => {
    if (!before && left && right && left.status === right.status && left.medId === right.medId &&
        left.dueAt === right.dueAt && left.slot === right.slot && !!left.preDeducted === !!right.preDeducted &&
        left.inventoryDelta === right.inventoryDelta) {
      if (right.inventoryOperationLogId && right.inventoryOperationLogId !== left.inventoryOperationLogId) {
        duplicateIds.add(right.inventoryOperationLogId);
      }
      return left;
    }
    return choose(before, left, right);
  });
  const oldOps = new Set(base?.inventoryLogs.map(op => op.id));
  const fresh = (op: InventoryOperationLog) => !oldOps.has(op.id);
  const localOps = local.inventoryLogs.filter(fresh);
  const remoteOps = remote.inventoryLogs.filter(fresh);
  const inventoryLogs = mergeRows(base?.inventoryLogs ?? [], local.inventoryLogs, remote.inventoryLogs,
    (before, left, right) => {
      // A retry after a lost acknowledgement may already contain rebased balances.
      if (!before && left && right && base?.meds[0]?.inventory && local.meds[0]?.inventory && remote.meds[0]?.inventory
          && equal({ ...left, previousRemaining: right.previousRemaining, newRemaining: right.newRemaining }, right)) {
        return left;
      }
      return choose(before, left, right);
    }).filter(op => !duplicateIds.has(op.id)).map(op => fresh(op) ? { ...op } : op);
  const meds = mergeRows(base?.meds ?? [], local.meds, remote.meds, (before, left, right) =>
    left && right ? mergeMedicine(before, left, right, localOps, remoteOps, inventoryLogs.filter(fresh))
      : choose(before, left, right));
  return {
    meds, logs,
    rules: mergeRows(base?.rules ?? [], local.rules, remote.rules),
    scheduleRevisions: mergeRows(base?.scheduleRevisions ?? [], local.scheduleRevisions, remote.scheduleRevisions),
    inventoryLogs,
  };
}
