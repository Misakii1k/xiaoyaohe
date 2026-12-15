import { getSession } from './auth';
import { Capacitor } from '@capacitor/core';
import { el, toast } from '../ui/components';
import { createButton } from '../ui/primitives/Button';
import { openBottomSheet } from '../ui/primitives/BottomSheet';
import { createSelectControl, createTimeControl } from '../ui/primitives/Pickers';
import { createSegmentedControl } from '../ui/primitives/SegmentedControl';
import { SLOTS, SLOT_LABEL } from '../db/schema';
import { createStepper } from '../ui/primitives/Stepper';
import { onDataChanged } from '../db/databaseEvents';
import { setOccurrenceAction } from '../db/local';
import { findLogForOccurrence, toLocalDate } from '../domain/medicationSchedule';
import { navigate } from '../router';
import {
  createSettingsNavGroup,
  createSettingsNavRow,
} from '../pages/settings/components/subpagePrimitives';
import {
  cardSchema,
  careReport,
  currentDay,
  decode,
  familyRequest,
  isQuiet,
  messageSchema,
  send,
  snapshot,
  type Card,
  type Member,
  type Post,
  type Session,
} from './familyData';

const paragraph = (text: string) => el('p', { class: 'cloud-hint-text', text });
const heading = (text: string) => el('h3', { class: 'cloud-sheet-group-title', text });
const target = (m: Member) => ({ family: m.family, recipient: m.uid });
const key = (me: Session) => 'medbox.family.' + me.id;
const identity = (peer: Member) => peer.scope;
const defaults = {
  from: '22:00',
  to: '08:00',
  delay: 30,
  low: true,
  expiry: true,
  late: true,
  taken: false,
  alerts: true,
  daily: false,
  weekly: false,
};
const people = async (me: Session) => (await familyRequest<{ members: Member[] }>(me, 'list')).members;

function settings(me: Session): typeof defaults {
  return { ...defaults, ...JSON.parse(localStorage.getItem(key(me) + '.settings') || '{}') };
}

type Shares = Record<string, { ids: string[]; publicKey: string; digest?: string; history?: boolean }>;
function shares(me: Session): Shares {
  return JSON.parse(localStorage.getItem(key(me) + '.shares') || '{}');
}

function action(
  label: string,
  run: () => Promise<void> | void,
  variant: 'primary' | 'secondary' | 'danger' | 'text' = 'secondary',
) {
  const button = createButton({
    label,
    variant,
    onClick: async () => {
      button.disabled = true;
      try {
        await run();
      } catch (error) {
        toast(error instanceof Error ? error.message : '请求失败，请重试');
      } finally {
        button.disabled = false;
      }
    },
  });
  button.style.flex = '0 0 auto';
  button.style.minBlockSize = 'var(--tap)';
  return button;
}

function panel() {
  return el('div', { class: 'cloud-sheet-body' });
}

function sheet(label: string) {
  const body = panel();
  const handle = openBottomSheet({ label, content: body });
  body.append(
    el('div', { class: 'cloud-sheet-head' }, [
      el('h2', { class: 'cloud-sheet-title', text: label }),
      createButton({ label: '关闭', variant: 'text', onClick: () => handle.close() }),
    ]),
  );
  return { body, close: handle.close };
}

function makeSwitchRow(label: string, checked: boolean, desc?: string) {
  const box = el('input', { type: 'checkbox', role: 'switch', checked }) as HTMLInputElement;
  const row = el('label', { class: 'cloud-sheet-row' }, [
    el('span', { class: 'cloud-sheet-row-copy' }, [
      el('span', { class: 'cloud-sheet-row-title', text: label }),
      ...(desc ? [el('span', { class: 'cloud-sheet-row-sub', text: desc })] : []),
    ]),
    box,
  ]);
  return { row, box };
}

function option(host: HTMLElement, label: string, checked: boolean) {
  const box = el('input', { type: 'checkbox', checked }) as HTMLInputElement;
  host.append(el('label', { class: 'cloud-checkbox-row' }, [box, el('span', { text: label })]));
  return box;
}

