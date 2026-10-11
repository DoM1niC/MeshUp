'use strict';

/**
 * Prüft den JavaScript-Nachbau des MeshUp-Protokolls (src/mesh, src/noise.js) gegen Vektoren aus den Kotlin-Quellen
 * der App (test/vectors/kotlin.json, erzeugt von app/src/test/…/mesh/GatewayVectorsTest.kt) und das CBOR des
 * Bridge-Links gegen die Vektoren der Bridge (test/vectors/bridge-link.json, Kopie aus meshup-bridge
 * pkg/link/testdata/vectors.json). CallSignal (Anrufe über die Bridge) gegen test/vectors/call-signal-vectors.json, Kopie
 * aus meshup-bridge pkg/meshcall/testdata/signal_vectors.json (echtes kotlinx 1.11.0 und die Kodierung der Bridge).
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const net = require('node:net');
const crypto = require('node:crypto');
const K = require('./vectors/kotlin.json');
const BRIDGE = require('./vectors/bridge-link.json');
const { KeyPair, HandshakeState, EMPTY } = require('../src/noise');
const cbor = require('../src/mesh/cbor');
const envelope = require('../src/mesh/envelope');
const payload = require('../src/mesh/payload');
const devicelist = require('../src/mesh/devicelist');
const xeddsa = require('../src/mesh/xeddsa');
const { SecureLink, FrameType, encodeFrame } = require('../src/mesh/securelink');

const hex = (s) => Buffer.from(s, 'hex');
const kp = (s) => KeyPair.fromPrivate(hex(s));

/** Kotlin-JSON (ByteArray als Zahlen mit Vorzeichen) gegen den dekodierten JS-Wert – nur die Felder, die Kotlin schreibt. */
function assertMatches(actual, expected, path = '') {
  if (Array.isArray(expected) && Buffer.isBuffer(actual)) {
    assert.deepEqual([...actual].map((b) => (b > 127 ? b - 256 : b)), expected, path);
    return;
  }
  if (Array.isArray(expected)) {
    assert.ok(Array.isArray(actual), `${path}: Liste erwartet`);
    assert.equal(actual.length, expected.length, `${path}: Länge`);
    expected.forEach((e, i) => assertMatches(actual[i], e, `${path}[${i}]`));
    return;
  }
  if (expected && typeof expected === 'object') {
    for (const k of Object.keys(expected)) {
      if (k === '#type') continue;
      assertMatches(actual?.[k], expected[k], `${path}.${k}`);
    }
    return;
  }
  if (typeof expected === 'number' && typeof actual === 'number' && !Number.isInteger(expected)) {
    assert.ok(Math.abs(actual - expected) < 1e-6 * Math.max(1, Math.abs(expected)), `${path}: ${actual} ≠ ${expected}`);
    return;
  }
  assert.equal(actual, expected, path);
}

test('Noise_X stimmt mit Noise.kt überein', () => {
  const v = K.noiseX;
  const init = new HandshakeState({
    pattern: 'X',
    initiator: true,
    prologue: hex(v.prologue),
    s: kp(v.initiatorStatic),
    e: kp(v.initiatorEphemeral),
    rs: kp(v.responderStatic).publicKey,
  });
  assert.equal(init.writeMessage(hex(v.payload)).toString('hex'), v.message);
  assert.equal(init.handshakeHash.toString('hex'), v.handshakeHash);
  const resp = new HandshakeState({ pattern: 'X', initiator: false, prologue: hex(v.prologue), s: kp(v.responderStatic) });
  assert.equal(resp.readMessage(hex(v.message)).toString('hex'), v.payload);
  assert.deepEqual(resp.remoteStaticKey, kp(v.initiatorStatic).publicKey);
  // Falscher Prolog scheitert.
  const wrong = new HandshakeState({ pattern: 'X', initiator: false, prologue: Buffer.from('x'), s: kp(v.responderStatic) });
  assert.throws(() => wrong.readMessage(hex(v.message)));
});

