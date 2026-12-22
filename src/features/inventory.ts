import type {
  IntakeLog,
  LocalDate,
  Medication,
  MedicationScheduleRevision,
  ReminderRule,
  StructuredDose,
} from '../db/schema';
import {
  addLocalDays,
  generateOccurrences,
  getMedicationExpiryLocalDate,
  isMedicationExpiredOn,
  toLocalDate,
} from '../domain/medicationSchedule';

const LOW_STOCK_REMIND_GAP_MS = 12 * 60 * 60 * 1000;

export const COMMON_PACKAGE_UNITS = ['盒', '瓶', '板', '袋', '支'] as const;

const PACKAGE_UNIT_SET = new Set<string>(['盒', '瓶', '板', '袋', '支', '罐', '桶', '管']);

export function normalizePackageUnit(unit?: string | null): string | undefined {
  const trimmed = typeof unit === 'string' ? unit.trim() : '';
  if (!trimmed) return undefined;
  return trimmed.slice(0, 6);
}

/** 获取药品展示用包装单位；缺省回退为「盒」，兼容已有数据和历史测试。 */
export function getPackageUnit(inv?: Pick<NonNullable<Medication['inventory']>, 'packageUnit'> | null): string {
  return normalizePackageUnit(inv?.packageUnit) || '盒';
}

/** 结合药名、规格与单位推断默认建议包装单位（用于新建/识单缺省提示，不改变已有展示）。 */
export function inferSuggestedPackageUnit(name?: string, dosageText?: string, unit?: string): string {
  const combined = `${name ?? ''} ${dosageText ?? ''} ${unit ?? ''}`;
  if (/瓶|滴眼|滴耳|滴鼻|眼药水|口服液|糖浆|混悬液|喷雾|气雾|溶液|洗液|丸/u.test(combined)) return '瓶';
  if (/软膏|乳膏|凝胶|药膏|眼膏|注射笔|预充/u.test(combined)) return '支';
  return '盒';
}

/** 判断某单位本身是否属于包装容器单位（盒/瓶/板/支等）。 */
export function isPackageContainerUnit(unit?: string | null): boolean {
  const trimmed = typeof unit === 'string' ? unit.trim() : '';
  return Boolean(trimmed && PACKAGE_UNIT_SET.has(trimmed));
}

/** 把最小单位余量折合为包装提示，例如「约 2.5 盒」或「2 瓶」。 */
export function formatPackageEquivalent(
  remaining: number,
  packageQuantity?: number,
  packageUnit = '盒',
): string | null {
  if (!Number.isFinite(remaining) || remaining <= 0) return null;
  if (typeof packageQuantity !== 'number' || !Number.isFinite(packageQuantity) || packageQuantity <= 0) return null;
  const pkgUnit = normalizePackageUnit(packageUnit) || '盒';
  const ratio = remaining / packageQuantity;
  const rounded = Math.round(ratio * 10) / 10;
  if (rounded <= 0) return `不足 0.1 ${pkgUnit}`;
  const isExact = Math.abs(ratio - Math.round(ratio)) < 1e-6;
  return isExact ? `${Math.round(ratio)} ${pkgUnit}` : `约 ${rounded} ${pkgUnit}`;
}

const DOSE_UNIT_RE = /(毫升|mL|ml|mg|片|粒|颗|丸|袋|包|支|瓶|贴|滴|g)/i;

/**
 * Parses only a single, unambiguous quantity. Callers must treat this as a
 * migration suggestion until the user confirms it; it is never authoritative
 * for inventory accounting by itself.
 */
