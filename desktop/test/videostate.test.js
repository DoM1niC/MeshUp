'use strict';

// Rechenteil der Videos im Chat (src/renderer/videostate.js): Zeit, Spulen, Puffer, Sichtbarkeit,
// Ton-Erkennung und GIF-artige Videos.
const test = require('node:test');
const assert = require('node:assert/strict');
const V = require('../src/renderer/videostate');

test('Zeitanzeige: m:ss, ab einer Stunde h:mm:ss – die Gesamtlänge bestimmt die Form', () => {
  assert.equal(V.clock(0), '0:00');
  assert.equal(V.clock(7.9), '0:07');
  assert.equal(V.clock(83), '1:23');
  assert.equal(V.clock(600), '10:00');
  assert.equal(V.clock(3723), '1:02:03');
  assert.equal(V.clock(5, 3723), '0:00:05', 'damit die Breite beim Abspielen gleich bleibt');
  assert.equal(V.clock(NaN), '0:00');
  assert.equal(V.clock(-3), '0:00');
  assert.equal(V.clock(Infinity, Infinity), '0:00');
});

test('Länge: vom Video, solange unbekannt aus der Nachricht', () => {
  assert.equal(V.lengthOf(8.04, 8000), 8.04);
  assert.equal(V.lengthOf(NaN, 8000), 8);
  assert.equal(V.lengthOf(Infinity, 12500), 12.5, 'Chromium meldet beim Streamen anfangs Infinity');
  assert.equal(V.lengthOf(0, null), 0);
});

test('Spulen: Stelle unter dem Zeiger und ±5 s innerhalb des Videos', () => {
  assert.equal(V.fraction(150, 100, 200), 0.25);
  assert.equal(V.fraction(50, 100, 200), 0, 'links daneben');
  assert.equal(V.fraction(400, 100, 200), 1, 'rechts daneben');
  assert.equal(V.fraction(150, 100, 0), 0);
  assert.equal(V.seekBy(3, 5, 20), 8);
  assert.equal(V.seekBy(3, -5, 20), 0);
  assert.equal(V.seekBy(18, 5, 20), 20);
});

test('Puffer: Ende des Bereichs mit der Wiedergabestelle', () => {
  const ranges = [
    [0, 4.5],
    [10, 14],
  ];
  assert.equal(V.bufferedEnd(ranges, 2), 4.5);
  assert.equal(V.bufferedEnd(ranges, 11), 14);
  assert.equal(V.bufferedEnd(ranges, 7), 7, 'Lücke: nichts gepuffert');
  assert.equal(V.bufferedEnd(ranges, 9.9), 14, 'knapp davor zählt mit (Spulen landet vor dem Bereich)');
  assert.equal(V.bufferedEnd([], 3), 3);
});

test('Tasten: Leertaste/K, Pfeile, Pos1/Ende, M, F – anderes nicht', () => {
  assert.deepEqual(V.keyAction(' '), { type: 'toggle' });
  assert.deepEqual(V.keyAction('k'), { type: 'toggle' });
  assert.deepEqual(V.keyAction('ArrowLeft'), { type: 'seek', by: -5 });
  assert.deepEqual(V.keyAction('ArrowRight'), { type: 'seek', by: 5 });
  assert.deepEqual(V.keyAction('Home'), { type: 'to', at: 0 });
  assert.deepEqual(V.keyAction('End'), { type: 'to', at: 1 });
  assert.deepEqual(V.keyAction('M'), { type: 'mute' });
  assert.deepEqual(V.keyAction('f'), { type: 'full' });
  assert.equal(V.keyAction('Escape'), null, 'Escape gehört der Vollbildansicht');
  assert.equal(V.keyAction('Enter'), null);
  assert.equal(V.keyAction('a'), null);
});

test('Sichtbarkeit: Anteil an der Blase, hohe Videos gegen die Höhe des Bereichs', () => {
  assert.equal(V.visibleShare(180, 180, 600), 1);
  assert.equal(V.visibleShare(45, 180, 600), 0.25);
  assert.equal(V.visibleShare(400, 590, 400), 1, 'füllt den Bereich: ganz zu sehen');
  assert.equal(V.visibleShare(100, 590, 400), 0.25);
  assert.equal(V.visibleShare(0, 180, 600), 0);
  assert.equal(V.visibleShare(10, 0, 600), 0);
  assert.equal(V.visibleShare(90, 180, 0), 0.5, 'ohne Bereichshöhe gegen die eigene');
  assert.ok(V.PAUSE_SHARE < V.RESUME_SHARE);
});

test('Ton: erst nach etwas Wiedergabe sicher, stumm geschaltet nie', () => {
  assert.equal(V.hasAudio({ audioBytes: 17860, videoBytes: 90000, time: 0.2 }), true);
  assert.equal(V.hasAudio({ audioBytes: 0, videoBytes: 129288, time: 0.8 }), false);
  assert.equal(V.hasAudio({ audioBytes: 0, videoBytes: 129288, time: 0.3 }), null, 'zu früh');
  assert.equal(V.hasAudio({ audioBytes: 0, videoBytes: 0, time: 2 }), null, 'noch kein Bild dekodiert');
  assert.equal(V.hasAudio({ audioBytes: 0, videoBytes: 129288, time: 2, muted: true }), null, 'stumm: Zähler sagt nichts');
  assert.equal(V.hasAudio({ audioBytes: undefined, videoBytes: undefined, time: 5 }), null, 'kein Chromium');
});

test('GIF-artig: kurz und ohne Ton oder vom Handy markiert', () => {
  assert.equal(V.gifLike(3000, false), true);
  assert.equal(V.gifLike(30000, false), true);
  assert.equal(V.gifLike(30001, false), false, 'lange Videos ohne Ton bleiben Videos');
  assert.equal(V.gifLike(3000, true), false);
  assert.equal(V.gifLike(3000, null), false, 'unbekannt: wie ein Video');
  assert.equal(V.gifLike(0, false), false, 'Länge unbekannt');
  assert.equal(V.gifLike(90000, null, true), true);
});

test('Ladekreis: voller Umfang bei 0, keiner bei 1', () => {
  const c = 2 * Math.PI * 21;
  assert.equal(V.ringOffset(0, c), c);
  assert.equal(V.ringOffset(1, c), 0);
  assert.ok(Math.abs(V.ringOffset(0.25, c) - c * 0.75) < 1e-9);
  assert.equal(V.ringOffset(2, c), 0);
  assert.equal(V.ringOffset(undefined, c), c);
});
