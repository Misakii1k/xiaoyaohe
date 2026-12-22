// 拍照识药：使用用户自带的 OpenAI 兼容 LLM，与云同步解耦。
import {
  normalizeMealRelsBySlot,
  mealRelsFromBySlot,
  type LocalDate,
  type Medication,
  type Slot,
  type MealRel,
  type MealRelsBySlot,
  type MedicationInventory,
} from '../db/schema';
import { isLocalDate } from '../domain/medicationSchedule';
import {
  getPackageUnit,
  inferSuggestedPackageUnit,
  isPackageContainerUnit,
  normalizePackageUnit,
} from '../features/inventory';
import { getLlmRouteCandidates, type LlmProvider } from './llmConfig';
import { resolveLlmRequestBaseUrl } from './llmRelay';
import { serviceErrorDetail } from './serviceError';
import { hasAiConsent, requireAiConsent, type AiDataKind } from './consent';

export type IdentifyMode = 'medicine_box' | 'prescription_sheet' | 'medication_batch' | 'inventory' | 'inventory_batch';

/**
 * 一次识别会话：按优先级携带全部候选服务商，单个请求失败时顺延到下一家。
 * baseUrl/apiKey/model 保持为当前服务商，兼容旧调用方读字段的习惯。
 */
export interface IdentifySession {
  baseUrl: string;
  apiKey: string;
  model: string;
  label: string;
  providers: readonly LlmProvider[];
  /** 下一家候选；没有则返回 false，表示顺延已用完。 */
  advance(): boolean;
}

export interface IdentifyRequestOptions {
  signal?: AbortSignal;
  session?: IdentifySession;
  /** 可选：当前药箱里的已有药品摘要，发给模型辅助匹配通用名/商品名与单盒规格。 */
  catalog?: readonly InventoryCatalogHintItem[];
}

export interface InventoryCatalogHintItem {
  id: string;
  name: string;
  dosageText?: string;
  unit?: string;
  packageQuantity?: number;
  packageUnit?: string;
  ocrNames?: readonly string[];
}

export type InventoryPackageQuantitySource = 'receipt' | 'catalog' | 'estimated' | 'unknown';

export const MAX_INVENTORY_MULTI_IMAGES = 9;

export interface IdentifyResult {
  name: string;
  dosageText: string;
  amountPerDose: string;
  slots: Slot[];
  /** 与进餐关系（可多选；空数组 = 不限） */
  mealRels: MealRel[];
  /** 按早中晚/睡前绑定的餐前、餐中、餐后 */
  mealRelsBySlot: MealRelsBySlot;
  evidence: {
    ocrNames: string[];
    gtins: string[];
    rawCodes: string[];
  };
  confidence: number;
}

export interface PrescriptionItemDraft {
  name: string;
  dosageText: string;
  amountPerDose: string;
  slots: Slot[];
  mealRels: MealRel[];
  mealRelsBySlot: MealRelsBySlot;
  notes: string;
  confidence: number;
  /** 库存智能录入转到批量建档时保留识别到的初始库存。 */
  inventory?: MedicationInventory;
}

export interface PrescriptionSheetResult {
  items: PrescriptionItemDraft[];
  confidence: number;
}

export interface InventoryIdentifyResult {
  name: string;
  inventory: MedicationInventory;
  evidence: {
    ocrNames: string[];
    rawText: string;
  };
  confidence: number;
}

export class IdentifyError extends Error {
  constructor(message: string, public hint?: string) {
    super(message);
  }
}

const VALID_SLOTS: Slot[] = ['morning', 'noon', 'evening', 'bedtime'];
const VALID_MEAL: MealRel[] = ['before', 'with', 'after'];

const EMPTY_EVIDENCE = '{"ocrNames":[],"gtins":[],"rawCodes":[]}';

