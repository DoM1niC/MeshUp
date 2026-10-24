'use strict';

/**
 * Eigene Emoji der Netze (Bridge-Link 1.19, emoji.v1): NetContent.emojiSpans → Payload.Message.emojis bzw. Payload.Edit.emojis
 * (CustomEmoji mit Bild), NetContent.emojiUri → Payload.Reaction.emojiImage. Kodierung (leere Liste fehlt), Übersetzung, die
 * Vektoren der Bridge und der Weg durch das Gateway mit simulierter Bridge (fake-bridge.js) und App (sim-device.js): Bilder
 * per media.get geholt und je URI nur einmal, ohne Bild bleibt der Kurzname Text. Dazu ein Regressionstest für Ereignisse,
 * deren vorbereitetes Medium kein Payload ergibt (Status mit Sprachnachricht – vorher eine Endlosschleife der Verbindung).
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
const plain = (x) => JSON.parse(JSON.stringify(x));

async function until(cond, timeoutMs = 5000, what = 'Bedingung') {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (await cond()) return;
    await wait(20);
  }
  throw new Error(`${what} nicht erfüllt`);
}

const ANNA = `@steam_76561198000000002:${SERVER}`;
const PNG = Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), crypto.randomBytes(200)]);
const PNG2 = Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), crypto.randomBytes(120)]);
const HAPPY = `mxc://${SERVER}/dhappy`;
const SAD = `mxc://${SERVER}/dsad`;

test('CustomEmoji: kodiert wie in der App, leere Liste und fehlendes Bild werden nicht geschrieben', () => {
  const msg = { $type: 'msg', id: 'm', sentAt: 1, text: 'gg :steamhappy:' };
  assert.ok(payload.encodePayload(msg).equals(payload.encodePayload({ ...msg, emojis: [] })), 'leer wird nicht geschrieben');
  const emojis = [{ start: 3, length: 12, name: ':steamhappy:', image: PNG }, { start: 3, length: 12, name: ':steamhappy:', animated: true }];
  const back = payload.decodePayload(payload.encodePayload({ ...msg, emojis }, payload.BYTE_STRINGS));
  assert.equal(back.emojis.length, 2);
  assert.ok(Buffer.from(back.emojis[0].image).equals(PNG));
  assert.equal(back.emojis[1].image, null);
  assert.equal(back.emojis[1].animated, true);
  const react = { $type: 'react', messageId: 'm', emoji: ':steamhappy:', at: 5 };
  assert.ok(payload.encodePayload(react).equals(payload.encodePayload({ ...react, emojiImage: null })));
  assert.ok(Buffer.from(payload.decodePayload(payload.encodePayload({ ...react, emojiImage: PNG })).emojiImage).equals(PNG));
  const edit = { $type: 'edit', id: 'm', text: 'neu :x:', editedAt: 2 };
  assert.ok(payload.encodePayload(edit).equals(payload.encodePayload({ ...edit, emojis: [] })));
});

test('NetContent → Payload: emojiSpans mit Bild werden emojis (Bild je name einmal), ohne Bild bleibt Text', () => {
  const ev = { eventId: '$e:x', at: 5, chatId: '!c:x' };
  const text = 'gg 😀 :steamhappy: :steamsad: :steamhappy:';
  const spans = [
    { start: 6, length: 12, name: ':steamhappy:', uri: HAPPY },
    { start: 19, length: 10, name: ':steamsad:', uri: SAD },
    { start: 30, length: 12, name: ':steamhappy:', uri: HAPPY },
    { start: 7, length: 3, name: 'tea', uri: HAPPY }, // überlappt
    { start: 0, length: 2, name: 'xx', uri: HAPPY }, // Text passt nicht
  ];
  assert.equal(text.substr(6, 12), ':steamhappy:');
  const images = new Map([[HAPPY, PNG]]);
  const msg = translate.contentToPayload({ ...ev, inner: { type: 'msg', text, emojiSpans: spans } }, null, { emojiImages: images }).inner;
  assert.deepEqual(msg.emojis.map((e) => [e.start, e.length, e.name, !!e.image]), [[6, 12, ':steamhappy:', true], [30, 12, ':steamhappy:', false]]);
  assert.equal(msg.text, text, 'der Text bleibt, wie er ist');
  // Ohne Bilder (Gateway ohne Abruf): keine emojis.
  assert.equal(translate.contentToPayload({ ...ev, inner: { type: 'msg', text, emojiSpans: spans } }).inner.emojis, undefined);
  // Bildunterschrift hinter der Beschreibung des Mediums: Die Spans rücken mit.
  const cap = translate.contentToPayload({ ...ev, inner: { type: 'msg', text: 'schau :steamhappy:', media: { uri: 'mxc://x/1', kind: 'image' }, emojiSpans: [{ start: 6, length: 12, name: ':steamhappy:', uri: HAPPY }] } }, null, { emojiImages: images }).inner;
  assert.equal(cap.text.substr(cap.emojis[0].start, cap.emojis[0].length), ':steamhappy:');
  // Bearbeitung und Reaktion.
  const edit = translate.contentToPayload({ ...ev, inner: { type: 'edit', id: '$m:x', text: 'neu :steamhappy:', editedAt: 7, emojiSpans: [{ start: 4, length: 12, name: ':steamhappy:', uri: HAPPY }] } }, null, { emojiImages: images }).inner;
  assert.deepEqual(edit.emojis.map((e) => e.start), [4]);
  const react = translate.contentToPayload({ ...ev, inner: { type: 'react', messageId: '$m:x', emoji: ':steamhappy:', emojiUri: HAPPY, at: 9 } }, null, { emojiImages: images }).inner;
  assert.equal(react.emoji, ':steamhappy:');
  assert.ok(react.emojiImage.equals(PNG));
  const gone = translate.contentToPayload({ ...ev, inner: { type: 'react', messageId: '$m:x', emoji: '', emojiUri: HAPPY, at: 9 } }, null, { emojiImages: images }).inner;
  assert.equal(gone.emojiImage, undefined, 'zurückgenommen: kein Bild');
  assert.deepEqual(translate.emojiUris({ type: 'msg', emojiSpans: spans }).sort(), [HAPPY, SAD].sort());
  assert.deepEqual(translate.emojiUris({ type: 'react', emoji: ':x:', emojiUri: SAD }), [SAD]);
  assert.deepEqual(translate.emojiUris({ type: 'react', emoji: '', emojiUri: SAD }), []);
});

/** Vektoren der Bridge (Bridge-Link 1.19, test/vectors/bridge-link.json). */
const BRIDGE = require('./vectors/bridge-link.json').filter((v) => v.name.includes('emoji'));

