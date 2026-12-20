import { Capacitor } from '@capacitor/core';
import { KeychainAccess, SecureStorage } from '@aparajita/capacitor-secure-storage';
import { initializeSecretStore } from '../ai/secretStore';
import { api } from './api';

interface Secrets { key: string; privateKey: string }
interface Account { id: string; username: string; admin: boolean; publicKey: string }
interface AuthResult extends Account { wrapped: string }
export interface Session extends Account, Secrets { token: string }
const storage = 'cloud-account-v1';
const deviceIdKey = 'medbox.cloud.device-id.v1';
const ownerKey = 'medbox.sync.owner';
const ownerName = 'medbox.sync.ownerName';
const ownerMismatch = '本机药箱已关联其他账号。请登录原账号，或使用另一台设备。';
const encoder = new TextEncoder();
const ecdh = { name: 'ECDH', namedCurve: 'P-256' };
let fallbackDeviceId = '';

export function getCloudDeviceId(): string {
  try {
    const existing = localStorage.getItem(deviceIdKey)?.trim();
    if (existing && /^[A-Za-z0-9._-]{8,80}$/.test(existing)) return existing;
    const generated = crypto.randomUUID();
    localStorage.setItem(deviceIdKey, generated);
    return generated;
  } catch {
    if (!fallbackDeviceId) fallbackDeviceId = crypto.randomUUID();
    return fallbackDeviceId;
  }
}

function device(): string {
  if (Capacitor.isNativePlatform()) {
    try {
      const custom = localStorage.getItem('medbox.lan-sync.device-name.v1')?.trim();
      if (custom) return custom.replaceAll(':', ' ').slice(0, 50);
    } catch {
      /* ignore */
    }
    const ua = typeof navigator !== 'undefined' ? navigator.userAgent : '';
    const modelMatch = /Android [^;]+;\s*([^;)]+?)(?:\s+Build\/|\))/i.exec(ua);
    const model = modelMatch?.[1]?.trim();
    if (model && model.length >= 2 && model !== 'K' && model !== 'Mobile') {
      return (`Android · ${model}`).replaceAll(':', ' ').slice(0, 50);
    }
    return 'Android 小药盒';
  }
  const ua = typeof navigator !== 'undefined' ? navigator.userAgent : '';
  const os = /Windows/i.test(ua)
    ? 'Windows'
    : /iPhone|iPad|iPod/i.test(ua)
      ? 'iOS'
      : /Android/i.test(ua)
        ? 'Android'
        : /Mac OS X|Macintosh/i.test(ua)
          ? 'macOS'
          : /Linux/i.test(ua)
            ? 'Linux'
            : '';
  const browser = /Edg\//i.test(ua)
    ? 'Edge'
    : /OPR\/|Opera/i.test(ua)
      ? 'Opera'
      : /Firefox\//i.test(ua)
        ? 'Firefox'
        : /Chrome\/|CriOS/i.test(ua)
          ? 'Chrome'
          : /Safari\//i.test(ua)
            ? 'Safari'
            : '浏览器';
  return (os ? `${os} · ${browser}` : browser).replaceAll(':', ' ').slice(0, 50);
}

export async function getSession(): Promise<Session | null> {
  let raw;
  if (Capacitor.isNativePlatform()) {
    await initializeSecretStore();
    raw = await SecureStorage.get(storage, false);
  } else {
    raw = sessionStorage.getItem(storage);
  }
  if (typeof raw !== 'string' || !raw) return null;
  const account = JSON.parse(raw) as Session;
  const owner = localStorage.getItem(ownerKey);
  return owner && owner !== account.id ? null : account;
}

export async function clearSession() {
  if (Capacitor.isNativePlatform()) {
    await initializeSecretStore();
    await SecureStorage.remove(storage);
  } else {
    sessionStorage.removeItem(storage);
  }
}

function encode(value: ArrayBuffer | Uint8Array) {
  return btoa(String.fromCharCode(...new Uint8Array(value))).replaceAll('+', '-').replaceAll('/', '_').replace(/=+$/, '');
}

function decode(value: string) {
  return Uint8Array.from(atob(value.replaceAll('-', '+').replaceAll('_', '/')), c => c.charCodeAt(0));
}

export function randomSecret() {
  return encode(crypto.getRandomValues(new Uint8Array(32)));
}

async function hash(value: string) {
  return encode(await crypto.subtle.digest('SHA-256', encoder.encode(value)));
}

export async function sharedKey(publicKey: string, privateKey: string) {
  const remote = await crypto.subtle.importKey('raw', decode(publicKey), ecdh, false, []);
  const local = await crypto.subtle.importKey('pkcs8', decode(privateKey), ecdh, false, ['deriveBits']);
  const bits = await crypto.subtle.deriveBits({ name: 'ECDH', public: remote }, local, 256);
  return encode(await crypto.subtle.digest('SHA-256', bits));
}

