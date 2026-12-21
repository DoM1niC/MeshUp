'use strict';

/**
 * Weckrufe per Apple Push Notification service (APNs) – für MeshUp auf dem iPhone (ios/). iOS hält Verbindungen im Hintergrund
 * nicht offen; geweckt wird die App nur über APNs, und dorthin darf nur, wer einen Schlüssel des Apple-Entwicklerkontos hat.
 *
 * Wie bei FCM (fcm.js) meldet die App als Push-Adresse https://<apns-host>/apns/<Geräte-Token> (Hex); Caddy reicht /apns/* an
 * diesen Listener weiter. Wer wecken will, POSTet wie bei UnifiedPush an die Adresse (PushManager der Android-App, das Postfach
 * des Nodes über wake.js). Der Inhalt wird verworfen; TTL- und Urgency-Kopfzeilen wie bei Web Push. Der Node schickt über
 * HTTP/2 an APNs eine sichtbare Benachrichtigung ohne Inhalt und ohne Absender („Neue Nachricht“, Text aus der App über
 * loc-key) mit mutable-content – die App bzw. ihre Notification Service Extension holt dann das Postfach ab. Apple sieht das
 * Token und dass geweckt wird, keine Inhalte. Gespeichert wird nichts; Zähler und Merklisten liegen nur im Speicher.
 *
 * Anmeldung bei Apple mit einem Token (JWT, ES256) aus dem .p8-Schlüssel („Keys“ im Entwicklerkonto, Dienst APNs), der
 * Key-ID und der Team-ID; das Token wird 50 Minuten lang wiederverwendet (Apple: höchstens alle 20 Minuten neu, 60 gültig).
 *
 * Anrufe (VoIP): Für ein iPhone, das gerade nicht verbunden ist, schickt der Node selbst einen VoIP-Push (callwake.js) –
 * apns-push-type voip an das Thema <Bundle-ID>.voip, sofort (Priorität 10), nur 30 s lang zustellbar, Inhalt nur {t:"call"}:
 * kein Anrufer, keine Kennung. Die App meldet ihn sofort CallKit und verbindet sich; wer anruft, erfährt sie erst über den
 * Tunnel. Begrenzt je Token (6 je Minute) und zusammen mit den Weckrufen insgesamt.
 *
 * Antworten an den Absender – wie beim FCM-Gateway, 404 und 410 heißen „Adresse vergessen“:
 *   200  an APNs übergeben (oder eben erst ein Weckruf unterwegs)
 *   202  APNs antwortet nicht schnell genug – der Weckruf läuft weiter
 *   404  Token ungültig (Zeichen, Länge, BadDeviceToken, DeviceTokenNotForTopic)
 *   410  Token abgemeldet (Unregistered)
 *   429  zu viele Weckrufe (je Token, je Adresse, insgesamt) oder bei Apple, mit Retry-After
 *   502  sonstiger Fehler bei Apple (etwa ungültiger Schlüssel)
 *   503  kein Schlüssel hinterlegt
 */
const crypto = require('node:crypto');
const fs = require('node:fs');
const http = require('node:http');
const http2 = require('node:http2');
const tls = require('node:tls');
const { DailyQuota } = require('./directory');
const { addressBucket } = require('./relay');
const { isTrustedProxy } = require('./ws');
const { dialViaProxy } = require('./proxy');

const PATH_PREFIX = '/apns/';
/** APNs-Geräte-Token: Hex (heute 32 Byte = 64 Zeichen), Luft für längere. */
const TOKEN_PATTERN = /^[0-9a-f]{64,200}$/;
const PRODUCTION = 'https://api.push.apple.com';
const SANDBOX = 'https://api.sandbox.push.apple.com';
const DEFAULT_TOPIC = 'eu.threedns.meshup.ios';
const MAX_TTL_S = 3600;
const MINUTE_MS = 60000;
/** Das Anmelde-Token so lange wiederverwenden (Apple: 20 bis 60 Minuten). */
const JWT_REUSE_MS = 50 * MINUTE_MS;
const COALESCE_MS = 3000;
const GONE_MS = 3600 * 1000;
const RESPONSE_WAIT_MS = 4000;
const HTTP_TIMEOUT_MS = 10000;
const RELOAD_MS = MINUTE_MS;
const MAX_BODY = 64 * 1024;
const MAX_REMEMBERED = 20000;

