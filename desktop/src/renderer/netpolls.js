'use strict';

/*
 * Umfrageergebnisse über die Bridge (Funktionsstufe 43, Bridge-Link 1.21 pollresults.v1 – Telegram, wo Stimmen nicht einzeln
 * kommen; DesktopNetPolls.kt am Handy). Das Handy schickt solche Umfragen mit `netResults: true` und, sobald es eins hat, mit
 * `results` = {closed, totalVoters, answers: [{index, voters, chosen}]}; Zahlen, eigene Wahl und `voters` stehen schon in
 * den bekannten Feldern, `recent` ist leer (anonym). Der Computer fragt beim Anzeigen mit {t: "pollResults", message} nach –
 * hier höchstens alle 30 s je Umfrage, das Handy drosselt zusätzlich. Neue Zahlen kommen mit dem Ereignis „messages“.
 * Hier die reine Regel, die Blase baut actions.js (pollEl).
 *
 * Läuft in der Oberfläche (window.MeshNetPolls) und unter Node (Tests).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshNetPolls = api;
})(globalThis, () => {
  /** Anfrage ans Handy (ab Stufe 43, phonecompat.js Funktion `netPollResults`). */
  const REQUEST = 'pollResults';
  /** Beim Anzeigen höchstens so oft je Umfrage (NetPollResults.REFRESH_MS). */
  const REFRESH_MS = 30000;
  /** So viele Umfragen merkt sich der Computer (wann zuletzt gefragt). */
  const MAX_KEPT = 200;

  /** Kommen die Zahlen dieser Umfrage über die Bridge (Wählende ohne Namen)? */
  function isNet(p) {
    return !!p?.netResults;
  }

  /** Im Netz beendet (laut Ergebnis der Bridge)? */
  function closed(p) {
    return !!p?.results?.closed;
  }

  /** Alle, die abgestimmt haben – aus dem Ergebnis, sonst wie bisher `voters`. */
  function total(p) {
    const n = Number(p?.results?.totalVoters ?? p?.voters);
    return Number.isFinite(n) && n > 0 ? Math.floor(n) : 0;
  }

  /** Stimmen einer Antwort in den Abstimmungsdetails: `count` (Stufe 43), sonst die Zahl der Wählenden. */
  function optionCount(o) {
    const n = Number(o?.count);
    return Number.isFinite(n) && n >= 0 ? Math.floor(n) : (o?.voters || []).length;
  }

  /**
   * Nachfragen beim Anzeigen: ask(id) ruft send(id) höchstens alle REFRESH_MS je Umfrage (force: sofort). now() für Tests.
   * Liefert true, wenn gefragt wurde.
   */
  function createAsker(send, now = () => Date.now()) {
    const asked = new Map();
    return function ask(id, force = false) {
      if (!id) return false;
      const t = now();
      const last = asked.get(id);
      if (!force && last != null && t - last < REFRESH_MS && t >= last) return false;
      asked.delete(id);
      asked.set(id, t);
      if (asked.size > MAX_KEPT) asked.delete(asked.keys().next().value);
      send(id, force);
      return true;
    };
  }

  return { REQUEST, REFRESH_MS, MAX_KEPT, isNet, closed, total, optionCount, createAsker };
});
