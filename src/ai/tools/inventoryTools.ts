import {
  getMed,
  listLogs,
  listMeds,
  listRules,
  listScheduleRevisions,
  putMed,
  saveMedicationProfile,
  updateMedicationInventory,
  listRecentInventoryOperations,
  undoInventoryOperation,
  batchDeductInventory,
} from '../../db/local';
import { listRulesByMed } from '../../db/repositories/rulesRepo';
import { INVENTORY_SOURCE_LABEL, type LocalDate, type Medication } from '../../db/schema';
import { getMedicationExpiryLocalDate, isLocalDate } from '../../domain/medicationSchedule';
import {
  areDoseUnitsCompatible,
  describeStock,
  getPackageUnit,
  inferSuggestedPackageUnit,
  isPackageContainerUnit,
  normalizePackageUnit,
  roundStock,
  calculateBatchDeductionPreview,
  calculateRestockPlan,
} from '../../features/inventory';
import { rescheduleMedicationReminders } from '../../features/reminderScheduler';
import { resolveExpiryUpdateDecision } from '../../pages/inventory/stockInUtils';
import type { AssistantCardBlock, AssistantCardItem } from '../assistant';
import type { InventoryPackageQuantitySource, InventorySpeechItem } from '../identify';
import { registerAssistantUndo } from '../assistantUndo';
import { type AssistantTool, str, findMedByName, ambiguousMedMessage } from './toolTypes';

const INVENTORY_ACTION_VALUES = ['set', 'add', 'mark_empty'] as const;
type InventoryAction = (typeof INVENTORY_ACTION_VALUES)[number];

