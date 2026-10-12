'use strict';

// Stufe 38: Weiterleiten am Computer wie in der App mit „Zuletzt kontaktiert“ (forwardpick.js, forwardDialog in actions.js);
// „Neuer Chat“ fragt weiter ohne layout.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const C = require('../src/renderer/phonecompat');
const F = require('../src/renderer/forwardpick');

const SRC = path.join(__dirname, '../src/renderer');
const read = (f) => fs.readFileSync(path.join(SRC, f), 'utf8');

const tg = (id, title) => ({ id, title, subtitle: null, avatarId: null, group: false, broadcast: false, netLabel: null, favorite: false, newChat: false });

/** Antwort des Handys mit layout: 'contacted' – ohne Suche nur die Chats und searchHint. */
const NO_QUERY = {
  sections: [
    { section: 'contacted', network: null, targets: [tg('w', 'Willi'), tg('a', 'Anna')] },
    { section: 'chats', network: null, targets: [tg('b', 'Ben')] },
  ],
  loading: null,
  searchHint: true,
};

/** Mit Suche: auch Kontakte ohne Chat, als searchOnly markiert. */
const WITH_QUERY = {
  sections: [
    { section: 'contacts', network: null, searchOnly: true, targets: [{ ...tg('d', 'Dora'), newChat: true }] },
    { section: 'network', network: 'WhatsApp', searchOnly: true, targets: [{ ...tg('x:1', 'Wanda'), newChat: true }] },
  ],
  loading: 'Signal',
  searchHint: true,
};

test('Stufe 38: nur ein Feld an „forwardTargets“ – Funktion forwardContacted', () => {
  assert.ok(C.API_LEVEL >= 38);
  assert.equal(C.FEATURE_LEVEL.forwardContacted, 38);
  assert.ok(!C.supports(37, 'forwardContacted'), 'älteres Handy: Abschnitte wie in Stufe 15');
  assert.ok(C.supports(38, 'forwardContacted'));
  // Keine neue Anfrage: „forwardTargets“ bleibt Stufe 15 (auch für „Neuer Chat“).
  assert.equal(C.requiredLevel('forwardTargets'), 15);
});

test('Anfrage: layout nur mit contacted und ohne eigene Auswahl (for)', () => {
  assert.equal(F.LAYOUT, 'contacted');
  assert.deepEqual(F.request('anna'), { query: 'anna' });
  assert.deepEqual(F.request('', { contacted: true }), { query: '', layout: 'contacted' });
  // Status teilen (Stufe 23): eigene Auswahl ohne „Zuletzt kontaktiert“.
  assert.deepEqual(F.request('x', { targetsFor: 'storyShare', contacted: true }), { query: 'x', for: 'storyShare' });
  assert.deepEqual(F.request('x', { targetsFor: 'storyShare' }), { query: 'x', for: 'storyShare' });
  assert.deepEqual(F.request(undefined, { contacted: false }), { query: '' });
});

test('Ohne Suche: Zuletzt kontaktiert, Weitere Chats und der Hinweis – Kontakte ohne Chat erst beim Suchen', () => {
  const v = F.view(NO_QUERY, '', true);
  assert.deepEqual(v.sections.map((s) => s.section), ['contacted', 'chats']);
  assert.equal(v.hint, true);
  assert.equal(v.loading, null);
  // Kommt noch eine Antwort mit Kontakten (etwa nach dem Löschen der Suche), bleiben sie ohne Suche verborgen – mit Hinweis.
  const stale = F.view(WITH_QUERY, '  ', true);
  assert.deepEqual(stale.sections, []);
  assert.equal(stale.hint, true);
  assert.equal(stale.loading, null, '„Kontakte werden geladen …“ nur beim Suchen, wie in der App');
  // Keine Kontakte ohne Chat: kein Hinweis.
  assert.equal(F.view({ ...NO_QUERY, searchHint: false }, '', true).hint, false);
});

