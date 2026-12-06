import { el, icon } from '../components';
import type { AssistantToolStepRecord } from '../../db/schema';

export interface ToolTraceStep extends AssistantToolStepRecord {
  status: 'running' | 'ok' | 'fail';
}

export interface ToolTraceHandle {
  element: HTMLElement;
  setThinking: (label: string) => void;
  startTool: (name: string, label: string) => void;
  endTool: (name: string, label: string, ok: boolean) => void;
  finalize: () => AssistantToolStepRecord[];
  remove: () => void;
}

/**
 * 创建实时工具执行进度与折叠轨迹组件：
 * - 思考/执行阶段显示当前实时步骤与呼吸状态点；
 * - 完成后若调用过工具，自动折叠为极简单行胶囊（如「已完成 2 项操作 ▾」），点击可展开详情；
 * - 若未调用任何工具且仅是普通问答，finalize 时自动移除避免留空占位。
 */
export function createToolTrace(initialThinking = '正在思考'): ToolTraceHandle {
  const steps: ToolTraceStep[] = [];
  let thinkingLabel = initialThinking;
  let finalized = false;
  let expanded = false;

  const root = el('div', { class: 'ai-trace is-running' });
  const toggleBtn = el('button', {
    class: 'ai-trace-head',
    type: 'button',
    'aria-expanded': 'false',
  }) as HTMLButtonElement;
  const statusIcon = el('span', { class: 'ai-trace-indicator', 'aria-hidden': 'true' });
  const summaryText = el('span', { class: 'ai-trace-summary', text: initialThinking });
  const dots = el('span', { class: 'ai-dots', 'aria-hidden': 'true' }, [el('i'), el('i'), el('i')]);
  const chevron = el('span', { class: 'ai-trace-chevron', 'aria-hidden': 'true' }, [icon('chevron-right')]);
  chevron.hidden = true;

  toggleBtn.append(statusIcon, summaryText, dots, chevron);

  const list = el('ol', { class: 'ai-trace-list' });
  list.hidden = true;

  root.append(toggleBtn, list);

  function renderSteps(): void {
    list.replaceChildren();
    for (const step of steps) {
      const li = el('li', { class: `ai-trace-item is-${step.status}` });
      const badge = el('span', { class: 'ai-trace-item-icon', 'aria-hidden': 'true' });
      if (step.status === 'running') {
        badge.append(el('span', { class: 'ai-trace-pulse' }));
      } else if (step.status === 'ok') {
        badge.append(icon('check'));
      } else {
        badge.append(icon('warn'));
      }
      li.append(badge, el('span', { class: 'ai-trace-item-label', text: step.label }));
      list.append(li);
    }
  }

  function syncHeader(): void {
    if (!finalized) {
      const active = [...steps].reverse().find((s) => s.status === 'running');
      const doneCount = steps.filter((s) => s.status !== 'running').length;
      if (active) {
        summaryText.textContent = doneCount > 0
          ? `${active.label}（第 ${doneCount + 1} 步）`
          : active.label;
      } else {
        summaryText.textContent = thinkingLabel;
      }
      dots.hidden = false;
      chevron.hidden = steps.length === 0;
      toggleBtn.disabled = steps.length === 0;
      list.hidden = !expanded || steps.length === 0;
      return;
    }

    const total = steps.length;
    const failed = steps.filter((s) => s.status === 'fail').length;
    root.classList.remove('is-running');
    root.classList.add('is-done');
    dots.hidden = true;
    chevron.hidden = false;
    toggleBtn.disabled = false;
    statusIcon.replaceChildren(icon(failed > 0 ? 'warn' : 'check'));
    summaryText.textContent = failed > 0
      ? `已完成 ${total} 项操作（${failed} 项未成功）`
      : `已完成 ${total} 项操作`;
    list.hidden = !expanded;
  }

  toggleBtn.onclick = () => {
    if (steps.length === 0) return;
    expanded = !expanded;
    root.classList.toggle('is-expanded', expanded);
    toggleBtn.setAttribute('aria-expanded', String(expanded));
    list.hidden = !expanded;
  };

  syncHeader();

  return {
    element: root,
    setThinking(label: string) {
      thinkingLabel = label;
      syncHeader();
    },
    startTool(name: string, label: string) {
      steps.push({ name, label, ok: true, status: 'running' });
      renderSteps();
      syncHeader();
    },
    endTool(name: string, label: string, ok: boolean) {
      const running = [...steps].reverse().find((s) => s.name === name && s.status === 'running');
      if (running) {
        running.status = ok ? 'ok' : 'fail';
        running.ok = ok;
      } else {
        steps.push({ name, label, ok, status: ok ? 'ok' : 'fail' });
      }
      renderSteps();
      syncHeader();
    },
    finalize(): AssistantToolStepRecord[] {
      if (finalized) return steps.map(({ name, label, ok }) => ({ name, label, ok }));
      finalized = true;
      for (const s of steps) {
        if (s.status === 'running') {
          s.status = 'ok';
          s.ok = true;
        }
      }
      if (steps.length === 0) {
        root.remove();
        return [];
      }
      expanded = false;
      root.classList.remove('is-expanded');
      toggleBtn.setAttribute('aria-expanded', 'false');
      renderSteps();
      syncHeader();
      return steps.map(({ name, label, ok }) => ({ name, label, ok }));
    },
    remove() {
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