const PROMPTS: Record<IdentifyMode, string> = {
  medicine_box:
    '你是医药包装识别助手。看一张药盒/药品照片，仅输出严格 JSON，不要 markdown、不要解释。' +
    '只识别药名、规格、每次剂量、服药时段、餐食关系和可见码值；不确定字段留空。' +
    'JSON 形如：' +
    '{"name":"通用名，必填；认不出填空字符串","dosageText":"规格，如 100mg/片、20片/盒；不知道填空字符串","amountPerDose":"每次用量，如 1片；包装没有医嘱则填空字符串","slots":["morning","noon","evening","bedtime"],"mealRels":["before","with","after"],"mealRelsBySlot":{"morning":["before"],"noon":["with"],"evening":["after"]},"evidence":' +
    EMPTY_EVIDENCE +
    ',"confidence":0-1}' +
    '。mealRelsBySlot 用于精确表达早餐前、午餐中、晚餐后；无法识别药品时返回 name 空、slots 空、mealRelsBySlot 空。',
  prescription_sheet:
    '你是药单识别助手。看一张处方、药单、分药清单或相册上传图片，仅输出严格 JSON，不要 markdown、不要解释。' +
    '把其中每种药分成数组 items，只识别药名、规格、每次剂量、服药时段、餐食关系和必要备注；不确定字段留空。' +
    'JSON 形如：{"items":[{"name":"药名","dosageText":"规格","amountPerDose":"每次用量","slots":["morning","noon","evening","bedtime"],"mealRels":["before","with","after"],"mealRelsBySlot":{"morning":["before"],"noon":["with"],"evening":["after"]},"notes":"备注","confidence":0-1}],"confidence":0-1}。',
  medication_batch:
    '你是药品批量识别助手。看一张处方、药单、药盒或标签照片，仅输出严格 JSON，不要 markdown、不要解释。' +
    '把其中每种药分成数组 items，只识别药名、规格、每次剂量、服药时段、餐食关系和必要备注；不确定字段留空。' +
    'JSON 形如：{"items":[{"name":"药名","dosageText":"规格","amountPerDose":"每次用量","slots":["morning","noon","evening","bedtime"],"mealRels":["before","with","after"],"mealRelsBySlot":{"morning":["before"],"noon":["with"],"evening":["after"]},"notes":"备注","confidence":0-1}],"confidence":0-1}。',
  inventory:
    '你是药品库存识别助手。看一张购药票据、药盒侧面、药瓶标签或药品照片，仅输出严格 JSON，不要 markdown、不要解释。' +
    '目标是辅助填写剩余药量，只识别药名、包装量、单位、可推断的剩余量和来源说明；不确定字段留空或 0。' +
    'JSON 形如：{"name":"药名","inventory":{"remaining":0,"unit":"片/粒/袋/mL 等","packageQuantity":0,"lowThreshold":0,"sourceNote":"从图片看到或推断的依据"},"evidence":{"ocrNames":[],"rawText":"图片中可读到的关键文字"},"confidence":0-1}。',
  inventory_batch:
    '你是药品批量库存识别助手。看一张或多张购药票据、医院取药单、网购订单截图、药盒合照或药瓶标签，仅输出严格 JSON，不要 markdown、不要解释。' +
    '图片里有多少种药，就按稳定的阅读顺序返回多少条 items；不要只返回第一种，也不要把不同药合成一条；如果多张图拍的是同一批购药（如药单+药盒侧面、长单据分段拍摄），请交叉互补信息（用单据的数量 + 药盒的单盒片数与有效期），自动去重重叠部分。' +
    '每条 action 只能是 add 或 set：购药单、处方发药、小票、订单截图、刚买、补货、入库表示 add；还剩、盘点为、现在有表示 set。' +
    '关键规则——按盒/瓶识别：购药单上出现“恩格列净，数量2”“阿司匹林 x3”“滴眼液 1瓶”这类数量时，通常表示购买了几盒或几瓶，必须设 entryMode 为 "package"，packageCount 为盒/瓶数，packageUnit 按剂型区分（片剂/胶囊/颗粒通常为"盒"，口服液/滴眼液/药瓶通常为"瓶"，药膏/注射笔通常为"支"）。' +
    '单包装数量 packageQuantity 获取优先级：① 若用户提示的药箱参考目录里已有该药的每盒/每瓶数量且图片未明写不同规格，沿用该值并设 packageQuantitySource 为 "catalog"；② 图片明确写了规格（如"10片/盒""30粒/瓶"）则填该值并设 packageQuantitySource 为 "receipt"；③ 图片和目录都没写但你能按国内常见市售包装给出参考值时，填常见值并设 packageQuantitySource 为 "estimated"；不确定填 0、packageQuantitySource 设 "unknown"。' +
    '当 entryMode 为 "package" 且 packageCount > 0 且 packageQuantity > 0 时，inventory.remaining 填本次总量（packageCount * packageQuantity），inventory.unit 填最小服药单位（片/粒/袋/mL 等）；如果 packageQuantity 为 0，inventory.remaining 填 0。如果画面明确是散装片数（如"还剩15片"），设 entryMode 为 "unit"。' +
    '若可见清晰有效期（如"有效期至2028.05"转"2028-05-31"，或完整"YYYY-MM-DD"），填 expiryDate；看不清留空字符串。' +
    '若与参考目录中的某药品对应（含商品名/通用名对应，如欧唐静=恩格列净），把对应 id 填入 matchedMedId。' +
    'JSON 形如：{"items":[{"name":"恩格列净片","matchedMedId":"","dosageText":"10mg/片","action":"add","entryMode":"package","packageCount":2,"packageUnit":"盒","packageQuantitySource":"catalog","expiryDate":"2028-05-31","inventory":{"remaining":20,"unit":"片","packageQuantity":10,"packageUnit":"盒","lowThreshold":0,"sourceNote":"药单数量2盒，每盒10片"},"evidence":{"ocrNames":[],"rawText":"恩格列净 数量2"},"confidence":0.9}],"confidence":0.9}。',
};

const INVENTORY_TEXT_PROMPT =
  '你是药品库存文本录入助手。把用户口述或粘贴的购药清单、网购订单文本、盘点记录整理成严格 JSON，不要 markdown、不要解释。' +
  '文本里提到多少种药就返回多少条 items。购药、买了、补货、订单、入库设 action 为 "add"；还剩、只剩、现在有、盘点设 action 为 "set"。' +
  '当文本按盒/瓶/板/袋/支表述（如“恩格列净2盒”“数量2”“滴眼液1瓶”），设 entryMode 为 "package"，填 packageCount 与 packageUnit。' +
  '单包装数量 packageQuantity 优先级：① 若参考目录已有该药单包装量且文本未写不同规格，沿用并标 packageQuantitySource 为 "catalog"；② 文本明写（如“每盒20片”“30粒/瓶”）标 "receipt"；③ 都没写但常见包装明确可给参考并标 "estimated"；不确定填 0 标 "unknown"。' +
  '当 packageCount > 0 且 packageQuantity > 0 时，inventory.remaining 填 packageCount * packageQuantity，inventory.unit 填最小服药单位（片/粒/袋/mL）；未知时 inventory.remaining 填 0。散量表述（如“还剩15片”“补了30粒”）设 entryMode 为 "unit"。' +
  '若文本带有效期转成 YYYY-MM-DD 填 expiryDate；若命中参考目录药名则填 matchedMedId。' +
  'JSON 形如：{"items":[{"name":"恩格列净片","matchedMedId":"","dosageText":"","action":"add","entryMode":"package","packageCount":2,"packageUnit":"盒","packageQuantitySource":"catalog","expiryDate":"","inventory":{"remaining":20,"unit":"片","packageQuantity":10,"packageUnit":"盒","lowThreshold":0,"sourceNote":"订单：恩格列净2盒"},"evidence":{"ocrNames":[],"rawText":"恩格列净2盒"},"confidence":0.92}],"confidence":0.92}。';

