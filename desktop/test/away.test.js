'use strict';

const test = require('node:test');
const assert = require('node:assert');
const Away = require('../src/renderer/away.js');
const C = require('../src/renderer/phonecompat.js');

const from = new Date(2027, 0, 2, 14, 0).getTime();
const until = new Date(2027, 0, 5, 9, 30).getTime();
const chat = { id: 'anna', away: { from, until, text: 'Im Urlaub' } };

test('Banner steht genau im Zeitraum', () => {
  assert.ok(C.API_LEVEL >= 67);
  assert.equal(Away.current(chat, from - 1), null);
  assert.deepEqual(Away.current(chat, from), { from, until, text: 'Im Urlaub' });
  assert.ok(Away.current(chat, until - 1));
  assert.equal(Away.current(chat, until), null);
});

test('ohne Abwesenheit, von älteren Handys und mit Unsinn: kein Banner', () => {
  for (const c of [null, undefined, {}, { away: null }, { away: {} }, { away: { from: 'x', until: 'y' } }, { away: { from, until: null } }]) {
    assert.equal(Away.current(c, from), null);
    assert.equal(Away.wait(c, from), null);
  }
  assert.equal(Away.current({ away: { from, until } }, from).text, '');
});

test('zieht bei Beginn und Ende nach, sonst höchstens jede Minute', () => {
  assert.equal(Away.wait(chat, from - 5_000), 5_000);
  assert.equal(Away.wait(chat, from - 3_600_000), Away.MAX_WAIT_MS);
  assert.equal(Away.wait(chat, until - 10), 250);
  assert.equal(Away.wait(chat, until), null);
});

test('Zeitpunkt mit Jahr nur, wenn es ein anderes ist', () => {
  assert.match(Away.moment(from, from, 'de-DE'), /^2\. Jan\.?, 14:00$/);
  assert.match(Away.moment(from, new Date(2026, 11, 30).getTime(), 'de-DE'), /2027, 14:00$/);
});
