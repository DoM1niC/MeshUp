'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const M = require('../src/renderer/communities');
const C = require('../src/renderer/phonecompat');

/** Chats wie DesktopApi.chatJson ab Stufe 46: Communitys (netKind space) und ihre Gruppen (parent). */
const space = (id, title, o = {}) => ({ id, title, group: true, network: 'whatsapp', netLabel: 'WhatsApp', netKind: 'space', lastKind: null, lastTime: 0, unread: 0, selfAdmin: false, netCaps: { community: true }, ...o });
const chat = (id, parent, lastTime, title, o = {}) => ({ id, title, group: true, network: 'whatsapp', netKind: 'group', parent, lastKind: 0, lastTime, unread: 0, ...o });

test('Stufe 46: Communitys', () => {
  assert.ok(C.API_LEVEL >= 46);
  assert.equal(C.requiredLevel('community'), 46);
  assert.ok(!C.supports(45, 'communities'));
  assert.ok(C.supports(46, 'communities'));
  assert.ok(C.supports(null, 'communities'), 'unbekannte Stufe: erst einmal erlaubt');
});

test('Communitys kommen mit „chats“, die Chatliste sieht sie nicht', () => {
  const s = space('s1', 'Verein');
  const g = chat('g1', 's1', 10, 'Training');
  const dm = { id: 'd1', title: 'Anna', network: 'whatsapp', netKind: 'dm', group: false };
  const { chats, spaces } = M.split([g, s, dm]);
  assert.deepEqual(chats.map((c) => c.id), ['g1', 'd1']);
  assert.deepEqual(spaces.map((c) => c.id), ['s1']);
  assert.deepEqual(M.withSpaces(chats, spaces).map((c) => c.id), ['g1', 'd1', 's1']);
  assert.ok(!M.isSpace({ id: 'x', netKind: 'space' }), 'nur Netz-Chats');
  assert.deepEqual(M.split(null), { chats: [], spaces: [] });
});

test('Übersicht: Ankündigungen, bis zu drei Gruppen, Communitys mit Neuem zuerst', () => {
  const a = space('a', 'Verein');
  const b = space('b', 'Nachbarn');
  const chats = [
    chat('ann', 'a', 50, 'Verein', { defaultSub: true, announce: true }),
    chat('g1', 'a', 40, 'Training'),
    chat('g2', 'a', 60, 'Vorstand', { unread: 2 }),
    chat('g3', 'a', 30, 'Fahrten'),
    chat('g4', 'a', 20, 'Archiv'),
    chat('h1', 'b', 70, 'Hof'),
    chat('x', null, 99, 'Ohne Community'),
  ];
  const blocks = M.overview([a, b], chats);
  assert.deepEqual(blocks.map((x) => x.space.title), ['Nachbarn', 'Verein']);
  const verein = blocks[1];
  assert.equal(verein.announcements.id, 'ann');
  assert.deepEqual(verein.groups.map((c) => c.title), ['Vorstand', 'Training', 'Fahrten', 'Archiv']);
  assert.deepEqual(verein.preview.map((c) => c.title), ['Vorstand', 'Training', 'Fahrten']);
  assert.equal(verein.count, 5);
  assert.equal(verein.unread, 1);
  assert.equal(M.block([a, b], chats, 'a').space.id, 'a');
  assert.equal(M.block([a, b], chats, 'z'), null);
});

test('Seite: beigetretene zuerst, dann was nur die Bridge kennt – nichts doppelt', () => {
  const a = space('a', 'Verein');
  const chats = [chat('ann', 'a', 50, 'Verein', { defaultSub: true }), chat('g1', 'a', 40, 'Training')];
  const remote = [
    { id: '1@g.us', chat: 'ann', name: 'Verein', defaultSub: true, joined: true },
    { id: '3@g.us', chat: null, name: 'Zeltlager', defaultSub: false, joined: false },
    { id: '2@g.us', chat: null, name: 'Jugend', defaultSub: false, joined: true },
  ];
  const e = M.entries(M.block([a], chats, 'a'), remote);
  assert.deepEqual(e.map((x) => x.title), ['Verein', 'Training', 'Jugend', 'Zeltlager']);
  assert.deepEqual(e.map((x) => x.joined), [true, true, true, false]);
  assert.equal(e[0].announcement, true);
  assert.equal(e[3].remote.id, '3@g.us');
  assert.equal(M.entries(M.block([a], chats, 'a'), null).length, 2);
  assert.deepEqual(M.entries(null, remote), []);
});

