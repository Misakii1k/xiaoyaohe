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

export function renderAssistantPermissionPanel(): HTMLElement {
  return panel({
    title: '助手权限',
    iconName: 'shield',
    iconTone: 'emerald',
    chip: assistantPermissionPanelChip(),
    defaultOpen: false,
    renderBody: (body) => {
      const card = el('div', { class: 'settings-subcard' });
      const header = el('div', { class: 'settings-subcard-header' });
      const titleWrap = el('div', { class: 'settings-subcard-title-wrap' }, [
        el('span', { class: 'settings-subcard-title', text: '修改执行档位' }),
      ]);
      const currentOpt = getPermissionModeOption(getAssistantPermissionMode());
      const badge = el('span', {
        class: 'chip-pill chip-primary',
        text: currentOpt.shortLabel,
      });
      header.append(titleWrap, badge);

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
        badge.textContent = opt.shortLabel;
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
      };

      const unsub = onAssistantPermissionModeChange((mode) => {
        if (!control.isConnected) {
          unsub();
          return;
        }
        syncView(mode);
      });

      const redline = el('div', {
        class: 'settings-toggle-desc mt-2',
        text: '安全红线：密钥配置、外发授权、系统权限和备份覆盖导入始终只能由你在这里手动操作。',
      });

      card.append(header, control, desc, redline);
      body.append(card);
    },
  });
}
