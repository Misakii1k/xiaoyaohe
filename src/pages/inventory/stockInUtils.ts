import type { LocalDate, Medication } from '../../db/schema';
import { isLocalDate, toLocalDate } from '../../domain/medicationSchedule';
import { normalizeGtin, parseGs1, toProductKey, type ProductKey } from '../../features/gs1';

export interface ExpiryUpdateDecision {
  shouldOffer: boolean;
  defaultApply: boolean;
  reason: string;
  currentExpiry?: LocalDate;
  detectedExpiry?: LocalDate;
}

/**
 * 有效期智能防覆盖规则：
 * - 药箱原无效期、余量为 0 或原效期已过期：默认勾选更新为新效期；
 * - 仍有未过期旧余量且新效期更晚：默认保留较早效期（防旧药漏提醒），用户可在核对页一键勾选切换；
 * - 新效期比当前效期更早：默认勾选更新以提早预警。
 */
export function resolveExpiryUpdateDecision(params: {
  currentExpiry?: LocalDate;
  currentRemaining?: number | null;
  detectedExpiry?: LocalDate;
  today?: LocalDate;
}): ExpiryUpdateDecision {
  const { currentExpiry, currentRemaining, detectedExpiry } = params;
  const today = params.today ?? toLocalDate();
  if (!detectedExpiry || !isLocalDate(detectedExpiry)) {
    return { shouldOffer: false, defaultApply: false, reason: '', currentExpiry, detectedExpiry };
  }
  if (currentExpiry && detectedExpiry === currentExpiry) {
    return { shouldOffer: false, defaultApply: false, reason: '', currentExpiry, detectedExpiry };
  }
  const hasUsableRemaining = typeof currentRemaining === 'number'
    && Number.isFinite(currentRemaining)
    && currentRemaining > 0;

  if (!currentExpiry) {
    return {
      shouldOffer: true,
      defaultApply: true,
      reason: '药品尚未填有效期，默认填入新效期',
      currentExpiry,
      detectedExpiry,
    };
  }
  if (!hasUsableRemaining || currentExpiry < today) {
    return {
      shouldOffer: true,
      defaultApply: true,
      reason: currentExpiry < today ? '原批次已过期，默认更新为新效期' : '原库存已用完，默认更新为新效期',
      currentExpiry,
      detectedExpiry,
    };
  }
  if (detectedExpiry < currentExpiry) {
    return {
      shouldOffer: true,
      defaultApply: true,
      reason: `新识别效期更早（原 ${currentExpiry}），默认更新以便提前提醒`,
      currentExpiry,
      detectedExpiry,
    };
  }
  return {
    shouldOffer: true,
    defaultApply: false,
    reason: `当前仍有未过期余量（原 ${currentExpiry}），默认保留较早效期防漏提醒`,
    currentExpiry,
    detectedExpiry,
  };
}

/** 把 GS1 AI(17) 的 YYMMDD 转为 LocalDate；按 GS1 规范 DD=00 取当月最后一天。 */
export function parseGs1ExpiryToLocalDate(yymmdd?: string): LocalDate | undefined {
  if (!yymmdd || !/^\d{6}$/.test(yymmdd)) return undefined;
  const year = 2000 + Number(yymmdd.slice(0, 2));
  const month = Number(yymmdd.slice(2, 4));
  let day = Number(yymmdd.slice(4, 6));
  if (month < 1 || month > 12) return undefined;
  const lastDay = new Date(Date.UTC(year, month, 0)).getUTCDate();
  if (day === 0) day = lastDay;
  if (day < 1 || day > lastDay) return undefined;
  const candidate = `${String(year).padStart(4, '0')}-${String(month).padStart(2, '0')}-${String(day).padStart(2, '0')}`;
  return isLocalDate(candidate) ? candidate : undefined;
}

export interface ScanLookupResult {
  med?: Medication;
  productKey: ProductKey;
  raw: string;
  serial?: string;
  expiryDate?: LocalDate;
}

/** 用条码 / GS1 追溯码在药箱中查找已绑定药品。 */
export function findMedicationByScanCode(raw: string, meds: readonly Medication[]): ScanLookupResult {
  const trimmed = raw.trim();
  const gs1 = parseGs1(trimmed);
  const productKey = toProductKey(trimmed);
  const expiryDate = parseGs1ExpiryToLocalDate(gs1?.expiry);
  const normalizedTargetGtin = productKey.kind === 'gtin' ? normalizeGtin(productKey.value) : undefined;

  const activeMeds = meds.filter((m) => !m.deleted);
  const med = activeMeds.find((candidate) => {
    const gtins = candidate.identity?.gtins ?? [];
    const rawCodes = candidate.identity?.rawCodes ?? [];
    if (normalizedTargetGtin) {
      if (gtins.some((g) => normalizeGtin(g) === normalizedTargetGtin)) return true;
    }
    return rawCodes.includes(trimmed) || rawCodes.includes(productKey.value);
  });

  return {
    med,
    productKey,
    raw: trimmed,
    serial: gs1?.serial,
    expiryDate,
  };
}

export interface ScanDedupeDecision {
  accepted: boolean;
  reason?: 'duplicate-serial' | 'cooldown';
}

/**
 * 连续扫码防抖与去重控制器：
 * - 带 GS1 序列号（一盒一码）时：同一会话内重复扫到同一盒直接拦下，防重复计数；
 * - 普通商品条码（无序列号）：同一码在 cooldownMs 内防手抖连扫，冷却后可扫下一盒累加 +1。
 */
export function createScanDedupeTracker(cooldownMs = 1800): {
  check: (raw: string, productKey: ProductKey, serial?: string, now?: number) => ScanDedupeDecision;
  reset: () => void;
} {
  const seenSerials = new Set<string>();
  const lastSeenByCode = new Map<string, number>();

  return {
    check(raw, productKey, serial, now = Date.now()) {
      if (serial) {
        const serialKey = `${productKey.value}#${serial}`;
        if (seenSerials.has(serialKey)) {
          return { accepted: false, reason: 'duplicate-serial' };
        }
        seenSerials.add(serialKey);
        return { accepted: true };
      }
      const codeKey = `${productKey.kind}:${productKey.value || raw.trim()}`;
      const prev = lastSeenByCode.get(codeKey);
      if (prev !== undefined && now - prev < cooldownMs) {
        return { accepted: false, reason: 'cooldown' };
      }
      lastSeenByCode.set(codeKey, now);
      return { accepted: true };
    },
    reset() {
      seenSerials.clear();
      lastSeenByCode.clear();
    },
  };
}
