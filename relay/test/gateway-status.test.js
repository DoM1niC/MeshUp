'use strict';

/**
 * Status über das Gateway (Plan „MeshUp-Bridges“ §10 P6) mit echtem Mesh-Node, simulierter Bridge und zwei eigenen
 * Geräten:
 *
 *  - Netz → Geräte: Text-Status mit Hintergrund und Schrift, Bild inline, Video als Angebot auf Abruf (Vorschaubild
 *    sofort) – als Payload.Story im Status-Chat, still und mit der Restlaufzeit als Lebensdauer; abgelaufene gar nicht;
 *    gelöschte und Aufrufe eigener Status.
 *  - Status wecken nicht: ein schlafendes Gerät bekommt sie beim nächsten Kontakt.
 *  - Geräte → Netz: eigener Status (Text mit Farbe, Foto inline, Video als Angebot vom Gerät) als NetSend mit
 *    Payload.Story, Echo an das andere Gerät; Löschen, Antwort auf einen Status, „gesehen“ (gespiegelt).
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const http = require('node:http');
const crypto = require('node:crypto');
const { KeyPair } = require('../src/noise');
const { Relay } = require('../src/relay');
const { Gateway } = require('../src/gateway/gateway');
const payload = require('../src/mesh/payload');
const translate = require('../src/gateway/translate');
const { FakeBridge, SERVER } = require('./fake-bridge');
const { SimDevice, signedList, APP_FEATURES, NETWORKS } = require('./sim-device');
const { SimFiles } = require('./sim-files');

const wait = (ms) => new Promise((r) => setTimeout(r, ms));
const DAY = 24 * 3600 * 1000;
const STORY = translate.STORY_KIND;

async function until(cond, timeoutMs = 5000, what = 'Bedingung') {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (await cond()) return;
    await wait(20);
  }
  throw new Error(`${what} nicht erfüllt`);
}

let seq = 0;

/** Gateway mit Bridge, Konto A und Zweitgerät D1 (beide mit Net*-Payloads), einem Einzelchat und dem Status-Chat. */
async function setup(t, extra = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gws-${process.pid}-${seq++}-`));
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const socketPath = path.join(dir, 'link.sock');
  const bridge = new FakeBridge({ socketPath });
  bridge.features.push('status.v1');
  bridge.caps = { ffmpeg: false, statusReceive: true, statusSend: true };
  await bridge.listen();
  const logs = [];
  const gw = new Gateway({ dataDir: path.join(dir, 'gw'), nodes: [`127.0.0.1:${port}`], bridgeSocket: socketPath, name: 'Test-Bridge', wakeInsecure: true, log: (m) => logs.push(m), ...extra });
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
  const { chatId: statusId } = bridge.setupStatus();
  await until(() => gw.state.data.chats[chatId] && gw.state.data.chats[statusId], 3000, 'Chats im Spiegel');
  t.after(async () => {
    a.close();
    d1.close();
    await gw.stop();
    bridge.close();
    relay.close();
    fs.rmSync(dir, { recursive: true, force: true });
  });
  return { dir, gw, bridge, B, a, d1, port, online, chatId, statusId, ghostId, logs, filesA: new SimFiles(a), filesD1: new SimFiles(d1) };
}

async function story(device, eventId) {
  const got = await device.waitFor((p) => p.$type === 'net-ev' && p.eventId === eventId, 6000, `Status ${eventId.slice(0, 8)}`);
  return { ev: got.payload, inner: got.payload.inner ? payload.decodePayload(got.payload.inner) : null, expiresAt: got.expiresAt };
}

const jpeg = (n) => Buffer.concat([Buffer.from([0xff, 0xd8, 0xff, 0xe0]), crypto.randomBytes(n - 6), Buffer.from([0xff, 0xd9])]);

test('Netz → Geräte: Text-Status mit Farbe und Schrift, Bild inline, Video auf Abruf – still, mit Restlaufzeit', async (t) => {
  const ctx = await setup(t);
  // Text-Status von vor einer Stunde: Payload.Story, Hintergrund als Kotlin-Int, Schrift netzneutral, still.
  const before = Date.now();
  const at = before - 3600 * 1000;
  const e1 = ctx.bridge.status(ctx.statusId, ctx.ghostId, { text: 'Schönen Sonntag!', background: 0xff1f7a72, textColor: 0xffffffff, font: 2 }, { at });
  const s1 = await story(ctx.a, e1);
  assert.equal(s1.inner.$type, 'story');
  assert.deepEqual([s1.inner.id, s1.inner.kind, s1.inner.text, s1.inner.background, s1.inner.font, s1.inner.sentAt, s1.inner.expiresInMs], [e1, STORY.TEXT, 'Schönen Sonntag!', 0xff1f7a72 | 0, 2, at, DAY]);
  assert.equal(s1.ev.silent, true);
  assert.equal(s1.ev.sender, ctx.ghostId);
  assert.equal((await story(ctx.d1, e1)).inner.text, 'Schönen Sonntag!');
  // Der Umschlag lebt nur so lange wie der Status (noch 23 h), nicht 14 Tage.
  assert.ok(s1.expiresAt <= at + DAY + 1000 && s1.expiresAt >= before + 23 * 3600 * 1000 - 5000, `Restlaufzeit als Lebensdauer (${s1.expiresAt - before})`);

  // Bild-Status 150 KiB: gleich im Status, mit Maßen und Bildunterschrift.
  const img = jpeg(150 * 1024);
  const imgUri = ctx.bridge.addMedia(img, 'image/jpeg');
  const e2 = ctx.bridge.status(ctx.statusId, ctx.ghostId, { text: 'Gipfel', media: { uri: imgUri, kind: 'image', mime: 'image/jpeg', size: img.length, w: 1080, h: 1920 } });
  const s2 = (await story(ctx.a, e2)).inner;
  assert.deepEqual([s2.kind, s2.text, s2.width, s2.height, s2.file], [STORY.IMAGE, 'Gipfel', 1080, 1920, null]);
  assert.ok(s2.image.equals(img));

  // Video-Status: Angebot mit Vorschaubild, nichts vorab von der Bridge geholt.
  const video = crypto.randomBytes(1024 * 1024 + 99);
  const thumb = jpeg(3000);
  const thumbUri = ctx.bridge.addMedia(thumb, 'image/jpeg', { uri: `mxc://${SERVER}/uStThumb` });
  const vidUri = ctx.bridge.addMedia(video, 'video/mp4');
  const e3 = ctx.bridge.status(ctx.statusId, ctx.ghostId, { media: { uri: vidUri, kind: 'video', mime: 'video/mp4', size: video.length, w: 720, h: 1280, durationMs: 14000, thumb: thumbUri } });
  const s3 = (await story(ctx.a, e3)).inner;
  assert.deepEqual([s3.kind, s3.width, s3.height, s3.durationMs, s3.image], [STORY.VIDEO, 720, 1280, 14000, null]);
  assert.ok(s3.file.thumbnail.equals(thumb));
  assert.equal(s3.file.size, video.length);
  await wait(150);
  assert.ok(!ctx.bridge.mediaGets.some((g) => g.uri === vidUri), 'Video erst auf Abruf');
  assert.ok((await ctx.filesA.download(s3.file)).equals(video));

  // Schon abgelaufen (vor 25 h): gar nicht zugestellt.
  const e4 = ctx.bridge.status(ctx.statusId, ctx.ghostId, { text: 'Gestern' }, { at: Date.now() - 25 * 3600 * 1000 });
  await until(() => ctx.logs.some((l) => l.includes('schon abgelaufen')), 3000, 'abgelaufen erkannt');
  await wait(200);
  assert.ok(!ctx.a.inbox.some((i) => i.payload.$type === 'net-ev' && i.payload.eventId === e4));

  // Gelöscht: Delete im Status-Chat; Aufruf eines eigenen Status: net-rr mit dem Ghost.
  const del = `$${crypto.randomBytes(8).toString('hex')}:${SERVER}`;
  ctx.bridge.emitDurable('net.event', { network: 'whatsapp', chatId: ctx.statusId, eventId: del, sender: ctx.ghostId, at: Date.now(), silent: true, inner: { type: 'delete', ids: [e1] } });
  assert.deepEqual((await story(ctx.a, del)).inner.ids, [e1]);
  ctx.bridge.emitDurable('net.receipt', { chatId: ctx.statusId, reader: ctx.ghostId, upTo: '$eigener:bridge.meshup.invalid', at: Date.now() });
  const rr = await ctx.a.waitFor((p) => p.$type === 'net-rr' && p.chatId === ctx.statusId, 4000, 'Aufruf');
  assert.deepEqual([rr.payload.reader, rr.payload.upTo], [ctx.ghostId, '$eigener:bridge.meshup.invalid']);
  // Ohne Medium, das sich vorbereiten ließ: ein Hinweis statt eines leeren Status.
  const e5 = ctx.bridge.status(ctx.statusId, ctx.ghostId, { media: { uri: `mxc://${SERVER}/dGibtEsNicht`, kind: 'image', mime: 'image/jpeg' } });
  const s5 = await story(ctx.a, e5);
  assert.equal(s5.inner, null);
  assert.equal(s5.ev.notice.kind, 'story');
});

