'use strict';

/**
 * Ablage des Gateways im Zustandsverzeichnis (systemd: StateDirectory, Modus 0700):
 *
 *   identity-b.json   Schlüssel B (X25519, privat) – wer ihn hat, ist die Bridge
 *   owners.json       Besitzerkonto A, zuletzt geprüfte Geräteliste, Widerrufe, je Gerät Push-Adresse und Fähigkeiten
 *   pairing.json      laufende Kopplung (nur Prüfsumme des Geheimnisses, Ablauf, Fehlversuche)
 *   state.json        Bridge-Link (Instanz, letzte seq), Spiegel der Chats/Ghosts/Logins, Kompatibilitätsmodus
 *   seen.json         zugestellte Umschläge an B (ID → Quittungsgeheimnis) für doppelt Ankommendes, 14 Tage
 *   queue/<Gerät>/    Warteschlange je Gerät, verschlüsselt (queue.js)
 *
 * Geschrieben wird atomar (temporäre Datei + rename) mit Modus 0600.
 */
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

module.exports = { ensureDir, readJson, writeJsonAtomic, JsonFile, loadIdentity, SeenStore };