export async function identifyByBlob(
  blob: Blob,
  hint?: string,
  mode: IdentifyMode = 'medicine_box',
  options?: IdentifyRequestOptions,
): Promise<IdentifyResult> {
  return requestIdentify<IdentifyResult>(blob, mode, hint, options);
}

export async function identifyPrescriptionSheetByBlob(
  blob: Blob,
  hint?: string,
  options?: IdentifyRequestOptions,
): Promise<PrescriptionSheetResult> {
  return requestIdentify<PrescriptionSheetResult>(blob, 'prescription_sheet', hint, options);
}

export async function identifyMedicationBatchByBlob(
  blob: Blob,
  hint?: string,
  options?: IdentifyRequestOptions,
): Promise<PrescriptionSheetResult> {
  return requestIdentify<PrescriptionSheetResult>(blob, 'medication_batch', hint, options);
}

export async function identifyInventoryByBlob(blob: Blob, hint?: string, options?: IdentifyRequestOptions): Promise<InventoryIdentifyResult> {
  return requestIdentify<InventoryIdentifyResult>(blob, 'inventory', hint, options);
}

/** 识别一张图片里的全部药品库存条目；旧供应商漏传 action 时按 set 处理。 */
export async function identifyInventoryBatchByBlob(
  blob: Blob,
  hint?: string,
  options?: IdentifyRequestOptions,
): Promise<InventorySpeechResult> {
  const combinedHint = combineHintWithCatalog(hint, options?.catalog);
  return requestIdentify<InventorySpeechResult>(blob, 'inventory_batch', combinedHint, options);
}

/**
 * 同批多张图片（最多 9 张）联合交给视觉模型交叉对照识别库存；
 * 若当前服务商拒绝单次多图或报体积超限，自动回退为逐图识别并合并。
 */
export async function identifyInventoryBatchByBlobs(
  blobs: readonly Blob[],
  hint?: string,
  options: IdentifyRequestOptions = {},
): Promise<InventorySpeechResult & { usedFallback?: boolean; failedImages: number }> {
  if (blobs.length === 0) {
    return { items: [], confidence: 0, failedImages: 0 };
  }
  if (blobs.length === 1) {
    const single = await identifyInventoryBatchByBlob(blobs[0]!, hint, options);
    return { ...single, failedImages: 0 };
  }
  const limited = blobs.slice(0, MAX_INVENTORY_MULTI_IMAGES);
  const session = options.session ?? await createIdentifySession('inventory_batch', 'medicine-photo');
  const combinedHint = combineHintWithCatalog(hint, options.catalog);
  const { maxSide, quality } = adaptiveMultiImageCompression(limited.length);

  throwIfAborted(options.signal);
  const encoded: string[] = [];
  for (const blob of limited) {
    throwIfAborted(options.signal);
    const shrunk = await downscaleToJpeg(blob, maxSide, quality);
    throwIfAborted(options.signal);
    encoded.push(await blobToBase64(shrunk));
  }

  try {
    const joint = await requestLocalLlmMulti<InventorySpeechResult>(
      encoded,
      'inventory_batch',
      combinedHint,
      session,
      options.signal,
    );
    return { ...joint, usedFallback: false, failedImages: 0 };
  } catch (error) {
    if (options.signal?.aborted) throw error;
    // 多图联合请求不被该服务商支持/超限时，回退逐图识别，保证多图仍可用。
    const collected: InventorySpeechItem[] = [];
    let failedImages = 0;
    let lastErr: unknown;
    for (const blob of limited) {
      throwIfAborted(options.signal);
      try {
        const res = await identifyInventoryBatchByBlob(blob, hint, { ...options, session });
        collected.push(...res.items);
      } catch (singleErr) {
        if (options.signal?.aborted) throw singleErr;
        failedImages += 1;
        lastErr = singleErr;
      }
    }
    if (collected.length === 0 && failedImages === limited.length) {
      throw lastErr instanceof Error ? lastErr : error;
    }
    const merged = mergeInventoryEntryItems(collected);
    const confidence = merged.length > 0
      ? merged.reduce((sum, item) => sum + item.confidence, 0) / merged.length
      : 0;
    return { items: merged, confidence, usedFallback: true, failedImages };
  }
}

/** 文字 / 粘贴购药订单解析为结构化库存条目，复用统一核对模型。 */
export async function identifyInventoryByText(
  text: string,
  options: IdentifyRequestOptions = {},
): Promise<InventorySpeechResult> {
  const trimmed = text.trim();
  if (!trimmed) {
    throw new IdentifyError('请先输入或粘贴购药清单内容');
  }
  const session = options.session ?? await createIdentifySession('inventory_batch', 'prescription');
  const catalogContext = formatInventoryCatalogContext(options.catalog);
  const userText = catalogContext
    ? `${catalogContext}\n\n待解析的购药/库存文本：\n${trimmed}`
    : `待解析的购药/库存文本：\n${trimmed}`;
  return requestLocalLlmText<InventorySpeechResult>(
    INVENTORY_TEXT_PROMPT,
    userText,
    'inventory_batch',
    session,
    options.signal,
  );
}

/** 从药箱药品列表构建精简参考目录，发给模型辅助匹配通用名/商品名与已有单盒规格。 */
export function buildInventoryCatalogHints(meds: readonly Medication[]): InventoryCatalogHintItem[] {
  return meds
    .filter((med) => !med.deleted && Boolean(med.name?.trim()))
    .slice(0, 60)
    .map((med) => ({
      id: med.id,
      name: med.name.trim(),
      dosageText: med.dosageText?.trim() || undefined,
      unit: med.inventory?.unit?.trim() || med.doseUnit?.trim() || undefined,
      packageQuantity: med.inventory?.packageQuantity,
      packageUnit: med.inventory?.packageUnit,
      ocrNames: med.identity?.ocrNames?.slice(0, 4),
    }));
}

