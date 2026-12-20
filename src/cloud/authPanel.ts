import QRCode from 'qrcode';
import { startScan, type Scanner } from '../features/scanner';
import { el, icon, toast } from '../ui/components';
import { openBottomSheet } from '../ui/primitives/BottomSheet';
import { createButton } from '../ui/primitives/Button';
import { createSegmentedControl } from '../ui/primitives/SegmentedControl';
import { createStepper } from '../ui/primitives/Stepper';
import {
  createSettingsNavGroup,
  createSettingsNavRow,
} from '../pages/settings/components/subpagePrimitives';
import { api } from './api';
import {
  approveDevice,
  clearSession,
  deleteAccount,
  getBoundOwnerName,
  getRegistrationPolicy,
  getSession,
  loginTicket,
  parseLoginQr,
  randomSecret,
  resetPassword,
  rotateCredentials,
  sendEmailCode,
  signIn,
  type RegistrationPolicy,
  type Session,
} from './auth';

const LEGACY_USERNAME_RE = /^[\p{L}\p{N}_.-]{3,32}$/u;
const EMAIL_RE = /^[^\s@]+@[^\s@]+\.[^\s@]{2,}$/;
const OTP_RE = /^\d{6}$/;

function isValidEmail(value: string): boolean {
  return value.length >= 5 && value.length <= 120 && EMAIL_RE.test(value);
}

function isValidAccount(value: string): boolean {
  return isValidEmail(value) || LEGACY_USERNAME_RE.test(value);
}

interface FieldHandle {
  root: HTMLElement;
  input: HTMLInputElement;
  hint: HTMLElement;
  setHint: (text: string, state?: 'default' | 'ok' | 'error') => void;
}

function createTextField(opts: {
  label: string;
  placeholder: string;
  type?: 'text' | 'email' | 'password';
  inputMode?: string;
  maxLength?: number;
  password?: boolean;
  autocomplete?: string;
  hint?: string;
  value?: string;
}): FieldHandle {
  const input = el('input', {
    class: opts.password ? 'cloud-input has-toggle' : 'cloud-input',
    placeholder: opts.placeholder,
    'aria-label': opts.label,
    type: opts.password ? 'password' : (opts.type ?? 'text'),
    ...(opts.maxLength ? { maxLength: opts.maxLength } : {}),
  }) as HTMLInputElement;
  input.autocapitalize = 'off';
  input.spellcheck = false;
  if (opts.inputMode) input.inputMode = opts.inputMode;
  if (opts.autocomplete) input.autocomplete = opts.autocomplete as AutoFill;
  if (opts.value) input.value = opts.value;

  const wrap = el('div', { class: 'cloud-input-wrap' }, [input]);
  if (opts.password) {
    const toggleBtn = el('button', {
      type: 'button',
      class: 'cloud-eye-btn',
      text: '显示',
      'aria-label': '显示' + opts.label,
    }) as HTMLButtonElement;
    toggleBtn.onclick = () => {
      const showing = input.type === 'text';
      input.type = showing ? 'password' : 'text';
      toggleBtn.textContent = showing ? '显示' : '隐藏';
      toggleBtn.setAttribute('aria-label', (showing ? '显示' : '隐藏') + opts.label);
    };
    wrap.append(toggleBtn);
  }

  const hint = el('p', { class: 'cloud-field-hint', text: opts.hint ?? '' });
  const root = el('div', { class: 'cloud-field' }, [
    el('label', { class: 'cloud-field-label', text: opts.label }),
    wrap,
    hint,
  ]);

  return {
    root,
    input,
    hint,
    setHint(text, state = 'default') {
      hint.textContent = text;
      hint.className = state === 'default' ? 'cloud-field-hint' : `cloud-field-hint is-${state}`;
    },
  };
}

async function createQrCanvas(text: string) {
  const canvas = el('canvas', { 'aria-label': '二维码' });
  await QRCode.toCanvas(canvas, text, { width: 220, margin: 2 });
  canvas.style.maxWidth = '100%';
  canvas.style.height = 'auto';
  return canvas;
}

async function openQrScanner(label: string, receive: (value: string) => void) {
  const reader = el('div', { id: 'cloud-scan-' + crypto.randomUUID(), class: 'lan-sync-reader' });
  const status = el('p', { class: 'cloud-hint-text', text: '请将摄像头对准二维码' });
  const close = createButton({ label: '关闭', variant: 'text' });
  let stopped = false;
  let scanner: Scanner | undefined;
  const sheet = openBottomSheet({
    label,
    content: [
      el('div', { class: 'cloud-sheet-body' }, [
        el('div', { class: 'cloud-sheet-head' }, [
          el('h2', { class: 'cloud-sheet-title', text: label }),
          close,
        ]),
        reader,
        status,
      ]),
    ],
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
      onError(message) {
        status.textContent = message;
      },
    });
    if (stopped) await scanner.stop();
  } catch {
    status.textContent = '无法打开相机，请检查权限。';
  }
}

function makeActionButton(
  label: string,
  run: () => Promise<void> | void,
  variant: 'primary' | 'secondary' | 'danger' | 'text' = 'secondary',
  onStatus?: (msg: string, tone?: 'error' | 'ok' | 'default') => void,
) {
  let busy = false;
  const button = createButton({ label, variant });
  button.onclick = async () => {
    if (busy) return;
    onStatus?.('', 'default');
    busy = true;
    button.disabled = true;
    try {
      await run();
    } catch (error) {
      const message = error instanceof Error ? error.message : '操作失败，请重试。';
      if (onStatus) onStatus(message, 'error');
      else toast(message);
    } finally {
      button.disabled = false;
      busy = false;
    }
  };
  return button;
}

interface DeviceList {
  enabled: boolean;
  emailVerify?: boolean;
  inviteRequired?: boolean;
  current: string;
  devices: { id: string; device: string; created: number }[];
}

