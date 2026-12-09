'use strict';

/**
 * „Einmal ansehen“ aus MeshUp in Netz-Chats senden (Bridge-Link 1.24, viewoncesend.v1, docs/viewonce-send.md):
 *
 *  - Die App schickt Payload.Message wie an MeshUp-Kontakte: das Medium nur in viewOnce (Foto inline, Video als Angebot,
 *    Sprachnachricht inline bzw. als Angebot mit audioDurationMs), ohne Text. Das Gateway lädt es hoch und schickt net.send
 *    mit media und viewOnce: true – ohne Text, mit Antwort und Timer.
 *  - Gating vor dem Hochladen: Bridge ohne viewoncesend.v1, Netz ohne caps.viewOnceSend, Art nicht in caps.viewOnceKinds
 *    (fehlt = Foto und Video), Chat mit caps.viewOnceSend: false bzw. Status-Chat → NetAck unsupported mit deutschem Grund.
 *  - Echo der Bridge (fromMe, txn) kommt als Payload.Message.viewOnce mit dem Medium, wie das Gerät es schickte – nie als
 *    gewöhnliches Medium. „Geöffnet“ vom Kontakt (net.receipt opened) geht als net-rr mit opened und dem Kontakt.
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
const { FEATURES: LINK_FEATURES } = require('../src/gateway/bridgelink');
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
  fileId: Buffer.alloc(16, 1), name: 'clip.mp4', mime: 'video/mp4', size: 1000, chunkSize: 65536, key: Buffer.alloc(32, 2),
  hashes: Buffer.alloc(32, 3), thumbnail: null, width: 720, height: 1280, durationMs: 4000, ...extra,
});

/** So schickt die App eine Einmal-Ansicht an einen Netz-Chat: id = txn, kein Text, das Medium nur in viewOnce. */
const viewOnceMsg = (id, viewOnce, extra = {}) => ({ $type: 'msg', id, sentAt: Date.now(), viewOnce, ...extra });

