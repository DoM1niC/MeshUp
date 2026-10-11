'use strict';

/**
 * Threads in Netz-Chats (Bridge-Link 1.17, thread.v1, wie Matrix m.thread): NetContent.thread (Ereignis-ID der Wurzel) und
 * replyFallback (replyTo ist nur der Rückfall für Geräte ohne Threads) ⇄ Payload.Message.thread und replyFallback – Kodierung
 * wie in der App (Standardwerte fehlen, ältere Gegenstellen bleiben bytegleich), Übersetzung in beide Richtungen mit und ohne
 * thread.v1 und der Weg durch das Gateway mit simulierter Bridge (fake-bridge.js) und simuliertem App-Gerät (sim-device.js).
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const crypto = require('node:crypto');
const { KeyPair } = require('../src/noise');
const { Relay } = require('../src/relay');
const { Gateway } = require('../src/gateway/gateway');
const translate = require('../src/gateway/translate');
const payload = require('../src/mesh/payload');
const { FakeBridge, SERVER } = require('./fake-bridge');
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

const ROOT = `$root:${SERVER}`;
const PREV = `$prev:${SERVER}`;
const ev = { eventId: `$t:${SERVER}`, at: 5, chatId: '!c', sender: '@x', network: 'matrix' };

test('Payload.Message: thread und replyFallback am Ende, Standardwerte fehlen (ältere Versionen bleiben bytegleich)', () => {
  const plain = { $type: 'msg', id: 'm', sentAt: 1, text: 'Hallo', replyTo: 'r' };
  assert.ok(payload.encodePayload(plain).equals(payload.encodePayload({ ...plain, thread: null, replyFallback: false })));
  const back = payload.decodePayload(payload.encodePayload({ ...plain, thread: 'wurzel', replyFallback: true }));
  assert.deepEqual([back.thread, back.replyFallback, back.replyTo], ['wurzel', true, 'r']);
  const old = payload.decodePayload(payload.encodePayload(plain));
  assert.deepEqual([old.thread, old.replyFallback], [null, false]);
});

test('NetContent → Payload: thread und replyFallback nur mit thread.v1, sonst nur replyTo wie bisher', () => {
  // Rückfall-Antwort im Thread (Matrix is_falling_back): kein Zitat in neuen Apps.
  const fallback = { ...ev, inner: { type: 'msg', text: 'im Thread', thread: ROOT, replyTo: PREV, replyFallback: true } };
  const msg = translate.contentToPayload(fallback, null, { thread: true }).inner;
  assert.deepEqual([msg.thread, msg.replyTo, msg.replyFallback], [ROOT, PREV, true]);
  // Echte Antwort im Thread.
  const real = translate.contentToPayload({ ...ev, inner: { type: 'msg', text: 'genau', thread: ROOT, replyTo: PREV } }, null, { thread: true }).inner;
  assert.deepEqual([real.thread, real.replyTo, real.replyFallback], [ROOT, PREV, undefined]);
  // Ohne replyTo: die Wurzel als Rückfall – Apps ohne Threads zeigen eine Antwort auf sie.
  const bare = translate.contentToPayload({ ...ev, inner: { type: 'msg', text: 'nackt', thread: ROOT } }, null, { thread: true }).inner;
  assert.deepEqual([bare.thread, bare.replyTo, bare.replyFallback], [ROOT, ROOT, true]);
  // Ohne thread.v1: thread ist nur ein Hinweis der Bridge – die App sieht eine gewöhnliche Antwort.
  const old = translate.contentToPayload(fallback).inner;
  assert.deepEqual([old.thread, old.replyTo, old.replyFallback], [undefined, PREV, undefined]);
  // Umfrage und Sticker gehen denselben Weg.
  const poll = translate.contentToPayload({ ...ev, inner: { type: 'msg', text: 'Wann?', poll: { options: [{ id: '1', text: 'a' }, { id: '2', text: 'b' }] }, thread: ROOT, replyTo: ROOT, replyFallback: true } }, null, { thread: true }).inner;
  assert.deepEqual([poll.thread, poll.replyFallback, poll.poll.options], [ROOT, true, ['a', 'b']]);
  const webp = Buffer.from('RIFF\0\0\0\0WEBPVP8 ');
  const sticker = translate.contentToPayload({ ...ev, inner: { type: 'msg', sticker: true, media: { uri: 'mxc://s/1', kind: 'sticker', mime: 'image/webp' }, thread: ROOT, replyTo: PREV } }, { image: webp }, { thread: true }).inner;
  assert.deepEqual([sticker.thread, sticker.replyTo, sticker.replyFallback], [ROOT, PREV, undefined]);
  // Ein leeres oder fremdes thread zählt nicht.
  const junk = translate.contentToPayload({ ...ev, inner: { type: 'msg', text: 'x', thread: 7, replyTo: PREV, replyFallback: true } }, null, { thread: true }).inner;
  assert.deepEqual([junk.thread, junk.replyTo, junk.replyFallback], [undefined, PREV, undefined]);
});

test('Payload → NetContent: thread und replyFallback nur mit thread.v1, sonst die Rückfall-Antwort (fehlt sie: die Wurzel)', () => {
  const p = { $type: 'msg', id: 'm', sentAt: 1, text: 'im Thread', thread: ROOT, replyTo: PREV, replyFallback: true };
  assert.deepEqual(translate.payloadToContent(p, null, { thread: true }), { type: 'msg', text: 'im Thread', replyTo: PREV, thread: ROOT, replyFallback: true });
  assert.deepEqual(translate.payloadToContent({ ...p, replyFallback: false }, null, { thread: true }), { type: 'msg', text: 'im Thread', replyTo: PREV, thread: ROOT });
  // Ältere Bridge: nur die Antwort.
  assert.deepEqual(translate.payloadToContent(p, null, {}), { type: 'msg', text: 'im Thread', replyTo: PREV });
  assert.deepEqual(translate.payloadToContent({ ...p, replyTo: null, replyFallback: false }, null, {}), { type: 'msg', text: 'im Thread', replyTo: ROOT });
  // Mit thread.v1 ohne replyTo: die Bridge setzt den Rückfall selbst.
  assert.deepEqual(translate.payloadToContent({ ...p, replyTo: null, replyFallback: false }, null, { thread: true }), { type: 'msg', text: 'im Thread', thread: ROOT });
  // Decodiert (thread: null, replyFallback: false) – kein Thread, nichts dazu.
  const decoded = payload.decodePayload(payload.encodePayload({ $type: 'msg', id: 'm', sentAt: 1, text: 'normal' }));
  assert.deepEqual(translate.payloadToContent(decoded, null, { thread: true }), { type: 'msg', text: 'normal' });

  // Umfrage, Kontakt, Sticker: dieselben Regeln.
  const poll = translate.payloadToContent({ $type: 'msg', id: 'p', sentAt: 1, text: 'Wann?', poll: { options: ['a', 'b'] }, thread: ROOT, replyTo: ROOT, replyFallback: true }, null, { thread: true });
  assert.deepEqual([poll.thread, poll.replyTo, poll.replyFallback], [ROOT, ROOT, true]);
  const pollOld = translate.payloadToContent({ $type: 'msg', id: 'p', sentAt: 1, text: 'Wann?', poll: { options: ['a', 'b'] }, thread: ROOT, replyTo: ROOT, replyFallback: true }, null, {});
  assert.deepEqual([pollOld.thread, pollOld.replyTo, pollOld.replyFallback], [undefined, ROOT, undefined]);
  const card = translate.payloadToContent({ $type: 'msg', id: 'c', sentAt: 1, vcard: 'BEGIN:VCARD\nEND:VCARD', thread: ROOT, replyTo: PREV }, null, { rich: true, thread: true });
  assert.deepEqual([card.thread, card.replyTo, card.replyFallback], [ROOT, PREV, undefined]);
  const uploaded = { uri: 'mxc://b/st', kind: 'image', mime: 'image/webp', size: 10 };
  const st = translate.payloadToContent({ $type: 'msg', id: 's', sentAt: 1, image: Buffer.from('RIFF'), sticker: { emoji: '😀' }, thread: ROOT, replyTo: PREV, replyFallback: true }, uploaded, { thread: true });
  assert.deepEqual([st.sticker, st.thread, st.replyTo, st.replyFallback], [true, ROOT, PREV, true]);
  const stOld = translate.payloadToContent({ $type: 'msg', id: 's', sentAt: 1, image: Buffer.from('RIFF'), sticker: { emoji: '😀' }, thread: ROOT, replyFallback: false }, uploaded, {});
  assert.deepEqual([stOld.thread, stOld.replyTo], [undefined, ROOT]);
});

let seq = 0;

/** Gateway mit Bridge (mit bzw. ohne thread.v1), Konto A gekoppelt, ein DM-Chat. */
async function setup(t, { feature = true } = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gw-th-${process.pid}-${seq++}-`));
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const socketPath = path.join(dir, 'link.sock');
  const bridge = new FakeBridge({ socketPath });
  if (feature) bridge.features.push('thread.v1');
  await bridge.listen();
  const gw = new Gateway({ dataDir: path.join(dir, 'gw'), nodes: [`127.0.0.1:${port}`], bridgeSocket: socketPath, name: 'Test-Bridge', compat: false, wakeInsecure: true, log: () => {} });
  await gw.start();
  await until(() => gw.bridge.connected, 3000, 'Bridge-Link');
  const B = gw.myKey;
  const aKeys = KeyPair.generate();
  const a = new SimDevice({ keys: aKeys, name: 'A', features: APP_FEATURES | NETWORKS, list: signedList(aKeys, 1, [{ keys: KeyPair.generate() }]), listVersion: 1 });
  await a.connectRelay(port, [B]);
  a.connectTo(B);
  await a.waitLink();
  const secret = Buffer.from(gw.startPairing().bridge.match(/s=([A-Za-z0-9_-]+)/)[1], 'base64url');
  a.send(B, { $type: 'net-pair', secret, name: 'A' });
  await a.waitFor((p) => p.$type === 'net-result' && p.id === 'net-pair' && p.ok, 4000, 'Kopplung');
  const hello = (await a.waitFor((p) => p.$type === 'net-hello')).payload;
  const { chatId, ghostId } = bridge.setupDm();
  await until(() => gw.state.data.chats[chatId], 3000, 'Chat im Spiegel');
  t.after(async () => {
    a.close();
    await gw.stop();
    bridge.close();
    relay.close();
    fs.rmSync(dir, { recursive: true, force: true });
  });
  return { gw, bridge, B, a, chatId, ghostId, hello };
}

function incoming(ctx, inner) {
  const eventId = `$${crypto.randomBytes(12).toString('base64url')}:${SERVER}`;
  ctx.bridge.emitDurable('net.event', { network: 'whatsapp', chatId: ctx.chatId, eventId, sender: ctx.ghostId, at: Date.now(), inner: { type: 'msg', ...inner } });
  return eventId;
}

async function message(device, eventId) {
  const got = await device.waitFor((p) => p.$type === 'net-ev' && p.eventId === eventId, 6000, `Ereignis ${eventId.slice(0, 8)}`);
  return payload.decodePayload(got.payload.inner);
}

test('Durch das Gateway (thread.v1): Thread-Nachricht aus der App an die Bridge, Echo und Antwort aus dem Netz mit thread', async (t) => {
  const ctx = await setup(t);
  assert.ok(ctx.bridge.hellos.at(-1).features.includes('thread.v1'), 'Gateway nennt thread.v1');
  assert.ok(ctx.bridge.hellos.at(-1).minor >= 17, 'Gateway spricht mindestens 1.17');
  assert.ok(ctx.hello.features.includes('thread.v1'), 'thread.v1 im NetHello');

  const m = { $type: 'msg', id: 'txn-th', sentAt: Date.now(), text: 'Antwort im Thread', thread: ROOT, replyTo: PREV, replyFallback: true };
  ctx.a.send(ctx.B, { $type: 'net-send', chatId: ctx.chatId, txn: m.id, inner: payload.encodePayload(m) });
  await until(() => ctx.bridge.sent.some((s) => s.txn === 'txn-th'), 6000, 'net.send');
  const s = ctx.bridge.sent.find((x) => x.txn === 'txn-th');
  assert.deepEqual([s.inner.thread, s.inner.replyTo, s.inner.replyFallback], [ROOT, PREV, true]);
  // Echo an die eigenen Geräte: im Thread, wie es ins Netz ging.
  const echo = await ctx.a.waitFor((p) => p.$type === 'net-ev' && p.txn === 'txn-th', 6000, 'Echo');
  const back = payload.decodePayload(echo.payload.inner);
  assert.deepEqual([back.thread, back.replyTo, back.replyFallback], [ROOT, PREV, true]);

  // Aus dem Netz: echte Antwort und Rückfall-Antwort im Thread.
  const real = await message(ctx.a, incoming(ctx, { text: 'genau das', thread: ROOT, replyTo: PREV }));
  assert.deepEqual([real.thread, real.replyTo, real.replyFallback], [ROOT, PREV, false]);
  const fb = await message(ctx.a, incoming(ctx, { text: 'weiter', thread: ROOT, replyTo: PREV, replyFallback: true }));
  assert.deepEqual([fb.thread, fb.replyTo, fb.replyFallback], [ROOT, PREV, true]);
});

test('Bridge ohne thread.v1: aus der App nur die Rückfall-Antwort, aus dem Netz kein thread', async (t) => {
  const ctx = await setup(t, { feature: false });
  assert.ok(!ctx.hello.features.includes('thread.v1'));
  const m = { $type: 'msg', id: 'txn-old', sentAt: Date.now(), text: 'Antwort im Thread', thread: ROOT, replyTo: PREV, replyFallback: true };
  ctx.a.send(ctx.B, { $type: 'net-send', chatId: ctx.chatId, txn: m.id, inner: payload.encodePayload(m) });
  await until(() => ctx.bridge.sent.some((s) => s.txn === 'txn-old'), 6000, 'net.send');
  const s = ctx.bridge.sent.find((x) => x.txn === 'txn-old');
  assert.deepEqual([s.inner.thread, s.inner.replyTo, s.inner.replyFallback], [undefined, PREV, undefined]);
  // thread im Netz-Ereignis ist ohne thread.v1 nur ein Hinweis – die App sieht eine gewöhnliche Antwort.
  const got = await message(ctx.a, incoming(ctx, { text: 'aus dem Netz', thread: ROOT, replyTo: PREV }));
  assert.deepEqual([got.thread, got.replyTo, got.replyFallback], [null, PREV, false]);
});
