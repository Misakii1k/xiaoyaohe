// 云端部署源（Cloudflare Pages）：边缘函数 /api/* 都挂在它下面。
// 独立成轻量模块，供更新通道、数药片与 AI 中转转发共用，避免 AI 模块拖入同步/通知依赖。
// 支持通过构建期 VITE_CLOUD_ORIGIN 覆盖（预发 / 自定义域名）。
const CONFIGURED_CLOUD_ORIGIN = (
  typeof import.meta !== 'undefined'
  && typeof import.meta.env?.VITE_CLOUD_ORIGIN === 'string'
  && import.meta.env.VITE_CLOUD_ORIGIN.trim().startsWith('https://')
)
  ? import.meta.env.VITE_CLOUD_ORIGIN.trim().replace(/\/+$/, '')
  : 'https://xiaoyaohe.pages.dev';

export const CLOUD_ORIGIN = CONFIGURED_CLOUD_ORIGIN;
