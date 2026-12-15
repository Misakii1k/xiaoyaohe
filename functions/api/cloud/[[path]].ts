// Keep the mobile and web clients on the same public domain as the update service.
const service = 'https://xiaoyaohe-cloud.misata121381976.workers.dev';

export function forwardCloud(request: Request, send: typeof fetch): Promise<Response> {
  const path = new URL(request.url).pathname.slice('/api/cloud'.length);
  if (!/^\/(?:live|(?:auth|sync|family)\/[a-z-]+)$/.test(path)) {
    return Promise.resolve(Response.json({ error: '未知操作' }, { status: 404 }));
  }
  const upstream = new Request(service + path, request);
  upstream.headers.delete('cookie');
  return send(upstream, { redirect: 'manual' });
}

export function onRequest({ request }: { request: Request }) {
  return forwardCloud(request, fetch);
}
