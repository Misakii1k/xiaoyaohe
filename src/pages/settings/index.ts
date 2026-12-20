import { el, renderPage, topbarAiPill } from '../../ui/components';
import {
  listLogs,
  listMeds,
  listReminderPeriodSettings,
  listRules,
} from '../../db/local';
import {
  getLlmHealth,
  initializeLlmSecretStore,
  type LlmHealth,
} from '../../ai/llmConfig';
import { isNativeSecretStore } from '../../ai/secretStore';
import { stopRingtonePreview } from '../../features/alarmRingtone';
import { stopSortSpeech, SORT_TTS_CHANGE_EVENT } from '../../features/sortTts';
import { CARE_MODE_CHANGE_EVENT } from '../../features/careMode';
import { isAppNotificationsEnabled } from '../../features/notificationPreference';
import {
  getAppCacheSize,
  getAvailableUpdate,
  isApkDistributionAvailable,
} from '../../sync/lan/apkTransport';
import { getLanSyncSummaryChip } from '../../sync/lan/settingsPanel';
import { getCloudEntryChip } from '../../cloud/sync';
import { navigate } from '../../router';

import { renderProfileHero } from './components/ProfileHero';
import { renderStatsGrid } from './components/StatsGrid';
import {
  createSettingsNavGroup,
  createSettingsNavRow,
} from './components/subpagePrimitives';
import type { PanelChip, PanelIconTone } from './types';

import { checkReminderPermissionSummary } from './panels/ReminderPanel';
import { appearancePanelChip } from './panels/AppearancePanel';
import {
  importBackupFileForRoute,
  type BackupImportRouteOperations,
} from './panels/BackupPanel';
import { healthToChip } from './panels/LlmConfigPanel';
import {
  renderDiagnosticsPanel,
  type DiagnosticsPanelOperations,
} from './panels/DiagnosticsPanel';

import { renderRemindersSubpage } from './subpages/RemindersSubpage';
import { renderAppearanceSubpage } from './subpages/AppearanceSubpage';
import { renderAiSubpage } from './subpages/AiSubpage';
import { renderImageGenSubpage } from './subpages/ImageGenSubpage';
import { renderStorageSubpage } from './subpages/StorageSubpage';
import { renderSyncSubpage } from './subpages/SyncSubpage';
import { renderKeepAliveSubpage } from './subpages/KeepAliveSubpage';
import { renderUpdateSubpage } from './subpages/UpdateSubpage';
import { renderAboutSubpage } from './subpages/AboutSubpage';

export type SettingsSubpageSection =
  | 'reminders'
  | 'appearance'
  | 'ai'
  | 'ai-image-gen'
  | 'storage'
  | 'sync'
  | 'keep-alive'
  | 'update'
  | 'about';

const settingsPageCleanupByRoot = new WeakMap<HTMLElement, () => void>();

function getUpdateSummaryChip(): PanelChip {
  const available = isApkDistributionAvailable();
  if (!available) return { text: '仅 App', tone: 'muted' };
  const update = getAvailableUpdate();
  if (update) return { text: `可更新 v${update.version}`, tone: 'info' };
  return { text: '已是最新', tone: 'ok' };
}

