'use strict';

/*
 * Text zum Suchen falten – ohne Groß/Klein, Akzente und Umlautpunkte, „ß“ wie „ss“ (dazu æ, œ, ø, ł, đ, ı): „sud“ findet „Süd“,
 * „fussball“ findet „Fußball“, „strasse“ findet „Straße“ und umgekehrt. Wie util.TextFold der App; genutzt in der Namenssuche
 * der Chatliste (app.js visibleChats) und der Suche in den Communitys (communities.js).
 *
 * find liefert die Stelle im Originaltext – auch wenn ein Zeichen beim Falten länger wird („ß“) oder ein Akzent als eigenes
 * Zeichen dasteht –, damit die Hervorhebung genau den Treffer markiert.
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshTextFold = api;
})(globalThis, () => {
  const SPECIAL = Object.freeze({ ß: 'ss', ẞ: 'ss', æ: 'ae', Æ: 'ae', œ: 'oe', Œ: 'oe', ø: 'o', Ø: 'o', ł: 'l', Ł: 'l', đ: 'd', Đ: 'd', ı: 'i' });
  const MARKS = /\p{Mn}/gu;

  function foldChar(ch) {
    return SPECIAL[ch] ?? ch.toLowerCase().normalize('NFD').replace(MARKS, '');
  }

  /** Gefalteter Text und je gefaltetem Zeichen Anfang und Ende des Originalzeichens. */
  function folded(text) {
    let out = '';
    const starts = [];
    const ends = [];
    let i = 0;
    for (const ch of String(text ?? '')) {
      const f = foldChar(ch);
      // Fällt ein Zeichen weg (zerlegter Akzent), gehört es zum Zeichen davor – die Hervorhebung nimmt es mit.
      if (!f.length && ends.length) ends[ends.length - 1] = i + ch.length;
      for (let k = 0; k < f.length; k++) {
        starts.push(i);
        ends.push(i + ch.length);
      }
      out += f;
      i += ch.length;
    }
    return { text: out, starts, ends };
  }

  /** Der gefaltete Text. */
  function fold(text) {
    return folded(text).text;
  }

  /** Steht query (gefaltet, ohne Rand) in text? Leere Suche passt immer. */
  function includes(text, query) {
    const q = fold(String(query ?? '').trim());
    if (!q) return true;
    return text != null && fold(text).includes(q);
  }

  /** Erster Treffer {start, end} von query in text ab Stelle from des Originaltexts; null = keiner bzw. leere Suche. */
  function find(text, query, from = 0) {
    const q = fold(String(query ?? '').trim());
    const s = String(text ?? '');
    if (!q || !s) return null;
    const f = folded(s);
    let begin = 0;
    while (begin < f.starts.length && f.starts[begin] < from) begin++;
    const at = f.text.indexOf(q, begin);
    if (at < 0) return null;
    return { start: f.starts[at], end: f.ends[at + q.length - 1] };
  }

  /** Alle Treffer von query in text, ohne Überlappung. */
  function findAll(text, query) {
    const out = [];
    let m = find(text, query);
    while (m) {
      out.push(m);
      m = m.end > m.start ? find(text, query, m.end) : null;
    }
    return out;
  }

  /** Teile für h(): text mit den Treffern von query als mark (Klasse cls); ohne Suche bzw. Treffer der Text selbst. */
  function parts(text, query, mark) {
    const s = String(text ?? '');
    const hits = query ? findAll(s, query) : [];
    if (!hits.length) return [s];
    const out = [];
    let at = 0;
    for (const m of hits) {
      if (m.start > at) out.push(s.slice(at, m.start));
      out.push(mark(s.slice(m.start, m.end)));
      at = m.end;
    }
    if (at < s.length) out.push(s.slice(at));
    return out;
  }

  return Object.freeze({ fold, includes, find, findAll, parts });
});
