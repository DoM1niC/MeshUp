'use strict';

// Menü zum Chat in der Chatliste (src/renderer/chatmenu.js): welche Einträge je Art Chat, Umsortieren beim Anheften.
const test = require('node:test');
const assert = require('node:assert/strict');
const { entries, kindOf, placeByPin } = require('../src/renderer/chatmenu');
const C = require('../src/renderer/phonecompat');

/** Chat wie in der Liste vom Handy. */
function chat(fields = {}) {
  return { id: 'c1', title: 'Lucas', group: false, broadcast: false, peerKey: 'a1'.repeat(32), unread: 0, muted: false, pinned: false, favorite: false, blocked: false, active: true, ...fields };
}
const ids = (c) => entries(c).map((e) => e.id);
const byId = (c, id) => entries(c).find((e) => e.id === id);

test('Art des Chats', () => {
  assert.equal(kindOf(chat()), 'direct');
  assert.equal(kindOf(chat({ group: true, peerKey: null })), 'group');
  assert.equal(kindOf(chat({ broadcast: true, peerKey: null })), 'broadcast');
  assert.equal(kindOf(chat({ network: 'whatsapp', peerKey: null })), 'netDirect');
  assert.equal(kindOf(chat({ network: 'whatsapp', group: true, peerKey: null })), 'netGroup');
});

test('Einzelchat: Info, stumm, anheften, ungelesen, Favorit – darunter blockieren, leeren, löschen', () => {
  assert.deepEqual(ids(chat()), ['info', 'mute', 'pin', 'unread', 'favorite', 'block', 'clear', 'delete']);
  assert.equal(byId(chat(), 'info').label, 'contact_info');
  assert.equal(byId(chat(), 'block').sep, true, 'Trennlinie vor dem gefährlichen Teil');
  assert.equal(entries(chat()).filter((e) => e.sep).length, 1);
  // Jeweils der Gegenteil-Eintrag, je nach Stand.
  assert.deepEqual(ids(chat({ muted: true, pinned: true, favorite: true, blocked: true, unread: 3 })), ['info', 'unmute', 'unpin', 'read', 'unfavorite', 'unblock', 'clear', 'delete']);
  assert.equal(byId(chat({ blocked: true }), 'unblock').danger, false, 'Nicht mehr blockieren ist nicht gefährlich …');
  assert.equal(byId(chat({ blocked: true }), 'unblock').confirm, true, '… fragt aber nach');
  for (const id of ['block', 'clear', 'delete']) assert.ok(byId(chat(), id).confirm && byId(chat(), id).danger, id);
  assert.equal(byId(chat(), 'delete').label, 'delete_chat');
});

test('Gruppe: verlassen; Löschen verlässt sie wie in der App – verlassene Gruppen nur noch löschen', () => {
  const g = chat({ group: true, peerKey: null, active: true });
  assert.deepEqual(ids(g), ['info', 'mute', 'pin', 'unread', 'favorite', 'leave', 'clear', 'delete']);
  assert.equal(byId(g, 'info').label, 'group_info');
  assert.equal(byId(g, 'leave').feature, 'groups');
  assert.equal(byId(g, 'delete').label, 'cm_leave_delete_group');
  const left = chat({ group: true, peerKey: null, active: false });
  assert.deepEqual(ids(left), ['info', 'mute', 'pin', 'unread', 'favorite', 'clear', 'delete']);
  assert.equal(byId(left, 'delete').label, 'cm_delete_group');
  assert.equal(byId(left, 'clear').sep, true);
});

test('Broadcast-Liste: nichts kommt herein – kein stumm, kein ungelesen; Liste löschen', () => {
  const b = chat({ broadcast: true, peerKey: null });
  assert.deepEqual(ids(b), ['info', 'pin', 'favorite', 'clear', 'delete']);
  assert.equal(byId(b, 'info').label, 'broadcast_info');
  assert.equal(byId(b, 'delete').label, 'delete_broadcast');
  assert.equal(byId(b, 'delete').feature, 'broadcast');
});

