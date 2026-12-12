// Offline support: on install, cache every file of the build (listed in precache.json, which the Gradle task
// precacheList writes after the production build); serve cache first, fall back to the network and cache what comes back.
// precacheList also stamps BUILD with a hash of the files, so a new build installs a new worker and a fresh cache.
const BUILD = 'ae647c490bcc5c88';
const CACHE = 'samesame-' + BUILD;

self.addEventListener('install', e => {
  e.waitUntil((async () => {
    const cache = await caches.open(CACHE);
    let list = [];
    try {
      const res = await fetch('precache.json', { cache: 'no-store' });
      if (res.ok) list = await res.json();
    } catch (_) {} // no list (a development build): what the app fetches is cached as it goes
    // One by one: a single missing file must not throw the whole install away.
    await Promise.allSettled(['./', ...list].map(url => cache.add(new Request(url, { cache: 'reload' }))));
    await self.skipWaiting();
  })());
});

self.addEventListener('activate', e => {
  e.waitUntil((async () => {
    for (const k of await caches.keys()) if (k !== CACHE) await caches.delete(k);
    await self.clients.claim();
  })());
});

self.addEventListener('fetch', e => {
  if (e.request.method !== 'GET') return;
  const url = new URL(e.request.url);
  if (url.origin === location.origin && (url.pathname.startsWith('/api/') || url.pathname.startsWith('/ws/'))) {
    if (url.pathname === '/api/health' && e.request.headers.get('X-SameSame-Probe') === '1') {
      e.respondWith((async () => {
        try {
          const res = await fetch(e.request.url, { cache: 'no-store' });
          const type = res.headers.get('content-type') || '';
          if (res.ok && type.indexOf('json') >= 0) return res;
        } catch (_) {}
        return new Response('{"ok":false}', {
          status: 200,
          headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' },
        });
      })());
    }
    return;
  }
  e.respondWith((async () => {
    const cache = await caches.open(CACHE);
    if (e.request.cache !== 'no-store') {
      const hit = await cache.match(e.request, { ignoreSearch: true });
      if (hit) return hit;
    }
    const res = await fetch(e.request);
    if (res.ok && url.origin === location.origin) cache.put(e.request, res.clone());
    return res;
  })());
});
