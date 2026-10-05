'use strict';

/**
 * Linkvorschau an Text-Status (Bridge-Link 1.10, statuspreview.v1): NetContent.preview im Status-Chat ⇄ Payload.Story.link,
 * das Vorschaubild per media.get bzw. media.put wie an Nachrichten (preview.v1) – Übersetzung, dieselben Bytes wie in der
 * App (Kotlin-Vektor) und der Weg durch das Gateway mit simulierter Bridge (fake-bridge.js) und App (sim-device.js).
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { KeyPair } = require('../src/noise');
const { Relay } = require('../src/relay');
const { Gateway } = require('../src/gateway/gateway');
const translate = require('../src/gateway/translate');
const payload = require('../src/mesh/payload');
const { FakeBridge, SERVER } = require('./fake-bridge');
const { SimDevice, signedList, APP_FEATURES, NETWORKS } = require('./sim-device');

const wait = (ms) => new Promise((r) => setTimeout(r, ms));
const DAY = 24 * 3600 * 1000;
const STORY = translate.STORY_KIND;
/** Ein „JPEG“ (Kennung reicht dem Gateway). */
const JPEG = Buffer.concat([Buffer.from([0xff, 0xd8, 0xff, 0xe0]), Buffer.alloc(2000, 7)]);

async function until(cond, timeoutMs = 4000, what = 'Bedingung') {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (await cond()) return;
    await wait(20);
  }
  throw new Error(`${what} nicht erfüllt`);
}

test('NetContent.preview am Text-Status → Payload.Story.link: mit Bild, Grenzen, nicht an Fotos und Videos', () => {
  const ev = { eventId: '$st:x', at: 5, chatId: '!s:x' };
  const pv = { url: 'https://heise.de/news/x', title: ' Neuigkeit ', description: 'Kurz\nerklärt', image: 'mxc://b/u1', w: 400, h: 225 };
  const s = translate.contentToPayload({ ...ev, inner: { type: 'story', text: 'Lies das: heise.de/news/x', background: 0xff1f7a72, preview: pv } }, null, { previewImage: JPEG }).inner;
  assert.deepEqual([s.$type, s.kind, s.text], ['story', STORY.TEXT, 'Lies das: heise.de/news/x']);
  assert.deepEqual(s.link, { url: 'https://heise.de/news/x', title: 'Neuigkeit', description: 'Kurz erklärt', image: JPEG });
  // So kommt es in der App an (Payload.Story.link).
  const back = payload.decodePayload(payload.encodePayload(s));
  assert.deepEqual([back.link.url, back.link.title, Buffer.from(back.link.image).equals(JPEG)], ['https://heise.de/news/x', 'Neuigkeit', true]);
  // Bild nicht geholt: Titel und Beschreibung bleiben; kein http(s) bzw. ohne Inhalt: keine Vorschau.
  assert.deepEqual(translate.contentToPayload({ ...ev, inner: { type: 'story', text: 'x', preview: pv } }).inner.link, { url: pv.url, title: 'Neuigkeit', description: 'Kurz erklärt' });
  assert.equal(translate.contentToPayload({ ...ev, inner: { type: 'story', text: 'x', preview: { url: 'javascript:x', title: 'X' } } }).inner.link, undefined);
  assert.equal(translate.contentToPayload({ ...ev, inner: { type: 'story', text: 'x', preview: { url: 'https://a.de' } } }).inner.link, undefined);
  // Nur an Text-Status: ein Foto mit Bildunterschrift bekommt keine.
  const media = { uri: 'mxc://b/d1', kind: 'image', mime: 'image/jpeg' };
  const photo = translate.contentToPayload({ ...ev, inner: { type: 'story', text: 'a.de', media, preview: pv } }, { image: JPEG }, { previewImage: JPEG }).inner;
  assert.deepEqual([photo.kind, photo.link], [STORY.IMAGE, undefined]);
});

