'use strict';

// Handy-Simulator (tools/phone-sim.js), Stufe 35: Sticker wie DesktopApi – Nachrichten mit sticker, „media“ mit sticker,
// „stickers“, „stickerMedia“, „stickerSend“, „stickerFav“, „stickerToPack“, „stickerCreate“ und das Ereignis „stickers“;
// dazu die Angaben, die der Editor für „stickerCreate“ baut (stickermask.js createParams).
const test = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const { demoHandler, demoStickerPng } = require('../tools/phone-sim');
const { createParams: stickerCreateParams } = require('../src/renderer/stickermask');

const ask = async (h, req) => h(req);
const sha = (b) => crypto.createHash('sha256').update(b).digest('hex');
const webp = () => Buffer.concat([Buffer.from('RIFF'), Buffer.from([20, 0, 0, 0]), Buffer.from('WEBPVP8L'), Buffer.alloc(12, 1)]);

function setup() {
  const events = [];
  const h = demoHandler(null, null, null, (m) => events.push(m));
  h.stickerLoadMs = 20;
  const ids = h.addStickerDemo();
  return { h, events, ids };
}

test('Nachrichten tragen sticker: Foto-Sticker als Art 1, große bzw. Lottie als Datei; Medium per „media“ mit sticker', async () => {
  const { h, ids } = setup();
  const list = (await ask(h, { t: 'open', chat: 'aa11' })).messages;
  const byId = (id) => list.find((m) => m.id === id);
  const sk1 = byId('sk1');
  assert.equal(sk1.kind, 1);
  assert.deepEqual(sk1.sticker, { id: ids.laugh, emoji: '😂', animated: false, lottie: false, pack: { id: 'pk1', name: 'Tiere', publisher: 'Lucas Brandt' }, fav: false, ready: true, label: 'Lachender Smiley' });
  assert.equal(sk1.text, '');
  assert.equal(byId('sk2').sticker.fav, true, 'eigener aus den Favoriten');
  const sk4 = byId('sk4');
  assert.equal(sk4.kind, 5);
  assert.equal(sk4.sticker.lottie, true);
  assert.equal(sk4.file.mime, 'application/x-lottie+json');
  assert.equal(sk4.file.thumb, true);
  const media = await ask(h, { t: 'media', message: 'sk1', sticker: true });
  assert.equal(media.mime, 'image/png');
  assert.equal(sha(Buffer.from(media.data, 'base64')), ids.laugh, 'id = SHA-256 des Mediums');
  const lottie = await ask(h, { t: 'media', message: 'sk4', sticker: true });
  assert.equal(JSON.parse(Buffer.from(lottie.data, 'base64').toString()).layers.length, 1);
  assert.equal((await ask(h, { t: 'media', message: 'sk4', thumb: true })).mime, 'image/png', 'Standbild wie bisher');
});

test('Noch nicht auf dem Handy: Fehler mit Code, das Handy lädt und schickt die Nachricht mit ready erneut', async () => {
  const { h, events } = setup();
  const sk3 = (await ask(h, { t: 'open', chat: 'aa11' })).messages.find((m) => m.id === 'sk3');
  assert.equal(sk3.sticker.ready, false);
  assert.equal(sk3.file.complete, false);
  await assert.rejects(ask(h, { t: 'media', message: 'sk3', sticker: true }), { code: 'STICKER_LOADING' });
  await assert.rejects(ask(h, { t: 'media', message: 'sk3', sticker: true }), { code: 'STICKER_LOADING' }, 'zweimal gefragt: lädt nur einmal');
  await new Promise((r) => setTimeout(r, 60));
  const again = events.filter((e) => e.e === 'messages' && e.chat === 'aa11').at(-1);
  const now = again.messages.find((m) => m.id === 'sk3');
  assert.equal(now.sticker.ready, true);
  assert.equal(now.file.complete, true);
  assert.ok(JSON.stringify(again), 'als JSON verschickbar');
  assert.equal((await ask(h, { t: 'media', message: 'sk3', sticker: true })).mime, 'image/png');
});

