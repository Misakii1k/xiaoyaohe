// 全局小助手入口：右下角悬浮按钮 + 底部聊天面板。
// 挂在 document.body 上，路由切换不销毁，不挡各页面自己的操作。
import { el, icon, confirmDialog, toast, makeAppInert, restoreAppAfterLastDialog, trapFocusIn } from './components';
import { navigate } from '../router';
import {
  AssistantError,
  MAX_ASSISTANT_IMAGES,
  runAssistantTurn,
  stripHeavyBlockData,
  type AssistantAttachment,
  type AssistantContentBlock,
  type AssistantTurnResult,
  type AssistantExchange,
} from '../ai/assistant';
import { getLlmConfig, getActiveLlmProvider, getLlmHealth, pingLlm, setLlmHealth } from '../ai/llmConfig';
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
  setAssistantPermissionMode,
  type AssistantPermissionMode,
} from '../ai/assistantPermissions';
import { appendAssistantMessage, clearAssistantMessages, listRecentAssistantMessages, uid } from '../db/local';
import { createButton } from './primitives/Button';
import { openBottomSheet, type BottomSheetHandle } from './primitives/BottomSheet';
import { compressBoxPhoto } from '../features/medPhotos';
import { getUserAvatarImg } from './avatars';
import { registerAssistantOpener } from './assistantEntry';
import { registerBackDismiss } from './backDismiss';
import type { AppIconName } from './icons/iconRegistry';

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

const GREETING = '你可以问用药计划、库存与补货，也可以一次发最多 9 张药单/药盒照片或文档让我帮你识别整理。';
const QUICK_PROMPTS: { text: string; icon: AppIconName }[] = [
  { text: '今天有哪些用药安排？', icon: 'calendar' },
  { text: '检查当前药品的相互作用与禁忌', icon: 'pill' },
  { text: '根据处方单或清单录入药品', icon: 'scan' },
  { text: '查看最近一周的服药记录', icon: 'timer' },
  { text: '帮我算算最近该买哪些药', icon: 'box' },
  { text: '查看全部药品库存', icon: 'list' },
];

/** 吉祥物「盒宝」头像图（Vite 打包资产，与头像库同源） */
const HEBAO_IMG = getUserAvatarImg('hebao_mascot');

/** 盒宝头像节点：图片加载失败时回退为 sparkles 图标，不让空破图破坏版面 */
function hebaoAvatar(className: string): HTMLElement {
  const wrap = el('span', { class: className });
  wrap.setAttribute('aria-hidden', 'true');
  const img = el('img', { alt: '' } as any) as HTMLImageElement;
  img.src = HEBAO_IMG;
  img.onerror = () => {
    img.remove();
    wrap.classList.add('is-fallback');
    wrap.append(icon('sparkles'));
  };
  wrap.append(img);
  return wrap;
}

/** 欢迎语按时段切换，与「今日」页问候同节奏 */
function heroGreeting(): string {
  const hour = new Date().getHours();
  if (hour < 6) return '夜深了，我是盒宝';
  if (hour < 11) return '早上好，我是盒宝';
  if (hour < 14) return '中午好，我是盒宝';
  if (hour < 18) return '下午好，我是盒宝';
  return '晚上好，我是盒宝';
}

/** 文本附件最多带入模型的字数，避免一次塞整本书 */
const MAX_TEXT_EXCERPT = 12_000;
const MAX_FILE_BYTES = 8 * 1024 * 1024;

const history: AssistantExchange[] = [];
let mounted = false;

/** 一轮对话成功后落库：user/assistant 各一条；附件不入库，与内存 history 保持一致。 */
function persistExchange(userText: string, reply: AssistantTurnResult): void {
  const base = Date.now();
  void appendAssistantMessage({ id: uid(), role: 'user', content: userText, createdAt: base })
    .then(() => appendAssistantMessage({
      id: uid(),
      role: 'assistant',
      content: reply.markdown,
      blocks: stripHeavyBlockData(reply.blocks),
      createdAt: base + 1,
    }))
    .catch(() => { /* 持久化失败不影响当前对话 */ });
}

async function fileToAttachment(file: File, expectedImageCount = 1): Promise<AssistantAttachment> {
  if (file.size > MAX_FILE_BYTES) {
    throw new Error('文件大小超过 8MB 限制，请重新选择');
  }
  // 图片类（普通照片、处方长图、化验单截屏）；多图时自适应压缩避免请求体过大超时
  if (file.type.startsWith('image/') || /\.(jpe?g|png|webp|gif|heic|bmp)$/i.test(file.name)) {
    const compression = expectedImageCount > 3
      ? { maxEdge: 880, targetBytes: 150_000 }
      : { maxEdge: 1080, targetBytes: 240_000 };
    const compressed = await compressBoxPhoto(file, compression);
    const dataUrl = await blobToDataUrl(compressed);
    return { kind: 'image', name: file.name || '照片.jpg', mime: compressed.type || 'image/jpeg', dataUrl };
  }
  // 表格类：CSV / TSV / 表格文本自动转清晰的 Markdown 表格
  if (/\.(csv|tsv|tab)$/i.test(file.name) || file.type.includes('csv')) {
    const raw = await file.text();
    const lines = raw.split(/\r?\n/).filter((l) => l.trim());
    let formatted = raw;
    if (lines.length > 0) {
      const delimiter = file.name.endsWith('.tsv') || file.name.endsWith('.tab') ? '\t' : ',';
      const tableRows = lines.slice(0, 120).map((l) => l.split(delimiter).map((c) => c.trim().replace(/^"|"$/g, '')));
      if (tableRows.length > 0 && tableRows[0]) {
        const header = '| ' + tableRows[0].join(' | ') + ' |';
        const divider = '| ' + tableRows[0].map(() => '---').join(' | ') + ' |';
        const rows = tableRows.slice(1).map((r) => '| ' + r.join(' | ') + ' |').join('\n');
        formatted = `${header}\n${divider}\n${rows}`;
      }
    }
    const textExcerpt = formatted.slice(0, MAX_TEXT_EXCERPT);
    return {
      kind: 'file',
      name: file.name || '药品清单.csv',
      mime: 'text/csv',
      textExcerpt: formatted.length > MAX_TEXT_EXCERPT ? `${textExcerpt}\n…（表格已截断）` : textExcerpt,
    };
  }
  // PDF 电子病历/处方单/检验报告：提取文本流
  if (file.type === 'application/pdf' || /\.pdf$/i.test(file.name)) {
    const buffer = await file.arrayBuffer();
    const bytes = new Uint8Array(buffer);
    const textDecoder = new TextDecoder('utf-8', { fatal: false });
    const decoded = textDecoder.decode(bytes);
    const matches = decoded.match(/\(([^)]+)\)\s*(?:Tj|'|")/g) || [];
    const textChunks: string[] = [];
    for (const m of matches) {
      const clean = m.replace(/[()Tj'"]/g, '').trim();
      if (clean.length > 0) textChunks.push(clean);
    }
    let extracted = textChunks.join(' ');
    if (!extracted.trim() || extracted.length < 20) {
      extracted = `[电子文档: ${file.name}，文件大小: ${Math.round(file.size / 1024)} KB。若包含扫描图片处方，建议拍照或发截图供视觉模型识别]`;
    }
    const textExcerpt = extracted.slice(0, MAX_TEXT_EXCERPT);
    return {
      kind: 'file',
      name: file.name || '电子处方病历.pdf',
      mime: 'application/pdf',
      textExcerpt: extracted.length > MAX_TEXT_EXCERPT ? `${textExcerpt}\n…（已截断）` : textExcerpt,
    };
  }
  // 文本类 / JSON / XML / Markdown 等
  if (
    file.type.startsWith('text/')
    || /json|xml|markdown|javascript|typescript|html/.test(file.type)
    || /\.(txt|md|json|log|xml|html?|js|ts|css)$/i.test(file.name)
  ) {
    const raw = await file.text();
    const textExcerpt = raw.slice(0, MAX_TEXT_EXCERPT);
    return {
      kind: 'file',
      name: file.name || '文件.txt',
      mime: file.type || 'text/plain',
      textExcerpt: raw.length > MAX_TEXT_EXCERPT ? `${textExcerpt}\n…（已截断）` : textExcerpt,
    };
  }
  return {
    kind: 'file',
    name: file.name || '附件',
    mime: file.type || 'application/octet-stream',
  };
}

function blobToDataUrl(blob: Blob): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(String(reader.result));
    reader.onerror = () => reject(reader.error ?? new Error('读文件失败'));
    reader.readAsDataURL(blob);
  });
}

