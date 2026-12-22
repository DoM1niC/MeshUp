'use strict';
// MeshUp – Landingpage: kleiner statischer Webserver ohne Abhängigkeiten (nur Node-Bordmittel).
//
//   node site/server.js                         # http://127.0.0.1:8095, Wurzel = Ordner dieser Datei
//   HOST=10.0.0.8 PORT=8095 node server.js      # so im Dienst (deploy/meshup-site.service)
//   SITE_ROOT=/pfad node server.js              # andere Wurzel
//   LOG_REQUESTS=0 node server.js               # keine Zeile je Aufruf
//   BRIDGE_PROVISION=/run/…/provision.sock      # Seite /bridge: Anbindung an eine MeshUp-Bridge (provision.js)
//
// TLS und HSTS übernimmt der vorgeschaltete Caddy auf dem Router. Der Server protokolliert je Aufruf
// nur Methode, Pfad (ohne Parameter), Status, Größe und Dauer – keine IP-Adresse, keinen User-Agent.

const http = require('node:http');
const fs = require('node:fs');
const fsp = require('node:fs/promises');
const path = require('node:path');
const zlib = require('node:zlib');
const crypto = require('node:crypto');
const { promisify } = require('node:util');
const { createAnalytics } = require('./analytics');
const { createBridgeApi } = require('./provision');

const brotli = promisify(zlib.brotliCompress);
const gzip = promisify(zlib.gzip);

const TYPES = {
  '.html': 'text/html; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.mjs': 'text/javascript; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.webmanifest': 'application/manifest+json; charset=utf-8',
  '.svg': 'image/svg+xml; charset=utf-8',
  '.xml': 'application/xml; charset=utf-8',
  '.txt': 'text/plain; charset=utf-8',
  '.webp': 'image/webp',
  '.avif': 'image/avif',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.gif': 'image/gif',
  '.ico': 'image/x-icon',
  '.woff2': 'font/woff2',
  // MeshUp im Browser, Sticker: ONNX Runtime Web (WebAssembly) und das Modell zum Freistellen.
  '.wasm': 'application/wasm',
  '.onnx': 'application/octet-stream',
};

/** Textartige Typen, die komprimiert ausgeliefert werden (im Speicher zwischengespeichert). */
const COMPRESSIBLE = new Set(['.html', '.css', '.js', '.mjs', '.json', '.webmanifest', '.svg', '.xml', '.txt', '.ico', '.wasm']);
/** Seiten und Verzeichnisse, die sich ohne neuen Namen ändern: immer nachfragen (ETag/Last-Modified). */
const REVALIDATE = new Set(['.html', '.webmanifest', '.xml', '.txt', '.json']);
/**
 * Bilder dürfen fremde Seiten einbetten (Cross-Origin-Resource-Policy: cross-origin): og:image und Favicon zeigen
 * Vorschauen (Messenger, SEO-Werkzeuge) im Browser an, mit same-origin blieben sie leer. Seiten, Skripte und Stile
 * bleiben same-origin.
 */
const EMBEDDABLE = new Set(['.png', '.jpg', '.jpeg', '.webp', '.avif', '.gif', '.ico', '.svg']);
/** Was oben in der Wurzel liegt, aber nicht ausgeliefert wird. */
const BLOCKED_TOP = new Set(['server.js', 'analytics.js', 'provision.js', 'deploy', 'test', 'tools', 'node_modules', 'package.json', 'package-lock.json', 'README.md', 'README.en.md']);

/** Dateien bis zu dieser Größe kommen aus dem Speicher (Binärdateien); größere werden gestreamt. */
const MAX_CACHE_FILE = 2 * 1024 * 1024;
/**
 * Komprimiert Ausgeliefertes bis zu dieser Größe (gemerkt wird die komprimierte Fassung): app.js von MeshUp im Browser
 * liegt nahe 2 MiB, die WASM-Datei von ONNX Runtime Web (Sticker, Freistellen) bei gut 14 MiB – mit Brotli knapp 3 MiB.
 */