export function suggestStructuredDose(amountPerDose: string, unitHint?: string): StructuredDose | undefined {
  const text = amountPerDose.trim();
  if (!text) return undefined;
  const unitMatch = text.match(DOSE_UNIT_RE);
  const unit = (unitMatch?.[1] || unitHint || '').trim();
  if (!unit) return undefined;
  const quantityText = text
    .replace(DOSE_UNIT_RE, '')
    .replace(/^(每次|一次|口服)\s*/u, '')
    .trim();

  let quantity: number | undefined;
  const mixedFraction = /^(\d+)\s*(?:又|\s)\s*(\d+)\s*\/\s*(\d+)$/.exec(quantityText);
  const trailingHalf = /^(\d+(?:\.\d+)?)\s*半$/.exec(quantityText);
  const fraction = /^(\d+)\s*\/\s*(\d+)$/.exec(quantityText);
  const decimal = /^(\d+(?:\.\d+)?)$/.exec(quantityText);
  if (mixedFraction && Number(mixedFraction[3]) > 0) {
    quantity = Number(mixedFraction[1]) + Number(mixedFraction[2]) / Number(mixedFraction[3]);
  } else if (trailingHalf) {
    quantity = Number(trailingHalf[1]) + 0.5;
  } else if (fraction && Number(fraction[2]) > 0) {
    quantity = Number(fraction[1]) / Number(fraction[2]);
  } else if (decimal) {
    quantity = Number(decimal[1]);
  } else if (quantityText === '半') {
    quantity = 0.5;
  }
  if (!Number.isFinite(quantity) || (quantity as number) <= 0) return undefined;
  return { quantity: roundStock(quantity as number), unit };
}

export function getConfirmedDose(med: Medication): StructuredDose | undefined {
  if (!Number.isFinite(med.doseQuantity) || (med.doseQuantity as number) <= 0 || !med.doseUnit?.trim()) {
    return undefined;
  }
  return { quantity: med.doseQuantity as number, unit: med.doseUnit.trim() };
}

export interface InventoryChangeResult {
  changed: boolean;
  low: boolean;
  insufficient?: boolean;
  reviewRequired?: boolean;
  partial?: boolean;
  deductedQuantity?: number;
  message?: string;
}

export type InventoryStatus = 'unset' | 'empty' | 'low' | 'ok' | 'days_low';

/** Keep every inventory surface on the same explicit-or-derived threshold. */
export function getLowStockThreshold(med: Medication): number {
  // 0 / 负数 / 非数字都不是「不预警」，而是没填：一律回到包装量推算，避免预警线悄悄变成 1。
  const explicit = med.inventory?.lowThreshold;
  if (typeof explicit === 'number' && Number.isFinite(explicit) && explicit > 0) return explicit;
  const packageQuantity = med.inventory?.packageQuantity;
  const basis = typeof packageQuantity === 'number' && Number.isFinite(packageQuantity) && packageQuantity > 0
    ? packageQuantity
    : 14;
  return Math.max(1, Math.ceil(basis * 0.2));
}

/**
 * 件数是否已跌破警戒线（只看剩余件数，不看用量）。
 * 「还够吃几天」属于另一层判断，见 `isInventoryNeedingRestock`；
 * 二者必须分开，否则打卡后的「仅剩 N 片」提示会在库存很多时也冒出来。
 */
export function isLowStock(med: Medication): boolean {
  if (!med.inventory) return false;
  return med.inventory.remaining <= getLowStockThreshold(med);
}

export function classifyInventoryStatus(
  med: Medication,
  rules: ReminderRule[],
): InventoryStatus {
  if (!med.inventory) return 'unset';
  if (med.inventory.remaining <= 0) return 'empty';
  const daysLeft = estimateDaysLeft(med, rules);
  if (isLowStock(med) || (daysLeft != null && daysLeft <= 3)) return 'low';
  if (daysLeft != null && daysLeft <= 7) return 'days_low';
  return 'ok';
}

/**
 * 判断药品是否需要备药/补货：件数跌破警戒线，或按真实排程推算的可用天数 <= 7 天。
 * 未录入库存的药品返回 false —— 那是「未录入」而不是「需补货」，不能混进补货清单。
 */
export function isInventoryNeedingRestock(med: Medication, rules: ReminderRule[] = []): boolean {
  if (!med.inventory) return false;
  if (med.inventory.remaining <= 0) return true;
  if (isLowStock(med)) return true;
  const daysLeft = estimateDaysLeft(med, rules);
  return daysLeft != null && daysLeft <= 7;
}

export type StockTone = 'ok' | 'warn' | 'danger' | 'muted';

export interface StockSummary {
  /** 未录入库存时为 null，调用方不得自行编造件数。 */
  remaining: number | null;
  unit: string;
  daysLeft: number | null;
  /** 卡片主文案，如「剩余 12片 · 约 5 天用量」。 */
  detail: string;
  /** 列表紧凑文案，如「余 12片」或「未录入库存」。 */
  short: string;
  /** 状态胶囊文案，如「充足」「剩 5 天」「已缺药」「未录入」。 */
  label: string;
  tone: StockTone;
}

