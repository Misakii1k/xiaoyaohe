import QRCode from 'qrcode';
import { scanCodeFromImage, startScan, type Scanner } from '../../features/scanner';
import { el, icon, toast } from '../../ui/components';
import { openBottomSheet, type BottomSheetHandle } from '../../ui/primitives/BottomSheet';
import { createButton } from '../../ui/primitives/Button';
import { createStepper } from '../../ui/primitives/Stepper';
import { getAvatarById, getActiveAvatarId, getUserProfileName } from '../../ui/avatars';
import { openProfileNameSheet } from '../../pages/settings/components/ProfileHero';
import { isLanSyncAvailable } from './nativeTransport';
import type { LanSyncContentOptions } from './extras';
import {
  getLanSyncDeviceName,
  getLastLanSyncResult,
  joinLanSyncHost,
  setLanSyncDeviceName,
  startLanSyncHost,
  type HostedLanSyncSession,
  type LanSyncPolicyDecision,
  type LanSyncProgress,
  type LanSyncSessionResult,
} from './session';
import {
  compareLanOwnerProfiles,
  formatLanTime,
  getLocalOwnerProfile,
  isLanAllowRemoteOverwrite,
  policyLabel,
  setLanAllowRemoteOverwrite,
  type LanDeviceSummary,
  type LanOwnerProfile,
  type LanSyncPolicy,
} from './policy';
import {
  forgetPeer,
  listKnownPeers,
  setPeerShareInventory,
} from './knownPeers';
import {
  MAX_INTERVAL_MINUTES,
  getAutoSyncIntervalMinutes,
  setAutoSyncIntervalMinutes,
  isAutoSyncEnabled,
  isLanAutoSyncSilent,
  pausePersistentHost,
  setAutoSyncEnabled,
  setLanAutoSyncSilent,
  triggerManualJoinAll,
  type ManualJoinSummary,
} from './autoSync';

export interface LanSyncSettingsPart {
  element: HTMLElement;
  cleanup: () => void;
}

let panelSequence = 0;

export interface LanSyncPanelOptions {
  layout?: 'panel' | 'subpage';
}

export function getLanSyncSummaryChip(): { text: string; tone: 'ok' | 'warn' | 'muted' } {
  const available = isLanSyncAvailable();
  if (!available) return { text: '仅 App', tone: 'muted' };
  const peers = listKnownPeers();
  if (peers.length > 0) return { text: `已配对 ${peers.length} 台`, tone: 'ok' };
  const lastResult = getLastLanSyncResult();
  if (lastResult) return { text: '已同步', tone: 'ok' };
  return { text: '未连接', tone: 'muted' };
}

