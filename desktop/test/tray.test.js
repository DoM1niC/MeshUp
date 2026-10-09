'use strict';

// Menüleiste am Mac: Neben dem einfarbigen Symbol steht die Zahl der Ungelesenen (main/tray.js).
const test = require('node:test');
const assert = require('node:assert/strict');
const { unreadTitle } = require('../src/main/tray');

test('Zahl neben dem Symbol: leer ohne Ungelesene, ab 100 „99+“', () => {
  assert.equal(unreadTitle(0), '');
  assert.equal(unreadTitle(-3), '');
  assert.equal(unreadTitle(undefined), '');
  assert.equal(unreadTitle(1), '1');
  assert.equal(unreadTitle(7.9), '7');
  assert.equal(unreadTitle(99), '99');
  assert.equal(unreadTitle(100), '99+');
});
