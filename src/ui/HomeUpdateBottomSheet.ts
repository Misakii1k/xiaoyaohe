import './styles/components/home-update-sheet.css';
import { el, icon, toast } from './components';
import { createButton } from './primitives/Button';
import { openBottomSheet, type BottomSheetHandle } from './primitives/BottomSheet';
import {
  compareVersion,
  downloadAndApplyWebBundle,
  downloadUpdate,
  formatDownloadSpeed,
  getAvailableUpdate,
  installApk,
  LOCAL_APP_VERSION,
  type AvailableUpdate,
} from '../sync/lan/apkTransport';
import {
  recommendForUpdate,
  renderFormattedReleaseNotes,
} from '../pages/settings/panels/AppUpdatePanel';
import { formatUpdateSizeMb } from '../sync/lan/updateRecommendation';
import { sanitizeReleaseNotesForDisplay } from '../sync/lan/releaseNotesText';
import { toLocalDate } from '../domain/medicationSchedule';

export const DISMISSED_UPDATE_VERSION_KEY = 'medbox.dismissed-update-version.v1';
export const LAST_UPDATE_PROMPT_DATE_KEY = 'medbox.update-prompt.last-date.v1';

let activeHomeUpdateHandle: BottomSheetHandle | null = null;

/**
 * 检查当前是否应在首页弹出新版本提醒。
 * 避让规则：
 * 1. 存在服药打卡弹窗（.take-med-overlay）或已有 bottom-sheet 打开时自动避让；
 * 2. 已跳过当前版本（localStorage medbox.dismissed-update-version.v1 >= update.version）；
 * 3. 今日已提醒过（localStorage medbox.update-prompt.last-date.v1 === 今日日期）；
 * 4. 当前未发现新版本。
 */
export function shouldShowHomeUpdatePrompt(update: AvailableUpdate | null = getAvailableUpdate()): boolean {
  if (!update) return false;
  if (typeof window === 'undefined' || typeof localStorage === 'undefined') return false;

  // 1. 自动避让正在打卡或已有弹窗（包括底部抽屉、确认框与对话框）
  if (typeof document !== 'undefined') {
    if (document.querySelector('.take-med-overlay') != null) return false;
    if (document.querySelector('.bottom-sheet-overlay') != null) return false;
    if (document.querySelector('.confirm-dialog-overlay') != null) return false;
    if (document.querySelector('.dialog-overlay') != null) return false;
  }

  const cleanUpdateVer = update.version.replace(/^[vV]/, '');
  const cleanLocalVer = LOCAL_APP_VERSION.replace(/^[vV]/, '');

  // 2. 检查更新版本是否确实高于本机当前运行版本
  if (compareVersion(cleanUpdateVer, cleanLocalVer) <= 0) {
    return false;
  }

  // 3. 检查跳过记录：已跳过的版本在有更高版本前不再弹出
  const dismissed = localStorage.getItem(DISMISSED_UPDATE_VERSION_KEY);
  if (dismissed) {
    const cleanDismissed = dismissed.replace(/^[vV]/, '');
    if (compareVersion(cleanUpdateVer, cleanDismissed) <= 0) {
      return false;
    }
  }

  // 4. 检查当日提醒记录：当天已提醒过不再弹出，次日再提醒
  const today = toLocalDate(new Date());
  const lastPromptDate = localStorage.getItem(LAST_UPDATE_PROMPT_DATE_KEY);
  if (lastPromptDate === today) {
    return false;
  }

  return true;
}

/**
 * 在首页弹出新版本更新抽屉。
 */