async function credentials(username: string, password: string) {
  if (password.length < 10 || password.length > 128) throw new Error('密码长度为 10 至 128 位。');
  const source = await crypto.subtle.importKey('raw', encoder.encode(password), 'PBKDF2', false, ['deriveBits']);
  const bits = await crypto.subtle.deriveBits({
    name: 'PBKDF2', hash: 'SHA-256', salt: encoder.encode('xyh.cloud.v1:' + username), iterations: 600000,
  }, source, 256);
  const wrapping = encode(bits);
  return { wrapping, proof: await hash('login:' + wrapping) };
}

async function wrap(secret: string, value: Secrets) {
  const key = await crypto.subtle.importKey('raw', decode(secret), 'AES-GCM', false, ['encrypt']);
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const body = encoder.encode(JSON.stringify({ key: value.key, privateKey: value.privateKey }));
  const ciphertext = await crypto.subtle.encrypt({ name: 'AES-GCM', iv }, key, body);
  return encode(iv) + '.' + encode(ciphertext);
}

async function unwrap(secret: string, box: string): Promise<Secrets> {
  const [iv, ciphertext] = box.split('.');
  if (!iv || !ciphertext) throw new Error('密钥格式错误。');
  const key = await crypto.subtle.importKey('raw', decode(secret), 'AES-GCM', false, ['decrypt']);
  const result = await crypto.subtle.decrypt({ name: 'AES-GCM', iv: decode(iv) }, key, decode(ciphertext));
  return JSON.parse(new TextDecoder().decode(result));
}

async function save(account: AuthResult, token: string, wrapping: string) {
  const { id, username, publicKey, admin } = account;
  async function persist() {
    const secrets = await unwrap(wrapping, account.wrapped);
    // This device has a single local medicine database shared by all tabs.
    const owner = localStorage.getItem(ownerKey);
    if (owner && owner !== id) throw new Error(ownerMismatch);
    localStorage.setItem(ownerKey, id);
    localStorage.setItem(ownerName, username);
    const raw = JSON.stringify({ id, username, publicKey, admin: Boolean(admin), token, ...secrets });
    if (Capacitor.isNativePlatform()) {
      await initializeSecretStore();
      await SecureStorage.set(storage, raw, false, false, KeychainAccess.whenUnlockedThisDeviceOnly);
    } else {
      sessionStorage.setItem(storage, raw);
    }
  }
  try {
    if (navigator.locks) await navigator.locks.request(ownerKey, persist);
    else await persist();
  } catch (failure) {
    await api('/auth/revoke', {}, token).catch(() => {});
    throw failure;
  }
}

function checkOwner(username: string, registering = false) {
  const previousName = localStorage.getItem(ownerName);
  if (localStorage.getItem(ownerKey) && (registering || (previousName && previousName !== username))) {
    throw new Error(ownerMismatch);
  }
}

export async function deleteAccount(session: Session, username: string, password: string) {
  const account = normalizeAccount(username);
  if (account !== session.username) throw new Error('请完整输入当前账号的邮箱或用户名。');
  const { proof } = await credentials(account, password);
  await api('/auth/delete', { username: account, proof, confirm: true }, session.token);
  await clearSession();
}

export interface RegistrationPolicy {
  registerEnabled: boolean;
  emailVerify: boolean;
  inviteRequired: boolean;
}

export function normalizeAccount(raw: string): string {
  const trimmed = raw.trim();
  return trimmed.includes('@') ? trimmed.toLowerCase() : trimmed;
}

export async function getRegistrationPolicy(): Promise<RegistrationPolicy> {
  try {
    const result = await api<Partial<RegistrationPolicy>>('/auth/policy', {});
    return {
      registerEnabled: result.registerEnabled !== false,
      emailVerify: result.emailVerify !== false,
      inviteRequired: result.inviteRequired === true,
    };
  } catch {
    return { registerEnabled: true, emailVerify: true, inviteRequired: false };
  }
}

export async function sendEmailCode(email: string): Promise<{ ok: true; cooldown: number; expiresIn: number }> {
  return api<{ ok: true; cooldown: number; expiresIn: number }>('/auth/send-code', {
    email: email.trim().toLowerCase(),
  });
}

export function getBoundOwnerName(): string | null {
  try {
    if (!localStorage.getItem(ownerKey)) return null;
    return localStorage.getItem(ownerName) || null;
  } catch {
    return null;
  }
}

