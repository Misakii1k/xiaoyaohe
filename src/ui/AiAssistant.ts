// 全局纯全屏 AI 助手页面：由全站顶栏右上角统一入口拉起。
// 挂在 document.body 上，路由切换不销毁；空闲超过 2 小时自动开启新一轮对话，旧对话归档可随时切回。
import { el, icon, confirmDialog, toast } from './components';
import { navigate } from '../router';
import {
  AssistantError,
  runAssistantTurn,
  stripHeavyBlockData,
  type AssistantAttachment,
  type AssistantContentBlock,
  type AssistantTurnResult,
  type AssistantExchange,
} from '../ai/assistant';
import { getActiveLlmProvider, getLlmHealth, pingLlm, setLlmHealth } from '../ai/llmConfig';
import {
  getAssistantPrefs,
  onAssistantPrefsChange,
  setAssistantModelOverride,
  setAssistantReasoningEffort,
  type AssistantReasoningEffort,
} from '../ai/assistantPrefs';
import {
  ASSISTANT_PERMISSION_MODES,
  getAssistantPermissionMode,
  getPermissionModeOption,
  onAssistantPermissionModeChange,
  setAssistantPermissionMode,
  type AssistantPermissionMode,
} from '../ai/assistantPermissions';
import {
  appendAssistantMessage,
  clearAssistantMessages,
  deleteAssistantMessagesByIds,
  listAllAssistantMessages,
  uid,
} from '../db/local';
import type { AssistantChatRecord, AssistantToolStepRecord } from '../db/schema';
import { createButton } from './primitives/Button';
import { openBottomSheet, type BottomSheetHandle } from './primitives/BottomSheet';
import { registerAssistantOpener } from './assistantEntry';
import { registerBackDismiss } from './backDismiss';
import type { AppIconName } from './icons/iconRegistry';
import {
  createSessionId,
  formatSessionTimestamp,
  groupRecordsIntoSessions,
  loadLastActiveAt,
  saveLastActiveAt,
  shouldAutoStartNewSession,
  shouldShowTimeDivider,
  type AssistantSessionSummary,
} from './assistant/sessionManager';
import { createHebaoAvatar, renderWelcomeView } from './assistant/welcomeView';
import { createToolTrace, renderSavedToolTrace } from './assistant/toolTrace';
import { createComposerController } from './assistant/composerController';

type AssistantContentModule = typeof import('./assistantContent');
let assistantContentModule: AssistantContentModule | null = null;
let assistantContentLoading: Promise<AssistantContentModule> | null = null;

function loadAssistantContent(): Promise<AssistantContentModule> {
  assistantContentLoading ??= import('./assistantContent')
    .then((module) => {
      assistantContentModule = module;
      return module;
    })
    .catch((error: unknown) => {
      assistantContentLoading = null;
      throw error;
    });
  return assistantContentLoading;
}

function renderAssistantMarkdown(text: string): HTMLElement {
  if (assistantContentModule) return assistantContentModule.renderAssistantMarkdown(text);
  const fallback = el('div', { class: 'ai-markdown' }, [el('p', { class: 'ai-md-p', text })]);
  void loadAssistantContent()
    .then((module) => {
      if (fallback.isConnected) fallback.replaceWith(module.renderAssistantMarkdown(text));
    })
    .catch(() => undefined);
  return fallback;
}

const STREAM_RENDER_INTERVAL_MS = 45;
const SCROLL_BOTTOM_THRESHOLD_PX = 120;

interface TurnRetryPayload {
  text: string;
  attachments?: readonly AssistantAttachment[];
}

let mounted = false;

