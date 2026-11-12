'use strict';

/**
 * Ausgehende Verbindungen über einen Proxy – für den Node (Weckrufe, FCM), das Gateway (zum Node, Weckrufe) und
 * MeshUp am Computer. desktop/src/main/proxy.js ist eine wörtliche Kopie dieser Datei (der Desktop-Build packt nur
 * desktop/ ein); desktop/test/proxy.test.js prüft, dass beide gleich bleiben – Änderungen hier, dann dorthin kopieren.
 *
 * Angabe (überall gleich, wie in der App):
 *   socks5://[user[:pass]@]host:port   SOCKS5 (RFC 1928, Anmeldung RFC 1929); socks5h:// ist dasselbe
 *   http://[user[:pass]@]host:port     HTTP-Proxy, für alles per CONNECT (auch Klartext-HTTP), Anmeldung per Basic
 * Nutzername und Passwort URL-kodiert; ein Port ist Pflicht. Das Ziel geht immer als Name an den Proxy (SOCKS5 ATYP 3,
 * CONNECT host:port) – aufgelöst wird erst dort: kein DNS-Leck, .onion-Adressen gehen. IP-Literale bleiben IP-Literale.
 *
 * Fail-closed: Ist ein Proxy angegeben, gibt es keinen Rückfall auf direkte Verbindungen – scheitert er, scheitert die
 * Verbindung mit einem ProxyError (code PROXY_INVALID, PROXY_UNREACHABLE, PROXY_TIMEOUT, PROXY_AUTH, PROXY_TARGET,
 * PROXY_PROTOCOL).
 */
const net = require('node:net');
const tls = require('node:tls');
const http = require('node:http');
const https = require('node:https');
const { domainToASCII } = require('node:url');
const { Readable } = require('node:stream');

/** Verbinden samt Handshake mit dem Proxy höchstens so lange. */
const DEFAULT_TIMEOUT_MS = 15000;
/** Antwortkopf eines HTTP-Proxys höchstens so groß. */
const MAX_HTTP_HEAD = 16 * 1024;
/** Höchstens so vielen Weiterleitungen folgt proxyFetch (wie fetch). */
const MAX_REDIRECTS = 20;
/** Bedeutet „kein Proxy“ in Kommandozeile und Umgebung. */
const OFF = ['', 'off', 'aus', 'none', 'no', 'false', '0', 'direct'];

class ProxyError extends Error {
  constructor(message, code, cause = undefined) {
    super(message, cause ? { cause } : undefined);
    this.name = 'ProxyError';
    this.code = code;
  }
}

/** Antwortcodes von SOCKS5 (RFC 1928 §6). */
const SOCKS_REPLIES = {
  1: 'allgemeiner Fehler des Proxys',
  2: 'vom Proxy nicht erlaubt',
  3: 'Netz nicht erreichbar',
  4: 'Rechner nicht erreichbar',
  5: 'Verbindung abgelehnt',
  6: 'Zeit abgelaufen',
  7: 'Befehl nicht unterstützt',
  8: 'Adressart nicht unterstützt',
};

/**
 * Proxy-Angabe → {type: 'socks5'|'http', host, port, username, password} oder null (keiner). Nimmt eine URL (siehe
 * oben) oder ein solches Objekt; wirft ProxyError (PROXY_INVALID) bei allem anderen.
 */
