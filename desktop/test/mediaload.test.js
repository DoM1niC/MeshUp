'use strict';

// Bilder vom Handy laden (renderer/mediaload.js): Zwischenspeicher mit Obergrenze und Freigabe, Schlange mit wenigen
// Plätzen; dazu die Ablage auf der Platte am Computer (main/files.js, CachedRequests) und Profilbilder im Browser
// (web/avatars.js).
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { UrlCache, LoadQueue, whenVisible, rehome } = require('../src/renderer/mediaload');
const { MediaCache, CachedRequests, LocalFiles, extOf } = require('../src/main/files');
const { AvatarStore } = require('../src/web/avatars');

const tick = () => new Promise((resolve) => setImmediate(resolve));

test('Zwischenspeicher: Obergrenze in Bytes, Ältestes zuerst raus, blob:-Adressen freigegeben', () => {
  const revoked = [];
  const c = new UrlCache({ maxBytes: 300, revoke: (u) => revoked.push(u) });
  c.set('a', { url: 'blob:a', size: 100 });
  c.set('b', { url: 'blob:b', size: 100 });
  c.set('c', { url: 'blob:c', size: 100 });
  assert.equal(c.bytes, 300);
  c.get('a'); // zuletzt benutzt: bleibt
  c.set('d', { url: 'blob:d', size: 100 });
  assert.deepEqual([...c.entries.keys()], ['c', 'a', 'd']);
  assert.deepEqual(revoked, ['blob:b']);
  assert.equal(c.bytes, 300);
  // Adressen ohne Blob (am Computer meshup-media:) gibt es nicht freizugeben.
  c.set('e', { url: 'meshup-media://f/1', size: 0 });
  assert.deepEqual(revoked, ['blob:b']);
});

test('Zwischenspeicher: Angezeigtes bleibt, auch über der Grenze; frei, sobald es nichts mehr zeigt', () => {
  const revoked = [];
  const shown = new Set(['blob:a']);
  const c = new UrlCache({ maxBytes: 150, revoke: (u) => revoked.push(u), inUse: (u) => shown.has(u) });
  c.set('a', { url: 'blob:a', size: 100 });
  c.set('b', { url: 'blob:b', size: 100 });
  // a wird angezeigt: b ist das Neue – über der Grenze bleiben beide, bis a frei ist.
  assert.deepEqual(revoked, []);
  shown.clear();
  c.sweep();
  assert.deepEqual(revoked, ['blob:a']);
  assert.deepEqual([...c.entries.keys()], ['b']);
});

test('Zwischenspeicher: höchstens maxEntries Einträge', () => {
  const c = new UrlCache({ maxEntries: 3 });
  for (const k of ['a', 'b', 'c', 'd', 'e']) c.set(k, { url: `meshup-media://f/${k}`, size: 0 });
  assert.deepEqual([...c.entries.keys()], ['c', 'd', 'e']);
});

test('Live-Standort: neue Fassung ersetzt die alte (freigegeben, sobald nicht mehr angezeigt)', () => {
  const revoked = [];
  const shown = new Set(['blob:pos1']);
  const c = new UrlCache({ revoke: (u) => revoked.push(u), inUse: (u) => shown.has(u) });
  c.set('m1#map', { url: 'blob:pos1', size: 50, variant: '1,1' });
  assert.equal(c.get('m1#map', '2,2'), null, 'andere Fassung zählt nicht');
  assert.equal(c.get('m1#map', '1,1').url, 'blob:pos1');
  c.set('m1#map', { url: 'blob:pos2', size: 50, variant: '2,2' });
  assert.equal(c.size, 1, 'eine Fassung je Nachricht');
  assert.equal(c.bytes, 50);
  assert.deepEqual(revoked, [], 'die alte wird noch angezeigt');
  shown.clear();
  c.sweep();
  assert.deepEqual(revoked, ['blob:pos1']);
});

