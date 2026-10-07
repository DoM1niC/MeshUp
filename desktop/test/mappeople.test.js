'use strict';

// Wer auf die Karte am Computer kommt (src/renderer/mappeople.js) – wie ui.location.MapPeople in der App.
const test = require('node:test');
const assert = require('node:assert/strict');
const P = require('../src/renderer/mappeople');

const now = 1_000_000_000;
const min = 60000;
const entry = (o) => ({ message: 'm', chat: 'c', key: 'k', name: 'Lucas', avatarId: null, own: false, lat: 52.5, lon: 13.4, accuracy: 10, updated: now - min, until: now + 30 * min, ...o });

test('Laufende Live-Standorte: je Absender die neueste Position, eigene zusammengefasst', () => {
  const live = [
    entry({ message: 'l1', key: 'a', name: 'Lucas', updated: now - 3 * min }),
    entry({ message: 'l2', key: 'a', name: 'Lucas', updated: now - min, lat: 52.6 }),
    entry({ message: 'm1', key: 'b', name: 'Mama', updated: now - 10 * min }),
    entry({ message: 'o1', key: 'me', own: true, updated: now - 2 * min, until: now + 10 * min }),
    entry({ message: 'o2', key: 'me', own: true, updated: now - min, until: now + 60 * min, lat: 48.1 }),
    // Abgelaufen bzw. ohne Position: nicht auf der Karte.
    entry({ message: 'x1', key: 'x', until: now - 1 }),
    entry({ message: 'x2', key: 'y', lat: null }),
  ];
  const people = P.build(null, live, now);
  assert.deepEqual(people.map((p) => p.id), ['live:a', 'live:b', 'me']);
  assert.equal(people[0].message, 'l2');
  assert.equal(people[0].freshness, 'live');
  // Seit fünf Minuten nichts mehr: veraltet (eigene nie).
  assert.equal(people[1].freshness, 'stale');
  const me = people[2];
  assert.equal(me.shares, 2);
  assert.equal(me.until, now + 60 * min);
  assert.equal(me.lat, 48.1);
  assert.equal(me.freshness, 'live');
});

test('Geöffnete Nachricht: zuerst, fest, beendet oder bei ihrer Person', () => {
  const live = [entry({ message: 'l1', key: 'a', name: 'Lucas' })];
  const fixed = entry({ message: 'f1', key: 'b', name: 'Mama', until: 0 });
  let people = P.build(fixed, live, now);
  assert.deepEqual(people.map((p) => p.id), ['msg:f1', 'live:a']);
  assert.equal(people[0].freshness, 'fixed');
  assert.ok(people[0].focused);
  // Laufender Live-Standort der geöffneten Nachricht: ihre Person, nicht doppelt.
  people = P.build(entry({ message: 'l0', key: 'a' }), live, now);
  assert.deepEqual(people.map((p) => p.id), ['live:a']);
  assert.ok(people[0].focused);
  // Beendet: nur, weil man sie geöffnet hat.
  people = P.build(entry({ message: 'e1', key: 'c', until: now - min }), [], now);
  assert.equal(people[0].freshness, 'ended');
});

test('Eintrag aus einer Nachricht im Chat', () => {
  const m = { id: 'm9', outgoing: false, sender: 'Lucas Brandt', senderKey: 'a1', senderAvatarId: 'av', time: now - 5 * min, location: { lat: 1, lon: 2, accuracy: 8, live: false, until: 0, updated: 0 } };
  const e = P.fromMessage(m, 'aa11');
  assert.deepEqual(e, { message: 'm9', chat: 'aa11', key: 'a1', name: 'Lucas Brandt', avatarId: 'av', own: false, lat: 1, lon: 2, accuracy: 8, updated: now - 5 * min, until: 0 });
  // Live-Standort im Netz (until −1 vom Handy als 0): fest.
  assert.equal(P.fromMessage({ ...m, location: { ...m.location, until: -1 } }).until, 0);
  assert.equal(P.fromMessage({ id: 'x' }), null);
});

test('Was unter dem Namen steht und ob „Live-Standorte“ ins Menü kommt', () => {
  const [lucas, me] = P.build(null, [entry({ key: 'a', updated: now - 3 * min }), entry({ key: 'me', own: true })], now);
  assert.deepEqual(P.status(lucas, now), { kind: 'live', until: now + 30 * min, ago: { kind: 'min', n: 3 } });
  assert.deepEqual(P.status(me, now), { kind: 'own', until: now + 30 * min });
  assert.deepEqual(P.status({ freshness: 'fixed', updated: 5, accuracy: 12.4 }, now), { kind: 'fixed', at: 5, accuracy: 12 });
  assert.deepEqual(P.agoOf(now - 20000, now), { kind: 'now' });
  assert.deepEqual(P.agoOf(now - 125 * min, now), { kind: 'hours', n: 2 });
  assert.equal(P.agoOf(now - 25 * 60 * min, now).kind, 'at');
  assert.ok(P.anyRunning([entry({})], now));
  assert.ok(!P.anyRunning([entry({ until: now })], now));
  assert.ok(!P.anyRunning(undefined, now));
});