function preferences(me: Session, onSaved?: () => void) {
  const { body, close } = sheet('关怀通知');
  const config = settings(me);

  const alertsRow = makeSwitchRow('接收家庭消息提示', config.alerts, '关闭后不再提醒家人发来的消息');
  const from = createTimeControl({ value: config.from, ariaLabel: '免打扰开始' });
  const to = createTimeControl({ value: config.to, ariaLabel: '免打扰结束' });

  const lateRow = makeSwitchRow('超时未确认提醒', config.late);
  const delay = createStepper({
    value: config.delay,
    min: 5,
    max: 240,
    step: 5,
    unit: '分钟',
    ariaLabel: '超时多久提醒',
  });
  const lowRow = makeSwitchRow('库存不足提醒', config.low);
  const expiryRow = makeSwitchRow('30 天内到期或已过期提醒', config.expiry);
  const takenRow = makeSwitchRow('已服用通知', config.taken);
  const dailyRow = makeSwitchRow('每天汇总昨日打卡', config.daily);
  const weeklyRow = makeSwitchRow('每周一汇总过去七天打卡', config.weekly);

  body.append(
    el('div', { class: 'cloud-sheet-card' }, [alertsRow.row]),
    el('div', { class: 'cloud-card' }, [
      el('div', { class: 'cloud-field' }, [
        el('span', { class: 'cloud-field-label', text: '免打扰开始' }),
        from.root,
      ]),
      el('div', { class: 'cloud-field' }, [
        el('span', { class: 'cloud-field-label', text: '免打扰结束' }),
        to.root,
      ]),
    ]),
    heading('本机向已授权家人发送'),
    el('div', { class: 'cloud-sheet-card' }, [
      lateRow.row,
      lowRow.row,
      expiryRow.row,
      takenRow.row,
      dailyRow.row,
      weeklyRow.row,
    ]),
    el('div', { class: 'cloud-card' }, [
      el('div', { class: 'cloud-field' }, [
        el('span', { class: 'cloud-field-label', text: '超时多久后提醒家人' }),
        delay.root,
      ]),
    ]),
    action(
      '保存设置',
      () => {
        const minutes = Number(delay.input.value);
        if (!Number.isInteger(minutes) || minutes < 5 || minutes > 240) {
          throw new Error('请输入 5 到 240 分钟');
        }
        localStorage.setItem(
          key(me) + '.settings',
          JSON.stringify({
            alerts: alertsRow.box.checked,
            from: from.input.value,
            to: to.input.value,
            low: lowRow.box.checked,
            expiry: expiryRow.box.checked,
            late: lateRow.box.checked,
            taken: takenRow.box.checked,
            daily: dailyRow.box.checked,
            weekly: weeklyRow.box.checked,
            delay: minutes,
          }),
        );
        close();
        toast('关怀通知设置已保存');
        onSaved?.();
      },
      'primary',
    ),
  );
}

export async function joinInvitedFamily(code: string) {
  const me = await getSession();
  if (me) await familyRequest(me, 'join', { code: code.trim().replace(/^xyh-register:/, '') });
}

async function invite(me: Session, family: string) {
  const { invite } = await familyRequest<{ invite: string }>(me, 'invite', { family });
  const qr = await import('qrcode');
  const { body } = sheet('邀请家人');
  const image = el('img', { src: await qr.toDataURL('xyh-register:' + invite), alt: '家庭邀请码' });
  body.append(
    el('div', { class: 'cloud-qr-box' }, [image]),
    el('div', { class: 'cloud-recovery-card' }, [
      el('div', { class: 'cloud-recovery-code', text: invite }),
      action('复制家庭邀请码', async () => {
        await navigator.clipboard.writeText(invite);
        toast('已复制家庭邀请码');
      }),
    ]),
    paragraph('家人登录后，可在「家庭成员与药箱 → 加入家庭」扫码或粘贴此码加入。7 天内有效，重新生成会替换上一张邀请。'),
  );
}

async function scan(input: HTMLInputElement) {
  const { startScan } = await import('../features/scanner');
  const container = el('div', { id: 'family-scan-' + crypto.randomUUID(), class: 'lan-sync-reader' });
  let camera: Awaited<ReturnType<typeof startScan>> | undefined;
  let closed = false;
  const handle = openBottomSheet({
    label: '扫描家庭邀请',
    content: [
      el('div', { class: 'cloud-sheet-body' }, [
        el('div', { class: 'cloud-sheet-head' }, [
          el('h2', { class: 'cloud-sheet-title', text: '扫描家庭邀请' }),
          createButton({ label: '取消', variant: 'text', onClick: () => handle.close() }),
        ]),
        container,
      ]),
    ],
    onClose: () => {
      closed = true;
      void camera?.stop();
    },
  });
  try {
    camera = await startScan({
      containerId: container.id,
      onScan: ({ raw }) => {
        if (raw.startsWith('xyh-register:')) input.value = raw.slice('xyh-register:'.length);
        else toast('请扫描家庭邀请二维码');
        handle.close();
      },
    });
    if (closed) await camera.stop();
  } catch (error) {
    handle.close();
    throw error;
  }
}

