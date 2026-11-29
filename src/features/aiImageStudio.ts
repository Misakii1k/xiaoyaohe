/**
 * AI 药盒生图与修图双模引擎 (AI Medicine Box Image Studio)
 *
 * 同时支持两种格式与接口：
 * 1. 原图修图增强 (/images/edits, multipart/form-data):
 *    - 类似「扫描全能王」，将拍摄药盒照片替换为纯白底、矫正透视并增强字迹清晰度
 *    - 100% 保真保留原图文字、厂商 Logo 与配色
 * 2. 商业文生大图 (/images/generations, application/json):
 *    - 商业静物展台摄影 Prompt 驱动，支持有图（特征提取驱动）与无图（药品特征推测）
 *    - 兼容几乎所有主流 OpenAI 格式生图服务商（DALL·E 3、通义万相、CogView、FLUX 等）
 * 3. 自动回退策略 (Auto Mode):
 *    - 有原图时优先尝试 /images/edits 高保真修图
 *    - 若服务商不支持 edits（返回 404/405/501），自动无缝平滑回退至 /images/generations 文生大图
 * 4. 压缩保护:
 *    - 所有输出统一通过 compressBoxPhoto 限制在 720px / 220KB 内，杜绝 WebView 内存溢出
 */

import {
  getEffectiveImageGenConfig,
  getEffectiveImageChatConfig,
  getActiveLlmProvider,
  type ImageAspectRatio,
  type ImageQuality,
} from '../ai/llmConfig';
import { compressBoxPhoto } from './medPhotos';
import { reportSilentFailure } from '../app/diagnostics';
import { requestResponsesText } from '../ai/responsesApi';
import { resolveLlmRequestBaseUrl } from '../ai/llmRelay';
import { serviceErrorDetail } from '../ai/serviceError';

export interface MedVisualFeatures {
  name: string;
  dosageText: string;
  form?: 'paper_box' | 'bottle' | 'blister_pack' | 'other';
  boxColorTheme?: string;
  featureNotes?: string;
}

export interface GeneratePackshotOptions {
  photoBlob?: Blob;
  name: string;
  dosageText?: string;
  signal?: AbortSignal;
  onProgress?: (stepText: string) => void;
}

export class ImageGenError extends Error {
  constructor(message: string, public statusCode?: number) {
    super(message);
    this.name = 'ImageGenError';
  }
}

/** 模式 A (edits)：原图修图 Prompt 预设 */
export const PROMPT_CLEAN = [
  'Clean up this medicine box photo: remove the background and replace with pure white,',
  'remove any hands, fingers, or background clutter, correct perspective to flat straight-on front view,',
  'enhance sharpness and contrast.',
  'Keep every text character, logo, color, and layout element exactly as they appear in the original.',
  'Do not redesign, do not add or remove any visual elements.',
].join(' ');

export const PROMPT_SCANNER = [
  'Process this medicine packaging photo as a high-quality flatbed scanner would:',
  'pure white background, seamless and clean, perfectly rectangular flat front elevation view facing the camera directly,',
  'remove all hands, fingers, holding gestures, and shadows, enhance text sharpness.',
  'Preserve all original text, logos, graphics, and colors with 100% fidelity.',
  'Do not alter, redesign, or reinterpret any part of the packaging.',
].join(' ');

/** edits 模式默认生效的修图 Prompt */
const ACTIVE_EDIT_PROMPT = PROMPT_SCANNER;

