'use strict';

// Videos vom Handy abspielen, während sie noch laden (files.js: MediaDownload, MediaStreams): Was
// gelesen wird, kommt zuerst; Range-Antworten warten auf fehlende Stücke; Abbrechen räumt auf; lädt
// das Handy die Datei selbst noch, wird gewartet. Das Handy ist eine Attrappe mit fileInfo/fileChunk
// wie DesktopApi.kt. Läuft ohne Electron.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { MediaCache, MediaDownload, MediaStreams, byteRange } = require('../src/main/files');

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const REF = { message: 'v1' };
const CHUNK = 1000;
// 10,5 Stücke – das letzte ist kürzer.
const BYTES = Buffer.from(Array.from({ length: 10500 }, (_, i) => (i * 7 + (i >> 8)) % 256));

function tempDir(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-stream-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  return dir;
}

/**
 * Handy-Attrappe: hat die ersten have Stücke (Standard: alle). hold(index) → true hält ein Stück
 * zurück, bis release() kommt; fail(index) → true lässt es scheitern.
 */
function fakePhone(bytes = BYTES, { have = null, delay = 0, hold = () => false, fail = () => false } = {}) {
  const chunks = Math.ceil(bytes.length / CHUNK);
  const gates = [];
  const phone = {
    have: have ?? chunks,
    requests: [],
    released: false,
    release() {
      phone.released = true;
      gates.splice(0).forEach((open) => open());
    },
    async request(t, params = {}) {
      phone.requests.push({ t, ...params });
      if (t === 'fileInfo') return { name: 'clip.mp4', mime: 'video/mp4', size: bytes.length, chunkSize: CHUNK, chunks, have: phone.have, complete: phone.have >= chunks, wanted: true };
      if (t === 'download') return {};
      if (t !== 'fileChunk') throw new Error('unbekannt');
      if (delay) await sleep(delay);
      if (!phone.released && hold(params.index)) await new Promise((open) => gates.push(open));
      if (fail(params.index) || params.index >= phone.have) throw new Error('Datei noch nicht vollständig');
      return { index: params.index, data: bytes.subarray(params.index * CHUNK, (params.index + 1) * CHUNK).toString('base64') };
    },
  };
  return phone;
}

const chunkRequests = (phone) => phone.requests.filter((r) => r.t === 'fileChunk').map((r) => r.index);

async function waitUntil(fn, ms = 2000) {
  const until = Date.now() + ms;
  while (!fn()) {
    if (Date.now() > until) throw new Error('Zeitüberschreitung');
    await sleep(5);
  }
}

test('Range-Kopf: Ausschnitt, offenes Ende, letzte Bytes, unerfüllbar', () => {
  assert.deepEqual(byteRange('bytes=100-199', 1000), { start: 100, end: 199 });
  assert.deepEqual(byteRange('bytes=900-', 1000), { start: 900, end: 999 });
  assert.deepEqual(byteRange('bytes=950-5000', 1000), { start: 950, end: 999 });
  assert.deepEqual(byteRange('bytes=-10', 1000), { start: 990, end: 999 });
  assert.equal(byteRange('bytes=2000-', 1000), false);
  assert.equal(byteRange(null, 1000), null);
  assert.equal(byteRange('bytes=0-', 0), null, 'leere Datei: ganz');
  assert.equal(byteRange('items=0-1', 1000), null);
});

test('gewünschte Stücke kommen zuerst, danach der Rest ab dort – am Ende liegt die ganze Datei da', async (t) => {
  const dir = tempDir(t);
  const phone = fakePhone(BYTES, { delay: 5 });
  const target = path.join(dir, 'a', 'clip.mp4');
  const dl = new MediaDownload(phone, REF, target, await phone.request('fileInfo', REF));
  const progress = [];
  dl.on('progress', (received, total) => progress.push([received, total]));
  await dl.start();
  // Die ersten drei laufen schon (0, 1, 2) – Stück 9 wird als Nächstes geholt, dann 10, dann von vorn.
  const wanted = dl.want(9);
  await wanted.promise;
  assert.equal(await dl.done, target);
  const order = chunkRequests(phone);
  assert.deepEqual(order.slice(0, 5), [0, 1, 2, 9, 10]);
  assert.deepEqual([...order].sort((a, b) => a - b), [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10], 'jedes Stück genau einmal');
  assert.deepEqual(fs.readFileSync(target), BYTES);
  assert.equal(fs.existsSync(`${target}.part`), false);
  assert.deepEqual(progress.at(-1), [BYTES.length, BYTES.length]);
  assert.equal(dl.state, 'complete');
});

