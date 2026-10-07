'use strict';

// Mitgliedersuche der Gruppeninfo – dieselben Fälle wie MemberSearchTest.kt in der App
// (app/src/test/resources/member_search_cases.json), damit App und Computer gleich finden.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const S = require('../src/renderer/membersearch.js');

const CASES = JSON.parse(fs.readFileSync(path.join(__dirname, '..', '..', 'app', 'src', 'test', 'resources', 'member_search_cases.json'), 'utf8'));

test('gemeinsame Fälle: passt ein Mitglied zur Suche?', () => {
  for (const c of CASES.match) assert.equal(S.matches(c.query, c.texts), c.expect, c.name);
});

test('gemeinsame Fälle: Filter lässt die Reihenfolge stehen (Admins zuerst)', () => {
  for (const c of CASES.filter) {
    assert.deepEqual(S.filter(c.members, c.query, (m) => m.texts).map((m) => m.name), c.expect, c.name);
  }
});

test('gemeinsame Fälle: Suchfeld ab 15 Mitgliedern', () => {
  assert.equal(S.MIN_MEMBERS, 15);
  for (const c of CASES.shows) assert.equal(S.shows(c.count), c.expect, String(c.count));
});

test('leere Suche gibt dieselbe Liste zurück, ohne Texte passt nichts', () => {
  const list = [{ n: 'Anna' }];
  assert.equal(S.filter(list, '  ', () => ['Anna']), list);
  assert.equal(S.matches('x', []), false);
  assert.equal(S.matches('x', undefined), false);
});
