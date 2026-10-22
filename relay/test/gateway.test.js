'use strict';

/**
 * Bridge-Gateway (src/gateway) mit echtem Mesh-Node (relay.js, im Prozess), simulierter Bridge (fake-bridge.js) und
 * simulierten App-Geräten (sim-device.js). Abnahme P2 (Plan §10): Kopplung, Text über Mesh-Node und LAN, Fan-out an
 * mehrere Geräte, Zweitgerät sendet über die Absender-Hülle, widerrufenes Gerät wird abgewiesen, Offline-Gerät bekommt
 * nach der Rückkehr alles (auch über einen Neustart), Weckruf an eine ntfy-Adresse, Bridge-Link mit seq/ack und
 * Schnappschuss, Kompatibilitätsmodus.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const http = require('node:http');
const { KeyPair } = require('../src/noise');
const { Relay } = require('../src/relay');
const { Gateway } = require('../src/gateway/gateway');
const payload = require('../src/mesh/payload');
const { FrameType } = require('../src/mesh/securelink');
const devicelist = require('../src/mesh/devicelist');
const { FakeBridge, SERVER } = require('./fake-bridge');
const { SimDevice, signedList, APP_FEATURES, NETWORKS } = require('./sim-device');

const wait = (ms) => new Promise((r) => setTimeout(r, ms));

async function until(cond, timeoutMs = 4000, what = 'Bedingung') {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (await cond()) return;
    await wait(20);
  }
  throw new Error(`${what} nicht erfüllt`);
}

let seq = 0;

async function setup(t, { compat = true, listen = false, wakeIntervalMs, name = 'Test-Bridge' } = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gw-${process.pid}-${seq++}-`));
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const socketPath = path.join(dir, 'link.sock');
  const bridge = new FakeBridge({ socketPath });
  await bridge.listen();
  const logs = [];
  // Wann das Gateway einen Weckruf abschickt (nicht, wann er hier ankommt – unter Last kann das schwanken).
  const sends = [];
  const ctx = { dir, relay, port, bridge, logs, devices: [], sends };
  ctx.options = {
    dataDir: path.join(dir, 'gw'),
    nodes: [`127.0.0.1:${port}`],
    listen: listen ? '127.0.0.1:0' : null,
    bridgeSocket: socketPath,
    name,
    compat,
    wakeInsecure: true,
    wakeIntervalMs,
    fetch: (url, init) => {
      sends.push(Date.now());
      return globalThis.fetch(url, init);
    },
    log: (m) => logs.push(m),
  };
  ctx.gw = new Gateway(ctx.options);
  await ctx.gw.start();
  ctx.B = ctx.gw.myKey;
  await until(() => ctx.gw.bridge.connected, 3000, 'Bridge-Link');
  t.after(async () => {
    for (const d of ctx.devices) d.close();
    await ctx.gw.stop();
    bridge.close();
    relay.close();
    fs.rmSync(dir, { recursive: true, force: true });
  });
  return ctx;
}

async function restart(ctx) {
  await ctx.gw.stop();
  ctx.gw = new Gateway(ctx.options);
  await ctx.gw.start();
  await until(() => ctx.gw.bridge.connected, 3000, 'Bridge-Link nach Neustart');
}

function device(ctx, opts = {}) {
  const d = new SimDevice({ keys: KeyPair.generate(), ...opts });
  ctx.devices.push(d);
  return d;
}

async function online(ctx, d) {
  await d.connectRelay(ctx.port, [ctx.B]);
  d.connectTo(ctx.B);
  await d.waitLink();
  await until(() => ctx.gw.peers.hasSession(d.key), 3000, 'Sitzung beim Gateway');
}

const text = (s) => ({ $type: 'msg', id: `m-${Math.random().toString(36).slice(2)}`, sentAt: Date.now(), text: s });

/** Koppeln wie eine unveränderte App: Kontakt hinzufügen (Tunnel), dann den Code als erste Nachricht. */
async function pair(ctx, d) {
  const r = ctx.gw.startPairing();
  if (!d.link) await online(ctx, d);
  d.send(ctx.B, text(r.code));
  await d.waitFor((p) => p.$type === 'msg' && p.text.startsWith('✓ Gekoppelt'), 4000, 'Begrüßung');
  return r;
}

test('Kopplung: vorher nimmt das Gateway nichts an; Code als Text bindet das Konto; Fremde bleiben draußen', async (t) => {
  const ctx = await setup(t);
  const a = device(ctx, { name: 'Anna' });
  await online(ctx, a);
  // Vor der Kopplung: quittiert, aber ohne Folgen.
  await a.send(ctx.B, text('Hallo?')).acked;
  await wait(200);
  assert.equal(a.inbox.length, 0);
  const r = ctx.gw.startPairing();
  assert.match(r.bridge, /^meshup:\/\/bridge\?k=[A-Za-z0-9_-]{43}&s=[A-Za-z0-9_-]{22}&a=127\.0\.0\.1%3A\d+&n=Test-Bridge&v=1$/);
  assert.match(r.contact, /^meshup:\/\/add\?k=[A-Za-z0-9_-]{43}&n=Test-Bridge$/);
  // Falscher Code zählt als Fehlversuch, der richtige bindet.
  await a.send(ctx.B, text('/pair AAAAAAAAAAAAAAAAAAAAAA')).acked;
  assert.equal(ctx.gw.owner.bound, false);
  a.send(ctx.B, text(r.code));
  await a.waitFor((p) => p.$type === 'profile' && p.name === 'Test-Bridge', 4000, 'Profil');
  await a.waitFor((p) => p.$type === 'msg' && p.text.startsWith('✓ Gekoppelt'));
  assert.equal(ctx.gw.owner.account, a.key);
  // Ein anderes Konto: dieselbe Kopplung ist verbraucht, nichts geht durch.
  const x = device(ctx, { name: 'Fremd' });
  await online(ctx, x);
  await x.send(ctx.B, text(r.code)).acked;
  await x.send(ctx.B, text('@Dominic Hallo')).acked;
  await wait(200);
  assert.equal(x.inbox.length, 0);
  assert.equal(ctx.gw.owner.account, a.key);
  assert.equal(ctx.bridge.sent.length, 0);
  // Ohne --replace keine neue Kopplung.
  assert.throws(() => ctx.gw.startPairing(), /Schon gekoppelt/);
});