/** 模式 B (generations)：构建用于商业展台摄影的 Prompt（正面平视大图） */
export function buildStudioPackshotPrompt(
  features: MedVisualFeatures,
  hasReferenceImage = false,
): string {
  const title = features.name.trim() || 'Pharmaceutical Medicine';
  const spec = features.dosageText.trim() ? `with printed specification "${features.dosageText.trim()}"` : '';
  const colors = features.boxColorTheme?.trim() || 'clean clinical white and pharmaceutical green or blue';
  const notes = features.featureNotes?.trim() || 'clean minimalist clinical packaging style';
  const formDesc = features.form === 'bottle'
    ? 'cylindrical medical plastic pill bottle with white safety screw cap and clean printed label'
    : 'crisp rectangular pharmaceutical paper packaging carton box';

  const viewDesc = features.form === 'bottle'
    ? 'Direct eye-level front view facing the camera straight-on, centered, displaying the front label clearly.'
    : 'Direct straight-on front view (eye-level frontal orthographic product shot), facing the camera directly, perfectly flat and horizontal with zero tilt, zero rotation, no 3D side angle, no isometric slant, strictly showing exclusively the complete front face of the medicine box.';

  const referenceDirective = hasReferenceImage
    ? '提取出参考素材中的药盒图片，去除手持与多余杂物，变成纯白底正面平视大图的形式。Extract and isolate the medicine packaging box from the reference photo, removing any hands, fingers, holding gestures, or background clutter. Display the isolated box as a crisp, flat front-facing studio packshot.'
    : '';

  return [
    referenceDirective,
    `Commercial pharmaceutical product photography, studio packshot of a single ${formDesc}.`,
    `Seamless pure white background with soft subtle contact drop shadow directly beneath the base of the box.`,
    viewDesc,
    `The packaging prominently and legibly displays the medicine name "${title}" in sharp, crisp typography, ${spec}.`,
    `Packaging color palette: ${colors}. Graphic design details: ${notes}.`,
    `Studio softbox diffuse lighting, 8k resolution, razor-sharp focus, professional medical advertisement product shot, immaculate paper texture, straight edges, no background clutter, no hands, no human.`,
  ].filter(Boolean).join(' ');
}

/** 从药名中推测默认的包装形式与色系（无原图或特征提取失败时的保底） */
export function inferDefaultVisualFeatures(name: string, dosageText?: string): MedVisualFeatures {
  const lower = (name + ' ' + (dosageText || '')).toLowerCase();
  let form: MedVisualFeatures['form'] = 'paper_box';
  let boxColorTheme = 'clean medical white and cyan-blue accents';

  if (lower.includes('瓶') || lower.includes('糖浆') || lower.includes('滴剂') || lower.includes('喷雾')) {
    form = 'bottle';
    boxColorTheme = 'amber translucent bottle with clean white printed label';
  } else if (lower.includes('胶囊')) {
    form = 'paper_box';
    boxColorTheme = 'crisp white carton with coral red and navy blue modern waves';
  } else if (lower.includes('钙') || lower.includes('维') || lower.includes('素')) {
    form = 'paper_box';
    boxColorTheme = 'crisp white carton with emerald green and sky blue medical banners';
  } else if (lower.includes('消炎') || lower.includes('头孢') || lower.includes('阿莫西林')) {
    form = 'paper_box';
    boxColorTheme = 'pure white carton with royal blue stripe and red cross logo';
  }

  return {
    name,
    dosageText: dosageText || '',
    form,
    boxColorTheme,
    featureNotes: 'standard modern Chinese pharmaceutical package styling, sleek layout',
  };
}

