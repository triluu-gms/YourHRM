import { open, step, shot, go, text, close, scan, pick, log } from './lib.mjs';
import fs from 'node:fs';
const R = JSON.parse(fs.readFileSync('run2.json'));
const only = process.argv[2];
const { page } = await open('admin');
async function sub(id, name, fn) {
  if (only && !only.split(',').includes(id)) return;
  step('R2-' + id.replace('E2E-',''), name);
  try { await fn(); } catch (e) { log('script-error', { msg: e.message.split('\n')[0].slice(0, 300) }); await shot(page, id + '-script-error'); }
}
async function selectRun() {
  const s = page.locator('main .ant-select').first();
  await s.click(); await page.waitForTimeout(800);
  await page.locator('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option').filter({ hasText: 'SGN_MONTHLY-202611' }).first().click();
  await page.waitForTimeout(2500);
}
const dlg = () => page.locator('.ant-modal-wrap:visible, .ant-drawer-open, .ant-popover:visible').last();
await sub('E2E-35', 'issue payslips', async () => {
  await go(page, '/payroll/payslips'); await selectRun();
  await page.getByRole('button', { name: 'Phát hành phiếu lương' }).click(); await page.waitForTimeout(1500);
  console.log('DLG', (await dlg().innerText()).replace(/\n+/g, ' | ').slice(0, 800)); await shot(page, 'R2-35-dialog');
  await dlg().getByRole('button', { name: /OK|Xác nhận|Phát hành/ }).last().click(); await page.waitForTimeout(3000); await scan(page);
  await page.getByRole('button', { name: 'Công bố phiếu đến hạn ngay' }).click().catch(() => {}); await page.waitForTimeout(1500);
  const c = dlg(); if (await c.count()) await c.getByRole('button', { name: /OK|Xác nhận|Công bố/ }).last().click().catch(() => {});
  await page.waitForTimeout(2500); await scan(page);
  await shot(page, 'R2-35');
  const t = await text(page); const i = t.indexOf('NV00020');
  console.log(t.replace(/\n+/g, ' | ').slice(800, 1500)); console.log('EMP', i >= 0 ? t.slice(i, i + 300).replace(/\s+/g, ' ') : 'none');
});
await sub('E2E-36', 'payslip content (admin)', async () => {
  await go(page, '/payroll/payslips'); await selectRun();
  const row = page.locator('tr').filter({ hasText: 'NV00020' }).first();
  console.log('ROW BTNS', (await row.getByRole('button').allInnerTexts()).join('/'), (await row.locator('a').allInnerTexts()).join('/'));
  await row.getByRole('button').first().click().catch(async () => row.locator('a').first().click()); await page.waitForTimeout(3000); await scan(page);
  await shot(page, 'R2-36');
  console.log((await dlg().innerText().catch(() => text(page))).replace(/\n+/g, ' | ').slice(0, 2500));
});
await sub('E2E-37', 'bank file', async () => {
  await go(page, '/payroll/bank-files'); await selectRun();
  console.log('BTNS', (await page.locator('main').getByRole('button').allInnerTexts()).join(' / '));
  await page.getByRole('button', { name: /Tạo file|Tạo lại|Tạo/ }).first().click(); await page.waitForTimeout(1500);
  const d = dlg(); console.log('DLG', (await d.innerText()).replace(/\n+/g, ' | ').slice(0, 800));
  await pick(page, d, 'Mẫu', null, 'VCB').catch(e => log('note', { msg: 'template ' + e.message.slice(0, 60) }));
  await pick(page, d, 'Tài khoản chi', null, 'Vietcombank').catch(async () => pick(page, d, 'Tài khoản chi', null, '').catch(e => log('note', { msg: 'payer ' + e.message.slice(0, 60) })));
  await shot(page, 'R2-37-dialog');
  await d.getByRole('button', { name: /Tạo|Lưu|OK/ }).last().click(); await page.waitForTimeout(3500); await scan(page);
  await shot(page, 'R2-37');
  console.log((await text(page)).replace(/\n+/g, ' | ').slice(800, 2200));
});
await sub('E2E-38', 'GL journal', async () => {
  await go(page, '/payroll/gl-journals'); await selectRun();
  console.log('BTNS', (await page.locator('main').getByRole('button').allInnerTexts()).join(' / '));
  await page.getByRole('button', { name: /Tạo bút toán|Tạo lại|Tạo/ }).first().click(); await page.waitForTimeout(1500);
  const d = dlg(); console.log('DLG', (await d.innerText()).replace(/\n+/g, ' | ').slice(0, 800));
  await shot(page, 'R2-38-dialog');
  await d.getByRole('button', { name: /Tạo|Lưu|OK|Xác nhận/ }).last().click(); await page.waitForTimeout(3500); await scan(page);
  await shot(page, 'R2-38');
  console.log((await text(page)).replace(/\n+/g, ' | ').slice(800, 2200));
});
await close();
