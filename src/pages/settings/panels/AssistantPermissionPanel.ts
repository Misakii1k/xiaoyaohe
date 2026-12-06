import { el, toast } from '../../../ui/components';
import { createSegmentedControl } from '../../../ui/primitives/SegmentedControl';
import {
  ASSISTANT_PERMISSION_MODES,
  getAssistantPermissionMode,
  getPermissionModeOption,
  onAssistantPermissionModeChange,
  setAssistantPermissionMode,
  type AssistantPermissionMode,
} from '../../../ai/assistantPermissions';
import type { PanelChip } from '../types';
import { panel, setChip } from '../components/panelPrimitives';

export function assistantPermissionPanelChip(): PanelChip {
  const mode = getAssistantPermissionMode();
  const opt = getPermissionModeOption(mode);
  return {
    text: opt.shortLabel,
    tone: mode === 'readonly' ? 'warn' : mode === 'strict' ? 'info' : 'ok',
  };
}

export function buildAssistantPermissionBody(
  body: HTMLElement,
  onChipChange?: (chip: PanelChip) => void,
): void {
  const card = el('div', { class: 'settings-subcard' });
  const currentOpt = getPermissionModeOption(getAssistantPermissionMode());

  const desc = el('div', {
    class: 'settings-toggle-desc',
    text: currentOpt.description,
  });

  const control = createSegmentedControl<AssistantPermissionMode>(
    '小助手操作权限',
    ASSISTANT_PERMISSION_MODES.map((m) => ({ value: m.value, label: m.shortLabel })),
    currentOpt.value,
    (value) => {
      const next = setAssistantPermissionMode(value);
      syncView(next);
      toast(`助手权限已切为「${getPermissionModeOption(next).shortLabel}」`);
    },
  );

  const syncView = (mode: AssistantPermissionMode) => {
    const opt = getPermissionModeOption(mode);
    desc.textContent = opt.description;
    const buttons = Array.from(control.querySelectorAll<HTMLButtonElement>('button'));
    buttons.forEach((btn, idx) => {
      const item = ASSISTANT_PERMISSION_MODES[idx];
      const selected = item?.value === mode;
      btn.classList.toggle('is-selected', selected);
      btn.setAttribute('aria-pressed', String(selected));
    });
    const host = body.closest('.panel');
    if (host) setChip(host as HTMLElement, assistantPermissionPanelChip());
    onChipChange?.(assistantPermissionPanelChip());
  };

  const unsub = onAssistantPermissionModeChange((mode) => {
    if (!control.isConnected) {
      unsub();
      return;
    }
    syncView(mode);
  });

  card.append(control, desc);
  body.append(card);
}

export function renderAssistantPermissionPanel(): HTMLElement {
  return panel({
    title: '助手权限',
    iconName: 'shield',
    iconTone: 'emerald',
    chip: assistantPermissionPanelChip(),
    defaultOpen: false,
    renderBody: (body) => buildAssistantPermissionBody(body),
  });
}
