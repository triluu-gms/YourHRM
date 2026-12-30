// NFR-SAAS-022 (PWA) measurement, SAAS-P2C-12. Usage (from frontend/, after `npx vite build --outDir <dist>` and
// `node dev/pwa-measure/serve.mjs <dist> 4173`):
//   node dev/pwa-measure/measure.mjs <chrome binary> http://localhost:4173 <name> <latency ms> <down Mbps> <up Mbps> <cpu slowdown>
// e.g. slow 4G (Lighthouse mobile): 150 1.6 0.75 4; fast 4G: 85 9 1.5 4. Needs Node 22+ (global WebSocket).
// CDP driver: cold first load under network + CPU throttling, PWA checks, cache size, check-in round trip.
import { spawn } from 'node:child_process';
import { mkdtempSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
const [chrome, base, profile, latency, down, up, cpu] = process.argv.slice(2);
const dir = mkdtempSync(join(tmpdir(), 'yhrm-pwa-chrome-'));
const PORT = 9300 + Math.floor(Math.random() * 600);
const proc = spawn(chrome, ['--headless=new', '--no-sandbox', `--remote-debugging-port=${PORT}`, `--user-data-dir=${dir}`, 'about:blank'], { stdio: 'ignore' });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let ws; for (let i = 0; i < 300 && !ws; i++) { try { const l = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json(); const t = l.find((x) => x.type === 'page'); if (t) ws = t.webSocketDebuggerUrl; } catch { /* not up yet */ } await sleep(200); }
if (!ws) { console.error('Chrome did not start'); proc.kill(); process.exit(2); }
const sock = new WebSocket(ws); await new Promise((r) => (sock.onopen = r));
let id = 0; const pending = new Map(); const events = [];
sock.onmessage = (m) => { const d = JSON.parse(m.data); if (d.id && pending.has(d.id)) { pending.get(d.id)(d); pending.delete(d.id); } else events.push(d); };
const send = (method, params = {}) => new Promise((r) => { const i = ++id; pending.set(i, r); sock.send(JSON.stringify({ id: i, method, params })); setTimeout(() => { if (pending.delete(i)) r({ error: 'timeout ' + method }); }, 30000); });
await send('Network.enable'); await send('Page.enable'); await send('Performance.enable');
// warm the browser (process start, DNS, first connection) on a page that registers no worker
await send('Page.navigate', { url: base + '/offline.html' }); await sleep(3000);
await send('Network.clearBrowserCache');
await send('Network.emulateNetworkConditions', { offline: false, latency: Number(latency), downloadThroughput: Number(down) * 1024 * 1024 / 8, uploadThroughput: Number(up) * 1024 * 1024 / 8 });
await send('Emulation.setCPUThrottlingRate', { rate: Number(cpu) });
await send('Emulation.setDeviceMetricsOverride', { width: 412, height: 823, deviceScaleFactor: 2.625, mobile: true });
const evalJs = async (expr) => (await send('Runtime.evaluate', { expression: expr, awaitPromise: true, returnByValue: true })).result?.result?.value;
/** Waits (wall clock, at most 180 s) for the load event, then for the login form; returns ms since start or -1. */
async function waitForForm(start, seen) {
  while (Date.now() - start < 180000 && !events.slice(seen).some((e) => e.method === 'Page.loadEventFired')) await sleep(100);
  while (Date.now() - start < 180000) {
    if (await evalJs("!!document.querySelector('form input, input[type=password]')")) return Date.now() - start;
    await sleep(100);
  }
  return -1;
}
const log = (m) => process.stderr.write(`[${new Date().toISOString().slice(11, 19)}] ${m}\n`);
log('cold load');
const seen0 = events.length;
const t0 = Date.now();
await send('Page.navigate', { url: base + '/login' });
// wait for the login form (first meaningful screen) or 60 s
const ready = await waitForForm(t0, seen0);
log('login form after ' + ready + ' ms');
await sleep(1500);
const nav = await evalJs(`(() => { const n = performance.getEntriesByType('navigation')[0]; const p = Object.fromEntries(performance.getEntriesByType('paint').map(e => [e.name, Math.round(e.startTime)])); const lcp = new Promise(r => new PerformanceObserver(l => { const e = l.getEntries(); r(Math.round(e[e.length-1].startTime)); }).observe({ type: 'largest-contentful-paint', buffered: true })); return lcp.then(l => ({ ttfb: Math.round(n.responseStart), domContentLoaded: Math.round(n.domContentLoadedEventEnd), load: Math.round(n.loadEventEnd), fcp: p['first-contentful-paint'], lcp: l, transferKB: Math.round(performance.getEntriesByType('resource').reduce((s, r) => s + r.transferSize, n.transferSize) / 1024) })); })()`);
const manifest = await send('Page.getAppManifest');
const installability = await send('Page.getInstallabilityErrors');
// service worker + cache size (after the worker has installed and cached the assets)
await sleep(3000);
const sw = await evalJs(`navigator.serviceWorker.getRegistration().then(r => r ? (r.active ? 'active' : r.installing ? 'installing' : 'waiting') : 'none')`);
// second load (warm: assets from the SW cache)
log('warm load');
const seen1 = events.length; const t1 = Date.now(); await send('Page.navigate', { url: base + '/login' });
const warm = await waitForForm(t1, seen1);
await sleep(1500);
const cacheInfo = await evalJs(`(async () => { let bytes = 0, entries = 0, api = 0; for (const n of await caches.keys()) { const c = await caches.open(n); for (const k of await c.keys()) { entries++; if (new URL(k.url).pathname.startsWith('/api')) api++; const r = await c.match(k); bytes += (await r.clone().arrayBuffer()).byteLength; } } const est = await navigator.storage.estimate(); return { entries, api, cachedMB: +(bytes/1048576).toFixed(2), usageMB: +(est.usage/1048576).toFixed(2) }; })()`);
// payslip API through the worker: never cached
await evalJs(`fetch('/api/v1/payroll/payslips/ess?employmentId=x').then(r => r.status)`);
const payslipCached = await evalJs(`(async () => { for (const n of await caches.keys()) { const c = await caches.open(n); if (await c.match('/api/v1/payroll/payslips/ess?employmentId=x')) return true; } return false; })()`);
// check-in round trip (stub server answers at once: the network + client floor of NFR-SAAS-022's 2 s)
const checkIn = await evalJs(`(async () => { const xs = []; for (let i = 0; i < 5; i++) { const t = performance.now(); await fetch('/api/v1/attendance/me/check-ins/web', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ clientRef: 'm' + i, direction: 'IN' }) }); xs.push(Math.round(performance.now() - t)); } return xs; })()`);
console.log(JSON.stringify({ profile, latency: +latency, downMbps: +down, cpu: +cpu, coldLoginFormMs: ready, ...nav, warmLoginFormMs: warm, sw, manifestErrors: manifest.result?.errors, installabilityErrors: installability.result?.installabilityErrors, cache: cacheInfo, payslipCached, checkInMs: checkIn }, null, 1));
sock.close(); proc.kill();
