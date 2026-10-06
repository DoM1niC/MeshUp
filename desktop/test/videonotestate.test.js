'use strict';

// Rechenteil der Videonotizen im Chat (src/renderer/videonotestate.js): was eine Videonotiz ist, Größe des Kreises,
// welche stumm läuft und wann eine angetippte als weggescrollt gilt – wie in der App (ui.chat.VideoNotes).
const test = require('node:test');
const assert = require('node:assert/strict');
const N = require('../src/renderer/videonotestate');

const note = (extra = {}) => ({ id: 'n1', kind: 5, file: { mime: 'video/mp4', videoNote: true, ms: 5000 }, ...extra });

test('Videonotiz nur mit Kennzeichen vom Handy – ältere Handys schicken es nicht, dann ein Video', () => {
  assert.equal(N.isVideoNote(note()), true);
  assert.equal(N.isVideoNote(note({ file: { mime: 'video/mp4' } })), false, 'ohne file.videoNote');
  assert.equal(N.isVideoNote(note({ file: { mime: 'image/jpeg', videoNote: true } })), false, 'kein Video');
  assert.equal(N.isVideoNote(note({ deleted: true })), false, 'gelöscht');
  assert.equal(N.isVideoNote(note({ viewOnce: { kind: 'video' } })), false, 'einmal ansehen');
  assert.equal(N.isVideoNote(note({ kind: 1 })), false, 'Foto');
  assert.equal(N.isVideoNote(null), false);
});

test('Kreis: Anteil der Breite, höchstens die halbe Höhe, in Grenzen', () => {
  assert.equal(N.diameter(600, 900), 252);
  assert.equal(N.diameter(1600, 900), N.MAX_PX);
  assert.equal(N.diameter(1000, 360), 180, 'niedriges Fenster');
  assert.equal(N.diameter(200, 900), N.MIN_PX);
  assert.equal(N.diameter(600), 252, 'Höhe unbekannt');
});

test('sichtbarer Anteil gemessen an dem, was ins Bild passt', () => {
  assert.equal(N.share(260, 260, 800), 1);
  assert.equal(N.share(130, 260, 800), 0.5);
  assert.equal(N.share(300, 500, 300), 1, 'höher als das Gespräch');
  assert.equal(N.share(0, 0, 800), 0);
  assert.equal(N.share(100, 260, 0), 0);
});

test('nur eine stumm: die am weitesten sichtbare, bei Gleichstand die erste', () => {
  assert.equal(N.pick([{ id: 'a', share: 0.8 }, { id: 'b', share: 1 }, { id: 'c', share: 0.4 }]), 'b');
  assert.equal(N.pick([{ id: 'a', share: 1 }, { id: 'b', share: 1 }]), 'a');
  assert.equal(N.pick([{ id: 'a', share: 0.7 }]), null, 'zu wenig zu sehen');
  assert.equal(N.pick([]), null);
  assert.equal(N.pick(undefined), null);
});

test('angetippte läuft weiter, solange ein Viertel zu sehen ist; Ring', () => {
  assert.equal(N.keeps(0.3), true);
  assert.equal(N.keeps(0.2), false);
  assert.equal(N.progress(1.2, 5), 0.24);
  assert.equal(N.progress(9, 5), 1);
  assert.equal(N.progress(1, 0), 0);
  assert.equal(N.EXPANDED_SCALE, 1.14);
});
