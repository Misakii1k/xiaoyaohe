import { el } from '../../../ui/components';
import { listLogs, listMeds, listRules } from '../../../db/local';
import { buildBackupBody } from '../panels/BackupPanel';
import { buildCacheStorageBody } from '../panels/StorageCachePanel';
import {
  createSubpageSection,
  renderSettingsSubpage,
} from '../components/subpagePrimitives';

export async function renderStorageSubpage(
  root: HTMLElement,
  signal?: AbortSignal,
): Promise<() => void> {
  const [meds, rules, logs] = await Promise.all([
    listMeds(),
    listRules(),
    listLogs(),
  ]);
  if (signal?.aborted) return () => {};

  const content = el('div', { class: 'settings-subpage-split settings-paired-layout' });

  const backupHost = el('div', { class: 'settings-subpage-stack' });
  const backupCleanup = buildBackupBody(
    backupHost,
    root,
    signal,
    {
      meds: meds.length,
      rules: rules.length,
      logs: logs.length,
    },
    (routeSignal) => renderStorageSubpage(root, routeSignal),
  );
  const backupSection = createSubpageSection('数据备份', [backupHost], {
    iconName: 'box',
  });

  const cacheHost = el('div', { class: 'settings-subpage-stack' });
  const cacheCleanup = buildCacheStorageBody(cacheHost, signal);
  const cacheSection = createSubpageSection('存储缓存', [cacheHost], {
    iconName: 'trash',
  });

  content.append(backupSection, cacheSection);

  renderSettingsSubpage({
    root,
    title: '备份与存储',
    backFallback: '/settings',
    content,
  });

  return () => {
    backupCleanup();
    cacheCleanup();
  };
}
