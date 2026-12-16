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
 *  - **Netz → Geräte, Größe unbekannt:** holt das Gateway gleich ganz (fetchToStore, bis 64 MiB) – blockweise verschlüsselt
 *    auf die Platte wie doFetch, nicht in den Speicher; wird es größer, bricht es ab (media.get max).
 *  - **Geräte → Netz:** Schickt ein Gerät ein Medium als Datei-Angebot (Video, große Datei, lange Sprachnachricht), lädt
 *    das Gateway die Blöcke wie jeder Empfänger von diesem Gerät (FILE_QUERY/REQUEST, Prüfsummen aus dem Angebot), danach
 *    reicht gateway.js die Datei per media.put an die Bridge – blockweise aus dem Speicher entschlüsselt (plainChunks),
 *    ohne Klartext auf der Platte. Kommt vom Gerät 10 min lang nichts (während es verbunden ist) bzw. bis zur Frist der
 *    Sendung nicht alles, scheitert das Hochladen (tick).
 *  - **Speicher:** <data>/media/blobs/<fileId>.bin in der Block-Anordnung von FileTransfers (Block i an i·(Blockgröße+16)),
 *    Index in media.json. Begrenzt (Standard 2 GiB, das am längsten Ungenutzte fliegt zuerst) und mit Ablauf (Standard
 *    14 Tage ohne Abruf). Ein verdrängtes Medium lässt sich wieder holen, solange das Netz es hat – das Angebot bleibt
 *    gültig; nach 30 Tagen ohne Abruf (NO_BLOB_TTL_MS) wandert es aus dem Index in die Ablage. „Zuletzt benutzt“ steht
 *    nur im Speicher und geht alle zehn Minuten (sweep) bzw. beim Beenden in media.json – früher schrieb jedes FILE_QUERY
 *    die ganze Datei.
 *  - **Ablage** (archive.jsonl): Was aus dem Index fällt, bleibt als eine Zeile mit Schlüssel und Adresse liegen (nur
 *    angehängt, nie neu geschrieben) – fragt ein Gerät nach Monaten doch noch nach einem alten Bild, steht der Eintrag wieder
 *    im Index (revive) und das Medium wird neu geholt. Früher war das Angebot nach 30 Tagen für immer verloren: Das Gerät
 *    fragte ins Leere und blieb bei 0 %. Für Angebote aus dieser Zeit gibt es restore (NetCommand „media_restore“): Das
 *    Gerät nennt Datei-ID, Schlüssel und Nachricht, die Bridge die Adresse neu (medialocate.v1).
 *  - **Status** (expiresAt im Eintrag, 24 h ab der Zeit des Netzes): Danach löscht sweep Blob, Schlüssel und Adresse, und wer
 *    noch fragt, erfährt „abgelaufen“ (expire) – unabhängig von „zuletzt benutzt“, ein Status lebt nicht länger als im Netz.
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
const { ByteQueue } = require('./bytequeue');
const { FrameType } = require('../mesh/securelink');

const KiB = 1024;
const MiB = 1024 * KiB;
/** Bilder, Sticker und Sprachnachrichten bis zu dieser Größe kommen in der Nachricht selbst (Plan §5.4). */
const INLINE_MAX = 600 * KiB;
/** Vorschaubilder in Datei-Angeboten (die App nimmt bis 200 KiB). */
const THUMB_MAX = 160 * KiB;
/**
 * Profil- und Gruppenbilder gehen als Base64 im NetResult (ein Drittel mehr) in einem Umschlag (Envelope.MAX_SIZE 768 KiB):
 * Über ~575 KiB passte es nicht mehr – das Bild blieb im Speicher, und jeder Versuch scheiterte wieder. 512 KiB ergeben
 * ~683 KiB Base64 samt Rest, mit Luft.
 */
const AVATAR_MAX = 512 * KiB;
/** Zu große Profilbilder: so lange nicht erneut bei der Bridge fragen. */
const AVATAR_REFUSE_MS = 60 * 60 * 1000;
/** Größte Datei (FileTransfers.MAX_SIZE ist 2 GiB, WhatsApp nimmt bis 2000 MiB). */
const MAX_FILE = 2000 * MiB;
const MIN_CHUNK = 256 * KiB;
const MAX_CHUNK = 512 * KiB;
const MAX_QUERY = 256;
const MAX_REQUEST = 16;
const ANNOUNCE_EVERY = 4;
/** Index-Einträge leben höchstens so lange (seit der letzten Nutzung). */
const INDEX_TTL_MS = 120 * 24 * 3600 * 1000;
/**
 * Einträge ohne Blob (nie abgerufen bzw. verdrängt) so lange nach der letzten Nutzung: Die meisten Angebote im Verlauf will
 * nie jemand – bei 120 Tagen wuchs media.json auf viele MB, und jede Änderung schrieb alles neu.
 */
const NO_BLOB_TTL_MS = 30 * 24 * 3600 * 1000;
/** Was ein Eintrag der Ablage (archive.jsonl) behält – genug, um das Medium wieder zu holen und dem Gerät zu schicken. */
const ARCHIVE_FIELDS = ['fileId', 'key', 'name', 'mime', 'size', 'chunkSize', 'chunkCount', 'width', 'height', 'durationMs', 'uri', 'bridge', 'chatId', 'eventId', 'createdAt'];
/** Abgelaufene Status (expire) bleiben als Eintrag ohne Schlüssel so lange, damit Fragende „abgelaufen“ erfahren. */
const EXPIRED_KEEP_MS = 3 * 24 * 3600 * 1000;
/** Ein Gerät, das nach einer abgelaufenen Datei fragt, erfährt das höchstens so oft. */
const PROBLEM_REPEAT_MS = 60 * 1000;
/** Hochladen vom Gerät: so viele Blöcke gleichzeitig angefragt (wie INFLIGHT_LAN der App). */
const UPLOAD_INFLIGHT = 8;
const UPLOAD_REQUEST_TIMEOUT_MS = 20000;
/** Hochladen vom Gerät: so lange ohne neuen Block, während es verbunden ist, dann scheitert es. */
const UPLOAD_STALL_MS = 10 * 60 * 1000;
/** Medium ohne Größe (fetchToStore) bzw. auf Abruf (doFetch): Gesamtfrist trotz Frist je Block. */
const STORE_FETCH_TOTAL_MS = 10 * 60 * 1000;
const FETCH_TOTAL_MS = 60 * 60 * 1000;

