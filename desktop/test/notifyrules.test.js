'use strict';

// Wann benachrichtigen, wann schließen, Zähler am Symbol (src/renderer/notifyrules.js).
const test = require('node:test');
const assert = require('node:assert/strict');
const { ChatNotifier, messageKey, unreadTotal, BACKLOG_MS } = require('../src/renderer/notifyrules');

const T0 = 1_800_000_000_000;
const MIN = 60_000;

/** Chat wie in der Liste vom Handy. */
function chat(id, fields = {}) {
  return { id, title: id.toUpperCase(), lastText: 'Hallo', lastKind: 0, lastOutgoing: false, lastTime: T0 - 10 * MIN, lastId: `${id}-m0`, unread: 0, muted: false, ...fields };
}

/** Notifier, der schon einmal verbunden war und die Liste [chats] kennt (Start lange vorbei). */
function ready(chats, { at = T0 - 30 * MIN } = {}) {
  const n = new ChatNotifier({ startedAt: at - MIN });
  n.connected(at);
  n.update(chats);
  return n;
}

const ids = (r) => r.notify.map((x) => x.chat.id);

test('Programmstart: Was schon ungelesen war, meldet die erste Liste nicht', () => {
  const n = new ChatNotifier({ startedAt: T0 });
  n.connected(T0 + 2000);
  const r = n.update([chat('a', { unread: 3, lastTime: T0 - 5 * MIN }), chat('b', { unread: 1, lastTime: T0 - 1000 }), chat('c', { unread: 2, muted: true })]);
  assert.deepEqual(ids(r), []);
  assert.deepEqual(r.close, []);
  // Zähler: Summe der Ungelesenen ohne stumme Chats.
  assert.equal(r.badge, 4);
});

test('Programmstart: Kam die Nachricht nach dem Start (Handy verband sich später), wird sie gemeldet', () => {
  const n = new ChatNotifier({ startedAt: T0 });
  n.connected(T0 + 20_000);
  const r = n.update([chat('a', { unread: 1, lastTime: T0 + 15_000 }), chat('b', { unread: 1, lastTime: T0 - 2000 })]);
  assert.deepEqual(ids(r), ['a']);
});

test('Neue Nachricht: genau eine Benachrichtigung; dieselbe Liste noch einmal meldet nichts', () => {
  const n = ready([chat('a'), chat('b')]);
  const list = [chat('a', { unread: 1, lastId: 'a-m1', lastTime: T0, lastText: 'Kommst du?' }), chat('b')];
  const r = n.update(list);
  assert.deepEqual(ids(r), ['a']);
  assert.equal(r.notify[0].key, messageKey(list[0]));
  assert.equal(r.notify[0].unread, 1);
  assert.equal(r.badge, 1);
  assert.deepEqual(ids(n.update(list)), []);
  assert.deepEqual(ids(n.update(structuredClone(list))), []);
});

test('Doppeltes Ereignis: Zahl steigt, aber dieselbe letzte Nachricht – keine zweite Benachrichtigung', () => {
  const n = ready([chat('a')]);
  assert.deepEqual(ids(n.update([chat('a', { unread: 1, lastId: 'a-m1', lastTime: T0 })])), ['a']);
  assert.deepEqual(ids(n.update([chat('a', { unread: 2, lastId: 'a-m1', lastTime: T0 })])), []);
  // Die nächste echte Nachricht wieder.
  const r = n.update([chat('a', { unread: 3, lastId: 'a-m2', lastTime: T0 + 1000 })]);
  assert.deepEqual(ids(r), ['a']);
  assert.equal(r.notify[0].unread, 3);
});

test('Stummer Chat: keine Benachrichtigung, nicht im Zähler', () => {
  const n = ready([chat('a', { muted: true }), chat('b')]);
  const r = n.update([chat('a', { muted: true, unread: 5, lastId: 'a-m1', lastTime: T0 }), chat('b', { unread: 1, lastId: 'b-m1', lastTime: T0 })]);
  assert.deepEqual(ids(r), ['b']);
  assert.equal(r.badge, 1);
});

