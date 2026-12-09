'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { KeyPair } = require('../src/main/noise');
const { DesktopServer, Liveness } = require('../src/main/link');
const { Store } = require('../src/main/store');
const { connectPhone, parsePairing } = require('../tools/phone-sim');

const once = (emitter, event) => new Promise((resolve) => emitter.once(event, (...args) => resolve(args)));

test('Lebenszeichen: Es zählt nur, was vom Handy kommt – eigene Pings halten nichts am Leben', () => {
  let now = 0;
  const l = new Liveness({ now: () => now, minRate: 1000 });
  assert.equal(l.check(10000, 20000), null);
  now = 10000;
  assert.equal(l.check(10000, 20000), 'ping', 'nach 10 s ohne Senden: Ping');
  l.pinged();
  l.sent(20);
  assert.equal(l.check(10000, 20000), null);
  now = 19999;
  assert.equal(l.check(10000, 20000), null);
  now = 20000;
  l.pinged();
  l.sent(20);
  // Eigene Pings ändern nichts daran: 20 s ohne Antwort – plus 40 Byte bei 1000 B/s = 40 ms.
  assert.equal(l.check(10000, 20000), null);
  now = 20040;
  assert.equal(l.check(10000, 20000), 'dead');
  l.received();
  assert.equal(l.check(10000, 20000), null, 'Antwort: wieder lebendig');
});

test('Lebenszeichen: Ping auch, wenn nur wir senden (Anruf) und vom Handy nichts kommt', () => {
  let now = 0;
  const l = new Liveness({ now: () => now });
  // Wir schicken laufend Ton, das Handy schweigt.
  for (now = 0; now < 10000; now += 20) l.sent(200);
  assert.equal(l.check(10000, 20000), 'ping', 'nach 10 s ohne Empfang nachfragen');
  l.pinged();
  now += 20;
  l.sent(200);
  assert.equal(l.check(10000, 20000), null, 'nicht bei jedem Tick');
  l.received();
  now += 9000;
  l.sent(200);
  assert.equal(l.check(10000, 20000), null);
});

test('Lebenszeichen: große eigene Sendungen verlängern die Frist, Nachfrage verkürzt sie', () => {
  let now = 0;
  const l = new Liveness({ now: () => now, minRate: 32 * 1024 });
  l.sent(1024 * 1024); // 1 MiB ans Handy: 32 s bei 32 KiB/s
  now = 20000;
  assert.notEqual(l.check(10000, 20000), 'dead', 'Antwort steht hinter unseren Daten');
  now = 51999;
  assert.notEqual(l.check(10000, 20000), 'dead');
  now = 52000;
  assert.equal(l.check(10000, 20000), 'dead');

  now = 0;
  const p = new Liveness({ now: () => now });
  now = 1000;
  p.probe(6000);
  now = 6999;
  assert.equal(p.check(10000, 20000), null);
  now = 7000;
  assert.equal(p.check(10000, 20000), 'dead', 'keine Antwort auf die Nachfrage');
  p.received();
  p.probe(6000);
  p.received();
  now = 20000;
  assert.equal(p.check(30000, 30000), null, 'Antwort hebt die Nachfrage auf');
});

function setup(timing) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-desktop-'));
  const store = new Store(dir);
  const server = new DesktopServer({ identity: store.identity(), store, name: 'Testrechner', port: 0, extraAddresses: [], timing });
  return { store, server };
}

const FAST = Object.freeze({ pingActive: 100, pingIdle: 250, deadActive: 300, deadIdle: 700, probe: 150, tick: 20 });

test('Verstummtes Handy fällt auf: aktiv nach kurzer Frist, mit Code SILENT', async (t) => {
  const { server } = setup(FAST);
  await server.start();
  t.after(() => server.stop());
  const pairing = parsePairing(server.pairing().uri);
  const sessionPromise = once(server, 'session');
  const phone = await connectPhone({ address: `127.0.0.1:${server.port}`, desktopKey: pairing.key, identity: KeyPair.generate(), secret: pairing.secret });
  const [session] = await sessionPromise;
  session.setActive(true);

  // Solange das Handy antwortet, bleibt die Verbindung – auch über viele Fristen hinweg.
  const pings = [];
  phone.onMessage((m) => m.t === 'ping' && pings.push(Date.now()));
  await new Promise((r) => setTimeout(r, 700));
  assert.ok(!session.closed, 'lebt');
  assert.ok(pings.length >= 4, `aktiv regelmäßig Pings (${pings.length})`);

  const started = Date.now();
  phone.setSilent(true);
  const [closedSession, error] = await once(server, 'closed');
  const took = Date.now() - started;
  assert.equal(closedSession, session);
  assert.equal(error?.code, 'SILENT');
  assert.ok(took < 600, `schnell erkannt (${took} ms)`);
  assert.equal(server.session, null);
  phone.close();
});

