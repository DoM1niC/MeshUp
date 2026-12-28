'use strict';

/**
 * Dateien zwischen Computer und Handy. Senden geht in Stücken (`upload`, je 1 MiB), Laden ebenso
 * (`fileChunk`), damit auch große Videos durch die Verbindung passen. Dazu: Zwischenablage (Bilder
 * und im Dateimanager kopierte Dateien), Dateidialoge und das Protokoll meshup-media:, über das die
 * Oberfläche lokale Dateien anzeigt und große Videos mit Spulen abspielt – ohne Pfade zu kennen.
 * Videos vom Handy laufen schon während des Ladens (MediaStreams, meshup-media://s/…).
 */
const fs = require('node:fs');
const fsp = require('node:fs/promises');
const path = require('node:path');
const crypto = require('node:crypto');
const { EventEmitter } = require('node:events');
const { Readable } = require('node:stream');
const { fileURLToPath } = require('node:url');
const { app, clipboard, ClipboardItem, nativeImage, protocol } = require('electron');
const { MIME, mimeOf } = require('../shared/mime');

const SCHEME = 'meshup-media';
const UPLOAD_CHUNK = 1024 * 1024;
const TRANSFER_TIMEOUT_MS = 90000;
const PARALLEL_CHUNKS = 3;
const CACHE_LIMIT = 2 * 1024 * 1024 * 1024;
/**
 * Lädt das Handy die Datei selbst noch: so lange bis zum nächsten Versuch, so viele Stücke zugleich –
 * und aufgeben, wenn so lange kein Stück kam (niemand in der Nähe hat sie).
 */
const PHONE_RETRY_MS = 1000;
const PHONE_PARALLEL = 2;
const PHONE_IDLE_MS = 10 * 60 * 1000;
/** Zusätzliche Plätze für Stücke, auf die die Wiedergabe gerade wartet (Spulen soll sofort losgehen). */
const URGENT_EXTRA = 2;
/** Versuche je Stück, bevor eine Übertragung scheitert (Handy hat die Datei ganz). */
const CHUNK_TRIES = 3;

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

/** Das Schema muss vor app.ready angemeldet sein. */
function registerScheme() {
  protocol.registerSchemesAsPrivileged([{ scheme: SCHEME, privileges: { standard: true, secure: true, stream: true, supportFetchAPI: true } }]);
}

/** Range-Kopf → {start, end} (einschließlich); null = ganze Datei, false = nicht erfüllbar (416). */
function byteRange(header, size) {
  const range = /^bytes=(\d*)-(\d*)$/.exec(header || '');
  if (!range || size <= 0) return null;
  const start = range[1] === '' ? Math.max(0, size - Number(range[2])) : Number(range[1]);
  const end = Math.min(range[1] !== '' && range[2] !== '' ? Number(range[2]) : size - 1, size - 1);
  return start > end ? false : { start, end };
}

/** Antwort mit Range für Videos; body(start, end) liefert die Bytes als Web-Stream. */
function rangeResponse(size, type, range, body) {
  if (range === false) return new Response(null, { status: 416, headers: { 'Content-Range': `bytes */${size}` } });
  const headers = { 'Content-Type': type, 'Accept-Ranges': 'bytes' };
  if (!range) return new Response(body(0, size - 1), { headers: { ...headers, 'Content-Length': String(size) } });
  const { start, end } = range;
  return new Response(body(start, end), {
    status: 206,
    headers: { ...headers, 'Content-Length': String(end - start + 1), 'Content-Range': `bytes ${start}-${end}/${size}` },
  });
}

/** Lokale Datei als Antwort, mit Range. */
async function fileResponse(file, request) {
  let st;
  try {
    st = await fsp.stat(file);
  } catch {
    return new Response('not found', { status: 404 });
  }
  const range = byteRange(request.headers.get('range'), st.size);
  return rangeResponse(st.size, mimeOf(file), range, (start, end) => Readable.toWeb(fs.createReadStream(file, range ? { start, end } : {})));
}

/**
 * Freigegebene Dateien: Kennung → Pfad. Die Oberfläche bekommt nur Kennungen und URLs
 * (meshup-media://f/<kennung>), keine Pfade.
 */
class LocalFiles {
  constructor() {
    this.paths = new Map();
    /** Pfad → Kennung: Bilder vom Handy kommen tausendfach – nicht jedes Mal alle Kennungen durchsuchen. */
    this.tokens = new Map();
  }

  add(file) {
    const known = this.tokens.get(file);
    if (known) return known;
    const token = crypto.randomBytes(12).toString('hex');
    this.paths.set(token, file);
    this.tokens.set(file, token);
    return token;
  }

  path(token) {
    return this.paths.get(String(token)) || null;
  }

  url(token) {
    return `${SCHEME}://f/${token}`;
  }

  /** Alle Kennungen vergessen (abgemeldet, anderes Handy): Was die Oberfläche noch an Adressen hält, führt nirgends mehr hin. */
  clear() {
    this.paths.clear();
    this.tokens.clear();
  }

