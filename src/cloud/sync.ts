import { getSession, type Session } from './auth';
import { api } from './api';
import { labels, type Category, type Doc, type Options } from './syncData';
import { backup, optionsFor, restore, synchronize, waitForWifi, type Conflict, type Listing, type Resolution } from './syncEngine';
import { el, toast } from '../ui/components';
import { createButton } from '../ui/primitives/Button';
import { openBottomSheet } from '../ui/primitives/BottomSheet';
import {
  createSettingsNavGroup,
  createSettingsNavRow,
} from '../pages/settings/components/subpagePrimitives';
import type { PanelChip } from '../pages/settings/types';

const statusEvent = 'medbox:sync-status';
let current: { id: string; status: string; conflicts: Conflict[] } | undefined;
let pending = false;
let timer: ReturnType<typeof setTimeout> | undefined;
let started = false;
let failures = 0;

const CORE_CATEGORIES: Category[] = ['medicine', 'periods', 'photos', 'profile'];
const EXTRA_CATEGORIES: Category[] = ['appearance', 'chats', 'providers', 'secrets'];

function show(user: Session, status: string, conflicts = current?.id === user.id ? current.conflicts : []) {
  current = { id: user.id, status, conflicts };
  window.dispatchEvent(new Event(statusEvent));
}

function errorMessage(error: unknown) {
  if (!navigator.onLine) return '离线，联网后重试';
  if (error instanceof Error && error.message.length < 130 && /[\u4e00-\u9fa5]/.test(error.message)) return error.message;
  return '同步未完成，请检查网络和登录状态';
}

function schedule(delay = 1500) {
  clearTimeout(timer);
  timer = setTimeout(() => void run('auto'), delay);
}

type Action = 'auto' | 'manual' | 'backup' | { restore: string } | Resolution;
async function run(action: Action, expected?: Session) {
  if (navigator.locks) {
    return navigator.locks.request('medbox-cloud-sync', () => execute(action, expected));
  }
  return execute(action, expected);
}

async function execute(action: Action, expected?: Session) {
  if (pending) {
    if (action === 'auto') schedule(4000);
    return;
  }
  pending = true;
  let user;
  try {
    user = await getSession();
    if (!user || (expected && expected.token !== user.token)) return;
    const options = optionsFor(user);
    if (action === 'auto' && !options.auto) return;
    show(user, '正在同步…');
    if (typeof action === 'object' && 'restore' in action) {
      await restore(user, options, action.restore);
      show(user, '已恢复到本机', []);
      toast('已恢复备份到本机');
      schedule();
      return;
    }
    if (action === 'backup') {
      const saved = await backup(user, options);
      show(user, saved ? '已备份' : '没有新增内容需要备份');
      toast(saved ? '云端加密备份已完成' : '内容未变化，无需重复备份');
      return;
    }
    const conflicts = await synchronize(user, options, typeof action === 'object' ? action : undefined);
    failures = 0;
    if (conflicts.length) {
      show(user, '有 ' + conflicts.length + ' 项需要确认', conflicts);
      return;
    }
    const at = new Date().toLocaleString();
    localStorage.setItem('medbox.sync.at.' + user.id, at);
    if (waitForWifi(options)) {
      show(user, '照片和备份等待 Wi-Fi 连接，其他数据已同步', []);
      return;
    }
    show(user, '上次同步 ' + at, []);
    const last = Number(localStorage.getItem('medbox.sync.backup.' + user.id));
    if (options.daily && Date.now() - last >= 86400000) {
      try {
        if (await backup(user, options)) show(user, '已同步并备份 ' + at);
      } catch (error) {
        show(user, '数据已同步，备份失败。' + errorMessage(error));
      }
    }
  } catch (error) {
    if (user) show(user, errorMessage(error));
    if (action === 'auto' && navigator.onLine && failures++ < 5) schedule(5000 * 2 ** failures);
  } finally {
    pending = false;
  }
}

