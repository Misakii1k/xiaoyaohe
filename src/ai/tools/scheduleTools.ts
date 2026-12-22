import {
  getMed,
  listMeds,
  listRules,
  listScheduleRevisions,
  listLogsByRange,
  putMed,
  putRule,
  deleteRule,
  setOccurrenceAction,
  listReminderPeriodSettings,
  updateReminderPeriodSetting,
  deleteReminderPeriodSetting,
  recomputeReminderPeriodReviewState,
  type ReminderPeriodSettingPatch,
} from '../../db/local';
import {
  SLOT_LABEL,
  SLOTS,
  defaultEscalate,
  formatMealRels,
  MEDICATION_REMINDER_MODE_LABEL,
  type LocalDate,
  type MedicationReminderMode,
  type ReminderPeriodSetting,
  type ReminderRule,
  type Slot,
} from '../../db/schema';
import {
  addLocalDays,
  calculateAdherence,
  findLogForOccurrence,
  generateOccurrences,
  localDayBounds,
  toLocalDate,
} from '../../domain/medicationSchedule';
import { rescheduleMedicationReminders } from '../../features/reminderScheduler';
import { checkFullScreenAlarmCapability } from '../../features/nativeMedicationAlarm';
import type {
  AssistantCardBlock,
  AssistantCardItem,
  AssistantCardItemStatus,
} from '../assistant';
import { registerAssistantUndo } from '../assistantUndo';
import {
  type AssistantTool,
  SLOT_VALUES,
  TIME_RE,
  PERIOD_SCOPE_VALUES,
  REMINDER_MODE_VALUES,
  str,
  asSlot,
  normalizeTimeHHmm,
  findMedByName,
  ambiguousMedMessage,
  resolveLocalDateArg,
  dateSnapshot,
  coerceEscalatePatch,
} from './toolTypes';

async function buildDayPlanResult(targetDate: LocalDate, dateLabel: string, showCard = true) {
  const { medById, projections, logs } = await dateSnapshot(targetDate);
  const items = projections.map((p) => {
    const med = medById.get(p.revision.medId)!;
    const log = p.occurrence ? findLogForOccurrence(p.occurrence, logs) : undefined;
    return {
      projection: p,
      occurrence: p.occurrence,
      slot: p.revision.slot,
      药名: med.name,
      时段: SLOT_LABEL[p.revision.slot],
      时间: p.revision.timeLocal,
      每次用量: p.revision.doseQuantity && p.revision.doseUnit ? `${p.revision.doseQuantity}${p.revision.doseUnit}` : med.amountPerDose || '按医嘱',
      饭前饭后: formatMealRels([...p.revision.mealRels]) || '不限',
      状态: p.isRest ? '停药期' : log?.status === 'taken' ? '已吃' : log?.status === 'skipped' ? '已跳过' : '还没吃',
    };
  });
  const active = items.filter((i) => i.状态 !== '停药期');
  const pending = active.filter((i) => i.状态 === '还没吃');
  const visibleItems = active.slice(0, 8);
  const medicationItems: AssistantCardItem[] = visibleItems.map((item) => {
    const status: AssistantCardItemStatus = item.状态 === '已吃'
      ? 'success'
      : item.状态 === '已跳过'
        ? 'skipped'
        : item.状态 === '还没吃'
          ? 'pending'
          : 'muted';
    return {
      title: item.药名,
      subtitle: `${item.时间} · ${item.每次用量}${item.饭前饭后 !== '不限' ? ` · ${item.饭前饭后}` : ''}`,
      status,
      statusLabel: item.状态,
      icon: 'pill',
      occurrence: item.occurrence,
      slot: item.slot,
      medName: item.药名,
    };
  });
  const next = pending[0];
  const hiddenCount = Math.max(0, active.length - medicationItems.length);
  const isToday = targetDate === toLocalDate();
  const summary = [
    next && !visibleItems.includes(next) ? `下一次是 **${next.时间} ${next.药名}**。` : '',
    hiddenCount > 0 ? `另有 ${hiddenCount} 项安排，可在今日用药查看。` : '',
  ].filter(Boolean).join(' ');
  const ui: AssistantCardBlock | undefined = showCard
    ? {
        type: 'card',
        variant: 'medication',
        icon: 'pill',
        eyebrow: `${targetDate} · ${active.length} 项安排`,
        title: isToday ? '今天的用药安排' : `${dateLabel}的用药记录`,
        badge: pending.length > 0 ? `${pending.length} 项待处理` : active.length > 0 ? '已处理' : '无安排',
        tone: pending.length > 0 ? 'warning' : 'success',
        body: summary || undefined,
        items: medicationItems,
      }
    : undefined;
  return {
    ...(ui ? { ui } : {}),
    日期: targetDate,
    共几项: active.length,
    已吃: active.filter((i) => i.状态 === '已吃').length,
    已跳过: active.filter((i) => i.状态 === '已跳过').length,
    还没吃: pending.length,
    清单: items.map(({ projection: _p, occurrence: _o, ...rest }) => rest),
  };
}

