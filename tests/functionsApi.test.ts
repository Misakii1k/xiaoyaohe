import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { onRequestGet as releasesGet, onRequestOptions as releasesOptions } from '../functions/api/releases';
import {
  onRequestGet as downloadGet,
  onRequestHead as downloadHead,
  onRequestOptions as downloadOptions,
  onRequestPost as downloadPost,
} from '../functions/api/download';
import { onRequestGet as versionGet, onRequestHead as versionHead } from '../functions/version.json';
import { forwardCloud } from '../functions/api/cloud/[[path]]';
import { parseReleaseTag, releaseApiUrl, pickApkAsset, sanitizeDownloadFilename } from '../functions/api/_shared';

const TOKEN = 'test-token';
const RELEASE_FIXTURE = {
  tag_name: 'v1.0.0',
  body: '# 1.0.0',
  assets: [
    { id: 1, name: 'xiaoyaohe-1.0.0-unaligned.apk', size: 1, browser_download_url: 'https://github.com/x/unaligned.apk' },
    { id: 2, name: 'xiaoyaohe-1.0.0-android-release.apk', size: 32095374, browser_download_url: 'https://github.com/Misakii1k/xiaoyaohe/releases/download/v1.0.0/xiaoyaohe-1.0.0-android-release.apk' },
    { id: 3, name: 'xiaoyaohe-1.0.0-SHA256SUMS.txt', size: 100, browser_download_url: 'https://github.com/x/SHA256SUMS.txt' },
  ],
};

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

function request(path: string, origin?: string): Request {
  const headers = origin ? { Origin: origin } : undefined;
  return new Request(`https://xiaoyaohe.pages.dev${path}`, { headers });
}

const originalFetch = globalThis.fetch;

describe('Cloudflare Functions: tag 校验', () => {
  it('接受合法版本号，缺省与空串回落 latest', () => {
    expect(parseReleaseTag(null)).toEqual({ ok: true, tag: null });
    expect(parseReleaseTag('')).toEqual({ ok: true, tag: null });
    expect(parseReleaseTag('v1.0.0')).toEqual({ ok: true, tag: 'v1.0.0' });
    expect(parseReleaseTag('1.0.15')).toEqual({ ok: true, tag: '1.0.15' });
    expect(parseReleaseTag('v1.0.0-beta.1')).toEqual({ ok: true, tag: 'v1.0.0-beta.1' });
  });

  it('拒绝路径穿越与查询注入', () => {
    for (const evil of ['../../../../user', '..%2f..%2fuser', 'x?per_page=1', 'v1.0.0/../../issues', 'v1/../../user', 'v1.0.0#frag', 'latest']) {
      expect(parseReleaseTag(evil), evil).toEqual({ ok: false });
    }
  });

  it('releaseApiUrl 始终落在预期 API 前缀下', () => {
    expect(releaseApiUrl(null)).toBe('https://api.github.com/repos/Misakii1k/xiaoyaohe/releases/latest');
    expect(releaseApiUrl('1.0.0')).toBe('https://api.github.com/repos/Misakii1k/xiaoyaohe/releases/tags/v1.0.0');
    // 只有以 v 开头的 tag 不会被再补一个 v，因此这里用 v 前缀构造真正的穿越
    expect(() => releaseApiUrl('v1/../../user')).toThrow();
    expect(new URL(releaseApiUrl('1.0.0')).pathname).toBe('/repos/Misakii1k/xiaoyaohe/releases/tags/v1.0.0');
  });

  it('APK 资产选择跳过 unaligned', () => {
    expect(pickApkAsset(RELEASE_FIXTURE.assets)?.id).toBe(2);
    expect(pickApkAsset(undefined)).toBeNull();
  });
});

