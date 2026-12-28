'use strict';

/**
 * Baut MeshUp im Browser (https://meshup.3xd.eu/web/) – dieselbe Oberfläche wie am Computer, statt Preload
 * und Hauptprozess die Browser-Seite aus src/web (window.meshup):
 *
 *   npm run build:web                       → meshup_landing/web (Repo neben diesem, ../../meshup-landing/web)
 *   node tools/build-web.js [--out <Ordner>] [--relay wss://mesh-node1.3xd.eu/ws] [--minify] [--keep-comments] [--no-precompress]
 *
 * Ausgabe (alles selbst gehostet, keine fremden Ressourcen, keine Inline-Skripte – passt zur strengen CSP aus
 * web/README.md in meshup_landing):
 *   index.html, app.js (src/web gebündelt mit esbuild, dahinter src/renderer in der Reihenfolge aus dessen
 *   index.html – ohne die Teile, die erst bei Bedarf nachkommen: emojidata.js, callmedia.js, mapview.js und qrcode.js,
 *   siehe LAZY und renderer/lazy.js), app.css (style.css + web.css), callcodec.js und callworklet.js (AudioWorklet der Anrufe,
 *   eigene Dateien), sw.js (App-Gerüst, Cache-Name mit Prüfsumme), manifest.webmanifest, Symbole – dazu je Text-Datei
 *   eine .br- und .gz-Fassung (vorkomprimiert, nicht eingecheckt; deploy/install.sh dort legt sie sonst vor dem Hochladen an).
 *   Sticker (Stufe 35) bis auf sticker.js nachgeladen: stickerview.js, stickertexts.js, stickerpanel.js, stickermask.js, stickereditor.js, stickers.css, das Modell zum
 *   Freistellen (models/, aus src/renderer) und die fremden Bibliotheken unter vendor/ (tools/vendor.js: ONNX Runtime Web samt
 *   WASM-Datei, lottie-web – aus node_modules). Die großen davon (WASM, Modell) stehen nicht im Gerüst des Service Workers:
 *   Sie kommen erst beim ersten „Freistellen“ und dann aus dem Cache des Browsers; die WASM-Datei liegt vorkomprimiert daneben.
 * Lesbar, nicht verkleinert (der Code lässt sich prüfen): Die Oberfläche (src/renderer, auch die nachgeladenen Teile) kommt ohne
 * Kommentare, aber mit allen Namen und lesbar formatiert (esbuild ohne Verkleinern, [stripComments]) – die Kommentare stehen im
 * Quelltext; das spart gut 30 % (komprimiert). --keep-comments lässt sie drin, --minify verkleinert nur den gebündelten Teil.
 * README.md und README.en.md im Zielordner bleiben stehen, alles andere im Zielordner wird ersetzt.
 */
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const { execFileSync } = require('node:child_process');
const zlib = require('node:zlib');
const esbuild = require('esbuild');
const { vendorFiles } = require('./vendor');

const ROOT = path.join(__dirname, '..');
/** Die Landingpage (Repo meshup_landing), ausgecheckt neben diesem Repo – sie liefert den Web-Build unter /web/ aus. */
const LANDING = path.join(ROOT, '..', '..', 'meshup-landing');
const RENDERER = path.join(ROOT, 'src', 'renderer');
const WEB = path.join(ROOT, 'src', 'web');

function arg(name, fallback = null) {
  const i = process.argv.indexOf(`--${name}`);
  return i >= 0 && process.argv[i + 1] ? process.argv[i + 1] : fallback;
}

/** Skripte der Oberfläche in der Reihenfolge, in der Electron sie lädt. */
function rendererScripts() {
  const html = fs.readFileSync(path.join(RENDERER, 'index.html'), 'utf8');
  return [...html.matchAll(/<script src="([\w.-]+\.js)"><\/script>/g)].map((m) => m[1]);
}

/**
 * Teile der Oberfläche, die im Browser erst bei Bedarf nachkommen (renderer/lazy.js): Datei → Skripte darin, in der
 * Reihenfolge von index.html. callcodec.js liegt ohnehin einzeln da (AudioWorklet) und kommt vor callmedia.js.
 */
