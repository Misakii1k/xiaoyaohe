import { describe, expect, it } from 'vitest';
import {
  compareLanOwnerProfiles,
  recommendLanPolicy,
  type LanDeviceSummary,
} from './policy';

function makeSummary(entryCount: number, overrides: Partial<LanDeviceSummary> = {}): LanDeviceSummary {
  return {
    deviceId: 'device:a',
    deviceName: '测试手机',
    entryCount,
    medicationCount: entryCount,
    withInventoryCount: 0,
    maxClock: entryCount,
    dataUpdatedAt: 1_700_000_000_000,
    inventoryHint: '未填写库存',
    ...overrides,
  };
}

describe('LAN sync policy & owner comparison', () => {
  it('recommends merge when both devices have data', () => {
    const local = makeSummary(5, { maxClock: 2, dataUpdatedAt: 1_700_000_000_000 });
    const remote = makeSummary(8, { maxClock: 99, dataUpdatedAt: 1_700_999_000_000 });
    expect(recommendLanPolicy(local, remote)).toBe('merge');
  });

  it('recommends overwrite only when one side is completely empty', () => {
    expect(recommendLanPolicy(makeSummary(0), makeSummary(3))).toBe('overwrite-remote');
    expect(recommendLanPolicy(makeSummary(4), makeSummary(0))).toBe('overwrite-local');
    expect(recommendLanPolicy(makeSummary(0), makeSummary(0))).toBe('merge');
  });

  it('identifies same owner and suggests sharing inventory', () => {
    const result = compareLanOwnerProfiles(
      { name: '妈妈', avatarId: 'mother_smile', isDefaultName: false },
      { name: ' 妈妈 ', avatarId: 'mother_smile', isDefaultName: false },
    );
    expect(result.status).toBe('same');
    expect(result.suggestShareInventory).toBe(true);
  });

  it('identifies different owners and keeps inventory isolated by default', () => {
    const result = compareLanOwnerProfiles(
      { name: '爸爸', avatarId: 'father_warm', isDefaultName: false },
      { name: '妈妈', avatarId: 'mother_smile', isDefaultName: false },
    );
    expect(result.status).toBe('different');
    expect(result.suggestShareInventory).toBe(false);
  });

  it('treats default unnamed profiles as unset and keeps inventory isolated', () => {
    const result = compareLanOwnerProfiles(
      { name: '小药盒用户', avatarId: 'grandma_glasses', isDefaultName: true },
      { name: '小药盒用户', avatarId: 'grandma_glasses', isDefaultName: true },
    );
    expect(result.status).toBe('unset');
    expect(result.suggestShareInventory).toBe(false);
  });
});
