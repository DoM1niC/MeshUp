'use strict';
// Tests für site/server.js: node --test site/test/
// Startet den Server auf einem Zufallsport über einer Test-Wurzel und spricht ihn mit rohen
// HTTP-Anfragen an (fetch würde Pfade normalisieren und selbst entpacken).

const { test, before, after } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const http = require('node:http');
const zlib = require('node:zlib');
const { createServer, chooseEncoding } = require('../server.js');

let dir;
let outside;
let server;
let port;
const logs = [];

function put(rel, content) {
  const p = path.join(dir, rel);
  fs.mkdirSync(path.dirname(p), { recursive: true });
  fs.writeFileSync(p, content);
}

function request(method, rawPath, headers = {}) {
  return new Promise((resolve, reject) => {
    const req = http.request({ host: '127.0.0.1', port, method, path: rawPath, headers }, (res) => {
      const chunks = [];
      res.on('data', (c) => chunks.push(c));
      res.on('end', () => resolve({ status: res.statusCode, headers: res.headers, body: Buffer.concat(chunks) }));
    });
    req.on('error', reject);
    req.end();
  });
}

const INDEX = `<!doctype html><title>Startseite</title>${'<p>MeshUp</p>'.repeat(200)}`;
const CSS = 'body{color:#0078d4}'.repeat(100);
const SECRET = 'geheim: nicht ausliefern';

before(async () => {
  dir = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-site-test-'));
  outside = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-site-outside-'));
  fs.writeFileSync(path.join(outside, 'passwd'), SECRET);
  put('index.html', INDEX);
  put('en/index.html', '<!doctype html><title>Home</title>');
  put('impressum.html', '<!doctype html><title>Impressum</title>');
  put('404.html', '<!doctype html><title>Nicht gefunden</title>');
  put('post.html', '<!doctype html><title>Beitrag im Feed</title>');
  put('assets/css/site.css', CSS);
  put('assets/js/site.js', 'console.log(1);'.repeat(40));
  put('assets/img/a.webp', Buffer.from('RIFF\x10\x00\x00\x00WEBPVP8 '));
  put('assets/img/b.png', Buffer.from([0x89, 0x50, 0x4e, 0x47]));
  put('favicon.svg', `<svg xmlns="http://www.w3.org/2000/svg">${' '.repeat(300)}</svg>`);
  put('favicon.ico', Buffer.alloc(400, 1));
  put('robots.txt', 'User-agent: *\n');
  put('sitemap.xml', '<?xml version="1.0"?><urlset/>');
  put('site.webmanifest', '{"name":"MeshUp"}');
  put('fonts/x.woff2', Buffer.from('wOF2'));
  put('web/index.html', '<!doctype html><title>Web</title>');
  put('web/app.js', 'console.log("web");'.repeat(30));
  put('.env', SECRET);
  put('assets/.hidden', SECRET);
  put('server.js', SECRET);
  put('deploy/install.sh', SECRET);
  put('test/x.test.js', SECRET);
  put('README.md', SECRET);
  fs.symlinkSync(path.join(outside, 'passwd'), path.join(dir, 'link.txt'));
  server = createServer({ root: dir, log: (line) => logs.push(line) });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  port = server.address().port;
});

after(async () => {
  await new Promise((resolve) => server.close(resolve));
  fs.rmSync(dir, { recursive: true, force: true });
  fs.rmSync(outside, { recursive: true, force: true });
});

test('Startseite: 200, HTML, Sicherheits-Header, no-cache mit ETag', async () => {
  const r = await request('GET', '/');
  assert.equal(r.status, 200);
  assert.equal(r.headers['content-type'], 'text/html; charset=utf-8');
  assert.equal(r.body.toString(), INDEX);
  assert.equal(r.headers['cache-control'], 'no-cache');
  // Aus dem Inhalt (SHA-256, base64url) – nicht aus Größe und Zeit.
  assert.match(r.headers.etag, /^W\/"[\w-]{22}"$/);
  assert.ok(r.headers['last-modified']);
  assert.match(r.headers['content-security-policy'], /default-src 'none'/);
  assert.doesNotMatch(r.headers['content-security-policy'], /https?:|\*/);
  assert.equal(r.headers['x-content-type-options'], 'nosniff');
  assert.equal(r.headers['referrer-policy'], 'no-referrer');
  assert.equal(r.headers['x-frame-options'], 'DENY');
  assert.equal(r.headers['strict-transport-security'], undefined, 'HSTS setzt der Router');
});

test('Verzeichnis ohne Schrägstrich → 301, mit → index.html; ohne Endung → .html', async () => {
  const r = await request('GET', '/en?x=1');
  assert.equal(r.status, 301);
  assert.equal(r.headers.location, '/en/?x=1');
  const en = await request('GET', '/en/');
  assert.equal(en.status, 200);
  assert.match(en.body.toString(), /<title>Home<\/title>/);
  const imp = await request('GET', '/impressum');
  assert.equal(imp.status, 200);
  assert.match(imp.body.toString(), /Impressum/);
});

