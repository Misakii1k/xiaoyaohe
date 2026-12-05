// @vitest-environment happy-dom
import 'fake-indexeddb/auto';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Medication, ReminderRule } from '../src/db/schema';
import {
  calculateRestockPlan,
  describeStock,
  formatPackageEquivalent,
  inferSuggestedPackageUnit,
} from '../src/features/inventory';
import { buildRestockShareText, formatRestockBuyHeadline } from '../src/features/restockShare';
import {
  buildInventoryCatalogHints,
  identifyInventoryBatchByBlobs,
  identifyInventoryByText,
  reconcileInventorySpeechItems,
  type IdentifySession,
} from '../src/ai/identify';
import {
  createScanDedupeTracker,
  findMedicationByScanCode,
  parseGs1ExpiryToLocalDate,
  resolveExpiryUpdateDecision,
} from '../src/pages/inventory/stockInUtils';
import { buildUserContent, MAX_ASSISTANT_IMAGES } from '../src/ai/assistant';
import { setPendingInventoryReview, takePendingInventoryReview } from '../src/ai/pendingInventoryReview';
import { putMed, getMed, listMeds } from '../src/db/local';
import { batchRestockInventoryTool, editInventory } from '../src/ai/tools/inventoryTools';
import { executeAssistantUndo } from '../src/ai/assistantUndo';

function makeMed(overrides: Partial<Medication> = {}): Medication {
  return {
    id: overrides.id ?? 'med-empagliflozin',
    name: overrides.name ?? '恩格列净片',
    dosageText: overrides.dosageText ?? '10mg/片',
    amountPerDose: overrides.amountPerDose ?? '1片',
    doseQuantity: overrides.doseQuantity ?? 1,
    doseUnit: overrides.doseUnit ?? '片',
    slots: overrides.slots ?? ['morning'],
    mealRels: overrides.mealRels ?? [],
    mealRelsBySlot: overrides.mealRelsBySlot ?? {},
    daysOfWeek: overrides.daysOfWeek ?? [],
    reminderMode: 'strong',
    identity: overrides.identity ?? { gtins: [], rawCodes: [], ocrNames: ['欧唐静'], photoHashes: [] },
    updatedAt: Date.now(),
    ...overrides,
  };
}

function makeRule(medId: string): ReminderRule {
  return {
    id: `rule-${medId}`,
    medId,
    slot: 'morning',
    timeLocal: '08:00',
    enabled: true,
    escalate: { repeatEveryMin: 10, maxRepeats: 3, notifyCaregiverAfterMin: 30 },
    updatedAt: Date.now(),
  };
}

const mockSession = (): IdentifySession => ({
  baseUrl: 'https://example.com/v1',
  apiKey: 'test-key',
  model: 'vision-model',
  label: '测试服务',
  providers: [],
  advance: () => false,
});

function jsonResp(content: unknown, status = 200): Response {
  return new Response(
    JSON.stringify(
      status === 200
        ? { choices: [{ message: { content: JSON.stringify(content) } }] }
        : { error: { message: String(content) } },
    ),
    { status, headers: { 'content-type': 'application/json' } },
  );
}

describe('package units, equivalent display and restock wording', () => {
  it('formats package equivalents and displays bottle/box wording consistently', () => {
    expect(formatPackageEquivalent(20, 10, '盒')).toBe('2 盒');
    expect(formatPackageEquivalent(25, 10, '盒')).toBe('约 2.5 盒');
    expect(formatPackageEquivalent(45, 30, '瓶')).toBe('约 1.5 瓶');
    expect(formatPackageEquivalent(0, 10, '盒')).toBeNull();
    expect(inferSuggestedPackageUnit('玻璃酸钠滴眼液')).toBe('瓶');
    expect(inferSuggestedPackageUnit('恩格列净片')).toBe('盒');

    const bottleMed = makeMed({
      id: 'med-bottle',
      name: '维生素D3软胶囊',
      inventory: { remaining: 45, unit: '粒', packageQuantity: 30, packageUnit: '瓶' },
      doseUnit: '粒',
    });
    const stock = describeStock(bottleMed, [makeRule('med-bottle')]);
    expect(stock.detail).toContain('剩余 45粒（约 1.5 瓶）');

    const lowBottleMed = makeMed({
      id: 'med-low-bottle',
      name: '钙尔奇',
      inventory: { remaining: 5, unit: '片', packageQuantity: 30, packageUnit: '瓶', lowThreshold: 10 },
    });
    const plan = calculateRestockPlan([lowBottleMed], [makeRule('med-low-bottle')], {
      today: '2026-12-05',
      targetDays: 30,
    });
    expect(plan.needToBuy[0]?.packageUnit).toBe('瓶');
    expect(formatRestockBuyHeadline(plan.needToBuy[0]!, 30)).toBe('建议买 1 瓶');
    expect(buildRestockShareText(plan)).toContain('建议买 1 瓶');
    expect(buildRestockShareText(plan)).toContain('每瓶 30片');
  });
});

