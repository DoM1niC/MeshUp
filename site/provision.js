'use strict';

/**
 * MeshUp – Landingpage: Anbindung an die MeshUp-Bridges holen (nicht verlinkte Seite /bridge, Vertrag „Mandanten“ §3 in
 * der Fassung v2: eine Anbindung = ein MeshUp-Konto über ALLE Netze; bei welchen es sich anmeldet, wählt man in MeshUp).
 *
 *   GET  /api/bridge/capacity        → {ok, open, free, max, networks: [{network, name, free, max}]}
 *   POST /api/bridge/reserve  {consent: true} → {ok, link, expiresAt, expiresIn, name}   (ein Feld „bridge“ wird ignoriert)
 *   Fehler immer als {ok: false, error: <code>} mit passendem Status.
 *
 * Der Seiten-Server fragt das Gateway über dessen provision.sock (Unix-Socket, Vertrag v2 Gateway-Punkt 9): eine
 * JSON-Zeile hin, eine zurück, dann ist die Verbindung zu. Mehr kann der Socket nicht – keine IDs, Konten oder Token
 * kommen hier an.
 *   {"cmd":"capacity"} → {"ok":true,"open":true,"free":12,"max":15,"networks":[{"network":"whatsapp","name":"WhatsApp","free":5,"max":5}]}
 *                        (free/max: Plätze für Konten; je Netz: wie viele Konten sich dort noch anmelden können)
 *   {"cmd":"reserve"}  → {"ok":true,"link":"meshup://bridge?…","expiresAt":<ms>,"name":"MeshUp-Bridge"}
 *                        bzw. {"ok":false,"error":"full"|"closed"|"busy"|"unknown"|"rate"} (unknown: keine Bridge mit tenant.v1)
 *
 * Umgebung: BRIDGE_PROVISION=<Pfad zum Socket> (leer/fehlt = aus → 503, die Seite sagt „zurzeit keine Plätze“),
 * TRUST_PROXY (wie analytics.js: nur von diesen Adressen gilt X-Real-IP bzw. X-Forwarded-For).
 *
 * Schutz: nur von der eigenen Seite (Sec-Fetch-Site bzw. Origin), JSON höchstens 1 KiB, Einwilligung Pflicht, je
 * Anschluss (IPv4-Adresse bzw. IPv6-/64) höchstens 2 Anbindungen je Stunde und 4 je Tag, dazu 10 Versuche je Stunde,
 * insgesamt 30 je Stunde. Die Adresse wird dafür nur als HMAC mit einem Tagessalz gemerkt, das allein im Arbeitsspeicher
 * liegt und mit dem Tageswechsel (UTC) samt allen Zählern verschwindet. Nichts davon landet im Protokoll.
 */
const net = require('node:net');
const crypto = require('node:crypto');
const { clientIp, normalizeIp } = require('./analytics');

const TIMEOUT_MS = 10_000;
const MAX_BODY = 1024;
const MAX_REPLY = 16 * 1024;
const HOUR_MS = 3600_000;
const DAY_MS = 24 * HOUR_MS;
/** Erfolgreiche Anbindungen je Anschluss und Stunde bzw. Tag, Versuche je Anschluss und Stunde, alle je Stunde. */
const LIMITS = { perIpHour: 2, perIpDay: 4, triesPerIpHour: 10, globalHour: 30 };
/** So viele Anschlüsse merkt sich der Server je Tag höchstens (danach „busy“, bis das Salz wechselt). */
const MAX_KEYS = 20_000;
/** Freie Plätze so lange zwischenspeichern – die Seite fragt bei jedem Aufruf. */
const CAPACITY_CACHE_MS = 5000;
/** Kennung eines Netzes (z. B. whatsapp, signal), wie die Bridge sie im hello nennt. */
const NETWORK_ID = /^[a-z0-9][a-z0-9_.-]{0,31}$/;
/** So viele Netze reicht die Seite höchstens weiter. */
const MAX_NETWORKS = 32;
const LINK = /^meshup:\/\/bridge\?[\x21-\x7e]{1,2000}$/;

