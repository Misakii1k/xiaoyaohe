import { el, topbarAiPill } from '../../../ui/components';
import { openBottomSheet } from '../../../ui/primitives/BottomSheet';
import { createButton } from '../../../ui/primitives/Button';
import { navigate } from '../../../router';
import { initializeLlmSecretStore } from '../../../ai/llmConfig';
import { isNativeSecretStore } from '../../../ai/secretStore';
import { getImageGenStatusChip } from '../../../ui/imageGenSettingsPanel';
import { buildAssistantPermissionBody } from '../panels/AssistantPermissionPanel';
import {
  aiConsentChip,
  buildLlmBody,
  renderAiConsentControls,
} from '../panels/LlmConfigPanel';
import {
  createSettingsNavRow,
  createSubpageSection,
  renderSettingsSubpage,
} from '../components/subpagePrimitives';

export async function renderAiSubpage(
  root: HTMLElement,
  signal?: AbortSignal,
): Promise<() => void> {
  const [secretInit] = await Promise.allSettled([initializeLlmSecretStore()]);
  if (signal?.aborted) return () => {};

  const content = el('div', { class: 'settings-subpage-split' });

  if (secretInit.status === 'rejected') {
    content.append(el('div', {
      class: 'settings-storage-warning',
      role: 'status',
      text: isNativeSecretStore()
        ? 'AI 密钥安全存储暂时不可用；其他设置仍可使用，请稍后重试保存密钥。'
        : '浏览器未能初始化 AI 密钥存储；其他设置仍可使用，可切换“仅本次会话”后重试。',
    }));
  }

  // 1. 助手权限（核心直出）
  const permStack = el('div', { class: 'settings-subpage-stack' });
  buildAssistantPermissionBody(permStack);
  const permSection = createSubpageSection('助手权限', [permStack], {
    iconName: 'shield',
  });

  // 2. 对话模型（核心直出）
  const llmStack = el('div', { class: 'settings-subpage-stack' });
  buildLlmBody(llmStack, () => {
    /* 状态已在子页列表内实时呈现 */
  }, permStack);
  const llmSection = createSubpageSection('对话模型', [llmStack], {
    iconName: 'robot',
    className: 'settings-model-section',
  });

  // 3. 更多 AI 设置（收拢长表单的生图模型 + 低频的外发授权）
  const imageGenRow = createSettingsNavRow({
    title: '药盒照片增强',
    iconName: 'image',
    chip: getImageGenStatusChip(),
    testId: 'ai-row-image-gen',
    onClick: () => navigate('/settings/ai/image-gen'),
  });

  const consentRow = createSettingsNavRow({
    title: 'AI 外发授权',
    iconName: 'lock',
    chip: aiConsentChip(),
    testId: 'ai-row-consent',
    onClick: () => {
      const sheetBody = el('div', { class: 'settings-sheet-stack' });
      const desc = el('p', {
        class: 'muted settings-subcard-desc',
        text: '首次发送前会询问，可随时撤销。',
      });
      const controls = renderAiConsentControls(() => {
        consentRow.setStatus(aiConsentChip());
      });
      sheetBody.append(desc, controls);

      const closeBtn = createButton({
        label: '完成',
        variant: 'primary',
        onClick: () => sheet.close(),
      });
      const sheet = openBottomSheet({
        label: 'AI 外发授权',
        content: [
          el('h3', { class: 'settings-sheet-title', text: 'AI 外发授权' }),
          sheetBody,
          el('div', { class: 'btn-row mt-3' }, [closeBtn]),
        ],
        onClose: () => consentRow.setStatus(aiConsentChip()),
      });
    },
  });

  const moreCard = el('div', { class: 'settings-group-card settings-nav-card' }, [
    imageGenRow.element,
    consentRow.element,
  ]);
  const moreSection = createSubpageSection('更多 AI 设置', [moreCard], {
    iconName: 'sparkles',
  });

  content.append(permSection, llmSection, moreSection);

  renderSettingsSubpage({
    root,
    title: 'AI 助手',
    backFallback: '/settings',
    topRight: topbarAiPill(),
    content,
  });

  return () => {};
}
