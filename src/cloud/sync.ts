import { getSession, type Session } from './auth';
import { api } from './api';
import { labels, type Doc, type Options } from './syncData';
import { backup, optionsFor, restore, synchronize, waitForWifi, type Conflict, type Listing, type Resolution } from './syncEngine';
import { el } from '../ui/components';
import { createButton } from '../ui/primitives/Button';
import { openBottomSheet } from '../ui/primitives/BottomSheet';
import { createSubpageSection } from '../pages/settings/components/subpagePrimitives';

const statusEvent = 'medbox:sync-status';
let current: { id: string; status: string; conflicts: Conflict[] } | undefined;
let pending = false;
let timer: ReturnType<typeof setTimeout> | undefined;
let started = false;
let failures = 0;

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
    if (!user || expected && expected.token !== user.token) return;
    const options = optionsFor(user);
    if (action === 'auto' && !options.auto) return;
    show(user, '正在同步…');
    if (typeof action === 'object' && 'restore' in action) {
      await restore(user, options, action.restore);
      show(user, '已恢复到本机', []);
      schedule();
      return;
    }
    if (action === 'backup') {
      const saved = await backup(user, options);
      show(user, saved ? '已备份' : '没有新增内容需要备份');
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

function summary(doc?: Doc) {
  if (!doc) return '已删除';
  if (doc.kind === 'medicine') {
    const med = doc.value.meds[0];
    if (!med || med.deleted) return '已删除';
    const timing = doc.value.rules.filter(r => !r.deleted && r.enabled).map(r => r.timeLocal).join('、');
    const stock = med.inventory ? '剩余 ' + med.inventory.remaining + med.inventory.unit : '';
    return [med.name, med.dosageText, med.amountPerDose, timing, stock,
      doc.value.logs.length + ' 条记录', new Date(med.updatedAt).toLocaleString()].filter(Boolean).join(' · ');
  }
  if (doc.kind === 'appearance') return { dark: '深色', light: '浅色', system: '跟随系统' }[doc.value.theme]
    + (doc.value.care ? ' · 关怀大字' : '');
  if (doc.kind === 'periods') return doc.value.timeLocal;
  if (doc.kind === 'profile') return doc.value.name || '头像';
  return labels[doc.kind];
}

function confirmAction(label: string, message: string, accept: () => void) {
  const sheet = openBottomSheet({
    label, content: [
      el('h2', { text: label }), el('p', { text: message }),
      createButton({ label, onClick: () => { sheet.close(); accept(); } }),
      createButton({ label: '取消', variant: 'text', onClick: () => sheet.close() }),
    ],
  });
}

export function renderCloudSync(root: HTMLElement, signal?: AbortSignal): void {
  void getSession().then(session => {
    if (signal?.aborted) return;
    if (!session) {
      root.append(el('p', { text: '请先登录账号，再开启同步。' }));
      return;
    }
    const user = session;
    const options = optionsFor(user);
    const status = el('p', { role: 'status' });
    const capacity = el('p', {});
    const history = el('div', {});
    const conflicts = el('div', {});
    const manual = createButton({ label: '立即同步', onClick: () => void run('manual', user) });
    const save = createButton({ label: '立即备份', variant: 'secondary', onClick: () => void run('backup', user) });
    function toggle(key: keyof Options, title: string) {
      const row = el('label', { class: 'settings-toggle-row' });
      const input = el('input', { type: 'checkbox', role: 'switch' }) as HTMLInputElement;
      input.checked = options[key];
      input.onchange = () => {
        options[key] = input.checked;
        localStorage.setItem('medbox.sync.options.' + user.id, JSON.stringify(options));
        schedule();
      };
      row.append(el('span', { text: title }), input);
      return row;
    }
    async function list() {
      try {
        const data = await api<Listing>('/sync/list', {}, user.token);
        if (signal?.aborted) return;
        capacity.textContent = '已用 ' + (data.used / 1e6).toFixed(1) + ' MB，共 ' + (data.limit / 1e6).toFixed(0) + ' MB';
        history.replaceChildren();
        if (!data.items.length) history.append(el('p', { text: '还没有备份' }));
        for (const item of data.items) {
          const time = new Date(item.time).toLocaleString();
          const row = el('div', { class: 'settings-toggle-row' });
          row.append(createButton({
            label: '恢复 ' + time, variant: 'text',
            onClick: () => confirmAction('恢复备份', '将先备份当前数据，再用 ' + time +
              ' 的记录替换已开启同步的对应药品和记录。', () => void run({ restore: item.id }, user)),
          }), createButton({
            label: '删除', variant: 'text', ariaLabel: '删除 ' + time + ' 的备份',
            onClick: () => confirmAction('删除备份', '删除 ' + time + ' 的备份后无法找回。', () => {
              void api('/sync/delete', { id: item.id }, user.token).then(list).catch(error => show(user, errorMessage(error)));
            }),
          }));
          history.append(row);
        }
      } catch (error) {
        capacity.textContent = errorMessage(error);
      }
    }
    function refresh() {
      const last = localStorage.getItem('medbox.sync.at.' + user.id);
      const state = current?.id === user.id ? current : undefined;
      status.textContent = state?.status ?? (last ? '上次同步 ' + last : '等待首次同步');
      save.disabled = manual.disabled = state?.status === '正在同步…';
      conflicts.replaceChildren();
      for (const entry of state?.conflicts ?? []) {
        const block = el('div', {});
        block.append(el('p', { text: entry.reason }));
        for (const keepLocal of [true, false]) {
          const title = keepLocal ? '保留本机' : '保留云端';
          const details = summary(keepLocal ? entry.local : entry.remote);
          block.append(el('p', { text: details }), createButton({
            label: title, variant: 'secondary',
            onClick: () => confirmAction(title, '所选版本会替换另一端的这组记录。' + details,
              () => void run({ ...entry.version, keepLocal }, user)),
          }));
        }
        conflicts.append(block);
      }
      if (state?.status.includes('备份') || state?.status.includes('已恢复')) void list();
    }
    root.append(
      createSubpageSection('云端同步', [status, capacity, manual, toggle('auto', '自动同步'), conflicts]),
      createSubpageSection('同步内容', [
        ...(Object.keys(labels) as (keyof typeof labels)[]).map(key => toggle(key, labels[key])),
        toggle('wifi', '仅在识别到 Wi-Fi 时上传照片'),
      ]),
      createSubpageSection('加密备份', [toggle('daily', '每天同步后备份一次'), save, history]),
    );
    window.addEventListener(statusEvent, refresh, { signal });
    refresh();
    void list();
  }).catch(() => root.append(el('p', { text: '无法读取登录状态，请重新登录。' })));
}
