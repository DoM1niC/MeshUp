'use strict';
// Tests für die Seite /bridge (provision.js + server.js): node --test site/test/
// Der Seiten-Server spricht mit einem nachgebauten provision.sock des Gateways (Unix-Socket, eine JSON-Zeile hin, eine
// zurück – Vertrag „Mandanten“ v2, Gateway-Punkt 9: eine Anbindung gilt für alle Netze). Die Uhr ist eingespeist;
// Besucher-Adressen kommen per X-Real-IP vom „Router“ (TRUST_PROXY = 127.0.0.1).

const { test, before, after, beforeEach } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const net = require('node:net');
const http = require('node:http');
const { createServer, THEME_INIT } = require('../server.js');
const { ipPrefix, provisionCall, cleanCapacity, sameOrigin } = require('../provision.js');
const { createAnalytics } = require('../analytics.js');

const SITE = path.resolve(__dirname, '..');
const START = Date.UTC(2026, 9, 22, 8, 0, 0); // 08:00 UTC – Stunden davor und danach bleiben am selben Tag
const HOUR = 3600_000;
const LINK = 'meshup://bridge?k=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA&s=BBBBBBBBBBBBBBBBBBBBBB&a=mesh-node1.3xd.eu%3A47480&n=MeshUp-Bridge&v=1';

let dir;
let sockPath;
let gatewaySrv;
let gateway; // (request) → Antwort-Objekt | {raw: string} | {hang: true} | Promise davon
let received;
let clock;

/** Nachgebautes provision.sock: liest eine Zeile, antwortet laut `gateway`. */
function startGateway(file) {
  const srv = net.createServer((sock) => {
    let buf = '';
    sock.setEncoding('utf8');
    sock.on('error', () => {});
    sock.on('data', async (chunk) => {
      buf += chunk;
      const nl = buf.indexOf('\n');
      if (nl < 0) return;
      const line = buf.slice(0, nl);
      const req = JSON.parse(line);
      received.push({ line, req });
      const reply = await gateway(req);
      if (reply && reply.hang) return;
      if (reply && reply.raw !== undefined) sock.end(reply.raw);
      else sock.end(`${JSON.stringify(reply)}\n`);
    });
  });
  return new Promise((resolve) => srv.listen(file, () => resolve(srv)));
}

async function startSite(bridge, extra = {}) {
  const logs = [];
  const server = createServer({
    root: SITE,
    analytics: false,
    log: (line) => logs.push(line),
    bridge: { trustProxy: '127.0.0.1', now: () => clock, timeoutMs: 400, log: (line) => logs.push(line), ...bridge },
    ...extra,
  });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const port = server.address().port;
  return {
    port,
    logs,
    close: () => new Promise((resolve) => server.close(resolve)),
  };
}

function request(port, method, rawPath, { headers = {}, body, chunked = false } = {}) {
  return new Promise((resolve, reject) => {
    const h = { ...headers };
    if (body !== undefined && !chunked) h['Content-Length'] = Buffer.byteLength(body);
    if (chunked) h['Transfer-Encoding'] = 'chunked';
    const req = http.request({ host: '127.0.0.1', port, method, path: rawPath, headers: h }, (res) => {
      const chunks = [];
      res.on('data', (c) => chunks.push(c));
      res.on('end', () => {
        const text = Buffer.concat(chunks).toString();
        let json = null;
        try {
          json = JSON.parse(text);
        } catch {
          json = null;
        }
        resolve({ status: res.statusCode, headers: res.headers, text, json });
      });
    });
    req.on('error', reject);
    if (body !== undefined) {
      if (chunked) {
        // In Stücken, ohne Content-Length.
        for (let i = 0; i < body.length; i += 256) req.write(body.slice(i, i + 256));
      } else req.write(body);
    }
    req.end();
  });
}

/** POST /api/bridge/reserve wie aus der Seite: same-origin, JSON, Einwilligung. */
function reserve(site, { ip = '203.0.113.7', body = { consent: true }, headers = {} } = {}) {
  return request(site.port, 'POST', '/api/bridge/reserve', {
    headers: {
      'Content-Type': 'application/json',
      Origin: `http://127.0.0.1:${site.port}`,
      'Sec-Fetch-Site': 'same-origin',
      'X-Real-IP': ip,
      ...headers,
    },
    body: typeof body === 'string' ? body : JSON.stringify(body),
  });
}

function capacity(site, headers = { 'Sec-Fetch-Site': 'same-origin' }) {
  return request(site.port, 'GET', '/api/bridge/capacity', { headers });
}

