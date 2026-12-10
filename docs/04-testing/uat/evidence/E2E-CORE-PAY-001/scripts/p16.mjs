import { open, step, shot, go, text, close, scan, log } from './lib.mjs';
import fs from 'node:fs';
const R = JSON.parse(fs.readFileSync('run.json'));
{
  const { page } = await open('hr.viewer');
  step('E2E-41b', 'hr.viewer clicks "Kiểm tra tái lập" and opens inputs');
  await go(page, R.runUrl, 3000);
  await page.getByRole('button', { name: 'Kiểm tra tái lập' }).click(); await page.waitForTimeout(1500);
  const c = page.locator('.ant-modal-wrap:visible, .ant-popover:visible').last();
  if (await c.count()) { console.log('DLG', (await c.innerText()).replace(/\n+/g, ' | ').slice(0, 300)); await c.getByRole('button', { name: /OK|Xác nhận|Kiểm tra/ }).last().click().catch(() => {}); }
  await page.waitForTimeout(3000); await scan(page); await shot(page, 'E2E-41b-replay');
  await go(page, '/payroll/inputs', 3000); await shot(page, 'E2E-41c-inputs');
  console.log('INPUT BTNS', (await page.locator('main').getByRole('button').allInnerTexts()).join(' / '));
  await go(page, '/payroll/bank-files', 3000); await shot(page, 'E2E-41d-bankfiles');
  console.log('BANK BTNS', (await page.locator('main').getByRole('button').allInnerTexts()).join(' / '));
}
{
  const { page } = await open('admin');
  step('E2E-40', 'language switch probe');
  await go(page, '/payroll/runs');
  const hdr = page.locator('header, .ant-layout-header').first();
  const lang = page.getByText('VI', { exact: true }).first();
  await lang.click(); await page.waitForTimeout(1000);
  await shot(page, 'E2E-40-lang-menu', false);
  const menu = page.locator('.ant-dropdown:not(.ant-dropdown-hidden), .ant-popover:visible');
  console.log('MENU', (await menu.allInnerTexts()).join(' || '));
}
await close();