test('Umschläge: Versiegeln Byte für Byte wie Envelope.kt, Öffnen, Quittung', () => {
  for (const v of K.envelopes) {
    const sender = kp(v.sender);
    const recipient = kp(v.recipient);
    const { envelope: env, ackSecret } = envelope.seal(sender, recipient.publicKey, hex(v.payload), v.createdAt, v.ttl, kp(v.ephemeral));
    assert.equal(env.encode().toString('hex'), v.envelope, v.name);
    assert.equal(ackSecret.toString('hex'), v.ackSecret);
    assert.equal(env.id.toString('hex'), v.id);
    assert.equal(envelope.tagFor(recipient.publicKey).toString('hex'), v.tag);
    assert.equal(envelope.sealedSize(hex(v.payload).length), v.sealedSize);
    const decoded = envelope.Envelope.decode(hex(v.envelope));
    assert.ok(envelope.hasValidId(decoded));
    const opened = envelope.open(recipient, decoded);
    assert.equal(opened.payload.toString('hex'), v.payload);
    assert.deepEqual(opened.senderKey, sender.publicKey);
    assert.equal(opened.ackSecret.toString('hex'), v.ackSecret);
    assert.ok(envelope.verifyAck(decoded.ackHash, opened.ackSecret));
    // Falscher Empfänger, manipulierter Kopf.
    assert.throws(() => envelope.open(sender, decoded));
    const bad = Buffer.from(hex(v.envelope));
    bad[20] ^= 1;
    assert.throws(() => envelope.open(recipient, envelope.Envelope.decode(bad)));
  }
});

test('Payloads: kotlinx-CBOR lesen und Byte für Byte gleich schreiben', () => {
  assert.ok(K.payloads.length >= 40);
  for (const v of K.payloads) {
    const p = payload.decodePayload(hex(v.hex));
    assert.equal(p.$type, v.json['#type'], v.name);
    assertMatches(p, v.json, v.name);
    assert.equal(payload.encodePayload(p).toString('hex'), v.hex, `${v.name}: Kodierung`);
    // Verschachtelte Inhalte (Hüllen, Netz-Ereignisse) lassen sich ebenso lesen.
    for (const inner of [p.inner, ...(p.events ?? []).map((e) => e.inner)]) {
      if (inner) assert.ok(payload.decodePayload(inner).$type, `${v.name}: innerer Payload`);
    }
  }
});

test('Unbekannte Payload-Typen werfen UnknownPayload, unbekannte Felder werden überlesen', () => {
  const w = new cbor.Writer();
  w.startArray();
  w.text('zukunft');
  w.startMap();
  w.end();
  w.end();
  assert.throws(() => payload.decodePayload(w.result()), payload.UnknownPayload);
  const m = new cbor.Writer();
  m.startArray();
  m.text('read');
  m.startMap();
  m.text('ids');
  m.startArray();
  m.text('a');
  m.end();
  m.text('neuesFeld');
  m.int(7);
  m.text('at');
  m.int(5);
  m.end();
  m.end();
  assert.deepEqual(payload.decodePayload(m.result()), { $type: 'read', ids: ['a'], at: 5 });
});

test('Hello, Linkprofil und Signal-Frames wie kotlinx', () => {
  const classOf = (name) =>
    name.startsWith('hello')
      ? 'Hello'
      : name.startsWith('link-profile')
        ? 'LinkProfile'
        : name.startsWith('net-presence')
          ? 'NetPresence'
          : name.startsWith('net-watch')
            ? 'NetWatch'
            : { 'net-signal': 'NetSignal', typing: 'TypingSignal', presence: 'PresenceSignal' }[name];
  for (const v of [...K.hellos, ...K.frames]) {
    const cls = classOf(v.name);
    const obj = payload.decodeClass(cls, hex(v.hex));
    assertMatches(obj, v.json, v.name);
    assert.equal(payload.encodeClass(cls, obj).toString('hex'), v.hex, v.name);
  }
});

