'use strict';

/**
 * Weckrufe per Firebase Cloud Messaging (FCM) – der Ausweg für Handys ohne UnifiedPush-Verteiler (ntfy).
 *
 * Die App meldet mit FCM als eigene Push-Adresse https://mesh-node1.3xd.eu/fcm/<FCM-Token>; Caddy reicht
 * /fcm/* an diesen Listener weiter (Standard 127.0.0.1:47482, siehe deploy/meshup-fcm.caddy). Wer einen
 * schlafenden Kontakt wecken will, POSTet wie bei UnifiedPush an die Adresse (PushManager in der App,
 * wake.js am Computer). Der Inhalt wird verworfen; TTL- und Urgency-Kopfzeilen wie bei Web Push. Der Node
 * schickt daraufhin über FCM HTTP v1 eine reine Daten-Nachricht {t: "wake"} mit hoher Android-Priorität,
 * ohne notification-Teil. Google sieht nur das Token und dass geweckt wird – keine Inhalte, keine
 * Absender. Gespeichert wird nichts; Zähler und Merklisten liegen nur im Speicher.
 *
 * Anmeldung bei Google mit dem Dienstkonto-Schlüssel aus der Firebase-Konsole (JSON): JWT mit RS256 aus
 * node:crypto, Token-Endpunkt aus der JSON (token_uri), Zugriffstoken bis kurz vor Ablauf gemerkt.
 *
 * Antworten an den Absender – 404 und 410 heißen „Adresse vergessen“ (siehe PushManager.post):
 *   200  an FCM übergeben (oder eben erst ein Weckruf unterwegs)
 *   202  FCM antwortet nicht schnell genug – der Weckruf läuft weiter
 *   404  Token ungültig (Zeichen, Länge, INVALID_ARGUMENT, SENDER_ID_MISMATCH)
 *   410  Token abgemeldet (UNREGISTERED)
 *   429  zu viele Weckrufe (je Token, je Adresse, insgesamt) oder FCM-Kontingent erschöpft, mit Retry-After
 *   502  sonstiger Fehler bei Google
 *   503  kein Dienstkonto hinterlegt
 */
const crypto = require('node:crypto');
const fs = require('node:fs');
const http = require('node:http');
const { DailyQuota } = require('./directory');
const { addressBucket } = require('./relay');
const { isTrustedProxy } = require('./ws');

const SCOPE = 'https://www.googleapis.com/auth/firebase.messaging';
const FCM_BASE = 'https://fcm.googleapis.com';
const PATH_PREFIX = '/fcm/';
/** FCM-Tokens: Base64url mit Doppelpunkt (heute ~150–200 Zeichen); Luft für längere. */
const TOKEN_PATTERN = /^[A-Za-z0-9_:.-]{20,1024}$/;
const MAX_TTL_S = 3600;
const MINUTE_MS = 60000;
/** Zugriffstoken so lange vor Ablauf erneuern. */
const RENEW_BEFORE_MS = 5 * MINUTE_MS;
/** Eben erst geweckt: kein zweiter Weckruf an dasselbe Token (Gruppen, mehrere Absender). */
const COALESCE_MS = 3000;
/** Abgemeldete bzw. ungültige Tokens so lange gleich beantworten, ohne Google zu fragen. */
const GONE_MS = 3600 * 1000;
const MAX_REMEMBERED = 20000;
/** So lange auf Google warten, bevor der Absender schon 202 bekommt. */
const RESPONSE_WAIT_MS = 4000;
const HTTP_TIMEOUT_MS = 10000;
/** Fehlt das Dienstkonto, höchstens so oft wieder nachsehen (Datei nachträglich abgelegt). */
const RELOAD_MS = MINUTE_MS;
const MAX_BODY = 64 * 1024;

const DEFAULT_LIMITS = {
  perToken: 30, // Weckrufe je Token und Minute (ein klingelnder Anruf weckt alle 5 s, dazu Nachrichten)
  perIp: 120, // Anfragen je Adresse (IPv6: /64) und Minute – eine Gruppe mit vielen Mitgliedern passt
  total: 1200, // alle zusammen je Minute – schont das Kontingent bei Google
};

