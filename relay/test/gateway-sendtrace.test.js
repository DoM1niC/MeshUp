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

test('Uhr des Handys geht vor, ohne Schätzung (zu wenige Umschläge): erstes Stück unbekannt, gesamt ab Ankunft', () => {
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

test('Uhr des Handys geht vor: Abweichung aus den Umschlägen des Geräts geschätzt, erstes Stück trotzdem gemessen', () => {
  const c = clock();
  const tr = new SendTrace({ now: c.now });
  // Handyuhr 12 s vor; Umschläge über eine stehende Verbindung brauchen 0,1–0,3 s.
  const ahead = 12000;
  for (const transit of [300, 100, 200]) {
    tr.observe('aa', c.t - transit + ahead, c.t);
    c.t += 1000;
  }
  // Die Sendung selbst wartete 2,5 s (Verbindung erst aufgebaut).
  tr.observe('aa', c.t - 2500 + ahead, c.t);
  tr.start('txn-3', 'aa', c.t - 2500 + ahead);
  c.t += 100;
  tr.acked('txn-3', ['e3']);
  c.t += 400;
  const r = tr.confirmed('e3', 'aa');
  assert.equal(r.toGateway, 2400, 'relativ zum schnellsten Umschlag (0,1 s)');
  assert.equal(r.clock, ahead - 100);
  assert.equal(r.total, 2400 + 100 + 400);
  assert.equal(SendTrace.describe(r), 'Sendung txn-3 bestätigt: Handy→Gateway ≈2,4 s · Bridge 0,1 s · zurück 0,4 s (gesamt 2,9 s, Handyuhr +11,9 s)');
  // Andere Geräte haben ihre eigene Schätzung; zu wenige Umschläge: wie früher.
  tr.observe('bb', c.t + ahead, c.t);
  tr.start('txn-4', 'bb', c.t + ahead);
  tr.acked('txn-4', ['e4']);
  assert.equal(tr.confirmed('e4', 'bb').toGateway, null);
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
