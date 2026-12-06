import type { IDBPDatabase } from 'idb';
import { openMedboxDatabase as db, type MedboxDB } from '../connection';
import type { AssistantChatRecord } from '../schema';

/** 本机保留的最近聊天条数；更旧的在写入时顺手裁剪。 */
const ASSISTANT_HISTORY_LIMIT = 200;

export async function appendAssistantMessage(record: AssistantChatRecord): Promise<void> {
  const database = await db();
  await database.put('assistantMessages', record);
  await pruneAssistantMessages(database);
}

async function pruneAssistantMessages(database: IDBPDatabase<MedboxDB>): Promise<void> {
  const count = await database.count('assistantMessages');
  if (count <= ASSISTANT_HISTORY_LIMIT) return;
  let excess = count - ASSISTANT_HISTORY_LIMIT;
  let cursor = await database
    .transaction('assistantMessages', 'readwrite')
    .store.index('byCreatedAt')
    .openCursor();
  while (cursor && excess > 0) {
    await cursor.delete();
    excess -= 1;
    cursor = await cursor.continue();
  }
}

/** 按 createdAt 升序返回全部历史记录（受 200 条上限保护）。 */
export async function listAllAssistantMessages(): Promise<AssistantChatRecord[]> {
  const database = await db();
  return database.getAllFromIndex('assistantMessages', 'byCreatedAt');
}

/** 按 createdAt 升序返回最近 limit 条（旧→新），可直接顺序渲染。 */
export async function listRecentAssistantMessages(limit = 50): Promise<AssistantChatRecord[]> {
  const all = await listAllAssistantMessages();
  return all.slice(-Math.max(0, limit));
}

/** 按消息 ID 批量删除（用于删除单段历史会话）。 */
export async function deleteAssistantMessagesByIds(ids: readonly string[]): Promise<void> {
  if (ids.length === 0) return;
  const database = await db();
  const tx = database.transaction('assistantMessages', 'readwrite');
  for (const id of ids) {
    await tx.store.delete(id);
  }
  await tx.done;
}

export async function clearAssistantMessages(): Promise<void> {
  const database = await db();
  await database.clear('assistantMessages');
}
