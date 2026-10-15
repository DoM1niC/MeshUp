'use strict';

/**
 * Kleinere Bausteine der Optimierungen: Eingangspuffer (bytequeue.js), laufende Summe der Warteschlange, deliver kodiert
 * je Payload einmal, WANT mit Gegendruck, Bridge-Link mit Gesamtfrist und ohne Nachricht hinter einer gescheiterten, eine
 * nicht kodierbare überspringt er.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const crypto = require('node:crypto');
const { KeyPair } = require('../src/noise');
const { ByteQueue } = require('../src/gateway/bytequeue');
const { EnvelopeQueue } = require('../src/gateway/queue');
const { Gateway } = require('../src/gateway/gateway');
const { BridgeLink } = require('../src/gateway/bridgelink');
const { CborError } = require('../src/mesh/cbor');
const payload = require('../src/mesh/payload');
const { FrameType } = require('../src/mesh/securelink');
const { FakeBridge } = require('./fake-bridge');
const { signedList } = require('./sim-device');

const wait = (ms) => new Promise((r) => setTimeout(r, ms));

async function until(cond, timeoutMs = 5000, what = 'Bedingung') {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (await cond()) return;
    await wait(10);
  }
  throw new Error(`${what} nicht erfüllt`);
}

let seq = 0;
function tmp(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-units-${process.pid}-${seq++}-`));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  return dir;
}

test('ByteQueue: Rahmen über Blockgrenzen, ohne den Rest neu anzuhängen', () => {
  const q = new ByteQueue();
  const all = crypto.randomBytes(1000);
  for (let i = 0; i < all.length; i += 7) q.push(all.subarray(i, i + 7));
  assert.equal(q.length, 1000);
  assert.ok(q.peek(10).equals(all.subarray(0, 10)), 'peek über Blockgrenze');
  assert.equal(q.length, 1000);
  assert.ok(q.take(3).equals(all.subarray(0, 3)));
  q.skip(5);
  assert.ok(q.take(100).equals(all.subarray(8, 108)));
  assert.ok(q.take(0).equals(Buffer.alloc(0)));
  assert.ok(q.take(892).equals(all.subarray(108)));
  assert.equal(q.length, 0);
  assert.throws(() => q.take(1), RangeError);
});

test('Warteschlange: Größe je Gerät laufend geführt, Grenze wie bisher (Stilles zuerst)', (t) => {
  const dir = tmp(t);
  const q = new EnvelopeQueue({ dir, secret: crypto.randomBytes(32), maxBytesPerDevice: 2500, log: () => {} });
  const dev = 'ab'.repeat(32);
  const add = (id, n, wake) => q.add(dev, id, crypto.randomBytes(n), { expiresAt: Date.now() + 60000, ackHash: '00', wake });
  add('a'.repeat(32), 1000, false);
  add('b'.repeat(32), 1000, true);
  assert.equal(q.bytes(dev), 2000);
  add('c'.repeat(32), 1000, true);
  assert.equal(q.count(dev), 2, 'eins musste weichen');
  assert.ok(!q.entry('a'.repeat(32)), 'zuerst das Stille');
  assert.equal(q.bytes(dev), 2000);
  q.remove('b'.repeat(32));
  assert.equal(q.bytes(dev), 1000);
  q.clear(dev);
  assert.equal(q.bytes(dev), 0);
});

/** Gateway ohne Start, gekoppelt mit Konto A und zwei weiteren Geräten. */
function boundGateway(t) {
  const dir = tmp(t);
  const gw = new Gateway({ dataDir: path.join(dir, 'gw'), nodes: [], bridgeSocket: path.join(dir, 'bridge.sock'), name: 'Test-Bridge', log: () => {} });
  const a = KeyPair.generate();
  const others = [{ keys: KeyPair.generate() }, { keys: KeyPair.generate() }];
  gw.owner.bind(a.publicKey.toString('hex'));
  gw.owner.receiveList(signedList(a, 1, others), a.publicKey.toString('hex'));
  t.after(() => gw.stop());
  return { gw, devices: gw.owner.devices() };
}

test('deliver: je Payload einmal kodiert (samt Hülle), versiegelt je Gerät', (t) => {
  const { gw, devices } = boundGateway(t);
  assert.equal(devices.length, 3);
  const orig = payload.encodePayload;
  let calls = 0;
  payload.encodePayload = (...args) => {
    calls++;
    return orig(...args);
  };
  try {
    const ids = gw.deliver({ all: { $type: 'msg', id: 'x', sentAt: Date.now(), text: 'Hallo' }, kind: 'text' });
    assert.equal(ids.length, 3);
    assert.equal(calls, 2, 'Inhalt und Mehrgeräte-Hülle je einmal (vorher je Gerät)');
  } finally {
    payload.encodePayload = orig;
  }
});

