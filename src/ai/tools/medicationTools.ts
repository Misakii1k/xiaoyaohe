import {
  listMeds,
  listRules,
  listRulesByMed,
  putRule,
  deleteRule,
  listReminderPeriodSettings,
  createMedicationBatch,
  getMed,
  putMed,
  saveMedicationProfile,
  undoInventoryOperation,
  softDeleteMed,
  restoreMed,
  recomputeReminderPeriodReviewState,
  MedicationBatchValidationError,
} from '../../db/local';
import {
  SLOT_LABEL,
  SLOTS,
  MEAL_LABEL,
  WEEKDAY_LABEL,
  MEDICATION_REMINDER_MODE_LABEL,
  defaultEscalate,
  formatMealRels,
  formatMealRelsBySlot,
  mealRelsFromBySlot,
  normalizeMealRels,
  normalizeMealRelsBySlot,
  type LocalDate,
  type MealRelsBySlot,
  type Medication,
  type MedicationReminderMode,
  type ReminderRule,
  type Slot,
} from '../../db/schema';
import { getMedicationExpiryLocalDate, isLocalDate, toLocalDate } from '../../domain/medicationSchedule';
import {
  classifyInventoryStatus,
  describeStock,
  estimateDailyConsumption,
  estimateDaysLeft,
  isInventoryNeedingRestock,
  roundStock,
  suggestStructuredDose,
} from '../../features/inventory';
import { rescheduleMedicationReminders } from '../../features/reminderScheduler';
import { createMedicationDraft, applyExplicitDose } from '../../domain/medicationDraft';
import { checkInteractions } from '../../data/drugInteractions';
import type {
  AssistantCardBlock,
  AssistantCardItem,
  AssistantCardItemStatus,
} from '../assistant';
import { registerAssistantUndo } from '../assistantUndo';
import {
  type AssistantTool,
  SLOT_VALUES,
  MEAL_REL_VALUES,
  REMINDER_MODE_VALUES,
  MEDICATION_SLOT_TO_TIME,
  str,
  asSlot,
  normalizeTimeHHmm,
  findMedByName,
  ambiguousMedMessage,
  describeMedForConfirm,
} from './toolTypes';

function parseSlotsArray(value: unknown): Slot[] {
  if (!Array.isArray(value)) return [];
  const unique = new Set<Slot>();
  for (const item of value) {
    const slot = asSlot(item);
    if (slot) unique.add(slot);
  }
  return SLOTS.filter((s) => unique.has(s));
}

function parseDaysOfWeek(value: unknown): number[] | undefined {
  if (!Array.isArray(value)) return undefined;
  const set = new Set<number>();
  for (const item of value) {
    const n = Number(item);
    if (Number.isInteger(n) && n >= 0 && n <= 6) set.add(n);
  }
  return [...set].sort((a, b) => a - b);
}

function formatDaysOfWeek(days: readonly number[] | undefined): string {
  if (!days || days.length === 0 || days.length === 7) return '每天';
  return `每周${days.map((d) => WEEKDAY_LABEL[d] ?? d).join('、')}`;
}

function parseCycleArg(value: unknown): {
  clear?: boolean;
  cycle?: { activeDays: number; restDays: number };
  cycleStartDate?: LocalDate;
} | undefined {
  if (value === null) return { clear: true };
  if (!value || typeof value !== 'object') return undefined;
  const raw = value as Record<string, unknown>;
  const activeDays = Math.floor(Number(raw.activeDays));
  const restDays = Math.floor(Number(raw.restDays));
  if (!Number.isFinite(activeDays) || activeDays < 1 || !Number.isFinite(restDays) || restDays < 0) {
    return undefined;
  }
  if (restDays === 0) return { clear: true };
  const startRaw = str(raw.startDate ?? raw.cycleStartDate);
  const cycleStartDate = isLocalDate(startRaw) ? startRaw : toLocalDate();
  return { cycle: { activeDays, restDays }, cycleStartDate };
}

function parseSlotTimes(value: unknown): Partial<Record<Slot, string>> {
  const out: Partial<Record<Slot, string>> = {};
  if (!value || typeof value !== 'object') return out;
  for (const [k, v] of Object.entries(value as Record<string, unknown>)) {
    const slot = asSlot(k);
    const time = typeof v === 'string' ? normalizeTimeHHmm(v) : undefined;
    if (slot && time) out[slot] = time;
  }
  return out;
}

function parseRuleEnabledMap(value: unknown): Partial<Record<Slot, boolean>> {
  const out: Partial<Record<Slot, boolean>> = {};
  if (!value || typeof value !== 'object') return out;
  for (const [k, v] of Object.entries(value as Record<string, unknown>)) {
    const slot = asSlot(k);
    if (slot && typeof v === 'boolean') out[slot] = v;
  }
  return out;
}

async function restoreMedicationSnapshot(
  prevMed: Medication,
  prevRules: readonly ReminderRule[],
  currentRulesAfterChange: readonly ReminderRule[],
  inventoryLogId?: string,
): Promise<void> {
  if (inventoryLogId) {
    const undoRes = await undoInventoryOperation(inventoryLogId);
    if (!undoRes.ok) {
      throw new Error(undoRes.message);
    }
  }
  // 恢复档案字段时始终保留数据库最新的库存与多日预扣账本，杜绝旧快照反盖库存。
  const latest = await getMed(prevMed.id);
  const restored = structuredClone(prevMed);
  if (latest) {
    restored.inventory = latest.inventory ? structuredClone(latest.inventory) : undefined;
    restored.preDeduction = latest.preDeduction ? structuredClone(latest.preDeduction) : undefined;
    restored.preDeductionsByDate = latest.preDeductionsByDate
      ? structuredClone(latest.preDeductionsByDate)
      : undefined;
    restored.lastPreDeductedAt = latest.lastPreDeductedAt;
  }
  await putMed(restored);
  const prevIds = new Set(prevRules.map((r) => r.id));
  for (const rule of currentRulesAfterChange) {
    if (!prevIds.has(rule.id)) {
      await deleteRule(rule.id);
    }
  }
  for (const rule of prevRules) {
    await putRule(structuredClone(rule));
  }
  try { await rescheduleMedicationReminders(); } catch { /* 兜底 */ }
  try { await recomputeReminderPeriodReviewState(); } catch { /* 兜底 */ }
}

interface MedPatchOutcome {
  changes: string[];
  prevMed: Medication;
  prevRules: ReminderRule[];
  afterRules: ReminderRule[];
  inventoryLogId?: string;
  error?: string;
}