test('Schlange: höchstens n zugleich, Gewünschtes vor Gescrolltem', async () => {
  const q = new LoadQueue(2);
  const started = [];
  const gates = new Map();
  const job = (name) => () =>
    new Promise((resolve) => {
      started.push(name);
      gates.set(name, resolve);
    });
  const done = [q.run(job('a')), q.run(job('b')), q.run(job('c')), q.run(job('d'), { urgent: true })];
  await tick();
  assert.deepEqual(started, ['a', 'b']);
  assert.equal(q.running, 2);
  gates.get('a')('A');
  await tick();
  await tick();
  assert.deepEqual(started, ['a', 'b', 'd'], 'urgent zieht vor');
  gates.get('b')('B');
  await tick();
  await tick();
  gates.get('d')('D');
  await tick();
  await tick();
  gates.get('c')('C');
  assert.deepEqual(await Promise.all(done), ['A', 'B', 'C', 'D']);
  assert.equal(q.running, 0);
});

test('Schlange: Fehler gehen an den Aufrufer, der Platz wird frei', async () => {
  const q = new LoadQueue(1);
  await assert.rejects(
    q.run(() => {
      throw new Error('kaputt');
    }),
    /kaputt/,
  );
  assert.equal(await q.run(() => 'weiter'), 'weiter');
});

test('whenVisible ohne IntersectionObserver (Node): gleich', () => {
  let n = 0;
  whenVisible({}, () => n++);
  assert.equal(n, 1);
});

function tempDir() {
  return fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-cached-'));
}

test('Computer: Bilder vom Handy auf der Platte – je Anfrage einmal, danach ohne Handy', async () => {
  const dir = tempDir();
  const asked = [];
  let scope = 'phoneA';
  const images = new CachedRequests(new MediaCache(dir), {
    request: async (t, params) => {
      asked.push([t, params]);
      await tick();
      return { mime: 'image/jpeg', data: Buffer.from(`${t}:${JSON.stringify(params)}`).toString('base64') };
    },
    scope: () => scope,
  });
  const [a, b] = await Promise.all([images.file('media', { message: 'm1', preview: 640 }), images.file('media', { preview: 640, message: 'm1' })]);
  assert.equal(a, b, 'gleiche Anfrage, gleiche Datei');
  assert.equal(asked.length, 1, 'gleichzeitig nur einmal gefragt');
  assert.match(a, /media\.jpg$/);
  assert.equal(fs.readFileSync(a, 'utf8'), 'media:{"message":"m1","preview":640}');
  assert.equal(await images.file('media', { message: 'm1', preview: 640 }), a);
  assert.equal(asked.length, 1, 'danach von der Platte');
  const avatar = await images.file('avatar', { avatarId: 'me_0123456789ab.jpg' });
  assert.notEqual(avatar, a);
  // Profilbilder nur mit Prüfsumme bzw. einmaligem Namen – sonst könnte sich der Inhalt unter dem Namen ändern.
  assert.equal(images.ref('avatar', { avatarId: 'anna.jpg' }), null);
  assert.ok(images.ref('avatar', { avatarId: 'm1-0123456789ab_link.jpg' }));
  // Anderes Handy: eigener Speicher.
  scope = 'phoneB';
  assert.notEqual(await images.file('media', { message: 'm1', preview: 640 }), a);
  assert.equal(asked.length, 3);
  fs.rmSync(dir, { recursive: true, force: true });
});

test('Computer: gleiche Anfragen zugleich nur einmal – auch wenn die Platte unterschiedlich schnell antwortet', async () => {
  const dir = tempDir();
  const asked = [];
  const images = new CachedRequests(new MediaCache(dir), {
    request: async (t, params) => {
      asked.push(JSON.stringify(params));
      return { mime: 'image/jpeg', data: '' };
    },
  });
  // Eine Suche kommt erst zurück, wenn die Datei längst da sein könnte – ihr Ergebnis „nichts da“ ist dann veraltet.
  const find = images.find.bind(images);
  let searches = 0;
  images.find = async (d) => {
    const hit = await find(d);
    if (++searches === 1) await new Promise((resolve) => setTimeout(resolve, 50));
    return hit;
  };
  const [a, b] = await Promise.all([images.file('media', { message: 'm1', preview: 640 }), images.file('media', { preview: 640, message: 'm1' })]);
  assert.equal(a, b);
  assert.deepEqual(asked, ['{"message":"m1","preview":640}'], 'nur einmal gefragt – mit den Angaben der ersten Anfrage');
  fs.rmSync(dir, { recursive: true, force: true });
});