test('„Nur Admins können Nachrichten senden“ statt der Eingabe', () => {
  assert.ok(M.sendLocked(chat('g', 'a', 0, 'G', { announce: true })));
  assert.ok(M.sendLocked(chat('g', 'a', 0, 'G', { defaultSub: true })), 'jede Ankündigungsgruppe');
  assert.ok(!M.sendLocked(chat('g', 'a', 0, 'G', { announce: true, selfAdmin: true })), 'Admins dürfen');
  assert.ok(!M.sendLocked(chat('g', 'a', 0, 'G')));
  // Stufe 47: auch MeshUp-Gruppen (dann mit announce und selfAdmin); ältere Handys schicken announce nicht.
  assert.ok(M.sendLocked({ id: 'm', group: true, announce: true }), 'MeshUp-Gruppe mit „nur Admins senden“');
  assert.ok(!M.sendLocked({ id: 'm', group: true, announce: true, selfAdmin: true }));
  assert.ok(!M.sendLocked({ id: 'm', group: true }), 'ältere Handys: kein Feld, keine Sperre');
  assert.ok(!M.sendLocked({ id: 'c', community: true, group: false, announce: true }), 'nie an der Community selbst');
  assert.ok(!M.sendLocked(null));
});

test('Verwalten nur als Admin mit community.v1 der Bridge', () => {
  assert.ok(M.canManage(space('a', 'A', { selfAdmin: true })));
  assert.ok(!M.canManage(space('a', 'A', { selfAdmin: false })));
  assert.ok(!M.canManage(space('a', 'A', { selfAdmin: true, netCaps: {} })));
  assert.ok(!M.canManage(null));
});

test('Namen: WhatsApp höchstens 25 Zeichen, Emojis zählen einfach', () => {
  assert.equal(M.maxName('whatsapp'), 25);
  assert.equal(M.maxName('matrix'), 100);
  assert.equal(M.cleanName('  Verein\n Nord ', 25), 'Verein Nord');
  assert.equal(M.cleanName('😀'.repeat(30), 25), '😀'.repeat(25));
  assert.equal(M.length('😀a'), 2);
  assert.equal(M.cleanName('   ', 25), '');
});

test('Kennung des Stands ändert sich nur mit den Communitys', () => {
  const a = space('a', 'Verein');
  const g = chat('g1', 'a', 10, 'Training');
  const other = chat('x', null, 10, 'Andere');
  const sig = M.signature([a], [g, other]);
  assert.equal(M.signature([a], [g, { ...other, lastTime: 20 }]), sig, 'andere Chats ändern nichts');
  assert.notEqual(M.signature([a], [{ ...g, unread: 1 }, other]), sig);
  assert.notEqual(M.signature([{ ...a, title: 'Neu' }], [g, other]), sig);
});

/** Stufe 47: MeshUp-Communitys wie DesktopCommunities.meshCommunityFields bzw. meshGroupFields. */
const mesh = (id, title, o = {}) => ({ id, title, group: false, community: true, lastKind: null, lastTime: 0, unread: 0, selfAdmin: false, topic: null, ...o });
const meshGroup = (id, parent, lastTime, title, o = {}) => ({ id, title, group: true, parent, lastKind: 0, lastTime, unread: 0, announce: false, defaultSub: false, selfAdmin: false, ...o });