let pending = Promise.resolve();
function publish(me: Session, peer: Member, ids: string[], history: boolean, auto = false) {
  const next = pending.then(() => updateShare(me, peer, ids, history, auto));
  pending = next.catch(() => {});
  return next;
}

async function updateShare(me: Session, peer: Member, ids: string[], history: boolean, auto: boolean) {
  const owner = localStorage.getItem('medbox.sync.owner');
  if ((await getSession())?.id !== me.id || (owner && owner !== me.id)) throw new Error('请切回药箱关联账号');
  const id = identity(peer);
  const data = await snapshot(ids, history);
  const bytes = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(JSON.stringify(data)));
  const digest = Array.from(new Uint8Array(bytes)).join('.');
  const current = shares(me)[id];
  if (
    auto &&
    (!current ||
      current.publicKey !== peer.publicKey ||
      Boolean(current.history) !== history ||
      JSON.stringify(current.ids) !== JSON.stringify(ids))
  )
    return;
  if (ids.length) {
    if (!auto || current?.digest !== digest) await send(me, peer, 'share', data);
  } else await familyRequest(me, 'unshare', target(peer));
  const latest = shares(me);
  if (ids.length) latest[id] = { ids, publicKey: peer.publicKey, digest, history };
  else delete latest[id];
  localStorage.setItem(key(me) + '.shares', JSON.stringify(latest));
  if (!auto || !ids.length) return;
  const config = settings(me);
  const notices: string[] = [];
  const now = Date.now();
  for (const med of data.meds) {
    if (config.low && med.low) notices.push('库存不足');
    if (config.expiry && med.expiry && Date.parse(med.expiry) <= now + 30 * 86400000)
      notices.push('即将到期或已过期');
    for (const item of med.items) {
      if (config.late && item.state === 'pending' && item.due + config.delay * 60000 <= now)
        notices.push(item.time + ' 用药尚未确认');
      if (config.taken && item.state === 'taken') notices.push(item.time + ' 已服');
    }
  }
  const mark = key(me) + '.care.' + id;
  const previous: string[] = JSON.parse(localStorage.getItem(mark) || '[]');
  const nowLocal = new Date();
  if (history && nowLocal.getHours() >= 8) {
    const reports: (1 | 7)[] = [];
    if (config.daily) reports.push(1);
    if (config.weekly && nowLocal.getDay() === 1) reports.push(7);
    for (const days of reports) {
      const last = mark + '.report.' + days;
      if (localStorage.getItem(last) === data.day) continue;
      await send(me, peer, 'reply', { text: await careReport(ids, days) });
      localStorage.setItem(last, data.day);
    }
  }
  const fresh = [...new Set(notices)].filter((note) => !previous.includes(data.day + note));
  if (fresh.length) {
    await send(me, peer, 'reply', { text: fresh.join('、').slice(0, 290) + '，请查看药箱' });
    localStorage.setItem(
      mark,
      JSON.stringify([...previous.filter((n) => n.startsWith(data.day)), ...fresh.map((n) => data.day + n)]),
    );
  }
}

async function choose(me: Session, peer: Member) {
  const { meds } = await currentDay();
  const { body, close } = sheet('分享给 ' + peer.username);
  const saved = shares(me)[identity(peer)];
  body.append(
    paragraph('本机在线运行时更新所选药品的名称、剂量、库存、有效期和今日打卡。清空选择后保存可撤回。'),
  );
  const choices = meds.map((m) => ({
    id: m.id,
    box: option(body, m.name, saved?.ids.includes(m.id) ?? false),
  }));
  if (!meds.length) body.append(el('div', { class: 'cloud-empty-state', text: '本机暂无药品' }));
  const history = option(
    body,
    '允许查看所选药品过去 7 天的打卡记录，包括已开启的日报或周报',
    saved?.history === true,
  );
  body.append(
    action(
      '保存分享',
      async () => {
        await publish(
          me,
          peer,
          choices.filter((c) => c.box.checked).map((c) => c.id),
          history.checked,
        );
        close();
        toast('分享设置已更新');
      },
      'primary',
    ),
  );
}