export function renderLanSyncSettingsPanel(
  routeSignal?: AbortSignal,
  options?: LanSyncPanelOptions,
): LanSyncSettingsPart {
  const isSubpage = options?.layout === 'subpage';
  const available = isLanSyncAvailable();
  const lastResult = getLastLanSyncResult();
  const panel = el('section', { class: isSubpage ? 'lan-sync-subpage' : 'panel lan-sync-panel' });
  const bodyId = `lan-sync-panel-body-${++panelSequence}`;
  const head = el('button', {
    class: 'panel-head',
    type: 'button',
    'aria-expanded': 'false',
    'aria-controls': bodyId,
  });
  const lead = el('span', { class: 'panel-lead' });
  const panelIcon = el('span', { class: 'panel-icon panel-icon-sky', 'aria-hidden': 'true' });
  panelIcon.append(icon('cloud'));
  lead.append(panelIcon, el('span', { class: 'panel-title', text: '家庭同步' }));
  const trailing = el('span', { class: 'panel-right' });
  const chip = el('span', {
    class: `panel-chip ${lastResult ? 'tone-ok' : available ? 'tone-muted' : 'tone-warn'}`,
    text: lastResult ? '已同步' : available ? '未连接' : '仅 App',
  });
  chip.hidden = true;
  chip.setAttribute('aria-hidden', 'true');
  trailing.append(chip, icon('chevron-right', 'panel-chevron'));
  head.append(lead, trailing);

  const body = el('div', { class: isSubpage ? 'lan-sync-subpage-body' : 'panel-body' });
  body.id = bodyId;
  if (!isSubpage) {
    body.hidden = true;
    body.setAttribute('inert', '');
  }
  const info = el('div', { class: 'banner info' }, [
    el('span', { text: '两台手机连着同一个 Wi-Fi 时，可以直接互相传。数据不经过网上的服务器。' }),
  ]);
  const inventoryNote = el('p', {
    class: 'muted lan-sync-note',
    text: '默认按条目合并，库存各自独立；若两台手机属于同一使用人或共用同一药箱，可勾选共用库存。',
  });
  const ownerRow = el('div', { class: 'lan-sync-owner-bar' });
  const renderLocalOwnerBar = (): void => {
    const avatar = getAvatarById(getActiveAvatarId());
    const name = getUserProfileName();
    const avatarImg = el('img', {
      class: 'lan-sync-owner-avatar',
      src: avatar.imgUrl,
      alt: avatar.name,
    });
    const textWrap = el('div', { class: 'lan-sync-owner-copy' }, [
      el('strong', { text: `当前使用人：${name}` }),
      el('span', { class: 'muted', text: '用于配对时核对是否为同一人' }),
    ]);
    const editBtn = createButton({
      label: '修改',
      variant: 'secondary',
      onClick: () => openProfileNameSheet(() => renderLocalOwnerBar()),
    });
    ownerRow.replaceChildren(avatarImg, textWrap, editBtn);
  };
  renderLocalOwnerBar();
  const onProfileChange = () => renderLocalOwnerBar();
  window.addEventListener('medbox:profile-change', onProfileChange);
  window.addEventListener('medbox:avatar-change', onProfileChange);
  const nameInput = el('input', {
    class: 'lan-sync-device-input',
    type: 'text',
    maxLength: 80,
    autocomplete: 'off',
    value: getLanSyncDeviceName(),
  });
  nameInput.id = `lan-sync-device-name-${panelSequence}`;
  const nameField = el('div', { class: 'field lan-sync-device-field' }, [
    el('label', { htmlFor: nameInput.id, text: '这台手机叫' }),
    nameInput,
  ]);

  const allowOverwrite = el('input', {
    type: 'checkbox',
    id: `lan-sync-allow-overwrite-${panelSequence}`,
  });
  allowOverwrite.checked = isLanAllowRemoteOverwrite();
  allowOverwrite.onchange = () => setLanAllowRemoteOverwrite(allowOverwrite.checked);
  const allowField = el('label', {
    class: 'lan-sync-toggle-card',
    htmlFor: allowOverwrite.id,
  }, [
    allowOverwrite,
    el('div', { class: 'lan-sync-toggle-copy' }, [
      el('strong', { text: '允许整库覆盖' }),
      el('span', { text: '对方选覆盖时替换本机数据' }),
    ]),
  ]);

  const autoSyncToggle = el('input', {
    type: 'checkbox',
    id: `lan-sync-auto-${panelSequence}`,
  });
  autoSyncToggle.checked = isAutoSyncEnabled();
  autoSyncToggle.onchange = () => {
    setAutoSyncEnabled(autoSyncToggle.checked);
    toast(autoSyncToggle.checked
      ? `已开启每 ${getAutoSyncIntervalMinutes()} 分钟自动同步`
      : '已关闭自动同步');
    renderPeersList();
  };
  const autoSyncField = el('label', {
    class: 'lan-sync-toggle-card',
    htmlFor: autoSyncToggle.id,
  }, [
    autoSyncToggle,
    el('div', { class: 'lan-sync-toggle-copy' }, [
      el('strong', { text: '自动同步' }),
      el('span', { text: '已配对设备自动保持同步' }),
    ]),
  ]);

  const interval = createStepper({
    value: getAutoSyncIntervalMinutes(),
    min: 1,
    max: MAX_INTERVAL_MINUTES,
    unit: '分钟',
    ariaLabel: '自动同步间隔',
  });
  interval.input.id = `lan-sync-interval-${panelSequence}`;
  interval.input.onchange = () => {
    try {
      interval.input.value = String(setAutoSyncIntervalMinutes(Number(interval.input.value)));
    } catch {
      interval.input.value = String(getAutoSyncIntervalMinutes());
      toast('未能保存自动同步间隔');
    }
  };
  const intervalField = el('div', { class: 'field' }, [
    el('label', { htmlFor: interval.input.id, text: '自动同步间隔（最短 1 分钟）' }),
    interval.root,
  ]);

  const silentToggle = el('input', {
    type: 'checkbox',
    id: `lan-sync-auto-silent-${panelSequence}`,
  });
  silentToggle.checked = isLanAutoSyncSilent();
  const silentHint = el('span', {
    text: '关闭时遇到覆盖需手动确认',
  });
  silentToggle.onchange = () => {
    setLanAutoSyncSilent(silentToggle.checked);
    toast(silentToggle.checked
      ? '已开启冲突静默处理'
      : '已关闭冲突静默处理');
  };
  const silentField = el('label', {
    class: 'lan-sync-toggle-card',
    htmlFor: silentToggle.id,
  }, [
    silentToggle,
    el('div', { class: 'lan-sync-toggle-copy' }, [
      el('strong', { text: '冲突时静默处理' }),
      silentHint,
    ]),
  ]);

  const peersCountBadge = el('span', { class: 'settings-subcard-badge', text: '0 台' });
  const peersBox = el('div', { class: 'lan-sync-peers' });
  const renderPeersList = (): void => {
    peersBox.replaceChildren();
    const peers = listKnownPeers();
    peersCountBadge.textContent = `${peers.length} 台`;
    if (!isSubpage || peers.length === 0) {
      peersBox.append(el('div', {
        class: 'muted lan-sync-peers-title',
        text: peers.length ? `已配对 ${peers.length} 台设备` : '暂无已配对设备',
      }));
    }
    for (const peer of peers) {
      const row = el('div', { class: 'lan-sync-peer-row' });
      const topLine = el('div', { class: 'lan-sync-peer-top' });
      const peerLead = el('div', { class: 'lan-sync-peer-lead' });
      if (peer.ownerAvatarId) {
        const avatar = getAvatarById(peer.ownerAvatarId);
        peerLead.append(el('img', {
          class: 'lan-sync-peer-avatar',
          src: avatar.imgUrl,
          alt: peer.ownerName || peer.deviceName,
        }));
      }
      const titleText = peer.ownerName
        ? `${peer.ownerName} · ${peer.deviceName}`
        : peer.deviceName;
      peerLead.append(el('strong', { class: 'lan-sync-peer-name', text: titleText }));

      const forget = el('button', { class: 'btn text small lan-sync-forget-btn', type: 'button', text: '忘记' });
      forget.onclick = () => {
        forgetPeer(peer.deviceId);
        toast(`已忘记「${peer.deviceName}」`);
        renderPeersList();
      };
      topLine.append(peerLead, forget);

      const bottomLine = el('div', { class: 'lan-sync-peer-bottom' });
      bottomLine.append(el('span', { class: 'muted lan-sync-peer-addr', text: `${peer.host}:${peer.port}` }));
      const shareBtn = el('button', {
        class: `lan-sync-share-pill ${peer.shareInventory ? 'is-shared' : ''}`,
        type: 'button',
        'aria-pressed': String(Boolean(peer.shareInventory)),
        text: peer.shareInventory ? '共用库存' : '独立库存',
      });
      shareBtn.onclick = () => {
        const next = !peer.shareInventory;
        setPeerShareInventory(peer.deviceId, next);
        toast(next ? `已与「${peer.deviceName}」开启共用库存` : `已恢复与「${peer.deviceName}」独立库存`);
        renderPeersList();
      };
      bottomLine.append(shareBtn);

      row.append(topLine, bottomLine);
      peersBox.append(row);
    }
  };
  renderPeersList();

  const status = el('div', {
    class: 'lan-sync-status',
    role: 'status',
    'aria-live': 'polite',
    'aria-atomic': 'true',
  });
  renderLastResult(status, lastResult);

  // 额外同步内容勾选
  const inventoryCheckbox = el('input', { type: 'checkbox', id: `lan-sync-inventory-${panelSequence}` });
  const periodsCheckbox = el('input', { type: 'checkbox', id: `lan-sync-periods-${panelSequence}` });
  const photosCheckbox = el('input', { type: 'checkbox', id: `lan-sync-photos-${panelSequence}` });
  const apiCheckbox = el('input', { type: 'checkbox', id: `lan-sync-api-${panelSequence}` });
  // 只记录扫码同步的选择，不保存密钥本身，也不改变已配对设备的共享权限。
  const extras = { inventory: inventoryCheckbox, reminderPeriods: periodsCheckbox, photos: photosCheckbox, apiConfig: apiCheckbox };
  for (const [name, checkbox] of Object.entries(extras)) {
    const key = `medbox.lan-sync.extra.${name}.v1`;
    checkbox.checked = name === 'reminderPeriods';
    try {
      const saved = localStorage.getItem(key);
      if (saved !== null) checkbox.checked = saved === '1';
    } catch {
      // 本地存储不可用时沿用首次默认值。
    }
    checkbox.onchange = () => {
      try {
        localStorage.setItem(key, checkbox.checked ? '1' : '0');
      } catch {
        toast('此选择仅本次有效');
      }
    };
  }
  const extrasFieldset = el('fieldset', { class: 'lan-sync-extras' }, [
    el('legend', { text: '额外同步（可选）' }),
    el('div', { class: 'lan-sync-extras-grid' }, [
      el('label', { class: 'lan-sync-extras-item', htmlFor: inventoryCheckbox.id }, [
        inventoryCheckbox,
        icon('box'),
        el('span', { text: '药品库存余量（同一使用人/共用同一药箱）' }),
      ]),
      el('label', { class: 'lan-sync-extras-item', htmlFor: periodsCheckbox.id }, [
        periodsCheckbox,
        icon('bell'),
        el('span', { text: '各时段提醒时间与方式' }),
      ]),
      el('label', { class: 'lan-sync-extras-item', htmlFor: photosCheckbox.id }, [
        photosCheckbox,
        icon('image'),
        el('span', { text: '药品照片' }),
      ]),
      el('label', { class: 'lan-sync-extras-item', htmlFor: apiCheckbox.id }, [
        apiCheckbox,
        icon('sparkles'),
        el('span', { text: 'AI 服务商与密钥（加密传输）' }),
      ]),
    ]),
  ]);

  const showCode = actionButton('send', '显示连接码');
  const scanCode = actionButton('scan', '扫一扫连接', 'tonal');
  const actions = el('div', { class: 'btn-row lan-sync-actions' }, [showCode, scanCode]);
  // 一键同步：立即对所有已配对设备做一次 join，不等下次轮询。
  const syncAllBtn = actionButton('retry', '同步所有设备', 'tonal');
  const syncAllRow = el('div', { class: 'btn-row lan-sync-syncall-row' }, [syncAllBtn]);

  const buildPreferenceSummary = (): string => (
    autoSyncToggle.checked ? `每 ${getAutoSyncIntervalMinutes()} 分钟` : '手动'
  );

  if (isSubpage) {
    // 瘦身子页主屏：核心同步操作 + 已配对设备 + 紧凑单行「同步偏好设置」入口
    const transferCard = el('div', { class: 'settings-subcard' });
    const transferHead = el('div', { class: 'settings-subcard-header' });
    transferHead.append(
      el('div', { class: 'settings-subcard-title-wrap' }, [
        el('span', { class: 'settings-subcard-title', text: '面对面同步' }),
      ]),
      el('span', {
        class: `settings-subcard-badge ${available ? 'is-primary' : 'is-warn'}`,
        text: available ? '同 Wi-Fi 直连' : '仅 App 可用',
      }),
    );
    const shortNote = el('p', {
      class: 'settings-subcard-desc lan-sync-short-desc',
      text: '同一 Wi-Fi 下直接互传，不经过服务器。',
    });
    transferCard.append(transferHead, shortNote);
    if (!available) {
      showCode.disabled = true;
      scanCode.disabled = true;
      syncAllBtn.disabled = true;
      transferCard.append(el('div', {
        class: 'banner warn',
        text: '请在 Android App 里使用家庭同步。',
      }));
    }
    transferCard.append(actions, syncAllRow, status);

    const peersCard = el('div', { class: 'settings-subcard' });
    const peersHead = el('div', { class: 'settings-subcard-header' });
    peersHead.append(
      el('div', { class: 'settings-subcard-title-wrap' }, [
        el('span', { class: 'settings-subcard-title', text: '已配对设备' }),
      ]),
      peersCountBadge,
    );
    peersCard.append(peersHead, peersBox);

    // 同步偏好设置单行入口（极简单行：无冗余副标题，右侧状态短词）
    const prefRow = el('button', {
      class: 'settings-nav-row',
      type: 'button',
      'data-testid': 'lan-sync-preferences-row',
    });
    const prefLead = el('span', { class: 'settings-nav-lead' });
    const prefIcon = el('span', { class: 'settings-nav-icon', 'aria-hidden': 'true' });
    prefIcon.append(icon('gear'));
    const prefCopy = el('span', { class: 'settings-nav-copy' });
    const prefTitle = el('span', { class: 'settings-nav-title', text: '同步偏好设置' });
    prefCopy.append(prefTitle);
    prefLead.append(prefIcon, prefCopy);

    const prefTrailing = el('span', { class: 'settings-nav-trailing' });
    const prefStatus = el('span', {
      class: 'settings-nav-status tone-muted',
      text: buildPreferenceSummary(),
    });
    const prefChevron = el('span', { class: 'settings-nav-chevron', 'aria-hidden': 'true' });
    prefChevron.append(icon('chevron-right'));
    prefTrailing.append(prefStatus, prefChevron);
    prefRow.append(prefLead, prefTrailing);

    const prefCard = el('div', { class: 'settings-group-card settings-nav-card' }, [prefRow]);

    const openPreferencesSheet = () => {
      const sheetTitle = el('h3', { class: 'lan-sync-sheet-title', text: '同步偏好设置' });
      const sheetBody = el('div', { class: 'settings-sheet-stack' }, [
        ownerRow,
        nameField,
        extrasFieldset,
        allowField,
        autoSyncField,
        intervalField,
        silentField,
      ]);
      const doneBtn = createButton({
        label: '完成',
        variant: 'primary',
        onClick: () => sheet.close(),
      });
      const sheet = openBottomSheet({
        label: '同步偏好设置',
        content: [sheetTitle, sheetBody, el('div', { class: 'btn-row mt-3' }, [doneBtn])],
        onClose: () => {
          prefStatus.textContent = buildPreferenceSummary();
          if (activeSheet === sheet) activeSheet = null;
        },
      });
      activeSheet = sheet;
    };
    prefRow.onclick = openPreferencesSheet;

    body.append(transferCard, peersCard, prefCard);
    panel.append(body);
    document.body.classList.add('lan-sync-panel-active');
  } else {
    const introCard = el('div', { class: 'settings-subcard' });
    const introHead = el('div', { class: 'settings-subcard-header' });
    introHead.append(
      el('div', { class: 'settings-subcard-title-wrap' }, [
        el('span', { class: 'settings-subcard-title', text: '本机与连接说明' }),
      ]),
      el('span', {
        class: `settings-subcard-badge ${available ? 'is-primary' : 'is-warn'}`,
        text: available ? '局域网直连' : '仅 App 可用',
      }),
    );
    introCard.append(introHead, info, inventoryNote, ownerRow, nameField);
    if (!available) {
      showCode.disabled = true;
      scanCode.disabled = true;
      syncAllBtn.disabled = true;
      introCard.append(el('div', {
        class: 'banner warn',
        text: '请在 Android App 里使用家庭同步。',
      }));
    }

    const policyCard = el('div', { class: 'settings-subcard' });
    const policyHead = el('div', { class: 'settings-subcard-header' });
    policyHead.append(
      el('div', { class: 'settings-subcard-title-wrap' }, [
        el('span', { class: 'settings-subcard-title', text: '同步策略' }),
      ]),
    );
    policyCard.append(policyHead, allowField, autoSyncField, intervalField, silentField);

    const transferCard = el('div', { class: 'settings-subcard' });
    const transferHead = el('div', { class: 'settings-subcard-header' });
    transferHead.append(
      el('div', { class: 'settings-subcard-title-wrap' }, [
        el('span', { class: 'settings-subcard-title', text: '设备与传输' }),
      ]),
    );
    transferCard.append(transferHead, peersBox, extrasFieldset, actions, syncAllRow, status);

    body.append(introCard, policyCard, transferCard);
    panel.append(head, body);
  }

  let disposed = false;
  let activeSheet: BottomSheetHandle | null = null;
  let hostedSession: HostedLanSyncSession | null = null;
  let scanController: AbortController | null = null;
  let scanner: Scanner | null = null;

  head.onclick = () => {
    const open = panel.classList.toggle('open');
    head.setAttribute('aria-expanded', String(open));
    body.hidden = !open;
    document.body.classList.toggle('lan-sync-panel-active', open);
    if (open) body.removeAttribute('inert');
    else body.setAttribute('inert', '');
  };

  nameInput.onchange = () => {
    try {
      nameInput.value = setLanSyncDeviceName(nameInput.value);
    } catch (error) {
      toast(errorMessage(error));
      nameInput.value = getLanSyncDeviceName();
    }
  };

  showCode.onclick = () => void runHostFlow();
  scanCode.onclick = () => void openScannerSheet();
  syncAllBtn.onclick = () => void runSyncAllFlow();

  const cleanup = (): void => {
    if (disposed) return;
    disposed = true;
    document.body.classList.remove('lan-sync-panel-active');
    window.removeEventListener('medbox:profile-change', onProfileChange);
    window.removeEventListener('medbox:avatar-change', onProfileChange);
    scanController?.abort();
    scanController = null;
    const currentScanner = scanner;
    scanner = null;
    if (currentScanner) void currentScanner.stop();
    activeSheet?.close();
    activeSheet = null;
    const currentHost = hostedSession;
    hostedSession = null;
    if (currentHost) void currentHost.close();
    routeSignal?.removeEventListener('abort', cleanup);
  };
  routeSignal?.addEventListener('abort', cleanup, { once: true });

  return { element: panel, cleanup };

  async function runHostFlow(): Promise<void> {
    if (disposed || hostedSession || !available) return;
    setActionsBusy(true);
    setStatus(status, 'info', '正在准备连接码');
    const resumeAutoSync = await pausePersistentHost();
    try {
      const deviceName = setLanSyncDeviceName(nameInput.value);
      const syncOptions = getSyncOptions();
      const session = await startLanSyncHost({
        signal: routeSignal,
        deviceName,
        onProgress: (progress) => setProgress(status, progress),
        syncOptions,
        choosePolicy: (input) => promptLanSyncPolicy(input),
      });
      if (disposed) {
        await session.close();
        return;
      }
      hostedSession = session;
      const sheet = await openInvitationSheet(session);
      if (disposed) {
        sheet.close();
        return;
      }
      activeSheet = sheet;
      const result = await session.completion;
      if (disposed) return;
      setResultChip(chip, result);
      renderLastResult(status, result);
      renderPeersList();
      toast(resultNeedsAttention(result) ? '同步完成，请查看提示' : `已与${result.peerName}同步`);
      sheet.close();
    } catch (error) {
      if (!disposed && errorMessage(error) !== '同步已取消。') {
        setStatus(status, 'warn', errorMessage(error));
        toast(errorMessage(error), 4200);
      }
    } finally {
      const session = hostedSession;
      hostedSession = null;
      if (session) void session.close();
      const sheet = activeSheet;
      activeSheet = null;
      sheet?.close();
      resumeAutoSync();
      if (!disposed) setActionsBusy(false);
    }
  }

  async function openInvitationSheet(session: HostedLanSyncSession): Promise<BottomSheetHandle> {
    const title = el('h3', { class: 'lan-sync-sheet-title', text: '请让另一台手机扫这个码' });
    const canvas = document.createElement('canvas');
    canvas.className = 'lan-sync-qr';
    canvas.setAttribute('aria-label', '家庭同步连接码');
    const countdown = el('div', { class: 'muted lan-sync-countdown' });
    const close = actionButton('close', '关闭连接码', 'tonal');
    await QRCode.toCanvas(canvas, session.invitation.uri, {
      width: 320,
      margin: 4,
      errorCorrectionLevel: 'M',
      color: { dark: '#151918', light: '#ffffff' },
    });
    let timer = 0;
    let sheet!: BottomSheetHandle;
    const updateCountdown = () => {
      const seconds = Math.max(0, Math.ceil((session.invitation.expiresAt - Date.now()) / 1_000));
      countdown.textContent = seconds > 0 ? `还可使用 ${seconds} 秒` : '连接码已过期';
      if (seconds === 0) {
        setStatus(status, 'warn', '这个连接码已经过期，请重新生成。');
        sheet.close();
      }
    };
    sheet = openBottomSheet({
      label: '家庭同步连接码',
      content: [title, canvas, countdown, close],
      initialFocus: close,
      onClose: () => {
        window.clearInterval(timer);
        if (activeSheet === sheet) activeSheet = null;
        if (hostedSession === session) void session.close();
      },
    });
    close.onclick = () => sheet.close();
    updateCountdown();
    timer = window.setInterval(updateCountdown, 1_000);
    return sheet;
  }

  async function openScannerSheet(): Promise<void> {
    if (disposed || scanController || !available) return;
    setActionsBusy(true);
    const controller = new AbortController();
    scanController = controller;
    const reader = el('div', { class: 'lan-sync-reader' });
    reader.id = `lan-sync-reader-${Date.now()}-${panelSequence}`;
    const scanStatus = el('div', {
      class: 'banner info',
      role: 'status',
      'aria-live': 'polite',
      text: '请对准另一台手机上的连接码',
    });
    const albumInput = el('input', {
      type: 'file',
      accept: 'image/*',
      hidden: true,
      'aria-label': '从相册选择连接码',
    });
    const album = actionButton('image', '从相册选择', 'tonal');
    const close = actionButton('close', '关闭', 'text');
    const actionRow = el('div', { class: 'btn-row lan-sync-scan-actions' }, [album, close]);
    let processing = false;
    let sheet!: BottomSheetHandle;
    const stopScanner = async () => {
      const current = scanner;
      scanner = null;
      if (current) await current.stop();
    };
    const finish = () => {
      controller.abort();
      void stopScanner();
      if (scanController === controller) scanController = null;
      if (activeSheet === sheet) activeSheet = null;
      if (!disposed) setActionsBusy(false);
    };
    sheet = openBottomSheet({
      label: '扫一扫连接',
      content: [el('h3', { class: 'lan-sync-sheet-title', text: '扫一扫连接' }), reader, scanStatus, actionRow, albumInput],
      initialFocus: close,
      onClose: finish,
    });
    activeSheet = sheet;
    close.onclick = () => sheet.close();
    album.onclick = () => albumInput.click();
    albumInput.onchange = async () => {
      const file = albumInput.files?.[0];
      albumInput.value = '';
      if (!file || processing || controller.signal.aborted) return;
      const result = await scanCodeFromImage(file);
      if (!result) {
        scanStatus.className = 'banner warn';
        scanStatus.textContent = '没有认出连接码，请换一张更清楚的图片。';
        return;
      }
      await handleInvitation(result.raw);
    };
    try {
      const started = await startScan({
        containerId: reader.id,
        onScan: (result) => void handleInvitation(result.raw),
        onError: () => {
          scanStatus.className = 'banner warn';
          scanStatus.textContent = '相机打不开，也可以从相册选择连接码。';
        },
      });
      if (controller.signal.aborted || disposed) await started.stop();
      else scanner = started;
    } catch {
      scanStatus.className = 'banner warn';
      scanStatus.textContent = '相机打不开，也可以从相册选择连接码。';
    }

    async function handleInvitation(raw: string): Promise<void> {
      if (processing || controller.signal.aborted || disposed) return;
      processing = true;
      await scanner?.pause();
      scanStatus.className = 'banner info';
      scanStatus.textContent = '正在连接';
      const resumeAutoSync = await pausePersistentHost();
      try {
        const result = await joinLanSyncHost(raw, {
          signal: controller.signal,
          deviceName: setLanSyncDeviceName(nameInput.value),
          syncOptions: getSyncOptions(),
          allowRemoteOverwrite: allowOverwrite.checked,
          onProgress: (progress) => {
            scanStatus.className = 'banner info';
            scanStatus.textContent = progress.message;
            setProgress(status, progress);
          },
        });
        if (controller.signal.aborted || disposed) return;
        setResultChip(chip, result);
        renderLastResult(status, result);
        renderPeersList();
        toast(resultNeedsAttention(result) ? '同步完成，请查看提示' : `已与${result.peerName}同步`);
        sheet.close();
      } catch (error) {
        if (controller.signal.aborted || disposed) return;
        scanStatus.className = 'banner warn';
        scanStatus.textContent = errorMessage(error);
        processing = false;
        await scanner?.resume();
      } finally {
        resumeAutoSync();
      }
    }
  }

  function getSyncOptions(): LanSyncContentOptions | undefined {
    const inventory = inventoryCheckbox.checked;
    const reminderPeriods = periodsCheckbox.checked;
    const photos = photosCheckbox.checked;
    const apiConfig = apiCheckbox.checked;
    if (!inventory && !reminderPeriods && !photos && !apiConfig) return undefined;
    return { inventory, reminderPeriods, photos, apiConfig };
  }

  function setActionsBusy(busy: boolean): void {
    showCode.disabled = busy || !available;
    scanCode.disabled = busy || !available;
    syncAllBtn.disabled = busy || !available;
    for (const button of [showCode, scanCode, syncAllBtn]) {
      if (busy) button.setAttribute('aria-busy', 'true');
      else button.removeAttribute('aria-busy');
    }
  }

  async function runSyncAllFlow(): Promise<void> {
    if (disposed || !available) return;
    if (syncAllBtn.getAttribute('aria-busy') === 'true') return;
    const peers = listKnownPeers();
    if (peers.length === 0) {
      toast('还没有已配对设备，请先扫码配对一次');
      return;
    }
    setActionsBusy(true);
    setStatus(status, 'info', `正在同步 ${peers.length} 台设备...`);
    try {
      const summary: ManualJoinSummary = await triggerManualJoinAll();
      if (disposed) return;
      const parts: string[] = [];
      if (summary.joined > 0) parts.push(`已同步 ${summary.joined} 台`);
      if (summary.skipped > 0) parts.push(`跳过 ${summary.skipped} 台（请手动确认）`);
      if (summary.failed > 0) parts.push(`失败 ${summary.failed} 台`);
      const message = parts.length > 0
        ? parts.join('，')
        : '没有需要同步的设备';
      const tone: 'ok' | 'warn' = summary.failed > 0 ? 'warn' : 'ok';
      setStatus(status, tone, message);
      toast(message);
      // 同步完成后刷新最近一次结果展示
      const latest = getLastLanSyncResult();
      if (latest) renderLastResult(status, latest);
    } catch (error) {
      if (disposed) return;
      setStatus(status, 'warn', errorMessage(error));
      toast(errorMessage(error), 4200);
    } finally {
      if (!disposed) setActionsBusy(false);
    }
  }
}