test('Payload.Story.link → NetContent.preview: nur mit statuspreview.v1, Link muss im Text stehen, nur Text-Status', () => {
  const link = { url: 'https://3dns.eu', title: '3DNS', description: 'Dienste', image: JPEG };
  const p = { $type: 'story', id: 's', sentAt: 1, kind: STORY.TEXT, text: 'Neu: 3DNS.eu', background: 0xff0078d4 | 0, expiresInMs: DAY, link };
  assert.deepEqual(translate.payloadToContent(p, null, { statusPreview: true, previewImage: 'mxc://b/u2' }), {
    type: 'story', text: 'Neu: 3DNS.eu', background: 0xff0078d4, textColor: 0xffffffff, preview: { url: 'https://3dns.eu', title: '3DNS', description: 'Dienste', image: 'mxc://b/u2' },
  });
  // Bild nicht hochgeladen: ohne Bild. Bridge ohne statuspreview.v1 (auch mit preview.v1): gar keine.
  assert.deepEqual(translate.payloadToContent(p, null, { statusPreview: true }).preview, { url: 'https://3dns.eu', title: '3DNS', description: 'Dienste' });
  assert.equal(translate.payloadToContent(p, null, { preview: true }).preview, undefined);
  assert.equal(translate.payloadToContent(p).preview, undefined);
  // Link nicht im Text: keine.
  assert.equal(translate.payloadToContent({ ...p, text: 'anders' }, null, { statusPreview: true }).preview, undefined);
  // Foto-Status mit Bildunterschrift: keine.
  const uploaded = { uri: 'mxc://b/u3', kind: 'image', mime: 'image/jpeg', size: 10 };
  assert.equal(translate.payloadToContent({ ...p, kind: STORY.IMAGE, image: JPEG }, uploaded, { statusPreview: true, previewImage: 'mxc://b/u2' }).preview, undefined);
});

test('Wie die App: Text-Status mit Linkvorschau Byte für Byte wie Payload.kt (Kotlin-Vektor)', () => {
  const K = require('./vectors/kotlin.json');
  const ev = payload.decodePayload(Buffer.from(K.payloads.find((v) => v.name === 'net-ev-story-preview').hex, 'hex'));
  const inner = payload.decodePayload(ev.inner);
  const image = Buffer.from(inner.link.image);
  const built = translate.contentToPayload(
    { eventId: ev.eventId, at: ev.at, inner: { type: 'story', text: 'Neu: 3dns.eu', background: 0xff1f7a72, textColor: 0xffffffff, preview: { url: 'https://3dns.eu', title: '3DNS', description: 'Dienste aus Pirna', image: 'mxc://b/u' } } },
    null,
    { previewImage: image },
  ).inner;
  assert.equal(payload.encodePayload(built).toString('hex'), Buffer.from(ev.inner).toString('hex'));
});

