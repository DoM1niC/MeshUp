'use strict';

/**
 * Noise_XX_25519_ChaChaPoly_SHA256 — derselbe Handshake wie in der Android-App (crypto/Noise.kt), geteilt
 * zwischen MeshUp am Computer (Node/Electron) und MeshUp im Browser. Kryptografie aus @noble (X25519,
 * SHA-256/HMAC, ChaCha20-Poly1305): läuft überall gleich – Electron nutzt BoringSSL, dort kennt createCipheriv
 * ChaCha20-Poly1305 nicht. Geprüft gegen die cacophony-Testvektoren.
 *
 * Im Browser liegt der eigene Schlüssel nicht exportierbar in IndexedDB (WebCrypto X25519, nur deriveBits):
 * Die Seite kann ihn benutzen, aber nicht auslesen. Diffie-Hellman damit ist asynchron – darum gibt es
 * writeMessageAsync/readMessageAsync. Beide Varianten laufen über dieselben Schritte (Generator), der Ablauf
 * steht nur einmal da.
 */
// Nur X25519 – ohne den Rest von ed25519.js (shared/x25519.js).
const { x25519 } = require('./x25519');
const { sha256: nobleSha256 } = require('@noble/hashes/sha2.js');
const { hmac: nobleHmac } = require('@noble/hashes/hmac.js');
const { chacha20poly1305 } = require('@noble/ciphers/chacha.js');
const bytes = require('./bytes');

const PROTOCOL = bytes.utf8('Noise_XX_25519_ChaChaPoly_SHA256');
const DHLEN = 32;
const HASHLEN = 32;
const TAGLEN = 16;
const EMPTY = bytes.alloc(0);
const MAX_NONCE = 2n ** 64n - 1n;

function sha256(data) {
  return bytes.wrap(nobleSha256(data));
}

function hmac(key, data) {
  return bytes.wrap(nobleHmac(nobleSha256, key, data));
}

/** HKDF wie in der Noise-Spezifikation (zwei Ausgaben). */
function hkdf(chainingKey, ikm) {
  const temp = hmac(chainingKey, ikm);
  const out1 = hmac(temp, Uint8Array.of(1));
  const out2 = hmac(temp, bytes.concat([out1, Uint8Array.of(2)]));
  return [out1, out2];
}

function checkPublic(publicKey) {
  if (!publicKey || publicKey.length !== DHLEN) throw new Error('Öffentlicher Schlüssel hat falsche Länge');
}

/**
 * Schlüsselpaar mit rohen 32-Byte-Schlüsseln – oder, im Browser, mit einem nicht exportierbaren
 * WebCrypto-Schlüssel (privateKey = null, cryptoKey gesetzt; dann nur dhAsync).
 */
class KeyPair {
  constructor(privateKey, publicKey, cryptoKey = null) {
    this.privateKey = privateKey ? bytes.copy(privateKey) : null;
    this.publicKey = bytes.copy(publicKey);
    this.cryptoKey = cryptoKey;
  }

  static generate() {
    return KeyPair.fromPrivate(x25519.utils.randomSecretKey());
  }

  static fromPrivate(raw) {
    if (!raw || raw.length !== DHLEN) throw new Error('X25519-Schlüssel muss 32 Byte lang sein');
    return new KeyPair(raw, x25519.getPublicKey(raw));
  }

  /** Nicht exportierbarer WebCrypto-Schlüssel (aus IndexedDB) mit seinem öffentlichen Teil. */
  static fromCryptoKey(cryptoKey, publicKey) {
    checkPublic(publicKey);
    return new KeyPair(null, publicKey, cryptoKey);
  }

