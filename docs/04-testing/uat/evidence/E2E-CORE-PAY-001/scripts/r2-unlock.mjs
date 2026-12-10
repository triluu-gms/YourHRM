import { open, step, shot, go, text, close, scan } from './lib.mjs';
import fs from 'node:fs';
const RR = JSON.parse(fs.readFileSync('run2.json'));
const [sid, act] = process.argv.slice(2);
const { page } = await open('admin');
step(sid, 'run unlock requests ' + (act ?? 'view'));
await go(page, '/attendance/periods', 2500);
for (const r of await page.locator('tbody tr').filter({ hasText: '01/11/2026 – 30/11/2026' }).all()) console.log('PERIOD', (await r.innerText()).replace(/\s+/g, ' '));
await shot(page, sid + '-periods');
await go(page, RR.runUrl, 3000);
await page.getByRole('tab', { name: 'Yêu cầu mở khóa' }).click(); await page.waitForTimeout(2000);
const p = page.locator('.ant-tabs-tabpane-active');
console.log('TAB', (await p.innerText()).replace(/\s+/g, ' ').slice(0, 1200));
console.log('BTNS', (await p.getByRole('button').allInnerTexts()).join(' / '));
await shot(page, sid);
if (act) {
  await p.getByRole('button', { name: new RegExp(act) }).first().click(); await page.waitForTimeout(1200);
  const d = page.locator('.ant-modal-wrap:visible, .ant-drawer-open, .ant-popover:visible').last();
  if (await d.count()) { console.log('DLG', (await d.innerText()).replace(/\n+/g, ' | ').slice(0, 600)); const ta = d.locator('textarea'); if (await ta.count()) await ta.first().fill('E2E R2 G12: bảng lương đang chờ duyệt, không giải phóng'); await shot(page, sid + '-dialog'); await d.getByRole('button', { name: /Xác nhận|OK|Từ chối/ }).last().click(); }
  await page.waitForTimeout(2500); await scan(page);
  console.log('MSG', (await page.locator('.ant-message-notice').allInnerTexts()).join(' || '));
  console.log('TAB2', (await p.innerText()).replace(/\s+/g, ' ').slice(0, 800));
  await shot(page, sid + '-after');
}
await close();