test('MIME-Typen', async () => {
  const expect = {
    '/assets/css/site.css': 'text/css; charset=utf-8',
    '/assets/js/site.js': 'text/javascript; charset=utf-8',
    '/assets/img/a.webp': 'image/webp',
    '/assets/img/b.png': 'image/png',
    '/favicon.svg': 'image/svg+xml; charset=utf-8',
    '/favicon.ico': 'image/x-icon',
    '/robots.txt': 'text/plain; charset=utf-8',
    '/sitemap.xml': 'application/xml; charset=utf-8',
    '/site.webmanifest': 'application/manifest+json; charset=utf-8',
    '/fonts/x.woff2': 'font/woff2',
  };
  for (const [p, type] of Object.entries(expect)) {
    const r = await request('GET', p);
    assert.equal(r.status, 200, p);
    assert.equal(r.headers['content-type'], type, p);
  }
});

test('Bilder fremd einbettbar (og:image, Favicon), Seiten und Skripte nur same-origin', async () => {
  for (const p of ['/assets/img/b.png', '/assets/img/a.webp', '/favicon.ico', '/favicon.svg']) {
    const r = await request('GET', p);
    assert.equal(r.headers['cross-origin-resource-policy'], 'cross-origin', p);
  }
  for (const p of ['/', '/assets/js/site.js', '/assets/css/site.css', '/nicht-da']) {
    const r = await request('GET', p);
    assert.equal(r.headers['cross-origin-resource-policy'], 'same-origin', p);
  }
});

test('Cache-Control: ?v= unveränderlich, sonst ein Tag', async () => {
  const v = await request('GET', '/assets/css/site.css?v=0123456789');
  assert.equal(v.headers['cache-control'], 'public, max-age=31536000, immutable');
  const plain = await request('GET', '/assets/img/a.webp');
  assert.match(plain.headers['cache-control'], /max-age=86400/);
  const html = await request('GET', '/index.html?v=1');
  assert.equal(html.headers['cache-control'], 'no-cache', 'HTML nie unveränderlich');
});

test('Geteilter Feed-Beitrag /p/<Konto>/<ID> → Erklärseite, sonst 404', async () => {
  const r = await request('GET', `/p/${'ab'.repeat(32)}/6f1c2d3e-0000-4000-8000-000000000001`);
  assert.equal(r.status, 200);
  assert.equal(r.headers['content-type'], 'text/html; charset=utf-8');
  assert.match(r.body.toString(), /Beitrag im Feed/);
  for (const p of ['/p/', '/p/kurz/x', `/p/${'ab'.repeat(32)}`, `/p/${'AB'.repeat(32)}/x`, `/p/${'ab'.repeat(32)}/x/y`]) {
    assert.equal((await request('GET', p)).status, 404, p);
  }
});

test('Unbekannte Adresse → 404 mit eigener Seite', async () => {
  const r = await request('GET', '/gibt/es/nicht');
  assert.equal(r.status, 404);
  assert.equal(r.headers['content-type'], 'text/html; charset=utf-8');
  assert.match(r.body.toString(), /Nicht gefunden/);
  assert.equal(r.headers['cache-control'], 'no-cache');
});

test('Path-Traversal, versteckte und gesperrte Dateien werden nicht ausgeliefert', async () => {
  const attempts = [
    '/../../../../etc/passwd',
    '/..%2f..%2f..%2fetc%2fpasswd',
    '/%2e%2e/%2e%2e/%2e%2e/etc/passwd',
    '/assets/../../server.js',
    '/assets/..%5c..%5cserver.js',
    '/%2e%2e%5cserver.js',
    '/.env',
    '/assets/.hidden',
    '/%2eenv',
    '/server.js',
    '/deploy/install.sh',
    '/test/x.test.js',
    '/README.md',
    '/link.txt',
    '/%00',
    '/index.html%00.txt',
    '/%E0%A4%A',
  ];
  for (const p of attempts) {
    const r = await request('GET', p);
    assert.ok(r.status === 400 || r.status === 404, `${p} → ${r.status}`);
    assert.ok(!r.body.toString().includes(SECRET), `${p} lieferte Geheimes`);
  }
});

test('304 bei passendem ETag oder Last-Modified', async () => {
  const first = await request('GET', '/assets/css/site.css');
  const etag = first.headers.etag;
  const r = await request('GET', '/assets/css/site.css', { 'If-None-Match': etag });
  assert.equal(r.status, 304);
  assert.equal(r.body.length, 0);
  assert.equal(r.headers.etag, etag);
  const r2 = await request('GET', '/assets/css/site.css', { 'If-Modified-Since': first.headers['last-modified'] });
  assert.equal(r2.status, 304);
  const r3 = await request('GET', '/assets/css/site.css', { 'If-None-Match': 'W/"anders"' });
  assert.equal(r3.status, 200);
});

