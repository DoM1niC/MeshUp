'use strict';

// Lesestand in Matrix-Gruppen – dieselbe Regel wie NetReadMarks.kt bzw. ChatScreen in der App (höchstens vier Bilder).
const test = require('node:test');
const assert = require('node:assert/strict');
const R = require('../src/renderer/readmarks');

const lenny = { key: 'x:a', name: 'Lenny', avatarId: 'p1', at: 300 };
const sera = { key: 'x:b', name: 'Sera', avatarId: null, at: 100 };
const fritz = { key: 'x:c', name: 'Fritz', avatarId: 'p3', at: 200 };

test('ohne readers keine Leser', () => {
  assert.deepEqual(R.of([{ id: '1' }]), []);
  assert.deepEqual(R.of([{ id: '1', readers: [] }, null]), []);
});

test('zuletzt gelesen zuerst', () => {
  assert.deepEqual(
    R.of([{ readers: [sera, lenny, fritz] }]).map((r) => r.name),
    ['Lenny', 'Fritz', 'Sera'],
  );
});

test('Album: Leser aller Teile, jeder nur einmal mit seinem neuesten Stand', () => {
  const older = { ...lenny, at: 50 };
  const out = R.of([{ readers: [older, sera] }, { readers: [lenny] }]);
  assert.deepEqual(
    out.map((r) => [r.name, r.at]),
    [
      ['Lenny', 300],
      ['Sera', 100],
    ],
  );
});

test('Einträge ohne Schlüssel fallen weg', () => {
  assert.deepEqual(R.of([{ readers: [{ name: 'kaputt', at: 9 }, sera] }]), [sera]);
});

test('„+N“ erst hinter vier Bildern', () => {
  assert.equal(R.MAX_FACES, 4);
  assert.equal(R.overflow(0), 0);
  assert.equal(R.overflow(4), 0);
  assert.equal(R.overflow(5), 1);
  assert.equal(R.overflow(21), 17);
});
