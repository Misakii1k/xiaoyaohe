import type { AssistantChatRecord } from '../../db/schema';

/** 超过 2 小时未互动再次打开助手时，自动开启新一轮对话 */
export const AUTO_NEW_SESSION_IDLE_MS = 2 * 60 * 60 * 1000;

/** 同一会话内相邻两条消息超过 15 分钟插入时间分隔 */
export const MESSAGE_TIME_GAP_MS = 15 * 60 * 1000;

export const LAST_ACTIVE_AT_KEY = 'medbox.assistant.last-active-at.v1';

export interface AssistantSessionSummary {
  id: string;
  title: string;
  updatedAt: number;
  createdAt: number;
  turnCount: number;
  records: AssistantChatRecord[];
}

export function createSessionId(now = Date.now()): string {
  const rand = Math.random().toString(36).slice(2, 8);
  return `sess_${now.toString(36)}_${rand}`;
}

export function loadLastActiveAt(): number {
  try {
    const raw = localStorage.getItem(LAST_ACTIVE_AT_KEY);
    if (!raw) return 0;
    const parsed = Number(raw);
    return Number.isFinite(parsed) && parsed > 0 ? parsed : 0;
  } catch {
    return 0;
  }
}

export function saveLastActiveAt(ts = Date.now()): void {
  try {
    localStorage.setItem(LAST_ACTIVE_AT_KEY, String(ts));
  } catch {
    /* ignore storage failures */
  }
}

/**
 * 判断是否应当自动开启新一轮对话：
 * - 当前会话必须已有消息（空会话不需要重复新建）；
 * - 取「当前会话最后一条消息时间」与「最近一次活跃时间」的较大值作为参考，
 *   距今达到或超过 idleMs 时返回 true。
 */
export function shouldAutoStartNewSession(
  lastMessageAt: number | undefined,
  lastActiveAt: number,
  now = Date.now(),
  idleMs = AUTO_NEW_SESSION_IDLE_MS,
): boolean {
  if (!lastMessageAt || !Number.isFinite(lastMessageAt)) return false;
  const reference = Math.max(lastMessageAt, Number.isFinite(lastActiveAt) ? lastActiveAt : 0);
  return now - reference >= idleMs;
}

/** 提炼单段会话的简短标题（优先首条用户消息） */
function summarizeSessionTitle(records: readonly AssistantChatRecord[]): string {
  const firstUser = records.find((r) => r.role === 'user' && r.content.trim().length > 0);
  const raw = (firstUser?.content ?? records[0]?.content ?? '新对话')
    .replace(/\s+/g, ' ')
    .trim();
  if (!raw) return '新对话';
  return raw.length > 26 ? `${raw.slice(0, 26)}…` : raw;
}

/**
 * 将按 createdAt 升序排列的聊天记录聚合为会话列表（按最后活跃时间降序，最新的在前）。
 * - 带 `sessionId` 的记录按 `sessionId` 聚合；
 * - 历史遗留无 `sessionId` 的记录，按相邻间隔 >= idleMs 自动切分为多段。
 */
export function groupRecordsIntoSessions(
  records: readonly AssistantChatRecord[],
  idleMs = AUTO_NEW_SESSION_IDLE_MS,
): AssistantSessionSummary[] {
  if (records.length === 0) return [];
  const sorted = [...records].sort((a, b) => a.createdAt - b.createdAt);
  const buckets = new Map<string, AssistantChatRecord[]>();

  let legacyGroupIndex = 0;
  let lastLegacyAt = 0;

  for (const record of sorted) {
    let key = record.sessionId?.trim();
    if (!key) {
      if (lastLegacyAt > 0 && record.createdAt - lastLegacyAt >= idleMs) {
        legacyGroupIndex += 1;
      }
      lastLegacyAt = record.createdAt;
      key = `legacy_${legacyGroupIndex}`;
    }
    const list = buckets.get(key);
    if (list) list.push(record);
    else buckets.set(key, [record]);
  }

  const sessions: AssistantSessionSummary[] = [];
  for (const [id, list] of buckets.entries()) {
    const first = list[0]!;
    const last = list[list.length - 1]!;
    const userCount = list.filter((r) => r.role === 'user').length;
    sessions.push({
      id,
      title: summarizeSessionTitle(list),
      createdAt: first.createdAt,
      updatedAt: last.createdAt,
      turnCount: Math.max(userCount, Math.ceil(list.length / 2)),
      records: list,
    });
  }

  return sessions.sort((a, b) => b.updatedAt - a.updatedAt);
}

/** 判断两条相邻消息之间是否需要展示时间分隔 */
export function shouldShowTimeDivider(prevAt: number | undefined, currentAt: number): boolean {
  if (!prevAt) return true;
  if (currentAt - prevAt >= MESSAGE_TIME_GAP_MS) return true;
  const prevDate = new Date(prevAt);
  const currDate = new Date(currentAt);
  return (
    prevDate.getFullYear() !== currDate.getFullYear()
    || prevDate.getMonth() !== currDate.getMonth()
    || prevDate.getDate() !== currDate.getDate()
  );
}

/** 格式化消息/历史会话时间（今天 HH:mm / 昨天 HH:mm / M月D日 HH:mm） */
export function formatSessionTimestamp(ts: number, now = Date.now()): string {
  const date = new Date(ts);
  const ref = new Date(now);
  const hh = String(date.getHours()).padStart(2, '0');
  const mm = String(date.getMinutes()).padStart(2, '0');
  const timePart = `${hh}:${mm}`;

  const sameYear = date.getFullYear() === ref.getFullYear();
  const startOfDay = (d: Date) => new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime();
  const diffDays = Math.round((startOfDay(ref) - startOfDay(date)) / 86_400_000);

  if (diffDays === 0) return `今天 ${timePart}`;
  if (diffDays === 1) return `昨天 ${timePart}`;
  if (sameYear) return `${date.getMonth() + 1}月${date.getDate()}日 ${timePart}`;
  return `${date.getFullYear()}年${date.getMonth() + 1}月${date.getDate()}日 ${timePart}`;
}
