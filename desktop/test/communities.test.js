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
  assert.ok(!M.sendLocked({ id: 'm', group: true, announce: true }), 'MeshUp-Gruppen nicht');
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
