'use strict';

/**
 * Anrufe in MeshUp über eine Bridge (Stufe 3, Bridge-Link 1.15 call.v2, Call-Link 1.0 – docs/call-link.md): das Gateway
 * als Weiche zwischen simulierten App-Geräten (sim-device.js, über einen echten Mesh-Node) und der Anrufseite simulierter
 * Bridges (fake-bridge.js für den Bridge-Link, fake-callbridge.js für den Call-Link). Geprüft: Aushandlung (calls im hello,
 * --call-socket), Geräte-Feed, Signale und Ton byte-genau, Routing mit zwei Bridges und kollidierenden Chat-IDs,
 * Ersatz-Ablehnung, ältere Apps ohne Bit 64, Abriss des Call-Links, Verwerfen von Ton bei Stau, Drosselung während eines
 * Anrufs, dringendes Wecken.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { KeyPair } = require('../src/noise');
const { Relay } = require('../src/relay');
const { Gateway } = require('../src/gateway/gateway');
const { parse, options } = require('../src/gateway/main');
const { Peers } = require('../src/gateway/peers');
const { Waker } = require('../src/gateway/waker');
const { aliasId } = require('../src/gateway/bridges');
const { Type, Reason, BULK_HOLD_OVER } = require('../src/gateway/calls');
const payload = require('../src/mesh/payload');
const { FrameType } = require('../src/mesh/securelink');
const { FakeBridge, SERVER } = require('./fake-bridge');
const { FakeCallBridge } = require('./fake-callbridge');
const { SimDevice, signedList, APP_FEATURES, NETWORKS } = require('./sim-device');

const NET_CALLS = 64;
const FULL = APP_FEATURES | NETWORKS | NET_CALLS;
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
const tmp = () => fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gw-cm-${process.pid}-${seq++}-`));

const encode = (o) => payload.encodeClass('CallSignal', o);
const decode = (b) => payload.decodeClass('CallSignal', b);
const keyOf = (m) => Buffer.from(m.key).toString('hex');
const keyBytes = (hex) => Buffer.from(hex, 'hex');
/** Ein Tonpaket wie die App: seq u16 BE | ADPCM (163 B). */
const audio = (n) => {
  const b = Buffer.alloc(165, 0x5a);
  b.writeUInt16BE(n & 0xffff, 0);
  return b;
};

/** Frames CALL_SIGNAL/CALL_AUDIO/CALL_VIDEO, die bei einem Gerät ankommen. */
function callFrames(d) {
  const got = [];
  d.on('frame', (type, body) => {
    if (type >= FrameType.CALL_SIGNAL && type <= FrameType.CALL_VIDEO) got.push({ type, body });
  });
  return got;
}
const signals = (frames) => frames.filter((f) => f.type === FrameType.CALL_SIGNAL).map((f) => decode(f.body));

/** CTL der Call-Bridge (ab Index from), für das test gilt – auch schon angekommene. */
async function waitCtl(cb, test, timeoutMs = 4000, from = 0) {
  const found = cb.ctl.slice(from).find(test);
  if (found) return found;
  const [msg] = await cb.waitFor('ctl', test, timeoutMs);
  return msg;
}

/**
 * Gateway mit Bridges (je {name, network, displayName, login, calls}); jede mit calls ≠ false bietet Anrufe an: call.v2,
 * calls im hello und eine Call-Bridge, die token und instance prüft.
 */
async function setup(t, { nets = [{ name: 'main' }], callSockets } = {}) {
  const dir = tmp();
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const ctx = { dir, relay, port, devices: [], bridge: {}, call: {}, logs: [], fetches: [] };
  const configs = [];
  for (const n of nets) {
    const b = new FakeBridge({ socketPath: path.join(dir, `${n.name}.sock`), network: n.network || 'whatsapp', displayName: n.displayName || 'WhatsApp', login: n.login || '4935017672414' });
    b.features.push('call.v1');
    if (n.calls !== false) {
      b.features.push('call.v2');
      const socketPath = path.join(dir, `${n.name}-call.sock`);
      b.calls = { socket: socketPath, proto: 1, audio: true, video: !!n.video, group: false };
      ctx.call[n.name] = new FakeCallBridge({ socketPath, token: `${n.name}-token`, instance: b.instance, hello: { video: !!n.video } });
      await ctx.call[n.name].listen();
    }
    await b.listen();
    ctx.bridge[n.name] = b;
    configs.push({ name: n.name, socketPath: b.socketPath, token: `${n.name}-token` });
  }
  ctx.gw = new Gateway({
    dataDir: path.join(dir, 'gw'),
    nodes: [`127.0.0.1:${port}`],
    bridges: configs,
    name: 'Test-Bridge',
    wakeInsecure: true,
    callSockets,
    callLinkOptions: { backoffMs: 50 },
    fetch: async (url, init) => {
      ctx.fetches.push({ url, headers: init.headers, at: Date.now() });
      return { status: 201 };
    },
    log: (m) => ctx.logs.push(m),
  });
  await ctx.gw.start();
  t.after(async () => {
    for (const d of ctx.devices) d.close();
    await ctx.gw.stop();
    for (const b of Object.values(ctx.bridge)) b.close();
    for (const c of Object.values(ctx.call)) c.close();
    relay.close();
    fs.rmSync(dir, { recursive: true, force: true });
  });
  await until(() => ctx.gw.bridges.list.every((c) => c.connected), 4000, 'Bridge-Links');
  ctx.B = ctx.gw.myKey;
  return ctx;
}

function device(ctx, opts = {}) {
  const d = new SimDevice({ keys: KeyPair.generate(), features: FULL, ...opts });
  ctx.devices.push(d);
  return d;
}

async function online(ctx, d) {
  await d.connectRelay(ctx.port, [ctx.B]);
  d.connectTo(ctx.B);
  await d.waitLink();
  await until(() => ctx.gw.peers.hasSession(d.key), 3000, 'Sitzung beim Gateway');
}

