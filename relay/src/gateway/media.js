'use strict';

/**
 * Medien der Netz-Chats (Plan „MeshUp-Bridges“ §5.4, §8, §10 P5) – das Gateway als Datei-Quelle und -Empfänger im
 * vorhandenen Datei-Protokoll der App (files/FileTransfers.kt, Frames FILE_QUERY 0x50 … FILE_CHUNK 0x53):
 *
 *  - **Netz → Geräte, groß:** Für ein Medium der Bridge (Direct Media, media.get) schickt das Gateway ein Datei-Angebot
 *    (FileOffer) mit eigenem Schlüssel, aber **ohne Block-Prüfsummen** – die kennt es erst, wenn es das Medium hat, und
 *    geladen wird erst auf Abruf: Fragt ein Gerät per FILE_QUERY nach der Datei (es hat das Angebot angenommen, von Hand
 *    oder automatisch), holt das Gateway das Medium von der Bridge, verschlüsselt es blockweise (ChaCha20-Poly1305, Nonce
 *    und AD wie FileTransfers) in seinen Speicher und meldet per FILE_HAVE, was da ist. Das Gerät prüft jeden Block über
 *    den AEAD-Tag statt der Prüfsumme (Netz-Chats, FileTransfers.registerIncoming verifyByKey). So zieht WhatsApp nichts,
 *    was niemand ansehen will, und ein Medium wird für alle eigenen Geräte nur einmal geholt.
 *  - **Netz → Geräte, klein:** Bilder, Sticker und Sprachnachrichten bis 600 KiB holt das Gateway sofort und legt sie in
 *    die Nachricht (wie MeshUp-Chats), mit Maßen bzw. Dauer und Wellenform; das macht gateway.js mit fetchBytes.
 *  - **Geräte → Netz:** Schickt ein Gerät ein Medium als Datei-Angebot (Video, große Datei, lange Sprachnachricht), lädt
 *    das Gateway die Blöcke wie jeder Empfänger von diesem Gerät (FILE_QUERY/REQUEST, Prüfsummen aus dem Angebot), danach
 *    reicht gateway.js die Datei per media.put an die Bridge.
 *  - **Speicher:** <data>/media/blobs/<fileId>.bin in der Block-Anordnung von FileTransfers (Block i an i·(Blockgröße+16)),
 *    Index in media.json. Begrenzt (Standard 2 GiB, das am längsten Ungenutzte fliegt zuerst) und mit Ablauf (Standard
 *    14 Tage ohne Abruf). Ein verdrängtes Medium lässt sich wieder holen, solange das Netz es hat – das Angebot bleibt
 *    gültig (Index-Einträge leben 120 Tage).
 *  - **Profil- und Gruppenbilder** holt das Gateway auf Anfrage eines Geräts (NetCommand „avatar“) und hält sie ebenfalls
 *    im Speicher, damit nicht jedes Gerät WhatsApp fragt.
 *  - **Mehrere Bridges** (bridges.js): Medien-URIs gelten nur bei der Bridge, die sie ausgegeben hat (signiert mit ihrem
 *    Schlüssel). Jeder Eintrag merkt sich seine Bridge (bridge), Abrufe gehen an sie; Einträge von früher (ohne) an die
 *    Bridge, die der Resolver des Gateways nennt.
 */
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const { JsonFile, ensureDir } = require('./store');
const { FrameType } = require('../mesh/securelink');

const KiB = 1024;
const MiB = 1024 * KiB;
/** Bilder, Sticker und Sprachnachrichten bis zu dieser Größe kommen in der Nachricht selbst (Plan §5.4). */
const INLINE_MAX = 600 * KiB;
/** Vorschaubilder in Datei-Angeboten (die App nimmt bis 200 KiB). */
const THUMB_MAX = 160 * KiB;
const AVATAR_MAX = 768 * KiB;
/** Größte Datei (FileTransfers.MAX_SIZE ist 2 GiB, WhatsApp nimmt bis 2000 MiB). */
const MAX_FILE = 2000 * MiB;
const MIN_CHUNK = 256 * KiB;
const MAX_CHUNK = 512 * KiB;
const MAX_QUERY = 256;
const MAX_REQUEST = 16;
const ANNOUNCE_EVERY = 4;
const INDEX_TTL_MS = 120 * 24 * 3600 * 1000;
/** Ein Gerät, das nach einer abgelaufenen Datei fragt, erfährt das höchstens so oft. */
const PROBLEM_REPEAT_MS = 60 * 1000;
/** Hochladen vom Gerät: so viele Blöcke gleichzeitig angefragt (wie INFLIGHT_LAN der App). */
const UPLOAD_INFLIGHT = 8;
const UPLOAD_REQUEST_TIMEOUT_MS = 20000;

/** Blockgröße wie FileTransfers.chunkSizeFor: 256 KiB, bei sehr großen Dateien mehr – höchstens 4096 Blöcke. */
function chunkSizeFor(size) {
  const minForCount = Math.ceil(size / 4096);
  const rounded = Math.ceil(minForCount / 65536) * 65536;
  return Math.min(Math.max(rounded, MIN_CHUNK), MAX_CHUNK);
}

