// @vitest-environment happy-dom
import 'fake-indexeddb/auto';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  batchDeductInventory,
  getMed,
  listInventoryLogs,
  listRulesByMed,
  openMedboxDatabase,
  putMed,
  putRule,
  recordPreDeduction,
  saveMedicationProfile,
  setOccurrenceAction,
  undoInventoryOperation,
  updateMedicationInventory,
} from '../src/db/local';
import {
  defaultEscalate,
  emptyIdentity,
  type InventoryOperationLog,
  type LocalDate,
  type Medication,
  type MedicationOccurrence,
  type ReminderRule,
} from '../src/db/schema';
import { addLocalDays, createScheduleRevision, toLocalDate } from '../src/domain/medicationSchedule';
import { calculateBatchDeductionPreview } from '../src/features/inventory';
import { mergeBundle, type MedicineBundle } from '../src/cloud/syncMerge';
import { applySyncInventory, collectSyncInventory, snapshotLocalMedUpdatedAt } from '../src/sync/lan/extras';
import { openSortWizard, type SortWizardItem } from '../src/ui/SortWizard';
import { evaluateDoseComparison } from '../src/features/pillCounterFollowup';
import { mergeInventoryEntryItems } from '../src/ai/identify';
import { editInventory } from '../src/ai/tools/inventoryTools';
import { updateMedication } from '../src/ai/tools/medicationTools';
import { markMedication } from '../src/ai/tools/scheduleTools';
import { clearAssistantUndoHistory, executeAssistantUndo } from '../src/ai/assistantUndo';
import { normalizePillPoints } from '../src/features/pillEngine';
import { getPreDeductionForDate } from '../src/db/repositories/logsRepo';

vi.mock('../src/features/reminderScheduler', () => ({
  rescheduleMedicationReminders: vi.fn(async () => undefined),
}));

async function clearAllStores(): Promise<void> {
  const db = await openMedboxDatabase();
  await Promise.all([
    db.clear('meds'),
    db.clear('rules'),
    db.clear('logs'),
    db.clear('inventoryLogs'),
    db.clear('scheduleRevisions'),
  ]);
}

function makeMed(id: string, overrides: Partial<Medication> = {}): Medication {
  return {
    id,
    name: '测试降压片',
    dosageText: '5mg',
    amountPerDose: '1片',
    doseQuantity: 1,
    doseUnit: '片',
    doseSourceText: '1片',
    doseReviewRequired: false,
    slots: ['morning', 'evening'],
    mealRels: [],
    mealRelsBySlot: {},
    daysOfWeek: [],
    reminderMode: 'strong',
    inventory: { remaining: 30, unit: '片', lowThreshold: 5, updatedAt: 1000 },
    identity: emptyIdentity(),
    updatedAt: 1000,
    ...overrides,
  };
}

function makeOccurrence(medId: string, ruleId: string, date: LocalDate, slot: 'morning' | 'evening'): MedicationOccurrence {
  return {
    id: `occurrence:${ruleId}:${date}`,
    legacyLogId: `${ruleId}_${date.replaceAll('-', '')}`,
    scheduleRevisionId: `rev:${ruleId}`,
    sourceRuleId: ruleId,
    medId,
    slot,
    localDate: date,
    timeLocal: slot === 'morning' ? '08:00' : '20:00',
    dueAt: Date.now() - 60_000,
    doseQuantity: 1,
    doseUnit: '片',
    mealRels: [],
  };
}

function makeBundle(med: Medication, inventoryLogs: InventoryOperationLog[] = []): MedicineBundle {
  return {
    meds: [structuredClone(med)],
    rules: [],
    logs: [],
    inventoryLogs: structuredClone(inventoryLogs),
    scheduleRevisions: [],
  };
}