function view(me: Session, initial: Member, members: Member[]) {
  const { body } = sheet('切换家庭药箱');
  const peers = members.filter((m) => m.uid !== me.id);
  const selection = createSelectControl({
    options: peers.map((m) => ({ value: m.scope, label: m.name + ' · ' + m.username + ' 的药箱' })),
    value: initial.scope,
    ariaLabel: '当前查看的家庭成员',
  });
  const host = panel();
  body.append(selection.root, host);
  let request = 0;
  async function load() {
    const turn = ++request;
    const peer = peers.find((m) => m.scope === selection.input.value);
    const mine = members.find((m) => m.family === peer?.family && m.uid === me.id);
    if (!peer || !mine) return;
    host.replaceChildren(el('div', { class: 'cloud-empty-state', text: '正在读取 ' + peer.username + ' 的药箱…' }));
    try {
      const { post } = await familyRequest<{ post: Post | null }>(me, 'view', target(peer));
      const data = post && cardSchema.parse(await decode(me, peer, post));
      if (turn !== request || !host.isConnected) return;
      host.replaceChildren();
      if (data?.meds.length && post) {
        host.append(paragraph('更新于 ' + new Date(post.created * 1000).toLocaleString()));
        renderSharedTabs(host, me, peer, mine, data);
      } else host.append(el('div', { class: 'cloud-empty-state', text: '对方暂未分享药品' }));
      if (mine.rights & 1)
        host.append(
          action('提醒 ' + peer.username + ' 查看用药安排', async () => {
            await send(me, peer, 'nudge', { text: '请查看今天的用药安排' });
            toast('已发送');
          }, 'primary'),
        );
    } catch {
      if (turn !== request) return;
      host.replaceChildren(el('div', { class: 'cloud-empty-state', text: '暂时无法读取，请检查网络或联系对方重新分享。' }));
    }
    host.append(
      el('div', { class: 'cloud-action-row' }, [
        action('分享给 ' + peer.username, () => choose(me, peer)),
        action('刷新药箱', load),
      ]),
    );
  }
  selection.input.addEventListener('change', () => void load());
  return load();
}

function renderSharedTabs(host: HTMLElement, me: Session, peer: Member, mine: Member, data: Card) {
  const names = ['今日', '药品', '分药', '库存', '历史'];
  const content = panel();
  const items = data.meds
    .flatMap((med) => med.items.map((item) => ({ ...item, name: med.name, dose: item.dose || med.dose })))
    .sort((a, b) => a.due - b.due);
  const state = (status: string) =>
    status === 'taken' ? '已服' : status === 'skipped' ? '已跳过' : '未确认';
  const render = (tab: string) => {
    content.replaceChildren();
    if (tab === '历史') {
      if (!data.meds.some((med) => med.history)) {
        content.append(el('div', { class: 'cloud-empty-state', text: '对方未授权查看历史记录' }));
        return;
      }
      const logs = data.meds
        .flatMap((med) => (med.history ?? []).map((log) => ({ ...log, name: med.name })))
        .sort((a, b) => b.due - a.due);
      content.append(paragraph('截至 ' + data.day + ' 前 7 天'));
      if (!logs.length) content.append(el('div', { class: 'cloud-empty-state', text: '暂无打卡记录' }));
      for (const log of logs)
        content.append(
          el('div', { class: 'cloud-msg-card' }, [
            el('div', { class: 'cloud-msg-head' }, [
              el('span', { class: 'cloud-msg-sender', text: log.name }),
              el('span', { class: 'cloud-pill tone-muted', text: state(log.state) }),
            ]),
            el('span', { class: 'cloud-msg-time', text: new Date(log.due).toLocaleString() }),
          ]),
        );
      return;
    }
    if (tab === '药品' || tab === '库存') {
      const card = el('div', { class: 'cloud-sheet-card' });
      for (const med of data.meds) {
        const sub = tab === '库存'
          ? [
              med.stock ? '剩余 ' + med.stock : '未记录库存',
              med.low ? '库存不足' : '',
              med.expiry ? '有效期 ' + med.expiry : '',
            ].filter(Boolean).join(' · ')
          : [med.dose, med.items.map((i) => i.time).join('、')].filter(Boolean).join(' · ') || '未设置剂量和时段';
        card.append(
          el('div', { class: 'cloud-sheet-row' }, [
            el('span', { class: 'cloud-sheet-row-copy' }, [
              el('span', { class: 'cloud-sheet-row-title', text: med.name }),
              el('span', { class: 'cloud-sheet-row-sub', text: sub }),
            ]),
          ]),
        );
      }
      content.append(card);
      return;
    }
    if (data.day !== toLocalDate(new Date())) {
      content.append(el('div', { class: 'cloud-empty-state', text: '对方最后同步于 ' + data.day + '，尚未收到今天的安排' }));
      return;
    }
    if (!items.length) {
      content.append(el('div', { class: 'cloud-empty-state', text: '今天没有已分享的用药安排' }));
      return;
    }
    if (tab === '分药') {
      for (const slot of [...SLOTS, undefined]) {
        const group = items.filter((item) => item.slot === slot);
        if (!group.length) continue;
        content.append(heading(slot ? SLOT_LABEL[slot] : '其他时段'));
        const card = el('div', { class: 'cloud-sheet-card' });
        for (const item of group) {
          card.append(
            el('div', { class: 'cloud-sheet-row' }, [
              el('span', { class: 'cloud-sheet-row-copy' }, [
                el('span', { class: 'cloud-sheet-row-title', text: item.name }),
                el('span', { class: 'cloud-sheet-row-sub', text: [item.time, item.dose].filter(Boolean).join(' · ') }),
              ]),
            ]),
          );
        }
        content.append(card);
      }
      return;
    }
    for (const item of items) {
      const card = el('div', { class: 'cloud-msg-card' }, [
        el('div', { class: 'cloud-msg-head' }, [
          el('span', { class: 'cloud-msg-sender', text: item.time + ' · ' + item.name }),
          el('span', {
            class: item.state === 'taken' ? 'cloud-pill tone-ok' : 'cloud-pill tone-muted',
            text: state(item.state),
          }),
        ]),
        ...(item.dose ? [el('span', { class: 'cloud-msg-time', text: item.dose })] : []),
      ]);
      if (item.state === 'pending' && mine.rights & 2) {
        card.append(
          action('代打卡，发送给本人确认', async () => {
            await send(me, peer, 'taken', {
              text: item.name + ' ' + item.time + ' 已服用，请核实',
              occurrence: item.id,
            });
            toast('已请本人确认');
          }),
        );
      }
      content.append(card);
    }
  };
  const tabs = createSegmentedControl(
    '药箱分类',
    names.map((value) => ({ label: value, value })),
    '今日',
    render,
  );
  const scroller = el('div', {}, [tabs]);
  scroller.style.cssText = 'overflow-x:auto;white-space:nowrap;min-width:0';
  host.append(scroller, content);
  render('今日');
}

