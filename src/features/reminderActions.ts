import {
  listScheduleRevisions,
  MedicationIntakeError,
  setOccurrenceAction,
  setOccurrenceActions,
} from '../db/local';
import type { LocalDate, MedicationOccurrence, MedicationScheduleRevision } from '../db/schema';
import { generateOccurrences, isLocalDate, toLocalDate } from '../domain/medicationSchedule';
import type { ReminderAction } from './reminderTransport';
import {
  acknowledgeNativeMedicationAlarmActions,
  snoozeNativeMedicationAlarm,
  takePendingMedicationAlarmActions,
  type NativeMedicationAlarmAction,
} from './nativeMedicationAlarm';
import { closeNotificationsByTag } from './notifier';
import { rescheduleMedicationReminders } from './reminderScheduler';

/** 组载荷（V2）中的一个明细：按 occurrenceId / legacyLogId 解析为真实 occurrence 后记账 */
interface GroupOccurrenceRef {
  occurrenceId: string;
  legacyLogId: string;
}

function groupOccurrenceRefs(data: Record<string, unknown>): GroupOccurrenceRef[] {
  if (data.kind !== 'reminder-group' || !Array.isArray(data.occurrences)) return [];
  const refs: GroupOccurrenceRef[] = [];
  for (const entry of data.occurrences) {
    if (typeof entry !== 'object' || entry === null) continue;
    const occurrenceId = (entry as { occurrenceId?: unknown }).occurrenceId;
    const legacyLogId = (entry as { legacyLogId?: unknown }).legacyLogId;
    if (typeof occurrenceId === 'string' && typeof legacyLogId === 'string') {
      refs.push({ occurrenceId, legacyLogId });
    }
  }
  return refs;
}

/** 按 occurrenceId（或 legacyLogId）在当日计划中定位真实 occurrence */
function resolveOccurrence(
  revisions: readonly MedicationScheduleRevision[],
  date: LocalDate,
  occurrenceId: string,
  legacyLogId: string,
): MedicationOccurrence | undefined {
  return generateOccurrences(revisions, date, date).find(
    (candidate) => candidate.id === occurrenceId || candidate.legacyLogId === legacyLogId,
  );
}

export async function handleMedicationReminderAction(action: ReminderAction): Promise<boolean> {
  if (action.actionId === 'snooze') {
    await snoozeNativeMedicationAlarm(action as NativeMedicationAlarmAction);
    await closeNotificationsByTag(action.tag);
    return true;
  }
  if (action.actionId === 'all-taken') return handleAllTakenAction(action);
  if (action.actionId === 'all-skipped') return handleAllSkippedAction(action);
  if (action.actionId !== 'taken' && action.actionId !== 'skip') return false;
  const dueAt = typeof action.data.dueAt === 'number' ? action.data.dueAt : Date.now();
  const date = typeof action.data.date === 'string' && isLocalDate(action.data.date)
    ? action.data.date
    : toLocalDate(dueAt);
  const revisions = await listScheduleRevisions();
  // V2 载荷带 occurrenceId；旧单药载荷回退到 tag（即 occurrence id / legacyLogId）
  const occurrenceId = typeof action.data.occurrenceId === 'string'
    ? action.data.occurrenceId
    : action.tag;
  const occurrence = resolveOccurrence(revisions, date, occurrenceId, occurrenceId);
  if (!occurrence) return false;
  await setOccurrenceAction(occurrence, action.actionId === 'taken' ? 'taken' : 'skipped');
  await closeNotificationsByTag(action.tag); // V2：组 tag
  await closeNotificationsByTag(occurrence.id);
  await closeNotificationsByTag(occurrence.legacyLogId);
  await rescheduleMedicationReminders().catch(() => undefined);
  return true;
}

/** 「全部已服用」：组内全部 occurrence 一次 setOccurrenceActions 单事务 */
async function handleAllTakenAction(action: ReminderAction): Promise<boolean> {
  const refs = groupOccurrenceRefs(action.data);
  if (refs.length === 0) return false;
  const dueAt = typeof action.data.dueAt === 'number' ? action.data.dueAt : Date.now();
  const date = typeof action.data.date === 'string'
    ? (action.data.date as LocalDate)
    : toLocalDate(dueAt);
  const revisions = await listScheduleRevisions();
  const resolved: MedicationOccurrence[] = [];
  for (const ref of refs) {
    const occurrence = resolveOccurrence(revisions, date, ref.occurrenceId, ref.legacyLogId);
    if (occurrence) resolved.push(occurrence);
  }
  if (resolved.length === 0) return false;
  await setOccurrenceActions(resolved, 'taken');
  await closeNotificationsByTag(action.tag);
  await rescheduleMedicationReminders().catch(() => undefined);
  return true;
}

/** 「全部跳过」：组内全部 occurrence 一次 setOccurrenceActions 单事务标记为 skipped */
async function handleAllSkippedAction(action: ReminderAction): Promise<boolean> {
  const refs = groupOccurrenceRefs(action.data);
  if (refs.length === 0) return false;
  const dueAt = typeof action.data.dueAt === 'number' ? action.data.dueAt : Date.now();
  const date = typeof action.data.date === 'string'
    ? (action.data.date as LocalDate)
    : toLocalDate(dueAt);
  const revisions = await listScheduleRevisions();
  const resolved: MedicationOccurrence[] = [];
  for (const ref of refs) {
    const occurrence = resolveOccurrence(revisions, date, ref.occurrenceId, ref.legacyLogId);
    if (occurrence) resolved.push(occurrence);
  }
  if (resolved.length === 0) return false;
  await setOccurrenceActions(resolved, 'skipped');
  await closeNotificationsByTag(action.tag);
  await rescheduleMedicationReminders().catch(() => undefined);
  return true;
}

export async function replayPendingMedicationReminderActions(): Promise<number> {
  const actions = await takePendingMedicationAlarmActions();
  let handled = 0;
  const acknowledged: string[] = [];
  for (const action of actions) {
    try {
      if (await handleMedicationReminderAction(action)) {
        handled += 1;
        acknowledged.push(action.id);
      }
    } catch (error) {
      // 单条异常隔离，绝不阻塞后续队列重放；
      // 确定性业务拒绝（药品已删/已过期/剂量待复核）同时确认出队，避免永久毒丸占满原生环形队列。
      if (
        error instanceof MedicationIntakeError
        && (error.code === 'expired' || error.code === 'medication-not-found' || error.code === 'dose-review-required')
      ) {
        acknowledged.push(action.id);
      }
      console.warn('[reminderActions] 重放提醒动作失败，已跳过当前条：', action.id, error);
    }
  }
  // 非破坏性确认：移除已处理成功及确定不可恢复的 action，瞬时异常项保留待下次重放
  await acknowledgeNativeMedicationAlarmActions(acknowledged);
  return handled;
}