test('Text über den Mesh-Node und über LAN (Kompatibilitätsmodus), Zustellstand und Echo', async (t) => {
  const ctx = await setup(t, { listen: true });
  const { chatId } = ctx.bridge.setupDm();
  const a = device(ctx, { name: 'Anna' });
  await pair(ctx, a);
  await until(() => Object.keys(ctx.gw.state.data.chats).length === 1, 3000, 'Chat im Spiegel');
  // Netz → App über den Mesh-Node.
  const ev = ctx.bridge.incoming(chatId, `@whatsapp_lid-227100908883975:${SERVER}`, 'Hallo vom Handy');
  const got = await a.waitFor((p) => p.$type === 'msg' && p.text === '[WA] Dominic: Hallo vom Handy');
  assert.equal(got.payload.id, ev);
  assert.equal(ctx.gw.peers.session(a.key).kind, 'relay');
  // App → Netz: Antwort auf die [WA]-Nachricht geht an deren Chat, als Antwort; die Quittung kommt erst mit net.ack.
  const reply = { ...text('P2-Test: Antwort'), replyTo: ev };
  const sent = a.send(ctx.B, reply);
  await sent.acked;
  const s = ctx.bridge.sent.at(-1);
  assert.equal(s.chatId, chatId);
  assert.equal(s.txn, reply.id);
  assert.deepEqual({ ...s.inner }, { type: 'msg', text: 'P2-Test: Antwort', replyTo: ev });
  // Echo der eigenen Sendung erscheint nicht noch einmal.
  await wait(150);
  assert.ok(!a.inbox.some((i) => i.payload.text?.includes('Ich → Dominic: P2-Test')));
  // Gelesen im Netz → blau in der App.
  ctx.bridge.emitDurable('net.receipt', { chatId, reader: `@whatsapp_lid-227100908883975:${SERVER}`, upTo: ctx.gw.compat.data.sent[reply.id].eventId, at: Date.now() });
  const rr = await a.waitFor((p) => p.$type === 'read');
  assert.deepEqual(rr.payload.ids, [reply.id]);
  // Jetzt über LAN: die bessere Verbindung ersetzt die über den Node.
  await a.connectLan(ctx.gw.peers.lanPort);
  await until(() => ctx.gw.peers.session(a.key)?.kind === 'lan', 3000, 'LAN-Sitzung');
  ctx.bridge.incoming(chatId, `@whatsapp_lid-227100908883975:${SERVER}`, 'Über LAN');
  await a.waitFor((p) => p.text === '[WA] Dominic: Über LAN');
  const viaLan = a.send(ctx.B, text('@Dominic P2-Test: über LAN'));
  await viaLan.acked;
  assert.equal(ctx.bridge.sent.at(-1).inner.text, 'P2-Test: über LAN');
});

test('Doppelte Verbindung: Was über die weichende noch ankommt, liest das Gateway, solange es die bestehende prüft', async (t) => {
  const ctx = await setup(t, { listen: true });
  const { chatId } = ctx.bridge.setupDm();
  const a = device(ctx, { name: 'Anna' });
  await pair(ctx, a);
  await until(() => Object.keys(ctx.gw.state.data.chats).length === 1, 3000, 'Chat im Spiegel');
  await a.connectLan(ctx.gw.peers.lanPort);
  await until(() => ctx.gw.peers.session(a.key)?.kind === 'lan' && a.links.size === 1, 3000, 'nur noch LAN');
  // Ein zweiter Tunnel über den Mesh-Node: Für das Gateway weicht er der LAN-Verbindung (erst nachdem sie auf PING
  // geantwortet hat). Das Gerät schickt sofort darüber – wie eine App, die den Tunnel als Erstes fertig hat.
  const typing = [];
  ctx.bridge.on('notify', (m) => m.t === 'net.typing' && typing.push(m.b));
  const relayLink = new Promise((resolve) => a.once('link', resolve));
  a.connectTo(ctx.B);
  const l = await relayLink;
  assert.equal(l.medium, 0);
  l.send(FrameType.NET_SIGNAL, payload.encodeClass('NetSignal', { chatId, typing: true, user: null, recording: false, timeoutMs: 0 }));
  await until(() => l.closed, 8000, 'weichende Verbindung geschlossen');
  await until(() => typing.length === 1, 3000, 'Tippen über die weichende Verbindung');
  assert.equal(typing[0].chatId, chatId);
  assert.equal(ctx.gw.peers.session(a.key).kind, 'lan');
});

