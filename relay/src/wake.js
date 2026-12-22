'use strict';

/**
 * Weckrufe im Auftrag eines Teilnehmers – für MeshUp im Browser. Schläft das Handy (Push-Modus), weckt es
 * der Computer per POST an seine Push-Adresse (desktop/src/main/wake.js). Ein Browser darf das nicht ohne
 * Weiteres: Die Seite unter https://meshup.3xd.eu/web/ erlaubt per Content-Security-Policy nur Verbindungen
 * zum eigenen Mesh-Node, und Push-Server antworten selten mit CORS. Darum bittet der Browser über seine
 * Steuerverbindung den Node: {t: "wake", push, ref} → {t: "woken", ref, status, retryAfter?}.
 *
 * Damit der Node kein offener Weiterleiter für beliebige POSTs wird, weckt er nur Adressen auf erlaubten
 * Rechnern (--wake-hosts, z. B. der ntfy-Server push-gateway.messenger.3dns.eu und ntfy.sh) und seine eigenen
 * FCM-Adressen https://<--fcm-hosts>/fcm/<Token> – die direkt über das FCM-Gateway im selben Prozess (fcm.js),
 * ohne Umweg über Caddy. Nur https, ohne Zugangsdaten in der Adresse, ohne Weiterleitungen. Der Inhalt ist
 * wie in der App „wake“ mit TTL 60 und Urgency high – der Push-Server sieht nichts außer dem Weckruf.
 *
 * status: sent (zugestellt bzw. an FCM übergeben), pending (Push-Server antwortet nicht schnell genug, läuft
 * weiter), gone (Adresse ungültig oder abgemeldet – vergessen), limited (zu viele, mit retryAfter in s),
 * not-allowed (Rechner nicht erlaubt), invalid (keine gültige Adresse), failed (sonstiger Fehler).
 *
 * Begrenzt (nur im Speicher): je Teilnehmer 12, je Push-Adresse 6 und je Absenderadresse 120 Weckrufe pro Minute, 600
 * insgesamt; das Postfach (internal) hat einen eigenen Topf, damit niemand den anderen das Wecken abgräbt. Dieselbe
 * Adresse binnen 3 s noch einmal (zwei Tabs, zwei Browser) bekommt das Ergebnis des ersten. Gespeichert und
 * protokolliert wird nichts.
 */
const { DailyQuota } = require('./directory');
const { addressBucket } = require('./relay');

const MINUTE_MS = 60000;
const COALESCE_MS = 3000;
const TIMEOUT_MS = 5000;
const MAX_URL = 512;
const FCM_PATH = /^\/fcm\/([A-Za-z0-9_:.-]{20,1024})$/;
/** APNs-Adressen dieses Nodes (apns.js): https://<--apns-hosts>/apns/<Geräte-Token in Hex>. */
const APNS_PATH = /^\/apns\/([0-9a-fA-F]{64,200})$/;
const WAKE_BODY = Buffer.from('wake');

const DEFAULT_LIMITS = {
  perClient: 12, // je Teilnehmer (Schlüssel) und Minute
  perUrl: 6, // je Push-Adresse und Minute
  perAddress: 120, // je Absenderadresse (IPv6: /64) und Minute – neue Schlüssel kosten nichts
  total: 600, // alle zusammen je Minute
  internal: 600, // Weckrufe des eigenen Postfachs je Minute
};

/** Rechnernamen klein, ohne Punkt am Ende; leere und ungültige fallen weg. */
function hostList(list) {
  return [...new Set((list || []).map((h) => String(h).trim().toLowerCase().replace(/\.$/, '')).filter((h) => /^[a-z0-9.-]+(:\d+)?$/.test(h)))];
}