export const getTodayPlan: AssistantTool = {
  name: 'get_today_plan',
  label: '查询今日用药安排',
  risk: 'read',
  description: '查询今天要吃哪些药、各时段时间和用量，以及哪些已经吃了、哪些还没吃。回答"今天吃什么药/还有什么没吃"类问题前先调用它；若只是后台核对信息不想弹卡，可传 showCard=false。',
  parameters: {
    type: 'object',
    properties: {
      showCard: { type: 'boolean', description: '是否展示今日用药安排卡片，默认 true' },
    },
    additionalProperties: false,
  },
  async run(args) {
    return buildDayPlanResult(toLocalDate(), '今天', args.showCard !== false);
  },
};

export const getDayPlan: AssistantTool = {
  name: 'get_day_plan',
  label: '查询指定日期服药记录',
  risk: 'read',
  description: '查询指定某一天（如 "昨天"、"前天" 或 "YYYY-MM-DD"）的服药安排与实际已服/跳过/未服明细。',
  parameters: {
    type: 'object',
    properties: {
      date: { type: 'string', description: '日期，支持 YYYY-MM-DD 或 "今天"、"昨天"、"前天"、"明天"' },
      showCard: { type: 'boolean', description: '是否展示该日用药卡片，默认 true' },
    },
    required: ['date'],
    additionalProperties: false,
  },
  async run(args) {
    const resolved = resolveLocalDateArg(args.date, { allowFuture: true });
    if (resolved.error || !resolved.date) return { ok: false, 提示: resolved.error ?? '日期无效' };
    return buildDayPlanResult(resolved.date, resolved.label, args.showCard !== false);
  },
};

export const getAdherenceReport: AssistantTool = {
  name: 'get_adherence_report',
  label: '统计近期服药按时率',
  risk: 'read',
  description: '统计最近 N 天（默认 7 天，最多 30 天）按时吃药的情况：该吃几次、吃了几次、跳过和漏掉几次。',
  parameters: {
    type: 'object',
    properties: {
      days: { type: 'integer', minimum: 1, maximum: 30, description: '统计最近几天，默认 7' },
      showCard: { type: 'boolean', description: '是否展示按时服药统计卡片，默认 true' },
    },
    additionalProperties: false,
  },
  async run(args) {
    const days = Math.min(30, Math.max(1, Number(args.days) || 7));
    const showCard = args.showCard !== false;
    const today = toLocalDate();
    const startDate = addLocalDays(today, -(days - 1));
    const [meds, revisions] = await Promise.all([listMeds(), listScheduleRevisions()]);
    const medById = new Map(meds.map((m) => [m.id, m]));
    const occurrences = generateOccurrences(revisions, startDate, today).filter((o) => medById.has(o.medId));
    const logs = await listLogsByRange(localDayBounds(startDate).start, localDayBounds(today).end);
    const overall = calculateAdherence(occurrences, logs);
    const byMed = [...medById.values()].map((med) => {
      const mine = occurrences.filter((o) => o.medId === med.id);
      if (mine.length === 0) return null;
      const s = calculateAdherence(mine, logs);
      return { 药名: med.name, 该吃: s.due, 吃了: s.taken, 跳过: s.skipped, 漏掉: s.missed };
    }).filter(Boolean);
    const rate = overall.due > 0 ? `${Math.round(overall.adherenceRate * 100)}%` : '无安排';
    const ui: AssistantCardBlock | undefined = showCard
      ? {
          type: 'card',
          variant: 'stats',
          icon: 'timer',
          eyebrow: `最近 ${days} 天`,
          title: '按时服药情况',
          badge: rate,
          tone: overall.due > 0 && overall.adherenceRate >= 0.8 ? 'success' : 'warning',
          body: '按记录统计，漏服和跳过会分别列出，不代表医学判断。',
          facts: [
            { label: '应服', value: `${overall.due} 次` },
            { label: '已服', value: `${overall.taken} 次` },
            { label: '漏服', value: `${overall.missed} 次` },
            { label: '跳过', value: `${overall.skipped} 次` },
          ],
        }
      : undefined;
    return {
      ...(ui ? { ui } : {}),
      统计范围: `${startDate} ~ ${today}`,
      总计: { 该吃: overall.due, 吃了: overall.taken, 跳过: overall.skipped, 漏掉: overall.missed, 按时率: rate },
      分药: byMed,
    };
  },
};

