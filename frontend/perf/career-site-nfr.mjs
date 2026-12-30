#!/usr/bin/env node
/* global process, console, Buffer, URL, WebSocket, setTimeout, clearTimeout */
/**
 * NFR-REC-002 measurement of the public career site (REC-P2C-04), offline, with no npm dependency: Node's own HTTP
 * server serves the production build (`vite build` → dist, gzip like the edge) and stubs the career-site API with
 * fixtures; a headless Chrome is driven over the DevTools protocol (global WebSocket, Node >= 22).
 *
 *   node perf/career-site-nfr.mjs --chrome <chrome or chrome-headless-shell> [--dist dist] [--runs 20]
 *
 * Each run is a cold load (cache disabled) of /careers and of /careers/jobs/<id> under the Lighthouse "slow 4G"
 * profile (RTT 150 ms, 1.6 Mbit/s down, 750 kbit/s up) with 4x CPU slowdown on a 412x823 mobile viewport.
 * "Content time" = the first moment the page's main content is in the DOM (list: a job link; detail: the job title
 * in an h1 and the JSON-LD script in <head>). LCP is reported too. The API answers at once, so backend time is not
 * included: add the measured p95 of the career-site API to compare with the 2 s budget.
 *
 * The page is then checked for the automatable part of WCAG 2.1 AA (html lang, title, one h1, main landmark, labels
 * of form controls, names of buttons/links, alt of images, text contrast of visible text against its background)
 * and its JSON-LD against Google's JobPosting required properties. axe-core / Lighthouse / Rich Results Test are not
 * available offline; this is a subset, see the report.
 */
