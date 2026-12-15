import { el, icon, toast } from '../../../ui/components';
import { createButton } from '../../../ui/primitives/Button';
import {
  getExactAlarmCapability,
  getFullScreenAlarmCapability,
  getOverlayAlarmCapability,
  getPermission,
  isNativeReminderPlatform,
  notificationsSupported,
  refreshFullScreenAlarmCapability,
  refreshOverlayAlarmCapability,
  requestExactAlarmCapability,
  requestFullScreenAlarmCapability,
  requestOverlayAlarmCapability,
  requestPermission,
} from '../../../features/notifier';
import { runOnce as runReminderOnce } from '../../../features/reminderScheduler';
import {
  checkAccessibilityGuardEnabled,
  nativeMedicationAlarmAvailable,
  openAccessibilityGuardSettings,
} from '../../../features/nativeMedicationAlarm';
import {
  getDeviceKeepAliveInfo,
  isIgnoringBatteryOptimizations,
  openAppSettings,
  openOemKeepAliveSettings,
  requestIgnoreBatteryOptimizations,
  type OemBrand,
} from '../../../features/keepAlive';
import { OEM_GUIDES, openKeepAliveGuideModal } from '../panels/KeepAlivePanel';
import {
  createSubpageSection,
  renderSettingsSubpage,
} from '../components/subpagePrimitives';

interface CheckItem {
  id: string;
  title: string;
  desc: string;
  status: 'ready' | 'pending' | 'manual';
  badgeText: string;
  actionLabel?: string;
  actionVariant?: 'primary' | 'secondary';
  onAction?: () => void | Promise<void>;
  secondaryLabel?: string;
  onSecondary?: () => void | Promise<void>;
}

const BRAND_LABEL_MAP: Record<OemBrand, string> = {
  xiaomi: '小米 / 红米',
  huawei: '华为 / 荣耀',
  oppo: 'OPPO / 一加',
  vivo: 'vivo / iQOO',
  generic: '通用 Android',
};

function renderCheckItemCard(item: CheckItem, compact = false): HTMLElement {
  const card = el('div', {
    class: `keepalive-check-item${compact ? ' is-compact' : ''}${item.status === 'pending' ? ' is-pending' : ''}`,
  });

  const head = el('div', { class: 'keepalive-check-head' });
  const titleWrap = el('div', { class: 'keepalive-check-title-wrap' });
  const statusIcon = el('span', {
    class: `keepalive-check-dot is-${item.status}`,
    'aria-hidden': 'true',
  });
  statusIcon.append(icon(item.status === 'ready' ? 'check' : item.status === 'pending' ? 'bell-ring' : 'shield'));
  titleWrap.append(
    statusIcon,
    el('span', { class: 'keepalive-check-title', text: item.title }),
  );
  const badge = el('span', {
    class: `settings-subcard-badge ${item.status === 'ready' ? 'is-primary' : item.status === 'pending' ? 'is-warn' : ''}`,
    text: item.badgeText,
  });
  head.append(titleWrap, badge);
  card.append(head);

  if (!compact && item.desc) {
    card.append(el('div', { class: 'keepalive-check-desc', text: item.desc }));
  }

  if (item.actionLabel && item.onAction) {
    const row = el('div', { class: 'btn-row mt-2' });
    const primary = createButton({
      label: item.actionLabel,
      variant: item.actionVariant ?? (item.status === 'pending' ? 'primary' : 'secondary'),
      onClick: () => void item.onAction?.(),
    });
    row.append(primary);
    if (item.secondaryLabel && item.onSecondary) {
      const sec = createButton({
        label: item.secondaryLabel,
        variant: 'secondary',
        onClick: () => void item.onSecondary?.(),
      });
      row.append(sec);
    }
    card.append(row);
  }

  return card;
}

