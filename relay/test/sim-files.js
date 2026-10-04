'use strict';

/**
 * Datei-Protokoll der App (files/FileTransfers.kt) für simulierte Geräte in den Gateway-Tests: als Quelle (eigene Datei
 * in Blöcken verschlüsselt, FILE_QUERY → FILE_HAVE, FILE_REQUEST → FILE_CHUNK) und als Empfänger (FILE_QUERY an das
 * Gateway, Blöcke anfordern, prüfen – mit Prüfsummen oder, bei Angeboten ohne, über den AEAD-Tag – und entschlüsseln).
 */
const crypto = require('node:crypto');
const { FrameType } = require('../src/mesh/securelink');
const { chunkSizeFor, sealChunk, openChunk, Bits } = require('../src/gateway/media');

class SimFiles {
  constructor(device) {
    this.device = device;
    this.own = new Map(); // fileId → {offer, chunks: Buffer[]}
    this.downloads = new Map(); // fileId → {offer, chunks, have, resolve, reject}
    this.served = 0;
    device.on('frame', (type, body) => this.onFrame(type, body));
  }

  /** Eigene Datei anbieten: liefert das FileOffer-Objekt (wie FileTransfers.prepareOutgoing). */
  offer(bytes, name, mime, extra = {}) {
    const fileId = crypto.randomBytes(16);
    const key = crypto.randomBytes(32);
    const chunkSize = chunkSizeFor(bytes.length);
    const chunks = [];
    const hashes = [];
    for (let i = 0; i * chunkSize < bytes.length; i++) {
      const enc = sealChunk(key, fileId, i, bytes.subarray(i * chunkSize, (i + 1) * chunkSize));
      chunks.push(enc);
      hashes.push(crypto.createHash('sha256').update(enc).digest());
    }
    const offer = { fileId, name, mime, size: bytes.length, chunkSize, key, hashes: Buffer.concat(hashes), thumbnail: null, width: 0, height: 0, durationMs: 0, ...extra };
    this.own.set(fileId.toString('hex'), { offer, chunks });
    return offer;
  }

  /** Angebot herunterladen (vom Gateway): FILE_QUERY, Blöcke anfordern, prüfen, entschlüsseln. */
  download(offer, timeoutMs = 8000) {
    const id = Buffer.from(offer.fileId).toString('hex');
    const count = Math.ceil(offer.size / offer.chunkSize);
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error(`${this.device.name}: Datei ${id.slice(0, 8)} kam nicht (${d.have.cardinality()}/${count})`)), timeoutMs);
      timer.unref?.();
      const d = { offer, count, chunks: new Array(count), have: new Bits(count), resolve: (v) => (clearTimeout(timer), resolve(v)), reject, requested: new Set() };
      this.downloads.set(id, d);
      this.query(id);
    });
  }

  query(id) {
    const body = Buffer.alloc(18);
    body.writeUInt16BE(1, 0);
    Buffer.from(id, 'hex').copy(body, 2);
    this.device.link.send(FrameType.FILE_QUERY, body);
  }

  onFrame(type, body) {
    switch (type) {
      case FrameType.FILE_QUERY: {
        const count = body.readUInt16BE(0);
        const parts = [];
        for (let i = 0; i < count; i++) {
          const id = body.subarray(2 + i * 16, 18 + i * 16);
          if (this.own.has(id.toString('hex'))) parts.push(Buffer.concat([id, Buffer.from([1, 0, 0])]));
        }
        if (parts.length) {
          const head = Buffer.alloc(2);
          head.writeUInt16BE(parts.length);
          this.device.link.send(FrameType.FILE_HAVE, Buffer.concat([head, ...parts]));
        }
        break;
      }
      case FrameType.FILE_REQUEST: {
        const id = body.subarray(0, 16);
        const f = this.own.get(id.toString('hex'));
        if (!f) break;
        const n = body.readUInt16BE(16);
        for (let i = 0; i < n; i++) {
          const index = body.readInt32BE(18 + i * 4);
          const enc = f.chunks[index];
          if (!enc) continue;
          const head = Buffer.alloc(20);
          id.copy(head, 0);
          head.writeInt32BE(index, 16);
          this.device.link.send(FrameType.FILE_CHUNK, Buffer.concat([head, enc]));
          this.served++;
        }
        break;
      }
      case FrameType.FILE_HAVE: {
        const count = body.readUInt16BE(0);
        let pos = 2;
        for (let i = 0; i < count; i++) {
          const id = body.subarray(pos, pos + 16).toString('hex');
          const flags = body[pos + 16];
          const len = body.readUInt16BE(pos + 17);
          const bits = body.subarray(pos + 19, pos + 19 + len);
          pos += 19 + len;
          const d = this.downloads.get(id);
          if (!d) continue;
          const source = flags & 1 ? null : new Bits(d.count, bits);
          const want = [];
          for (let k = 0; k < d.count && want.length < 16; k++) {
            if (d.have.has(k) || d.requested.has(k)) continue;
            if (source && !source.has(k)) continue;
            want.push(k);
          }
          if (!want.length) continue;
          const req = Buffer.alloc(18 + want.length * 4);
          Buffer.from(id, 'hex').copy(req, 0);
          req.writeUInt16BE(want.length, 16);
          want.forEach((k, j) => {
            req.writeInt32BE(k, 18 + j * 4);
            d.requested.add(k);
          });
          this.device.link.send(FrameType.FILE_REQUEST, req);
        }
        break;
      }
      case FrameType.FILE_CHUNK: {
        const id = body.subarray(0, 16).toString('hex');
        const index = body.readInt32BE(16);
        const d = this.downloads.get(id);
        if (!d || d.have.has(index)) break;
        const enc = body.subarray(20);
        const hashes = Buffer.from(d.offer.hashes || []);
        if (hashes.length) {
          const ok = crypto.createHash('sha256').update(enc).digest().equals(hashes.subarray(index * 32, index * 32 + 32));
          if (!ok) return d.reject(new Error(`Block ${index}: Prüfsumme falsch`));
        }
        let plain;
        try {
          plain = openChunk(Buffer.from(d.offer.key), Buffer.from(d.offer.fileId), index, enc);
        } catch (err) {
          return d.reject(new Error(`Block ${index}: ${err.message}`));
        }
        d.chunks[index] = plain;
        d.have.set(index);
        d.requested.delete(index);
        if (d.have.cardinality() === d.count) {
          this.downloads.delete(id);
          d.resolve(Buffer.concat(d.chunks));
        } else if (d.requested.size === 0) {
          this.query(id); // nächste Runde: FILE_HAVE bringt den Stand
        }
        break;
      }
      default:
        break;
    }
  }
}

module.exports = { SimFiles };
