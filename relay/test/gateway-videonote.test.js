'use strict';

/**
 * Videonotizen in Netz-Chats (Bridge-Link 1.12, videonote.v1): NetContent.videoNote ⇄ FileOffer.videoNote am Video der
 * App – Übersetzung, Kodierung wie in der App und der Weg durch das Gateway mit simulierter Bridge (fake-bridge.js) und
 * simuliertem App-Gerät (sim-device.js, sim-files.js). Beim Senden geht das Vorschaubild des Angebots als media.thumb mit;
 * ohne das Feature der Bridge bleibt es ein normales Video.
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
const { SimFiles } = require('./sim-files');

const wait = (ms) => new Promise((r) => setTimeout(r, ms));
const jpeg = (n) => Buffer.concat([Buffer.from([0xff, 0xd8, 0xff, 0xe0]), crypto.randomBytes(n - 6), Buffer.from([0xff, 0xd9])]);

async function until(cond, timeoutMs = 5000, what = 'Bedingung') {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (await cond()) return;
    await wait(20);
  }
  throw new Error(`${what} nicht erfüllt`);
}

const offer = (extra = {}) => ({
  fileId: Buffer.alloc(16, 1), name: 'videonotiz.mp4', mime: 'video/mp4', size: 1000, chunkSize: 65536, key: Buffer.alloc(32, 2),
  hashes: Buffer.alloc(32, 3), thumbnail: null, width: 480, height: 480, durationMs: 4000, ...extra,
});

test('FileOffer.videoNote: kodiert wie in der App, fehlt bei false (ältere Versionen bleiben bytegleich)', () => {
  const plain = { $type: 'msg', id: 'm', sentAt: 1, file: offer() };
  const note = { ...plain, file: offer({ videoNote: true }) };
  assert.equal(payload.decodePayload(payload.encodePayload(note)).file.videoNote, true);
  assert.equal(payload.decodePayload(payload.encodePayload(plain)).file.videoNote, false);
  assert.ok(payload.encodePayload(plain).equals(payload.encodePayload({ ...plain, file: offer({ videoNote: false }) })), 'false wird nicht geschrieben');
});

test('Payload → NetContent: videoNote nur mit videonote.v1, nur an einem Video, nie im Album', () => {
  const p = { $type: 'msg', id: 'm', sentAt: 1, file: offer({ videoNote: true }) };
  const video = { uri: 'mxc://b/v1', kind: 'video', mime: 'video/mp4', size: 1000, w: 480, h: 480, durationMs: 4000, thumb: 'mxc://b/t1' };
  const c = translate.payloadToContent(p, video, { videoNote: true });
  assert.equal(c.videoNote, true);
  assert.equal(c.media.thumb, 'mxc://b/t1');
  assert.equal(translate.payloadToContent(p, video, {}).videoNote, undefined, 'Bridge ohne Feature: normales Video');
  assert.equal(translate.payloadToContent({ ...p, file: offer() }, video, { videoNote: true }).videoNote, undefined, 'gewöhnliches Video');
  assert.equal(translate.payloadToContent(p, { ...video, kind: 'file' }, { videoNote: true }).videoNote, undefined, 'als Datei gesendet');
  const inAlbum = translate.payloadToContent({ ...p, album: { id: 'a1', index: 0, count: 2 } }, video, { videoNote: true, album: true });
  assert.ok(inAlbum.album && inAlbum.videoNote === undefined, 'im Album keine Videonotiz');
});

test('NetContent → Payload: videoNote am Datei-Angebot eines Videos, sonst nicht', () => {
  const ev = { eventId: '$e:x', at: 5, chatId: '!c:x' };
  const inner = { type: 'msg', videoNote: true, media: { uri: 'mxc://b/d1', kind: 'video', mime: 'video/mp4', size: 10, w: 480, h: 480 } };
  const msg = translate.contentToPayload({ ...ev, inner }, { file: offer() }).inner;
  assert.equal(msg.file.videoNote, true);
  assert.equal(payload.decodePayload(payload.encodePayload(msg, payload.BYTE_STRINGS)).file.videoNote, true, 'so kommt es in der App an');
  assert.equal(translate.contentToPayload({ ...ev, inner: { ...inner, videoNote: undefined } }, { file: offer() }).inner.file.videoNote, undefined);
  // Ein Bild mit videoNote (fehlerhafte Bridge) bleibt ein Bild.
  const img = translate.contentToPayload({ ...ev, inner: { ...inner, media: { ...inner.media, kind: 'image' } } }, { image: jpeg(100) }).inner;
  assert.equal(img.file, undefined);
});

let seq = 0;

/** Gateway mit Bridge (mit bzw. ohne videonote.v1), Konto A gekoppelt, ein DM-Chat. */
async function setup(t, { feature = true } = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gw-vn-${process.pid}-${seq++}-`));
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const socketPath = path.join(dir, 'link.sock');
  const bridge = new FakeBridge({ socketPath });
  if (feature) bridge.features.push('videonote.v1');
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
  return { gw, bridge, B, a, chatId, ghostId, hello, files: new SimFiles(a) };
}

test('Durch das Gateway: Videonotiz aus der App mit Vorschaubild an die Bridge, aus WhatsApp als Videonotiz an die App', async (t) => {
  const ctx = await setup(t);
  assert.ok(ctx.bridge.hellos.at(-1).features.includes('videonote.v1'), 'Gateway nennt videonote.v1');
  assert.ok(ctx.hello.features.includes('videonote.v1'), 'videonote.v1 im NetHello');

  // 1) Aus der App: Video als Angebot mit JPEG-Vorschau.
  const video = crypto.randomBytes(300 * 1024);
  const thumb = jpeg(4000);
  const o = ctx.files.offer(video, 'videonotiz.mp4', 'video/mp4', { width: 480, height: 480, durationMs: 5200, thumbnail: thumb, videoNote: true });
  const m = { $type: 'msg', id: 'txn-vn', sentAt: Date.now(), file: o, replyTo: '$x:bridge.meshup.invalid' };
  ctx.a.send(ctx.B, { $type: 'net-send', chatId: ctx.chatId, txn: m.id, inner: payload.encodePayload(m) });
  await until(() => ctx.bridge.sent.some((s) => s.txn === 'txn-vn'), 10000, 'net.send Videonotiz');
  const s = ctx.bridge.sent.find((x) => x.txn === 'txn-vn');
  assert.equal(s.inner.videoNote, true);
  assert.deepEqual([s.inner.media.kind, s.inner.media.mime, s.inner.media.w, s.inner.media.h, s.inner.media.durationMs, s.inner.replyTo], ['video', 'video/mp4', 480, 480, 5200, '$x:bridge.meshup.invalid']);
  assert.ok(ctx.bridge.uploaded.find((u) => u.uri === s.inner.media.uri).bytes.equals(video), 'Video hochgeladen');
  const up = ctx.bridge.uploaded.find((u) => u.uri === s.inner.media.thumb);
  assert.ok(up && up.bytes.equals(thumb) && up.mime === 'image/jpeg', 'Vorschaubild als media.thumb hochgeladen');

  // 2) Aus WhatsApp: eine Videonotiz kommt als Angebot mit videoNote an.
  const eventId = `$${crypto.randomBytes(12).toString('base64url')}:${SERVER}`;
  const uri = ctx.bridge.addMedia(crypto.randomBytes(2 * 1024 * 1024), 'video/mp4', { uri: 'mxc://bridge.meshup.invalid/dvn1' });
  ctx.bridge.emitDurable('net.event', { network: 'whatsapp', chatId: ctx.chatId, eventId, sender: ctx.ghostId, at: Date.now(),
    inner: { type: 'msg', videoNote: true, media: { uri, kind: 'video', mime: 'video/mp4', size: 2 * 1024 * 1024, w: 480, h: 480, durationMs: 31000 } } });
  const got = await ctx.a.waitFor((p) => p.$type === 'net-ev' && p.eventId === eventId, 6000, 'Videonotiz aus WhatsApp');
  const msg = payload.decodePayload(got.payload.inner);
  assert.equal(msg.file?.videoNote, true);
  assert.equal(msg.file.durationMs, 31000);
});

test('Bridge ohne videonote.v1: Videonotiz geht als normales Video, ohne Vorschaubild-Upload', async (t) => {
  const ctx = await setup(t, { feature: false });
  const video = crypto.randomBytes(100 * 1024);
  const o = ctx.files.offer(video, 'videonotiz.mp4', 'video/mp4', { width: 480, height: 480, durationMs: 3000, thumbnail: jpeg(2000), videoNote: true });
  ctx.a.send(ctx.B, { $type: 'net-send', chatId: ctx.chatId, txn: 'txn-old', inner: payload.encodePayload({ $type: 'msg', id: 'txn-old', sentAt: Date.now(), file: o }) });
  await until(() => ctx.bridge.sent.some((s) => s.txn === 'txn-old'), 10000, 'net.send');
  const s = ctx.bridge.sent.find((x) => x.txn === 'txn-old');
  assert.equal(s.inner.videoNote, undefined);
  assert.equal(s.inner.media.kind, 'video');
  assert.equal(s.inner.media.thumb, undefined);
  assert.equal(ctx.bridge.uploaded.length, 1, 'nur das Video');
});
