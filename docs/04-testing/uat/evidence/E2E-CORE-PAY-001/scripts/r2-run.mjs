import { open, step, shot, go, text, close, scan, log } from './lib.mjs';
import fs from 'node:fs';
const RR = JSON.parse(fs.readFileSync('run2.json'));
const [sid, action, role = 'admin'] = process.argv.slice(2);
const { page } = await open(role);
step(sid, 'SGN run ' + action + ' as ' + role);
await go(page, RR.runUrl, 3000);
const dlg = () => page.locator('.ant-modal-wrap:visible, .ant-popover:visible, .ant-drawer-open').last();
const msgs = async () => (await page.locator('.ant-message-notice, .ant-notification-notice, .ant-alert').allInnerTexts()).join(' || ').replace(/\s+/g, ' ');
if (action === 'calc') {
  await page.getByRole('button', { name: /(Tính lương|Tính lại)$/ }).click(); await page.waitForTimeout(1500);
  const c = dlg(); if (await c.count()) { console.log('CONFIRM', (await c.innerText()).replace(/\n+/g, ' | ').slice(0, 400)); await c.getByRole('button', { name: /OK|Xác nhận|Tính/ }).last().click(); }
  await page.waitForTimeout(2500); console.log('MSG', await msgs());
  for (let i = 0; i < 30; i++) { await page.waitForTimeout(3000); const t = await text(page); if (/Đã tính|Lỗi|Thất bại/.test(t.slice(0, 1500))) break; }
  await page.reload(); await page.waitForTimeout(3000);
}
if (action === 'submit') {
  await page.getByRole('button', { name: 'Gửi duyệt' }).click(); await page.waitForTimeout(1500);
  const c = dlg(); if (await c.count()) { console.log('CONFIRM', (await c.innerText()).replace(/\n+/g, ' | ').slice(0, 600)); await shot(page, sid + '-confirm'); const ta = c.locator('textarea'); if (await ta.count()) await ta.first().fill('E2E R2 gửi duyệt'); await c.getByRole('button', { name: /OK|Xác nhận|Gửi/ }).last().click(); }
  await page.waitForTimeout(2000); console.log('MSG', await msgs());
  await page.waitForTimeout(2000);
}
await scan(page); await shot(page, sid);
console.log((await text(page)).replace(/\n+/g, ' | ').slice(450, 3000));
console.log('BTNS', (await page.locator('main').getByRole('button').allInnerTexts()).join(' / '));
await close();