/** Nonce je Block wie FileTransfers.nonce: 4 Null-Bytes + Blockindex (64 Bit, little endian). */
function nonce(index) {
  const out = Buffer.alloc(12);
  out.writeBigUInt64LE(BigInt(index), 4);
  return out;
}

/** Block verschlüsseln wie Crypto.aeadEncrypt (ChaCha20-Poly1305, AD = Datei-ID): Chiffretext ‖ Tag. */
function sealChunk(key, fileId, index, plain) {
  const c = crypto.createCipheriv('chacha20-poly1305', key, nonce(index), { authTagLength: 16 });
  c.setAAD(fileId, { plaintextLength: plain.length });
  return Buffer.concat([c.update(plain), c.final(), c.getAuthTag()]);
}

function openChunk(key, fileId, index, enc) {
  if (enc.length < 16) throw new Error('Block zu kurz');
  const d = crypto.createDecipheriv('chacha20-poly1305', key, nonce(index), { authTagLength: 16 });
  d.setAAD(fileId, { plaintextLength: enc.length - 16 });
  d.setAuthTag(enc.subarray(enc.length - 16));
  return Buffer.concat([d.update(enc.subarray(0, enc.length - 16)), d.final()]);
}

/** Bitfeld wie java.util.BitSet.toByteArray (Bit i in Byte i/8, niederwertigstes Bit zuerst; ohne Null-Bytes am Ende). */
class Bits {
  constructor(count, bytes = null) {
    this.count = count;
    this.buf = Buffer.alloc(Math.ceil(count / 8));
    if (bytes) Buffer.from(bytes).copy(this.buf, 0, 0, Math.min(bytes.length, this.buf.length));
  }

  has(i) {
    return i >= 0 && i < this.count && (this.buf[i >> 3] & (1 << (i & 7))) !== 0;
  }

  set(i) {
    this.buf[i >> 3] |= 1 << (i & 7);
  }

  cardinality() {
    let n = 0;
    for (let i = 0; i < this.count; i++) if (this.has(i)) n++;
    return n;
  }

  /** Erster fehlender Block ab 0 (count, wenn alle da sind). */
  firstMissing() {
    for (let i = 0; i < this.count; i++) if (!this.has(i)) return i;
    return this.count;
  }

  toJava() {
    let end = this.buf.length;
    while (end > 0 && this.buf[end - 1] === 0) end--;
    return Buffer.from(this.buf.subarray(0, end));
  }

  toString() {
    return this.buf.toString('base64');
  }

  static from(count, b64) {
    return new Bits(count, b64 ? Buffer.from(b64, 'base64') : null);
  }
}

/** Ein FileOffer-Objekt (payload.js, Klasse FileOffer) für einen Index-Eintrag. */
function offerOf(e, thumbnail = null) {
  return {
    fileId: Buffer.from(e.fileId, 'hex'),
    name: e.name,
    mime: e.mime,
    size: e.size,
    chunkSize: e.chunkSize,
    key: Buffer.from(e.key, 'hex'),
    hashes: e.hashes ? Buffer.from(e.hashes, 'base64') : Buffer.alloc(0),
    thumbnail: thumbnail && thumbnail.length <= THUMB_MAX ? thumbnail : null,
    width: e.width || 0,
    height: e.height || 0,
    durationMs: e.durationMs || 0,
  };
}