const DEFAULT_LIMITS = { perToken: 30, perIp: 120, total: 1200, voipPerToken: 6 };
/** VoIP-Push für einen Anruf: so lange zustellbar – danach klingelt es nicht mehr (die App wartet 45 s auf Annahme). */
const VOIP_TTL_S = 30;

/** Inhalt der Benachrichtigung: kein Text vom Node – Titel und Text stehen in der App (Localizable, loc-key). */
const PAYLOAD = JSON.stringify({
  aps: { alert: { 'title-loc-key': 'WAKE_TITLE', 'loc-key': 'WAKE_BODY' }, sound: 'default', 'mutable-content': 1, 'thread-id': 'meshup' },
  t: 'wake',
});
/** Inhalt des VoIP-Pushs: nur „ein Anruf“ – wer anruft, sieht Apple nicht. */
const VOIP_PAYLOAD = JSON.stringify({ t: 'call' });

function reply(res, status, headers = {}) {
  if (res.headersSent) return;
  res.writeHead(status, { 'content-length': '0', ...headers });
  res.end();
}

/** TTL-Kopfzeile in Sekunden, höchstens eine Stunde (wie bei FCM). */
function ttlSeconds(header) {
  const n = Number(header);
  return Number.isFinite(n) && n >= 0 ? Math.min(Math.floor(n), MAX_TTL_S) : MAX_TTL_S;
}

/** Urgency (Web Push) → apns-priority: 10 sofort, 5 wenn es passt. */
function apnsPriority(urgency) {
  const u = String(urgency || '').toLowerCase();
  return u === 'high' || u === '' ? '10' : '5';
}

class Expiring {
  constructor() {
    this.map = new Map();
  }

  get(key, now) {
    const e = this.map.get(key);
    if (!e) return undefined;
    if (e.until <= now) {
      this.map.delete(key);
      return undefined;
    }
    return e.value;
  }

  set(key, value, until) {
    if (this.map.size >= MAX_REMEMBERED) this.map.delete(this.map.keys().next().value);
    this.map.set(key, { value, until });
  }

  sweep(now) {
    for (const [k, e] of this.map) if (e.until <= now) this.map.delete(k);
  }
}

class ApnsGateway {
  /**
   * @param {{keyFile?: string|null, keyPem?: string|null, teamId?: string|null, keyId?: string|null, topic?: string, sandbox?: boolean,
   *          origin?: string|null, log?: (m: string) => void, now?: () => number, limits?: object, responseWaitMs?: number,
   *          trustedProxies?: string[], exemptAddresses?: string[], proxy?: object|string|null, dial?: Function}} options
   *   keyFile bzw. keyPem: der .p8-Schlüssel (PKCS#8, EC P-256); teamId und keyId aus dem Entwicklerkonto; topic: Bundle-ID der
   *   App; sandbox: Entwicklungs-Builds (Xcode) statt TestFlight/App Store; origin: anderer APNs-Server (nur Tests, auch h2c);
   *   proxy: wie --proxy (proxy.js) – dann geht auch HTTP/2 zu Apple durch den Proxy (TLS im Tunnel), ohne Rückfall auf direkt;
   *   dial: eigener Tunnelaufbau (Tests).
   */
  constructor({
    keyFile = null,
    keyPem = null,
    teamId = null,
    keyId = null,
    topic = DEFAULT_TOPIC,
    sandbox = false,
    origin = null,
    log = () => {},
    now = () => Date.now(),
    limits = {},
    responseWaitMs = RESPONSE_WAIT_MS,
    trustedProxies = [],
    exemptAddresses = [],
    proxy = null,
    dial = dialViaProxy,
  } = {}) {
    this.proxy = proxy;
    this.dial = dial;
    this.keyFile = keyFile;
    this.keyPem = keyPem;
    this.teamId = teamId;
    this.keyId = keyId;
    this.topic = topic;
    this.origin = origin || (sandbox ? SANDBOX : PRODUCTION);
    this.log = log;
    this.now = now;
    this.responseWaitMs = responseWaitMs;
    this.trustedProxies = trustedProxies;
    this.exempt = new Set(exemptAddresses.map(addressBucket));
    this.limits = { ...DEFAULT_LIMITS, ...limits };
    this.perToken = new DailyQuota(this.limits.perToken, now, MINUTE_MS);
    this.voipPerToken = new DailyQuota(this.limits.voipPerToken, now, MINUTE_MS);
    this.perIp = new DailyQuota(this.limits.perIp, now, MINUTE_MS);
    this.total = new DailyQuota(this.limits.total, now, MINUTE_MS);
    this.gone = new Expiring();
    this.recent = new Expiring();
    this.counts = { sent: 0, failed: 0, gone: 0, limited: 0, voip: 0 };
    this.servers = [];
    this.session = null;
    this.connecting = null;
    this.jwt = null;
    this.keyCheckedAt = 0;
    this.key = null;
    this.loadKey();
    this.sweeper = setInterval(() => this.sweep(), MINUTE_MS);
    this.sweeper.unref?.();
  }