  /**
   * Neues Paar, dessen privater Teil sich nicht exportieren lässt (WebCrypto X25519). null, wenn der
   * Browser das nicht kann – dann bleibt es bei generate() (roh, nur in IndexedDB).
   */
  static async generateNonExtractable(subtle = globalThis.crypto?.subtle) {
    try {
      const pair = await subtle.generateKey({ name: 'X25519' }, false, ['deriveBits']);
      const pub = new Uint8Array(await subtle.exportKey('raw', pair.publicKey));
      const keys = KeyPair.fromCryptoKey(pair.privateKey, pub);
      // Probe: Manche Browser kennen X25519 nur halb.
      await keys.dhAsync(KeyPair.generate().publicKey, subtle);
      return keys;
    } catch {
      return null;
    }
  }

  /** Diffie-Hellman mit rohem privatem Schlüssel. */
  dh(publicKey) {
    checkPublic(publicKey);
    if (!this.privateKey) throw new Error('Dieser Schlüssel geht nur asynchron (dhAsync)');
    return bytes.wrap(x25519.getSharedSecret(this.privateKey, publicKey));
  }

  /** Diffie-Hellman – auch mit dem nicht exportierbaren WebCrypto-Schlüssel. */
  async dhAsync(publicKey, subtle = globalThis.crypto?.subtle) {
    if (this.privateKey) return this.dh(publicKey);
    checkPublic(publicKey);
    const pub = await subtle.importKey('raw', publicKey, { name: 'X25519' }, false, []);
    const bits = await subtle.deriveBits({ name: 'X25519', public: pub }, this.cryptoKey, 256);
    return bytes.wrap(new Uint8Array(bits));
  }
}

class CipherState {
  constructor(key = null) {
    this.k = key;
    this.n = 0n;
  }

  hasKey() {
    return this.k !== null;
  }

  nonce() {
    const nonce = new Uint8Array(12);
    new DataView(nonce.buffer).setBigUint64(4, this.n, true);
    return nonce;
  }

  encryptWithAd(ad, plaintext) {
    if (!this.k) return bytes.copy(plaintext);
    if (this.n >= MAX_NONCE) throw new Error('Nonce erschöpft');
    const out = chacha20poly1305(this.k, this.nonce(), ad).encrypt(plaintext);
    this.n += 1n;
    return bytes.wrap(out);
  }

  decryptWithAd(ad, ciphertext) {
    if (!this.k) return bytes.copy(ciphertext);
    if (ciphertext.length < TAGLEN) throw new Error('Chiffretext zu kurz');
    if (this.n >= MAX_NONCE) throw new Error('Nonce erschöpft');
    const out = chacha20poly1305(this.k, this.nonce(), ad).decrypt(ciphertext);
    this.n += 1n;
    return bytes.wrap(out);
  }
}

class SymmetricState {
  constructor() {
    this.h = PROTOCOL.length <= HASHLEN ? bytes.concat([PROTOCOL, bytes.alloc(HASHLEN - PROTOCOL.length)]) : sha256(PROTOCOL);
    this.ck = bytes.copy(this.h);
    this.cipher = new CipherState();
  }

  mixHash(data) {
    this.h = sha256(bytes.concat([this.h, data]));
  }

  mixKey(ikm) {
    const [ck, key] = hkdf(this.ck, ikm);
    this.ck = ck;
    this.cipher = new CipherState(key);
  }

  encryptAndHash(plaintext) {
    const ciphertext = this.cipher.encryptWithAd(this.h, plaintext);
    this.mixHash(ciphertext);
    return ciphertext;
  }

  decryptAndHash(ciphertext) {
    const plaintext = this.cipher.decryptWithAd(this.h, ciphertext);
    this.mixHash(ciphertext);
    return plaintext;
  }

  split() {
    const [k1, k2] = hkdf(this.ck, EMPTY);
    return [new CipherState(k1), new CipherState(k2)];
  }
}

/** Nachrichtenmuster XX: → e · ← e, ee, s, es · → s, se */
const XX = [['e'], ['e', 'ee', 's', 'es'], ['s', 'se']];

/** Generator synchron abarbeiten: jedes geforderte DH sofort rechnen. */
function runSync(steps) {
  let r = steps.next();
  while (!r.done) {
    const [keys, publicKey] = r.value;
    r = steps.next(keys.dh(publicKey));
  }
  return r.value;
}