test('Vektoren der Bridge: emojiSpans und emojiUri werden emojis bzw. emojiImage an denselben Stellen', () => {
  assert.ok(BRIDGE.some((v) => v.name === 'hello-bridge-emoji' && v.decoded.b.features.includes('emoji.v1')));
  const events = BRIDGE.filter((v) => v.type === 'net.event').map((v) => [v.name, v.decoded.b]);
  assert.ok(events.length >= 4);
  for (const [name, ev] of events) {
    const c = ev.inner;
    const images = new Map(translate.emojiUris(c).map((u) => [u, PNG]));
    const { inner } = translate.contentToPayload(ev, null, { emojiImages: images });
    if (c.type === 'react') {
      if (c.emoji) assert.ok(inner.emojiImage.equals(PNG), name);
      else assert.equal(inner.emojiImage, undefined, name);
      continue;
    }
    const spans = c.emojiSpans || [];
    assert.equal((inner.emojis || []).length, spans.length, name);
    (inner.emojis || []).forEach((e, i) => {
      assert.equal(inner.text.substr(e.start, e.length), c.text.substr(spans[i].start, spans[i].length), name);
      assert.equal(e.name, spans[i].name, name);
      assert.equal(!!e.animated, !!spans[i].animated, name);
    });
    const back = payload.decodePayload(payload.encodePayload(inner, payload.BYTE_STRINGS));
    assert.equal((back.emojis || []).length, spans.length, name);
  }
});

let seq = 0;

