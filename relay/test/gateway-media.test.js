'use strict';

/**
 * Medien und Verlauf über das Gateway (Plan „MeshUp-Bridges“ §10 P5) mit echtem Mesh-Node, simulierter Bridge und
 * simulierten Geräten, die das Datei-Protokoll der App sprechen (sim-files.js):
 *
 *  - klein inline (Bild, Sprachnachricht mit Wellenform), groß als Datei-Angebot ohne Prüfsummen, erst auf Abruf von der
 *    Bridge geholt und für alle eigenen Geräte nur einmal;
 *  - abgelaufen → NetResult „file:<id>“, beim Handy nachfordern (media_request) → wieder da;
 *  - Senden: Foto und Sprachnachricht inline, Video als Datei-Angebot vom Gerät → media.put bei der Bridge, Echo an das
 *    andere eigene Gerät mit derselben Datei;
 *  - Verlauf: nur Angebote, nichts sofort geholt, Fortschritt als NetSync; Profilbild auf Anfrage.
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
const payload = require('../src/mesh/payload');
const { MediaStore, Bits, chunkSizeFor, sealChunk, openChunk, PHONE_ONLY_CODE, PHONE_ONLY_TEXT } = require('../src/gateway/media');
const { FakeBridge, SERVER } = require('./fake-bridge');
const { SimDevice, signedList, APP_FEATURES, NETWORKS } = require('./sim-device');
const { SimFiles } = require('./sim-files');

const wait = (ms) => new Promise((r) => setTimeout(r, ms));

async function until(cond, timeoutMs = 5000, what = 'Bedingung') {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (await cond()) return;
    await wait(20);
  }
  throw new Error(`${what} nicht erfüllt`);
}

let seq = 0;

/** Gateway mit Bridge, Konto A (Hauptgerät) und Zweitgerät D1 – beide mit Net*-Payloads, gekoppelt, mit einem DM-Chat. */
async function setup(t, extra = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gwm-${process.pid}-${seq++}-`));
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const socketPath = path.join(dir, 'link.sock');
  const bridge = new FakeBridge({ socketPath });
  await bridge.listen();
  const logs = [];
  const gw = new Gateway({ dataDir: path.join(dir, 'gw'), nodes: [`127.0.0.1:${port}`], bridgeSocket: socketPath, name: 'Test-Bridge', log: (m) => logs.push(m), ...extra });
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
  await until(() => gw.state.data.chats[chatId], 3000, 'Chat im Spiegel');
  t.after(async () => {
    a.close();
    d1.close();
    await gw.stop();
    bridge.close();
    relay.close();
    fs.rmSync(dir, { recursive: true, force: true });
  });
  return { dir, gw, bridge, B, a, d1, chatId, ghostId, logs, filesA: new SimFiles(a), filesD1: new SimFiles(d1) };
}

/** Eingehende Nachricht mit Medium von der Bridge; liefert die Ereignis-ID. */
function incomingMedia(ctx, media, extra = {}) {
  const eventId = `$${crypto.randomBytes(12).toString('base64url')}:${SERVER}`;
  ctx.bridge.emitDurable('net.event', { network: 'whatsapp', chatId: ctx.chatId, eventId, sender: ctx.ghostId, at: Date.now(), inner: { type: 'msg', media, ...extra }, ...(extra.silent ? { silent: true } : {}) });
  return eventId;
}

async function message(device, eventId) {
  const got = await device.waitFor((p) => p.$type === 'net-ev' && p.eventId === eventId, 6000, `Ereignis ${eventId.slice(0, 8)}`);
  return payload.decodePayload(got.payload.inner);
}

const jpeg = (n) => Buffer.concat([Buffer.from([0xff, 0xd8, 0xff, 0xe0]), crypto.randomBytes(n - 6), Buffer.from([0xff, 0xd9])]);

test('Netz → Geräte: Bild und Sprachnachricht inline, großes Video als Angebot auf Abruf – einmal geholt für alle', async (t) => {
  const ctx = await setup(t);
  // Bild 200 KiB: sofort geholt, in der Nachricht, mit Maßen und Bildunterschrift.
  const img = jpeg(200 * 1024);
  const imgUri = ctx.bridge.addMedia(img, 'image/jpeg');
  const e1 = incomingMedia(ctx, { uri: imgUri, kind: 'image', mime: 'image/jpeg', size: img.length, w: 1280, h: 960 }, { text: 'Urlaub' });
  const m1 = await message(ctx.a, e1);
  assert.ok(m1.image.equals(img));
  assert.deepEqual([m1.imageWidth, m1.imageHeight, m1.text, m1.file], [1280, 960, 'Urlaub', null]);
  assert.ok((await message(ctx.d1, e1)).image.equals(img));
  // Sprachnachricht (Ogg/Opus) mit Dauer und Wellenform.
  const ogg = Buffer.concat([Buffer.from('OggS'), crypto.randomBytes(17000)]);
  const voiceUri = ctx.bridge.addMedia(ogg, 'audio/ogg; codecs=opus');
  const wave = Buffer.from(Array.from({ length: 64 }, (_, i) => (i * 4) % 256));
  const e2 = incomingMedia(ctx, { uri: voiceUri, kind: 'audio', mime: 'audio/ogg; codecs=opus', size: ogg.length, durationMs: 3006, voice: true, waveform: wave });
  const m2 = await message(ctx.a, e2);
  assert.ok(m2.audio.equals(ogg));
  assert.equal(m2.audioDurationMs, 3006);
  assert.ok(m2.waveform.equals(wave));
  // Video 3 MiB mit Vorschaubild: Angebot ohne Prüfsummen, die Bridge wird erst beim Abruf gefragt.
  const video = crypto.randomBytes(3 * 1024 * 1024 + 12345);
  const thumb = jpeg(4000);
  const thumbUri = ctx.bridge.addMedia(thumb, 'image/jpeg', { uri: `mxc://${SERVER}/uThumb1` });
  const vidUri = ctx.bridge.addMedia(video, 'video/mp4');
  const e3 = incomingMedia(ctx, { uri: vidUri, kind: 'video', mime: 'video/mp4', name: 'video.mp4', size: video.length, w: 1280, h: 720, durationMs: 61000, thumb: thumbUri });
  const m3 = await message(ctx.a, e3);
  const offer = m3.file;
  assert.ok(offer, 'Datei-Angebot');
  assert.equal(offer.hashes.length, 0);
  assert.deepEqual([offer.size, offer.mime, offer.name, offer.width, offer.height, offer.durationMs], [video.length, 'video/mp4', 'video.mp4', 1280, 720, 61000]);
  assert.equal(offer.chunkSize, chunkSizeFor(video.length));
  assert.ok(offer.thumbnail.equals(thumb));
  await wait(150);
  assert.ok(!ctx.bridge.mediaGets.some((g) => g.uri === vidUri), 'vor dem Abruf nichts von der Bridge geholt');
  // A nimmt an: das Gateway holt es (ohne beim Handy nachzufordern), A bekommt es blockweise.
  assert.ok((await ctx.filesA.download(offer)).equals(video));
  const gets = ctx.bridge.mediaGets.filter((g) => g.uri === vidUri);
  assert.equal(gets.length, 1);
  assert.equal(gets[0].noRequest, true);
  // D1 bekommt dasselbe Angebot und lädt aus dem Speicher – kein zweiter Abruf bei der Bridge.
  assert.ok((await ctx.filesD1.download((await message(ctx.d1, e3)).file)).equals(video));
  assert.equal(ctx.bridge.mediaGets.filter((g) => g.uri === vidUri).length, 1);
  // Animierter Sticker: nur als Beschreibung.
  const e4 = incomingMedia(ctx, { uri: ctx.bridge.addMedia(Buffer.from('{}'), 'video/lottie+json'), kind: 'sticker', mime: 'video/lottie+json', size: 2 });
  const m4 = await message(ctx.a, e4);
  assert.equal(m4.text, 'Sticker');
  assert.equal(m4.file, null);
});

