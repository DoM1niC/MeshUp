'use strict';

// Teil-Updates vom Handy (Stufe 28) einarbeiten – renderer/partial.js.
const test = require('node:test');
const assert = require('node:assert/strict');
const P = require('../src/renderer/partial');
const { stillPending } = require('../src/renderer/delivery');

const msg = (id, time, o = {}) => ({ id, time, outgoing: false, text: id, status: 3, ...o });

test('Chatliste: Geänderte ersetzen, Reihenfolge vom Handy, Weggefallene gehen', () => {
  const current = [{ id: 'a', unread: 0 }, { id: 'b', unread: 0 }, { id: 'c', unread: 0 }];
  const out = P.chats(current, [{ id: 'c', unread: 2, typing: true }], ['c', 'a']);
  assert.deepEqual(out, [{ id: 'c', unread: 2, typing: true }, { id: 'a', unread: 0 }]);
  assert.equal(out[1], current[0], 'unverändert: dasselbe Objekt');
  assert.deepEqual(P.chats(current, [{ id: 'd', unread: 1 }], ['d', 'a', 'b', 'c']).map((c) => c.id), ['d', 'a', 'b', 'c'], 'neuer Chat');
  assert.equal(P.chats(current, [], ['a', 'x']), null, 'unbekannter Chat: ganze Liste anfragen');
  assert.equal(P.chats(current, [], undefined), null);
});

test('Verlauf: Haken einer Nachricht – nur sie wird ersetzt, der Rest bleibt', () => {
  const current = [msg('m1', 1), msg('m2', 2, { status: 1, outgoing: true }), msg('m3', 3)];
  const out = P.messages(current, [msg('m2', 2, { status: 3, outgoing: true })]);
  assert.deepEqual(out.map((m) => [m.id, m.status]), [['m1', 3], ['m2', 3], ['m3', 3]]);
  assert.equal(out[0], current[0]);
});

test('Verlauf: neue unten, gelöschte weg, ältere (ins Fenster gerückte) nach der Zeit einsortiert', () => {
  const current = [msg('m1', 10), msg('m2', 20), msg('m3', 30)];
  const out = P.messages(current, [msg('m4', 40), msg('m0', 5)], ['m2']);
  assert.deepEqual(out.map((m) => m.id), ['m0', 'm1', 'm3', 'm4']);
  // Gleichzeitige behalten ihre Folge.
  const same = P.messages([msg('a', 10)], [msg('b', 10), msg('c', 10)]);
  assert.deepEqual(same.map((m) => m.id), ['a', 'b', 'c']);
});

test('Verlauf: eben Geschriebenes bleibt unten, bis das Handy es schickt', () => {
  const now = Date.now();
  const current = [msg('m1', now - 1000), { id: `pending-${now}`, outgoing: true, text: 'Hallo', time: now, status: 0 }];
  const still = P.messages(current, [msg('m1', now - 1000, { status: 2 })], [], stillPending);
  assert.deepEqual(still.map((m) => m.id), ['m1', `pending-${now}`]);
  const real = P.messages(still, [msg('r1', now + 50, { outgoing: true, text: 'Hallo', status: 1 })], [], stillPending);
  assert.deepEqual(real.map((m) => m.id), ['m1', 'r1'], 'die echte übernimmt');
});
