import { el, icon, toast } from '../../../ui/components';
import { openAvatarPicker } from '../../../ui/AvatarPicker';
import {
  DEFAULT_USER_PROFILE_NAME,
  getAvatarById,
  getActiveAvatarId,
  getUserProfileName,
  setUserProfileName,
} from '../../../ui/avatars';
import { openBottomSheet } from '../../../ui/primitives/BottomSheet';
import { createButton } from '../../../ui/primitives/Button';
import {
  getUserAvatar3dSvg,
  parseSvg,
} from '../../../ui/assets3d';
import type { IntakeLog, Medication } from '../../../db/schema';
export { createProfileStatCard, renderStatsGrid } from './StatsGrid';

export function openProfileNameSheet(onSaved?: (name: string) => void): void {
  const current = getUserProfileName();
  const title = el('h3', { class: 'sheet-title', text: '设置使用人名称' });
  const hint = el('p', {
    class: 'muted',
    style: 'margin:0 0 12px;font-size:13px;line-height:1.5;',
    text: '多台手机在局域网同步时，会用头像和名字区分是不是同一位使用人，帮你决定是否共用药品库存。',
  });
  const input = el('input', {
    type: 'text',
    maxLength: 24,
    autocomplete: 'off',
    placeholder: '例如：爸爸、妈妈、小明',
    value: current === DEFAULT_USER_PROFILE_NAME ? '' : current,
    style: 'width:100%;min-block-size:46px;padding:10px 14px;border-radius:12px;border:1px solid var(--color-border);background:var(--color-surface-solid);color:var(--color-text);font-size:15px;box-sizing:border-box;',
  });
  let sheetHandle: ReturnType<typeof openBottomSheet> | null = null;
  const saveBtn = createButton({
    label: '保存名称',
    variant: 'primary',
    onClick: () => {
      const saved = setUserProfileName(input.value);
      toast(`使用人已设为「${saved}」`);
      sheetHandle?.close();
      onSaved?.(saved);
    },
  });
  const cancelBtn = createButton({
    label: '取消',
    variant: 'secondary',
    onClick: () => sheetHandle?.close(),
  });
  input.addEventListener('keydown', (event) => {
    if (event.key === 'Enter') {
      event.preventDefault();
      saveBtn.click();
    }
  });
  const actions = el('div', {
    style: 'display:grid;grid-template-columns:1fr 1fr;gap:10px;margin-top:14px;',
  }, [cancelBtn, saveBtn]);
  sheetHandle = openBottomSheet({
    label: '设置使用人名称',
    content: [title, hint, input, actions],
    initialFocus: input,
  });
}

export function renderProfileHero(
  meds: readonly Medication[],
  logs: readonly IntakeLog[],
): HTMLElement {
  // 计算真实管理天数
  let daysManaging = 0;
  const timestamps: number[] = [];
  for (const log of logs) {
    if (log.ackAt) timestamps.push(log.ackAt);
    else if (log.dueAt) timestamps.push(log.dueAt);
    else if (log.updatedAt) timestamps.push(log.updatedAt);
  }
  for (const med of meds) {
    if (med.createdAt) timestamps.push(med.createdAt);
    else if (med.updatedAt) timestamps.push(med.updatedAt);
  }
  if (timestamps.length > 0) {
    const earliest = Math.min(...timestamps);
    const diffMs = Math.max(0, Date.now() - earliest);
    daysManaging = Math.max(1, Math.ceil(diffMs / (1000 * 60 * 60 * 24)));
  }

  const profileHero = el('div', { class: 'profile-hero-card' });
  const userRow = el('div', { class: 'profile-user-row' });
  const avatarWrap = el('button', {
    class: 'profile-avatar-wrap',
    type: 'button',
    'aria-label': '更换头像',
    title: '点击更换头像',
  });

  function renderAvatar(): void {
    const item = getAvatarById(getActiveAvatarId());
    avatarWrap.style.backgroundColor = item.bgColor;
    const avatarEl = item.imgUrl
      ? el('img', { class: 'profile-avatar-img', src: item.imgUrl, alt: item.name })
      : parseSvg(getUserAvatar3dSvg());
    const editBadge = el('div', { class: 'profile-avatar-edit-badge' });
    editBadge.append(icon('camera'));
    avatarWrap.replaceChildren(avatarEl, editBadge);
  }
  renderAvatar();

  avatarWrap.onclick = () => {
    openAvatarPicker(() => {
      renderAvatar();
    });
  };

  const nameText = el('span', { text: getUserProfileName() });
  const nameBtn = el('button', {
    class: 'profile-user-name',
    type: 'button',
    'aria-label': '修改使用人名称',
    title: '点击修改使用人名称',
    style: 'display:inline-flex;align-items:center;gap:6px;padding:0;border:0;background:transparent;text-align:left;cursor:pointer;',
  }, [nameText, icon('edit')]);
  nameBtn.onclick = () => {
    openProfileNameSheet((saved) => {
      nameText.textContent = saved;
    });
  };
  const onProfileChange = () => {
    nameText.textContent = getUserProfileName();
  };
  window.addEventListener('medbox:profile-change', onProfileChange);

  const userInfo = el('div', { class: 'profile-user-info' });
  userInfo.append(
    nameBtn,
    el('div', {
      class: 'profile-user-sub',
      text: daysManaging > 0 ? `已管理用药 ${daysManaging} 天` : '日常用药本机记录',
    }),
  );
  userRow.append(avatarWrap, userInfo);

  const takenCount = logs.filter((l) => l.status === 'taken').length || logs.length;
  const streakBadge = el('div', { class: 'profile-streak-badge' });
  streakBadge.append(icon('check'));
  streakBadge.append(el('span', {
    text: `已记录 ${takenCount} 次服药`,
  }));

  profileHero.append(userRow, streakBadge);
  return profileHero;
}