async function applyMedicationPatch(
  med: Medication,
  args: Record<string, unknown>,
): Promise<MedPatchOutcome> {
  const prevMed = structuredClone(med);
  const prevRules = (await listRulesByMed(med.id)).map((r) => structuredClone(r));
  const changes: string[] = [];

  if (typeof args.name === 'string') {
    const newName = args.name.trim();
    if (newName && newName !== med.name) {
      const others = (await listMeds()).filter((m) => !m.deleted && m.id !== med.id);
      if (others.some((o) => o.name.trim().toLowerCase() === newName.toLowerCase())) {
        return { changes, prevMed, prevRules, afterRules: prevRules, error: `已经有叫「${newName}」的药了，不能重名` };
      }
      changes.push(`药名：${med.name} → ${newName}`);
      med.name = newName;
    }
  }

  if (typeof args.dosageText === 'string') {
    const next = args.dosageText.trim();
    if (next !== (med.dosageText || '')) {
      changes.push(`规格：${med.dosageText || '空'} → ${next || '空'}`);
      med.dosageText = next;
    }
  }

  if (typeof args.amountPerDose === 'string') {
    const newDose = args.amountPerDose.trim();
    if (newDose !== (med.amountPerDose || '')) {
      changes.push(`每次用量：${med.amountPerDose || '空'} → ${newDose || '空'}`);
      med.amountPerDose = newDose;
      if (newDose) {
        const parsed = suggestStructuredDose(newDose, med.inventory?.unit || med.doseUnit);
        if (parsed) {
          med.doseQuantity = parsed.quantity;
          med.doseUnit = parsed.unit;
          med.doseSourceText = newDose;
          med.doseReviewRequired = false;
          delete med.doseMigrationSuggestion;
        } else {
          delete med.doseQuantity;
          delete med.doseUnit;
          delete med.doseSourceText;
          med.doseReviewRequired = true;
        }
      } else {
        delete med.doseQuantity;
        delete med.doseUnit;
        delete med.doseSourceText;
        med.doseReviewRequired = false;
      }
    }
  }

  if (typeof args.doseQuantity === 'number' && Number.isFinite(args.doseQuantity) && args.doseQuantity > 0) {
    const unit = str(args.doseUnit) || med.doseUnit || med.inventory?.unit || '片';
    const prevText = med.doseQuantity ? `${med.doseQuantity}${med.doseUnit || ''}` : '未设';
    med.doseQuantity = roundStock(args.doseQuantity);
    med.doseUnit = unit;
    if (!med.amountPerDose) med.amountPerDose = `${med.doseQuantity}${unit}`;
    med.doseSourceText = med.amountPerDose;
    med.doseReviewRequired = false;
    delete med.doseMigrationSuggestion;
    changes.push(`结构化剂量：${prevText} → ${med.doseQuantity}${unit}`);
  } else if (typeof args.doseUnit === 'string' && args.doseUnit.trim() && args.doseUnit.trim() !== med.doseUnit) {
    const unit = args.doseUnit.trim();
    changes.push(`剂量单位：${med.doseUnit || '空'} → ${unit}`);
    med.doseUnit = unit;
  }

  if (typeof args.notes === 'string') {
    const nextNotes = args.notes.trim() || undefined;
    if ((med.notes || '') !== (nextNotes || '')) {
      changes.push(`备注：${med.notes || '空'} → ${nextNotes || '空'}`);
      med.notes = nextNotes;
    }
  }

  if (typeof args.expiryLocalDate === 'string') {
    const prevExpiry = getMedicationExpiryLocalDate(med) ?? '空';
    if (args.expiryLocalDate === '') {
      if (prevExpiry !== '空') {
        med.expiryLocalDate = undefined;
        delete med.expiryDate;
        changes.push(`过期日：${prevExpiry} → 空`);
      }
    } else if (/^\d{4}-\d{2}-\d{2}$/.test(args.expiryLocalDate)) {
      if (prevExpiry !== args.expiryLocalDate) {
        med.expiryLocalDate = args.expiryLocalDate as LocalDate;
        changes.push(`过期日：${prevExpiry} → ${args.expiryLocalDate}`);
      }
    }
  }

  if (typeof args.reminderMode === 'string' && REMINDER_MODE_VALUES.includes(args.reminderMode as MedicationReminderMode)) {
    const nextMode = args.reminderMode as MedicationReminderMode;
    if (med.reminderMode !== nextMode) {
      changes.push(`提醒方式：${MEDICATION_REMINDER_MODE_LABEL[med.reminderMode]} → ${MEDICATION_REMINDER_MODE_LABEL[nextMode]}`);
      med.reminderMode = nextMode;
    }
  }

  // 服药时段增删/覆盖
  let nextSlots: Slot[] | undefined;
  if (Array.isArray(args.slots)) {
    nextSlots = parseSlotsArray(args.slots);
  } else if (Array.isArray(args.addSlots) || Array.isArray(args.removeSlots)) {
    const set = new Set<Slot>(med.slots);
    for (const s of parseSlotsArray(args.addSlots)) set.add(s);
    for (const s of parseSlotsArray(args.removeSlots)) set.delete(s);
    nextSlots = SLOTS.filter((s) => set.has(s));
  }
  if (nextSlots) {
    const prevStr = med.slots.map((s) => SLOT_LABEL[s]).join('·') || '无';
    const nextStr = nextSlots.map((s) => SLOT_LABEL[s]).join('·') || '无';
    if (prevStr !== nextStr) {
      med.slots = nextSlots;
      changes.push(`服药时段：${prevStr} → ${nextStr}`);
    }
  }

  // 餐前/餐中/餐后
  if (args.mealRelsBySlot && typeof args.mealRelsBySlot === 'object') {
    const prevMeal = formatMealRelsBySlot(med.mealRelsBySlot, med.slots) || formatMealRels(med.mealRels) || '不限';
    const merged: MealRelsBySlot = { ...med.mealRelsBySlot };
    for (const [k, v] of Object.entries(args.mealRelsBySlot as Record<string, unknown>)) {
      const slot = asSlot(k);
      if (!slot) continue;
      const rels = normalizeMealRels(v);
      if (rels.length > 0) merged[slot] = rels;
      else delete merged[slot];
    }
    med.mealRelsBySlot = normalizeMealRelsBySlot(merged, med.slots);
    med.mealRels = mealRelsFromBySlot(med.mealRelsBySlot);
    const nextMeal = formatMealRelsBySlot(med.mealRelsBySlot, med.slots) || formatMealRels(med.mealRels) || '不限';
    if (prevMeal !== nextMeal) {
      changes.push(`进餐关系：${prevMeal} → ${nextMeal}`);
    }
  } else if (Array.isArray(args.mealRels)) {
    const prevMeal = formatMealRelsBySlot(med.mealRelsBySlot, med.slots) || formatMealRels(med.mealRels) || '不限';
    const rels = normalizeMealRels(args.mealRels);
    const bySlot: MealRelsBySlot = {};
    for (const s of med.slots) {
      if (rels.length > 0) bySlot[s] = [...rels];
    }
    med.mealRels = rels;
    med.mealRelsBySlot = bySlot;
    const nextMeal = formatMealRels(rels) || '不限';
    if (prevMeal !== nextMeal) {
      changes.push(`进餐关系：${prevMeal} → ${nextMeal}`);
    }
  }

  // 服药星期
  const parsedDays = parseDaysOfWeek(args.daysOfWeek);
  if (parsedDays !== undefined) {
    const prevDays = formatDaysOfWeek(med.daysOfWeek);
    const nextDays = formatDaysOfWeek(parsedDays);
    if (prevDays !== nextDays) {
      med.daysOfWeek = parsedDays;
      changes.push(`服药星期：${prevDays} → ${nextDays}`);
    }
  }

  // 库存属性：单位、包装量、低库存预警线（也可首次建库存）
  const invUnitArg = typeof args.inventoryUnit === 'string' ? args.inventoryUnit.trim() : undefined;
  const pkgQtyArg = typeof args.packageQuantity === 'number' && Number.isFinite(args.packageQuantity) && args.packageQuantity >= 0
    ? roundStock(args.packageQuantity)
    : undefined;
  const lowThresholdArg = typeof args.lowThreshold === 'number' && Number.isFinite(args.lowThreshold) && args.lowThreshold >= 0
    ? roundStock(args.lowThreshold)
    : undefined;
  const invRemainArg = typeof args.inventoryRemaining === 'number' && Number.isFinite(args.inventoryRemaining) && args.inventoryRemaining >= 0
    ? roundStock(args.inventoryRemaining)
    : undefined;

  let inventoryTouched = false;
  if (invUnitArg || pkgQtyArg !== undefined || lowThresholdArg !== undefined || invRemainArg !== undefined) {
    const prevInv = med.inventory;
    const baseInv = med.inventory
      ? { ...med.inventory }
      : { remaining: invRemainArg ?? 0, unit: invUnitArg || med.doseUnit || '片' };
    if (invUnitArg && invUnitArg !== baseInv.unit) {
      changes.push(`库存单位：${prevInv?.unit || '空'} → ${invUnitArg}`);
      baseInv.unit = invUnitArg;
      inventoryTouched = true;
    }
    if (invRemainArg !== undefined && invRemainArg !== prevInv?.remaining) {
      changes.push(`库存数量：${prevInv ? `${prevInv.remaining}${prevInv.unit}` : '未设'} → ${invRemainArg}${baseInv.unit}`);
      baseInv.remaining = invRemainArg;
      inventoryTouched = true;
    }
    if (pkgQtyArg !== undefined && pkgQtyArg !== prevInv?.packageQuantity) {
      changes.push(`单盒/瓶数量：${prevInv?.packageQuantity ?? '未设'} → ${pkgQtyArg || '清空'}`);
      baseInv.packageQuantity = pkgQtyArg > 0 ? pkgQtyArg : undefined;
      inventoryTouched = true;
    }
    if (lowThresholdArg !== undefined && lowThresholdArg !== prevInv?.lowThreshold) {
      changes.push(`低库存预警：${prevInv?.lowThreshold ?? '默认'} → ${lowThresholdArg > 0 ? `${lowThresholdArg}${baseInv.unit}` : '默认'}`);
      baseInv.lowThreshold = lowThresholdArg > 0 ? lowThresholdArg : undefined;
      inventoryTouched = true;
    }
    if (!prevInv) inventoryTouched = true;
    med.inventory = baseInv;
  }

  // 规则级变更：slotTimes / ruleEnabled / cycle / slots 同步
  const slotTimes = parseSlotTimes(args.slotTimes);
  const ruleEnabledMap = parseRuleEnabledMap(args.ruleEnabled);
  const cycleArg = args.cycle !== undefined ? parseCycleArg(args.cycle) : undefined;
  const rulesBySlot = new Map(prevRules.map((r) => [r.slot, r]));

  const ruleMutations: Array<() => Promise<void>> = [];

  // 如果传了 slotTimes 但该 slot 尚未在 med.slots 里，自动补上 slot
  for (const s of Object.keys(slotTimes) as Slot[]) {
    if (!med.slots.includes(s)) {
      med.slots = SLOTS.filter((slot) => med.slots.includes(slot) || slot === s);
      changes.push(`新增时段：${SLOT_LABEL[s]}`);
    }
  }

  // 1) 删除不再属于 med.slots 的旧规则
  for (const oldRule of prevRules) {
    if (!med.slots.includes(oldRule.slot)) {
      ruleMutations.push(() => deleteRule(oldRule.id));
    }
  }

  // 2) 创建或更新属于 med.slots 的规则
  const now = Date.now();
  let cycleChangedLogged = false;
  for (const slot of med.slots) {
    const existing = rulesBySlot.get(slot);
    const requestedTime = slotTimes[slot];
    const requestedEnabled = ruleEnabledMap[slot];
    if (!existing) {
      const timeLocal = requestedTime ?? MEDICATION_SLOT_TO_TIME[slot];
      const newRule: ReminderRule = {
        id: `rule-${med.id}-${slot}-${now}`,
        medId: med.id,
        slot,
        timeLocal,
        enabled: requestedEnabled ?? true,
        cycle: cycleArg?.cycle,
        cycleStartDate: cycleArg?.cycleStartDate,
        escalate: defaultEscalate(),
        updatedAt: now,
      };
      if (requestedTime) changes.push(`${SLOT_LABEL[slot]}时间：${timeLocal}`);
      ruleMutations.push(() => putRule(newRule));
      continue;
    }
    const nextRule: ReminderRule = { ...existing, updatedAt: now };
    let ruleDirty = false;
    if (requestedTime && requestedTime !== existing.timeLocal) {
      changes.push(`${SLOT_LABEL[slot]}时间：${existing.timeLocal} → ${requestedTime}`);
      nextRule.timeLocal = requestedTime;
      ruleDirty = true;
    }
    if (requestedEnabled !== undefined && requestedEnabled !== existing.enabled) {
      changes.push(`${SLOT_LABEL[slot]}提醒：${existing.enabled ? '开启' : '暂停'} → ${requestedEnabled ? '开启' : '暂停'}`);
      nextRule.enabled = requestedEnabled;
      ruleDirty = true;
    }
    if (cycleArg) {
      const prevCycleStr = existing.cycle ? `吃${existing.cycle.activeDays}天停${existing.cycle.restDays}天` : '每天';
      if (cycleArg.clear) {
        if (existing.cycle) {
          delete nextRule.cycle;
          delete nextRule.cycleStartDate;
          delete nextRule.cycleStartNeedsReview;
          ruleDirty = true;
          if (!cycleChangedLogged) {
            changes.push(`用药周期：${prevCycleStr} → 取消周期（恢复每天）`);
            cycleChangedLogged = true;
          }
        }
      } else if (cycleArg.cycle) {
        const nextCycleStr = `吃${cycleArg.cycle.activeDays}天停${cycleArg.cycle.restDays}天`;
        if (prevCycleStr !== nextCycleStr || nextRule.cycleStartDate !== cycleArg.cycleStartDate) {
          nextRule.cycle = { ...cycleArg.cycle };
          nextRule.cycleStartDate = cycleArg.cycleStartDate;
          delete nextRule.cycleStartNeedsReview;
          ruleDirty = true;
          if (!cycleChangedLogged) {
            changes.push(`用药周期：${prevCycleStr} → ${nextCycleStr}`);
            cycleChangedLogged = true;
          }
        }
      }
    }
    if (ruleDirty || changes.length > 0) {
      ruleMutations.push(() => putRule(nextRule));
    }
  }

  if (changes.length === 0) {
    return { changes, prevMed, prevRules, afterRules: prevRules };
  }

  let inventoryLogId: string | undefined;
  if (inventoryTouched) {
    const saved = await saveMedicationProfile(med, {
      isNew: false,
      expectedProfile: prevMed,
      expectedInventory: prevMed.inventory,
      inventorySource: 'ai',
      inventorySourceNote: 'AI小助手修改药品时更新库存',
    });
    inventoryLogId = saved.inventoryLog?.id;
  } else {
    await putMed(med);
  }
  for (const runMutation of ruleMutations) {
    try { await runMutation(); } catch { /* 单条规则同步失败由兜底处理 */ }
  }
  const afterRules = await listRulesByMed(med.id).catch(() => prevRules);
  return { changes, prevMed, prevRules, afterRules, inventoryLogId };
}