export async function signIn(
  username: string,
  password: string,
  registration?: { recoveryCode: string; emailCode?: string; invite?: string },
) {
  const account = normalizeAccount(username);
  checkOwner(account, Boolean(registration));
  const { proof, wrapping } = await credentials(account, password);
  const token = randomSecret();
  const params = { username: account, proof, token, device: device(), deviceId: getCloudDeviceId() };
  if (!registration) {
    await save(await api<AuthResult>('/auth/login', params), token, wrapping);
    return;
  }
  const pair = await crypto.subtle.generateKey(ecdh, true, ['deriveBits']);
  const secrets = { key: randomSecret(), privateKey: encode(await crypto.subtle.exportKey('pkcs8', pair.privateKey)) };
  const invite = registration.invite?.trim();
  const emailCode = registration.emailCode?.trim();
  const result = await api<AuthResult>('/auth/register', {
    ...params,
    ...(invite ? { invite } : {}),
    ...(emailCode ? { emailCode } : {}),
    publicKey: encode(await crypto.subtle.exportKey('raw', pair.publicKey)),
    wrapped: await wrap(wrapping, secrets),
    recovery: await hash('recover:' + registration.recoveryCode),
    recoveryBox: await wrap(registration.recoveryCode, secrets),
  });
  await save(result, token, wrapping);
}

export async function rotateCredentials(session: Session, password: string, recoveryCode: string) {
  const { wrapping, proof } = await credentials(session.username, password);
  await api('/auth/rotate', {
    proof,
    wrapped: await wrap(wrapping, session),
    recovery: await hash('recover:' + recoveryCode),
    recoveryBox: await wrap(recoveryCode, session),
  }, session.token);
  await clearSession();
  await signIn(session.username, password);
}

export async function resetPassword(username: string, password: string, recoveryCode: string) {
  const account = normalizeAccount(username);
  checkOwner(account);
  const { wrapping, proof } = await credentials(account, password);
  const recovery = await hash('recover:' + recoveryCode);
  const box = await api<{ wrapped: string }>('/auth/recover', { username: account, recovery });
  const secrets = await unwrap(recoveryCode, box.wrapped);
  await api('/auth/reset', { username: account, recovery, proof, wrapped: await wrap(wrapping, secrets) });
  await signIn(account, password);
}

export interface ParsedLoginQr {
  issued: number;
  digest: string;
  secret: string;
  deviceName: string;
  deviceId: string;
}

export function parseLoginQr(qr: string): ParsedLoginQr {
  const [prefix, issuedRaw, digest, secret, deviceNameRaw, deviceIdRaw = ''] = qr.split(':');
  const issued = Number(issuedRaw);
  const age = Date.now() - issued;
  if (
    prefix !== 'xyh-login'
    || !Number.isFinite(age)
    || age < -30000
    || age > 120000
    || !digest
    || !/^[\w-]{43}$/.test(digest)
    || !secret
    || !/^[\w-]{43}$/.test(secret)
  ) {
    throw new Error('登录码无效或已过期，请重新生成登录码。');
  }
  const deviceName = (deviceNameRaw || '新设备').trim().slice(0, 50) || '新设备';
  const deviceId = /^[A-Za-z0-9._-]{8,80}$/.test(deviceIdRaw.trim()) ? deviceIdRaw.trim() : '';
  return { issued, digest, secret, deviceName, deviceId };
}

export interface LoginTicket {
  qr: string;
  expiresAt: number;
  tryClaim: () => Promise<'claimed' | 'pending'>;
  claim: () => Promise<void>;
}

// Only the digest of the new device's bearer is visible to the approving phone.
export async function loginTicket(): Promise<LoginTicket> {
  const token = randomSecret();
  const secret = randomSecret();
  const issued = Date.now();
  const deviceName = device();
  const deviceId = getCloudDeviceId();
  const qr = ['xyh-login', issued, await hash(token), secret, deviceName, deviceId].join(':');
  let claimed = false;
  const tryClaim = async (): Promise<'claimed' | 'pending'> => {
    if (claimed) return 'claimed';
    const account = await api<AuthResult | { pending: true }>(
      '/auth/claim',
      { device: deviceName, deviceId },
      token,
    );
    if ('pending' in account) return 'pending';
    claimed = true;
    await save(account, token, secret);
    return 'claimed';
  };
  return {
    qr,
    expiresAt: issued + 120_000,
    tryClaim,
    async claim() {
      const result = await tryClaim();
      if (result !== 'claimed') throw new Error('请先在已登录手机上确认授权。');
    },
  };
}

export async function approveDevice(session: Session, qr: string) {
  const { digest, secret, deviceName, deviceId } = parseLoginQr(qr);
  await api(
    '/auth/approve',
    {
      digest,
      device: deviceName,
      ...(deviceId ? { deviceId } : {}),
      wrapped: await wrap(secret, session),
    },
    session.token,
  );
}
