// 第三方中转的错误体格式不统一：{error:{message}}、{code,message}、{detail} 或纯文本。
// 这里统一取出一条能给用户看的说明，并把常见的 code 翻成中文提示。
export function serviceErrorDetail(data: unknown, status: number): string {
  if (!data || typeof data !== 'object') return `服务返回 ${status}`;
  const record = data as Record<string, unknown>;
  const error = record.error;
  if (typeof error === 'string' && error.trim()) return error.trim();
  if (error && typeof error === 'object' && typeof (error as { message?: unknown }).message === 'string') {
    return (error as { message: string }).message;
  }
  if (typeof record.message === 'string' && record.message.trim()) {
    const code = typeof record.code === 'string' ? record.code : '';
    const friendly = friendlyErrorCode(code);
    return friendly ? `${friendly}：${record.message}` : record.message;
  }
  if (typeof record.detail === 'string' && record.detail.trim()) return record.detail;
  return `服务返回 ${status}`;
}

export function friendlyErrorCode(code: string): string | undefined {
  switch (code.toUpperCase()) {
    case 'API_KEY_REQUIRED':
    case 'INVALID_API_KEY':
    case 'UNAUTHORIZED':
      return '密钥无效或没填';
    case 'INSUFFICIENT_BALANCE':
    case 'QUOTA_EXCEEDED':
    case 'INSUFFICIENT_QUOTA':
      return '余额不足或额度用完';
    case 'MODEL_NOT_ALLOWED':
    case 'NO_PERMISSION':
    case 'FORBIDDEN':
      return '这把密钥没有该模型权限';
    case 'RATE_LIMIT_EXCEEDED':
    case 'TOO_MANY_REQUESTS':
      return '请求太频繁';
    case 'MODEL_NOT_FOUND':
      return '模型名不对或该服务没有这个模型';
    // 以下来自本项目云端转发层（functions/api/llm-relay）
    case 'UPSTREAM_UNREACHABLE':
    case 'UPSTREAM_TIMEOUT':
      return '中转线路暂时不可用';
    case 'ORIGIN_NOT_ALLOWED':
      return '当前访问来源未被允许';
    case 'RELAY_ROUTE_NOT_FOUND':
      return '转发线路不存在';
    default:
      return undefined;
  }
}