export const listMyMedications: AssistantTool = {
  name: 'list_my_medications',
  label: '查询药品清单',
  risk: 'read',
  description: '查询登记过的所有药：名字、规格、每次用量、提醒时段与精确时间、餐前餐后、服药星期、周期用药、日均消耗、剩余库存与预警线、过期日，以及各时段整体提醒的设置。默认静默返回数据不弹卡片，方便回答单药问答、计算或改药前核对；只有用户明确要浏览「全部药品」或「全部库存列表」时，才传 showCard=true 展示「我的药物」卡片。',
  parameters: {
    type: 'object',
    properties: {
      showCard: {
        type: 'boolean',
        description: '是否在界面展示「我的药物」全量卡片，默认 false。仅在用户明确要求查看全部药品或全部库存清单时传 true。',
      },
    },
    additionalProperties: false,
  },
  async run(args) {
    const showCard = args.showCard === true;
    const [allMeds, rules, periodSettings] = await Promise.all([
      listMeds(true),
      listRules(),
      listReminderPeriodSettings(),
    ]);
    const meds = allMeds.filter((m) => !m.deleted);
    const deletedCount = allMeds.length - meds.length;

    let ui: AssistantCardBlock | undefined;
    if (showCard) {
      const medicationRows = meds.map((med): AssistantCardItem => {
        const medRules = rules.filter((r) => r.medId === med.id && !r.deleted && r.enabled);
        const inventoryStatus = classifyInventoryStatus(med, medRules);
        const stock = describeStock(med, medRules);
        const inventoryLabel = stock.remaining == null
          ? '未设置库存'
          : stock.remaining <= 0
            ? '库存已空'
            : stock.daysLeft != null && stock.daysLeft <= 7
              ? `约 ${stock.daysLeft} 天用量（剩 ${stock.remaining}${stock.unit}）`
              : `库存 ${stock.remaining}${stock.unit}`;
        const status: AssistantCardItemStatus = inventoryStatus === 'empty' || inventoryStatus === 'low' || inventoryStatus === 'days_low'
          ? 'warning'
          : inventoryStatus === 'ok'
            ? 'success'
            : 'muted';
        const reminderTimes = medRules.map((r) => r.timeLocal).slice(0, 2).join(' · ');
        return {
          title: med.name,
          subtitle: [med.dosageText, med.amountPerDose ? `每次 ${med.amountPerDose}` : '', reminderTimes].filter(Boolean).join(' · '),
          meta: inventoryLabel,
          status,
          statusLabel: status === 'warning' ? '需补充' : status === 'success' ? '正常' : '未设置',
          icon: 'pill',
        };
      });
      const attentionCount = medicationRows.filter((row) => row.status === 'warning').length;
      const hiddenMedicationCount = Math.max(0, medicationRows.length - 8);
      const needsReview = periodSettings.filter((s) => s.state === 'needs-review');
      ui = {
        type: 'card',
        variant: 'inventory',
        icon: 'box',
        eyebrow: `药箱 · ${medicationRows.length} 种药物`,
        title: medicationRows.length > 0 ? '我的药物' : '还没有登记药物',
        badge: attentionCount > 0 ? `${attentionCount} 项需补充` : '状态正常',
        tone: attentionCount > 0 ? 'warning' : 'neutral',
        body: medicationRows.length > 0
          ? `每张药物条目显示规格、提醒时间和库存状态。${hiddenMedicationCount > 0 ? ` 还有 ${hiddenMedicationCount} 种药物未展开。` : ''}${needsReview.length > 0 ? ` 另有 ${needsReview.length} 个时段整体提醒待复核。` : ''}`
          : '可以先添加药物，再通过助手整理服药安排。',
        items: medicationRows.slice(0, 8),
        facts: [
          { label: '药物数', value: `${medicationRows.length} 种` },
          { label: '需留意', value: `${attentionCount} 项` },
          { label: '时段提醒', value: `${periodSettings.length} 个时段` },
        ],
      };
    }

    const details = meds.map((med) => {
      const medRules = rules.filter((r) => r.medId === med.id && !r.deleted);
      const enabledRules = medRules.filter((r) => r.enabled);
      const daily = estimateDailyConsumption(med, enabledRules);
      const daysLeft = med.inventory && med.inventory.remaining <= 0 && daily > 0
        ? 0
        : estimateDaysLeft(med, enabledRules);
      const unit = med.inventory?.unit || med.doseUnit || '';
      const cycleRule = medRules.find((r) => r.cycle);
      return {
        medId: med.id,
        药名: med.name,
        规格: med.dosageText || undefined,
        每次用量: med.amountPerDose || undefined,
        日均消耗: daily > 0 ? `${daily}${unit}/天` : undefined,
        提醒: medRules.map((r) => `${SLOT_LABEL[r.slot]} ${r.timeLocal}${r.enabled ? '' : '（已暂停）'}`),
        进餐关系: formatMealRelsBySlot(med.mealRelsBySlot, med.slots) || formatMealRels(med.mealRels) || '不限',
        服药星期: formatDaysOfWeek(med.daysOfWeek),
        用药周期: cycleRule?.cycle ? `吃${cycleRule.cycle.activeDays}天停${cycleRule.cycle.restDays}天（起始 ${cycleRule.cycleStartDate ?? '未设'}）` : undefined,
        提醒方式: MEDICATION_REMINDER_MODE_LABEL[med.reminderMode],
        剩余数量: med.inventory ? `${med.inventory.remaining}${med.inventory.unit || ''}` : undefined,
        单盒数量: med.inventory?.packageQuantity,
        低库存预警: med.inventory?.lowThreshold,
        大约还够吃: daysLeft != null ? `${daysLeft} 天` : undefined,
        是否需补充: isInventoryNeedingRestock(med, enabledRules),
        过期日: getMedicationExpiryLocalDate(med) ?? undefined,
        备注: med.notes || undefined,
      };
    });
    return {
      ...(ui ? { ui } : {}),
      药物: details,
      回收站已删药品数: deletedCount,
      时段提醒设置: periodSettings.map((s) => ({
        slot: s.slot,
        时段: s.name || SLOT_LABEL[s.slot] || s.slot,
        开启: s.enabled !== false,
        整体时间: s.timeLocal,
        额外时间点: s.extraTimes ?? [],
        提醒方式: MEDICATION_REMINDER_MODE_LABEL[s.mode],
        状态: s.state === 'needs-review' ? '待复核' : '正常',
        重复策略: s.escalate.repeatEveryMin > 0
          ? `每 ${s.escalate.repeatEveryMin} 分钟重推（最多 ${s.escalate.maxRepeats} 次${s.escalate.notifyCaregiverAfterMin > 0 ? `；${s.escalate.notifyCaregiverAfterMin} 分钟后通知照护者` : ''}）`
          : '不重推',
      })),
    };
  },
};

