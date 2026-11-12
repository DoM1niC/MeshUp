'use strict';

/**
 * Proxy am Computer (Einstellungen → Proxy, renderer/proxy.js; wie in der App): Ist er an, geht jede Verbindung, die MeshUp
 * selbst ins Internet aufbaut, über ihn – ohne Rückfall auf direkt (fail-closed):
 *
 *   - Node.js im Hauptprozess: Verbindungen zum Mesh-Node („Computer unterwegs“, link.js startRelay – Steuer- und
 *     Datenverbindungen) über dial(), Weckrufe ans Handy (wake.js) über fetch(). Beides per proxy.js (Kopie von
 *     relay/src/proxy.js): SOCKS5 mit Anmeldung bzw. HTTP CONNECT, das Ziel als Name beim Proxy (kein DNS-Leck).
 *   - Chromium (Fenster, Updates über electron-updater, Wörterbücher der Rechtschreibprüfung …): Electron kann SOCKS5 nicht mit
 *     Anmeldung. Deshalb ein Weiterleiter hier im Prozess auf 127.0.0.1:<zufällig> (HTTP-Proxy: CONNECT und Klartext-Anfragen),
 *     der über proxy.js zum echten Proxy tunnelt. Er verlangt zufällige Zugangsdaten (Basic), die nur MeshUp kennt – andere
 *     Programme am Rechner können ihn nicht als offenen Zugang zum Proxy nutzen; Chromium bekommt sie über die Ereignisse
 *     „login“ (app bzw. electron-updater, loginFor). Alle Sitzungen (session-created) zeigen auf ihn. Ist der echte Proxy weg,
 *     antwortet er 502 – Chromium geht dann nicht direkt (keine „DIRECT“-Regel).
 *
 * Direkt bleiben: das Handy im selben WLAN (es verbindet sich zu uns; mDNS), Loopback (Chromiums eingebaute Ausnahmen) und
 * Links, die im Browser des Systems aufgehen (shell.openExternal – außerhalb von MeshUp).
 *
 * Gespeichert in proxy.json im Datenordner (0600) – je Gerät, das Passwort mit dem Schlüsselbund des Systems verschlüsselt,
 * wo möglich (Electron safeStorage, wie identity.json).
 */
const net = require('node:net');
const http = require('node:http');
const crypto = require('node:crypto');
const { EventEmitter } = require('node:events');
const { parseProxy, proxyUrl, dialViaProxy, proxyFetch, ProxyHttpAgent, ProxyError } = require('./proxy');

const FILE = 'proxy.json';
/** Den Node, gegen den „Verbindung testen“ prüft, wenn MESHUP_RELAY nichts anderes sagt (wie in der App). */
const DEFAULT_NODE = 'mesh-node1.3xd.eu:47480';
/** Partition, die electron-updater für seine Abrufe nutzt (electronHttpExecutor.NET_SESSION_NAME). */
const UPDATER_PARTITION = 'electron-updater';
const TEST_TIMEOUT_MS = 20000;
/** Kopfzeilen, die nur zwischen Chromium und dem Weiterleiter gelten. */
const HOP_BY_HOP = new Set(['proxy-authorization', 'proxy-connection', 'connection', 'keep-alive', 'te', 'trailer', 'transfer-encoding', 'upgrade']);

/** Gespeicherte bzw. aus der Oberfläche kommende Einstellung → einheitliche Form (ohne Prüfung). */
function normalize(raw = {}) {
  const type = String(raw?.type || 'socks5').toLowerCase() === 'http' ? 'http' : 'socks5';
  const port = raw?.port === '' || raw?.port == null ? null : Number(raw.port);
  return {
    enabled: !!raw?.enabled,
    type,
    host: String(raw?.host || '').trim(),
    port: Number.isFinite(port) ? port : null,
    username: String(raw?.username || ''),
    password: String(raw?.password || ''),
  };
}