test('Status wecken nicht: das schlafende Gerät bekommt sie beim nächsten Kontakt, eine Nachricht weckt', async (t) => {
  const posts = [];
  const ntfy = http.createServer((req, res) => {
    req.resume();
    req.on('end', () => {
      posts.push({ url: req.url, at: Date.now() });
      res.end('{"id":"x"}');
    });
  });
  await new Promise((r) => ntfy.listen(0, '127.0.0.1', r));
  t.after(() => ntfy.close());
  const ctx = await setup(t, { wakeIntervalMs: 200 });
  const push = `http://127.0.0.1:${ntfy.address().port}/upStatusTest?up=1`;
  await ctx.a.send(ctx.B, { $type: 'profile', name: 'A', version: 2, pushEndpoint: push }).acked;
  await until(() => ctx.gw.owner.info(ctx.a.key)?.push === push, 3000, 'Push-Adresse');
  ctx.a.close();
  await until(() => !ctx.gw.peers.hasSession(ctx.a.key), 3000, 'getrennt');
  await wait(300);
  posts.length = 0;
  const e1 = ctx.bridge.status(ctx.statusId, ctx.ghostId, { text: 'Leise' });
  const img = jpeg(20 * 1024);
  const e2 = ctx.bridge.status(ctx.statusId, ctx.ghostId, { media: { uri: ctx.bridge.addMedia(img, 'image/jpeg'), kind: 'image', mime: 'image/jpeg', size: img.length } });
  ctx.bridge.emitDurable('net.receipt', { chatId: ctx.statusId, reader: ctx.ghostId, upTo: '$eigener:bridge.meshup.invalid', at: Date.now() });
  await until(() => ctx.gw.queue.list(ctx.a.key).filter((e) => e.kind === 'status').length >= 2, 3000, 'Status in der Warteschlange');
  await wait(700);
  assert.equal(posts.length, 0, 'Status wecken nicht');
  // Eine Nachricht im Einzelchat weckt wie immer.
  ctx.bridge.incoming(ctx.chatId, ctx.ghostId, 'Wach auf');
  await until(() => posts.length === 1, 3000, 'Weckruf für die Nachricht');
  // Beim nächsten Kontakt kommen die Status mit.
  const a2 = new SimDevice({ keys: ctx.a.keys, name: 'A2', features: APP_FEATURES | NETWORKS, list: ctx.a.list, listVersion: 1 });
  t.after(() => a2.close());
  await ctx.online(a2);
  assert.equal((await story(a2, e1)).inner.text, 'Leise');
  assert.ok((await story(a2, e2)).inner.image.equals(img));
});

