'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const F = require('../src/renderer/textfold');

/** Wie app/src/test/.../util/TextFoldTest.kt. */
test('Falten: Groß/Klein, Akzente, Umlaute und ß', () => {
  assert.equal(F.fold('Lauftreff Süd'), 'lauftreff sud');
  assert.equal(F.fold('Fußball'), 'fussball');
  assert.equal(F.fold('STRASSE'), 'strasse');
  assert.equal(F.fold('ÆŒØŁĐÉ'), 'aeoeolde');
  assert.ok(F.includes('Lauftreff Süd', 'sud'));
  assert.ok(F.includes('Fußball und Tennis', 'fussball'));
  assert.ok(F.includes('Strasse', 'straße'));
  assert.ok(F.includes('Straße', 'STRASSE'));
  assert.ok(F.includes('José', 'josé'), 'Akzent als eigenes Zeichen');
  assert.ok(F.includes('x', '  '), 'leere Suche passt');
  assert.ok(!F.includes(null, 'a'));
  assert.ok(!F.includes('Süd', 'nord'));
});

test('Treffer im Originaltext', () => {
  const text = 'Große Straße in Süd';
  const m = F.find(text, 'strasse');
  assert.equal(text.slice(m.start, m.end), 'Straße');
  const s = F.find(text, 'sud');
  assert.equal(text.slice(s.start, s.end), 'Süd');
  const decomposed = 'José Müller';
  const j = F.find(decomposed, 'jose');
  assert.equal(decomposed.slice(j.start, j.end), 'José', 'zerlegter Akzent gehört zum Treffer');
  assert.equal(F.find(text, 'nord'), null);
  assert.equal(F.find(text, ''), null);
  const emoji = '🏃 Lauftreff';
  const l = F.find(emoji, 'lauf');
  assert.equal(emoji.slice(l.start, l.end), 'Lauf');
  const all = 'Süd, sud und SÜD';
  assert.deepEqual(
    F.findAll(all, 'sud').map((x) => all.slice(x.start, x.end)),
    ['Süd', 'sud', 'SÜD'],
  );
  assert.equal(F.findAll('aaaa', 'aa').length, 2);
});

test('Teile für die Hervorhebung', () => {
  const mark = (x) => `[${x}]`;
  assert.deepEqual(F.parts('Lauftreff Süd', 'sud', mark), ['Lauftreff ', '[Süd]']);
  assert.deepEqual(F.parts('Süd', '', mark), ['Süd']);
  assert.deepEqual(F.parts('Nord', 'sud', mark), ['Nord']);
});
