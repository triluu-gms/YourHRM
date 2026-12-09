import { open, step, go, close, EV } from './lib.mjs';
const { page } = await open('admin');
step('R2-37b', 'download bank file');
await go(page, '/payroll/bank-files');
const s = page.locator('main .ant-select').first(); await s.click(); await page.waitForTimeout(800);
await page.locator('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option').filter({ hasText: 'SGN_MONTHLY-202611' }).first().click(); await page.waitForTimeout(2500);
const dl = page.waitForEvent('download', { timeout: 15000 }).catch(() => null);
const pop = page.waitForEvent('popup', { timeout: 15000 }).catch(() => null);
await page.getByText('Tải về').first().click();
const d = await dl; if (d) { await d.saveAs(EV + '/R2-37-bankfile.csv'); console.log('saved', d.suggestedFilename()); } else { const p = await pop; console.log('popup', p?.url()); }
await close();
