import { createButton } from '../../../ui/primitives/Button';
import { el, icon, toast } from '../../../ui/components';
import {
  checkForAppUpdates,
  clearAvailableUpdate,
  downloadAndApplyWebBundle,
  downloadUpdate,
  formatDownloadSpeed,
  getAvailableUpdate,
  installApk,
  isApkDistributionAvailable,
  LOCAL_APP_VERSION,
  LOCAL_APP_VERSION_CODE,
  DEFAULT_MIN_NATIVE_BUNDLE_VERSION_CODE,
  type AvailableUpdate,
} from '../../../sync/lan/apkTransport';
import {
  formatUpdateSizeMb,
  recommendUpdateChannel,
  type UpdateRecommendation,
} from '../../../sync/lan/updateRecommendation';
import { sanitizeReleaseNotesForDisplay } from '../../../sync/lan/releaseNotesText';
import type { PanelChip, SettingsRenderPart } from '../types';
import { panel, setChip } from '../components/panelPrimitives';

/** 本次运行中秒级更新失败过的版本：重新渲染后改推荐完整包（两个按钮仍保留）。 */
const incrementalFailedVersions = new Set<string>();

function markIncrementalFailed(version: string): void {
  incrementalFailedVersions.add(version);
}

/** 测试用：清空秒级更新失败记录。 */
export function resetIncrementalFailures(): void {
  incrementalFailedVersions.clear();
}

export function recommendForUpdate(
  update: AvailableUpdate,
  localNativeVersionCode: number = LOCAL_APP_VERSION_CODE,
): UpdateRecommendation {
  return recommendUpdateChannel({
    localNativeVersionCode,
    targetVersionCode: update.versionCode,
    updateScope: update.updateScope,
    source: update.source,
    bundleUrl: update.bundleUrl,
    bundleSize: update.bundleSize,
    fileSize: update.fileSize,
    downloadUrl: update.downloadUrl,
    minNativeVersionCode: update.minNativeVersionCode,
    defaultMinNativeVersionCode: DEFAULT_MIN_NATIVE_BUNDLE_VERSION_CODE,
    incrementalFailed: incrementalFailedVersions.has(update.version),
  });
}

/**
 * 检查阶段已判定为只能完整安装、但推荐函数认为秒级可用的少见情况
 * （例如元数据缺秒级资源校验信息被降级）：统一给出「只提供完整安装包」的说法。
 */
function fullOnlyCode(rec: UpdateRecommendation): string {
  return rec.incrementalAvailable ? 'no-bundle' : rec.code;
}

function fullOnlyReason(rec: UpdateRecommendation): string {
  return rec.incrementalAvailable ? '这次更新需要安装完整安装包，下载后按提示安装即可。' : rec.reason;
}

export function renderAppUpdatePanel(): SettingsRenderPart {
  const update = getAvailableUpdate();
  const available = isApkDistributionAvailable();
  const chip: PanelChip = !available
    ? { text: '仅 App', tone: 'muted' }
    : update
      ? { text: `可更新 v${update.version}`, tone: 'info' }
      : { text: '已是最新', tone: 'ok' };

  let refreshFn: (() => void) | null = null;
  const p = panel({
    title: '应用更新',
    iconName: 'cloud',
    iconTone: 'blue',
    chip,
    renderBody: (body) => {
      const refresh = () => buildAppUpdateBody(body, p, available);
      refreshFn = refresh;
      queueMicrotask(refresh);
    },
  });

  // 监听可用更新变化（如自动同步发现新版本后）
  const onUpdate = () => {
    refreshFn?.();
    const nextUpdate = getAvailableUpdate();
    setChip(p, nextUpdate
      ? { text: `可更新 v${nextUpdate.version}`, tone: 'info' }
      : { text: '已是最新', tone: 'ok' });
  };
  window.addEventListener('medbox:app-update-changed', onUpdate);

  return {
    element: p,
    cleanup: () => window.removeEventListener('medbox:app-update-changed', onUpdate),
  };
}