test('Abgelaufenes Medium: Hinweis an das fragende Gerät, beim Handy nachfordern, danach ladbar', async (t) => {
  // Wie vor dem Herbst 2026, als das Handy alte WhatsApp-Medien noch mit dem alten Schlüssel neu hochlud.
  const ctx = await setup(t, { mediaPhoneReupload: true });
  const doc = crypto.randomBytes(900 * 1024);
  const uri = ctx.bridge.addMedia(doc, 'application/pdf', { expired: true });
  const e = incomingMedia(ctx, { uri, kind: 'file', mime: 'application/pdf', name: 'Rechnung.pdf', size: doc.length });
  const offer = (await message(ctx.a, e)).file;
  const id = Buffer.from(offer.fileId).toString('hex');
  ctx.filesA.download(offer, 30000).catch(() => {});
  const problem = await ctx.a.waitFor((p) => p.$type === 'net-result' && p.id === `file:${id}`, 5000, 'Hinweis „abgelaufen“');
  assert.equal(problem.payload.ok, false);
  assert.equal(problem.payload.error.code, 'media_expired');
  // Nachfordern: gleiches Angebot, das Gateway fragt mit request: true.
  ctx.a.send(ctx.B, { $type: 'net-cmd', id: 'mr1', cmd: 'media_request', args: JSON.stringify({ fileId: id }) });
  const res = await ctx.a.waitFor((p) => p.$type === 'net-result' && p.id === 'mr1', 5000, 'Antwort auf media_request');
  assert.equal(res.payload.ok, true);
  assert.ok(ctx.bridge.mediaGets.some((g) => g.uri === uri && g.request === true));
  assert.ok((await ctx.filesA.download(offer)).equals(doc));
  // Unbekannte Datei: klare Ablehnung.
  ctx.a.send(ctx.B, { $type: 'net-cmd', id: 'mr2', cmd: 'media_request', args: JSON.stringify({ fileId: 'ab'.repeat(16) }) });
  const bad = await ctx.a.waitFor((p) => p.$type === 'net-result' && p.id === 'mr2', 5000);
  assert.equal(bad.payload.ok, false);
  assert.equal(bad.payload.error.code, 'no_such_event');
});

