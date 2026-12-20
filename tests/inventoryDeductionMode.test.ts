// @vitest-environment happy-dom
import 'fake-indexeddb/auto';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  getMed,
  openMedboxDatabase,
  putMed,
  recordPreDeduction,
  setOccurrenceAction,
} from '../src/db/local';
import type { Medication, MedicationOccurrence } from '../src/db/schema';
import {
  getInventoryDeductionMode,
  getInventoryDeductionModeDescription,
  getInventoryDeductionModeLabel,
  getInventoryDeductionModeShortLabel,
  INVENTORY_DEDUCTION_MODE_CHANGE_EVENT,
  INVENTORY_DEDUCTION_MODE_STORAGE_KEY,
  setInventoryDeductionMode,
} from '../src/features/inventoryDeductionMode';
import { getSetting, setSetting } from '../src/features/appSettings';
import { toLocalDate } from '../src/domain/medicationSchedule';

function makeMed(id: string, remaining: number): Medication {
  return {
    id,
    name: '氨氯地平片',
    dosageText: '5mg',
    amountPerDose: '1片',
    doseQuantity: 1,
    doseUnit: '片',
    doseSourceText: '1片',
    doseReviewRequired: false,
    slots: ['morning', 'evening'],
    mealRels: [],
    mealRelsBySlot: {},
    daysOfWeek: [0, 1, 2, 3, 4, 5, 6],
    identity: { gtins: [], rawCodes: [], ocrNames: [], photoHashes: [] },
    inventory: {
      remaining,
      unit: '片',
      lowThreshold: 5,
    },
  };
}

describe('扣库存时机双模式（分药后扣库存 / 确认服药后扣库存）', () => {
  beforeEach(async () => {
    localStorage.clear();
    const d = await openMedboxDatabase();
    await d.clear('meds');
    await d.clear('rules');
    await d.clear('scheduleRevisions');
    await d.clear('logs');
    await d.clear('inventoryLogs');
  });

  afterEach(async () => {
    localStorage.clear();
    const d = await openMedboxDatabase();
    await d.clear('meds');
    await d.clear('rules');
    await d.clear('scheduleRevisions');
    await d.clear('logs');
    await d.clear('inventoryLogs');
  });

  it('默认值为分药后扣库存，支持切换、非法值归一与事件通知', () => {
    expect(getInventoryDeductionMode()).toBe('sort');
    expect(getInventoryDeductionModeLabel()).toBe('分药后扣库存');
    expect(getInventoryDeductionModeShortLabel()).toBe('分药后扣');

    const listener = vi.fn();
    window.addEventListener(INVENTORY_DEDUCTION_MODE_CHANGE_EVENT, listener);
    setInventoryDeductionMode('intake');
    window.removeEventListener(INVENTORY_DEDUCTION_MODE_CHANGE_EVENT, listener);

    expect(getInventoryDeductionMode()).toBe('intake');
    expect(getInventoryDeductionModeLabel()).toBe('确认服药后扣库存');
    expect(getInventoryDeductionModeShortLabel()).toBe('服药后扣');
    expect(getInventoryDeductionModeDescription()).toContain('确认服药');
    expect(listener).toHaveBeenCalledTimes(1);

    localStorage.setItem(INVENTORY_DEDUCTION_MODE_STORAGE_KEY, 'unknown');
    expect(getInventoryDeductionMode()).toBe('sort');
  });

  it('已接入 appSettings 白名单，支持读取与校验', async () => {
    expect(getSetting('inventoryDeductionMode')).toBe('sort');
    await setSetting('inventoryDeductionMode', 'intake');
    expect(getSetting('inventoryDeductionMode')).toBe('intake');
    expect(getInventoryDeductionMode()).toBe('intake');
    await expect(setSetting('inventoryDeductionMode', 'invalid')).rejects.toThrow();
  });

  it('先确认服药扣库存后，再运行分药预扣不会对该时段重复扣减', async () => {
    const today = toLocalDate(new Date());
    const med = makeMed('med-deduct-guard', 20);
    await putMed(med);

    const morningOcc: MedicationOccurrence = {
      id: `occ-${today}-morning`,
      legacyLogId: `legacy-${today}-morning`,
      scheduleRevisionId: 'rev-1',
      sourceRuleId: 'rule-1',
      medId: med.id,
      slot: 'morning',
      localDate: today,
      timeLocal: '08:00',
      dueAt: Date.now() - 3600_000,
      doseQuantity: 1,
      doseUnit: '片',
      mealRels: [],
    };
    const eveningOccId = `occ-${today}-evening`;

    // 1. 先确认服药扣减早间 1 片（20 -> 19）
    const takeResult = await setOccurrenceAction(morningOcc, 'taken');
    expect(takeResult.inventoryChanged).toBe(true);
    expect((await getMed(med.id))?.inventory?.remaining).toBe(19);

    // 2. 同日切回分药后扣库存并执行分药（包含早+晚两时段），早间已扣过应跳过，仅扣晚间 1 片（19 -> 18）
    const preResult = await recordPreDeduction(
      (await getMed(med.id))!,
      [
        { occurrenceId: morningOcc.id, quantity: 1, unit: '片' },
        { occurrenceId: eveningOccId, quantity: 1, unit: '片' },
      ],
      today,
    );
    expect(preResult.deducted).toBe(1);
    expect(preResult.deductedOccurrences).toBe(1);
    expect(preResult.skippedOccurrences).toBe(1);
    expect((await getMed(med.id))?.inventory?.remaining).toBe(18);
  });
});
