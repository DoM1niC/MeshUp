'use strict';

// Fotos als Datei (src/renderer/imagefile.js): Entscheidung beim Anhängen (Foto, Video, Datei) und welche Datei-Nachricht
// als Bild mit Vorschau erscheint – wie FileContent in der App.
const test = require('node:test');
const assert = require('node:assert/strict');
const F = require('../src/renderer/imagefile');

const fileMsg = (file, extra = {}) => ({ id: 'm1', kind: F.KIND_FILE, deleted: false, viewOnce: null, file: { name: 'bild.png', size: 4189, mime: 'image/png', complete: true, thumb: true, own: true, w: 480, h: 315, ...file }, ...extra });

test('Anhängen: PNG, JPEG, WebP & Co. gehen als Foto, Videos als Video, der Rest als Datei', () => {
  for (const mime of ['image/png', 'image/jpeg', 'image/webp', 'image/heic', 'image/avif', 'image/bmp', 'IMAGE/PNG']) {
    assert.equal(F.attachmentKind(mime), 'image', mime);
  }
  // GIF unverändert als Datei – als Foto rechnete das Handy ein JPEG-Standbild daraus.
  assert.equal(F.attachmentKind('image/gif'), 'file');
  assert.equal(F.isGif('IMAGE/GIF'), true);
  assert.equal(F.attachmentKind('video/mp4'), 'video');
  assert.equal(F.attachmentKind('video/quicktime'), 'video');
  // Formate, die das Handy nicht als Foto umrechnen soll, bleiben Dateien.
  for (const mime of ['image/svg+xml', 'image/tiff', 'application/pdf', 'application/octet-stream', '', null, undefined]) {
    assert.equal(F.attachmentKind(mime), 'file', String(mime));
  }
});

test('Anhängen: „Als Dokument“ schickt auch Fotos und Videos als Datei', () => {
  assert.equal(F.attachmentKind('image/png', true), 'file');
  assert.equal(F.attachmentKind('video/mp4', true), 'file');
});

test('Blase: Datei mit Bild-MIME und Vorschaubild erscheint als Bild (Original gesendet bzw. empfangen)', () => {
  assert.equal(F.showsAsImage(fileMsg()), true, 'eigene PNG in „Original“');
  assert.equal(F.showsAsImage(fileMsg({ mime: 'image/jpeg', name: 'foto.jpg', own: false, complete: false, wanted: false })), true, 'empfangen, noch nicht auf dem Handy');
  assert.equal(F.showsAsImage(fileMsg({ mime: 'image/heic' })), true, 'HEIC: Vorschaubild vom Handy, auch wenn der Browser die Datei nicht anzeigt');
  assert.equal(F.showsAsImage(fileMsg({ mime: 'image/png; charset=binary' })), true);
  assert.equal(F.showsAsImage(fileMsg({ mime: 'image/gif', name: 'a.gif', thumb: false })), true, 'GIF auch ohne Vorschaubild (die Blase lädt die Datei)');
  // Ohne Vorschaubild nur, wenn die Blase die Datei selbst laden kann – sonst bliebe sie leer: die Dateizeile.
  assert.equal(F.showsAsImage(fileMsg({ mime: 'image/gif', name: 'a.gif', thumb: false, complete: false })), false, 'GIF noch nicht auf dem Handy');
  assert.equal(F.showsAsImage(fileMsg({ mime: 'image/gif', name: 'a.gif', thumb: false, size: F.GIF_INLINE_MAX + 1 })), false, 'zu großes GIF ohne Vorschaubild');
  assert.equal(F.showsAsImage(fileMsg({ mime: 'image/gif', name: 'a.gif', thumb: true, complete: false })), true, 'mit Vorschaubild auch unterwegs');
  assert.equal(F.inlineGif({ mime: 'image/gif', complete: true, size: 1000 }), true);
  assert.equal(F.inlineGif({ mime: 'image/gif', complete: true, size: F.GIF_INLINE_MAX + 1 }), false, 'zu groß zum Abspielen in der Blase');
  assert.equal(F.inlineGif({ mime: 'image/png', complete: true, size: 1000 }), false);
});

test('Blase: ohne Vorschaubild, ohne Bild-MIME, gelöscht oder „Einmal ansehen“ bleibt es die Dateizeile', () => {
  assert.equal(F.showsAsImage(fileMsg({ thumb: false })), false, 'kein Vorschaubild (wie die App)');
  assert.equal(F.showsAsImage(fileMsg({ mime: 'application/pdf', name: 'a.pdf' })), false);
  assert.equal(F.showsAsImage(fileMsg({ mime: 'video/mp4' })), false, 'Videos zeigt videoBox');
  assert.equal(F.showsAsImage(fileMsg({}, { deleted: true })), false);
  assert.equal(F.showsAsImage(fileMsg({}, { viewOnce: { kind: 'image', opened: false } })), false);
  assert.equal(F.showsAsImage(fileMsg({}, { kind: 1 })), false, 'Fotos (IMAGE) zeigt imageEl');
  assert.equal(F.showsAsImage({ id: 'x', kind: F.KIND_FILE, file: null }), false);
  assert.equal(F.showsAsImage(null), false);
});

test('Vollbild: die Datei selbst nur, wenn sie ganz auf dem Handy liegt und der Browser das Format kann', () => {
  assert.equal(F.fullImage({ mime: 'image/png', complete: true }), true);
  assert.equal(F.fullImage({ mime: 'image/webp', complete: true }), true);
  assert.equal(F.fullImage({ mime: 'image/png', complete: false }), false);
  assert.equal(F.fullImage({ mime: 'image/heic', complete: true }), false);
  assert.equal(F.fullImage({ mime: 'image/svg+xml', complete: true }), false, 'SVG nie direkt (Skript)');
  assert.equal(F.fullImage(null), false);
});

