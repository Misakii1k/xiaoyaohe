import { reportSilentFailure } from './app/diagnostics';
import { primaryNavigation } from './app/navigation';
import { resolveCompatibilityRoute } from './app/routeCompatibility';
import { dismissTopBackLayer } from './ui/backDismiss';
import {
  animatePageIn,
  motionEnabled,
  preparePage,
  resetPageMotion,
  transitionPages,
} from './ui/motion';
import {
  adoptSubpageContainer,
  dispatchTabEvent,
  getActiveTabKey,
  getCachedTabEntry,
  getCachedTabKeys,
  getExistingSubpageContainer,
  getOrCreateTabContainer,
  getScrollContainer,
  hideElement,
  isKeepAliveTab,
  normalizeRoutePath,
  onTabActivated,
  onTabDeactivated,
  resetTabPoolForTesting,
  resolveKeepAliveTabKey,
  restoreTabScrollPosition,
  saveTabScrollPosition,
  setActiveTabKey,
  showElement,
  PRIMARY_TAB_ROUTES,
  type PrimaryTabRoute,
  type TabKeepAliveEntry,
  type TabLifecycleDetail,
  type TabLifecycleHandler,
} from './app/tabPool';

// hash 路由：每次导航都提供可取消上下文，页面可返回清理函数。
export interface RouteContext {
  signal: AbortSignal;
  path: string;
}

export type RouteCleanup = () => void;
export type RouteHandler = (
  params: Record<string, string>,
  root: HTMLElement,
  context: RouteContext,
) => void | RouteCleanup | Promise<void | RouteCleanup>;

/** Resolve a code-split route without rendering it after navigation was cancelled. */
export async function runLazyRoute<T>(
  signal: AbortSignal,
  loader: () => Promise<T>,
  render: (module: T) => void | RouteCleanup | Promise<void | RouteCleanup>,
): Promise<void | RouteCleanup> {
  const module = await loader();
  if (signal.aborted) return;
  return render(module);
}

interface Route {
  pattern: RegExp;
  keys: string[];
  handler: RouteHandler;
}

const routes: Route[] = [];
const routeTransitionCleanups = new Set<RouteCleanup>();
let rootEl: HTMLElement;
let notFound: RouteHandler | null = null;
let defaultPath = '/today';
let activeController: AbortController | null = null;
let activeCleanup: RouteCleanup | null = null;
let activeSubpageCleanup: RouteCleanup | null = null;
let navigationSeq = 0;
let hashChangeListener: (() => void) | null = null;
type NavigationSource = 'primary-navigation' | 'back';
let pendingNavigationSource: NavigationSource | null = null;
let historySession = '';
let historyDepth = 0;
let waitingForBack = false;

const PRIMARY_NAV_PATHS = new Set(primaryNavigation.map((item) => normalizeRoutePath(item.href)));

/** 当前真正占屏的页面；子页覆盖时以子页为准，避免把被盖住的 Tab 当成来源。 */
function getActiveSurfacePath(): string | null {
  const subpageEl = getExistingSubpageContainer();
  if (subpageEl && !subpageEl.hidden) return subpageEl.dataset.routePath ?? null;
  const tab = getActiveTabKey();
  return tab ? normalizeRoutePath(tab) : null;
}

/** 两个底部一级页面之间只做即时切换，不再播放整页转场。 */
function isPrimaryNavSwitch(from: string | null, to: string): boolean {
  return Boolean(from && PRIMARY_NAV_PATHS.has(from) && PRIMARY_NAV_PATHS.has(to));
}

/** 即时切换时收回用作底片的页面，同时清掉临时禁用交互的状态。 */
function hideSurface(el: HTMLElement): void {
  hideElement(el);
  el.inert = false;
  el.style.pointerEvents = '';
}

/** 注册路由，path 形如 "/meds/:id" */
export function route(path: string, handler: RouteHandler): void {
  const keys: string[] = [];
  const normalized = normalizeRoutePath(path);
  const pattern = new RegExp(
    '^' +
      normalized.replace(/:[^/]+/g, (m) => {
        keys.push(m.slice(1));
        return '([^/]+)';
      }) +
      '$',
  );
  routes.push({ pattern, keys, handler });
}

