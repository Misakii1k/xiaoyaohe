import type { InventorySpeechItem } from './identify';

export interface PendingInventoryReviewPayload {
  items: InventorySpeechItem[];
  sourceLabel?: string;
  failedImages?: number;
}

let pendingPayload: PendingInventoryReviewPayload | null = null;

/** 供 AI 助手或其它入口暂存待核对的库存识别结果，跳转到库存页后自动拉起核对抽屉。 */
export function setPendingInventoryReview(payload: PendingInventoryReviewPayload): void {
  pendingPayload = {
    items: payload.items.map((item) => ({
      ...item,
      inventory: { ...item.inventory },
      evidence: item.evidence
        ? { ocrNames: [...item.evidence.ocrNames], rawText: item.evidence.rawText }
        : undefined,
    })),
    sourceLabel: payload.sourceLabel,
    failedImages: payload.failedImages,
  };
}

export function takePendingInventoryReview(): PendingInventoryReviewPayload | null {
  const next = pendingPayload;
  pendingPayload = null;
  return next;
}

export function peekPendingInventoryReview(): PendingInventoryReviewPayload | null {
  return pendingPayload;
}