test('CallSignal (Frame CALL_SIGNAL) mit NetCallRef: Vektoren aus kotlinx und der Bridge, beide Richtungen', () => {
  // Kopie von meshup-bridge pkg/meshcall/testdata/signal_vectors.json (873edfe, Wechsel Sprache → Video), erzeugt mit echtem
  // kotlinx-serialization-cbor 1.11.0 aus einer wörtlichen Kopie von CallSignal plus net/NetCallRef
  // (testdata/gen-signal-vectors.sh). kotlin = wie die App schreibt, go = wie die Bridge schreibt, kotlinReadsGo = was
  // kotlinx daraus liest.
  const V = require('./vectors/call-signal-vectors.json');
  assert.ok(V.cases.length >= 20);
  // future-fields schrieb eine spätere App (mehr Felder); signal ist das, was das heutige Schema daraus liest.
  const writtenByOtherSchema = new Set(['future-fields']);
  // upgrade (Wechsel zu Video): Fehlt es (ältere Vektoren), liest das Gateway false – geschrieben wird es dann nicht.
  const withUpgrade = (sig) => ({ ...sig, upgrade: sig.upgrade ?? false });
  // Die Vektoren decken den Wechsel zu Video ab: Typen 16–18 (mit den Gründen 0–2) und upgrade nach net.
  for (const type of [16, 17, 18]) assert.ok(V.cases.some((c) => c.signal.type === type), `Typ ${type}`);
  for (const reason of [0, 1, 2]) assert.ok(V.cases.some((c) => c.signal.type === 18 && c.signal.reason === reason), `VIDEO_DECLINE ${reason}`);
  assert.ok(V.cases.some((c) => c.signal.upgrade && c.signal.net), 'upgrade mit net');
  for (const c of V.cases) {
    // App → Gateway: lesen; Gateway → App bzw. Bridge: Byte für Byte wie kotlinx schreiben.
    assert.deepEqual(payload.decodeClass('CallSignal', hex(c.kotlin)), withUpgrade(c.signal), `${c.name}: lesen`);
    if (!writtenByOtherSchema.has(c.name)) assert.equal(payload.encodeClass('CallSignal', c.signal).toString('hex'), c.kotlin, `${c.name}: schreiben`);
    // Bridge → Gateway: die kerndeterministische Kodierung der Bridge liest das Gateway wie kotlinx.
    assert.deepEqual(payload.decodeClass('CallSignal', hex(c.go)), withUpgrade(c.kotlinReadsGo), `${c.name}: Kodierung der Bridge`);
  }
  // Pflichtfelder fehlen (callId bzw. net.chatId): Fehler – das Gateway verwirft den Frame.
  assert.throws(() => payload.decodeClass('CallSignal', cbor.encode({ type: 1 })));
  assert.throws(() => payload.decodeClass('CallSignal', cbor.encode({ callId: 'c', type: 1, net: { callId: 'W' } })));
});

test('CallSignal.upgrade (Wechsel zu Video): letztes Feld nach net, Standard false – wie kotlinx (CallSignalUpgradeTest der App)', () => {
  // Dieselbe Kodierung prüft die App: kotlinx-Regeln, Map unbestimmter Länge, upgrade nach net.
  const UPGRADE_OFFER = [
    'bf',
    '6663616c6c4964', '626331', // callId: "c1"
    '6474797065', '01', // type: OFFER
    '636e6574', 'bf', '66636861744964', '6178', 'ff', // net: {chatId: "x"}
    '6775706772616465', 'f5', // upgrade: true
    'ff',
  ].join('');
  const sig = { callId: 'c1', type: 1, net: { chatId: 'x' }, upgrade: true };
  assert.equal(payload.encodeClass('CallSignal', sig).toString('hex'), UPGRADE_OFFER);
  const read = payload.decodeClass('CallSignal', hex(UPGRADE_OFFER));
  assert.equal(read.upgrade, true);
  assert.equal(read.net.chatId, 'x');
  // Ohne upgrade unverändert wie vorher (fehlt in den Bytes).
  const plain = payload.encodeClass('CallSignal', { callId: 'c1', type: 16 });
  assert.equal(plain.toString('hex'), 'bf6663616c6c49646263316474797065' + '10' + 'ff');
  assert.equal(payload.decodeClass('CallSignal', plain).upgrade, false);
  // Die neuen Typen 16–18 sind gewöhnliche Zahlen; der Grund von VIDEO_DECLINE (0–2) steht in reason.
  assert.deepEqual(payload.decodeClass('CallSignal', payload.encodeClass('CallSignal', { callId: 'c1', type: 18, reason: 2 })).reason, 2);
});

test('NetCall.here (call.v2): letztes Feld, Standard false – fehlt in den Bytes, wenn false', () => {
  const call = { id: '4F2A9C61E07B3D58A1C9E2F4B6D80A13', state: 'ended', startedAt: 1791200000000, durationMs: 151000, here: true };
  // kotlinx-Regeln von Hand: Map unbestimmter Länge, Deklarationsreihenfolge, Standardwerte fehlen, here als letztes Feld
  // (Kopf und Dauer wie im Kotlin-Vektor net-ev-call-ended).
  const expected = [
    'bf',
    '626964', '7820', Buffer.from(call.id).toString('hex'),
    '657374617465', '65656e646564',
    '69737461727465644174', '1b000001a10bd6f800',
    '6a6475726174696f6e4d73', '1a00024dd8',
    '6468657265', 'f5',
    'ff',
  ].join('');
  assert.equal(payload.encodeClass('NetCall', call).toString('hex'), expected);
  assert.deepEqual(payload.decodeClass('NetCall', Buffer.from(expected, 'hex')), { video: false, group: false, elsewhere: false, ...call });
  assert.ok(!payload.encodeClass('NetCall', { ...call, here: false }).toString('hex').includes('6468657265'), 'false fehlt');
});