test('Nachfordern, das Handy antwortet erst später: Gateway wartet weiter, ohne Fehler, und meldet das Medium dann allen', async (t) => {
  const ctx = await setup(t, { mediaPhonePollMs: [150, 300], mediaPhoneReupload: true });
  const photo = jpeg(700 * 1024);
  const uri = ctx.bridge.addMedia(photo, 'image/jpeg', { expired: true, phone: 'late' });
  const e = incomingMedia(ctx, { uri, kind: 'file', mime: 'image/jpeg', name: 'image.jpg', size: photo.length });
  const offer = (await message(ctx.a, e)).file;
  const id = Buffer.from(offer.fileId).toString('hex');
  const download = ctx.filesA.download(offer, 30000);
  download.catch(() => {});
  const problem = await ctx.a.waitFor((p) => p.$type === 'net-result' && p.id === `file:${id}`, 5000, 'Hinweis „abgelaufen“');
  assert.equal(problem.payload.error.code, 'media_expired');
  const seen = ctx.a.inbox.length;
  const plain = () => ctx.bridge.mediaGets.filter((g) => g.uri === uri && !g.request).length;
  const plainBefore = plain();
  ctx.a.send(ctx.B, { $type: 'net-cmd', id: 'mw1', cmd: 'media_request', args: JSON.stringify({ fileId: id }) });
  const res = await ctx.a.waitFor((p) => p.$type === 'net-result' && p.id === 'mw1', 5000, 'Antwort auf media_request');
  // Früher: network_error („Bridge gerade nicht erreichbar“) – jetzt angenommen, das Gateway wartet.
  assert.equal(res.payload.ok, true);
  assert.equal(JSON.parse(res.payload.data).state, 'waiting');
  assert.equal(ctx.gw.media.stats().waitingForPhone, 1);
  // Das Gateway fragt in Abständen nach (immer mit request), ohne den Geräten einen Fehler zu melden.
  // (Das Gateway sieht alle 5 s nach – hier schneller von Hand.)
  const poll = setInterval(() => ctx.gw.media.pollPhone(), 50);
  t.after(() => clearInterval(poll));
  await until(() => ctx.bridge.mediaGets.filter((g) => g.uri === uri && g.request).length >= 3, 5000, 'Nachfragen');
  ctx.gw.media.onQuery(ctx.a.key, Buffer.concat([Buffer.from([0, 1]), Buffer.from(offer.fileId)]));
  await wait(100);
  assert.equal(plain(), plainBefore, 'ohne Nachfordern geholt');
  const errors = ctx.a.inbox.slice(seen).filter((i) => i.payload.$type === 'net-result' && i.payload.id === `file:${id}` && !i.payload.ok);
  assert.deepEqual(errors, []);
  // Das Handy antwortet: Das Gateway holt das Medium, meldet „wieder da“ an beide Geräte, das Laden läuft durch.
  ctx.bridge.phoneAnswers(uri);
  const back = await ctx.d1.waitFor((p) => p.$type === 'net-result' && p.id === `file:${id}` && p.ok, 5000, '„wieder da“ an D1');
  assert.equal(JSON.parse(back.payload.data).state, 'ok');
  await ctx.a.waitFor((p) => p.$type === 'net-result' && p.id === `file:${id}` && p.ok, 5000, '„wieder da“ an A');
  assert.ok((await download).equals(photo));
  assert.equal(ctx.gw.media.stats().waitingForPhone, 0);
  assert.ok(ctx.logs.some((l) => /Antwort vom Handy, geholt/.test(l)));
});