const CAPACITY = {
  ok: true,
  open: true,
  free: 12,
  max: 15,
  networks: [
    { network: 'whatsapp', name: 'WhatsApp', free: 5, max: 5, bridge: 'main', socket: '/run/geheim.sock' },
    { network: 'signal', name: 'Signal', free: 0, max: 5, token: 'geheim' },
  ],
  tenants: [{ id: 'geheim' }],
  secret: 'nicht weitergeben',
};

function okGateway(req) {
  if (req.cmd === 'capacity') return CAPACITY;
  if (req.cmd === 'reserve') return { ok: true, link: LINK, expiresAt: clock + 30 * 60_000, name: 'MeshUp-Bridge', id: '0123456789abcdef', token: 'x' };
  return { ok: false, error: 'unknown' };
}

let site;

before(async () => {
  dir = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-bridge-test-'));
  sockPath = path.join(dir, 'provision.sock');
  received = [];
  gateway = okGateway;
  gatewaySrv = await startGateway(sockPath);
});

after(async () => {
  await new Promise((resolve) => gatewaySrv.close(resolve));
  fs.rmSync(dir, { recursive: true, force: true });
});

beforeEach(async () => {
  if (site) await site.close();
  clock = START;
  received = [];
  gateway = okGateway;
  site = await startSite({ socketPath: sockPath });
});

after(async () => {
  if (site) await site.close();
});

test('capacity: eine JSON-Zeile ans Gateway, freie Plätze und alle Netze, nur bekannte Felder zurück, no-store, noindex, CSP', async () => {
  const r = await capacity(site);
  assert.equal(r.status, 200);
  assert.deepEqual(r.json, {
    ok: true,
    open: true,
    free: 12,
    max: 15,
    networks: [
      { network: 'whatsapp', name: 'WhatsApp', free: 5, max: 5 },
      { network: 'signal', name: 'Signal', free: 0, max: 5 },
    ],
  });
  assert.equal(received.length, 1);
  assert.equal(received[0].line, '{"cmd":"capacity"}');
  assert.equal(r.headers['content-type'], 'application/json; charset=utf-8');
  assert.equal(r.headers['cache-control'], 'no-store');
  assert.equal(r.headers['x-robots-tag'], 'noindex, nofollow');
  assert.match(r.headers['content-security-policy'], /default-src 'none'/);
  assert.equal(r.headers['x-content-type-options'], 'nosniff');
  assert.doesNotMatch(r.text, /geheim|nicht weitergeben|"bridge"|tenants/);
});

test('capacity: 5 s zwischengespeichert, direkt aufgerufen erlaubt, fremde Seiten nicht', async () => {
  await capacity(site);
  await capacity(site, {}); // ohne Sec-Fetch-Site (curl, Überwachung)
  await capacity(site, { 'Sec-Fetch-Site': 'none' }); // in die Adresszeile getippt
  assert.equal(received.length, 1, 'aus dem Zwischenspeicher');
  clock += 6000;
  await capacity(site);
  assert.equal(received.length, 2);
  const cross = await capacity(site, { 'Sec-Fetch-Site': 'cross-site' });
  assert.equal(cross.status, 403);
  const otherOrigin = await capacity(site, { Origin: 'https://example.org' });
  assert.equal(otherOrigin.status, 403);
  const head = await request(site.port, 'HEAD', '/api/bridge/capacity');
  assert.equal(head.status, 200);
  assert.equal(head.text, '');
});

test('reserve: Link, Ablauf und Restzeit; keine IDs oder Token an die Seite', async () => {
  const r = await reserve(site);
  assert.equal(r.status, 200);
  assert.equal(r.json.ok, true);
  assert.equal(r.json.link, LINK);
  assert.equal(r.json.expiresAt, START + 30 * 60_000);
  assert.equal(r.json.expiresIn, 30 * 60_000);
  assert.equal(r.json.name, 'MeshUp-Bridge');
  assert.deepEqual(Object.keys(r.json).sort(), ['expiresAt', 'expiresIn', 'link', 'name', 'ok']);
  assert.equal(received.length, 1);
  assert.equal(received[0].line, '{"cmd":"reserve"}', 'ohne Bridge – eine Anbindung gilt für alle Netze');
  assert.equal(r.headers['cache-control'], 'no-store');
  assert.equal(r.headers['x-robots-tag'], 'noindex, nofollow');
  assert.doesNotMatch(r.text, /0123456789abcdef|"token"|"id"/);
  // Danach sind die freien Plätze neu zu holen.
  await capacity(site);
  await reserve(site, { ip: '203.0.113.8' });
  await capacity(site);
  assert.deepEqual(received.map((x) => x.req.cmd), ['reserve', 'capacity', 'reserve', 'capacity']);
});

