'use strict';

// Dateien zwischen Computer und Handy: Protokoll meshup-media (mit Range fürs Spulen in Videos),
// Windows-Zwischenablage (CF_HDROP) und Dateitypen. Läuft ohne Electron.
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { LocalFiles, parseDropFiles, mimeOf } = require('../src/main/files');

function tempFile(bytes) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-files-'));
  const file = path.join(dir, 'video.mp4');
  fs.writeFileSync(file, bytes);
  return file;
}

test('lokale Dateien nur über Kennungen, nicht über Pfade', async () => {
  const local = new LocalFiles();
  const file = tempFile(Buffer.from('hallo'));
  const info = await local.describe(file);
  assert.equal(info.name, 'video.mp4');
  assert.equal(info.size, 5);
  assert.equal(info.mime, 'video/mp4');
  assert.match(info.url, /^meshup-media:\/\/f\/[0-9a-f]{24}$/);
  assert.equal(local.add(file), info.token, 'dieselbe Datei behält ihre Kennung');
  assert.equal(await local.describe(path.dirname(file)), null, 'Ordner sind keine Dateien');
  const missing = await local.respond(new Request('meshup-media://f/unbekannt'));
  assert.equal(missing.status, 404);
});

test('Range-Anfragen liefern genau den Ausschnitt (Spulen im Video)', async () => {
  const bytes = Buffer.from(Array.from({ length: 1000 }, (_, i) => i % 256));
  const local = new LocalFiles();
  const { url } = await local.describe(tempFile(bytes));

  const whole = await local.respond(new Request(url));
  assert.equal(whole.status, 200);
  assert.equal(whole.headers.get('accept-ranges'), 'bytes');
  assert.deepEqual(Buffer.from(await whole.arrayBuffer()), bytes);

  const part = await local.respond(new Request(url, { headers: { Range: 'bytes=100-199' } }));
  assert.equal(part.status, 206);
  assert.equal(part.headers.get('content-range'), 'bytes 100-199/1000');
  assert.deepEqual(Buffer.from(await part.arrayBuffer()), bytes.subarray(100, 200));

  const open = await local.respond(new Request(url, { headers: { Range: 'bytes=900-' } }));
  assert.equal(open.headers.get('content-range'), 'bytes 900-999/1000');
  assert.equal((await open.arrayBuffer()).byteLength, 100);

  const tail = await local.respond(new Request(url, { headers: { Range: 'bytes=-10' } }));
  assert.deepEqual(Buffer.from(await tail.arrayBuffer()), bytes.subarray(990));

  const beyond = await local.respond(new Request(url, { headers: { Range: 'bytes=2000-' } }));
  assert.equal(beyond.status, 416);
});

test('Windows-Zwischenablage: Pfade aus CF_HDROP', () => {
  const names = 'C:\\Bilder\\Urlaub.jpg\u0000D:\\Dokumente\\Brief.pdf\u0000\u0000';
  const buf = Buffer.alloc(20 + names.length * 2);
  buf.writeUInt32LE(20, 0);
  buf.writeUInt32LE(1, 16); // breite Zeichen
  Buffer.from(names, 'utf16le').copy(buf, 20);
  assert.deepEqual(parseDropFiles(buf), ['C:\\Bilder\\Urlaub.jpg', 'D:\\Dokumente\\Brief.pdf']);
  assert.deepEqual(parseDropFiles(Buffer.alloc(4)), []);
});

test('Dateitypen nach Endung', () => {
  assert.equal(mimeOf('Foto.JPG'), 'image/jpeg');
  assert.equal(mimeOf('clip.mov'), 'video/quicktime');
  assert.equal(mimeOf('Brief.pdf'), 'application/pdf');
  assert.equal(mimeOf('ohne-endung'), 'application/octet-stream');
});