/** Antworten der API: nie zwischenspeichern, nie indexieren. */
const API_HEADERS = {
  'Content-Type': 'application/json; charset=utf-8',
  'Cache-Control': 'no-store',
  'X-Robots-Tag': 'noindex, nofollow',
};

/** HTTP-Status je Fehlercode (Gateway und eigene). */
const STATUS = {
  full: 409,
  closed: 503,
  busy: 503,
  unknown: 404,
  rate: 429,
  limit: 429,
  off: 503,
  unavailable: 503,
  timeout: 504,
  error: 502,
};

const header = (req, name) => {
  const v = req.headers[name];
  return typeof v === 'string' ? v : '';
};

/**
 * Schlüssel des Anschlusses: IPv4 wie sie ist, IPv6 nur die ersten 64 Bit (ein Anschluss bekommt meist ein ganzes /64).
 * Unbekanntes bleibt als Text – Hauptsache, gleiche Absender ergeben gleiche Schlüssel.
 */
function ipPrefix(ip) {
  let s = normalizeIp(ip);
  if (!s.includes(':')) return s;
  s = s.replace(/%.*$/, '');
  // Eingebettetes IPv4 am Ende (::1.2.3.4) zählt hinter den ersten 64 Bit nicht.
  s = s.replace(/:\d+\.\d+\.\d+\.\d+$/, ':0:0');
  const [head, tail] = s.includes('::') ? s.split('::') : [s, null];
  const left = head ? head.split(':') : [];
  const right = tail ? tail.split(':') : [];
  const groups = tail === null ? left : [...left, ...Array(Math.max(0, 8 - left.length - right.length)).fill('0'), ...right];
  return `${groups
    .slice(0, 4)
    .map((g) => (parseInt(g, 16) || 0).toString(16))
    .join(':')}::/64`;
}

/**
 * Eine Anfrage an provision.sock: JSON-Zeile hin, eine Zeile zurück. Wirft bei Verbindungsfehlern (code wie bei net,
 * z. B. ENOENT oder ECONNREFUSED), Zeitüberschreitung (code ETIMEDOUT) und unlesbarer Antwort.
 */
function provisionCall(socketPath, request, timeoutMs = TIMEOUT_MS) {
  return new Promise((resolve, reject) => {
    let buf = '';
    let done = false;
    const sock = net.createConnection(socketPath);
    const finish = (err, value) => {
      if (done) return;
      done = true;
      clearTimeout(timer);
      sock.destroy();
      if (err) reject(err);
      else resolve(value);
    };
    const parse = (line) => {
      try {
        const value = JSON.parse(line);
        if (!value || typeof value !== 'object' || Array.isArray(value)) throw new Error('keine JSON-Objekt-Antwort');
        finish(null, value);
      } catch (e) {
        finish(Object.assign(new Error(`unlesbare Antwort (${e.message})`), { code: 'EBADREPLY' }));
      }
    };
    const timer = setTimeout(() => finish(Object.assign(new Error('Zeitlimit'), { code: 'ETIMEDOUT' })), timeoutMs);
    sock.setEncoding('utf8');
    sock.on('connect', () => sock.write(`${JSON.stringify(request)}\n`));
    sock.on('data', (chunk) => {
      buf += chunk;
      const nl = buf.indexOf('\n');
      if (nl >= 0) parse(buf.slice(0, nl));
      else if (buf.length > MAX_REPLY) finish(Object.assign(new Error('Antwort zu groß'), { code: 'EBADREPLY' }));
    });
    sock.on('end', () => {
      if (buf.trim()) parse(buf);
      else finish(Object.assign(new Error('Verbindung ohne Antwort beendet'), { code: 'EBADREPLY' }));
    });
    sock.on('error', (err) => finish(err));
  });
}

/** Ganze Zahl ≥ 0 oder 0. */
function count(v) {
  return Number.isSafeInteger(v) && v >= 0 ? v : 0;
}

