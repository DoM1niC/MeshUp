'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { KeyPair } = require('../src/noise');
const { Relay } = require('../src/relay');
const { RelayClient } = require('../src/client');
const { connectWs } = require('../src/ws');
const { NodeStats, StatsServer, renderPage, formatBytes, WINDOW_MS } = require('../src/stats');

const hex = (k) => k.publicKey.toString('hex');
const wait = (ms) => new Promise((r) => setTimeout(r, ms));
const MINUTE = 60000;
const HOUR = 60 * MINUTE;

/** Fester Startpunkt mitten in einer Viertelstunde (Ortszeit), Uhr von Hand weiterstellen. */
function clock(start = new Date(2026, 9, 11, 10, 5).getTime()) {
  const c = { t: start, now: () => c.t, tick: (ms) => (c.t += ms) };
  return c;
}

function tmpDir(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-stats-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  return dir;
}

/** NodeStats mit erfundenem Relay-Zustand: state.devices ist die Menge der verbundenen Schlüssel. */
function fake(c, options = {}) {
  const state = { devices: new Set(), browser: 0, tunnels: 0, directory: 3, wakes: 0 };
  const stats = new NodeStats({
    name: 'test-node',
    now: c.now,
    features: ['directory', 'browser', 'wake'],
    source: () => ({ devices: state.devices.size, browser: state.browser, tunnels: state.tunnels, directory: state.directory }),
    keys: () => state.devices,
    wakes: () => state.wakes,
    memory: () => 42e6,
    timeZone: 'Europe/Berlin',
    ...options,
  });
  const join = (key) => {
    state.devices.add(key);
    stats.login(key);
  };
  return { stats, state, join };
}

test('Zählt Anmeldungen, verschiedene Geräte je Tag, Tunnel, Bytes, Abfragen und Weckrufe', () => {
  const c = clock();
  const { stats, state, join } = fake(c);
  stats.start();
  stopTimer(stats);
  join('a'.repeat(64));
  join('b'.repeat(64));
  join('a'.repeat(64)); // neu angemeldet: zählt als Anmeldung, nicht als weiteres Gerät
  state.tunnels = 1;
  stats.tunnel();
  stats.relayed(1500);
  stats.relayed(500);
  stats.lookups(7);
  state.wakes = 3;
  c.tick(MINUTE);
  stats.sample();

  assert.deepEqual(stats.totals, { logins: 3, tunnels: 1, bytes: 2000, lookups: 7, wakes: 3, deposits: 0, pickups: 0 });
  const day = stats.days.at(-1);
  assert.equal(day.devices, 2);
  assert.equal(day.peak, 2);
  assert.equal(stats.hours.at(-1).logins, 3);
  assert.equal(stats.hours.at(-1).bytes, 2000);
  assert.equal(stats.record.peak, 2);
});

/** start() setzt einen Zeitgeber – in Tests gleich wieder anhalten. */
function stopTimer(stats) {
  clearInterval(stats.timer);
}

test('„Jetzt“ ist der Höchststand der letzten vollen Viertelstunde; die Werte bleiben bis zur nächsten stehen', () => {
  const c = clock(new Date(2026, 9, 11, 10, 0).getTime());
  const { stats, state, join } = fake(c);
  stats.start();
  stopTimer(stats);
  join('a'.repeat(64));
  join('b'.repeat(64));
  join('c'.repeat(64));
  state.devices.delete('c'.repeat(64));
  state.devices.delete('b'.repeat(64));
  c.tick(WINDOW_MS); // 10:15 – die Viertelstunde 10:00–10:15 ist voll
  stats.sample();
  const v = stats.view();
  assert.equal(v.now.devices, 3, 'Höchststand der Viertelstunde, nicht der Augenblick');

  // Innerhalb der Viertelstunde ändert sich die Seite nicht – auch nicht, wenn jemand kommt oder geht.
  join('d'.repeat(64));
  state.devices.clear();
  c.tick(5 * MINUTE);
  assert.equal(stats.view(), v);
  assert.equal(stats.page('de'), stats.page('de'));

  c.tick(10 * MINUTE); // 10:30
  stats.sample();
  const next = stats.view();
  assert.notEqual(next, v);
  assert.equal(next.now.devices, 2, 'a und d gleichzeitig in 10:15–10:30');
  assert.equal(next.today.devices, 4);
  assert.equal(next.today.logins, 4);
  assert.equal(next.hours.length, 24);
  assert.equal(next.days.length, 30);
  assert.equal(next.hours.at(-1).peak, 3);
  assert.equal(next.days.at(-1).t, '2026-10-11');
  assert.equal(next.days.at(-1).devices, 4);
});

