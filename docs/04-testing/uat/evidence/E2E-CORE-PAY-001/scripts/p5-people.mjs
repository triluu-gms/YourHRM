import { open, step, shot, go, text, close, scan, pick, date, fill, fi, log } from './lib.mjs';
import fs from 'node:fs';
const R = JSON.parse(fs.readFileSync('run.json'));
const sfx = R.id.slice(-6);
const only = process.argv[2];
const { page } = await open('admin');
const drawer = () => page.locator('.ant-drawer-open').last();
const tab = async (t) => { await go(page, R.profileUrl + '?tab=' + t, 2500); return page.locator('.ant-tabs-tabpane-active'); };
async function sub(id, name, fn) {
  if (only && !only.split(',').includes(id)) return;
  step(id, name);
  try { await fn(); } catch (e) { log('script-error', { msg: e.message.split('\n')[0].slice(0, 300) }); await shot(page, id + '-script-error'); }
}
await sub('E2E-14', 'add permanent address', async () => {
  const p = await tab('addresses');
  await p.getByRole('button', { name: 'Thêm địa chỉ' }).click(); await page.waitForTimeout(800);
  const d = drawer();
  await pick(page, d, 'Loại', null, 'Thường trú');
  await date(page, d, 'Hiệu lực từ', '01/12/2026');
  await pick(page, d, 'Tỉnh / thành phố', 'Hà Nội', 'Hà Nội');
  await pick(page, d, 'Phường / xã', 'Hoàn Kiếm', 'Hoàn Kiếm');
  await fill(d, 'Số nhà, đường', '12 Tràng Tiền');
  await shot(page, 'E2E-14-form');
  await d.getByRole('button', { name: 'Lưu' }).click(); await page.waitForTimeout(2000); await scan(page);
  await shot(page, 'E2E-14');
  console.log((await page.locator('.ant-tabs-tabpane-active').innerText()).replace(/\n+/g, ' | ').slice(0, 500));
});
await sub('E2E-15', 'sign contract', async () => {
  const p = await tab('contracts');
  await p.getByText('006/2026/HĐLĐ-HQ').first().click().catch(async () => p.locator('tr').filter({ hasText: 'Nháp' }).locator('a').first().click());
  await page.waitForTimeout(2500); await scan(page);
  await shot(page, 'E2E-15-detail');
  console.log('BUTTONS', (await page.getByRole('button').allInnerTexts()).join(' / '));
  await page.getByRole('button', { name: 'Ghi nhận đã ký' }).first().click(); await page.waitForTimeout(1000);
  const d = drawer();
  console.log((await d.innerText()).replace(/\n+/g, ' | ').slice(0, 500));
  await date(page, d, 'Ngày ký', '01/12/2026');
  await d.locator('input[type=file]').setInputFiles('signed-contract.pdf'); await page.waitForTimeout(1500);
  await shot(page, 'E2E-15-sign-form');
  console.log('SIGNBTNS', (await d.getByRole('button').allInnerTexts()).join('/')); await d.getByRole('button', { name: /Lưu|Ghi nhận|Xác nhận/ }).last().click(); await page.waitForTimeout(3000); await scan(page);
  await shot(page, 'E2E-15');
  console.log((await text(page)).replace(/\n+/g, ' | ').slice(300, 1500));
});
await sub('E2E-16', 'view agreed salary', async () => {
  const p = await tab('compensation');
  await pick(page, p, 'Mục đích', null, '').catch(async () => fill(p, 'Mục đích', 'Kiểm thử E2E'));
  await p.getByRole('button', { name: 'Xem lương' }).click(); await page.waitForTimeout(2500); await scan(page);
  await shot(page, 'E2E-16');
  console.log((await page.locator('.ant-tabs-tabpane-active').innerText()).replace(/\n+/g, ' | ').slice(0, 1500));
});
await sub('E2E-18a', 'add family member (child)', async () => {
  const p = await tab('familyMembers');
  await p.getByRole('button', { name: 'Thêm thành viên' }).click(); await page.waitForTimeout(800);
  const d = drawer();
  await pick(page, d, 'Quan hệ', null, 'Con');
  await fill(d, 'Họ và tên', 'Lê Gia Bảo E2E');
  await date(page, d, 'Ngày sinh', '10/05/2020');
  await fill(d, 'Số định danh', '001220' + sfx);
  await shot(page, 'E2E-18a-form');
  await d.getByRole('button', { name: 'Lưu' }).click(); await page.waitForTimeout(2000); await scan(page);
  await shot(page, 'E2E-18a');
  console.log((await page.locator('.ant-tabs-tabpane-active').innerText()).replace(/\n+/g, ' | ').slice(0, 600));
});
await sub('E2E-18b', 'register dependant', async () => {
  const p = await tab('dependants');
  await p.getByRole('button', { name: 'Đăng ký người phụ thuộc' }).click(); await page.waitForTimeout(1000);
  const d = drawer();
  console.log((await d.innerText()).replace(/\n+/g, ' | ').slice(0, 800));
  await pick(page, d, 'Thành viên gia đình', null, 'Lê Gia Bảo');
  await pick(page, d, 'Lý do', null, '').catch((e) => log('note', { msg: 'reason ' + e.message.slice(0, 80) }));
  const fm = fi(d, 'Giảm trừ từ tháng').locator('input').first(); await fm.click(); await fm.fill('12/2026'); await page.keyboard.press('Enter');
  const tm = fi(d, 'Giảm trừ đến tháng').locator('input').first(); await tm.click(); await tm.fill('05/2038'); await page.keyboard.press('Enter');
  await shot(page, 'E2E-18b-form');
  await d.getByRole('button', { name: /Lưu|Gửi/ }).last().click(); await page.waitForTimeout(2500); await scan(page);
  await shot(page, 'E2E-18b');
  console.log((await page.locator('.ant-tabs-tabpane-active').innerText()).replace(/\n+/g, ' | ').slice(0, 600));
});
await sub('E2E-17a', 'add bank account', async () => {
  const p = await tab('bankAccounts');
  await p.getByRole('button', { name: 'Thêm tài khoản' }).click(); await page.waitForTimeout(800);
  const d = drawer();
  await pick(page, d, 'Ngân hàng', 'Vietcombank', 'Vietcombank').catch(async () => pick(page, d, 'Ngân hàng', 'VCB', 'VCB'));
  await fill(d, 'Số tài khoản', '0071' + sfx + '99');
  await fill(d, 'Chủ tài khoản', 'LE KIEM THU ' + sfx);
  await date(page, d, 'Hiệu lực từ', '01/12/2026');
  await shot(page, 'E2E-17a-form');
  await d.getByRole('button', { name: 'Lưu' }).click(); await page.waitForTimeout(2500); await scan(page);
  await shot(page, 'E2E-17a');
  console.log((await page.locator('.ant-tabs-tabpane-active').innerText()).replace(/\n+/g, ' | ').slice(0, 600));
});
await close();
