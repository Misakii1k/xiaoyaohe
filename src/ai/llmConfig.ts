// LLM 配置（OpenAI 兼容 endpoint），支持保存多家供应商并按优先级路由
// 用于"自然语言填表"、拍照识药和小助手对话
//
// 地址、模型和密钥作为一条记录提交，避免保存失败时把旧密钥发给新地址。
// 多家供应商同理整组提交：列表顺序即故障转移优先级，activeId 是当前默认。
import {
  clearSessionSecret,
  getSessionSecret,
  initializeSecretStore,
  LLM_CONFIG_SECRET_KEY,
  IMAGE_GEN_CONFIG_SECRET_KEY,
  IMAGE_GEN_PROFILES_SECRET_KEY,
  setSessionSecret,
} from './secretStore';
import { requestResponsesText, ResponsesHttpError } from './responsesApi';
import { resolveLlmRequestBaseUrl } from './llmRelay';
import { serviceErrorDetail } from './serviceError';

const LEGACY_LS_KEY = 'medbox.llmConfig.v1';
const LEGACY_HEALTH_KEY = 'medbox.llmHealth.v1';
const LS_HEALTH_KEY = 'medbox.llmHealth.v2';
const SILENT_CHECK_INTERVAL_MS = 10 * 60 * 1000;
/** 列表既是优先级也是外发白名单，保持在用户能一眼看完的规模。 */
export const MAX_LLM_PROVIDERS = 8;
let lastSilentCheckAt = 0;
let configMutation: Promise<void> = Promise.resolve();

export interface LlmConfig {
  baseUrl: string;
  apiKey: string;
  model: string;
}

/** 供应商使用的接口协议；auto 先试对话接口，404/405 时自动改走 Responses。 */
export type LlmApiProtocol = 'auto' | 'chat' | 'responses';

/** 一家供应商：在 LlmConfig 之上加稳定 id 和用户可读的名字。 */
export interface LlmProvider extends LlmConfig {
  id: string;
  label: string;
  protocol?: LlmApiProtocol;
}

/** 供应商全集；providers 的数组顺序就是故障转移顺序。 */
export interface LlmProviderSet {
  providers: LlmProvider[];
  activeId: string;
  /** 当前供应商失败时是否自动顺延到下一家。 */
  failover: boolean;
}

export interface LlmHealth {
  state: 'ok' | 'error' | 'unknown';
  message: string;
  at: number;
  /** 体检时拉到的模型列表（用于下拉框） */
  models?: string[];
}

/** 默认配置（apiKey 留空，用户必须在「设置」填自己的密钥） */
export const DEFAULT_LLM_CONFIG: LlmConfig = {
  baseUrl: 'https://apihub.agnes-ai.com/v1',
  apiKey: '',
  model: 'gpt-4o-mini',
};

const DEFAULT_PROVIDER_ID = 'default';
const DEFAULT_PROVIDER_LABEL = '默认服务商';

function defaultProviderSet(): LlmProviderSet {
  return {
    providers: [{ id: DEFAULT_PROVIDER_ID, label: DEFAULT_PROVIDER_LABEL, ...DEFAULT_LLM_CONFIG }],
    activeId: DEFAULT_PROVIDER_ID,
    failover: true,
  };
}

export function initializeLlmSecretStore(): Promise<void> {
  return serializeConfigMutation(async () => {
    await initializeSecretStore();
    if (getSessionSecret(LLM_CONFIG_SECRET_KEY)) {
      cleanupLegacyLlmConfig();
      await cleanupLegacyLlmSecret();
      return;
    }

    const migrated = buildLegacyLlmConfig(readLegacyLlmConfig());
    await setSessionSecret(JSON.stringify(toProviderSet(migrated)), LLM_CONFIG_SECRET_KEY);
    cleanupLegacyLlmConfig();
    await cleanupLegacyLlmSecret();
  });
}

/** 全部供应商 + 当前选择；损坏或缺失时回落到只含默认服务商的集合。 */
export function getLlmProviderSet(): LlmProviderSet {
  const stored = getSessionSecret(LLM_CONFIG_SECRET_KEY);
  if (stored) return parseStoredProviderSet(stored);

  // 启动迁移完成前短暂兼容旧版；新版一旦写入组合记录便永远以它为准。
  return toProviderSet(buildLegacyLlmConfig(readLegacyLlmConfig()));
}

/** 当前默认供应商的配置；老调用方按单供应商语义继续可用。 */
export function getLlmConfig(): LlmConfig {
  const provider = getActiveLlmProvider();
  return { baseUrl: provider.baseUrl, apiKey: provider.apiKey, model: provider.model };
}