export const markMedication: AssistantTool = {
  name: 'mark_medication',
  label: '更新服药记录',
  risk: 'low',
  description: '把某种药某个时段记成"已吃"(taken)、"跳过"(skipped) 或"撤销/恢复待服"(undo)。真正支持今天及今天以前的任意历史日期（如 "2026-11-29"、"昨天"、"前天"），不传 date 默认今天。撤销时会自动恢复对应库存扣减。',
  parameters: {
    type: 'object',
    properties: {
      medName: { type: 'string', description: '药名，可以是部分名字' },
      action: { type: 'string', enum: ['taken', 'skipped', 'undo'], description: 'taken=已吃，skipped=跳过，undo=撤销恢复为待服' },
      slot: { type: 'string', enum: SLOT_VALUES, description: '时段，可选；不传则处理该日所有匹配时段' },
      date: { type: 'string', description: '日期，可选，格式 YYYY-MM-DD 或 "今天"、"昨天"、"前天"；缺省为今天' },
    },
    required: ['medName', 'action'],
    additionalProperties: false,
  },
  confirm(args) {
    const actionLabel = args.action === 'skipped' ? '跳过' : args.action === 'undo' ? '撤销恢复为未服' : '已经吃了';
    const slot = asSlot(args.slot);
    const resolved = resolveLocalDateArg(args.date);
    const dayText = resolved.error ? (str(args.date) || '今天') : resolved.label;
    return `把「${str(args.medName)}」${dayText}${slot ? SLOT_LABEL[slot] : '所有待处理时段'}记成${actionLabel}？`;
  },
  async run(args) {
    const name = str(args.medName);
    const rawAction = str(args.action);
    const action: 'taken' | 'skipped' | 'undo' = rawAction === 'skipped'
      ? 'skipped'
      : rawAction === 'undo'
        ? 'undo'
        : 'taken';
    const targetAction = action === 'undo' ? undefined : action;
    const slot = asSlot(args.slot);
    const resolvedDate = resolveLocalDateArg(args.date, { allowFuture: false });
    if (resolvedDate.error || !resolvedDate.date) return { ok: false, 提示: resolvedDate.error ?? '日期无效' };

    const { med, matches, ambiguous } = await findMedByName(name);
    if (ambiguous) return ambiguousMedMessage(name, matches);
    if (!med) return { ok: false, 提示: `没找到叫「${name}」的药，先用 list_my_medications 看看都登记了什么药` };

    const { projections, logs } = await dateSnapshot(resolvedDate.date);
    const targets = projections.filter((p) => {
      if (p.revision.medId !== med.id || p.isRest || !p.occurrence) return false;
      if (slot && p.revision.slot !== slot) return false;
      const currentStatus = findLogForOccurrence(p.occurrence, logs)?.status;
      if (action === 'undo') return currentStatus === 'taken' || currentStatus === 'skipped';
      return currentStatus !== action;
    });

    if (targets.length === 0) {
      const hint = action === 'undo'
        ? `「${med.name}」${resolvedDate.label}${slot ? SLOT_LABEL[slot] : ''}目前还没有已吃或跳过的记录可撤销`
        : `「${med.name}」${resolvedDate.label}${slot ? SLOT_LABEL[slot] : ''}没有可记录的安排（可能已记过或是停药期）`;
      return { ok: false, 提示: hint };
    }

    const done: string[] = [];
    const priorStates: Array<{ occurrence: NonNullable<(typeof targets)[number]['occurrence']>; prevAction: 'taken' | 'skipped' | undefined; label: string }> = [];
    const statusText = (s?: string) => (s === 'taken' ? '已吃' : s === 'skipped' ? '跳过' : '未服');
    const nextText = statusText(targetAction);

    for (const p of targets) {
      const occ = p.occurrence!;
      const prevStatus = findLogForOccurrence(occ, logs)?.status;
      const prevAction = prevStatus === 'taken' || prevStatus === 'skipped' ? prevStatus : undefined;
      await setOccurrenceAction(occ, targetAction, { source: 'ai' });
      const slotDesc = `${SLOT_LABEL[p.revision.slot]} ${p.revision.timeLocal}`;
      priorStates.push({ occurrence: occ, prevAction, label: slotDesc });
      done.push(`${slotDesc}：${statusText(prevAction)} → ${nextText}`);
    }

    const undoId = registerAssistantUndo({
      label: `${resolvedDate.label}「${med.name}」服药记录`,
      summary: done.join('；'),
      async undo() {
        // 逆序恢复以满足库存日志 LIFO 撤回校验，防止多时段批量打卡撤销中途冲突。
        for (const item of [...priorStates].reverse()) {
          await setOccurrenceAction(item.occurrence, item.prevAction, { source: 'undo' });
        }
        return `已恢复「${med.name}」${resolvedDate.label}原来的服药状态`;
      },
    });

    const ui: AssistantCardBlock = {
      type: 'card',
      variant: 'medication',
      icon: action === 'undo' ? 'clock' : 'check',
      eyebrow: `服药记录 · ${resolvedDate.label}`,
      title: med.name,
      badge: nextText,
      tone: action === 'taken' ? 'success' : 'neutral',
      body: done.join('\n'),
      undoId,
      undoLabel: '撤销本次记录',
    };

    return {
      ok: true,
      日期: resolvedDate.date,
      已记录: `「${med.name}」${resolvedDate.label} ${done.join('、')}`,
      undoId,
      ui,
    };
  },
};

