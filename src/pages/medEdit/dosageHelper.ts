import { suggestStructuredDose, estimateDaysLeft, estimateDailyConsumption } from '../../features/inventory';
import { parseExplicitDose } from '../../domain/medicationDraft';
import type { Medication, ReminderRule } from '../../db/schema';

export function readNumber(value: string): number | undefined {
  const n = Number(value);
  return Number.isFinite(n) && n >= 0 && value.trim() !== '' ? n : undefined;
}

export function readPositiveNumber(value: string): number | undefined {
  const valueAsNumber = readNumber(value);
  return valueAsNumber != null && valueAsNumber > 0 ? valueAsNumber : undefined;
}

export interface DoseReviewResult {
  kind: 'explicit' | 'suggested' | 'empty';
  tone: 'ok' | 'warn';
  message: string;
}

/** 计算结构化剂量复核文案与提示状态 */
export function evaluateDoseReview(
  amountText: string,
  doseQuantity: number | undefined,
  doseUnit: string,
  fallbackInventoryUnit?: string,
): DoseReviewResult {
  const explicit = parseExplicitDose(amountText);
  if (doseQuantity != null && doseUnit.trim()) {
    if (explicit) {
      return {
        kind: 'explicit',
        tone: 'ok',
        message: `已识别为每次 ${explicit.quantity}${explicit.unit}，保存后打卡时将自动扣减库存。`,
      };
    }
    return {
      kind: 'explicit',
      tone: 'ok',
      message: `已设置每次服药 ${doseQuantity}${doseUnit.trim()}，打卡时将自动扣减库存。`,
    };
  }

  const suggestion = suggestStructuredDose(amountText, fallbackInventoryUnit);
  if (suggestion) {
    return {
      kind: 'suggested',
      tone: 'warn',
      message: `推测每次服药 ${suggestion.quantity}${suggestion.unit}，请核对；确认前不会自动扣减库存。`,
    };
  }

  return {
    kind: 'empty',
    tone: 'warn',
    message: '填写明确的每次用量（如 1 片）后，打卡时会自动扣减库存；可对照药盒或医嘱填写。',
  };
}

export function calculateEstimatedDaysLeft(med: Medication, rules: ReminderRule[]): number | null | undefined {
  return estimateDaysLeft(med, rules);
}

export function calculateDailyConsumption(med: Medication, rules: ReminderRule[]): number {
  return estimateDailyConsumption(med, rules);
}
