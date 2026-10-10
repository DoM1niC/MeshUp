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
const { API_LEVEL } = require('../src/renderer/phonecompat');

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

/** Verbindet ein Handy und sammelt alles, was es vom Computer bekommt. */
async function connectAndCollect(options) {
  const phone = await connectPhone(options);
  const messages = [];
  phone.onMessage((m) => messages.push(m));
  return { phone, messages };
}

test('Absage mit Grund: anderes Handy gekoppelt, gar keins, Code abgelaufen', async (t) => {
  const { server, store } = setup();
  await server.start();
  t.after(() => server.stop());
  const pairing = parsePairing(server.pairing().uri);
  const address = `127.0.0.1:${server.port}`;

  // Noch kein Handy gekoppelt.
  let rejected = once(server, 'rejected');
  let stranger = await connectAndCollect({ address, desktopKey: pairing.key, identity: KeyPair.generate(), secret: null, name: 'Altes Handy' });
  let e = await rejected;
  assert.equal(e.code, 'REJECTED');
  assert.equal(e.reason, 'not-paired');
  assert.equal(e.phone.name, 'Altes Handy');
  await stranger.phone.closed;
  assert.deepEqual(stranger.messages, [{ t: 'rejected', reason: 'not-paired' }]);

  // Ein anderes Handy koppelt sich; das alte bekommt danach „unknown-phone“.
  const session = once(server, 'session');
  const owner = await connectPhone({ address, desktopKey: pairing.key, identity: KeyPair.generate(), secret: pairing.secret, name: 'Neues Handy' });
  await session;
  assert.equal(store.phone.name, 'Neues Handy');
  rejected = once(server, 'rejected');
  stranger = await connectAndCollect({ address, desktopKey: pairing.key, identity: KeyPair.generate(), secret: null, name: 'Altes Handy' });
  e = await rejected;
  assert.equal(e.reason, 'unknown-phone');
  await stranger.phone.closed;
  assert.deepEqual(stranger.messages, [{ t: 'rejected', reason: 'unknown-phone' }]);
  assert.ok(server.session, 'das gekoppelte Handy bleibt verbunden');

  // Verbrauchter Code.
  rejected = once(server, 'rejected');
  const late = await connectAndCollect({ address, desktopKey: pairing.key, identity: KeyPair.generate(), secret: pairing.secret, name: 'Zu spät' });
  e = await rejected;
  assert.equal(e.reason, 'pairing-expired');
  await late.phone.closed;
  assert.deepEqual(late.messages, [{ t: 'rejected', reason: 'pairing-expired' }]);
  owner.close();
});

test('Hello mit Stufe, App-Version und Push-Adresse; Info des Computers mit Stufe', async (t) => {
  const { server, store } = setup();
  await server.start();
  t.after(() => server.stop());
  const pairing = parsePairing(server.pairing().uri);
  const sessionPromise = once(server, 'session');
  const push = 'https://push.example.org/upAbc?up=1';
  const { phone, messages } = await connectAndCollect({
    address: `127.0.0.1:${server.port}`,
    desktopKey: pairing.key,
    identity: KeyPair.generate(),
    secret: pairing.secret,
    features: { calls: 1, api: 4, appVersion: '0.1.150', push },
  });
  const session = await sessionPromise;
  assert.equal(phone.info.api, API_LEVEL, 'Stufe des Computers');
  assert.equal(session.api, 4);
  assert.equal(session.appVersion, '0.1.150');
  assert.equal(session.push, push);
  assert.equal(store.phone.push, push, 'für Weckrufe auch ohne Verbindung');
  assert.equal(store.phone.appVersion, '0.1.150');
  // Gleich nach dem Annehmen ein Ping – das Handy weiß damit, dass es drin ist.
  await new Promise((r) => setTimeout(r, 50));
  assert.equal(messages[0]?.t, 'ping');
  phone.close();
});