test('Range-Antwort, während die Datei noch lädt: wartet nur auf die nötigen Stücke', async (t) => {
  const dir = tempDir(t);
  const events = [];
  const streams = new MediaStreams(new MediaCache(dir), (e) => events.push(e));
  // Alles außer Stück 7 hängt, bis release() kommt.
  const phone = fakePhone(BYTES, { hold: (i) => i !== 7 });
  const dl = await streams.get(phone, REF, 'clip.mp4', { wait: true });
  const url = streams.url(dl);
  assert.match(url, /^meshup-media:\/\/s\/[0-9a-f]{24}$/);

  const part = await streams.respond(new Request(url, { headers: { Range: 'bytes=7200-7999' } }));
  assert.equal(part.status, 206);
  assert.equal(part.headers.get('content-range'), `bytes 7200-7999/${BYTES.length}`);
  assert.equal(part.headers.get('accept-ranges'), 'bytes');
  assert.deepEqual(Buffer.from(await part.arrayBuffer()), BYTES.subarray(7200, 8000));
  assert.equal(dl.state, 'loading', 'abgespielt wird schon, bevor alles da ist');
  assert.equal(dl.count, 1);

  // Über eine Stückgrenze und bis zum Ende – kommt, sobald die Stücke da sind.
  const tail = streams.respond(new Request(url, { headers: { Range: 'bytes=9990-' } }));
  phone.release();
  const tailRes = await tail;
  assert.deepEqual(Buffer.from(await tailRes.arrayBuffer()), BYTES.subarray(9990));
  await dl.done;
  const file = new MediaCache(dir).file(REF, 'clip.mp4');
  assert.deepEqual(fs.readFileSync(file), BYTES);
  assert.equal(streams.isRunning(REF, 'clip.mp4'), false);
  assert.ok(events.some((e) => e.kind === 'download' && e.done && !e.failed), 'fertig gemeldet');
  assert.ok(events.filter((e) => !e.done).every((e) => e.total === BYTES.length && e.ref === REF));

  // Fertig: dieselbe Adresse liefert aus der fertigen Datei, auch ganz.
  const whole = await streams.respond(new Request(url));
  assert.equal(whole.status, 200);
  assert.deepEqual(Buffer.from(await whole.arrayBuffer()), BYTES);
  const again = await streams.respond(new Request(url, { headers: { Range: 'bytes=10-19' } }));
  assert.deepEqual(Buffer.from(await again.arrayBuffer()), BYTES.subarray(10, 20));
  assert.equal((await streams.respond(new Request('meshup-media://s/unbekannt'))).status, 404);
});

test('zwei Anfragen für dieselbe Datei teilen sich eine Übertragung', async (t) => {
  const dir = tempDir(t);
  const streams = new MediaStreams(new MediaCache(dir));
  const phone = fakePhone(BYTES, { delay: 2 });
  const [a, b] = await Promise.all([streams.get(phone, REF, 'clip.mp4', { wait: true }), streams.get(phone, REF, 'clip.mp4')]);
  assert.equal(a, b);
  assert.equal(phone.requests.filter((r) => r.t === 'fileInfo').length, 1);
  await a.done;
  assert.equal(chunkRequests(phone).length, 11);
});

test('Abbrechen: Wartende bekommen einen Fehler, die halbe Datei verschwindet', async (t) => {
  const dir = tempDir(t);
  const events = [];
  const streams = new MediaStreams(new MediaCache(dir), (e) => events.push(e));
  const phone = fakePhone(BYTES, { hold: (i) => i !== 0 });
  const dl = await streams.get(phone, REF, 'clip.mp4', { wait: true });
  await waitUntil(() => dl.count === 1);
  const res = await streams.respond(new Request(streams.url(dl), { headers: { Range: 'bytes=5000-5999' } }));
  const body = res.arrayBuffer();
  const wanted = dl.want(8);
  assert.equal(await streams.cancel(REF, 'clip.mp4'), true);
  await assert.rejects(wanted.promise, { code: 'CANCELLED' });
  await assert.rejects(dl.done, { code: 'CANCELLED' });
  await assert.rejects(body);
  assert.equal(dl.state, 'cancelled');
  await waitUntil(() => !fs.existsSync(dl.part));
  assert.equal(fs.existsSync(dl.target), false);
  assert.ok(events.some((e) => e.done && e.failed && e.cancelled));
  assert.equal(streams.isRunning(REF, 'clip.mp4'), false);
  assert.equal(await streams.cancel(REF, 'clip.mp4'), false, 'nichts mehr zu abbrechen');
  // Was danach noch vom Handy kommt, landet nirgends; ein neuer Versuch beginnt frisch.
  phone.release();
  await sleep(20);
  assert.equal(fs.existsSync(dl.part), false);
  const fresh = await streams.get(phone, REF, 'clip.mp4', { wait: true });
  assert.notEqual(fresh, dl);
  await fresh.done;
  assert.deepEqual(fs.readFileSync(fresh.target), BYTES);
});

