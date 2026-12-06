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

  if (!compact || item.desc) {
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

  const content = el('div');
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
        title: '系统通知权限',
        desc: notifReady
          ? '已允许发送用药通知，到点可正常送达。'
          : notifPerm === 'denied'
            ? '通知权限被拒绝，请在系统设置中开启通知。'
            : '开启后才能在到点时弹出服药提醒。',
        status: notifReady ? 'ready' : 'pending',
        badgeText: notifReady ? '已开启' : notifPerm === 'denied' ? '被拒绝' : '待开启',
        actionLabel: notifReady ? undefined : notifPerm === 'denied' && native ? '前往系统设置' : '开启通知',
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
        title: '精确闹钟权限',
        desc: exactReady
          ? '允许准点触发闹钟，不因省电延迟。'
          : '未允许精确闹钟，提醒可能会晚几分钟才响。',
        status: exactReady ? 'ready' : 'pending',
        badgeText: exactReady ? '已开启' : '待开启',
        actionLabel: exactReady || exactAlarm === 'unavailable' ? undefined : '允许精确闹钟',
        onAction: async () => {
          const cap = await requestExactAlarmCapability();
          if (cap === 'granted') {
            await runReminderOnce();
            toast('精确闹钟已开启');
          } else {
            toast('未开启精确闹钟，将尽力按时提醒');
          }
          await refresh();
        },
      });

      // 3. 全屏提醒权限
      const fullReady = fullScreen === 'granted';
      items.push({
        id: 'full-screen',
        title: '锁屏全屏提醒',
        desc: fullReady
          ? '锁屏状态下到点可直接亮屏弹出提醒。'
          : '未允许全屏提醒，到点只会出现在通知栏里。',
        status: fullReady ? 'ready' : 'pending',
        badgeText: fullReady ? '已开启' : fullScreen === 'unavailable' ? '不支持' : '待开启',
        actionLabel: fullScreen === 'denied' ? '允许全屏提醒' : undefined,
        onAction: async () => {
          await requestFullScreenAlarmCapability();
          toast('已打开系统设置，返回后会自动检查');
        },
      });

      // 4. 悬浮窗权限
      const overlayReady = overlay !== 'denied';
      items.push({
        id: 'overlay',
        title: '悬浮窗弹出权限',
        desc: overlayReady
          ? '使用其他应用时也能及时弹出全屏提醒。'
          : '未允许悬浮窗，玩手机时只会弹出顶部横幅。',
        status: overlayReady ? 'ready' : 'pending',
        badgeText: overlayReady ? '已开启' : '待开启',
        actionLabel: overlayReady ? undefined : '允许悬浮窗',
        onAction: async () => {
          await requestOverlayAlarmCapability();
          toast('已打开悬浮窗设置，返回后会自动检查');
        },
      });

      // 5. 电池优化白名单
      items.push({
        id: 'battery',
        title: '忽略电池优化（白名单）',
        desc: ignoring
          ? '已加入电池白名单，熄屏或省电模式下也能按时响铃。'
          : '允许后台持续运行，防止长时间熄屏后漏掉提醒。',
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
          title: '无障碍防退出保护',
          desc: accEnabled
            ? '已开启，扫码解除前可防止误触切回桌面并增强保活。'
            : '扫码确认服药前阻断切回桌面，也更不容易被系统清理。',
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
            ? `已识别 ${BRAND_LABEL_MAP[deviceInfo.matchedOem]}：建议开启自启动并在最近任务中给小药盒加锁。`
            : '请在手机管家里允许小药盒自启动，并在最近任务界面给卡片加锁。',
          status: 'manual',
          badgeText: isDetectedOem ? matchedGuide?.name ?? '厂商设置' : '建议操作',
          actionLabel: isDetectedOem && matchedGuide ? matchedGuide.jumpText : '打开应用设置',
          actionVariant: 'secondary',
          onAction: async () => {
            if (isDetectedOem) {
              const res = await openOemKeepAliveSettings(deviceInfo.matchedOem);
              if (res.openedAction === 'app_details_fallback') {
                toast('未能直接拉起厂商专属页，已打开系统应用设置');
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
            ? '网页端提醒状态'
            : allReady
              ? '关键保护已全部就绪'
              : `还有 ${pendingItems.length} 项待开启`,
        }),
      ]),
      el('span', {
        class: `settings-subcard-badge ${allReady ? 'is-primary' : 'is-warn'}`,
        text: !native ? '网页端' : allReady ? '已就绪' : '待处理',
      }),
    );
    const summaryDesc = el('div', {
      class: 'settings-subcard-desc',
      text: !native
        ? '网页端需保持页面打开才能准时提醒；每天要按时吃的药，建议安装 Android 手机 App。'
        : allReady
          ? '闹钟、通知与后台白名单都已配好，可以放心使用按时提醒。'
          : '完成下面置顶的权限项，可以避免锁屏不响铃或后台被系统清理。',
    });
    summaryCard.append(summaryHead, summaryDesc);
    host.append(summaryCard);

    // 待开启项置顶高亮
    if (pendingItems.length > 0) {
      const pendingList = el('div', { class: 'keepalive-check-list' }, pendingItems.map((item) => renderCheckItemCard(item)));
      host.append(createSubpageSection(`待开启（${pendingItems.length}）`, [pendingList], { iconName: 'bell-ring' }));
    }

    // 手动建议项（厂商自启动与后台加锁）
    if (manualItems.length > 0) {
      const manualList = el('div', { class: 'keepalive-check-list' }, manualItems.map((item) => renderCheckItemCard(item)));
      host.append(createSubpageSection('系统防清理建议', [manualList], { iconName: 'shield' }));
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
          el('span', { class: 'settings-nav-subtitle', text: readyItems.map((i) => i.title).join(' · ') }),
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
    const guideCard = el('div', { class: 'settings-subcard' });
    const guideBtn = createButton({
      label: '查看主流手机防杀指南',
      variant: 'secondary',
      icon: 'info',
      onClick: () => openKeepAliveGuideModal(deviceInfo.matchedOem),
    });
    guideCard.append(
      el('div', {
        class: 'settings-subcard-desc',
        text: '不同品牌手机（小米、华为、OPPO、vivo）的后台锁屏设置路径略有区别，可对照步骤检查。',
      }),
      guideBtn,
    );
    host.append(guideCard);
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
