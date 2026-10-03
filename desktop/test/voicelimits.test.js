'use strict';

// Grenzen der Sprachnachrichten vom Computer – dieselben Werte wie VoiceLimits.kt in der App.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const L = require('../src/renderer/voicelimits');

test('Normale Chats: bis 30 Minuten mit 24 kbit/s, in anonymen Gruppen 3 Minuten mit festen 16 kbit/s', () => {
  const normal = L.forChat(false);
  assert.equal(normal.ms, 30 * 60 * 1000);
  assert.equal(normal.bitrate, 24000);
  assert.equal(normal.mode, 'variable');
  // 30 Minuten mit 24 kbit/s passen unter die Größe, die das Handy annimmt (6 MB).
  assert.ok((normal.ms / 1000) * (normal.bitrate / 8) < normal.bytes);
  assert.ok(normal.bytes < 6 * 1024 * 1024);
  const anonymous = L.forChat(true);
  assert.equal(anonymous.ms, 3 * 60 * 1000);
  assert.equal(anonymous.bitrate, 16000);
  assert.equal(anonymous.mode, 'constant');
  // Der Ton von 3 Minuten bleibt unter dem, was die App als Pseudonym aufnimmt (INLINE_FILE_BYTES, 380 KB).
  assert.ok((anonymous.ms / 1000) * (anonymous.bitrate / 8) < 380 * 1024 * 0.97);
});

test('Hinweis 15 s vor dem Ende mit den Restsekunden, vorher und danach nicht', () => {
  const limit = L.forChat(true);
  assert.equal(L.warning(0, limit), 0);
  assert.equal(L.warning(164999, limit), 0);
  assert.equal(L.warning(165000, limit), 15);
  assert.equal(L.warning(165049, limit), 15);
  assert.equal(L.warning(170000, limit), 10);
  assert.equal(L.warning(179990, limit), 1);
  assert.equal(L.warning(180000, limit), 0);
  assert.equal(L.warning(29 * 60 * 1000 + 45000, L.forChat(false)), 15);
});

test('Schluss nach der Höchstdauer – in normalen Chats auch an der Höchstgröße', () => {
  const anonymous = L.forChat(true);
  assert.equal(L.reached(179999, 10 * 1024 * 1024, anonymous), false, 'als Pseudonym begrenzt nur die Dauer');
  assert.equal(L.reached(180000, 0, anonymous), true);
  const normal = L.forChat(false);
  assert.equal(L.reached(60000, 100000, normal), false);
  assert.equal(L.reached(60000, normal.bytes, normal), true);
  assert.equal(L.reached(normal.ms, 0, normal), true);
});

test('Gleiche Werte wie VoiceLimits.kt in der App', () => {
  const kt = fs.readFileSync(path.join(__dirname, '../../app/src/main/java/eu/threedns/meshup/audio/VoiceLimits.kt'), 'utf8');
  const value = (name) => {
    const m = new RegExp(`const val ${name} = ([^\\n]+)`).exec(kt);
    assert.ok(m, name);
    // Ausdrücke wie „30 * 60_000“ oder „6 * 1024 * 1024“.
    return m[1].replace(/_/g, '').split('*').reduce((p, x) => p * Number(x.trim()), 1);
  };
  assert.equal(L.MAX_MS, value('MAX_MS'));
  assert.equal(L.INLINE_MS, value('INLINE_MS'));
  assert.equal(L.WARN_BEFORE_MS, value('WARN_BEFORE_MS'));
  assert.ok(L.MAX_BYTES < value('MAX_FILE_BYTES'));
});
