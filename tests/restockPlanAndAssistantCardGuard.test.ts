import { describe, expect, it } from 'vitest';
import { calculateRestockPlan } from '../src/features/inventory';
import {
  buildRestockShareText,
  formatRestockBadge,
  formatRestockBuyHeadline,
} from '../src/features/restockShare';
import {
  appendUniqueBlock,
  sanitizeToolResultForWire,
  type AssistantContentBlock,
} from '../src/ai/assistant';
import type { Medication, ReminderRule } from '../src/db/schema';

function makeMed(overrides: Partial<Medication> & { id: string; name: string }): Medication {
  return {
    dosageText: '',
    amountPerDose: '1片',
    doseQuantity: 1,
    doseUnit: '片',
    slots: ['morning'],
    mealRels: [],
    daysOfWeek: [],
    reminderMode: 'strong',
    createdAt: 1,
    updatedAt: 1,
    ...overrides,
  };
}

function makeRule(overrides: Partial<ReminderRule> & { id: string; medId: string }): ReminderRule {
  return {
    slot: 'morning',
    timeLocal: '08:00',
    enabled: true,
    escalate: { repeatEveryMin: 10, maxRepeats: 3, notifyCaregiverAfterMin: 30 },
    updatedAt: 1,
    ...overrides,
  };
}

describe('calculateRestockPlan', () => {
  const today = '2026-12-02' as const;

  it('identifies empty/low/expiring meds and computes 30-day purchase quantities with package rounding', () => {
    const meds: Medication[] = [
      // 1. 剩 5 片，每天吃 2 片（早晚各 1 片）→ 仅够吃 2 天；补足 30 天需 60-5=55 片；每盒 28 片 → 建议 2 盒（56 片）
      makeMed({
        id: 'm-low',
        name: '氨氯地平',
        dosageText: '5mg',
        slots: ['morning', 'evening'],
        inventory: { remaining: 5, unit: '片', packageQuantity: 28 },
      }),
      // 2. 已用完 0 片，每天 1 片 → 补足 30 天需 30 片，无单盒数量
      makeMed({
        id: 'm-empty',
        name: '阿司匹林',
        inventory: { remaining: 0, unit: '片' },
      }),
      // 3. 剩 20 片，每天 1 片 → 够吃 20 天（充足，默认不列入需买）
      makeMed({
        id: 'm-ok',
        name: '维生素D',
        inventory: { remaining: 20, unit: '片', packageQuantity: 30 },
      }),
      // 4. 剩 40 片，但已过期 → 必须更换，现有 40 片不可复用，需按 30 天全额买 30 片（1 盒）
      makeMed({
        id: 'm-expired',
        name: '瑞舒伐他汀',
        expiryLocalDate: '2026-11-30',
        inventory: { remaining: 40, unit: '片', packageQuantity: 30 },
      }),
      // 5. 剩 40 片，10 天后过期（临期）→ 10 天内最多用 10 片，补足 30 天还缺 20 片
      makeMed({
        id: 'm-expiring',
        name: '二甲双胍',
        expiryLocalDate: '2026-12-12',
        inventory: { remaining: 40, unit: '片', packageQuantity: 20 },
      }),
      // 6. 未录入库存 → 进 uncalculated，不混进必买
      makeMed({
        id: 'm-unset',
        name: '布洛芬',
      }),
      // 7. 有库存但无提醒排程（按需服用）→ 进 uncalculated
      makeMed({
        id: 'm-ondemand',
        name: '蒙脱石散',
        slots: [],
        inventory: { remaining: 12, unit: '袋', packageQuantity: 10 },
      }),
    ];

    const rules: ReminderRule[] = [
      makeRule({ id: 'r1', medId: 'm-low', slot: 'morning' }),
      makeRule({ id: 'r2', medId: 'm-low', slot: 'evening' }),
      makeRule({ id: 'r3', medId: 'm-empty', slot: 'morning' }),
      makeRule({ id: 'r4', medId: 'm-ok', slot: 'morning' }),
      makeRule({ id: 'r5', medId: 'm-expired', slot: 'evening' }),
      makeRule({ id: 'r6', medId: 'm-expiring', slot: 'morning' }),
      makeRule({ id: 'r7', medId: 'm-unset', slot: 'morning' }),
    ];

    const plan = calculateRestockPlan(meds, rules, { today });

    // 排序：已过期 > 已用完 > 低库存(<=3天) > 临期
    expect(plan.needToBuy.map((x) => x.medName)).toEqual([
      '瑞舒伐他汀',
      '阿司匹林',
      '氨氯地平',
      '二甲双胍',
    ]);

    const expiredItem = plan.needToBuy[0]!;
    expect(expiredItem.urgency).toBe('expired');
    expect(expiredItem.recommendedQuantity).toBe(30);
    expect(expiredItem.recommendedPackages).toBe(1);

    const emptyItem = plan.needToBuy[1]!;
    expect(emptyItem.urgency).toBe('empty');
    expect(emptyItem.daysLeft).toBe(0);
    expect(emptyItem.recommendedQuantity).toBe(30);
    expect(emptyItem.recommendedPackages).toBeNull();

    const lowItem = plan.needToBuy[2]!;
    expect(lowItem.dailyConsumption).toBe(2);
    expect(lowItem.daysLeft).toBe(2);
    expect(lowItem.recommendedQuantity).toBe(55);
    expect(lowItem.recommendedPackages).toBe(2);
    expect(lowItem.recommendedPackageTotal).toBe(56);

    const expiringItem = plan.needToBuy[3]!;
    expect(expiringItem.urgency).toBe('expiring');
    expect(expiringItem.daysUntilExpiry).toBe(10);
    expect(expiringItem.recommendedQuantity).toBe(20);
    expect(expiringItem.recommendedPackages).toBe(1);

    expect(plan.sufficient.map((x) => x.medName)).toEqual(['维生素D']);
    expect(plan.uncalculated.map((x) => x.medName)).toEqual(['布洛芬', '蒙脱石散']);
  });

  it('includes shortfall meds when explicit targetDays is requested (e.g. 15-day trip)', () => {
    const med = makeMed({
      id: 'm1',
      name: '叶酸',
      inventory: { remaining: 10, unit: '片' },
    });
    const rules = [makeRule({ id: 'r1', medId: 'm1' })];

    // 默认 7 天预警下，剩 10 天不需要买
    const defaultPlan = calculateRestockPlan([med], rules, { today });
    expect(defaultPlan.needToBuy).toHaveLength(0);
    expect(defaultPlan.sufficient).toHaveLength(1);

    // 明确备药 15 天时，10 天不够用 → 需补 5 片
    const tripPlan = calculateRestockPlan([med], rules, {
      today,
      targetDays: 15,
      includeShortfallForTargetDays: true,
    });
    expect(tripPlan.needToBuy).toHaveLength(1);
    expect(tripPlan.needToBuy[0]!.recommendedQuantity).toBe(5);
    expect(tripPlan.needToBuy[0]!.urgency).toBe('shortfall');
  });

  it('falls back to parsing amountPerDose text when structured doseQuantity is absent', () => {
    const med = makeMed({
      id: 'm-text',
      name: '美托洛尔',
      amountPerDose: '半片',
      doseQuantity: undefined,
      doseUnit: undefined,
      inventory: { remaining: 2, unit: '片', packageQuantity: 20 },
    });
    const rules = [makeRule({ id: 'r1', medId: 'm-text' })];
    const plan = calculateRestockPlan([med], rules, { today });

    expect(plan.needToBuy).toHaveLength(1);
    expect(plan.needToBuy[0]!.doseEstimated).toBe(true);
    expect(plan.needToBuy[0]!.dailyConsumption).toBe(0.5);
    expect(plan.needToBuy[0]!.daysLeft).toBe(4);
    expect(plan.needToBuy[0]!.recommendedQuantity).toBe(13);
    expect(plan.needToBuy[0]!.recommendedPackages).toBe(1);
  });

  it('formats restock share text cleanly for reconciliation', () => {
    const med = makeMed({
      id: 'm1',
      name: '氨氯地平',
      dosageText: '5mg',
      inventory: { remaining: 4, unit: '片', packageQuantity: 14 },
    });
    const unset = makeMed({ id: 'm2', name: '退烧药' });
    const rules = [makeRule({ id: 'r1', medId: 'm1' })];
    const plan = calculateRestockPlan([med, unset], rules, { today, targetDays: 30 });

    const text = buildRestockShareText(plan);
    expect(text).toContain('【小药盒·购药对账清单】2026-12-02（备药 30 天）');
    expect(text).toContain('□ 氨氯地平（5mg）：建议买 2 盒');
    expect(text).toContain('现余 4片｜日耗 1片/天');
    expect(text).toContain('退烧药（未录入库存）');

    expect(formatRestockBuyHeadline(plan.needToBuy[0]!, 30)).toBe('建议买 2 盒');
    expect(formatRestockBadge(plan.needToBuy[0]!).label).toBe('约剩 4 天');
  });
});