/** 提取原图包装视觉特征；独立看图模型失败时回落到主对话模型，再回落到本地推断。 */
export async function extractVisualFeatures(
  photoBlob: Blob,
  name: string,
  dosageText?: string,
  signal?: AbortSignal,
): Promise<MedVisualFeatures> {
  const fallback = inferDefaultVisualFeatures(name, dosageText);
  const chat = getEffectiveImageChatConfig();
  if (!chat.configured) return fallback;

  const candidates: Array<{ baseUrl: string; apiKey: string; model: string }> = [
    { baseUrl: chat.baseUrl, apiKey: chat.apiKey, model: chat.model },
  ];
  // 独立看图模型不可用时，补一次主对话模型；两边同源就不重复请求。
  if (chat.isDedicated) {
    const main = getActiveLlmProvider();
    if (main.baseUrl && main.apiKey && main.model && main.baseUrl !== chat.baseUrl) {
      candidates.push({ baseUrl: main.baseUrl, apiKey: main.apiKey, model: main.model });
    }
  }

  let base64: string;
  try {
    base64 = await blobToBase64(photoBlob);
  } catch (error) {
    reportSilentFailure('aiImageStudio.encodePhoto', error);
    return fallback;
  }
  if (signal?.aborted) return fallback;

  for (const candidate of candidates) {
    try {
      const parsed = await requestFeatureExtraction(candidate, base64, name, dosageText, signal);
      if (parsed) {
        return {
          name: (parsed.name || name || fallback.name).trim(),
          dosageText: (parsed.dosageText || dosageText || fallback.dosageText).trim(),
          form: parsed.form === 'bottle' ? 'bottle' : 'paper_box',
          boxColorTheme: parsed.boxColorTheme || fallback.boxColorTheme,
          featureNotes: parsed.featureNotes || fallback.featureNotes,
        };
      }
    } catch (error) {
      reportSilentFailure('aiImageStudio.extractFeatures', error);
      if (signal?.aborted) return fallback;
    }
  }
  return fallback;
}

const FEATURE_SYSTEM_PROMPT =
  '你是医药包装视觉分析助手。观察该药盒照片，提取其外观特征并仅输出严格 JSON，不要 markdown、不要解释。'
  + '格式：{"name":"药名，可参考用户提供","dosageText":"规格","boxColorTheme":"包装主辅配色描述，如：纯白底配蓝绿条纹","form":"paper_box或bottle","featureNotes":"包装主要图案特征用英文简述，如：green wave pattern with silver logo"}';

/** 单次视觉特征提取请求；拿不到完整 JSON 时返回 null 交给下一家。 */
async function requestFeatureExtraction(
  cfg: { baseUrl: string; apiKey: string; model: string },
  base64: string,
  name: string,
  dosageText?: string,
  signal?: AbortSignal,
): Promise<Partial<MedVisualFeatures> | null> {
  const userText = `已知药名: ${name || '未知'}, 规格: ${dosageText || '未知'}。请分析图中的药盒包装外观。`;
  const imageDataUrl = `data:image/jpeg;base64,${base64}`;
  const chatUrl = resolveChatEndpoint(cfg.baseUrl);
  const resp = await fetch(chatUrl, {
    method: 'POST',
    headers: {
      'content-type': 'application/json',
      authorization: 'Bearer ' + cfg.apiKey,
    },
    body: JSON.stringify({
      model: cfg.model,
      messages: [
        { role: 'system', content: FEATURE_SYSTEM_PROMPT },
        {
          role: 'user',
          content: [
            { type: 'text', text: userText },
            { type: 'image_url', image_url: { url: imageDataUrl } },
          ],
        },
      ],
      response_format: { type: 'json_object' },
      temperature: 0.2,
    }),
    signal: signal ? AbortSignal.any([signal, AbortSignal.timeout(12_000)]) : AbortSignal.timeout(12_000),
  });

  if (!resp.ok) {
    // 有些中转只实现新版 /responses，没有 /chat/completions；自动改道再试一次。
    if (resp.status === 404 || resp.status === 405 || resp.status === 501) {
      return requestFeatureViaResponses(cfg, userText, imageDataUrl, signal);
    }
    return null;
  }
  const data = await resp.json() as { choices?: Array<{ message?: { content?: string | Array<{ text?: string }> } }> };
  const raw = data.choices?.[0]?.message?.content;
  const content = typeof raw === 'string'
    ? raw
    : Array.isArray(raw)
      ? raw.map((part) => part?.text || '').join('')
      : '';
  return parseFeatureJson(content);
}

