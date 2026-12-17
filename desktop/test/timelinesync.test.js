'use strict';

// Selbstheilung des offenen Verlaufs – renderer/timelinesync.js.
const test = require('node:test');
const assert = require('node:assert/strict');
const { behind, GRACE_MS } = require('../src/renderer/timelinesync');

const msg = (id, time, o = {}) => ({ id, time, outgoing: false, text: id, ...o });
const chat = (o = {}) => ({ id: 'c1', lastId: 'm3', lastTime: 3000, ...o });

test('Chatliste kennt eine neuere letzte Nachricht als der Verlauf: hinten', () => {
  const msgs = [msg('m1', 1000), msg('m2', 2000)];
  assert.equal(behind(chat(), msgs), 'm3');
});

test('Die letzte Nachricht steht im Verlauf: nicht hinten', () => {
  assert.equal(behind(chat(), [msg('m1', 1000), msg('m3', 2500)]), null, 'auch wenn ihre Zeit älter ist als die der Chatliste');
});

test('Eben am Computer geschrieben (pending-…): zählt nicht als angekommen', () => {
  // So hing „mega“ mit der Uhr: Die Chatliste hatte die gesendete Nachricht schon, der Verlauf nur die wartende Blase.
  const msgs = [msg('m1', 1000), msg('pending-2999', 2999, { outgoing: true, text: 'mega' })];
  assert.equal(behind(chat(), msgs), 'm3');
});

test('Verlauf hat schon gleich Altes oder Neueres: die Chatliste hinkt, nicht der Verlauf', () => {
  assert.equal(behind(chat(), [msg('m1', 1000), msg('m4', 3000)]), null);
  assert.equal(behind(chat(), [msg('m5', 4000)]), null);
});

test('Leerer Verlauf, aber eine letzte Nachricht: hinten', () => {
  assert.equal(behind(chat(), []), 'm3');
  assert.equal(behind(chat(), undefined), 'm3');
});

test('Ohne lastId (ältere Handys), im Thread oder ohne Chat: nie', () => {
  const msgs = [msg('m1', 1000)];
  assert.equal(behind(chat({ lastId: undefined }), msgs), null);
  assert.equal(behind(chat({ lastId: '' }), msgs), null);
  assert.equal(behind(chat({ lastThread: 'root1' }), msgs), null, 'letzte Nachricht in einem Thread: nicht in der Haupt-Timeline');
  assert.equal(behind(null, msgs), null);
});

test('Wartezeit bis zum Neuöffnen: einige Sekunden', () => {
  assert.ok(GRACE_MS >= 2000 && GRACE_MS <= 10000);
});
