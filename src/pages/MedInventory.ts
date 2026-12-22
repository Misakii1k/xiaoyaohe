import '../ui/styles/pages/inventory.css';
import {
  getMed,
  listLogs,
  listMeds,
  listRules,
  listScheduleRevisions,
  listRecentInventoryOperations,
  undoInventoryOperation,
  batchDeductInventory,
  updateMedicationInventory,
  saveMedicationProfile,
} from '../db/local';
import {
  INVENTORY_SOURCE_LABEL,
  type Medication,
  type MedicationInventory,
  type ReminderRule,
  type LocalDate,
} from '../db/schema';
import {
  classifyInventoryStatus,
  COMMON_PACKAGE_UNITS,
  describeStock,
  estimateDaysLeft,
  estimateDailyConsumption,
  getLowStockThreshold,
  getPackageUnit,
  inferSuggestedPackageUnit,
  isInventoryNeedingRestock,
  isPackageContainerUnit,
  normalizePackageUnit,
  roundStock,
  calculateBatchDeductionPreview,
  calculateRestockPlan,
  type InventoryStatus,
  type StockTone,
} from '../features/inventory';
import { buildRestockShareText, renderRestockCardPng } from '../features/restockShare';
import {
  nativeImageSaverAvailable,
  saveRestockPngToGallery,
  shareRestockPngNatively,
} from '../features/nativeImageSaver';
import { getMedPhotoUrls } from '../features/medPhotos';
import { getOrCreateMed3DImage } from '../features/aiImageGen';
import { inventoryHealthShieldImg } from '../ui/assets3d';
import { navigate } from '../router';
import { el, emptyState, icon, renderPage, toast, topbarAiPill } from '../ui/components';
import { openBottomSheet, type BottomSheetHandle } from '../ui/primitives/BottomSheet';
import { createButton } from '../ui/primitives/Button';
import { createActionDock } from '../ui/primitives/ActionDock';
import { createIconButton } from '../ui/primitives/IconButton';
import { createDateControl, createSelectControl, enhanceSelect } from '../ui/primitives/Pickers';
import { createSegmentedControl } from '../ui/primitives/SegmentedControl';
import { createStepper } from '../ui/primitives/Stepper';
import {
  toLocalDate,
  getMedicationExpiryLocalDate,
  addLocalDays,
} from '../domain/medicationSchedule';
import { matchPinyinOrText } from '../utils/pinyin';
import {
  type InventoryEntryAction,
  type InventorySpeechItem,
  type PrescriptionItemDraft,
} from '../ai/identify';
import { setPendingMedicationBatch } from '../ai/pendingMedicationBatch';
import { takePendingInventoryReview } from '../ai/pendingInventoryReview';
import { processInventoryReviewCommits } from '../features/inventoryReview';
import { openPillCounterSheet } from '../features/pillCounter';
import { openPillCountFollowupSheet } from '../features/pillCounterFollowup';
import { getInventoryDeductionModeLabel } from '../features/inventoryDeductionMode';
import { openInventoryDeductionModeSheet } from '../ui/inventoryDeductionSheet';
import {
  openBatchManualRestockSheet,
  openPhotoStockInSheet,
  openScanStockInSheet,
  openTextStockInSheet,
} from './inventory/stockInFlows';
import { resolveExpiryUpdateDecision } from './inventory/stockInUtils';

type InventoryFilter = 'all' | 'low' | 'empty' | 'unset' | 'days_low';

const STATUS_ORDER: Readonly<Record<InventoryStatus, number>> = {
  empty: 0,
  low: 1,
  days_low: 2,
  ok: 3,
  unset: 4,
};

export async function renderMedInventoryPage(root: HTMLElement, signal?: AbortSignal): Promise<void> {
  const [meds, rules] = await Promise.all([listMeds(), listRules()]);
  if (signal?.aborted) return;
  const photoUrls = await getMedPhotoUrls(meds.map((med) => med.id));
  if (signal?.aborted) return;

  const content = el('div', { class: 'page inventory-page' });

  if (meds.length === 0) {
    const addBtn = createButton({ label: '去添加药品', icon: 'plus', onClick: () => navigate('/meds/new') });
    const scanBtn = createButton({ label: '扫码添加', icon: 'scan', variant: 'secondary', onClick: () => navigate('/scan') });
    content.append(
      emptyState(
        'box',
        '还没有药品',
        '先添加药品，再记录手头还剩多少。',
        [addBtn, scanBtn],
      ),
    );
    renderPage({ root, title: '库存', activeTab: 'inventory', topRight: topbarAiPill(), content });
    return;
  }

  const openOperationsSheet = () => {
    let sheet: BottomSheetHandle | undefined;
    const title = el('h2', { class: 'inventory-sheet-title', text: '库存操作' });
    const grid = el('div', { class: 'inventory-more-grid' });

    const items: Array<{ title: string; desc: string; icon: any; onClick: () => void }> = [
      {
        title: '拍照录入',
        desc: '拍药单或药盒入库',
        icon: 'sparkles',
        onClick: () => { sheet?.close(); openInventorySmartSheet(root, sorted, rulesByMedId, signal); },
      },
      {
        title: '拍照数药片',
        desc: '点数后直接更新剩余',
        icon: 'camera',
        onClick: () => {
          sheet?.close();
          const input = el('input', {
            type: 'file',
            accept: 'image/*',
            hidden: 'true',
          } as any) as HTMLInputElement;
          document.body.append(input);
          input.onchange = () => {
            const file = input.files?.[0];
            input.remove();
            if (!file || signal?.aborted) return;
            void openPillCounterSheet({
              image: file,
              onConfirm: async (res) => {
                await openPillCountFollowupSheet({
                  count: res.count,
                  mode: res.mode,
                  onDone: async (done) => {
                    if (done.ok && !signal?.aborted) {
                      await renderMedInventoryPage(root, signal);
                    }
                  },
                });
              },
            });
          };
          input.click();
          setTimeout(() => {
            if (input.isConnected && !input.files?.length) input.remove();
          }, 60_000);
        },
      },
      {
        title: '历史操作',
        desc: '近3天变动与撤销',
        icon: 'clock',
        onClick: () => { sheet?.close(); openInventoryHistorySheet(root, signal); },
      },
      {
        title: '批量预扣',
        desc: '核对已服药扣库存',
        icon: 'box',
        onClick: () => { sheet?.close(); openBatchDeductSheet(root, meds, rules, signal); },
      },
      {
        title: '分享库存',
        desc: '导出需购或完整清单',
        icon: 'share',
        onClick: () => { sheet?.close(); openShareSheet(sorted, rulesByMedId); },
      },
      {
        title: '扣库存时机',
        desc: getInventoryDeductionModeLabel(),
        icon: 'pillbox',
        onClick: () => {
          sheet?.close();
          openInventoryDeductionModeSheet();
        },
      },
    ];

    for (const item of items) {
      const tile = el('button', {
        class: 'inventory-more-tile',
        type: 'button',
      });
      const iconWrap = el('div', { class: 'inventory-more-tile-icon' });
      iconWrap.append(icon(item.icon));
      tile.append(
        iconWrap,
        el('div', { class: 'inventory-more-tile-title', text: item.title }),
        el('div', { class: 'inventory-more-tile-desc', text: item.desc }),
      );
      tile.onclick = item.onClick;
      grid.append(tile);
    }

    const cancelBtn = createButton({ label: '取消', variant: 'text', onClick: () => sheet?.close() });
    sheet = openBottomSheet({ label: '库存操作', content: [title, grid, cancelBtn] });
  };

  const moreBtn = createIconButton({
    icon: 'dots',
    label: '更多操作',
    onClick: openOperationsSheet,
  });

  const topRight = el('div', { class: 'topbar-actions' });
  // AI 助手入口统一置于最右上角，次级「更多」按钮排在其左侧
  topRight.append(moreBtn, topbarAiPill());

  const activeRules = rules.filter((rule) => rule.enabled && !rule.deleted);
  const rulesByMedId = groupRulesByMedId(activeRules);
  const sorted = [...meds].sort((left, right) => {
    const statusDifference = STATUS_ORDER[classifyInventoryStatus(left, rulesByMedId.get(left.id) ?? [])]
      - STATUS_ORDER[classifyInventoryStatus(right, rulesByMedId.get(right.id) ?? [])];
    return statusDifference || left.name.localeCompare(right.name, 'zh-Hans-CN');
  });

  // 1. 库存概览卡片
  const lowCount = meds.filter((m) => isInventoryNeedingRestock(m, rulesByMedId.get(m.id) ?? [])).length;
  // 未录入库存不算「需补充」，但也不能让概览因此宣称「整体充足」。
  const unsetCount = meds.filter((m) => !m.inventory).length;
  const emptyCount = meds.filter((m) => m.inventory && m.inventory.remaining <= 0).length;
  const today = toLocalDate();
  const expiringCutoff = addLocalDays(today, 30);
  let expiringCount = 0;
  let expiredCount = 0;
  for (const med of meds) {
    const exp = getMedicationExpiryLocalDate(med);
    if (!exp) continue;
    if (exp < today) {
      expiredCount += 1;
    } else if (exp <= expiringCutoff) {
      expiringCount += 1;
    }
  }

  const health = expiredCount > 0 ? { tone: 'danger', label: '有药品已过期' }
    : emptyCount > 0 ? { tone: 'danger', label: '有药品缺货' }
    : lowCount > 0 ? { tone: 'warn', label: '库存待补充' }
    : expiringCount > 0 ? { tone: 'warn', label: '有药品临期' }
    : unsetCount > 0 ? { tone: 'muted', label: '库存待录入' }
    : { tone: 'ok', label: '库存充足' };
  const overviewCard = el('div', { class: 'inventory-overview-card', 'data-health': health.tone });

  const header = createButton({
    label: '',
    ariaLabel: '打开库存操作',
    variant: 'text',
    onClick: openOperationsSheet,
  });
  header.classList.add('inventory-overview-header');
  const shieldWrap = el('div', { class: 'inventory-shield-badge', 'aria-hidden': 'true' });
  shieldWrap.append(health.tone === 'ok'
    ? el('img', { class: 'inventory-shield-img', src: inventoryHealthShieldImg, alt: '' })
    : icon(health.tone === 'muted' ? 'box' : 'warn'));

  const headerText = el('div', { class: 'inventory-overview-header-text' });
  const riskParts = [
    expiredCount > 0 ? `${expiredCount} 种已过期` : '',
    expiringCount > 0 ? `${expiringCount} 种临期` : '',
    emptyCount > 0 ? `${emptyCount} 种缺货` : '',
    lowCount > emptyCount ? `${lowCount - emptyCount} 种需补充` : '',
    unsetCount > 0 ? `${unsetCount} 种未录入库存` : '',
  ].filter(Boolean);
  headerText.append(el('div', { class: 'inventory-overview-title', text: health.label }));
  if (riskParts.length > 0) {
    headerText.append(el('div', { class: 'inventory-overview-subtitle', text: riskParts.join(' · ') }));
  }

  const chevronWrap = el('div', { class: 'inventory-overview-chevron' });
  chevronWrap.append(icon('chevron-right'));

  header.replaceChildren(shieldWrap, headerText, chevronWrap);
  overviewCard.append(header);

  // 「日常服用」只数真的排了时段的药；以前没有排程时会回退成全部药品，数字对不上。
  const activeCount = meds.filter((m) => m.slots && m.slots.length > 0).length;
  const statsRow = el('div', { class: 'inventory-stats-row' });
  statsRow.append(
    createOverviewCol(`${meds.length} 种`, '全部药品', ''),
    createOverviewCol(`${activeCount} 种`, '日常服用', ''),
    createOverviewCol(`${lowCount} 种`, '需补充', lowCount > 0 ? 'low' : ''),
    createOverviewCol(`${expiredCount} 种`, '已过期', expiredCount > 0 ? 'expired' : ''),
  );
  overviewCard.append(statsRow);
  content.append(overviewCard);

  const fabAdd = el('button', {
    class: 'med-fab-add inventory-fab-add',
    type: 'button',
    'aria-label': '添加库存',
  } as any);
  fabAdd.append(icon('plus'), el('span', { text: '添加库存' }));
  fabAdd.onclick = () => openInventoryMedicationPicker(root, sorted, rulesByMedId, photoUrls, signal);
  // 2. 即时搜索栏
  const searchWrap = el('div', { class: 'inventory-main-search-wrap' });
  const searchInputWrap = el('div', { class: 'inventory-search-input-wrap' });
  const searchIcon = el('span', { class: 'search-icon' });
  searchIcon.append(icon('search'));
  const searchInput = el('input', {
    type: 'search',
    class: 'inventory-search',
    placeholder: '搜索药品名称',
    'aria-label': '搜索库存药品',
  } as any) as HTMLInputElement;
  const clearBtn = el('button', {
    type: 'button',
    class: 'search-clear-btn',
    'aria-label': '清空搜索',
  });
  clearBtn.append(icon('close'));
  clearBtn.hidden = true;
  clearBtn.onclick = () => {
    searchInput.value = '';
    clearBtn.hidden = true;
    applyFilters();
    searchInput.focus();
  };
  searchInput.addEventListener('input', () => {
    clearBtn.hidden = !searchInput.value;
    applyFilters();
  });
  searchInputWrap.append(searchIcon, searchInput, clearBtn);

  // 状态筛选 Tab
  const filterRow = el('div', { class: 'inventory-filter-tabs' });
  filterRow.hidden = true;
  const filterList: Array<{ key: InventoryFilter; label: string }> = [
    { key: 'all', label: '全部' },
    { key: 'low', label: '库存不足' },
    { key: 'days_low', label: '即将过期' },
    { key: 'empty', label: '已过期' },
  ];
  let currentFilter: InventoryFilter = 'all';

  filterList.forEach(({ key, label }) => {
    const pill = el('button', {
      class: `inventory-filter-pill${key === 'all' ? ' active' : ''}`,
      type: 'button',
      text: label,
      'aria-pressed': String(key === 'all'),
    } as any);
    pill.onclick = () => {
      currentFilter = key;
      filterRow.querySelectorAll('.inventory-filter-pill').forEach((p) => {
        p.classList.remove('active');
        p.setAttribute('aria-pressed', 'false');
      });
      pill.classList.add('active');
      pill.setAttribute('aria-pressed', 'true');
      applyFilters();
    };
    filterRow.append(pill);
  });

  const filterBtn = el('button', {
    class: 'inventory-filter-btn',
    type: 'button',
    'aria-label': '筛选',
    'aria-expanded': 'false',
  } as any);
  filterBtn.append(icon('filter'));
  filterBtn.onclick = () => {
    filterRow.hidden = !filterRow.hidden;
    filterBtn.setAttribute('aria-expanded', String(!filterRow.hidden));
  };
  searchWrap.append(searchInputWrap, filterBtn);
  content.append(searchWrap, filterRow);

  // 3. 药品卡片列表
  const list = el('div', { class: 'inventory-card-list' });
  const rowByMedId = new Map<string, HTMLElement>();
  for (const med of sorted) {
    const medRules = rulesByMedId.get(med.id) ?? [];
    const card = renderModernInventoryCard(med, medRules, photoUrls.get(med.id), () => {
      openInventoryActions(root, med, medRules, photoUrls.get(med.id), signal);
    });
    rowByMedId.set(med.id, card);
    list.append(card);
  }
  content.append(list);

  const emptyCard = el('div', { class: 'inventory-picker-empty' });
  emptyCard.append(el('p', { class: 'inventory-picker-empty-text', text: '没有找到匹配的药品' }));
  emptyCard.hidden = sorted.length > 0;
  content.append(emptyCard);

  function applyFilters(): void {
    const keyword = searchInput.value.trim();
    let visibleCount = 0;
    for (const med of sorted) {
      const row = rowByMedId.get(med.id);
      if (!row) continue;
      const medRules = rulesByMedId.get(med.id) ?? [];
      const matchesFilter = matchesInventoryFilter(med, medRules, currentFilter);
      const matchesSearch = !keyword
        || matchPinyinOrText(med.name, keyword)
        || matchPinyinOrText(med.dosageText, keyword);
      const visible = matchesFilter && matchesSearch;
      row.hidden = !visible;
      if (visible) visibleCount++;
    }
    emptyCard.hidden = visibleCount > 0;
  }

  const dock = createActionDock([fabAdd]);
  renderPage({ root, title: '库存', activeTab: 'inventory', topRight, content, actionDock: dock });

  // 从 AI 助手等入口携带待核对识别结果跳转过来时，直接拉起统一库存核对抽屉。
  const pendingReview = takePendingInventoryReview();
  if (pendingReview && pendingReview.items.length > 0 && !signal?.aborted) {
    window.setTimeout(() => {
      if (signal?.aborted) return;
      openInventoryReviewSheet(
        root,
        pendingReview.items,
        sorted,
        rulesByMedId,
        signal,
        pendingReview.failedImages ?? 0,
      );
    }, 60);
  }
}

