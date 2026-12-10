import { open, step, shot, go, close } from './lib.mjs';
const [role, sid] = process.argv.slice(2);
const { page } = await open(role);
step(sid, role + ' inbox');
await go(page, '/core/workflow/tasks', 3000);
await shot(page, sid);
for (const r of await page.locator('tbody tr').all()) console.log('ROW', (await r.innerText()).replace(/\s+/g, ' ').slice(0, 300));
await close();
