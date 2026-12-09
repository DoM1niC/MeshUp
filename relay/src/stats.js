'use strict';

/**
 * Öffentliche Statistik eines Mesh-Nodes – nur Zähler, keine Adressen, Schlüssel oder Kontakte.
 *
 * Erfasst werden Anmeldungen (Steuerverbindungen nach dem Handshake), aufgebaute Tunnel, die durch Tunnel
 * weitergereichten Bytes, nachgeschlagene Verzeichnis-Kennungen, Weckrufe und – mit Postfach – abgelegte und abgeholte
 * Umschläge – je Stunde (48 h), je Tag (90 Tage) und insgesamt – sowie Höchststände gleichzeitig verbundener Geräte. Vom
 * Postfach nur Gesamtwerte (Umschläge darin, belegter Platz), nie einzelne Postfächer, Kennungen oder Größen. Verschiedene Geräte je Tag
 * zählt der Node über eine Kurzform des Schlüssels mit einem Zufallswert, der jeden Tag neu gezogen wird;
 * beides bleibt im Arbeitsspeicher, gespeichert (stats.json im Datenordner) wird nur die Anzahl.
 *
 * StatsServer (--stats-port, davor Caddy): /stats als HTML-Seite ohne Skripte, /stats.json für Maschinen.
 * Die öffentlichen Werte entstehen nur einmal je Viertelstunde, und „jetzt“ ist der Höchststand der letzten
 * vollen Viertelstunde – so lässt sich an der Seite nicht minutengenau ablesen, wann ein Gerät kommt oder geht.
 */
const crypto = require('node:crypto');
const fs = require('node:fs');
const http = require('node:http');

const MINUTE_MS = 60000;
const HOUR_MS = 60 * MINUTE_MS;
const WINDOW_MS = 15 * MINUTE_MS;
const KEEP_HOURS = 48;
const KEEP_DAYS = 90;
const SHOW_HOURS = 24;
const SHOW_DAYS = 30;
const COUNTERS = ['logins', 'tunnels', 'bytes', 'lookups', 'wakes', 'deposits', 'pickups'];
const HOUR_FIELDS = ['peak', 'browser', 'logins', 'tunnels', 'bytes'];
const DAY_FIELDS = ['devices', 'peak', 'logins', 'tunnels', 'bytes', 'lookups', 'wakes', 'deposits', 'pickups'];
const FEATURES = ['directory', 'browser', 'wake', 'fcm', 'mailbox'];

const count = (v) => (Number.isFinite(v) && v > 0 ? Math.floor(v) : 0);

function hourStart(ms) {
  const d = new Date(ms);
  d.setMinutes(0, 0, 0);
  return d.getTime();
}

function dayStart(ms) {
  const d = new Date(ms);
  d.setHours(0, 0, 0, 0);
  return d.getTime();
}

function windowStart(ms) {
  const h = hourStart(ms);
  return h + Math.floor((ms - h) / WINDOW_MS) * WINDOW_MS;
}

/** Gespeicherte Stunden bzw. Tage: nur Einträge mit Zeit, nur bekannte Felder, aufsteigend, ohne Doppelte. */
function cleanBuckets(list, fields, keep) {
  if (!Array.isArray(list)) return [];
  const byTime = new Map();
  for (const e of list) {
    if (!e || !Number.isFinite(e.t) || e.t <= 0) continue;
    const out = { t: e.t };
    for (const f of fields) out[f] = count(e[f]);
    byTime.set(e.t, out);
  }
  return [...byTime.values()].sort((a, b) => a.t - b.t).slice(-keep);
}

class NodeStats {
  /**
   * @param {{name?: string, file?: string|null, now?: () => number, features?: string[], log?: (m: string) => void,
   *          source?: () => {devices?: number, browser?: number, tunnels?: number, directory?: number|null,
   *                           mailbox?: {items: number, bytes: number}},
   *          keys?: () => Iterable<string>, wakes?: () => number, memory?: () => number, timeZone?: string}} options
   *   file: stats.json (ohne: nur im Speicher); source: was gerade ist (Relay); keys: Schlüssel der verbundenen
   *   Geräte (nur für die Zahl verschiedener Geräte beim Tageswechsel); wakes: bisher gesendete Weckrufe (wächst nur);
   *   features: directory, browser, wake, fcm, mailbox.
   */
  constructor({
    name = 'mesh-node',
    file = null,
    now = () => Date.now(),
    features = [],
    log = () => {},
    source = () => ({}),
    keys = () => [],
    wakes = () => 0,
    memory = () => process.memoryUsage.rss(),
    timeZone = Intl.DateTimeFormat().resolvedOptions().timeZone,
  } = {}) {
    this.name = String(name);
    this.file = file;
    this.now = now;
    this.features = FEATURES.filter((f) => features.includes(f));
    this.log = log;
    this.source = source;
    this.keys = keys;
    this.wakes = wakes;
    this.memory = memory;
    this.timeZone = timeZone || 'UTC';
    this.started = now();
    this.since = this.started;
    this.totals = Object.fromEntries(COUNTERS.map((k) => [k, 0]));
    this.record = { peak: 0, at: 0 };
    this.hours = [];
    this.days = [];
    /** {t: Tag, salt, keys: Set<Kurzform>} – nie gespeichert. */
    this.seen = null;
    /** Weitergereichte Bytes seit dem letzten Verbuchen (relayed kommt je Datenstück, verbucht wird je Minute). */
    this.bytes = 0;
    this.lastWakes = null;
    this.window = null;
    this.published = null;
    this.cache = null;
    this.savedWindow = null;
    this.saveFailed = false;
    this.timer = null;
  }