const b64url = (data) => Buffer.from(data).toString('base64url');

/** Dienstkonto aus der JSON der Firebase-Konsole prüfen; wirft mit lesbarer Meldung. */
function parseServiceAccount(text) {
  const j = JSON.parse(text);
  for (const field of ['project_id', 'private_key', 'client_email']) {
    if (typeof j[field] !== 'string' || !j[field]) throw new Error(`Feld ${field} fehlt`);
  }
  if (j.type && j.type !== 'service_account') throw new Error(`kein Dienstkonto (type: ${j.type})`);
  return {
    projectId: j.project_id,
    clientEmail: j.client_email,
    keyId: typeof j.private_key_id === 'string' ? j.private_key_id : null,
    key: crypto.createPrivateKey(j.private_key),
    tokenUri: typeof j.token_uri === 'string' && j.token_uri ? j.token_uri : 'https://oauth2.googleapis.com/token',
  };
}

/** TTL-Kopfzeile (Sekunden) auf 0 … 1 h begrenzen; fehlt sie, gilt 1 h. */
function ttlSeconds(header) {
  const n = Number.parseInt(header, 10);
  if (!Number.isFinite(n) || n < 0) return MAX_TTL_S;
  return Math.min(n, MAX_TTL_S);
}

/** Urgency (RFC 8030) → Android-Priorität: „high“ und ohne Angabe HIGH (Wecken ist eilig), sonst NORMAL. */
function androidPriority(header) {
  const u = String(header || '').trim().toLowerCase();
  return !u || u === 'high' ? 'HIGH' : 'NORMAL';
}

/** Merkliste mit Ablauf und Obergrenze (älteste fliegen zuerst). */
class Expiring {
  constructor(max = MAX_REMEMBERED) {
    this.max = max;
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
    this.map.delete(key);
    this.map.set(key, { value, until });
    if (this.map.size > this.max) this.map.delete(this.map.keys().next().value);
  }

  sweep(now) {
    for (const [k, e] of this.map) if (e.until <= now) this.map.delete(k);
  }
}

class FcmGateway {
  /**
   * @param {{credentialsFile?: string|null, credentials?: string|null, fetch?: typeof fetch, now?: () => number,
   *          log?: (msg: string) => void, limits?: object, fcmBase?: string, responseWaitMs?: number}} options
   *   credentialsFile: Pfad zur Dienstkonto-JSON (fehlt sie, antwortet der Endpunkt 503); credentials: dieselbe
   *   JSON als Text (Tests); fcmBase: Adresse der FCM-API (Tests). exemptAddresses: Absenderadressen (IPv6 je /64), für die
   *   die Grenze je Adresse (perIp) nicht gilt – etwa ein Bridge-Gateway mit Mandanten (--exempt-addresses; Standard keine).
   *   Die Grenzen je Token und insgesamt bleiben.
   */
  constructor({
    credentialsFile = null,
    credentials = null,
    fetch = globalThis.fetch,
    now = () => Date.now(),
    log = () => {},
    limits = {},
    fcmBase = FCM_BASE,
    responseWaitMs = RESPONSE_WAIT_MS,
    trustedProxies = [],
    exemptAddresses = [],
  } = {}) {
    this.credentialsFile = credentialsFile;
    this.credentialsText = credentials;
    this.fetch = fetch;
    this.now = now;
    this.log = log;
    this.limits = { ...DEFAULT_LIMITS, ...limits };
    this.fcmBase = fcmBase.replace(/\/+$/, '');
    this.responseWaitMs = responseWaitMs;
    // Außer localhost: Adressen, deren X-Real-IP gilt (--trusted-proxies, Caddy auf einem anderen Rechner).
    this.trustedProxies = [...trustedProxies];
    this.exempt = new Set(exemptAddresses.map((a) => addressBucket(String(a).trim())).filter((a) => a !== 'unbekannt'));
    this.account = null;
    this.loadedAt = -Infinity;
    this.missingLogged = false;
    this.access = null; // {token, renewAt}
    this.accessPending = null;
    this.perToken = new DailyQuota(this.limits.perToken, now, MINUTE_MS);
    this.perIp = new DailyQuota(this.limits.perIp, now, MINUTE_MS);
    this.total = new DailyQuota(this.limits.total, now, MINUTE_MS);
    this.gone = new Expiring(); // Token → 404 bzw. 410
    this.recent = new Expiring(); // Token → zuletzt erfolgreich geweckt
    this.inflight = new Map(); // Token → Promise<Ergebnis>
    this.counts = { sent: 0, failed: 0, limited: 0, invalid: 0 };
    this.servers = [];
    this.sweeper = setInterval(() => this.sweep(), MINUTE_MS);
    this.sweeper.unref?.();
  }

