import { runLazyRoute, type RouteHandler } from '../router';
import { tools, type BackupProvider, type ToolSummary } from '../tools/registry';
import type { AppIconName } from '../ui/icons/iconRegistry';

export interface AppModule {
  id: string;
  title: string;
  routes: Array<{ path: string; handler: RouteHandler }>;
  navItem?: { label: string; icon: AppIconName; href: string; order: number };
  backupProvider?: BackupProvider;
  getSummary?: () => Promise<ToolSummary>;
}

const medicationTool = tools.find((tool) => tool.id === 'meds');

if (!medicationTool) {
  throw new Error('The built-in medication module must be registered.');
}

export const appModules: readonly AppModule[] = [
  {
    id: 'medications',
    title: '用药',
    routes: medicationTool.routes,
    navItem: { label: '药品', icon: 'pill', href: '/meds', order: 2 },
    backupProvider: medicationTool.backupProvider,
    getSummary: medicationTool.getSummary,
  },
  {
    id: 'settings',
    title: '设置',
    routes: [
      {
        path: '/settings',
        handler: (_params, root, context) =>
          runLazyRoute(context.signal, () => import('../pages/Settings'), (page) =>
            page.renderSettingsPage(root, context.signal)),
      },
      {
        path: '/settings/reminders',
        handler: (_params, root, context) =>
          runLazyRoute(context.signal, () => import('../pages/Settings'), (page) =>
            page.renderSettingsSubpageRoute('reminders', root, context.signal)),
      },
      {
        path: '/settings/appearance',
        handler: (_params, root, context) =>
          runLazyRoute(context.signal, () => import('../pages/Settings'), (page) =>
            page.renderSettingsSubpageRoute('appearance', root, context.signal)),
      },
      {
        path: '/settings/ai',
        handler: (_params, root, context) =>
          runLazyRoute(context.signal, () => import('../pages/Settings'), (page) =>
            page.renderSettingsSubpageRoute('ai', root, context.signal)),
      },
      {
        path: '/settings/ai/image-gen',
        handler: (_params, root, context) =>
          runLazyRoute(context.signal, () => import('../pages/Settings'), (page) =>
            page.renderSettingsSubpageRoute('ai-image-gen', root, context.signal)),
      },
      {
        path: '/settings/storage',
        handler: (_params, root, context) =>
          runLazyRoute(context.signal, () => import('../pages/Settings'), (page) =>
            page.renderSettingsSubpageRoute('storage', root, context.signal)),
      },
      {
        path: '/settings/cloud',
        handler: (_params, root, context) =>
          runLazyRoute(context.signal, () => import('../cloud/page'), (page) =>
            page.renderCloudPage(root, context.signal)),
      },
      {
        path: '/settings/sync',
        handler: (_params, root, context) =>
          runLazyRoute(context.signal, () => import('../pages/Settings'), (page) =>
            page.renderSettingsSubpageRoute('sync', root, context.signal)),
      },
      {
        path: '/settings/keep-alive',
        handler: (_params, root, context) =>
          runLazyRoute(context.signal, () => import('../pages/Settings'), (page) =>
            page.renderSettingsSubpageRoute('keep-alive', root, context.signal)),
      },
      {
        path: '/settings/update',
        handler: (_params, root, context) =>
          runLazyRoute(context.signal, () => import('../pages/Settings'), (page) =>
            page.renderSettingsSubpageRoute('update', root, context.signal)),
      },
      {
        path: '/settings/about',
        handler: (_params, root, context) =>
          runLazyRoute(context.signal, () => import('../pages/Settings'), (page) =>
            page.renderSettingsSubpageRoute('about', root, context.signal)),
      },
    ],
    navItem: { label: '设置', icon: 'gear', href: '/settings', order: 5 },
  },
];

export const appModuleRoutes = appModules.flatMap((module) => module.routes);
