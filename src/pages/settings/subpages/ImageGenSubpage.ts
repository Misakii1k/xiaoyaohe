import { el } from '../../../ui/components';
import { initializeLlmSecretStore } from '../../../ai/llmConfig';
import { renderImageGenSettingsContent } from '../../../ui/imageGenSettingsPanel';
import { renderSettingsSubpage } from '../components/subpagePrimitives';

export async function renderImageGenSubpage(
  root: HTMLElement,
  signal?: AbortSignal,
): Promise<() => void> {
  await Promise.allSettled([initializeLlmSecretStore()]);
  if (signal?.aborted) return () => {};

  const content = el('div', { class: 'settings-subpage-split' });
  const formHost = el('div', { class: 'settings-subpage-stack' });
  const part = renderImageGenSettingsContent(formHost);
  content.append(formHost);

  renderSettingsSubpage({
    root,
    title: '药盒照片增强',
    backFallback: '/settings/ai',
    content,
  });

  return () => {
    part.cleanup();
  };
}
