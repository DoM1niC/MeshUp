'use strict';

// Stufe 42 (netblock.js, DesktopNetBlock.kt): Kontakte im Netz blockieren und Nutzer im Netz suchen – was der Computer an
// einem Netz-Chat anbietet (netCaps.block, blockSpam, noUnblock, netBlocked), wann er sucht, wie er Treffer ohne Dubletten
// zeigt und welche Stufe des Handys es braucht.
const test = require('node:test');
const assert = require('node:assert/strict');
const B = require('../src/renderer/netblock');
const C = require('../src/renderer/phonecompat');
const M = require('../src/renderer/chatmenu');

const dm = (fields = {}) => ({ id: 'x:abcd1234:tgdm', title: 'Eva', network: 'telegram', netLabel: 'Telegram', group: false, peerKey: null, ...fields });

test('Stufe 42: netBlock und netSearch – ältere Handys kennen sie nicht', () => {
  assert.ok(C.API_LEVEL >= 42);
  assert.equal(C.requiredLevel('netBlock'), 42);
  assert.equal(C.requiredLevel('netSearch'), 42);
  assert.equal(C.FEATURE_LEVEL.netBlock, 42);
  assert.equal(C.FEATURE_LEVEL.netSearch, 42);
  assert.ok(!C.supports(41, 'netBlock'));
  assert.ok(!C.supports(41, 'netSearch'));
  assert.ok(C.supports(42, 'netSearch'));
  // „startTarget“ (Stufe 17) startet die Treffer – keine neue Anfrage dafür.
  assert.equal(C.requiredLevel('startTarget'), 17);
});

test('Blockieren nur in Netz-Einzelchats, deren Netz es kann – Melden nur mit blockSpam', () => {
  assert.deepEqual(B.options(dm({ netCaps: { block: true, blockSpam: true } })), { block: true, unblock: true, spam: true, blocked: false, notice: false });
  // WhatsApp: blockieren ja, melden nein.
  assert.equal(B.options(dm({ network: 'whatsapp', netCaps: { block: true } })).spam, false);
  // Ältere Handys (kein block in netCaps), Netze ohne Blockieren, Gruppen, MeshUp-Chats: nichts.
  for (const c of [dm(), dm({ netCaps: { reply: true } }), dm({ group: true, netCaps: { block: true } }), { id: 'a', title: 'Lucas', peerKey: 'a1', netCaps: { block: true } }, null]) {
    assert.equal(B.action(B.options(c)), false, JSON.stringify(c));
  }
  assert.equal(B.options(dm({ netCaps: { block: 'ja' } })).block, false, 'nur ein echtes true');
});

test('Blockiert: Hinweis statt der Eingabe; Freigeben nicht mit noUnblock', () => {
  const blocked = B.options(dm({ netBlocked: true, netCaps: { block: true } }));
  assert.equal(blocked.notice, true);
  assert.equal(blocked.unblock, true);
  assert.equal(B.action(blocked), true);
  const fixed = B.options(dm({ netBlocked: true, netCaps: { block: true, noUnblock: true } }));
  assert.equal(fixed.notice, true);
  assert.equal(fixed.unblock, false);
  assert.equal(B.action(fixed), false, 'kein Menüeintrag');
  // Ohne Fähigkeit (etwa ein Handy, das netCaps.block nicht mehr schickt): der Hinweis bleibt, nur ohne Freigeben.
  const old = B.options(dm({ netBlocked: true }));
  assert.equal(old.notice, true);
  assert.equal(B.action(old), false);
  // Der Stand ändert sich → Eingabe und Info zeichnen neu.
  assert.notEqual(B.signature(dm({ netCaps: { block: true } })), B.signature(dm({ netBlocked: true, netCaps: { block: true } })));
  assert.equal(B.signature(dm({ netCaps: { block: true } })), B.signature(dm({ netCaps: { block: true }, unread: 3 })));
  assert.equal(B.signature({ id: 'a', title: 'Lucas' }), '');
});

test('Menü der Chatliste: Netz-Einzelchat mit Blockieren bzw. Blockierung aufheben (Stufe 42)', () => {
  const ids = (c) => M.entries(c).map((e) => e.id);
  const base = { unread: 0, muted: false, pinned: false, favorite: false };
  assert.deepEqual(ids(dm({ ...base, netCaps: { block: true } })), ['info', 'archive', 'mute', 'pin', 'unread', 'favorite', 'netBlock', 'clear', 'delete']);
  const block = M.entries(dm({ ...base, netCaps: { block: true } })).find((e) => e.id === 'netBlock');
  assert.equal(block.label, 'cm_block');
  assert.equal(block.feature, 'netBlock');
  assert.equal(block.danger, true);
  assert.equal(block.confirm, true);
  assert.equal(block.sep, true, 'Trennlinie vor dem gefährlichen Teil');
  const unblock = M.entries(dm({ ...base, netBlocked: true, netCaps: { block: true } })).find((e) => e.id === 'netUnblock');
  assert.equal(unblock.label, 'cm_unblock');
  assert.equal(unblock.danger, false);
  // no_unblock: kein Eintrag; ohne block (ältere Handys, WhatsApp-Gruppe, Snapchat): wie bisher.
  assert.ok(!ids(dm({ ...base, netBlocked: true, netCaps: { block: true, noUnblock: true } })).some((id) => id.startsWith('net')));
  assert.deepEqual(ids(dm(base)), ['info', 'archive', 'mute', 'pin', 'unread', 'favorite', 'clear', 'delete']);
  assert.ok(!ids(dm({ ...base, group: true, netCaps: { block: true } })).includes('netBlock'));
});

test('Suche: ab 2 Zeichen, entprellt, Treffer ohne Dubletten', () => {
  assert.equal(B.MIN_QUERY, 2);
  assert.equal(B.DEBOUNCE_MS, 400);
  assert.equal(B.query(''), null);
  assert.equal(B.query(' e '), null);
  assert.equal(B.query(' ev '), 'ev');
  assert.equal(B.query(null), null);
  const hits = [{ id: 'x:abcd1234:tgdm', title: 'Eva' }, { id: 'x:abcd1234:telegram:4712', title: 'Finn' }];
  assert.deepEqual(B.withoutKnown(hits, [{ id: 'x:abcd1234:tgdm', title: 'Eva' }]).map((x) => x.title), ['Finn']);
  assert.deepEqual(B.withoutKnown(hits, null).length, 2);
  assert.deepEqual(B.withoutKnown(null, []), []);
});

test('Antwort auf netSearch: je Netz Treffer, loading und Fehler – Netze mit Suche auch ohne Treffer', () => {
  const r = B.results({
    query: 'ev',
    networks: [
      { network: 'telegram', label: 'Telegram', targets: [{ id: 'x:1', title: 'Eva' }] },
      { network: 'discord', label: 'Discord', targets: [], loading: true },
      { network: 'linkedin', label: 'LinkedIn', targets: [], error: 'LinkedIn-Bridge antwortet nicht' },
      { label: '' },
      null,
    ],
  });
  assert.deepEqual(r.labels, ['Telegram', 'Discord', 'LinkedIn']);
  assert.equal(r.loading, true);
  assert.equal(r.byLabel.get('Telegram').targets.length, 1);
  assert.equal(r.byLabel.get('Discord').loading, true);
  assert.equal(r.byLabel.get('LinkedIn').error, 'LinkedIn-Bridge antwortet nicht');
  assert.deepEqual(B.results({}).labels, []);
  assert.equal(B.results(null).loading, false);
});