function createOverviewCol(val: string, label: string, tone: string): HTMLElement {
  const col = el('div', { class: 'inventory-stat-col' });
  col.append(
    el('div', { class: 'inventory-stat-label', text: label }),
    el('div', { class: `inventory-stat-val ${tone}`.trim(), text: val }),
  );
  return col;
}

function renderModernInventoryCard(
  med: Medication,
  rules: ReminderRule[],
  photoUrl: string | undefined,
  onOpenActions: () => void
): HTMLElement {
  const card = el('div', { class: 'inventory-card-item' });

  // 缩略图
  const thumb = el('div', { class: 'inventory-card-thumb' });
  const img = el('img', {
    src: photoUrl || getOrCreateMed3DImage(med.id, med.name, med.amountPerDose || med.dosageText),
    alt: med.name,
  });
  thumb.append(img);

  // 信息
  const info = el('div', { class: 'inventory-card-info' });
  info.append(el('div', { class: 'inventory-card-name', text: med.name }));

  const stock = describeStock(med, rules);
  const unit = stock.unit;
  const packQuantity = med.inventory?.packageQuantity;
  const packUnit = getPackageUnit(med.inventory);
  const dose = med.dosageText || med.amountPerDose || '';
  const specLine = [dose, packQuantity != null ? `${formatQuantity(packQuantity)}${unit}/${packUnit}` : ''].filter(Boolean).join(' · ');
  if (specLine) {
    info.append(el('div', { class: 'inventory-card-spec', text: specLine }));
  }

  info.append(el('div', { class: 'inventory-card-days', text: stock.detail }));

  // 右侧状态徽章：过期风险优先于库存风险
  const right = el('div', { class: 'inventory-card-right' });
  const today = toLocalDate();
  const expiringCutoff = addLocalDays(today, 30);
  const exp = getMedicationExpiryLocalDate(med);
  const isExpired = exp ? exp < today : false;
  const isExpiring = exp ? exp <= expiringCutoff : false;

  let statusText = stock.label;
  let statusTone: StockTone = stock.tone;
  if (isExpired) {
    statusText = '已过期';
    statusTone = 'danger';
  } else if (isExpiring && stock.remaining !== 0) {
    statusText = '临期';
    statusTone = 'warn';
  }

  const statusPill = el('span', {
    class: `inventory-status-pill tone-${statusTone}`,
    text: statusText,
  });

  right.append(statusPill);
  card.append(thumb, info, right);
  card.setAttribute('role', 'button');
  card.setAttribute('tabindex', '0');
  card.setAttribute('aria-label', `${med.name} 库存操作`);
  card.onclick = onOpenActions;
  card.onkeydown = (event) => {
    if (event.key !== 'Enter' && event.key !== ' ') return;
    event.preventDefault();
    onOpenActions();
  };
  return card;
}

function groupRulesByMedId(rules: ReminderRule[]): Map<string, ReminderRule[]> {
  const grouped = new Map<string, ReminderRule[]>();
  for (const rule of rules) {
    const group = grouped.get(rule.medId) ?? [];
    group.push(rule);
    grouped.set(rule.medId, group);
  }
  return grouped;
}

function matchesInventoryFilter(
  med: Medication,
  _rules: ReminderRule[],
  filter: InventoryFilter,
): boolean {
  if (filter === 'all') return true;
  if (filter === 'low') return isInventoryNeedingRestock(med, _rules);
  const today = toLocalDate();
  const exp = getMedicationExpiryLocalDate(med);
  if (filter === 'empty') {
    return exp != null && exp < today;
  }
  if (filter === 'days_low') {
    const expiringCutoff = addLocalDays(today, 30);
    return exp != null && exp >= today && exp <= expiringCutoff;
  }
  if (filter === 'unset') return !med.inventory;
  return true;
}

function openInventoryMedicationPicker(
  root: HTMLElement,
  meds: Medication[],
  rulesByMedId: Map<string, ReminderRule[]>,
  photoUrls?: Map<string, string>,
  signal?: AbortSignal,
): void {
  let sheet: BottomSheetHandle | undefined;

  const header = el('div', { class: 'inventory-picker-header' });
  const title = el('h2', { class: 'inventory-sheet-title', text: '添加库存' });
  const newMedBtn = el('button', {
    type: 'button',
    class: 'inventory-picker-new-btn',
    text: '+ 录入新药品',
  });
  newMedBtn.onclick = () => {
    sheet?.close();
    navigate('/meds/new');
  };
  header.append(title, newMedBtn);

  // 快捷入库方式聚合区（拍照识单 / 文字订单 / 扫码入库 / 批量按盒补货），不再深藏右上角菜单
  const quickMethods = el('div', { class: 'stockin-methods-grid' });
  const openReviewFromFlow = (items: InventorySpeechItem[], meta?: { failedImages?: number }) => {
    openInventoryReviewSheet(root, items, meds, rulesByMedId, signal, meta?.failedImages ?? 0);
  };
  const methodTiles: Array<{ title: string; desc: string; icon: any; accent?: boolean; onClick: () => void }> = [
    {
      title: '拍照 / 选图识单',
      desc: '药单/药盒，最多9张',
      icon: 'camera',
      accent: true,
      onClick: () => {
        sheet?.close();
        openPhotoStockInSheet({ meds, signal, onReview: openReviewFromFlow });
      },
    },
    {
      title: '文字 / 订单入库',
      desc: '粘贴购药清单解析',
      icon: 'sparkles',
      onClick: () => {
        sheet?.close();
        openTextStockInSheet({ meds, signal, onReview: openReviewFromFlow });
      },
    },
    {
      title: '扫码连续入库',
      desc: '扫条码自动 +1盒/瓶',
      icon: 'scan',
      onClick: () => {
        sheet?.close();
        openScanStockInSheet({ meds, signal, onReview: openReviewFromFlow });
      },
    },
    {
      title: '批量按盒补货',
      desc: '多药勾选一次入库',
      icon: 'box',
      onClick: () => {
        sheet?.close();
        openBatchManualRestockSheet({
          meds,
          rulesByMedId,
          signal,
          onCommitted: async () => {
            if (!signal?.aborted) await renderMedInventoryPage(root, signal);
          },
        });
      },
    },
  ];
  for (const method of methodTiles) {
    const tile = el('button', {
      type: 'button',
      class: `stockin-method-tile${method.accent ? ' is-accent' : ''}`,
    });
    const iconWrap = el('span', { class: 'stockin-method-icon' }, [icon(method.icon)]);
    const copy = el('span', { class: 'stockin-method-copy' }, [
      el('strong', { class: 'stockin-method-title', text: method.title }),
      el('span', { class: 'stockin-method-desc', text: method.desc }),
    ]);
    tile.append(iconWrap, copy);
    tile.onclick = method.onClick;
    quickMethods.append(tile);
  }

  const singleSectionLabel = el('div', { class: 'stockin-section-label', text: '或选择单个药品手动入库' });

  const searchBar = el('div', { class: 'inventory-picker-search-bar' });
  const searchIcon = el('span', { class: 'search-icon' });
  searchIcon.append(icon('search'));
  const search = el('input', {
    type: 'search',
    class: 'inventory-picker-search',
    placeholder: '搜索药名、规格或拼音…',
    'aria-label': '搜索要入库的药品',
  } as any) as HTMLInputElement;
  const clearBtn = el('button', {
    type: 'button',
    class: 'inventory-picker-search-clear',
    'aria-label': '清空搜索',
  });
  clearBtn.append(icon('close'));
  clearBtn.hidden = true;
  clearBtn.onclick = () => {
    search.value = '';
    clearBtn.hidden = true;
    render();
    search.focus();
  };
  search.addEventListener('input', () => {
    clearBtn.hidden = !search.value;
    render();
  });
  searchBar.append(searchIcon, search, clearBtn);

  const list = el('div', { class: 'inventory-picker-list' });
  const empty = el('div', { class: 'inventory-picker-empty' });
  empty.append(
    el('p', { class: 'inventory-picker-empty-text', text: '没有匹配的药品' }),
    createButton({
      label: '新建该药品并入库',
      icon: 'plus',
      variant: 'secondary',
      onClick: () => {
        sheet?.close();
        navigate('/meds/new');
      },
    }),
  );
  empty.hidden = true;

  const render = () => {
    const keyword = search.value.trim();
    const visible = meds.filter((med) => !keyword
      || matchPinyinOrText(med.name, keyword)
      || matchPinyinOrText(med.dosageText, keyword));
    list.replaceChildren(...visible.map((med) => {
      const button = el('button', {
        class: 'inventory-picker-item',
        type: 'button',
        'aria-label': `给${med.name}添加库存`,
      } as any) as HTMLButtonElement;

      // 1. 缩略图
      const thumb = el('div', { class: 'inventory-picker-thumb' });
      const photoUrl = photoUrls?.get(med.id);
      const img = el('img', {
        src: photoUrl || getOrCreateMed3DImage(med.id, med.name, med.amountPerDose || med.dosageText),
        alt: med.name,
      });
      thumb.append(img);

      // 2. 药名与规格
      const info = el('div', { class: 'inventory-picker-info' });
      info.append(
        el('div', { class: 'inventory-picker-name', text: med.name || '未命名药品' }),
        el('div', {
          class: 'inventory-picker-spec',
          text: med.dosageText || (med.amountPerDose ? `${med.amountPerDose}/次` : '暂未设置规格'),
        }),
      );

      // 3. 右侧库存状态胶囊与箭头
      const right = el('div', { class: 'inventory-picker-right' });
      const hasStock = Boolean(med.inventory);
      const pickerStock = describeStock(med, rulesByMedId.get(med.id) ?? []);
      const statusClass = !hasStock ? 'unset' : pickerStock.tone === 'ok' ? 'ok' : 'low';
      const statusText = hasStock
        ? `当前 ${formatQuantity(med.inventory!.remaining)}${med.inventory!.unit}`
        : '尚未设置库存';
      const statusBadge = el('span', {
        class: `inventory-picker-status ${statusClass}`,
        text: statusText,
      });
      const chevronWrap = el('span', { class: 'inventory-picker-chevron' });
      chevronWrap.append(icon('chevron-right'));
      right.append(statusBadge, chevronWrap);

      button.append(thumb, info, right);
      button.onclick = () => {
        sheet?.close();
        openInventoryAddSheet(root, med, rulesByMedId.get(med.id) ?? [], signal);
      };
      return button;
    }));
    empty.hidden = visible.length > 0;
  };

  render();
  sheet = openBottomSheet({
    label: '选择要入库的药品',
    className: 'inventory-picker-sheet',
    content: [header, quickMethods, singleSectionLabel, searchBar, list, empty],
    initialFocus: search,
  });
}

