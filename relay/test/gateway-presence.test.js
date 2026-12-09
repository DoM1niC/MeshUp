'use strict';

/**
 * Online-Status über das Gateway (Bridge-Link 1.4, presence.v1) mit echtem Mesh-Node, simulierter Bridge und zwei
 * eigenen Geräten:
 *
 *  - NET_WATCH der Geräte → net.cmd presence an die Bridge: beim ersten Gerät an, beim letzten aus, dazwischen
 *    aufgefrischt; Ablauf ohne Wiederholung, Verbindungsende, Neuverbindung der Bridge.
 *  - net.presence → Frame NET_PRESENCE nur an verbundene Geräte; nichts bleibt für schlafende liegen, nichts weckt.
 *  - Ein Gerät, das einen schon beobachteten Chat öffnet, bekommt den bekannten Stand sofort.
 *  - Ältere Bridge ohne presence.v1: kein presence.
 *  - Profilbilder: neue URI nach einer Änderung (net.ghost) – das Gateway liefert je URI das richtige Bild, nie ein altes.
 *  - Profilbilder von Mitgliedern einer WhatsApp-Gruppe ohne Einzelchat: net-ghost samt Bild live und im Schnappschuss,
 *    „avatar“ liefert die Bytes (die App holt sie erst, wenn sie die Teilnehmer bzw. Absender zeigt).
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { KeyPair } = require('../src/noise');
const { Relay } = require('../src/relay');
const { Gateway } = require('../src/gateway/gateway');
const payload = require('../src/mesh/payload');
const { FrameType } = require('../src/mesh/securelink');
const { FakeBridge } = require('./fake-bridge');
const { SimDevice, signedList, APP_FEATURES, NETWORKS } = require('./sim-device');

const wait = (ms) => new Promise((r) => setTimeout(r, ms));

async function until(cond, timeoutMs = 5000, what = 'Bedingung') {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (await cond()) return;
    await wait(20);
  }
  throw new Error(`${what} nicht erfüllt`);
}

let seq = 0;

/** Gateway mit Bridge (presence.v1), Konto A und Zweitgerät D1, einem Einzelchat und einer verstellbaren Uhr. */
async function setup(t, { presence = true } = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gwp-${process.pid}-${seq++}-`));
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const socketPath = path.join(dir, 'link.sock');
  const bridge = new FakeBridge({ socketPath });
  if (presence) bridge.features.push('presence.v1');
  const presenceCmds = [];
  bridge.commands = {
    presence: (args) => {
      presenceCmds.push({ ...args });
      return args.active ? { available: true, subscribed: true } : undefined;
    },
  };
  await bridge.listen();
  const clock = { offset: 0 };
  const logs = [];
  const gw = new Gateway({
    dataDir: path.join(dir, 'gw'),
    nodes: [`127.0.0.1:${port}`],
    bridgeSocket: socketPath,
    name: 'Test-Bridge',
    wakeInsecure: true,
    now: () => Date.now() + clock.offset,
    log: (m) => logs.push(m),
  });
  await gw.start();
  await until(() => gw.bridge.connected, 3000, 'Bridge-Link');
  const B = gw.myKey;
  const aKeys = KeyPair.generate();
  const d1Keys = KeyPair.generate();
  const v1 = signedList(aKeys, 1, [{ keys: d1Keys }]);
  const a = new SimDevice({ keys: aKeys, name: 'A', features: APP_FEATURES | NETWORKS, list: v1, listVersion: 1 });
  const d1 = new SimDevice({ keys: d1Keys, account: aKeys.publicKey.toString('hex'), name: 'D1', features: APP_FEATURES | NETWORKS, list: v1, listVersion: 1 });
  const online = async (d) => {
    await d.connectRelay(port, [B]);
    d.connectTo(B);
    await d.waitLink();
    await until(() => gw.peers.hasSession(d.key), 3000, 'Sitzung');
  };
  await online(a);
  const secret = Buffer.from(gw.startPairing().bridge.match(/s=([A-Za-z0-9_-]+)/)[1], 'base64url');
  a.send(B, { $type: 'net-pair', secret, name: 'A' });
  await a.waitFor((p) => p.$type === 'net-result' && p.id === 'net-pair' && p.ok, 4000, 'Kopplung');
  a.send(B, { $type: 'devices', body: v1.body, sig: v1.sig });
  await until(() => gw.owner.listVersion === 1, 3000, 'Liste');
  await online(d1);
  const { chatId, ghostId } = bridge.setupDm();
  await until(() => gw.state.data.chats[chatId] && gw.state.data.ghosts[ghostId], 3000, 'Chat im Spiegel');
  t.after(async () => {
    a.close();
    d1.close();
    await gw.stop();
    bridge.close();
    relay.close();
    fs.rmSync(dir, { recursive: true, force: true });
  });
  return { dir, gw, bridge, B, a, d1, port, online, chatId, ghostId, presenceCmds, clock, logs };
}

const watch = (d, chatId, watching) => d.link.send(FrameType.NET_WATCH, payload.encodeClass('NetWatch', { chatId, watching }));

/** Sammelt NET_PRESENCE-Frames eines Geräts. */
function presenceFrames(d) {
  const got = [];
  d.on('frame', (type, body) => {
    if (type === FrameType.NET_PRESENCE) got.push(payload.decodeClass('NetPresence', body));
  });
  return got;
}

test('Online-Status: „schaut hin“ der Geräte → net.cmd presence, net.presence → NET_PRESENCE an verbundene Geräte', async (t) => {
  const ctx = await setup(t);
  const { a, d1, chatId, ghostId, presenceCmds, gw, bridge } = ctx;
  const fromA = presenceFrames(a);
  const fromD1 = presenceFrames(d1);

  // NetHello nennt presence.v1 (beide Seiten können es) – daran erkennt die App, ob sie NET_WATCH schicken soll.
  const hello = await a.waitFor((p) => p.$type === 'net-hello' && p.connected, 4000, 'NetHello');
  assert.ok(hello.payload.features.includes('presence.v1'));

  // 1) A öffnet den Chat: presence an.
  watch(a, chatId, true);
  await until(() => presenceCmds.length === 1, 3000, 'presence an');
  assert.deepEqual(presenceCmds[0], { chatId, active: true });

  // 2) Die Bridge meldet „online“: beide verbundenen Geräte bekommen NET_PRESENCE (flüchtig, kein Umschlag).
  const queuedBefore = gw.queue.count(d1.key);
  bridge.emitVolatile('net.presence', { ghostId, online: true, at: 1791090700000 });
  await until(() => fromA.length === 1 && fromD1.length === 1, 3000, 'NET_PRESENCE');
  assert.deepEqual(fromA[0], { ghostId, online: true, lastSeen: 0, at: 1791090700000, status: null, activity: null });
  // Flüchtig: nichts kommt in die Warteschlange (sie kann sich nebenbei leeren, aber nicht wachsen).
  assert.ok(gw.queue.count(d1.key) <= queuedBefore);

  // 3) D1 öffnet denselben Chat: kein neues presence an, aber D1 bekommt den bekannten Stand sofort.
  watch(d1, chatId, true);
  await until(() => fromD1.length === 2, 3000, 'bekannter Stand für D1');
  assert.equal(fromD1[1].online, true);
  assert.equal(fromA.length, 1);
  await wait(100);
  assert.equal(presenceCmds.length, 1);

  // 4) A schließt den Chat – D1 schaut noch hin: nichts. D1 schließt ihn: presence aus.
  watch(a, chatId, false);
  await wait(150);
  assert.equal(presenceCmds.length, 1);
  watch(d1, chatId, false);
  await until(() => presenceCmds.length === 2, 3000, 'presence aus');
  assert.deepEqual(presenceCmds[1], { chatId, active: false });

  // 5) Solange jemand hinschaut, frischt das Gateway auf; ohne Wiederholung des Geräts endet es (75 s).
  watch(a, chatId, true);
  await until(() => presenceCmds.length === 3, 3000, 'presence wieder an');
  gw.refreshWatches();
  await until(() => presenceCmds.length === 4, 3000, 'aufgefrischt');
  assert.equal(presenceCmds[3].active, true);
  ctx.clock.offset = 80 * 1000;
  gw.refreshWatches();
  await until(() => presenceCmds.length === 5, 3000, 'abgelaufen');
  assert.equal(presenceCmds[4].active, false);
  assert.equal(gw.watching.size, 0);
  ctx.clock.offset = 0;

  // 6) Offline mit „zuletzt online“; ein schlafendes Gerät bekommt nichts – auch später nicht.
  watch(a, chatId, true);
  await until(() => presenceCmds.length === 6, 3000, 'an');
  d1.close();
  await until(() => !gw.peers.hasSession(d1.key), 3000, 'D1 getrennt');
  const queued = gw.queue.count(d1.key);
  bridge.emitVolatile('net.presence', { ghostId, lastSeen: 1791090720000, at: 1791090725000 });
  await until(() => fromA.length === 2, 3000, 'zuletzt online');
  assert.deepEqual(fromA[1], { ghostId, online: false, lastSeen: 1791090720000, at: 1791090725000, status: null, activity: null });
  await wait(100);
  assert.equal(gw.queue.count(d1.key), queued);

  // 7) Neuverbindung der Bridge, während A hinschaut: presence gleich wieder an.
  const before = presenceCmds.length;
  bridge.client.destroy();
  await until(() => presenceCmds.length > before, 8000, 'presence nach Neuverbindung');
  assert.equal(presenceCmds.at(-1).active, true);

  // 8) A trennt die Verbindung, ohne den Chat zu schließen: presence aus.
  const n = presenceCmds.length;
  a.close();
  await until(() => presenceCmds.length > n, 3000, 'presence aus nach Verbindungsende');
  assert.equal(presenceCmds.at(-1).active, false);

  // Unbekannte Chats und kaputte Frames: still überlesen.
  assert.equal(gw.watching.size, 0);
});

test('Online-Status: Wer sich (wieder) verbindet, bekommt die frischen bekannten Stände gleich mit (Punkt in der Chatliste)', async (t) => {
  const ctx = await setup(t);
  const { a, d1, ghostId, gw, bridge, online } = ctx;
  const fromA = presenceFrames(a);
  // Matrix meldet den Online-Status laufend, ohne dass jemand hinschaut.
  bridge.emitVolatile('net.presence', { ghostId, online: true, at: 1791090700000 });
  await until(() => fromA.length === 1, 3000, 'NET_PRESENCE an A');
  d1.close();
  await until(() => !gw.peers.hasSession(d1.key), 3000, 'D1 getrennt');
  // D1 kommt wieder: der bekannte Stand kommt mit, ohne neues net.presence.
  const again = new SimDevice({ keys: d1.keys, account: d1.account, name: 'D1', features: d1.features, list: d1.list, listVersion: d1.listVersion });
  const fromAgain = presenceFrames(again);
  t.after(() => again.close());
  await online(again);
  // Bauen Gerät und Gateway zugleich einen Tunnel auf (beide Seiten dürfen das), kommt der Stand womöglich über beide
  // Verbindungen – die App nimmt ihn dann einfach noch einmal. Mindestens einmal und jedes Mal derselbe.
  await until(() => fromAgain.length >= 1, 3000, 'bekannter Stand nach dem Verbinden');
  for (const p of fromAgain) assert.deepEqual(p, { ghostId, online: true, lastSeen: 0, at: 1791090700000, status: null, activity: null });
  // Zu alt (über 10 min): nicht mehr.
  ctx.clock.offset = 11 * 60 * 1000;
  again.close();
  await until(() => !gw.peers.hasSession(d1.key), 3000, 'wieder getrennt');
  const late = new SimDevice({ keys: d1.keys, account: d1.account, name: 'D1', features: d1.features, list: d1.list, listVersion: d1.listVersion });
  const fromLate = presenceFrames(late);
  t.after(() => late.close());
  await online(late);
  await wait(300);
  assert.equal(fromLate.length, 0);
});

test('Online-Status: ältere Bridge ohne presence.v1 bekommt kein presence', async (t) => {
  const ctx = await setup(t, { presence: false });
  const { a, chatId, presenceCmds, gw } = ctx;
  watch(a, chatId, true);
  await until(() => gw.watching.size === 1, 3000, 'beobachtet');
  await wait(200);
  assert.equal(presenceCmds.length, 0);
  assert.ok(!ctx.bridge.requests.some((r) => r.t === 'net.cmd' && r.b.cmd === 'presence'));
  // Unbekannter Chat bzw. Frame von einem fremden Schlüssel: nichts.
  watch(a, '!unbekannt:bridge.meshup.invalid', true);
  await wait(100);
  assert.equal(gw.watching.size, 1);
});

test('Profilbild geändert: neue URI im net.ghost, das Gateway liefert je URI das passende Bild', async (t) => {
  const ctx = await setup(t);
  const { a, B, bridge, ghostId, gw } = ctx;
  const jpeg = (tag) => Buffer.concat([Buffer.from([0xff, 0xd8, 0xff]), Buffer.from(tag), Buffer.from([0xff, 0xd9])]);
  const uri1 = bridge.addMedia(jpeg('alt'), 'image/jpeg');
  const uri2 = bridge.addMedia(jpeg('neu'), 'image/jpeg');
  let n = 0;
  const fetchAvatar = async (uri) => {
    const id = `av${n++}`;
    a.send(B, { $type: 'net-cmd', id, cmd: 'avatar', args: JSON.stringify({ uri }) });
    const res = await a.waitFor((p) => p.$type === 'net-result' && p.id === id, 4000, 'Profilbild');
    return Buffer.from(JSON.parse(res.payload.data).image, 'base64');
  };
  bridge.emitDurable('net.ghost', { ghostId, network: 'whatsapp', name: 'Dominic', avatar: uri1 });
  await a.waitFor((p) => p.$type === 'net-ghost' && p.avatar === uri1, 4000, 'net.ghost mit Bild 1');
  assert.ok((await fetchAvatar(uri1)).equals(jpeg('alt')));
  // Nur das Bild ändert sich: net.ghost mit neuer URI kommt an, der Spiegel übernimmt sie.
  bridge.emitDurable('net.ghost', { ghostId, network: 'whatsapp', name: 'Dominic', avatar: uri2 });
  await a.waitFor((p) => p.$type === 'net-ghost' && p.avatar === uri2, 4000, 'net.ghost mit Bild 2');
  assert.equal(gw.state.data.ghosts[ghostId].avatar, uri2);
  assert.ok((await fetchAvatar(uri2)).equals(jpeg('neu')));
  // Die alte URI kommt aus dem Speicher (kein neuer Abruf), die neue wurde eigens geholt.
  assert.ok((await fetchAvatar(uri1)).equals(jpeg('alt')));
  assert.equal(bridge.mediaGets.filter((g) => g.uri === uri1).length, 1);
  assert.equal(bridge.mediaGets.filter((g) => g.uri === uri2).length, 1);
});

test('WhatsApp-Gruppe: Ghosts reiner Gruppenmitglieder (ohne Einzelchat) kommen mit Bild an – live und im Schnappschuss', async (t) => {
  const ctx = await setup(t);
  const { a, d1, B, bridge } = ctx;
  const jpeg = (tag) => Buffer.concat([Buffer.from([0xff, 0xd8, 0xff]), Buffer.from(tag), Buffer.from([0xff, 0xd9])]);
  const server = 'bridge.meshup.invalid';
  // Wie im Fehlerbericht „Schweden 2026“: Tom, Max und Steven haben keinen Einzelchat mit dem Besitzer.
  const members = [
    { id: `@whatsapp_lid-152321115852933:${server}`, name: 'Tom Kälkert' },
    { id: `@whatsapp_lid-125744059527177:${server}`, name: 'Max' },
    { id: `@whatsapp_lid-26963838279911:${server}`, name: 'Steven Burghardt' },
  ].map((m) => ({ ...m, bytes: jpeg(m.name), uri: bridge.addMedia(jpeg(m.name), 'image/jpeg') }));
  const chatId = `!9Z1NKuJnz9Lo-LONzCwZhw:${server}`;
  bridge.emitDurable('net.chat', {
    chatId,
    network: 'whatsapp',
    kind: 'group',
    login: '4935017672414',
    name: 'Schweden 2026',
    members: [{ id: bridge.owner, membership: 'join' }, ...members.map((m) => ({ id: m.id, membership: 'join', name: m.name }))],
  });
  for (const m of members) bridge.emitDurable('net.ghost', { ghostId: m.id, network: 'whatsapp', name: m.name, avatar: m.uri });
  // Live an beide eigenen Geräte – wie bei Kontakten mit Einzelchat.
  for (const d of [a, d1]) {
    for (const m of members) await d.waitFor((p) => p.$type === 'net-ghost' && p.ghostId === m.id && p.avatar === m.uri, 4000, `net-ghost ${m.name}`);
  }
  // Das Bild liefert „avatar“ zu jeder URI, ohne Einzelchat.
  let n = 0;
  for (const m of members) {
    const id = `grp${n++}`;
    a.send(B, { $type: 'net-cmd', id, cmd: 'avatar', args: JSON.stringify({ uri: m.uri }) });
    const res = await a.waitFor((p) => p.$type === 'net-result' && p.id === id, 4000, `Bild ${m.name}`);
    assert.ok(res.payload.ok);
    assert.ok(Buffer.from(JSON.parse(res.payload.data).image, 'base64').equals(m.bytes));
  }
  // Schnappschuss (erneutes net-pair eines gekoppelten Geräts): alle Mitglieder wieder samt Bild.
  const mark = d1.inbox.length;
  d1.send(B, { $type: 'net-pair', secret: Buffer.alloc(16), name: 'D1' });
  const fresh = () => d1.inbox.slice(mark).map((i) => i.payload);
  await until(() => members.every((m) => fresh().some((p) => p.$type === 'net-ghost' && p.ghostId === m.id && p.avatar === m.uri)), 4000, 'Ghosts im Schnappschuss');
  const chat = fresh().find((p) => p.$type === 'net-chat' && p.chatId === chatId);
  assert.ok(chat, 'Gruppe im Schnappschuss');
  assert.deepEqual(chat.members.filter((m) => m.id !== bridge.owner).map((m) => m.id), members.map((m) => m.id));
});
