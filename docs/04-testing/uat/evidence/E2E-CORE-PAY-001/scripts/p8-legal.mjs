import { open, step, shot, go, text, close, scan, pick } from './lib.mjs';
const { page } = await open('admin');
step('E2E-26', 'legal values HQ Dec 2026');
await go(page, '/payroll/legal-values');
const f = page.locator('main');
await pick(page, f, 'Pháp nhân', 'HQ', 'HQ');
const r = f.locator('.ant-picker-range input');
if (await r.count()) { await r.nth(0).click(); await r.nth(0).fill('01/12/2026'); await r.nth(1).fill('31/12/2026'); await page.keyboard.press('Enter'); }
await page.getByRole('button', { name: 'Xem' }).click(); await page.waitForTimeout(3000); await scan(page);
await shot(page, 'E2E-26-legal-values');
const t = await text(page);
console.log(t.replace(/\n+/g, ' | ').slice(600, 6000));
await close();