function openInventoryAddSheet(
  root: HTMLElement,
  med: Medication,
  rules: ReminderRule[] = [],
  signal?: AbortSignal,
): void {
  const current = med.inventory?.remaining ?? 0;
  const defaultUnit = med.inventory?.unit?.trim() || med.doseUnit?.trim() || '片';
  const defaultPkgUnit = med.inventory?.packageUnit
    ? getPackageUnit(med.inventory)
    : inferSuggestedPackageUnit(med.name, med.dosageText, defaultUnit);
  const existingPkgQty = med.inventory?.packageQuantity;

  const title = el('h2', { class: 'inventory-sheet-title', text: `给「${med.name}」添加库存` });
  const hint = el('p', {
    class: 'inventory-sheet-hint',
    text: med.inventory
      ? `当前剩余 ${formatQuantity(current)}${med.inventory.unit}，本次数量会加到现有库存上。`
      : '这是第一次记录库存，可按散量（片/粒）或按盒/瓶直接入库。',
  });
  const form = el('div', { class: 'inventory-add-form' });

  type AddInputMode = 'unit' | 'package';
  let inputMode: AddInputMode = 'unit';

  const modeSwitch = createSegmentedControl<AddInputMode>(
    '选择入库方式',
    [
      { value: 'unit', label: `按散量（${defaultUnit}）` },
      { value: 'package', label: `按包装（盒/瓶）` },
    ],
    inputMode,
    (next) => {
      inputMode = next;
      syncModeVisibility();
      updatePreview();
    },
  );

  // ---- A. 按散量录入区（保持 .inventory-stepper-input 兼容既有习惯与测试） ----
  const unitModeSection = el('div', { class: 'inventory-mode-section' });
  const quantityLabel = el('label', { class: 'inventory-sheet-number' });
  quantityLabel.append(el('span', { text: '本次新增数量' }));

  const stepper = createStepper({
    value: null,
    min: 0,
    step: 1,
    allowEmpty: true,
    inputMode: 'decimal',
    ariaLabel: '本次新增数量',
    placeholder: existingPkgQty ? `例如 ${existingPkgQty}` : '例如 20',
  });
  const quantity = stepper.input;
  quantity.classList.add('inventory-stepper-input');
  quantityLabel.append(stepper.root);

  const presetsRow = el('div', { class: 'inventory-presets-row' });
  const presets: Array<{ label: string; value: number }> = [];
  if (existingPkgQty && existingPkgQty > 0) {
    presets.push({
      label: `+1${defaultPkgUnit} (${formatQuantity(existingPkgQty)}${defaultUnit})`,
      value: existingPkgQty,
    });
  }
  presets.push(
    { label: '+10', value: 10 },
    { label: '+20', value: 20 },
    { label: '+30', value: 30 },
  );
  for (const preset of presets) {
    const pill = el('button', {
      type: 'button',
      class: 'inventory-preset-pill',
      text: preset.label,
    });
    pill.onclick = () => {
      const prev = Number(quantity.value);
      const base = Number.isFinite(prev) && prev > 0 ? prev : 0;
      quantity.value = String(roundStock(base + preset.value));
      updatePreview();
    };
    presetsRow.append(pill);
  }
  unitModeSection.append(quantityLabel, presetsRow);

  // ---- B. 按盒 / 按瓶录入区 ----
  const packageModeSection = el('div', { class: 'inventory-mode-section' });
  const pkgTopGrid = el('div', { class: 'stockin-pkg-grid' });

  const pkgCountField = el('label', { class: 'inventory-sheet-number' });
  pkgCountField.append(el('span', { text: '新增盒 / 瓶数' }));
  const pkgCountStepper = createStepper({
    value: 1,
    min: 0,
    step: 1,
    inputMode: 'decimal',
    ariaLabel: '新增包装数量',
    placeholder: '例如 2',
  });
  pkgCountField.append(pkgCountStepper.root);

  const pkgUnitField = el('div', { class: 'inventory-sheet-number' });
  pkgUnitField.append(el('span', { text: '包装类型' }));
  const pkgUnitSelect = createSelectControl({
    value: defaultPkgUnit,
    options: [
      ...COMMON_PACKAGE_UNITS.map((u) => ({ value: u, label: u })),
      ...(COMMON_PACKAGE_UNITS.includes(defaultPkgUnit as any) ? [] : [{ value: defaultPkgUnit, label: defaultPkgUnit }]),
    ],
    ariaLabel: '包装类型',
  });
  pkgUnitField.append(pkgUnitSelect.root);
  pkgTopGrid.append(pkgCountField, pkgUnitField);

  const pkgPresetsRow = el('div', { class: 'inventory-presets-row' });
  for (const count of [1, 2, 3, 5]) {
    const pill = el('button', {
      type: 'button',
      class: 'inventory-preset-pill',
      text: `+${count}`,
    });
    pill.onclick = () => {
      const prev = Number(pkgCountStepper.input.value);
      const base = Number.isFinite(prev) && prev > 0 ? prev : 0;
      pkgCountStepper.input.value = String(roundStock(base + count));
      updatePreview();
    };
    pkgPresetsRow.append(pill);
  }

  const perPkgLabelSpan = el('span', { text: `每${defaultPkgUnit}含多少${defaultUnit}（自动记住）` });
  const perPkgField = el('label', { class: 'inventory-sheet-number' });
  perPkgField.append(perPkgLabelSpan);
  const perPkgStepper = createStepper({
    value: existingPkgQty ?? null,
    min: 0,
    step: 1,
    allowEmpty: true,
    inputMode: 'decimal',
    ariaLabel: '每包装数量',
    placeholder: '例如 10 / 28 / 30',
  });
  perPkgField.append(perPkgStepper.root);

  packageModeSection.append(pkgTopGrid, pkgPresetsRow, perPkgField);

  const unitLabel = el('label', { class: 'inventory-sheet-number' });
  unitLabel.append(el('span', { text: '最小记账单位' }));
  const unit = el('input', {
    type: 'text',
    value: defaultUnit,
    placeholder: '片 / 粒 / 袋 / mL',
    readOnly: Boolean(med.inventory?.unit),
  } as any) as HTMLInputElement;
  unitLabel.append(unit);

  const syncModeVisibility = () => {
    unitModeSection.hidden = inputMode !== 'unit';
    packageModeSection.hidden = inputMode !== 'package';
    const currentPkgUnit = normalizePackageUnit(pkgUnitSelect.select.value) || '盒';
    const currentUnit = unit.value.trim() || defaultUnit;
    const isContainer = isPackageContainerUnit(currentUnit);
    perPkgField.hidden = isContainer;
    perPkgLabelSpan.textContent = `每${currentPkgUnit}含多少${currentUnit}（自动记住）`;
  };

  // 药品有效期
  const currentExpiry = getMedicationExpiryLocalDate(med);
  const expiryControl = createDateControl({
    value: currentExpiry,
    placeholder: '选择日期',
    ariaLabel: '药品有效期',
  });
  const expiryField = el('div', { class: 'inventory-sheet-field' });
  expiryField.append(el('span', { text: '药品有效期（可选）' }), expiryControl.root);

  // 动态预测卡片
  const previewCard = el('div', { class: 'inventory-add-preview-card', 'aria-live': 'polite' } as any);
  const formulaRow = el('div', { class: 'inventory-preview-row' });
  const stockRow = el('div', { class: 'inventory-preview-row' });
  const daysRow = el('div', { class: 'inventory-preview-row' });
  const expiryRow = el('div', { class: 'inventory-preview-row' });
  previewCard.append(formulaRow, stockRow, daysRow, expiryRow);

  const daily = estimateDailyConsumption(med, rules);

  const computeEffectiveAdd = (): {
    amount: number;
    displayUnit: string;
    pkgCount?: number;
    pkgUnit?: string;
    perPkg?: number;
    needsPerPkg: boolean;
  } => {
    const displayUnit = unit.value.trim() || med.inventory?.unit || '片';
    if (inputMode === 'unit') {
      const raw = Number(quantity.value);
      return {
        amount: Number.isFinite(raw) && raw > 0 ? roundStock(raw) : 0,
        displayUnit,
        needsPerPkg: false,
      };
    }
    const pkgUnit = normalizePackageUnit(pkgUnitSelect.select.value) || '盒';
    const rawCount = Number(pkgCountStepper.input.value);
    const pkgCount = Number.isFinite(rawCount) && rawCount > 0 ? roundStock(rawCount) : 0;
    if (isPackageContainerUnit(displayUnit)) {
      return { amount: pkgCount, displayUnit, pkgCount, pkgUnit, needsPerPkg: false };
    }
    const rawPer = Number(perPkgStepper.input.value);
    const perPkg = Number.isFinite(rawPer) && rawPer > 0 ? roundStock(rawPer) : 0;
    return {
      amount: pkgCount > 0 && perPkg > 0 ? roundStock(pkgCount * perPkg) : 0,
      displayUnit,
      pkgCount,
      pkgUnit,
      perPkg: perPkg > 0 ? perPkg : undefined,
      needsPerPkg: pkgCount > 0 && perPkg <= 0,
    };
  };

  const updatePreview = () => {
    const calc = computeEffectiveAdd();
    const safeAmount = calc.amount;
    const displayUnit = calc.displayUnit || '单位';
    const nextStock = roundStock(current + safeAmount);

    if (inputMode === 'package' && calc.pkgCount && calc.pkgCount > 0) {
      if (calc.needsPerPkg) {
        formulaRow.replaceChildren(
          el('span', { class: 'inventory-preview-label', text: '包装换算：' }),
          el('span', {
            style: 'color: var(--color-warning); font-weight: 600;',
            text: `请填写每${calc.pkgUnit}含多少${displayUnit}`,
          }),
        );
      } else if (calc.perPkg) {
        formulaRow.replaceChildren(
          el('span', { class: 'inventory-preview-label', text: '包装换算：' }),
          el('strong', {
            class: 'inventory-preview-highlight',
            text: `${formatQuantity(calc.pkgCount)}${calc.pkgUnit} × ${formatQuantity(calc.perPkg)}${displayUnit}/${calc.pkgUnit} = +${formatQuantity(safeAmount)}${displayUnit}`,
          }),
        );
      } else {
        formulaRow.replaceChildren();
      }
    } else {
      formulaRow.replaceChildren();
    }

    // 库存变化行：没填数量时不摆「0 → 0」这种空对空，直接说明下一步。
    if (safeAmount > 0) {
      stockRow.replaceChildren(
        el('span', { class: 'inventory-preview-label', text: '库存变化：' }),
        el('span', { class: 'inventory-preview-val', text: `当前 ${formatQuantity(current)}${displayUnit} → 入库后 ` }),
        el('strong', { class: 'inventory-preview-highlight', text: `${formatQuantity(nextStock)}${displayUnit}` }),
        el('span', { class: 'inventory-preview-delta', text: ` (+${formatQuantity(safeAmount)}${displayUnit})` }),
      );
    } else {
      stockRow.replaceChildren(
        el('span', { class: 'inventory-preview-label', text: '库存变化：' }),
        el('span', {
          class: 'inventory-preview-muted',
          text: `当前 ${formatQuantity(current)}${displayUnit}，填入数量后显示入库结果`,
        }),
      );
    }

    // 可用天数变化行
    if (daily <= 0) {
      daysRow.replaceChildren(
        el('span', { class: 'inventory-preview-label', text: '可用天数：' }),
        el('span', { class: 'inventory-preview-muted', text: '未配置用药计划，暂无法推算天数' }),
      );
    } else if (safeAmount > 0) {
      const currentDays = current > 0 ? Math.floor(current / daily) : 0;
      const nextDays = nextStock > 0 ? Math.floor(nextStock / daily) : 0;
      const deltaDays = nextDays - currentDays;
      daysRow.replaceChildren(
        el('span', { class: 'inventory-preview-label', text: '可用天数：' }),
        el('span', { class: 'inventory-preview-val', text: `约 ${currentDays} 天 → 约 ` }),
        el('strong', { class: 'inventory-preview-highlight', text: `${nextDays} 天` }),
        deltaDays > 0
          ? el('span', { class: 'inventory-preview-delta', text: ` (+${deltaDays} 天)` })
          : el('span', { text: '' }),
      );
    } else {
      daysRow.replaceChildren(
        el('span', { class: 'inventory-preview-label', text: '可用天数：' }),
        el('span', {
          class: 'inventory-preview-muted',
          text: current > 0 ? `当前约 ${Math.floor(current / daily)} 天` : '现在没有库存',
        }),
      );
    }

    // 有效期提示行
    const expVal = expiryControl.input.value.trim();
    if (expVal) {
      const today = toLocalDate();
      const expiringCutoff = addLocalDays(today, 30);
      if (expVal < today) {
        expiryRow.replaceChildren(
          el('span', { class: 'inventory-preview-label', text: '效期状态：' }),
          el('span', { style: 'color: var(--color-danger); font-weight: 600;', text: `已过期（${expVal}）` }),
        );
      } else if (expVal <= expiringCutoff) {
        expiryRow.replaceChildren(
          el('span', { class: 'inventory-preview-label', text: '效期状态：' }),
          el('span', { style: 'color: var(--color-warning); font-weight: 600;', text: `即将过期（${expVal}）` }),
        );
      } else {
        expiryRow.replaceChildren(
          el('span', { class: 'inventory-preview-label', text: '效期状态：' }),
          el('span', { class: 'inventory-preview-muted', text: `有效期至 ${expVal}` }),
        );
      }
    } else {
      expiryRow.replaceChildren();
    }
  };

  quantity.addEventListener('input', updatePreview);
  quantity.addEventListener('change', updatePreview);
  pkgCountStepper.input.addEventListener('input', updatePreview);
  pkgCountStepper.input.addEventListener('change', updatePreview);
  perPkgStepper.input.addEventListener('input', updatePreview);
  perPkgStepper.input.addEventListener('change', updatePreview);
  pkgUnitSelect.select.addEventListener('change', () => {
    syncModeVisibility();
    updatePreview();
  });
  unit.addEventListener('input', () => {
    syncModeVisibility();
    updatePreview();
  });
  expiryControl.input.addEventListener('change', updatePreview);
  expiryControl.input.addEventListener('input', updatePreview);
  syncModeVisibility();
  updatePreview();
  form.append(modeSwitch, unitModeSection, packageModeSection, unitLabel, expiryField, previewCard);

  const actions = el('div', { class: 'inventory-sheet-actions' });
  let sheet: BottomSheetHandle | undefined;
  /** 库存已加成功但效期保存失败的中间态：重试时只补效期，不再重复入库。 */
  let inventoryCommitted: Medication | undefined;
  const save = createButton({
    label: '确认添加库存',
    icon: 'plus',
    onClick: async () => {
      const calc = computeEffectiveAdd();
      const displayUnit = unit.value.trim();
      if (!displayUnit) {
        toast('请填写库存单位');
        unit.focus();
        return;
      }
      if (calc.needsPerPkg) {
        toast(`请填写每${calc.pkgUnit}含多少${displayUnit}`);
        perPkgStepper.input.focus();
        return;
      }
      if (!Number.isFinite(calc.amount) || calc.amount <= 0) {
        toast('请输入大于 0 的入库数量');
        (inputMode === 'package' ? pkgCountStepper.input : quantity).focus();
        return;
      }
      save.disabled = true;
      try {
        let committedMed = inventoryCommitted;
        if (!committedMed) {
          const currentDetails: Omit<MedicationInventory, 'remaining' | 'unit'> = {
            packageQuantity: med.inventory?.packageQuantity,
            packageUnit: med.inventory?.packageUnit,
            lowThreshold: med.inventory?.lowThreshold,
            sourceNote: med.inventory?.sourceNote,
            lastReminderAt: med.inventory?.lastReminderAt,
          };
          const nextDetails: Omit<MedicationInventory, 'remaining' | 'unit'> = { ...currentDetails };
          let metadataChanged = false;
          if (inputMode === 'package') {
            if (calc.pkgUnit && calc.pkgUnit !== currentDetails.packageUnit) {
              nextDetails.packageUnit = calc.pkgUnit;
              metadataChanged = true;
            }
            if (calc.perPkg && calc.perPkg !== currentDetails.packageQuantity) {
              nextDetails.packageQuantity = calc.perPkg;
              metadataChanged = true;
            }
          }
          const sourceNote = inputMode === 'package' && calc.pkgCount && calc.perPkg
            ? `手动入库 +${formatQuantity(calc.pkgCount)}${calc.pkgUnit}（每${calc.pkgUnit}${formatQuantity(calc.perPkg)}${displayUnit}，共+${formatQuantity(calc.amount)}${displayUnit}）`
            : `手动入库 +${formatQuantity(calc.amount)}${displayUnit}`;
          const result = await updateMedicationInventory(
            med.id,
            {
              action: 'add',
              quantity: roundStock(calc.amount),
              unit: displayUnit,
              ...(metadataChanged ? { metadata: { expected: currentDetails, value: nextDetails } } : {}),
            },
            { source: 'manual', sourceNote },
          );
          committedMed = result.med;
          inventoryCommitted = committedMed;
        }
        const nextExpiry = expiryControl.input.value.trim();
        if (nextExpiry !== (currentExpiry || '')) {
          const draftMed = {
            ...committedMed,
            expiryLocalDate: (nextExpiry as LocalDate) || undefined,
          };
          delete (draftMed as any).expiryDate;
          delete (draftMed as any).expirySourceTimestamp;
          if (!nextExpiry) {
            delete (draftMed as any).expiryLocalDate;
          }
          const saved = await saveMedicationProfile(draftMed, {
            isNew: false,
            expectedProfile: committedMed,
            expectedInventory: committedMed.inventory,
          });
          committedMed = saved.med;
          inventoryCommitted = committedMed;
        }
        sheet?.close();
        if (signal?.aborted) return;
        toast(`已入库，现剩 ${formatQuantity(committedMed.inventory!.remaining)}${committedMed.inventory!.unit}`);
        await renderMedInventoryPage(root, signal);
      } catch (error) {
        save.disabled = false;
        toast(error instanceof Error ? error.message : '库存保存失败，请稍后重试');
      }
    },
  });
  actions.append(save, createButton({ label: '取消', variant: 'text', onClick: () => sheet?.close() }));
  sheet = openBottomSheet({
    label: `给${med.name}添加库存`,
    className: 'inventory-add-sheet',
    content: [title, hint, form, actions],
    initialFocus: quantity,
  });
}

