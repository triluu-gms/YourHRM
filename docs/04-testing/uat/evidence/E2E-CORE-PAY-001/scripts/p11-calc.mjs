import { open, step, shot, go, text, close, scan, log } from './lib.mjs';
import fs from 'node:fs';
const R = JSON.parse(fs.readFileSync('run.json'));
const { page } = await open('admin');
step('E2E-30', 'calculate run');
await go(page, R.runUrl);
if (process.argv[2] !== 'nocalc') {
  await page.getByRole('button', { name: 'Tính lương' }).click(); await page.waitForTimeout(1500);
  const c = page.locator('.ant-modal-wrap:visible, .ant-popover:visible').last();
  if (await c.count()) { console.log('CONFIRM', (await c.innerText()).replace(/\n+/g, ' | ').slice(0, 400)); await c.getByRole('button', { name: /OK|Xác nhận|Tính/ }).last().click(); }
  for (let i = 0; i < 30; i++) { await page.waitForTimeout(3000); const t = await text(page); if (/Đã tính|Lỗi|Thất bại/.test(t.slice(0, 1500))) break; }
}
await page.reload(); await page.waitForTimeout(3000); await scan(page);
await shot(page, 'E2E-30');
console.log((await text(page)).replace(/\n+/g, ' | ').slice(500, 3000));
console.log('BTNS', (await page.locator('main').getByRole('button').allInnerTexts()).join(' / '));
await close();
