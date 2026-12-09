import { open, step, shot, go, text, close, scan, pick, date, fill, fi, log } from './lib.mjs';
import fs from 'node:fs';
const R = JSON.parse(fs.readFileSync('run.json'));
const only = process.argv[2];
const { page } = await open('admin');
async function sub(id, name, fn) {
  if (only && !only.split(',').includes(id)) return;
  step(id, name);
  try { await fn(); } catch (e) { log('script-error', { msg: e.message.split('\n')[0].slice(0, 300) }); await shot(page, id + '-script-error'); }
}
const drawer = () => page.locator('.ant-drawer-open').last();
async function openTs() {
  await go(page, '/attendance/employee-timesheet');
  await page.locator('main .ant-select').first().click(); await page.keyboard.type(R.empNo, { delay: 40 }); await page.waitForTimeout(1500);
  await page.locator('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option').first().click(); await page.waitForTimeout(2500);
}
async function setTime(scope, label, v) { const i = fi(scope, label).locator('input').first(); await i.click(); await i.fill(v); await page.keyboard.press('Enter'); await page.waitForTimeout(200); }
await sub('E2E-21b', 'HR adjusts in/out for 01-03/12 (no device punches for new hire)', async () => {
  for (const d of ['01/12/2026', '02/12/2026', '03/12/2026']) {
    await openTs();
    await page.getByRole('button', { name: new RegExp(d) }).first().click(); await page.waitForTimeout(1500);
    await drawer().getByRole('button', { name: /Điều chỉnh$/ }).click(); await page.waitForTimeout(1000);
    const dr = drawer();
    await setTime(dr, 'Giờ vào', '08:00'); await setTime(dr, 'Giờ ra', '17:05');
    await fill(dr, 'Lý do', 'Nhân viên mới chưa đăng ký máy chấm công (E2E)');
    if (d === '01/12/2026') await shot(page, 'E2E-21b-form');
    await dr.getByRole('button', { name: /Lưu|Áp dụng|Điều chỉnh/ }).last().click(); await page.waitForTimeout(2500); await scan(page);
  }
  await openTs(); await shot(page, 'E2E-21b');
  console.log((await text(page)).split('Tổng:')[1]?.replace(/\n+/g, ' | ').slice(0, 1200));
});
await sub('E2E-22a', 'create unpaid leave 04/12', async () => {
  await go(page, '/attendance/leave-requests');
  await page.getByRole('button', { name: 'Tạo đơn nghỉ' }).click(); await page.waitForTimeout(1000);
  const d = drawer();
  await pick(page, d, 'Nhân viên', R.empNo, R.empNo);
  await pick(page, d, 'Loại nghỉ', null, 'không lương').catch(async () => { log('note', { msg: 'no unpaid type; using annual' }); await pick(page, d, 'Loại nghỉ', null, 'ANNUAL'); });
  await date(page, d, 'Từ ngày', '04/12/2026'); await date(page, d, 'Đến ngày', '04/12/2026');
  await page.waitForTimeout(1000);
  console.log((await d.innerText()).replace(/\n+/g, ' | ').slice(0, 1200));
  const reason = fi(d, 'Lý do'); if (await reason.count()) await reason.locator('textarea, input').first().fill('Việc gia đình (E2E)');
  await shot(page, 'E2E-22a-form');
  await d.getByRole('button', { name: 'Xem trước' }).click(); await page.waitForTimeout(2500); await scan(page);
  await shot(page, 'E2E-22a-preview');
  console.log('PREVIEW', (await drawer().innerText()).replace(/\n+/g, ' | ').slice(0, 1500));
  console.log('BTNS', (await drawer().getByRole('button').allInnerTexts()).join('/'));
  await drawer().getByRole('button', { name: /Gửi|Lưu|Tạo|Xác nhận/ }).last().click(); await page.waitForTimeout(2500); await scan(page);
  await shot(page, 'E2E-22a');
  console.log((await text(page)).replace(/\n+/g, ' | ').slice(700, 1600));
});
await sub('E2E-23b', 'OT: record paper consent + submit', async () => {
  await go(page, R.otUrl);
  await page.getByRole('button', { name: 'Ghi nhận đồng ý' }).click(); await page.waitForTimeout(1200);
  const m = page.locator('.ant-drawer-open, .ant-modal-wrap:visible, .ant-popover:visible').last();
  console.log('CONSENT DLG', (await m.innerText().catch(() => '')).replace(/\n+/g, ' | ').slice(0, 800));
  await shot(page, 'E2E-23b-consent');
  await m.getByRole('button', { name: /Lưu|Xác nhận|OK|Ghi nhận/ }).last().click(); await page.waitForTimeout(2000); await scan(page);
  await page.getByRole('button', { name: 'Gửi duyệt' }).click(); await page.waitForTimeout(1200);
  const c = page.locator('.ant-modal-wrap:visible, .ant-popover:visible').last();
  if (await c.count()) await c.getByRole('button', { name: /OK|Xác nhận|Gửi|Đồng ý/ }).last().click().catch(() => {});
  await page.waitForTimeout(2500); await scan(page);
  await shot(page, 'E2E-23b');
  console.log((await text(page)).replace(/\n+/g, ' | ').slice(500, 1300));
});
await sub('E2E-23a-unused', 'create OT 02/12 17:30-19:30', async () => {
  await go(page, '/attendance/overtime-requests');
  await page.getByRole('button', { name: 'Đăng ký làm thêm giờ' }).click(); await page.waitForTimeout(1000);
  const d = drawer();
  await pick(page, d, 'Nhân viên', R.empNo, R.empNo);
  await date(page, d, 'Ngày làm thêm', '02/12/2026');
  await setTime(d, 'Giờ bắt đầu', '17:30'); await setTime(d, 'Giờ kết thúc', '19:30');
  await fill(d, 'Lý do', 'Kiểm thử phát hành (E2E)');
  await page.waitForTimeout(800);
  console.log((await d.innerText()).replace(/\n+/g, ' | ').slice(0, 1500));
  await shot(page, 'E2E-23a-form');
  await d.getByRole('button', { name: /Lưu|Tạo|Gửi/ }).last().click(); await page.waitForTimeout(2500); await scan(page);
  await shot(page, 'E2E-23a');
  console.log((await text(page)).replace(/\n+/g, ' | ').slice(600, 2000));
});
await close();