test('Fan-out an alle Geräte, Zweitgerät sendet über die Absender-Hülle, widerrufenes Gerät wird abgewiesen', async (t) => {
  const ctx = await setup(t);
  const { chatId } = ctx.bridge.setupDm();
  const aKeys = KeyPair.generate();
  const d1Keys = KeyPair.generate();
  const rKeys = KeyPair.generate();
  const v1 = signedList(aKeys, 1, [{ keys: d1Keys }, { keys: rKeys, kind: devicelist.KIND.TABLET }]);
  const a = device(ctx, { keys: aKeys, name: 'A', listVersion: 1, list: v1 });
  await pair(ctx, a);
  a.send(ctx.B, { $type: 'devices', body: v1.body, sig: v1.sig });
  await until(() => ctx.gw.owner.listVersion === 1, 3000, 'Liste v1');
  assert.equal(ctx.gw.owner.devices().length, 3);
  const d1 = device(ctx, { keys: d1Keys, account: a.key, name: 'D1', list: v1, listVersion: 1, push: 'http://127.0.0.1:1/d1' });
  const r = device(ctx, { keys: rKeys, account: a.key, name: 'R', list: v1, listVersion: 1 });
  await online(ctx, d1);
  await online(ctx, r);
  // Fan-out: jedes Gerät bekommt seinen eigenen Umschlag in der Mehrgeräte-Hülle mit Listenversion 1.
  ctx.bridge.incoming(chatId, `@whatsapp_lid-227100908883975:${SERVER}`, 'An alle Geräte');
  for (const d of [a, d1, r]) {
    const item = await d.waitFor((p) => p.text === '[WA] Dominic: An alle Geräte', 4000, `Fan-out an ${d.name}`);
    assert.equal(item.hull?.listVersion, 1);
  }
  // Das Zweitgerät schreibt – mit Liste und Push-Adresse in der Absender-Hülle.
  const fromD1 = d1.send(ctx.B, text('@Dominic P2-Test: vom Zweitgerät'));
  await fromD1.acked;
  assert.equal(ctx.bridge.sent.at(-1).inner.text, 'P2-Test: vom Zweitgerät');
  assert.equal(ctx.gw.owner.info(d1.key).push, 'http://127.0.0.1:1/d1');
  // Version 2 widerruft R.
  const v2 = signedList(aKeys, 2, [{ keys: d1Keys }], [rKeys.publicKey]);
  a.send(ctx.B, { $type: 'devices', body: v2.body, sig: v2.sig });
  await until(() => ctx.gw.owner.listVersion === 2, 3000, 'Liste v2');
  assert.deepEqual(ctx.gw.owner.devices().sort(), [a.key, d1.key].sort());
  // R schickt noch – mit der alten Liste in der Hülle: abgewiesen (quittiert, aber nicht gesendet).
  const before = ctx.bridge.sent.length;
  if (!r.link) await online(ctx, r).catch(() => {});
  if (r.link) {
    r.send(ctx.B, text('@Dominic Ich bin widerrufen'));
    await wait(300);
  }
  assert.equal(ctx.bridge.sent.length, before);
  assert.ok(ctx.logs.some((l) => l.includes('Abgewiesen') && l.includes(r.key.slice(0, 8))) || !r.link);
  // Neue Ereignisse gehen nur noch an A und D1.
  ctx.bridge.incoming(chatId, `@whatsapp_lid-227100908883975:${SERVER}`, 'Nach dem Widerruf');
  await a.waitFor((p) => p.text === '[WA] Dominic: Nach dem Widerruf');
  await d1.waitFor((p) => p.text === '[WA] Dominic: Nach dem Widerruf');
  await wait(200);
  assert.ok(!r.inbox.some((i) => i.payload.text === '[WA] Dominic: Nach dem Widerruf'));
  assert.equal(ctx.gw.queue.count(r.key), 0);
});

test('Offline-Gerät bekommt nach der Rückkehr alles – auch nach einem Neustart des Gateways', async (t) => {
  const ctx = await setup(t);
  const { chatId } = ctx.bridge.setupDm();
  const a = device(ctx, { name: 'Anna' });
  await pair(ctx, a);
  a.close();
  await until(() => !ctx.gw.peers.hasSession(a.key), 3000, 'getrennt');
  const ids = [1, 2, 3].map((i) => ctx.bridge.incoming(chatId, `@whatsapp_lid-227100908883975:${SERVER}`, `Offline ${i}`));
  await until(() => ctx.gw.queue.count(a.key) >= 3 && ctx.bridge.outbox.length === 0, 3000, 'in der Warteschlange und bestätigt');
  // Auf der Platte nichts im Klaren.
  const qdir = path.join(ctx.options.dataDir, 'queue', a.key.slice(0, 16));
  for (const f of fs.readdirSync(qdir)) assert.ok(!fs.readFileSync(path.join(qdir, f)).includes(Buffer.from('Offline')));
  await restart(ctx);
  assert.equal(ctx.gw.queue.count(a.key), 3 + 0);
  const back = new SimDevice({ keys: a.keys, name: 'Anna wieder' });
  ctx.devices.push(back);
  await online(ctx, back);
  for (let i = 0; i < 3; i++) {
    const item = await back.waitFor((p) => p.text === `[WA] Dominic: Offline ${i + 1}`);
    assert.equal(item.payload.id, ids[i]);
  }
  await until(() => ctx.gw.queue.count(a.key) === 0, 3000, 'Warteschlange leer nach DONE');
});