function formatInventoryCatalogContext(catalog?: readonly InventoryCatalogHintItem[]): string {
  if (!catalog || catalog.length === 0) return '';
  const lines = catalog.slice(0, 60).map((item) => {
    const parts: string[] = [`id=${item.id}`, item.name];
    if (item.dosageText) parts.push(`规格:${item.dosageText}`);
    if (item.unit) parts.push(`单位:${item.unit}`);
    if (item.packageQuantity && item.packageQuantity > 0) {
      parts.push(`每${normalizePackageUnit(item.packageUnit) || '盒'}:${item.packageQuantity}${item.unit || ''}`);
    }
    if (item.ocrNames?.length) parts.push(`别名:${item.ocrNames.join('/')}`);
    return `- ${parts.join(' | ')}`;
  });
  return `用户药箱已有药品参考（优先匹配其中药名与每盒/每瓶规格，不强制限定只识别列表内药品）：\n${lines.join('\n')}`;
}

function combineHintWithCatalog(
  hint: string | undefined,
  catalog?: readonly InventoryCatalogHintItem[],
): string | undefined {
  const parts = [hint?.trim(), formatInventoryCatalogContext(catalog)].filter(Boolean);
  return parts.length > 0 ? parts.join('\n\n') : undefined;
}

function adaptiveMultiImageCompression(count: number): { maxSide: number; quality: number } {
  if (count <= 3) return { maxSide: 1280, quality: 0.8 };
  if (count <= 6) return { maxSide: 1024, quality: 0.74 };
  return { maxSide: 896, quality: 0.68 };
}

/** 顺延用：可恢复的失败（网络/超时/5xx/429/401/403）带上 retryable 标记。 */
export class IdentifyRetryableError extends IdentifyError {
  constructor(message: string, readonly status?: number) {
    super(message);
  }
}

/** Gets consent once and returns a reusable session for multi-image queues.
 * _mode 仅保留签名兼容调用方（MedBatchAdd 等），会话不绑定识别模式。 */
export async function createIdentifySession(_mode: IdentifyMode, kind: AiDataKind = 'medicine-photo'): Promise<IdentifySession> {
  const candidates = getLlmRouteCandidates();
  if (candidates.length === 0) {
    throw new IdentifyError(
      '请先在「设置 → AI 大模型」配置 API 地址和密钥。',
      'unconfigured',
    );
  }
  // 当前供应商是用户明确选择的：先确认一次同意；顺延候选未同意时直接跳过。
  await requireAiConsent(kind, candidates[0]!.baseUrl);
  const usable = candidates.filter((provider, index) =>
    Boolean(provider.baseUrl && provider.apiKey)
    && (index === 0 || hasAiConsent(kind, provider.baseUrl)),
  );
  if (usable.length === 0) throw new IdentifyError('所有 AI 服务商都还没有密钥或外发授权。', 'unconfigured');
  let index = 0;
  const current = (): LlmProvider => usable[Math.min(index, usable.length - 1)]!;
  return {
    get baseUrl() { return current().baseUrl; },
    get apiKey() { return current().apiKey; },
    get model() { return current().model; },
    get label() { return current().label; },
    providers: usable,
    advance() {
      if (index + 1 >= usable.length) return false;
      index += 1;
      return true;
    },
  };
}

// 库存批量条目的共享形状：拍照识别（inventory_batch）与核对表都以该结构流转。
export interface InventorySpeechResult {
  items: InventorySpeechItem[];
  confidence: number;
}

export type InventoryEntryAction = 'add' | 'set';

export interface InventorySpeechItem {
  name: string;
  inventory: MedicationInventory;
  confidence: number;
  /** add=入库累加，set=盘点后直接设置；缺失的旧响应按 set 兼容。 */
  action: InventoryEntryAction;
  /** package=按盒/瓶录入，unit=按片/粒/mL散量录入 */
  entryMode?: 'package' | 'unit';
  /** 按包装录入时的盒/瓶数量 */
  packageCount?: number;
  /** 包装单位，例如 盒 / 瓶 / 板 / 袋 / 支 */
  packageUnit?: string;
  /** 单包装数量来源，用于核对页决定是否标黄提示核对 */
  packageQuantitySource?: InventoryPackageQuantitySource;
  /** 识别到的有效期 YYYY-MM-DD */
  expiryDate?: LocalDate;
  /** 识别到的药品规格（新药建档用） */
  dosageText?: string;
  /** 模型或本地匹配的已有药品 ID */
  matchedMedId?: string;
  evidence?: {
    ocrNames: string[];
    rawText: string;
  };
}

function normalizeExpiryDate(value: unknown): LocalDate | undefined {
  if (typeof value !== 'string') return undefined;
  const raw = value.trim().replace(/[./年月]/g, '-').replace(/日$/g, '');
  if (!raw) return undefined;
  // 兼容 YYYY-MM（常见于药盒仅标年月，按该月最后一天换算）
  const ym = /^(\d{4})-(\d{1,2})$/.exec(raw);
  if (ym) {
    const year = Number(ym[1]);
    const month = Number(ym[2]);
    if (year >= 2000 && year <= 2100 && month >= 1 && month <= 12) {
      const lastDay = new Date(Date.UTC(year, month, 0)).getUTCDate();
      const candidate = `${String(year).padStart(4, '0')}-${String(month).padStart(2, '0')}-${String(lastDay).padStart(2, '0')}`;
      return isLocalDate(candidate) ? candidate : undefined;
    }
  }
  const ymd = /^(\d{4})-(\d{1,2})-(\d{1,2})$/.exec(raw);
  if (ymd) {
    const candidate = `${ymd[1]}-${ymd[2]!.padStart(2, '0')}-${ymd[3]!.padStart(2, '0')}`;
    return isLocalDate(candidate) ? candidate : undefined;
  }
  return undefined;
}

