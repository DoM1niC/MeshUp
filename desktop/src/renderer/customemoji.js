'use strict';

/*
 * Eigene Emoji der Netze (Stufe 41: Steam-Emoticons, Discord-/Matrix-Emoji) – dieselben Regeln wie CustomEmojis.kt in der App
 * (app/…/meshup/data). Eine Nachricht trägt emojis [{start, length, name, id, animated, w, h}]: Bereich in UTF-16-Einheiten des
 * Rohtexts (wie mentions), dort steht der Kurzname name („:steamhappy:“); id = SHA-256 des Bildes, das „customEmoji“ {emoji: id}
 * liefert. Eine Reaktion trägt image (= id), ihr emoji ist dann der Kurzname.
 *
 *  - clean: nur Bereiche, die zum Text passen (ganz darin, dort genau der Name, gültige id, ohne Überlappung, höchstens MAX).
 *  - shift: Zeigt die Blase Erwähnungen mit anderem Namen (mentions.js display), rücken die Bereiche dahinter mit.
 *  - count: Besteht der Text nur aus Emoji (auch eigenen), wie viele – für die große Anzeige wie Emoji-only.
 *
 * Gezeichnet werden sie in textformat.js (render mit emojis) als <img class="custom-emoji" alt=":name:" title=":name:">; das
 * Bild setzt app.js (fillCustomEmoji). Kopieren, Zitat, Chatliste, Benachrichtigung und Suche nehmen den Text mit „:name:“.
 *
 * Läuft in der Oberfläche (window.MeshCustomEmoji) und unter Node (test/customemoji.test.js).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshCustomEmoji = api;
})(globalThis, () => {
  /** Höchstens so viele je Nachricht (wie die App). */
  const MAX = 100;
  /** Name höchstens (Zeichen, samt Doppelpunkten). */
  const MAX_NAME = 100;
  /** Anfrage ans Handy für das Bild: {emoji: id} → {mime, data}. */
  const REQUEST = 'customEmoji';
  /** So hoch wie die Zeile (in em, wie in der App). */
  const EM = 1.25;
  const ID = /^[0-9a-f]{64}$/;
  /** Steht beim Zählen für ein eigenes Emoji. */
  const PLACEHOLDER = '😀';

  const end = (e) => e.start + e.length;

  const validName = (name) => typeof name === 'string' && name.length > 0 && name.length <= MAX_NAME && !/[\r\n]/.test(name);

  const isId = (id) => typeof id === 'string' && ID.test(id);

  /** Nur brauchbare Bereiche zu text, nach Lage sortiert, ohne Überlappung, höchstens max. */
  function clean(emojis, text, max = MAX) {
    if (!Array.isArray(emojis) || !emojis.length || !text) return [];
    const out = [];
    for (const e of [...emojis].filter(Boolean).sort((a, b) => a.start - b.start)) {
      if (!isId(e.id) || !validName(e.name) || !Number.isInteger(e.start) || !Number.isInteger(e.length)) continue;
      if (e.start < 0 || e.length !== e.name.length || end(e) > text.length || text.slice(e.start, end(e)) !== e.name) continue;
      if (out.length && e.start < end(out[out.length - 1])) continue;
      out.push({ start: e.start, length: e.length, name: e.name, id: e.id, animated: !!e.animated, w: Number(e.w) || 0, h: Number(e.h) || 0 });
      if (out.length >= max) break;
    }
    return out;
  }

  /**
   * Bereiche in einem Text, in dem Erwähnungen anders angezeigt werden: from = Erwähnungen im Rohtext, to = dieselben im
   * angezeigten Text (gleiche Reihenfolge, mentions.js display). Was eine Erwähnung überlappt, fällt weg.
   */
  function shift(emojis, from, to) {
    if (!emojis?.length || !from?.length) return emojis || [];
    if (from.length !== to?.length) return [];
    const out = [];
    for (const e of emojis) {
      if (from.some((m) => m.start < end(e) && e.start < m.start + m.length)) continue;
      let delta = 0;
      from.forEach((m, i) => {
        if (m.start + m.length <= e.start) delta += to[i].length - m.length;
      });
      out.push(delta ? { ...e, start: e.start + delta } : e);
    }
    return out;
  }

  /** Text, in dem jeder Bereich (sortiert, aus clean) zu placeholder wird. */
  function replaced(text, emojis, placeholder = PLACEHOLDER) {
    if (!emojis?.length) return text;
    let out = '';
    let pos = 0;
    for (const e of emojis) {
      if (e.start < pos || end(e) > text.length) continue;
      out += text.slice(pos, e.start) + placeholder;
      pos = end(e);
    }
    return out + text.slice(pos);
  }

  /** Anzahl der Emojis für die große Anzeige (countEmoji: Zählung gewöhnlicher Emojis, etwa emojiCount in app.js). */
  function count(text, emojis, countEmoji) {
    return countEmoji(emojis?.length ? replaced(text || '', emojis) : text);
  }

  /** Breite in em bei EM Höhe – Seitenverhältnis wie das Bild, 1:2 bis 3:1 (unbekannt = quadratisch). */
  function widthEm(e) {
    const ratio = e?.w > 0 && e?.h > 0 ? Math.min(3, Math.max(0.5, e.w / e.h)) : 1;
    return Math.round(EM * ratio * 1000) / 1000;
  }

  return { MAX, MAX_NAME, REQUEST, EM, ID, isId, clean, shift, replaced, count, widthEm };
});
