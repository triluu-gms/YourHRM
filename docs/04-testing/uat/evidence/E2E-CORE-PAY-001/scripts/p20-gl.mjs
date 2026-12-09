import { open, go, close, text } from './lib.mjs';
const { page } = await open('admin');
await go(page, '/payroll/gl-journals');
const s = page.locator('main .ant-select').first(); await s.click(); await page.waitForTimeout(800);
await page.locator('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option').filter({ hasText: '202612' }).first().click(); await page.waitForTimeout(2500);
await page.getByText(/GL1/).first().click().catch(()=>{}); await page.waitForTimeout(2500); const rows = await page.locator('tbody tr').allInnerTexts(); console.log(rows.length, JSON.stringify(rows.slice(0,3)));
let dr = 0, cr = 0, n = 0;
for (const r of rows) { const c = r.split('\t'); if (c.length >= 8 && /^\d+$/.test(c[0].trim())) { n++; dr += +(c[6] || '0').replace(/\./g, '') || 0; cr += +(c[7] || '0').replace(/\./g, '') || 0; } }
console.log('lines', n, 'debit', dr, 'credit', cr);
await close();