describe('Cloudflare Functions: releases 代理', () => {
  beforeEach(() => {
    globalThis.fetch = vi.fn(async () => jsonResponse(RELEASE_FIXTURE)) as unknown as typeof fetch;
  });
  afterEach(() => {
    globalThis.fetch = originalFetch;
    vi.restoreAllMocks();
  });

  it('非法 tag 返回 400 且不打上游', async () => {
    const res = await releasesGet({ request: request('/api/releases?tag=../../../../user'), env: { GITHUB_TOKEN: TOKEN } });
    expect(res.status).toBe(400);
    expect((await res.json()).error).toBe('INVALID_TAG');
    expect(globalThis.fetch).not.toHaveBeenCalled();
  });

  it('未配置 token 返回 503', async () => {
    const res = await releasesGet({ request: request('/api/releases'), env: {} });
    expect(res.status).toBe(503);
    expect((await res.json()).error).toBe('GITHUB_TOKEN_NOT_CONFIGURED');
  });

  it('把 APK 资产改写成同源代理直链（私有仓库 browser_download_url 对匿名用户必然 404）', async () => {
    const res = await releasesGet({ request: request('/api/releases?tag=v1.0.0'), env: { GITHUB_TOKEN: TOKEN } });
    expect(res.status).toBe(200);
    const body = await res.json();
    expect(body.assets[1].browser_download_url).toBe('https://xiaoyaohe.pages.dev/api/download?tag=v1.0.0');
    // 非 APK 资产保持原样
    expect(body.assets[2].browser_download_url).toBe('https://github.com/x/SHA256SUMS.txt');
  });

  it('CORS 只对白名单来源回显，且带 Vary', async () => {
    const allowed = await releasesGet({ request: request('/api/releases', 'https://xiaoyaohe.pages.dev'), env: { GITHUB_TOKEN: TOKEN } });
    expect(allowed.headers.get('access-control-allow-origin')).toBe('https://xiaoyaohe.pages.dev');
    expect(allowed.headers.get('vary')).toBe('Origin');

    const evil = await releasesGet({ request: request('/api/releases', 'https://evil.example'), env: { GITHUB_TOKEN: TOKEN } });
    expect(evil.headers.get('access-control-allow-origin')).toBeNull();
  });

  it('CORS 支持预览域和本地开发回环地址，同时严格拒绝未知第三方域且错误响应透传 CORS', async () => {
    const preview = await releasesGet({
      request: request('/api/releases', 'https://feat-lan.xiaoyaohe.pages.dev'),
      env: { GITHUB_TOKEN: TOKEN },
    });
    expect(preview.headers.get('access-control-allow-origin')).toBe('https://feat-lan.xiaoyaohe.pages.dev');

    const localDev = await releasesGet({
      request: request('/api/releases', 'http://localhost:5173'),
      env: { GITHUB_TOKEN: TOKEN },
    });
    expect(localDev.headers.get('access-control-allow-origin')).toBe('http://localhost:5173');

    const errWithCors = await releasesGet({
      request: request('/api/releases?tag=../bad', 'https://xiaoyaohe.pages.dev'),
      env: { GITHUB_TOKEN: TOKEN },
    });
    expect(errWithCors.status).toBe(400);
    expect(errWithCors.headers.get('access-control-allow-origin')).toBe('https://xiaoyaohe.pages.dev');
  });

  it('预检对白名单来源返回 204', async () => {
    const res = await releasesOptions({ request: request('/api/releases', 'https://localhost') });
    expect(res.status).toBe(204);
    expect(res.headers.get('access-control-allow-origin')).toBe('https://localhost');
  });

  it('上游失败时脱敏，不回显 GitHub 原文', async () => {
    globalThis.fetch = vi.fn(async () => new Response('Bad credentials for token ghp_secret', { status: 401 })) as unknown as typeof fetch;
    const res = await releasesGet({ request: request('/api/releases'), env: { GITHUB_TOKEN: TOKEN } });
    expect(res.status).toBe(502);
    const text = await res.text();
    expect(text).not.toContain('ghp_secret');
    expect(JSON.parse(text).error).toBe('UPSTREAM_ERROR');
  });

  it('上游 404 保留 404 语义', async () => {
    globalThis.fetch = vi.fn(async () => new Response('nope', { status: 404 })) as unknown as typeof fetch;
    const res = await releasesGet({ request: request('/api/releases?tag=v9.9.9'), env: { GITHUB_TOKEN: TOKEN } });
    expect(res.status).toBe(404);
  });
});

