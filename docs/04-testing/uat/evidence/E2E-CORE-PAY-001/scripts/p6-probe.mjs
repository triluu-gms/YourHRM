import { open, step, shot, go, text, close, scan, pick } from './lib.mjs';
import fs from 'node:fs';
const R = JSON.parse(fs.readFileSync('run.json'));
const { page } = await open('admin');
for (const [id, path] of [['E2E-20', '/attendance/schedule-assignments'], ['E2E-21', '/attendance/employee-timesheet']]) {
  step(id, path); await go(page, path);
  const sel = page.locator('main .ant-select').first();
  await sel.click(); await page.keyboard.type('NV00020', { delay: 40 }); await page.waitForTimeout(1500);
  await page.locator('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option').first().click().catch(e => console.log('no option', e.message.slice(0, 60)));
  await page.waitForTimeout(3000); await scan(page);
  await shot(page, id);
  console.log('#### ' + id + ' ' + (await text(page)).replace(/\n+/g, ' | ').slice(500, 2500));
}
await close();