test('Stufe 47: MeshUp-Communitys', () => {
  assert.ok(C.API_LEVEL >= 47);
  assert.ok(!C.supports(46, 'meshCommunities'));
  assert.ok(C.supports(47, 'meshCommunities'));
  const c = mesh('c1', 'Sportverein');
  assert.ok(M.isSpace(c) && M.isMesh(c));
  assert.ok(!M.isMesh(space('s', 'Netz')));
  const ann = meshGroup('a1', 'c1', 30, 'Sportverein', { defaultSub: true, announce: true });
  const g = meshGroup('g1', 'c1', 20, 'Fußball');
  const plain = meshGroup('p1', null, 99, 'Ohne Community');
  const { chats, spaces } = M.split([g, c, ann, plain]);
  assert.deepEqual(spaces.map((x) => x.id), ['c1']);
  assert.deepEqual(chats.map((x) => x.id), ['g1', 'a1', 'p1']);
  const [b] = M.overview(spaces, chats);
  assert.equal(b.announcements.id, 'a1');
  assert.deepEqual(b.groups.map((x) => x.id), ['g1']);
  assert.equal(b.count, 2);
  // Seite: was der Community-Stand kennt, mit Mitgliederzahl und „angefragt“.
  const remote = [
    { id: 'a1', chat: 'a1', name: 'Sportverein', defaultSub: true, joined: true, members: 12, pending: false },
    { id: 'g1', chat: 'g1', name: 'Fußball', defaultSub: false, joined: true, members: 5, pending: false },
    { id: 'g2', chat: null, name: 'Tennis', defaultSub: false, joined: false, members: 7, pending: false },
    { id: 'g3', chat: null, name: 'Laufen', defaultSub: false, joined: false, members: 0, pending: true },
  ];
  const e = M.entries(b, remote);
  assert.deepEqual(e.map((x) => x.key), ['a1', 'g1', 'r:g3', 'r:g2']);
  assert.equal(e[3].remote.members, 7);
  assert.equal(e[2].remote.pending, true);
  assert.equal(M.maxNameOf(c), 64);
  assert.equal(M.maxNameOf(space('s', 'Netz')), 25);
  assert.ok(M.canManage(mesh('c', 'C', { selfAdmin: true })), 'MeshUp: als Admin, ohne Bridge');
  assert.ok(!M.canManage(mesh('c', 'C')));
  assert.notEqual(M.signature([c], chats), M.signature([{ ...c, community: false }], chats));
});

test('Netz-Befehle nach netCaps.communityCmds (ohne Liste alles außer community_join)', () => {
  const wa = space('s', 'Verein', { selfAdmin: true });
  assert.ok(M.can(wa, 'community_link'));
  assert.ok(M.can(wa, 'group_info'));
  assert.ok(!M.can(wa, 'community_join'));
  const matrix = space('m', 'Space', { network: 'matrix', netCaps: { community: true, communityCmds: ['community_groups', 'community_join', 'group_info'] } });
  assert.ok(M.can(matrix, 'community_join'));
  assert.ok(M.can(matrix, 'group_info'));
  assert.ok(!M.can(matrix, 'community_link'));
  assert.ok(!M.can(matrix, 'create_group'));
  assert.ok(!M.can(space('x', 'X', { netCaps: { community: false, communityCmds: ['group_info'] } }), 'group_info'), 'ohne community.v1 nie');
  assert.ok(M.can(mesh('c', 'C'), 'community_link'), 'MeshUp kann alles');
  assert.ok(M.can({ id: 'g', group: true }, 'group_settings'), 'MeshUp-Gruppe');
  assert.ok(!M.can(null, 'group_info'));
});

