import { el } from '../ui/components';
import { notifyDataChanged } from '../db/databaseEvents';
import { renderSettingsSubpage } from '../pages/settings/components/subpagePrimitives';
import { createAccountSecuritySections, renderUnauthenticatedPanel } from './authPanel';
import { getSession } from './auth';
import { createCloudSyncSections } from './sync';
import { createCloudFamilySection } from './family';
import './page.css';

export function renderCloudPage(root: HTMLElement, signal: AbortSignal) {
  const inner = el('div', { class: 'cloud-settings-inner' });
  const content = el('div', { class: 'cloud-settings' }, [inner]);
  renderSettingsSubpage({ root, title: '账号与云端同步', content });

  let view: AbortController | undefined;
  const cleanup = () => view?.abort();
  signal.addEventListener('abort', cleanup, { once: true });

  const handleAuthChange = () => {
    window.dispatchEvent(new CustomEvent('medbox:cloud-change', { detail: 'auth' }));
    notifyDataChanged('account');
    reload();
  };

  async function refresh() {
    cleanup();
    if (signal.aborted) return;
    view = new AbortController();
    const current = view.signal;

    const session = await getSession();
    if (current.aborted) return;

    if (!session) {
      await renderUnauthenticatedPanel(inner, handleAuthChange, current);
      return;
    }

    const { heroCard, conflictHost, syncNavGroup } = createCloudSyncSections(session, current);
    const familyGroup = createCloudFamilySection(session, current);
    const { securityGroup, footerActions } = createAccountSecuritySections(session, handleAuthChange);

    inner.replaceChildren(
      heroCard,
      conflictHost,
      syncNavGroup,
      familyGroup,
      securityGroup,
      footerActions,
    );
  }

  function reload() {
    void refresh().catch(() => {
      inner.replaceChildren(
        el('div', { class: 'cloud-empty-state', text: '无法读取账号信息，请重新打开此页。' }),
      );
    });
  }

  reload();
  return cleanup;
}
