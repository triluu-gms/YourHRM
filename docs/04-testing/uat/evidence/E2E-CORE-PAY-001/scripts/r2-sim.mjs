import { open, step, shot, go, text, close, scan, pick, fi, log } from './lib.mjs';
const [sid, emp, pg, base, si] = process.argv.slice(2);
const { page } = await open('admin');
step(sid, `simulation ${emp} ${pg} 11/2026 base=${base ?? 'profile'}`);
await go(page, '/payroll/simulation');
const f = page.locator('main');
await pick(page, f, 'Nhân viên', emp, emp);
await page.waitForTimeout(1500);
await pick(page, f, 'Nhóm trả lương', null, pg).catch(e => log('note', { msg: 'pg ' + e.message.slice(0, 60) }));
await pick(page, f, 'Kỳ lương', '11/2026', '11/2026 (').catch(e => log('note', { msg: 'period ' + e.message.slice(0, 60) }));
await f.getByText('Bỏ qua bảng công').click();
if (base) {
  await f.getByText('Lương (giả định)').click(); await page.waitForTimeout(500);
  await f.getByText('Thay hồ sơ lương trong kỳ').click(); await page.waitForTimeout(800);
  for (const [l, v] of [['Lương cơ bản', base], ['Lương đóng bảo hiểm', si]]) { const i = fi(f, l, { exact: true }).locator('input').first(); await i.click(); await i.fill(v); }
}
await shot(page, sid + '-form');
await page.getByRole('button', { name: 'Mô phỏng' }).click(); await page.waitForTimeout(5000); await scan(page);
await shot(page, sid);
console.log((await text(page)).split('Mô phỏng').slice(-1)[0].replace(/\n+/g, ' | ').slice(0, 3500));
await close();