test('Geräte → Netz: eigener Status (Text mit Farbe, Foto, Video), Echo, Löschen, Antwort mit Status-Zitat, gesehen', async (t) => {
  const ctx = await setup(t);
  const send = (dev, chatId, p) => dev.send(ctx.B, { $type: 'net-send', chatId, txn: p.id, inner: payload.encodePayload(p) });
  const sent = async (txn) => {
    await until(() => ctx.bridge.sent.some((s) => s.txn === txn), 10000, `net.send ${txn}`);
    return ctx.bridge.sent.find((s) => s.txn === txn);
  };
  // Text-Status mit Hintergrund (Kotlin-Int, negativ) und Schrift: story mit ARGB ohne Vorzeichen, Textfarbe weiß.
  const text = { $type: 'story', id: 'story-text', sentAt: Date.now(), kind: STORY.TEXT, text: 'Neu bei MeshUp', background: 0xff0078d4 | 0, font: 1, expiresInMs: DAY };
  send(ctx.a, ctx.statusId, text);
  const s1 = await sent('story-text');
  assert.deepEqual({ ...s1.inner }, { type: 'story', text: 'Neu bei MeshUp', background: 0xff0078d4, textColor: 0xffffffff, font: 1 });
  // Echo an D1 (still, mit derselben txn) – dort wird der eigene Status mit der Ereignis-ID verknüpft.
  const echo1 = await ctx.d1.waitFor((p) => p.$type === 'net-ev' && p.txn === 'story-text' && p.fromMe, 5000, 'Echo Text-Status');
  const echoStory = payload.decodePayload(echo1.payload.inner);
  assert.deepEqual([echoStory.$type, echoStory.kind, echoStory.text, echoStory.background, echo1.payload.silent], ['story', STORY.TEXT, 'Neu bei MeshUp', 0xff0078d4 | 0, true]);
  const ack1 = await ctx.a.waitFor((p) => p.$type === 'net-ack' && p.txn === 'story-text', 5000, 'Bestätigung');
  assert.equal(ack1.payload.ok, true);

  // Foto-Status: inline im Status, hochgeladen, mit Maßen und Bildunterschrift.
  const photo = jpeg(240 * 1024);
  const pic = { $type: 'story', id: 'story-foto', sentAt: Date.now(), kind: STORY.IMAGE, text: 'Aussicht', image: photo, width: 1080, height: 1920, expiresInMs: DAY };
  send(ctx.a, ctx.statusId, pic);
  const s2 = await sent('story-foto');
  assert.deepEqual([s2.inner.type, s2.inner.text, s2.inner.media.kind, s2.inner.media.w, s2.inner.media.h, s2.inner.media.mime], ['story', 'Aussicht', 'image', 1080, 1920, 'image/jpeg']);
  assert.ok(ctx.bridge.uploaded.find((u) => u.uri === s2.inner.media.uri).bytes.equals(photo));
  const echo2 = await ctx.d1.waitFor((p) => p.$type === 'net-ev' && p.txn === 'story-foto', 5000, 'Echo Foto-Status');
  const echoPic = payload.decodePayload(echo2.payload.inner);
  assert.equal(echoPic.kind, STORY.IMAGE);
  assert.ok(echoPic.image.equals(photo), 'Echo mit dem Foto, wie A es geschickt hat');

  // Video-Status: Datei-Angebot vom Gerät (wie bei MeshUp-Kontakten), das Gateway lädt es und reicht es weiter.
  const video = crypto.randomBytes(1536 * 1024 + 5);
  const offer = ctx.filesA.offer(video, 'Status_x.mp4', 'video/mp4', { width: 720, height: 1280, durationMs: 12000 });
  const clip = { $type: 'story', id: 'story-video', sentAt: Date.now(), kind: STORY.VIDEO, file: offer, width: 720, height: 1280, durationMs: 12000, expiresInMs: DAY };
  send(ctx.a, ctx.statusId, clip);
  const s3 = await sent('story-video');
  assert.deepEqual([s3.inner.type, s3.inner.media.kind, s3.inner.media.mime, s3.inner.media.w, s3.inner.media.durationMs], ['story', 'video', 'video/mp4', 720, 12000]);
  assert.ok(ctx.bridge.uploaded.find((u) => u.uri === s3.inner.media.uri).bytes.equals(video));

  // Löschen: Delete im Status-Chat mit der Ereignis-ID.
  const statusEvent = ack1.payload.eventId;
  send(ctx.a, ctx.statusId, { $type: 'delete', id: 'del-1', ids: [statusEvent] });
  const del = await until(() => ctx.bridge.sent.some((s) => s.inner?.type === 'delete'), 5000, 'Löschen').then(() => ctx.bridge.sent.find((s) => s.inner?.type === 'delete'));
  assert.deepEqual([del.chatId, del.inner.ids], [ctx.statusId, [statusEvent]]);

  // Antwort auf den Status eines Kontakts: Text im Einzelchat mit replyTo = Status.
  const theirs = ctx.bridge.status(ctx.statusId, ctx.ghostId, { text: 'Grüße aus Rom', background: 0xffb23a6b });
  await story(ctx.a, theirs);
  const reply = { $type: 'msg', id: 'reply-1', sentAt: Date.now(), text: 'Sieht toll aus!', replyTo: theirs };
  send(ctx.a, ctx.chatId, reply);
  const s4 = await sent('reply-1');
  assert.deepEqual([s4.chatId, s4.inner.type, s4.inner.text, s4.inner.replyTo], [ctx.chatId, 'msg', 'Sieht toll aus!', theirs]);

  // Gesehen: net.read an die Bridge (genau dieser Status), gespiegelt an D1.
  ctx.a.send(ctx.B, { $type: 'net-read', chatId: ctx.statusId, eventId: theirs, at: Date.now() });
  await until(() => ctx.bridge.requests.some((m) => m.t === 'net.read' && m.b.eventId === theirs), 4000, 'net.read');
  assert.equal(ctx.bridge.requests.find((m) => m.t === 'net.read').b.chatId, ctx.statusId);
  const mirrored = await ctx.d1.waitFor((p) => p.$type === 'net-rr' && p.upTo === theirs, 4000, 'gespiegelt');
  assert.equal(mirrored.payload.chatId, ctx.statusId);

  // Leerer Text-Status: klar abgelehnt, die Bridge sieht nichts.
  send(ctx.a, ctx.statusId, { $type: 'story', id: 'story-leer', sentAt: Date.now(), kind: STORY.TEXT, expiresInMs: DAY });
  const nack = await ctx.a.waitFor((p) => p.$type === 'net-ack' && p.txn === 'story-leer', 5000, 'Ablehnung');
  assert.deepEqual([nack.payload.ok, nack.payload.error.code], [false, 'unsupported']);
  assert.ok(!ctx.bridge.sent.some((s) => s.txn === 'story-leer'));
});

