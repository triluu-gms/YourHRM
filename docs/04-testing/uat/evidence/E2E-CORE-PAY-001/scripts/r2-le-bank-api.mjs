import { open, step, go, close, log } from './lib.mjs';
const { page } = await open('admin');
step('R2-37a-api', 'WORKAROUND: create SGN payer account via API (no UI)');
await go(page, '/core/legal-entities', 1500);
const le = '01a24620-a12b-71cb-935c-c97fe1beb9a4';
const r = await page.evaluate(async (le) => {
  const list0 = await (await fetch(`/api/v1/core/legal-entities/${le}/bank-accounts`)).json();
  const res = await fetch(`/api/v1/core/legal-entities/${le}/bank-accounts`, { method: 'POST', headers: { 'Content-Type': 'application/json', Accept: 'application/json' }, body: JSON.stringify({ bankCode: 'VCB', accountNo: '0071000051921', accountName: 'CONG TY TNHH YOURHRM SAI GON', currencyCode: 'VND', purpose: 'SALARY', isDefault: true, status: 'ACTIVE' }) });
  return { before: list0, status: res.status, body: await res.text() };
}, le);
console.log(JSON.stringify(r).slice(0, 1200)); log('info', { msg: 'LE bank account create ' + r.status });
await close();
