'use strict';

// Geteilte Sticker-Pakete am Computer, Stufe 39: Funktionsstufe (phonecompat.js), Karte in der Oberfläche (sticker.js) und der
// Handy-Simulator wie DesktopApi – Nachrichten mit stickerPack, Vorschaubilder über „media“ mit pack, „stickerPackAdd“.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const C = require('../src/renderer/phonecompat');
const { demoHandler } = require('../tools/phone-sim');

const SRC = path.join(__dirname, '../src');
const read = (f) => fs.readFileSync(path.join(SRC, f), 'utf8');
const ask = async (h, req) => h(req);

function setup() {
  const events = [];
  const h = demoHandler(null, null, null, (m) => events.push(m));
  h.addStickerDemo();
  return { h, events };
}

test('Stufe 39: geteilte Sticker-Pakete – nur „stickerPackAdd“ ist neu', () => {
  assert.ok(C.API_LEVEL >= 39);
  assert.equal(C.requiredLevel('stickerPackAdd'), 39);
  assert.equal(C.FEATURE_LEVEL.stickerPacks, 39);
  assert.ok(!C.supports(37, 'stickerPacks'), 'ältere Handys: nur der Text „Sticker-Paket „Name““');
  assert.ok(C.supports(39, 'stickerPacks'));
  // Die Vorschaubilder kommen über „media“ (mit pack) – das gibt es seit Stufe 1.
  assert.equal(C.requiredLevel('media'), 1);
});

test('Oberfläche: Paketkarte statt Text, „Hinzufügen“ nur, wo das Handy es kann; Texte auf Deutsch und Englisch', () => {
  const app = read('renderer/app.js');
  assert.match(app, /else if \(m\.stickerPack\) \{[\s\S]*?stickerPackEl\(m\)/);
  const sticker = read('renderer/sticker.js');
  assert.match(sticker, /function stickerPackEl\(m\)/);
  assert.match(sticker, /api\.rpc\('stickerPackAdd', \{ message: m\.id \}\)/);
  assert.match(sticker, /canUse\('stickerPacks'\)/);
  assert.match(sticker, /FILE_INCOMPLETE/);
  const i18n = read('renderer/i18n.js');
  for (const key of ['sticker_pack', 'sticker_pack_count', 'sticker_pack_count_one', 'sticker_pack_by', 'sticker_pack_add', 'sticker_pack_is_added', 'sticker_pack_add_done', 'sticker_pack_add_failed', 'sticker_pack_loading_phone']) {
    assert.equal(i18n.match(new RegExp(`^\\s+${key}: '`, 'gm'))?.length, 2, key);
  }
  // Nicht mit den nachgeladenen Texten des Sticker-Reiters verwechseln (die würden sie sonst überschreiben).
  assert.doesNotMatch(read('renderer/stickertexts.js'), /^\s+sticker_pack_is_added:/m);
});

test('Simulator: Paketnachricht mit stickerPack, Vorschaubilder über „media“, Hinzufügen genau einmal', async () => {
  const { h, events } = setup();
  const list = (await ask(h, { t: 'open', chat: 'aa11' })).messages;
  const sp1 = list.find((m) => m.id === 'sp1');
  assert.equal(sp1.kind, 12);
  assert.equal(sp1.text, 'Sticker-Paket „Haustiere“', 'ältere Computer zeigen den Text');
  assert.deepEqual(sp1.stickerPack, { name: 'Haustiere', count: 3, publisher: 'Lucas Brandt', previews: 3, added: false, ready: true });
  assert.equal((await ask(h, { t: 'media', message: 'sp1', pack: 0 })).mime, 'image/png');
  await assert.rejects(ask(h, { t: 'media', message: 'sp1', pack: 7 }), { code: 'FILE_MISSING' });
  const r = await ask(h, { t: 'stickerPackAdd', message: 'sp1' });
  assert.deepEqual(r, { pack: 'pk-lucas-haustiere', name: 'Haustiere' });
  assert.equal(h.stickerSets.packs.find((p) => p.id === r.pack).ids.length, 3);
  assert.ok(events.some((e) => e.e === 'stickers'), 'Ereignis „stickers“');
  const again = events.filter((e) => e.e === 'messages' && e.chat === 'aa11').at(-1).messages.find((m) => m.id === 'sp1');
  assert.equal(again.stickerPack.added, true);
  const packs = h.stickerSets.packs.length;
  assert.deepEqual(await ask(h, { t: 'stickerPackAdd', message: 'sp1' }), r, 'zweimal: bleibt ein Paket');
  assert.equal(h.stickerSets.packs.length, packs);
});

test('Simulator: Paket als Datei, das noch aufs Handy lädt – FILE_INCOMPLETE; fremde Nachricht – MESSAGE_NOT_FOUND', async () => {
  const { h } = setup();
  await assert.rejects(ask(h, { t: 'stickerPackAdd', message: 'sp2' }), { code: 'FILE_INCOMPLETE' });
  await assert.rejects(ask(h, { t: 'stickerPackAdd', message: 'sk1' }), { code: 'MESSAGE_NOT_FOUND' });
});
