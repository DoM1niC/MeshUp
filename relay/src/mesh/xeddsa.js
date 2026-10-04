'use strict';

/**
 * XEdDSA nach der Signal-Spezifikation, wie crypto/XEdDSA.kt in der App: Signaturen mit dem X25519-Schlüssel.
 * Geprüft wird wie Ed25519 mit dem aus dem Montgomery-u umgerechneten Edwards-Punkt (Vorzeichenbit 0).
 *
 * **Prüfen** ([verify]) ist das, was das Gateway braucht (signierte Geräteliste des Kontos A, Zustimmung jedes
 * Geräts): Umrechnung u → y mit BigInt, die eigentliche Ed25519-Prüfung macht OpenSSL (node:crypto). Schlüssel
 * kleiner Ordnung lehnt es ab wie die App – zu ihnen passt fast jede Signatur.
 *
 * **Signieren** ([sign]) braucht das Gateway nicht (B hat keine Geräteliste); es dient den Tests und dem
 * Geräte-Simulator, die Gerätelisten eines Kontos erzeugen. Die Punktrechnung ist schlichtes BigInt-Ed25519
 * (erweiterte Koordinaten, RFC 8032) und läuft NICHT in konstanter Zeit – nie mit echten Schlüsseln benutzen.
 * Gegen XEdDSA.kt geprüft (test/vectors/kotlin.json, xeddsa).
 */
const crypto = require('node:crypto');

const P = 2n ** 255n - 19n;
const Q = 2n ** 252n + 27742317777372353535851937790883648493n;
const D = (-121665n * inv(121666n)) % P;
const BASE_X = 15112221349535400772501151409588531511454012693041857206046113283949847762202n;
const BASE_Y = 46316835694926478169428394003475163141307993866256225615783033603165251855960n;
const SIGNATURE_SIZE = 64;
const ED25519_SPKI = Buffer.from('302a300506032b6570032100', 'hex');
const X25519_PKCS8 = Buffer.from('302e020100300506032b656e04220420', 'hex');
const X25519_SPKI = Buffer.from('302a300506032b656e032100', 'hex');
/** hash1 der Spezifikation: 2^256 − 2 als 32 Byte Little Endian vor den Daten. */
const HASH1_PREFIX = Buffer.concat([Buffer.from([0xfe]), Buffer.alloc(31, 0xff)]);
/** Fester Skalar für die Prüfung auf kleine Ordnung – kein Geheimnis (wie in der App). */
const SMALL_ORDER_PROBE = crypto.createPrivateKey({ key: Buffer.concat([X25519_PKCS8, Buffer.alloc(32, 0x55)]), format: 'der', type: 'pkcs8' });

function mod(a, m = P) {
  const r = a % m;
  return r < 0n ? r + m : r;
}

function pow(b, e, m = P) {
  let r = 1n;
  b = mod(b, m);
  while (e > 0n) {
    if (e & 1n) r = (r * b) % m;
    b = (b * b) % m;
    e >>= 1n;
  }
  return r;
}

function inv(a) {
  return pow(mod(a), P - 2n);
}

/** Little Endian → BigInt. */
function scalar(bytes) {
  let v = 0n;
  for (let i = bytes.length - 1; i >= 0; i--) v = (v << 8n) | BigInt(bytes[i]);
  return v;
}

/** BigInt < 2^256 → 32 Byte Little Endian. */
function bytes32(v) {
  const out = Buffer.alloc(32);
  for (let i = 0; i < 32; i++) {
    out[i] = Number(v & 0xffn);
    v >>= 8n;
  }
  return out;
}

/** Edwards-y zum Montgomery-u (Vorzeichenbit 0); null, wenn u nicht kanonisch ist oder es keinen Punkt gibt. */
function edwardsKey(montgomery) {
  if (!montgomery || montgomery.length !== 32) return null;
  const m = Buffer.from(montgomery);
  m[31] &= 0x7f;
  const u = scalar(m);
  if (u >= P) return null;
  const den = mod(u + 1n);
  if (den === 0n) return null;
  return bytes32(mod((u - 1n) * inv(den)));
}

