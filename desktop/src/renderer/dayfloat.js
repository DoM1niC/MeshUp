'use strict';

/*
 * Schwebendes Datum beim Scrollen durch den Verlauf (wie bei Element X und FloatingDate.kt in der App): oben
 * mittig eine Pille mit dem Tag der obersten sichtbaren Nachricht. Hier die reine Regel, welcher Tag – oder ob
 * gar keiner, weil der Datumstrenner schon dort steht.
 *
 * Läuft in der Oberfläche (window.MeshDayFloat) und unter Node (Tests).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshDayFloat = api;
})(globalThis, () => {
  /** So lange bleibt die Pille nach dem Scrollen stehen, dann blendet sie aus. */
  const LINGER_MS = 1200;
  /** Nach Mausrad, Taste oder Berührung zählt Scrollen so lange als vom Nutzer (sanftes Scrollen läuft nach). */
  const INTENT_MS = 500;

  /**
   * Zeitpunkt des Tages, den die Pille zeigt – der obersten sichtbaren Nachricht –, oder null, wenn sie weg
   * bleibt: Es ist nichts zu sehen, der Datumstrenner dieses Tages steht schon oben (auch unter einem Eintrag
   * ohne Tag wie „Ältere Nachrichten werden geladen …“), oder ein Trenner reicht in den Streifen band unter dem
   * oberen Rand – dort läge die Pille halb über ihm.
   *
   * items: Einträge der Liste mit { top, height, time, separator } – top in Pixeln vom oberen Rand der Liste
   * (negativ: oben angeschnitten), time null bei Einträgen ohne Tag; viewport: Höhe der Liste.
   */
  function pick(items, viewport, band) {
    const visible = items.filter((it) => it.top + it.height > 0 && it.top < viewport).sort((a, b) => a.top - b.top);
    const first = visible.find((it) => it.time != null);
    if (!first || first.separator) return null;
    if (visible.some((it) => it.separator && it.top < band)) return null;
    return first.time;
  }

  return { LINGER_MS, INTENT_MS, pick };
});
