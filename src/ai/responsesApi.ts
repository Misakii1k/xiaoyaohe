// OpenAI 新版 Responses API 的最小兼容层。
// 部分中转只开 /responses，没有 /chat/completions；这里负责发请求并把各种返回形态统一成文本。
// 只用于看图特征提取与连通性探测，不接管助手对话（助手仍依赖 Chat Completions 的流式与工具协议）。

import { resolveLlmRequestBaseUrl } from './llmRelay';
import { serviceErrorDetail } from './serviceError';

export class ResponsesHttpError extends Error {
  constructor(message: string, public status: number) {
    super(message);
    this.name = 'ResponsesHttpError';
  }
}

export function resolveResponsesUrl(baseUrl: string): string {
  // 先把不开放跨域的中转站换成转发地址，再按原路径拼端点。
  const clean = resolveLlmRequestBaseUrl(baseUrl);
  if (clean.endsWith('/responses')) return clean;
  if (clean.endsWith('/v1')) return `${clean}/responses`;
  return `${clean}/v1/responses`;
}

export interface ResponsesTextRequest {
  baseUrl: string;
  apiKey: string;
  model: string;
  system?: string;
  userText: string;
  imageDataUrl?: string;
  /** 要求服务端尽量输出 JSON 对象（不支持时会自动去掉该参数重试）。 */
  json?: boolean;
  signal?: AbortSignal;
  timeoutMs?: number;
}

/** 发一次 Responses 请求，返回纯文本；失败抛出带状态码的错误。 */
export async function requestResponsesText(req: ResponsesTextRequest): Promise<string> {
  const body = buildResponsesBody(req, Boolean(req.json));
  const post = (payload: Record<string, unknown>): Promise<Response> => fetch(resolveResponsesUrl(req.baseUrl), {
    method: 'POST',
    headers: {
      'content-type': 'application/json',
      authorization: 'Bearer ' + req.apiKey,
    },
    body: JSON.stringify(payload),
    signal: req.signal
      ? AbortSignal.any([req.signal, AbortSignal.timeout(req.timeoutMs ?? 20_000)])
      : AbortSignal.timeout(req.timeoutMs ?? 20_000),
  });

  let resp = await post(body);
  // 个别中转不认 text.format，去掉后再试一次。
  if (!resp.ok && resp.status === 400 && req.json) {
    resp = await post(buildResponsesBody(req, false));
  }
  if (!resp.ok) {
    const data = await resp.json().catch(() => ({}));
    throw new ResponsesHttpError(serviceErrorDetail(data, resp.status), resp.status);
  }

  const data = await resp.json().catch(() => null);
  const text = extractResponsesText(data);
  if (!text) throw new Error('Responses 接口没有返回可用文本');
  return text;
}

function buildResponsesBody(req: ResponsesTextRequest, withJsonFormat: boolean): Record<string, unknown> {
  const userContent: Array<Record<string, unknown>> = [
    { type: 'input_text', text: req.userText },
  ];
  if (req.imageDataUrl) {
    userContent.push({ type: 'input_image', image_url: req.imageDataUrl });
  }

  const input: Array<Record<string, unknown>> = [];
  if (req.system) {
    input.push({ role: 'system', content: [{ type: 'input_text', text: req.system }] });
  }
  input.push({ role: 'user', content: userContent });

  return {
    model: req.model,
    input,
    ...(withJsonFormat ? { text: { format: { type: 'json_object' } } } : {}),
  };
}

/** 兼容 output_text、output 数组、response 嵌套与少数中转的 choices 形态。 */
export function extractResponsesText(data: unknown): string {
  if (typeof data === 'string') return data.trim();
  if (!data || typeof data !== 'object') return '';
  const root = data as Record<string, unknown>;

  if (typeof root.output_text === 'string' && root.output_text.trim()) {
    return root.output_text.trim();
  }

  const output = Array.isArray(root.output) ? root.output : [];
  const parts: string[] = [];
  for (const item of output) {
    if (!item || typeof item !== 'object') continue;
    const entry = item as Record<string, unknown>;
    if (typeof entry.output_text === 'string' && entry.output_text.trim()) {
      parts.push(entry.output_text.trim());
    }
    if (Array.isArray(entry.content)) {
      for (const part of entry.content) {
        if (part && typeof part === 'object') {
          const text = (part as Record<string, unknown>).text;
          if (typeof text === 'string' && text.trim()) parts.push(text.trim());
        }
      }
    }
  }
  if (parts.length > 0) return parts.join('\n');

  const response = root.response;
  if (response && typeof response === 'object') {
    const nested = extractResponsesText(response);
    if (nested) return nested;
  }

  // 少数中转把 Responses 请求转回 chat 结构。
  const choices = Array.isArray(root.choices) ? root.choices : [];
  const message = (choices[0] as Record<string, unknown> | undefined)?.message as Record<string, unknown> | undefined;
  const content = message?.content;
  if (typeof content === 'string') return content.trim();
  if (Array.isArray(content)) {
    return content
      .map((part) => (part && typeof part === 'object' ? String((part as Record<string, unknown>).text ?? '') : ''))
      .join('')
      .trim();
  }

  return '';
}