/** … oder asynchron (WebCrypto-Schlüssel). */
async function runAsync(steps) {
  let r = steps.next();
  while (!r.done) {
    const [keys, publicKey] = r.value;
    r = steps.next(await keys.dhAsync(publicKey));
  }
  return r.value;
}

class HandshakeState {
  /**
   * @param {{initiator: boolean, prologue: Uint8Array, s: KeyPair, e?: KeyPair}} options
   *   e nur für Tests mit festen Schlüsseln.
   */
  constructor({ initiator, prologue, s, e = null }) {
    this.initiator = initiator;
    this.s = s;
    this.e = e;
    this.re = null;
    this.rs = null;
    this.step = 0;
    this.symmetric = new SymmetricState();
    this.symmetric.mixHash(prologue);
  }

  get finished() {
    return this.step >= XX.length;
  }

  get handshakeHash() {
    return this.symmetric.h;
  }

  get remoteStaticKey() {
    return this.rs;
  }

  myTurn() {
    return (this.step % 2 === 0) === this.initiator;
  }

  /** Welches DH ein Token braucht: [eigenes Paar, fremder öffentlicher Schlüssel]. */
  dhFor(token) {
    switch (token) {
      case 'ee':
        return [this.e, this.re];
      case 'es':
        return this.initiator ? [this.e, this.rs] : [this.s, this.re];
      case 'se':
        return this.initiator ? [this.s, this.re] : [this.e, this.rs];
      default:
        throw new Error(`Unbekanntes Token ${token}`);
    }
  }

  *writeSteps(payload) {
    if (this.finished || !this.myTurn()) throw new Error('Handshake: nicht an der Reihe');
    const parts = [];
    for (const token of XX[this.step]) {
      if (token === 'e') {
        if (!this.e) this.e = KeyPair.generate();
        parts.push(this.e.publicKey);
        this.symmetric.mixHash(this.e.publicKey);
      } else if (token === 's') {
        parts.push(this.symmetric.encryptAndHash(this.s.publicKey));
      } else {
        this.symmetric.mixKey(yield this.dhFor(token));
      }
    }
    parts.push(this.symmetric.encryptAndHash(payload));
    this.step += 1;
    return bytes.concat(parts);
  }

  *readSteps(message) {
    if (this.finished || this.myTurn()) throw new Error('Handshake: nicht an der Reihe');
    let offset = 0;
    const take = (n) => {
      if (offset + n > message.length) throw new Error('Handshake-Nachricht zu kurz');
      const part = message.subarray(offset, offset + n);
      offset += n;
      return part;
    };
    for (const token of XX[this.step]) {
      if (token === 'e') {
        this.re = bytes.copy(take(DHLEN));
        this.symmetric.mixHash(this.re);
      } else if (token === 's') {
        const len = this.symmetric.cipher.hasKey() ? DHLEN + TAGLEN : DHLEN;
        this.rs = this.symmetric.decryptAndHash(take(len));
      } else {
        this.symmetric.mixKey(yield this.dhFor(token));
      }
    }
    const payload = this.symmetric.decryptAndHash(message.subarray(offset));
    this.step += 1;
    return payload;
  }

  writeMessage(payload = EMPTY) {
    return runSync(this.writeSteps(payload));
  }

  readMessage(message) {
    return runSync(this.readSteps(message));
  }

  /** Wie writeMessage – auch mit nicht exportierbarem eigenem Schlüssel (Browser). */
  writeMessageAsync(payload = EMPTY) {
    return runAsync(this.writeSteps(payload));
  }

  readMessageAsync(message) {
    return runAsync(this.readSteps(message));
  }

  /** Nach dem Handshake: { send, recv } für diese Seite. */
  split() {
    if (!this.finished) throw new Error('Handshake nicht abgeschlossen');
    const [c1, c2] = this.symmetric.split();
    return this.initiator ? { send: c1, recv: c2 } : { send: c2, recv: c1 };
  }
}

module.exports = { KeyPair, CipherState, HandshakeState, sha256, EMPTY };
