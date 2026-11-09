'use strict';

// Stufe 44 (chatlist.js, ChatsTab.kt): Chatliste wie in der App – Archiv („Archiviert“ oben, die Suche findet archivierte
// trotzdem, sie zählen nicht zu den Ungelesenen), Filter-Chips mit Zahlen und je Netz ein Chip, „Archivieren“ im Menü.
const test = require('node:test');
const assert = require('node:assert/strict');
const L = require('../src/renderer/chatlist');
const C = require('../src/renderer/phonecompat');
const M = require('../src/renderer/chatmenu');
const LS = require('../src/renderer/chatlists');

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

// ------------------------------------------------------------ Stufe 45: eigene Listen (chatlists.js, ChatListsUi.kt)

const FAMILY = '0b8a9c1e-1111-4222-8333-944445555666';
const WORK = '1b8a9c1e-1111-4222-8333-944445555666';
const LISTS = [
  { id: FAMILY, name: 'Familie', emoji: '👪', color: 'pink', chats: ['lena', 'wandern'] },
  { id: WORK, name: 'Arbeit', emoji: null, color: 'indigo', chats: [] },
];
const WITH_LISTS = CHATS.map((c) => (c.id === 'lena' || c.id === 'wandern' || c.id === 'paul' ? { ...c, lists: [FAMILY] } : c));

test('Stufe 45: Listen vom Handy – ältere Handys haben keine', () => {
  assert.ok(C.API_LEVEL >= 45);
  assert.equal(C.FEATURE_LEVEL.chatLists, 45);
  assert.ok(!C.supports(44, 'chatLists'));
  assert.ok(C.supports(45, 'chatLists'));
  for (const r of ['chatLists', 'chatListSet', 'chatListDelete', 'chatListAdd']) assert.equal(C.requiredLevel(r), 45, r);
});

test('Listen-Filter „list:<ID>“: die Chats der Liste, ohne archivierte; gemerkt wie die übrigen', () => {
  assert.equal(L.listOf(`list:${FAMILY}`), FAMILY);
  assert.equal(L.listOf('all'), null);
  assert.equal(L.listOf('list:'), null);
  assert.ok(L.isFilter(`list:${FAMILY}`) && L.isFilter('groups') && !L.isFilter('irgendwas') && !L.isFilter(null));
  assert.deepEqual(ids(L.visible(WITH_LISTS, { filter: `list:${FAMILY}` })), ['lena', 'wandern'], 'paul ist archiviert');
  assert.deepEqual(ids(L.visible(WITH_LISTS, { filter: `list:${WORK}` })), []);
  // Die Suche findet auch archivierte der Liste.
  assert.deepEqual(ids(L.visible(WITH_LISTS, { filter: `list:${FAMILY}`, query: 'pa', matches: byTitle })), ['paul']);
  // Ein Netz-Chip gilt statt der Liste.
  assert.deepEqual(ids(L.visible(WITH_LISTS, { filter: `list:${FAMILY}`, net: 'telegram' })), ['eva']);
});

test('Gelöschte Liste: der Filter fällt auf „Alle“ zurück; solange die Listen fehlen, bleibt er', () => {
  assert.equal(L.activeFilter(`list:${FAMILY}`, LISTS), `list:${FAMILY}`);
  assert.equal(L.activeFilter(`list:${FAMILY}`, LISTS.slice(1)), 'all');
  assert.equal(L.activeFilter(`list:${FAMILY}`, []), 'all', 'ältere Handys: keine Listen');
  assert.equal(L.activeFilter(`list:${FAMILY}`, null), `list:${FAMILY}`, 'noch nicht geladen');
  assert.equal(L.activeFilter('unread', LISTS), 'unread');
  assert.equal(L.activeFilter('kaputt', LISTS), 'all');
});