test('Stufe 50: Mitglieder einer Community – Vorschau, Kennzeichen, wen man hinzufügen kann', () => {
  assert.ok(C.API_LEVEL >= 50);
  assert.ok(!C.supports(49, 'communityMembers'));
  assert.ok(C.supports(50, 'communityMembers'));
  const members = ['me', 'a', 'm', 'b', 'c', 'd', 'e'].map((key, i) => ({ key, name: key, role: i === 1 ? 'admin' : i === 2 ? 'moderator' : 'member', mine: i === 0 }));
  const p = M.memberPreview(members, members.length);
  assert.deepEqual(p.list.map((m) => m.key), ['me', 'a', 'm', 'b', 'c']);
  assert.equal(p.more, true);
  assert.deepEqual(M.memberPreview(members.slice(0, 3), 3), { list: members.slice(0, 3), more: false });
  assert.equal(M.memberPreview(members.slice(0, 3), 900).more, true, 'das Handy kennt mehr, als es schickt');
  assert.deepEqual(M.memberPreview(null, 0), { list: [], more: false });
  assert.equal(M.MEMBER_PREVIEW, 5);
  assert.equal(M.roleKey('admin'), 'community_member_admin');
  assert.equal(M.roleKey('moderator'), 'community_member_moderator');
  assert.equal(M.roleKey('member'), null);
  const contacts = [{ key: 'a', name: 'A' }, { key: 'x', name: 'X' }, { name: 'ohne' }];
  assert.deepEqual(M.addable(contacts, members).map((c) => c.key), ['x']);
  assert.deepEqual(M.addable(contacts, null).map((c) => c.key), ['a', 'x']);
});

test('Stufe 51: Einladungen zu Communitys – Liste, Zähler, wer erneut eingeladen werden kann, Hinweis nach dem Einladen', () => {
  assert.ok(C.API_LEVEL >= 51);
  assert.ok(!C.supports(50, 'communityInvites'));
  assert.ok(C.supports(51, 'communityInvites'));
  const list = [
    { id: 'a', name: 'Sportverein', state: 'open' },
    { id: 'b', name: 'Chor', state: 'accepted' },
    { id: 'a', name: 'doppelt', state: 'open' },
    { name: 'ohne ID' },
    null,
  ];
  assert.deepEqual(M.invites(list).map((i) => i.id), ['a', 'b']);
  assert.deepEqual(M.invites(undefined), []);
  assert.equal(M.openInvites(list), 1, 'angenommene zählen nicht');
  // Wer eine MeshUp-Einladung abgelehnt hat, steht wieder zur Wahl; offen Eingeladene nicht.
  const members = [{ key: 'm' }, { key: 'i', invited: true }, { key: 'd', invited: true, declined: true }];
  const contacts = ['m', 'i', 'd', 'x'].map((key) => ({ key, name: key }));
  assert.deepEqual(M.addable(contacts, members).map((c) => c.key), ['d', 'x']);
  // Handy ab Stufe 51: invited; ältere: added.
  assert.deepEqual(M.addedToast({ added: 2, invited: 2 }, 3), { key: 'community_invites_sent', count: 2 });
  assert.deepEqual(M.addedToast({ added: 0, invited: 0 }, 3), { key: 'community_invites_none_sent', count: 0 });
  assert.deepEqual(M.addedToast({ added: 2 }, 3), { key: 'community_invite_added', count: 2 });
  assert.deepEqual(M.addedToast(null, 3), { key: 'community_invite_added', count: 3 });
});