const LAZY = {
  'emojidata.js': ['emojidata.js'],
  'callmedia.js': ['callaudio.js', 'callvideo.js'],
  'mapview.js': ['mapmath.js', 'map.js'],
  // Status-Editor (Ebenen, Wetter- und Musikkarte samt Auswahl): erst beim ersten Status aus der Sendeansicht (sendview.js).
  'storyedit.js': ['storylayers.js', 'storycards.js', 'storypickers.js', 'storyeditor.js'],
  // Sticker: stehen nicht in index.html, auch Electron lädt sie erst bei Bedarf – je Datei ein Teil gleichen Namens.
  'stickerview.js': ['stickerview.js'],
  'stickertexts.js': ['stickertexts.js'],
  'stickerpanel.js': ['stickerpanel.js'],
  'stickermask.js': ['stickermask.js'],
  'stickereditor.js': ['stickereditor.js'],
};
/** Unverändert kopiert und ebenfalls erst bei Bedarf geladen (renderer/lazy.js): Stile der Sticker. */
const LAZY_STYLES = ['stickers.css'];
/** Modelle zum Freistellen aus src/renderer/models (stickermask.js MODELS) – groß, nicht im Gerüst. */
const MODELS = 'models';
/** Nur am Computer (brauchen den Hauptprozess, im Browser gibt es sie nicht): Einstellungen → Proxy. */
const DESKTOP_ONLY = ['proxy.js'];
/** Nicht in app.js: die nachgeladenen Teile, callcodec.js (eigene Datei) und was es nur am Computer gibt. */
const NOT_IN_APP = new Set(['callcodec.js', ...Object.values(LAZY).flat(), ...DESKTOP_ONLY]);

/** Skripte der Oberfläche, die in app.js stehen (ohne die nachgeladenen). */
function appScripts() {
  return rendererScripts().filter((f) => !NOT_IN_APP.has(f));
}

const section = (f, code = fs.readFileSync(path.join(RENDERER, f), 'utf8')) => `\n// ---- src/renderer/${f} ----\n${code}`;

/**
 * Kommentare weg, sonst unverändert lesbar: esbuild formatiert neu, benennt nichts um und verkleinert nicht. Rechtliche
 * Hinweise (/*! … *\/) bleiben. Skripte bleiben Skripte (keine Hülle) – die Funktionen der Dateien sind weiter global.
 */
async function stripComments(code) {
  return (await esbuild.transform(code, { legalComments: 'inline', target: ['es2022'], charset: 'utf8' })).code;
}

/** Binärdatei (WASM) als .br (Brotli 9 – Stufe 11 bräuchte 20 s für kaum weniger) und .gz daneben. */
function precompressBinary(file) {
  const raw = fs.readFileSync(file);
  fs.writeFileSync(`${file}.br`, zlib.brotliCompressSync(raw, { params: { [zlib.constants.BROTLI_PARAM_QUALITY]: 9, [zlib.constants.BROTLI_PARAM_SIZE_HINT]: raw.length } }));
  fs.writeFileSync(`${file}.gz`, zlib.gzipSync(raw, { level: 9 }));
}

