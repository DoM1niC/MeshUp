'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const C = require('../src/renderer/phonecompat');

const app = fs.readFileSync(path.join(__dirname, '../src/renderer/app.js'), 'utf8');
const i18n = fs.readFileSync(path.join(__dirname, '../src/renderer/i18n.js'), 'utf8');

test('Stufe 34: Hinweis auf gesperrte Chats erst mit einem Handy, das ihn schickt', () => {
  assert.ok(C.API_LEVEL >= 34);
  assert.equal(C.FEATURE_LEVEL.lockedChats, 34);
  assert.ok(!C.supports(33, 'lockedChats'), 'älteres Handy: kein Hinweis, offener Chat bleibt');
  assert.ok(C.supports(34, 'lockedChats'));
  // Keine neue Anfrage – nur ein Feld an „chats“.
  assert.equal(C.requiredLevel('chats'), 1);
});

test('Hinweis über der Chatliste – nur ohne Suche und Filter, in beiden Sprachen', () => {
  assert.match(app, /function lockedHintEl\(\)/);
  // Stufe 45: „Alle“ auch, wenn die gemerkte eigene Liste gelöscht ist (chatFilterNow, chatlist.js activeFilter).
  assert.match(app, /if \(!S\.lockedHint \|\| !canUse\('lockedChats'\) \|\| S\.query\.trim\(\) \|\| chatFilterNow\(\) !== 'all'\) return null;/);
  assert.equal((i18n.match(/locked_chats_hint:/g) || []).length, 2);
  assert.match(i18n, /locked_chats_hint: 'Locked chats are only visible on your phone'/);
  assert.match(i18n, /locked_chats_hint: 'Gesperrte Chats sind nur auf dem Handy sichtbar'/);
});

test('Ein offener Chat, der aus der Liste verschwindet (am Handy gesperrt), schließt', () => {
  assert.match(app, /if \(S\.open && canUse\('lockedChats'\) && !chats\.some\(\(c\) => c\.id === S\.open\)\) closeChat\(\);/);
  // Antwort und Ereignis reichen den Hinweis weiter; fehlt er (ältere Handys), bleibt der bisherige.
  assert.match(app, /onChats\(chats\.chats, chats\.lockedHint\)/);
  assert.match(app, /onChats\(chats, m\.lockedHint\)/);
  assert.match(app, /if \(typeof lockedHint === 'boolean'\) S\.lockedHint = lockedHint;/);
});
