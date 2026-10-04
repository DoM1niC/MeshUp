'use strict';

/**
 * Was MeshUp im Browser dauerhaft speichert – in IndexedDB („meshup-web“), nur auf diesem Gerät:
 *  - den eigenen Schlüssel: wenn der Browser es kann, als nicht exportierbarer WebCrypto-Schlüssel (X25519,
 *    nur deriveBits) – die Seite kann ihn benutzen, aber nicht auslesen; sonst roh;
 *  - das gekoppelte Handy (Schlüssel, Name, Push-Adresse, Version) – wie phone.json am Computer.
 * Keine Chats: Die bleiben auf dem Handy. Einstellungen und Entwürfe liegen im localStorage (siehe api.js),
 * geladene Dateien nur im Speicher. wipe() löscht alles („Abmelden“).
 */
const { KeyPair } = require('../shared/noise');

const DB_NAME = 'meshup-web';
const STORE = 'kv';

function promisify(request) {
  return new Promise((resolve, reject) => {
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error);
  });
}

function openDb(indexedDB = globalThis.indexedDB) {
  if (!indexedDB) return Promise.reject(new Error('IndexedDB nicht verfügbar'));
  const request = indexedDB.open(DB_NAME, 1);
  request.onupgradeneeded = () => {
    if (!request.result.objectStoreNames.contains(STORE)) request.result.createObjectStore(STORE);
  };
  return promisify(request);
}

class WebStore {
  static async open() {
    const db = await openDb();
    const store = new WebStore(db);
    store.phone = (await store.get('phone')) || null;
    return store;
  }

  constructor(db) {
    this.db = db;
    // Löscht ein anderer Tab alles (Abmelden), nicht im Weg stehen.
    db.onversionchange = () => db.close();
    this.phone = null;
    /** Schreibvorgänge der Reihe nach (setPhone ist synchron wie am Computer, gespeichert wird danach). */
    this.queue = Promise.resolve();
  }

  async get(key) {
    const tx = this.db.transaction(STORE, 'readonly');
    return promisify(tx.objectStore(STORE).get(key));
  }

  put(key, value) {
    this.queue = this.queue
      .then(
        () =>
          new Promise((resolve, reject) => {
            const tx = this.db.transaction(STORE, 'readwrite');
            if (value === undefined) tx.objectStore(STORE).delete(key);
            else tx.objectStore(STORE).put(value, key);
            tx.oncomplete = () => resolve();
            tx.onerror = () => reject(tx.error);
            tx.onabort = () => reject(tx.error);
          }),
      )
      .catch((e) => console.warn('Speichern fehlgeschlagen:', e?.message || e));
    return this.queue;
  }

  /** Eigener Schlüssel; beim ersten Start erzeugt – möglichst nicht exportierbar. */
  async identity() {
    const saved = await this.get('identity');
    if (saved?.cryptoKey && saved.publicKey) return KeyPair.fromCryptoKey(saved.cryptoKey, new Uint8Array(saved.publicKey));
    if (saved?.privateKey) return KeyPair.fromPrivate(new Uint8Array(saved.privateKey));
    const keys = (await KeyPair.generateNonExtractable()) || KeyPair.generate();
    const record = keys.cryptoKey
      ? { cryptoKey: keys.cryptoKey, publicKey: new Uint8Array(keys.publicKey), extractable: false, createdAt: Date.now() }
      : { privateKey: new Uint8Array(keys.privateKey), publicKey: new Uint8Array(keys.publicKey), extractable: true, createdAt: Date.now() };
    await this.put('identity', record);
    return keys;
  }

  setPhone(phone) {
    this.phone = phone;
    this.put('phone', phone);
  }

  /** Handy hat sich verbunden: Name, „zuletzt gesehen“ und was es im Hello meldet (push, appVersion). */
  touchPhone(name, details = {}) {
    if (!this.phone) return;
    this.setPhone({ ...this.phone, ...details, name: name || this.phone.name, lastSeen: Date.now() });
  }

  clearPhone() {
    this.phone = null;
    this.put('phone', undefined);
  }

  close() {
    this.db.close();
  }

  /** Alles löschen, was MeshUp in diesem Browser gespeichert hat. */
  static async wipe() {
    const tasks = [];
    if (globalThis.indexedDB) {
      tasks.push(
        new Promise((resolve) => {
          const r = indexedDB.deleteDatabase(DB_NAME);
          r.onsuccess = r.onerror = r.onblocked = () => resolve();
        }),
      );
    }
    if (globalThis.caches) {
      tasks.push(
        caches
          .keys()
          .then((keys) => Promise.all(keys.filter((k) => k.startsWith('meshup-web')).map((k) => caches.delete(k))))
          .catch(() => {}),
      );
    }
    try {
      localStorage.clear();
      sessionStorage.clear();
    } catch {
      // gesperrt – dann eben nicht
    }
    await Promise.all(tasks);
  }
}

module.exports = { WebStore, DB_NAME };