export async function renderKeepAliveSubpage(
  root: HTMLElement,
  signal?: AbortSignal,
): Promise<() => void> {
  if (signal?.aborted) return () => {};

  const content = el('div', { class: 'settings-subpage-split' });
  const host = el('div', { class: 'settings-subpage-stack' });
  content.append(host);

  let readyExpanded = false;

  const refresh = async () => {
    if (signal?.aborted) return;

    const native = isNativeReminderPlatform();
    const isNativeAlarm = native && nativeMedicationAlarmAvailable();
    const supported = notificationsSupported();
    const notifPerm = supported ? getPermission() : 'denied';
    const exactAlarm = native ? getExactAlarmCapability() : 'granted';
    const fullScreen = native ? getFullScreenAlarmCapability() : 'granted';
    const overlay = native ? getOverlayAlarmCapability() : 'granted';

    const [ignoring, accEnabled, deviceInfo] = await Promise.all([
      native ? isIgnoringBatteryOptimizations().catch(() => false) : Promise.resolve(false),
      isNativeAlarm ? checkAccessibilityGuardEnabled().catch(() => false) : Promise.resolve(false),
      isNativeAlarm
        ? getDeviceKeepAliveInfo().catch(() => ({
          manufacturer: '',
          brand: '',
          model: '',
          sdkInt: 0,
          matchedOem: 'generic' as OemBrand,
        }))
        : Promise.resolve({
          manufacturer: '',
          brand: '',
          model: '',
          sdkInt: 0,
          matchedOem: 'generic' as OemBrand,
        }),
    ]);

    if (signal?.aborted) return;

    if (native) {
      void refreshFullScreenAlarmCapability();
      void refreshOverlayAlarmCapability();
    }

    const items: CheckItem[] = [];

    // 1. 系统通知权限（网页端与原生端均适用）
    if (supported) {
      const notifReady = notifPerm === 'granted';
      items.push({
        id: 'notification',
        title: '系统通知',
        desc: notifPerm === 'denied' ? '请在系统设置中允许通知。' : '到点接收服药通知。',
        status: notifReady ? 'ready' : 'pending',
        badgeText: notifReady ? '已开启' : notifPerm === 'denied' ? '被拒绝' : '待开启',
        actionLabel: notifReady ? undefined : notifPerm === 'denied' && native ? '系统设置' : '开启通知',
        onAction: async () => {
          if (notifPerm === 'denied' && native) {
            await openAppSettings();
            return;
          }
          const r = await requestPermission();
          if (r === 'granted') toast('已开启系统通知');
          else if (r === 'denied') toast('被拒绝，请在系统设置里开启');
          await refresh();
        },
      });
    }

    if (native) {
      // 2. 精确闹钟
      const exactReady = exactAlarm === 'granted';
      items.push({
        id: 'exact-alarm',
        title: '精确闹钟',
        desc: '防止提醒延迟。',
        status: exactReady ? 'ready' : 'pending',
        badgeText: exactReady ? '已开启' : '待开启',
        actionLabel: exactReady || exactAlarm === 'unavailable' ? undefined : '允许',
        onAction: async () => {
          const cap = await requestExactAlarmCapability();
          if (cap === 'granted') {
            await runReminderOnce();
            toast('精确闹钟已开启');
          } else {
            toast('未开启精确闹钟');
          }
          await refresh();
        },
      });

      // 3. 全屏提醒权限
      const fullReady = fullScreen === 'granted';
      items.push({
        id: 'full-screen',
        title: '锁屏全屏提醒',
        desc: '锁屏时直接亮屏弹出。',
        status: fullReady ? 'ready' : 'pending',
        badgeText: fullReady ? '已开启' : fullScreen === 'unavailable' ? '不支持' : '待开启',
        actionLabel: fullScreen === 'denied' ? '允许' : undefined,
        onAction: async () => {
          await requestFullScreenAlarmCapability();
          toast('已打开系统设置，返回后自动检查');
        },
      });

      // 4. 悬浮窗权限
      const overlayReady = overlay !== 'denied';
      items.push({
        id: 'overlay',
        title: '悬浮窗权限',
        desc: '亮屏使用其他应用时全屏弹出。',
        status: overlayReady ? 'ready' : 'pending',
        badgeText: overlayReady ? '已开启' : '待开启',
        actionLabel: overlayReady ? undefined : '允许',
        onAction: async () => {
          await requestOverlayAlarmCapability();
          toast('已打开悬浮窗设置，返回后自动检查');
        },
      });

      // 5. 电池优化白名单
      items.push({
        id: 'battery',
        title: '电池白名单',
        desc: '熄屏省电时不断开后台。',
        status: ignoring ? 'ready' : 'pending',
        badgeText: ignoring ? '已允许' : '待开启',
        actionLabel: ignoring ? '应用设置' : '加入白名单',
        actionVariant: ignoring ? 'secondary' : 'primary',
        onAction: async () => {
          if (ignoring) {
            await openAppSettings();
            return;
          }
          const ok = await requestIgnoreBatteryOptimizations();
          toast(ok ? '已加入电池优化白名单' : '未加入，可稍后再试');
          await refresh();
        },
      });

      if (isNativeAlarm) {
        // 6. 无障碍防退出保护（仅一份，不再与提醒页重复）
        items.push({
          id: 'accessibility',
          title: '无障碍防退出',
          desc: '扫码解除前防止退回桌面。',
          status: accEnabled ? 'ready' : 'pending',
          badgeText: accEnabled ? '已开启' : '未开启',
          actionLabel: accEnabled ? '管理' : '去开启',
          actionVariant: accEnabled ? 'secondary' : 'primary',
          onAction: async () => {
            await openAccessibilityGuardSettings();
            await refresh();
          },
        });

        // 7. 厂商自启动与后台运行 + 多任务卡片加锁（手动确认类）
        const matchedGuide = OEM_GUIDES.find((o) => o.id === deviceInfo.matchedOem);
        const isDetectedOem = deviceInfo.matchedOem !== 'generic' && !!matchedGuide;
        items.push({
          id: 'oem-autostart',
          title: '自启动与后台加锁',
          desc: isDetectedOem
            ? `${BRAND_LABEL_MAP[deviceInfo.matchedOem]}：允许自启动并在最近任务加锁。`
            : '允许自启动，并在最近任务中给小药盒加锁。',
          status: 'manual',
          badgeText: isDetectedOem ? matchedGuide?.name ?? '厂商设置' : '手动',
          actionLabel: isDetectedOem && matchedGuide ? matchedGuide.jumpText : '应用设置',
          actionVariant: 'secondary',
          onAction: async () => {
            if (isDetectedOem) {
              const res = await openOemKeepAliveSettings(deviceInfo.matchedOem);
              if (res.openedAction === 'app_details_fallback') {
                toast('已打开系统应用设置');
              }
            } else {
              await openAppSettings();
            }
          },
        });
      }
    }

    const pendingItems = items.filter((item) => item.status === 'pending');
    const manualItems = items.filter((item) => item.status === 'manual');
    const readyItems = items.filter((item) => item.status === 'ready');

    host.replaceChildren();

    // 顶部体检汇总卡
    const summaryCard = el('div', { class: 'settings-subcard keepalive-summary-card' });
    const summaryHead = el('div', { class: 'settings-subcard-header' });
    const allReady = pendingItems.length === 0;
    summaryHead.append(
      el('div', { class: 'settings-subcard-title-wrap' }, [
        el('span', {
          class: 'settings-subcard-title',
          text: !native
            ? '网页端提醒'
            : allReady
              ? '权限与保活已就绪'
              : `还有 ${pendingItems.length} 项待开启`,
        }),
      ]),
      el('span', {
        class: `settings-subcard-badge ${allReady ? 'is-primary' : 'is-warn'}`,
        text: !native ? '网页端' : allReady ? '已就绪' : '待处理',
      }),
    );
    summaryCard.append(summaryHead);
    if (!native) {
      summaryCard.append(el('div', {
        class: 'settings-subcard-desc',
        text: '页面关掉后可能延迟，建议安装手机 App。',
      }));
    }
    host.append(summaryCard);

    // 待开启项置顶高亮
    if (pendingItems.length > 0) {
      const pendingList = el('div', { class: 'keepalive-check-list' }, pendingItems.map((item) => renderCheckItemCard(item)));
      host.append(createSubpageSection(`待开启（${pendingItems.length}）`, [pendingList], { iconName: 'bell-ring' }));
    }

    // 手动建议项（厂商自启动与后台加锁）
    if (manualItems.length > 0) {
      const manualList = el('div', { class: 'keepalive-check-list' }, manualItems.map((item) => renderCheckItemCard(item)));
      host.append(createSubpageSection('防清理设置', [manualList], { iconName: 'shield' }));
    }

    // 已就绪项紧凑折叠区
    if (readyItems.length > 0) {
      const foldCard = el('div', { class: 'settings-group-card keepalive-ready-fold' });
      const foldBtn = el('button', {
        class: 'settings-nav-row keepalive-ready-toggle',
        type: 'button',
        'aria-expanded': String(readyExpanded),
      });
      const foldLead = el('span', { class: 'settings-nav-lead' });
      const foldIcon = el('span', { class: 'settings-nav-icon', 'aria-hidden': 'true' });
      foldIcon.append(icon('check'));
      foldLead.append(
        foldIcon,
        el('span', { class: 'settings-nav-copy' }, [
          el('span', { class: 'settings-nav-title', text: `已就绪保护（${readyItems.length} 项）` }),
        ]),
      );
      const foldTrailing = el('span', { class: 'settings-nav-trailing' });
      const foldChevron = el('span', {
        class: `settings-nav-chevron${readyExpanded ? ' is-rotated' : ''}`,
        'aria-hidden': 'true',
      });
      foldChevron.append(icon('chevron-right'));
      foldTrailing.append(foldChevron);
      foldBtn.append(foldLead, foldTrailing);

      const readyBody = el('div', { class: 'keepalive-ready-body' });
      readyBody.hidden = !readyExpanded;
      readyBody.append(...readyItems.map((item) => renderCheckItemCard(item, true)));

      foldBtn.onclick = () => {
        readyExpanded = !readyExpanded;
        foldBtn.setAttribute('aria-expanded', String(readyExpanded));
        foldChevron.classList.toggle('is-rotated', readyExpanded);
        readyBody.hidden = !readyExpanded;
      };

      foldCard.append(foldBtn, readyBody);
      host.append(foldCard);
    }

    // 底部防杀指南按钮
    const guideBtn = createButton({
      label: '主流手机防杀指南',
      variant: 'secondary',
      icon: 'info',
      onClick: () => openKeepAliveGuideModal(deviceInfo.matchedOem),
    });
    host.append(guideBtn);
  };

  renderSettingsSubpage({
    root,
    title: '权限与后台保活',
    backFallback: '/settings',
    content,
  });

  await refresh();

  const onVisibility = () => {
    if (document.visibilityState === 'visible') {
      void refresh();
    }
  };
  document.addEventListener('visibilitychange', onVisibility);

  return () => {
    document.removeEventListener('visibilitychange', onVisibility);
  };
}
