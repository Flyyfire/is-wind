// Hält die Seite selbst für das Lesen ohne Netz bereit. Vorhersagen anderer Server werden nie zwischengespeichert.
const LAGER = 'is-wind-1';
const DATEIEN = ['./', 'manifest.webmanifest', 'icon-180.png', 'icon-192.png', 'icon-512.png'];

self.addEventListener('install', e => {
  e.waitUntil(caches.open(LAGER)
    .then(c => c.addAll(DATEIEN.map(d => new Request(d, {cache: 'reload'}))))
    .then(() => self.skipWaiting()));
});

self.addEventListener('activate', e => {
  // Nur eigene alte Lager löschen: Andere Seiten unter derselben Adresse teilen sich den Speicher.
  e.waitUntil(caches.keys()
    .then(k => Promise.all(k.filter(n => n.startsWith('is-wind-') && n !== LAGER).map(n => caches.delete(n))))
    .then(() => self.clients.claim()));
});

// Erst das Netz (damit Verbesserungen ankommen), nach 4 Sekunden ohne Antwort die gespeicherte Fassung.
self.addEventListener('fetch', e => {
  const u = new URL(e.request.url);
  if (e.request.method !== 'GET' || !u.href.startsWith(self.registration.scope) || u.pathname.endsWith('.apk')) return;
  const schluessel = e.request.mode === 'navigate' ? './' : e.request;
  const netz = fetch(e.request, {cache: 'no-cache'}).then(async r => {
    if (r.ok) await (await caches.open(LAGER)).put(schluessel, r.clone());
    return r;
  });
  e.waitUntil(netz.catch(() => {}));
  e.respondWith((async () => {
    const zuLangsam = new Promise(f => setTimeout(f, 4000));
    const antwort = await Promise.race([netz.catch(() => null), zuLangsam]);
    if (antwort) return antwort;
    return (await (await caches.open(LAGER)).match(schluessel, {ignoreSearch: true})) || netz;
  })());
});
