import { chromium } from 'playwright';
import fs from 'node:fs';
export const BASE = 'http://localhost:8081';
export const EV = process.env.EV ?? '/home/luunt/code/YourHRM/docs/04-testing/uat/evidence/E2E-CORE-PAY-001/r2';
export const CREDS = { admin: 'admin_dev', 'hr.admin': 'Hr@12345', 'hr.viewer': 'Hr@12345', 'manager.it': 'Mgr@12345', 'manager.sales': 'Mgr@12345', employee: 'employee_dev', employee2: 'Emp@12345' };
let browser;
export const state = { step: 'init', role: '' };
const LOG = `${EV}/raw-events.jsonl`;
export function log(type, data) {
  const rec = { ts: new Date().toISOString(), step: state.step, role: state.role, type, ...data };
  fs.appendFileSync(LOG, JSON.stringify(rec) + '\n');
  if (type !== 'info') console.log('  [' + type + ']', JSON.stringify(data).slice(0, 400));
}
export function step(id, desc) { state.step = id; console.log(`== ${id} ${desc ?? ''}`); log('info', { msg: `step ${id} ${desc ?? ''}` }); }
export async function open(role, { lang } = {}) {
  browser ??= await chromium.launch();
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 }, acceptDownloads: true });
  const page = await ctx.newPage();
  state.role = role;
  page.on('console', (m) => { if (m.type() === 'error' || m.type() === 'warning' && /i18n|missingKey/i.test(m.text())) log('console', { level: m.type(), text: m.text().slice(0, 600), url: page.url() }); });
  page.on('pageerror', (e) => log('pageerror', { text: String(e).slice(0, 600), url: page.url() }));
  page.on('response', async (r) => {
    if (r.status() >= 400) {
      let body = ''; try { body = (await r.text()).slice(0, 500); } catch {}
      log('http', { status: r.status(), method: r.request().method(), url: r.url(), body, page: page.url() });
    }
  });
  page.on('requestfailed', (r) => { if (!/favicon|notifications\/stream/.test(r.url())) log('reqfailed', { url: r.url(), err: r.failure()?.errorText }); });
  if (role) await login(page, role);
  return { ctx, page };
}
export async function login(page, role) {
  await page.goto(BASE + '/login');
  await page.getByLabel('Tên đăng nhập').fill(role);
  await page.getByLabel('Mật khẩu').fill(CREDS[role]);
  await page.getByRole('button', { name: 'Đăng nhập' }).click();
  await page.waitForURL((u) => !u.pathname.startsWith('/login'), { timeout: 20000 }).catch(() => {});
  await page.waitForTimeout(1500);
}
export async function shot(page, name, full = true) {
  const p = `${EV}/${name}.png`; await page.screenshot({ path: p, fullPage: full }); return p;
}
export async function go(page, path, wait = 2500) {
  await page.goto(BASE + path); await page.waitForLoadState('networkidle').catch(() => {}); await page.waitForTimeout(wait);
  return scan(page);
}
/** Look for visible error-ish things on screen. */
export async function scan(page) {
  const out = await page.evaluate(() => {
    const txt = document.body.innerText;
    const keys = [...new Set((txt.match(/\b[a-z][a-zA-Z0-9]+(\.[a-zA-Z0-9_]+){2,}\b/g) || []).filter(s => !/^(www|http|vn\.|e\.g)/.test(s) && !/yourhrm\.local/.test(s) && !/\.(com|vn|png|pdf|csv|xml|json)$/.test(s)))];
    const alerts = [...document.querySelectorAll('.ant-alert-error, .ant-message-error, .ant-notification-notice-error, .ant-result-error, .ant-result-500, .ant-result-403, .ant-result-404, .ant-form-item-explain-error')].map(e => e.innerText.trim()).filter(Boolean);
    return { keys, alerts, len: txt.length };
  });
  if (out.keys.length) log('i18n', { keys: out.keys.slice(0, 30), url: page.url() });
  if (out.alerts.length) log('ui-error', { alerts: out.alerts.slice(0, 10), url: page.url() });
  if (out.len < 50) log('blank', { url: page.url(), len: out.len });
  return out;
}
export async function text(page) { return page.evaluate(() => document.body.innerText); }
export async function close() { await browser?.close(); browser = undefined; }
/** Form item container by its label text (exact start). */
export function item(scope, label) {
  return scope.locator('.ant-form-item').filter({ has: scope.page ? scope.locator('.ant-form-item-label label', { hasText: label }) : undefined }).first();
}
export function fi(scope, label, { exact = true } = {}) {
  const pg = typeof scope.page === 'function' ? scope.page() : scope;
  const esc = label.replace(/[()]/g, '\\$&');
  const re = exact ? new RegExp('^\\s*' + esc + '\\s*(\\(optional\\))?\\s*$') : new RegExp('^\\s*' + esc);
  return scope.locator('.ant-form-item').filter({ visible: true }).filter({ has: pg.locator('.ant-form-item-label label').filter({ hasText: re }) }).first();
}
export async function pick(page, scope, label, search, optText) {
  const it = fi(scope, label);
  await it.locator('.ant-select').first().click();
  if (search) await page.keyboard.type(search, { delay: 30 });
  await page.waitForTimeout(1200);
  const opt = page.locator('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option').filter({ hasText: optText ?? search ?? '' }).first();
  await opt.click({ timeout: 8000 });
  await page.waitForTimeout(300);
}
export async function date(page, scope, label, value) {
  const inp = fi(scope, label).locator('input').first();
  await inp.click(); await inp.fill(value); await page.keyboard.press('Enter'); await page.waitForTimeout(200);
}
export async function fill(scope, label, value) {
  await fi(scope, label).locator('input, textarea').first().fill(String(value));
}
