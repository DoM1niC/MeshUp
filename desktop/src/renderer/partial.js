'use strict';

/*
 * Teil-Updates vom Handy (Stufe 28, DesktopDiff.kt) in den Stand der Oberfläche einarbeiten:
 *
 *   chats(current, changed, order)       → ganze Chatliste in der Reihenfolge order; null, wenn ein Chat fehlt (dann fragt
 *                                           die Oberfläche die ganze Liste an)
 *   messages(current, changed, removed, stillPending)
 *                                         → Verlauf mit ersetzten bzw. neu einsortierten Nachrichten, ohne die entfernten;
 *                                           eben geschriebene, die das Handy noch nicht kennt, bleiben unten (stillPending
 *                                           aus delivery.js)
 *   latest(current, page, stillPending)   → neueste Seite vom Handy (ganze Liste statt Teil-Update, Antwort auf „open“) in
 *                                           den geladenen Verlauf – ohne Lücke zwischen Altem und Neuem
 *
 * Läuft in der Oberfläche (window.MeshPartial) und unter Node (test/partial.test.js).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshPartial = api;
})(globalThis, () => {
  function chats(current, changed, order) {
    if (!Array.isArray(order)) return null;
    const byId = new Map((current || []).map((c) => [c.id, c]));
    for (const c of changed || []) if (c && typeof c.id === 'string') byId.set(c.id, c);
    const out = [];
    for (const id of order) {
      const c = byId.get(id);
      if (!c) return null;
      out.push(c);
    }
    return out;
  }

  const isPending = (m) => String(m.id).startsWith('pending-');

  function messages(current, changed, removed = [], stillPending = () => []) {
    const list = current || [];
    const incoming = (changed || []).filter((m) => m && typeof m.id === 'string');
    const pending = stillPending(list, incoming);
    const gone = new Set(removed || []);
    const fresh = new Map(incoming.map((m) => [m.id, m]));
    const kept = [];
    for (const m of list) {
      if (isPending(m) || gone.has(m.id)) continue;
      const next = fresh.get(m.id);
      if (next) {
        kept.push(next);
        fresh.delete(m.id);
      } else {
        kept.push(m);
      }
    }
    const added = [...fresh.values()];
    let out = kept;
    if (added.length) {
      out = [...kept, ...added];
      // Meist kommen neue ganz unten an; sonst nach der Zeit einsortieren (stabil – Gleichzeitige bleiben in ihrer Folge).
      const last = kept.length ? kept[kept.length - 1].time || 0 : -Infinity;
      if (added.some((m) => (m.time || 0) < last) || added.some((m, i) => i > 0 && (m.time || 0) < (added[i - 1].time || 0))) {
        out = out.map((m, i) => [m, i]).sort((a, b) => (a[0].time || 0) - (b[0].time || 0) || a[1] - b[1]).map(([m]) => m);
      }
    }
    return [...out, ...pending];
  }

  /**
   * Die neueste Seite vom Handy (page: die neuesten n Nachrichten, älteste zuerst) in den geladenen Verlauf einsortieren:
   * Älteres bleibt davor stehen – aber nur, wenn es an die Seite anschließt (eine seiner Nachrichten steht in ihr oder es
   * reicht bis in ihre Zeit). Sonst fehlen dazwischen Nachrichten, die hier nie ankamen (viele neue, während der Chat nicht
   * offen bzw. das Handy nicht verbunden war): Dann gilt nur die Seite, und „Ältere laden“ holt den Rest lückenlos – vorher
   * stand das Alte direkt über dem Neuen, und was dazwischen lag, kam nie.
   * → {msgs, joined}; joined = false: Der bisherige Verlauf wurde verworfen.
   */
  function latest(current, page, stillPending = () => []) {
    const list = current || [];
    const incoming = page || [];
    const pending = stillPending(list, incoming);
    if (!incoming.length) return { msgs: pending, joined: true };
    const from = incoming[0].time;
    const ids = new Set(incoming.map((m) => m.id));
    const loaded = list.filter((m) => !isPending(m));
    const joined = !loaded.length || loaded.some((m) => ids.has(m.id) || m.time >= from);
    const older = joined ? loaded.filter((m) => m.time <= from && !ids.has(m.id)) : [];
    return { msgs: [...older, ...incoming, ...pending], joined };
  }

  return Object.freeze({ chats, messages, latest });
});
