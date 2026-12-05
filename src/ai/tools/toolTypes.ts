import {
  listMeds,
  listScheduleRevisions,
  listLogsByDay,
} from '../../db/local';
import {
  MEAL_RELS,
  SLOT_LABEL,
  SLOT_DEFAULT_TIME,
  type EscalatePolicy,
  type LocalDate,
  type MealRel,
  type Medication,
  type MedicationReminderMode,
  type Slot,
} from '../../db/schema';
import {
  addLocalDays,
  isLocalDate,
  localDayBounds,
  projectScheduleDate,
  toLocalDate,
} from '../../domain/medicationSchedule';
import type {
  AssistantCardIcon,
  AssistantCardItemStatus,
  AssistantCardVariant,
} from '../assistant';
import type { AssistantToolRisk } from '../assistantPermissions';

export interface AssistantToolContext {
  attachment?: {
    kind: 'image' | 'file';
    name?: string;
    mime?: string;
    dataUrl?: string;
    textExcerpt?: string;
  };
  attachments?: ReadonlyArray<{
    kind: 'image' | 'file';
    name?: string;
    mime?: string;
    dataUrl?: string;
    textExcerpt?: string;
  }>;
  signal?: AbortSignal;
}

export interface AssistantTool {
  name: string;
  /** 执行时给用户看的一句话，例如「正在看今天的吃药安排」 */
  label: string;
  description: string;
  parameters: Record<string, unknown>;
  /** 风险级别：read=只读，low=平衡模式免弹窗直接生效并可撤销，high=始终弹窗确认。 */
  risk?: AssistantToolRisk | ((args: Record<string, unknown>) => AssistantToolRisk);
  /** 返回非空字符串时，需确认模式下展示给用户确认 */
  confirm?: (args: Record<string, unknown>) => string;
  run: (args: Record<string, unknown>, context?: AssistantToolContext) => Promise<unknown>;
}

export function resolveToolRisk(tool: AssistantTool, args: Record<string, unknown>): AssistantToolRisk {
  if (typeof tool.risk === 'function') return tool.risk(args);
  if (tool.risk) return tool.risk;
  return tool.confirm ? 'low' : 'read';
}

export const SLOT_VALUES: Slot[] = ['morning', 'noon', 'evening', 'bedtime'];
export const MEAL_REL_VALUES: MealRel[] = [...MEAL_RELS];
export const TIME_RE = /^([01]?\d|2[0-3]):([0-5]\d)$/;
export const MAX_CARD_TEXT = 600;
export const CARD_VARIANTS: AssistantCardVariant[] = ['summary', 'medication', 'stats', 'search', 'notice', 'inventory'];
export const CARD_ICONS: AssistantCardIcon[] = ['pill', 'box', 'calendar', 'clock', 'timer', 'scan', 'bell', 'bell-ring', 'check', 'warn', 'sparkles', 'info', 'cloud', 'gear', 'trash'];
export const CARD_ITEM_STATUSES: AssistantCardItemStatus[] = ['pending', 'success', 'skipped', 'warning', 'muted'];

export function str(v: unknown): string {
  return typeof v === 'string' ? v.trim() : '';
}

export function normalizeTimeHHmm(raw: string): string | undefined {
  const value = raw.trim();
  if (!TIME_RE.test(value)) return undefined;
  return value.length === 4 ? `0${value}` : value;
}

export function asSlot(v: unknown): Slot | undefined {
  return SLOT_VALUES.includes(v as Slot) ? (v as Slot) : undefined;
}

export interface FindMedResult {
  med: Medication | undefined;
  matches: Medication[];
  ambiguous: boolean;
  meds: Medication[];
}

/**
 * 按名称查找药品：
 * - 忽略大小写精确命中直接返回；
 * - 模糊命中唯一一种时返回；
 * - 模糊命中多种时返回 ambiguous=true 与候选列表，防止误改错药。
 */
export async function findMedByName(
  name: string,
  options: { includeDeleted?: boolean; deletedOnly?: boolean } = {},
): Promise<FindMedResult> {
  const all = await listMeds(Boolean(options.includeDeleted || options.deletedOnly));
  const meds = options.deletedOnly ? all.filter((m) => Boolean(m.deleted)) : all;
  const keyword = name.trim().toLowerCase();
  if (!keyword) return { med: undefined, matches: [], ambiguous: false, meds };

  const exact = meds.filter((m) => m.name.trim().toLowerCase() === keyword);
  if (exact.length === 1) {
    return { med: exact[0], matches: exact, ambiguous: false, meds };
  }
  if (exact.length > 1) {
    return { med: undefined, matches: exact, ambiguous: true, meds };
  }

  const fuzzy = meds.filter((m) => {
    const lower = m.name.trim().toLowerCase();
    return lower.includes(keyword) || keyword.includes(lower);
  });
  if (fuzzy.length === 1) {
    return { med: fuzzy[0], matches: fuzzy, ambiguous: false, meds };
  }
  if (fuzzy.length > 1) {
    return { med: undefined, matches: fuzzy, ambiguous: true, meds };
  }
  return { med: undefined, matches: [], ambiguous: false, meds };
}