test('Nachfordern, das Handy hat es auch nicht mehr: klarer Fehler, kein Warten', async (t) => {
  const ctx = await setup(t, { mediaPhonePollMs: [150], mediaPhoneReupload: true });
  const doc = crypto.randomBytes(700 * 1024);
  const uri = ctx.bridge.addMedia(doc, 'application/pdf', { expired: true, phone: 'gone' });
  const e = incomingMedia(ctx, { uri, kind: 'file', mime: 'application/pdf', name: 'a.pdf', size: doc.length });
  const offer = (await message(ctx.a, e)).file;
  const id = Buffer.from(offer.fileId).toString('hex');
  ctx.filesA.download(offer, 30000).catch(() => {});
  await ctx.a.waitFor((p) => p.$type === 'net-result' && p.id === `file:${id}`, 5000, 'Hinweis „abgelaufen“');
  ctx.a.send(ctx.B, { $type: 'net-cmd', id: 'mg1', cmd: 'media_request', args: JSON.stringify({ fileId: id }) });
  const res = await ctx.a.waitFor((p) => p.$type === 'net-result' && p.id === 'mg1', 5000, 'Antwort auf media_request');
  assert.equal(res.payload.ok, false);
  assert.equal(res.payload.error.code, 'no_such_event');
  assert.equal(ctx.gw.media.stats().waitingForPhone, 0);
});

test('Altes WhatsApp-Medium: „nur noch auf dem Handy“ statt „Beim Handy nachfordern“ – auch wenn das Handy neu verschlüsselt', async (t) => {
  const ctx = await setup(t);
  const photo = jpeg(700 * 1024);
  const uri = ctx.bridge.addMedia(photo, 'image/jpeg', { expired: true, phone: 'rekeyed' });
  const e = incomingMedia(ctx, { uri, kind: 'file', mime: 'image/jpeg', name: 'image.jpg', size: photo.length });
  const offer = (await message(ctx.a, e)).file;
  const id = Buffer.from(offer.fileId).toString('hex');
  ctx.filesA.download(offer, 30000).catch(() => {});
  // Die App zeigt den Knopf nur bei media_expired: Hier kommt ein eigener Code mit Text (ältere Apps: „Nicht geladen: …“).
  const problem = await ctx.a.waitFor((p) => p.$type === 'net-result' && p.id === `file:${id}`, 5000, 'Hinweis');
  assert.equal(problem.payload.ok, false);
  assert.equal(problem.payload.error.code, PHONE_ONLY_CODE);
  assert.equal(problem.payload.error.message, PHONE_ONLY_TEXT);
  assert.equal(problem.payload.error.retryable, false);
  // Fordert ein Gerät trotzdem nach (ältere App), kommt nach dem Neu-Upload dasselbe statt der englischen mautrix-Meldung.
  ctx.a.send(ctx.B, { $type: 'net-cmd', id: 'rk1', cmd: 'media_request', args: JSON.stringify({ fileId: id }) });
  const res = await ctx.a.waitFor((p) => p.$type === 'net-result' && p.id === 'rk1', 5000, 'Antwort auf media_request');
  assert.equal(res.payload.ok, false);
  assert.equal(res.payload.error.code, PHONE_ONLY_CODE);
  assert.equal(ctx.gw.media.stats().waitingForPhone, 0);
  // … ohne das Handy umsonst zu fragen.
  assert.ok(!ctx.bridge.mediaGets.some((g) => g.uri === uri && g.request));
  // Abgelaufene Status (eigene Frist des Gateways) bleiben media_expired.
  assert.deepEqual(ctx.gw.media.shownError({ code: 'media_expired', message: 'Status abgelaufen' }, { expired: true }), { code: 'media_expired', message: 'Status abgelaufen' });
});