test('reserve: Fehler des Gateways → Status und Code (full, closed, busy, unknown, rate)', async () => {
  const expect = { full: 409, closed: 503, busy: 503, unknown: 404, rate: 429 };
  let i = 0;
  for (const [error, status] of Object.entries(expect)) {
    gateway = () => ({ ok: false, error });
    const r = await reserve(site, { ip: `198.51.100.${++i}` });
    assert.equal(r.status, status, error);
    assert.deepEqual(r.json, { ok: false, error });
  }
  gateway = () => ({ ok: false, error: 'kaputt' });
  const odd = await reserve(site, { ip: '198.51.100.99' });
  assert.equal(odd.status, 502);
  assert.equal(odd.json.error, 'error');
});

test('reserve: nur von der eigenen Seite (Origin bzw. Sec-Fetch-Site)', async () => {
  const cases = [
    { Origin: '', 'Sec-Fetch-Site': '' },
    { Origin: 'https://example.org', 'Sec-Fetch-Site': '' },
    { Origin: 'null', 'Sec-Fetch-Site': '' },
    { 'Sec-Fetch-Site': 'cross-site' },
    { 'Sec-Fetch-Site': 'same-site' },
    { 'Sec-Fetch-Site': 'none' },
    { Origin: `http://127.0.0.1:${site.port + 1}` },
  ];
  for (const headers of cases) {
    const clean = Object.fromEntries(Object.entries(headers).filter(([, v]) => v !== ''));
    const h = { 'Content-Type': 'application/json', 'X-Real-IP': '203.0.113.20', ...clean };
    const r = await request(site.port, 'POST', '/api/bridge/reserve', { headers: h, body: '{"consent":true}' });
    assert.equal(r.status, 403, JSON.stringify(headers));
    assert.equal(r.json.error, 'origin');
  }
  // Schreibt der Router den Host um, gilt X-Forwarded-Host – aber nur vom vertrauten Proxy (hier 127.0.0.1).
  const proxied = await request(site.port, 'POST', '/api/bridge/reserve', {
    headers: { 'Content-Type': 'application/json', Origin: 'https://meshup.3xd.eu', 'Sec-Fetch-Site': 'same-origin', 'X-Forwarded-Host': 'meshup.3xd.eu', 'X-Real-IP': '203.0.113.22' },
    body: '{"consent":true}',
  });
  assert.equal(proxied.status, 200);
  const spoofed = await request(site.port, 'POST', '/api/bridge/reserve', {
    headers: { 'Content-Type': 'application/json', Origin: 'https://example.org', 'Sec-Fetch-Site': 'same-origin', 'X-Forwarded-Host': 'meshup.3xd.eu', 'X-Real-IP': '203.0.113.23' },
    body: '{"consent":true}',
  });
  assert.equal(spoofed.status, 403);
  // Ältere Browser: nur Origin, passend → erlaubt.
  const legacy = await request(site.port, 'POST', '/api/bridge/reserve', {
    headers: { 'Content-Type': 'application/json', Origin: `http://127.0.0.1:${site.port}`, 'X-Real-IP': '203.0.113.21' },
    body: '{"consent":true}',
  });
  assert.equal(legacy.status, 200);
  assert.equal(received.length, 2, 'nur die erlaubten Aufrufe erreichen das Gateway');
});

test('reserve: Einwilligung Pflicht, JSON und Content-Type', async () => {
  for (const body of [{}, { bridge: 'main' }, { consent: 'true' }, { consent: 1 }, { consent: false }, { consent: null }]) {
    const r = await reserve(site, { body });
    assert.equal(r.status, 400, JSON.stringify(body));
    assert.equal(r.json.error, 'consent');
  }
  const bad = await reserve(site, { body: '{"consent":' });
  assert.equal(bad.status, 400);
  assert.equal(bad.json.error, 'json');
  const arr = await reserve(site, { body: '[true]' });
  assert.equal(arr.status, 400);
  const nul = await reserve(site, { body: 'null' });
  assert.equal(nul.status, 400);
  assert.equal(nul.json.error, 'json');
  const form = await reserve(site, { headers: { 'Content-Type': 'application/x-www-form-urlencoded' }, body: 'consent=true' });
  assert.equal(form.status, 415);
  assert.equal(received.length, 0, 'nichts davon erreicht das Gateway');
});

