'use strict';

/*
 * Suche in der Mitgliederliste der Gruppeninfo (MeshUp-Gruppen und Netz-Gruppen) – dieselben Regeln wie MemberSearch.kt in
 * der App (app/…/meshup/util); beide prüfen dieselben Fälle (app/src/test/resources/member_search_cases.json). Ab MIN_MEMBERS
 * Mitgliedern steht oben ein Suchfeld „Mitglieder suchen“.
 *
 * Gesucht wird live in Name und Kennung bzw. Nummer jedes Mitglieds: ohne Groß/Klein und ohne Akzente („jose“ findet
 * „José“, „strasse“ findet „Straße“). Besteht die Suche nur aus Ziffern und Zeichen einer Telefonnummer (mindestens drei
 * Ziffern), zählen nur die Ziffern. Die Reihenfolge der Liste bleibt (Admins zuerst).
 *
 * Läuft in der Oberfläche (window.MeshMemberSearch) und unter Node (test/membersearch.test.js).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshMemberSearch = api;
})(globalThis, () => {
  const MIN_MEMBERS = 15;
  const MARKS = /\p{Mn}+/gu;
  const NUMBER = /^[0-9+()./\-\s]+$/u;

  /** Gibt es bei count Mitgliedern ein Suchfeld? */
  function shows(count) {
    return count >= MIN_MEMBERS;
  }

  /** Text zum Vergleichen: ohne Akzente, klein, „ß“ wie „ss“. */
  function normalize(text) {
    return String(text).normalize('NFD').replace(MARKS, '').toLowerCase().replaceAll('ß', 'ss');
  }

  const digitsOf = (s) => s.replace(/\D/gu, '');

  /** Passt ein Mitglied mit diesen Texten (Name, Kennungen, Nummern; null wird übersprungen) zur Suche? */
  function matches(query, texts) {
    const q = normalize(query ?? '').trim();
    if (!q) return true;
    const digits = digitsOf(q);
    const number = digits.length >= 3 && NUMBER.test(q);
    return (texts || []).some((t) => {
      if (t == null || t === '') return false;
      const n = normalize(t);
      return n.includes(q) || (number && digitsOf(String(t)).includes(digits));
    });
  }

  /** Die Mitglieder aus items, die zur Suche passen – in ihrer Reihenfolge; leere Suche = alle. */
  function filter(items, query, textsOf) {
    if (!String(query ?? '').trim()) return items;
    return items.filter((x) => matches(query, textsOf(x)));
  }

  return Object.freeze({ MIN_MEMBERS, shows, normalize, matches, filter });
});
