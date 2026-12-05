import {
  saveMedicationProfile,
  updateMedicationInventory,
} from '../../db/local';
import type { LocalDate, Medication, ReminderRule } from '../../db/schema';
import {
  COMMON_PACKAGE_UNITS,
  describeStock,
  getPackageUnit,
  inferSuggestedPackageUnit,
  isPackageContainerUnit,
  normalizePackageUnit,
  roundStock,
} from '../../features/inventory';
import {
  buildInventoryCatalogHints,
  createIdentifySession,
  identifyInventoryBatchByBlob,
  identifyInventoryBatchByBlobs,
  identifyInventoryByText,
  IdentifyError,
  MAX_INVENTORY_MULTI_IMAGES,
  reconcileInventorySpeechItems,
  type InventorySpeechItem,
} from '../../ai/identify';
import { startScan, type Scanner } from '../../features/scanner';
import { el, icon, toast } from '../../ui/components';
import { openBottomSheet, type BottomSheetHandle } from '../../ui/primitives/BottomSheet';
import { createButton } from '../../ui/primitives/Button';
import { createSelectControl } from '../../ui/primitives/Pickers';
import { createStepper } from '../../ui/primitives/Stepper';
import { matchPinyinOrText } from '../../utils/pinyin';
import { createScanDedupeTracker, findMedicationByScanCode } from './stockInUtils';

export interface StockInReviewCallback {
  (items: InventorySpeechItem[], meta?: { failedImages?: number; sourceLabel?: string }): void;
}

function formatQty(value: number): string {
  return Number.isInteger(value) ? String(value) : String(roundStock(value));
}

function isImageFile(file: File): boolean {
  return file.type.startsWith('image/') || /\.(jpe?g|png|webp|gif|heic|bmp)$/i.test(file.name);
}

/**
 * 拍照 / 相册多图识单与药盒入库（支持 1~9 张追加，联合发给视觉模型交叉对照）。
 */