test('gzip und brotli nach Accept-Encoding, Vary gesetzt', async () => {
  const gz = await request('GET', '/assets/css/site.css', { 'Accept-Encoding': 'gzip' });
  assert.equal(gz.headers['content-encoding'], 'gzip');
  assert.equal(gz.headers.vary, 'Accept-Encoding');
  assert.equal(zlib.gunzipSync(gz.body).toString(), CSS);
  assert.ok(gz.body.length < CSS.length);
  assert.equal(Number(gz.headers['content-length']), gz.body.length);

  const br = await request('GET', '/', { 'Accept-Encoding': 'gzip, deflate, br' });
  assert.equal(br.headers['content-encoding'], 'br');
  assert.equal(zlib.brotliDecompressSync(br.body).toString(), INDEX);

  const none = await request('GET', '/assets/css/site.css');
  assert.equal(none.headers['content-encoding'], undefined);
  assert.equal(none.body.toString(), CSS);

  const noBr = await request('GET', '/assets/css/site.css', { 'Accept-Encoding': 'br;q=0, gzip' });
  assert.equal(noBr.headers['content-encoding'], 'gzip');

  const img = await request('GET', '/assets/img/a.webp', { 'Accept-Encoding': 'gzip, br' });
  assert.equal(img.headers['content-encoding'], undefined, 'Bilder nicht komprimieren');
});

test('Vorkomprimiert (.br/.gz neben der Datei): ausgeliefert statt selbst zu komprimieren, nur wenn nicht älter', async () => {
  const js = 'console.log("vorkomprimiert");'.repeat(50);
  put('web/pre.js', js);
  // Absichtlich anderer Inhalt als die echte Kompression – so sieht man, welche Fassung kam.
  put('web/pre.js.br', zlib.brotliCompressSync(Buffer.from('VORKOMPRIMIERT-BR')));
  put('web/pre.js.gz', zlib.gzipSync(Buffer.from('VORKOMPRIMIERT-GZ')));
  const br = await request('GET', '/web/pre.js', { 'Accept-Encoding': 'br' });
  assert.equal(br.headers['content-encoding'], 'br');
  assert.equal(zlib.brotliDecompressSync(br.body).toString(), 'VORKOMPRIMIERT-BR');
  assert.equal(br.headers['content-type'], 'text/javascript; charset=utf-8');
  const gz = await request('GET', '/web/pre.js', { 'Accept-Encoding': 'gzip' });
  assert.equal(zlib.gunzipSync(gz.body).toString(), 'VORKOMPRIMIERT-GZ');
  const plain = await request('GET', '/web/pre.js');
  assert.equal(plain.body.toString(), js);
  // Original neuer als die Fassung (neu gebaut, nicht vorkomprimiert): selbst komprimieren.
  put('web/stale.js', js);
  put('web/stale.js.br', zlib.brotliCompressSync(Buffer.from('ALT')));
  const old = new Date(Date.now() - 60000);
  fs.utimesSync(path.join(dir, 'web/stale.js.br'), old, old);
  const fresh = await request('GET', '/web/stale.js', { 'Accept-Encoding': 'br' });
  assert.equal(zlib.brotliDecompressSync(fresh.body).toString(), js);
});

test('Sticker im Browser: WASM als application/wasm, groß und vorkomprimiert (Brotli), das Modell unverändert', async () => {
  // Wie ONNX Runtime Web: über 8 MiB (früher die Grenze fürs Komprimieren), daneben die Fassung aus build-web.js.
  const wasm = Buffer.alloc(9 * 1024 * 1024, 7);
  wasm.write('\0asm', 0, 'latin1');
  put('web/vendor/ort/x.wasm', wasm);
  put('web/vendor/ort/x.wasm.br', zlib.brotliCompressSync(wasm));
  const br = await request('GET', '/web/vendor/ort/x.wasm', { 'Accept-Encoding': 'gzip, br' });
  assert.equal(br.status, 200);
  assert.equal(br.headers['content-type'], 'application/wasm');
  assert.equal(br.headers['content-encoding'], 'br');
  assert.ok(br.body.length < 100000, `komprimiert ausgeliefert (${br.body.length} Bytes)`);
  assert.ok(zlib.brotliDecompressSync(br.body).equals(wasm));
  assert.match(br.headers['content-security-policy'], /'wasm-unsafe-eval'/);
  const plain = await request('GET', '/web/vendor/ort/x.wasm');
  assert.equal(plain.headers['content-encoding'], undefined);
  assert.equal(plain.body.length, wasm.length);
  put('web/models/m.onnx', Buffer.alloc(3 * 1024 * 1024, 3));
  const model = await request('GET', '/web/models/m.onnx', { 'Accept-Encoding': 'br' });
  assert.equal(model.headers['content-type'], 'application/octet-stream');
  assert.equal(model.headers['content-encoding'], undefined, 'Gewichte lassen sich kaum komprimieren');
  assert.equal(model.body.length, 3 * 1024 * 1024);
});

