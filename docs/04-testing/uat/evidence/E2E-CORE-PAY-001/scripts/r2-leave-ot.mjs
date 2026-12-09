import { open, step, shot, go, text, close, scan, pick, date, fill, fi, log, BASE } from './lib.mjs';
import fs from 'node:fs';
const RR = JSON.parse(fs.readFileSync('run2.json'));
const only = process.argv[2];
const EMP = 'NV00020';
const { page } = await open('admin');
async function sub(id, name, fn) {
  if (only && !only.split(',').includes(id)) return;
  step(id, name);
  try { await fn(); } catch (e) { log('script-error', { msg: e.message.split('\n')[0].slice(0, 300) }); await shot(page, id + '-script-error'); }
}
const drawer = () => page.locator('.ant-drawer-open').last();
const dlg = () => page.locator('.ant-modal-wrap:visible, .ant-drawer-open, .ant-popover:visible').last();
await sub('R2-40a', 'create annual leave 08/12/2026 for A', async () => {
  await go(page, '/attendance/leave-requests');
  await page.getByRole('button', { name: 'Tạo đơn nghỉ' }).click(); await page.waitForTimeout(1000);
  const d = drawer();
  await pick(page, d, 'Nhân viên', EMP, EMP);
  await pick(page, d, 'Loại nghỉ', null, process.env.LT ?? 'năm');
  await date(page, d, 'Từ ngày', '08/12/2026'); await date(page, d, 'Đến ngày', '08/12/2026');
  const reason = fi(d, 'Lý do'); if (await reason.count()) await reason.locator('textarea, input').first().fill('Việc cá nhân (E2E R2)');
  await d.getByRole('button', { name: 'Xem trước' }).click(); await page.waitForTimeout(2500); await scan(page);
  await shot(page, 'R2-40a-preview');
  console.log('PREVIEW', (await drawer().innerText()).replace(/\n+/g, ' | ').slice(0, 1000));
  await drawer().getByRole('button', { name: /Gửi|Lưu|Tạo|Xác nhận/ }).last().click(); await page.waitForTimeout(2500); await scan(page);
  await shot(page, 'R2-40a');
});
await sub('R2-40c', 'leave list shows employee label (006)', async () => {
  await go(page, '/attendance/leave-requests', 3000); await scan(page);
  await shot(page, 'R2-40c-leave-list');
  for (const r of (await page.locator('tbody tr').all()).slice(0, 6)) console.log('ROW', (await r.innerText()).replace(/\s+/g, ' ').slice(0, 250));
  const row = page.locator('tbody tr').filter({ hasText: EMP }).first();
  if (await row.count()) { await row.locator('a').first().click(); await page.waitForTimeout(2500); await scan(page); await shot(page, 'R2-40c-leave-detail'); console.log('DETAIL', (await text(page)).replace(/\s+/g, ' ').slice(400, 1500)); }
});
await sub('R2-41a', 'create OT 09/12/2026 17:30-19:30 for A (no consent)', async () => {
  await go(page, '/attendance/overtime-requests');
  await page.getByRole('button', { name: /Đăng ký làm thêm giờ/ }).first().click(); await page.waitForTimeout(1200);
  const d = drawer();
  console.log('FORM', (await d.innerText()).replace(/\n+/g, ' | ').slice(0, 800));
  await pick(page, d, 'Nhân viên', EMP, EMP);
  await page.keyboard.press('Escape').catch(() => {});
  await date(page, d, 'Ngày làm thêm', '09/12/2026');
  for (const [l, v] of [['Giờ bắt đầu', '17:30'], ['Giờ kết thúc', '19:30']]) { const i = fi(d, l).locator('input').first(); await i.click(); await i.fill(v); await page.keyboard.press('Enter'); await page.waitForTimeout(300); }
  await fill(d, 'Lý do', 'Chốt số liệu kinh doanh cuối năm (E2E R2)');
  await shot(page, 'R2-41a-form');
  await d.getByRole('button', { name: /Lưu|Tạo|Đăng ký/ }).last().click(); await page.waitForTimeout(2500); await scan(page);
  await shot(page, 'R2-41a');
  console.log((await text(page)).replace(/\s+/g, ' ').slice(600, 1600));
});
await sub('R2-41b', 'OT detail: record consent (014)', async () => {
  await go(page, '/attendance/overtime-requests', 2500);
  await page.locator('main .ant-select').first().click(); await page.keyboard.type(EMP, { delay: 40 }); await page.waitForTimeout(1500);
  await page.locator('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option').first().click(); await page.waitForTimeout(2500);
  await shot(page, 'R2-41b-list');
  for (const r of await page.locator('tbody tr').all()) console.log('OTROW', (await r.innerText()).replace(/\s+/g, ' ').slice(0, 200));
  const row = page.locator('tbody tr').filter({ hasText: '09/12/2026' }).first();
  console.log('ROW', (await row.innerText()).replace(/\s+/g, ' '));
  await row.getByText('Xem', { exact: true }).first().click().catch(async () => row.locator('a').first().click()); await page.waitForTimeout(2500);
  RR.otUrl = page.url().replace(BASE, ''); fs.writeFileSync('run2.json', JSON.stringify(RR, null, 1));
  console.log('BTNS', (await page.locator('main').getByRole('button').allInnerTexts()).join(' / '));
  await page.getByRole('button', { name: /Ghi nhận đồng ý/ }).click(); await page.waitForTimeout(1200);
  const c = dlg(); console.log('CONSENT DLG', (await c.innerText()).replace(/\n+/g, ' | ').slice(0, 800));
  await shot(page, 'R2-41b-consent');
  const opt = c.getByRole('radio', { name: 'Văn bản có chữ ký' }); if (await opt.count()) { await opt.first().check({ force: true }); await shot(page, 'R2-41b-consent-filled'); } else { await c.locator('.ant-select').first().click().catch(() => {}); await page.locator('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option').filter({ hasText: 'Văn bản' }).first().click().catch(() => {}); }
  await c.locator('.ant-modal-footer button, .ant-drawer-footer button').filter({ hasText: /Ghi nhận|Xác nhận|OK/ }).last().click(); await page.waitForTimeout(2500); await scan(page);
  await page.getByRole('button', { name: /Gửi duyệt/ }).click().catch(() => {}); await page.waitForTimeout(1500);
  const c2 = dlg(); if (await c2.count()) await c2.getByRole('button', { name: /Xác nhận|OK|Gửi/ }).last().click().catch(() => {});
  await page.waitForTimeout(2500); await scan(page);
  await shot(page, 'R2-41b');
  console.log('DETAIL', (await text(page)).replace(/\s+/g, ' ').slice(400, 2000));
});
await close();