export function startCloudSync() {
  if (started) return;
  started = true;
  window.addEventListener('online', () => schedule());
  window.addEventListener('medbox:data-changed', () => schedule());
  window.addEventListener('medbox:cloud-change', event => {
    if ((event as CustomEvent).detail === 'family') return;
    if ((event as CustomEvent).detail === 'auth') current = undefined;
    schedule();
  });
  document.addEventListener('visibilitychange', () => {
    if (!document.hidden) schedule();
  });
  setInterval(() => {
    if (!document.hidden && navigator.onLine) schedule();
  }, 15 * 60_000);
  schedule();
}

export async function getCloudEntryChip(): Promise<PanelChip> {
  try {
    const session = await getSession();
    if (!session) return { text: '未登录', tone: 'muted' };
    const state = current?.id === session.id ? current : undefined;
    if (state?.conflicts.length) return { text: `${state.conflicts.length} 项待确认`, tone: 'warn' };
    if (state?.status === '正在同步…') return { text: '同步中', tone: 'info' };
    if (localStorage.getItem('medbox.sync.at.' + session.id)) return { text: '已同步', tone: 'ok' };
    return { text: session.username, tone: 'ok' };
  } catch {
    return { text: '未登录', tone: 'muted' };
  }
}

function summary(doc?: Doc) {
  if (!doc) return '已删除';
  if (doc.kind === 'medicine') {
    const med = doc.value.meds[0];
    if (!med || med.deleted) return '已删除';
    const timing = doc.value.rules.filter(r => !r.deleted && r.enabled).map(r => r.timeLocal).join('、');
    const stock = med.inventory ? '剩余 ' + med.inventory.remaining + med.inventory.unit : '';
    return [
      med.name,
      med.dosageText,
      med.amountPerDose,
      timing,
      stock,
      doc.value.logs.length + ' 条记录',
      new Date(med.updatedAt).toLocaleString(),
    ].filter(Boolean).join(' · ');
  }
  if (doc.kind === 'appearance') {
    return { dark: '深色', light: '浅色', system: '跟随系统' }[doc.value.theme]
      + (doc.value.care ? ' · 关怀大字' : '');
  }
  if (doc.kind === 'periods') return doc.value.timeLocal;
  if (doc.kind === 'profile') return doc.value.name || '头像';
  return labels[doc.kind];
}

function confirmAction(label: string, message: string, accept: () => void, danger = false) {
  const sheet = openBottomSheet({
    label,
    content: [
      el('div', { class: 'cloud-sheet-body' }, [
        el('h2', { class: 'cloud-sheet-title', text: label }),
        el('p', { class: 'cloud-hint-text', text: message }),
        createButton({
          label,
          variant: danger ? 'danger' : 'primary',
          onClick: () => {
            sheet.close();
            accept();
          },
        }),
        createButton({ label: '取消', variant: 'text', onClick: () => sheet.close() }),
      ]),
    ],
  });
}

function countSelectedCategories(options: Options): number {
  return (Object.keys(labels) as Category[]).filter(k => options[k]).length;
}

function resolveBadge(statusText: string, conflictCount: number): { text: string; tone: 'ok' | 'warn' | 'info' | 'muted' } {
  if (conflictCount > 0) return { text: `${conflictCount} 项待确认`, tone: 'warn' };
  if (statusText === '正在同步…') return { text: '同步中', tone: 'info' };
  if (statusText.includes('离线') || statusText.includes('未完成') || statusText.includes('失败')) {
    return { text: '待重试', tone: 'warn' };
  }
  if (statusText.includes('等待 Wi-Fi')) return { text: '等待 Wi-Fi', tone: 'info' };
  if (statusText.includes('上次同步') || statusText.includes('已同步') || statusText.includes('已备份') || statusText.includes('已恢复')) {
    return { text: '已同步', tone: 'ok' };
  }
  return { text: '待同步', tone: 'muted' };
}

export interface CloudSyncSections {
  heroCard: HTMLElement;
  conflictHost: HTMLElement;
  syncNavGroup: HTMLElement;
}