/** Hauptgerät A koppeln (NetPair); extra: Schlüssel weiterer Geräte in seiner Liste (das Gateway übernimmt sie). */
async function pairA(ctx, { features = FULL, extra = [] } = {}) {
  const keys = KeyPair.generate();
  const list = signedList(keys, 1, extra.map((k) => ({ keys: k })));
  const a = device(ctx, { keys, name: 'A', features, list, listVersion: 1 });
  await online(ctx, a);
  const r = ctx.gw.startPairing();
  a.send(ctx.B, { $type: 'net-pair', secret: Buffer.from(r.bridge.match(/s=([A-Za-z0-9_-]+)/)[1], 'base64url'), name: 'A' });
  await a.waitFor((p) => p.$type === 'net-result' && p.id === 'net-pair' && p.ok, 4000, 'Kopplung');
  if (extra.length) {
    a.send(ctx.B, { $type: 'devices', body: list.body, sig: list.sig });
    await until(() => ctx.gw.owner.listVersion === 1, 3000, 'Geräteliste');
  }
  a.list = list;
  return a;
}

const media = (cb, key, callId, on) => cb.sendCtl({ t: 'media', key: keyBytes(key), callId, on });

// ---------------------------------------------------------------- ohne Netz

test('--call-socket: auto (Standard), off, Pfad – für alle bzw. je Bridge', () => {
  const two = ['--bridge-socket', '/a/link.sock,snapchat=/s/link.sock'];
  assert.deepEqual(options(parse([]), {}).callSockets, { main: 'auto' });
  assert.deepEqual(options(parse(two), {}).callSockets, { main: 'auto', snapchat: 'auto' });
  assert.deepEqual(options(parse([...two, '--call-socket', 'off']), {}).callSockets, { main: 'off', snapchat: 'off' });
  assert.deepEqual(options(parse([...two, '--call-socket', 'off,main=auto']), {}).callSockets, { main: 'auto', snapchat: 'off' });
  assert.deepEqual(options(parse([...two, '--call-socket', '/x/call.sock,snapchat=/y/call.sock']), {}).callSockets, { main: '/x/call.sock', snapchat: '/y/call.sock' });
  assert.deepEqual(options(parse(two), { MESHUP_GATEWAY_CALL_SOCKET: 'snapchat=OFF' }).callSockets, { main: 'auto', snapchat: 'off' });
  assert.throws(() => options(parse([...two, '--call-socket', 'x=off']), {}), /keine Bridge „x“/);
  assert.throws(() => options(parse([...two, '--call-socket', 'relativ/call.sock']), {}), /absoluter Pfad/);
});

test('peers.sendRealtime verwirft ab max Ungeschriebenem; urgentTunnel umgeht 30-s-Sperre und die 4 s der zweiten Seite', () => {
  const p = new Peers({ identity: KeyPair.generate(), hello: () => ({}), shouldConnect: () => true, watchKeys: () => [] });
  const sent = [];
  const fake = (backlog) => ({ usable: true, key: 'k', link: { socket: { writableLength: backlog }, closed: false }, send: (type, body) => sent.push([type, body.length]) });
  p.sessions.set('k', fake(0));
  assert.equal(p.sendRealtime('k', FrameType.CALL_AUDIO, audio(1)), true);
  p.sessions.set('k', fake(5000));
  assert.equal(p.sendRealtime('k', FrameType.CALL_AUDIO, audio(2)), false, 'über 4608 Byte verworfen');
  assert.equal(p.sendRealtime('k', FrameType.CALL_AUDIO, audio(2), 8192), true);
  assert.equal(p.sendRealtime('fehlt', FrameType.CALL_AUDIO, audio(3)), false);
  assert.deepEqual(sent, [[FrameType.CALL_AUDIO, 165], [FrameType.CALL_AUDIO, 165]]);
  assert.equal(p.backlog('k'), 5000);

  const msgs = [];
  const r = { client: { send: (m) => msgs.push(m) }, node: 'n', online: new Set(), refs: new Map(), asked: new Map(), nextRef: 1, lastMessage: Date.now() };
  p.relays.set('n', r);
  const key = `${'00'.repeat(31)}01`; // kleiner als der eigene Schlüssel: gewöhnlich fragt das Gerät zuerst (4 s warten)
  r.asked.set(key, Date.now());
  assert.equal(p.requestTunnel(key), false, '30-s-Sperre');
  assert.equal(p.urgentTunnel(key), true);
  assert.deepEqual([msgs.at(-1).t, msgs.at(-1).key], ['connect', key]);
  msgs.length = 0;
  p.onRelayMessage(r, { t: 'presence', key, online: true });
  assert.equal(msgs.length, 1, 'taucht am Node auf: sofort');
  p.urgent.clear();
  msgs.length = 0;
  p.onRelayMessage(r, { t: 'presence', key, online: true });
  assert.equal(msgs.length, 0, 'ohne dringend: zweite Seite wartet');
});

test('Waker: dringend höchstens alle 5 s, TTL 30, Urgency high – und die 30 s für gewöhnliche beginnen neu', async () => {
  let now = 1_000_000;
  const posts = [];
  const w = new Waker({ now: () => now, insecure: true, fetch: async (url, init) => posts.push(init.headers) && { status: 201 } });
  assert.equal(w.wake('d', 'http://n/up', () => true, { urgent: true }), true);
  assert.equal(w.wake('d', 'http://n/up', () => true, { urgent: true }), false, 'innerhalb von 5 s');
  now += 5000;
  assert.equal(w.wake('d', 'http://n/up', () => true, { urgent: true }), true);
  assert.equal(w.wake('d', 'http://n/up', () => false), false, 'gewöhnlich: Sperre ab dem dringenden');
  assert.equal(w.wake('d', 'http://andere/up', () => true, { urgent: true }), false, 'Sperre je Gerät');
  await wait(10);
  assert.deepEqual(posts.map((h) => [h.TTL, h.Urgency]), [['30', 'high'], ['30', 'high']]);
  assert.equal(w.counts.urgent, 2);
  assert.equal(w.wake('d2', 'http://n/up'), true);
  await wait(10);
  assert.equal(posts.at(-1).TTL, '60', 'gewöhnlich wie bisher');
  w.close();
});

// ---------------------------------------------------------------- mit Mesh-Node, Bridges und Geräten

