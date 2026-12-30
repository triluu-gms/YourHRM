// SAAS-P2C-12: the service worker caches static files only; API answers (payslips) are never intercepted or stored
import { beforeEach, describe, expect, it, vi } from 'vitest';
import source from '../../../public/sw.js?raw';
const ORIGIN = 'https://hrm.example.vn';

type Listener = (event: unknown) => void;
interface Sw {
  strategyFor: (r: { method: string; url: string; mode?: string }, origin: string) => string;
  isStorable: (r: unknown) => boolean;
  safeLink: (l: unknown) => string;
}

function load() {
  const listeners: Record<string, Listener> = {};
  const stored: string[] = [];
  const cache = {
    match: vi.fn(async () => undefined),
    put: vi.fn(async (req: { url: string } | string) => {
      stored.push(typeof req === 'string' ? req : req.url);
    }),
    addAll: vi.fn(async (urls: string[]) => {
      stored.push(...urls);
    }),
    keys: vi.fn(async () => []),
    delete: vi.fn(async () => true),
  };
  const caches = { open: vi.fn(async () => cache), keys: vi.fn(async () => []), delete: vi.fn() };
  const notifications: { title: string; options: { body: string; data: { url: string } } }[] = [];
  const self = {
    location: { origin: ORIGIN },
    navigator: {},
    addEventListener: (type: string, l: Listener) => {
      listeners[type] = l;
    },
    skipWaiting: vi.fn(),
    clients: { claim: vi.fn(), matchAll: vi.fn(async () => []), openWindow: vi.fn() },
    registration: {
      showNotification: vi.fn(async (title: string, options: { body: string; data: { url: string } }) => {
        notifications.push({ title, options });
      }),
    },
  } as Record<string, unknown>;
  const fetchFn = vi.fn(async () => new Response('x', { status: 200 }));
  new Function('self', 'caches', 'fetch', source)(self, caches, fetchFn);
  return { sw: self.__yhrmSw as Sw, listeners, stored, notifications, fetchFn, cache };
}

describe('service worker', () => {
  let w: ReturnType<typeof load>;
  beforeEach(() => {
    w = load();
  });

  it('never intercepts the API or the BFF, payslips above all', () => {
    for (const path of ['/api/v1/payroll/payslips/ess', '/api/v1/payroll/payslips/ess/1/pdf', '/api/v1/core/me', '/bff/session', '/bff/login']) {
      expect(w.sw.strategyFor({ method: 'GET', url: ORIGIN + path, mode: 'cors' }, ORIGIN)).toBe('bypass');
      expect(w.sw.strategyFor({ method: 'GET', url: ORIGIN + path, mode: 'navigate' }, ORIGIN)).toBe('bypass');
    }
    const respondWith = vi.fn();
    w.listeners.fetch!({ request: { method: 'GET', url: `${ORIGIN}/api/v1/payroll/payslips/ess?employmentId=e`, mode: 'cors' }, respondWith });
    expect(respondWith).not.toHaveBeenCalled();
  });

  it('caches hashed assets and icons only, never writes, other origins or other paths', () => {
    expect(w.sw.strategyFor({ method: 'GET', url: `${ORIGIN}/assets/index-abc123.js` }, ORIGIN)).toBe('static');
    expect(w.sw.strategyFor({ method: 'GET', url: `${ORIGIN}/icons/icon-192.png` }, ORIGIN)).toBe('static');
    expect(w.sw.strategyFor({ method: 'POST', url: `${ORIGIN}/assets/x.js` }, ORIGIN)).toBe('bypass');
    expect(w.sw.strategyFor({ method: 'GET', url: 'https://files.example.vn/payslip.pdf' }, ORIGIN)).toBe('bypass');
    expect(w.sw.strategyFor({ method: 'GET', url: `${ORIGIN}/something.json` }, ORIGIN)).toBe('bypass');
    expect(w.sw.strategyFor({ method: 'GET', url: `${ORIGIN}/payroll/me/payslips`, mode: 'navigate' }, ORIGIN)).toBe('navigate');
  });

  it('stores only plain 200 answers without no-store / private', () => {
    const r = (status: number, cc?: string, type = 'basic') => ({ ok: status < 300, status, type, headers: new Headers(cc ? { 'Cache-Control': cc } : {}) });
    expect(w.sw.isStorable(r(200, 'public, max-age=31536000, immutable'))).toBe(true);
    expect(w.sw.isStorable(r(200, 'no-store'))).toBe(false);
    expect(w.sw.isStorable(r(200, 'private, max-age=60'))).toBe(false);
    expect(w.sw.isStorable(r(206))).toBe(false);
    expect(w.sw.isStorable(r(200, undefined, 'opaque'))).toBe(false);
  });

  it('precaches the offline page and icons, nothing personal', async () => {
    let done: Promise<unknown> = Promise.resolve();
    w.listeners.install!({ waitUntil: (p: Promise<unknown>) => (done = p) });
    await done;
    expect(w.stored).toContain('/offline.html');
    expect(w.stored.every((u) => !u.startsWith('/api') && !u.startsWith('/bff') && u !== '/' && u !== '/index.html')).toBe(true);
  });

  it('shows the generic push text and opens same-origin links only', async () => {
    let done: Promise<unknown> = Promise.resolve();
    w.listeners.push!({ data: { json: () => ({ url: 'https://evil.example/x' }) }, waitUntil: (p: Promise<unknown>) => (done = p) });
    await done;
    expect(w.notifications[0]!.title).toBe('YourHRM');
    expect(w.notifications[0]!.options.body).toBe('Bạn có thông báo mới trên YourHRM.');
    expect(w.notifications[0]!.options.data.url).toBe('/');
    expect(w.sw.safeLink('/payroll/me/payslips?x=1')).toBe('/payroll/me/payslips?x=1');
    expect(w.sw.safeLink('//evil.example/x')).toBe('/');
  });
});