export function getActiveLlmProvider(): LlmProvider {
  const set = getLlmProviderSet();
  return set.providers.find((item) => item.id === set.activeId) ?? set.providers[0]!;
}

/**
 * 故障转移候选：当前供应商在最前，其后按列表顺序补齐其它已填密钥的供应商。
 * failover 关闭时只返回当前供应商，绝不把数据外发到用户没选的服务商。
 */
export function getLlmRouteCandidates(): LlmProvider[] {
  const set = getLlmProviderSet();
  const active = set.providers.find((item) => item.id === set.activeId) ?? set.providers[0]!;
  const usable = (provider: LlmProvider): boolean => Boolean(provider.baseUrl && provider.apiKey);
  if (!set.failover) return usable(active) ? [active] : [];
  return [active, ...set.providers.filter((item) => item.id !== active.id)].filter(usable);
}

export function setLlmConfig(cfg: LlmConfig): Promise<void> {
  const set = getLlmProviderSet();
  const activeId = set.providers.some((item) => item.id === set.activeId)
    ? set.activeId
    : set.providers[0]?.id ?? DEFAULT_PROVIDER_ID;
  const next = normalizeProvider({
    ...(set.providers.find((item) => item.id === activeId) ?? { id: activeId, label: DEFAULT_PROVIDER_LABEL }),
    ...cfg,
  });
  return setLlmProviderSet({
    ...set,
    activeId: next.id,
    providers: set.providers.some((item) => item.id === next.id)
      ? set.providers.map((item) => (item.id === next.id ? next : item))
      : [...set.providers, next],
  });
}

/** 整组提交供应商列表；地址非法或列表为空时整笔拒绝，不留下半套配置。 */
export async function setLlmProviderSet(set: LlmProviderSet): Promise<void> {
  const providers = set.providers.map(normalizeProvider);
  if (providers.length === 0) throw new Error('至少要保留一家 AI 服务商');
  if (providers.length > MAX_LLM_PROVIDERS) throw new Error(`最多保存 ${MAX_LLM_PROVIDERS} 家 AI 服务商`);
  const ids = new Set(providers.map((item) => item.id));
  if (ids.size !== providers.length) throw new Error('服务商标识重复');
  const next: LlmProviderSet = {
    providers,
    activeId: ids.has(set.activeId) ? set.activeId : providers[0]!.id,
    failover: set.failover !== false,
  };
  await serializeConfigMutation(async () => {
    await setSessionSecret(JSON.stringify(next), LLM_CONFIG_SECRET_KEY);
    // 删除服务商后立即清理它的体检记录，避免旧状态在列表里复活。
    pruneHealthRecords(providers.map((item) => item.id));
    cleanupLegacyLlmConfig();
    await cleanupLegacyLlmSecret();
  });
}

export function createLlmProviderId(): string {
  const random = globalThis.crypto?.randomUUID?.();
  return random ?? `provider-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 8)}`;
}

export function isUsingDefaultKey(): boolean {
  return !getLlmConfig().apiKey;
}

export function resetLlmConfig(): Promise<void> {
  return serializeConfigMutation(async () => {
    // 写入一个权威的空配置，而不是先删元数据再删密钥；失败时旧组合完整保留。
    await setSessionSecret(JSON.stringify(defaultProviderSet()), LLM_CONFIG_SECRET_KEY);
    cleanupLegacyLlmConfig();
    await cleanupLegacyLlmSecret();
  });
}

export function normalizeLlmProtocol(value: unknown): LlmApiProtocol {
  return value === 'chat' || value === 'responses' ? value : 'auto';
}

