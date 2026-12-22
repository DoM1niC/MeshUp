'use strict';

/**
 * Freiwilliges Verzeichnis eines Mesh-Nodes: Geräte tragen Prüfsummen ihrer Telefonnummer bzw.
 * E-Mail-Adresse ein; wer eine dieser Prüfsummen (aus seinem Adressbuch) nachschlägt, erfährt den
 * MeshUp-Schlüssel dazu und kann eine Kontaktanfrage schicken.
 *
 * Die App bildet die Prüfsummen selbst (Argon2id mit festem Salz, siehe README) – Klartext sieht
 * der Node nie. Gespeichert wird je Eintrag nur:
 *   slot    HMAC(Geheimnis, "id"    | Kennung)    ohne das Geheimnis des Nodes nicht nachzurechnen
 *   owner   HMAC(Geheimnis, "owner" | Schlüssel)  wem der Eintrag gehört (Erneuern, Entfernen)
 *   sealed  Schlüssel XOR HMAC(Geheimnis, "key" | Kennung)  nur mit der Kennung wieder lesbar
 *   expires Ablauf, auf ganze Tage (UTC) gerundet – verrät nicht, wann genau erneuert wurde
 * Das Geheimnis leitet der Node aus seinem privaten Schlüssel ab. Die Datei allein verrät so weder
 * Kennungen noch, welche Geräte eingetragen sind.
 *
 * Regeln: Wer eine Kennung zuerst einträgt, behält sie, solange er erneuert. Andere Schlüssel
 * bekommen sie erst, wenn der Eintrag abgelaufen (höchstens 30 Tage ohne Erneuerung) oder
 * entfernt ist. Eine Eintragung nennt immer alle Kennungen des Geräts; was fehlt, wird entfernt.
 */
const crypto = require('node:crypto');
const fs = require('node:fs');

const DAY_MS = 24 * 3600 * 1000;
const MAX_TTL_MS = 30 * DAY_MS;
const MIN_TTL_MS = DAY_MS;
const FORMAT = 1;
const HEX64 = /^[0-9a-f]{64}$/;

/** Geheimnis für das Verzeichnis aus dem privaten Schlüssel des Nodes. */
function directorySecret(privateKey) {
  return crypto.createHmac('sha256', privateKey).update('MeshUp-directory/1').digest();
}

/** Gültige Kennungen bzw. Schlüssel (64 Hex-Zeichen, klein), ohne Doppelte, höchstens [max]. */
function validIds(list, max = Infinity) {
  if (!Array.isArray(list)) return [];
  const out = new Set();
  for (const id of list) {
    if (out.size >= max) break;
    if (typeof id === 'string' && HEX64.test(id)) out.add(id);
  }
  return [...out];
}

class Directory {
  /**
   * @param {{secret: Buffer, file?: string|null, now?: () => number, maxIdsPerKey?: number,
   *          maxEntries?: number, saveDelayMs?: number, log?: (msg: string) => void}} options
   */
  constructor({ secret, file = null, now = () => Date.now(), maxIdsPerKey = 4, maxEntries = 200000, saveDelayMs = 5000, log = () => {} }) {
    if (!Buffer.isBuffer(secret) || secret.length < 32) throw new Error('Verzeichnis braucht ein Geheimnis');
    this.secret = secret;
    this.file = file;
    this.now = now;
    this.maxIdsPerKey = maxIdsPerKey;
    this.maxEntries = maxEntries;
    this.saveDelayMs = saveDelayMs;
    this.log = log;
    this.entries = new Map(); // slot → {owner, sealed, expires}
    this.byOwner = new Map(); // owner → Set<slot>
    this.dirty = false;
    this.saveTimer = null;
  }

  get size() {
    return this.entries.size;
  }

  mac(label, data) {
    return crypto.createHmac('sha256', this.secret).update(label).update(Buffer.from(data, 'hex')).digest();
  }

  slotOf(id) {
    return this.mac('id', id).toString('hex');
  }

  ownerOf(key) {
    return this.mac('owner', key).subarray(0, 16).toString('hex');
  }

