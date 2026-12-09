import { open, step, shot, go, text, close, scan, pick, fill, fi, log } from './lib.mjs';
import fs from 'node:fs';
const R = JSON.parse(fs.readFileSync('run.json'));
const { page } = await open('admin');
step('E2E-28', 'payroll input BONUS_KPI for new employee, HQ 12/2026');
await go(page, '/payroll/inputs');
await page.getByRole('button', { name: 'Nhập dữ liệu' }).click(); await page.waitForTimeout(1500);
const d = page.locator('.ant-drawer-open, .ant-modal-wrap:visible').last();
console.log('DLG', (await d.innerText()).replace(/\n+/g, ' | ').slice(0, 1200));
await shot(page, 'E2E-28-dialog');
if (process.argv[2] === 'go') {
  const sels = d.locator('.ant-select');
  console.log('selects', await sels.count(), 'inputs', await d.locator('input').count());
  await sels.nth(0).click(); await page.keyboard.type(R.empNo, { delay: 40 }); await page.waitForTimeout(1500);
  await page.locator('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option').first().click();
  await sels.nth(1).click(); await page.keyboard.type('BONUS_KPI', { delay: 30 }); await page.waitForTimeout(1000);
  await page.locator('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option').filter({ hasText: 'BONUS_KPI' }).first().click();
  await page.waitForTimeout(500);
  const money = d.locator('input.ant-input-number-input'); console.log('money inputs', await money.count()); await money.nth(2).fill('2000000').catch(async () => money.last().fill('2000000'));
  await shot(page, 'E2E-28-filled');
  await d.getByRole('button', { name: /Lưu|Nhập|Thêm/ }).last().click(); await page.waitForTimeout(2500); await scan(page);
  await shot(page, 'E2E-28');
  console.log((await text(page)).replace(/\n+/g, ' | ').slice(700, 2500));
}
await close();