function normalizePackageQuantitySource(value: unknown): InventoryPackageQuantitySource | undefined {
  if (value === 'receipt' || value === 'catalog' || value === 'estimated' || value === 'unknown') {
    return value;
  }
  return undefined;
}

function normalizeInventorySpeech(raw: Record<string, unknown>): InventorySpeechItem[] {
  const list = Array.isArray(raw.items) ? raw.items : [];
  return list.flatMap((entry) => {
    if (!entry || typeof entry !== 'object') return [];
    const obj = entry as Record<string, unknown>;
    const inv = normalizeInventory(obj);
    const name = str(obj.name);
    if (!name) return [];
    const rawEntryMode = obj.entryMode === 'package' || obj.entryMode === 'unit' ? obj.entryMode : undefined;
    const rawPackageCount = positiveNumber(obj.packageCount);
    const rawPackageUnit = normalizePackageUnit(str(obj.packageUnit) || inv.inventory.packageUnit);
    const expiryDate = normalizeExpiryDate(obj.expiryDate);
    const dosageText = str(obj.dosageText);
    const matchedMedId = str(obj.matchedMedId);
    const packageQuantitySource = normalizePackageQuantitySource(obj.packageQuantitySource);

    const entryMode: 'package' | 'unit' | undefined = rawEntryMode
      ?? (rawPackageCount > 0 ? 'package' : undefined);
    const packageCount = rawPackageCount > 0 ? roundInventory(rawPackageCount) : undefined;
    const packageUnit = rawPackageUnit || (entryMode === 'package' ? inferSuggestedPackageUnit(name, dosageText, inv.inventory.unit) : undefined);

    if (packageUnit && (inv.inventory.packageQuantity || entryMode === 'package')) {
      inv.inventory.packageUnit = packageUnit;
    }
    if (entryMode === 'package' && packageCount && inv.inventory.packageQuantity && inv.inventory.remaining <= 0) {
      inv.inventory.remaining = roundInventory(packageCount * inv.inventory.packageQuantity);
    }

    return [{
      name,
      inventory: inv.inventory,
      confidence: conf(obj.confidence),
      action: obj.action === 'add' ? 'add' : 'set',
      ...(entryMode ? { entryMode } : {}),
      ...(packageCount ? { packageCount } : {}),
      ...(packageUnit ? { packageUnit } : {}),
      ...(packageQuantitySource ? { packageQuantitySource } : {}),
      ...(expiryDate ? { expiryDate } : {}),
      ...(dosageText ? { dosageText } : {}),
      ...(matchedMedId ? { matchedMedId } : {}),
      evidence: inv.evidence,
    }];
  });
}

/**
 * 结合药箱已有药品档案，对识别出的库存条目做确定性对齐：
 * - 若药单按盒/瓶识别且未明写不同规格，优先采用药箱已保存的每盒/每瓶数量并自动换算出总片数；
 * - 若识别结果直接把 unit 写成了「盒/瓶」，而匹配到的药箱药品以「片/粒/mL」记账，自动转为按包装模式；
 * - 兼容已有按片数返回的普通结果，不做破坏性改写。
 */
export function reconcileInventorySpeechItems(
  items: readonly InventorySpeechItem[],
  meds: readonly Medication[],
): InventorySpeechItem[] {
  const activeMeds = meds.filter((m) => !m.deleted);
  const byId = new Map(activeMeds.map((m) => [m.id, m]));

  const matchMed = (item: InventorySpeechItem): Medication | undefined => {
    if (item.matchedMedId && byId.has(item.matchedMedId)) return byId.get(item.matchedMedId);
    const keyword = normalizeEntryKey(item.name);
    if (!keyword) return undefined;
    const exact = activeMeds.filter((m) => normalizeEntryKey(m.name) === keyword);
    if (exact.length === 1) return exact[0];
    const aliasExact = activeMeds.filter((m) =>
      (m.identity?.ocrNames ?? []).some((alias) => normalizeEntryKey(alias) === keyword),
    );
    if (aliasExact.length === 1) return aliasExact[0];
    const fuzzy = activeMeds.filter((m) => {
      const candidate = normalizeEntryKey(m.name);
      return candidate.includes(keyword) || keyword.includes(candidate);
    });
    return fuzzy.length === 1 ? fuzzy[0] : undefined;
  };

  return items.map((source) => {
    const item = cloneInventoryEntry(source);
    const med = matchMed(item);
    if (med) item.matchedMedId = med.id;

    const targetUnit = med?.inventory?.unit?.trim() || med?.doseUnit?.trim() || '';
    const rawUnitIsContainer = isPackageContainerUnit(item.inventory.unit);
    const targetIsContainer = isPackageContainerUnit(targetUnit);

    // 模型若把「恩格列净 2盒」直接返回成了 remaining=2, unit="盒"，且药箱按片/粒记账（或默认非容器），转为按包装模式。
    if (!item.entryMode && rawUnitIsContainer && !targetIsContainer && item.inventory.remaining > 0) {
      item.entryMode = 'package';
      item.packageCount = roundInventory(item.inventory.remaining);
      item.packageUnit = normalizePackageUnit(item.inventory.unit) || '盒';
      item.inventory.packageUnit = item.packageUnit;
      item.inventory.unit = targetUnit || '片';
      item.inventory.remaining = 0;
    }

    if (item.entryMode === 'package') {
      const pkgUnit = normalizePackageUnit(item.packageUnit)
        || normalizePackageUnit(item.inventory.packageUnit)
        || (med?.inventory?.packageUnit ? getPackageUnit(med.inventory) : undefined)
        || inferSuggestedPackageUnit(med?.name || item.name, med?.dosageText || item.dosageText, targetUnit || item.inventory.unit);
      item.packageUnit = pkgUnit;
      item.inventory.packageUnit = pkgUnit;

      if (targetUnit && !isPackageContainerUnit(targetUnit)) {
        item.inventory.unit = targetUnit;
      } else if (!item.inventory.unit || isPackageContainerUnit(item.inventory.unit)) {
        item.inventory.unit = targetUnit || '片';
      }

      const catalogPkgQty = med?.inventory?.packageQuantity;
      const receiptExplicit = item.packageQuantitySource === 'receipt'
        && typeof item.inventory.packageQuantity === 'number'
        && item.inventory.packageQuantity > 0;

      if (!receiptExplicit && catalogPkgQty && catalogPkgQty > 0) {
        item.inventory.packageQuantity = catalogPkgQty;
        item.packageQuantitySource = 'catalog';
      } else if (item.inventory.packageQuantity && item.inventory.packageQuantity > 0) {
        item.packageQuantitySource ??= 'estimated';
      } else {
        item.packageQuantitySource = 'unknown';
      }

      if (item.packageCount && item.packageCount > 0 && item.inventory.packageQuantity && item.inventory.packageQuantity > 0) {
        item.inventory.remaining = roundInventory(item.packageCount * item.inventory.packageQuantity);
      }
    } else if (med?.inventory) {
      if (!item.inventory.packageQuantity && med.inventory.packageQuantity) {
        item.inventory.packageQuantity = med.inventory.packageQuantity;
      }
      if (!item.inventory.packageUnit && med.inventory.packageUnit) {
        item.inventory.packageUnit = med.inventory.packageUnit;
      }
    }

    return item;
  });
}