test('Seitenverhältnis wie bei Fotos: 0,6 … 1,9, ohne Maße quadratisch', () => {
  assert.equal(F.ratio({ w: 480, h: 315 }), 480 / 315);
  assert.equal(F.ratio({ w: 100, h: 1000 }), 0.6);
  assert.equal(F.ratio({ w: 4000, h: 1000 }), 1.9);
  assert.equal(F.ratio({ w: 0, h: 0 }), 1);
  assert.equal(F.ratio(undefined), 1);
});

test('Sendedialog: startet jedes Mal mit der Vorauswahl aus den Einstellungen des Handys', () => {
  for (const q of ['low', 'medium', 'high', 'original']) assert.equal(F.defaultQuality({ name: 'Anna', mediaQuality: q }), q, q);
  // Ältere Handys schicken keine Vorauswahl, kaputte Werte zählen nicht: „Mittel“ wie in der App.
  assert.equal(F.defaultQuality({ name: 'Anna' }), 'medium');
  assert.equal(F.defaultQuality({ mediaQuality: 'ORIGINAL' }), 'medium');
  assert.equal(F.defaultQuality({ mediaQuality: 3 }), 'medium');
  assert.equal(F.defaultQuality(null), 'medium');
  assert.equal(F.defaultQuality(undefined), 'medium');
  // Die Wahl im Dialog bleibt dort: Die Vorauswahl hängt nur am Profil, nicht an einer vorigen Wahl.
  const profile = { mediaQuality: 'high' };
  assert.equal(F.defaultQuality(profile), 'high');
  assert.equal(F.defaultQuality(profile), 'high');
  assert.deepEqual([...F.QUALITIES], ['low', 'medium', 'high', 'original']);
  assert.ok(Object.isFrozen(F.QUALITIES));
});

test('Bild kopieren (Foto als Datei): die Datei, sobald sie im Vollbild geladen ist, sonst das Vorschaubild', () => {
  const file = { mime: 'image/png', complete: true };
  assert.equal(F.copySource(file, true), 'file');
  assert.equal(F.copySource(file, false), 'thumb', 'noch nicht geladen: Vorschaubild statt warten');
  assert.equal(F.copySource({ mime: 'image/png', complete: false }, true), 'thumb', 'nicht ganz auf dem Handy');
  assert.equal(F.copySource({ mime: 'image/heic', complete: true }, true), 'thumb', 'Format, das der Browser nicht kann');
  assert.equal(F.copySource(null, true), 'thumb');
});

test('Bild kopieren: nur PNG und JPEG gehen unverändert in die Zwischenablage, der Rest als PNG', () => {
  assert.equal(F.needsPng('image/png'), false);
  assert.equal(F.needsPng('image/jpeg'), false);
  assert.equal(F.needsPng('IMAGE/JPEG; q=1'), false);
  for (const mime of ['image/webp', 'image/gif', 'image/bmp', 'image/avif', '', null]) assert.equal(F.needsPng(mime), true, String(mime));
});

test('Sendeansicht: Nur eigene blob:-Adressen eines Anhangs werden beim Schließen freigegeben', () => {
  // Eingefügtes Bild (Bytes, eigene Adresse).
  assert.deepEqual(F.ownedBlobUrls({ bytes: new Uint8Array(1), url: 'blob:app/1' }), ['blob:app/1']);
  // Datei vom Computer: meshup-media: bzw. im Browser die Adresse des Dateispeichers (Kennung) – bleibt.
  assert.deepEqual(F.ownedBlobUrls({ token: 'abc', url: 'meshup-media://f/abc' }), []);
  assert.deepEqual(F.ownedBlobUrls({ token: 'abc', url: 'blob:app/2' }), []);
  // Zugeschnitten: der Zuschnitt gehört dem Anhang; das Original nur, wenn es selbst eingefügt war.
  const croppedFile = { bytes: new Uint8Array(1), url: 'blob:app/3', original: { token: 'abc', url: 'blob:app/2' } };
  assert.deepEqual(F.ownedBlobUrls(croppedFile), ['blob:app/3']);
  const croppedPaste = { bytes: new Uint8Array(1), url: 'blob:app/5', original: { bytes: new Uint8Array(1), url: 'blob:app/4' } };
  assert.deepEqual(F.ownedBlobUrls(croppedPaste).sort(), ['blob:app/4', 'blob:app/5']);
  // Zuschnitt zurückgenommen: Anhang und Original teilen die Adresse – nur einmal.
  const same = { bytes: new Uint8Array(1), url: 'blob:app/6', original: { bytes: new Uint8Array(1), url: 'blob:app/6' } };
  assert.deepEqual(F.ownedBlobUrls(same), ['blob:app/6']);
  for (const nothing of [null, undefined, {}, { url: null }, { bytes: new Uint8Array(1) }]) assert.deepEqual(F.ownedBlobUrls(nothing), []);
});

test('Anhänge: Kennungen samt Original vor dem Zuschneiden – zum Freigeben nach dem Senden', () => {
  assert.deepEqual(F.tokensOf({ token: 'a' }), ['a']);
  assert.deepEqual(F.tokensOf({ url: 'blob:x', original: { token: 'a' } }), ['a'], 'zugeschnitten: Das Original hat die Kennung');
  assert.deepEqual(F.tokensOf({ token: 'a', original: { token: 'a' } }), ['a']);
  assert.deepEqual(F.tokensOf({ url: 'blob:x' }), []);
  assert.deepEqual(F.tokensOf(null), []);
});