describe('Cloudflare Functions: download 代理', () => {
  afterEach(() => {
    globalThis.fetch = originalFetch;
    vi.restoreAllMocks();
  });

  it('非法 tag 返回 400', async () => {
    const res = await downloadGet({ request: request('/api/download?tag=../../../../user'), env: { GITHUB_TOKEN: TOKEN } });
    expect(res.status).toBe(400);
  });

  it('未配置 token 返回 503', async () => {
    const res = await downloadGet({ request: request('/api/download'), env: {} });
    expect(res.status).toBe(503);
  });

  it('无 APK 资产返回 404', async () => {
    globalThis.fetch = vi.fn(async () => jsonResponse({ tag_name: 'v1.0.0', assets: [] })) as unknown as typeof fetch;
    const res = await downloadGet({ request: request('/api/download'), env: { GITHUB_TOKEN: TOKEN } });
    expect(res.status).toBe(404);
  });

  it('流式代理回传 APK，设置正确的 Content-Type 与 Content-Length', async () => {
    globalThis.fetch = vi.fn(async (input: string | URL | Request) => {
      const url = String(input);
      if (url.includes('/assets/')) {
        return new Response(new Uint8Array([0x50, 0x4b]), {
          status: 200,
          headers: {
            'content-type': 'application/vnd.android.package-archive',
            'content-length': '32095374',
          },
        });
      }
      return jsonResponse(RELEASE_FIXTURE);
    }) as unknown as typeof fetch;

    const res = await downloadGet({ request: request('/api/download?tag=v1.0.0'), env: { GITHUB_TOKEN: TOKEN } });
    expect(res.status).toBe(200);
    expect(res.headers.get('content-type')).toBe('application/vnd.android.package-archive');
    expect(res.headers.get('content-disposition')).toContain('xiaoyaohe-1.0.0-android-release.apk');
    expect(res.headers.get('content-length')).toBe('32095374');
  });

  it('上游 5xx 时脱敏为 502', async () => {
    globalThis.fetch = vi.fn(async () => new Response('upstream boom', { status: 500 })) as unknown as typeof fetch;
    const res = await downloadGet({ request: request('/api/download'), env: { GITHUB_TOKEN: TOKEN } });
    expect(res.status).toBe(502);
    expect(await res.text()).not.toContain('boom');
  });

  it('HEAD / OPTIONS / POST 路由行为与文件名净化正确', async () => {
    globalThis.fetch = vi.fn(async () => jsonResponse({
      tag_name: 'v1.2.12',
      assets: [
        { id: 10, name: 'xiaoyaohe-1.2.12-web-bundle.zip', size: 123456 },
      ],
    })) as unknown as typeof fetch;

    const headRes = await downloadHead({
      request: request('/api/download?tag=v1.2.12&asset=bundle', 'https://xiaoyaohe.pages.dev'),
      env: { GITHUB_TOKEN: TOKEN },
    });
    expect(headRes.status).toBe(200);
    expect(headRes.headers.get('content-type')).toBe('application/zip');
    expect(headRes.headers.get('content-length')).toBe('123456');
    expect(headRes.headers.get('access-control-allow-origin')).toBe('https://xiaoyaohe.pages.dev');
    // HEAD 只查一次 Release 元数据，不下载大文件实体流
    expect(globalThis.fetch).toHaveBeenCalledTimes(1);

    const optRes = await downloadOptions({
      request: request('/api/download', 'https://xiaoyaohe.pages.dev'),
    });
    expect(optRes.status).toBe(204);
    expect(optRes.headers.get('access-control-allow-methods')).toContain('HEAD');

    const postRes = await downloadPost({
      request: request('/api/download', 'https://xiaoyaohe.pages.dev'),
    });
    expect(postRes.status).toBe(405);

    const verHeadRes = await versionHead({
      request: request('/version.json', 'https://xiaoyaohe.pages.dev'),
      env: { GITHUB_TOKEN: TOKEN },
    });
    expect(verHeadRes.status).toBe(200);

    expect(sanitizeDownloadFilename('evil"\r\nname.apk')).toBe('evil___name.apk');
  });

  it('HEAD 与 GET 返回强 ETag，支持 Range/If-Range 校验以适配多线程分片下载', async () => {
    const seenRanges: Array<string | undefined> = [];
    globalThis.fetch = vi.fn(async (input: string | URL | Request, init?: RequestInit) => {
      const url = String(input);
      if (url.includes('/assets/')) {
        const headers = (init?.headers ?? {}) as Record<string, string>;
        seenRanges.push(headers.Range);
        if (headers.Range) {
          return new Response(new Uint8Array([1, 2, 3, 4]), {
            status: 206,
            headers: {
              'content-length': '4',
              'content-range': 'bytes 0-3/32095374',
            },
          });
        }
        return new Response(new Uint8Array([9, 9]), {
          status: 200,
          headers: { 'content-length': '32095374' },
        });
      }
      return jsonResponse(RELEASE_FIXTURE);
    }) as unknown as typeof fetch;

    const headRes = await downloadHead({
      request: request('/api/download?tag=v1.0.0'),
      env: { GITHUB_TOKEN: TOKEN },
    });
    const etag = headRes.headers.get('etag');
    expect(etag).toBe('"gh-asset-2-32095374"');
    expect(headRes.headers.get('accept-ranges')).toBe('bytes');

    // If-Range 与强 ETag 一致时，透传 Range 返回 206
    const partialRes = await downloadGet({
      request: new Request('https://xiaoyaohe.pages.dev/api/download?tag=v1.0.0', {
        headers: { Range: 'bytes=0-3', 'If-Range': etag! },
      }),
      env: { GITHUB_TOKEN: TOKEN },
    });
    expect(partialRes.status).toBe(206);
    expect(partialRes.headers.get('content-range')).toBe('bytes 0-3/32095374');
    expect(partialRes.headers.get('etag')).toBe(etag);
    expect(seenRanges[0]).toBe('bytes=0-3');

    // If-Range 不一致时（资源已更新），忽略 Range 回落完整 200
    const mismatchRes = await downloadGet({
      request: new Request('https://xiaoyaohe.pages.dev/api/download?tag=v1.0.0', {
        headers: { Range: 'bytes=0-3', 'If-Range': '"stale-etag"' },
      }),
      env: { GITHUB_TOKEN: TOKEN },
    });
    expect(mismatchRes.status).toBe(200);
    expect(seenRanges[1]).toBeUndefined();
  });

  it('cloud 转发代理剥离伪造 IP 头并注入可信 CF-Connecting-IP', async () => {
    let forwardedIp: string | null = null;
    const req = new Request('https://xiaoyaohe.pages.dev/api/cloud/auth/claim', {
      method: 'POST',
      headers: {
        'CF-Connecting-IP': '203.0.113.88',
        'X-Medbox-Client-IP': '1.2.3.4',
      },
      body: '{}',
    });
    const res = await forwardCloud(req, async upstream => {
      forwardedIp = (upstream as Request).headers.get('x-medbox-client-ip');
      return Response.json({ pending: true });
    });
    expect(res.ok).toBe(true);
    expect(forwardedIp).toBe('203.0.113.88');
  });
});

/**
 * /version.json 是客户端更新判定的唯一权威来源，而 Pages Functions 打包
 * 不引 scripts/，只能在 functions 里镜像一份版本映射与底座门槛常量。
 * 这里守住两份常量不漂移——此前 versionCode 兜底写死 48、
 * minNativeVersionCode 写死 44（权威值已是 58），线上下发了错误元数据。
 */
