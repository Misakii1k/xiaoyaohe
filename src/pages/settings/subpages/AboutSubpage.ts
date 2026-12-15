import { el } from '../../../ui/components';
import { openBottomSheet } from '../../../ui/primitives/BottomSheet';
import { createButton } from '../../../ui/primitives/Button';
import { renderAboutSection } from '../components/AboutSection';
import {
  buildDiagnosticsBody,
  diagnosticsChip,
} from '../panels/DiagnosticsPanel';
import {
  createSettingsNavRow,
  createSubpageSection,
  renderSettingsSubpage,
} from '../components/subpagePrimitives';

export function renderAboutSubpage(
  root: HTMLElement,
  signal?: AbortSignal,
): () => void {
  if (signal?.aborted) return () => {};

  const content = el('div', { class: 'settings-subpage-split settings-about-layout' });

  // 1. 完整的「关于小药盒」品牌展示卡
  content.append(renderAboutSection());

  // 2. 底部紧凑入口：诊断记录（点击弹抽屉查看、复制与清空）
  const diagRow = createSettingsNavRow({
    title: '诊断记录',
    iconName: 'info',
    chip: diagnosticsChip(),
    testId: 'about-row-diagnostics',
    onClick: () => {
      const sheetBody = el('div', { class: 'settings-sheet-stack' });
      buildDiagnosticsBody(sheetBody, undefined, (chip) => diagRow.setStatus(chip));
      const closeBtn = createButton({
        label: '完成',
        variant: 'primary',
        onClick: () => sheet.close(),
      });
      const sheet = openBottomSheet({
        label: '诊断记录',
        content: [
          el('h3', { class: 'settings-sheet-title', text: '诊断记录' }),
          sheetBody,
          el('div', { class: 'btn-row mt-3' }, [closeBtn]),
        ],
        onClose: () => diagRow.setStatus(diagnosticsChip()),
      });
    },
  });

  const diagCard = el('div', { class: 'settings-group-card settings-nav-card' }, [diagRow.element]);
  content.append(createSubpageSection('问题排查', [diagCard], { iconName: 'info' }));

  renderSettingsSubpage({
    root,
    title: '关于与诊断',
    backFallback: '/settings',
    content,
  });

  return () => {};
}
