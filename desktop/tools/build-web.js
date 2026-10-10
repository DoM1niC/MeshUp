'use strict';

/**
 * Baut MeshUp im Browser (https://meshup.3xd.eu/web/) – dieselbe Oberfläche wie am Computer, statt Preload
 * und Hauptprozess die Browser-Seite aus src/web (window.meshup):
 *
 *   npm run build:web                       → ../site/web
 *   node tools/build-web.js [--out <Ordner>] [--relay wss://mesh-node1.3xd.eu/ws] [--minify] [--no-precompress]
 *
 * Ausgabe (alles selbst gehostet, keine fremden Ressourcen, keine Inline-Skripte – passt zur strengen CSP aus
 * site/web/README.md):
 *   index.html, app.js (src/web gebündelt mit esbuild, dahinter src/renderer in der Reihenfolge aus dessen
 *   index.html – ohne die Teile, die erst bei Bedarf nachkommen: emojidata.js, callmedia.js, mapview.js und qrcode.js,
 *   siehe LAZY und renderer/lazy.js), app.css (style.css + web.css), callcodec.js und callworklet.js (AudioWorklet der Anrufe,
 *   eigene Dateien), sw.js (App-Gerüst, Cache-Name mit Prüfsumme), manifest.webmanifest, Symbole – dazu je Text-Datei
 *   eine .br- und .gz-Fassung (vorkomprimiert, nicht eingecheckt; site/deploy/install.sh legt sie sonst vor dem Hochladen an).
 * Lesbar, nicht verkleinert (der Code lässt sich prüfen); --minify verkleinert nur den gebündelten Teil.
 * site/web/README.md bleibt stehen, alles andere im Zielordner wird ersetzt.
 */
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const { execFileSync } = require('node:child_process');
const esbuild = require('esbuild');

const ROOT = path.join(__dirname, '..');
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
};
/** Nicht in app.js: die nachgeladenen Teile und callcodec.js (eigene Datei). */
const NOT_IN_APP = new Set(['callcodec.js', ...Object.values(LAZY).flat()]);

/** Skripte der Oberfläche, die in app.js stehen (ohne die nachgeladenen). */
function appScripts() {
  return rendererScripts().filter((f) => !NOT_IN_APP.has(f));
}

const section = (f) => `\n// ---- src/renderer/${f} ----\n${fs.readFileSync(path.join(RENDERER, f), 'utf8')}`;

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
 * out: Zielordner; precompress: .br/.gz neben die Text-Dateien legen (site/tools/precompress.cjs) – der Server liefert sie
 * dann, statt beim ersten Abruf nach jedem Neustart selbst zu komprimieren. Die Tests bauen ohne (schneller).
 */
async function build({ out, relay, minify = false, quiet = false, precompress = false }) {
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
  const renderer = appScripts().map(section).join('\n');
  const files = new Map();
  files.set(
    'app.js',
    `/*! MeshUp im Browser ${ver} – Quelltext: https://git.3dns.eu/dom1nic/meshup (desktop/src/web, desktop/src/shared, desktop/src/renderer) */\n` +
      `// ---- src/web (esbuild) ----\n${webJs}\n${renderer}\n`,
  );
  files.set('app.css', `${fs.readFileSync(path.join(RENDERER, 'style.css'), 'utf8')}\n\n${fs.readFileSync(path.join(WEB, 'web.css'), 'utf8')}`);
  for (const worklet of ['callcodec.js', 'callworklet.js']) files.set(worklet, fs.readFileSync(path.join(RENDERER, worklet), 'utf8'));
  // Nachgeladene Teile (renderer/lazy.js) und die QR-Code-Bibliothek (nur zum Koppeln).
  for (const [name, parts] of Object.entries(LAZY)) files.set(name, `/*! MeshUp im Browser ${ver} – nachgeladen */\n${parts.map(section).join('\n')}\n`);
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
  const shell = ['index.html', 'app.js', 'app.css', 'callcodec.js', 'callworklet.js', ...Object.keys(LAZY), 'qrcode.js', 'manifest.webmanifest', ...[...files.keys()].filter((n) => /\.(png|svg|woff2)$/.test(n))];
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
    if (name === 'README.md') continue;
    fs.rmSync(path.join(out, name), { recursive: true, force: true });
  }
  for (const [name, data] of files) {
    fs.mkdirSync(path.dirname(path.join(out, name)), { recursive: true });
    fs.writeFileSync(path.join(out, name), data);
  }
  const size = (n) => `${Math.round(Buffer.byteLength(files.get(n)) / 1024)} KiB`;
  let packed = '';
  if (precompress) {
    const { precompressDir } = require(path.join(ROOT, '..', 'site', 'tools', 'precompress.cjs'));
    precompressDir(out);
    const br = (n) => (fs.existsSync(path.join(out, `${n}.br`)) ? ` (br ${Math.round(fs.statSync(path.join(out, `${n}.br`)).size / 1024)} KiB)` : '');
    packed = br('app.js');
  }
  if (!quiet) console.log(`MeshUp im Browser ${ver} → ${path.relative(process.cwd(), out) || '.'} (app.js ${size('app.js')}${packed}, app.css ${size('app.css')}, Cache ${cacheName}, Mesh-Node ${relay})`);
  return { out, version: ver, cacheName, files: [...files.keys()] };
}

if (require.main === module) {
  build({
    out: path.resolve(arg('out', path.join(ROOT, '..', 'site', 'web'))),
    relay: arg('relay', 'wss://mesh-node1.3xd.eu/ws'),
    minify: process.argv.includes('--minify'),
    precompress: !process.argv.includes('--no-precompress'),
  }).catch((e) => {
    console.error(e.message || e);
    process.exit(1);
  });
}

module.exports = { build, rendererScripts, appScripts, LAZY };
