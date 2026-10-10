'use strict';

/**
 * GIFs in Netz-Chats: WhatsApp, Telegram & Co. schicken sie als MP4 mit gif am Medium (fi.mau.gif). Das Gateway setzt
 * dann FileOffer.gif am Video – die App spielt es stumm in Schleife statt mit Abspielknopf. Kodiert wie in der App;
 * ohne Kennzeichen bleibt das Angebot bytegleich.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const translate = require('../src/gateway/translate');
const payload = require('../src/mesh/payload');

const offer = (extra = {}) => ({
  fileId: Buffer.alloc(16, 1), name: 'gif.mp4', mime: 'video/mp4', size: 1000, chunkSize: 65536, key: Buffer.alloc(32, 2),
  hashes: Buffer.alloc(32, 3), thumbnail: null, width: 320, height: 240, durationMs: 2000, ...extra,
});

test('FileOffer.gif: kodiert wie in der App, fehlt bei false', () => {
  const plain = { $type: 'msg', id: 'm', sentAt: 1, file: offer() };
  assert.equal(payload.decodePayload(payload.encodePayload({ ...plain, file: offer({ gif: true }) })).file.gif, true);
  assert.equal(payload.decodePayload(payload.encodePayload(plain)).file.gif, false);
  assert.ok(payload.encodePayload(plain).equals(payload.encodePayload({ ...plain, file: offer({ gif: false }) })), 'false wird nicht geschrieben');
});

test('NetContent → Payload: gif am Datei-Angebot eines Videos, sonst nicht', () => {
  const ev = { eventId: '$e:x', at: 5, chatId: '!c:x' };
  const inner = { type: 'msg', media: { uri: 'mxc://b/g1', kind: 'video', mime: 'video/mp4', size: 10, w: 320, h: 240, gif: true } };
  const msg = translate.contentToPayload({ ...ev, inner }, { file: offer() }).inner;
  assert.equal(msg.file.gif, true);
  assert.equal(payload.decodePayload(payload.encodePayload(msg, payload.BYTE_STRINGS)).file.gif, true, 'so kommt es in der App an');
  const video = translate.contentToPayload({ ...ev, inner: { ...inner, media: { ...inner.media, gif: undefined } } }, { file: offer() }).inner;
  assert.equal(video.file.gif, undefined, 'ein normales Video bleibt eines');
  // Ein Bild mit gif (fehlerhafte Bridge) bekommt kein Datei-Angebot dazu.
  const img = translate.contentToPayload({ ...ev, inner: { ...inner, media: { ...inner.media, kind: 'image', mime: 'image/jpeg' } } }, { image: Buffer.from([0xff, 0xd8, 0xff, 0xd9]) }).inner;
  assert.equal(img.file, undefined);
});
