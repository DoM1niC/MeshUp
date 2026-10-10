'use strict';
// Vorkomprimieren für site/server.js: legt neben Text-Dateien (JS, CSS, HTML, JSON, SVG, Manifest) eine .br- (Brotli,
// Stufe 11) und eine .gz-Fassung (gzip, Stufe 9). Der Server liefert dann diese statt bei jedem ersten Abruf nach einem
// Neustart selbst zu komprimieren (app.js von MeshUp im Browser: gut 2 s mit Brotli 11). Nur, wenn es spürbar kleiner
// wird; veraltete und verwaiste Fassungen gehen.
//
//   node site/tools/precompress.cjs <ordner> [<ordner> …]     # z. B. site/web (macht desktop/tools/build-web.js selbst)
//
// Die Dateien sind gebaut, nicht eingecheckt (.gitignore); deploy/install.sh ruft das vor dem Hochladen auf.

const fs = require('node:fs');
const path = require('node:path');
const zlib = require('node:zlib');

const EXTENSIONS = new Set(['.js', '.mjs', '.css', '.html', '.json', '.svg', '.webmanifest', '.xml', '.txt']);
/** Kleiner lohnt nicht (der Server komprimiert ab 256 Byte; so kleine kosten kaum Zeit). */
const MIN_SIZE = 1024;
/** Mindestens so viel kleiner, sonst bleibt nur das Original. */
const MIN_SAVING = 0.05;

const ENCODINGS = [
  {
    ext: '.br',
    compress: (raw) =>
      zlib.brotliCompressSync(raw, {
        params: {
          [zlib.constants.BROTLI_PARAM_QUALITY]: 11,
          [zlib.constants.BROTLI_PARAM_SIZE_HINT]: raw.length,
          [zlib.constants.BROTLI_PARAM_MODE]: zlib.constants.BROTLI_MODE_TEXT,
        },
      }),
  },
  { ext: '.gz', compress: (raw) => zlib.gzipSync(raw, { level: 9 }) },
];

function walk(dir, out = []) {
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    if (entry.name.startsWith('.')) continue;
    const p = path.join(dir, entry.name);
    if (entry.isDirectory()) walk(p, out);
    else if (entry.isFile()) out.push(p);
  }
  return out;
}

/** Fassungen für alle Text-Dateien unter dir; liefert {written, removed, bytes: {raw, br, gz}}. */
function precompressDir(dir) {
  const stats = { written: 0, removed: 0, bytes: { raw: 0, br: 0, gz: 0 } };
  const files = walk(dir);
  const present = new Set(files);
  for (const file of files) {
    const enc = ENCODINGS.find((e) => file.endsWith(e.ext));
    if (enc) {
      // Verwaist (Original weg): weg damit.
      if (!present.has(file.slice(0, -enc.ext.length))) {
        fs.rmSync(file, { force: true });
        stats.removed++;
      }
      continue;
    }
    if (!EXTENSIONS.has(path.extname(file).toLowerCase())) continue;
    const raw = fs.readFileSync(file);
    const mtime = fs.statSync(file).mtimeMs;
    stats.bytes.raw += raw.length;
    for (const e of ENCODINGS) {
      const target = file + e.ext;
      if (raw.length < MIN_SIZE) {
        if (fs.existsSync(target)) {
          fs.rmSync(target, { force: true });
          stats.removed++;
        }
        continue;
      }
      // Schon da und nicht älter als das Original: nichts zu tun.
      const st = fs.statSync(target, { throwIfNoEntry: false });
      if (st && st.mtimeMs >= mtime && st.size > 0) {
        stats.bytes[e.ext.slice(1)] += st.size;
        continue;
      }
      const packed = e.compress(raw);
      if (packed.length > raw.length * (1 - MIN_SAVING)) {
        if (st) {
          fs.rmSync(target, { force: true });
          stats.removed++;
        }
        continue;
      }
      fs.writeFileSync(target, packed);
      stats.written++;
      stats.bytes[e.ext.slice(1)] += packed.length;
    }
  }
  return stats;
}

module.exports = { precompressDir, EXTENSIONS };

if (require.main === module) {
  const dirs = process.argv.slice(2);
  if (!dirs.length) {
    console.error('Aufruf: node site/tools/precompress.cjs <ordner> [<ordner> …]');
    process.exit(2);
  }
  for (const d of dirs) {
    const r = precompressDir(path.resolve(d));
    const kib = (n) => `${Math.round(n / 1024)} KiB`;
    console.log(`${d}: ${r.written} neu, ${r.removed} entfernt – ${kib(r.bytes.raw)} → br ${kib(r.bytes.br)}, gz ${kib(r.bytes.gz)}`);
  }
}