function actionButton(
  iconName: Parameters<typeof icon>[0],
  label: string,
  tone = '',
): HTMLButtonElement {
  const button = el('button', {
    class: `btn ${tone}`.trim(),
    type: 'button',
  });
  button.append(icon(iconName), el('span', { text: label }));
  return button;
}

function setProgress(element: HTMLElement, progress: LanSyncProgress): void {
  setStatus(element, progress.stage === 'complete' ? 'ok' : 'info', progress.message);
}

function setStatus(element: HTMLElement, tone: 'info' | 'ok' | 'warn', message: string): void {
  element.className = `lan-sync-status banner ${tone}`;
  element.textContent = message;
}

function renderLastResult(element: HTMLElement, result: LanSyncSessionResult | null): void {
  if (!result) {
    element.className = 'lan-sync-status muted';
    element.textContent = '还没有同步过';
    return;
  }
  const when = new Date(result.completedAt).toLocaleString('zh-CN', {
    month: 'numeric',
    day: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
  });
  const notices: string[] = [];
  if (result.conflictCount > 0) {
    notices.push(`请核对 ${result.conflictCount} 条同时修改的资料`);
  }
  if (result.inventoryConflicts.length > 0) {
    notices.push(`请核对 ${result.inventoryConflicts.length} 条同时修改的药品资料`);
  }
  if (result.remindersNeedAttention) {
    notices.push('请重新打开应用后检查提醒');
  }
  setStatus(
    element,
    notices.length > 0 ? 'warn' : 'ok',
    notices.length > 0
      ? `${when} 已同步；${notices.join('；')}。`
      : `${when} 已与${result.peerName}同步`,
  );
}