class WakeProxy {
  /**
   * @param {{hosts?: string[], fcmHosts?: string[], fcm?: {wake: Function}|null, fetch?: typeof fetch,
   *          now?: () => number, limits?: object, timeoutMs?: number, insecure?: boolean}} options
   *   hosts: Rechner, an deren Push-Adressen geweckt werden darf; fcmHosts: Namen, unter denen dieser Node seine
   *   FCM-Adressen ausgibt (fcm: das FCM-Gateway); insecure: auch http:// (nur Tests).
   */
  constructor({ hosts = [], fcmHosts = [], fcm = null, apnsHosts = [], apns = null, fetch = globalThis.fetch, now = () => Date.now(), limits = {}, timeoutMs = TIMEOUT_MS, insecure = false, exemptAddresses = [] } = {}) {
    this.hosts = hostList(hosts);
    this.fcmHosts = fcm ? hostList(fcmHosts) : [];
    this.fcm = fcm;
    // APNs (iPhone): Adressen unter diesen Namen gehen direkt an das APNs-Gateway im selben Prozess.
    this.apnsHosts = apns ? hostList(apnsHosts) : [];
    this.apns = apns;
    this.fetch = fetch;
    this.now = now;
    this.timeoutMs = timeoutMs;
    this.insecure = insecure;
    this.limits = { ...DEFAULT_LIMITS, ...limits };
    this.perClient = new DailyQuota(this.limits.perClient, now, MINUTE_MS);
    this.perUrl = new DailyQuota(this.limits.perUrl, now, MINUTE_MS);
    this.perAddress = new DailyQuota(this.limits.perAddress, now, MINUTE_MS);
    this.exempt = new Set(exemptAddresses.map((a) => addressBucket(String(a).trim())).filter((a) => a !== 'unbekannt'));
    this.total = new DailyQuota(this.limits.total, now, MINUTE_MS);
    this.internal = new DailyQuota(this.limits.internal, now, MINUTE_MS);
    /** Adresse → {at, promise} des letzten Weckrufs (gegen doppelte binnen COALESCE_MS). */
    this.recent = new Map();
    this.counts = { sent: 0, failed: 0, refused: 0 };
    /** Davon direkt an Push-Server (nicht über FCM – die zählt das FCM-Gateway selbst); für die Statistik. */
    this.httpSent = 0;
  }

  /** Kann dieser Node überhaupt wecken? */
  get enabled() {
    return this.hosts.length > 0 || this.fcmHosts.length > 0 || this.apnsHosts.length > 0;
  }

  /** Für die Handshake-Nachricht 2: an welche Rechner geweckt werden darf. */
  info() {
    // apns: unter welchem Namen die iOS-App ihre Push-Adresse bildet (https://<name>/apns/<Token>); ältere Apps überlesen es.
    return {
      hosts: [...new Set([...this.hosts, ...this.fcmHosts, ...this.apnsHosts])],
      ...(this.apnsHosts.length ? { apns: this.apnsHosts } : {}),
    };
  }

  stats() {
    return { ...this.counts };
  }

  /** {url, host, fcmToken} oder {status} (invalid/not-allowed). */
  check(push) {
    if (typeof push !== 'string' || push.length > MAX_URL) return { status: 'invalid' };
    let u;
    try {
      u = new URL(push);
    } catch {
      return { status: 'invalid' };
    }
    const scheme = u.protocol === 'https:' || (this.insecure && u.protocol === 'http:');
    if (!scheme || u.username || u.password || u.hash) return { status: 'invalid' };
    const host = u.port ? `${u.hostname.toLowerCase()}:${u.port}` : u.hostname.toLowerCase();
    const apns = this.apnsHosts.includes(host) ? APNS_PATH.exec(u.pathname) : null;
    if (apns && !u.search) return { url: u.toString(), host, fcmToken: null, apnsToken: apns[1].toLowerCase() };
    const fcm = this.fcmHosts.includes(host) ? FCM_PATH.exec(u.pathname) : null;
    if (fcm && !u.search) {
      let token;
      try {
        token = decodeURIComponent(fcm[1]);
      } catch {
        return { status: 'invalid' };
      }
      return { url: u.toString(), host, fcmToken: token };
    }
    if (!this.hosts.includes(host)) return { status: 'not-allowed' };
    return { url: u.toString(), host, fcmToken: null };
  }

