import { el, icon } from '../components';
import { getUserAvatarImg } from '../avatars';
import { getLlmConfig } from '../../ai/llmConfig';
import { listLogsByDay, listMeds, listRules, listScheduleRevisions } from '../../db/local';
import { findLogForOccurrence, localDayBounds, projectScheduleDate, toLocalDate } from '../../domain/medicationSchedule';
import { isInventoryNeedingRestock } from '../../features/inventory';
import type { AppIconName } from '../icons/iconRegistry';

const HEBAO_IMG = getUserAvatarImg('hebao_mascot');

export interface WelcomeViewOptions {
  historySessionCount: number;
  autoRotatedFromIdle?: boolean;
  onPrompt: (text: string) => void;
  onAttachPhoto: () => void;
  onOpenSettings: () => void;
  onOpenHistory: () => void;
}

export interface WelcomeSnapshot {
  medCount: number;
  pendingToday: number;
  lowStockCount: number;
}

/** 欢迎语按时段切换，与「今日」页问候同节奏 */
export function heroGreeting(hour = new Date().getHours()): string {
  if (hour < 6) return '夜深了，我是盒宝';
  if (hour < 11) return '早上好，我是盒宝';
  if (hour < 14) return '中午好，我是盒宝';
  if (hour < 18) return '下午好，我是盒宝';
  return '晚上好，我是盒宝';
}

