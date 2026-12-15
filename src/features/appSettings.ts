// 应用设置的统一白名单入口：小助手通过 update_app_settings 工具修改设置时，
// 只能触碰在此处声明的可调项；敏感项（AI 授权、API 密钥、原生权限）不在白名单内。
//
// 设计原则：
// - 每个可调项都有明确的 key / label / 类型 / 取值范围 / 风险等级。
// - set() 内部调用对应业务模块的 setter，保证本机与 Android 原生层状态同步（铃声、关怀大字、提醒重排等）。
// - 不暴露任何会改写密钥、原生权限或用户授权记录的项。
import {
  isAppNotificationsEnabled,
  setAppNotificationsEnabled,
  NOTIFICATION_PREF_CHANGE_EVENT,
} from './notificationPreference';
import {
  isCareModeEnabled,
  setCareModeEnabled,
} from './careMode';
import {
  getSortTtsRate,
  isSortTtsEnabled,
  setSortTtsEnabled,
  setSortTtsRate,
  type SortTtsRate,
} from './sortTts';
import {
  getInventoryDeductionMode,
  setInventoryDeductionMode,
  type InventoryDeductionMode,
} from './inventoryDeductionMode';
import {
  getAlarmRingtonePreference,
  setAlarmRingtonePreference,
  type AlarmRingtoneId,
} from './alarmRingtone';
import {
  isAlarmSlideUnlockEnabled,
  setAlarmSlideUnlockEnabled,
} from './alarmSlideUnlock';
import {
  disableAlarmScanVerify,
  enableAlarmScanVerify,
  isAlarmScanVerifyEnabled,
} from './alarmScanVerify';
import {
  isAutoSyncEnabled,
  setAutoSyncEnabled,
  isLanAutoSyncSilent,
  setLanAutoSyncSilent,
} from '../sync/lan/autoSync';
import {
  isLanAllowRemoteOverwrite,
  setLanAllowRemoteOverwrite,
} from '../sync/lan/policy';
import { rescheduleMedicationReminders } from './reminderScheduler';
import {
  getThemePreference,
  setThemePreference,
  type ThemePreference,
} from '../ui/theme';
import {
  getActiveAvatarId,
  getAvatarList,
  getUserProfileName,
  setActiveAvatarId,
  setUserProfileName,
} from '../ui/avatars';

export type AppSettingType = 'boolean' | 'number' | 'string';
export type AppSettingRisk = 'low' | 'high';

export interface AppSettingDescriptor {
  key: string;
  label: string;
  description?: string;
  type: AppSettingType;
  /** 对 boolean：[false, true]；对 string/number：允许的取值列表（不传则不限制） */
  allowedValues?: readonly unknown[];
  /** 高风险判定：默认 low；返回 high 时即使在平衡模式也必须弹窗确认。 */
  risk?: AppSettingRisk | ((nextValue: unknown) => AppSettingRisk);
  get(): unknown;
  set(value: unknown): Promise<void>;
}

const APP_SETTINGS_CHANGE_EVENT = 'medbox:app-settings-change';

/** 通知 UI 某项设置被改动，便于设置页刷新。 */
export function dispatchAppSettingsChange(key: string): void {
  if (typeof window === 'undefined') return;
  window.dispatchEvent(new CustomEvent(APP_SETTINGS_CHANGE_EVENT, { detail: { key } }));
  // 通知开关修改同时触发通用通知偏好事件，保持与设置面板一致
  if (key === 'appNotificationsEnabled') {
    window.dispatchEvent(new CustomEvent(NOTIFICATION_PREF_CHANGE_EVENT, {
      detail: { enabled: isAppNotificationsEnabled() },
    }));
  }
}

export const APP_SETTINGS_CHANGE_EVENT_NAME = APP_SETTINGS_CHANGE_EVENT;

const AVATAR_IDS = getAvatarList().map((item) => item.id);