test('Stufe 53: Community löschen, Mitglieder entfernen, Bilder nicht beigetretener Gruppen', () => {
  assert.ok(C.API_LEVEL >= 53);
  for (const f of ['communityDissolve', 'communityRemove', 'communityGroupAvatars']) {
    assert.equal(C.FEATURE_LEVEL[f], 53, f);
    assert.ok(!C.supports(52, f) && C.supports(53, f), f);
  }
  // Entfernen bei Netzen nur, wo communityCmds „remove“ nennt (Matrix) – ohne Liste nie (WhatsApp).
  assert.ok(!M.can(space('s', 'WA'), 'remove'));
  assert.ok(M.can(space('s', 'Matrix', { network: 'matrix', netCaps: { community: true, communityCmds: ['remove'] } }), 'remove'));
  const mesh = { id: 'c1', title: 'Verein', community: true, selfAdmin: true };
  assert.ok(M.can(mesh, 'remove'));
  // Am Mitglied: nur mit canRemove, nie bei mir, Eingeladenen und (MeshUp) Admins der Community.
  const r = { canRemove: true };
  assert.ok(M.memberRemovable(mesh, r, { key: 'a', role: 'member' }));
  assert.ok(!M.memberRemovable(mesh, r, { key: 'me', role: 'admin', mine: true }));
  assert.ok(!M.memberRemovable(mesh, r, { key: 'b', role: 'admin' }));
  assert.ok(!M.memberRemovable(mesh, r, { key: 'c', role: 'member', invited: true }));
  assert.ok(!M.memberRemovable(mesh, { canRemove: false }, { key: 'a', role: 'member' }));
  assert.ok(!M.memberRemovable({ ...mesh, dissolved: true }, r, { key: 'a', role: 'member' }));
  assert.ok(M.memberRemovable(space('s', 'Matrix', { network: 'matrix' }), r, { key: 'x', role: 'moderator' }), 'Matrix: auch Moderatoren (die Stufe prüft die Bridge)');
  // Aufgelöst ändert die Kennung des Stands (die Leiste zeichnet neu).
  assert.notEqual(M.signature([mesh], []), M.signature([{ ...mesh, dissolved: true }], []));
});


test('Suche und Filter-Chips der Übersicht (wie networks.CommunityFilter der App)', () => {
  const mesh = (id, title, o = {}) => ({ id, title, community: true, group: true, lastKind: null, lastTime: 0, unread: 0, ...o });
  const spaces = [
    space('s1', 'Sportverein', { topic: 'Fußball und Tennis' }),
    space('s2', 'GrapheneOS', { network: 'matrix', netLabel: 'Matrix' }),
    mesh('m1', 'Familie', { topic: 'Nur wir' }),
  ];
  const chats = [chat('g1', 's1', 5, 'Training', { unread: 2 }), chat('g2', 's2', 4, 'Releases', { network: 'matrix' }), chat('g3', 'm1', 3, 'Urlaubsplanung', { network: null })];
  const blocks = M.overview(spaces, chats);
  const sources = M.filterSources(blocks);
  assert.deepEqual(sources.map((x) => x.key), ['mesh', 'net:matrix', 'net:whatsapp'], 'MeshUp zuerst, dann Netze nach Namen');
  assert.deepEqual(M.filterSources(blocks.filter((b) => b.space.network === 'whatsapp')), [], 'eine Quelle: keine Chips');
  const titles = (key, q = '') => M.filterBlocks(blocks, key, q).map((b) => b.space.title);
  assert.deepEqual(titles('net:matrix'), ['GrapheneOS']);
  assert.deepEqual(titles('mesh'), ['Familie']);
  assert.deepEqual(titles('unread'), ['Sportverein']);
  assert.equal(M.unreadBlocks(blocks), 1);
  assert.deepEqual(titles('all', 'TENNIS'), ['Sportverein'], 'Beschreibung');
  assert.deepEqual(titles('all', ' urlaub '), ['Familie'], 'Gruppenname');
  assert.deepEqual(titles('all', 'graph'), ['GrapheneOS']);
  assert.deepEqual(titles('net:matrix', 'training'), [], 'Filter und Suche zusammen');
  assert.equal(M.activeFilter('net:telegram', sources), 'all', 'Netz ohne Community mehr');
  assert.equal(M.activeFilter('mesh', []), 'all');
  assert.equal(M.activeFilter('unread', []), 'unread');
});