function openQrLoginSheet(onChange: () => void, signal?: AbortSignal) {
  const body = el('div', { class: 'cloud-sheet-body' });
  const status = el('p', { class: 'cloud-status-msg', role: 'status' });
  const setStatus = (msg: string, tone: 'error' | 'ok' | 'default' = 'default') => {
    status.textContent = msg;
    status.className = tone === 'default' ? 'cloud-status-msg' : `cloud-status-msg is-${tone}`;
  };
  const qrSlot = el('div', { class: 'cloud-stack' }, [
    el('div', { class: 'cloud-empty-state', text: '正在生成登录二维码…' }),
  ]);

  let closed = false;
  let generation = 0;
  let pollTimer: ReturnType<typeof setTimeout> | undefined;
  let countdownTimer: ReturnType<typeof setInterval> | undefined;
  let activePoll: (() => void) | null = null;

  const clearTimers = () => {
    if (pollTimer !== undefined) {
      clearTimeout(pollTimer);
      pollTimer = undefined;
    }
    if (countdownTimer !== undefined) {
      clearInterval(countdownTimer);
      countdownTimer = undefined;
    }
  };

  const onVisibility = () => {
    if (!document.hidden && !closed) activePoll?.();
  };

  const cleanup = () => {
    closed = true;
    generation += 1;
    activePoll = null;
    clearTimers();
    document.removeEventListener('visibilitychange', onVisibility);
  };

  const sheet = openBottomSheet({
    label: '扫码登录',
    content: [body],
    onClose: cleanup,
  });

  document.addEventListener('visibilitychange', onVisibility);
  signal?.addEventListener('abort', () => {
    if (!closed) sheet.close();
  }, { once: true });

  body.append(
    el('div', { class: 'cloud-sheet-head' }, [
      el('h2', { class: 'cloud-sheet-title', text: '扫码登录' }),
      createButton({ label: '关闭', variant: 'text', onClick: () => sheet.close() }),
    ]),
    el('p', { class: 'cloud-hint-text', text: '请使用已登录的手机进入「账号与云端同步 → 登录设备与扫码授权」扫描下方二维码，对方确认后本机将自动登录。' }),
    qrSlot,
    status,
  );

  const startTicket = async () => {
    const gen = ++generation;
    clearTimers();
    activePoll = null;
    setStatus('');
    qrSlot.replaceChildren(el('div', { class: 'cloud-empty-state', text: '正在生成登录二维码…' }));

    try {
      const ticket = await loginTicket();
      if (closed || gen !== generation) return;
      const canvas = await createQrCanvas(ticket.qr);
      if (closed || gen !== generation) return;

      const qrBox = el('div', { class: 'cloud-qr-box', 'data-testid': 'cloud-qr-login-box' }, [canvas]);
      qrBox.dataset.qr = ticket.qr;
      qrSlot.replaceChildren(qrBox);

      const showExpired = () => {
        if (closed || gen !== generation) return;
        clearTimers();
        activePoll = null;
        setStatus('登录码已过期，请重新生成后再扫码。', 'error');
        qrSlot.replaceChildren(
          el('div', { class: 'cloud-empty-state', text: '当前登录二维码已失效' }),
          createButton({
            label: '重新生成二维码',
            variant: 'primary',
            onClick: () => void startTicket(),
          }),
        );
      };

      const updateCountdown = () => {
        if (closed || gen !== generation) return;
        const left = Math.ceil((ticket.expiresAt - Date.now()) / 1000);
        if (left <= 0) {
          showExpired();
          return;
        }
        if (!status.classList.contains('is-error')) {
          setStatus(`等待已登录设备确认授权（剩余 ${left} 秒）…`, 'default');
        }
      };

      updateCountdown();
      countdownTimer = setInterval(updateCountdown, 1000);

      let polling = false;
      const pollOnce = async () => {
        if (closed || gen !== generation || polling) return;
        if (Date.now() >= ticket.expiresAt) {
          showExpired();
          return;
        }
        polling = true;
        try {
          const state = await ticket.tryClaim();
          if (closed || gen !== generation) return;
          if (state === 'claimed') {
            clearTimers();
            activePoll = null;
            sheet.close();
            toast('登录成功');
            onChange();
            return;
          }
          if (status.classList.contains('is-error')) {
            status.className = 'cloud-status-msg';
            updateCountdown();
          }
          pollTimer = setTimeout(() => void pollOnce(), 1500);
        } catch (error) {
          if (closed || gen !== generation) return;
          const message = error instanceof Error ? error.message : '网络波动，正在自动重试…';
          const isFatal = /已关联其他账号|密钥格式错误|凭据无效/.test(message);
          if (isFatal) {
            clearTimers();
            activePoll = null;
            setStatus(message, 'error');
            return;
          }
          setStatus('网络波动，正在自动等待确认…', 'default');
          pollTimer = setTimeout(() => void pollOnce(), 2500);
        } finally {
          polling = false;
        }
      };

      activePoll = () => {
        if (pollTimer !== undefined) {
          clearTimeout(pollTimer);
          pollTimer = undefined;
        }
        void pollOnce();
      };
      pollTimer = setTimeout(() => void pollOnce(), 1200);
    } catch (error) {
      if (closed || gen !== generation) return;
      setStatus(error instanceof Error ? error.message : '生成二维码失败，请重试。', 'error');
      qrSlot.replaceChildren(
        createButton({
          label: '重新生成二维码',
          variant: 'primary',
          onClick: () => void startTicket(),
        }),
      );
    }
  };

  void startTicket();
}

