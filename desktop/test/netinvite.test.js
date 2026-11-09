'use strict';

/**
 * Stufe 52: WhatsApp-Erweiterungen aus Bridge-Link 1.28 am Computer (netinvite.js, communities.js writeNotice, DesktopNetInvites.kt)
 * – Einladungslinks im Text, Karte einer Einladung, Antwort auf „joinInvite“, Eingabe im Thread einer Ankündigungsgruppe und die
 * Texte in beiden Sprachen. Die Oberfläche prüft tools/netinvite-e2e.js.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const N = require('../src/renderer/netinvite');
const M = require('../src/renderer/communities');
const C = require('../src/renderer/phonecompat');

/** Die echten Texte der Oberfläche (i18n.js) in einer Sprache – i18n.js läuft sonst nur im Fenster. */
function i18n(language) {
  const window = {};
  const context = { navigator: { language }, document: { documentElement: {} }, window, Intl };
  vm.runInNewContext(fs.readFileSync(path.join(__dirname, '../src/renderer/i18n.js'), 'utf8'), context);
  return window.MeshI18n.t;
}

const PREFIXES = ['https://chat.whatsapp.com/'];

test('Stufe 52: Funktion netInvites und Anfrage joinInvite', () => {
  assert.ok(C.API_LEVEL >= 52);
  assert.equal(C.FEATURE_LEVEL.netInvites, 52);
  assert.equal(C.REQUEST_LEVEL.joinInvite, 52);
  assert.ok(!C.supports(51, 'netInvites'));
  assert.ok(C.supports(52, 'netInvites'));
  const html = fs.readFileSync(path.join(__dirname, '../src/renderer/index.html'), 'utf8');
  assert.match(html, /<script src="netinvite\.js"><\/script>/);
});

test('linkIn: Einladungslinks des Netzes im Text wie in der App', () => {
  assert.equal(N.linkIn('Komm dazu: https://chat.whatsapp.com/AbC123!', PREFIXES), 'https://chat.whatsapp.com/AbC123');
  assert.equal(N.linkIn('(https://chat.whatsapp.com/AbC123)', PREFIXES), 'https://chat.whatsapp.com/AbC123');
  assert.equal(N.linkIn('https://chat.whatsapp.com/', PREFIXES), null, 'ohne Code');
  assert.equal(N.linkIn('https://chat.whatsapp.com/abc/def?x=1', PREFIXES), null, 'kein Code');
  assert.equal(N.linkIn('https://example.org/AbC123', PREFIXES), null);
  assert.equal(N.linkIn('https://chat.whatsapp.com/AbC123', []), null, 'Netz ohne Links');
  assert.equal(N.linkIn('https://chat.whatsapp.com/AbC123', undefined), null);
  assert.equal(N.linkIn('http://x/abc', ['http://x/']), null, 'nur https');
  assert.equal(N.linkIn(null, PREFIXES), null);
});

test('card: Art, Ablauf und Knopf – eigene und abgelaufene ohne Beitreten', () => {
  const inv = { name: 'Wandergruppe', parent: false, caption: 'Hallo', expiresAt: 2000, expired: false, joinable: true, image: true };
  assert.deepEqual(N.card(inv, false), { kind: 'net_invite_group', until: 2000, expired: false, joinable: true, button: 'net_invite_join' });
  assert.deepEqual(N.card({ ...inv, parent: true }, false).kind, 'net_invite_community');
  assert.deepEqual(N.card(inv, true), { kind: 'net_invite_group', until: 2000, expired: false, joinable: false, button: 'net_invite_own' });
  assert.deepEqual(N.card({ ...inv, expired: true, joinable: false }, false), { kind: 'net_invite_group', until: 2000, expired: true, joinable: false, button: 'net_invite_expired_button' });
  assert.equal(N.card({ ...inv, expiresAt: undefined }, false).until, null);
  assert.equal(N.card({ ...inv, joinable: false }, false).joinable, false, 'das Handy entscheidet');
  assert.deepEqual(N.result({ chat: 'x:b:!grp' }), { open: 'x:b:!grp' });
  assert.deepEqual(N.result({ pending: true }), { pending: true });
  assert.equal(N.result({}), null);
});

test('writeNotice: im Thread einer Ankündigungsgruppe mit threadReplies die Eingabe', () => {
  const cag = { id: 'x:b:!cag', group: true, network: 'whatsapp', netKind: 'group', readOnly: true, writeNotice: 'admins', threadReplies: true };
  assert.deepEqual(M.writeNotice(cag), { kind: 'admins' }, 'Haupt-Timeline: Hinweis');
  assert.equal(M.writeNotice(cag, { inThread: true }), null, 'im Thread: Eingabe');
  assert.deepEqual(M.writeNotice({ ...cag, threadReplies: false }, { inThread: true }), { kind: 'admins' }, 'ohne threadReplies auch im Thread der Hinweis');
  assert.equal(M.writeNotice({ ...cag, readOnly: false }, { inThread: true }), null);
  assert.notEqual(M.writeSignature(cag), M.writeSignature({ ...cag, threadReplies: false }), 'Änderung an threadReplies zeichnet neu');
});

test('Texte in beiden Sprachen', () => {
  const de = i18n('de-DE');
  const en = i18n('en-US');
  assert.equal(de('net_invite_group', { network: 'WhatsApp' }), 'Einladung zur WhatsApp-Gruppe');
  assert.equal(de('net_invite_community', { network: 'WhatsApp' }), 'Einladung zur WhatsApp-Community');
  assert.equal(de('net_invite_join'), 'Beitreten');
  assert.equal(de('net_vo_elsewhere_sub', { network: 'WhatsApp' }), 'Nur am Handy in WhatsApp zu öffnen');
  assert.equal(de('net_vo_elsewhere_sub_own'), 'Von einem anderen Gerät gesendet');
  for (const key of ['net_invite_group', 'net_invite_community', 'net_invite_unnamed', 'net_invite_until', 'net_invite_expired', 'net_invite_expired_button', 'net_invite_own',
    'net_invite_join', 'net_invite_joining', 'net_invite_link_join', 'net_invite_pending', 'net_invite_failed', 'net_invite_network', 'net_vo_elsewhere_title',
    'net_vo_elsewhere_sub', 'net_vo_elsewhere_sub_own']) {
    assert.notEqual(en(key), key, `en ${key}`);
    assert.notEqual(de(key), en(key), `de ${key} übersetzt`);
  }
});