test('reserve: ein Feld „bridge“ (Seite v1) wird ignoriert, auch wenn es kein gültiger Name ist', async () => {
  let i = 0;
  for (const bridge of ['main', '', 'Main', '../x', 'a'.repeat(33), 7, null, { x: 1 }]) {
    const r = await reserve(site, { ip: `198.51.100.${++i}`, body: { bridge, consent: true } });
    assert.equal(r.status, 200, JSON.stringify(bridge));
  }
  assert.ok(received.length > 0);
  for (const x of received) assert.equal(x.line, '{"cmd":"reserve"}');
});

test('reserve: Rumpf über 1 KiB → 413 (mit und ohne Content-Length)', async () => {
  const big = JSON.stringify({ consent: true, pad: 'x'.repeat(1100) });
  const r = await reserve(site, { body: big });
  assert.equal(r.status, 413);
  assert.equal(r.json.error, 'size');
  const chunked = await request(site.port, 'POST', '/api/bridge/reserve', {
    headers: { 'Content-Type': 'application/json', Origin: `http://127.0.0.1:${site.port}`, 'Sec-Fetch-Site': 'same-origin' },
    body: big,
    chunked: true,
  });
  assert.equal(chunked.status, 413);
  const fits = await reserve(site, { body: JSON.stringify({ consent: true, pad: 'x'.repeat(900) }) });
  assert.equal(fits.status, 200);
  assert.equal(received.length, 1);
});

test('429 je Anschluss (IPv4): 2 je Stunde, 4 je Tag, Retry-After; andere Adressen unberührt', async () => {
  assert.equal((await reserve(site, { ip: '203.0.113.7' })).status, 200);
  assert.equal((await reserve(site, { ip: '203.0.113.7' })).status, 200);
  const third = await reserve(site, { ip: '203.0.113.7' });
  assert.equal(third.status, 429);
  assert.equal(third.json.error, 'limit');
  assert.equal(third.headers['retry-after'], '3600');
  assert.equal((await reserve(site, { ip: '203.0.113.8' })).status, 200, 'andere Adresse');
  clock += HOUR + 1000;
  assert.equal((await reserve(site, { ip: '203.0.113.7' })).status, 200);
  assert.equal((await reserve(site, { ip: '203.0.113.7' })).status, 200);
  clock += HOUR + 1000;
  const day = await reserve(site, { ip: '203.0.113.7' });
  assert.equal(day.status, 429, '4 je Tag');
  // Bis Mitternacht (UTC): 24 h − 10:00:02.
  assert.equal(Number(day.headers['retry-after']), 14 * 3600 - 2);
  // Neuer Tag, neues Salz: wieder frei.
  clock = START + 24 * HOUR;
  assert.equal((await reserve(site, { ip: '203.0.113.7' })).status, 200);
  assert.equal(received.filter((x) => x.req.cmd === 'reserve').length, 6);
});

test('429 je Anschluss (IPv6): ein /64 zählt gemeinsam', async () => {
  assert.equal((await reserve(site, { ip: '2001:db8:1:2::1' })).status, 200);
  assert.equal((await reserve(site, { ip: '2001:DB8:1:2:ffff:eeee:dddd:cccc' })).status, 200);
  assert.equal((await reserve(site, { ip: '2001:db8:1:2:0:0:0:99' })).status, 429);
  assert.equal((await reserve(site, { ip: '2001:db8:1:3::1' })).status, 200, 'anderes /64');
  assert.equal(ipPrefix('2001:db8::1'), '2001:db8:0:0::/64');
  assert.equal(ipPrefix('2001:db8:1:2:3:4:5:6'), '2001:db8:1:2::/64');
  assert.equal(ipPrefix('::ffff:192.0.2.1'), '192.0.2.1');
  assert.equal(ipPrefix('192.0.2.1'), '192.0.2.1');
  assert.equal(ipPrefix('fe80::1%eth0'), 'fe80:0:0:0::/64');
  assert.equal(ipPrefix('::1'), '0:0:0:0::/64');
  assert.equal(ipPrefix('2001:db8:1:2::192.0.2.1'), '2001:db8:1:2::/64');
});

test('Fehlschläge zählen nicht als Anbindung, aber als Versuch (10 je Stunde)', async () => {
  gateway = () => ({ ok: false, error: 'full' });
  for (let i = 0; i < 10; i++) assert.equal((await reserve(site, { ip: '203.0.113.30' })).status, 409);
  const r = await reserve(site, { ip: '203.0.113.30' });
  assert.equal(r.status, 429);
  assert.equal(r.json.error, 'limit');
  gateway = okGateway;
  assert.equal((await reserve(site, { ip: '203.0.113.31' })).status, 200);
  assert.equal((await reserve(site, { ip: '203.0.113.31' })).status, 200, 'volle Versuche zählten nicht als Anbindung');
});

