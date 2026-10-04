'use strict';

// Emoji-Suche, „:“-Vorschläge und „Zuletzt verwendet“ (src/renderer/emoji.js) mit den Daten aus emojidata.js.
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const assert = require('node:assert/strict');
const E = require('../src/renderer/emoji');
const DATA = require('../src/renderer/emojidata');

const emojis = (hits) => hits.map((x) => x.entry.emoji);
const codes = (hits) => hits.map((x) => `${x.entry.emoji}:${x.code}`);
const DAY = 24 * 3600 * 1000;

test('Daten: Gruppen, vollqualifizierte Emojis, Kurzcodes, Namen de/en, Hautfarben, Größe', () => {
  assert.deepEqual(DATA.groups, ['people', 'nature', 'food', 'activity', 'travel', 'objects', 'symbols', 'flags']);
  const all = E.entries();
  assert.ok(all.length > 1850, `${all.length} Emojis`);
  for (const g of E.groups()) assert.ok(g.items.length > 50, `${g.key}: ${g.items.length}`);
  const thumbs = E.find('👍');
  assert.equal(thumbs.emoji, '👍', 'ohne U+FE0F wie die schnellen Reaktionen');
  assert.equal(E.find('👍️'), thumbs);
  assert.equal(E.find('👍🏽'), thumbs, 'Variante mit Hautfarbe → Grundform');
  assert.deepEqual(thumbs.skins, ['👍🏻', '👍🏼', '👍🏽', '👍🏾', '👍🏿']);
  assert.ok(['thumbsup', '+1', 'thumbs_up', 'daumen_hoch'].every((c) => thumbs.codes.includes(c)), thumbs.codes.join(' '));
  assert.equal(E.find('❤️').emoji, '❤️', 'Herz mit U+FE0F (sonst Textdarstellung)');
  assert.equal(E.label(E.find('🐝'), 'de'), 'Biene');
  assert.equal(E.label(E.find('🐝'), 'en'), 'Honeybee');
  assert.equal(E.find('🇩🇪').codes[0], 'flag_de');
  assert.equal(E.find('🇩🇪').group, 'flags');
  assert.equal(E.find('😀').group, 'people');
  assert.equal(E.find('👋').group, 'people', 'Smileys und Menschen zusammen');
  assert.equal(E.find('🏻'), null, 'keine Komponenten');
  // Alle Quick-Reaktionen und gängigen Emojis sind dabei.
  for (const e of ['👍', '❤️', '😂', '😮', '😢', '🙏', '🔥', '🎉', '🇸🇪', '#️⃣']) assert.ok(E.find(e), e);
  const size = fs.statSync(path.join(__dirname, '..', 'src', 'renderer', 'emojidata.js')).size;
  assert.ok(size < 400 * 1024, `emojidata.js ${size} Bytes`);
});

test('emojidata.js passt zu tools/build-emoji.js und emojibase-data', (t) => {
  let build;
  try {
    ({ build } = require('../tools/build-emoji'));
  } catch {
    t.skip('emojibase-data nicht installiert');
    return;
  }
  const file = fs.readFileSync(path.join(__dirname, '..', 'src', 'renderer', 'emojidata.js'), 'utf8');
  assert.equal(build().text, file, 'node tools/build-emoji.js ausführen');
});

test('Suche: exakter Kurzcode vorn, dann Präfix, dann Namen und Begriffe', () => {
  // Wie das Beispiel aus Element: :bee → 🐝 :bee:, 🍺 :beer:, 🍻 :beers:, 🪲 :beetle:, 🐞 …
  const bee = E.search('bee');
  assert.deepEqual(codes(bee).slice(0, 4), ['🐝:bee', '🍺:beer', '🍻:beers', '🪲:beetle']);
  assert.ok(emojis(bee).slice(0, 6).includes('🐞'), codes(bee).slice(0, 8).join(' '));
  assert.deepEqual(codes(E.search('thumbsup')).slice(0, 1), ['👍:thumbsup']);
  assert.deepEqual(codes(E.search('+1')).slice(0, 1), ['👍:+1']);
  assert.deepEqual(codes(E.search('-1')).slice(0, 1), ['👎:-1']);
  assert.deepEqual(codes(E.search('joy')).slice(0, 2), ['😂:joy', '😹:joy_cat']);
  // Präfix: der kürzeste Kurzcode zuerst.
  assert.deepEqual(emojis(E.search('thumb')).slice(0, 2), ['👍', '👎']);
  // Deutsch über Namen bzw. abgeleitete CLDR-Kurzcodes und Suchbegriffe, Umlaute auch ohne.
  assert.deepEqual(codes(E.search('biene')).slice(0, 1), ['🐝:biene']);
  assert.deepEqual(codes(E.search('daumen')).slice(0, 2), ['👍:daumen_hoch', '👎:daumen_runter']);
  assert.ok(emojis(E.search('käfer')).includes('🐞'));
  assert.deepEqual(emojis(E.search('käfer')), emojis(E.search('kafer')));
  assert.equal(E.search('Marienkäfer')[0].entry.emoji, '🐞', 'Teil eines zusammengesetzten Worts');
  assert.ok(emojis(E.search('honig')).includes('🐝'), 'deutscher Suchbegriff');
  assert.ok(emojis(E.search('insect')).includes('🐝'), 'englischer Suchbegriff');
  // Mehrere Wörter: alle müssen passen.
  assert.equal(E.search('red heart')[0].entry.emoji, '❤️');
  assert.equal(E.search('daumen hoch')[0].entry.emoji, '👍');
  assert.equal(E.search('flagge deutsch')[0].entry.emoji, '🇩🇪');
  assert.deepEqual(E.search('xyzzyq'), []);
  assert.deepEqual(E.search('   '), []);
  assert.equal(E.search('e', { limit: 7 }).length, 7);
});