/**
 * 库存展示的唯一出口：剩余件数、可用天数、胶囊文案与色调都从这里派生，
 * 避免库存页、药品列表、详情页各自算一套而互相矛盾。
 */
export function describeStock(med: Medication, rules: ReminderRule[] = []): StockSummary {
  if (!med.inventory) {
    return {
      remaining: null,
      unit: '',
      daysLeft: null,
      detail: '未录入库存',
      short: '未录入库存',
      label: '未录入',
      tone: 'muted',
    };
  }
  const { remaining } = med.inventory;
  const displayUnit = med.inventory.unit?.trim() || med.doseUnit?.trim() || '';
  // 脏数据（NaN / Infinity）绝不能渲染成「剩余 NaN 片」这种半句话。
  if (!Number.isFinite(remaining)) {
    return {
      remaining: null,
      unit: displayUnit,
      daysLeft: null,
      detail: '库存数据异常，请重新录入',
      short: '库存数据异常',
      label: '异常',
      tone: 'muted',
    };
  }
  const daysLeft = estimateDaysLeft(med, rules);
  const amount = `${formatStockNumber(remaining)}${displayUnit}`;
  const packageUnit = getPackageUnit(med.inventory);
  const packageEq = formatPackageEquivalent(remaining, med.inventory.packageQuantity, packageUnit);
  const amountWithPkg = packageEq && !isPackageContainerUnit(displayUnit)
    ? `${amount}（${packageEq}）`
    : amount;
  const short = `余 ${amount}`;
  const countLow = isLowStock(med);
  const build = (detail: string, label: string, tone: StockTone): StockSummary => ({
    remaining,
    unit: displayUnit,
    daysLeft,
    detail,
    short,
    label,
    tone,
  });

  // 「约 N 天用量」内部用不换行空格，避免窄屏把数字和单位拆到两行
  const daysPhrase = (days: number) => `约\u00A0${days}\u00A0天用量`;
  if (remaining <= 0) return build(`剩余 0${displayUnit}`, '已缺药', 'danger');
  if (daysLeft == null) {
    return build(`剩余 ${amountWithPkg}`, countLow ? '不足' : '充足', countLow ? 'warn' : 'ok');
  }
  if (daysLeft <= 0) return build(`剩余 ${amountWithPkg} · 不足\u00A01\u00A0天用量`, '不足 1 天', 'danger');
  if (daysLeft <= 3) return build(`剩余 ${amountWithPkg} · ${daysPhrase(daysLeft)}`, `剩 ${daysLeft} 天`, 'danger');
  if (daysLeft <= 7) return build(`剩余 ${amountWithPkg} · ${daysPhrase(daysLeft)}`, `剩 ${daysLeft} 天`, 'warn');
  return build(`剩余 ${amountWithPkg} · ${daysPhrase(daysLeft)}`, countLow ? '不足' : '充足', countLow ? 'warn' : 'ok');
}

function formatStockNumber(value: number): string {
  return Number.isInteger(value) ? String(value) : String(roundStock(value));
}

/**
 * 片/粒/颗/丸 都是「按个数吃」的同一族单位：库存写 60 粒、剂量写 1 片时，
 * 扣减的是同一堆药，不能因为用词不同就中止打卡，也不该在盘点/撤回时判成冲突。
 * 盒/瓶/袋/支/贴/滴 不在这一族里，字面不一致仍然拒绝。
 */
const COUNT_DOSE_UNITS = new Set(['片', '粒', '颗', '丸']);

export function areDoseUnitsCompatible(left: string, right: string): boolean {
  const a = normalizeDoseUnit(left);
  const b = normalizeDoseUnit(right);
  if (a === b) return true;
  return COUNT_DOSE_UNITS.has(a) && COUNT_DOSE_UNITS.has(b);
}

function normalizeDoseUnit(unit: string): string {
  const normalized = unit.trim().toLocaleLowerCase('en-US').replace(/\s+/g, '');
  if (normalized === '毫升') return 'ml';
  if (normalized === '毫克') return 'mg';
  if (normalized === '克') return 'g';
  if (normalized === '微克' || normalized === 'μg' || normalized === 'ug') return 'mcg';
  return normalized;
}