test('„stickers“, „stickerMedia“ und „stickerSend“ (auch als Antwort) – mit Ereignissen', async () => {
  const { h, events, ids } = setup();
  const sets = await ask(h, { t: 'stickers' });
  assert.deepEqual(sets.recent.map((s) => s.id), [ids.laugh, ids.heart]);
  assert.deepEqual(sets.favorites.map((s) => s.id), [ids.heart, ids.ball]);
  assert.deepEqual(sets.favorites[1], { id: ids.ball, emoji: '⚽', animated: true, lottie: true });
  assert.deepEqual(sets.packs.map((p) => [p.id, p.name, p.publisher, p.stickers.length]), [['pk1', 'Tiere', 'Lucas Brandt', 3]]);
  const m = await ask(h, { t: 'stickerMedia', sticker: ids.dog, id: 7 });
  assert.equal(sha(Buffer.from(m.data, 'base64')), ids.dog);
  await assert.rejects(ask(h, { t: 'stickerMedia', sticker: 'ff'.repeat(32) }), { code: 'STICKER_NOT_FOUND' });
  assert.equal((await ask(h, { t: 'stickerMedia', sticker: ids.ball, still: true })).mime, 'image/png', 'Standbild eines Lottie-Stickers');
  assert.equal((await ask(h, { t: 'stickerMedia', sticker: ids.ball })).mime, 'application/x-lottie+json');

  events.length = 0;
  assert.deepEqual(await ask(h, { t: 'stickerSend', chat: 'aa11', sticker: ids.dog, replyTo: 'sk5', id: 8 }), {});
  assert.deepEqual(h.stickerSends.at(-1), { chat: 'aa11', sticker: ids.dog, replyTo: 'sk5' });
  const sent = events.find((e) => e.e === 'messages').messages.at(-1);
  assert.equal(sent.outgoing, true);
  assert.equal(sent.sticker.id, ids.dog);
  assert.equal(sent.reply.id, 'sk5');
  assert.ok(events.some((e) => e.e === 'stickers' && Object.keys(e).length === 2), 'Ereignis ohne Inhalt');
  assert.equal((await ask(h, { t: 'stickers' })).recent[0].id, ids.dog, 'zuletzt benutzt vorn');
  await assert.rejects(ask(h, { t: 'stickerSend', chat: 'nix', sticker: ids.dog }), { code: 'CHAT_NOT_FOUND' });
});

test('„stickerFav“ per Sticker-ID oder Nachricht, „stickerToPack“ in ein Paket bzw. ein neues', async () => {
  const { h, events, ids } = setup();
  await ask(h, { t: 'stickerFav', fav: true, message: 'sk1' });
  assert.equal((await ask(h, { t: 'stickers' })).favorites[0].id, ids.laugh);
  assert.equal((await ask(h, { t: 'open', chat: 'aa11' })).messages.find((m) => m.id === 'sk1').sticker.fav, true, 'auch an der Nachricht');
  await ask(h, { t: 'stickerFav', fav: false, sticker: ids.laugh, id: 9 });
  assert.ok(!(await ask(h, { t: 'stickers' })).favorites.some((s) => s.id === ids.laugh));
  await assert.rejects(ask(h, { t: 'stickerFav', fav: true, message: 'sk5' }), { code: 'STICKER_NOT_FOUND' }, 'keine Sticker-Nachricht');
  await assert.rejects(ask(h, { t: 'stickerFav', sticker: ids.laugh }), { code: 'BAD_REQUEST' });

  events.length = 0;
  assert.deepEqual(await ask(h, { t: 'stickerToPack', message: 'sk2', pack: 'pk1' }), { pack: 'pk1' });
  const { pack } = await ask(h, { t: 'stickerToPack', message: 'sk4', newPack: '  Sport  ' });
  const packs = (await ask(h, { t: 'stickers' })).packs;
  assert.deepEqual(packs.find((p) => p.id === pack).name, 'Sport');
  assert.ok(packs.find((p) => p.id === 'pk1').stickers.some((s) => s.id === ids.heart));
  assert.ok(events.some((e) => e.e === 'stickers'));
  await assert.rejects(ask(h, { t: 'stickerToPack', message: 'sk2', pack: 'gibt-es-nicht' }), { code: 'PACK_NOT_FOUND' });
  await assert.rejects(ask(h, { t: 'stickerToPack', message: 'sk2' }), { code: 'BAD_REQUEST' });
});