  seal(key, id) {
    const pad = this.mac('key', id);
    const out = Buffer.from(key, 'hex');
    for (let i = 0; i < out.length; i++) out[i] ^= pad[i];
    return out.toString('hex');
  }

  /** Ablauf auf das nächste volle Tagesende (UTC) gerundet. */
  expiryFor(ttlMs) {
    const ttl = Math.min(MAX_TTL_MS, Math.max(MIN_TTL_MS, Number.isFinite(ttlMs) ? ttlMs : MAX_TTL_MS));
    return Math.ceil((this.now() + ttl) / DAY_MS) * DAY_MS;
  }

  /** Gehört die Kennung (noch gültig) diesem Schlüssel? */
  ownedBy(key, id) {
    const e = this.entries.get(this.slotOf(id));
    return !!e && e.owner === this.ownerOf(key) && e.expires > this.now();
  }

  /** Wie viele der Kennungen wären für diesen Schlüssel neu (nicht schon seine)? */
  newClaims(key, ids) {
    return validIds(ids, this.maxIdsPerKey).filter((id) => !this.ownedBy(key, id)).length;
  }

  /**
   * Trägt die Kennungen für [key] ein (ersetzt dessen bisherige). Liefert, was angenommen wurde,
   * was ein anderer Schlüssel belegt und bis wann die Einträge gelten.
   */
  register(key, ids, ttlMs) {
    const owner = this.ownerOf(key);
    const wanted = validIds(ids, this.maxIdsPerKey);
    const slots = new Map(wanted.map((id) => [this.slotOf(id), id]));
    const now = this.now();
    const expires = this.expiryFor(ttlMs);
    // Nicht mehr genannte Kennungen dieses Geräts freigeben (z. B. Nummer geändert).
    for (const slot of [...(this.byOwner.get(owner) || [])]) {
      if (!slots.has(slot)) this.drop(slot);
    }
    const accepted = [];
    const taken = [];
    let full = false;
    for (const [slot, id] of slots) {
      const e = this.entries.get(slot);
      if (e && e.owner !== owner && e.expires > now) {
        taken.push(id);
        continue;
      }
      if (!e && this.entries.size >= this.maxEntries) {
        full = true;
        continue;
      }
      if (e && e.owner === owner) {
        if (expires > e.expires) {
          e.expires = expires;
          this.touch();
        }
      } else {
        if (e) this.drop(slot); // abgelaufen: neuer Besitzer
        this.entries.set(slot, { owner, sealed: this.seal(key, id), expires });
        if (!this.byOwner.has(owner)) this.byOwner.set(owner, new Set());
        this.byOwner.get(owner).add(slot);
        this.touch();
      }
      accepted.push(id);
    }
    return { accepted, taken, expires, full };
  }

  /** Entfernt die genannten Kennungen von [key] oder ohne [ids] alle; liefert die Anzahl. */
  remove(key, ids) {
    const owner = this.ownerOf(key);
    const mine = this.byOwner.get(owner);
    if (!mine) return 0;
    const slots = ids === undefined ? [...mine] : validIds(ids, this.maxIdsPerKey).map((id) => this.slotOf(id)).filter((s) => mine.has(s));
    slots.forEach((slot) => this.drop(slot));
    return slots.length;
  }

  /** Schlägt Kennungen nach (die Menge begrenzt der Aufrufer); nur gültige Einträge, je Treffer {id, key}. */
  lookup(ids) {
    const now = this.now();
    const matches = [];
    for (const id of validIds(ids)) {
      const e = this.entries.get(this.slotOf(id));
      if (!e || e.expires <= now) continue;
      const pad = this.mac('key', id);
      const key = Buffer.from(e.sealed, 'hex');
      for (let i = 0; i < key.length; i++) key[i] ^= pad[i];
      matches.push({ id, key: key.toString('hex') });
    }
    return matches;
  }

  drop(slot) {
    const e = this.entries.get(slot);
    if (!e) return;
    this.entries.delete(slot);
    const set = this.byOwner.get(e.owner);
    set?.delete(slot);
    if (set && set.size === 0) this.byOwner.delete(e.owner);
    this.touch();
  }

