import { el, icon } from '../components';
import type { AssistantLoadingPhase } from '../../ai/assistant';
import type { AssistantToolStepRecord } from '../../db/schema';

export interface ToolTraceStep extends AssistantToolStepRecord {
  status: 'running' | 'ok' | 'fail';
}

export interface ToolTraceHandle {
  element: HTMLElement;
  setThinking: (label: string) => void;
  setPhase: (phase: AssistantLoadingPhase | 'answering', detail?: string) => void;
  appendReasoning: (delta: string) => void;
  startTool: (name: string, label: string) => void;
  endTool: (name: string, label: string, ok: boolean) => void;
  finalize: () => AssistantToolStepRecord[];
  remove: () => void;
}

const DEFAULT_THINKING_LABEL = '正在思考';
const SLOW_HINT_SECONDS = 12;

function sanitizeLabel(label: string | undefined, fallback: string): string {
  const trimmed = (label ?? '').trim();
  return trimmed || fallback;
}

function formatDuration(seconds: number): string {
  if (seconds < 60) return `${seconds} 秒`;
  const m = Math.floor(seconds / 60);
  const s = seconds % 60;
  return s > 0 ? `${m} 分 ${s} 秒` : `${m} 分`;
}

/**
 * 实时运行态进度卡与折叠轨迹组件：
 * - 运行阶段以醒目卡片展示当前阶段（连接 / 思考 / 准备操作 / 执行工具 / 整理回答 / 输出中）与实时已耗时；
 * - 调用工具时运行中默认展开步骤列表，完成后自动收起为紧凑摘要胶囊，点击可展开复查；
 * - 模型返回思考流时提供可折叠的「思考过程」查看区；
 * - 普通无工具且无思考流的问答在 finalize 后自动移除，不留空白占位。
 */