test('Neue Push-Adresse während der Verbindung: gespeichert, gemeldet, bestätigt (Stufe 8)', async (t) => {
  const { server, store } = setup();
  await server.start();
  t.after(() => server.stop());
  const pairing = parsePairing(server.pairing().uri);
  const sessionPromise = once(server, 'session');
  const first = 'https://push.example.org/upAlt?up=1';
  const { phone, messages } = await connectAndCollect({
    address: `127.0.0.1:${server.port}`,
    desktopKey: pairing.key,
    identity: KeyPair.generate(),
    secret: pairing.secret,
    features: { calls: 1, api: 8, appVersion: '0.1.200', push: first },
  });
  const session = await sessionPromise;
  assert.equal(store.phone.push, first);

  const ack = () => new Promise((resolve) => phone.onMessage((m) => m.t === 'pushOk' && resolve(m)));
  // Neues FCM-Token bzw. andere ntfy-Adresse.
  const next = 'https://fcm.example.org/wake/abc';
  let reported = once(server, 'push');
  let confirmed = ack();
  phone.send({ t: 'push', push: next });
  assert.equal((await reported).push, next);
  assert.deepEqual(await confirmed, { t: 'pushOk', push: next });
  assert.equal(session.push, next);
  assert.equal(store.phone.push, next, 'Weckrufe nach einem Verlust nehmen die neue Adresse');
  assert.equal(new Store(store.dir).phone.push, next, 'auch nach einem Neustart');

  // Push aus: Der Computer kann das Handy nicht mehr wecken.
  reported = once(server, 'push');
  confirmed = ack();
  phone.send({ t: 'push', push: null });
  await reported;
  assert.deepEqual(await confirmed, { t: 'pushOk', push: null });
  assert.equal(store.phone.push, null);
  assert.equal(store.phone.appVersion, '0.1.200', 'der Rest bleibt');
  assert.ok(messages.every((m) => m.t !== 'event'), 'nichts an die Oberfläche durchgereicht');
  phone.close();
});

test('Ältere App: Stufe per Nachfrage, „Unbekannte Anfrage“ wird zu OUTDATED', async (t) => {
  const { server } = setup();
  await server.start();
  t.after(() => server.stop());
  const pairing = parsePairing(server.pairing().uri);
  const address = `127.0.0.1:${server.port}`;
  // Erste Desktop-Version der App: kennt nur Chats, Fehler nur als Text.
  const stage1 = (req) => {
    if (req.t === 'chats') return { chats: [] };
    throw new Error('Unbekannte Anfrage');
  };
  const phoneKeys = KeyPair.generate();
  let sessionPromise = once(server, 'session');
  let phone = await connectPhone({ address, desktopKey: pairing.key, identity: phoneKeys, secret: pairing.secret, handler: stage1 });
  let session = await sessionPromise;
  assert.equal(session.api, null);
  const levels = [];
  session.on('api', (a) => levels.push(a));
  assert.equal(await session.detectApi(), 1);
  assert.deepEqual(levels, [1]);
  // Bekannte Stufe: gar nicht erst fragen.
  await assert.rejects(session.request('sendMedia', {}), (e) => e.code === 'OUTDATED');
  assert.deepEqual(await session.request('chats'), { chats: [] });
  phone.close();
  await once(server, 'closed');

  // Stufe 2: die Suche ohne Text klappt.
  const stage2 = (req) => {
    if (req.t === 'search') return { hits: [], ids: [] };
    throw new Error('Unknown request');
  };
  sessionPromise = once(server, 'session');
  phone = await connectPhone({ address, desktopKey: pairing.key, identity: phoneKeys, secret: null, handler: stage2 });
  session = await sessionPromise;
  assert.equal(await session.detectApi(), 2);
  // Kennt das Handy etwas doch nicht (englischer Text), sinkt die Stufe.
  await assert.rejects(session.request('upload', {}), (e) => e.code === 'OUTDATED');
  assert.equal(session.api, 1);
  phone.close();
  await once(server, 'closed');

  // Ab Stufe 4 mit Code; unbekannte Codes behalten den Text des Handys.
  const stage4 = (req) => {
    if (req.t === 'neu' || req.t === 'group') throw Object.assign(new Error('Unbekannte Anfrage'), { code: 'UNKNOWN_REQUEST' });
    throw Object.assign(new Error('Chat nicht gefunden'), { code: 'CHAT_NOT_FOUND' });
  };
  sessionPromise = once(server, 'session');
  phone = await connectPhone({ address, desktopKey: pairing.key, identity: phoneKeys, secret: null, handler: stage4, features: { calls: 1, api: 4 } });
  session = await sessionPromise;
  await assert.rejects(session.request('neu', {}), (e) => e.code === 'OUTDATED');
  assert.equal(session.api, 4, 'unbekannte Anfrage ohne Stufe ändert nichts');
  await assert.rejects(session.request('group', { action: 'neueAktion' }), (e) => e.code === 'OUTDATED');
  assert.equal(session.api, 4, 'selbst gemeldete Stufe bleibt (es ging um etwas innerhalb der Anfrage)');
  await assert.rejects(session.request('open', { chat: 'x' }), (e) => e.code === 'CHAT_NOT_FOUND' && e.message === 'Chat nicht gefunden');
  phone.close();
});

