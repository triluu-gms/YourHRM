import { open, step, shot, go, text, close, scan, fi } from './lib.mjs';
import fs from 'node:fs';
const R = JSON.parse(fs.readFileSync('run.json'));
const { page } = await open('admin');
step('E2E-24b', 'close HQ Dec attendance period with waivers');
await go(page, R.periodUrl);
await page.getByRole('tab', { name: 'Rà soát / chốt / mở lại' }).click(); await page.waitForTimeout(1500);
await page.locator('.ant-tabs-tabpane-active').getByRole('button', { name: 'Chốt công' }).click(); await page.waitForTimeout(1500);
const d = page.locator('.ant-drawer-open, .ant-modal-wrap:visible').last();
console.log('DLG', (await d.innerText()).replace(/\n+/g, ' | ').slice(0, 1500));
await shot(page, 'E2E-24b-dialog');
if (process.argv[2] === 'go') {
  const cbs = d.locator('input[type=checkbox]'); const n = await cbs.count();
  for (let i = 0; i < n; i++) { if (!(await cbs.nth(i).isChecked())) await cbs.nth(i).check().catch(() => {}); }
  const ta = d.locator('textarea'); if (await ta.count()) await ta.first().fill('E2E: chốt sớm để chạy lương kiểm thử; các mục đã rà soát');
  await shot(page, 'E2E-24b-dialog-filled');
  await d.getByRole('button', { name: /Chốt công|Xác nhận|OK/ }).last().click(); await page.waitForTimeout(4000); await scan(page);
  await shot(page, 'E2E-24b');
  console.log((await text(page)).replace(/\n+/g, ' | ').slice(450, 1800));
}
await close();