function openInventoryActions(
  root: HTMLElement,
  med: Medication,
  rules: ReminderRule[] = [],
  photoUrl?: string,
  signal?: AbortSignal,
): void {
  let sheet: BottomSheetHandle | undefined;

  // 1. 顶部药品概览摘要（主角药名 + 规格 + 结构化双列指标条）
  const summary = el('div', { class: 'inventory-actions-summary-card' });
  const summaryTop = el('div', { class: 'inventory-actions-summary-top' });
  const thumb = el('div', { class: 'inventory-actions-summary-thumb' });
  thumb.append(el('img', {
    src: photoUrl || getOrCreateMed3DImage(med.id, med.name, med.amountPerDose || med.dosageText),
    alt: med.name,
  }));
  const lowThreshold = getLowStockThreshold(med);
  const summaryStock = describeStock(med, rules);
  const summaryInfo = el('div', { class: 'inventory-actions-summary-info' });
  const specLine = [med.dosageText, med.amountPerDose && med.amountPerDose !== med.dosageText ? `每次 ${med.amountPerDose}` : ''].filter(Boolean).join(' · ');
  summaryInfo.append(
    el('div', { class: 'inventory-actions-summary-title', text: med.name || '未命名药品' }),
    ...(specLine ? [el('div', { class: 'inventory-actions-summary-spec', text: specLine })] : []),
  );
  const statusPill = el('span', {
    class: `inventory-status-pill tone-${summaryStock.tone}`,
    text: summaryStock.label,
  });
  summaryTop.append(thumb, summaryInfo, statusPill);
  summary.append(summaryTop);

  if (med.inventory) {
    const metrics = el('div', { class: 'inventory-actions-metrics' }, [
      el('div', { class: 'inventory-actions-metric' }, [
        el('span', { class: 'inventory-actions-metric-label', text: '当前剩余' }),
        el('strong', {
          class: 'inventory-actions-metric-value',
          text: `${formatQuantity(med.inventory.remaining)}${med.inventory.unit}`,
        }),
        el('span', {
          class: 'inventory-actions-metric-sub',
          text: `警戒线 ${formatQuantity(lowThreshold)}${med.inventory.unit}`,
        }),
      ]),
      el('div', { class: 'inventory-actions-metric' }, [
        el('span', { class: 'inventory-actions-metric-label', text: '预计可用' }),
        el('strong', {
          class: 'inventory-actions-metric-value',
          text: summaryStock.daysLeft != null ? `约 ${summaryStock.daysLeft} 天` : '按需服用',
        }),
        el('span', {
          class: 'inventory-actions-metric-sub',
          text: summaryStock.detail,
        }),
      ]),
    ]);
    summary.append(metrics);
  } else {
    summary.append(el('div', {
      class: 'inventory-actions-summary-sub',
      text: '尚未设置库存，点击下方按钮即可快速入库',
    }));
  }

  const editInventory = () => {
    sheet?.close();
    navigate(`/meds/${med.id}/edit`);
  };

  if (!med.inventory) {
    const actions = el('div', { class: 'inventory-sheet-actions' });
    actions.append(
      createButton({
        label: '添加库存',
        icon: 'plus',
        onClick: () => {
          sheet?.close();
          openInventoryAddSheet(root, med, rules, signal);
        },
      }),
      createButton({ label: '编辑药品详情', icon: 'edit', variant: 'secondary', onClick: editInventory }),
      createButton({ label: '取消', variant: 'text', onClick: () => sheet?.close() }),
    );
    sheet = openBottomSheet({ label: `${med.name}库存操作`, content: [summary, actions] });
    return;
  }

  const save = async (
    quantity: number,
    action: 'set' | 'add' | 'mark_empty' = 'set',
  ): Promise<void> => {
    sheet?.close();
    try {
      const { remaining: expectedRemaining, unit } = med.inventory!;
      const committed = await updateMedicationInventory(
        med.id,
        action === 'add'
          ? { action, quantity, unit }
          : action === 'mark_empty'
            ? { action, unit, expectedRemaining, expectedUnit: unit }
            : { action, remaining: roundStock(Math.max(0, quantity)), unit, expectedRemaining, expectedUnit: unit },
        {
          source: 'manual',
          sourceNote: action === 'add' ? `手动补货 +${quantity}${unit}` : action === 'mark_empty' ? '手动标记用完' : `手动设置库存为 ${quantity}${unit}`,
        },
      );
      if (signal?.aborted) return;
      const inventory = committed.med.inventory!;
      toast(`库存已更新，剩余 ${formatQuantity(inventory.remaining)}${inventory.unit}`);
      await renderMedInventoryPage(root, signal);
    } catch (error) {
      toast(error instanceof Error ? error.message : '库存保存失败，请稍后重试');
    }
  };

  const content: HTMLElement[] = [summary];

  // 2. 核心补货操作区
  const actionPkgUnit = getPackageUnit(med.inventory);
  const coreActions = el('div', {
    class: `inventory-actions-core${med.inventory.packageQuantity ? ' has-box' : ''}`,
  });
  coreActions.append(createButton({
    label: '添加库存',
    icon: 'plus',
    onClick: () => {
      sheet?.close();
      openInventoryAddSheet(root, med, rules, signal);
    },
  }));
  if (med.inventory.packageQuantity) {
    coreActions.append(createButton({
      label: `补一${actionPkgUnit} +${formatQuantity(med.inventory.packageQuantity)}`,
      variant: 'secondary',
      icon: 'box',
      onClick: () => void save(med.inventory!.packageQuantity!, 'add'),
    }));
  }
  content.push(coreActions);

  // 3. 校准剩余数量卡片
  const adjustCard = el('div', { class: 'inventory-adjust-card' });
  adjustCard.append(el('div', { class: 'inventory-adjust-title', text: `校准剩余数量（${med.inventory.unit}）` }));
  const adjustControls = el('div', { class: 'inventory-adjust-controls' });

  const adjustStepper = createStepper({
    value: med.inventory.remaining,
    min: 0,
    step: 1,
    inputMode: 'decimal',
    ariaLabel: `校准剩余数量（${med.inventory.unit}）`,
  });
  const numberInput = adjustStepper.input;
  numberInput.classList.add('inventory-stepper-input');

  const saveAdjustBtn = createButton({
    label: '保存',
    variant: 'secondary',
    onClick: () => {
      const next = Number(numberInput.value);
      if (!Number.isFinite(next) || next < 0) {
        toast('请输入不小于 0 的剩余数量');
        numberInput.focus();
        return;
      }
      void save(next);
    },
  });
  saveAdjustBtn.classList.add('inventory-adjust-save-btn');

  adjustControls.append(adjustStepper.root, saveAdjustBtn);
  adjustCard.append(adjustControls);
  content.push(adjustCard);

  // 4. 底部次要与危险操作（双列并排次要动作，告别 4 按钮垂直堆砌）
  const footerActions = el('div', { class: 'inventory-sheet-actions' });
  const secondaryRow = el('div', { class: 'inventory-actions-secondary-row' });
  if (med.inventory.packageQuantity) {
    secondaryRow.append(createButton({
      label: `设为整${actionPkgUnit}`,
      variant: 'secondary',
      onClick: () => void save(med.inventory!.packageQuantity!),
    }));
  }
  secondaryRow.append(createButton({
    label: '编辑药品',
    variant: 'secondary',
    icon: 'edit',
    onClick: editInventory,
  }));
  footerActions.append(secondaryRow);

  const tailRow = el('div', { class: 'inventory-actions-tail-row' });
  if (med.inventory.remaining > 0) {
    tailRow.append(createButton({
      label: '标记用完',
      variant: 'danger',
      onClick: () => void save(0, 'mark_empty'),
    }));
  }
  tailRow.append(createButton({ label: '取消', variant: 'text', onClick: () => sheet?.close() }));
  footerActions.append(tailRow);
  content.push(footerActions);

  sheet = openBottomSheet({
    label: `${med.name}库存操作`,
    content,
    initialFocus: coreActions.querySelector<HTMLButtonElement>('button') ?? undefined,
  });
}

