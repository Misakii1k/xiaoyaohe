// 启动 APP 后按本机设置的间隔在局域网轮询做数据同步。
// 依赖保活（KeepAliveService）让 WebView 与本定时器在后台存活。
//
// 模型：
// - 首次手动扫码配对成功后，双方交换 localAutoIdentity（固定 port + 长期 secret/sessionId）与使用人身份。
// - 开启自动同步后：先串行完成首轮主动 join，再在固定端口常驻 host，彻底避免单会话锁竞态。
// - 同一时刻原生 LanSync 只允许一个会话，所以 join 前会短暂停 host，join 完再恢复。
// - 自动同步与一键同步一律按条目智能合并，绝不自动整库覆盖；DHCP 换 IP 时自动通过 UDP 广播找回。
import { encodeLanSyncInvitation } from './invitation';
import { joinLanSyncHost, startLanSyncHost, getLanSyncDeviceName } from './session';
import { isLanAllowRemoteOverwrite } from './policy';
import {
  decodePairingSecret,
  getOrCreateLocalAutoIdentity,
  listKnownPeers,
  rememberPeer,
  type KnownPeer,
} from './knownPeers';
import { discoverLanSyncPeers, isLanSyncAvailable } from './nativeTransport';
import { notifyIfUpdateAvailable, startServingInstalledApk } from './apkTransport';
import { reportSilentFailure } from '../../app/diagnostics';

const AUTO_KEY = 'medbox.lan-sync.auto.v1';
const AUTO_SILENT_KEY = 'medbox.lan-sync.auto-silent.v1';
const INTERVAL_KEY = 'medbox.lan-sync.interval-minutes.v1';
const DEFAULT_INTERVAL_MINUTES = 10;
// WebView 定时器的毫秒延迟不可超过有符号 32 位整数。
export const MAX_INTERVAL_MINUTES = Math.floor(0x7fffffff / 60_000);
const PEER_CONNECT_TIMEOUT_MS = 12_000;
const HOST_RESTART_DELAY_MS = 2_000;
const HOST_RESTART_DELAY_MAX_MS = 30_000;
const DISCOVER_TIMEOUT_MS = 1_800;
/** 当 allowRemoteOverwrite=false 且 host 想做 overwrite-local 时，session.ts 抛出的文案片段。 */
const OVERWRITE_REFUSED_MARKER = '未开启「允许被覆盖」';

let pollTimer: number | null = null;
let hostLoopActive = false;
let hostClose: (() => Promise<void>) | null = null;
let joinRunning = false;
let apkServerStarted = false;

export function getAutoSyncIntervalMinutes(): number {
  try {
    const value = Number(localStorage.getItem(INTERVAL_KEY));
    if (Number.isInteger(value) && value >= 1 && value <= MAX_INTERVAL_MINUTES) return value;
  } catch {
    // 本地存储不可用时按默认间隔轮询。
  }
  return DEFAULT_INTERVAL_MINUTES;
}

function schedulePolling(minutes: number): void {
  if (pollTimer != null) window.clearInterval(pollTimer);
  pollTimer = window.setInterval(() => { void runAutoJoin(); }, minutes * 60_000);
}

export function setAutoSyncIntervalMinutes(value: number): number {
  const minutes = Number.isFinite(value)
    ? Math.min(MAX_INTERVAL_MINUTES, Math.max(1, Math.round(value)))
    : DEFAULT_INTERVAL_MINUTES;
  if (minutes === getAutoSyncIntervalMinutes()) return minutes;
  localStorage.setItem(INTERVAL_KEY, String(minutes));
  // 修改间隔只重排现有轮询，不开启同步、不打断正在进行的会话。
  if (pollTimer != null) schedulePolling(minutes);
  return minutes;
}

export function isAutoSyncEnabled(): boolean {
  try {
    return localStorage.getItem(AUTO_KEY) === '1';
  } catch {
    return false;
  }
}

export function setAutoSyncEnabled(enabled: boolean): void {
  try {
    localStorage.setItem(AUTO_KEY, enabled ? '1' : '0');
  } catch {
    /* ignore */
  }
  if (enabled) startAutoSync();
  else stopAutoSync();
}

/**
 * 静默模式开关（默认开）。
 * - 开：自动同步按智能合并执行，无需打断弹窗。
 * - 关：若旧版对端尝试发起整库覆盖，将拒绝并跳过本次同步，交由手动同步确认。
 */
export function isLanAutoSyncSilent(): boolean {
  try {
    const raw = localStorage.getItem(AUTO_SILENT_KEY);
    if (raw === null) return true; // 默认静默
    return raw === '1';
  } catch {
    return true;
  }
}

