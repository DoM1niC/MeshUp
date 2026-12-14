'use strict';

/**
 * Ein- und Ausgabe des Gateways (Optimierungen): Medien werden beim Eintreffen geholt, gleichzeitig und trotzdem der Reihe
 * nach zugestellt; Medien ohne Größe blockweise auf die Platte mit Grenze (media.get max, auch bei einer älteren Bridge);
 * Vorschaubilder im Verlauf höchstens vier gleichzeitig; zu große Profilbilder nicht gemerkt; media.json, interested,
 * hängende Uploads, Upload ohne Klartext auf der Platte.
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
const { MediaStore, MediaError, sealChunk, chunkSizeFor, AVATAR_MAX } = require('../src/gateway/media');
const { FrameType } = require('../src/mesh/securelink');
const { FakeBridge, SERVER } = require('./fake-bridge');
const { SimDevice, signedList, APP_FEATURES, NETWORKS } = require('./sim-device');
const { SimFiles } = require('./sim-files');

const wait = (ms) => new Promise((r) => setTimeout(r, ms));
const DAY = 24 * 3600 * 1000;

async function until(cond, timeoutMs = 5000, what = 'Bedingung') {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (await cond()) return;
    await wait(20);
  }
  throw new Error(`${what} nicht erfüllt`);
}

let seq = 0;
function tmp(t, name = 'gwio') {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-${name}-${process.pid}-${seq++}-`));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  return dir;
}

/** Gateway mit Bridge und einem gekoppelten Gerät A (Net*-Payloads) samt DM-Chat. */
async function setup(t, extra = {}) {
  const dir = tmp(t);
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
  const v1 = signedList(aKeys, 1, []);
  const a = new SimDevice({ keys: aKeys, name: 'A', features: APP_FEATURES | NETWORKS, list: v1, listVersion: 1 });
  await a.connectRelay(port, [B]);
  a.connectTo(B);
  await a.waitLink();
  await until(() => gw.peers.hasSession(a.key), 3000, 'Sitzung');
  const secret = Buffer.from(gw.startPairing().bridge.match(/s=([A-Za-z0-9_-]+)/)[1], 'base64url');
  a.send(B, { $type: 'net-pair', secret, name: 'A' });
  await a.waitFor((p) => p.$type === 'net-result' && p.id === 'net-pair' && p.ok, 4000, 'Kopplung');
  const { chatId, ghostId } = bridge.setupDm();
  await until(() => gw.state.data.chats[chatId], 3000, 'Chat im Spiegel');
  t.after(async () => {
    a.close();
    await gw.stop();
    bridge.close();
    relay.close();
  });
  return { dir, gw, bridge, B, a, chatId, ghostId, logs, files: new SimFiles(a) };
}

function incomingMedia(ctx, media, extra = {}) {
  const eventId = `$${crypto.randomBytes(12).toString('base64url')}:${SERVER}`;
  ctx.bridge.emitDurable('net.event', { network: 'whatsapp', chatId: ctx.chatId, eventId, sender: ctx.ghostId, at: Date.now(), inner: { type: 'msg', media, ...extra } });
  return eventId;
}

async function message(device, eventId, timeoutMs = 6000) {
  const got = await device.waitFor((p) => p.$type === 'net-ev' && p.eventId === eventId, timeoutMs, `Ereignis ${eventId.slice(0, 8)}`);
  return payload.decodePayload(got.payload.inner);
}

const jpeg = (n) => Buffer.concat([Buffer.from([0xff, 0xd8, 0xff, 0xe0]), crypto.randomBytes(n - 6), Buffer.from([0xff, 0xd9])]);