  /** Schlüssel, Team-ID und Key-ID vorhanden? Sonst antwortet jeder Weckruf 503. */
  get ready() {
    return !!(this.loadKey() && this.teamId && this.keyId);
  }

  stats() {
    return { ready: this.ready, topic: this.topic, ...this.counts };
  }

  /** Den .p8-Schlüssel laden – fehlt er, höchstens einmal je Minute erneut nachsehen (nachträglich abgelegt). */
  loadKey() {
    if (this.key) return this.key;
    const now = this.now();
    if (now - this.keyCheckedAt < RELOAD_MS && this.keyCheckedAt) return null;
    this.keyCheckedAt = now;
    try {
      const pem = this.keyPem || (this.keyFile && fs.existsSync(this.keyFile) ? fs.readFileSync(this.keyFile, 'utf8') : null);
      if (!pem) return null;
      const key = crypto.createPrivateKey(pem);
      if (key.asymmetricKeyType !== 'ec') throw new Error('kein EC-Schlüssel');
      this.key = key;
    } catch (e) {
      this.logError(`APNs-Schlüssel unlesbar: ${e.message}`);
    }
    return this.key;
  }

  /** Anmelde-Token für Apple: ES256 über {alg, kid}.{iss, iat}, 50 Minuten wiederverwendet. */
  authToken() {
    const now = this.now();
    if (this.jwt && now - this.jwt.at < JWT_REUSE_MS) return this.jwt.token;
    const header = Buffer.from(JSON.stringify({ alg: 'ES256', kid: this.keyId })).toString('base64url');
    const claims = Buffer.from(JSON.stringify({ iss: this.teamId, iat: Math.floor(now / 1000) })).toString('base64url');
    const signature = crypto.sign('sha256', Buffer.from(`${header}.${claims}`), { key: this.key, dsaEncoding: 'ieee-p1363' });
    this.jwt = { token: `${header}.${claims}.${signature.toString('base64url')}`, at: now };
    return this.jwt.token;
  }

  /** HTTP/2-Sitzung zu Apple – direkt oder, mit proxy, durch einen Tunnel (TLS mit ALPN h2 darin). */
  async connection() {
    if (this.session && !this.session.closed && !this.session.destroyed) return this.session;
    if (this.connecting) return this.connecting;
    this.connecting = this.open().finally(() => {
      this.connecting = null;
    });
    return this.connecting;
  }

  async open() {
    let options = {};
    if (this.proxy) {
      const url = new URL(this.origin);
      const port = Number(url.port) || 443;
      const raw = await this.dial(this.proxy, url.hostname, port);
      const secure = url.protocol === 'https:'
        ? tls.connect({ socket: raw, servername: url.hostname, ALPNProtocols: ['h2'] })
        : raw;
      options = { createConnection: () => secure };
    }
    const session = http2.connect(this.origin, options);
    session.on('error', () => {});
    session.on('goaway', () => session.close());
    session.setTimeout(10 * MINUTE_MS, () => session.close());
    session.unref?.();
    this.session = session;
    return session;
  }

