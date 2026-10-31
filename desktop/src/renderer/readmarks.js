'use strict';

/*
 * Wer in einer Matrix-Gruppe bis wohin gelesen hat – wie bei Element und ReadMarks.kt in der App: unter der Nachricht, bis zu
 * der jemand gelesen hat, rechts die kleinen Profilbilder, dahinter „+N“; ein Klick zeigt „Gelesen von N Personen“. Das Handy
 * schickt die Leser als `readers` = [{key, name, avatarId, at}] an der Nachricht (networks.NetReadMarks, ohne neue Stufe).
 * Hier die reine Regel – welche Leser an einem Eintrag stehen und wie viele Bilder –, die Zeile baut app.js.
 *
 * Läuft in der Oberfläche (window.MeshReadMarks) und unter Node (Tests).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshReadMarks = api;
})(globalThis, () => {
  /** Höchstens so viele Profilbilder an einer Nachricht, dahinter „+N“ (NetReadMarks.MAX_FACES). */
  const MAX_FACES = 4;

  /** Leser eines Eintrags – beim Album die aller Teile: jeder nur einmal (sein neuester Stand), zuletzt gelesen zuerst. */
  function of(messages) {
    const byKey = new Map();
    for (const m of messages) {
      for (const r of m?.readers || []) {
        if (!r?.key) continue;
        const known = byKey.get(r.key);
        if (!known || (r.at || 0) > (known.at || 0)) byKey.set(r.key, r);
      }
    }
    return [...byKey.values()].sort((a, b) => (b.at || 0) - (a.at || 0));
  }

  /** Wie viele Leser hinter den Profilbildern als „+N“ stehen (0 = keiner). */
  function overflow(count) {
    return Math.max(0, count - MAX_FACES);
  }

  return { MAX_FACES, of, overflow };
});