test('WANT: Umschläge einer nach dem anderen, jeweils erst nach dem Senden des vorigen', async (t) => {
  const { gw, devices } = boundGateway(t);
  const ids = gw.deliver({ all: { $type: 'msg', id: 'w', sentAt: Date.now(), text: 'für die anderen' }, kind: 'text' }).concat(
    gw.deliver({ all: { $type: 'msg', id: 'w2', sentAt: Date.now(), text: 'noch einer' }, kind: 'text' }),
  );
  let inflight = 0;
  let most = 0;
  const sent = [];
  const s = {
    key: devices[0],
    usable: true,
    known: new Set(),
    probeIfQuiet() {},
    link: {
      async sendAsync(type, bytes) {
        assert.equal(type, FrameType.ENVELOPE);
        inflight++;
        most = Math.max(most, inflight);
        await wait(5);
        sent.push(bytes);
        inflight--;
        return true;
      },
    },
  };
  const body = Buffer.concat([...ids, ids[0]].map((id) => Buffer.from(id, 'hex')));
  await gw.sendWanted(s, body);
  assert.equal(sent.length, ids.length, 'jeder einmal');
  assert.equal(most, 1, 'nie mehrere zugleich im Puffer');
});

test('Bridge-Link: Gesamtfrist trotz laufender Blöcke; nichts hinter einer gescheiterten Nachricht übernehmen', async (t) => {
  const dir = tmp(t);
  const socketPath = path.join(dir, 'link.sock');
  const bridge = new FakeBridge({ socketPath });
  // „drip“: Blöcke ohne Ende, nie ein result.
  const handle = bridge.handle.bind(bridge);
  bridge.handle = (socket, msg) => {
    if (msg.t !== 'drip') return handle(socket, msg);
    const timer = setInterval(() => (socket.destroyed ? clearInterval(timer) : bridge.write(socket, { t: 'media.chunk', re: msg.id, b: { data: Buffer.alloc(10) } })), 30);
    t.after(() => clearInterval(timer));
    return undefined;
  };
  await bridge.listen();
  const processed = [];
  let failOnce = true;
  const link = new BridgeLink({
    socketPath,
    state: {},
    saveState: () => {},
    onDurable: async (msg) => {
      if (msg.b.n === 2 && failOnce) {
        failOnce = false;
        throw new Error('kaputt');
      }
      processed.push(msg.b.n);
    },
  });
  t.after(() => {
    link.stop();
    bridge.close();
  });
  link.start();
  await until(() => link.connected && !link.inSnapshot, 3000, 'verbunden');
  let chunks = 0;
  const started = Date.now();
  await assert.rejects(link.request('drip', {}, { idle: true, timeoutMs: 100, totalMs: 300, onChunk: () => chunks++ }), /Gesamtfrist/);
  assert.ok(chunks >= 3, 'Blöcke kamen');
  assert.ok(Date.now() - started < 1000);
  assert.equal(link.pending.size, 0);
  // Nachricht 2 scheitert einmal: 3 darf nicht vorher übernommen werden (sonst fehlte 2 für immer).
  for (const n of [1, 2, 3]) bridge.emitDurable('net.receipt', { n, chatId: '!c:x' });
  await until(() => processed.length >= 3, 6000, 'alle drei verarbeitet');
  assert.deepEqual(processed, [1, 2, 3]);
  assert.equal(link.state.lastSeq, bridge.seq);
});

test('Bridge-Link: Nachricht, die nicht ins Format der App passt, übersprungen statt den Link anzuhalten', async (t) => {
  const dir = tmp(t);
  const socketPath = path.join(dir, 'link.sock');
  const bridge = new FakeBridge({ socketPath });
  await bridge.listen();
  const processed = [];
  const logs = [];
  let connects = 0;
  const link = new BridgeLink({
    socketPath,
    state: {},
    saveState: () => {},
    log: (line) => logs.push(line),
    onDurable: async (msg) => {
      if (msg.b.n === 2) throw new CborError('Reaction.messageId fehlt'); // gelänge auch beim nächsten Mal nicht
      processed.push(msg.b.n);
    },
  });
  link.on('connected', () => connects++);
  t.after(() => {
    link.stop();
    bridge.close();
  });
  link.start();
  await until(() => link.connected && !link.inSnapshot, 3000, 'verbunden');
  const before = connects;
  for (const n of [1, 2, 3]) bridge.emitDurable('net.receipt', { n, chatId: '!c:x' });
  await until(() => processed.length >= 2 && link.state.lastSeq === bridge.seq, 3000, 'alle übernommen');
  assert.deepEqual(processed, [1, 3]);
  assert.equal(connects, before, 'nicht neu verbunden');
  assert.ok(logs.some((l) => /net\.receipt \(seq \d+\) übersprungen: Reaction\.messageId fehlt/.test(l)), logs.join('\n'));
});