describe('multi-image vision identify, catalog reconciliation and text order parsing', () => {
  afterEach(() => vi.restoreAllMocks());

  it('sends multiple images in one joint request with catalog context', async () => {
    const fetchSpy = vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(
      jsonResp({
        items: [
          {
            name: '恩格列净片',
            matchedMedId: 'med-empagliflozin',
            action: 'add',
            entryMode: 'package',
            packageCount: 2,
            packageUnit: '盒',
            packageQuantitySource: 'catalog',
            expiryDate: '2028-05',
            inventory: { remaining: 20, unit: '片', packageQuantity: 10, packageUnit: '盒' },
            confidence: 0.94,
          },
        ],
        confidence: 0.94,
      }),
    );

    const catalog = buildInventoryCatalogHints([
      makeMed({ inventory: { remaining: 5, unit: '片', packageQuantity: 10, packageUnit: '盒' } }),
    ]);
    const blobs = [
      new Blob(['receipt'], { type: 'image/jpeg' }),
      new Blob(['box-side'], { type: 'image/jpeg' }),
    ];

    const res = await identifyInventoryBatchByBlobs(blobs, undefined, { session: mockSession(), catalog });
    expect(fetchSpy).toHaveBeenCalledTimes(1);
    const body = JSON.parse(String(fetchSpy.mock.calls[0]![1]!.body)) as {
      messages: Array<{ role: string; content: Array<{ type: string; text?: string }> }>;
    };
    const userContent = body.messages[1]!.content;
    expect(userContent.filter((p) => p.type === 'image_url')).toHaveLength(2);
    expect(userContent[0]!.text).toContain('恩格列净片');
    expect(res.usedFallback).toBe(false);
    expect(res.items[0]).toMatchObject({
      name: '恩格列净片',
      entryMode: 'package',
      packageCount: 2,
      packageUnit: '盒',
      expiryDate: '2028-05-31',
      inventory: { remaining: 20, unit: '片', packageQuantity: 10, packageUnit: '盒' },
    });
  });

  it('falls back to per-image recognition when joint multi-image request fails', async () => {
    const fetchSpy = vi.spyOn(globalThis, 'fetch')
      .mockResolvedValueOnce(jsonResp('multi-image not supported', 400))
      .mockResolvedValueOnce(jsonResp({
        items: [{ name: '恩格列净片', action: 'add', entryMode: 'package', packageCount: 1, packageUnit: '盒', inventory: { remaining: 10, unit: '片', packageQuantity: 10, packageUnit: '盒' }, confidence: 0.9 }],
        confidence: 0.9,
      }))
      .mockResolvedValueOnce(jsonResp({
        items: [{ name: '恩格列净片', action: 'add', entryMode: 'package', packageCount: 1, packageUnit: '盒', inventory: { remaining: 10, unit: '片', packageQuantity: 10, packageUnit: '盒' }, confidence: 0.85 }],
        confidence: 0.85,
      }));

    const res = await identifyInventoryBatchByBlobs(
      [new Blob(['a'], { type: 'image/jpeg' }), new Blob(['b'], { type: 'image/jpeg' })],
      undefined,
      { session: mockSession() },
    );
    expect(fetchSpy).toHaveBeenCalledTimes(3);
    expect(res.usedFallback).toBe(true);
    expect(res.items).toHaveLength(1);
    expect(res.items[0]?.packageCount).toBe(2);
    expect(res.items[0]?.inventory.remaining).toBe(20);
  });

  it('reconciles receipt package counts against saved catalog packageQuantity and aliases', () => {
    const meds = [
      makeMed({
        id: 'med-1',
        name: '恩格列净片',
        inventory: { remaining: 4, unit: '片', packageQuantity: 10, packageUnit: '盒' },
      }),
    ];
    // 药单只写商品名“欧唐静 2盒”，模型误把单位写成“盒”
    const reconciled = reconcileInventorySpeechItems(
      [
        {
          name: '欧唐静',
          action: 'add',
          confidence: 0.9,
          inventory: { remaining: 2, unit: '盒' },
        },
      ],
      meds,
    );
    expect(reconciled[0]).toMatchObject({
      matchedMedId: 'med-1',
      entryMode: 'package',
      packageCount: 2,
      packageUnit: '盒',
      packageQuantitySource: 'catalog',
      inventory: { remaining: 20, unit: '片', packageQuantity: 10, packageUnit: '盒' },
    });
  });

  it('parses text order lists into structured package inventory entries', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(
      jsonResp({
        items: [
          {
            name: '恩格列净片',
            action: 'add',
            entryMode: 'package',
            packageCount: 2,
            packageUnit: '盒',
            packageQuantitySource: 'estimated',
            inventory: { remaining: 20, unit: '片', packageQuantity: 10, packageUnit: '盒' },
            confidence: 0.9,
          },
        ],
        confidence: 0.9,
      }),
    );

    const res = await identifyInventoryByText('买了恩格列净 数量2', { session: mockSession() });
    expect(res.items).toHaveLength(1);
    expect(res.items[0]?.packageCount).toBe(2);
    expect(res.items[0]?.packageQuantitySource).toBe('estimated');
  });
});