export function ambiguousMedMessage(name: string, matches: readonly Medication[]): { ok: false; 提示: string; 候选药品: string[] } {
  const names = matches.map((m) => m.name);
  return {
    ok: false,
    提示: `找到 ${names.length} 种名字里包含「${name}」的药（${names.join('、')}），请明确说出要操作哪一种`,
    候选药品: names,
  };
}

/** 解析中文相对日期或 YYYY-MM-DD；默认返回今天。 */
export function resolveLocalDateArg(
  raw: unknown,
  options: { allowFuture?: boolean } = {},
): { date: LocalDate; label: string; error?: undefined } | { date?: undefined; label?: undefined; error: string } {
  const today = toLocalDate();
  const input = str(raw);
  if (!input || input === '今天' || input === '今日' || input.toLowerCase() === 'today') {
    return { date: today, label: '今天' };
  }
  if (input === '昨天' || input === '昨日' || input.toLowerCase() === 'yesterday') {
    return { date: addLocalDays(today, -1), label: '昨天' };
  }
  if (input === '前天') {
    return { date: addLocalDays(today, -2), label: '前天' };
  }
  if (input === '大前天') {
    return { date: addLocalDays(today, -3), label: '大前天' };
  }
  if (input === '明天' || input === '明日' || input.toLowerCase() === 'tomorrow') {
    if (!options.allowFuture) return { error: '不能提前记录未来的服药状态，只支持今天或之前的日期' };
    return { date: addLocalDays(today, 1), label: '明天' };
  }
  const normalized = input.replace(/[./年月]/g, '-').replace(/日$/, '');
  const parts = normalized.split('-').filter(Boolean);
  let candidate = normalized;
  if (parts.length === 3) {
    const [y, m, d] = parts;
    candidate = `${y!.padStart(4, '0')}-${m!.padStart(2, '0')}-${d!.padStart(2, '0')}`;
  }
  if (!isLocalDate(candidate)) {
    return { error: `日期「${input}」格式看不懂，请用 YYYY-MM-DD（例如 ${today}）或「昨天」「前天」` };
  }
  if (!options.allowFuture && candidate > today) {
    return { error: `「${candidate}」还没到，不能提前记录未来日期的服药情况` };
  }
  return { date: candidate, label: candidate === today ? '今天' : candidate };
}

/** 指定日期各药各时段的状态快照，供今日/历史查询与打卡共用。 */
export async function dateSnapshot(targetDate: LocalDate) {
  const { start, end } = localDayBounds(targetDate);
  const [meds, revisions, logs] = await Promise.all([
    listMeds(),
    listScheduleRevisions(),
    listLogsByDay(start, end),
  ]);
  const medById = new Map(meds.map((m) => [m.id, m]));
  const projections = projectScheduleDate(revisions, targetDate).filter((p) => medById.has(p.revision.medId));
  return { date: targetDate, today: targetDate, meds, medById, projections, logs };
}

/** 今日各药各时段的状态快照，供查询与打卡共用 */
export async function todaySnapshot() {
  return dateSnapshot(toLocalDate());
}

export const MEDICATION_SLOT_TO_TIME: Record<Slot, string> = {
  morning: SLOT_DEFAULT_TIME.morning,
  noon: SLOT_DEFAULT_TIME.noon,
  evening: SLOT_DEFAULT_TIME.evening,
  bedtime: SLOT_DEFAULT_TIME.bedtime,
};

export function describeMedForConfirm(med: Medication): string {
  const inventory = med.inventory
    ? `${med.inventory.remaining}${med.inventory.unit || ''}`
    : '未设置库存';
  const slots = med.slots.length > 0 ? med.slots.map((s) => SLOT_LABEL[s]).join('·') : '无提醒';
  return `${med.name}（${med.dosageText || '无规格'}，${slots}，库存 ${inventory}）`;
}

export const REMINDER_MODE_VALUES: MedicationReminderMode[] = ['strong', 'fullscreen-short', 'fullscreen-persistent'];
export const PERIOD_SCOPE_VALUES: Array<Slot | 'all'> = [...SLOT_VALUES, 'all'];

/** 把未确认提醒的升级策略逐轴转成合法数值（非法输入保留原值语义：undefined = 不改）。 */
export function coerceEscalatePatch(value: unknown): Partial<EscalatePolicy> {
  const patch: Partial<EscalatePolicy> = {};
  if (!value || typeof value !== 'object') return patch;
  const raw = value as Record<string, unknown>;
  for (const key of ['repeatEveryMin', 'maxRepeats', 'notifyCaregiverAfterMin'] as const) {
    const num = Number(raw[key]);
    if (Number.isFinite(num)) patch[key] = key === 'repeatEveryMin' ? Math.max(1, Math.floor(num)) : Math.max(0, Math.floor(num));
  }
  return patch;
}
