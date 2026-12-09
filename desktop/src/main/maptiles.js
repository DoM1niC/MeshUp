'use strict';

const fsp = require('node:fs/promises');
const path = require('node:path');

/**
 * Kacheln der Karte (Stufe 24, renderer/map.js) auf der Platte des Computers – wie der Kachel-Speicher des Handys
 * (location.StaticMap): Geholt wird beim Handy („mapTile“, die Oberfläche lädt nichts selbst aus dem Netz), gemerkt
 * [maxAgeMs] lang, was [pruneAfterMs] lang niemand gebraucht hat, räumt der erste Abruf je Start weg. Gleichzeitige
 * Anfragen derselben Kachel gehen nur einmal ans Handy. Ist „Kartenausschnitte laden“ am Handy aus, liefert [get]
 * {off: true} (Fehler MAPS_OFF) – Fehlercodes kämen sonst nicht durch die IPC.
 */
class TileCache {
  /** request(z, x, y) → Antwort des Handys {mime, data} (Base64). */
  constructor(dir, request, { maxAgeMs = 7 * 24 * 3600 * 1000, pruneAfterMs = 30 * 24 * 3600 * 1000, now = () => Date.now() } = {}) {
    this.dir = dir;
    this.request = request;
    this.maxAgeMs = maxAgeMs;
    this.pruneAfterMs = pruneAfterMs;
    this.now = now;
    this.pending = new Map();
    this.pruned = false;
  }

  file(z, x, y) {
    return path.join(this.dir, String(z), String(x), `${y}.png`);
  }

  /** {file} der Kachel bzw. {off: true}; wirft bei ungültiger Kachel und anderen Fehlern des Handys. */
  async get(z, x, y) {
    const [zi, xi, yi] = [z, x, y].map(Number);
    if (![zi, xi, yi].every(Number.isInteger) || zi < 0 || zi > 19 || xi < 0 || yi < 0 || xi >= 2 ** zi || yi >= 2 ** zi) {
      throw Object.assign(new Error('Ungültige Kachel'), { code: 'BAD_REQUEST' });
    }
    if (!this.pruned) {
      this.pruned = true;
      this.prune().catch(() => {});
    }
    const file = this.file(zi, xi, yi);
    if (await this.fresh(file)) return { file };
    const key = `${zi}/${xi}/${yi}`;
    if (!this.pending.has(key)) {
      const p = this.fetch(zi, xi, yi, file).finally(() => this.pending.delete(key));
      this.pending.set(key, p);
    }
    return this.pending.get(key);
  }

  async fetch(z, x, y, file) {
    let r;
    try {
      r = await this.request(z, x, y);
    } catch (e) {
      if (e?.code === 'MAPS_OFF') return { off: true };
      // Handy nicht da: lieber eine alte Kachel als keine.
      if (await exists(file)) return { file };
      throw e;
    }
    const bytes = Buffer.from(String(r?.data || ''), 'base64');
    if (!bytes.length) throw Object.assign(new Error('Leere Kachel'), { code: 'FILE_MISSING' });
    await fsp.mkdir(path.dirname(file), { recursive: true });
    // Erst daneben, dann umbenennen – so liest niemand eine halbe Kachel.
    const tmp = `${file}.${process.pid}.${Math.random().toString(36).slice(2)}.tmp`;
    await fsp.writeFile(tmp, bytes);
    await fsp.rename(tmp, file);
    return { file };
  }

  async fresh(file) {
    try {
      return this.now() - (await fsp.stat(file)).mtimeMs < this.maxAgeMs;
    } catch {
      return false;
    }
  }

  /** Alle Kacheln löschen (abgemeldet, anderes Handy): Welche hier liegen, verrät, wo das bisherige Konto hingesehen hat. */
  async clear() {
    this.pending.clear();
    await fsp.rm(this.dir, { recursive: true, force: true, maxRetries: 3 });
  }

  /** Kacheln, die [pruneAfterMs] lang nicht neu geholt wurden, löschen. */
  async prune() {
    const limit = this.now() - this.pruneAfterMs;
    const walk = async (dir) => {
      let entries;
      try {
        entries = await fsp.readdir(dir, { withFileTypes: true });
      } catch {
        return;
      }
      for (const e of entries) {
        const p = path.join(dir, e.name);
        if (e.isDirectory()) await walk(p);
        else if ((await fsp.stat(p).catch(() => null))?.mtimeMs < limit) await fsp.rm(p, { force: true });
      }
    };
    await walk(this.dir);
  }
}

async function exists(file) {
  try {
    await fsp.access(file);
    return true;
  } catch {
    return false;
  }
}

module.exports = { TileCache };
