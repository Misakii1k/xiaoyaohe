import {
  errorResponse,
  isOriginAllowed,
  jsonResponse,
  postCorsHeaders,
  type Env,
} from './_shared';

const MOONDREAM_MODEL = '@cf/moondream/moondream3.1-9B-A2B';
const VLM_FALLBACK_MODEL = '@cf/qwen/qwen3.8-27b';
const MAX_MOONDREAM_OBJECTS = 250;
const MAX_IMAGE_DATA_URL_CHARS = 1_500_000;
const RATE_LIMIT_WINDOW_MS = 60_000;
const RATE_LIMIT_MAX_REQUESTS = 15;
/** 边缘函数总推理预算（低于客户端 28~30s 超时，确保白片与密集片 VLM 兜底有充足推理时间） */
const TOTAL_INFERENCE_BUDGET_MS = 22_000;
const STAGE_MIN_BUDGET_MS = 1_200;

async function withStageTimeout<T>(task: Promise<T>, timeoutMs: number): Promise<T> {
  let timer: ReturnType<typeof setTimeout> | undefined;
  try {
    return await Promise.race([
      task,
      new Promise<never>((_, reject) => {
        timer = setTimeout(() => reject(new Error('STAGE_TIMEOUT')), Math.max(200, timeoutMs));
      }),
    ]);
  } finally {
    if (timer !== undefined) clearTimeout(timer);
  }
}

const DATA_URL_RE = /^data:image\/(?:jpeg|jpg|png|webp);base64,[A-Za-z0-9+/=\s]+$/;

type CountMode = 'loose' | 'blister';

interface RawPoint {
  x: number;
  y: number;
}

const ipHits = new Map<string, number[]>();

/** Clear in-memory rate limit buckets during unit tests. */
export function resetCountPillsRateLimiterForTest(): void {
  ipHits.clear();
}

function consumeRateLimit(ip: string, now = Date.now()): boolean {
  const cutoff = now - RATE_LIMIT_WINDOW_MS;
  const recent = (ipHits.get(ip) ?? []).filter((ts) => ts > cutoff);
  if (recent.length >= RATE_LIMIT_MAX_REQUESTS) {
    ipHits.set(ip, recent);
    return false;
  }
  recent.push(now);
  ipHits.set(ip, recent);

  if (ipHits.size > 512) {
    for (const [key, timestamps] of ipHits) {
      const last = timestamps[timestamps.length - 1];
      if (last === undefined || last <= cutoff) {
        ipHits.delete(key);
      }
    }
  }
  return true;
}

function unwrapResultObject(raw: unknown): Record<string, unknown> | null {
  if (!raw || typeof raw !== 'object') return null;
  const obj = raw as Record<string, unknown>;
  if (obj.result && typeof obj.result === 'object') return obj.result as Record<string, unknown>;
  if (obj.response && typeof obj.response === 'object') return obj.response as Record<string, unknown>;
  return obj;
}

function normalizeCoordPair(x: number, y: number): RawPoint | null {
  if (!Number.isFinite(x) || !Number.isFinite(y) || x < 0 || y < 0) return null;
  // Qwen 等 VLM 常输出 [0..1000] 整数坐标；> 1 时按千分比归一化，Moondream 原生 [0..1] 原样保留。
  const nx = x > 1 ? x / 1000 : x;
  const ny = y > 1 ? y / 1000 : y;
  if (nx < 0 || nx > 1 || ny < 0 || ny > 1) return null;
  return { x: Number(nx.toFixed(4)), y: Number(ny.toFixed(4)) };
}

function deduplicatePoints(points: RawPoint[], minSep?: number): RawPoint[] {
  // 密集药堆（>35 粒）每粒在整图占比小，收紧去重半径避免把相邻小药片误合并。
  const effectiveSep = minSep ?? (points.length > 35 ? 0.007 : 0.012);
  const out: RawPoint[] = [];
  for (const pt of points) {
    if (out.some((kept) => Math.hypot(kept.x - pt.x, kept.y - pt.y) < effectiveSep)) continue;
    out.push(pt);
  }
  return out;
}