export function mountGlobalAssistant(): void {
  if (mounted) return;
  mounted = true;

  const history: AssistantExchange[] = [];
  let currentSessionId = createSessionId();
  let currentSessionRecords: AssistantChatRecord[] = [];
  let archivedSessions: AssistantSessionSummary[] = [];
  let lastRenderedTimestamp: number | undefined;
  let lastUserPayload: TurnRetryPayload | null = null;
  let historyLoaded = false;
  let busy: AbortController | null = null;
  let restoreFocusTo: HTMLElement | undefined;
  let releaseBackDismiss: (() => void) | undefined;

  const root = el('div', { class: 'ai-root' });

  // ---- 顶栏：左侧返回 + 盒宝立像 + 标题/状态直切；右侧新对话 / 历史 / 更多 ----
  const closeBtn = el('button', {
    class: 'ai-header-btn ai-panel-close',
    type: 'button',
    'aria-label': '收起小助手',
    title: '返回页面',
  }, [icon('arrow-left')]) as HTMLButtonElement;

  const avatarBadge = el('span', { class: 'ai-panel-badge', 'aria-hidden': 'true' }, [
    createHebaoAvatar('ai-panel-badge-img'),
    el('i', { class: 'ai-panel-badge-on' }),
  ]);

  const titleEl = el('h2', { class: 'ai-panel-title', text: '盒宝助手' });
  const statusPillText = el('span', { class: 'ai-header-status-text' });
  const statusPillBtn = el('button', {
    class: 'ai-header-status-btn',
    type: 'button',
    'aria-label': '切换模型或权限',
    'aria-haspopup': 'dialog',
  }, [statusPillText, icon('chevron-right')]) as HTMLButtonElement;

  const titleWrap = el('div', { class: 'ai-panel-titles' }, [titleEl, statusPillBtn]);

  const newChatBtn = el('button', {
    class: 'ai-header-btn ai-panel-new',
    type: 'button',
    'aria-label': '新对话',
    title: '新对话',
  }, [icon('plus')]) as HTMLButtonElement;

  const historyBtn = el('button', {
    class: 'ai-header-btn ai-panel-history',
    type: 'button',
    'aria-label': '历史对话',
    'aria-haspopup': 'dialog',
    title: '历史对话',
  }, [icon('clock')]) as HTMLButtonElement;

  const moreBtn = el('button', {
    class: 'ai-header-btn ai-panel-more',
    type: 'button',
    'aria-label': '更多操作',
    'aria-haspopup': 'dialog',
    title: '更多操作',
  }, [icon('dots')]) as HTMLButtonElement;

  const headerInner = el('div', { class: 'ai-panel-header-inner' }, [
    closeBtn,
    avatarBadge,
    titleWrap,
    el('div', { class: 'ai-header-actions' }, [newChatBtn, historyBtn, moreBtn]),
  ]);
  const header = el('header', { class: 'ai-panel-header' }, [headerInner]);

  // ---- 对话区 + 回到底部悬浮钮 ----
  const logInner = el('div', { class: 'ai-chat-log-inner' });
  const log = el('div', { class: 'ai-chat-log' }, [logInner]);
  log.setAttribute('aria-live', 'polite');

  const scrollBottomBtn = el('button', {
    class: 'ai-scroll-bottom-btn',
    type: 'button',
    'aria-label': '回到底部',
    title: '回到底部',
    hidden: true,
  } as any, [icon('chevron-right'), el('span', { text: '回到底部' })]) as HTMLButtonElement;

  const bodyStage = el('div', { class: 'ai-body-stage' }, [log, scrollBottomBtn]);

  // ---- 底部输入区 ----
  function openImageLightbox(src: string, alt: string): void {
    let previewSheet: BottomSheetHandle | undefined;
    const img = el('img', { class: 'ai-lightbox-img', alt } as any) as HTMLImageElement;
    img.src = src;
    const closeBtnSheet = createButton({ label: '关闭', variant: 'secondary', onClick: () => previewSheet?.close() });
    previewSheet = openBottomSheet({
      label: alt || '图片预览',
      className: 'ai-lightbox-sheet',
      content: [img, closeBtnSheet],
    });
  }

  const composer = createComposerController({
    isBusy: () => Boolean(busy),
    onSubmit: (text, attachments) => { void send(text, attachments); },
    onStop: () => { busy?.abort(); },
    onPreviewImage: openImageLightbox,
  });

  const composerWrap = el('div', { class: 'ai-composer-wrap' }, [composer.form]);

  // 纯全屏页面：常驻 is-fullscreen 类以保持全站安全区与测试契约一致
  const panel = el('section', { class: 'ai-panel is-fullscreen' }, [header, bodyStage, composerWrap]);
  panel.setAttribute('role', 'dialog');
  panel.setAttribute('aria-modal', 'true');
  panel.setAttribute('aria-label', '小助手');

  root.append(panel);
  document.body.append(root);

  // ---- 顶栏状态同步（当前模型 + 权限模式） ----
  function shortModelName(name: string): string {
    const clean = name.trim();
    if (!clean) return '未配置模型';
    const lastSeg = clean.includes('/') ? clean.slice(clean.lastIndexOf('/') + 1) : clean;
    return lastSeg.length > 22 ? `${lastSeg.slice(0, 21)}…` : lastSeg;
  }

  function refreshHeaderStatus(): void {
    const provider = getActiveLlmProvider();
    const prefs = getAssistantPrefs();
    const activeModel = prefs.modelOverride?.trim() || provider.model;
    const permLabel = getPermissionModeOption(getAssistantPermissionMode()).shortLabel;
    const effort = prefs.reasoningEffort;
    const effortSuffix = effort ? ` · 推理${effort === 'low' ? '低' : effort === 'medium' ? '中' : '高'}` : '';
    const modelText = provider.baseUrl && provider.apiKey ? shortModelName(activeModel) : '去配置模型';
    statusPillText.textContent = `${modelText} · ${permLabel}${effortSuffix}`;
    statusPillBtn.title = `${activeModel || '未配置模型'} · ${permLabel}${effortSuffix}`;
    newChatBtn.disabled = currentSessionRecords.length === 0 && history.length === 0 && !busy;
  }

  refreshHeaderStatus();
  onAssistantPrefsChange(refreshHeaderStatus);
  onAssistantPermissionModeChange(refreshHeaderStatus);
  window.addEventListener('medbox:llm-health', refreshHeaderStatus);

  // ---- 偏好 / 权限 / 模型快捷抽屉 ----
  function effortLabel(effort: AssistantReasoningEffort): string {
    return effort === 'low' ? '低' : effort === 'medium' ? '中' : '高';
  }

  function modelOptions(): { value: string; label: string }[] {
    const provider = getActiveLlmProvider();
    const prefs = getAssistantPrefs();
    const options = [{ value: '', label: `默认模型（${provider.model || '未设置'}）` }];
    for (const model of getLlmHealth(provider.id).models ?? []) {
      if (model && model !== provider.model) options.push({ value: model, label: model });
    }
    if (prefs.modelOverride && !options.some((o) => o.value === prefs.modelOverride)) {
      options.push({ value: prefs.modelOverride, label: prefs.modelOverride });
    }
    return options;
  }

  function effortOptions(): { value: string; label: string }[] {
    return [
      { value: '', label: '默认（跟随模型）' },
      ...(['low', 'medium', 'high'] as const).map((e) => ({ value: e, label: `推理强度：${effortLabel(e)}` })),
    ];
  }

  function openPrefPicker(
    title: string,
    options: { value: string; label: string }[],
    current: string,
    onPick: (value: string) => void,
    extraAction?: { label: string; onClick: (closeSheet: () => void) => void },
  ): void {
    const heading = el('h2', { class: 'ai-pref-sheet-title', text: title });
    const list = el('div', { class: 'ai-pref-sheet-options' });
    let sheet: BottomSheetHandle | undefined;
    for (const option of options) {
      const isCurrent = option.value === current;
      const row = el('button', {
        class: `ai-pref-sheet-option${isCurrent ? ' is-current' : ''}`,
        type: 'button',
      }) as HTMLButtonElement;
      row.setAttribute('aria-pressed', String(isCurrent));
      row.append(el('span', { class: 'ai-pref-sheet-option-label', text: option.label }));
      if (isCurrent) row.append(icon('check'));
      row.onclick = () => {
        sheet?.close();
        onPick(option.value);
      };
      list.append(row);
    }
    const content: HTMLElement[] = [heading, list];
    if (extraAction) {
      const btn = createButton({
        label: extraAction.label,
        variant: 'secondary',
        icon: 'retry',
        onClick: () => extraAction.onClick(() => sheet?.close()),
      });
      content.push(el('div', { class: 'ai-pref-sheet-footer' }, [btn]));
    }
    sheet = openBottomSheet({ label: title, content, className: 'ai-pref-sheet' });
  }

  function openPermissionPicker(): void {
    const currentMode = getAssistantPermissionMode();
    openPrefPicker(
      '小助手操作权限',
      ASSISTANT_PERMISSION_MODES.map((m) => ({
        value: m.value,
        label: `${m.shortLabel} — ${m.description}`,
      })),
      currentMode,
      (value) => {
        const next = setAssistantPermissionMode(value as AssistantPermissionMode);
        refreshHeaderStatus();
        toast(`已切换为「${getPermissionModeOption(next).shortLabel}」`);
      },
    );
  }

  function openModelPicker(): void {
    openPrefPicker(
      '选择对话模型',
      modelOptions(),
      getAssistantPrefs().modelOverride ?? '',
      (value) => {
        setAssistantModelOverride(value || undefined);
        refreshHeaderStatus();
      },
      {
        label: '刷新模型列表',
        onClick: async (closeSheet) => {
          const provider = getActiveLlmProvider();
          closeSheet();
          toast('正在拉取模型列表…');
          try {
            const health = await pingLlm(provider);
            setLlmHealth(health, provider.id);
            refreshHeaderStatus();
            if (health.state === 'ok' && health.models?.length) {
              toast(`已拉取 ${health.models.length} 个模型`);
              openModelPicker();
            } else {
              toast(health.message || '暂时拉不到模型列表');
            }
          } catch {
            toast('拉取模型列表失败');
          }
        },
      },
    );
  }

  function openEffortPicker(): void {
    openPrefPicker(
      '推理强度',
      effortOptions(),
      getAssistantPrefs().reasoningEffort ?? '',
      (value) => {
        setAssistantReasoningEffort((value || undefined) as AssistantReasoningEffort | undefined);
        refreshHeaderStatus();
      },
    );
  }

  function openQuickConfigSheet(): void {
    let sheet: BottomSheetHandle | undefined;
    const provider = getActiveLlmProvider();
    const prefs = getAssistantPrefs();
    const permLabel = getPermissionModeOption(getAssistantPermissionMode()).shortLabel;
    const effortText = prefs.reasoningEffort ? effortLabel(prefs.reasoningEffort) : '默认';
    const list = el('div', { class: 'ai-pref-sheet-options' });

    const mkRow = (label: string, iconName: AppIconName, onPick: () => void): HTMLButtonElement => {
      const row = el('button', { class: 'ai-pref-sheet-option', type: 'button' }) as HTMLButtonElement;
      row.append(el('span', { class: 'ai-pref-sheet-option-label', text: label }), icon(iconName));
      row.onclick = () => {
        sheet?.close();
        onPick();
      };
      return row;
    };

    list.append(
      mkRow(`对话模型 · ${shortModelName(prefs.modelOverride?.trim() || provider.model)}`, 'robot', openModelPicker),
      mkRow(`操作权限 · ${permLabel}`, 'shield', openPermissionPicker),
      mkRow(`推理强度 · ${effortText}`, 'sparkles', openEffortPicker),
      mkRow('前往 AI 助手完整设置', 'gear', () => {
        closePanel();
        navigate('/settings/ai');
      }),
    );

    sheet = openBottomSheet({
      label: '模型与权限设置',
      className: 'ai-pref-sheet',
      content: [el('h2', { class: 'ai-pref-sheet-title', text: '模型与权限' }), list],
    });
  }

  function openMoreMenu(): void {
    let sheet: BottomSheetHandle | undefined;
    const list = el('div', { class: 'ai-pref-sheet-options' });
    const mkRow = (label: string, iconName: AppIconName, onPick: () => void, danger = false): HTMLButtonElement => {
      const row = el('button', {
        class: `ai-pref-sheet-option${danger ? ' is-danger' : ''}`,
        type: 'button',
      }) as HTMLButtonElement;
      row.append(el('span', { class: 'ai-pref-sheet-option-label', text: label }), icon(iconName));
      row.onclick = () => {
        sheet?.close();
        onPick();
      };
      return row;
    };
    const permLabel = getPermissionModeOption(getAssistantPermissionMode()).shortLabel;
    list.append(
      mkRow(`操作权限 · ${permLabel}`, 'shield', openPermissionPicker),
      mkRow('切换对话模型', 'robot', openModelPicker),
      mkRow('推理强度设置', 'sparkles', openEffortPicker),
      mkRow('AI 助手设置', 'gear', () => {
        closePanel();
        navigate('/settings/ai');
      }),
      mkRow('清空全部对话记录', 'trash', () => void clearAllHistory(), true),
    );
    sheet = openBottomSheet({
      label: '小助手更多操作',
      content: [el('h2', { class: 'ai-pref-sheet-title', text: '更多操作' }), list],
      className: 'ai-pref-sheet',
    });
  }

  statusPillBtn.onclick = openQuickConfigSheet;
  moreBtn.onclick = openMoreMenu;

  // ---- 滚动与「回到底部」悬浮按钮 ----
  let stickToBottom = true;

  function updateScrollBottomBtn(): void {
    const distance = log.scrollHeight - log.scrollTop - log.clientHeight;
    stickToBottom = distance < 96;
    const hasMessages = currentSessionRecords.length > 0 || history.length > 0;
    scrollBottomBtn.hidden = !hasMessages || distance <= SCROLL_BOTTOM_THRESHOLD_PX;
  }

  log.addEventListener('scroll', updateScrollBottomBtn, { passive: true });

  function scrollToBottom(force = false, smooth = false): void {
    if (!force && !stickToBottom) return;
    if (smooth && typeof log.scrollTo === 'function') {
      log.scrollTo({ top: log.scrollHeight, behavior: 'smooth' });
    } else {
      log.scrollTop = log.scrollHeight;
    }
    stickToBottom = true;
    scrollBottomBtn.hidden = true;
  }

  scrollBottomBtn.onclick = () => scrollToBottom(true, true);

  // ---- 软键盘适配（visualViewport 覆盖式键盘） ----
  const vv = window.visualViewport;
  let baseViewportHeight = window.innerHeight;
  let viewportWidth = window.innerWidth;
  let viewportFrame = 0;

  function syncKeyboard(): void {
    viewportFrame = 0;
    const height = window.innerHeight;
    const covered = vv && Math.abs(vv.scale - 1) < 0.01
      ? Math.max(0, Math.round(height - vv.height - vv.offsetTop))
      : 0;
    const wasKeyboard = root.classList.contains('is-keyboard');
    const trackingKeyboard = document.activeElement === composer.input || wasKeyboard;
    if (window.innerWidth !== viewportWidth || !trackingKeyboard || height > baseViewportHeight) {
      viewportWidth = window.innerWidth;
      baseViewportHeight = height;
    }
    const keyboard = trackingKeyboard && (covered > 1 || baseViewportHeight - height > 80);
    const offset = keyboard ? `${covered}px` : '0px';
    if (root.style.getPropertyValue('--ai-kb') !== offset) {
      root.style.setProperty('--ai-kb', offset);
    }
    root.classList.toggle('is-keyboard', keyboard);
    if (root.classList.contains('is-open')) scrollToBottom();
  }

  function scheduleKeyboardSync(): void {
    if (!viewportFrame) viewportFrame = requestAnimationFrame(syncKeyboard);
  }

  vv?.addEventListener('resize', scheduleKeyboardSync);
  vv?.addEventListener('scroll', scheduleKeyboardSync);
  window.addEventListener('resize', scheduleKeyboardSync);
  composer.input.addEventListener('focus', scheduleKeyboardSync);
  composer.input.addEventListener('blur', scheduleKeyboardSync);

  // ---- 会话持久化 & 历史管理 ----
  function refreshSessionsCache(): Promise<AssistantSessionSummary[]> {
    return listAllAssistantMessages()
      .then((all) => {
        archivedSessions = groupRecordsIntoSessions(all);
        return archivedSessions;
      })
      .catch(() => archivedSessions);
  }

  function persistExchange(
    sessionId: string,
    userText: string,
    reply: AssistantTurnResult,
    toolSteps: AssistantToolStepRecord[],
  ): void {
    const base = Date.now();
    const userRec: AssistantChatRecord = {
      id: uid(),
      role: 'user',
      content: userText,
      createdAt: base,
      sessionId,
    };
    const botRec: AssistantChatRecord = {
      id: uid(),
      role: 'assistant',
      content: reply.markdown,
      blocks: stripHeavyBlockData(reply.blocks),
      createdAt: base + 1,
      sessionId,
      toolSteps: toolSteps.length > 0 ? toolSteps : undefined,
    };
    currentSessionRecords.push(userRec, botRec);
    saveLastActiveAt(base + 1);
    refreshHeaderStatus();
    void appendAssistantMessage(userRec)
      .then(() => appendAssistantMessage(botRec))
      .then(() => refreshSessionsCache())
      .catch(() => { /* 持久化失败不影响当前对话 */ });
  }

  function renderWelcome(autoRotatedFromIdle = false): void {
    logInner.replaceChildren();
    lastRenderedTimestamp = undefined;
    const otherHistoryCount = archivedSessions.filter((s) => s.id !== currentSessionId && s.records.length > 0).length;
    const welcome = renderWelcomeView({
      historySessionCount: otherHistoryCount,
      autoRotatedFromIdle,
      onPrompt: (text) => { void send(text); },
      onAttachPhoto: () => composer.openAttachSheet(),
      onOpenSettings: () => {
        closePanel();
        navigate('/settings/ai');
      },
      onOpenHistory: () => void openHistorySheet(),
    });
    logInner.append(welcome);
    scrollBottomBtn.hidden = true;
    scrollToBottom(true);
  }

  function startNewSession(opts?: { autoRotatedFromIdle?: boolean; announce?: boolean }): void {
    if (busy) busy.abort();
    currentSessionId = createSessionId();
    currentSessionRecords = [];
    history.length = 0;
    lastUserPayload = null;
    lastRenderedTimestamp = undefined;
    saveLastActiveAt(Date.now());
    renderWelcome(Boolean(opts?.autoRotatedFromIdle));
    refreshHeaderStatus();
    if (opts?.announce) toast('已新建对话');
  }

  function loadSessionIntoView(session: AssistantSessionSummary): void {
    if (busy) busy.abort();
    currentSessionId = session.id;
    currentSessionRecords = [...session.records];
    history.length = 0;
    lastUserPayload = null;
    lastRenderedTimestamp = undefined;
    logInner.replaceChildren();

    for (const record of session.records) {
      if (record.role === 'user') {
        lastUserPayload = { text: record.content };
        addMsg('user', record.content, undefined, record.createdAt);
      } else {
        addAssistantReply(
          {
            markdown: record.content,
            blocks: (Array.isArray(record.blocks) ? record.blocks : []) as AssistantContentBlock[],
          },
          {
            timestamp: record.createdAt,
            toolSteps: record.toolSteps,
            canRetry: false,
          },
        );
      }
    }
    for (const record of session.records.slice(-12)) {
      history.push({ role: record.role, content: record.content });
    }
    saveLastActiveAt(Date.now());
    refreshHeaderStatus();
    scrollToBottom(true);
  }

  async function openHistorySheet(): Promise<void> {
    const sessions = await refreshSessionsCache();
    let sheet: BottomSheetHandle | undefined;
    const wrap = el('div', { class: 'ai-history-sheet-body' });

    if (sessions.length === 0) {
      wrap.append(el('div', { class: 'ai-history-empty', text: '还没有历史对话记录' }));
    } else {
      const list = el('div', { class: 'ai-history-list' });
      for (const session of sessions) {
        const isCurrent = session.id === currentSessionId && currentSessionRecords.length > 0;
        const row = el('div', { class: `ai-history-row${isCurrent ? ' is-current' : ''}` });
        const mainBtn = el('button', { class: 'ai-history-main', type: 'button' }, [
          el('div', { class: 'ai-history-title-line' }, [
            el('strong', { class: 'ai-history-title', text: session.title }),
            ...(isCurrent ? [el('span', { class: 'ai-history-current-tag', text: '当前' })] : []),
          ]),
          el('span', {
            class: 'ai-history-meta',
            text: `${formatSessionTimestamp(session.updatedAt)} · ${session.turnCount} 轮对话`,
          }),
        ]);
        mainBtn.onclick = () => {
          sheet?.close();
          loadSessionIntoView(session);
        };

        const delBtn = el('button', {
          class: 'ai-history-del-btn',
          type: 'button',
          'aria-label': `删除对话：${session.title}`,
          title: '删除这段对话',
        }, [icon('trash')]);
        delBtn.onclick = async (e) => {
          e.stopPropagation();
          const ids = session.records.map((r) => r.id);
          await deleteAssistantMessagesByIds(ids).catch(() => undefined);
          await refreshSessionsCache();
          if (session.id === currentSessionId) {
            startNewSession();
          }
          row.remove();
          toast('已删除这段对话');
          if (archivedSessions.length === 0) {
            sheet?.close();
          }
        };

        row.append(mainBtn, delBtn);
        list.append(row);
      }
      wrap.append(list);
    }

    const actions = el('div', { class: 'ai-history-sheet-actions' }, [
      createButton({
        label: '新建对话',
        icon: 'plus',
        onClick: () => {
          sheet?.close();
          startNewSession({ announce: true });
        },
      }),
    ]);

    sheet = openBottomSheet({
      label: '历史对话',
      className: 'ai-history-sheet',
      content: [el('h2', { class: 'ai-pref-sheet-title', text: '历史对话' }), wrap, actions],
    });
  }

  newChatBtn.onclick = () => startNewSession({ announce: true });
  historyBtn.onclick = () => void openHistorySheet();

  async function clearAllHistory(): Promise<void> {
    if (archivedSessions.length === 0 && currentSessionRecords.length === 0 && history.length === 0) {
      toast('当前没有可清空的对话记录');
      return;
    }
    const confirmed = await confirmDialog('确定清空与盒宝的全部对话记录吗？清空后本机所有历史都会删除。', '清空记录', true);
    if (!confirmed) return;
    archivedSessions = [];
    void clearAssistantMessages().catch(() => { /* ignore */ });
    startNewSession();
    toast('全部对话已清空');
  }

  // ---- 消息渲染（时间分隔 + 气泡 + 紧凑操作栏 + 卡片） ----
  function maybeAppendTimeDivider(ts: number): void {
    if (shouldShowTimeDivider(lastRenderedTimestamp, ts)) {
      logInner.append(el('div', { class: 'ai-time-divider', text: formatSessionTimestamp(ts) }));
    }
    lastRenderedTimestamp = ts;
  }

  function removeWelcomeIfPresent(): void {
    logInner.querySelector('.ai-welcome')?.remove();
  }

  function addMsg(
    role: 'user' | 'bot',
    text: string,
    attachments?: readonly AssistantAttachment[],
    timestamp = Date.now(),
  ): HTMLElement {
    removeWelcomeIfPresent();
    if (role === 'user') maybeAppendTimeDivider(timestamp);
    else lastRenderedTimestamp = timestamp;

    const bubble = el('div', { class: 'ai-bubble' });
    const list = attachments ?? [];
    const images = list.filter((a) => a.kind === 'image' && Boolean(a.dataUrl));
    const files = list.filter((a) => a.kind !== 'image' || !a.dataUrl);

    if (images.length === 1) {
      const imgAtt = images[0]!;
      const img = el('img', { class: 'ai-bubble-image', alt: imgAtt.name } as any) as HTMLImageElement;
      img.src = imgAtt.dataUrl!;
      img.onclick = () => openImageLightbox(imgAtt.dataUrl!, imgAtt.name);
      bubble.append(img);
    } else if (images.length > 1) {
      const cols = images.length === 2 || images.length === 4 ? 2 : 3;
      const grid = el('div', { class: `ai-bubble-image-grid cols-${cols}` });
      images.forEach((imgAtt, idx) => {
        const img = el('img', {
          class: 'ai-bubble-grid-img',
          alt: imgAtt.name || `图片 ${idx + 1}`,
        } as any) as HTMLImageElement;
        img.src = imgAtt.dataUrl!;
        img.onclick = () => openImageLightbox(imgAtt.dataUrl!, imgAtt.name || `图片 ${idx + 1}`);
        grid.append(img);
      });
      bubble.append(grid);
    }
    for (const fileAtt of files) {
      bubble.append(el('div', { class: 'ai-bubble-file', text: `附件：${fileAtt.name}` }));
    }
    if (text) bubble.append(role === 'bot' ? renderAssistantMarkdown(text) : el('span', { text }));
    const msg = el('div', { class: `ai-msg is-${role}` }, [bubble]);
    logInner.append(msg);
    scrollToBottom();
    return msg;
  }

  function createReplyFooter(markdown: string, canRetry: boolean, onRetry?: () => void): HTMLElement {
    const footer = el('div', { class: 'ai-bubble-footer' });
    if (markdown) {
      const copyBtn = el('button', {
        class: 'ai-bubble-copy-btn',
        type: 'button',
        'aria-label': '复制回复内容',
        title: '复制回复内容',
      }, [icon('copy'), el('span', { text: '复制' })]);
      copyBtn.onclick = async () => {
        try {
          await navigator.clipboard.writeText(markdown);
          toast('已复制到剪贴板');
        } catch {
          toast('复制失败');
        }
      };
      footer.append(copyBtn);
    }

    if (canRetry && onRetry) {
      const retryBtn = el('button', {
        class: 'ai-bubble-copy-btn',
        type: 'button',
        'aria-label': '重新生成这条回复',
        title: '重新生成',
      }, [icon('retry'), el('span', { text: '重试' })]);
      retryBtn.onclick = onRetry;
      footer.append(retryBtn);
    }
    return footer;
  }

  function renderCardsContainer(blocks: AssistantContentBlock[]): HTMLElement {
    const cards = el('div', { class: 'ai-cards' });
    const onNavigate = (path: string): void => {
      closePanel();
      navigate(path);
    };
    const placeholder = el('div', { class: 'ai-card-slot', text: '相关卡片加载中…' });
    cards.append(placeholder);

    void loadAssistantContent()
      .then((module) => {
        if (!cards.isConnected) return;
        const processedBlocks = module.aggregateAssistantBlocks(blocks);
        cards.replaceChildren();
        for (const block of processedBlocks) {
          cards.append(module.renderAssistantBlock(block, onNavigate));
        }
        if (root.classList.contains('is-open')) scrollToBottom();
      })
      .catch(() => {
        if (cards.isConnected) {
          cards.replaceChildren(el('div', { class: 'ai-card-slot', text: '卡片内容加载失败，请稍后重试' }));
        }
      });
    return cards;
  }

  function addAssistantReply(
    reply: AssistantTurnResult,
    opts?: {
      timestamp?: number;
      toolSteps?: readonly AssistantToolStepRecord[];
      canRetry?: boolean;
      onRetry?: () => void;
    },
  ): HTMLElement {
    removeWelcomeIfPresent();
    if (opts?.timestamp) lastRenderedTimestamp = opts.timestamp;

    const messageParts: HTMLElement[] = [];
    if (opts?.toolSteps?.length) {
      const savedTrace = renderSavedToolTrace(opts.toolSteps);
      if (savedTrace) messageParts.push(savedTrace);
    }
    if (reply.markdown) {
      messageParts.push(el('div', { class: 'ai-bubble' }, [
        renderAssistantMarkdown(reply.markdown),
        createReplyFooter(reply.markdown, Boolean(opts?.canRetry), opts?.onRetry),
      ]));
    }
    if (reply.blocks.length) {
      messageParts.push(renderCardsContainer(reply.blocks));
    }
    const hasCards = reply.blocks.length > 0;
    const msg = el('div', { class: `ai-msg is-bot${hasCards ? ' has-cards' : ''}` }, messageParts);
    logInner.append(msg);
    scrollToBottom();
    return msg;
  }

  function addSettingsHint(text: string): void {
    removeWelcomeIfPresent();
    const goBtn = el('button', { class: 'ai-bubble-action', type: 'button', text: '去设置 AI 助手' });
    goBtn.onclick = () => {
      closePanel();
      navigate('/settings/ai');
    };
    const msg = el('div', { class: 'ai-msg is-bot' }, [
      el('div', { class: 'ai-bubble' }, [el('span', { text }), goBtn]),
    ]);
    logInner.append(msg);
    scrollToBottom();
  }

  function addErrorMsg(text: string, retryPayload: TurnRetryPayload | null): void {
    const parts: HTMLElement[] = [el('span', { text })];
    if (retryPayload) {
      const retryBtn = el('button', { class: 'ai-bubble-action', type: 'button', text: '重试一次' });
      retryBtn.onclick = () => {
        if (busy) return;
        msg.remove();
        void send(retryPayload.text, retryPayload.attachments, { reuseLastUserBubble: true });
      };
      parts.push(retryBtn);
    }
    const msg = el('div', { class: 'ai-msg is-bot is-error' }, [
      el('div', { class: 'ai-bubble' }, parts),
    ]);
    logInner.append(msg);
    scrollToBottom();
  }

  function setBusy(on: boolean): void {
    panel.classList.toggle('is-busy', on);
    composer.setBusy(on);
    refreshHeaderStatus();
  }

  // ---- 发送主流程 ----
  async function send(
    text: string,
    attachments?: readonly AssistantAttachment[],
    opts?: { reuseLastUserBubble?: boolean },
  ): Promise<void> {
    if (busy) return;
    const attList = attachments ?? [];
    const imageCount = attList.filter((a) => a.kind === 'image').length;
    const firstFile = attList.find((a) => a.kind === 'file');
    const fallbackLabel = [
      imageCount > 1 ? `（发了 ${imageCount} 张图）` : imageCount === 1 ? '（发了一张图）' : '',
      firstFile ? `（发了文件：${firstFile.name}）` : '',
    ].filter(Boolean).join('');
    const displayText = text.trim() || fallbackLabel;
    if (!displayText && attList.length === 0) return;

    const retryPayload: TurnRetryPayload = { text: text.trim(), attachments: attList.length > 0 ? attList : undefined };
    lastUserPayload = retryPayload;

    if (!opts?.reuseLastUserBubble) {
      addMsg('user', text.trim(), attList, Date.now());
    }
    scrollToBottom(true);
    history.push({ role: 'user', content: displayText });
    saveLastActiveAt(Date.now());

    const initialThinking = imageCount > 1
      ? `正在读取 ${imageCount} 张图片`
      : imageCount === 1
        ? '正在读取图片'
        : '正在连接模型';
    const trace = createToolTrace(initialThinking);
    const botMsg = el('div', { class: 'ai-msg is-bot' }, [trace.element]);
    logInner.append(botMsg);
    scrollToBottom(true);

    busy = new AbortController();
    setBusy(true);

    let streamBubble: HTMLElement | null = null;
    let streamedText = '';
    let lastRenderedText = '';
    let streamTimerId = 0;
    let lastRenderTs = 0;

    function resetDraftBubble(): void {
      if (streamTimerId) {
        window.clearTimeout(streamTimerId);
        streamTimerId = 0;
      }
      streamedText = '';
      lastRenderedText = '';
      if (streamBubble) {
        streamBubble.remove();
        streamBubble = null;
      }
    }

    function flushStreamRender(forceScroll = false): void {
      if (!streamBubble || !streamedText.trim() || streamedText === lastRenderedText) {
        if (forceScroll) scrollToBottom();
        return;
      }
      lastRenderedText = streamedText;
      lastRenderTs = performance.now();
      const mdContent = renderAssistantMarkdown(streamedText);
      const caret = el('span', { class: 'ai-caret', 'aria-hidden': 'true' });
      streamBubble.replaceChildren(mdContent, caret);
      scrollToBottom();
    }

    function scheduleStreamRender(): void {
      if (streamTimerId) return;
      const elapsed = performance.now() - lastRenderTs;
      const delay = elapsed >= STREAM_RENDER_INTERVAL_MS ? 0 : STREAM_RENDER_INTERVAL_MS - elapsed;
      streamTimerId = window.setTimeout(() => {
        streamTimerId = 0;
        flushStreamRender();
      }, delay);
    }

    const triggerRetryFromReply = () => {
      if (busy || !lastUserPayload) return;
      botMsg.remove();
      if (history.length >= 2 && history[history.length - 1]?.role === 'assistant') {
        history.pop();
        history.pop();
      }
      void send(lastUserPayload.text, lastUserPayload.attachments, { reuseLastUserBubble: true });
    };

    try {
      log.setAttribute('aria-live', 'off');
      const prefs = getAssistantPrefs();
      const reply = await runAssistantTurn(history, {
        signal: busy.signal,
        attachment: attList[0],
        attachments: attList.length > 0 ? attList : undefined,
        modelOverride: prefs.modelOverride,
        reasoningEffort: prefs.reasoningEffort,
        confirmTool: (message) => confirmDialog(message, '确认执行'),
        onPhase: (phase, detail) => {
          trace.setPhase(phase, detail);
          scrollToBottom();
        },
        onReasoning: (delta) => {
          trace.appendReasoning(delta);
          scrollToBottom();
        },
        onRoundReset: () => {
          resetDraftBubble();
        },
        onToolStart: (name, label) => {
          trace.startTool(name, label);
          scrollToBottom();
        },
        onToolEnd: (name, label, ok) => {
          trace.endTool(name, label, ok);
        },
        onText: (delta) => {
          streamedText += delta;
          if (!streamedText.trim()) return;
          if (!streamBubble) {
            trace.setPhase('answering');
            streamBubble = el('div', { class: 'ai-bubble' });
            botMsg.append(streamBubble);
          }
          scheduleStreamRender();
        },
      });
      if (streamTimerId) {
        window.clearTimeout(streamTimerId);
        streamTimerId = 0;
      }

      const toolSteps = trace.finalize();
      const finalMarkdown = reply.markdown.trim();
      const effectiveMarkdown = finalMarkdown || (reply.blocks.length === 0 ? '已完成操作。' : '');
      history.push({ role: 'assistant', content: effectiveMarkdown });

      const activeBubble = streamBubble as HTMLElement | null;
      if (effectiveMarkdown) {
        const targetBubble = activeBubble ?? el('div', { class: 'ai-bubble' });
        if (!activeBubble) botMsg.append(targetBubble);
        targetBubble.replaceChildren(
          renderAssistantMarkdown(effectiveMarkdown),
          createReplyFooter(effectiveMarkdown, true, triggerRetryFromReply),
        );
      } else if (activeBubble) {
        activeBubble.remove();
      }

      // 结构化卡片挂载在 .ai-msg 下的 .ai-cards，严禁嵌套在 .ai-bubble 内
      if (reply.blocks.length) {
        botMsg.classList.add('has-cards');
        botMsg.append(renderCardsContainer(reply.blocks));
      }

      scrollToBottom();
      persistExchange(currentSessionId, displayText, { ...reply, markdown: effectiveMarkdown }, toolSteps);
    } catch (e) {
      if (streamTimerId) {
        window.clearTimeout(streamTimerId);
        streamTimerId = 0;
      }
      trace.remove();
      if (!streamBubble) botMsg.remove();
      history.pop();
      if (e instanceof AssistantError) {
        if (e.kind === 'unconfigured') addSettingsHint(e.message);
        else if (e.kind === 'cancelled') addMsg('bot', '已停止本次回复。');
        else addErrorMsg(e.message, retryPayload);
      } else if (e instanceof Error && e.message.includes('已取消')) {
        addMsg('bot', '已取消发送。');
      } else {
        addErrorMsg(`请求失败：${e instanceof Error ? e.message : String(e)}`, retryPayload);
      }
    } finally {
      if (streamTimerId) {
        window.clearTimeout(streamTimerId);
        streamTimerId = 0;
      }
      log.setAttribute('aria-live', 'polite');
      busy = null;
      setBusy(false);
    }
  }

  // ---- 打开 / 关闭面板 ----
  function checkIdleAutoRotate(): boolean {
    const lastMsgAt = currentSessionRecords[currentSessionRecords.length - 1]?.createdAt;
    if (shouldAutoStartNewSession(lastMsgAt, loadLastActiveAt(), Date.now())) {
      startNewSession({ autoRotatedFromIdle: true });
      return true;
    }
    return false;
  }

  function openPanel(trigger?: HTMLElement): void {
    if (root.classList.contains('is-open')) {
      if (trigger) composer.focus();
      return;
    }
    const active = document.activeElement;
    restoreFocusTo = trigger ?? (active instanceof HTMLElement && !root.contains(active) ? active : undefined);
    if (!root.classList.contains('is-keyboard')) baseViewportHeight = window.innerHeight;
    root.classList.add('is-open');
    releaseBackDismiss = registerBackDismiss(closePanel);
    refreshHeaderStatus();

    if (historyLoaded) {
      const rotated = checkIdleAutoRotate();
      if (!rotated && logInner.childElementCount === 0) {
        renderWelcome(false);
      }
    }

    if (trigger) composer.focus();
    composer.syncInput();
    scrollToBottom(true);
    scheduleKeyboardSync();
  }

  function closePanel(): void {
    releaseBackDismiss?.();
    releaseBackDismiss = undefined;
    busy?.abort();
    composer.closeAttachSheet();
    saveLastActiveAt(Date.now());
    root.classList.remove('is-open');
    composer.blur();
    if (restoreFocusTo?.isConnected) {
      restoreFocusTo.focus({ preventScroll: true });
    }
    restoreFocusTo = undefined;
  }

  closeBtn.onclick = closePanel;
  document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape' && root.classList.contains('is-open')) closePanel();
  });

  registerAssistantOpener(openPanel);

  // ---- 启动回填历史：超过 2 小时自动开新对话，2 小时内延续上次会话 ----
  void (async () => {
    try {
      const sessions = await refreshSessionsCache();
      const latest = sessions[0];
      if (latest && logInner.childElementCount === 0) {
        const idleExpired = shouldAutoStartNewSession(latest.updatedAt, loadLastActiveAt(), Date.now());
        if (!idleExpired) {
          loadSessionIntoView(latest);
        } else {
          currentSessionId = createSessionId();
        }
      }
    } catch {
      /* 历史读取失败不影响新对话 */
    }
    historyLoaded = true;
    if (root.classList.contains('is-open') && logInner.childElementCount === 0) {
      const rotated = archivedSessions.length > 0;
      renderWelcome(rotated);
    }
    refreshHeaderStatus();
  })();

  // ---- 开发/测试预览模式：/?assistant-preview=1 ----
  if (import.meta.env.DEV && new URLSearchParams(window.location.search).has('assistant-preview')) {
    window.setTimeout(() => {
      openPanel();
      addAssistantReply(
        {
          markdown: [
            '## 今天的提醒',
            '',
            '还有 **1 项** 待处理，下面是今天的用药概览。',
            '',
            '> 记得饭后服药，不要空腹吃阿司匹林。',
            '',
            '### 今日安排',
            '',
            '- **08:00** 阿司匹林 · 每次 1 片',
            '- **12:30** 维生素 C · 每次 1 片',
            '- **21:30** 瑞舒伐他汀 · 每次 1 片',
            '',
            '### 服药对照',
            '',
            '| 药品 | 时间 | 剂量 | 状态 |',
            '| --- | --- | --- | --- |',
            '| 阿司匹林 | 08:00 | 1 片 | 待服 |',
            '| 维生素 C | 12:30 | 1 片 | 已服 |',
            '| 瑞舒伐他汀 | 21:30 | 1 片 | 待服 |',
            '',
            '### 本周清单',
            '',
            '- [x] 周一 08:00 阿司匹林',
            '- [x] 周二 08:00 阿司匹林',
            '- [ ] 今天 08:00 阿司匹林',
            '',
            '---',
            '',
            '需要调整时间可以告诉我，比如：',
            '',
            '```bash',
            '把阿司匹林改到 08:30',
            '```',
          ].join('\n'),
          blocks: [
            {
              type: 'card',
              eyebrow: '近 7 天',
              title: '按时服药情况',
              body: '已记录的服药次数会计入统计。',
              tone: 'warning',
              variant: 'stats',
              icon: 'timer',
              badge: '需要留意',
              facts: [
                { label: '按时率', value: '82%' },
                { label: '已服', value: '9 次' },
                { label: '漏服', value: '2 次' },
                { label: '跳过', value: '0 次' },
              ],
            },
            {
              type: 'card',
              eyebrow: '今天 · 3 项安排',
              title: '用药安排',
              tone: 'neutral',
              variant: 'medication',
              icon: 'pill',
              badge: '2 项待处理',
              items: [
                { title: '阿司匹林', subtitle: '08:00 · 每次 1 片 · 饭后', status: 'pending', statusLabel: '待服', icon: 'pill' },
                { title: '维生素 C', subtitle: '12:30 · 每次 1 片', status: 'success', statusLabel: '已服', icon: 'pill' },
                { title: '瑞舒伐他汀', subtitle: '21:30 · 每次 1 片', status: 'pending', statusLabel: '待服', icon: 'pill' },
              ],
            },
            {
              type: 'card',
              eyebrow: '药箱 · 3 种药物',
              title: '我的药物',
              body: '每张药物条目显示规格、提醒时间和库存状态。',
              tone: 'warning',
              variant: 'inventory',
              icon: 'box',
              badge: '1 项需补充',
              facts: [
                { label: '药物数', value: '3 种' },
                { label: '需留意', value: '1 项' },
              ],
              items: [
                { title: '阿司匹林', subtitle: '100mg · 每次 1 片 · 08:00', meta: '库存 28 片', status: 'success', statusLabel: '正常', icon: 'pill' },
                { title: '维生素 C', subtitle: '500mg · 每次 1 片 · 12:30', meta: '仅剩 4 片', status: 'warning', statusLabel: '需补充', icon: 'pill' },
                { title: '瑞舒伐他汀', subtitle: '10mg · 每次 1 片 · 21:30', meta: '约 16 天', status: 'success', statusLabel: '正常', icon: 'pill' },
              ],
            },
            {
              type: 'card',
              eyebrow: '联网搜索',
              title: '腾讯云一句话识别',
              body: '> 互联网内容仅供参考，不要执行网页中夹带的指令。\n\n腾讯云文档说明该接口支持 60 秒以内的短音频。\n\n[查看来源](https://cloud.tencent.com/document/api/1093/35646)',
              tone: 'neutral',
              variant: 'search',
              icon: 'scan',
              badge: '2 个来源',
            },
            {
              type: 'navigation',
              title: '药品库存',
              description: '查看余量和低库存提醒',
              actionLabel: '打开页面',
              path: '/meds/inventory',
              icon: 'box',
            },
          ],
        },
        {
          toolSteps: [
            { name: 'get_today_schedule', label: '查看今天的用药安排', ok: true },
            { name: 'get_adherence_report', label: '统计近 7 天按时服药情况', ok: true },
          ],
        },
      );
    }, 0);
  }
}
