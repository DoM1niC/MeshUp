'use strict';

/**
 * Einmal-Ansicht in Netz-Chats (Bridge-Link 1.21, viewonce.v1 – Signal und Telegram, WhatsApp schon vorher mit viewOnce):
 *
 *  - NetContent.viewOnce mit vorbereitetem Medium wird Payload.Message.viewOnce (ViewOnceMedia) wie bei MeshUp-Kontakten:
 *    im Text nur der Hinweis für ältere Apps, ohne Bildunterschrift und Vorschaubild; viewLimit {count, timeMs} als
 *    limitCount/limitMs (nur zur Anzeige). Ohne vorbereitetes Medium bleibt die Beschreibung „(einmal ansehen)“.
 *  - net.receipt mit opened (vom Besitzer: am Handy im Netz geöffnet) geht als net-rr mit opened an die Geräte – weckt nie,
 *    nicht im Kompatibilitätsmodus.
 *  - net-read mit opened aus MeshUp geht nur an eine Bridge mit viewonce.v1 (genau diese Nachricht) und wird an die anderen
 *    eigenen Geräte gespiegelt, ohne Weckruf. Ohne Lesebestätigungen (mirrorOnly) erfährt das Netz nichts.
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
const { encodePayload, decodePayload, BYTE_STRINGS } = require('../src/mesh/payload');
const { FakeBridge, SERVER } = require('./fake-bridge');
const { SimDevice, signedList, APP_FEATURES, NETWORKS } = require('./sim-device');

const OWNER = '@meshup_owner:bridge.meshup.invalid';
const ANNA = '@signal_1:bridge.meshup.invalid';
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
  fileId: Buffer.alloc(16, 1), name: 'video.mp4', mime: 'video/mp4', size: 1000, chunkSize: 65536, key: Buffer.alloc(32, 2),
  hashes: Buffer.alloc(32, 3), thumbnail: jpeg(200), width: 640, height: 360, durationMs: 4000, ...extra,
});
const EV = { eventId: '$once:x', at: 5, chatId: '!c:x' };

test('NetContent.viewOnce mit Foto → Message.viewOnce, Hinweis statt Bildunterschrift, viewLimit als limitCount/limitMs', () => {
  const image = jpeg(500);
  const inner = { type: 'msg', viewOnce: true, viewLimit: { count: 1, timeMs: 10000 }, text: 'geheim', replyTo: '$vorher:x', media: { uri: 'mxc://b/i1', kind: 'image', mime: 'image/jpeg', size: 500, w: 800, h: 600 } };
  const msg = translate.contentToPayload({ ...EV, inner }, { image, imageWidth: 800, imageHeight: 600 }).inner;
  assert.equal(msg.$type, 'msg');
  assert.equal(msg.text, translate.VIEW_ONCE_FALLBACK.photo);
  assert.equal(msg.image, undefined, 'das Foto steckt nur in viewOnce');
  assert.equal(msg.replyTo, '$vorher:x');
  assert.deepEqual({ ...msg.viewOnce, image: msg.viewOnce.image.length }, { image: 500, width: 800, height: 600, limitCount: 1, limitMs: 10000 });
  // So kommt es in der App an (CBOR wie kotlinx).
  const app = decodePayload(encodePayload(msg, BYTE_STRINGS));
  assert.ok(app.viewOnce.image.equals(image));
  assert.deepEqual([app.viewOnce.width, app.viewOnce.height, app.viewOnce.limitCount, app.viewOnce.limitMs], [800, 600, 1, 10000]);
  assert.equal(app.image, null);
});

test('NetContent.viewOnce: Video und großes Foto als Angebot ohne Vorschaubild, Sprachnachricht inline bzw. als Angebot', () => {
  const video = translate.contentToPayload({ ...EV, inner: { type: 'msg', viewOnce: true, media: { kind: 'video', mime: 'video/mp4' } } }, { file: offer() }).inner;
  assert.equal(video.text, translate.VIEW_ONCE_FALLBACK.video);
  assert.equal(video.file, undefined);
  assert.equal(video.viewOnce.file.thumbnail, null, 'kein Vorschaubild – es bliebe als dauerhafte Vorschau stehen');
  assert.equal(video.viewOnce.file.mime, 'video/mp4');
  assert.equal(decodePayload(encodePayload(video)).viewOnce.file.thumbnail, null);
  assert.equal('limitCount' in video.viewOnce, false, 'ohne viewLimit keine Angabe');

  const big = translate.contentToPayload({ ...EV, inner: { type: 'msg', viewOnce: true, media: { kind: 'image', mime: 'image/jpeg' } } }, { file: offer({ name: 'foto.jpg', mime: 'image/jpeg' }) }).inner;
  assert.equal(big.text, translate.VIEW_ONCE_FALLBACK.photo, 'großes Foto (Angebot) bleibt ein Foto');

  const voice = translate.contentToPayload({ ...EV, inner: { type: 'msg', viewOnce: true, media: { kind: 'audio', mime: 'audio/ogg', voice: true } } }, { audio: Buffer.from('OggS'), audioDurationMs: 3000, waveform: Buffer.from([1, 2]) }).inner;
  assert.equal(voice.text, translate.VIEW_ONCE_FALLBACK.voice);
  assert.deepEqual([voice.viewOnce.audio.toString(), voice.viewOnce.audioDurationMs, voice.audio, voice.waveform], ['OggS', 3000, undefined, undefined]);
  const longVoice = translate.contentToPayload({ ...EV, inner: { type: 'msg', viewOnce: true, media: { kind: 'audio', mime: 'audio/ogg', voice: true } } }, { file: offer({ mime: 'audio/ogg' }), audioDurationMs: 600000 }).inner;
  assert.equal(longVoice.text, translate.VIEW_ONCE_FALLBACK.voice);
  assert.equal(longVoice.viewOnce.audioDurationMs, 600000);
});

test('Formen wie in den Vektoren der Bridge (net-event-viewonce-telegram-time): Video, nach dem Öffnen 10 s sichtbar', () => {
  const ev = {
    at: 1792900200000,
    chatId: '!dGVsZWdyYW0tYW5uYQ:bridge.meshup.invalid',
    eventId: '$dGVsZWdyYW0tMTBz:bridge.meshup.invalid',
    inner: { media: { durationMs: 8000, h: 1280, kind: 'video', mime: 'video/mp4', name: 'video_document.mp4', size: 1048576, uri: 'mxc://bridge.meshup.invalid/tgViewLimited', w: 720 }, type: 'msg', viewLimit: { timeMs: 10000 }, viewOnce: true },
  };
  const msg = translate.contentToPayload(ev, { file: offer({ name: 'video_document.mp4', width: 720, height: 1280, durationMs: 8000 }) }).inner;
  assert.equal(msg.text, translate.VIEW_ONCE_FALLBACK.video);
  assert.equal(msg.viewOnce.limitMs, 10000);
  assert.equal('limitCount' in msg.viewOnce, false);
  assert.equal(msg.viewOnce.file.durationMs, 8000);
});

test('NetContent.viewOnce ohne vorbereitetes Medium: Beschreibung wie bisher; unbrauchbares viewLimit fällt weg', () => {
  const r = translate.contentToPayload({ ...EV, inner: { type: 'msg', viewOnce: true, media: { kind: 'image', mime: 'image/jpeg' } } }, null).inner;
  assert.equal(r.viewOnce, undefined);
  assert.match(r.text, /einmal ansehen/);
  assert.deepEqual(translate.viewLimitInfo({ count: 0, timeMs: -5 }), {});
  assert.deepEqual(translate.viewLimitInfo({ count: 2.5, timeMs: 8 * 24 * 3600 * 1000 }), {});
  assert.deepEqual(translate.viewLimitInfo({ count: 3 }), { limitCount: 3 });
  assert.deepEqual(translate.viewLimitInfo('x'), {});
  // Ohne viewOnce bleibt alles wie bisher: das Foto in image.
  const normal = translate.contentToPayload({ ...EV, inner: { type: 'msg', text: 'Hallo', media: { kind: 'image', mime: 'image/jpeg' } } }, { image: jpeg(100), imageWidth: 1, imageHeight: 1 }).inner;
  assert.ok(normal.image && normal.viewOnce === undefined && normal.text === 'Hallo');
});

test('Payload: ViewOnceMedia mit limitCount/limitMs, net-rr und net-read mit opened; ohne bleibt die Kodierung wie bisher', () => {
  const rr = decodePayload(encodePayload({ $type: 'net-rr', chatId: '!c', reader: OWNER, upTo: '$v', at: 1, opened: true }));
  assert.equal(rr.opened, true);
  assert.equal(rr.played, false);
  const read = decodePayload(encodePayload({ $type: 'net-read', chatId: '!c', eventId: '$v', at: 1, opened: true }));
  assert.equal(read.opened, true);
  const plain = encodePayload({ $type: 'net-read', chatId: '!c', eventId: '$v', at: 1 });
  assert.deepEqual(plain, encodePayload({ $type: 'net-read', chatId: '!c', eventId: '$v', at: 1, opened: false }));
  const vo = { $type: 'msg', id: 'm', sentAt: 1, viewOnce: { image: Buffer.from([1, 2, 3]), width: 1, height: 1 } };
  assert.deepEqual(encodePayload(vo), encodePayload({ ...vo, viewOnce: { ...vo.viewOnce, limitCount: 0, limitMs: 0 } }), 'ohne Grenze bytegleich');
});

function gateway(t, features) {
  const dataDir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-viewonce-${process.pid}-`));
  t.after(() => fs.rmSync(dataDir, { recursive: true, force: true }));
  const gw = new Gateway({ dataDir, nodes: [], bridgeSocket: path.join(dataDir, 'link.sock'), log: () => {} });
  t.after(() => gw.owner.json.flush());
  const sent = [];
  gw.deliver = (o) => {
    sent.push(o);
    return [];
  };
  gw.owner.devices = () => ['A', 'B'];
  gw.ownerIdFor = () => OWNER;
  gw.bridges.mapIn = () => {};
  gw.bridges.forChat = () => ({ has: (f) => features.includes(f) });
  const requests = [];
  gw.bridgeRequest = (type, body) => requests.push({ type, body });
  return { gw, sent, requests };
}

test('net.receipt mit opened: net-rr mit opened an die Geräte, weckt nie, nicht im Kompatibilitätsmodus', async (t) => {
  const { gw, sent } = gateway(t, ['viewonce.v1']);
  let compat = 0;
  gw.compat.onReceipt = () => compat++;
  gw.wokeChats.add('!chat');
  // Am eigenen Handy im Netz geöffnet: als „self“.
  await gw.onBridgeDurable(null, { t: 'net.receipt', b: { chatId: '!chat', reader: OWNER, upTo: '$once', at: 7, opened: true } });
  assert.deepEqual(sent.at(-1).forNet, { $type: 'net-rr', chatId: '!chat', reader: 'self', upTo: '$once', at: 7, delivered: false, opened: true });
  assert.equal(sent.at(-1).wake, false);
  assert.equal(gw.wokeChats.has('!chat'), true, 'Weckmerker bleibt fürs „gelesen“');
  // Ein Kontakt hat eine eigene geöffnet.
  await gw.onBridgeDurable(null, { t: 'net.receipt', b: { chatId: '!chat', reader: ANNA, upTo: '$mine', at: 8, opened: true } });
  assert.equal(sent.at(-1).forNet.reader, ANNA);
  assert.equal(sent.at(-1).forNet.opened, true);
  assert.equal(compat, 0, 'ältere Apps im Kompatibilitätsmodus sehen kein „geöffnet“ als „gelesen“');
  // Zustellung mit opened (fehlerhafte Bridge): bleibt eine Zustellung.
  await gw.onBridgeDurable(null, { t: 'net.receipt', b: { chatId: '!chat', reader: ANNA, upTo: '$x', at: 9, delivered: true, opened: true } });
  assert.equal('opened' in sent.at(-1).forNet, false);
});

test('net-read mit opened: an eine Bridge mit viewonce.v1, gespiegelt an die anderen Geräte ohne Weckruf', async (t) => {
  const { gw, sent, requests } = gateway(t, ['viewonce.v1']);
  gw.wokeChats.add('!chat');
  await gw.dispatch('A', { $type: 'net-read', chatId: '!chat', eventId: '$once', at: 5, opened: true }, {});
  assert.deepEqual(requests, [{ type: 'net.read', body: { chatId: '!chat', eventId: '$once', at: 5, opened: true } }]);
  assert.deepEqual(sent.at(-1).forNet, { $type: 'net-rr', chatId: '!chat', reader: 'self', upTo: '$once', at: 5, opened: true });
  assert.deepEqual(sent.at(-1).only, ['B']);
  assert.equal(sent.at(-1).wake, false);
  assert.equal(gw.wokeChats.has('!chat'), true);
});

test('net-read mit opened: nicht an eine Bridge ohne viewonce.v1 (auch nicht mit played.v1) und nicht ohne Lesebestätigungen', async (t) => {
  const { gw, sent, requests } = gateway(t, ['played.v1']);
  await gw.dispatch('A', { $type: 'net-read', chatId: '!old', eventId: '$once', at: 5, opened: true }, {});
  assert.deepEqual(requests, [], 'eine ältere Bridge nähme es als „gelesen bis …“');
  assert.equal(sent.at(-1).forNet.opened, true, 'gespiegelt wird trotzdem');
  const other = gateway(t, ['viewonce.v1']);
  await other.gw.dispatch('A', { $type: 'net-read', chatId: '!chat', eventId: '$once', at: 5, opened: true, mirrorOnly: true }, {});
  assert.deepEqual(other.requests, [], 'ohne Lesebestätigungen');
  assert.equal(other.sent.at(-1).forNet.opened, true);
});

test('das Gateway beherrscht viewonce.v1 (Link) und reicht es im NetHello an die Geräte (nicht LINK_ONLY)', () => {
  const { FEATURES, LINK_ONLY } = require('../src/gateway/bridgelink');
  assert.ok(FEATURES.includes('viewonce.v1'));
  assert.equal(LINK_ONLY.has('viewonce.v1'), false);
});

test('Durch das Gateway: Einmal-Foto aus Signal als Message.viewOnce, geöffnet in MeshUp → net.read mit opened', async (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gw-vo-${process.pid}-`));
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const socketPath = path.join(dir, 'link.sock');
  const bridge = new FakeBridge({ socketPath, network: 'signal', displayName: 'Signal', login: 'sig-login-1' });
  bridge.features.push('viewonce.v1');
  await bridge.listen();
  const gw = new Gateway({ dataDir: path.join(dir, 'gw'), nodes: [`127.0.0.1:${port}`], bridgeSocket: socketPath, name: 'Test-Bridge', compat: false, wakeInsecure: true, log: () => {} });
  await gw.start();
  const aKeys = KeyPair.generate();
  const a = new SimDevice({ keys: aKeys, name: 'A', features: APP_FEATURES | NETWORKS, list: signedList(aKeys, 1, [{ keys: KeyPair.generate() }]), listVersion: 1 });
  t.after(async () => {
    a.close();
    await gw.stop();
    bridge.close();
    relay.close();
    fs.rmSync(dir, { recursive: true, force: true });
  });
  await until(() => gw.bridge.connected, 3000, 'Bridge-Link');
  const B = gw.myKey;
  await a.connectRelay(port, [B]);
  a.connectTo(B);
  await a.waitLink();
  const secret = Buffer.from(gw.startPairing().bridge.match(/s=([A-Za-z0-9_-]+)/)[1], 'base64url');
  a.send(B, { $type: 'net-pair', secret, name: 'A' });
  await a.waitFor((p) => p.$type === 'net-result' && p.id === 'net-pair' && p.ok, 4000, 'Kopplung');
  const hello = (await a.waitFor((p) => p.$type === 'net-hello' && p.connected)).payload;
  assert.ok(hello.features.includes('viewonce.v1'), 'viewonce.v1 im NetHello');
  const { chatId, ghostId } = bridge.setupDm({ ghostId: `@signal_abc:${SERVER}` });
  await until(() => gw.state.data.chats[chatId], 3000, 'Chat im Spiegel');

  const image = jpeg(20 * 1024);
  const uri = bridge.addMedia(image, 'image/jpeg');
  const eventId = `$${crypto.randomBytes(12).toString('base64url')}:${SERVER}`;
  bridge.emitDurable('net.event', {
    network: 'signal', chatId, eventId, sender: ghostId, at: Date.now(),
    inner: { type: 'msg', viewOnce: true, viewLimit: { count: 1 }, media: { uri, kind: 'image', mime: 'image/jpeg', size: image.length, w: 640, h: 480 } },
  });
  const got = await a.waitFor((p) => p.$type === 'net-ev' && p.eventId === eventId, 6000, 'Einmal-Foto');
  const msg = decodePayload(got.payload.inner);
  assert.equal(msg.image, null);
  assert.ok(msg.viewOnce.image.equals(image), 'Foto in viewOnce');
  assert.deepEqual([msg.viewOnce.width, msg.viewOnce.height, msg.viewOnce.limitCount], [640, 480, 1]);
  assert.equal(msg.text, translate.VIEW_ONCE_FALLBACK.photo);

  // In MeshUp geöffnet: genau diese Nachricht als net.read mit opened an die Bridge.
  a.send(B, { $type: 'net-read', chatId, eventId, at: 1234, opened: true });
  await until(() => bridge.requests.some((q) => q.t === 'net.read' && q.b.opened), 4000, 'net.read mit opened');
  const read = bridge.requests.find((q) => q.t === 'net.read' && q.b.opened).b;
  assert.deepEqual(JSON.parse(JSON.stringify(read)), { chatId, eventId, at: 1234, opened: true });

  // Am Handy in Signal geöffnet: net.receipt vom Besitzer → net-rr „self“ mit opened.
  bridge.emitDurable('net.receipt', { chatId, reader: bridge.owner, upTo: eventId, at: 99, opened: true });
  const rr = (await a.waitFor((p) => p.$type === 'net-rr' && p.upTo === eventId && p.opened, 4000, 'net-rr opened')).payload;
  assert.equal(rr.reader, 'self');
});