const MAX_CACHE_TEXT = 16 * 1024 * 1024;
const MAX_CACHE_BYTES = 64 * 1024 * 1024;
/** Ab dieser Größe komprimiert der Server ohne vorkomprimierte Fassung schneller (Brotli 5 statt 11: Millisekunden statt Sekunden). */
const FAST_COMPRESS_FROM = 256 * 1024;
/** Prüfsummen für ETags nur bis zu dieser Größe; größere Dateien behalten Größe und Zeit. */
const MAX_HASH_FILE = 32 * 1024 * 1024;
const MAX_URL = 4096;

function csp(extra = {}) {
  const directives = {
    'default-src': "'none'",
    // Keine Inline-Skripte: Hell/Dunkel folgt allein prefers-color-scheme.
    'script-src': "'self'",
    'style-src': "'self'",
    'img-src': "'self'",
    'font-src': "'self'",
    'manifest-src': "'self'",
    'base-uri': "'none'",
    'form-action': "'none'",
    'frame-ancestors': "'none'",
    ...extra,
  };
  return [...Object.entries(directives).map(([k, v]) => `${k} ${v}`), 'upgrade-insecure-requests'].join('; ');
}

/** CSP der Landingpage: nichts von fremden Servern. */
const CSP = csp();

const SECURITY_HEADERS = {
  'Content-Security-Policy': CSP,
  'X-Content-Type-Options': 'nosniff',
  'Referrer-Policy': 'no-referrer',
  'X-Frame-Options': 'DENY',
  'Cross-Origin-Opener-Policy': 'same-origin',
  'Cross-Origin-Resource-Policy': 'same-origin',
  'Permissions-Policy': 'camera=(), microphone=(), geolocation=(), payment=(), usb=(), browsing-topics=()',
};

/**
 * Abweichende Header je Pfadpräfix (erste passende Regel gilt). headers ersetzen einzelne Sicherheits-
 * Header, cacheControl ersetzt die Standardregel (außer bei ?v=…, das bleibt unveränderlich).
 *
 * /web/ – Web-Version des Desktop-Clients (Dateien unter site/web/, baut ein eigener Schritt):
 * Verbindung zum Mesh-Node per WebSocket, Worker und Medien aus blob:-Adressen, Kamera, Mikrofon und
 * Bildschirm für Anrufe. Alles ohne neuen Namen nachfragen (no-cache), damit Updates sofort greifen.
 * script-src 'wasm-unsafe-eval': nur WebAssembly übersetzen – „Freistellen“ der Sticker rechnet mit ONNX Runtime Web
 * (selbst gehostet unter /web/vendor/, erst beim ersten Gebrauch geladen); eval und new Function bleiben verboten.
 */
const PATH_RULES = [
  /*
   * /bridge – nicht verlinkte Seite für eine Anbindung an eine MeshUp-Bridge (provision.js): spricht per fetch mit
   * /api/bridge/* (connect-src 'self'), nie zwischenspeichern, nie indexieren.
   */
  {
    paths: ['/bridge', '/bridge.html', '/en/bridge', '/en/bridge.html'],
    headers: {
      'Content-Security-Policy': csp({ 'connect-src': "'self'" }),
      'X-Robots-Tag': 'noindex, nofollow',
    },
    noStore: true,
  },
  {
    prefix: '/web/',
    headers: {
      'Content-Security-Policy': csp({
        'script-src': "'self' 'wasm-unsafe-eval'",
        'img-src': "'self' blob: data:",
        'connect-src': "'self' wss://mesh-node1.3xd.eu",
        'worker-src': "'self' blob:",
        'media-src': "'self' blob:",
      }),
      // Standort nur für den eigenen Punkt auf der Karte (map.js) – er bleibt im Browser.
      'Permissions-Policy': 'camera=(self), microphone=(self), display-capture=(self), geolocation=(self), payment=(), usb=(), browsing-topics=()',
    },
    cacheControl: 'no-cache',
  },
];

function ruleFor(decodedPath) {
  return PATH_RULES.find((r) => (r.prefix ? decodedPath.startsWith(r.prefix) : r.paths.includes(decodedPath))) || null;
}

/** Accept-Encoding auswerten: br vor gzip, q=0 schließt aus. */
function chooseEncoding(header) {
  if (!header) return 'identity';
  const q = new Map();
  for (const part of String(header).split(',')) {
    const [name, ...params] = part.trim().toLowerCase().split(';');
    if (!name) continue;
    let weight = 1;
    for (const p of params) {
      const m = /^\s*q=([0-9.]+)\s*$/.exec(p);
      if (m) weight = Number(m[1]);
    }
    q.set(name, weight);
  }
  const accepts = (enc) => (q.has(enc) ? q.get(enc) > 0 : q.has('*') && q.get('*') > 0);
  if (accepts('br')) return 'br';
  if (accepts('gzip')) return 'gzip';
  return 'identity';
}

