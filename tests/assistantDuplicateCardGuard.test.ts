// @vitest-environment happy-dom
import { beforeEach, describe, expect, it, vi } from 'vitest';

const routeState = vi.hoisted(() => ({
  config: { baseUrl: 'https://a.example.com/v1', apiKey: 'key-a', model: 'model-a' },
  candidates: [
    { id: 'a', label: 'A', baseUrl: 'https://a.example.com/v1', apiKey: 'key-a', model: 'model-a' },
  ],
}));

const dbMocks = vi.hoisted(() => ({
  listMeds: vi.fn(async () => [
    {
      id: 'm1',
      name: '氨氯地平片',
      dosageText: '5mg',
      amountPerDose: '1片',
      doseQuantity: 1,
      doseUnit: '片',
      slots: ['morning'],
      mealRels: [],
      daysOfWeek: [],
      reminderMode: 'strong',
      inventory: { remaining: 3, unit: '片', packageQuantity: 14 },
      createdAt: 1,
      updatedAt: 1,
    },
  ]),
  listRules: vi.fn(async () => [
    {
      id: 'r1',
      medId: 'm1',
      slot: 'morning',
      timeLocal: '08:00',
      enabled: true,
      escalate: { repeatEveryMin: 10, maxRepeats: 3, notifyCaregiverAfterMin: 30 },
      updatedAt: 1,
    },
  ]),
  listReminderPeriodSettings: vi.fn(async () => []),
}));

vi.mock('../src/ai/llmConfig', () => ({
  getLlmConfig: () => routeState.config,
  getLlmRouteCandidates: () => routeState.candidates,
  normalizeAndValidateBaseUrl: (url: string) => url,
  normalizeLlmProtocol: () => 'chat' as const,
}));

vi.mock('../src/ai/consent', () => ({
  requireAiConsent: vi.fn(async () => undefined),
  hasAiConsent: vi.fn(() => true),
}));

vi.mock('../src/db/local', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../src/db/local')>();
  return {
    ...actual,
    listMeds: dbMocks.listMeds,
    listRules: dbMocks.listRules,
    listReminderPeriodSettings: dbMocks.listReminderPeriodSettings,
  };
});

const { runAssistantTurn } = await import('../src/ai/assistant');

function jsonResponse(body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status: 200,
    headers: { 'content-type': 'application/json' },
  });
}

describe('runAssistantTurn duplicate read-tool & card guard', () => {
  beforeEach(() => {
    dbMocks.listMeds.mockClear();
    dbMocks.listRules.mockClear();
  });

  it('intercepts duplicate identical read-tool calls within one turn without emitting duplicate cards', async () => {
    const fetchMock = vi.fn()
      // Round 0: 模型第一次调用 list_my_medications(showCard: true)
      .mockResolvedValueOnce(jsonResponse({
        choices: [{
          message: {
            content: null,
            tool_calls: [{
              id: 'call-1',
              type: 'function',
              function: { name: 'list_my_medications', arguments: JSON.stringify({ showCard: true }) },
            }],
          },
        }],
      }))
      // Round 1: 模型犯迷糊又用一模一样的参数调了一次 list_my_medications(showCard: true)
      .mockResolvedValueOnce(jsonResponse({
        choices: [{
          message: {
            content: null,
            tool_calls: [{
              id: 'call-2',
              type: 'function',
              function: { name: 'list_my_medications', arguments: JSON.stringify({ showCard: true }) },
            }],
          },
        }],
      }))
      // Round 2: 收到防重提示后直接给出文字回答
      .mockResolvedValueOnce(jsonResponse({
        choices: [{
          message: {
            content: '氨氯地平片只剩 3 片（约 3 天用量），建议买 2 盒。',
          },
        }],
      }));
    vi.stubGlobal('fetch', fetchMock);

    const result = await runAssistantTurn(
      [{ role: 'user', content: '我应该买哪些药？' }],
      { confirmTool: async () => true },
    );

    expect(dbMocks.listMeds).toHaveBeenCalledTimes(1);
    expect(result.blocks).toHaveLength(1);
    expect(result.markdown).toContain('氨氯地平片');
    // 第二次 tool 消息应当是防重拦截提示
    const thirdReqBody = JSON.parse(fetchMock.mock.calls[2]![1]!.body as string) as {
      messages: Array<{ role: string; tool_call_id?: string; content: string }>;
    };
    const secondToolMsg = thirdReqBody.messages.find((m) => m.tool_call_id === 'call-2');
    expect(secondToolMsg?.content).toContain('无需重复调用');
  });

  it('keeps restock query turns completely card-free when using get_restock_plan', async () => {
    const fetchMock = vi.fn()
      .mockResolvedValueOnce(jsonResponse({
        choices: [{
          message: {
            content: null,
            tool_calls: [{
              id: 'call-restock',
              type: 'function',
              function: { name: 'get_restock_plan', arguments: '{}' },
            }],
          },
        }],
      }))
      .mockResolvedValueOnce(jsonResponse({
        choices: [{
          message: {
            content: '目前需要买 **氨氯地平片**：剩 3 片（每天 1 片，约剩 3 天），按 30 天用量算需补 27 片，建议买 **2 盒**（每盒 14 片）。',
          },
        }],
      }));
    vi.stubGlobal('fetch', fetchMock);

    const result = await runAssistantTurn(
      [{ role: 'user', content: '我应该买哪些药？' }],
      { confirmTool: async () => true },
    );

    expect(result.blocks).toHaveLength(0);
    expect(result.markdown).toContain('氨氯地平片');
    expect(result.markdown).toContain('2 盒');
  });
});