export function deductInventory(
  med: Medication,
  confirmedDose = getConfirmedDose(med),
  options: { allowPartial?: boolean } = {},
): InventoryChangeResult {
  if (!med.inventory) return { changed: false, low: false };
  if (!confirmedDose) {
    return { changed: false, low: false, reviewRequired: true, message: `${med.name} 的每次用量需要确认` };
  }
  const inventoryUnit = med.inventory.unit?.trim();
  if (inventoryUnit && !areDoseUnitsCompatible(inventoryUnit, confirmedDose.unit)) {
    return {
      changed: false,
      low: false,
      reviewRequired: true,
      message: `${med.name} 的剂量单位（${confirmedDose.unit}）与库存单位（${inventoryUnit}）不一致，请先确认`,
    };
  }
  if (med.inventory.remaining < confirmedDose.quantity) {
    if (options.allowPartial) {
      const actualDeduct = med.inventory.remaining;
      med.inventory.remaining = 0;
      if (!med.inventory.unit) med.inventory.unit = confirmedDose.unit;
      return {
        changed: actualDeduct > 0,
        low: true,
        partial: true,
        deductedQuantity: actualDeduct,
        message: `${med.name} 库存不足，已扣至 0（原剩 ${actualDeduct}${med.inventory.unit || confirmedDose.unit}）`,
      };
    }
    return {
      changed: false,
      low: true,
      insufficient: true,
      message: `${med.name} 库存不足（剩余 ${med.inventory.remaining}${med.inventory.unit || confirmedDose.unit}）`,
    };
  }
  const next = roundStock(med.inventory.remaining - confirmedDose.quantity);
  med.inventory.remaining = next;
  if (!med.inventory.unit) med.inventory.unit = confirmedDose.unit;

  const threshold = getLowStockThreshold(med);
  const low = next <= threshold;
  const message = low
    ? next <= 0
      ? `${med.name} 已无库存`
      : `${med.name} 仅剩 ${next}${med.inventory.unit || confirmedDose.unit}`
    : undefined;
  return { changed: true, low, deductedQuantity: confirmedDose.quantity, message };
}

export function shouldSendLowStockReminder(
  med: Medication,
  rules: ReminderRule[] = [],
  now = Date.now(),
): boolean {
  if (!med.inventory) return false;
  const threshold = getLowStockThreshold(med);
  const daysLeft = estimateDaysLeft(med, rules);
  const needsRestock = med.inventory.remaining <= threshold || (daysLeft != null && daysLeft <= 7);
  if (!needsRestock) return false;
  const last = med.inventory.lastReminderAt ?? 0;
  return now - last >= LOW_STOCK_REMIND_GAP_MS;
}

export function roundStock(n: number): number {
  return Math.round((n + Number.EPSILON) * 10_000) / 10_000;
}

/**
 * 按启用的提醒规则推算日均用量。
 * 考虑每周服药天数（daysOfWeek 为空时视为每天）。
 * 只使用用户确认过的结构化剂量；未确认或库存单位不匹配时返回 0。
 */
export function estimateDailyConsumption(med: Medication, rules: ReminderRule[]): number {
  const enabledRules = rules.filter((r) => r.enabled && !r.deleted && r.medId === med.id);
  if (enabledRules.length === 0) return 0;

  // 每周服药天数：daysOfWeek 为空数组时视为 7 天
  const daysOfWeek = med.daysOfWeek ?? [];
  const daysPerWeek = daysOfWeek.length > 0 ? daysOfWeek.length : 7;

  const confirmedDose = getConfirmedDose(med);
  if (!confirmedDose) return 0;
  // 与扣减同一把尺子：库存记「粒」、剂量写「片」时照样能推算天数，
  // 否则页面会出现「剩余 60粒」却没有「约 N 天」的空白。
  if (med.inventory?.unit && !areDoseUnitsCompatible(med.inventory.unit, confirmedDose.unit)) return 0;
  const dose = confirmedDose.quantity;
  const weekdayFactor = daysPerWeek / 7;
  const dosesPerCalendarDay = enabledRules.reduce((sum, rule) => {
    const cycleLength = (rule.cycle?.activeDays ?? 0) + (rule.cycle?.restDays ?? 0);
    const cycleFactor = rule.cycle && cycleLength > 0 ? rule.cycle.activeDays / cycleLength : 1;
    return sum + weekdayFactor * cycleFactor;
  }, 0);
  const daily = dose * dosesPerCalendarDay;
  return roundStock(daily);
}

/**
 * 预测库存可用天数。
 * 当 dailyConsumption > 0 且 remaining > 0 时返回向下取整的天数，否则返回 null。
 */