/** Einstellung → Angabe für proxy.js; wirft ProxyError (PROXY_INVALID), wenn Server oder Port fehlen bzw. falsch sind. */
function toProxy(settings) {
  const s = normalize(settings);
  return parseProxy({ type: s.type, host: s.host, port: s.port ?? 0, username: s.username, password: s.username ? s.password : '' });
}

/** „host:port“ eines Nodes → {host, port} (IPv6 in Klammern). */
function nodeAddress(text) {
  const t = String(text || DEFAULT_NODE).trim();
  const i = t.lastIndexOf(':');
  const host = i > 0 ? t.slice(0, i).replace(/^\[|\]$/g, '') : t;
  const port = i > 0 ? Number(t.slice(i + 1)) : 47480;
  return { host, port, label: `${host.includes(':') ? `[${host}]` : host}:${port}` };
}

/**
 * Lokaler HTTP-Proxy für Chromium (siehe oben). upstream(): der echte Proxy (parseProxy-Form) oder null – dann 502.
 * Zugangsdaten zufällig je Start; nur auf 127.0.0.1.
 */
class ProxyForwarder {
  constructor(upstream, { dial = dialViaProxy } = {}) {
    this.upstream = upstream;
    this.dial = dial;
    this.username = `meshup-${crypto.randomBytes(6).toString('hex')}`;
    this.password = crypto.randomBytes(24).toString('base64url');
    this.expected = Buffer.from(`Basic ${Buffer.from(`${this.username}:${this.password}`).toString('base64')}`);
    this.sockets = new Set();
    this.agent = null;
    this.port = 0;
    this.server = http.createServer((req, res) => this.plain(req, res));
    this.server.on('connect', (req, socket, head) => this.connect(req, socket, head));
    this.server.on('connection', (socket) => this.track(socket));
    this.server.on('clientError', (_e, socket) => socket.destroy());
  }

  async start() {
    await new Promise((resolve, reject) => {
      this.server.once('error', reject);
      this.server.listen(0, '127.0.0.1', () => {
        this.server.off('error', reject);
        resolve();
      });
    });
    this.port = this.server.address().port;
    return this.port;
  }

  stop() {
    this.server.close();
    for (const s of this.sockets) s.destroy();
    this.sockets.clear();
    this.agent?.destroy();
  }

  get rules() {
    return `http://127.0.0.1:${this.port}`;
  }

  track(socket) {
    this.sockets.add(socket);
    socket.on('close', () => this.sockets.delete(socket));
    socket.on('error', () => {});
  }

  /** Zugangsdaten für Chromium, wenn authInfo (Ereignis „login“) diesen Weiterleiter meint. */
  loginFor(authInfo) {
    if (!authInfo?.isProxy || Number(authInfo.port) !== this.port) return null;
    const host = String(authInfo.host || '').replace(/^\[|\]$/g, '');
    if (host !== '127.0.0.1' && host !== 'localhost') return null;
    return { username: this.username, password: this.password };
  }

  authorized(req) {
    const given = Buffer.from(String(req.headers['proxy-authorization'] || ''));
    return given.length === this.expected.length && crypto.timingSafeEqual(given, this.expected);
  }