export const editInventory: AssistantTool = {
  name: 'edit_inventory',
  label: '修改药品库存',
  risk: 'low',
  description: '修改某种药的库存数量。支持三种操作：set=直接设为剩余多少；add=在现有基础上加多少（补货）；mark_empty=直接标记用完。支持直接传散量（quantity），也支持按盒/按瓶（packageCount + packageUnit）结合药箱已有或传入的 packageQuantity 自动换算，并可顺便记录有效期。',
  parameters: {
    type: 'object',
    properties: {
      medName: { type: 'string', description: '药名，可以是部分名字' },
      action: { type: 'string', enum: INVENTORY_ACTION_VALUES, description: 'set=设为剩余多少，add=补货加上多少，mark_empty=标记用完' },
      quantity: { type: 'number', description: 'set/add 时按最小单位（片/粒/mL）传的数量；若传了 packageCount 可省略', minimum: 0 },
      unit: { type: 'string', description: '最小记账单位（片/粒/袋/mL 等）。已有库存时必须与当前单位同类；首次建库存不传则自动沿用剂量单位或默认「片」', maxLength: 12 },
      packageCount: { type: 'number', description: '可选，按盒/按瓶录入时的包装数量（如买了 2 盒传 2），会自动乘以单包装数量换算', minimum: 0 },
      packageUnit: { type: 'string', description: '可选，包装类型，如 盒 / 瓶 / 板 / 袋 / 支', maxLength: 8 },
      packageQuantity: { type: 'number', description: '可选，单盒/单瓶标称数量（如每盒 10 片传 10）', minimum: 0 },
      lowThreshold: { type: 'number', description: '可选，低库存预警数量', minimum: 0 },
      expiryDate: { type: 'string', description: '可选，新批次有效期 YYYY-MM-DD' },
      note: { type: 'string', description: '可选的来源说明，例如「补了两盒」', maxLength: 80 },
    },
    required: ['medName', 'action'],
    additionalProperties: false,
  },
  confirm(args) {
    const action = args.action as InventoryAction;
    const name = str(args.medName);
    const qty = args.quantity;
    const pkgCount = typeof args.packageCount === 'number' && Number.isFinite(args.packageCount) ? args.packageCount : undefined;
    const pkgUnit = normalizePackageUnit(str(args.packageUnit)) || '盒';
    const unit = str(args.unit);
    if (action === 'mark_empty') return `把「${name}」的库存标记为用完（剩余设为 0）？`;
    const numStr = pkgCount && pkgCount > 0 && typeof qty !== 'number'
      ? `${pkgCount}${pkgUnit}`
      : typeof qty === 'number'
        ? `${qty}${unit}`
        : String(qty ?? '');
    if (action === 'add') return `给「${name}」补货 ${numStr}（加到现有库存上）？`;
    return `把「${name}」的库存设为 ${numStr}？`;
  },
  async run(args) {
    const name = str(args.medName);
    const action = args.action as InventoryAction;
    if (!INVENTORY_ACTION_VALUES.includes(action)) {
      return { ok: false, 提示: 'action 必须是 set / add / mark_empty' };
    }

    const rawPkgCount = typeof args.packageCount === 'number' ? args.packageCount : Number(args.packageCount);
    const pkgCount = Number.isFinite(rawPkgCount) && rawPkgCount > 0 ? roundStock(rawPkgCount) : undefined;
    const hasRawQty = args.quantity !== undefined && args.quantity !== null && args.quantity !== '';
    let directQty: number | undefined;
    if (action === 'set' || action === 'add') {
      if (hasRawQty) {
        const qty = typeof args.quantity === 'number' ? args.quantity : Number(args.quantity);
        if (!Number.isFinite(qty) || qty < 0) {
          return { ok: false, 提示: '数量必须是 ≥ 0 的数字' };
        }
        directQty = qty;
      } else if (!pkgCount) {
        return { ok: false, 提示: '数量必须是 ≥ 0 的数字（或提供 packageCount）' };
      }
    }

    const { med, matches, ambiguous } = await findMedByName(name);
    if (ambiguous) return ambiguousMedMessage(name, matches);
    if (!med) return { ok: false, 提示: `没找到叫「${name}」的药，先用 list_my_medications 看看都登记了什么药` };

    const pkgUnit = normalizePackageUnit(str(args.packageUnit))
      || (med.inventory?.packageUnit ? getPackageUnit(med.inventory) : undefined)
      || (pkgCount ? inferSuggestedPackageUnit(med.name, med.dosageText, med.inventory?.unit || med.doseUnit) : undefined);
    const argPkgQty = typeof args.packageQuantity === 'number' && Number.isFinite(args.packageQuantity) && args.packageQuantity > 0
      ? roundStock(args.packageQuantity)
      : undefined;
    const effectivePkgQty = argPkgQty ?? med.inventory?.packageQuantity;

    const unit = str(args.unit) || med.inventory?.unit || med.doseUnit || '片';
    let requestedQty: number | undefined = directQty;
    if ((action === 'set' || action === 'add') && requestedQty === undefined && pkgCount) {
      if (isPackageContainerUnit(unit)) {
        requestedQty = pkgCount;
      } else if (effectivePkgQty && effectivePkgQty > 0) {
        requestedQty = roundStock(pkgCount * effectivePkgQty);
      } else {
        return {
          ok: false,
          提示: `「${med.name}」还没有记录每${pkgUnit || '盒'}含多少${unit}，请补充每${pkgUnit || '盒'}数量，或直接调用 batch_restock_inventory(mode="review") 让用户在核对表里补填`,
        };
      }
    }

    const prevInventory = med.inventory ? structuredClone(med.inventory) : undefined;
    const note = str(args.note);
    const expectedRemaining = med.inventory?.remaining;
    const expectedUnit = med.inventory?.unit;
    const currentDetails: Omit<NonNullable<Medication['inventory']>, 'remaining' | 'unit'> = {
      packageQuantity: med.inventory?.packageQuantity,
      packageUnit: med.inventory?.packageUnit,
      lowThreshold: med.inventory?.lowThreshold,
      sourceNote: med.inventory?.sourceNote,
      lastReminderAt: med.inventory?.lastReminderAt,
    };
    const nextDetails: Omit<NonNullable<Medication['inventory']>, 'remaining' | 'unit'> = { ...currentDetails };
    let metadataChanged = false;
    if (note) {
      nextDetails.sourceNote = note.slice(0, 80);
      metadataChanged = true;
    }
    if (typeof args.packageQuantity === 'number' && Number.isFinite(args.packageQuantity) && args.packageQuantity >= 0) {
      nextDetails.packageQuantity = args.packageQuantity > 0 ? roundStock(args.packageQuantity) : undefined;
      metadataChanged = true;
    }
    if (pkgUnit && pkgUnit !== currentDetails.packageUnit) {
      nextDetails.packageUnit = pkgUnit;
      metadataChanged = true;
    }
    if (typeof args.lowThreshold === 'number' && Number.isFinite(args.lowThreshold) && args.lowThreshold >= 0) {
      nextDetails.lowThreshold = args.lowThreshold > 0 ? roundStock(args.lowThreshold) : undefined;
      metadataChanged = true;
    }
    const metadata = metadataChanged
      ? {
          expected: currentDetails,
          value: nextDetails,
        }
      : undefined;

    const autoNote = pkgCount && effectivePkgQty && !isPackageContainerUnit(unit)
      ? `AI小助手${action === 'add' ? '补货' : '设置'} ${pkgCount}${pkgUnit || '盒'}（每${pkgUnit || '盒'}${effectivePkgQty}${unit}，共 ${requestedQty ?? 0}${unit}）`
      : action === 'add'
        ? `AI小助手补货 +${requestedQty ?? 0}`
        : action === 'mark_empty'
          ? 'AI小助手标记用完'
          : `AI小助手修改库存为 ${requestedQty ?? 0}`;

    const committed = await updateMedicationInventory(
      med.id,
      action === 'add'
        ? { action, quantity: requestedQty ?? 0, unit, metadata }
        : action === 'mark_empty'
          ? { action, unit, expectedRemaining, expectedUnit, metadata }
          : { action, remaining: roundStock(requestedQty ?? 0), unit, expectedRemaining, expectedUnit, metadata },
      {
        source: 'ai',
        sourceNote: note || autoNote,
      },
    );
    let latestMed = committed.med;
    const rawExpiry = str(args.expiryDate);
    if (rawExpiry && isLocalDate(rawExpiry)) {
      const expDecision = resolveExpiryUpdateDecision({
        currentExpiry: getMedicationExpiryLocalDate(med),
        currentRemaining: prevInventory?.remaining,
        detectedExpiry: rawExpiry,
      });
      if (expDecision.defaultApply) {
        const draftMed: Medication = { ...latestMed, expiryLocalDate: rawExpiry };
        delete (draftMed as any).expiryDate;
        delete (draftMed as any).expirySourceTimestamp;
        const saved = await saveMedicationProfile(draftMed, {
          isNew: false,
          expectedProfile: latestMed,
          expectedInventory: latestMed.inventory,
        });
        latestMed = saved.med;
      }
    }
    const committedInventory = latestMed.inventory!;
    const unitDisplay = committedInventory.unit || unit || '片';
    try { await rescheduleMedicationReminders(); } catch { /* 兜底 */ }
    const medRules = await listRulesByMed(latestMed.id).catch(() => []);
    const stock = describeStock(latestMed, medRules);
    const stockTone: AssistantCardBlock['tone'] = stock.tone === 'ok' ? 'success' : stock.tone === 'muted' ? 'neutral' : 'warning';

    const prevText = prevInventory ? `${prevInventory.remaining}${prevInventory.unit || unitDisplay}` : '未设置';
    const nextText = `${committedInventory.remaining}${unitDisplay}`;
    const logId = committed.log?.id;
    const undoId = registerAssistantUndo({
      label: `修改「${latestMed.name}」库存`,
      summary: `${prevText} → ${nextText}`,
      async undo() {
        if (logId) {
          const res = await undoInventoryOperation(logId);
          if (res.ok) return res.message;
          // 绝不绕过撤回冲突校验用旧快照强写覆盖期间新增的库存变动
          throw new Error(res.message);
        }
        const current = await getMed(latestMed.id);
        if (!current) {
          throw new Error(`找不到药品「${latestMed.name}」，无法撤销`);
        }
        if (
          current.inventory?.remaining !== committedInventory.remaining
          || current.inventory?.unit !== committedInventory.unit
        ) {
          throw new Error(`撤回冲突：「${latestMed.name}」库存已被其他操作更新，请先刷新核对`);
        }
        const restoredMed = structuredClone(current);
        restoredMed.inventory = prevInventory ? structuredClone(prevInventory) : undefined;
        await putMed(restoredMed);
        try { await rescheduleMedicationReminders(); } catch { /* 兜底 */ }
        return `已将「${latestMed.name}」库存恢复为 ${prevText}`;
      },
    });

    const ui: AssistantCardBlock = {
      type: 'card',
      variant: 'inventory',
      icon: 'box',
      eyebrow: '库存已更新',
      title: latestMed.name,
      badge: nextText,
      tone: stockTone,
      body: `剩余：${prevText} → ${nextText}${note ? `\n备注：${note}` : ''}`,
      facts: [
        { label: '当前剩余', value: nextText },
        { label: '可用天数', value: stock.daysLeft != null ? `约 ${stock.daysLeft} 天` : '未设置排程' },
        { label: '操作', value: action === 'set' ? '设为' : action === 'add' ? '补货' : '标记用完' },
      ],
      undoId,
      undoLabel: '撤销修改',
    };
    return {
      ok: true,
      已更新: `「${latestMed.name}」库存：${prevText} → ${nextText}`,
      药名: latestMed.name,
      剩余: committedInventory.remaining,
      单位: unitDisplay,
      undoId,
      ui,
    };
  },
};