function resultNeedsAttention(result: LanSyncSessionResult): boolean {
  return result.conflictCount > 0 ||
    result.inventoryConflicts.length > 0 ||
    result.remindersNeedAttention;
}

function setResultChip(chip: HTMLElement, result: LanSyncSessionResult): void {
  const needsAttention = resultNeedsAttention(result);
  chip.className = `panel-chip ${needsAttention ? 'tone-warn' : 'tone-ok'}`;
  chip.textContent = needsAttention ? '需检查' : '已同步';
}

function errorMessage(error: unknown): string {
  return error instanceof Error ? error.message : '资料没有传完，请重新同步。';
}


function renderOwnerMini(owner?: LanOwnerProfile): HTMLElement {
  const avatar = getAvatarById(owner?.avatarId || getActiveAvatarId());
  const wrap = el('div', {
    style: 'display:flex;align-items:center;gap:8px;margin-top:6px;',
  });
  wrap.append(
    el('img', {
      src: avatar.imgUrl,
      alt: owner?.name || '未设置使用人',
      style: 'width:28px;height:28px;border-radius:999px;object-fit:cover;flex-shrink:0;border:1px solid var(--color-border);',
    }),
    el('span', {
      style: 'font-size:13px;font-weight:600;color:var(--color-text);',
      text: owner?.name || '未设置使用人',
    }),
  );
  return wrap;
}

