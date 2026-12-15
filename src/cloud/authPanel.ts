import QRCode from 'qrcode';
import { startScan, type Scanner } from '../features/scanner';
import { el } from '../ui/components';
import { openBottomSheet } from '../ui/primitives/BottomSheet';
import { createButton } from '../ui/primitives/Button';
import { createStepper } from '../ui/primitives/Stepper';
import { api } from './api';
import { approveDevice, clearSession, deleteAccount, getSession, loginTicket, randomSecret, resetPassword, rotateCredentials, signIn } from './auth';

const note = (text: string) => el('p', { text });
const row = (...nodes: HTMLElement[]) => el('div', { class: 'btn-row' }, nodes);

function field(label: string, password = false) {
  const input = el('input', { placeholder: label, 'aria-label': label, type: password ? 'password' : 'text' });
  input.autocapitalize = 'off';
  input.spellcheck = false;
  return input;
}

async function qrCanvas(text: string) {
  const canvas = el('canvas', { 'aria-label': '二维码' });
  await QRCode.toCanvas(canvas, text, { width: 220, margin: 3 });
  canvas.style.maxWidth = '100%';
  canvas.style.height = 'auto';
  return canvas;
}

async function scan(label: string, receive: (value: string) => void) {
  const reader = el('div', { id: 'cloud-scan-' + crypto.randomUUID(), class: 'lan-sync-reader' });
  const status = note(label);
  const close = createButton({ label: '关闭', variant: 'text' });
  let stopped = false;
  let scanner: Scanner | undefined;
  const sheet = openBottomSheet({
    label, content: [reader, status, close],
    onClose() {
      stopped = true;
      void scanner?.stop();
    },
  });
  close.onclick = () => sheet.close();
  try {
    scanner = await startScan({
      containerId: reader.id,
      onScan(result) {
        if (stopped) return;
        sheet.close();
        receive(result.raw);
      },
      onError(message) { status.textContent = message; },
    });
    if (stopped) await scanner.stop();
  } catch {
    status.textContent = '无法打开相机，请检查权限。';
  }
}

interface DeviceList {
  enabled: boolean;
  current: string;
  devices: { id: string; device: string; created: number }[];
}