test('Chips und Seite: Farben wie in der App, Emoji davor, Vorschläge ohne vorhandene Listen', () => {
  assert.equal(LS.COLOR_NAMES.length, 10);
  assert.equal(LS.colorOf('pink'), '#d9508e');
  assert.equal(LS.colorOf('ultraviolett'), LS.colorOf(LS.DEFAULT_COLOR));
  assert.equal(LS.label(LISTS[0]), '👪 Familie');
  assert.equal(LS.label(LISTS[1]), 'Arbeit');
  assert.equal(LS.cleanName('  Später\nlesen  '), 'Später lesen');
  assert.equal(LS.cleanName('x'.repeat(80)).length, LS.MAX_NAME);
  const sugg = LS.suggestions(LISTS, (k) => ({ family: 'Familie', work: 'Arbeit' })[k] || k);
  assert.ok(!sugg.some((s) => s.name === 'Familie' || s.name === 'Arbeit'), 'vorhandene Listen fallen weg');
  assert.equal(sugg.length, LS.SUGGESTIONS.length - 2);
  assert.equal(LS.nextColor(LISTS), LS.COLOR_NAMES[2]);
  // Keine WhatsApp-Business-Begriffe.
  assert.ok(!LS.SUGGESTIONS.some(([k]) => /customer|order|lead|paid|kund|bestell/i.test(k)));
});

test('Entwurf und Anfrage „chatListSet“: Name nicht leer, nur Chats, die der Computer kennt', () => {
  const fresh = LS.draftOf(null, ['lena', 'lena', 'tom'], LISTS);
  assert.equal(fresh.id, null);
  assert.deepEqual(fresh.chats, ['lena', 'tom']);
  assert.ok(!LS.canSave(fresh), 'ohne Namen aus');
  fresh.name = '   ';
  assert.ok(!LS.canSave(fresh));
  fresh.name = ' Freunde ';
  assert.ok(LS.canSave(fresh));
  assert.deepEqual(LS.request(fresh, new Set(['lena'])), { name: 'Freunde', emoji: null, color: LS.COLOR_NAMES[2], chats: ['lena'] });
  const edit = LS.draftOf(LISTS[0]);
  assert.deepEqual(LS.request(edit, new Set(['lena', 'wandern'])), { list: FAMILY, name: 'Familie', emoji: '👪', color: 'pink', chats: ['lena', 'wandern'] });
  assert.ok(LS.inList(WITH_LISTS[0], FAMILY) && !LS.inList(WITH_LISTS[1], FAMILY));
});

test('Menü zum Chat: „Zu Liste hinzufügen“ nach dem Favoriten, nur wenn das Handy Listen kennt', () => {
  const entries = (c, opts) => M.entries(c, opts).map((e) => e.id);
  assert.ok(!entries(chat('a', { peerKey: 'k' }), { archive: true }).includes('addToList'), 'ältere Handys: kein Eintrag');
  const list = entries(chat('a', { peerKey: 'k' }), { archive: true, lists: true });
  assert.equal(list[list.indexOf('favorite') + 1], 'addToList');
  const en = M.entries(chat('a'), { lists: true }).find((e) => e.id === 'addToList');
  assert.deepEqual([en.label, en.icon, en.feature], ['list_add_to', 'listAdd', 'chatLists']);
  // Auch Netz-Chats und Broadcast-Listen.
  assert.ok(entries(chat('n', { network: 'whatsapp' }), { lists: true }).includes('addToList'));
  assert.ok(entries(chat('b', { broadcast: true }), { lists: true }).includes('addToList'));
});

test('Stufe 53: Listen ordnen – „Nach links“ bzw. „Nach rechts“ am Chip, am Rand gesperrt', () => {
  assert.ok(C.API_LEVEL >= 53);
  assert.equal(C.FEATURE_LEVEL.chatListOrder, 53);
  assert.equal(C.requiredLevel('chatListOrder'), 53);
  assert.ok(!C.supports(52, 'chatListOrder') && C.supports(53, 'chatListOrder'));
  assert.deepEqual(LS.moved(LISTS, WORK, -1), [WORK, FAMILY]);
  assert.deepEqual(LS.moved(LISTS, FAMILY, 1), [WORK, FAMILY]);
  assert.equal(LS.moved(LISTS, FAMILY, -1), null, 'schon vorn');
  assert.equal(LS.moved(LISTS, WORK, 1), null, 'schon hinten');
  assert.equal(LS.moved(LISTS, 'gibts-nicht', 1), null);
  assert.equal(LS.moved([], FAMILY, 1), null);
});