/** 走 OpenAI Responses API 兜底提取；结构与 chat 版保持同一套解析。 */
async function requestFeatureViaResponses(
  cfg: { baseUrl: string; apiKey: string; model: string },
  userText: string,
  imageDataUrl: string,
  signal?: AbortSignal,
): Promise<Partial<MedVisualFeatures> | null> {
  try {
    const text = await requestResponsesText({
      baseUrl: cfg.baseUrl,
      apiKey: cfg.apiKey,
      model: cfg.model,
      system: FEATURE_SYSTEM_PROMPT,
      userText,
      imageDataUrl,
      json: true,
      signal,
      timeoutMs: 20_000,
    });
    return parseFeatureJson(text);
  } catch (error) {
    reportSilentFailure('aiImageStudio.extractFeaturesResponses', error);
    return null;
  }
}

/** 兼容 ```json 代码块和前后解释文字，只取最外层 JSON 对象。 */
function parseFeatureJson(content: string): Partial<MedVisualFeatures> | null {
  const cleaned = content.replace(/^```(?:json)?\s*/i, '').replace(/\s*```$/, '').trim();
  const start = cleaned.indexOf('{');
  const end = cleaned.lastIndexOf('}');
  if (start < 0 || end <= start) return null;
  try {
    return JSON.parse(cleaned.slice(start, end + 1)) as Partial<MedVisualFeatures>;
  } catch {
    return null;
  }
}

