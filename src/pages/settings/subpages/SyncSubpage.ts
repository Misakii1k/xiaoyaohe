import { el } from '../../../ui/components';
import { renderLanSyncSettingsPanel } from '../../../sync/lan/settingsPanel';
import { renderSettingsSubpage } from '../components/subpagePrimitives';

export function renderSyncSubpage(
  root: HTMLElement,
  signal?: AbortSignal,
): () => void {
  if (signal?.aborted) return () => {};

  const content = el('div', { class: 'settings-subpage-split' });
  const lanSyncPart = renderLanSyncSettingsPanel(signal, { layout: 'subpage' });
  content.append(lanSyncPart.element);

  renderSettingsSubpage({
    root,
    title: '家庭同步',
    backFallback: '/settings',
    content,
  });

  return () => {
    lanSyncPart.cleanup();
  };
}
