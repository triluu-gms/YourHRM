import { open, step, shot, go, text, close, scan } from './lib.mjs';
import fs from 'node:fs';
const RR = JSON.parse(fs.readFileSync('run2.json'));
const [sid, ...emps] = process.argv.slice(2);
const { page } = await open('admin');
step(sid, 'run lines + exceptions');
await go(page, RR.runUrl, 3000);
for (const e of emps) {
  await page.locator('main').getByRole('button', { name: new RegExp(e) }).first().click(); await page.waitForTimeout(2500); await scan(page);
  const d = page.locator('.ant-drawer-open').last();
  console.log('LINE', e, (await d.innerText()).replace(/\s+/g, ' ').slice(0, 4000));
  await shot(page, sid + '-' + e);
  await page.keyboard.press('Escape'); await page.waitForTimeout(800);
}
await page.getByRole('tab', { name: 'Ngoại lệ' }).click(); await page.waitForTimeout(2000); await scan(page);
console.log('EXC', (await page.locator('.ant-tabs-tabpane-active').innerText()).replace(/\s+/g, ' ').slice(0, 2000));
await shot(page, sid + '-exceptions');
await page.getByRole('tab', { name: 'Chấm công' }).click(); await page.waitForTimeout(2000); await scan(page);
console.log('ATT', (await page.locator('.ant-tabs-tabpane-active').innerText()).replace(/\s+/g, ' ').slice(0, 1500));
await shot(page, sid + '-attendance');
await close();