/** 核心调度入口：根据配置与入参调用 edits 或 generations 接口，并自动平滑回退 */
export async function generateMedPackshot(options: GeneratePackshotOptions): Promise<Blob> {
  const { photoBlob, name, dosageText, signal, onProgress } = options;

  const config = getEffectiveImageGenConfig();
  if (!config.isConfigured) {
    throw new ImageGenError('未配置 AI 生图服务（请在「设置」中配置生图 API 或主 AI 密钥）');
  }

  if (signal?.aborted) throw new DOMException('Aborted', 'AbortError');

  const mode = config.endpointMode || 'auto';
  const cleanBaseUrl = config.baseUrl.trim();

  // 文生大图工作流（支持可选参考图进行图生图）
  const runGenerations = async (referencePhotoBase64?: string): Promise<Blob> => {
    let features: MedVisualFeatures;
    if (photoBlob && photoBlob.size > 0) {
      onProgress?.('正在分析药盒外观特征…');
      features = await extractVisualFeatures(photoBlob, name, dosageText, signal);
    } else {
      features = inferDefaultVisualFeatures(name, dosageText);
    }

    if (signal?.aborted) throw new DOMException('Aborted', 'AbortError');

    const prompt = buildStudioPackshotPrompt(features, Boolean(referencePhotoBase64));
    onProgress?.(referencePhotoBase64 ? '正在提取药盒并生成正面大图…' : '正在生成商业级正面大图…');

    const imageUrl = resolveImageGenUrl(cleanBaseUrl);
    let raw: Blob;
    try {
      raw = await requestImageGeneration(imageUrl, config, prompt, true, signal, referencePhotoBase64);
    } catch (firstErr) {
      if (signal?.aborted) throw firstErr;
      // 若携带参考图图生图失败，回退尝试纯文生图
      if (referencePhotoBase64) {
        try {
          return await runGenerations(undefined);
        } catch {
          // 继续向下尝试无 b64 的普通模式
        }
      }
      // 部分服务商不支持 Base64，回退至普通 url 模式
      try {
        raw = await requestImageGeneration(imageUrl, config, prompt, false, signal);
      } catch {
        throw firstErr;
      }
    }
    return raw;
  };

  // 原图修图工作流
  const runEdits = async (): Promise<Blob> => {
    if (!photoBlob || photoBlob.size === 0) {
      throw new ImageGenError('修图模式需要药盒照片，请先拍照或选图');
    }
    onProgress?.('正在通过修图接口增强药盒照片…');
    const editUrl = resolveImageEditUrl(cleanBaseUrl);
    const contextHint = name.trim()
      ? ` The medicine name on the box is "${name.trim()}"${dosageText?.trim() ? `, specification: "${dosageText.trim()}"` : ''}.`
      : '';
    const prompt = ACTIVE_EDIT_PROMPT + contextHint;
    return await requestImageEdit(editUrl, config, photoBlob, prompt, signal);
  };

  let rawBlob: Blob;
  const modelLower = config.model.toLowerCase();
  const isAgnes = modelLower.includes('agnes');

  if (mode === 'generations' || cleanBaseUrl.endsWith('/images/generations')) {
    const photoB64 = (photoBlob && photoBlob.size > 0 && isAgnes) ? await blobToBase64(photoBlob) : undefined;
    rawBlob = await runGenerations(photoB64);
  } else if (mode === 'edits' || cleanBaseUrl.endsWith('/images/edits')) {
    try {
      rawBlob = await runEdits();
    } catch (error) {
      if (signal?.aborted) throw error;
      if (error instanceof ImageGenError && (error.statusCode === 404 || error.statusCode === 405)) {
        throw new ImageGenError(
          '当前 AI 服务商不支持图片编辑接口（/images/edits）。请在设置中切换为「文生大图」模式或更换为支持该接口的模型（如 GPT Image 系列）。',
          error.statusCode,
        );
      }
      throw error;
    }
  } else {
    // 自动模式 (auto)
    if (photoBlob && photoBlob.size > 0) {
      if (isAgnes) {
        // Agnes 原生在 /images/generations 中通过 extra_body.image 实现图生图
        onProgress?.('正在通过图生图接口增强药盒照片…');
        const photoB64 = await blobToBase64(photoBlob);
        rawBlob = await runGenerations(photoB64);
      } else {
        try {
          rawBlob = await runEdits();
        } catch (error) {
          if (signal?.aborted) throw error;
          onProgress?.('当前服务商不支持修图接口，正在自动切换为图生图/文生大图…');
          const photoB64 = await blobToBase64(photoBlob);
          try {
            rawBlob = await runGenerations(photoB64);
          } catch {
            rawBlob = await runGenerations(undefined);
          }
        }
      }
    } else {
      // 没有原图时直接文生大图
      rawBlob = await runGenerations();
    }
  }

  if (!rawBlob || rawBlob.size === 0) {
    throw new ImageGenError('AI 未返回有效的图片数据');
  }

  if (signal?.aborted) throw new DOMException('Aborted', 'AbortError');

  onProgress?.('正在压缩优化药盒图片…');
  // 高清出图保留到 1080px，手机上放大看药盒文字更清楚；标准仍压到 720px 省内存。
  const compressed = await compressBoxPhoto(
    rawBlob,
    config.quality === 'high' ? { maxEdge: 1080, targetBytes: 260_000 } : undefined,
  );
  return compressed;
}

/** 通过 multipart/form-data 调用 /images/edits 接口 */
export async function requestImageEdit(
  url: string,
  config: { apiKey: string; model: string },
  imageBlob: Blob,
  prompt: string,
  signal?: AbortSignal,
): Promise<Blob> {
  const form = new FormData();
  const imageFile = new File(
    [imageBlob],
    'medicine_box.png',
    { type: imageBlob.type || 'image/png' },
  );
  form.append('image', imageFile);
  form.append('prompt', prompt);
  form.append('model', config.model);
  form.append('n', '1');
  form.append('size', '1024x1024');

  const resp = await fetch(url, {
    method: 'POST',
    headers: {
      authorization: 'Bearer ' + config.apiKey,
    },
    body: form,
    signal: signal ? AbortSignal.any([signal, AbortSignal.timeout(90_000)]) : AbortSignal.timeout(90_000),
  });

  if (!resp.ok) {
    const errorData = await resp.json().catch(() => ({}));
    throw new ImageGenError(`图片编辑服务返回异常：${serviceErrorDetail(errorData, resp.status)}`, resp.status);
  }

  const json = await resp.json() as {
    data?: Array<{ b64_json?: string; url?: string }>;
  };

  const item = json.data?.[0];
  if (!item) throw new ImageGenError('服务商返回的数据中没有包含图片');

  if (item.b64_json) {
    return base64ToBlob(item.b64_json, 'image/png');
  }

  if (item.url) {
    const imgResp = await fetch(item.url, {
      signal: signal ? AbortSignal.any([signal, AbortSignal.timeout(30_000)]) : AbortSignal.timeout(30_000),
    });
    if (!imgResp.ok) throw new ImageGenError(`拉取增强后的图片失败（HTTP ${imgResp.status}）`);
    return await imgResp.blob();
  }

  throw new ImageGenError('未能从返回结果中解析出图片');
}