test('Weckruf an die ntfy-Adresse: höchstens einmal je Abstand, stille Ereignisse wecken nicht', async (t) => {
  const posts = [];
  const ntfy = http.createServer((req, res) => {
    let body = '';
    req.on('data', (d) => {
      body += d;
    });
    req.on('end', () => {
      posts.push({ url: req.url, body, ttl: req.headers.ttl, urgency: req.headers.urgency, at: Date.now() });
      res.writeHead(200, { 'content-type': 'application/json' });
      res.end('{"id":"x"}');
    });
  });
  await new Promise((r) => ntfy.listen(0, '127.0.0.1', r));
  t.after(() => ntfy.close());
  const ctx = await setup(t, { wakeIntervalMs: 500 });
  const { chatId } = ctx.bridge.setupDm();
  const a = device(ctx, { name: 'Anna' });
  await pair(ctx, a);
  const push = `http://127.0.0.1:${ntfy.address().port}/upMeshUpTest?up=1`;
  await a.send(ctx.B, { $type: 'profile', name: 'Anna', version: 2, pushEndpoint: push }).acked;
  assert.equal(ctx.gw.owner.info(a.key).push, push);
  a.close();
  await until(() => !ctx.gw.peers.hasSession(a.key), 3000, 'getrennt');
  posts.length = 0;
  ctx.bridge.incoming(chatId, `@whatsapp_lid-227100908883975:${SERVER}`, 'Wach auf');
  await until(() => posts.length === 1, 3000, 'erster Weckruf');
  assert.equal(posts[0].url, '/upMeshUpTest?up=1');
  assert.equal(posts[0].body, 'wake');
  assert.equal(posts[0].ttl, '60');
  assert.equal(posts[0].urgency, 'high');
  ctx.bridge.incoming(chatId, `@whatsapp_lid-227100908883975:${SERVER}`, 'Gleich noch eine');
  await wait(200);
  // Gezählt, wann das Gateway abschickt: Kam der erste Ruf unter Last spät an, kann der aufgeschobene schon unterwegs sein.
  assert.ok(ctx.sends.length === 1 || ctx.sends[1] - ctx.sends[0] >= 450, 'nicht öfter als der Abstand erlaubt');
  await until(() => posts.length === 2, 2000, 'aufgeschobener Weckruf');
  assert.ok(ctx.sends[1] - ctx.sends[0] >= 450, `Abstand ${ctx.sends[1] - ctx.sends[0]} ms`);
  // Still (stummer Chat, Status, Verlauf): kein Weckruf, aber trotzdem in der Warteschlange.
  await wait(600);
  const queued = ctx.gw.queue.count(a.key);
  ctx.bridge.incoming(chatId, `@whatsapp_lid-227100908883975:${SERVER}`, 'Leise', { silent: true });
  ctx.bridge.emitDurable('net.backfill', { chatId, events: [{ network: 'whatsapp', chatId, eventId: `$bf:${SERVER}`, sender: `@whatsapp_x:${SERVER}`, at: 1, inner: { type: 'msg', text: 'alt' } }] });
  await wait(900);
  assert.equal(ctx.sends.length, 2);
  assert.equal(posts.length, 2);
  // Kompatibilitätsmodus zeigt Stilles nicht; Net*-Geräte bekämen es, ein Gerät ohne bekommt nichts Zusätzliches.
  assert.equal(ctx.gw.queue.count(a.key), queued);
});

test('Unquittierte Umschläge wecken nicht jede Minute: erneut nur nach 1, 5, 15, 60 min, dann nicht mehr', async (t) => {
  // Fehlerbericht „Aktive Apps“: Kann die App einen Umschlag nicht verarbeiten, quittiert sie ihn nicht – die Abfrage im
  // Gateway (sweep, jede Minute) weckte das Handy dann bis zum Ablauf nach 14 Tagen jede Minute.
  const posts = [];
  const ntfy = http.createServer((req, res) => {
    req.resume();
    req.on('end', () => {
      posts.push(Date.now());
      res.writeHead(200);
      res.end();
    });
  });
  await new Promise((r) => ntfy.listen(0, '127.0.0.1', r));
  t.after(() => ntfy.close());
  const ctx = await setup(t, { wakeIntervalMs: 20 });
  const { chatId } = ctx.bridge.setupDm();
  const a = device(ctx, { name: 'Anna' });
  await pair(ctx, a);
  await a.send(ctx.B, { $type: 'profile', name: 'Anna', version: 2, pushEndpoint: `http://127.0.0.1:${ntfy.address().port}/up?up=1` }).acked;
  // Verbunden, aber die Verarbeitung scheitert: Der Umschlag kommt an, die Quittung bleibt aus.
  a.acking = false;
  const before = a.inbox.length;
  ctx.bridge.incoming(chatId, `@whatsapp_lid-227100908883975:${SERVER}`, 'Unverdaulich');
  await until(() => a.inbox.length > before, 3000, 'übergeben');
  assert.ok(ctx.gw.queue.wakeSince(a.key), 'unquittiert bleibt er in der Warteschlange');
  a.close();
  await until(() => !ctx.gw.peers.hasSession(a.key), 3000, 'getrennt');
  await wait(100);
  // Gezählt wird, was das Gateway abschickt (ctx.sends, gleich beim sweep) – nicht die Ankunft beim Test-Server, die sich
  // unter Last verzögert.
  assert.equal(ctx.sends.length, 0, 'beim Trennen kein sofortiger Weckruf für schon Übergebenes');
  ctx.gw.sweep();
  await wait(60);
  assert.equal(ctx.sends.length, 0, 'die Abfrage jede Minute weckt nicht');
  // Uhr vorstellen: erneut nur nach den Abständen, dann gar nicht mehr.
  const base = Date.now();
  let offset = 0;
  ctx.gw.now = () => base + offset;
  const sweepAt = async (ms) => {
    offset = ms;
    ctx.gw.sweep();
    await wait(60);
  };
  await sweepAt(61 * 1000);
  assert.equal(ctx.sends.length, 1, 'nach einer Minute einmal');
  await sweepAt(2 * 60 * 1000);
  assert.equal(ctx.sends.length, 1, 'nicht schon wieder');
  await sweepAt(7 * 60 * 1000);
  assert.equal(ctx.sends.length, 2, 'nach fünf weiteren Minuten');
  await sweepAt(23 * 60 * 1000);
  assert.equal(ctx.sends.length, 3);
  await sweepAt(84 * 60 * 1000);
  assert.equal(ctx.sends.length, 4);
  await sweepAt(5 * 3600 * 1000);
  await sweepAt(24 * 3600 * 1000);
  assert.equal(ctx.sends.length, 4, 'danach nicht mehr – der Umschlag geht mit, sobald sich das Gerät verbindet');
  await until(() => posts.length === 4, 3000, 'alle vier Weckrufe angekommen');
  // Neues Weckendes weckt wie immer.
  ctx.bridge.incoming(chatId, `@whatsapp_lid-227100908883975:${SERVER}`, 'Neu');
  await until(() => posts.length === 5, 3000, 'Weckruf für Neues');
  // Das Gerät verbindet sich, quittiert diesmal: alles weg, die Zählung fängt von vorn an.
  a.acking = true;
  await online(ctx, a);
  await until(() => ctx.gw.queue.count(a.key) === 0, 3000, 'Warteschlange leer nach DONE');
  assert.equal(ctx.gw.rewakes.has(a.key), false);
});