export const listDeletedMedications: AssistantTool = {
  name: 'list_deleted_medications',
  label: '查看已删除药品',
  risk: 'read',
  description: '查询回收站里已软删除的药品列表，方便确认并恢复误删的药品。',
  parameters: { type: 'object', properties: {}, additionalProperties: false },
  async run() {
    const deleted = (await listMeds(true)).filter((m) => Boolean(m.deleted));
    const items: AssistantCardItem[] = deleted.slice(0, 8).map((med) => ({
      title: med.name,
      subtitle: [med.dosageText, med.amountPerDose ? `每次 ${med.amountPerDose}` : ''].filter(Boolean).join(' · ') || '已停用提醒',
      status: 'muted',
      statusLabel: '可恢复',
      icon: 'trash',
    }));
    const ui: AssistantCardBlock = {
      type: 'card',
      variant: 'medication',
      icon: 'trash',
      eyebrow: `回收站 · ${deleted.length} 种已删药物`,
      title: deleted.length > 0 ? '已删除的药品' : '回收站是空的',
      badge: `${deleted.length} 种`,
      tone: 'neutral',
      body: deleted.length > 0
        ? '提供药名后，可将误删的药品及提醒一并恢复。'
        : '目前没有已删除的药品记录。',
      items,
    };
    return {
      ok: true,
      数量: deleted.length,
      已删药品: deleted.map((m) => ({ medId: m.id, 药名: m.name, 规格: m.dosageText || undefined })),
      ui,
    };
  },
};

export const restoreMedication: AssistantTool = {
  name: 'restore_medication',
  label: '恢复已删除药品',
  risk: 'low',
  description: '把已软删除的药品及其原提醒规则恢复回药箱，并重新安排闹钟提醒。',
  parameters: {
    type: 'object',
    properties: {
      medName: { type: 'string', description: '要恢复的药名，可以是部分名字' },
    },
    required: ['medName'],
    additionalProperties: false,
  },
  confirm(args) {
    return `恢复已删除的药品「${str(args.medName)}」及其原有提醒？`;
  },
  async run(args) {
    const name = str(args.medName);
    const { med, matches, ambiguous } = await findMedByName(name, { deletedOnly: true });
    if (ambiguous) return ambiguousMedMessage(name, matches);
    if (!med) return { ok: false, 提示: `回收站里没找到叫「${name}」的已删药品` };

    const restored = await restoreMed(med.id);
    if (!restored) return { ok: false, 提示: `恢复「${med.name}」失败` };
    try { await rescheduleMedicationReminders(); } catch { /* 兜底 */ }
    try { await recomputeReminderPeriodReviewState(); } catch { /* 兜底 */ }

    const undoId = registerAssistantUndo({
      label: `恢复药品「${restored.name}」`,
      summary: `把「${restored.name}」重新移回回收站`,
      async undo() {
        await softDeleteMed(restored.id);
        try { await rescheduleMedicationReminders(); } catch { /* 兜底 */ }
        try { await recomputeReminderPeriodReviewState(); } catch { /* 兜底 */ }
        return `已撤销恢复，「${restored.name}」已重新移回回收站`;
      },
    });

    const ui: AssistantCardBlock = {
      type: 'card',
      variant: 'medication',
      icon: 'check',
      eyebrow: '已恢复药品',
      title: restored.name,
      tone: 'success',
      body: `已从回收站恢复：${describeMedForConfirm(restored)}`,
      undoId,
      undoLabel: '撤销恢复',
    };
    return { ok: true, 已恢复: `「${restored.name}」已恢复到药箱`, medId: restored.id, undoId, ui };
  },
};