/**
 * 同名同单位的连续入库条目可以安全相加；盘点(set)或单位冲突必须保留为独立条目供用户核对。
 * 返回新对象，避免识别队列和核对表共享可变 inventory 引用。
 */
export function mergeInventoryEntryItems(items: readonly InventorySpeechItem[]): InventorySpeechItem[] {
  const merged: InventorySpeechItem[] = [];
  const addIndex = new Map<string, number>();
  for (const source of items) {
    const item = cloneInventoryEntry(source);
    const key = [
      normalizeEntryKey(item.name),
      normalizeEntryKey(item.inventory.unit),
      item.entryMode === 'package'
        ? `pkg:${normalizeEntryKey(item.packageUnit || item.inventory.packageUnit || '盒')}:${item.inventory.packageQuantity ?? ''}`
        : 'unit',
    ].join('\u0000');
    if (item.action !== 'add') {
      addIndex.delete(key);
      merged.push(item);
      continue;
    }
    const previousIndex = addIndex.get(key);
    const previous = previousIndex === undefined ? undefined : merged[previousIndex];
    if (!previous || previous.action !== 'add') {
      addIndex.set(key, merged.length);
      merged.push(item);
      continue;
    }
    previous.inventory.remaining = roundInventory(previous.inventory.remaining + item.inventory.remaining);
    if (previous.entryMode === 'package' && item.entryMode === 'package') {
      previous.packageCount = roundInventory((previous.packageCount ?? 0) + (item.packageCount ?? 0));
    }
    previous.inventory.packageQuantity ??= item.inventory.packageQuantity;
    previous.inventory.packageUnit ??= item.inventory.packageUnit;
    previous.packageUnit ??= item.packageUnit;
    previous.packageQuantitySource ??= item.packageQuantitySource;
    previous.expiryDate ??= item.expiryDate;
    previous.dosageText = previous.dosageText || item.dosageText;
    previous.matchedMedId ??= item.matchedMedId;
    previous.inventory.lowThreshold ??= item.inventory.lowThreshold;
    previous.inventory.sourceNote = [previous.inventory.sourceNote, item.inventory.sourceNote]
      .filter(Boolean)
      .join('；') || undefined;
    previous.confidence = Math.min(previous.confidence, item.confidence);
    if (item.evidence) {
      previous.evidence ??= { ocrNames: [], rawText: '' };
      previous.evidence.ocrNames = [...new Set([...previous.evidence.ocrNames, ...item.evidence.ocrNames])];
      previous.evidence.rawText = [previous.evidence.rawText, item.evidence.rawText].filter(Boolean).join('；');
    }
  }
  return merged;
}

function cloneInventoryEntry(item: InventorySpeechItem): InventorySpeechItem {
  return {
    ...item,
    inventory: { ...item.inventory },
    evidence: item.evidence ? { ocrNames: [...item.evidence.ocrNames], rawText: item.evidence.rawText } : undefined,
  };
}

function normalizeEntryKey(value: string): string {
  return value.trim().toLocaleLowerCase('zh-CN').replace(/[\s\-_]/gu, '');
}

function roundInventory(value: number): number {
  return Math.round((value + Number.EPSILON) * 10_000) / 10_000;
}

async function requestIdentify<T>(blob: Blob, mode: IdentifyMode, hint?: string, options: IdentifyRequestOptions = {}): Promise<T> {
  throwIfAborted(options.signal);
  // 压到 1280 长边，质量 0.8，尽量小但保留药盒细节
  const shrunk = await downscaleToJpeg(blob, 1280, 0.8);
  throwIfAborted(options.signal);
  const base64 = await blobToBase64(shrunk);
  return requestLocalLlm<T>(base64, mode, hint, options.session ?? await createIdentifySession(mode), options.signal);
}

