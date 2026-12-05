// 全局小助手可以调用的应用内功能（查询 + 操作）。
// 按风险分级（read / low / high）结合用户选择的权限档位（平衡 / 谨慎 / 仅查不改）执行。
//
// 架构说明：本模块现作为公开 Barrel 门面，底层实现已按功能领域拆分至 src/ai/tools/：
// - toolTypes.ts: 共享类型、风险解析、模糊匹配防误改、历史日期快照
// - medicationTools.ts: 药品增删改查、回收站恢复、批量修改/导入与相互作用排查
// - scheduleTools.ts: 今日/历史吃药计划、按时率统计、补录/撤销打卡与时段整体提醒
// - inventoryTools.ts: 库存编辑、流水日志、撤销操作与批量扣减
// - systemTools.ts: 页面导航卡片、联网搜索、局域网同步、应用更新、全量常规设置与统一撤销

import type { AssistantTool } from './tools/toolTypes';
import {
  listMyMedications,
  listDeletedMedications,
  restoreMedication,
  addMedication,
  updateMedication,
  batchUpdateMedications,
  deleteMedication,
  checkDrugInteractionsTool,
  batchImportMedicationsTool,
} from './tools/medicationTools';
import {
  getTodayPlan,
  getDayPlan,
  getAdherenceReport,
  markMedication,
  setReminderTime,
  setReminderPeriodSettings,
} from './tools/scheduleTools';
import {
  getRestockPlanTool,
  editInventory,
  batchRestockInventoryTool,
  getInventoryLogs,
  undoInventoryOperationTool,
  batchDeductInventoryTool,
} from './tools/inventoryTools';
import {
  presentCard,
  webSearchExa,
  openPage,
  triggerLanSync,
  checkAppUpdate,
  downloadAndInstallUpdate,
  getAppSettings,
  updateAppSettings,
  undoLastAssistantActionTool,
  OPEN_PAGE_TOOL_NAME,
} from './tools/systemTools';
import { countPillsTool } from './tools/pillTools';

export type { AssistantTool };
export { OPEN_PAGE_TOOL_NAME };
export * from './tools/toolTypes';
export * from './tools/medicationTools';
export * from './tools/scheduleTools';
export * from './tools/inventoryTools';
export * from './tools/systemTools';
export * from './tools/pillTools';

export const assistantTools: readonly AssistantTool[] = [
  getTodayPlan,
  getDayPlan,
  listMyMedications,
  listDeletedMedications,
  restoreMedication,
  getAdherenceReport,
  markMedication,
  setReminderTime,
  setReminderPeriodSettings,
  webSearchExa,
  presentCard,
  openPage,
  getRestockPlanTool,
  editInventory,
  batchRestockInventoryTool,
  addMedication,
  updateMedication,
  batchUpdateMedications,
  deleteMedication,
  triggerLanSync,
  checkAppUpdate,
  downloadAndInstallUpdate,
  getAppSettings,
  updateAppSettings,
  undoLastAssistantActionTool,
  getInventoryLogs,
  undoInventoryOperationTool,
  batchDeductInventoryTool,
  checkDrugInteractionsTool,
  batchImportMedicationsTool,
  countPillsTool,
];

export function findAssistantTool(name: string): AssistantTool | undefined {
  return assistantTools.find((t) => t.name === name);
}