test('Runde 2: gefaltete Suche, Treffergruppen, nicht beigetretene, Zahlen je Quelle, aufgelöste am Ende', () => {
  const mesh = (id, title, o = {}) => ({ id, title, community: true, group: true, lastKind: null, lastTime: 0, unread: 0, ...o });
  const spaces = [
    space('s1', 'Sportverein', { topic: 'Fußball und Tennis' }),
    mesh('m1', 'Lauftreff Süd', { groupNames: [{ id: 'g9', name: 'Intervalltraining' }, { id: 'g3', name: 'Sonntagslauf' }] }),
    mesh('m2', 'Alt', { dissolved: true }),
  ];
  const chats = [
    chat('g1', 's1', 5, 'Jugend', { unread: 2 }),
    chat('g2', 's1', 4, 'Vorstand'),
    chat('g4', 's1', 3, 'Senioren'),
    chat('g5', 's1', 2, 'Jugendtraining'),
    chat('g3', 'm1', 3, 'Sonntagslauf', { network: null, unread: 1 }),
    chat('g7', 'm2', 9, 'Alte Gruppe', { network: null, unread: 4 }),
  ];
  const blocks = M.overview(spaces, chats);
  assert.equal(blocks.at(-1).space.title, 'Alt', 'aufgelöste ans Ende, auch mit neuerer Nachricht');
  assert.equal(M.unreadBlocks(blocks), 2, 'aufgelöste zählen nicht');
  assert.deepEqual(
    M.filterSources(blocks).map((x) => [x.key, x.unread]),
    [['mesh', 1], ['net:whatsapp', 1]],
  );
  const titles = (q, key = 'all') => M.filterBlocks(blocks, key, q).map((b) => b.space.title);
  assert.deepEqual(titles('sud'), ['Lauftreff Süd'], 'gefaltet');
  assert.deepEqual(titles('FUSSBALL'), ['Sportverein']);
  assert.deepEqual(titles('intervall'), ['Lauftreff Süd'], 'nicht beigetretene Gruppe (groupNames)');
  assert.deepEqual(titles('', 'unread'), ['Sportverein', 'Lauftreff Süd']);
  const sport = blocks.find((b) => b.space.id === 's1');
  assert.equal(M.blockHits(sport, 'sportverein'), null, 'nur der Name passt: normale Vorschau');
  assert.deepEqual(M.blockHits(sport, 'jugend').groups.map((c) => c.title), ['Jugend', 'Jugendtraining'], 'auch die vierte Gruppe');
  const lauf = blocks.find((b) => b.space.id === 'm1');
  assert.deepEqual(M.unjoinedOf(lauf).map((g) => g.name), ['Intervalltraining'], 'ohne die schon beigetretene');
  assert.deepEqual(M.blockHits(lauf, 'intervall').unjoined.map((g) => g.id), ['g9']);
  assert.deepEqual(M.filterEntries([{ title: 'Lauftreff Süd' }, { title: 'Nord' }], 'sud').map((e) => e.title), ['Lauftreff Süd']);
  assert.deepEqual([...M.chatIds([lauf])], ['g3']);
  assert.ok(M.passes(sport, 'net:whatsapp') && !M.passes(sport, 'mesh'));
});

test('Stufe 60: Moderatoren in Netz-Communitys – nur wo communityCmds sie nennt (Bridge-Link 1.30, Matrix)', () => {
  assert.equal(C.FEATURE_LEVEL.netModerators, 60);
  assert.ok(!C.supports(59, 'netModerators') && C.supports(60, 'netModerators'));
  for (const cmd of ['moderator', 'unmoderator']) {
    // Ohne Liste nie (WhatsApp, Signal …) – anders als die Befehle von 1.23.
    assert.ok(!M.can(space('s', 'WA'), cmd), cmd);
    assert.ok(M.can(space('s', 'Matrix', { network: 'matrix', netCaps: { community: true, communityCmds: ['promote', 'moderator', 'unmoderator'] } }), cmd), cmd);
    assert.ok(!M.can(space('s', 'Matrix', { network: 'matrix', netCaps: { community: true, communityCmds: ['promote'] } }), cmd), cmd);
  }
  assert.ok(M.can(space('s', 'WA'), 'promote'), 'promote ohne Liste weiter ja');
});