export const setReminderTime: AssistantTool = {
  name: 'set_reminder_time',
  label: '修改提醒时间',
  risk: 'low',
  description: '把某种药某个时段的提醒改到新的时间（24 小时制 HH:mm）。若该药尚未设置该时段则自动添加；若该时段只有这一种药，自动同步修改该时段整体闹钟时间；若同段还有其他药，会返回同段药品与当前整体闹钟时间，便于询问用户是改整体还是追加额外提醒时间点。',
  parameters: {
    type: 'object',
    properties: {
      medName: { type: 'string', description: '药名' },
      slot: { type: 'string', enum: SLOT_VALUES, description: '要改哪个时段' },
      time: { type: 'string', description: '新时间，如 19:30' },
    },
    required: ['medName', 'slot', 'time'],
    additionalProperties: false,
  },
  confirm(args) {
    const slot = asSlot(args.slot);
    return `把「${str(args.medName)}」${slot ? SLOT_LABEL[slot] : ''}的提醒改到 ${str(args.time)}？`;
  },
  async run(args) {
    const slot = asSlot(args.slot);
    const normalized = normalizeTimeHHmm(str(args.time));
    if (!slot) return { ok: false, 提示: '时段要在 morning/noon/evening/bedtime 里选' };
    if (!normalized) return { ok: false, 提示: '时间格式要是 HH:mm，比如 08:00 或 19:30' };

    const { med, matches, ambiguous } = await findMedByName(str(args.medName));
    if (ambiguous) return ambiguousMedMessage(str(args.medName), matches);
    if (!med) return { ok: false, 提示: `没找到叫「${str(args.medName)}」的药` };

    const [allMeds, rules, periodSettings] = await Promise.all([
      listMeds(),
      listRules(),
      listReminderPeriodSettings(),
    ]);
    const existingRule = rules.find((r) => r.medId === med.id && r.slot === slot && !r.deleted);
    const prevMed = structuredClone(med);
    const prevRule = existingRule ? structuredClone(existingRule) : undefined;
    const prevPeriod = periodSettings.find((s) => s.slot === slot);
    const prevPeriodSnapshot = prevPeriod ? structuredClone(prevPeriod) : undefined;

    let createdRuleId: string | undefined;
    const prevTimeLabel = existingRule ? existingRule.timeLocal : '未设';

    if (existingRule) {
      existingRule.timeLocal = normalized;
      existingRule.enabled = true;
      await putRule(existingRule);
    } else {
      if (!med.slots.includes(slot)) {
        med.slots = SLOTS.filter((s) => med.slots.includes(s) || s === slot);
        await putMed(med);
      }
      const newRule: ReminderRule = {
        id: `rule-${med.id}-${slot}-${Date.now()}`,
        medId: med.id,
        slot,
        timeLocal: normalized,
        enabled: true,
        escalate: defaultEscalate(),
        updatedAt: Date.now(),
      };
      createdRuleId = newRule.id;
      await putRule(newRule);
    }

    // 智能联动检查：同段是否还有其他在用药品
    const activeMedIds = new Set(allMeds.filter((m) => !m.deleted).map((m) => m.id));
    const peerMeds = allMeds.filter((m) => {
      if (m.deleted || m.id === med.id || !activeMedIds.has(m.id)) return false;
      return m.slots.includes(slot) || rules.some((r) => !r.deleted && r.enabled && r.medId === m.id && r.slot === slot);
    });

    let syncedPeriod = false;
    let periodNote = '';
    if (peerMeds.length === 0) {
      try {
        await updateReminderPeriodSetting(slot, { timeLocal: normalized, enabled: true });
        syncedPeriod = true;
        periodNote = `已同步将「${SLOT_LABEL[slot]}」整体闹钟时间调整为 ${normalized}。`;
      } catch {
        periodNote = '单药时间已改，但时段整体闹钟同步暂未完成。';
      }
    } else if (prevPeriod && prevPeriod.timeLocal !== normalized && !(prevPeriod.extraTimes ?? []).includes(normalized)) {
      periodNote = `当前「${SLOT_LABEL[slot]}」整体闹钟是 ${prevPeriod.timeLocal}，同段还有 ${peerMeds.map((m) => m.name).join('、')}。需要顺手把整个「${SLOT_LABEL[slot]}」改到 ${normalized}，还是把 ${normalized} 加为该时段的额外提醒时间点？`;
    }

    try { await rescheduleMedicationReminders(); } catch { /* 兜底 */ }
    try { await recomputeReminderPeriodReviewState(); } catch { /* 兜底 */ }

    const undoId = registerAssistantUndo({
      label: `修改「${med.name}」${SLOT_LABEL[slot]}提醒时间`,
      summary: `${prevTimeLabel} → ${normalized}`,
      async undo() {
        if (prevRule) {
          await putRule(prevRule);
        } else if (createdRuleId) {
          await deleteRule(createdRuleId);
          // 仅恢复 slots 字段，绝不用旧快照覆盖期间可能发生的库存或预扣更新。
          const freshMed = await getMed(prevMed.id);
          if (freshMed) {
            freshMed.slots = [...prevMed.slots];
            await putMed(freshMed);
          }
        }
        if (syncedPeriod && prevPeriodSnapshot) {
          await updateReminderPeriodSetting(slot, {
            timeLocal: prevPeriodSnapshot.timeLocal,
            enabled: prevPeriodSnapshot.enabled,
          });
        }
        try { await rescheduleMedicationReminders(); } catch { /* 兜底 */ }
        try { await recomputeReminderPeriodReviewState(); } catch { /* 兜底 */ }
        return `已撤销，「${med.name}」${SLOT_LABEL[slot]}提醒已恢复为 ${prevTimeLabel}`;
      },
    });

    const ui: AssistantCardBlock = {
      type: 'card',
      variant: 'medication',
      icon: 'clock',
      eyebrow: `提醒时间 · ${SLOT_LABEL[slot]}`,
      title: med.name,
      badge: normalized,
      tone: peerMeds.length > 0 && !syncedPeriod ? 'warning' : 'success',
      body: `${SLOT_LABEL[slot]}：${prevTimeLabel} → ${normalized}${periodNote ? `\n${periodNote}` : ''}`,
      undoId,
      undoLabel: '撤销修改',
    };

    return {
      ok: true,
      已修改: `「${med.name}」${SLOT_LABEL[slot]}提醒：${prevTimeLabel} → ${normalized}`,
      已同步时段整体闹钟: syncedPeriod,
      同段其他药品: peerMeds.map((m) => m.name),
      当前时段整体时间: syncedPeriod ? normalized : prevPeriod?.timeLocal,
      需要确认时段联动: peerMeds.length > 0 && !syncedPeriod && prevPeriod?.timeLocal !== normalized,
      联动提示: periodNote || undefined,
      undoId,
      ui,
    };
  },
};

