import {
  corsHeaders,
  errorResponse,
  fetchWithTimeout,
  githubHeaders,
  jsonResponse,
  releaseApiUrl,
  tokenMissingResponse,
  upstreamFailureResponse,
  type Env,
  type GithubRelease,
} from './api/_shared';

export const onRequestOptions = async (context: { request: Request }) => {
  const headers = corsHeaders(context.request, 'GET, HEAD, OPTIONS');
  if (Object.keys(headers).length === 0) {
    return new Response(null, { status: 204, headers: { 'X-Content-Type-Options': 'nosniff' } });
  }
  return new Response(null, { status: 204, headers: { ...headers, 'X-Content-Type-Options': 'nosniff' } });
};

export const onRequestHead = async (context: { request: Request; env: Env }) => {
  const cors = corsHeaders(context.request, 'GET, HEAD, OPTIONS');
  if (!context.env.GITHUB_TOKEN) {
    return tokenMissingResponse(cors);
  }
  return new Response(null, {
    status: 200,
    headers: {
      'Content-Type': 'application/json; charset=utf-8',
      'Cache-Control': 'public, max-age=60, s-maxage=300',
      'X-Content-Type-Options': 'nosniff',
      ...cors,
    },
  });
};

/**
 * 动态版本元数据端点（GET /version.json）。
 *
 * 优先从 GitHub Releases 读取最新正式发布的 Release 元数据，
 * 动态提取 APK 与 Web Bundle 的真实字节数与 SHA256 校验和，
 * 彻底杜绝 CDN 静态 version.json 与实际分发附件之间的哈希漂移。
 */

/**
 * package.json 版本号 → Android versionCode 映射。
 *
 * 必须与 `scripts/lib/release-utils.mjs` 的 `VERSION_CODE_BY_VERSION` 保持一致
 * （Pages Functions 打包不引 scripts/，只能在此镜像一份；
 * `tests/functionsApi.test.ts` 有一致性断言守住两者不漂移）。
 */
const VERSION_CODE_BY_VERSION: Record<string, number> = {
  '1.0.20': 55,
  '1.0.21': 56,
  '1.0.22': 57,
  '1.1.0': 58,
  '1.1.1': 59,
  '1.1.2': 60,
  '1.1.3': 61,
  '1.1.4': 62,
  '1.1.5': 63,
  '1.1.6': 64,
  '1.1.7': 65,
  '1.1.8': 66,
  '1.1.9': 67, '1.1.10': 68, '1.1.11': 69, '1.1.12': 70, '1.1.13': 71, '1.1.14': 72,
  '1.1.15': 73,
  '1.1.16': 74, '1.1.17': 75, '1.1.18': 76,
  '1.2.0': 77,
  '1.2.1': 78, '1.2.2': 79, '1.2.3': 80, '1.2.4': 81, '1.2.5': 82, '1.2.6': 83, '1.2.7': 84, '1.2.8': 85, '1.2.9': 86, '1.2.10': 87, '1.2.11': 88, '1.2.12': 89, '1.2.13': 90, '1.2.14': 91, '1.3.0': 92, '1.3.1': 93, '1.3.2': 94, '1.3.3': 95, '1.3.4': 96, '1.3.5': 97, '1.3.6': 98, '1.3.7': 99, '1.3.8': 100, '1.3.9': 101, '1.3.10': 102, '1.3.11': 103, '1.3.12': 104, '1.3.13': 105, '1.3.14': 106, '1.3.15': 107, '1.4.0': 108, '1.4.1': 109, '1.4.2': 110, '1.4.3': 111, '1.5.0': 112, '1.5.1': 113, '1.5.5': 117, '1.5.6': 118, '1.5.7': 119, '1.6.0': 120, '1.6.1': 121, '1.6.2': 122,
};

/**
 * 支持 Web 增量热更新的最低原生底座 versionCode。
 * 与 `scripts/lib/release-utils.mjs` 的 `MIN_NATIVE_BUNDLE_VERSION_CODE` 一致：
 * 低于此值的底座缺少 v1.1.0 起的原生闹钟修复，必须走全量 APK 更新。
 */
const MIN_NATIVE_BUNDLE_VERSION_CODE = 58;

/**
 * 解析 Android versionCode，按可靠性从高到低尝试：
 * 1. 发布说明正文里显式声明的 versionCode；
 * 2. 版本号映射表（发版 SOP 要求新版本必须登记）；
 * 3. `1.0.x` 的历史线性规律（35 + patch）。
 *
 * 全部落空时返回 null——绝不编造数字，让调用方省略该字段，
 * 客户端会退回按版本号字符串比较，而不是拿错误的 code 做判断。
 */
function parseVersionCode(version: string, body?: string): number | null {
  if (body) {
    const m = body.match(/versionCode[:\s]+(\d+)/i);
    const codeStr = m?.[1];
    if (codeStr) return parseInt(codeStr, 10);
  }
  const mapped = VERSION_CODE_BY_VERSION[version];
  if (typeof mapped === 'number') return mapped;
  const match = version.match(/^1\.0\.(\d+)$/);
  const patchStr = match?.[1];
  if (patchStr) {
    return 35 + parseInt(patchStr, 10);
  }
  return null;
}