async function inbox(me: Session, members?: Member[]) {
  const [resolvedMembers, { posts }] = await Promise.all([
    members ? Promise.resolve(members) : people(me),
    familyRequest<{ posts: Post[] }>(me, 'inbox'),
  ]);
  const { body } = sheet('家庭消息');
  if (!posts.length) {
    body.append(el('div', { class: 'cloud-empty-state', text: '暂无家庭消息' }));
    return;
  }
  for (const post of posts) {
    const peer = resolvedMembers.find((m) => m.family === post.family && m.uid === post.sender);
    if (!peer) continue;
    const card = el('div', { class: 'cloud-msg-card' }, [
      el('div', { class: 'cloud-msg-head' }, [
        el('span', { class: 'cloud-msg-sender', text: peer.username + ' · ' + peer.name }),
        el('span', { class: 'cloud-msg-time', text: new Date(post.created * 1000).toLocaleString() }),
      ]),
    ]);
    try {
      const message = messageSchema.parse(await decode(me, peer, post));
      card.append(el('p', { class: 'cloud-msg-text', text: message.text }));
      if (post.kind === 'taken' && message.occurrence && peer.rights & 2) {
        const { meds, occurrences, logs } = await currentDay();
        const item = occurrences.find((o) => o.id === message.occurrence);
        const med = meds.find((m) => m.id === item?.medId);
        if (
          item &&
          med &&
          !findLogForOccurrence(item, logs) &&
          shares(me)[identity(peer)]?.ids.includes(item.medId)
        ) {
          card.append(
            action(
              '确认本人已服 ' + med.name + ' ' + item.timeLocal,
              async () => {
                const fresh = await currentDay();
                if (findLogForOccurrence(item, fresh.logs)) throw new Error('该记录已处理');
                await setOccurrenceAction(item, 'taken');
                toast('已打卡');
              },
              'primary',
            ),
          );
        }
      }
      if (post.kind !== 'reply') {
        card.append(
          action('回复收到', async () => {
            await send(me, peer, 'reply', { text: '收到' });
            toast('已回复');
          }),
        );
      }
    } catch {
      card.append(paragraph('消息无法解密或已过期'));
    }
    body.append(card);
  }
}