test('Kompatibilitätsmodus: Gruppen, Bearbeiten, Löschen, Reaktionen, Fehler, Befehle', async (t) => {
  const ctx = await setup(t);
  const { chatId } = ctx.bridge.setupDm();
  const anna = `@whatsapp_lid-1111:${SERVER}`;
  const group = `!grp:${SERVER}`;
  ctx.bridge.emitDurable('net.ghost', { ghostId: anna, network: 'whatsapp', name: 'Anna' });
  ctx.bridge.emitDurable('net.chat', { chatId: group, network: 'whatsapp', kind: 'group', name: 'Familie Müller', members: [{ id: anna, membership: 'join', name: 'Anna' }] });
  const a = device(ctx, { name: 'Ich' });
  await pair(ctx, a);
  await until(() => Object.keys(ctx.gw.state.data.chats).length === 2, 3000, 'Chats');
  const dm = ctx.bridge.incoming(chatId, `@whatsapp_lid-227100908883975:${SERVER}`, 'Hallo');
  await a.waitFor((p) => p.text === '[WA] Dominic: Hallo');
  const g = ctx.bridge.incoming(group, anna, 'Hi zusammen');
  await a.waitFor((p) => p.text === '[WA] Familie Müller › Anna: Hi zusammen');
  // Gruppenname mit Leerzeichen über @, danach ohne @ an denselben Chat.
  await a.send(ctx.B, text('@Familie Müller P2-Test: an die Gruppe')).acked;
  assert.equal(ctx.bridge.sent.at(-1).chatId, group);
  await a.send(ctx.B, text('P2-Test: nochmal')).acked;
  assert.equal(ctx.bridge.sent.at(-1).chatId, group);
  await a.send(ctx.B, text('@dom P2-Test: Teil des Namens')).acked;
  assert.equal(ctx.bridge.sent.at(-1).chatId, chatId);
  // Reaktion in der App auf die [WA]-Nachricht → Reaktion im Netz.
  await a.send(ctx.B, { $type: 'react', messageId: g, emoji: '👍', at: Date.now() }).acked;
  await until(() => ctx.bridge.sent.at(-1).inner.type === 'react', 2000, 'Reaktion');
  assert.deepEqual({ ...ctx.bridge.sent.at(-1).inner }, { type: 'react', messageId: g, emoji: '👍', at: ctx.bridge.sent.at(-1).inner.at });
  // Aus dem Netz bearbeitet, gelöscht, reagiert.
  ctx.bridge.emitDurable('net.event', { network: 'whatsapp', chatId, eventId: `$ed:${SERVER}`, sender: `@whatsapp_lid-227100908883975:${SERVER}`, at: Date.now(), inner: { type: 'edit', id: dm, text: 'Hallo!!', editedAt: Date.now() } });
  const edit = await a.waitFor((p) => p.$type === 'edit');
  assert.equal(edit.payload.id, dm);
  assert.equal(edit.payload.text, '[WA] Dominic: Hallo!!');
  ctx.bridge.emitDurable('net.event', { network: 'whatsapp', chatId: group, eventId: `$rx:${SERVER}`, sender: anna, at: Date.now(), inner: { type: 'react', messageId: g, emoji: '❤️' } });
  const react = await a.waitFor((p) => p.$type === 'react');
  assert.equal(react.payload.messageId, g);
  ctx.bridge.emitDurable('net.event', { network: 'whatsapp', chatId, eventId: `$del:${SERVER}`, sender: `@whatsapp_lid-227100908883975:${SERVER}`, at: Date.now(), inner: { type: 'delete', ids: [dm] } });
  const del = await a.waitFor((p) => p.$type === 'delete');
  assert.deepEqual(del.payload.ids, [dm]);
  // Anruf als Hinweis.
  ctx.bridge.emitDurable('net.event', { network: 'whatsapp', chatId, eventId: `$call:${SERVER}`, sender: `@whatsapp_lid-227100908883975:${SERVER}`, at: Date.now(), inner: { type: 'notice', kind: 'call', text: 'Eingehender Anruf' } });
  await a.waitFor((p) => p.text?.startsWith('[WA] Dominic: ☎ Eingehender Anruf'));
  // Scheitert die Sendung im Netz, kommt ein Hinweis – und die Quittung trotzdem.
  ctx.bridge.failSend = { code: 'not_logged_in', message: 'nicht angemeldet', retryable: false };
  await a.send(ctx.B, text('@Dominic P2-Test: geht nicht')).acked;
  await a.waitFor((p) => p.text === '⚠ Nicht gesendet an Dominic: nicht angemeldet');
  ctx.bridge.failSend = null;
  // Befehle.
  a.send(ctx.B, text('/chats'));
  const list = await a.waitFor((p) => p.text?.startsWith('1. '));
  assert.match(list.payload.text, /Familie Müller \(Gruppe\) \[WA\]/);
  a.send(ctx.B, text('/status'));
  const status = await a.waitFor((p) => p.text?.startsWith('Bridge „Test-Bridge“'));
  assert.match(status.payload.text, /meshup-bridge v0\.1\.0-test: verbunden/);
  assert.match(status.payload.text, /WA: CONNECTED/);
  a.send(ctx.B, text('@Niemand Hallo'));
  await a.waitFor((p) => p.text?.startsWith('Keinen Chat „Niemand“'));
});

