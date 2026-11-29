import { afterEach, describe, expect, it, vi } from 'vitest';
import { normalizeAndValidateBaseUrl, normalizeLlmProtocol, pingLlm } from '../src/ai/llmConfig';

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('AI provider URL validation', () => {
  it('allows HTTPS API paths and rejects credential-bearing or ambiguous URLs', () => {
    expect(normalizeAndValidateBaseUrl('https://api.example.com/v1/')).toBe(
      'https://api.example.com/v1',
    );
    expect(() => normalizeAndValidateBaseUrl('http://api.example.com/v1')).toThrow(/HTTPS/);
    expect(() => normalizeAndValidateBaseUrl('https://user:secret@api.example.com/v1')).toThrow(
      /账号密码/,
    );
    expect(() => normalizeAndValidateBaseUrl('https://api.example.com/v1?token=secret')).toThrow(
      /查询参数/,
    );
    expect(() => normalizeAndValidateBaseUrl('https://api.example.com/v1#models')).toThrow(/片段/);
  });

  it('strips /chat/completions and /models suffixes for third-party OpenAI-compatible providers like WeChat API', () => {
    expect(
      normalizeAndValidateBaseUrl('https://chatapi.weixin.qq.com/openai/v1/chat/completions'),
    ).toBe('https://chatapi.weixin.qq.com/openai/v1');

    expect(
      normalizeAndValidateBaseUrl('https://chatapi.weixin.qq.com/openai/v1/chat/completions/'),
    ).toBe('https://chatapi.weixin.qq.com/openai/v1');

    expect(
      normalizeAndValidateBaseUrl('https://api.deepseek.com/v1/models'),
    ).toBe('https://api.deepseek.com/v1');

    expect(
      normalizeAndValidateBaseUrl('  "https://api.siliconflow.cn/v1/chat/completions"  '),
    ).toBe('https://api.siliconflow.cn/v1');

    expect(
      normalizeAndValidateBaseUrl('https://api.relay.example.com/v1/images/generations'),
    ).toBe('https://api.relay.example.com/v1');

    expect(
      normalizeAndValidateBaseUrl('https://api.relay.example.com/v1/images/edits/'),
    ).toBe('https://api.relay.example.com/v1');
  });

  it('normalizes yuyu API addresses: strips /responses, collapses /v1 and fills the OpenAI path', () => {
    expect(normalizeAndValidateBaseUrl('https://www.anzhiyu.com/v1/responses')).toBe(
      'https://www.anzhiyu.com/v1',
    );
    expect(normalizeAndValidateBaseUrl('https://www.anzhiyu.com/')).toBe(
      'https://www.anzhiyu.com/v1',
    );
    expect(normalizeAndValidateBaseUrl('https://www.anzhiyu.com/v1/v1')).toBe(
      'https://www.anzhiyu.com/v1',
    );
    // CF 加速线路同样只填根地址时补 /v1
    expect(normalizeAndValidateBaseUrl('https://cf.anzhiyu.com/')).toBe(
      'https://cf.anzhiyu.com/v1',
    );
  });

  it('routes yuyu API calls through the same-origin relay because the host sends no CORS headers', async () => {
    const fetchMock = vi.fn(async (url: string) => {
      expect(url).toBe('https://xiaoyaohe.pages.dev/api/llm-relay/anzhiyu/v1/models');
      return {
        ok: true,
        status: 200,
        json: async () => ({ data: [{ id: 'deepseek-v4.1-flash' }] }),
      } as unknown as Response;
    });
    vi.stubGlobal('fetch', fetchMock);

    const health = await pingLlm({
      baseUrl: 'https://www.anzhiyu.com/v1',
      apiKey: 'sk-test',
      model: 'deepseek-v4.1-flash',
    });
    expect(health.state).toBe('ok');
    expect(health.models).toEqual(['deepseek-v4.1-flash']);
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it('defaults unknown protocol values to auto', () => {
    expect(normalizeLlmProtocol('chat')).toBe('chat');
    expect(normalizeLlmProtocol('responses')).toBe('responses');
    expect(normalizeLlmProtocol(undefined)).toBe('auto');
    expect(normalizeLlmProtocol('something-else')).toBe('auto');
  });

  it('treats a responses-only relay as connected instead of unreachable', async () => {
    vi.stubGlobal('fetch', vi.fn(async (url: string) => {
      if (url.endsWith('/models')) {
        return { ok: false, status: 404, json: async () => ({}) } as unknown as Response;
      }
      if (url.endsWith('/chat/completions')) {
        return { ok: false, status: 404, json: async () => ({}) } as unknown as Response;
      }
      if (url.endsWith('/responses')) {
        return { ok: true, status: 200, json: async () => ({ output_text: 'pong' }) } as unknown as Response;
      }
      throw new Error(`Unexpected url: ${url}`);
    }));

    const health = await pingLlm({
      baseUrl: 'https://relay.example.com/v1',
      apiKey: 'sk-test',
      model: 'gpt-4o-mini',
    });
    expect(health.state).toBe('ok');
    expect(health.message).toContain('Responses');
  });
});
