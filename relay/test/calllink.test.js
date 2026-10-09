'use strict';

/**
 * Call-Link 1.0 (src/gateway/calllink.js, docs/call-link.md) gegen die Attrappe der Bridge (fake-callbridge.js) bzw. einen
 * rohen Socket-Server: Präambel, hello mit token und instance, Rahmen in beide Richtungen (auch zerteilt), Fehlerfälle,
 * bye, ping/pong und „tot nach Stille“, Neuverbinden, Verwerfen von Ton bei Stau – Signale gehen nie verloren.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const net = require('node:net');
const path = require('node:path');
const cbor = require('../src/mesh/cbor');
const { CallLink, Kind, MAGIC, MAX_FRAME, MEDIA_BACKLOG_MAX, encodeFrame } = require('../src/gateway/calllink');
const { FakeCallBridge } = require('./fake-callbridge');

const wait = (ms) => new Promise((r) => setTimeout(r, ms));
const KEY = 'ab'.repeat(32);
const B = Buffer.alloc(32, 0xbb);

async function until(cond, timeoutMs = 4000, what = 'Bedingung') {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (await cond()) return;
    await wait(10);
  }
  throw new Error(`${what} nicht erfüllt`);
}

let n = 0;
function tmpSocket(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-cl-${process.pid}-${n++}-`));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  return path.join(dir, 'call.sock');
}

function client(t, socketPath, extra = {}) {
  const logs = [];
  const link = new CallLink({ socketPath, hello: () => ({ token: 'geheim', instance: 'inst-1', gateway: B, owner: null }), log: (m) => logs.push(m), backoffMs: 50, ...extra });
  link.logs = logs;
  t.after(() => link.stop());
  return link;
}

const audio = (seq) => {
  const b = Buffer.alloc(165, seq & 0xff);
  b.writeUInt16BE(seq & 0xffff, 0);
  return b;
};

test('Präambel, hello mit token und instance, Rahmen in beide Richtungen – byte-genau, auch zerteilt', async (t) => {
  const socketPath = tmpSocket(t);
  const bridge = new FakeCallBridge({ socketPath, token: 'geheim', instance: 'inst-1', hello: { bridge: 'meshup-bridge/9.9' } });
  await bridge.listen();
  t.after(() => bridge.close());
  const link = client(t, socketPath);
  const connected = new Promise((r) => link.once('connected', r));
  link.start();
  const hello = await connected;
  assert.equal(hello.bridge, 'meshup-bridge/9.9');
  assert.equal(hello.maxActive, 1);
  const gw = bridge.hellos[0];
  assert.equal(gw.proto, 1);
  assert.equal(gw.minor, 0);
  assert.equal(gw.token, 'geheim');
  assert.equal(gw.instance, 'inst-1');
  assert.deepEqual(gw.gateway, B);
  assert.equal('owner' in gw, false, 'null fällt weg');

  // Gateway → Bridge: SIG unverändert, AUD unverändert.
  const sig = Buffer.from('bf6663616c6c49646163647479706503ff', 'hex');
  assert.equal(link.sendSig(KEY, sig), true);
  assert.equal(link.sendMedia(Kind.AUD, Buffer.from(KEY, 'hex'), audio(7)), true);
  await until(() => bridge.sigs.length === 1 && bridge.media.length === 1, 2000, 'SIG und AUD bei der Bridge');
  assert.equal(bridge.sigs[0].key, KEY);
  assert.deepEqual(bridge.sigs[0].body, sig);
  assert.deepEqual(bridge.media[0].body, audio(7));
  assert.equal(bridge.media[0].kind, Kind.AUD);

  // Bridge → Gateway, ein Rahmen Byte für Byte zerteilt, dazu CTL.
  const got = [];
  link.on('sig', (k, b) => got.push(['sig', k, b]));
  link.on('media', (kind, k, b) => got.push(['media', kind, k, Buffer.from(b)]));
  link.on('ctl', (m) => got.push(['ctl', m.t, m.key]));
  const frame = encodeFrame(Kind.AUD, Buffer.from(KEY, 'hex'), audio(8));
  for (const byte of frame) {
    bridge.sendRaw(Buffer.from([byte]));
    await wait(1);
  }
  bridge.sendSig(KEY, sig);
  bridge.sendCtl({ t: 'media', key: Buffer.from(KEY, 'hex'), callId: 'c1', on: true });
  bridge.sendRaw(encodeFrame(0x7f, null, Buffer.from('zukunft'))); // unbekannte Art: überlesen
  bridge.sendCtl({ t: 'neu-in-1.1', x: 1 }); // unbekannter CTL-Typ: an die Weiche, die überliest
  await until(() => got.length === 4, 2000, 'Rahmen der Bridge');
  assert.deepEqual(got[0], ['media', Kind.AUD, KEY, audio(8)]);
  assert.deepEqual(got[1], ['sig', KEY, sig]);
  assert.equal(got[2][0], 'ctl');
  assert.equal(got[2][1], 'media');
  assert.deepEqual(got[2][2], Buffer.from(KEY, 'hex'));
  assert.equal(got[3][1], 'neu-in-1.1');
  assert.equal(link.stats.ignored, 1);
  assert.equal(link.connected, true, 'Unbekanntes trennt nicht');
});

/** Roher Server: schickt nach der Verbindung bytes und meldet, ob der Client trennt. */
async function rawServer(t, bytes) {
  const socketPath = tmpSocket(t);
  const closes = [];
  const server = net.createServer((s) => {
    s.on('error', () => {});
    s.on('close', () => closes.push(Date.now()));
    s.resume(); // lesen, sonst sieht der Server das Ende nicht
    s.write(bytes);
  });
  await new Promise((r) => server.listen(socketPath, r));
  t.after(() => server.close());
  return { socketPath, closes };
}