export function estimateDaysLeft(med: Medication, rules: ReminderRule[]): number | null {
  const daily = estimateDailyConsumption(med, rules);
  if (!Number.isFinite(daily) || daily <= 0) return null;
  const remaining = med.inventory?.remaining ?? 0;
  if (!Number.isFinite(remaining) || remaining <= 0) return null;
  return Math.floor(remaining / daily);
}

export interface BatchDeductionItemPreview {
  medId: string;
  medName: string;
  unit: string;
  currentStock: number;
  dailyConsumption: number;
  deductQuantity: number;
  expectedRemaining: number;
  willBeEmpty: boolean;
  willBeLow: boolean;
  /** 当传入真实 scheduleRevisions 时附带对应的待预扣时段列表，防止后续打卡二次扣减。 */
  occurrences?: Array<{
    occurrenceId: string;
    localDate: LocalDate;
    quantity: number;
    unit: string;
  }>;
}

export interface BatchDeductionPreview {
  days: number;
  items: BatchDeductionItemPreview[];
  summaryText: string;
}

export interface BatchDeductionPreviewOptions {
  revisions?: readonly MedicationScheduleRevision[];
  startDate?: LocalDate;
  logs?: readonly IntakeLog[];
}

export function calculateBatchDeductionPreview(
  meds: Medication[],
  rules: ReminderRule[],
  days: number = 7,
  options?: BatchDeductionPreviewOptions,
): BatchDeductionPreview {
  const items: BatchDeductionItemPreview[] = [];
  const startDate = options?.startDate ?? toLocalDate(new Date());
  const endDate = addLocalDays(startDate, Math.max(1, Math.floor(days)) - 1);
  const allOccurrences = options?.revisions?.length
    ? generateOccurrences(options.revisions, startDate, endDate)
    : undefined;
  const takenDeductedIds = new Set<string>();
  if (options?.logs?.length) {
    for (const log of options.logs) {
      if (log.status === 'taken' && !log.preDeducted && (log.inventoryDelta ?? 0) > 0) {
        if (log.occurrenceId) takenDeductedIds.add(log.occurrenceId);
        takenDeductedIds.add(log.id);
      }
    }
  }
  const hasPreDeductedOccurrence = (med: Medication, occId: string, date: LocalDate): boolean => {
    const byDate = med.preDeductionsByDate?.[date];
    if (byDate) return byDate.occurrenceIds.includes(occId);
    if (med.preDeduction?.localDate === date) return med.preDeduction.occurrenceIds.includes(occId);
    return false;
  };

  for (const med of meds) {
    if (!med.inventory || med.deleted) continue;
    const medRules = rules.filter((r) => r.medId === med.id && !r.deleted && r.enabled);
    const daily = estimateDailyConsumption(med, medRules);
    const unit = med.inventory.unit || '片';
    const currentStock = med.inventory.remaining;

    let plannedTotal = roundStock(daily * days);
    let plannedOccurrences: BatchDeductionItemPreview['occurrences'];
    if (allOccurrences) {
      const confirmedDose = getConfirmedDose(med);
      const medOccs = allOccurrences.filter((occ) => occ.medId === med.id);
      const validOccs: NonNullable<BatchDeductionItemPreview['occurrences']> = [];
      let sum = 0;
      for (const occ of medOccs) {
        if (isMedicationExpiredOn(med, occ.localDate)) continue;
        if (takenDeductedIds.has(occ.id) || hasPreDeductedOccurrence(med, occ.id, occ.localDate)) continue;
        const qty = confirmedDose?.quantity ?? occ.doseQuantity;
        const doseUnit = confirmedDose?.unit ?? occ.doseUnit;
        if (!qty || qty <= 0 || !doseUnit || !areDoseUnitsCompatible(unit, doseUnit)) continue;
        sum = roundStock(sum + qty);
        validOccs.push({
          occurrenceId: occ.id,
          localDate: occ.localDate,
          quantity: qty,
          unit: doseUnit,
        });
      }
      plannedTotal = sum;
      plannedOccurrences = validOccs;
    }

    // 只能扣到现有的量：批量扣减实际按 min(现有, 需扣) 执行，预览不能报一个扣不出来的数字。
    const deductQuantity = Math.min(plannedTotal, currentStock);
    const expectedRemaining = Math.max(0, roundStock(currentStock - deductQuantity));
    const threshold = getLowStockThreshold(med);
    const daysAfter = daily > 0 ? Math.floor(expectedRemaining / daily) : null;

    items.push({
      medId: med.id,
      medName: med.name,
      unit,
      currentStock,
      dailyConsumption: daily,
      deductQuantity,
      expectedRemaining,
      willBeEmpty: deductQuantity > 0 && expectedRemaining <= 0,
      willBeLow: expectedRemaining > 0
        && (expectedRemaining <= threshold || (daysAfter != null && daysAfter <= 7)),
      ...(plannedOccurrences ? { occurrences: plannedOccurrences } : {}),
    });
  }

  // 日用量为 0 的药（没有启用的服药计划 / 剂量未确认）实际不会被扣，不能算进「共 N 种」。
  const deductingCount = items.filter((item) => item.deductQuantity > 0).length;
  const summaryText = deductingCount > 0
    ? `一次性预扣除 ${days} 天服药库存，共 ${deductingCount} 种药品。`
    : `没有可预扣的药品：这些药还没有确认用量、已提前预扣或没有启用的服药计划。`;
  return { days, items, summaryText };
}