test('Handy lädt die Datei selbst noch: ohne wait FILE_INCOMPLETE, mit wait abwarten', async (t) => {
  const dir = tempDir(t);
  const streams = new MediaStreams(new MediaCache(dir), () => {}, { retryMs: 10 });
  const phone = fakePhone(BYTES, { have: 2 });
  await assert.rejects(streams.get(phone, REF, 'clip.mp4'), { code: 'FILE_INCOMPLETE' });
  assert.ok(phone.requests.some((r) => r.t === 'download'), 'das Handy soll sie holen');
  assert.equal(streams.isRunning(REF, 'clip.mp4'), false);

  const dl = await streams.get(phone, REF, 'clip.mp4', { wait: true });
  assert.equal(dl.wait, true);
  // Vorne geht es schon: Die ersten beiden Stücke sind da.
  const first = await streams.respond(new Request(streams.url(dl), { headers: { Range: 'bytes=0-1999' } }));
  assert.deepEqual(Buffer.from(await first.arrayBuffer()), BYTES.subarray(0, 2000));
  // Das Handy bekommt nach und nach mehr.
  const timer = setInterval(() => {
    phone.have = Math.min(11, phone.have + 2);
  }, 15);
  t.after(() => clearInterval(timer));
  await dl.done;
  assert.deepEqual(fs.readFileSync(dl.target), BYTES);
  assert.ok(phone.requests.some((r) => r.t === 'fileChunk' && r.wait === true), 'neuere Apps warten dann auf das Stück');
});

test('Fehler vom Handy: nach drei Versuchen scheitert die Übertragung, Wartende erfahren es', async (t) => {
  const dir = tempDir(t);
  const events = [];
  const streams = new MediaStreams(new MediaCache(dir), (e) => events.push(e));
  const phone = fakePhone(BYTES, { fail: (i) => i === 4 });
  const dl = await streams.get(phone, REF, 'clip.mp4', { wait: true });
  const wanted = dl.want(4);
  await assert.rejects(wanted.promise, /nicht vollständig/);
  await assert.rejects(dl.done);
  assert.equal(dl.state, 'failed');
  assert.equal(chunkRequests(phone).filter((i) => i === 4).length, 3);
  assert.ok(events.some((e) => e.done && e.failed && !e.cancelled));
  assert.equal((await streams.respond(new Request(streams.url(dl)))).status, 404, 'Adresse gilt nicht mehr');
});

test('Verbindung weg: sofort Schluss statt weiter zu versuchen', async (t) => {
  const dir = tempDir(t);
  const phone = fakePhone();
  const request = phone.request;
  phone.request = (t2, params) => (t2 === 'fileChunk' ? Promise.reject(Object.assign(new Error('getrennt'), { code: 'DISCONNECTED' })) : request(t2, params));
  const dl = new MediaDownload(phone, REF, path.join(dir, 'b', 'clip.mp4'), await phone.request('fileInfo', REF), { wait: true, retryMs: 5 });
  await dl.start();
  await assert.rejects(dl.done, { code: 'DISCONNECTED' });
});

test('prune lässt Ordner laufender Übertragungen stehen', async (t) => {
  const dir = tempDir(t);
  const cache = new MediaCache(dir);
  const busy = path.dirname(cache.file(REF, 'clip.mp4'));
  fs.mkdirSync(busy, { recursive: true });
  fs.writeFileSync(path.join(busy, 'clip.mp4.part'), Buffer.alloc(10));
  const seen = [];
  const readdir = fs.promises.readdir;
  // Größe zählt nur, was nicht übersprungen wird – hier reicht: der Ordner taucht nicht auf.
  t.mock.method(fs.promises, 'readdir', async (d, opts) => {
    seen.push(d);
    return readdir(d, opts);
  });
  await cache.prune(new Set([busy]));
  assert.ok(!seen.includes(busy), 'nicht einmal angesehen');
  assert.ok(fs.existsSync(path.join(busy, 'clip.mp4.part')));
});

test('Fertig geladen: hält die Sitzung zum Handy nicht mehr fest, die Adresse gilt weiter', async (t) => {
  const dir = tempDir(t);
  const streams = new MediaStreams(new MediaCache(dir), () => {});
  const dl = await streams.get(fakePhone(), REF, 'clip.mp4', { wait: true });
  assert.ok(dl.session);
  await dl.done;
  assert.equal(dl.session, null, 'sonst bliebe jede frühere Sitzung samt Puffern im Speicher, solange die Adresse gilt');
  const r = await streams.respond(new Request(streams.url(dl)));
  assert.equal(r.status, 200);
  assert.deepEqual(Buffer.from(await r.arrayBuffer()), BYTES);
});
