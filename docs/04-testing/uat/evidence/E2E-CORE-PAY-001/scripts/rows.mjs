import { open, go, close } from './lib.mjs';
const [role, path, filt] = process.argv.slice(2);
const { page } = await open(role);
await go(page, path, 3000);
for (const r of await page.locator('tbody tr').filter({ hasText: filt }).allInnerTexts()) console.log('ROW:', r.replace(/\s+/g, ' ').slice(0, 400));
await close();
