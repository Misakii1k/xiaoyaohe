import { el, icon, toast } from '../../../ui/components';
import { openBottomSheet } from '../../../ui/primitives/BottomSheet';
import { createButton } from '../../../ui/primitives/Button';
import { navigate } from '../../../router';
import {
  isAppNotificationsEnabled,
  setAppNotificationsEnabled,
} from '../../../features/notificationPreference';
import {
  getPermission,
  isNativeReminderPlatform,
  notificationsSupported,
  requestPermission,
} from '../../../features/notifier';
import { rescheduleMedicationReminders } from '../../../features/reminderScheduler';
import {
  getAlarmRingtonePreference,
  stopRingtonePreview,
} from '../../../features/alarmRingtone';
import { isAlarmSlideUnlockEnabled } from '../../../features/alarmSlideUnlock';
import { getAlarmScanVerifyPreference } from '../../../features/alarmScanVerify';
import {
  getInventoryDeductionModeShortLabel,
  INVENTORY_DEDUCTION_MODE_CHANGE_EVENT,
} from '../../../features/inventoryDeductionMode';
import { openInventoryDeductionModeSheet } from '../../../ui/inventoryDeductionSheet';
import { nativeMedicationAlarmAvailable } from '../../../features/nativeMedicationAlarm';
import {
  checkReminderPermissionSummary,
  renderAlarmRingtoneCard,
  renderPeriodSettingsBody,
  renderScanVerifyCard,
  renderSlideUnlockCard,
  renderTestReminderCard,
} from '../panels/ReminderPanel';
import {
  createSettingsNavRow,
  createSubpageSection,
  renderSettingsSubpage,
} from '../components/subpagePrimitives';

