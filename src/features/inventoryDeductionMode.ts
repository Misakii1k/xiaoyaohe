// 库存扣减时机偏好：
// - sort（默认）：分药向导完成后立即扣减当日库存，确认服药时不重复扣；未走分药的时段在确认服药时兜底扣减。
// - intake：分药向导仅作核对引导不扣库存，在「今日」或提醒里确认服药后才扣减库存。

export type InventoryDeductionMode = 'sort' | 'intake';

export const INVENTORY_DEDUCTION_MODE_STORAGE_KEY = 'medbox:inventory-deduction-mode';
export const INVENTORY_DEDUCTION_MODE_CHANGE_EVENT = 'medbox:inventory-deduction-mode-change';

export function normalizeInventoryDeductionMode(value: unknown): InventoryDeductionMode {
  return value === 'intake' ? 'intake' : 'sort';
}

export function getInventoryDeductionMode(): InventoryDeductionMode {
  try {
    if (typeof localStorage === 'undefined') return 'sort';
    return normalizeInventoryDeductionMode(localStorage.getItem(INVENTORY_DEDUCTION_MODE_STORAGE_KEY));
  } catch {
    return 'sort';
  }
}

export function setInventoryDeductionMode(mode: InventoryDeductionMode): void {
  const normalized = normalizeInventoryDeductionMode(mode);
  try {
    if (typeof localStorage !== 'undefined') {
      localStorage.setItem(INVENTORY_DEDUCTION_MODE_STORAGE_KEY, normalized);
    }
  } catch {
    /* ignore storage quota or privacy mode errors */
  }
  if (typeof window !== 'undefined') {
    window.dispatchEvent(new CustomEvent(INVENTORY_DEDUCTION_MODE_CHANGE_EVENT, {
      detail: { mode: normalized },
    }));
  }
}

export function getInventoryDeductionModeLabel(mode = getInventoryDeductionMode()): string {
  return mode === 'intake' ? '确认服药后扣库存' : '分药后扣库存';
}

export function getInventoryDeductionModeShortLabel(mode = getInventoryDeductionMode()): string {
  return mode === 'intake' ? '服药后扣' : '分药后扣';
}

export function getInventoryDeductionModeDescription(mode = getInventoryDeductionMode()): string {
  return mode === 'intake'
    ? '分药时不扣库存，确认服药后再扣减对应剂量'
    : '分药完成即扣减当日库存，确认服药时不重复扣';
}
