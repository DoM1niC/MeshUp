'use strict';

/**
 * Sticker in Netz-Chats (Bridge-Link 1.1 NetContent.sticker, seit 1.16 sticker.v1 mit stickerMeta und Lottie) ⇄
 * Payload.Message.sticker (StickerInfo) – Kodierung wie in der App, Übersetzung (tolerant gegenüber abweichenden Feldern)
 * und der Weg durch das Gateway mit simulierter Bridge (fake-bridge.js) und simulierten App-Geräten (sim-device.js):
 *
 *  - aus dem Netz: WebP inline mit id (SHA-256) und am WebP erkannter Animation, PNG/APNG und GIF (Discord) ebenso, Lottie
 *    (ohne size, wie die Bridge es schickt) als Datei-Angebot „sticker.json“ mit Standbild, wenn vorhanden, und Text
 *    „Sticker“, alte Lottie-Formate als Beschreibung, im Verlauf als Angebot mit sticker; label in beide Richtungen;
 *  - aus MeshUp: sticker: true und media.kind „sticker“ (512 × 512) ohne Text, stickerMeta nur mit sticker.v1, Lottie
 *    abgelehnt; das Echo trägt den Sticker, wie das Gerät ihn schickte; caps.stickerSend kommt unverändert bei der App an.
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
const cbor = require('../src/mesh/cbor');
const { FakeBridge, SERVER } = require('./fake-bridge');
const { SimDevice, signedList, APP_FEATURES, NETWORKS } = require('./sim-device');
const { SimFiles } = require('./sim-files');

const wait = (ms) => new Promise((r) => setTimeout(r, ms));
const sha256 = (b) => crypto.createHash('sha256').update(b).digest('hex');

async function until(cond, timeoutMs = 5000, what = 'Bedingung') {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (await cond()) return;
    await wait(20);
  }
  throw new Error(`${what} nicht erfüllt`);
}

/** RIFF-Hülle eines WebP mit den Chunks danach. */
function riff(body) {
  const head = Buffer.alloc(12);
  head.write('RIFF', 0, 'latin1');
  head.writeUInt32LE(body.length + 4, 4);
  head.write('WEBP', 8, 'latin1');
  return Buffer.concat([head, body]);
}

/** Statisches WebP (VP8, Inhalt zufällig – die App prüft das Bild, das Gateway nur die Kennung). */
const webp = (n = 20000) => riff(Buffer.concat([Buffer.from('VP8 ', 'latin1'), crypto.randomBytes(n)]));

/** Animiertes WebP: VP8X mit Animations-Bit (0x02) und Alpha (0x10), danach ANIM/ANMF. */
function animatedWebp(n = 40000) {
  const vp8x = Buffer.alloc(18);
  vp8x.write('VP8X', 0, 'latin1');
  vp8x.writeUInt32LE(10, 4);
  vp8x[8] = 0x12;
  vp8x.writeUIntLE(511, 12, 3);
  vp8x.writeUIntLE(511, 15, 3);
  return riff(Buffer.concat([vp8x, Buffer.from('ANIM', 'latin1'), crypto.randomBytes(n)]));
}

const lottieJson = (n = 30000) => Buffer.from(JSON.stringify({ v: '5.5.2', fr: 60, ip: 0, op: 180, w: 512, h: 512, layers: [], pad: 'x'.repeat(n) }));
const png = (n = 2000) => Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), crypto.randomBytes(n)]);

/** PNG-Chunk (Länge, Typ, Daten, CRC – die CRC prüft hier niemand). */
function chunk(type, data) {
  const len = Buffer.alloc(4);
  len.writeUInt32BE(data.length);
  return Buffer.concat([len, Buffer.from(type, 'latin1'), data, Buffer.alloc(4)]);
}

/** PNG bzw. APNG (acTL vor dem ersten IDAT). */
const pngFile = (animated, n = 5000) =>
  Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), chunk('IHDR', Buffer.alloc(13)), ...(animated ? [chunk('acTL', Buffer.alloc(8))] : []), chunk('IDAT', crypto.randomBytes(n)), chunk('IEND', Buffer.alloc(0))]);

/** GIF, animiert mit Schleifen-Angabe (NETSCAPE2.0). */
const gifFile = (animated, n = 5000) => Buffer.concat([Buffer.from('GIF89a', 'latin1'), Buffer.alloc(7), ...(animated ? [Buffer.from('!\xff\x0bNETSCAPE2.0', 'latin1')] : []), crypto.randomBytes(n)]);

// ---------------------------------------------------------------- Kodierung und Übersetzung

