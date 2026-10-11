'use strict';

/**
 * Erwähnungen in Netz-Chats (Bridge-Link 1.13, mentions.v1): NetContent.mentionSpans ⇄ Payload.Message.mentions bzw.
 * Payload.Edit.mentions – Kodierung wie in der App (leere Liste wird nicht geschrieben), Übersetzung und der Weg durch das
 * Gateway mit simulierter Bridge (fake-bridge.js) und simuliertem App-Gerät (sim-device.js): ausgehend nur an eine Bridge mit
 * dem Feature (sonst nur der Text mit „@Name“), eingehend, bearbeitet und als Echo an die eigenen Geräte.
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
/** CBOR der Bridge liest Maps ohne Prototyp – für deepEqual als gewöhnliche Objekte. */
const plain = (x) => JSON.parse(JSON.stringify(x));

async function until(cond, timeoutMs = 5000, what = 'Bedingung') {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (await cond()) return;
    await wait(20);
  }
  throw new Error(`${what} nicht erfüllt`);
}

const OWNER = `@a_00000000:${SERVER}`;
const ANNA = `@whatsapp_lid-111:${SERVER}`;
const BEA = `@whatsapp_lid-222:${SERVER}`;

test('Mention: kodiert wie in der App, leere Liste fehlt (ältere Versionen bleiben bytegleich)', () => {
  const plain = { $type: 'msg', id: 'm', sentAt: 1, groupId: 'g', text: '@Anna hallo' };
  const withMentions = { ...plain, mentions: [{ id: 'a'.repeat(64), start: 0, length: 5 }] };
  assert.ok(payload.encodePayload(plain).equals(payload.encodePayload({ ...plain, mentions: [] })), 'leer wird nicht geschrieben');
  const back = payload.decodePayload(payload.encodePayload(withMentions));
  assert.deepEqual(back.mentions, withMentions.mentions);
  assert.deepEqual(payload.decodePayload(payload.encodePayload(plain)).mentions, []);
  const edit = { $type: 'edit', id: 'm', text: '@Bea neu', editedAt: 5 };
  assert.ok(payload.encodePayload(edit).equals(payload.encodePayload({ ...edit, mentions: [] })));
  assert.deepEqual(payload.decodePayload(payload.encodePayload({ ...edit, mentions: [{ id: '*', start: 0, length: 4 }] })).mentions, [{ id: '*', start: 0, length: 4 }]);
});

test('Payload → NetContent: mentionSpans und IDs nur mit mentions.v1, „*“ nur als Span, Ungültiges fällt weg', () => {
  const text = '@Anna und @alle: 😀 @Bea';
  const p = {
    $type: 'msg',
    id: 'm',
    sentAt: 1,
    text,
    mentions: [
      { id: ANNA, start: 0, length: 5 },
      { id: '*', start: 10, length: 5 },
      // Emoji davor: zwei UTF-16-Einheiten – die Lage zählt wie in Kotlin und JavaScript.
      { id: BEA, start: 20, length: 4 },
      { id: BEA, start: 21, length: 3 }, // überlappt
      { id: ANNA, start: 6, length: 3 }, // kein „@“ am Anfang
      { id: ANNA, start: 22, length: 9 }, // ragt über das Ende
    ],
  };
  assert.equal(text.slice(20, 24), '@Bea');
  const c = translate.payloadToContent(p, null, { mentions: true });
  assert.deepEqual(c.mentionSpans, [{ id: ANNA, start: 0, length: 5 }, { id: '*', start: 10, length: 5 }, { id: BEA, start: 20, length: 4 }]);
  assert.deepEqual(c.mentions, [ANNA, BEA]);
  assert.equal(c.text, text);
  const old = translate.payloadToContent(p, null, {});
  assert.equal(old.mentionSpans, undefined, 'Bridge ohne Feature: nur der Text');
  assert.equal(old.mentions, undefined);
  assert.equal(old.text, text);
  // Nur „@alle“: Spans ja, IDs keine.
  const all = translate.payloadToContent({ $type: 'msg', id: 'm2', sentAt: 1, text: '@alle los', mentions: [{ id: '*', start: 0, length: 5 }] }, null, { mentions: true });
  assert.deepEqual(all.mentionSpans, [{ id: '*', start: 0, length: 5 }]);
  assert.equal(all.mentions, undefined);
  // Bearbeitet: dieselben Felder.
  const e = translate.payloadToContent({ $type: 'edit', id: 'm', text: 'Neu: @Bea', editedAt: 9, mentions: [{ id: BEA, start: 5, length: 4 }] }, null, { mentions: true });
  assert.deepEqual([e.type, e.mentionSpans, e.mentions], ['edit', [{ id: BEA, start: 5, length: 4 }], [BEA]]);
  assert.equal(translate.payloadToContent({ $type: 'edit', id: 'm', text: 'Neu: @Bea', editedAt: 9, mentions: [{ id: BEA, start: 5, length: 4 }] }, null, {}).mentionSpans, undefined);
});

