'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const { KeyPair } = require('../src/noise');
const { Relay } = require('../src/relay');
const { RelayClient } = require('../src/client');

async function start(limits) {
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node', limits });
  const port = await relay.listen(0, '127.0.0.1');
  return { relay, port };
}

const hex = (k) => k.publicKey.toString('hex');
const wait = (ms) => new Promise((r) => setTimeout(r, ms));

function readOnce(socket) {
  return new Promise((resolve) => socket.once('data', (d) => resolve(d.toString())));
}

test('Anmeldung, gegenseitige Erreichbarkeit und Tunnel zwischen zwei Geräten', async (t) => {
  const { relay, port } = await start();
  t.after(() => relay.close());
  const a = KeyPair.generate();
  const b = KeyPair.generate();
  const ca = await RelayClient.connect({ host: '127.0.0.1', port, identity: a });
  t.after(() => ca.close());
  assert.equal(ca.info.name, 'test-node');
  assert.deepEqual(ca.relayKey, relay.identity.publicKey);

  ca.send({ t: 'watch', keys: [hex(b)] });
  assert.deepEqual((await ca.next('online')).keys, []);

  const cb = await RelayClient.connect({ host: '127.0.0.1', port, identity: b });
  t.after(() => cb.close());
  const presence = ca.next('presence');
  cb.send({ t: 'watch', keys: [hex(a)] });
  assert.deepEqual((await cb.next('online')).keys, [hex(a)]);
  assert.deepEqual(await presence, { t: 'presence', key: hex(b), online: true });

  // Tunnel: A fragt an, beide öffnen die Datenverbindung, Bytes laufen 1:1 durch.
  const incoming = cb.next('incoming');
  ca.send({ t: 'connect', key: hex(b), ref: 7 });
  const ready = await ca.next('ready');
  const inc = await incoming;
  assert.equal(ready.ref, 7);
  assert.equal(inc.from, hex(a));
  assert.equal(inc.token, ready.token);
  const sa = await ca.openData(ready.token);
  const sb = await cb.openData(inc.token);
  t.after(() => {
    sa.destroy();
    sb.destroy();
  });
  const gotB = readOnce(sb);
  sa.write('hallo von A');
  assert.equal(await gotB, 'hallo von A');
  const gotA = readOnce(sa);
  sb.write('hallo von B');
  assert.equal(await gotA, 'hallo von B');
  assert.equal(relay.stats().tunnels, 1);

  // B trennt: A erfährt es.
  const gone = ca.next('presence');
  cb.close();
  assert.deepEqual(await gone, { t: 'presence', key: hex(b), online: false });
});

test('Ohne gegenseitiges Beobachten keine Erreichbarkeit – Tunnel nur auf Anfrage', async (t) => {
  const { relay, port } = await start();
  t.after(() => relay.close());
  const a = KeyPair.generate();
  const stranger = KeyPair.generate();
  const ca = await RelayClient.connect({ host: '127.0.0.1', port, identity: a });
  const cs = await RelayClient.connect({ host: '127.0.0.1', port, identity: stranger });
  t.after(() => {
    ca.close();
    cs.close();
  });
  ca.send({ t: 'watch', keys: [] });
  await ca.next('online');
  cs.send({ t: 'watch', keys: [hex(a)] });
  assert.deepEqual((await cs.next('online')).keys, []);
  // Anfragen darf jeder (z. B. erste Kontaktaufnahme), die App entscheidet über die Annahme.
  const incoming = ca.next('incoming');
  cs.send({ t: 'connect', key: hex(a), ref: 1 });
  assert.equal((await cs.next('ready')).ref, 1);
  assert.equal((await incoming).from, hex(stranger));
  // Nicht verbunden → unavailable.
  cs.send({ t: 'connect', key: 'ab'.repeat(32), ref: 2 });
  assert.equal((await cs.next('unavailable')).ref, 2);
});

