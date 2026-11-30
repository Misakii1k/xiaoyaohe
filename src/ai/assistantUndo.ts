// 小助手本次会话的统一撤销注册表：
// 覆盖药品档案/计划、服药打卡、时段提醒、库存与常规设置，
// 既供结果卡片上的原位「撤销」按钮调用，也供口头说「撤销刚才的修改」调用。

export interface AssistantUndoEntry {
  id: string;
  label: string;
  summary: string;
  createdAt: number;
  undone: boolean;
  undo: () => Promise<string>;
}

export interface AssistantUndoResult {
  ok: boolean;
  id?: string;
  label?: string;
  message: string;
}

export const ASSISTANT_UNDO_CHANGE_EVENT = 'medbox:assistant-undo-change';

const MAX_UNDO_ENTRIES = 40;
let seq = 0;
const entries: AssistantUndoEntry[] = [];

function emitUndoChange(id: string, undone: boolean): void {
  if (typeof window === 'undefined' || typeof window.dispatchEvent !== 'function') return;
  window.dispatchEvent(new CustomEvent(ASSISTANT_UNDO_CHANGE_EVENT, { detail: { id, undone } }));
}

export function registerAssistantUndo(input: {
  label: string;
  summary: string;
  undo: () => Promise<string>;
}): string {
  const id = `undo-${Date.now()}-${++seq}`;
  entries.push({
    id,
    label: input.label,
    summary: input.summary,
    createdAt: Date.now(),
    undone: false,
    undo: input.undo,
  });
  while (entries.length > MAX_UNDO_ENTRIES) {
    entries.shift();
  }
  return id;
}

export function getAssistantUndoEntry(id: string): AssistantUndoEntry | undefined {
  return entries.find((entry) => entry.id === id);
}

export function listAssistantUndoEntries(): readonly AssistantUndoEntry[] {
  return [...entries].reverse();
}

export async function executeAssistantUndo(id: string): Promise<AssistantUndoResult> {
  const entry = entries.find((item) => item.id === id);
  if (!entry) {
    return { ok: false, message: '这条修改已过期，无法再撤销（刷新页面前的改动无法原位回退）' };
  }
  if (entry.undone) {
    return { ok: false, id: entry.id, label: entry.label, message: `「${entry.label}」已经撤销过了` };
  }
  try {
    const detail = await entry.undo();
    entry.undone = true;
    emitUndoChange(entry.id, true);
    return { ok: true, id: entry.id, label: entry.label, message: detail || `已撤销：${entry.label}` };
  } catch (error) {
    const reason = error instanceof Error ? error.message : String(error);
    return { ok: false, id: entry.id, label: entry.label, message: `撤销失败：${reason}` };
  }
}

export async function undoLatestAssistantAction(): Promise<AssistantUndoResult> {
  for (let i = entries.length - 1; i >= 0; i -= 1) {
    const entry = entries[i]!;
    if (!entry.undone) {
      return executeAssistantUndo(entry.id);
    }
  }
  return { ok: false, message: '本次对话里还没有可撤销的修改记录' };
}

export function clearAssistantUndoHistory(): void {
  entries.length = 0;
}
