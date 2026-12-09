'use strict';

// Sprachnachrichten weiterspielen (src/renderer/voicechain.js): nur direkt folgende desselben Absenders, eine Antwort
// dazwischen beendet die Kette – wie in der App (ui.chat.VoiceChain) und bei WhatsApp.
const test = require('node:test');
const assert = require('node:assert/strict');
const C = require('../src/renderer/voicechain');

const voice = (id, extra = {}) => ({ id, kind: 3, outgoing: false, senderKey: 'anna', voice: { ms: 3000, played: true }, ...extra });
const mine = (id, extra = {}) => voice(id, { outgoing: true, senderKey: 'me', ...extra });
const nextOf = (msgs, id) => C.next(msgs, id)?.id ?? null;

test('derselbe Absender: weiter, gehört oder nicht', () => {
  const msgs = [voice('1'), voice('2'), voice('3', { voice: { ms: 3000, played: false } })];
  assert.equal(nextOf(msgs, '1'), '2');
  assert.equal(nextOf(msgs, '2'), '3');
  assert.equal(nextOf(msgs, '3'), null, 'die neueste');
});

test('eigene Sprachnachrichten am Stück ebenso', () => {
  assert.equal(nextOf([mine('1'), mine('2')], '1'), '2');
});

test('eine Antwort dazwischen beendet die Kette – auch als Sprachnachricht', () => {
  const msgs = [voice('1'), mine('2'), voice('3')];
  assert.equal(nextOf(msgs, '1'), null);
  assert.equal(nextOf(msgs, '2'), null);
  assert.equal(nextOf([voice('1'), { id: '2', kind: 0, senderKey: 'anna', text: 'hi' }, voice('3')], '1'), null, 'Text dazwischen');
});

test('in Gruppen: jemand anderes dazwischen beendet die Kette', () => {
  assert.equal(nextOf([voice('1'), voice('2', { senderKey: 'ben' })], '1'), null);
});

test('nie von selbst: einmal anhören, gelöscht, noch nicht gesendet, noch am Handy zu laden', () => {
  assert.equal(nextOf([voice('1'), voice('2', { viewOnce: { kind: 'voice' } })], '1'), null);
  assert.equal(nextOf([voice('1'), voice('2', { viewOnceElsewhere: true })], '1'), null);
  assert.equal(nextOf([voice('1'), voice('2', { deleted: true })], '1'), null);
  assert.equal(nextOf([mine('1'), mine('pending-2')], '1'), null);
  assert.equal(nextOf([voice('1'), voice('2', { voice: { ms: 90000, ready: false } })], '1'), null);
});

test('unbekannte Nachricht (anderer Chat geöffnet): Schluss', () => {
  assert.equal(nextOf([voice('1'), voice('2')], 'x'), null);
  assert.equal(nextOf(undefined, '1'), null);
});
