'use strict';

/**
 * Erzeugt src/renderer/emojidata.js – die Emoji-Daten für die Auswahl und die „:“-Vorschläge am Computer und im
 * Browser – aus emojibase-data (MIT, https://emojibase.dev, devDependency):
 *
 *   node tools/build-emoji.js            → src/renderer/emojidata.js (eingecheckt; nur nach einem Update neu bauen)
 *   node tools/build-emoji.js --check    → nur prüfen, ob die Datei zum installierten emojibase-data passt
 *
 * Je Emoji eine Zeile [emoji, gruppe, version, name_en, name_de, kurzcodes, begriffe_en, begriffe_de, hautfarben?,
 * version_hautfarben?] – alles, was nicht gebraucht wird (Unicode-Namen, Reihenfolge, Text-Varianten, Untergruppen,
 * gemischte Hautfarben), bleibt draußen:
 *  - emoji in der vollqualifizierten Form wie emoji-test.txt: emojibase hängt auch an 👍 ein U+FE0F an, das fliegt
 *    raus, sonst wäre 👍 aus der Auswahl nicht dasselbe wie 👍 aus den schnellen Reaktionen,
 *  - gruppe wie bei WhatsApp (GROUPS): Smileys und Menschen zusammen, Aktivitäten vor Reisen; ohne Komponenten
 *    (Hautfarben, Haare für sich) und einzelne Regionalbuchstaben,
 *  - version = Emoji-Version, 0 für alles vor 11.0 (das kennt jede Schrift; ab 11.0 prüft emoji.js, was die
 *    Schrift des Systems darstellen kann),
 *  - Namen nach CLDR (englisch und deutsch), Kurzcodes wie Slack (iamcal), GitHub und emojibase, der erste ist der
 *    bevorzugte (mit Buchstaben, Flaggen als flag_xx); die CLDR-Kurzcodes (thumbs_up, daumen_hoch) leitet emoji.js
 *    aus den Namen ab,
 *  - Suchbegriffe (CLDR-Annotationen) englisch und deutsch, nur Wörter, die nicht schon im Namen stehen,
 *  - hautfarben = die fünf Varianten mit einer Hautfarbe (hell … dunkel), durch Leerzeichen getrennt.
 */
const fs = require('node:fs');
const path = require('node:path');

const ROOT = path.join(__dirname, '..');
const OUT = path.join(ROOT, 'src', 'renderer', 'emojidata.js');
const DATA = path.dirname(require.resolve('emojibase-data/package.json'));
const PKG = require(path.join(DATA, 'package.json'));

/** Höchste Emoji-Version in den Daten; was die Schrift nicht kennt, blendet emoji.js zur Laufzeit aus. */
const MAX_VERSION = 17;

/** Unsere Gruppen (Reihenfolge der Leiste) ← Gruppen von emojibase (Unicode). */
const GROUPS = ['people', 'nature', 'food', 'activity', 'travel', 'objects', 'symbols', 'flags'];
const FROM_EMOJIBASE = {
  'smileys-emotion': 'people',
  'people-body': 'people',
  'animals-nature': 'nature',
  'food-drink': 'food',
  activities: 'activity',
  'travel-places': 'travel',
  objects: 'objects',
  symbols: 'symbols',
  flags: 'flags',
};

const PRESENTATION = /\p{Emoji_Presentation}/u;

/** Für die Namen und Suchbegriffe aus dem CLDR (emojibase-data übernimmt sie von dort). */
const UNICODE_LICENSE = `Namen und Suchbegriffe: Unicode CLDR (https://cldr.unicode.org), Unicode License v3:

UNICODE LICENSE V3

COPYRIGHT AND PERMISSION NOTICE

Copyright © 1991-2025 Unicode, Inc.

NOTICE TO USER: Carefully read the following legal agreement. BY
DOWNLOADING, INSTALLING, COPYING OR OTHERWISE USING DATA FILES, AND/OR
SOFTWARE, YOU UNEQUIVOCALLY ACCEPT, AND AGREE TO BE BOUND BY, ALL OF THE
TERMS AND CONDITIONS OF THIS AGREEMENT. IF YOU DO NOT AGREE, DO NOT
DOWNLOAD, INSTALL, COPY, DISTRIBUTE OR USE THE DATA FILES OR SOFTWARE.

Permission is hereby granted, free of charge, to any person obtaining a
copy of data files and any associated documentation (the "Data Files") or
software and any associated documentation (the "Software") to deal in the
Data Files or Software without restriction, including without limitation
the rights to use, copy, modify, merge, publish, distribute, and/or sell
copies of the Data Files or Software, and to permit persons to whom the
Data Files or Software are furnished to do so, provided that either (a)
this copyright and permission notice appear with all copies of the Data
Files or Software, or (b) this copyright and permission notice appear in
associated Documentation.

THE DATA FILES AND SOFTWARE ARE PROVIDED "AS IS", WITHOUT WARRANTY OF ANY
KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF
MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT OF
THIRD PARTY RIGHTS.

IN NO EVENT SHALL THE COPYRIGHT HOLDER OR HOLDERS INCLUDED IN THIS NOTICE
BE LIABLE FOR ANY CLAIM, OR ANY SPECIAL INDIRECT OR CONSEQUENTIAL DAMAGES,
OR ANY DAMAGES WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS,
WHETHER IN AN ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION,
ARISING OUT OF OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THE DATA
FILES OR SOFTWARE.

Except as contained in this notice, the name of a copyright holder shall
not be used in advertising or otherwise to promote the sale, use or other
dealings in these Data Files or Software without prior written
authorization of the copyright holder.`;

