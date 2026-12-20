import {
  assetApiUrl,
  corsHeaders,
  errorResponse,
  fetchWithTimeout,
  githubHeaders,
  invalidTagResponse,
  parseReleaseTag,
  pickApkAsset,
  pickBundleAsset,
  releaseApiUrl,
  sanitizeDownloadFilename,
  tokenMissingResponse,
  upstreamFailureResponse,
  type Env,
  type GithubRelease,
} from './_shared';

const DOWNLOAD_METHODS = 'GET, HEAD, OPTIONS';
const ASSET_META_CACHE_TTL_SECONDS = 120;

interface CachedAssetMeta {
  id: number;
  name: string;
  size: number | null;
}

function getEdgeCache(): Cache | null {
  try {
    const maybeCaches = (globalThis as { caches?: { default?: Cache } }).caches;
    return maybeCaches?.default ?? null;
  } catch {
    return null;
  }
}

function buildAssetMetaCacheRequest(tag: string | null, isBundle: boolean): Request {
  const keyTag = tag ?? 'latest';
  const kind = isBundle ? 'bundle' : 'apk';
  return new Request(`https://xiaoyaohe.internal/cache/download-meta/${encodeURIComponent(keyTag)}/${kind}`);
}

async function resolveTargetAsset(
  tag: string | null,
  isBundle: boolean,
  token: string,
): Promise<
  | { ok: true; asset: CachedAssetMeta }
  | { ok: false; kind: 'not_found' }
  | { ok: false; kind: 'upstream'; status: number }
> {
  const edgeCache = getEdgeCache();
  const cacheReq = edgeCache ? buildAssetMetaCacheRequest(tag, isBundle) : null;
  if (edgeCache && cacheReq) {
    try {
      const hit = await edgeCache.match(cacheReq);
      if (hit) {
        const parsed = (await hit.json()) as CachedAssetMeta;
        if (parsed && typeof parsed.id === 'number' && typeof parsed.name === 'string') {
          return { ok: true, asset: parsed };
        }
      }
    } catch {
      /* 缓存读失败不影响主流程 */
    }
  }

  const releaseRes = await fetchWithTimeout(releaseApiUrl(tag), {
    headers: githubHeaders(token, 'application/vnd.github.v3+json'),
  });
  if (!releaseRes.ok) {
    return { ok: false, kind: 'upstream', status: releaseRes.status };
  }

  const release = (await releaseRes.json()) as GithubRelease;
  const targetAsset = isBundle ? pickBundleAsset(release.assets) : pickApkAsset(release.assets);
  if (!targetAsset || typeof targetAsset.id !== 'number' || typeof targetAsset.name !== 'string') {
    return { ok: false, kind: 'not_found' };
  }

  const asset: CachedAssetMeta = {
    id: targetAsset.id,
    name: targetAsset.name,
    size: typeof targetAsset.size === 'number' && targetAsset.size > 0 ? targetAsset.size : null,
  };

  if (edgeCache && cacheReq) {
    try {
      await edgeCache.put(
        cacheReq,
        new Response(JSON.stringify(asset), {
          headers: {
            'Content-Type': 'application/json',
            'Cache-Control': `public, max-age=${ASSET_META_CACHE_TTL_SECONDS}`,
          },
        }),
      );
    } catch {
      /* 缓存写失败不影响主流程 */
    }
  }

  return { ok: true, asset };
}

/**
 * 私有仓库 Release APK 与 Web 增量更新包代理。
 *
 * 通过 Cloudflare 边缘代理直接流式回传私有 Release APK 或增量包：
 * - 不走 302 重定向到 release-assets.githubusercontent.com，避免国内移动端直连 403；
 * - 完整支持 HTTP Range、If-Range 与稳定强 ETag，适配多线程分片并发与断点续传；
 * - 对同一版本的 GitHub 资产元数据在边缘短缓存，避免多线程并发下载重复打爆 Release API。
 */
export const onRequestOptions = async (context: { request: Request }) => {
  const cors = corsHeaders(context.request, DOWNLOAD_METHODS);
  return new Response(null, {
    status: 204,
    headers: { ...cors, 'X-Content-Type-Options': 'nosniff' },
  });
};

