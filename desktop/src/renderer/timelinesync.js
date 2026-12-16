'use strict';

/*
 * Selbstheilung des offenen Verlaufs: Die Chatliste und der Verlauf des offenen Chats kommen vom Handy auf getrennten Wegen
 * (Ereignisse „chats“ und „messages“). Beobachtet das Handy den offenen Chat nicht mehr (Anfragen überholten sich, die
 * Beobachtung brach ab …), läuft die Chatliste weiter, der Verlauf aber steht still – eine eben geschriebene Nachricht behielt
 * ihre Uhr, neue kamen nur noch in der Chatliste an.
 *
 *   behind(chat, msgs)  → ID der letzten Nachricht laut Chatliste, wenn sie im geladenen Verlauf fehlt und neuer ist als alles
 *                         darin; sonst null. Dann öffnet die Oberfläche den Chat am Handy kurz darauf neu (app.js), falls bis
 *                         dahin kein „messages“ sie gebracht hat.
 *
 * Ohne lastId (ältere Handys) und wenn die letzte Nachricht in einem Thread steht (nicht in der Haupt-Timeline), nie.
 *
 * Läuft in der Oberfläche (window.MeshTimelineSync) und unter Node (test/timelinesync.test.js).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshTimelineSync = api;
})(globalThis, () => {
  /** So lange darf ein „messages“ nach der Chatliste brauchen, bevor der Chat neu geöffnet wird. */
  const GRACE_MS = 4000;

  const isPending = (m) => String(m?.id).startsWith('pending-');

  function behind(chat, msgs) {
    const lastId = chat?.lastId;
    if (typeof lastId !== 'string' || !lastId) return null;
    // Letzte Nachricht in einem Thread (Stufe 36): Die Haupt-Timeline zeigt nur dessen Wurzel.
    if (typeof chat.lastThread === 'string' && chat.lastThread) return null;
    let newest = 0;
    for (const m of msgs || []) {
      if (!m || isPending(m)) continue;
      if (m.id === lastId) return null;
      newest = Math.max(newest, Number(m.time) || 0);
    }
    // Hat der Verlauf schon gleich Altes bzw. Neueres, hinkt eher die Chatliste hinterher (oder die Nachricht steht hier gar
    // nicht, etwa „für mich gelöscht“) – kein Grund, neu zu laden.
    return (Number(chat.lastTime) || 0) > newest ? lastId : null;
  }

  return Object.freeze({ behind, GRACE_MS });
});
