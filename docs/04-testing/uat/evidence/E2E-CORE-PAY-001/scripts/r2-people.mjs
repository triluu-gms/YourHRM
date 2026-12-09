import { open, step, shot, go, text, close, scan, pick, date, fill, fi, log, BASE } from './lib.mjs';
import fs from 'node:fs';
const RR = JSON.parse(fs.readFileSync('run2.json'));
const key = process.argv[2]; const R = RR[key]; const only = process.argv[3];
const sfx = RR.id.slice(-6);
const { page } = await open('admin');
const drawer = () => page.locator('.ant-drawer-open').last();
const pane = () => page.locator('.ant-tabs-tabpane-active');
const tab = async (t) => { await go(page, R.profileUrl + '?tab=' + t, 2500); return pane(); };
async function sub(id, name, fn) {
  if (only && !only.split(',').includes(id)) return;
  step(`R2-${id}${key}`, name + ' (' + R.empNo + ')');
  try { await fn(); } catch (e) { log('script-error', { msg: e.message.split('\n')[0].slice(0, 300) }); await shot(page, `R2-${id}${key}-script-error`); }
}
const S = (id) => `R2-${id}${key}`;
if (!R.profileUrl) {
  await go(page, '/people/employees'); await page.getByText(R.empNo).first().click(); await page.waitForTimeout(3000);
  R.profileUrl = page.url().replace(BASE, ''); fs.writeFileSync('run2.json', JSON.stringify(RR, null, 1));
}
await sub('13', 'open profile', async () => {
  await go(page, R.profileUrl, 3000); await scan(page); await shot(page, S('13'));
  console.log((await text(page)).replace(/\n+/g, ' | ').slice(0, 1500));
});
await sub('14', 'add permanent address', async () => {
  const p = await tab('addresses');
  await p.getByRole('button', { name: 'Thêm địa chỉ' }).click(); await page.waitForTimeout(800);
  const d = drawer();
  await pick(page, d, 'Loại', null, 'Thường trú');
  await date(page, d, 'Hiệu lực từ', R.hireDate);
  await pick(page, d, 'Tỉnh / thành phố', 'Hồ Chí Minh', 'Hồ Chí Minh');
  await pick(page, d, 'Phường / xã', 'Bến Thành', 'Bến Thành');
  await fill(d, 'Số nhà, đường', '45 Lê Lợi');
  await d.getByRole('button', { name: 'Lưu' }).click(); await page.waitForTimeout(2000); await scan(page);
  await shot(page, S('14'));
  console.log((await pane().innerText()).replace(/\n+/g, ' | ').slice(0, 500));
});
await sub('15', 'sign contract', async () => {
  const p = await tab('contracts');
  console.log('CONTRACTS', (await p.innerText()).replace(/\n+/g, ' | ').slice(0, 600));
  await p.locator('tr').filter({ hasText: 'Nháp' }).locator('a').first().click();
  await page.waitForTimeout(2500); await scan(page);
  await page.getByRole('button', { name: 'Ghi nhận đã ký' }).first().click(); await page.waitForTimeout(1000);
  const d = drawer();
  await date(page, d, 'Ngày ký', R.hireDate);
  await d.locator('input[type=file]').setInputFiles('signed-contract.pdf'); await page.waitForTimeout(1500);
  await shot(page, S('15') + '-form');
  await d.getByRole('button', { name: /Lưu|Ghi nhận|Xác nhận/ }).last().click(); await page.waitForTimeout(3000); await scan(page);
  await shot(page, S('15'));
  console.log((await text(page)).replace(/\n+/g, ' | ').slice(300, 1500));
});
await sub('16', 'view agreed salary', async () => {
  const p = await tab('compensation');
  await pick(page, p, 'Mục đích', null, '').catch(async () => fill(p, 'Mục đích', 'Kiểm thử E2E'));
  await p.getByRole('button', { name: 'Xem lương' }).click(); await page.waitForTimeout(2500); await scan(page);
  await shot(page, S('16'));
  console.log((await pane().innerText()).replace(/\n+/g, ' | ').slice(0, 1500));
});
await sub('18a', 'add family member (child) + evidence', async () => {
  const p = await tab('familyMembers');
  await p.getByRole('button', { name: 'Thêm thành viên' }).click(); await page.waitForTimeout(800);
  const d = drawer();
  await pick(page, d, 'Quan hệ', null, 'Con');
  await fill(d, 'Họ và tên', 'Phạm Gia Hân E2E');
  await date(page, d, 'Ngày sinh', '10/05/2020');
  await fill(d, 'Số định danh', '079320' + sfx);
  await d.getByRole('button', { name: 'Lưu' }).click(); await page.waitForTimeout(2000); await scan(page);
  await shot(page, S('18a'));
  const fc = page.waitForEvent('filechooser');
  await page.getByRole('button', { name: 'Tải hồ sơ chứng minh' }).first().click();
  await (await fc).setFiles('signed-contract.pdf'); await page.waitForTimeout(3000); await scan(page);
  await shot(page, S('18a') + '-evidence');
  console.log((await pane().innerText()).replace(/\n+/g, ' | ').slice(0, 600));
});
await sub('18b', 'register dependant from 11/2026', async () => {
  const p = await tab('dependants');
  await p.getByRole('button', { name: 'Đăng ký người phụ thuộc' }).click(); await page.waitForTimeout(1000);
  const d = drawer();
  console.log('DRAWER', (await d.innerText()).replace(/\n+/g, ' | ').slice(0, 900));
  await pick(page, d, 'Thành viên gia đình', null, 'Phạm Gia Hân');
  await pick(page, d, 'Lý do', null, 'Con dưới 18');
  for (const [l, v] of [['Giảm trừ từ tháng', '11/2026'], ['Giảm trừ đến tháng', '05/2038']]) { const i = fi(d, l).locator('input').first(); await i.click(); await i.fill(v); await page.keyboard.press('Enter'); }
  await page.waitForTimeout(800);
  const cb = fi(d, 'Hồ sơ chứng minh').locator('input[type=checkbox], .ant-select');
  if (await cb.count()) { await cb.first().click(); await page.waitForTimeout(500); const o = page.locator('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option'); if (await o.count()) await o.first().click(); }
  await d.getByRole('button', { name: 'Kiểm tra điều kiện' }).click(); await page.waitForTimeout(1500);
  await shot(page, S('18b') + '-form');
  console.log('CHECK', (await d.innerText()).replace(/\n+/g, ' | ').slice(0, 1200));
  await d.getByRole('button', { name: 'Lưu' }).click(); await page.waitForTimeout(2500); await scan(page);
  await shot(page, S('18b'));
  console.log((await pane().innerText()).replace(/\n+/g, ' | ').slice(0, 700));
});
await sub('17a', 'add bank account from hire date', async () => {
  const p = await tab('bankAccounts');
  await p.getByRole('button', { name: 'Thêm tài khoản' }).click(); await page.waitForTimeout(800);
  const d = drawer();
  await pick(page, d, 'Ngân hàng', 'Vietcombank', 'Vietcombank').catch(async () => pick(page, d, 'Ngân hàng', 'VCB', 'VCB'));
  await fill(d, 'Số tài khoản', '0072' + sfx + '11');
  await fill(d, 'Chủ tài khoản', 'PHAM KIEM THU A' + sfx);
  await date(page, d, 'Hiệu lực từ', R.hireDate);
  await shot(page, S('17a') + '-form');
  await d.getByRole('button', { name: 'Lưu' }).click(); await page.waitForTimeout(2500); await scan(page);
  await shot(page, S('17a'));
  console.log((await pane().innerText()).replace(/\n+/g, ' | ').slice(0, 600));
});
await close();
