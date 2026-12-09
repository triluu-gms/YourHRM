import { open, step, shot, go, text, close, scan, pick, fill, log } from './lib.mjs';
const [sid, act] = process.argv.slice(2);
const { page } = await open('admin');
step(sid, 'SGN legal entity bank accounts ' + (act ?? 'view'));
await go(page, '/core/legal-entities', 2500);
await page.locator('tr').filter({ hasText: 'YourHRM SGN' }).locator('a').first().click(); await page.waitForTimeout(2500);
console.log('TABS', (await page.getByRole('tab').allInnerTexts()).join(' / '));
const t = page.getByRole('tab', { name: /ngân hàng/i }); if (await t.count()) { await t.first().click(); await page.waitForTimeout(1500); }
console.log('URL', page.url(), (await text(page)).replace(/\s+/g,' ').slice(300,2500)); const p = page.locator('main');
console.log('PANE', (await p.innerText()).replace(/\s+/g, ' ').slice(0, 800));
await shot(page, sid);
if (act === 'add') {
  await p.getByRole('button', { name: /Thêm/ }).first().click(); await page.waitForTimeout(1000);
  const d = page.locator('.ant-drawer-open, .ant-modal-wrap:visible').last();
  console.log('FORM', (await d.innerText()).replace(/\n+/g, ' | ').slice(0, 800));
  await pick(page, d, 'Ngân hàng', 'Vietcombank', 'Vietcombank').catch(async () => pick(page, d, 'Ngân hàng', 'VCB', 'VCB'));
  await fill(d, 'Số tài khoản', '0071000051921');
  await fill(d, 'Tên tài khoản', 'CONG TY YOURHRM SGN').catch(async () => fill(d, 'Chủ tài khoản', 'CONG TY YOURHRM SGN').catch(e => log('note', { msg: e.message.slice(0, 80) })));
  await shot(page, sid + '-form');
  await d.getByRole('button', { name: /Lưu|Tạo|Thêm/ }).last().click(); await page.waitForTimeout(2500); await scan(page);
  console.log('AFTER', (await p.innerText()).replace(/\s+/g, ' ').slice(0, 800));
  await shot(page, sid + '-after');
}
await close();