describe('smart expiry update rule and continuous barcode scan utilities', () => {
  it('protects earlier expiry when usable stock still remains', () => {
    const keepOlder = resolveExpiryUpdateDecision({
      currentExpiry: '2026-12-20',
      currentRemaining: 6,
      detectedExpiry: '2028-05-31',
      today: '2026-12-05',
    });
    expect(keepOlder.shouldOffer).toBe(true);
    expect(keepOlder.defaultApply).toBe(false);

    const depleted = resolveExpiryUpdateDecision({
      currentExpiry: '2026-12-20',
      currentRemaining: 0,
      detectedExpiry: '2028-05-31',
      today: '2026-12-05',
    });
    expect(depleted.shouldOffer).toBe(true);
    expect(depleted.defaultApply).toBe(true);

    const expired = resolveExpiryUpdateDecision({
      currentExpiry: '2026-11-01',
      currentRemaining: 5,
      detectedExpiry: '2028-05-31',
      today: '2026-12-05',
    });
    expect(expired.defaultApply).toBe(true);
  });

  it('parses GS1 expiry, matches bound medications, and dedupes serials vs cooled EAN barcodes', () => {
    expect(parseGs1ExpiryToLocalDate('280500')).toBe('2028-05-31');
    expect(parseGs1ExpiryToLocalDate('271115')).toBe('2027-11-15');

    const med = makeMed({
      id: 'med-scan',
      identity: { gtins: ['06912345678901'], rawCodes: [], ocrNames: [], photoHashes: [] },
    });
    const gs1Raw = '01069123456789011728050021SN001';
    const lookup = findMedicationByScanCode(gs1Raw, [med]);
    expect(lookup.med?.id).toBe('med-scan');
    expect(lookup.expiryDate).toBe('2028-05-31');
    expect(lookup.serial).toBe('SN001');

    const tracker = createScanDedupeTracker(1500);
    // 同一序列化药盒不重复计数
    expect(tracker.check(gs1Raw, lookup.productKey, 'SN001', 1000).accepted).toBe(true);
    expect(tracker.check(gs1Raw, lookup.productKey, 'SN001', 5000)).toEqual({
      accepted: false,
      reason: 'duplicate-serial',
    });
    // 同款药不同序列号立刻放行
    expect(tracker.check(gs1Raw, lookup.productKey, 'SN002', 1200).accepted).toBe(true);
    // 普通商品条码：冷却期内拦下，冷却后允许连扫下一盒
    const eanKey = { kind: 'gtin' as const, value: '06912345678901' };
    expect(tracker.check('6912345678901', eanKey, undefined, 1000).accepted).toBe(true);
    expect(tracker.check('6912345678901', eanKey, undefined, 1500)).toEqual({
      accepted: false,
      reason: 'cooldown',
    });
    expect(tracker.check('6912345678901', eanKey, undefined, 2600).accepted).toBe(true);
  });
});