test('StickerInfo: Felder in der Reihenfolge der App, Standardwerte fehlen, sticker als letztes Feld der Nachricht', () => {
  const full = { id: 'ab'.repeat(32), emoji: '😀', animated: true, lottie: true, packId: 'p1', packName: 'Katzen', publisher: 'Anna', label: 'Winkende Katze' };
  const m = { $type: 'msg', id: 'm1', sentAt: 5, text: null, sharedStory: 's', sticker: full };
  const back = payload.decodePayload(payload.encodePayload(m));
  assert.deepEqual(back.sticker, full);
  // Reihenfolge der Schlüssel im CBOR (kotlinx schreibt in Deklarationsreihenfolge).
  const raw = cbor.decode(payload.encodePayload(m));
  assert.deepEqual(Object.keys(raw[1]).slice(-2), ['sharedStory', 'sticker']);
  assert.deepEqual(Object.keys(raw[1].sticker), ['id', 'emoji', 'animated', 'lottie', 'packId', 'packName', 'publisher', 'label']);
  // Byte für Byte wie kotlinx: msg {id, sentAt, sticker: StickerInfo(emoji = "😀", animated = true)}.
  const small = payload.encodePayload({ $type: 'msg', id: 'm', sentAt: 1, sticker: { emoji: '😀', animated: true } });
  const expected = '9f636d7367bf626964616d6673656e7441740167737469636b6572bf65656d6f6a6964f09f988068616e696d61746564f5ffffff';
  assert.equal(small.toString('hex'), expected);
  // StickerInfo() ganz ohne Angaben ist trotzdem ein Sticker (leere Map), fehlende Felder bekommen ihren Standard.
  const empty = payload.decodePayload(payload.encodePayload({ $type: 'msg', id: 'm', sentAt: 1, sticker: {} }));
  assert.deepEqual(empty.sticker, { id: null, emoji: null, animated: false, lottie: false, packId: null, packName: null, publisher: null, label: null });
  // Ohne Sticker bleibt die Nachricht bytegleich; als Byte-String (Netz-Ereignisse) ebenso lesbar.
  const plain = { $type: 'msg', id: 'm', sentAt: 1, image: webp(100) };
  assert.ok(payload.encodePayload(plain).equals(payload.encodePayload({ ...plain, sticker: null })));
  assert.equal(payload.decodePayload(payload.encodePayload(plain)).sticker, null);
  assert.deepEqual(payload.decodePayload(payload.encodePayload({ ...plain, sticker: full }, payload.BYTE_STRINGS)).sticker, full);
});

test('NetContent → StickerInfo: tolerant gegenüber sticker als Objekt, emojis als Liste, pack, Zahlen-IDs, fehlendem stickerMeta', () => {
  const media = { uri: 'mxc://b/s', kind: 'sticker', mime: 'image/webp', w: 512, h: 512 };
  // sticker.v1 wie gedacht.
  assert.deepEqual(translate.stickerInfo({ type: 'msg', sticker: true, media, stickerMeta: { emoji: '😺', label: ' Katze  winkt ', packId: 'p', packName: 'Katzen', publisher: 'Bea', animated: true } }), {
    emoji: '😺', animated: true, packId: 'p', packName: 'Katzen', publisher: 'Bea', label: 'Katze winkt',
  });
  // sticker als Objekt mit den Angaben, emojis als Liste, Paket als pack {id (Zahl), name}.
  assert.deepEqual(translate.stickerInfo({ type: 'msg', sticker: { emojis: ['👍', '🎉'], pack: { id: 1234567890123, name: '  Party  ' } }, media }), {
    emoji: '👍🎉', packId: '1234567890123', packName: 'Party',
  });
  // Ohne stickerMeta (Bridge-Link 1.1), media.kind „sticker“ ohne sticker-Kennzeichen; Emoji als Text (Telegram).
  assert.deepEqual(translate.stickerInfo({ type: 'msg', media }), {});
  assert.deepEqual(translate.stickerInfo({ type: 'msg', sticker: true, text: '🐱', media: { ...media, kind: 'image' } }), { emoji: '🐱' });
  assert.deepEqual(translate.stickerInfo({ type: 'msg', sticker: true, text: 'Katze', media }), {}, 'Text ist kein Emoji');
  // Lottie: am MIME erkannt, auch mit stickerMeta.lottie und JSON-MIME.
  assert.deepEqual(translate.stickerInfo({ type: 'msg', media: { uri: 'mxc://b/l', kind: 'file', mime: 'application/x-lottie+json' } }), { animated: true, lottie: true });
  assert.equal(translate.stickerInfo({ type: 'msg', sticker: true, stickerMeta: { lottie: true }, media: { ...media, mime: 'application/json' } }).lottie, true);
  // Discord: PNG/APNG und GIF sind Sticker (animated aus stickerMeta).
  for (const mime of ['image/png', 'image/apng', 'image/gif']) assert.deepEqual(translate.stickerInfo({ type: 'msg', sticker: true, stickerMeta: { animated: true, label: 'Wumpus' }, media: { ...media, mime } }), { animated: true, label: 'Wumpus' }, mime);
  // Kein Sticker in MeshUp: WebM-Video, alte Lottie-Formate; ein gewöhnliches Bild.
  for (const mime of ['video/webm', 'video/lottie+json', 'application/was']) assert.equal(translate.stickerInfo({ type: 'msg', sticker: true, media: { ...media, mime } }), null, mime);
  assert.equal(translate.stickerInfo({ type: 'msg', media: { ...media, kind: 'image' } }), null);
  // Alte animierte Formate bleiben eine Beschreibung; gzip nur an Stickern.
  assert.ok(translate.legacyAnimatedSticker({ mime: 'video/lottie+json' }));
  assert.ok(translate.legacyAnimatedSticker({ mime: 'application/gzip' }, true));
  assert.ok(!translate.legacyAnimatedSticker({ mime: 'application/gzip' }, false));
  // Animation am WebP erkannt, id = SHA-256.
  const anim = animatedWebp(100);
  assert.ok(translate.webpAnimated(anim));
  assert.ok(!translate.webpAnimated(webp(100)));
  assert.ok(!translate.webpAnimated(png(100)));
  assert.deepEqual(translate.stickerWithBytes({ emoji: '😀' }, anim), { emoji: '😀', id: sha256(anim), animated: true });
  // APNG (acTL) und GIF mit Schleife sind animiert, PNG und GIF ohne nicht.
  assert.ok(translate.imageAnimated(pngFile(true)));
  assert.ok(!translate.imageAnimated(pngFile(false)));
  assert.ok(translate.imageAnimated(gifFile(true)));
  assert.ok(!translate.imageAnimated(gifFile(false)));
  assert.equal(translate.stickerWithBytes({}, pngFile(true)).animated, true);
});