function formatQuantity(value: number): string {
  return Number.isInteger(value) ? String(value) : String(roundStock(value));
}

/** 把库存按"需购买 / 全部"两种范围整理成可分享的纯文本清单。 */
function buildShareText(
  scope: 'low' | 'all',
  sorted: Medication[],
  rulesByMedId: Map<string, ReminderRule[]>,
): string {
  const today = toLocalDate();
  const title = scope === 'low' ? '【小药盒·需购买清单】' : '【小药盒·库存清单】';
  const rows: string[] = [];
  for (const med of sorted) {
    const medRules = rulesByMedId.get(med.id) ?? [];
    const status = classifyInventoryStatus(med, medRules);
    if (scope === 'low' && status !== 'empty' && status !== 'low' && status !== 'days_low') continue;
    if (med.inventory) {
      const daysLeft = estimateDaysLeft(med, medRules);
      if (med.inventory.remaining <= 0) {
        rows.push(`- ${med.name}：已用完`);
      } else {
        const days = daysLeft != null ? `（约 ${daysLeft} 天）` : '';
        rows.push(`- ${med.name}：剩余 ${formatQuantity(med.inventory.remaining)}${med.inventory.unit}${days}`);
      }
    } else {
      rows.push(`- ${med.name}：未设置库存`);
    }
  }
  if (rows.length === 0) {
    return scope === 'low' ? `${title} ${today}\n\n目前没有需要补充的药品，库存都很充足。` : `${title} ${today}\n\n还没有记录库存的药品。`;
  }
  return `${title} ${today}\n\n${rows.join('\n')}`;
}

/** 调系统分享，不支持时复制到剪贴板兜底。用户取消分享静默处理。 */
async function shareInventory(text: string): Promise<void> {
  const nav = navigator as Navigator & { share?: (data: { title?: string; text: string }) => Promise<void> };
  if (nav.share) {
    try {
      await nav.share({ title: '小药盒·库存清单', text });
      return;
    } catch {
      // 用户取消或分享失败 → 走剪贴板兜底
    }
  }
  try {
    await navigator.clipboard.writeText(text);
    toast('清单已复制，可粘贴到微信发送');
  } catch {
    toast('分享不可用，请长按复制');
  }
}

/** 下载生成的 PNG 图片到本地（桌面浏览器与不支持文件分享时的可靠兜底）。 */
function downloadPngBlob(blob: Blob, filename: string): void {
  const url = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = url;
  link.download = filename;
  link.style.display = 'none';
  document.body.append(link);
  link.click();
  link.remove();
  window.setTimeout(() => URL.revokeObjectURL(url), 10_000);
}

/** 优先调起系统图片分享（微信等）；不支持文件分享时自动回落保存到相册。 */
async function shareRestockImage(png: { blob: Blob; dataUrl: string; filename: string }): Promise<void> {
  // 安卓 App 的 WebView 不支持网页分享与 blob 下载，统一走原生分享面板。
  if (nativeImageSaverAvailable()) {
    if (await shareRestockPngNatively(png.dataUrl, png.filename)) return;
    if (await saveRestockPngToGallery(png.dataUrl, png.filename)) {
      toast('已保存到相册，可在微信中手动发送');
      return;
    }
    toast('分享失败，请稍后重试');
    return;
  }
  const nav = navigator as Navigator & {
    share?: (data: { title?: string; files?: File[] }) => Promise<void>;
    canShare?: (data: { files?: File[] }) => boolean;
  };
  if (typeof File !== 'undefined' && nav.share) {
    try {
      const file = new File([png.blob], png.filename, { type: 'image/png' });
      if (!nav.canShare || nav.canShare({ files: [file] })) {
        await nav.share({ title: '小药盒·购药对账单', files: [file] });
        return;
      }
    } catch (err) {
      if (err instanceof DOMException && err.name === 'AbortError') return;
      // 不支持或失败 → 回落保存 PNG
    }
  }
  downloadPngBlob(png.blob, png.filename);
  toast('已保存对账图片，可在相册或下载中发送');
}

type RestockScopeOption = 'urgent' | '14' | '30' | '60';
type RestockFormatOption = 'image' | 'text';