export function openPhotoStockInSheet(params: {
  meds: Medication[];
  signal?: AbortSignal;
  onReview: StockInReviewCallback;
}): void {
  const { meds, signal, onReview } = params;
  const queued: Array<{ file: File; previewUrl: string }> = [];
  let sheet: BottomSheetHandle | undefined;

  const title = el('h2', { class: 'inventory-sheet-title', text: '拍照 / 选图识单入库' });
  const hint = el('p', {
    class: 'inventory-sheet-hint',
    text: `可拍购药单、医院取药单、网购订单截图或药盒照片（最多 ${MAX_INVENTORY_MULTI_IMAGES} 张联合对照），按盒/瓶自动换算，核对后再保存。`,
  });

  const countLine = el('div', { class: 'stockin-photo-count' });
  const queueGrid = el('div', { class: 'stockin-photo-queue' });

  const cameraInput = el('input', { type: 'file', accept: 'image/*', hidden: true } as any) as HTMLInputElement;
  cameraInput.setAttribute('capture', 'environment');
  const albumInput = el('input', { type: 'file', accept: 'image/*', multiple: true, hidden: true } as any) as HTMLInputElement;

  const cleanupPreviews = () => {
    for (const entry of queued) {
      try { URL.revokeObjectURL(entry.previewUrl); } catch { /* ignore */ }
    }
    queued.length = 0;
  };

  const recognizeBtn = createButton({
    label: '开始识别',
    icon: 'sparkles',
    onClick: async () => {
      if (queued.length === 0) return;
      const files = queued.map((q) => q.file);
      sheet?.close();
      cleanupPreviews();
      await runMultiPhotoInventoryIdentify({ files, meds, signal, onReview });
    },
  }) as HTMLButtonElement;

  const renderQueue = () => {
    countLine.textContent = queued.length > 0
      ? `已添加 ${queued.length} / ${MAX_INVENTORY_MULTI_IMAGES} 张，可继续拍照或选图补充`
      : `暂未添加图片，可连续拍照或从相册多选（最多 ${MAX_INVENTORY_MULTI_IMAGES} 张）`;
    queueGrid.hidden = queued.length === 0;
    queueGrid.replaceChildren(
      ...queued.map((entry, idx) => {
        const tile = el('div', { class: 'stockin-photo-tile' });
        const img = el('img', {
          class: 'stockin-photo-thumb',
          alt: entry.file.name || `图片 ${idx + 1}`,
        } as any) as HTMLImageElement;
        img.src = entry.previewUrl;
        const removeBtn = el('button', {
          type: 'button',
          class: 'stockin-photo-remove',
          'aria-label': `移除第 ${idx + 1} 张图片`,
        }, [icon('close')]);
        removeBtn.onclick = () => {
          const [removed] = queued.splice(idx, 1);
          if (removed) {
            try { URL.revokeObjectURL(removed.previewUrl); } catch { /* ignore */ }
          }
          renderQueue();
        };
        tile.append(img, removeBtn);
        return tile;
      }),
    );
    recognizeBtn.disabled = queued.length === 0;
    const labelSpan = recognizeBtn.querySelector('span');
    if (labelSpan) {
      labelSpan.textContent = queued.length > 0 ? `开始识别（${queued.length} 张）` : '请先拍照或选图';
    }
  };

  const appendFiles = (files: File[]) => {
    const images = files.filter(isImageFile);
    if (images.length === 0) {
      if (files.length > 0) toast('请选择图片文件');
      return;
    }
    const remainingSlots = MAX_INVENTORY_MULTI_IMAGES - queued.length;
    if (remainingSlots <= 0) {
      toast(`单次最多添加 ${MAX_INVENTORY_MULTI_IMAGES} 张图片`);
      return;
    }
    const accepted = images.slice(0, remainingSlots);
    for (const file of accepted) {
      queued.push({ file, previewUrl: URL.createObjectURL(file) });
    }
    if (images.length > remainingSlots) {
      toast(`单次最多 ${MAX_INVENTORY_MULTI_IMAGES} 张，已保留前 ${MAX_INVENTORY_MULTI_IMAGES} 张`);
    }
    renderQueue();
  };

  cameraInput.onchange = () => {
    appendFiles(Array.from(cameraInput.files ?? []));
    cameraInput.value = '';
  };
  albumInput.onchange = () => {
    appendFiles(Array.from(albumInput.files ?? []));
    albumInput.value = '';
  };

  const pickRow = el('div', { class: 'stockin-photo-pick-row' }, [
    createButton({
      label: '拍照添加',
      icon: 'camera',
      variant: 'secondary',
      onClick: () => {
        if (queued.length >= MAX_INVENTORY_MULTI_IMAGES) {
          toast(`单次最多添加 ${MAX_INVENTORY_MULTI_IMAGES} 张图片`);
          return;
        }
        cameraInput.value = '';
        cameraInput.click();
      },
    }),
    createButton({
      label: '相册多选',
      icon: 'image',
      variant: 'secondary',
      onClick: () => {
        if (queued.length >= MAX_INVENTORY_MULTI_IMAGES) {
          toast(`单次最多添加 ${MAX_INVENTORY_MULTI_IMAGES} 张图片`);
          return;
        }
        albumInput.value = '';
        albumInput.click();
      },
    }),
  ]);

  const actions = el('div', { class: 'inventory-sheet-actions' }, [
    recognizeBtn,
    createButton({
      label: '取消',
      variant: 'text',
      onClick: () => {
        sheet?.close();
        cleanupPreviews();
      },
    }),
  ]);

  renderQueue();
  sheet = openBottomSheet({
    label: '拍照或选图识单入库',
    className: 'stockin-photo-sheet',
    content: [title, hint, pickRow, countLine, queueGrid, actions, cameraInput, albumInput],
    onClose: cleanupPreviews,
  });
}

export async function runMultiPhotoInventoryIdentify(params: {
  files: File[];
  meds: Medication[];
  signal?: AbortSignal;
  onReview: StockInReviewCallback;
}): Promise<void> {
  const { files, meds, signal, onReview } = params;
  if (files.length === 0) return;
  let busy: BottomSheetHandle | undefined;
  try {
    const limited = files.slice(0, MAX_INVENTORY_MULTI_IMAGES);
    const status = el('p', {
      class: 'inventory-sheet-hint',
      text: limited.length > 1
        ? `正在联合识别 ${limited.length} 张图片里的药品与数量…`
        : '正在识别图片里的药品与数量…',
    });
    busy = openBottomSheet({ label: '识别库存中', content: [status] });
    const session = await createIdentifySession('inventory_batch', 'medicine-photo');
    const catalog = buildInventoryCatalogHints(meds);
    const result = await identifyInventoryBatchByBlobs(limited, undefined, { session, signal, catalog });
    if (signal?.aborted) return;
    busy.close();
    busy = undefined;
    const items = reconcileInventorySpeechItems(result.items, meds);
    if (items.length === 0) {
      toast(result.failedImages > 0 ? '这些图片都没能识别，请换清楚的图片重试' : '没认出药品和数量，换个角度试试');
      return;
    }
    onReview(items, { failedImages: result.failedImages, sourceLabel: '拍照识单' });
  } catch (error) {
    busy?.close();
    if (signal?.aborted) return;
    if (error instanceof IdentifyError) toast(error.message);
    else toast(error instanceof Error ? error.message : '没认出药量，换个角度或更清楚的图试试');
  }
}