  /** Dienstkonto geladen? (lädt bei Bedarf nach) */
  get ready() {
    return this.serviceAccount() !== null;
  }

  stats() {
    return { ready: this.account !== null, ...this.counts };
  }

  /**
   * Das Dienstkonto, gelesen beim ersten Bedarf. Fehlt es, meldet das Log das einmal; danach wird höchstens
   * jede Minute erneut nachgesehen – so lässt sich die Datei auch nachträglich ablegen.
   */
  serviceAccount() {
    if (this.account) return this.account;
    const now = this.now();
    if (now - this.loadedAt < RELOAD_MS) return null;
    this.loadedAt = now;
    let text = this.credentialsText;
    if (text == null && this.credentialsFile) {
      try {
        text = fs.readFileSync(this.credentialsFile, 'utf8');
      } catch (e) {
        if (!this.missingLogged) {
          this.missingLogged = true;
          this.log(`FCM: kein Dienstkonto (${this.credentialsFile}: ${e.code || e.message}) – Weckrufe per FCM antworten 503`);
        }
        return null;
      }
    }
    if (text == null) {
      if (!this.missingLogged) {
        this.missingLogged = true;
        this.log('FCM: kein Dienstkonto angegeben – Weckrufe per FCM antworten 503');
      }
      return null;
    }
    try {
      this.account = parseServiceAccount(text);
      this.log(`FCM: Dienstkonto für Projekt ${this.account.projectId} geladen`);
      return this.account;
    } catch (e) {
      if (!this.missingLogged) {
        this.missingLogged = true;
        this.log(`FCM: Dienstkonto unbrauchbar (${e.message}) – Weckrufe per FCM antworten 503`);
      }
      return null;
    }
  }

  // ---------------------------------------------------------------- Anmeldung bei Google (OAuth 2.0)

  /** JWT für den Token-Endpunkt, signiert mit RS256 (RSASSA-PKCS1-v1_5 mit SHA-256). */
  assertion(account) {
    const iat = Math.floor(this.now() / 1000);
    const header = { alg: 'RS256', typ: 'JWT', ...(account.keyId ? { kid: account.keyId } : {}) };
    const claims = { iss: account.clientEmail, scope: SCOPE, aud: account.tokenUri, iat, exp: iat + 3600 };
    const unsigned = `${b64url(JSON.stringify(header))}.${b64url(JSON.stringify(claims))}`;
    const signature = crypto.sign('sha256', Buffer.from(unsigned), account.key);
    return `${unsigned}.${signature.toString('base64url')}`;
  }

  /** Zugriffstoken – gemerkt bis kurz vor Ablauf; gleichzeitige Anfragen teilen sich einen Abruf. */
  async accessToken(account) {
    if (this.access && this.now() < this.access.renewAt) return this.access.token;
    if (!this.accessPending) {
      this.accessPending = this.fetchAccessToken(account).finally(() => {
        this.accessPending = null;
      });
    }
    return this.accessPending;
  }

  async fetchAccessToken(account) {
    const body = new URLSearchParams({
      grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer',
      assertion: this.assertion(account),
    });
    const r = await this.fetch(account.tokenUri, {
      method: 'POST',
      headers: { 'content-type': 'application/x-www-form-urlencoded' },
      body: body.toString(),
      signal: AbortSignal.timeout(HTTP_TIMEOUT_MS),
    });
    const j = await r.json().catch(() => ({}));
    if (!r.ok || typeof j.access_token !== 'string') {
      throw new Error(`Token-Endpunkt: HTTP ${r.status}${j.error ? ` ${j.error}` : ''}`);
    }
    const lifetime = (Number(j.expires_in) > 0 ? Number(j.expires_in) : 3600) * 1000;
    this.access = { token: j.access_token, renewAt: this.now() + Math.max(0, lifetime - RENEW_BEFORE_MS) };
    return this.access.token;
  }

