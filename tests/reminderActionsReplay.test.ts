// @vitest-environment happy-dom
import 'fake-indexeddb/auto';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  getMed,
  openMedboxDatabase,
  putMed,
  putRule,
} from '../src/db/local';
import {
  defaultEscalate,
  emptyIdentity,
  type LocalDate,
  type Medication,
  type ReminderRule,
} from '../src/db/schema';
import { addLocalDays, createScheduleRevision, toLocalDate } from '../src/domain/medicationSchedule';

const nativeAlarmMocks = vi.hoisted(() => ({
  takePending: vi.fn(async () => [] as Array<{
    id: string;
    actionId: string;
    tag: string;
    data: Record<string, unknown>;
  }>),
  acknowledge: vi.fn(async (_ids: string[]) => undefined),
  snooze: vi.fn(async () => undefined),
}));

vi.mock('../src/features/nativeMedicationAlarm', () => ({
  takePendingMedicationAlarmActions: nativeAlarmMocks.takePending,
  acknowledgeNativeMedicationAlarmActions: nativeAlarmMocks.acknowledge,
  snoozeNativeMedicationAlarm: nativeAlarmMocks.snooze,
}));
vi.mock('../src/features/notifier', () => ({
  closeNotificationsByTag: vi.fn(async () => undefined),
}));
vi.mock('../src/features/reminderScheduler', () => ({
  rescheduleMedicationReminders: vi.fn(async () => undefined),
}));

import { replayPendingMedicationReminderActions } from '../src/features/reminderActions';

async function clearDb(): Promise<void> {
  const db = await openMedboxDatabase();
  await Promise.all([
    db.clear('meds'),
    db.clear('rules'),
    db.clear('logs'),
    db.clear('inventoryLogs'),
    db.clear('scheduleRevisions'),
  ]);
}

describe('replayPendingMedicationReminderActions 队列异常隔离', () => {
  beforeEach(async () => {
    nativeAlarmMocks.takePending.mockReset();
    nativeAlarmMocks.acknowledge.mockReset();
    await clearDb();
  });

  afterEach(async () => {
    await clearDb();
  });

  it('队首出现过期药毒丸动作时不阻塞后续正常动作，且把确定不可恢复的过期动作安全出队', async () => {
    const today = toLocalDate(new Date());
    const yesterday = addLocalDays(today, -1);

    const expiredMed: Medication = {
      id: 'med-expired',
      name: '已过期药',
      dosageText: '5mg',
      amountPerDose: '1片',
      doseQuantity: 1,
      doseUnit: '片',
      doseSourceText: '1片',
      slots: ['morning'],
      mealRels: [],
      mealRelsBySlot: {},
      daysOfWeek: [],
      reminderMode: 'strong',
      expiryLocalDate: yesterday,
      inventory: { remaining: 10, unit: '片' },
      identity: emptyIdentity(),
      updatedAt: 1000,
    };
    const validMed: Medication = {
      id: 'med-valid',
      name: '正常降压药',
      dosageText: '5mg',
      amountPerDose: '1片',
      doseQuantity: 1,
      doseUnit: '片',
      doseSourceText: '1片',
      slots: ['morning'],
      mealRels: [],
      mealRelsBySlot: {},
      daysOfWeek: [],
      reminderMode: 'strong',
      inventory: { remaining: 10, unit: '片' },
      identity: emptyIdentity(),
      updatedAt: 1000,
    };
    await putMed(expiredMed);
    await putMed(validMed);

    const expiredRule: ReminderRule = {
      id: 'rule-exp',
      medId: expiredMed.id,
      slot: 'morning',
      timeLocal: '08:00',
      enabled: true,
      escalate: defaultEscalate(),
      updatedAt: 1000,
    };
    const validRule: ReminderRule = {
      id: 'rule-val',
      medId: validMed.id,
      slot: 'morning',
      timeLocal: '08:00',
      enabled: true,
      escalate: defaultEscalate(),
      updatedAt: 1000,
    };
    await putRule(expiredRule);
    await putRule(validRule);

    const db = await openMedboxDatabase();
    await db.put('scheduleRevisions', createScheduleRevision(expiredMed, expiredRule, { effectiveDate: today, createdAt: 1000 }));
    await db.put('scheduleRevisions', createScheduleRevision(validMed, validRule, { effectiveDate: today, createdAt: 1000 }));

    nativeAlarmMocks.takePending.mockResolvedValue([
      {
        id: 'act-poison',
        actionId: 'taken',
        tag: `occurrence:${expiredRule.id}:${today}`,
        data: { occurrenceId: `occurrence:${expiredRule.id}:${today}`, date: today as LocalDate, dueAt: Date.now() },
      },
      {
        id: 'act-good',
        actionId: 'taken',
        tag: `occurrence:${validRule.id}:${today}`,
        data: { occurrenceId: `occurrence:${validRule.id}:${today}`, date: today as LocalDate, dueAt: Date.now() },
      },
    ]);

    const handled = await replayPendingMedicationReminderActions();
    expect(handled).toBe(1);
    expect(nativeAlarmMocks.acknowledge).toHaveBeenCalledWith(['act-poison', 'act-good']);
    expect((await getMed(expiredMed.id))?.inventory?.remaining).toBe(10);
    expect((await getMed(validMed.id))?.inventory?.remaining).toBe(9);
  });
});