export const getInventoryLogs: AssistantTool = {
  name: 'get_inventory_logs',
  label: '查看库存修改记录',
  risk: 'read',
  description: '查询药物库存修改历史与近 3 天的所有历史操作记录，带明确的操作来源标记（AI小助手、手动修改、服药扣减、分药向导、批量扣减、撤回操作）。',
  parameters: {
    type: 'object',
    properties: {
      medName: { type: 'string', description: '可选，按药名筛选' },
      days: { type: 'integer', minimum: 1, maximum: 30, description: '查询最近几天，默认 3 天' },
    },
    additionalProperties: false,
  },
  async run(args) {
    const days = Math.min(30, Math.max(1, Number(args.days) || 3));
    const name = str(args.medName);
    let logs = await listRecentInventoryOperations(days);
    if (name) {
      logs = logs.filter((l) => l.medName.toLocaleLowerCase('zh-CN').includes(name.toLocaleLowerCase('zh-CN')));
    }
    const items: AssistantCardItem[] = logs.slice(0, 8).map((l) => {
      const sourceLabel = INVENTORY_SOURCE_LABEL[l.source] || l.source;
      const deltaStr = l.delta > 0 ? `+${l.delta}` : `${l.delta}`;
      const timeStr = new Date(l.timestamp).toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' });
      const dateStr = new Date(l.timestamp).toLocaleDateString('zh-CN', { month: 'numeric', day: 'numeric' });
      return {
        title: `${l.medName} ${deltaStr}${l.unit || ''}`,
        subtitle: `${dateStr} ${timeStr} · ${sourceLabel}${l.sourceNote ? ` · ${l.sourceNote}` : ''}`,
        meta: `剩余 ${l.newRemaining}${l.unit || ''}`,
        status: l.canUndo ? 'success' : 'muted',
        statusLabel: l.canUndo ? '可撤回' : undefined,
        icon: 'box',
      };
    });
    const ui: AssistantCardBlock = {
      type: 'card',
      variant: 'inventory',
      icon: 'box',
      eyebrow: `库存修改记录 · 近 ${days} 天`,
      title: name ? `「${name}」的库存操作记录` : '最近的库存操作记录',
      badge: `${logs.length} 条记录`,
      tone: 'neutral',
      body: logs.length > 0
        ? `列出了近 ${days} 天的操作历史。最近一次由本端记录的操作支持撤回。`
        : `近 ${days} 天内没有找到库存修改记录。`,
      items,
      facts: [
        { label: '记录数', value: `${logs.length} 条` },
        { label: '查询天数', value: `${days} 天` },
      ],
    };
    return {
      ok: true,
      记录数: logs.length,
      记录列表: logs.map((l) => ({
        药名: l.medName,
        变动: l.delta,
        之前剩余: l.previousRemaining,
        之后剩余: l.newRemaining,
        单位: l.unit,
        来源: INVENTORY_SOURCE_LABEL[l.source] || l.source,
        时间: new Date(l.timestamp).toLocaleString('zh-CN'),
        可撤回: l.canUndo ?? false,
      })),
      ui,
    };
  },
};