/** Link eines geteilten Feed-Beitrags: /p/<Konto, 64 Hex>/<ID>. */
const FEED_POST_PATH = /^\/p\/[0-9a-f]{64}\/[A-Za-z0-9-]{1,64}$/;

/** Für Protokoll und Statistik: Ein Link auf einen Beitrag nennt Konto und Beitrag – das geht niemanden etwas an, also nur „/p/“. */
function publicPath(p) {
  return p.startsWith('/p/') ? '/p/' : p;
}

/** Pfad aus der Anfrage-URL in eine Datei unter root übersetzen; null = abweisen. */
function resolveRequestPath(root, rawPath) {
  let decoded;
  try {
    decoded = decodeURIComponent(rawPath);
  } catch {
    return { error: 400 };
  }
  if (!decoded.startsWith('/') || decoded.includes('\0') || decoded.includes('\\')) return { error: 400 };
  // „//server.js“: Der erste Abschnitt wäre leer, und BLOCKED_TOP griffe nicht.
  if (decoded.startsWith('//')) return { error: 404 };
  const segments = decoded.split('/');
  for (const seg of segments) {
    if (seg === '..') return { error: 404 };
    // Versteckte Dateien und Ordner (.git, .env …) nie ausliefern; .well-known bleibt erlaubt.
    if (seg.startsWith('.') && seg !== '.well-known') return { error: 404 };
  }
  if (BLOCKED_TOP.has(segments[1])) return { error: 404 };
  const abs = path.join(root, decoded);
  if (abs !== root && !abs.startsWith(root + path.sep)) return { error: 404 };
  return { abs, decoded, trailingSlash: decoded.endsWith('/') };
}

/** ETag ohne Inhalt (zu große Dateien): Größe und Zeit. */
function etagFor(stat) {
  return `W/"${stat.size.toString(16)}-${Math.floor(stat.mtimeMs).toString(16)}"`;
}

/** ETag aus dem Inhalt: Nach einem Deploy (neue Zeit, gleicher Inhalt) bleibt er gleich – Schriften und Symbole kommen mit 304. */
function contentEtag(hash) {
  return `W/"${hash}"`;
}