test('Fehlerfälle: falsche Präambel, Version, Rahmen 0 bzw. über 1 MiB, CTL ohne t, SIG ohne Schlüssel – Client trennt', async (t) => {
  const hello = encodeFrame(Kind.CTL, null, cbor.encode({ t: 'hello', proto: 1 }));
  const big = Buffer.alloc(4);
  big.writeUInt32BE(MAX_FRAME + 1, 0);
  const cases = [
    ['falsche Präambel', Buffer.from('MSHB\x01')],
    ['Version 2', Buffer.from([0x4d, 0x53, 0x48, 0x43, 0x02])],
    ['Rahmen 0', Buffer.concat([MAGIC, Buffer.alloc(4)])],
    ['Rahmen über 1 MiB', Buffer.concat([MAGIC, big])],
    ['CTL ohne t', Buffer.concat([MAGIC, encodeFrame(Kind.CTL, null, cbor.encode({ x: 1 }))])],
    ['CTL keine Map', Buffer.concat([MAGIC, encodeFrame(Kind.CTL, null, cbor.encode([1, 2]))])],
    ['hello mit proto 2', Buffer.concat([MAGIC, encodeFrame(Kind.CTL, null, cbor.encode({ t: 'hello', proto: 2 }))])],
    ['SIG ohne Schlüssel', Buffer.concat([MAGIC, hello, encodeFrame(Kind.SIG, null, Buffer.alloc(10))])],
    ['kaputtes CBOR', Buffer.concat([MAGIC, encodeFrame(Kind.CTL, null, Buffer.from([0xbf, 0x61]))])],
  ];
  for (const [what, bytes] of cases) {
    const { socketPath, closes } = await rawServer(t, bytes);
    const link = client(t, socketPath, { backoffMs: 5000 });
    let connected = 0;
    link.on('connected', () => connected++);
    link.start();
    await until(() => closes.length >= 1, 2000, `${what}: getrennt`);
    if (what !== 'SIG ohne Schlüssel') assert.equal(connected, 0, `${what}: nicht verbunden`);
    link.stop();
  }
  // Vor dem hello der Bridge gilt nur CTL: ein SIG wird überlesen, die Verbindung bleibt.
  const { socketPath, closes } = await rawServer(t, Buffer.concat([MAGIC, encodeFrame(Kind.SIG, Buffer.from(KEY, 'hex'), Buffer.from([1])), hello]));
  const link = client(t, socketPath);
  const sigs = [];
  link.on('sig', (...a) => sigs.push(a));
  link.start();
  await until(() => link.connected, 2000, 'verbunden');
  assert.equal(sigs.length, 0);
  assert.equal(link.stats.ignored, 1);
  assert.equal(closes.length, 0);
});

test('Schreiben zu großer Rahmen wirft, statt die Gegenseite zu verwirren', () => {
  assert.throws(() => encodeFrame(Kind.SIG, Buffer.alloc(32), Buffer.alloc(MAX_FRAME)), /zu groß/);
  assert.equal(encodeFrame(Kind.SIG, Buffer.alloc(32), Buffer.alloc(MAX_FRAME - 33)).length, 4 + MAX_FRAME);
});

