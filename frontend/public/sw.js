/* YourHRM service worker (SAAS-P2C-12, BR-SAAS-076/077).
 *
 * Rules (decision SAAS-P2C-12):
 * - only static files are cached: the hashed build output under /assets/, the icons, the manifest and the offline page;
 * - nothing under /api/ or /bff/ is ever intercepted: API answers (payslips above all, `Cache-Control: no-store`),
 *   the session and the login stay with the browser's network stack and never land in a cache;
 * - HTML pages are not cached: a navigation goes to the network and, offline, gets the static offline page;
 * - a response marked no-store / private, or not a plain same-origin 200, is never stored;
 * - no offline queue: a check-in or any other write that fails offline is not replayed later (online-only check-in);
 * - the cache stays far below the 60 MB budget of NFR-SAAS-022 (entry cap + storage estimate check);
 * - Web Push shows the generic text the server sends (D-dev4-09) and opens a same-origin link only.
 *
 * Bump VERSION when this file's caching rules change; old caches are deleted on activation.
 */
const VERSION = 'v1';
const STATIC_CACHE = `yhrm-static-${VERSION}`;
const OFFLINE_URL = '/offline.html';
const PRECACHE = [OFFLINE_URL, '/icons/icon-192.png', '/icons/icon-512.png', '/manifest.webmanifest'];
const MAX_ENTRIES = 300;
const MAX_BYTES = 50 * 1024 * 1024;
const DEFAULT_TITLE = 'YourHRM';
const DEFAULT_BODY = 'Bạn có thông báo mới trên YourHRM.';

/** Paths that are never handled by the worker (personal data, session, login). */
function isBypassed(path) {
  return path.startsWith('/api/') || path === '/api' || path.startsWith('/bff/') || path === '/bff';
}

/** Static files the worker may cache. */
function isStatic(path) {
  return path.startsWith('/assets/') || path.startsWith('/icons/') || path === '/manifest.webmanifest' || path === OFFLINE_URL;
}

/** Whether a response may be stored: a plain same-origin 200 without no-store / private. */
function isStorable(response) {
  if (!response || !response.ok || response.status !== 200 || response.type !== 'basic') return false;
  const cc = (response.headers && response.headers.get('Cache-Control')) || '';
  return !/no-store|private/i.test(cc);
}

/**
 * What the worker does with a request: 'bypass' (not intercepted), 'static' (cache first) or 'navigate' (network,
 * offline page when it fails).
 */
function strategyFor(request, origin) {
  if (request.method !== 'GET') return 'bypass';
  let url;
  try {
    url = new URL(request.url);
  } catch {
    return 'bypass';
  }
  if (url.origin !== origin) return 'bypass';
  if (isBypassed(url.pathname)) return 'bypass';
  if (request.mode === 'navigate') return 'navigate';
  if (isStatic(url.pathname)) return 'static';
  return 'bypass';
}

async function trim(cache) {
  const keys = await cache.keys();
  for (let i = 0; i < keys.length - MAX_ENTRIES; i++) await cache.delete(keys[i]);
  const storage = self.navigator && self.navigator.storage;
  if (storage && storage.estimate) {
    const { usage } = await storage.estimate();
    if (usage && usage > MAX_BYTES) {
      // over budget: drop everything but the precached files; they come back from the network on next use
      const now = await cache.keys();
      for (const k of now) if (!PRECACHE.includes(new URL(k.url).pathname)) await cache.delete(k);
    }
  }
}

async function cacheFirst(request) {
  const cache = await caches.open(STATIC_CACHE);
  const hit = await cache.match(request);
  if (hit) return hit;
  const response = await fetch(request);
  if (isStorable(response)) {
    await cache.put(request, response.clone());
    await trim(cache);
  }
  return response;
}

async function networkOrOffline(request) {
  try {
    return await fetch(request);
  } catch (e) {
    const cache = await caches.open(STATIC_CACHE);
    const offline = await cache.match(OFFLINE_URL);
    if (offline) return offline;
    throw e;
  }
}

self.addEventListener('install', (event) => {
  event.waitUntil(
    caches
      .open(STATIC_CACHE)
      .then((cache) => cache.addAll(PRECACHE))
      .then(() => self.skipWaiting()),
  );
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches
      .keys()
      .then((names) => Promise.all(names.filter((n) => n.startsWith('yhrm-') && n !== STATIC_CACHE).map((n) => caches.delete(n))))
      .then(() => self.clients.claim()),
  );
});

self.addEventListener('fetch', (event) => {
  const strategy = strategyFor(event.request, self.location.origin);
  if (strategy === 'static') event.respondWith(cacheFirst(event.request));
  else if (strategy === 'navigate') event.respondWith(networkOrOffline(event.request));
  // 'bypass': no respondWith, the browser handles it (never cached here)
});

/** Same-origin path of a push link, else the home page. */
function safeLink(link) {
  try {
    const url = new URL(link || '/', self.location.origin);
    return url.origin === self.location.origin ? url.pathname + url.search + url.hash : '/';
  } catch {
    return '/';
  }
}

self.addEventListener('push', (event) => {
  let data = {};
  try {
    data = event.data ? event.data.json() : {};
  } catch {
    data = {};
  }
  const title = typeof data.title === 'string' && data.title ? data.title : DEFAULT_TITLE;
  const body = typeof data.body === 'string' && data.body ? data.body : DEFAULT_BODY;
  event.waitUntil(
    self.registration.showNotification(title, {
      body,
      icon: '/icons/icon-192.png',
      badge: '/icons/icon-192.png',
      data: { url: safeLink(data.url || data.deepLink) },
    }),
  );
});

self.addEventListener('notificationclick', (event) => {
  event.notification.close();
  const target = safeLink(event.notification.data && event.notification.data.url);
  event.waitUntil(
    self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then((windows) => {
      for (const w of windows) {
        if ('focus' in w) {
          if ('navigate' in w) w.navigate(target);
          return w.focus();
        }
      }
      return self.clients.openWindow(target);
    }),
  );
});

// exposed for the unit test (src/shared/pwa/sw.test.ts); harmless in the browser
self.__yhrmSw = { strategyFor, isStorable, isBypassed, isStatic, safeLink, STATIC_CACHE };