test('Netz-Chat: nur, was über die Bridge geht – archivieren im Netz, kein Blockieren, kein Verlassen', () => {
  const dm = chat({ network: 'whatsapp', netLabel: 'WhatsApp', peerKey: null });
  assert.deepEqual(ids(dm), ['info', 'archive', 'mute', 'pin', 'unread', 'favorite', 'clear', 'delete']);
  assert.equal(byId(dm, 'info').label, 'network_info');
  assert.deepEqual(byId(dm, 'archive').params, { name: 'WhatsApp' });
  assert.equal(byId(dm, 'archive').feature, 'netArchive');
  assert.equal(byId(dm, 'delete').label, 'delete_chat', 'Löschen nur in MeshUp (Text sagt es)');
  const archived = chat({ network: 'whatsapp', group: true, peerKey: null, netArchived: true, unread: 2 });
  assert.deepEqual(ids(archived), ['info', 'unarchive', 'mute', 'pin', 'read', 'favorite', 'clear', 'delete']);
  assert.equal(byId(archived, 'unarchive').label, 'cm_net_unarchive');
  assert.deepEqual(byId(archived, 'unarchive').params, { name: 'whatsapp' }, 'ohne netLabel der Name des Netzes');
});

test('Stufen: ungelesen und archivieren brauchen Stufe 15, als gelesen geht immer, der Rest seit Stufe 2', () => {
  const all = [chat(), chat({ group: true, peerKey: null }), chat({ broadcast: true, peerKey: null }), chat({ network: 'whatsapp', peerKey: null, unread: 1 })].flatMap(entries);
  for (const e of all) {
    if (e.feature) assert.ok(Object.hasOwn(C.FEATURE_LEVEL, e.feature), `${e.id}: Funktion ${e.feature} bekannt`);
  }
  assert.equal(C.FEATURE_LEVEL[byId(chat(), 'unread').feature], 15);
  assert.equal(C.FEATURE_LEVEL[byId(chat({ network: 'x', peerKey: null }), 'archive').feature], 15);
  assert.equal(byId(chat({ unread: 1 }), 'read').feature, null);
  for (const id of ['info', 'mute', 'pin', 'favorite', 'block', 'clear', 'delete']) assert.equal(C.FEATURE_LEVEL[byId(chat(), id).feature], 2, id);
  // Auf einem Handy mit Stufe 13 ist genau „Als ungelesen markieren“ gesperrt.
  assert.deepEqual(entries(chat()).filter((e) => e.feature && !C.supports(13, e.feature)).map((e) => e.id), ['unread']);
});

test('Anheften sortiert wie die App: angeheftete zuerst, sonst nach der letzten Nachricht', () => {
  const list = [
    { id: 'p1', pinned: true, lastTime: 50 },
    { id: 'a', pinned: false, lastTime: 100 },
    { id: 'b', pinned: false, lastTime: 80 },
    { id: 'c', pinned: false, lastTime: 60 },
  ];
  const order = (l) => l.map((x) => x.id).join(' ');
  assert.equal(order(placeByPin(list, { ...list[3], pinned: true })), 'c p1 a b', 'neuer angehefteter, neuer als p1: ganz oben');
  assert.equal(order(placeByPin(list, { ...list[1], pinned: true })), 'a p1 b c');
  assert.equal(order(placeByPin([{ id: 'p1', pinned: true, lastTime: 90 }, ...list.slice(1)], { ...list[2], pinned: true })), 'p1 b a c', 'älter als p1: darunter');
  assert.equal(order(placeByPin(list, { ...list[0], pinned: false })), 'a b c p1', 'losgelöst: an seinen Platz nach der Zeit');
  assert.equal(order(placeByPin(list, { ...list[0], pinned: false, lastTime: 70 })), 'a b p1 c');
  assert.equal(order(placeByPin(list, { id: 'z', pinned: false, lastTime: 0 })), 'p1 a b c z', 'ohne Nachricht ganz unten');
});
