'use strict';

/**
 * Fremde Bibliotheken der Oberfläche, die erst bei Bedarf nachkommen (renderer/lazy.js) – nur für Sticker:
 *
 *  - ONNX Runtime Web (MIT, Microsoft): „Freistellen“ im Sticker-Editor (stickereditor.js) als WebAssembly, ein Thread, ohne
 *    Worker – ort.wasm.min.js (klassisches Skript, global „ort“), dazu der Emscripten-Teil (.mjs, per import() geladen) und
 *    die WASM-Datei (die Oberfläche reicht ihre Bytes selbst herein: env.wasm.wasmBinary).
 *  - lottie-web (MIT, Airbnb): animierte Lottie-Sticker, nur der SVG-Teil ohne Ausdrücke (lottie_light – kein eval).
 *
 * Quelle sind die devDependencies (Versionen fest in package.json); kopiert nach src/renderer/vendor/ – nicht eingecheckt
 * (.gitignore), angelegt von npm ci/npm install (postinstall), npm test (pretest) und npm start (tools/start.js). Electron
 * lädt sie von dort (electron-builder packt src/**, die devDependencies selbst nicht), der Web-Build kopiert sie aus
 * node_modules mit (build-web.js). So liegt die gut 14 MB große WASM-Datei nicht im Repository.
 *
 *   node tools/vendor.js
 */
const fs = require('node:fs');
const path = require('node:path');

const ROOT = path.join(__dirname, '..');
const RENDERER = path.join(ROOT, 'src', 'renderer');
const MODULES = path.join(ROOT, 'node_modules');

/** Ziel (relativ zu src/renderer bzw. zum Web-Build) → Quelle in node_modules. */
const FILES = Object.freeze({
  'vendor/ort/ort.wasm.min.js': 'onnxruntime-web/dist/ort.wasm.min.js',
  'vendor/ort/ort-wasm-simd-threaded.mjs': 'onnxruntime-web/dist/ort-wasm-simd-threaded.mjs',
  'vendor/ort/ort-wasm-simd-threaded.wasm': 'onnxruntime-web/dist/ort-wasm-simd-threaded.wasm',
  'vendor/lottie_light.min.js': 'lottie-web/build/player/lottie_light.min.js',
  'vendor/LICENSE-lottie-web.md': 'lottie-web/LICENSE.md',
});

/** Das npm-Paket von ONNX Runtime Web bringt keine Lizenzdatei mit (nur den Kopf in ort.wasm.min.js) – hier ihr Text. */
const ORT_LICENSE = `ONNX Runtime Web (https://github.com/microsoft/onnxruntime, npm onnxruntime-web)

MIT License

Copyright (c) Microsoft Corporation

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.

Die WebAssembly-Datei enthält weitere Teile unter eigenen Lizenzen (u. a. ONNX, Protocol Buffers, Eigen, Abseil,
FlatBuffers): https://github.com/microsoft/onnxruntime/blob/main/ThirdPartyNotices.txt
`;

/** Ziel → Inhalt bzw. absoluter Pfad der Quelle; fehlt ein Paket (npm ci noch nicht gelaufen), wirft es. */
function vendorFiles() {
  const out = new Map();
  for (const [dest, src] of Object.entries(FILES)) {
    const file = path.join(MODULES, src);
    if (!fs.existsSync(file)) throw new Error(`${src} fehlt – erst npm ci in desktop/`);
    out.set(dest, file);
  }
  out.set('vendor/ort/LICENSE.txt', Buffer.from(ORT_LICENSE));
  return out;
}

/** Nach src/renderer/vendor kopieren, was dort fehlt oder sich geändert hat. Liefert die Zahl kopierter Dateien. */
function ensureVendor({ quiet = false } = {}) {
  let copied = 0;
  for (const [dest, src] of vendorFiles()) {
    const target = path.join(RENDERER, dest);
    const data = Buffer.isBuffer(src) ? src : null;
    const size = data ? data.length : fs.statSync(src).size;
    const st = fs.existsSync(target) ? fs.statSync(target) : null;
    if (st && st.size === size && (data ? fs.readFileSync(target).equals(data) : st.mtimeMs >= fs.statSync(src).mtimeMs)) continue;
    fs.mkdirSync(path.dirname(target), { recursive: true });
    if (data) fs.writeFileSync(target, data);
    else fs.copyFileSync(src, target);
    copied++;
  }
  if (!quiet && copied) console.log(`Fremde Bibliotheken für Sticker → src/renderer/vendor (${copied} Dateien)`);
  return copied;
}

if (require.main === module) {
  try {
    ensureVendor();
  } catch (e) {
    console.error(e.message || e);
    process.exit(1);
  }
}

module.exports = { FILES, vendorFiles, ensureVendor };
