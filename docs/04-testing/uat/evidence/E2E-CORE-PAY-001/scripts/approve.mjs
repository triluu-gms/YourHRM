// node approve.mjs role stepId rowText [comment]
import { open, step, shot, go, text, close, scan } from './lib.mjs';
const [role, sid, rowText, mode] = process.argv.slice(2);
const { page } = await open(role);
step(sid, `${role} approves task containing ${rowText}`);
await go(page, '/core/workflow/tasks', 3000);
const row = page.locator('tr').filter({ hasText: rowText }).first();
if (!(await row.count())) { console.log('NO TASK ROW'); await shot(page, sid + '-inbox'); console.log('ROWTEXT', (await row.innerText()).replace(/\s+/g, ' ').slice(0, 400)); console.log((await text(page)).replace(/\n+/g,' | ').slice(600, 3000)); await close(); process.exit(2); }
await shot(page, sid + '-inbox'); console.log('ROWTEXT', (await row.innerText()).replace(/\s+/g, ' ').slice(0, 400));
await row.getByRole('button', { name: 'Xử lý' }).click(); await page.waitForTimeout(1500);
await shot(page, sid + '-task');
const dlg = page.locator('.ant-drawer-open, .ant-modal-wrap:visible').last();
console.log('DIALOG', (await dlg.innerText()).replace(/\n+/g, ' | ').slice(0, 1500));
if (mode !== 'look') {
  const ta = dlg.locator('textarea'); if (await ta.count()) await ta.first().fill('Đồng ý (E2E)');
  await dlg.getByText(mode === 'reject' ? 'Từ chối' : 'Phê duyệt', { exact: true }).first().click(); if (mode === 'reject' && await ta.count()) await ta.first().fill('E2E R2 G12: từ chối để kiểm tra nhả khóa công'); await page.waitForTimeout(300);
  await dlg.getByRole('button', { name: 'Thực hiện' }).click(); await page.waitForTimeout(2000);
  const confirm = page.locator('.ant-modal-confirm, .ant-popconfirm').getByRole('button', { name: /OK|Đồng ý|Xác nhận|Duyệt/ });
  if (await confirm.count()) { await confirm.first().click(); await page.waitForTimeout(1500); }
  await scan(page); await shot(page, sid + '-after');
  await go(page, '/core/workflow/tasks', 2500);
  console.log('STILL THERE?', await page.locator('tr').filter({ hasText: rowText }).count());
}
await close();
