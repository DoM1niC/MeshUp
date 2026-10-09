'use strict';

/**
 * 3DNS Analytics – serverseitige Reichweitenmessung der Landingpage (wie dom1nic.eu, lib/analytics.js dort).
 *
 * Nach jeder ausgelieferten Seite meldet der Server den Aufruf an 3DNS Analytics (Matomo-kompatibel, matomo.php) –
 * ohne Skript, Cookie oder Speicherzugriff beim Besucher; im Browser ändert sich nichts. Mit ANALYTICS_TOKEN
 * (= ANALYTICS_SERVER_TOKEN von 3DNS Analytics) gehen IP und Browser des Besuchers mit (cip/ua); 3DNS Analytics
 * speichert die IP nur gekürzt. Ohne Token ist die Messung aus – sonst stammten alle Aufrufe scheinbar von diesem Server.
 *
 * Gemeldet werden nur Seiten (HTML) auf den Hosts aus ANALYTICS_HOSTS mit Status 200, 304 oder 404 – nicht MeshUp im
 * Browser (/web/), keine Bilder, Stile oder Skripte. Nicht gemeldet: Do Not Track und Global Privacy Control, Vorabladen
 * (Prefetch/Prerender), eigene Werkzeuge (User-Agent „MeshUp…“, etwa die Linkvorschau der App). Bots erkennt 3DNS
 * Analytics selbst. Die Seite wartet nie auf die Meldung (höchstens 20 gleichzeitig, Zeitlimit 5 s).
 *
 * Umgebung: ANALYTICS_TOKEN, ANALYTICS_SITE_ID (100), ANALYTICS_URL (https://analytics.3dns.eu/), ANALYTICS_HOSTS
 * (meshup.3xd.eu), TRUST_PROXY (Adressen des Reverse-Proxys, dem X-Real-IP bzw. X-Forwarded-For geglaubt wird).
 */
const fs = require('node:fs');

const TIMEOUT_MS = 5000;
const MAX_INFLIGHT = 20;
const OWN_TOOLS = /^meshup/i;
const PREFETCH = /prefetch|prerender|preview/i;
const TITLE_BYTES = 8192;

