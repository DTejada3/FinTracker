// Finance Tracker service worker: serves the app shell from the device so the app opens
// instantly and works offline. Ledger data never passes through here; the page keeps it in
// IndexedDB/localStorage and syncs it with the Sheet itself.
'use strict';
const CACHE = 'ft-shell-v1';
const SCOPE = new URL('./', self.location).href;
const SHELL = new URL('home/', SCOPE).href;
const PRECACHE = [
  SHELL,
  'apps-script/manifest.webmanifest',
  'apps-script/icon-192.png',
  'apps-script/icon-512.png',
  'apps-script/apple-touch-icon.png',
  'drive-sync.js',
  'finance-google.json'
].map(path => new URL(path, SCOPE).href);
const FONT_HOSTS = new Set(['fonts.googleapis.com', 'fonts.gstatic.com']);

self.addEventListener('install', event => {
  event.waitUntil(caches.open(CACHE)
    .then(cache => cache.addAll(PRECACHE.map(url => new Request(url, { cache: 'reload' }))))
    .then(() => self.skipWaiting()));
});

self.addEventListener('activate', event => {
  event.waitUntil(caches.keys()
    .then(keys => Promise.all(keys.filter(key => key.startsWith('ft-shell-') && key !== CACHE).map(key => caches.delete(key))))
    .then(() => self.clients.claim()));
});

// Fetches a fresh copy into the cache. Resolves to the response, or undefined when offline.
async function refresh(cache, key, request) {
  try {
    const response = await fetch(request, { cache: 'no-cache' });
    if (response.ok || response.type === 'opaque') await cache.put(key, response.clone());
    return response;
  } catch (err) {
    return undefined;
  }
}

// The page: answer from the cache at once, then update the cache in the background and tell
// open pages when a newer version was downloaded so they can offer a reload.
async function shell(event) {
  const cache = await caches.open(CACHE);
  const cached = await cache.match(SHELL);
  const update = (async () => {
    const before = cached ? await cached.clone().text() : null;
    const fresh = await refresh(cache, SHELL, SHELL);
    if (!fresh?.ok || before === null) return;
    if (await fresh.clone().text() !== before) {
      const pages = await self.clients.matchAll({ type: 'window' });
      pages.forEach(page => page.postMessage({ type: 'ft-updated' }));
    }
  })();
  if (cached) { event.waitUntil(update); return cached; }
  try { return await fetch(event.request); }
  catch (err) { return new Response('Finance Tracker is offline and has not been saved on this device yet.', { status: 503, headers: { 'Content-Type': 'text/plain; charset=utf-8' } }); }
}

// Settings that may change (Google sign-in setup): network first, saved copy when offline.
async function networkFirst(event, key) {
  const cache = await caches.open(CACHE);
  return await refresh(cache, key, event.request) || await cache.match(key) || Response.error();
}

// Icons, scripts and fonts: saved copy first, refreshed in the background.
async function staleWhileRevalidate(event, key) {
  const cache = await caches.open(CACHE);
  const cached = await cache.match(key);
  const update = refresh(cache, key, event.request);
  if (cached) { event.waitUntil(update); return cached; }
  return await update || Response.error();
}

self.addEventListener('fetch', event => {
  const request = event.request;
  if (request.method !== 'GET') return;
  const url = new URL(request.url);
  if (FONT_HOSTS.has(url.hostname)) { event.respondWith(staleWhileRevalidate(event, request.url)); return; }
  if (!request.url.startsWith(SCOPE)) return;
  const path = url.origin + url.pathname;
  if (request.mode === 'navigate' && (path === SHELL || path === new URL('apps-script/index.html', SCOPE).href)) {
    event.respondWith(shell(event));
  } else if (path === new URL('finance-google.json', SCOPE).href) {
    event.respondWith(networkFirst(event, path));
  } else if (PRECACHE.includes(path)) {
    event.respondWith(staleWhileRevalidate(event, path));
  }
});

// Tapping a reminder notification brings the app forward, or opens it.
self.addEventListener('notificationclick', event => {
  event.notification.close();
  event.waitUntil((async () => {
    const windows = await self.clients.matchAll({ type: 'window', includeUncontrolled: true });
    const open = windows.find(client => client.url.startsWith(SCOPE));
    if (open) return open.focus();
    return self.clients.openWindow(SHELL);
  })());
});