/** Meldung an Fragende nach dem Ablauf eines Status. */
const EXPIRED_TEXT = 'Status abgelaufen';

/**
 * „Beim Handy nachfordern“ (media_request): Bei WhatsApp lädt das Handy ein altes Medium neu hoch – aber oft erst, wenn
 * WhatsApp dort offen ist. Die Bridge wartet darauf nur 30 s („Phone did not respond in time“); früher gab das Gateway dann
 * auf, die App zeigte „Bridge gerade nicht erreichbar“, und das nächste Nachfordern wartete wieder nur 30 s. Jetzt wartet
 * das Gateway so lange weiter und fragt in Abständen nach (PHONE_POLL_MS, danach immer der letzte). Antwortet das Handy,
 * holt es das Medium und meldet es allen eigenen Geräten (onRecovered) – auch wenn niemand mehr im Chat ist.
 */
const PHONE_WAIT_MS = 24 * 3600 * 1000;
const PHONE_POLL_MS = [60 * 1000, 2 * 60 * 1000, 5 * 60 * 1000, 15 * 60 * 1000];
/** Fragt ein Gerät nach so einer Datei (Chat offen), sieht das Gateway frühestens so lange nach der letzten Nachfrage nach. */
const PHONE_QUERY_POLL_MS = 60 * 1000;
/** Höchstens so viele Nachfragen gleichzeitig – jede hält die Bridge bis zu 30 s. */
const PHONE_POLLS = 2;

/**
 * Alte WhatsApp-Medien (Kopie auf dem Server weg): Das Handy lädt sie auf Nachfrage zwar neu hoch, verschlüsselt sie dabei
 * aber seit Herbst 2026 mit einem neuen Schlüssel, den kein verknüpftes Gerät erfährt – die Datei passt nicht mehr zur
 * Nachricht (mautrix: „Media on WhatsApp servers doesn't match the message“; whatsapp-rust #2133, zapo #286, am 2026-12-16
 * mit den Bildern des Nutzers nachgeprüft). „Beim Handy nachfordern“ führt so nie zum Ziel. Die Geräte erfahren deshalb
 * statt media_expired (dafür zeigt die App den Knopf) PHONE_ONLY_CODE mit PHONE_ONLY_TEXT (ältere Apps zeigen „Nicht
 * geladen: …“ ohne Knopf). Ändert WhatsApp das wieder: Option phoneReupload (Gateway: mediaPhoneReupload).
 */
const PHONE_ONLY_CODE = 'media_phone_only';
const PHONE_ONLY_TEXT = 'nur noch in WhatsApp auf dem Handy – WhatsApp gibt alte Medien nicht mehr an verknüpfte Geräte heraus';
const REKEYED = /doesn't match the message/;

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

/** Fehler des Bridge-Links (LinkError) bzw. von onChunk als MediaError (code und retryable bleiben). */
function asMediaError(err) {
  return err instanceof MediaError ? err : new MediaError(err?.code || 'internal', err?.message, !!err?.retryable);
}

/** Bridge nicht da: Fehler, der sie nennt („Bridge für Snapchat nicht verbunden“). */
function notConnected(bridge) {
  return new MediaError('network_error', `${bridge?.title || 'Bridge'} nicht verbunden`, true);
}

class MediaStore {
  /**
   * @param {{dir: string, bridge: (name?: string|null, uri?: string) => import('./bridgelink').BridgeLink|null, maxBytes?: number, ttlMs?: number,
   *          now?: () => number, log?: Function, sendFrame: (device: string, type: number, body: Buffer) => boolean,
   *          onProblem?: (device: string, fileId: string, error: object|null) => void, connected?: (device: string) => boolean}} o
   *   connected: Ist das Gerät gerade verbunden? (Hochladen: Stille zählt nur dann als „hängt“.)
   */
  constructor({ dir, bridge, maxBytes = 2048 * MiB, ttlMs = 14 * 24 * 3600 * 1000, now = () => Date.now(), log = () => {}, sendFrame, onProblem = () => {}, onRecovered = () => {}, connected = () => true, phonePollMs = PHONE_POLL_MS, phoneReupload = false }) {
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
    this.onRecovered = onRecovered;
    this.connected = connected;
    this.phonePollMs = phonePollMs;
    this.phoneReupload = phoneReupload;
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
    /** fileId → Zahl der Leser (fertiger Upload, der gerade zur Bridge geht): nicht verdrängen. */
    this.pinned = new Map();
    /** Profilbild (Schlüssel) → bis wann es als zu groß gilt (nicht erneut holen). */
    this.avatarRefused = new Map();
    /** Ablage: fileId → [Anfang, Länge] der Zeile in archive.jsonl. */
    this.archivePath = path.join(dir, 'archive.jsonl');
    this.archived = new Map();
    this.loadArchive();
    /** Nachgeforderte Dateien, bei denen das Gateway noch auf das Handy wartet (e.phoneWait, siehe PHONE_WAIT_MS). */
    this.phoneWaiting = new Set();
    for (const e of Object.values(this.index.data.files)) {
      // Abrufe, die beim Beenden liefen, gelten als unterbrochen.
      if (e.state === 'fetching') e.state = e.phoneWait ? 'phone' : 'idle';
      if (e.phoneWait) this.phoneWaiting.add(e.fileId);
    }
    // Klartext entschlüsselter Uploads (frühere Versionen legten ihn hier ab, bis zu 24 h): weg damit.
    fs.rmSync(path.join(dir, 'plain'), { recursive: true, force: true });
  }