function extractPoints(raw: unknown): RawPoint[] {
  if (!raw || typeof raw !== 'object') return [];
  const obj = raw as Record<string, unknown>;
  const nested = unwrapResultObject(raw);

  const candidatePoints =
    (Array.isArray(obj.points) ? obj.points : null) ??
    (nested && Array.isArray(nested.points) ? nested.points : null);

  const out: RawPoint[] = [];
  if (candidatePoints) {
    for (const item of candidatePoints) {
      if (Array.isArray(item) && item.length >= 2) {
        const pt = normalizeCoordPair(Number(item[0]), Number(item[1]));
        if (pt) out.push(pt);
        continue;
      }
      if (!item || typeof item !== 'object') continue;
      const p = item as Record<string, unknown>;
      if (typeof p.x === 'number' && typeof p.y === 'number') {
        const pt = normalizeCoordPair(p.x, p.y);
        if (pt) out.push(pt);
      }
    }
  }
  if (out.length > 0) return deduplicatePoints(out);

  const candidateObjects =
    (Array.isArray(obj.objects) ? obj.objects : null) ??
    (nested && Array.isArray(nested.objects) ? nested.objects : null);

  if (candidateObjects) {
    for (const item of candidateObjects) {
      if (!item || typeof item !== 'object') continue;
      const b = item as Record<string, unknown>;
      const xMin = typeof b.x_min === 'number' ? b.x_min : typeof b.xmin === 'number' ? b.xmin : null;
      const yMin = typeof b.y_min === 'number' ? b.y_min : typeof b.ymin === 'number' ? b.ymin : null;
      const xMax = typeof b.x_max === 'number' ? b.x_max : typeof b.xmax === 'number' ? b.xmax : null;
      const yMax = typeof b.y_max === 'number' ? b.y_max : typeof b.ymax === 'number' ? b.ymax : null;
      if (xMin === null || yMin === null || xMax === null || yMax === null) continue;
      const bw = Math.abs(xMax - xMin);
      const bh = Math.abs(yMax - yMin);
      // 过滤整桌/整盒级别的大框，同时放宽小药片下限以覆盖远拍多粒小药片。
      const normW = bw > 1 ? bw / 1000 : bw;
      const normH = bh > 1 ? bh / 1000 : bh;
      if (normW > 0.45 || normH > 0.45 || normW < 0.005 || normH < 0.005) continue;
      const pt = normalizeCoordPair((xMin + xMax) / 2, (yMin + yMax) / 2);
      if (pt) out.push(pt);
    }
  }
  return deduplicatePoints(out);
}

function collectJsonFragments(text: string): string[] {
  const fragments: string[] = [];
  // 1. 优先匹配 Markdown ```json ... ``` 或 ``` ... ``` 代码块
  const fenced = text.matchAll(/```(?:json)?\s*([\s\S]*?)```/gi);
  for (const m of fenced) {
    if (m[1]?.trim()) fragments.push(m[1].trim());
  }
  // 2. 平衡括号扫描，避免前后出现多个 {...} 文本说明时贪婪正则吞并导致 JSON.parse 失败
  for (let start = 0; start < text.length; start += 1) {
    const open = text[start];
    if (open !== '{' && open !== '[') continue;
    const close = open === '{' ? '}' : ']';
    let depth = 0;
    let inString = false;
    let escaped = false;
    for (let end = start; end < text.length; end += 1) {
      const ch = text[end];
      if (inString) {
        if (escaped) escaped = false;
        else if (ch === '\\') escaped = true;
        else if (ch === '"') inString = false;
        continue;
      }
      if (ch === '"') {
        inString = true;
      } else if (ch === open) {
        depth += 1;
      } else if (ch === close) {
        depth -= 1;
        if (depth === 0) {
          fragments.push(text.slice(start, end + 1));
          start = end;
          break;
        }
      }
    }
  }
  return fragments;
}