const adjustableSettings: readonly AppSettingDescriptor[] = [
  {
    key: 'appNotificationsEnabled',
    label: '应用内用药提醒',
    description: '总开关（boolean）',
    type: 'boolean',
    risk: 'low',
    get: () => isAppNotificationsEnabled(),
    async set(value) {
      const enabled = coerceBoolean(value);
      setAppNotificationsEnabled(enabled);
      try { await rescheduleMedicationReminders(); } catch { /* 重排失败由下次启动兜底 */ }
    },
  },
  {
    key: 'themePreference',
    label: '界面配色主题',
    description: 'system=跟随系统 / light=浅色 / dark=深色',
    type: 'string',
    allowedValues: ['system', 'light', 'dark'],
    risk: 'low',
    get: () => getThemePreference(),
    async set(value) {
      setThemePreference(value as ThemePreference);
    },
  },
  {
    key: 'careModeEnabled',
    label: '关怀大字模式',
    description: '放大字号并同步原生全屏闹钟（boolean）',
    type: 'boolean',
    risk: 'low',
    get: () => isCareModeEnabled(),
    async set(value) {
      await setCareModeEnabled(coerceBoolean(value));
    },
  },
  {
    key: 'alarmRingtone',
    label: '用药提醒铃声',
    description: 'morning_energy=晨间活力 / system=系统默认（同步安卓原生）',
    type: 'string',
    allowedValues: ['morning_energy', 'system'],
    risk: 'low',
    get: () => getAlarmRingtonePreference(),
    async set(value) {
      await setAlarmRingtonePreference(value as AlarmRingtoneId);
    },
  },
  {
    key: 'alarmSlideUnlockEnabled',
    label: '闹钟滑动解锁防误触',
    description: '全屏提醒向右滑动解锁（boolean）',
    type: 'boolean',
    risk: 'low',
    get: () => isAlarmSlideUnlockEnabled(),
    async set(value) {
      setAlarmSlideUnlockEnabled(coerceBoolean(value));
      try { await rescheduleMedicationReminders(); } catch { /* 重排失败由下次启动兜底 */ }
    },
  },
  {
    key: 'alarmScanVerifyEnabled',
    label: '闹钟扫码核验防误关',
    description: '全屏提醒必须扫码才可关闭（关闭属高风险）',
    type: 'boolean',
    risk: (nextValue) => (nextValue === false ? 'high' : 'low'),
    get: () => isAlarmScanVerifyEnabled(),
    async set(value) {
      if (coerceBoolean(value)) {
        enableAlarmScanVerify('generated');
      } else {
        disableAlarmScanVerify();
      }
      try { await rescheduleMedicationReminders(); } catch { /* 重排失败由下次启动兜底 */ }
    },
  },
  {
    key: 'sortTtsEnabled',
    label: '分药语音播报',
    description: '分药时自动朗读药名与用量（boolean）',
    type: 'boolean',
    risk: 'low',
    get: () => isSortTtsEnabled(),
    async set(value) {
      setSortTtsEnabled(coerceBoolean(value));
    },
  },
  {
    key: 'sortTtsRate',
    label: '分药语音语速',
    description: 'normal=标准 / slow=稍慢清晰',
    type: 'string',
    allowedValues: ['normal', 'slow'],
    risk: 'low',
    get: () => getSortTtsRate(),
    async set(value) {
      setSortTtsRate(value as SortTtsRate);
    },
  },
  {
    key: 'inventoryDeductionMode',
    label: '库存扣减时机',
    description: 'sort=分药后扣库存 / intake=确认服药后扣库存',
    type: 'string',
    allowedValues: ['sort', 'intake'],
    risk: 'low',
    get: () => getInventoryDeductionMode(),
    async set(value) {
      setInventoryDeductionMode(value as InventoryDeductionMode);
    },
  },
  {
    key: 'lanAutoSyncEnabled',
    label: '局域网自动同步',
    description: '同 Wi-Fi 下自动同步家庭设备（boolean）',
    type: 'boolean',
    risk: 'low',
    get: () => isAutoSyncEnabled(),
    async set(value) {
      setAutoSyncEnabled(coerceBoolean(value));
    },
  },
  {
    key: 'lanAutoSyncSilent',
    label: '自动同步冲突静默处理',
    description: '冲突时静默按最新时间合并（boolean）',
    type: 'boolean',
    risk: 'low',
    get: () => isLanAutoSyncSilent(),
    async set(value) {
      setLanAutoSyncSilent(coerceBoolean(value));
    },
  },
  {
    key: 'lanAllowRemoteOverwrite',
    label: '允许同局域网设备覆盖本机数据',
    description: '允许其他已配对设备覆盖本机数据（高风险）',
    type: 'boolean',
    risk: 'high',
    get: () => isLanAllowRemoteOverwrite(),
    async set(value) {
      setLanAllowRemoteOverwrite(coerceBoolean(value));
    },
  },
  {
    key: 'userProfileName',
    label: '个人昵称',
    description: '显示在「我的」与家庭同步中的称呼（最多 24 字）',
    type: 'string',
    risk: 'low',
    get: () => getUserProfileName(),
    async set(value) {
      setUserProfileName(String(value ?? ''));
    },
  },
  {
    key: 'userAvatarId',
    label: '预设头像',
    description: '切换预设角色头像 ID',
    type: 'string',
    allowedValues: AVATAR_IDS,
    risk: 'low',
    get: () => getActiveAvatarId(),
    async set(value) {
      setActiveAvatarId(String(value));
    },
  },
];