// ------------------------------------------------------------ Stufe 54: alle Filter-Chips sortierbar (devices.ChatFilterOrder)

test('Stufe 54: „chatFilterOrder“ und „chatFilterHide“ – ältere Handys ordnen nur die Listen', () => {
  assert.ok(C.API_LEVEL >= 54);
  assert.equal(C.FEATURE_LEVEL.chatFilters, 54);
  assert.equal(C.requiredLevel('chatFilterOrder'), 54);
  assert.equal(C.requiredLevel('chatFilterHide'), 54);
  assert.ok(!C.supports(53, 'chatFilters') && C.supports(54, 'chatFilters'));
  assert.equal(L.keyOf('unread'), '@unread');
  assert.equal(L.keyOf('all'), null, '„Alle“ steht immer vorn');
  assert.equal(L.builtinOf('@groups'), 'groups');
  assert.equal(L.builtinOf('@archiv'), null);
  assert.equal(L.builtinOf(FAMILY), null);
});

test('Reihenfolge vom Handy: eingebaute und Listen gemeinsam; ohne filters wie bisher', () => {
  const keys = (entries) => entries.map((e) => e.key);
  // Ältere Handys (keine filters): eingebaute vorn, dann die Listen.
  assert.deepEqual(LS.fullOrder(LISTS, null), ['@unread', '@favorites', '@groups', FAMILY, WORK]);
  // Die Liste vor „Ungelesen“, „Gruppen“ zwischen den Listen.
  const filters = { order: [FAMILY, '@unread', '@favorites', WORK, '@groups'], hidden: [] };
  const entries = LS.chipOrder(LISTS, filters);
  assert.deepEqual(keys(entries), [FAMILY, '@unread', '@favorites', WORK, '@groups']);
  assert.equal(entries[0].list.name, 'Familie');
  assert.equal(entries[1].builtin, 'unread');
  // Unbekannte und doppelte fallen weg; was fehlt: eingebaute vorn, Listen hinten.
  assert.deepEqual(LS.fullOrder(LISTS, { order: [WORK, 'gibts-nicht', WORK, '@groups'] }), ['@unread', '@favorites', WORK, '@groups', FAMILY]);
});

test('Ausgeblendete eingebaute: kein Chip, gewählt gilt „Alle“ (gemerkt bleibt er)', () => {
  const filters = { order: ['@unread', '@favorites', '@groups', FAMILY, WORK], hidden: ['@groups', '@favorites', FAMILY, '@archiv'] };
  assert.deepEqual(LS.hiddenOf(filters), ['@favorites', '@groups'], 'nur eingebaute');
  assert.deepEqual(
    LS.chipOrder(LISTS, filters).map((e) => e.key),
    ['@unread', FAMILY, WORK],
  );
  assert.equal(L.activeFilter('groups', LISTS, LS.hiddenOf(filters)), 'all');
  assert.equal(L.activeFilter('unread', LISTS, LS.hiddenOf(filters)), 'unread');
  assert.equal(L.activeFilter(`list:${FAMILY}`, LISTS, LS.hiddenOf(filters)), `list:${FAMILY}`, 'Listen blendet man nicht aus');
  assert.equal(L.activeFilter('groups', LISTS), 'groups', 'ohne hidden wie bisher');
  assert.deepEqual(LS.hiddenOf(null), []);
});