export const addMedication: AssistantTool = {
  name: 'add_medication',
  label: '新增药品',
  risk: 'low',
  description: '在药箱里新增一种药。必填药名；可填规格、每次用量、提醒时段、各时段自定义时间、餐前餐后、服药星期、周期用药、过期日、提醒方式、初始库存、单盒数量与低库存预警线。',
  parameters: {
    type: 'object',
    properties: {
      name: { type: 'string', description: '药品名', maxLength: 120 },
      dosageText: { type: 'string', description: '规格，如 "5mg/片"', maxLength: 80 },
      amountPerDose: { type: 'string', description: '每次用量文本，如 "1片" / "半片" / "2喷"', maxLength: 40 },
      slots: {
        type: 'array',
        items: { type: 'string', enum: SLOT_VALUES },
        description: '提醒时段，多选；不传则不建提醒',
        maxItems: 4,
      },
      slotTimes: {
        type: 'object',
        description: '可选，按时段指定精确时间 HH:mm，如 { "morning": "07:30", "evening": "19:30" }',
      },
      mealRels: {
        type: 'array',
        items: { type: 'string', enum: MEAL_REL_VALUES },
        description: '与进餐关系：before=餐前 / with=餐中 / after=餐后',
      },
      daysOfWeek: {
        type: 'array',
        items: { type: 'integer', minimum: 0, maximum: 6 },
        description: '服药星期 [0..6]（0=周日）；空数组或不传=每天',
      },
      cycle: {
        type: 'object',
        description: '可选周期用药，如 { activeDays: 21, restDays: 7, startDate: "2026-12-01" }',
        properties: {
          activeDays: { type: 'integer', minimum: 1 },
          restDays: { type: 'integer', minimum: 0 },
          startDate: { type: 'string' },
        },
      },
      reminderMode: { type: 'string', enum: REMINDER_MODE_VALUES },
      expiryLocalDate: { type: 'string', description: '过期日 YYYY-MM-DD', pattern: '^\\d{4}-\\d{2}-\\d{2}$' },
      inventoryRemaining: { type: 'number', description: '初始库存数量', minimum: 0 },
      inventoryUnit: { type: 'string', description: '库存单位，如 片/粒/袋/mL', maxLength: 12 },
      packageQuantity: { type: 'number', description: '单盒/单瓶标称数量', minimum: 0 },
      lowThreshold: { type: 'number', description: '低库存预警数量', minimum: 0 },
      notes: { type: 'string', description: '可选备注', maxLength: 200 },
    },
    required: ['name'],
    additionalProperties: false,
  },
  confirm(args) {
    const name = str(args.name);
    const slots = parseSlotsArray(args.slots);
    const slotText = slots.length > 0 ? slots.map((s) => SLOT_LABEL[s]).join('·') : '不建提醒';
    const inv = typeof args.inventoryRemaining === 'number'
      ? `初始库存 ${args.inventoryRemaining}${str(args.inventoryUnit) || ''}`
      : '不设库存';
    return `新增药品「${name}」（${slotText}，${inv}）？`;
  },
  async run(args) {
    const name = str(args.name);
    if (!name) return { ok: false, 提示: '请提供药品名称' };
    const existing = await listMeds();
    const dup = existing.find((m) => !m.deleted && m.name.trim().toLowerCase() === name.toLowerCase());
    if (dup) return { ok: false, 提示: `已经有一种叫「${dup.name}」的药了，要不要直接改它？` };

    const slots = parseSlotsArray(args.slots);
    const slotTimes = parseSlotTimes(args.slotTimes);
    const mealRels = normalizeMealRels(args.mealRels);
    const mealRelsBySlot: MealRelsBySlot = {};
    for (const s of slots) {
      if (mealRels.length > 0) mealRelsBySlot[s] = [...mealRels];
    }
    const daysOfWeek = parseDaysOfWeek(args.daysOfWeek) ?? [];
    const cycleArg = parseCycleArg(args.cycle);
    const expiry = str(args.expiryLocalDate);

    const draft = createMedicationDraft({
      sourceKind: 'manual',
      medication: {
        name,
        dosageText: str(args.dosageText),
        amountPerDose: str(args.amountPerDose),
        slots,
        mealRels,
        mealRelsBySlot,
        daysOfWeek,
        reminderMode: REMINDER_MODE_VALUES.includes(args.reminderMode as MedicationReminderMode)
          ? (args.reminderMode as MedicationReminderMode)
          : 'strong',
        expiryLocalDate: isLocalDate(expiry) ? expiry : undefined,
        notes: str(args.notes) || undefined,
      },
    });
    applyExplicitDose(draft);
    if (
      typeof args.inventoryRemaining === 'number' && args.inventoryRemaining >= 0
      || typeof args.packageQuantity === 'number'
      || typeof args.lowThreshold === 'number'
    ) {
      const unit = str(args.inventoryUnit) || draft.medication.doseUnit || '片';
      draft.medication.inventory = {
        remaining: typeof args.inventoryRemaining === 'number' ? roundStock(args.inventoryRemaining) : 0,
        unit,
        packageQuantity: typeof args.packageQuantity === 'number' && args.packageQuantity > 0 ? roundStock(args.packageQuantity) : undefined,
        lowThreshold: typeof args.lowThreshold === 'number' && args.lowThreshold > 0 ? roundStock(args.lowThreshold) : undefined,
      };
    }
    draft.rules = slots.map((slot) => ({
      id: `rule-${draft.id}-${slot}`,
      slot,
      timeLocal: slotTimes[slot] ?? MEDICATION_SLOT_TO_TIME[slot],
      enabled: true,
      cycle: cycleArg?.cycle,
      cycleStartDate: cycleArg?.cycleStartDate,
    }));
    try {
      const result = await createMedicationBatch([draft]);
      try { await rescheduleMedicationReminders(); } catch { /* 兜底 */ }
      try { await recomputeReminderPeriodReviewState(); } catch { /* 兜底 */ }
      const createdId = result.medIds[0];
      const created = createdId ? await getMed(createdId) : undefined;
      const summary = created ? describeMedForConfirm(created) : name;

      const undoId = createdId
        ? registerAssistantUndo({
            label: `新增药品「${name}」`,
            summary: `撤回新增「${name}」`,
            async undo() {
              await softDeleteMed(createdId);
              try { await rescheduleMedicationReminders(); } catch { /* 兜底 */ }
              try { await recomputeReminderPeriodReviewState(); } catch { /* 兜底 */ }
              return `已撤销新增，移除了「${name}」`;
            },
          })
        : undefined;

      const ui: AssistantCardBlock = {
        type: 'card',
        variant: 'medication',
        icon: 'pill',
        eyebrow: '已新增药品',
        title: name,
        tone: 'success',
        body: summary,
        facts: [
          { label: '提醒时段', value: slots.length > 0 ? slots.map((s) => SLOT_LABEL[s]).join('·') : '未建提醒' },
          { label: '库存', value: draft.medication.inventory ? `${draft.medication.inventory.remaining}${draft.medication.inventory.unit}` : '未设置' },
        ],
        undoId,
        undoLabel: '撤销新增',
      };
      return {
        ok: true,
        已新增: `「${name}」已加入药箱`,
        medId: createdId,
        undoId,
        ui,
      };
    } catch (error) {
      if (error instanceof MedicationBatchValidationError) {
        const messages = [...error.draftErrors.values()].flat().map((e) => e.message);
        return { ok: false, 提示: `校验未通过：${messages.join('；') || '请检查填写'}` };
      }
      const msg = error instanceof Error ? error.message : String(error);
      return { ok: false, 提示: `新增失败：${msg}` };
    }
  },
};