  /** Beschreibung für die Oberfläche; null, wenn es keine lesbare Datei ist. */
  async describe(file) {
    try {
      const st = await fsp.stat(file);
      if (!st.isFile()) return null;
      const name = path.basename(file);
      const token = this.add(file);
      return { token, name, size: st.size, mime: mimeOf(name), url: this.url(token) };
    } catch {
      return null;
    }
  }

  /** Antwort für meshup-media://f/<kennung>, mit Range für Videos. */
  async respond(request) {
    const url = new URL(request.url);
    const file = this.path(url.pathname.replace(/^\//, ''));
    if (!file) return new Response('not found', { status: 404 });
    return fileResponse(file, request);
  }
}

/**
 * Datei (Pfad) oder Bytes in Stücken ans Handy. Liefert {upload, size}; onProgress(gesendet).
 * Das Handy prüft den Versatz jedes Stücks – geht eins verloren, scheitert die Übertragung.
 */
async function upload(session, source, onProgress) {
  const id = crypto.randomUUID();
  const name = String(source.name || 'file').slice(0, 200);
  const send = (offset, bytes) =>
    session.request('upload', { upload: id, name, offset, data: Buffer.from(bytes).toString('base64') }, TRANSFER_TIMEOUT_MS);
  if (source.path) {
    const fh = await fsp.open(source.path, 'r');
    try {
      const size = (await fh.stat()).size;
      const buf = Buffer.alloc(UPLOAD_CHUNK);
      let offset = 0;
      do {
        const { bytesRead } = await fh.read(buf, 0, Math.min(UPLOAD_CHUNK, size - offset), offset);
        await send(offset, buf.subarray(0, bytesRead));
        offset += bytesRead;
        onProgress?.(offset);
        if (bytesRead === 0) break;
      } while (offset < size);
      return { upload: id, size };
    } finally {
      await fh.close();
    }
  }
  const bytes = Buffer.from(source.bytes);
  let offset = 0;
  do {
    const part = bytes.subarray(offset, offset + UPLOAD_CHUNK);
    await send(offset, part);
    offset += part.length;
    onProgress?.(offset);
  } while (offset < bytes.length);
  return { upload: id, size: bytes.length };
}

/**
 * Datei einer Nachricht (ref = {message}) oder eines Status ({story}) vom Handy nach target.
 * Ist sie dort noch nicht vollständig, wird sie angestoßen und es gibt den Fehler FILE_INCOMPLETE.
 */
async function download(session, ref, target, onProgress) {
  const info = await session.request('fileInfo', ref);
  if (!info.complete) {
    await session.request('download', ref).catch(() => {});
    throw Object.assign(new Error('incomplete'), { code: 'FILE_INCOMPLETE', info });
  }
  await fsp.mkdir(path.dirname(target), { recursive: true });
  const tmp = `${target}.part`;
  const fh = await fsp.open(tmp, 'w');
  let received = 0;
  let complete = false;
  try {
    let next = 0;
    let failed = false;
    const worker = async () => {
      while (next < info.chunks && !failed) {
        const index = next++;
        try {
          const r = await session.request('fileChunk', { ...ref, index }, TRANSFER_TIMEOUT_MS);
          const data = Buffer.from(r.data, 'base64');
          await fh.write(data, 0, data.length, index * info.chunkSize);
          received += data.length;
        } catch (e) {
          // Die anderen holen nichts mehr nach – die Datei ist ohnehin verloren.
          failed = true;
          throw e;
        }
        onProgress?.(received, info.size);
      }
    };
    await Promise.all(Array.from({ length: Math.min(PARALLEL_CHUNKS, Math.max(1, info.chunks)) }, worker));
    complete = received === info.size;
  } finally {
    await fh.close();
    // Gescheitert (Verbindung weg, Handy antwortet nicht) oder unvollständig: Die halbe Datei bleibt nicht liegen – sie
    // steht bei „Speichern unter“ sonst als „….part“ im Ordner des Nutzers.
    if (!complete) await fsp.rm(tmp, { force: true }).catch(() => {});
  }
  if (!complete) throw new Error('Datei unvollständig');
  await fsp.rename(tmp, target);
  return info;
}

const cancelled = () => Object.assign(new Error('cancelled'), { code: 'CANCELLED' });

/**
 * Was nicht in einen Dateinamen gehört: Trenner und Steuerzeichen – auch die unsichtbaren für die Schreibrichtung. Mit ihnen
 * stünde „Rechnung<RLO>fdp.exe“ im Dateimanager als „Rechnungexe.pdf“ da (gleich in web/files.js).
 */
const UNSAFE_NAME = /[\\/:*?"<>|\u0000-\u001f\u007f-\u009f\u202a-\u202e\u2066-\u2069]/g;

/**
 * Dateiname vom Handy (letztlich vom Absender) als ein einzelner, harmloser Name im Zielordner: ohne Trenner und
 * Steuerzeichen, höchstens 120 Zeichen und 200 Byte (Dateisysteme erlauben 255, dazu kommen Zusätze wie „.part“). Gekürzt wird
 * vor der Endung – ohne sie öffnet sich die Datei mit nichts. Ein Name nur aus Punkten („.“, „..“) wäre kein Name, sondern der Ordner selbst bzw.
 * der darüber – dann „file“.
 */
function safeFileName(name) {
  const clean = String(name || 'file').replace(UNSAFE_NAME, '_');
  const ext = /[^.](\.[^.\s]{1,15})$/.exec(clean)?.[1] || '';
  // Nach Zeichen, nicht nach Hälften: ein zerschnittenes Emoji wäre kein gültiger Name.
  const stem = [...clean.slice(0, clean.length - ext.length)];
  let safe = clean;
  while (safe.length > 120 || Buffer.byteLength(safe) > 200) {
    stem.length = Math.min(stem.length - 1, 120);
    safe = stem.join('') + ext;
  }
  return !safe || /^\.+$/.test(safe) ? 'file' : safe;
}

/**
 * Endungen, bei denen „Öffnen“ mit der Standard-App des Systems etwas ausführt, statt es anzuzeigen: Programme, Skripte,
 * Verknüpfungen, Installationspakete und Abbilder (Windows, macOS, Linux). Solche Dateien kommen von Fremden („Rechnung.pdf.exe“)
 * – MeshUp startet sie nicht per Klick; speichern lassen sie sich weiter.
 */
const RUNS_ON_OPEN = new Set(
  (
    'exe com scr pif bat cmd msi msp mst msix msixbundle appx appxbundle appinstaller ps1 ps1xml ps2 ps2xml psc1 psc2 psm1 psd1 ' +
    'vb vbs vbe js jse ws wsf wsc wsh hta cpl msc lnk url scf inf reg jar jnlp dll sys ocx drv application gadget appref-ms ' +
    'settingcontent-ms diagcab diagcfg chm hlp ade adp mde mdt bas isp its ins website library-ms search-ms searchconnector-ms ' +
    'xll wll iso img vhd vhdx msu wsb rdp iqy oqy rqy dqy slk xbap theme themepack deskthemepack ahk ' +
    'app command tool terminal action workflow scpt scptd applescript pkg mpkg dmg inetloc webloc fileloc prefpane kext service ' +
    'desktop sh bash zsh csh ksh fish run bin out elf appimage deb rpm flatpak flatpakref flatpakrepo snap py pyc pyo pyw pyz pl rb php'
  ).split(' '),
);

/** Würde das System diese Datei beim „Öffnen“ ausführen? Nach der Endung – Windows übergeht Punkte und Leerzeichen am Ende. */
function runsOnOpen(name) {
  const m = /\.([^./\\]+)$/.exec(String(name || '').replace(/[\s.]+$/u, ''));
  return !!m && RUNS_ON_OPEN.has(m[1].toLowerCase());
}

/**
 * Datei einer Nachricht vom Handy nach target, in Stücken wie download() – aber schon während des
 * Ladens lesbar (zum Abspielen, siehe MediaStreams): Stücke, auf die gerade gelesen wird (want),
 * kommen zuerst, danach geht es ab dieser Stelle der Reihe nach weiter, am Ende von vorn. Spulen zieht
 * so die neue Stelle vor. Hat das Handy die Datei selbst noch nicht ganz (wait), fragt es fehlende
 * Stücke wieder an (neuere Apps warten dann kurz und holen sie vorrangig); sonst scheitert die
 * Übertragung nach CHUNK_TRIES Versuchen. Ereignis 'progress' (empfangen, gesamt); done erfüllt sich
 * mit dem Pfad, wenn alles da ist.
 */
class MediaDownload extends EventEmitter {
  constructor(session, ref, target, info, { wait = false, retryMs = PHONE_RETRY_MS, idleMs = PHONE_IDLE_MS } = {}) {
    super();
    this.session = session;
    this.ref = ref;
    this.target = target;
    this.part = `${target}.part`;
    this.size = Number(info.size) || 0;
    this.chunkSize = Math.max(1, Number(info.chunkSize) || 1);
    this.chunks = Math.ceil(this.size / this.chunkSize);
    this.wait = wait;
    this.retryMs = retryMs;
    this.idleMs = idleMs;
    this.lastChunkAt = Date.now();
    this.have = new Uint8Array(this.chunks);
    this.count = 0;
    this.received = 0;
    this.inflight = new Set();
    /** Stück → wer darauf wartet; urgent: diese Stücke zuerst (zuletzt gewünschtes vorn). */
    this.waiters = new Map();
    this.urgent = [];
    this.playhead = 0;
    this.workers = 0;
    this.misses = 0;
    this.reads = new Set();
    this.fh = null;
    this.state = 'loading';
    this.error = null;
    this.done = new Promise((resolve, reject) => {
      this.resolveDone = resolve;
      this.rejectDone = reject;
    });
    this.done.catch(() => {});
  }

  async start() {
    try {
      await fsp.mkdir(path.dirname(this.target), { recursive: true });
      this.fh = await fsp.open(this.part, 'w+');
    } catch (e) {
      this.fail(e);
      throw e;
    }
    if (this.state !== 'loading') return;
    if (this.chunks === 0) await this.finish();
    else this.spawn();
  }

  lengthOf(index) {
    return Math.min(this.chunkSize, this.size - index * this.chunkSize);
  }

  /** Nächstes Stück: erst die gewünschten, dann ab der Wiedergabestelle der Reihe nach; -1 = nichts mehr offen. */
  pick() {
    for (const i of this.urgent) if (!this.have[i] && !this.inflight.has(i)) return i;
    for (let k = 0; k < this.chunks; k++) {
      const i = (this.playhead + k) % this.chunks;
      if (!this.have[i] && !this.inflight.has(i)) return i;
    }
    return -1;
  }

  limit() {
    return this.wait ? PHONE_PARALLEL : PARALLEL_CHUNKS;
  }

  /** Wartet die Wiedergabe auf ein Stück, das noch niemand holt? */
  openUrgent() {
    return this.urgent.some((i) => !this.have[i] && !this.inflight.has(i));
  }

  spawn() {
    const room = () => this.workers < this.limit() || (this.workers < this.limit() + URGENT_EXTRA && this.openUrgent());
    while (this.state === 'loading' && this.fh && room() && this.pick() >= 0) {
      this.workers++;
      this.work()
        .catch((e) => this.fail(e))
        .finally(() => {
          this.workers--;
        });
    }
  }

  async work() {
    while (this.state === 'loading') {
      // Zusatzplatz nur, solange ein gewünschtes Stück offen ist.
      if (this.workers > this.limit() && !this.openUrgent()) return;
      const i = this.pick();
      if (i < 0) return;
      this.inflight.add(i);
      let stored;
      try {
        stored = await this.fetch(i);
      } catch (e) {
        // Gleich scheitern, bevor jemand anderes das Stück noch einmal holt.
        this.fail(e);
        return;
      } finally {
        this.inflight.delete(i);
      }
      // Das Handy hat das Stück noch nicht: kurz warten, dann neu wählen (Spulen kann es geändert haben).
      if (!stored) await sleep(this.retryMs);
    }
  }

  /** Ein Stück holen und ablegen; false, wenn das Handy es selbst noch nicht hat (wait). */
  async fetch(i) {
    for (let attempt = 1; ; attempt++) {
      let data;
      try {
        const r = await this.session.request('fileChunk', { ...this.ref, index: i, ...(this.wait ? { wait: true } : {}) }, TRANSFER_TIMEOUT_MS);
        data = Buffer.from(r.data || '', 'base64');
      } catch (e) {
        if (this.state !== 'loading') return true;
        if (e?.code === 'NOT_CONNECTED' || e?.code === 'DISCONNECTED') throw e;
        if (this.wait) {
          if (Date.now() - this.lastChunkAt > this.idleMs) throw e;
          if (++this.misses % 5 === 0) await this.refresh();
          return false;
        }
        if (attempt >= CHUNK_TRIES) throw e;
        await sleep(250 * attempt);
        continue;
      }
      if (this.state !== 'loading') return true;
      if (data.length !== this.lengthOf(i)) throw new Error('Datei unvollständig');
      await this.fh.write(data, 0, data.length, i * this.chunkSize);
      if (this.state !== 'loading' || this.have[i]) return true;
      this.have[i] = 1;
      this.count++;
      this.received += data.length;
      this.lastChunkAt = Date.now();
      this.wake(i);
      this.emit('progress', this.received, this.size);
      if (this.count === this.chunks) await this.finish();
      return true;
    }
  }

  /** Ist die Datei inzwischen ganz auf dem Handy, nicht mehr warten und mehr Stücke zugleich holen. */
  async refresh() {
    try {
      const info = await this.session.request('fileInfo', this.ref);
      if (info.complete && this.wait) {
        this.wait = false;
        this.spawn();
      }
    } catch {
      // nächster Versuch
    }
  }

  wake(i) {
    const list = this.waiters.get(i);
    this.waiters.delete(i);
    this.urgent = this.urgent.filter((x) => x !== i);
    list?.forEach((w) => w.resolve());
  }

  /**
   * Auf Stück i warten und es vorziehen; ab hier geht es danach der Reihe nach weiter. cancel() gibt
   * es frei, wenn die Wiedergabe woanders hinspringt.
   */
  want(i) {
    if (this.have[i]) return { promise: Promise.resolve(), cancel() {} };
    if (this.state !== 'loading') return { promise: Promise.reject(this.error || cancelled()), cancel() {} };
    let waiter;
    const promise = new Promise((resolve, reject) => {
      waiter = { resolve, reject };
    });
    this.waiters.set(i, [...(this.waiters.get(i) || []), waiter]);
    this.urgent = [i, ...this.urgent.filter((x) => x !== i)];
    this.playhead = i;
    this.spawn();
    return {
      promise,
      cancel: () => {
        const rest = (this.waiters.get(i) || []).filter((w) => w !== waiter);
        if (rest.length) {
          this.waiters.set(i, rest);
        } else {
          this.waiters.delete(i);
          this.urgent = this.urgent.filter((x) => x !== i);
        }
      },
    };
  }

  /** Bytes von Stück i (muss da sein) – aus der halben Datei oder, wenn fertig, aus der fertigen. */
  async readChunk(i) {
    const buf = Buffer.alloc(this.lengthOf(i));
    if (this.state === 'complete' || this.finishing) {
      const file = await this.done;
      const fh = await fsp.open(file, 'r');
      try {
        await fh.read(buf, 0, buf.length, i * this.chunkSize);
      } finally {
        await fh.close();
      }
      return buf;
    }
    if (this.state !== 'loading' || !this.fh) throw this.error || cancelled();
    const p = this.fh.read(buf, 0, buf.length, i * this.chunkSize);
    this.reads.add(p);
    try {
      await p;
    } finally {
      this.reads.delete(p);
    }
    return buf;
  }

  async finish() {
    if (this.finishing) return;
    this.finishing = true;
    try {
      await Promise.allSettled([...this.reads]);
      const fh = this.fh;
      this.fh = null;
      await fh.close();
      await fsp.rename(this.part, this.target);
      this.state = 'complete';
      // Die Kennung bleibt gültig (MediaStreams.tokens), die Verbindung zum Handy braucht sie nicht mehr – sonst hielte jedes
      // geladene Video seine alte Sitzung samt Puffern fest, bis MeshUp beendet wird.
      this.session = null;
      this.resolveDone(this.target);
    } catch (e) {
      this.finishing = false;
      this.fail(e);
    }
  }

  fail(error) {
    if (this.state !== 'loading') return;
    this.state = error?.code === 'CANCELLED' ? 'cancelled' : 'failed';
    this.error = error;
    for (const list of this.waiters.values()) list.forEach((w) => w.reject(error));
    this.waiters.clear();
    this.urgent = [];
    const fh = this.fh;
    this.fh = null;
    // Laufendes Lesen und Schreiben noch zu Ende bringen, dann die halbe Datei weg.
    Promise.allSettled([...this.reads])
      .then(() => fh?.close())
      .catch(() => {})
      .then(() => fsp.rm(this.part, { force: true }))
      .catch(() => {});
    this.rejectDone(error);
  }

  cancel() {
    this.fail(cancelled());
  }
}

/** Bytes start…end einer Übertragung als Web-Stream; wartet auf jedes Stück, bevor es kommt. */
function downloadStream(dl, start, end) {
  let pos = start;
  let wanted = null;
  return new ReadableStream({
    async pull(controller) {
      if (pos > end) {
        controller.close();
        return;
      }
      const i = Math.floor(pos / dl.chunkSize);
      wanted = dl.want(i);
      try {
        await wanted.promise;
      } finally {
        wanted = null;
      }
      const data = await dl.readChunk(i);
      const from = pos - i * dl.chunkSize;
      const to = Math.min(data.length, end - i * dl.chunkSize + 1);
      controller.enqueue(new Uint8Array(data.buffer, data.byteOffset + from, to - from));
      pos += to - from;
    },
    cancel() {
      wanted?.cancel();
    },
  });
}

/**
 * Laufende Übertragungen vom Handy, je Datei im Zwischenspeicher genau eine – Abspielen, Öffnen und
 * Speichern teilen sie sich. Die Oberfläche spielt eine über meshup-media://s/<kennung> ab, schon
 * während sie lädt (Range wie bei lokalen Dateien; fehlende Stellen werden vorgezogen). Ist sie fertig,
 * kommt dieselbe Adresse aus der fertigen Datei. onTransfer bekommt den Fortschritt wie bei download();
 * options gehen an MediaDownload (Tests: kürzere Wartezeiten).
 */
class MediaStreams {
  constructor(cache, onTransfer = () => {}, options = {}) {
    this.cache = cache;
    this.onTransfer = onTransfer;
    this.options = options;
    /** Zieldatei → {promise} (schon während fileInfo läuft, damit keine zweite beginnt). */
    this.running = new Map();
    /** Kennung → MediaDownload. */
    this.tokens = new Map();
  }

  /**
   * Übertragung für die Datei von ref – die laufende oder eine neue. Fehlt die Datei noch auf dem
   * Handy, lädt es sie; mit wait wird dann auf sie gewartet, sonst gibt es den Fehler FILE_INCOMPLETE.
   */
  get(session, ref, name, { wait = false } = {}) {
    const target = this.cache.file(ref, name);
    let entry = this.running.get(target);
    if (!entry) {
      entry = {};
      entry.promise = this.begin(session, ref, target, wait, entry);
      this.running.set(target, entry);
      entry.promise.catch(() => this.settle(target, entry));
    }
    return entry.promise;
  }

  settle(target, entry) {
    if (this.running.get(target) === entry) this.running.delete(target);
  }

  async begin(session, ref, target, wait, entry) {
    const info = await session.request('fileInfo', ref);
    if (!info.complete) {
      await session.request('download', ref).catch(() => {});
      if (!wait) throw Object.assign(new Error('incomplete'), { code: 'FILE_INCOMPLETE', info });
    }
    // Inzwischen vergessen (reset: abgemeldet, anderes Handy): nichts mehr auf die Platte.
    if (this.running.get(target) !== entry) throw cancelled();
    const dl = new MediaDownload(session, ref, target, info, { ...this.options, wait: !info.complete });
    dl.token = crypto.randomBytes(12).toString('hex');
    this.tokens.set(dl.token, dl);
    dl.on('progress', (received, total) => this.onTransfer({ ref, kind: 'download', received, total }));
    dl.done.then(
      () => {
        this.settle(target, entry);
        this.onTransfer({ ref, kind: 'download', done: true });
        this.cache.prune(this.busy()).catch(() => {});
      },
      (e) => {
        this.settle(target, entry);
        this.tokens.delete(dl.token);
        this.onTransfer({ ref, kind: 'download', done: true, failed: true, cancelled: e?.code === 'CANCELLED' });
      },
    );
    await dl.start();
    return dl;
  }

  /**
   * Abgemeldet bzw. anderes Handy: laufende Übertragungen abbrechen (ihre halben Dateien gehen weg) und alle Adressen
   * (meshup-media://s/…) vergessen – auch die fertiger Dateien des bisherigen Kontos.
   */
  reset() {
    for (const dl of this.tokens.values()) dl.cancel();
    this.tokens.clear();
    this.running.clear();
  }

  /** Läuft für diese Datei gerade eine Übertragung? */
  isRunning(ref, name) {
    return this.running.has(this.cache.file(ref, name));
  }

  /** Ordner laufender Übertragungen – die räumt prune nicht weg. */
  busy() {
    return new Set([...this.running.keys()].map((f) => path.dirname(f)));
  }

  url(dl) {
    return `${SCHEME}://s/${dl.token}`;
  }

  /** Abbrechen (die halbe Datei wird gelöscht); false, wenn keine lief. */
  async cancel(ref, name) {
    const entry = this.running.get(this.cache.file(ref, name));
    const dl = entry ? await entry.promise.catch(() => null) : null;
    if (!dl || dl.state !== 'loading') return false;
    dl.cancel();
    return true;
  }

  /** Antwort für meshup-media://s/<kennung>, mit Range – auch während die Datei noch lädt. */
  async respond(request) {
    const dl = this.tokens.get(new URL(request.url).pathname.replace(/^\//, ''));
    if (!dl) return new Response('not found', { status: 404 });
    if (dl.state === 'complete') return fileResponse(dl.target, request);
    if (dl.state !== 'loading') return new Response('gone', { status: 410 });
    const range = byteRange(request.headers.get('range'), dl.size);
    return rangeResponse(dl.size, mimeOf(dl.target), range, (start, end) => downloadStream(dl, start, end));
  }
}

const TRASH = '.trash-';

/** Ordner sofort zur Seite räumen und dann löschen (siehe MediaCache.clear); geht das Umbenennen nicht, an Ort und Stelle. */
async function clearDir(dir) {
  const trash = `${dir}${TRASH}${Date.now()}-${crypto.randomBytes(4).toString('hex')}`;
  let target = trash;
  try {
    fs.renameSync(dir, trash);
  } catch (e) {
    if (e.code === 'ENOENT') return;
    target = dir;
  }
  await fsp.rm(target, { recursive: true, force: true, maxRetries: 3 });
}

/** Zur Seite geräumte Ordner („<dir>.trash-…“) löschen, die ein früherer Lauf nicht mehr geschafft hat. */
async function sweepTrash(dir) {
  const parent = path.dirname(dir);
  const prefix = `${path.basename(dir)}${TRASH}`;
  for (const name of await fsp.readdir(parent).catch(() => [])) {
    if (name.startsWith(prefix)) await fsp.rm(path.join(parent, name), { recursive: true, force: true }).catch(() => {});
  }
}

/** Zwischenspeicher für geladene Dateien (zum Abspielen und Öffnen), höchstens CACHE_LIMIT. */
class MediaCache {
  constructor(dir) {
    this.dir = dir;
  }

  file(ref, name) {
    const key = crypto.createHash('sha256').update(JSON.stringify(ref)).digest('hex').slice(0, 24);
    return path.join(this.dir, key, safeFileName(name));
  }

  async has(file) {
    try {
      return (await fsp.stat(file)).isFile();
    } catch {
      return false;
    }
  }

  /**
   * Alles löschen (abgemeldet, anderes Handy gekoppelt): Der Ordner wird sofort zur Seite geräumt (umbenannt) – ab da findet
   * niemand mehr etwas darin, und Neues landet in einem frischen –, dann gelöscht. Liefert, wenn er weg ist.
   */
  async clear() {
    await clearDir(this.dir);
  }

  /** Reste eines unterbrochenen clear() (MeshUp beendet, während gelöscht wurde) beim Start wegräumen. */
  sweepTrash() {
    return sweepTrash(this.dir);
  }

  /** Älteste Einträge löschen, bis der Speicher wieder unter der Grenze liegt; keep: Ordner, die bleiben. */
  async prune(keep = new Set()) {
    let entries;
    try {
      entries = await fsp.readdir(this.dir, { withFileTypes: true });
    } catch {
      return;
    }
    const dirs = [];
    let total = 0;
    for (const e of entries) {
      if (!e.isDirectory()) continue;
      const d = path.join(this.dir, e.name);
      if (keep.has(d)) continue;
      let size = 0;
      let time = 0;
      for (const f of await fsp.readdir(d).catch(() => [])) {
        const st = await fsp.stat(path.join(d, f)).catch(() => null);
        if (!st) continue;
        size += st.size;
        time = Math.max(time, st.atimeMs, st.mtimeMs);
      }
      dirs.push({ d, size, time });
      total += size;
    }
    dirs.sort((a, b) => a.time - b.time);
    for (const x of dirs) {
      if (total <= CACHE_LIMIT) break;
      await fsp.rm(x.d, { recursive: true, force: true });
      total -= x.size;
    }
  }
}

/**
 * Anfragen, deren Antwort (Bild bzw. Ton als {mime, data}) auf die Platte darf – sie ändert sich unter denselben Angaben nie.
 * Sticker (Stufe 35): „media“ mit sticker: true (das Medium einer Nachricht) und „stickerMedia“ mit der SHA-256 des Stickers
 * (sticker), auch als Standbild (still).
 */
const CACHEABLE = new Set(['media', 'avatar', 'storyMedia', 'stickerMedia', 'customEmoji', 'feedMedia']);
/** Nur diese Angaben (keine Kartenausschnitte: die hängen an Position und Einstellungen des Handys). */
const CACHEABLE_PARAMS = new Set(['message', 'thumb', 'link', 'cover', 'preview', 'avatarId', 'story', 'sticker', 'still', 'emoji', 'image']);
/** Kennung eines Stickers bzw. eines eigenen Emojis eines Netzes (Stufe 41) auf dem Handy: SHA-256 seines Inhalts – nie für einen anderen. */
const STICKER_ID = /^[0-9a-f]{64}$/i;
/**
 * Profilbilder nur, wenn ihre Kennung (Dateiname auf dem Handy) nie für einen anderen Inhalt stehen kann: mit Prüfsumme
 * (MediaFiles.saveAvatar: „<besitzer>_<12 hex>.jpg“) bzw. einmalig (Link-Bilder „…-<12 hex>_link.jpg“).
 */
const STABLE_AVATAR = /(_[0-9a-f]{12}\.(jpe?g|png|webp)|-[0-9a-f]{12}_link\.jpg)$/i;

/**
 * Bilder des Feeds (Stufe 62, „feedMedia“ mit image): Kennung = Dateiname auf dem Handy mit einmaligem Zusatz
 * (MediaFiles.unique: „…-<12 hex>.jpg“, auch „_thumb“ und „_link“) – nie für ein anderes Bild.
 */
const STABLE_FEED_IMAGE = /-[0-9a-f]{12}(_thumb|_link)?\.jpg$/i;

/** Dateiendung zum MIME-Typ – der Dateiname bestimmt, als was meshup-media: die Datei ausliefert. */
function extOf(mime) {
  const m = String(mime || '').toLowerCase().split(';')[0].trim();
  return Object.keys(MIME).find((ext) => MIME[ext] === m) || 'bin';
}

/**
 * Bilder vom Handy (Fotos, Vorschaubilder, Profilbilder, Status, Link-Bilder, Sprachnachrichten) auf der Platte statt als
 * Blob in der Oberfläche: im Zwischenspeicher (MediaCache, gemeinsame Grenze), je Handy (scope) und Anfrage ein Ordner mit
 * einer Datei „media.<endung>“. Danach kommen sie ohne das Handy – auch nach einem Neustart. Profilbilder tragen eine
 * Prüfsumme im Namen (avatarId) – ein neues Bild ist eine neue Anfrage.
 */
class CachedRequests {
  /** @param {MediaCache} cache  @param {{request: (t: string, params: object) => Promise<{mime: string, data: string}>, scope?: () => string}} options */
  constructor(cache, { request, scope = () => '' }) {
    this.cache = cache;
    this.request = request;
    this.scope = scope;
    this.running = new Map();
    /** Zählt reset(): Eine Antwort, die erst danach kommt, gehört zum vorigen Konto und landet nicht mehr auf der Platte. */
    this.generation = 0;
  }

  /** Abgemeldet bzw. anderes Handy: Was noch unterwegs ist, wird verworfen statt gespeichert. */
  reset() {
    this.generation++;
    this.running.clear();
  }

  /** Schlüssel im Zwischenspeicher; null, wenn die Anfrage nicht auf die Platte darf. */
  ref(t, params) {
    if (!CACHEABLE.has(t) || !params || typeof params !== 'object' || Array.isArray(params)) return null;
    const clean = {};
    for (const k of Object.keys(params).sort()) {
      const v = params[k];
      if (!CACHEABLE_PARAMS.has(k) || !['string', 'number', 'boolean'].includes(typeof v)) return null;
      clean[k] = v;
    }
    if (!Object.keys(clean).length) return null;
    if (t === 'avatar' && !STABLE_AVATAR.test(String(clean.avatarId || ''))) return null;
    if (t === 'stickerMedia' && !STICKER_ID.test(String(clean.sticker || ''))) return null;
    if (t === 'feedMedia' && !STABLE_FEED_IMAGE.test(String(clean.image || ''))) return null;
    if (t !== 'feedMedia' && 'image' in clean) return null;
    if (t === 'customEmoji' && !STICKER_ID.test(String(clean.emoji || ''))) return null;
    return { cached: t, scope: String(this.scope() || ''), ...clean };
  }

  async find(dir) {
    const names = await fsp.readdir(dir).catch(() => []);
    const name = names.find((n) => n.startsWith('media.') && !n.endsWith('.part'));
    return name ? path.join(dir, name) : null;
  }

  /** Pfad der Datei – aus dem Zwischenspeicher oder eben vom Handy geholt (gleiche Anfragen zugleich nur einmal). */
  async file(t, params) {
    const ref = this.ref(t, params);
    if (!ref) throw Object.assign(new Error('Nicht zwischenspeicherbar'), { code: 'BAD_REQUEST' });
    const dir = path.dirname(this.cache.file(ref, 'media'));
    // Die Suche gehört zur Anfrage: Mit ihrem veralteten „nichts da“ fragte eine gleiche Anfrage sonst noch einmal das Handy.
    let job = this.running.get(dir);
    if (!job) {
      const generation = this.generation;
      const current = () => {
        if (generation !== this.generation) throw cancelled();
      };
      job = (async () => {
        const hit = await this.find(dir);
        current();
        if (hit) return hit;
        const r = await this.request(t, params);
        current();
        const data = Buffer.from(String(r?.data || ''), 'base64');
        const file = path.join(dir, `media.${extOf(r?.mime)}`);
        await fsp.mkdir(dir, { recursive: true });
        await fsp.writeFile(`${file}.part`, data);
        await fsp.rename(`${file}.part`, file);
        return file;
      })().finally(() => {
        if (this.running.get(dir) === job) this.running.delete(dir);
      });
      this.running.set(dir, job);
    }
    return job;
  }
}

/** Inhalt der Zwischenablage (Electron ≥ 42: W3C-artig, mit Rohformaten des Systems als eigener Typ). */
async function clipboardItems(board) {
  try {
    return await board.read();
  } catch {
    return [];
  }
}

const RAW = /^electron application\/osclipboard;format="(.*)"$/;

/** Windows: DROPFILES (CF_HDROP) – Kopf, dann nullterminierte UTF-16-Pfade. */
function parseDropFiles(buf) {
  if (buf.length < 20) return [];
  const offset = buf.readUInt32LE(0);
  const wide = buf.readUInt32LE(16) !== 0;
  const text = wide ? buf.subarray(offset).toString('utf16le') : buf.subarray(offset).toString('latin1');
  return text.split('\u0000').filter(Boolean);
}

/**
 * Pfade aus der Zwischenablage, wenn im Dateimanager Dateien kopiert wurden: text/uri-list (Linux,
 * macOS), x-special/gnome-copied-files (GNOME), CF_HDROP bzw. FileNameW (Windows).
 */
async function clipboardPaths(board = clipboard) {
  const out = new Set();
  const fromUris = (text) => {
    for (const line of String(text || '').split(/\r?\n/)) {
      const l = line.trim();
      if (!l.startsWith('file://')) continue;
      try {
        out.add(fileURLToPath(l));
      } catch {
        // keine lokale Datei
      }
    }
  };
  for (const item of await clipboardItems(board)) {
    for (const type of item.types) {
      const raw = RAW.exec(type)?.[1] || '';
      try {
        if (type === 'text/uri-list' || /^(text\/uri-list|x-special\/gnome-copied-files|public\.file-url)$/.test(raw)) {
          fromUris(await (await item.getType(type)).text());
        } else if (/^(CF_HDROP|FileNameW)$/i.test(raw)) {
          const buf = Buffer.from(await (await item.getType(type)).arrayBuffer());
          if (/^CF_HDROP$/i.test(raw)) parseDropFiles(buf).forEach((p) => out.add(p));
          else {
            const name = buf.toString('utf16le').replace(/\u0000+$/, '');
            if (name) out.add(name);
          }
        }
      } catch {
        // Format verschwunden oder nicht lesbar – dann eben nicht.
      }
    }
  }
  return [...out];
}

/** Bild aus der Zwischenablage (Bytes, möglichst PNG); null, wenn keins drin ist. */
async function clipboardImage(board = clipboard) {
  for (const item of await clipboardItems(board)) {
    const type = item.types.find((t) => t === 'image/png') || item.types.find((t) => /^image\//.test(t));
    if (!type) continue;
    try {
      return Buffer.from(await (await item.getType(type)).arrayBuffer());
    } catch {
      // nächster Eintrag
    }
  }
  return null;
}

/** [board] nur für Tests anders (Linux: clipboard.selection). */
async function copyImage(bytes, board = clipboard) {
  const image = nativeImage.createFromBuffer(Buffer.from(bytes));
  if (image.isEmpty()) throw new Error('Kein Bild');
  const png = image.toPNG();
  await board.write([new ClipboardItem({ 'image/png': new Blob([png], { type: 'image/png' }) })]);
}

function cacheDir() {
  return path.join(app.getPath('userData'), 'media-cache');
}

module.exports = {
  SCHEME,
  registerScheme,
  LocalFiles,
  MediaCache,
  clearDir,
  sweepTrash,
  safeFileName,
  runsOnOpen,
  CachedRequests,
  extOf,
  MediaDownload,
  MediaStreams,
  byteRange,
  upload,
  download,
  clipboardPaths,
  clipboardImage,
  copyImage,
  parseDropFiles,
  mimeOf,
  cacheDir,
};