test('ETag aus dem Inhalt: nach einem Deploy (neue Zeit, gleicher Inhalt) weiter 304', async () => {
  put('fonts/y.woff2', Buffer.from('wOF2-schrift'));
  const first = await request('GET', '/fonts/y.woff2');
  const later = new Date(Date.now() + 5000);
  fs.utimesSync(path.join(dir, 'fonts/y.woff2'), later, later);
  const again = await request('GET', '/fonts/y.woff2', { 'If-None-Match': first.headers.etag });
  assert.equal(again.status, 304, 'gleicher Inhalt, nur neu hochgeladen');
  put('fonts/y.woff2', Buffer.from('wOF2-neu'));
  const changed = await request('GET', '/fonts/y.woff2', { 'If-None-Match': first.headers.etag });
  assert.equal(changed.status, 200);
  assert.notEqual(changed.headers.etag, first.headers.etag);
});

test('Accept-Encoding-Auswertung', () => {
  assert.equal(chooseEncoding(undefined), 'identity');
  assert.equal(chooseEncoding('gzip'), 'gzip');
  assert.equal(chooseEncoding('gzip, br'), 'br');
  assert.equal(chooseEncoding('br;q=0, gzip;q=0.5'), 'gzip');
  assert.equal(chooseEncoding('*'), 'br');
  assert.equal(chooseEncoding('identity'), 'identity');
});

test('HEAD ohne Inhalt, andere Methoden → 405', async () => {
  const head = await request('HEAD', '/assets/css/site.css');
  assert.equal(head.status, 200);
  assert.equal(head.body.length, 0);
  assert.equal(Number(head.headers['content-length']), CSS.length);
  const post = await request('POST', '/');
  assert.equal(post.status, 405);
  assert.equal(post.headers.allow, 'GET, HEAD');
});

test('Logzeilen ohne IP-Adresse und ohne Parameter', async () => {
  logs.length = 0;
  await request('GET', '/assets/css/site.css?v=geheim', { 'User-Agent': 'Testbrowser/1.0', 'X-Real-IP': '203.0.113.7' });
  await new Promise((r) => setTimeout(r, 20));
  assert.equal(logs.length, 1);
  assert.match(logs[0], /^GET \/assets\/css\/site\.css 200 \d+ [\d.]+ms$/);
  assert.doesNotMatch(logs[0], /127\.0\.0\.1|203\.0\.113\.7|Testbrowser|geheim/);
});

test('/web/: eigene CSP (WebSocket zum Mesh-Node, blob: für Worker und Medien), sonst die strenge', async () => {
  const web = await request('GET', '/web/');
  assert.equal(web.status, 200);
  const csp = web.headers['content-security-policy'];
  assert.match(csp, /connect-src 'self' wss:\/\/mesh-node1\.3xd\.eu/);
  assert.match(csp, /worker-src 'self' blob:/);
  assert.match(csp, /media-src 'self' blob:/);
  assert.match(web.headers['permissions-policy'], /microphone=\(self\)/);
  const js = await request('GET', '/web/app.js');
  assert.equal(js.headers['cache-control'], 'no-cache', '/web/ ohne ?v= immer nachfragen');
  assert.match(js.headers['content-security-policy'], /wss:\/\/mesh-node1/);
  const redirect = await request('GET', '/web');
  assert.equal(redirect.status, 301);
  assert.equal(redirect.headers.location, '/web/');
  // Sticker: WebAssembly übersetzen ja, eval nein.
  assert.match(csp, /script-src 'self' 'wasm-unsafe-eval';/);
  assert.doesNotMatch(csp, /'unsafe-eval'|'unsafe-inline'/);
  const home = await request('GET', '/');
  assert.doesNotMatch(home.headers['content-security-policy'], /connect-src|wss:|blob:|wasm-unsafe-eval/);
  assert.match(home.headers['content-security-policy'], /script-src 'self';/);
});

test('Gesperrte Dateien auch mit doppeltem Schrägstrich am Anfang nicht', async () => {
  for (const p of ['/server.js', '//server.js', '///server.js', '/%2Fserver.js', '//deploy/', '/README.en.md', '/README.md']) {
    assert.equal((await request('GET', p)).status, 404, p);
  }
});
