import { authenticate, handleAuth } from './auth';
import { handleFamily } from './family';
import { handleSync } from './sync';
import { channel } from './live';
import type { Env } from './types';
export { Live } from './live';

const origins = new Set(['https://localhost', 'https://xiaoyaohe.pages.dev']);
const fail = (error: string, status: number) => Response.json({ error }, { status });

async function route(request: Request, env: Env, ctx: ExecutionContext) {
  const path = new URL(request.url).pathname;
  if (request.method === 'OPTIONS') return new Response(null, { status: 204 });
  const live = path === '/live' && request.headers.get('Upgrade') === 'websocket';
  if (!live && request.method !== 'POST') return fail('请使用 POST', 405);
  const max = path.startsWith('/sync/') ? 20001000 : path.startsWith('/family/') ? 300000 : 8192;
  if (!live && Number(request.headers.get('Content-Length') ?? Infinity) > max) return fail('请求过大', 413);
  if (path.startsWith('/auth/')) return handleAuth(request, env);
  if (live) {
    const token = /^medbox, ([\w-]{43})$/.exec(request.headers.get('Sec-WebSocket-Protocol') ?? '')?.[1];
    if (!token) return fail('请登录', 401);
    const user = await authenticate(new Request(request.url, { headers: { Authorization: 'Bearer ' + token } }), env);
    if (!user) return fail('请重新登录', 401);
    return channel(env, user.id).fetch('https://internal/', { headers: { Upgrade: 'websocket' } });
  }
  const user = await authenticate(request, env);
  if (!user) return fail('请重新登录', 401);
  if (path.startsWith('/family/')) return handleFamily(request, env, user);
  if (path.startsWith('/sync/')) return handleSync(request, env, user.id, ctx);
  return fail('未知操作', 404);
}

export default {
  async fetch(request: Request, env: Env, ctx: ExecutionContext) {
    const origin = request.headers.get('Origin');
    if (origin && !origins.has(origin)) return fail('来源无效', 403);
    let response: Response;
    try {
      response = await route(request, env, ctx);
    } catch (error) {
      if (String(error).includes('sync_full')) response = fail('云端空间不足，请清理旧备份', 409);
      else if (error instanceof SyntaxError) response = fail('请求格式错误', 400);
      else response = fail('云端暂时不可用，请稍后重试', 503);
    }
    if (response.status === 101) return response;
    const result = new Response(response.body, response);
    result.headers.set('Cache-Control', 'no-store');
    result.headers.set('Vary', 'Origin');
    if (origin) result.headers.set('Access-Control-Allow-Origin', origin);
    result.headers.set('Access-Control-Allow-Methods', 'POST, OPTIONS');
    result.headers.set('Access-Control-Allow-Headers', 'Authorization, Content-Type');
    return result;
  },
};