  load() {
    if (!this.file) return;
    let data;
    try {
      data = JSON.parse(fs.readFileSync(this.file, 'utf8'));
    } catch (e) {
      if (e.code !== 'ENOENT') this.log(`Statistik nicht lesbar (${e.message}) – beginnt neu`);
      return;
    }
    if (!data || data.v !== 1) return;
    if (Number.isFinite(data.since) && data.since > 0 && data.since <= this.started) this.since = data.since;
    for (const k of COUNTERS) this.totals[k] = count(data.totals?.[k]);
    if (data.record && Number.isFinite(data.record.at)) this.record = { peak: count(data.record.peak), at: data.record.at };
    this.hours = cleanBuckets(data.hours, HOUR_FIELDS, KEEP_HOURS);
    this.days = cleanBuckets(data.days, DAY_FIELDS, KEEP_DAYS);
  }

  save() {
    if (!this.file) return;
    this.flush(this.now());
    const data = { v: 1, since: this.since, totals: this.totals, record: this.record, hours: this.hours, days: this.days };
    const tmp = `${this.file}.tmp`;
    try {
      fs.writeFileSync(tmp, JSON.stringify(data), { mode: 0o600 });
      fs.renameSync(tmp, this.file);
      this.saveFailed = false;
    } catch (e) {
      if (!this.saveFailed) this.log(`Statistik nicht gespeichert: ${e.message}`);
      this.saveFailed = true;
    }
  }

  /** Jede Minute verbuchen und Höchststände nachziehen; je Viertelstunde speichern. */
  start() {
    this.lastWakes = count(this.wakes());
    this.sample();
    this.timer = setInterval(() => this.sample(), MINUTE_MS);
    this.timer.unref?.();
  }

  close() {
    clearInterval(this.timer);
    this.timer = null;
    this.save();
  }

  sample() {
    const now = this.now();
    this.flush(now);
    this.mark(null, now);
    this.observe(now);
    if (this.window.t !== this.savedWindow) {
      this.savedWindow = this.window.t;
      this.save();
    }
  }

  // ---------- Ereignisse (vom Relay) ----------

  /** Ein Gerät hat sich angemeldet; key nur für „verschiedene Geräte heute“. */
  login(key) {
    const now = this.now();
    this.add(now, 'logins', 1);
    this.mark(key, now);
    this.observe(now);
  }

  /** Ein Tunnel steht (beide Datenverbindungen da). */
  tunnel() {
    const now = this.now();
    this.add(now, 'tunnels', 1);
    this.observe(now);
  }

  /** Durch einen Tunnel weitergereichte Bytes. */
  relayed(n) {
    this.bytes += count(n);
  }

  /** Im Verzeichnis nachgeschlagene Kennungen. */
  lookups(n) {
    if (count(n)) this.add(this.now(), 'lookups', count(n));
  }

  /** Im Postfach abgelegte Umschläge – zieht auch den Höchststand der Viertelstunde nach. */
  deposited(n) {
    if (!count(n)) return;
    const now = this.now();
    this.add(now, 'deposits', count(n));
    this.observe(now);
  }

  /** Aus dem Postfach abgeholte (und damit gelöschte) Umschläge. */
  pickedUp(n) {
    if (count(n)) this.add(this.now(), 'pickups', count(n));
  }

  // ---------- intern ----------

  snapshot() {
    let s = {};
    try {
      s = this.source() || {};
    } catch {
      // bleibt leer
    }
    return {
      devices: count(s.devices),
      browser: count(s.browser),
      tunnels: count(s.tunnels),
      directory: Number.isFinite(s.directory) ? count(s.directory) : null,
      mailbox: count(s.mailbox?.items),
      mailboxBytes: count(s.mailbox?.bytes),
    };
  }

