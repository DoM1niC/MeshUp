'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const RM = require('../src/renderer/rowmotion.js');

/** Einfache Zeile: nur, was ghosts() braucht (Schlüssel, Geist-Merker). */
const row = (key, ghost = false) => ({ _key: key, _ghost: ghost });
const box = (...children) => ({ children });

test('Weggefallene, sichtbare Zeilen bleiben als Geist an ihrer alten Stelle', () => {
  const [a, b, c, d] = ['a', 'b', 'c', 'd'].map((k) => row(k));
  const before = new Map([[a, 0], [b, 50], [c, 100]]);
  // b ist weg (für mich gelöscht), d ist neu unten.
  const out = [a, c, d];
  const { list, fresh } = RM.ghosts(box(a, b, c), out, new Set(out), before);
  assert.deepEqual(list.map((x) => x._key), ['a', 'b', 'c', 'd']);
  assert.deepEqual(fresh.map((x) => x._key), ['b']);
});

test('Unsichtbare (weit oben) gehen gleich, Ladekreis und Tipp-Anzeige nie als Geist', () => {
  const [old, a, typing] = [row('old'), row('a'), row('typing')];
  const before = new Map([[a, 300], [typing, 400]]);
  const out = [a];
  const { list, fresh } = RM.ghosts(box(old, a, typing), out, new Set(out), before);
  assert.deepEqual(list.map((x) => x._key), ['a']);
  assert.equal(fresh.length, 0);
});

test('Ein schon verschwindender Geist bleibt beim nächsten Neuzeichnen stehen, ohne neu anzufangen', () => {
  const [a, g, c] = [row('a'), row('g', true), row('c')];
  const out = [a, c];
  const { list, fresh } = RM.ghosts(box(a, g, c), out, new Set(out), new Map());
  assert.deepEqual(list.map((x) => x._key), ['a', 'g', 'c']);
  assert.equal(fresh.length, 0);
});

test('Geist ganz unten (kein bleibender Nachbar danach) bleibt am Ende', () => {
  const [a, b] = [row('a'), row('b')];
  const out = [a];
  const { list } = RM.ghosts(box(a, b), out, new Set(out), new Map([[b, 10]]));
  assert.deepEqual(list.map((x) => x._key), ['a', 'b']);
});
