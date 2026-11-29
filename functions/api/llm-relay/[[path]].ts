/**
 * AI 中转站同源转发：`/api/llm-relay/<线路>/<上游路径>`
 *
 * 鱼鱼 API 等中转不返回跨域头、预检直接 403，网页端与 Android WebView 无法直连。
 * 这里在服务端代为请求，再把状态码、内容类型与正文（含流式）原样回给客户端。
 *
 * 安全边界：
 * 1. 上游主机走固定白名单——线路标识之外一律 404，不能退化成任意地址代理。
 * 2. 来源沿用 `_shared.ts` 的白名单（正式站、预览域、WebView、本地联调），其余 403。
 * 3. 请求头只透传鉴权与内容类型，响应头只回传内容类型与请求编号：
 *    密钥与上游 Cookie（Set-Cookie）都不经这里落地，也不写日志。
 */
import { isOriginAllowed } from '../_shared';

/** 线路标识 → 上游根地址；必须与 src/ai/llmRelay.ts 的映射一致。 */
const UPSTREAMS: Readonly<Record<string, string>> = {
  anzhiyu: 'https://www.anzhiyu.com',
  'anzhiyu-cf': 'https://cf.anzhiyu.com',
};

const ALLOWED_METHODS = 'GET, POST, OPTIONS';
const FORWARD_REQUEST_HEADERS = ['authorization', 'content-type', 'accept'] as const;
const FORWARD_RESPONSE_HEADERS = ['content-type', 'x-request-id', 'x-client-request-id'] as const;

/** 等上游返回响应头的最长时间；之后进入流式回传，由客户端超时与取消接管。 */
const UPSTREAM_HEADER_TIMEOUT_MS = 60_000;

/** 上游路径只允许字母数字、连字符、点、斜杠与下划线，杜绝穿越与控制字符。 */
const UPSTREAM_PATH_RE = /^[A-Za-z0-9._/-]+$/;

interface RelayContext {
  request: Request;
  params: { path?: string | string[] };
}

/**
 * 泛路由参数在 Pages 运行时是字符串数组（catch-all 语义），本地单测里常写成字符串。
 * 两种形态都要能拆成「线路 / 上游路径」的段列表。
 */
function relayPathSegments(params: RelayContext['params'] | undefined): string[] {
  const raw = params?.path;
  if (Array.isArray(raw)) return raw.filter((segment) => segment);
  if (typeof raw === 'string') return raw.split('/').filter((segment) => segment);
  return [];
}

function cors(request: Request): Record<string, string> {
  const origin = request.headers.get('Origin');
  if (!origin || !isOriginAllowed(request)) return {};
  return {
    'Access-Control-Allow-Origin': origin,
    'Access-Control-Allow-Methods': ALLOWED_METHODS,
    'Access-Control-Allow-Headers': 'Authorization, Content-Type',
    'Access-Control-Max-Age': '86400',
    Vary: 'Origin',
  };
}

function baseHeaders(): Record<string, string> {
  return {
    'X-Content-Type-Options': 'nosniff',
    'Referrer-Policy': 'no-referrer',
  };
}

function json(body: Record<string, string>, status: number, extra: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      'Content-Type': 'application/json; charset=utf-8',
      ...baseHeaders(),
      ...extra,
    },
  });
}

/** 把 `/api/llm-relay/<线路>/<上游路径>` 拆成上游地址；线路或路径不合法返回 null。 */
export function resolveUpstreamUrl(routeId: string, upstreamPath: string, search: string): string | null {
  const base = UPSTREAMS[routeId];
  if (!base) return null;
  const trimmed = upstreamPath.replace(/^\/+|\/+$/g, '');
  if (!trimmed || !UPSTREAM_PATH_RE.test(trimmed)) return null;
  if (trimmed.split('/').some((segment) => segment === '..' || segment === '.')) return null;
  const url = new URL(`${base}/${trimmed}${search || ''}`);
  // 双保险：拼出来的地址必须仍落在白名单主机的根下。
  if (url.origin !== base) return null;
  return url.toString();
}

export async function onRequestOptions(context: RelayContext): Promise<Response> {
  return new Response(null, { status: 204, headers: cors(context.request) });
}

export async function onRequest(context: RelayContext): Promise<Response> {
  const { request } = context;
  const corsHeaders = cors(request);
  if (!isOriginAllowed(request)) {
    return json({ code: 'ORIGIN_NOT_ALLOWED', message: '当前访问来源未被允许，请从应用内发起请求。' }, 403);
  }
  if (request.method !== 'GET' && request.method !== 'POST') {
    return json({ code: 'METHOD_NOT_ALLOWED', message: '转发只支持 GET 与 POST。' }, 405, corsHeaders);
  }

  const segments = relayPathSegments(context.params);
  const upstreamUrl = resolveUpstreamUrl(segments[0] ?? '', segments.slice(1).join('/'), new URL(request.url).search);
  if (!upstreamUrl) {
    return json({ code: 'RELAY_ROUTE_NOT_FOUND', message: '没有这条转发线路。' }, 404, corsHeaders);
  }

  const upstreamHeaders: Record<string, string> = {};
  for (const name of FORWARD_REQUEST_HEADERS) {
    const value = request.headers.get(name);
    if (value) upstreamHeaders[name] = value;
  }

  // 客户端取消或断开时同步中止上游；上游迟迟不回头也按预算中止。
  const controller = new AbortController();
  const onClientAbort = () => controller.abort(request.signal.reason);
  if (request.signal.aborted) onClientAbort();
  else request.signal.addEventListener('abort', onClientAbort, { once: true });
  const timer = setTimeout(() => controller.abort(), UPSTREAM_HEADER_TIMEOUT_MS);

  let upstream: Response;
  try {
    // 正文是流，需要声明半双工（Workers 接受该字段，本地 Node 自测则必须带上）；当前 TS 的 DOM 类型里没有它，故放宽类型。
    const upstreamInit: RequestInit & { duplex: 'half' } = {
      method: request.method,
      headers: upstreamHeaders,
      body: request.method === 'GET' ? undefined : request.body,
      duplex: 'half',
      signal: controller.signal,
      redirect: 'manual',
    };
    upstream = await fetch(upstreamUrl, upstreamInit);
  } catch {
    if (request.signal.aborted) return new Response(null, { status: 499, headers: corsHeaders });
    const timedOut = controller.signal.aborted;
    return json(
      {
        code: timedOut ? 'UPSTREAM_TIMEOUT' : 'UPSTREAM_UNREACHABLE',
        message: timedOut ? '中转线路响应太慢，请稍后再试。' : '中转线路暂时连不上，请稍后再试。',
      },
      504,
      corsHeaders,
    );
  } finally {
    clearTimeout(timer);
    request.signal.removeEventListener('abort', onClientAbort);
  }

  const responseHeaders: Record<string, string> = { ...baseHeaders(), ...corsHeaders };
  for (const name of FORWARD_RESPONSE_HEADERS) {
    const value = upstream.headers.get(name);
    if (value) responseHeaders[name] = value;
  }
  return new Response(upstream.body, { status: upstream.status, headers: responseHeaders });
}