function isFresh(req, etag, stat) {
  const inm = req.headers['if-none-match'];
  if (inm) {
    const strip = (t) => t.trim().replace(/^W\//, '');
    return inm.split(',').some((t) => t.trim() === '*' || strip(t) === strip(etag));
  }
  const ims = req.headers['if-modified-since'];
  if (ims) {
    const since = Date.parse(ims);
    if (!Number.isNaN(since)) return Math.floor(stat.mtimeMs / 1000) <= Math.floor(since / 1000);
  }
  return false;
}

function cacheControl(ext, query, status, rule) {
  if (status === 404) return 'no-cache';
  if (rule && rule.noStore) return 'no-store';
  if (REVALIDATE.has(ext)) return 'no-cache';
  if (/(^|&)v=[^&]+/.test(query)) return 'public, max-age=31536000, immutable';
  if (rule && rule.cacheControl) return rule.cacheControl;
  return 'public, max-age=86400, stale-while-revalidate=604800';
}

/** Kurze Logzeile ohne Steuerzeichen, Pfad gekürzt. */
function safePath(p) {
  return p.replace(/[^\x21-\x7e]/g, '?').slice(0, 200);
}

/**
 * Erzeugt den HTTP-Server (noch nicht gestartet).
 * options.bridge: Optionen für provision.js (Tests: socketPath, now, timeoutMs …); ohne gilt BRIDGE_PROVISION.
 * @param {{root?: string, log?: boolean|function, bridge?: object, analytics?: false|object}} options
 */
function createServer(options = {}) {
  const root = fs.realpathSync(path.resolve(options.root || process.env.SITE_ROOT || __dirname));
  const log = options.log === false ? null : typeof options.log === 'function' ? options.log : (line) => console.log(line);
  // Serverseitige Reichweitenmessung (analytics.js): ohne ANALYTICS_TOKEN aus, im Browser ändert sich nichts.
  const analytics = options.analytics === false ? null : options.analytics || createAnalytics();
  // Seite /bridge: Anbindung an eine MeshUp-Bridge über provision.sock des Gateways; ohne BRIDGE_PROVISION aus (503).
  const bridge = createBridgeApi({
    onEvent: (req, e) => analytics?.event(req, { category: 'Bridge', page: '/bridge', ...e }),
    ...(options.bridge || {}),
    headers: SECURITY_HEADERS,
  });
  const cache = new Map(); // abs|enc → { size, mtimeMs, buf } (älteste zuerst)
  const pending = new Map(); // abs|enc → Promise
  const hashes = new Map(); // abs → { size, mtimeMs, hash }
  let cacheBytes = 0;

  function remember(key, entry) {
    const old = cache.get(key);
    if (old) {
      cacheBytes -= old.buf.length;
      cache.delete(key);
    }
    while (cache.size && cacheBytes + entry.buf.length > MAX_CACHE_BYTES) {
      const [oldestKey, oldest] = cache.entries().next().value;
      cacheBytes -= oldest.buf.length;
      cache.delete(oldestKey);
    }
    cache.set(key, entry);
    cacheBytes += entry.buf.length;
  }

  /**
   * Vorkomprimierte Fassung neben der Datei (tools/precompress.cjs, beim Bauen von /web/): app.js.br bzw. app.js.gz, nicht
   * älter als das Original. null, wenn es keine gibt.
   */
  async function precompressed(abs, stat, enc) {
    const ext = enc === 'br' ? '.br' : enc === 'gzip' ? '.gz' : null;
    if (!ext) return null;
    try {
      const st = await fsp.stat(abs + ext);
      return st.isFile() && st.size > 0 && st.mtimeMs >= stat.mtimeMs ? abs + ext : null;
    } catch {
      return null;
    }
  }

  async function body(abs, stat, enc) {
    const key = `${abs}|${enc}`;
    const hit = cache.get(key);
    if (hit && hit.size === stat.size && hit.mtimeMs === stat.mtimeMs) return hit.buf;
    if (pending.has(key)) return pending.get(key);
    const job = (async () => {
      const ready = await precompressed(abs, stat, enc);
      let buf;
      if (ready) {
        buf = await fsp.readFile(ready);
      } else {
        const raw = await fsp.readFile(abs);
        buf = raw;
        // Ohne vorkomprimierte Fassung: große Dateien schnell (sonst hinge der erste Abruf nach dem Neustart Sekunden).
        const fast = raw.length >= FAST_COMPRESS_FROM;
        if (enc === 'br') {
          buf = await brotli(raw, {
            params: { [zlib.constants.BROTLI_PARAM_QUALITY]: fast ? 5 : 11, [zlib.constants.BROTLI_PARAM_SIZE_HINT]: raw.length },
          });
        } else if (enc === 'gzip') {
          buf = await gzip(raw, { level: fast ? 6 : 9 });
        }
      }
      if (stat.size <= (enc === 'identity' ? MAX_CACHE_FILE : MAX_CACHE_TEXT)) remember(key, { size: stat.size, mtimeMs: stat.mtimeMs, buf });
      return buf;
    })();
    pending.set(key, job);
    try {
      return await job;
    } finally {
      pending.delete(key);
    }
  }

  /** Datei suchen: Verzeichnis → index.html, ohne Endung → .html. */
  async function locate(resolved) {
    const tryStat = async (p) => {
      try {
        const st = await fsp.stat(p);
        // Symlinks dürfen nicht aus der Wurzel herausführen.
        const real = await fsp.realpath(p);
        if (real !== root && !real.startsWith(root + path.sep)) return null;
        return { path: real, stat: st };
      } catch {
        return null;
      }
    };
    let found = await tryStat(resolved.abs);
    if (found && found.stat.isDirectory()) {
      if (!resolved.trailingSlash) return { redirect: true };
      found = await tryStat(path.join(found.path, 'index.html'));
    } else if (!found && !path.extname(resolved.abs)) {
      found = await tryStat(`${resolved.abs}.html`);
    }
    if (!found || !found.stat.isFile()) return null;
    return found;
  }

  /** ETag aus dem Inhalt (SHA-256, gemerkt je Größe und Zeit); sehr große Dateien aus Größe und Zeit. */
  async function etagOf(file) {
    const { path: abs, stat } = file;
    if (stat.size > MAX_HASH_FILE) return etagFor(stat);
    const known = hashes.get(abs);
    if (known && known.size === stat.size && known.mtimeMs === stat.mtimeMs) return contentEtag(known.hash);
    try {
      const hash = crypto.createHash('sha256').update(await fsp.readFile(abs)).digest('base64url').slice(0, 22);
      hashes.set(abs, { size: stat.size, mtimeMs: stat.mtimeMs, hash });
      if (hashes.size > 4096) hashes.delete(hashes.keys().next().value);
      return contentEtag(hash);
    } catch {
      return etagFor(stat);
    }
  }

  async function send(req, res, file, status, query, ctx) {
    ctx.file = file;
    const ext = path.extname(file.path).toLowerCase();
    const type = TYPES[ext] || 'application/octet-stream';
    const etag = await etagOf(file);
    const rule = status === 200 ? ruleFor(ctx.decodedPath || '') : null;
    const headers = {
      ...SECURITY_HEADERS,
      ...(rule ? rule.headers : {}),
      ...(EMBEDDABLE.has(ext) ? { 'Cross-Origin-Resource-Policy': 'cross-origin' } : {}),
      'Content-Type': type,
      'Cache-Control': cacheControl(ext, query, status, rule),
      'Last-Modified': new Date(Math.floor(file.stat.mtimeMs / 1000) * 1000).toUTCString(),
    };
    if (status === 200) headers.ETag = etag;
    const compressible = COMPRESSIBLE.has(ext) && file.stat.size >= 256;
    if (compressible) headers.Vary = 'Accept-Encoding';

    if (status === 200 && isFresh(req, etag, file.stat)) {
      delete headers['Content-Type'];
      res.writeHead(304, headers);
      res.end();
      ctx.status = 304;
      return;
    }

    if ((compressible && file.stat.size <= MAX_CACHE_TEXT) || file.stat.size <= MAX_CACHE_FILE) {
      const enc = compressible ? chooseEncoding(req.headers['accept-encoding']) : 'identity';
      const buf = await body(file.path, file.stat, enc);
      if (enc !== 'identity') headers['Content-Encoding'] = enc;
      headers['Content-Length'] = buf.length;
      res.writeHead(status, headers);
      res.end(req.method === 'HEAD' ? undefined : buf);
      ctx.status = status;
      ctx.bytes = req.method === 'HEAD' ? 0 : buf.length;
      return;
    }

    headers['Content-Length'] = file.stat.size;
    res.writeHead(status, headers);
    ctx.status = status;
    if (req.method === 'HEAD') {
      res.end();
      return;
    }
    ctx.bytes = file.stat.size;
    await new Promise((resolve) => {
      const stream = fs.createReadStream(file.path);
      stream.on('error', () => {
        res.destroy();
        resolve();
      });
      res.on('close', resolve);
      stream.pipe(res);
    });
  }

  async function notFound(req, res, ctx, status = 404) {
    const page = status === 404 ? await locate({ abs: path.join(root, '404.html'), trailingSlash: false }) : null;
    if (page) {
      await send(req, res, page, 404, '', ctx);
      return;
    }
    const text = status === 400 ? 'Ungültige Anfrage\n' : 'Nicht gefunden\n';
    res.writeHead(status, { ...SECURITY_HEADERS, 'Content-Type': 'text/plain; charset=utf-8', 'Content-Length': Buffer.byteLength(text), 'Cache-Control': 'no-cache' });
    res.end(req.method === 'HEAD' ? undefined : text);
    ctx.status = status;
  }

  async function handle(req, res, ctx) {
    const url = req.url || '/';
    if (url.length > MAX_URL) {
      res.writeHead(414, { ...SECURITY_HEADERS, 'Content-Type': 'text/plain; charset=utf-8' });
      res.end();
      ctx.status = 414;
      return;
    }
    const q = url.indexOf('?');
    const rawPath = q >= 0 ? url.slice(0, q) : url;
    const query = q >= 0 ? url.slice(q + 1) : '';
    ctx.path = rawPath;
    // API der Seite /bridge (eigene Methoden und Header, provision.js) – vor dem 405 für alles außer GET/HEAD.
    if (rawPath === '/api' || rawPath.startsWith('/api/')) {
      await bridge.handle(req, res, ctx, rawPath);
      return;
    }
    if (req.method !== 'GET' && req.method !== 'HEAD') {
      res.writeHead(405, { ...SECURITY_HEADERS, Allow: 'GET, HEAD', 'Content-Type': 'text/plain; charset=utf-8', 'Cache-Control': 'no-cache' });
      res.end('Methode nicht erlaubt\n');
      ctx.status = 405;
      return;
    }

    // Geteilter Feed-Beitrag (App: data.Feeds.shareUrl, /p/<Konto>/<ID>): Die App öffnet solche Links selbst; wer ohne sie
    // hier landet, bekommt die Erklärseite – der Beitrag selbst liegt nie auf dem Server.
    if (FEED_POST_PATH.test(rawPath)) {
      const page = await locate({ abs: path.join(root, 'post.html'), trailingSlash: false });
      if (page && !page.redirect) {
        ctx.decodedPath = '/post.html';
        await send(req, res, page, 200, query, ctx);
        return;
      }
    }

    const resolved = resolveRequestPath(root, rawPath);
    ctx.decodedPath = resolved.decoded;
    if (resolved.error) {
      await notFound(req, res, ctx, resolved.error);
      return;
    }
    const file = await locate(resolved);
    if (file && file.redirect) {
      const location = `${rawPath}/${query ? `?${query}` : ''}`;
      res.writeHead(301, { ...SECURITY_HEADERS, Location: location, 'Cache-Control': 'public, max-age=3600', 'Content-Length': 0 });
      res.end();
      ctx.status = 301;
      return;
    }
    if (!file) {
      await notFound(req, res, ctx);
      return;
    }
    await send(req, res, file, 200, query, ctx);
  }

  const server = http.createServer((req, res) => {
    const started = process.hrtime.bigint();
    const ctx = { status: 0, bytes: 0, path: '' };
    res.on('finish', () => {
      if (analytics) analytics.track(req, ctx);
      if (!log) return;
      const ms = Number(process.hrtime.bigint() - started) / 1e6;
      log(`${req.method} ${safePath(publicPath(ctx.path || '?'))} ${ctx.status || res.statusCode} ${ctx.bytes} ${ms.toFixed(1)}ms`);
    });
    handle(req, res, ctx).catch((err) => {
      console.error('Fehler:', err && err.message ? err.message : err);
      if (!res.headersSent) {
        res.writeHead(500, { ...SECURITY_HEADERS, 'Content-Type': 'text/plain; charset=utf-8', 'Cache-Control': 'no-cache' });
        res.end('Serverfehler\n');
      } else {
        res.destroy();
      }
    });
  });
  server.requestTimeout = 15_000;
  server.headersTimeout = 10_000;
  server.keepAliveTimeout = 5_000;
  server.maxHeadersCount = 64;
  server.root = root;
  server.analytics = analytics;
  server.bridge = bridge;
  return server;
}

module.exports = { createServer, chooseEncoding, resolveRequestPath, CSP, PATH_RULES };

if (require.main === module) {
  const host = process.env.HOST || '127.0.0.1';
  const port = Number(process.env.PORT || 8095);
  const logRequests = process.env.LOG_REQUESTS !== '0';
  const server = createServer({ log: logRequests ? undefined : false });
  server.listen(port, host, () => {
    console.log(`MeshUp-Seite läuft auf http://${host.includes(':') ? `[${host}]` : host}:${port} (Wurzel ${server.root})`);
    console.log(server.analytics?.enabled ? '3DNS Analytics: serverseitige Statistik an' : '3DNS Analytics: aus (ANALYTICS_TOKEN fehlt)');
    console.log(server.bridge.enabled ? `Bridge-Anbindung (/bridge): an, Gateway über ${server.bridge.socketPath}` : 'Bridge-Anbindung (/bridge): aus (BRIDGE_PROVISION fehlt)');
  });
  const stop = (signal) => {
    console.log(`${signal} – beende`);
    server.close(() => process.exit(0));
    setTimeout(() => process.exit(0), 3000).unref();
  };
  process.on('SIGTERM', () => stop('SIGTERM'));
  process.on('SIGINT', () => stop('SIGINT'));
}