test('Medien beim Eintreffen holen: langsame Abrufe überlappen, zugestellt wird trotzdem der Reihe nach', async (t) => {
  const ctx = await setup(t);
  const imgs = [jpeg(50 * 1024), jpeg(60 * 1024), jpeg(70 * 1024)];
  const uris = imgs.map((img) => ctx.bridge.addMedia(img, 'image/jpeg', { delayMs: 700 }));
  const order = [];
  ctx.a.on('payload', (i) => i.payload.$type === 'net-ev' && order.push(i.payload.eventId));
  const started = Date.now();
  const ids = imgs.map((img, i) => incomingMedia(ctx, { uri: uris[i], kind: 'image', mime: 'image/jpeg', size: img.length, w: 10, h: 10 }));
  // Dazwischen eine Textnachricht: Sie wartet auf das Bild davor, nicht auf alle.
  const text = ctx.bridge.incoming(ctx.chatId, ctx.ghostId, 'nach den Bildern');
  for (const [i, id] of ids.entries()) assert.ok((await message(ctx.a, id)).image.equals(imgs[i]));
  await ctx.a.waitFor((p) => p.$type === 'net-ev' && p.eventId === text, 4000, 'Text');
  const took = Date.now() - started;
  assert.ok(took < 1800, `nacheinander wären es ≥ 2,1 s, gebraucht ${took} ms`);
  assert.ok(ctx.bridge.maxActiveGets >= 2, 'Abrufe liefen gleichzeitig');
  assert.deepEqual(order.filter((e) => [...ids, text].includes(e)), [...ids, text], 'Reihenfolge wie bei der Bridge');
});

test('Höchstens LOOKAHEAD Nachrichten voraus: viele langsame Medien belasten die Bridge nicht unbegrenzt', async (t) => {
  const ctx = await setup(t);
  const img = jpeg(20 * 1024);
  const ids = [];
  for (let i = 0; i < 14; i++) {
    const uri = ctx.bridge.addMedia(img, 'image/jpeg', { delayMs: 150 });
    ids.push(incomingMedia(ctx, { uri, kind: 'image', mime: 'image/jpeg', size: img.length }));
  }
  for (const id of ids) await message(ctx.a, id, 10000);
  assert.ok(ctx.bridge.maxActiveGets <= 6, `gleichzeitig ${ctx.bridge.maxActiveGets}`);
  assert.ok(ctx.bridge.maxActiveGets >= 3);
});

test('Medium ohne Größe: blockweise auf die Platte, mit Prüfsummen – bis zur Grenze; darüber Abbruch (auch bei älterer Bridge)', async (t) => {
  const ctx = await setup(t, { unknownSizeMax: 1024 * 1024 });
  // 700 KiB Video ohne Größe, Vorschaubild gleichzeitig.
  const video = crypto.randomBytes(700 * 1024 + 123);
  const thumb = jpeg(3000);
  const thumbUri = ctx.bridge.addMedia(thumb, 'image/jpeg', { delayMs: 300 });
  const vidUri = ctx.bridge.addMedia(video, 'video/mp4', { noSize: true, delayMs: 300 });
  const started = Date.now();
  const e1 = incomingMedia(ctx, { uri: vidUri, kind: 'video', mime: 'video/mp4', name: 'clip.mp4', thumb: thumbUri });
  const m1 = await message(ctx.a, e1);
  assert.ok(Date.now() - started < 1500, 'Vorschaubild und Medium gleichzeitig');
  const offer = m1.file;
  assert.equal(offer.size, video.length);
  assert.equal(offer.hashes.length, Math.ceil(video.length / offer.chunkSize) * 32, 'mit Prüfsummen');
  assert.ok(offer.thumbnail.equals(thumb));
  assert.equal(ctx.bridge.mediaGets.find((g) => g.uri === vidUri).max, 1024 * 1024, 'Grenze an die Bridge');
  assert.ok((await ctx.files.download(offer)).equals(video));
  // Zu groß, die Bridge kennt max: too_large, nichts gestreamt – Beschreibung statt Angebot, kein Blob übrig.
  const blobs = () => fs.readdirSync(path.join(ctx.dir, 'gw', 'media', 'blobs')).length;
  const before = blobs();
  const big = crypto.randomBytes(1300 * 1024);
  const bigUri = ctx.bridge.addMedia(big, 'video/mp4', { noSize: true });
  const e2 = incomingMedia(ctx, { uri: bigUri, kind: 'video', mime: 'video/mp4', name: 'gross.mp4' });
  assert.equal((await message(ctx.a, e2)).file, null);
  assert.ok(ctx.logs.some((l) => l.includes('ohne Größe nicht geholt') && l.includes('too_large')));
  // Ältere Bridge (überliest max, streamt alles): Das Gateway hört nach der Grenze auf.
  ctx.bridge.knowsMax = false;
  const e3 = incomingMedia(ctx, { uri: bigUri, kind: 'video', mime: 'video/mp4', name: 'gross.mp4' });
  assert.equal((await message(ctx.a, e3)).file, null);
  assert.equal(blobs(), before, 'kein halber Blob übrig');
  assert.equal(ctx.gw.bridge.pending.size, 0, 'Anfrage abgemeldet');
});