/** 需购买清单导出弹层：可选备药天数 + 图片卡片/文字清单两种形式，实时预览并一键分享或保存。 */
function openRestockShareSheet(sorted: Medication[], rulesByMedId: Map<string, ReminderRule[]>): void {
  const allActiveRules: ReminderRule[] = [];
  for (const list of rulesByMedId.values()) allActiveRules.push(...list);

  let selectedScope: RestockScopeOption = 'urgent';
  let selectedFormat: RestockFormatOption = 'image';
  let latestPng: { blob: Blob; dataUrl: string; filename: string } | null = null;
  let latestText = '';
  let renderSeq = 0;
  let sheet: BottomSheetHandle | undefined;

  const title = el('h2', { class: 'inventory-sheet-title', text: '需购买清单' });
  const hint = el('p', {
    class: 'inventory-sheet-hint',
    text: '选择备药天数，导出图片卡片或文字清单。',
  });

  const controls = el('div', { class: 'restock-share-controls' });
  const scopeControl = createSegmentedControl<RestockScopeOption>(
    '选择备药范围',
    [
      { value: 'urgent', label: '仅缺药' },
      { value: '14', label: '14 天' },
      { value: '30', label: '30 天' },
      { value: '60', label: '60 天' },
    ],
    selectedScope,
    (next) => {
      selectedScope = next;
      void refreshPreview();
    },
  );
  const formatControl = createSegmentedControl<RestockFormatOption>(
    '选择分享形式',
    [
      { value: 'image', label: '图片卡片' },
      { value: 'text', label: '文字清单' },
    ],
    selectedFormat,
    (next) => {
      selectedFormat = next;
      syncActionLabels();
      void refreshPreview();
    },
  );

  const scopeHint = el('div', { class: 'restock-share-meta' });
  controls.append(
    el('div', { class: 'restock-share-control-group' }, [
      el('span', { class: 'restock-share-control-label', text: '核算范围 / 备药天数' }),
      scopeControl,
    ]),
    el('div', { class: 'restock-share-control-group' }, [
      el('span', { class: 'restock-share-control-label', text: '分享形式' }),
      formatControl,
    ]),
    scopeHint,
  );

  const previewHost = el('div', { class: 'restock-share-preview' });

  const primaryBtn = createButton({
    label: '分享对账图片',
    icon: 'share',
    onClick: async () => {
      if (selectedFormat === 'image') {
        if (!latestPng) return;
        await shareRestockImage(latestPng);
      } else {
        await shareInventory(latestText);
      }
    },
  }) as HTMLButtonElement;

  const secondaryBtn = createButton({
    label: '保存图片',
    variant: 'secondary',
    icon: 'box',
    onClick: async () => {
      if (selectedFormat === 'image') {
        if (!latestPng) return;
        if (nativeImageSaverAvailable()) {
          const saved = await saveRestockPngToGallery(latestPng.dataUrl, latestPng.filename);
          toast(saved ? '已保存到相册 · 相册/小药盒' : '保存失败，请稍后重试');
          return;
        }
        downloadPngBlob(latestPng.blob, latestPng.filename);
        toast('已保存对账图片');
      } else {
        try {
          await navigator.clipboard.writeText(latestText);
          toast('文字清单已复制');
        } catch {
          toast('复制不可用，请长按上方文字复制');
        }
      }
    },
  }) as HTMLButtonElement;

  const closeBtn = createButton({
    label: '关闭',
    variant: 'text',
    onClick: () => sheet?.close(),
  });

  function syncActionLabels(): void {
    const primaryLabel = primaryBtn.lastElementChild;
    const secondaryLabel = secondaryBtn.lastElementChild;
    if (selectedFormat === 'image') {
      if (primaryLabel) primaryLabel.textContent = '分享对账图片';
      if (secondaryLabel) secondaryLabel.textContent = '保存图片';
    } else {
      if (primaryLabel) primaryLabel.textContent = '分享文字清单';
      if (secondaryLabel) secondaryLabel.textContent = '复制文字';
    }
  }

  async function refreshPreview(): Promise<void> {
    const seq = ++renderSeq;
    const isUrgentOnly = selectedScope === 'urgent';
    const targetDays = isUrgentOnly ? 30 : Number(selectedScope);
    const plan = calculateRestockPlan(sorted, allActiveRules, {
      targetDays,
      includeShortfallForTargetDays: !isUrgentOnly,
    });
    latestText = buildRestockShareText(plan);

    const summaryNote = isUrgentOnly
      ? `剩余 ≤ 7 天、低预警或临期过期（按 30 天补足）· 共 ${plan.needToBuy.length} 种`
      : `不足 ${targetDays} 天及临期过期 · 共 ${plan.needToBuy.length} 种`;
    scopeHint.textContent = summaryNote;

    if (selectedFormat === 'text') {
      latestPng = null;
      previewHost.replaceChildren(
        el('pre', { class: 'restock-share-text-preview', text: latestText }),
      );
      return;
    }

    previewHost.replaceChildren(
      el('div', { class: 'restock-share-loading', text: '正在生成对账卡片…' }),
    );
    try {
      const png = await renderRestockCardPng(plan);
      if (seq !== renderSeq) return;
      latestPng = png;
      const img = el('img', {
        class: 'restock-share-img-preview',
        alt: `需购买清单对账卡片（${plan.needToBuy.length} 种药品）`,
      } as any) as HTMLImageElement;
      img.src = png.dataUrl;
      previewHost.replaceChildren(
        img,
        el('p', { class: 'restock-share-img-tip', text: '图片已生成，可直接分享或保存。' }),
      );
    } catch {
      if (seq !== renderSeq) return;
      latestPng = null;
      previewHost.replaceChildren(
        el('pre', { class: 'restock-share-text-preview', text: latestText }),
      );
    }
  }

  const actions = el('div', { class: 'inventory-sheet-actions restock-share-actions' }, [
    primaryBtn,
    secondaryBtn,
    closeBtn,
  ]);

  sheet = openBottomSheet({
    label: '需购买清单',
    className: 'restock-share-sheet',
    content: [title, hint, controls, previewHost, actions],
  });
  void refreshPreview();
}

/** 分享前选范围：需购买清单 / 全部库存。 */
function openShareSheet(sorted: Medication[], rulesByMedId: Map<string, ReminderRule[]>): void {
  const title = el('h2', { class: 'inventory-sheet-title', text: '分享库存清单' });
  const hint = el('p', { class: 'inventory-sheet-hint', text: '选择分享范围；需购买清单支持图片和文字。' });
  const actions = el('div', { class: 'inventory-sheet-actions' });
  let sheet: BottomSheetHandle | undefined;
  actions.append(createButton({
    label: '需购买清单（文字 / 图片）',
    icon: 'warn',
    onClick: () => {
      sheet?.close();
      openRestockShareSheet(sorted, rulesByMedId);
    },
  }));
  actions.append(createButton({
    label: '全部库存',
    variant: 'secondary',
    icon: 'box',
    onClick: async () => {
      sheet?.close();
      await shareInventory(buildShareText('all', sorted, rulesByMedId));
    },
  }));
  actions.append(createButton({ label: '取消', variant: 'text', onClick: () => sheet?.close() }));
  sheet = openBottomSheet({ label: '分享库存清单', content: [title, hint, actions] });
}

/** 智能录入：拍照/相册多图识单与药盒（最多 9 张联合对照），复用新入库流。 */
function openInventorySmartSheet(
  root: HTMLElement,
  sorted: Medication[],
  rulesByMedId: Map<string, ReminderRule[]>,
  signal?: AbortSignal,
): void {
  openPhotoStockInSheet({
    meds: sorted,
    signal,
    onReview: (items, meta) => {
      openInventoryReviewSheet(root, items, sorted, rulesByMedId, signal, meta?.failedImages ?? 0);
    },
  });
}

type InventoryReviewTarget = string | 'new' | '';

interface InventoryReviewEntry {
  item: InventorySpeechItem;
  action: InventoryEntryAction;
  target: InventoryReviewTarget;
  entryMode: 'package' | 'unit';
  packageCount: number;
  packageUnit: string;
  applyExpiry: boolean;
  expiryDecisionTouched: boolean;
  selected: boolean;
  saved: boolean;
  error?: string;
}

function openInventoryReviewSheet(
  root: HTMLElement,
  items: readonly InventorySpeechItem[],
  sorted: Medication[],
  _rulesByMedId: Map<string, ReminderRule[]>,
  signal?: AbortSignal,
  failedImages = 0,
): void {
  const medById = new Map(sorted.map((m) => [m.id, m]));
  const entries: InventoryReviewEntry[] = items.map((source) => {
    const initialTarget = (source.matchedMedId && medById.has(source.matchedMedId))
      ? source.matchedMedId
      : initialInventoryTarget(source.name, sorted);
    const matchedMed = initialTarget && initialTarget !== 'new' ? medById.get(initialTarget) : undefined;
    const isPkg = source.entryMode === 'package' || (typeof source.packageCount === 'number' && source.packageCount > 0);
    const pkgUnit = normalizePackageUnit(source.packageUnit)
      || normalizePackageUnit(source.inventory.packageUnit)
      || (matchedMed?.inventory?.packageUnit ? getPackageUnit(matchedMed.inventory) : undefined)
      || inferSuggestedPackageUnit(source.name, source.dosageText, source.inventory.unit);
    const expDecision = resolveExpiryUpdateDecision({
      currentExpiry: matchedMed ? getMedicationExpiryLocalDate(matchedMed) : undefined,
      currentRemaining: matchedMed?.inventory?.remaining,
      detectedExpiry: source.expiryDate,
    });
    return {
      item: { ...source, inventory: { ...source.inventory } },
      action: source.action,
      target: initialTarget,
      entryMode: isPkg ? 'package' : 'unit',
      packageCount: source.packageCount && source.packageCount > 0 ? source.packageCount : 1,
      packageUnit: pkgUnit,
      applyExpiry: expDecision.defaultApply,
      expiryDecisionTouched: false,
      selected: true,
      saved: false,
    };
  });
  const title = el('h2', { class: 'inventory-sheet-title', text: `核对 ${entries.length} 条库存` });
  const hint = el('p', {
    class: 'inventory-sheet-hint',
    text: `逐条确认药品、包装规格与处理方式后再保存。${failedImages > 0 ? `另有 ${failedImages} 张图片识别失败，成功结果已保留。` : ''}`,
  });
  const list = el('div', { class: 'inventory-review-list' });
  const summary = el('p', { class: 'inventory-review-summary', 'aria-live': 'polite' } as any);
  const actions = el('div', { class: 'inventory-review-actions' });
  let sheet: BottomSheetHandle | undefined;

  const syncComputedRemaining = (entry: InventoryReviewEntry) => {
    if (entry.entryMode === 'package') {
      const isContainer = isPackageContainerUnit(entry.item.inventory.unit);
      entry.item.packageCount = entry.packageCount;
      entry.item.packageUnit = entry.packageUnit;
      entry.item.inventory.packageUnit = entry.packageUnit;
      if (isContainer) {
        entry.item.inventory.remaining = roundStock(Math.max(0, entry.packageCount));
      } else if (entry.packageCount > 0 && entry.item.inventory.packageQuantity && entry.item.inventory.packageQuantity > 0) {
        entry.item.inventory.remaining = roundStock(entry.packageCount * entry.item.inventory.packageQuantity);
      } else {
        entry.item.inventory.remaining = 0;
      }
    }
  };

  const render = () => {
    list.replaceChildren(...entries.map((entry, index) => renderInventoryReviewEntry(entry, index, sorted, () => {
      syncComputedRemaining(entry);
      render();
    })));
    const selected = entries.filter((entry) => entry.selected && !entry.saved).length;
    const saved = entries.filter((entry) => entry.saved).length;
    summary.textContent = [selected ? `待处理 ${selected} 条` : '没有待处理条目', saved ? `已保存 ${saved} 条` : ''].filter(Boolean).join(' · ');
    saveButton.disabled = selected === 0;
  };

  const saveButton = createButton({
    label: '确认处理全部',
    icon: 'check',
    onClick: async () => {
      const pending = entries.filter((entry) => entry.selected && !entry.saved);
      if (pending.length === 0) return;
      for (const entry of pending) syncComputedRemaining(entry);

      const unresolved = pending.find((entry) => !entry.target);
      if (unresolved) {
        unresolved.error = '找到多个相近药名，请选择对应药品或作为新药添加';
        render();
        toast('还有药品需要确认匹配关系');
        return;
      }
      const missingPkgSpec = pending.find((entry) =>
        entry.entryMode === 'package'
        && !isPackageContainerUnit(entry.item.inventory.unit)
        && (!entry.item.inventory.packageQuantity || entry.item.inventory.packageQuantity <= 0),
      );
      if (missingPkgSpec) {
        missingPkgSpec.error = `请补填每${missingPkgSpec.packageUnit}有多少${missingPkgSpec.item.inventory.unit || '片'}，或切换为按散量录入`;
        render();
        toast(`请补填「${missingPkgSpec.item.name}」的单${missingPkgSpec.packageUnit}数量`);
        return;
      }
      const invalid = pending.find((entry) => !Number.isFinite(entry.item.inventory.remaining)
        || entry.item.inventory.remaining < 0
        || (entry.action === 'add' && entry.item.inventory.remaining <= 0)
        || !entry.item.inventory.unit.trim());
      if (invalid) {
        invalid.error = invalid.action === 'add' ? '入库数量必须大于 0，并填写单位' : '库存数量不能小于 0，并填写单位';
        render();
        toast('请先修正数量或单位');
        return;
      }
      saveButton.disabled = true;
      const newEntries: InventoryReviewEntry[] = [];
      const existingEntries: { targetId: string; payload: InventoryReviewEntry }[] = [];
      for (const entry of pending) {
        entry.error = undefined;
        if (entry.target === 'new') {
          newEntries.push(entry);
        } else {
          existingEntries.push({ targetId: entry.target, payload: entry });
        }
      }
      const commitResults = await processInventoryReviewCommits(
        existingEntries,
        getMed,
        commitInventoryReviewEntry,
      );
      let failed = 0;
      for (const result of commitResults) {
        const entry = result.task.payload;
        if (result.status === 'saved') {
          entry.saved = true;
          entry.selected = false;
        } else {
          entry.error = result.error;
          failed += 1;
        }
      }
      if (signal?.aborted) return;
      if (failed > 0) {
        render();
        toast(`有 ${failed} 条未保存，请按提示修正后重试`);
        return;
      }
      if (newEntries.length > 0) {
        const drafts = newEntries.map(inventoryEntryToMedicationDraft);
        setPendingMedicationBatch(drafts);
        sheet?.close();
        toast(`已有库存已保存，继续核对 ${drafts.length} 种新药`);
        navigate('/meds/new');
        return;
      }
      sheet?.close();
      toast(`已处理 ${pending.length} 条库存`);
      await renderMedInventoryPage(root, signal);
    },
  });
  actions.append(saveButton, createButton({ label: '取消', variant: 'text', onClick: () => sheet?.close() }));
  for (const entry of entries) syncComputedRemaining(entry);
  render();
  sheet = openBottomSheet({
    label: '核对库存识别结果',
    className: 'inventory-review-sheet',
    content: [title, hint, list, summary, actions],
  });
}

