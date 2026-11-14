'use strict';

/**
 * Robustheit des Gateways gegen Eingaben der Bridge und fremder Geräte (Fehlerdurchsicht): Eine dauerhafte Nachricht mit
 * einem Feld in unerwarteter Form hält den Bridge-Link nicht an (früher: Neuverbinden im Sekundentakt, für immer); ein
 * Ergebnis, das nicht in einen Umschlag passt, ein unbrauchbarer Eintrag im Spiegel bzw. im Schnappschuss der Bridge
 * beenden den Prozess nicht (früher: Promise ohne Abnehmer); ein Fremder mit Tunnel erfährt nichts über Wartendes und
 * bekommt es auch per WANT nicht. Ein Promise ohne Abnehmer ließe den jeweiligen Test scheitern (node:test).
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { KeyPair } = require('../src/noise');
const { Relay } = require('../src/relay');
const { Gateway } = require('../src/gateway/gateway');
const { FrameType } = require('../src/mesh/securelink');
const { FakeBridge, SERVER } = require('./fake-bridge');
const { SimDevice, APP_FEATURES, NETWORKS } = require('./sim-device');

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

/** prepare(bridge): die Bridge füllen, bevor das Gateway sich zum ersten Mal verbindet (Schnappschuss). */
async function setup(t, { compat = false, prepare = null } = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gw-robust-${process.pid}-${seq++}-`));
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const socketPath = path.join(dir, 'link.sock');
  const bridge = new FakeBridge({ socketPath });
  prepare?.(bridge);
  await bridge.listen();
  const logs = [];
  const ctx = { dir, relay, port, bridge, logs, devices: [] };
  ctx.gw = new Gateway({ dataDir: path.join(dir, 'gw'), nodes: [`127.0.0.1:${port}`], bridgeSocket: socketPath, name: 'Test-Bridge', compat, wakeInsecure: true, log: (m) => logs.push(m) });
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

function device(ctx, opts = {}) {
  const d = new SimDevice({ keys: KeyPair.generate(), features: APP_FEATURES | NETWORKS, ...opts });
  ctx.devices.push(d);
  return d;
}

async function online(ctx, d) {
  await d.connectRelay(ctx.port, [ctx.B]);
  d.connectTo(ctx.B);
  await d.waitLink();
  await until(() => ctx.gw.peers.hasSession(d.key), 3000, 'Sitzung beim Gateway');
}

async function pair(ctx, d) {
  const r = ctx.gw.startPairing();
  if (!d.link) await online(ctx, d);
  d.send(ctx.B, { $type: 'net-pair', secret: Buffer.from(r.bridge.match(/s=([A-Za-z0-9_-]+)/)[1], 'base64url'), name: d.name });
  await d.waitFor((p) => p.$type === 'net-result' && p.id === 'net-pair' && p.ok, 4000, 'Kopplung');
}

test('Bridge-Link: Ereignis mit einem Feld in unerwarteter Form wird übersprungen – der Link bleibt, das nächste kommt an', async (t) => {
  const ctx = await setup(t);
  const a = device(ctx, { name: 'A' });
  await pair(ctx, a);
  const { chatId, ghostId } = ctx.bridge.setupDm();
  await a.waitFor((p) => p.$type === 'net-chat' && p.chatId === chatId, 4000, 'Chat');
  const hellos = ctx.bridge.hellos.length;
  // Umfrage mit null in den Optionen: TypeError beim Übersetzen (kein CborError).
  const bad = ctx.bridge.emitDurable('net.event', { network: 'whatsapp', chatId, eventId: `$kaputt:${SERVER}`, sender: ghostId, at: Date.now(), inner: { type: 'msg', text: 'Frage', poll: { options: [null, null] } } });
  // Chat ohne ID und Login ohne Kennung: kommen nicht in den Spiegel.
  ctx.bridge.emitDurable('net.chat', { network: 'whatsapp', kind: 'dm', name: 'ohne ID' });
  ctx.bridge.emitDurable('net.state', { network: 'whatsapp', state: 'CONNECTED' });
  const good = ctx.bridge.incoming(chatId, ghostId, 'danach');
  await a.waitFor((p) => p.$type === 'net-ev' && p.eventId === good, 4000, 'Ereignis nach dem kaputten');
  await until(() => ctx.bridge.acks.some((n) => n > bad), 3000, 'Bestätigung über das kaputte Ereignis hinaus');
  assert.equal(ctx.bridge.hellos.length, hellos, 'kein Neuverbinden');
  assert.ok(ctx.logs.some((l) => /übersprungen/.test(l)), 'gemeldet');
  assert.ok(!('undefined' in ctx.gw.state.data.chats) && !('undefined' in ctx.gw.state.data.logins), 'nichts unter „undefined“ im Spiegel');
  assert.equal(a.inbox.filter((i) => i.payload.$type === 'net-ev' && i.payload.eventId === good).length, 1, 'genau einmal');
});

test('Ergebnis eines Befehls, das nicht in einen Umschlag passt: das Gerät bekommt too_large, das Gateway läuft weiter', async (t) => {
  const ctx = await setup(t);
  const a = device(ctx, { name: 'A' });
  await pair(ctx, a);
  ctx.bridge.features.push('cmd.v1');
  ctx.bridge.commands = { contacts: () => ({ contacts: Array.from({ length: 9000 }, (_, i) => ({ id: `@whatsapp_${i}:${SERVER}`, name: `Kontakt Nummer ${i} mit einem langen Namen ${'x'.repeat(40)}` })) }) };
  a.send(ctx.B, { $type: 'net-cmd', id: 'c1', cmd: 'contacts', args: '{}' });
  const r = await a.waitFor((p) => p.$type === 'net-result' && p.id === 'c1', 4000, 'Antwort');
  assert.equal(r.payload.ok, false);
  assert.equal(r.payload.error.code, 'too_large');
  // Läuft weiter: ein kleiner Befehl danach geht durch.
  ctx.bridge.commands.contacts = () => ({ contacts: [] });
  a.send(ctx.B, { $type: 'net-cmd', id: 'c2', cmd: 'contacts', args: '{}' });
  const ok = await a.waitFor((p) => p.$type === 'net-result' && p.id === 'c2', 4000, 'zweite Antwort');
  assert.equal(ok.payload.ok, true);
});

test('Schnappschuss: ein unbrauchbarer Eintrag im Spiegel fällt weg – das neue Gerät bekommt den Rest', async (t) => {
  // Die Bridge liefert im Schnappschuss einen Chat mit null unter den Mitgliedern (früher: Promise ohne Abnehmer).
  const ctx = await setup(t, {
    prepare: (bridge) => {
      bridge.chats.set(`!kaputt:${SERVER}`, { chatId: `!kaputt:${SERVER}`, network: 'whatsapp', kind: 'group', name: 'kaputt', members: [null] });
    },
  });
  await until(() => `!kaputt:${SERVER}` in ctx.gw.state.data.chats, 3000, 'Chat aus dem Schnappschuss im Spiegel');
  const { chatId } = ctx.bridge.setupDm();
  await until(() => chatId in ctx.gw.state.data.chats, 3000, 'guter Chat im Spiegel');
  // Dazu einer, den die App nicht lesen kann (Mitglied ohne ID) – er steht im Spiegel, obwohl die Nachricht übersprungen wurde.
  ctx.bridge.emitDurable('net.chat', { chatId: `!ohne:${SERVER}`, network: 'whatsapp', kind: 'group', name: 'ohne', members: [{ name: 'x' }] });
  await until(() => `!ohne:${SERVER}` in ctx.gw.state.data.chats, 3000, 'zweiter kaputter Chat im Spiegel');
  const a = device(ctx, { name: 'A' });
  await pair(ctx, a);
  await a.waitFor((p) => p.$type === 'net-chat' && p.chatId === chatId, 4000, 'guter Chat im Schnappschuss');
  assert.ok(!a.inbox.some((i) => i.payload.$type === 'net-chat' && /kaputt|ohne/.test(i.payload.chatId)));
  assert.ok(ctx.logs.some((l) => /Schnappschuss für .*übersprungen/.test(l)), 'gemeldet');
  assert.ok(ctx.gw.peers.hasSession(a.key));
});

test('Fremder mit Tunnel: kein Inventar, keine Quittungen, WANT bringt nichts von dem, was für den Besitzer wartet', async (t) => {
  const ctx = await setup(t, { compat: true });
  // Besitzer ohne Net*-Payloads: bekommt Netz-Nachrichten als Text (Kompatibilitätsmodus) – und ist dann weg.
  const a = device(ctx, { name: 'A', features: APP_FEATURES });
  const r = ctx.gw.startPairing();
  await online(ctx, a);
  a.send(ctx.B, { $type: 'msg', id: 'm-pair', sentAt: Date.now(), text: r.code });
  await a.waitFor((p) => p.$type === 'msg' && p.text.startsWith('✓ Gekoppelt'), 4000, 'Begrüßung');
  const { chatId, ghostId } = ctx.bridge.setupDm();
  await until(() => chatId in ctx.gw.state.data.chats, 3000, 'Chat');
  a.close();
  await until(() => !ctx.gw.peers.hasSession(a.key), 3000, 'A getrennt');
  ctx.bridge.incoming(chatId, ghostId, 'geheim');
  await until(() => ctx.gw.queue.count(a.key) > 0, 3000, 'Umschlag wartet');
  const waiting = ctx.gw.queue.list(a.key)[0].id;

  const x = device(ctx, { name: 'Fremd', features: APP_FEATURES });
  const frames = [];
  x.on('link', (link) => link.on('frame', (type, body) => frames.push({ type, body })));
  await online(ctx, x);
  await wait(300);
  assert.ok(!frames.some((f) => f.type === FrameType.INVENTORY), 'kein Inventar an Fremde');
  assert.ok(!frames.some((f) => f.type === FrameType.DONE), 'keine Quittungen an Fremde');
  x.link.send(FrameType.WANT, Buffer.from(waiting, 'hex'));
  await wait(400);
  assert.ok(!frames.some((f) => f.type === FrameType.ENVELOPE), 'kein Umschlag an Fremde');
  assert.equal(ctx.gw.queue.count(a.key) > 0, true, 'wartet weiter für den Besitzer');

  // Der Besitzer bekommt es wie immer – und nach der Quittung merkt sich die Verbindung die ID nicht weiter.
  const back = new SimDevice({ keys: a.keys, name: 'A wieder', features: APP_FEATURES });
  ctx.devices.push(back);
  await online(ctx, back);
  await back.waitFor((p) => p.$type === 'msg' && /geheim/.test(p.text || ''), 4000, 'wartende Nachricht');
  await until(() => ctx.gw.queue.count(a.key) === 0, 3000, 'quittiert');
  assert.ok(!ctx.gw.peers.session(a.key).known.has(waiting), 'quittierte ID nicht mehr in known');
});
