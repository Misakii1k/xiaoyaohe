// 按顺序分药向导：一盒一盒弹卡展示「药盒长什么样、放哪些格、每格几粒」。
// 逐盒步骤只做引导，完成页确认后由调用方按具体服药时段预扣库存。
import { SLOT_LABEL, WEEKDAY_LABEL, formatMealRels, type LocalDate, type MealRel, type Medication, type Slot } from '../db/schema';
import { localDateDayOfWeek } from '../domain/medicationSchedule';
import { roundStock } from '../features/inventory';
import {
  getInventoryDeductionMode,
} from '../features/inventoryDeductionMode';
import {
  SORT_TTS_CHANGE_EVENT,
  buildSortCardSpeechText,
  buildSortSummarySpeechText,
  isSortTtsEnabled,
  resetSortTtsSessionState,
  setSortTtsEnabled,
  speakSortText,
  stopSortSpeech,
} from '../features/sortTts';
import { registerRouteTransitionCleanup, navigate } from '../router';
import { el, icon, banner, toast, SLOT_ICON } from './components';
import { Icon } from './icons/Icon';
import { createButton } from './primitives/Button';
import { createIconButton } from './primitives/IconButton';
import { openBottomSheet } from './primitives/BottomSheet';
import { doseFormLabel } from './MedOnboardWizard';

export interface SortWizardEntry {
  occurrenceId: string;
  /** 可选：多日分药时标注该时段所属日期（YYYY-MM-DD） */
  localDate?: LocalDate;
  slot: Slot;
  timeLocal: string;
  /** 每格放多少：结构化剂量或自由文本，空串显示“按医嘱” */
  doseLabel: string;
  doseQuantity?: number;
  doseUnit?: string;
  mealRels: MealRel[];
}

export interface SortWizardItem {
  med: Medication;
  photoUrl?: string;
  entries: SortWizardEntry[];
  /** 今天或所选时段内均为停药期：这盒不用分 */
  isRest: boolean;
  expired: boolean;
  /** 所选分药总天数（默认 1；提前分一周药盒时为 7） */
  totalDays?: number;
  /** 本味药在所选范围内实际需要分药的日期（已排序去重） */
  activeDates?: LocalDate[];
  /** 范围说明，如「明天（12/23）」或「未来 7 天（12/23–12/29）」 */
  rangeLabel?: string;
}

/**
 * 分药向导完成时的摘要。每项对应一种被分装的药品及其总剂量。
 * 调用方（如 ScanSort.ts）可据此调用 recordPreDeduction 预扣库存。
 */
export interface SortWizardSummary {
  items: Array<{
    medId: string;
    medName: string;
    /** 本次可安全预扣的具体时段；剂量未结构化的时段不会进入此数组。 */
    entries: Array<{ occurrenceId: string; localDate?: LocalDate; quantity: number; unit: string }>;
    totalDose: number;
    doseUnit?: string;
    /** 实际分装的时段数（不含停药/过期项，包含剂量待复核项） */
    entryCount: number;
  }>;
  completedAt: number;
}

export interface SortWizardCommitReport {
  statusText?: string;
  warnings?: string[];
}

export interface SortWizardHandle {
  close: () => void;
}

export function buildSortWizardSummary(
  items: readonly SortWizardItem[],
  completedAt = Date.now(),
): SortWizardSummary {
  return {
    items: items
      .filter((item) => !item.isRest && !item.expired)
      .map((item) => {
        const entries = item.entries.flatMap((entry) =>
          entry.occurrenceId && Number.isFinite(entry.doseQuantity) && (entry.doseQuantity as number) > 0 && entry.doseUnit?.trim()
            ? [{
                occurrenceId: entry.occurrenceId,
                ...(entry.localDate ? { localDate: entry.localDate } : {}),
                quantity: entry.doseQuantity as number,
                unit: entry.doseUnit.trim(),
              }]
            : [],
        );
        return {
          medId: item.med.id,
          medName: item.med.name,
          entries,
          totalDose: roundStock(entries.reduce((sum, entry) => sum + entry.quantity, 0)),
          doseUnit: entries[0]?.unit,
          entryCount: item.entries.length,
        };
      }),
    completedAt,
  };
}

