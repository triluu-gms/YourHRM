import { open, step, shot, go, close, scan, pick, fi, log } from './lib.mjs';
import fs from 'node:fs';
const R = JSON.parse(fs.readFileSync('run.json'));
const { page } = await open('admin');
const drawer = () => page.locator('.ant-drawer-open, .ant-modal-wrap:visible').last();
step('E2E-18c', 'upload evidence for family member');
await go(page, R.profileUrl + '?tab=familyMembers');
const fc = page.waitForEvent('filechooser');
await page.getByRole('button', { name: 'Tải hồ sơ chứng minh' }).first().click();
await (await fc).setFiles('signed-contract.pdf'); await page.waitForTimeout(3000); await scan(page);
await shot(page, 'E2E-18c');
let d;
step('E2E-18b', 'register dependant (with evidence)');
await go(page, R.profileUrl + '?tab=dependants');
await page.locator('.ant-tabs-tabpane-active').getByRole('button', { name: 'Đăng ký người phụ thuộc' }).click(); await page.waitForTimeout(1000);
d = page.locator('.ant-drawer-open').last();
await pick(page, d, 'Thành viên gia đình', null, 'Lê Gia Bảo');
await pick(page, d, 'Lý do', null, 'Con dưới 18');
for (const [l, v] of [['Giảm trừ từ tháng', '12/2026'], ['Giảm trừ đến tháng', '05/2038']]) { const i = fi(d, l).locator('input').first(); await i.click(); await i.fill(v); await page.keyboard.press('Enter'); }
await page.waitForTimeout(800);
console.log('EVIDENCE AREA', (await fi(d, 'Hồ sơ chứng minh').innerText()).replace(/\n+/g, ' | '));
const cb = fi(d, 'Hồ sơ chứng minh').locator('input[type=checkbox], .ant-select');
if (await cb.count()) { await cb.first().click(); await page.waitForTimeout(500); const o = page.locator('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option'); if (await o.count()) await o.first().click(); }
await d.getByRole('button', { name: 'Kiểm tra điều kiện' }).click(); await page.waitForTimeout(1500);
await shot(page, 'E2E-18b-form');
await d.getByRole('button', { name: 'Lưu' }).click(); await page.waitForTimeout(2500); await scan(page);
await shot(page, 'E2E-18b');
console.log((await page.locator('.ant-tabs-tabpane-active').innerText()).replace(/\n+/g, ' | ').slice(0, 700));
await close();