test('Eigener Status vom Handy (status.own): fromMe ohne txn an alle Geräte, still; abgelaufen gar nicht, Echo trotzdem', async (t) => {
  const ctx = await setup(t);
  const owner = ctx.bridge.owner;
  // Am Handy gepostet, vor zehn Minuten: Payload.Story mit Gestaltung, fromMe, ohne txn, an A und D1.
  const at = Date.now() - 10 * 60 * 1000;
  const e1 = ctx.bridge.status(ctx.statusId, owner, { text: 'Gruß vom Handy', background: 0xff7e57c2, textColor: 0xffffffff, font: 0 }, { at, fromMe: true });
  for (const dev of [ctx.a, ctx.d1]) {
    const s = await story(dev, e1);
    assert.deepEqual([s.ev.fromMe, s.ev.txn, s.ev.silent, s.ev.sender], [true, null, true, owner]);
    assert.deepEqual([s.inner.$type, s.inner.kind, s.inner.text, s.inner.background, s.inner.sentAt], ['story', STORY.TEXT, 'Gruß vom Handy', 0xff7e57c2 | 0, at]);
  }
  // Bild-Status vom Handy: inline wie bei Kontakten (kein Medium aus einer eigenen Sendung).
  const img = jpeg(90 * 1024);
  const e2 = ctx.bridge.status(ctx.statusId, owner, { text: 'Elbe', media: { uri: ctx.bridge.addMedia(img, 'image/jpeg'), kind: 'image', mime: 'image/jpeg', size: img.length, w: 1080, h: 1920 } }, { fromMe: true });
  const s2 = await story(ctx.a, e2);
  assert.ok(s2.ev.fromMe && s2.inner.image.equals(img));
  // Am Handy gelöscht: Delete im Status-Chat, fromMe ohne txn.
  const del = `$${crypto.randomBytes(8).toString('hex')}:${SERVER}`;
  ctx.bridge.emitDurable('net.event', { network: 'whatsapp', chatId: ctx.statusId, eventId: del, sender: owner, at: Date.now(), fromMe: true, silent: true, inner: { type: 'delete', ids: [e1] } });
  assert.deepEqual((await story(ctx.d1, del)).inner.ids, [e1]);
  // Schon abgelaufen (vor 25 h, etwa nachgeliefert): gar nicht – das Echo eines eigenen Status (txn) dagegen schon.
  const old = Date.now() - 25 * 3600 * 1000;
  const e3 = ctx.bridge.status(ctx.statusId, owner, { text: 'Gestern am Handy' }, { at: old, fromMe: true });
  const e4 = ctx.bridge.status(ctx.statusId, owner, { text: 'Gestern aus MeshUp' }, { at: old, fromMe: true, txn: 'story-gestern' });
  assert.equal((await story(ctx.a, e4)).ev.txn, 'story-gestern');
  await wait(200);
  assert.ok(!ctx.a.inbox.some((i) => i.payload.$type === 'net-ev' && i.payload.eventId === e3), 'abgelaufener Handy-Status nicht zugestellt');
});

