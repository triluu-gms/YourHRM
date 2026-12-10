import { open, step, shot, go, text, close, scan } from './lib.mjs';
import fs from 'node:fs';
const R = JSON.parse(fs.readFileSync('run.json'));
const { page } = await open('admin');
await go(page, R.periodUrl);
for (const t of ['Rà soát / chốt / mở lại', 'Chốt công sớm', 'Kết quả chấm công']) {
  await page.getByRole('tab', { name: t }).click(); await page.waitForTimeout(2000);
  const p = page.locator('.ant-tabs-tabpane-active');
  console.log('#### ' + t + ': ' + (await p.innerText()).replace(/\n+/g, ' | ').slice(0, 1500));
  console.log('BTNS', (await p.getByRole('button').allInnerTexts()).join(' / '));
  await page.screenshot({ path: 'sweep/period-' + t.replace(/\W+/g, '_') + '.png' });
}
await close();