function parseProxy(input) {
  if (input == null || input === false) return null;
  if (typeof input === 'object') return checked({ ...input });
  const text = String(input).trim();
  if (OFF.includes(text.toLowerCase())) return null;
  const m = /^([a-z][a-z0-9+.-]*):\/\/(?:([^@/?#]*)@)?(\[[^\]/?#]*\]|[^:/?#]*)(?::(\d*))?\/?$/i.exec(text);
  if (!m) throw new ProxyError(`Proxy: ungültige Angabe (${redact(text)})`, 'PROXY_INVALID');
  const [, scheme, auth = null, rawHost, rawPort] = m;
  let username = '';
  let password = '';
  if (auth != null) {
    const i = auth.indexOf(':');
    try {
      username = decodeURIComponent(i < 0 ? auth : auth.slice(0, i));
      password = i < 0 ? '' : decodeURIComponent(auth.slice(i + 1));
    } catch {
      throw new ProxyError('Proxy: Nutzername oder Passwort falsch kodiert', 'PROXY_INVALID');
    }
  }
  if (rawPort === undefined || rawPort === '') throw new ProxyError('Proxy: Port fehlt', 'PROXY_INVALID');
  return checked({ type: scheme.toLowerCase(), host: rawHost, port: Number(rawPort), username, password });
}

function checked(p) {
  let type = String(p.type || '').toLowerCase();
  if (type === 'socks5h' || type === 'socks') type = 'socks5';
  if (type !== 'socks5' && type !== 'http') throw new ProxyError(`Proxy: Art „${p.type}“ unbekannt (socks5 oder http)`, 'PROXY_INVALID');
  const host = String(p.host || '').trim().replace(/^\[(.*)\]$/, '$1');
  if (!host || /[\s/@?#[\]]/.test(host) || (host.includes(':') && net.isIP(host) !== 6)) throw new ProxyError('Proxy: Server fehlt oder ist ungültig', 'PROXY_INVALID');
  const port = Number(p.port);
  if (!Number.isInteger(port) || port < 1 || port > 65535) throw new ProxyError('Proxy: Port fehlt oder ist ungültig (1–65535)', 'PROXY_INVALID');
  const username = p.username == null ? '' : String(p.username);
  const password = p.password == null ? '' : String(p.password);
  if (!username && password) throw new ProxyError('Proxy: Passwort ohne Nutzernamen', 'PROXY_INVALID');
  if (type === 'socks5' && (Buffer.byteLength(username) > 255 || Buffer.byteLength(password) > 255)) {
    throw new ProxyError('Proxy: Nutzername und Passwort je höchstens 255 Byte (SOCKS5)', 'PROXY_INVALID');
  }
  if (type === 'http' && username.includes(':')) throw new ProxyError('Proxy: Nutzername ohne „:“ (HTTP)', 'PROXY_INVALID');
  return { type, host, port, username, password };
}

/** Proxy als URL, das Passwort nur auf Wunsch (Standard: „***“ – für Logs und Statusanzeigen). */
function proxyUrl(proxy, { secret = false } = {}) {
  const p = parseProxy(proxy);
  if (!p) return '';
  const host = net.isIP(p.host) === 6 ? `[${p.host}]` : p.host;
  const auth = p.username ? `${encodeURIComponent(p.username)}${p.password ? `:${secret ? encodeURIComponent(p.password) : '***'}` : ''}@` : '';
  return `${p.type}://${auth}${host}:${p.port}`;
}

/** Passwort in einer (vielleicht kaputten) Angabe für Fehlermeldungen ausblenden. */
function redact(text) {
  return String(text).replace(/(\/\/[^:@/]*:)[^@/]*@/, '$1***@');
}

// ---------------------------------------------------------------- Lesen im Handshake

/**
 * Liest vom (pausierten) Socket, bis need(buffer) eine Länge ≥ 0 liefert, und gibt genau so viele Bytes zurück. Was
 * dahinter schon da ist, geht zurück in den Socket (unshift) – das Ziel darf also gleich nach der Antwort des Proxys
 * senden. Danach hängt kein Leser mehr am Socket; wer ihn bekommt, liest ganz normal ('data', pipe).
 */
function readUntil(socket, need, limit = MAX_HTTP_HEAD) {
  return new Promise((resolve, reject) => {
    let buffer = Buffer.alloc(0);
    const cleanup = () => {
      socket.off('readable', onReadable);
      socket.off('end', onEnd);
      socket.off('close', onEnd);
      socket.off('error', onError);
    };
    const onError = (e) => {
      cleanup();
      reject(e);
    };
    const onEnd = () => {
      cleanup();
      reject(new ProxyError('Proxy hat die Verbindung beendet', 'PROXY_PROTOCOL'));
    };
    function onReadable() {
      let chunk;
      while ((chunk = socket.read()) !== null) {
        buffer = buffer.length ? Buffer.concat([buffer, chunk]) : chunk;
        const n = need(buffer);
        if (n >= 0) {
          cleanup();
          if (buffer.length > n) socket.unshift(buffer.subarray(n));
          resolve(buffer.subarray(0, n));
          return;
        }
        if (buffer.length > limit) {
          cleanup();
          reject(new ProxyError('Proxy: Antwort zu lang', 'PROXY_PROTOCOL'));
          return;
        }
      }
    }
    socket.on('readable', onReadable);
    socket.once('end', onEnd);
    socket.once('close', onEnd);
    socket.once('error', onError);
    onReadable();
  });
}

const exactly = (socket, n) => readUntil(socket, (b) => (b.length >= n ? n : -1));

// ---------------------------------------------------------------- SOCKS5 und CONNECT

/** Zieladresse für SOCKS5: IP-Literale als ATYP 1/4, sonst der Name (ATYP 3, IDN als Punycode). */
function socksAddress(host) {
  const bare = String(host).replace(/^\[(.*)\]$/, '$1');
  const v = net.isIP(bare);
  if (v === 4) return Buffer.from([0x01, ...bare.split('.').map(Number)]);
  if (v === 6) return Buffer.concat([Buffer.from([0x04]), ipv6Bytes(bare)]);
  const name = Buffer.from(domainToASCII(bare) || bare, 'ascii');
  if (!name.length || name.length > 255) throw new ProxyError(`Proxy: Zielname ungültig (${bare})`, 'PROXY_INVALID');
  return Buffer.concat([Buffer.from([0x03, name.length]), name]);
}

/** IPv6-Literal → 16 Bytes (auch mit „::“ und eingebettetem IPv4). */
function ipv6Bytes(text) {
  let s = text.split('%')[0];
  const v4 = /(\d+\.\d+\.\d+\.\d+)$/.exec(s);
  if (v4) {
    const p = v4[1].split('.').map(Number);
    s = `${s.slice(0, -v4[1].length)}${((p[0] << 8) | p[1]).toString(16)}:${((p[2] << 8) | p[3]).toString(16)}`;
  }
  const [head, tail] = s.includes('::') ? s.split('::') : [s, null];
  const a = head ? head.split(':') : [];
  const b = tail ? tail.split(':') : [];
  const groups = tail === null ? a : [...a, ...Array(8 - a.length - b.length).fill('0'), ...b];
  const out = Buffer.alloc(16);
  groups.forEach((g, i) => out.writeUInt16BE(parseInt(g || '0', 16), i * 2));
  return out;
}

async function socks5(socket, p, host, port) {
  const auth = !!p.username;
  socket.write(Buffer.from(auth ? [0x05, 0x02, 0x00, 0x02] : [0x05, 0x01, 0x00]));
  const [ver, method] = await exactly(socket, 2);
  if (ver !== 0x05) throw new ProxyError('Proxy spricht kein SOCKS5', 'PROXY_PROTOCOL');
  if (method === 0xff) throw new ProxyError(auth ? 'Proxy lehnt die Anmeldung ab' : 'Proxy verlangt eine Anmeldung', 'PROXY_AUTH');
  if (method === 0x02) {
    if (!auth) throw new ProxyError('Proxy verlangt eine Anmeldung', 'PROXY_AUTH');
    const user = Buffer.from(p.username);
    const pass = Buffer.from(p.password);
    socket.write(Buffer.concat([Buffer.from([0x01, user.length]), user, Buffer.from([pass.length]), pass]));
    const [, status] = await exactly(socket, 2);
    if (status !== 0x00) throw new ProxyError('Proxy: Nutzername oder Passwort falsch', 'PROXY_AUTH');
  } else if (method !== 0x00) {
    throw new ProxyError(`Proxy: Anmeldeart ${method} nicht unterstützt`, 'PROXY_PROTOCOL');
  }
  const portBytes = Buffer.alloc(2);
  portBytes.writeUInt16BE(port);
  socket.write(Buffer.concat([Buffer.from([0x05, 0x01, 0x00]), socksAddress(host), portBytes]));
  const head = await exactly(socket, 5);
  if (head[0] !== 0x05) throw new ProxyError('Proxy spricht kein SOCKS5', 'PROXY_PROTOCOL');
  if (head[1] !== 0x00) throw new ProxyError(`Proxy: ${host}:${port} – ${SOCKS_REPLIES[head[1]] || `Fehler ${head[1]}`}`, 'PROXY_TARGET');
  // Gebundene Adresse überspringen: ATYP 1 = 4 Bytes, 4 = 16, 3 = Länge + Name; danach der Port.
  const rest = head[3] === 0x01 ? 4 + 2 - 1 : head[3] === 0x04 ? 16 + 2 - 1 : head[3] === 0x03 ? head[4] + 2 : -1;
  if (rest < 0) throw new ProxyError('Proxy: unbekannte Adressart in der Antwort', 'PROXY_PROTOCOL');
  await exactly(socket, rest);
}

async function connectTunnel(socket, p, host, port) {
  const bare = String(host).replace(/^\[(.*)\]$/, '$1');
  const target = `${net.isIP(bare) === 6 ? `[${bare}]` : bare}:${port}`;
  const lines = [`CONNECT ${target} HTTP/1.1`, `Host: ${target}`];
  if (p.username) lines.push(`Proxy-Authorization: Basic ${Buffer.from(`${p.username}:${p.password}`).toString('base64')}`);
  socket.write(`${lines.join('\r\n')}\r\n\r\n`);
  const head = (await readUntil(socket, (b) => {
    const i = b.indexOf('\r\n\r\n');
    return i < 0 ? -1 : i + 4;
  })).toString('latin1');
  const m = /^HTTP\/1\.[01] (\d{3})([^\r\n]*)/.exec(head);
  if (!m) throw new ProxyError('Proxy spricht kein HTTP', 'PROXY_PROTOCOL');
  const status = Number(m[1]);
  if (status === 407) throw new ProxyError(p.username ? 'Proxy: Nutzername oder Passwort falsch' : 'Proxy verlangt eine Anmeldung', 'PROXY_AUTH');
  if (status < 200 || status > 299) throw new ProxyError(`Proxy: ${target} – HTTP ${status}${m[2].trim() ? ` ${m[2].trim()}` : ''}`, 'PROXY_TARGET');
}

/**
 * Über den Proxy zu host:port verbinden → net.Socket, durch den schon das Ziel spricht. Wirft ProxyError; ein
 * abgebrochenes signal bricht ab. connect: eigener Verbindungsaufbau zum Proxy (Tests).
 */
async function dialViaProxy(proxy, host, port, { timeoutMs = DEFAULT_TIMEOUT_MS, signal = null, connect = net.connect } = {}) {
  const p = parseProxy(proxy);
  if (!p) throw new ProxyError('Kein Proxy angegeben', 'PROXY_INVALID');
  const targetPort = Number(port);
  if (!Number.isInteger(targetPort) || targetPort < 1 || targetPort > 65535) throw new ProxyError(`Ungültiger Port ${port}`, 'PROXY_INVALID');
  signal?.throwIfAborted();
  const socket = connect({ host: p.host, port: p.port });
  let timer = null;
  let onAbort = null;
  const failed = new Promise((_, reject) => {
    timer = setTimeout(() => reject(new ProxyError(`Proxy ${p.host}:${p.port} antwortet nicht (${Math.round(timeoutMs / 1000)} s)`, 'PROXY_TIMEOUT')), timeoutMs);
    timer.unref?.();
    if (signal) {
      onAbort = () => reject(signal.reason);
      signal.addEventListener('abort', onAbort, { once: true });
    }
  });
  failed.catch(() => {});
  try {
    await Promise.race([
      new Promise((resolve, reject) => {
        const onConnect = () => {
          socket.off('error', onError);
          resolve();
        };
        const onError = (e) => {
          socket.off('connect', onConnect);
          reject(new ProxyError(`Proxy ${p.host}:${p.port} nicht erreichbar (${e.code || e.message})`, 'PROXY_UNREACHABLE', e));
        };
        socket.once('connect', onConnect);
        socket.once('error', onError);
      }),
      failed,
    ]);
    socket.setNoDelay(true);
    await Promise.race([p.type === 'socks5' ? socks5(socket, p, host, targetPort) : connectTunnel(socket, p, host, targetPort), failed]);
    return socket;
  } catch (e) {
    socket.destroy();
    throw e instanceof ProxyError || e === signal?.reason ? e : new ProxyError(`Proxy: ${e.message}`, 'PROXY_PROTOCOL', e);
  } finally {
    clearTimeout(timer);
    if (onAbort) signal.removeEventListener('abort', onAbort);
  }
}

// ---------------------------------------------------------------- HTTP(S) über den Proxy

/** http.Agent, der jede Verbindung über den Proxy aufbaut (Klartext-HTTP als CONNECT-Tunnel). */
class ProxyHttpAgent extends http.Agent {
  constructor(proxy, options = {}) {
    super({ keepAlive: true, maxSockets: 16, ...options });
    this.proxy = parseProxy(proxy);
    this.timeoutMs = options.timeoutMs ?? DEFAULT_TIMEOUT_MS;
  }

  createConnection(options, callback) {
    dialViaProxy(this.proxy, options.host || options.hostname, options.port || 80, { timeoutMs: this.timeoutMs }).then(
      (socket) => callback(null, socket),
      (e) => callback(e),
    );
  }
}

/** https.Agent, der über den Proxy tunnelt und darin TLS mit dem Ziel spricht (SNI = Zielname). */
class ProxyHttpsAgent extends https.Agent {
  /** options: wie https.Agent, dazu tls (etwa {ca} für Tests) und timeoutMs. */
  constructor(proxy, options = {}) {
    super({ keepAlive: true, maxSockets: 16, ...options });
    this.proxy = parseProxy(proxy);
    this.timeoutMs = options.timeoutMs ?? DEFAULT_TIMEOUT_MS;
    this.tlsOptions = options.tls || {};
  }

  createConnection(options, callback) {
    const host = String(options.host || options.hostname).replace(/^\[(.*)\]$/, '$1');
    dialViaProxy(this.proxy, host, options.port || 443, { timeoutMs: this.timeoutMs }).then(
      (raw) => {
        const socket = tls.connect({
          ...this.tlsOptions,
          socket: raw,
          servername: net.isIP(host) ? undefined : host,
          ALPNProtocols: ['http/1.1'],
          rejectUnauthorized: options.rejectUnauthorized !== false && this.tlsOptions.rejectUnauthorized !== false,
        });
        callback(null, socket);
      },
      (e) => callback(e),
    );
  }
}

/** Antwort ohne Rumpf (fetch-Regeln). */
const NULL_BODY = new Set([101, 204, 205, 304]);

/**
 * fetch über den Proxy – derselbe Aufruf wie globalThis.fetch für das, was Node, Gateway und Computer nutzen: method,
 * headers, body (Text, Bytes, URLSearchParams), redirect (follow, manual, error), signal. Antwort ist ein echtes
 * Response. Kein Rückfall auf direkt. options: timeoutMs (Aufbau), tls (Tests).
 */
function proxyFetch(proxy, options = {}) {
  const p = parseProxy(proxy);
  if (!p) throw new ProxyError('Kein Proxy angegeben', 'PROXY_INVALID');
  const agents = { 'http:': new ProxyHttpAgent(p, options), 'https:': new ProxyHttpsAgent(p, options) };
  const fetchViaProxy = (input, init = {}) => send(agents, input, init, 0);
  fetchViaProxy.proxy = p;
  fetchViaProxy.close = () => {
    agents['http:'].destroy();
    agents['https:'].destroy();
  };
  return fetchViaProxy;
}

function requestBody(body, headers) {
  if (body == null) return null;
  if (typeof body === 'string') return Buffer.from(body);
  if (body instanceof URLSearchParams) {
    if (!headers.has('content-type')) headers.set('content-type', 'application/x-www-form-urlencoded;charset=UTF-8');
    return Buffer.from(body.toString());
  }
  if (Buffer.isBuffer(body)) return body;
  if (body instanceof ArrayBuffer) return Buffer.from(body);
  if (ArrayBuffer.isView(body)) return Buffer.from(body.buffer, body.byteOffset, body.byteLength);
  throw new TypeError('proxyFetch: Rumpf nur als Text, Bytes oder URLSearchParams');
}

async function send(agents, input, init, redirects) {
  const url = new URL(typeof input === 'string' || input instanceof URL ? String(input) : input?.url);
  if (url.protocol !== 'http:' && url.protocol !== 'https:') throw new TypeError(`proxyFetch: nur http und https (${url.protocol})`);
  const signal = init.signal || null;
  signal?.throwIfAborted();
  const method = String(init.method || 'GET').toUpperCase();
  const headers = new Headers(init.headers || {});
  const body = requestBody(init.body, headers);
  if (body && !headers.has('content-length')) headers.set('content-length', String(body.length));
  headers.set('host', url.host);
  const res = await new Promise((resolve, reject) => {
    const req = (url.protocol === 'https:' ? https : http).request({
      protocol: url.protocol,
      hostname: url.hostname.replace(/^\[(.*)\]$/, '$1'),
      port: url.port || (url.protocol === 'https:' ? 443 : 80),
      path: `${url.pathname}${url.search}`,
      method,
      headers: Object.fromEntries(headers),
      agent: agents[url.protocol],
      signal: signal || undefined,
    });
    req.once('response', resolve);
    req.once('error', (e) => reject(signal?.aborted ? signal.reason : e));
    req.end(body || undefined);
  });
  const redirect = init.redirect || 'follow';
  if ([301, 302, 303, 307, 308].includes(res.statusCode) && res.headers.location && redirect !== 'manual') {
    res.resume();
    if (redirect === 'error') throw new TypeError(`proxyFetch: Weiterleitung nach ${res.headers.location}`);
    if (redirects >= MAX_REDIRECTS) throw new TypeError('proxyFetch: zu viele Weiterleitungen');
    const next = new URL(res.headers.location, url);
    const asGet = res.statusCode === 303 ? method !== 'HEAD' : [301, 302].includes(res.statusCode) && method === 'POST';
    const nextInit = { ...init };
    if (asGet) {
      nextInit.method = 'GET';
      delete nextInit.body;
      const h = new Headers(init.headers || {});
      for (const k of ['content-type', 'content-length', 'content-encoding', 'content-language', 'content-location']) h.delete(k);
      nextInit.headers = h;
    }
    if (next.origin !== url.origin) {
      const h = new Headers(nextInit.headers || {});
      h.delete('authorization');
      h.delete('cookie');
      nextInit.headers = h;
    }
    return send(agents, next, nextInit, redirects + 1);
  }
  const responseHeaders = new Headers();
  for (let i = 0; i + 1 < res.rawHeaders.length; i += 2) responseHeaders.append(res.rawHeaders[i], res.rawHeaders[i + 1]);
  const empty = NULL_BODY.has(res.statusCode) || method === 'HEAD';
  if (empty) res.resume();
  return new Response(empty ? null : Readable.toWeb(res), { status: res.statusCode, statusText: res.statusMessage || '', headers: responseHeaders });
}

module.exports = { ProxyError, parseProxy, proxyUrl, dialViaProxy, proxyFetch, ProxyHttpAgent, ProxyHttpsAgent, socksAddress, DEFAULT_TIMEOUT_MS };
