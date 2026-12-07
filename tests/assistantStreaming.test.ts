import { describe, expect, it } from 'vitest';
import { readResponsesStream, readStreamingReply } from '../src/ai/assistant';

function streamOf(...chunks: string[]): ReadableStream<Uint8Array> {
  return new ReadableStream({
    start(controller) {
      for (const chunk of chunks) controller.enqueue(new TextEncoder().encode(chunk));
      controller.close();
    },
  });
}

function openStream(chunk: string): ReadableStream<Uint8Array> {
  return new ReadableStream<Uint8Array>({
    start(controller) {
      controller.enqueue(new TextEncoder().encode(chunk));
    },
  });
}

describe('assistant streaming responses', () => {
  it('emits text deltas while assembling the final reply', async () => {
    const deltas: string[] = [];
    const result = await readStreamingReply(streamOf(
      'data: {"choices":[{"delta":{"content":"你好"}}]}\n\n',
      'data: {"choices":[{"delta":{"content":"，今天好"}}]}\n\n',
      'data: [DONE]\n\n',
    ), (value) => deltas.push(value));

    expect(deltas).toEqual(['你好', '，今天好']);
    expect(result).toMatchObject({ content: '你好，今天好' });
  });

  it('assembles fragmented tool-call arguments', async () => {
    const first = JSON.stringify({
      choices: [{ delta: {
        tool_calls: [{ index: 0, id: 'call-1', type: 'function', function: { name: 'web_search_exa', arguments: '{"query":"' } }],
      } }],
    });
    const second = JSON.stringify({
      choices: [{ delta: { tool_calls: [{ index: 0, function: { arguments: 'Exa MCP"}' } }] } }],
    });
    const result = await readStreamingReply(streamOf(
      `data: ${first}\n\n`,
      `data: ${second}\n\n`,
      'data: [DONE]\n\n',
    ));

    expect(result.tool_calls).toEqual([{
      id: 'call-1',
      type: 'function',
      function: { name: 'web_search_exa', arguments: '{"query":"Exa MCP"}' },
    }]);
  });

  it('returns after [DONE] even when the relay keeps the body open', async () => {
    const body = openStream(
      'data: {"choices":[{"delta":{"content":"及时返回"}}]}\n\n' +
      'data: [DONE]\n\n' +
      'data: {"choices":[{"delta":{"content":"尾部"}}]}\n\n',
    );
    const result = await readStreamingReply(body);
    expect(result.content).toBe('及时返回尾部');
    expect(body.locked).toBe(false);
  });
});

describe('assistant Responses streaming', () => {
  it('streams output_text deltas and assembles function calls with call_id', async () => {
    const deltas: string[] = [];
    const events = [
      { type: 'response.output_item.added', item: { type: 'function_call', call_id: 'fc_1', name: 'web_search_exa', arguments: '' } },
      { type: 'response.function_call_arguments.delta', item_id: 'fc_1', delta: '{"query":"' },
      { type: 'response.function_call_arguments.delta', item_id: 'fc_1', delta: 'Exa"}' },
      { type: 'response.output_text.delta', delta: '稍等，' },
      { type: 'response.output_text.delta', delta: '我查一下。' },
      { type: 'response.output_item.done', item: { type: 'function_call', call_id: 'fc_1', name: 'web_search_exa', arguments: '{"query":"Exa"}' } },
    ];
    const result = await readResponsesStream(streamOf(
      ...events.map((event) => `data: ${JSON.stringify(event)}\n\n`),
      'data: [DONE]\n\n',
    ), (value) => deltas.push(value));

    expect(deltas).toEqual(['稍等，', '我查一下。']);
    expect(result.content).toBe('稍等，我查一下。');
    expect(result.tool_calls).toEqual([{
      id: 'fc_1',
      type: 'function',
      function: { name: 'web_search_exa', arguments: '{"query":"Exa"}' },
    }]);
  });

  it('surfaces a response.failed event as a service error', async () => {
    await expect(readResponsesStream(streamOf(
      `data: ${JSON.stringify({ type: 'response.failed', error: { message: '额度不足' } })}\n\n`,
    ))).rejects.toThrow(/额度不足/);
  });

  it('returns after response.completed even when the relay keeps the body open', async () => {
    const body = openStream(
      'data: {"type":"response.output_text.delta","delta":"及时返回"}\n\n' +
      'data: {"type":"response.completed","response":{"output":[]}}\n\n',
    );
    const result = await readResponsesStream(body);
    expect(result.content).toBe('及时返回');
    expect(body.locked).toBe(false);
  });
});