test('Übersetzung: Payload.Story ⇄ story (Vorzeichen, Schrift, Rückfall)', () => {
  const ev = { eventId: '$s:x', at: 1791091000000 };
  const t1 = translate.contentToPayload({ ...ev, inner: { type: 'story', text: 'Hallo', background: 0xff37474f, font: 0 } }).inner;
  assert.deepEqual(t1, { $type: 'story', id: '$s:x', sentAt: 1791091000000, kind: STORY.TEXT, expiresInMs: DAY, text: 'Hallo', background: 0xff37474f | 0 });
  // Ohne Text und ohne Medium: Hinweis.
  assert.equal(translate.contentToPayload({ ...ev, inner: { type: 'story' } }).inner, null);
  // Video nur als Angebot, nie inline.
  const media = { uri: 'mxc://x/d', kind: 'video', w: 1, h: 2, durationMs: 3 };
  assert.equal(translate.contentToPayload({ ...ev, inner: { type: 'story', media } }, { image: Buffer.from([1]) }).inner, null);
  const v = translate.contentToPayload({ ...ev, inner: { type: 'story', media } }, { file: { width: 10, height: 20, durationMs: 30 } }).inner;
  assert.deepEqual([v.kind, v.width, v.height, v.durationMs], [STORY.VIDEO, 10, 20, 30]);
  // Rückweg: Hintergrund ohne Vorzeichen, Textfarbe weiß; Bild nur nach dem Upload.
  assert.deepEqual(translate.payloadToContent({ $type: 'story', kind: STORY.TEXT, text: 'x', background: 0xff0078d4 | 0, font: 2 }), { type: 'story', text: 'x', background: 0xff0078d4, textColor: 0xffffffff, font: 2 });
  assert.throws(() => translate.payloadToContent({ $type: 'story', kind: STORY.IMAGE, image: Buffer.from([1]) }), /nicht hochgeladen/);
  assert.equal(translate.hasMedia({ $type: 'story', kind: STORY.VIDEO, file: {} }), true);
  assert.equal(translate.hasMedia({ $type: 'story', kind: STORY.TEXT, text: 'x' }), false);
});