test('Warten auf das Handy übersteht einen Neustart und endet nach der Frist mit „nicht mehr auf dem Server“', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gwm-phone-${process.pid}-`));
  try {
    let now = 1_000_000;
    const gets = [];
    const link = { connected: true, title: 'Bridge', request: async (type, body) => {
      gets.push(body);
      throw Object.assign(new Error('Phone did not respond in time'), { code: 'network_error', retryable: true });
    } };
    const problems = [];
    const make = () => new MediaStore({ dir, bridge: () => link, now: () => now, sendFrame: () => true, onProblem: (d, f, err) => problems.push([d, f, err.code]), phonePollMs: [1000], phoneReupload: true });
    let store = make();
    const meta = { fileId: 'cd'.repeat(16), key: 'ef'.repeat(32), name: 'x.jpg', mime: 'image/jpeg', size: 1000, chunkSize: 262144, chunkCount: 1, uri: 'mxc://x/y', bridge: null };
    store.index.data.files[meta.fileId] = { ...meta, state: 'idle', createdAt: now };
    const e = store.entry(meta.fileId);
    store.awaitPhone(e);
    store.flush();
    // Neustart: Die Datei wartet weiter.
    store = make();
    assert.equal(store.stats().waitingForPhone, 1);
    assert.equal(store.entry(meta.fileId).state, 'phone');
    // Frist um: aufgeben, Fragende erfahren „nicht mehr auf dem Server“ (dann wieder „Beim Handy nachfordern“).
    store.interested.set(meta.fileId, new Set(['dev']));
    now += 25 * 3600 * 1000;
    store.pollPhone();
    assert.equal(store.stats().waitingForPhone, 0);
    assert.equal(store.entry(meta.fileId).state, 'expired');
    assert.deepEqual(problems, [['dev', meta.fileId, 'media_expired']]);
    assert.equal(gets.length, 0);
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test('Geräte → Netz: Foto und Sprachnachricht inline, Video als Angebot vom Gerät, Echo mit derselben Datei', async (t) => {
  const ctx = await setup(t);
  // Foto (JPEG aus dem Sendedialog) mit Bildunterschrift und Antwort.
  const photo = jpeg(300 * 1024);
  const m1 = { $type: 'msg', id: 'txn-foto', sentAt: Date.now(), text: 'Schau mal', image: photo, imageWidth: 1600, imageHeight: 1200, replyTo: '$x:bridge.meshup.invalid' };
  ctx.a.send(ctx.B, { $type: 'net-send', chatId: ctx.chatId, txn: m1.id, inner: payload.encodePayload(m1) });
  await until(() => ctx.bridge.sent.some((s) => s.txn === 'txn-foto'), 5000, 'net.send Foto');
  const s1 = ctx.bridge.sent.find((s) => s.txn === 'txn-foto');
  const up1 = ctx.bridge.uploaded.find((u) => u.uri === s1.inner.media.uri);
  assert.ok(up1.bytes.equals(photo));
  assert.equal(up1.mime, 'image/jpeg');
  assert.deepEqual([s1.inner.text, s1.inner.replyTo, s1.inner.media.kind, s1.inner.media.w, s1.inner.media.h, s1.inner.media.size], ['Schau mal', '$x:bridge.meshup.invalid', 'image', 1600, 1200, photo.length]);
  // Echo an D1: das Foto, wie A es geschickt hat.
  const echo1 = await ctx.d1.waitFor((p) => p.$type === 'net-ev' && p.txn === 'txn-foto' && p.fromMe, 5000, 'Echo Foto');
  assert.ok(payload.decodePayload(echo1.payload.inner).image.equals(photo));
  // Sprachnachricht (PTT) mit Wellenform.
  const ogg = Buffer.concat([Buffer.from('OggS'), crypto.randomBytes(20000)]);
  const wave = Buffer.from(Array.from({ length: 64 }, (_, i) => 255 - i * 3));
  const m2 = { $type: 'msg', id: 'txn-voice', sentAt: Date.now(), audio: ogg, audioDurationMs: 4100, waveform: wave };
  ctx.a.send(ctx.B, { $type: 'net-send', chatId: ctx.chatId, txn: m2.id, inner: payload.encodePayload(m2) });
  await until(() => ctx.bridge.sent.some((s) => s.txn === 'txn-voice'), 5000, 'net.send Sprachnachricht');
  const s2 = ctx.bridge.sent.find((s) => s.txn === 'txn-voice');
  assert.deepEqual([s2.inner.media.kind, s2.inner.media.voice, s2.inner.media.mime, s2.inner.media.durationMs], ['audio', true, 'audio/ogg; codecs=opus', 4100]);
  assert.ok(Buffer.from(s2.inner.media.waveform).equals(wave));
  assert.ok(ctx.bridge.uploaded.find((u) => u.uri === s2.inner.media.uri).bytes.equals(ogg));
  // Video 2 MiB als Datei-Angebot: das Gateway lädt es von A (Prüfsummen), dann zur Bridge.
  const video = crypto.randomBytes(2 * 1024 * 1024 + 777);
  const offer = ctx.filesA.offer(video, 'clip.mp4', 'video/mp4', { width: 640, height: 360, durationMs: 9000 });
  const m3 = { $type: 'msg', id: 'txn-video', sentAt: Date.now(), text: 'Video', file: offer };
  ctx.a.send(ctx.B, { $type: 'net-send', chatId: ctx.chatId, txn: m3.id, inner: payload.encodePayload(m3) });
  await until(() => ctx.bridge.sent.some((s) => s.txn === 'txn-video'), 10000, 'net.send Video');
  const s3 = ctx.bridge.sent.find((s) => s.txn === 'txn-video');
  assert.ok(ctx.bridge.uploaded.find((u) => u.uri === s3.inner.media.uri).bytes.equals(video));
  assert.deepEqual([s3.inner.media.kind, s3.inner.media.name, s3.inner.media.mime, s3.inner.media.w, s3.inner.media.durationMs], ['video', 'clip.mp4', 'video/mp4', 640, 9000]);
  assert.ok(ctx.filesA.served >= Math.ceil(video.length / offer.chunkSize));
  // Echo an D1 mit dem Original-Angebot – ladbar aus dem Speicher des Gateways.
  const echo3 = await ctx.d1.waitFor((p) => p.$type === 'net-ev' && p.txn === 'txn-video', 5000, 'Echo Video');
  const echoOffer = payload.decodePayload(echo3.payload.inner).file;
  assert.ok(Buffer.from(echoOffer.fileId).equals(offer.fileId));
  assert.ok((await ctx.filesD1.download(echoOffer)).equals(video));
  // GIF ohne ffmpeg bei der Bridge: als Datei, nicht als Video.
  const gif = Buffer.concat([Buffer.from('GIF89a'), crypto.randomBytes(5000)]);
  const gifOffer = ctx.filesA.offer(gif, 'lustig.gif', 'image/gif');
  const m4 = { $type: 'msg', id: 'txn-gif', sentAt: Date.now(), file: gifOffer };
  ctx.a.send(ctx.B, { $type: 'net-send', chatId: ctx.chatId, txn: m4.id, inner: payload.encodePayload(m4) });
  await until(() => ctx.bridge.sent.some((s) => s.txn === 'txn-gif'), 5000, 'net.send GIF');
  assert.equal(ctx.bridge.sent.find((s) => s.txn === 'txn-gif').inner.media.kind, 'file');
  // „Einmal ansehen“ geht nicht: klare Ablehnung.
  const m5 = { $type: 'msg', id: 'txn-vo', sentAt: Date.now(), viewOnce: { image: photo, width: 10, height: 10 } };
  ctx.a.send(ctx.B, { $type: 'net-send', chatId: ctx.chatId, txn: m5.id, inner: payload.encodePayload(m5) });
  const nack = await ctx.a.waitFor((p) => p.$type === 'net-ack' && p.txn === 'txn-vo', 5000);
  assert.equal(nack.payload.ok, false);
  assert.equal(nack.payload.error.code, 'unsupported');
});

test('Verlauf: nur Angebote (nichts sofort geholt), Fortschritt als NetSync; Profilbild auf Anfrage', async (t) => {
  const ctx = await setup(t, { syncIdleMs: 400 });
  const img = jpeg(100 * 1024);
  const imgUri = ctx.bridge.addMedia(img, 'image/jpeg');
  const events = [
    { network: 'whatsapp', chatId: ctx.chatId, eventId: `$bf1:${SERVER}`, sender: ctx.ghostId, at: Date.now() - 3600000, silent: true, inner: { type: 'msg', text: 'alt' } },
    { network: 'whatsapp', chatId: ctx.chatId, eventId: `$bf2:${SERVER}`, sender: ctx.ghostId, at: Date.now() - 3500000, silent: true, inner: { type: 'msg', media: { uri: imgUri, kind: 'image', mime: 'image/jpeg', size: img.length, w: 10, h: 10 } } },
  ];
  ctx.bridge.emitDurable('net.backfill', { chatId: ctx.chatId, events, forward: true });
  const bf = await ctx.a.waitFor((p) => p.$type === 'net-bf' && p.chatId === ctx.chatId, 5000, 'Verlauf');
  assert.equal(bf.payload.events.length, 2);
  const withImage = payload.decodePayload(bf.payload.events[1].inner);
  assert.ok(withImage.file && !withImage.image, 'im Verlauf als Angebot');
  assert.ok(!ctx.bridge.mediaGets.some((g) => g.uri === imgUri));
  const s1 = await ctx.a.waitFor((p) => p.$type === 'net-sync' && p.active, 5000, 'NetSync aktiv');
  assert.deepEqual([s1.payload.chats, s1.payload.chatsDone, s1.payload.messages], [1, 1, 2]);
  await ctx.a.waitFor((p) => p.$type === 'net-sync' && !p.active, 5000, 'NetSync fertig');
  // Ein Gerät, das (wieder) verbindet, bekommt den Stand – auch „fertig“, falls es das Ende verpasst hat.
  const before = ctx.a.inbox.filter((i) => i.payload.$type === 'net-sync').length;
  ctx.gw.sendSync([ctx.a.key]);
  await until(() => ctx.a.inbox.filter((i) => i.payload.$type === 'net-sync').length > before, 5000, 'NetSync-Stand für ein Gerät');
  assert.equal(ctx.a.inbox.filter((i) => i.payload.$type === 'net-sync').at(-1).payload.active, false);
  // Profilbild: einmal bei der Bridge, danach aus dem Speicher.
  const avatar = jpeg(30000);
  const avatarUri = ctx.bridge.addMedia(avatar, 'image/jpeg');
  for (const id of ['av1', 'av2']) {
    ctx.a.send(ctx.B, { $type: 'net-cmd', id, cmd: 'avatar', args: JSON.stringify({ uri: avatarUri }) });
    const r = await ctx.a.waitFor((p) => p.$type === 'net-result' && p.id === id, 5000, `Profilbild ${id}`);
    const data = JSON.parse(r.payload.data);
    assert.ok(Buffer.from(data.image, 'base64').equals(avatar));
    assert.equal(data.uri, avatarUri);
  }
  assert.equal(ctx.bridge.mediaGets.filter((g) => g.uri === avatarUri).length, 1);
});

test('Medien-Speicher: Block-Verschlüsselung wie die App, Bitfeld wie java.util.BitSet, Grenze und Ablauf', async () => {
  // Bitfeld: Bit i in Byte i/8, niederwertigstes zuerst, ohne Null-Bytes am Ende.
  const bits = new Bits(20);
  [0, 3, 9].forEach((i) => bits.set(i));
  assert.equal(bits.toJava().toString('hex'), '0902');
  assert.equal(bits.firstMissing(), 1);
  assert.ok(new Bits(20, Buffer.from('0902', 'hex')).has(9));
  // ChaCha20-Poly1305 mit Nonce aus dem Blockindex und der Datei-ID als AD (Gegenprobe zu FileTransfers in den Vektoren).
  const key = Buffer.alloc(32, 7);
  const fileId = Buffer.alloc(16, 1);
  const enc = sealChunk(key, fileId, 5, Buffer.from('Hallo'));
  assert.equal(enc.length, 5 + 16);
  assert.equal(openChunk(key, fileId, 5, enc).toString(), 'Hallo');
  assert.throws(() => openChunk(key, fileId, 6, enc));
  assert.equal(chunkSizeFor(1000), 256 * 1024);
  assert.equal(chunkSizeFor(1500 * 1024 * 1024), 384 * 1024);
  assert.equal(chunkSizeFor(2000 * 1024 * 1024), 512 * 1024);
  // Grenze: das am längsten Ungenutzte fliegt, Index bleibt (erneut holbar).
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-media-${process.pid}-`));
  let now = 1_000_000;
  const store = new MediaStore({ dir, bridge: () => null, maxBytes: 600 * 1024, ttlMs: 1000, now: () => now, sendFrame: () => true });
  const o1 = store.offerBytes({ name: 'a.bin', mime: 'application/octet-stream' }, crypto.randomBytes(300 * 1024));
  now += 10;
  const o2 = store.offerBytes({ name: 'b.bin', mime: 'application/octet-stream' }, crypto.randomBytes(300 * 1024));
  const id1 = Buffer.from(o1.fileId).toString('hex');
  const id2 = Buffer.from(o2.fileId).toString('hex');
  assert.ok(o1.hashes.length === 64 && o2.hashes.length === 64);
  assert.equal(store.enforceLimit(), 1);
  assert.equal(store.entry(id1).have, '');
  assert.ok(store.entry(id2).have);
  assert.ok(!fs.existsSync(store.blobPath(id1)));
  // Ablauf ohne Abruf.
  now += 5000;
  assert.ok(store.sweep() >= 1);
  assert.equal(store.entry(id2).have, '');
  assert.ok(store.entry(id1), 'Index-Eintrag bleibt für erneutes Holen');
  store.flush();
  fs.rmSync(dir, { recursive: true, force: true });
});

