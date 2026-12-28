'use strict';

/**
 * Dateien im Browser – wie src/main/files.js am Computer, nur ohne Dateisystem: Senden in Stücken von 1 MiB
 * (`upload`), Laden in Stücken (`fileInfo`/`fileChunk`, auch für Dateien, die das Handy selbst erst lädt) und
 * zusammengesetzt als Blob. Geladenes bleibt nur im Speicher (höchstens CACHE_LIMIT, älteste zuerst raus; große Dateien
 * gehen nach dem Speichern gleich wieder) –
 * nichts landet in IndexedDB, „Abmelden“ bzw. Schließen des Tabs lässt nichts zurück. Lokale Dateien
 * (Auswahl, Ziehen & Ablegen) bekommen Kennungen wie am Computer; die Oberfläche sieht nur blob:-Adressen.
 */
const bytes = require('../shared/bytes');
const { mimeOf } = require('../shared/mime');

const UPLOAD_CHUNK = 1024 * 1024;
const TRANSFER_TIMEOUT_MS = 90000;
const PARALLEL_CHUNKS = 3;
const PHONE_PARALLEL = 2;
const PHONE_RETRY_MS = 1000;
const PHONE_IDLE_MS = 10 * 60 * 1000;
const CHUNK_TRIES = 3;
/** Geladene Dateien im Speicher des Browsers (bisher 512 MiB – zu viel für einen Tab neben allem anderen). */
const CACHE_LIMIT = 128 * 1024 * 1024;
/** Ab dieser Größe gibt „Speichern“ bzw. „Öffnen“ (als Download) die Datei nach Gebrauch gleich wieder frei. */
const RELEASE_FROM = 16 * 1024 * 1024;

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const cancelled = () => Object.assign(new Error('cancelled'), { code: 'CANCELLED' });

/** Ausgewählte bzw. abgelegte Dateien: Kennung → File (die Oberfläche bekommt nur Kennung und blob:-Adresse). */
class LocalFiles {
  constructor() {
    this.files = new Map();
  }

  add(file) {
    for (const [token, entry] of this.files) if (entry.file === file) return token;
    const token = bytes.hex(bytes.random(12));
    this.files.set(token, { file, url: URL.createObjectURL(file) });
    return token;
  }

  file(token) {
    return this.files.get(String(token))?.file || null;
  }

  describe(file) {
    const token = this.add(file);
    const name = file.name || 'file';
    return { token, name, size: file.size, mime: file.type || mimeOf(name), url: this.files.get(token).url };
  }

  /** Dateien, die niemand mehr braucht (gesendet bzw. verworfen): Datei und Adresse loslassen. */
  release(tokens) {
    for (const token of Array.isArray(tokens) ? tokens : []) {
      const entry = this.files.get(String(token));
      if (!entry) continue;
      this.files.delete(String(token));
      URL.revokeObjectURL(entry.url);
    }
  }

  clear() {
    for (const { url } of this.files.values()) URL.revokeObjectURL(url);
    this.files.clear();
  }
}

/** Datei-Auswahl des Browsers; liefert File[] (abgebrochen: leer). Muss aus einem Klick heraus kommen. */
function pickFiles({ media = false } = {}) {
  return new Promise((resolve) => {
    const input = document.createElement('input');
    input.type = 'file';
    input.multiple = true;
    if (media) input.accept = 'image/*,video/*';
    input.style.display = 'none';
    let done = false;
    const finish = (files) => {
      if (done) return;
      done = true;
      input.remove();
      resolve(files);
    };
    input.addEventListener('change', () => finish(Array.from(input.files || [])));
    input.addEventListener('cancel', () => finish([]));
    document.body.append(input);
    input.click();
  });
}

/**
 * Datei (File/Blob) oder Bytes in Stücken ans Handy. Liefert {upload, size}; onProgress(gesendet).
 * Wie am Computer: das Handy prüft den Versatz jedes Stücks.
 */
async function upload(session, source, onProgress) {
  const id = globalThis.crypto.randomUUID();
  const name = String(source.name || 'file').slice(0, 200);
  const blob = source.file || new Blob([source.bytes || new Uint8Array(0)]);
  const size = blob.size;
  let offset = 0;
  do {
    const part = new Uint8Array(await blob.slice(offset, offset + UPLOAD_CHUNK).arrayBuffer());
    await session.request('upload', { upload: id, name, offset, data: bytes.base64(part) }, TRANSFER_TIMEOUT_MS);
    offset += part.length;
    onProgress?.(offset);
    if (part.length === 0) break;
  } while (offset < size);
  return { upload: id, size };
}