test('Payload: viewOnceKind, viewOnceSource und viewOnceSendProblem', () => {
  const photo = viewOnceMsg('m', { image: jpeg(500), width: 800, height: 600 });
  assert.equal(translate.viewOnceKind(photo), 'image');
  assert.equal(translate.viewOnceKind(viewOnceMsg('m', { file: offer() })), 'video');
  assert.equal(translate.viewOnceKind(viewOnceMsg('m', { file: offer({ mime: 'image/jpeg', name: 'gross.jpg' }) })), 'image', 'großes Foto als Angebot');
  assert.equal(translate.viewOnceKind(viewOnceMsg('m', { audio: Buffer.from('OggS....'), audioDurationMs: 3000 })), 'voice');
  assert.equal(translate.viewOnceKind(viewOnceMsg('m', { file: offer({ mime: 'audio/ogg', name: 'lang.ogg' }), audioDurationMs: 90000 })), 'voice', 'lange Sprachnachricht als Angebot');
  for (const vo of [{ file: offer({ mime: 'audio/ogg' }) }, { file: offer({ mime: 'application/pdf' }) }, { file: offer({ mime: 'image/gif' }) }, { file: offer({ gif: true }) }, {}]) {
    assert.equal(translate.viewOnceKind(viewOnceMsg('m', vo)), null, JSON.stringify(Object.keys(vo.file || {})));
  }
  assert.equal(translate.viewOnceKind({ $type: 'msg', id: 'm', sentAt: 1, image: jpeg(100) }), null, 'keine Einmal-Ansicht');

  const src = translate.viewOnceSource(viewOnceMsg('m', { file: offer({ thumbnail: jpeg(50) }), audioDurationMs: 0 }, { text: 'Hinweis', waveform: Buffer.alloc(4) }));
  assert.equal(src.file.name, 'clip.mp4');
  assert.equal(src.file.thumbnail, null, 'ohne Vorschaubild');
  assert.equal(src.text, null);
  assert.equal(src.waveform, null);
  assert.ok(translate.hasMedia(photo), 'Medium in viewOnce zählt');

  const caps = { viewOnceSend: true };
  const at = (extra) => translate.viewOnceSendProblem(photo, { bridge: true, caps, title: 'die Bridge für WhatsApp', network: 'WhatsApp', ...extra });
  assert.equal(at(), null);
  assert.equal(at({ bridge: false }), '„Einmal ansehen“ kann die Bridge für WhatsApp nicht senden');
  assert.equal(at({ caps: { ffmpeg: true } }), '„Einmal ansehen“ gibt es bei WhatsApp nicht');
  assert.equal(at({ chat: { kind: 'group', caps: { viewOnceSend: false } } }), '„Einmal ansehen“ geht in diesem Chat nicht');
  assert.equal(at({ chat: { kind: 'status' } }), '„Einmal ansehen“ geht in diesem Chat nicht');
  assert.equal(at({ chat: { kind: 'dm', caps: { reply: 2 } } }), null, 'Chat ohne Angabe: wie das Netz');
  const voice = viewOnceMsg('m', { audio: Buffer.from('OggS'), audioDurationMs: 2000 });
  assert.equal(translate.viewOnceSendProblem(voice, { bridge: true, caps, network: 'Signal' }), 'Sprachnachrichten zum einmaligen Anhören gibt es bei Signal nicht', 'fehlt viewOnceKinds: Foto und Video');
  assert.equal(translate.viewOnceSendProblem(voice, { bridge: true, caps: { viewOnceSend: true, viewOnceKinds: ['image', 'video', 'voice'] }, network: 'Telegram' }), null);
  assert.equal(translate.viewOnceSendProblem(viewOnceMsg('m', { file: offer() }), { bridge: true, caps: { viewOnceSend: true, viewOnceKinds: ['image'] }, network: 'X' }), 'Videos zum einmaligen Ansehen gibt es bei X nicht');
  assert.equal(translate.viewOnceSendProblem(viewOnceMsg('m', { file: offer({ mime: 'application/pdf' }) }), { bridge: true, caps, network: 'X' }), 'Als „Einmal ansehen“ gehen nur Fotos, Videos und Sprachnachrichten');
});

test('Payload → NetContent: viewOnce: true am Medium, ohne Text, mit Antwort und Timer – nur mit viewoncesend.v1', () => {
  const p = viewOnceMsg('m', { image: jpeg(500), width: 800, height: 600 }, { text: 'Hinweis für alte Apps', replyTo: '$r:x', expiresInMs: 86400000, mentions: [{ id: '@a:x', start: 0, length: 2 }] });
  const image = { uri: 'mxc://b/p1', kind: 'image', mime: 'image/jpeg', name: 'foto.jpg', size: 500, w: 800, h: 600 };
  assert.throws(() => translate.payloadToContent(p, image, {}), (e) => e instanceof translate.Unsupported && e.message === '„Einmal ansehen“ geht nicht über die Bridge', 'ohne Feature wie vorher');
  const c = translate.payloadToContent(p, image, { viewOnceSend: true });
  assert.deepEqual(c, { type: 'msg', media: image, viewOnce: true, replyTo: '$r:x', expiresInMs: 86400000 });
  const voice = translate.payloadToContent(viewOnceMsg('m', { audio: Buffer.from('OggS'), audioDurationMs: 2000 }), { uri: 'mxc://b/v', kind: 'audio', mime: 'audio/ogg; codecs=opus', voice: true, durationMs: 2000 }, { viewOnceSend: true });
  assert.equal(voice.viewOnce, true);
  assert.equal(voice.media.voice, true);
  const thread = translate.payloadToContent(viewOnceMsg('m', { image: jpeg(100) }, { thread: '$root:x', replyTo: '$last:x', replyFallback: true }), image, { viewOnceSend: true, thread: true });
  assert.deepEqual([thread.thread, thread.replyTo, thread.replyFallback], ['$root:x', '$last:x', true]);
  for (const bad of [{ ...image, kind: 'file' }, { ...image, kind: 'video', gif: true }, { uri: 'mxc://b/a', kind: 'audio', mime: 'audio/mpeg' }]) {
    assert.throws(() => translate.payloadToContent(p, bad, { viewOnceSend: true }), (e) => e instanceof translate.Unsupported && /nur Fotos, Videos und Sprachnachrichten/.test(e.message), bad.kind);
  }
  assert.throws(() => translate.payloadToContent(p, null, { viewOnceSend: true }), translate.Unsupported);
  assert.ok(LINK_FEATURES.includes('viewoncesend.v1'), 'Gateway nennt viewoncesend.v1');
});