test('NetContent → Payload: Sticker ohne Text, Lottie mit „Sticker“, Beschreibung „😀 Sticker“ (auch Kompatibilitätsmodus)', () => {
  const ev = { eventId: '$e:x', at: 5, chatId: '!c:x' };
  const bytes = webp(300);
  const inner = { type: 'msg', sticker: true, text: '😀', replyTo: '$r:x', media: { uri: 'mxc://b/s', kind: 'sticker', mime: 'image/webp', w: 512, h: 512 }, stickerMeta: { emoji: '😀' } };
  const msg = translate.contentToPayload({ ...ev, inner }, { image: bytes, imageWidth: 512, imageHeight: 512 }).inner;
  assert.deepEqual([msg.text, msg.replyTo, msg.sticker], [null, '$r:x', { emoji: '😀' }]);
  assert.deepEqual(payload.decodePayload(payload.encodePayload(msg, payload.BYTE_STRINGS)).sticker.emoji, '😀', 'so kommt es in der App an');
  // Lottie als Datei-Angebot: Text „Sticker“ für ältere Apps.
  const lottie = { type: 'msg', sticker: true, media: { uri: 'mxc://b/l', kind: 'sticker', mime: 'application/x-lottie+json', size: 100 } };
  const offer = { fileId: Buffer.alloc(16, 1), name: 'sticker.json', mime: 'application/x-lottie+json', size: 100, chunkSize: 262144, key: Buffer.alloc(32, 2), hashes: Buffer.alloc(0) };
  const l = translate.contentToPayload({ ...ev, inner: lottie }, { file: offer }).inner;
  assert.deepEqual([l.text, l.sticker], ['Sticker', { animated: true, lottie: true }]);
  // Ohne Medium (Beschreibung): „😀 Sticker“ – das Emoji als Text wird nicht wiederholt; Text daneben bleibt.
  assert.equal(translate.contentToPayload({ ...ev, inner }).inner.text, '😀 Sticker');
  assert.equal(translate.contentToPayload({ ...ev, inner }).inner.sticker, undefined);
  assert.equal(translate.messageText({ ...inner, stickerMeta: undefined, text: 'Hallo' }), 'Sticker – Hallo');
  assert.equal(translate.describeContent({ type: 'msg', sticker: { emojis: ['🐱'] }, media: { kind: 'image', mime: 'image/webp' } }), '🐱 Sticker');
  assert.equal(translate.describeContent({ type: 'msg', media: { kind: 'sticker', mime: 'video/lottie+json' } }), 'Sticker');
  assert.equal(translate.describeMedia({ kind: 'file', mime: 'application/x-lottie+json' }), 'Sticker');
});