function confirmRemoval(
  me: Session,
  peer: Member,
  owner: boolean,
  refresh: () => Promise<void>,
  done?: () => void,
) {
  const { body, close } = sheet(owner ? '确认解散 ' + peer.name : '确认移除 ' + peer.username);
  body.append(
    paragraph('相关家庭消息和药箱分享将被一并删除，此操作无法撤销。'),
    action(
      '确认删除',
      async () => {
        await familyRequest(me, owner ? 'dissolve' : 'remove', target(peer));
        close();
        done?.();
        toast(owner ? '家庭已解散' : '已移除成员');
        await refresh();
      },
      'danger',
    ),
  );
}

function openCreateFamilySheet(me: Session, onUpdated: () => Promise<void>) {
  const { body, close } = sheet('创建家庭');
  const nameInput = el('input', {
    class: 'cloud-input',
    placeholder: '例如：爸妈家、我的小家（1～24 字）',
    maxLength: 24,
    'aria-label': '家庭名称',
  }) as HTMLInputElement;
  body.append(
    el('div', { class: 'cloud-field' }, [
      el('label', { class: 'cloud-field-label', text: '家庭名称' }),
      nameInput,
    ]),
    paragraph('创建后可生成家庭邀请码，邀请家人加入并按需互相查看药箱。'),
    action(
      '创建',
      async () => {
        const trimmed = nameInput.value.trim();
        if (!trimmed) throw new Error('请输入家庭名称');
        await familyRequest(me, 'create', { name: trimmed });
        close();
        toast('家庭已创建');
        await onUpdated();
      },
      'primary',
    ),
  );
}

function openJoinFamilySheet(me: Session, onUpdated: () => Promise<void>) {
  const { body, close } = sheet('加入家庭');
  const codeInput = el('input', {
    class: 'cloud-input',
    placeholder: '粘贴家人发来的家庭邀请码',
    maxLength: 100,
    'aria-label': '家庭邀请码',
  }) as HTMLInputElement;
  body.append(
    el('div', { class: 'cloud-field' }, [
      el('label', { class: 'cloud-field-label', text: '家庭邀请码' }),
      codeInput,
    ]),
    paragraph('家庭邀请码由家庭成员在「邀请家人」中生成，7 天内有效。'),
    action('扫码填写', () => scan(codeInput)),
    action(
      '加入',
      async () => {
        if (!codeInput.value.trim()) throw new Error('请输入或扫描家庭邀请码');
        await familyRequest(me, 'join', { code: codeInput.value.trim().replace(/^xyh-register:/, '') });
        close();
        toast('已加入家庭');
        await onUpdated();
      },
      'primary',
    ),
  );
}