export const updateMedication: AssistantTool = {
  name: 'update_medication',
  label: '修改药品信息',
  risk: 'low',
  description: '修改一种已存在药品的任意档案或计划字段：药名、规格、每次用量与结构化剂量、备注、过期日、服药时段（覆盖/增/删）、各时段提醒时间、餐前/餐中/餐后、服药星期、周期用药、提醒方式、单时段规则启停，以及库存单位/单盒数量/低库存预警线。支持一键撤销。',
  parameters: {
    type: 'object',
    properties: {
      medName: { type: 'string', description: '药名，可以是部分名字' },
      name: { type: 'string', description: '新药名（不改则不传）', maxLength: 120 },
      dosageText: { type: 'string', description: '新规格，如 "5mg/片"', maxLength: 80 },
      amountPerDose: { type: 'string', description: '新每次用量文本，如 "1片" / "半片"', maxLength: 40 },
      doseQuantity: { type: 'number', description: '明确的结构化单次剂量数值，如 0.5 / 1 / 2', minimum: 0 },
      doseUnit: { type: 'string', description: '剂量单位，如 片/粒/mL', maxLength: 12 },
      slots: {
        type: 'array',
        items: { type: 'string', enum: SLOT_VALUES },
        description: '覆盖全部服药时段，如 ["morning","evening"]；只想增删时改用 addSlots/removeSlots',
        maxItems: 4,
      },
      addSlots: {
        type: 'array',
        items: { type: 'string', enum: SLOT_VALUES },
        description: '在现有时段基础上新增时段',
        maxItems: 4,
      },
      removeSlots: {
        type: 'array',
        items: { type: 'string', enum: SLOT_VALUES },
        description: '从现有时段中移除时段',
        maxItems: 4,
      },
      slotTimes: {
        type: 'object',
        description: '按时段设置提醒时间 HH:mm，如 { "morning": "08:30" }',
      },
      ruleEnabled: {
        type: 'object',
        description: '按时段开启或暂停该药提醒，如 { "noon": false }',
      },
      mealRels: {
        type: 'array',
        items: { type: 'string', enum: MEAL_REL_VALUES },
        description: '统一设置各时段的进餐关系（空数组=不限）',
      },
      mealRelsBySlot: {
        type: 'object',
        description: '按时段分别设置进餐关系，如 { "morning": ["before"], "evening": ["after"] }',
      },
      daysOfWeek: {
        type: 'array',
        items: { type: 'integer', minimum: 0, maximum: 6 },
        description: '服药星期 [0..6]（0=周日）；空数组=每天',
      },
      cycle: {
        description: '周期用药对象 { activeDays, restDays, startDate? }，传 null 取消周期恢复每天',
      },
      reminderMode: { type: 'string', enum: REMINDER_MODE_VALUES },
      inventoryUnit: { type: 'string', description: '设置或修正库存单位，如 片/粒/袋', maxLength: 12 },
      inventoryRemaining: { type: 'number', description: '可选，直接设库存数量', minimum: 0 },
      packageQuantity: { type: 'number', description: '单盒/单瓶标称数量，0 表示清空', minimum: 0 },
      lowThreshold: { type: 'number', description: '低库存预警线，0 表示恢复默认', minimum: 0 },
      notes: { type: 'string', description: '新备注；传空字符串等价于清空', maxLength: 200 },
      expiryLocalDate: { type: 'string', description: '过期日 YYYY-MM-DD；传空字符串清空', pattern: '^\\d{4}-\\d{2}-\\d{2}$|^$' },
    },
    required: ['medName'],
    additionalProperties: false,
  },
  confirm(args) {
    const name = str(args.medName);
    const changes: string[] = [];
    if (typeof args.name === 'string' && args.name.trim()) changes.push(`改名→${args.name.trim()}`);
    if (typeof args.dosageText === 'string') changes.push(`规格→${args.dosageText || '空'}`);
    if (typeof args.amountPerDose === 'string') changes.push(`每次用量→${args.amountPerDose || '空'}`);
    if (Array.isArray(args.slots)) changes.push(`时段→${parseSlotsArray(args.slots).map((s) => SLOT_LABEL[s]).join('·') || '无'}`);
    if (Array.isArray(args.addSlots)) changes.push(`新增时段→${parseSlotsArray(args.addSlots).map((s) => SLOT_LABEL[s]).join('·')}`);
    if (Array.isArray(args.removeSlots)) changes.push(`移除时段→${parseSlotsArray(args.removeSlots).map((s) => SLOT_LABEL[s]).join('·')}`);
    if (args.slotTimes && typeof args.slotTimes === 'object') changes.push(`调整提醒时间`);
    if (Array.isArray(args.mealRels)) changes.push(`进餐关系→${formatMealRels(normalizeMealRels(args.mealRels)) || '不限'}`);
    if (args.mealRelsBySlot && typeof args.mealRelsBySlot === 'object') changes.push(`更新分时段进餐关系`);
    if (Array.isArray(args.daysOfWeek)) changes.push(`服药星期→${formatDaysOfWeek(parseDaysOfWeek(args.daysOfWeek))}`);
    if (args.cycle !== undefined) changes.push(args.cycle === null ? '取消周期用药' : '更新周期用药');
    if (typeof args.reminderMode === 'string' && REMINDER_MODE_VALUES.includes(args.reminderMode as MedicationReminderMode)) {
      changes.push(`提醒方式→${MEDICATION_REMINDER_MODE_LABEL[args.reminderMode as MedicationReminderMode]}`);
    }
    if (typeof args.inventoryUnit === 'string') changes.push(`库存单位→${args.inventoryUnit}`);
    if (typeof args.packageQuantity === 'number') changes.push(`单盒数量→${args.packageQuantity}`);
    if (typeof args.lowThreshold === 'number') changes.push(`低库存预警→${args.lowThreshold}`);
    if (typeof args.notes === 'string') changes.push(`备注→${args.notes || '空'}`);
    if (typeof args.expiryLocalDate === 'string') changes.push(`过期日→${args.expiryLocalDate || '空'}`);
    if (changes.length === 0) return `确认更新「${name}」的字段？`;
    return `把「${name}」更新为：\n${changes.join('；\n')}？`;
  },
  async run(args) {
    const name = str(args.medName);
    const updatableKeys = [
      'name', 'dosageText', 'amountPerDose', 'doseQuantity', 'doseUnit',
      'slots', 'addSlots', 'removeSlots', 'slotTimes', 'ruleEnabled',
      'mealRels', 'mealRelsBySlot', 'daysOfWeek', 'cycle', 'reminderMode',
      'inventoryUnit', 'inventoryRemaining', 'packageQuantity', 'lowThreshold',
      'notes', 'expiryLocalDate',
    ];
    if (!updatableKeys.some((k) => args[k] !== undefined)) {
      return { ok: false, 提示: '没有要更新的字段' };
    }
    const { med, matches, ambiguous } = await findMedByName(name);
    if (ambiguous) return ambiguousMedMessage(name, matches);
    if (!med) return { ok: false, 提示: `没找到叫「${name}」的药` };

    const outcome = await applyMedicationPatch(med, args);
    if (outcome.error) return { ok: false, 提示: outcome.error };
    if (outcome.changes.length === 0) {
      return { ok: false, 提示: '没有要更新的字段（新值与当前一致）' };
    }

    try { await rescheduleMedicationReminders(); } catch { /* 兜底 */ }
    try { await recomputeReminderPeriodReviewState(); } catch { /* 兜底 */ }

    const undoId = registerAssistantUndo({
      label: `修改「${med.name}」`,
      summary: outcome.changes.join('；'),
      async undo() {
        await restoreMedicationSnapshot(outcome.prevMed, outcome.prevRules, outcome.afterRules, outcome.inventoryLogId);
        return `已将「${outcome.prevMed.name}」恢复到修改前的设置`;
      },
    });

    const ui: AssistantCardBlock = {
      type: 'card',
      variant: 'medication',
      icon: 'pill',
      eyebrow: '已更新药品',
      title: med.name,
      tone: 'success',
      body: outcome.changes.join('\n'),
      undoId,
      undoLabel: '撤销本次修改',
    };
    return {
      ok: true,
      已更新: `「${med.name}」字段已修改：${outcome.changes.join('；')}`,
      改动: outcome.changes,
      undoId,
      ui,
    };
  },
};

