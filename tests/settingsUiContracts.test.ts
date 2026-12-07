import { readFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { describe, expect, it } from 'vitest';

const root = resolve(import.meta.dirname, '..');

describe('settings information architecture contracts', () => {
  it('separates provider configuration from revocable AI data-send consent', () => {
    const source = readFileSync(join(root, 'src/pages/settings/panels/LlmConfigPanel.ts'), 'utf8');

    expect(source).toContain('function renderAiConsentPanel()');
    expect(source).toContain("title: '外发授权'");
    expect(source).toContain("{ text: '首次询问', tone: 'muted' }");
    expect(source).toContain('function renderAiConsentControls(onChanged: () => void)');
    expect(source).toContain('clear.hidden = records.length === 0;');
    expect(source).toContain("title: '对话模型'");
    expect(source).toContain("return { text: '未配置', tone: 'muted' }");
  });

  it('uses local Lucide icons and compact, non-glass setting groups', () => {
    const source = readFileSync(join(root, 'src/pages/settings/index.ts'), 'utf8') +
      readFileSync(join(root, 'src/pages/settings/types.ts'), 'utf8');
    const styles = readFileSync(join(root, 'src/ui/styles/pages/settings.css'), 'utf8').replaceAll('\r\n', '\n');

    expect(source).toContain("class: 'page page-light settings-page'");
    expect(source).toContain('iconName: IconName');
    expect(source).not.toContain('iconHtml:');
    expect(styles).toContain('.settings-page .panel');
    expect(styles).toContain('backdrop-filter: none');
    // 数据概览四宫格已并入“本地数据与备份”摘要文案，不再有独立统计网格
    expect(styles).not.toContain('.settings-overview');
    expect(styles).not.toContain('.settings-stat-grid');
    expect(styles).toContain('.settings-page .panel {\n  min-block-size: 60px;');
    expect(styles).toContain('.settings-page {\n  display: block;');
  });

  it('uses App-only local-network family sync with plain-language guidance', () => {
    const settings = readFileSync(join(root, 'src/pages/settings/index.ts'), 'utf8') +
      readFileSync(join(root, 'src/pages/settings/subpages/SyncSubpage.ts'), 'utf8') +
      readFileSync(join(root, 'src/pages/settings/panels/ReminderPanel.ts'), 'utf8');
    const lanPanel = readFileSync(join(root, 'src/sync/lan/settingsPanel.ts'), 'utf8');

    expect(settings).toContain("import { renderLanSyncSettingsPanel } from '../../../sync/lan/settingsPanel';");
    expect(settings).toContain("renderLanSyncSettingsPanel(signal, { layout: 'subpage' })");
    expect(settings).toContain('lanSyncPart.cleanup();');
    expect(lanPanel).toContain("text: '家庭同步'");
    expect(lanPanel).toContain('两台手机连着同一个 Wi-Fi 时，可以直接互相传。');
    expect(lanPanel).toContain("actionButton('send', '显示连接码')");
    expect(lanPanel).toContain("actionButton('scan', '扫一扫连接', 'tonal')");
    expect(lanPanel).toContain('result.inventoryConflicts.length');
    expect(lanPanel).toContain('result.remindersNeedAttention');
    expect(lanPanel).toContain('请重新打开应用后检查提醒');
    expect(`${settings}\n${lanPanel}`).not.toMatch(/SYNC_V2|Worker|PWA|WebRTC|SDP|Origin/);
    expect(settings).not.toContain("from '../sync/v2'");
    expect(settings).not.toContain("from '@capacitor/core'");
    expect(settings).not.toContain('openDialog');
    expect(settings).not.toContain('closeDialog');
    expect(settings).toContain('通知已开启，应用会按计划发送提醒。');
    expect(settings).not.toContain("from '../ai/imageGen'");
    expect(settings).not.toContain('图像 AI');
    expect(settings).not.toContain('setImageGenConfig');
    expect(settings).not.toContain('resetImageGenConfig');
  });

  // 原先这条契约禁止设置页出现「浏览器」二字，并要求密钥说明写死成
  // 「保存在这台手机的安全存储中」——那是把网页端当开发预览时的措辞。
  // 网页端现在是正式使用场景，而它**没有**系统安全存储可用：密钥只能明文放在
  // 浏览器里。此时统一说成「安全存储」等于对网页端用户说假话，所以改为要求
  // 按平台分别给出如实说明。
  it('keeps non-AI settings available when secret storage initialization fails', () => {
    const settings = readFileSync(join(root, 'src/pages/settings/index.ts'), 'utf8');

    expect(settings).toContain('Promise.allSettled([');
    expect(settings).toContain("result.status === 'rejected'");
    expect(settings).toContain('其他设置仍可使用');
    expect(settings).toContain('可切换“仅本次会话”后重试');
  });

  it('renders and refreshes the active AI provider from its stable id', () => {
    const settings = readFileSync(join(root, 'src/pages/settings/panels/LlmConfigPanel.ts'), 'utf8');

    expect(settings).toContain('provider.id === set.activeId');
    expect(settings).toContain("if (provider.id !== set.activeId)");
    expect(settings).toContain('const latest = getLlmProviderSet();');
    expect(settings).toContain('await persistProviderSet(providers, activeId, failover, onHealthChange);');
    expect(settings).toContain('renderList();');
    expect(settings).not.toContain('index === 0\n          ? el(\'span\', { class: \'llm-provider-badge\'');
  });

  it('uses the normal text keyboard for API secrets while keeping visual masking', () => {
    const providerEditor = readFileSync(join(root, 'src/ui/llmProviderEditor.ts'), 'utf8');
    const styles = readFileSync(join(root, 'src/ui/styles/legacy.css'), 'utf8');

    // AI 服务商编辑弹窗是当前唯一保存 API 密钥的入口（语音识别密钥面板已随语音功能移除）。
    expect(providerEditor).not.toMatch(/type:\s*['"]password['"]/);
    expect(providerEditor).toContain("class: 'secret-input'");
    expect(providerEditor).toContain("type: 'text'");
    expect(providerEditor).toContain("autocomplete: 'off'");
    expect(providerEditor).toContain("autocapitalize: 'none'");
    expect(providerEditor).toContain('autocorrect: false');
    expect(providerEditor).toContain('spellcheck: false');
    expect(providerEditor).not.toContain("keyIn.type = visible ? 'text' : 'password'");
    expect(styles).toMatch(/\.secret-input\s*\{\s*-webkit-text-security:\s*disc;/);
    expect(styles).toMatch(/\.secret-input\.is-visible\s*\{\s*-webkit-text-security:\s*none;/);
  });

  it('tells the truth about where API keys live on each platform', () => {
    const settings = readFileSync(join(root, 'src/pages/settings/panels/LlmConfigPanel.ts'), 'utf8');
    const secretStore = readFileSync(join(root, 'src/ai/secretStore.ts'), 'utf8');

    // 原生端：系统安全存储
    expect(settings).toContain('密钥保存在这台手机的系统安全存储中。');
    // 网页端：如实说明是明文，且提示公用电脑的风险
    expect(settings).toContain('密钥在浏览器里是明文保存的。');
    expect(secretStore).toContain('以明文保存在本机');
    expect(secretStore).toContain('公用电脑');
    // 两套文案必须由平台判断分流，不能只留一句糊过去
    expect(settings).toMatch(/isNativeSecretStore\(\)\s*\n?\s*\?/);

    // 不做前端假加密：密钥与解密它所需的一切都在同一个浏览器里，那是安全剧场。
    // 真正给用户的选项是「关掉标签页就失效」。
    expect(secretStore).toContain("export type WebSecretPersistence = 'device' | 'session'");
    expect(settings).toContain('仅本次会话保存密钥');
    // 只认真正的加解密调用，不误伤解释「为什么不这么做」的注释
    expect(secretStore).not.toMatch(/encrypt|crypto\.subtle/i);
  });

  it('does not leak unparsed HTML tags or raw machine format codes into user-facing settings UI', () => {
    const settings = readFileSync(join(root, 'src/pages/settings/panels/ReminderPanel.ts'), 'utf8');
    const lanPanel = readFileSync(join(root, 'src/sync/lan/settingsPanel.ts'), 'utf8');

    // No raw HTML tags embedded in string literals passed to el(...)
    expect(settings).not.toContain('<b>条形码</b>');
    expect(settings).not.toContain('<b>生活中的任意二维码</b>');
    expect(settings).not.toContain('<b>截图保存并打印</b>');
    expect(settings).not.toContain('<b>[${format}]</b>');
    expect(settings).not.toContain('<code>${scannedCode}</code>');
    expect(settings).not.toContain('<b>v${LOCAL_APP_VERSION}</b>');
    expect(settings).not.toContain('<b>v${update.version}</b>');

    expect(lanPanel).not.toContain('<strong>${escapeHtml(peer.deviceName)}</strong>');

    // Friendly barcode formatting helpers are present
    expect(settings).toContain('function formatBarcodeTypeLabel(format?: string)');
    expect(settings).toContain('function formatCustomScanCodeSummary(customLabel?: string, token?: string)');
  });

  it('keeps the bind-scan confirm actions inside the sheet viewport after recognition', () => {
    const settings = readFileSync(join(root, 'src/pages/settings/panels/ReminderPanel.ts'), 'utf8');

    // 识别成功即收起相机预览并暂停相机，结果与「确认绑定」直接落入可视区
    expect(settings).toContain('scannerHost.hidden = true;');
    expect(settings).toContain('void scanner?.pause().catch(() => {});');
    // 结果渲染完后把 sheet 滚回顶部，确认按钮无需上滑
    expect(settings).toContain("sheet.overlay.querySelector<HTMLElement>('.bottom-sheet')?.scrollTo({ top: 0 })");
    // 「重新扫码」恢复取景
    expect(settings).toContain('scannerHost.hidden = false;');
  });

  it('keeps scan-verify binding card and action buttons visible regardless of toggle state and platform', () => {
    const settings = readFileSync(join(root, 'src/pages/settings/panels/ReminderPanel.ts'), 'utf8');
    const styles = readFileSync(join(root, 'src/ui/styles/pages/settings.css'), 'utf8');

    // 绑定卡片与自适应按钮网格常驻
    expect(settings).toContain("el('div', { class: 'settings-scan-card mt-2' })");
    expect(settings).toContain("el('div', { class: 'settings-scan-grid mt-2' })");
    expect(settings).toContain("html: '重新扫码绑定'");
    expect(settings).toContain("html: '切换为解锁二维码'");
    expect(settings).toContain("html: '查看解锁二维码'");
    expect(settings).toContain("html: '扫描生活中的码绑定'");
    expect(settings).toContain("html: '试验扫码解锁'");
    expect(settings).toContain('仅 Android App 生效');

    // 样式契约
    expect(styles).toContain('.settings-scan-card');
    expect(styles).toContain('.settings-scan-grid');
    expect(styles).toContain('grid-template-columns: repeat(2, minmax(0, 1fr));');
  });

  it('provides structured background keep-alive protection and OEM guides without unparsed HTML', () => {
    const settings = readFileSync(join(root, 'src/pages/settings/panels/KeepAlivePanel.ts'), 'utf8');
    const styles = readFileSync(join(root, 'src/ui/styles/pages/settings.css'), 'utf8');

    expect(settings).toContain("title: '后台保活'");
    expect(settings).toContain('function openKeepAliveGuideModal()');
    expect(settings).toContain('function openKeepAlivePromptSheet');
    expect(settings).toContain('主流手机后台防杀指南');
    expect(settings).toContain('建议开启后台防杀保护');
    expect(settings).toContain('1. 无障碍防退出保护');
    expect(settings).toContain('2. 忽略电池优化（白名单）');
    expect(settings).toContain('3. 多任务后台卡片加锁');
    expect(settings).toContain('4. 自启动与后台运行权限');

    expect(styles).toContain('.keepalive-item-list');
    expect(styles).toContain('.keepalive-card');
    expect(styles).toContain('.keepalive-oem-tabs');
    expect(styles).toContain('.keepalive-oem-step');
  });

  it('organizes settings into frequency-ordered layered groups with compact status summaries', () => {
    const styles = readFileSync(join(root, 'src/ui/styles/pages/settings.css'), 'utf8');
    const settingsIndex = readFileSync(join(root, 'src/pages/settings/index.ts'), 'utf8');
    const subpagePrimitives = readFileSync(join(root, 'src/pages/settings/components/subpagePrimitives.ts'), 'utf8');
    const remindersSubpage = readFileSync(join(root, 'src/pages/settings/subpages/RemindersSubpage.ts'), 'utf8');
    const aiSubpage = readFileSync(join(root, 'src/pages/settings/subpages/AiSubpage.ts'), 'utf8');
    const keepAliveSubpage = readFileSync(join(root, 'src/pages/settings/subpages/KeepAliveSubpage.ts'), 'utf8');

    // 1. 统一品牌青绿浅底图标，状态摘要禁止折行，严禁使用液态玻璃模糊
    expect(styles).toContain('.settings-nav-row');
    expect(styles).toContain('.settings-nav-status');
    expect(styles).toContain('white-space: nowrap;\n  flex-shrink: 0;\n  min-width: max-content;');
    expect(styles).toContain('.settings-nav-card');
    expect(styles).toContain('backdrop-filter: none;');

    // 2. 首页按使用频率分为 3 组共 8 个二级入口（常用优先，低频系统与关于在底部）
    const groupOrder = ['常用设置', '数据与同步', '系统与维护'];
    let lastGroupPos = -1;
    for (const groupTitle of groupOrder) {
      const pos = settingsIndex.indexOf(`'${groupTitle}'`);
      expect(pos).toBeGreaterThan(lastGroupPos);
      lastGroupPos = pos;
    }

    const entryOrder = [
      '时段与提醒',
      '外观与播报',
      'AI 助手',
      '备份与存储',
      '家庭同步',
      '权限与后台保活',
      '应用更新',
      '关于与诊断',
    ];
    let lastEntryPos = -1;
    for (const title of entryOrder) {
      const pos = settingsIndex.indexOf(`title: '${title}'`);
      expect(pos).toBeGreaterThan(lastEntryPos);
      lastEntryPos = pos;
    }

    // 3. 关于小药盒不再平铺在设置首页，已收拢到「关于与诊断」二级页
    expect(settingsIndex).not.toContain('renderAboutSection()');

    // 4. 重型子页已完成二次分层瘦身
    expect(subpagePrimitives).toContain('export function renderSettingsSubpage');
    expect(remindersSubpage).toContain("navigate('/settings/keep-alive')");
    expect(remindersSubpage).toContain("title: '提醒铃声'");
    expect(remindersSubpage).toContain("title: '全屏防误触'");
    expect(remindersSubpage).toContain("title: '扫码确认服药'");
    expect(remindersSubpage).toContain("title: '测试提醒'");
    expect(aiSubpage).toContain("navigate('/settings/ai/image-gen')");
    expect(aiSubpage).toContain("title: 'AI 外发授权'");
    expect(keepAliveSubpage).toContain('已就绪保护');
    expect(keepAliveSubpage).toContain('openKeepAliveGuideModal');
  });
});
