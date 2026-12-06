import { el } from '../../../ui/components';
import { isApkDistributionAvailable } from '../../../sync/lan/apkTransport';
import { buildAppUpdateBody } from '../panels/AppUpdatePanel';
import { renderSettingsSubpage } from '../components/subpagePrimitives';

export function renderUpdateSubpage(
  root: HTMLElement,
  signal?: AbortSignal,
): () => void {
  if (signal?.aborted) return () => {};

  const available = isApkDistributionAvailable();
  const content = el('div');
  const host = el('div', { class: 'settings-subpage-stack' });
  const dummyPanelHost = el('div');

  const refresh = () => {
    if (signal?.aborted) return;
    buildAppUpdateBody(host, dummyPanelHost, available);
  };

  refresh();
  content.append(host);

  const onUpdate = () => refresh();
  window.addEventListener('medbox:app-update-changed', onUpdate);

  renderSettingsSubpage({
    root,
    title: '应用更新',
    backFallback: '/settings',
    content,
  });

  return () => {
    window.removeEventListener('medbox:app-update-changed', onUpdate);
  };
}