  /** CONNECT host:port – Tunnel über den echten Proxy. */
  connect(req, client, head) {
    this.track(client);
    if (!this.authorized(req)) {
      client.end('HTTP/1.1 407 Proxy Authentication Required\r\nProxy-Authenticate: Basic realm="MeshUp"\r\nContent-Length: 0\r\nConnection: close\r\n\r\n');
      return;
    }
    const m = /^(\[[^\]]+\]|[^:/\s]+):(\d{1,5})$/.exec(req.url || '');
    const proxy = this.upstream();
    if (!m || !proxy) {
      client.end(`HTTP/1.1 ${m ? 502 : 400} ${m ? 'Bad Gateway' : 'Bad Request'}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n`);
      return;
    }
    const host = m[1].replace(/^\[|\]$/g, '');
    this.dial(proxy, host, Number(m[2])).then(
      (upstream) => {
        this.track(upstream);
        if (client.destroyed) return upstream.destroy();
        client.write('HTTP/1.1 200 Connection Established\r\n\r\n');
        if (head?.length) upstream.write(head);
        upstream.pipe(client);
        client.pipe(upstream);
        upstream.on('close', () => client.destroy());
        client.on('close', () => upstream.destroy());
      },
      (e) => client.end(`HTTP/1.1 502 Bad Gateway\r\nX-MeshUp-Proxy-Error: ${e.code || 'PROXY_FAILED'}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n`),
    );
  }

  /** Klartext-HTTP in Proxy-Form (GET http://host/pfad) – über den echten Proxy (dort ebenfalls als Tunnel). */
  plain(req, res) {
    if (!this.authorized(req)) {
      res.writeHead(407, { 'Proxy-Authenticate': 'Basic realm="MeshUp"', 'Content-Length': '0', Connection: 'close' }).end();
      return;
    }
    let url;
    try {
      url = new URL(req.url);
    } catch {
      url = null;
    }
    const proxy = this.upstream();
    if (!url || url.protocol !== 'http:' || !proxy) {
      res.writeHead(url ? 502 : 400, { 'Content-Length': '0', Connection: 'close' }).end();
      req.resume();
      return;
    }
    if (!this.agent || this.agent.proxy !== proxy) {
      this.agent?.destroy();
      this.agent = new ProxyHttpAgent(proxy);
      this.agent.proxy = proxy;
    }
    const headers = {};
    for (let i = 0; i + 1 < req.rawHeaders.length; i += 2) {
      const name = req.rawHeaders[i];
      if (HOP_BY_HOP.has(name.toLowerCase())) continue;
      headers[name] = headers[name] === undefined ? req.rawHeaders[i + 1] : `${headers[name]}, ${req.rawHeaders[i + 1]}`;
    }
    const upstream = http.request({
      hostname: url.hostname.replace(/^\[|\]$/g, ''),
      port: url.port || 80,
      path: `${url.pathname}${url.search}`,
      method: req.method,
      headers,
      agent: this.agent,
    });
    upstream.on('response', (r) => {
      const out = [];
      for (let i = 0; i + 1 < r.rawHeaders.length; i += 2) {
        if (!HOP_BY_HOP.has(r.rawHeaders[i].toLowerCase())) out.push(r.rawHeaders[i], r.rawHeaders[i + 1]);
      }
      res.writeHead(r.statusCode, r.statusMessage, out);
      r.pipe(res);
    });
    upstream.on('error', (e) => {
      if (res.headersSent) res.destroy();
      else res.writeHead(502, { 'X-MeshUp-Proxy-Error': e.code || 'PROXY_FAILED', 'Content-Length': '0', Connection: 'close' }).end();
    });
    req.pipe(upstream);
  }
}

/**
 * Einstellung, Weg ins Internet und Electron-Sitzungen. Ereignis 'change' (Zustand wie state()) nach jeder Änderung.
 */
class ProxyNet extends EventEmitter {
  /** store: main/store.js (Datenordner, codec für das Passwort); node: „host:port“ für den Test (MESHUP_RELAY). */
  constructor({ store, node = null, log = () => {} }) {
    super();
    this.store = store;
    this.node = node;
    this.log = log;
    this.settings = this.load();
    this.proxy = null;
    this.error = null;
    this.forwarder = null;
    this.fetcher = null;
    this.sessions = new Set();
    this.electron = null;
    this.refresh();
  }

  // ---------------------------------------------------------------- Einstellung

  load() {
    const raw = this.store.readJson(FILE) || {};
    let password = '';
    try {
      password = raw.passwordEncrypted ? this.store.codec.decrypt(Buffer.from(raw.passwordEncrypted, 'base64')) : String(raw.password || '');
    } catch {
      this.log('Proxy: Passwort nicht lesbar – bitte neu eingeben');
    }
    return normalize({ ...raw, password });
  }