  hour(now) {
    const t = hourStart(now);
    let h = this.hours[this.hours.length - 1];
    if (h && t <= h.t) return h;
    const s = this.snapshot();
    h = { t, peak: s.devices, browser: s.browser, logins: 0, tunnels: 0, bytes: 0 };
    this.hours.push(h);
    if (this.hours.length > KEEP_HOURS) this.hours.splice(0, this.hours.length - KEEP_HOURS);
    return h;
  }

  day(now) {
    const t = dayStart(now);
    let d = this.days[this.days.length - 1];
    if (d && t <= d.t) return d;
    d = { t, devices: 0, peak: this.snapshot().devices, logins: 0, tunnels: 0, bytes: 0, lookups: 0, wakes: 0, deposits: 0, pickups: 0 };
    this.days.push(d);
    if (this.days.length > KEEP_DAYS) this.days.splice(0, this.days.length - KEEP_DAYS);
    return d;
  }

  add(now, field, n) {
    if (!n) return;
    this.totals[field] += n;
    const day = this.day(now);
    day[field] += n;
    if (HOUR_FIELDS.includes(field)) this.hour(now)[field] += n;
  }

  /** Aufgelaufene Bytes und neue Weckrufe verbuchen. */
  flush(now) {
    const bytes = this.bytes;
    this.bytes = 0;
    this.add(now, 'bytes', bytes);
    const wakes = count(this.wakes());
    if (this.lastWakes != null && wakes > this.lastWakes) this.add(now, 'wakes', wakes - this.lastWakes);
    this.lastWakes = wakes;
  }

  /** Verschiedene Geräte heute; beim Tageswechsel zählen die gerade verbundenen gleich mit. */
  mark(key, now) {
    const day = this.day(now);
    if (!this.seen || this.seen.t !== day.t) {
      this.seen = { t: day.t, salt: crypto.randomBytes(16), keys: new Set() };
      try {
        for (const k of this.keys()) this.seen.keys.add(this.short(k));
      } catch {
        // ohne Liste: zählen nur Anmeldungen
      }
    }
    if (key != null) this.seen.keys.add(this.short(key));
    day.devices = Math.max(day.devices, this.seen.keys.size);
  }

  short(key) {
    return crypto.createHmac('sha256', this.seen.salt).update(String(key)).digest().subarray(0, 8).toString('base64');
  }

  /** Höchststände der Viertelstunde, der Stunde, des Tages und insgesamt nachziehen. */
  observe(now) {
    const s = this.snapshot();
    const t = windowStart(now);
    if (!this.window || t > this.window.t) {
      if (this.window) this.published = { ...this.window };
      this.window = { t, peak: s.devices, browser: s.browser, tunnels: s.tunnels, mailbox: s.mailbox, mailboxBytes: s.mailboxBytes };
    }
    const w = this.window;
    w.peak = Math.max(w.peak, s.devices);
    w.browser = Math.max(w.browser, s.browser);
    w.tunnels = Math.max(w.tunnels, s.tunnels);
    // Postfach: Höchststand der Viertelstunde wie bei den Geräten – nicht minutengenau.
    w.mailbox = Math.max(w.mailbox, s.mailbox);
    w.mailboxBytes = Math.max(w.mailboxBytes, s.mailboxBytes);
    const hour = this.hour(now);
    hour.peak = Math.max(hour.peak, s.devices);
    hour.browser = Math.max(hour.browser, s.browser);
    const day = this.day(now);
    day.peak = Math.max(day.peak, s.devices);
    if (s.devices > this.record.peak) this.record = { peak: s.devices, at: now };
  }