function openRecoverPasswordSheet(prefillAccount: string, onChange: () => void) {
  const status = el('p', { class: 'cloud-status-msg', role: 'status' });
  const setStatus = (msg: string, tone: 'error' | 'ok' | 'default' = 'default') => {
    status.textContent = msg;
    status.className = tone === 'default' ? 'cloud-status-msg' : `cloud-status-msg is-${tone}`;
  };

  const accountField = createTextField({
    label: '邮箱 / 用户名',
    placeholder: '请输入注册邮箱或已有用户名',
    inputMode: 'email',
    autocomplete: 'username',
    value: prefillAccount,
  });
  const recoveryField = createTextField({
    label: '恢复码',
    placeholder: '粘贴注册时保存的恢复码',
    password: true,
  });
  const passwordField = createTextField({
    label: '新密码',
    placeholder: '至少 10 位字符',
    password: true,
    autocomplete: 'new-password',
  });
  const confirmField = createTextField({
    label: '确认新密码',
    placeholder: '再次输入新密码',
    password: true,
    autocomplete: 'new-password',
  });

  const sheet = openBottomSheet({
    label: '忘记密码',
    content: [
      el('div', { class: 'cloud-sheet-body' }, [
        el('div', { class: 'cloud-sheet-head' }, [
          el('h2', { class: 'cloud-sheet-title', text: '使用恢复码重置密码' }),
          createButton({ label: '取消', variant: 'text', onClick: () => sheet.close() }),
        ]),
        el('div', { class: 'cloud-banner is-info' }, [
          el('span', { class: 'cloud-banner-icon', 'aria-hidden': 'true' }, [icon('info')]),
          el('span', { text: '重置密码后，其他已登录设备会自动退出，需要使用新密码重新登录。' }),
        ]),
        accountField.root,
        recoveryField.root,
        passwordField.root,
        confirmField.root,
        status,
        makeActionButton(
          '重置密码',
          async () => {
            const account = accountField.input.value.trim();
            const rec = recoveryField.input.value.trim();
            const pwd = passwordField.input.value;
            if (!isValidAccount(account)) throw new Error('请输入正确的邮箱地址或已有用户名。');
            if (!rec) throw new Error('请输入注册时保存的恢复码。');
            if (pwd.length < 10 || pwd.length > 128) throw new Error('新密码长度需在 10 至 128 位之间。');
            if (pwd !== confirmField.input.value) throw new Error('两次输入的新密码不一致。');
            await resetPassword(account, pwd, rec);
            sheet.close();
            toast('密码已重置并登录');
            onChange();
          },
          'primary',
          setStatus,
        ),
      ]),
    ],
  });
}