async function handleDownload(
  context: { request: Request; env: Env },
  headOnly: boolean,
): Promise<Response> {
  const { request, env } = context;
  const cors = corsHeaders(request, DOWNLOAD_METHODS);
  const url = new URL(request.url);
  const parsedTag = parseReleaseTag(url.searchParams.get('tag') || url.searchParams.get('version'));
  if (!parsedTag.ok) return invalidTagResponse(cors);

  const token = env.GITHUB_TOKEN;
  if (!token) return tokenMissingResponse(cors);

  try {
    const isBundle = url.searchParams.get('asset') === 'bundle' || url.searchParams.get('type') === 'bundle';
    const resolved = await resolveTargetAsset(parsedTag.tag, isBundle, token);
    if (!resolved.ok) {
      if (resolved.kind === 'upstream') return upstreamFailureResponse(resolved.status, cors);
      return errorResponse(
        isBundle ? 'BUNDLE_NOT_FOUND' : 'APK_NOT_FOUND',
        isBundle ? '该版本没有可用的增量更新包。' : '该版本没有可用的安装包。',
        404,
        cors,
      );
    }

    const targetAsset = resolved.asset;
    const mimeType = isBundle ? 'application/zip' : 'application/vnd.android.package-archive';
    const safeName = sanitizeDownloadFilename(
      targetAsset.name,
      isBundle ? 'xiaoyaohe-web-bundle.zip' : 'xiaoyaohe-release.apk',
    );
    const strongEtag = `"gh-asset-${targetAsset.id}-${targetAsset.size ?? 0}"`;

    // HEAD 探测只校验资产存在并返回元数据头（含 Accept-Ranges、Content-Length、强 ETag），供多线程探测分片
    if (headOnly) {
      const headers = new Headers({
        'Content-Type': mimeType,
        'Content-Disposition': `attachment; filename="${safeName}"`,
        'X-Content-Type-Options': 'nosniff',
        'Cache-Control': 'private, max-age=0, no-store',
        'Accept-Ranges': 'bytes',
        ETag: strongEtag,
        ...cors,
      });
      if (targetAsset.size !== null) {
        headers.set('Content-Length', String(targetAsset.size));
      }
      return new Response(null, { status: 200, headers });
    }

    const upstreamHeaders = githubHeaders(token, 'application/octet-stream');
    const range = request.headers.get('Range');
    const ifRange = request.headers.get('If-Range')?.trim();
    const rangeValid = !ifRange || ifRange === strongEtag;
    if (range && rangeValid) {
      upstreamHeaders.Range = range;
    }

    const assetRes = await fetchWithTimeout(
      assetApiUrl(targetAsset.id),
      {
        method: 'GET',
        headers: upstreamHeaders,
        redirect: 'follow',
      },
      30_000,
    );

    if ((!assetRes.ok && assetRes.status !== 206) || !assetRes.body) {
      return upstreamFailureResponse(assetRes.status, cors);
    }

    const headers = new Headers({
      'Content-Type': mimeType,
      'Content-Disposition': `attachment; filename="${safeName}"`,
      'X-Content-Type-Options': 'nosniff',
      'Cache-Control': 'private, max-age=0, no-store',
      'Accept-Ranges': 'bytes',
      ETag: strongEtag,
      ...cors,
    });
    const contentLength = assetRes.headers.get('content-length')
      || (targetAsset.size !== null ? String(targetAsset.size) : null);
    if (contentLength) headers.set('Content-Length', contentLength);
    const contentRange = assetRes.headers.get('content-range');
    if (contentRange) headers.set('Content-Range', contentRange);

    return new Response(assetRes.body, { status: assetRes.status, headers });
  } catch {
    return upstreamFailureResponse(500, cors);
  }
}

export const onRequestGet = async (context: { request: Request; env: Env }) =>
  handleDownload(context, false);

export const onRequestHead = async (context: { request: Request; env: Env }) =>
  handleDownload(context, true);

export const onRequestPost = async (context: { request: Request }) =>
  errorResponse('METHOD_NOT_ALLOWED', '只支持 GET 或 HEAD。', 405, {
    ...corsHeaders(context.request, DOWNLOAD_METHODS),
    Allow: DOWNLOAD_METHODS,
  });
