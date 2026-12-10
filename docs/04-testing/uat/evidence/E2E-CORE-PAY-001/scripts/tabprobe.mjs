import { open, go, text, close, shot } from './lib.mjs';
import fs from 'node:fs';
const R = JSON.parse(fs.readFileSync('run.json'));
const tabs = process.argv.slice(3);
const { page } = await open(process.argv[2]);
for (const t of tabs) {
  await go(page, R.profileUrl + '?tab=' + t, 2500);
  const pane = page.locator('.ant-tabs-tabpane-active');
  console.log('#### ' + t + '\n' + (await pane.innerText()).replace(/\n+/g, ' | ').slice(0, 1500));
  console.log('BUTTONS', (await pane.getByRole('button').allInnerTexts()).join(' / '));
  await page.screenshot({ path: 'sweep/tab-' + t + '.png' });
}
await close();