test('NetContent → Payload: mentionSpans werden mentions, auch an Bildunterschriften und Bearbeitungen', () => {
  const ev = { eventId: '$e:x', at: 5, chatId: '!c:x' };
  const msg = translate.contentToPayload({ ...ev, inner: { type: 'msg', text: 'Hi @Dominic', mentionSpans: [{ id: OWNER, start: 3, length: 8 }], mentions: [OWNER] } }).inner;
  assert.deepEqual(msg.mentions, [{ id: OWNER, start: 3, length: 8 }]);
  assert.deepEqual(payload.decodePayload(payload.encodePayload(msg, payload.BYTE_STRINGS)).mentions, msg.mentions, 'so kommt es in der App an');
  // Medium ohne Vorbereitung: Beschreibung davor, die Erwähnung rückt mit.
  const caption = translate.contentToPayload({ ...ev, inner: { type: 'msg', text: '@Anna schau', media: { uri: 'mxc://x/1', kind: 'image' }, mentionSpans: [{ id: ANNA, start: 0, length: 5 }] } }).inner;
  assert.equal(caption.text, '📷 Bild – @Anna schau');
  assert.equal(caption.text.substr(caption.mentions[0].start, caption.mentions[0].length), '@Anna');
  // Umfrage: der Text ist die Frage, Erwähnungen gibt es dort nicht.
  const poll = translate.contentToPayload({ ...ev, inner: { type: 'msg', text: '@Anna?', poll: { options: [{ id: '1', text: 'a' }, { id: '2', text: 'b' }] }, mentionSpans: [{ id: ANNA, start: 0, length: 5 }] } }).inner;
  assert.equal(poll.mentions, undefined);
  const edit = translate.contentToPayload({ ...ev, inner: { type: 'edit', id: '$m:x', text: '@alle bitte', editedAt: 7, mentionSpans: [{ id: '*', start: 0, length: 5 }] } }).inner;
  assert.deepEqual(edit.mentions, [{ id: '*', start: 0, length: 5 }]);
  assert.equal(translate.contentToPayload({ ...ev, inner: { type: 'edit', id: '$m:x', text: 'ohne', editedAt: 7 } }).inner.mentions, undefined);
});

