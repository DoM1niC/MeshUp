'use strict';

// Ton und Speichern im Status-Betrachter (src/renderer/storymedia.js): gemerkte Wahl, Dateinamen, Textstücke je Zeile.
const test = require('node:test');
const assert = require('node:assert/strict');
const M = require('../src/renderer/storymedia');

function memory(initial = {}) {
  const data = { ...initial };
  return { data, storage: () => ({ getItem: (k) => (k in data ? data[k] : null), setItem: (k, v) => { data[k] = String(v); } }) };
}

test('Ton: ohne eigene Wahl mit Ton, sonst die gemerkte Wahl', () => {
  assert.equal(M.parseSound(null), null);
  assert.equal(M.parseSound('kaputt'), null);
  assert.equal(M.parseSound('off'), true);
  assert.equal(M.parseSound('on'), false);
  assert.equal(M.startMuted(null), false, 'automatisch mit Ton (sperrt der Browser das, stumm)');
  assert.equal(M.startMuted(true), true);
  assert.equal(M.startMuted(false), false);
});

test('Ton: Wahl übersteht Neuladen, gesperrter Speicher heißt automatisch', () => {
  const m = memory();
  assert.equal(M.loadSound(m.storage), null);
  M.saveSound(m.storage, true);
  assert.equal(m.data[M.SOUND_KEY], 'off');
  assert.equal(M.loadSound(m.storage), true);
  M.saveSound(m.storage, false);
  assert.equal(M.loadSound(m.storage), false);
  const blocked = () => {
    throw new Error('SecurityError');
  };
  assert.equal(M.loadSound(blocked), null);
  assert.doesNotThrow(() => M.saveSound(blocked, true));
});

test('Speichern: Dateinamen wie in der App, je Art die Endung', () => {
  const at = new Date(2026, 9, 4, 9, 41, 7).getTime();
  assert.equal(M.fileName(M.KIND.IMAGE, at), 'MeshUp_Status_20261004_094107.jpg');
  assert.equal(M.fileName(M.KIND.VIDEO, at), 'MeshUp_Status_20261004_094107.mp4');
  assert.equal(M.fileName(M.KIND.TEXT, at), 'MeshUp_Status_20261004_094107.png');
  assert.match(M.fileName(M.KIND.TEXT, null), /^MeshUp_Status_\d{8}_\d{6}\.png$/);
  assert.deepEqual(M.TEXT_IMAGE, { width: 1080, height: 1920 });
});

test('Textstatus als Bild: Zeichen je Zeile zu Stücken, die sich am Stück zeichnen lassen', () => {
  const ch = (text, left, top, w = 10, hgt = 30) => ({ text, left, top, right: left + w, bottom: top + hgt });
  const runs = M.lineRuns([ch('H', 0, 0), ch('a', 10, 0), ch('l', 20, 0), ch('\n', 30, 0, 0), ch('l', 5, 36), ch('o', 15, 36)]);
  assert.deepEqual(runs.map((r) => [r.text, r.left, r.top, r.right]), [['Hal', 0, 0, 30], ['lo', 5, 36, 25]]);
  // Lücke (etwa ein anderes Stück dazwischen) beginnt ein neues Stück.
  assert.equal(M.lineRuns([ch('a', 0, 0), ch('b', 40, 0)]).length, 2);
  // Von rechts nach links (Hebräisch): Textreihenfolge bleibt, das Stück wächst nach links.
  const rtl = M.lineRuns([ch('א', 90, 0), ch('ב', 80, 0), ch('ג', 70, 0)]);
  assert.deepEqual(rtl.map((r) => [r.text, r.left, r.right, r.dir]), [['אבג', 70, 100, 'rtl']]);
  assert.deepEqual(M.lineRuns([]), []);
});