  /** Abgelaufene Einträge entfernen; liefert die Anzahl. */
  sweep() {
    const now = this.now();
    let n = 0;
    for (const [slot, e] of this.entries) {
      if (e.expires <= now) {
        this.drop(slot);
        n++;
      }
    }
    return n;
  }

  touch() {
    this.dirty = true;
    if (!this.file || this.saveTimer) return;
    this.saveTimer = setTimeout(() => {
      this.saveTimer = null;
      this.flush();
    }, this.saveDelayMs);
    this.saveTimer.unref?.();
  }

  /** Aus der Datei laden; abgelaufene Einträge fallen weg. Eine kaputte Datei wird beiseitegelegt. */
  load() {
    if (!this.file) return;
    let data;
    try {
      data = JSON.parse(fs.readFileSync(this.file, 'utf8'));
    } catch (e) {
      if (e.code === 'ENOENT') return;
      const aside = `${this.file}.broken-${this.now()}`;
      try {
        fs.renameSync(this.file, aside);
      } catch {}
      this.log(`Verzeichnis unlesbar, beiseitegelegt: ${aside}`);
      return;
    }
    if (data?.format !== FORMAT || !Array.isArray(data.entries)) return;
    const now = this.now();
    for (const row of data.entries) {
      if (!Array.isArray(row) || row.length !== 4) continue;
      const [slot, owner, sealed, expires] = row;
      if (typeof slot !== 'string' || typeof owner !== 'string' || typeof sealed !== 'string' || !(expires > now)) continue;
      this.entries.set(slot, { owner, sealed, expires });
      if (!this.byOwner.has(owner)) this.byOwner.set(owner, new Set());
      this.byOwner.get(owner).add(slot);
    }
  }

  /** Atomar speichern (temporäre Datei, fsync, umbenennen), falls sich etwas geändert hat. */
  flush() {
    if (!this.file || !this.dirty) return;
    this.dirty = false;
    const rows = [...this.entries].map(([slot, e]) => [slot, e.owner, e.sealed, e.expires]);
    const tmp = `${this.file}.tmp`;
    try {
      const fd = fs.openSync(tmp, 'w', 0o600);
      try {
        // writeFileSync schreibt alles; writeSync darf mitten in den Daten aufhören (Platte fast voll) und meldet das nur als Zahl.
        fs.writeFileSync(fd, JSON.stringify({ format: FORMAT, entries: rows }));
        fs.fsyncSync(fd);
      } finally {
        fs.closeSync(fd);
      }
      fs.renameSync(tmp, this.file);
    } catch (e) {
      this.dirty = true;
      this.log(`Verzeichnis nicht gespeichert: ${e.message}`);
    }
  }

  close() {
    clearTimeout(this.saveTimer);
    this.saveTimer = null;
    this.flush();
  }
}

/**
 * Tageskontingent je Eimer (Schlüssel, Adresse): höchstens [limit] Einheiten, danach erst wieder,
 * wenn das Fenster des Eimers (24 h ab der ersten Nutzung) abgelaufen ist. Nur im Speicher.
 */
class DailyQuota {
  constructor(limit, now = () => Date.now(), windowMs = DAY_MS) {
    this.limit = limit;
    this.now = now;
    this.windowMs = windowMs;
    this.buckets = new Map(); // Eimer → {used, resetAt}
  }

  bucket(name) {
    const now = this.now();
    let b = this.buckets.get(name);
    if (!b || b.resetAt <= now) {
      b = { used: 0, resetAt: now + this.windowMs };
      this.buckets.set(name, b);
    }
    return b;
  }

  available(name) {
    return Math.max(0, this.limit - this.bucket(name).used);
  }

  consume(name, n) {
    if (n > 0) this.bucket(name).used += n;
  }

  /** Sekunden, bis der Eimer wieder voll ist. */
  retryAfter(name) {
    return Math.max(1, Math.ceil((this.bucket(name).resetAt - this.now()) / 1000));
  }

  sweep() {
    const now = this.now();
    for (const [name, b] of this.buckets) if (b.resetAt <= now) this.buckets.delete(name);
  }
}

module.exports = { Directory, DailyQuota, directorySecret, validIds, DAY_MS, MAX_TTL_MS };
