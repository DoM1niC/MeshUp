'use strict';

/**
 * Linkvorschau in Netz-Chats (Bridge-Link 1.7, preview.v1): NetContent.preview ⇄ Payload.Message.link, das Vorschaubild
 * per media.get bzw. media.put – Übersetzung und der Weg durch das Gateway mit simulierter Bridge (fake-bridge.js) und
 * simuliertem App-Gerät (sim-device.js). Bisher kam die Vorschau in keiner Richtung an.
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
const { FakeBridge } = require('./fake-bridge');
const { SimDevice, signedList, APP_FEATURES, NETWORKS } = require('./sim-device');

const wait = (ms) => new Promise((r) => setTimeout(r, ms));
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

test('NetContent.preview → Payload.Message.link: Link, Titel, Beschreibung, Bild; Grenzen; nur an Text', () => {
  const ev = { eventId: '$e:x', at: 5, chatId: '!c:x' };
  const pv = { url: 'https://heise.de/news/x', title: ' Neuigkeit ', description: 'Kurz\nerklärt', image: 'mxc://b/u1', w: 400, h: 225 };
  const msg = translate.contentToPayload({ ...ev, inner: { type: 'msg', text: 'Lies das: heise.de/news/x', preview: pv } }, null, { previewImage: JPEG }).inner;
  assert.deepEqual(msg.link, { url: 'https://heise.de/news/x', title: 'Neuigkeit', description: 'Kurz erklärt', image: JPEG });
  // So kommt es in der App an (LinkPreviewInfo).
  const back = payload.decodePayload(payload.encodePayload(msg, payload.BYTE_STRINGS));
  assert.deepEqual([back.link.url, back.link.title, back.link.description, Buffer.from(back.link.image).equals(JPEG)], ['https://heise.de/news/x', 'Neuigkeit', 'Kurz erklärt', true]);
  // Ohne Bild (nicht geholt bzw. im Verlauf): Titel und Beschreibung bleiben.
  assert.deepEqual(translate.contentToPayload({ ...ev, inner: { type: 'msg', text: 'x', preview: pv } }).inner.link, { url: pv.url, title: 'Neuigkeit', description: 'Kurz erklärt' });
  // Grenzen wie in der App; kein http(s)-Link oder gar kein Inhalt: keine Vorschau.
  const long = translate.linkInfo({ url: 'https://a.de', title: 'T'.repeat(500), description: 'D'.repeat(500) });
  assert.deepEqual([[...long.title].length, [...long.description].length, long.title.endsWith('…')], [200, 300, true]);
  assert.equal(translate.linkInfo({ url: 'javascript:alert(1)', title: 'X' }), null);
  assert.equal(translate.linkInfo({ url: 'https://a.de' }), null);
  assert.equal(translate.linkInfo({ url: 'https://', title: 'X' }), null);
  // Nur an reinen Textnachrichten: nicht an Medien, Standort, Umfragen.
  for (const inner of [
    { type: 'msg', text: 'Bild', media: { uri: 'mxc://b/d1', kind: 'image', mime: 'image/jpeg' }, preview: pv },
    { type: 'msg', location: { lat: 1, lon: 2 }, preview: pv },
    { type: 'msg', text: 'Q', poll: { options: [{ id: 'a', text: 'A' }, { id: 'b', text: 'B' }] }, preview: pv },
  ]) {
    assert.equal(translate.contentToPayload({ ...ev, inner }, null, { previewImage: JPEG }).inner.link, undefined, JSON.stringify(inner).slice(0, 40));
  }
});

test('Payload.Message.link → NetContent.preview: nur mit preview.v1, Link muss im Text stehen, Bild als URI', () => {
  const link = { url: 'https://3dns.eu', title: '3DNS', description: 'Dienste', image: JPEG };
  const p = { $type: 'msg', id: 'm', sentAt: 1, text: 'Schau: 3DNS.eu', link };
  assert.deepEqual(translate.payloadToContent(p, null, { preview: true, previewImage: 'mxc://b/u2' }), {
    type: 'msg', text: 'Schau: 3DNS.eu', preview: { url: 'https://3dns.eu', title: '3DNS', description: 'Dienste', image: 'mxc://b/u2' },
  });
  // Bild nicht hochgeladen: Vorschau ohne Bild; Bridge ohne preview.v1: gar keine.
  assert.deepEqual(translate.payloadToContent(p, null, { preview: true }).preview, { url: 'https://3dns.eu', title: '3DNS', description: 'Dienste' });
  assert.deepEqual(translate.payloadToContent(p), { type: 'msg', text: 'Schau: 3DNS.eu' });
  // Link nicht im Text, kein http(s) oder ohne Inhalt: keine Vorschau.
  assert.equal(translate.payloadToContent({ ...p, text: 'anders' }, null, { preview: true }).preview, undefined);
  assert.equal(translate.payloadToContent({ ...p, link: { url: 'ftp://3dns.eu', title: 'X' } }, null, { preview: true }).preview, undefined);
  assert.equal(translate.payloadToContent({ ...p, link: { url: 'https://3dns.eu' } }, null, { preview: true }).preview, undefined);
  // Mit Medium: keine Vorschau.
  const uploaded = { uri: 'mxc://b/u3', kind: 'image', mime: 'image/jpeg', size: 10 };
  assert.equal(translate.payloadToContent({ ...p, image: JPEG }, uploaded, { preview: true, previewImage: 'mxc://b/u2' }).preview, undefined);
});

async function setup(t, { preview = true } = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gw-preview-${process.pid}-`));
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const socketPath = path.join(dir, 'link.sock');
  const bridge = new FakeBridge({ socketPath });
  if (preview) bridge.features.push('preview.v1');
  await bridge.listen();
  const logs = [];
  const gw = new Gateway({ dataDir: path.join(dir, 'gw'), nodes: [`127.0.0.1:${port}`], bridgeSocket: socketPath, name: 'Test-Bridge', compat: false, wakeInsecure: true, log: (m) => logs.push(m) });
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
  const { chatId, ghostId } = bridge.setupDm();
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
  return { gw, bridge, a, chatId, ghostId, hello, logs };
}

test('Durch das Gateway: Vorschau aus WhatsApp mit Bild an die App, Vorschau aus der App mit hochgeladenem Bild an die Bridge', async (t) => {
  const { gw, bridge, a, chatId, ghostId, hello } = await setup(t);
  assert.ok(hello.features.includes('preview.v1'), 'preview.v1 im NetHello');
  assert.ok(bridge.hellos.at(-1).minor >= 7, 'Gateway spricht mindestens 1.7');

  // 1) Aus WhatsApp: Text mit Vorschau, das Bild liegt im Blob-Speicher der Bridge.
  const image = bridge.addMedia(JPEG, 'image/jpeg', { uri: 'mxc://bridge.meshup.invalid/upv1' });
  bridge.emitDurable('net.event', { network: 'whatsapp', chatId, eventId: '$pv1:bridge.meshup.invalid', sender: ghostId, at: Date.now(),
    inner: { type: 'msg', text: 'Lies das: heise.de/news/x', preview: { url: 'https://heise.de/news/x', title: 'Neuigkeit', description: 'Kurz erklärt', image, w: 400, h: 225 } } });
  const ev = await a.waitFor((p) => p.$type === 'net-ev' && p.eventId === '$pv1:bridge.meshup.invalid', 4000, 'Ereignis mit Vorschau');
  const msg = payload.decodePayload(ev.payload.inner);
  assert.deepEqual([msg.text, msg.link.url, msg.link.title, msg.link.description], ['Lies das: heise.de/news/x', 'https://heise.de/news/x', 'Neuigkeit', 'Kurz erklärt']);
  assert.ok(Buffer.from(msg.link.image).equals(JPEG), 'Vorschaubild in der Nachricht');
  // Bild weg (abgelaufen): die Vorschau kommt trotzdem, ohne Bild.
  bridge.emitDurable('net.event', { network: 'whatsapp', chatId, eventId: '$pv2:bridge.meshup.invalid', sender: ghostId, at: Date.now(),
    inner: { type: 'msg', text: 'https://a.de', preview: { url: 'https://a.de', title: 'A', image: 'mxc://bridge.meshup.invalid/uweg' } } });
  const ev2 = await a.waitFor((p) => p.$type === 'net-ev' && p.eventId === '$pv2:bridge.meshup.invalid', 4000, 'Vorschau ohne Bild');
  assert.deepEqual(payload.decodePayload(ev2.payload.inner).link, { url: 'https://a.de', title: 'A', description: null, image: null });

  // 2) Aus der App: Text mit Vorschau und Bild → media.put, dann net.send mit preview.image = URI.
  const send = (txn, inner) => a.send(gw.myKey, { $type: 'net-send', chatId, txn, inner: payload.encodePayload(inner) });
  send('txn-link', { $type: 'msg', id: 'txn-link', sentAt: Date.now(), text: 'Schau: 3dns.eu', link: { url: 'https://3dns.eu', title: '3DNS', description: 'Dienste aus Pirna', image: JPEG } });
  await until(() => bridge.sent.some((s) => s.txn === 'txn-link'), 4000, 'Sendung mit Vorschau');
  const up = bridge.uploaded.at(-1);
  assert.ok(up && up.bytes.equals(JPEG) && up.mime === 'image/jpeg', 'Vorschaubild hochgeladen');
  const sent = bridge.sent.find((s) => s.txn === 'txn-link').inner;
  assert.deepEqual(JSON.parse(JSON.stringify(sent)), { type: 'msg', text: 'Schau: 3dns.eu', preview: { url: 'https://3dns.eu', title: '3DNS', description: 'Dienste aus Pirna', image: up.uri } });
  // Das Echo trägt die Vorschau samt Bild (für die anderen eigenen Geräte).
  const echo = await a.waitFor((p) => p.$type === 'net-ev' && p.txn === 'txn-link' && p.fromMe, 4000, 'Echo mit Vorschau');
  const echoed = payload.decodePayload(echo.payload.inner);
  assert.deepEqual([echoed.link.url, echoed.link.title, Buffer.from(echoed.link.image).equals(JPEG)], ['https://3dns.eu', '3DNS', true]);

  // 3) Vorschau ohne Bild: gleich raus, ohne Upload.
  const uploads = bridge.uploaded.length;
  send('txn-link2', { $type: 'msg', id: 'txn-link2', sentAt: Date.now(), text: 'https://a.de/x', link: { url: 'https://a.de/x', title: 'A' } });
  await until(() => bridge.sent.some((s) => s.txn === 'txn-link2'), 4000, 'Sendung ohne Bild');
  assert.deepEqual(JSON.parse(JSON.stringify(bridge.sent.find((s) => s.txn === 'txn-link2').inner.preview)), { url: 'https://a.de/x', title: 'A' });
  assert.equal(bridge.uploaded.length, uploads);

  // 4) Verlauf: Vorschau ohne Bild (nichts sofort holen).
  bridge.emitDurable('net.backfill', { chatId, forward: true, more: false, events: [{ network: 'whatsapp', chatId, eventId: '$bf:bridge.meshup.invalid', sender: ghostId, at: Date.now() - 60000,
    inner: { type: 'msg', text: 'heise.de/news/x', preview: { url: 'https://heise.de/news/x', title: 'Alt', image } } }] });
  const bf = await a.waitFor((p) => p.$type === 'net-bf' && p.chatId === chatId, 4000, 'Verlauf');
  assert.deepEqual(payload.decodePayload(bf.payload.events[0].inner).link, { url: 'https://heise.de/news/x', title: 'Alt', description: null, image: null });
});

test('Bridge ohne preview.v1: keine Vorschau und kein Upload', async (t) => {
  const { gw, bridge, a, chatId, hello } = await setup(t, { preview: false });
  assert.ok(!hello.features.includes('preview.v1'));
  a.send(gw.myKey, { $type: 'net-send', chatId, txn: 'txn-old', inner: payload.encodePayload({ $type: 'msg', id: 'txn-old', sentAt: Date.now(), text: 'Schau: 3dns.eu', link: { url: 'https://3dns.eu', title: '3DNS', image: JPEG } }) });
  await until(() => bridge.sent.some((s) => s.txn === 'txn-old'), 4000, 'Sendung');
  assert.deepEqual(JSON.parse(JSON.stringify(bridge.sent.find((s) => s.txn === 'txn-old').inner)), { type: 'msg', text: 'Schau: 3dns.eu' });
  assert.equal(bridge.uploaded.length, 0);
});
