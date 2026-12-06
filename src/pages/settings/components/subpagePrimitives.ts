import { el, icon, renderPage, type IconName } from '../../../ui/components';
import { createIconButton } from '../../../ui/primitives/IconButton';
import { goBack } from '../../../router';
import type { PanelChip } from '../types';

export interface SettingsNavRowHandle {
  element: HTMLButtonElement;
  setStatus: (chip: PanelChip) => void;
  setSubtitle: (text: string) => void;
}

export interface SettingsNavRowOpts {
  title: string;
  subtitle?: string;
  iconName: IconName;
  chip?: PanelChip;
  onClick: () => void;
  testId?: string;
}

/** 设置一级/二级列表的通用导航行：左侧图标+标题，右侧清爽状态摘要+箭头 */
export function createSettingsNavRow(opts: SettingsNavRowOpts): SettingsNavRowHandle {
  const row = el('button', {
    class: 'settings-nav-row',
    type: 'button',
    ...(opts.testId ? { 'data-testid': opts.testId } : {}),
  }) as HTMLButtonElement;

  const lead = el('span', { class: 'settings-nav-lead' });
  const iconWrap = el('span', { class: 'settings-nav-icon', 'aria-hidden': 'true' });
  iconWrap.append(icon(opts.iconName));

  const copy = el('span', { class: 'settings-nav-copy' });
  const titleEl = el('span', { class: 'settings-nav-title', text: opts.title });
  const subtitleEl = el('span', { class: 'settings-nav-subtitle', text: opts.subtitle ?? '' });
  subtitleEl.hidden = !opts.subtitle;
  copy.append(titleEl, subtitleEl);
  lead.append(iconWrap, copy);

  const trailing = el('span', { class: 'settings-nav-trailing' });
  const statusEl = el('span', {
    class: `settings-nav-status tone-${opts.chip?.tone ?? 'muted'}`,
    text: opts.chip?.text ?? '',
  });
  statusEl.hidden = !opts.chip?.text;

  const chevron = el('span', { class: 'settings-nav-chevron', 'aria-hidden': 'true' });
  chevron.append(icon('chevron-right'));

  trailing.append(statusEl, chevron);
  row.append(lead, trailing);
  row.onclick = opts.onClick;

  return {
    element: row,
    setStatus(chip: PanelChip) {
      statusEl.className = `settings-nav-status tone-${chip.tone}`;
      statusEl.textContent = chip.text;
      statusEl.hidden = !chip.text;
    },
    setSubtitle(text: string) {
      subtitleEl.textContent = text;
      subtitleEl.hidden = !text;
    },
  };
}

/** 分组卡片：小节标题 + 实色圆角列表容器 */
export function createSettingsNavGroup(
  title: string,
  iconName: IconName,
  rows: HTMLElement[],
): HTMLElement {
  const section = el('section', { class: 'settings-group-section' });
  const head = el('div', { class: 'settings-group-header' });
  head.append(icon(iconName, 'settings-group-icon'));
  head.append(el('h2', { class: 'settings-group-title', text: title }));
  section.append(head);

  const card = el('div', { class: 'settings-group-card settings-nav-card' });
  for (const row of rows) {
    card.append(row);
  }
  section.append(card);
  return section;
}

/** 子页小节容器：小节标题 + 任意内容节点 */
export function createSubpageSection(
  title: string,
  children: HTMLElement[],
  options?: { iconName?: IconName; trailing?: HTMLElement; className?: string },
): HTMLElement {
  const section = el('section', {
    class: `settings-subpage-section${options?.className ? ` ${options.className}` : ''}`,
  });
  const head = el('div', { class: 'settings-subpage-section-head' });
  const titleWrap = el('div', { class: 'settings-group-header' });
  if (options?.iconName) {
    titleWrap.append(icon(options.iconName, 'settings-group-icon'));
  }
  titleWrap.append(el('h2', { class: 'settings-group-title', text: title }));
  head.append(titleWrap);
  if (options?.trailing) {
    head.append(options.trailing);
  }
  section.append(head, ...children);
  return section;
}

export interface SettingsSubpageOpts {
  root: HTMLElement;
  title: string;
  backFallback?: string;
  topRight?: HTMLElement;
  content: HTMLElement;
}

/** 渲染统一的设置二级/三级子页面（带返回按钮、无底栏沉浸布局） */
export function renderSettingsSubpage(opts: SettingsSubpageOpts): void {
  const backButton = createIconButton({
    icon: 'arrow-left',
    label: '返回',
    onClick: () => goBack(opts.backFallback ?? '/settings'),
  });
  opts.content.classList.add('page', 'page-light', 'settings-page', 'settings-subpage');
  renderPage({
    root: opts.root,
    title: opts.title,
    activeTab: 'settings',
    topLeft: backButton,
    topRight: opts.topRight,
    content: opts.content,
    showTabbar: false,
  });
}