export function setNotFound(handler: RouteHandler): void {
  notFound = handler;
}

/** Register persistent UI cleanup that must run before every route is rendered. */
export function registerRouteTransitionCleanup(cleanup: RouteCleanup): RouteCleanup {
  routeTransitionCleanups.add(cleanup);
  return () => routeTransitionCleanups.delete(cleanup);
}

function runRouteTransitionCleanups(): void {
  for (const cleanup of routeTransitionCleanups) runCleanupSafely(cleanup);
}

function requestedPath(): string {
  return normalizeRoutePath(location.hash || defaultPath);
}

function markHistoryEntry(url?: string): void {
  const history = window.history;
  if (!history) return;
  history.replaceState({
    ...history.state,
    medboxRoute: { session: historySession, depth: historyDepth },
  }, '', url);
}

export function navigate(to: string, options?: { source?: NavigationSource; replace?: boolean }): void {
  if (options?.source) pendingNavigationSource = options.source;
  const normalized = normalizeRoutePath(to);
  const hash = `#${normalized}`;
  if (location.hash === hash) {
    void dispatch();
  } else if (options?.replace && historySession && window.history) {
    const oldURL = location.href;
    markHistoryEntry(hash);
    window.dispatchEvent(new HashChangeEvent('hashchange', { oldURL, newURL: location.href }));
  } else {
    location.hash = hash;
    if (historySession && window.history) {
      historyDepth += 1;
      markHistoryEntry();
    }
  }
}

/** Return to a page visited in this app session, or use the route's local fallback. */
export function goBack(fallback = defaultPath): boolean {
  if (waitingForBack) return true;
  if (historyDepth > 0 && window.history) {
    waitingForBack = true;
    window.history.back();
    return true;
  }
  if (requestedPath() === fallback) return false;
  navigate(fallback, { replace: true, source: 'back' });
  return true;
}

function handleSystemBack(event: Event): void {
  if (dismissTopBackLayer()) {
    event.preventDefault();
    return;
  }
  const path = requestedPath();
  if (path === defaultPath) return;
  if (PRIMARY_NAV_PATHS.has(path)) {
    navigate(defaultPath, { replace: true, source: 'back' });
    event.preventDefault();
    return;
  }
  const fallback = path === '/history'
    ? '/settings'
    : path === '/settings/ai/image-gen'
      ? '/settings/ai'
      : path.startsWith('/settings/')
        ? '/settings'
        : path.startsWith('/meds/')
          ? '/meds'
          : defaultPath;
  if (goBack(fallback)) event.preventDefault();
}

function settleHistoryTraversal(): void {
  waitingForBack = false;
}

export function getActiveTab(): PrimaryTabRoute | null {
  return getActiveTabKey();
}

export function getCachedTabs(): PrimaryTabRoute[] {
  return getCachedTabKeys();
}

export {
  isKeepAliveTab,
  onTabActivated,
  onTabDeactivated,
  type PrimaryTabRoute,
  type TabKeepAliveEntry,
  type TabLifecycleDetail,
  type TabLifecycleHandler,
};

function hasKeepAliveRoutes(): boolean {
  return (
    isKeepAliveTab(defaultPath) ||
    routes.some((r) => PRIMARY_TAB_ROUTES.some((tab) => r.pattern.test(tab)))
  );
}

function abortTransientController(previousTabKey: PrimaryTabRoute | null): void {
  if (!activeController) return;
  if (previousTabKey) {
    const prevEntry = getCachedTabEntry(previousTabKey);
    if (prevEntry?.rendered && prevEntry.controller === activeController) {
      activeController = null;
      return;
    }
  }
  activeController.abort();
  activeController = null;
}

