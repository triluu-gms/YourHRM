import { open, step, shot, go, text, close, scan, pick, log } from './lib.mjs';
const [act] = process.argv.slice(2);
const { page } = await open('admin');
step('R2-51-G14', 'D02-LT SGN 11/2026 ' + (act ?? 'view'));
await go(page, '/payroll/si-declarations', 3000); await scan(page);
console.log((await page.locator('main').innerText()).replace(/\s+/g, ' ').slice(0, 1500));
console.log('BTNS', (await page.locator('main').getByRole('button').allInnerTexts()).join(' / '));
for (const i of await page.locator('main input').all()) console.log('INPUT', await i.getAttribute('placeholder'), await i.getAttribute('aria-label'));
const main = page.locator('main');
await main.locator('input[aria-label="Pháp nhân"]').click({ force: true }); await page.keyboard.type('SGN', { delay: 40 }); await page.waitForTimeout(1000);
await page.locator('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option').filter({ hasText: 'SGN' }).first().click(); await page.waitForTimeout(1500);
const mi = main.locator('input[aria-label="Tháng"]'); await mi.click(); await mi.fill('11/2026'); await page.keyboard.press('Enter'); await page.waitForTimeout(2500);
console.log('AFTER FILTER', (await main.innerText()).replace(/\s+/g, ' ').slice(0, 800));
await shot(page, 'R2-51-G14-list');
if (act === 'gen') {
  await page.getByRole('button', { name: /Sinh|Tạo/ }).first().click(); await page.waitForTimeout(1200);
  const d = page.locator('.ant-modal-wrap:visible, .ant-drawer-open').last();
  console.log('DLG', (await d.innerText()).replace(/\n+/g, ' | ').slice(0, 1000));
    await shot(page, 'R2-51-G14-form');
  await d.getByRole('button', { name: /Sinh|Tạo|OK/ }).last().click(); await page.waitForTimeout(3500); await scan(page);
  await shot(page, 'R2-51-G14');
  console.log('AFTER', (await text(page)).replace(/\s+/g, ' ').slice(400, 2500));
}
if (act === 'view2') { await main.getByText('Xem', { exact: true }).first().click(); await page.waitForTimeout(2500); await scan(page);
  const d = page.locator('.ant-modal-wrap:visible, .ant-drawer-open').last(); console.log('DECL', (await d.innerText().catch(() => text(page))).replace(/\s+/g, ' ').slice(0, 2000)); await shot(page, 'R2-51-G14-detail'); }
await close();
