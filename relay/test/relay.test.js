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