test('Nachfrage (z. B. nach dem Aufwachen) trennt eine stumme Verbindung sofort', async (t) => {
  const { server } = setup({ ...FAST, deadIdle: 60000, pingIdle: 60000 });
  await server.start();
  t.after(() => server.stop());
  const pairing = parsePairing(server.pairing().uri);
  const sessionPromise = once(server, 'session');
  const phone = await connectPhone({ address: `127.0.0.1:${server.port}`, desktopKey: pairing.key, identity: KeyPair.generate(), secret: pairing.secret });
  const [session] = await sessionPromise;
  phone.setSilent(true);
  const started = Date.now();
  session.probe(150);
  const [, error] = await once(server, 'closed');
  assert.equal(error?.code, 'SILENT');
  assert.ok(Date.now() - started < 400);
  phone.close();
});

test('Antwortendes Handy übersteht die Nachfrage', async (t) => {
  const { server } = setup({ ...FAST, deadIdle: 60000, pingIdle: 60000 });
  await server.start();
  t.after(() => server.stop());
  const pairing = parsePairing(server.pairing().uri);
  const sessionPromise = once(server, 'session');
  const phone = await connectPhone({ address: `127.0.0.1:${server.port}`, desktopKey: pairing.key, identity: KeyPair.generate(), secret: pairing.secret });
  const [session] = await sessionPromise;
  session.probe(150);
  await new Promise((r) => setTimeout(r, 400));
  assert.ok(!session.closed);
  phone.close();
  await once(server, 'closed');
});

test('Verspätete Prüfung (Tab im Hintergrund gedrosselt, Rechner im Ruhezustand): nachfragen statt trennen', async (t) => {
  const { server } = setup({ ...FAST, deadIdle: 200, pingIdle: 60000 });
  await server.start();
  t.after(() => server.stop());
  const pairing = parsePairing(server.pairing().uri);
  const sessionPromise = once(server, 'session');
  const phone = await connectPhone({ address: `127.0.0.1:${server.port}`, desktopKey: pairing.key, identity: KeyPair.generate(), secret: pairing.secret });
  const [session] = await sessionPromise;
  // Der Zeitgeber steht (gedrosselt): Geprüft wird nur, wenn der Test es tut.
  clearInterval(session.ticker);
  const lateTick = () => {
    session.lastTick = Date.now() - 60000;
    session.tick();
  };

  // Länger still als die Frist – weil hier keine Prüfung lief und kein Ping hinausging, nicht weil das Handy weg ist.
  await new Promise((r) => setTimeout(r, 300));
  assert.ok(session.silentFor() >= 200);
  lateTick();
  assert.ok(!session.closed, 'nicht nach der Stille geurteilt');
  await new Promise((r) => setTimeout(r, 100));
  assert.ok(session.silentFor() < 150, 'das Handy hat auf die Nachfrage geantwortet');
  // Jede weitere späte Prüfung fragt wieder nach.
  await new Promise((r) => setTimeout(r, 300));
  lateTick();
  await new Promise((r) => setTimeout(r, 100));
  assert.ok(!session.closed);

  // Antwortet das Handy auf die Nachfrage nicht, ist es bei der nächsten Prüfung weg.
  phone.setSilent(true);
  await new Promise((r) => setTimeout(r, 300));
  lateTick();
  assert.ok(!session.closed, 'erst nachfragen');
  await new Promise((r) => setTimeout(r, 200));
  const closed = once(server, 'closed');
  lateTick();
  const [, error] = await closed;
  assert.equal(error?.code, 'SILENT');
  phone.close();
});