const SLOT_ORDER: readonly Slot[] = ['morning', 'noon', 'evening', 'bedtime'];

const activeSortWizards = new Set<() => void>();
registerRouteTransitionCleanup(() => {
  for (const dispose of Array.from(activeSortWizards)) dispose();
});

export function openSortWizard(
  items: readonly SortWizardItem[],
  options: { onComplete?: (summary: SortWizardSummary) => Promise<SortWizardCommitReport | void> | SortWizardCommitReport | void } = {},
): SortWizardHandle {
  if (items.length === 0) return { close: () => undefined };

  let step = 0; // 0..items.length-1 为逐盒卡，items.length 为完成卡
  let disposed = false;
  let completing = false;
  let commitPromise: Promise<SortWizardCommitReport | void> | null = null;
  let commitReport: SortWizardCommitReport | undefined;
  let summarySubEl: HTMLParagraphElement | null = null;
  let summaryWarningsEl: HTMLDivElement | null = null;

  // 骨架沿用 .med-wizard（进度点/过渡动画共用认药向导那套样式），
  // 弹层生命周期统一交给 openBottomSheet。
  const sheet = el('section', { class: 'med-wizard' });

  const grabber = el('div', { class: 'med-wizard-grabber', 'aria-hidden': 'true' } as any);
  const progress = el('div', { class: 'med-wizard-progress' });
  progress.setAttribute('aria-live', 'polite');
  const quit = createButton({ label: '先不分了', variant: 'text' });
  quit.classList.add('med-wizard-skip');

  const speakCurrentStep = (force = false): void => {
    if (disposed) return;
    let text = '';
    if (step >= items.length) {
      text = buildSortSummarySpeechText(items);
    } else {
      const currentItem = items[step];
      if (currentItem) text = buildSortCardSpeechText(currentItem);
    }
    if (!text) return;
    void speakSortText(text, {
      force,
      onUnsupported: () => toast('当前设备暂不支持中文语音播报'),
    });
  };

  const syncTtsToggleButton = () => {
    const enabled = isSortTtsEnabled();
    ttsToggleBtn.setAttribute('aria-pressed', String(enabled));
    const label = enabled ? '关闭分药语音播报' : '开启分药语音播报';
    ttsToggleBtn.setAttribute('aria-label', label);
    ttsToggleBtn.title = label;
    ttsToggleBtn.replaceChildren(Icon(enabled ? 'volume' : 'volume-off'));
  };

  const ttsToggleBtn = createIconButton({
    icon: isSortTtsEnabled() ? 'volume' : 'volume-off',
    label: isSortTtsEnabled() ? '关闭分药语音播报' : '开启分药语音播报',
    pressed: isSortTtsEnabled(),
    onClick: () => {
      const next = !isSortTtsEnabled();
      setSortTtsEnabled(next);
      syncTtsToggleButton();
      if (!next) {
        stopSortSpeech();
        toast('已关闭分药语音播报');
      } else {
        speakCurrentStep(true);
        toast('已开启分药语音播报');
      }
    },
  });
  ttsToggleBtn.classList.add('med-wizard-tts-toggle');

  const headActions = el('div', { class: 'med-wizard-head-actions' });
  headActions.append(ttsToggleBtn, quit);
  const head = el('div', { class: 'med-wizard-head' });
  head.append(progress, headActions);
  const dots = el('div', { class: 'med-wizard-dots', 'aria-hidden': 'true' } as any);
  for (let i = 0; i < items.length; i += 1) dots.append(el('span'));
  const stage = el('div', { class: 'med-wizard-stage' });
  const actions = el('div', { class: 'med-wizard-actions' });

  sheet.append(grabber, head, dots, stage, actions);

  const onExternalTtsChange = () => {
    if (disposed) return;
    syncTtsToggleButton();
  };
  if (typeof window !== 'undefined') {
    window.addEventListener(SORT_TTS_CHANGE_EVENT, onExternalTtsChange);
  }

  const dispose = () => {
    if (disposed) return;
    disposed = true;
    stopSortSpeech();
    if (typeof window !== 'undefined') {
      window.removeEventListener(SORT_TTS_CHANGE_EVENT, onExternalTtsChange);
    }
    sheetHandle.close();
  };

  const sheetHandle = openBottomSheet({
    label: '按顺序分药',
    content: [sheet],
    className: 'med-wizard-host',
    // 逐盒引导中误点遮罩不应整盒放弃；退出走明确的「先不分了」。
    dismissOnOverlay: false,
    initialFocus: sheet,
    onBack: () => {
      if (step > 0) showStep(step - 1, -1);
      else dispose();
    },
    onClose: () => {
      disposed = true;
      stopSortSpeech();
      if (typeof window !== 'undefined') {
        window.removeEventListener(SORT_TTS_CHANGE_EVENT, onExternalTtsChange);
      }
      activeSortWizards.delete(dispose);
    },
  });

  function buildCard(index: number): HTMLElement {
    const item = items[index];
    if (!item) return el('div', { class: 'med-wizard-card' });
    const card = el('div', { class: 'med-wizard-card' });

    // 药盒照片：认盒不认字；没照片时提示去补拍
    const photoZone = el('div', { class: 'med-wizard-photo' + (item.photoUrl ? ' has-photo' : '') });
    if (item.photoUrl) {
      const img = el('img', { class: 'med-wizard-photo-img', alt: `${item.med.name} 药盒照片` } as any) as HTMLImageElement;
      img.src = item.photoUrl;
      photoZone.append(img);
    } else {
      const empty = el('div', { class: 'med-wizard-photo-empty' });
      empty.append(icon('pill'), el('strong', { html: '还没有药盒照片' }), el('span', { html: '在编辑页拍照，方便对照找药' }));
      photoZone.append(empty);
    }

    const nameRow = el('div', { class: 'med-wizard-name-row' });
    const name = el('h3', { class: 'med-wizard-name', text: item.med.name });
    const repeatBtn = createButton({
      label: '重听',
      ariaLabel: `重听 ${item.med.name}`,
      variant: 'secondary',
      icon: 'volume',
      onClick: () => {
        void speakSortText(buildSortCardSpeechText(item), {
          force: true,
          alwaysNotifyUnsupported: true,
          onUnsupported: () => toast('当前设备暂不支持中文语音播报'),
        });
      },
    });
    repeatBtn.classList.add('med-wizard-repeat-btn');
    nameRow.append(name, repeatBtn);

    const meta = el('div', { class: 'med-wizard-meta' });
    const form = doseFormLabel({ dosageText: item.med.dosageText ?? '', amountPerDose: item.med.amountPerDose ?? '' });
    if (form) meta.append(el('span', { class: 'med-wizard-chip', html: form }));
    if (item.med.dosageText) meta.append(el('span', { class: 'med-wizard-dosage', text: item.med.dosageText }));

    const identity = el('div', { class: 'med-wizard-identity' }, [photoZone, nameRow]);
    if (meta.childElementCount > 0) identity.append(meta);
    const plan = el('div', { class: 'med-wizard-plan' });
    card.append(identity, plan);

    if (item.expired) {
      plan.append(banner('warn', '已过有效期，不要分装，尽快更换。'));
    }

    if (item.isRest) {
      const restCopy = (item.totalDays ?? 1) > 1
        ? `${item.rangeLabel || '这段时间'}停药，不用分装。`
        : '今天停药，不用分装。';
      plan.append(banner('info', restCopy));
      return card;
    }

    const totalDays = item.totalDays ?? 1;
    const isMultiDay = totalDays > 1;
    const activeDates = item.activeDates?.length
      ? item.activeDates
      : [...new Set(item.entries.map((e) => e.localDate).filter((d): d is LocalDate => Boolean(d)))].sort();
    const numericEntries = item.entries.filter((e) => Number.isFinite(e.doseQuantity) && (e.doseQuantity as number) > 0 && e.doseUnit?.trim());
    const totalDose = roundStock(numericEntries.reduce((sum, e) => sum + (e.doseQuantity as number), 0));
    const totalUnit = numericEntries[0]?.doseUnit?.trim() ?? '';

    if (isMultiDay) {
      const activeDayCount = activeDates.length || totalDays;
      const dayDesc = activeDayCount >= totalDays
        ? `每天分装（共 ${activeDayCount} 天）`
        : `分装 ${activeDayCount} 天（${activeDates.map((d) => `周${WEEKDAY_LABEL[localDateDayOfWeek(d)]}`).join('、')}）`;
      const rangeBar = el('div', { class: 'med-wizard-range-bar' });
      rangeBar.append(
        el('span', { class: 'med-wizard-range-tag', text: item.rangeLabel || `共 ${totalDays} 天` }),
        el('span', { class: 'med-wizard-range-desc', text: dayDesc }),
      );
      if (totalDose > 0 && totalUnit) {
        rangeBar.append(el('strong', { class: 'med-wizard-range-total', text: `合计 ${totalDose}${totalUnit}` }));
      }
      plan.append(rangeBar);
    } else if (item.rangeLabel) {
      const rangeBar = el('div', { class: 'med-wizard-range-bar' });
      rangeBar.append(el('span', { class: 'med-wizard-range-tag', text: item.rangeLabel }));
      if (totalDose > 0 && totalUnit) {
        rangeBar.append(el('strong', { class: 'med-wizard-range-total', text: `合计 ${totalDose}${totalUnit}` }));
      }
      plan.append(rangeBar);
    }

    // 时段格：放哪格、几点吃、每格几粒、饭前饭后；支持多日与同段多条规则
    const slots = el('div', { class: 'med-wizard-slots' });
    const entriesBySlot = new Map<Slot, SortWizardEntry[]>();
    for (const entry of item.entries) {
      const list = entriesBySlot.get(entry.slot);
      if (list) list.push(entry);
      else entriesBySlot.set(entry.slot, [entry]);
    }
    for (const slot of SLOT_ORDER) {
      const slotEntries = entriesBySlot.get(slot) ?? [];
      const first = slotEntries[0];
      const cell = el('div', { class: 'med-wizard-slot' + (first ? ' is-active' : '') });
      cell.append(icon(SLOT_ICON[slot]));
      cell.append(el('span', { class: 'med-wizard-slot-name', html: SLOT_LABEL[slot] }));
      if (first) {
        if (isMultiDay) {
          cell.append(el('strong', { class: 'med-wizard-slot-amount', text: first.doseLabel || '按医嘱' }));
          cell.append(el('span', { class: 'med-wizard-slot-count', text: `×${slotEntries.length}格` }));
          const uniqueTimes = [...new Set(slotEntries.map((e) => e.timeLocal))];
          const extra = [uniqueTimes.slice(0, 2).join('/'), formatMealRels(first.mealRels)].filter(Boolean).join(' ');
          if (extra) cell.append(el('span', { class: 'med-wizard-slot-meal', text: extra }));
        } else if (slotEntries.length > 1) {
          const allHaveNum = slotEntries.every((e) => Number.isFinite(e.doseQuantity) && e.doseUnit?.trim());
          const slotUnit = first.doseUnit?.trim() ?? '';
          const sumDose = allHaveNum ? roundStock(slotEntries.reduce((s, e) => s + (e.doseQuantity as number), 0)) : 0;
          const label = sumDose > 0 && slotUnit
            ? `${slotEntries.length}次 共${sumDose}${slotUnit}`
            : `${slotEntries.length}次 ${first.doseLabel || '按医嘱'}`;
          cell.append(el('strong', { class: 'med-wizard-slot-amount', text: label }));
          const extra = [slotEntries.map((e) => e.timeLocal).join('、'), formatMealRels(first.mealRels)].filter(Boolean).join(' ');
          if (extra) cell.append(el('span', { class: 'med-wizard-slot-meal', text: extra }));
        } else {
          cell.append(el('strong', { class: 'med-wizard-slot-amount', text: first.doseLabel || '按医嘱' }));
          const extra = [first.timeLocal, formatMealRels(first.mealRels)].filter(Boolean).join(' ');
          if (extra) cell.append(el('span', { class: 'med-wizard-slot-meal', text: extra }));
        }
      } else {
        cell.append(el('span', { class: 'med-wizard-slot-amount is-none', html: '—' }));
      }
      slots.append(cell);
    }
    plan.append(el('h4', { class: 'med-wizard-plan-title', text: isMultiDay ? '每格分装用量与格数' : '分装时段与用量' }), slots);
    return card;
  }

  function renderCommitReport(): void {
    if (summarySubEl && commitReport?.statusText) {
      summarySubEl.textContent = commitReport.statusText;
    }
    if (summaryWarningsEl) {
      summaryWarningsEl.replaceChildren();
      const warnings = commitReport?.warnings ?? [];
      summaryWarningsEl.hidden = warnings.length === 0;
      for (const msg of warnings) {
        summaryWarningsEl.append(banner('warn', msg));
      }
    }
  }

  function commitOnce(): Promise<SortWizardCommitReport | void> {
    if (!commitPromise) {
      const summary = buildSortWizardSummary(items);
      commitPromise = Promise.resolve(options.onComplete?.(summary))
        .then((report) => {
          if (report && typeof report === 'object') {
            commitReport = report;
            if (!disposed) renderCommitReport();
          }
          return report;
        })
        .catch(() => undefined);
    }
    return commitPromise;
  }

  function buildSummary(): HTMLElement {
    const view = el('div', { class: 'med-wizard-summary' });
    const check = el('div', { class: 'med-wizard-check', 'aria-hidden': 'true' } as any);
    check.append(icon('check'));
    const sorted = items.filter((item) => !item.isRest && !item.expired).length;
    const rangePrefix = items.find((item) => item.rangeLabel)?.rangeLabel;
    const title = el('h3', {
      class: 'med-wizard-name',
      text: rangePrefix ? `${rangePrefix} · ${sorted} 盒药都分好了` : `${sorted} 盒药都分好了`,
    });
    const defaultSub = getInventoryDeductionMode() === 'intake'
      ? '分药不扣库存，确认服药后再扣减。'
      : '正在结算库存…';
    const sub = el('p', {
      class: 'med-wizard-sub',
      text: commitReport?.statusText ?? defaultSub,
    }) as HTMLParagraphElement;
    summarySubEl = sub;
    const warningsBox = el('div', { class: 'med-wizard-summary-warnings' }) as HTMLDivElement;
    warningsBox.hidden = true;
    summaryWarningsEl = warningsBox;
    const list = el('div', { class: 'med-wizard-summary-list' });
    for (const item of items) {
      const row = el('div', { class: 'med-wizard-summary-row' });
      const thumb = el('span', { class: 'med-wizard-summary-thumb' + (item.photoUrl ? '' : ' is-placeholder') });
      if (item.photoUrl) {
        const img = el('img', { alt: '' } as any) as HTMLImageElement;
        img.src = item.photoUrl;
        thumb.append(img);
      } else {
        thumb.append(icon('pill'));
      }
      const copy = el('div', { class: 'med-wizard-summary-copy' });
      const uniqueSlots = [...new Set(item.entries.map((entry) => SLOT_LABEL[entry.slot]))];
      const numericEntries = item.entries.filter((e) => Number.isFinite(e.doseQuantity) && (e.doseQuantity as number) > 0 && e.doseUnit?.trim());
      const itemTotal = roundStock(numericEntries.reduce((sum, e) => sum + (e.doseQuantity as number), 0));
      const itemUnit = numericEntries[0]?.doseUnit?.trim() ?? '';
      const totalSuffix = (item.totalDays ?? 1) > 1 && itemTotal > 0 && itemUnit
        ? ` · 共 ${itemTotal}${itemUnit}`
        : '';
      copy.append(
        el('strong', { text: item.med.name }),
        el('span', {
          text: item.isRest
            ? '所选时间停药，没有分'
            : item.expired
              ? '药品已过期，没有分'
              : (uniqueSlots.join('、') || '时段待补') + totalSuffix,
        }),
      );
      row.append(thumb, copy);
      list.append(row);
    }
    view.append(check, title, sub, warningsBox, list);
    renderCommitReport();
    return view;
  }

  let currentView = buildCard(0);
  stage.append(currentView);

  function showStep(next: number, direction: 1 | -1): void {
    if (disposed || next === step || next < 0) return;
    step = next;
    const old = currentView;
    const view = step >= items.length ? buildSummary() : buildCard(step);
    stage.querySelectorAll(':scope > [inert]').forEach(previous => previous.remove());
    old.inert = true;
    old.setAttribute('aria-hidden', 'true');
    old.classList.remove('is-enter-forward', 'is-enter-back');
    view.classList.add(direction > 0 ? 'is-enter-forward' : 'is-enter-back');
    old.classList.add(direction > 0 ? 'is-exit-forward' : 'is-exit-back');
    const fallback = window.setTimeout(() => old.remove(), 250);
    old.addEventListener('animationend', (event) => {
      if (event.target !== old) return;
      window.clearTimeout(fallback);
      old.remove();
    });
    currentView = view;
    stage.append(view);
    stage.scrollTop = 0;
    updateChrome();
    // 进入「都分好了」汇总页即刻落账（幂等单次），避免用户看到「都分好了」直接返回/关闭导致漏扣库存。
    if (step >= items.length) {
      void commitOnce();
    }
    speakCurrentStep();
  }

  function complete(navigateToToday: boolean): void {
    if (disposed || completing) return;
    completing = true;
    void commitOnce()
      .finally(() => {
        dispose();
        if (navigateToToday) navigate('/today');
      });
  }

  function updateChrome(): void {
    const onSummary = step >= items.length;
    progress.textContent = onSummary ? '都分好了' : `第 ${step + 1} 盒，共 ${items.length} 盒`;
    Array.from(dots.children).forEach((dot, index) => {
      dot.className = index < step ? 'is-done' : index === step ? 'is-current' : '';
    });
    dots.hidden = onSummary;
    quit.hidden = onSummary;
    actions.replaceChildren();
    if (onSummary) {
      actions.append(
        createButton({
          label: '看今日清单',
          variant: 'secondary',
          icon: 'calendar',
          onClick: () => complete(true),
        }),
        createButton({
          label: '完成',
          icon: 'check',
          onClick: () => complete(false),
        }),
      );
      return;
    }
    const item = items[step];
    if (!item) return;
    if (step > 0) {
      actions.append(createButton({ label: '上一盒', variant: 'secondary', icon: 'arrow-left', onClick: () => showStep(step - 1, -1) }));
    }
    actions.append(
      createButton({
        label: item.isRest ? '知道了，下一盒' : step === items.length - 1 ? '放好了，完成' : '放好了，下一盒',
        icon: step === items.length - 1 ? 'check' : 'chevron-right',
        onClick: () => showStep(step + 1, 1),
      }),
    );
  }

  quit.onclick = dispose;
  activeSortWizards.add(dispose);
  resetSortTtsSessionState();
  updateChrome();
  speakCurrentStep();
  return { close: dispose };
}