test('Verlauf: Vorschaubilder gleichzeitig, aber höchstens vier', async (t) => {
  const ctx = await setup(t, { syncIdleMs: 300 });
  const events = [];
  for (let i = 0; i < 9; i++) {
    const thumb = jpeg(2000 + i);
    events.push({
      network: 'whatsapp',
      chatId: ctx.chatId,
      eventId: `$bfio${i}:${SERVER}`,
      sender: ctx.ghostId,
      at: Date.now() - 3600000 + i,
      silent: true,
      inner: { type: 'msg', media: { uri: `mxc://${SERVER}/nie${i}`, kind: 'video', mime: 'video/mp4', size: 5_000_000, thumb: ctx.bridge.addMedia(thumb, 'image/jpeg', { delayMs: 200 }) } },
    });
  }
  const started = Date.now();
  ctx.bridge.emitDurable('net.backfill', { chatId: ctx.chatId, events, forward: true });
  const bf = await ctx.a.waitFor((p) => p.$type === 'net-bf' && p.chatId === ctx.chatId, 6000, 'Verlauf');
  assert.equal(bf.payload.events.length, 9);
  for (const e of bf.payload.events) assert.ok(payload.decodePayload(e.inner).file.thumbnail?.length > 0);
  assert.ok(Date.now() - started < 1500, 'nicht nacheinander (9 × 200 ms)');
  assert.ok(ctx.bridge.maxActiveGets <= 4 && ctx.bridge.maxActiveGets >= 2, `gleichzeitig ${ctx.bridge.maxActiveGets}`);
  // Mehrere Verläufe hintereinander: höchstens einer voraus – es bleibt bei vier gleichzeitig.
  const more = ['$bfx', '$bfy', '$bfz'].map((p, k) =>
    events.map((e, i) => ({ ...e, eventId: `${p}${i}:${SERVER}`, inner: { ...e.inner, media: { ...e.inner.media, thumb: ctx.bridge.addMedia(jpeg(2100 + 10 * k + i), 'image/jpeg', { delayMs: 100 }) } } })),
  );
  for (const evs of more) ctx.bridge.emitDurable('net.backfill', { chatId: ctx.chatId, events: evs, forward: true });
  await ctx.a.waitFor((p) => p.$type === 'net-bf' && p.events.some((e) => e.eventId === `$bfz8:${SERVER}`), 8000, 'letzter Verlauf');
  assert.ok(ctx.bridge.maxActiveGets <= 4, `gleichzeitig ${ctx.bridge.maxActiveGets}`);
});

test('Profilbild zu groß: too_large, nicht gemerkt, eine Weile nicht erneut geholt', async (t) => {
  const ctx = await setup(t);
  const big = jpeg(AVATAR_MAX + 1024);
  const uri = ctx.bridge.addMedia(big, 'image/jpeg');
  for (const id of ['av1', 'av2']) {
    ctx.a.send(ctx.B, { $type: 'net-cmd', id, cmd: 'avatar', args: JSON.stringify({ uri }) });
    const r = await ctx.a.waitFor((p) => p.$type === 'net-result' && p.id === id, 5000, id);
    assert.equal(r.payload.ok, false);
    assert.equal(r.payload.error.code, 'too_large');
  }
  assert.equal(ctx.bridge.mediaGets.filter((g) => g.uri === uri).length, 1, 'zweites Mal nicht bei der Bridge');
  assert.equal(Object.keys(ctx.gw.media.index.data.avatars).length, 0);
  // Gerade noch erlaubt: passt in einen Umschlag.
  const ok = jpeg(AVATAR_MAX);
  const okUri = ctx.bridge.addMedia(ok, 'image/jpeg');
  ctx.a.send(ctx.B, { $type: 'net-cmd', id: 'av3', cmd: 'avatar', args: JSON.stringify({ uri: okUri }) });
  const r = await ctx.a.waitFor((p) => p.$type === 'net-result' && p.id === 'av3', 5000, 'av3');
  assert.equal(r.payload.ok, true);
  assert.ok(Buffer.from(JSON.parse(r.payload.data).image, 'base64').equals(ok));
  // Aus einer früheren Version zu groß gemerkt: fliegt raus statt immer wieder zu scheitern.
  const k = Object.keys(ctx.gw.media.index.data.avatars)[0];
  ctx.gw.media.index.data.avatars[k].size = AVATAR_MAX + 1;
  ctx.a.send(ctx.B, { $type: 'net-cmd', id: 'av4', cmd: 'avatar', args: JSON.stringify({ uri: okUri }) });
  await ctx.a.waitFor((p) => p.$type === 'net-result' && p.id === 'av4', 5000, 'av4');
  assert.equal(ctx.gw.media.index.data.avatars[k].size, ok.length, 'neu geholt');
});

