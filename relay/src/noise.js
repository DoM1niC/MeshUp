'use strict';

/**
 * Noise_XX_25519_ChaChaPoly_SHA256 — derselbe Handshake wie in der Android-App
 * (crypto/Noise.kt), nur mit Node-Bordmitteln (OpenSSL, keine Abhängigkeiten).
 * Geprüft gegen die cacophony-Testvektoren.
 *
 * Dazu Noise_X_25519_ChaChaPoly_SHA256 für die Umschläge der App (mesh/envelope.js): eine
 * Einweg-Nachricht an einen bekannten statischen Schlüssel, Absender authentifiziert
 * (pattern: 'X', rs = Schlüssel des Empfängers). Geprüft gegen Vektoren aus Noise.kt.
 */
const crypto = require('node:crypto');

const DHLEN = 32;
const HASHLEN = 32;
const TAGLEN = 16;
const EMPTY = Buffer.alloc(0);
const MAX_NONCE = 2n ** 64n - 1n;

// DER-Hüllen für rohe X25519-Schlüssel (RFC 8410).
const PKCS8_PREFIX = Buffer.from('302e020100300506032b656e04220420', 'hex');
const SPKI_PREFIX = Buffer.from('302a300506032b656e032100', 'hex');

/** Schlüsselpaar mit rohen 32-Byte-Schlüsseln. */
class KeyPair {
  constructor(privateKey, publicKey) {
    this.privateKey = Buffer.from(privateKey);
    this.publicKey = Buffer.from(publicKey);
    this.keyObject = crypto.createPrivateKey({ key: Buffer.concat([PKCS8_PREFIX, this.privateKey]), format: 'der', type: 'pkcs8' });
  }

  static generate() {
    const { privateKey } = crypto.generateKeyPairSync('x25519');
    const raw = privateKey.export({ format: 'der', type: 'pkcs8' }).subarray(PKCS8_PREFIX.length);
    return KeyPair.fromPrivate(raw);
  }

  static fromPrivate(raw) {
    if (raw.length !== DHLEN) throw new Error('X25519-Schlüssel muss 32 Byte lang sein');
    const key = crypto.createPrivateKey({ key: Buffer.concat([PKCS8_PREFIX, raw]), format: 'der', type: 'pkcs8' });
    const pub = crypto.createPublicKey(key).export({ format: 'der', type: 'spki' }).subarray(SPKI_PREFIX.length);
    return new KeyPair(raw, pub);
  }
}

function dh(keyPair, publicKey) {
  if (!publicKey || publicKey.length !== DHLEN) throw new Error('Öffentlicher Schlüssel hat falsche Länge');
  const pub = crypto.createPublicKey({ key: Buffer.concat([SPKI_PREFIX, publicKey]), format: 'der', type: 'spki' });
  return crypto.diffieHellman({ privateKey: keyPair.keyObject, publicKey: pub });
}

function sha256(data) {
  return crypto.createHash('sha256').update(data).digest();
}

function hmac(key, data) {
  return crypto.createHmac('sha256', key).update(data).digest();
}

/** HKDF wie in der Noise-Spezifikation (zwei Ausgaben). */
function hkdf(chainingKey, ikm) {
  const temp = hmac(chainingKey, ikm);
  const out1 = hmac(temp, Buffer.from([1]));
  const out2 = hmac(temp, Buffer.concat([out1, Buffer.from([2])]));
  return [out1, out2];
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
    const nonce = Buffer.alloc(12);
    nonce.writeBigUInt64LE(this.n, 4);
    return nonce;
  }

  encryptWithAd(ad, plaintext) {
    if (!this.k) return Buffer.from(plaintext);
    if (this.n >= MAX_NONCE) throw new Error('Nonce erschöpft');
    const cipher = crypto.createCipheriv('chacha20-poly1305', this.k, this.nonce(), { authTagLength: TAGLEN });
    cipher.setAAD(ad, { plaintextLength: plaintext.length });
    const out = Buffer.concat([cipher.update(plaintext), cipher.final(), cipher.getAuthTag()]);
    this.n += 1n;
    return out;
  }

  decryptWithAd(ad, ciphertext) {
    if (!this.k) return Buffer.from(ciphertext);
    if (ciphertext.length < TAGLEN) throw new Error('Chiffretext zu kurz');
    if (this.n >= MAX_NONCE) throw new Error('Nonce erschöpft');
    const body = ciphertext.subarray(0, ciphertext.length - TAGLEN);
    const decipher = crypto.createDecipheriv('chacha20-poly1305', this.k, this.nonce(), { authTagLength: TAGLEN });
    decipher.setAAD(ad, { plaintextLength: body.length });
    decipher.setAuthTag(ciphertext.subarray(ciphertext.length - TAGLEN));
    const out = Buffer.concat([decipher.update(body), decipher.final()]);
    this.n += 1n;
    return out;
  }
}

