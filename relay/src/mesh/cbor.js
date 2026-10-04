'use strict';

/**
 * CBOR (RFC 8949) ohne Abhängigkeiten – für zwei Gegenüber mit verschiedenen Gewohnheiten:
 *
 *  - **Bridge-Link** (meshup-bridge, docs/bridge-link.md §3): Sender kodieren kerndeterministisch
 *    (§4.2.1: kürzeste Köpfe, feste Längen, Map-Schlüssel nach ihren kodierten Bytes sortiert, Gleitkomma
 *    so kurz wie verlustfrei möglich) – [encode]. Empfänger nehmen jede gültige Kodierung an, lehnen
 *    doppelte Schlüssel ab und überlesen Unbekanntes – [decode].
 *  - **App** (kotlinx-serialization-cbor, Payload.kt): Maps und Listen mit unbestimmter Länge, Felder in
 *    Deklarationsreihenfolge, Standardwerte weggelassen, ByteArray ohne @ByteString als Zahlenliste. Das
 *    schreibt mesh/payload.js mit dem [Writer] dieses Moduls; gelesen wird mit demselben [decode].
 *
 * decode liefert: Ganzzahlen als Number (außerhalb von ±2^53 als BigInt), Byte-Strings als Buffer, Text als
 * String, Listen als Array, Maps mit Text-Schlüsseln als Objekt ohne Prototyp (sonst als Map), true/false/null,
 * undefined, Gleitkomma als Number; Tags als {tag, value} (Tagged).
 */

const MAX_DEPTH = 64;

class CborError extends Error {}

class Tagged {
  constructor(tag, value) {
    this.tag = tag;
    this.value = value;
  }
}

// ---------------------------------------------------------------- Lesen

function halfToNumber(h) {
  const sign = h & 0x8000 ? -1 : 1;
  const exp = (h >> 10) & 0x1f;
  const mant = h & 0x3ff;
  if (exp === 0) return sign * mant * 2 ** -24;
  if (exp === 31) return mant ? NaN : sign * Infinity;
  return sign * (1 + mant / 1024) * 2 ** (exp - 15);
}

class Reader {
  constructor(buf) {
    this.buf = buf;
    this.pos = 0;
  }

  need(n) {
    if (this.pos + n > this.buf.length) throw new CborError('CBOR: unerwartetes Ende');
  }

  byte() {
    this.need(1);
    return this.buf[this.pos++];
  }

  /** Argument eines Kopfs; liefert Number oder BigInt (> 2^53). */
  argument(info) {
    if (info < 24) return info;
    switch (info) {
      case 24:
        return this.byte();
      case 25:
        this.need(2);
        this.pos += 2;
        return this.buf.readUInt16BE(this.pos - 2);
      case 26:
        this.need(4);
        this.pos += 4;
        return this.buf.readUInt32BE(this.pos - 4);
      case 27: {
        this.need(8);
        const v = this.buf.readBigUInt64BE(this.pos);
        this.pos += 8;
        return v <= BigInt(Number.MAX_SAFE_INTEGER) ? Number(v) : v;
      }
      default:
        throw new CborError(`CBOR: ungültige Zusatzinformation ${info}`);
    }
  }

  length(info) {
    const n = this.argument(info);
    if (typeof n === 'bigint' || n > this.buf.length) throw new CborError('CBOR: Länge zu groß');
    return n;
  }