function version() {
  const pkg = require(path.join(ROOT, 'package.json'));
  let commit = '';
  try {
    commit = execFileSync('git', ['rev-parse', '--short', 'HEAD'], { cwd: ROOT, encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim();
  } catch {
    // ohne git
  }
  return commit ? `${pkg.version}+${commit}` : pkg.version;
}

/**
 * out: Zielordner; precompress: .br/.gz neben die Text-Dateien legen (tools/precompress.cjs der Landingpage) – der Server liefert sie
 * dann, statt beim ersten Abruf nach jedem Neustart selbst zu komprimieren. Die Tests bauen ohne (schneller).
 */
async function build({ out, relay, minify = false, quiet = false, precompress = false, keepComments = false }) {
  const ver = version();
  const bundle = await esbuild.build({
    entryPoints: [path.join(WEB, 'main.js')],
    bundle: true,
    write: false,
    format: 'iife',
    platform: 'browser',
    target: ['es2022'],
    charset: 'utf8',
    legalComments: 'inline',
    minify,
    define: { __MESHUP_RELAY__: JSON.stringify(relay), __MESHUP_VERSION__: JSON.stringify(ver), __MESHUP_LAZY__: 'true' },
    // Die QR-Code-Bibliothek kommt nachgeladen (qrcode.js, siehe unten; src/web/api.js qrLibrary).
    external: ['qrcode'],
    logLevel: 'warning',
  });
  const webJs = bundle.outputFiles[0].text;
  const qr = await esbuild.build({
    entryPoints: [path.join(WEB, 'qr.js')],
    bundle: true,
    write: false,
    format: 'iife',
    platform: 'browser',
    target: ['es2022'],
    charset: 'utf8',
    legalComments: 'inline',
    minify,
    logLevel: 'warning',
  });
  // Jede Datei für sich (wie Electron sie lädt), davor ihre Abschnittsmarke – die bleibt, auch ohne die übrigen Kommentare.
  const sections = async (list) =>
    (await Promise.all(list.map(async (f) => section(f, keepComments ? undefined : await stripComments(fs.readFileSync(path.join(RENDERER, f), 'utf8')))))).join('\n');
  const renderer = await sections(appScripts());
  const files = new Map();
  files.set(
    'app.js',
    `/*! MeshUp im Browser ${ver} – Quelltext: https://git.3dns.eu/dom1nic/meshup (desktop/src/web, desktop/src/shared, desktop/src/renderer) */\n` +
      `// ---- src/web (esbuild) ----\n${webJs}\n${renderer}\n`,
  );
  files.set('app.css', `${fs.readFileSync(path.join(RENDERER, 'style.css'), 'utf8')}\n\n${fs.readFileSync(path.join(WEB, 'web.css'), 'utf8')}`);
  for (const worklet of ['callcodec.js', 'callworklet.js']) files.set(worklet, fs.readFileSync(path.join(RENDERER, worklet), 'utf8'));
  for (const style of LAZY_STYLES) files.set(style, fs.readFileSync(path.join(RENDERER, style), 'utf8'));
  // Sticker: Modell und fremde Bibliotheken (tools/vendor.js) – direkt aus node_modules, unabhängig von src/renderer/vendor.
  const large = [];
  if (fs.existsSync(path.join(RENDERER, MODELS))) {
    // Modelle samt Lizenzhinweisen (NOTICE.txt, LICENSE-Apache-2.0.txt).
    for (const name of fs.readdirSync(path.join(RENDERER, MODELS)).filter((n) => /\.(onnx|txt)$/.test(n))) {
      files.set(`${MODELS}/${name}`, fs.readFileSync(path.join(RENDERER, MODELS, name)));
      if (name.endsWith('.onnx')) large.push(`${MODELS}/${name}`);
    }
  }
  for (const [dest, src] of vendorFiles()) {
    files.set(dest, Buffer.isBuffer(src) ? src : fs.readFileSync(src));
    if (/\.wasm$/.test(dest)) large.push(dest);
  }
  // Nachgeladene Teile (renderer/lazy.js) und die QR-Code-Bibliothek (nur zum Koppeln).
  for (const [name, parts] of Object.entries(LAZY)) files.set(name, `/*! MeshUp im Browser ${ver} – nachgeladen */\n${await sections(parts)}\n`);
  files.set('qrcode.js', `/*! MeshUp im Browser ${ver} – QR-Code (nachgeladen) */\n${qr.outputFiles[0].text}`);
  files.set('index.html', fs.readFileSync(path.join(WEB, 'index.html'), 'utf8').replace(/%VERSION%/g, ver));
  files.set('manifest.webmanifest', fs.readFileSync(path.join(WEB, 'manifest.webmanifest'), 'utf8'));
  // Für den Update-Hinweis offener Seiten (src/web/update.js) – nicht im Gerüst des Service Workers, immer frisch.
  files.set('version.json', `${JSON.stringify({ version: ver })}\n`);
  for (const icon of fs.readdirSync(path.join(WEB, 'icons'))) files.set(icon, fs.readFileSync(path.join(WEB, 'icons', icon)));
  // Schrift (Roboto wie die App) samt Lizenz – app.css verweist auf fonts/…, wie style.css am Computer.
  for (const font of fs.readdirSync(path.join(RENDERER, 'fonts'))) files.set(`fonts/${font}`, fs.readFileSync(path.join(RENDERER, 'fonts', font)));
  if (/<script>|\son\w+=/i.test(files.get('index.html'))) throw new Error('index.html darf keine Inline-Skripte enthalten (CSP)');

  const hash = crypto.createHash('sha256');
  for (const [name, data] of [...files].sort(([a], [b]) => a.localeCompare(b))) hash.update(name).update(data);
  const cacheName = `meshup-web-${hash.digest('hex').slice(0, 12)}`;
  // Auch die nachgeladenen Teile – so geht offline alles, was die Seite schon kann.
  // Ohne die großen Dateien der Sticker (WASM, Modell) und die fremden Bibliotheken – nicht jeder braucht sie.
  const shell = ['index.html', 'app.js', 'app.css', 'callcodec.js', 'callworklet.js', ...Object.keys(LAZY), ...LAZY_STYLES, 'qrcode.js', 'manifest.webmanifest', ...[...files.keys()].filter((n) => /\.(png|svg|woff2)$/.test(n) && !n.startsWith('vendor/'))];
  files.set(
    'sw.js',
    fs
      .readFileSync(path.join(WEB, 'sw.js'), 'utf8')
      .replace('__MESHUP_CACHE__;', `${JSON.stringify(cacheName)};`)
      .replace('__MESHUP_SHELL__;', `${JSON.stringify(shell)};`)
      .replace(/^\/\* global .*\*\/\n/m, ''),
  );

  fs.mkdirSync(out, { recursive: true });
  for (const name of fs.readdirSync(out)) {
    if (name === 'README.md' || name === 'README.en.md') continue;
    fs.rmSync(path.join(out, name), { recursive: true, force: true });
  }
  for (const [name, data] of files) {
    fs.mkdirSync(path.dirname(path.join(out, name)), { recursive: true });
    fs.writeFileSync(path.join(out, name), data);
  }
  const size = (n) => `${Math.round(Buffer.byteLength(files.get(n)) / 1024)} KiB`;
  let packed = '';
  if (precompress) {
    const { precompressDir } = require(path.join(LANDING, 'tools', 'precompress.cjs'));
    precompressDir(out);
    // Die WASM-Datei (gut 14 MB, Brotli knapp 3 MB) kennt precompress.cjs nicht – hier daneben legen; server.js der Landingpage liefert sie.
    for (const name of large.filter((n) => /\.wasm$/.test(n))) precompressBinary(path.join(out, name));
    const br = (n) => (fs.existsSync(path.join(out, `${n}.br`)) ? ` (br ${Math.round(fs.statSync(path.join(out, `${n}.br`)).size / 1024)} KiB)` : '');
    packed = br('app.js');
  }
  const lazyKiB = Math.round([...Object.keys(LAZY), ...LAZY_STYLES].filter((n) => /^sticker/.test(n)).reduce((sum, n) => sum + Buffer.byteLength(files.get(n)), 0) / 1024);
  if (!quiet) {
    console.log(`MeshUp im Browser ${ver} → ${path.relative(process.cwd(), out) || '.'} (app.js ${size('app.js')}${packed}, app.css ${size('app.css')}, Cache ${cacheName}, Mesh-Node ${relay})`);
    console.log(`  Sticker nachgeladen: ${lazyKiB} KiB Oberfläche, ${large.map((n) => `${n} ${(files.get(n).length / 1048576).toFixed(1)} MB`).join(', ')}`);
  }
  return { out, version: ver, cacheName, files: [...files.keys()] };
}

if (require.main === module) {
  build({
    out: path.resolve(arg('out', path.join(LANDING, 'web'))),
    relay: arg('relay', 'wss://mesh-node1.3xd.eu/ws'),
    minify: process.argv.includes('--minify'),
    precompress: !process.argv.includes('--no-precompress'),
    keepComments: process.argv.includes('--keep-comments'),
  }).catch((e) => {
    console.error(e.message || e);
    process.exit(1);
  });
}

module.exports = { build, rendererScripts, appScripts, LAZY, LAZY_STYLES, DESKTOP_ONLY };