test('Ohne Kompatibilitätsmodus: Hinweis statt Text, unveränderte Apps bekommen keine Netz-Nachrichten', async (t) => {
  const ctx = await setup(t, { compat: false });
  const { chatId } = ctx.bridge.setupDm();
  const a = device(ctx, { name: 'Anna' });
  await pair(ctx, a);
  a.send(ctx.B, text('Hallo Bridge'));
  await a.waitFor((p) => p.text?.startsWith('Diese App zeigt Netz-Chats noch nicht an'));
  const before = a.inbox.length;
  ctx.bridge.incoming(chatId, `@whatsapp_lid-227100908883975:${SERVER}`, 'Unsichtbar');
  await until(() => ctx.bridge.outbox.length === 0, 2000, 'bestätigt');
  await wait(200);
  assert.equal(a.inbox.length, before);
  assert.equal(ctx.gw.queue.count(a.key), 0);
  // Einschalten per Befehl.
  a.send(ctx.B, text('/kompat an'));
  await a.waitFor((p) => p.text?.startsWith('Kompatibilitätsmodus an'));
  ctx.bridge.incoming(chatId, `@whatsapp_lid-227100908883975:${SERVER}`, 'Jetzt sichtbar');
  await a.waitFor((p) => p.text === '[WA] Dominic: Jetzt sichtbar');
});

test('Geräte mit Net*-Payloads: NetPair, Schnappschuss, NetEvent, NetSend mit Echo, NetRead gespiegelt', async (t) => {
  const ctx = await setup(t);
  const { chatId, ghostId } = ctx.bridge.setupDm();
  const aKeys = KeyPair.generate();
  const d1Keys = KeyPair.generate();
  const v1 = signedList(aKeys, 1, [{ keys: d1Keys }]);
  const a = device(ctx, { keys: aKeys, name: 'A', features: APP_FEATURES | NETWORKS, list: v1, listVersion: 1 });
  await online(ctx, a);
  const r = ctx.gw.startPairing();
  const secret = Buffer.from(r.bridge.match(/s=([A-Za-z0-9_-]+)/)[1], 'base64url');
  a.send(ctx.B, { $type: 'net-pair', secret, name: 'A' });
  for (const type of ['net-hello', 'net-state', 'net-chat', 'net-ghost']) await a.waitFor((p) => p.$type === type, 4000, type);
  // Die Kopplung bestätigt ein NetResult – die Begrüßung als Text bekommen nur ältere Apps.
  await a.waitFor((p) => p.$type === 'net-result' && p.id === 'net-pair' && p.ok, 4000, 'NetResult der Kopplung');
  assert.ok(!a.inbox.some((i) => i.payload.$type === 'msg' && i.payload.text?.startsWith('✓ Gekoppelt')));
  const hello = a.inbox.find((i) => i.payload.$type === 'net-hello').payload;
  assert.equal(hello.version, 'v0.1.0-test');
  assert.equal(hello.connected, true);
  assert.equal(hello.networks[0].id, 'whatsapp');
  assert.equal(hello.owner, '@a_00000000:bridge.meshup.invalid');
  // Der Name des Gateways: die App nimmt ihn für „Verbundene Netze“ (sonst bliebe der aus dem Kopplungslink).
  assert.equal(hello.name, ctx.gw.name);
  // Kein Text im Kompatibilitätsmodus für dieses Gerät – es versteht die Net*-Payloads.
  const ev = ctx.bridge.incoming(chatId, ghostId, 'Netz-Ereignis');
  const got = await a.waitFor((p) => p.$type === 'net-ev' && p.eventId === ev);
  const inner = payload.decodePayload(got.payload.inner);
  assert.deepEqual([inner.$type, inner.id, inner.text], ['msg', ev, 'Netz-Ereignis']);
  assert.ok(!a.inbox.some((i) => i.payload.text?.startsWith('[WA]')));
  // Liste mit Zweitgerät; NetSend vom Hauptgerät, Echo und NetAck an beide.
  a.send(ctx.B, { $type: 'devices', body: v1.body, sig: v1.sig });
  await until(() => ctx.gw.owner.listVersion === 1, 3000, 'Liste');
  const d1 = device(ctx, { keys: d1Keys, account: a.key, name: 'D1', features: APP_FEATURES | NETWORKS, list: v1, listVersion: 1 });
  await online(ctx, d1);
  const msg = { $type: 'msg', id: 'txn-net-1', sentAt: Date.now(), text: 'P2-Test: NetSend' };
  a.send(ctx.B, { $type: 'net-send', chatId, txn: msg.id, inner: payload.encodePayload(msg) });
  await until(() => ctx.bridge.sent.some((s) => s.txn === 'txn-net-1'), 3000, 'net.send');
  const sentAt = Date.now();
  for (const d of [a, d1]) {
    const ack = await d.waitFor((p) => p.$type === 'net-ack' && p.txn === 'txn-net-1' && p.ok, 4000, `NetAck an ${d.name}`);
    // Mit der Zeit des Gateways (die Bridge nennt keine) – für „Zugestellt“ in der Nachrichteninfo.
    assert.ok(ack.payload.at >= sentAt - 1000 && ack.payload.at <= Date.now(), `at ${ack.payload.at}`);
    await d.waitFor((p) => p.$type === 'net-ev' && p.txn === 'txn-net-1' && p.fromMe, 4000, `Echo an ${d.name}`);
  }
  // Laufzeit bis zur Bestätigung auf dem Gerät (sendtrace.js) – nur für das sendende, nicht für D1.
  await until(() => ctx.logs.some((l) => l.startsWith('Sendung txn-net- bestätigt: Handy→Gateway ')), 3000, 'Laufzeit im Log');
  await wait(200);
  assert.equal(ctx.logs.filter((l) => l.startsWith('Sendung txn-net- bestätigt')).length, 1);
  // Zustellung ohne Zeit von der Bridge: ebenso gestempelt; Lesebestätigung mit der Zeit des Netzes bleibt, wie sie ist.
  ctx.bridge.emitDurable('net.ack', { chatId, eventId: '$zugestellt:bridge.meshup.invalid', ok: true, deliveredTo: [ghostId] });
  const delivered = await a.waitFor((p) => p.$type === 'net-ack' && p.eventId === '$zugestellt:bridge.meshup.invalid', 4000, 'Zustellung');
  assert.deepEqual(delivered.payload.deliveredTo, [ghostId]);
  assert.ok(delivered.payload.at >= sentAt - 1000);
  ctx.bridge.emitDurable('net.receipt', { chatId, reader: ghostId, upTo: '$zugestellt:bridge.meshup.invalid', at: 1_700_000_000_000 });
  const read = await a.waitFor((p) => p.$type === 'net-rr' && p.upTo === '$zugestellt:bridge.meshup.invalid', 4000, 'Lesebestätigung');
  assert.equal(read.payload.at, 1_700_000_000_000);
  // Gelesen auf A → an die Bridge und als NetReceipt an D1.
  a.send(ctx.B, { $type: 'net-read', chatId, eventId: ev, at: Date.now() });
  await until(() => ctx.bridge.requests.some((q) => q.t === 'net.read' && q.b.eventId === ev), 3000, 'net.read');
  const rr = await d1.waitFor((p) => p.$type === 'net-rr' && p.upTo === ev);
  assert.equal(rr.payload.reader, 'self');
  // Befehl mit Antwort nur an den Anfragenden.
  a.send(ctx.B, { $type: 'net-cmd', id: 'c1', cmd: 'contacts', args: '{}' });
  const res = await a.waitFor((p) => p.$type === 'net-result' && p.id === 'c1');
  assert.equal(JSON.parse(res.payload.data).echo, 'contacts');
  await wait(100);
  assert.ok(!d1.inbox.some((i) => i.payload.$type === 'net-result' && i.payload.id === 'c1'));
  // Tippen kommt als Frame NET_SIGNAL.
  const frame = new Promise((resolve) => a.once('frame', (type, body) => resolve([type, body])));
  ctx.bridge.emitVolatile('net.typing', { chatId, user: ghostId, typing: true, timeoutMs: 6000 });
  const [type, body] = await frame;
  assert.equal(type, 0x32);
  assert.equal(payload.decodeClass('NetSignal', body).chatId, chatId);
});

