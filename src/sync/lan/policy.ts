import type { LanSyncSnapshot } from './entities';
import { listLogs, listMeds, listRules } from '../../db/local';
import {
  DEFAULT_USER_PROFILE_NAME,
  getActiveAvatarId,
  getUserProfileName,
  hasCustomUserProfileName,
} from '../../ui/avatars';

export type LanSyncPolicy = 'merge' | 'overwrite-local' | 'overwrite-remote';

export interface LanOwnerProfile {
  name: string;
  avatarId: string;
  isDefaultName?: boolean;
}

export interface LanOwnerComparison {
  status: 'same' | 'different' | 'unset';
  label: string;
  detail: string;
  suggestShareInventory: boolean;
}

export interface LanDeviceSummary {
  deviceId: string;
  deviceName: string;
  entryCount: number;
  medicationCount: number;
  withInventoryCount: number;
  /** Max hybrid clock across snapshot entries (vector-ish recency). */
  maxClock: number;
  /** Latest local mutation timestamp across meds/rules/logs. */
  dataUpdatedAt: number;
  inventoryHint: string;
  owner?: LanOwnerProfile;
}

export function getLocalOwnerProfile(): LanOwnerProfile {
  return {
    name: getUserProfileName(),
    avatarId: getActiveAvatarId(),
    isDefaultName: !hasCustomUserProfileName(),
  };
}

function isEffectiveDefaultName(owner?: LanOwnerProfile): boolean {
  if (!owner) return true;
  if (owner.isDefaultName) return true;
  const trimmed = owner.name.trim();
  return !trimmed || trimmed === DEFAULT_USER_PROFILE_NAME;
}

export function compareLanOwnerProfiles(
  local: LanOwnerProfile,
  remote?: LanOwnerProfile,
): LanOwnerComparison {
  if (!remote || isEffectiveDefaultName(local) || isEffectiveDefaultName(remote)) {
    return {
      status: 'unset',
      label: '未区分使用人',
      detail: '尚未在两台手机上设置使用人名称，默认各自保留独立库存；若共用同一药箱可手动开启。',
      suggestShareInventory: false,
    };
  }
  const sameName = local.name.trim().toLowerCase() === remote.name.trim().toLowerCase();
  if (sameName) {
    return {
      status: 'same',
      label: '同一使用人',
      detail: `两台手机使用人均为「${local.name.trim()}」，建议勾选共用药品库存。`,
      suggestShareInventory: true,
    };
  }
  return {
    status: 'different',
    label: '不同使用人',
    detail: `本机为「${local.name.trim()}」，对方为「${remote.name.trim()}」，默认各自保留独立库存。`,
    suggestShareInventory: false,
  };
}

export function summarizeLanSnapshot(
  snapshot: LanSyncSnapshot,
  device: { id: string; name: string },
  dataUpdatedAt: number,
  inventoryHint: string,
  owner?: LanOwnerProfile,
): LanDeviceSummary {
  let maxClock = 0;
  let medicationCount = 0;
  for (const entry of snapshot.entries) {
    if (entry.clock > maxClock) maxClock = entry.clock;
    if (entry.entityType === 'medication' && !entry.tombstone) medicationCount += 1;
  }
  return {
    deviceId: device.id,
    deviceName: device.name,
    entryCount: snapshot.entries.length,
    medicationCount,
    withInventoryCount: 0,
    maxClock,
    dataUpdatedAt,
    inventoryHint,
    ...(owner ? { owner } : {}),
  };
}

export async function buildLocalLanSummary(
  snapshot: LanSyncSnapshot,
  device: { id: string; name: string },
): Promise<LanDeviceSummary> {
  const [meds, rules, logs] = await Promise.all([
    listMeds(true),
    listRules(true),
    listLogs(),
  ]);
  let dataUpdatedAt = 0;
  let withInventory = 0;
  const inventoryBits: string[] = [];
  for (const med of meds) {
    if (med.updatedAt > dataUpdatedAt) dataUpdatedAt = med.updatedAt;
    if (med.deleted) continue;
    if (med.inventory) {
      withInventory += 1;
      if (inventoryBits.length < 3) {
        inventoryBits.push(`${med.name} ${med.inventory.remaining}${med.inventory.unit}`);
      }
    }
  }
  for (const rule of rules) {
    if (rule.updatedAt > dataUpdatedAt) dataUpdatedAt = rule.updatedAt;
  }
  for (const log of logs) {
    const ts = Math.max(log.updatedAt ?? 0, log.ackAt ?? 0);
    if (ts > dataUpdatedAt) dataUpdatedAt = ts;
  }
  const base = summarizeLanSnapshot(
    snapshot,
    device,
    dataUpdatedAt,
    inventoryBits.join(' · ') || '未填写库存',
    getLocalOwnerProfile(),
  );
  base.withInventoryCount = withInventory;
  return base;
}

/**
 * 推荐同步策略：
 * - 双方均有数据时一律推荐按条目「智能合并」（最安全，不丢失任何一方新增或打卡记录）。
 * - 仅当一侧完全为空、另一侧有数据时，推荐用有数据的一侧直接覆盖空设备。
 */
export function recommendLanPolicy(
  local: LanDeviceSummary,
  remote: LanDeviceSummary,
): LanSyncPolicy {
  if (local.entryCount === 0 && remote.entryCount > 0) return 'overwrite-remote';
  if (remote.entryCount === 0 && local.entryCount > 0) return 'overwrite-local';
  return 'merge';
}

export function policyLabel(policy: LanSyncPolicy): string {
  if (policy === 'overwrite-local') return '使用本机数据覆盖';
  if (policy === 'overwrite-remote') return '使用对方数据覆盖';
  return '按条目合并';
}

const MULTI_KEY = 'medbox.lan-sync.allow-overwrite.v1';

export function isLanAllowRemoteOverwrite(): boolean {
  try {
    return localStorage.getItem(MULTI_KEY) === '1';
  } catch {
    return false;
  }
}

export function setLanAllowRemoteOverwrite(enabled: boolean): void {
  try {
    localStorage.setItem(MULTI_KEY, enabled ? '1' : '0');
  } catch {
    /* ignore */
  }
}

export function formatLanTime(ms: number): string {
  if (!ms) return '未知';
  try {
    return new Date(ms).toLocaleString('zh-CN', {
      month: 'numeric',
      day: 'numeric',
      hour: '2-digit',
      minute: '2-digit',
    });
  } catch {
    return '未知';
  }
}