export const undoInventoryOperationTool: AssistantTool = {
  name: 'undo_inventory_operation',
  label: '撤回库存修改操作',
  risk: 'low',
  description: '撤回某种药品最近一次或指定的库存修改操作，把库存还原为修改前的数量。',
  parameters: {
    type: 'object',
    properties: {
      medName: { type: 'string', description: '药名，可撤回该药最近一次修改' },
      logId: { type: 'string', description: '修改日志 ID，可选' },
    },
    additionalProperties: false,
  },
  confirm(args) {
    const name = str(args.medName);
    return `确定要撤回${name ? `「${name}」` : ''}最近一次的库存修改操作吗？库存将恢复至修改前的状态。`;
  },
  async run(args) {
    let logId = str(args.logId);
    const name = str(args.medName);
    if (!logId) {
      const logs = await listRecentInventoryOperations(30);
      const target = name
        ? logs.find((l) => l.canUndo && l.medName.toLocaleLowerCase('zh-CN').includes(name.toLocaleLowerCase('zh-CN')))
        : logs.find((l) => l.canUndo);
      if (!target) {
        return { ok: false, 提示: name ? `没找到「${name}」可撤回的库存修改日志` : '暂无可撤回的库存修改日志' };
      }
      logId = target.id;
    }
    const res = await undoInventoryOperation(logId);
    if (!res.ok) return { ok: false, 提示: res.message };
    const ui: AssistantCardBlock = {
      type: 'card',
      variant: 'inventory',
      icon: 'box',
      eyebrow: '撤回成功',
      title: res.log?.medName || '库存已恢复',
      tone: 'success',
      body: res.message,
    };
    return { ok: true, 结果: res.message, ui };
  },
};

export const batchDeductInventoryTool: AssistantTool = {
  name: 'batch_deduct_inventory',
  label: '一次性预扣/批量扣减库存',
  risk: 'high',
  description: '批量/一次性扣除指定天数（如 7 天/一周）的药物库存。属于高风险操作，执行前必弹窗确认，执行后展示完整变动对比。',
  parameters: {
    type: 'object',
    properties: {
      days: { type: 'integer', minimum: 1, maximum: 60, description: '预扣天数，例如 7 表示扣除一周库存' },
      medName: { type: 'string', description: '可选，只扣除特定某种药的库存' },
    },
    required: ['days'],
    additionalProperties: false,
  },
  confirm(args) {
    const days = Math.max(1, Number(args.days) || 7);
    const name = str(args.medName);
    return `准备一次性扣除 ${name ? `「${name}」` : '所有药品'} ${days} 天的库存。将在执行前生成完整变动对比，确认继续吗？`;
  },
  async run(args) {
    const days = Math.max(1, Number(args.days) || 7);
    const name = str(args.medName);
    const [meds, rules, revisions, logs] = await Promise.all([
      listMeds(),
      listRules(),
      listScheduleRevisions(),
      listLogs(),
    ]);
    let targetMeds = meds.filter((m) => m.inventory && !m.deleted);
    if (name) {
      targetMeds = targetMeds.filter((m) => m.name.toLocaleLowerCase('zh-CN').includes(name.toLocaleLowerCase('zh-CN')));
    }
    if (targetMeds.length === 0) {
      return { ok: false, 提示: name ? `没找到带库存且匹配「${name}」的药品` : '当前没有已设置库存的药品' };
    }

    const preview = calculateBatchDeductionPreview(targetMeds, rules, days, {
      revisions: revisions.length > 0 ? revisions : undefined,
      logs,
    });
    const deductItems = preview.items
      .filter((i) => i.deductQuantity > 0)
      .map((i) => ({
        medId: i.medId,
        quantity: i.deductQuantity,
        ...(i.occurrences?.length ? { preDeductOccurrences: i.occurrences } : {}),
      }));

    if (deductItems.length === 0) {
      return { ok: false, 提示: '选中的药品日均用量均为 0，无需扣减' };
    }

    const res = await batchDeductInventory(deductItems, 'batch', `一次性扣除 ${days} 天库存`);

    const items: AssistantCardItem[] = res.items.map((item) => ({
      title: item.medName,
      subtitle: `前剩余 ${item.previous}${item.unit} ➔ 实际扣除 ${item.deducted}${item.unit}`,
      meta: `实际剩余 ${item.remaining}${item.unit}`,
      status: item.remaining <= 0 ? 'warning' : 'success',
      statusLabel: item.remaining <= 0 ? '已用完' : '已提交',
      icon: 'box',
    }));

    const ui: AssistantCardBlock = {
      type: 'card',
      variant: 'inventory',
      icon: 'box',
      eyebrow: `批量扣减对比预览 (${days} 天用量)`,
      title: `已批量扣除 ${days} 天库存`,
      tone: 'success',
      body: `本次处理了 ${res.items.length} 种药品的库存扣减。右侧展示实际提交结果。`,
      items,
      facts: [
        { label: '扣除天数', value: `${days} 天` },
        { label: '处理药品数', value: `${res.items.length} 种` },
      ],
    };

    return {
      ok: true,
      扣除天数: days,
      对比明细: res.items.map((item) => ({
        药名: item.medName,
        扣除前剩余: `${item.previous}${item.unit}`,
        本次实际扣除: `${item.deducted}${item.unit}`,
        扣除后实际剩余: `${item.remaining}${item.unit}`,
        状态变化: item.remaining <= 0 ? '变为用完' : '已提交',
      })),
      ui,
    };
  },
};

function formatRestockQty(value: number): string {
  return Number.isInteger(value) ? String(value) : String(roundStock(value));
}