function text(v, max) {
  return typeof v === 'string' ? v.replace(/[\u0000-\u001f\u007f]/g, '').trim().slice(0, max) : '';
}

/** Freie und alle Plätze; frei höchstens so viele wie insgesamt (ohne bekannte Obergrenze wie gemeldet). */
function slots(free, max) {
  const m = count(max);
  return { free: m ? Math.min(count(free), m) : count(free), max: m };
}

/**
 * Nur die bekannten Felder weiterreichen; null = Antwort passt nicht zum Vertrag. Netze mit derselben Kennung (etwa zwei
 * Bridges für WhatsApp) werden zu einem zusammengefasst, ihre Plätze addiert.
 */
function cleanCapacity(r) {
  if (!r || r.ok !== true || !Array.isArray(r.networks)) return null;
  const byId = new Map();
  for (const n of r.networks.slice(0, 4 * MAX_NETWORKS)) {
    const network = n && typeof n.network === 'string' ? n.network.trim().toLowerCase() : '';
    if (!NETWORK_ID.test(network)) continue;
    const s = slots(n.free, n.max);
    const seen = byId.get(network);
    if (seen) {
      seen.free += s.free;
      seen.max += s.max;
    } else if (byId.size < MAX_NETWORKS) {
      byId.set(network, { network, name: text(n.name, 64) || network, ...s });
    }
  }
  return { ok: true, open: r.open !== false, ...slots(r.free, r.max), networks: [...byId.values()] };
}

