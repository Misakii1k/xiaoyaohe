// @vitest-environment happy-dom
import 'fake-indexeddb/auto';
import { beforeEach, describe, expect, it } from 'vitest';
import { renderLanSyncSettingsPanel } from '../src/sync/lan/settingsPanel';
import {
  renderSettingsPage,
  renderSettingsSubpageRoute,
  type SettingsSubpageSection,
} from '../src/pages/Settings';

describe('layered settings home and subpage architecture', () => {
  beforeEach(() => {
    localStorage.clear();
    document.body.replaceChildren();
  });

  it('renders frequency-ordered 3 groups and 9 entries on settings home without inline about card', async () => {
    const root = document.createElement('div');
    document.body.append(root);
    const cleanup = await renderSettingsPage(root);

    const groupTitles = Array.from(root.querySelectorAll('.settings-group-title')).map((n) => n.textContent);
    expect(groupTitles).toEqual(['常用设置', '数据与同步', '系统与维护']);

    const entryTitles = Array.from(root.querySelectorAll('.settings-nav-title')).map((n) => n.textContent);
    expect(entryTitles).toEqual([
      '时段与提醒',
      '外观与播报',
      'AI 助手',
      '账号与云端同步',
      '备份与存储',
      '家庭同步',
      '权限与后台保活',
      '应用更新',
      '关于与诊断',
    ]);

    // 保留顶部个人卡片与统计栏，不平铺关于小药盒大卡片，也不再用原地折叠面板
    expect(root.querySelector('.profile-hero-card')).not.toBeNull();
    expect(root.querySelector('.profile-stats-grid')).not.toBeNull();
    expect(root.querySelector('.settings-about-card')).toBeNull();
    expect(root.querySelector('.panel-head')).toBeNull();

    // 每个入口右侧都包含状态摘要节点，且不再堆砌冗余副标题
    const statusNodes = root.querySelectorAll('.settings-nav-status');
    expect(statusNodes.length).toBe(9);
    const visibleSubtitles = Array.from(root.querySelectorAll<HTMLElement>('.settings-nav-subtitle'))
      .filter((n) => !n.hidden && n.textContent?.trim());
    expect(visibleSubtitles.length).toBe(0);

    if (typeof cleanup === 'function') cleanup();
  });

  it('mounts and cleans up all 9 settings subpages with back navigation', async () => {
    const cases: Array<{ section: SettingsSubpageSection; heading: string }> = [
      { section: 'reminders', heading: '时段与提醒' },
      { section: 'appearance', heading: '外观与播报' },
      { section: 'ai', heading: 'AI 助手' },
      { section: 'ai-image-gen', heading: '药盒照片增强' },
      { section: 'storage', heading: '备份与存储' },
      { section: 'sync', heading: '家庭同步' },
      { section: 'keep-alive', heading: '权限与后台保活' },
      { section: 'update', heading: '应用更新' },
      { section: 'about', heading: '关于与诊断' },
    ];

    for (const item of cases) {
      const root = document.createElement('div');
      document.body.append(root);
      const ac = new AbortController();
      const cleanup = await renderSettingsSubpageRoute(item.section, root, ac.signal);

      expect(root.querySelector('h1')?.textContent).toBe(item.heading);
      expect(root.querySelector('.topbar button[aria-label="返回"]')).not.toBeNull();
      expect(root.querySelector('.settings-subpage')).not.toBeNull();

      ac.abort();
      if (typeof cleanup === 'function') {
        expect(() => cleanup()).not.toThrow();
      }
      root.remove();
    }
  });

  it('remembers checked and unchecked sync extras and a manually entered interval across remounts', () => {
    function openPanel() {
      const { element, cleanup } = renderLanSyncSettingsPanel();
      document.body.append(element);
      element.querySelector<HTMLButtonElement>('.panel-head')!.click();
      const extras = Array.from(element.querySelectorAll<HTMLInputElement>('.lan-sync-extras input'));
      const interval = element.querySelector<HTMLInputElement>('[aria-label="自动同步间隔"]')!;
      return { extras, interval, close: () => { cleanup(); element.remove(); } };
    }
    const first = openPanel();
    expect(first.extras.map(input => input.checked)).toEqual([false, true, false, false]);
    first.extras.forEach(input => input.click());
    expect(first.interval.value).toBe('10');
    first.interval.value = '7';
    first.interval.dispatchEvent(new Event('change'));
    first.close();
    const next = openPanel();
    expect(next.extras.map(input => input.checked)).toEqual([true, false, true, true]);
    expect(next.interval.value).toBe('7');
    next.interval.value = '0';
    next.interval.dispatchEvent(new Event('change'));
    expect(next.interval.value).toBe('1');
    next.close();
  });

  it('slims down heavy subpages with secondary action rows and bottom sheets', async () => {
    // 1. 时段与提醒：核心直出时段 + 4 条紧凑次级入口
    const remRoot = document.createElement('div');
    document.body.append(remRoot);
    const remCleanup = await renderSettingsSubpageRoute('reminders', remRoot);
    expect(remRoot.querySelector('[data-testid="reminder-row-ringtone"]')).not.toBeNull();
    expect(remRoot.querySelector('[data-testid="reminder-row-slide"]')).not.toBeNull();
    expect(remRoot.querySelector('[data-testid="reminder-row-scan"]')).not.toBeNull();
    expect(remRoot.querySelector('[data-testid="reminder-row-test"]')).not.toBeNull();
    // 原来堆在通知里的超长铃声/扫码卡片不再直接摊在主屏
    expect(remRoot.querySelector('.settings-ringtone-card')).toBeNull();
    expect(remRoot.querySelector('.settings-scan-card')).toBeNull();
    if (typeof remCleanup === 'function') remCleanup();
    remRoot.remove();

    // 2. AI 助手：核心直出权限+对话模型，生图模型与外发授权收为单行入口
    const aiRoot = document.createElement('div');
    document.body.append(aiRoot);
    const aiCleanup = await renderSettingsSubpageRoute('ai', aiRoot);
    expect(aiRoot.querySelector('[data-testid="ai-row-image-gen"]')).not.toBeNull();
    expect(aiRoot.querySelector('[data-testid="ai-row-consent"]')).not.toBeNull();
    expect(aiRoot.querySelector('.image-gen-form')).toBeNull();
    if (typeof aiCleanup === 'function') aiCleanup();
    aiRoot.remove();

    // 3. 家庭同步：核心直出同步操作与已配对设备，同步偏好收进单行抽屉入口
    const syncRoot = document.createElement('div');
    document.body.append(syncRoot);
    const syncCleanup = await renderSettingsSubpageRoute('sync', syncRoot);
    expect(syncRoot.querySelector('[data-testid="lan-sync-preferences-row"]')).not.toBeNull();
    expect(syncRoot.querySelector('.lan-sync-extras')).toBeNull();
    if (typeof syncCleanup === 'function') syncCleanup();
    syncRoot.remove();

    // 4. 关于与诊断：包含关于小药盒大卡片 + 诊断记录入口
    const aboutRoot = document.createElement('div');
    document.body.append(aboutRoot);
    const aboutCleanup = await renderSettingsSubpageRoute('about', aboutRoot);
    expect(aboutRoot.querySelector('.settings-about-card')).not.toBeNull();
    expect(aboutRoot.querySelector('[data-testid="about-row-diagnostics"]')).not.toBeNull();
    if (typeof aboutCleanup === 'function') aboutCleanup();
    aboutRoot.remove();
  });
});