let seq = 0;

/** Gateway mit Bridge (Feature und Caps wählbar), Konto A gekoppelt (Gerät a, dazu ein zweites eigenes Gerät d2), ein DM-Chat. */
async function setup(t, { feature = true, caps = { ffmpeg: false, viewOnceSend: true, viewOnceKinds: ['image', 'video', 'voice'] }, network = 'whatsapp' } = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gw-vos-${process.pid}-${seq++}-`));
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const socketPath = path.join(dir, 'link.sock');
  const bridge = new FakeBridge({ socketPath, network, displayName: { whatsapp: 'WhatsApp', signal: 'Signal', matrix: 'Matrix', telegram: 'Telegram' }[network] });
  bridge.features.push('viewonce.v1');
  if (feature) bridge.features.push('viewoncesend.v1');
  bridge.caps = caps;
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

const send = (ctx, m, chatId = ctx.chatId) => ctx.a.send(ctx.B, { $type: 'net-send', chatId, txn: m.id, inner: payload.encodePayload(m) });
const echoOf = async (ctx, txn) => payload.decodePayload((await ctx.a.waitFor((p) => p.$type === 'net-ev' && p.txn === txn && p.fromMe, 8000, `Echo ${txn}`)).payload.inner);

test('Durch das Gateway: Foto, Video und Sprachnachricht als Einmal-Ansicht an die Bridge, Echo als Einmal-Ansicht, „geöffnet“ vom Kontakt', async (t) => {
  const ctx = await setup(t);
  assert.ok(ctx.bridge.hellos.at(-1).features.includes('viewoncesend.v1'), 'Gateway nennt viewoncesend.v1');
  assert.ok(ctx.bridge.hellos.at(-1).minor >= 24, 'Gateway spricht mindestens 1.24');
  assert.ok(ctx.hello.features.includes('viewoncesend.v1'), 'viewoncesend.v1 im NetHello');
  const caps = JSON.parse(ctx.hello.networks[0].caps);
  assert.deepEqual([caps.viewOnceSend, caps.viewOnceKinds], [true, ['image', 'video', 'voice']], 'Caps des Netzes für die App');

  // 1) Foto inline, als Antwort, mit Timer – ohne Text.
  const photo = jpeg(30000);
  send(ctx, viewOnceMsg('txn-vo-foto', { image: photo, width: 1080, height: 1440 }, { replyTo: '$x:bridge.meshup.invalid', expiresInMs: 604800000 }));
  await until(() => ctx.bridge.sent.some((s) => s.txn === 'txn-vo-foto'), 6000, 'net.send Foto');
  const s1 = ctx.bridge.sent.find((s) => s.txn === 'txn-vo-foto');
  assert.deepEqual([s1.inner.type, s1.inner.viewOnce, s1.inner.text, s1.inner.media.kind, s1.inner.media.w, s1.inner.media.h, s1.inner.replyTo, s1.inner.expiresInMs],
    ['msg', true, undefined, 'image', 1080, 1440, '$x:bridge.meshup.invalid', 604800000]);
  assert.ok(ctx.bridge.uploaded.find((u) => u.uri === s1.inner.media.uri).bytes.equals(photo), 'Foto hochgeladen');
  const e1 = await echoOf(ctx, 'txn-vo-foto');
  assert.ok(e1.viewOnce?.image?.equals(photo), 'Echo: das Foto in viewOnce, wie das Gerät es schickte');
  assert.equal(e1.image, null, 'nie als gewöhnliches Foto');
  assert.deepEqual([e1.viewOnce.width, e1.viewOnce.height, e1.replyTo], [1080, 1440, '$x:bridge.meshup.invalid']);

  // 2) Video als Angebot (ohne Vorschaubild) – das Gateway holt es vom Gerät.
  const video = crypto.randomBytes(400 * 1024);
  const vo = ctx.files.offer(video, 'clip.mp4', 'video/mp4', { width: 720, height: 1280, durationMs: 6000 });
  send(ctx, viewOnceMsg('txn-vo-video', { file: vo }));
  await until(() => ctx.bridge.sent.some((s) => s.txn === 'txn-vo-video'), 10000, 'net.send Video');
  const s2 = ctx.bridge.sent.find((s) => s.txn === 'txn-vo-video');
  assert.deepEqual([s2.inner.viewOnce, s2.inner.media.kind, s2.inner.media.mime, s2.inner.media.durationMs, s2.inner.media.thumb], [true, 'video', 'video/mp4', 6000, undefined]);
  assert.ok(ctx.bridge.uploaded.find((u) => u.uri === s2.inner.media.uri).bytes.equals(video), 'Video hochgeladen');
  const e2 = await echoOf(ctx, 'txn-vo-video');
  assert.equal(e2.viewOnce?.file?.name, 'clip.mp4');
  assert.equal(e2.viewOnce.file.thumbnail, null);
  assert.equal(e2.file, null);

  // 3) Sprachnachricht inline und lang als Angebot (audio/ogg + audioDurationMs).
  const ogg = Buffer.concat([Buffer.from('OggS'), crypto.randomBytes(9000)]);
  send(ctx, viewOnceMsg('txn-vo-voice', { audio: ogg, audioDurationMs: 4200 }));
  await until(() => ctx.bridge.sent.some((s) => s.txn === 'txn-vo-voice'), 6000, 'net.send Sprachnachricht');
  const s3 = ctx.bridge.sent.find((s) => s.txn === 'txn-vo-voice');
  assert.deepEqual([s3.inner.viewOnce, s3.inner.media.kind, s3.inner.media.voice, s3.inner.media.durationMs, s3.inner.media.waveform], [true, 'audio', true, 4200, undefined]);
  const e3 = await echoOf(ctx, 'txn-vo-voice');
  assert.ok(e3.viewOnce?.audio?.equals(ogg));
  assert.equal(e3.viewOnce.audioDurationMs, 4200);
  const longOgg = Buffer.concat([Buffer.from('OggS'), crypto.randomBytes(200 * 1024)]);
  const lo = ctx.files.offer(longOgg, 'Sprachnachricht.ogg', 'audio/ogg', {});
  send(ctx, viewOnceMsg('txn-vo-longvoice', { file: lo, audioDurationMs: 95000 }));
  await until(() => ctx.bridge.sent.some((s) => s.txn === 'txn-vo-longvoice'), 10000, 'net.send lange Sprachnachricht');
  const s4 = ctx.bridge.sent.find((s) => s.txn === 'txn-vo-longvoice');
  assert.deepEqual([s4.inner.viewOnce, s4.inner.media.kind, s4.inner.media.voice, s4.inner.media.durationMs], [true, 'audio', true, 95000]);

  // 4) Der Kontakt öffnet das Foto (WhatsApp „played“ → opened bei der Bridge) – net-rr mit opened und dem Kontakt.
  const photoEvent = `$${crypto.createHash('sha256').update('txn-vo-foto').digest('base64url')}:${SERVER}`; // wie FakeBridge
  ctx.bridge.emitDurable('net.receipt', { chatId: ctx.chatId, reader: ctx.ghostId, upTo: photoEvent, at: Date.now(), opened: true });
  const rr = await ctx.a.waitFor((p) => p.$type === 'net-rr' && p.opened, 5000, 'geöffnet');
  assert.deepEqual([rr.payload.reader, rr.payload.upTo, rr.payload.opened, rr.payload.played], [ctx.ghostId, photoEvent, true, false]);
});

test('Gating: ohne Feature, ohne Caps, falsche Art, Chat ohne Einmal-Ansicht – unsupported, nichts hochgeladen', async (t) => {
  const photoMsg = (id) => viewOnceMsg(id, { image: jpeg(2000), width: 100, height: 100 });
  const nack = async (ctx, txn) => {
    const ack = (await ctx.a.waitFor((p) => p.$type === 'net-ack' && p.txn === txn, 5000, `NetAck ${txn}`)).payload;
    assert.equal(ack.ok, false);
    assert.equal(ack.error.code, 'unsupported');
    assert.equal(ack.error.retryable, false);
    return ack.error.message;
  };

  // Bridge ohne viewoncesend.v1 (älter): wie bisher nicht – aber mit gezieltem Grund.
  const old = await setup(t, { feature: false });
  assert.ok(!old.hello.features.includes('viewoncesend.v1'), 'kein viewoncesend.v1 im NetHello');
  send(old, photoMsg('txn-old'));
  assert.equal(await nack(old, 'txn-old'), '„Einmal ansehen“ kann die Bridge für WhatsApp nicht senden');

  // Netz ohne caps.viewOnceSend (Matrix).
  const mx = await setup(t, { caps: { ffmpeg: false }, network: 'matrix' });
  send(mx, photoMsg('txn-mx'));
  assert.equal(await nack(mx, 'txn-mx'), '„Einmal ansehen“ gibt es bei Matrix nicht');

  // Signal: ohne viewOnceKinds nur Foto und Video – keine Sprachnachricht; ein Chat mit caps.viewOnceSend: false; Status-Chat.
  const sg = await setup(t, { caps: { ffmpeg: true, viewOnceSend: true }, network: 'signal' });
  send(sg, viewOnceMsg('txn-sg-voice', { audio: Buffer.from('OggS1234'), audioDurationMs: 1000 }));
  assert.equal(await nack(sg, 'txn-sg-voice'), 'Sprachnachrichten zum einmaligen Anhören gibt es bei Signal nicht');
  const group = '!gruppe:bridge.meshup.invalid';
  sg.bridge.emitDurable('net.chat', { chatId: group, network: 'signal', kind: 'group', login: sg.bridge.login, name: 'Gruppe', caps: { reply: 2, viewOnceSend: false } });
  await until(() => sg.gw.state.data.chats[group], 3000, 'Gruppe im Spiegel');
  send(sg, photoMsg('txn-sg-group'), group);
  assert.equal(await nack(sg, 'txn-sg-group'), '„Einmal ansehen“ geht in diesem Chat nicht');
  const { chatId: status } = sg.bridge.setupStatus();
  await until(() => sg.gw.state.data.chats[status], 3000, 'Status-Chat im Spiegel');
  send(sg, photoMsg('txn-sg-status'), status);
  assert.equal(await nack(sg, 'txn-sg-status'), '„Einmal ansehen“ geht in diesem Chat nicht');
  send(sg, viewOnceMsg('txn-sg-pdf', { file: offer({ mime: 'application/pdf', name: 'a.pdf' }) }));
  assert.equal(await nack(sg, 'txn-sg-pdf'), 'Als „Einmal ansehen“ gehen nur Fotos, Videos und Sprachnachrichten');

  // Ein Foto im Einzelchat geht bei Signal.
  send(sg, photoMsg('txn-sg-ok'));
  await until(() => sg.bridge.sent.some((s) => s.txn === 'txn-sg-ok'), 6000, 'net.send Signal-Foto');

  for (const ctx of [old, mx, sg]) {
    assert.deepEqual(ctx.bridge.sent.filter((s) => s.txn !== 'txn-sg-ok').map((s) => s.txn), [], 'nichts an die Bridge');
  }
  assert.equal(old.bridge.uploaded.length + mx.bridge.uploaded.length, 0, 'nichts hochgeladen');
  assert.equal(sg.bridge.uploaded.length, 1, 'nur das erlaubte Foto hochgeladen');
});
