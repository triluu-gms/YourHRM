import { open, step, shot, go, text, close, scan } from './lib.mjs';
import fs from 'node:fs';
const RR = JSON.parse(fs.readFileSync('run2.json'));
const [sid, go2] = process.argv.slice(2);
const { page } = await open('admin');
step(sid, 'close SGN 11/2026 period');
await go(page, RR.periodUrl, 3000);
console.log('CHECKLIST', (await page.locator('.ant-tabs-tabpane-active').innerText()).replace(/\n+/g, ' | ').slice(0, 1200));
await shot(page, sid + '-checklist');
await page.getByRole('tab', { name: 'Rà soát / chốt / mở lại' }).click(); await page.waitForTimeout(1500);
await page.locator('.ant-tabs-tabpane-active').getByRole('button', { name: /Chốt công/ }).first().click(); await page.waitForTimeout(1500);
const d = page.locator('.ant-drawer-open, .ant-modal-wrap:visible').last();
console.log('DLG', (await d.innerText()).replace(/\n+/g, ' | ').slice(0, 1500));
await shot(page, sid + '-dialog');
if (go2 === 'go') {
  const ta = d.locator('textarea'); if (await ta.count()) await ta.first().fill('E2E R2: chốt lại sau khi bảng lương bị từ chối và kỳ tự mở lại');
  await d.getByRole('button', { name: /Chốt công|Xác nhận|OK/ }).last().click(); await page.waitForTimeout(5000); await scan(page);
  await shot(page, sid);
  console.log((await text(page)).replace(/\n+/g, ' | ').slice(450, 1800));
}
await close();