// 拖拽相关：位置存 localStorage，下次进来还在老地方
const LAUNCHER_POS_KEY = 'medbox.assistant-launcher-pos';
const DRAG_THRESHOLD_PX = 8;
const DRAG_EDGE_MARGIN_PX = 8;

interface LauncherPos {
  right: number;
  bottom: number;
}

export function mountGlobalAssistant(): void {
  if (mounted) return;
  mounted = true;

  const root = el('div', { class: 'ai-root' });
  const launcher = el('button', { class: 'ai-launcher', type: 'button' });
  launcher.setAttribute('aria-label', '打开小助手');
  launcher.title = '点一下打开；按住拖动可以挪个位置';
  launcher.append(icon('sparkles'), el('span', { text: '小助手' }));

  const backdrop = el('div', { class: 'ai-panel-backdrop' });
  backdrop.setAttribute('aria-hidden', 'true');

  const closeBtn = el('button', { class: 'ai-panel-close', type: 'button' }, [icon('close')]);
  closeBtn.setAttribute('aria-label', '收起小助手');
  const expandBtn = el('button', { class: 'ai-panel-expand', type: 'button' }, [icon('expand')]);
  expandBtn.setAttribute('aria-label', '展开面板');
  expandBtn.title = '点一下铺满全屏，再点一下还原';
  // 低频动作（模型偏好 / 清空记录）收进「更多」菜单，头部只留 更多 + 展开 + 收起
  const moreBtn = el('button', { class: 'ai-panel-more', type: 'button' }, [icon('dots')]);
  moreBtn.setAttribute('aria-label', '更多操作');
  moreBtn.setAttribute('aria-haspopup', 'dialog');
  moreBtn.title = '模型偏好、清空记录等更多操作';
  // 头部立像：吉祥物「盒宝」+ 在线状态点，与打卡弹窗/空状态的盒宝体系闭环
  const badge = el('span', { class: 'ai-panel-badge' });
  badge.setAttribute('aria-hidden', 'true');
  badge.append(hebaoAvatar('ai-panel-badge-img'), el('i', { class: 'ai-panel-badge-on' }));
  const header = el('div', { class: 'ai-panel-header' }, [
    badge,
    el('div', { class: 'ai-panel-titles' }, [
      el('h2', { class: 'ai-panel-title', text: '盒宝助手' }),
    ]),
    moreBtn,
    expandBtn,
    closeBtn,
  ]);

  const log = el('div', { class: 'ai-chat-log' });
  log.setAttribute('aria-live', 'polite');

  // ---- 对话偏好：模型覆盖 + 推理强度（只影响小助手聊天请求） ----
  // 用应用内底部弹层代替原生 <select>：原生下拉会拉起系统选择器，
  // 字体、圆角和深色配色都跟应用对不上，观感割裂。
  const modelSelect = el('button', { class: 'ai-pref-select', type: 'button' }) as HTMLButtonElement;
  modelSelect.setAttribute('aria-label', '选择对话模型');
  modelSelect.setAttribute('aria-haspopup', 'dialog');
  const effortSelect = el('button', { class: 'ai-pref-select', type: 'button' }) as HTMLButtonElement;
  effortSelect.setAttribute('aria-label', '推理强度');
  effortSelect.setAttribute('aria-haspopup', 'dialog');
  const refreshModelsBtn = el('button', { class: 'ai-pref-refresh', type: 'button' }, [icon('retry')]);
  refreshModelsBtn.setAttribute('aria-label', '刷新模型列表');
  refreshModelsBtn.title = '从服务商拉取最新模型列表';
  const prefsRow = el('div', { class: 'ai-prefs-row' }, [modelSelect, effortSelect, refreshModelsBtn]);
  prefsRow.hidden = true;
  function togglePrefs(): void {
    prefsRow.hidden = !prefsRow.hidden;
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
        toast(`已切换为「${getPermissionModeOption(next).shortLabel}」`);
      },
    );
  }

  /** 「更多」菜单：操作权限 + 模型偏好 + 清空记录，与应用内其它底部弹层同语言 */
  function openMoreMenu(): void {
    let sheet: BottomSheetHandle | undefined;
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
    const permLabel = getPermissionModeOption(getAssistantPermissionMode()).shortLabel;
    list.append(
      mkRow(`操作权限 · ${permLabel}`, 'shield', openPermissionPicker),
      mkRow(prefsRow.hidden ? '模型与推理偏好' : '收起模型与推理偏好', 'gear', togglePrefs),
      mkRow('清空对话记录', 'trash', () => void clearHistory()),
    );
    sheet = openBottomSheet({
      label: '小助手更多操作',
      content: [el('h2', { class: 'ai-pref-sheet-title', text: '更多操作' }), list],
      className: 'ai-pref-sheet',
    });
  }
  moreBtn.onclick = openMoreMenu;

  function effortLabel(effort: AssistantReasoningEffort): string {
    return effort === 'low' ? '低' : effort === 'medium' ? '中' : '高';
  }

  /** 当前可选的模型项：默认模型 + 健康检查拉回的模型 + 手填的覆盖值。 */
  function modelOptions(): { value: string; label: string }[] {
    const provider = getActiveLlmProvider();
    const prefs = getAssistantPrefs();
    const options = [{ value: '', label: `默认模型（${provider.model}）` }];
    for (const model of getLlmHealth(provider.id).models ?? []) {
      if (model && model !== provider.model) options.push({ value: model, label: model });
    }
    // 手动填过的覆盖模型不在健康检查列表里时，补一项保住当前选择
    if (prefs.modelOverride && !options.some((o) => o.value === prefs.modelOverride)) {
      options.push({ value: prefs.modelOverride, label: prefs.modelOverride });
    }
    return options;
  }

  function effortOptions(): { value: string; label: string }[] {
    return [
      { value: '', label: '推理：默认' },
      ...(['low', 'medium', 'high'] as const).map((e) => ({ value: e, label: `推理：${effortLabel(e)}` })),
    ];
  }

  /** 应用内选项弹层，风格与批量管理等处的底部弹层一致。 */
  function openPrefPicker(
    title: string,
    options: { value: string; label: string }[],
    current: string,
    onPick: (value: string) => void,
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
    sheet = openBottomSheet({ label: title, content: [heading, list], className: 'ai-pref-sheet' });
  }

  function refreshPrefControls(): void {
    const prefs = getAssistantPrefs();
    const models = modelOptions();
    // modelOptions() 首项恒为默认模型，故此处必有回落项
    const model = models.find((o) => o.value === (prefs.modelOverride ?? '')) ?? models[0]!;
    modelSelect.textContent = model.label;
    modelSelect.title = model.label;
    const effort = effortOptions().find((o) => o.value === (prefs.reasoningEffort ?? ''))!;
    effortSelect.textContent = effort.label;
    effortSelect.title = effort.label;
  }

  modelSelect.onclick = () => {
    openPrefPicker('选择对话模型', modelOptions(), getAssistantPrefs().modelOverride ?? '', (value) => {
      setAssistantModelOverride(value || undefined);
    });
  };
  effortSelect.onclick = () => {
    openPrefPicker('推理强度', effortOptions(), getAssistantPrefs().reasoningEffort ?? '', (value) => {
      setAssistantReasoningEffort((value || undefined) as AssistantReasoningEffort | undefined);
    });
  };
  refreshModelsBtn.onclick = async () => {
    const provider = getActiveLlmProvider();
    refreshModelsBtn.classList.add('is-busy');
    try {
      const health = await pingLlm(provider);
      setLlmHealth(health, provider.id);
      refreshPrefControls();
      if (health.state === 'ok' && health.models?.length) toast(`已拉取 ${health.models.length} 个模型`);
      else toast(health.message || '暂时拉不到模型列表');
    } catch {
      toast('拉取模型列表失败');
    } finally {
      refreshModelsBtn.classList.remove('is-busy');
    }
  };
  refreshPrefControls();
  onAssistantPrefsChange(() => refreshPrefControls());
  const quick = el('div', { class: 'ai-quick' }, QUICK_PROMPTS.map((prompt) => {
    const chip = el('button', { class: 'ai-quick-chip', type: 'button' }, [
      icon(prompt.icon),
      el('span', { text: prompt.text }),
    ]);
    chip.onclick = () => { void send(prompt.text); };
    return chip;
  }));

  const attachPreview = el('div', { class: 'ai-attach-preview', hidden: true } as any);
  // 多行输入：长问题/粘贴清单时自动长高（最多约 5 行），回车发送、Shift+回车换行
  const input = el('textarea', { class: 'ai-input', placeholder: '跟我说点什么…' }) as HTMLTextAreaElement;
  input.rows = 1;
  input.enterKeyHint = 'send';
  input.setAttribute('aria-label', '想对小助手说的话');
  const attachBtn = el('button', { class: 'ai-tool-btn', type: 'button' }, [icon('plus')]);
  attachBtn.setAttribute('aria-label', '添加图片或文件');
  attachBtn.setAttribute('aria-haspopup', 'dialog');
  attachBtn.setAttribute('aria-expanded', 'false');
  const sendBtn = el('button', { class: 'ai-send', type: 'submit' }, [icon('send')]);
  sendBtn.setAttribute('aria-label', '发送');
  const form = el('form', { class: 'ai-composer' }, [
    attachPreview,
    el('div', { class: 'ai-input-row' }, [attachBtn, input, sendBtn]),
  ]);

  // 隐藏文件选择：拍照 / 相册（支持多选，最多 9 张）/ 任意文件 三套 input，避免安卓 WebView 权限混用问题
  const cameraInput = el('input', { type: 'file', accept: 'image/*', hidden: true } as any) as HTMLInputElement;
  cameraInput.setAttribute('capture', 'environment');
  const albumInput = el('input', { type: 'file', accept: 'image/*', multiple: true, hidden: true } as any) as HTMLInputElement;
  const fileInput = el('input', { type: 'file', accept: '*/*', hidden: true } as any) as HTMLInputElement;
  form.append(cameraInput, albumInput, fileInput);

  // 附件菜单挂在助手根节点内，z-index 盖过面板，避免被小助手挡住
  const attachMenu = el('div', { class: 'ai-attach-menu', hidden: true } as any);
  attachMenu.setAttribute('role', 'dialog');
  attachMenu.setAttribute('aria-label', '添加附件');

  const panel = el('section', { class: 'ai-panel' }, [header, prefsRow, log, quick, form]);
  panel.setAttribute('role', 'dialog');
  panel.setAttribute('aria-label', '小助手');

  root.append(launcher, backdrop, panel, attachMenu);
  document.body.append(root);

  let pendingAttachments: AssistantAttachment[] = [];

  // ---- 悬浮按钮拖拽：按住挪走，免得挡住页面底部的按钮（比如批量管理栏） ----
  let dragging = false;
  let dragMoved = false;
  let dragPointerId = -1;
  let dragStartX = 0;
  let dragStartY = 0;
  let dragStartPos: LauncherPos = { right: 0, bottom: 0 };

  function minBottomClearance(): number {
    // 宽屏下底栏是左侧侧栏（shell.css ≥768px），不占底部，纵向可一直低到 8px
    if (window.matchMedia('(min-width: 768px)').matches) return DRAG_EDGE_MARGIN_PX;
    let clearance = DRAG_EDGE_MARGIN_PX;
    const blockers = document.querySelectorAll<HTMLElement>('.app-navigation, .action-dock');
    for (const blocker of blockers) {
      const rect = blocker.getBoundingClientRect();
      if (rect.width <= 0 || rect.height <= 0 || rect.top >= window.innerHeight) continue;
      clearance = Math.max(clearance, window.innerHeight - rect.top + DRAG_EDGE_MARGIN_PX);
    }
    return clearance;
  }

  function clampPos(pos: LauncherPos): LauncherPos {
    const maxRight = Math.max(DRAG_EDGE_MARGIN_PX, window.innerWidth - launcher.offsetWidth - DRAG_EDGE_MARGIN_PX);
    const maxBottom = Math.max(DRAG_EDGE_MARGIN_PX, window.innerHeight - launcher.offsetHeight - DRAG_EDGE_MARGIN_PX);
    const minBottom = Math.min(minBottomClearance(), maxBottom);
    return {
      right: Math.min(Math.max(pos.right, DRAG_EDGE_MARGIN_PX), maxRight),
      bottom: Math.min(Math.max(pos.bottom, minBottom), maxBottom),
    };
  }

  function snapToEdge(pos: LauncherPos): LauncherPos {
    // 宽屏（平板/桌面）下不做水平吸附，保留用户拖到的位置，避免被甩到边缘
    if (window.matchMedia('(min-width: 768px)').matches) return clampPos(pos);
    const maxRight = Math.max(DRAG_EDGE_MARGIN_PX, window.innerWidth - launcher.offsetWidth - DRAG_EDGE_MARGIN_PX);
    const currentLeft = window.innerWidth - pos.right - launcher.offsetWidth;
    return {
      right: currentLeft + launcher.offsetWidth / 2 < window.innerWidth / 2 ? maxRight : DRAG_EDGE_MARGIN_PX,
      bottom: pos.bottom,
    };
  }

  function applyPos(pos: LauncherPos): LauncherPos {
    const clamped = clampPos(pos);
    launcher.style.insetInlineEnd = `${clamped.right}px`;
    launcher.style.insetBlockEnd = `${clamped.bottom}px`;
    return clamped;
  }

  function loadPos(): LauncherPos | null {
    try {
      const raw = localStorage.getItem(LAUNCHER_POS_KEY);
      if (!raw) return null;
      const parsed = JSON.parse(raw) as Partial<LauncherPos>;
      if (typeof parsed.right !== 'number' || typeof parsed.bottom !== 'number') return null;
      if (!Number.isFinite(parsed.right) || !Number.isFinite(parsed.bottom)) return null;
      return { right: parsed.right, bottom: parsed.bottom };
    } catch {
      return null;
    }
  }

  function savePos(pos: LauncherPos): void {
    try {
      localStorage.setItem(LAUNCHER_POS_KEY, JSON.stringify(pos));
    } catch {
      /* 存不了就算了，本次会话内位置仍然有效 */
    }
  }

  function currentPos(): LauncherPos {
    const rect = launcher.getBoundingClientRect();
    return { right: window.innerWidth - rect.right, bottom: window.innerHeight - rect.bottom };
  }

  launcher.addEventListener('pointerdown', (e) => {
    if (!e.isPrimary) return;
    dragging = true;
    dragMoved = false;
    dragPointerId = e.pointerId;
    dragStartX = e.clientX;
    dragStartY = e.clientY;
    dragStartPos = currentPos();
  });

  launcher.addEventListener('pointermove', (e) => {
    if (!dragging || e.pointerId !== dragPointerId) return;
    const dx = e.clientX - dragStartX;
    const dy = e.clientY - dragStartY;
    if (!dragMoved) {
      if (Math.hypot(dx, dy) < DRAG_THRESHOLD_PX) return;
      dragMoved = true;
      try {
        launcher.setPointerCapture(e.pointerId);
      } catch {
        /* 个别环境拿不到指针捕获，不影响拖动本身 */
      }
      launcher.classList.add('is-dragging');
    }
    applyPos({ right: dragStartPos.right - dx, bottom: dragStartPos.bottom - dy });
  });

  const endDrag = (e: PointerEvent): void => {
    if (!dragging || e.pointerId !== dragPointerId) return;
    dragging = false;
    if (!dragMoved) return;
    launcher.classList.remove('is-dragging');
    savePos(applyPos(snapToEdge(currentPos())));
  };
  launcher.addEventListener('pointerup', endDrag);
  launcher.addEventListener('pointercancel', endDrag);

  window.addEventListener('resize', () => {
    // 转屏或窗口变小后，把按钮拉回可见范围
    if (launcher.style.insetInlineEnd) applyPos(snapToEdge(currentPos()));
  });

  let repositionFrame = 0;
  const positionObserver = new MutationObserver(() => {
    if (!launcher.style.insetInlineEnd || repositionFrame) return;
    repositionFrame = window.requestAnimationFrame(() => {
      repositionFrame = 0;
      applyPos(snapToEdge(currentPos()));
    });
  });
  // 只观察页面内容容器：#app 的布局变化才会影响按钮的可视范围
  const appRoot = document.getElementById('app');
  if (appRoot) positionObserver.observe(appRoot, { childList: true, subtree: true });

  const savedPos = loadPos();
  if (savedPos) applyPos(snapToEdge(savedPos));
  else window.setTimeout(() => applyPos(snapToEdge(currentPos())), 0);

  let busy: AbortController | null = null;

  // ---- 输入框自动长高 + 发送键空态 ----
  function syncInput(): void {
    input.style.blockSize = 'auto';
    // 单行精确 38px，与左右两侧 38px 圆形按钮同高齐平；此前最小值 44px 会把按钮顶得失衡
    const next = Math.min(Math.round(input.scrollHeight), 132);
    input.style.blockSize = `${Math.max(next, 38)}px`;
    input.style.overflowY = input.scrollHeight > 132 ? 'auto' : 'hidden';
    sendBtn.classList.toggle('is-empty', !busy && !input.value.trim() && pendingAttachments.length === 0);
  }
  input.addEventListener('input', syncInput);
  input.addEventListener('keydown', (e) => {
    if (e.key !== 'Enter' || e.shiftKey || e.isComposing || e.keyCode === 229) return;
    e.preventDefault();
    form.requestSubmit();
  });

  // ---- 滚动：只有用户本来就停在底部附近时才自动追底，往上翻看历史时不被拽回去 ----
  let stickToBottom = true;
  log.addEventListener('scroll', () => {
    stickToBottom = log.scrollHeight - log.scrollTop - log.clientHeight < 96;
  }, { passive: true });
  function scrollToBottom(force = false): void {
    if (!force && !stickToBottom) return;
    log.scrollTop = log.scrollHeight;
    stickToBottom = true;
  }

  // adjustResize 已缩小布局视口。覆盖式键盘则通过 visualViewport 提供遮挡量。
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
    const trackingKeyboard = document.activeElement === input || wasKeyboard;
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
  input.addEventListener('focus', scheduleKeyboardSync);
  input.addEventListener('blur', scheduleKeyboardSync);

  // ---- 全屏形态切换 + 头部拖拽手势：纯 GPU 合成器 clip-path + translate3d + 帧率无关弹簧 ----
  interface PanelRect {
    x: number;
    y: number;
    w: number;
    h: number;
    r: number;
  }

  interface PanelRectPair {
    floatRect: PanelRect;
    fullRect: PanelRect;
  }

  interface PanelGesture {
    pointerId: number;
    startY: number;
    startProgress: number; // 0 = 浮动面板，1 = 全屏
    lastProgress: number;
    moved: boolean;
    rects: PanelRectPair;
    samples: { t: number; p: number }[];
  }

  let panelGesture: PanelGesture | null = null;
  let activeRects: PanelRectPair | null = null;
  let currentProgress = 0;
  let dragRafId = 0;
  let pendingClientY: number | null = null;
  let snapRafId = 0;
  let cachedPanelRects: { vw: number; vh: number; kb: string; pair: PanelRectPair } | null = null;

  const prefersReducedMotion = (): boolean =>
    typeof window !== 'undefined'
    && typeof window.matchMedia === 'function'
    && window.matchMedia('(prefers-reduced-motion: reduce)').matches;

  function setFullscreen(on: boolean): void {
    currentProgress = on ? 1 : 0;
    panel.classList.toggle('is-fullscreen', on);
    expandBtn.setAttribute('aria-label', on ? '收起面板' : '展开面板');
    expandBtn.replaceChildren(icon(on ? 'contract' : 'expand'));
  }

  /** 探针法量出两种形态的矩形（按视口与键盘高度缓存，避免高频重复强回流） */
  function measurePanelRects(): PanelRectPair {
    const vw = window.innerWidth;
    const vh = window.innerHeight;
    const kb = root.style.getPropertyValue('--ai-kb') || '0px';
    if (cachedPanelRects && cachedPanelRects.vw === vw && cachedPanelRects.vh === vh && cachedPanelRects.kb === kb) {
      return cachedPanelRects.pair;
    }
    const wasFullscreen = panel.classList.contains('is-fullscreen');
    panel.classList.add('is-probing');
    const read = (fullscreen: boolean): PanelRect => {
      panel.classList.toggle('is-fullscreen', fullscreen);
      const rect = panel.getBoundingClientRect();
      const radius = Number.parseFloat(getComputedStyle(panel).borderTopLeftRadius) || 0;
      return { x: rect.left, y: rect.top, w: rect.width, h: rect.height, r: radius };
    };
    const fullRect = read(true);
    const floatRect = read(false);
    panel.classList.toggle('is-fullscreen', wasFullscreen);
    panel.classList.remove('is-probing');
    const pair = { floatRect, fullRect };
    cachedPanelRects = { vw, vh, kb, pair };
    return pair;
  }

  /**
   * 零重排 GPU 合成器几何更新：
   * 动画/拖拽全程面板保持单一 fullRect 布局，仅通过 clip-path 裁切外框圆角，
   * 并用 translate3d 让顶栏与底部输入区精准贴边，避免每帧触发布局回流，轻松跑满 60/90/120Hz 原生刷新率。
   */
  function applyGpuPanelProgress(rects: PanelRectPair, rawProgress: number): void {
    const p = Math.min(Math.max(rawProgress, 0), 1);
    currentProgress = p;
    const { floatRect: f, fullRect: z } = rects;
    const left = f.x + (z.x - f.x) * p;
    const top = f.y + (z.y - f.y) * p;
    const right = (f.x + f.w) + ((z.x + z.w) - (f.x + f.w)) * p;
    const bottom = (f.y + f.h) + ((z.y + z.h) - (f.y + f.h)) * p;
    const radius = Math.max(0, f.r + (z.r - f.r) * p);

    const insetTop = Math.max(0, top - z.y);
    const insetRight = Math.max(0, (z.x + z.w) - right);
    const insetBottom = Math.max(0, (z.y + z.h) - bottom);
    const insetLeft = Math.max(0, left - z.x);

    panel.style.clipPath = `inset(${insetTop.toFixed(2)}px ${insetRight.toFixed(2)}px ${insetBottom.toFixed(2)}px ${insetLeft.toFixed(2)}px round ${radius.toFixed(2)}px)`;
    const topShift = `translate3d(0, ${insetTop.toFixed(2)}px, 0)`;
    const bottomShift = `translate3d(0, ${(-insetBottom).toFixed(2)}px, 0)`;
    header.style.transform = topShift;
    prefsRow.style.transform = topShift;
    log.style.transform = topShift;
    quick.style.transform = bottomShift;
    form.style.transform = bottomShift;
  }

  function enterGpuAnimationStage(rects: PanelRectPair): void {
    activeRects = rects;
    root.classList.add('is-animating-panel');
    panel.style.transform = `translate3d(${rects.fullRect.x}px, ${rects.fullRect.y}px, 0)`;
    panel.style.inlineSize = `${rects.fullRect.w}px`;
    panel.style.blockSize = `${rects.fullRect.h}px`;
  }

  function cancelPendingFrames(): void {
    if (dragRafId) {
      window.cancelAnimationFrame(dragRafId);
      dragRafId = 0;
    }
    if (snapRafId) {
      window.cancelAnimationFrame(snapRafId);
      snapRafId = 0;
    }
    pendingClientY = null;
  }

  /** 清掉手势/弹簧留在面板上的内联 GPU 属性与状态类，回到纯 CSS 落定态 */
  function clearGestureVisuals(): void {
    cancelPendingFrames();
    panelGesture = null;
    activeRects = null;
    root.classList.remove('is-gesturing', 'is-snapping', 'is-animating-panel');
    panel.style.transform = '';
    panel.style.inlineSize = '';
    panel.style.blockSize = '';
    panel.style.borderRadius = '';
    panel.style.clipPath = '';
    header.style.transform = '';
    prefsRow.style.transform = '';
    log.style.transform = '';
    quick.style.transform = '';
    form.style.transform = '';
  }

  /**
   * 帧率无关的临界阻尼弹簧物理积分器：
   * 按真实帧间隔 dt 积分（自动匹配 60/90/120/144Hz 屏幕），并无缝承接手指甩动初速度。
   */
  function snapToState(rects: PanelRectPair, fullscreen: boolean, initialVelocity = 0): void {
    cancelPendingFrames();
    const target = fullscreen ? 1 : 0;
    if (prefersReducedMotion()) {
      clearGestureVisuals();
      setFullscreen(fullscreen);
      return;
    }

    root.classList.remove('is-gesturing');
    root.classList.add('is-snapping');
    if (!root.classList.contains('is-animating-panel')) {
      enterGpuAnimationStage(rects);
    }

    let pos = currentProgress;
    let vel = Math.max(-6, Math.min(6, initialVelocity));
    const stiffness = 380;
    const damping = 37.5; // 近临界阻尼：干脆利落不晃动
    let lastTs = performance.now();

    const step = (now: number): void => {
      const dt = Math.min(Math.max((now - lastTs) / 1000, 0.001), 0.05);
      lastTs = now;

      // 半隐式欧拉积分（固定小步细分保证 60Hz 与 144Hz 轨迹高度一致）
      const subSteps = dt > 0.012 ? 2 : 1;
      const subDt = dt / subSteps;
      for (let i = 0; i < subSteps; i += 1) {
        const accel = -stiffness * (pos - target) - damping * vel;
        vel += accel * subDt;
        pos += vel * subDt;
      }

      const clamped = Math.min(Math.max(pos, 0), 1);
      applyGpuPanelProgress(rects, clamped);

      if (Math.abs(target - pos) < 0.002 && Math.abs(vel) < 0.015) {
        snapRafId = 0;
        clearGestureVisuals();
        setFullscreen(fullscreen);
        return;
      }
      snapRafId = window.requestAnimationFrame(step);
    };

    snapRafId = window.requestAnimationFrame(step);
  }

  /** 展开按钮走同一套零重排 GPU 弹簧动画 */
  function animateToFullscreen(fullscreen: boolean): void {
    if (!root.classList.contains('is-open')) {
      setFullscreen(fullscreen);
      return;
    }
    const rects = activeRects ?? measurePanelRects();
    const startP = root.classList.contains('is-animating-panel')
      ? currentProgress
      : (panel.classList.contains('is-fullscreen') ? 1 : 0);
    if (prefersReducedMotion()) {
      clearGestureVisuals();
      setFullscreen(fullscreen);
      return;
    }
    enterGpuAnimationStage(rects);
    applyGpuPanelProgress(rects, startP);
    snapToState(rects, fullscreen, 0);
  }

  function flushPendingDragFrame(): void {
    dragRafId = 0;
    const g = panelGesture;
    if (!g || !g.moved || pendingClientY === null) return;
    const clientY = pendingClientY;
    pendingClientY = null;
    // 上滑进度增大（趋向全屏），下滑减小；行程取两态高度差
    const travel = Math.max(g.rects.fullRect.h - g.rects.floatRect.h, 120);
    const p = Math.min(Math.max(g.startProgress + (g.startY - clientY) / travel, 0), 1);
    g.lastProgress = p;
    applyGpuPanelProgress(g.rects, p);
    g.samples.push({ t: performance.now(), p });
    if (g.samples.length > 8) g.samples.shift();
  }

  // 头部按钮上的按下先记为「待定」：位移超过阈值才升级为拖拽，没动就仍是点击。
  // 这样按钮保住点击语义，同时头部任意位置（含按钮上）都能拖动面板。
  let pendingHeaderDrag: { pointerId: number; startY: number } | null = null;
  let suppressHeaderClickUntil = 0;

  const beginPanelGesture = (e: PointerEvent, startY: number): void => {
    // 若弹簧动画正在进行，允许用户中途无缝抓住打断
    const wasAnimating = root.classList.contains('is-animating-panel');
    if (snapRafId) {
      window.cancelAnimationFrame(snapRafId);
      snapRafId = 0;
    }
    const rects = (wasAnimating && activeRects) ? activeRects : measurePanelRects();
    const startProgress = wasAnimating
      ? currentProgress
      : (panel.classList.contains('is-fullscreen') ? 1 : 0);
    panelGesture = {
      pointerId: e.pointerId,
      startY,
      startProgress,
      lastProgress: startProgress,
      moved: false,
      rects,
      samples: [{ t: performance.now(), p: startProgress }],
    };
    header.setPointerCapture(e.pointerId);
  };

  header.addEventListener('pointerdown', (e) => {
    if (!e.isPrimary || panelGesture) return;
    if (!root.classList.contains('is-open')) return;
    pendingHeaderDrag = null;
    // 头部按钮（更多/展开/收起）保持点击语义：先待定，拖动超过阈值才让位给手势
    if (e.target instanceof Element && e.target.closest('button')) {
      pendingHeaderDrag = { pointerId: e.pointerId, startY: e.clientY };
      return;
    }
    beginPanelGesture(e, e.clientY);
  });

  header.addEventListener('pointermove', (e) => {
    if (pendingHeaderDrag && !panelGesture && e.pointerId === pendingHeaderDrag.pointerId) {
      if (Math.abs(e.clientY - pendingHeaderDrag.startY) < 6) return;
      const startY = pendingHeaderDrag.startY;
      pendingHeaderDrag = null;
      beginPanelGesture(e, startY);
    }
    const g = panelGesture;
    if (!g || e.pointerId !== g.pointerId) return;
    // 支持高刷新率屏幕（90/120Hz）的合并指针事件，始终采样最新点
    const coalesced = typeof e.getCoalescedEvents === 'function' ? e.getCoalescedEvents() : null;
    const latestY = coalesced && coalesced.length > 0
      ? coalesced[coalesced.length - 1]!.clientY
      : e.clientY;
    if (!g.moved) {
      if (Math.abs(latestY - g.startY) < 6) return;
      g.moved = true;
      root.classList.remove('is-snapping');
      root.classList.add('is-gesturing');
      if (!root.classList.contains('is-animating-panel')) {
        enterGpuAnimationStage(g.rects);
      }
    }
    pendingClientY = latestY;
    if (!dragRafId) {
      dragRafId = window.requestAnimationFrame(flushPendingDragFrame);
    }
  });

  const endPanelGesture = (e: PointerEvent, cancelled = false): void => {
    const g = panelGesture;
    if (!g || e.pointerId !== g.pointerId) return;
    // 松手前先冲刷最后一次待渲染坐标
    if (dragRafId) {
      window.cancelAnimationFrame(dragRafId);
      flushPendingDragFrame();
    }
    panelGesture = null;
    if (!g.moved) return;
    // 拖拽收尾后紧跟的 click 属于手势残留，吞掉避免误触头部按钮
    suppressHeaderClickUntil = performance.now() + 350;
    if (cancelled) {
      snapToState(g.rects, g.startProgress >= 0.5, 0);
      return;
    }
    // 最近 120ms 的采样估算速度：快甩按方向落点，慢拖过半进全屏
    const now = performance.now();
    const recent = g.samples.filter((s) => now - s.t <= 120);
    const first = recent[0] ?? g.samples[0]!;
    const velocity = recent.length >= 2 && now > first.t
      ? (g.lastProgress - first.p) / ((now - first.t) / 1000)
      : 0;
    const target = Math.abs(velocity) > 0.55 ? velocity > 0 : g.lastProgress >= 0.5;
    snapToState(g.rects, target, velocity);
  };
  header.addEventListener('pointerup', (e) => {
    if (pendingHeaderDrag?.pointerId === e.pointerId) pendingHeaderDrag = null;
    endPanelGesture(e);
  });
  header.addEventListener('pointercancel', (e) => {
    if (pendingHeaderDrag?.pointerId === e.pointerId) pendingHeaderDrag = null;
    endPanelGesture(e, true);
  });
  // 捕获阶段吞掉手势残留的 click，按钮自身的 onclick 不会被误触发
  header.addEventListener('click', (e) => {
    if (performance.now() >= suppressHeaderClickUntil) return;
    suppressHeaderClickUntil = 0;
    e.preventDefault();
    e.stopPropagation();
  }, true);

  // 手势途中窗口尺寸变了（转屏/键盘），清缓存并回弹原态
  window.addEventListener('resize', () => {
    cachedPanelRects = null;
    const g = panelGesture;
    if (g?.moved) {
      panelGesture = null;
      snapToState(g.rects, g.startProgress >= 0.5, 0);
    }
  });

  function seedGreeting(): void {
    // 欢迎区：hero 渐变卡 + 盒宝探身（沿用空状态插画的呼吸浮动），取代一行干巴巴的文字
    const hero = el('div', { class: 'ai-hero' }, [
      el('div', { class: 'ai-hero-copy' }, [
        el('h3', { class: 'ai-hero-title', text: heroGreeting() }),
        el('p', { class: 'ai-hero-text', text: GREETING }),
      ]),
      hebaoAvatar('ai-hero-img'),
    ]);
    log.append(hero);
    scrollToBottom();
    const cfg = getLlmConfig();
    if (!cfg.baseUrl || !cfg.apiKey) {
      addSettingsHint('不过现在还没连上 AI 服务，先去设置里填好服务地址和密钥，我就能开工了。');
    }
  }

  // 历史回填完成前不种问候语，避免覆盖将要恢复的记录
  let historyLoaded = false;
  let restoreFocusTo: HTMLElement | undefined;
  let releaseBackDismiss: (() => void) | undefined;

  function openPanel(trigger?: HTMLElement): void {
    if (root.classList.contains('is-open')) {
      if (trigger) input.focus({ preventScroll: true });
      return;
    }
    const active = document.activeElement;
    restoreFocusTo = trigger ?? (active instanceof HTMLElement && !root.contains(active) ? active : undefined);
    if (!root.classList.contains('is-keyboard')) baseViewportHeight = window.innerHeight;
    root.classList.add('is-open');
    releaseBackDismiss = registerBackDismiss(closePanel);
    refreshPrefControls();
    if (log.childElementCount === 0 && historyLoaded) seedGreeting();
    // 入口的同一个点击中请求键盘，让键盘和面板同时起步。
    if (trigger) input.focus({ preventScroll: true });
    syncInput();
    scrollToBottom(true);
    scheduleKeyboardSync();
  }

  // 启动即回填历史：最近 ~50 条可见，最近 12 条并入上下文延续对话。
  void (async () => {
    try {
      const records = await listRecentAssistantMessages(50);
      if (records.length > 0 && log.childElementCount === 0) {
        for (const record of records) {
          if (record.role === 'user') {
            addMsg('user', record.content);
          } else {
            addAssistantReply({
              markdown: record.content,
              blocks: (Array.isArray(record.blocks) ? record.blocks : []) as AssistantContentBlock[],
            });
          }
        }
        history.length = 0;
        for (const record of records.slice(-12)) {
          history.push({ role: record.role, content: record.content });
        }
      }
    } catch {
      /* 历史读取失败不影响新对话 */
    }
    historyLoaded = true;
    if (root.classList.contains('is-open') && log.childElementCount === 0) seedGreeting();
  })();

  registerAssistantOpener(openPanel);

  function closePanel(): void {
    releaseBackDismiss?.();
    releaseBackDismiss = undefined;
    busy?.abort();
    closeAttachMenu(true);
    clearGestureVisuals();
    root.classList.remove('is-open');
    input.blur();
    if (restoreFocusTo?.isConnected) {
      restoreFocusTo.focus({ preventScroll: true });
    } else if (launcher.isConnected) {
      launcher.focus({ preventScroll: true });
    }
    restoreFocusTo = undefined;
  }

  function clearAttachments(): void {
    pendingAttachments = [];
    attachPreview.hidden = true;
    attachPreview.replaceChildren();
    syncInput();
  }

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

  function renderAttachments(): void {
    if (pendingAttachments.length === 0) {
      attachPreview.hidden = true;
      attachPreview.replaceChildren();
      syncInput();
      return;
    }
    attachPreview.hidden = false;
    attachPreview.replaceChildren();

    const images = pendingAttachments.filter((att) => att.kind === 'image');
    const files = pendingAttachments.filter((att) => att.kind === 'file');

    if (images.length > 0) {
      const strip = el('div', { class: 'ai-attach-strip' });
      images.forEach((att, imgIdx) => {
        const idx = pendingAttachments.indexOf(att);
        const tile = el('div', { class: 'ai-attach-img-tile' });
        if (att.dataUrl) {
          const thumb = el('img', { class: 'ai-attach-img-thumb', alt: att.name || `图片 ${imgIdx + 1}` } as any) as HTMLImageElement;
          thumb.src = att.dataUrl;
          thumb.onclick = () => openImageLightbox(att.dataUrl!, att.name || `图片 ${imgIdx + 1}`);
          tile.append(thumb);
        }
        const remove = el('button', {
          class: 'ai-attach-img-remove',
          type: 'button',
          'aria-label': `移除第 ${imgIdx + 1} 张图片`,
        }, [icon('close')]);
        remove.onclick = () => {
          if (idx >= 0) pendingAttachments.splice(idx, 1);
          renderAttachments();
        };
        tile.append(remove);
        strip.append(tile);
      });
      if (images.length < MAX_ASSISTANT_IMAGES) {
        const addMore = el('button', {
          class: 'ai-attach-add-tile',
          type: 'button',
          'aria-label': '继续添加图片',
          title: '继续添加图片',
        }, [icon('plus'), el('span', { text: `${images.length}/${MAX_ASSISTANT_IMAGES}` })]);
        addMore.onclick = () => openAttachMenu();
        strip.append(addMore);
      } else {
        strip.append(el('span', { class: 'ai-attach-counter', text: `${images.length}/${MAX_ASSISTANT_IMAGES}` }));
      }
      attachPreview.append(strip);
    }

    for (const att of files) {
      const idx = pendingAttachments.indexOf(att);
      const chip = el('div', { class: 'ai-attach-chip' });
      chip.append(icon('box'), el('span', { class: 'ai-attach-name', text: att.name }));
      const remove = el('button', { class: 'ai-attach-remove', type: 'button', text: '去掉' });
      remove.onclick = () => {
        if (idx >= 0) pendingAttachments.splice(idx, 1);
        renderAttachments();
      };
      chip.append(remove);
      attachPreview.append(chip);
    }
    syncInput();
  }

  async function pickFile(source: 'camera' | 'album' | 'file'): Promise<void> {
    const target = source === 'camera' ? cameraInput : source === 'album' ? albumInput : fileInput;
    target.value = '';
    target.onchange = async () => {
      const pickedFiles = Array.from(target.files ?? []);
      target.value = '';
      if (pickedFiles.length === 0) return;

      const currentImageCount = pendingAttachments.filter((a) => a.kind === 'image').length;
      const incomingImages = pickedFiles.filter(
        (f) => f.type.startsWith('image/') || /\.(jpe?g|png|webp|gif|heic|bmp)$/i.test(f.name),
      );
      const incomingNonImages = pickedFiles.filter((f) => !incomingImages.includes(f));

      const remainingImageSlots = Math.max(0, MAX_ASSISTANT_IMAGES - currentImageCount);
      if (incomingImages.length > 0 && remainingImageSlots === 0) {
        toast(`单次最多上传 ${MAX_ASSISTANT_IMAGES} 张图片`);
      }
      const imagesToAdd = incomingImages.slice(0, remainingImageSlots);
      if (incomingImages.length > remainingImageSlots && remainingImageSlots > 0) {
        toast(`单次最多上传 ${MAX_ASSISTANT_IMAGES} 张图片，已保留前 ${MAX_ASSISTANT_IMAGES} 张`);
      }

      const expectedTotalImages = currentImageCount + imagesToAdd.length;
      let addedAny = false;
      for (const file of imagesToAdd) {
        try {
          const att = await fileToAttachment(file, expectedTotalImages);
          pendingAttachments.push(att);
          addedAny = true;
        } catch (error) {
          toast(error instanceof Error ? error.message : `图片「${file.name}」无法使用`);
        }
      }
      for (const file of incomingNonImages.slice(0, 1)) {
        try {
          const att = await fileToAttachment(file, expectedTotalImages);
          // 替换已有文档附件，允许与最多 9 张图片共存
          pendingAttachments = pendingAttachments.filter((a) => a.kind === 'image');
          pendingAttachments.push(att);
          addedAny = true;
        } catch (error) {
          toast(error instanceof Error ? error.message : '这个文件用不了');
        }
      }

      if (addedAny) {
        renderAttachments();
        const imgCount = pendingAttachments.filter((a) => a.kind === 'image').length;
        if (!input.value.trim()) {
          input.placeholder = imgCount > 1
            ? `说说想让我怎么处理这 ${imgCount} 张图…`
            : imgCount === 1
              ? '说说想让我看这张图的什么…'
              : '说说想让我看这个文件的什么…';
        }
        input.focus();
      }
    };
    target.click();
  }

  let attachMenuTrap: (() => void) | null = null;
  let attachMenuFocusedFrom: HTMLElement | null = null;
  let attachMenuClosing = false;

  function finishCloseAttachMenu(): void {
    attachMenu.hidden = true;
    attachMenu.classList.remove('is-closing', 'is-opening');
    attachBtn.classList.remove('is-open');
    attachBtn.setAttribute('aria-expanded', 'false');
    attachMenu.replaceChildren();
    attachMenuTrap?.();
    attachMenuTrap = null;
    restoreAppAfterLastDialog();
    const backTo = attachMenuFocusedFrom;
    attachMenuFocusedFrom = null;
    backTo?.focus({ preventScroll: true });
    attachMenuClosing = false;
  }

  /** immediate=true 用于选中文件后立刻收菜单，不等退场动画。 */
  function closeAttachMenu(immediate = false): void {
    if (attachMenu.hidden && !attachMenuTrap) return;
    if (attachMenuClosing) return;
    const reduced = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
    if (immediate || reduced) {
      finishCloseAttachMenu();
      return;
    }
    attachMenuClosing = true;
    attachMenu.classList.remove('is-opening');
    attachMenu.classList.add('is-closing');
    attachBtn.classList.remove('is-open');
    attachBtn.setAttribute('aria-expanded', 'false');
    window.setTimeout(finishCloseAttachMenu, 190);
  }

  function openAttachMenu(): void {
    if (!attachMenu.hidden) {
      closeAttachMenu();
      return;
    }
    attachMenuFocusedFrom = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    const camera = createButton({
      label: '拍照',
      icon: 'camera',
      onClick: () => { closeAttachMenu(true); void pickFile('camera'); },
    });
    const album = createButton({
      label: '从相册选图',
      variant: 'secondary',
      icon: 'image',
      onClick: () => { closeAttachMenu(true); void pickFile('album'); },
    });
    const file = createButton({
      label: '上传文件',
      variant: 'secondary',
      icon: 'box',
      onClick: () => { closeAttachMenu(true); void pickFile('file'); },
    });
    const cancel = createButton({ label: '取消', variant: 'text', onClick: () => closeAttachMenu() });
    const currentImgCount = pendingAttachments.filter((a) => a.kind === 'image').length;
    const sheet = el('div', { class: 'ai-attach-menu-sheet' }, [
      el('div', { class: 'big', text: '添加图片或文件' }),
      el('div', {
        class: 'muted',
        text: `支持拍照、从相册多选图片（单次最多 ${MAX_ASSISTANT_IMAGES} 张，已选 ${currentImgCount} 张），或上传文本/清单文件。`,
      }),
      el('div', { class: 'ai-attach-sheet-actions' }, [camera, album, file, cancel]),
    ]);
    const scrim = el('div', { class: 'ai-attach-menu-scrim' });
    scrim.onclick = () => closeAttachMenu();
    attachMenu.replaceChildren(scrim, sheet);
    attachMenu.hidden = false;
    attachMenu.classList.remove('is-closing');
    attachMenu.classList.add('is-opening');
    attachBtn.classList.add('is-open');
    attachBtn.setAttribute('aria-expanded', 'true');
    makeAppInert();
    attachMenuTrap = trapFocusIn(attachMenu, closeAttachMenu);
    camera.focus();
  }

  attachBtn.onclick = () => openAttachMenu();

  launcher.onclick = () => {
    // 刚拖完松手会跟一个 click，别误开面板
    if (dragMoved) {
      dragMoved = false;
      return;
    }
    openPanel(launcher);
  };
  async function clearHistory(): Promise<void> {
    if (log.childElementCount <= 1 && history.length === 0) return;
    const confirmed = await confirmDialog('确定清空与盒宝的对话记录吗？清空后所有设备上的本机记录都会删除。', '清空记录');
    if (!confirmed) return;
    history.length = 0;
    log.replaceChildren();
    seedGreeting();
    void clearAssistantMessages().catch(() => { /* 清库失败不影响界面清空 */ });
    quick.hidden = false;
    toast('对话已清空');
  }
  closeBtn.onclick = closePanel;
  backdrop.onclick = closePanel;
  expandBtn.onclick = () => {
    // 手势或弹簧吸附动画进行中不响应，避免状态打架
    if (panelGesture || snapRafId) return;
    animateToFullscreen(!panel.classList.contains('is-fullscreen'));
  };
  document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape' && root.classList.contains('is-open')) closePanel();
  });

  form.onsubmit = (e) => {
    e.preventDefault();
    const text = input.value.trim();
    if (!text && pendingAttachments.length === 0) return;
    closeAttachMenu(true);
    input.value = '';
    input.placeholder = '跟我说点什么…';
    const atts = [...pendingAttachments];
    clearAttachments();
    syncInput();
    void send(text, atts.length > 0 ? atts : undefined);
  };

  function addMsg(role: 'user' | 'bot', text: string, attachments?: readonly AssistantAttachment[]): HTMLElement {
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
    // 现代 AI 无头像文档流样式：不再在消息左侧显示发送者/回答者头像
    const msg = el('div', { class: `ai-msg is-${role}` }, [bubble]);
    log.append(msg);
    scrollToBottom();
    return msg;
  }

  function createCopyFooter(markdown: string): HTMLElement {
    const footer = el('div', { class: 'ai-bubble-footer' });
    const copyBtn = el('button', {
      class: 'ai-bubble-copy-btn',
      type: 'button',
      'aria-label': '复制回复内容',
      title: '复制回复内容',
    });
    copyBtn.append(icon('copy'), el('span', { text: '复制' }));
    copyBtn.onclick = async () => {
      try {
        await navigator.clipboard.writeText(markdown);
        toast('已复制到剪贴板');
      } catch {
        toast('复制失败');
      }
    };
    footer.append(copyBtn);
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

  function addAssistantReply(reply: AssistantTurnResult): HTMLElement {
    const messageParts: HTMLElement[] = [];
    if (reply.markdown) {
      messageParts.push(el('div', { class: 'ai-bubble' }, [
        renderAssistantMarkdown(reply.markdown),
        createCopyFooter(reply.markdown),
      ]));
    }
    if (reply.blocks.length) {
      messageParts.push(renderCardsContainer(reply.blocks));
    }
    const hasCards = reply.blocks.length > 0;
    const msg = el('div', { class: `ai-msg is-bot${hasCards ? ' has-cards' : ''}` }, messageParts);
    log.append(msg);
    scrollToBottom();
    return msg;
  }

  function addSettingsHint(text: string): void {
    const goBtn = el('button', { class: 'ai-bubble-action', type: 'button', text: '去设置连一下' });
    goBtn.onclick = () => { closePanel(); navigate('/settings'); };
    const msg = el('div', { class: 'ai-msg is-bot' }, [
      el('div', { class: 'ai-bubble' }, [el('span', { text }), goBtn]),
    ]);
    log.append(msg);
    scrollToBottom();
  }

  function addStatus(text: string): { update: (t: string) => void; remove: () => void } {
    const label = el('span', { text });
    const msg = el('div', { class: 'ai-msg is-bot is-status' }, [
      el('div', { class: 'ai-bubble' }, [label, el('span', { class: 'ai-dots' }, [el('i'), el('i'), el('i')])]),
    ]);
    log.append(msg);
    scrollToBottom();
    return {
      update: (t: string) => { label.textContent = t; },
      remove: () => msg.remove(),
    };
  }

  function setBusy(on: boolean): void {
    panel.classList.toggle('is-busy', on);
    sendBtn.replaceChildren(icon(on ? 'close' : 'send'));
    sendBtn.setAttribute('aria-label', on ? '先不等回复了' : '发送');
    sendBtn.type = on ? 'button' : 'submit';
    sendBtn.onclick = on ? () => busy?.abort() : null;
    attachBtn.disabled = on;
    syncInput();
  }

  async function send(text: string, attachments?: readonly AssistantAttachment[]): Promise<void> {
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
    quick.hidden = true;
    addMsg('user', text.trim(), attList);
    scrollToBottom(true);
    history.push({ role: 'user', content: displayText });
    const status = addStatus(imageCount > 1 ? `正在看 ${imageCount} 张图` : imageCount === 1 ? '正在看图' : '正在思考');
    busy = new AbortController();
    setBusy(true);
    let streamedMessage: HTMLElement | null = null;
    let streamedText = '';
    let streamRafId = 0;
    let lastRenderedText = '';

    function flushStreamRender(forceScroll = false): void {
      if (!streamedMessage || streamedText === lastRenderedText) {
        if (forceScroll) scrollToBottom();
        return;
      }
      const bubble = streamedMessage.querySelector<HTMLElement>('.ai-bubble');
      if (!bubble) return;
      lastRenderedText = streamedText;
      const mdContent = renderAssistantMarkdown(streamedText);
      const caret = el('span', { class: 'ai-caret', 'aria-hidden': 'true' });
      bubble.replaceChildren(mdContent, caret);
      scrollToBottom();
    }

    function scheduleStreamRender(): void {
      if (streamRafId) return;
      streamRafId = window.requestAnimationFrame(() => {
        streamRafId = 0;
        flushStreamRender();
      });
    }

    try {
      log.setAttribute('aria-live', 'off');
      const prefs = getAssistantPrefs();
      const reply = await runAssistantTurn(history, {
        signal: busy.signal,
        attachment: attList[0],
        attachments: attList.length > 0 ? attList : undefined,
        modelOverride: prefs.modelOverride,
        reasoningEffort: prefs.reasoningEffort,
        confirmTool: (message) => confirmDialog(message, '好，就这么办'),
        onToolStart: (_name, label) => {
          status.update(label);
        },
        onText: (delta) => {
          streamedText += delta;
          if (!streamedMessage) {
            status.remove();
            streamedMessage = addMsg('bot', '');
          }
          scheduleStreamRender();
        },
      });
      if (streamRafId) {
        window.cancelAnimationFrame(streamRafId);
        streamRafId = 0;
      }
      history.push({ role: 'assistant', content: reply.markdown });
      status.remove();

      // 无感接缝就地转化：保留原有 DOM，杜绝 remove() 塌陷导致的剧烈页面上下跳动
      const activeStreamMsg = streamedMessage as HTMLElement | null;
      if (activeStreamMsg) {
        const bubble = activeStreamMsg.querySelector<HTMLElement>('.ai-bubble');
        if (bubble) {
          bubble.replaceChildren(renderAssistantMarkdown(reply.markdown));
          if (reply.blocks.length) {
            bubble.append(renderCardsContainer(reply.blocks));
          }
          if (reply.markdown) {
            bubble.append(createCopyFooter(reply.markdown));
          }
        }
        scrollToBottom();
      } else {
        addAssistantReply(reply);
      }
      persistExchange(displayText, reply);
    } catch (e) {
      status.remove();
      history.pop();
      if (e instanceof AssistantError) {
        if (e.kind === 'unconfigured') addSettingsHint(e.message);
        else if (e.kind === 'cancelled') addMsg('bot', '好，先不查了。想起来再叫我。');
        else addMsg('bot', e.message).classList.add('is-error');
      } else if (e instanceof Error && e.message.includes('已取消')) {
        addMsg('bot', '好的，先不发了。想用的时候再点我。');
      } else {
        addMsg('bot', `出了点小状况：${e instanceof Error ? e.message : String(e)}`).classList.add('is-error');
      }
    } finally {
      if (streamRafId) {
        window.cancelAnimationFrame(streamRafId);
        streamRafId = 0;
      }
      log.setAttribute('aria-live', 'polite');
      busy = null;
      setBusy(false);
    }
  }

  if (import.meta.env.DEV && new URLSearchParams(window.location.search).has('assistant-preview')) {
    window.setTimeout(() => {
      openPanel();
      quick.hidden = true;
      addAssistantReply({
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
      });
    }, 0);
  }
}