  /**
   * Eine Benachrichtigung an APNs; liefert {status, reason?}. Ohne [voip] der Weckruf (alert, zusammengefasst unter „wake“),
   * mit [voip] ein Anruf (Thema <topic>.voip).
   */
  async send(token, { ttl, priority, voip = false }) {
    let session;
    try {
      session = await this.connection();
    } catch (e) {
      this.log(`APNs: keine Verbindung${this.proxy ? ' über den Proxy' : ''} (${e.code || e.message})`);
      return { status: 0 };
    }
    return new Promise((resolve) => {
      let done = false;
      const finish = (r) => {
        if (!done) {
          done = true;
          resolve(r);
        }
      };
      let req;
      try {
        req = session.request({
          ':method': 'POST',
          ':path': `/3/device/${token}`,
          authorization: `bearer ${this.authToken()}`,
          'apns-topic': voip ? `${this.topic}.voip` : this.topic,
          'apns-push-type': voip ? 'voip' : 'alert',
          'apns-priority': priority,
          'apns-expiration': String(Math.floor(this.now() / 1000) + ttl),
          ...(voip ? {} : { 'apns-collapse-id': 'wake' }),
          'content-type': 'application/json',
        });
      } catch {
        return finish({ status: 0 });
      }
      req.setTimeout(HTTP_TIMEOUT_MS, () => {
        req.close(http2.constants.NGHTTP2_CANCEL);
        finish({ status: 0 });
      });
      let status = 0;
      const chunks = [];
      req.on('response', (headers) => {
        status = Number(headers[':status']) || 0;
      });
      req.on('data', (c) => chunks.push(c));
      req.on('end', () => {
        let reason = null;
        try {
          reason = JSON.parse(Buffer.concat(chunks).toString() || '{}').reason || null;
        } catch {
          reason = null;
        }
        finish({ status, reason });
      });
      req.on('error', () => finish({ status: 0 }));
      req.end(voip ? VOIP_PAYLOAD : PAYLOAD);
    });
  }

  /** Antwort von Apple → Antwort an den Absender. */
  mapResult(token, r) {
    const now = this.now();
    if (r.status === 200) return { status: 200 };
    if (r.status === 410 || r.reason === 'Unregistered') {
      this.gone.set(token, 410, now + GONE_MS);
      return { status: 410 };
    }
    if (r.status === 400 && ['BadDeviceToken', 'DeviceTokenNotForTopic', 'TopicDisallowed'].includes(r.reason)) {
      this.gone.set(token, 404, now + GONE_MS);
      return { status: 404 };
    }
    if (r.status === 429) return { status: 429, retryAfter: 60 };
    if (r.status === 403 && ['ExpiredProviderToken', 'InvalidProviderToken'].includes(r.reason)) this.jwt = null;
    this.logError(`APNs antwortet ${r.status || 'nicht'}${r.reason ? ` (${r.reason})` : ''}`);
    return { status: 502 };
  }

  logError(message) {
    const now = this.now();
    if (this.lastError === message && now - this.lastErrorAt < MINUTE_MS) return;
    this.lastError = message;
    this.lastErrorAt = now;
    this.log(message);
  }

  /** Wecken – im Auftrag von [client] (Adresse für die Begrenzung; [internal]: das eigene Postfach, ohne sie). Wirft nie. */
  async wake(rawToken, { ttl = MAX_TTL_S, priority = '10', client = 'unbekannt', internal = false } = {}) {
    const token = String(rawToken || '').toLowerCase();
    if (!TOKEN_PATTERN.test(token)) return { status: 404 };
    if (!this.ready) return { status: 503 };
    const now = this.now();
    const gone = this.gone.get(token, now);
    if (gone) return { status: gone };
    const recent = this.recent.get(token, now);
    if (recent) return recent;
    const bucket = addressBucket(client);
    const quotas = [[this.perToken, token], [this.total, '*']];
    if (!internal && !this.exempt.has(bucket)) quotas.push([this.perIp, bucket]);
    for (const [quota, name] of quotas) {
      if (quota.available(name) <= 0) {
        this.counts.limited += 1;
        return { status: 429, retryAfter: quota.retryAfter(name) };
      }
    }
    for (const [quota, name] of quotas) quota.consume(name, 1);
    const promise = this.send(token, { ttl, priority }).then((r) => {
      const mapped = this.mapResult(token, r);
      if (mapped.status === 200) this.counts.sent += 1;
      else if (mapped.status === 404 || mapped.status === 410) this.counts.gone += 1;
      else this.counts.failed += 1;
      return mapped;
    });
    this.recent.set(token, promise, now + COALESCE_MS);
    return promise;
  }