  // ---------------------------------------------------------------- Senden

  /**
   * Weckruf an ein Token: {status, retryAfter?} für den Absender. Abgelaufene Zugriffstokens (401) werden
   * einmal erneuert.
   */
  async send(account, token, { ttl, priority }) {
    const message = {
      message: {
        token,
        data: { t: 'wake' },
        // Mehrere Weckrufe für ein Gerät, das gerade nicht erreichbar ist, fallen zu einem zusammen.
        android: { priority, ttl: `${ttl}s`, collapse_key: 'wake' },
      },
    };
    const url = `${this.fcmBase}/v1/projects/${encodeURIComponent(account.projectId)}/messages:send`;
    for (let attempt = 0; attempt < 2; attempt++) {
      let access;
      try {
        access = await this.accessToken(account);
      } catch (e) {
        this.logError(`FCM: Anmeldung bei Google fehlgeschlagen (${e.message})`);
        return { status: 502 };
      }
      let r;
      try {
        r = await this.fetch(url, {
          method: 'POST',
          headers: { authorization: `Bearer ${access}`, 'content-type': 'application/json; charset=utf-8' },
          body: JSON.stringify(message),
          signal: AbortSignal.timeout(HTTP_TIMEOUT_MS),
        });
      } catch (e) {
        this.logError(`FCM nicht erreichbar: ${e.message}`);
        return { status: 502 };
      }
      if (r.ok) {
        await r.arrayBuffer().catch(() => null);
        return { status: 200 };
      }
      const j = await r.json().catch(() => ({}));
      if (r.status === 401 && attempt === 0) {
        this.access = null; // Zugriffstoken abgelaufen oder widerrufen: neu holen, einmal wiederholen
        continue;
      }
      return this.mapError(r, j);
    }
    return { status: 502 };
  }

  /** FCM-Fehler (HTTP v1) → Antwort an den Absender. */
  mapError(r, j) {
    const details = Array.isArray(j?.error?.details) ? j.error.details : [];
    const code = details.map((d) => d && d.errorCode).find((c) => typeof c === 'string') || j?.error?.status || '';
    switch (code) {
      case 'UNREGISTERED':
        return { status: 410 };
      case 'INVALID_ARGUMENT': // die Nachricht ist fest – ungültig kann nur das Token sein
      case 'SENDER_ID_MISMATCH': // Token eines anderen Firebase-Projekts
        return { status: 404 };
      case 'QUOTA_EXCEEDED':
      case 'RESOURCE_EXHAUSTED':
        return { status: 429, retryAfter: retryAfterOf(r) ?? 60 };
      default:
        if (r.status === 404) return { status: 410 };
        if (r.status === 429) return { status: 429, retryAfter: retryAfterOf(r) ?? 60 };
        this.logError(`FCM antwortet ${r.status}${code ? ` ${code}` : ''}`);
        return { status: 502 };
    }
  }

  /** Fehler von Google höchstens einmal je Minute und Art ins Log (keine Tokens). */
  logError(message) {
    const now = this.now();
    this.lastErrors ??= new Map();
    if ((this.lastErrors.get(message) ?? -Infinity) > now - MINUTE_MS) return;
    this.lastErrors.set(message, now);
    this.log(message);
  }