async function setup(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gw-em-${process.pid}-${seq++}-`));
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const socketPath = path.join(dir, 'link.sock');
  const bridge = new FakeBridge({ socketPath });
  bridge.network = 'steam';
  bridge.features.push('emoji.v1');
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
  const chatId = `!dm${crypto.randomBytes(4).toString('hex')}:${SERVER}`;
  bridge.emitDurable('net.chat', { chatId, network: 'steam', kind: 'dm', login: bridge.login, name: 'Anna', dmWith: ANNA,
    members: [{ id: bridge.owner, membership: 'join' }, { id: ANNA, name: 'Anna', membership: 'join' }] });
  await until(() => gw.state.data.chats[chatId], 3000, 'Chat im Spiegel');
  t.after(async () => {
    a.close();
    await gw.stop();
    bridge.close();
    relay.close();
    fs.rmSync(dir, { recursive: true, force: true });
  });
  return { gw, bridge, B, a, chatId, hello };
}

const newId = () => `$${crypto.randomBytes(12).toString('base64url')}:${SERVER}`;

test('Durch das Gateway: Emoticons im Text und als Reaktion mit Bild, je URI einmal geholt; fehlendes Bild bleibt Text', async (t) => {
  const ctx = await setup(t);
  assert.ok(ctx.bridge.hellos.at(-1).features.includes('emoji.v1'), 'Gateway nennt emoji.v1');
  assert.ok(ctx.bridge.hellos.at(-1).minor >= 19, 'Gateway spricht mindestens 1.19');
  ctx.bridge.addMedia(PNG, 'image/png', { uri: HAPPY });
  ctx.bridge.addMedia(PNG2, 'image/png', { uri: SAD });
  const missing = `mxc://${SERVER}/dfehlt`;

  // 1) Nachricht mit zwei Emoticons (eins doppelt) und einem, dessen Bild fehlt.
  const text = 'gg :steamhappy: :steamsad: :steamhappy: :fehlt:';
  const eventId = newId();
  ctx.bridge.emitDurable('net.event', { network: 'steam', chatId: ctx.chatId, eventId, sender: ANNA, at: Date.now(),
    inner: { type: 'msg', text, emojiSpans: [
      { start: 3, length: 12, name: ':steamhappy:', uri: HAPPY },
      { start: 16, length: 10, name: ':steamsad:', uri: SAD },
      { start: 27, length: 12, name: ':steamhappy:', uri: HAPPY },
      { start: 40, length: 7, name: ':fehlt:', uri: missing },
    ] } });
  const got = await ctx.a.waitFor((p) => p.$type === 'net-ev' && p.eventId === eventId, 6000, 'Nachricht');
  const msg = payload.decodePayload(got.payload.inner);
  assert.equal(msg.text, text);
  assert.deepEqual(msg.emojis.map((e) => [e.start, e.name, e.image ? Buffer.from(e.image).length : 0]),
    [[3, ':steamhappy:', PNG.length], [16, ':steamsad:', PNG2.length], [27, ':steamhappy:', 0]]);
  assert.ok(Buffer.from(msg.emojis[0].image).equals(PNG));

  // 2) Reaktion mit Bild; dasselbe Bild kommt aus dem Zwischenspeicher (kein zweites media.get).
  const before = ctx.bridge.mediaGets.filter((g) => g.uri === HAPPY).length;
  const reactId = newId();
  ctx.bridge.emitDurable('net.event', { network: 'steam', chatId: ctx.chatId, eventId: reactId, sender: ANNA, at: Date.now(),
    inner: { type: 'react', messageId: eventId, emoji: ':steamhappy:', emojiUri: HAPPY, at: Date.now() } });
  const r = await ctx.a.waitFor((p) => p.$type === 'net-ev' && p.eventId === reactId, 6000, 'Reaktion');
  const react = payload.decodePayload(r.payload.inner);
  assert.equal(react.emoji, ':steamhappy:');
  assert.ok(Buffer.from(react.emojiImage).equals(PNG));
  assert.equal(ctx.bridge.mediaGets.filter((g) => g.uri === HAPPY).length, before, 'aus dem Zwischenspeicher');

  // 3) Verlauf: auch dort mit Bild.
  const bfId = newId();
  ctx.bridge.emitDurable('net.backfill', { chatId: ctx.chatId, events: [{ network: 'steam', chatId: ctx.chatId, eventId: bfId, sender: ANNA, at: Date.now() - 60000,
    inner: { type: 'msg', text: 'alt :steamsad:', emojiSpans: [{ start: 4, length: 10, name: ':steamsad:', uri: SAD }] } }] });
  const bf = await ctx.a.waitFor((p) => p.$type === 'net-bf' && p.chatId === ctx.chatId, 6000, 'Verlauf');
  const old = payload.decodePayload(bf.payload.events.find((e) => e.eventId === bfId).inner);
  assert.deepEqual(plain(old.emojis.map((e) => [e.start, e.name])), [[4, ':steamsad:']]);
  assert.ok(Buffer.from(old.emojis[0].image).equals(PNG2));
});

test('Status mit Sprachnachricht (Medium inline vorbereitet, aber kein Status-Payload): Hinweis statt Endlosschleife', async (t) => {
  // Vorher: prepareMedia lieferte {audio}, storyPayload kein inner – p.inner.length warf, die Verbindung zur Bridge begann
  // bei derselben Nachricht immer wieder von vorn.
  const ctx = await setup(t);
  const ogg = Buffer.concat([Buffer.from('OggS'), crypto.randomBytes(300)]);
  const uri = ctx.bridge.addMedia(ogg, 'audio/ogg');
  const eventId = newId();
  ctx.bridge.emitDurable('net.event', { network: 'whatsapp', chatId: ctx.chatId, eventId, sender: ANNA, at: Date.now(),
    inner: { type: 'story', media: { uri, kind: 'audio', mime: 'audio/ogg; codecs=opus', size: ogg.length, voice: true, durationMs: 3000 } } });
  const got = await ctx.a.waitFor((p) => p.$type === 'net-ev' && p.eventId === eventId, 6000, 'Hinweis zum Status');
  assert.equal(got.payload.inner, null);
  assert.equal(got.payload.notice.kind, 'story');
  // Danach geht es weiter (keine Schleife bei derselben Nachricht).
  const next = newId();
  ctx.bridge.emitDurable('net.event', { network: 'steam', chatId: ctx.chatId, eventId: next, sender: ANNA, at: Date.now(), inner: { type: 'msg', text: 'weiter' } });
  await ctx.a.waitFor((p) => p.$type === 'net-ev' && p.eventId === next, 6000, 'nächste Nachricht');
});