  /** Öffentliche Werte – neu gebildet höchstens einmal je Viertelstunde. */
  view() {
    const now = this.now();
    this.observe(now);
    if (this.cache && this.cache.t === this.window.t) return this.cache.view;
    this.flush(now);
    const s = this.snapshot();
    const current = this.published || this.window;
    const curHour = hourStart(now);
    const hoursByTime = new Map(this.hours.map((h) => [h.t, h]));
    const hours = [];
    for (let i = SHOW_HOURS - 1; i >= 0; i -= 1) {
      const t = hourStart(curHour - i * HOUR_MS);
      const h = hoursByTime.get(t) || {};
      hours.push({ t: new Date(t).toISOString(), peak: count(h.peak), logins: count(h.logins), tunnels: count(h.tunnels), bytes: count(h.bytes) });
    }
    const daysByTime = new Map(this.days.map((d) => [d.t, d]));
    const today = new Date(dayStart(now));
    const days = [];
    for (let i = SHOW_DAYS - 1; i >= 0; i -= 1) {
      const t = new Date(today.getFullYear(), today.getMonth(), today.getDate() - i).getTime();
      const d = daysByTime.get(t) || {};
      days.push({ t: localDate(t), devices: count(d.devices), peak: count(d.peak), tunnels: count(d.tunnels), bytes: count(d.bytes), deposits: count(d.deposits), pickups: count(d.pickups) });
    }
    const td = daysByTime.get(today.getTime()) || {};
    let memory = null;
    try {
      memory = count(this.memory());
    } catch {
      // bleibt leer
    }
    const view = {
      name: this.name,
      updated: new Date(now).toISOString(),
      next: new Date(this.window.t + WINDOW_MS).toISOString(),
      timeZone: this.timeZone,
      since: new Date(this.since).toISOString(),
      running: new Date(this.started).toISOString(),
      features: [...this.features],
      now: { devices: current.peak, browser: current.browser, tunnels: current.tunnels },
      directory: this.features.includes('directory') ? s.directory : null,
      mailbox: this.features.includes('mailbox') ? { items: count(current.mailbox), bytes: count(current.mailboxBytes) } : null,
      memory,
      today: {
        devices: count(td.devices),
        peak: count(td.peak),
        logins: count(td.logins),
        tunnels: count(td.tunnels),
        bytes: count(td.bytes),
        deposits: count(td.deposits),
        pickups: count(td.pickups),
      },
      totals: { ...this.totals },
      record: this.record.at ? { devices: this.record.peak, at: new Date(this.record.at).toISOString() } : null,
      hours,
      days,
    };
    this.cache = { t: this.window.t, view, pages: new Map() };
    return view;
  }

  /** HTML-Seite zu view(), je Sprache einmal je Viertelstunde gebaut. */
  page(lang) {
    const view = this.view();
    let html = this.cache.pages.get(lang);
    if (!html) {
      html = renderPage(view, lang, this.now());
      this.cache.pages.set(lang, html);
    }
    return html;
  }
}