export function listAdjustableSettings(): readonly AppSettingDescriptor[] {
  return adjustableSettings;
}

export function getSettingDescriptor(key: string): AppSettingDescriptor | undefined {
  return adjustableSettings.find((s) => s.key === key);
}

export function getSettingRisk(descriptor: AppSettingDescriptor, nextValue: unknown): AppSettingRisk {
  if (typeof descriptor.risk === 'function') return descriptor.risk(nextValue);
  return descriptor.risk ?? 'low';
}

export function formatAdjustableSettingsPromptSummary(): string {
  return adjustableSettings
    .map((item) => {
      const vals = item.allowedValues?.length && item.allowedValues.length <= 6
        ? `（可选 ${item.allowedValues.join('/')}）`
        : '';
      return `${item.key}（${item.label}${vals}）`;
    })
    .join('、');
}

export function getSetting(key: string): unknown {
  const descriptor = getSettingDescriptor(key);
  if (!descriptor) return undefined;
  return descriptor.get();
}

/** 把任意输入转成符合 descriptor 类型/取值范围的值；不合法返回 undefined。 */
export function coerceSettingValue(
  descriptor: AppSettingDescriptor,
  value: unknown,
): unknown | undefined {
  if (descriptor.type === 'boolean') {
    if (typeof value === 'boolean') return value;
    if (typeof value === 'string') {
      const lower = value.trim().toLowerCase();
      if (lower === 'true' || lower === '1' || lower === 'on' || lower === 'yes') return true;
      if (lower === 'false' || lower === '0' || lower === 'off' || lower === 'no') return false;
    }
    if (typeof value === 'number') return value !== 0;
    return undefined;
  }
  if (descriptor.type === 'number') {
    const n = typeof value === 'string' ? Number(value) : value;
    if (typeof n !== 'number' || !Number.isFinite(n)) return undefined;
    if (descriptor.allowedValues && !descriptor.allowedValues.includes(n)) return undefined;
    return n;
  }
  // string
  if (typeof value !== 'string') return undefined;
  const trimmed = value.trim();
  if (descriptor.allowedValues && !descriptor.allowedValues.includes(trimmed)) return undefined;
  return trimmed;
}

export async function setSetting(key: string, value: unknown): Promise<void> {
  const descriptor = getSettingDescriptor(key);
  if (!descriptor) {
    throw new Error(`不支持的设置项：${key}`);
  }
  const coerced = coerceSettingValue(descriptor, value);
  if (coerced === undefined) {
    throw new Error(`设置项 ${descriptor.label} 的值无效：${String(value)}`);
  }
  await descriptor.set(coerced);
  dispatchAppSettingsChange(key);
}

function coerceBoolean(value: unknown): boolean {
  return value === true;
}
