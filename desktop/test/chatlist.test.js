'use strict';

// Stufe 44 (chatlist.js, ChatsTab.kt): Chatliste wie in der App – Archiv („Archiviert“ oben, die Suche findet archivierte
// trotzdem, sie zählen nicht zu den Ungelesenen), Filter-Chips mit Zahlen und je Netz ein Chip, „Archivieren“ im Menü.
const test = require('node:test');
const assert = require('node:assert/strict');
const L = require('../src/renderer/chatlist');
const C = require('../src/renderer/phonecompat');
const M = require('../src/renderer/chatmenu');

const chat = (id, fields = {}) => ({ id, title: id, unread: 0, muted: false, archived: false, group: false, favorite: false, network: null, ...fields });
const ids = (list) => list.map((c) => c.id);
const byTitle = (c, q) => c.title.toLowerCase().includes(q);

const CHATS = [
  chat('lena', { unread: 2 }),
  chat('jonas'),
  chat('wandern', { group: true, unread: 1, muted: true }),
  chat('tom', { network: 'whatsapp', netLabel: 'WhatsApp', unread: 3 }),
  chat('club', { network: 'whatsapp', netLabel: 'WhatsApp', group: true, archived: true, unread: 4 }),
  chat('eva', { network: 'telegram', netLabel: 'Telegram' }),
  chat('paul', { archived: true }),
  chat('mia', { archived: true, favorite: true }),
];

test('Stufe 44: archived an „chats“ und „chatSet“ – ältere Handys können nicht archivieren', () => {
  assert.ok(C.API_LEVEL >= 44);
  assert.equal(C.FEATURE_LEVEL.archive, 44);
  assert.ok(!C.supports(43, 'archive'));
  assert.ok(C.supports(44, 'archive'));
  // Keine neue Anfrage: „chatSet“ gibt es seit Stufe 2.
  assert.equal(C.requiredLevel('chatSet'), 2);
});

test('Archivierte stehen nicht in der Liste, sondern im Archiv; die Suche findet sie trotzdem', () => {
  assert.deepEqual(ids(L.visible(CHATS)), ['lena', 'jonas', 'wandern', 'tom', 'eva']);
  assert.deepEqual(ids(L.visible(CHATS, { archive: true })), ['club', 'paul', 'mia']);
  assert.deepEqual(ids(L.visible(CHATS, { query: 'pa', matches: byTitle })), ['paul']);
  assert.deepEqual(ids(L.visible(CHATS, { query: '  ', matches: byTitle })), ['lena', 'jonas', 'wandern', 'tom', 'eva'], 'nur Leerzeichen = keine Suche');
  // Filter gelten auch beim Suchen (Favoriten: auch archivierte).
  assert.deepEqual(ids(L.visible(CHATS, { query: 'i', filter: 'favorites', matches: byTitle })), ['mia']);
  // Ohne archived (ältere Handys) ist nichts archiviert.
  assert.deepEqual(ids(L.visible([chat('a', { archived: undefined })])), ['a']);
});

test('Filter: Ungelesen, Favoriten, Gruppen und ein Netz-Chip statt des Filters', () => {
  assert.deepEqual(ids(L.visible(CHATS, { filter: 'unread' })), ['lena', 'wandern', 'tom']);
  assert.deepEqual(ids(L.visible(CHATS, { filter: 'favorites' })), []);
  assert.deepEqual(ids(L.visible(CHATS, { filter: 'groups' })), ['wandern']);
  assert.deepEqual(ids(L.visible(CHATS, { filter: 'unread', net: 'whatsapp' })), ['tom'], 'Netz-Chip gilt statt des Filters, ohne archivierte');
  assert.deepEqual(ids(L.visible(CHATS, { net: 'telegram' })), ['eva']);
});

test('„Archiviert“: Zahl der Chats darin, ungelesene in der Akzentfarbe', () => {
  assert.deepEqual(L.archiveSummary(CHATS), { total: 3, unread: 1 });
  assert.deepEqual(L.archiveCount(L.archiveSummary(CHATS)), { count: 1, unread: true });
  assert.deepEqual(L.archiveCount({ total: 3, unread: 0 }), { count: 3, unread: false });
  assert.equal(L.archiveSummary(CHATS.filter((c) => !c.archived)), null, 'ohne Archivierte kein Eintrag');
  assert.equal(L.archiveCount(null), null);
});

test('Zahlen: „Ungelesen“ und die Leiste links ohne archivierte, die Leiste auch ohne stumme', () => {
  assert.equal(L.unreadCount(CHATS), 3);
  assert.equal(L.railUnread(CHATS), 2);
});

test('Netz-Chips: je Netz mit Chats, mit seiner Ungelesen-Zahl (ohne archivierte); gemerkter Chip nur, solange es Chats gibt', () => {
  assert.deepEqual(L.networks(CHATS), [
    { network: 'whatsapp', label: 'WhatsApp', unread: 1 },
    { network: 'telegram', label: 'Telegram', unread: 0 },
  ]);
  assert.deepEqual(L.networks([chat('x', { network: 'signal' })]), [{ network: 'signal', label: 'signal', unread: 0 }], 'ohne netLabel die ID');
  assert.equal(L.activeNet(CHATS, 'telegram'), 'telegram');
  assert.equal(L.activeNet(CHATS, 'signal'), null);
  assert.equal(L.activeNet(CHATS, null), null);
  assert.deepEqual(L.FILTERS, ['all', 'unread', 'favorites', 'groups']);
});

test('Menü zum Chat: „Archivieren“ bzw. „Aus dem Archiv holen“ nur, wenn das Handy archivieren kann', () => {
  const entries = (c, opts) => M.entries(c, opts).map((e) => e.id);
  assert.ok(!entries(chat('a')).includes('archiveChat'), 'ältere Handys: kein Eintrag');
  assert.deepEqual(entries(chat('a', { peerKey: 'k' }), { archive: true }).slice(0, 2), ['info', 'archiveChat']);
  assert.deepEqual(entries(chat('a', { archived: true }), { archive: true }).slice(0, 2), ['info', 'unarchiveChat']);
  const archive = M.entries(chat('a'), { archive: true }).find((e) => e.id === 'archiveChat');
  assert.deepEqual([archive.label, archive.icon, archive.feature], ['cm_archive', 'archive', 'archive']);
  // Netz-Chats: in MeshUp archivieren und – wie bisher – im Netz (zwei Einträge).
  const net = entries(chat('n', { network: 'whatsapp', netLabel: 'WhatsApp' }), { archive: true });
  assert.deepEqual(net.slice(0, 3), ['info', 'archiveChat', 'archive']);
  // Auch Broadcast-Listen lassen sich archivieren (wie in der App).
  assert.ok(entries(chat('b', { broadcast: true }), { archive: true }).includes('archiveChat'));
});
