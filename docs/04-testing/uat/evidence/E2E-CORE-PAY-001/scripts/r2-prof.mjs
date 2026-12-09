import { open, step, shot, go, close, text } from './lib.mjs';
import fs from 'node:fs';
const RR = JSON.parse(fs.readFileSync('run2.json'));
const [key, sid, ...tabs] = process.argv.slice(2); const R = RR[key];
const { page } = await open('admin');
step(sid, 'profile check ' + R.empNo);
if (!R.profileUrl) { await go(page, '/people/employees'); await page.getByText(R.empNo).first().click(); await page.waitForTimeout(3000); R.profileUrl = page.url().replace(/^https?:\/\/[^/]+/, ''); fs.writeFileSync('run2.json', JSON.stringify(RR, null, 1)); }
for (const t of tabs) { await go(page, R.profileUrl + '?tab=' + t, 2500); await shot(page, sid + '-' + t);
  const hdr = (await text(page)).match(/Hồ sơ còn thiếu[^|]*/); console.log('MISSING', hdr ? hdr[0] : 'none');
  console.log(t, (await page.locator('.ant-tabs-tabpane-active').innerText()).replace(/\s+/g, ' ').slice(0, 600)); }
await close();