test('„stickerCreate“: hochladen, prüfen, Ziel (Favoriten, Paket, neues), gleich senden – wie Computer und Browser es schicken', async () => {
  const { h, events } = setup();
  const up = async (id, bytes) => {
    await ask(h, { t: 'upload', upload: id, name: 'sticker.webp', offset: 0, data: bytes.toString('base64') });
    return bytes.length;
  };
  // Ohne Ziel: in die Favoriten.
  const a = webp();
  let size = await up('u1', a);
  const r1 = await ask(h, { ...stickerCreateParams({ upload: 'u1', size, name: 'sticker.webp', emoji: '🔥' }), t: 'stickerCreate' });
  assert.equal(r1.sticker, sha(a), 'Sticker-ID als sticker – id gehört dem Umschlag');
  assert.deepEqual(h.stickerCreates.at(-1), { id: sha(a), mime: 'image/webp', size, name: 'sticker.webp', emoji: '🔥', pack: null, fav: true, send: null, replyTo: null });
  assert.equal((await ask(h, { t: 'stickers' })).favorites[0].id, sha(a));
  // In ein neues Paket und gleich als Antwort in den Chat (PNG wie aus Safari).
  const b = demoStickerPng(64, [10, 200, 10]);
  size = await up('u2', b);
  events.length = 0;
  const params = stickerCreateParams({ upload: 'u2', size, name: 'sticker.png', newPack: ' Meine ', send: 'aa11', replyTo: 'sk1' });
  assert.deepEqual(params, { upload: 'u2', size, name: 'sticker.png', newPack: 'Meine', send: 'aa11', replyTo: 'sk1' });
  const r2 = await ask(h, { ...params, t: 'stickerCreate' });
  const last = h.stickerCreates.at(-1);
  assert.equal(last.fav, false);
  assert.ok(last.pack);
  const sent = events.find((e) => e.e === 'messages').messages.at(-1);
  assert.equal(sent.sticker.id, r2.sticker);
  assert.equal(sent.reply.id, 'sk1');
  assert.ok(events.some((e) => e.e === 'stickers'));
  // Fehler: kein Bild, unvollständig, unbekanntes Paket bzw. Chat – nichts wird gespeichert.
  const count = h.stickerCreates.length;
  await up('u3', Buffer.from('kein Bild'));
  await assert.rejects(ask(h, { t: 'stickerCreate', upload: 'u3' }), { code: 'IMAGE' });
  await assert.rejects(ask(h, { t: 'stickerCreate', upload: 'fehlt' }), { code: 'UPLOAD' });
  await up('u4', webp());
  await assert.rejects(ask(h, { t: 'stickerCreate', upload: 'u4', size: 3 }), { code: 'UPLOAD' });
  await assert.rejects(ask(h, { t: 'stickerCreate', upload: 'u4', pack: 'nix' }), { code: 'PACK_NOT_FOUND' });
  await assert.rejects(ask(h, { t: 'stickerCreate', upload: 'u4', send: 'nix' }), { code: 'CHAT_NOT_FOUND' });
  assert.equal(h.stickerCreates.length, count);
});

test('Angaben für „stickerCreate“: nur Gesetztes, Paket vor neuem Paket, Antwort nur beim Senden', () => {
  assert.deepEqual(stickerCreateParams({ upload: 'x', size: 10 }), { upload: 'x', size: 10, name: 'sticker.webp' });
  assert.deepEqual(stickerCreateParams({ upload: 'x', size: 10, pack: 'p1', newPack: 'Neu', fav: true, replyTo: 'm1', emoji: '😀', mime: 'image/webp' }), { upload: 'x', size: 10, name: 'sticker.webp', emoji: '😀', pack: 'p1', fav: true });
  assert.equal(stickerCreateParams({ upload: 'x', newPack: '   ' }).newPack, undefined);
  assert.equal('size' in stickerCreateParams({ upload: 'x' }), false, 'ohne Größe keine 0');
  assert.equal(stickerCreateParams({ upload: 'x', newPack: 'x'.repeat(100) }).newPack.length, 64);
});