test('„Nach links/rechts“ an jedem Chip: springt am sichtbaren Nachbarn vorbei, am Rand gesperrt', () => {
  const order = ['@unread', '@favorites', '@groups', FAMILY];
  assert.deepEqual(LS.movedKey(order, [], FAMILY, -1), ['@unread', '@favorites', FAMILY, '@groups']);
  // Die einzige Liste mit einem Schritt vor „Ungelesen“, wenn Favoriten und Gruppen ausgeblendet sind.
  assert.deepEqual(LS.movedKey(order, ['@favorites', '@groups'], FAMILY, -1), [FAMILY, '@unread', '@favorites', '@groups']);
  assert.deepEqual(LS.movedKey(order, [], '@unread', 1), ['@favorites', '@unread', '@groups', FAMILY]);
  assert.equal(LS.movedKey(order, [], '@unread', -1), null, 'vor „Alle“ geht nichts');
  assert.equal(LS.movedKey(order, [], FAMILY, 1), null, 'schon hinten');
  assert.equal(LS.movedKey(order, ['@groups'], '@groups', -1), null, 'ausgeblendet');
  assert.equal(LS.movedKey(order, [], 'gibts-nicht', 1), null);
  assert.deepEqual(LS.BUILTIN_KEYS, ['@unread', '@favorites', '@groups']);
});

// ------------------------------------------------------------ Stufe 55: Netz-Chips ordnen und ausblenden (devices.ChatFilterOrder)

const WA = '@net:whatsapp';
const TG = '@net:telegram';
const NETS = ['whatsapp', 'telegram'];

test('Stufe 55: Netz-Chips gehören zur Reihenfolge – keine neue Anfrage, ältere Handys: Netze fest hinten', () => {
  assert.ok(C.API_LEVEL >= 55);
  assert.equal(C.FEATURE_LEVEL.chatNetFilters, 55);
  assert.ok(!C.supports(54, 'chatNetFilters') && C.supports(55, 'chatNetFilters'));
  assert.equal(C.requiredLevel('chatFilterOrder'), 54, 'dieselben Anfragen wie Stufe 54');
  assert.equal(L.netKey('whatsapp'), WA);
  assert.equal(L.netOf(WA), 'whatsapp');
  assert.equal(LS.netOf(TG), 'telegram');
  for (const bad of ['@net:', '@net:WhatsApp', '@net:a b', 'net:whatsapp', '@unread', FAMILY]) {
    assert.equal(L.netOf(bad), null, bad);
    assert.equal(LS.netOf(bad), null, bad);
  }
  // Handy-Stufe 54 (ohne nets): Netz-Schlüssel in filters werden überlesen, die Netze gehören nicht dazu.
  const filters = { order: [WA, FAMILY, '@unread', '@favorites', '@groups', WORK], hidden: ['@groups', WA] };
  assert.deepEqual(LS.fullOrder(LISTS, filters), [FAMILY, '@unread', '@favorites', '@groups', WORK]);
  assert.deepEqual(LS.hiddenOf(filters), ['@groups']);
  assert.deepEqual(
    LS.chipOrder(LISTS, filters).map((e) => e.key),
    [FAMILY, '@unread', '@favorites', WORK],
  );
});

test('Reihenfolge mit Netzen vom Handy; Netze ohne Platz hinten, nur Netze mit Chats', () => {
  const filters = { order: ['@unread', WA, FAMILY, '@favorites', '@groups', WORK], hidden: [] };
  // Telegram hat (noch) keinen Platz vom Handy: hinter allem.
  assert.deepEqual(LS.fullOrder(LISTS, filters, NETS), ['@unread', WA, FAMILY, '@favorites', '@groups', WORK, TG]);
  const entries = LS.chipOrder(LISTS, filters, NETS);
  assert.deepEqual(
    entries.map((e) => e.net || e.builtin || e.list.name),
    ['unread', 'whatsapp', 'Familie', 'favorites', 'groups', 'Arbeit', 'telegram'],
  );
  // Ein Netz ohne Chats hier (Signal) hat keinen Chip, auch wenn das Handy es nennt.
  assert.deepEqual(LS.fullOrder(LISTS, { order: ['@net:signal', WA], hidden: [] }, ['whatsapp']), ['@unread', '@favorites', '@groups', WA, FAMILY, WORK]);
  // Ohne filters: eingebaute, Listen, Netze – wie bisher.
  assert.deepEqual(LS.fullOrder(LISTS, null, NETS), ['@unread', '@favorites', '@groups', FAMILY, WORK, WA, TG]);
  // Doppelte und kaputte Netze fallen weg.
  assert.deepEqual(LS.fullOrder([], null, ['whatsapp', 'whatsapp', 'Bad!']), ['@unread', '@favorites', '@groups', WA]);
});