test('media.json: „zuletzt benutzt“ nur im Speicher, alle zehn Minuten gesichert; interested wird geleert', async (t) => {
  const ctx = await setup(t);
  const doc = crypto.randomBytes(900 * 1024);
  const uri = ctx.bridge.addMedia(doc, 'application/pdf');
  const offer = (await message(ctx.a, incomingMedia(ctx, { uri, kind: 'file', mime: 'application/pdf', name: 'a.pdf', size: doc.length }))).file;
  const id = Buffer.from(offer.fileId).toString('hex');
  assert.ok((await ctx.files.download(offer)).equals(doc));
  const media = ctx.gw.media;
  await until(() => !media.fetching.size, 2000, 'Abruf fertig');
  assert.equal(media.interested.has(id), false, 'fertig: niemand mehr in der Liste');
  media.flush();
  // Erneut gefragt: lastUsed ändert sich im Speicher, media.json wird nicht eigens geschrieben.
  const file = path.join(ctx.dir, 'gw', 'media', 'media.json');
  const before = fs.readFileSync(file, 'utf8');
  const body = Buffer.alloc(18);
  body.writeUInt16BE(1, 0);
  Buffer.from(id, 'hex').copy(body, 2);
  const usedBefore = media.entry(id).lastUsed;
  await wait(5);
  media.onQuery(ctx.a.key, body);
  assert.ok(!media.index.timer, 'kein Schreiben geplant');
  assert.equal(fs.readFileSync(file, 'utf8'), before);
  assert.ok(media.entry(id).lastUsed > usedBefore);
  media.sweep();
  assert.notEqual(fs.readFileSync(file, 'utf8'), before, 'mit dem Aufräumen gesichert');
  // Leere Sets nach dem Trennen weg.
  media.interested.set('ff'.repeat(16), new Set([ctx.a.key]));
  media.onSessionClosed(ctx.a.key);
  assert.equal(media.interested.size, 0);
});

/** MediaStore ohne Bridge, mit eigener Uhr und Frames in eine Liste. */
function store(t, extra = {}) {
  const dir = tmp(t, 'mstore');
  const clock = { t: 10 * DAY };
  const frames = [];
  const s = new MediaStore({ dir, bridge: () => null, now: () => clock.t, sendFrame: (device, type, body) => frames.push({ device, type, body }) || true, ...extra });
  return { dir, clock, frames, s };
}

/** Datei-Angebot wie die App (Blöcke verschlüsselt, Prüfsummen). */
function appOffer(bytes) {
  const fileId = crypto.randomBytes(16);
  const key = crypto.randomBytes(32);
  const chunkSize = chunkSizeFor(bytes.length);
  const chunks = [];
  for (let i = 0; i * chunkSize < bytes.length; i++) chunks.push(sealChunk(key, fileId, i, bytes.subarray(i * chunkSize, (i + 1) * chunkSize)));
  const hashes = Buffer.concat(chunks.map((c) => crypto.createHash('sha256').update(c).digest()));
  return { offer: { fileId, key, name: 'x.bin', mime: 'application/octet-stream', size: bytes.length, chunkSize, hashes }, chunks };
}

function chunkFrame(offer, i, enc) {
  const body = Buffer.alloc(20 + enc.length);
  Buffer.from(offer.fileId).copy(body, 0);
  body.writeInt32BE(i, 16);
  enc.copy(body, 20);
  return body;
}