describe('AI assistant 9-image attachments and smart batch restock routing', () => {
  beforeEach(async () => {
    const existing = await listMeds(true);
    for (const m of existing) {
      await putMed({ ...m, deleted: true });
    }
  });

  it('supports up to 9 images plus text files in buildUserContent', () => {
    const elevenImages = Array.from({ length: 11 }, (_, idx) => ({
      kind: 'image' as const,
      name: `photo-${idx + 1}.jpg`,
      mime: 'image/jpeg',
      dataUrl: `data:image/jpeg;base64,IMG${idx + 1}`,
    }));
    const parts = buildUserContent('帮我把这些药单入库', [
      ...elevenImages,
      { kind: 'file', name: 'list.txt', mime: 'text/plain', textExcerpt: '恩格列净 2盒' },
    ]);
    expect(Array.isArray(parts)).toBe(true);
    const arr = parts as Array<{ type: string; text?: string }>;
    expect(arr.filter((p) => p.type === 'image_url')).toHaveLength(MAX_ASSISTANT_IMAGES);
    expect(arr[0]?.text).toContain('list.txt');
  });

  it('commits clear matched package restocks atomically with whole-batch undo', async () => {
    await putMed(
      makeMed({
        id: 'med-emp',
        name: '恩格列净片',
        inventory: { remaining: 5, unit: '片', packageQuantity: 10, packageUnit: '盒' },
      }),
    );

    const res = (await batchRestockInventoryTool.run({
      mode: 'commit',
      items: [
        {
          name: '恩格列净片',
          action: 'add',
          entryMode: 'package',
          packageCount: 2,
          packageUnit: '盒',
          packageQuantitySource: 'catalog',
        },
      ],
    })) as { ok: boolean; 模式: string; undoId: string };

    expect(res.ok).toBe(true);
    expect(res.模式).toBe('commit');
    expect((await getMed('med-emp'))?.inventory?.remaining).toBe(25);

    const undoRes = await executeAssistantUndo(res.undoId);
    expect(undoRes.ok).toBe(true);
    expect((await getMed('med-emp'))?.inventory?.remaining).toBe(5);
  });

  it('routes unmatched new drugs or estimated package sizes safely to inventory review card', async () => {
    await putMed(
      makeMed({
        id: 'med-no-spec',
        name: '阿托伐他汀钙片',
        inventory: { remaining: 7, unit: '片' },
      }),
    );

    const res = (await batchRestockInventoryTool.run({
      mode: 'commit',
      items: [
        {
          name: '阿托伐他汀钙片',
          action: 'add',
          entryMode: 'package',
          packageCount: 2,
          packageUnit: '盒',
          packageQuantity: 7,
          packageQuantitySource: 'estimated',
        },
        {
          name: '全新未登记药物',
          action: 'add',
          entryMode: 'package',
          packageCount: 1,
          packageUnit: '瓶',
        },
      ],
    })) as { ok: boolean; 模式: string; ui?: { inventoryReviewItems?: unknown[] } };

    expect(res.ok).toBe(true);
    expect(res.模式).toBe('review');
    expect(res.ui?.inventoryReviewItems).toHaveLength(2);
    // 安全分流到核对表时绝不提前修改库存
    expect((await getMed('med-no-spec'))?.inventory?.remaining).toBe(7);

    setPendingInventoryReview({ items: res.ui!.inventoryReviewItems as any });
    expect(takePendingInventoryReview()?.items).toHaveLength(2);
    expect(takePendingInventoryReview()).toBeNull();
  });

  it('allows edit_inventory to add stock by packageCount using saved packageQuantity', async () => {
    await putMed(
      makeMed({
        id: 'med-edit-pkg',
        name: '二甲双胍片',
        inventory: { remaining: 10, unit: '片', packageQuantity: 20, packageUnit: '盒' },
      }),
    );
    const res = (await editInventory.run({
      medName: '二甲双胍片',
      action: 'add',
      packageCount: 3,
      packageUnit: '盒',
    })) as { ok: boolean; 剩余: number };
    expect(res.ok).toBe(true);
    expect(res.剩余).toBe(70);
  });
});
