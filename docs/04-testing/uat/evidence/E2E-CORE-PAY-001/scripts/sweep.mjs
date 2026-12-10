import { open, step, shot, go, text, close, EV } from './lib.mjs';
import fs from 'node:fs';
const routes = process.argv.slice(3);
const role = process.argv[2];
const { page } = await open(role);
const out = {};
for (const r of routes) {
  step('SWEEP', role + ' ' + r);
  const s = await go(page, r, 2500);
  const name = 'sweep/' + role + r.replace(/[\/$]/g, '_');
  await page.screenshot({ path: name + '.png', fullPage: false });
  out[r] = (await text(page)).slice(0, 1500);
}
fs.writeFileSync('sweep/' + role + '-' + Date.now() + '.json', JSON.stringify(out, null, 1));
for (const [k, v] of Object.entries(out)) console.log('#### ' + k + '\n' + v.replace(/\n+/g, ' | ').slice(0, 700));
await close();