export async function renderUnauthenticatedPanel(host: HTMLElement, onChange: () => void, signal?: AbortSignal) {
  const boundOwner = getBoundOwnerName();
  let policy: RegistrationPolicy = { registerEnabled: true, emailVerify: true, inviteRequired: false };
  let mode: 'login' | 'register' = 'login';
  let registerStep: 1 | 2 = 1;
  const recoveryCode = randomSecret();

  let cooldownEnd = 0;
  let cooldownTimer: ReturnType<typeof setInterval> | undefined;
  const clearCooldownTimer = () => {
    if (cooldownTimer !== undefined) {
      clearInterval(cooldownTimer);
      cooldownTimer = undefined;
    }
  };
  signal?.addEventListener('abort', clearCooldownTimer, { once: true });

  // 1. 顶部说明卡
  const introCard = el('section', { class: 'cloud-intro-card' }, [
    el('span', { class: 'cloud-intro-icon', 'aria-hidden': 'true' }, [icon('cloud-check')]),
    el('div', { class: 'cloud-intro-copy' }, [
      el('h2', { class: 'cloud-intro-title', text: '云端同步与加密备份' }),
      el('p', {
        class: 'cloud-intro-desc',
        text: '药品、计划、打卡和库存会在本机加密后同步到云端，多台设备保持一致；离线状态下也能正常使用。',
      }),
    ]),
  ]);

  // 2. 若本机曾关联账号，展示清晰引导条
  const boundBanner = boundOwner
    ? el('div', { class: 'cloud-banner is-warn', 'data-testid': 'cloud-bound-owner-banner' }, [
        el('span', { class: 'cloud-banner-icon', 'aria-hidden': 'true' }, [icon('warn')]),
        el('span', {
          text: `本机药箱曾关联账号「${boundOwner}」，请登录原账号继续同步。若要更换其他账号，请先导出备份并清除本机应用数据。`,
        }),
      ])
    : null;

  // 3. 登录 / 注册表单主卡
  const formHost = el('div', { class: 'cloud-stack' });
  const statusEl = el('p', { class: 'cloud-status-msg', role: 'status' });
  const setStatus = (msg: string, tone: 'error' | 'ok' | 'default' = 'default') => {
    statusEl.textContent = msg;
    statusEl.className = tone === 'default' ? 'cloud-status-msg' : `cloud-status-msg is-${tone}`;
  };

  let draftAccount = boundOwner ?? '';
  let draftEmailCode = '';
  let draftPassword = '';
  let draftConfirm = '';
  let draftInvite = '';

  const renderLoginForm = () => {
    clearCooldownTimer();
    setStatus('');
    const accountField = createTextField({
      label: '邮箱 / 用户名',
      placeholder: '请输入邮箱或已有用户名',
      inputMode: 'email',
      autocomplete: 'username',
      value: draftAccount,
    });
    const passwordField = createTextField({
      label: '密码',
      placeholder: '请输入密码（至少 10 位）',
      password: true,
      autocomplete: 'current-password',
      value: draftPassword,
    });
    accountField.input.oninput = () => { draftAccount = accountField.input.value; };
    passwordField.input.oninput = () => { draftPassword = passwordField.input.value; };

    const submitBtn = makeActionButton(
      '登录',
      async () => {
        const account = accountField.input.value.trim();
        const pwd = passwordField.input.value;
        if (!account) throw new Error('请输入邮箱或用户名。');
        if (pwd.length < 10) throw new Error('密码长度为 10 至 128 位。');
        await signIn(account, pwd);
        passwordField.input.value = '';
        draftPassword = '';
        toast('登录成功');
        onChange();
      },
      'primary',
      setStatus,
    );

    const auxRow = el('div', { class: 'cloud-action-row' }, [
      createButton({
        label: '扫码登录',
        variant: 'secondary',
        onClick: () => openQrLoginSheet(onChange, signal),
      }),
      createButton({
        label: '忘记密码',
        variant: 'secondary',
        onClick: () => openRecoverPasswordSheet(accountField.input.value.trim(), onChange),
      }),
    ]);

    formHost.replaceChildren(
      accountField.root,
      passwordField.root,
      statusEl,
      submitBtn,
      auxRow,
      el('p', {
        class: 'cloud-hint-text',
        text: '登录后，本机药箱将关联此账号并自动同步。请在自己的设备上操作。',
      }),
    );
  };

  const renderRegisterForm = () => {
    clearCooldownTimer();
    setStatus('');
    if (!policy.registerEnabled) {
      formHost.replaceChildren(
        el('div', { class: 'cloud-banner is-warn' }, [
          el('span', { class: 'cloud-banner-icon', 'aria-hidden': 'true' }, [icon('warn')]),
          el('span', { text: '当前已暂停新账号注册。已有账号可直接切回「登录」使用。' }),
        ]),
      );
      return;
    }

    const indicator = el('div', { class: 'cloud-step-indicator' }, [
      el('span', {
        class: 'cloud-step-title',
        text: registerStep === 1
          ? (policy.emailVerify ? '第 1 步 / 共 2 步：验证邮箱并设置密码' : '第 1 步 / 共 2 步：填写账号信息')
          : '第 2 步 / 共 2 步：保存加密恢复码',
      }),
      el('div', { class: 'cloud-step-bars' }, [
        el('span', { class: 'cloud-step-bar is-active' }),
        el('span', { class: registerStep === 2 ? 'cloud-step-bar is-active' : 'cloud-step-bar' }),
      ]),
    ]);

    if (registerStep === 1) {
      const accountField = createTextField(
        policy.emailVerify
          ? {
              label: '邮箱地址',
              placeholder: '请输入常用邮箱',
              type: 'email',
              inputMode: 'email',
              autocomplete: 'email',
              hint: '将向此邮箱发送 6 位注册验证码',
              value: draftAccount,
            }
          : {
              label: '邮箱 / 用户名',
              placeholder: '请输入邮箱或 3～32 位用户名',
              inputMode: 'email',
              autocomplete: 'username',
              hint: '注册后不可修改，可用于多设备登录',
              value: draftAccount,
            },
      );

      let otpInput: HTMLInputElement | null = null;
      let otpFieldBlock: HTMLElement | null = null;
      if (policy.emailVerify) {
        otpInput = el('input', {
          class: 'cloud-input',
          placeholder: '6 位数字验证码',
          'aria-label': '邮箱验证码',
          type: 'text',
          maxLength: 6,
        }) as HTMLInputElement;
        otpInput.inputMode = 'numeric';
        otpInput.autocomplete = 'one-time-code';
        otpInput.value = draftEmailCode;

        let sending = false;
        const sendBtn = createButton({ label: '发送验证码', variant: 'secondary' });

        const syncCooldown = () => {
          const left = Math.ceil((cooldownEnd - Date.now()) / 1000);
          if (left > 0) {
            sendBtn.disabled = true;
            sendBtn.textContent = `${left}s 后重发`;
          } else {
            clearCooldownTimer();
            sendBtn.disabled = sending;
            sendBtn.textContent = sending ? '发送中…' : '发送验证码';
          }
        };

        const startCooldown = (seconds: number) => {
          cooldownEnd = Date.now() + seconds * 1000;
          syncCooldown();
          clearCooldownTimer();
          cooldownTimer = setInterval(syncCooldown, 1000);
        };

        if (cooldownEnd > Date.now()) {
          startCooldown(Math.ceil((cooldownEnd - Date.now()) / 1000));
        }

        sendBtn.onclick = async () => {
          if (sending || cooldownEnd > Date.now()) return;
          const email = accountField.input.value.trim().toLowerCase();
          if (!isValidEmail(email)) {
            setStatus('请先输入正确的邮箱地址。', 'error');
            accountField.input.focus();
            return;
          }
          setStatus('');
          sending = true;
          sendBtn.disabled = true;
          sendBtn.textContent = '发送中…';
          try {
            const res = await sendEmailCode(email);
            startCooldown(res.cooldown || 60);
            setStatus(`验证码已发送至 ${email}，10 分钟内有效。`, 'ok');
            toast('验证码已发送，请查收邮箱');
            otpInput?.focus();
          } catch (error) {
            setStatus(error instanceof Error ? error.message : '验证码发送失败，请稍后重试。', 'error');
          } finally {
            sending = false;
            syncCooldown();
          }
        };

        otpFieldBlock = el('div', { class: 'cloud-field' }, [
          el('label', { class: 'cloud-field-label', text: '邮箱验证码' }),
          el('div', { class: 'cloud-otp-row' }, [otpInput, sendBtn]),
          el('p', { class: 'cloud-field-hint', text: '未收到时请检查垃圾邮件箱，60 秒后可重发' }),
        ]);
      }

      const passwordField = createTextField({
        label: '设置密码',
        placeholder: '至少 10 位字符',
        password: true,
        autocomplete: 'new-password',
        hint: '建议混合字母与数字，至少 10 位',
        value: draftPassword,
      });
      const confirmField = createTextField({
        label: '确认密码',
        placeholder: '请再次输入密码',
        password: true,
        autocomplete: 'new-password',
        value: draftConfirm,
      });

      const updateHints = () => {
        const account = accountField.input.value.trim();
        draftAccount = accountField.input.value;
        draftPassword = passwordField.input.value;
        draftConfirm = confirmField.input.value;
        if (otpInput) {
          otpInput.value = otpInput.value.replace(/\D/g, '').slice(0, 6);
          draftEmailCode = otpInput.value;
        }

        if (policy.emailVerify) {
          if (!account) accountField.setHint('将向此邮箱发送 6 位注册验证码');
          else if (!isValidEmail(account)) accountField.setHint('请输入有效的邮箱地址，例如 name@example.com', 'error');
          else accountField.setHint('邮箱格式正确', 'ok');
        } else {
          if (!account) accountField.setHint('注册后不可修改，可用于多设备登录');
          else if (!isValidAccount(account)) accountField.setHint('格式不符：请输入邮箱或 3～32 位用户名', 'error');
          else accountField.setHint('账号格式可用', 'ok');
        }

        if (!draftPassword) passwordField.setHint('建议混合字母与数字，至少 10 位');
        else if (draftPassword.length < 10) passwordField.setHint(`还差 ${10 - draftPassword.length} 位（至少 10 位）`, 'error');
        else if (draftPassword.length > 128) passwordField.setHint('密码最多 128 位', 'error');
        else passwordField.setHint('密码长度已达标', 'ok');

        if (!draftConfirm) confirmField.setHint('');
        else if (draftConfirm !== draftPassword) confirmField.setHint('两次输入的密码不一致', 'error');
        else confirmField.setHint('两次密码一致', 'ok');
      };

      accountField.input.oninput = updateHints;
      if (otpInput) otpInput.oninput = updateHints;
      passwordField.input.oninput = updateHints;
      confirmField.input.oninput = updateHints;

      const nodes: HTMLElement[] = [indicator, accountField.root];
      if (otpFieldBlock) nodes.push(otpFieldBlock);
      nodes.push(passwordField.root, confirmField.root);

      let inviteField: FieldHandle | null = null;
      if (policy.inviteRequired) {
        inviteField = createTextField({
          label: '邀请码',
          placeholder: '请输入注册邀请码或家庭邀请码',
          value: draftInvite,
        });
        inviteField.input.oninput = () => { draftInvite = inviteField!.input.value; };
        const scanBtn = createButton({
          label: '扫码填写邀请码',
          variant: 'secondary',
          onClick: () => void openQrScanner('扫描注册邀请', value => {
            if (value.startsWith('xyh-register:')) {
              const parsed = value.slice('xyh-register:'.length);
              inviteField!.input.value = parsed;
              draftInvite = parsed;
              toast('已填入邀请码');
            } else {
              setStatus('请扫描小药盒注册邀请二维码。', 'error');
            }
          }),
        });
        nodes.push(inviteField.root, scanBtn);
      }

      const nextBtn = createButton({
        label: '下一步，生成恢复码',
        variant: 'primary',
        onClick: () => {
          setStatus('');
          const account = accountField.input.value.trim();
          const pwd = passwordField.input.value;
          const confirm = confirmField.input.value;
          if (policy.emailVerify) {
            if (!isValidEmail(account)) {
              setStatus('请输入有效的邮箱地址。', 'error');
              accountField.input.focus();
              return;
            }
            const codeVal = (otpInput?.value ?? '').trim();
            if (!OTP_RE.test(codeVal)) {
              setStatus('请输入邮箱收到的 6 位数字验证码。', 'error');
              otpInput?.focus();
              return;
            }
            draftEmailCode = codeVal;
          } else if (!isValidAccount(account)) {
            setStatus('请输入正确的邮箱地址或 3 至 32 位用户名。', 'error');
            accountField.input.focus();
            return;
          }
          if (pwd.length < 10 || pwd.length > 128) {
            setStatus('密码长度为 10 至 128 位。', 'error');
            passwordField.input.focus();
            return;
          }
          if (pwd !== confirm) {
            setStatus('两次输入的密码不一致，请核对后再继续。', 'error');
            confirmField.input.focus();
            return;
          }
          if (policy.inviteRequired && !inviteField?.input.value.trim()) {
            setStatus('当前需要填写邀请码才能注册。', 'error');
            inviteField?.input.focus();
            return;
          }
          registerStep = 2;
          renderRegisterForm();
        },
      });

      nodes.push(statusEl, nextBtn);
      formHost.replaceChildren(...nodes);
      if (draftAccount || draftPassword || draftConfirm) updateHints();
      return;
    }

    // 第 2 步：保存加密恢复码
    const codeText = el('div', {
      class: 'cloud-recovery-code',
      text: recoveryCode,
      'data-testid': 'cloud-recovery-code',
    });
    const copyBtn = createButton({
      label: '复制恢复码',
      variant: 'secondary',
      onClick: async () => {
        try {
          await navigator.clipboard.writeText(recoveryCode);
          copyBtn.textContent = '已复制恢复码';
          setStatus('恢复码已复制，请粘贴到备忘录或安全位置保存。', 'ok');
        } catch {
          setStatus('无法自动复制，请长按上方恢复码手动复制。', 'error');
        }
      },
    });
    const recoveryCard = el('div', { class: 'cloud-recovery-card' }, [codeText, copyBtn]);

    const savedCheckbox = el('input', { type: 'checkbox' }) as HTMLInputElement;
    const finishBtn = makeActionButton(
      '完成注册',
      async () => {
        if (!savedCheckbox.checked) {
          throw new Error('请先勾选确认已保存恢复码。');
        }
        await signIn(draftAccount.trim(), draftPassword, {
          recoveryCode,
          ...(policy.emailVerify ? { emailCode: draftEmailCode.trim() } : {}),
          ...(policy.inviteRequired && draftInvite.trim() ? { invite: draftInvite.trim() } : {}),
        });
        draftPassword = '';
        draftConfirm = '';
        draftEmailCode = '';
        draftInvite = '';
        toast('账号注册成功');
        onChange();
      },
      'primary',
      setStatus,
    );
    finishBtn.disabled = true;
    savedCheckbox.onchange = () => {
      finishBtn.disabled = !savedCheckbox.checked;
    };

    const confirmRow = el('label', { class: 'cloud-checkbox-row' }, [
      savedCheckbox,
      el('span', { text: '我已将这串恢复码单独保存到安全位置' }),
    ]);

    const backBtn = createButton({
      label: '上一步',
      variant: 'secondary',
      onClick: () => {
        registerStep = 1;
        renderRegisterForm();
      },
    });

    formHost.replaceChildren(
      indicator,
      el('div', { class: 'cloud-banner is-warn' }, [
        el('span', { class: 'cloud-banner-icon', 'aria-hidden': 'true' }, [icon('shield')]),
        el('span', {
          text: '云端数据在本机加密，平台不保存您的明文密码。更换设备且忘记密码时，只能凭此恢复码找回数据。',
        }),
      ]),
      recoveryCard,
      confirmRow,
      statusEl,
      el('div', { class: 'cloud-action-row' }, [backBtn, finishBtn]),
    );
  };

  const renderMode = () => {
    if (mode === 'login') renderLoginForm();
    else renderRegisterForm();
  };

  const modeSwitch = createSegmentedControl(
    '账号登录或注册',
    [
      { label: '登录', value: 'login' },
      { label: '注册', value: 'register' },
    ],
    'login',
    value => {
      mode = value === 'register' ? 'register' : 'login';
      registerStep = 1;
      renderMode();
    },
  );

  const authCard = el('section', { class: 'cloud-card', 'data-testid': 'cloud-auth-card' }, [
    modeSwitch,
    formHost,
  ]);

  const nodes: HTMLElement[] = [introCard];
  if (boundBanner) nodes.push(boundBanner);
  nodes.push(authCard);
  host.replaceChildren(...nodes);
  renderMode();

  // 静默拉取服务端注册策略（默认 emailVerify: true, inviteRequired: false）
  void getRegistrationPolicy().then(nextPolicy => {
    if (signal?.aborted) return;
    const changed =
      nextPolicy.registerEnabled !== policy.registerEnabled ||
      nextPolicy.emailVerify !== policy.emailVerify ||
      nextPolicy.inviteRequired !== policy.inviteRequired;
    policy = nextPolicy;
    if (changed && mode === 'register') {
      renderRegisterForm();
    }
  });
}

