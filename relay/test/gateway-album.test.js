'use strict';

/**
 * Alben in Netz-Chats (Bridge-Link 1.8, album.v1): NetContent.album ⇄ Payload.Message.album – Übersetzung und der Weg durch
 * das Gateway mit simulierter Bridge (fake-bridge.js) und simuliertem App-Gerät (sim-device.js). Bisher kamen Alben in
 * keiner Richtung als Album an: aus MeshUp einzeln bei WhatsApp, aus WhatsApp als Einzelbilder in MeshUp.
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
const ALBUM = '8f6e2c1a-4b3d-4e5f-9a8b-7c6d5e4f3a2b';

async function until(cond, timeoutMs = 4000, what = 'Bedingung') {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (await cond()) return;
    await wait(20);
  }
  throw new Error(`${what} nicht erfüllt`);
}

test('albumInfo: ID, Position, Zahlen nur wenn stimmig; fremde IDs werden zu Hex', () => {
  assert.deepEqual(translate.albumInfo({ id: ALBUM, index: 2, count: 5, videos: 2 }), { id: ALBUM, index: 2, count: 5, videos: 2 });
  assert.deepEqual(translate.albumInfo({ id: 'abc', index: 0, count: 3 }), { id: 'abc', index: 0, count: 3 });
  // Zahlen, die nicht passen, fallen weg – die Zuordnung bleibt.
  assert.deepEqual(translate.albumInfo({ id: 'abc', index: 1, count: 1 }), { id: 'abc', index: 1 });
  assert.deepEqual(translate.albumInfo({ id: 'abc', index: 1, count: 3, videos: 4 }), { id: 'abc', index: 1 });
  assert.deepEqual(translate.albumInfo({ id: 'abc', index: 1, count: 500 }), { id: 'abc', index: 1 });
  // Position außerhalb, keine ID: kein Album.
  assert.equal(translate.albumInfo({ id: 'abc', index: 100 }), null);
  assert.equal(translate.albumInfo({ id: 'abc', index: -1 }), null);
  assert.equal(translate.albumInfo({ id: '', index: 0 }), null);
  assert.equal(translate.albumInfo(null), null);
  const odd = translate.albumInfo({ id: 'mit Leerzeichen!', index: 0 });
  assert.match(odd.id, /^[0-9a-f]{32}$/);
  assert.equal(translate.albumInfo({ id: 'mit Leerzeichen!', index: 1 }).id, odd.id);
});

test('NetContent.album → Payload.Message.album nur an vorbereiteten Fotos und Videos', () => {
  const ev = { eventId: '$e:x', at: 5, chatId: '!c:x' };
  const album = { id: '5f0c2a9e7d4b41e3a8c6b0d2e9f17a35', index: 1, count: 3, videos: 1 };
  const image = { type: 'msg', media: { uri: 'mxc://b/d1', kind: 'image', mime: 'image/jpeg', size: 10 }, album };
  const msg = translate.contentToPayload({ ...ev, inner: image }, { image: JPEG, imageWidth: 4, imageHeight: 3 }).inner;
  assert.deepEqual(msg.album, album);
  // So kommt es in der App an (AlbumInfo mit Zahl der Teile und Videos).
  const back = payload.decodePayload(payload.encodePayload(msg, payload.BYTE_STRINGS));
  assert.deepEqual(back.album, { id: album.id, index: 1, count: 3, videos: 1 });
  // Video als Datei-Angebot: ebenso.
  const offer = { fileId: Buffer.alloc(16, 1), name: 'v.mp4', mime: 'video/mp4', size: 99, chunkSize: 1, key: Buffer.alloc(32), hashes: [] };
  const video = { type: 'msg', media: { uri: 'mxc://b/d2', kind: 'video', mime: 'video/mp4', size: 99 }, album: { id: album.id, index: 2 } };
  assert.deepEqual(translate.contentToPayload({ ...ev, inner: video }, { file: offer }).inner.album, { id: album.id, index: 2 });
  // Nicht vorbereitet (nur Beschreibung), Dokument, Text: kein Album.
  assert.equal(translate.contentToPayload({ ...ev, inner: image }, null).inner.album, undefined);
  const doc = { type: 'msg', media: { uri: 'mxc://b/d3', kind: 'file', mime: 'application/pdf', size: 9 }, album };
  assert.equal(translate.contentToPayload({ ...ev, inner: doc }, { file: offer }).inner.album, undefined);
  assert.equal(translate.contentToPayload({ ...ev, inner: { type: 'msg', text: 'x', album } }).inner.album, undefined);
});

test('Payload.Message.album → NetContent.album nur mit album.v1 und an Fotos und Videos', () => {
  const p = { $type: 'msg', id: 'm', sentAt: 1, image: JPEG, album: { id: ALBUM, index: 0, count: 3, videos: 1 } };
  const uploaded = { uri: 'mxc://b/u1', kind: 'image', mime: 'image/jpeg', size: 10 };
  assert.deepEqual(translate.payloadToContent(p, uploaded, { album: true }), {
    type: 'msg', media: uploaded, album: { id: ALBUM, index: 0, count: 3, videos: 1 },
  });
  // Bridge ohne album.v1: wie bisher ohne Album.
  assert.equal(translate.payloadToContent(p, uploaded).album, undefined);
  // Ältere App ohne Zahlen: Zuordnung ohne count.
  assert.deepEqual(translate.payloadToContent({ ...p, album: { id: ALBUM, index: 1 } }, uploaded, { album: true }).album, { id: ALBUM, index: 1 });
  // Ein Dokument (HEIC als Original) gehört bei WhatsApp nie in ein Album.
  const heic = { uri: 'mxc://b/u2', kind: 'file', mime: 'image/heic', size: 10 };
  assert.equal(translate.payloadToContent({ ...p, image: null, file: {} }, heic, { album: true }).album, undefined);
});

async function setup(t, { album = true } = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gw-album-${process.pid}-`));
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const socketPath = path.join(dir, 'link.sock');
  const bridge = new FakeBridge({ socketPath });
  if (album) bridge.features.push('album.v1');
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
  return { gw, bridge, a, chatId, ghostId, hello };
}

test('Durch das Gateway: Album aus WhatsApp als Raster an die App, Album aus der App in seiner Reihenfolge an die Bridge', async (t) => {
  const { gw, bridge, a, chatId, ghostId, hello } = await setup(t);
  assert.ok(hello.features.includes('album.v1'), 'album.v1 im NetHello');
  assert.ok(bridge.hellos.at(-1).minor >= 8, 'Gateway spricht mindestens 1.8');

  // 1) Aus WhatsApp: zwei Fotos desselben Albums, das zweite kommt später und mit eigener Zeit.
  const albumId = '5f0c2a9e7d4b41e3a8c6b0d2e9f17a35';
  for (const [i, ev] of ['$al0:bridge.meshup.invalid', '$al1:bridge.meshup.invalid'].entries()) {
    const uri = bridge.addMedia(JPEG, 'image/jpeg', { uri: `mxc://bridge.meshup.invalid/dal${i}` });
    bridge.emitDurable('net.event', { network: 'whatsapp', chatId, eventId: ev, sender: ghostId, at: Date.now() + i,
      inner: { type: 'msg', media: { uri, kind: 'image', mime: 'image/jpeg', size: JPEG.length, w: 4, h: 3 }, album: { id: albumId, index: i, count: 2 } } });
    const got = await a.waitFor((p) => p.$type === 'net-ev' && p.eventId === ev, 4000, `Albumteil ${i}`);
    const msg = payload.decodePayload(got.payload.inner);
    assert.ok(Buffer.from(msg.image).equals(JPEG), 'Foto in der Nachricht');
    assert.deepEqual(msg.album, { id: albumId, index: i, count: 2, videos: 0 });
  }

  // 2) Aus der App: Teil 0 lädt lange (etwa ein Video vom Gerät), Teil 1 ist sofort fertig – er wartet trotzdem auf Teil 0.
  const put = gw.putMedia.bind(gw);
  let slow = true;
  gw.putMedia = async (source, meta) => {
    if (slow) {
      slow = false;
      await wait(400);
    }
    return put(source, meta);
  };
  const send = (txn, index) =>
    a.send(gw.myKey, { $type: 'net-send', chatId, txn, inner: payload.encodePayload({ $type: 'msg', id: txn, sentAt: Date.now(), image: JPEG, imageWidth: 4, imageHeight: 3, album: { id: ALBUM, index, count: 2 } }) });
  send('txn-al0', 0);
  await wait(50);
  send('txn-al1', 1);
  await until(() => bridge.sent.length >= 2, 6000, 'beide Albumteile bei der Bridge');
  assert.deepEqual(bridge.sent.map((s) => s.txn), ['txn-al0', 'txn-al1'], 'Reihenfolge des Albums');
  for (const [i, s] of bridge.sent.entries()) {
    assert.deepEqual(JSON.parse(JSON.stringify(s.inner.album)), { id: ALBUM, index: i, count: 2 });
    assert.equal(s.inner.media.kind, 'image');
  }
  // Das Echo trägt das Album (für die anderen eigenen Geräte).
  const echo = await a.waitFor((p) => p.$type === 'net-ev' && p.txn === 'txn-al1' && p.fromMe, 4000, 'Echo');
  assert.deepEqual(payload.decodePayload(echo.payload.inner).album, { id: ALBUM, index: 1, count: 2, videos: 0 });
});

test('Bridge ohne album.v1: kein album an die Bridge, Teile gehen ohne Warten', async (t) => {
  const { gw, bridge, a, chatId, hello } = await setup(t, { album: false });
  assert.ok(!hello.features.includes('album.v1'));
  const put = gw.putMedia.bind(gw);
  let slow = true;
  gw.putMedia = async (source, meta) => {
    if (slow) {
      slow = false;
      await wait(400);
    }
    return put(source, meta);
  };
  for (const [txn, index] of [['txn-old0', 0], ['txn-old1', 1]]) {
    a.send(gw.myKey, { $type: 'net-send', chatId, txn, inner: payload.encodePayload({ $type: 'msg', id: txn, sentAt: Date.now(), image: JPEG, album: { id: ALBUM, index, count: 2 } }) });
    await wait(50);
  }
  await until(() => bridge.sent.length >= 2, 6000, 'beide Teile');
  assert.deepEqual(bridge.sent.map((s) => s.txn), ['txn-old1', 'txn-old0'], 'ohne album.v1 keine Reihenfolge erzwungen');
  assert.ok(bridge.sent.every((s) => s.inner.album === undefined));
});