test('Computer: Kartenausschnitte, Karten und Unbekanntes nicht auf die Platte', async () => {
  const images = new CachedRequests(new MediaCache(tempDir()), { request: async () => ({ mime: 'image/jpeg', data: '' }) });
  assert.equal(images.ref('media', { message: 'm1', map: true, w: 640, h: 300 }), null);
  assert.equal(images.ref('media', { message: 'm1', card: true }), null);
  assert.equal(images.ref('chats', {}), null);
  assert.equal(images.ref('media', { message: { x: 1 } }), null);
  assert.equal(images.ref('media', {}), null);
  await assert.rejects(images.file('media', { message: 'm1', map: true }), /zwischenspeicherbar/);
  assert.deepEqual(images.ref('storyMedia', { story: 's1' }), { cached: 'storyMedia', scope: '', story: 's1' });
  // Sticker (Stufe 35): das Medium einer Nachricht und gespeicherte Sticker nach ihrer SHA-256 – sonst nicht.
  assert.deepEqual(images.ref('media', { message: 'm1', sticker: true }), { cached: 'media', scope: '', message: 'm1', sticker: true });
  const id = 'ab'.repeat(32);
  assert.deepEqual(images.ref('stickerMedia', { sticker: id }), { cached: 'stickerMedia', scope: '', sticker: id });
  assert.equal(images.ref('stickerMedia', { sticker: 'fav-1' }), null);
  assert.equal(images.ref('stickerMedia', { sticker: true }), null);
  assert.equal(images.ref('stickerMedia', { id }), null, 'id ist die Nummer der Anfrage');
  assert.equal(images.ref('stickerMedia', {}), null);
});

test('Computer: Endung nach MIME-Typ (meshup-media: liefert danach aus)', () => {
  assert.equal(extOf('image/jpeg'), 'jpg');
  assert.equal(extOf('image/png; charset=binary'), 'png');
  assert.equal(extOf('audio/ogg'), 'ogg');
  assert.equal(extOf('image/x-unbekannt'), 'bin');
});

test('Computer: dieselbe Datei behält ihre Kennung, ohne alle zu durchsuchen', () => {
  const local = new LocalFiles();
  const tokens = Array.from({ length: 2000 }, (_, i) => local.add(`/tmp/bild-${i}.jpg`));
  assert.equal(new Set(tokens).size, 2000);
  assert.equal(local.add('/tmp/bild-1500.jpg'), tokens[1500]);
  assert.equal(local.path(tokens[7]), '/tmp/bild-7.jpg');
});

/** Cache Storage wie im Browser, im Speicher. */
function fakeCaches() {
  const stores = new Map();
  return {
    stores,
    async open(name) {
      if (!stores.has(name)) {
        const entries = new Map();
        stores.set(name, {
          entries,
          async match(key) {
            return entries.get(key) || undefined;
          },
          async put(key, response) {
            entries.delete(key);
            entries.set(key, new Response(await response.blob(), { headers: response.headers }));
          },
          async keys() {
            return [...entries.keys()];
          },
          async delete(key) {
            return entries.delete(key);
          },
        });
      }
      return stores.get(name);
    },
  };
}

test('Browser: Profilbilder übers Neuladen hinweg – nur mit Prüfsumme im Namen, begrenzt', async () => {
  const caches = fakeCaches();
  const store = new AvatarStore(caches, { max: 3 });
  const id = 'a1a1_0123456789ab.jpg';
  assert.equal(await store.get(id), null);
  await store.put(id, new Blob([Buffer.from('jpeg')], { type: 'image/jpeg' }));
  const again = new AvatarStore(caches, { max: 3 });
  const hit = await again.get(id);
  assert.equal(Buffer.from(await hit.arrayBuffer()).toString(), 'jpeg', 'nach dem Neuladen noch da');
  assert.equal(hit.type, 'image/jpeg');
  // Ohne Prüfsumme im Namen (etwa ein Link-Bild) nicht – der Inhalt könnte sich unter dem Namen ändern.
  await store.put('anna.jpg', new Blob([Buffer.from('x')]));
  assert.equal(await store.get('anna.jpg'), null);
  assert.equal(AvatarStore.cacheable('m1-abc_link.jpg'), false);
  // Grenze: beim Aufräumen bleiben die neuesten.
  for (let i = 0; i < 21; i++) await store.put(`p${i}_0123456789${String(i).padStart(2, '0')}.jpg`, new Blob([Buffer.from(String(i))]));
  const entries = caches.stores.get('meshup-web-avatars').entries;
  // Aufgeräumt wird beim 21. Bild (auf 3), danach kam eins dazu.
  assert.equal(entries.size, 4, [...entries.keys()].join(' '));
  assert.ok(entries.has('avatars/p20_012345678920.jpg'), 'das neueste bleibt');
  // Ohne Cache Storage: einfach nichts.
  const none = new AvatarStore(null);
  await none.put(id, new Blob([Buffer.from('x')]));
  assert.equal(await none.get(id), null);
});

