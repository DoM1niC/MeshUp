'use strict';

/**
 * Ablage des Gateways im Zustandsverzeichnis (systemd: StateDirectory, Modus 0700):
 *
 *   identity-b.json   Schlüssel B (X25519, privat) – wer ihn hat, ist die Bridge
 *   owners.json       Besitzerkonto A, zuletzt geprüfte Geräteliste, Widerrufe, je Gerät Push-Adresse und Fähigkeiten
 *   pairing.json      laufende Kopplung (nur Prüfsumme des Geheimnisses, Ablauf, Fehlversuche)
 *   state.json        Bridge-Link (Instanz, letzte seq), Spiegel der Chats/Ghosts/Logins, Kompatibilitätsmodus
 *   seen.json         zugestellte Umschläge an B (ID → Quittungsgeheimnis) für doppelt Ankommendes, 14 Tage
 *   sent-media/       eigene Sendungen mit Medium, je Sendung eine Datei (SentMediaStore), 3 Tage
 *   queue/<Gerät>/    Warteschlange je Gerät, verschlüsselt (queue.js)
 *
 * Geschrieben wird atomar (temporäre Datei + rename) mit Modus 0600.
 */
const crypto = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const { KeyPair } = require('../noise');

function ensureDir(dir) {
  fs.mkdirSync(dir, { recursive: true, mode: 0o700 });
}

function readJson(file, fallback) {
  try {
    return JSON.parse(fs.readFileSync(file, 'utf8'));
  } catch (err) {
    if (err.code === 'ENOENT') return fallback;
    // Kaputte Datei nicht stillschweigend überschreiben: zur Seite legen und neu beginnen.
    try {
      fs.renameSync(file, `${file}.kaputt-${Date.now()}`);
    } catch {
      // egal
    }
    return fallback;
  }
}

function writeJsonAtomic(file, value) {
  const tmp = `${file}.${process.pid}.tmp`;
  fs.writeFileSync(tmp, JSON.stringify(value, null, 1), { mode: 0o600 });
  fs.renameSync(tmp, file);
}

/** Eine JSON-Datei mit verzögertem Schreiben (save) und sofortigem (flush). */
class JsonFile {
  constructor(file, fallback, { delayMs = 200 } = {}) {
    this.file = file;
    this.data = readJson(file, fallback);
    this.delayMs = delayMs;
    this.timer = null;
  }

  save() {
    if (this.timer) return;
    this.timer = setTimeout(() => this.flush(), this.delayMs);
    this.timer.unref?.();
  }

  flush() {
    if (this.timer) clearTimeout(this.timer);
    this.timer = null;
    try {
      writeJsonAtomic(this.file, this.data);
    } catch (err) {
      // Verzeichnis weg (Dienst beendet, Test aufgeräumt): nichts mehr zu retten.
      if (err.code !== 'ENOENT') throw err;
    }
  }
}

/** Schlüssel B laden oder beim ersten Start erzeugen. */
function loadIdentity(dir) {
  ensureDir(dir);
  const file = path.join(dir, 'identity-b.json');
  try {
    return KeyPair.fromPrivate(Buffer.from(JSON.parse(fs.readFileSync(file, 'utf8')).key, 'hex'));
  } catch (err) {
    if (err.code !== 'ENOENT') throw new Error(`${file} unlesbar: ${err.message}`);
    const keys = KeyPair.generate();
    writeJsonAtomic(file, { key: keys.privateKey.toString('hex'), created: new Date().toISOString() });
    return keys;
  }
}

/**
 * Zugestellte Umschläge an B: ID → [Quittungsgeheimnis, Ablauf]. Kommt ein Umschlag erneut (andere Verbindung, Neustart),
 * geht nur die Quittung noch einmal zurück – verarbeitet wird er nicht noch einmal.
 */
class SeenStore {
  constructor(file, now = () => Date.now()) {
    this.json = new JsonFile(file, {});
    this.now = now;
  }

  get(id) {
    const e = this.json.data[id];
    return e && e[1] > this.now() ? Buffer.from(e[0], 'hex') : null;
  }

  add(id, ackSecret, expiresAt) {
    this.json.data[id] = [ackSecret.toString('hex'), expiresAt, this.now()];
    this.json.save();
  }

  /** Zuletzt quittierte (seit since), neueste zuerst – für die Quittungen beim Verbindungsaufbau. */
  recent(since, limit = 1000) {
    return Object.entries(this.json.data)
      .filter(([, e]) => (e[2] || 0) >= since && e[1] > this.now())
      .sort((a, b) => (b[1][2] || 0) - (a[1][2] || 0))
      .slice(0, limit)
      .map(([id, e]) => [id, Buffer.from(e[0], 'hex')]);
  }

  sweep() {
    const now = this.now();
    let n = 0;
    for (const [id, e] of Object.entries(this.json.data)) {
      if (e[1] <= now) {
        delete this.json.data[id];
        n++;
      }
    }
    if (n) this.json.save();
  }
}

/**
 * Eigene Sendungen mit Medium, wie das Gerät sie geschickt hat (für das Echo an die anderen eigenen Geräte, gateway.js): je
 * Sendung eine Datei statt eines Eintrags in state.json. Dort lagen bis zu 20 MB (die Nachricht samt eingebettetem Bild),
 * und jedes Speichern des Zustands serialisierte alles neu – die Ereignisschleife stockte jedes Mal um 80 ms und mehr,
 * auch mitten im Anruf. Wann gesendet: Änderungszeit der Datei (Aufräumen ohne Lesen).
 */
class SentMediaStore {
  constructor(dir, now = () => Date.now()) {
    this.dir = dir;
    this.now = now;
    ensureDir(dir);
  }

  file(txn) {
    return path.join(this.dir, `${crypto.createHash('sha256').update(String(txn)).digest('hex').slice(0, 32)}.json`);
  }

  put(txn, inner, at = this.now()) {
    const file = this.file(txn);
    writeJsonAtomic(file, { txn: String(txn), inner });
    const t = new Date(at);
    fs.utimesSync(file, t, t);
  }

  /** {inner, at} oder null. */
  get(txn) {
    const file = this.file(txn);
    try {
      const at = fs.statSync(file).mtimeMs;
      const e = JSON.parse(fs.readFileSync(file, 'utf8'));
      return e?.txn === String(txn) && e.inner ? { inner: e.inner, at } : null;
    } catch {
      return null;
    }
  }

  /** Älter als [ttlMs] löschen; liefert, wie viele. */
  sweep(ttlMs) {
    const now = this.now();
    let n = 0;
    let names;
    try {
      names = fs.readdirSync(this.dir);
    } catch {
      return 0;
    }
    for (const name of names) {
      const file = path.join(this.dir, name);
      try {
        if (now - fs.statSync(file).mtimeMs > ttlMs) {
          fs.unlinkSync(file);
          n++;
        }
      } catch {
        // schon weg
      }
    }
    return n;
  }
}

module.exports = { ensureDir, readJson, writeJsonAtomic, JsonFile, loadIdentity, SeenStore, SentMediaStore };