export type RestockUrgency = 'expired' | 'empty' | 'low' | 'days_low' | 'shortfall' | 'expiring';

export interface RestockRecommendation {
  medId: string;
  medName: string;
  dosageText?: string;
  unit: string;
  remaining: number | null;
  dailyConsumption: number;
  doseEstimated: boolean;
  daysLeft: number | null;
  lowThreshold: number | null;
  packageQuantity?: number;
  packageUnit?: string;
  expiryDate?: LocalDate;
  daysUntilExpiry: number | null;
  urgency: RestockUrgency;
  reasons: string[];
  targetQuantity: number | null;
  recommendedQuantity: number | null;
  recommendedPackages: number | null;
  recommendedPackageTotal: number | null;
  notes?: string;
}

export interface RestockSufficientItem {
  medId: string;
  medName: string;
  unit: string;
  remaining: number;
  dailyConsumption: number;
  doseEstimated: boolean;
  daysLeft: number;
}

export interface RestockUncalculatedItem {
  medId: string;
  medName: string;
  remaining: number | null;
  unit: string;
  reason: string;
}

export interface RestockPlanOptions {
  /** 建议购买量的目标备药天数，默认 30 天。 */
  targetDays?: number;
  /** 默认判定「需要买」的可用天数门槛，默认 7 天（与库存页一致）。 */
  alertDays?: number;
  /** 临期预警天数，默认 30 天（与库存页一致）。 */
  expiringDays?: number;
  /** 当前本地日期，测试可注入。 */
  today?: LocalDate;
  /** 用户明确指定了目标备药天数（如出差 15 天）时为 true：只要撑不够 targetDays 就纳入购买清单。 */
  includeShortfallForTargetDays?: boolean;
}

export interface RestockPlanResult {
  today: LocalDate;
  targetDays: number;
  alertDays: number;
  expiringDays: number;
  needToBuy: RestockRecommendation[];
  sufficient: RestockSufficientItem[];
  uncalculated: RestockUncalculatedItem[];
}

function diffLocalDays(from: LocalDate, to: LocalDate): number {
  const [fy, fm, fd] = from.split('-').map(Number);
  const [ty, tm, td] = to.split('-').map(Number);
  const fromUtc = Date.UTC(fy || 1970, (fm || 1) - 1, fd || 1);
  const toUtc = Date.UTC(ty || 1970, (tm || 1) - 1, td || 1);
  return Math.round((toUtc - fromUtc) / 86_400_000);
}

const RESTOCK_URGENCY_ORDER: Readonly<Record<RestockUrgency, number>> = {
  expired: 0,
  empty: 1,
  low: 2,
  days_low: 3,
  shortfall: 4,
  expiring: 5,
};