test('Browser: Dateien im Speicher höchstens 128 MiB, große nach dem Speichern gleich frei (außer sie spielen)', () => {
  const files = require('../src/web/files');
  assert.equal(files.CACHE_LIMIT, 128 * 1024 * 1024);
  const cache = new files.MediaCache(64 * 1024 * 1024);
  const big = new Blob([new Uint8Array(files.RELEASE_FROM)]);
  const small = new Blob([new Uint8Array(1000)]);
  const a = cache.put({ message: 'a' }, 'a.mp4', big);
  cache.put({ message: 'b' }, 'b.txt', small);
  assert.equal(cache.release({ message: 'b' }, 'b.txt', { inUse: () => false }), false, 'kleine bleiben');
  assert.equal(cache.release({ message: 'a' }, 'a.mp4', { inUse: (url) => url === a.url }), false, 'spielt gerade');
  assert.equal(cache.release({ message: 'a' }, 'a.mp4', { inUse: () => false }), true);
  assert.equal(cache.get({ message: 'a' }, 'a.mp4'), null);
  assert.equal(cache.total, 1000);
});

test('Abgemeldet bzw. anderes Handy: Zwischenspeicher sofort leer, späte Antworten landen nicht mehr auf der Platte, Kennungen weg', async () => {
  const { MediaStreams } = require('../src/main/files');
  const parent = tempDir();
  const dir = path.join(parent, 'media-cache');
  const cache = new MediaCache(dir);
  let release = null;
  const images = new CachedRequests(cache, {
    request: async () => {
      await new Promise((r) => (release = r));
      return { mime: 'image/jpeg', data: Buffer.from('altes konto').toString('base64') };
    },
    scope: () => 'phoneA',
  });
  // Schon gespeichert: ein Bild und eine Datei des bisherigen Kontos.
  const kept = new CachedRequests(cache, { request: async () => ({ mime: 'image/jpeg', data: Buffer.from('foto').toString('base64') }), scope: () => 'phoneA' });
  const photo = await kept.file('media', { message: 'm1' });
  const doc = cache.file({ message: 'm2' }, 'vertrag.pdf');
  fs.mkdirSync(path.dirname(doc), { recursive: true });
  fs.writeFileSync(doc, 'geheim');
  const local = new LocalFiles();
  const token = local.add(photo);
  // Eine Anfrage ist noch unterwegs, als abgemeldet wird.
  const late = images.file('media', { message: 'm3' });
  late.catch(() => {});
  while (!release) await tick();
  images.reset();
  local.clear();
  const cleared = cache.clear();
  // Sofort – noch bevor das Löschen fertig ist – findet niemand mehr etwas.
  assert.equal(fs.existsSync(photo), false);
  assert.equal(fs.existsSync(doc), false);
  assert.equal(local.path(token), null);
  assert.equal((await local.respond(new Request(local.url(token)))).status, 404);
  await cleared;
  assert.deepEqual(fs.readdirSync(parent), [], 'weder der Ordner noch ein zur Seite geräumter Rest');
  release();
  await assert.rejects(late, (e) => e.code === 'CANCELLED');
  assert.equal(fs.existsSync(dir), false, 'die späte Antwort des alten Kontos wurde nicht gespeichert');
  // Danach geht es normal weiter (neues Handy): frischer Ordner.
  const fresh = new CachedRequests(cache, { request: async () => ({ mime: 'image/png', data: Buffer.from('neu').toString('base64') }), scope: () => 'phoneB' });
  assert.equal(fs.readFileSync(await fresh.file('media', { message: 'm1' }), 'utf8'), 'neu');
  // Reste eines unterbrochenen Löschens räumt der nächste Start weg; ein leerer bzw. fehlender Ordner ist kein Fehler.
  fs.mkdirSync(`${dir}.trash-1-abcd/x`, { recursive: true });
  fs.writeFileSync(`${dir}.trash-1-abcd/x/media.jpg`, 'rest');
  await cache.sweepTrash();
  assert.deepEqual(fs.readdirSync(parent), ['media-cache']);
  await new MediaCache(path.join(parent, 'gibt-es-nicht')).clear();
  // Laufende Übertragungen: abgebrochen, ihre Adressen führen nirgends mehr hin.
  const streams = new MediaStreams(cache);
  const phone = { request: async (t) => (t === 'fileInfo' ? { size: 3000, chunkSize: 1000, chunks: 3, complete: true } : new Promise(() => {})) };
  const dl = await streams.get(phone, { message: 'v1' }, 'clip.mp4');
  const url = streams.url(dl);
  streams.reset();
  assert.equal(dl.state, 'cancelled');
  assert.equal((await streams.respond(new Request(url))).status, 404);
  assert.equal(streams.isRunning({ message: 'v1' }, 'clip.mp4'), false);
});