/** 按模型能力把「画面比例 + 清晰度」换算成各家接口认的尺寸参数。 */
export function resolveImageGenParams(
  model: string,
  aspectRatio: ImageAspectRatio = '1:1',
  quality: ImageQuality = 'standard',
): { size: string; ratio?: string; quality?: string } {
  const lower = model.toLowerCase();
  const wide = aspectRatio === '4:3' || aspectRatio === '16:9';
  const tall = aspectRatio === '3:4';

  // Agnes 原生用 1K/2K + 比例字符串
  if (lower.includes('agnes')) {
    return { size: quality === 'high' ? '2K' : '1K', ratio: aspectRatio };
  }
  // DALL·E 3 只认三档尺寸 + standard/hd
  if (lower.startsWith('dall-e-3')) {
    return {
      size: wide ? '1792x1024' : tall ? '1024x1792' : '1024x1024',
      ...(quality === 'high' ? { quality: 'hd' } : {}),
    };
  }
  // GPT Image 系列支持横竖长边尺寸 + high 清晰度
  if (lower.startsWith('gpt-image')) {
    return {
      size: wide ? '1536x1024' : tall ? '1024x1536' : '1024x1024',
      ...(quality === 'high' ? { quality: 'high' } : {}),
    };
  }
  // 通用中转：给长边尺寸，被拒时自动退回 1024x1024，不额外发 quality 免得踩雷
  return { size: wide ? '1536x1024' : tall ? '1024x1536' : '1024x1024' };
}

