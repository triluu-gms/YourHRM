// node r2-hire.mjs A|B [submit]
import { open, step, shot, go, text, close, scan, pick, date, fill, log } from './lib.mjs';
import fs from 'node:fs';
const R = JSON.parse(fs.readFileSync('run2.json'));
const K = process.argv[2]; const E = R[K]; const S = 'R2-11' + K;
const { page } = await open('admin');
step(S, 'hire wizard ' + K);
await go(page, '/people/hires/new');
const f = page.locator('main form, form.ant-form').last();
await pick(page, f, 'Pháp nhân', 'SGN', 'SGN');
await date(page, f, 'Ngày vào làm', E.hireDate);
await fill(f, 'Số định danh', E.cccd); await fill(f, 'Mã số thuế cá nhân', E.tax); await fill(f, 'Mã số BHXH', E.si);
await page.getByRole('button', { name: 'Kiểm tra' }).click(); await page.waitForTimeout(2000); await scan(page);
await shot(page, S + '-identify');
console.log('MATCH', (await text(page)).split('Kiểm tra')[1]?.replace(/\n+/g, ' | ').slice(0, 300));
await page.getByRole('button', { name: 'Tiếp' }).click(); await page.waitForTimeout(800);
await fill(f, 'Họ', E.family); await fill(f, 'Tên đệm', E.middle); await fill(f, 'Tên', E.given);
await date(page, f, 'Ngày sinh', E.birth); await pick(page, f, 'Giới tính', null, E.gender);
await page.getByRole('button', { name: 'Tiếp' }).click(); await page.waitForTimeout(800); await scan(page);
await pick(page, f, 'Nhóm nhân viên', null, 'OFFICIAL').catch((e) => log('note', { msg: 'cat ' + e.message.slice(0, 80) }));
await pick(page, f, 'Đơn vị', E.orgSearch, E.org);
await pick(page, f, 'Chức danh', null, E.job).catch((e) => log('note', { msg: 'job ' + e.message.slice(0, 80) }));
await pick(page, f, 'Ngạch bậc', null, E.grade).catch((e) => log('note', { msg: 'grade ' + e.message.slice(0, 80) }));
await page.waitForTimeout(500);
const locNow = await page.locator('.ant-form-item').filter({ hasText: 'Địa điểm làm việc' }).first().innerText();
console.log('LOC PREFILL?', locNow.replace(/\n/g, ' '));
await pick(page, f, 'Địa điểm làm việc', null, E.loc).catch((e) => log('note', { msg: 'loc ' + e.message.slice(0, 80) }));
await pick(page, f, 'Trung tâm chi phí', null, E.cc).catch((e) => log('note', { msg: 'cc ' + e.message.slice(0, 80) }));
if (E.mgr) await pick(page, f, 'Quản lý trực tiếp', E.mgr, E.mgr).catch((e) => log('note', { msg: 'mgr ' + e.message.slice(0, 80) }));
await fill(f, 'Tỷ lệ làm việc (FTE)', '1').catch(() => {});
await shot(page, S + '-employment');
await page.getByRole('button', { name: 'Tiếp' }).click(); await page.waitForTimeout(800); await scan(page);
await pick(page, f, 'Loại hợp đồng', null, E.contract);
await date(page, f, 'Ngày kết thúc', E.end);
await fill(f, 'Người ký phía công ty', 'Nguyễn Văn Giám Đốc'); await fill(f, 'Chức vụ người ký', 'Giám đốc chi nhánh');
await fill(f, 'Lương cơ bản', E.base); await fill(f, 'Lương đóng BHXH', E.siSal);
await page.keyboard.press('Escape'); await page.locator('h5').filter({ hasText: 'Lương thỏa thuận' }).click(); await page.waitForTimeout(300);
for (const [code, amt] of E.allow) {
  await page.getByRole('button', { name: 'Thêm phụ cấp' }).click(); await page.waitForTimeout(300);
  await page.getByLabel('Mã khoản lương').last().fill(code); await page.getByLabel('Số tiền').last().fill(amt);
}
await shot(page, S + '-contract-salary');
await page.getByRole('button', { name: 'Tiếp' }).click(); await page.waitForTimeout(1000); await scan(page);
await shot(page, S + '-review');
console.log('REVIEW', (await text(page)).split('Xem lại').slice(-1)[0].replace(/\n+/g, ' | ').slice(0, 800));
if (process.argv[3] === 'submit') {
  await page.getByRole('button', { name: 'Gửi tiếp nhận' }).click(); await page.waitForTimeout(3500); await scan(page);
  await shot(page, S + '-result');
  const t = await text(page); console.log('RESULT', t.replace(/\n+/g, ' | ').slice(-700));
  const m = t.match(/NV\d{5}/); if (m) { E.empNo = m[0]; fs.writeFileSync('run2.json', JSON.stringify(R, null, 1)); }
}
await close();