/**
 * Datei einer Nachricht ({message}) bzw. eines Status ({story}) vom Handy als Blob. Hat das Handy sie selbst
 * noch nicht ganz und wait ist gesetzt, lädt es sie und wir warten darauf (fehlende Stücke werden wieder
 * angefragt, neuere Apps warten dann kurz); sonst Fehler FILE_INCOMPLETE. Ereignis über onProgress(empfangen,
 * gesamt); cancel() bricht ab.
 */
class Download {
  constructor(session, ref, name, { wait = false, onProgress = () => {}, retryMs = PHONE_RETRY_MS, idleMs = PHONE_IDLE_MS } = {}) {
    this.session = session;
    this.ref = ref;
    this.name = name;
    this.wait = wait;
    this.onProgress = onProgress;
    this.retryMs = retryMs;
    this.idleMs = idleMs;
    this.state = 'loading';
    this.received = 0;
    this.size = 0;
    this.done = this.run();
    this.done.catch(() => {});
  }

  cancel() {
    if (this.state === 'loading') this.state = 'cancelled';
  }

  async run() {
    let info = await this.session.request('fileInfo', this.ref);
    if (!info.complete) {
      await this.session.request('download', this.ref).catch(() => {});
      if (!this.wait) throw Object.assign(new Error('incomplete'), { code: 'FILE_INCOMPLETE', info });
    }
    this.size = Number(info.size) || 0;
    const chunkSize = Math.max(1, Number(info.chunkSize) || 1);
    const count = Math.ceil(this.size / chunkSize);
    const parts = new Array(count);
    let waiting = !info.complete;
    let next = 0;
    let lastChunkAt = Date.now();
    let misses = 0;
    const lengthOf = (i) => Math.min(chunkSize, this.size - i * chunkSize);
    const fetchChunk = async (i) => {
      for (let attempt = 1; ; attempt++) {
        if (this.state !== 'loading') throw cancelled();
        try {
          const r = await this.session.request('fileChunk', { ...this.ref, index: i, ...(waiting ? { wait: true } : {}) }, TRANSFER_TIMEOUT_MS);
          const data = bytes.fromBase64(r.data || '');
          if (data.length !== lengthOf(i)) throw new Error('Datei unvollständig');
          return data;
        } catch (e) {
          if (this.state !== 'loading') throw cancelled();
          if (e?.code === 'NOT_CONNECTED' || e?.code === 'DISCONNECTED') throw e;
          if (waiting) {
            if (Date.now() - lastChunkAt > this.idleMs) throw e;
            if (++misses % 5 === 0) {
              info = await this.session.request('fileInfo', this.ref).catch(() => info);
              if (info.complete) waiting = false;
            }
            await sleep(this.retryMs);
            continue;
          }
          if (attempt >= CHUNK_TRIES) throw e;
          await sleep(250 * attempt);
        }
      }
    };
    const worker = async () => {
      while (next < count) {
        const i = next++;
        const data = await fetchChunk(i);
        parts[i] = data;
        lastChunkAt = Date.now();
        this.received += data.length;
        this.onProgress(this.received, this.size);
      }
    };
    try {
      await Promise.all(Array.from({ length: Math.min(waiting ? PHONE_PARALLEL : PARALLEL_CHUNKS, Math.max(1, count)) }, worker));
    } catch (e) {
      if (this.state === 'loading') this.state = e?.code === 'CANCELLED' ? 'cancelled' : 'failed';
      throw e;
    }
    if (this.state !== 'loading') throw cancelled();
    this.state = 'complete';
    return new Blob(parts, { type: mimeOf(this.name) });
  }
}

/** Geladene Dateien im Speicher (Schlüssel: ref + Name), älteste fliegen über CACHE_LIMIT hinaus raus. */
class MediaCache {
  constructor(limit = CACHE_LIMIT) {
    this.limit = limit;
    this.entries = new Map();
    this.total = 0;
  }

  key(ref, name) {
    return JSON.stringify([ref, String(name || '')]);
  }

