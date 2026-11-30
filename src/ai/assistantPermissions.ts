// 小助手操作权限档位管理（平衡 / 谨慎 / 仅查不改）。
// 本机持久化，小助手「更多」菜单与「我的 → 设置」两处共用并实时同步。

export type AssistantPermissionMode = 'balanced' | 'strict' | 'readonly';
export type AssistantToolRisk = 'read' | 'low' | 'high';

export interface AssistantPermissionModeOption {
  value: AssistantPermissionMode;
  label: string;
  shortLabel: string;
  description: string;
}

export const ASSISTANT_PERMISSION_MODES: readonly AssistantPermissionModeOption[] = [
  {
    value: 'balanced',
    label: '平衡模式（推荐）',
    shortLabel: '平衡模式',
    description: '日常编辑、打卡、改库存和常规设置直接生效并可一键撤销；删药、批量改动与安全开关先弹窗确认。',
  },
  {
    value: 'strict',
    label: '谨慎确认',
    shortLabel: '谨慎确认',
    description: '每次修改数据或设置前都先弹窗确认，展示改动明细。',
  },
  {
    value: 'readonly',
    label: '仅查不改',
    shortLabel: '仅查不改',
    description: '只查计划、记录、库存和问答，不允许小助手修改任何数据或设置。',
  },
] as const;

const STORAGE_KEY = 'medbox.assistant-permission-mode.v1';
export const ASSISTANT_PERMISSION_MODE_CHANGE_EVENT = 'medbox:assistant-permission-mode';

function isPermissionMode(value: unknown): value is AssistantPermissionMode {
  return value === 'balanced' || value === 'strict' || value === 'readonly';
}

export function getAssistantPermissionMode(): AssistantPermissionMode {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (isPermissionMode(raw)) return raw;
  } catch {
    /* 存储受限时回退默认平衡模式 */
  }
  return 'balanced';
}

export function setAssistantPermissionMode(mode: AssistantPermissionMode): AssistantPermissionMode {
  const next: AssistantPermissionMode = isPermissionMode(mode) ? mode : 'balanced';
  try {
    localStorage.setItem(STORAGE_KEY, next);
  } catch {
    /* 写入受限时本次会话仍生效 */
  }
  if (typeof window !== 'undefined' && typeof window.dispatchEvent === 'function') {
    window.dispatchEvent(new CustomEvent(ASSISTANT_PERMISSION_MODE_CHANGE_EVENT, { detail: { mode: next } }));
  }
  return next;
}

export function onAssistantPermissionModeChange(
  listener: (mode: AssistantPermissionMode) => void,
): () => void {
  if (typeof window === 'undefined') return () => undefined;
  const handler = (event: Event): void => {
    const mode = (event as CustomEvent<{ mode?: AssistantPermissionMode }>).detail?.mode;
    listener(isPermissionMode(mode) ? mode : getAssistantPermissionMode());
  };
  window.addEventListener(ASSISTANT_PERMISSION_MODE_CHANGE_EVENT, handler);
  return () => window.removeEventListener(ASSISTANT_PERMISSION_MODE_CHANGE_EVENT, handler);
}

export function getPermissionModeOption(mode: AssistantPermissionMode): AssistantPermissionModeOption {
  return ASSISTANT_PERMISSION_MODES.find((item) => item.value === mode) ?? ASSISTANT_PERMISSION_MODES[0]!;
}

/** 根据工具风险等级与当前权限档位，决定本次执行是直接放行、先确认还是拦截。 */
export function evaluateToolPermission(
  risk: AssistantToolRisk,
  mode: AssistantPermissionMode = getAssistantPermissionMode(),
): 'allow' | 'confirm' | 'deny' {
  if (risk === 'read') return 'allow';
  if (mode === 'readonly') return 'deny';
  if (mode === 'strict') return 'confirm';
  return risk === 'high' ? 'confirm' : 'allow';
}