function cleanReserve(r, now) {
  if (!r || r.ok !== true || typeof r.link !== 'string' || !LINK.test(r.link) || /["'<>\\`]/.test(r.link)) return null;
  const expiresAt = Number.isFinite(r.expiresAt) ? Math.floor(r.expiresAt) : 0;
  if (!expiresAt) return null;
  return {
    ok: true,
    link: r.link,
    expiresAt,
    // Restzeit für den Countdown im Browser (dessen Uhr kann falsch gehen).
    expiresIn: Math.max(0, Math.min(DAY_MS, expiresAt - now)),
    name: text(r.name, 64),
  };
}

/**
 * Zähler je Anschluss (HMAC mit Tagessalz, nur im Arbeitsspeicher) und insgesamt. Mit dem Tageswechsel (UTC) kommt
 * ein neues Salz, alle Zähler je Anschluss beginnen von vorn.
 */
function createLimiter(now, limits) {
  let day = -1;
  let salt = null;
  const entries = new Map(); // HMAC → {ok: [ms], tries: [ms]}
  const global = []; // ms erfolgreicher (bzw. laufender) Anbindungen

  function rotate() {
    const d = Math.floor(now() / DAY_MS);
    if (d === day) return;
    day = d;
    salt = crypto.randomBytes(32);
    entries.clear();
  }

  function prune(list, ms) {
    const from = now() - ms;
    while (list.length && list[0] <= from) list.shift();
  }

  return {
    /** Prüft und vermerkt einen Versuch. Ergebnis: {error, retryAfter} oder {release(ok)}. */
    take(ip) {
      rotate();
      const key = crypto.createHmac('sha256', salt).update(ipPrefix(ip)).digest('base64url').slice(0, 22);
      let e = entries.get(key);
      if (!e) {
        if (entries.size >= MAX_KEYS) return { error: 'busy', retryAfter: 600 };
        e = { ok: [], tries: [] };
        entries.set(key, e);
      }
      const t = now();
      prune(e.tries, HOUR_MS);
      prune(global, HOUR_MS);
      const lastHour = e.ok.filter((ms) => ms > t - HOUR_MS);
      const secs = (ms) => Math.max(1, Math.ceil(ms / 1000));
      if (e.ok.length >= limits.perIpDay) return { error: 'limit', retryAfter: secs((day + 1) * DAY_MS - t) };
      if (lastHour.length >= limits.perIpHour) return { error: 'limit', retryAfter: secs(lastHour[0] + HOUR_MS - t) };
      if (e.tries.length >= limits.triesPerIpHour) return { error: 'limit', retryAfter: secs(e.tries[0] + HOUR_MS - t) };
      if (global.length >= limits.globalHour) return { error: 'rate', retryAfter: secs(global[0] + HOUR_MS - t) };
      // Vorab vermerken (zwei gleichzeitige Anfragen dürfen die Grenze nicht gemeinsam überspringen), ohne Erfolg zurück.
      e.tries.push(t);
      e.ok.push(t);
      global.push(t);
      return {
        release(ok) {
          if (ok) return;
          const drop = (list) => {
            const i = list.lastIndexOf(t);
            if (i >= 0) list.splice(i, 1);
          };
          drop(e.ok);
          drop(global);
        },
      };
    },
    get size() {
      return entries.size;
    },
  };
}

/**
 * Kam die Anfrage von der eigenen Seite? Browser schicken Sec-Fetch-Site; ältere nur Origin (bei POST immer).
 * strict (POST): ohne einen der beiden Header abgelehnt. Sonst (GET) auch direkt aufgerufen erlaubt.
 * hosts: Namen, unter denen die Seite erreichbar ist (Host, vom Router zusätzlich X-Forwarded-Host).
 */
function sameOrigin(req, strict, hosts = [header(req, 'host')]) {
  const site = header(req, 'sec-fetch-site').toLowerCase();
  if (site && site !== 'same-origin' && !(site === 'none' && !strict)) return false;
  const origin = header(req, 'origin');
  if (origin) {
    let u;
    try {
      u = new URL(origin);
    } catch {
      return false;
    }
    const own = hosts.map((h) => String(h || '').trim().toLowerCase()).filter(Boolean);
    return (u.protocol === 'https:' || u.protocol === 'http:') && own.includes(u.host.toLowerCase());
  }
  return strict ? site === 'same-origin' : true;
}

/** Rumpf lesen, höchstens limit Bytes; sonst Fehler mit status 413. */
function readBody(req, limit) {
  return new Promise((resolve, reject) => {
    const declared = Number(header(req, 'content-length'));
    if (Number.isFinite(declared) && declared > limit) {
      reject(Object.assign(new Error('zu groß'), { status: 413 }));
      return;
    }
    const chunks = [];
    let size = 0;
    let failed = false;
    req.on('data', (c) => {
      if (failed) return;
      size += c.length;
      if (size > limit) {
        failed = true;
        reject(Object.assign(new Error('zu groß'), { status: 413 }));
        return;
      }
      chunks.push(c);
    });
    let ended = false;
    req.on('end', () => {
      ended = true;
      if (!failed) resolve(Buffer.concat(chunks));
    });
    req.on('error', (err) => {
      if (!failed) reject(err);
    });
    // Abgebrochen, bevor der Rumpf ganz da war (sonst wartete das Versprechen ewig).
    req.on('close', () => {
      if (!ended && !failed) reject(new Error('Anfrage abgebrochen'));
    });
  });
}

/**
 * Die API der Seite /bridge. options: env (process.env), socketPath (statt BRIDGE_PROVISION), trustProxy (Liste bzw.
 * Text wie TRUST_PROXY), headers (Sicherheits-Header des Servers), log (Warnungen), now (Uhr, Tests), timeoutMs,
 * limits (Teile von LIMITS), call (statt provisionCall, Tests).
 */
function createBridgeApi(options = {}) {
  const env = options.env || process.env;
  const socketPath = String(options.socketPath ?? env.BRIDGE_PROVISION ?? '').trim();
  const enabled = !!socketPath && socketPath !== 'off';
  const trustRaw = options.trustProxy ?? env.TRUST_PROXY ?? '';
  const trustProxy = (Array.isArray(trustRaw) ? trustRaw : String(trustRaw).split(','))
    .map((s) => normalizeIp(s))
    .filter(Boolean);
  const baseHeaders = options.headers || {};
  const log = options.log || ((line) => console.warn(line));
  const now = options.now || Date.now;
  const timeoutMs = options.timeoutMs || TIMEOUT_MS;
  const limits = { ...LIMITS, ...(options.limits || {}) };
  const call = options.call || ((request) => provisionCall(socketPath, request, timeoutMs));
  // Statistik (analytics.js event): (req, {action}) – „Anbindung geholt“ bzw. „Keine Plätze frei“, ohne Netz (eine
  // Anbindung gilt für alle Netze).
  const onEvent = options.onEvent || (() => {});
  const limiter = createLimiter(now, limits);
  const lastWarn = new Map();
  let capacityCache = null; // {at, status, body}
  let capacityPending = null;

  /** Warnung höchstens einmal je Minute und Art – nie mit Adressen von Besuchern. */
  function warn(kind, line) {
    const t = now();
    if (t - (lastWarn.get(kind) || -Infinity) < 60_000) return;
    lastWarn.set(kind, t);
    log(`Bridge-Anbindung: ${line}`);
  }

  function send(req, res, ctx, status, body, extra = {}) {
    const buf = Buffer.from(JSON.stringify(body));
    res.writeHead(status, { ...baseHeaders, ...API_HEADERS, 'Content-Length': buf.length, ...extra });
    res.end(req.method === 'HEAD' ? undefined : buf);
    ctx.status = status;
    ctx.bytes = req.method === 'HEAD' ? 0 : buf.length;
  }

  function fail(req, res, ctx, error, extra) {
    send(req, res, ctx, STATUS[error] || 400, { ok: false, error }, extra);
  }

  /** Gateway-Fehler (Verbindung, Zeitlimit, Antwort) → eigener Fehlercode, protokolliert ohne Besucherdaten. */
  function gatewayError(err) {
    const code = (err && err.code) || 'Fehler';
    if (code === 'ETIMEDOUT') {
      warn('timeout', `Gateway antwortet nicht binnen ${Math.round(timeoutMs / 1000)} s`);
      return 'timeout';
    }
    if (code === 'EBADREPLY') {
      warn('reply', `unerwartete Antwort vom Gateway (${err.message})`);
      return 'error';
    }
    warn('connect', `Gateway nicht erreichbar (${code})`);
    return 'unavailable';
  }

  /** Eigene Namen der Seite: Host, und schreibt der vertraute Proxy ihn um, dessen X-Forwarded-Host. */
  function ownHosts(req) {
    const hosts = [header(req, 'host')];
    if (trustProxy.includes(normalizeIp(req.socket && req.socket.remoteAddress))) hosts.push(header(req, 'x-forwarded-host').split(',')[0]);
    return hosts;
  }

  /** Besucher-IP für die Zähler: hinter dem vertrauten Proxy dessen X-Real-IP, sonst die Gegenstelle. */
  function visitorIp(req) {
    const ip = clientIp(req, trustProxy);
    if (ip) return ip;
    warn('proxy', 'X-Real-IP/X-Forwarded-For von nicht vertrauter Adresse – TRUST_PROXY prüfen; es zählt die Gegenstelle');
    return normalizeIp(req.socket && req.socket.remoteAddress) || 'unbekannt';
  }

  async function capacity() {
    const t = now();
    if (capacityCache && t - capacityCache.at < CAPACITY_CACHE_MS) return capacityCache;
    if (capacityPending) return capacityPending;
    capacityPending = (async () => {
      let result;
      try {
        const clean = cleanCapacity(await call({ cmd: 'capacity' }));
        if (clean) result = { status: 200, body: clean };
        else {
          warn('reply', 'unerwartete Antwort auf capacity');
          result = { status: STATUS.error, body: { ok: false, error: 'error' } };
        }
      } catch (err) {
        const error = gatewayError(err);
        result = { status: STATUS[error], body: { ok: false, error } };
      }
      capacityCache = { at: now(), ...result };
      return capacityCache;
    })();
    try {
      return await capacityPending;
    } finally {
      capacityPending = null;
    }
  }

  async function reserve(req, res, ctx) {
    if (!/^application\/json\s*(;|$)/i.test(header(req, 'content-type'))) {
      send(req, res, ctx, 415, { ok: false, error: 'type' });
      return;
    }
    let raw;
    try {
      raw = await readBody(req, MAX_BODY);
    } catch (err) {
      if (err.status === 413) {
        send(req, res, ctx, 413, { ok: false, error: 'size' }, { Connection: 'close' });
        return;
      }
      throw err;
    }
    let body;
    try {
      body = JSON.parse(raw.toString('utf8'));
    } catch {
      send(req, res, ctx, 400, { ok: false, error: 'json' });
      return;
    }
    if (!body || typeof body !== 'object' || Array.isArray(body)) {
      send(req, res, ctx, 400, { ok: false, error: 'json' });
      return;
    }
    if (body.consent !== true) {
      send(req, res, ctx, 400, { ok: false, error: 'consent' });
      return;
    }
    // Ein Feld „bridge“ (Seite v1, noch offene alte Tabs) wird ignoriert: die Anbindung gilt für alle Netze.
    const slot = limiter.take(visitorIp(req));
    if (slot.error) {
      fail(req, res, ctx, slot.error, { 'Retry-After': String(slot.retryAfter) });
      return;
    }
    let ok = false;
    try {
      let reply;
      try {
        reply = await call({ cmd: 'reserve' });
      } catch (err) {
        fail(req, res, ctx, gatewayError(err));
        return;
      }
      if (reply && reply.ok === false) {
        const error = typeof reply.error === 'string' && STATUS[reply.error] && !['off', 'limit', 'unavailable', 'timeout'].includes(reply.error) ? reply.error : 'error';
        if (error === 'error') warn('reply', `unbekannter Fehler vom Gateway (${text(String(reply.error), 40)})`);
        // Voll bzw. unbekannt: die Liste der freien Plätze ist veraltet.
        if (error === 'full') onEvent(req, { action: 'Keine Plätze frei' });
        capacityCache = null;
        fail(req, res, ctx, error, error === 'rate' ? { 'Retry-After': '600' } : undefined);
        return;
      }
      const clean = cleanReserve(reply, now());
      if (!clean) {
        warn('reply', 'unerwartete Antwort auf reserve');
        fail(req, res, ctx, 'error');
        return;
      }
      ok = true;
      onEvent(req, { action: 'Anbindung geholt' });
      capacityCache = null;
      send(req, res, ctx, 200, clean);
    } finally {
      slot.release(ok);
    }
  }

  /** Bearbeitet alles unter /api/. rawPath ohne Abfrage. */
  async function handle(req, res, ctx, rawPath) {
    ctx.path = rawPath;
    const route = rawPath === '/api/bridge/capacity' ? 'capacity' : rawPath === '/api/bridge/reserve' ? 'reserve' : null;
    if (!route) {
      send(req, res, ctx, 404, { ok: false, error: 'notfound' });
      return;
    }
    const allowed = route === 'capacity' ? ['GET', 'HEAD'] : ['POST'];
    if (!allowed.includes(req.method)) {
      send(req, res, ctx, 405, { ok: false, error: 'method' }, { Allow: allowed.join(', ') });
      return;
    }
    if (!sameOrigin(req, route === 'reserve', ownHosts(req))) {
      send(req, res, ctx, 403, { ok: false, error: 'origin' });
      return;
    }
    if (!enabled) {
      fail(req, res, ctx, 'off');
      return;
    }
    if (route === 'capacity') {
      const r = await capacity();
      send(req, res, ctx, r.status, r.body);
      return;
    }
    await reserve(req, res, ctx);
  }

  return { handle, enabled, socketPath: enabled ? socketPath : '', limiter };
}

module.exports = { createBridgeApi, provisionCall, ipPrefix, sameOrigin, cleanCapacity, cleanReserve, LIMITS, MAX_BODY, TIMEOUT_MS };
