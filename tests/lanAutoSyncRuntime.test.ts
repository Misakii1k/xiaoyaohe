import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  getAutoSyncIntervalMinutes, setAutoSyncEnabled, setAutoSyncIntervalMinutes,
  startAutoSync, stopAutoSync,
} from '../src/sync/lan/autoSync';
import { listKnownPeers } from '../src/sync/lan/knownPeers';
import { isLanSyncAvailable } from '../src/sync/lan/nativeTransport';

// Count polling rounds at the peer lookup, without opening real LAN sessions.
vi.mock('../src/sync/lan/knownPeers', () => ({
  listKnownPeers: vi.fn(() => []),
  getOrCreateLocalAutoIdentity: () => ({}),
  decodePairingSecret: () => new Uint8Array(),
}));
vi.mock('../src/sync/lan/nativeTransport', () => ({ isLanSyncAvailable: vi.fn(() => true) }));
vi.mock('../src/sync/lan/policy', () => ({ isLanAllowRemoteOverwrite: () => false }));
vi.mock('../src/sync/lan/apkTransport', () => ({ startServingInstalledApk: async () => {} }));
vi.mock('../src/sync/lan/session', () => ({
  getLanSyncDeviceName: () => 'test',
  startLanSyncHost: async () => {
    let finish!: () => void;
    const completion = new Promise<void>((resolve) => { finish = resolve; });
    return { completion, close: async () => finish() };
  },
}));

const minute = 60_000;

describe('LAN automatic polling', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.stubGlobal('window', globalThis);
    const storage = new Map<string, string>();
    vi.stubGlobal('localStorage', {
      getItem: (key: string) => storage.get(key) ?? null,
      setItem: (key: string, value: string) => storage.set(key, value),
    });
  });

  afterEach(async () => {
    stopAutoSync();
    await vi.advanceTimersByTimeAsync(0);
    vi.useRealTimers();
    vi.unstubAllGlobals();
    vi.clearAllMocks();
  });

  it('runs immediately, then every ten minutes even if startup is repeated', async () => {
    expect(getAutoSyncIntervalMinutes()).toBe(10);
    setAutoSyncEnabled(true);
    startAutoSync();
    expect(listKnownPeers).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(10 * minute - 1);
    expect(listKnownPeers).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(1);
    expect(listKnownPeers).toHaveBeenCalledTimes(2);
    await vi.advanceTimersByTimeAsync(10 * minute);
    expect(listKnownPeers).toHaveBeenCalledTimes(3);
  });

  it('replaces the old deadline, respects the one-minute minimum and stops on disable', async () => {
    setAutoSyncEnabled(true);
    await vi.advanceTimersByTimeAsync(9.5 * minute);
    expect(setAutoSyncIntervalMinutes(0)).toBe(1);
    await vi.advanceTimersByTimeAsync(minute - 1);
    expect(listKnownPeers).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(1);
    expect(listKnownPeers).toHaveBeenCalledTimes(2);
    setAutoSyncEnabled(false);
    await vi.advanceTimersByTimeAsync(11 * minute);
    expect(listKnownPeers).toHaveBeenCalledTimes(2);
    expect(vi.getTimerCount()).toBe(0);
  });

  it('saves the interval while disabled and reuses it after restart', async () => {
    setAutoSyncIntervalMinutes(3);
    startAutoSync();
    await vi.advanceTimersByTimeAsync(4 * minute);
    expect(listKnownPeers).not.toHaveBeenCalled();
    setAutoSyncEnabled(true);
    await vi.advanceTimersByTimeAsync(0);
    stopAutoSync();
    await vi.advanceTimersByTimeAsync(0);
    startAutoSync();
    await vi.advanceTimersByTimeAsync(3 * minute - 1);
    expect(listKnownPeers).toHaveBeenCalledTimes(2);
    await vi.advanceTimersByTimeAsync(1);
    expect(listKnownPeers).toHaveBeenCalledTimes(3);
  });

  it('does not schedule polling without native LAN support', () => {
    vi.mocked(isLanSyncAvailable).mockReturnValueOnce(false);
    setAutoSyncEnabled(true);
    expect(listKnownPeers).not.toHaveBeenCalled();
    expect(vi.getTimerCount()).toBe(0);
  });
});
