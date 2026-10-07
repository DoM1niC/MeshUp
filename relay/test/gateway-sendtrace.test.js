'use strict';

/** Laufzeit einer Sendung in ein Netz bis zur Bestätigung auf dem Handy (sendtrace.js) – fürs Log bei „hängt mit Uhr“. */
const test = require('node:test');
const assert = require('node:assert/strict');
const { SendTrace } = require('../src/gateway/sendtrace');

function clock(start = 1_000_000) {
  const c = { t: start, now: () => c.t };
  return c;
}

test('Drei Stücke: Handy→Gateway, Bridge, zurück – nur das sendende Gerät zählt, einmal', () => {
  const c = clock();
  const tr = new SendTrace({ now: c.now });
  tr.start('txn-1', 'aa', c.t - 300); // vom Handy vor 0,3 s versiegelt
  c.t += 80;
  tr.acked('txn-1', ['env-a', 'env-b']);
  c.t += 4200;
  assert.equal(tr.confirmed('env-b', 'bb'), null, 'anderes eigenes Gerät');
  const r = tr.confirmed('env-a', 'aa');
  assert.deepEqual(r, { txn: 'txn-1', toGateway: 300, bridge: 80, back: 4200, total: 4580 });
  assert.equal(SendTrace.describe(r), 'Sendung txn-1 bestätigt: Handy→Gateway 0,3 s · Bridge 0,1 s · zurück 4,2 s (gesamt 4,6 s)');
  assert.equal(tr.confirmed('env-a', 'aa'), null, 'nur einmal');
  assert.equal(tr.byTxn.size, 0);
  assert.equal(tr.byEnvelope.size, 0);
});

test('Uhr des Handys geht vor: erstes Stück unbekannt, gesamt ab Ankunft', () => {
  const c = clock();
  const tr = new SendTrace({ now: c.now });
  tr.start('txn-2', 'aa', c.t + 2000);
  c.t += 100;
  tr.acked('txn-2', ['e']);
  c.t += 100;
  const r = tr.confirmed('e', 'aa');
  assert.equal(r.toGateway, null);
  assert.equal(r.total, 200);
  assert.match(SendTrace.describe(r), /Handy→Gateway \? · /);
});

test('Ohne Bestätigung bleibt nichts liegen: alt, doppelt, zu viele', () => {
  const c = clock();
  const tr = new SendTrace({ now: c.now, maxAgeMs: 1000, maxEntries: 3 });
  tr.start('alt', 'aa', c.t);
  c.t += 2000;
  tr.start('neu', 'aa', c.t);
  assert.ok(!tr.byTxn.has('alt'), 'abgelaufen');
  tr.start('neu', 'aa', c.t - 999_999);
  assert.equal(tr.byTxn.get('neu').createdAt, c.t, 'doppelt angekommen: der erste zählt');
  for (const t of ['x', 'y', 'z']) tr.start(t, 'aa', c.t);
  assert.equal(tr.byTxn.size, 3);
  assert.ok(!tr.byTxn.has('neu'), 'die älteste fällt heraus');
  assert.equal(tr.confirmed('unbekannt', 'aa'), null);
  tr.acked('fremd', ['e']);
  assert.equal(tr.byEnvelope.size, 0);
});
