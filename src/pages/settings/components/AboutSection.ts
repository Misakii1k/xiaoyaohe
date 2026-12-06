import { el, icon, type IconName } from '../../../ui/components';
import appIconUrl from '../../../assets/images3d/app-icon.png';

export function renderAboutSection(): HTMLElement {
  const aboutSection = el('section', { class: 'settings-group-section settings-about-section' });

  const aboutCard = el('div', { class: 'settings-group-card settings-about-card settings-about-center' });

  // 1. 居中 App 图标与光晕底座
  const logoWrap = el('div', { class: 'settings-about-logo-wrap' });
  const logo = el('img', {
    class: 'settings-about-logo',
    src: appIconUrl,
    alt: '小药盒 App 图标',
    loading: 'lazy',
    decoding: 'async',
  });
  logoWrap.append(logo);

  // 2. 居中标题与版本药丸
  const title = el('h2', { class: 'settings-about-app-name', text: '小药盒' });

  // 3. 版本胶囊
  const badgeWrap = el('div', { class: 'settings-about-badge-wrap' });
  const versionBadge = el('span', { class: 'settings-about-badge', text: `v${__APP_VERSION__}` });
  badgeWrap.append(versionBadge);

  // 4. 品牌简介
  const intro = el('div', {
    class: 'settings-about-intro',
    text: '数据保存在本机，无广告，不用注册账号。',
  });

  // 5. 2x2 特性磁贴
  const createTile = (tileTitle: string, tileDesc: string, iconName: IconName, tone: string) => {
    const tile = el('div', { class: `settings-about-tile tone-${tone}` });
    const tileHead = el('div', { class: 'settings-about-tile-head' });
    const tileIcon = el('span', { class: 'settings-about-tile-icon' });
    tileIcon.append(icon(iconName));
    const titleEl = el('span', { class: 'settings-about-tile-title', text: tileTitle });
    tileHead.append(tileIcon, titleEl);
    const descEl = el('span', { class: 'settings-about-tile-desc', text: tileDesc });
    tile.append(tileHead, descEl);
    return tile;
  };

  const highlights = el('div', { class: 'settings-about-grid' }, [
    createTile('定时服药', '按时提醒记录', 'bell', 'amber'),
    createTile('药箱余量', '缺药提前提示', 'box', 'emerald'),
    createTile('本机存储', '不上传服务器', 'shield', 'teal'),
    createTile('家庭同步', '同网直接互传', 'cloud', 'blue'),
  ]);

  // 6. 底部健康声明
  const disclaimer = el('div', {
    class: 'settings-about-disclaimer muted',
    text: '提醒与建议仅供参考，不替代医生诊断。',
  });

  aboutCard.append(logoWrap, title, badgeWrap, intro, highlights, disclaimer);
  aboutSection.append(aboutCard);
  return aboutSection;
}
