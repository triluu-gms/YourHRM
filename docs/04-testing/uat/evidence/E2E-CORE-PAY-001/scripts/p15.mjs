import { open, step, shot, go, text, close, scan, log } from './lib.mjs';
import fs from 'node:fs';
const R = JSON.parse(fs.readFileSync('run.json'));
const only = process.argv[2];
const want = (id) => !only || only.split(',').includes(id);
if (want('E2E-39')) {
  const { page } = await open('employee');
  step('E2E-39', 'ESS: my payslips (An)');
  await go(page, '/payroll/me/payslips', 3500);
  await shot(page, 'E2E-39-list');
  console.log((await text(page)).replace(/\n+/g, ' | ').slice(300, 1500));
  const row = page.locator('tbody tr:not(.ant-table-measure-row)').first();
  if (await row.count()) { await page.getByText('11/2026', { exact: true }).first().click(); await page.waitForTimeout(3000); await scan(page); await shot(page, 'E2E-39-payslip');
    console.log('PAYSLIP', (await text(page)).replace(/\n+/g, ' | ').slice(300, 2500)); }
}
if (want('E2E-41')) {
  const { page } = await open('hr.viewer');
  step('E2E-41', 'hr.viewer on payroll screens');
  for (const p of ['/payroll/runs', R.runUrl, '/payroll/payslips', R.profileUrl + '?tab=compensation']) {
    await go(page, p, 3000);
    await shot(page, 'E2E-41' + p.replace(/[\/?=]/g, '_').slice(0, 60));
    console.log('#### ' + p, (await text(page)).replace(/\n+/g, ' | ').slice(200, 900));
    console.log('BTNS', (await page.locator('main').getByRole('button').allInnerTexts()).join(' / ').slice(0, 300));
  }
}
if (want('E2E-40')) {
  const { page } = await open('admin');
  step('E2E-40', 'switch UI to English');
  await go(page, '/payroll/runs');
  await page.getByText('VI', { exact: true }).first().click(); await page.waitForTimeout(800);
  await page.locator('.ant-dropdown:not(.ant-dropdown-hidden)').getByText('English').click().catch(e => log('note', { msg: 'lang menu ' + e.message.slice(0, 80) })); await page.waitForTimeout(2000);
  await shot(page, 'E2E-40-after-switch', false); console.log('AFTER SWITCH', (await text(page)).slice(0, 300).replace(/\n+/g, ' | '));
  for (const p of [R.runUrl, '/payroll/payslips', '/people/hires/new', R.profileUrl, '/attendance/employee-timesheet', R.periodUrl, R.resultUrl, '/core/workflow/tasks', '/payroll/legal-values', '/payroll/gl-journals']) {
    await go(page, p, 3000);
    const t = await text(page);
    const vi = (t.match(/[ăâđêôơưạảấầẩẫậắằẳẵặẹẻẽếềểễệỉịọỏốồổỗộớờởỡợụủứừửữựỳỵỷỹ]/gi) || []).length;
    log('lang-check', { url: p, vietnameseChars: vi, sample: (t.match(/[^\n]*[ăâđêôơưạảấầậắằặẹẻẽếềểễệịọỏốồổộớờởợụủứừửựỳỵỷỹ][^\n]*/gi) || []).slice(0, 12) });
    await shot(page, 'E2E-40-en' + p.replace(/[\/?=$]/g, '_').slice(0, 50), false);
  }
}
await close();
