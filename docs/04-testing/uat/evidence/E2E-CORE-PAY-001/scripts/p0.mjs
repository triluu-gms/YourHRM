import { open, step, shot, scan, text, close, BASE } from './lib.mjs';
step('E2E-00', 'fresh visit login page');
const { page } = await open('');
await page.goto(BASE + '/'); await page.waitForTimeout(3000);
console.log(page.url()); await scan(page);
console.log((await text(page)).slice(0, 500));
await shot(page, 'E2E-00-fresh-login');
await close();