/**
 * 文字 / 粘贴购药订单智能入库：粘贴网购订单或口述一段文字，AI 解析后进入统一核对抽屉。
 */
export function openTextStockInSheet(params: {
  meds: Medication[];
  signal?: AbortSignal;
  onReview: StockInReviewCallback;
}): void {
  const { meds, signal, onReview } = params;
  let sheet: BottomSheetHandle | undefined;

  const title = el('h2', { class: 'inventory-sheet-title', text: '文字 / 订单智能入库' });
  const hint = el('p', {
    class: 'inventory-sheet-hint',
    text: '直接输入或粘贴购药清单、网购订单文字，支持按盒/瓶自动换算。',
  });

  const textarea = el('textarea', {
    class: 'stockin-text-input',
    rows: 5,
    placeholder: '例如：\n恩格列净 数量2\n氨氯地平 3盒 每盒28片\n玻璃酸钠滴眼液 1瓶',
    'aria-label': '购药清单或库存文字',
  } as any) as HTMLTextAreaElement;

  const pasteRow = el('div', { class: 'stockin-text-tools' });
  const pasteBtn = createButton({
    label: '从剪贴板粘贴',
    variant: 'secondary',
    icon: 'copy',
    onClick: async () => {
      try {
        const clip = await navigator.clipboard.readText();
        if (!clip.trim()) {
          toast('剪贴板里没有文字');
          return;
        }
        textarea.value = textarea.value.trim() ? `${textarea.value.trim()}\n${clip.trim()}` : clip.trim();
        textarea.focus();
      } catch {
        toast('无法读取剪贴板，请长按输入框手动粘贴');
      }
    },
  });
  pasteRow.append(pasteBtn);

  const parseBtn = createButton({
    label: '智能解析并核对',
    icon: 'sparkles',
    onClick: async () => {
      const text = textarea.value.trim();
      if (!text) {
        toast('请先输入或粘贴购药清单');
        textarea.focus();
        return;
      }
      parseBtn.disabled = true;
      let busy: BottomSheetHandle | undefined;
      try {
        sheet?.close();
        busy = openBottomSheet({
          label: '解析购药清单',
          content: [el('p', { class: 'inventory-sheet-hint', text: '正在结合药箱规格解析清单…' })],
        });
        const catalog = buildInventoryCatalogHints(meds);
        const result = await identifyInventoryByText(text, { catalog, signal });
        if (signal?.aborted) return;
        busy.close();
        busy = undefined;
        const items = reconcileInventorySpeechItems(result.items, meds);
        if (items.length === 0) {
          toast('没有从文字里识别出药品和数量，请补充药名和数量再试');
          return;
        }
        onReview(items, { sourceLabel: '文字订单' });
      } catch (error) {
        busy?.close();
        if (signal?.aborted) return;
        toast(error instanceof Error ? error.message : '清单解析失败，请稍后重试');
      }
    },
  }) as HTMLButtonElement;

  const actions = el('div', { class: 'inventory-sheet-actions' }, [
    parseBtn,
    createButton({ label: '取消', variant: 'text', onClick: () => sheet?.close() }),
  ]);

  sheet = openBottomSheet({
    label: '文字或订单智能入库',
    className: 'stockin-text-sheet',
    content: [title, hint, textarea, pasteRow, actions],
    initialFocus: textarea,
  });
}

/**
 * 批量手动按盒 / 按瓶快速补货：一页里勾选多种药、直接点 +1 盒/瓶一次提交。
 */
