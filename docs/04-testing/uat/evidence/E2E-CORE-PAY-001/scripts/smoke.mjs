import { chromium } from 'playwright';
const b = await chromium.launch(); const p = await b.newPage({viewport:{width:1440,height:900}});
const errs=[]; p.on('console',m=>{if(m.type()==='error')errs.push(m.text())});
await p.goto('http://localhost:8081/'); await p.waitForTimeout(3000);
console.log('URL', p.url());
if (p.url().includes('8180')) { await p.fill('#username','admin'); await p.fill('#password','admin_dev'); await p.click('#kc-login'); }
await p.waitForTimeout(5000); console.log('URL', p.url(), await p.title());
await p.screenshot({path:'smoke.png'}); console.log(errs.slice(0,5)); await b.close();
