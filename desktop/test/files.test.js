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

test('Dateinamen vom Handy: ein harmloser Name im Zielordner – nie der Ordner selbst oder der darüber', () => {
  const { MediaCache, safeFileName } = require('../src/main/files');
  assert.equal(safeFileName('Urlaub.jpg'), 'Urlaub.jpg');
  assert.equal(safeFileName('../../etc/passwd'), '.._.._etc_passwd');
  assert.equal(safeFileName('a\\b:c\u0000d'), 'a_b_c_d');
  for (const dots of ['.', '..', '...']) assert.equal(safeFileName(dots), 'file', `„${dots}“ ist kein Dateiname`);
  assert.equal(safeFileName(''), 'file');
  assert.equal(safeFileName(null), 'file');
  // Schreibrichtung umkehren (aus „Rechnung…fdp.exe“ würde „Rechnungexe.pdf“): weg damit. Arabische und hebräische Namen bleiben.
  assert.equal(safeFileName('Rechnung\u202efdp.exe'), 'Rechnung_fdp.exe');
  for (const c of ['\u202a', '\u202b', '\u202c', '\u202d', '\u202e', '\u2066', '\u2067', '\u2068', '\u2069', '\u0085']) assert.equal(safeFileName(`a${c}b.pdf`), 'a_b.pdf');
  assert.equal(safeFileName('\u200fملف.pdf'), '\u200fملف.pdf');
  assert.equal(safeFileName('x'.repeat(300)).length, 120);
  // Gekürzt wird vor der Endung, nie mitten in einem Emoji und immer so, dass das Dateisystem den Namen nimmt.
  const long = safeFileName(`${'x'.repeat(300)}.pdf`);
  assert.equal(long.length, 120);
  assert.ok(long.endsWith('x.pdf'));
  const emoji = safeFileName(`${'😀'.repeat(100)}.jpeg`);
  assert.ok(Buffer.byteLength(emoji) <= 200 && emoji.endsWith('😀.jpeg'), emoji);
  assert.ok(emoji.isWellFormed());
  assert.ok(Buffer.byteLength(safeFileName('ü'.repeat(119))) <= 200);
  const cache = new MediaCache(path.join(os.tmpdir(), 'meshup-cache-test'));
  for (const name of ['..', '.', '../x', 'ok.pdf']) {
    const file = cache.file({ message: 'm1' }, name);
    assert.equal(path.dirname(path.dirname(file)), cache.dir, `„${name}“ bleibt im Ordner der Nachricht`);
    assert.notEqual(path.basename(file), '..');
  }
});

test('„Öffnen“ startet keine Programme, Skripte oder Verknüpfungen', () => {
  const { runsOnOpen } = require('../src/main/files');
  for (const name of ['Rechnung.pdf.exe', 'foto.jpg.SCR', 'start.bat', 'x.lnk', 'setup.msi', 'a.ps1', 'b.vbs', 'c.js', 'tool.jar', 'x.desktop', 'run.sh', 'App.AppImage', 'x.command', 'paket.deb', 'bild.dmg', 'x.msu', 'x.wsb', 'x.rdp', 'x.iqy', 'x.slk', 'x.xbap', 'x.theme', 'x.themepack', 'x.ahk', 'x.flatpakref', 'x.flatpakrepo']) {
    assert.equal(runsOnOpen(name), true, name);
  }
  // Windows übergeht Punkte und Leerzeichen am Ende des Namens.
  assert.equal(runsOnOpen('Rechnung.exe.'), true);
  assert.equal(runsOnOpen('Rechnung.exe . '), true);
  for (const name of ['Rechnung.pdf', 'foto.jpg', 'video.mp4', 'brief.docx', 'tabelle.xlsx', 'notiz.txt', 'archiv.zip', 'exe', 'ohne-endung', '', null, 'kontakt.vcf']) {
    assert.equal(runsOnOpen(name), false, String(name));
  }
});

test('download: scheitert die Übertragung, bleibt keine halbe Datei („….part“) im Zielordner', async () => {
  const { download } = require('../src/main/files');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-dl-'));
  const target = path.join(dir, 'video.mp4');
  const chunk = Buffer.alloc(1000, 7);
  const info = { complete: true, size: 5000, chunkSize: 1000, chunks: 5 };
  const session = (failAt) => ({
    asked: [],
    async request(t, params) {
      if (t === 'fileInfo') return info;
      this.asked.push(params.index);
      if (params.index === failAt) throw Object.assign(new Error('Verbindung zum Handy getrennt'), { code: 'DISCONNECTED' });
      return { data: chunk.toString('base64') };
    },
  });
  const broken = session(2);
  await assert.rejects(download(broken, { message: 'm1' }, target), /getrennt/);
  assert.deepEqual(fs.readdirSync(dir), [], 'weder Datei noch „.part“');
  assert.ok(broken.asked.length < 5 || !broken.asked.includes(4), 'nach dem Fehler holt niemand weiter');
  // Zu wenig Bytes (ein Stück kürzer als angekündigt): ebenfalls nichts zurücklassen.
  const short = { asked: [], request: async (t) => (t === 'fileInfo' ? info : { data: chunk.subarray(0, 10).toString('base64') }) };
  await assert.rejects(download(short, { message: 'm1' }, target), /unvollständig/);
  assert.deepEqual(fs.readdirSync(dir), []);
  // Und wenn alles kommt: die fertige Datei, ohne „.part“.
  const seen = [];
  await download(session(-1), { message: 'm1' }, target, (received, total) => seen.push([received, total]));
  assert.deepEqual(fs.readdirSync(dir), ['video.mp4']);
  assert.equal(fs.statSync(target).size, 5000);
  assert.deepEqual(seen.at(-1), [5000, 5000]);
});