export function normalizeAndValidateBaseUrl(value: string): string {
  let raw = value.trim();
  // 手机端复制可能带有包裹引号或首尾空格
  raw = raw.replace(/^["']|["']$/g, '').trim();
  // 智能剥离用户直接粘贴的完整调用端点后缀（如 /chat/completions、/responses、/images/generations 或 /models），保留通用 Base URL
  raw = raw.replace(/\/(?:chat\/completions|responses|images\/(?:generations|edits)|models)\/?$/i, '');
  const url = new URL(raw);
  const local = url.hostname === 'localhost' || url.hostname === '127.0.0.1' || url.hostname === '::1';
  if (url.protocol !== 'https:' && !(import.meta.env.DEV && local)) {
    throw new Error('生产环境只允许 HTTPS AI 地址');
  }
  if (url.username || url.password || url.search || url.hash) {
    throw new Error('AI 地址不能包含账号密码、查询参数或片段');
  }
  let path = url.pathname.replace(/\/+$/, '');
  path = path.replace(/\/(?:chat\/completions|responses|images\/(?:generations|edits)|models)$/i, '');
  // 防止把 /v1 重复粘贴成 /v1/v1
  path = path.replace(/(?:\/v1){2,}$/i, '/v1');
  // 鱼鱼 API 的 OpenAI 兼容入口在 /v1（国内加速与 CF 加速两条线路同理）；只填官网根地址时自动补上，
  // Claude/Gemini 协议仍可直接用根地址。
  if (/^(?:(?:www|cf)\.)?anzhiyu\.com$/i.test(url.hostname) && path === '') {
    path = '/v1';
  }
  url.pathname = path;
  return url.toString().replace(/\/$/, '');
}

/** 带 HTTP 状态码的服务端错误，便于体检区分“密钥错”和“没开模型列表”。 */
export class LlmHttpError extends Error {
  constructor(message: string, public status: number) {
    super(message);
    this.name = 'LlmHttpError';
  }
}

/** 拉模型列表（用于下拉自动检测）。失败抛错。 */
export async function listModels(cfg: LlmConfig): Promise<string[]> {
  // 不开放跨域的中转站（如鱼鱼 API）在这一步换成同源转发地址；保存的 baseUrl 不变。
  const baseUrl = resolveLlmRequestBaseUrl(normalizeAndValidateBaseUrl(cfg.baseUrl));
  const r = await fetch(baseUrl + '/models', {
    method: 'GET',
    headers: { authorization: 'Bearer ' + cfg.apiKey },
    signal: AbortSignal.timeout(20_000),
  });
  if (!r.ok) {
    const d = await r.json().catch(() => ({}));
    throw new LlmHttpError(serviceErrorDetail(d, r.status), r.status);
  }
  const data = (await r.json()) as { data?: { id: string }[] };
  const ids = (data.data || [])
    .map((m) => m.id)
    .filter((id) => typeof id === 'string' && id.length > 0);
  // 去重并按字母序
  return [...new Set(ids)].sort();
}

/** 静默体检：先拉模型列表；中转没开 /models 时用一次 1 token 的对话请求确认真的能用。 */
export async function pingLlm(cfg?: LlmConfig): Promise<LlmHealth> {
  const c = cfg || getLlmConfig();
  const now = Date.now();
  if (!c.baseUrl || !c.apiKey) {
    return { state: 'error', message: '未配置 API 地址或密钥', at: now };
  }
  try {
    const models = await listModels(c);
    return {
      state: 'ok',
      message: models.length > 0 ? `已连接 · ${models.length} 个模型` : '已连接',
      at: now,
      models,
    };
  } catch (e) {
    const status = e instanceof LlmHttpError ? e.status : undefined;
    // 不少中转不开放 /models（404/405），或只接受 POST：换最小对话请求实测。
    if (status === 404 || status === 405 || status === 400) {
      try {
        const probe = await probeChatEndpoint(c);
        return {
          state: probe.ok ? 'ok' : 'error',
          message: probe.message,
          at: now,
          models: [],
        };
      } catch (probeError) {
        return { state: 'error', message: describeNetworkError(probeError), at: now };
      }
    }
    if (status === 401 || status === 403) {
      return { state: 'error', message: authFailureMessage(status), at: now };
    }
    return { state: 'error', message: describeNetworkError(e), at: now };
  }
}

/** 最小对话请求，只花 1 个输出 token，用来确认地址、密钥和模型真的能跑。 */
async function probeChatEndpoint(cfg: LlmConfig): Promise<{ ok: boolean; message: string }> {
  const baseUrl = resolveLlmRequestBaseUrl(normalizeAndValidateBaseUrl(cfg.baseUrl));
  const url = baseUrl.endsWith('/chat/completions')
    ? baseUrl
    : `${baseUrl}${baseUrl.endsWith('/v1') ? '' : '/v1'}/chat/completions`;
  const resp = await fetch(url, {
    method: 'POST',
    headers: {
      'content-type': 'application/json',
      authorization: 'Bearer ' + cfg.apiKey,
    },
    body: JSON.stringify({
      model: cfg.model,
      messages: [{ role: 'user', content: 'ping' }],
      max_tokens: 1,
      stream: false,
    }),
    signal: AbortSignal.timeout(20_000),
  });
  if (resp.ok) return { ok: true, message: '已连接（该服务未开放模型列表）' };
  // 只提供新版 Responses 接口的中转，再试一次 /responses。
  if (resp.status === 404 || resp.status === 405) {
    try {
      await requestResponsesText({
        baseUrl: cfg.baseUrl,
        apiKey: cfg.apiKey,
        model: cfg.model,
        userText: 'ping',
        timeoutMs: 20_000,
      });
      return { ok: true, message: '已连接（该服务只提供 Responses 接口）' };
    } catch (error) {
      if (error instanceof ResponsesHttpError && (error.status === 401 || error.status === 403)) {
        return { ok: false, message: authFailureMessage(error.status) };
      }
      if (error instanceof ResponsesHttpError) {
        return { ok: false, message: `Responses 接口返回 HTTP ${error.status}：${error.message}` };
      }
      return { ok: false, message: describeNetworkError(error) };
    }
  }
  const data = await resp.json().catch(() => ({}));
  const detail = serviceErrorDetail(data, resp.status);
  if (resp.status === 401 || resp.status === 403) {
    return { ok: false, message: authFailureMessage(resp.status) };
  }
  return { ok: false, message: `对话接口不可用：${detail}` };
}

/** 把 fetch 失败翻译成用户能判断的下一步。 */
function describeNetworkError(error: unknown): string {
  if (error instanceof LlmHttpError) return error.message;
  const message = error instanceof Error ? error.message : String(error);
  if (/Failed to fetch|NetworkError|Load failed|ERR_/i.test(message)) {
    return '网络不通，或该服务未允许网页跨域访问';
  }
  if (/abort|timeout|超时/i.test(message)) {
    return '连接超时，服务没有在 20 秒内响应';
  }
  return message;
}

function authFailureMessage(status: number): string {
  return status === 401
    ? '密钥无效或无权限（HTTP 401）'
    : '访问被拒绝（HTTP 403），检查密钥或该服务是否限制来源';
}

/** 每家供应商单独记录体检结果，切换时不会读到别人的模型列表。 */
export function getLlmHealth(providerId: string = getLlmProviderSet().activeId): LlmHealth {
  const unknown: LlmHealth = { state: 'unknown', message: '未检测', at: 0 };
  try {
    const raw = localStorage.getItem(LS_HEALTH_KEY);
    if (raw) {
      const parsed = JSON.parse(raw) as Record<string, LlmHealth>;
      const entry = parsed && typeof parsed === 'object' ? parsed[providerId] : undefined;
      return entry && typeof entry.state === 'string' ? entry : unknown;
    }
    // 旧版只存一条记录；迁移期把它算作当前供应商的历史结果。
    const legacy = localStorage.getItem(LEGACY_HEALTH_KEY);
    if (!legacy) return unknown;
    return providerId === getLlmProviderSet().activeId ? JSON.parse(legacy) as LlmHealth : unknown;
  } catch {
    return unknown;
  }
}

export function setLlmHealth(h: LlmHealth, providerId: string = getLlmProviderSet().activeId): void {
  try {
    const raw = localStorage.getItem(LS_HEALTH_KEY);
    const parsed = raw ? JSON.parse(raw) as Record<string, LlmHealth> : {};
    const map = parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed : {};
    const known = new Set(getLlmProviderSet().providers.map((item) => item.id));
    known.add(providerId);
    const next = Object.fromEntries(
      Object.entries({ ...map, [providerId]: h }).filter(([id]) => known.has(id)),
    );
    localStorage.setItem(LS_HEALTH_KEY, JSON.stringify(next));
    localStorage.removeItem(LEGACY_HEALTH_KEY);
  } catch {
    /* localStorage 满了就算了 */
  }
}

/** 只保留仍存在的供应商的体检记录；删除服务商后调用，避免旧状态复活。 */
function pruneHealthRecords(providerIds: readonly string[]): void {
  try {
    const raw = localStorage.getItem(LS_HEALTH_KEY);
    if (!raw) return;
    const parsed = JSON.parse(raw) as Record<string, LlmHealth>;
    const map = parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed : {};
    const keep = new Set(providerIds);
    const next = Object.fromEntries(Object.entries(map).filter(([id]) => keep.has(id)));
    localStorage.setItem(LS_HEALTH_KEY, JSON.stringify(next));
  } catch {
    /* 清理失败不阻塞配置保存 */
  }
}

/** 启动时调一次，把结果存起来；不抛错，不阻塞渲染。10 分钟内不重复检测。 */
export async function silentHealthCheck(): Promise<LlmHealth> {
  const now = Date.now();
  const activeId = getLlmProviderSet().activeId;
  if (now - lastSilentCheckAt < SILENT_CHECK_INTERVAL_MS) {
    const cached = getLlmHealth(activeId);
    if (cached.state !== 'unknown') return cached;
  }
  lastSilentCheckAt = now;
  const h = await pingLlm();
  setLlmHealth(h, activeId);
  // 让 UI 监听者知道
  window.dispatchEvent(new CustomEvent('medbox:llm-health', { detail: h }));
  return h;
}

function serializeConfigMutation(operation: () => Promise<void>): Promise<void> {
  const result = configMutation.then(operation, operation);
  configMutation = result.catch(() => undefined);
  return result;
}

function normalizeProvider(provider: Partial<LlmProvider>): LlmProvider {
  const id = provider.id?.trim() || createLlmProviderId();
  const baseUrl = normalizeAndValidateBaseUrl(provider.baseUrl ?? '');
  return {
    id,
    label: provider.label?.trim().slice(0, 40) || hostLabel(baseUrl),
    baseUrl,
    apiKey: provider.apiKey?.trim() ?? '',
    model: provider.model?.trim() || DEFAULT_LLM_CONFIG.model,
    protocol: normalizeLlmProtocol(provider.protocol),
  };
}

function hostLabel(baseUrl: string): string {
  try {
    return new URL(baseUrl).hostname;
  } catch {
    return DEFAULT_PROVIDER_LABEL;
  }
}

function toProviderSet(cfg: LlmConfig): LlmProviderSet {
  return {
    providers: [{ id: DEFAULT_PROVIDER_ID, label: hostLabel(cfg.baseUrl), ...cfg }],
    activeId: DEFAULT_PROVIDER_ID,
    failover: true,
  };
}

function parseStoredProviderSet(raw: string): LlmProviderSet {
  try {
    const parsed = JSON.parse(raw) as Partial<LlmProviderSet> & Partial<LlmConfig>;
    // v1 记录是单个 {baseUrl, apiKey, model}；读到时按单供应商解释，不丢用户密钥。
    if (!Array.isArray(parsed.providers)) return toProviderSet(parseStoredLlmConfig(parsed));
    const providers = parsed.providers
      .slice(0, MAX_LLM_PROVIDERS)
      .flatMap((item) => {
        try {
          return [normalizeProvider(item)];
        } catch {
          // 单家地址损坏只丢这一家，其余供应商仍然可用。
          return [];
        }
      });
    if (providers.length === 0) return defaultProviderSet();
    const seen = new Set<string>();
    const unique = providers.filter((item) => (seen.has(item.id) ? false : (seen.add(item.id), true)));
    return {
      providers: unique,
      activeId: unique.some((item) => item.id === parsed.activeId) ? parsed.activeId! : unique[0]!.id,
      failover: parsed.failover !== false,
    };
  } catch {
    // 权威记录损坏时整组失败关闭，不把旧密钥改配到默认服务商。
    return defaultProviderSet();
  }
}

function parseStoredLlmConfig(parsed: Partial<LlmConfig>): LlmConfig {
  try {
    if (typeof parsed.baseUrl !== 'string' || !parsed.baseUrl.trim()) throw new Error('Invalid base URL');
    return {
      baseUrl: normalizeAndValidateBaseUrl(parsed.baseUrl),
      apiKey: typeof parsed.apiKey === 'string' ? parsed.apiKey.trim() : '',
      model: parsed.model?.trim() || DEFAULT_LLM_CONFIG.model,
    };
  } catch {
    return { ...DEFAULT_LLM_CONFIG };
  }
}

function readLegacyLlmConfig(): Partial<LlmConfig> {
  try {
    const raw = localStorage.getItem(LEGACY_LS_KEY);
    return raw ? JSON.parse(raw) as Partial<LlmConfig> : {};
  } catch {
    return {};
  }
}

function cleanupLegacyLlmConfig(): void {
  try { localStorage.removeItem(LEGACY_LS_KEY); } catch { /* authoritative record is already committed */ }
}

async function cleanupLegacyLlmSecret(): Promise<void> {
  if (!getSessionSecret()) return;
  try {
    await clearSessionSecret();
  } catch {
    // 组合记录已成为唯一权威值；下次启动会继续清理迁移残留。
  }
}

function buildLegacyLlmConfig(legacy: Partial<LlmConfig>): LlmConfig {
  const legacyKey = getSessionSecret() || legacy.apiKey?.trim() || '';
  const model = legacy.model?.trim() || DEFAULT_LLM_CONFIG.model;
  if (typeof legacy.baseUrl !== 'string' || !legacy.baseUrl.trim()) {
    // 没有旧端点时，旧密钥的服务商归属无法确认，不能默认发送给 Agnes。
    return { ...DEFAULT_LLM_CONFIG, model };
  }
  try {
    return {
      baseUrl: normalizeAndValidateBaseUrl(legacy.baseUrl),
      apiKey: legacyKey,
      model,
    };
  } catch {
    // 端点无效时整组失败关闭，避免"默认端点 + 旧服务商密钥"的危险重配对。
    return { ...DEFAULT_LLM_CONFIG, model };
  }
}

export type ImageGenEndpointMode = 'auto' | 'edits' | 'generations';

/** 出图比例；只影响文生图，修图模式始终跟随原照片。 */
export type ImageAspectRatio = '1:1' | '4:3' | '3:4' | '16:9';
/** 出图清晰度；high 会按模型能力提升尺寸档位。 */
export type ImageQuality = 'standard' | 'high';

export function normalizeImageAspectRatio(value: unknown): ImageAspectRatio {
  return value === '4:3' || value === '3:4' || value === '16:9' ? value : '1:1';
}

export function normalizeImageQuality(value: unknown): ImageQuality {
  return value === 'high' ? 'high' : 'standard';
}

/** 独立 AI 生图服务商配置 */
export interface ImageGenConfig {
  enabled: boolean;
  baseUrl: string;
  apiKey: string;
  model: string;
  endpointMode?: ImageGenEndpointMode;
  /** 可选的对话/视觉模型，专门用于看参考图、提取药盒特征；留空则用「对话模型」。 */
  chatModel?: string;
  aspectRatio?: ImageAspectRatio;
  quality?: ImageQuality;
}

export const DEFAULT_IMAGE_GEN_CONFIG: ImageGenConfig = {
  enabled: true,
  baseUrl: '',
  apiKey: '',
  model: 'gpt-image-1',
  endpointMode: 'auto',
  chatModel: '',
  aspectRatio: '1:1',
  quality: 'standard',
};

/** 读取当前保存的生图独立配置 */
export function getImageGenConfig(): ImageGenConfig {
  const stored = getSessionSecret(IMAGE_GEN_CONFIG_SECRET_KEY);
  if (!stored) return { ...DEFAULT_IMAGE_GEN_CONFIG };
  try {
    const parsed = JSON.parse(stored) as Partial<ImageGenConfig>;
    const mode = parsed.endpointMode === 'edits' || parsed.endpointMode === 'generations'
      ? parsed.endpointMode
      : 'auto';
    return {
      enabled: parsed.enabled !== false,
      baseUrl: typeof parsed.baseUrl === 'string' ? parsed.baseUrl.trim() : '',
      apiKey: typeof parsed.apiKey === 'string' ? parsed.apiKey.trim() : '',
      model: typeof parsed.model === 'string' && parsed.model.trim() ? parsed.model.trim() : 'gpt-image-1',
      endpointMode: mode,
      chatModel: typeof parsed.chatModel === 'string' ? parsed.chatModel.trim() : '',
      aspectRatio: normalizeImageAspectRatio(parsed.aspectRatio),
      quality: normalizeImageQuality(parsed.quality),
    };
  } catch {
    return { ...DEFAULT_IMAGE_GEN_CONFIG };
  }
}

/** 提交生图独立配置 */
export async function setImageGenConfig(cfg: ImageGenConfig): Promise<void> {
  let normalizedBaseUrl = '';
  if (cfg.baseUrl.trim()) {
    normalizedBaseUrl = normalizeAndValidateBaseUrl(cfg.baseUrl);
  }
  const clean: ImageGenConfig = {
    enabled: cfg.enabled !== false,
    baseUrl: normalizedBaseUrl,
    apiKey: cfg.apiKey.trim(),
    model: cfg.model.trim() || 'gpt-image-1',
    endpointMode: cfg.endpointMode === 'edits' || cfg.endpointMode === 'generations'
      ? cfg.endpointMode
      : 'auto',
    chatModel: (cfg.chatModel ?? '').trim(),
    aspectRatio: normalizeImageAspectRatio(cfg.aspectRatio),
    quality: normalizeImageQuality(cfg.quality),
  };
  await serializeConfigMutation(async () => {
    await setSessionSecret(JSON.stringify(clean), IMAGE_GEN_CONFIG_SECRET_KEY);
  });
}

export interface ImageGenProfile {
  id: string;
  name: string;
  baseUrl: string;
  apiKey: string;
  model: string;
  endpointMode: ImageGenEndpointMode;
  chatModel?: string;
  aspectRatio?: ImageAspectRatio;
  quality?: ImageQuality;
  createdAt: number;
}

/** 读取所有保存的生图自定义配置 */
export function getSavedImageGenProfiles(): ImageGenProfile[] {
  const stored = getSessionSecret(IMAGE_GEN_PROFILES_SECRET_KEY);
  if (!stored) return [];
  try {
    const list = JSON.parse(stored);
    if (!Array.isArray(list)) return [];
    return list.map((item) => ({
      id: typeof item.id === 'string' ? item.id : `igp_${Date.now()}_${Math.random().toString(36).slice(2, 6)}`,
      name: typeof item.name === 'string' && item.name.trim() ? item.name.trim() : '未命名配置',
      baseUrl: typeof item.baseUrl === 'string' ? item.baseUrl.trim() : '',
      apiKey: typeof item.apiKey === 'string' ? item.apiKey.trim() : '',
      model: typeof item.model === 'string' && item.model.trim() ? item.model.trim() : 'gpt-image-1',
      endpointMode: (item.endpointMode === 'edits' || item.endpointMode === 'generations' ? item.endpointMode : 'auto') as ImageGenEndpointMode,
      chatModel: typeof item.chatModel === 'string' ? item.chatModel.trim() : '',
      aspectRatio: normalizeImageAspectRatio(item.aspectRatio),
      quality: normalizeImageQuality(item.quality),
      createdAt: typeof item.createdAt === 'number' ? item.createdAt : Date.now(),
    }));
  } catch {
    return [];
  }
}

/** 保存或更新生图配置档案 */
export async function saveImageGenProfile(profile: Omit<ImageGenProfile, 'id' | 'createdAt'> & { id?: string }): Promise<ImageGenProfile> {
  const list = getSavedImageGenProfiles();
  let normalizedBaseUrl = '';
  if (profile.baseUrl.trim()) {
    normalizedBaseUrl = normalizeAndValidateBaseUrl(profile.baseUrl);
  }
  const id = profile.id || `igp_${Date.now()}_${Math.random().toString(36).slice(2, 6)}`;
  const item: ImageGenProfile = {
    id,
    name: profile.name.trim() || '自定义生图配置',
    baseUrl: normalizedBaseUrl,
    apiKey: profile.apiKey.trim(),
    model: profile.model.trim() || 'gpt-image-1',
    endpointMode: profile.endpointMode === 'edits' || profile.endpointMode === 'generations' ? profile.endpointMode : 'auto',
    chatModel: (profile.chatModel ?? '').trim(),
    aspectRatio: normalizeImageAspectRatio(profile.aspectRatio),
    quality: normalizeImageQuality(profile.quality),
    createdAt: Date.now(),
  };
  const existingIdx = list.findIndex((p) => p.id === id);
  if (existingIdx >= 0) {
    list[existingIdx] = item;
  } else {
    list.unshift(item);
  }
  await serializeConfigMutation(async () => {
    await setSessionSecret(JSON.stringify(list), IMAGE_GEN_PROFILES_SECRET_KEY);
  });
  return item;
}

/** 删除指定的生图配置档案 */
export async function deleteImageGenProfile(id: string): Promise<void> {
  const list = getSavedImageGenProfiles().filter((p) => p.id !== id);
  await serializeConfigMutation(async () => {
    await setSessionSecret(JSON.stringify(list), IMAGE_GEN_PROFILES_SECRET_KEY);
  });
}


/**
 * 获取生图实际生效的配置：
 * 若单独配置了 baseUrl / apiKey 则优先使用；
 * 若未单独填写，且主 AI 服务商可用，则自动复用主 AI 服务商的凭据，极大降低配置门槛。
 */
export function getEffectiveImageGenConfig(): {
  enabled: boolean;
  baseUrl: string;
  apiKey: string;
  model: string;
  endpointMode: ImageGenEndpointMode;
  chatModel: string;
  aspectRatio: ImageAspectRatio;
  quality: ImageQuality;
  isConfigured: boolean;
  isDerivedFromMain: boolean;
} {
  const cfg = getImageGenConfig();
  const activeLlm = getActiveLlmProvider();
  const hasCustomUrl = Boolean(cfg.baseUrl.trim());
  const hasCustomKey = Boolean(cfg.apiKey.trim());

  const baseUrl = hasCustomUrl ? cfg.baseUrl.trim() : activeLlm.baseUrl.trim();
  const apiKey = hasCustomKey ? cfg.apiKey.trim() : activeLlm.apiKey.trim();
  const model = cfg.model.trim() || 'gpt-image-1';
  const endpointMode = cfg.endpointMode || 'auto';
  const isConfigured = cfg.enabled && Boolean(baseUrl && apiKey);
  const isDerivedFromMain = isConfigured && (!hasCustomUrl || !hasCustomKey);

  return {
    enabled: cfg.enabled,
    baseUrl,
    apiKey,
    model,
    endpointMode,
    chatModel: (cfg.chatModel ?? '').trim(),
    aspectRatio: normalizeImageAspectRatio(cfg.aspectRatio),
    quality: normalizeImageQuality(cfg.quality),
    isConfigured,
    isDerivedFromMain,
  };
}

/**
 * 参考图理解实际使用的对话模型配置。
 * - 生图面板填了对话模型，且生图服务地址/密钥齐全：走生图服务商自己的 chat 接口；
 * - 否则回落到「对话模型」里当前选中的服务商，绝不把 A 家的密钥配到 B 家地址。
 */
export function getEffectiveImageChatConfig(): {
  baseUrl: string;
  apiKey: string;
  model: string;
  /** 是否使用生图面板独立配置的对话模型（false 表示复用主对话模型）。 */
  isDedicated: boolean;
  configured: boolean;
} {
  const cfg = getImageGenConfig();
  const chatModel = (cfg.chatModel ?? '').trim();
  const imageUrl = cfg.baseUrl.trim();
  const imageKey = cfg.apiKey.trim();

  if (chatModel && imageUrl && imageKey) {
    return {
      baseUrl: imageUrl,
      apiKey: imageKey,
      model: chatModel,
      isDedicated: true,
      configured: true,
    };
  }

  const active = getActiveLlmProvider();
  return {
    baseUrl: active.baseUrl.trim(),
    apiKey: active.apiKey.trim(),
    model: active.model.trim(),
    isDedicated: false,
    configured: Boolean(active.baseUrl.trim() && active.apiKey.trim() && active.model.trim()),
  };
}

/** 把生图面板里的对话模型整理成一家可写入「对话模型」的服务商配置。 */
export function buildAssistantProviderFromImageChat(providerId: string): LlmProvider | null {
  const chat = getEffectiveImageChatConfig();
  if (!chat.isDedicated || !chat.configured) return null;
  const baseUrl = chat.baseUrl
    .replace(/\/+$/, '')
    .replace(/\/images\/(?:generations|edits)$/i, '');
  try {
    return {
      id: providerId,
      label: '生图服务 · 对话',
      baseUrl: normalizeAndValidateBaseUrl(baseUrl),
      apiKey: chat.apiKey,
      model: chat.model,
    };
  } catch {
    return null;
  }
}

/** 测试生图服务连通性（检测对应端点 /models 或网络连通度） */
export async function pingImageGenService(cfg?: ImageGenConfig): Promise<LlmHealth> {
  const effective = cfg ? {
    baseUrl: cfg.baseUrl.trim() || getActiveLlmProvider().baseUrl.trim(),
    apiKey: cfg.apiKey.trim() || getActiveLlmProvider().apiKey.trim(),
    model: cfg.model.trim() || 'gpt-image-1',
  } : getEffectiveImageGenConfig();

  const now = Date.now();
  if (!effective.baseUrl || !effective.apiKey) {
    return { state: 'error', message: '未配置 API 地址或密钥', at: now };
  }
  try {
    const models = await listModels({
      baseUrl: effective.baseUrl,
      apiKey: effective.apiKey,
      model: effective.model,
    });
    return {
      state: 'ok',
      message: models.length > 0 ? `已连接 · 发现 ${models.length} 个模型` : '已连接',
      at: now,
      models,
    };
  } catch (e) {
    const status = e instanceof LlmHttpError ? e.status : undefined;
    // 生图中转常常只实现 /images/generations，没有 /models；用一次根地址探测区分“能连”和“密钥错”。
    if (status === 404 || status === 405 || status === 400) {
      const probe = await probeHostReachability(effective.baseUrl, effective.apiKey);
      return {
        state: probe.ok ? 'ok' : 'error',
        message: probe.ok
          ? '地址已连通（该服务未开放模型列表），保存后可直接试出图'
          : probe.message,
        at: now,
        models: [],
      };
    }
    if (status === 401 || status === 403) {
      return { state: 'error', message: authFailureMessage(status), at: now };
    }
    return { state: 'error', message: describeNetworkError(e), at: now };
  }
}

/** 根地址探测：能收到任何 HTTP 响应就说明网络和域名没问题。 */
async function probeHostReachability(
  baseUrl: string,
  apiKey: string,
): Promise<{ ok: boolean; message: string }> {
  try {
    const resp = await fetch(resolveLlmRequestBaseUrl(baseUrl), {
      method: 'GET',
      headers: { authorization: 'Bearer ' + apiKey },
      signal: AbortSignal.timeout(12_000),
    });
    if (resp.status === 401 || resp.status === 403) {
      return { ok: false, message: authFailureMessage(resp.status) };
    }
    return { ok: true, message: `地址已连通（HTTP ${resp.status}）` };
  } catch (error) {
    return { ok: false, message: describeNetworkError(error) };
  }
}