function parseUpdatePolicy(
  body: string | undefined,
  versionCode: number | null,
): { updateScope: 'web' | 'native'; minNativeVersionCode: number } {
  let updateScope: 'web' | 'native' = 'web';
  let explicitMinCode: number | null = null;

  if (body) {
    const scopeMatch = body.match(/updateScope[:\s]+(native|web)/i);
    if (scopeMatch?.[1]) {
      updateScope = scopeMatch[1].toLowerCase() === 'native' ? 'native' : 'web';
    }
    const minMatch = body.match(/minNativeVersionCode[:\s]+(\d+)/i);
    if (minMatch?.[1]) {
      const parsed = parseInt(minMatch[1], 10);
      if (Number.isFinite(parsed) && parsed > 0) {
        explicitMinCode = parsed;
      }
    }
  }

  let minNativeVersionCode = explicitMinCode ?? MIN_NATIVE_BUNDLE_VERSION_CODE;
  if (updateScope === 'native' && versionCode !== null) {
    minNativeVersionCode = Math.max(minNativeVersionCode, versionCode);
  }
  return { updateScope, minNativeVersionCode };
}

export const onRequestGet = async (context: { request: Request; env: Env }) => {
  const { request, env } = context;
  const token = env.GITHUB_TOKEN;
  const cors = corsHeaders(request, 'GET, HEAD, OPTIONS');
  const cacheHeaders = { 'Cache-Control': 'public, max-age=60, s-maxage=300', ...cors };

  if (!token) {
    return tokenMissingResponse(cors);
  }

  try {
    const res = await fetchWithTimeout(releaseApiUrl(null), {
      headers: githubHeaders(token, 'application/vnd.github.v3+json'),
    });

    if (!res.ok) {
      return upstreamFailureResponse(res.status, cors);
    }

    const release = (await res.json()) as GithubRelease;
    const rawTag = typeof release.tag_name === 'string' ? release.tag_name.trim() : '';
    const version = rawTag.startsWith('v') || rawTag.startsWith('V') ? rawTag.slice(1) : rawTag;
    if (!version) {
      return upstreamFailureResponse(502, cors);
    }

    const assets = Array.isArray(release.assets) ? release.assets : [];
    const apkAsset = assets.find((a) => typeof a.name === 'string' && a.name.endsWith('.apk') && !a.name.includes('unaligned'));
    const bundleAsset = assets.find((a) => typeof a.name === 'string' && a.name.endsWith('.zip') && (a.name.includes('bundle') || a.name.includes('web')));

    const apkDigest = typeof (apkAsset as Record<string, unknown> | undefined)?.digest === 'string' ? (apkAsset as Record<string, unknown>).digest as string : undefined;
    const apkSha256 = apkDigest && apkDigest.startsWith('sha256:')
      ? apkDigest.slice(7).toLowerCase()
      : undefined;

    const bundleDigest = typeof (bundleAsset as Record<string, unknown> | undefined)?.digest === 'string' ? (bundleAsset as Record<string, unknown>).digest as string : undefined;
    const bundleSha256 = bundleDigest && bundleDigest.startsWith('sha256:')
      ? bundleDigest.slice(7).toLowerCase()
      : undefined;

    const manifest: Record<string, unknown> = {
      version,
      releaseDate: typeof release.published_at === 'string' ? release.published_at.slice(0, 10) : new Date().toISOString().slice(0, 10),
      downloadUrl: `/api/download?tag=v${encodeURIComponent(version)}`,
    };

    // 解析不出可信的 versionCode 时整个字段省略，客户端退回按版本号字符串比较。
    const rawBody = typeof release.body === 'string' ? release.body : undefined;
    const versionCode = parseVersionCode(version, rawBody);
    if (versionCode !== null) {
      manifest.versionCode = versionCode;
    }

    const updatePolicy = parseUpdatePolicy(rawBody, versionCode);
    manifest.updateScope = updatePolicy.updateScope;

    if (apkAsset) {
      if (typeof apkAsset.size === 'number' && apkAsset.size > 0) {
        manifest.fileSize = apkAsset.size;
      }
      if (apkSha256) {
        manifest.sha256 = apkSha256;
      }
    }

    if (bundleAsset) {
      manifest.bundleUrl = `/api/download?tag=v${encodeURIComponent(version)}&asset=bundle`;
      if (typeof bundleAsset.size === 'number' && bundleAsset.size > 0) {
        manifest.bundleSize = bundleAsset.size;
      }
      if (bundleSha256) {
        manifest.bundleSha256 = bundleSha256;
      }
      manifest.minNativeVersionCode = updatePolicy.minNativeVersionCode;
    } else if (updatePolicy.updateScope === 'native') {
      manifest.minNativeVersionCode = updatePolicy.minNativeVersionCode;
    }

    if (typeof release.body === 'string' && release.body.trim()) {
      // versionCode 已在上面从正文注释里解析过；`<!-- versionCode: 68 -->` 这类元数据不展示给用户
      const notes = release.body.replace(/<!--[\s\S]*?-->/g, '').replace(/\n{3,}/g, '\n\n').trim();
      if (notes) manifest.releaseNotes = notes;
    }

    return jsonResponse(manifest, 200, cacheHeaders);
  } catch {
    return upstreamFailureResponse(500, cors);
  }
};

export const onRequestPost = async (context: { request: Request }) =>
  errorResponse('METHOD_NOT_ALLOWED', '只支持 GET 或 HEAD。', 405, {
    ...corsHeaders(context.request, 'GET, HEAD, OPTIONS'),
    Allow: 'GET, HEAD, OPTIONS',
  });