test('Bestätigung vor Verlauf: net-ack geht an einem wartenden Verlaufsblock vorbei ans Gerät', async (t) => {
  const ctx = await setup(t);
  const { chatId, ghostId } = ctx.bridge.setupDm();
  const keys = KeyPair.generate();
  const list = signedList(keys, 1, [{ keys: KeyPair.generate() }]);
  const a = device(ctx, { keys, name: 'A', features: APP_FEATURES | NETWORKS, list, listVersion: 1 });
  await online(ctx, a);
  const r = ctx.gw.startPairing();
  a.send(ctx.B, { $type: 'net-pair', secret: Buffer.from(r.bridge.match(/s=([A-Za-z0-9_-]+)/)[1], 'base64url'), name: 'A' });
  await a.waitFor((p) => p.$type === 'net-result' && p.id === 'net-pair' && p.ok, 4000, 'Kopplung');
  a.close();
  await until(() => !ctx.gw.peers.hasSession(a.key), 3000, 'getrennt');
  // Wie bei Matrix: Verlauf (eine Seite älterer Ereignisse) wird vor der Bestätigung eingereiht.
  const events = Array.from({ length: 40 }, (_, i) => ({ network: 'whatsapp', chatId, eventId: `$alt${i}:${SERVER}`, sender: ghostId, at: 1 + i, inner: { type: 'msg', text: `alt ${i}` } }));
  ctx.bridge.emitDurable('net.backfill', { chatId, events });
  await until(() => ctx.gw.queue.list(a.key).some((e) => e.kind === 'backfill'), 3000, 'Verlauf eingereiht');
  ctx.bridge.emitDurable('net.ack', { chatId, txn: 'txn-order', eventId: `$neu:${SERVER}`, ok: true });
  await until(() => ctx.gw.queue.list(a.key).some((e) => e.kind === 'net'), 3000, 'Bestätigung eingereiht');
  const back = new SimDevice({ keys, name: 'A wieder', features: APP_FEATURES | NETWORKS, list, listVersion: 1 });
  ctx.devices.push(back);
  await online(ctx, back);
  await back.waitFor((p) => p.$type === 'net-bf', 4000, 'Verlauf');
  const types = back.inbox.map((i) => i.payload.$type);
  const ack = back.inbox.findIndex((i) => i.payload.$type === 'net-ack' && i.payload.txn === 'txn-order');
  assert.ok(ack >= 0, `net-ack fehlt: ${types.join(', ')}`);
  assert.ok(ack < types.indexOf('net-bf'), `Reihenfolge: ${types.join(', ')}`);
});

