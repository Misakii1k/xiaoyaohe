// @vitest-environment happy-dom
import * as transport from '../src/sync/lan/apkTransport';
import { describe, it, expect, beforeEach, vi } from 'vitest';
import { buildAppUpdateBody } from '../src/pages/settings/panels/AppUpdatePanel';
import { openHomeUpdateBottomSheet } from '../src/ui/HomeUpdateBottomSheet';
import { saveAvailableUpdate, clearAvailableUpdate, type AvailableUpdate } from '../src/sync/lan/apkTransport';

describe('软件更新操作按钮展示策略 (用户规则验证)', () => {
  let body: HTMLElement;
  let panelEl: HTMLElement;

  beforeEach(() => {
    clearAvailableUpdate();
    body = document.createElement('div');
    panelEl = document.createElement('section');
  });

  it('网页显示本版更新，应用端另提供手动检查', () => {
    buildAppUpdateBody(body, panelEl, false);
    expect(body.querySelector('.app-update-version')?.textContent).toBe('v' + __APP_VERSION__);
    expect(body.querySelector('.app-update-changes h3')?.textContent).toBe('本版更新');
    expect(body.querySelector('.app-update-release-notes')?.textContent).not.toContain('versionCode');
    expect(body.querySelector('button')).toBeNull();
    buildAppUpdateBody(body, panelEl, true);
    expect(body.querySelector('button')?.textContent).toBe('检查更新');
  });

  it('若更新的内容通过增量更新无法落实 (updateType === full)，只提供全量更新按钮', () => {
    const fullOnlyUpdate: AvailableUpdate = {
      version: '1.3.29',
      versionCode: 108,
      source: 'cloud',
      updateType: 'full',
      downloadUrl: 'https://xiaoyaohe.pages.dev/api/download?tag=v1.3.29',
      minNativeVersionCode: 58,
      releaseNotes: '包含全屏滑动解锁原生组件升级',
      discoveredAt: Date.now(),
    };
    saveAvailableUpdate(fullOnlyUpdate);

    buildAppUpdateBody(body, panelEl, true);

    const buttons = Array.from(body.querySelectorAll('button')).map((b) => b.textContent?.trim());
    expect(buttons).toContain('下载并安装');
    expect(buttons).not.toContain('轻量更新');
    expect(buttons).not.toContain('下载完整包');
  });

  it('重连时保留进度并锁定操作，下载失败后可再试', async () => {
    saveAvailableUpdate({
      version: '1.3.29', versionCode: 108, source: 'cloud', updateType: 'full',
      downloadUrl: 'https://xiaoyaohe.pages.dev/api/download?tag=v1.3.29',
      discoveredAt: Date.now(),
    });
    const download = vi.spyOn(transport, 'downloadUpdate').mockImplementation(async (_, progress) => {
      progress?.(40, 4, 10, { received: 4, total: 10, percent: 40, reconnecting: true, attempt: 1, maxAttempts: 3 });
      throw new Error('网络连接中断');
    });
    try {
      buildAppUpdateBody(body, panelEl, true);
      const button = body.querySelector<HTMLButtonElement>('[data-recommended]')!;
      button.click();
      expect(body.querySelector('[role="progressbar"]')?.getAttribute('aria-valuenow')).toBe('40');
      expect(body.querySelector('.app-update-progress-labels')?.textContent).toContain('1/3');
      expect(body.querySelector('button:enabled')).toBeNull();
      await vi.waitFor(() => expect(button.disabled).toBe(false));
      expect(button.textContent).toBe('下载并安装');
      expect(body.querySelector<HTMLElement>('.app-update-progress-box')?.style.display).toBe('none');
    } finally {
      download.mockRestore();
    }
  });

  it('反之若支持增量更新 (updateType === incremental)，则两个按钮都提供 (一键秒级更新 + 下载完整包)', () => {
    const incrementalUpdate: AvailableUpdate = {
      version: '1.3.29',
      versionCode: 108,
      source: 'cloud',
      updateType: 'incremental',
      downloadUrl: 'https://xiaoyaohe.pages.dev/api/download?tag=v1.3.29',
      bundleUrl: 'https://xiaoyaohe.pages.dev/api/download?tag=v1.3.29&asset=bundle',
      bundleSize: 1800000,
      bundleSha256: 'a'.repeat(64),
      minNativeVersionCode: 58,
      releaseNotes: '前端优化更新',
      discoveredAt: Date.now(),
    };
    saveAvailableUpdate(incrementalUpdate);

    buildAppUpdateBody(body, panelEl, true);

    const buttons = Array.from(body.querySelectorAll('button')).map((b) => b.textContent?.trim());
    expect(body.querySelector('.app-update-choice')?.textContent).toContain('1.7 MB');
    expect(body.querySelector('.app-update-tools')?.textContent).toContain('重新检查');
    expect(buttons).toContain('轻量更新');
    expect(buttons).toContain('下载完整包');
  });

  it('只能完整安装时，推荐行指向「下载并安装」并给出一句大白话理由', () => {
    saveAvailableUpdate({
      version: '1.3.29',
      versionCode: 108,
      source: 'cloud',
      updateType: 'full',
      downloadUrl: 'https://xiaoyaohe.pages.dev/api/download?tag=v1.3.29',
      fileSize: 20 * 1024 * 1024,
      discoveredAt: Date.now(),
    });
    buildAppUpdateBody(body, panelEl, true);

    const rec = body.querySelector('.app-update-recommend') as HTMLElement;
    expect(rec).not.toBeNull();
    expect(rec.dataset.recommend).toBe('full');
    expect(rec.textContent).toContain('推荐');
    expect(rec.textContent).toContain('下载并安装');
    expect(rec.textContent).not.toMatch(/增量|底座|versionCode|热更新/);
    const recommendedBtn = body.querySelector('button[data-recommended="true"]');
    expect(recommendedBtn?.textContent).toBe('下载并安装');
  });

  it('展示的更新说明剥掉注释元数据与黑话行', () => {
    saveAvailableUpdate({
      version: '1.3.29',
      versionCode: 108,
      source: 'cloud',
      updateType: 'full',
      downloadUrl: 'https://xiaoyaohe.pages.dev/api/download?tag=v1.3.29',
      releaseNotes: '# 小药盒 v1.3.29 更新说明\n\n1. 打卡更顺手。\n2. 优化 DOM 渲染。\n\n<!-- versionCode: 108 -->',
      discoveredAt: Date.now(),
    });
    buildAppUpdateBody(body, panelEl, true);

    const notes = body.querySelector('.app-update-release-notes')?.textContent ?? '';
    expect(notes).toContain('打卡更顺手');
    expect(notes).not.toContain('DOM');
    expect(notes).not.toContain('versionCode');
    expect(notes).not.toContain('<!--');
  });

  it('底层原生更新（updateScope === native）即使带有轻量资源地址也关闭秒级更新按钮', () => {
    const nativeUpdate: AvailableUpdate = {
      version: '1.3.29',
      versionCode: 108,
      source: 'cloud',
      updateType: 'incremental',
      updateScope: 'native',
      downloadUrl: 'https://xiaoyaohe.pages.dev/api/download?tag=v1.3.29',
      bundleUrl: 'https://xiaoyaohe.pages.dev/api/download?tag=v1.3.29&asset=bundle',
      bundleSize: 1800000,
      bundleSha256: 'a'.repeat(64),
      fileSize: 21 * 1024 * 1024,
      minNativeVersionCode: 58,
      releaseNotes: '新增更新断点续传能力',
      discoveredAt: Date.now(),
    };
    saveAvailableUpdate(nativeUpdate);

    buildAppUpdateBody(body, panelEl, true);

    const buttons = Array.from(body.querySelectorAll('button')).map((b) => b.textContent?.trim());
    expect(buttons).toContain('下载并安装');
    expect(buttons).not.toContain('轻量更新');
    const badge = body.querySelector('.app-update-badge')?.textContent?.trim();
    expect(badge).toBe('需完整安装');
    const rec = body.querySelector('.app-update-recommend') as HTMLElement;
    expect(rec?.dataset.recommend).toBe('full');
    expect(rec?.dataset.reasonCode).toBe('native-update-required');
  });

  it('首页更新弹窗在原生底层更新时同样关闭秒级更新按钮并展示推荐理由', () => {
    const nativeUpdate: AvailableUpdate = {
      version: '1.3.29',
      versionCode: 108,
      source: 'cloud',
      updateType: 'full',
      updateScope: 'native',
      downloadUrl: 'https://xiaoyaohe.pages.dev/api/download?tag=v1.3.29',
      bundleUrl: 'https://xiaoyaohe.pages.dev/api/download?tag=v1.3.29&asset=bundle',
      fileSize: 21 * 1024 * 1024,
      minNativeVersionCode: 100,
      releaseNotes: '升级更新下载断点重连能力',
      discoveredAt: Date.now(),
    };

    const handle = openHomeUpdateBottomSheet(nativeUpdate);
    try {
      const sheet = document.querySelector('.home-update-sheet') as HTMLElement;
      expect(sheet).not.toBeNull();
      const buttons = Array.from(sheet.querySelectorAll('button')).map((b) => b.textContent?.trim());
      expect(buttons).toContain('下载完整包');
      expect(buttons).not.toContain('轻量更新');
      expect(sheet.querySelector('.home-update-badge')?.textContent?.trim()).toBe('需完整安装');
      const rec = sheet.querySelector('.home-update-recommend') as HTMLElement;
      expect(rec?.dataset.recommend).toBe('full');
      expect(rec?.textContent).toContain('底层功能更新');
    } finally {
      handle.close();
    }
  });
});
