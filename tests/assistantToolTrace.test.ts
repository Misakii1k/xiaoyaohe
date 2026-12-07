// @vitest-environment happy-dom
import { describe, expect, it, vi } from 'vitest';
import { createToolTrace } from '../src/ui/assistant/toolTrace';
import { readResponsesStream, readStreamingReply } from '../src/ai/assistant';

function streamFromChunks(chunks: string[]): ReadableStream<Uint8Array> {
  const encoder = new TextEncoder();
  return new ReadableStream<Uint8Array>({
    start(controller) {
      for (const chunk of chunks) {
        controller.enqueue(encoder.encode(chunk));
      }
      controller.close();
    },
  });
}

describe('assistant toolTrace loading & reasoning UI', () => {
  it('never renders empty summary text even when initial label or tool label is blank', () => {
    const trace = createToolTrace('   ');
    document.body.append(trace.element);

    const summary = trace.element.querySelector('.ai-trace-summary')!;
    expect(summary.textContent?.trim()).toBe('正在思考');

    trace.startTool('custom_tool', '   ');
    expect(summary.textContent?.trim()).toContain('处理操作');
    // 运行中自动展开步骤列表
    const list = trace.element.querySelector('.ai-trace-list') as HTMLElement;
    expect(list.hidden).toBe(false);

    trace.endTool('custom_tool', '   ', true);
    trace.setPhase('summarizing');
    expect(summary.textContent?.trim()).toBe('操作已完成，正在整理回答');

    const records = trace.finalize();
    expect(records).toHaveLength(1);
    expect(trace.element.classList.contains('is-done')).toBe(true);
    // 结束后默认折叠为紧凑摘要
    expect((trace.element.querySelector('.ai-trace-details') as HTMLElement).hidden).toBe(true);
    trace.remove();
  });

  it('shows collapsible reasoning process during streaming and keeps it inspectable after finalize', () => {
    const trace = createToolTrace('正在连接模型');
    document.body.append(trace.element);

    trace.appendReasoning('先查看今日待服药品，再对比库存。');
    const summary = trace.element.querySelector('.ai-trace-summary')!;
    expect(summary.textContent?.trim()).toBe('正在思考');

    const reasoningBox = trace.element.querySelector('.ai-trace-reasoning') as HTMLElement;
    expect(reasoningBox.hidden).toBe(false);
    expect(trace.element.querySelector('.ai-trace-reasoning-body')?.textContent).toContain('先查看今日待服药品');

    trace.finalize();
    expect(trace.element.isConnected).toBe(true);
    expect(summary.textContent).toContain('已完成思考');
    trace.remove();
  });

  it('removes trace when neither tool nor reasoning occurred', () => {
    const trace = createToolTrace('正在连接模型');
    document.body.append(trace.element);
    expect(trace.finalize()).toEqual([]);
    expect(trace.element.isConnected).toBe(false);
  });
});

describe('assistant streaming progress hooks', () => {
  it('captures reasoning_content and tool_calls preparation in Chat Completions stream', async () => {
    const reasoning: string[] = [];
    const preparedTools: string[] = [];
    const texts: string[] = [];

    const sse = streamFromChunks([
      'data: {"choices":[{"delta":{"reasoning_content":"先查库存"}}]}\n\n',
      'data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","type":"function","function":{"name":"list_my_medications","arguments":"{"}}]}}]}\n\n',
      'data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"}"}}]}}]}\n\n',
      'data: [DONE]\n\n',
    ]);

    const reply = await readStreamingReply(
      sse,
      (delta) => texts.push(delta),
      {
        onReasoning: (delta) => reasoning.push(delta),
        onToolPreparing: (name) => preparedTools.push(name),
      },
    );

    expect(reasoning.join('')).toBe('先查库存');
    expect(preparedTools).toEqual(['list_my_medications']);
    expect(reply.tool_calls?.[0]?.function.name).toBe('list_my_medications');
    expect(texts).toEqual([]);
  });

  it('captures reasoning deltas and function_call preparation in Responses stream', async () => {
    const onReasoning = vi.fn();
    const onToolPreparing = vi.fn();

    const sse = streamFromChunks([
      'data: {"type":"response.reasoning_summary_text.delta","delta":"核对剂量"}\n\n',
      'data: {"type":"response.output_item.added","item":{"type":"function_call","id":"fc_1","call_id":"call_1","name":"get_today_plan"}}\n\n',
      'data: {"type":"response.function_call_arguments.delta","item_id":"call_1","delta":"{}"}\n\n',
      'data: {"type":"response.completed","response":{"output":[{"type":"function_call","call_id":"call_1","name":"get_today_plan","arguments":"{}"}]}}\n\n',
    ]);

    const reply = await readResponsesStream(sse, undefined, { onReasoning, onToolPreparing });
    expect(onReasoning).toHaveBeenCalledWith('核对剂量');
    expect(onToolPreparing).toHaveBeenCalledWith('get_today_plan');
    expect(reply.tool_calls?.[0]?.function.name).toBe('get_today_plan');
  });
});
