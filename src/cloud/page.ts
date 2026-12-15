import { el } from '../ui/components';
import { notifyDataChanged } from '../db/databaseEvents';
import { createSubpageSection, renderSettingsSubpage } from '../pages/settings/components/subpagePrimitives';
import { renderAuthPanel } from './authPanel';
import { getSession } from './auth';
import { renderCloudSync } from './sync';
import { renderFamilyPanel } from './family';
import './page.css';

export function renderCloudPage(root: HTMLElement, signal: AbortSignal) {
  const content = el('div', { class: 'cloud-settings' });
  renderSettingsSubpage({ root, title: '账号与云端同步', content });
  let view: AbortController | undefined;
  const cleanup = () => view?.abort();
  signal.addEventListener('abort', cleanup, { once: true });
  async function refresh() {
    cleanup();
    if (signal.aborted) return;
    view = new AbortController();
    const current = view.signal;
    const account = el('section', { class: 'settings-subpage-section' });
    content.replaceChildren(account);
    await renderAuthPanel(account, () => {
      window.dispatchEvent(new CustomEvent('medbox:cloud-change', { detail: 'auth' }));
      notifyDataChanged('account');
      reload();
    });
    if (!await getSession() || current.aborted) return;
    const family = el('div', { class: 'stack' });
    content.append(createSubpageSection('家庭与成员', [family]));
    renderCloudSync(content, current);
    await renderFamilyPanel(family).catch(() => family.replaceChildren('家庭信息暂时无法加载，请联网重试'));
  }
  function reload() {
    void refresh().catch(() => content.replaceChildren('无法读取账号信息，请重新打开此页'));
  }
  reload();
  return cleanup;
}