  /**
   * VoIP-Push für einen Anruf an [rawToken] (callwake.js) – ohne Bündeln (jeder Anruf zählt), begrenzt je Token und insgesamt.
   * Liefert {status} wie wake(); 404/410 heißen „Token vergessen“. Wirft nie.
   */
  async voip(rawToken) {
    const token = String(rawToken || '').toLowerCase();
    if (!TOKEN_PATTERN.test(token)) return { status: 404 };
    if (!this.ready) return { status: 503 };
    const gone = this.gone.get(`voip:${token}`, this.now());
    if (gone) return { status: gone };
    const quotas = [[this.voipPerToken, token], [this.total, '*']];
    for (const [quota, name] of quotas) {
      if (quota.available(name) <= 0) {
        this.counts.limited += 1;
        return { status: 429, retryAfter: quota.retryAfter(name) };
      }
    }
    for (const [quota, name] of quotas) quota.consume(name, 1);
    const r = await this.send(token, { ttl: VOIP_TTL_S, priority: '10', voip: true });
    const mapped = this.mapResult(`voip:${token}`, r);
    if (mapped.status === 200) this.counts.voip += 1;
    else if (mapped.status === 404 || mapped.status === 410) this.counts.gone += 1;
    else this.counts.failed += 1;
    return mapped;
  }

  clientOf(req) {
    const peer = req.socket.remoteAddress || 'unbekannt';
    const real = req.headers['x-real-ip'];
    return typeof real === 'string' && isTrustedProxy(peer, this.trustedProxies) ? real : peer;
  }

  async handle(req, res) {
    let size = 0;
    req.on('data', (chunk) => {
      size += chunk.length;
      if (size > MAX_BODY) req.destroy();
    });
    req.on('error', () => {});
    let pathname;
    try {
      pathname = new URL(req.url, 'http://node').pathname;
    } catch {
      pathname = '';
    }
    if (!pathname.startsWith(PATH_PREFIX)) return reply(res, 404);
    if (req.method !== 'POST') return reply(res, 405, { allow: 'POST' });
    const work = this.wake(pathname.slice(PATH_PREFIX.length), {
      ttl: ttlSeconds(req.headers.ttl),
      priority: apnsPriority(req.headers.urgency),
      client: this.clientOf(req),
    });
    let timer;
    const late = new Promise((resolve) => {
      timer = setTimeout(() => resolve({ status: 202 }), this.responseWaitMs);
      timer.unref?.();
    });
    const result = await Promise.race([work, late]).catch(() => ({ status: 502 }));
    clearTimeout(timer);
    reply(res, result.status, result.retryAfter ? { 'retry-after': String(result.retryAfter) } : {});
  }

  async listen(port, host = '127.0.0.1') {
    const server = http.createServer((req, res) => {
      this.handle(req, res).catch(() => reply(res, 502));
    });
    server.headersTimeout = 10000;
    server.requestTimeout = 15000;
    await new Promise((resolve, reject) => {
      server.once('error', reject);
      server.listen({ port, host }, () => {
        server.off('error', reject);
        resolve();
      });
    });
    // Danach bleibt ein Handler: ein späterer Fehler am Listener darf den Node nicht beenden (wie fcm.js).
    server.on('error', (e) => this.log(`APNs-Listener: ${e.code || e.message}`));
    this.servers.push(server);
    return server.address().port;
  }

  sweep() {
    const now = this.now();
    this.perToken.sweep();
    this.voipPerToken.sweep();
    this.perIp.sweep();
    this.total.sweep();
    this.gone.sweep(now);
    this.recent.sweep(now);
  }

  close() {
    clearInterval(this.sweeper);
    for (const s of this.servers) {
      s.close();
      s.closeAllConnections?.();
    }
    this.session?.close();
  }
}

module.exports = { ApnsGateway, TOKEN_PATTERN, PAYLOAD, VOIP_PAYLOAD, VOIP_TTL_S, ttlSeconds, apnsPriority, DEFAULT_TOPIC };