test('Vergessenes Angebot: media_restore stellt es mit der Adresse der Bridge wieder her, danach ladbar', async (t) => {
  const ctx = await setup(t);
  const doc = crypto.randomBytes(900 * 1024);
  const uri = ctx.bridge.addMedia(doc, 'image/jpeg');
  const e = incomingMedia(ctx, { uri, kind: 'file', mime: 'image/jpeg', name: 'image.jpg', size: doc.length });
  const offer = (await message(ctx.a, e)).file;
  const id = Buffer.from(offer.fileId).toString('hex');
  const args = { fileId: id, chatId: ctx.chatId, eventId: e, key: Buffer.from(offer.key).toString('hex'), size: offer.size, chunkSize: offer.chunkSize, name: offer.name, mime: offer.mime };
  const restore = async (replyId, a = args) => {
    ctx.a.send(ctx.B, { $type: 'net-cmd', id: replyId, cmd: 'media_restore', args: JSON.stringify(a) });
    return (await ctx.a.waitFor((p) => p.$type === 'net-result' && p.id === replyId, 5000, `Antwort ${replyId}`)).payload;
  };
  const locates = [];
  ctx.bridge.commands = {
    media_locate: (a) => {
      locates.push(a);
      return a.eventId === e ? { uri, mime: 'image/jpeg', size: doc.length } : { error: { code: 'no_such_event', message: 'unbekannt' } };
    },
  };
  // Solange das Gateway die Datei kennt: nichts zu tun, die Bridge wird nicht gefragt.
  let r = await restore('r0');
  assert.deepEqual([r.ok, JSON.parse(r.data).state], [true, 'known']);
  // Wie vor der Ablage: Der Eintrag ist ersatzlos aus dem Index gefallen.
  delete ctx.gw.media.index.data.files[id];
  assert.equal(ctx.gw.media.entry(id), null);
  // Eine Bridge ohne medialocate.v1 kann es nicht.
  r = await restore('r1');
  assert.deepEqual([r.ok, r.error.code], [false, 'unsupported']);
  ctx.bridge.features.push('medialocate.v1');
  ctx.bridge.client.destroy();
  await until(() => ctx.gw.bridge.connected && ctx.gw.bridge.has('medialocate.v1'), 5000, 'Bridge mit medialocate.v1');
  // Falsche Angaben: unbekannter Chat, unbekannte Nachricht, Schlüssel fehlt, Blockgröße passt nicht.
  assert.equal((await restore('r2', { ...args, chatId: '!fremd:x' })).error.code, 'no_such_event');
  assert.equal((await restore('r3', { ...args, eventId: '$anders:x' })).error.code, 'no_such_event');
  assert.equal((await restore('r4', { ...args, key: 'zz' })).error.code, 'bad_request');
  assert.equal((await restore('r5', { ...args, chunkSize: 4096 })).error.code, 'bad_request');
  assert.equal(ctx.gw.media.entry(id), null);
  // Wiederherstellen: gleiche Datei-ID, gleicher Schlüssel – das Gerät lädt mit seinem alten Angebot.
  r = await restore('r6');
  assert.deepEqual([r.ok, JSON.parse(r.data).state], [true, 'restored']);
  assert.deepEqual({ ...locates.at(-1) }, { chatId: ctx.chatId, eventId: e });
  assert.ok((await ctx.filesA.download(offer)).equals(doc));
  // Das Zweitgerät bekommt es aus dem Speicher.
  assert.ok((await ctx.filesD1.download(offer)).equals(doc));
});