test('Meldet das Handy den Computer ab, vergisst er es', async (t) => {
  const { server, store } = setup();
  await server.start();
  t.after(() => server.stop());
  const first = server.pairing().uri;
  const pairing = parsePairing(first);
  const sessionPromise = once(server, 'session');
  const phone = await connectPhone({ address: `127.0.0.1:${server.port}`, desktopKey: pairing.key, identity: KeyPair.generate(), secret: pairing.secret, features: { api: 4 } });
  await sessionPromise;
  const sessionUri = server.pairing().uri;
  const unlinked = once(server, 'unlinked');
  phone.send({ t: 'unlinked' });
  await unlinked;
  await phone.closed;
  assert.equal(store.phone, null);
  assert.notEqual(server.pairing().uri, sessionUri, 'neuer Code zum Koppeln');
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

test('Reader: Rahmen über Stückgrenzen hinweg; großer Rückstau ohne Kopie je Nachricht', async () => {
  const { EventEmitter } = require('node:events');
  const { Reader, frame } = require('../src/shared/link');
  const socket = new EventEmitter();
  const reader = new Reader(socket);
  // Ein Rahmen in drei Stücken, der nächste im selben Stück wie das Ende des ersten.
  const a = frame(Buffer.from('hallo welt'));
  const b = frame(Buffer.from('zwei'));
  socket.emit('data', a.subarray(0, 1));
  socket.emit('data', a.subarray(1, 5));
  const first = reader.readFrame();
  socket.emit('data', Buffer.concat([a.subarray(5), b]));
  assert.equal(Buffer.from(await first).toString(), 'hallo welt');
  assert.equal(Buffer.from(await reader.readFrame()).toString(), 'zwei');
  assert.equal(reader.length, 0);
  // 20000 Rahmen auf einmal (gut 2 MB): je read nur das Nötige – vorher wurde der Rest jedes Mal kopiert.
  const frames = Array.from({ length: 20000 }, (_, i) => frame(Buffer.from(`nachricht ${i} `.padEnd(100, '.'))));
  socket.emit('data', Buffer.concat(frames.slice(0, 10000)));
  for (const f of frames.slice(10000)) socket.emit('data', f);
  const started = process.hrtime.bigint();
  for (let i = 0; i < 20000; i++) {
    const got = Buffer.from(await reader.readFrame()).toString();
    if (!got.startsWith(`nachricht ${i} `)) assert.fail(`Rahmen ${i}: ${got.slice(0, 20)}`);
  }
  const ms = Number(process.hrtime.bigint() - started) / 1e6;
  assert.equal(reader.length, 0);
  assert.ok(ms < 1500, `${ms.toFixed(0)} ms`);
  // Ausgabe ist eine Kopie: spätere Stücke ändern sie nicht.
  const c = Buffer.from(frame(Buffer.from('abc')));
  socket.emit('data', c);
  const out = await reader.readFrame();
  c.fill(0);
  assert.equal(Buffer.from(out).toString(), 'abc');
});