test('bye: falsches Token → kein Anschluss, neuer Versuch mit Pause; replaced → mindestens 60 s Ruhe', async (t) => {
  const socketPath = tmpSocket(t);
  const bridge = new FakeCallBridge({ socketPath, token: 'anderes' });
  await bridge.listen();
  t.after(() => bridge.close());
  const link = client(t, socketPath);
  const byes = [];
  link.on('bye', (r) => byes.push(r));
  link.start();
  await until(() => bridge.hellos.length >= 3, 4000, 'erneute Versuche');
  assert.equal(link.connected, false);
  assert.ok(byes.every((r) => r === 'unauthorized'));
  // Die Pause wächst (50, 100, 200 … ms): Beim dritten hello sind mindestens zwei Versuche gescheitert.
  assert.ok(link.backoff >= 200, `Pause ${link.backoff}`);

  // Richtiges Token: verbunden; ein zweiter Client verdrängt den ersten.
  bridge.token = 'geheim';
  await until(() => link.connected, 4000, 'verbunden');
  const other = client(t, socketPath);
  other.start();
  await until(() => other.connected && !link.connected, 4000, 'ersetzt');
  assert.ok(link.replacedUntil - Date.now() > 55000, 'nach replaced mindestens 60 s Ruhe');
  assert.equal(link.socket, null);
});

test('ping alle pingMs, Antwort pong; schweigt die Bridge, ist die Verbindung nach deadMs tot und wird neu aufgebaut', async (t) => {
  const socketPath = tmpSocket(t);
  const bridge = new FakeCallBridge({ socketPath });
  await bridge.listen();
  t.after(() => bridge.close());
  const link = client(t, socketPath, { pingMs: 100, deadMs: 400 });
  const downs = [];
  link.on('disconnected', (err) => downs.push(err?.message));
  link.start();
  await until(() => link.connected, 2000, 'verbunden');
  await wait(450);
  assert.ok(bridge.pings >= 3, `pings ${bridge.pings}`);
  assert.equal(link.connected, true, 'mit pong lebendig');
  // Die Bridge antwortet auf ping, aber sendet auch selbst ping: das Gateway antwortet mit pong (kein CTL an die Weiche).
  const ctl = [];
  link.on('ctl', (m) => ctl.push(m));
  bridge.sendCtl({ t: 'ping' });
  await wait(50);
  assert.equal(ctl.length, 0);

  bridge.silent = true;
  await until(() => downs.length === 1, 2000, 'als tot erkannt');
  assert.match(downs[0], /nichts von der Bridge/);
  bridge.silent = false;
  await until(() => link.connected, 2000, 'neu verbunden');
  assert.ok(bridge.accepted >= 2);
});

test('Stau: Ton wird über 64 KiB Ungeschriebenem verworfen, Signale nie – und kommen in der Reihenfolge an', async (t) => {
  const socketPath = tmpSocket(t);
  const bridge = new FakeCallBridge({ socketPath });
  await bridge.listen();
  t.after(() => bridge.close());
  const link = client(t, socketPath, { pingMs: 60000, deadMs: 60000 });
  link.start();
  await until(() => link.connected && bridge.client, 2000, 'verbunden');
  bridge.pause();
  const key = Buffer.from(KEY, 'hex');
  let sent = 0;
  let dropped = 0;
  // Erst füllt sich der Puffer des Kernels (je nach System 200 KiB bis 16 MiB), dann der des Sockets: senden, bis verworfen
  // wird, danach noch 1000 – die alle verworfen werden.
  for (let i = 0; dropped < 1000 && i < 400000; i++) {
    if (link.sendMedia(Kind.AUD, key, audio(i))) sent++;
    else dropped++;
  }
  assert.equal(dropped, 1000, 'Ton verworfen');
  assert.ok(link.backlog <= MEDIA_BACKLOG_MAX + 4 + 1 + 32 + 165, `Stau ${link.backlog}`);
  assert.equal(link.stats.dropped, dropped);
  // Signale gehen trotzdem raus (hinter dem Ton im Socket).
  const sig = Buffer.from('bf6663616c6c49646178647479706505ff', 'hex');
  assert.equal(link.sendSig(KEY, sig), true);
  assert.ok(link.backlog > MEDIA_BACKLOG_MAX, 'SIG kam trotz Stau dazu');
  bridge.resume();
  await until(() => bridge.sigs.length === 1, 4000, 'SIG nach dem Stau');
  assert.equal(bridge.media.length, sent);
  assert.deepEqual(bridge.sigs[0].body, sig);
  // Reihenfolge des Tons blieb (Lücken nur durch Verwerfen am Ende).
  const seqs = bridge.media.map((m) => m.body.readUInt16BE(0));
  for (let i = 1; i < seqs.length; i++) assert.ok(seqs[i] === (seqs[i - 1] + 1) % 65536, `seq ${seqs[i - 1]} → ${seqs[i]}`);
});