describe('assistant card deduplication and wire sanitization', () => {
  it('deduplicates identical cards within the same turn while keeping distinct ones', () => {
    const blocks: AssistantContentBlock[] = [];
    const cardA: AssistantContentBlock = {
      type: 'card',
      variant: 'inventory',
      eyebrow: '药箱 · 2 种药物',
      title: '我的药物',
      items: [{ title: '阿司匹林', meta: '库存 20片', statusLabel: '正常' }],
    };
    const cardB: AssistantContentBlock = {
      type: 'card',
      variant: 'medication',
      title: '今天的用药安排',
    };

    expect(appendUniqueBlock(blocks, cardA)).toBe(true);
    expect(appendUniqueBlock(blocks, { ...cardA })).toBe(false);
    expect(appendUniqueBlock(blocks, cardB)).toBe(true);
    expect(blocks).toHaveLength(2);
  });

  it('replaces bulky non-pillPreview ui payloads with a compact uiCardShown flag on wire', () => {
    const raw = {
      ok: true,
      药物: [{ 药名: '阿司匹林' }],
      ui: {
        type: 'card',
        variant: 'inventory',
        title: '我的药物',
        items: [{ title: '阿司匹林' }],
      },
    };
    const wire = sanitizeToolResultForWire(raw) as Record<string, unknown>;
    expect(wire.ui).toBeUndefined();
    expect(wire.uiCardShown).toBe('我的药物');
    expect(wire.药物).toEqual([{ 药名: '阿司匹林' }]);
  });
});
