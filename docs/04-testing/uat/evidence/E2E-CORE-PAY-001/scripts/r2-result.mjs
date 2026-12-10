import { open, step, shot, go, text, close, scan, BASE } from './lib.mjs';
import fs from 'node:fs';
const RR = JSON.parse(fs.readFileSync('run2.json'));
const [sid] = process.argv.slice(2);
const { page } = await open('admin');
step(sid, 'attendance result v2');
await go(page, RR.periodUrl, 3000);
await page.getByRole('tab', { name: 'Kết quả chấm công' }).click(); await page.waitForTimeout(2000);
const p = page.locator('.ant-tabs-tabpane-active');
console.log('TAB', (await p.innerText()).replace(/\s+/g, ' ').slice(0, 1200));
await shot(page, sid + '-tab');
const link = p.locator('a').first();
if (await link.count()) { await link.click(); await page.waitForTimeout(3000); RR.resultUrl = page.url().replace(BASE, ''); fs.writeFileSync('run2.json', JSON.stringify(RR, null, 1)); }
await scan(page); await shot(page, sid);
console.log(RR.resultUrl, (await text(page)).replace(/\s+/g, ' ').slice(400, 3500));
await close();