test('Suche: zuletzt Verwendete leicht bevorzugt (innerhalb gleich guter Treffer)', () => {
  const now = Date.UTC(2026, 9, 4);
  assert.deepEqual(emojis(E.search('bee')).slice(0, 3), ['🐝', '🍺', '🍻']);
  const recent = E.recentUse([], '🍻', now);
  assert.deepEqual(emojis(E.search('bee', { recent, now })).slice(0, 3), ['🐝', '🍻', '🍺'], 'beide Präfix: das zuletzt verwendete zuerst');
  // Der exakte Kurzcode bleibt vorn, auch wenn anderes häufiger war.
  let many = [];
  for (let i = 0; i < 10; i++) many = E.recentUse(many, '🍺', now);
  assert.equal(E.search('bee', { recent: many, now })[0].entry.emoji, '🐝');
  assert.equal(E.search('bee', { recent: many, now })[1].entry.emoji, '🍺');
});

test('Suche: nur, was die Schrift darstellen kann (maxVersion)', () => {
  assert.ok(emojis(E.search('distorted')).includes('🫪'), 'Emoji 17.0 in den Daten');
  assert.ok(!emojis(E.search('distorted', { maxVersion: 15.1 })).includes('🫪'));
  assert.ok(!E.groups(13).some((g) => g.items.some((e) => e.version > 13)));
  assert.ok(E.groups(13)[0].items.length > 400);
  // Hautfarbe nur, wenn die Schrift die Variante kennt.
  assert.equal(E.withSkin(E.find('👍'), 3), '👍🏽');
  assert.equal(E.withSkin(E.find('👍'), 0), '👍');
  assert.equal(E.withSkin(E.find('🐝'), 3), '🐝', 'ohne Hautfarben');
  const handshake = E.find('🤝');
  assert.ok(handshake.skinVersion >= 14, 'Hautfarben beim Handschlag erst ab 14.0');
  assert.equal(E.withSkin(handshake, 2, 13.1), '🤝');
  assert.equal(E.withSkin(handshake, 2, 17), handshake.skins[1]);
  assert.equal(E.supportedVersion(), Infinity, 'unter Node ohne Schriftprüfung');
});

test('„:“-Muster: am Wortanfang, mindestens 2 Zeichen, nicht in URLs und Uhrzeiten', () => {
  assert.deepEqual(E.colonQuery(':bee'), { start: 0, end: 4, query: 'bee' });
  assert.deepEqual(E.colonQuery('Hallo :bee'), { start: 6, end: 10, query: 'bee' });
  assert.deepEqual(E.colonQuery('Hallo\n:be'), { start: 6, end: 9, query: 'be' });
  assert.deepEqual(E.colonQuery('(:+1'), { start: 1, end: 4, query: '+1' });
  assert.deepEqual(E.colonQuery('„:daumen'), { start: 1, end: 8, query: 'daumen' });
  assert.deepEqual(E.colonQuery('🐝:be'), { start: 2, end: 5, query: 'be' }, 'direkt hinter einem Emoji');
  assert.deepEqual(E.colonQuery(':bä'), { start: 0, end: 3, query: 'bä' });
  // Cursor mitten im Wort: ersetzt wird bis zum Wortende samt schließendem „:“.
  assert.deepEqual(E.colonQuery(':beer ok', 3), { start: 0, end: 5, query: 'be' });
  assert.deepEqual(E.colonQuery(':bee: ok', 4), { start: 0, end: 5, query: 'bee' });
  for (const [text, caret] of [
    [':b'],
    [':'],
    ['https://x'],
    ['https://example.com/:bee'],
    ['http:bee'],
    ['mailto:info'],
    ['12:30'],
    ['um 12:30'],
    ['Zeit 1:15'],
    ['Wort:bee'],
    [':bee x'],
    [': bee'],
    [':bee:'],
    [':-)'],
    [':--'],
    ['::bee'],
    [':bee', 2],
  ]) {
    assert.equal(E.colonQuery(text, caret ?? text.length), null, JSON.stringify(text));
  }
});