test('Zusage (gate): „ready“ erst mit der Datenverbindung des Ziels, Ablehnen sieht aus wie „nicht da“', async (t) => {
  const { relay, port } = await start({ gateTimeoutMs: 300 });
  t.after(() => relay.close());
  const a = KeyPair.generate();
  const b = KeyPair.generate();
  const ca = await RelayClient.connect({ host: '127.0.0.1', port, identity: a });
  const cb = await RelayClient.connect({ host: '127.0.0.1', port, identity: b });
  t.after(() => {
    ca.close();
    cb.close();
  });
  cb.send({ t: 'gate' });
  cb.send({ t: 'watch', keys: [] });
  await cb.next('online');

  // Annehmen: A hört erst „pending“, „ready“ kommt mit B's Datenverbindung – danach läuft der Tunnel wie sonst.
  let incoming = cb.next('incoming');
  ca.send({ t: 'connect', key: hex(b), ref: 1 });
  assert.equal((await ca.next('pending')).ref, 1);
  let readyEarly = false;
  const ready = ca.next('ready').then((m) => {
    readyEarly = true;
    return m;
  });
  const inc = await incoming;
  await wait(50);
  assert.equal(readyEarly, false);
  const sb = await cb.openData(inc.token);
  const r = await ready;
  assert.equal(r.ref, 1);
  assert.equal(r.token, inc.token);
  const sa = await ca.openData(r.token);
  t.after(() => {
    sa.destroy();
    sb.destroy();
  });
  const gotB = readOnce(sb);
  sa.write('hallo');
  assert.equal(await gotB, 'hallo');

  // Ablehnen (etwa blockiert): „unavailable“ wie für ein Gerät, das nicht da ist – nie „ready“.
  incoming = cb.next('incoming');
  ca.send({ t: 'connect', key: hex(b), ref: 2 });
  assert.equal((await ca.next('pending')).ref, 2);
  cb.send({ t: 'decline', token: (await incoming).token });
  assert.equal((await ca.next('unavailable')).ref, 2);

  // Schweigt das Ziel: nach der Frist ebenso „unavailable“.
  incoming = cb.next('incoming');
  ca.send({ t: 'connect', key: hex(b), ref: 3 });
  await incoming;
  assert.equal((await ca.next('unavailable')).ref, 3);
  assert.equal(relay.stats().pending, 0);
});

test('Anfragen sind begrenzt, unbekannte Tokens werden abgewiesen', async (t) => {
  const { relay, port } = await start({ connectsPerMinute: 2 });
  t.after(() => relay.close());
  const a = KeyPair.generate();
  const b = KeyPair.generate();
  const ca = await RelayClient.connect({ host: '127.0.0.1', port, identity: a });
  const cb = await RelayClient.connect({ host: '127.0.0.1', port, identity: b });
  t.after(() => {
    ca.close();
    cb.close();
  });
  cb.send({ t: 'watch', keys: [] });
  await cb.next('online');
  for (let i = 0; i < 2; i++) {
    ca.send({ t: 'connect', key: hex(b), ref: i });
    await ca.next('ready');
  }
  ca.send({ t: 'connect', key: hex(b), ref: 9 });
  assert.equal((await ca.next('unavailable')).ref, 9);

  const bogus = await ca.openData(Buffer.alloc(16, 1).toString('base64'));
  await new Promise((resolve) => bogus.once('close', resolve));
  await wait(10);
  assert.equal(relay.stats().tunnels, 0);
});

test('Ein Gerät hat nur eine Steuerverbindung', async (t) => {
  const { relay, port } = await start();
  t.after(() => relay.close());
  const a = KeyPair.generate();
  const first = await RelayClient.connect({ host: '127.0.0.1', port, identity: a });
  const second = await RelayClient.connect({ host: '127.0.0.1', port, identity: a });
  t.after(() => second.close());
  second.send({ t: 'watch', keys: [] });
  await second.next('online');
  await first.closed;
  assert.equal(relay.stats().clients, 1);
});

async function until(cond, timeoutMs, what) {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (await cond()) return;
    await wait(10);
  }
  throw new Error(`${what} nicht erfüllt`);
}