function resolveDailyConsumptionForRestock(
  med: Medication,
  rules: ReminderRule[],
): {
  daily: number;
  dose?: StructuredDose;
  estimated: boolean;
  unavailableReason?: 'no_schedule' | 'no_dose' | 'unit_mismatch';
} {
  const enabledRules = rules.filter((r) => r.enabled && !r.deleted && r.medId === med.id);
  if (enabledRules.length === 0) {
    return { daily: 0, estimated: false, unavailableReason: 'no_schedule' };
  }

  const confirmed = getConfirmedDose(med);
  const suggested = confirmed ? undefined : suggestStructuredDose(med.amountPerDose || '', med.inventory?.unit);
  const dose = confirmed ?? suggested;
  if (!dose) {
    return { daily: 0, estimated: false, unavailableReason: 'no_dose' };
  }
  if (med.inventory?.unit && !areDoseUnitsCompatible(med.inventory.unit, dose.unit)) {
    return { daily: 0, dose, estimated: !confirmed, unavailableReason: 'unit_mismatch' };
  }

  const daysOfWeek = med.daysOfWeek ?? [];
  const daysPerWeek = daysOfWeek.length > 0 ? daysOfWeek.length : 7;
  const weekdayFactor = daysPerWeek / 7;
  const dosesPerCalendarDay = enabledRules.reduce((sum, rule) => {
    const cycleLength = (rule.cycle?.activeDays ?? 0) + (rule.cycle?.restDays ?? 0);
    const cycleFactor = rule.cycle && cycleLength > 0 ? rule.cycle.activeDays / cycleLength : 1;
    return sum + weekdayFactor * cycleFactor;
  }, 0);
  return {
    daily: roundStock(dose.quantity * dosesPerCalendarDay),
    dose,
    estimated: !confirmed,
  };
}

/**
 * 计算购药/补货计划：结合当前剩余量、日均消耗、低库存预警线、单盒包装量与有效期，
 * 输出「明确需要买/更换」「暂不需要买」「信息不全无法自动核算」三类清单。
 */