test('Payload → NetContent: Erwähnungen in Bildunterschriften – Foto, Teil eines Albums, Datei; ohne Bildunterschrift keine', () => {
  const caption = '@Anna schau, @alle 😀';
  const spans = [{ id: ANNA, start: 0, length: 5 }, { id: '*', start: 13, length: 5 }];
  const photo = { uri: 'mxc://x/foto', kind: 'image', mime: 'image/jpeg', size: 1234, w: 1600, h: 1200 };
  // Foto mit Bildunterschrift (inline hochgeladen): die Spans an der Bildunterschrift, das Medium daneben.
  const c = translate.payloadToContent({ $type: 'msg', id: 'm', sentAt: 1, text: caption, image: Buffer.from([0xff, 0xd8, 0xff]), mentions: spans }, photo, { mentions: true });
  assert.deepEqual([c.text, c.media.uri], [caption, 'mxc://x/foto']);
  assert.deepEqual(c.mentionSpans, spans);
  assert.deepEqual(c.mentions, [ANNA]);
  // Teil eines Albums (album.v1): jeder Teil trägt seine eigene Bildunterschrift samt Erwähnungen.
  const part = translate.payloadToContent(
    { $type: 'msg', id: 'm2', sentAt: 1, text: '@Bea', image: Buffer.from([0xff, 0xd8, 0xff]), album: { id: 'ab'.repeat(16), index: 1, count: 3 }, mentions: [{ id: BEA, start: 0, length: 4 }] },
    photo,
    { mentions: true, album: true },
  );
  assert.deepEqual([part.album.index, part.mentionSpans, part.mentions], [1, [{ id: BEA, start: 0, length: 4 }], [BEA]]);
  // Datei-Angebot (Video, Dokument): ebenso.
  const file = translate.payloadToContent(
    { $type: 'msg', id: 'm3', sentAt: 1, text: caption, file: { name: 'clip.mp4', mime: 'video/mp4' }, mentions: spans },
    { uri: 'mxc://x/clip', kind: 'video', mime: 'video/mp4', size: 99 },
    { mentions: true },
  );
  assert.deepEqual([file.media.kind, file.mentionSpans], ['video', spans]);
  // Bridge ohne mentions.v1: nur die Bildunterschrift mit „@Name“.
  const old = translate.payloadToContent({ $type: 'msg', id: 'm4', sentAt: 1, text: caption, image: Buffer.from([0xff, 0xd8, 0xff]), mentions: spans }, photo, {});
  assert.deepEqual([old.text, old.mentionSpans, old.mentions], [caption, undefined, undefined]);
  // Medium ohne Bildunterschrift: keine Erwähnungen, auch wenn welche mitkämen.
  const bare = translate.payloadToContent({ $type: 'msg', id: 'm5', sentAt: 1, image: Buffer.from([0xff, 0xd8, 0xff]), mentions: spans }, photo, { mentions: true });
  assert.deepEqual([bare.text, bare.mentionSpans], [undefined, undefined]);
});

/** Vektoren der Bridge (Bridge-Link 1.13, test/vectors/bridge-link.json): genau das, was sie schickt bzw. erwartet. */
const BRIDGE = require('./vectors/bridge-link.json').filter((v) => v.name.includes('mention'));

test('Vektoren der Bridge: Erwähnungen aus dem Netz werden zu mentions, dieselben Stellen im Text', () => {
  const events = BRIDGE.filter((v) => v.type === 'net.event').map((v) => [v.name, v.decoded.b]);
  for (const v of BRIDGE.filter((x) => x.type === 'net.backfill')) v.decoded.b.events.forEach((ev, i) => events.push([`${v.name}[${i}]`, ev]));
  assert.ok(events.length >= 8, 'Vektoren mit Erwähnungen');
  for (const [name, ev] of events) {
    const c = ev.inner;
    const { inner } = translate.contentToPayload(ev);
    assert.ok(inner, name);
    const text = inner.text;
    assert.equal(inner.mentions.length, c.mentionSpans.length, name);
    inner.mentions.forEach((m, i) => {
      const src = c.mentionSpans[i];
      assert.equal(m.id, src.id, name);
      // Dieselbe Stelle wie im Text der Bridge – auch hinter der Beschreibung eines Mediums („📷 Bild – …“).
      assert.equal(text.substr(m.start, m.length), c.text.substr(src.start, src.length), name);
      assert.equal(text[m.start], '@', name);
    });
    // So kommt es in der App an (Medien als Byte-String wie im NetEvent).
    assert.deepEqual(plain(payload.decodePayload(payload.encodePayload(inner, payload.BYTE_STRINGS)).mentions), plain(inner.mentions), name);
  }
});

test('Vektoren der Bridge: was die App sendet, wird genau der NetContent, den die Bridge erwartet', () => {
  const sends = BRIDGE.filter((v) => v.type === 'net.send');
  assert.ok(sends.length >= 2);
  for (const v of sends) {
    const want = v.decoded.b.inner;
    const p = want.type === 'edit'
      ? { $type: 'edit', id: want.id, text: want.text, editedAt: 1, mentions: want.mentionSpans }
      : { $type: 'msg', id: 'txn', sentAt: 1, text: want.text, mentions: want.mentionSpans };
    const c = translate.payloadToContent(payload.decodePayload(payload.encodePayload(p)), null, { mentions: true });
    assert.deepEqual(plain(c.mentionSpans), plain(want.mentionSpans), v.name);
    assert.deepEqual(plain(c.mentions), plain(want.mentions), v.name);
    assert.equal(c.text, want.text, v.name);
  }
});