test('Tageswechsel: neuer Zufallswert, die gerade verbundenen Geräte zählen gleich mit', () => {
  const c = clock(new Date(2026, 9, 11, 23, 50).getTime());
  const { stats, join } = fake(c);
  stats.start();
  stopTimer(stats);
  join('a'.repeat(64));
  join('b'.repeat(64));
  const salt = stats.seen.salt;
  c.tick(15 * MINUTE); // 00:05
  stats.sample();
  assert.notDeepEqual(stats.seen.salt, salt);
  assert.equal(stats.days.length, 2);
  assert.equal(stats.days.at(-1).devices, 2, 'noch verbunden = heute dabei');
  assert.equal(stats.days.at(-1).logins, 0);
  join('a'.repeat(64));
  assert.equal(stats.days.at(-1).devices, 2);
  assert.equal(stats.days.at(-2).devices, 2);
});

test('Speichern und Laden: Zähler und Verläufe bleiben, Schlüssel und Zufallswert landen nie in der Datei', (t) => {
  const dir = tmpDir(t);
  const file = path.join(dir, 'stats.json');
  const c = clock();
  const { stats, state, join } = fake(c, { file });
  stats.load();
  stats.start();
  stopTimer(stats);
  const keys = [KeyPair.generate(), KeyPair.generate()].map(hex);
  keys.forEach(join);
  state.tunnels = 1;
  stats.tunnel();
  stats.relayed(123456);
  stats.close();

  const text = fs.readFileSync(file, 'utf8');
  for (const k of keys) assert.ok(!text.includes(k) && !text.includes(k.slice(0, 12)), 'kein Schlüssel in stats.json');
  assert.ok(!text.includes(stats.seen.salt.toString('hex')) && !text.includes(stats.seen.salt.toString('base64')));
  assert.equal((fs.statSync(file).mode & 0o777).toString(8), '600');

  // Neustart am selben Tag: Zähler weiter, die Zahl der Geräte heute bleibt (Kurzformen sind weg).
  c.tick(2 * MINUTE);
  const again = fake(c, { file });
  again.stats.load();
  assert.equal(again.stats.since, stats.since);
  assert.deepEqual(again.stats.totals, stats.totals);
  assert.equal(again.stats.days.at(-1).devices, 2);
  again.stats.start();
  stopTimer(again.stats);
  again.join(keys[0]);
  assert.equal(again.stats.days.at(-1).devices, 2);
  assert.equal(again.stats.totals.logins, 3);
});

test('Kaputte oder fremde Datei: beginnt neu, ohne abzustürzen', (t) => {
  const dir = tmpDir(t);
  const file = path.join(dir, 'stats.json');
  const logs = [];
  fs.writeFileSync(file, '{kaputt');
  const c = clock();
  const { stats } = fake(c, { file, log: (m) => logs.push(m) });
  stats.load();
  assert.equal(stats.totals.logins, 0);
  assert.match(logs[0], /nicht lesbar/);

  fs.writeFileSync(file, JSON.stringify({ v: 1, since: 5, totals: { logins: -4, tunnels: 'x', bytes: 1e3 }, hours: [{ t: 'x' }, { t: 7, peak: 2 }], days: 'nein' }));
  const other = fake(c, { file });
  other.stats.load();
  assert.deepEqual(other.stats.totals, { logins: 0, tunnels: 0, bytes: 1000, lookups: 0, wakes: 0, deposits: 0, pickups: 0 });
  assert.deepEqual(other.stats.hours, [{ t: 7, peak: 2, browser: 0, logins: 0, tunnels: 0, bytes: 0 }]);
  assert.deepEqual(other.stats.days, []);
});

test('Seite: ohne Skripte, Werte escaped, beide Sprachen', () => {
  const c = clock();
  const { stats, join } = fake(c, { name: '<script>alert(1)</script>' });
  stats.start();
  stopTimer(stats);
  join('a'.repeat(64));
  stats.relayed(2.5e9);
  const de = stats.page('de');
  assert.ok(!de.includes('<script>'), 'Name escaped');
  assert.ok(de.includes('&lt;script&gt;'));
  assert.ok(!/<script\b/i.test(de) && !/\son\w+=/i.test(de), 'keine Skripte');
  assert.match(de, /<html lang="de">/);
  assert.match(de, /Gerade verbunden/);
  assert.match(de, /2,5 GB/);
  assert.match(de, /in 0 Tunneln/);
  assert.match(de, /Verzeichnis „Kontakte finden“/);
  const en = stats.page('en');
  assert.match(en, /<html lang="en">/);
  assert.match(en, /Connected now/);
  assert.match(en, /2\.5 GB/);
  assert.ok(!de.includes('a'.repeat(64)) && !en.includes('a'.repeat(64)));
  // Leerer Verlauf: kein Fehler, Hinweis statt Höchstwert.
  assert.match(renderPage({ ...stats.view(), hours: stats.view().hours.map((h) => ({ ...h, tunnels: 0 })) }, 'de'), /noch keine Daten/);
});

test('formatBytes', () => {
  assert.equal(formatBytes(0, 'de-DE'), '0 B');
  assert.equal(formatBytes(999, 'de-DE'), '999 B');
  assert.equal(formatBytes(1500, 'de-DE'), '1,5 kB');
  assert.equal(formatBytes(123456789, 'en-GB'), '123 MB');
  assert.equal(formatBytes(2.5e12, 'en-GB'), '2.5 TB');
});

