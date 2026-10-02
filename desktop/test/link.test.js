'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { KeyPair } = require('../src/main/noise');
const { DesktopServer, discoveryId } = require('../src/main/link');
const { Store } = require('../src/main/store');
const { connectPhone, parsePairing } = require('../tools/phone-sim');

function setup() {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-desktop-'));
  const store = new Store(dir);
  const server = new DesktopServer({ identity: store.identity(), store, name: 'Testrechner', port: 0, extraAddresses: [] });
  return { dir, store, server };
}

const once = (emitter, event) => new Promise((resolve) => emitter.once(event, resolve));

test('Koppeln per QR-Inhalt, danach Verbindung ohne Geheimnis, RPC und Ereignisse', async (t) => {
  const { server, store } = setup();
  await server.start();
  t.after(() => server.stop());
  const pairing = parsePairing(server.pairing().uri);
  const address = `127.0.0.1:${server.port}`;
  assert.deepEqual(pairing.key, server.identity.publicKey);
  assert.equal(pairing.name, 'Testrechner');

  const phoneKeys = KeyPair.generate();
  const handler = (req) => {
    if (req.t === 'chats') return { chats: [{ id: 'c1', title: 'Ben' }] };
    throw new Error('unbekannt');
  };
  const sessionPromise = once(server, 'session');
  const phone = await connectPhone({ address, desktopKey: pairing.key, identity: phoneKeys, secret: pairing.secret, name: 'Annas Handy', handler, features: { calls: 1 } });
  const session = await sessionPromise;
  assert.equal(phone.info.app, 'MeshUp Desktop');
  assert.equal(session.calls, 1, 'Anrufe laut Hello');
  assert.equal(store.phone.key, phoneKeys.publicKey.toString('hex'));
  assert.equal(store.phone.name, 'Annas Handy');

  // Das Handy prüft die Kopplung mit einem Ping.
  const pong = new Promise((resolve) => phone.onMessage((m) => m.t === 'pong' && resolve(m)));
  phone.send({ t: 'ping' });
  await pong;

  // Anfrage vom Computer, Antwort vom Handy.
  assert.deepEqual(await session.request('chats'), { chats: [{ id: 'c1', title: 'Ben' }] });
  await assert.rejects(session.request('kaputt'), /unbekannt/);

  // Ereignisse vom Handy, auch große (mehrere Stücke).
  const big = 'x'.repeat(150000);
  const event = once(session, 'event');
  phone.send({ t: 'event', e: 'messages', chat: 'c1', messages: [{ text: big }] });
  assert.equal((await event).messages[0].text.length, big.length);

  // Das QR-Geheimnis ist verbraucht; neu verbinden geht nur noch mit dem gespeicherten Schlüssel.
  phone.close();
  await once(server, 'closed');
  const second = once(server, 'session');
  const again = await connectPhone({ address, desktopKey: pairing.key, identity: phoneKeys, secret: null, name: 'Annas Handy', handler });
  await second;
  assert.ok(server.session);
  assert.equal(server.session.calls, 0, 'ältere App ohne Anrufe');
  again.close();
});

test('Fremdes Handy ohne gültiges Geheimnis wird abgewiesen', async (t) => {
  const { server } = setup();
  await server.start();
  t.after(() => server.stop());
  const pairing = parsePairing(server.pairing().uri);
  const address = `127.0.0.1:${server.port}`;
  const rejected = once(server, 'rejected');
  const stranger = await connectPhone({ address, desktopKey: pairing.key, identity: KeyPair.generate(), secret: null });
  assert.match((await rejected).message, /Unbekanntes Handy/);
  await stranger.closed;

  const wrong = once(server, 'rejected');
  const guess = await connectPhone({ address, desktopKey: pairing.key, identity: KeyPair.generate(), secret: Buffer.alloc(16, 7) });
  assert.match((await wrong).message, /Kopplungsgeheimnis/);
  await guess.closed;
  assert.equal(server.session, null);
});

test('Abmelden vergisst das Handy und erneuert den QR-Code', async (t) => {
  const { server, store } = setup();
  await server.start();
  t.after(() => server.stop());
  const first = server.pairing().uri;
  const pairing = parsePairing(first);
  const phoneKeys = KeyPair.generate();
  const session = once(server, 'session');
  const phone = await connectPhone({ address: `127.0.0.1:${server.port}`, desktopKey: pairing.key, identity: phoneKeys, secret: pairing.secret });
  await session;
  server.unlink();
  await phone.closed;
  assert.equal(store.phone, null);
  assert.notEqual(server.pairing().uri, first);
});

test('Schlüssel bleibt über Neustarts gleich; Kennung wie auf dem Handy', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-desktop-'));
  const a = new Store(dir).identity();
  const b = new Store(dir).identity();
  assert.deepEqual(a.publicKey, b.publicKey);
  assert.match(discoveryId(a.publicKey), /^[0-9a-f]{16}$/);
});
