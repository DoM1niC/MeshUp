'use strict';

/**
 * Dateien zwischen Computer und Handy. Senden geht in Stücken (`upload`, je 1 MiB), Laden ebenso
 * (`fileChunk`), damit auch große Videos durch die Verbindung passen. Dazu: Zwischenablage (Bilder
 * und im Dateimanager kopierte Dateien), Dateidialoge und das Protokoll meshup-media:, über das die
 * Oberfläche lokale Dateien anzeigt und große Videos mit Spulen abspielt – ohne Pfade zu kennen.
 */
const fs = require('node:fs');
const fsp = require('node:fs/promises');
const path = require('node:path');
const crypto = require('node:crypto');
const { Readable } = require('node:stream');
const { fileURLToPath } = require('node:url');
const { app, clipboard, ClipboardItem, nativeImage, protocol } = require('electron');

const SCHEME = 'meshup-media';
const UPLOAD_CHUNK = 1024 * 1024;
const TRANSFER_TIMEOUT_MS = 90000;
const PARALLEL_CHUNKS = 3;
const CACHE_LIMIT = 2 * 1024 * 1024 * 1024;

const MIME = {
  jpg: 'image/jpeg', jpeg: 'image/jpeg', jfif: 'image/jpeg', png: 'image/png', gif: 'image/gif', webp: 'image/webp',
  heic: 'image/heic', heif: 'image/heif', avif: 'image/avif', bmp: 'image/bmp', tif: 'image/tiff', tiff: 'image/tiff',
  mp4: 'video/mp4', m4v: 'video/mp4', mov: 'video/quicktime', webm: 'video/webm', mkv: 'video/x-matroska',
  '3gp': 'video/3gpp', avi: 'video/x-msvideo', mp3: 'audio/mpeg', m4a: 'audio/mp4', aac: 'audio/aac',
  ogg: 'audio/ogg', opus: 'audio/ogg', oga: 'audio/ogg', wav: 'audio/wav', flac: 'audio/flac',
  pdf: 'application/pdf', zip: 'application/zip', txt: 'text/plain', csv: 'text/csv', json: 'application/json',
  doc: 'application/msword', docx: 'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
  xls: 'application/vnd.ms-excel', xlsx: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
  ppt: 'application/vnd.ms-powerpoint', pptx: 'application/vnd.openxmlformats-officedocument.presentationml.presentation',
  odt: 'application/vnd.oasis.opendocument.text', ods: 'application/vnd.oasis.opendocument.spreadsheet',
  apk: 'application/vnd.android.package-archive', epub: 'application/epub+zip',
};

function mimeOf(name) {
  const ext = path.extname(name || '').slice(1).toLowerCase();
  return MIME[ext] || 'application/octet-stream';
}

/** Das Schema muss vor app.ready angemeldet sein. */
function registerScheme() {
  protocol.registerSchemesAsPrivileged([{ scheme: SCHEME, privileges: { standard: true, secure: true, stream: true, supportFetchAPI: true } }]);
}

/**
 * Freigegebene Dateien: Kennung → Pfad. Die Oberfläche bekommt nur Kennungen und URLs
 * (meshup-media://f/<kennung>), keine Pfade.
 */
class LocalFiles {
  constructor() {
    this.paths = new Map();
  }

  add(file) {
    for (const [token, p] of this.paths) if (p === file) return token;
    const token = crypto.randomBytes(12).toString('hex');
    this.paths.set(token, file);
    return token;
  }

  path(token) {
    return this.paths.get(String(token)) || null;
  }

  url(token) {
    return `${SCHEME}://f/${token}`;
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
    let st;
    try {
      st = await fsp.stat(file);
    } catch {
      return new Response('not found', { status: 404 });
    }
    const type = mimeOf(file);
    const range = /^bytes=(\d*)-(\d*)$/.exec(request.headers.get('range') || '');
    if (range && st.size > 0) {
      let start = range[1] === '' ? Math.max(0, st.size - Number(range[2])) : Number(range[1]);
      let end = range[1] !== '' && range[2] !== '' ? Number(range[2]) : st.size - 1;
      end = Math.min(end, st.size - 1);
      if (start > end) return new Response(null, { status: 416, headers: { 'Content-Range': `bytes */${st.size}` } });
      const body = Readable.toWeb(fs.createReadStream(file, { start, end }));
      return new Response(body, {
        status: 206,
        headers: { 'Content-Type': type, 'Content-Length': String(end - start + 1), 'Content-Range': `bytes ${start}-${end}/${st.size}`, 'Accept-Ranges': 'bytes' },
      });
    }
    const body = Readable.toWeb(fs.createReadStream(file));
    return new Response(body, { headers: { 'Content-Type': type, 'Content-Length': String(st.size), 'Accept-Ranges': 'bytes' } });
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
  try {
    let next = 0;
    const worker = async () => {
      while (next < info.chunks) {
        const index = next++;
        const r = await session.request('fileChunk', { ...ref, index }, TRANSFER_TIMEOUT_MS);
        const data = Buffer.from(r.data, 'base64');
        await fh.write(data, 0, data.length, index * info.chunkSize);
        received += data.length;
        onProgress?.(received, info.size);
      }
    };
    await Promise.all(Array.from({ length: Math.min(PARALLEL_CHUNKS, Math.max(1, info.chunks)) }, worker));
  } finally {
    await fh.close();
  }
  if (received !== info.size) {
    await fsp.rm(tmp, { force: true });
    throw new Error('Datei unvollständig');
  }
  await fsp.rename(tmp, target);
  return info;
}

/** Zwischenspeicher für geladene Dateien (zum Abspielen und Öffnen), höchstens CACHE_LIMIT. */
class MediaCache {
  constructor(dir) {
    this.dir = dir;
  }

  file(ref, name) {
    const key = crypto.createHash('sha256').update(JSON.stringify(ref)).digest('hex').slice(0, 24);
    const safe = String(name || 'file').replace(/[\\/:*?"<>|\u0000-\u001f]/g, '_').slice(0, 120) || 'file';
    return path.join(this.dir, key, safe);
  }

  async has(file) {
    try {
      return (await fsp.stat(file)).isFile();
    } catch {
      return false;
    }
  }

  /** Älteste Einträge löschen, bis der Speicher wieder unter der Grenze liegt. */
  async prune() {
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

module.exports = { SCHEME, registerScheme, LocalFiles, MediaCache, upload, download, clipboardPaths, clipboardImage, copyImage, parseDropFiles, mimeOf, cacheDir };
