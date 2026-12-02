'use strict';

/*
 * Service Worker von MeshUp im Browser – nur fürs App-Gerüst (index.html, app.js, app.css, Symbole), damit
 * sich die Seite als App installieren lässt und auch bei kurz fehlendem Netz öffnet. Erst das Netz, der
 * Zwischenspeicher nur, wenn es nicht geht: So läuft immer der aktuelle Code von der Seite. Gespeichert wird das
 * Gerüst einmal je Version (install, Cache-Name mit Prüfsumme), danach nur, was dort fehlt. Nachrichten,
 * Bilder und Dateien vom Handy laufen über den WebSocket zum Mesh-Node und kommen hier nie vorbei – sie
 * werden nicht gespeichert.
 */
const CACHE = "meshup-web-1cf46f859957";
const SHELL = ["index.html","app.js","app.css","callcodec.js","callworklet.js","emojidata.js","callmedia.js","mapview.js","storyedit.js","stickerview.js","stickertexts.js","stickerpanel.js","stickermask.js","stickereditor.js","stickers.css","qrcode.js","manifest.webmanifest","icon-192.png","icon-512.png","icon-maskable-512.png","icon.svg","fonts/roboto-latin-ext-wght-italic.woff2","fonts/roboto-latin-ext-wght-normal.woff2","fonts/roboto-latin-wght-italic.woff2","fonts/roboto-latin-wght-normal.woff2"];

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
  const key = navigation ? 'index.html' : rel;
  event.respondWith(
    fetch(request)
      .then((response) => {
        // Das Gerüst dieser Version liegt seit „install“ im Zwischenspeicher – nur Fehlendes nachtragen. Vorher schrieb jeder
        // Seitenaufruf gut 2 MB neu hinein.
        if (response.ok) {
          const copy = response.clone();
          caches
            .open(CACHE)
            .then(async (cache) => {
              if (!(await cache.match(key))) await cache.put(key, copy);
            })
            .catch(() => {});
        }
        return response;
      })
      .catch(() => caches.match(key).then((hit) => hit || Response.error())),
  );
});

/*
 * Benachrichtigung des Feeds mit Knöpfen (src/web/api.js showFeedNote): Knöpfe gibt es im Browser nur an Benachrichtigungen,
 * die über den Service Worker gezeigt werden – der Klick kommt deshalb hier an und geht an die offene Seite weiter
 * ({t: 'meshup-feed-note', action: '' | 'like' | 'reply', note}). Ohne offene Seite geschieht nichts: Die Verbindung zum
 * Handy hält nur sie.
 */
self.addEventListener('notificationclick', (event) => {
  const note = event.notification.data;
  if (!note || note.meshup !== 'feed') return;
  event.notification.close();
  event.waitUntil(
    self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then((all) => {
      const client = all.find((c) => c.id === note.client) || all[0];
      if (!client) return undefined;
      client.postMessage({ t: 'meshup-feed-note', action: event.action || '', note });
      // „Gefällt mir“ bleibt im Hintergrund; alles andere holt die Seite nach vorn.
      return event.action === 'like' ? undefined : client.focus().catch(() => undefined);
    }),
  );
});
