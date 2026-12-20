import '../ui/styles/pages/med-history.css';
import { goBack } from '../router';
import { createButton } from '../ui/primitives/Button';
import { createIconButton } from '../ui/primitives/IconButton';
import { createStatusBadge, type StatusTone } from '../ui/primitives/StatusBadge';
import {
  listLogsByRange,
  listMeds,
  listScheduleRevisions,
  setOccurrenceAction,
  MedicationIntakeError,
  type IntakeMutationResult,
  getDatabaseRevision,
} from '../db/local';
import {
  type LocalDate,
  type IntakeLog,
  type Medication,
  type MedicationOccurrence,
  type Slot,
  SLOT_LABEL,
  formatMealRels,
} from '../db/schema';

export type IntakeAction = 'taken' | 'skipped';
import {
  addLocalDays,
  calculateAdherence,
  findLogForOccurrence,
  generateOccurrences,
  localDayBounds,
  toLocalDate,
} from '../domain/medicationSchedule';
import {
  el,
  renderPage,
  toast,
  emptyState,
} from '../ui/components';

/** 时间区间预设 */
export type RangePreset = '7d' | '30d' | '90d' | 'custom';

/** 历史页 UI 状态 */
export interface HistoryState {
  rangePreset: RangePreset;
  /** preset='custom' 时使用；缺省时回退到最近 30 天 */
  customStart?: LocalDate;
  customEnd?: LocalDate;
  filterMed: 'all' | string; // medId
  filterSlot: 'all' | Slot;
  filterStatus: 'all' | 'taken' | 'skipped' | 'missed';
}

/** 单条明细的展示态 */
export type HistoryItemStatus = 'taken' | 'skipped' | 'pending' | 'missed';

export interface HistoryDayItem {
  occurrence: MedicationOccurrence;
  log?: IntakeLog;
  med: Medication;
  status: HistoryItemStatus;
}

export interface HistoryDayGroup {
  date: LocalDate;
  items: HistoryDayItem[];
}

/** 编辑窗口：超过该天数的记录视为只读 */
export const HISTORY_EDIT_WINDOW_DAYS = 90;

export const DEFAULT_HISTORY_STATE: HistoryState = {
  rangePreset: '30d',
  filterMed: 'all',
  filterSlot: 'all',
  filterStatus: 'all',
};

function isLocalDate(value: unknown): value is LocalDate {
  if (typeof value !== 'string') return false;
  return /^\d{4}-\d{2}-\d{2}$/.test(value);
}

function calendarDaysBetween(start: LocalDate, end: LocalDate): number {
  const startDate = new Date(`${start}T00:00:00`);
  const endDate = new Date(`${end}T00:00:00`);
  const sUtc = Date.UTC(startDate.getFullYear(), startDate.getMonth(), startDate.getDate());
  const eUtc = Date.UTC(endDate.getFullYear(), endDate.getMonth(), endDate.getDate());
  return Math.round((eUtc - sUtc) / 86_400_000);
}

/**
 * 根据预设与 today 计算起止 LocalDate（含两端）。
 * 自定义区间跨度超过 90 天时抛 RangeError，由调用方决定如何提示用户。
 */
export function computeRangeBounds(
  state: HistoryState,
  today: LocalDate = toLocalDate(),
): { start: LocalDate; end: LocalDate } {
  if (state.rangePreset === 'custom') {
    if (!isLocalDate(state.customStart) || !isLocalDate(state.customEnd)) {
      return { start: addLocalDays(today, -29), end: today };
    }
    if (state.customStart > state.customEnd) {
      return { start: state.customEnd, end: state.customStart };
    }
    const spanDays = calendarDaysBetween(state.customStart, state.customEnd);
    if (spanDays >= HISTORY_EDIT_WINDOW_DAYS) {
      throw new RangeError('自定义区间最多 90 天');
    }
    return { start: state.customStart, end: state.customEnd };
  }
  const days: Record<Exclude<RangePreset, 'custom'>, number> = {
    '7d': 6,
    '30d': 29,
    '90d': 89,
  };
  return { start: addLocalDays(today, -days[state.rangePreset]), end: today };
}

