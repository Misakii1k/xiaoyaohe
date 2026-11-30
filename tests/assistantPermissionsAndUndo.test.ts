// @vitest-environment happy-dom
import { beforeEach, describe, expect, it, vi } from 'vitest';
import {
  evaluateToolPermission,
  getAssistantPermissionMode,
  onAssistantPermissionModeChange,
  setAssistantPermissionMode,
} from '../src/ai/assistantPermissions';
import {
  clearAssistantUndoHistory,
  executeAssistantUndo,
  getAssistantUndoEntry,
  registerAssistantUndo,
  undoLatestAssistantAction,
} from '../src/ai/assistantUndo';
import { findAssistantTool, resolveToolRisk, resolveLocalDateArg } from '../src/ai/assistantTools';
import { getSettingDescriptor, getSettingRisk, listAdjustableSettings } from '../src/features/appSettings';
import { toLocalDate, addLocalDays } from '../src/domain/medicationSchedule';

describe('assistant permission modes & risk grading', () => {
  beforeEach(() => {
    localStorage.clear();
    clearAssistantUndoHistory();
  });

  it('defaults to balanced mode and notifies subscribers on mode changes', () => {
    expect(getAssistantPermissionMode()).toBe('balanced');
    const seen: string[] = [];
    const unsub = onAssistantPermissionModeChange((m) => seen.push(m));
    setAssistantPermissionMode('strict');
    setAssistantPermissionMode('readonly');
    setAssistantPermissionMode('balanced');
    unsub();
    expect(seen).toEqual(['strict', 'readonly', 'balanced']);
    expect(getAssistantPermissionMode()).toBe('balanced');
  });

  it('enforces read/low/high policy across all three permission tiers', () => {
    expect(evaluateToolPermission('read', 'balanced')).toBe('allow');
    expect(evaluateToolPermission('low', 'balanced')).toBe('allow');
    expect(evaluateToolPermission('high', 'balanced')).toBe('confirm');

    expect(evaluateToolPermission('read', 'strict')).toBe('allow');
    expect(evaluateToolPermission('low', 'strict')).toBe('confirm');
    expect(evaluateToolPermission('high', 'strict')).toBe('confirm');

    expect(evaluateToolPermission('read', 'readonly')).toBe('allow');
    expect(evaluateToolPermission('low', 'readonly')).toBe('deny');
    expect(evaluateToolPermission('high', 'readonly')).toBe('deny');
  });

  it('classifies dangerous settings and destructive tools as high risk', () => {
    const updateSettings = findAssistantTool('update_app_settings')!;
    expect(resolveToolRisk(updateSettings, { settings: [{ key: 'themePreference', value: 'dark' }] })).toBe('low');
    expect(resolveToolRisk(updateSettings, { settings: [{ key: 'alarmRingtone', value: 'system' }] })).toBe('low');
    expect(resolveToolRisk(updateSettings, { settings: [{ key: 'alarmScanVerifyEnabled', value: true }] })).toBe('low');
    expect(resolveToolRisk(updateSettings, { settings: [{ key: 'alarmScanVerifyEnabled', value: false }] })).toBe('high');
    expect(resolveToolRisk(updateSettings, { settings: [{ key: 'lanAllowRemoteOverwrite', value: true }] })).toBe('high');

    const periodTool = findAssistantTool('set_reminder_period_settings')!;
    expect(resolveToolRisk(periodTool, { slot: 'morning', time: '08:30' })).toBe('low');
    expect(resolveToolRisk(periodTool, { action: 'delete_custom', slot: 'custom_1' })).toBe('high');

    expect(resolveToolRisk(findAssistantTool('delete_medication')!, { medName: 'A' })).toBe('high');
    expect(resolveToolRisk(findAssistantTool('batch_update_medications')!, { patch: {} })).toBe('high');
    expect(resolveToolRisk(findAssistantTool('batch_deduct_inventory')!, { days: 7 })).toBe('high');
    expect(resolveToolRisk(findAssistantTool('restore_medication')!, { medName: 'A' })).toBe('low');
  });

  it('exposes expanded native-first settings whitelist while excluding security redlines', () => {
    const keys = listAdjustableSettings().map((s) => s.key);
    expect(keys).toContain('themePreference');
    expect(keys).toContain('careModeEnabled');
    expect(keys).toContain('alarmRingtone');
    expect(keys).toContain('alarmSlideUnlockEnabled');
    expect(keys).toContain('alarmScanVerifyEnabled');
    expect(keys).toContain('sortTtsEnabled');
    expect(keys).toContain('sortTtsRate');
    expect(keys).toContain('userProfileName');
    expect(keys).toContain('userAvatarId');

    expect(getSettingDescriptor('apiKey')).toBeUndefined();
    expect(getSettingDescriptor('llmProviders')).toBeUndefined();
    expect(getSettingDescriptor('aiConsent')).toBeUndefined();

    const scanDesc = getSettingDescriptor('alarmScanVerifyEnabled')!;
    expect(getSettingRisk(scanDesc, true)).toBe('low');
    expect(getSettingRisk(scanDesc, false)).toBe('high');
  });
});

describe('unified assistant undo registry', () => {
  beforeEach(() => {
    clearAssistantUndoHistory();
  });

  it('executes registered undo once and blocks duplicate replay', async () => {
    const spy = vi.fn(async () => '已恢复原值');
    const id = registerAssistantUndo({ label: '改主题', summary: '浅色 → 深色', undo: spy });
    expect(getAssistantUndoEntry(id)?.undone).toBe(false);

    const first = await executeAssistantUndo(id);
    expect(first.ok).toBe(true);
    expect(first.message).toBe('已恢复原值');
    expect(spy).toHaveBeenCalledTimes(1);
    expect(getAssistantUndoEntry(id)?.undone).toBe(true);

    const second = await executeAssistantUndo(id);
    expect(second.ok).toBe(false);
    expect(spy).toHaveBeenCalledTimes(1);
  });

  it('undoes latest active action in LIFO order', async () => {
    const order: string[] = [];
    registerAssistantUndo({ label: '第一次', summary: 'A', undo: async () => { order.push('A'); return 'undo A'; } });
    registerAssistantUndo({ label: '第二次', summary: 'B', undo: async () => { order.push('B'); return 'undo B'; } });

    const r1 = await undoLatestAssistantAction();
    const r2 = await undoLatestAssistantAction();
    const r3 = await undoLatestAssistantAction();
    expect(r1.ok).toBe(true);
    expect(r2.ok).toBe(true);
    expect(r3.ok).toBe(false);
    expect(order).toEqual(['B', 'A']);
  });
});

describe('resolveLocalDateArg historical date parser', () => {
  it('resolves today, yesterday, day-before-yesterday and rejects future dates by default', () => {
    const today = toLocalDate();
    expect(resolveLocalDateArg(undefined).date).toBe(today);
    expect(resolveLocalDateArg('昨天').date).toBe(addLocalDays(today, -1));
    expect(resolveLocalDateArg('前天').date).toBe(addLocalDays(today, -2));

    const tomorrow = addLocalDays(today, 1);
    expect(resolveLocalDateArg(tomorrow).error).toBeTruthy();
    expect(resolveLocalDateArg(tomorrow, { allowFuture: true }).date).toBe(tomorrow);
  });
});
