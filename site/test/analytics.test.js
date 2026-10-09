'use strict';
// Tests für site/analytics.js: serverseitige Reichweitenmessung (3DNS Analytics) im Seiten-Server.
const { test, before, after } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const http = require('node:http');
const { createServer } = require('../server.js');
const { createAnalytics, config, clientIp, referrerWithoutQuery } = require('../analytics.js');

let dir;
let server;
let port;
const sent = [];
const warnings = [];

const ENV = { ANALYTICS_TOKEN: 't'.repeat(40), ANALYTICS_HOSTS: 'meshup.3xd.eu', TRUST_PROXY: '10.0.254.254' };

function put(rel, content) {
  const p = path.join(dir, rel);
  fs.mkdirSync(path.dirname(p), { recursive: true });
  fs.writeFileSync(p, content);
}

function request(method, rawPath, headers = {}) {
  return new Promise((resolve, reject) => {
    const req = http.request({ host: '127.0.0.1', port, method, path: rawPath, headers: { host: 'meshup.3xd.eu', 'user-agent': 'Mozilla/5.0 Test', ...headers } }, (res) => {
      res.resume();
      res.on('end', () => resolve(res));
    });
    req.on('error', reject);
    req.end();
  });
}

/** Wartet kurz, bis der finish-Hook gelaufen ist, und liefert die neuen Meldungen. */
async function hits(fn) {
  const before = sent.length;
  await fn();
  await new Promise((r) => setTimeout(r, 30));
  return sent.slice(before).map((s) => Object.fromEntries(s.params));
}

before(async () => {
  dir = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-site-analytics-'));
  put('index.html', '<!doctype html><html><head><title>MeshUp – Messenger &amp; mehr</title></head><body>x</body></html>');
  put('datenschutz.html', '<!doctype html><title>Datenschutz</title>');
  put('404.html', '<!doctype html><title>Nicht gefunden</title>');
  put('web/index.html', '<!doctype html><title>MeshUp im Browser</title>');
  put('assets/css/site.css', 'body{}');
  // Gegenstelle 127.0.0.1 gilt hier als der vertraute Reverse-Proxy.
  const analytics = createAnalytics({ env: { ...ENV, TRUST_PROXY: '127.0.0.1' }, send: (endpoint, params) => sent.push({ endpoint, params }), log: (l) => warnings.push(l) });
  server = createServer({ root: dir, log: false, analytics });
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  port = server.address().port;
});

after(() => {
  server.close();
  fs.rmSync(dir, { recursive: true, force: true });
});

test('Seitenaufruf: URL, Titel aus <title>, Besucher-IP vom Proxy, Referrer ohne Parameter, Sprache', async () => {
  const [h] = await hits(() =>
    request('GET', '/?utm_source=x', { 'x-real-ip': '203.0.113.7', referer: 'https://example.org/a/b?q=geheim#f', 'accept-language': 'de-DE,de;q=0.9' }),
  );
  assert.ok(h, 'keine Meldung');
  assert.equal(sent.at(-1).endpoint, 'https://analytics.3dns.eu/matomo.php');
  assert.equal(h.idsite, '100');
  assert.equal(h.rec, '1');
  assert.equal(h.send_image, '0');
  assert.equal(h.url, 'https://meshup.3xd.eu/?utm_source=x');
  assert.equal(h.action_name, 'MeshUp – Messenger & mehr');
  assert.equal(h.cip, '203.0.113.7');
  assert.equal(h.urlref, 'https://example.org/a/b');
  assert.equal(h.lang, 'de-DE,de;q=0.9');
  assert.equal(h.ua, 'Mozilla/5.0 Test');
  assert.equal(h.token_auth, ENV.ANALYTICS_TOKEN);
});

test('404 wie bei Matomo gruppiert', async () => {
  const [h] = await hits(() => request('GET', '/gibt-es-nicht'));
  assert.match(h.action_name, /^404\/URL = https%3A%2F%2Fmeshup\.3xd\.eu%2Fgibt-es-nicht\/From = $/);
});

test('Nicht gemeldet: Do Not Track, GPC, Vorabladen, HEAD, Stile, /web/, fremder Host, eigene Werkzeuge', async () => {
  const none = await hits(async () => {
    await request('GET', '/', { dnt: '1' });
    await request('GET', '/', { 'sec-gpc': '1' });
    await request('GET', '/', { 'sec-purpose': 'prefetch;prerender' });
    await request('HEAD', '/');
    await request('GET', '/assets/css/site.css');
    await request('GET', '/web/');
    await request('GET', '/', { host: 'localhost:8095' });
    await request('GET', '/', { 'user-agent': 'MeshUp-Linkvorschau' });
    await request('GET', '/', { 'user-agent': '' });
  });
  assert.deepEqual(none, []);
  const [h] = await hits(() => request('GET', '/datenschutz.html'));
  assert.equal(h.action_name, 'Datenschutz');
});

test('304 zählt als Aufruf', async () => {
  const first = await request('GET', '/datenschutz.html');
  const [h] = await hits(() => request('GET', '/datenschutz.html', { 'if-none-match': first.headers.etag }));
  assert.ok(h);
});

test('analytics.js selbst wird nicht ausgeliefert', async () => {
  put('analytics.js', 'geheim');
  const res = await request('GET', '/analytics.js');
  assert.equal(res.statusCode, 404);
});

test('ohne Token aus; Weiterleitungs-Header nur vom vertrauten Proxy', () => {
  assert.equal(config({}), null);
  assert.equal(config({ ANALYTICS_TOKEN: 'x', ANALYTICS_URL: 'https://a.example/x' }), null, 'URL ohne abschließendes /');
  assert.equal(createAnalytics({ env: {} }).enabled, false);
  const trust = ['10.0.254.254'];
  const req = (remote, headers = {}) => ({ socket: { remoteAddress: remote }, headers });
  assert.equal(clientIp(req('::ffff:10.0.254.254', { 'x-real-ip': '198.51.100.1' }), trust), '198.51.100.1');
  assert.equal(clientIp(req('10.0.254.254', { 'x-forwarded-for': '198.51.100.2, 10.0.254.254' }), trust), '198.51.100.2');
  assert.equal(clientIp(req('10.9.9.9', { 'x-real-ip': '198.51.100.1' }), trust), null, 'fremder Proxy');
  assert.equal(clientIp(req('198.51.100.3'), trust), '198.51.100.3');
  assert.equal(referrerWithoutQuery('javascript:alert(1)'), '');
  assert.equal(referrerWithoutQuery('https://a.example/x?y#z'), 'https://a.example/x');
});