/** 创建吉祥物「盒宝」头像节点（失败回退为星光图标） */
export function createHebaoAvatar(className: string): HTMLElement {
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

async function loadWelcomeSnapshot(): Promise<WelcomeSnapshot> {
  const today = toLocalDate();
  const { start, end } = localDayBounds(today);
  const [meds, rules, revisions, logs] = await Promise.all([
    listMeds(),
    listRules(),
    listScheduleRevisions(),
    listLogsByDay(start, end),
  ]);
  const activeRules = rules.filter((r) => r.enabled && !r.deleted);
  const rulesByMed = new Map<string, typeof activeRules>();
  for (const r of activeRules) {
    const list = rulesByMed.get(r.medId);
    if (list) list.push(r);
    else rulesByMed.set(r.medId, [r]);
  }
  const lowStockCount = meds.filter((m) => isInventoryNeedingRestock(m, rulesByMed.get(m.id) ?? [])).length;

  const medById = new Map(meds.map((m) => [m.id, m]));
  const projections = projectScheduleDate(revisions, today);
  let pendingToday = 0;
  for (const item of projections) {
    if (item.isRest || !item.occurrence || !medById.has(item.revision.medId)) continue;
    const log = findLogForOccurrence(item.occurrence, logs);
    if (!log) pendingToday += 1;
  }

  return {
    medCount: meds.length,
    pendingToday,
    lowStockCount,
  };
}

interface GuideCardDef {
  id: string;
  icon: AppIconName;
  title: string;
  desc: string;
  tone?: 'primary' | 'warn' | 'neutral';
  badge?: string;
  action: () => void;
}

function buildStatusSummary(snap: WelcomeSnapshot): string {
  const parts: string[] = [];
  if (snap.pendingToday > 0) parts.push(`今日还有 ${snap.pendingToday} 项待服`);
  else if (snap.medCount > 0) parts.push('今日用药已全部打卡');
  if (snap.lowStockCount > 0) parts.push(`${snap.lowStockCount} 种药库存偏低`);
  if (parts.length > 0) return `${parts.join(' · ')}，随时可以问我或发图录入。`;
  return '可以查用药计划、算补货，也可以发最多 9 张药盒或处方照片让我帮你识别录入。';
}

export function renderWelcomeView(options: WelcomeViewOptions): HTMLElement {
  const wrap = el('div', { class: 'ai-welcome' });

  // 1. 顶部居中/紧凑欢迎区：盒宝圆像 + 问候 + 动态简报
  const hero = el('div', { class: 'ai-welcome-head' });
  const avatar = createHebaoAvatar('ai-welcome-avatar');
  const title = el('h3', { class: 'ai-welcome-title', text: heroGreeting() });
  const summaryEl = el('p', {
    class: 'ai-welcome-summary',
    text: '可以问用药计划、算补货，也可以发药单或药盒照片让我直接整理。',
  });
  hero.append(avatar, title, summaryEl);

  if (options.autoRotatedFromIdle) {
    hero.append(el('div', {
      class: 'ai-welcome-idle-tag',
      text: '已为你开启新一轮对话，之前的记录可在右上角历史中查看',
    }));
  }
  wrap.append(hero);

  // 2. 未配置模型时直达 /settings/ai 的轻量提示卡
  const cfg = getLlmConfig();
  if (!cfg.baseUrl || !cfg.apiKey) {
    const setupBanner = el('div', { class: 'ai-setup-card' });
    const setupCopy = el('div', { class: 'ai-setup-copy' }, [
      el('strong', { text: '还没连上 AI 服务' }),
      el('span', { text: '先去填好服务地址和密钥，我就能马上帮你查药、识图和算库存。' }),
    ]);
    const setupBtn = el('button', {
      class: 'ai-setup-btn',
      type: 'button',
      text: '去设置',
    });
    setupBtn.onclick = options.onOpenSettings;
    setupBanner.append(setupCopy, setupBtn);
    wrap.append(setupBanner);
  }

  // 3. 2×2 场景化能力引导卡网格
  const grid = el('div', { class: 'ai-guide-grid' });
  const todayBadgeEl = el('span', { class: 'ai-guide-badge', hidden: true } as any);
  const stockBadgeEl = el('span', { class: 'ai-guide-badge is-warn', hidden: true } as any);

  const cards: Array<GuideCardDef & { badgeNode?: HTMLElement }> = [
    {
      id: 'today',
      icon: 'calendar',
      title: '今日用药安排',
      desc: '看各时段该吃什么，直接打卡',
      badgeNode: todayBadgeEl,
      action: () => options.onPrompt('今天有哪些用药安排？'),
    },
    {
      id: 'scan',
      icon: 'camera',
      title: '拍单/药盒录入',
      desc: '最多发 9 张图，自动建档或补库',
      action: options.onAttachPhoto,
    },
    {
      id: 'restock',
      icon: 'box',
      title: '算算该买哪些药',
      desc: '按余量和每日用量核对购药清单',
      badgeNode: stockBadgeEl,
      action: () => options.onPrompt('帮我算算最近该买哪些药'),
    },
    {
      id: 'safety',
      icon: 'shield',
      title: '用药安全检查',
      desc: '排查当前药物相互作用与忌口',
      action: () => options.onPrompt('检查当前药品的相互作用与禁忌'),
    },
  ];

  for (const cardDef of cards) {
    const cardBtn = el('button', { class: 'ai-guide-card', type: 'button' });
    const topRow = el('div', { class: 'ai-guide-card-top' }, [
      el('span', { class: 'ai-guide-icon' }, [icon(cardDef.icon)]),
    ]);
    if (cardDef.badgeNode) topRow.append(cardDef.badgeNode);
    cardBtn.append(
      topRow,
      el('strong', { class: 'ai-guide-title', text: cardDef.title }),
      el('span', { class: 'ai-guide-desc', text: cardDef.desc }),
    );
    cardBtn.onclick = cardDef.action;
    grid.append(cardBtn);
  }
  wrap.append(grid);

  // 4. 次级快捷提问与历史会话入口
  const footerRow = el('div', { class: 'ai-welcome-pills' });
  const secondaryPrompts: Array<{ label: string; prompt: string; icon: AppIconName }> = [
    { label: '近 7 天服药统计', prompt: '查看最近一周的服药记录', icon: 'timer' },
    { label: '查看全部库存', prompt: '查看全部药品库存', icon: 'list' },
  ];
  for (const item of secondaryPrompts) {
    const pill = el('button', { class: 'ai-welcome-pill', type: 'button' }, [
      icon(item.icon),
      el('span', { text: item.label }),
    ]);
    pill.onclick = () => options.onPrompt(item.prompt);
    footerRow.append(pill);
  }
  wrap.append(footerRow);

  if (options.historySessionCount > 0) {
    const histBtn = el('button', { class: 'ai-welcome-history-link', type: 'button' }, [
      icon('clock'),
      el('span', { text: `查看历史对话（${options.historySessionCount} 段）` }),
      icon('chevron-right'),
    ]);
    histBtn.onclick = options.onOpenHistory;
    wrap.append(histBtn);
  }

  // 5. 异步刷新实时药箱数据角标（不阻塞首帧渲染）
  void loadWelcomeSnapshot()
    .then((snap) => {
      if (!wrap.isConnected) return;
      summaryEl.textContent = buildStatusSummary(snap);
      if (snap.pendingToday > 0) {
        todayBadgeEl.textContent = `${snap.pendingToday} 项待服`;
        todayBadgeEl.hidden = false;
      }
      if (snap.lowStockCount > 0) {
        stockBadgeEl.textContent = `${snap.lowStockCount} 种偏低`;
        stockBadgeEl.hidden = false;
      }
    })
    .catch(() => { /* 本地查询失败保持默认文案 */ });

  return wrap;
}
