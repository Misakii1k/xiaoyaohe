// Android WebView / 浏览器 双入口。
// 这里只静态加载无 UI 依赖的兜底模块，让监听器在其余应用模块求值前就装好。
import {
  captureGlobalFailure,
  installGlobalErrorBoundary,
} from './app/globalErrorBoundary';
import { reportSilentFailure } from './app/diagnostics';
import { CLOUD_ORIGIN } from './app/cloudOrigin';

const existingRoot = document.getElementById('app');
const root = existingRoot ?? document.createElement('div');
if (!existingRoot) {
  root.id = 'app';
  document.body.replaceChildren(root);
}
installGlobalErrorBoundary(root);

if (!existingRoot) {
  root.textContent = '页面容器丢失，请重装应用。';
} else {
  void bootstrapApplication(root).catch((cause) => {
    captureGlobalFailure(root, cause, 'startup.bootstrap');
  });
}

async function bootstrapApplication(appRoot: HTMLElement): Promise<void> {
  warmCloudConnection();
  await import('./ui/styles.css');
  const { initTheme } = await import('./ui/theme');
  initTheme();
  const { initCareMode } = await import('./features/careMode');
  initCareMode();
  const [
    router,
    { appModuleRoutes },
    { startReminderScheduler },
    { initializeNotifier },
    webReminderTransport,
    llmConfig,
    { mountGlobalAssistant },
    reminderActions,
    { migrateOversizedMedPhotos },
    { cleanupRetiredCloudSyncStorage },
    { cleanupRetiredWorkStorage },
    { startAutoSync },
    {
      isApkDistributionAvailable,
      startServingInstalledApk,
      checkForAppUpdates,
      notifyIfUpdateAvailable,
    },
  ] = await Promise.all([
    import('./router'),
    import('./app/moduleRegistry'),
    import('./features/reminderScheduler'),
    import('./features/notifier'),
    import('./features/webReminderTransport'),
    import('./ai/llmConfig'),
    import('./ui/AiAssistant'),
    import('./features/reminderActions'),
    import('./features/medPhotos'),
    import('./sync/retiredCloudStorage'),
    import('./sync/retiredWorkStorage'),
    import('./sync/lan/autoSync'),
    import('./sync/lan/apkTransport'),
  ]);
  const { route, setNotFound, startRouter, navigate } = router;
  const {
    registerWebReminderWorker,
    requestWebReminderCatchUp,
  } = webReminderTransport;
  const { initializeLlmSecretStore, silentHealthCheck } = llmConfig;
  const {
    handleMedicationReminderAction,
    replayPendingMedicationReminderActions,
  } = reminderActions;

  // 网页端：先把 Service Worker 注册上，下面 initializeNotifier 要靠它收发通知。
  // 必须在同一个 tick 内发起，否则 navigator.serviceWorker.ready 会等到超时。
  // 原生 App 走系统闹钟，这里内部会自行判断并直接返回 false。
  void registerWebReminderWorker().catch(() => false);
  // 页面即将关闭时踢 Service Worker 一脚，让它把刚到点的提醒补发出去。
  window.addEventListener('pagehide', () => requestWebReminderCatchUp());
  // 网页端：向浏览器申请持久化存储配额（防止浏览器在磁盘紧张时自动清理 IndexedDB 数据）
  if (typeof navigator !== 'undefined' && navigator.storage && typeof navigator.storage.persist === 'function') {
    void navigator.storage.persist().catch(() => false);
  }

  // Register notification click routing before the router starts. The target is
  // retained so the Today page can focus the exact occurrence when it supports it.
  void initializeNotifier((action) => {
    if (action.actionId !== 'tap') {
      void handleMedicationReminderAction(action).then((handled) => {
        if (handled) navigate('/today');
      }).catch((cause) => reportSilentFailure('reminder.action', cause));
      return;
    }
    if (action.data.kind === 'inventory') {
      navigate('/meds/inventory');
      return;
    }
    const deepLink = action.data.deepLink;
    if (typeof deepLink === 'string' && deepLink.startsWith('/')) {
      navigate(deepLink);
      return;
    }
    const occurrenceId = action.data.occurrenceId ?? action.data.logId;
    if (typeof occurrenceId === 'string') {
      sessionStorage.setItem('medbox.notification-target-occurrence', occurrenceId);
    }
    navigate('/today');
  }).catch((cause) => {
    reportSilentFailure('reminder.initialize', cause);
    /* Permission/plugin failures must not block app startup. */
  });
  void replayPendingMedicationReminderActions().then((handled) => {
    if (handled > 0) navigate('/today');
  }).catch((cause) => reportSilentFailure('reminder.replay', cause));
  document.addEventListener('visibilitychange', () => {
    if (!document.hidden) void replayPendingMedicationReminderActions()
      .catch((cause) => reportSilentFailure('reminder.replay-visible', cause));
  });

  // Android pre-schedules native alarms and keeps the local reminder state reconciled.
  try {
    startReminderScheduler();
  } catch (cause) {
    reportSilentFailure('reminder.scheduler-start', cause);
    /* 提醒调度失败不挡首屏 */
  }

  // 家庭同步：若用户开了自动同步，按设置间隔启动轮询 + 常驻 host（依赖保活）
  try {
    startAutoSync();
  } catch (cause) {
    reportSilentFailure('lan.auto-start', cause);
    /* 自动同步启动失败不挡首屏 */
  }

  // 局域网 APK 分发与每日静默更新检测
  if (isApkDistributionAvailable()) {
    void startServingInstalledApk().catch((cause) => {
      reportSilentFailure('lan.apk-serve-start', cause);
    });
    // 延迟 4 秒执行低优先级每日静默更新检测（防干扰首屏渲染，24h 内最多提醒一次）
    window.setTimeout(() => {
      void checkForAppUpdates()
        .then(() => notifyIfUpdateAvailable())
        .catch(() => undefined);
    }, 4000);
  }

  for (const moduleRoute of appModuleRoutes) route(moduleRoute.path, moduleRoute.handler);

  setNotFound(() => navigate('/today', { replace: true }));

  try {
    startRouter(appRoot, '/today');
  } catch (cause) {
    const diagnosticId = reportSilentFailure('startup.router', cause);
    console.error('[medbox] 路由启动失败，诊断编号', diagnosticId);
    appRoot.textContent = '页面启动失败，请完全退出后重开。';
  }

  // 全局小助手：挂在 body 上，任何页面右下角都能叫出来
  try {
    mountGlobalAssistant();
  } catch (cause) {
    const diagnosticId = reportSilentFailure('startup.assistant', cause);
    console.error('[medbox] 小助手启动失败，诊断编号', diagnosticId);
  }

  // 密钥恢复依赖原生安全存储；不能让它阻塞首屏路由和页面骨架。
  void Promise.all([
    cleanupRetiredCloudSyncStorage(),
    cleanupRetiredWorkStorage(),
  ])
    .catch(() => undefined)
    .then(() => Promise.all([
      initializeLlmSecretStore(),
    ]))
    .then(() => silentHealthCheck())
    .catch(() => {
      /* Secure storage and startup health checks must not block the app shell. */
    });

  // 空闲时把库里旧的大图压小，避免进「今日/药品」列表时并行解码闪退。
  // requestIdleCallback 在部分 WebView 没有，用 setTimeout 兜底。
  const scheduleIdle =
    typeof window.requestIdleCallback === 'function'
      ? (callback: () => void) => window.requestIdleCallback(() => callback(), { timeout: 4000 })
      : (callback: () => void) => window.setTimeout(callback, 1500);

  scheduleIdle(() => {
    void import('./cloud/client').then(module => module.startCloud())
      .catch(cause => reportSilentFailure('cloud.start', cause));
    void migrateOversizedMedPhotos(16)
      .catch((cause) => reportSilentFailure('photo.migration-idle', cause));
  });
}

/** 先建立转发站的 DNS/TLS 连接，减少第一次 AI 请求的握手等待。 */
function warmCloudConnection(): void {
  if (location.origin === CLOUD_ORIGIN) return;
  const link = document.createElement('link');
  link.rel = 'preconnect';
  link.href = CLOUD_ORIGIN;
  link.crossOrigin = 'anonymous';
  document.head.append(link);
}