test('„:“-Vorschläge nur bei einem Treffer, der so beginnt wie das Getippte (Rang bis PREFIX_TIER)', () => {
  const first = (q) => E.search(q)[0];
  // Kurzcode, Präfix eines Kurzcodes, Teil eines Kurzcodes, Wort im Namen: Liste, Enter übernimmt.
  assert.equal(first('bee').tier, 0);
  assert.equal(first('beet').tier, 1);
  assert.ok(E.search('beetle').some((h) => h.code === 'lady_beetle' && h.tier <= E.PREFIX_TIER), 'Teil eines Kurzcodes');
  assert.ok(first('biene').tier <= E.PREFIX_TIER);
  assert.ok(first('herz').tier <= E.PREFIX_TIER);
  // „:data“ fände nur Verwandtes über Stichwörter (📈) – keine Liste, Enter sendet.
  assert.ok(E.search('data').length > 0 && first('data').tier > E.PREFIX_TIER, JSON.stringify(E.search('data').slice(0, 3).map((h) => [h.code, h.tier])));
  // Die Rangfolge stellt passende Treffer vor alle anderen.
  for (const q of ['bee', 'he', 'sun', 'daumen', 'käfer']) {
    const tiers = E.search(q).map((h) => h.tier);
    assert.deepEqual(tiers, [...tiers].sort((a, b) => a - b), q);
  }
});

test('„:bee:“ mit schließendem Doppelpunkt: Emoji zum Kurzcode, sonst nichts', () => {
  const c = E.closedCode('Hallo :bee:');
  assert.equal(c.entry.emoji, '🐝');
  assert.deepEqual([c.start, c.end, c.code], [6, 11, 'bee']);
  assert.equal(E.closedCode(':+1:').entry.emoji, '👍');
  assert.equal(E.closedCode(':thumbsup:').entry.emoji, '👍');
  assert.equal(E.closedCode(':daumen_hoch:').entry.emoji, '👍');
  assert.equal(E.closedCode(':Bee:').entry.emoji, '🐝', 'groß/klein egal');
  assert.equal(E.closedCode('🐝:bee:').start, 2, 'mehrere hintereinander');
  assert.equal(E.closedCode(':flag_de:').entry.emoji, '🇩🇪');
  for (const text of [':nope:', 'x:bee:', '12:30:', 'https://bee:', ':bee: ', '::', ':bee']) assert.equal(E.closedCode(text), null, text);
  assert.equal(E.closedCode('Hallo :bee: und', 11).entry.emoji, '🐝', 'Cursor nach dem Kurzcode');
});

test('Zuletzt verwendet: nach Häufigkeit und Aktualität, höchstens 32, Grundform ohne Hautfarbe', () => {
  const now = Date.UTC(2026, 9, 4, 12);
  let list = [];
  list = E.recentUse(list, '🐝', now - 3000);
  list = E.recentUse(list, '🍺', now - 2000);
  list = E.recentUse(list, '🐝', now - 1000);
  assert.deepEqual(E.recentTop(list, now), ['🐝', '🍺'], 'zweimal vor einmal');
  list = E.recentUse(list, '🔥', now);
  assert.deepEqual(E.recentTop(list, now), ['🐝', '🔥', '🍺'], 'gleich oft: das neuere zuerst');
  // Häufig, aber lange her, verliert gegen einmal heute; häufig gestern gewinnt.
  let old = [];
  for (let i = 0; i < 3; i++) old = E.recentUse(old, '🎉', now - 90 * DAY);
  old = E.recentUse(old, '😀', now);
  assert.deepEqual(E.recentTop(old, now), ['😀', '🎉']);
  let busy = [];
  for (let i = 0; i < 5; i++) busy = E.recentUse(busy, '😂', now - DAY);
  busy = E.recentUse(busy, '😀', now);
  assert.deepEqual(E.recentTop(busy, now), ['😂', '😀']);
  // Hautfarbe: gemerkt wird die Grundform (die gewählte Hautfarbe kommt beim Anzeigen dazu).
  const toned = E.recentUse(E.recentUse([], '👍🏽', now), '👍', now + 1);
  assert.deepEqual(E.recentTop(toned, now + 1), ['👍']);
  assert.ok(toned[0][1] > 1.9, 'beide Nutzungen zählen');
  // Höchstens 32 sichtbar, 64 gemerkt.
  let lots = [];
  const all = E.entries();
  for (let i = 0; i < 80; i++) lots = E.recentUse(lots, all[i].emoji, now + i);
  assert.equal(E.recentTop(lots, now + 80).length, 32);
  assert.equal(E.recentTop(lots, now + 80)[0], all[79].emoji);
  assert.equal(lots.length, 64);
  // Kaputtes aus dem Speicher bricht nichts.
  assert.deepEqual(E.recentTop(null, now), []);
  assert.deepEqual(E.recentTop([['🐝', 'x', 1], 'quatsch', ['', 1, 1], ['🍺', 1, now]], now), ['🍺']);
  assert.deepEqual(E.recentTop(JSON.parse(JSON.stringify(list)), now), ['🐝', '🔥', '🍺'], 'übersteht JSON');
});
