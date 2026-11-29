import { describe, expect, it } from 'vitest';
import { needsLlmRelay, relayRouteForHost, resolveLlmRequestBaseUrl } from '../src/ai/llmRelay';
import { resolveResponsesUrl } from '../src/ai/responsesApi';
import { resolveImageEditUrl, resolveImageGenUrl } from '../src/features/aiImageStudio';

const RELAY = 'https://xiaoyaohe.pages.dev/api/llm-relay';

describe('LLM relay host mapping', () => {
  it('maps yuyu API hosts to the relay and leaves every other provider untouched', () => {
    expect(relayRouteForHost('www.anzhiyu.com')).toBe('anzhiyu');
    expect(relayRouteForHost('ANZHIYU.COM')).toBe('anzhiyu');
    expect(relayRouteForHost('cf.anzhiyu.com')).toBe('anzhiyu-cf');
    expect(relayRouteForHost('api.deepseek.com')).toBeUndefined();
    // 仿冒域名不能命中白名单
    expect(relayRouteForHost('evil-anzhiyu.com')).toBeUndefined();
    expect(relayRouteForHost('www.anzhiyu.com.evil.example')).toBeUndefined();

    expect(needsLlmRelay('https://www.anzhiyu.com/v1')).toBe(true);
    expect(needsLlmRelay('https://api.deepseek.com/v1')).toBe(false);
    expect(needsLlmRelay('not a url')).toBe(false);
  });

  it('rewrites only the request address, keeping the saved path', () => {
    expect(resolveLlmRequestBaseUrl('https://www.anzhiyu.com/v1')).toBe(`${RELAY}/anzhiyu/v1`);
    expect(resolveLlmRequestBaseUrl('https://www.anzhiyu.com/v1/')).toBe(`${RELAY}/anzhiyu/v1`);
    expect(resolveLlmRequestBaseUrl('https://cf.anzhiyu.com/v1')).toBe(`${RELAY}/anzhiyu-cf/v1`);
    expect(resolveLlmRequestBaseUrl('https://anzhiyu.com')).toBe(`${RELAY}/anzhiyu`);
    // 其余服务商原样返回
    expect(resolveLlmRequestBaseUrl('https://api.deepseek.com/v1')).toBe('https://api.deepseek.com/v1');
    expect(resolveLlmRequestBaseUrl('http://127.0.0.1:11434/v1')).toBe('http://127.0.0.1:11434/v1');
  });
});

describe('Endpoint builders go through the relay for relayed hosts', () => {
  it('Responses endpoint', () => {
    expect(resolveResponsesUrl('https://www.anzhiyu.com/v1')).toBe(`${RELAY}/anzhiyu/v1/responses`);
    expect(resolveResponsesUrl('https://api.deepseek.com/v1')).toBe('https://api.deepseek.com/v1/responses');
  });

  it('Image endpoints', () => {
    expect(resolveImageEditUrl('https://www.anzhiyu.com/v1')).toBe(`${RELAY}/anzhiyu/v1/images/edits`);
    expect(resolveImageGenUrl('https://cf.anzhiyu.com/v1')).toBe(`${RELAY}/anzhiyu-cf/v1/images/generations`);
    expect(resolveImageGenUrl('https://api.relay.example.com/v1')).toBe('https://api.relay.example.com/v1/images/generations');
  });
});
