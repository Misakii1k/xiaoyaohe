const PAGE_EASE = 'cubic-bezier(0.22, 0.72, 0.22, 1)';
const STAY = 'translate3d(0, 0, 0)';

interface SavedStyle {
  opacity: string;
  transform: string;
  pointerEvents: string;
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
    void animation?.finished?.catch(() => {});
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
  });
}

function restoreStyles(el: HTMLElement): void {
  const saved = savedStyles.get(el);
  if (!saved) return;
  el.style.opacity = saved.opacity;
  el.style.transform = saved.transform;
  el.style.pointerEvents = saved.pointerEvents;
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

/** 主导航立即换页，只带动正文和选中标记。保留工具栏、滚动位置和点击响应。 */
export function animatePageIn(surface: HTMLElement, previousPath?: string | null): void {
  if (!motionEnabled()) return;
  const main = surface.querySelector<HTMLElement>('.app-main');
  if (!main) return;
  finishPageMotion();
  const animations: Animation[] = [];
  const nav = surface.querySelector('.app-navigation');
  const marker = nav?.querySelector<HTMLElement>('.active .tab-position');
  const previous = Array.from(nav?.querySelectorAll('a') ?? []).find(a => a.hash === '#' + previousPath);
  const current = marker?.parentElement;
  if (marker && previous && current && previous !== current) {
    // 由真实按钮间距计算位移，横屏侧栏和底栏共用同一套逻辑。
    const dx = previous.offsetLeft - current.offsetLeft;
    const dy = previous.offsetTop - current.offsetTop;
    animations.push(marker.animate([
      { transform: 'translate3d(' + dx + 'px,' + dy + 'px,0)' },
      { transform: STAY },
    ], { duration: 220, easing: PAGE_EASE, id: 'tab-position' }));
  }
  animations.push(main.animate([
    { opacity: previousPath ? 0.82 : 0.65, transform: 'translate3d(0, 6px, 0)' },
    { opacity: 1, transform: STAY },
  ], { duration: previousPath ? 165 : 210, easing: PAGE_EASE, id: 'page-content' }));
  const settle = () => {
    if (activeCleanup !== settle) return;
    activeCleanup = null;
    for (const animation of animations) animation.cancel();
  };
  activeCleanup = settle;
  void Promise.allSettled(animations.map(animation => animation.finished)).then(settle);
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

  // 手机上让前景页完整覆盖背景，平板改用短距离叠放，避免横跨整块屏幕。
  const wide = window.matchMedia?.('(min-width: 768px) and (min-height: 600px)').matches;
  const duration = goingBack ? 225 : 270;
  const optionsForSlide: KeyframeAnimationOptions = {
    duration, easing: PAGE_EASE, fill: 'both',
  };
  const front = goingBack ? oldEl : newEl;
  const rear = goingBack ? newEl : oldEl;
  // 反转关键帧而非时间线，让进入和返回都快速响应、缓慢停稳。
  const play = (element: HTMLElement, frames: Keyframe[]) =>
    element.animate(goingBack ? frames.reverse() : frames, optionsForSlide);
  const foreground = play(front, [
    { transform: wide ? 'translate3d(36px, 0, 0)' : 'translate3d(100%, 0, 0)', opacity: wide ? 0 : 1 },
    { transform: STAY, opacity: 1 },
  ]);
  const background = play(rear, [
    { transform: STAY },
    { transform: wide ? 'translate3d(-12px, 0, 0)' : 'translate3d(-16%, 0, 0)' },
  ]);
  let settled = false;

  const cleanup = () => {
    if (settled) return;
    settled = true;
    if (fallbackTimer !== null) {
      clearTimeout(fallbackTimer);
      fallbackTimer = null;
    }
    activeCleanup = null;
    foreground.cancel();
    background.cancel();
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
  void Promise.allSettled([foreground.finished, background.finished]).then(cleanup);
  fallbackTimer = setTimeout(cleanup, duration + 100);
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