test('Beobachten: leere Einträge verschwinden, watch ist gedrosselt – das letzte gilt später', async (t) => {
  const { relay, port } = await start({ watchesPerMinute: 2, watchWindowMs: 300 });
  t.after(() => relay.close());
  const a = KeyPair.generate();
  const ca = await RelayClient.connect({ host: '127.0.0.1', port, identity: a });
  t.after(() => ca.close());
  const k1 = 'aa'.repeat(32);
  const k2 = 'bb'.repeat(32);
  const k3 = 'cc'.repeat(32);
  ca.send({ t: 'watch', keys: [k1, k2] });
  await ca.next('online');
  assert.deepEqual([...relay.watchers.keys()].sort(), [k1, k2]);
  ca.send({ t: 'watch', keys: [k2] });
  await ca.next('online');
  assert.deepEqual([...relay.watchers.keys()], [k2], 'k1 beobachtet niemand mehr: weg');
  // Drittes und viertes watch im Fenster: aufgeschoben, nur das letzte wird angewandt.
  const later = ca.next('online');
  ca.send({ t: 'watch', keys: [k3] });
  ca.send({ t: 'watch', keys: [k1, k3] });
  await wait(50);
  assert.deepEqual([...relay.watchers.keys()], [k2], 'noch gedrosselt');
  await later;
  assert.deepEqual([...relay.watchers.keys()].sort(), [k1, k3]);
  ca.close();
  await until(() => relay.watchers.size === 0, 2000, 'nach dem Trennen leer');
});

test('Offene Tunnel-Token je Adresse begrenzt (pendingPerIp)', async (t) => {
  const { relay, port } = await start({ pendingPerIp: 2 });
  t.after(() => relay.close());
  const a = KeyPair.generate();
  const b = KeyPair.generate();
  const ca = await RelayClient.connect({ host: '127.0.0.1', port, identity: a });
  const cb = await RelayClient.connect({ host: '127.0.0.1', port, identity: b });
  t.after(() => {
    ca.close();
    cb.close();
  });
  cb.send({ t: 'watch', keys: [] });
  await cb.next('online');
  const tokens = [];
  for (let i = 0; i < 2; i++) {
    ca.send({ t: 'connect', key: hex(b), ref: i });
    tokens.push((await ca.next('ready')).token);
  }
  ca.send({ t: 'connect', key: hex(b), ref: 9 });
  assert.equal((await ca.next('unavailable')).ref, 9, 'dritter offener Token: abgelehnt');
  assert.equal(relay.pendingByIp.get('127.0.0.1'), 2);
  // Ein Tunnel kommt zustande: sein Token ist nicht mehr offen – wieder Platz.
  const sa = await ca.openData(tokens[0]);
  const sb = await cb.openData(tokens[0]);
  t.after(() => {
    sa.destroy();
    sb.destroy();
  });
  await until(() => relay.stats().tunnels === 1, 2000, 'Tunnel');
  assert.equal(relay.pendingByIp.get('127.0.0.1'), 1);
  ca.send({ t: 'connect', key: hex(b), ref: 10 });
  assert.equal((await ca.next('ready')).ref, 10);
});

test('--exempt-addresses: offene Tunnel-Token ohne Grenze je Adresse für ausgenommene Absender (Mandanten-Gateway)', async (t) => {
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node', limits: { pendingPerIp: 1 }, exemptAddresses: ['127.0.0.1'] });
  const port = await relay.listen(0, '127.0.0.1');
  t.after(() => relay.close());
  const a = KeyPair.generate();
  const b = KeyPair.generate();
  const ca = await RelayClient.connect({ host: '127.0.0.1', port, identity: a });
  const cb = await RelayClient.connect({ host: '127.0.0.1', port, identity: b });
  t.after(() => {
    ca.close();
    cb.close();
  });
  cb.send({ t: 'watch', keys: [] });
  await cb.next('online');
  for (let i = 0; i < 3; i++) {
    ca.send({ t: 'connect', key: hex(b), ref: i });
    assert.equal((await ca.next('ready')).ref, i, `Token ${i} trotz pendingPerIp 1`);
  }
  assert.equal(relay.pendingByIp.get('127.0.0.1'), 3);
  // Ohne Ausnahme: wie bisher begrenzt (Standard: keine Ausnahmen).
  const plain = new Relay({ identity: KeyPair.generate() });
  assert.equal(plain.exempt.size, 0);
  plain.close();
});

test('RelayClient.connect gibt nach der Frist auf, wenn der Node nicht antwortet', async (t) => {
  const net = require('node:net');
  const sockets = [];
  const server = net.createServer((s) => sockets.push(s)); // nimmt an, sagt nichts
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  t.after(() => {
    sockets.forEach((s) => s.destroy());
    server.close();
  });
  const started = Date.now();
  await assert.rejects(RelayClient.connect({ host: '127.0.0.1', port: server.address().port, identity: KeyPair.generate(), timeoutMs: 200 }), /antwortet nicht/);
  assert.ok(Date.now() - started < 2000);
});