test('Mit Suche: Kontakte ohne Chat und „Kontakte werden geladen …“, kein Hinweis', () => {
  const v = F.view(WITH_QUERY, 'wa', true);
  assert.deepEqual(v.sections.map((s) => s.section), ['contacts', 'network']);
  assert.equal(v.hint, false);
  assert.equal(v.loading, 'Signal');
});

test('Ältere Handys bzw. ohne contacted: alle Abschnitte wie in Stufe 15, kein Hinweis', () => {
  const old = {
    sections: [
      { section: 'recent', network: null, targets: [tg('a', 'Anna')] },
      { section: 'contacts', network: null, targets: [tg('d', 'Dora')] },
      { section: 'network', network: 'WhatsApp', targets: [tg('x:1', 'Wanda')] },
      { section: 'network', network: 'Leer', targets: [] },
    ],
    loading: 'WhatsApp',
  };
  const v = F.view(old, '', false);
  assert.deepEqual(v.sections.map((s) => s.network ?? s.section), ['recent', 'contacts', 'WhatsApp']);
  assert.equal(v.hint, false);
  assert.equal(v.loading, 'WhatsApp');
  // Ein Handy, das layout überliest (Stufe unbekannt): seine Abschnitte stehen trotzdem da.
  const ignored = F.view(old, '', true);
  assert.deepEqual(ignored.sections.map((s) => s.network ?? s.section), ['recent', 'contacts', 'WhatsApp']);
  assert.equal(ignored.hint, false);
  assert.deepEqual(F.view(null, '', true), { sections: [], hint: false, loading: null });
});

test('Weiterleiten fragt mit layout ab Stufe 38, „Neuer Chat“ weiter ohne', () => {
  const actions = read('actions.js');
  assert.match(actions, /const contacted = !opts\.targetsFor && canUse\('forwardContacted'\);/);
  assert.match(actions, /api\.rpc\('forwardTargets', MeshForwardPick\.request\(query, \{ targetsFor: opts\.targetsFor, contacted \}\)\)/);
  assert.match(actions, /const shown = MeshForwardPick\.view\(picked, query, contacted\);/);
  assert.match(actions, /h\('p', \{ class: 'pick-search-hint' \}, t\('forward_search_hint'\)\)/);
  // Status weiterleiten (als Foto bzw. Video) nimmt dieselbe Auswahl, Status teilen seine eigene (for: storyShare).
  assert.match(actions, /targetsFor: share \? 'storyShare' : null,/);
  // „Neuer Chat“: die Netz-Abschnitte von Stufe 15 mit allen Kontakten im Netz – ohne layout.
  const panels = read('panels.js');
  assert.match(panels, /api\.rpc\('forwardTargets', \{ query: \(S\.contactQuery \|\| ''\)\.trim\(\) \}\)/);
  assert.ok(!/MeshForwardPick/.test(panels));
  // Geladen vor actions.js (auch im Web-Build, der index.html folgt).
  const html = read('index.html');
  assert.ok(html.indexOf('<script src="forwardpick.js"></script>') > 0);
  assert.ok(html.indexOf('<script src="forwardpick.js"></script>') < html.indexOf('<script src="actions.js"></script>'));
});

test('Abschnitte und Hinweis auf Englisch und Deutsch', () => {
  const i18n = read('i18n.js');
  for (const key of ['forward_contacted', 'forward_chats', 'forward_search_hint']) {
    assert.equal(i18n.split(`    ${key}:`).length - 1, 2, `${key} auf Englisch und Deutsch`);
  }
  assert.match(i18n, /forward_contacted: 'Zuletzt kontaktiert'/);
  assert.match(i18n, /forward_chats: 'Weitere Chats'/);
  assert.match(i18n, /forward_search_hint: 'Kontakte ohne Chat – in MeshUp und in deinen Netzen – findest du über die Suche\.'/);
  assert.match(i18n, /forward_contacted: 'Recently contacted'/);
  assert.match(i18n, /forward_chats: 'More chats'/);
});