export function openBatchManualRestockSheet(params: {
  meds: Medication[];
  rulesByMedId: Map<string, ReminderRule[]>;
  signal?: AbortSignal;
  onCommitted: () => Promise<void>;
}): void {
  const { meds, rulesByMedId, signal, onCommitted } = params;
  let sheet: BottomSheetHandle | undefined;

  interface BatchRowState {
    med: Medication;
    packageCount: number;
    packageUnit: string;
    packageQuantity: number | null;
    unit: string;
  }

  const states: BatchRowState[] = meds.map((med) => {
    const unit = med.inventory?.unit?.trim() || med.doseUnit?.trim() || '片';
    const pkgUnit = med.inventory?.packageUnit
      ? getPackageUnit(med.inventory)
      : inferSuggestedPackageUnit(med.name, med.dosageText, unit);
    return {
      med,
      packageCount: 0,
      packageUnit: pkgUnit,
      packageQuantity: med.inventory?.packageQuantity ?? null,
      unit,
    };
  });

  const title = el('h2', { class: 'inventory-sheet-title', text: '批量按盒 / 按瓶补货' });
  const hint = el('p', {
    class: 'inventory-sheet-hint',
    text: '点右侧加号快速增加盒数或瓶数，未填过单盒数量的药可直接顺手补填，确认后一次入库。',
  });

  const search = el('input', {
    type: 'search',
    class: 'inventory-picker-search',
    placeholder: '筛选药品名称或拼音…',
    'aria-label': '筛选批量补货药品',
  } as any) as HTMLInputElement;
  const searchWrap = el('div', { class: 'inventory-picker-search-bar' }, [
    el('span', { class: 'search-icon' }, [icon('search')]),
    search,
  ]);

  const list = el('div', { class: 'stockin-batch-list' });
  const summary = el('p', { class: 'inventory-review-summary', 'aria-live': 'polite' } as any);

  const commitBtn = createButton({
    label: '确认批量入库',
    icon: 'check',
    onClick: async () => {
      const selected = states.filter((s) => s.packageCount > 0);
      if (selected.length === 0) return;
      const missingPkgQty = selected.find((s) =>
        !isPackageContainerUnit(s.unit) && (!s.packageQuantity || s.packageQuantity <= 0),
      );
      if (missingPkgQty) {
        toast(`请先填写「${missingPkgQty.med.name}」每${missingPkgQty.packageUnit}有多少${missingPkgQty.unit}`);
        return;
      }
      commitBtn.disabled = true;
      let savedCount = 0;
      const failures: string[] = [];
      for (const row of selected) {
        try {
          const isContainerUnit = isPackageContainerUnit(row.unit);
          const addQty = isContainerUnit
            ? roundStock(row.packageCount)
            : roundStock(row.packageCount * row.packageQuantity!);
          const { remaining: _r, unit: _u, ...currentDetails } = row.med.inventory ?? {
            remaining: undefined,
            unit: undefined,
          };
          const nextDetails = {
            ...currentDetails,
            ...(!isContainerUnit && row.packageQuantity ? { packageQuantity: roundStock(row.packageQuantity) } : {}),
            packageUnit: row.packageUnit,
          };
          await updateMedicationInventory(
            row.med.id,
            {
              action: 'add',
              quantity: addQty,
              unit: row.unit,
              metadata: { expected: currentDetails, value: nextDetails },
            },
            {
              source: 'manual',
              sourceNote: isContainerUnit
                ? `批量补货 +${formatQty(row.packageCount)}${row.unit}`
                : `批量补货 +${formatQty(row.packageCount)}${row.packageUnit}（每${row.packageUnit}${formatQty(row.packageQuantity!)}${row.unit}，共+${formatQty(addQty)}${row.unit}）`,
            },
          );
          savedCount += 1;
        } catch (err) {
          failures.push(`${row.med.name}：${err instanceof Error ? err.message : '保存失败'}`);
        }
      }
      if (signal?.aborted) return;
      sheet?.close();
      if (failures.length > 0) {
        toast(`已入库 ${savedCount} 种，${failures.length} 种失败（${failures[0]}）`);
      } else {
        toast(`已完成 ${savedCount} 种药品批量补货`);
      }
      await onCommitted();
    },
  }) as HTMLButtonElement;

  const updateSummary = () => {
    const selected = states.filter((s) => s.packageCount > 0);
    const totalPackages = selected.reduce((sum, s) => sum + s.packageCount, 0);
    summary.textContent = selected.length > 0
      ? `已选 ${selected.length} 种药品 · 共 +${formatQty(totalPackages)} 包装`
      : '点击任意药品右侧 + 号即可加入本次补货';
    commitBtn.disabled = selected.length === 0;
  };

  const renderRows = () => {
    const keyword = search.value.trim();
    const visible = states.filter((s) => !keyword
      || matchPinyinOrText(s.med.name, keyword)
      || matchPinyinOrText(s.med.dosageText, keyword));

    list.replaceChildren(...visible.map((state) => {
      const card = el('div', {
        class: `stockin-batch-row${state.packageCount > 0 ? ' is-selected' : ''}`,
      });
      const stock = describeStock(state.med, rulesByMedId.get(state.med.id) ?? []);

      const top = el('div', { class: 'stockin-batch-top' });
      const info = el('div', { class: 'stockin-batch-info' }, [
        el('div', { class: 'stockin-batch-name', text: state.med.name }),
        el('div', {
          class: 'stockin-batch-sub',
          text: `${stock.short}${state.packageQuantity ? ` · ${formatQty(state.packageQuantity)}${state.unit}/${state.packageUnit}` : ''}`,
        }),
      ]);

      const countStepper = createStepper({
        value: state.packageCount,
        min: 0,
        step: 1,
        inputMode: 'numeric',
        ariaLabel: `${state.med.name}补货${state.packageUnit}数`,
      });
      const pkgBadge = el('span', { class: 'stockin-batch-unit-tag', text: state.packageUnit });
      const right = el('div', { class: 'stockin-batch-stepper-wrap' }, [countStepper.root, pkgBadge]);
      top.append(info, right);
      card.append(top);

      // 当选中该药且不是纯容器单位时，展示可编辑的「每盒/瓶含多少片」与换算小计
      const specBar = el('div', { class: 'stockin-batch-spec-bar' });
      const refreshSpecBar = () => {
        const active = state.packageCount > 0;
        card.classList.toggle('is-selected', active);
        if (!active) {
          specBar.hidden = true;
          return;
        }
        specBar.hidden = false;
        const isContainer = isPackageContainerUnit(state.unit);
        specBar.replaceChildren();
        if (isContainer) {
          specBar.append(el('span', {
            class: 'stockin-batch-total',
            text: `本次入库：+${formatQty(state.packageCount)}${state.unit}`,
          }));
          return;
        }
        const unitSel = createSelectControl({
          value: state.packageUnit,
          options: [
            ...COMMON_PACKAGE_UNITS.map((u) => ({ value: u, label: u })),
            ...(COMMON_PACKAGE_UNITS.includes(state.packageUnit as any) ? [] : [{ value: state.packageUnit, label: state.packageUnit }]),
          ],
          ariaLabel: `${state.med.name}包装类型`,
          className: 'stockin-compact-select',
        });
        const perPkgStepper = createStepper({
          value: state.packageQuantity,
          min: 0,
          step: 1,
          allowEmpty: true,
          inputMode: 'decimal',
          placeholder: '每盒数量',
          ariaLabel: `${state.med.name}每${state.packageUnit}数量`,
        });
        const totalEl = el('span', { class: 'stockin-batch-total' });
        const syncTotal = () => {
          const per = Number(perPkgStepper.input.value);
          state.packageQuantity = Number.isFinite(per) && per > 0 ? roundStock(per) : null;
          totalEl.textContent = state.packageQuantity
            ? `= +${formatQty(roundStock(state.packageCount * state.packageQuantity))}${state.unit}`
            : `请填每${state.packageUnit}含几${state.unit}`;
          totalEl.classList.toggle('is-warn', !state.packageQuantity);
        };
        unitSel.select.addEventListener('change', () => {
          state.packageUnit = normalizePackageUnit(unitSel.select.value) || '盒';
          pkgBadge.textContent = state.packageUnit;
          syncTotal();
        });
        perPkgStepper.input.addEventListener('input', syncTotal);
        perPkgStepper.input.addEventListener('change', syncTotal);
        syncTotal();
        specBar.append(
          el('span', { class: 'stockin-batch-spec-label', text: '包装' }),
          unitSel.root,
          el('span', { class: 'stockin-batch-spec-label', text: `每${state.packageUnit}` }),
          perPkgStepper.root,
          el('span', { class: 'stockin-batch-spec-label', text: state.unit }),
          totalEl,
        );
      };

      const onCountChange = () => {
        const val = Number(countStepper.input.value);
        state.packageCount = Number.isFinite(val) && val > 0 ? roundStock(val) : 0;
        refreshSpecBar();
        updateSummary();
      };
      countStepper.input.addEventListener('input', onCountChange);
      countStepper.input.addEventListener('change', onCountChange);
      refreshSpecBar();
      card.append(specBar);
      return card;
    }));
  };

  search.addEventListener('input', renderRows);
  renderRows();
  updateSummary();

  const actions = el('div', { class: 'inventory-sheet-actions' }, [
    commitBtn,
    createButton({ label: '取消', variant: 'text', onClick: () => sheet?.close() }),
  ]);

  sheet = openBottomSheet({
    label: '批量按盒或按瓶补货',
    className: 'stockin-batch-sheet',
    content: [title, hint, searchWrap, list, summary, actions],
  });
}

