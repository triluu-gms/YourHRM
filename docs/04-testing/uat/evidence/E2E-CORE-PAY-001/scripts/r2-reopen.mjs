import { open, step, shot, go, text, close, scan } from './lib.mjs';
import fs from 'node:fs';
const RR = JSON.parse(fs.readFileSync('run2.json'));
const [sid, go2] = process.argv.slice(2);
const { page } = await open('admin');
step(sid, 'reopen SGN 11/2026 period');
await go(page, RR.periodUrl, 3000);
await page.getByRole('tab', { name: 'Rà soát / chốt / mở lại' }).click(); await page.waitForTimeout(1500);
await page.locator('.ant-tabs-tabpane-active').getByRole('button', { name: 'Mở lại kỳ' }).click(); await page.waitForTimeout(1200);
const d = page.locator('.ant-drawer-open, .ant-modal-wrap:visible').last();
console.log('DLG', (await d.innerText()).replace(/\n+/g, ' | ').slice(0, 1200));
await shot(page, sid + '-dialog');
if (go2 === 'go') {
  const ta = d.locator('textarea'); if (await ta.count()) await ta.first().fill('E2E R2 G12: thử mở lại kỳ khi bảng lương đang giữ');
  const inp = d.locator('input:not([type=checkbox]):not([type=radio])'); console.log('INPUTS', await inp.count());
  await shot(page, sid + '-dialog-filled');
  await d.getByRole('button', { name: /Mở lại|Xác nhận|OK/ }).last().click(); await page.waitForTimeout(3000); await scan(page);
  await shot(page, sid);
  console.log((await text(page)).replace(/\n+/g, ' | ').slice(450, 1800));
}
await close();
