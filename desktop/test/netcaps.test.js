'use strict';

// Fähigkeiten der Netz-Chats am Computer (src/renderer/netcaps.js): was ein Netz laut Bridge kann – etwa Snapchat nur Text,
// Antworten und Reaktionen. Ohne Angabe (ältere App auf dem Handy, MeshUp-Chats) geht alles wie bisher.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const N = require('../src/renderer/netcaps');

/** Fähigkeiten, wie das Handy sie für einen Snapchat-Chat schickt (NetCaps.flags). */
const SNAPCHAT = { reply: true, react: true, edit: false, delete: true, poll: false, location: false, cards: false, images: false, videos: false, audio: false, voice: false, files: false, typing: true };
const WHATSAPP = Object.fromEntries(N.KEYS.map((k) => [k, true]));

const chat = (fields = {}) => ({ id: 'c1', title: 'Lucas', network: 'snapchat', netLabel: 'Snapchat', ...fields });

test('MeshUp-Chats und Netz-Chats ohne Angabe: alles wie bisher', () => {
  for (const k of N.KEYS) {
    assert.equal(N.allows({ id: 'm', title: 'Anna' }, k), true, k);
    assert.equal(N.allows(chat({ netCaps: undefined }), k), true, k);
    assert.equal(N.allows(chat({ netCaps: null }), k), true, k);
  }
  assert.equal(N.allows(null, 'reply'), true);
  assert.equal(N.attach(chat()), true);
  assert.equal(N.signature({ id: 'm' }), '', 'MeshUp-Chat ohne Kennung');
});

test('Snapchat: nur Text, Antworten und Reaktionen – keine Büroklammer, kein Mikrofon', () => {
  const c = chat({ netCaps: SNAPCHAT });
  assert.equal(N.allows(c, 'reply'), true);
  assert.equal(N.allows(c, 'react'), true);
  assert.equal(N.allows(c, 'edit'), false);
  assert.equal(N.allows(c, 'poll'), false);
  assert.equal(N.allows(c, 'voice'), false);
  assert.equal(N.media(c), false);
  assert.equal(N.anyFile(c), false);
  assert.equal(N.attach(c), false);
  assert.equal(N.file(c, 'image', 'image/jpeg'), false);
  assert.equal(N.file(c, 'file', 'audio/ogg'), false);
});

test('WhatsApp: alles; nur ein ausdrückliches false sperrt', () => {
  const c = chat({ network: 'whatsapp', netLabel: 'WhatsApp', netCaps: WHATSAPP });
  for (const k of N.KEYS) assert.equal(N.allows(c, k), true, k);
  assert.equal(N.attach(c), true);
  // Unbekannte bzw. fehlende Schlüssel (neuere Fähigkeiten, ältere Handys) gelten als erlaubt.
  assert.equal(N.allows(chat({ netCaps: { reply: false } }), 'react'), true);
  assert.equal(N.allows(chat({ netCaps: { reply: false } }), 'reply'), false);
});

test('Teilweise: nur Fotos bzw. nur Umfragen', () => {
  const photos = chat({ netCaps: { ...SNAPCHAT, images: true } });
  assert.equal(N.media(photos), true);
  assert.equal(N.attach(photos), true);
  assert.equal(N.file(photos, 'image', 'image/png'), true);
  assert.equal(N.file(photos, 'video', 'video/mp4'), false);
  assert.equal(N.file(photos, 'file', 'application/pdf'), false);
  const docs = chat({ netCaps: { ...SNAPCHAT, files: true } });
  assert.equal(N.file(docs, 'video', 'video/mp4'), true, 'als Datei');
  assert.equal(N.file(docs, 'file', 'audio/mpeg'), true);
  const polls = chat({ netCaps: { ...SNAPCHAT, poll: true } });
  assert.equal(N.anyFile(polls), false);
  assert.equal(N.attach(polls), true, 'Büroklammer für die Umfrage');
});

test('Kennung ändert sich mit den Fähigkeiten (Eingabezeile neu zeichnen)', () => {
  const a = N.signature(chat({ netCaps: SNAPCHAT }));
  const b = N.signature(chat({ netCaps: { ...SNAPCHAT, voice: true } }));
  assert.equal(a.length, N.KEYS.length);
  assert.notEqual(a, b);
  assert.equal(N.signature(chat({ netCaps: WHATSAPP })), '1'.repeat(N.KEYS.length));
});

test('Stufe 48: „Einmal ansehen“ – MeshUp-Chats immer, Netz-Chats nur mit viewOnce: true und nur die genannten Arten', () => {
  // MeshUp-Chats (auch Broadcast-Listen): Fotos, Videos, Sprachnachrichten wie in der App; Dateien nie.
  assert.equal(N.viewOnce({ id: 'm', title: 'Anna' }, 'image'), true);
  assert.equal(N.viewOnce({ id: 'm', title: 'Anna' }, 'video'), true);
  assert.equal(N.viewOnce({ id: 'b', broadcast: true }, 'image'), true);
  assert.equal(N.viewOnce({ id: 'm' }, 'file'), false);
  assert.equal(N.viewOnce(null, 'image'), false);
  // Netz-Chat ohne Angabe (älteres Handy bzw. Bridge ohne viewoncesend.v1): anders als sonst nicht erlaubt.
  assert.equal(N.viewOnce(chat({ network: 'whatsapp', netCaps: WHATSAPP }), 'image'), false);
  assert.equal(N.viewOnce(chat({ network: 'whatsapp', netCaps: null }), 'image'), false);
  assert.equal(N.viewOnce(chat({ network: 'whatsapp', netCaps: { ...WHATSAPP, viewOnce: false } }), 'video'), false);
  // viewOnce: true ohne Liste = Fotos und Videos.
  const wa = chat({ network: 'whatsapp', netCaps: { ...WHATSAPP, viewOnce: true } });
  assert.equal(N.viewOnce(wa, 'image'), true);
  assert.equal(N.viewOnce(wa, 'video'), true);
  assert.equal(N.viewOnce(wa, 'voice'), false);
  assert.equal(N.viewOnce(wa, 'file'), false);
  // Mit Liste genau die.
  const signal = chat({ network: 'signal', netCaps: { ...WHATSAPP, viewOnce: true, viewOnceKinds: ['image', 'voice'] } });
  assert.equal(N.viewOnce(signal, 'image'), true);
  assert.equal(N.viewOnce(signal, 'video'), false);
  assert.equal(N.viewOnce(signal, 'voice'), true);
  // Status-Chat nie.
  assert.equal(N.viewOnce(chat({ netKind: 'status', netCaps: { viewOnce: true } }), 'image'), false);
});

test('netcaps.js steht in index.html vor den Skripten, die es brauchen', () => {
  const html = fs.readFileSync(path.join(__dirname, '../src/renderer/index.html'), 'utf8');
  const pos = (f) => html.indexOf(`<script src="${f}"></script>`);
  assert.ok(pos('netcaps.js') > 0);
  for (const f of ['media.js', 'actions.js', 'app.js', 'sendview.js']) assert.ok(pos('netcaps.js') < pos(f), f);
});