test('Bridge-Link 1.6: markedUnread und Favorit (favorites.v1) im NetChat, NetCommand favorite an die Bridge', async (t) => {
  const ctx = await setup(t);
  ctx.bridge.features = [...ctx.bridge.features, 'favorites.v1'];
  ctx.bridge.client.destroy(); // neu verbinden: hello mit favorites.v1
  await until(() => ctx.bridge.hellos.length >= 2 && ctx.gw.bridge.connected && ctx.gw.bridge.has('favorites.v1'), 6000, 'hello mit favorites.v1');
  assert.ok(ctx.bridge.hellos.at(-1).features.includes('favorites.v1'));
  assert.ok(ctx.bridge.hellos.at(-1).minor >= 6);
  const { chatId, ghostId } = ctx.bridge.setupDm();
  const aKeys = KeyPair.generate();
  const a = device(ctx, { keys: aKeys, name: 'A', features: APP_FEATURES | NETWORKS, list: signedList(aKeys, 1, []), listVersion: 1 });
  await online(ctx, a);
  const r = ctx.gw.startPairing();
  a.send(ctx.B, { $type: 'net-pair', secret: Buffer.from(r.bridge.match(/s=([A-Za-z0-9_-]+)/)[1], 'base64url'), name: 'A' });
  const hello = await a.waitFor((p) => p.$type === 'net-hello', 4000, 'NetHello');
  assert.ok(hello.payload.features.includes('favorites.v1'));
  await a.waitFor((p) => p.$type === 'net-result' && p.id === 'net-pair' && p.ok, 4000, 'Kopplung');
  // Ohne Angabe der Bridge bleibt favorite unbekannt (null), nicht „kein Favorit“.
  const plain = await a.waitFor((p) => p.$type === 'net-chat' && p.chatId === chatId, 4000, 'NetChat');
  assert.equal(plain.payload.userLocal, null);
  const base = { chatId, network: 'whatsapp', kind: 'dm', login: '4935017672414', dmWith: ghostId, members: [] };
  ctx.bridge.emitDurable('net.chat', { ...base, userLocal: { markedUnread: true, favorite: true } });
  const fav = await a.waitFor((p) => p.$type === 'net-chat' && p.chatId === chatId && p.userLocal?.favorite === true, 4000, 'Favorit');
  assert.equal(fav.payload.userLocal.markedUnread, true);
  ctx.bridge.emitDurable('net.chat', { ...base, userLocal: { pinned: true } });
  const unknown = await a.waitFor((p) => p.$type === 'net-chat' && p.chatId === chatId && p.userLocal?.pinned, 4000, 'ohne favorite');
  assert.equal(unknown.payload.userLocal.favorite, null);
  ctx.bridge.emitDurable('net.chat', { ...base, userLocal: { favorite: false } });
  await a.waitFor((p) => p.$type === 'net-chat' && p.chatId === chatId && p.userLocal?.favorite === false, 4000, 'kein Favorit');
  // NetCommand favorite geht unverändert an die Bridge, die Antwort zurück.
  ctx.bridge.commands = { favorite: (args) => (args.favorite === true ? { chatId: args.chatId } : { error: { code: 'bad_request', message: 'favorite missing' } }) };
  a.send(ctx.B, { $type: 'net-cmd', id: 'f1', cmd: 'favorite', args: JSON.stringify({ chatId, favorite: true }) });
  const res = await a.waitFor((p) => p.$type === 'net-result' && p.id === 'f1', 4000, 'NetResult favorite');
  assert.equal(res.payload.ok, true);
  assert.equal(JSON.parse(res.payload.data).chatId, chatId);
});

test('Bridge-Link: seq und ack, Wiederholung nach Abbruch, neue Instanz verlangt einen Schnappschuss', async (t) => {
  const ctx = await setup(t);
  const { chatId } = ctx.bridge.setupDm();
  const a = device(ctx, { name: 'Anna' });
  await pair(ctx, a);
  await until(() => ctx.bridge.outbox.length === 0, 3000, 'alles bestätigt');
  const last = ctx.gw.state.data.bridges.main.link.lastSeq;
  assert.equal(last, ctx.bridge.seq);
  // Verbindung reißt ab; was die Bridge solange hat, kommt nach dem Wiederverbinden.
  ctx.bridge.client.destroy();
  ctx.bridge.incoming(chatId, `@whatsapp_lid-227100908883975:${SERVER}`, 'Während der Pause');
  await until(() => ctx.bridge.hellos.length >= 2, 6000, 'erneutes hello');
  assert.equal(ctx.bridge.hellos.at(-1).lastSeq, last);
  await a.waitFor((p) => p.text === '[WA] Dominic: Während der Pause', 6000);
  await until(() => ctx.bridge.outbox.length === 0, 3000, 'bestätigt');
  // Doppelt geschickte seq wird nicht noch einmal zugestellt.
  const count = a.inbox.length;
  ctx.bridge.write(ctx.bridge.client, ctx.bridge.lastMsg || { t: 'net.event', seq: ctx.bridge.seq, b: { network: 'whatsapp', chatId, eventId: '$dup', sender: 'x', at: 1, inner: { type: 'msg', text: 'doppelt' } } });
  await wait(200);
  assert.equal(a.inbox.length, count);
  // Neue Datenbank der Bridge: Zählung von vorn, Schnappschuss.
  ctx.bridge.instance = 'f'.repeat(32);
  ctx.bridge.seq = 0;
  ctx.bridge.client.destroy();
  await until(() => ctx.bridge.requests.some((q) => q.t === 'snapshot' && ctx.gw.state.data.bridges.main.link.instance === 'f'.repeat(32)), 6000, 'Schnappschuss');
  ctx.bridge.incoming(chatId, `@whatsapp_lid-227100908883975:${SERVER}`, 'Neue Instanz');
  await a.waitFor((p) => p.text === '[WA] Dominic: Neue Instanz', 6000);
});