export function appendFormattedInline(parent: HTMLElement, text: string): void {
  const sanitized = text.replaceAll('$\\to$', '→').replaceAll('\\to', '→');
  const regex = /(\*\*[^*]+\*\*|`[^`]+`)/g;
  let lastIndex = 0;
  let match: RegExpExecArray | null;

  while ((match = regex.exec(sanitized)) !== null) {
    if (match.index > lastIndex) {
      parent.append(document.createTextNode(sanitized.slice(lastIndex, match.index)));
    }
    const token = match[0];
    if (token.startsWith('**') && token.endsWith('**')) {
      parent.append(el('strong', { text: token.slice(2, -2) }));
    } else if (token.startsWith('`') && token.endsWith('`')) {
      parent.append(el('code', { class: 'app-update-code', text: token.slice(1, -1) }));
    }
    lastIndex = regex.lastIndex;
  }

  if (lastIndex < sanitized.length) {
    parent.append(document.createTextNode(sanitized.slice(lastIndex)));
  }
}

export function renderFormattedReleaseNotes(rawNotes: string): HTMLElement {
  const container = el('div', { class: 'app-update-release-notes' });
  const lines = rawNotes.split(/\r?\n/);

  for (const line of lines) {
    const trimmed = line.trim();
    if (!trimmed) continue;

    if (trimmed.startsWith('# ')) {
      const heading = el('div', { class: 'app-update-notes-h1' });
      appendFormattedInline(heading, trimmed.slice(2).trim());
      container.append(heading);
    } else if (trimmed.startsWith('## ')) {
      const heading = el('div', { class: 'app-update-notes-h2' });
      appendFormattedInline(heading, trimmed.slice(3).trim());
      container.append(heading);
    } else if (trimmed.startsWith('### ')) {
      const heading = el('div', { class: 'app-update-notes-h3' });
      appendFormattedInline(heading, trimmed.slice(4).trim());
      container.append(heading);
    } else if (/^\s*[-*]\s+/.test(line)) {
      const isSub = /^\s{2,}[-*]\s+/.test(line);
      const li = el('div', { class: `app-update-notes-li${isSub ? ' sub' : ''}` });
      const bullet = el('span', { class: 'app-update-notes-bullet', text: isSub ? '◦' : '•' });
      const content = el('span', { class: 'app-update-notes-li-content' });
      const itemText = line.replace(/^\s*[-*]\s+/, '');
      appendFormattedInline(content, itemText);
      li.append(bullet, content);
      container.append(li);
    } else {
      const p = el('div', { class: 'app-update-notes-p' });
      appendFormattedInline(p, trimmed);
      container.append(p);
    }
  }

  return container;
}

export function buildAppUpdateBody(
  body: HTMLElement,
  panelEl: HTMLElement,
  available: boolean,
): void {
  body.replaceChildren();

  const update = available ? getAvailableUpdate() : null;
  const card = el('section', { class: 'app-update-card' });
  const title = el('h2', { class: 'app-update-title', text: update ? '发现新版本' : '小药盒' });
  const identity = el('div', { class: 'app-update-identity' }, [
    title,
    el('strong', { class: 'app-update-version', text: 'v' + (update?.version ?? LOCAL_APP_VERSION) }),
  ]);
  const header = el('div', { class: 'app-update-header' }, [
    el('img', { class: 'app-update-logo', src: './icons/icon-192-full.png', alt: '' }),
    identity,
  ]);
  const status = el('div', { class: 'app-update-meta', role: 'status' });
  card.append(header, status);
  body.append(card);

  const showNotes = (raw: string) => {
    const clean = sanitizeReleaseNotesForDisplay(raw).replace(/^#\s+.*更新说明\s*/, '').trim();
    if (!clean) return;
    const notes = renderFormattedReleaseNotes(clean.replace(/^\s*\d+[.)、]\s+/gm, '- '));
    card.append(el('section', { class: 'app-update-changes' }, [
      el('h3', { text: update ? '更新内容' : '本版更新' }),
      notes,
    ]));
  };

  if (!update) {
    identity.append(el('span', { class: 'app-update-badge', text: available ? '正式版' : '网页版' }));
    if (!available) {
      status.textContent = '网页版会自动更新，无需手动安装。';
      showNotes(__APP_RELEASE_NOTES__);
      return;
    }
    status.textContent = '从官方服务和同一 Wi-Fi 下的设备查找更新。';
    const checkBtn = createButton({ label: '检查更新' });
    checkBtn.onclick = async () => {
      checkBtn.disabled = true;
      checkBtn.setAttribute('aria-busy', 'true');
      checkBtn.textContent = '检查中…';
      try {
        const found = await checkForAppUpdates({
          onStatus: (message) => {
            status.textContent = message;
          },
        });
        if (found) {
          toast(`发现新版本 v${found.version}`, 3000);
          setChip(panelEl, { text: `可更新 v${found.version}`, tone: 'info' });
          buildAppUpdateBody(body, panelEl, available);
        } else {
          status.textContent = '暂未发现新版本';
        }
      } catch (error) {
        const msg = error instanceof Error ? error.message : '未知错误';
        status.textContent = '检查失败，请重试。' + msg;
      } finally {
        checkBtn.removeAttribute('aria-busy');
        checkBtn.disabled = false;
        checkBtn.textContent = '检查更新';
      }
    };
    card.append(checkBtn);
    showNotes(__APP_RELEASE_NOTES__);
    card.append(el('div', { class: 'app-update-serving-badge' }, [
      icon('cloud'), el('span', { text: '可为同一 Wi-Fi 下的设备提供更新' }),
    ]));
    return;
  }

  const recommendation = recommendForUpdate(update);
  // 检查阶段已判定为只能完整安装（updateType === 'full'）或底层原生更新要求完整安装时，关闭秒级更新按钮
  const isIncremental = update.updateType === 'incremental' && recommendation.incrementalAvailable;
  const recommendFull = !isIncremental || recommendation.recommended === 'full';
  const badgeText = isIncremental
    ? '支持轻量更新'
    : (update.updateScope === 'native' || recommendation.code === 'native-update-required' ? '需完整安装' : '完整安装');
  const badge = el('span', { class: 'app-update-badge', text: badgeText });
  identity.append(badge);

  const bundleMb = formatUpdateSizeMb(update.bundleSize);
  const fullMb = formatUpdateSizeMb(update.fileSize);
  const source = update.source === 'lan'
    ? ('同一 Wi-Fi 下的设备 ' + (update.peerHost ?? '')).trim()
    : update.source === 'github' ? 'GitHub 官方发布' : '官方更新服务';
  status.append(
    el('span', { text: '当前版本 v' + LOCAL_APP_VERSION }),
    el('span', { text: source }),
  );
  if (update.releaseNotes) showNotes(update.releaseNotes);

  // 推荐方式 + 一句大白话理由
  const recommendRow = el('div', {
    class: `app-update-recommend ${recommendFull ? 'is-full' : 'is-incremental'}`,
    'data-recommend': recommendFull ? 'full' : 'incremental',
    'data-reason-code': isIncremental ? recommendation.code : fullOnlyCode(recommendation),
  });
  const reason = !isIncremental
    ? fullOnlyReason(recommendation)
    : recommendation.code === 'incremental-ready'
      ? '更新后自动刷新，无需重新安装。'
      : recommendation.reason;
  const suggestedAction = recommendFull ? (isIncremental ? '下载完整包' : '下载并安装') : '轻量更新';
  recommendRow.append(
    el('span', { class: 'app-update-recommend-tag', text: '推荐' }),
    el('span', {
      class: 'app-update-recommend-text',
      text: suggestedAction + '，' + reason,
    }),
  );

  const actions = el('div', { class: 'app-update-actions' }, [recommendRow]);
  card.append(actions);

  // 下载进度容器（初始隐藏）
  const progressBox = el('div', { class: 'app-update-progress-box', style: 'display: none;' });
  const progressLabels = el('div', { class: 'app-update-progress-labels' });
  const progressText = el('span', { text: '正在下载...' });
  const progressDetail = el('span', { text: '0%' });
  progressLabels.append(progressText, progressDetail);
  const progressTrack = el('div', { class: 'app-update-progress-track', role: 'progressbar', 'aria-label': '下载进度' });
  const progressFill = el('div', { class: 'app-update-progress-fill' });
  const showProgress = (percent: number) => {
    const value = Math.max(0, Math.min(100, Math.round(percent)));
    progressTrack.setAttribute('aria-valuenow', String(value));
    progressDetail.textContent = value + '%';
    progressFill.style.width = value + '%';
  };
  progressTrack.append(progressFill);
  progressBox.append(progressLabels, progressTrack);
  progressBox.setAttribute('role', 'status');
  actions.append(progressBox);

  const row = el('div', { class: 'app-update-downloads' });
  const downloadChoice = (button: HTMLButtonElement, mb: string | null | undefined) => {
    const choice = el('div', { class: 'app-update-choice' }, [button]);
    if (mb) {
      choice.append(el('span', { text: mb + ' MB' }));
      button.setAttribute('aria-description', mb + ' MB');
    }
    return choice;
  };
  const allActionButtons: HTMLButtonElement[] = [];

  const setButtonsDisabled = (disabled: boolean) => {
    for (const btn of allActionButtons) {
      btn.disabled = disabled;
    }
  };

  // 全量 APK 下载安装统一执行逻辑
  const executeFullInstall = async (triggerBtn: HTMLButtonElement) => {
    if (triggerBtn.getAttribute('aria-busy') === 'true') return;
    triggerBtn.setAttribute('aria-busy', 'true');
    setButtonsDisabled(true);
    progressBox.style.display = 'block';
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
      triggerBtn.textContent = isIncremental ? '下载完整包' : '下载并安装';
      setButtonsDisabled(false);
      progressBox.style.display = 'none';
    }
  };

  // 增量秒级热更新统一执行逻辑
  const executeIncrementalInstall = async (triggerBtn: HTMLButtonElement) => {
    if (triggerBtn.getAttribute('aria-busy') === 'true') return;
    triggerBtn.setAttribute('aria-busy', 'true');
    setButtonsDisabled(true);
    progressBox.style.display = 'block';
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
      toast(`轻量更新未成功（${msg}），已改推完整安装包`, 4200);
      // 记住本版本轻量更新失败：重新渲染后推荐完整包，两个按钮仍都保留
      markIncrementalFailed(update.version);
      buildAppUpdateBody(body, panelEl, available);
    } finally {
      triggerBtn.removeAttribute('aria-busy');
      triggerBtn.textContent = '轻量更新';
      setButtonsDisabled(false);
      progressBox.style.display = 'none';
    }
  };

  // 双通道固定保留：轻量更新可用时两个按钮都提供，推荐的那个排在前面并用主按钮样式；
  // 轻量更新不可用（底座过旧 / 没有增量资源 / 局域网来源）时只提供完整安装。
  if (isIncremental) {
    const incrementalBtn = createButton({ label: '轻量更新', variant: recommendFull ? 'secondary' : 'primary' });
    incrementalBtn.onclick = () => executeIncrementalInstall(incrementalBtn);
    allActionButtons.push(incrementalBtn);

    let fullBtn: HTMLButtonElement | null = null;
    if (update.downloadUrl) {
      fullBtn = createButton({ label: '下载完整包', variant: recommendFull ? 'primary' : 'secondary' });
      const btn = fullBtn;
      btn.onclick = () => executeFullInstall(btn);
      allActionButtons.push(btn);
    }
    const recommendedBtn = recommendFull && fullBtn ? fullBtn : incrementalBtn;
    recommendedBtn.dataset.recommended = 'true';
    const light = downloadChoice(incrementalBtn, bundleMb);
    const full = fullBtn && downloadChoice(fullBtn, fullMb);
    if (full && recommendFull) row.append(full, light);
    else row.append(light, ...(full ? [full] : []));
  } else {
    const fullOnlyBtn = createButton({ label: '下载并安装' });
    fullOnlyBtn.dataset.recommended = 'true';
    fullOnlyBtn.onclick = () => executeFullInstall(fullOnlyBtn);
    allActionButtons.push(fullOnlyBtn);
    row.append(downloadChoice(fullOnlyBtn, fullMb));
  }

  const recheckBtn = createButton({ label: '重新检查', variant: 'text' });
  const skipBtn = createButton({ label: '本次跳过', variant: 'text' });
  allActionButtons.push(recheckBtn, skipBtn);

  recheckBtn.onclick = async () => {
    setButtonsDisabled(true);
    recheckBtn.textContent = '检查中…';
    try {
      const found = await checkForAppUpdates({
        onStatus: (message) => {
          status.textContent = message;
        },
      });
      if (found) {
        toast(`已刷新版本：v${found.version}`, 3000);
        setChip(panelEl, { text: `可更新 v${found.version}`, tone: 'info' });
      } else {
        toast('暂未发现其他版本');
      }
    } catch {
      toast('检查失败');
    } finally {
      recheckBtn.disabled = false;
      recheckBtn.textContent = '重新检查';
      buildAppUpdateBody(body, panelEl, available);
    }
  };

  skipBtn.onclick = () => {
    clearAvailableUpdate();
    toast('已跳过本次更新');
    setChip(panelEl, { text: '已是最新', tone: 'ok' });
    buildAppUpdateBody(body, panelEl, available);
  };

  actions.append(row);
  card.append(el('div', { class: 'app-update-tools' }, [recheckBtn, skipBtn]));
}