test('Upload vom Gerät: blockweise entschlüsselt gelesen, kein Klartext auf der Platte', async (t) => {
  const { dir, s } = store(t);
  fs.mkdirSync(path.join(dir, 'plain'), { recursive: true });
  fs.writeFileSync(path.join(dir, 'plain', 'rest-von-frueher'), 'x');
  const s2 = new MediaStore({ dir, bridge: () => null, sendFrame: () => true });
  assert.ok(!fs.existsSync(path.join(dir, 'plain')), 'Reste früherer Versionen weg');
  const bytes = crypto.randomBytes(600 * 1024 + 7);
  const { offer, chunks } = appOffer(bytes);
  const p = s2.receiveOffer('dev', offer);
  chunks.forEach((c, i) => s2.onChunk('dev', chunkFrame(offer, i, c)));
  const got = await p;
  assert.equal(got.size, bytes.length);
  const parts = [];
  for await (const c of got.chunks()) parts.push(c);
  assert.ok(Buffer.concat(parts).equals(bytes));
  assert.ok(!fs.existsSync(path.join(dir, 'plain')));
  // Bis releaseUpload bleibt der Blob (nicht verdrängt).
  s2.maxBytes = 1;
  assert.equal(s2.enforceLimit(), 0);
  s2.releaseUpload(got.fileId);
  assert.equal(s2.enforceLimit(), 1);
  s.flush();
  s2.flush();
});

test('Hängender Upload: nach 10 min ohne Block (verbunden) bzw. nach der Frist scheitert er sauber', async (t) => {
  let online = true;
  const { clock, frames, s } = store(t, { connected: () => online });
  const bytes = crypto.randomBytes(300 * 1024);
  const { offer, chunks } = appOffer(bytes);
  const p = s.receiveOffer('dev', offer, { deadline: clock.t + DAY });
  s.onChunk('dev', chunkFrame(offer, 0, chunks[0]));
  // Gerät schläft: Stille zählt nicht.
  online = false;
  clock.t += 30 * 60 * 1000;
  s.tick();
  assert.equal(s.uploads.size, 1, 'ohne Verbindung wird gewartet');
  // Wieder da, aber es kommt nichts: Nachfragen, nach 10 min aufgeben.
  online = true;
  clock.t += 25 * 1000;
  s.tick();
  assert.ok(frames.some((f) => f.type === FrameType.FILE_QUERY), 'neu angefragt');
  clock.t += 10 * 60 * 1000;
  s.tick();
  await assert.rejects(p, (err) => err instanceof MediaError && err.code === 'timeout' && !err.retryable);
  assert.equal(s.uploads.size, 0);
  assert.equal(s.entry(Buffer.from(offer.fileId).toString('hex')), null, 'halber Blob weg');
  // Frist der Sendung: auch ohne Verbindung.
  const second = appOffer(crypto.randomBytes(1000));
  online = false;
  const p2 = s.receiveOffer('dev', second.offer, { deadline: clock.t + 1000 });
  clock.t += 2000;
  s.tick();
  await assert.rejects(p2, /rechtzeitig/);
  s.flush();
});

test('Index: Einträge ohne Blob nach 30 Tagen ohne Nutzung in die Ablage, mit Blob nach Ablauf erst den Blob', (t) => {
  const { clock, s } = store(t);
  const never = s.offerRemote({ uri: `mxc://${SERVER}/x`, name: 'v.mp4', mime: 'video/mp4', size: 5000 });
  const kept = s.offerBytes({ name: 'a.bin' }, crypto.randomBytes(1000));
  const idNever = Buffer.from(never.fileId).toString('hex');
  const idKept = Buffer.from(kept.fileId).toString('hex');
  clock.t += 20 * DAY;
  s.sweep();
  assert.ok(s.entry(idNever), 'nach 20 Tagen noch da');
  assert.equal(s.entry(idKept).have, '', 'Blob nach 14 Tagen weg, Eintrag bleibt');
  clock.t += 11 * DAY;
  s.sweep();
  assert.equal(s.index.data.files[idNever], undefined, 'nach 31 Tagen ohne Blob aus dem Index');
  assert.equal(s.index.data.files[idKept], undefined);
  // Verloren ist nur, was sich nicht wieder holen lässt (ohne Adresse); das Angebot der Bridge kommt aus der Ablage zurück.
  assert.equal(s.entry(idKept), null);
  assert.equal(s.entry(idNever).uri, `mxc://${SERVER}/x`);
  s.flush();
});