function parsePointsFromParsedJson(parsed: unknown): RawPoint[] {
  if (Array.isArray(parsed)) {
    const pts: RawPoint[] = [];
    for (const item of parsed) {
      if (Array.isArray(item) && item.length >= 2) {
        const pt = normalizeCoordPair(Number(item[0]), Number(item[1]));
        if (pt) pts.push(pt);
      } else if (item && typeof item === 'object') {
        const r = item as Record<string, unknown>;
        if (Array.isArray(r.point_2d) && r.point_2d.length >= 2) {
          const pt = normalizeCoordPair(Number(r.point_2d[0]), Number(r.point_2d[1]));
          if (pt) pts.push(pt);
        } else if (typeof r.x === 'number' && typeof r.y === 'number') {
          const pt = normalizeCoordPair(r.x, r.y);
          if (pt) pts.push(pt);
        }
      }
    }
    return pts.length > 0 ? deduplicatePoints(pts) : [];
  }
  if (parsed && typeof parsed === 'object') {
    return extractPoints(parsed);
  }
  return [];
}

/** 当药片过多导致 VLM 输出撞到 max_tokens 被截断时，从半截 JSON 里抢救已输出的完整坐标对。 */
function extractLooseCoordPairs(text: string): RawPoint[] {
  const anchor = text.search(/"points"\s*:\s*\[/i);
  const slice = anchor >= 0 ? text.slice(anchor) : text;
  const pts: RawPoint[] = [];
  const pairRe = /\[\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)\s*\]/g;
  for (const match of slice.matchAll(pairRe)) {
    const pt = normalizeCoordPair(Number(match[1]), Number(match[2]));
    if (pt) pts.push(pt);
  }
  if (pts.length > 0) return deduplicatePoints(pts);
  const objRe = /\{\s*"x"\s*:\s*(-?\d+(?:\.\d+)?)\s*,\s*"y"\s*:\s*(-?\d+(?:\.\d+)?)\s*\}/g;
  for (const match of slice.matchAll(objRe)) {
    const pt = normalizeCoordPair(Number(match[1]), Number(match[2]));
    if (pt) pts.push(pt);
  }
  return pts.length > 0 ? deduplicatePoints(pts) : [];
}

function extractPointsFromVlmJson(raw: unknown): RawPoint[] {
  if (!raw || typeof raw !== 'object') return [];
  const obj = raw as Record<string, unknown>;
  const choices = Array.isArray(obj.choices) ? obj.choices : null;
  const firstMsg =
    choices && choices[0] && typeof choices[0] === 'object'
      ? ((choices[0] as Record<string, unknown>).message as Record<string, unknown> | undefined)
      : undefined;
  const textCandidates = [
    typeof obj.response === 'string' ? obj.response : '',
    typeof obj.answer === 'string' ? obj.answer : '',
    typeof firstMsg?.content === 'string' ? firstMsg.content : '',
    typeof (unwrapResultObject(raw)?.response) === 'string' ? String(unwrapResultObject(raw)?.response) : '',
  ].filter(Boolean);

  for (const text of textCandidates) {
    for (const fragment of collectJsonFragments(text)) {
      try {
        const parsed = JSON.parse(fragment) as unknown;
        const pts = parsePointsFromParsedJson(parsed);
        if (pts.length > 0) return pts;
      } catch {
        // Malformed JSON fragment — continue scanning
      }
    }
    const rescued = extractLooseCoordPairs(text);
    if (rescued.length > 0) return rescued;
  }
  return [];
}

export async function onRequestOptions(context: { request: Request }): Promise<Response> {
  return new Response(null, { status: 204, headers: postCorsHeaders(context.request) });
}