test('Eigene letzte Nachricht: keine Benachrichtigung', () => {
  const n = ready([chat('a')]);
  assert.deepEqual(ids(n.update([chat('a', { unread: 1, lastOutgoing: true, lastId: 'a-m1', lastTime: T0 })])), []);
});

test('Am Handy gelesen: Benachrichtigung schließen, Zähler 0 – eine verspätete Liste meldet sie nicht noch einmal', () => {
  const n = ready([chat('a'), chat('b')]);
  n.update([chat('a', { unread: 2, lastId: 'a-m2', lastTime: T0 }), chat('b', { unread: 1, lastId: 'b-m1', lastTime: T0 })]);
  const read = n.update([chat('a', { unread: 0, lastId: 'a-m2', lastTime: T0 }), chat('b', { unread: 1, lastId: 'b-m1', lastTime: T0 })]);
  assert.deepEqual(read.close, ['a']);
  assert.deepEqual(ids(read), []);
  assert.equal(read.badge, 1);
  // Noch einmal gelesen: nichts mehr zu schließen.
  assert.deepEqual(n.update([chat('a', { lastId: 'a-m2', lastTime: T0 }), chat('b', { lastId: 'b-m1', lastTime: T0 })]).close, ['b']);
  // Verspätete Liste mit dem alten Stand.
  const late = n.update([chat('a', { unread: 2, lastId: 'a-m2', lastTime: T0 }), chat('b', { lastId: 'b-m1', lastTime: T0 })]);
  assert.deepEqual(ids(late), []);
});

test('Zahl sinkt (dazwischen gelesen) und eine neue Nachricht kam: alte schließen, neue melden', () => {
  const n = ready([chat('a')]);
  n.update([chat('a', { unread: 3, lastId: 'a-m3', lastTime: T0 })]);
  const r = n.update([chat('a', { unread: 1, lastId: 'a-m4', lastTime: T0 + 2000 })]);
  assert.deepEqual(r.close, ['a']);
  assert.deepEqual(ids(r), ['a']);
});

test('Stumm geschaltet: stehende Benachrichtigung schließen', () => {
  const n = ready([chat('a')]);
  n.update([chat('a', { unread: 1, lastId: 'a-m1', lastTime: T0 })]);
  const r = n.update([chat('a', { unread: 1, lastId: 'a-m1', lastTime: T0, muted: true })]);
  assert.deepEqual(r.close, ['a']);
  assert.equal(r.badge, 0);
});

test('Chat aus der Liste verschwunden: Benachrichtigung schließen', () => {
  const n = ready([chat('a'), chat('b')]);
  n.update([chat('a', { unread: 1, lastId: 'a-m1', lastTime: T0 }), chat('b')]);
  assert.deepEqual(n.update([chat('b')]).close, ['a']);
});

test('Neuer Chat (erste Nachricht eines Unbekannten) wird gemeldet', () => {
  const n = ready([chat('a')]);
  assert.deepEqual(ids(n.update([chat('a'), chat('neu', { unread: 1, lastId: 'neu-m1', lastTime: T0 })])), ['neu']);
});

test('Rückstau nach dem Verbinden: Ältere ungelesene Nachrichten nicht, frische schon, schon gemeldete nie', () => {
  const n = ready([chat('a'), chat('b'), chat('c')]);
  // Vor dem Trennen gemeldet.
  assert.deepEqual(ids(n.update([chat('a'), chat('b'), chat('c', { unread: 1, lastId: 'c-m1', lastTime: T0 - 5 * MIN })])), ['c']);
  // Getrennt; inzwischen kam bei a eine Nachricht vor 10 Minuten, bei b eine vor 20 s; c unverändert.
  const at = T0;
  n.connected(at);
  const r = n.update([chat('a', { unread: 1, lastId: 'a-m1', lastTime: at - 10 * MIN }), chat('b', { unread: 1, lastId: 'b-m1', lastTime: at - 20_000 }), chat('c', { unread: 1, lastId: 'c-m1', lastTime: T0 - 5 * MIN })]);
  assert.deepEqual(ids(r), ['b']);
  // Die alte Nachricht in a kommt auch später nicht als „neu“.
  const later = n.update([chat('a', { unread: 1, lastId: 'a-m1', lastTime: at - 10 * MIN }), chat('b', { unread: 1, lastId: 'b-m1', lastTime: at - 20_000 }), chat('c', { unread: 1, lastId: 'c-m1', lastTime: T0 - 5 * MIN })]);
  assert.deepEqual(ids(later), []);
  // Danach wieder live: Die nächste Nachricht in a wird gemeldet.
  assert.deepEqual(ids(n.update([chat('a', { unread: 2, lastId: 'a-m2', lastTime: at + 5000 }), chat('b', { unread: 1, lastId: 'b-m1', lastTime: at - 20_000 }), chat('c', { unread: 1, lastId: 'c-m1', lastTime: T0 - 5 * MIN })])), ['a']);
});

