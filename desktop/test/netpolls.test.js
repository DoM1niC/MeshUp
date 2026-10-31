'use strict';

// Umfrageergebnisse über die Bridge am Computer, Stufe 43 (netpolls.js, DesktopNetPolls.kt am Handy): Regeln für die Blase,
// Nachfragen höchstens alle 30 s je Umfrage, Funktionsstufe (phonecompat.js) und die Texte auf Deutsch und Englisch.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const N = require('../src/renderer/netpolls');
const C = require('../src/renderer/phonecompat');

const read = (rel) => fs.readFileSync(path.join(__dirname, '..', 'src', rel), 'utf8');

// So schickt das Handy eine Telegram-Umfrage (DesktopNetPolls.bubble): Zahlen schon in den bekannten Feldern, recent leer.
const poll = {
  multiple: false,
  voters: 5,
  endsAt: null,
  closedAt: null,
  canClose: false,
  netResults: true,
  results: { closed: true, totalVoters: 5, answers: [{ index: 0, voters: 3, chosen: false }, { index: 1, voters: 2, chosen: true }] },
  options: [{ text: 'Pizza', count: 3, mine: false, recent: [] }, { text: 'Pasta', count: 2, mine: true, recent: [] }],
};

test('Stufe 43: Ergebnisse über die Bridge erst ab dieser Stufe des Handys – nur „pollResults“ ist neu', () => {
  assert.ok(C.API_LEVEL >= 43);
  assert.equal(C.FEATURE_LEVEL.netPollResults, 43);
  assert.equal(C.requiredLevel('pollResults'), 43);
  assert.equal(N.REQUEST, 'pollResults');
  assert.ok(!C.supports(41, 'netPollResults'), 'ältere Handys kennen die Anfrage nicht');
  assert.ok(C.supports(43, 'netPollResults'));
});

test('Blase: Netz-Umfrage, beendet laut Netz, Zahl aller Wählenden', () => {
  assert.equal(N.isNet(poll), true);
  assert.equal(N.closed(poll), true);
  assert.equal(N.total(poll), 5);
  // Noch ohne Ergebnis: Kennzeichen da, Zahl wie bisher aus voters.
  const waiting = { ...poll, results: undefined, voters: 0 };
  assert.equal(N.isNet(waiting), true);
  assert.equal(N.closed(waiting), false);
  assert.equal(N.total(waiting), 0);
  // MeshUp-Umfrage bzw. älteres Handy: nichts davon.
  assert.equal(N.isNet({ multiple: true, voters: 2, options: [] }), false);
  assert.equal(N.closed(null), false);
  assert.equal(N.total({ voters: -3 }), 0);
});

test('Abstimmungsdetails: count (Stufe 43) bzw. die Zahl der Wählenden', () => {
  assert.equal(N.optionCount({ text: 'Pizza', count: 3, voters: [] }), 3);
  assert.equal(N.optionCount({ text: 'Pizza', voters: [{ key: 'a' }, { key: 'b' }] }), 2);
  assert.equal(N.optionCount({ text: 'Pizza' }), 0);
});

test('Nachfragen beim Anzeigen: höchstens alle 30 s je Umfrage, mit force sofort', () => {
  let now = 1000;
  const sent = [];
  const ask = N.createAsker((id, force) => sent.push([id, force]), () => now);
  assert.equal(ask('p1'), true);
  assert.equal(ask('p1'), false, 'gleich noch einmal gezeichnet: nicht wieder gefragt');
  assert.equal(ask('p2'), true);
  now += N.REFRESH_MS - 1;
  assert.equal(ask('p1'), false);
  assert.equal(ask('p1', true), true);
  now += N.REFRESH_MS;
  assert.equal(ask('p1'), true);
  now = 0; // Uhr zurückgestellt: nicht ewig warten
  assert.equal(ask('p2'), true);
  assert.equal(ask(''), false);
  assert.deepEqual(sent, [['p1', false], ['p2', false], ['p1', true], ['p1', false], ['p2', false]]);
});

test('Oberfläche: netpolls.js vor actions.js, Texte auf Deutsch und Englisch, pollEl nutzt die Regeln', () => {
  const html = read('renderer/index.html');
  const pos = (f) => html.indexOf(`<script src="${f}"></script>`);
  assert.ok(pos('netpolls.js') > 0 && pos('netpolls.js') < pos('actions.js'));
  const i18n = read('renderer/i18n.js');
  for (const key of ['netpoll_anonymous_votes', 'netpoll_anonymous_note']) assert.equal(i18n.split(`\n    ${key}: `).length, 3, `${key} in en und de`);
  const actions = read('renderer/actions.js');
  assert.match(actions, /MeshNetPolls\.isNet\(p\)/);
  assert.match(actions, /canUse\('netPollResults'\)/);
  assert.match(actions, /MeshNetPolls\.optionCount\(o\)/);
});