async function requestLocalLlm<T>(base64: string, mode: IdentifyMode, hint: string | undefined, session: IdentifySession, signal?: AbortSignal): Promise<T> {
  return requestLocalLlmMulti<T>([base64], mode, hint, session, signal);
}

async function requestLocalLlmMulti<T>(
  base64Images: readonly string[],
  mode: IdentifyMode,
  hint: string | undefined,
  session: IdentifySession,
  signal?: AbortSignal,
): Promise<T> {
  const countPrefix = base64Images.length > 1
    ? `请按 ${mode} 模式联合识别这 ${base64Images.length} 张图片（交叉对照并去重）。`
    : `请按 ${mode} 模式识别这张图片。`;
  const userText = hint ? `${countPrefix}\n补充提示：${hint}` : countPrefix;
  const userContent = [
    { type: 'text', text: userText },
    ...base64Images.map((b64) => ({
      type: 'image_url',
      image_url: { url: `data:image/jpeg;base64,${b64}` },
    })),
  ];
  return requestLocalLlmMessages<T>(PROMPTS[mode], userContent, mode, session, signal, base64Images.length > 1 ? 75_000 : 45_000);
}

async function requestLocalLlmText<T>(
  systemPrompt: string,
  userText: string,
  mode: IdentifyMode,
  session: IdentifySession,
  signal?: AbortSignal,
): Promise<T> {
  return requestLocalLlmMessages<T>(systemPrompt, userText, mode, session, signal, 45_000);
}

async function requestLocalLlmMessages<T>(
  systemPrompt: string,
  userContent: unknown,
  mode: IdentifyMode,
  session: IdentifySession,
  signal?: AbortSignal,
  timeoutMs = 45_000,
): Promise<T> {
  let lastError: IdentifyError | undefined;
  for (;;) {
    try {
      const resp = await fetchWithTimeout(resolveLlmRequestBaseUrl(session.baseUrl) + '/chat/completions', {
        method: 'POST',
        headers: {
          'content-type': 'application/json',
          authorization: 'Bearer ' + session.apiKey,
        },
        body: JSON.stringify({
          model: session.model,
          messages: [
            { role: 'system', content: systemPrompt },
            { role: 'user', content: userContent },
          ],
          response_format: { type: 'json_object' },
          temperature: 0.1,
        }),
      }, signal, timeoutMs);
      if (!resp.ok) {
        // 中转错误体格式各异（{error:{message}} / {code,message} / 转发层的 {code,message}），统一取可读说明。
        const data = await resp.json().catch(() => ({}));
        const msg = serviceErrorDetail(data, resp.status);
        if (resp.status === 401 || resp.status === 403 || resp.status === 404
          || resp.status === 429 || resp.status >= 500) {
          throw new IdentifyRetryableError(msg, resp.status);
        }
        throw new IdentifyError(msg);
      }
      const payload = (await resp.json()) as { choices?: { message?: { content?: string } }[] };
      const raw = payload.choices?.[0]?.message?.content ?? '';
      const parsed = tryParseJson(raw);
      if (!parsed) throw new IdentifyError('AI 返回无法解析');
      return normalizeResult(parsed, mode) as T;
    } catch (error) {
      if (signal?.aborted) throw error;
      const retryable = error instanceof IdentifyRetryableError
        || (error instanceof Error && (error.name === 'AbortError' || error.name === 'TimeoutError'));
      lastError = error instanceof IdentifyError ? error : new IdentifyError('AI 请求失败');
      if (!retryable || !session.advance()) throw lastError;
    }
  }
}

function normalizeResult(
  raw: Record<string, unknown>,
  mode: IdentifyMode,
): IdentifyResult | PrescriptionSheetResult | InventoryIdentifyResult | InventorySpeechResult {
  if (mode === 'prescription_sheet' || mode === 'medication_batch') return normalizePrescriptionSheet(raw);
  if (mode === 'inventory_batch') {
    const items = mergeInventoryEntryItems(normalizeInventorySpeech(raw));
    return { items, confidence: conf(raw.confidence, items.length ? 0.7 : 0) };
  }
  if (mode === 'inventory') return normalizeInventory(raw);
  return normalizeMedicineBox(raw);
}

function normalizeMedicineBox(raw: Record<string, unknown>): IdentifyResult {
  const slots = normalizeSlots(raw.slots);
  const mealRels = normalizeMealRels(raw.mealRels ?? (raw as any).mealRel);
  const bySlot = normalizeMealRelsBySlot(raw.mealRelsBySlot, slots, mealRels);
  const evidence = asObject(raw.evidence);
  return {
    name: str(raw.name),
    dosageText: str(raw.dosageText),
    amountPerDose: str(raw.amountPerDose),
    slots,
    mealRels: mealRelsFromBySlot(bySlot),
    mealRelsBySlot: bySlot,
    evidence: {
      ocrNames: strArr(evidence.ocrNames),
      gtins: strArr(evidence.gtins),
      rawCodes: strArr(evidence.rawCodes),
    },
    confidence: conf(raw.confidence),
  };
}

function normalizePrescriptionSheet(raw: Record<string, unknown>): PrescriptionSheetResult {
  const items: PrescriptionItemDraft[] = [];
  for (const item of Array.isArray(raw.items) ? raw.items : []) {
    if (!item || typeof item !== 'object') continue;
    const obj = item as Record<string, unknown>;
    const name = str(obj.name);
    if (!name) continue;
    const slots = normalizeSlots(obj.slots);
    const mealRels = normalizeMealRels(obj.mealRels ?? (obj as any).mealRel);
    const bySlot = normalizeMealRelsBySlot(obj.mealRelsBySlot, slots, mealRels);
    items.push({
      name,
      dosageText: str(obj.dosageText),
      amountPerDose: str(obj.amountPerDose),
      slots,
      mealRels: mealRelsFromBySlot(bySlot),
      mealRelsBySlot: bySlot,
      notes: str(obj.notes, 1000),
      confidence: conf(obj.confidence, 0.6),
    });
  }
  return { items, confidence: conf(raw.confidence, items.length ? 0.7 : 0) };
}

