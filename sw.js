// Schmotify Service Worker: hält die App offline verfügbar (Musik und Bibliotheksdatei von der NAS sowie pCloud laufen nicht darüber)
const CACHE = 'schmotify-v11';
const FILES = ['./', 'index.html', 'manifest.webmanifest', 'manifest-mobil.webmanifest', 'icon-192.png', 'icon-512.png', 'icon-maskable-512.png', 'icon-mobil-192.png', 'icon-mobil-512.png', 'icon-mobil-maskable-512.png'];
self.addEventListener('install', (e) => { e.waitUntil(caches.open(CACHE).then(c => c.addAll(FILES)).then(() => self.skipWaiting())); });
self.addEventListener('activate', (e) => { e.waitUntil(caches.keys().then(ks => Promise.all(ks.filter(k => k !== CACHE).map(k => caches.delete(k)))).then(() => self.clients.claim())); });
self.addEventListener('fetch', (e) => {
  const u = new URL(e.request.url);
  if (e.request.method !== 'GET' || u.origin !== location.origin || u.pathname.includes('/musik/')) return;
  // Erst Netz (für Updates), bei Funkloch aus dem Cache
  e.respondWith(fetch(e.request).then(r => {
    if (r.ok) { const copy = r.clone(); caches.open(CACHE).then(c => c.put(e.request, copy)); }
    return r;
  }).catch(() => caches.match(e.request, { ignoreSearch: true }).then(r => r || caches.match('index.html'))));
});