  item(depth = 0) {
    if (depth > MAX_DEPTH) throw new CborError('CBOR: zu tief verschachtelt');
    const head = this.byte();
    const major = head >> 5;
    const info = head & 0x1f;
    switch (major) {
      case 0:
        return this.argument(info);
      case 1: {
        const n = this.argument(info);
        if (typeof n === 'bigint') return -1n - n;
        const v = -1 - n;
        return Number.isSafeInteger(v) ? v : -1n - BigInt(n);
      }
      case 2:
      case 3: {
        let bytes;
        if (info === 31) {
          const parts = [];
          for (;;) {
            this.need(1);
            if (this.buf[this.pos] === 0xff) {
              this.pos++;
              break;
            }
            const h = this.byte();
            if (h >> 5 !== major || (h & 0x1f) === 31) throw new CborError('CBOR: ungültiges Stück');
            const n = this.length(h & 0x1f);
            this.need(n);
            parts.push(this.buf.subarray(this.pos, this.pos + n));
            this.pos += n;
          }
          bytes = Buffer.concat(parts);
        } else {
          const n = this.length(info);
          this.need(n);
          bytes = this.buf.subarray(this.pos, this.pos + n);
          this.pos += n;
        }
        if (major === 2) return Buffer.from(bytes);
        const text = bytes.toString('utf8');
        if (!Buffer.from(text, 'utf8').equals(bytes)) throw new CborError('CBOR: Text ist kein gültiges UTF-8');
        return text;
      }
      case 4: {
        const out = [];
        if (info === 31) {
          for (;;) {
            this.need(1);
            if (this.buf[this.pos] === 0xff) {
              this.pos++;
              return out;
            }
            out.push(this.item(depth + 1));
          }
        }
        const n = this.length(info);
        for (let i = 0; i < n; i++) out.push(this.item(depth + 1));
        return out;
      }
      case 5: {
        const entries = [];
        const indefinite = info === 31;
        const n = indefinite ? Infinity : this.length(info);
        for (let i = 0; i < n; i++) {
          if (indefinite) {
            this.need(1);
            if (this.buf[this.pos] === 0xff) {
              this.pos++;
              break;
            }
          }
          const k = this.item(depth + 1);
          const v = this.item(depth + 1);
          entries.push([k, v]);
        }
        if (entries.every(([k]) => typeof k === 'string')) {
          const obj = Object.create(null);
          for (const [k, v] of entries) {
            if (Object.prototype.hasOwnProperty.call(obj, k)) throw new CborError(`CBOR: Schlüssel ${k} doppelt`);
            obj[k] = v;
          }
          return obj;
        }
        const map = new Map();
        for (const [k, v] of entries) {
          const key = Buffer.isBuffer(k) ? `b:${k.toString('hex')}` : k;
          if (map.has(key)) throw new CborError('CBOR: Schlüssel doppelt');
          map.set(key, v);
        }
        return map;
      }
      case 6:
        return new Tagged(this.argument(info), this.item(depth + 1));
      default: // 7
        switch (info) {
          case 20:
            return false;
          case 21:
            return true;
          case 22:
            return null;
          case 23:
            return undefined;
          case 25: {
            this.need(2);
            this.pos += 2;
            return halfToNumber(this.buf.readUInt16BE(this.pos - 2));
          }
          case 26:
            this.need(4);
            this.pos += 4;
            return this.buf.readFloatBE(this.pos - 4);
          case 27:
            this.need(8);
            this.pos += 8;
            return this.buf.readDoubleBE(this.pos - 8);
          default:
            if (info < 20) return new Tagged(-1, info); // einfacher Wert ohne Bedeutung
            if (info === 24) return new Tagged(-1, this.byte());
            throw new CborError(`CBOR: ungültiger einfacher Wert ${info}`);
        }
    }
  }
}

/** Genau ein Datenelement; Bytes danach sind ein Fehler (Bridge-Link §2). */
function decode(buf) {
  const r = new Reader(Buffer.isBuffer(buf) ? buf : Buffer.from(buf));
  const v = r.item();
  if (r.pos !== r.buf.length) throw new CborError('CBOR: Daten nach dem Element');
  return v;
}

// ---------------------------------------------------------------- Schreiben

/** Bytepuffer, der mitwächst; die Bausteine für beide Kodierungen. */
class Writer {
  constructor() {
    this.buf = Buffer.alloc(256);
    this.pos = 0;
  }

  ensure(n) {
    if (this.pos + n <= this.buf.length) return;
    let size = this.buf.length * 2;
    while (size < this.pos + n) size *= 2;
    const next = Buffer.alloc(size);
    this.buf.copy(next, 0, 0, this.pos);
    this.buf = next;
  }

  u8(v) {
    this.ensure(1);
    this.buf[this.pos++] = v;
  }

  bytes(b) {
    this.ensure(b.length);
    Buffer.from(b.buffer, b.byteOffset, b.length).copy(this.buf, this.pos);
    this.pos += b.length;
  }

  /** Kopf mit kürzestem Argument (Number oder BigInt ≥ 0). */
  head(major, value) {
    const m = major << 5;
    if (typeof value === 'bigint') {
      if (value < 0n) throw new CborError('CBOR: negatives Argument');
      if (value <= BigInt(Number.MAX_SAFE_INTEGER)) value = Number(value);
      else {
        this.ensure(9);
        this.buf[this.pos++] = m | 27;
        this.buf.writeBigUInt64BE(value, this.pos);
        this.pos += 8;
        return;
      }
    }
    if (!Number.isInteger(value) || value < 0) throw new CborError(`CBOR: ungültiges Argument ${value}`);
    if (value < 24) this.u8(m | value);
    else if (value < 0x100) {
      this.u8(m | 24);
      this.u8(value);
    } else if (value < 0x10000) {
      this.ensure(3);
      this.buf[this.pos++] = m | 25;
      this.buf.writeUInt16BE(value, this.pos);
      this.pos += 2;
    } else if (value < 0x100000000) {
      this.ensure(5);
      this.buf[this.pos++] = m | 26;
      this.buf.writeUInt32BE(value, this.pos);
      this.pos += 4;
    } else {
      this.ensure(9);
      this.buf[this.pos++] = m | 27;
      this.buf.writeBigUInt64BE(BigInt(value), this.pos);
      this.pos += 8;
    }
  }

  int(v) {
    if (typeof v === 'bigint') {
      if (v >= 0n) this.head(0, v);
      else this.head(1, -1n - v);
      return;
    }
    if (!Number.isSafeInteger(v)) throw new CborError(`CBOR: keine Ganzzahl ${v}`);
    if (v >= 0) this.head(0, v);
    else this.head(1, -1 - v);
  }

  text(s) {
    const b = Buffer.from(String(s), 'utf8');
    this.head(3, b.length);
    this.bytes(b);
  }

