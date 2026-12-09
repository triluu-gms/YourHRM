import { chromium } from 'playwright';
import { open, step, shot, go, text, close, scan, log, BASE, EV } from './lib.mjs';
const only = process.argv[2];
async function sub(id, name, fn) { if (only && !only.split(',').includes(id)) return; step(id, name); try { await fn(); } catch (e) { log('script-error', { msg: e.message.split('\n')[0].slice(0, 300) }); } }
await sub('R2-45-001', 'fresh visit without cookies', async () => {
  const b = await chromium.launch(); const p = await (await b.newContext({ viewport: { width: 1440, height: 900 } })).newPage();
  await p.goto(BASE + '/'); await p.waitForTimeout(3000);
  console.log('URL', p.url(), '|', (await p.locator('body').innerText()).replace(/\s+/g, ' ').slice(0, 300));
  await p.screenshot({ path: EV + '/R2-45-001-fresh.png', fullPage: true }); await b.close();
});
await sub('R2-46-018', 'ESS my payslips (employee An)', async () => {
  const { page } = await open('employee');
  await go(page, '/payroll/me/payslips', 3000); await scan(page); await shot(page, 'R2-46-018');
  console.log('HDR', (await page.locator('main thead').first().innerText().catch(() => '')).replace(/\s+/g, ' | '));
  for (const r of await page.locator('main tbody tr').all()) console.log('ROW', (await r.innerText()).replace(/\s+/g, ' ').slice(0, 250));
});
await sub('R2-47-017', 'language persistence', async () => {
  const { page } = await open('admin');
  await go(page, '/payroll/runs');
  await page.getByText('VI', { exact: true }).first().click(); await page.waitForTimeout(600); await page.locator('.ant-dropdown:not(.ant-dropdown-hidden)').getByText('English').click(); await page.waitForTimeout(2500);
  console.log('AFTER SWITCH', (await text(page)).slice(0, 150).replace(/\n+/g, ' | '));
  await page.reload(); await page.waitForTimeout(3000);
  console.log('AFTER RELOAD', (await text(page)).slice(0, 150).replace(/\n+/g, ' | '));
  await shot(page, 'R2-47-017-after-reload', false);
  await go(page, '/people/employees'); console.log('AFTER NAV', (await text(page)).slice(0, 150).replace(/\n+/g, ' | '));
  // switch back to VI if needed
  const en = page.getByText('EN', { exact: true }).first(); if (await en.count()) { await en.click(); await page.waitForTimeout(600); await page.locator('.ant-dropdown:not(.ant-dropdown-hidden)').getByText(/Tiếng Việt|Vietnamese/).click().catch(() => {}); }
});
await sub('R2-48-016', 'legal values page', async () => {
  const { page } = await open('admin');
  await go(page, '/payroll/legal-values', 3000); await scan(page); await shot(page, 'R2-48-016');
  console.log((await page.locator('main').innerText()).replace(/\s+/g, ' ').slice(0, 1200));
});
await sub('R2-49-007', 'periods list filter', async () => {
  const { page } = await open('admin');
  await go(page, '/attendance/periods', 3000); await shot(page, 'R2-49-007');
  const f = page.locator('main').locator('input, .ant-select');
  console.log('FILTERS', (await page.locator('main .ant-space, main form').first().innerText().catch(() => '')).replace(/\s+/g, ' | '));
  for (const i of await page.locator('main input').all()) console.log('INPUT', await i.getAttribute('placeholder'), await i.getAttribute('aria-label'), await i.getAttribute('type'));
});
await close();