export function createToolTrace(initialThinking = DEFAULT_THINKING_LABEL): ToolTraceHandle {
  const steps: ToolTraceStep[] = [];
  const startedAt = Date.now();
  let baseLabel = sanitizeLabel(initialThinking, DEFAULT_THINKING_LABEL);
  let phaseLabel = baseLabel;
  let reasoningText = '';
  let finalized = false;
  let expanded = false;
  let userToggledList = false;
  let reasoningExpanded = false;
  let elapsedSeconds = 0;

  const root = el('div', { class: 'ai-trace is-running', role: 'status', 'aria-live': 'polite' });

  const toggleBtn = el('button', {
    class: 'ai-trace-head',
    type: 'button',
    'aria-expanded': 'false',
  }) as HTMLButtonElement;

  const statusIcon = el('span', { class: 'ai-trace-indicator', 'aria-hidden': 'true' }, [
    el('span', { class: 'ai-trace-spinner' }),
  ]);
  const summaryText = el('span', { class: 'ai-trace-summary', text: phaseLabel });
  const elapsedEl = el('span', { class: 'ai-trace-elapsed', hidden: true } as any);
  const chevron = el('span', { class: 'ai-trace-chevron', 'aria-hidden': 'true' }, [icon('chevron-right')]);
  chevron.hidden = true;

  toggleBtn.append(statusIcon, summaryText, elapsedEl, chevron);

  const slowHint = el('div', {
    class: 'ai-trace-slow-hint',
    text: '等待时间较长，仍在处理中',
    hidden: true,
  } as any);

  const detailsWrap = el('div', { class: 'ai-trace-details', hidden: true } as any);

  const list = el('ol', { class: 'ai-trace-list' });
  list.hidden = true;

  const reasoningBox = el('div', { class: 'ai-trace-reasoning', hidden: true } as any);
  const reasoningToggle = el('button', {
    class: 'ai-trace-reasoning-toggle',
    type: 'button',
    'aria-expanded': 'false',
  }) as HTMLButtonElement;
  const reasoningToggleLabel = el('span', { class: 'ai-trace-reasoning-label', text: '思考过程' });
  const reasoningPreview = el('span', { class: 'ai-trace-reasoning-preview' });
  const reasoningChevron = el('span', { class: 'ai-trace-reasoning-chevron', 'aria-hidden': 'true' }, [icon('chevron-right')]);
  reasoningToggle.append(reasoningToggleLabel, reasoningPreview, reasoningChevron);

  const reasoningBody = el('div', { class: 'ai-trace-reasoning-body', hidden: true } as any);
  reasoningBox.append(reasoningToggle, reasoningBody);

  detailsWrap.append(list, reasoningBox);
  root.append(toggleBtn, slowHint, detailsWrap);

  const elapsedTimer = window.setInterval(() => {
    if (finalized || !root.isConnected) {
      window.clearInterval(elapsedTimer);
      return;
    }
    elapsedSeconds = Math.max(0, Math.floor((Date.now() - startedAt) / 1000));
    syncElapsed();
  }, 1000);

  function stopTimer(): void {
    window.clearInterval(elapsedTimer);
  }

  function hasDetails(): boolean {
    return steps.length > 0 || reasoningText.trim().length > 0;
  }

  function syncElapsed(): void {
    if (finalized) {
      elapsedEl.hidden = true;
      slowHint.hidden = true;
      return;
    }
    if (elapsedSeconds >= 2) {
      elapsedEl.textContent = formatDuration(elapsedSeconds);
      elapsedEl.hidden = false;
    } else {
      elapsedEl.hidden = true;
    }
    slowHint.hidden = elapsedSeconds < SLOW_HINT_SECONDS;
  }

  function renderSteps(): void {
    list.replaceChildren();
    for (const step of steps) {
      const li = el('li', { class: `ai-trace-item is-${step.status}` });
      const badge = el('span', { class: 'ai-trace-item-icon', 'aria-hidden': 'true' });
      if (step.status === 'running') {
        badge.append(el('span', { class: 'ai-trace-spinner is-sm' }));
      } else if (step.status === 'ok') {
        badge.append(icon('check'));
      } else {
        badge.append(icon('warn'));
      }
      const stateTag = el('span', {
        class: 'ai-trace-item-state',
        text: step.status === 'running' ? '进行中' : step.status === 'ok' ? '已完成' : '未成功',
      });
      li.append(badge, el('span', { class: 'ai-trace-item-label', text: step.label }), stateTag);
      list.append(li);
    }
  }

  function renderReasoning(): void {
    const clean = reasoningText.trim();
    if (!clean) {
      reasoningBox.hidden = true;
      return;
    }
    reasoningBox.hidden = false;
    const lines = clean.split(/\r?\n/).map((line) => line.trim()).filter(Boolean);
    const tail = lines[lines.length - 1] ?? clean;
    reasoningPreview.textContent = tail.length > 40 ? `…${tail.slice(-40)}` : tail;
    reasoningBody.textContent = clean;
    reasoningBody.hidden = !reasoningExpanded;
    reasoningBox.classList.toggle('is-open', reasoningExpanded);
    reasoningToggle.setAttribute('aria-expanded', String(reasoningExpanded));
  }

  function syncHeader(): void {
    const detailsAvailable = hasDetails();
    if (!finalized) {
      const active = [...steps].reverse().find((s) => s.status === 'running');
      const doneCount = steps.filter((s) => s.status !== 'running').length;
      if (active) {
        summaryText.textContent = doneCount > 0
          ? `正在执行：${active.label}（第 ${doneCount + 1} 步）`
          : `正在执行：${active.label}`;
      } else {
        summaryText.textContent = sanitizeLabel(phaseLabel, baseLabel);
      }

      if (detailsAvailable && !userToggledList) {
        expanded = true;
      }
      chevron.hidden = !detailsAvailable;
      toggleBtn.disabled = !detailsAvailable;
      root.classList.toggle('is-expanded', expanded && detailsAvailable);
      toggleBtn.setAttribute('aria-expanded', String(expanded && detailsAvailable));
      detailsWrap.hidden = !expanded || !detailsAvailable;
      list.hidden = steps.length === 0;
      renderReasoning();
      syncElapsed();
      return;
    }

    const total = steps.length;
    const failed = steps.filter((s) => s.status === 'fail').length;
    const duration = Math.max(1, Math.round((Date.now() - startedAt) / 1000));
    const durationSuffix = duration >= 2 ? ` · ${formatDuration(duration)}` : '';

    root.classList.remove('is-running', 'is-answering');
    root.classList.add('is-done');
    chevron.hidden = false;
    toggleBtn.disabled = false;
    statusIcon.replaceChildren(icon(failed > 0 ? 'warn' : 'check'));

    if (total > 0) {
      summaryText.textContent = failed > 0
        ? `已执行 ${total} 项操作（${failed} 项未成功）${durationSuffix}`
        : `已执行 ${total} 项操作${durationSuffix}`;
    } else {
      summaryText.textContent = `已完成思考${durationSuffix}`;
    }

    root.classList.toggle('is-expanded', expanded);
    toggleBtn.setAttribute('aria-expanded', String(expanded));
    detailsWrap.hidden = !expanded;
    list.hidden = steps.length === 0;
    renderReasoning();
    syncElapsed();
  }

  toggleBtn.onclick = () => {
    if (!hasDetails()) return;
    userToggledList = true;
    expanded = !expanded;
    syncHeader();
  };

  reasoningToggle.onclick = () => {
    reasoningExpanded = !reasoningExpanded;
    renderReasoning();
  };

  syncHeader();

  return {
    element: root,
    setThinking(label: string) {
      baseLabel = sanitizeLabel(label, DEFAULT_THINKING_LABEL);
      phaseLabel = baseLabel;
      syncHeader();
    },
    setPhase(phase: AssistantLoadingPhase | 'answering', detail?: string) {
      if (finalized) return;
      root.classList.toggle('is-answering', phase === 'answering');
      if (phase === 'connecting') {
        phaseLabel = baseLabel;
      } else if (phase === 'thinking') {
        phaseLabel = '正在思考';
      } else if (phase === 'preparing_tool') {
        const cleanDetail = (detail ?? '').trim();
        phaseLabel = cleanDetail ? `准备执行：${cleanDetail}` : '正在准备操作';
      } else if (phase === 'summarizing') {
        phaseLabel = steps.length > 0 ? '操作已完成，正在整理回答' : '正在整理回答';
      } else {
        phaseLabel = '正在输出回答';
      }
      syncHeader();
    },
    appendReasoning(delta: string) {
      if (finalized || !delta) return;
      reasoningText += delta;
      const hasRunningTool = steps.some((s) => s.status === 'running');
      if (!hasRunningTool) {
        phaseLabel = '正在思考';
      }
      syncHeader();
    },
    startTool(name: string, label: string) {
      const safeLabel = sanitizeLabel(label, '处理操作');
      root.classList.remove('is-answering');
      steps.push({ name, label: safeLabel, ok: true, status: 'running' });
      renderSteps();
      syncHeader();
    },
    endTool(name: string, label: string, ok: boolean) {
      const safeLabel = sanitizeLabel(label, '处理操作');
      const running = [...steps].reverse().find((s) => s.name === name && s.status === 'running');
      if (running) {
        running.status = ok ? 'ok' : 'fail';
        running.ok = ok;
      } else {
        steps.push({ name, label: safeLabel, ok, status: ok ? 'ok' : 'fail' });
      }
      renderSteps();
      syncHeader();
    },
    finalize(): AssistantToolStepRecord[] {
      stopTimer();
      if (finalized) return steps.map(({ name, label, ok }) => ({ name, label, ok }));
      finalized = true;
      for (const s of steps) {
        if (s.status === 'running') {
          s.status = 'ok';
          s.ok = true;
        }
      }
      if (!hasDetails()) {
        root.remove();
        return [];
      }
      expanded = false;
      reasoningExpanded = false;
      renderSteps();
      syncHeader();
      return steps.map(({ name, label, ok }) => ({ name, label, ok }));
    },
    remove() {
      stopTimer();
      root.remove();
    },
  };
}

/** 渲染历史消息已保存的工具步骤折叠胶囊 */
export function renderSavedToolTrace(steps: readonly AssistantToolStepRecord[]): HTMLElement | null {
  if (!steps.length) return null;
  const trace = createToolTrace('');
  for (const step of steps) {
    trace.startTool(step.name, step.label);
    trace.endTool(step.name, step.label, step.ok);
  }
  trace.finalize();
  return trace.element;
}
