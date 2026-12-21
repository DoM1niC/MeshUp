'use strict';

/**
 * Was der Computer dauerhaft speichert: den eigenen Noise-Schlüssel und das gekoppelte Handy.
 * Keine Chats — die bleiben auf dem Handy. Der private Schlüssel wird, wo möglich, mit dem
 * Schlüsselbund des Betriebssystems verschlüsselt (Electron safeStorage).
 */
const fs = require('node:fs');
const path = require('node:path');
const { KeyPair } = require('./noise');

class Store {
  /**
   * @param {string} dir Datenordner
   * @param {{encrypt?: (s: string) => Buffer, decrypt?: (b: Buffer) => string}} [codec]
   */
  constructor(dir, codec = {}) {
    this.dir = dir;
    this.codec = codec;
    fs.mkdirSync(dir, { recursive: true });
    this.phone = this.readJson('phone.json');
  }

  file(name) {
    return path.join(this.dir, name);
  }

  readJson(name) {
    try {
      return JSON.parse(fs.readFileSync(this.file(name), 'utf8'));
    } catch {
      return null;
    }
  }

  writeJson(name, value) {
    const target = this.file(name);
    const tmp = `${target}.tmp`;
    fs.writeFileSync(tmp, JSON.stringify(value, null, 2), { mode: 0o600 });
    fs.renameSync(tmp, target);
  }

  /** Eigener Schlüssel; beim ersten Start erzeugt. */
  identity() {
    const saved = this.readJson('identity.json');
    // Da, aber nicht zu lesen: nicht stillschweigend einen neuen Schlüssel anlegen – das Handy kennt dieses Gerät nur am alten.
    if (!saved && fs.existsSync(this.file('identity.json'))) throw new Error(`Schlüssel nicht lesbar (${this.file('identity.json')}). Ordner ${this.dir} löschen und neu koppeln.`);
    if (saved) {
      try {
        const hex = saved.encrypted ? this.codec.decrypt(Buffer.from(saved.key, 'base64')) : saved.key;
        return KeyPair.fromPrivate(Buffer.from(hex, 'hex'));
      } catch (e) {
        throw new Error(`Schlüssel nicht lesbar (${e.message}). Ordner ${this.dir} löschen und neu koppeln.`);
      }
    }
    const keys = KeyPair.generate();
    const hex = keys.privateKey.toString('hex');
    if (this.codec.encrypt) {
      this.writeJson('identity.json', { encrypted: true, key: this.codec.encrypt(hex).toString('base64') });
    } else {
      this.writeJson('identity.json', { encrypted: false, key: hex });
    }
    return keys;
  }

  setPhone(phone) {
    this.phone = phone;
    this.writeJson('phone.json', phone);
  }

  /** Handy hat sich verbunden: Name, „zuletzt gesehen“ und was es im Hello meldet (push, appVersion). */
  touchPhone(name, details = {}) {
    if (!this.phone) return;
    this.setPhone({ ...this.phone, ...details, name: name || this.phone.name, lastSeen: Date.now() });
  }

  /** Kleine Merker, z. B. „Hinweis zum Infobereich schon gezeigt“ oder „nicht ins App-Menü“. */
  flag(name) {
    return !!this.readJson('flags.json')?.[name];
  }

  setFlag(name, value = true) {
    this.writeJson('flags.json', { ...(this.readJson('flags.json') || {}), [name]: !!value });
  }

  clearPhone() {
    this.phone = null;
    fs.rmSync(this.file('phone.json'), { force: true });
  }
}

module.exports = { Store };
