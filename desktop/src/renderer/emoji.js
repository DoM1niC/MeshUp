'use strict';

/*
 * Emojis suchen und vorschlagen – die Logik hinter der Emoji-Auswahl und den „:“-Vorschlägen im Eingabefeld
 * (emojipicker.js), ohne DOM. Daten aus emojidata.js (tools/build-emoji.js, emojibase-data mit CLDR-Namen).
 *
 *   search('bee', { recent })    → [{ entry, code }] – exakter Kurzcode vorn, dann Präfix, dann Namen/Begriffe
 *   colonQuery('Hallo :bee', 10) → { start: 6, end: 10, query: 'bee' } – nicht in URLs (https://) oder Uhrzeiten (12:30)
 *   closedCode('Hallo :bee:', 11)→ { start: 6, end: 11, entry } – „:bee:“ wird sofort zu 🐝
 *   recentUse(list, '🐝', now) / recentTop(list, now) – „Zuletzt verwendet“ nach Häufigkeit und Aktualität
 *   supportedVersion()           → höchste Emoji-Version, die die Schrift des Systems in Farbe darstellt
 *
 * Läuft in der Oberfläche (window.MeshEmoji) und unter Node (test/emoji.test.js).
 */
(function (root, factory) {
  // Die Daten erst beim Gebrauch: Im Browser kommen sie nachgeladen (lazy.js, „emoji“), am Computer stehen sie schon da.
  const api = factory(typeof module === 'object' && module.exports ? () => require('./emojidata') : () => root.MeshEmojiData);
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshEmoji = api;
})(globalThis, (data) => {
  /** Emoji-Daten (emojidata.js) oder null, solange sie noch nicht da sind. */
  const DATA_NONE = { emojis: [], groups: [] };
  let DATA = null;
  const dataNow = () => (DATA ??= data() || null) || DATA_NONE;
  /** Zeichen in Kurzcodes (:+1:, :-1:, :flag-de:, :lady_beetle:). */
  const CODE_CHAR = '[\\p{L}\\p{N}_+\\-]';
  /**
   * Vor dem „:“ nur Anfang, Leerraum, öffnende Klammer/Anführung oder ein Emoji (:bee::bee: hintereinander) –
   * nicht in https://, 12:30 oder Wort:Wort.
   */
  const BEFORE = '(?<=^|[\\s(\\[{"\'„“‚‘«‹»›<>\\uFE0F\\u200D\\u20E3]|\\p{Extended_Pictographic}|\\p{Emoji_Modifier}|\\p{Regional_Indicator}|[\\u{E0020}-\\u{E007F}])';
  const OPEN_QUERY = new RegExp(`${BEFORE}:(${CODE_CHAR}{2,40})$`, 'u');
  const CLOSED = new RegExp(`${BEFORE}:(${CODE_CHAR}{1,40}):$`, 'u');
  const AFTER = new RegExp(`^${CODE_CHAR}*:?`, 'u');
  const HAS_WORD = /[\p{L}\p{N}]/u;
  const TONES = 5;
  /** Höchster Rang, bei dem der Treffer mit dem Getippten beginnt (Kurzcode, Teil eines Kurzcodes, Wort im Namen). */
  const PREFIX_TIER = 3;
  const MAX_RECENT = 32;
  const KEEP_RECENT = 64;
  /** Halbwertszeit von „Zuletzt verwendet“: Einmal heute zählt so viel wie zweimal vor zwei Wochen. */
  const HALF_LIFE = 14 * 24 * 3600 * 1000;

  /** Klein, ohne Akzente: „Bär“ findet man auch mit „bar“, „Käfer“ mit „kafer“ (wie die CLDR-Kurzcodes). */
  const fold = (s) =>
    String(s)
      .toLowerCase()
      .normalize('NFD')
      .replace(/\p{M}/gu, '')
      .replace(/ß/g, 'ss');
  const words = (s) => fold(s).split(/[^\p{L}\p{N}+\-]+/u).filter(Boolean);
  /** CLDR-Kurzcode aus dem Namen wie bei emojibase: „Daumen hoch“ → daumen_hoch, „flag: Germany“ → flag_germany. */
  const cldrCode = (name) =>
    fold(name)
      .replace(/[^\p{L}\p{N}]+/gu, '_')
      .replace(/^_+|_+$/g, '');

  let index = null;

  /** Einträge aus den Daten, einmal beim ersten Gebrauch aufbereitet (ohne Daten leer – und noch nicht gemerkt). */
  function entries() {
    if (index) return index;
    const DATA = dataNow();
    const list = [];
    const byEmoji = new Map();
    for (const [i, row] of (DATA.emojis || []).entries()) {
      const [emoji, group, version, en, de, codes = '', tagsEn = '', tagsDe = '', skins = '', skinVersion = 0] = row;
      const own = codes ? codes.split(' ') : [];
      const derived = [en, de].filter(Boolean).map(cldrCode).filter(Boolean);
      const entry = {
        emoji,
        group: DATA.groups[group],
        version,
        en,
        de,
        i,
        codes: [...new Set([...own, ...derived])],
        names: [...new Set([...words(en), ...words(de)])],
        tags: [...new Set([...words(tagsEn), ...words(tagsDe)])],
        skins: skins ? skins.split(' ') : null,
        skinVersion: skinVersion || version,
      };
      entry.parts = [...new Set(entry.codes.flatMap((c) => c.split(/[_-]/)).filter(Boolean))];
      list.push(entry);
      byEmoji.set(emoji, entry);
      if (entry.skins) for (const s of entry.skins) byEmoji.set(s, entry);
    }
    const built = { list, byEmoji, byCode: new Map() };
    for (const e of list) for (const c of e.codes) if (!built.byCode.has(c)) built.byCode.set(c, e);
    if (list.length) index = built;
    return built;
  }

  /** Eintrag zu einem Emoji – auch zu einer Variante mit Hautfarbe oder mit/ohne U+FE0F. */
  function find(emoji) {
    const { byEmoji } = entries();
    return byEmoji.get(emoji) || byEmoji.get(String(emoji).replace(/️/g, '')) || byEmoji.get(`${emoji}️`) || null;
  }

  /** Eintrag zu einem Kurzcode ohne Doppelpunkte (Groß/klein egal). */
  const byCode = (code) => entries().byCode.get(fold(code)) || null;

  const visible = (entry, maxVersion) => entry.version <= maxVersion;

  /** Emoji mit Hautfarbe tone (1–5, 0 = gelb); kennt die Schrift die Variante nicht, das gelbe. */
  function withSkin(entry, tone, maxVersion = Infinity) {
    if (!entry.skins || !(tone >= 1 && tone <= TONES) || entry.skinVersion > maxVersion) return entry.emoji;
    return entry.skins[tone - 1];
  }

  /** Name in der Sprache der Oberfläche, vorn groß: „Biene“, „Thumbs up“. */
  function label(entry, lang = 'en') {
    const name = (lang === 'de' && entry.de) || entry.en;
    return name.charAt(0).toUpperCase() + name.slice(1);
  }

  /** Gruppen in der Reihenfolge der Leiste mit ihren Emojis (nur, was die Schrift darstellen kann). */
  function groups(maxVersion = Infinity) {
    const DATA = dataNow();
    const out = DATA.groups.map((key) => ({ key, items: [] }));
    for (const e of entries().list) if (visible(e, maxVersion)) out[DATA.groups.indexOf(e.group)].items.push(e);
    return out;
  }

  /**
   * Rang eines Eintrags zur Suche q (gefaltet): 0 exakter Kurzcode, 1 Kurzcode beginnt so, 2 ein Teil eines
   * Kurzcodes (lady_beetle bei „bee“), 3 ein Wort im Namen, 4 ein Suchbegriff, 5 irgendwo im Namen oder Kurzcode
   * (ab 4 Zeichen, für zusammengesetzte Wörter wie „Marienkäfer“ – kürzer fände „bee“ auch die Beerdigung).
   * Mehrere Wörter: jedes muss passen. null = passt nicht.
   */
  function rank(entry, q, tokens) {
    let code = null;
    if (tokens.length === 1) {
      for (const c of entry.codes) {
        if (c === q) return { tier: 0, code: c, len: c.length };
        if (c.startsWith(q) && (!code || c.length < code.length)) code = c;
      }
      if (code) return { tier: 1, code, len: code.length };
      for (const c of entry.codes) if (c.split(/[_-]/).some((p) => p.startsWith(q))) return { tier: 2, code: c, len: c.length };
      if (entry.names.some((w) => w.startsWith(q))) return { tier: 3, code: null, len: 0 };
      if (entry.tags.some((w) => w.startsWith(q))) return { tier: 4, code: null, len: 0 };
      if (q.length >= 4) {
        const c = entry.codes.find((x) => x.includes(q));
        if (c || entry.names.some((w) => w.includes(q))) return { tier: 5, code: c || null, len: 0 };
      }
      return null;
    }
    // Mehrere Wörter („red heart“, „daumen hoch“): als Kurzcode oder jedes Wort für sich.
    const joined = tokens.join('_');
    for (const c of entry.codes) {
      if (c === joined) return { tier: 0, code: c, len: c.length };
      if (c.startsWith(joined) && (!code || c.length < code.length)) code = c;
    }
    if (code) return { tier: 1, code, len: code.length };
    let tier = 3;
    for (const tk of tokens) {
      if (entry.names.some((w) => w.startsWith(tk))) continue;
      if (entry.tags.some((w) => w.startsWith(tk)) || entry.parts.some((p) => p.startsWith(tk))) tier = 4;
      else return null;
    }
    return { tier, code: null, len: 0 };
  }

  /**
   * Emojis zur Suche query (Name, Kurzcode oder Suchbegriff, englisch oder deutsch), bestes zuerst. Innerhalb
   * gleich guter Treffer liegen zuletzt verwendete vorn (recent: Liste aus recentUse, häufig + kürzlich zuerst),
   * dann kürzere Kurzcodes, dann die Reihenfolge von Unicode. code = der passende bzw. bevorzugte Kurzcode, tier = der
   * Rang (siehe rank; bis PREFIX_TIER beginnt ein Kurzcode, ein Teil davon oder ein Wort im Namen mit der Suche).
   */
  function search(query, { recent = [], limit = 50, maxVersion = Infinity, now = Date.now() } = {}) {
    const tokens = words(query);
    if (!tokens.length) return [];
    const q = tokens.length === 1 ? tokens[0] : tokens.join(' ');
    const boost = new Map(recentTop(recent, now, KEEP_RECENT).map((emoji, i) => [find(emoji), i]));
    const hits = [];
    for (const entry of entries().list) {
      if (!visible(entry, maxVersion)) continue;
      const r = rank(entry, q, tokens);
      if (r) hits.push({ entry, code: r.code || entry.codes[0], tier: r.tier, len: r.len, recent: boost.get(entry) ?? Infinity });
    }
    hits.sort((a, b) => a.tier - b.tier || a.recent - b.recent || a.len - b.len || a.entry.i - b.entry.i);
    return hits.slice(0, limit).map(({ entry, code, tier }) => ({ entry, code, tier }));
  }

  /**
   * Angefangener Kurzcode direkt vor dem Cursor: „:“ am Wortanfang und mindestens 2 Zeichen ohne Leerzeichen.
   * end reicht über den Rest des Worts hinter dem Cursor (samt schließendem „:“) – das ersetzt die Auswahl mit.
   */
  function colonQuery(text, caret = text.length) {
    const m = OPEN_QUERY.exec(text.slice(0, caret));
    if (!m || !HAS_WORD.test(m[1])) return null;
    const rest = AFTER.exec(text.slice(caret))[0];
    return { start: m.index, end: caret + rest.length, query: m[1] };
  }

  /** Vollständiger Kurzcode „:bee:“ direkt vor dem Cursor, der zu einem Emoji gehört – sonst null. */
  function closedCode(text, caret = text.length) {
    const m = CLOSED.exec(text.slice(0, caret));
    if (!m) return null;
    const entry = byCode(m[1]);
    return entry ? { start: m.index, end: caret, code: m[1], entry } : null;
  }

  // ---------------------------------------------------------------- Zuletzt verwendet

  const decay = (ms) => Math.pow(0.5, Math.max(0, ms) / HALF_LIFE);
  /** Aktueller Wert eines Eintrags [emoji, punkte, zuletzt]: jede Nutzung +1, mit der Zeit halbiert. */
  const score = (item, now) => item[1] * decay(now - item[2]);

  /** Nur gültige Einträge (aus dem Speicher kann alles kommen). */
  function clean(list) {
    if (!Array.isArray(list)) return [];
    return list.filter((x) => Array.isArray(x) && typeof x[0] === 'string' && x[0] && Number.isFinite(x[1]) && x[1] > 0 && Number.isFinite(x[2]));
  }

  /** Neue Liste nach einer Nutzung von emoji (immer die gelbe Grundform – die Hautfarbe kommt beim Anzeigen dazu). */
  function recentUse(list, emoji, now = Date.now()) {
    const base = find(emoji)?.emoji || emoji;
    const items = clean(list).filter((x) => x[0] !== base);
    const old = clean(list).find((x) => x[0] === base);
    items.push([base, (old ? score(old, now) : 0) + 1, now]);
    items.sort((a, b) => score(b, now) - score(a, now) || b[2] - a[2]);
    return items.slice(0, KEEP_RECENT).map(([e, s, t]) => [e, Math.round(s * 1000) / 1000, t]);
  }

  /** Die zuletzt verwendeten Emojis, häufig und kürzlich zuerst, höchstens n. */
  function recentTop(list, now = Date.now(), n = MAX_RECENT) {
    return clean(list)
      .sort((a, b) => score(b, now) - score(a, now) || b[2] - a[2])
      .slice(0, n)
      .map((x) => x[0]);
  }

  // ---------------------------------------------------------------- Was die Schrift kann

  /**
   * Je Emoji-Version ein neues Emoji: Erscheint es in Farbe und als ein Zeichen, kennt die Schrift die Version.
   * Ältere Systeme (Windows 10 bleibt bei Emoji 12–13, ältere Noto- bzw. Segoe-Schriften) zeigen sonst leere
   * Kästchen oder bei ZWJ-Folgen zwei Emojis nebeneinander.
   */
  const SENTINELS = [
    [11, '🥰'],
    [12, '🥱'],
    [12.1, '🧑‍🦰'],
    [13, '🥲'],
    [13.1, '😶‍🌫️'],
    [14, '🫠'],
    [15, '🫨'],
    [15.1, '🍋‍🟩'],
    [16, '🫩'],
    [17, '🫪'],
  ];
  let supported = null;

  function supportedVersion() {
    if (supported != null) return supported;
    if (typeof document === 'undefined') return (supported = Infinity);
    try {
      // Zwei Felder nebeneinander, jedes doppelt so breit wie das Emoji – nichts ragt ins andere.
      const font = 16;
      const cell = font * 3;
      const canvas = document.createElement('canvas');
      canvas.width = cell * 2;
      canvas.height = cell;
      const ctx = canvas.getContext('2d', { willReadFrequently: true });
      ctx.font = `${font}px ${getComputedStyle(document.body).fontFamily}`;
      ctx.textBaseline = 'middle';
      const ref = ctx.measureText('😀').width;
      const renders = (emoji) => {
        const w = ctx.measureText(emoji).width;
        if (!(w > ref * 0.6 && w < ref * 1.4)) return false;
        // Farb-Emojis ignorieren die Füllfarbe: zweimal in verschiedenen Farben gleich = Farbschrift.
        ctx.clearRect(0, 0, cell * 2, cell);
        ctx.fillStyle = '#f00';
        ctx.fillText(emoji, font / 2, cell / 2);
        ctx.fillStyle = '#00f';
        ctx.fillText(emoji, cell + font / 2, cell / 2);
        const px = ctx.getImageData(0, 0, cell * 2, cell).data;
        let ink = 0;
        for (let y = 0; y < cell; y++) {
          for (let x = 0; x < cell; x++) {
            const a = (y * cell * 2 + x) * 4;
            const b = a + cell * 4;
            for (let k = 0; k < 4; k++) if (Math.abs(px[a + k] - px[b + k]) > 24) return false;
            if (px[a + 3]) ink++;
          }
        }
        return ink > 8;
      };
      if (!(ref > 0) || !renders('😀')) return (supported = Infinity);
      let max = 5;
      for (const [version, emoji] of SENTINELS) {
        if (!renders(emoji)) break;
        max = version;
      }
      supported = max;
    } catch {
      supported = Infinity;
    }
    return supported;
  }

  /** Sind die Daten da (im Browser nachgeladen, lazy.js)? */
  const ready = () => dataNow() !== DATA_NONE;

  return {
    PREFIX_TIER,
    search,
    colonQuery,
    closedCode,
    recentUse,
    recentTop,
    withSkin,
    label,
    groups,
    find,
    byCode,
    entries: () => entries().list,
    supportedVersion,
    fold,
    MAX_RECENT,
    ready,
    get source() {
      return dataNow().source;
    },
  };
});
