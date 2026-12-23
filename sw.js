// AutoScan OBD - funciona offline depois da primeira abertura.
// Busca sempre a versão mais nova na internet; sem internet, usa a cópia guardada.
const CACHE = 'autoscan-v0.16.0';
const FILES = ['./', './index.html', './manifest.webmanifest', './icon-192.png', './icon-512.png', './catalogo.json', './obdb.json', './dtc/g.json', './showroom/frente-base.jpg', './showroom/frente-luz.jpg', './showroom/alto-base.jpg', './showroom/alto-luz.jpg', './showroom/3d/carro3d.js'];
self.addEventListener('install', e => { e.waitUntil(caches.open(CACHE).then(c => c.addAll(FILES))); self.skipWaiting(); });
self.addEventListener('activate', e => {
  e.waitUntil(caches.keys().then(ks => Promise.all(ks.filter(k => k !== CACHE).map(k => caches.delete(k)))));
  self.clients.claim();
});
self.addEventListener('fetch', e => {
  if (e.request.method !== 'GET' || new URL(e.request.url).origin !== location.origin) return;
  e.respondWith(
    fetch(e.request).then(r => { const copy = r.clone(); caches.open(CACHE).then(c => c.put(e.request, copy)); return r; })
      .catch(() => caches.match(e.request, { ignoreSearch: true }))
  );
});