/** Konfiguration aus der Umgebung (bzw. aus Tests); null = Messung aus. */
function config(env = process.env) {
  const token = env.ANALYTICS_TOKEN || '';
  const url = env.ANALYTICS_URL || 'https://analytics.3dns.eu/';
  const siteId = String(env.ANALYTICS_SITE_ID || '100');
  if (!token || !/^https?:\/\/[^/?#]+\/$/.test(url) || !/^\d+$/.test(siteId)) return null;
  const list = (v) => String(v || '').split(',').map((s) => s.trim().toLowerCase()).filter(Boolean);
  return {
    token,
    endpoint: `${url}matomo.php`,
    siteId,
    hosts: list(env.ANALYTICS_HOSTS || 'meshup.3xd.eu'),
    trustProxy: list(env.TRUST_PROXY).map(normalizeIp),
  };
}

/** IPv4 in IPv6 (::ffff:1.2.3.4) wie IPv4. */
function normalizeIp(ip) {
  const s = String(ip || '').trim().toLowerCase();
  return s.startsWith('::ffff:') && s.includes('.') ? s.slice(7) : s;
}

/** Referrer ohne Parameter und Fragment (Datensparsamkeit); nur http(s). */
function referrerWithoutQuery(value) {
  if (typeof value !== 'string' || !value) return '';
  try {
    const u = new URL(value);
    return /^https?:$/.test(u.protocol) ? `${u.origin}${u.pathname}` : '';
  } catch {
    return '';
  }
}

const header = (req, name) => {
  const v = req.headers[name];
  return typeof v === 'string' ? v : '';
};

/**
 * IP des Besuchers: Kommt die Anfrage vom vertrauten Reverse-Proxy, dessen X-Real-IP (bzw. die erste Adresse aus
 * X-Forwarded-For), sonst die Gegenstelle. null = Weiterleitungs-Header von einem nicht vertrauten Absender – dann wäre
 * die Adresse die des Proxys, also lieber nicht melden.
 */
function clientIp(req, trustProxy) {
  const remote = normalizeIp(req.socket && req.socket.remoteAddress);
  const realIp = header(req, 'x-real-ip').trim();
  const forwarded = header(req, 'x-forwarded-for').split(',')[0].trim();
  if (trustProxy.includes(remote)) return normalizeIp(realIp || forwarded || remote);
  if (realIp || forwarded) return null;
  return remote || null;
}

/** Seitentitel aus dem <title> der Datei (zwischengespeichert je Pfad und Änderungszeit). */
function createTitles() {
  const cache = new Map();
  return function titleOf(file) {
    if (!file || !file.path || !file.stat) return '';
    const key = `${file.path}|${file.stat.mtimeMs}`;
    if (cache.has(key)) return cache.get(key);
    let title = '';
    try {
      const fd = fs.openSync(file.path, 'r');
      try {
        const buf = Buffer.alloc(TITLE_BYTES);
        const n = fs.readSync(fd, buf, 0, TITLE_BYTES, 0);
        const m = /<title[^>]*>([^<]*)<\/title>/i.exec(buf.toString('utf8', 0, n));
        if (m) title = decodeEntities(m[1]).replace(/\s+/g, ' ').trim();
      } finally {
        fs.closeSync(fd);
      }
    } catch {
      title = '';
    }
    if (cache.size > 64) cache.delete(cache.keys().next().value);
    cache.set(key, title);
    return title;
  };
}

function decodeEntities(s) {
  return s
    .replace(/&#(\d+);/g, (_, n) => String.fromCodePoint(Number(n)))
    .replace(/&#x([0-9a-f]+);/gi, (_, n) => String.fromCodePoint(parseInt(n, 16)))
    .replace(/&quot;/g, '"')
    .replace(/&#39;|&apos;/g, "'")
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&nbsp;/g, ' ')
    .replace(/&amp;/g, '&');
}

/**
 * Melder für den Seiten-Server. options.send ersetzt das Senden (Tests), options.env die Umgebung, options.log
 * nimmt Warnungen.
 */
function createAnalytics(options = {}) {
  const cfg = config(options.env || process.env);
  const log = options.log || ((line) => console.warn(line));
  const titleOf = createTitles();
  const warned = new Set();
  let inflight = 0;
  let lastErrorLog = 0;

  const warnOnce = (key, line) => {
    if (warned.has(key)) return;
    warned.add(key);
    log(line);
  };

  const send =
    options.send ||
    ((endpoint, params) => {
      if (inflight >= MAX_INFLIGHT) return;
      inflight++;
      fetch(endpoint, {
        method: 'POST',
        body: params,
        redirect: 'error',
        headers: { 'user-agent': 'meshup.3xd.eu (Server-Tracking)' },
        signal: AbortSignal.timeout(TIMEOUT_MS),
      })
        .then((res) => {
          res.body?.cancel().catch(() => {});
          if (!res.ok) throw new Error(`HTTP ${res.status}`);
        })
        .catch((err) => {
          if (Date.now() - lastErrorLog < 60_000) return;
          lastErrorLog = Date.now();
          log(`3DNS Analytics: Meldung fehlgeschlagen (${err.message})`);
        })
        .finally(() => {
          inflight--;
        });
    });

  /**
   * Meldet einen Seitenaufruf, falls zulässig. ctx vom Seiten-Server: status, path (roh, ohne Parameter), file
   * ({path, stat} der ausgelieferten Datei). Wirft nie.
   */
  function track(req, ctx) {
    try {
      if (!cfg || req.method !== 'GET') return;
      const status = ctx.status;
      if (status !== 200 && status !== 304 && status !== 404) return;
      const file = ctx.file;
      if (!file || !/\.html$/i.test(file.path)) return;
      const rawPath = ctx.path || '/';
      if (rawPath === '/web' || rawPath.startsWith('/web/')) return; // MeshUp im Browser ist keine Seite der Landingpage
      const host = header(req, 'host').toLowerCase().replace(/:\d+$/, '');
      if (!cfg.hosts.includes(host)) return;
      if (header(req, 'dnt') === '1' || header(req, 'sec-gpc') === '1') return;
      if (PREFETCH.test(`${header(req, 'sec-purpose')} ${header(req, 'purpose')} ${header(req, 'x-purpose')} ${header(req, 'x-moz')}`)) return;
      const ua = header(req, 'user-agent');
      if (!ua || OWN_TOOLS.test(ua)) return;
      const ip = clientIp(req, cfg.trustProxy);
      if (!ip) {
        warnOnce('proxy', `3DNS Analytics: Anfrage über nicht vertrauten Proxy (${normalizeIp(req.socket && req.socket.remoteAddress)}) – TRUST_PROXY setzen, bis dahin keine Meldungen.`);
        return;
      }
      const pageUrl = `https://${host}${req.url || '/'}`;
      const referrer = referrerWithoutQuery(header(req, 'referer'));
      // 404 wie bei Matomo gruppiert: "404/URL = …/From = …"
      const title = status === 404 ? `404/URL = ${encodeURIComponent(pageUrl)}/From = ${encodeURIComponent(referrer)}` : titleOf(file);
      const params = new URLSearchParams({
        idsite: cfg.siteId,
        rec: '1',
        apiv: '1',
        send_image: '0',
        url: pageUrl,
        action_name: title.slice(0, 500),
        token_auth: cfg.token,
        cip: ip,
        ua: ua.slice(0, 1024),
        lang: header(req, 'accept-language').slice(0, 200),
      });
      if (referrer) params.set('urlref', referrer);
      send(cfg.endpoint, params);
    } catch {
      /* Statistik darf nie eine Antwort stören */
    }
  }

  return { track, enabled: !!cfg };
}

module.exports = { createAnalytics, config, clientIp, referrerWithoutQuery, normalizeIp };
