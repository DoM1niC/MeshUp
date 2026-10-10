'use strict';

/*
 * Service Worker von MeshUp im Browser – nur fürs App-Gerüst (index.html, app.js, app.css, Symbole), damit
 * sich die Seite als App installieren lässt und auch bei kurz fehlendem Netz öffnet. Erst das Netz, der
 * Zwischenspeicher nur, wenn es nicht geht: So läuft immer der aktuelle Code von der Seite. Nachrichten,
 * Bilder und Dateien vom Handy laufen über den WebSocket zum Mesh-Node und kommen hier nie vorbei – sie
 * werden nicht gespeichert.
 */
const CACHE = "meshup-web-08ab414b7a63";
const SHELL = ["index.html","app.js","app.css","callcodec.js","callworklet.js","manifest.webmanifest","icon-192.png","icon-512.png","icon-maskable-512.png","icon.svg","fonts/roboto-latin-ext-wght-italic.woff2","fonts/roboto-latin-ext-wght-normal.woff2","fonts/roboto-latin-wght-italic.woff2","fonts/roboto-latin-wght-normal.woff2"];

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
      .then((keys) => Promise.all(keys.filter((k) => k.startsWith('meshup-web') && k !== CACHE).map((k) => caches.delete(k))))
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