export function createAccountSecuritySections(session: Session, onChange: () => void) {
  const request = <T>(name: string, body = {}) => api<T>('/auth/' + name, body, session.token);

  const openDevicesSheet = () => {
    const listWrap = el('div', { class: 'cloud-stack' }, [
      el('div', { class: 'cloud-empty-state', text: '正在读取登录设备…' }),
    ]);
    const approveSlot = el('div', { class: 'cloud-stack' });
    const status = el('p', { class: 'cloud-status-msg', role: 'status' });
    const setStatus = (msg: string, tone: 'error' | 'ok' | 'default' = 'default') => {
      status.textContent = msg;
      status.className = tone === 'default' ? 'cloud-status-msg' : `cloud-status-msg is-${tone}`;
    };

    const loadDevices = async () => {
      try {
        const list = await request<DeviceList>('devices');
        listWrap.replaceChildren();
        if (!list.devices.length) {
          listWrap.append(el('div', { class: 'cloud-empty-state', text: '暂无在线设备记录' }));
          return;
        }
        const card = el('div', { class: 'cloud-sheet-card' });
        for (const item of list.devices) {
          const isCurrent = list.current === item.id;
          card.append(
            el('div', { class: 'cloud-sheet-row' }, [
              el('span', { class: 'cloud-sheet-row-copy' }, [
                el('span', { class: 'cloud-sheet-row-title', text: item.device }),
                el('span', { class: 'cloud-sheet-row-sub', text: '登录于 ' + new Date(item.created * 1000).toLocaleString() }),
              ]),
              isCurrent
                ? el('span', { class: 'cloud-pill tone-ok', text: '本机' })
                : makeActionButton(
                    '撤销',
                    async () => {
                      await request('revoke', { id: item.id });
                      toast('已撤销该设备');
                      await loadDevices();
                    },
                    'text',
                    setStatus,
                  ),
            ]),
          );
        }
        listWrap.append(card);
      } catch (error) {
        listWrap.replaceChildren(
          el('div', {
            class: 'cloud-empty-state',
            text: error instanceof Error ? error.message : '读取设备列表失败，请稍后重试。',
          }),
        );
      }
    };

    let sheetClosed = false;
    let refreshTimer: ReturnType<typeof setTimeout> | undefined;

    const scanBtn = createButton({
      label: '扫码授权新设备',
      variant: 'primary',
      onClick: () => void openQrScanner('扫描新设备登录码', qr => {
        setStatus('');
        let targetName = '新设备';
        try {
          targetName = parseLoginQr(qr).deviceName;
        } catch (error) {
          setStatus(error instanceof Error ? error.message : '登录码无效或已过期，请重新生成。', 'error');
          return;
        }
        approveSlot.replaceChildren(
          el('div', { class: 'cloud-card' }, [
            el('p', {
              class: 'cloud-hint-text',
              text: `请确认这是您自己的设备（${targetName}）。确认授权后，对方将自动完成登录并同步此账号下的用药数据。`,
            }),
            el('div', { class: 'cloud-action-row' }, [
              createButton({
                label: '取消',
                variant: 'secondary',
                onClick: () => approveSlot.replaceChildren(),
              }),
              makeActionButton(
                '确认授权',
                async () => {
                  await approveDevice(session, qr);
                  approveSlot.replaceChildren(
                    el('div', { class: 'cloud-banner is-info' }, [
                      el('span', { text: `已确认授权「${targetName}」，新设备将自动完成登录。` }),
                    ]),
                  );
                  await loadDevices();
                  if (refreshTimer !== undefined) clearTimeout(refreshTimer);
                  refreshTimer = setTimeout(() => {
                    if (!sheetClosed) void loadDevices();
                  }, 2500);
                },
                'primary',
                setStatus,
              ),
            ]),
          ]),
        );
      }),
    });

    const sheet = openBottomSheet({
      label: '登录设备与扫码授权',
      onClose: () => {
        sheetClosed = true;
        if (refreshTimer !== undefined) {
          clearTimeout(refreshTimer);
          refreshTimer = undefined;
        }
      },
      content: [
        el('div', { class: 'cloud-sheet-body' }, [
          el('div', { class: 'cloud-sheet-head' }, [
            el('h2', { class: 'cloud-sheet-title', text: '登录设备与扫码授权' }),
            createButton({ label: '关闭', variant: 'text', onClick: () => sheet.close() }),
          ]),
          scanBtn,
          approveSlot,
          status,
          el('p', { class: 'cloud-sheet-group-title', text: '已登录设备' }),
          listWrap,
        ]),
      ],
    });
    void loadDevices();
  };

  const openRotateCredentialsSheet = () => {
    const status = el('p', { class: 'cloud-status-msg', role: 'status' });
    const setStatus = (msg: string, tone: 'error' | 'ok' | 'default' = 'default') => {
      status.textContent = msg;
      status.className = tone === 'default' ? 'cloud-status-msg' : `cloud-status-msg is-${tone}`;
    };

    const passwordField = createTextField({
      label: '新密码',
      placeholder: '至少 10 位字符',
      password: true,
      autocomplete: 'new-password',
    });
    const confirmField = createTextField({
      label: '确认新密码',
      placeholder: '再次输入新密码',
      password: true,
      autocomplete: 'new-password',
    });
    const newRecoveryCode = randomSecret();
    const copyBtn = createButton({
      label: '复制新恢复码',
      variant: 'secondary',
      onClick: async () => {
        try {
          await navigator.clipboard.writeText(newRecoveryCode);
          copyBtn.textContent = '已复制新恢复码';
          setStatus('新恢复码已复制，请妥善保存。', 'ok');
        } catch {
          setStatus('无法自动复制，请手动长按复制。', 'error');
        }
      },
    });
    const savedCheckbox = el('input', { type: 'checkbox' }) as HTMLInputElement;
    const submitBtn = makeActionButton(
      '确认更换',
      async () => {
        const pwd = passwordField.input.value;
        if (pwd.length < 10 || pwd.length > 128) throw new Error('新密码长度为 10 至 128 位。');
        if (pwd !== confirmField.input.value) throw new Error('两次输入的新密码不一致。');
        if (!savedCheckbox.checked) throw new Error('请先勾选确认已保存新恢复码。');
        await rotateCredentials(session, pwd, newRecoveryCode);
        sheet.close();
        toast('密码和恢复码已更新');
        onChange();
      },
      'primary',
      setStatus,
    );
    submitBtn.disabled = true;
    savedCheckbox.onchange = () => { submitBtn.disabled = !savedCheckbox.checked; };

    const sheet = openBottomSheet({
      label: '更换密码与恢复码',
      content: [
        el('div', { class: 'cloud-sheet-body' }, [
          el('div', { class: 'cloud-sheet-head' }, [
            el('h2', { class: 'cloud-sheet-title', text: '更换密码与恢复码' }),
            createButton({ label: '取消', variant: 'text', onClick: () => sheet.close() }),
          ]),
          el('div', { class: 'cloud-banner is-warn' }, [
            el('span', { text: '确认更换后，旧恢复码立即失效，其他已登录设备需要用新密码重新登录。' }),
          ]),
          passwordField.root,
          confirmField.root,
          el('div', { class: 'cloud-recovery-card' }, [
            el('div', { class: 'cloud-recovery-code', text: newRecoveryCode }),
            copyBtn,
          ]),
          el('label', { class: 'cloud-checkbox-row' }, [
            savedCheckbox,
            el('span', { text: '我已保存这份新的恢复码' }),
          ]),
          status,
          submitBtn,
        ]),
      ],
    });
  };

  const openAdminPolicySheet = () => {
    const status = el('p', { class: 'cloud-status-msg', role: 'status' });
    const setStatus = (msg: string, tone: 'error' | 'ok' | 'default' = 'default') => {
      status.textContent = msg;
      status.className = tone === 'default' ? 'cloud-status-msg' : `cloud-status-msg is-${tone}`;
    };

    const registerSwitch = el('input', { type: 'checkbox', role: 'switch' }) as HTMLInputElement;
    const emailVerifySwitch = el('input', { type: 'checkbox', role: 'switch' }) as HTMLInputElement;
    const inviteSwitch = el('input', { type: 'checkbox', role: 'switch' }) as HTMLInputElement;
    registerSwitch.disabled = true;
    emailVerifySwitch.disabled = true;
    inviteSwitch.disabled = true;

    const policyNote = el('p', {
      class: 'cloud-hint-text',
      text: '正在读取当前注册策略…',
    });

    const syncNote = () => {
      if (!registerSwitch.checked) {
        policyNote.textContent = '当前已暂停新账号注册。';
        return;
      }
      const rules: string[] = [];
      if (emailVerifySwitch.checked) rules.push('邮箱 6 位验证码');
      if (inviteSwitch.checked) rules.push('注册邀请码');
      policyNote.textContent = rules.length
        ? `当前新账号注册需通过：${rules.join(' + ')}。`
        : '当前已开放无验证直接注册，建议至少开启「邮箱验证」防止滥用。';
    };

    const updatePolicy = async (patch: { enabled?: boolean; emailVerify?: boolean; inviteRequired?: boolean }) => {
      setStatus('');
      registerSwitch.disabled = true;
      emailVerifySwitch.disabled = true;
      inviteSwitch.disabled = true;
      try {
        await request('registration', patch);
        syncNote();
        toast('注册策略已更新');
      } catch (error) {
        setStatus(error instanceof Error ? error.message : '更新失败，请重试。', 'error');
        await loadPolicy();
      } finally {
        registerSwitch.disabled = false;
        emailVerifySwitch.disabled = false;
        inviteSwitch.disabled = false;
      }
    };

    registerSwitch.onchange = () => void updatePolicy({ enabled: registerSwitch.checked });
    emailVerifySwitch.onchange = () => void updatePolicy({ emailVerify: emailVerifySwitch.checked });
    inviteSwitch.onchange = () => void updatePolicy({ inviteRequired: inviteSwitch.checked });

    const loadPolicy = async () => {
      try {
        const list = await request<DeviceList>('devices');
        registerSwitch.checked = list.enabled;
        emailVerifySwitch.checked = list.emailVerify !== false;
        inviteSwitch.checked = Boolean(list.inviteRequired);
        registerSwitch.disabled = false;
        emailVerifySwitch.disabled = false;
        inviteSwitch.disabled = false;
        syncNote();
      } catch (error) {
        setStatus(error instanceof Error ? error.message : '读取策略失败。', 'error');
      }
    };

    const days = createStepper({ value: 7, min: 1, max: 30, unit: '天', ariaLabel: '有效天数' });
    const uses = createStepper({ value: 1, min: 1, max: 50, unit: '次', ariaLabel: '可用次数' });
    const inviteResult = el('div', { class: 'cloud-stack' });

    const generateBtn = makeActionButton(
      '生成注册邀请码',
      async () => {
        const { invite } = await request<{ invite: string }>('invite', {
          days: Number(days.input.value),
          uses: Number(uses.input.value),
        });
        const qr = await createQrCanvas('xyh-register:' + invite);
        inviteResult.replaceChildren(
          el('div', { class: 'cloud-qr-box' }, [qr]),
          el('div', { class: 'cloud-recovery-card' }, [
            el('div', { class: 'cloud-recovery-code', text: invite }),
            createButton({
              label: '复制邀请码',
              variant: 'secondary',
              onClick: async () => {
                await navigator.clipboard.writeText(invite);
                toast('邀请码已复制');
              },
            }),
          ]),
        );
      },
      'secondary',
      setStatus,
    );

    const sheet = openBottomSheet({
      label: '注册与验证管理',
      content: [
        el('div', { class: 'cloud-sheet-body' }, [
          el('div', { class: 'cloud-sheet-head' }, [
            el('h2', { class: 'cloud-sheet-title', text: '注册与验证管理' }),
            createButton({ label: '关闭', variant: 'text', onClick: () => sheet.close() }),
          ]),
          el('div', { class: 'cloud-sheet-card' }, [
            el('label', { class: 'cloud-sheet-row' }, [
              el('span', { class: 'cloud-sheet-row-copy' }, [
                el('span', { class: 'cloud-sheet-row-title', text: '允许新账号注册' }),
                el('span', { class: 'cloud-sheet-row-sub', text: '关闭后暂停新用户注册，已有账号不受影响' }),
              ]),
              registerSwitch,
            ]),
            el('label', { class: 'cloud-sheet-row' }, [
              el('span', { class: 'cloud-sheet-row-copy' }, [
                el('span', { class: 'cloud-sheet-row-title', text: '注册需要邮箱验证' }),
                el('span', { class: 'cloud-sheet-row-sub', text: '默认开启，通过 6 位邮箱验证码校验注册' }),
              ]),
              emailVerifySwitch,
            ]),
            el('label', { class: 'cloud-sheet-row' }, [
              el('span', { class: 'cloud-sheet-row-copy' }, [
                el('span', { class: 'cloud-sheet-row-title', text: '注册需要邀请码' }),
                el('span', { class: 'cloud-sheet-row-sub', text: '默认关闭；开启后新账号注册必须输入邀请码' }),
              ]),
              inviteSwitch,
            ]),
          ]),
          policyNote,
          status,
          el('p', { class: 'cloud-sheet-group-title', text: '生成注册邀请码（按需使用）' }),
          el('div', { class: 'cloud-card' }, [
            el('div', { class: 'cloud-field' }, [
              el('span', { class: 'cloud-field-label', text: '有效天数' }),
              days.root,
            ]),
            el('div', { class: 'cloud-field' }, [
              el('span', { class: 'cloud-field-label', text: '可用次数' }),
              uses.root,
            ]),
            generateBtn,
            inviteResult,
          ]),
        ]),
      ],
    });
    void loadPolicy();
  };

  const openSignOutSheet = () => {
    const status = el('p', { class: 'cloud-status-msg', role: 'status' });
    const setStatus = (msg: string, tone: 'error' | 'ok' | 'default' = 'default') => {
      status.textContent = msg;
      status.className = tone === 'default' ? 'cloud-status-msg' : `cloud-status-msg is-${tone}`;
    };
    const sheet = openBottomSheet({
      label: '退出登录',
      content: [
        el('div', { class: 'cloud-sheet-body' }, [
          el('h2', { class: 'cloud-sheet-title', text: '确认退出登录？' }),
          el('p', {
            class: 'cloud-hint-text',
            text: '本机的用药记录会完整保留，不会丢失。离线状态下退出后，建议在其他已登录设备撤销本机授权。',
          }),
          status,
          makeActionButton(
            '确认退出',
            async () => {
              await request('revoke').catch(() => {});
              await clearSession();
              sheet.close();
              toast('已退出登录');
              onChange();
            },
            'primary',
            setStatus,
          ),
          createButton({ label: '取消', variant: 'text', onClick: () => sheet.close() }),
        ]),
      ],
    });
  };

  const openDeleteAccountSheet = () => {
    const status = el('p', { class: 'cloud-status-msg', role: 'status' });
    const setStatus = (msg: string, tone: 'error' | 'ok' | 'default' = 'default') => {
      status.textContent = msg;
      status.className = tone === 'default' ? 'cloud-status-msg' : `cloud-status-msg is-${tone}`;
    };
    const accountField = createTextField({
      label: '确认当前账号',
      placeholder: `请输入「${session.username}」确认`,
      inputMode: 'email',
    });
    const passwordField = createTextField({
      label: '当前密码',
      placeholder: '请输入当前账号密码',
      password: true,
      autocomplete: 'current-password',
    });
    const sheet = openBottomSheet({
      label: '注销云端账号',
      content: [
        el('div', { class: 'cloud-sheet-body' }, [
          el('div', { class: 'cloud-sheet-head' }, [
            el('h2', { class: 'cloud-sheet-title', text: '注销云端账号' }),
            createButton({ label: '取消', variant: 'text', onClick: () => sheet.close() }),
          ]),
          el('div', { class: 'cloud-banner is-danger' }, [
            el('span', { class: 'cloud-banner-icon', 'aria-hidden': 'true' }, [icon('warn')]),
            el('span', {
              text: '注销将永久删除云端所有同步记录与加密备份，解散您创建的家庭，并退出所有设备。此操作无法撤销。',
            }),
          ]),
          el('p', {
            class: 'cloud-hint-text',
            text: '本机药箱数据仍会保留。若计划更换新账号，请先导出备份并清除本机应用数据。',
          }),
          accountField.root,
          passwordField.root,
          status,
          makeActionButton(
            '永久注销账号',
            async () => {
              await deleteAccount(session, accountField.input.value.trim(), passwordField.input.value);
              sheet.close();
              toast('云端账号已注销');
              onChange();
            },
            'danger',
            setStatus,
          ),
        ]),
      ],
    });
  };

  const rows: HTMLElement[] = [
    createSettingsNavRow({
      title: '登录设备与扫码授权',
      iconName: 'devices',
      chip: { text: '管理', tone: 'muted' },
      testId: 'cloud-row-devices',
      onClick: openDevicesSheet,
    }).element,
    createSettingsNavRow({
      title: '更换密码与恢复码',
      iconName: 'lock',
      chip: { text: '安全', tone: 'muted' },
      testId: 'cloud-row-rotate',
      onClick: openRotateCredentialsSheet,
    }).element,
  ];

  if (session.admin) {
    rows.push(
      createSettingsNavRow({
        title: '注册与验证管理',
        iconName: 'gear',
        chip: { text: '管理员', tone: 'info' },
        testId: 'cloud-row-admin',
        onClick: openAdminPolicySheet,
      }).element,
    );
  }

  const securityGroup = createSettingsNavGroup('账号与安全', 'shield', rows);
  const footerActions = el('div', { class: 'cloud-footer-actions' }, [
    createButton({ label: '退出登录', variant: 'secondary', onClick: openSignOutSheet }),
    createButton({ label: '注销云端账号', variant: 'text', onClick: openDeleteAccountSheet }),
  ]);

  return { securityGroup, footerActions };
}

/** 兼容导出：按当前登录态渲染账号区 */
export async function renderAuthPanel(host: HTMLElement, onChange: () => void, signal?: AbortSignal) {
  const session = await getSession();
  if (!session) {
    await renderUnauthenticatedPanel(host, onChange, signal);
    return;
  }
  const { securityGroup, footerActions } = createAccountSecuritySections(session, onChange);
  host.replaceChildren(securityGroup, footerActions);
}