function normalizeInventory(raw: Record<string, unknown>): InventoryIdentifyResult {
  const inventory = asObject(raw.inventory);
  const evidence = asObject(raw.evidence);
  const inv: MedicationInventory = {
    remaining: positiveNumber(inventory.remaining),
    unit: str(inventory.unit) || '片',
  };
  const packageQuantity = positiveNumber(inventory.packageQuantity);
  const packageUnit = normalizePackageUnit(str(inventory.packageUnit));
  const lowThreshold = positiveNumber(inventory.lowThreshold);
  if (packageQuantity > 0) inv.packageQuantity = packageQuantity;
  if (packageUnit) inv.packageUnit = packageUnit;
  if (lowThreshold > 0) inv.lowThreshold = lowThreshold;
  const sourceNote = str(inventory.sourceNote);
  if (sourceNote) inv.sourceNote = sourceNote;
  return {
    name: str(raw.name),
    inventory: inv,
    evidence: {
      ocrNames: strArr(evidence.ocrNames),
      rawText: str(evidence.rawText),
    },
    confidence: conf(raw.confidence),
  };
}

function tryParseJson(s: string): Record<string, unknown> | null {
  const text = s.trim().replace(/^```(?:json)?\s*|\s*```$/g, '');
  try {
    const obj = JSON.parse(text);
    return obj && typeof obj === 'object' ? obj as Record<string, unknown> : null;
  } catch {
    const match = text.match(/\{[\s\S]*\}/);
    if (!match) return null;
    try {
      const obj = JSON.parse(match[0]);
      return obj && typeof obj === 'object' ? obj as Record<string, unknown> : null;
    } catch {
      return null;
    }
  }
}

function normalizeSlots(value: unknown): Slot[] {
  const set = new Set<Slot>();
  for (const item of Array.isArray(value) ? value : []) {
    if (item === 'with_meal') set.add('noon');
    else if (typeof item === 'string' && (VALID_SLOTS as string[]).includes(item)) set.add(item as Slot);
  }
  return VALID_SLOTS.filter((slot) => set.has(slot));
}

function normalizeMealRels(value: unknown): MealRel[] {
  const set = new Set<MealRel>();
  for (const item of Array.isArray(value) ? value : [value]) {
    if (typeof item === 'string' && (VALID_MEAL as string[]).includes(item)) set.add(item as MealRel);
  }
  return VALID_MEAL.filter((rel) => set.has(rel));
}

function asObject(value: unknown): Record<string, unknown> {
  return value && typeof value === 'object' ? value as Record<string, unknown> : {};
}

function str(value: unknown, maxLength = 160): string {
  return typeof value === 'string' ? value.trim().slice(0, maxLength) : '';
}

function strArr(value: unknown, maxItems = 16, maxLength = 160): string[] {
  return Array.isArray(value)
    ? value.filter((item): item is string => typeof item === 'string' && item.trim().length > 0).slice(0, maxItems).map((item) => item.trim().slice(0, maxLength))
    : [];
}

function conf(value: unknown, fallback = 0): number {
  return typeof value === 'number' && Number.isFinite(value) ? Math.max(0, Math.min(1, value)) : fallback;
}

function positiveNumber(value: unknown): number {
  return typeof value === 'number' && Number.isFinite(value) && value > 0 ? value : 0;
}

async function blobToBase64(blob: Blob): Promise<string> {
  return new Promise((resolve, reject) => {
    const r = new FileReader();
    r.onload = () => {
      const s = String(r.result);
      const i = s.indexOf(',');
      resolve(i >= 0 ? s.slice(i + 1) : s);
    };
    r.onerror = () => reject(r.error);
    r.readAsDataURL(blob);
  });
}

async function fetchWithTimeout(url: string, init: RequestInit, externalSignal?: AbortSignal, timeoutMs = 45_000): Promise<Response> {
  const controller = new AbortController();
  const abort = () => controller.abort();
  externalSignal?.addEventListener('abort', abort, { once: true });
  const timeout = window.setTimeout(abort, timeoutMs);
  try {
    return await fetch(url, { ...init, signal: controller.signal });
  } catch (error) {
    if (externalSignal?.aborted) throw error;
    if (error instanceof DOMException && (error.name === 'AbortError' || error.name === 'TimeoutError')) {
      throw new IdentifyRetryableError('请求超时，请检查网络后重试');
    }
    throw new IdentifyRetryableError('连不上 AI 服务，请检查网络或设置里的服务地址');
  } finally {
    window.clearTimeout(timeout);
    externalSignal?.removeEventListener('abort', abort);
  }
}

function throwIfAborted(signal?: AbortSignal): void {
  if (signal?.aborted) throw new DOMException('识别已取消', 'AbortError');
}

/** 按比例缩到 maxSide 长边，输出 JPEG。失败回退原图 */
async function downscaleToJpeg(blob: Blob, maxSide: number, quality: number): Promise<Blob> {
  try {
    const bmp = await createImageBitmap(blob);
    const scale = Math.min(1, maxSide / Math.max(bmp.width, bmp.height));
    const w = Math.round(bmp.width * scale);
    const h = Math.round(bmp.height * scale);
    const canvas = document.createElement('canvas');
    canvas.width = w;
    canvas.height = h;
    const ctx = canvas.getContext('2d');
    if (!ctx) return blob;
    ctx.drawImage(bmp, 0, 0, w, h);
    return await new Promise<Blob>((resolve) => {
      canvas.toBlob((b) => resolve(b || blob), 'image/jpeg', quality);
    });
  } catch {
    return blob;
  }
}