  bstr(b) {
    this.head(2, b.length);
    this.bytes(b);
  }

  bool(v) {
    this.u8(v ? 0xf5 : 0xf4);
  }

  nil() {
    this.u8(0xf6);
  }

  /** Immer 8 Byte (so schreibt kotlinx Double). */
  float64(v) {
    this.ensure(9);
    this.buf[this.pos++] = 0xfb;
    this.buf.writeDoubleBE(v, this.pos);
    this.pos += 8;
  }

  /** Immer 4 Byte (so schreibt kotlinx Float). */
  float32(v) {
    this.ensure(5);
    this.buf[this.pos++] = 0xfa;
    this.buf.writeFloatBE(v, this.pos);
    this.pos += 4;
  }

  /** Kerndeterministisch: f16, f32 oder f64 – das kürzeste, das den Wert genau trifft. */
  floatShortest(v) {
    if (Number.isNaN(v)) {
      this.bytes(Buffer.from([0xf9, 0x7e, 0x00]));
      return;
    }
    const h = numberToHalf(v);
    if (h !== null) {
      this.ensure(3);
      this.buf[this.pos++] = 0xf9;
      this.buf.writeUInt16BE(h, this.pos);
      this.pos += 2;
      return;
    }
    if (Math.fround(v) === v) this.float32(v);
    else this.float64(v);
  }

  startArray() {
    this.u8(0x9f);
  }

  startMap() {
    this.u8(0xbf);
  }

  end() {
    this.u8(0xff);
  }

  result() {
    return Buffer.from(this.buf.subarray(0, this.pos));
  }
}

/** Halbe Genauigkeit, wenn verlustfrei; sonst null. */
function numberToHalf(v) {
  if (v === 0) return Object.is(v, -0) ? 0x8000 : 0;
  if (!Number.isFinite(v)) return v > 0 ? 0x7c00 : 0xfc00;
  const sign = v < 0 ? 0x8000 : 0;
  const a = Math.abs(v);
  // Normal: 2^-14 … 65504 mit 10 Bit Mantisse; subnormal: Vielfache von 2^-24.
  if (a >= 2 ** -14 && a <= 65504) {
    const exp = Math.floor(Math.log2(a));
    const mant = a / 2 ** exp - 1;
    const m = mant * 1024;
    if (!Number.isInteger(m)) return null;
    if (halfToNumber(sign | ((exp + 15) << 10) | m) !== v) return null;
    return sign | ((exp + 15) << 10) | m;
  }
  if (a < 2 ** -14) {
    const m = a / 2 ** -24;
    if (!Number.isInteger(m)) return null;
    return sign | m;
  }
  return null;
}

/**
 * Kerndeterministisch kodieren (RFC 8949 §4.2.1) – für den Bridge-Link. Objekte und Maps werden zu Maps
 * mit nach kodierten Bytes sortierten Schlüsseln; Felder mit undefined fehlen (optionale Felder fehlen statt
 * null). Ganzzahlige Numbers werden Ganzzahlen, andere Gleitkomma in kürzester Form; Buffer/Uint8Array werden
 * Byte-Strings.
 */
function encode(value) {
  const w = new Writer();
  writeDeterministic(w, value, 0);
  return w.result();
}

function writeDeterministic(w, v, depth) {
  if (depth > MAX_DEPTH) throw new CborError('CBOR: zu tief verschachtelt');
  if (v === null) return w.nil();
  if (v === undefined) return w.u8(0xf7);
  switch (typeof v) {
    case 'boolean':
      return w.bool(v);
    case 'bigint':
      return w.int(v);
    case 'number':
      return Number.isSafeInteger(v) && !Object.is(v, -0) ? w.int(v) : w.floatShortest(v);
    case 'string':
      return w.text(v);
    default:
      break;
  }
  if (Buffer.isBuffer(v) || v instanceof Uint8Array) return w.bstr(v);
  if (v instanceof Tagged) {
    w.head(6, v.tag);
    return writeDeterministic(w, v.value, depth + 1);
  }
  if (Array.isArray(v)) {
    w.head(4, v.length);
    for (const x of v) writeDeterministic(w, x, depth + 1);
    return undefined;
  }
  const entries = v instanceof Map ? [...v.entries()] : Object.keys(v).map((k) => [k, v[k]]);
  const encoded = entries
    .filter(([, x]) => x !== undefined)
    .map(([k, x]) => {
      const kw = new Writer();
      writeDeterministic(kw, k, depth + 1);
      return [kw.result(), x];
    })
    .sort((a, b) => Buffer.compare(a[0], b[0]));
  for (let i = 1; i < encoded.length; i++) {
    if (encoded[i][0].equals(encoded[i - 1][0])) throw new CborError('CBOR: Schlüssel doppelt');
  }
  w.head(5, encoded.length);
  for (const [k, x] of encoded) {
    w.bytes(k);
    writeDeterministic(w, x, depth + 1);
  }
  return undefined;
}

module.exports = { decode, encode, Writer, Tagged, CborError, halfToNumber, numberToHalf };