export function openHomeUpdateBottomSheet(update: AvailableUpdate): BottomSheetHandle {
  if (activeHomeUpdateHandle) {
    activeHomeUpdateHandle.close();
    activeHomeUpdateHandle = null;
  }

  const container = el('div', { class: 'home-update-sheet-content' });

  const details = el('div', { class: 'home-update-details' });
  const footer = el('div', { class: 'home-update-footer' });
  container.append(details, footer);
  const recommendation = recommendForUpdate(update);
  const isIncremental = update.updateType === 'incremental' && recommendation.incrementalAvailable;
  const recommendFull = !isIncremental || recommendation.recommended === 'full';

  const identity = el('div', { class: 'home-update-identity' }, [
    el('h2', { text: '发现新版本' }),
    el('strong', { class: 'home-update-version-to', text: 'v' + update.version.replace(/^v/i, '') }),
  ]);
  details.append(el('div', { class: 'home-update-header' }, [
    el('img', { class: 'home-update-logo', src: './icons/icon-192-full.png', alt: '' }),
    identity,
  ]));

  const badgeText = isIncremental
    ? '轻量更新'
    : (update.updateScope === 'native' || recommendation.code === 'native-update-required' ? '需完整安装' : '完整更新');
  const badge = el('span', {
    class: `home-update-badge ${isIncremental ? 'is-incremental' : 'is-full'}`,
    text: badgeText,
  });
  identity.append(badge);

  const source = update.source === 'lan'
    ? ('同一 Wi-Fi 下的设备 ' + (update.peerHost ?? '')).trim()
    : update.source === 'github' ? 'GitHub 官方发布' : '官方更新服务';
  details.append(el('div', { class: 'home-update-meta' }, [
    el('span', { text: '当前版本 v' + LOCAL_APP_VERSION }),
    el('span', { text: source }),
  ]));

  const cleanNotes = sanitizeReleaseNotesForDisplay(update.releaseNotes).replace(/^#\s+.*更新说明\s*/, '').trim();
  if (cleanNotes) {
    details.append(el('section', { class: 'home-update-notes-wrapper' }, [
      el('h3', { text: '更新内容' }),
      renderFormattedReleaseNotes(cleanNotes.replace(/^\s*\d+[.)、]\s+/gm, '- ')),
    ]));
  }
  details.append(el('div', { class: 'home-update-safety-banner' }, [
    icon('shield'),
    el('span', { class: 'home-update-safety-text', text: '升级会保留服药记录、药品清单和库存数据。' }),
  ]));

  const recommendReasonText = !isIncremental && recommendation.incrementalAvailable
    ? '下载后按提示安装即可。'
    : recommendation.code === 'incremental-ready'
      ? '更新后自动刷新，无需重新安装。'
      : recommendation.reason;
  const recommendRow = el('div', {
    class: `home-update-recommend ${recommendFull ? 'is-full' : 'is-incremental'}`,
    'data-recommend': recommendFull ? 'full' : 'incremental',
    'data-reason-code': isIncremental ? recommendation.code : (recommendation.incrementalAvailable ? 'no-bundle' : recommendation.code),
  });
  const reason = el('span', {
    text: (recommendFull ? '下载完整包' : '轻量更新') + '，' + recommendReasonText,
  });
  recommendRow.append(el('span', { class: 'home-update-recommend-tag', text: '推荐' }), reason);
  details.append(recommendRow);

  const progressBox = el('div', { class: 'home-update-progress-box', role: 'status', hidden: true });
  const progressLabels = el('div', { class: 'home-update-progress-labels' });
  const progressText = el('span', { text: '正在下载...' });
  const progressDetail = el('span', { text: '0%' });
  progressLabels.append(progressText, progressDetail);
  const progressTrack = el('div', { class: 'home-update-progress-track', role: 'progressbar', 'aria-label': '下载进度' });
  const progressFill = el('div', { class: 'home-update-progress-fill' });
  progressTrack.append(progressFill);
  progressBox.append(progressLabels, progressTrack);
  footer.append(progressBox);
  const showProgress = (percent: number) => {
    const value = Math.max(0, Math.min(100, Math.round(percent)));
    progressTrack.setAttribute('aria-valuenow', String(value));
    progressFill.style.transform = 'scaleX(' + value / 100 + ')';
    progressDetail.textContent = value + '%';
  };

  // 7. 操作按钮区
  const actions = el('div', { class: 'home-update-actions' });
  const buttonsToDisable: HTMLButtonElement[] = [];

  let skippedClicked = false;

  const setButtonsDisabled = (disabled: boolean) => {
    for (const btn of buttonsToDisable) btn.disabled = disabled;
  };

  // 完整包下载安装逻辑
  const executeFullInstall = async (triggerBtn: HTMLButtonElement) => {
    if (triggerBtn.getAttribute('aria-busy') === 'true') return;
    triggerBtn.setAttribute('aria-busy', 'true');
    setButtonsDisabled(true);
    progressBox.hidden = false;
    showProgress(0);
    progressText.textContent = '准备下载安装包...';
    triggerBtn.textContent = '准备下载...';

    try {
      const apkPath = await downloadUpdate(update, (percent, received, total, info) => {
        showProgress(percent);
        if (info?.reconnecting) {
          const attemptText = info.attempt && info.maxAttempts ? `（第 ${info.attempt}/${info.maxAttempts} 次）` : '';
          progressText.textContent = `网络不稳定，正在重连${attemptText}...`;
          triggerBtn.textContent = '正在重连…';
          return;
        }
        const sizeLabel = total > 0
          ? `${(received / (1024 * 1024)).toFixed(1)}MB / ${(total / (1024 * 1024)).toFixed(1)}MB`
          : '正在下载安装包...';
        const speedText = formatDownloadSpeed(info?.speedBytesPerSec);
        const threadText = info?.threads && info.threads > 1 ? `${info.threads} 线程` : '';
        const parts = [
          info?.resumedFrom && info.resumedFrom > 0 ? '断点续传' : '',
          sizeLabel,
          speedText,
          threadText,
        ].filter(Boolean);
        progressText.textContent = parts.join(' · ');
        triggerBtn.textContent = `下载中 ${percent}%`;
      });
      toast(`已下载 v${update.version}，正在调起安装器`, 3200);
      await installApk(apkPath, update.source === 'lan' ? update.versionCode : undefined);
    } catch (error) {
      const msg = error instanceof Error ? error.message : '未知错误';
      toast(`更新失败：${msg}`, 4200);
    } finally {
      triggerBtn.removeAttribute('aria-busy');
      triggerBtn.textContent = '下载完整包';
      setButtonsDisabled(false);
      progressBox.hidden = true;
    }
  };

  const fullBtn = createButton({ label: '下载完整包', variant: recommendFull ? 'primary' : 'secondary' });
  fullBtn.onclick = () => void executeFullInstall(fullBtn);
  buttonsToDisable.push(fullBtn);

  // 秒级更新安装逻辑
  const executeIncrementalInstall = async (triggerBtn: HTMLButtonElement) => {
    if (triggerBtn.getAttribute('aria-busy') === 'true') return;
    triggerBtn.setAttribute('aria-busy', 'true');
    setButtonsDisabled(true);
    progressBox.hidden = false;
    showProgress(0);
    triggerBtn.textContent = '正在下载更新...';
    progressText.textContent = '正在下载更新内容...';

    try {
      await downloadAndApplyWebBundle(update, (status, info) => {
        triggerBtn.textContent = info?.reconnecting ? '正在重连…' : '更新中…';
        progressText.textContent = status;
        if (info && typeof info.percent === 'number') {
          showProgress(info.percent);
        }
      });
      toast(`已更新至 v${update.version}，正在刷新生效...`, 2500);
      setTimeout(() => {
        window.location.reload();
      }, 800);
    } catch (error) {
      const msg = error instanceof Error ? error.message : '未知错误';
      toast(`轻量更新未成功（${msg}），已切换为下载完整包`, 4200);
      triggerBtn.style.display = 'none';
      triggerBtn.removeAttribute('data-recommended');
      triggerBtn.parentElement!.hidden = true;
      fullBtn.classList.replace('ui-button-secondary', 'ui-button-primary');
      fullBtn.dataset.recommended = 'true';
      recommendRow.dataset.recommend = 'full';
      recommendRow.dataset.reasonCode = 'incremental-failed';
      reason.textContent = '轻量更新未成功，请下载完整包。';
      badge.textContent = '完整更新';
    } finally {
      triggerBtn.removeAttribute('aria-busy');
      triggerBtn.textContent = '轻量更新';
      setButtonsDisabled(false);
      progressBox.hidden = true;
      if (triggerBtn.hidden || triggerBtn.style.display === 'none') fullBtn.focus({ preventScroll: true });
    }
  };

  const choice = (button: HTMLButtonElement, bytes?: number) => {
    const wrap = el('div', { class: 'home-update-choice' }, [button]);
    const mb = formatUpdateSizeMb(bytes);
    if (mb) {
      wrap.append(el('span', { text: mb + ' MB' }));
      button.setAttribute('aria-description', mb + ' MB');
    }
    return wrap;
  };
  if (recommendFull) fullBtn.dataset.recommended = 'true';
  actions.append(choice(fullBtn, update.fileSize));
  if (isIncremental) {
    const light = createButton({ label: '轻量更新', variant: recommendFull ? 'secondary' : 'primary' });
    light.onclick = () => void executeIncrementalInstall(light);
    buttonsToDisable.push(light);
    if (recommendFull) actions.append(choice(light, update.bundleSize));
    else {
      light.dataset.recommended = 'true';
      actions.prepend(choice(light, update.bundleSize));
    }
  }

  const laterBtn = createButton({ label: '明天提醒', variant: 'text', onClick: () => handle.close() });
  const skipBtn = createButton({ label: '本次跳过', variant: 'text', ariaLabel: '本次跳过，不再提醒这个版本' });
  skipBtn.onclick = () => {
    skippedClicked = true;
    try {
      localStorage.setItem(DISMISSED_UPDATE_VERSION_KEY, update.version);
    } catch {
      /* ignore */
    }
    handle.close();
  };
  buttonsToDisable.push(skipBtn, laterBtn);
  footer.append(actions, el('div', { class: 'home-update-tools' }, [laterBtn, skipBtn]));

  const handle = openBottomSheet({
    label: `发现新版本 v${update.version}`,
    className: 'home-update-sheet',
    content: container,
    onClose: () => {
      activeHomeUpdateHandle = null;
      // 若用户未点击“本次跳过”（如点击遮罩关闭或按 Escape），记录当日已提醒日期
      if (!skippedClicked) {
        try {
          localStorage.setItem(LAST_UPDATE_PROMPT_DATE_KEY, toLocalDate(new Date()));
        } catch {
          /* ignore */
        }
      }
    },
  });

  activeHomeUpdateHandle = handle;
  return handle;
}

/**
 * 在满足条件时静默触发首页新版本更新弹窗。
 */
export function maybeShowHomeUpdatePrompt(): boolean {
  const update = getAvailableUpdate();
  if (!shouldShowHomeUpdatePrompt(update)) {
    return false;
  }
  openHomeUpdateBottomSheet(update!);
  return true;
}