describe('version.json 动态元数据', () => {
  const versionFixture = (tag: string, body: string, assets: unknown[]) => ({
    tag_name: tag,
    body,
    published_at: '2026-09-23T03:09:23Z',
    assets,
  });

  const apkAsset = (version: string, size = 20929065) => ({
    id: 10,
    name: `xiaoyaohe-${version}-android-release.apk`,
    size,
    digest: 'sha256:7a7159407a0146e5089c832313a597c0e75057636350e665fac8bebad555d1e3',
  });

  const bundleAsset = (version: string, size = 8297859) => ({
    id: 11,
    name: `xiaoyaohe-${version}-web-bundle.zip`,
    size,
    digest: 'sha256:f3f7b4a82401cbd0e85d38388da08c772b19a27bb0425414528e0634726f45a6',
  });

  it('镜像的版本映射与 release-utils 权威表一致', async () => {
    const { VERSION_CODE_BY_VERSION, MIN_NATIVE_BUNDLE_VERSION_CODE } = await import(
      '../scripts/lib/release-utils.mjs'
    );
    const source = readFileSync(join(process.cwd(), 'functions', 'version.json.ts'), 'utf8');

    // 底座门槛必须等于权威常量，不能各写一个数字
    expect(source).toContain(`const MIN_NATIVE_BUNDLE_VERSION_CODE = ${MIN_NATIVE_BUNDLE_VERSION_CODE};`);

    // 镜像表里出现的每个版本，其 code 必须与权威表相同
    const mirrored = [...source.matchAll(/'(\d+\.\d+\.\d+)':\s*(\d+),/g)];
    expect(mirrored.length).toBeGreaterThan(0);
    for (const [, version, code] of mirrored) {
      expect(VERSION_CODE_BY_VERSION[version]).toBe(Number(code));
    }

    // 当前发布版本必须已登记进镜像表，否则线上会省略 versionCode
    const pkg = JSON.parse(readFileSync(join(process.cwd(), 'package.json'), 'utf8')) as { version: string };
    expect(source).toContain(`'${pkg.version}': ${VERSION_CODE_BY_VERSION[pkg.version]},`);
  });

  it('按映射表下发正确的 versionCode 与底座门槛', async () => {
    globalThis.fetch = vi.fn(async () => jsonResponse(
      versionFixture('v1.1.9', '# 小药盒 v1.1.9 更新说明', [apkAsset('1.1.9'), bundleAsset('1.1.9')]),
    )) as unknown as typeof fetch;

    const res = await versionGet({ request: request('/version.json'), env: { GITHUB_TOKEN: TOKEN } });
    expect(res.status).toBe(200);
    const body = await res.json() as Record<string, unknown>;

    expect(body.version).toBe('1.1.9');
    expect(body.versionCode).toBe(67);
    // 回归：曾写死 44，会让底座 44~57 的设备被误判为可增量更新
    expect(body.minNativeVersionCode).toBe(58);
    expect(body.fileSize).toBe(20929065);
    expect(body.sha256).toBe('7a7159407a0146e5089c832313a597c0e75057636350e665fac8bebad555d1e3');
    expect(body.bundleSize).toBe(8297859);
    expect(body.downloadUrl).toBe('/api/download?tag=v1.1.9');
  });

  it('发布说明里显式声明的 versionCode 优先于映射表', async () => {
    globalThis.fetch = vi.fn(async () => jsonResponse(
      versionFixture('v9.9.9', 'versionCode: 123\n\n说明', [apkAsset('9.9.9')]),
    )) as unknown as typeof fetch;

    const res = await versionGet({ request: request('/version.json'), env: { GITHUB_TOKEN: TOKEN } });
    const body = await res.json() as Record<string, unknown>;
    expect(body.versionCode).toBe(123);
  });

  it('正文注释里的 versionCode 被解析，但注释元数据不进入展示用的更新说明', async () => {
    globalThis.fetch = vi.fn(async () => jsonResponse(
      versionFixture('v9.9.9', '# 小药盒 v9.9.9 更新说明\n\n1. 打卡更顺手。\n\n<!-- versionCode: 124 -->', [apkAsset('9.9.9')]),
    )) as unknown as typeof fetch;

    const res = await versionGet({ request: request('/version.json'), env: { GITHUB_TOKEN: TOKEN } });
    const body = await res.json() as Record<string, unknown>;
    expect(body.versionCode).toBe(124);
    expect(body.releaseNotes).toBe('# 小药盒 v9.9.9 更新说明\n\n1. 打卡更顺手。');
  });

  it('正文注释声明 updateScope: native 时自动抬升 minNativeVersionCode 且不泄露注释', async () => {
    globalThis.fetch = vi.fn(async () => jsonResponse(
      versionFixture(
        'v1.3.7',
        '# 小药盒 v1.3.7 更新说明\n\n1. 支持弱网断点续传。\n\n<!-- versionCode: 99 -->\n<!-- updateScope: native -->',
        [apkAsset('1.3.7'), bundleAsset('1.3.7')],
      ),
    )) as unknown as typeof fetch;

    const res = await versionGet({ request: request('/version.json'), env: { GITHUB_TOKEN: TOKEN } });
    expect(res.status).toBe(200);
    const body = await res.json() as Record<string, unknown>;
    expect(body.updateScope).toBe('native');
    expect(body.minNativeVersionCode).toBe(99);
    expect(body.releaseNotes).toBe('# 小药盒 v1.3.7 更新说明\n\n1. 支持弱网断点续传。');
  });

  it('正文未声明 updateScope 时默认返回 web 并沿用缺省门槛 58', async () => {
    globalThis.fetch = vi.fn(async () => jsonResponse(
      versionFixture(
        'v1.3.7',
        '# 小药盒 v1.3.7 更新说明\n\n1. 优化界面排版。',
        [apkAsset('1.3.7'), bundleAsset('1.3.7')],
      ),
    )) as unknown as typeof fetch;

    const res = await versionGet({ request: request('/version.json'), env: { GITHUB_TOKEN: TOKEN } });
    const body = await res.json() as Record<string, unknown>;
    expect(body.updateScope).toBe('web');
    expect(body.minNativeVersionCode).toBe(58);
  });

  it('未登记且无法推断时省略 versionCode，而不是编造数字', async () => {
    globalThis.fetch = vi.fn(async () => jsonResponse(
      versionFixture('v2.5.0', '# 未登记版本', [apkAsset('2.5.0')]),
    )) as unknown as typeof fetch;

    const res = await versionGet({ request: request('/version.json'), env: { GITHUB_TOKEN: TOKEN } });
    const body = await res.json() as Record<string, unknown>;
    expect(body.version).toBe('2.5.0');
    expect(body).not.toHaveProperty('versionCode');
  });

  it('1.0.x 历史线性规律仍可推断', async () => {
    globalThis.fetch = vi.fn(async () => jsonResponse(
      versionFixture('v1.0.9', '# 1.0.9', [apkAsset('1.0.9')]),
    )) as unknown as typeof fetch;

    const res = await versionGet({ request: request('/version.json'), env: { GITHUB_TOKEN: TOKEN } });
    const body = await res.json() as Record<string, unknown>;
    expect(body.versionCode).toBe(44);
  });

  it('无增量包时不下发 bundle 字段与底座门槛', async () => {
    globalThis.fetch = vi.fn(async () => jsonResponse(
      versionFixture('v1.1.9', '# 1.1.9', [apkAsset('1.1.9')]),
    )) as unknown as typeof fetch;

    const res = await versionGet({ request: request('/version.json'), env: { GITHUB_TOKEN: TOKEN } });
    const body = await res.json() as Record<string, unknown>;
    expect(body).not.toHaveProperty('bundleUrl');
    expect(body).not.toHaveProperty('minNativeVersionCode');
  });

  it('未配置 token 时返回 503', async () => {
    const res = await versionGet({ request: request('/version.json'), env: {} });
    expect(res.status).toBe(503);
  });
});

