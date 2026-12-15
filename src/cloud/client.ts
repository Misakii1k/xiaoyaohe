import { API } from './api';
import { getSession } from './auth';
import { createButton } from '../ui/primitives/Button';

export async function mountFamilyButton(host: HTMLElement, signal?: AbortSignal) {
  if (!await getSession() || signal?.aborted) return;
  host.prepend(createButton({
    label: '家庭', variant: 'text', ariaLabel: '切换家庭药箱',
    onClick: () => void import('./family').then(module => module.openFamilySwitcher()),
  }));
}

let socket: WebSocket | undefined;
let retry: number | undefined;
let generation = 0;
let delay = 3000;
const changed = (detail: string) => window.dispatchEvent(new CustomEvent('medbox:cloud-change', { detail }));

async function connect() {
  const attempt = ++generation;
  clearTimeout(retry);
  socket?.close();
  socket = undefined;
  if (!navigator.onLine) return;
  const session = await getSession();
  if (!session || attempt !== generation) return;
  const live = new WebSocket(API.replace('https:', 'wss:') + '/live', ['medbox', session.token]);
  socket = live;
  live.onopen = () => {
    delay = 3000;
    changed('sync');
  };
  live.onmessage = event => {
    if (attempt === generation && ['family', 'sync'].includes(event.data)) changed(event.data);
  };
  live.onclose = () => {
    if (attempt !== generation) return;
    socket = undefined;
    retry = window.setTimeout(reconnect, delay);
    delay = Math.min(300000, delay * 2);
  };
}

const reconnect = () => void connect().catch(() => undefined);

export async function startCloud() {
  async function activate() {
    reconnect();
    if (!await getSession()) return;
    const [family, sync] = await Promise.all([import('./family'), import('./sync')]);
    family.startFamily();
    sync.startCloudSync();
  }
  window.addEventListener('online', reconnect);
  window.addEventListener('offline', reconnect);
  window.addEventListener('medbox:cloud-change', event => {
    if ((event as CustomEvent).detail === 'auth') void activate().catch(() => undefined);
  });
  document.addEventListener('visibilitychange', () => {
    if (!document.hidden && !socket) reconnect();
  });
  await activate();
}
