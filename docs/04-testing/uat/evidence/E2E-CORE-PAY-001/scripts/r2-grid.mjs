import { open, step, shot, go, text, close, scan, log } from './lib.mjs';
const [sid, mode] = process.argv.slice(2);
const { page } = await open('admin');
step(sid, 'timesheet grid SGN Nov ' + (mode ?? 'view'));
await go(page, '/attendance/timesheets', 3000);
const main = page.locator('main');
async function sel(label, search, opt) {
  await main.locator(`[aria-label="${label}"]`).first().locator('xpath=ancestor-or-self::*[contains(@class,"ant-select")][1]').click().catch(async () => main.getByLabel(label).click({ force: true }));
  if (search) await page.keyboard.type(search, { delay: 40 }); await page.waitForTimeout(1200);
  await page.locator('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option').filter({ hasText: opt }).first().click(); await page.waitForTimeout(1500);
}
await sel('Pháp nhân', 'SGN', 'SGN');
const rp = main.locator('.ant-picker-range input');
await rp.first().click(); await rp.first().fill('01/11/2026'); await rp.nth(1).click(); await rp.nth(1).fill('30/11/2026'); await page.keyboard.press('Enter'); await page.waitForTimeout(2500);
await page.keyboard.press('Escape');
if (mode === 'recompute') {
  await page.getByRole('button', { name: /Tính lại bảng công/ }).click(); await page.waitForTimeout(1000);
  const m = page.locator('.ant-modal-wrap:visible').last();
  await m.locator('.ant-select').first().click(); await page.keyboard.type('SGN', { delay: 40 }); await page.waitForTimeout(1200);
  await page.locator('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option').filter({ hasText: 'SGN' }).first().click();
  await shot(page, sid + '-recompute-form');
  await m.getByRole('button', { name: 'Tính lại' }).click(); await page.waitForTimeout(8000); await scan(page);
  console.log('RECOMPUTE', (await m.innerText()).replace(/\n+/g, ' | ').slice(0, 800));
  await shot(page, sid + '-recompute');
  await m.getByRole('button', { name: /Đóng|Close/ }).click().catch(() => {}); await page.waitForTimeout(2500);
}
if (mode === 'bulk') {
  let n = 0;
  for (const r of await main.locator('tbody tr').all()) { const t = await r.innerText(); if (/NV0002[01]/.test(t) && /Vắng/.test(t)) { await r.locator('input[type=checkbox]').check(); n++; } }
  console.log('SELECTED', n, (await main.innerText()).match(/Đã chọn[^\n]*/)?.[0]);
  await page.getByRole('button', { name: /Điều chỉnh hàng loạt/ }).click(); await page.waitForTimeout(1200);
  const d = page.locator('.ant-drawer-open').last();
  console.log('DRAWER', (await d.innerText()).replace(/\n+/g, ' | ').slice(0, 600));
  await d.locator('.ant-select').first().click(); await page.keyboard.type('X', { delay: 40 }); await page.waitForTimeout(1000);
  const opts = page.locator('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option');
  console.log('OPTS', (await opts.allInnerTexts()).join(' / '));
  await opts.filter({ hasText: /^X\b/ }).first().click();
  await d.locator('textarea').fill('E2E R2: bổ sung công tháng 11 cho nhân viên mới (chưa đăng ký máy chấm công), đủ công theo lịch');
  await shot(page, sid + '-form');
  await d.getByRole('button', { name: 'Điều chỉnh' }).last().click(); await page.waitForTimeout(4000); await scan(page);
  console.log('MSG', (await page.locator('.ant-message-notice, .ant-alert').allInnerTexts()).join(' || '));
  await page.reload(); await page.waitForTimeout(2000);
  await sel('Pháp nhân', 'SGN', 'SGN');
  const rp2 = main.locator('.ant-picker-range input');
  await rp2.first().click(); await rp2.first().fill('01/11/2026'); await rp2.nth(1).click(); await rp2.nth(1).fill('30/11/2026'); await page.keyboard.press('Enter'); await page.waitForTimeout(2500); await page.keyboard.press('Escape');
}
await shot(page, sid);
const rows = main.locator('tbody tr');
console.log('ROWS', await rows.count());
for (const r of (await rows.all())) if (!/NV00015/.test(await r.innerText())) console.log('R', (await r.innerText()).replace(/\s+/g, ' ').slice(0, 250));
console.log('HDR', (await main.locator('thead').innerText()).replace(/\s+/g, ' '));
await close();
