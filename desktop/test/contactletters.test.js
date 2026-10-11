'use strict';

// Kontaktlisten nach Anfangsbuchstaben – dieselben Fälle wie ContactLettersTest.kt in der App.
const test = require('node:test');
const assert = require('node:assert/strict');
const L = require('../src/renderer/contactletters.js');

const id = (x) => x;

test('Buchstabe ohne Groß/Klein und Akzente, sonst „#“', () => {
  assert.equal(L.letter('anna'), 'A');
  assert.equal(L.letter('Ärger'), 'A');
  assert.equal(L.letter('  émile'), 'E');
  assert.equal(L.letter('жанна'), 'Ж');
  assert.equal(L.letter('4711'), L.OTHER);
  assert.equal(L.letter('😀 Party'), L.OTHER);
  assert.equal(L.letter('   '), L.OTHER);
});

test('sortiert wie Menschen es erwarten', () => {
  const names = ['zoe', 'Ärzte', 'Bert', 'anna', 'Ölaf', 'otto'];
  assert.deepEqual(L.sorted(names, id, 'de'), ['anna', 'Ärzte', 'Bert', 'Ölaf', 'otto', 'zoe']);
});

test('kurze Listen bleiben ein Abschnitt ohne Titel', () => {
  assert.deepEqual(L.sections(['b', 'a'], id, { lang: 'de' }), [{ title: null, items: ['a', 'b'] }]);
  assert.deepEqual(L.sections([], id, { lang: 'de' }), []);
});

test('lange Listen bekommen Buchstaben, „#“ zuletzt', () => {
  const s = L.sections(['+49 170', 'Bert', 'anna', 'Ärzte', '😀', 'Carl'], id, { from: 3, lang: 'de' });
  assert.deepEqual(
    s.map((x) => x.title),
    ['A', 'B', 'C', L.OTHER],
  );
  assert.deepEqual(s[0].items, ['anna', 'Ärzte']);
  assert.deepEqual(new Set(s.at(-1).items), new Set(['+49 170', '😀']));
});
