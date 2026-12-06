import 'fake-indexeddb/auto';
import { beforeEach, describe, expect, it } from 'vitest';
import {
  AUTO_NEW_SESSION_IDLE_MS,
  formatSessionTimestamp,
  groupRecordsIntoSessions,
  shouldAutoStartNewSession,
  shouldShowTimeDivider,
} from '../src/ui/assistant/sessionManager';
import {
  appendAssistantMessage,
  clearAssistantMessages,
  deleteAssistantMessagesByIds,
  listAllAssistantMessages,
} from '../src/db/local';
import type { AssistantChatRecord } from '../src/db/schema';

function rec(
  id: string,
  role: 'user' | 'assistant',
  content: string,
  createdAt: number,
  sessionId?: string,
): AssistantChatRecord {
  return { id, role, content, createdAt, sessionId };
}

describe('assistant session manager & auto new session', () => {
  it('auto-rotates to a new session only when idle time meets or exceeds 2 hours', () => {
    const base = 1_700_000_000_000;
    // 无历史消息时不需要旋转
    expect(shouldAutoStartNewSession(undefined, base, base + AUTO_NEW_SESSION_IDLE_MS + 1)).toBe(false);
    // 刚过 1 小时 59 分：保持当前会话
    expect(shouldAutoStartNewSession(base, base, base + AUTO_NEW_SESSION_IDLE_MS - 60_000)).toBe(false);
    // 超过 2 小时：自动开启新一轮对话
    expect(shouldAutoStartNewSession(base, base, base + AUTO_NEW_SESSION_IDLE_MS)).toBe(true);
    // 消息很旧但用户 10 分钟前刚回来查看过：以最近活跃时间为准，不打断
    expect(shouldAutoStartNewSession(base, base + AUTO_NEW_SESSION_IDLE_MS, base + AUTO_NEW_SESSION_IDLE_MS + 600_000)).toBe(false);
  });

  it('groups records by sessionId and splits legacy records without sessionId by idle gap', () => {
    const t0 = 1_700_000_000_000;
    const tLater = t0 + AUTO_NEW_SESSION_IDLE_MS + 60_000;
    const tNew = tLater + 30_000;

    const sessions = groupRecordsIntoSessions([
      rec('1', 'user', '早上吃什么药', t0),
      rec('2', 'assistant', '阿司匹林 1 片', t0 + 1000),
      rec('3', 'user', '晚上需要吃维生素吗', tLater),
      rec('4', 'assistant', '不需要', tLater + 1000),
      rec('5', 'user', '帮我算算最近该买哪些药，顺便帮我看看药箱库存里有没有快要过期的常用药品', tNew, 'sess_a'),
      rec('6', 'assistant', '目前库存充足', tNew + 1000, 'sess_a'),
    ]);

    expect(sessions).toHaveLength(3);
    // 按最新活跃时间降序
    expect(sessions[0]!.id).toBe('sess_a');
    expect(sessions[0]!.title.endsWith('…')).toBe(true);
    expect(sessions[0]!.turnCount).toBe(1);
    expect(sessions[1]!.title).toBe('晚上需要吃维生素吗');
    expect(sessions[2]!.title).toBe('早上吃什么药');
  });

  it('inserts time dividers across days or gaps >= 15 minutes and formats readable timestamps', () => {
    const morning = new Date(2026, 4, 10, 8, 5).getTime();
    const tenMinsLater = morning + 10 * 60 * 1000;
    const twentyMinsLater = morning + 20 * 60 * 1000;
    const nextDay = new Date(2026, 4, 11, 8, 5).getTime();

    expect(shouldShowTimeDivider(undefined, morning)).toBe(true);
    expect(shouldShowTimeDivider(morning, tenMinsLater)).toBe(false);
    expect(shouldShowTimeDivider(morning, twentyMinsLater)).toBe(true);
    expect(shouldShowTimeDivider(morning, nextDay)).toBe(true);

    expect(formatSessionTimestamp(morning, morning + 60_000)).toBe('今天 08:05');
    expect(formatSessionTimestamp(morning, nextDay)).toBe('昨天 08:05');
  });

  describe('repository session helpers', () => {
    beforeEach(async () => {
      await clearAssistantMessages();
    });

    it('persists sessionId & toolSteps and deletes a single session by record ids', async () => {
      await appendAssistantMessage({
        id: 'u1',
        role: 'user',
        content: '今天吃什么',
        createdAt: 1000,
        sessionId: 's1',
      });
      await appendAssistantMessage({
        id: 'a1',
        role: 'assistant',
        content: '阿司匹林',
        createdAt: 1001,
        sessionId: 's1',
        toolSteps: [{ name: 'get_today_schedule', label: '查看今天安排', ok: true }],
      });
      await appendAssistantMessage({
        id: 'u2',
        role: 'user',
        content: '库存还剩多少',
        createdAt: 2000,
        sessionId: 's2',
      });

      const all = await listAllAssistantMessages();
      expect(all).toHaveLength(3);
      expect(all[1]!.toolSteps).toEqual([{ name: 'get_today_schedule', label: '查看今天安排', ok: true }]);

      await deleteAssistantMessagesByIds(['u1', 'a1']);
      const remaining = await listAllAssistantMessages();
      expect(remaining.map((r) => r.id)).toEqual(['u2']);
    });
  });
});
