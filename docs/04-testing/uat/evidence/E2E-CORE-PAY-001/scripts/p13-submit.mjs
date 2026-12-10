import { open, step, shot, go, text, close, scan } from './lib.mjs';
import fs from 'node:fs';
const R = JSON.parse(fs.readFileSync('run.json'));
const { page } = await open('admin');
step('E2E-33', 'submit run for approval');
await go(page, R.runUrl);
await page.getByRole('button', { name: 'Gửi duyệt' }).click(); await page.waitForTimeout(1500);
const c = page.locator('.ant-modal-wrap:visible, .ant-popover:visible, .ant-drawer-open').last();
if (await c.count()) { console.log('CONFIRM', (await c.innerText()).replace(/\n+/g, ' | ').slice(0, 600)); await shot(page, 'E2E-33-confirm'); const ta = c.locator('textarea'); if (await ta.count()) await ta.first().fill('E2E gửi duyệt'); await c.getByRole('button', { name: /OK|Xác nhận|Gửi/ }).last().click(); }
await page.waitForTimeout(4000); await scan(page);
await shot(page, 'E2E-33');
console.log((await text(page)).replace(/\n+/g, ' | ').slice(500, 1200));
await close();