test('Browser: gemerkte Profilbilder gehen, wenn ein anderes Handy gekoppelt wird', async () => {
  const caches = fakeCaches();
  caches.delete = async (name) => caches.stores.delete(name);
  const store = new AvatarStore(caches);
  const id = 'a1a1_0123456789ab.jpg';
  await store.put(id, new Blob([Buffer.from('jpeg')], { type: 'image/jpeg' }));
  assert.ok(await store.get(id));
  await store.clear();
  assert.equal(await store.get(id), null);
  assert.equal(await new AvatarStore(caches).get(id), null, 'auch nach dem Neuladen nicht mehr');
  // Danach lässt sich wieder merken (neues Konto); ohne Cache Storage kein Fehler.
  await store.put(id, new Blob([Buffer.from('neu')]));
  assert.equal(Buffer.from(await (await store.get(id)).arrayBuffer()).toString(), 'neu');
  await new AvatarStore(null).clear();
});

/** Müllabfuhr anstoßen, ohne Node dafür anders zu starten. */
async function collect() {
  require('node:v8').setFlagsFromString('--expose-gc');
  const gc = require('node:vm').runInNewContext('gc');
  for (let i = 0; i < 3; i++) {
    await tick();
    gc();
  }
}

test('whenVisible: was nie zu sehen war, bleibt nicht im Speicher; mit einer neuen Liste zieht das Wartende um', async (t) => {
  // Attrappe des Beobachters: hält seine Ziele wie der Browser nur schwach.
  const made = [];
  class Observer {
    constructor(cb, options) {
      Object.assign(this, { cb, root: options.root, targets: new WeakSet() });
      made.push(this);
    }
    observe(el) {
      this.targets.add(el);
    }
    unobserve(el) {
      this.targets.delete(el);
    }
    disconnect() {
      this.targets = new WeakSet();
    }
    show(el) {
      this.cb([{ target: el, isIntersecting: true }]);
    }
  }
  global.IntersectionObserver = Observer;
  t.after(() => delete global.IntersectionObserver);

  // Im Fenster und in einer Liste: neu gezeichnet, bevor es je zu sehen war.
  const list = { id: 'liste' };
  const gone = [null, list].map((root) => {
    const el = { id: 'weg' };
    whenVisible(el, () => assert.fail('war nie zu sehen'), root);
    return new WeakRef(el);
  });
  await collect();
  assert.deepEqual(gone.map((ref) => ref.deref()), [undefined, undefined]);

  const seen = [];
  const el = { id: 'fenster' };
  const row = { id: 'zeile' };
  whenVisible(el, () => seen.push('fenster'));
  whenVisible(row, () => seen.push('zeile 1'), list);
  whenVisible(row, () => seen.push('zeile 2'), list);
  made.find((o) => !o.root).show(el);
  assert.deepEqual(seen, ['fenster']);
  const next = { id: 'neu' };
  rehome(list, next);
  const io = made.find((o) => o.root === next);
  assert.ok(io.targets.has(row));
  io.show(row);
  assert.deepEqual(seen, ['fenster', 'zeile 1', 'zeile 2']);
  assert.ok(!io.targets.has(row));
});