  save(settings) {
    const { password, ...rest } = settings;
    const out = { ...rest };
    if (password) {
      if (this.store.codec?.encrypt) out.passwordEncrypted = this.store.codec.encrypt(password).toString('base64');
      else out.password = password;
    }
    this.store.writeJson(FILE, out);
  }

  /** Aktiven Proxy aus der Einstellung ableiten. Eingeschaltet, aber ungültig: blockiert (proxy null, error gesetzt). */
  refresh() {
    this.error = null;
    this.proxy = null;
    if (!this.settings.enabled) return;
    try {
      this.proxy = toProxy(this.settings);
    } catch (e) {
      this.error = e.code || 'PROXY_INVALID';
    }
  }

  /** Ist der Proxy eingeschaltet (auch wenn die Angabe kaputt ist – dann geht gar nichts raus)? */
  get enabled() {
    return this.settings.enabled;
  }

  /** Zustand für die Oberfläche. */
  state() {
    return {
      ...this.settings,
      active: !!this.proxy,
      error: this.error,
      label: this.proxy ? proxyUrl(this.proxy) : '',
      node: nodeAddress(this.node).label,
    };
  }

  /** Neue Einstellung von der Oberfläche: prüfen (wenn an), speichern, sofort anwenden. {ok, state} bzw. {ok: false, code, message}. */
  async set(raw) {
    const next = normalize(raw);
    if (next.enabled) {
      try {
        toProxy(next);
      } catch (e) {
        return { ok: false, code: e.code || 'PROXY_INVALID', message: e.message };
      }
    }
    if (!next.username) next.password = '';
    this.settings = next;
    this.save(next);
    this.refresh();
    await this.apply();
    this.log(this.proxy ? `Proxy an: ${proxyUrl(this.proxy)}` : 'Proxy aus – Verbindungen direkt');
    this.emit('change', this.state());
    return { ok: true, state: this.state() };
  }

  // ---------------------------------------------------------------- Wege ins Internet (Node.js)

  /** Verbindung zu host:port – über den Proxy, wenn er an ist; eingeschaltet, aber kaputt: Fehler statt direkt. */
  dial(host, port) {
    if (this.proxy) return dialViaProxy(this.proxy, host, port);
    if (this.settings.enabled) return Promise.reject(new ProxyError('Proxy eingeschaltet, aber Angabe ungültig', this.error || 'PROXY_INVALID'));
    return new Promise((resolve, reject) => {
      const socket = net.connect({ host, port });
      socket.once('connect', () => {
        socket.off('error', reject);
        resolve(socket);
      });
      socket.once('error', reject);
    });
  }

  /** fetch wie globalThis.fetch, aber über den Proxy, wenn er an ist. */
  fetch(url, init) {
    if (this.proxy) {
      if (!this.fetcher || this.fetcher.proxy !== this.proxy) {
        this.fetcher?.close();
        this.fetcher = proxyFetch(this.proxy);
        this.fetcher.proxy = this.proxy;
      }
      return this.fetcher(url, init);
    }
    if (this.settings.enabled) return Promise.reject(new ProxyError('Proxy eingeschaltet, aber Angabe ungültig', this.error || 'PROXY_INVALID'));
    return globalThis.fetch(url, init);
  }

  /**
   * „Verbindung testen“: mit der Einstellung aus der Oberfläche (noch nicht gespeichert) über den Proxy zum Node, dort
   * anmelden (Noise, mit einem Wegwerf-Schlüssel) – so ist sicher, dass wirklich der Node antwortet. {ok, ms, node, name}
   * bzw. {ok: false, code, message}.
   */
  async test(raw, { timeoutMs = TEST_TIMEOUT_MS } = {}) {
    const { RelayControl } = require('../shared/relay');
    const { KeyPair } = require('./noise');
    const node = nodeAddress(this.node);
    const started = Date.now();
    let socket = null;
    try {
      const proxy = toProxy(raw);
      socket = await dialViaProxy(proxy, node.host, node.port, { timeoutMs });
      const control = await RelayControl.connect(socket, KeyPair.generate());
      const name = control.info?.name || '';
      control.close();
      return { ok: true, ms: Date.now() - started, node: node.label, name };
    } catch (e) {
      socket?.destroy();
      return { ok: false, code: e.code || 'FAILED', message: e.message || String(e), node: node.label };
    }
  }