  /**
   * Ein Weckruf, wie ihn der HTTP-Endpunkt bekommt: {status, retryAfter?}. [client] ist der Eimer der
   * Absenderadresse (IPv6 je /64); internal: Weckruf des Postfachs auf diesem Node (wake.js) – ohne Grenze je Adresse.
   */
  async wake(rawToken, { ttl = MAX_TTL_S, priority = 'HIGH', client = 'unbekannt', internal = false } = {}) {
    const now = this.now();
    if (!internal && !this.exempt.has(client)) {
      if (this.perIp.available(client) <= 0) return this.limited(this.perIp.retryAfter(client));
      this.perIp.consume(client, 1);
    }
    if (typeof rawToken !== 'string' || !TOKEN_PATTERN.test(rawToken)) {
      this.counts.invalid += 1;
      return { status: 404 };
    }
    const token = rawToken;
    const gone = this.gone.get(token, now);
    if (gone) return { status: gone };
    const account = this.serviceAccount();
    if (!account) return { status: 503 };
    // Läuft schon einer oder ging eben erst einer raus: kein zweiter.
    const running = this.inflight.get(token);
    if (running) return running;
    if (this.recent.get(token, now)) return { status: 200 };
    if (this.perToken.available(token) <= 0) return this.limited(this.perToken.retryAfter(token));
    if (this.total.available('*') <= 0) return this.limited(this.total.retryAfter('*'));
    this.perToken.consume(token, 1);
    this.total.consume('*', 1);
    const promise = this.send(account, token, { ttl, priority }).then((result) => {
      const at = this.now();
      if (result.status === 200) {
        this.counts.sent += 1;
        this.recent.set(token, true, at + COALESCE_MS);
      } else {
        this.counts.failed += 1;
        if (result.status === 404 || result.status === 410) this.gone.set(token, result.status, at + GONE_MS);
      }
      return result;
    });
    this.inflight.set(token, promise);
    promise.finally(() => this.inflight.delete(token)).catch(() => {});
    return promise;
  }

  limited(retryAfter) {
    this.counts.limited += 1;
    return { status: 429, retryAfter };
  }

  // ---------------------------------------------------------------- HTTP

  /** Absenderadresse: hinter Caddy (localhost bzw. --trusted-proxies) aus X-Real-IP bzw. X-Forwarded-For. */
  clientOf(req) {
    const peer = req.socket.remoteAddress || '';
    if (isTrustedProxy(peer, this.trustedProxies)) {
      const real = req.headers['x-real-ip'];
      if (typeof real === 'string' && real.trim()) return addressBucket(real.trim());
      const forwarded = req.headers['x-forwarded-for'];
      if (typeof forwarded === 'string' && forwarded.trim()) return addressBucket(forwarded.split(',').pop().trim());
    }
    return addressBucket(peer);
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
    let token;
    try {
      token = decodeURIComponent(pathname.slice(PATH_PREFIX.length));
    } catch {
      token = null;
    }
    const work = this.wake(token, {
      ttl: ttlSeconds(req.headers.ttl),
      priority: androidPriority(req.headers.urgency),
      client: this.clientOf(req),
    });
    // Antwortet Google nicht flott, bekommt der Absender schon 202 – der Weckruf läuft weiter.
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
    server.keepAliveTimeout = 5000;
    server.maxHeadersCount = 64;
    await new Promise((resolve, reject) => {
      server.once('error', reject);
      server.listen({ port, host }, () => {
        server.off('error', reject);
        resolve();
      });
    });
    // Fehler beim Annehmen (etwa keine freien Dateinummern mehr) beenden sonst den ganzen Prozess.
    server.on('error', (e) => this.logError(`FCM: Fehler am Listener (${e.code || e.message})`));
    this.servers.push(server);
    return server.address().port;
  }

  sweep() {
    const now = this.now();
    this.perToken.sweep();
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
  }
}

const TEXTS = {
  200: 'ok',
  202: 'unterwegs',
  404: 'unbekannt',
  405: 'nur POST',
  410: 'abgemeldet',
  429: 'zu viele Weckrufe',
  502: 'FCM-Fehler',
  503: 'FCM nicht eingerichtet',
};

function reply(res, status, headers = {}) {
  if (res.headersSent) return;
  res.writeHead(status, { 'content-type': 'text/plain; charset=utf-8', 'cache-control': 'no-store', ...headers });
  res.end(`${TEXTS[status] || ''}\n`);
}

function retryAfterOf(r) {
  const n = Number.parseInt(r.headers?.get?.('retry-after') ?? '', 10);
  return Number.isFinite(n) && n > 0 ? n : null;
}

module.exports = { FcmGateway, parseServiceAccount, ttlSeconds, androidPriority, TOKEN_PATTERN, SCOPE, DEFAULT_LIMITS };
