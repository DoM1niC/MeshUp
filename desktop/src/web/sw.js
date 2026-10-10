'use strict';
/* global __MESHUP_CACHE__, __MESHUP_SHELL__ */

/*
 * Service Worker von MeshUp im Browser – nur fürs App-Gerüst (index.html, app.js, app.css, Symbole), damit
 * sich die Seite als App installieren lässt und auch bei kurz fehlendem Netz öffnet. Erst das Netz, der
 * Zwischenspeicher nur, wenn es nicht geht: So läuft immer der aktuelle Code von der Seite. Nachrichten,
 * Bilder und Dateien vom Handy laufen über den WebSocket zum Mesh-Node und kommen hier nie vorbei – sie
 * werden nicht gespeichert.
 */
const CACHE = __MESHUP_CACHE__;
const SHELL = __MESHUP_SHELL__;

self.addEventListener('install', (event) => {
  event.waitUntil(
    caches
      .open(CACHE)
      .then((cache) => cache.addAll(SHELL))
      .then(() => self.skipWaiting()),
  );
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches
      .keys()
      // Nur alte Gerüste (meshup-web-<Prüfsumme>) – die Profilbilder (meshup-web-avatars, src/web/avatars.js) bleiben.
      .then((keys) => Promise.all(keys.filter((k) => /^meshup-web-[0-9a-f]{12}$/.test(k) && k !== CACHE).map((k) => caches.delete(k))))
      .then(() => self.clients.claim()),
  );
});

self.addEventListener('fetch', (event) => {
  const request = event.request;
  if (request.method !== 'GET') return;
  const url = new URL(request.url);
  if (url.origin !== self.location.origin) return;
  const scope = new URL(self.registration.scope);
  if (!url.pathname.startsWith(scope.pathname)) return;
  const rel = url.pathname.slice(scope.pathname.length) || 'index.html';
  const navigation = request.mode === 'navigate';
  if (!navigation && !SHELL.includes(rel)) return;
  event.respondWith(
    fetch(request)
      .then((response) => {
        if (response.ok) {
          const copy = response.clone();
          caches.open(CACHE).then((cache) => cache.put(navigation ? 'index.html' : rel, copy)).catch(() => {});
        }
        return response;
      })
      .catch(() => caches.match(navigation ? 'index.html' : rel).then((hit) => hit || Response.error())),
  );
});