function openManageFamiliesSheet(me: Session, onSummaryChange?: (members: Member[]) => void) {
  const { body } = sheet('家庭成员与药箱');
  const listHost = el('div', { class: 'cloud-stack' }, [
    el('div', { class: 'cloud-empty-state', text: '正在加载家庭信息…' }),
  ]);

  const reload = async () => {
    try {
      const members = await people(me);
      onSummaryChange?.(members);
      listHost.replaceChildren();
      const myFamilies = members.filter((m) => m.uid === me.id);
      if (!myFamilies.length) {
        listHost.append(
          el('div', {
            class: 'cloud-empty-state',
            text: '还没有加入家庭。点下方按钮创建新家庭，或用家人的家庭邀请码加入。',
          }),
        );
      }
      for (const mine of myFamilies) {
        const isOwner = mine.owner === me.id;
        const peers = members.filter((m) => m.family === mine.family && m.uid !== me.id);
        const card = el('div', { class: 'cloud-family-card' }, [
          el('div', { class: 'cloud-family-card-head' }, [
            el('span', { class: 'cloud-family-card-name', text: mine.name }),
            el('span', { class: isOwner ? 'cloud-pill tone-ok' : 'cloud-pill tone-muted', text: isOwner ? '创建者' : '成员' }),
          ]),
        ]);

        if (!peers.length) {
          card.append(paragraph('还没有其他成员，可点下方「邀请家人」生成家庭邀请码。'));
        }
        for (const peer of peers) {
          const openBtn = action(peer.username + ' 的药箱', () => view(me, peer, members));
          openBtn.classList.add('cloud-family-member-main');
          const rowNodes: HTMLElement[] = [openBtn];
          if (isOwner) {
            rowNodes.push(
              action(
                '权限',
                () => {
                  const { body: permBody, close: closePerm } = sheet('管理 ' + peer.username + ' 的权限');
                  const nudge = makeSwitchRow('发送用药提醒', Boolean(peer.rights & 1));
                  const take = makeSwitchRow('发起代打卡（需本人确认）', Boolean(peer.rights & 2));
                  const inv = makeSwitchRow('邀请新成员', Boolean(peer.rights & 4));
                  permBody.append(
                    el('div', { class: 'cloud-sheet-card' }, [nudge.row, take.row, inv.row]),
                    action(
                      '保存权限',
                      async () => {
                        const rights =
                          Number(nudge.box.checked) + 2 * Number(take.box.checked) + 4 * Number(inv.box.checked);
                        await familyRequest(me, 'grant', { ...target(peer), rights });
                        closePerm();
                        toast('成员权限已更新');
                        await reload();
                      },
                      'primary',
                    ),
                    action(
                      '移除 ' + peer.username,
                      () => confirmRemoval(me, peer, false, reload, closePerm),
                      'danger',
                    ),
                  );
                },
                'text',
              ),
            );
          }
          card.append(el('div', { class: 'cloud-family-member-row' }, rowNodes));
        }

        const footerButtons: HTMLElement[] = [];
        if (mine.rights & 4) {
          footerButtons.push(action('邀请家人', () => invite(me, mine.family), 'secondary'));
        }
        footerButtons.push(
          action(isOwner ? '解散家庭' : '退出家庭', () => confirmRemoval(me, mine, isOwner, reload), 'text'),
        );
        card.append(el('div', { class: 'cloud-action-row' }, footerButtons));
        listHost.append(card);
      }
    } catch (error) {
      listHost.replaceChildren(
        el('div', {
          class: 'cloud-empty-state',
          text: error instanceof Error ? error.message : '家庭信息暂时无法加载，请联网重试。',
        }),
      );
    }
  };

  body.append(
    listHost,
    el('div', { class: 'cloud-action-row' }, [
      action('创建家庭', () => openCreateFamilySheet(me, reload), 'primary'),
      action('加入家庭', () => openJoinFamilySheet(me, reload), 'secondary'),
    ]),
  );

  void reload();
}

export function createCloudFamilySection(me: Session, signal?: AbortSignal): HTMLElement {
  const membersRow = createSettingsNavRow({
    title: '家庭成员与药箱',
    iconName: 'user',
    chip: { text: '加载中', tone: 'muted' },
    testId: 'cloud-row-family-members',
    onClick: () => openManageFamiliesSheet(me, updateSummary),
  });

  const inboxRow = createSettingsNavRow({
    title: '家庭消息',
    iconName: 'bell',
    chip: { text: '查看', tone: 'muted' },
    testId: 'cloud-row-family-inbox',
    onClick: () => void inbox(me).catch(err => toast(err instanceof Error ? err.message : '无法加载消息')),
  });

  const computeCareChip = () => (settings(me).alerts
    ? { text: '已开启', tone: 'ok' as const }
    : { text: '已关闭', tone: 'muted' as const });

  const careRow = createSettingsNavRow({
    title: '关怀通知',
    iconName: 'bell-ring',
    chip: computeCareChip(),
    testId: 'cloud-row-family-care',
    onClick: () => preferences(me, () => careRow.setStatus(computeCareChip())),
  });

  function updateSummary(members: Member[]) {
    if (signal?.aborted) return;
    const familiesCount = members.filter((m) => m.uid === me.id).length;
    const peersCount = members.filter((m) => m.uid !== me.id).length;
    if (!familiesCount) {
      membersRow.setStatus({ text: '未加入', tone: 'muted' });
    } else if (peersCount > 0) {
      membersRow.setStatus({ text: `${familiesCount} 个家庭 · ${peersCount} 位成员`, tone: 'ok' });
    } else {
      membersRow.setStatus({ text: `${familiesCount} 个家庭`, tone: 'info' });
    }
  }

  void people(me)
    .then(updateSummary)
    .catch(() => {
      if (!signal?.aborted) membersRow.setStatus({ text: '离线', tone: 'muted' });
    });

  return createSettingsNavGroup('家庭与成员', 'home', [
    membersRow.element,
    inboxRow.element,
    careRow.element,
  ]);
}

/** 兼容导出：直接渲染家庭导航组 */
export async function renderFamilyPanel(host: HTMLElement) {
  const me = await getSession();
  if (!me) {
    host.replaceChildren(paragraph('登录后可创建家庭并邀请家人'));
    return;
  }
  host.replaceChildren(createCloudFamilySection(me));
}