/** YYYY-MM-DD in der Zeitzone des Nodes. */
function localDate(ms) {
  const d = new Date(ms);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

// ---------- Seite ----------

const TEXT = {
  de: {
    locale: 'de-DE',
    title: 'Statistik',
    intro: 'Öffentliche Statistik dieses Mesh-Nodes. Der Node vermittelt Verbindungen zwischen MeshUp-Geräten, die sich nicht direkt über WLAN oder Bluetooth erreichen; darin läuft die Ende-zu-Ende-verschlüsselte Verbindung der Geräte.',
    privacy: 'Erfasst werden nur Zählerstände – keine IP-Adressen, keine Schlüssel, keine Kontakte, keine Inhalte. Verschiedene Geräte je Tag zählt der Node mit einem täglich neuen Zufallswert, der nie gespeichert wird. Vom Postfach zeigt die Seite nur Gesamtwerte, keine einzelnen Postfächer.',
    updated: 'Stand',
    every: 'neu alle 15 Minuten',
    now: 'Gerade verbunden',
    nowHint: 'Höchststand der letzten Viertelstunde',
    browser: (n) => `davon ${n} im Browser`,
    tunnelsNow: 'Offene Tunnel',
    tunnelsHint: 'Verbindungen zwischen zwei Geräten',
    devicesToday: 'Geräte heute',
    devicesTodayHint: (n) => `verschiedene · höchstens ${n} gleichzeitig`,
    bytesToday: 'Heute weitergereicht',
    bytesTodayHint: (n, raw) => (raw === 1 ? 'in einem Tunnel' : `in ${n} Tunneln`),
    mailboxNow: 'Im Postfach',
    mailboxHint: (size, stored, picked) => `${size} · heute ${stored} abgelegt, ${picked} abgeholt`,
    hours: 'Letzte 24 Stunden',
    days: 'Letzte 30 Tage',
    chartPeak: 'Verbundene Geräte (Höchststand je Stunde)',
    chartTunnels: 'Aufgebaute Tunnel je Stunde',
    chartDevices: 'Verschiedene Geräte je Tag',
    chartBytes: 'Weitergereichte Daten je Tag',
    total: 'Insgesamt',
    totalSince: (d) => `seit ${d}`,
    logins: 'Anmeldungen',
    tunnels: 'Tunnel',
    bytes: 'Weitergereichte Daten',
    lookups: 'Verzeichnis-Abfragen',
    wakes: 'Weckrufe',
    deposits: 'Im Postfach abgelegt',
    pickups: 'Aus dem Postfach abgeholt',
    record: 'Höchststand gleichzeitig',
    node: 'Node',
    running: 'Läuft seit',
    memory: 'Arbeitsspeicher',
    directory: 'Einträge im Verzeichnis',
    features: 'Angebote',
    feature: { directory: 'Verzeichnis „Kontakte finden“', browser: 'MeshUp im Browser', wake: 'Weckrufe für den Browser', fcm: 'Weckrufe per FCM', mailbox: 'Postfach für Nachrichten' },
    none: '—',
    noData: 'noch keine Daten',
    max: 'Höchstwert',
    times: (tz) => `Zeiten: ${tz}`,
    other: { lang: 'en', label: 'English' },
    about: 'Was ist MeshUp?',
    machine: 'Als JSON',
  },
  en: {
    locale: 'en-GB',
    title: 'Statistics',
    intro: 'Public statistics of this mesh node. The node connects MeshUp devices that cannot reach each other directly over Wi-Fi or Bluetooth; the devices’ end-to-end encrypted connection runs inside.',
    privacy: 'Only counters are recorded – no IP addresses, no keys, no contacts, no content. Distinct devices per day are counted with a random value that changes daily and is never stored. For the mailbox, the page only shows totals, never individual mailboxes.',
    updated: 'As of',
    every: 'refreshed every 15 minutes',
    now: 'Connected now',
    nowHint: 'peak of the last quarter hour',
    browser: (n) => `${n} of them in a browser`,
    tunnelsNow: 'Open tunnels',
    tunnelsHint: 'connections between two devices',
    devicesToday: 'Devices today',
    devicesTodayHint: (n) => `distinct · at most ${n} at once`,
    bytesToday: 'Relayed today',
    bytesTodayHint: (n, raw) => (raw === 1 ? 'in one tunnel' : `in ${n} tunnels`),
    mailboxNow: 'In the mailbox',
    mailboxHint: (size, stored, picked) => `${size} · today ${stored} left, ${picked} picked up`,
    hours: 'Last 24 hours',
    days: 'Last 30 days',
    chartPeak: 'Connected devices (peak per hour)',
    chartTunnels: 'Tunnels opened per hour',
    chartDevices: 'Distinct devices per day',
    chartBytes: 'Data relayed per day',
    total: 'Total',
    totalSince: (d) => `since ${d}`,
    logins: 'Logins',
    tunnels: 'Tunnels',
    bytes: 'Data relayed',
    lookups: 'Directory lookups',
    wakes: 'Wake-ups',
    deposits: 'Left in the mailbox',
    pickups: 'Picked up from the mailbox',
    record: 'Peak at once',
    node: 'Node',
    running: 'Running since',
    memory: 'Memory',
    directory: 'Directory entries',
    features: 'Services',
    feature: { directory: 'Directory “Find contacts”', browser: 'MeshUp in the browser', wake: 'Wake-ups for the browser', fcm: 'Wake-ups via FCM', mailbox: 'Mailbox for messages' },
    none: '—',
    noData: 'no data yet',
    max: 'Maximum',
    times: (tz) => `Times: ${tz}`,
    other: { lang: 'de', label: 'Deutsch' },
    about: 'What is MeshUp?',
    machine: 'As JSON',
  },
};

function escapeHtml(s) {
  return String(s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);
}

function formatBytes(n, locale) {
  const units = ['B', 'kB', 'MB', 'GB', 'TB', 'PB'];
  let v = count(n);
  let i = 0;
  while (v >= 1000 && i < units.length - 1) {
    v /= 1000;
    i += 1;
  }
  const digits = i === 0 || v >= 100 ? 0 : 1;
  return `${new Intl.NumberFormat(locale, { maximumFractionDigits: digits }).format(v)} ${units[i]}`;
}

/** Säulendiagramm ohne Skript: Säulen als SVG (je mit Tooltip), Beschriftung als HTML – verzerrt nicht auf schmalen Bildschirmen. */
function barChart(items, { label, value, format, tick, caption, noData, max: maxText }) {
  const W = 720;
  const H = 120;
  const gap = 3;
  const values = items.map(value);
  const max = Math.max(0, ...values);
  const slot = W / Math.max(1, items.length);
  const bars = items
    .map((item, i) => {
      const v = values[i];
      const h = max ? Math.max(v ? 2 : 0, (H * v) / max) : 0;
      const x = (i * slot + gap / 2).toFixed(1);
      const w = (slot - gap).toFixed(1);
      return (
        `<g><title>${escapeHtml(`${label(item)}: ${format(v)}`)}</title>` +
        `<rect class="hit" x="${x}" y="0" width="${w}" height="${H}"/>` +
        `<rect class="bar" x="${x}" y="${(H - h).toFixed(1)}" width="${w}" height="${h.toFixed(1)}"/></g>`
      );
    })
    .join('');
  const ticks = items.map((item, i) => `<span>${escapeHtml(tick(item, i) || '')}</span>`).join('');
  const summary = max ? `${maxText}: ${format(max)}` : noData;
  return (
    `<figure class="chart"><figcaption>${escapeHtml(caption)}<span>${escapeHtml(summary)}</span></figcaption>` +
    `<svg viewBox="0 0 ${W} ${H}" preserveAspectRatio="none" role="img" aria-label="${escapeHtml(`${caption} – ${summary}`)}">` +
    `<line class="grid" x1="0" x2="${W}" y1="0.5" y2="0.5" vector-effect="non-scaling-stroke"/>` +
    `<line class="axis" x1="0" x2="${W}" y1="${H - 0.5}" y2="${H - 0.5}" vector-effect="non-scaling-stroke"/>${bars}</svg>` +
    `<div class="ticks" style="grid-template-columns:repeat(${items.length},1fr)" aria-hidden="true">${ticks}</div></figure>`
  );
}

/** Die Seite zu einem view(); lang: de oder en. */
function renderPage(view, lang = 'de', now = Date.now()) {
  const L = TEXT[lang] || TEXT.de;
  const locale = L.locale;
  const tz = view.timeZone;
  const num = (n) => (n == null ? L.none : new Intl.NumberFormat(locale).format(n));
  const bytes = (n) => formatBytes(n, locale);
  const dateTime = (iso) => new Intl.DateTimeFormat(locale, { dateStyle: 'medium', timeStyle: 'short', timeZone: tz }).format(new Date(iso));
  const date = (iso) => new Intl.DateTimeFormat(locale, { dateStyle: 'medium', timeZone: tz }).format(new Date(iso));
  const time = (iso) => new Intl.DateTimeFormat(locale, { hour: '2-digit', minute: '2-digit', timeZone: tz }).format(new Date(iso));
  // Nur die Zahl („08“, nicht „08 Uhr“) – die Achse ist schmal.
  const hourOf = (iso) =>
    new Intl.DateTimeFormat(locale, { hour: '2-digit', hourCycle: 'h23', timeZone: tz }).formatToParts(new Date(iso)).find((p) => p.type === 'hour')?.value ?? '';
  const dayLabel = (ymd) => {
    const [y, m, d] = ymd.split('-').map(Number);
    return new Intl.DateTimeFormat(locale, { day: '2-digit', month: '2-digit', timeZone: 'UTC' }).format(Date.UTC(y, m - 1, d));
  };
  const dayLong = (ymd) => {
    const [y, m, d] = ymd.split('-').map(Number);
    return new Intl.DateTimeFormat(locale, { weekday: 'short', day: 'numeric', month: 'short', timeZone: 'UTC' }).format(Date.UTC(y, m - 1, d));
  };
  const hourRange = (h) => `${time(h.t)}–${time(new Date(Date.parse(h.t) + HOUR_MS).toISOString())}`;
  const lastHour = view.hours.length - 1;
  const lastDay = view.days.length - 1;
  const charts = [
    `<h2>${escapeHtml(L.hours)}</h2>`,
    barChart(view.hours, { caption: L.chartPeak, label: hourRange, value: (h) => h.peak, format: num, tick: (h, i) => (i % 6 === 0 || i === lastHour ? hourOf(h.t) : ''), noData: L.noData, max: L.max }),
    barChart(view.hours, { caption: L.chartTunnels, label: hourRange, value: (h) => h.tunnels, format: num, tick: (h, i) => (i % 6 === 0 || i === lastHour ? hourOf(h.t) : ''), noData: L.noData, max: L.max }),
    `<h2>${escapeHtml(L.days)}</h2>`,
    barChart(view.days, { caption: L.chartDevices, label: (d) => dayLong(d.t), value: (d) => d.devices, format: num, tick: (d, i) => ((lastDay - i) % 7 === 0 ? dayLabel(d.t) : ''), noData: L.noData, max: L.max }),
    barChart(view.days, { caption: L.chartBytes, label: (d) => dayLong(d.t), value: (d) => d.bytes, format: bytes, tick: (d, i) => ((lastDay - i) % 7 === 0 ? dayLabel(d.t) : ''), noData: L.noData, max: L.max }),
  ].join('\n');
  const card = (title, value, hint) =>
    `<div class="card"><div class="label">${escapeHtml(title)}</div><div class="value">${escapeHtml(value)}</div>${hint ? `<div class="hint">${escapeHtml(hint)}</div>` : ''}</div>`;
  const cards = [
    card(L.now, num(view.now.devices), view.features.includes('browser') && view.now.browser ? `${L.browser(num(view.now.browser))} · ${L.nowHint}` : L.nowHint),
    card(L.tunnelsNow, num(view.now.tunnels), L.tunnelsHint),
    card(L.devicesToday, num(view.today.devices), L.devicesTodayHint(num(view.today.peak))),
    card(L.bytesToday, bytes(view.today.bytes), L.bytesTodayHint(num(view.today.tunnels), view.today.tunnels)),
    ...(view.mailbox ? [card(L.mailboxNow, num(view.mailbox.items), L.mailboxHint(bytes(view.mailbox.bytes), num(view.today.deposits), num(view.today.pickups)))] : []),
  ].join('');
  const row = (k, v) => `<tr><th scope="row">${escapeHtml(k)}</th><td>${escapeHtml(v)}</td></tr>`;
  const totals = [
    row(L.logins, num(view.totals.logins)),
    row(L.tunnels, num(view.totals.tunnels)),
    row(L.bytes, bytes(view.totals.bytes)),
    ...(view.features.includes('directory') ? [row(L.lookups, num(view.totals.lookups))] : []),
    ...(view.features.includes('wake') || view.features.includes('fcm') ? [row(L.wakes, num(view.totals.wakes))] : []),
    ...(view.features.includes('mailbox') ? [row(L.deposits, num(view.totals.deposits)), row(L.pickups, num(view.totals.pickups))] : []),
    ...(view.record ? [row(L.record, `${num(view.record.devices)} (${date(view.record.at)})`)] : []),
  ].join('');
  const node = [
    row(L.running, dateTime(view.running)),
    ...(view.memory ? [row(L.memory, bytes(view.memory))] : []),
    ...(view.directory != null ? [row(L.directory, num(view.directory))] : []),
    ...(view.features.length ? [row(L.features, view.features.map((f) => L.feature[f]).join(' · '))] : []),
  ].join('');
  const refresh = Math.max(60, Math.ceil((Date.parse(view.next) - now) / 1000) + 30);
  const name = escapeHtml(view.name);
  return `<!doctype html>
<html lang="${lang}">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta http-equiv="refresh" content="${refresh}">
<meta name="robots" content="noindex">
<meta name="color-scheme" content="light dark">
<title>${name} · ${escapeHtml(L.title)}</title>
<style>
:root{--bg:#f3f7fb;--surface:#fff;--text:#111b21;--muted:#4b5b66;--border:#d9e2ea;--accent:#0078d4;--accent-text:#0063b1;--accent-soft:#e6f2ff}
@media (prefers-color-scheme:dark){:root{--bg:#0b141a;--surface:#111b21;--text:#e9edef;--muted:#a3b0b8;--border:#25313a;--accent:#4da6ff;--accent-text:#80bfff;--accent-soft:#0e2a44}}
*{box-sizing:border-box}
body{margin:0;background:var(--bg);color:var(--text);font:16px/1.5 system-ui,-apple-system,"Segoe UI",Roboto,sans-serif}
main{max-width:860px;margin:0 auto;padding:24px 16px 40px}
header{display:flex;align-items:baseline;justify-content:space-between;gap:12px;flex-wrap:wrap}
h1{font-size:1.6rem;margin:0}
h1 small{display:block;font-size:.85rem;font-weight:500;color:var(--accent-text);letter-spacing:.02em}
h2{font-size:1.1rem;margin:28px 0 8px}
p{margin:8px 0;color:var(--muted)}
a{color:var(--accent-text)}
.stamp{font-size:.9rem;color:var(--muted)}
.cards{display:grid;grid-template-columns:repeat(auto-fit,minmax(170px,1fr));gap:12px;margin:20px 0 8px}
.card,.chart,table{background:var(--surface);border:1px solid var(--border);border-radius:16px}
.card{padding:14px 16px}
.label{font-size:.85rem;color:var(--muted)}
.value{font-size:1.8rem;font-weight:650;line-height:1.2;margin-top:2px;font-variant-numeric:tabular-nums}
.hint{font-size:.8rem;color:var(--muted)}
.chart{margin:0 0 12px;padding:12px 14px 8px}
.chart figcaption{font-size:.9rem;font-weight:600;margin-bottom:8px;display:flex;justify-content:space-between;gap:12px;flex-wrap:wrap}
.chart figcaption span{font-weight:400;color:var(--muted);font-size:.8rem}
.chart svg{display:block;width:100%;height:120px}
.bar{fill:var(--accent)}
.hit{fill:transparent}
g:hover .bar{fill:var(--accent-text)}
.axis{stroke:var(--border)}
.grid{stroke:var(--border);stroke-dasharray:3 4}
.ticks{display:grid;margin-top:4px;font-size:.72rem;color:var(--muted);font-variant-numeric:tabular-nums}
.ticks span{display:flex;justify-content:center;white-space:nowrap;min-width:0}
table{width:100%;border-collapse:separate;border-spacing:0;overflow:hidden}
th,td{padding:10px 16px;text-align:left;border-top:1px solid var(--border)}
tr:first-child th,tr:first-child td{border-top:0}
th{font-weight:500;color:var(--muted);width:50%}
td{font-variant-numeric:tabular-nums}
.privacy{margin-top:20px;padding:12px 16px;border-radius:16px;background:var(--accent-soft);color:var(--text);font-size:.9rem}
footer{margin-top:28px;font-size:.85rem;color:var(--muted);display:flex;gap:16px;flex-wrap:wrap}
</style>
</head>
<body>
<main>
<header>
<h1><small>MeshUp Mesh-Node</small>${name}</h1>
<span class="stamp">${escapeHtml(L.updated)} ${escapeHtml(time(view.updated))} · ${escapeHtml(L.every)}</span>
</header>
<p>${escapeHtml(L.intro)}</p>
<section class="cards">${cards}</section>
${charts}
<h2>${escapeHtml(L.total)} <span class="stamp">${escapeHtml(L.totalSince(date(view.since)))}</span></h2>
<table>${totals}</table>
<h2>${escapeHtml(L.node)}</h2>
<table>${node}</table>
<p class="privacy">${escapeHtml(L.privacy)}</p>
<footer><span>${escapeHtml(L.times(tz))}</span><a href="?lang=${L.other.lang}" hreflang="${L.other.lang}">${escapeHtml(L.other.label)}</a><a href="/stats.json">${escapeHtml(L.machine)}</a><a href="https://meshup.3xd.eu/">${escapeHtml(L.about)}</a></footer>
</main>
</body>
</html>
`;
}

/** de oder en: ?lang=… vor Accept-Language; ohne Angabe (oder „*“) Deutsch, ohne de/en in der Liste Englisch. */
function language(req, url) {
  const q = url.searchParams.get('lang');
  if (q === 'de' || q === 'en') return q;
  const header = String(req.headers['accept-language'] || '');
  if (!header.trim()) return 'de';
  for (const part of header.split(',')) {
    const tag = part.split(';')[0].trim().toLowerCase();
    if (tag === 'de' || tag.startsWith('de-')) return 'de';
    if (tag === 'en' || tag.startsWith('en-')) return 'en';
    if (tag === '*') return 'de';
  }
  return 'en';
}

const CSP = "default-src 'none'; style-src 'unsafe-inline'; img-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'";

/** HTTP für die öffentliche Statistik: /stats (Seite), /stats.json; / zeigt ebenfalls die Seite. */
class StatsServer {
  constructor(stats) {
    this.stats = stats;
    this.server = http.createServer((req, res) => this.handle(req, res));
    this.server.on('clientError', (_e, socket) => socket.destroy());
  }

  listen(port, host = '127.0.0.1') {
    return new Promise((resolve, reject) => {
      this.server.once('error', reject);
      this.server.listen({ port, host }, () => {
        this.server.off('error', reject);
        // Fehler beim Annehmen (etwa keine freien Dateinummern mehr) beenden sonst den ganzen Prozess.
        this.server.on('error', () => {});
        resolve(this.server.address().port);
      });
    });
  }

  handle(req, res) {
    const send = (status, type, body, headers = {}) => {
      res.writeHead(status, {
        'content-type': type,
        'cache-control': status === 200 ? 'public, max-age=60' : 'no-store',
        'x-content-type-options': 'nosniff',
        'referrer-policy': 'no-referrer',
        ...headers,
      });
      res.end(req.method === 'HEAD' ? undefined : body);
    };
    if (req.method !== 'GET' && req.method !== 'HEAD') return send(405, 'text/plain; charset=utf-8', 'Method Not Allowed\n', { allow: 'GET, HEAD' });
    let url;
    try {
      url = new URL(req.url, 'http://node');
    } catch {
      return send(400, 'text/plain; charset=utf-8', 'Bad Request\n');
    }
    try {
      if (url.pathname === '/stats.json') {
        return send(200, 'application/json; charset=utf-8', `${JSON.stringify(this.stats.view())}\n`, { 'access-control-allow-origin': '*' });
      }
      if (url.pathname === '/' || url.pathname === '/stats' || url.pathname === '/stats/') {
        return send(200, 'text/html; charset=utf-8', this.stats.page(language(req, url)), { 'content-security-policy': CSP, vary: 'accept-language' });
      }
    } catch {
      return send(500, 'text/plain; charset=utf-8', 'Internal Server Error\n');
    }
    return send(404, 'text/plain; charset=utf-8', 'Not Found\n');
  }

  close() {
    this.server.close();
  }
}

module.exports = { NodeStats, StatsServer, renderPage, formatBytes, language, WINDOW_MS };