test('gleichzeitige Anfragen überspringen die Grenze nicht', async () => {
  gateway = (req) => new Promise((resolve) => setTimeout(() => resolve(okGateway(req)), 60));
  const results = await Promise.all([1, 2, 3, 4].map(() => reserve(site, { ip: '203.0.113.40' })));
  const codes = results.map((r) => r.status).sort();
  assert.deepEqual(codes, [200, 200, 429, 429]);
  assert.equal(received.length, 2);
});

test('insgesamt höchstens 30 je Stunde (hier verkleinert auf 3)', async () => {
  await site.close();
  site = await startSite({ socketPath: sockPath, limits: { globalHour: 3 } });
  for (let i = 1; i <= 3; i++) assert.equal((await reserve(site, { ip: `192.0.2.${i}` })).status, 200);
  const r = await reserve(site, { ip: '192.0.2.50' });
  assert.equal(r.status, 429);
  assert.equal(r.json.error, 'rate');
  assert.ok(Number(r.headers['retry-after']) > 0);
  clock += HOUR + 1;
  assert.equal((await reserve(site, { ip: '192.0.2.50' })).status, 200);
});

test('X-Real-IP gilt nur vom vertrauten Proxy', async () => {
  await site.close();
  site = await startSite({ socketPath: sockPath, trustProxy: '10.0.254.254' });
  assert.equal((await reserve(site, { ip: '203.0.113.60' })).status, 200);
  assert.equal((await reserve(site, { ip: '203.0.113.61' })).status, 200);
  const r = await reserve(site, { ip: '203.0.113.62' });
  assert.equal(r.status, 429, 'alle zählen als Gegenstelle 127.0.0.1');
  assert.ok(site.logs.some((l) => /TRUST_PROXY prüfen/.test(l)));
});

test('503 ohne BRIDGE_PROVISION: Seite und API sagen „aus“, kein Gateway-Aufruf', async () => {
  await site.close();
  site = await startSite({ socketPath: undefined, env: {} });
  const c = await capacity(site);
  assert.equal(c.status, 503);
  assert.deepEqual(c.json, { ok: false, error: 'off' });
  const r = await reserve(site);
  assert.equal(r.status, 503);
  assert.equal(r.json.error, 'off');
  await site.close();
  site = await startSite({ socketPath: 'off' });
  assert.equal((await capacity(site)).json.error, 'off');
  assert.equal(received.length, 0);
});

test('503 ohne Socket (Gateway aus), protokolliert ohne Besucherdaten', async () => {
  await site.close();
  site = await startSite({ socketPath: path.join(dir, 'fehlt.sock') });
  const c = await capacity(site);
  assert.equal(c.status, 503);
  assert.equal(c.json.error, 'unavailable');
  const r = await reserve(site, { ip: '203.0.113.70' });
  assert.equal(r.status, 503);
  assert.equal(r.json.error, 'unavailable');
  assert.ok(site.logs.some((l) => /Gateway nicht erreichbar \(ENOENT\)/.test(l)));
  // Nicht als Anbindung gezählt: die Adresse kann es gleich wieder versuchen.
  await site.close();
  site = await startSite({ socketPath: sockPath });
  assert.equal((await reserve(site, { ip: '203.0.113.70' })).status, 200);
});

test('Zeitlimit: Gateway antwortet nicht → 504, Platz nicht verbraucht', async () => {
  gateway = () => ({ hang: true });
  const started = Date.now();
  const r = await reserve(site, { ip: '203.0.113.80' });
  assert.equal(r.status, 504);
  assert.equal(r.json.error, 'timeout');
  assert.ok(Date.now() - started >= 350, 'wartet das Zeitlimit ab');
  const c = await capacity(site);
  assert.equal(c.status, 504);
  assert.ok(site.logs.some((l) => /antwortet nicht binnen/.test(l)));
  gateway = okGateway;
  clock += 6000;
  assert.equal((await reserve(site, { ip: '203.0.113.80' })).status, 200);
  assert.equal((await reserve(site, { ip: '203.0.113.80' })).status, 200);
});