export const getRestockPlanTool: AssistantTool = {
  name: 'get_restock_plan',
  label: '核算需购清单',
  risk: 'read',
  description: '根据当前库存剩余量、每日用药消耗、低库存预警线、单盒数量和过期日期，直接核算「应该买哪些药、还够吃几天、建议买多少（含盒数换算）」，同时标出已过期/30天内临期需更换的药，以及未录库存或无排程无法自动核算的药。回答「该买哪些药」「快吃完了哪些」「出差/备药 N 天买多少」时直接调用本工具，不弹冗余库存卡。',
  parameters: {
    type: 'object',
    properties: {
      days: {
        type: 'integer',
        minimum: 1,
        maximum: 365,
        description: '可选，要备够多少天的药。不传时默认筛选剩余 ≤ 7 天/低预警/已用完/临期过期，并按补足 30 天用量计算建议购买量；用户明确提到具体天数（如两周=14、出差10天=10、一个月=30）时传入该天数。',
      },
      medName: {
        type: 'string',
        description: '可选，只核算某一种药是否需要购买。',
      },
    },
    additionalProperties: false,
  },
  async run(args) {
    const rawDays = args.days;
    const parsedDays = rawDays !== undefined && rawDays !== null ? Number(rawDays) : Number.NaN;
    const hasExplicitDays = Number.isFinite(parsedDays) && parsedDays >= 1;
    const targetDays = hasExplicitDays ? Math.min(365, Math.max(1, Math.round(parsedDays))) : 30;
    const name = str(args.medName);

    const [allMeds, rules] = await Promise.all([listMeds(), listRules()]);
    let targetMeds = allMeds.filter((m) => !m.deleted);
    if (name) {
      const needle = name.toLocaleLowerCase('zh-CN');
      targetMeds = targetMeds.filter((m) => m.name.toLocaleLowerCase('zh-CN').includes(needle));
      if (targetMeds.length === 0) {
        return { ok: false, 提示: `药箱里没找到叫「${name}」的药` };
      }
    }
    if (targetMeds.length === 0) {
      return { ok: true, 需购买数量: 0, 提示: '药箱里还没有登记任何药品。' };
    }

    const plan = calculateRestockPlan(targetMeds, rules, {
      targetDays,
      includeShortfallForTargetDays: hasExplicitDays,
    });

    return {
      ok: true,
      核算日期: plan.today,
      目标备药天数: `${plan.targetDays} 天`,
      判定口径: hasExplicitDays
        ? `按备足 ${plan.targetDays} 天用量核算（同时包含已过期、${plan.expiringDays} 天内临期与低于预警线的药品）`
        : `剩余 ≤ ${plan.alertDays} 天、低于预警线、已用完、已过期或 ${plan.expiringDays} 天内临期的药品纳入需购清单，默认按补足 ${plan.targetDays} 天用量计算建议购买量`,
      需购买数量: plan.needToBuy.length,
      需要购买的药品: plan.needToBuy.map((item) => ({
        药名: item.medName,
        规格: item.dosageText,
        原因: item.reasons.join('；'),
        当前剩余: item.remaining != null ? `${formatRestockQty(item.remaining)}${item.unit}` : '未录入库存',
        日均消耗: item.dailyConsumption > 0
          ? `${formatRestockQty(item.dailyConsumption)}${item.unit}/天${item.doseEstimated ? '（按用量文本推算）' : ''}`
          : '无固定日耗（按需/未设提醒）',
        大约还够吃: item.daysLeft != null ? `${item.daysLeft} 天` : undefined,
        建议补充量: item.recommendedQuantity != null
          ? `${formatRestockQty(item.recommendedQuantity)}${item.unit}`
          : '按需补购',
        建议购买盒数: item.recommendedPackages != null && item.packageQuantity != null
          ? `${item.recommendedPackages} ${item.packageUnit || '盒'}（每${item.packageUnit || '盒'} ${formatRestockQty(item.packageQuantity)}${item.unit}，共 ${formatRestockQty(item.recommendedPackageTotal ?? item.recommendedPackages * item.packageQuantity)}${item.unit}）`
          : undefined,
        过期日: item.expiryDate,
        备注: item.notes,
      })),
      暂不需要买的药品: plan.sufficient.map((item) => ({
        药名: item.medName,
        当前剩余: `${formatRestockQty(item.remaining)}${item.unit}`,
        日均消耗: `${formatRestockQty(item.dailyConsumption)}${item.unit}/天`,
        大约还够吃: `${item.daysLeft} 天`,
      })),
      无法自动核算的药品: plan.uncalculated.map((item) => ({
        药名: item.medName,
        当前剩余: item.remaining != null ? `${formatRestockQty(item.remaining)}${item.unit}` : '未录入库存',
        原因: item.reason,
      })),
    };
  },
};

interface BatchRestockInputItem {
  name: string;
  action?: 'add' | 'set';
  entryMode?: 'package' | 'unit';
  quantity?: number;
  unit?: string;
  packageCount?: number;
  packageUnit?: string;
  packageQuantity?: number;
  packageQuantitySource?: InventoryPackageQuantitySource;
  expiryDate?: string;
  dosageText?: string;
  note?: string;
}