/** 通过 JSON 调用 /images/generations 接口 */
export async function requestImageGeneration(
  url: string,
  config: { apiKey: string; model: string; aspectRatio?: ImageAspectRatio; quality?: ImageQuality },
  prompt: string,
  requestB64: boolean,
  signal?: AbortSignal,
  inputImageBase64?: string,
): Promise<Blob> {
  const modelLower = config.model.toLowerCase();
  const isAgnes = modelLower.includes('agnes');
  const isOpenAiStandard = modelLower.startsWith('dall-e') || modelLower.startsWith('gpt-image');
  const params = resolveImageGenParams(config.model, config.aspectRatio, config.quality);
  const referenceDataUri = inputImageBase64
    ? (inputImageBase64.startsWith('data:')
      ? inputImageBase64
      : `data:image/jpeg;base64,${inputImageBase64}`)
    : undefined;

  // includeSpecs=false 是给 400/422 的极简重试：只保留模型与提示词，尺寸/清晰度回到服务商默认。
  const buildBody = (includeSpecs: boolean): Record<string, unknown> => {
    const body: Record<string, unknown> = {
      model: config.model,
      prompt,
    };

    if (isAgnes) {
      if (includeSpecs) {
        body.size = params.size;
        body.ratio = params.ratio;
      }
      if (requestB64) {
        body.return_base64 = true;
        body.extra_body = { response_format: 'b64_json' };
      }
      if (referenceDataUri) {
        const extra = (body.extra_body as Record<string, unknown>) || {};
        extra.image = [referenceDataUri];
        body.extra_body = extra;
      }
      return body;
    }

    if (isOpenAiStandard) {
      if (includeSpecs) {
        body.size = params.size;
        if (params.quality) body.quality = params.quality;
      }
      body.n = 1;
      if (requestB64) body.response_format = 'b64_json';
      return body;
    }

    // 通用兼容模式（中转、Flux、CogView 等）
    if (includeSpecs) body.size = params.size;
    if (requestB64) {
      body.return_base64 = true;
      body.response_format = 'b64_json';
      body.extra_body = { response_format: 'b64_json' };
    }
    if (referenceDataUri) {
      const extra = (body.extra_body as Record<string, unknown>) || {};
      extra.image = [referenceDataUri];
      body.extra_body = extra;
    }
    return body;
  };

  const post = (body: Record<string, unknown>): Promise<Response> => fetch(url, {
    method: 'POST',
    headers: {
      'content-type': 'application/json',
      authorization: 'Bearer ' + config.apiKey,
    },
    body: JSON.stringify(body),
    signal: signal ? AbortSignal.any([signal, AbortSignal.timeout(90_000)]) : AbortSignal.timeout(90_000),
  });

  let body = buildBody(true);
  let resp = await post(body);
  // 限流和临时服务端故障退避重试一次，避免高峰时段直接失败。
  if (!resp.ok && isRetryableImageStatus(resp.status)) {
    await delayWithSignal(600, signal);
    resp = await post(body);
  }
  // 尺寸/清晰度不被支持时退回极简请求，保住这次出图。
  if (!resp.ok && (resp.status === 400 || resp.status === 422)) {
    body = buildBody(false);
    resp = await post(body);
  }

  if (!resp.ok) {
    const errorData = await resp.json().catch(() => ({}));
    throw new ImageGenError(`生图服务返回异常：${serviceErrorDetail(errorData, resp.status)}`, resp.status);
  }

  // 少数服务商直接回图片二进制。
  const contentType = resp.headers?.get?.('content-type') || '';
  if (contentType.startsWith('image/')) {
    return await resp.blob();
  }

  const json = await resp.json() as {
    data?: Array<{ b64_json?: string; url?: string; image?: string; b64?: string }> | { b64_json?: string; url?: string };
    images?: Array<{ url?: string; b64_json?: string }>;
    output?: Array<{ url?: string; b64_json?: string }>;
    image?: string;
    url?: string;
  };

  const firstOf = (value: unknown): Record<string, unknown> | undefined => {
    if (Array.isArray(value)) return value[0] as Record<string, unknown> | undefined;
    if (value && typeof value === 'object') return value as Record<string, unknown>;
    return undefined;
  };
  const item = firstOf(json.data) ?? firstOf(json.images) ?? firstOf(json.output);
  const b64 = (typeof item?.b64_json === 'string' && item.b64_json)
    || (typeof item?.image === 'string' && item.image)
    || (typeof item?.b64 === 'string' && item.b64)
    || (typeof json.image === 'string' ? json.image : undefined);

  if (b64) {
    return base64ToBlob(b64, mimeFromBase64Payload(b64));
  }

  const urlStr = typeof item?.url === 'string' ? item.url : (typeof json.url === 'string' ? json.url : undefined);
  if (urlStr) {
    if (urlStr.startsWith('data:')) {
      return base64ToBlob(urlStr, mimeFromBase64Payload(urlStr));
    }
    try {
      const imgResp = await fetch(urlStr, {
        signal: signal ? AbortSignal.any([signal, AbortSignal.timeout(20_000)]) : AbortSignal.timeout(20_000),
      });
      if (!imgResp.ok) throw new ImageGenError(`拉取生成的图片失败（HTTP ${imgResp.status}）`);
      return await imgResp.blob();
    } catch (fetchErr) {
      if (signal?.aborted) throw fetchErr;
      if (urlStr.includes('storage.googleapis.com')) {
        throw new ImageGenError('AI 服务商返回了 Google Cloud Storage 图片直链，当前网络环境或跨域限制无法直接下载。建议配置支持 Base64 返回的模型或中转。');
      }
      throw new ImageGenError(`拉取生成的图片失败: ${fetchErr instanceof Error ? fetchErr.message : String(fetchErr)}`);
    }
  }

  throw new ImageGenError('未能从返回结果中解析出图片');
}

