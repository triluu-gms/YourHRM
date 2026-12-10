import { open, step, shot, go, text, close, scan } from './lib.mjs';
import fs from 'node:fs';
const R = JSON.parse(fs.readFileSync('run.json'));
const { page } = await open('admin');
step('E2E-31', 'gross-to-net detail of new employee');
await go(page, R.runUrl);
await page.getByRole('button', { name: R.empNo }).click(); await page.waitForTimeout(3000); await scan(page);
const d = page.locator('.ant-drawer-open').last();
await shot(page, 'E2E-31-line');
console.log((await d.innerText().catch(() => text(page))).replace(/\n+/g, ' | ').slice(0, 5000));
await page.keyboard.press('Escape'); await page.waitForTimeout(800);
for (const t of ['Ngoại lệ', 'Chấm công', 'Thay đổi']) {
  step('E2E-32', 'run tab ' + t);
  await page.getByRole('tab', { name: t }).click(); await page.waitForTimeout(2500); await scan(page);
  await shot(page, 'E2E-32-' + t.replace(/\s/g, '_'));
  const p = page.locator('.ant-tabs-tabpane-active').last();
  const tx = await p.innerText();
  console.log('#### ' + t, tx.replace(/\n+/g, ' | ').slice(0, 1500));
  const i = tx.indexOf(R.empNo); if (i >= 0) console.log('  EMP:', tx.slice(i, i + 400).replace(/\n+/g, ' | '));
}
await close();