/**
 * 把 occurrences + logs 组装成按日倒序的明细组。
 * - 已发生且 dueAt < now 但无 log → status='missed'
 * - 未来 due（dueAt > now）→ status='pending'
 * - log.status='taken' / 'skipped' → 对应状态
 */
export function groupOccurrencesByDate(
  occurrences: readonly MedicationOccurrence[],
  logs: readonly IntakeLog[],
  medById: ReadonlyMap<string, Medication>,
  now: number = Date.now(),
): HistoryDayGroup[] {
  const byDate = new Map<LocalDate, HistoryDayItem[]>();
  for (const occurrence of occurrences) {
    const med = medById.get(occurrence.medId);
    if (!med) continue;
    const log = findLogForOccurrence(occurrence, logs);
    const status: HistoryItemStatus = log?.status === 'taken'
      ? 'taken'
      : log?.status === 'skipped'
        ? 'skipped'
        : occurrence.dueAt < now
          ? 'missed'
          : 'pending';
    const item: HistoryDayItem = { occurrence, log, med, status };
    const list = byDate.get(occurrence.localDate) ?? [];
    list.push(item);
    byDate.set(occurrence.localDate, list);
  }
  const groups: HistoryDayGroup[] = [];
  for (const [date, items] of byDate) {
    items.sort((a, b) => a.occurrence.dueAt - b.occurrence.dueAt);
    groups.push({ date, items });
  }
  groups.sort((a, b) => b.date.localeCompare(a.date));
  return groups;
}

/**
 * 计算当前连续服药天数（streak）。
 */
export function computeStreak(
  dayGroups: readonly HistoryDayGroup[],
  today: LocalDate,
  now: number = Date.now(),
): number {
  const byDate = new Map(dayGroups.map((g) => [g.date, g.items] as const));
  let streak = 0;
  let cursor = today;
  let todayFullyTaken = false;
  for (let guard = 0; guard < HISTORY_EDIT_WINDOW_DAYS; guard += 1) {
    const items = byDate.get(cursor);
    const isToday = cursor === today;
    if (!items || items.length === 0) {
      if (isToday) {
        cursor = addLocalDays(cursor, -1);
        continue;
      }
      break;
    }
    const dueItems = items.filter((item) => item.occurrence.dueAt <= now);
    if (dueItems.length === 0) {
      if (isToday) {
        cursor = addLocalDays(cursor, -1);
        continue;
      }
      break;
    }
    const allTaken = dueItems.every((item) => item.status === 'taken');
    if (!allTaken) {
      if (isToday) {
        cursor = addLocalDays(cursor, -1);
        continue;
      }
      break;
    }
    if (isToday) {
      todayFullyTaken = true;
    } else {
      streak += 1;
    }
    cursor = addLocalDays(cursor, -1);
  }
  if (todayFullyTaken && streak > 0) streak += 1;
  return streak;
}

export type HistoryAction = 'taken' | 'skipped' | 'clear';

export function getActionSheetOptions(currentLog: IntakeLog | undefined): Array<{ action: HistoryAction; label: string; tone: 'primary' | 'secondary' | 'danger'; disabled: boolean }> {
  return [
    { action: 'taken', label: '标记已服', tone: 'primary', disabled: currentLog?.status === 'taken' },
    { action: 'skipped', label: '标记跳过', tone: 'secondary', disabled: currentLog?.status === 'skipped' },
    { action: 'clear', label: '清除记录', tone: 'danger', disabled: !currentLog || (currentLog.status !== 'taken' && currentLog.status !== 'skipped') },
  ];
}

export function historyActionToIntake(action: HistoryAction): IntakeAction | undefined {
  if (action === 'taken') return 'taken';
  if (action === 'skipped') return 'skipped';
  return undefined;
}

export function historyActionSuccessMessage(action: HistoryAction): string {
  switch (action) {
    case 'taken': return '已记录为已服';
    case 'skipped': return '已记录为跳过';
    case 'clear': return '已清除记录';
  }
}