test('Online-Status (Bridge-Link 1.4): net.presence der Bridge wird Byte für Byte zu NetPresence wie in Payload.kt', () => {
  const translate = require('../src/gateway/translate');
  const fromBridge = BRIDGE.filter((v) => v.type === 'net.presence');
  assert.equal(fromBridge.length, 3);
  for (const v of fromBridge) {
    const kotlin = K.frames.find((f) => f.name === v.name);
    assert.ok(kotlin, `Kotlin-Vektor ${v.name} fehlt`);
    const p = translate.netPresence(cbor.decode(hex(v.hex)).b, 0);
    assert.equal(payload.encodeClass('NetPresence', p).toString('hex'), kotlin.hex, v.name);
  }
  // Gerät → Gateway: NET_WATCH wie NetWatch in Payload.kt.
  const on = K.frames.find((f) => f.name === 'net-watch-on');
  assert.deepEqual({ ...payload.decodeClass('NetWatch', hex(on.hex)) }, { chatId: '!9BGcOc0OXeaev9XHH6v4rg:bridge.meshup.invalid', watching: true });
  assert.equal(FrameType.NET_PRESENCE, 0x33);
  assert.equal(FrameType.NET_WATCH, 0x34);
});

test('Gerätelisten: Prüfung wie DeviceListRules, kanonischer Body wie DeviceListCodec', () => {
  for (const v of K.deviceLists) {
    const signed = devicelist.decodeSigned(hex(v.encoded));
    assert.equal(signed.body.toString('hex'), v.body, v.name);
    assert.equal(signed.sig.toString('hex'), v.sig);
    assert.equal(devicelist.encodeSigned(signed).toString('hex'), v.encoded);
    const result = devicelist.check(v.account, signed);
    assert.equal(result.valid, v.valid, `${v.name}: ${result.reason ?? ''}`);
    if (!v.valid) {
      assert.equal(result.reason, v.reason, v.name);
      continue;
    }
    assert.equal(result.list.version, v.version);
    assert.deepEqual(result.list.devices.map((d) => d.key), v.devices);
    assert.deepEqual(result.list.revoked, v.revoked);
    assert.equal(result.list.devices.find((d) => d.primary).key, v.primary);
    assert.equal(devicelist.encodeBody(devicelist.decodeBody(signed.body)).toString('hex'), v.body, `${v.name}: kanonisch`);
  }
});

test('Gerätelisten: Übernahme-Regeln (Version, Widerruf, Konflikt)', () => {
  const lists = Object.fromEntries(K.deviceLists.filter((v) => v.valid).map((v) => [v.name, devicelist.check(v.account, devicelist.decodeSigned(hex(v.encoded))).list]));
  const empty = { current: null, revoked: new Set() };
  const first = devicelist.decide(lists['three-devices'], empty);
  assert.ok(first.accept);
  assert.equal(first.devices.length, 3);
  assert.deepEqual([...first.newlyRevoked], [K.keys.r.public]);
  const known = { current: lists['three-devices'], revoked: new Set(first.newlyRevoked) };
  assert.equal(devicelist.decide(lists['three-devices'], known).why, 'unchanged');
  assert.equal(devicelist.decide(lists.single, known).why, 'outdated');
  const v3 = devicelist.decide(lists['v3-revokes-d1'], known);
  assert.ok(v3.accept);
  assert.ok(v3.newlyRevoked.has(K.keys.d1.public));
  assert.deepEqual(v3.devices.map((d) => d.key).sort(), [K.keys.a.public, K.keys.d2.public].sort());
  // Zustellziele: das Konto zuerst, ohne Liste genau ein Umschlag an das Konto.
  const t = devicelist.deliveryTargets(K.keys.a.public, first.devices, 2);
  assert.equal(t.keys[0], K.keys.a.public);
  assert.equal(t.single, false);
  assert.equal(devicelist.deliveryTargets(K.keys.a.public, null, 0).single, true);
});

test('XEdDSA: Signaturen wie XEdDSA.kt, Prüfung mit denselben Ergebnissen', () => {
  for (const v of K.xeddsa) {
    if (v.private) {
      assert.equal(xeddsa.sign(hex(v.private), hex(v.message), hex(v.random)).toString('hex'), v.signature, v.name);
      assert.equal(kp(v.private).publicKey.toString('hex'), v.public);
    }
    assert.equal(xeddsa.verify(hex(v.public), hex(v.message), hex(v.signature)), v.valid, v.name);
  }
  // Zufällige Schlüssel: JS signiert, OpenSSL prüft.
  for (let i = 0; i < 5; i++) {
    const k = KeyPair.generate();
    const msg = crypto.randomBytes(40 + i);
    assert.ok(xeddsa.verify(k.publicKey, msg, xeddsa.sign(k.privateKey, msg)));
  }
});