test('Rückstau: Grenze BACKLOG_MS vor dem Verbinden', () => {
  const n = ready([chat('a'), chat('b')]);
  n.connected(T0);
  const r = n.update([chat('a', { unread: 1, lastId: 'a-m1', lastTime: T0 - BACKLOG_MS }), chat('b', { unread: 1, lastId: 'b-m1', lastTime: T0 - BACKLOG_MS - 1 })]);
  assert.deepEqual(ids(r), ['a']);
});

test('Rückstau: am Handy gelesen, während getrennt – schließen statt melden', () => {
  const n = ready([chat('a')]);
  n.update([chat('a', { unread: 1, lastId: 'a-m1', lastTime: T0 - 2 * MIN })]);
  n.connected(T0);
  const r = n.update([chat('a', { unread: 0, lastId: 'a-m1', lastTime: T0 - 2 * MIN })]);
  assert.deepEqual(r.close, ['a']);
  assert.deepEqual(ids(r), []);
  assert.equal(r.badge, 0);
});

test('Dieselbe Verbindung zweimal gemeldet (Ereignis und Zustand): kein zweiter Rückstau', () => {
  const n = ready([chat('a')]);
  n.connected(T0);
  n.update([chat('a')]);
  n.connected(T0);
  assert.equal(n.backlog, false);
});

test('Chat offen und Fenster vorn: keine Benachrichtigung – auch nicht, wenn das Fenster danach den Fokus verliert', () => {
  const n = ready([chat('a')]);
  const list = [chat('a', { unread: 1, lastId: 'a-m1', lastTime: T0 })];
  assert.deepEqual(ids(n.update(list, { visible: 'a' })), []);
  assert.deepEqual(ids(n.update(list, { visible: null })), []);
  // Ein anderer Chat ist offen: melden.
  assert.deepEqual(ids(n.update([chat('a', { unread: 2, lastId: 'a-m2', lastTime: T0 + 1 })], { visible: 'b' })), ['a']);
});

test('Verspätete Liste (ältere letzte Nachricht als bekannt): nichts melden', () => {
  const n = ready([chat('a', { lastId: 'a-m5', lastTime: T0 })]);
  assert.deepEqual(ids(n.update([chat('a', { unread: 1, lastId: 'a-m4', lastTime: T0 - 1000 })])), []);
});

test('Ältere Handys ohne lastId: Zeit und Zahl als Kennung – ein Hin und Her meldet nichts doppelt', () => {
  const old = (fields) => {
    const c = chat('a', fields);
    delete c.lastId;
    return c;
  };
  const n = ready([old({})]);
  assert.deepEqual(ids(n.update([old({ unread: 1, lastTime: T0 })])), ['a']);
  assert.deepEqual(n.update([old({ unread: 0, lastTime: T0 })]).close, ['a']);
  assert.deepEqual(ids(n.update([old({ unread: 1, lastTime: T0 })])), []);
  // Zwei Nachrichten mit derselben Zeit: die zweite ändert die Zahl.
  assert.deepEqual(ids(n.update([old({ unread: 2, lastTime: T0 })])), ['a']);
  assert.equal(messageKey(old({ lastTime: 0 })), null);
});