export interface HistoryActionDeps {
  setOccurrenceAction: (occurrence: MedicationOccurrence, action: IntakeAction | undefined) => Promise<IntakeMutationResult>;
  toast: (msg: string) => void;
  onRefresh: () => Promise<void>;
}

export async function performHistoryAction(
  occurrence: MedicationOccurrence,
  action: HistoryAction,
  deps: HistoryActionDeps,
): Promise<{ ok: true } | { ok: false; error: MedicationIntakeError }> {
  const intakeAction = historyActionToIntake(action);
  try {
    const result = await deps.setOccurrenceAction(occurrence, intakeAction);
    deps.toast(historyActionSuccessMessage(action));
    if (result?.lowStock && result?.lowStockMessage) {
      deps.toast(result.lowStockMessage);
    }
    await deps.onRefresh();
    return { ok: true };
  } catch (error) {
    if (error instanceof MedicationIntakeError) {
      deps.toast(error.message);
      return { ok: false, error };
    }
    throw error;
  }
}

let selectedDate: LocalDate = toLocalDate(new Date());

const medHistoryCleanupByRoot = new WeakMap<HTMLElement, () => void>();
const historyTime = new Intl.DateTimeFormat('zh-CN', { hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
const historyWeekday = new Intl.DateTimeFormat('zh-CN', { weekday: 'short' });
const historyStatus: Record<HistoryItemStatus, { label: string; tone: StatusTone; action: string }> = {
  taken: { label: '已服', tone: 'success', action: '撤销' },
  skipped: { label: '跳过', tone: 'muted', action: '补卡' },
  missed: { label: '漏服', tone: 'danger', action: '补卡' },
  pending: { label: '待服', tone: 'info', action: '打卡' },
};

export async function renderMedHistoryPage(root: HTMLElement, signal?: AbortSignal): Promise<void | (() => void)> {
  medHistoryCleanupByRoot.get(root)?.();
  let today = toLocalDate(new Date());
  let requestedDate = selectedDate;
  let requestSequence = 0;
  let lastRevision = getDatabaseRevision();
  let cleaned = false;
  let displayedMonth = '';
  let loadingMonth: string | undefined;
  let dayItems = new Map<LocalDate, HistoryDayItem[]>();
  const dayButtons = new Map<LocalDate, HTMLButtonElement>();
  const saving = new Set<string>();

  const content = el('div', { class: 'page history-page' });
  const stats = el('div', { class: 'history-stats-grid' });
  const calendar = el('section', { class: 'calendar-card', 'aria-label': '按日期查看用药' });
  const monthTitle = el('h2', { class: 'calendar-month-title', 'aria-live': 'polite' });
  const week = el('div', { class: 'calendar-weekdays', 'aria-hidden': 'true' });
  for (const day of ['日', '一', '二', '三', '四', '五', '六']) {
    week.append(el('span', { text: day }));
  }
  const days = el('div', { class: 'calendar-grid' });
  const calendarTrack = el('div', { class: 'calendar-track', role: 'group', 'aria-label': '日历日期' });
  const cursor = el('span', { class: 'calendar-selection', 'aria-hidden': 'true' });
  const legend = el('div', { class: 'calendar-legend' });
  const legendItems = [
    ['all-taken', '全部已服'],
    ['partial', '部分已服'],
    ['missed', '漏服'],
    ['skipped', '跳过'],
    ['pending', '待服'],
  ] as const;
  for (const [status, label] of legendItems) {
    legend.append(el('span', { class: 'calendar-legend-item' }, [
      el('span', { class: `calendar-dot ${status}` }),
      document.createTextNode(label),
    ]));
  }

  function changeMonth(offset: number): void {
    const year = Number(requestedDate.slice(0, 4));
    const month = Number(requestedDate.slice(5, 7));
    const target = toLocalDate(new Date(year, month - 1 + offset, 1));
    void showDate(today.slice(0, 7) === target.slice(0, 7) ? today : target);
  }

  const monthHeader = el('div', { class: 'calendar-month-header' }, [
    createIconButton({ label: '上一月', icon: 'chevron-left', onClick: () => changeMonth(-1) }),
    monthTitle,
    createIconButton({ label: '下一月', icon: 'chevron-right', onClick: () => changeMonth(1) }),
  ]);
  calendarTrack.append(week, days);
  calendar.append(monthHeader, calendarTrack, legend);
  const plan = el('section', { class: 'history-plan-section', 'aria-labelledby': 'history-plan-heading' });
  const planHeading = el('h2', { class: 'history-plan-title', id: 'history-plan-heading', 'aria-live': 'polite' });
  const planSummary = el('span', { class: 'history-plan-summary' });
  const detail = el('div', { class: 'history-plan-detail' });
  plan.append(el('header', { class: 'history-plan-header' }, [planHeading, planSummary]), detail);
  content.append(stats, calendar, plan);

  const backButton = createIconButton({ icon: 'arrow-left', label: '返回', onClick: () => goBack('/settings') });
  const todayButton = createButton({
    label: '今天',
    variant: 'text',
    onClick: () => void showDate(toLocalDate(new Date())),
  });

  function renderDay(date: LocalDate, animate = false, focusOccurrenceId?: string): void {
    const oldButton = dayButtons.get(selectedDate);
    const newButton = dayButtons.get(date);
    oldButton?.setAttribute('aria-pressed', 'false');
    newButton?.setAttribute('aria-pressed', 'true');
    selectedDate = date;

    const local = new Date(`${date}T12:00:00`);
    const firstWeekday = new Date(local.getFullYear(), local.getMonth(), 1).getDay();
    const cell = firstWeekday + local.getDate() - 1;
    cursor.style.setProperty('--day-column', String(cell % 7));
    cursor.style.setProperty('--day-row', String(Math.floor(cell / 7)));

    const relative = date === today ? ' · 今天' : date === addLocalDays(today, -1) ? ' · 昨天' : '';
    planHeading.textContent = `${local.getMonth() + 1}月${local.getDate()}日 ${historyWeekday.format(local)}${relative}`;
    const items = dayItems.get(date) ?? [];
    const taken = items.filter((item) => item.status === 'taken').length;
    planSummary.textContent = items.length ? `已服 ${taken} / ${items.length} 次` : '';

    if (!items.length) {
      detail.replaceChildren(emptyState('calendar', '该日暂无用药安排'));
    } else {
      const list = el('ul', { class: 'history-plan-list' });
      let focusButton: HTMLButtonElement | undefined;
      for (const item of items) {
        const { occurrence: occ, log, med, status } = item;
        const row = el('li', { class: 'history-plan-item' });
        const time = el('time', { class: 'history-plan-time', text: occ.timeLocal });
        time.dateTime = occ.timeLocal;
        const slot = el('span', { class: 'history-plan-slot', text: SLOT_LABEL[occ.slot] });
        const timeColumn = el('div', { class: 'history-plan-time-col' }, [time, slot]);
        const dose = occ.doseQuantity != null && occ.doseUnit
          ? `${occ.doseQuantity}${occ.doseUnit}`
          : med.amountPerDose || med.dosageText;
        const meal = formatMealRels([...occ.mealRels]);
        const info = el('div', { class: 'history-plan-info' }, [
          el('div', { class: 'history-plan-name', text: med.name }),
        ]);
        const description = [dose, meal].filter(Boolean).join(' · ');
        if (description) info.append(el('div', { class: 'history-plan-meta', text: description }));

        if (log?.ackAt) {
          const at = new Date(log.ackAt);
          const day = toLocalDate(at) !== occ.localDate ? `${at.getMonth() + 1}月${at.getDate()}日 ` : '';
          info.append(el('div', { class: 'history-plan-meta history-plan-ack-time', text: `打卡 ${day}${historyTime.format(at)}` }));
        }

        const statusInfo = historyStatus[status];
        const badge = createStatusBadge(statusInfo.label, statusInfo.tone);
        badge.classList.add('history-status-badge');
        const button = createButton({
          label: statusInfo.action,
          ariaLabel: `${statusInfo.action}${med.name}`,
          variant: 'text',
          disabled: saving.has(occ.id),
          onClick: () => void updateIntake(item, button),
        });
        if (occ.id === focusOccurrenceId) focusButton = button;
        row.append(timeColumn, info, el('div', { class: 'history-plan-actions' }, [badge, button]));
        list.append(row);
      }
      detail.replaceChildren(list);
      focusButton?.focus({ preventScroll: true });
    }

    if (animate && !window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
      detail.firstElementChild?.animate([
        { opacity: 0.55, transform: 'translateY(4px)' },
        { opacity: 1, transform: 'translateY(0)' },
      ], { duration: 180, easing: 'ease-out' });
    }
  }

  async function updateIntake(item: HistoryDayItem, button: HTMLButtonElement): Promise<void> {
    const { occurrence, status } = item;
    if (saving.has(occurrence.id)) return;
    saving.add(occurrence.id);
    button.disabled = true;
    try {
      const taken = status === 'taken';
      const result = await setOccurrenceAction(occurrence, taken ? undefined : 'taken');
      toast(taken ? '已撤销打卡' : status === 'pending' ? '打卡成功' : '补卡成功');
      if (result.lowStock && result.lowStockMessage) toast(result.lowStockMessage);
      saving.delete(occurrence.id);
      const focus = selectedDate === occurrence.localDate ? occurrence.id : undefined;
      await loadMonth(requestedDate, focus);
    } catch (error) {
      toast(error instanceof MedicationIntakeError ? error.message : '操作失败');
    } finally {
      saving.delete(occurrence.id);
      button.disabled = false;
    }
  }

  async function showDate(date: LocalDate): Promise<void> {
    const month = date.slice(0, 7);
    if (month === loadingMonth) {
      requestedDate = date;
    } else if (month !== displayedMonth || loadingMonth) {
      await loadMonth(date);
      return;
    }
    requestedDate = date;
    if (month === displayedMonth && selectedDate !== date) renderDay(date, true);
  }

  async function loadMonth(date: LocalDate, focusOccurrenceId?: string): Promise<void> {
    const sequence = ++requestSequence;
    requestedDate = date;
    calendar.setAttribute('aria-busy', 'true');
    const month = date.slice(0, 7);
    loadingMonth = month;
    const monthStart: LocalDate = `${month}-01` as LocalDate;
    const first = new Date(`${monthStart}T12:00:00`);
    const year = first.getFullYear();
    const monthIndex = first.getMonth();
    const lastDay = new Date(year, monthIndex + 1, 0).getDate();
    const monthEnd = toLocalDate(new Date(year, monthIndex, lastDay));
    const now = Date.now();
    const nextToday = toLocalDate(new Date(now));
    const streakStart = addLocalDays(nextToday, -89);
    const queryStart = Math.min(localDayBounds(monthStart).start, localDayBounds(streakStart).start);
    const queryEnd = Math.max(localDayBounds(monthEnd).end, localDayBounds(nextToday).end);
    const revision = getDatabaseRevision();

    try {
      const [meds, revisions, logs] = await Promise.all([
        listMeds(),
        listScheduleRevisions(),
        listLogsByRange(queryStart, queryEnd),
      ]);
      if (cleaned || signal?.aborted || sequence !== requestSequence) return;

      today = nextToday;
      lastRevision = revision;
      const medById = new Map(meds.map((med) => [med.id, med]));
      const monthOccurrences = generateOccurrences(revisions, monthStart, monthEnd).filter((occ) => medById.has(occ.medId));
      const streakOccurrences = generateOccurrences(revisions, streakStart, today);
      const streak = computeStreak(groupOccurrencesByDate(streakOccurrences, logs, medById, now), today, now);
      const adherence = calculateAdherence(monthOccurrences, logs, now);
      dayItems = new Map(groupOccurrencesByDate(monthOccurrences, logs, medById, now).map(({ date, items }) => [date, items]));

      const adherenceText = adherence.due ? `${Math.round(adherence.adherenceRate * 100)}%` : '—';
      stats.replaceChildren(
        el('div', { class: 'history-stat-card' }, [
          el('span', { class: 'history-stat-title', text: '当月已服率' }),
          el('strong', { class: 'history-stat-num', text: adherenceText }),
          el('span', { class: 'history-stat-meta', text: adherence.due ? `已服 ${adherence.taken} / ${adherence.due} 次` : '暂无到时用药' }),
        ]),
        el('div', { class: 'history-stat-card' }, [
          el('span', { class: 'history-stat-title', text: '连续服药' }),
          el('div', { class: 'history-stat-value' }, [
            el('strong', { class: 'history-stat-num', text: String(streak) }),
            el('span', { class: 'history-stat-meta', text: '天' }),
          ]),
        ]),
      );
      monthTitle.textContent = `${year}年${monthIndex + 1}月`;

      cursor.classList.remove('can-slide');
      const cells = document.createDocumentFragment();
      dayButtons.clear();
      for (let offset = 0; offset < first.getDay(); offset++) {
        cells.append(el('span', { 'aria-hidden': 'true' }));
      }
      for (let day = 1; day <= lastDay; day++) {
        const dayDate = toLocalDate(new Date(year, monthIndex, day));
        const items = dayItems.get(dayDate) ?? [];
        const taken = items.filter((item) => item.status === 'taken').length;
        const dot = !items.length ? null
          : taken === items.length ? 'all-taken'
          : taken > 0 ? 'partial'
          : items.some((item) => item.status === 'missed') ? 'missed'
          : items.some((item) => item.status === 'pending') ? 'pending'
          : 'skipped';
        const description = legendItems.find(([status]) => status === dot)?.[1];
        const cell = createButton({
          label: String(day),
          ariaLabel: `${dayDate}${dayDate === today ? '，今天' : ''}${description ? `，${description}` : ''}`,
          variant: 'text',
          onClick: () => void showDate(dayDate),
        });
        cell.classList.add('calendar-cell');
        cell.setAttribute('aria-pressed', 'false');
        if (dayDate === today) cell.setAttribute('aria-current', 'date');
        if (dot) cell.append(el('span', { class: `calendar-dot ${dot}`, 'aria-hidden': 'true' }));
        dayButtons.set(dayDate, cell);
        cells.append(cell);
      }
      days.replaceChildren(cursor, cells);
      displayedMonth = month;
      renderDay(requestedDate, false, focusOccurrenceId);
      // Paint the selected date in place before enabling same-month motion.
      requestAnimationFrame(() => {
        requestAnimationFrame(() => {
          if (!cleaned && displayedMonth === month) cursor.classList.add('can-slide');
        });
      });
    } catch {
      if (cleaned || signal?.aborted || sequence !== requestSequence) return;
      requestedDate = selectedDate;
      if (displayedMonth) {
        toast('用药记录读取失败');
      } else {
        detail.replaceChildren(emptyState('calendar', '用药记录读取失败'), createButton({
          label: '重试',
          variant: 'text',
          onClick: () => void loadMonth(date),
        }));
      }
    } finally {
      if (sequence === requestSequence) {
        loadingMonth = undefined;
        calendar.removeAttribute('aria-busy');
      }
    }
  }

  const onActivated = () => {
    if (getDatabaseRevision() !== lastRevision || toLocalDate(new Date()) !== today) {
      void loadMonth(requestedDate);
    }
  };
  const cleanup = () => {
    if (cleaned) return;
    cleaned = true;
    root.removeEventListener('tab:activated', onActivated);
    signal?.removeEventListener('abort', cleanup);
    if (medHistoryCleanupByRoot.get(root) === cleanup) medHistoryCleanupByRoot.delete(root);
  };
  if (signal?.aborted) return;
  medHistoryCleanupByRoot.set(root, cleanup);
  signal?.addEventListener('abort', cleanup, { once: true });
  root.addEventListener('tab:activated', onActivated);

  await loadMonth(requestedDate);
  if (cleaned || signal?.aborted) return cleanup;
  renderPage({
    root,
    title: '用药日历',
    activeTab: 'today',
    topLeft: backButton,
    topRight: el('div', { class: 'history-today-action' }, [todayButton]),
    content,
  });

  return cleanup;
}