test('Relay meldet Anmeldungen, Browser, Tunnel, Bytes und Verzeichnis-Abfragen – ohne Schlüssel oder Adressen in der Ausgabe', async (t) => {
  let relay;
  const stats = new NodeStats({
    name: 'live-node',
    features: ['directory', 'browser'],
    source: () => relay.usage(),
    keys: () => relay.clients.keys(),
  });
  relay = new Relay({ identity: KeyPair.generate(), name: 'live-node', meter: stats });
  const port = await relay.listen(0, '127.0.0.1');
  const wsPort = await relay.listenWs(0, '127.0.0.1');
  stats.start();
  t.after(() => {
    relay.close();
    stats.close();
  });

  const a = KeyPair.generate();
  const b = KeyPair.generate();
  const ca = await RelayClient.connect({ host: '127.0.0.1', port, identity: a });
  const cb = await RelayClient.connect({ identity: b, dial: () => connectWs(`ws://127.0.0.1:${wsPort}/ws`, { origin: 'https://meshup.3xd.eu' }) });
  t.after(() => {
    ca.close();
    cb.close();
  });
  // Der Node trägt ein Gerät erst nach Handshake-Nachricht 3 ein – kurz darauf warten.
  for (let i = 0; i < 100 && relay.usage().devices < 2; i += 1) await wait(5);
  assert.deepEqual(relay.usage(), { devices: 2, browser: 1, tunnels: 0, directory: 0 });

  const incoming = cb.next('incoming');
  ca.send({ t: 'connect', key: hex(b), ref: 1 });
  const ready = await ca.next('ready');
  const inc = await incoming;
  const [sa, sb] = await Promise.all([ca.openData(ready.token), cb.openData(inc.token)]);
  t.after(() => {
    sa.destroy();
    sb.destroy();
  });
  const got = new Promise((resolve) => {
    let n = 0;
    sb.on('data', (d) => {
      n += d.length;
      if (n >= 100000) resolve();
    });
  });
  sa.write(Buffer.alloc(100000, 7));
  await got;
  assert.equal(relay.usage().tunnels, 1);

  ca.send({ t: 'dir-lookup', ids: ['00'.repeat(32), '11'.repeat(32)], ref: 2 });
  await ca.next('dir-result');

  stats.sample();
  assert.equal(stats.totals.logins, 2);
  assert.equal(stats.totals.tunnels, 1);
  assert.ok(stats.totals.bytes >= 100000, `Bytes: ${stats.totals.bytes}`);
  assert.equal(stats.totals.lookups, 2);
  assert.equal(stats.days.at(-1).devices, 2);

  const view = JSON.stringify(stats.view()) + stats.page('de') + stats.page('en');
  for (const k of [hex(a), hex(b)]) assert.ok(!view.includes(k) && !view.includes(k.slice(0, 12)));
  assert.ok(!/127\.0\.0\.1|::1/.test(view), 'keine Adressen');

  // Browser weg: der Zähler geht zurück.
  cb.close();
  await wait(30);
  assert.equal(relay.usage().browser, 0);
});

test('StatsServer: /stats, /stats.json, Sprache, Methoden und unbekannte Pfade', async (t) => {
  const c = clock();
  const { stats, join } = fake(c);
  stats.start();
  stopTimer(stats);
  join('a'.repeat(64));
  const server = new StatsServer(stats);
  const port = await server.listen(0, '127.0.0.1');
  t.after(() => server.close());
  const base = `http://127.0.0.1:${port}`;

  const page = await fetch(`${base}/stats`);
  assert.equal(page.status, 200);
  assert.match(page.headers.get('content-type'), /text\/html/);
  assert.match(page.headers.get('content-security-policy'), /default-src 'none'/);
  assert.equal(page.headers.get('x-content-type-options'), 'nosniff');
  assert.match(await page.text(), /<html lang="de">/);

  const en = await fetch(`${base}/stats`, { headers: { 'accept-language': 'fr-FR,en;q=0.8,de;q=0.5' } });
  assert.match(await en.text(), /<html lang="en">/);
  const forced = await fetch(`${base}/stats/?lang=de`, { headers: { 'accept-language': 'en' } });
  assert.match(await forced.text(), /<html lang="de">/);
  assert.equal((await fetch(`${base}/`)).status, 200);

  const json = await fetch(`${base}/stats.json`);
  assert.equal(json.status, 200);
  assert.equal(json.headers.get('access-control-allow-origin'), '*');
  const body = await json.json();
  assert.equal(body.name, 'test-node');
  assert.equal(body.now.devices, 1);
  assert.equal(body.directory, 3);
  assert.deepEqual(Object.keys(body.totals), ['logins', 'tunnels', 'bytes', 'lookups', 'wakes', 'deposits', 'pickups']);

  const head = await fetch(`${base}/stats`, { method: 'HEAD' });
  assert.equal(head.status, 200);
  assert.equal((await fetch(`${base}/stats`, { method: 'POST' })).status, 405);
  assert.equal((await fetch(`${base}/stats/../../etc/passwd`)).status, 404);
  assert.equal((await fetch(`${base}/status`)).status, 404);
});