export function createCloudSyncSections(user: Session, signal?: AbortSignal): CloudSyncSections {
  const options = optionsFor(user);
  const saveOptions = () => {
    localStorage.setItem('medbox.sync.options.' + user.id, JSON.stringify(options));
    contentRow.setStatus({ text: `已选 ${countSelectedCategories(options)}/${Object.keys(labels).length} 项`, tone: 'muted' });
    schedule();
  };

  let latestListing: Listing | null = null;
  let listingError = '';
  const listingListeners = new Set<() => void>();

  // 1. 顶部账号与同步概览卡
  const avatarText = Array.from(user.username.trim())[0]?.toUpperCase() || '账';
  const badgeEl = el('span', { class: 'cloud-pill tone-muted', text: '待同步' });
  const statusLine = el('p', { class: 'cloud-hero-sub', role: 'status', text: '等待首次同步' });

  const nameRow = el('div', { class: 'cloud-hero-name-row' }, [
    el('span', { class: 'cloud-hero-name', text: user.username }),
    ...(user.admin ? [el('span', { class: 'cloud-pill tone-info', text: '管理员' })] : []),
  ]);

  const heroHead = el('div', { class: 'cloud-hero-head' }, [
    el('div', { class: 'cloud-hero-identity' }, [
      el('span', { class: 'cloud-avatar-badge', 'aria-hidden': 'true', text: avatarText }),
      el('div', { class: 'cloud-hero-meta' }, [nameRow, statusLine]),
    ]),
    badgeEl,
  ]);

  const quotaText = el('span', { text: '正在读取云端空间…' });
  const quotaPercentText = el('span', { text: '' });
  const quotaFill = el('div', { class: 'cloud-quota-fill' });
  quotaFill.style.width = '0%';
  const quotaBlock = el('div', { class: 'cloud-quota' }, [
    el('div', { class: 'cloud-quota-head' }, [quotaText, quotaPercentText]),
    el('div', { class: 'cloud-quota-track' }, [quotaFill]),
  ]);

  const manualBtn = createButton({
    label: '立即同步',
    variant: 'primary',
    onClick: () => void run('manual', user),
  });

  const autoSwitch = el('input', { type: 'checkbox', role: 'switch' }) as HTMLInputElement;
  autoSwitch.checked = options.auto;
  autoSwitch.onchange = () => {
    options.auto = autoSwitch.checked;
    saveOptions();
  };
  const autoRow = el('label', { class: 'cloud-inline-toggle' }, [
    el('span', { class: 'cloud-inline-toggle-copy' }, [
      el('span', { class: 'cloud-inline-toggle-title', text: '自动同步' }),
      el('span', { class: 'cloud-inline-toggle-desc', text: '数据变动或切回应用时自动与云端保持一致' }),
    ]),
    autoSwitch,
  ]);

  const heroCard = el('section', { class: 'cloud-hero-card', 'data-testid': 'cloud-hero-card' }, [
    heroHead,
    quotaBlock,
    manualBtn,
    autoRow,
  ]);

  // 2. 冲突处理区（仅在有冲突时显示）
  const conflictHost = el('section', { class: 'cloud-conflict-section', 'data-testid': 'cloud-conflicts' });
  conflictHost.hidden = true;

  // 3. 「同步与备份」分组导航行
  const openSyncContentSheet = () => {
    const body = el('div', { class: 'cloud-sheet-body' });
    const inputs = new Map<keyof Options, HTMLInputElement>();

    const makeSwitchRow = (key: keyof Options, title: string, desc?: string) => {
      const input = el('input', { type: 'checkbox', role: 'switch' }) as HTMLInputElement;
      input.checked = options[key];
      inputs.set(key, input);
      input.onchange = () => {
        options[key] = input.checked;
        if (key === 'secrets' && input.checked && !options.providers) {
          options.providers = true;
          const providerInput = inputs.get('providers');
          if (providerInput) providerInput.checked = true;
          toast('已同步开启「助手模型和服务商」');
        }
        if (key === 'providers' && !input.checked && options.secrets) {
          options.secrets = false;
          const secretInput = inputs.get('secrets');
          if (secretInput) secretInput.checked = false;
          toast('已同步关闭「助手密钥」');
        }
        saveOptions();
      };
      const copy = el('span', { class: 'cloud-sheet-row-copy' }, [
        el('span', { class: 'cloud-sheet-row-title', text: title }),
        ...(desc ? [el('span', { class: 'cloud-sheet-row-sub', text: desc })] : []),
      ]);
      return el('label', { class: 'cloud-sheet-row' }, [copy, input]);
    };

    const coreGroup = el('div', { class: 'cloud-sheet-group' }, [
      el('p', { class: 'cloud-sheet-group-title', text: '核心用药数据' }),
      el('div', { class: 'cloud-sheet-card' }, CORE_CATEGORIES.map(k => makeSwitchRow(k, labels[k]))),
    ]);

    const extraGroup = el('div', { class: 'cloud-sheet-group' }, [
      el('p', { class: 'cloud-sheet-group-title', text: '外观与 AI 助手' }),
      el('div', { class: 'cloud-sheet-card' }, EXTRA_CATEGORIES.map(k =>
        makeSwitchRow(
          k,
          labels[k],
          k === 'secrets' ? '仅在开启「助手模型和服务商」后同步，全程本机加密' : undefined,
        ),
      )),
    ]);

    const netGroup = el('div', { class: 'cloud-sheet-group' }, [
      el('p', { class: 'cloud-sheet-group-title', text: '网络策略' }),
      el('div', { class: 'cloud-sheet-card' }, [
        makeSwitchRow('wifi', '仅在识别到 Wi-Fi 时上传照片', '无法判断网络类型时也会暂缓上传照片和含图备份'),
      ]),
    ]);

    const sheet = openBottomSheet({
      label: '同步内容',
      content: [
        el('div', { class: 'cloud-sheet-body' }, [
          el('div', { class: 'cloud-sheet-head' }, [
            el('h2', { class: 'cloud-sheet-title', text: '同步内容' }),
            createButton({ label: '完成', variant: 'text', onClick: () => sheet.close() }),
          ]),
          coreGroup,
          extraGroup,
          netGroup,
        ]),
      ],
    });
    void body;
  };

  const openBackupSheet = () => {
    const listWrap = el('div', { class: 'cloud-stack' });
    const quotaSummary = el('p', { class: 'cloud-hint-text' });
    const backupBtn = createButton({
      label: '立即备份',
      variant: 'primary',
      onClick: () => void run('backup', user),
    });

    const dailyInput = el('input', { type: 'checkbox', role: 'switch' }) as HTMLInputElement;
    dailyInput.checked = options.daily;
    dailyInput.onchange = () => {
      options.daily = dailyInput.checked;
      saveOptions();
    };
    const dailyCard = el('div', { class: 'cloud-sheet-card' }, [
      el('label', { class: 'cloud-sheet-row' }, [
        el('span', { class: 'cloud-sheet-row-copy' }, [
          el('span', { class: 'cloud-sheet-row-title', text: '每天同步后备份一次' }),
          el('span', { class: 'cloud-sheet-row-sub', text: '内容未变动时复用最近备份，默认保留 30 天' }),
        ]),
        dailyInput,
      ]),
    ]);

    const renderList = () => {
      const busy = current?.id === user.id && current.status === '正在同步…';
      backupBtn.disabled = busy;
      if (listingError) {
        quotaSummary.textContent = listingError;
      } else if (latestListing) {
        quotaSummary.textContent = `已用 ${(latestListing.used / 1e6).toFixed(1)} MB / 共 ${(latestListing.limit / 1e6).toFixed(0)} MB（所有设备与备份共享）`;
      } else {
        quotaSummary.textContent = '正在读取备份列表…';
      }
      listWrap.replaceChildren();
      if (!latestListing) return;
      if (!latestListing.items.length) {
        listWrap.append(el('div', { class: 'cloud-empty-state', text: '还没有云端备份，点上方「立即备份」即可创建。' }));
        return;
      }
      const card = el('div', { class: 'cloud-sheet-card' });
      for (const item of latestListing.items) {
        const time = new Date(item.time).toLocaleString();
        card.append(
          el('div', { class: 'cloud-sheet-row' }, [
            el('span', { class: 'cloud-sheet-row-copy' }, [
              el('span', { class: 'cloud-sheet-row-title', text: time }),
              el('span', { class: 'cloud-sheet-row-sub', text: '加密快照' }),
            ]),
            el('div', { class: 'cloud-sheet-row-actions' }, [
              createButton({
                label: '恢复',
                variant: 'secondary',
                ariaLabel: '恢复 ' + time,
                onClick: () => confirmAction(
                  '恢复备份',
                  `将先自动备份当前本机数据，再用 ${time} 的记录替换已开启同步类别的对应内容。`,
                  () => void run({ restore: item.id }, user),
                ),
              }),
              createButton({
                label: '删除',
                variant: 'text',
                ariaLabel: '删除 ' + time + ' 的备份',
                onClick: () => confirmAction(
                  '删除备份',
                  `删除 ${time} 的备份后无法找回。`,
                  () => {
                    void api('/sync/delete', { id: item.id }, user.token)
                      .then(() => fetchListing())
                      .then(() => toast('已删除备份'))
                      .catch(error => show(user, errorMessage(error)));
                  },
                  true,
                ),
              }),
            ]),
          ]),
        );
      }
      listWrap.append(card);
    };

    listingListeners.add(renderList);
    const onSyncStatus = () => renderList();
    window.addEventListener(statusEvent, onSyncStatus);

    const sheet = openBottomSheet({
      label: '加密备份',
      onClose: () => {
        listingListeners.delete(renderList);
        window.removeEventListener(statusEvent, onSyncStatus);
      },
      content: [
        el('div', { class: 'cloud-sheet-body' }, [
          el('div', { class: 'cloud-sheet-head' }, [
            el('h2', { class: 'cloud-sheet-title', text: '加密备份' }),
            createButton({ label: '关闭', variant: 'text', onClick: () => sheet.close() }),
          ]),
          quotaSummary,
          dailyCard,
          backupBtn,
          el('p', { class: 'cloud-sheet-group-title', text: '历史备份' }),
          listWrap,
        ]),
      ],
    });

    renderList();
    void fetchListing();
  };

  const contentRow = createSettingsNavRow({
    title: '同步内容',
    iconName: 'list',
    chip: { text: `已选 ${countSelectedCategories(options)}/${Object.keys(labels).length} 项`, tone: 'muted' },
    testId: 'cloud-row-content',
    onClick: openSyncContentSheet,
  });

  const backupRow = createSettingsNavRow({
    title: '加密备份',
    iconName: 'box',
    chip: { text: '读取中', tone: 'muted' },
    testId: 'cloud-row-backups',
    onClick: openBackupSheet,
  });

  const syncNavGroup = createSettingsNavGroup('同步与备份', 'cloud', [
    contentRow.element,
    backupRow.element,
  ]);

  async function fetchListing() {
    try {
      const data = await api<Listing>('/sync/list', {}, user.token);
      if (signal?.aborted) return;
      latestListing = data;
      listingError = '';
      const usedMb = (data.used / 1e6).toFixed(1);
      const limitMb = (data.limit / 1e6).toFixed(0);
      const pct = data.limit > 0 ? Math.min(100, Math.round((data.used / data.limit) * 100)) : 0;
      quotaText.textContent = `云端空间 ${usedMb} MB / ${limitMb} MB`;
      quotaPercentText.textContent = `${pct}%`;
      quotaFill.style.width = `${pct}%`;
      quotaFill.classList.toggle('is-warn', pct >= 85);
      backupRow.setStatus(
        data.items.length
          ? { text: `${data.items.length} 份备份`, tone: 'ok' }
          : { text: '暂无备份', tone: 'muted' },
      );
    } catch (error) {
      if (signal?.aborted) return;
      listingError = errorMessage(error);
      quotaText.textContent = listingError;
      quotaPercentText.textContent = '';
      backupRow.setStatus({ text: '查看备份', tone: 'muted' });
    }
    listingListeners.forEach(fn => fn());
  }

  function refreshState() {
    const last = localStorage.getItem('medbox.sync.at.' + user.id);
    const state = current?.id === user.id ? current : undefined;
    const text = state?.status ?? (last ? '上次同步 ' + last : '等待首次同步');
    const conflictCount = state?.conflicts.length ?? 0;
    statusLine.textContent = text;
    const badge = resolveBadge(text, conflictCount);
    badgeEl.className = `cloud-pill tone-${badge.tone}`;
    badgeEl.textContent = badge.text;
    manualBtn.disabled = state?.status === '正在同步…';

    conflictHost.replaceChildren();
    conflictHost.hidden = conflictCount === 0;
    if (conflictCount > 0) {
      conflictHost.append(
        el('div', { class: 'cloud-banner is-warn' }, [
          el('span', { text: `发现 ${conflictCount} 项数据在两台设备上同时修改，请逐项选择保留哪一端。` }),
        ]),
      );
      for (const entry of state?.conflicts ?? []) {
        const localDetails = summary(entry.local);
        const remoteDetails = summary(entry.remote);
        const card = el('div', { class: 'cloud-conflict-card' }, [
          el('p', { class: 'cloud-conflict-reason', text: entry.reason }),
          el('div', { class: 'cloud-conflict-grid' }, [
            el('div', { class: 'cloud-conflict-side' }, [
              el('div', { class: 'cloud-stack' }, [
                el('span', { class: 'cloud-conflict-side-label', text: '本机版本' }),
                el('p', { class: 'cloud-conflict-side-detail', text: localDetails }),
              ]),
              createButton({
                label: '保留本机',
                variant: 'secondary',
                onClick: () => confirmAction(
                  '保留本机',
                  '所选版本将覆盖云端这组记录：' + localDetails,
                  () => void run({ ...entry.version, keepLocal: true }, user),
                ),
              }),
            ]),
            el('div', { class: 'cloud-conflict-side' }, [
              el('div', { class: 'cloud-stack' }, [
                el('span', { class: 'cloud-conflict-side-label', text: '云端版本' }),
                el('p', { class: 'cloud-conflict-side-detail', text: remoteDetails }),
              ]),
              createButton({
                label: '保留云端',
                variant: 'secondary',
                onClick: () => confirmAction(
                  '保留云端',
                  '所选版本将覆盖本机这组记录：' + remoteDetails,
                  () => void run({ ...entry.version, keepLocal: false }, user),
                ),
              }),
            ]),
          ]),
        ]);
        conflictHost.append(card);
      }
    }

    if (state?.status.includes('备份') || state?.status.includes('已恢复')) {
      void fetchListing();
    }
  }

  window.addEventListener(statusEvent, refreshState, { signal });
  refreshState();
  void fetchListing();

  return { heroCard, conflictHost, syncNavGroup };
}

/** 兼容旧调用签名：直接在容器内挂载云端同步区块 */
export function renderCloudSync(root: HTMLElement, signal?: AbortSignal): void {
  void getSession().then(session => {
    if (signal?.aborted) return;
    if (!session) {
      root.append(el('p', { class: 'cloud-hint-text', text: '请先登录账号，再开启云端同步。' }));
      return;
    }
    const sections = createCloudSyncSections(session, signal);
    root.append(sections.heroCard, sections.conflictHost, sections.syncNavGroup);
  }).catch(() => root.append(el('p', { class: 'cloud-hint-text', text: '无法读取登录状态，请重新登录。' })));
}
