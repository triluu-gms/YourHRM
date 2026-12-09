import { chromium } from 'playwright';
const b = await chromium.launch(); const ctx = await b.newContext({viewport:{width:1440,height:900}}); const p = await ctx.newPage();
await p.goto('http://localhost:8081/login');
await p.getByLabel('Tên đăng nhập').fill('admin'); await p.getByLabel('Mật khẩu').fill('admin_dev');
await p.getByRole('button',{name:'Đăng nhập'}).click(); await p.waitForTimeout(4000);
console.log(p.url());
for (const u of ['/api/v1/core/legal-entities','/api/v1/hr/employees','/api/v1/people/employees']) { const r = await p.request.get('http://localhost:8081'+u); console.log(u, r.status(), (await r.text()).slice(0,150)); }
await ctx.storageState({path:'admin.json'}); await p.screenshot({path:'home.png'}); await b.close();
