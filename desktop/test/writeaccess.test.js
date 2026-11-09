'use strict';

/**
 * Stufe 49: Schreibrechte in Netz-Chats (Bridge-Link 1.25 readonly.v1; communities.js writeNotice, DesktopWriteAccess.kt) –
 * das Handy schickt readOnly und den Hinweis, der Computer zeigt ihn statt der Eingabe; mit älteren Handys wie bisher
 * „Nur Admins …“ bei announce ohne selfAdmin. Die Oberfläche prüft tools/readonly-e2e.js.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const M = require('../src/renderer/communities');
const C = require('../src/renderer/phonecompat');

/** Die echten Texte der Oberfläche (i18n.js) in einer Sprache – i18n.js läuft sonst nur im Fenster. */
function i18n(language) {
  const window = {};
  const context = { navigator: { language }, document: { documentElement: {} }, window, Intl };
  vm.runInNewContext(fs.readFileSync(path.join(__dirname, '../src/renderer/i18n.js'), 'utf8'), context);
  return window.MeshI18n.t;
}

const net = (o = {}) => ({ id: 'x:b:!g', title: 'G', group: true, network: 'matrix', netKind: 'group', lastKind: 0, lastTime: 0, unread: 0, ...o });

test('Stufe 49: nur Felder an „chats“, keine neue Anfrage', () => {
  assert.ok(C.API_LEVEL >= 49);
  assert.equal(C.FEATURE_LEVEL.writeNotice, 49);
  assert.ok(!C.supports(48, 'writeNotice'));
  assert.ok(C.supports(49, 'writeNotice'));
  assert.ok(!Object.values(C.REQUEST_LEVEL).includes(49), 'keine neue Anfrage');
});

test('writeNotice: wie das Handy entscheidet – readOnly gilt vor announce', () => {
  assert.equal(M.writeNotice(net({ readOnly: false })), null, 'darf schreiben');
  assert.equal(M.writeNotice(net({ readOnly: false, announce: true })), null, 'readOnly false gilt, auch mit announce');
  assert.deepEqual(M.writeNotice(net({ readOnly: true, writeNotice: 'admins' })), { kind: 'admins' });
  assert.deepEqual(M.writeNotice(net({ readOnly: true, writeNotice: 'moderators' })), { kind: 'moderators' });
  assert.deepEqual(M.writeNotice(net({ readOnly: true, writeNotice: 'level', sendLevel: 75, ownLevel: -1 })), { kind: 'level', need: 75, own: -1 });
  assert.deepEqual(M.writeNotice(net({ readOnly: true, writeNotice: 'level', sendLevel: 0, ownLevel: -1 })), { kind: 'level', need: 0, own: -1 });
  assert.deepEqual(M.writeNotice(net({ readOnly: true, writeNotice: 'level', sendLevel: 75 })), { kind: 'denied' }, 'ohne eigene Stufe: allgemein');
  assert.deepEqual(M.writeNotice(net({ readOnly: true, writeNotice: 'denied' })), { kind: 'denied' });
  assert.deepEqual(M.writeNotice(net({ readOnly: true, writeNotice: 'owner' })), { kind: 'denied' }, 'unbekannt: allgemein');
  assert.deepEqual(M.writeNotice(net({ readOnly: true })), { kind: 'denied' });
  // Älteres Handy (kein readOnly): wie Stufe 46/47.
  assert.deepEqual(M.writeNotice(net({ announce: true })), { kind: 'admins' });
  assert.equal(M.writeNotice(net({ announce: true, selfAdmin: true })), null);
  assert.equal(M.writeNotice(net()), null);
  // MeshUp-Gruppe mit „nur Admins senden“ (Stufe 47) und kein Chat.
  assert.deepEqual(M.writeNotice({ id: 'm', group: true, announce: true }), { kind: 'admins' });
  assert.equal(M.writeNotice(null), null);
  // Vergleichswert ändert sich mit dem Hinweis (app.js zeichnet dann neu).
  assert.notEqual(M.writeSignature(net({ readOnly: true, writeNotice: 'admins' })), M.writeSignature(net({ readOnly: false })));
  assert.notEqual(M.writeSignature(net({ readOnly: true, writeNotice: 'level', sendLevel: 50, ownLevel: 0 })), M.writeSignature(net({ readOnly: true, writeNotice: 'level', sendLevel: 75, ownLevel: 0 })));
});

test('Texte wie in der App (de und en)', () => {
  const de = i18n('de-DE');
  const en = i18n('en-US');
  assert.equal(de('community_admins_only'), 'Nur Admins können Nachrichten senden');
  assert.equal(de('net_write_mods_only'), 'Nur Admins und Moderatoren können Nachrichten senden');
  assert.equal(de('net_write_level', { need: 75, own: 25 }), 'Schreiben erst ab Stufe 75 – du hast 25');
  assert.equal(de('net_write_denied'), 'Du darfst in diesem Chat nicht schreiben');
  assert.equal(en('community_admins_only'), 'Only admins can send messages');
  assert.equal(en('net_write_mods_only'), 'Only admins and moderators can send messages');
  assert.equal(en('net_write_level', { need: 0, own: -1 }), 'Sending needs power level 0 – you have -1');
  assert.equal(en('net_write_denied'), 'You can’t send messages in this chat');
});