export async function onRequestGet(context: { request: Request }): Promise<Response> {
  return errorResponse('METHOD_NOT_ALLOWED', '请使用 POST 提交图片', 405, {
    ...postCorsHeaders(context.request),
    Allow: 'POST, OPTIONS',
  });
}

export async function onRequestPost(context: { request: Request; env: Env }): Promise<Response> {
  const { request, env } = context;

  if (!isOriginAllowed(request)) {
    return errorResponse('FORBIDDEN_ORIGIN', '非法请求来源', 403);
  }

  const cors = postCorsHeaders(request);

  if (!env.AI || typeof env.AI.run !== 'function') {
    return errorResponse('AI_NOT_BOUND', '云端视觉识别服务尚未启用，已切换本地识别', 503, cors);
  }

  const clientIp =
    request.headers.get('CF-Connecting-IP')?.trim() ||
    request.headers.get('X-Forwarded-For')?.split(',')[0]?.trim() ||
    'unknown';

  if (!consumeRateLimit(clientIp)) {
    return errorResponse('RATE_LIMITED', '请求过于频繁，请稍后再试', 429, {
      ...cors,
      'Retry-After': '60',
    });
  }

  const declaredLen = Number(request.headers.get('Content-Length') ?? '0');
  if (Number.isFinite(declaredLen) && declaredLen > MAX_IMAGE_DATA_URL_CHARS + 65_536) {
    return errorResponse('PAYLOAD_TOO_LARGE', '图片体积过大，请压缩后重试', 413, cors);
  }

  let body: Record<string, unknown>;
  try {
    const parsed = await request.json();
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
      return errorResponse('INVALID_JSON', '请求格式无效', 400, cors);
    }
    body = parsed as Record<string, unknown>;
  } catch {
    return errorResponse('INVALID_JSON', '无法解析请求体', 400, cors);
  }

  const image = body.image;
  if (typeof image !== 'string') {
    return errorResponse('INVALID_IMAGE', '缺少有效图片数据', 400, cors);
  }
  if (image.length > MAX_IMAGE_DATA_URL_CHARS) {
    return errorResponse('PAYLOAD_TOO_LARGE', '图片体积过大，请压缩后重试', 413, cors);
  }
  if (!DATA_URL_RE.test(image)) {
    return errorResponse('INVALID_IMAGE', '仅支持 JPEG/PNG/WebP Base64 图片', 400, cors);
  }

  const rawMode = body.mode;
  let mode: CountMode = 'loose';
  if (rawMode !== undefined) {
    if (rawMode !== 'loose' && rawMode !== 'blister') {
      return errorResponse('INVALID_MODE', '不支持的识别模式', 400, cors);
    }
    mode = rawMode;
  }

  const primaryTarget = mode === 'blister' ? 'pill in blister' : 'pill';

  let anyAiSucceeded = false;
  let points: RawPoint[] = [];
  let strategy = 'moondream_point';
  let finishReason: string | undefined;
  let lastRawKeys: string[] = [];

  const recordMeta = (raw: unknown) => {
    anyAiSucceeded = true;
    if (raw && typeof raw === 'object') {
      const rec = raw as Record<string, unknown>;
      lastRawKeys = Object.keys(rec).slice(0, 8);
      if (typeof rec.finish_reason === 'string') finishReason = rec.finish_reason;
    }
  };

  const deadlineAt = Date.now() + TOTAL_INFERENCE_BUDGET_MS;
  const remainingBudget = () => deadlineAt - Date.now();

  try {
    const pointRes = await withStageTimeout(
      env.AI.run(MOONDREAM_MODEL, {
        task: 'point',
        image,
        target: primaryTarget,
        max_objects: MAX_MOONDREAM_OBJECTS,
      }),
      Math.min(5_500, remainingBudget()),
    );
    recordMeta(pointRes);
    points = extractPoints(pointRes);
  } catch {
    // Allow fallback strategies below
  }

  if (points.length === 0 && mode === 'blister' && remainingBudget() >= STAGE_MIN_BUDGET_MS) {
    try {
      const retryPointRes = await withStageTimeout(
        env.AI.run(MOONDREAM_MODEL, {
          task: 'point',
          image,
          target: 'pill',
          max_objects: MAX_MOONDREAM_OBJECTS,
        }),
        Math.min(3_500, remainingBudget()),
      );
      recordMeta(retryPointRes);
      points = extractPoints(retryPointRes);
      if (points.length > 0) strategy = 'moondream_point_generic';
    } catch {
      // Allow fallback strategies below
    }
  }

  // 白色圆形素片在浅色背景上经常对 "pill" 响应弱，追加 "tablet" 提示词显著提升白色药片召回率。
  if (points.length === 0 && remainingBudget() >= STAGE_MIN_BUDGET_MS) {
    try {
      const tabletRes = await withStageTimeout(
        env.AI.run(MOONDREAM_MODEL, {
          task: 'point',
          image,
          target: 'tablet',
          max_objects: MAX_MOONDREAM_OBJECTS,
        }),
        Math.min(3_500, remainingBudget()),
      );
      recordMeta(tabletRes);
      points = extractPoints(tabletRes);
      if (points.length > 0) strategy = 'moondream_point_tablet';
    } catch {
      // Allow fallback strategies below
    }
  }

  if (points.length === 0 && remainingBudget() >= STAGE_MIN_BUDGET_MS) {
    try {
      const detectRes = await withStageTimeout(
        env.AI.run(MOONDREAM_MODEL, {
          task: 'detect',
          image,
          target: 'pill',
          max_objects: MAX_MOONDREAM_OBJECTS,
        }),
        Math.min(4_000, remainingBudget()),
      );
      recordMeta(detectRes);
      points = extractPoints(detectRes);
      if (points.length > 0) strategy = 'moondream_detect';
    } catch {
      // Allow VLM fallback below
    }
  }

  if (points.length === 0 && remainingBudget() >= STAGE_MIN_BUDGET_MS) {
    try {
      const vlmPrompt =
        mode === 'blister'
          ? 'Locate every filled pill/tablet/capsule inside the blister pack, including white or pale tablets (ignore empty pressed pockets and glare). Reply ONLY valid JSON: {"points":[[x,y],...]} where x and y are integer 0..1000 normalized center coordinates.'
          : 'Locate EVERY individual medicine pill, white/pale tablet, or capsule on the surface — including low-contrast white tablets on light backgrounds and densely packed or touching pills (mark the center of each individual piece; ignore cast shadows, reflections, and table edges). Reply ONLY valid JSON: {"points":[[x,y],...]} where x and y are integer 0..1000 normalized center coordinates.';
      const vlmRes = await withStageTimeout(
        env.AI.run(VLM_FALLBACK_MODEL, {
          messages: [
            {
              role: 'user',
              content: [
                { type: 'image_url', image_url: { url: image } },
                { type: 'text', text: vlmPrompt },
              ],
            },
          ],
          max_tokens: 2048,
          temperature: 0.1,
          chat_template_kwargs: { enable_thinking: false },
        }),
        remainingBudget(),
      );
      recordMeta(vlmRes);
      points = extractPointsFromVlmJson(vlmRes);
      if (points.length > 0) strategy = 'qwen_vlm_points';
    } catch {
      // Checked via anyAiSucceeded below
    }
  }

  if (!anyAiSucceeded) {
    return errorResponse('UPSTREAM_AI_ERROR', '云端识图服务暂时不可用', 502, cors);
  }

  return jsonResponse(
    {
      ok: true,
      mode,
      engine: 'cloud',
      points,
      meta: {
        strategy,
        rawKeys: lastRawKeys,
        ...(finishReason ? { finishReason } : {}),
      },
    },
    200,
    cors,
  );
}