  /**
   * Weckt die Push-Adresse push im Auftrag von client (Schlüssel bzw. Adresse für die Begrenzung). internal: das Postfach
   * dieses Nodes – ohne Grenzen je Absenderadresse, mit eigenem Topf. Wirft nie.
   * @returns {Promise<{status: string, retryAfter?: number}>}
   */
  async wake(push, { client = 'unbekannt', address = 'unbekannt', internal = false } = {}) {
    const target = this.check(push);
    if (target.status) {
      this.counts.refused += 1;
      return { status: target.status };
    }
    const now = this.now();
    const last = this.recent.get(target.url);
    if (last && now - last.at < COALESCE_MS) return last.promise;
    const quotas = [[this.perClient, client], [this.perUrl, target.url], [internal ? this.internal : this.total, '*']];
    if (!internal && !this.exempt.has(address)) quotas.push([this.perAddress, address]);
    for (const [quota, name] of quotas) {
      if (quota.available(name) <= 0) return { status: 'limited', retryAfter: quota.retryAfter(name) };
    }
    for (const [quota, name] of quotas) quota.consume(name, 1);
    const via = target.apnsToken
      ? this.viaGateway(this.apns, target.apnsToken, address, internal)
      : target.fcmToken
        ? this.viaGateway(this.fcm, target.fcmToken, address, internal)
        : this.viaHttp(target.url);
    const promise = via.then(
      (r) => {
        if (r.status === 'sent' || r.status === 'pending') {
          this.counts.sent += 1;
          if (!target.fcmToken && !target.apnsToken) this.httpSent += 1;
        } else this.counts.failed += 1;
        return r;
      },
      () => {
        this.counts.failed += 1;
        return { status: 'failed' };
      },
    );
    this.recent.set(target.url, { at: now, promise });
    if (this.recent.size > 5000) this.sweep();
    return promise;
  }

  /** Über ein Gateway im selben Prozess (FCM bzw. APNs) – beide antworten mit HTTP-Status wie ihr Listener. */
  async viaGateway(gateway, token, address, internal) {
    let timer;
    const late = new Promise((resolve) => {
      timer = setTimeout(() => resolve({ status: 202 }), this.timeoutMs);
      timer.unref?.();
    });
    const options = gateway === this.apns ? { ttl: 60, priority: '10', client: address, internal } : { ttl: 60, priority: 'HIGH', client: address, internal };
    const r = await Promise.race([gateway.wake(token, options), late]).finally(() => clearTimeout(timer));
    return mapStatus(r.status, r.retryAfter);
  }

  async viaHttp(url) {
    let response;
    try {
      response = await this.fetch(url, {
        method: 'POST',
        headers: { 'Content-Type': 'application/octet-stream', TTL: '60', Urgency: 'high' },
        body: WAKE_BODY,
        redirect: 'manual',
        signal: AbortSignal.timeout(this.timeoutMs),
      });
    } catch (e) {
      return { status: e?.name === 'TimeoutError' ? 'pending' : 'failed' };
    }
    const retry = Number(response.headers?.get?.('retry-after'));
    return mapStatus(response.status, Number.isFinite(retry) && retry > 0 ? retry : undefined);
  }

  sweep() {
    const now = this.now();
    for (const [url, r] of this.recent) if (now - r.at >= COALESCE_MS) this.recent.delete(url);
    this.perClient.sweep();
    this.perUrl.sweep();
    this.perAddress.sweep();
    this.total.sweep();
    this.internal.sweep();
  }
}

/** HTTP-Status des Push-Servers bzw. des FCM-Gateways → status für den Browser. */
function mapStatus(status, retryAfter) {
  if (status === 202) return { status: 'pending' };
  if (status >= 200 && status < 300) return { status: 'sent' };
  if (status === 404 || status === 410) return { status: 'gone' };
  if (status === 429) return { status: 'limited', ...(retryAfter ? { retryAfter } : {}) };
  return { status: 'failed' };
}

module.exports = { WakeProxy, mapStatus, hostList };