/** 批量智能入库工具：支持按盒/瓶自动换算、智能分流（全部明确则直接入库+一键撤销；含新药或缺失/估算单盒规格时推送库存核对表卡片）。 */
export const batchRestockInventoryTool: AssistantTool = {
  name: 'batch_restock_inventory',
  label: '批量入库或生成核对表',
  risk(args) {
    return args.mode === 'review' ? 'read' : 'high';
  },
  description:
    '把用户发来的购药单、多张药盒照片或购药文字里的多种药品一次性入库（支持按盒/按瓶自动换算）。' +
    '智能分流：当所有药都已在药箱里明确匹配且单盒规格明确时传 mode="commit"（默认）直接批量入库并生成一键撤销；' +
    '当包含药箱未登记的新药、缺少单盒数量或仅靠常见包装估算需要用户核对时，传 mode="review" 直接生成带「打开库存核对表细调」按钮的卡片（即使传了 commit，若检测到缺规格或新药也会自动安全分流到核对表而不盲写）。',
  parameters: {
    type: 'object',
    properties: {
      mode: {
        type: 'string',
        enum: ['commit', 'review'],
        description: 'commit=全部明确时确认后直接批量入库；review=生成可一键跳转的库存核对表卡片（有新药或缺失/需核对单盒规格时选此项）',
      },
      items: {
        type: 'array',
        minItems: 1,
        maxItems: 30,
        description: '待入库的药品列表',
        items: {
          type: 'object',
          properties: {
            name: { type: 'string', description: '药名' },
            action: { type: 'string', enum: ['add', 'set'], description: 'add=入库累加（默认），set=盘点直接设为剩余量' },
            entryMode: { type: 'string', enum: ['package', 'unit'], description: 'package=按盒/瓶，unit=按片/粒/mL散量' },
            quantity: { type: 'number', minimum: 0, description: '散量数量（片/粒/mL）' },
            unit: { type: 'string', maxLength: 12, description: '最小单位，如 片/粒/袋/mL' },
            packageCount: { type: 'number', minimum: 0, description: '盒/瓶数（如购药单数量2传2）' },
            packageUnit: { type: 'string', maxLength: 8, description: '包装类型，如 盒/瓶/板/袋/支' },
            packageQuantity: { type: 'number', minimum: 0, description: '每盒/每瓶包含的数量' },
            packageQuantitySource: {
              type: 'string',
              enum: ['receipt', 'catalog', 'estimated', 'unknown'],
              description: '单包装数量来源：receipt=单据/药盒明写，catalog=药箱已有，estimated=AI估算参考，unknown=未知',
            },
            expiryDate: { type: 'string', description: '可选，有效期 YYYY-MM-DD' },
            dosageText: { type: 'string', description: '可选，规格（新药建档参考）' },
            note: { type: 'string', maxLength: 100, description: '识别依据或来源说明' },
          },
          required: ['name'],
          additionalProperties: false,
        },
      },
    },
    required: ['items'],
    additionalProperties: false,
  },
  confirm(args) {
    const rawItems = Array.isArray(args.items) ? (args.items as BatchRestockInputItem[]) : [];
    const lines = rawItems.slice(0, 8).map((item) => {
      const actionLabel = item.action === 'set' ? '设为' : '+';
      if (item.entryMode === 'package' || (typeof item.packageCount === 'number' && item.packageCount > 0)) {
        const pkgUnit = normalizePackageUnit(item.packageUnit) || '盒';
        const pkgCount = item.packageCount ?? item.quantity ?? 0;
        const extra = item.packageQuantity && item.packageQuantity > 0
          ? `（约 ${roundStock(pkgCount * item.packageQuantity)}${item.unit || '片'}）`
          : '';
        return `• ${item.name}：${actionLabel}${pkgCount}${pkgUnit}${extra}`;
      }
      return `• ${item.name}：${actionLabel}${item.quantity ?? 0}${item.unit || '片'}`;
    });
    const more = rawItems.length > 8 ? `\n…共 ${rawItems.length} 种药品` : '';
    return `准备批量入库 ${rawItems.length} 种药品：\n\n${lines.join('\n')}${more}\n\n确认执行吗？`;
  },
  async run(args) {
    const rawItems = Array.isArray(args.items) ? (args.items as BatchRestockInputItem[]) : [];
    if (rawItems.length === 0) {
      return { ok: false, 提示: '请提供至少一条待入库的药品记录' };
    }

    const requestedMode = args.mode === 'review' ? 'review' : 'commit';
    const reviewItems: InventorySpeechItem[] = [];
    const readyPlan: Array<{
      med: Medication;
      action: 'add' | 'set';
      quantity: number;
      unit: string;
      packageUnit?: string;
      packageQuantity?: number;
      expiryDate?: LocalDate;
      sourceNote: string;
    }> = [];
    const reviewReasons: string[] = [];

    for (const raw of rawItems) {
      const name = str(raw?.name);
      if (!name) continue;
      const action: 'add' | 'set' = raw.action === 'set' ? 'set' : 'add';
      const match = await findMedByName(name);
      const med = match.med;

      const rawPkgCount = typeof raw.packageCount === 'number' && Number.isFinite(raw.packageCount) && raw.packageCount > 0
        ? roundStock(raw.packageCount)
        : undefined;
      const isPkgMode = raw.entryMode === 'package' || Boolean(rawPkgCount);
      const targetUnit = med?.inventory?.unit?.trim() || med?.doseUnit?.trim() || '';
      const rawUnit = str(raw.unit);
      const unit = (!rawUnit || (isPkgMode && isPackageContainerUnit(rawUnit)))
        ? (targetUnit || '片')
        : rawUnit;
      const pkgUnit = normalizePackageUnit(str(raw.packageUnit))
        || (med?.inventory?.packageUnit ? getPackageUnit(med.inventory) : undefined)
        || inferSuggestedPackageUnit(med?.name || name, med?.dosageText || str(raw.dosageText), unit);

      const rawPkgQty = typeof raw.packageQuantity === 'number' && Number.isFinite(raw.packageQuantity) && raw.packageQuantity > 0
        ? roundStock(raw.packageQuantity)
        : undefined;
      const rawSource = raw.packageQuantitySource;
      const catalogPkgQty = med?.inventory?.packageQuantity;
      const receiptExplicit = rawSource === 'receipt' && Boolean(rawPkgQty);
      const effectivePkgQty = receiptExplicit ? rawPkgQty : (catalogPkgQty ?? rawPkgQty);
      const effectiveSource: InventoryPackageQuantitySource = receiptExplicit
        ? 'receipt'
        : catalogPkgQty
          ? 'catalog'
          : rawPkgQty
            ? (rawSource || 'estimated')
            : 'unknown';

      const expiryRaw = str(raw.expiryDate);
      const expiryDate = expiryRaw && isLocalDate(expiryRaw) ? expiryRaw : undefined;
      const isContainerUnit = isPackageContainerUnit(unit);

      const computedQty = isPkgMode
        ? (rawPkgCount
          ? (isContainerUnit ? rawPkgCount : (effectivePkgQty ? roundStock(rawPkgCount * effectivePkgQty) : 0))
          : (typeof raw.quantity === 'number' && Number.isFinite(raw.quantity) && raw.quantity > 0 ? roundStock(raw.quantity) : 0))
        : (typeof raw.quantity === 'number' && Number.isFinite(raw.quantity) && raw.quantity >= 0 ? roundStock(raw.quantity) : 0);

      const speechItem: InventorySpeechItem = {
        name: med?.name || name,
        matchedMedId: med?.id,
        action,
        entryMode: isPkgMode ? 'package' : 'unit',
        ...(rawPkgCount ? { packageCount: rawPkgCount } : {}),
        ...(isPkgMode ? { packageUnit: pkgUnit, packageQuantitySource: effectiveSource } : {}),
        ...(expiryDate ? { expiryDate } : {}),
        ...(str(raw.dosageText) ? { dosageText: str(raw.dosageText) } : {}),
        confidence: med ? 0.92 : 0.78,
        inventory: {
          remaining: computedQty,
          unit,
          ...(effectivePkgQty ? { packageQuantity: effectivePkgQty } : {}),
          ...(isPkgMode ? { packageUnit: pkgUnit } : {}),
          ...(str(raw.note) ? { sourceNote: str(raw.note) } : {}),
        },
        evidence: {
          ocrNames: [],
          rawText: str(raw.note) || `${name}${rawPkgCount ? ` ${rawPkgCount}${pkgUnit}` : ` ${computedQty}${unit}`}`,
        },
      };
      reviewItems.push(speechItem);

      if (match.ambiguous) {
        reviewReasons.push(`「${name}」匹配到多种相近药品`);
        continue;
      }
      if (!med) {
        reviewReasons.push(`「${name}」尚未在药箱登记（新药）`);
        continue;
      }
      if (med.inventory?.unit && !areDoseUnitsCompatible(med.inventory.unit, unit)) {
        reviewReasons.push(`「${med.name}」单位（${unit}）与药箱记录（${med.inventory.unit}）不一致`);
        continue;
      }
      if (isPkgMode && !isContainerUnit && (effectiveSource === 'estimated' || effectiveSource === 'unknown' || !effectivePkgQty)) {
        reviewReasons.push(`「${med.name}」需要确认每${pkgUnit}含多少${unit}`);
        continue;
      }
      if (action === 'add' && computedQty <= 0) {
        reviewReasons.push(`「${med.name}」入库数量为 0`);
        continue;
      }
      const pkgText = isPkgMode && rawPkgCount && effectivePkgQty && !isContainerUnit
        ? `（${formatRestockQty(rawPkgCount)}${pkgUnit} × ${formatRestockQty(effectivePkgQty)}${unit}）`
        : '';
      readyPlan.push({
        med,
        action,
        quantity: computedQty,
        unit,
        packageUnit: isPkgMode ? pkgUnit : undefined,
        packageQuantity: effectivePkgQty,
        expiryDate,
        sourceNote: str(raw.note) || `AI批量入库 ${action === 'add' ? '+' : '='}${formatRestockQty(computedQty)}${unit}${pkgText}`,
      });
    }

    if (reviewItems.length === 0) {
      return { ok: false, 提示: '没有有效的药品入库条目' };
    }

    // 智能分流：若请求 review 或存在新药/缺失规格/需确认规格，推送核对表卡片供一键细调
    if (requestedMode === 'review' || reviewReasons.length > 0 || readyPlan.length !== reviewItems.length) {
      const cardItems: AssistantCardItem[] = reviewItems.map((item) => {
        const pkgDesc = item.entryMode === 'package' && item.packageCount
          ? `${formatRestockQty(item.packageCount)}${item.packageUnit || '盒'}${item.inventory.packageQuantity ? `（约 ${formatRestockQty(item.inventory.remaining)}${item.inventory.unit}）` : '（待补单盒量）'}`
          : `${formatRestockQty(item.inventory.remaining)}${item.inventory.unit}`;
        const needsCheck = !item.matchedMedId || (item.entryMode === 'package' && item.packageQuantitySource !== 'catalog' && item.packageQuantitySource !== 'receipt');
        return {
          title: item.name,
          subtitle: item.evidence?.rawText,
          meta: `${item.action === 'add' ? '入库 ' : '设为 '}${pkgDesc}`,
          status: needsCheck ? 'warning' : 'success',
          statusLabel: !item.matchedMedId ? '新药待建档' : needsCheck ? '需核对规格' : '已匹配',
          icon: 'box',
        };
      });
      const ui: AssistantCardBlock = {
        type: 'card',
        variant: 'inventory',
        icon: 'box',
        eyebrow: '待核对入库清单',
        title: `识别到 ${reviewItems.length} 种药品待核对`,
        badge: '待确认',
        tone: 'warning',
        body: reviewReasons.length > 0
          ? `以下项建议核对后再入库：${reviewReasons.slice(0, 4).join('；')}。点击下方按钮可直接带入库存核对表细调。`
          : '已整理好识别清单，点击下方按钮进入库存核对表确认后即可保存。',
        items: cardItems,
        inventoryReviewItems: reviewItems,
        inventoryReviewLabel: '打开库存核对表细调',
      };
      return {
        ok: true,
        模式: 'review',
        已整理条数: reviewItems.length,
        需核对原因: reviewReasons,
        ui,
      };
    }

    // 全部清晰匹配且规格明确：逐条入库并注册整批一键撤销
    const committedEntries: Array<{
      medId: string;
      medName: string;
      prevInventory: Medication['inventory'];
      prevExpiry?: LocalDate;
      logId?: string;
      prevText: string;
      nextText: string;
      action: 'add' | 'set';
    }> = [];

    for (const planItem of readyPlan) {
      const prevInventory = planItem.med.inventory ? structuredClone(planItem.med.inventory) : undefined;
      const prevExpiry = getMedicationExpiryLocalDate(planItem.med);
      const expectedRemaining = planItem.med.inventory?.remaining;
      const expectedUnit = planItem.med.inventory?.unit;
      const currentDetails: Omit<NonNullable<Medication['inventory']>, 'remaining' | 'unit'> = {
        packageQuantity: planItem.med.inventory?.packageQuantity,
        packageUnit: planItem.med.inventory?.packageUnit,
        lowThreshold: planItem.med.inventory?.lowThreshold,
        sourceNote: planItem.med.inventory?.sourceNote,
        lastReminderAt: planItem.med.inventory?.lastReminderAt,
      };
      const nextDetails: Omit<NonNullable<Medication['inventory']>, 'remaining' | 'unit'> = { ...currentDetails };
      let metadataChanged = false;
      if (planItem.packageUnit && planItem.packageUnit !== currentDetails.packageUnit) {
        nextDetails.packageUnit = planItem.packageUnit;
        metadataChanged = true;
      }
      if (planItem.packageQuantity && planItem.packageQuantity !== currentDetails.packageQuantity) {
        nextDetails.packageQuantity = planItem.packageQuantity;
        metadataChanged = true;
      }
      const metadata = metadataChanged ? { expected: currentDetails, value: nextDetails } : undefined;
      const committed = await updateMedicationInventory(
        planItem.med.id,
        planItem.action === 'add'
          ? { action: 'add', quantity: planItem.quantity, unit: planItem.unit, metadata }
          : { action: 'set', remaining: planItem.quantity, unit: planItem.unit, expectedRemaining, expectedUnit, metadata },
        { source: 'ai', sourceNote: planItem.sourceNote },
      );
      let latestMed = committed.med;
      if (planItem.expiryDate) {
        const expDecision = resolveExpiryUpdateDecision({
          currentExpiry: prevExpiry,
          currentRemaining: prevInventory?.remaining,
          detectedExpiry: planItem.expiryDate,
        });
        if (expDecision.defaultApply) {
          const draftMed: Medication = { ...latestMed, expiryLocalDate: planItem.expiryDate };
          delete (draftMed as any).expiryDate;
          delete (draftMed as any).expirySourceTimestamp;
          const saved = await saveMedicationProfile(draftMed, {
            isNew: false,
            expectedProfile: latestMed,
            expectedInventory: latestMed.inventory,
          });
          latestMed = saved.med;
        }
      }
      const unitDisplay = latestMed.inventory?.unit || planItem.unit;
      committedEntries.push({
        medId: latestMed.id,
        medName: latestMed.name,
        prevInventory,
        prevExpiry,
        logId: committed.log?.id,
        prevText: prevInventory ? `${formatRestockQty(prevInventory.remaining)}${prevInventory.unit || unitDisplay}` : '未设置',
        nextText: `${formatRestockQty(latestMed.inventory!.remaining)}${unitDisplay}`,
        action: planItem.action,
      });
    }

    try { await rescheduleMedicationReminders(); } catch { /* 兜底 */ }

    const undoId = registerAssistantUndo({
      label: `批量入库 ${committedEntries.length} 种药品`,
      summary: committedEntries.map((e) => `${e.medName} ${e.prevText} → ${e.nextText}`).join('；'),
      async undo() {
        let restored = 0;
        const skippedConflicts: string[] = [];
        for (const entry of [...committedEntries].reverse()) {
          if (entry.logId) {
            const res = await undoInventoryOperation(entry.logId);
            if (res.ok) {
              restored += 1;
            } else {
              skippedConflicts.push(`${entry.medName}（${res.message}）`);
            }
          } else {
            skippedConflicts.push(`${entry.medName}（缺少可撤回流水记录）`);
          }
        }
        try { await rescheduleMedicationReminders(); } catch { /* 兜底 */ }
        if (restored === 0 && skippedConflicts.length > 0) {
          throw new Error(`未能撤回：${skippedConflicts.join('；')}`);
        }
        if (skippedConflicts.length > 0) {
          return `已撤回 ${restored} 种药品入库；以下因后续有新库存变动未强行覆盖：${skippedConflicts.join('；')}`;
        }
        return `已撤回本批 ${restored} 种药品的入库记录`;
      },
    });

    const ui: AssistantCardBlock = {
      type: 'card',
      variant: 'inventory',
      icon: 'box',
      eyebrow: '批量入库完成',
      title: `已更新 ${committedEntries.length} 种药品库存`,
      badge: `共 ${committedEntries.length} 种`,
      tone: 'success',
      items: committedEntries.map((entry) => ({
        title: entry.medName,
        subtitle: `${entry.action === 'add' ? '补货' : '盘点'}：${entry.prevText} → ${entry.nextText}`,
        meta: `当前剩余 ${entry.nextText}`,
        status: 'success',
        statusLabel: '已入库',
        icon: 'box',
      })),
      undoId,
      undoLabel: '撤销本批入库',
    };

    return {
      ok: true,
      模式: 'commit',
      已入库数量: committedEntries.length,
      明细: committedEntries.map((e) => ({ 药名: e.medName, 变化: `${e.prevText} → ${e.nextText}` })),
      undoId,
      ui,
    };
  },
};

export const inventoryTools: readonly AssistantTool[] = [
  getRestockPlanTool,
  editInventory,
  batchRestockInventoryTool,
  getInventoryLogs,
  undoInventoryOperationTool,
  batchDeductInventoryTool,
];