export const batchUpdateMedications: AssistantTool = {
  name: 'batch_update_medications',
  label: '批量调整多种药品计划',
  risk: 'high',
  description: '一次性批量修改多种药品的通用属性（如把所有晚上的药都改为餐后服、统一设置低库存预警线或服药星期、批量增删时段）。属于高风险批量操作，执行前必定弹出确认窗，执行后支持一键整批撤销。',
  parameters: {
    type: 'object',
    properties: {
      medNames: {
        type: 'array',
        items: { type: 'string' },
        description: '目标药名列表；若传 filterSlot 或 applyToAll 可省略',
      },
      filterSlot: {
        type: 'string',
        enum: SLOT_VALUES,
        description: '按时段筛选目标药，例如 evening 表示所有晚上吃的药',
      },
      applyToAll: {
        type: 'boolean',
        description: '设为 true 时对药箱中全部在用药品生效',
      },
      patch: {
        type: 'object',
        description: '要统一应用的改动字段（支持 mealRels / daysOfWeek / addSlots / removeSlots / slotTimes / ruleEnabled / reminderMode / lowThreshold / notes）',
        properties: {
          mealRels: { type: 'array', items: { type: 'string', enum: MEAL_REL_VALUES } },
          daysOfWeek: { type: 'array', items: { type: 'integer', minimum: 0, maximum: 6 } },
          addSlots: { type: 'array', items: { type: 'string', enum: SLOT_VALUES } },
          removeSlots: { type: 'array', items: { type: 'string', enum: SLOT_VALUES } },
          slotTimes: { type: 'object' },
          ruleEnabled: { type: 'object' },
          reminderMode: { type: 'string', enum: REMINDER_MODE_VALUES },
          lowThreshold: { type: 'number', minimum: 0 },
          notes: { type: 'string', maxLength: 200 },
        },
        additionalProperties: false,
      },
    },
    required: ['patch'],
    additionalProperties: false,
  },
  confirm(args) {
    const names = Array.isArray(args.medNames) ? (args.medNames as unknown[]).map(str).filter(Boolean) : [];
    const filterSlot = asSlot(args.filterSlot);
    const scope = names.length > 0
      ? `指定的 ${names.length} 种药（${names.join('、')}）`
      : filterSlot
        ? `所有${SLOT_LABEL[filterSlot]}服用的药`
        : args.applyToAll
          ? '药箱里全部药品'
          : '选中的药品';
    const patch = (args.patch && typeof args.patch === 'object') ? (args.patch as Record<string, unknown>) : {};
    const parts: string[] = [];
    if (Array.isArray(patch.mealRels)) parts.push(`进餐关系→${formatMealRels(normalizeMealRels(patch.mealRels)) || '不限'}`);
    if (Array.isArray(patch.daysOfWeek)) parts.push(`服药星期→${formatDaysOfWeek(parseDaysOfWeek(patch.daysOfWeek))}`);
    if (Array.isArray(patch.addSlots)) parts.push(`新增时段→${parseSlotsArray(patch.addSlots).map((s) => SLOT_LABEL[s]).join('·')}`);
    if (Array.isArray(patch.removeSlots)) parts.push(`移除时段→${parseSlotsArray(patch.removeSlots).map((s) => SLOT_LABEL[s]).join('·')}`);
    if (patch.slotTimes) parts.push('统一调整提醒时间');
    if (patch.ruleEnabled) parts.push('批量开关时段提醒');
    if (typeof patch.reminderMode === 'string' && REMINDER_MODE_VALUES.includes(patch.reminderMode as MedicationReminderMode)) {
      parts.push(`提醒方式→${MEDICATION_REMINDER_MODE_LABEL[patch.reminderMode as MedicationReminderMode]}`);
    }
    if (typeof patch.lowThreshold === 'number') parts.push(`低库存预警→${patch.lowThreshold}`);
    if (typeof patch.notes === 'string') parts.push(`备注→${patch.notes || '空'}`);
    return `确认批量修改${scope}：\n${parts.join('、') || '应用计划改动'}？`;
  },
  async run(args) {
    const patch = args.patch && typeof args.patch === 'object' ? (args.patch as Record<string, unknown>) : null;
    if (!patch || Object.keys(patch).length === 0) {
      return { ok: false, 提示: '请提供要批量修改的字段（patch）' };
    }
    const allMeds = await listMeds();
    const names = Array.isArray(args.medNames) ? (args.medNames as unknown[]).map(str).filter(Boolean) : [];
    const filterSlot = asSlot(args.filterSlot);
    let targets: Medication[] = [];
    if (names.length > 0) {
      for (const name of names) {
        const { med, matches, ambiguous } = await findMedByName(name);
        if (ambiguous) return ambiguousMedMessage(name, matches);
        if (med && !targets.some((t) => t.id === med.id)) targets.push(med);
      }
    } else if (filterSlot) {
      targets = allMeds.filter((m) => m.slots.includes(filterSlot));
    } else if (args.applyToAll) {
      targets = [...allMeds];
    }
    if (targets.length === 0) {
      return { ok: false, 提示: '没有找到符合条件的药品' };
    }

    const snapshots: Array<{
      prevMed: Medication;
      prevRules: ReminderRule[];
      afterRules: ReminderRule[];
      inventoryLogId?: string;
    }> = [];
    const cardItems: AssistantCardItem[] = [];
    for (const med of targets) {
      const outcome = await applyMedicationPatch(med, patch);
      if (outcome.error || outcome.changes.length === 0) continue;
      snapshots.push({
        prevMed: outcome.prevMed,
        prevRules: outcome.prevRules,
        afterRules: outcome.afterRules,
        inventoryLogId: outcome.inventoryLogId,
      });
      cardItems.push({
        title: med.name,
        subtitle: outcome.changes.join('；'),
        status: 'success',
        statusLabel: '已更新',
        icon: 'pill',
      });
    }
    if (snapshots.length === 0) {
      return { ok: false, 提示: '目标药品已经是该设置，未产生实际改动' };
    }

    try { await rescheduleMedicationReminders(); } catch { /* 兜底 */ }
    try { await recomputeReminderPeriodReviewState(); } catch { /* 兜底 */ }

    const undoId = registerAssistantUndo({
      label: `批量修改 ${snapshots.length} 种药品`,
      summary: `恢复 ${snapshots.map((s) => s.prevMed.name).join('、')}`,
      async undo() {
        for (const snap of [...snapshots].reverse()) {
          await restoreMedicationSnapshot(snap.prevMed, snap.prevRules, snap.afterRules, snap.inventoryLogId);
        }
        return `已整批撤销 ${snapshots.length} 种药品的修改`;
      },
    });

    const ui: AssistantCardBlock = {
      type: 'card',
      variant: 'medication',
      icon: 'check',
      eyebrow: `批量修改 · ${snapshots.length} 种药品`,
      title: `已批量更新 ${snapshots.length} 种药品`,
      badge: `${snapshots.length} 项已改`,
      tone: 'success',
      items: cardItems.slice(0, 8),
      undoId,
      undoLabel: '撤销整批修改',
    };
    return {
      ok: true,
      已更新数量: snapshots.length,
      明细: cardItems.map((i) => ({ 药名: i.title, 改动: i.subtitle })),
      undoId,
      ui,
    };
  },
};

export const deleteMedication: AssistantTool = {
  name: 'delete_medication',
  label: '删除药品',
  risk: 'high',
  description: '软删除一种药品（连带提醒规则、计划快照）。服药记录保留以便历史追溯，之后也可从回收站恢复。请先确认用户真的要删除。',
  parameters: {
    type: 'object',
    properties: {
      medName: { type: 'string', description: '药名，可以是部分名字' },
      reason: { type: 'string', description: '删除原因（可选，仅记录用）', maxLength: 80 },
    },
    required: ['medName'],
    additionalProperties: false,
  },
  confirm(args) {
    return `确认删除药品「${str(args.medName)}」？\n提醒规则会被停用，历史服药记录保留；随时可以从回收站恢复。`;
  },
  async run(args) {
    const name = str(args.medName);
    const { med, matches, ambiguous } = await findMedByName(name);
    if (ambiguous) return ambiguousMedMessage(name, matches);
    if (!med) return { ok: false, 提示: `没找到叫「${name}」的药` };
    const medName = med.name;
    const medId = med.id;
    await softDeleteMed(medId);
    try { await rescheduleMedicationReminders(); } catch { /* 兜底 */ }
    try { await recomputeReminderPeriodReviewState(); } catch { /* 兜底 */ }

    const undoId = registerAssistantUndo({
      label: `删除药品「${medName}」`,
      summary: `恢复「${medName}」及提醒规则`,
      async undo() {
        await restoreMed(medId);
        try { await rescheduleMedicationReminders(); } catch { /* 兜底 */ }
        try { await recomputeReminderPeriodReviewState(); } catch { /* 兜底 */ }
        return `已撤销删除，恢复了「${medName}」`;
      },
    });

    const ui: AssistantCardBlock = {
      type: 'card',
      variant: 'medication',
      icon: 'trash',
      eyebrow: '已删除药品',
      title: medName,
      tone: 'warning',
      body: '相关提醒已停用，历史记录保留。点下方可随时撤销恢复。',
      undoId,
      undoLabel: '撤销删除',
    };
    return { ok: true, 已删除: `「${medName}」已从药箱删除`, medId, undoId, ui };
  },
};

export const checkDrugInteractionsTool: AssistantTool = {
  name: 'check_drug_interactions',
  label: '排查药物相互作用与禁忌',
  risk: 'read',
  description: '排查当前药箱中已登记的所有药品，或者结合用户提到的额外药品名称，检查是否存在已知的配伍禁忌、严重出血风险、代谢抑制或不良相互作用。',
  parameters: {
    type: 'object',
    properties: {
      additionalMeds: {
        type: 'array',
        items: { type: 'string' },
        description: '可选，要加入一起联合排查的新增/拟服用药品名称列表',
      },
    },
    additionalProperties: false,
  },
  async run(args) {
    const meds = await listMeds();
    const existingNames = meds.filter((m) => !m.deleted).map((m) => m.name);
    const additional = Array.isArray(args.additionalMeds)
      ? (args.additionalMeds as unknown[]).map(str).filter(Boolean)
      : [];
    const allNames = Array.from(new Set([...existingNames, ...additional]));

    if (allNames.length < 2) {
      return {
        ok: true,
        提示: '当前排查的药品数量少于 2 种，未发现相互作用组合。可以传入额外药品名称一起联合排查。',
        参与排查药品: allNames,
      };
    }

    const hits = checkInteractions(allNames);
    const severeHits = hits.filter((h) => h.severity === 'severe');
    const moderateHits = hits.filter((h) => h.severity === 'moderate');
    const mildHits = hits.filter((h) => h.severity === 'mild');

    const items: AssistantCardItem[] = hits.map((hit) => {
      const status: AssistantCardItemStatus = hit.severity === 'severe'
        ? 'warning'
        : hit.severity === 'moderate'
          ? 'warning'
          : 'muted';
      const statusLabel = hit.severity === 'severe' ? '严重警告' : hit.severity === 'moderate' ? '中度风险' : '轻度注意';
      return {
        title: hit.drugs.join(' ✕ '),
        subtitle: hit.description,
        status,
        statusLabel,
        icon: hit.severity === 'severe' ? 'warn' : 'info',
      };
    });

    const ui: AssistantCardBlock = {
      type: 'card',
      variant: 'notice',
      icon: hits.length > 0 ? 'warn' : 'check',
      eyebrow: `相互作用排查 · 共排查 ${allNames.length} 种药物`,
      title: hits.length > 0 ? `发现 ${hits.length} 项潜在用药相互作用` : '未发现已知严重药物相互作用',
      badge: hits.length > 0 ? (severeHits.length > 0 ? `${severeHits.length} 严重风险` : `${hits.length} 项注意`) : '安全',
      tone: severeHits.length > 0 ? 'warning' : hits.length > 0 ? 'warning' : 'success',
      body: hits.length > 0
        ? `排查了 ${allNames.join('、')}。发现以下相互作用，请遵医嘱合理调整服药间隔或监测指标：`
        : `排查了 ${allNames.join('、')}，在当前规则库中未命中常见严重禁忌组合。若有特殊用药需求请遵医嘱。`,
      items,
      facts: [
        { label: '排查药品', value: `${allNames.length} 种` },
        { label: '严重风险', value: `${severeHits.length} 项` },
        { label: '中度/轻度', value: `${moderateHits.length + mildHits.length} 项` },
      ],
    };

    return {
      ok: true,
      发现相互作用数: hits.length,
      严重风险数: severeHits.length,
      排查药品清单: allNames,
      命中详情: hits.map((h) => ({
        药物组合: h.drugs.join(' + '),
        严重程度: h.severity === 'severe' ? '严重' : h.severity === 'moderate' ? '中度' : '轻度',
        风险说明: h.description,
      })),
      ui,
    };
  },
};