test('Hier geöffnet: stehende Benachrichtigung schließen, dieselbe Nachricht nicht wieder melden', () => {
  const n = ready([chat('a')]);
  n.update([chat('a', { unread: 1, lastId: 'a-m1', lastTime: T0 })]);
  assert.equal(n.opened('a'), true);
  assert.equal(n.opened('a'), false);
  assert.deepEqual(n.update([chat('a', { unread: 0, lastId: 'a-m1', lastTime: T0 })]).close, []);
});

test('Abgemeldet: reset liefert die stehenden und vergisst alles', () => {
  const n = ready([chat('a'), chat('b')]);
  n.update([chat('a', { unread: 1, lastId: 'a-m1', lastTime: T0 }), chat('b', { unread: 1, lastId: 'b-m1', lastTime: T0 })]);
  assert.deepEqual(n.reset().sort(), ['a', 'b']);
  assert.equal(n.known, null);
  assert.equal(n.seen.size, 0);
});

test('Merker begrenzt: die ältesten Nachrichten fallen heraus', () => {
  const n = new ChatNotifier({ max: 3 });
  for (const k of ['k1', 'k2', 'k3', 'k4']) n.remember(k);
  assert.deepEqual([...n.seen], ['k2', 'k3', 'k4']);
  n.remember('k2');
  assert.deepEqual([...n.seen], ['k3', 'k4', 'k2']);
});

test('Zähler: ungelesene Nachrichten ohne stumme Chats, unsinnige Werte zählen nicht', () => {
  assert.equal(unreadTotal([chat('a', { unread: 2 }), chat('b', { unread: 3, muted: true }), chat('c', { unread: -1 }), chat('d', { unread: 'x' }), null]), 2);
  assert.equal(unreadTotal(null), 0);
});

test('Stumm, aber erwähnt (Stufe 21): meldet sich bei der neuen Erwähnung – nicht bei jeder weiteren Nachricht', () => {
  const n = ready([chat('g', { muted: true })]);
  // Gewöhnliche Nachricht im stummen Chat: nichts.
  assert.deepEqual(ids(n.update([chat('g', { muted: true, unread: 1, lastId: 'g-m1', lastTime: T0 })])), []);
  // Jetzt erwähnt mich jemand (persönlich oder „@alle“): Benachrichtigung.
  const r = n.update([chat('g', { muted: true, unread: 2, lastId: 'g-m2', lastTime: T0 + 1000, mention: true })]);
  assert.deepEqual(ids(r), ['g']);
  assert.equal(r.badge, 0, 'stumme Chats zählen am Symbol weiter nicht');
  // Weitere Nachrichten, solange die Erwähnung ungelesen ist: still – die Benachrichtigung bleibt aber stehen.
  const more = n.update([chat('g', { muted: true, unread: 3, lastId: 'g-m3', lastTime: T0 + 2000, mention: true })]);
  assert.deepEqual(ids(more), []);
  assert.deepEqual(more.close, []);
  // Gelesen: weg.
  assert.deepEqual(n.update([chat('g', { muted: true, unread: 0, lastId: 'g-m3', lastTime: T0 + 2000, mention: false })]).close, ['g']);
});

test('Dauerhaft Gemerktes gehört zum gekoppelten Handy: anderes Handy bzw. abgemeldet räumt auf, dasselbe nie', () => {
  const { accountChanged } = require('../src/renderer/notifyrules');
  assert.equal(accountChanged('keyA', 'keyA'), false, 'dasselbe Handy (neu verbunden, neu gestartet)');
  assert.equal(accountChanged('keyA', 'keyB'), true, 'anderes Handy gekoppelt');
  assert.equal(accountChanged('keyA', 'none'), true, 'abgemeldet');
  assert.equal(accountChanged('none', 'keyA'), true, 'nach dem Abmelden gekoppelt');
  assert.equal(accountChanged('none', 'none'), false);
  assert.equal(accountChanged(null, 'keyA'), false, 'noch nie gemerkt: gehört zum jetzigen');
  assert.equal(accountChanged('', 'keyA'), false);
});