/**
 * 连续扫码入库抽屉：
 * - 扫到已绑定药盒条码 / GS1 追溯码，自动在底部清单 +1 盒/瓶（并提取 GS1 有效期）；
 * - 扫到未绑定条码，可原地绑定到药箱已有药（持久化条码下次免绑）或拍药盒正面识药；
 * - 扫完一键送进统一库存核对抽屉提交。
 */
export function openScanStockInSheet(params: {
  meds: Medication[];
  signal?: AbortSignal;
  onReview: StockInReviewCallback;
}): void {
  const { meds, signal, onReview } = params;
  let sheet: BottomSheetHandle | undefined;
  let activeScanner: Scanner | null = null;
  let closed = false;
  const dedupe = createScanDedupeTracker(1800);

  interface ScannedBucket {
    key: string;
    med?: Medication;
    name: string;
    packageCount: number;
    packageUnit: string;
    packageQuantity?: number;
    unit: string;
    expiryDate?: LocalDate;
    rawCode: string;
  }

  const buckets: ScannedBucket[] = [];
  const containerId = `stockin-scanner-${Date.now()}`;

  const title = el('h2', { class: 'inventory-sheet-title', text: '连续扫码入库' });
  const hint = el('p', {
    class: 'inventory-sheet-hint',
    text: '对准药盒条码或药监追溯码连续扫，已知药品自动 +1 盒/瓶；扫完点下方按钮统一核对入库。',
  });

  const viewport = el('div', { id: containerId, class: 'stockin-scan-viewport' });
  const statusBanner = el('div', { class: 'stockin-scan-status', text: '正在启动摄像头…' });
  const unknownPanel = el('div', { class: 'stockin-scan-unknown', hidden: true } as any);
  const scannedList = el('div', { class: 'stockin-scan-list' });

  const photoFallbackInput = el('input', { type: 'file', accept: 'image/*', hidden: true } as any) as HTMLInputElement;
  photoFallbackInput.setAttribute('capture', 'environment');

  const finishBtn = createButton({
    label: '核对并入库',
    icon: 'check',
    onClick: () => {
      if (buckets.length === 0) return;
      const items: InventorySpeechItem[] = buckets.map((b) => {
        const unit = b.unit || '片';
        const isContainer = isPackageContainerUnit(unit);
        const hasPkgQty = typeof b.packageQuantity === 'number' && b.packageQuantity > 0;
        const remaining = isContainer
          ? roundStock(b.packageCount)
          : hasPkgQty
            ? roundStock(b.packageCount * b.packageQuantity!)
            : 0;
        return {
          name: b.name,
          matchedMedId: b.med?.id,
          action: 'add',
          entryMode: isContainer ? 'unit' : 'package',
          packageCount: isContainer ? undefined : b.packageCount,
          packageUnit: b.packageUnit,
          packageQuantitySource: b.med?.inventory?.packageQuantity ? 'catalog' : hasPkgQty ? 'receipt' : 'unknown',
          expiryDate: b.expiryDate,
          confidence: b.med ? 0.98 : 0.85,
          inventory: {
            remaining,
            unit,
            ...(hasPkgQty ? { packageQuantity: b.packageQuantity } : {}),
            packageUnit: b.packageUnit,
            sourceNote: `扫码入库 +${formatQty(b.packageCount)}${b.packageUnit}`,
          },
          evidence: {
            ocrNames: [],
            rawText: `条码 ${b.rawCode}${b.expiryDate ? ` · 效期 ${b.expiryDate}` : ''}`,
          },
        };
      });
      closeSheet();
      onReview(reconcileInventorySpeechItems(items, meds), { sourceLabel: '扫码入库' });
    },
  }) as HTMLButtonElement;

  const stopScanner = async () => {
    const s = activeScanner;
    activeScanner = null;
    if (s) {
      try { await s.stop(); } catch { /* ignore */ }
    }
  };

  const closeSheet = () => {
    if (closed) return;
    closed = true;
    void stopScanner();
    sheet?.close();
  };

  const renderBuckets = () => {
    const totalBoxes = buckets.reduce((sum, b) => sum + b.packageCount, 0);
    finishBtn.disabled = buckets.length === 0;
    const span = finishBtn.querySelector('span');
    if (span) {
      span.textContent = buckets.length > 0 ? `核对并入库（已扫 ${formatQty(totalBoxes)} 盒/瓶）` : '等待扫码…';
    }
    if (buckets.length === 0) {
      scannedList.replaceChildren(
        el('div', { class: 'stockin-scan-empty', text: '暂未扫到药品，请将条码置于取景框内' }),
      );
      return;
    }
    scannedList.replaceChildren(...buckets.map((bucket, idx) => {
      const row = el('div', { class: 'stockin-scan-item' });
      const info = el('div', { class: 'stockin-scan-item-info' }, [
        el('strong', { text: bucket.name }),
        el('span', {
          text: [
            bucket.packageQuantity ? `每${bucket.packageUnit} ${formatQty(bucket.packageQuantity)}${bucket.unit}` : '核对时可补单盒量',
            bucket.expiryDate ? `效期 ${bucket.expiryDate}` : '',
          ].filter(Boolean).join(' · '),
        }),
      ]);
      const stepper = createStepper({
        value: bucket.packageCount,
        min: 0,
        step: 1,
        inputMode: 'numeric',
        ariaLabel: `${bucket.name}扫码${bucket.packageUnit}数`,
      });
      const onStep = () => {
        const next = Number(stepper.input.value);
        if (!Number.isFinite(next) || next <= 0) {
          buckets.splice(idx, 1);
          renderBuckets();
          return;
        }
        bucket.packageCount = roundStock(next);
        renderBuckets();
      };
      stepper.input.addEventListener('change', onStep);
      row.append(info, el('div', { class: 'stockin-scan-item-ctrl' }, [stepper.root, el('span', { text: bucket.packageUnit })]));
      return row;
    }));
  };

  const addMedToBuckets = (med: Medication, rawCode: string, expiryDate?: LocalDate) => {
    const unit = med.inventory?.unit?.trim() || med.doseUnit?.trim() || '片';
    const pkgUnit = med.inventory?.packageUnit
      ? getPackageUnit(med.inventory)
      : inferSuggestedPackageUnit(med.name, med.dosageText, unit);
    const existing = buckets.find((b) => b.med?.id === med.id);
    if (existing) {
      existing.packageCount = roundStock(existing.packageCount + 1);
      if (expiryDate && (!existing.expiryDate || expiryDate < existing.expiryDate)) {
        existing.expiryDate = expiryDate;
      }
    } else {
      buckets.unshift({
        key: med.id,
        med,
        name: med.name,
        packageCount: 1,
        packageUnit: pkgUnit,
        packageQuantity: med.inventory?.packageQuantity,
        unit,
        expiryDate,
        rawCode,
      });
    }
    renderBuckets();
    statusBanner.textContent = `已扫入「${med.name}」+1${pkgUnit}${expiryDate ? `（效期 ${expiryDate}）` : ''}，可继续扫下一盒`;
  };

  const showUnknownCodeHelper = (rawCode: string, productKey: { kind: 'gtin' | 'raw'; value: string }, expiryDate?: LocalDate) => {
    unknownPanel.hidden = false;
    unknownPanel.replaceChildren();
    unknownPanel.append(
      el('div', { class: 'stockin-scan-unknown-title', text: '药箱里还没绑定这个条码' }),
      el('div', { class: 'stockin-scan-unknown-code', text: `条码：${productKey.value}` }),
    );

    const medSelect = createSelectControl({
      value: meds[0]?.id ?? '',
      options: meds.map((m) => ({ value: m.id, label: m.name })),
      ariaLabel: '选择要绑定的药品',
    });

    const bindBtn = createButton({
      label: '绑定该药并 +1 盒/瓶',
      icon: 'check',
      onClick: async () => {
        const targetMed = meds.find((m) => m.id === medSelect.select.value);
        if (!targetMed) return;
        bindBtn.disabled = true;
        try {
          const nextIdentity = {
            gtins: [...(targetMed.identity?.gtins ?? [])],
            rawCodes: [...(targetMed.identity?.rawCodes ?? [])],
            ocrNames: [...(targetMed.identity?.ocrNames ?? [])],
            photoHashes: [...(targetMed.identity?.photoHashes ?? [])],
          };
          if (productKey.kind === 'gtin') {
            if (!nextIdentity.gtins.includes(productKey.value)) nextIdentity.gtins.push(productKey.value);
          } else if (!nextIdentity.rawCodes.includes(productKey.value)) {
            nextIdentity.rawCodes.push(productKey.value);
          }
          const updated: Medication = { ...targetMed, identity: nextIdentity };
          const saved = await saveMedicationProfile(updated, {
            isNew: false,
            expectedProfile: targetMed,
            expectedInventory: targetMed.inventory,
          });
          // 同步内存数组，本次会话后续再扫该码可直接命中
          const idx = meds.findIndex((m) => m.id === saved.med.id);
          if (idx >= 0) meds[idx] = saved.med;
          unknownPanel.hidden = true;
          addMedToBuckets(saved.med, rawCode, expiryDate);
          toast(`已记住「${saved.med.name}」的条码，下次扫码直接识别`);
          void activeScanner?.resume();
        } catch (err) {
          bindBtn.disabled = false;
          toast(err instanceof Error ? err.message : '绑定失败，请重试');
        }
      },
    }) as HTMLButtonElement;

    const photoBtn = createButton({
      label: '拍药盒正面识药',
      variant: 'secondary',
      icon: 'camera',
      onClick: () => {
        photoFallbackInput.value = '';
        photoFallbackInput.onchange = async () => {
          const file = photoFallbackInput.files?.[0];
          photoFallbackInput.value = '';
          if (!file || closed) return;
          statusBanner.textContent = '正在识别药盒正面…';
          try {
            const session = await createIdentifySession('inventory_batch', 'medicine-photo');
            const res = await identifyInventoryBatchByBlob(file, undefined, {
              session,
              signal,
              catalog: buildInventoryCatalogHints(meds),
            });
            const first = reconcileInventorySpeechItems(res.items, meds)[0];
            if (!first) {
              toast('没认出药名，请直接绑定已有药品或换角度再拍');
              return;
            }
            const matched = first.matchedMedId ? meds.find((m) => m.id === first.matchedMedId) : undefined;
            if (matched) {
              addMedToBuckets(matched, rawCode, expiryDate ?? first.expiryDate);
            } else {
              buckets.unshift({
                key: `new:${rawCode}`,
                name: first.name,
                packageCount: first.packageCount ?? 1,
                packageUnit: first.packageUnit || '盒',
                packageQuantity: first.inventory.packageQuantity,
                unit: first.inventory.unit || '片',
                expiryDate: expiryDate ?? first.expiryDate,
                rawCode,
              });
              renderBuckets();
              statusBanner.textContent = `已识别「${first.name}」并加入待入库清单`;
            }
            unknownPanel.hidden = true;
            void activeScanner?.resume();
          } catch (err) {
            toast(err instanceof Error ? err.message : '识别药盒失败');
          }
        };
        photoFallbackInput.click();
      },
    });

    const skipBtn = createButton({
      label: '跳过，继续扫下一盒',
      variant: 'text',
      onClick: () => {
        unknownPanel.hidden = true;
        statusBanner.textContent = '已跳过，请对准下一盒条码';
        void activeScanner?.resume();
      },
    });

    unknownPanel.append(medSelect.root, el('div', { class: 'stockin-scan-unknown-actions' }, [bindBtn, photoBtn, skipBtn]));
  };

  renderBuckets();
  const actions = el('div', { class: 'inventory-sheet-actions' }, [
    finishBtn,
    createButton({ label: '关闭', variant: 'text', onClick: closeSheet }),
  ]);

  sheet = openBottomSheet({
    label: '连续扫码入库',
    className: 'stockin-scan-sheet',
    content: [title, hint, viewport, statusBanner, unknownPanel, scannedList, actions, photoFallbackInput],
    onClose: () => {
      closed = true;
      void stopScanner();
    },
  });

  // 弹层挂载后再启动相机扫描
  window.setTimeout(() => {
    if (closed || signal?.aborted) return;
    void startScan({
      containerId,
      onScan: (result) => {
        if (closed) return;
        const lookup = findMedicationByScanCode(result.raw, meds);
        const dedupeRes = dedupe.check(lookup.raw, lookup.productKey, lookup.serial);
        if (!dedupeRes.accepted) {
          statusBanner.textContent = dedupeRes.reason === 'duplicate-serial'
            ? '这一盒已经扫过了，请换下一盒'
            : '请稍等片刻再扫下一盒同款药';
          window.setTimeout(() => { if (!closed && unknownPanel.hidden) void activeScanner?.resume(); }, 600);
          return;
        }
        if (lookup.med) {
          addMedToBuckets(lookup.med, lookup.raw, lookup.expiryDate);
          window.setTimeout(() => { if (!closed && unknownPanel.hidden) void activeScanner?.resume(); }, 900);
        } else {
          statusBanner.textContent = '发现未登记条码，请在下方选择绑定或拍药盒识别';
          showUnknownCodeHelper(lookup.raw, lookup.productKey, lookup.expiryDate);
        }
      },
      onError: (msg) => {
        if (!closed) statusBanner.textContent = msg || '摄像头暂时不可用，请检查权限或改用拍照识单';
      },
    }).then((scanner) => {
      if (closed || signal?.aborted) {
        void scanner.stop();
        return;
      }
      activeScanner = scanner;
      statusBanner.textContent = '请将药盒条码或药监码放入取景框';
    }).catch((err) => {
      if (!closed) {
        statusBanner.textContent = err instanceof Error ? err.message : '无法打开摄像头，请检查相机权限';
      }
    });
  }, 80);
}