test('Wie die App: Status-Payloads Byte für Byte wie Payload.kt (Kotlin-Vektoren)', () => {
  const K = require('./vectors/kotlin.json');
  const vec = (name) => payload.decodePayload(Buffer.from(K.payloads.find((v) => v.name === name).hex, 'hex'));
  // Text-Status aus dem Netz: dieselben Bytes wie Payload.Story in der App.
  const ev = vec('net-ev-story-text');
  const built = translate.contentToPayload({ eventId: ev.eventId, at: ev.at, inner: { type: 'story', text: 'Schönen Sonntag!', background: 0xff1f7a72, textColor: 0xffffffff, font: 2 } }).inner;
  assert.equal(payload.encodePayload(built).toString('hex'), Buffer.from(ev.inner).toString('hex'));
  // Eigener Status aus der App → story für die Bridge.
  const send = vec('net-send-story');
  assert.deepEqual({ ...translate.payloadToContent(payload.decodePayload(send.inner)) }, { type: 'story', text: 'Neu bei MeshUp', background: 0xff0078d4, textColor: 0xffffffff, font: 1 });
  // Video-Status: das Angebot liest die App wie jedes Datei-Angebot.
  const video = payload.decodePayload(vec('net-ev-story-video').inner);
  assert.deepEqual([video.$type, video.kind, video.width, video.height, video.durationMs, video.file.hashes.length], ['story', STORY.VIDEO, 720, 1280, 14000, 0]);
});