async function dispatch(): Promise<void> {
  const navigationSource = pendingNavigationSource;
  pendingNavigationSource = null;
  const previousSurfacePath = getActiveSurfacePath();
  const navigationId = ++navigationSeq;
  resetPageMotion();
  const requested = requestedPath();
  const path = resolveCompatibilityRoute(requested) ?? (requested === '/' ? defaultPath : requested);
  if (path !== requested) markHistoryEntry(`#${path}`);
  const targetTabKey = resolveKeepAliveTabKey(path);

  // 1. Destination is a primary keep-alive tab
  if (targetTabKey) {
    const previousTabKey = getActiveTabKey();
    const previousTabEntry = previousTabKey ? getCachedTabEntry(previousTabKey) : undefined;
    const instantPrimary =
      navigationSource === 'primary-navigation' || isPrimaryNavSwitch(previousSurfacePath, path);
    const animate = motionEnabled() && !instantPrimary;
    const targetRendered = Boolean(getCachedTabEntry(targetTabKey)?.rendered);

    // Abort transient/subpage controller if any (preserve rendered keep-alive tab controller)
    abortTransientController(previousTabKey);

    // Clean up subpage and transient cleanups
    if (activeSubpageCleanup) {
      runCleanupSafely(activeSubpageCleanup);
      activeSubpageCleanup = null;
    }
    if (activeCleanup) {
      runCleanupSafely(activeCleanup);
      activeCleanup = null;
    }
    const subpageEl = getExistingSubpageContainer();
    const leavingSubpage = Boolean(subpageEl && !subpageEl.hidden);
    const keepSubpageForExit = Boolean(leavingSubpage && animate);
    // 首屏首次渲染时把旧子页留在屏幕上，等新 Tab 渲染好再一次性换掉，避免空白帧。
    const keepSubpageForInstantRender = Boolean(
      leavingSubpage && instantPrimary && !targetRendered,
    );
    if (subpageEl && !keepSubpageForExit && !keepSubpageForInstantRender) {
      hideElement(subpageEl);
      subpageEl.replaceChildren();
      delete subpageEl.dataset.routePath;
    }
    // Remove any orphaned non-tab, non-subpage DOM children from rootEl
    if (rootEl) {
      for (const child of Array.from(rootEl.children)) {
        if (child !== subpageEl && !child.classList.contains('tab-keepalive-container')) {
          child.remove();
        }
      }
    }

    // If another tab was active, save its scroll, dispatch deactivation, and hide it.
    // 一级页之间即时切换；只有新 Tab 首次渲染时先把旧 Tab 留作底片，渲染完再换。
    let heldTabForInstantRender: HTMLElement | null = null;
    if (previousTabKey && previousTabKey !== targetTabKey) {
      const prevEntry = previousTabEntry;
      if (prevEntry) {
        saveTabScrollPosition(prevEntry);
        dispatchTabEvent('deactivated', previousTabKey, prevEntry.container, {
          tab: previousTabKey,
          path,
          nextTab: targetTabKey,
        });
        if (instantPrimary && !targetRendered && !leavingSubpage) {
          prevEntry.container.style.pointerEvents = 'none';
          prevEntry.container.inert = true;
          prevEntry.container.setAttribute('aria-hidden', 'true');
          heldTabForInstantRender = prevEntry.container;
        } else {
          hideSurface(prevEntry.container);
        }
      }
    }

    // If tapping the currently active tab again, smooth scroll to top
    if (previousTabKey === targetTabKey) {
      const currentEntry = getCachedTabEntry(targetTabKey);
      if (currentEntry) {
        const scrollEl = getScrollContainer(currentEntry.container);
        if (typeof scrollEl.scrollTo === 'function') {
          try {
            scrollEl.scrollTo({ top: 0, behavior: 'smooth' });
          } catch {
            scrollEl.scrollTop = 0;
          }
        } else {
          scrollEl.scrollTop = 0;
        }
        // In test environments (Vitest / Happy-DOM), Element.prototype.scrollTo is a no-op stub without animation.
        if (typeof process !== 'undefined' && (process.env.NODE_ENV === 'test' || process.env.VITEST)) {
          scrollEl.scrollTop = 0;
        }
        if (typeof window !== 'undefined' && typeof window.scrollTo === 'function') {
          try {
            window.scrollTo({ top: 0, behavior: 'smooth' });
          } catch {
            /* ignore */
          }
        }
        currentEntry.savedScrollTop = 0;
        dispatchTabEvent('activated', targetTabKey, currentEntry.container, {
          tab: targetTabKey,
          path,
          previousTab: targetTabKey,
        });
        announceNavigation();
        return;
      }
    }

    runRouteTransitionCleanups();

    const entry = getOrCreateTabContainer(targetTabKey, rootEl);
    const settleSubpageExit = () => {
      if (!subpageEl) return;
      hideElement(subpageEl);
      subpageEl.replaceChildren();
      delete subpageEl.dataset.routePath;
    };

    if (entry.rendered) {
      // TAB CACHE HIT! Instant display and scroll restoration
      setActiveTabKey(targetTabKey);
      activeController = entry.controller ?? null;
      showElement(entry.container);
      restoreTabScrollPosition(entry);
      dispatchTabEvent('activated', targetTabKey, entry.container, {
        tab: targetTabKey,
        path,
        previousTab: previousTabKey,
      });
      if (keepSubpageForExit && subpageEl) {
        transitionPages(subpageEl, entry.container, 'back', {
          after: settleSubpageExit,
        });
      }
      announceNavigation();
      return;
    }

    // First render of this tab. 即时切换时先把旧页当作底片，等新页真正渲染完再换掉。
    setActiveTabKey(targetTabKey);
    showElement(entry.container);
    const stagedInstantRender = Boolean(
      heldTabForInstantRender && preparePage(entry.container),
    );
    if (heldTabForInstantRender && !stagedInstantRender) {
      hideSurface(heldTabForInstantRender);
      heldTabForInstantRender = null;
    }

    const controller = new AbortController();
    entry.controller = controller;
    activeController = controller;

    try {
      const matched = findRoute(path);
      if (!matched) {
        if (!notFound) return;
        entry.cleanup = asOnceCleanup(
          await notFound({}, entry.container, { signal: controller.signal, path }),
        );
      } else {
        const params = decodeParams(matched.route, matched.match);
        if (typeof window.scrollTo === 'function') window.scrollTo(0, 0);
        entry.cleanup = asOnceCleanup(
          await matched.route.handler(params, entry.container, { signal: controller.signal, path }),
        );
      }

      if (controller.signal.aborted || navigationId !== navigationSeq) {
        if (stagedInstantRender) resetPageMotion();
        if (heldTabForInstantRender) showElement(heldTabForInstantRender);
        runCleanupSafely(entry.cleanup ?? null);
        entry.cleanup = null;
        return;
      }
      entry.rendered = true;
      if (stagedInstantRender) {
        if (heldTabForInstantRender) hideSurface(heldTabForInstantRender);
        heldTabForInstantRender = null;
        resetPageMotion();
        showElement(entry.container);
      }
      if (keepSubpageForInstantRender && subpageEl) {
        hideElement(subpageEl);
        subpageEl.replaceChildren();
        delete subpageEl.dataset.routePath;
      }
      dispatchTabEvent('activated', targetTabKey, entry.container, {
        tab: targetTabKey,
        path,
        previousTab: previousTabKey,
      });
      if (keepSubpageForExit && subpageEl) {
        transitionPages(subpageEl, entry.container, 'back', {
          after: settleSubpageExit,
        });
      }
      announceNavigation();
    } catch (cause) {
      if (controller.signal.aborted || navigationId !== navigationSeq) {
        if (stagedInstantRender) resetPageMotion();
        if (heldTabForInstantRender) showElement(heldTabForInstantRender);
        runCleanupSafely(entry.cleanup ?? null);
        entry.cleanup = null;
        return;
      }
      controller.abort();
      if (activeController === controller) activeController = null;
      if (stagedInstantRender) resetPageMotion();
      runCleanupSafely(entry.cleanup ?? null);
      entry.cleanup = null;
      renderRouteError(cause);
    }
    return;
  }

  // 2. Destination is a Subpage / non-tab route
  const previousTabKey = getActiveTabKey();
  const previousTabEntry = previousTabKey ? getCachedTabEntry(previousTabKey) : undefined;
  const instantPrimary =
    navigationSource === 'primary-navigation' || isPrimaryNavSwitch(previousSurfacePath, path);
  const animate = motionEnabled() && !instantPrimary;
  const previousSubpage = getExistingSubpageContainer();
  const outgoingSurface = previousSubpage && !previousSubpage.hidden
    ? previousSubpage
    : previousTabEntry?.container;

  abortTransientController(previousTabKey);
  const previousCleanup = activeCleanup ?? activeSubpageCleanup;
  activeCleanup = null;
  activeSubpageCleanup = null;
  try {
    runCleanupSafely(previousCleanup);
  } finally {
    runRouteTransitionCleanups();
  }

  const controller = new AbortController();
  activeController = controller;
  let routeCleanup: RouteCleanup | null = null;

  const subpageEl = hasKeepAliveRoutes() ? document.createElement('div') : null;
  const targetContainer = subpageEl ?? rootEl;
  const discardStagedSubpage = () => {
    subpageEl?.remove();
    if (outgoingSurface) showElement(outgoingSurface);
  };
  if (subpageEl) {
    // 旧页留在屏幕上，新页独立完成异步渲染后才一起切换。
    subpageEl.className = 'tab-keepalive-subpage';
    subpageEl.dataset.routeStaged = '';
    subpageEl.inert = true;
    subpageEl.setAttribute('aria-hidden', 'true');
    rootEl.append(subpageEl);
    if (outgoingSurface) {
      outgoingSurface.inert = true;
      outgoingSurface.setAttribute('aria-hidden', 'true');
    }
    controller.signal.addEventListener('abort', discardStagedSubpage, { once: true });
  }

  try {
    const matched = findRoute(path);
    const handler = matched?.route.handler ?? notFound;
    if (!handler) {
      controller.abort();
      if (activeController === controller) activeController = null;
      return;
    }
    const params = matched ? decodeParams(matched.route, matched.match) : {};
    if (!outgoingSurface && typeof window.scrollTo === 'function') window.scrollTo(0, 0);
    routeCleanup = asOnceCleanup(
      await handler(params, targetContainer, { signal: controller.signal, path }),
    );

    if (controller.signal.aborted || navigationId !== navigationSeq) {
      runCleanupSafely(routeCleanup);
      return;
    }

    if (subpageEl) {
      controller.signal.removeEventListener('abort', discardStagedSubpage);
      activeSubpageCleanup = routeCleanup;
      if (previousTabKey && previousTabEntry) {
        saveTabScrollPosition(previousTabEntry);
        dispatchTabEvent('deactivated', previousTabKey, previousTabEntry.container, {
          tab: previousTabKey,
          path,
          nextTab: null,
        });
      }
      setActiveTabKey(null);
      delete subpageEl.dataset.routeStaged;
      subpageEl.dataset.routePath = path;
      showElement(subpageEl);
      adoptSubpageContainer(subpageEl);
      if (previousSubpage !== outgoingSurface) previousSubpage?.remove();

      if (outgoingSurface) {
        const retireOutgoing = () => {
          if (outgoingSurface === previousSubpage) outgoingSurface.remove();
          else hideSurface(outgoingSurface);
        };
        const direction = navigationSource === 'back' ? 'back' : 'forward';
        if (!animate || !transitionPages(outgoingSurface, subpageEl, direction, {
          after: retireOutgoing,
        })) retireOutgoing();
      } else if (animate) {
        animatePageIn(subpageEl);
      }
    } else {
      activeCleanup = routeCleanup;
    }
    announceNavigation();
  } catch (cause) {
    if (controller.signal.aborted || navigationId !== navigationSeq) {
      runCleanupSafely(routeCleanup);
      return;
    }
    controller.abort();
    if (activeController === controller) activeController = null;
    if (activeCleanup === routeCleanup) activeCleanup = null;
    if (activeSubpageCleanup === routeCleanup) activeSubpageCleanup = null;
    runCleanupSafely(routeCleanup);
    renderRouteError(cause);
  }
}

