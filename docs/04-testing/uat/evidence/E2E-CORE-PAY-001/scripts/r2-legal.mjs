import { open, step, shot, go, text, close, scan, pick, fi } from './lib.mjs';
const { page } = await open('admin');
step('R2-48-016', 'legal values SGN 11/2026');
await go(page, '/payroll/legal-values');
const f = page.locator('main');
await pick(page, f, 'Pháp nhân', 'SGN', 'SGN');
const r = f.locator('.ant-picker-range input');
await r.nth(0).click(); await r.nth(0).fill('01/11/2026'); await r.nth(1).fill('30/11/2026'); await page.keyboard.press('Enter');
const it = fi(f, 'Thêm tham số');
for (const k of ['salary.min_wage.monthly_by_region']) {
  await it.locator('.ant-select').click(); await page.keyboard.type(k, { delay: 20 }); await page.waitForTimeout(500); await page.keyboard.press('Enter'); await page.waitForTimeout(300);
}
await page.keyboard.press('Escape');
await page.getByRole('button', { name: 'Xem' }).click(); await page.waitForTimeout(3000); await scan(page);
await shot(page, 'R2-48-016-legal-values');
console.log((await text(page)).split('Ghi chú').slice(-1)[0].replace(/\n+/g, ' | ').slice(0, 4000));
await close();