  // ---------------------------------------------------------------- Index

  entry(fileId) {
    return this.index.data.files[fileId] || this.revive(fileId);
  }

  // ---------------------------------------------------------------- Ablage

  /** Zeilen der Ablage einlesen: nur, wo welche Datei steht (die späteste Zeile je Datei gilt). */
  loadArchive() {
    let data;
    try {
      data = fs.readFileSync(this.archivePath);
    } catch {
      return;
    }
    let start = 0;
    while (start < data.length) {
      let end = data.indexOf(0x0a, start);
      if (end < 0) end = data.length;
      // {"fileId":"<32 Hex>" steht vorn (ARCHIVE_FIELDS) – eine abgeschnittene bzw. fremde Zeile bleibt unbeachtet.
      const head = data.toString('latin1', start, Math.min(end, start + 44));
      const m = /^\{"fileId":"([0-9a-f]{32})"/.exec(head);
      if (m && data[end - 1] === 0x7d) this.archived.set(m[1], [start, end - start]);
      start = end + 1;
    }
    this.archiveEnd = data.length;
    // Endet die Datei mitten in einer Zeile (Absturz beim Schreiben), beginnt die nächste trotzdem in einer eigenen.
    if (data.length && data[data.length - 1] !== 0x0a) this.archiveEnd = this.appendArchive('\n');
  }

  appendArchive(text) {
    fs.appendFileSync(this.archivePath, text, { mode: 0o600 });
    return (this.archiveEnd || 0) + Buffer.byteLength(text);
  }

  /**
   * Eintrag, der aus dem Index fällt, in die Ablage: nur, was sich wieder holen lässt (Adresse und Schlüssel) und nicht
   * ohnehin vergeht (Status, Hochgeladenes). Steht er schon dort (wiedergeholt und erneut ungenutzt), bleibt es dabei.
   */
  archive(e) {
    if (!e.uri || !e.key || e.upload || e.expiresAt || e.expired || this.archived.has(e.fileId)) return false;
    const row = {};
    for (const k of ARCHIVE_FIELDS) if (e[k] != null) row[k] = e[k];
    const line = `${JSON.stringify(row)}\n`;
    try {
      const start = this.archiveEnd || 0;
      this.archiveEnd = this.appendArchive(line);
      this.archived.set(e.fileId, [start, Buffer.byteLength(line) - 1]);
      return true;
    } catch (err) {
      this.log(`Medien-Ablage nicht beschreibbar (${err.message})`);
      return false;
    }
  }

  /** Eintrag aus der Ablage zurück in den Index (ein Gerät fragt nach einer alten Datei); null = dort nicht bekannt. */
  revive(fileId) {
    const at = this.archived?.get(fileId);
    if (!at) return null;
    let row;
    try {
      const buf = Buffer.alloc(at[1]);
      const fd = fs.openSync(this.archivePath, 'r');
      try {
        fs.readSync(fd, buf, 0, at[1], at[0]);
      } finally {
        fs.closeSync(fd);
      }
      row = JSON.parse(buf.toString('utf8'));
    } catch (err) {
      this.log(`Medien-Ablage: ${fileId.slice(0, 8)} nicht lesbar (${err.message})`);
      this.archived.delete(fileId);
      return null;
    }
    if (row?.fileId !== fileId || !row.uri || !row.key) return null;
    const e = { ...row, expiresAt: null, state: 'idle', have: '', lastUsed: this.now() };
    this.index.data.files[fileId] = e;
    this.save();
    return e;
  }

  /**
   * Angebot wiederherstellen, das weder im Index noch in der Ablage steht (vor der Ablage vergessen): Datei-ID, Schlüssel
   * und Größe nennt das Gerät aus seinem Angebot, die Adresse die Bridge (gateway.js, NetCommand „media_restore“). Die
   * Blockgröße muss die sein, mit der das Gerät rechnet – sonst passten die Blöcke nicht zu seinem Angebot.
   * meta: {fileId, key, size, chunkSize?, name, mime, uri, bridge, chatId, eventId, width?, height?, durationMs?}
   */
  restore(meta) {
    const known = this.entry(meta.fileId);
    if (known) return known;
    const size = Number(meta.size);
    if (!/^[0-9a-f]{32}$/.test(meta.fileId || '') || !/^[0-9a-f]{64}$/.test(meta.key || '') || !meta.uri) throw new MediaError('bad_request', 'Angaben zur Datei fehlen');
    if (!Number.isSafeInteger(size) || size <= 0 || size > MAX_FILE) throw new MediaError('bad_request', `Größe ${meta.size}`);
    const chunkSize = chunkSizeFor(size);
    if (meta.chunkSize != null && Number(meta.chunkSize) !== chunkSize) throw new MediaError('bad_request', `Blockgröße ${meta.chunkSize} statt ${chunkSize}`);
    const e = {
      fileId: meta.fileId,
      key: meta.key,
      name: safeName(meta.name),
      mime: String(meta.mime || 'application/octet-stream').slice(0, 100),
      size,
      chunkSize,
      chunkCount: Math.ceil(size / chunkSize),
      width: Number(meta.width) || 0,
      height: Number(meta.height) || 0,
      durationMs: Number(meta.durationMs) || 0,
      uri: meta.uri,
      bridge: meta.bridge || null,
      chatId: meta.chatId || null,
      eventId: meta.eventId || null,
      expiresAt: null,
      state: 'idle',
      have: '',
      createdAt: this.now(),
      lastUsed: this.now(),
      restored: true,
    };
    this.index.data.files[e.fileId] = e;
    this.save();
    this.log(`Medium ${e.fileId.slice(0, 8)} wiederhergestellt (${e.mime}, ${e.size} Byte)`);
    return e;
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
      expiresAt: meta.expiresAt || null,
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
      expiresAt: meta.expiresAt || null,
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
  adoptUpload(offer, { expiresAt = null } = {}) {
    const e = this.entry(Buffer.from(offer.fileId).toString('hex'));
    if (e) {
      e.upload = false;
      e.lastUsed = this.now();
      // Eigener Status: lebt hier nicht länger als im Netz (expire).
      if (expiresAt) e.expiresAt = expiresAt;
      this.save();
    }
    return e;
  }

  /**
   * Einträgen ohne Ablauf, für die isStory(chatId) gilt, einen geben: 24 h (storyMs) ab dem Anlegen – für Status-Medien
   * aus der Zeit, bevor das Gateway sie markierte. Liefert, wie viele.
   */
  markStories(isStory, storyMs) {
    let n = 0;
    for (const e of Object.values(this.index.data.files)) {
      if (e.expiresAt || !e.chatId || !isStory(e.chatId)) continue;
      e.expiresAt = (e.createdAt || this.now()) + storyMs;
      n++;
    }
    if (n) this.save();
    return n;
  }

  // ---------------------------------------------------------------- Netz → Geräte: Abruf

  /**
   * Medium klein ganz holen (Inline, Vorschaubild, Profilbild) – von der Bridge bridge (Name), sonst der, die der Resolver
   * für die URI nennt. Wirft MediaError (code wie der Bridge-Link). timeoutMs: Frist je Block, totalMs: insgesamt (Standard
   * doppelt so lang). Größer als max: Abbruch mit too_large – die Bridge erfährt max (media.get) und hört dann selbst auf;
   * eine ältere, die das Feld nicht kennt, streamt weiter, aber das Gateway hört nicht mehr zu.
   */
  async fetchBytes(uri, { max = INLINE_MAX, request = false, noRequest = true, timeoutMs = 30000, totalMs = 2 * timeoutMs, bridge: from = null } = {}) {
    const bridge = this.bridge(from, uri);
    if (!bridge?.connected) throw notConnected(bridge);
    const parts = [];
    let total = 0;
    let mime = '';
    const tooLarge = () => new MediaError('too_large', `größer als ${max} Byte`);
    try {
      await bridge.request('media.get', { uri, max, ...(request ? { request: true } : noRequest ? { noRequest: true } : {}) }, {
        timeoutMs,
        totalMs,
        idle: true,
        onChunk: (c) => {
          if (c.mime) mime = c.mime;
          if (c.size > max) throw tooLarge();
          const data = Buffer.from(c.data || []);
          total += data.length;
          if (total > max) throw tooLarge();
          parts.push(data);
        },
      });
    } catch (err) {
      throw asMediaError(err);
    }
    return { bytes: Buffer.concat(parts), mime };
  }

  /**
   * Medium ohne bekannte Größe ganz holen – blockweise verschlüsselt auf die Platte (wie doFetch), mit Prüfsummen, nicht in
   * den Speicher; größer als max: Abbruch (too_large). Liefert den fertigen Index-Eintrag (für offerOf).
   * meta: {uri, name, mime, width, height, durationMs, chatId, eventId, bridge}
   */
  async fetchToStore(meta, { max, timeoutMs = 120000, totalMs = STORE_FETCH_TOTAL_MS, bridge: from = null } = {}) {
    const bridge = this.bridge(from ?? meta.bridge, meta.uri);
    if (!bridge?.connected) throw notConnected(bridge);
    // Bis 1 GiB ist die Blockgröße fest (chunkSizeFor), auch ohne die Größe vorher zu kennen.
    if (!(max > 0) || max > 4096 * MIN_CHUNK) throw new MediaError('bad_request', `Grenze ${max} ungültig`);
    const chunkSize = MIN_CHUNK;
    const fileId = crypto.randomBytes(16).toString('hex');
    const key = crypto.randomBytes(32);
    const idBytes = Buffer.from(fileId, 'hex');
    const file = this.blobPath(fileId);
    const hashes = [];
    const pending = new ByteQueue();
    let index = 0;
    let total = 0;
    let mime = '';
    let ok = false;
    const tooLarge = () => new MediaError('too_large', `größer als ${max} Byte`);
    const fd = fs.openSync(file, 'w', 0o600);
    const writeBlock = (plain) => {
      const enc = sealChunk(key, idBytes, index, plain);
      fs.writeSync(fd, enc, 0, enc.length, index * (chunkSize + 16));
      hashes.push(crypto.createHash('sha256').update(enc).digest());
      index++;
    };
    try {
      await bridge.request('media.get', { uri: meta.uri, max, noRequest: true }, {
        timeoutMs,
        totalMs,
        idle: true,
        onChunk: (c) => {
          if (c.mime) mime = c.mime;
          if (c.size > max) throw tooLarge();
          const data = Buffer.from(c.data || []);
          total += data.length;
          if (total > max) throw tooLarge();
          pending.push(data);
          while (pending.length >= chunkSize) writeBlock(pending.take(chunkSize));
        },
      });
      if (pending.length) writeBlock(pending.take(pending.length));
      if (!total) throw new MediaError('internal', 'Medium leer');
      ok = true;
    } catch (err) {
      throw asMediaError(err);
    } finally {
      fs.closeSync(fd);
      if (!ok) fs.rmSync(file, { force: true });
    }
    const e = {
      fileId,
      key: key.toString('hex'),
      name: safeName(meta.name),
      mime: (mime || meta.mime || 'application/octet-stream').slice(0, 100),
      size: total,
      chunkSize,
      chunkCount: index,
      width: meta.width || 0,
      height: meta.height || 0,
      durationMs: meta.durationMs || 0,
      uri: meta.uri || null,
      bridge: meta.bridge || null,
      chatId: meta.chatId || null,
      eventId: meta.eventId || null,
      expiresAt: meta.expiresAt || null,
      state: 'ok',
      have: '',
      hashes: Buffer.concat(hashes).toString('base64'),
      createdAt: this.now(),
      lastUsed: this.now(),
    };
    const bits = new Bits(index);
    for (let i = 0; i < index; i++) bits.set(i);
    this.bits.set(fileId, bits);
    e.have = bits.toString();
    this.index.data.files[fileId] = e;
    this.save();
    this.enforceLimit();
    return e;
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
    // „fetching“ gilt beim Laden ohnehin als unterbrochen: dafür nicht eigens schreiben.
    e.state = 'fetching';
    e.error = null;
    this.index.touch();
    const key = Buffer.from(e.key, 'hex');
    const fileId = Buffer.from(e.fileId, 'hex');
    // Schon vorhandene Blöcke am Anfang nicht noch einmal über den Link schicken lassen.
    const startIndex = bits.firstMissing();
    let index = startIndex;
    let offset = startIndex * e.chunkSize;
    const pending = new ByteQueue();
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
        totalMs: FETCH_TOTAL_MS,
        idle: true,
        // Wirft es (falsche Größe, größer als angekündigt), bricht die Anfrage ab.
        onChunk: (c) => {
          const data = Buffer.from(c.data || []);
          if (c.size && c.size !== e.size) throw new MediaError('internal', `Größe ${c.size} statt ${e.size}`);
          offset += data.length;
          pending.push(data);
          while (pending.length >= e.chunkSize) flushBlock(pending.take(e.chunkSize));
          if (c.last && pending.length > 0) flushBlock(pending.take(pending.length));
        },
      });
      // Ohne last am Ende: den Rest trotzdem ablegen.
      if (pending.length > 0) flushBlock(pending.take(pending.length));
    } catch (err) {
      failure = asMediaError(err);
    } finally {
      fs.closeSync(fd);
    }
    e.have = bits.toString();
    if (!failure && !this.isComplete(e)) failure = new MediaError('internal', `unvollständig (${bits.cardinality()}/${e.chunkCount} Blöcke, ${offset} Byte)`);
    if (failure) {
      // Nachgefordert, aber das Handy hat (noch) nicht geantwortet: kein Problem melden – request bzw. pollPhone warten weiter.
      const phone = request && !!failure.retryable;
      e.state = failure.code === 'media_expired' ? 'expired' : phone ? 'phone' : 'failed';
      e.error = { code: failure.code, message: failure.message, retryable: !!failure.retryable };
      this.save();
      if (!phone) {
        this.log(`Medium ${e.fileId.slice(0, 8)} (${e.mime}, ${e.size} Byte): ${failure.message}`);
        this.reportProblem(e);
      }
      throw failure;
    }
    e.state = 'ok';
    e.error = null;
    e.lastUsed = this.now();
    this.save();
    this.announce(e);
    // Fertig: Wer jetzt fragt, bekommt FILE_HAVE direkt (onQuery) – die Liste der Fragenden braucht es nicht mehr.
    this.interested.delete(e.fileId);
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
    this.onProblem(device, e.fileId, this.shownError(e.error, e));
  }

  /**
   * Fehler, wie ihn die Geräte erfahren: „nicht mehr auf dem Server“ bzw. vom Handy neu verschlüsselt → PHONE_ONLY_CODE
   * (siehe PHONE_ONLY_TEXT), solange phoneReupload aus ist. Abgelaufene Status (eigene Frist des Gateways) bleiben, wie sie sind.
   */
  shownError(error, e = null) {
    if (!error || this.phoneReupload || e?.expired) return error;
    const gone = error.code === 'media_expired' || (error.code === 'no_such_event' && REKEYED.test(error.message || ''));
    return gone ? { code: PHONE_ONLY_CODE, message: PHONE_ONLY_TEXT, retryable: false } : error;
  }

  /**
   * Beim Handy nachfordern (NetCommand media_request): erneut holen mit request: true. Liefert „ok“ (geholt) oder „waiting“:
   * Das Handy hat noch nicht geantwortet, das Gateway wartet weiter (PHONE_WAIT_MS) und meldet das Medium, sobald es da ist.
   * Wirft bei endgültigen Fehlern (unbekannt, auch auf dem Handy nicht mehr da …).
   */
  async request(fileId) {
    const e = this.entry(fileId);
    if (!e) throw new MediaError('no_such_event', 'Datei unbekannt');
    if (this.expiredNow(e)) this.expire(e);
    if (e.expired) throw new MediaError('media_expired', EXPIRED_TEXT);
    if (this.isComplete(e)) return 'ok';
    // Schon als „nur noch auf dem Handy“ bekannt (Knopf aus der Zeit davor): gleich sagen, das Handy nicht umsonst wecken.
    if (this.shownError(e.error, e)?.code === PHONE_ONLY_CODE) throw new MediaError(PHONE_ONLY_CODE, PHONE_ONLY_TEXT);
    await this.running(e);
    if (this.isComplete(e)) return 'ok';
    e.state = 'idle';
    e.error = null;
    for (const k of this.problemSent.keys()) if (k.endsWith(`/${fileId}`)) this.problemSent.delete(k);
    try {
      await this.fetch(e, { request: true });
    } catch (err) {
      const failure = asMediaError(err);
      if (!failure.retryable) {
        this.endPhoneWait(e);
        throw failure;
      }
      // Neues Nachfordern: die Wartezeit beginnt von vorn.
      this.endPhoneWait(e);
      this.awaitPhone(e);
      this.log(`Medium ${e.fileId.slice(0, 8)} (${e.mime}, ${e.size} Byte): beim Handy nachgefordert, noch keine Antwort (${failure.message}) – Gateway wartet bis zu ${Math.round(PHONE_WAIT_MS / 3600000)} h`);
      return 'waiting';
    }
    this.endPhoneWait(e);
    return 'ok';
  }

  /** Wartet das Gateway bei e auf das Handy (nachgefordert, noch keine Antwort)? */
  waitingForPhone(e) {
    return !!e.phoneWait && !this.isComplete(e);
  }

  /** Das Handy hat (noch) nicht geantwortet: weiter warten, nächste Nachfrage nach PHONE_POLL_MS. */
  awaitPhone(e) {
    const now = this.now();
    e.phoneWait ??= { since: now, until: now + PHONE_WAIT_MS, tries: 0, polled: now };
    const w = e.phoneWait;
    w.next = now + this.phonePollMs[Math.min(w.tries, this.phonePollMs.length - 1)];
    w.tries++;
    e.state = 'phone';
    // Gilt als benutzt: sweep legt die Datei sonst womöglich mitten im Warten in die Ablage (alt, ohne Blob).
    e.lastUsed = now;
    this.phoneWaiting.add(e.fileId);
    this.save();
  }

  endPhoneWait(e) {
    if (!e.phoneWait) return;
    delete e.phoneWait;
    this.phoneWaiting.delete(e.fileId);
    this.save();
  }

  /**
   * Nachgeforderte Dateien (tick): fällige Nachfragen bei der Bridge stellen (höchstens PHONE_POLLS gleichzeitig), nach
   * PHONE_WAIT_MS aufgeben – dann gilt die Datei wieder als „nicht mehr auf dem Server“, und „Beim Handy nachfordern“ fragt
   * von vorn.
   */
  pollPhone() {
    if (!this.phoneWaiting.size) return;
    const now = this.now();
    let running = 0;
    for (const id of this.phoneWaiting) if (this.fetching.has(id)) running++;
    for (const id of [...this.phoneWaiting]) {
      const e = this.index.data.files[id];
      if (!e?.phoneWait || this.isComplete(e) || e.expired) {
        if (e) this.endPhoneWait(e);
        else this.phoneWaiting.delete(id);
        continue;
      }
      if (this.fetching.has(id)) continue;
      const w = e.phoneWait;
      if (now >= w.until) {
        this.endPhoneWait(e);
        e.state = 'expired';
        e.error = { code: 'media_expired', message: 'Das Handy hat nicht geantwortet', retryable: false };
        this.save();
        this.log(`Medium ${id.slice(0, 8)}: Handy hat in ${Math.round(PHONE_WAIT_MS / 3600000)} h nicht geantwortet – aufgegeben`);
        this.reportProblem(e);
        continue;
      }
      if (now < w.next || running >= PHONE_POLLS) continue;
      if (!this.bridge(e.bridge, e.uri)?.connected) continue;
      running++;
      w.polled = now;
      this.fetch(e, { request: true }).then(
        () => {
          this.endPhoneWait(e);
          this.log(`Medium ${id.slice(0, 8)}: Antwort vom Handy, geholt (${w.tries} Nachfragen)`);
          this.onRecovered(id);
        },
        (err) => {
          if (!e.phoneWait) return;
          const failure = asMediaError(err);
          if (failure.retryable) return this.awaitPhone(e);
          // Endgültig (etwa auch auf dem Handy nicht mehr da): doFetch hat es den Fragenden schon gemeldet.
          this.endPhoneWait(e);
        },
      );
    }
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
      if (this.expiredNow(e)) this.expire(e);
      // Zuletzt benutzt: nur im Speicher (geht mit dem nächsten Schreiben bzw. alle zehn Minuten mit, sweep).
      e.lastUsed = this.now();
      this.index.touch();
      if (this.bitsOf(e).cardinality() > 0) known.push(e);
      if (this.isComplete(e)) continue;
      // Fortschritt (FILE_HAVE) und Probleme bekommen nur Geräte, die nach Unvollständigem gefragt haben.
      let set = this.interested.get(id);
      if (!set) this.interested.set(id, (set = new Set()));
      set.add(device);
      if (this.waitingForPhone(e)) {
        // Nachgefordert, das Handy hat noch nicht geantwortet: ohne Nachfordern zu holen ergäbe nur „nicht mehr auf dem
        // Server“. Ist der Chat offen, aber bald wieder nachsehen.
        const w = e.phoneWait;
        if (this.now() - (w.polled || 0) >= PHONE_QUERY_POLL_MS) w.next = Math.min(w.next || 0, this.now());
        continue;
      }
      if (e.state === 'expired' || (e.state === 'failed' && e.error && !e.error.retryable)) {
        this.problemTo(device, e);
        continue;
      }
      this.fetch(e).catch(() => {});
    }
    if (known.length) this.sendFrame(device, FrameType.FILE_HAVE, this.packHave(known));
  }

  /** FILE_REQUEST: Blöcke verschicken, die da sind. */
  onRequest(device, body) {
    const id = body.subarray(0, 16).toString('hex');
    const count = Math.min(body.readUInt16BE(16), MAX_REQUEST);
    const e = this.entry(id);
    if (e && this.expiredNow(e)) this.expire(e);
    if (!e || e.upload || e.expired) {
      // Unbekannt (bzw. abgelaufen): leer antworten, damit das Gerät woanders fragt (wie FileTransfers.onRequest).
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
    this.index.touch();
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
    // Fortschritt nur gelegentlich festhalten (der Blob liegt ohnehin schon auf der Platte).
    if (bits.cardinality() % 32 === 0) {
      e.have = bits.toString();
      this.index.touch();
    }
    if (this.isComplete(e)) this.finishUpload(up);
    else this.pump(up);
  }

  // ---------------------------------------------------------------- Geräte → Netz: Hochladen

  /**
   * Datei-Angebot eines eigenen Geräts herunterladen (wie ein Empfänger). Liefert {fileId, size, mime, name, chunks}:
   * chunks() gibt den Klartext blockweise (asynchron gelesen, je Block entschlüsselt) – nichts davon liegt im Klaren auf
   * der Platte. Bis releaseUpload(fileId) bleibt der Blob, wo er ist. deadline: Bis dahin muss alles da sein (Frist der
   * Sendung), sonst scheitert es (tick).
   */
  receiveOffer(device, offer, { deadline = 0 } = {}) {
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
    // waitFrom: seit wann still, während das Gerät verbunden ist (ohne Verbindung zählt die Stille nicht).
    const up = { entry: e, device, inflight: new Map(), sourceBits: undefined, sourceKnown: false, lastProgress: this.now(), waitFrom: this.now(), deadline };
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

  /**
   * Alle Blöcke da: Statt die ganze Datei (bis 2000 MiB) synchron nach media/plain/ zu entschlüsseln – die Ereignisschleife
   * stand dabei sekundenlang, auch mitten im Anruf, und der Klartext lag bis zu 24 h herum – liest der Aufrufer sie über
   * chunks() blockweise, während er sie zur Bridge schickt (media.chunk wartet je Stück auf die Antwort: Gegendruck).
   */
  finishUpload(up) {
    const e = up.entry;
    if (up.finished) return;
    up.finished = true;
    e.have = this.bitsOf(e).toString();
    e.state = 'ok';
    this.save();
    this.uploads.delete(e.fileId);
    this.pin(e.fileId);
    up.resolve({ fileId: e.fileId, size: e.size, mime: e.mime, name: e.name, chunks: () => this.plainChunks(e) });
  }

  /** Klartext eines vollständigen Eintrags, Block für Block (asynchron gelesen, AEAD-Tag je Block geprüft). */
  async *plainChunks(e) {
    const key = Buffer.from(e.key, 'hex');
    const fileId = Buffer.from(e.fileId, 'hex');
    const fh = await fs.promises.open(this.blobPath(e.fileId), 'r');
    try {
      for (let i = 0; i < e.chunkCount; i++) {
        const len = this.plainLength(e, i) + 16;
        const enc = Buffer.alloc(len);
        const { bytesRead } = await fh.read(enc, 0, len, i * this.stride(e));
        if (bytesRead !== len) throw new MediaError('internal', `Block ${i} unvollständig`);
        try {
          yield openChunk(key, fileId, i, enc);
        } catch (err) {
          if (err instanceof MediaError) throw err;
          throw new MediaError('internal', `Entschlüsseln (Block ${i}): ${err.message}`);
        }
      }
    } finally {
      await fh.close();
    }
  }

  pin(fileId) {
    this.pinned.set(fileId, (this.pinned.get(fileId) || 0) + 1);
  }

  /** Fertiger Upload ist bei der Bridge (oder gescheitert): sein Blob darf wieder verdrängt werden. */
  releaseUpload(fileId) {
    const n = (this.pinned.get(fileId) || 0) - 1;
    if (n > 0) this.pinned.set(fileId, n);
    else this.pinned.delete(fileId);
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
    for (const [id, set] of this.interested) {
      set.delete(device);
      if (!set.size) this.interested.delete(id);
    }
    for (const up of this.uploads.values()) if (up.device === device) up.inflight.clear();
  }

  /**
   * Regelmäßig (alle 5 s): hängende Uploads neu anfragen – und aufgeben, wenn die Frist der Sendung um ist oder vom
   * verbundenen Gerät UPLOAD_STALL_MS lang kein Block kam. Früher lief so ein Upload nie ab: Die Nachricht stand bis zum
   * Neustart „mit Uhr“, alle 20 s ging ein FILE_QUERY raus.
   */
  tick() {
    const now = this.now();
    this.pollPhone();
    for (const [fileId, up] of [...this.uploads]) {
      if (up.finished) continue;
      if (up.deadline && now > up.deadline) {
        this.cancelUpload(fileId, 'Die Datei kam nicht rechtzeitig vom Gerät');
        continue;
      }
      if (!this.connected(up.device)) {
        up.waitFrom = now;
        continue;
      }
      if (now - Math.max(up.lastProgress, up.waitFrom) > UPLOAD_STALL_MS) {
        this.cancelUpload(fileId, `Die Datei kam nicht vom Gerät (${Math.round(UPLOAD_STALL_MS / 60000)} min ohne Fortschritt)`);
        continue;
      }
      if (now - up.lastProgress > UPLOAD_REQUEST_TIMEOUT_MS && now - (up.queriedAt || 0) > UPLOAD_REQUEST_TIMEOUT_MS) {
        up.inflight.clear();
        up.sourceKnown = false;
        this.queryUpload(up);
      } else {
        this.pump(up);
      }
    }
  }

  /**
   * Hochladen vom Gerät aufgeben: Die Sendung scheitert (MediaError, Standard timeout, nicht wiederholbar). Der halbe Blob
   * kommt weg – schickt das Gerät dasselbe Angebot wieder, beginnt es von vorn.
   */
  cancelUpload(fileId, reason, { code = 'timeout', retryable = false } = {}) {
    const up = this.uploads.get(fileId);
    if (!up) return;
    this.uploads.delete(fileId);
    const e = up.entry;
    if (!retryable && e?.upload) {
      this.dropBlob(e);
      delete this.index.data.files[fileId];
      this.save();
    }
    this.log(`Hochladen ${fileId.slice(0, 8)} von Gerät ${String(up.device).slice(0, 8)} aufgegeben: ${reason}`);
    up.reject(new MediaError(code, reason, retryable));
  }

  // ---------------------------------------------------------------- Profilbilder

  /**
   * Profil- bzw. Gruppenbild (mxc-URI der Bridge) – aus dem Speicher bzw. von der Bridge bridge, sonst der zur URI. Größer
   * als AVATAR_MAX: too_large, und es wird nicht als gültig gemerkt (ein so großes aus einer früheren Version fliegt raus);
   * eine Stunde lang fragt das Gateway dafür nicht erneut bei der Bridge.
   */
  async avatar(uri, bridge = null) {
    const k = crypto.createHash('sha256').update(String(uri)).digest('hex').slice(0, 32);
    const a = this.index.data.avatars[k];
    const file = path.join(this.blobs, `avatar-${k}`);
    if (a && (a.size || 0) > AVATAR_MAX) this.forgetAvatar(k);
    else if (a && fs.existsSync(file)) {
      a.lastUsed = this.now();
      this.index.touch();
      return { bytes: fs.readFileSync(file), mime: a.mime };
    }
    const refused = this.avatarRefused.get(k);
    if (refused > this.now()) throw new MediaError('too_large', `Profilbild größer als ${AVATAR_MAX} Byte`);
    let got;
    try {
      got = await this.fetchBytes(uri, { max: AVATAR_MAX, noRequest: false, bridge });
    } catch (err) {
      if (err.code === 'too_large') {
        this.avatarRefused.set(k, this.now() + AVATAR_REFUSE_MS);
        if (this.avatarRefused.size > 1000) this.avatarRefused.delete(this.avatarRefused.keys().next().value);
      }
      throw err;
    }
    const { bytes, mime } = got;
    fs.writeFileSync(file, bytes, { mode: 0o600 });
    this.index.data.avatars[k] = { uri, mime, size: bytes.length, createdAt: this.now(), lastUsed: this.now() };
    this.save();
    return { bytes, mime };
  }

  forgetAvatar(k) {
    fs.rmSync(path.join(this.blobs, `avatar-${k}`), { force: true });
    delete this.index.data.avatars[k];
    this.save();
  }

  // ---------------------------------------------------------------- Ablauf und Größe

  usedBytes() {
    let total = 0;
    for (const e of Object.values(this.index.data.files)) if (e.have) total += this.bitsOf(e).cardinality() * this.stride(e);
    for (const a of Object.values(this.index.data.avatars)) total += a.size || 0;
    return total;
  }

  /** Ist der Status zu Eintrag e jetzt abgelaufen (und noch nicht weggeräumt)? Läuft gerade etwas, erst danach. */
  expiredNow(e) {
    return !!e.expiresAt && !e.expired && this.now() >= e.expiresAt && !this.busy(e.fileId);
  }

  /** Status abgelaufen: Blob, Schlüssel und Adresse weg – übrig bleibt nur, dass es ihn gab („abgelaufen“ für Fragende). */
  expire(e) {
    this.dropBlob(e);
    delete e.key;
    delete e.uri;
    delete e.hashes;
    e.expired = true;
    e.state = 'expired';
    e.error = { code: 'media_expired', message: EXPIRED_TEXT, retryable: false };
    this.save();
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
      .filter((e) => e.have && !this.busy(e.fileId))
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

  /** Läuft gerade etwas mit dem Blob (Abruf, Hochladen, Weitergabe an die Bridge)? Dann bleibt er. */
  busy(fileId) {
    return this.fetching.has(fileId) || this.uploads.has(fileId) || this.pinned.has(fileId);
  }

  /**
   * Alle zehn Minuten (gateway.js): Ablauf und Größe durchsetzen, Listen im Speicher aufräumen und „zuletzt benutzt“
   * sichern (media.json nur, wenn sich etwas geändert hat).
   */
  sweep() {
    const now = this.now();
    let n = 0;
    for (const [id, e] of Object.entries(this.index.data.files)) {
      if (this.busy(id)) continue;
      if (this.expiredNow(e)) {
        this.expire(e);
        n++;
      }
      if (e.expired && now - e.expiresAt > EXPIRED_KEEP_MS) {
        delete this.index.data.files[id];
        n++;
        continue;
      }
      const unused = now - (e.lastUsed || e.createdAt || 0);
      if (e.have && unused > this.ttlMs) {
        this.dropBlob(e);
        n++;
      }
      if (unused > INDEX_TTL_MS || (!e.have && unused > NO_BLOB_TTL_MS) || (e.upload && now - (e.createdAt || 0) > 3 * 24 * 3600 * 1000)) {
        this.dropBlob(e);
        // Nicht verloren: Aus der Ablage kommt der Eintrag zurück, sobald ein Gerät doch noch fragt (revive).
        this.archive(e);
        delete this.index.data.files[id];
        n++;
      }
    }
    // Wer nach einer Datei fragte, für die gerade nichts geholt wird: kein Fortschritt mehr zu melden (fragt das Gerät
    // wieder, steht es wieder drin). Früher wuchs die Liste mit jeder je erfragten Datei.
    for (const id of this.interested.keys()) if (!this.fetching.has(id)) this.interested.delete(id);
    for (const [k, at] of this.problemSent) if (now - at > PROBLEM_REPEAT_MS) this.problemSent.delete(k);
    for (const [k, until] of this.avatarRefused) if (until <= now) this.avatarRefused.delete(k);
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
    n += this.enforceLimit();
    if (n) this.save();
    // „Zuletzt benutzt“ (touch) jetzt sichern – höchstens alle zehn Minuten statt bei jedem FILE_QUERY.
    this.index.flush();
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
      waitingForPhone: this.phoneWaiting.size,
      uploads: this.uploads.size,
      avatars: Object.keys(this.index.data.avatars).length,
      archived: this.archived.size,
    };
  }

  flush() {
    this.index.flush();
  }
}

module.exports = { MediaStore, MediaError, PHONE_ONLY_CODE, PHONE_ONLY_TEXT, Bits, chunkSizeFor, nonce, sealChunk, openChunk, offerOf, INLINE_MAX, THUMB_MAX, AVATAR_MAX, MAX_FILE };