test('Payload → NetContent: WebP-Sticker als sticker mit media.kind „sticker“, ohne Text, stickerMeta nur mit sticker.v1', () => {
  const p = { $type: 'msg', id: 'm', sentAt: 1, text: 'überflüssig', replyTo: '$r:x', image: webp(100), imageWidth: 0, sticker: { id: 'ab'.repeat(32), emoji: '😀', packId: 'p1', packName: 'Meins', publisher: 'Ich', animated: false, label: 'Lachendes Gesicht' } };
  const uploaded = { uri: 'mxc://b/u', kind: 'image', mime: 'image/webp', name: 'sticker.webp', size: 112 };
  const c = translate.payloadToContent(p, uploaded, {});
  assert.deepEqual(c, { type: 'msg', sticker: true, replyTo: '$r:x', media: { uri: 'mxc://b/u', kind: 'sticker', mime: 'image/webp', name: 'sticker.webp', size: 112, w: 512, h: 512 } });
  const v1 = translate.payloadToContent(p, uploaded, { sticker: true });
  assert.deepEqual(v1.stickerMeta, { emoji: '😀', label: 'Lachendes Gesicht', packId: 'p1', packName: 'Meins', publisher: 'Ich' });
  assert.equal(translate.payloadToContent({ ...p, sticker: { animated: true } }, uploaded, { sticker: true }).stickerMeta.animated, true);
  assert.equal(translate.payloadToContent({ ...p, sticker: {} }, uploaded, { sticker: true }).stickerMeta, undefined, 'nichts anzugeben');
  // Kein WebP: als Foto mit Bildunterschrift.
  const photo = translate.payloadToContent({ ...p, image: png(10) }, { ...uploaded, mime: 'image/png' }, { sticker: true });
  assert.deepEqual([photo.sticker, photo.media.kind, photo.text], [undefined, 'image', 'überflüssig']);
  // Lottie (weitergeleitet aus einem Netz) nimmt keine Bridge.
  assert.throws(() => translate.payloadToContent({ $type: 'msg', id: 'm', sentAt: 1, sticker: { lottie: true }, file: {} }, null, {}), (e) => e.code === 'unsupported');
});

// ---------------------------------------------------------------- durch das Gateway

let seq = 0;