function safeName(name, fallback = 'Datei') {
  return (
    String(name || '')
      .replace(/[\\/:*?"<>|\u0000-\u001f]/g, '_')
      .trim()
      .slice(0, 120) || fallback
  );
}

class MediaError extends Error {
  constructor(code, message, retryable = false) {
    super(message || code);
    this.code = code;
    this.retryable = retryable;
  }
}

/** Bridge nicht da: Fehler, der sie nennt („Bridge für Snapchat nicht verbunden“). */
function notConnected(bridge) {
  return new MediaError('network_error', `${bridge?.title || 'Bridge'} nicht verbunden`, true);
}

class MediaStore {
  /**
   * @param {{dir: string, bridge: (name?: string|null, uri?: string) => import('./bridgelink').BridgeLink|null, maxBytes?: number, ttlMs?: number,
   *          now?: () => number, log?: Function, sendFrame: (device: string, type: number, body: Buffer) => boolean,
   *          onProblem?: (device: string, fileId: string, error: object|null) => void}} o
   */
  constructor({ dir, bridge, maxBytes = 2048 * MiB, ttlMs = 14 * 24 * 3600 * 1000, now = () => Date.now(), log = () => {}, sendFrame, onProblem = () => {} }) {
    this.dir = dir;
    this.blobs = path.join(dir, 'blobs');
    ensureDir(this.blobs);
    this.bridge = bridge;
    this.maxBytes = maxBytes;
    this.ttlMs = ttlMs;
    this.now = now;
    this.log = log;
    this.sendFrame = sendFrame;
    this.onProblem = onProblem;
    this.index = new JsonFile(path.join(dir, 'media.json'), {}, { delayMs: 1000 });
    this.index.data.files ??= {};
    this.index.data.avatars ??= {};
    /** fileId → Bits (im Speicher, gespiegelt in entry.have). */
    this.bits = new Map();
    /** fileId → Promise des laufenden Abrufs von der Bridge. */
    this.fetching = new Map();
    /** fileId → Set der Geräte, die nach der Datei gefragt haben (bekommen FILE_HAVE-Fortschritt). */
    this.interested = new Map();
    /** `${device}/${fileId}` → Zeitpunkt der letzten Problem-Meldung. */
    this.problemSent = new Map();
    /** fileId → laufendes Hochladen vom Gerät (siehe receiveOffer). */
    this.uploads = new Map();
    // Abrufe, die beim Beenden liefen, gelten als unterbrochen.
    for (const e of Object.values(this.index.data.files)) if (e.state === 'fetching') e.state = 'idle';
  }

  // ---------------------------------------------------------------- Index

  entry(fileId) {
    return this.index.data.files[fileId] || null;
  }

  bitsOf(e) {
    let b = this.bits.get(e.fileId);
    if (!b) {
      b = Bits.from(e.chunkCount, e.have);
      this.bits.set(e.fileId, b);
    }
    return b;
  }

  blobPath(fileId) {
    return path.join(this.blobs, `${fileId}.bin`);
  }

  stride(e) {
    return e.chunkSize + 16;
  }

  plainLength(e, index) {
    return Math.min(e.chunkSize, e.size - index * e.chunkSize);
  }

  isComplete(e) {
    return this.bitsOf(e).cardinality() >= e.chunkCount;
  }

  save() {
    this.index.save();
  }

  /**
   * Neues Angebot für ein Medium der Bridge (auf Abruf). size muss stimmen (Größe laut Netz); liefert das FileOffer-Objekt.
   * meta: {uri, name, mime, size, width, height, durationMs, chatId, eventId}
   */
  offerRemote(meta, thumbnail = null) {
    if (!(meta.size > 0) || meta.size > MAX_FILE) throw new MediaError('too_large', `Größe ${meta.size}`);
    const fileId = crypto.randomBytes(16).toString('hex');
    const chunkSize = chunkSizeFor(meta.size);
    const e = {
      fileId,
      key: crypto.randomBytes(32).toString('hex'),
      name: safeName(meta.name),
      mime: (meta.mime || 'application/octet-stream').slice(0, 100),
      size: meta.size,
      chunkSize,
      chunkCount: Math.ceil(meta.size / chunkSize),
      width: meta.width || 0,
      height: meta.height || 0,
      durationMs: meta.durationMs || 0,
      uri: meta.uri,
      bridge: meta.bridge || null,
      chatId: meta.chatId || null,
      eventId: meta.eventId || null,
      state: 'idle',
      have: '',
      createdAt: this.now(),
      lastUsed: this.now(),
    };
    this.index.data.files[fileId] = e;
    this.save();
    return offerOf(e, thumbnail);
  }

  /**
   * Angebot für Bytes, die das Gateway schon hat (z. B. eine Sprachnachricht, deren Größe das Netz nicht nannte):
   * gleich verschlüsselt im Speicher, mit Prüfsummen.
   */
  offerBytes(meta, bytes, thumbnail = null) {
    const fileId = crypto.randomBytes(16).toString('hex');
    const chunkSize = chunkSizeFor(bytes.length);
    const e = {
      fileId,
      key: crypto.randomBytes(32).toString('hex'),
      name: safeName(meta.name),
      mime: (meta.mime || 'application/octet-stream').slice(0, 100),
      size: bytes.length,
      chunkSize,
      chunkCount: Math.ceil(bytes.length / chunkSize),
      width: meta.width || 0,
      height: meta.height || 0,
      durationMs: meta.durationMs || 0,
      uri: meta.uri || null,
      bridge: meta.bridge || null,
      chatId: meta.chatId || null,
      eventId: meta.eventId || null,
      state: 'ok',
      have: '',
      createdAt: this.now(),
      lastUsed: this.now(),
    };
    const fd = fs.openSync(this.blobPath(fileId), 'w', 0o600);
    const hashes = [];
    try {
      for (let i = 0; i < e.chunkCount; i++) {
        const enc = sealChunk(Buffer.from(e.key, 'hex'), Buffer.from(fileId, 'hex'), i, bytes.subarray(i * chunkSize, Math.min(bytes.length, (i + 1) * chunkSize)));
        fs.writeSync(fd, enc, 0, enc.length, i * (chunkSize + 16));
        hashes.push(crypto.createHash('sha256').update(enc).digest());
        this.bitsOf(e).set(i);
      }
    } finally {
      fs.closeSync(fd);
    }
    e.hashes = Buffer.concat(hashes).toString('base64');
    e.have = this.bitsOf(e).toString();
    this.index.data.files[fileId] = e;
    this.save();
    return offerOf(e, thumbnail);
  }

  /**
   * Ein vom Gerät hochgeladenes Angebot (mit Prüfsummen) als servierbaren Eintrag behalten – für das Echo an die anderen
   * eigenen Geräte (dieselbe Datei, dieselben Schlüssel).
   */
  adoptUpload(offer) {
    const e = this.entry(Buffer.from(offer.fileId).toString('hex'));
    if (e) {
      e.upload = false;
      e.lastUsed = this.now();
      this.save();
    }
    return e;
  }

  // ---------------------------------------------------------------- Netz → Geräte: Abruf

  /**
   * Medium klein ganz holen (Inline, Vorschaubild, Profilbild) – von der Bridge bridge (Name), sonst der, die der Resolver
   * für die URI nennt. Wirft MediaError (code wie der Bridge-Link).
   */
  async fetchBytes(uri, { max = INLINE_MAX, request = false, noRequest = true, timeoutMs = 30000, bridge: from = null } = {}) {
    const bridge = this.bridge(from, uri);
    if (!bridge?.connected) throw notConnected(bridge);
    const parts = [];
    let total = 0;
    let mime = '';
    let tooLarge = false;
    try {
      await bridge.request('media.get', { uri, ...(request ? { request: true } : noRequest ? { noRequest: true } : {}) }, {
        timeoutMs,
        idle: true,
        onChunk: (c) => {
          if (c.mime) mime = c.mime;
          if (c.size > max) tooLarge = true;
          if (tooLarge) return;
          const data = Buffer.from(c.data || []);
          total += data.length;
          if (total > max) {
            tooLarge = true;
            return;
          }
          parts.push(data);
        },
      });
    } catch (err) {
      throw new MediaError(err.code || 'internal', err.message, !!err.retryable);
    }
    if (tooLarge) throw new MediaError('too_large', `größer als ${max} Byte`);
    return { bytes: Buffer.concat(parts), mime };
  }

  /**
   * Medium eines Angebots von der Bridge in den Speicher holen (verschlüsselt, blockweise). Läuft je Datei höchstens
   * einmal; request = beim Handy nachfordern (NetCommand media_request).
   */
  fetch(e, { request = false } = {}) {
    const running = this.fetching.get(e.fileId);
    if (running) return running;
    if (!e.uri) return Promise.reject(new MediaError('no_such_event', 'Keine Quelle'));
    const p = this.doFetch(e, { request }).finally(() => this.fetching.delete(e.fileId));
    this.fetching.set(e.fileId, p);
    return p;
  }

  async doFetch(e, { request }) {
    const bridge = this.bridge(e.bridge, e.uri);
    if (!bridge?.connected) throw notConnected(bridge);
    const bits = this.bitsOf(e);
    if (this.isComplete(e)) return e;
    e.state = 'fetching';
    e.error = null;
    this.save();
    const key = Buffer.from(e.key, 'hex');
    const fileId = Buffer.from(e.fileId, 'hex');
    // Schon vorhandene Blöcke am Anfang nicht noch einmal über den Link schicken lassen.
    const startIndex = bits.firstMissing();
    let index = startIndex;
    let offset = startIndex * e.chunkSize;
    let pending = [];
    let pendingLen = 0;
    let since = 0;
    const fd = fs.openSync(this.blobPath(e.fileId), fs.existsSync(this.blobPath(e.fileId)) ? 'r+' : 'w+', 0o600);
    const flushBlock = (plain) => {
      if (index >= e.chunkCount) throw new MediaError('too_large', 'Medium größer als angekündigt');
      if (!bits.has(index)) {
        const enc = sealChunk(key, fileId, index, plain);
        fs.writeSync(fd, enc, 0, enc.length, index * this.stride(e));
        bits.set(index);
        if (++since >= ANNOUNCE_EVERY) {
          since = 0;
          this.announce(e);
        }
      }
      index++;
    };
    let failure = null;
    try {
      await bridge.request('media.get', { uri: e.uri, ...(offset ? { offset } : {}), ...(request ? { request: true } : { noRequest: true }) }, {
        timeoutMs: 120000,
        idle: true,
        onChunk: (c) => {
          if (failure) return;
          try {
            const data = Buffer.from(c.data || []);
            if (c.size && c.size !== e.size) throw new MediaError('internal', `Größe ${c.size} statt ${e.size}`);
            offset += data.length;
            pending.push(data);
            pendingLen += data.length;
            while (pendingLen >= e.chunkSize) {
              const all = Buffer.concat(pending);
              flushBlock(all.subarray(0, e.chunkSize));
              pending = [all.subarray(e.chunkSize)];
              pendingLen = pending[0].length;
            }
            if (c.last && pendingLen > 0) {
              flushBlock(Buffer.concat(pending));
              pending = [];
              pendingLen = 0;
            }
          } catch (err) {
            failure = err;
          }
        },
      });
    } catch (err) {
      failure = failure || new MediaError(err.code || 'internal', err.message, !!err.retryable);
    } finally {
      fs.closeSync(fd);
    }
    e.have = bits.toString();
    if (!failure && !this.isComplete(e)) failure = new MediaError('internal', `unvollständig (${bits.cardinality()}/${e.chunkCount} Blöcke, ${offset} Byte)`);
    if (failure) {
      e.state = failure.code === 'media_expired' ? 'expired' : 'failed';
      e.error = { code: failure.code, message: failure.message, retryable: !!failure.retryable };
      this.save();
      this.log(`Medium ${e.fileId.slice(0, 8)} (${e.mime}, ${e.size} Byte): ${failure.message}`);
      this.reportProblem(e);
      throw failure;
    }
    e.state = 'ok';
    e.error = null;
    e.lastUsed = this.now();
    this.save();
    this.announce(e);
    this.log(`Medium ${e.fileId.slice(0, 8)} geholt (${e.mime}, ${e.size} Byte)`);
    this.enforceLimit();
    return e;
  }

  /** Fortschritt an alle Geräte, die nach der Datei gefragt haben. */
  announce(e) {
    const set = this.interested.get(e.fileId);
    if (!set?.size) return;
    const body = this.packHave([e]);
    for (const device of set) this.sendFrame(device, FrameType.FILE_HAVE, body);
  }

  /** Abgelaufen bzw. gescheitert: die fragenden Geräte erfahren es (NetResult „file:<id>“, gateway.js). */
  reportProblem(e) {
    for (const device of this.interested.get(e.fileId) || []) this.problemTo(device, e);
  }

  problemTo(device, e) {
    const k = `${device}/${e.fileId}`;
    const last = this.problemSent.get(k) || 0;
    if (this.now() - last < PROBLEM_REPEAT_MS) return;
    this.problemSent.set(k, this.now());
    if (this.problemSent.size > 5000) this.problemSent.clear();
    this.onProblem(device, e.fileId, e.error);
  }

  /** Beim Handy nachfordern (NetCommand media_request): erneut holen mit request: true. */
  async request(fileId) {
    const e = this.entry(fileId);
    if (!e) throw new MediaError('no_such_event', 'Datei unbekannt');
    if (this.isComplete(e)) return e;
    await this.running(e);
    e.state = 'idle';
    e.error = null;
    for (const k of this.problemSent.keys()) if (k.endsWith(`/${fileId}`)) this.problemSent.delete(k);
    return this.fetch(e, { request: true });
  }

  async running(e) {
    try {
      await this.fetching.get(e.fileId);
    } catch {
      // egal: gleich neu
    }
  }

  packHave(entries) {
    const parts = [];
    const head = Buffer.alloc(2);
    head.writeUInt16BE(entries.length);
    parts.push(head);
    for (const e of entries) {
      parts.push(Buffer.from(e.fileId, 'hex'));
      if (this.isComplete(e)) {
        parts.push(Buffer.from([1, 0, 0]));
      } else {
        const bits = this.bitsOf(e).toJava();
        const h = Buffer.alloc(3);
        h[0] = 0;
        h.writeUInt16BE(bits.length, 1);
        parts.push(h, bits);
      }
    }
    return Buffer.concat(parts);
  }

  // ---------------------------------------------------------------- FILE-Frames

  /** FILE_QUERY eines eigenen Geräts: was da ist melden, Fehlendes holen (das Gerät hat das Angebot angenommen). */
  onQuery(device, body) {
    const count = Math.min(body.readUInt16BE(0), MAX_QUERY);
    const known = [];
    for (let i = 0; i < count; i++) {
      const id = body.subarray(2 + i * 16, 18 + i * 16).toString('hex');
      const e = this.entry(id);
      if (!e || e.upload) continue;
      let set = this.interested.get(id);
      if (!set) this.interested.set(id, (set = new Set()));
      set.add(device);
      e.lastUsed = this.now();
      if (this.bitsOf(e).cardinality() > 0) known.push(e);
      if (this.isComplete(e)) continue;
      if (e.state === 'expired' || (e.state === 'failed' && e.error && !e.error.retryable)) {
        this.problemTo(device, e);
        continue;
      }
      this.fetch(e).catch(() => {});
    }
    if (known.length) this.sendFrame(device, FrameType.FILE_HAVE, this.packHave(known));
    if (count) this.save();
  }

  /** FILE_REQUEST: Blöcke verschicken, die da sind. */
  onRequest(device, body) {
    const id = body.subarray(0, 16).toString('hex');
    const count = Math.min(body.readUInt16BE(16), MAX_REQUEST);
    const e = this.entry(id);
    if (!e || e.upload) {
      // Unbekannt: leer antworten, damit das Gerät woanders fragt (wie FileTransfers.onRequest).
      this.sendFrame(device, FrameType.FILE_HAVE, Buffer.concat([Buffer.from([0, 1]), body.subarray(0, 16), Buffer.from([0, 0, 0])]));
      return;
    }
    const bits = this.bitsOf(e);
    let fd = null;
    try {
      for (let i = 0; i < count; i++) {
        const index = body.readInt32BE(18 + i * 4);
        if (index < 0 || index >= e.chunkCount || !bits.has(index)) continue;
        fd ??= fs.openSync(this.blobPath(id), 'r');
        const len = this.plainLength(e, index) + 16;
        const frame = Buffer.alloc(20 + len);
        body.copy(frame, 0, 0, 16);
        frame.writeInt32BE(index, 16);
        fs.readSync(fd, frame, 20, len, index * this.stride(e));
        this.sendFrame(device, FrameType.FILE_CHUNK, frame);
      }
    } catch (err) {
      this.log(`Datei ${id.slice(0, 8)}: Block nicht lesbar (${err.message})`);
    } finally {
      if (fd != null) fs.closeSync(fd);
    }
    e.lastUsed = this.now();
  }

  /** FILE_HAVE eines Geräts: Antwort auf das eigene FILE_QUERY beim Hochladen. */
  onHave(device, body) {
    const count = Math.min(body.readUInt16BE(0), MAX_QUERY);
    let pos = 2;
    for (let i = 0; i < count && pos + 19 <= body.length; i++) {
      const id = body.subarray(pos, pos + 16).toString('hex');
      const flags = body[pos + 16];
      const len = body.readUInt16BE(pos + 17);
      const bits = body.subarray(pos + 19, pos + 19 + len);
      pos += 19 + len;
      const up = this.uploads.get(id);
      if (!up || up.device !== device) continue;
      up.sourceBits = flags & 1 ? null : new Bits(up.entry.chunkCount, bits);
      up.sourceKnown = flags & 1 || len > 0;
      this.pump(up);
    }
  }

  /** FILE_CHUNK eines Geräts beim Hochladen: prüfen (Prüfsumme aus dem Angebot) und ablegen. */
  onChunk(device, body) {
    if (body.length < 36) return;
    const id = body.subarray(0, 16).toString('hex');
    const index = body.readInt32BE(16);
    const up = this.uploads.get(id);
    if (!up || up.device !== device) return;
    const e = up.entry;
    up.inflight.delete(index);
    const bits = this.bitsOf(e);
    if (index < 0 || index >= e.chunkCount || bits.has(index)) return;
    const data = body.subarray(20);
    if (data.length !== this.plainLength(e, index) + 16) return;
    const expected = Buffer.from(e.hashes, 'base64').subarray(index * 32, index * 32 + 32);
    if (!crypto.timingSafeEqual(crypto.createHash('sha256').update(data).digest(), expected)) {
      this.log(`Hochladen ${id.slice(0, 8)}: falscher Block ${index}`);
      return;
    }
    const fd = fs.openSync(this.blobPath(id), fs.existsSync(this.blobPath(id)) ? 'r+' : 'w+', 0o600);
    try {
      fs.writeSync(fd, data, 0, data.length, index * this.stride(e));
    } finally {
      fs.closeSync(fd);
    }
    bits.set(index);
    up.lastProgress = this.now();
    if (bits.cardinality() % 32 === 0) {
      e.have = bits.toString();
      this.save();
    }
    if (this.isComplete(e)) this.finishUpload(up);
    else this.pump(up);
  }

  // ---------------------------------------------------------------- Geräte → Netz: Hochladen

  /**
   * Datei-Angebot eines eigenen Geräts herunterladen (wie ein Empfänger) und entschlüsselt als Datei liefern.
   * Liefert {path, size, mime, name}; die Datei löscht der Aufrufer (releasePlain).
   */
  receiveOffer(device, offer) {
    const fileId = Buffer.from(offer.fileId).toString('hex');
    const running = this.uploads.get(fileId);
    if (running) return running.promise;
    if (Buffer.from(offer.fileId).length !== 16 || Buffer.from(offer.key).length !== 32) return Promise.reject(new MediaError('bad_request', 'Angebot ungültig'));
    if (!(offer.size > 0) || offer.size > MAX_FILE) return Promise.reject(new MediaError('too_large', 'Datei zu groß für das Netz'));
    if (offer.chunkSize < 64 * KiB || offer.chunkSize > MAX_CHUNK) return Promise.reject(new MediaError('bad_request', 'Blockgröße ungültig'));
    const chunkCount = Math.ceil(offer.size / offer.chunkSize);
    if (Buffer.from(offer.hashes).length !== chunkCount * 32) return Promise.reject(new MediaError('bad_request', 'Prüfsummen fehlen'));
    let e = this.entry(fileId);
    if (!e) {
      e = {
        fileId,
        key: Buffer.from(offer.key).toString('hex'),
        hashes: Buffer.from(offer.hashes).toString('base64'),
        name: safeName(offer.name),
        mime: String(offer.mime || 'application/octet-stream').slice(0, 100),
        size: offer.size,
        chunkSize: offer.chunkSize,
        chunkCount,
        width: offer.width || 0,
        height: offer.height || 0,
        durationMs: offer.durationMs || 0,
        uri: null,
        upload: true,
        state: 'uploading',
        have: '',
        createdAt: this.now(),
        lastUsed: this.now(),
      };
      this.index.data.files[fileId] = e;
      this.save();
    }
    const up = { entry: e, device, inflight: new Map(), sourceBits: undefined, sourceKnown: false, lastProgress: this.now() };
    up.promise = new Promise((resolve, reject) => {
      up.resolve = resolve;
      up.reject = reject;
    });
    this.uploads.set(fileId, up);
    if (this.isComplete(e)) this.finishUpload(up);
    else this.queryUpload(up);
    return up.promise;
  }

  queryUpload(up) {
    const body = Buffer.alloc(18);
    body.writeUInt16BE(1, 0);
    Buffer.from(up.entry.fileId, 'hex').copy(body, 2);
    up.queriedAt = this.now();
    this.sendFrame(up.device, FrameType.FILE_QUERY, body);
  }

  /** Fehlende Blöcke anfordern, höchstens UPLOAD_INFLIGHT gleichzeitig. */
  pump(up) {
    const e = up.entry;
    if (!up.sourceKnown) return;
    const now = this.now();
    for (const [i, at] of up.inflight) if (now - at > UPLOAD_REQUEST_TIMEOUT_MS) up.inflight.delete(i);
    const bits = this.bitsOf(e);
    const picks = [];
    for (let i = 0; i < e.chunkCount && picks.length + up.inflight.size < UPLOAD_INFLIGHT; i++) {
      if (bits.has(i) || up.inflight.has(i)) continue;
      if (up.sourceBits && !up.sourceBits.has(i)) continue;
      picks.push(i);
    }
    if (!picks.length) return;
    for (let k = 0; k < picks.length; k += MAX_REQUEST) {
      const part = picks.slice(k, k + MAX_REQUEST);
      const body = Buffer.alloc(18 + part.length * 4);
      Buffer.from(e.fileId, 'hex').copy(body, 0);
      body.writeUInt16BE(part.length, 16);
      part.forEach((idx, j) => body.writeInt32BE(idx, 18 + j * 4));
      if (!this.sendFrame(up.device, FrameType.FILE_REQUEST, body)) return;
      for (const idx of part) up.inflight.set(idx, now);
    }
  }

  /** Alle Blöcke da: entschlüsselt in eine Datei unter media/plain/. */
  finishUpload(up) {
    const e = up.entry;
    if (up.finished) return;
    up.finished = true;
    e.have = this.bitsOf(e).toString();
    e.state = 'ok';
    this.save();
    try {
      const plainDir = path.join(this.dir, 'plain');
      ensureDir(plainDir);
      const out = path.join(plainDir, `${e.fileId}-${crypto.randomBytes(4).toString('hex')}`);
      const key = Buffer.from(e.key, 'hex');
      const fileId = Buffer.from(e.fileId, 'hex');
      const src = fs.openSync(this.blobPath(e.fileId), 'r');
      const dst = fs.openSync(out, 'w', 0o600);
      try {
        for (let i = 0; i < e.chunkCount; i++) {
          const len = this.plainLength(e, i) + 16;
          const enc = Buffer.alloc(len);
          fs.readSync(src, enc, 0, len, i * this.stride(e));
          fs.writeSync(dst, openChunk(key, fileId, i, enc));
        }
      } finally {
        fs.closeSync(src);
        fs.closeSync(dst);
      }
      this.uploads.delete(e.fileId);
      up.resolve({ path: out, size: e.size, mime: e.mime, name: e.name, fileId: e.fileId });
    } catch (err) {
      this.uploads.delete(e.fileId);
      up.reject(new MediaError('internal', `Entschlüsseln: ${err.message}`));
    }
  }

  releasePlain(file) {
    if (!file) return;
    try {
      fs.unlinkSync(file);
    } catch {
      // schon weg
    }
  }

  /** Verbindung zu einem Gerät steht (wieder): laufende Uploads von dort neu anfragen. */
  onSession(device) {
    for (const up of this.uploads.values()) {
      if (up.device !== device) continue;
      up.inflight.clear();
      up.sourceKnown = false;
      this.queryUpload(up);
    }
  }

  onSessionClosed(device) {
    for (const set of this.interested.values()) set.delete(device);
    for (const up of this.uploads.values()) if (up.device === device) up.inflight.clear();
  }

  /** Regelmäßig: hängende Uploads neu anfragen, Ablauf und Größe durchsetzen. */
  tick() {
    const now = this.now();
    for (const up of this.uploads.values()) {
      if (now - up.lastProgress > UPLOAD_REQUEST_TIMEOUT_MS && now - (up.queriedAt || 0) > UPLOAD_REQUEST_TIMEOUT_MS) {
        up.inflight.clear();
        up.sourceKnown = false;
        this.queryUpload(up);
      } else {
        this.pump(up);
      }
    }
  }

  cancelUpload(fileId, reason) {
    const up = this.uploads.get(fileId);
    if (!up) return;
    this.uploads.delete(fileId);
    up.reject(new MediaError('timeout', reason, true));
  }

  // ---------------------------------------------------------------- Profilbilder

  /** Profil- bzw. Gruppenbild (mxc-URI der Bridge) – aus dem Speicher oder von der Bridge. */
  /** Profil- bzw. Gruppenbild (aus dem Speicher bzw. von der Bridge bridge, sonst der zur URI). */
  async avatar(uri, bridge = null) {
    const k = crypto.createHash('sha256').update(String(uri)).digest('hex').slice(0, 32);
    const a = this.index.data.avatars[k];
    const file = path.join(this.blobs, `avatar-${k}`);
    if (a && fs.existsSync(file)) {
      a.lastUsed = this.now();
      this.save();
      return { bytes: fs.readFileSync(file), mime: a.mime };
    }
    const { bytes, mime } = await this.fetchBytes(uri, { max: AVATAR_MAX, noRequest: false, bridge });
    fs.writeFileSync(file, bytes, { mode: 0o600 });
    this.index.data.avatars[k] = { uri, mime, size: bytes.length, createdAt: this.now(), lastUsed: this.now() };
    this.save();
    return { bytes, mime };
  }

  // ---------------------------------------------------------------- Ablauf und Größe

  usedBytes() {
    let total = 0;
    for (const e of Object.values(this.index.data.files)) if (e.have) total += this.bitsOf(e).cardinality() * this.stride(e);
    for (const a of Object.values(this.index.data.avatars)) total += a.size || 0;
    return total;
  }

  dropBlob(e) {
    try {
      fs.unlinkSync(this.blobPath(e.fileId));
    } catch {
      // schon weg
    }
    this.bits.delete(e.fileId);
    e.have = '';
    if (e.state === 'ok') e.state = 'idle';
  }

  /** Das am längsten Ungenutzte verdrängen, bis die Grenze eingehalten ist (laufende Abrufe und Uploads bleiben). */
  enforceLimit() {
    let used = this.usedBytes();
    if (used <= this.maxBytes) return 0;
    const candidates = Object.values(this.index.data.files)
      .filter((e) => e.have && !this.fetching.has(e.fileId) && !this.uploads.has(e.fileId))
      .sort((a, b) => (a.lastUsed || 0) - (b.lastUsed || 0));
    let n = 0;
    for (const e of candidates) {
      if (used <= this.maxBytes) break;
      used -= this.bitsOf(e).cardinality() * this.stride(e);
      this.dropBlob(e);
      n++;
    }
    if (n) {
      this.save();
      this.log(`Medien: ${n} verdrängt (Grenze ${Math.round(this.maxBytes / MiB)} MiB)`);
    }
    return n;
  }

  sweep() {
    const now = this.now();
    let n = 0;
    for (const [id, e] of Object.entries(this.index.data.files)) {
      if (this.fetching.has(id) || this.uploads.has(id)) continue;
      if (e.have && now - (e.lastUsed || 0) > this.ttlMs) {
        this.dropBlob(e);
        n++;
      }
      if (now - (e.lastUsed || e.createdAt || 0) > INDEX_TTL_MS || (e.upload && now - (e.createdAt || 0) > 3 * 24 * 3600 * 1000)) {
        this.dropBlob(e);
        delete this.index.data.files[id];
        n++;
      }
    }
    for (const [k, a] of Object.entries(this.index.data.avatars)) {
      if (now - (a.lastUsed || 0) > this.ttlMs) {
        try {
          fs.unlinkSync(path.join(this.blobs, `avatar-${k}`));
        } catch {
          // schon weg
        }
        delete this.index.data.avatars[k];
        n++;
      }
    }
    // Reste früherer Läufe (entschlüsselte Uploads, Dateien ohne Eintrag).
    for (const dir of [path.join(this.dir, 'plain')]) {
      let names = [];
      try {
        names = fs.readdirSync(dir);
      } catch {
        continue;
      }
      for (const name of names) {
        const f = path.join(dir, name);
        try {
          if (now - fs.statSync(f).mtimeMs > 24 * 3600 * 1000) fs.unlinkSync(f);
        } catch {
          // egal
        }
      }
    }
    n += this.enforceLimit();
    if (n) this.save();
    return n;
  }

  stats() {
    const files = Object.values(this.index.data.files);
    return {
      files: files.length,
      stored: files.filter((e) => e.have).length,
      bytes: this.usedBytes(),
      maxBytes: this.maxBytes,
      fetching: this.fetching.size,
      uploads: this.uploads.size,
      avatars: Object.keys(this.index.data.avatars).length,
    };
  }

  flush() {
    this.index.flush();
  }
}

module.exports = { MediaStore, MediaError, Bits, chunkSizeFor, nonce, sealChunk, openChunk, offerOf, INLINE_MAX, THUMB_MAX, AVATAR_MAX, MAX_FILE };