import { spawn } from 'node:child_process';
import { createServer } from 'node:http';
import { mkdtempSync, readFileSync, existsSync, statSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { extname, join, normalize } from 'node:path';
import { gzipSync } from 'node:zlib';

const args = Object.fromEntries(
  process.argv.slice(2).reduce((acc, a, i, all) => (a.startsWith('--') ? [...acc, [a.slice(2), all[i + 1]]] : acc), []),
);
const DIST = args.dist ?? 'dist';
const RUNS = Number(args.runs ?? 20);
const CHROME = args.chrome;
if (!CHROME || !existsSync(join(DIST, 'index.html'))) {
  console.error('usage: node perf/career-site-nfr.mjs --chrome <path> [--dist dist] [--runs 20] (build dist first)');
  process.exit(2);
}

// ---------------------------------------------------------------------------------------------- fixtures + server

const JOB = '018f0000-0000-7000-8000-00000000f001';
const job = (i) => ({
  id: i === 0 ? JOB : `018f0000-0000-7000-8000-${String(i).padStart(12, '0')}`,
  code: `OP-${i}`,
  titleVi: `Lập trình viên Java ${i}`,
  titleEn: `Java developer ${i}`,
  orgUnitName: 'Khối Công nghệ',
  locationName: 'Hà Nội',
  jobLevelCode: 'COLLEGE_OR_ABOVE',
  employmentType: 'FULL_TIME',
  salaryText: '22.000.000 – 28.000.000 VND',
  vacancies: 2,
  postedAt: '2026-12-20T03:00:00Z',
  validThrough: '2027-01-31T16:59:59Z',
});
const jobs = Array.from({ length: 20 }, (_, i) => job(i));
const detail = {
  job: jobs[0],
  jdVi: 'Xây dựng hệ thống HRM. '.repeat(40),
  jdEn: 'Build the HRM system. '.repeat(40),
  requirements: '3 năm kinh nghiệm Java, Spring Boot, PostgreSQL.',
  screeningQuestions: [{ code: 'RELOCATE', type: 'YES_NO', textVi: 'Bạn có thể chuyển nơi làm việc?', textEn: 'Can you relocate?', required: true }],
  // the shape CareerSiteService#jsonLd produces
  jsonLd: {
    '@context': 'https://schema.org',
    '@type': 'JobPosting',
    title: 'Lập trình viên Java 0',
    description: 'Xây dựng hệ thống HRM.\n\n3 năm kinh nghiệm Java, Spring Boot, PostgreSQL.',
    identifier: { '@type': 'PropertyValue', name: 'YourHRM', value: 'OP-0' },
    datePosted: '2026-12-20',
    validThrough: '2027-01-31T23:59:59+07:00',
    employmentType: 'FULL_TIME',
    totalJobOpenings: 2,
    hiringOrganization: { '@type': 'Organization', name: 'Công ty Cổ phần ACME' },
    jobLocation: { '@type': 'Place', address: { '@type': 'PostalAddress', addressCountry: 'VN', addressLocality: 'Hà Nội' } },
    baseSalary: { '@type': 'MonetaryAmount', currency: 'VND', value: { '@type': 'QuantitativeValue', minValue: 22000000, maxValue: 28000000, unitText: 'MONTH' } },
    directApply: true,
  },
};
const notices = [
  { purpose: 'APPLICATION_PROCESSING', version: 3, titleVi: 'Thông báo xử lý dữ liệu', titleEn: 'Privacy notice', bodyVi: 'Nội dung '.repeat(80), bodyEn: 'Text '.repeat(80) },
  { purpose: 'TALENT_POOL', version: 1, titleVi: 'Nguồn ứng viên', titleEn: 'Talent pool', bodyVi: 'Nội dung', bodyEn: 'Text' },
];

const TYPES = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript', '.css': 'text/css', '.json': 'application/json', '.svg': 'image/svg+xml', '.png': 'image/png', '.woff2': 'font/woff2', '.ico': 'image/x-icon' };

function send(req, res, status, type, body) {
  const buf = Buffer.isBuffer(body) ? body : Buffer.from(body);
  const gz = /gzip/.test(req.headers['accept-encoding'] ?? '') && /text|javascript|json|svg/.test(type);
  res.writeHead(status, { 'content-type': type, ...(gz ? { 'content-encoding': 'gzip' } : {}), 'cache-control': 'no-store' });
  res.end(gz ? gzipSync(buf) : buf);
}

const server = createServer((req, res) => {
  const url = new URL(req.url, 'http://x');
  const p = url.pathname;
  const api = '/api/v1/recruitment/career-site';
  if (p === `${api}/jobs`) return send(req, res, 200, TYPES['.json'], JSON.stringify(jobs));
  if (p.startsWith(`${api}/jobs/`)) return send(req, res, 200, TYPES['.json'], JSON.stringify(detail));
  if (p === `${api}/consent-notices`) return send(req, res, 200, TYPES['.json'], JSON.stringify(notices));
  if (p.startsWith('/api/') || p.startsWith('/bff/')) {
    return send(req, res, 401, 'application/problem+json', JSON.stringify({ status: 401, code: 'unauthenticated' }));
  }
  const file = normalize(join(DIST, p));
  if (file.startsWith(normalize(DIST)) && existsSync(file) && statSync(file).isFile()) {
    return send(req, res, 200, TYPES[extname(file)] ?? 'application/octet-stream', readFileSync(file));
  }
  return send(req, res, 200, TYPES['.html'], readFileSync(join(DIST, 'index.html')));
});
await new Promise((r) => server.listen(0, '127.0.0.1', r));
const ORIGIN = `http://127.0.0.1:${server.address().port}`;

// ---------------------------------------------------------------------------------------------- Chrome over CDP

const profile = mkdtempSync(join(tmpdir(), 'nfr-rec-002-'));
// a fixed port: chrome-headless-shell does not report the port with --remote-debugging-port=0 on this host
const DEBUG_PORT = Number(args.port ?? 9300 + Math.floor(Math.random() * 600));
const chrome = spawn(CHROME, ['--no-sandbox', '--disable-gpu', `--remote-debugging-port=${DEBUG_PORT}`, `--user-data-dir=${profile}`, 'about:blank'], { stdio: ['ignore', 'ignore', 'pipe'] });
const wsUrl = await new Promise((resolve, reject) => {
  let err = '';
  chrome.stderr.on('data', (d) => {
    err += d;
    const m = /DevTools listening on (ws:\/\/\S+)/.exec(err);
    if (m) resolve(m[1]);
  });
  chrome.on('exit', (c) => reject(new Error(`chrome exited ${c}: ${err}`)));
});

const ws = new WebSocket(wsUrl);
await new Promise((r) => ws.addEventListener('open', r, { once: true }));
let seq = 0;
const pending = new Map();
const listeners = [];
ws.addEventListener('message', (e) => {
  const m = JSON.parse(e.data);
  if (m.id && pending.has(m.id)) {
    const { resolve, reject } = pending.get(m.id);
    pending.delete(m.id);
    if (m.error) reject(new Error(JSON.stringify(m.error)));
    else resolve(m.result);
  } else if (m.method) listeners.forEach((l) => l(m));
});
ws.addEventListener('close', () => pending.forEach(({ reject }) => reject(new Error('DevTools connection closed'))));
const cdp = (method, params = {}, sessionId) =>
  new Promise((resolve, reject) => {
    const id = ++seq;
    const timer = setTimeout(() => pending.has(id) && (pending.delete(id), reject(new Error(`${method}: no answer in 90 s`))), 90_000);
    pending.set(id, { resolve: (v) => (clearTimeout(timer), resolve(v)), reject: (e) => (clearTimeout(timer), reject(e)) });
    ws.send(JSON.stringify({ id, method, params, ...(sessionId ? { sessionId } : {}) }));
  });

const READY = {
  list: `document.querySelector('main a[href^="/careers/jobs/"]')`,
  detail: `document.querySelector('main h1') && document.querySelector('script[type="application/ld+json"]')`,
};

/** One cold load; returns content time, LCP, transferred bytes and requests. */
async function load(path, kind, throttle) {
  const { targetId } = await cdp('Target.createTarget', { url: 'about:blank' });
  const { sessionId } = await cdp('Target.attachToTarget', { targetId, flatten: true });
  const s = (m, p) => cdp(m, p, sessionId);
  let bytes = 0;
  let requests = 0;
  const onEvent = (m) => {
    if (m.sessionId !== sessionId) return;
    if (m.method === 'Network.loadingFinished') bytes += m.params.encodedDataLength;
    if (m.method === 'Network.requestWillBeSent') requests++;
  };
  listeners.push(onEvent);
  await s('Page.enable');
  await s('Network.enable');
  await s('Network.setCacheDisabled', { cacheDisabled: true });
  if (throttle) {
    await s('Network.emulateNetworkConditions', { offline: false, latency: 150, downloadThroughput: (1.6 * 1024 * 1024) / 8, uploadThroughput: (750 * 1024) / 8 });
    await s('Emulation.setCPUThrottlingRate', { rate: 4 });
  }
  await s('Emulation.setDeviceMetricsOverride', { width: 412, height: 823, deviceScaleFactor: 2.625, mobile: true });
  await s('Page.addScriptToEvaluateOnNewDocument', {
    source: `window.__lcp = 0; new PerformanceObserver((l) => { for (const e of l.getEntries()) window.__lcp = e.startTime; }).observe({ type: 'largest-contentful-paint', buffered: true });
      const __t = setInterval(() => { if (${READY[kind]}) { window.__ready = performance.now(); clearInterval(__t); } }, 10);`,
  });
  await s('Page.navigate', { url: ORIGIN + path });
  const deadline = Date.now() + 60_000;
  let ready = null;
  while (Date.now() < deadline) {
    const r = await s('Runtime.evaluate', { expression: 'window.__ready ?? null', returnByValue: true });
    if (r.result.value != null) {
      ready = r.result.value;
      break;
    }
    await new Promise((r2) => setTimeout(r2, 100));
  }
  await new Promise((r) => setTimeout(r, 500)); // let LCP settle
  const lcp = (await s('Runtime.evaluate', { expression: 'window.__lcp', returnByValue: true })).result.value;
  listeners.splice(listeners.indexOf(onEvent), 1);
  return { ready, lcp, bytes, requests, sessionId, targetId, s };
}

const pct = (xs, p) => {
  const a = [...xs].sort((x, y) => x - y);
  return a[Math.min(a.length - 1, Math.ceil((p / 100) * a.length) - 1)];
};

// ---------------------------------------------------------------------------------------------- checks in the page

const A11Y = `(() => {
  const out = [];
  const name = (el) => (el.getAttribute('aria-label') || '').trim() || (el.getAttribute('aria-labelledby') || '').split(' ').map((id) => document.getElementById(id)?.textContent ?? '').join(' ').trim()
    || (el.id && document.querySelector('label[for="' + CSS.escape(el.id) + '"]')?.textContent.trim()) || el.closest('label')?.textContent.trim() || (el.getAttribute('title') || '').trim();
  const visible = (el) => { const r = el.getBoundingClientRect(); const cs = getComputedStyle(el); return r.width > 0 && r.height > 0 && cs.visibility !== 'hidden' && cs.display !== 'none'; };
  if (!document.documentElement.lang) out.push('html has no lang');
  if (!document.title.trim()) out.push('document has no title');
  const h1 = document.querySelectorAll('h1').length; if (h1 !== 1) out.push('h1 count ' + h1);
  if (!document.querySelector('main')) out.push('no main landmark');
  document.querySelectorAll('input:not([type=hidden]), select, textarea').forEach((el) => { if (!name(el)) out.push('control without label: ' + el.outerHTML.slice(0, 120)); });
  document.querySelectorAll('button, a[href], [role=button], [role=combobox]').forEach((el) => { if (visible(el) && !(el.textContent.trim() || name(el) || el.querySelector('img[alt]:not([alt=""])'))) out.push('no accessible name: ' + el.outerHTML.slice(0, 120)); });
  document.querySelectorAll('img').forEach((el) => { if (!el.hasAttribute('alt')) out.push('img without alt: ' + el.src); });
  const rgb = (c) => { const m = c.match(/[\\d.]+/g); return m ? m.map(Number) : null; };
  const lum = ([r, g, b]) => { const f = (v) => { v /= 255; return v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4; }; return 0.2126 * f(r) + 0.7152 * f(g) + 0.0722 * f(b); };
  const bg = (el) => { for (let e = el; e; e = e.parentElement) { const c = rgb(getComputedStyle(e).backgroundColor); if (c && (c.length < 4 || c[3] > 0.5)) return c; } return [255, 255, 255]; };
  let checked = 0; const low = new Set();
  document.querySelectorAll('body *').forEach((el) => {
    if (!visible(el) || ![...el.childNodes].some((n) => n.nodeType === 3 && n.textContent.trim())) return;
    const cs = getComputedStyle(el); const fg = rgb(cs.color); if (!fg) return;
    const a = (fg[3] ?? 1); const b = bg(el); const mix = fg.slice(0, 3).map((v, i) => v * a + b[i] * (1 - a));
    const L1 = lum(mix), L2 = lum(b.slice(0, 3)); const ratio = (Math.max(L1, L2) + 0.05) / (Math.min(L1, L2) + 0.05);
    const size = parseFloat(cs.fontSize); const bold = Number(cs.fontWeight) >= 700; const large = size >= 24 || (bold && size >= 18.66);
    checked++; if (ratio < (large ? 3 : 4.5)) low.add(ratio.toFixed(2) + ':1 "' + el.textContent.trim().slice(0, 40) + '"');
  });
  low.forEach((l) => out.push('contrast below AA ' + l));
  return { issues: out, textNodesChecked: checked };
})()`;

const REQUIRED_LD = ['title', 'description', 'datePosted', 'hiringOrganization', 'jobLocation'];
const RECOMMENDED_LD = ['validThrough', 'employmentType', 'baseSalary', 'identifier', 'directApply'];
const LD = `(() => [...document.querySelectorAll('script[type="application/ld+json"]')].map((s) => s.textContent))()`;

// ---------------------------------------------------------------------------------------------- run

const routes = [
  ['/careers', 'list'],
  [`/careers/jobs/${JOB}`, 'detail'],
];
const results = {};
for (const [path, kind] of routes) {
  const ready = [];
  const lcp = [];
  let last;
  for (let i = 0; i < RUNS; i++) {
    const r = await load(path, kind, true);
    console.error(`${path} run ${i + 1}: content ${Math.round(r.ready ?? -1)} ms, LCP ${Math.round(r.lcp)} ms`);
    if (r.ready == null) throw new Error(`${path}: content never appeared`);
    ready.push(r.ready);
    lcp.push(r.lcp);
    if (last) await cdp('Target.closeTarget', { targetId: last.targetId });
    last = r;
  }
  const a11y = (await last.s('Runtime.evaluate', { expression: A11Y, returnByValue: true })).result.value;
  const ld = (await last.s('Runtime.evaluate', { expression: LD, returnByValue: true })).result.value.map((t) => JSON.parse(t));
  const job = ld.find((x) => x['@type'] === 'JobPosting');
  const unthrottled = await load(path, kind, false);
  results[path] = {
    runs: RUNS,
    contentMs: { p50: Math.round(pct(ready, 50)), p95: Math.round(pct(ready, 95)), max: Math.round(Math.max(...ready)) },
    lcpMs: { p50: Math.round(pct(lcp, 50)), p95: Math.round(pct(lcp, 95)) },
    unthrottledContentMs: Math.round(unthrottled.ready),
    transferredKB: Math.round(last.bytes / 1024),
    requests: last.requests,
    a11y,
    jsonLd: kind === 'detail'
      ? { present: !!job, missingRequired: job ? REQUIRED_LD.filter((k) => job[k] == null) : REQUIRED_LD, missingRecommended: job ? RECOMMENDED_LD.filter((k) => job[k] == null) : RECOMMENDED_LD }
      : { present: ld.length > 0 },
  };
}
console.log(JSON.stringify({ chrome: CHROME.split('/').slice(-2).join('/'), profile: 'slow 4G (150 ms RTT, 1.6 Mbit/s down, 750 kbit/s up), CPU x4, 412x823 mobile, cold cache', results }, null, 2));

ws.close();
chrome.kill();
server.close();
rmSync(profile, { recursive: true, force: true });