test('call.v2: Gateway spricht mindestens 1.15, Call-Link mit token und instance, Geräte-Feed, NetHello mit call.v2', async (t) => {
  const ctx = await setup(t);
  const wa = ctx.bridge.main;
  const cb = ctx.call.main;
  const linkHello = wa.hellos.at(-1);
  assert.ok(linkHello.minor >= 15);
  assert.ok(linkHello.features.includes('call.v2'));
  await until(() => cb.client, 3000, 'Call-Link');
  const h = cb.hellos.at(-1);
  assert.deepEqual([h.proto, h.minor, h.token, h.instance], [1, 0, 'main-token', wa.instance]);
  assert.deepEqual(h.gateway, keyBytes(ctx.B));
  assert.equal(h.owner, undefined, 'noch kein Besitzer');
  assert.match(h.client, /^meshup-gateway\//);
  const first = await waitCtl(cb, (m) => m.t === 'devices');
  assert.deepEqual(first.devices, [], 'Schnappschuss ohne Besitzer leer');
  assert.deepEqual(ctx.gw.state.data.bridges.main.hello.calls, wa.calls);

  const a = await pairA(ctx);
  const dev = await waitCtl(cb, (m) => m.t === 'dev' && keyOf(m) === a.key);
  assert.deepEqual([dev.up, dev.features, dev.wake, dev.name], [true, FULL, false, 'A']);
  const hello = await a.waitFor((p) => p.$type === 'net-hello' && p.features.includes('call.v2'), 4000, 'NetHello mit call.v2');
  assert.ok(hello.payload.features.includes('call.v1'));
  const st = ctx.gw.status().calls;
  assert.deepEqual([st.links[0].bridge, st.links[0].socket, st.links[0].connected], ['main', wa.calls.socket, true]);

  // Push-Adresse dazu → wake: true; Verbindung weg → up: false, Fähigkeiten bleiben.
  ctx.gw.owner.setPush(a.key, 'http://127.0.0.1:9/up');
  const woke = await waitCtl(cb, (m) => m.t === 'dev' && keyOf(m) === a.key && m.wake === true);
  assert.equal(woke.up, true);
  a.close();
  const down = await waitCtl(cb, (m) => m.t === 'dev' && keyOf(m) === a.key && m.up === false);
  assert.deepEqual([down.features, down.wake, down.name], [FULL, true, 'A']);
  // Neues hello (Neuverbindung) nennt den Besitzer.
  cb.drop();
  await until(() => cb.hellos.length >= 2 && cb.client, 3000, 'neu verbunden');
  assert.deepEqual(cb.hellos.at(-1).owner, keyBytes(a.key));
});

test('--call-socket off: kein call.v2 an die Bridge, kein Call-Link, kein call.v2 im NetHello', async (t) => {
  const ctx = await setup(t, { callSockets: { main: 'off' } });
  assert.ok(!ctx.bridge.main.hellos.at(-1).features.includes('call.v2'));
  assert.ok(ctx.bridge.main.hellos.at(-1).features.includes('call.v1'));
  const a = await pairA(ctx);
  const hello = await a.waitFor((p) => p.$type === 'net-hello');
  assert.ok(!hello.payload.features.includes('call.v2'));
  await wait(150);
  assert.equal(ctx.call.main.accepted, 0);
  assert.equal(ctx.gw.state.data.bridges.main.hello.calls, undefined);
});

test('Eingehender Anruf: Signale und Ton byte-genau in beide Richtungen, Echtzeitbetrieb mit media on/off, stat', async (t) => {
  const ctx = await setup(t);
  const wa = ctx.bridge.main;
  const cb = ctx.call.main;
  const { chatId, ghostId } = wa.setupDm();
  const a = await pairA(ctx);
  const frames = callFrames(a);
  await waitCtl(cb, (m) => m.t === 'dev' && keyOf(m) === a.key && m.up);
  const callId = '0b5c3e8e-6a4f-4d2b-9f5e-3c1a7d9e2b10';
  const offer = encode({ callId, type: Type.OFFER, net: { chatId, callId: 'WA1', login: wa.login, sender: ghostId, name: 'Dominic', network: 'whatsapp' } });
  cb.sendSig(a.key, offer);
  await until(() => frames.length === 1, 3000, 'OFFER beim Gerät');
  assert.equal(frames[0].type, FrameType.CALL_SIGNAL);
  assert.deepEqual(frames[0].body, offer, 'byte-genau');

  // RINGING und ACCEPT ohne net: über die Zuordnung (Gerät, Anruf) zur Bridge, byte-genau mit dem Geräteschlüssel.
  const ringing = encode({ callId, type: Type.RINGING });
  const accept = encode({ callId, type: Type.ACCEPT });
  a.link.send(FrameType.CALL_SIGNAL, ringing);
  a.link.send(FrameType.CALL_SIGNAL, accept);
  await until(() => cb.sigs.length === 2, 3000, 'RINGING und ACCEPT bei der Bridge');
  assert.deepEqual(cb.sigs.map((s) => [s.key, s.body.toString('hex')]), [[a.key, ringing.toString('hex')], [a.key, accept.toString('hex')]]);

  // Ton vor media on: verworfen.
  a.link.send(FrameType.CALL_AUDIO, audio(1));
  await wait(100);
  assert.equal(cb.media.length, 0);
  assert.equal(ctx.gw.calls.counts.audioNoCall, 1);

  media(cb, a.key, callId, true);
  await until(() => ctx.gw.calls.inCall(a.key), 2000, 'media on');
  assert.equal(ctx.gw.state.delayMs, 2000, 'seltener speichern');
  assert.equal(ctx.gw.bridge.ackDelay(), 2000, 'seltener bestätigen');
  for (let i = 2; i < 12; i++) a.link.send(FrameType.CALL_AUDIO, audio(i));
  for (let i = 100; i < 110; i++) cb.sendAud(a.key, audio(i));
  await until(() => cb.media.length === 10 && frames.filter((f) => f.type === FrameType.CALL_AUDIO).length === 10, 3000, 'Ton in beide Richtungen');
  cb.media.forEach((m, i) => {
    assert.equal(m.kind, FrameType.CALL_AUDIO);
    assert.equal(m.key, a.key);
    assert.deepEqual(m.body, audio(i + 2));
  });
  frames.filter((f) => f.type === FrameType.CALL_AUDIO).forEach((f, i) => assert.deepEqual(f.body, audio(100 + i)));

  // Zähler an die Bridge (alle 5 s – hier gleich).
  await wait(50);
  ctx.gw.calls.calls.get(a.key).statAt = 0;
  ctx.gw.calls.tick();
  const stat = await waitCtl(cb, (m) => m.t === 'stat');
  assert.deepEqual([keyOf(stat), stat.callId, stat.sent, stat.dropped, stat.recv, stat.droppedBridge], [a.key, callId, 10, 0, 10, 0]);
  assert.equal(typeof stat.queuedMax, 'number');
  assert.equal(ctx.gw.status().calls.active.length, 1);

  // Auflegen in MeshUp: END an die Bridge; ihr media off beendet den Echtzeitbetrieb.
  const end = encode({ callId, type: Type.END });
  a.link.send(FrameType.CALL_SIGNAL, end);
  await until(() => cb.sigs.length === 3, 2000, 'END');
  assert.deepEqual(cb.sigs[2].body, end);
  media(cb, a.key, 'anderer-anruf', false);
  await wait(100);
  assert.ok(ctx.gw.calls.inCall(a.key), 'media off eines anderen Anrufs zählt nicht');
  media(cb, a.key, callId, false);
  await until(() => !ctx.gw.calls.inCall(a.key), 2000, 'media off');
  assert.equal(ctx.gw.state.delayMs, 200);
  assert.equal(ctx.gw.bridge.ackDelay(), 50);
  assert.ok(ctx.logs.some((l) => l.includes('Echtzeitbetrieb aus') && l.includes('10 gesendet')), ctx.logs.join('\n'));

  // Ein OFFER ohne net (Kontakt der Bridge direkt anrufen): abgelehnt, nichts an die Bridge.
  a.link.send(FrameType.CALL_SIGNAL, encode({ callId: 'direkt', type: Type.OFFER }));
  await until(() => signals(frames).some((s) => s.callId === 'direkt'), 2000, 'Ablehnung');
  const rej = signals(frames).find((s) => s.callId === 'direkt');
  assert.deepEqual([rej.type, rej.reason], [Type.REJECT, Reason.DECLINED]);
  assert.equal(cb.sigs.length, 3);
});

test('Video (Stufe 4): CALL_VIDEO byte-genau in beide Richtungen, große Fragmente am Stück; ohne video im hello verworfen', async (t) => {
  for (const video of [true, false]) {
    const ctx = await setup(t, { nets: [{ name: 'main', video }] });
    const wa = ctx.bridge.main;
    const cb = ctx.call.main;
    const { chatId } = wa.setupDm();
    const a = await pairA(ctx);
    const frames = callFrames(a);
    await waitCtl(cb, (m) => m.t === 'dev' && keyOf(m) === a.key && m.up);
    const callId = video ? 'c-video' : 'c-ohne-video';
    a.link.send(FrameType.CALL_SIGNAL, encode({ callId, type: Type.OFFER, video: true, net: { chatId } }));
    await until(() => cb.sigs.length === 1, 3000, 'OFFER bei der Bridge');
    media(cb, a.key, callId, true);
    await until(() => ctx.gw.calls.inCall(a.key), 2000, 'media on');
    // Ein Schlüsselbild in fünf Fragmenten zu 16 KiB von der Bridge, eines vom Gerät.
    const frag = (n) => Buffer.alloc(16 * 1024, n);
    for (let i = 0; i < 5; i++) cb.sendVid(a.key, frag(i));
    a.link.send(FrameType.CALL_VIDEO, frag(9));
    if (video) {
      await until(() => frames.filter((f) => f.type === FrameType.CALL_VIDEO).length === 5 && cb.media.some((m) => m.kind === FrameType.CALL_VIDEO), 3000, 'Bild in beide Richtungen');
      frames.filter((f) => f.type === FrameType.CALL_VIDEO).forEach((f, i) => assert.deepEqual(f.body, frag(i)));
      const up = cb.media.find((m) => m.kind === FrameType.CALL_VIDEO);
      assert.equal(up.key, a.key);
      assert.deepEqual(up.body, frag(9));
    } else {
      await wait(300);
      assert.equal(frames.filter((f) => f.type === FrameType.CALL_VIDEO).length, 0, 'ohne video im hello kein Bild ans Gerät');
      assert.ok(!cb.media.some((m) => m.kind === FrameType.CALL_VIDEO), 'ohne video im hello kein Bild an die Bridge');
    }
  }
});

test('Zwei Bridges, dieselbe Chat-ID: Signale nach Chat an die richtige Bridge, Chat-IDs in beide Richtungen übersetzt', async (t) => {
  const ctx = await setup(t, { nets: [{ name: 'main' }, { name: 'snapchat', network: 'snapchat', displayName: 'Snapchat', login: 'snap-user-1' }] });
  const { main: wa, snapchat: snap } = ctx.bridge;
  const same = `!gleich:${SERVER}`;
  wa.setupDm({ chatId: same });
  await until(() => ctx.gw.state.data.chats[same], 3000, 'WhatsApp-Chat');
  snap.setupDm({ chatId: same, name: 'Sina', remoteId: 'snap-conv-1' });
  const alias = aliasId('snapchat', same);
  await until(() => ctx.gw.state.data.chats[alias], 3000, 'Snapchat-Chat unter eigener ID');
  const a = await pairA(ctx);
  const frames = callFrames(a);
  await until(() => ctx.call.main.client && ctx.call.snapchat.client, 3000, 'beide Call-Links');

  // Aus MeshUp im Snapchat-Chat (ID im Gateway = alias): an die Snapchat-Bridge, mit deren Chat-ID.
  const outSnap = { callId: 'c-snap', type: Type.OFFER, net: { chatId: alias, network: 'snapchat' } };
  a.link.send(FrameType.CALL_SIGNAL, encode(outSnap));
  await until(() => ctx.call.snapchat.sigs.length === 1, 3000, 'OFFER bei Snapchat');
  const got = decode(ctx.call.snapchat.sigs[0].body);
  assert.equal(got.net.chatId, same, 'Chat-ID der Bridge');
  assert.deepEqual({ ...got, net: { ...got.net, chatId: alias } }, decode(encode(outSnap)), 'sonst unverändert');
  // Im WhatsApp-Chat (ID wie bei der Bridge): byte-genau an WhatsApp.
  const outWa = encode({ callId: 'c-wa', type: Type.OFFER, net: { chatId: same, network: 'whatsapp' } });
  a.link.send(FrameType.CALL_SIGNAL, outWa);
  await until(() => ctx.call.main.sigs.length === 1, 3000, 'OFFER bei WhatsApp');
  assert.deepEqual(ctx.call.main.sigs[0].body, outWa);
  assert.equal(ctx.call.snapchat.sigs.length, 1, 'nichts doppelt');

  // Zurück: beide melden RINGING mit ihrer Chat-ID – beim Gerät die des Gateways.
  ctx.call.snapchat.sendSig(a.key, encode({ callId: 'c-snap', type: Type.RINGING, net: { chatId: same, callId: 'SNAP-1' } }));
  const ringWa = encode({ callId: 'c-wa', type: Type.RINGING, net: { chatId: same, callId: 'WA-1' } });
  ctx.call.main.sendSig(a.key, ringWa);
  await until(() => frames.length === 2, 3000, 'RINGING beim Gerät');
  const byId = Object.fromEntries(signals(frames).map((s) => [s.callId, s]));
  assert.equal(byId['c-snap'].net.chatId, alias);
  assert.equal(byId['c-snap'].net.callId, 'SNAP-1');
  assert.deepEqual(frames.find((f) => decode(f.body).callId === 'c-wa').body, ringWa, 'ohne Übersetzung byte-genau');

  // END bzw. ACCEPT ohne net: über die Zuordnung (Gerät, Anruf).
  a.link.send(FrameType.CALL_SIGNAL, encode({ callId: 'c-snap', type: Type.END }));
  a.link.send(FrameType.CALL_SIGNAL, encode({ callId: 'c-wa', type: Type.ACCEPT }));
  await until(() => ctx.call.snapchat.sigs.length === 2 && ctx.call.main.sigs.length === 2, 3000, 'END/ACCEPT');
  assert.equal(decode(ctx.call.snapchat.sigs[1].body).type, Type.END);
  assert.equal(decode(ctx.call.main.sigs[1].body).type, Type.ACCEPT);

  // Ton folgt media on: Das Gerät telefoniert mit WhatsApp.
  media(ctx.call.main, a.key, 'c-wa', true);
  await until(() => ctx.gw.calls.inCall(a.key), 2000, 'media on');
  a.link.send(FrameType.CALL_AUDIO, audio(5));
  await until(() => ctx.call.main.media.length === 1, 2000, 'Ton bei WhatsApp');
  assert.equal(ctx.call.snapchat.media.length, 0);
  // media off der anderen Bridge ändert nichts.
  media(ctx.call.snapchat, a.key, 'c-wa', false);
  await wait(100);
  assert.ok(ctx.gw.calls.inCall(a.key));

  // Die Zuordnung bleibt nach END: Ein spätes RESUME ohne net geht an die Snapchat-Bridge (sie beantwortet es selbst).
  a.link.send(FrameType.CALL_SIGNAL, encode({ callId: 'c-snap', type: Type.RESUME, reason: 1 }));
  await until(() => ctx.call.snapchat.sigs.length === 3, 2000, 'RESUME bei Snapchat');
  assert.equal(decode(ctx.call.snapchat.sigs[2].body).type, Type.RESUME);
  // Ohne Zuordnung und mit zwei Call-Links beantwortet das Gateway ein RESUME selbst.
  a.link.send(FrameType.CALL_SIGNAL, encode({ callId: 'unbekannt', type: Type.RESUME, reason: 1 }));
  await until(() => signals(frames).some((s) => s.callId === 'unbekannt' && s.type === Type.END), 2000, 'END auf RESUME');
  assert.equal(ctx.call.main.sigs.length, 2);
  assert.equal(ctx.call.snapchat.sigs.length, 3);
});

test('Ersatz-Ablehnung bei einer Bridge ohne Anrufe: OFFER → REJECT 5 bzw. 0, RESUME → END, Rest überlesen', async (t) => {
  const ctx = await setup(t, { nets: [{ name: 'main', calls: false }] });
  const { chatId } = ctx.bridge.main.setupDm();
  const a = await pairA(ctx);
  const frames = callFrames(a);
  const hello = await a.waitFor((p) => p.$type === 'net-hello');
  assert.ok(!hello.payload.features.includes('call.v2'));
  a.link.send(FrameType.CALL_SIGNAL, encode({ callId: 'n1', type: Type.OFFER, net: { chatId, network: 'whatsapp' } }));
  a.link.send(FrameType.CALL_SIGNAL, encode({ callId: 'n2', type: Type.OFFER }));
  a.link.send(FrameType.CALL_SIGNAL, encode({ callId: 'n3', type: Type.RESUME, reason: 1, net: { chatId } }));
  a.link.send(FrameType.CALL_SIGNAL, encode({ callId: 'n4', type: Type.ACCEPT }));
  a.link.send(FrameType.CALL_SIGNAL, encode({ callId: 'n5', type: Type.END, net: { chatId } }));
  a.link.send(FrameType.CALL_SIGNAL, Buffer.from('kaputt'));
  a.link.send(FrameType.CALL_AUDIO, audio(1));
  await until(() => frames.length === 3, 2000, 'Antworten');
  await wait(150);
  assert.deepEqual(signals(frames).map((s) => [s.callId, s.type, s.reason]), [['n1', Type.REJECT, Reason.NET_UNAVAILABLE], ['n2', Type.REJECT, Reason.DECLINED], ['n3', Type.END, Reason.DECLINED]]);
  // Die Antwort ist kodiert wie in der App (CallSignal ohne Standardwerte).
  assert.equal(frames[0].body.toString('hex'), encode({ callId: 'n1', type: Type.REJECT, reason: Reason.NET_UNAVAILABLE }).toString('hex'));
  assert.ok(ctx.logs.some((l) => l.includes('abgelehnt: keine Bridge mit Anrufen erreichbar')));
  assert.equal(ctx.gw.calls.counts.bad, 1);
  assert.equal(ctx.gw.status().calls.links.length, 0);
});

test('Ältere App ohne Bit 64: bekommt von der Bridge nichts, ihr Anruf beim Kontakt der Bridge wird abgelehnt; Fremde überlesen', async (t) => {
  const ctx = await setup(t);
  const { chatId } = ctx.bridge.main.setupDm();
  const oldKeys = KeyPair.generate();
  const a = await pairA(ctx, { extra: [oldKeys] });
  const old = device(ctx, { keys: oldKeys, account: a.key, name: 'Alt', features: APP_FEATURES | NETWORKS, list: a.list, listVersion: 1 });
  await online(ctx, old);
  const cb = ctx.call.main;
  const devOld = await waitCtl(cb, (m) => m.t === 'dev' && keyOf(m) === old.key && m.up);
  assert.equal(devOld.features & NET_CALLS, 0, 'Feed nennt die Fähigkeiten – die Bridge klingelt dort nicht');
  const oldFrames = callFrames(old);
  const aFrames = callFrames(a);
  const offer = encode({ callId: 'x1', type: Type.OFFER, net: { chatId } });
  cb.sendSig(old.key, offer);
  cb.sendAud(old.key, audio(1));
  cb.sendSig(a.key, offer);
  await until(() => aFrames.length === 1, 2000, 'OFFER beim fähigen Gerät');
  await wait(150);
  assert.equal(oldFrames.length, 0, 'ältere App bekommt nichts');
  assert.ok(ctx.gw.calls.counts.notCapable >= 2);

  // Ruft die ältere App den Kontakt der Bridge an: gleich abgelehnt (statt 45 s Klingeln ins Leere), nichts an die Bridge.
  old.link.send(FrameType.CALL_SIGNAL, encode({ callId: 'alt-1', type: Type.OFFER }));
  old.link.send(FrameType.CALL_SIGNAL, encode({ callId: 'alt-2', type: Type.OFFER, net: { chatId } }));
  await until(() => oldFrames.length === 2, 2000, 'Ablehnungen');
  assert.deepEqual(signals(oldFrames).map((s) => [s.callId, s.type, s.reason]), [['alt-1', Type.REJECT, Reason.DECLINED], ['alt-2', Type.REJECT, Reason.DECLINED]]);
  assert.equal(cb.sigs.length, 0);

  // Ein fremdes Gerät (nicht in der Liste): wird überlesen – weder Antwort noch Weitergabe.
  const stranger = device(ctx, { name: 'Fremd' });
  await online(ctx, stranger);
  const strangerFrames = callFrames(stranger);
  stranger.link.send(FrameType.CALL_SIGNAL, encode({ callId: 'fremd', type: Type.OFFER, net: { chatId } }));
  cb.sendSig(stranger.key, offer);
  await wait(200);
  assert.equal(strangerFrames.length, 0);
  assert.equal(cb.sigs.length, 0);
});

test('Abriss des Call-Links: Echtzeitbetrieb endet, Ersatz-Ablehnung, Neuverbinden mit hello und Geräte-Schnappschuss', async (t) => {
  const ctx = await setup(t);
  const { chatId } = ctx.bridge.main.setupDm();
  const a = await pairA(ctx);
  const cb = ctx.call.main;
  const frames = callFrames(a);
  await waitCtl(cb, (m) => m.t === 'dev' && keyOf(m) === a.key && m.up);
  media(cb, a.key, 'c1', true);
  await until(() => ctx.gw.calls.inCall(a.key), 2000, 'media on');
  const hellos = cb.hellos.length;
  // Die Bridge nimmt eine Weile nicht an (etwa ohne Bridge-Link-Sitzung) und trennt.
  cb.refuse = 'no_link';
  cb.drop();
  await until(() => !ctx.gw.calls.inCall(a.key), 2000, 'Echtzeitbetrieb endet');
  assert.ok(ctx.logs.some((l) => l.includes('Call-Link getrennt')));
  assert.ok(ctx.logs.some((l) => l.includes('Echtzeitbetrieb aus (Call-Link getrennt')));
  a.link.send(FrameType.CALL_SIGNAL, encode({ callId: 'r1', type: Type.OFFER, net: { chatId } }));
  a.link.send(FrameType.CALL_SIGNAL, encode({ callId: 'c1', type: Type.RESUME, reason: 1, net: { chatId } }));
  a.link.send(FrameType.CALL_AUDIO, audio(9));
  await until(() => signals(frames).length === 2, 2000, 'Ersatz-Antworten');
  assert.deepEqual(signals(frames).map((s) => [s.callId, s.type, s.reason]), [['r1', Type.REJECT, Reason.NET_UNAVAILABLE], ['c1', Type.END, Reason.DECLINED]]);
  await until(() => cb.hellos.length > hellos + 1, 3000, 'Versuche trotz bye');

  // Die Bridge nimmt wieder an: neues hello (token, instance geprüft), Schnappschuss der Geräte, Anruf läuft weiter.
  cb.refuse = null;
  const from = cb.ctl.length;
  await until(() => cb.client, 3000, 'neu verbunden');
  const snap = await waitCtl(cb, (m) => m.t === 'devices', 3000, from);
  assert.deepEqual(snap.devices.map((d) => [keyOf(d), d.up, d.features]), [[a.key, true, FULL]]);
  media(cb, a.key, 'c1', true);
  await until(() => ctx.gw.calls.inCall(a.key), 2000, 'media on nach dem Neuverbinden');
  a.link.send(FrameType.CALL_AUDIO, audio(10));
  await until(() => cb.media.some((m) => m.body.equals(audio(10))), 2000, 'Ton nach dem Neuverbinden');
  // Kommt lange kein Ton und kein media off: Das Gateway beendet den Echtzeitbetrieb selbst.
  ctx.gw.calls.calls.get(a.key).lastAudio = Date.now() - 100000;
  ctx.gw.calls.tick();
  assert.ok(!ctx.gw.calls.inCall(a.key));
  assert.ok(ctx.logs.some((l) => l.includes('kein Ton')));
});

test('Stau zur Bridge: Ton wird verworfen, Signale nicht – und kommen nach dem Stau an', async (t) => {
  const ctx = await setup(t);
  const a = await pairA(ctx);
  const cb = ctx.call.main;
  await waitCtl(cb, (m) => m.t === 'dev' && keyOf(m) === a.key && m.up);
  media(cb, a.key, 'c1', true);
  await until(() => ctx.gw.calls.inCall(a.key), 2000, 'media on');
  cb.pause();
  // Wie voll der Socket war, als das Signal hineinging (danach nimmt der Kernel je nach System noch etwas ab).
  const link = ctx.gw.calls.links.get('main').link;
  let sigBacklog = -1;
  const sendSig = link.sendSig.bind(link);
  link.sendSig = (key, body) => {
    sigBacklog = link.backlog;
    return sendSig(key, body);
  };
  // Senden, bis das Gateway verwirft: Erst füllt sich der Puffer des Kernels (je nach System 200 KiB bis 16 MiB), dann
  // der des Sockets im Gateway. Große Pakete, damit es schnell geht (das Gateway prüft die Größe nicht).
  const c = ctx.gw.calls.calls.get(a.key);
  const packet = (n) => Buffer.concat([audio(n), Buffer.alloc(24 * 1024 - 165, n & 0xff)]);
  let N = 0;
  while (c.droppedBridge === 0 && N < 4000) {
    for (let i = 0; i < 100; i++) a.link.send(FrameType.CALL_AUDIO, packet(N++));
    await until(() => c.recv === N, 5000, 'Ton beim Gateway');
  }
  assert.ok(c.droppedBridge > 0, 'Ton verworfen');
  const end = encode({ callId: 'c1', type: Type.END });
  a.link.send(FrameType.CALL_SIGNAL, end);
  await until(() => ctx.gw.calls.counts.toBridge === 1, 5000, 'END weitergegeben');
  assert.equal(c.recv, N);
  // Das Signal ging trotz Stau in den Socket, hinter noch ungeschriebenen Ton. Ob danach noch mehr als 64 KiB warten, hängt
  // vom System ab (macOS puffert Unix-Sockets mit nur 8 KiB, nach dem ersten Verwerfen nimmt der Kernel noch etwas ab).
  assert.ok(sigBacklog > 0, `SIG kam trotz Stau dazu (${sigBacklog} ungeschrieben)`);
  assert.equal(cb.sigs.length, 0, 'SIG wartet hinter dem Ton');
  cb.resume();
  await until(() => cb.sigs.length === 1, 4000, 'END trotz Stau');
  assert.deepEqual(cb.sigs[0].body, end);
  await until(() => cb.media.length === N - c.droppedBridge, 4000, 'gesendeter Ton');
  // Signal kam hinter dem gesendeten Ton – in der Reihenfolge, in der das Gateway schrieb.
  const seqs = cb.media.map((m) => m.body.readUInt16BE(0));
  for (let i = 1; i < seqs.length; i++) assert.ok(seqs[i] > seqs[i - 1]);
});

test('Während eines Anrufs: Umschläge gedrosselt (große erst danach), FILE_REQUEST zurückgestellt, danach alles', async (t) => {
  const ctx = await setup(t);
  const a = await pairA(ctx);
  const cb = ctx.call.main;
  await waitCtl(cb, (m) => m.t === 'dev' && keyOf(m) === a.key && m.up);
  await wait(300); // Schnappschuss usw. ist durch
  media(cb, a.key, 'c1', true);
  await until(() => ctx.gw.calls.inCall(a.key), 2000, 'media on');
  const filler = 'x'.repeat(8 * 1024);
  for (let i = 0; i < 8; i++) ctx.gw.sendText(`klein ${i} ${filler}`, { only: [a.key] });
  ctx.gw.sendText(`groß ${'y'.repeat(BULK_HOLD_OVER + 1024)}`, { only: [a.key] });
  const got = () => a.inbox.filter((i) => i.payload.$type === 'msg' && /^(klein|groß)/.test(i.payload.text));
  await wait(1000);
  const after1s = got().length;
  assert.ok(after1s >= 1 && after1s <= 5, `nach 1 s ${after1s} Umschläge (≈ 32 KiB/s)`);
  assert.ok(!got().some((i) => i.payload.text.startsWith('groß')), 'großer Umschlag wartet');

  // FILE_REQUEST (Blöcke von 256–512 KiB) wartet bis nach dem Anruf; dieselbe Anfrage zweimal zählt einmal.
  const requests = [];
  const onRequest = ctx.gw.media.onRequest.bind(ctx.gw.media);
  ctx.gw.media.onRequest = (d, b) => {
    requests.push(b);
    return onRequest(d, b);
  };
  const req = Buffer.alloc(22);
  crypto.randomBytes(16).copy(req);
  req.writeUInt16BE(1, 16);
  req.writeInt32BE(0, 18);
  a.link.send(FrameType.FILE_REQUEST, req);
  a.link.send(FrameType.FILE_REQUEST, req);
  await wait(150);
  assert.equal(requests.length, 0);

  media(cb, a.key, 'c1', false);
  await until(() => got().length === 9, 4000, 'alle Umschläge nach dem Anruf');
  assert.deepEqual(got().map((i) => i.payload.text.split(' ')[0]).slice(-1), ['groß']);
  assert.equal(requests.length, 1);
  assert.deepEqual(requests[0], req);
  // Ohne Anruf geht FILE_REQUEST gleich.
  a.link.send(FrameType.FILE_REQUEST, req);
  await until(() => requests.length === 2, 2000, 'FILE_REQUEST ohne Anruf');
});

test('wake der Bridge: dringender Weckruf (TTL 30) und Tunnel sofort; ein verbundenes Gerät wird nur neu gemeldet', async (t) => {
  const ctx = await setup(t);
  const a = await pairA(ctx);
  const cb = ctx.call.main;
  ctx.gw.owner.setPush(a.key, 'http://127.0.0.1:9/up-a');
  await waitCtl(cb, (m) => m.t === 'dev' && keyOf(m) === a.key && m.wake === true);
  // Verbunden: kein Weckruf, nur der Stand noch einmal.
  const from = cb.ctl.length;
  cb.sendCtl({ t: 'wake', key: keyBytes(a.key), callId: 'w1' });
  await waitCtl(cb, (m) => m.t === 'dev' && keyOf(m) === a.key && m.up, 2000, from);
  assert.equal(ctx.fetches.length, 0);

  a.close();
  await until(() => !ctx.gw.peers.hasSession(a.key), 3000, 'getrennt');
  const before = ctx.fetches.length;
  cb.sendCtl({ t: 'wake', key: keyBytes(a.key), callId: 'w2' });
  await until(() => ctx.fetches.length > before, 2000, 'Weckruf');
  const f = ctx.fetches.at(-1);
  assert.equal(f.url, 'http://127.0.0.1:9/up-a');
  assert.deepEqual([f.headers.TTL, f.headers.Urgency], ['30', 'high']);
  assert.ok(ctx.gw.peers.isUrgent(a.key), 'Tunnel dringend');
  assert.ok(ctx.logs.some((l) => l.includes('dringend geweckt')));
  // Gleich noch einmal: innerhalb von 5 s kein zweiter Weckruf; fremde Schlüssel: nichts.
  cb.sendCtl({ t: 'wake', key: keyBytes(a.key), callId: 'w2' });
  cb.sendCtl({ t: 'wake', key: Buffer.alloc(32, 7), callId: 'w3' });
  cb.sendCtl({ t: 'wake', key: 'kaputt', callId: 'w4' });
  await wait(150);
  assert.equal(ctx.fetches.length, before + 1);
  assert.equal(ctx.gw.calls.counts.wakes, 3);
});

test('Wechsel zu Video: upgrade und VIDEO_REQUEST/ACCEPT/DECLINE byte-genau, danach Bild – obwohl das OFFER ohne video war', async (t) => {
  const ctx = await setup(t, { nets: [{ name: 'main', video: true }] });
  const wa = ctx.bridge.main;
  const cb = ctx.call.main;
  const { chatId } = wa.setupDm();
  const a = await pairA(ctx);
  const frames = callFrames(a);
  await waitCtl(cb, (m) => m.t === 'dev' && keyOf(m) === a.key && m.up);
  const callId = 'c-upgrade';
  // Sprachanruf aus MeshUp, die App sagt upgrade; die Bridge nimmt mit upgrade an (der WhatsApp-Anruf kann Video).
  const offer = encode({ callId, type: Type.OFFER, net: { chatId, network: 'whatsapp' }, upgrade: true });
  a.link.send(FrameType.CALL_SIGNAL, offer);
  await until(() => cb.sigs.length === 1, 3000, 'OFFER bei der Bridge');
  assert.deepEqual(cb.sigs[0].body, offer, 'byte-genau');
  assert.equal(decode(cb.sigs[0].body).upgrade, true);
  const accept = encode({ callId, type: Type.ACCEPT, net: { chatId, callId: 'WA-UP' }, upgrade: true });
  cb.sendSig(a.key, accept);
  await until(() => frames.length === 1, 3000, 'ACCEPT beim Gerät');
  assert.deepEqual(frames[0].body, accept);
  media(cb, a.key, callId, true);
  await until(() => ctx.gw.calls.inCall(a.key), 2000, 'media on');

  // Die App fragt (mit net), ein „zurückgezogen“ ohne net folgt der Zuordnung (Gerät, Anruf).
  const request = encode({ callId, type: Type.VIDEO_REQUEST, net: { chatId } });
  a.link.send(FrameType.CALL_SIGNAL, request);
  const withdrawn = encode({ callId, type: Type.VIDEO_DECLINE, reason: 1 });
  a.link.send(FrameType.CALL_SIGNAL, withdrawn);
  await until(() => cb.sigs.length === 3, 3000, 'VIDEO_REQUEST und VIDEO_DECLINE bei der Bridge');
  assert.deepEqual(cb.sigs.slice(1).map((s) => s.body.toString('hex')), [request.toString('hex'), withdrawn.toString('hex')]);
  // Die Bridge nimmt an (gekreuzt) und bittet um ein Schlüsselbild.
  const videoAccept = encode({ callId, type: Type.VIDEO_ACCEPT, net: { chatId, callId: 'WA-UP' } });
  const keyframe = encode({ callId, type: Type.KEYFRAME, net: { chatId, callId: 'WA-UP' } });
  cb.sendSig(a.key, videoAccept);
  cb.sendSig(a.key, keyframe);
  await until(() => signals(frames).length === 3, 3000, 'VIDEO_ACCEPT beim Gerät');
  assert.deepEqual(frames[1].body, videoAccept);
  assert.equal(decode(frames[1].body).type, 17);

  // Ab jetzt Bild in beide Richtungen – das Gateway fragt nur die Bridge (video im hello), nicht das OFFER.
  const frag = (n) => Buffer.alloc(1200, n);
  cb.sendVid(a.key, frag(1));
  a.link.send(FrameType.CALL_VIDEO, frag(2));
  await until(() => frames.some((f) => f.type === FrameType.CALL_VIDEO) && cb.media.some((m) => m.kind === FrameType.CALL_VIDEO), 3000, 'Bild');
  assert.deepEqual(frames.find((f) => f.type === FrameType.CALL_VIDEO).body, frag(1));
  assert.deepEqual(cb.media.find((m) => m.kind === FrameType.CALL_VIDEO).body, frag(2));

  // Ohne passende Bridge überliest das Gateway die neuen Typen (keine Ersatz-Antwort).
  const before = signals(frames).length;
  a.link.send(FrameType.CALL_SIGNAL, encode({ callId: 'ohne-bridge', type: Type.VIDEO_REQUEST, net: { chatId: `!fremd:${SERVER}` } }));
  await wait(150);
  assert.equal(signals(frames).length, before);
});

test('Wechsel zu Video bei übersetzter Chat-ID: upgrade und die neuen Typen überstehen das Neukodieren', async (t) => {
  const ctx = await setup(t, { nets: [{ name: 'main' }, { name: 'snapchat', network: 'snapchat', displayName: 'Snapchat', login: 'snap-user-1' }] });
  const { main: wa, snapchat: snap } = ctx.bridge;
  const same = `!gleich:${SERVER}`;
  wa.setupDm({ chatId: same });
  await until(() => ctx.gw.state.data.chats[same], 3000, 'WhatsApp-Chat');
  snap.setupDm({ chatId: same, name: 'Sina', remoteId: 'snap-conv-1' });
  const alias = aliasId('snapchat', same);
  await until(() => ctx.gw.state.data.chats[alias], 3000, 'Snapchat-Chat unter eigener ID');
  const a = await pairA(ctx);
  const frames = callFrames(a);
  await until(() => ctx.call.snapchat.client, 3000, 'Call-Link');

  // Gerät → Bridge: Die Chat-ID wird übersetzt (neu kodiert), upgrade bleibt.
  a.link.send(FrameType.CALL_SIGNAL, encode({ callId: 'c-alias', type: Type.OFFER, net: { chatId: alias, network: 'snapchat' }, upgrade: true }));
  a.link.send(FrameType.CALL_SIGNAL, encode({ callId: 'c-alias', type: Type.VIDEO_REQUEST, net: { chatId: alias } }));
  await until(() => ctx.call.snapchat.sigs.length === 2, 3000, 'bei Snapchat');
  const [offer, request] = ctx.call.snapchat.sigs.map((s) => decode(s.body));
  assert.deepEqual([offer.net.chatId, offer.upgrade], [same, true]);
  assert.deepEqual([request.type, request.net.chatId], [Type.VIDEO_REQUEST, same]);

  // Bridge → Gerät: zurückübersetzt, upgrade und Typ bleiben.
  ctx.call.snapchat.sendSig(a.key, encode({ callId: 'c-alias', type: Type.ACCEPT, net: { chatId: same, callId: 'S1' }, upgrade: true }));
  ctx.call.snapchat.sendSig(a.key, encode({ callId: 'c-alias', type: Type.VIDEO_DECLINE, reason: 0, net: { chatId: same, callId: 'S1' } }));
  await until(() => signals(frames).length === 2, 3000, 'beim Gerät');
  const [acc, dec] = signals(frames);
  assert.deepEqual([acc.type, acc.net.chatId, acc.upgrade], [Type.ACCEPT, alias, true]);
  assert.deepEqual([dec.type, dec.reason, dec.net.chatId, dec.upgrade], [Type.VIDEO_DECLINE, 0, alias, false]);
});
