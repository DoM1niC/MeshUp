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

  return Object.freeze({ chats, messages });
});