function isRetryableImageStatus(status: number): boolean {
  return status === 408 || status === 429 || status === 500 || status === 502 || status === 503 || status === 504;
}

function delayWithSignal(ms: number, signal?: AbortSignal): Promise<void> {
  return new Promise((resolve, reject) => {
    if (signal?.aborted) {
      reject(new DOMException('Aborted', 'AbortError'));
      return;
    }
    const timer = setTimeout(resolve, ms);
    signal?.addEventListener('abort', () => {
      clearTimeout(timer);
      reject(new DOMException('Aborted', 'AbortError'));
    }, { once: true });
  });
}

function mimeFromBase64Payload(payload: string): string {
  const match = /^data:([^;,]+)[;,]/.exec(payload);
  return match?.[1] || 'image/png';
}

// 三个端点拼接函数最后都过一遍 resolveLlmRequestBaseUrl：不开放跨域的中转站换成同源转发地址，其余原样。
export function resolveImageEditUrl(baseUrl: string): string {
  const clean = baseUrl.replace(/\/+$/, '');
  if (clean.endsWith('/images/edits')) return resolveLlmRequestBaseUrl(clean);
  if (clean.endsWith('/images/generations')) return resolveLlmRequestBaseUrl(clean.replace('/images/generations', '/images/edits'));
  if (clean.endsWith('/v1')) return resolveLlmRequestBaseUrl(`${clean}/images/edits`);
  return resolveLlmRequestBaseUrl(`${clean}/v1/images/edits`);
}

export function resolveImageGenUrl(baseUrl: string): string {
  const clean = baseUrl.replace(/\/+$/, '');
  if (clean.endsWith('/images/generations')) return resolveLlmRequestBaseUrl(clean);
  if (clean.endsWith('/images/edits')) return resolveLlmRequestBaseUrl(clean.replace('/images/edits', '/images/generations'));
  if (clean.endsWith('/v1')) return resolveLlmRequestBaseUrl(`${clean}/images/generations`);
  return resolveLlmRequestBaseUrl(`${clean}/v1/images/generations`);
}

function resolveChatEndpoint(baseUrl: string): string {
  const clean = baseUrl.replace(/\/+$/, '');
  if (clean.endsWith('/chat/completions')) return resolveLlmRequestBaseUrl(clean);
  if (clean.endsWith('/v1')) return resolveLlmRequestBaseUrl(`${clean}/chat/completions`);
  return resolveLlmRequestBaseUrl(`${clean}/v1/chat/completions`);
}

async function blobToBase64(blob: Blob): Promise<string> {
  const buf = await blob.arrayBuffer();
  const bytes = new Uint8Array(buf);
  let binary = '';
  const len = bytes.byteLength;
  for (let i = 0; i < len; i++) {
    binary += String.fromCharCode(bytes[i]!);
  }
  return btoa(binary);
}

function base64ToBlob(base64: string, mimeType = 'image/png'): Blob {
  const cleanBase64 = base64.includes(',') ? (base64.split(',')[1] || '') : base64;
  const byteChars = atob(cleanBase64);
  const byteNumbers = new Array(byteChars.length);
  for (let i = 0; i < byteChars.length; i++) {
    byteNumbers[i] = byteChars.charCodeAt(i);
  }
  const byteArray = new Uint8Array(byteNumbers);
  return new Blob([byteArray], { type: mimeType });
}