let seq = 0;

/** Gateway mit Bridge (mit bzw. ohne mentions.v1), Konto A gekoppelt, eine Netz-Gruppe mit Anna und Bea. */
async function setup(t, { feature = true } = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gw-mn-${process.pid}-${seq++}-`));
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const socketPath = path.join(dir, 'link.sock');
  const bridge = new FakeBridge({ socketPath });
  if (feature) bridge.features.push('mentions.v1');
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
  const chatId = `!grp${crypto.randomBytes(4).toString('hex')}:${SERVER}`;
  bridge.emitDurable('net.chat', {
    chatId,
    network: 'whatsapp',
    kind: 'group',
    login: bridge.login,
    name: 'Familie',
    members: [{ id: bridge.owner, membership: 'join' }, { id: ANNA, name: 'Anna', membership: 'join' }, { id: BEA, name: 'Bea', membership: 'join' }],
  });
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

test('Durch das Gateway: Erwähnungen aus der App an die Bridge, aus WhatsApp an die App, bearbeitet und als Echo', async (t) => {
  const ctx = await setup(t);
  assert.ok(ctx.bridge.hellos.at(-1).features.includes('mentions.v1'), 'Gateway nennt mentions.v1');
  assert.ok(ctx.bridge.hellos.at(-1).minor >= 13, 'Gateway spricht mindestens 1.13');
  assert.ok(ctx.hello.features.includes('mentions.v1'), 'mentions.v1 im NetHello');

  // 1) Aus der App: „@Anna“ und „@alle“ mit den IDs aus NetChat.members.
  const text = '@Anna und @alle: Essen ist fertig';
  const m = { $type: 'msg', id: 'txn-mn', sentAt: Date.now(), text, mentions: [{ id: ANNA, start: 0, length: 5 }, { id: '*', start: 10, length: 5 }] };
  ctx.a.send(ctx.B, { $type: 'net-send', chatId: ctx.chatId, txn: m.id, inner: payload.encodePayload(m) });
  await until(() => ctx.bridge.sent.some((s) => s.txn === 'txn-mn'), 6000, 'net.send');
  const s = ctx.bridge.sent.find((x) => x.txn === 'txn-mn');
  assert.equal(s.inner.text, text);
  assert.deepEqual(plain(s.inner.mentionSpans), m.mentions);
  assert.deepEqual(plain(s.inner.mentions), [ANNA]);

  // Echo an die eigenen Geräte (fromMe, txn): mit den Erwähnungen, wie sie ins Netz gingen.
  const echo = await ctx.a.waitFor((p) => p.$type === 'net-ev' && p.txn === 'txn-mn', 6000, 'Echo');
  assert.equal(echo.payload.fromMe, true);
  assert.deepEqual(plain(payload.decodePayload(echo.payload.inner).mentions), m.mentions);

  // 2) Aus WhatsApp: Anna erwähnt mich (Besitzer-ID).
  const eventId = `$${crypto.randomBytes(12).toString('base64url')}:${SERVER}`;
  ctx.bridge.emitDurable('net.event', { network: 'whatsapp', chatId: ctx.chatId, eventId, sender: ANNA, at: Date.now(),
    inner: { type: 'msg', text: 'Hallo @Dominic 👋', mentions: [ctx.bridge.owner], mentionSpans: [{ id: ctx.bridge.owner, start: 6, length: 8 }] } });
  const got = await ctx.a.waitFor((p) => p.$type === 'net-ev' && p.eventId === eventId, 6000, 'Nachricht aus WhatsApp');
  const msg = payload.decodePayload(got.payload.inner);
  assert.deepEqual(plain(msg.mentions), [{ id: ctx.bridge.owner, start: 6, length: 8 }]);
  assert.equal(msg.text.substr(6, 8), '@Dominic');

  // 3) Bearbeitet – aus der App und aus dem Netz.
  const edit = { $type: 'edit', id: 'txn-mn', text: 'Jetzt: @Bea', editedAt: Date.now(), mentions: [{ id: BEA, start: 7, length: 4 }] };
  ctx.a.send(ctx.B, { $type: 'net-send', chatId: ctx.chatId, txn: 'txn-edit', inner: payload.encodePayload(edit) });
  await until(() => ctx.bridge.sent.some((x) => x.txn === 'txn-edit'), 6000, 'net.send Bearbeitung');
  const se = ctx.bridge.sent.find((x) => x.txn === 'txn-edit');
  assert.deepEqual(plain([se.inner.type, se.inner.mentionSpans, se.inner.mentions]), ['edit', edit.mentions, [BEA]]);
  const editId = `$${crypto.randomBytes(12).toString('base64url')}:${SERVER}`;
  ctx.bridge.emitDurable('net.event', { network: 'whatsapp', chatId: ctx.chatId, eventId: editId, sender: ANNA, at: Date.now(),
    inner: { type: 'edit', id: eventId, text: '@alle Hallo', editedAt: Date.now(), mentionSpans: [{ id: '*', start: 0, length: 5 }] } });
  const gotEdit = await ctx.a.waitFor((p) => p.$type === 'net-ev' && p.eventId === editId, 6000, 'Bearbeitung aus WhatsApp');
  const e = payload.decodePayload(gotEdit.payload.inner);
  assert.equal(e.$type, 'edit');
  assert.deepEqual(plain(e.mentions), [{ id: '*', start: 0, length: 5 }]);
});

test('Durch das Gateway: Foto mit Erwähnungen in der Bildunterschrift – erst hochgeladen, dann mit mentionSpans, Echo mit mentions', async (t) => {
  const ctx = await setup(t);
  const photo = Buffer.concat([Buffer.from([0xff, 0xd8, 0xff, 0xe0]), crypto.randomBytes(4000), Buffer.from([0xff, 0xd9])]);
  const caption = '@Bea schau mal, @alle';
  const mentions = [{ id: BEA, start: 0, length: 4 }, { id: '*', start: 16, length: 5 }];
  const m = { $type: 'msg', id: 'txn-cap', sentAt: Date.now(), text: caption, image: photo, imageWidth: 40, imageHeight: 30, mentions };
  ctx.a.send(ctx.B, { $type: 'net-send', chatId: ctx.chatId, txn: m.id, inner: payload.encodePayload(m) });
  await until(() => ctx.bridge.sent.some((s) => s.txn === 'txn-cap'), 6000, 'net.send mit Foto');
  const s = ctx.bridge.sent.find((x) => x.txn === 'txn-cap');
  assert.ok(ctx.bridge.uploaded.find((u) => u.uri === s.inner.media.uri).bytes.equals(photo), 'das Foto liegt bei der Bridge');
  assert.equal(s.inner.text, caption);
  assert.deepEqual(plain(s.inner.mentionSpans), mentions);
  assert.deepEqual(plain(s.inner.mentions), [BEA]);
  // Echo an die eigenen Geräte: das Foto, wie es geschickt wurde, die Erwähnungen an der Bildunterschrift.
  const echo = await ctx.a.waitFor((p) => p.$type === 'net-ev' && p.txn === 'txn-cap', 6000, 'Echo');
  const back = payload.decodePayload(echo.payload.inner);
  assert.equal(back.text, caption);
  assert.deepEqual(plain(back.mentions), mentions);
});

test('Bridge ohne mentions.v1: nur der Text mit „@Name“, ohne mentionSpans und mentions', async (t) => {
  const ctx = await setup(t, { feature: false });
  assert.ok(!ctx.hello.features.includes('mentions.v1'));
  const m = { $type: 'msg', id: 'txn-old', sentAt: Date.now(), text: '@Bea kommst du?', mentions: [{ id: BEA, start: 0, length: 4 }] };
  ctx.a.send(ctx.B, { $type: 'net-send', chatId: ctx.chatId, txn: m.id, inner: payload.encodePayload(m) });
  await until(() => ctx.bridge.sent.some((s) => s.txn === 'txn-old'), 6000, 'net.send');
  const s = ctx.bridge.sent.find((x) => x.txn === 'txn-old');
  assert.equal(s.inner.text, '@Bea kommst du?');
  assert.equal(s.inner.mentionSpans, undefined);
  assert.equal(s.inner.mentions, undefined);
});