export async function renderRemindersSubpage(
  root: HTMLElement,
  signal?: AbortSignal,
): Promise<() => void> {
  if (signal?.aborted) return () => {};

  const content = el('div', { class: 'settings-subpage-split settings-reminders-layout' });

  // 1. 按需权限异常引导条（权限全就绪时不占位；仅关键权限缺失时显示单行跳转）
  const permissionBannerSlot = el('div', { class: 'settings-perm-alert-slot settings-subpage-wide' });
  permissionBannerSlot.hidden = true;

  const refreshPermissionBanner = async () => {
    if (signal?.aborted) return;
    if (!isAppNotificationsEnabled()) {
      permissionBannerSlot.hidden = true;
      permissionBannerSlot.replaceChildren();
      return;
    }
    const summary = await checkReminderPermissionSummary();
    if (signal?.aborted) return;

    if (!summary.hasCriticalMissing) {
      permissionBannerSlot.hidden = true;
      permissionBannerSlot.replaceChildren();
      return;
    }

    const bannerBtn = el('button', {
      class: 'settings-perm-alert-bar',
      type: 'button',
      'data-testid': 'reminder-permission-alert',
    });
    const lead = el('span', { class: 'settings-perm-alert-lead' });
    lead.append(
      icon('bell-ring', 'settings-perm-alert-icon'),
      el('span', {
        class: 'settings-perm-alert-text',
        text: summary.isNative
          ? `还有 ${summary.missingCount} 项提醒权限未开启`
          : summary.notificationPerm === 'denied'
            ? '通知权限被拦截'
            : '通知权限未开启',
      }),
    );
    const cta = el('span', { class: 'settings-perm-alert-cta' });
    cta.append(
      el('span', { text: summary.isNative ? '去开启' : '开启' }),
      icon('chevron-right'),
    );
    bannerBtn.append(lead, cta);

    bannerBtn.onclick = async () => {
      if (summary.isNative) {
        navigate('/settings/keep-alive');
        return;
      }
      if (notificationsSupported() && getPermission() !== 'granted') {
        const res = await requestPermission();
        if (res === 'granted') toast('通知权限已开启');
        else if (res === 'denied') toast('通知被拒绝，请在浏览器设置里允许');
        void refreshPermissionBanner();
      } else {
        navigate('/settings/keep-alive');
      }
    };

    permissionBannerSlot.replaceChildren(bannerBtn);
    permissionBannerSlot.hidden = false;
  };

  // 2. 应用内提醒总开关卡片
  const switchCard = el('div', { class: 'settings-subcard settings-subpage-wide' });
  const renderSwitchCard = () => {
    const appEnabled = isAppNotificationsEnabled();
    switchCard.replaceChildren();
    const toggleRow = el('label', { class: 'settings-toggle-row settings-toggle-row-flush' });
    const toggleCopy = el('div', { class: 'settings-toggle-copy' }, [
      el('div', { class: 'settings-toggle-title', text: '用药提醒' }),
      ...(appEnabled ? [] : [el('div', { class: 'settings-toggle-desc', text: '已暂停，到点不提醒' })]),
    ]);
    const toggle = el('input', {
      type: 'checkbox',
      role: 'switch',
      'aria-label': '应用内用药提醒',
    }) as HTMLInputElement;
    toggle.checked = appEnabled;
    toggle.onchange = async () => {
      setAppNotificationsEnabled(toggle.checked);
      try {
        await rescheduleMedicationReminders();
      } catch {
        /* best-effort */
      }
      toast(toggle.checked ? '已开启应用内提醒' : '已暂停应用内提醒');
      renderSwitchCard();
      void refreshPermissionBanner();
    };
    toggleRow.append(toggleCopy, toggle);
    switchCard.append(toggleRow);
  };
  renderSwitchCard();

  // 3. 核心直出：时段列表（早/中/晚/睡前 + 自定义时段 + 点击编辑）
  const periodsContainer = el('div', { class: 'settings-periods-host' });
  const periodsSection = createSubpageSection('用药时段', [periodsContainer], {
    iconName: 'bell',
  });
  // 复用现有 renderPeriodSettingsBody（传一个虚拟面板宿主接收 chip 更新）
  const dummyPanelHost = el('div');
  await renderPeriodSettingsBody(periodsContainer, dummyPanelHost);
  if (signal?.aborted) return () => {};

  // 4. 紧凑单行入口：铃声 / 全屏防误触 / 扫码确认服药 / 测试提醒
  const ringtoneChip = () => ({
    text: getAlarmRingtonePreference() === 'morning_energy' ? '内置铃声' : '系统默认',
    tone: 'muted' as const,
  });

  const slideChip = () => ({
    text: isAlarmSlideUnlockEnabled() ? '已开启' : '未开启',
    tone: isAlarmSlideUnlockEnabled() ? ('ok' as const) : ('muted' as const),
  });

  const scanChip = () => {
    const pref = getAlarmScanVerifyPreference();
    return {
      text: pref.enabled ? '已开启' : '未开启',
      tone: pref.enabled ? ('ok' as const) : ('muted' as const),
    };
  };

  const isNativeAlarm = isNativeReminderPlatform() && nativeMedicationAlarmAvailable();

  const ringtoneRow = createSettingsNavRow({
    title: '提醒铃声',
    iconName: 'volume',
    chip: ringtoneChip(),
    testId: 'reminder-row-ringtone',
    onClick: () => {
      const sheetBody = el('div', { class: 'settings-sheet-stack' });
      const rerender = () => {
        sheetBody.replaceChildren(renderAlarmRingtoneCard(rerender));
        ringtoneRow.setStatus(ringtoneChip());
      };
      rerender();
      const closeBtn = createButton({
        label: '完成',
        variant: 'primary',
        onClick: () => sheet.close(),
      });
      const sheet = openBottomSheet({
        label: '提醒铃声',
        content: [
          sheetBody,
          el('div', { class: 'btn-row mt-3' }, [closeBtn]),
        ],
        onClose: () => {
          stopRingtonePreview();
          ringtoneRow.setStatus(ringtoneChip());
        },
      });
    },
  });

  const slideRow = createSettingsNavRow({
    title: '全屏防误触',
    iconName: 'lock',
    chip: slideChip(),
    testId: 'reminder-row-slide',
    onClick: () => {
      const sheetBody = el('div', { class: 'settings-sheet-stack' });
      const rerender = () => {
        sheetBody.replaceChildren(renderSlideUnlockCard(rerender));
        slideRow.setStatus(slideChip());
      };
      rerender();
      const closeBtn = createButton({
        label: '完成',
        variant: 'primary',
        onClick: () => sheet.close(),
      });
      const sheet = openBottomSheet({
        label: '全屏防误触',
        content: [
          sheetBody,
          el('div', { class: 'btn-row mt-3' }, [closeBtn]),
        ],
        onClose: () => slideRow.setStatus(slideChip()),
      });
    },
  });

  const scanRow = createSettingsNavRow({
    title: '扫码确认服药',
    iconName: 'scan',
    chip: scanChip(),
    testId: 'reminder-row-scan',
    onClick: () => {
      const sheetBody = el('div', { class: 'settings-sheet-stack' });
      const rerender = () => {
        sheetBody.replaceChildren(renderScanVerifyCard(rerender));
        scanRow.setStatus(scanChip());
      };
      rerender();
      const closeBtn = createButton({
        label: '完成',
        variant: 'primary',
        onClick: () => sheet.close(),
      });
      const sheet = openBottomSheet({
        label: '扫码确认服药',
        content: [
          sheetBody,
          el('div', { class: 'btn-row mt-3' }, [closeBtn]),
        ],
        onClose: () => scanRow.setStatus(scanChip()),
      });
    },
  });

  const deductionChip = () => ({
    text: getInventoryDeductionModeShortLabel(),
    tone: 'muted' as const,
  });

  const deductionRow = createSettingsNavRow({
    title: '扣库存时机',
    iconName: 'box',
    chip: deductionChip(),
    testId: 'reminder-row-deduction-mode',
    onClick: () => {
      openInventoryDeductionModeSheet(() => {
        deductionRow.setStatus(deductionChip());
      });
    },
  });

  const handleDeductionChange = () => {
    deductionRow.setStatus(deductionChip());
  };
  window.addEventListener(INVENTORY_DEDUCTION_MODE_CHANGE_EVENT, handleDeductionChange);

  const testRow = createSettingsNavRow({
    title: '测试提醒',
    iconName: 'bell-ring',
    chip: { text: isNativeAlarm ? '4 项' : '2 项', tone: 'muted' },
    testId: 'reminder-row-test',
    onClick: () => {
      const closeBtn = createButton({
        label: '完成',
        variant: 'primary',
        onClick: () => sheet.close(),
      });
      const sheet = openBottomSheet({
        label: '测试提醒',
        content: [
          renderTestReminderCard(),
          el('div', { class: 'btn-row mt-3' }, [closeBtn]),
        ],
      });
    },
  });

  const extrasCard = el('div', { class: 'settings-group-card settings-nav-card' }, [
    ringtoneRow.element,
    slideRow.element,
    scanRow.element,
    deductionRow.element,
    testRow.element,
  ]);
  const extrasSection = createSubpageSection('铃声与防误触', [extrasCard], {
    iconName: 'sparkles',
  });

  content.append(permissionBannerSlot, switchCard, periodsSection, extrasSection);
  renderSettingsSubpage({
    root,
    title: '时段与提醒',
    backFallback: '/settings',
    content,
  });

  void refreshPermissionBanner();

  const cleanup = () => {
    window.removeEventListener(INVENTORY_DEDUCTION_MODE_CHANGE_EVENT, handleDeductionChange);
    stopRingtonePreview();
  };
  return cleanup;
}
