import { readFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { describe, expect, it } from 'vitest';

const root = resolve(import.meta.dirname, '..');
const source = (path: string) => readFileSync(join(root, path), 'utf8');

describe('AI assistant top-right entry & full-screen UI contracts', () => {
  it('places unified topbarAiPill at the rightmost position across all 5 primary tabs and AI settings', () => {
    const today = source('src/pages/Today.ts');
    const medList = source('src/pages/MedList.ts');
    const scanSort = source('src/pages/ScanSort.ts');
    const inventory = source('src/pages/MedInventory.ts');
    const settings = source('src/pages/settings/index.ts');
    const aiSubpage = source('src/pages/settings/subpages/AiSubpage.ts');

    // 今日页复用 topbarAiPill 并保留 today-ai-btn 契约类名
    expect(today).toContain("topbarAiPill({ extraClass: 'today-ai-btn' })");
    // 药品页最右侧为 topbarAiPill
    expect(medList).toContain('topRight.append(batchBtn, topbarAiPill())');
    // 分药页右上角为 topbarAiPill
    expect(scanSort).toContain("renderPage({ root, title: '分药', activeTab: 'scan', topRight: topbarAiPill(), content })");
    // 库存页非空态：moreBtn 在左，topbarAiPill 在最右；空态也保留 topbarAiPill
    expect(inventory).toContain('topRight.append(moreBtn, topbarAiPill())');
    expect(inventory).not.toContain('topRight.append(topbarAiPill(), moreBtn)');
    expect(inventory).toContain("renderPage({ root, title: '库存', activeTab: 'inventory', topRight: topbarAiPill(), content })");
    // 我的首页与 AI 设置子页右上角均提供 topbarAiPill
    expect(settings).toContain("renderPage({ root, title: '我的', activeTab: 'settings', topRight: topbarAiPill(), content })");
    expect(aiSubpage).toContain('topRight: topbarAiPill()');
  });

  it('removes the retired floating .ai-launcher and half-screen drag morphing in favor of pure full-screen page', () => {
    const aiPage = source('src/ui/AiAssistant.ts');
    const aiCss = source('src/ui/styles/pages/assistant.css');
    const composer = source('src/ui/assistant/composerController.ts');
    const content = source('src/ui/assistantContent.ts');

    expect(aiPage).not.toContain('ai-launcher');
    expect(aiPage).not.toContain('ai-panel-expand');
    expect(aiPage).toContain("class: 'ai-panel is-fullscreen'");
    expect(aiPage).toContain("navigate('/settings/ai')");
    expect(aiPage).not.toContain("navigate('/settings')");

    expect(aiCss).not.toContain('.ai-launcher');
    expect(aiCss).not.toContain('backdrop-filter');
    expect(aiCss).toContain('border-radius: 22px;');

    // 生成期间按回车/提交不能吞掉用户输入草稿
    expect(composer).toContain('if (options.isBusy()) return;');
    // 代码块具备一键复制按钮
    expect(content).toContain('ai-code-copy-btn');
  });
});