function findRoute(path: string): { route: Route; match: RegExpMatchArray } | null {
  for (const candidate of routes) {
    const match = path.match(candidate.pattern);
    if (match) return { route: candidate, match };
  }
  return null;
}

function decodeParams(routeEntry: Route, match: RegExpMatchArray): Record<string, string> {
  const params: Record<string, string> = {};
  routeEntry.keys.forEach((key, index) => {
    const value = match[index + 1];
    if (value !== undefined) params[key] = decodeURIComponent(value);
  });
  return params;
}

function asOnceCleanup(value: void | RouteCleanup): RouteCleanup | null {
  if (typeof value !== 'function') return null;
  let called = false;
  return () => {
    if (called) return;
    called = true;
    value();
  };
}

function runCleanupSafely(cleanup: RouteCleanup | null): void {
  if (!cleanup) return;
  try {
    cleanup();
  } catch (cause) {
    const diagnosticId = reportSilentFailure('route.cleanup', cause);
    console.error('[medbox] 路由清理失败，诊断编号', diagnosticId);
  }
}

function announceNavigation(): void {
  if (typeof requestAnimationFrame !== 'function') return;
  requestAnimationFrame(() => {
    const headings = Array.from(rootEl.querySelectorAll<HTMLElement>('h1'))
      .filter((heading) => !heading.closest('[hidden], [inert], [aria-hidden="true"]'));
    const heading =
      headings.find((h) => h.offsetParent !== null || h.getClientRects().length > 0) ?? headings[0];
    if (!heading) return;
    heading.tabIndex = -1;
    heading.focus({ preventScroll: true });
  });
}