test('„Nach links/rechts“ am Netz-Chip: ganze Reihenfolge mit Netzen', () => {
  const order = LS.fullOrder(LISTS, { order: ['@unread', '@favorites', '@groups', FAMILY, WORK, WA, TG], hidden: [] }, NETS);
  assert.deepEqual(LS.movedKey(order, [], WA, -1), ['@unread', '@favorites', '@groups', FAMILY, WA, WORK, TG]);
  assert.deepEqual(LS.movedKey(order, [], TG, -1), ['@unread', '@favorites', '@groups', FAMILY, WORK, TG, WA]);
  assert.equal(LS.movedKey(order, [], TG, 1), null, 'schon hinten – „+“ bleibt dahinter');
  // Am ausgeblendeten Gruppen-Chip vorbei; ein ausgeblendetes Netz bewegt sich nicht.
  assert.deepEqual(LS.movedKey(order, ['@groups'], FAMILY, -1), ['@unread', FAMILY, '@favorites', '@groups', WORK, WA, TG]);
  assert.equal(LS.movedKey(order, [WA], WA, -1), null);
  assert.deepEqual(LS.movedKey(order, [WA], TG, -1), ['@unread', '@favorites', '@groups', FAMILY, TG, WORK, WA]);
});

test('Ausgeblendeter Netz-Chip: kein Chip, die Chats bleiben unter „Alle“, gewählt gilt „Alle“ (gemerkt bleibt er)', () => {
  const filters = { order: ['@unread', '@favorites', '@groups', FAMILY, WORK, WA, TG], hidden: [WA, '@favorites', WA, '@net:Bad', FAMILY] };
  const hidden = LS.hiddenOf(filters, true);
  assert.deepEqual(hidden, ['@favorites', WA], 'eingebaute, dann Netze; Listen und Kaputtes nie');
  assert.deepEqual(
    LS.chipOrder(LISTS, filters, NETS).map((e) => e.key),
    ['@unread', '@groups', FAMILY, WORK, TG],
  );
  // Gewählt war WhatsApp (darunter „Ungelesen“): ausgeblendet „Alle“ – nicht der Filter darunter.
  assert.equal(L.activeNet(CHATS, 'whatsapp', hidden), null);
  assert.equal(L.activeFilter('unread', LISTS, hidden, 'whatsapp'), 'all');
  assert.equal(L.activeNet(CHATS, 'telegram', hidden), 'telegram');
  assert.equal(L.activeFilter('unread', LISTS, hidden, 'telegram'), 'unread');
  // Ohne hidden wie bisher; ohne Chats im Netz gilt der Filter darunter.
  assert.equal(L.activeNet(CHATS, 'whatsapp'), 'whatsapp');
  assert.equal(L.activeNet(CHATS, 'signal', hidden), null);
  assert.equal(L.activeFilter('unread', LISTS, hidden, 'signal'), 'unread');
  // Unter „Alle“ stehen die WhatsApp-Chats weiterhin.
  const shown = L.visible(CHATS, { filter: L.activeFilter('all', LISTS, hidden, 'whatsapp'), net: L.activeNet(CHATS, 'whatsapp', hidden) });
  assert.ok(ids(shown).includes('tom'));
});