  // ---------------------------------------------------------------- Chromium

  /**
   * In Electron einhängen (vor dem ersten Fenster und vor der ersten Update-Prüfung): jede Sitzung auf den Weiterleiter,
   * Anmeldung beantworten. Liefert, sobald die Sitzungen umgestellt sind.
   */
  async attach({ app, session }) {
    this.electron = { app, session };
    this.sessions.add(session.defaultSession);
    // Gleich anlegen (mit denselben Optionen wie electron-updater), damit schon die erste Update-Prüfung über den Proxy geht.
    this.sessions.add(session.fromPartition(UPDATER_PARTITION, { cache: false }));
    app.on('session-created', (s) => {
      if (this.sessions.has(s)) return;
      this.sessions.add(s);
      this.applySession(s).catch((e) => this.log(`Proxy: Sitzung nicht umgestellt (${e.message})`));
    });
    app.on('login', (event, _webContents, _details, authInfo, callback) => {
      const c = this.loginFor(authInfo);
      if (!c) return;
      event.preventDefault();
      callback(c.username, c.password);
    });
    await this.apply();
  }

  /** Zugangsdaten für Chromium (Ereignis „login“), wenn der Weiterleiter gemeint ist; sonst null. */
  loginFor(authInfo) {
    return this.forwarder?.loginFor(authInfo) || null;
  }

  /** Weiterleiter starten bzw. beenden und alle Sitzungen umstellen. */
  async apply() {
    const want = this.settings.enabled;
    if (this.forwarder) {
      this.forwarder.stop();
      this.forwarder = null;
    }
    this.fetcher?.close();
    this.fetcher = null;
    // Den Weiterleiter braucht nur Chromium – ohne Electron (Tests, tools/serve.js) keiner.
    if (want && this.electron) {
      const forwarder = new ProxyForwarder(() => this.proxy);
      try {
        await forwarder.start();
        this.forwarder = forwarder;
      } catch (e) {
        this.log(`Proxy: Weiterleiter nicht gestartet (${e.message}) – Chromium bleibt ohne Netz`);
      }
    }
    if (!this.electron) return;
    await Promise.all([
      ...[...this.sessions].map((s) => this.applySession(s).catch((e) => this.log(`Proxy: Sitzung nicht umgestellt (${e.message})`))),
      // Abrufe ohne Sitzung (Laufzeit selbst, etwa Standortabfragen; Net im Utility-Prozess).
      Promise.resolve(this.electron.app.setProxy?.(this.chromiumConfig())).catch((e) => this.log(`Proxy: app.setProxy (${e.message})`)),
    ]);
  }

  /** Proxy-Einstellung für Chromium: aus = wie das System; an = der Weiterleiter. */
  chromiumConfig() {
    if (!this.settings.enabled) return { mode: 'system' };
    // Eingeschaltet, aber ohne Weiterleiter (sollte nie passieren): auf einen Port zeigen, an dem niemand lauscht – nie direkt.
    return { mode: 'fixed_servers', proxyRules: this.forwarder ? this.forwarder.rules : 'http://127.0.0.1:9' };
  }

  /** Eine Sitzung umstellen und ihre offenen Verbindungen schließen (die bisherigen liefen auf dem alten Weg). */
  async applySession(s) {
    await s.setProxy(this.chromiumConfig());
    await s.closeAllConnections?.();
  }

  stop() {
    this.forwarder?.stop();
    this.forwarder = null;
    this.fetcher?.close();
    this.fetcher = null;
  }
}

module.exports = { ProxyNet, ProxyForwarder, normalize, toProxy, nodeAddress, DEFAULT_NODE, UPDATER_PARTITION, FILE };
