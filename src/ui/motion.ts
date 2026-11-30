const PAGE_DURATION = 320;
const PAGE_EASE = 'cubic-bezier(0.23, 1, 0.32, 1)';
const SETTLE_TIMEOUT = PAGE_DURATION + 120;
const STAY = 'translate3d(0, 0, 0)';
const FROM_RIGHT = 'translate3d(100%, 0, 0)';
const FROM_LEFT = 'translate3d(-16%, 0, 0)';

interface SavedStyle {
  opacity: string;
  transform: string;
  pointerEvents: string;
  willChange: string;
}

const savedStyles = new WeakMap<HTMLElement, SavedStyle>();
let activeCleanup: (() => void) | null = null;
let fallbackTimer: ReturnType<typeof setTimeout> | null = null;
let support: boolean | null = null;

/** 真实浏览器且未开启“减少动态效果”时才播放；测试环境没有 WAAPI 会自然走即时切换。 */
export function motionEnabled(): boolean {
  if (typeof window === 'undefined' || typeof document === 'undefined') return false;
  if (window.matchMedia?.('(prefers-reduced-motion: reduce)').matches) return false;
  if (support !== null) return support;
  if (typeof Element === 'undefined' || typeof Element.prototype.animate !== 'function') {
    support = false;
    return support;
  }
  try {
    const probe = document.createElement('div');
    const animation = probe.animate([{ opacity: '1' }, { opacity: '1' }], { duration: 1 });
    support = Boolean(animation && typeof animation.finished?.then === 'function');
    animation?.cancel?.();
  } catch {
    support = false;
  }
  return support;
}

function rememberStyles(el: HTMLElement): void {
  if (savedStyles.has(el)) return;
  savedStyles.set(el, {
    opacity: el.style.opacity,
    transform: el.style.transform,
    pointerEvents: el.style.pointerEvents,
    willChange: el.style.willChange,
  });
}

function restoreStyles(el: HTMLElement): void {
  const saved = savedStyles.get(el);
  if (!saved) return;
  el.style.opacity = saved.opacity;
  el.style.transform = saved.transform;
  el.style.pointerEvents = saved.pointerEvents;
  el.style.willChange = saved.willChange;
  savedStyles.delete(el);
}

function cancelAnimations(el: HTMLElement): void {
  if (typeof el.getAnimations !== 'function') return;
  for (const animation of el.getAnimations()) {
    try {
      animation.cancel();
    } catch {
      /* ignored */
    }
  }
}

function layer(el: HTMLElement, value: 'under' | 'over'): void {
  el.dataset.motionLayer = value;
}

function clearLayer(el: HTMLElement): void {
  delete el.dataset.motionLayer;
}

function setInert(el: HTMLElement, value: boolean): void {
  el.inert = value;
  if (value) el.setAttribute('inert', '');
  else el.removeAttribute('inert');
}

function slide(el: HTMLElement, from: string, to: string): Animation {
  el.style.willChange = 'transform';
  return el.animate(
    [{ transform: from }, { transform: to }],
    { duration: PAGE_DURATION, easing: PAGE_EASE, fill: 'both' },
  );
}

/** 让即将显示的页面先参与布局但不可见，等真实内容渲染完再开始入场。 */
export function preparePage(el: HTMLElement): boolean {
  if (!motionEnabled()) return false;
  rememberStyles(el);
  layer(el, 'over');
  el.style.opacity = '0';
  el.style.pointerEvents = 'none';
  return true;
}

/**
 * 连续翻页：旧页退场、新页入场同时发生。
 * 默认新页盖在旧页上（进入子页/切 Tab）；返回时旧子页盖在恢复的 Tab 上，露出背后的列表。
 */
export function transitionPages(
  oldEl: HTMLElement,
  newEl: HTMLElement,
  direction: 'forward' | 'back',
  options: { after?: () => void } = {},
): boolean {
  if (!motionEnabled()) return false;
  finishPageMotion();

  const goingBack = direction === 'back';
  layer(oldEl, goingBack ? 'over' : 'under');
  layer(newEl, goingBack ? 'under' : 'over');
  rememberStyles(oldEl);
  rememberStyles(newEl);

  setInert(oldEl, true);
  oldEl.setAttribute('aria-hidden', 'true');
  oldEl.style.pointerEvents = 'none';
  newEl.inert = false;
  newEl.removeAttribute('inert');
  newEl.removeAttribute('aria-hidden');
  newEl.style.pointerEvents = 'none';
  newEl.style.opacity = '1';
  newEl.style.transform = 'none';

  const outgoing = slide(oldEl, STAY, goingBack ? FROM_RIGHT : FROM_LEFT);
  const incoming = slide(newEl, goingBack ? FROM_LEFT : FROM_RIGHT, STAY);
  let settled = false;

  const cleanup = () => {
    if (settled) return;
    settled = true;
    if (fallbackTimer !== null) {
      clearTimeout(fallbackTimer);
      fallbackTimer = null;
    }
    activeCleanup = null;
    outgoing.cancel();
    incoming.cancel();
    clearLayer(oldEl);
    clearLayer(newEl);
    oldEl.hidden = true;
    oldEl.style.display = 'none';
    oldEl.setAttribute('aria-hidden', 'true');
    setInert(oldEl, false);
    oldEl.style.pointerEvents = '';
    restoreStyles(oldEl);
    newEl.style.pointerEvents = '';
    restoreStyles(newEl);
    options.after?.();
  };

  activeCleanup = cleanup;
  void Promise.allSettled([outgoing.finished, incoming.finished]).then(cleanup);
  fallbackTimer = setTimeout(cleanup, SETTLE_TIMEOUT);
  return true;
}

/** 首屏或没有旧页时的一次入场。 */
export function animatePageIn(el: HTMLElement): boolean {
  if (!motionEnabled()) return false;
  finishPageMotion();
  rememberStyles(el);
  el.dataset.motionActive = '';
  el.style.willChange = 'transform, opacity';
  const animation = el.animate(
    [{ opacity: 0, transform: 'translate3d(0, 8px, 0)' }, { opacity: 1, transform: STAY }],
    { duration: PAGE_DURATION, easing: PAGE_EASE, fill: 'both' },
  );
  const settle = () => {
    if (activeCleanup !== settle) return;
    activeCleanup = null;
    animation.cancel();
    delete el.dataset.motionActive;
    restoreStyles(el);
  };
  activeCleanup = settle;
  void animation.finished.then(settle, settle);
  return true;
}

/** 立即结束正在进行的翻页；供快速连点或路由错误兜底。 */
export function finishPageMotion(): void {
  activeCleanup?.();
}

/** 清掉所有临时的层级与内联样式，不改变页面自身的 hidden 状态。 */
export function resetPageMotion(): void {
  finishPageMotion();
  if (typeof document === 'undefined') return;
  for (const el of document.querySelectorAll<HTMLElement>('[data-motion-layer]')) {
    cancelAnimations(el);
    clearLayer(el);
    setInert(el, false);
    el.style.pointerEvents = '';
    restoreStyles(el);
  }
}
