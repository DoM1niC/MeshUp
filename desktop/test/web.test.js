'use strict';

/* MeshUp im Browser (src/web): Gerätename, Anrufe nur mit passenden Schnittstellen, Entwürfe, der Web-Build. */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');

function memoryStorage() {
  const m = new Map();
  return {
    getItem: (k) => (m.has(k) ? m.get(k) : null),
    setItem: (k, v) => m.set(k, String(v)),
    removeItem: (k) => m.delete(k),
    clear: () => m.clear(),
    get length() {
      return m.size;
    },
  };
}

test('Gerätename fürs Handy: Browser und System', () => {
  const { browserName } = require('../src/web/api');
  const ua = (s) => ({ userAgent: s });
  assert.equal(browserName(ua('Mozilla/5.0 (X11; Linux x86_64; rv:143.0) Gecko/20100101 Firefox/143.0')), 'Browser (Firefox, Linux)');
  assert.equal(browserName(ua('Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36')), 'Browser (Chrome, Windows)');
  assert.equal(browserName(ua('Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36 Edg/141.0.0.0')), 'Browser (Edge, Windows)');
  assert.equal(browserName(ua('Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15')), 'Browser (Safari, macOS)');
  assert.equal(browserName(ua('Mozilla/5.0 (Linux; Android 16) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0 Mobile Safari/537.36')), 'Browser (Chrome, Android)');
  assert.equal(browserName({ userAgent: 'Mozilla/5.0 Chrome/141', userAgentData: { brands: [{ brand: 'Brave' }], platform: 'Linux' } }), 'Browser (Brave, Linux)');
  assert.equal(browserName({ userAgent: '' }), 'Browser (?)');
});

test('Anrufe im Browser nur mit AudioWorklet, WebCodecs und MediaStreamTrackProcessor', () => {
  const { callsSupported } = require('../src/web/api');
  const fn = function () {};
  const all = { AudioWorkletNode: fn, VideoEncoder: fn, VideoDecoder: fn, MediaStreamTrackProcessor: fn, navigator: { mediaDevices: { getUserMedia: fn } } };
  assert.ok(callsSupported(all), 'Chrome, Edge, Brave');
  assert.ok(!callsSupported({ ...all, MediaStreamTrackProcessor: undefined }), 'Firefox: kein MediaStreamTrackProcessor im Fenster');
  assert.ok(!callsSupported({ ...all, VideoEncoder: undefined }));
  assert.ok(!callsSupported({ ...all, navigator: {} }), 'ohne getUserMedia (kein sicherer Kontext)');
});

test('Entwürfe überstehen das Neuladen (localStorage), leere fallen weg', async () => {
  globalThis.localStorage = memoryStorage();
  try {
    const { DraftMap } = require('../src/web/api');
    const a = new DraftMap();
    a.set('c1', 'Hallo');
    a.set('c2', 'Welt');
    a.set('c2', '');
    a.delete('c3');
    await new Promise((r) => setTimeout(r, 350));
    const b = new DraftMap();
    assert.deepEqual([...b.entries()], [['c1', 'Hallo']]);
    b.delete('c1');
    await new Promise((r) => setTimeout(r, 350));
    assert.equal(new DraftMap().size, 0);
    // Anderes Handy gekoppelt: alle Entwürfe sofort weg – auch ein Speichern, das noch wartet, schreibt sie nicht zurück.
    const c = new DraftMap();
    c.set('c9', 'vom alten Konto');
    await new Promise((r) => setTimeout(r, 350));
    c.set('c10', 'noch nicht gespeichert');
    c.clear();
    assert.equal(c.size, 0);
    assert.equal(globalThis.localStorage.getItem('meshup.drafts'), null);
    await new Promise((r) => setTimeout(r, 350));
    assert.equal(new DraftMap().size, 0);
  } finally {
    delete globalThis.localStorage;
  }
});

