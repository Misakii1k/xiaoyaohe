import {
  Capacitor,
  registerPlugin,
  type PluginListenerHandle,
} from '@capacitor/core';

export type LanSyncNativeState = 'listening' | 'connecting' | 'connected' | 'closed' | 'error';

export interface LanSyncConnection {
  connectionId: string;
  host: string;
  port: number;
}

export interface LanSyncStateEvent {
  connectionId: string;
  state: LanSyncNativeState;
  host?: string;
  port?: number;
  code?: string;
}

export interface LanSyncFrameEvent {
  connectionId: string;
  data: string;
}

export interface LanSyncDiscoveredPeer {
  deviceId: string;
  host: string;
  port: number;
}

interface LanSyncPlugin {
  startHost(options?: { port?: number; deviceId?: string }): Promise<LanSyncConnection>;
  connect(options: { host: string; port: number }): Promise<LanSyncConnection>;
  send(options: { connectionId: string; data: string }): Promise<{ bytes: number }>;
  close(options: { connectionId: string }): Promise<{ closed: boolean }>;
  getLocalAddress(): Promise<{ host: string }>;
  discoverPeers?(options?: { timeoutMs?: number }): Promise<{ peers: LanSyncDiscoveredPeer[] }>;
  addListener(
    eventName: 'lanSyncState',
    listener: (event: LanSyncStateEvent) => void,
  ): Promise<PluginListenerHandle>;
  addListener(
    eventName: 'lanSyncFrame',
    listener: (event: LanSyncFrameEvent) => void,
  ): Promise<PluginListenerHandle>;
}

export interface LanSyncTransport {
  startHost(options?: { port?: number; deviceId?: string }): Promise<LanSyncConnection>;
  connect(options: { host: string; port: number }): Promise<LanSyncConnection>;
  send(options: { connectionId: string; data: string }): Promise<{ bytes: number }>;
  close(connectionId: string): Promise<boolean>;
  getLocalAddress?(): Promise<string | null>;
  discoverPeers?(options?: { timeoutMs?: number }): Promise<LanSyncDiscoveredPeer[]>;
  onState(listener: (event: LanSyncStateEvent) => void): Promise<() => Promise<void>>;
  onFrame(listener: (event: LanSyncFrameEvent) => void): Promise<() => Promise<void>>;
}

const plugin = registerPlugin<LanSyncPlugin>('LanSync');

export class NativeLanSyncTransport implements LanSyncTransport {
  async startHost(options?: { port?: number; deviceId?: string }): Promise<LanSyncConnection> {
    assertLanSyncAvailable();
    const payload: { port?: number; deviceId?: string } = {};
    if (options?.port != null) payload.port = options.port;
    if (options?.deviceId) payload.deviceId = options.deviceId;
    return Object.keys(payload).length > 0 ? plugin.startHost(payload) : plugin.startHost();
  }

  async connect(options: { host: string; port: number }): Promise<LanSyncConnection> {
    assertLanSyncAvailable();
    return plugin.connect(options);
  }

  async send(options: { connectionId: string; data: string }): Promise<{ bytes: number }> {
    assertLanSyncAvailable();
    return plugin.send(options);
  }

  async close(connectionId: string): Promise<boolean> {
    if (!isLanSyncAvailable()) return false;
    return (await plugin.close({ connectionId })).closed;
  }

  async getLocalAddress(): Promise<string | null> {
    if (!isLanSyncAvailable()) return null;
    try {
      const result = await plugin.getLocalAddress();
      return result.host || null;
    } catch {
      return null;
    }
  }

  async discoverPeers(options?: { timeoutMs?: number }): Promise<LanSyncDiscoveredPeer[]> {
    if (!isLanSyncAvailable() || typeof plugin.discoverPeers !== 'function') return [];
    try {
      const result = await plugin.discoverPeers(options);
      return Array.isArray(result?.peers) ? result.peers : [];
    } catch {
      return [];
    }
  }

  async onState(listener: (event: LanSyncStateEvent) => void): Promise<() => Promise<void>> {
    assertLanSyncAvailable();
    const handle = await plugin.addListener('lanSyncState', listener);
    return () => handle.remove();
  }

  async onFrame(listener: (event: LanSyncFrameEvent) => void): Promise<() => Promise<void>> {
    assertLanSyncAvailable();
    const handle = await plugin.addListener('lanSyncFrame', listener);
    return () => handle.remove();
  }
}

export async function discoverLanSyncPeers(timeoutMs = 1_500): Promise<LanSyncDiscoveredPeer[]> {
  if (!isLanSyncAvailable() || typeof plugin.discoverPeers !== 'function') return [];
  try {
    const result = await plugin.discoverPeers({ timeoutMs });
    return Array.isArray(result?.peers) ? result.peers : [];
  } catch {
    return [];
  }
}

export function isLanSyncAvailable(): boolean {
  try {
    return Capacitor.isNativePlatform() && Capacitor.isPluginAvailable('LanSync');
  } catch {
    return false;
  }
}

export function describeLanSyncTransportError(code?: string): string {
  switch (code) {
    case 'NO_LAN_ADDRESS':
      return '请先让手机连上 Wi-Fi，再试一次。';
    case 'CONNECT_TIMEOUT':
    case 'ACCEPT_TIMEOUT':
      return '没有连上。请确认两台手机用了同一个 Wi-Fi，再试一次。';
    case 'READ_TIMEOUT':
      return '等待时间太久，请让两台手机都停留在这个页面后重试。';
    case 'FRAME_TOO_LARGE':
      return '要传送的资料太多，请先减少旧记录后再试。';
    case 'SESSION_ACTIVE':
      return '自动同步正在占用连接，请稍等几秒再试。';
    default:
      return '当前 Wi-Fi 可能不允许手机互相连接，可以换一个网络后重试。';
  }
}

function assertLanSyncAvailable(): void {
  if (!isLanSyncAvailable()) {
    throw new Error('局域网家庭同步只能在 Android App 中使用。');
  }
}