test('Ablage: was aus dem Index fällt, kommt bei der nächsten Frage zurück – auch nach einem Neustart', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-archive-${process.pid}-`));
  const DAY = 24 * 3600 * 1000;
  let now = 1_000_000;
  const open = () => new MediaStore({ dir, bridge: () => null, now: () => now, sendFrame: () => true });
  let store = open();
  const meta = (n) => ({ uri: `mxc://x/d${n}`, name: `Bild ${n} „ä“.jpg`, mime: 'image/jpeg', size: 300_000 + n, width: 640, height: 480, chatId: '!c:x', eventId: `$e${n}:x`, bridge: 'main' });
  const ids = [1, 2, 3].map((n) => Buffer.from(store.offerRemote(meta(n)).fileId).toString('hex'));
  const story = Buffer.from(store.offerRemote({ ...meta(9), expiresAt: now + DAY }).fileId).toString('hex');
  const before = ids.map((id) => ({ ...store.entry(id) }));
  now += 31 * DAY;
  store.sweep();
  assert.deepEqual(Object.keys(store.index.data.files), [], 'Index leer');
  assert.equal(store.stats().archived, 3, 'Status kommen nicht in die Ablage');
  // Zurück aus der Ablage: Schlüssel, Adresse und Maße wie zuvor, bereit zum Holen.
  const back = store.entry(ids[1]);
  for (const k of ['fileId', 'key', 'uri', 'name', 'mime', 'size', 'chunkSize', 'chunkCount', 'width', 'height', 'chatId', 'eventId', 'bridge']) assert.equal(back[k], before[1][k], k);
  assert.deepEqual([back.state, back.have, back.lastUsed], ['idle', '', now]);
  assert.equal(store.entry(story), null);
  assert.equal(store.entry('ab'.repeat(16)), null);
  // Erneut ungenutzt: fällt wieder heraus, ohne zweite Zeile in der Ablage.
  const size = fs.statSync(path.join(dir, 'archive.jsonl')).size;
  now += 31 * DAY;
  store.sweep();
  assert.equal(fs.statSync(path.join(dir, 'archive.jsonl')).size, size);
  store.flush();
  // Neustart, dazu eine beim Absturz abgeschnittene Zeile am Ende: Die übrigen Einträge bleiben lesbar, Neues passt dahinter.
  fs.appendFileSync(path.join(dir, 'archive.jsonl'), '{"fileId":"' + 'cd'.repeat(16) + '","key":"12');
  store = open();
  assert.equal(store.stats().archived, 3);
  assert.equal(store.entry(ids[0]).uri, 'mxc://x/d1');
  assert.equal(store.entry('cd'.repeat(16)), null);
  const later = Buffer.from(store.offerRemote(meta(4)).fileId).toString('hex');
  now += 31 * DAY;
  store.sweep();
  store.flush();
  store = open();
  assert.equal(store.entry(later).uri, 'mxc://x/d4');
  assert.equal(store.entry(ids[2]).eventId, '$e3:x');
  store.flush();
  fs.rmSync(dir, { recursive: true, force: true });
});