export function calculateRestockPlan(
  meds: readonly Medication[],
  rules: readonly ReminderRule[],
  options: RestockPlanOptions = {},
): RestockPlanResult {
  const today = options.today ?? toLocalDate();
  const targetDays = Math.min(365, Math.max(1, Math.round(options.targetDays ?? 30)));
  const alertDays = Math.min(365, Math.max(1, Math.round(options.alertDays ?? 7)));
  const expiringDays = Math.min(365, Math.max(1, Math.round(options.expiringDays ?? 30)));
  const includeShortfall = Boolean(options.includeShortfallForTargetDays);
  const expiringCutoff = addLocalDays(today, expiringDays);

  const activeRules = rules.filter((r) => r.enabled && !r.deleted);
  const needToBuy: RestockRecommendation[] = [];
  const sufficient: RestockSufficientItem[] = [];
  const uncalculated: RestockUncalculatedItem[] = [];

  for (const med of meds) {
    if (med.deleted) continue;
    const medRules = activeRules.filter((r) => r.medId === med.id);
    const consumption = resolveDailyConsumptionForRestock(med, medRules);
    const daily = consumption.daily;

    const hasInventory = Boolean(med.inventory) && Number.isFinite(med.inventory!.remaining);
    const remaining = hasInventory ? Math.max(0, roundStock(med.inventory!.remaining)) : null;
    const unit = med.inventory?.unit?.trim() || consumption.dose?.unit || med.doseUnit?.trim() || '片';
    const lowThreshold = hasInventory ? getLowStockThreshold(med) : null;
    const packageQuantity = typeof med.inventory?.packageQuantity === 'number'
      && Number.isFinite(med.inventory.packageQuantity)
      && med.inventory.packageQuantity > 0
      ? roundStock(med.inventory.packageQuantity)
      : undefined;
    const packageUnit = getPackageUnit(med.inventory);

    const daysLeft = remaining != null && daily > 0
      ? (remaining <= 0 ? 0 : Math.floor(remaining / daily))
      : null;

    const expiryDate = getMedicationExpiryLocalDate(med);
    const daysUntilExpiry = expiryDate ? diffLocalDays(today, expiryDate) : null;
    const isExpired = expiryDate != null && expiryDate < today;
    const isExpiringSoon = expiryDate != null && !isExpired && expiryDate <= expiringCutoff;

    const isEmpty = remaining != null && remaining <= 0;
    const isCountLow = hasInventory && isLowStock(med);
    const isDaysLow = daysLeft != null && daysLeft <= alertDays;
    const isShortForTarget = includeShortfall && remaining != null && daily > 0
      && remaining < roundStock(daily * targetDays);

    const reasons: string[] = [];
    if (isExpired) reasons.push(`已过期（${expiryDate}），需更换购买`);
    else if (isExpiringSoon) reasons.push(`即将过期（${expiryDate}，剩 ${daysUntilExpiry} 天），需更换`);
    if (isEmpty) reasons.push('已用完');
    else if (daysLeft != null && daysLeft <= 0) reasons.push('不足 1 天用量');
    else if (isDaysLow) reasons.push(`仅够吃约 ${daysLeft} 天`);
    else if (isShortForTarget) reasons.push(`当前仅够吃约 ${daysLeft} 天，不够 ${targetDays} 天`);
    if (!isEmpty && isCountLow && lowThreshold != null) {
      reasons.push(`低于预警线（${lowThreshold}${unit}）`);
    }

    if (reasons.length > 0) {
      const urgency: RestockUrgency = isExpired
        ? 'expired'
        : isEmpty
          ? 'empty'
          : (isCountLow || (daysLeft != null && daysLeft <= 3))
            ? 'low'
            : isDaysLow
              ? 'days_low'
              : isShortForTarget
                ? 'shortfall'
                : 'expiring';

      let targetQuantity: number | null = null;
      let recommendedQuantity: number | null = null;
      let recommendedPackages: number | null = null;
      let recommendedPackageTotal: number | null = null;

      if (daily > 0) {
        targetQuantity = roundStock(daily * targetDays);
        let usableRemaining = 0;
        if (!isExpired && remaining != null) {
          usableRemaining = isExpiringSoon && daysUntilExpiry != null
            ? Math.min(remaining, roundStock(daily * Math.max(0, daysUntilExpiry)))
            : remaining;
        }
        let deficit = roundStock(Math.max(0, targetQuantity - usableRemaining));
        if (deficit <= 0 && isCountLow && lowThreshold != null && remaining != null) {
          deficit = roundStock(Math.max(0, lowThreshold - remaining));
        }
        if (deficit > 0) {
          recommendedQuantity = deficit;
          if (packageQuantity) {
            recommendedPackages = Math.ceil(deficit / packageQuantity);
            recommendedPackageTotal = roundStock(recommendedPackages * packageQuantity);
          }
        }
      } else if (packageQuantity) {
        recommendedQuantity = packageQuantity;
        recommendedPackages = 1;
        recommendedPackageTotal = packageQuantity;
      }

      needToBuy.push({
        medId: med.id,
        medName: med.name,
        dosageText: med.dosageText || undefined,
        unit,
        remaining,
        dailyConsumption: daily,
        doseEstimated: consumption.estimated,
        daysLeft,
        lowThreshold,
        packageQuantity,
        packageUnit,
        expiryDate,
        daysUntilExpiry,
        urgency,
        reasons,
        targetQuantity,
        recommendedQuantity,
        recommendedPackages,
        recommendedPackageTotal,
        notes: med.notes || undefined,
      });
      continue;
    }

    if (!hasInventory) {
      uncalculated.push({
        medId: med.id,
        medName: med.name,
        remaining: null,
        unit,
        reason: '未录入库存',
      });
      continue;
    }

    if (daily <= 0) {
      const reason = consumption.unavailableReason === 'no_schedule'
        ? '未开启服药提醒（或按需服用），无法推算每日消耗'
        : consumption.unavailableReason === 'unit_mismatch'
          ? '库存单位与每次用量单位不一致'
          : '每次用量未填明确数字，无法推算每日消耗';
      uncalculated.push({
        medId: med.id,
        medName: med.name,
        remaining,
        unit,
        reason,
      });
      continue;
    }

    sufficient.push({
      medId: med.id,
      medName: med.name,
      unit,
      remaining: remaining!,
      dailyConsumption: daily,
      doseEstimated: consumption.estimated,
      daysLeft: daysLeft!,
    });
  }

  needToBuy.sort((a, b) =>
    (RESTOCK_URGENCY_ORDER[a.urgency] - RESTOCK_URGENCY_ORDER[b.urgency])
    || ((a.daysLeft ?? Number.POSITIVE_INFINITY) - (b.daysLeft ?? Number.POSITIVE_INFINITY))
    || a.medName.localeCompare(b.medName, 'zh-Hans-CN'),
  );
  sufficient.sort((a, b) => a.daysLeft - b.daysLeft || a.medName.localeCompare(b.medName, 'zh-Hans-CN'));
  uncalculated.sort((a, b) => a.medName.localeCompare(b.medName, 'zh-Hans-CN'));

  return {
    today,
    targetDays,
    alertDays,
    expiringDays,
    needToBuy,
    sufficient,
    uncalculated,
  };
}
