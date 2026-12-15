import {
  getInventoryDeductionMode,
  getInventoryDeductionModeDescription,
  getInventoryDeductionModeLabel,
  setInventoryDeductionMode,
  type InventoryDeductionMode,
} from '../features/inventoryDeductionMode';
import { el, toast } from './components';
import { openBottomSheet, type BottomSheetHandle } from './primitives/BottomSheet';
import { createButton } from './primitives/Button';
import { createSegmentedControl } from './primitives/SegmentedControl';

export const INVENTORY_DEDUCTION_MODE_OPTIONS = [
  { value: 'sort' as const, label: '分药后扣库存' },
  { value: 'intake' as const, label: '确认服药后扣库存' },
];

export function renderInventoryDeductionModeCard(
  onChanged?: (mode: InventoryDeductionMode) => void,
): HTMLElement {
  const current = getInventoryDeductionMode();
  const card = el('div', {
    class: 'settings-subcard',
    'data-testid': 'inventory-deduction-mode-card',
  });
  const desc = el('div', {
    class: 'settings-toggle-desc',
    text: getInventoryDeductionModeDescription(current),
  });
  const control = createSegmentedControl<InventoryDeductionMode>(
    '库存扣减时机',
    INVENTORY_DEDUCTION_MODE_OPTIONS,
    current,
    (next) => {
      setInventoryDeductionMode(next);
      desc.textContent = getInventoryDeductionModeDescription(next);
      toast(`已切换为「${getInventoryDeductionModeLabel(next)}」`);
      onChanged?.(next);
    },
  );
  card.append(
    el('div', { class: 'settings-toggle-title', text: '扣库存时机' }),
    el('div', { class: 'mt-2' }, [control]),
    el('div', { class: 'mt-2' }, [desc]),
  );
  return card;
}

export function openInventoryDeductionModeSheet(
  onChanged?: (mode: InventoryDeductionMode) => void,
): BottomSheetHandle {
  const closeBtn = createButton({
    label: '完成',
    variant: 'primary',
    onClick: () => sheet.close(),
  });
  const sheet = openBottomSheet({
    label: '扣库存时机',
    content: [
      renderInventoryDeductionModeCard(onChanged),
      el('div', { class: 'btn-row mt-3' }, [closeBtn]),
    ],
    onClose: () => onChanged?.(getInventoryDeductionMode()),
  });
  return sheet;
}