describe('Cloudflare Functions: count-pills', () => {
  const TINY_JPEG = 'data:image/jpeg;base64,/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/wAALCAABAAEBAREA/8QAFAABAAAAAAAAAAAAAAAAAAAACf/EABQQAQAAAAAAAAAAAAAAAAAAAAD/2gAIAQEAAD8AVN//2Q==';

  function postReq(
    body: unknown,
    opts: { origin?: string; ip?: string; method?: string } = {},
  ): Request {
    const headers: Record<string, string> = { 'content-type': 'application/json' };
    if (opts.origin) headers.Origin = opts.origin;
    if (opts.ip) headers['CF-Connecting-IP'] = opts.ip;
    return new Request('https://xiaoyaohe.pages.dev/api/count-pills', {
      method: opts.method ?? 'POST',
      headers,
      body: opts.method === 'GET' || opts.method === 'OPTIONS' ? undefined : JSON.stringify(body),
    });
  }

  afterEach(async () => {
    vi.restoreAllMocks();
    try {
      const mod = await import('../functions/api/count-pills');
      mod.resetCountPillsRateLimiterForTest();
    } catch {
      // Module does not exist during red-phase TDD check
    }
  });

  it('OPTIONS 预检允许 POST 且拒绝非法 Origin 的 POST 请求', async () => {
    const { onRequestOptions, onRequestPost, onRequestGet } = await import('../functions/api/count-pills');

    const optRes = await onRequestOptions({
      request: postReq(null, { origin: 'https://xiaoyaohe.pages.dev', method: 'OPTIONS' }),
    });
    expect(optRes.status).toBe(204);
    expect(optRes.headers.get('access-control-allow-origin')).toBe('https://xiaoyaohe.pages.dev');
    expect(optRes.headers.get('access-control-allow-methods')).toContain('POST');

    const getRes = await onRequestGet({
      request: postReq(null, { origin: 'https://xiaoyaohe.pages.dev', method: 'GET' }),
    });
    expect(getRes.status).toBe(405);

    const evilRes = await onRequestPost({
      request: postReq({ image: TINY_JPEG, mode: 'loose' }, { origin: 'https://evil.example' }),
      env: { AI: { run: vi.fn() } },
    });
    expect(evilRes.status).toBe(403);
    expect(evilRes.headers.get('access-control-allow-origin')).toBeNull();
  });

  it('缺少 env.AI 绑定时返回 503 AI_NOT_BOUND', async () => {
    const { onRequestPost } = await import('../functions/api/count-pills');
    const res = await onRequestPost({
      request: postReq({ image: TINY_JPEG, mode: 'loose' }, { origin: 'https://xiaoyaohe.pages.dev' }),
      env: {},
    });
    expect(res.status).toBe(503);
    expect((await res.json()).error).toBe('AI_NOT_BOUND');
  });

  it('图片体积超过 1.5MB base64 时返回 413 PAYLOAD_TOO_LARGE', async () => {
    const { onRequestPost } = await import('../functions/api/count-pills');
    const oversized = `data:image/jpeg;base64,${'A'.repeat(1_550_000)}`;
    const run = vi.fn();
    const res = await onRequestPost({
      request: postReq({ image: oversized, mode: 'loose' }, { origin: 'https://localhost' }),
      env: { AI: { run } },
    });
    expect(res.status).toBe(413);
    expect((await res.json()).error).toBe('PAYLOAD_TOO_LARGE');
    expect(run).not.toHaveBeenCalled();
  });

  it('loose 与 blister 模式分别传简短 target 调用 Moondream point，并在 empty 时级联 detect 与 VLM fallback', async () => {
    const { onRequestPost } = await import('../functions/api/count-pills');
    const run = vi.fn(async (model: string, input: Record<string, unknown>) => {
      if (model === '@cf/moondream/moondream3.1-9B-A2B' && input.target === 'pill in blister') {
        return { points: [{ x: 0.25, y: 0.5 }] };
      }
      if (model === '@cf/moondream/moondream3.1-9B-A2B' && input.task === 'point') {
        return { points: [{ x: 0.2, y: 0.3 }, { x: 0.7, y: 0.8 }] };
      }
      return { points: [] };
    });

    const looseRes = await onRequestPost({
      request: postReq({ image: TINY_JPEG, mode: 'loose' }, { origin: 'capacitor://localhost', ip: '1.1.1.1' }),
      env: { AI: { run } },
    });
    expect(looseRes.status).toBe(200);
    const looseJson = await looseRes.json();
    expect(looseJson).toMatchObject({
      ok: true,
      mode: 'loose',
      engine: 'cloud',
      points: [{ x: 0.2, y: 0.3 }, { x: 0.7, y: 0.8 }],
    });
    expect(run).toHaveBeenNthCalledWith(
      1,
      '@cf/moondream/moondream3.1-9B-A2B',
      expect.objectContaining({
        task: 'point',
        image: TINY_JPEG,
        target: 'pill',
        max_objects: 250,
      }),
    );

    const blisterRes = await onRequestPost({
      request: postReq({ image: TINY_JPEG, mode: 'blister' }, { origin: 'https://xiaoyaohe.pages.dev', ip: '1.1.1.2' }),
      env: { AI: { run } },
    });
    expect(blisterRes.status).toBe(200);
    const blisterJson = await blisterRes.json();
    expect(blisterJson).toMatchObject({
      ok: true,
      mode: 'blister',
      engine: 'cloud',
      points: [{ x: 0.25, y: 0.5 }],
    });
    expect(run).toHaveBeenNthCalledWith(
      2,
      '@cf/moondream/moondream3.1-9B-A2B',
      expect.objectContaining({
        task: 'point',
        target: 'pill in blister',
      }),
    );

    // 当 point 返回空时自动降级 detect 并解析 objects 框中心，且剔除超大误框
    const detectRun = vi.fn(async (_model: string, input: Record<string, unknown>) => {
      if (input.task === 'detect') {
        return {
          objects: [
            { x_min: 0.1, y_min: 0.2, x_max: 0.2, y_max: 0.3 },
            { x_min: 0.0, y_min: 0.0, x_max: 0.9, y_max: 0.9 },
          ],
        };
      }
      return { points: [] };
    });
    const detectRes = await onRequestPost({
      request: postReq({ image: TINY_JPEG, mode: 'loose' }, { origin: 'https://xiaoyaohe.pages.dev', ip: '1.1.1.3' }),
      env: { AI: { run: detectRun } },
    });
    expect(detectRes.status).toBe(200);
    const detectJson = await detectRes.json();
    expect(detectJson.points).toEqual([{ x: 0.15, y: 0.25 }]);
    expect(detectJson.meta?.strategy).toBe('moondream_detect');

    // 当 Moondream point + detect 都为空时自动使用 Qwen VLM 兜底，即使回复含多段花括号也能提取千分比 JSON 坐标
    const vlmRun = vi.fn(async (model: string) => {
      if (model === '@cf/qwen/qwen3.8-27b') {
        return {
          response: '思考说明：{注意排除阴影}\n```json\n{"points": [[250, 500], [750, 250]]}\n```\n完成 {end}',
        };
      }
      return { points: [] };
    });
    const vlmRes = await onRequestPost({
      request: postReq({ image: TINY_JPEG, mode: 'loose' }, { origin: 'https://xiaoyaohe.pages.dev', ip: '1.1.1.4' }),
      env: { AI: { run: vlmRun } },
    });
    expect(vlmRes.status).toBe(200);
    const vlmJson = await vlmRes.json();
    expect(vlmJson.points).toEqual([
      { x: 0.25, y: 0.5 },
      { x: 0.75, y: 0.25 },
    ]);
    expect(vlmJson.meta?.strategy).toBe('qwen_vlm_points');
  });

  it('白色药片对 pill 无响应时自动追加 tablet 目标，且多药片 VLM 截断 JSON 仍能抢救全部密集坐标', async () => {
    const { onRequestPost } = await import('../functions/api/count-pills');

    // 1. 白色素片：pill 返回空，追加 tablet 目标命中
    const tabletRun = vi.fn(async (_model: string, input: Record<string, unknown>) => {
      if (input.task === 'point' && input.target === 'tablet') {
        return { points: [{ x: 0.3, y: 0.4 }, { x: 0.6, y: 0.5 }] };
      }
      return { points: [] };
    });
    const tabletRes = await onRequestPost({
      request: postReq({ image: TINY_JPEG, mode: 'loose' }, { origin: 'https://xiaoyaohe.pages.dev', ip: '2.2.2.1' }),
      env: { AI: { run: tabletRun } },
    });
    expect(tabletRes.status).toBe(200);
    const tabletJson = await tabletRes.json();
    expect(tabletJson.points).toHaveLength(2);
    expect(tabletJson.meta?.strategy).toBe('moondream_point_tablet');

    // 2. 密集多药片（60 粒，间距 0.01）：VLM 输出被截断缺少闭合括号时仍能抢救全部坐标且不被过度去重
    const gridCoords: string[] = [];
    for (let r = 0; r < 6; r += 1) {
      for (let c = 0; c < 10; c += 1) {
        gridCoords.push(`[${100 + c * 10},${100 + r * 12}]`);
      }
    }
    const truncatedJson = `{"points":[${gridCoords.join(',')},[999`;
    const denseVlmRun = vi.fn(async (model: string) => {
      if (model === '@cf/qwen/qwen3.8-27b') {
        return { response: truncatedJson, finish_reason: 'length' };
      }
      return { points: [] };
    });
    const denseRes = await onRequestPost({
      request: postReq({ image: TINY_JPEG, mode: 'loose' }, { origin: 'https://xiaoyaohe.pages.dev', ip: '2.2.2.2' }),
      env: { AI: { run: denseVlmRun } },
    });
    expect(denseRes.status).toBe(200);
    const denseJson = await denseRes.json();
    expect(denseJson.points).toHaveLength(60);
    expect(denseJson.meta?.strategy).toBe('qwen_vlm_points');
  });

  it('同 IP 高频请求触发 429 RATE_LIMITED 限流保护', async () => {
    const { onRequestPost } = await import('../functions/api/count-pills');
    const run = vi.fn(async () => ({ points: [] }));

    let lastStatus = 200;
    let lastCode = '';
    for (let i = 0; i < 20; i++) {
      const res = await onRequestPost({
        request: postReq({ image: TINY_JPEG, mode: 'loose' }, { origin: 'https://localhost', ip: '9.9.9.9' }),
        env: { AI: { run } },
      });
      lastStatus = res.status;
      if (res.status === 429) {
        lastCode = (await res.json()).error;
        break;
      }
    }
    expect(lastStatus).toBe(429);
    expect(lastCode).toBe('RATE_LIMITED');
  });
});

