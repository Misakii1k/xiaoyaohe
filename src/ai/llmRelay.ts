// 需要经同源边缘转发才能从浏览器访问的 AI 中转站。
//
// 鱼鱼 API（anzhiyu.com）的响应不带跨域头、预检直接 403，网页端与 Android WebView
// （源为 https://localhost）都无法直连。请求改发到云端 `/api/llm-relay/<线路>/...`，
// 由边缘函数在服务端代为请求；密钥仍由客户端随请求带上，边缘函数不落日志、不落存储。
//
// 保存的 baseUrl 始终是官方地址：数据外发同意、服务商名称与界面展示都不受影响，
// 只有「实际发请求用的地址」在这里换掉。
import { CLOUD_ORIGIN } from '../app/cloudOrigin';

const RELAY_PATH_PREFIX = '/api/llm-relay';

/** 上游域名（小写）→ 线路标识；必须与 functions/api/llm-relay/[[path]].ts 的白名单一致。 */
const RELAY_ROUTES: Readonly<Record<string, string>> = {
  'anzhiyu.com': 'anzhiyu',
  'www.anzhiyu.com': 'anzhiyu',
  'cf.anzhiyu.com': 'anzhiyu-cf',
};

export function relayRouteForHost(host: string): string | undefined {
  return RELAY_ROUTES[host.trim().toLowerCase()];
}

/** 该服务商是否需要走转发。地址非法时按「不需要」处理，交给后续校验报错。 */
export function needsLlmRelay(baseUrl: string): boolean {
  const route = relayRouteOf(baseUrl);
  return route !== undefined;
}

/**
 * 实际发请求用的地址：需要转发的中转站换成云端转发路径（保留原路径），
 * 其余服务商原样返回（仅去掉首尾空白与末尾斜杠）。
 */
export function resolveLlmRequestBaseUrl(baseUrl: string): string {
  const clean = baseUrl.trim().replace(/\/+$/, '');
  const parsed = relayRouteOf(clean);
  if (!parsed) return clean;
  return `${CLOUD_ORIGIN}${RELAY_PATH_PREFIX}/${parsed.route}${parsed.path}`;
}

function relayRouteOf(baseUrl: string): { route: string; path: string } | undefined {
  let url: URL;
  try {
    url = new URL(baseUrl.trim());
  } catch {
    return undefined;
  }
  const route = relayRouteForHost(url.hostname);
  if (!route) return undefined;
  return { route, path: url.pathname.replace(/\/+$/, '') };
}