export const setReminderPeriodSettings: AssistantTool = {
  name: 'set_reminder_period_settings',
  label: '设置时段整体提醒',
  risk(args) {
    return str(args.action) === 'delete_custom' ? 'high' : 'low';
  },
  description: '全面管理时段整体提醒：修改时间（HH:mm）、开关某时段提醒（enabled）、修改时段名称（name）、设置或增删额外提醒时间点（extraTimes / addExtraTime / removeExtraTime）、设置提醒方式与重复策略，以及新增或删除自定义时段（action: create_custom / delete_custom）。slot=all 时对 4 个内置时段统一生效。',
  parameters: {
    type: 'object',
    properties: {
      action: {
        type: 'string',
        enum: ['update', 'create_custom', 'delete_custom'],
        description: '默认 update；create_custom=新增自定义时段；delete_custom=删除自定义时段（高风险）',
      },
      slot: {
        type: 'string',
        description: '时段标识：morning/noon/evening/bedtime/all，或自定义时段 ID（新增自定义时段时可省略自动生成）',
      },
      name: { type: 'string', description: '时段名称（如「下午加餐」或改名）', maxLength: 24 },
      enabled: { type: 'boolean', description: '开启或关闭该时段提醒' },
      time: { type: 'string', description: '整体提醒主时间，24 小时制 HH:mm，如 08:00' },
      extraTimes: {
        type: 'array',
        items: { type: 'string' },
        description: '覆盖该时段的额外提醒时间点列表，如 ["08:30", "09:00"]；传空数组清空',
      },
      addExtraTime: { type: 'string', description: '向该时段追加一个额外提醒时间点 HH:mm' },
      removeExtraTime: { type: 'string', description: '从该时段移除一个额外提醒时间点 HH:mm' },
      mode: { type: 'string', enum: REMINDER_MODE_VALUES, description: 'strong=全屏不自动收起；fullscreen-short=10秒收起；fullscreen-persistent=60秒收起' },
      escalate: {
        type: 'object',
        properties: {
          repeatEveryMin: { type: 'integer', minimum: 1, description: '未确认时每几分钟再提醒' },
          maxRepeats: { type: 'integer', minimum: 0, description: '最多重推次数（不含首次）' },
          notifyCaregiverAfterMin: { type: 'integer', minimum: 0, description: '超过几分钟通知照护者；0=不通知' },
        },
        additionalProperties: false,
      },
    },
    additionalProperties: false,
  },
  confirm(args) {
    const action = str(args.action) || 'update';
    if (action === 'create_custom') {
      return `新增自定义提醒时段「${str(args.name) || '自定义时段'}」（时间 ${str(args.time) || '15:00'}）？`;
    }
    if (action === 'delete_custom') {
      return `确认删除自定义时段「${str(args.name) || str(args.slot)}」？`;
    }
    const slot = str(args.slot) || 'all';
    const who = slot === 'all' ? '全部时段' : `${SLOT_LABEL[asSlot(slot) ?? 'morning'] ?? slot}时段`;
    const parts: string[] = [];
    if (typeof args.enabled === 'boolean') parts.push(args.enabled ? '开启提醒' : '关闭提醒');
    if (str(args.name)) parts.push(`名称改为「${str(args.name)}」`);
    if (str(args.time)) parts.push(`时间改为 ${str(args.time)}`);
    if (str(args.addExtraTime)) parts.push(`新增额外时间 ${str(args.addExtraTime)}`);
    if (str(args.removeExtraTime)) parts.push(`移除额外时间 ${str(args.removeExtraTime)}`);
    if (Array.isArray(args.extraTimes)) parts.push(`额外时间设为 ${args.extraTimes.join('、') || '空'}`);
    const mode = REMINDER_MODE_VALUES.includes(args.mode as MedicationReminderMode)
      ? args.mode as MedicationReminderMode
      : undefined;
    if (mode) parts.push(`方式改为「${MEDICATION_REMINDER_MODE_LABEL[mode]}」`);
    const escalate = coerceEscalatePatch(args.escalate);
    if (escalate.repeatEveryMin != null) parts.push(`每 ${escalate.repeatEveryMin} 分钟重推`);
    if (escalate.maxRepeats != null) parts.push(`最多重推 ${escalate.maxRepeats} 次`);
    if (escalate.notifyCaregiverAfterMin != null) {
      parts.push(escalate.notifyCaregiverAfterMin > 0
        ? `${escalate.notifyCaregiverAfterMin} 分钟后通知照护者`
        : '不通知照护者');
    }
    return `${who}的整体提醒：${parts.length > 0 ? parts.join('、') : '按当前设置'}？`;
  },
  async run(args) {
    const action = str(args.action) || 'update';
    const current = await listReminderPeriodSettings();

    // 1) 新增自定义时段
    if (action === 'create_custom') {
      const name = str(args.name);
      const time = normalizeTimeHHmm(str(args.time));
      if (!name) return { ok: false, 提示: '新增自定义时段需要提供时段名称（name）' };
      if (!time) return { ok: false, 提示: '新增自定义时段需要提供有效时间 HH:mm（如 15:00）' };
      const customSlot = (str(args.slot) || `custom_${Date.now()}`) as Slot;
      const mode = REMINDER_MODE_VALUES.includes(args.mode as MedicationReminderMode)
        ? (args.mode as MedicationReminderMode)
        : 'strong';
      await updateReminderPeriodSetting(customSlot, {
        name,
        timeLocal: time,
        enabled: args.enabled !== false,
        isCustom: true,
        mode,
        escalate: defaultEscalate(),
      });
      try { await rescheduleMedicationReminders(); } catch { /* 兜底 */ }
      const undoId = registerAssistantUndo({
        label: `新增自定义时段「${name}」`,
        summary: `删除新建的自定义时段「${name}」`,
        async undo() {
          await deleteReminderPeriodSetting(customSlot);
          try { await rescheduleMedicationReminders(); } catch { /* 兜底 */ }
          return `已撤销新增，删除了自定义时段「${name}」`;
        },
      });
      const ui: AssistantCardBlock = {
        type: 'card',
        variant: 'medication',
        icon: 'bell',
        eyebrow: '自定义提醒时段',
        title: `已新增「${name}」`,
        badge: time,
        tone: 'success',
        body: `提醒时间 ${time} · ${MEDICATION_REMINDER_MODE_LABEL[mode]}`,
        undoId,
        undoLabel: '撤销新增',
      };
      return { ok: true, slot: customSlot, 已新增: `${name} (${time})`, undoId, ui };
    }

    // 2) 删除自定义时段
    if (action === 'delete_custom') {
      const slotKey = str(args.slot);
      const nameKey = str(args.name);
      const target = current.find((s) =>
        !SLOT_VALUES.includes(s.slot)
        && ((slotKey && s.slot === slotKey) || (nameKey && (s.name || '').includes(nameKey))),
      );
      if (!target) {
        return { ok: false, 提示: '没找到对应的自定义时段（内置早/中/晚/睡前时段不可删除，可关闭其开关）' };
      }
      const prevCopy = structuredClone(target);
      await deleteReminderPeriodSetting(target.slot);
      try { await rescheduleMedicationReminders(); } catch { /* 兜底 */ }
      const undoId = registerAssistantUndo({
        label: `删除自定义时段「${target.name || target.slot}」`,
        summary: `恢复自定义时段「${target.name || target.slot}」`,
        async undo() {
          await updateReminderPeriodSetting(prevCopy.slot, {
            name: prevCopy.name,
            timeLocal: prevCopy.timeLocal,
            extraTimes: prevCopy.extraTimes,
            enabled: prevCopy.enabled,
            isCustom: true,
            mode: prevCopy.mode,
            escalate: prevCopy.escalate,
          });
          try { await rescheduleMedicationReminders(); } catch { /* 兜底 */ }
          return `已恢复自定义时段「${prevCopy.name || prevCopy.slot}」`;
        },
      });
      const ui: AssistantCardBlock = {
        type: 'card',
        variant: 'medication',
        icon: 'trash',
        eyebrow: '自定义提醒时段',
        title: `已删除「${target.name || target.slot}」`,
        tone: 'warning',
        body: `原时间 ${target.timeLocal}，点下方可撤销恢复。`,
        undoId,
        undoLabel: '撤销删除',
      };
      return { ok: true, 已删除: target.name || target.slot, undoId, ui };
    }

    // 3) 更新已有时段（内置或自定义）
    const slotArg = str(args.slot);
    if (!slotArg) return { ok: false, 提示: '请指定要设置的时段（morning/noon/evening/bedtime/all 或自定义时段 ID）' };
    const matchedCustom = current.find((s) => s.slot === slotArg || (s.name && s.name === slotArg));
    const slots: Slot[] = slotArg === 'all'
      ? SLOT_VALUES
      : asSlot(slotArg)
        ? [asSlot(slotArg)!]
        : matchedCustom
          ? [matchedCustom.slot]
          : [];
    if (slots.length === 0) {
      return { ok: false, 提示: 'slot 要在 morning/noon/evening/bedtime/all 或已有自定义时段里选' };
    }

    const rawTime = str(args.time);
    const time = rawTime ? normalizeTimeHHmm(rawTime) : undefined;
    if (rawTime && !time) return { ok: false, 提示: '时间格式要是 HH:mm，比如 08:00 或 19:30' };

    const addExtraRaw = str(args.addExtraTime);
    const addExtra = addExtraRaw ? normalizeTimeHHmm(addExtraRaw) : undefined;
    if (addExtraRaw && !addExtra) return { ok: false, 提示: '额外时间点格式要是 HH:mm，比如 08:30' };

    const removeExtraRaw = str(args.removeExtraTime);
    const removeExtra = removeExtraRaw ? normalizeTimeHHmm(removeExtraRaw) : undefined;
    if (removeExtraRaw && !removeExtra) return { ok: false, 提示: '要移除的额外时间点格式要是 HH:mm' };

    let explicitExtraTimes: string[] | undefined;
    if (Array.isArray(args.extraTimes)) {
      explicitExtraTimes = [];
      for (const t of args.extraTimes) {
        const norm = normalizeTimeHHmm(str(t));
        if (!norm) return { ok: false, 提示: `无效的额外时间点：${String(t)}（应为 HH:mm）` };
        if (!explicitExtraTimes.includes(norm)) explicitExtraTimes.push(norm);
      }
    }

    const mode = REMINDER_MODE_VALUES.includes(args.mode as MedicationReminderMode)
      ? args.mode as MedicationReminderMode
      : undefined;
    const escalate = coerceEscalatePatch(args.escalate);
    const hasEnabled = typeof args.enabled === 'boolean';
    const nextName = typeof args.name === 'string' && args.name.trim() ? args.name.trim() : undefined;

    if (!time && !mode && Object.keys(escalate).length === 0 && !hasEnabled && !nextName && !addExtra && !removeExtra && explicitExtraTimes === undefined) {
      return { ok: false, 提示: '至少要提供 time、mode、escalate、enabled、name 或额外时间点中的一项' };
    }

    const changedSlots: Slot[] = [];
    const prevSnapshots: ReminderPeriodSetting[] = [];
    const diffLines: string[] = [];
    let saveWarning = false;

    for (const slot of slots) {
      const existing = current.find((s) => s.slot === slot);
      const base = existing?.escalate;
      if (existing) prevSnapshots.push(structuredClone(existing));
      const patch: ReminderPeriodSettingPatch = {};
      const slotName = existing?.name || SLOT_LABEL[slot] || slot;

      if (time) {
        patch.timeLocal = time;
        diffLines.push(`${slotName}时间：${existing?.timeLocal ?? '默认'} → ${time}`);
      }
      if (hasEnabled) {
        patch.enabled = args.enabled as boolean;
        diffLines.push(`${slotName}开关：${existing?.enabled === false ? '关闭' : '开启'} → ${patch.enabled ? '开启' : '关闭'}`);
      }
      if (nextName) {
        patch.name = nextName;
        diffLines.push(`${slotName}名称 → ${nextName}`);
      }
      if (explicitExtraTimes !== undefined) {
        patch.extraTimes = explicitExtraTimes;
        diffLines.push(`${slotName}额外时间 → ${explicitExtraTimes.join('、') || '空'}`);
      } else if (addExtra || removeExtra) {
        const set = new Set<string>(existing?.extraTimes ?? []);
        if (addExtra) {
          set.add(addExtra);
          diffLines.push(`${slotName}新增额外时间点 ${addExtra}`);
        }
        if (removeExtra) {
          set.delete(removeExtra);
          diffLines.push(`${slotName}移除额外时间点 ${removeExtra}`);
        }
        patch.extraTimes = [...set].sort();
      }
      if (mode) {
        patch.mode = mode;
        diffLines.push(`${slotName}方式 → ${MEDICATION_REMINDER_MODE_LABEL[mode]}`);
      }
      if (Object.keys(escalate).length > 0) {
        patch.escalate = {
          repeatEveryMin: escalate.repeatEveryMin ?? base?.repeatEveryMin ?? 10,
          maxRepeats: escalate.maxRepeats ?? base?.maxRepeats ?? 3,
          notifyCaregiverAfterMin: escalate.notifyCaregiverAfterMin ?? base?.notifyCaregiverAfterMin ?? 30,
        };
        diffLines.push(`${slotName}重复策略已更新`);
      }
      try {
        await updateReminderPeriodSetting(slot, patch);
        changedSlots.push(slot);
      } catch {
        saveWarning = true;
      }
    }

    let scheduleWarning = false;
    if (changedSlots.length > 0) {
      try { await rescheduleMedicationReminders(); } catch { scheduleWarning = true; }
    }
    let permissionWarning = false;
    if (mode && mode !== 'strong') {
      try { permissionWarning = await checkFullScreenAlarmCapability() === 'denied'; } catch { /* 网页端忽略 */ }
    }

    const label = slots.map((s) => current.find((c) => c.slot === s)?.name || SLOT_LABEL[s] || s).join('、');
    const warnings = [
      saveWarning ? '部分时段保存失败，请稍后重试。' : '',
      scheduleWarning ? '提醒已保存，但系统闹钟重排暂未完成，应用会自动重试。' : '',
      permissionWarning ? '系统尚未授予全屏提醒权限；到权限开放前，到点提醒可能降级为顶部通知。' : '',
    ].filter(Boolean);

    const undoId = changedSlots.length > 0 && prevSnapshots.length > 0
      ? registerAssistantUndo({
          label: `调整${label}整体提醒`,
          summary: diffLines.join('；'),
          async undo() {
            for (const snap of prevSnapshots) {
              await updateReminderPeriodSetting(snap.slot, {
                name: snap.name,
                timeLocal: snap.timeLocal,
                extraTimes: snap.extraTimes,
                enabled: snap.enabled,
                mode: snap.mode,
                escalate: snap.escalate,
              });
            }
            try { await rescheduleMedicationReminders(); } catch { /* 兜底 */ }
            return `已恢复${label}修改前的提醒设置`;
          },
        })
      : undefined;

    const ui: AssistantCardBlock = {
      type: 'card',
      variant: 'medication',
      icon: mode === undefined || mode === 'strong' ? 'bell' : 'bell-ring',
      eyebrow: `时段整体提醒 · ${label}`,
      title: `已更新${label}整体提醒`,
      badge: `${changedSlots.length} 个时段`,
      tone: warnings.length > 0 ? 'warning' : 'success',
      body: `${diffLines.join('\n')}${warnings.length > 0 ? `\n${warnings.join(' ')}` : ''}`,
      items: [],
      facts: [
        { label: '更新时段', value: `${changedSlots.length} 个` },
        { label: '保存异常', value: `${slots.length - changedSlots.length} 个` },
      ],
      undoId,
      undoLabel: '撤销本次修改',
    };
    return {
      ok: changedSlots.length > 0,
      已更新时段: changedSlots.map((s) => SLOT_LABEL[s] || s),
      失败时段: slots.filter((s) => !changedSlots.includes(s)).map((s) => SLOT_LABEL[s] || s),
      提示: warnings.length > 0 ? warnings.join(' ') : undefined,
      undoId,
      ui,
    };
  },
};

export const scheduleTools: readonly AssistantTool[] = [
  getTodayPlan,
  getDayPlan,
  getAdherenceReport,
  markMedication,
  setReminderTime,
  setReminderPeriodSettings,
];

export { PERIOD_SCOPE_VALUES, TIME_RE };