function deviceCard(title: string, summary: LanDeviceSummary, recommended: boolean): HTMLElement {
  const card = el('div', {
    style: `padding:12px 14px;border-radius:14px;border:1px solid ${recommended ? 'var(--color-primary)' : 'var(--color-border,#eeedf2)'};background:var(--color-surface-solid,#fff);`,
  });
  card.append(
    el('div', {
      style: 'display:flex;justify-content:space-between;gap:8px;align-items:center',
    }, [
      el('strong', { text: `${title} · ${summary.deviceName}` }),
      recommended
        ? el('span', {
          style: 'font-size:11px;font-weight:700;color:var(--color-primary);white-space:nowrap;flex-shrink:0;',
          text: '推荐',
        })
        : el('span', { text: '' }),
    ]),
    renderOwnerMini(summary.owner),
    el('div', { class: 'muted', style: 'font-size:12.5px;margin-top:6px;line-height:1.5' }, [
      el('div', { text: `最近更新：${formatLanTime(summary.dataUpdatedAt)} · 药品 ${summary.medicationCount} 种` }),
      el('div', { text: `库存摘要：${summary.inventoryHint}` }),
    ]),
  );
  return card;
}

function promptLanSyncPolicy(input: {
  local: LanDeviceSummary;
  remote: LanDeviceSummary;
  recommended: LanSyncPolicy;
  knownShareInventory?: boolean;
}): Promise<LanSyncPolicyDecision> {
  return new Promise((resolve) => {
    let settled = false;
    const localOwner = input.local.owner ?? getLocalOwnerProfile();
    const ownerComparison = compareLanOwnerProfiles(localOwner, input.remote.owner);
    const shareCheckbox = el('input', {
      type: 'checkbox',
      id: `lan-sync-confirm-share-${Date.now()}`,
    });
    shareCheckbox.checked = input.knownShareInventory !== undefined
      ? input.knownShareInventory
      : ownerComparison.suggestShareInventory;

    const finish = (policy: LanSyncPolicy) => {
      if (settled) return;
      settled = true;
      const shareInventory = shareCheckbox.checked;
      sheet.close();
      resolve({ policy, shareInventory });
    };
    const title = el('h3', { class: 'lan-sync-sheet-title', text: '确认使用人与同步方式' });
    const ownerBanner = el('div', {
      class: `banner ${ownerComparison.status === 'same' ? 'ok' : 'info'}`,
      style: 'margin-bottom:10px',
    }, [
      el('span', { text: `${ownerComparison.label}：${ownerComparison.detail}` }),
    ]);
    const recLocal = input.recommended === 'overwrite-local';
    const recRemote = input.recommended === 'overwrite-remote';
    const cards = el('div', { style: 'display:grid;gap:10px;margin-bottom:12px' }, [
      deviceCard('本机', input.local, recLocal),
      deviceCard('对方', input.remote, recRemote),
    ]);
    const shareRow = el('label', {
      class: 'lan-sync-toggle-card',
      htmlFor: shareCheckbox.id,
      style: 'margin-bottom:12px',
    }, [
      shareCheckbox,
      el('div', { class: 'lan-sync-toggle-copy' }, [
        el('strong', { text: '共用药品库存余量' }),
        el('span', { text: '同一使用人或共用同一药箱时开启；不同使用人请保持关闭' }),
      ]),
    ]);
    const recLabel = policyLabel(input.recommended);
    const recTip = el('p', {
      class: 'muted',
      style: 'font-size:12.5px;line-height:1.45;margin:0 0 10px',
      text: `推荐采用「${recLabel}」，保留双方各自新增和打卡记录。`,
    });
    const useMerge = actionButton('check', '按条目合并（推荐）', input.recommended === 'merge' ? undefined : 'tonal');
    const useLocal = actionButton('send', '用本机覆盖对方', recLocal ? undefined : 'tonal');
    const useRemote = actionButton('send', '用对方覆盖本机', recRemote ? undefined : 'tonal');
    useMerge.onclick = () => finish('merge');
    useLocal.onclick = () => finish('overwrite-local');
    useRemote.onclick = () => finish('overwrite-remote');
    const secondaryRow = el('div', {
      style: 'display:grid;grid-template-columns:1fr 1fr;gap:8px;width:100%;',
    }, [useLocal, useRemote]);
    const actions = el('div', {
      style: 'display:flex;flex-direction:column;gap:8px;',
    }, [useMerge, secondaryRow]);
    const sheet = openBottomSheet({
      label: '确认使用人与同步方式',
      content: [title, ownerBanner, cards, shareRow, recTip, actions],
      initialFocus: recRemote ? useRemote : recLocal ? useLocal : useMerge,
      onClose: () => {
        if (!settled) {
          settled = true;
          resolve({ policy: input.recommended, shareInventory: shareCheckbox.checked });
        }
      },
    });
  });
}