/** Gateway mit Bridge (mit bzw. ohne sticker.v1), Konto A (Hauptgerät) und Zweitgerät D1, gekoppelt, ein DM-Chat. */
async function setup(t, { feature = true } = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gw-st-${process.pid}-${seq++}-`));
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const socketPath = path.join(dir, 'link.sock');
  const bridge = new FakeBridge({ socketPath });
  if (feature) bridge.features.push('sticker.v1');
  bridge.caps = { ffmpeg: false, stickerSend: true };
  await bridge.listen();
  const gw = new Gateway({ dataDir: path.join(dir, 'gw'), nodes: [`127.0.0.1:${port}`], bridgeSocket: socketPath, name: 'Test-Bridge', compat: false, wakeInsecure: true, log: () => {} });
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
  const hello = (await a.waitFor((p) => p.$type === 'net-hello')).payload;
  a.send(B, { $type: 'devices', body: v1.body, sig: v1.sig });
  await until(() => gw.owner.listVersion === 1, 3000, 'Liste');
  await online(d1);
  const { chatId, ghostId } = bridge.setupDm();
  await until(() => gw.state.data.chats[chatId], 3000, 'Chat im Spiegel');
  t.after(async () => {
    a.close();
    d1.close();
    await gw.stop();
    bridge.close();
    relay.close();
    fs.rmSync(dir, { recursive: true, force: true });
  });
  return { gw, bridge, B, a, d1, chatId, ghostId, hello, filesA: new SimFiles(a), filesD1: new SimFiles(d1) };
}

/** Eingehende Nachricht von der Bridge (inner: NetContent ohne type); liefert die Ereignis-ID. */
function incoming(ctx, inner) {
  const eventId = `$${crypto.randomBytes(12).toString('base64url')}:${SERVER}`;
  ctx.bridge.emitDurable('net.event', { network: 'whatsapp', chatId: ctx.chatId, eventId, sender: ctx.ghostId, at: Date.now(), inner: { type: 'msg', ...inner } });
  return eventId;
}

async function message(device, eventId) {
  const got = await device.waitFor((p) => p.$type === 'net-ev' && p.eventId === eventId, 6000, `Ereignis ${eventId.slice(0, 8)}`);
  return payload.decodePayload(got.payload.inner);
}

test('Aus dem Netz: WebP inline mit id und Animation, Lottie als Angebot mit Standbild, alte Formate als Beschreibung', async (t) => {
  const ctx = await setup(t);
  assert.ok(ctx.bridge.hellos.at(-1).features.includes('sticker.v1'), 'Gateway nennt sticker.v1');
  assert.ok(ctx.bridge.hellos.at(-1).minor >= 16, 'Gateway spricht mindestens 1.16');
  assert.ok(ctx.hello.features.includes('sticker.v1'), 'sticker.v1 im NetHello');

  // 1) Statisches WebP mit stickerMeta: inline, id = SHA-256, ohne Text (auch wenn die Bridge das Emoji als Text schickt).
  // w/h ist bei WhatsApp die Anzeigegröße (190) – das Gateway reicht sie durch, wie sie ist.
  const still = webp(30000);
  const e1 = incoming(ctx, {
    sticker: true, text: '😀',
    media: { uri: ctx.bridge.addMedia(still, 'image/webp'), kind: 'sticker', mime: 'image/webp', size: still.length, w: 190, h: 190 },
    stickerMeta: { emoji: '😀', label: 'Lachendes Gesicht', packId: 'pack-1', packName: 'Smileys', publisher: 'WhatsApp' },
  });
  const m1 = await message(ctx.a, e1);
  assert.ok(m1.image.equals(still));
  assert.deepEqual([m1.imageWidth, m1.imageHeight, m1.text, m1.file], [190, 190, null, null]);
  assert.deepEqual(m1.sticker, { id: sha256(still), emoji: '😀', animated: false, lottie: false, packId: 'pack-1', packName: 'Smileys', publisher: 'WhatsApp', label: 'Lachendes Gesicht' });
  assert.equal((await message(ctx.d1, e1)).sticker.id, sha256(still), 'auch das Zweitgerät');

  // 2) Animiertes WebP ohne stickerMeta (Bridge-Link 1.1): animated am VP8X erkannt.
  const anim = animatedWebp(200 * 1024);
  const e2 = incoming(ctx, { sticker: true, media: { uri: ctx.bridge.addMedia(anim, 'image/webp'), kind: 'sticker', mime: 'image/webp', size: anim.length, w: 512, h: 512 } });
  const m2 = await message(ctx.a, e2);
  assert.ok(m2.image.equals(anim));
  assert.deepEqual([m2.sticker.id, m2.sticker.animated, m2.sticker.lottie, m2.text], [sha256(anim), true, false, null]);

  // 3) Lottie (sticker.v1): Datei-Angebot „sticker.json“ mit Standbild als Vorschau, Text „Sticker“, nichts vorab geholt.
  const json = lottieJson(80000);
  const thumb = webp(3000);
  const thumbUri = ctx.bridge.addMedia(thumb, 'image/webp');
  const lottieUri = ctx.bridge.addMedia(json, 'application/x-lottie+json');
  const e3 = incoming(ctx, {
    sticker: { emojis: ['🐱'] },
    media: { uri: lottieUri, kind: 'sticker', mime: 'application/x-lottie+json', size: json.length, w: 512, h: 512, thumb: thumbUri },
    stickerMeta: { lottie: true, animated: true, packName: 'Katzen' },
  });
  const m3 = await message(ctx.a, e3);
  assert.equal(m3.image, null);
  assert.deepEqual([m3.file.name, m3.file.mime, m3.file.size, m3.file.width, m3.text], ['sticker.json', 'application/x-lottie+json', json.length, 512, 'Sticker']);
  assert.ok(m3.file.thumbnail.equals(thumb), 'Standbild als Vorschau');
  assert.deepEqual(m3.sticker, { id: null, emoji: '🐱', animated: true, lottie: true, packId: null, packName: 'Katzen', publisher: null, label: null });
  assert.ok(!ctx.bridge.mediaGets.some((g) => g.uri === lottieUri), 'erst auf Abruf geholt');
  assert.ok((await ctx.filesA.download(m3.file)).equals(json), 'Lottie-JSON ladbar');

  // 4) Lottie über 2 MiB: Beschreibung.
  const big = incoming(ctx, { sticker: true, stickerMeta: { emoji: '🦖', lottie: true }, media: { uri: ctx.bridge.addMedia(Buffer.alloc(10), 'application/x-lottie+json'), kind: 'sticker', mime: 'application/x-lottie+json', size: 3 * 1024 * 1024 } });
  const m4 = await message(ctx.a, big);
  assert.deepEqual([m4.text, m4.file, m4.sticker], ['🦖 Sticker', null, null]);

  // 5) Alte Formate (ohne sticker.v1): video/lottie+json, Telegram .tgs (gzip) – Beschreibung, das Emoji aus dem Text.
  const e5 = incoming(ctx, { sticker: true, text: '🐸', media: { uri: ctx.bridge.addMedia(Buffer.from('{}'), 'video/lottie+json'), kind: 'sticker', mime: 'video/lottie+json', size: 2 } });
  const m5 = await message(ctx.a, e5);
  assert.deepEqual([m5.text, m5.file, m5.sticker], ['🐸 Sticker', null, null]);
  const e6 = incoming(ctx, { sticker: true, media: { uri: ctx.bridge.addMedia(Buffer.from([0x1f, 0x8b, 0]), 'application/gzip'), kind: 'sticker', mime: 'application/gzip', size: 3 } });
  const m6 = await message(ctx.a, e6);
  assert.deepEqual([m6.text, m6.file, m6.sticker], ['Sticker', null, null]);

  // 6) Lottie ohne Größe: ganz geholt (bis 2 MiB), Angebot mit dem MIME der App, auch wenn die Bridge JSON sagt.
  const json2 = lottieJson(1000);
  const e7 = incoming(ctx, { sticker: true, stickerMeta: { lottie: true }, media: { uri: ctx.bridge.addMedia(json2, 'application/json', { noSize: true }), kind: 'sticker', mime: 'application/json' } });
  const m7 = await message(ctx.a, e7);
  assert.deepEqual([m7.file?.name, m7.file?.mime, m7.file?.size, m7.sticker?.lottie, m7.text], ['sticker.json', 'application/x-lottie+json', json2.length, true, 'Sticker']);
});

test('Aus dem Netz: Lottie wie die Bridge es schickt (ohne size, ohne Vorschaubild) und Discord-Sticker als PNG/APNG/GIF', async (t) => {
  const ctx = await setup(t);
  // 1) Lottie ohne size und ohne thumb (die Größe nennt erst der erste media.chunk): live ganz geholt, Angebot ohne Vorschau.
  const json = lottieJson(120000);
  const lottieUri = ctx.bridge.addMedia(json, 'application/x-lottie+json', { noSize: true });
  const e1 = incoming(ctx, { sticker: true, media: { uri: lottieUri, kind: 'sticker', mime: 'application/x-lottie+json', w: 512, h: 512 }, stickerMeta: { emoji: '🐻', label: 'Bär winkt', lottie: true, animated: true } });
  const m1 = await message(ctx.a, e1);
  assert.equal(m1.image, null);
  assert.deepEqual([m1.file?.name, m1.file?.mime, m1.file?.size, m1.file?.thumbnail, m1.text], ['sticker.json', 'application/x-lottie+json', json.length, null, 'Sticker']);
  assert.deepEqual(m1.sticker, { id: null, emoji: '🐻', animated: true, lottie: true, packId: null, packName: null, publisher: null, label: 'Bär winkt' });
  const get = ctx.bridge.mediaGets.find((g) => g.uri === lottieUri);
  assert.equal(get.max, 2 * 1024 * 1024, 'Grenze 2 MiB beim Holen');
  assert.ok((await ctx.filesA.download(m1.file)).equals(json), 'aus dem Speicher des Gateways ladbar');
  // 2) Lottie ohne size, aber größer als 2 MiB: Abruf scheitert an der Grenze → Beschreibung.
  const huge = Buffer.alloc(2 * 1024 * 1024 + 10, 0x20);
  const e2 = incoming(ctx, { sticker: true, media: { uri: ctx.bridge.addMedia(huge, 'application/x-lottie+json', { noSize: true }), kind: 'sticker', mime: 'application/x-lottie+json' }, stickerMeta: { emoji: '🐘', lottie: true } });
  const m2 = await message(ctx.a, e2);
  assert.deepEqual([m2.text, m2.file, m2.sticker], ['🐘 Sticker', null, null]);
  // 3) Discord: PNG, APNG und GIF inline als Sticker; animated aus stickerMeta bzw. am Bild erkannt.
  for (const [mime, bytes, meta, animated] of [
    ['image/png', pngFile(false), {}, false],
    ['image/png', pngFile(true), {}, true],
    ['image/gif', gifFile(true), { animated: true, label: 'Wumpus tanzt' }, true],
  ]) {
    const e = incoming(ctx, { sticker: true, media: { uri: ctx.bridge.addMedia(bytes, mime), kind: 'sticker', mime, size: bytes.length, w: 160, h: 160 }, stickerMeta: meta });
    const m = await message(ctx.a, e);
    assert.ok(m.image?.equals(bytes), mime);
    assert.deepEqual([m.sticker?.id, m.sticker?.animated, m.sticker?.label, m.text, m.imageWidth], [sha256(bytes), animated, meta.label ?? null, null, 160], mime);
  }
  // 4) Video-Sticker (WebM) bleiben ein Medium ohne sticker.
  const webm = crypto.randomBytes(3000);
  const e4 = incoming(ctx, { sticker: true, media: { uri: ctx.bridge.addMedia(webm, 'video/webm'), kind: 'sticker', mime: 'video/webm', size: webm.length } });
  const m4 = await message(ctx.a, e4);
  assert.deepEqual([m4.sticker, m4.image, m4.file?.mime], [null, null, 'video/webm']);
  // 5) Verlauf: Lottie ohne Größe wird eine Beschreibung (kein Angebot ohne Größe, nichts geholt).
  const bfUri = ctx.bridge.addMedia(lottieJson(100), 'application/x-lottie+json', { noSize: true });
  ctx.bridge.emitDurable('net.backfill', { chatId: ctx.chatId, forward: true, events: [
    { network: 'whatsapp', chatId: ctx.chatId, eventId: `$bfl1:${SERVER}`, sender: ctx.ghostId, at: Date.now() - 60000, silent: true,
      inner: { type: 'msg', sticker: true, media: { uri: bfUri, kind: 'sticker', mime: 'application/x-lottie+json' }, stickerMeta: { emoji: '🐻', lottie: true } } },
  ] });
  const bf = await ctx.a.waitFor((p) => p.$type === 'net-bf' && p.events.some((e) => e.eventId === `$bfl1:${SERVER}`), 5000, 'Verlauf');
  const old = payload.decodePayload(bf.payload.events[0].inner);
  assert.deepEqual([old.text, old.file, old.sticker], ['🐻 Sticker', null, null]);
  assert.ok(!ctx.bridge.mediaGets.some((g) => g.uri === bfUri));
});

test('Verlauf: Sticker als Angebot mit sticker (ohne id, nichts geholt), Vorschaubild dabei', async (t) => {
  const ctx = await setup(t);
  const still = webp(40000);
  const uri = ctx.bridge.addMedia(still, 'image/webp');
  const thumb = webp(2000);
  const thumbUri = ctx.bridge.addMedia(thumb, 'image/webp');
  const events = [
    { network: 'whatsapp', chatId: ctx.chatId, eventId: `$bfs1:${SERVER}`, sender: ctx.ghostId, at: Date.now() - 3600000, silent: true,
      inner: { type: 'msg', sticker: true, media: { uri, kind: 'sticker', mime: 'image/webp', size: still.length, w: 512, h: 512, thumb: thumbUri }, stickerMeta: { emoji: '🙂' } } },
  ];
  ctx.bridge.emitDurable('net.backfill', { chatId: ctx.chatId, events, forward: true });
  const bf = await ctx.a.waitFor((p) => p.$type === 'net-bf' && p.chatId === ctx.chatId, 5000, 'Verlauf');
  const m = payload.decodePayload(bf.payload.events[0].inner);
  assert.equal(m.image, null);
  assert.deepEqual([m.file.mime, m.file.size, m.text], ['image/webp', still.length, null]);
  assert.ok(m.file.thumbnail.equals(thumb));
  assert.deepEqual([m.sticker.id, m.sticker.emoji, m.sticker.animated], [null, '🙂', false]);
  assert.ok(!ctx.bridge.mediaGets.some((g) => g.uri === uri), 'nichts sofort geholt');
  assert.ok((await ctx.filesA.download(m.file)).equals(still));
});

test('Aus MeshUp: Sticker an die Bridge (sticker, media.kind, stickerMeta mit sticker.v1), Echo mit Sticker, caps.stickerSend bei der App', async (t) => {
  const ctx = await setup(t);
  // caps des Chats (JSON-Text) unverändert bis zur App.
  const groupId = `!grp${crypto.randomBytes(4).toString('hex')}:${SERVER}`;
  ctx.bridge.emitDurable('net.chat', { chatId: groupId, network: 'whatsapp', kind: 'group', login: ctx.bridge.login, name: 'Gruppe', caps: { stickerSend: false, member_actions: ['kick'] } });
  const chat = await ctx.a.waitFor((p) => p.$type === 'net-chat' && p.chatId === groupId, 5000, 'Gruppe');
  assert.deepEqual(JSON.parse(chat.payload.caps), { stickerSend: false, member_actions: ['kick'] });
  assert.equal(JSON.parse(ctx.hello.networks[0].caps).stickerSend, true, 'Fähigkeiten des Netzes im NetHello');

  // 1) Statischer Sticker inline (WebP), Text wird nicht mitgeschickt.
  const still = webp(15000);
  const info = { id: sha256(still), emoji: '😀', packId: 'mein-paket', packName: 'Meine Sticker', publisher: 'A', label: 'Lachendes Gesicht' };
  const m1 = { $type: 'msg', id: 'txn-st', sentAt: Date.now(), text: 'nicht mitschicken', image: still, imageWidth: 512, imageHeight: 512, replyTo: '$x:bridge.meshup.invalid', sticker: info };
  ctx.a.send(ctx.B, { $type: 'net-send', chatId: ctx.chatId, txn: m1.id, inner: payload.encodePayload(m1) });
  await until(() => ctx.bridge.sent.some((s) => s.txn === 'txn-st'), 5000, 'net.send Sticker');
  const s1 = ctx.bridge.sent.find((s) => s.txn === 'txn-st');
  assert.equal(s1.inner.sticker, true);
  assert.equal(s1.inner.text, undefined);
  assert.deepEqual([s1.inner.media.kind, s1.inner.media.mime, s1.inner.media.w, s1.inner.media.h, s1.inner.media.name, s1.inner.replyTo], ['sticker', 'image/webp', 512, 512, 'sticker.webp', '$x:bridge.meshup.invalid']);
  // Der CBOR-Decoder liefert Objekte ohne Prototyp.
  assert.deepEqual({ ...s1.inner.stickerMeta }, { emoji: '😀', label: 'Lachendes Gesicht', packId: 'mein-paket', packName: 'Meine Sticker', publisher: 'A' });
  assert.ok(ctx.bridge.uploaded.find((u) => u.uri === s1.inner.media.uri).bytes.equals(still));
  // Echo an D1: der Sticker, wie A ihn geschickt hat.
  const echo1 = await ctx.d1.waitFor((p) => p.$type === 'net-ev' && p.txn === 'txn-st' && p.fromMe, 5000, 'Echo Sticker');
  const e1 = payload.decodePayload(echo1.payload.inner);
  assert.ok(e1.image.equals(still));
  assert.deepEqual([e1.sticker.id, e1.sticker.emoji, e1.sticker.packName, e1.sticker.label, e1.text], [info.id, '😀', 'Meine Sticker', 'Lachendes Gesicht', null]);

  // 2) Animierter Sticker als Datei-Angebot vom Gerät.
  const anim = animatedWebp(700 * 1024);
  const offer = ctx.filesA.offer(anim, 'sticker.webp', 'image/webp', { width: 512, height: 512 });
  const m2 = { $type: 'msg', id: 'txn-ast', sentAt: Date.now(), file: offer, sticker: { id: sha256(anim), animated: true } };
  ctx.a.send(ctx.B, { $type: 'net-send', chatId: ctx.chatId, txn: m2.id, inner: payload.encodePayload(m2) });
  await until(() => ctx.bridge.sent.some((s) => s.txn === 'txn-ast'), 10000, 'net.send animierter Sticker');
  const s2 = ctx.bridge.sent.find((s) => s.txn === 'txn-ast');
  assert.deepEqual([s2.inner.sticker, s2.inner.media.kind, s2.inner.media.mime, s2.inner.media.w, { ...s2.inner.stickerMeta }], [true, 'sticker', 'image/webp', 512, { animated: true }]);
  assert.ok(ctx.bridge.uploaded.find((u) => u.uri === s2.inner.media.uri).bytes.equals(anim));
  const echo2 = await ctx.d1.waitFor((p) => p.$type === 'net-ev' && p.txn === 'txn-ast', 5000, 'Echo animierter Sticker');
  const e2 = payload.decodePayload(echo2.payload.inner);
  assert.deepEqual([e2.sticker.animated, e2.sticker.id], [true, sha256(anim)]);
  assert.ok(Buffer.from(e2.file.fileId).equals(offer.fileId), 'dieselbe Datei');

  // 3) Lottie: klare Ablehnung, nichts vom Gerät geladen.
  const lottieOffer = ctx.filesA.offer(lottieJson(100), 'sticker.json', 'application/x-lottie+json');
  const m3 = { $type: 'msg', id: 'txn-lot', sentAt: Date.now(), file: lottieOffer, sticker: { lottie: true, animated: true } };
  ctx.a.send(ctx.B, { $type: 'net-send', chatId: ctx.chatId, txn: m3.id, inner: payload.encodePayload(m3) });
  const nack = await ctx.a.waitFor((p) => p.$type === 'net-ack' && p.txn === 'txn-lot', 5000, 'Ablehnung Lottie');
  assert.deepEqual([nack.payload.ok, nack.payload.error.code], [false, 'unsupported']);
  assert.ok(!ctx.bridge.sent.some((s) => s.txn === 'txn-lot'));
});

test('Bridge ohne sticker.v1: Sticker geht als sticker mit media.kind „sticker“, aber ohne stickerMeta', async (t) => {
  const ctx = await setup(t, { feature: false });
  assert.ok(!ctx.hello.features.includes('sticker.v1'));
  const still = webp(5000);
  const m = { $type: 'msg', id: 'txn-old', sentAt: Date.now(), image: still, imageWidth: 512, imageHeight: 512, sticker: { emoji: '😀', packName: 'X' } };
  ctx.a.send(ctx.B, { $type: 'net-send', chatId: ctx.chatId, txn: m.id, inner: payload.encodePayload(m) });
  await until(() => ctx.bridge.sent.some((s) => s.txn === 'txn-old'), 5000, 'net.send');
  const s = ctx.bridge.sent.find((x) => x.txn === 'txn-old');
  assert.deepEqual([s.inner.sticker, s.inner.media.kind, s.inner.media.mime, s.inner.stickerMeta], [true, 'sticker', 'image/webp', undefined]);
  // Netz ohne Sticker: Die Bridge schickt ein Bild, das Echo kommt ohne sticker und mit media.kind „image“ – die anderen
  // eigenen Geräte sehen trotzdem den Sticker, wie das Gerät ihn schickte.
  let original = null;
  ctx.bridge.once('send', (b) => {
    original = { ...b.inner, media: { ...b.inner.media } };
    b.inner = { type: 'msg', media: { ...b.inner.media, kind: 'image' } };
  });
  const m2 = { $type: 'msg', id: 'txn-img', sentAt: Date.now(), image: still, imageWidth: 512, imageHeight: 512, sticker: { emoji: '🙃', label: 'Kopfstand' } };
  ctx.a.send(ctx.B, { $type: 'net-send', chatId: ctx.chatId, txn: m2.id, inner: payload.encodePayload(m2) });
  const echo = await ctx.d1.waitFor((p) => p.$type === 'net-ev' && p.txn === 'txn-img' && p.fromMe, 5000, 'Echo als Bild');
  assert.equal(original.sticker, true, 'an die Bridge ging ein Sticker');
  const e2 = payload.decodePayload(echo.payload.inner);
  assert.ok(e2.image.equals(still));
  assert.deepEqual([e2.sticker?.emoji, e2.sticker?.label, e2.text], ['🙃', 'Kopfstand', null]);
  // Aus dem Netz ohne stickerMeta: trotzdem ein Sticker mit id.
  const e = incoming(ctx, { sticker: true, media: { uri: ctx.bridge.addMedia(still, 'image/webp'), kind: 'sticker', mime: 'image/webp', size: still.length, w: 512, h: 512 } });
  const got = await message(ctx.a, e);
  assert.deepEqual([got.sticker.id, got.text], [sha256(still), null]);
});