class SymmetricState {
  constructor(protocolName) {
    const name = Buffer.from(protocolName, 'ascii');
    this.h = name.length <= HASHLEN ? Buffer.concat([name, Buffer.alloc(HASHLEN - name.length)]) : sha256(name);
    this.ck = Buffer.from(this.h);
    this.cipher = new CipherState();
  }

  mixHash(data) {
    this.h = sha256(Buffer.concat([this.h, data]));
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

/**
 * Nachrichtenmuster. XX: → e · ← e, ee, s, es · → s, se (Verbindungen).
 * X: ← s (vorab bekannt) · → e, es, s, ss (Umschläge).
 */
const PATTERNS = {
  XX: { responderPre: [], messages: [['e'], ['e', 'ee', 's', 'es'], ['s', 'se']] },
  X: { responderPre: ['s'], messages: [['e', 'es', 's', 'ss']] },
};

class HandshakeState {
  /**
   * @param {{initiator: boolean, prologue: Buffer, s: KeyPair, e?: KeyPair, pattern?: 'XX'|'X', rs?: Buffer}} options
   *   e nur für Tests mit festen Schlüsseln (und für Umschläge, deren ID vom Ephemeral abhängt);
   *   rs = statischer Schlüssel der Gegenseite, vorab bekannt (beim Initiator von X Pflicht).
   */
  constructor({ initiator, prologue, s, e = null, pattern = 'XX', rs = null }) {
    const p = PATTERNS[pattern];
    if (!p) throw new Error(`Unbekanntes Muster ${pattern}`);
    this.pattern = pattern;
    this.messages = p.messages;
    this.initiator = initiator;
    this.s = s;
    this.e = e;
    this.re = null;
    this.rs = rs ? Buffer.from(rs) : null;
    this.step = 0;
    this.symmetric = new SymmetricState(`Noise_${pattern}_25519_ChaChaPoly_SHA256`);
    this.symmetric.mixHash(prologue);
    // Vorab-Nachricht des Antwortenden (X: sein statischer Schlüssel).
    for (const token of p.responderPre) {
      if (token !== 's') throw new Error(`Ungültiges Vorab-Token ${token}`);
      const key = initiator ? this.rs : this.s?.publicKey;
      if (!key || key.length !== DHLEN) throw new Error('Schlüssel für Vorab-Nachricht fehlt');
      this.symmetric.mixHash(key);
    }
  }

  get finished() {
    return this.step >= this.messages.length;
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

  token(token) {
    const sym = this.symmetric;
    switch (token) {
      case 'ee':
        sym.mixKey(dh(this.e, this.re));
        break;
      case 'es':
        sym.mixKey(this.initiator ? dh(this.e, this.rs) : dh(this.s, this.re));
        break;
      case 'se':
        sym.mixKey(this.initiator ? dh(this.s, this.re) : dh(this.e, this.rs));
        break;
      case 'ss':
        sym.mixKey(dh(this.s, this.rs));
        break;
      default:
        throw new Error(`Unbekanntes Token ${token}`);
    }
  }

  writeMessage(payload = EMPTY) {
    if (this.finished || !this.myTurn()) throw new Error('Handshake: nicht an der Reihe');
    const parts = [];
    for (const token of this.messages[this.step]) {
      if (token === 'e') {
        if (!this.e) this.e = KeyPair.generate();
        parts.push(this.e.publicKey);
        this.symmetric.mixHash(this.e.publicKey);
      } else if (token === 's') {
        parts.push(this.symmetric.encryptAndHash(this.s.publicKey));
      } else {
        this.token(token);
      }
    }
    parts.push(this.symmetric.encryptAndHash(payload));
    this.step += 1;
    return Buffer.concat(parts);
  }

  readMessage(message) {
    if (this.finished || this.myTurn()) throw new Error('Handshake: nicht an der Reihe');
    let offset = 0;
    const take = (n) => {
      if (offset + n > message.length) throw new Error('Handshake-Nachricht zu kurz');
      const part = message.subarray(offset, offset + n);
      offset += n;
      return part;
    };
    for (const token of this.messages[this.step]) {
      if (token === 'e') {
        this.re = Buffer.from(take(DHLEN));
        this.symmetric.mixHash(this.re);
      } else if (token === 's') {
        const len = this.symmetric.cipher.hasKey() ? DHLEN + TAGLEN : DHLEN;
        this.rs = this.symmetric.decryptAndHash(take(len));
      } else {
        this.token(token);
      }
    }
    const payload = this.symmetric.decryptAndHash(message.subarray(offset));
    this.step += 1;
    return payload;
  }

  /** Nach dem Handshake: { send, recv } für diese Seite. */
  split() {
    if (!this.finished) throw new Error('Handshake nicht abgeschlossen');
    const [c1, c2] = this.symmetric.split();
    return this.initiator ? { send: c1, recv: c2 } : { send: c2, recv: c1 };
  }
}

module.exports = { KeyPair, CipherState, HandshakeState, sha256, hmac, dh, EMPTY, DHLEN, TAGLEN };
