'use strict';

/**
 * Neues Medium per Bearbeitung (Bridge-Link 1.22, editmedia.v1): WhatsApp reicht die HD-Fassung eines Fotos bzw. Videos als
 * Bearbeitung nach – danach gilt nur noch die neue Medien-URI. Das Gateway bereitet das neue Medium wie an einer Nachricht vor
 * und schickt Payload.Edit mit image bzw. file und hideEdited. Dazu der Wettlauf beim Inline-Abruf: Die Bridge kennt eine
 * frische Nachricht kurz noch nicht (no_such_event) – das Gateway versucht es erneut, statt gleich ein Datei-Angebot zu machen.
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
const jpeg = (n) => Buffer.concat([Buffer.from([0xff, 0xd8, 0xff, 0xe0]), crypto.randomBytes(n - 6), Buffer.from([0xff, 0xd9])]);
const evId = () => `$${crypto.randomBytes(12).toString('base64url')}:${SERVER}`;

async function until(cond, timeoutMs = 5000, what = 'Bedingung') {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (await cond()) return;
    await wait(20);
  }
  throw new Error(`${what} nicht erfüllt`);
}

const offer = (extra = {}) => ({
  fileId: Buffer.alloc(16, 1), name: 'image.jpg', mime: 'image/jpeg', size: 1843276, chunkSize: 65536, key: Buffer.alloc(32, 2),
  hashes: Buffer.alloc(0), thumbnail: null, width: 4000, height: 3000, durationMs: 0, ...extra,
});

test('Payload.Edit: image, file und hideEdited kodiert wie in der App; eine Bearbeitung ohne bleibt bytegleich', () => {
  const plain = { $type: 'edit', id: '$m', text: 'neu', editedAt: 5 };
  const old = Buffer.from(payload.encodePayload(plain));
  assert.ok(old.equals(payload.encodePayload({ ...plain, image: null, imageWidth: 0, imageHeight: 0, file: null, hideEdited: false })), 'Standardwerte werden nicht geschrieben');
  const img = payload.decodePayload(payload.encodePayload({ ...plain, image: jpeg(500), imageWidth: 1600, imageHeight: 1200, hideEdited: true }, payload.BYTE_STRINGS));
  assert.deepEqual([img.image.length, img.imageWidth, img.imageHeight, img.hideEdited, img.file], [500, 1600, 1200, true, null]);
  const file = payload.decodePayload(payload.encodePayload({ ...plain, text: '', file: offer() }, payload.BYTE_STRINGS));
  assert.deepEqual([file.file.size, file.file.width, file.hideEdited, file.image], [1843276, 4000, false, null]);
  const back = payload.decodePayload(old);
  assert.deepEqual([back.image, back.file, back.hideEdited], [null, null, false]);
});

test('NetContent edit → Payload.Edit: Medium aus den vorbereiteten Feldern, hideEdited; Sticker und Sprachnachricht nicht', () => {
  const ev = { eventId: '$hd:x', at: 7, chatId: '!c:x' };
  const media = { uri: 'mxc://b/hd', kind: 'image', mime: 'image/jpeg', size: 400000, w: 1600, h: 1200 };
  const inner = { type: 'edit', id: '$m', text: '👌', editedAt: 6, hideEdited: true, media };
  const image = jpeg(400);
  let e = translate.contentToPayload({ ...ev, inner }, { image, imageWidth: 1600, imageHeight: 1200 }).inner;
  assert.deepEqual([e.$type, e.id, e.text, e.editedAt, e.image, e.imageWidth, e.imageHeight, e.hideEdited, e.file], ['edit', '$m', '👌', 6, image, 1600, 1200, true, undefined]);
  e = translate.contentToPayload({ ...ev, inner: { ...inner, media: { ...media, kind: 'video', mime: 'video/mp4', gif: true } } }, { file: offer({ mime: 'video/mp4' }) }).inner;
  assert.equal(e.file.gif, true);
  assert.equal(e.image, undefined);
  // Nicht vorbereitet (Abruf gescheitert bzw. Bridge ohne editmedia.v1): eine Bearbeitung des Texts.
  e = translate.contentToPayload({ ...ev, inner }, null).inner;
  assert.deepEqual([e.text, e.image, e.file, e.hideEdited], ['👌', undefined, undefined, true]);
  assert.equal(translate.contentToPayload({ ...ev, inner: { ...inner, sticker: true } }, { image }).inner.image, undefined, 'Sticker');
  assert.equal(translate.contentToPayload({ ...ev, inner }, { file: offer(), audio: Buffer.alloc(3) }).inner.file, undefined, 'Sprachnachricht');
  e = translate.contentToPayload({ ...ev, inner: { type: 'edit', id: '$m', text: 'x' } }, null).inner;
  assert.equal(e.hideEdited, undefined, 'gewöhnliche Bearbeitung');
});

let seq = 0;

/** Gateway mit Bridge (mit bzw. ohne editmedia.v1), Konto A gekoppelt, ein DM-Chat. */
async function setup(t, { feature = true, inlineRetryMs } = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gw-em-${process.pid}-${seq++}-`));
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const socketPath = path.join(dir, 'link.sock');
  const bridge = new FakeBridge({ socketPath });
  if (feature) bridge.features.push('editmedia.v1');
  await bridge.listen();
  const gw = new Gateway({ dataDir: path.join(dir, 'gw'), nodes: [`127.0.0.1:${port}`], bridgeSocket: socketPath, name: 'Test-Bridge', compat: false, wakeInsecure: true, log: () => {}, inlineRetryMs });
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

/** Ereignis aus dem Netz an die App; liefert die entschlüsselte Payload. */
async function netEvent(ctx, inner, what) {
  const eventId = evId();
  ctx.bridge.emitDurable('net.event', { network: 'whatsapp', chatId: ctx.chatId, eventId, sender: ctx.ghostId, at: Date.now(), inner });
  const got = await ctx.a.waitFor((p) => p.$type === 'net-ev' && p.eventId === eventId, 8000, what);
  return { eventId, p: payload.decodePayload(got.payload.inner) };
}

test('Durch das Gateway: WhatsApp-Foto, dann die HD-Fassung als Bearbeitung – klein in der Nachricht, groß als Angebot', async (t) => {
  const ctx = await setup(t);
  assert.ok(ctx.bridge.hellos.at(-1).features.includes('editmedia.v1'), 'Gateway nennt editmedia.v1');
  const sd = jpeg(58417);
  const sdUri = ctx.bridge.addMedia(sd, 'image/jpeg', { uri: 'mxc://bridge.meshup.invalid/d_sd' });
  const { eventId: photo, p: msg } = await netEvent(ctx, { type: 'msg', text: '👌👌👌', media: { uri: sdUri, kind: 'image', mime: 'image/jpeg', name: 'image.jpg', size: sd.length, w: 1600, h: 1200 } }, 'Foto');
  assert.ok(msg.image?.equals(sd), 'normale Fassung in der Nachricht');

  // HD-Fassung bis 600 KiB: in der Bearbeitung.
  const hd = jpeg(400 * 1024);
  const hdUri = ctx.bridge.addMedia(hd, 'image/jpeg', { uri: 'mxc://bridge.meshup.invalid/d_hd' });
  let { p: edit } = await netEvent(ctx, { type: 'edit', id: photo, text: '👌👌👌', editedAt: Date.now(), hideEdited: true,
    media: { uri: hdUri, kind: 'image', mime: 'image/jpeg', name: 'image.jpg', size: hd.length, w: 4000, h: 3000 } }, 'HD-Fassung');
  assert.equal(edit.$type, 'edit');
  assert.deepEqual([edit.id, edit.text, edit.hideEdited, edit.imageWidth, edit.imageHeight, edit.file], [photo, '👌👌👌', true, 4000, 3000, null]);
  assert.ok(edit.image?.equals(hd), 'HD-Fassung in der Bearbeitung');

  // Größer: Datei-Angebot auf Abruf – geladen wird die neue URI.
  const big = jpeg(1843276);
  const bigUri = ctx.bridge.addMedia(big, 'image/jpeg', { uri: 'mxc://bridge.meshup.invalid/d_hd2' });
  ({ p: edit } = await netEvent(ctx, { type: 'edit', id: photo, text: '', editedAt: Date.now(), hideEdited: true,
    media: { uri: bigUri, kind: 'image', mime: 'image/jpeg', name: 'image.jpg', size: big.length, w: 4000, h: 3000 } }, 'große HD-Fassung'));
  assert.equal(edit.image, null);
  assert.deepEqual([edit.file?.size, edit.file?.width, edit.file?.mime, edit.hideEdited], [big.length, 4000, 'image/jpeg', true]);
  const entry = ctx.gw.media.entry(Buffer.from(edit.file.fileId).toString('hex'));
  assert.deepEqual([entry.uri, entry.eventId], [bigUri, photo], 'das Angebot holt die neue URI und gehört zur Nachricht');
});

test('Bridge ohne editmedia.v1: Bearbeitung mit Medium bleibt eine Bearbeitung des Texts (vor 1.22 trug jede die URI)', async (t) => {
  const ctx = await setup(t, { feature: false });
  const hd = jpeg(100 * 1024);
  const uri = ctx.bridge.addMedia(hd, 'image/jpeg', { uri: 'mxc://bridge.meshup.invalid/d_old' });
  const before = ctx.bridge.mediaGets.length;
  const { p: edit } = await netEvent(ctx, { type: 'edit', id: '$m:x', text: 'Unterschrift', editedAt: Date.now(),
    media: { uri, kind: 'image', mime: 'image/jpeg', size: hd.length, w: 800, h: 600 } }, 'Bearbeitung');
  assert.deepEqual([edit.text, edit.image, edit.file, edit.hideEdited], ['Unterschrift', null, null, false]);
  assert.equal(ctx.bridge.mediaGets.length, before, 'nichts geholt');
});

test('Inline-Abruf: Kennt die Bridge die frische Nachricht noch nicht, versucht es das Gateway erneut', async (t) => {
  const ctx = await setup(t, { inlineRetryMs: [150, 300] });
  const sd = jpeg(60 * 1024);
  const uri = 'mxc://bridge.meshup.invalid/d_late';
  // Wie bridgev2: Das Ereignis kommt, bevor die Nachricht gespeichert ist – das Medium gibt es erst kurz danach.
  setTimeout(() => ctx.bridge.addMedia(sd, 'image/jpeg', { uri }), 100);
  const { p: msg } = await netEvent(ctx, { type: 'msg', media: { uri, kind: 'image', mime: 'image/jpeg', size: sd.length, w: 800, h: 600 } }, 'Foto');
  assert.ok(msg.image?.equals(sd), 'doch in der Nachricht, kein Datei-Angebot');
  assert.equal(msg.file, null);
  assert.ok(ctx.bridge.mediaGets.filter((g) => g.uri === uri).length >= 2, 'erneut abgerufen');

  // Bleibt es unbekannt: nach den Versuchen ein Datei-Angebot wie bisher.
  const gone = 'mxc://bridge.meshup.invalid/d_gone';
  const { p: late } = await netEvent(ctx, { type: 'msg', media: { uri: gone, kind: 'image', mime: 'image/jpeg', size: 70000, w: 800, h: 600 } }, 'Foto ohne Medium');
  assert.equal(late.image, null);
  assert.equal(late.file?.size, 70000);
  assert.equal(ctx.bridge.mediaGets.filter((g) => g.uri === gone).length, 3, 'drei Versuche');
});