function renderRouteError(cause: unknown): void {
  const diagnosticId = reportSilentFailure('route.render', cause);
  console.error('[medbox] 页面加载失败，诊断编号', diagnosticId);
  const topbar = document.createElement('div');
  topbar.className = 'topbar';
  const heading = document.createElement('h1');
  heading.textContent = '页面暂时打不开';
  topbar.append(heading);
  const page = document.createElement('main');
  page.className = 'page page-light';
  const card = document.createElement('div');
  card.className = 'card';
  card.setAttribute('role', 'alert');
  card.setAttribute('aria-live', 'assertive');
  card.setAttribute('aria-atomic', 'true');
  const title = document.createElement('div');
  title.className = 'big';
  title.textContent = '暂时无法打开这个页面';
  const detail = document.createElement('div');
  detail.className = 'muted';
  detail.style.cssText = 'margin-top:8px;word-break:break-word';
  detail.textContent = '此错误页不会修改本机用药记录。可以重试一次；如果仍然失败，可到设置里复制诊断记录。';
  const actions = document.createElement('div');
  actions.className = 'btn-row mt-3';
  const retry = document.createElement('button');
  retry.type = 'button';
  retry.className = 'btn';
  retry.textContent = '重试';
  retry.onclick = () => void dispatch();
  actions.append(retry);
  card.append(title, detail, actions);
  page.append(card);

  rootEl.replaceChildren(topbar, page);
  announceNavigation();
}