export function setLanAutoSyncSilent(enabled: boolean): void {
  try {
    localStorage.setItem(AUTO_SILENT_KEY, enabled ? '1' : '0');
  } catch {
    /* ignore */
  }
}

/** 启动自动轮询 + 常驻 host（串行启动避免单会话竞态）。开关关闭时 no-op。 */
export function startAutoSync(): void {
  if (!isAutoSyncEnabled()) return;
  if (!isLanSyncAvailable()) return;
  if (pollTimer == null) {
    schedulePolling(getAutoSyncIntervalMinutes());
    // 先尝试一次主动同步，完成后再开启常驻 host，避免刚启动就触发 SESSION_ACTIVE
    void runAutoJoin().finally(() => {
      if (isAutoSyncEnabled() && !hostLoopActive && !joinRunning) {
        void ensurePersistentHost();
      }
    });
    return;
  }
  if (!joinRunning) {
    void ensurePersistentHost();
  }
}

export function stopAutoSync(): void {
  if (pollTimer != null) {
    window.clearInterval(pollTimer);
    pollTimer = null;
  }
  hostLoopActive = false;
  apkServerStarted = false;
  const close = hostClose;
  hostClose = null;
  if (close) void close().catch(() => undefined);
}

/**
 * 暂停常驻 host，供手动同步（显示连接码 / 扫一扫）使用。
 * 原生 LanSync 同一时刻只允许一个会话；若不暂停，手动同步会被
 * reject 为 SESSION_ACTIVE，错误文案会被误报为「Wi-Fi 不允许互联」。
 *
 * 返回一个 resume 函数：手动同步结束后调用，恢复常驻 host。
 */
export async function pausePersistentHost(): Promise<() => void> {
  const wasHosting = hostLoopActive;
  hostLoopActive = false;
  const close = hostClose;
  hostClose = null;
  if (close) await close().catch(() => undefined);
  return () => {
    if (wasHosting && isAutoSyncEnabled() && !hostLoopActive) {
      void ensurePersistentHost();
    }
  };
}

export type PeerSyncOutcome = 'joined' | 'failed' | 'skipped';

export interface ManualJoinSummary {
  joined: number;
  failed: number;
  skipped: number;
}

/**
 * 立即触发一次对所有已配对 peer 的同步（手动一键同步入口）。
 * - 不要求 autoSync 开关打开；只要 LAN 可用且有 knownPeers 就执行。
 * - 复用 runAutoJoin 的互斥机制；若已在执行中则返回全 0。
 * - 返回 { joined, failed, skipped } 摘要，调用方可据此 toast。
 */
export async function triggerManualJoinAll(): Promise<ManualJoinSummary> {
  return performJoinRound(false);
}

async function runAutoJoin(): Promise<void> {
  await performJoinRound(true);
}

async function performJoinRound(requireAutoEnabled: boolean): Promise<ManualJoinSummary> {
  if (joinRunning) return { joined: 0, failed: 0, skipped: 0 };
  if (requireAutoEnabled && !isAutoSyncEnabled()) return { joined: 0, failed: 0, skipped: 0 };
  if (!isLanSyncAvailable()) return { joined: 0, failed: 0, skipped: 0 };
  const peers = listKnownPeers();
  if (peers.length === 0) return { joined: 0, failed: 0, skipped: 0 };
  joinRunning = true;
  // 原生同一时刻只能有一个会话：join 前停 host，结束后再开
  const wasHosting = hostLoopActive;
  hostLoopActive = false;
  const close = hostClose;
  hostClose = null;
  if (close) await close().catch(() => undefined);
  let joined = 0;
  let failed = 0;
  let skipped = 0;
  try {
    for (const peer of peers) {
      const outcome = await tryJoinPeerWithRediscovery(peer).catch<PeerSyncOutcome>((error) => {
        reportSilentFailure('lan.auto-join', error);
        return 'failed';
      });
      if (outcome === 'joined') joined += 1;
      else if (outcome === 'skipped') skipped += 1;
      else failed += 1;
    }
    // 一轮同步结束后检查是否有可用更新（24h 内不重复通知）
    if (joined > 0) void notifyIfUpdateAvailable().catch(() => undefined);
  } finally {
    joinRunning = false;
    if (wasHosting && isAutoSyncEnabled()) void ensurePersistentHost();
  }
  return { joined, failed, skipped };
}