test('Web-Build: alles selbst gehostet, keine Inline-Skripte, Oberfläche in der Reihenfolge von Electron', async () => {
  const { build, appScripts, LAZY } = require('../tools/build-web');
  const out = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-web-'));
  fs.writeFileSync(path.join(out, 'README.md'), 'bleibt');
  fs.writeFileSync(path.join(out, 'alt.js'), 'weg');
  const r = await build({ out, relay: 'wss://mesh-node1.3xd.eu/ws', quiet: true });
  const files = fs.readdirSync(out).sort();
  for (const f of ['index.html', 'app.js', 'app.css', 'callcodec.js', 'callworklet.js', 'sw.js', 'manifest.webmanifest', 'icon-192.png', 'icon-512.png', 'icon.svg', 'README.md', 'emojidata.js', 'callmedia.js', 'mapview.js', 'qrcode.js']) assert.ok(files.includes(f), f);
  assert.ok(!files.some((f) => /\.(br|gz)$/.test(f)), 'ohne precompress keine Fassungen');
  assert.ok(!files.includes('alt.js'), 'alte Dateien weg');
  assert.equal(fs.readFileSync(path.join(out, 'README.md'), 'utf8'), 'bleibt');

  const html = fs.readFileSync(path.join(out, 'index.html'), 'utf8');
  assert.ok(!/<script>|<script [^>]*>[^<]+<\/script>/.test(html), 'keine Inline-Skripte');
  assert.ok(!/https?:\/\//.test(html.replace(/<meta name="description"[^>]*>/, '')), 'keine fremden Ressourcen');
  assert.match(html, /<script src="app.js"><\/script>/);

  const app = fs.readFileSync(path.join(out, 'app.js'), 'utf8');
  assert.ok(app.includes('"wss://mesh-node1.3xd.eu/ws"'), 'Mesh-Node beim Bauen festgelegt');
  assert.ok(!/require\("node:|require\('node:/.test(app), 'kein Node im Browser');
  const order = appScripts().map((f) => app.indexOf(`// ---- src/renderer/${f} ----`));
  assert.ok(order.every((pos, i) => pos > 0 && (i === 0 || pos > order[i - 1])), 'Reihenfolge wie index.html');
  assert.ok(app.indexOf('window.meshup = client.api') < order[0], 'window.meshup vor der Oberfläche');
  // Nachgeladen statt beim Start (renderer/lazy.js): Emoji-Daten, Ton und Bild der Anrufe, Karte, QR-Code.
  for (const [chunk, parts] of Object.entries(LAZY)) {
    const text = fs.readFileSync(path.join(out, chunk), 'utf8');
    for (const f of parts) {
      assert.ok(!app.includes(`// ---- src/renderer/${f} ----`), `${f} nicht in app.js`);
      assert.ok(text.includes(`// ---- src/renderer/${f} ----`), `${f} in ${chunk}`);
    }
  }
  assert.ok(!app.includes('// ---- src/renderer/callcodec.js ----'), 'callcodec.js nur einmal (eigene Datei)');
  assert.ok(!app.includes('// ---- src/renderer/proxy.js ----') && !files.includes('proxy.js'), 'Proxy gibt es nur am Computer');
  assert.ok(!/node_modules\/qrcode\//.test(app) && fs.readFileSync(path.join(out, 'qrcode.js'), 'utf8').includes('MeshQrCode'), 'QR-Code nachgeladen');
  assert.ok(!/node_modules\/@noble\/curves\/(ed25519|abstract\/edwards|abstract\/frost)\.js/.test(app), 'nur X25519 aus @noble/curves');
  // Sticker (Stufe 35): Auswahl, Editor, ONNX Runtime, lottie-web und die Modelle nur nachgeladen, selbst gehostet.
  assert.ok(!/const MeshStickerPanel|const MeshStickerEditor|const MeshStickerView|MeshStickerMask = api|sticker_fav_add/.test(app), 'Sticker-Teile und ihre Texte nicht im Start');
  for (const f of ['stickers.css', 'vendor/ort/ort.wasm.min.js', 'vendor/ort/ort-wasm-simd-threaded.mjs', 'vendor/ort/ort-wasm-simd-threaded.wasm', 'vendor/lottie_light.min.js', 'vendor/ort/LICENSE.txt', 'models/NOTICE.txt']) {
    assert.ok(fs.existsSync(path.join(out, f)), f);
  }
  const { MODELS } = require('../src/renderer/stickermask');
  for (const m of Object.values(MODELS)) assert.ok(fs.statSync(path.join(out, m.file)).size > 1e6, m.file);

  const sw = fs.readFileSync(path.join(out, 'sw.js'), 'utf8');
  assert.ok(sw.includes(`const CACHE = "${r.cacheName}";`));
  assert.ok(/const SHELL = \[.*"index.html".*"app.js".*\];/.test(sw));
  const shell = JSON.parse(/const SHELL = (\[.*\]);/.exec(sw)[1]);
  assert.ok(shell.includes('stickereditor.js') && shell.includes('stickers.css'), 'kleine Sticker-Teile offline da');
  assert.ok(!shell.some((f) => /\.(wasm|onnx)$|^vendor\//.test(f)), 'WASM, Modelle und fremde Bibliotheken nicht im Gerüst (nicht jeder braucht sie)');
  assert.ok(!sw.includes('__MESHUP_'), 'Platzhalter ersetzt');
  assert.ok(sw.includes("addEventListener('notificationclick'") && sw.includes("t: 'meshup-feed-note'"), 'Knöpfe an Feed-Benachrichtigungen');
  const manifest = JSON.parse(fs.readFileSync(path.join(out, 'manifest.webmanifest'), 'utf8'));
  assert.equal(manifest.display, 'standalone');
  assert.ok(manifest.icons.some((i) => i.purpose === 'maskable'));
  fs.rmSync(out, { recursive: true, force: true });
});

test('Dateinamen beim Speichern im Browser: keine Zeichen, die die Schreibrichtung umkehren', () => {
  const { downloadName } = require('../src/web/files');
  assert.equal(downloadName('Rechnung\u202efdp.exe'), 'Rechnung_fdp.exe');
  assert.equal(downloadName('Urlaub.jpg'), 'Urlaub.jpg');
});

test('Dateispeicher im Browser: Gesendetes bzw. Verworfenes wird freigegeben – Datei und blob:-Adresse', (t) => {
  const { LocalFiles } = require('../src/web/files');
  const revoked = [];
  t.mock.method(URL, 'revokeObjectURL', (url) => revoked.push(url));
  const files = new LocalFiles();
  const a = files.describe(new File(['a'], 'a.txt', { type: 'text/plain' }));
  const b = files.describe(new File(['b'], 'b.txt', { type: 'text/plain' }));
  files.release([a.token, a.token, 'unbekannt', null]);
  assert.equal(files.file(a.token), null);
  assert.deepEqual(revoked, [a.url]);
  assert.equal(files.file(b.token).name, 'b.txt', 'die andere bleibt');
  files.release(undefined);
  assert.equal(files.files.size, 1);
});