/**
 * Punkt kleiner Ordnung? X25519 mit einem geklemmten Skalar ergibt dann 0 – OpenSSL meldet das als Fehler,
 * sonst prüfen wir das Ergebnis selbst.
 */
function hasSmallOrder(montgomery) {
  try {
    const pub = crypto.createPublicKey({ key: Buffer.concat([X25519_SPKI, montgomery]), format: 'der', type: 'spki' });
    const shared = crypto.diffieHellman({ privateKey: SMALL_ORDER_PROBE, publicKey: pub });
    return shared.every((b) => b === 0);
  } catch {
    return true;
  }
}

/** Prüft eine XEdDSA-Signatur gegen den öffentlichen X25519-Schlüssel. Wirft nie. */
function verify(publicKey, message, signature) {
  try {
    if (!publicKey || publicKey.length !== 32 || !signature || signature.length !== SIGNATURE_SIZE) return false;
    if (hasSmallOrder(publicKey)) return false;
    const ed = edwardsKey(publicKey);
    if (!ed) return false;
    const key = crypto.createPublicKey({ key: Buffer.concat([ED25519_SPKI, ed]), format: 'der', type: 'spki' });
    return crypto.verify(null, Buffer.from(message), key, Buffer.from(signature));
  } catch {
    return false;
  }
}

// ---------------------------------------------------------------- Signieren (nur Tests und Simulator)

/** Punkt (X : Y : Z : T), x = X/Z, y = Y/Z, x·y = T/Z. */
function add(p, q) {
  const a = mod((p[1] - p[0]) * (q[1] - q[0]));
  const b = mod((p[1] + p[0]) * (q[1] + q[0]));
  const c = mod(p[3] * 2n * D * q[3]);
  const d = mod(p[2] * 2n * q[2]);
  const e = b - a;
  const f = d - c;
  const g = d + c;
  const h = b + a;
  return [mod(e * f), mod(g * h), mod(f * g), mod(e * h)];
}

function multiply(k, point) {
  let r = [0n, 1n, 1n, 0n];
  let p = point;
  while (k > 0n) {
    if (k & 1n) r = add(r, p);
    p = add(p, p);
    k >>= 1n;
  }
  return r;
}

const BASE = [BASE_X, BASE_Y, 1n, mod(BASE_X * BASE_Y)];

function encodePoint(p) {
  const zi = inv(p[2]);
  const x = mod(p[0] * zi);
  const y = mod(p[1] * zi);
  const out = bytes32(y);
  if (x & 1n) out[31] |= 0x80;
  return out;
}

function sha512(...parts) {
  const h = crypto.createHash('sha512');
  for (const p of parts) h.update(p);
  return h.digest();
}

/** Signiert wie XEdDSA.kt; random = 64 Byte (fest nur in Tests). NICHT konstante Zeit, siehe oben. */
function sign(privateKey, message, random = crypto.randomBytes(64)) {
  if (privateKey.length !== 32) throw new Error('X25519-Schlüssel muss 32 Byte lang sein');
  if (random.length !== 64) throw new Error('64 Byte Zufall nötig');
  const k = Buffer.from(privateKey);
  k[0] &= 248;
  k[31] = (k[31] & 127) | 64;
  const k0 = mod(scalar(k), Q);
  const e = encodePoint(multiply(k0, BASE));
  const negative = (e[31] & 0x80) !== 0;
  const a = negative ? mod(Q - k0, Q) : k0;
  const publicKey = Buffer.from(e);
  publicKey[31] &= 0x7f;
  const aBytes = bytes32(a);
  const r = mod(scalar(sha512(HASH1_PREFIX, aBytes, message, random)), Q);
  const rPoint = encodePoint(multiply(r, BASE));
  const h = mod(scalar(sha512(rPoint, publicKey, message)), Q);
  const s = mod(r + h * a, Q);
  return Buffer.concat([rPoint, bytes32(s)]);
}

module.exports = { verify, sign, edwardsKey, hasSmallOrder, SIGNATURE_SIZE };
