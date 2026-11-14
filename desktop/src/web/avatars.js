'use strict';

/**
 * Profilbilder im Browser über das Neuladen hinweg (Cache Storage „meshup-web-avatars“, höchstens MAX Bilder, die ältesten
 * gehen zuerst). Die Kennung eines Profilbilds (avatarId) ist sein Dateiname auf dem Handy und trägt dessen Prüfsumme
 * (MediaFiles.saveAvatar) – ein neues Bild hat eine neue Kennung; was hier liegt, ist also nie veraltet. Nur Kennungen
 * dieser Form landen hier. „Abmelden“ löscht den Speicher mit allem anderen (WebStore.wipe: alle „meshup-web…“);
 * Fotos und Dateien bleiben wie bisher nur im Arbeitsspeicher.
 */
const CACHE_NAME = 'meshup-web-avatars';
const MAX = 400;
/** Prüfsumme im Namen: „<besitzer>_<12 hex>.jpg“. */
const HASHED = /_[0-9a-f]{12}\.(jpe?g|png|webp)$/i;

class AvatarStore {
  constructor(storage = globalThis.caches, { max = MAX } = {}) {
    this.storage = storage || null;
    this.max = max;
    this.puts = 0;
    this.opened = null;
  }

  static cacheable(id) {
    return typeof id === 'string' && id.length <= 200 && HASHED.test(id);
  }

  open() {
    if (!this.storage) return Promise.resolve(null);
    this.opened ??= Promise.resolve()
      .then(() => this.storage.open(CACHE_NAME))
      .catch(() => null);
    return this.opened;
  }

  key(id) {
    return `avatars/${encodeURIComponent(id)}`;
  }

  /** Gemerktes Bild (Blob) oder null. */
  async get(id) {
    if (!AvatarStore.cacheable(id)) return null;
    try {
      const cache = await this.open();
      const hit = await cache?.match(this.key(id));
      return hit ? await hit.blob() : null;
    } catch {
      return null;
    }
  }

  /** Alle gemerkten Profilbilder löschen (anderes Handy gekoppelt): Sie gehören zum bisherigen Konto. */
  async clear() {
    this.opened = null;
    this.puts = 0;
    try {
      await this.storage?.delete(CACHE_NAME);
    } catch {
      // gesperrt – dann eben nicht
    }
  }

  async put(id, blob) {
    if (!AvatarStore.cacheable(id) || !blob) return;
    try {
      const cache = await this.open();
      if (!cache) return;
      await cache.put(this.key(id), new Response(blob, { headers: { 'Content-Type': blob.type || 'image/jpeg' } }));
      // Nicht bei jedem Bild alle Einträge zählen.
      if (++this.puts % 20 !== 1) return;
      const keys = await cache.keys();
      for (const request of keys.slice(0, Math.max(0, keys.length - this.max))) await cache.delete(request);
    } catch {
      // voll oder gesperrt – dann eben nur im Speicher
    }
  }
}

module.exports = { AvatarStore, CACHE_NAME, MAX };
