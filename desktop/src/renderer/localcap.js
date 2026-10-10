'use strict';

/*
 * Gemerktes je Nachricht im localStorage begrenzen – nachgerechnete Wellenformen („voicewave:<id>“, app.js) und ob ein
 * Video Ton hat („videoaudio:<id>“, video.js). Bisher wuchs beides mit jeder Nachricht, die man je angesehen hat. Jetzt
 * merkt sich ein Verzeichnis („<präfix>#index“) die Reihenfolge; über max gehen die ältesten. Einträge von früher (ohne
 * Verzeichnis) zählen beim ersten Mal mit. Speicher gesperrt oder voll: dann eben nicht gemerkt.
 *
 * Läuft in der Oberfläche (window.MeshLocalCap) und unter Node (test/localcap.test.js).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshLocalCap = api;
})(globalThis, () => {
  const indexes = new WeakMap();

  function indexKey(prefix) {
    return `${prefix}#index`;
  }

  /** Reihenfolge der Kennungen (älteste vorn), einmal je Speicher und Präfix gelesen bzw. aus den Schlüsseln aufgebaut. */
  function index(storage, prefix) {
    let byPrefix = indexes.get(storage);
    if (!byPrefix) indexes.set(storage, (byPrefix = new Map()));
    if (byPrefix.has(prefix)) return byPrefix.get(prefix);
    let ids = null;
    try {
      const saved = JSON.parse(storage.getItem(indexKey(prefix)) || 'null');
      if (Array.isArray(saved)) ids = saved.filter((x) => typeof x === 'string');
    } catch {
      ids = null;
    }
    if (!ids) {
      ids = [];
      try {
        for (let i = 0; i < storage.length; i++) {
          const k = storage.key(i);
          if (k && k.startsWith(prefix) && k !== indexKey(prefix)) ids.push(k.slice(prefix.length));
        }
      } catch {
        // gesperrt
      }
    }
    byPrefix.set(prefix, ids);
    return ids;
  }

  /** Wert unter prefix + id merken; über max die ältesten löschen. */
  function set(storage, prefix, id, value, max) {
    if (!storage) return;
    const ids = index(storage, prefix);
    const at = ids.indexOf(id);
    if (at >= 0) ids.splice(at, 1);
    ids.push(id);
    try {
      while (ids.length > max) storage.removeItem(prefix + ids.shift());
      storage.setItem(prefix + id, value);
      storage.setItem(indexKey(prefix), JSON.stringify(ids));
    } catch {
      // voll oder gesperrt – dann nur für diese Sitzung
    }
  }

  function get(storage, prefix, id) {
    try {
      return storage?.getItem(prefix + id) ?? null;
    } catch {
      return null;
    }
  }

  return Object.freeze({ set, get });
});