async function tryJoinPeerWithRediscovery(peer: KnownPeer): Promise<PeerSyncOutcome> {
  try {
    return await tryJoinPeer(peer);
  } catch (firstError) {
    // 尝试通过局域网 UDP 广播找回因 DHCP 换 IP 而失联的已配对设备
    if (typeof discoverLanSyncPeers !== 'function') throw firstError;
    const discovered = await discoverLanSyncPeers(DISCOVER_TIMEOUT_MS).catch(() => []);
    const matched = discovered.find((item) => item.deviceId === peer.deviceId);
    if (!matched || (matched.host === peer.host && matched.port === peer.port)) {
      throw firstError;
    }
    const relocatedPeer: KnownPeer = {
      ...peer,
      host: matched.host,
      port: matched.port,
      lastSeenAt: Date.now(),
    };
    rememberPeer(relocatedPeer);
    return tryJoinPeer(relocatedPeer);
  }
}

async function tryJoinPeer(peer: KnownPeer): Promise<PeerSyncOutcome> {
  const secret = decodePairingSecret(peer.pairingSecretB64);
  const invitation = encodeLanSyncInvitation({
    host: peer.host,
    port: peer.port,
    sessionId: peer.pairingSessionId,
    expiresAt: Date.now() + 120_000,
    secret,
  });
  const controller = new AbortController();
  const timeout = window.setTimeout(() => controller.abort(), PEER_CONNECT_TIMEOUT_MS);
  // 静默模式关闭时：本机不再允许被旧版 host 整库覆盖（allowRemoteOverwrite=false）。
  const allowOverwrite = isLanAllowRemoteOverwrite() && isLanAutoSyncSilent();
  try {
    await joinLanSyncHost(invitation.uri, {
      signal: controller.signal,
      deviceName: getLanSyncDeviceName(),
      allowRemoteOverwrite: allowOverwrite,
      syncOptions: {
        reminderPeriods: true,
        ...(peer.shareInventory ? { inventory: true } : {}),
      },
      choosePolicy: async () => ({
        policy: 'merge',
        shareInventory: Boolean(peer.shareInventory),
      }),
    });
    rememberPeer({ ...peer, lastSeenAt: Date.now() });
    return 'joined';
  } catch (error) {
    if (!isLanAutoSyncSilent()) {
      const msg = error instanceof Error ? error.message : '';
      if (msg.includes(OVERWRITE_REFUSED_MARKER)) return 'skipped';
    }
    throw error;
  } finally {
    window.clearTimeout(timeout);
  }
}

/**
 * 常驻 host：用本机 localAutoIdentity 在固定端口监听。
 * 单次 session 结束后（对方 join 完成或超时）稍等再开下一轮。
 * 自动同步永远采用智能合并，避免在无人值守时覆盖数据。
 */
async function ensurePersistentHost(): Promise<void> {
  if (hostLoopActive) return;
  if (!isAutoSyncEnabled() || !isLanSyncAvailable()) return;
  hostLoopActive = true;
  let retryDelayMs = HOST_RESTART_DELAY_MS;
  while (hostLoopActive && isAutoSyncEnabled()) {
    try {
      const identity = getOrCreateLocalAutoIdentity();
      const secret = decodePairingSecret(identity.secretB64);
      const session = await startLanSyncHost({
        deviceName: getLanSyncDeviceName(),
        allowRemoteOverwrite: isLanAllowRemoteOverwrite(),
        syncOptions: { reminderPeriods: true },
        choosePolicy: async (input) => ({
          policy: 'merge',
          shareInventory: Boolean(input.knownShareInventory),
        }),
        port: identity.port,
        invitationOverride: {
          sessionId: identity.sessionId,
          secret,
          lifetimeMs: 120_000,
        },
      });
      hostClose = session.close;
      // 仅首次启动 APK 分发服务，避免每 120s 重启打断正在下载 APK 的对端设备
      if (!apkServerStarted) {
        apkServerStarted = true;
        void startServingInstalledApk().catch(() => { apkServerStarted = false; });
      }
      await session.completion.catch(() => undefined);
      hostClose = null;
      retryDelayMs = HOST_RESTART_DELAY_MS;
    } catch (error) {
      reportSilentFailure('lan.persistent-host', error);
      console.warn('LAN 常驻 host 启动失败，稍后重试：', error);
    }
    if (!hostLoopActive || !isAutoSyncEnabled()) break;
    await sleep(retryDelayMs);
    retryDelayMs = Math.min(retryDelayMs * 2, HOST_RESTART_DELAY_MAX_MS);
  }
  hostLoopActive = false;
}

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => { window.setTimeout(resolve, ms); });
}