export const batchImportMedicationsTool: AssistantTool = {
  name: 'batch_import_medications',
  label: '批量导入处方/清单中的药品',
  risk: 'high',
  description: '把从处方单、病历单、图片或表格中提取的一批药品（多项）一次性录入到药箱中，并建立提醒规则与初始库存。',
  parameters: {
    type: 'object',
    properties: {
      medications: {
        type: 'array',
        minItems: 1,
        maxItems: 30,
        description: '要批量录入的药品列表',
        items: {
          type: 'object',
          properties: {
            name: { type: 'string', description: '药品名称', maxLength: 120 },
            dosageText: { type: 'string', description: '规格，如 "5mg/片"', maxLength: 80 },
            amountPerDose: { type: 'string', description: '每次用量文本，如 "1片" / "10ml"', maxLength: 40 },
            slots: {
              type: 'array',
              items: { type: 'string', enum: SLOT_VALUES },
              description: '提醒时段（morning/noon/evening/bedtime）',
              maxItems: 4,
            },
            mealRels: {
              type: 'array',
              items: { type: 'string', enum: MEAL_REL_VALUES },
              description: '进餐关系（before/with/after）',
            },
            expiryLocalDate: { type: 'string', pattern: '^\\d{4}-\\d{2}-\\d{2}$' },
            inventoryRemaining: { type: 'number', description: '初始库存数量', minimum: 0 },
            inventoryUnit: { type: 'string', description: '库存单位，如 片/粒/盒', maxLength: 12 },
            notes: { type: 'string', description: '医嘱说明或用药备注', maxLength: 200 },
          },
          required: ['name'],
          additionalProperties: false,
        },
      },
    },
    required: ['medications'],
    additionalProperties: false,
  },
  confirm(args) {
    const list = Array.isArray(args.medications) ? (args.medications as Array<Record<string, unknown>>) : [];
    const names = list.map((m) => str(m.name)).filter(Boolean);
    return `确认将以下 ${names.length} 种药品批量录入药箱？\n${names.map((n, i) => `${i + 1}. ${n}`).join('\n')}`;
  },
  async run(args) {
    const list = Array.isArray(args.medications) ? (args.medications as Array<Record<string, unknown>>) : [];
    if (list.length === 0) {
      return { ok: false, 提示: '没有提供要导入的药品' };
    }

    const existing = await listMeds();
    const existingNameSet = new Set(existing.filter((m) => !m.deleted).map((m) => m.name.trim().toLowerCase()));

    const drafts = [];
    const skippedDups: string[] = [];

    for (const item of list) {
      const name = str(item.name);
      if (!name) continue;
      if (existingNameSet.has(name.toLowerCase())) {
        skippedDups.push(name);
        continue;
      }
      const slots = parseSlotsArray(item.slots);
      const mealRels = normalizeMealRels(item.mealRels);
      const mealRelsBySlot: MealRelsBySlot = {};
      for (const s of slots) {
        if (mealRels.length > 0) mealRelsBySlot[s] = [...mealRels];
      }
      const expiry = str(item.expiryLocalDate);
      const draft = createMedicationDraft({
        sourceKind: 'manual',
        medication: {
          name,
          dosageText: str(item.dosageText),
          amountPerDose: str(item.amountPerDose),
          slots,
          mealRels,
          mealRelsBySlot,
          daysOfWeek: [],
          expiryLocalDate: isLocalDate(expiry) ? expiry : undefined,
          notes: str(item.notes) || undefined,
        },
      });
      applyExplicitDose(draft);
      if (typeof item.inventoryRemaining === 'number' && item.inventoryRemaining >= 0) {
        draft.medication.inventory = {
          remaining: roundStock(item.inventoryRemaining),
          unit: str(item.inventoryUnit) || draft.medication.doseUnit || '片',
        };
      }
      draft.rules = slots.map((slot) => ({
        id: `rule-${draft.id}-${slot}`,
        slot,
        timeLocal: MEDICATION_SLOT_TO_TIME[slot],
        enabled: true,
      }));
      drafts.push(draft);
    }

    if (drafts.length === 0) {
      return {
        ok: false,
        提示: skippedDups.length > 0
          ? `拟导入的药品（${skippedDups.join('、')}）均已存在于药箱中，无需重复录入。`
          : '没有合法的药品条目可录入',
      };
    }

    try {
      const result = await createMedicationBatch(drafts);
      try { await rescheduleMedicationReminders(); } catch { /* ignore */ }
      try { await recomputeReminderPeriodReviewState(); } catch { /* ignore */ }

      const createdIds = [...result.medIds];
      const undoId = registerAssistantUndo({
        label: `批量导入 ${drafts.length} 种药品`,
        summary: `撤回导入的 ${drafts.map((d) => d.medication.name).join('、')}`,
        async undo() {
          for (const id of createdIds) {
            await softDeleteMed(id);
          }
          try { await rescheduleMedicationReminders(); } catch { /* ignore */ }
          try { await recomputeReminderPeriodReviewState(); } catch { /* ignore */ }
          return `已撤销批量导入，移除了 ${createdIds.length} 种药品`;
        },
      });

      const items: AssistantCardItem[] = drafts.map((d) => ({
        title: d.medication.name,
        subtitle: [d.medication.dosageText, d.medication.amountPerDose ? `每次 ${d.medication.amountPerDose}` : '', d.rules.map((r) => SLOT_LABEL[r.slot]).join('·')].filter(Boolean).join(' · '),
        meta: d.medication.inventory ? `${d.medication.inventory.remaining}${d.medication.inventory.unit}` : undefined,
        status: 'success',
        statusLabel: '已入库',
        icon: 'pill',
      }));

      const ui: AssistantCardBlock = {
        type: 'card',
        variant: 'medication',
        icon: 'check',
        eyebrow: `处方批量录入 · 成功添加 ${drafts.length} 种药品`,
        title: '已批量导入药品到药箱',
        badge: `${drafts.length} 种新药`,
        tone: 'success',
        body: `成功批量录入了 ${drafts.length} 种药品。${skippedDups.length > 0 ? ` 已跳过已存在的 ${skippedDups.join('、')}。` : ''}可在「今天的用药」或「药品列表」中查看。`,
        items,
        facts: [
          { label: '成功录入', value: `${drafts.length} 种` },
          { label: '跳过重复', value: `${skippedDups.length} 种` },
        ],
        undoId,
        undoLabel: '撤销本次导入',
      };

      return {
        ok: true,
        成功录入数: drafts.length,
        跳过重复数: skippedDups.length,
        已录入药品: drafts.map((d) => d.medication.name),
        undoId,
        ui,
      };
    } catch (error) {
      const msg = error instanceof Error ? error.message : String(error);
      return { ok: false, 提示: `批量录入失败：${msg}` };
    }
  },
};

export const medicationTools: readonly AssistantTool[] = [
  listMyMedications,
  listDeletedMedications,
  restoreMedication,
  addMedication,
  updateMedication,
  batchUpdateMedications,
  deleteMedication,
  checkDrugInteractionsTool,
  batchImportMedicationsTool,
];

export { MEAL_LABEL };
