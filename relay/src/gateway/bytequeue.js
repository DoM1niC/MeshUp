'use strict';

/**
 * Eingangspuffer für Rahmen aus einem Bytestrom (Bridge-Link, Call-Link): sammelt die Datenblöcke des Sockets als Liste
 * samt Gesamtlänge – wie der Reader in relay.js. Vorher hängte jeder Block den ganzen Rest per Buffer.concat neu an; bei
 * einem großen Rahmen (bis 4 MiB, in 64-KiB-Blöcken) war das quadratischer Aufwand. Hier wird jedes Byte höchstens
 * einmal kopiert – und nur, wenn ein Rahmen über eine Blockgrenze geht.
 */
class ByteQueue {
  constructor() {
    this.chunks = [];
    this.length = 0;
  }

  push(data) {
    if (!data?.length) return;
    this.chunks.push(data);
    this.length += data.length;
  }

  /** Die ersten n Bytes ansehen, ohne sie zu entnehmen (für Köpfe; kopiert nur über eine Blockgrenze). */
  peek(n) {
    if (n > this.length) throw new RangeError(`ByteQueue: ${n} Byte verlangt, ${this.length} da`);
    if (n === 0) return Buffer.alloc(0);
    const first = this.chunks[0];
    if (first.length >= n) return first.subarray(0, n);
    const out = Buffer.allocUnsafe(n);
    let off = 0;
    for (const c of this.chunks) {
      const k = Math.min(c.length, n - off);
      c.copy(out, off, 0, k);
      off += k;
      if (off === n) break;
    }
    return out;
  }

  /** n Bytes entnehmen. */
  take(n) {
    if (n > this.length) throw new RangeError(`ByteQueue: ${n} Byte verlangt, ${this.length} da`);
    if (n === 0) return Buffer.alloc(0);
    this.length -= n;
    const first = this.chunks[0];
    if (first.length === n) {
      this.chunks.shift();
      return first;
    }
    if (first.length > n) {
      this.chunks[0] = first.subarray(n);
      return first.subarray(0, n);
    }
    const out = Buffer.allocUnsafe(n);
    let off = 0;
    while (off < n) {
      const c = this.chunks[0];
      const k = Math.min(c.length, n - off);
      c.copy(out, off, 0, k);
      off += k;
      if (k === c.length) this.chunks.shift();
      else this.chunks[0] = c.subarray(k);
    }
    return out;
  }

  /** n Bytes verwerfen. */
  skip(n) {
    if (n > this.length) throw new RangeError(`ByteQueue: ${n} Byte verlangt, ${this.length} da`);
    this.length -= n;
    while (n > 0) {
      const c = this.chunks[0];
      if (c.length <= n) {
        this.chunks.shift();
        n -= c.length;
      } else {
        this.chunks[0] = c.subarray(n);
        n = 0;
      }
    }
  }
}

module.exports = { ByteQueue };
