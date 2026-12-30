// Static server emulating the production BFF for the built SPA: gzip, immutable /assets, no-cache sw.js, SPA fallback,
// stub API (401 for session, 200 for the check-in POST), payslip API no-store.
import http from 'node:http';
import { readFile, stat } from 'node:fs/promises';
import { extname, join, normalize } from 'node:path';
import { gzipSync } from 'node:zlib';
const root = process.argv[2]; const port = Number(process.argv[3] || 4173);
const types = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript', '.css': 'text/css', '.png': 'image/png', '.webmanifest': 'application/manifest+json', '.json': 'application/json', '.map': 'application/json' };
const cache = new Map();
http.createServer(async (req, res) => {
  const url = new URL(req.url, 'http://x'); const p = url.pathname;
  if (p.startsWith('/api/') || p.startsWith('/bff/')) {
    if (p.startsWith('/api/v1/payroll/payslips')) res.setHeader('Cache-Control', 'no-store');
    if (req.method === 'POST' && p === '/api/v1/attendance/me/check-ins/web') {
      res.writeHead(200, { 'content-type': 'application/json' }); res.end(JSON.stringify({ outcome: 'ACCEPTED', reasons: [], punchAt: new Date().toISOString() })); return;
    }
    if (p === '/bff/session') { res.writeHead(200, { 'content-type': 'application/json' }); res.end('{"authenticated":false}'); return; }
    res.writeHead(401, { 'content-type': 'application/problem+json' }); res.end('{"status":401,"code":"unauthenticated"}'); return;
  }
  let file = join(root, normalize(p));
  try { if (!(await stat(file)).isFile()) throw 0; } catch { file = join(root, 'index.html'); }
  let body = cache.get(file); if (!body) { body = gzipSync(await readFile(file)); cache.set(file, body); }
  const h = { 'content-type': types[extname(file)] || 'application/octet-stream', 'content-encoding': 'gzip' };
  if (p.startsWith('/assets/')) h['cache-control'] = 'public, max-age=31536000, immutable';
  else h['cache-control'] = 'no-cache';
  res.writeHead(200, h); res.end(body);
}).listen(port, () => console.log('listening ' + port));
