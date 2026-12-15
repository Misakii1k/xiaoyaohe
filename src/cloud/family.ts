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

const paragraph = (text: string) => el('p', { text });
const heading = (text: string) => el('h3', { text });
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
  const body = el('div');
  body.style.cssText = 'display:grid;gap:12px;min-width:0;overflow-wrap:anywhere';
  return body;
}

function sheet(label: string) {
  const body = panel();
  const handle = openBottomSheet({ label, content: body });
  body.append(heading(label), action('关闭', handle.close, 'text'));
  return { body, close: handle.close };
}

function option(host: HTMLElement, label: string, checked: boolean) {
  const box = el('input', { type: 'checkbox', checked });
  host.append(el('label', {}, [box, ' ' + label]));
  return box;
}

function preferences(me: Session) {
  const { body, close } = sheet('关怀通知');
  const config = settings(me);
  const alerts = option(body, '接收家庭消息提示', config.alerts);
  const from = createTimeControl({ value: config.from, ariaLabel: '免打扰开始' });
  const to = createTimeControl({ value: config.to, ariaLabel: '免打扰结束' });
  body.append('免打扰开始', from.root, '免打扰结束', to.root, heading('本机向已授权家人发送'));
  const late = option(body, '超时未确认', config.late);
  const delay = createStepper({
    value: config.delay,
    min: 5,
    max: 240,
    step: 5,
    unit: '分钟',
    ariaLabel: '超时多久提醒',
  });
  body.append(delay.root);
  const low = option(body, '库存不足', config.low);
  const expiry = option(body, '30 天内到期或已过期', config.expiry);
  const taken = option(body, '已服用', config.taken);
  const daily = option(body, '每天汇总昨日打卡', config.daily);
  const weekly = option(body, '每周一汇总过去七天打卡', config.weekly);
  body.append(
    action(
      '保存',
      () => {
        const minutes = Number(delay.input.value);
        if (!Number.isInteger(minutes) || minutes < 5 || minutes > 240)
          throw new Error('请输入 5 到 240 分钟');
        localStorage.setItem(
          key(me) + '.settings',
          JSON.stringify({
            alerts: alerts.checked,
            from: from.input.value,
            to: to.input.value,
            low: low.checked,
            expiry: expiry.checked,
            late: late.checked,
            taken: taken.checked,
            daily: daily.checked,
            weekly: weekly.checked,
            delay: minutes,
          }),
        );
        close();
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
  image.style.maxWidth = '100%';
  body.append(
    image,
    paragraph(invite),
    paragraph('7 天内可注册或加入一次。重新生成会使上一张邀请失效。'),
    action('复制邀请码', async () => {
      await navigator.clipboard.writeText(invite);
      toast('已复制');
    }),
  );
}

async function scan(input: HTMLInputElement) {
  const { startScan } = await import('../features/scanner');
  const container = el('div', { id: 'family-scan-' + crypto.randomUUID() });
  let camera: Awaited<ReturnType<typeof startScan>> | undefined;
  let closed = false;
  const handle = openBottomSheet({
    label: '扫描家庭邀请',
    content: [container, action('取消', () => handle.close())],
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
  if (!meds.length) body.append('本机暂无药品');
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
    host.replaceChildren('正在读取 ' + peer.username + ' 的药箱…');
    try {
      const { post } = await familyRequest<{ post: Post | null }>(me, 'view', target(peer));
      const data = post && cardSchema.parse(await decode(me, peer, post));
      if (turn !== request || !host.isConnected) return;
      host.replaceChildren();
      if (data?.meds.length && post) {
        host.append(paragraph('更新于 ' + new Date(post.created * 1000).toLocaleString()));
        renderSharedTabs(host, me, peer, mine, data);
      } else host.append('对方暂未分享药品');
      if (mine.rights & 1)
        host.append(
          action('提醒 ' + peer.username + ' 查看用药安排', async () => {
            await send(me, peer, 'nudge', { text: '请查看今天的用药安排' });
            toast('已发送');
          }),
        );
    } catch {
      if (turn !== request) return;
      host.replaceChildren('暂时无法读取，请检查网络或联系对方重新分享。');
    }
    host.append(
      action('选择我分享给 ' + peer.username + ' 的药品', () => choose(me, peer)),
      action('刷新药箱', load, 'text'),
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
        content.append('对方未授权查看历史记录');
        return;
      }
      const logs = data.meds
        .flatMap((med) => (med.history ?? []).map((log) => ({ ...log, name: med.name })))
        .sort((a, b) => b.due - a.due);
      content.append('截至 ' + data.day + ' 前 7 天');
      if (!logs.length) content.append('暂无打卡记录');
      for (const log of logs)
        content.append(
          paragraph(new Date(log.due).toLocaleString() + ' · ' + log.name + ' · ' + state(log.state)),
        );
      return;
    }
    if (tab === '药品' || tab === '库存') {
      for (const med of data.meds) {
        content.append(heading(med.name));
        if (tab === '库存')
          content.append(
            [
              med.stock ? '剩余 ' + med.stock : '未记录库存',
              med.low ? '库存不足' : '',
              med.expiry ? '有效期 ' + med.expiry : '',
            ]
              .filter(Boolean)
              .join(' · '),
          );
        else
          content.append(
            [med.dose, med.items.map((i) => i.time).join('、')].filter(Boolean).join(' · ') ||
              '未设置剂量和时段',
          );
      }
      return;
    }
    if (data.day !== toLocalDate(new Date())) {
      content.append('对方最后同步于 ' + data.day + '，尚未收到今天的安排');
      return;
    }
    if (!items.length) {
      content.append('今天没有已分享的用药安排');
      return;
    }
    if (tab === '分药') {
      for (const slot of [...SLOTS, undefined]) {
        const group = items.filter((item) => item.slot === slot);
        if (!group.length) continue;
        content.append(heading(slot ? SLOT_LABEL[slot] : '其他时段'));
        for (const item of group)
          content.append(paragraph([item.time, item.name, item.dose].filter(Boolean).join(' · ')));
      }
      return;
    }
    for (const item of items) {
      content.append(
        heading(item.time + ' · ' + item.name),
        [item.dose, state(item.state)].filter(Boolean).join(' · '),
      );
      if (item.state === 'pending' && mine.rights & 2)
        content.append(
          action('代打卡，发送给本人确认', async () => {
            await send(me, peer, 'taken', {
              text: item.name + ' ' + item.time + ' 已服用，请核实',
              occurrence: item.id,
            });
            toast('已请本人确认');
          }),
        );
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

async function inbox(me: Session, members: Member[]) {
  const { posts } = await familyRequest<{ posts: Post[] }>(me, 'inbox');
  const { body } = sheet('家庭消息');
  if (!posts.length) body.append('暂无消息');
  for (const post of posts) {
    const peer = members.find((m) => m.family === post.family && m.uid === post.sender);
    if (!peer) continue;
    body.append(heading(peer.username + ' · ' + peer.name), new Date(post.created * 1000).toLocaleString());
    try {
      const message = messageSchema.parse(await decode(me, peer, post));
      body.append(paragraph(message.text));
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
          body.append(
            action('确认本人已服 ' + med.name + ' ' + item.timeLocal, async () => {
              const fresh = await currentDay();
              if (findLogForOccurrence(item, fresh.logs)) throw new Error('该记录已处理');
              await setOccurrenceAction(item, 'taken');
              toast('已打卡');
            }),
          );
        }
      }
      if (post.kind !== 'reply')
        body.append(
          action('回复收到', async () => {
            await send(me, peer, 'reply', { text: '收到' });
            toast('已回复');
          }),
        );
    } catch {
      body.append('消息无法解密或已过期');
    }
  }
}

export async function renderFamilyPanel(host: HTMLElement) {
  const me = await getSession();
  if (!me) {
    host.replaceChildren(paragraph('登录后可邀请家人'));
    return;
  }
  const members = await people(me);
  const body = panel();
  const refresh = () => renderFamilyPanel(host);
  body.append(
    action('消息中心', () => inbox(me, members)),
    action('关怀通知设置', () => preferences(me)),
  );
  for (const mine of members.filter((m) => m.uid === me.id)) {
    body.append(heading(mine.name));
    for (const peer of members.filter((m) => m.family === mine.family && m.uid !== me.id)) {
      body.append(action(peer.username + ' 的药箱', () => view(me, peer, members)));
      if (mine.owner === me.id)
        body.append(
          action(
            '管理 ' + peer.username + ' 的权限',
            () => {
              const { body, close } = sheet('成员权限');
              const nudge = option(body, '发送提醒', Boolean(peer.rights & 1));
              const take = option(body, '发起代打卡', Boolean(peer.rights & 2));
              const invite = option(body, '邀请新成员', Boolean(peer.rights & 4));
              body.append(
                action(
                  '保存',
                  async () => {
                    const rights =
                      Number(nudge.checked) + 2 * Number(take.checked) + 4 * Number(invite.checked);
                    await familyRequest(me, 'grant', { ...target(peer), rights });
                    close();
                    await refresh();
                  },
                  'primary',
                ),
                action(
                  '移除 ' + peer.username,
                  () => confirmRemoval(me, peer, false, refresh, close),
                  'danger',
                ),
              );
            },
            'text',
          ),
        );
    }
    if (mine.rights & 4) body.append(action('生成邀请，替换上次邀请码', () => invite(me, mine.family)));
    const owner = mine.owner === me.id;
    body.append(
      action(owner ? '解散家庭' : '退出家庭', () => confirmRemoval(me, mine, owner, refresh), 'text'),
    );
  }
  const name = el('input', { placeholder: '家庭名称', maxLength: 24, 'aria-label': '家庭名称' });
  const code = el('input', { placeholder: '家庭邀请码', maxLength: 100, 'aria-label': '家庭邀请码' });
  body.append(
    heading('加入家庭'),
    code,
    action('扫码填写', () => scan(code)),
    action('加入', async () => {
      await joinInvitedFamily(code.value);
      await refresh();
    }),
    heading('创建家庭'),
    name,
    action('创建', async () => {
      await familyRequest(me, 'create', { name: name.value });
      await refresh();
    }),
  );
  host.replaceChildren(body);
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
    '相关家庭消息和分享将被删除。',
    action(
      '确认删除',
      async () => {
        await familyRequest(me, owner ? 'dissolve' : 'remove', target(peer));
        close();
        done?.();
        await refresh();
      },
      'danger',
    ),
  );
}

export function openFamilySwitcher() {
  const { body, close } = sheet('家庭药箱');
  body.append(action('我的药箱', close));
  const host = panel();
  body.append(host);
  void renderFamilyPanel(host).catch(() => host.replaceChildren('家庭信息暂时无法加载，请联网重试'));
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