export async function renderAuthPanel(host: HTMLElement, onChange: () => void) {
  const session = await getSession();
  const status = el('p', { role: 'status' });
  const content = el('div', { class: 'stack' });
  const extra = el('div', { class: 'stack' });
  let busy = false;
  const action = (label: string, run: () => Promise<void> | void, primary: boolean | 'danger' = false) => {
    const variant = primary === 'danger' ? 'danger' : primary ? 'primary' : 'secondary';
    const button = createButton({ label, variant });
    button.onclick = async () => {
      if (busy) return;
      status.textContent = '';
      busy = true;
      button.disabled = true;
      try {
        await run();
      } catch (error) {
        status.textContent = error instanceof Error ? error.message : '操作失败，请重试。';
      } finally {
        button.disabled = false;
        busy = false;
      }
    };
    return button;
  };
  host.replaceChildren(el('h3', { text: session?.username ?? '账号与安全' }), content, extra, status);
  if (!session) {
    const username = field('用户名');
    const password = field('密码，至少 10 位', true);
    const invite = field('邀请码');
    const recovery = field('恢复码', true);
    const render = (mode: 'login' | 'register' | 'recover') => {
      const signup = mode === 'register';
      const reset = mode === 'recover';
      password.autocomplete = signup || reset ? 'new-password' : 'current-password';
      password.placeholder = reset ? '新密码，至少 10 位' : '密码，至少 10 位';
      extra.replaceChildren();
      content.replaceChildren(username, password);
      const recoveryCode = randomSecret();
      if (signup) {
        const code = note(recoveryCode);
        code.style.overflowWrap = 'anywhere';
        code.style.userSelect = 'text';
        content.append(invite, action('扫描注册邀请', () => scan('扫描注册邀请', value => {
          if (value.startsWith('xyh-register:')) invite.value = value.slice('xyh-register:'.length);
          else status.textContent = '请扫描小药盒注册邀请。';
        })), note('请单独保存恢复码。更换设备且忘记密码时，需要它恢复数据。'), code,
        action('复制恢复码', async () => {
          await navigator.clipboard.writeText(recoveryCode);
          status.textContent = '恢复码已复制，请妥善保存。';
        }));
      }
      if (reset) content.append(recovery, note('重置密码后，所有设备需要重新登录。'));
      const submit = action(signup ? '已保存恢复码，注册' : reset ? '重置密码' : '登录', async () => {
        const name = username.value.trim();
        const invitation = invite.value.trim();
        if (reset) await resetPassword(name, password.value, recovery.value.trim());
        else await signIn(name, password.value, signup ? { invite: invitation, recoveryCode } : undefined);
        password.value = '';
        recovery.value = '';
        onChange();
      }, true);
      content.append(row(submit));
      if (signup || reset) {
        content.append(action('返回登录', () => render('login')));
        return;
      }
      content.append(note('登录后，本机药箱将关联此账号并自动同步。请使用自己的设备。'),
        row(action('邀请注册', () => render('register')), action('忘记密码', () => render('recover'))),
        action('扫码登录', async () => {
          const ticket = await loginTicket();
          extra.replaceChildren(note('两分钟内，用已登录手机扫描并确认。'), await qrCanvas(ticket.qr),
            action('已授权，完成登录', async () => {
              await ticket.claim();
              onChange();
            }, true));
        }));
    };
    render('login');
    return;
  }

  const request = <T>(name: string, body = {}) => api<T>('/auth/' + name, body, session.token);
  async function devices() {
    const list = await request<DeviceList>('devices');
    extra.replaceChildren();
    for (const item of list.devices) {
      const current = list.current === item.id;
      extra.append(note(item.device + ' · ' + new Date(item.created * 1000).toLocaleString() + (current ? ' · 本机' : '')));
      if (!current) extra.append(action('撤销此设备', async () => {
        await request('revoke', { id: item.id });
        await devices();
      }));
    }
    if (session?.admin) {
      extra.append(action(list.enabled ? '暂停注册' : '恢复邀请注册', async () => {
        await request('registration', { enabled: !list.enabled });
        await devices();
      }));
    }
  }
  content.append(row(action('登录设备', devices), action('扫码授权', () => scan('扫描新设备登录码', qr => {
    extra.replaceChildren(note('确认这是您自己的设备。授权后，该设备可读取账号内的加密数据。'),
      row(action('取消', () => extra.replaceChildren()), action('确认授权', async () => {
        await approveDevice(session, qr);
        extra.replaceChildren(note('已授权，请在新设备上完成登录。'));
      }, true)));
  }))));
  if (session.admin) {
    content.append(action('生成注册邀请', () => {
      const days = createStepper({ value: 7, min: 1, max: 30, unit: '天', ariaLabel: '有效天数' });
      const uses = createStepper({ value: 1, min: 1, max: 50, unit: '次', ariaLabel: '可用次数' });
      extra.replaceChildren(note('有效期'), days.root, note('可用次数'), uses.root,
        action('生成邀请码', async () => {
          const { invite } = await request<{ invite: string }>('invite', {
            days: Number(days.input.value), uses: Number(uses.input.value),
          });
          const code = note(invite);
          code.style.overflowWrap = 'anywhere';
          extra.replaceChildren(await qrCanvas('xyh-register:' + invite), code,
            action('复制邀请码', () => navigator.clipboard.writeText(invite)));
        }, true));
    }));
  }
  content.append(action('更换密码和恢复码', () => {
    const password = field('新密码，至少 10 位', true);
    password.autocomplete = 'new-password';
    const recoveryCode = randomSecret();
    const code = note(recoveryCode);
    code.style.overflowWrap = 'anywhere';
    code.style.userSelect = 'text';
    extra.replaceChildren(password, note('请先保存新恢复码。确认后旧恢复码失效，其他设备将退出登录。'), code,
      action('复制新恢复码', () => navigator.clipboard.writeText(recoveryCode)),
      row(action('取消', () => extra.replaceChildren()), action('已保存，确认更换', async () => {
        await rotateCredentials(session, password.value, recoveryCode);
        onChange();
      }, true)));
  }));
  content.append(action('退出登录', () => {
    extra.replaceChildren(note('本机的用药记录会保留。离线退出后，请在其他设备撤销此设备的访问权限。'),
      row(action('取消', () => extra.replaceChildren()), action('确认退出', async () => {
        await request('revoke').catch(() => {});
        await clearSession();
        onChange();
      })));
  }));
  content.append(action('注销云端账号', () => {
    const username = field('输入当前用户名确认');
    const password = field('当前密码', true);
    password.autocomplete = 'current-password';
    const remove = action('永久注销账号', async () => {
      await deleteAccount(session, username.value.trim(), password.value);
      onChange();
    }, 'danger');
    extra.replaceChildren(note('注销将删除云端记录和备份，解散您创建的家庭，所有设备退出登录。此操作无法撤销。'),
      note('本机药箱仍保留。换账号前，请先导出备份并清除本机应用数据。'),
      username, password, row(action('取消', () => extra.replaceChildren()), remove));
  }));
}
