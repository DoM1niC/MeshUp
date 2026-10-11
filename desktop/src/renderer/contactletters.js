'use strict';

/*
 * Lange Kontaktlisten nach Anfangsbuchstaben gliedern wie die Kontakte von Android – dieselben Regeln wie ContactLetters.kt
 * in der App (ui/contacts): sortiert nach der Sprache (Groß- und Kleinschreibung und Akzente egal), je Buchstabe ein
 * Abschnitt, Umlaute und Akzente beim Grundbuchstaben (Ä bei A). Namen ohne Buchstaben vorn (Ziffern, Emojis) stehen unter
 * OTHER am Ende. Kurze Listen (unter FROM) bleiben ein Abschnitt ohne Titel.
 *
 * Läuft in der Oberfläche (window.MeshContactLetters) und unter Node (test/contactletters.test.js).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshContactLetters = api;
})(globalThis, () => {
  const FROM = 20;
  const OTHER = '#';
  const LETTER = /\p{L}/u;
  const MARKS = /\p{Mn}+/gu;

  /** Abschnitt des Namens: sein erster Buchstabe ohne Akzent, groß; sonst OTHER. */
  function letter(name) {
    const first = [...String(name ?? '').trim()][0];
    if (!first || !LETTER.test(first)) return OTHER;
    return first.normalize('NFD').replace(MARKS, '').charAt(0).toUpperCase();
  }

  /** items nach nameOf sortiert, wie Menschen in lang es erwarten. */
  function sorted(items, nameOf, lang) {
    const collator = new Intl.Collator(lang, { sensitivity: 'base' });
    return [...items].sort((a, b) => collator.compare(String(nameOf(a)).trim(), String(nameOf(b)).trim()));
  }

  /**
   * items sortiert und ab from Einträgen nach Buchstaben gegliedert: [{ title, items }]. title null heißt ein einziger
   * Abschnitt ohne Titel (kurze Liste); leer bleibt leer.
   */
  function sections(items, nameOf, { from = FROM, lang } = {}) {
    const list = sorted(items, nameOf, lang);
    if (!list.length) return [];
    if (list.length < from) return [{ title: null, items: list }];
    const groups = new Map();
    for (const x of list) {
      const l = letter(nameOf(x));
      if (!groups.has(l)) groups.set(l, []);
      groups.get(l).push(x);
    }
    const other = groups.get(OTHER);
    groups.delete(OTHER);
    const out = [...groups].map(([title, entries]) => ({ title, items: entries }));
    if (other) out.push({ title: OTHER, items: other });
    return out;
  }

  return Object.freeze({ FROM, OTHER, letter, sorted, sections });
});
