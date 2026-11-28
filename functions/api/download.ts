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

/**
 * 私有仓库 Release APK 与 Web 增量更新包代理。
 *
 * 通过 Cloudflare 边缘代理直接流式回传私有 Release APK 或增量包。
 * 不走 302 重定向到 release-assets.githubusercontent.com，
 * 避免国内移动端直连 GitHub/Azure 存储时因网络拦截或签名策略导致 403 Forbidden。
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
    const releaseRes = await fetchWithTimeout(releaseApiUrl(parsedTag.tag), {
      headers: githubHeaders(token, 'application/vnd.github.v3+json'),
    });

    if (!releaseRes.ok) {
      return upstreamFailureResponse(releaseRes.status, cors);
    }

    const release = (await releaseRes.json()) as GithubRelease;
    const isBundle = url.searchParams.get('asset') === 'bundle' || url.searchParams.get('type') === 'bundle';
    const targetAsset = isBundle ? pickBundleAsset(release.assets) : pickApkAsset(release.assets);
    if (!targetAsset || typeof targetAsset.id !== 'number' || typeof targetAsset.name !== 'string') {
      return errorResponse(
        isBundle ? 'BUNDLE_NOT_FOUND' : 'APK_NOT_FOUND',
        isBundle ? '该版本没有可用的增量更新包。' : '该版本没有可用的安装包。',
        404,
        cors,
      );
    }

    const mimeType = isBundle ? 'application/zip' : 'application/vnd.android.package-archive';
    const safeName = sanitizeDownloadFilename(
      targetAsset.name,
      isBundle ? 'xiaoyaohe-web-bundle.zip' : 'xiaoyaohe-release.apk',
    );

    // HEAD 探测只校验资产存在并返回元数据头，不拉取大文件流，避免回落 SPA HTML
    if (headOnly) {
      const headers = new Headers({
        'Content-Type': mimeType,
        'Content-Disposition': `attachment; filename="${safeName}"`,
        'X-Content-Type-Options': 'nosniff',
        'Cache-Control': 'private, max-age=0, no-store',
        'Accept-Ranges': 'bytes',
        ...cors,
      });
      if (typeof targetAsset.size === 'number' && targetAsset.size > 0) {
        headers.set('Content-Length', String(targetAsset.size));
      }
      return new Response(null, { status: 200, headers });
    }

    const upstreamHeaders = githubHeaders(token, 'application/octet-stream');
    const range = request.headers.get('Range');
    if (range) upstreamHeaders.Range = range;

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
      ...cors,
    });
    const contentLength = assetRes.headers.get('content-length')
      || (typeof targetAsset.size === 'number' && targetAsset.size > 0 ? String(targetAsset.size) : null);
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