export function openFamilySwitcher() {
  const { body, close } = sheet('家庭药箱');
  const host = el('div', { class: 'cloud-stack' }, [
    el('div', { class: 'cloud-empty-state', text: '正在加载家庭药箱…' }),
  ]);
  body.append(host);

  void (async () => {
    const me = await getSession();
    if (!me) {
      host.replaceChildren(
        el('div', { class: 'cloud-empty-state', text: '登录后可创建家庭、查看家人分享的药箱和关怀提醒。' }),
        createButton({
          label: '前往账号与云端同步',
          variant: 'primary',
          onClick: () => {
            close();
            navigate('/settings/cloud');
          },
        }),
      );
      return;
    }
    try {
      const members = await people(me);
      const myFamilies = members.filter((m) => m.uid === me.id);
      const nodes: HTMLElement[] = [
        createButton({ label: '我的药箱（当前）', variant: 'primary', onClick: () => close() }),
      ];

      let peerTotal = 0;
      for (const mine of myFamilies) {
        const peers = members.filter((m) => m.family === mine.family && m.uid !== me.id);
        if (!peers.length) continue;
        peerTotal += peers.length;
        const card = el('div', { class: 'cloud-family-card' }, [
          el('div', { class: 'cloud-family-card-head' }, [
            el('span', { class: 'cloud-family-card-name', text: mine.name }),
          ]),
        ]);
        for (const peer of peers) {
          card.append(
            action(peer.username + ' 的药箱', () => view(me, peer, members), 'secondary'),
          );
        }
        nodes.push(card);
      }

      if (!peerTotal) {
        nodes.push(
          el('div', {
            class: 'cloud-empty-state',
            text: myFamilies.length
              ? '家庭里还没有其他成员，点下方「管理家庭与邀请」生成家庭邀请码。'
              : '还没有加入家庭，点下方「管理家庭与邀请」创建或加入家庭。',
          }),
        );
      }

      nodes.push(
        el('div', { class: 'cloud-action-row' }, [
          action('家庭消息', () => inbox(me, members), 'secondary'),
          action('管理家庭与邀请', () => openManageFamiliesSheet(me), 'secondary'),
        ]),
      );
      host.replaceChildren(...nodes);
    } catch {
      host.replaceChildren(
        el('div', { class: 'cloud-empty-state', text: '家庭信息暂时无法加载，请联网重试。' }),
        createButton({
          label: '管理家庭与账号',
          variant: 'secondary',
          onClick: () => {
            close();
            navigate('/settings/cloud');
          },
        }),
      );
    }
  })();
}

async function updateFamily() {
  const me = await getSession();
  if (!me || !navigator.onLine) return;
  const map = shares(me);
  if (!Object.keys(map).length) return;
  const members = await people(me);
  for (const peer of members) {
    const saved = map[identity(peer)];
    if (saved) await publish(me, peer, saved.ids, Boolean(saved.history), true);
  }
}

async function alertFamily() {
  const me = await getSession();
  if (!me) return;
  const config = settings(me);
  if (!config.alerts || isQuiet(new Date().toTimeString().slice(0, 5), config.from, config.to)) return;
  const title = '家庭关怀';
  const body = '家人有新动态，打开小药盒查看';
  if (document.visibilityState === 'visible') {
    toast(body);
    return;
  }
  if (Capacitor.isNativePlatform()) {
    const { LocalNotifications } = await import('@capacitor/local-notifications');
    if ((await LocalNotifications.checkPermissions()).display !== 'granted') return;
    const channelId = 'family-quiet-v1';
    await LocalNotifications.createChannel({ id: channelId, name: title, importance: 2, vibration: false });
    await LocalNotifications.schedule({
      notifications: [{ id: 1997000041, title, body, channelId, silent: true }],
    });
  } else if ('Notification' in window && Notification.permission === 'granted') {
    new Notification(title, { body, silent: true, tag: 'family', requireInteraction: false });
  }
}

let started = false;
export function startFamily() {
  if (started) return;
  started = true;
  let timer = 0;
  const refresh = () => {
    clearTimeout(timer);
    timer = window.setTimeout(() => void updateFamily().catch(() => {}), 3000);
  };
  onDataChanged(refresh);
  window.addEventListener('online', refresh);
  window.addEventListener('medbox:cloud-change', (event) => {
    if ((event as CustomEvent).detail === 'family') void alertFamily().catch(() => {});
  });
  window.setInterval(refresh, 5 * 60000);
  refresh();
}