function renderInventoryReviewEntry(
  entry: InventoryReviewEntry,
  index: number,
  meds: readonly Medication[],
  onChange: () => void,
): HTMLElement {
  const row = el('article', { class: `inventory-review-item${entry.error ? ' has-error' : ''}` });
  const matchedMed = entry.target && entry.target !== 'new'
    ? meds.find((m) => m.id === entry.target)
    : undefined;

  const head = el('div', { class: 'inventory-review-head' });
  const selected = el('input', {
    type: 'checkbox',
    checked: entry.selected,
    disabled: entry.saved,
    'aria-label': `处理第 ${index + 1} 条 ${entry.item.name}`,
  } as any) as HTMLInputElement;
  selected.onchange = () => { entry.selected = selected.checked; entry.error = undefined; onChange(); };
  const confidence = entry.item.confidence;
  const confidenceTone = confidence >= 0.85 ? 'ok' : confidence >= 0.6 ? 'warn' : 'danger';
  head.append(
    selected,
    el('strong', { text: entry.item.name || `药品 ${index + 1}` }),
    el('span', {
      class: `inventory-review-confidence tone-${confidenceTone}`,
      text: `${Math.round(confidence * 100)}%`,
      title: confidenceTone === 'ok' ? '识别置信度' : '识别把握不大，建议逐项核对',
    } as any),
  );

  const targetLabel = el('label', { class: 'inventory-review-field' });
  targetLabel.append(el('span', { text: '对应药品' }));
  const target = el('select', { disabled: entry.saved } as any) as HTMLSelectElement;
  if (!entry.target) target.append(el('option', { value: '', text: '请选择相近药品' }));
  for (const med of meds) {
    const option = el('option', { value: med.id, text: med.name }) as HTMLOptionElement;
    option.selected = entry.target === med.id;
    target.append(option);
  }
  const newOption = el('option', { value: 'new', text: '作为新药添加' }) as HTMLOptionElement;
  newOption.selected = entry.target === 'new';
  target.append(newOption);
  target.onchange = () => {
    entry.target = target.value as InventoryReviewTarget;
    entry.error = undefined;
    const nextMed = entry.target && entry.target !== 'new' ? meds.find((m) => m.id === entry.target) : undefined;
    if (nextMed) {
      const targetUnit = nextMed.inventory?.unit?.trim() || nextMed.doseUnit?.trim();
      if (targetUnit && !isPackageContainerUnit(targetUnit)) {
        entry.item.inventory.unit = targetUnit;
      }
      if (entry.entryMode === 'package' && nextMed.inventory?.packageQuantity && entry.item.packageQuantitySource !== 'receipt') {
        entry.item.inventory.packageQuantity = nextMed.inventory.packageQuantity;
        entry.item.packageQuantitySource = 'catalog';
      }
      if (nextMed.inventory?.packageUnit) {
        entry.packageUnit = getPackageUnit(nextMed.inventory);
        entry.item.packageUnit = entry.packageUnit;
        entry.item.inventory.packageUnit = entry.packageUnit;
      }
      if (!entry.expiryDecisionTouched) {
        entry.applyExpiry = resolveExpiryUpdateDecision({
          currentExpiry: getMedicationExpiryLocalDate(nextMed),
          currentRemaining: nextMed.inventory?.remaining,
          detectedExpiry: entry.item.expiryDate,
        }).defaultApply;
      }
    }
    onChange();
  };
  targetLabel.append(target);
  enhanceSelect(target, { ariaLabel: `${entry.item.name || `药品 ${index + 1}`}对应药品`, placeholder: '请选择相近药品' });

  // 按包装（盒/瓶） ↔ 按散量（片/粒）切换
  const entryModeBar = el('div', { class: 'review-entry-mode-row' });
  const entryModeToggle = createSegmentedControl<'package' | 'unit'>(
    `${entry.item.name}录入单位模式`,
    [
      { value: 'package', label: '按盒 / 瓶' },
      { value: 'unit', label: '按散量' },
    ],
    entry.entryMode,
    (next) => {
      if (entry.saved) return;
      entry.entryMode = next;
      entry.item.entryMode = next;
      entry.error = undefined;
      onChange();
    },
  );
  entryModeBar.append(entryModeToggle);

  const amountBlock = el('div', { class: 'review-amount-block' });
  if (entry.entryMode === 'package') {
    const pkgRow = el('div', { class: 'review-package-row' });
    const pkgCountStepper = createStepper({
      value: entry.packageCount,
      min: 0,
      step: 1,
      inputMode: 'decimal',
      ariaLabel: `${entry.item.name}包装数量`,
    });
    pkgCountStepper.input.disabled = entry.saved;
    const onPkgCountInput = () => {
      const val = Number(pkgCountStepper.input.value);
      entry.packageCount = Number.isFinite(val) && val >= 0 ? roundStock(val) : 0;
      entry.error = undefined;
      updateTotalHint();
    };
    pkgCountStepper.input.addEventListener('input', onPkgCountInput);
    pkgCountStepper.input.addEventListener('change', onPkgCountInput);

    const pkgUnitSel = createSelectControl({
      value: entry.packageUnit,
      options: [
        ...COMMON_PACKAGE_UNITS.map((u) => ({ value: u, label: u })),
        ...(COMMON_PACKAGE_UNITS.includes(entry.packageUnit as any) ? [] : [{ value: entry.packageUnit, label: entry.packageUnit }]),
      ],
      ariaLabel: `${entry.item.name}包装类型`,
      className: 'stockin-compact-select',
    });
    pkgUnitSel.select.disabled = entry.saved;
    pkgUnitSel.select.addEventListener('change', () => {
      entry.packageUnit = normalizePackageUnit(pkgUnitSel.select.value) || '盒';
      entry.item.packageUnit = entry.packageUnit;
      entry.item.inventory.packageUnit = entry.packageUnit;
      onChange();
    });
    pkgRow.append(pkgCountStepper.root, pkgUnitSel.root);

    const perPkgRow = el('div', { class: 'review-per-package-row' });
    const isContainer = isPackageContainerUnit(entry.item.inventory.unit);
    const totalHint = el('div', { class: 'review-package-total' });
    const updateTotalHint = () => {
      const unitText = entry.item.inventory.unit.trim() || '片';
      if (isContainer) {
        entry.item.inventory.remaining = roundStock(entry.packageCount);
        totalHint.textContent = `合计：${formatQuantity(entry.packageCount)}${unitText}`;
        totalHint.classList.remove('is-warn');
        return;
      }
      const per = entry.item.inventory.packageQuantity;
      if (per && per > 0 && entry.packageCount > 0) {
        const total = roundStock(entry.packageCount * per);
        entry.item.inventory.remaining = total;
        totalHint.textContent = `换算合计：${formatQuantity(entry.packageCount)}${entry.packageUnit} × ${formatQuantity(per)}${unitText} = ${entry.action === 'add' ? '+' : ''}${formatQuantity(total)}${unitText}`;
        totalHint.classList.remove('is-warn');
      } else {
        entry.item.inventory.remaining = 0;
        totalHint.textContent = `请补填每${entry.packageUnit}含多少${unitText}（保存后自动记住）`;
        totalHint.classList.add('is-warn');
      }
    };

    if (!isContainer) {
      const perStepper = createStepper({
        value: entry.item.inventory.packageQuantity ?? null,
        min: 0,
        step: 1,
        allowEmpty: true,
        inputMode: 'decimal',
        placeholder: '每盒数量',
        ariaLabel: `${entry.item.name}每${entry.packageUnit}数量`,
      });
      perStepper.input.disabled = entry.saved;
      const onPerInput = () => {
        const val = Number(perStepper.input.value);
        entry.item.inventory.packageQuantity = Number.isFinite(val) && val > 0 ? roundStock(val) : undefined;
        entry.item.packageQuantitySource = entry.item.inventory.packageQuantity ? 'receipt' : 'unknown';
        entry.error = undefined;
        updateTotalHint();
      };
      perStepper.input.addEventListener('input', onPerInput);
      perStepper.input.addEventListener('change', onPerInput);

      const unitInput = el('input', {
        type: 'text',
        class: 'review-unit-input',
        value: entry.item.inventory.unit,
        disabled: entry.saved,
        'aria-label': `${entry.item.name}最小单位`,
      } as any) as HTMLInputElement;
      unitInput.oninput = () => {
        entry.item.inventory.unit = unitInput.value;
        entry.error = undefined;
        updateTotalHint();
      };

      const sourceTagInfo = entry.item.packageQuantitySource === 'catalog'
        ? { text: '沿用药箱规格', tone: 'ok' }
        : entry.item.packageQuantitySource === 'receipt'
          ? { text: '单据已标明', tone: 'ok' }
          : entry.item.packageQuantitySource === 'estimated'
            ? { text: 'AI 参考，请核对', tone: 'warn' }
            : { text: '请补填规格', tone: 'warn' };
      const sourceBadge = el('span', {
        class: `review-spec-badge tone-${sourceTagInfo.tone}`,
        text: sourceTagInfo.text,
      });

      perPkgRow.append(
        el('span', { class: 'review-per-label', text: `每${entry.packageUnit}` }),
        perStepper.root,
        unitInput,
        sourceBadge,
      );
      amountBlock.append(pkgRow, perPkgRow, totalHint);
    } else {
      amountBlock.append(pkgRow, totalHint);
    }
    updateTotalHint();
  } else {
    const amountRow = el('div', { class: 'inventory-review-amount' });
    const quantityStepper = createStepper({
      value: entry.item.inventory.remaining,
      min: 0,
      step: 0.1,
      inputMode: 'decimal',
      ariaLabel: `${entry.item.name}识别数量`,
    });
    quantityStepper.input.disabled = entry.saved;
    const onQuantityChange = () => {
      entry.item.inventory.remaining = Number(quantityStepper.input.value);
      entry.error = undefined;
    };
    quantityStepper.input.addEventListener('input', onQuantityChange);
    quantityStepper.input.addEventListener('change', onQuantityChange);
    const unit = el('input', {
      type: 'text',
      value: entry.item.inventory.unit,
      disabled: entry.saved,
      'aria-label': `${entry.item.name}库存单位`,
    } as any) as HTMLInputElement;
    unit.oninput = () => { entry.item.inventory.unit = unit.value; entry.error = undefined; };
    amountRow.append(quantityStepper.root, unit);
    amountBlock.append(amountRow);
  }

  const mode = el('div', { class: 'inventory-review-mode', role: 'group', 'aria-label': `${entry.item.name}处理方式` } as any);
  for (const action of ['add', 'set'] as const) {
    const active = entry.action === action;
    const button = createButton({
      label: action === 'add' ? '加到现有库存' : '设为当前剩余',
      variant: active ? 'primary' : 'secondary',
      disabled: entry.saved,
      onClick: () => { entry.action = action; entry.error = undefined; onChange(); },
    });
    button.setAttribute('aria-pressed', String(active));
    mode.append(button);
  }

  row.append(head, targetLabel, entryModeBar, amountBlock, mode);

  // 智能有效期冲突提示与勾选区
  if (entry.item.expiryDate) {
    const expDecision = resolveExpiryUpdateDecision({
      currentExpiry: matchedMed ? getMedicationExpiryLocalDate(matchedMed) : undefined,
      currentRemaining: matchedMed?.inventory?.remaining,
      detectedExpiry: entry.item.expiryDate,
    });
    if (expDecision.shouldOffer) {
      const expRow = el('label', { class: 'review-expiry-row' });
      const expCheck = el('input', {
        type: 'checkbox',
        checked: entry.applyExpiry,
        disabled: entry.saved,
      } as any) as HTMLInputElement;
      expCheck.onchange = () => {
        entry.applyExpiry = expCheck.checked;
        entry.expiryDecisionTouched = true;
      };
      expRow.append(
        expCheck,
        el('span', {
          class: 'review-expiry-copy',
          text: `同步更新有效期至 ${entry.item.expiryDate}（${expDecision.reason}）`,
        }),
      );
      row.append(expRow);
    }
  }

  const source = entry.item.evidence?.rawText || entry.item.inventory.sourceNote;
  if (source) row.append(el('p', { class: 'inventory-review-evidence', text: `识别依据：${source}` }));
  if (entry.saved) row.append(el('p', { class: 'inventory-review-success', text: '已保存' }));
  if (entry.error) row.append(el('p', { class: 'inventory-review-error', text: entry.error }));
  return row;
}