test('unpassende Antworten des Gateways werden nicht durchgereicht', async () => {
  const bad = [
    { raw: 'kein json\n' },
    { raw: '' },
    { ok: true, link: 'javascript:alert(1)', expiresAt: START },
    { ok: true, link: 'meshup://bridge?k=a"><script>', expiresAt: START },
    { ok: true, link: LINK },
    { raw: `${'x'.repeat(20000)}` },
  ];
  let i = 0;
  for (const reply of bad) {
    gateway = () => reply;
    const r = await reserve(site, { ip: `198.18.0.${++i}` });
    assert.equal(r.status, 502, JSON.stringify(reply).slice(0, 60));
    assert.equal(r.json.error, 'error');
  }
  for (const reply of [{ ok: true, networks: 'nein' }, { ok: true, free: 3, max: 5 }, { ok: true, open: true, bridges: [{ bridge: 'main', network: 'whatsapp', free: 1, max: 1 }] }, { ok: false, error: 'closed' }]) {
    gateway = () => reply;
    clock += 6000;
    assert.equal((await capacity(site)).status, 502, JSON.stringify(reply).slice(0, 60));
  }
});

test('cleanCapacity: Netze geprüft, zusammengefasst und begrenzt; frei nie mehr als insgesamt', () => {
  assert.equal(cleanCapacity(null), null);
  assert.equal(cleanCapacity({ ok: true }), null, 'ohne networks (Gateway v1 schickte bridges)');
  assert.deepEqual(
    cleanCapacity({
      ok: true,
      open: false,
      free: 20,
      max: 15,
      networks: [
        { network: 'Böse', free: 1, max: 1 },
        { network: '../x', free: 1, max: 1 },
        { network: 7, free: 1, max: 1 },
        null,
        { network: ' WhatsApp ', name: 'WhatsApp\u0007', free: 3, max: 5 },
        { network: 'whatsapp', name: 'WhatsApp 2', free: 2, max: 5 },
        { network: 'signal', free: -1, max: 'x' },
        { network: 'matrix', name: 'Matrix', free: 9, max: 4 },
        { network: 'steam', name: 'Steam', free: 2 },
      ],
    }),
    {
      ok: true,
      open: false,
      free: 15,
      max: 15,
      networks: [
        { network: 'whatsapp', name: 'WhatsApp', free: 5, max: 10 },
        { network: 'signal', name: 'signal', free: 0, max: 0 },
        { network: 'matrix', name: 'Matrix', free: 4, max: 4 },
        { network: 'steam', name: 'Steam', free: 2, max: 0 },
      ],
    },
  );
  // Ohne Zahlen: 0 freie Plätze (die Seite bietet dann nichts an).
  assert.deepEqual(cleanCapacity({ ok: true, networks: [] }), { ok: true, open: true, free: 0, max: 0, networks: [] });
  // Höchstens 32 Netze.
  const many = Array.from({ length: 50 }, (_, i) => ({ network: `n${i}`, free: 1, max: 1 }));
  assert.equal(cleanCapacity({ ok: true, free: 1, max: 1, networks: many }).networks.length, 32);
});

test('keine IP-Adresse im Protokoll', async () => {
  gateway = okGateway;
  await reserve(site, { ip: '203.0.113.99' });
  await reserve(site, { ip: '2001:db8:abcd:12::77' });
  await reserve(site, { ip: '203.0.113.99', body: {} });
  await site.close();
  site = await startSite({ socketPath: path.join(dir, 'fehlt.sock') });
  await reserve(site, { ip: '203.0.113.99' });
  await new Promise((r) => setTimeout(r, 20));
  assert.ok(site.logs.length >= 1);
  for (const line of site.logs) assert.doesNotMatch(line, /203\.0\.113|2001:db8|127\.0\.0\.1|::1/, line);
});

test('Routen: falsche Methoden → 405, unbekannte API → 404, sonst bleibt POST verboten', async () => {
  const get = await request(site.port, 'GET', '/api/bridge/reserve');
  assert.equal(get.status, 405);
  assert.equal(get.headers.allow, 'POST');
  const post = await request(site.port, 'POST', '/api/bridge/capacity', { headers: { 'Sec-Fetch-Site': 'same-origin' }, body: '{}' });
  assert.equal(post.status, 405);
  assert.equal(post.headers.allow, 'GET, HEAD');
  const options = await request(site.port, 'OPTIONS', '/api/bridge/reserve');
  assert.equal(options.status, 405);
  const unknown = await request(site.port, 'GET', '/api/bridge/irgendwas');
  assert.equal(unknown.status, 404);
  assert.equal(unknown.headers['cache-control'], 'no-store');
  const root = await request(site.port, 'POST', '/', { body: '' });
  assert.equal(root.status, 405);
  assert.equal(received.length, 0);
});