  get(ref, name) {
    const k = this.key(ref, name);
    const e = this.entries.get(k);
    if (!e) return null;
    // Zuletzt benutzt nach hinten.
    this.entries.delete(k);
    this.entries.set(k, e);
    return e;
  }

  put(ref, name, blob) {
    const k = this.key(ref, name);
    const old = this.entries.get(k);
    if (old) return old;
    const e = { blob, url: URL.createObjectURL(blob), size: blob.size };
    this.entries.set(k, e);
    this.total += e.size;
    for (const [key, entry] of this.entries) {
      if (this.total <= this.limit || entry === e) break;
      this.entries.delete(key);
      this.total -= entry.size;
      URL.revokeObjectURL(entry.url);
    }
    return e;
  }

  /**
   * Nach Gebrauch freigeben (gespeichert, als Download geöffnet): große Dateien gleich – außer, sie spielen gerade
   * (Video bzw. Musik mit dieser Adresse).
   */
  release(ref, name, { inUse = (url) => !!globalThis.document?.querySelector(`[src="${url}"]`) } = {}) {
    const k = this.key(ref, name);
    const e = this.entries.get(k);
    if (!e || e.size < RELEASE_FROM || inUse(e.url)) return false;
    this.entries.delete(k);
    this.total -= e.size;
    URL.revokeObjectURL(e.url);
    return true;
  }

  clear() {
    for (const e of this.entries.values()) URL.revokeObjectURL(e.url);
    this.entries.clear();
    this.total = 0;
  }
}

/** Laufende Downloads, je Datei genau einer – Abspielen, Öffnen und Speichern teilen ihn. */
class Downloads {
  constructor(cache, onTransfer = () => {}) {
    this.cache = cache;
    this.onTransfer = onTransfer;
    this.running = new Map();
  }

  /** Datei als Cache-Eintrag {blob, url} – aus dem Speicher oder vom Handy. */
  async get(session, ref, name, { wait = false } = {}) {
    const cached = this.cache.get(ref, name);
    if (cached) return cached;
    const k = this.cache.key(ref, name);
    let dl = this.running.get(k);
    if (!dl) {
      dl = new Download(session, ref, name, { wait, onProgress: (received, total) => this.onTransfer({ ref, kind: 'download', received, total }) });
      this.running.set(k, dl);
      dl.done.then(
        () => this.onTransfer({ ref, kind: 'download', done: true }),
        (e) => this.onTransfer({ ref, kind: 'download', done: true, failed: true, cancelled: e?.code === 'CANCELLED' }),
      );
      dl.done.finally(() => {
        if (this.running.get(k) === dl) this.running.delete(k);
      }).catch(() => {});
    }
    const blob = await dl.done;
    return this.cache.put(ref, name, blob);
  }

  cancel(ref, name) {
    const dl = this.running.get(this.cache.key(ref, name));
    if (!dl || dl.state !== 'loading') return false;
    dl.cancel();
    return true;
  }
}

/**
 * Was nicht in einen Dateinamen gehört: Trenner und Steuerzeichen – auch die unsichtbaren für die Schreibrichtung. Mit ihnen
 * stünde „Rechnung<RLO>fdp.exe“ als „Rechnungexe.pdf“ da (gleich in main/files.js).
 */
const UNSAFE_NAME = /[\\/:*?"<>|\u0000-\u001f\u007f-\u009f\u202a-\u202e\u2066-\u2069]/g;

/** Name für den Download: ohne Trenner und Steuerzeichen, höchstens 120 Zeichen – gekürzt wird vor der Endung. */
function downloadName(name) {
  const clean = String(name || 'file').replace(UNSAFE_NAME, '_');
  const ext = /[^.](\.[^.\s]{1,15})$/.exec(clean)?.[1] || '';
  return clean.length > 120 ? clean.slice(0, 120 - ext.length) + ext : clean;
}

/** Datei herunterladen lassen („Speichern unter“ des Browsers bzw. Download-Ordner). */
function saveBlob(blob, name) {
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = downloadName(name);
  a.rel = 'noopener';
  a.style.display = 'none';
  document.body.append(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 60000);
  return a.download;
}

module.exports = { LocalFiles, pickFiles, upload, Download, Downloads, MediaCache, saveBlob, downloadName, UPLOAD_CHUNK, CACHE_LIMIT, RELEASE_FROM };