describe('Cloudflare Functions: llm-relay（鱼鱼 API 等不开放跨域的中转转发）', () => {
  const GOOD = 'https://xiaoyaohe.pages.dev';
  const EVIL = 'https://evil.example';
  const WEBVIEW = 'https://localhost';

  function relayReq(
    path: string,
    opts: { origin?: string; method?: string; body?: string; auth?: string; signal?: AbortSignal } = {},
  ): { request: Request; params: { path: string } } {
    const method = opts.method ?? 'GET';
    const headers: Record<string, string> = {};
    if (opts.origin) headers.Origin = opts.origin;
    if (opts.auth) headers.Authorization = opts.auth;
    if (opts.body !== undefined) headers['Content-Type'] = 'application/json';
    headers.Cookie = 'server_session=should-not-leak';
    headers['X-Internal-Secret'] = 'should-not-leak';
    // 真实运行时 params.path 不含查询串，这里同样把查询串只放在请求 URL 上
    const [routePath, search] = path.split('?');
    const request = new Request(`https://xiaoyaohe.pages.dev/api/llm-relay/${routePath}${search ? `?${search}` : ''}`, {
      method,
      headers,
      body: method === 'GET' || method === 'OPTIONS' ? undefined : (opts.body ?? '{}'),
      signal: opts.signal,
    });
    return { request, params: { path: routePath! } };
  }

  afterEach(() => {
    globalThis.fetch = originalFetch;
  });

  it('resolveUpstreamUrl 只认白名单线路并拦下路径穿越', async () => {
    const { resolveUpstreamUrl } = await import('../functions/api/llm-relay/[[path]]');
    expect(resolveUpstreamUrl('anzhiyu', 'v1/models', '')).toBe('https://www.anzhiyu.com/v1/models');
    expect(resolveUpstreamUrl('anzhiyu-cf', 'v1/chat/completions', '?a=1')).toBe('https://cf.anzhiyu.com/v1/chat/completions?a=1');
    expect(resolveUpstreamUrl('github', 'user', '')).toBeNull();
    expect(resolveUpstreamUrl('anzhiyu', '', '')).toBeNull();
    expect(resolveUpstreamUrl('anzhiyu', 'v1/../../etc', '')).toBeNull();
    expect(resolveUpstreamUrl('anzhiyu', 'v1/%2e%2e/x', '')).toBeNull();
    expect(resolveUpstreamUrl('anzhiyu', 'v1/mo\tdels', '')).toBeNull();
  });

  it('OPTIONS 预检只对白名单来源回显跨域头', async () => {
    const { onRequestOptions } = await import('../functions/api/llm-relay/[[path]]');
    const good = await onRequestOptions(relayReq('anzhiyu/v1/models', { origin: GOOD, method: 'OPTIONS' }));
    expect(good.status).toBe(204);
    expect(good.headers.get('access-control-allow-origin')).toBe(GOOD);
    expect(good.headers.get('access-control-allow-headers')).toContain('Authorization');

    const webView = await onRequestOptions(relayReq('anzhiyu/v1/chat/completions', { origin: WEBVIEW, method: 'OPTIONS' }));
    expect(webView.headers.get('access-control-allow-origin')).toBe(WEBVIEW);

    const evil = await onRequestOptions(relayReq('anzhiyu/v1/models', { origin: EVIL, method: 'OPTIONS' }));
    expect(evil.status).toBe(204);
    expect(evil.headers.get('access-control-allow-origin')).toBeNull();
  });

  it('拒绝非法来源、未知线路、路径穿越与非 GET/POST 方法', async () => {
    const { onRequest } = await import('../functions/api/llm-relay/[[path]]');
    const fetchSpy = vi.fn();
    globalThis.fetch = fetchSpy as unknown as typeof fetch;

    const evil = await onRequest(relayReq('anzhiyu/v1/models', { origin: EVIL }));
    expect(evil.status).toBe(403);
    expect((await evil.json()).code).toBe('ORIGIN_NOT_ALLOWED');

    const missing = await onRequest(relayReq('no-such-route/v1/models', { origin: GOOD }));
    expect(missing.status).toBe(404);
    expect((await missing.json()).code).toBe('RELAY_ROUTE_NOT_FOUND');

    const traversal = await onRequest(relayReq('anzhiyu/v1/..%2F..%2Fsecret', { origin: GOOD }));
    expect(traversal.status).toBe(404);

    const put = await onRequest(relayReq('anzhiyu/v1/models', { origin: GOOD, method: 'PUT', body: '{}' }));
    expect(put.status).toBe(405);

    expect(fetchSpy).not.toHaveBeenCalled();
  });

  it('运行时 params.path 是数组（Pages catch-all 语义）也能正确拆分', async () => {
    const { onRequest } = await import('../functions/api/llm-relay/[[path]]');
    const fetchMock = vi.fn(async () => new Response('{"code":"API_KEY_REQUIRED","message":"API key is required"}', {
      status: 401,
      headers: { 'Content-Type': 'application/json; charset=utf-8' },
    }));
    globalThis.fetch = fetchMock as unknown as typeof fetch;

    const relayed = await onRequest({
      request: new Request('https://xiaoyaohe.pages.dev/api/llm-relay/anzhiyu/v1/chat/completions', { headers: { Origin: GOOD } }),
      params: { path: ['anzhiyu', 'v1', 'chat', 'completions'] },
    });
    expect(relayed.status).toBe(401);
    expect(fetchMock.mock.calls[0]![0]).toBe('https://www.anzhiyu.com/v1/chat/completions');

    const missing = await onRequest({
      request: new Request('https://xiaoyaohe.pages.dev/api/llm-relay/no-such-route/v1/models', { headers: { Origin: GOOD } }),
      params: { path: ['no-such-route', 'v1', 'models'] },
    });
    expect(missing.status).toBe(404);
    expect((await missing.json()).code).toBe('RELAY_ROUTE_NOT_FOUND');
  });

  it('把鉴权头透传给上游并原样回传状态码、内容类型与正文，不转发 Cookie 与内部头', async () => {
    const { onRequest } = await import('../functions/api/llm-relay/[[path]]');
    const fetchMock = vi.fn(async () => new Response('{"code":"API_KEY_REQUIRED","message":"API key is required"}', {
      status: 401,
      headers: {
        'Content-Type': 'application/json; charset=utf-8',
        'X-Request-Id': 'req-123',
        'Set-Cookie': 'server_session=leak; path=/',
      },
    }));
    globalThis.fetch = fetchMock as unknown as typeof fetch;

    const res = await onRequest(relayReq('anzhiyu/v1/models', { origin: WEBVIEW, auth: 'Bearer sk-test' }));
    expect(res.status).toBe(401);
    expect(res.headers.get('content-type')).toBe('application/json; charset=utf-8');
    expect(res.headers.get('x-request-id')).toBe('req-123');
    expect(res.headers.get('access-control-allow-origin')).toBe(WEBVIEW);
    expect(res.headers.get('set-cookie')).toBeNull();
    expect(await res.text()).toContain('API_KEY_REQUIRED');

    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [url, init] = fetchMock.mock.calls[0]! as [string, RequestInit];
    expect(url).toBe('https://www.anzhiyu.com/v1/models');
    expect(init.method).toBe('GET');
    expect(init.headers).toEqual({ authorization: 'Bearer sk-test' });
    expect(init.body).toBeUndefined();
    expect(init.redirect).toBe('manual');
  });

  it('POST 正文与查询串原样转发到对应线路，流式正文回传', async () => {
    const { onRequest } = await import('../functions/api/llm-relay/[[path]]');
    const calls: Array<[string, RequestInit]> = [];
    globalThis.fetch = vi.fn(async (url: string | URL | Request, init?: RequestInit) => {
      calls.push([String(url), init ?? {}]);
      const chunks = ['data: {"choices":[{"delta":{"content":"你"}}]}\n\n', 'data: [DONE]\n\n'];
      const encoder = new TextEncoder();
      const stream = new ReadableStream<Uint8Array>({
        start(controller) {
          for (const chunk of chunks) controller.enqueue(encoder.encode(chunk));
          controller.close();
        },
      });
      return new Response(stream, { status: 200, headers: { 'Content-Type': 'text/event-stream' } });
    }) as unknown as typeof fetch;

    const res = await onRequest(
      relayReq('anzhiyu-cf/v1/chat/completions?stream=true', { origin: GOOD, method: 'POST', auth: 'Bearer sk-test', body: '{"model":"m"}' }),
    );
    expect(res.status).toBe(200);
    expect(res.headers.get('content-type')).toBe('text/event-stream');
    expect(await res.text()).toBe('data: {"choices":[{"delta":{"content":"你"}}]}\n\ndata: [DONE]\n\n');

    expect(calls).toHaveLength(1);
    const [url, init] = calls[0]!;
    expect(url).toBe('https://cf.anzhiyu.com/v1/chat/completions?stream=true');
    expect(init.method).toBe('POST');
    expect(init.headers).toEqual({ authorization: 'Bearer sk-test', 'content-type': 'application/json' });
    expect(init.body).toBeInstanceOf(ReadableStream);
  });

  it('上游连不上或超时返回 504 与可读错误码；客户端取消时返回 499', async () => {
    const { onRequest } = await import('../functions/api/llm-relay/[[path]]');
    globalThis.fetch = vi.fn(async () => {
      throw new TypeError('fetch failed');
    }) as unknown as typeof fetch;

    const res = await onRequest(relayReq('anzhiyu/v1/models', { origin: GOOD }));
    expect(res.status).toBe(504);
    expect(res.headers.get('access-control-allow-origin')).toBe(GOOD);
    expect(await res.json()).toMatchObject({ code: 'UPSTREAM_UNREACHABLE' });

    const controller = new AbortController();
    globalThis.fetch = vi.fn((_url: unknown, init?: RequestInit) => new Promise<Response>((_, reject) => {
      init?.signal?.addEventListener('abort', () => reject(new DOMException('aborted', 'AbortError')));
    })) as unknown as typeof fetch;
    const { request, params } = relayReq('anzhiyu/v1/models', { origin: GOOD, signal: controller.signal });
    const pending = onRequest({ request, params });
    controller.abort();
    expect((await pending).status).toBe(499);
  });
});
