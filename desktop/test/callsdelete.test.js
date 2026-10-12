'use strict';

// Anrufliste löschen am Computer, Stufe 37: Funktionsstufe (phonecompat.js), Menüs und Texte in der Oberfläche.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const C = require('../src/renderer/phonecompat');

const SRC = path.join(__dirname, '../src');
const read = (f) => fs.readFileSync(path.join(SRC, f), 'utf8');

test('Stufe 37: „callsDelete“; ältere Handys ohne Löschen', () => {
  assert.ok(C.API_LEVEL >= 37);
  assert.equal(C.requiredLevel('callsDelete'), 37);
  assert.equal(C.FEATURE_LEVEL.callsDelete, 37);
  assert.ok(!C.supports(36, 'callsDelete'));
  assert.ok(C.supports(37, 'callsDelete'));
  // Die Liste selbst gibt es weiter ab Stufe 16.
  assert.equal(C.requiredLevel('calls'), 16);
});

test('Anrufliste: Rechtsklick löscht alle Anrufe einer Zeile, ⋮ leert die Liste mit Rückfrage', () => {
  const nav = read('renderer/nav.js');
  assert.match(nav, /oncontextmenu: \(e\) => callRowMenu\(e, c\)/);
  // Sichtbar auch ohne Rechtsklick: der Pfeil ⌄ in der Zeile wie in der Chatliste.
  assert.match(nav, /callRowMenuButton\(c\)/);
  assert.match(nav, /class: 'row-menu'/);
  assert.match(nav, /deleteCalls\(\{ ids: c\.ids \}\)/);
  assert.match(nav, /deleteCalls\(\{ all: true \}\)/);
  assert.match(nav, /api\.rpc\('callsDelete', args\)/);
  const i18n = read('renderer/i18n.js');
  for (const key of ['calls_clear', 'calls_clear_title', 'calls_clear_text', 'call_delete']) {
    assert.equal(i18n.split(`${key}:`).length - 1, 2, `${key} auf Englisch und Deutsch`);
  }
});