export async function renderSettingsPage(
  root: HTMLElement,
  signal?: AbortSignal,
): Promise<void | (() => void)> {
  const [meds, rules, logs, periodSettings, secretInitialization] = await Promise.all([
    listMeds(),
    listRules(),
    listLogs(),
    listReminderPeriodSettings().catch(() => []),
    Promise.allSettled([
      initializeLlmSecretStore(),
    ]),
  ]);
  if (signal?.aborted) return;

  const content = el('div', { class: 'page page-light settings-page' });
  content.classList.add('profile-page');

  // 1. 顶部：用户信息卡片 + 1x3 我的数据统计栏（支持返回时动态刷新）
  const heroSlot = el('div', { class: 'settings-hero-slot' });
  const statsSlot = el('div', { class: 'settings-stats-slot' });
  heroSlot.append(renderProfileHero(meds, logs));
  statsSlot.append(renderStatsGrid(meds, rules, logs));
  content.append(heroSlot, statsSlot);

  if (secretInitialization.some((result) => result.status === 'rejected')) {
    content.append(el('div', {
      class: 'settings-storage-warning',
      role: 'status',
      text: isNativeSecretStore()
        ? 'AI 密钥安全存储暂时不可用；其他设置仍可使用，请稍后重试保存密钥。'
        : '浏览器未能初始化 AI 密钥存储；其他设置仍可使用，可切换“仅本次会话”后重试。',
    }));
  }

  // 计算「时段与提醒」初始状态摘要
  const computeRemindersChip = (periods: typeof periodSettings): PanelChip => {
    if (!isAppNotificationsEnabled()) return { text: '已暂停', tone: 'muted' };
    const hasNeedsReview = periods.some((item) => item.state === 'needs-review');
    if (hasNeedsReview) return { text: '待复核', tone: 'warn' };
    const enabledCount = periods.filter((item) => item.enabled !== false).length;
    if (enabledCount > 0) return { text: `${enabledCount} 个时段`, tone: 'ok' };
    return { text: '已开启', tone: 'ok' };
  };

  // 2. 分组 1：常用设置（高频优先）
  const remindersRow = createSettingsNavRow({
    title: '时段与提醒',
    iconName: 'bell-ring',
    chip: computeRemindersChip(periodSettings),
    testId: 'settings-entry-reminders',
    onClick: () => navigate('/settings/reminders'),
  });

  const appearanceRow = createSettingsNavRow({
    title: '外观与播报',
    iconName: 'moon',
    chip: appearancePanelChip(),
    testId: 'settings-entry-appearance',
    onClick: () => navigate('/settings/appearance'),
  });

  const aiRow = createSettingsNavRow({
    title: 'AI 助手',
    iconName: 'sparkles',
    chip: healthToChip(getLlmHealth()),
    testId: 'settings-entry-ai',
    onClick: () => navigate('/settings/ai'),
  });

  const commonGroup = createSettingsNavGroup('常用设置', 'bell', [
    remindersRow.element,
    appearanceRow.element,
    aiRow.element,
  ]);

  // 3. 分组 2：数据与同步
  const storageRow = createSettingsNavRow({
    title: '备份与存储',
    iconName: 'box',
    chip: { text: `${meds.length} 种药`, tone: 'muted' },
    testId: 'settings-entry-storage',
    onClick: () => navigate('/settings/storage'),
  });

  const syncRow = createSettingsNavRow({
    title: '家庭同步',
    iconName: 'cloud',
    chip: getLanSyncSummaryChip(),
    testId: 'settings-entry-sync',
    onClick: () => navigate('/settings/sync'),
  });

  const cloudRow = createSettingsNavRow({
    title: '账号与云端同步',
    iconName: 'cloud-check',
    chip: { text: '未登录', tone: 'muted' },
    testId: 'settings-entry-cloud',
    onClick: () => navigate('/settings/cloud'),
  });

  const dataGroup = createSettingsNavGroup('数据与同步', 'cloud', [
    cloudRow.element,
    storageRow.element,
    syncRow.element,
  ]);

  // 4. 分组 3：系统与维护（低频配置与信息收拢在底部）
  const keepAliveRow = createSettingsNavRow({
    title: '权限与后台保活',
    iconName: 'shield',
    chip: { text: '检查中', tone: 'muted' },
    testId: 'settings-entry-keep-alive',
    onClick: () => navigate('/settings/keep-alive'),
  });

  const updateRow = createSettingsNavRow({
    title: '应用更新',
    iconName: 'cloud',
    chip: getUpdateSummaryChip(),
    testId: 'settings-entry-update',
    onClick: () => navigate('/settings/update'),
  });

  const aboutRow = createSettingsNavRow({
    title: '关于与诊断',
    iconName: 'info',
    chip: { text: `v${__APP_VERSION__}`, tone: 'muted' },
    testId: 'settings-entry-about',
    onClick: () => navigate('/settings/about'),
  });

  const systemGroup = createSettingsNavGroup('系统与维护', 'gear', [
    keepAliveRow.element,
    updateRow.element,
    aboutRow.element,
  ]);

  dataGroup.classList.add('settings-data-group');
  const settingsWrapper = el('div', { class: 'profile-advanced-wrapper' });
  settingsWrapper.append(commonGroup, dataGroup, systemGroup);
  content.append(settingsWrapper);

  // 动态状态刷新：进入页面或从子页返回时自动更新各行摘要
  let refreshSeq = 0;
  const refreshDynamicStatuses = async (reloadCounts = false) => {
    const seq = ++refreshSeq;
    if (signal?.aborted) return;

    appearanceRow.setStatus(appearancePanelChip());
    aiRow.setStatus(healthToChip(getLlmHealth()));
    syncRow.setStatus(getLanSyncSummaryChip());
    updateRow.setStatus(getUpdateSummaryChip());

    try {
      const [periods, permSummary, cacheInfo, cloudChip] = await Promise.all([
        listReminderPeriodSettings().catch(() => periodSettings),
        checkReminderPermissionSummary().catch(() => null),
        getAppCacheSize().catch(() => null),
        getCloudEntryChip().catch(() => ({ text: '未登录', tone: 'muted' as const })),
      ]);
      if (signal?.aborted || seq !== refreshSeq) return;

      cloudRow.setStatus(cloudChip);
      remindersRow.setStatus(computeRemindersChip(periods));

      if (permSummary) {
        if (!permSummary.isNative && permSummary.notificationPerm === 'granted') {
          keepAliveRow.setStatus({ text: '已开启', tone: 'ok' });
        } else if (permSummary.missingCount === 0) {
          keepAliveRow.setStatus({ text: '已就绪', tone: 'ok' });
        } else {
          keepAliveRow.setStatus({ text: `${permSummary.missingCount} 项待开启`, tone: 'warn' });
        }
      }

      if (cacheInfo) {
        storageRow.setStatus({
          text: cacheInfo.bytes > 0 ? cacheInfo.formatted : '已精简',
          tone: cacheInfo.bytes > 50 * 1024 * 1024 ? 'warn' : 'muted',
        });
      }

      if (reloadCounts) {
        const [nextMeds, nextRules, nextLogs] = await Promise.all([
          listMeds(),
          listRules(),
          listLogs(),
        ]);
        if (signal?.aborted || seq !== refreshSeq) return;
        heroSlot.replaceChildren(renderProfileHero(nextMeds, nextLogs));
        statsSlot.replaceChildren(renderStatsGrid(nextMeds, nextRules, nextLogs));
      }
    } catch {
      /* best-effort status refresh */
    }
  };

  void refreshDynamicStatuses(false);

  const onDeactivated = () => {
    stopRingtonePreview();
    stopSortSpeech();
  };
  const onActivated = () => {
    void refreshDynamicStatuses(true);
  };
  const onLlmHealth = (e: Event) => {
    const detail = (e as CustomEvent<LlmHealth>).detail;
    aiRow.setStatus(healthToChip(detail));
  };
  const onAppUpdateChanged = () => {
    updateRow.setStatus(getUpdateSummaryChip());
  };
  const onAppearanceChanged = () => {
    appearanceRow.setStatus(appearancePanelChip());
  };
  const onDataChanged = () => {
    void refreshDynamicStatuses(true);
  };
  const onCloudChanged = () => {
    void getCloudEntryChip().then(chip => {
      if (!signal?.aborted) cloudRow.setStatus(chip);
    });
  };

  root.addEventListener('tab:deactivated', onDeactivated);
  root.addEventListener('tab:activated', onActivated);
  window.addEventListener('medbox:llm-health', onLlmHealth);
  window.addEventListener('medbox:app-update-changed', onAppUpdateChanged);
  window.addEventListener(CARE_MODE_CHANGE_EVENT, onAppearanceChanged);
  window.addEventListener(SORT_TTS_CHANGE_EVENT, onAppearanceChanged);
  window.addEventListener('medbox:data-changed', onDataChanged);
  window.addEventListener('medbox:cloud-change', onCloudChanged);
  window.addEventListener('medbox:sync-status', onCloudChanged);

  settingsPageCleanupByRoot.get(root)?.();
  let cleaned = false;
  const cleanup = () => {
    if (cleaned) return;
    cleaned = true;
    root.removeEventListener('tab:deactivated', onDeactivated);
    root.removeEventListener('tab:activated', onActivated);
    window.removeEventListener('medbox:llm-health', onLlmHealth);
    window.removeEventListener('medbox:app-update-changed', onAppUpdateChanged);
    window.removeEventListener(CARE_MODE_CHANGE_EVENT, onAppearanceChanged);
    window.removeEventListener(SORT_TTS_CHANGE_EVENT, onAppearanceChanged);
    window.removeEventListener('medbox:data-changed', onDataChanged);
    window.removeEventListener('medbox:cloud-change', onCloudChanged);
    window.removeEventListener('medbox:sync-status', onCloudChanged);
    stopRingtonePreview();
    stopSortSpeech();
    signal?.removeEventListener('abort', cleanup);
    if (settingsPageCleanupByRoot.get(root) === cleanup) {
      settingsPageCleanupByRoot.delete(root);
    }
  };
  settingsPageCleanupByRoot.set(root, cleanup);
  signal?.addEventListener('abort', cleanup, { once: true });

  if (signal?.aborted) {
    cleanup();
    return cleanup;
  }

  renderPage({ root, title: '我的', activeTab: 'settings', topRight: topbarAiPill(), content });
  return cleanup;
}

export async function renderSettingsSubpageRoute(
  section: SettingsSubpageSection,
  root: HTMLElement,
  signal?: AbortSignal,
): Promise<void | (() => void)> {
  switch (section) {
    case 'reminders':
      return renderRemindersSubpage(root, signal);
    case 'appearance':
      return renderAppearanceSubpage(root, signal);
    case 'ai':
      return renderAiSubpage(root, signal);
    case 'ai-image-gen':
      return renderImageGenSubpage(root, signal);
    case 'storage':
      return renderStorageSubpage(root, signal);
    case 'sync':
      return renderSyncSubpage(root, signal);
    case 'keep-alive':
      return renderKeepAliveSubpage(root, signal);
    case 'update':
      return renderUpdateSubpage(root, signal);
    case 'about':
      return renderAboutSubpage(root, signal);
  }
}

export {
  renderDiagnosticsPanel,
  importBackupFileForRoute,
  type BackupImportRouteOperations,
  type DiagnosticsPanelOperations,
  type PanelIconTone,
};