function initialInventoryTarget(name: string, meds: readonly Medication[]): InventoryReviewTarget {
  const keyword = normalizeMedName(name);
  if (!keyword) return 'new';
  const exact = meds.filter((med) => normalizeMedName(med.name) === keyword);
  if (exact.length === 1) return exact[0]!.id;
  if (exact.length > 1) return '';
  const aliasExact = meds.filter((med) =>
    (med.identity?.ocrNames ?? []).some((alias) => normalizeMedName(alias) === keyword),
  );
  if (aliasExact.length === 1) return aliasExact[0]!.id;
  const fuzzy = meds.filter((med) => {
    const candidate = normalizeMedName(med.name);
    return candidate.includes(keyword) || keyword.includes(candidate);
  });
  if (fuzzy.length === 1) return fuzzy[0]!.id;
  return fuzzy.length === 0 ? 'new' : '';
}

function normalizeMedName(value: string): string {
  return value.trim().toLocaleLowerCase('zh-CN').replace(/[\s\-_]/gu, '');
}

async function commitInventoryReviewEntry(med: Medication, entry: InventoryReviewEntry): Promise<Medication> {
  const identified = mergeInventory(med.inventory, entry.item.inventory);
  if (entry.entryMode === 'package' && entry.packageUnit) {
    identified.packageUnit = entry.packageUnit;
  }
  const { remaining, unit, ...valueMetadata } = identified;
  const {
    remaining: expectedRemaining,
    unit: expectedUnit,
    ...expectedMetadata
  } = med.inventory ?? { remaining: undefined, unit: undefined };
  const pkgDetail = entry.entryMode === 'package' && entry.packageCount > 0 && identified.packageQuantity
    ? `（${formatQuantity(entry.packageCount)}${entry.packageUnit} × ${formatQuantity(identified.packageQuantity)}${unit}）`
    : '';
  const committed = await updateMedicationInventory(
    med.id,
    entry.action === 'add'
      ? {
          action: 'add',
          quantity: roundStock(entry.item.inventory.remaining),
          unit: entry.item.inventory.unit,
          metadata: { expected: expectedMetadata, value: valueMetadata },
        }
      : {
          action: 'set',
          remaining: roundStock(remaining),
          unit,
          expectedRemaining,
          expectedUnit,
          metadata: { expected: expectedMetadata, value: valueMetadata },
        },
    {
      source: 'ai',
      sourceNote: entry.action === 'add'
        ? `识别入库 +${formatQuantity(entry.item.inventory.remaining)}${entry.item.inventory.unit}${pkgDetail}`
        : `识别盘点为 ${formatQuantity(remaining)}${unit}${pkgDetail}`,
    },
  );
  let latestMed = committed.med;
  if (entry.applyExpiry && entry.item.expiryDate) {
    const draftMed: Medication = {
      ...latestMed,
      expiryLocalDate: entry.item.expiryDate,
    };
    delete (draftMed as any).expiryDate;
    delete (draftMed as any).expirySourceTimestamp;
    const saved = await saveMedicationProfile(draftMed, {
      isNew: false,
      expectedProfile: latestMed,
      expectedInventory: latestMed.inventory,
    });
    latestMed = saved.med;
  }
  return latestMed;
}

function inventoryEntryToMedicationDraft(entry: InventoryReviewEntry): PrescriptionItemDraft {
  return {
    name: entry.item.name,
    dosageText: entry.item.dosageText ?? '',
    amountPerDose: '',
    slots: [],
    mealRels: [],
    mealRelsBySlot: {},
    notes: [entry.item.inventory.sourceNote, entry.item.expiryDate ? `有效期 ${entry.item.expiryDate}` : ''].filter(Boolean).join('；'),
    confidence: entry.item.confidence,
    inventory: {
      ...entry.item.inventory,
      ...(entry.entryMode === 'package' ? { packageUnit: entry.packageUnit } : {}),
    },
  };
}

/** 保留原库存的提醒信息，识别结果只覆盖明确识别到的库存详情。 */
function mergeInventory(current: MedicationInventory | undefined, identified: MedicationInventory): MedicationInventory {
  return {
    remaining: identified.remaining,
    unit: identified.unit || current?.unit || '片',
    packageQuantity: identified.packageQuantity ?? current?.packageQuantity,
    packageUnit: identified.packageUnit ?? current?.packageUnit,
    lowThreshold: identified.lowThreshold ?? current?.lowThreshold,
    sourceNote: identified.sourceNote ?? current?.sourceNote,
    lastReminderAt: current?.lastReminderAt,
  };
}

async function openInventoryHistorySheet(root: HTMLElement, signal?: AbortSignal): Promise<void> {
  const logs = await listRecentInventoryOperations(3);
  let sheetHandle: BottomSheetHandle | undefined;

  const content = el('div', { class: 'inventory-history-sheet-content' });
  const title = el('h3', { text: '近 3 天库存记录', class: 'sheet-title' });
  const subtitle = el('p', { text: '近 3 天的库存调整与服药扣减记录。', class: 'sheet-subtitle' });

  content.append(title, subtitle);

  if (logs.length === 0) {
    content.append(emptyState('clock', '暂无操作历史', '近 3 天暂无库存变动。'));
  } else {
    const listEl = el('div', { class: 'inventory-history-list' });
    for (const logItem of logs) {
      const sourceLabel = INVENTORY_SOURCE_LABEL[logItem.source] || logItem.source;
      const deltaStr = logItem.delta > 0 ? `+${logItem.delta}` : `${logItem.delta}`;
      const timeStr = new Date(logItem.timestamp).toLocaleString('zh-CN', {
        month: 'numeric',
        day: 'numeric',
        hour: '2-digit',
        minute: '2-digit',
      });

      const sourceBadge = el('span', {
        class: `inventory-source-badge source-${logItem.source}`,
        text: sourceLabel,
      });

      const itemEl = el('div', { class: 'inventory-history-item' }, [
        el('div', { class: 'history-item-header' }, [
          el('strong', { text: logItem.medName, class: 'history-med-name' }),
          sourceBadge,
        ]),
        el('div', { class: 'history-item-body' }, [
          el('span', { text: `变动: ${deltaStr}${logItem.unit} (现余: ${logItem.newRemaining}${logItem.unit})`, class: 'history-delta' }),
          el('span', { text: timeStr, class: 'history-time' }),
        ]),
        logItem.sourceNote ? el('div', { text: logItem.sourceNote, class: 'history-note' }) : null,
      ].filter(Boolean) as HTMLElement[]);

      if (logItem.canUndo) {
        const undoBtn = createButton({
          label: '撤回',
          variant: 'secondary',
          onClick: async () => {
            sheetHandle?.close();
            const res = await undoInventoryOperation(logItem.id);
            if (res.ok) {
              toast(res.message);
              await renderMedInventoryPage(root, signal);
            } else {
              toast(res.message);
            }
          },
        });
        undoBtn.classList.add('history-undo-btn');
        itemEl.append(undoBtn);
      }

      listEl.append(itemEl);
    }
    content.append(listEl);
  }

  sheetHandle = openBottomSheet({ label: '历史操作（近3天）', content: [content] });
}

async function openBatchDeductSheet(root: HTMLElement, meds: Medication[], rules: ReminderRule[], signal?: AbortSignal): Promise<void> {
  let days = 7;
  let sheetHandle: BottomSheetHandle | undefined;
  const [revisions, logs] = await Promise.all([
    listScheduleRevisions().catch(() => []),
    listLogs().catch(() => []),
  ]);

  const content = el('div', { class: 'batch-deduct-sheet-content' });
  const title = el('h3', { text: '批量预扣库存', class: 'sheet-title' });
  const subtitle = el('p', { text: '确认前核对本次扣减和预计剩余。', class: 'sheet-subtitle' });

  const daysRow = el('div', { class: 'days-select-row' });
  const daysOptions = [3, 7, 14, 30];
  const optionButtons: HTMLButtonElement[] = [];

  const previewContainer = el('div', { class: 'batch-preview-container' });

  function buildPreview() {
    return calculateBatchDeductionPreview(meds, rules, days, {
      revisions: revisions.length > 0 ? revisions : undefined,
      logs,
    });
  }

  function renderPreview() {
    previewContainer.replaceChildren();
    const preview = buildPreview();
    const summary = el('div', { class: 'preview-summary-badge', text: preview.summaryText });

    const diffList = el('div', { class: 'preview-diff-list' });
    for (const item of preview.items) {
      // 已经没库存的药，标「扣后用完」会让人以为这次才用完，直接说清现状。
      const statusTag = item.currentStock <= 0
        ? el('span', { class: 'diff-tag tag-empty', text: '已缺药' })
        : item.willBeEmpty
          ? el('span', { class: 'diff-tag tag-empty', text: '扣后用完' })
          : item.willBeLow
            ? el('span', { class: 'diff-tag tag-low', text: '扣后偏低' })
            : el('span', { class: 'diff-tag tag-ok', text: '库存充足' });
      const diffItem = el('div', { class: `preview-diff-item ${item.willBeEmpty ? 'is-empty' : item.willBeLow ? 'is-low' : ''}` }, [
        el('div', { class: 'diff-med-header' }, [
          el('strong', { text: item.medName }),
          statusTag,
        ]),
        el('div', { class: 'diff-values-grid' }, [
          el('div', {}, [el('span', { text: '当前剩余: ' }), el('strong', { text: `${item.currentStock}${item.unit}` })]),
          el('div', {}, [el('span', { text: '本次需扣: ' }), el('strong', { text: `${item.deductQuantity > 0 ? '-' : ''}${item.deductQuantity}${item.unit}` })]),
          el('div', {}, [el('span', { text: '预计剩余: ' }), el('strong', { text: `${item.expectedRemaining}${item.unit}`, class: 'highlight-remaining' })]),
        ]),
      ]);
      diffList.append(diffItem);
    }
    previewContainer.append(summary, diffList);
  }

  for (const d of daysOptions) {
    const btn = createButton({
      label: `${d} 天${d === 7 ? ' (一周)' : ''}`,
      variant: d === days ? 'primary' : 'secondary',
      onClick: () => {
        days = d;
        syncDaySelection();
        renderPreview();
      },
    });
    btn.setAttribute('aria-pressed', String(d === days));
    optionButtons.push(btn as HTMLButtonElement);
    daysRow.append(btn);
  }

  // 选中态必须真的换掉按钮配色：只加一个没有样式的 is-active 类，用户看不出自己选了几天的档位。
  function syncDaySelection(): void {
    optionButtons.forEach((button, index) => {
      const active = daysOptions[index] === days;
      button.classList.toggle('ui-button-primary', active);
      button.classList.toggle('ui-button-secondary', !active);
      button.setAttribute('aria-pressed', String(active));
    });
  }

  renderPreview();

  const confirmBtn = createButton({
    label: '确认扣减',
    variant: 'primary',
    onClick: async () => {
      sheetHandle?.close();
      const preview = buildPreview();
      const deductItems = preview.items
        .filter((i) => i.deductQuantity > 0)
        .map((i) => ({
          medId: i.medId,
          quantity: i.deductQuantity,
          ...(i.occurrences?.length ? { preDeductOccurrences: i.occurrences } : {}),
        }));

      if (deductItems.length === 0) {
        toast('没有需要扣减的药品');
        return;
      }

      const res = await batchDeductInventory(deductItems, 'batch', `手动一次性扣除 ${days} 天库存`);
      if (res.ok) {
        toast(`已完成 ${res.items.length} 种药品的批量扣减`);
        await renderMedInventoryPage(root, signal);
      }
    },
  });

  content.append(title, subtitle, daysRow, previewContainer, confirmBtn);
  sheetHandle = openBottomSheet({ label: '批量处理预扣', content: [content] });
}