test('Seite /bridge: no-store, X-Robots-Tag, CSP mit connect-src \'self\' (de und en)', async () => {
  for (const p of ['/bridge', '/bridge.html', '/en/bridge', '/en/bridge.html']) {
    const r = await request(site.port, 'GET', p);
    assert.equal(r.status, 200, p);
    assert.equal(r.headers['cache-control'], 'no-store', p);
    assert.equal(r.headers['x-robots-tag'], 'noindex, nofollow', p);
    const csp = r.headers['content-security-policy'];
    assert.match(csp, /connect-src 'self'(;|$)/, p);
    assert.match(csp, /script-src 'self' 'sha256-/, p);
    assert.doesNotMatch(csp, /wss:|blob:|unsafe/, p);
  }
  const home = await request(site.port, 'GET', '/');
  assert.equal(home.headers['x-robots-tag'], undefined);
  assert.doesNotMatch(home.headers['content-security-policy'], /connect-src/);
  // Skripte der Seite liegen da.
  for (const p of ['/assets/js/bridge.js', '/web/qrcode.js']) assert.equal((await request(site.port, 'GET', p)).status, 200, p);
});

test('Seite /bridge: noindex, nicht in der Sitemap, nicht von den Startseiten verlinkt', () => {
  const read = (rel) => fs.readFileSync(path.join(SITE, rel), 'utf8');
  for (const rel of ['bridge.html', 'en/bridge.html']) {
    const html = read(rel);
    assert.match(html, /<meta name="robots" content="noindex, nofollow">/, rel);
    assert.ok(html.includes(`<script id="theme-init">${THEME_INIT}</script>`), `${rel}: Inline-Skript wie THEME_INIT`);
    assert.match(html, /<script src="(\.\.\/)?web\/qrcode\.js" defer><\/script>/, rel);
    assert.match(html, /<script src="(\.\.\/)?assets\/js\/bridge\.js\?v=[0-9a-f]+" defer><\/script>/, rel);
    assert.doesNotMatch(html, /<link rel="canonical"/, rel);
    assert.equal((html.match(/<h1[\s>]/g) || []).length, 1, `${rel}: eine h1`);
  }
  assert.doesNotMatch(read('sitemap.xml'), /bridge/);
  assert.doesNotMatch(read('robots.txt'), /bridge/, 'robots.txt verriete die Adresse');
  for (const rel of ['index.html', 'en/index.html', 'impressum.html', 'en/imprint.html', '404.html']) {
    assert.doesNotMatch(read(rel), /href="[^"]*bridge(\.html)?"/, `${rel} verlinkt /bridge`);
  }
  // Datenschutz hat den Abschnitt, auf den die Seite zeigt.
  assert.match(read('datenschutz.html'), /id="bridge"/);
  assert.match(read('en/privacy.html'), /id="bridge"/);
});

test('Seite /bridge v2: keine Netzauswahl; jedes Element, das bridge.js sucht, gibt es in beiden Sprachen', () => {
  const read = (rel) => fs.readFileSync(path.join(SITE, rel), 'utf8');
  const js = read('assets/js/bridge.js');
  const ids = [...js.matchAll(/\$\('([a-z-]+)'\)/g)].map((m) => m[1]);
  assert.ok(ids.includes('bridge-offer') && ids.includes('bridge-list') && ids.includes('bridge-free-count'), ids.join(', '));
  for (const rel of ['bridge.html', 'en/bridge.html']) {
    const html = read(rel);
    for (const id of ids) assert.match(html, new RegExp(`id="${id}"`), `${rel}: #${id} fehlt`);
    assert.match(html, /<ul class="net-chips" id="bridge-list"/, rel);
    assert.doesNotMatch(html, /type="radio"|<fieldset|name="bridge"/, `${rel}: keine Netzauswahl mehr`);
    // Frist: innerhalb von 6 Stunden bei mindestens einem Netz anmelden.
    assert.match(html, rel.startsWith('en') ? /at least one[^<]*6&nbsp;hours|6&nbsp;hours[^<]*at least one/ : /6&nbsp;Stunden bei mindestens einem/, rel);
  }
  // Die Seite schickt nur die Einwilligung, kein Netz und keine Bridge.
  assert.match(js, /JSON\.stringify\(\{ consent: true \}\)/);
  assert.doesNotMatch(js, /bridge: /);
});

test('provisionCall: Antwort in Stücken, zu große Antwort, Zeitlimit', async () => {
  const file = path.join(dir, 'roh.sock');
  let mode = 'split';
  const srv = net.createServer((sock) => {
    sock.on('error', () => {});
    sock.once('data', () => {
      if (mode === 'split') {
        sock.write('{"ok":tr');
        setTimeout(() => sock.end('ue,"n":1}\n'), 20);
      } else if (mode === 'big') sock.write('x'.repeat(40000));
      // 'hang': nichts
    });
  });
  await new Promise((r) => srv.listen(file, r));
  try {
    assert.deepEqual(await provisionCall(file, { cmd: 'capacity' }, 500), { ok: true, n: 1 });
    mode = 'big';
    await assert.rejects(provisionCall(file, { cmd: 'capacity' }, 500), { code: 'EBADREPLY' });
    mode = 'hang';
    await assert.rejects(provisionCall(file, { cmd: 'capacity' }, 100), { code: 'ETIMEDOUT' });
    await assert.rejects(provisionCall(path.join(dir, 'nichts.sock'), { cmd: 'capacity' }, 100), { code: 'ENOENT' });
  } finally {
    await new Promise((r) => srv.close(r));
  }
});

test('X-Forwarded-Host gilt nur vom vertrauten Proxy', async () => {
  await site.close();
  site = await startSite({ socketPath: sockPath, trustProxy: '10.0.254.254' });
  const r = await request(site.port, 'POST', '/api/bridge/reserve', {
    headers: { 'Content-Type': 'application/json', Origin: 'https://meshup.3xd.eu', 'Sec-Fetch-Site': 'same-origin', 'X-Forwarded-Host': 'meshup.3xd.eu' },
    body: '{"consent":true}',
  });
  assert.equal(r.status, 403);
  assert.equal(received.length, 0);
});

test('sameOrigin: Host muss zur Origin passen', () => {
  const req = (headers) => ({ headers });
  assert.equal(sameOrigin(req({ host: 'meshup.3xd.eu', origin: 'https://meshup.3xd.eu', 'sec-fetch-site': 'same-origin' }), true), true);
  assert.equal(sameOrigin(req({ host: 'meshup.3xd.eu', origin: 'https://meshup.3xd.eu.example.org' }), true), false);
  assert.equal(sameOrigin(req({ host: 'meshup.3xd.eu', origin: 'ftp://meshup.3xd.eu' }), true), false);
  assert.equal(sameOrigin(req({ host: 'meshup.3xd.eu', 'sec-fetch-site': 'same-origin' }), true), true);
  assert.equal(sameOrigin(req({ host: 'meshup.3xd.eu' }), true), false);
  assert.equal(sameOrigin(req({ host: 'meshup.3xd.eu' }), false), true);
});

test('Statistik: „Anbindung geholt“ bzw. „Keine Plätze frei“ als Ereignis ohne Netz, mit den Regeln der Seitenaufrufe', async () => {
  const sent = [];
  const analytics = createAnalytics({ env: { ANALYTICS_TOKEN: 't'.repeat(40), ANALYTICS_HOSTS: 'meshup.3xd.eu', TRUST_PROXY: '127.0.0.1' }, send: (endpoint, params) => sent.push(params), log: () => {} });
  await site.close();
  site = await startSite({ socketPath: sockPath }, { analytics });
  const headers = { Host: 'meshup.3xd.eu', Origin: 'https://meshup.3xd.eu', 'User-Agent': 'Mozilla/5.0 Test' };
  await capacity(site, { ...headers, 'X-Real-IP': '203.0.113.9' });
  // Ein altes Feld „bridge“ ändert nichts: kein Netz im Ereignis.
  assert.equal((await reserve(site, { headers, body: { bridge: 'main', consent: true } })).status, 200);
  gateway = (req) => (req.cmd === 'reserve' ? { ok: false, error: 'full' } : okGateway(req));
  assert.equal((await reserve(site, { ip: '203.0.113.8', headers })).status, 409);
  // Do Not Track: nichts melden; andere Fehler (Einwilligung, Gateway geschlossen) auch nicht.
  await reserve(site, { ip: '203.0.113.10', headers: { ...headers, DNT: '1' } });
  await reserve(site, { ip: '203.0.113.11', headers, body: {} });
  gateway = (req) => (req.cmd === 'reserve' ? { ok: false, error: 'closed' } : okGateway(req));
  assert.equal((await reserve(site, { ip: '203.0.113.12', headers })).status, 503);
  const events = sent.filter((p) => p.get('e_c'));
  assert.deepEqual(events.map((p) => [p.get('e_c'), p.get('e_a'), p.get('e_n'), p.get('url'), p.get('cip')]), [
    ['Bridge', 'Anbindung geholt', null, 'https://meshup.3xd.eu/bridge', '203.0.113.7'],
    ['Bridge', 'Keine Plätze frei', null, 'https://meshup.3xd.eu/bridge', '203.0.113.8'],
  ]);
  assert.ok(events.every((p) => !p.get('action_name')), 'Ereignisse sind keine Seitenaufrufe');
});