test('SecureLink: Handshake und Frames Byte für Byte wie SecureLink.kt', () => {
  const v = K.secureLink;
  const init = new HandshakeState({ initiator: true, prologue: Buffer.from('MeshUp-link/1'), s: kp(v.initiatorStatic), e: kp(v.initiatorEphemeral) });
  const resp = new HandshakeState({ initiator: false, prologue: Buffer.from('MeshUp-link/1'), s: kp(v.responderStatic), e: kp(v.responderEphemeral) });
  const frame = (m) => Buffer.concat([Buffer.from([m.length >> 8, m.length & 0xff]), m]);
  const m1 = init.writeMessage();
  resp.readMessage(m1);
  const m2 = resp.writeMessage(hex(v.helloResponder));
  assert.equal(frame(m2).toString('hex'), v.responderWire);
  assert.equal(init.readMessage(m2).toString('hex'), v.helloResponder);
  const m3 = init.writeMessage(hex(v.helloInitiator));
  resp.readMessage(m3);
  const magic = Buffer.from([0x4d, 0x53, 0x48, 0x55, 1]);
  assert.equal(Buffer.concat([magic, frame(m1), frame(m3)]).toString('hex'), v.initiatorWire);
  assert.equal(init.handshakeHash.toString('hex'), v.handshakeHash);
  const iSend = init.split().send;
  const rSend = resp.split().send;
  for (const f of v.framesInitiator) assert.equal(encodeFrame(iSend, f.type, hex(f.body)).toString('hex'), f.wire);
  const big = Buffer.alloc(61000);
  for (let i = 0; i < big.length; i++) big[i] = i % 251;
  const bigWire = encodeFrame(rSend, v.framesResponder[0].type, big);
  assert.equal(bigWire.length, v.framesResponder[0].wireSize);
  assert.equal(crypto.createHash('sha256').update(bigWire).digest('hex'), v.framesResponder[0].wireSha256);
  assert.equal(encodeFrame(rSend, FrameType.DONE, hex(v.framesResponder[1].body)).toString('hex'), v.framesResponder[1].wire);
});

test('SecureLink über einen echten Socket: Hello, Frames, Stücke über 60000 Byte', async (t) => {
  const a = KeyPair.generate();
  const b = KeyPair.generate();
  const server = net.createServer();
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  t.after(() => server.close());
  const accepted = new Promise((resolve) => server.once('connection', (s) => resolve(SecureLink.handshake(s, { identity: b, hello: { name: 'Bridge', relay: false, features: 7 }, initiator: false }))));
  const socket = net.connect(server.address().port, '127.0.0.1');
  await new Promise((r) => socket.once('connect', r));
  const left = await SecureLink.handshake(socket, { identity: a, hello: { name: 'Anna', devices: 2, features: 31 }, initiator: true });
  const right = await accepted;
  assert.equal(left.remoteHello.name, 'Bridge');
  assert.equal(left.remoteHello.relay, false);
  assert.equal(right.remoteHello.devices, 2);
  assert.deepEqual(right.remoteKey, a.publicKey);
  const got = [];
  right.on('frame', (type, body) => got.push([type, body]));
  right.start();
  left.start();
  const big = crypto.randomBytes(130000);
  left.send(FrameType.PING);
  left.send(FrameType.ENVELOPE, big);
  await new Promise((r) => setTimeout(r, 100));
  assert.equal(got.length, 2);
  assert.equal(got[0][0], FrameType.PING);
  assert.deepEqual(got[1][1], big);
  left.close();
  right.close();
});

test('Bridge-Link: CBOR kerndeterministisch wie die Bridge', () => {
  for (const v of BRIDGE) {
    const decoded = cbor.decode(hex(v.hex));
    assert.equal(decoded.t, v.type, v.name);
    assert.equal(cbor.encode(decoded).toString('hex'), v.hex, v.name);
  }
  // Doppelte Schlüssel und Bytes nach dem Element sind Fehler.
  assert.throws(() => cbor.decode(hex('a2616101616102')));
  assert.throws(() => cbor.decode(hex('0101')));
  // Kürzeste Gleitkommazahl.
  assert.equal(cbor.encode(1.5).toString('hex'), 'f93e00');
  assert.equal(cbor.encode(52.52).toString('hex'), 'fb404a428f5c28f5c3');
  assert.equal(cbor.encode(0.1).length, 9);
  assert.equal(cbor.encode(100000.5).toString('hex'), 'fa47c35040');
  assert.equal(EMPTY.length, 0);
});
