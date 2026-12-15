import type { Env } from './types';

export class Live {
  constructor(private state: DurableObjectState) {}

  async fetch(request: Request) {
    if (request.method === 'POST') {
      const kind = await request.text();
      for (const socket of this.state.getWebSockets()) {
        try { socket.send(kind); } catch { socket.close(); }
      }
      return new Response(null, { status: 204 });
    }
    const pair = new WebSocketPair();
    this.state.acceptWebSocket(pair[1]);
    return new Response(null, { status: 101, webSocket: pair[0], headers: { 'Sec-WebSocket-Protocol': 'medbox' } });
  }

  webSocketMessage(socket: WebSocket) {
    socket.close(1008, 'Receive only');
  }
}

export function channel(env: Env, id: string) {
  return env.LIVE.get(env.LIVE.idFromName(id));
}

export async function notify(env: Env, id: string, kind: string) {
  await channel(env, id).fetch('https://internal/', { method: 'POST', body: kind })
    .catch(() => undefined);
}