describe('P0/P1 库存账本、云端与局域网合并、一周分药与撤销全链路回归', () => {
  beforeEach(async () => {
    localStorage.clear();
    clearAssistantUndoHistory();
    document.body.innerHTML = '<div id="app"></div>';
    await clearAllStores();
  });

  afterEach(async () => {
    document.body.innerHTML = '';
    vi.restoreAllMocks();
    await clearAllStores();
  });

  it('云同步合并支持 wizard 分药预扣流水重放，且同日重复分药去重、跨日分药累加', () => {
    const baseMed = makeMed('m-cloud', {
      inventory: { remaining: 30, unit: '片', updatedAt: 100 },
      updatedAt: 100,
    });
    const base = makeBundle(baseMed);

    // 1. A 端分药预扣 -2（source: 'wizard'），B 端补货 +20 -> 合并后必须为 48（不再退化 LWW 丢扣减）
    const leftMed = makeMed('m-cloud', {
      inventory: { remaining: 28, unit: '片', updatedAt: 200 },
      updatedAt: 200,
    });
    const leftOp: InventoryOperationLog = {
      id: 'op-wiz-1',
      medId: 'm-cloud',
      medName: '测试降压片',
      action: 'deduct',
      previousRemaining: 30,
      newRemaining: 28,
      delta: -2,
      unit: '粒', // 同族单位（片/粒）兼容
      source: 'wizard',
      timestamp: 200,
      occurrenceIds: ['occ:r1:2026-12-22', 'occ:r2:2026-12-22'],
    };
    const rightMed = makeMed('m-cloud', {
      inventory: { remaining: 50, unit: '片', updatedAt: 250 },
      updatedAt: 250,
    });
    const rightOp: InventoryOperationLog = {
      id: 'op-add-1',
      medId: 'm-cloud',
      medName: '测试降压片',
      action: 'add',
      previousRemaining: 30,
      newRemaining: 50,
      delta: 20,
      unit: '片',
      source: 'manual',
      timestamp: 250,
    };

    const merged = mergeBundle(base, makeBundle(leftMed, [leftOp]), makeBundle(rightMed, [rightOp]));
    expect(merged.meds[0]?.inventory?.remaining).toBe(48);
    expect(mergeBundle(base, makeBundle(rightMed, [rightOp]), makeBundle(leftMed, [leftOp]))).toEqual(merged);

    // 2. 双端离线对完全相同的时段重复执行分药预扣 -> 去重仅扣一次（30 -> 28，而非 26）
    const dupRightMed = makeMed('m-cloud', {
      inventory: { remaining: 28, unit: '片', updatedAt: 260 },
      updatedAt: 260,
    });
    const dupRightOp: InventoryOperationLog = {
      ...leftOp,
      id: 'op-wiz-2',
      timestamp: 260,
    };
    const deduped = mergeBundle(base, makeBundle(leftMed, [leftOp]), makeBundle(dupRightMed, [dupRightOp]));
    expect(deduped.meds[0]?.inventory?.remaining).toBe(28);
    expect(deduped.inventoryLogs).toHaveLength(1);
  });

  it('另一台旧设备仅弹出低库存提醒（刷新 lastReminderAt 与 med.updatedAt）绝不会把刚分完药的库存回滚变大', () => {
    const baseMed = makeMed('m-remind', {
      inventory: { remaining: 30, unit: '片', updatedAt: 100 },
      updatedAt: 100,
    });
    const base = makeBundle(baseMed);

    // A 端 t=200 分药扣至 28
    const sortedMed = makeMed('m-remind', {
      inventory: { remaining: 28, unit: '片', updatedAt: 200 },
      updatedAt: 200,
    });
    const wizOp: InventoryOperationLog = {
      id: 'op-w',
      medId: 'm-remind',
      medName: '测试降压片',
      action: 'deduct',
      previousRemaining: 30,
      newRemaining: 28,
      delta: -2,
      unit: '片',
      source: 'wizard',
      timestamp: 200,
    };

    // B 端 t=500（更晚！）仍拿着旧库存 30，仅写入 lastReminderAt=500 并把 med.updatedAt 刷到 500
    const remindedMed = makeMed('m-remind', {
      inventory: { remaining: 30, unit: '片', lastReminderAt: 500, updatedAt: 100 },
      updatedAt: 500,
    });

    // 有基准时
    const mergedWithBase = mergeBundle(base, makeBundle(sortedMed, [wizOp]), makeBundle(remindedMed));
    expect(mergedWithBase.meds[0]?.inventory?.remaining).toBe(28);
    expect(mergedWithBase.meds[0]?.inventory?.lastReminderAt).toBe(500);

    // 无基准时（首次同步或基准重建）也绝不能被旧库存反杀
    const mergedNoBase = mergeBundle(undefined, makeBundle(sortedMed, [wizOp]), makeBundle(remindedMed));
    expect(mergedNoBase.meds[0]?.inventory?.remaining).toBe(28);
    expect(mergedNoBase.meds[0]?.inventory?.lastReminderAt).toBe(500);
  });

  it('局域网同步中 applySnapshot 刷新 med.updatedAt 后，applySyncInventory 仍采纳对端更新的扣减并同步流水/多日预扣/包装单位', async () => {
    // 1. 模拟加入端已完成一周分药（库存从 30 扣到 16，并有 packageUnit=瓶、preDeductionsByDate、wizard 流水）
    const joinerMed = makeMed('m-lan', {
      inventory: { remaining: 30, unit: '片', packageQuantity: 30, packageUnit: '瓶', updatedAt: 1000 },
      updatedAt: 1000,
    });
    await putMed(joinerMed);
    const d1 = '2026-12-23' as LocalDate;
    const d2 = '2026-12-24' as LocalDate;
    await recordPreDeduction(
      joinerMed,
      [
        { occurrenceId: `occurrence:r1:${d1}`, localDate: d1, quantity: 1, unit: '片' },
        { occurrenceId: `occurrence:r1:${d2}`, localDate: d2, quantity: 1, unit: '片' },
      ],
      d1,
    );
    const exported = await collectSyncInventory();
    expect(exported).toHaveLength(1);
    expect(exported[0]?.inventory.remaining).toBe(28);
    expect(exported[0]?.inventory.packageUnit).toBe('瓶');
    expect(exported[0]?.recentLogs?.length).toBeGreaterThanOrEqual(1);
    expect(Object.keys(exported[0]?.preDeductionsByDate ?? {})).toEqual([d1, d2]);

    // 2. 切到主机端旧数据库（库存 30，updatedAt=1000），模拟 applySnapshot 先把主机 med.updatedAt 刷成 Date.now()+5000
    await clearAllStores();
    const hostMed = makeMed('m-lan', {
      inventory: { remaining: 30, unit: '片', updatedAt: 1000 },
      updatedAt: 1000,
    });
    const db = await openMedboxDatabase();
    await db.put('meds', hostMed);
    const preSnapshotMap = await snapshotLocalMedUpdatedAt();
    await db.put('meds', { ...hostMed, notes: '资料改动', updatedAt: Date.now() + 5000 });

    const applied = await applySyncInventory(exported, { localUpdatedAtBeforeSnapshot: preSnapshotMap });
    expect(applied).toBe(1);

    const hostAfter = await getMed('m-lan');
    expect(hostAfter?.inventory?.remaining).toBe(28);
    expect(hostAfter?.inventory?.packageUnit).toBe('瓶');
    expect(Object.keys(hostAfter?.preDeductionsByDate ?? {}).sort()).toEqual([d1, d2]);
    const hostLogs = await listInventoryLogs('m-lan', 10);
    expect(hostLogs.some((log) => log.source === 'wizard' && log.delta === -2)).toBe(true);
  });

  it('updateMedicationInventory、saveMedicationProfile 与 undoInventoryOperation(intake) 均触发同步通知，且 packageUnit 变更会记账', async () => {
    const events: string[] = [];
    const onChanged = (e: Event) => events.push(String((e as CustomEvent).detail?.scope));
    window.addEventListener('medbox:data-changed', onChanged);
    try {
      const med = makeMed('m-notify', { inventory: { remaining: 20, unit: '片', packageUnit: '盒' } });
      await saveMedicationProfile(med, { isNew: true });
      expect(events).toContain('meds');
      expect(events).toContain('inventory');

      events.length = 0;
      const saved = (await getMed('m-notify'))!;
      await updateMedicationInventory(
        'm-notify',
        { action: 'set', remaining: 18, unit: '片', expectedRemaining: 20, expectedUnit: '片' },
        { source: 'manual', sourceNote: '盘点' },
      );
      expect(events).toContain('inventory');

      // 仅改 packageUnit：inventoriesEqual 应识别差异
      events.length = 0;
      const latestBeforePkg = (await getMed('m-notify'))!;
      const draftPkg = structuredClone(latestBeforePkg);
      draftPkg.inventory!.packageUnit = '瓶';
      const pkgRes = await saveMedicationProfile(draftPkg, {
        isNew: false,
        expectedProfile: latestBeforePkg,
        expectedInventory: latestBeforePkg.inventory,
      });
      expect(pkgRes.med.inventory?.packageUnit).toBe('瓶');
      expect(events).toContain('inventory');

      // intake 分支撤回也要触发 inventory + logs 通知
      events.length = 0;
      const today = toLocalDate(new Date());
      const occ = makeOccurrence('m-notify', 'r-notify', today, 'morning');
      const taken = await setOccurrenceAction(occ, 'taken');
      expect(taken.inventoryChanged).toBe(true);
      const opId = taken.log?.inventoryOperationLogId!;
      events.length = 0;
      const undone = await undoInventoryOperation(opId);
      expect(undone.ok).toBe(true);
      expect(events).toContain('inventory');
      expect(events).toContain('logs');
      expect(saved.id).toBe('m-notify');
    } finally {
      window.removeEventListener('medbox:data-changed', onChanged);
    }
  });

  it('一周（7天）连续分药原子扣减一次、多日打卡不重扣、跨日补卡不重扣，且单位不兼容跳过不污染 preDeduction', async () => {
    const today = toLocalDate(new Date());
    const tomorrow = addLocalDays(today, 1);
    const med = makeMed('m-week', {
      inventory: { remaining: 50, unit: '片', lowThreshold: 5 },
    });
    await putMed(med);

    // 1. 构造未来 7 天（每天早晚各 1 片 = 14 片）
    const weekEntries: Array<{ occurrenceId: string; localDate: LocalDate; quantity: number; unit: string }> = [];
    for (let i = 0; i < 7; i += 1) {
      const d = addLocalDays(tomorrow, i);
      weekEntries.push(
        { occurrenceId: `occurrence:r-m:${d}`, localDate: d, quantity: 1, unit: '片' },
        { occurrenceId: `occurrence:r-e:${d}`, localDate: d, quantity: 1, unit: '片' },
      );
    }
    const res = await recordPreDeduction(med, weekEntries, tomorrow);
    expect(res.deducted).toBe(14);
    expect(res.deductedOccurrences).toBe(14);
    expect(res.remaining).toBe(36);

    const logs = await listInventoryLogs('m-week', 10);
    expect(logs).toHaveLength(1);
    expect(logs[0]?.occurrenceIds).toHaveLength(14);

    // 2. 在第 1 天、第 4 天、第 7 天确认服药均不应二次扣库存
    for (const offset of [0, 3, 6]) {
      const d = addLocalDays(tomorrow, offset);
      const takeRes = await setOccurrenceAction(makeOccurrence('m-week', 'r-m', d, 'morning'), 'taken');
      expect(takeRes.inventoryChanged).toBe(false);
      expect(takeRes.log?.preDeducted).toBe(true);
    }
    expect((await getMed('m-week'))?.inventory?.remaining).toBe(36);

    // 3. 单位不兼容条目跳过时返回明确 skipReasons，且绝不污染 preDeduction
    const badRes = await recordPreDeduction(
      (await getMed('m-week'))!,
      [{ occurrenceId: `occurrence:r-bad:${today}`, localDate: today, quantity: 5, unit: 'mg' }],
      today,
    );
    expect(badRes.deducted).toBe(0);
    expect(badRes.skipReasons?.[0]).toContain('单位');
    expect((await getMed('m-week'))?.preDeductionsByDate?.[today]).toBeUndefined();
  });

  it('SortWizard 点「放好了，完成」进入总结页即刻落账（不点二次完成也不会漏扣）且不重复提交', async () => {
    const onComplete = vi.fn(async () => ({
      statusText: '已自动扣减 14 个服药时段库存',
      warnings: ['降脂药 库存不足，未执行预扣'],
    }));
    const item: SortWizardItem = {
      med: makeMed('m-wiz'),
      entries: [
        { occurrenceId: 'occ-1', localDate: '2026-12-23', slot: 'morning', timeLocal: '08:00', doseLabel: '1片', doseQuantity: 1, doseUnit: '片', mealRels: [] },
        { occurrenceId: 'occ-2', localDate: '2026-12-24', slot: 'morning', timeLocal: '08:00', doseLabel: '1片', doseQuantity: 1, doseUnit: '片', mealRels: [] },
      ],
      isRest: false,
      expired: false,
      totalDays: 7,
      activeDates: ['2026-12-23', '2026-12-24'],
      rangeLabel: '未来 7 天（12/23–12/29）',
    };

    const handle = openSortWizard([item], { onComplete });
    expect(document.body.textContent).toContain('未来 7 天');
    expect(document.body.textContent).toContain('×2格');

    const finishCardBtn = Array.from(document.querySelectorAll('button')).find((b) => b.textContent?.includes('放好了，完成'));
    expect(finishCardBtn).toBeTruthy();
    finishCardBtn?.click();

    await vi.waitFor(() => {
      expect(onComplete).toHaveBeenCalledTimes(1);
      expect(document.body.textContent).toContain('已自动扣减 14 个服药时段库存');
      expect(document.body.textContent).toContain('降脂药 库存不足，未执行预扣');
    });

    // 即便用户直接关闭而不点二次「完成」，也已落账；点击二次「完成」不会重复提交
    const secondDoneBtn = Array.from(document.querySelectorAll('button')).find((b) => b.textContent?.trim() === '完成');
    secondDoneBtn?.click();
    await new Promise((r) => setTimeout(r, 10));
    expect(onComplete).toHaveBeenCalledTimes(1);
    handle.close();
  });

  it('批量预扣按真实排程计算并写入预扣账本，确认服药不双扣，撤回后恢复可扣状态', async () => {
    const today = toLocalDate(new Date());
    const med = makeMed('m-batch', {
      slots: ['morning'],
      inventory: { remaining: 20, unit: '片', lowThreshold: 3 },
    });
    await putMed(med);
    const rule: ReminderRule = {
      id: 'rule-batch-m',
      medId: 'm-batch',
      slot: 'morning',
      timeLocal: '08:00',
      enabled: true,
      escalate: defaultEscalate(),
      updatedAt: 1000,
    };
    await putRule(rule);
    const rev = createScheduleRevision(med, rule, { effectiveDate: today, createdAt: 1000 });

    const preview = calculateBatchDeductionPreview([med], [rule], 3, {
      revisions: [rev],
      startDate: today,
    });
    expect(preview.items[0]?.deductQuantity).toBe(3);
    expect(preview.items[0]?.occurrences).toHaveLength(3);

    await batchDeductInventory(
      [{ medId: 'm-batch', quantity: 3, preDeductOccurrences: preview.items[0]?.occurrences }],
      'batch',
      '批量预扣 3 天',
    );
    expect((await getMed('m-batch'))?.inventory?.remaining).toBe(17);

    // 预扣覆盖的今日时段打卡不再扣减
    const takeToday = await setOccurrenceAction(makeOccurrence('m-batch', 'rule-batch-m', today, 'morning'), 'taken');
    expect(takeToday.inventoryChanged).toBe(false);
    expect((await getMed('m-batch'))?.inventory?.remaining).toBe(17);

    // 撤回批量预扣后，库存恢复 20 且预扣标记被清理
    const [batchLog] = await listInventoryLogs('m-batch', 5);
    expect(batchLog?.occurrenceIds).toHaveLength(3);
    const undone = await undoInventoryOperation(batchLog!.id);
    expect(undone.ok).toBe(true);
    expect((await getMed('m-batch'))?.inventory?.remaining).toBe(20);
    expect((await getMed('m-batch'))?.preDeductionsByDate).toBeUndefined();
  });

  it('AI 工具撤销不绕过冲突强覆库存，updateMedication 改库存写流水，markMedication 批量撤销按逆序恢复', async () => {
    const med = makeMed('m-ai', {
      name: '阿司匹林肠溶片',
      inventory: { remaining: 20, unit: '片', lowThreshold: 3 },
    });
    await putMed(med);
    const rMorning: ReminderRule = {
      id: 'r-ai-m',
      medId: med.id,
      slot: 'morning',
      timeLocal: '08:00',
      enabled: true,
      escalate: defaultEscalate(),
      updatedAt: 1000,
    };
    const rEvening: ReminderRule = {
      id: 'r-ai-e',
      medId: med.id,
      slot: 'evening',
      timeLocal: '20:00',
      enabled: true,
      escalate: defaultEscalate(),
      updatedAt: 1000,
    };
    await putRule(rMorning);
    await putRule(rEvening);

    // 1. AI editInventory 后又有新变动 -> 撤销必须报冲突，绝不能把新库存覆盖掉
    const editRes = (await editInventory.run({ medName: '阿司匹林肠溶片', action: 'set', quantity: 30 })) as { undoId?: string };
    expect(editRes.undoId).toBeTruthy();
    await updateMedicationInventory(
      med.id,
      { action: 'add', quantity: 10, unit: '片' },
      { source: 'manual', sourceNote: '手动又补 10 片' },
    );
    const conflictUndo = await executeAssistantUndo(editRes.undoId!);
    expect(conflictUndo.ok).toBe(false);
    expect((await getMed(med.id))?.inventory?.remaining).toBe(40);

    // 2. AI updateMedication 改库存会记流水；改非库存字段后即使库存变化，撤销也保留最新库存
    const updInv = (await updateMedication.run({ medName: '阿司匹林肠溶片', inventoryRemaining: 35 })) as { ok: boolean };
    expect(updInv.ok).toBe(true);
    const logs = await listInventoryLogs(med.id, 10);
    expect(logs.some((l) => l.source === 'ai' && l.newRemaining === 35)).toBe(true);

    const updNote = (await updateMedication.run({ medName: '阿司匹林肠溶片', notes: '晚饭后吃' })) as { undoId?: string };
    await updateMedicationInventory(
      med.id,
      { action: 'set', remaining: 33, unit: '片', expectedRemaining: 35, expectedUnit: '片' },
      { source: 'manual', sourceNote: '手动校准' },
    );
    const undoNote = await executeAssistantUndo(updNote.undoId!);
    expect(undoNote.ok).toBe(true);
    expect((await getMed(med.id))?.notes).toBeUndefined();
    expect((await getMed(med.id))?.inventory?.remaining).toBe(33);

    // 3. AI markMedication 一次打两顿卡（早+晚）-> 逆序撤销应完整恢复库存（33 -> 31 -> 33）
    const markRes = (await markMedication.run({ medName: '阿司匹林肠溶片', action: 'taken' })) as { ok: boolean; undoId?: string };
    expect(markRes.ok).toBe(true);
    expect((await getMed(med.id))?.inventory?.remaining).toBe(31);
    const undoMark = await executeAssistantUndo(markRes.undoId!);
    expect(undoMark.ok).toBe(true);
    expect((await getMed(med.id))?.inventory?.remaining).toBe(33);
    expect((await listRulesByMed(med.id)).length).toBe(2);
  });

  it('数药片停药日核对返回应取 0、同药不同盒规入库不误合并、高密度点归一化保留密集小药片', () => {
    // 1. 非服药星期应取 0
    const sunday = '2026-12-20' as LocalDate; // 周日 (0)
    const weekdayOnlyMed = makeMed('m-wd', { daysOfWeek: [1, 3, 5] });
    const rule: ReminderRule = {
      id: 'r-wd',
      medId: 'm-wd',
      slot: 'morning',
      timeLocal: '08:00',
      enabled: true,
      escalate: defaultEscalate(),
      updatedAt: 1,
    };
    const cmp = evaluateDoseComparison(0, weekdayOnlyMed, [rule], sunday);
    expect(cmp.ok).toBe(true);
    expect(cmp.expectedDaily).toBe(0);

    // 2. 同名药不同每盒片数入库不误合并
    const mergedEntries = mergeInventoryEntryItems([
      {
        name: '二甲双胍',
        action: 'add',
        entryMode: 'package',
        packageCount: 1,
        packageUnit: '盒',
        inventory: { remaining: 12, unit: '片', packageQuantity: 12, packageUnit: '盒' },
        confidence: 0.9,
      },
      {
        name: '二甲双胍',
        action: 'add',
        entryMode: 'package',
        packageCount: 1,
        packageUnit: '盒',
        inventory: { remaining: 24, unit: '片', packageQuantity: 24, packageUnit: '盒' },
        confidence: 0.9,
      },
    ]);
    expect(mergedEntries).toHaveLength(2);

    // 3. 密集 60 粒小药片（间距 0.01）经 normalizePillPoints 不被过度去重
    const rawPts: Array<{ x: number; y: number }> = [];
    for (let r = 0; r < 6; r += 1) {
      for (let c = 0; c < 10; c += 1) {
        rawPts.push({ x: 0.1 + c * 0.01, y: 0.1 + r * 0.012 });
      }
    }
    const normalized = normalizePillPoints(rawPts, 1000, 1000);
    expect(normalized).toHaveLength(60);

    // 4. 网页端可无缝识别原生 Android v1.6.x 的 preDeduction.otherDays 多日预扣账本
    const nativeMed = makeMed('m-native-interop', {
      preDeduction: {
        date: '2026-12-23',
        localDate: '2026-12-23',
        occurrenceIds: ['occurrence:r1:2026-12-23'],
        dosesByOccurrenceId: { 'occurrence:r1:2026-12-23': 1 },
        totalDose: 1,
        deductedAt: 5000,
        updatedAt: 5000,
        otherDays: {
          '2026-12-24': {
            date: '2026-12-24',
            occurrenceIds: ['occurrence:r1:2026-12-24'],
            dosesByOccurrenceId: { 'occurrence:r1:2026-12-24': 2 },
            totalDose: 2,
            deductedAt: 5000,
          },
        },
      } as unknown as Medication['preDeduction'],
    });
    expect(getPreDeductionForDate(nativeMed, '2026-12-23')?.occurrenceIds).toEqual(['occurrence:r1:2026-12-23']);
    expect(getPreDeductionForDate(nativeMed, '2026-12-24')?.dosesByOccurrenceId?.['occurrence:r1:2026-12-24']).toBe(2);
    expect(getPreDeductionForDate(nativeMed, '2026-12-25')).toBeUndefined();
  });
});