async function setup(t, { statusPreview = true } = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gw-stpv-${process.pid}-`));
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const socketPath = path.join(dir, 'link.sock');
  const bridge = new FakeBridge({ socketPath });
  bridge.features.push('status.v1', 'preview.v1');
  if (statusPreview) bridge.features.push('statuspreview.v1');
  bridge.caps = { ffmpeg: false, statusReceive: true, statusSend: true };
  await bridge.listen();
  const gw = new Gateway({ dataDir: path.join(dir, 'gw'), nodes: [`127.0.0.1:${port}`], bridgeSocket: socketPath, name: 'Test-Bridge', compat: false, wakeInsecure: true, log: () => {} });
  await gw.start();
  const devices = [];
  t.after(async () => {
    for (const d of devices) d.close();
    await gw.stop();
    bridge.close();
    relay.close();
    fs.rmSync(dir, { recursive: true, force: true });
  });
  await until(() => gw.bridge.connected, 3000, 'Bridge-Link');
  const { ghostId } = bridge.setupDm();
  const { chatId: statusId } = bridge.setupStatus();
  const aKeys = KeyPair.generate();
  const a = new SimDevice({ keys: aKeys, name: 'A', features: APP_FEATURES | NETWORKS, list: signedList(aKeys, 1, [{ keys: KeyPair.generate() }]), listVersion: 1 });
  devices.push(a);
  await a.connectRelay(port, [gw.myKey]);
  a.connectTo(gw.myKey);
  await a.waitLink();
  const r = gw.startPairing();
  a.send(gw.myKey, { $type: 'net-pair', secret: Buffer.from(r.bridge.match(/s=([A-Za-z0-9_-]+)/)[1], 'base64url'), name: 'A' });
  await a.waitFor((p) => p.$type === 'net-result' && p.id === 'net-pair' && p.ok, 4000, 'Kopplung');
  const hello = (await a.waitFor((p) => p.$type === 'net-hello')).payload;
  await until(() => gw.state.data.chats[statusId], 3000, 'Status-Chat im Spiegel');
  return { gw, bridge, a, statusId, ghostId, hello };
}

test('Durch das Gateway: Status mit Vorschau aus WhatsApp samt Bild an die App, eigener mit hochgeladenem Bild an die Bridge', async (t) => {
  const { gw, bridge, a, statusId, ghostId, hello } = await setup(t);
  assert.ok(hello.features.includes('statuspreview.v1'), 'statuspreview.v1 im NetHello');
  assert.ok(bridge.hellos.at(-1).features.includes('statuspreview.v1'), 'Gateway nennt statuspreview.v1 im hello');
  assert.ok(bridge.hellos.at(-1).minor >= 10, 'Gateway spricht mindestens 1.10');

  // 1) Aus WhatsApp: Text-Status mit Vorschau, das Bild liegt im Blob-Speicher der Bridge.
  const image = bridge.addMedia(JPEG, 'image/jpeg', { uri: `mxc://${SERVER}/ustpv1` });
  const e1 = bridge.status(statusId, ghostId, { text: 'Lies das: heise.de/news/x', background: 0xff1f7a72, preview: { url: 'https://heise.de/news/x', title: 'Neuigkeit', description: 'Kurz erklärt', image, w: 400, h: 225 } });
  const ev = await a.waitFor((p) => p.$type === 'net-ev' && p.eventId === e1, 4000, 'Status mit Vorschau');
  const s = payload.decodePayload(ev.payload.inner);
  assert.deepEqual([s.$type, s.kind, s.link.url, s.link.title, s.link.description], ['story', STORY.TEXT, 'https://heise.de/news/x', 'Neuigkeit', 'Kurz erklärt']);
  assert.ok(Buffer.from(s.link.image).equals(JPEG), 'Vorschaubild im Status');

  // 2) Aus der App: Text-Status mit Vorschau und Bild → media.put, dann net.send mit preview.image = URI.
  const send = (txn, inner) => a.send(gw.myKey, { $type: 'net-send', chatId: statusId, txn, inner: payload.encodePayload(inner) });
  send('st-link', { $type: 'story', id: 'st-link', sentAt: Date.now(), kind: STORY.TEXT, text: 'Neu: 3dns.eu', background: 0xff0078d4 | 0, expiresInMs: DAY, link: { url: 'https://3dns.eu', title: '3DNS', description: 'Dienste aus Pirna', image: JPEG } });
  await until(() => bridge.sent.some((x) => x.txn === 'st-link'), 4000, 'Status mit Vorschau gesendet');
  const up = bridge.uploaded.at(-1);
  assert.ok(up && up.bytes.equals(JPEG) && up.mime === 'image/jpeg', 'Vorschaubild hochgeladen');
  assert.deepEqual(JSON.parse(JSON.stringify(bridge.sent.find((x) => x.txn === 'st-link').inner)), {
    type: 'story', text: 'Neu: 3dns.eu', background: 0xff0078d4, textColor: 0xffffffff, preview: { url: 'https://3dns.eu', title: '3DNS', description: 'Dienste aus Pirna', image: up.uri },
  });

  // 3) Vorschau ohne Bild: gleich raus, ohne Upload.
  const uploads = bridge.uploaded.length;
  send('st-link2', { $type: 'story', id: 'st-link2', sentAt: Date.now(), kind: STORY.TEXT, text: 'https://a.de/x', expiresInMs: DAY, link: { url: 'https://a.de/x', title: 'A' } });
  await until(() => bridge.sent.some((x) => x.txn === 'st-link2'), 4000, 'Status ohne Bild');
  assert.deepEqual(JSON.parse(JSON.stringify(bridge.sent.find((x) => x.txn === 'st-link2').inner.preview)), { url: 'https://a.de/x', title: 'A' });
  assert.equal(bridge.uploaded.length, uploads);
});

test('Bridge ohne statuspreview.v1: eigener Status ohne Vorschau und ohne Upload', async (t) => {
  const { gw, bridge, a, statusId, hello } = await setup(t, { statusPreview: false });
  assert.ok(!hello.features.includes('statuspreview.v1'));
  a.send(gw.myKey, {
    $type: 'net-send',
    chatId: statusId,
    txn: 'st-old',
    inner: payload.encodePayload({ $type: 'story', id: 'st-old', sentAt: Date.now(), kind: STORY.TEXT, text: 'Neu: 3dns.eu', expiresInMs: DAY, link: { url: 'https://3dns.eu', title: '3DNS', image: JPEG } }),
  });
  await until(() => bridge.sent.some((x) => x.txn === 'st-old'), 4000, 'Sendung');
  assert.deepEqual(JSON.parse(JSON.stringify(bridge.sent.find((x) => x.txn === 'st-old').inner)), { type: 'story', text: 'Neu: 3dns.eu', textColor: 0xffffffff });
  assert.equal(bridge.uploaded.length, 0);
});
