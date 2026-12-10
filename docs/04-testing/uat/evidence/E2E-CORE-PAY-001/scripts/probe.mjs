// usage: node probe.mjs role path [clickButtonName]
import { open, go, text, close, shot } from './lib.mjs';
const [role, path, btn] = process.argv.slice(2);
const { page } = await open(role);
await go(page, path);
if (btn) { await page.getByRole('button', { name: btn }).first().click(); await page.waitForTimeout(1500); }
const labels = await page.evaluate(() => [...document.querySelectorAll('.ant-drawer-open label, .ant-modal label, .ant-drawer-open .ant-form-item-label, .ant-modal .ant-form-item-label')].map(l => l.innerText.trim()).filter(Boolean));
console.log('LABELS', [...new Set(labels)].join(' | '));
console.log((await text(page)).replace(/\n+/g,' | ').slice(0, 2500));
await page.screenshot({ path: 'probe.png' });
await close();