/** Vollqualifiziert wie emoji-test.txt: kein U+FE0F hinter Zeichen, die ohnehin als Emoji erscheinen. */
function qualified(emoji) {
  const cps = [...emoji];
  return cps.filter((c, i) => !(c === '️' && i > 0 && PRESENTATION.test(cps[i - 1]))).join('');
}

const load = (file) => JSON.parse(fs.readFileSync(path.join(DATA, file), 'utf8'));
const list = (v) => (v == null ? [] : Array.isArray(v) ? v : [v]);
/** Wörter eines Namens bzw. Begriffs, klein, ohne Satzzeichen (wie words() in emoji.js). */
const words = (s) => String(s).toLowerCase().split(/[^\p{L}\p{N}+\-]+/u).filter(Boolean);

function build() {
  const en = load('en/data.json');
  const de = new Map(load('de/data.json').map((e) => [e.hexcode, e]));
  const groupKeys = load('meta/groups.json').groups;
  const sets = ['iamcal', 'github', 'emojibase'].map((name) => load(`en/shortcodes/${name}.json`));

  const rows = [];
  const counts = Object.fromEntries(GROUPS.map((g) => [g, 0]));
  let skipped = 0;
  for (const e of en) {
    const group = FROM_EMOJIBASE[groupKeys[e.group]];
    if (group === undefined || e.version > MAX_VERSION) {
      skipped++;
      continue;
    }
    const d = de.get(e.hexcode);
    let codes = [...new Set(sets.flatMap((s) => list(s[e.hexcode])))];
    // Bevorzugt: mit Buchstaben (thumbsup statt +1), Flaggen als flag_de statt de.
    const preferred = (group === 'flags' && codes.find((c) => /^flag_[a-z]{2}$/.test(c))) || codes.find((c) => /\p{L}/u.test(c)) || codes[0];
    if (preferred) codes = [preferred, ...codes.filter((c) => c !== preferred)];
    const nameEn = e.label;
    const nameDe = d?.label || '';
    const inEn = new Set([...words(nameEn), ...codes.flatMap((c) => c.split('_'))]);
    const tagsEn = [...new Set(list(e.tags).flatMap(words))].filter((w) => !inEn.has(w));
    const inDe = new Set([...inEn, ...tagsEn, ...words(nameDe)]);
    const tagsDe = [...new Set(list(d?.tags).flatMap(words))].filter((w) => !inDe.has(w));
    const version = e.version >= 11 ? e.version : 0;
    const row = [qualified(e.emoji), GROUPS.indexOf(group), version, nameEn, nameDe, codes.join(' '), tagsEn.join(' '), tagsDe.join(' ')];
    const skins = list(e.skins).filter((s) => typeof s.tone === 'number');
    if (skins.length === 5) {
      skins.sort((a, b) => a.tone - b.tone);
      row.push(skins.map((s) => qualified(s.emoji)).join(' '));
      const skinVersion = Math.max(...skins.map((s) => s.version));
      if (skinVersion > e.version && skinVersion >= 11) row.push(skinVersion);
    } else if (skins.length) {
      throw new Error(`${e.hexcode}: ${skins.length} Hautfarben statt 5`);
    }
    // Leere Felder am Ende weglassen.
    while (row.length > 5 && row.at(-1) === '') row.pop();
    rows.push({ order: e.order, row });
    counts[group]++;
  }
  rows.sort((a, b) => a.order - b.order);

  // Die Lizenzhinweise reisen mit den Daten (MIT verlangt das in jeder Kopie; im Browser steht die Datei in app.js).
  const license = fs.readFileSync(path.join(DATA, 'LICENSE'), 'utf8').trim();
  const header =
    `/*! Erzeugt von tools/build-emoji.js aus emojibase-data ${PKG.version} (https://emojibase.dev) mit Namen und\n` +
    ` * Suchbegriffen aus dem Unicode CLDR – nicht von Hand ändern. Aufbau: siehe tools/build-emoji.js.\n *\n` +
    `${['Daten und Kurzcodes: emojibase-data, MIT License:', '', ...license.split('\n'), '', ...UNICODE_LICENSE.split('\n')].map((l) => ` *${l ? ` ${l}` : ''}`).join('\n')}\n */\n`;
  const body =
    `(function (root, data) {\n` +
    `  if (typeof module === 'object' && module.exports) module.exports = data;\n` +
    `  else root.MeshEmojiData = data;\n` +
    `})(globalThis, {\n` +
    `  source: ${JSON.stringify(`emojibase-data ${PKG.version}`)},\n` +
    `  groups: ${JSON.stringify(GROUPS)},\n` +
    `  emojis: [\n${rows.map((r) => `    ${JSON.stringify(r.row)},`).join('\n')}\n  ],\n` +
    `});\n`;
  return { text: `${header}'use strict';\n${body}`, rows: rows.length, counts, skipped };
}

if (require.main === module) {
  const r = build();
  const kib = (n) => `${(n / 1024).toFixed(1)} KiB`;
  const size = Buffer.byteLength(r.text);
  if (process.argv.includes('--check')) {
    const same = fs.existsSync(OUT) && fs.readFileSync(OUT, 'utf8') === r.text;
    console.log(same ? `emojidata.js passt zu emojibase-data ${PKG.version}` : `emojidata.js veraltet – node tools/build-emoji.js`);
    process.exit(same ? 0 : 1);
  }
  fs.writeFileSync(OUT, r.text);
  const gz = require('node:zlib').gzipSync(r.text).length;
  console.log(`${path.relative(process.cwd(), OUT)}: ${r.rows} Emojis (${Object.entries(r.counts).map(([g, n]) => `${g} ${n}`).join(', ')}; ${r.skipped} übersprungen), ${kib(size)}, gzip ${kib(gz)}`);
}

module.exports = { build, qualified, GROUPS };