export function startRouter(root: HTMLElement, initialPath = '/today'): void {
  rootEl = root;
  defaultPath = normalizeRoutePath(initialPath);
  historySession = Math.random().toString(36);
  historyDepth = 0;
  markHistoryEntry(location.hash ? undefined : `#${defaultPath}`);
  hashChangeListener ??= () => {
    const entry = window.history?.state?.medboxRoute;
    if (entry?.session === historySession) {
      if (entry.depth < historyDepth) pendingNavigationSource = 'back';
      historyDepth = entry.depth;
    } else {
      historyDepth += 1;
      markHistoryEntry();
    }
    settleHistoryTraversal();
    return dispatch();
  };
  window.addEventListener('hashchange', hashChangeListener);
  window.addEventListener('popstate', settleHistoryTraversal);
  window.addEventListener('medbox:system-back', handleSystemBack);
  if (!location.hash) location.hash = defaultPath;
  else void dispatch();
}

/** Only for isolating router lifecycle tests. */
export function resetRouterForTesting(): void {
  activeController?.abort();
  activeController = null;
  runCleanupSafely(activeCleanup);
  activeCleanup = null;
  runCleanupSafely(activeSubpageCleanup);
  activeSubpageCleanup = null;

  resetTabPoolForTesting();

  if (hashChangeListener) window.removeEventListener('hashchange', hashChangeListener);
  window.removeEventListener('popstate', settleHistoryTraversal);
  window.removeEventListener('medbox:system-back', handleSystemBack);
  hashChangeListener = null;
  routes.length = 0;
  routeTransitionCleanups.clear();
  notFound = null;
  defaultPath = '/today';
  navigationSeq = 0;
  pendingNavigationSource = null;
  historySession = '';
  historyDepth = 0;
  waitingForBack = false;
}
