'use strict';

/**
 * Mandanten (Bridge-Link 1.18, tenant.v1): weitere MeshUp-Konten an derselben Bridge-Instanz. Der Besitzer – das bisherige
 * eine Konto des Gateways – bleibt völlig unverändert. Für jeden Mandanten startet die Bridge einen Kindprozess mit eigener
 * Datenbank und eigenem Link-Socket (tenant.create/delete/list über den Link des Besitzers); das Gateway hält je Mandant
 * eine eigene Gateway-Instanz im selben Prozess (gateway.js): eigener Schlüssel B_i, eigener Datenordner, ein Bridge-Link
 * zum Kindprozess, kein Steuer-Socket.
 *
 *   Seite /bridge ──provision.sock──┐                      ┌── Besitzer-Link: tenant.create/delete/list ──► Bridge
 *   meshup-gateway reserve ─control─┴► TenantManager ──────┤
 *                                       je Mandant Gateway └── Mandanten-Link (eigener Token) ◄── Kindprozess der Bridge
 *
 *  - **Registry** <data>/tenants.json (0600): {version: 1, open, tenants: {<id>: {bridge, state, name, network, createdAt,
 *    expiresAt, boundAt, account, lastActivity, link: {socket, token}, loginAt, loggedOutAt, …}}}; state ist reserved,
 *    bound oder deleting, account die SHA-256 des Kontos (Hex), nie das Konto selbst. Datenordner je Mandant
 *    <data>/tenants/<id>/ (0700) – darin dieselben Dateien wie beim Besitzer (store.js).
 *  - **Reservieren** (reserve; control.sock „reserve“, provision.sock der Landingpage): Bridge eingerichtet, verbunden und
 *    mit tenant.v1, Plätze frei (eigene Zählung < hello.tenants.max), für die Seite außerdem „open“, weniger als
 *    [LIMITS.reservedMax] offene Reservierungen und höchstens [LIMITS.perHour] in der Stunde. Dann: zufällige ID (16 Hex) →
 *    tenant.create → Gateway-Instanz starten → Kopplung (startPairing, Standard 30 min). Der Kopplungslink ist derselbe wie
 *    beim Besitzer (meshup://bridge?k=B_i&s=…&a=…&n=…&v=1) – die App braucht nichts Neues.
 *  - **Kopplung**: Nach gültigem Geheimnis fragt die Instanz accountAllowed: nicht der Besitzer des Haupt-Gateways, kein
 *    anderer gebundener Mandant derselben Bridge mit demselben Konto – sonst „taken“ (die Kopplung bleibt offen).
 *  - **Fristen** (sweep jede Minute, Uhr injizierbar): reserviert und abgelaufen → löschen (ohne Abmelden); gebunden, aber
 *    [LIMITS.noLoginMs] ohne Netz-Login, [LIMITS.loggedOutMs] abgemeldet bzw. [LIMITS.inactiveMs] ohne Lebenszeichen eines
 *    Geräts → Hinweis an die Geräte (weckt), nach Zustellung bzw. spätestens [LIMITS.noticeGraceMs] löschen (mit Abmelden).
 *    Vorwarnungen: abgemeldet einen Tag vorher, ohne Lebenszeichen an Tag 23. Hebt die App die Kopplung auf (net-unpair),
 *    wird sofort gelöscht (mit Abmelden).
 *  - **Löschen**: state deleting (gespeichert) → Instanz stoppen → tenant.delete (wiederholt, bis die Bridge es bestätigt;
 *    der Besitzer-Link kann gerade weg sein) → Datenordner weg → Eintrag weg.
 *  - **Abgleich** nach jedem Verbinden des Besitzer-Links mit tenant.v1: tenant.list → Mandanten der Bridge ohne Eintrag
 *    hier → tenant.delete {logout: true}; Einträge, die der Bridge fehlen (nicht deleting) → tenant.create erneut (leerer
 *    Kindprozess: Logins gelten als abgemeldet, der Nutzer bekommt einen Hinweis und meldet sich neu an).
 *
 * Grenzen der Mesh-Node: Alle Instanzen kommen von derselben Adresse (README, „Mandanten“) – relay.js zählt offene
 * Tunnel-Token je Adresse (pendingPerIp), das FCM-Gateway Weckrufe je Adresse (perIp); bei vielen Mandanten die Adresse
 * des Gateways an der Node mit --exempt-addresses ausnehmen.
 */
const crypto = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const { JsonFile } = require('./store');
const { TENANT_ID } = require('./bridgelink');
const translate = require('./translate');

const MINUTE = 60 * 1000;
const HOUR = 60 * MINUTE;
const DAY = 24 * HOUR;

const LIMITS = {
  /** Reservierung (Kopplung) gilt so lange, wenn nichts anderes gesagt ist; höchstens maxReserveTtlMs. */
  reserveTtlMs: 30 * MINUTE,
  maxReserveTtlMs: DAY,
  /** Offene Reservierungen höchstens (nur die Seite; der Betreiber darf mehr). */
  reservedMax: 10,
  /** Reservierungen über die Seite je Stunde, alle zusammen. */
  perHour: 30,
  /** Gebunden, aber so lange kein Netz-Login. */
  noLoginMs: 6 * HOUR,
  /** So lange abgemeldet (Login weg bzw. ungültig); Vorwarnung so lange vorher. */
  loggedOutMs: 7 * DAY,
  warnLoggedOutMs: DAY,
  /** So lange kein Lebenszeichen eines Geräts; Vorwarnung so lange vorher (Tag 23). */
  inactiveMs: 30 * DAY,
  warnInactiveMs: 7 * DAY,
  /** Nach dem letzten Hinweis höchstens so lange warten, bis er zugestellt ist. */
  noticeGraceMs: 10 * MINUTE,
  /** net-unpair: erst quittieren lassen, dann löschen. */
  unpairDelayMs: 1000,
  /** Aufräumen. */
  sweepMs: MINUTE,
};

/** „Zuletzt aktiv“ höchstens so oft eigens speichern (sonst mit dem nächsten Schreiben bzw. beim Beenden). */
const ACTIVITY_SAVE_MS = 10 * MINUTE;
/** Gescheitertes Löschen höchstens so oft je Mandant ins Protokoll. */
const DELETE_LOG_MS = 30 * MINUTE;
/** Login-Zustände, die „abgemeldet“ heißen (alles andere – verbunden, verbindet, gestört – zählt als angemeldet). */
const LOGGED_OUT = new Set(['LOGGED_OUT', 'BAD_CREDENTIALS']);
const STATES = new Set(['reserved', 'bound', 'deleting']);
/** Fehler von reserve (provision.sock: genau diese Codes). */
const ERRORS = new Set(['full', 'closed', 'busy', 'unknown', 'rate']);

const sha256 = (hex) => crypto.createHash('sha256').update(Buffer.from(hex, 'hex')).digest('hex');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms).unref?.());
const short = (id) => String(id).slice(0, 8);

class TenantError extends Error {
  /** code: full, closed, busy, unknown oder rate (ERRORS). */
  constructor(code, message) {
    super(message);
    this.code = ERRORS.has(code) ? code : 'busy';
  }
}

/** Hat die Instanz einen Netz-Login, der nicht abgemeldet ist (aus ihrem Spiegel)? */
function hasLogin(gw) {
  return Object.values(gw.state.data.logins || {}).some((l) => l && l.login && !LOGGED_OUT.has(String(l.state || '').toUpperCase()));
}

class TenantManager {
  /**
   * @param {object} o
   * @param {string} o.dataDir Datenordner des Haupt-Gateways (Registry und tenants/<id>/ darin)
   * @param {import('./gateway').Gateway} o.owner Haupt-Gateway: seine Bridges (Besitzer-Links) und sein Besitzer
   * @param {object} [o.base] Basisoptionen der Mandanten-Gateways (nodes, advertise, wakeHosts, wakeInsecure, netDevices …)
   * @param {string} [o.name] Name der Mandanten-Bridges in der App, {network} = Anzeigename des Netzes (--tenant-name)
   * @param {number} [o.mediaMaxBytes] Medien-Speicher je Mandant (--tenant-media-max)
   * @param {object} [o.limits] Grenzen und Fristen (LIMITS; Tests kürzer)
   * @param {(o: object) => object} [o.createGateway] Gateway-Instanz bauen (Standard new Gateway)
   */
  constructor({ dataDir, owner, base = {}, name = '{network}-Bridge', mediaMaxBytes = 256 * 1024 * 1024, limits = {}, now = () => Date.now(), log = (m) => console.log(m), createGateway = null }) {
    this.dataDir = dataDir;
    this.owner = owner;
    this.base = base;
    this.namePattern = name || '{network}-Bridge';
    this.mediaMaxBytes = mediaMaxBytes;
    this.limits = { ...LIMITS, ...limits };
    this.now = now;
    this.log = log;
    this.createGateway = createGateway || ((o) => new (require('./gateway').Gateway)(o));
    this.reg = new JsonFile(path.join(dataDir, 'tenants.json'), { version: 1, open: true, tenants: {} });
    this.normalize();
    /** id → {gw, started: Promise<gw>} */
    this.instances = new Map();
    /** id → Promise des laufenden Löschens. */
    this.deleting = new Map();
    /** IDs, für die reserve gerade tenant.create schickt (der Abgleich lässt sie in Ruhe). */
    this.creating = new Set();
    /** Zeitpunkte der Reservierungen über die Seite (letzte Stunde, nur im Speicher). */
    this.recent = [];
    this.timer = null;
    this.stopped = false;
    this.onConnected = new Map();
  }

  get tenants() {
    return this.reg.data.tenants;
  }

  /** Anbindungen über die Seite erlaubt? (Notschalter `open on|off`, gespeichert.) */
  get open() {
    return this.reg.data.open !== false;
  }

  setOpen(on) {
    this.reg.data.open = !!on;
    this.reg.saveNow();
    this.log(`Mandanten: Anbindungen über die Seite ${on ? 'offen' : 'geschlossen'}`);
    return this.open;
  }

  /** Registry nach dem Laden prüfen: unbekannte Zustände und Reservierungen ohne Link (Absturz mitten in reserve) löschen. */
  normalize() {
    const d = this.reg.data;
    if (!d || typeof d !== 'object' || typeof d.tenants !== 'object' || !d.tenants) this.reg.data = { version: 1, open: true, tenants: {} };
    this.reg.data.version = 1;
    let changed = false;
    for (const [id, e] of Object.entries(this.tenants)) {
      if (!TENANT_ID.test(id) || !e || typeof e !== 'object' || typeof e.bridge !== 'string') {
        delete this.tenants[id];
        changed = true;
        continue;
      }
      if (!STATES.has(e.state) || (e.state === 'reserved' && !e.link)) {
        e.logout = e.logout ?? e.state === 'bound';
        e.state = 'deleting';
        changed = true;
      }
    }
    if (changed) this.reg.saveNow();
  }

  dirOf(id) {
    return path.join(this.dataDir, 'tenants', id);
  }

  // ---------------------------------------------------------------- Start und Ende

  async start() {
    this.stopped = false;
    const ids = Object.keys(this.tenants);
    if (ids.length) this.log(`Mandanten: ${ids.length} in tenants.json`);
    // Besitzer-Links: nach jedem Verbinden mit tenant.v1 abgleichen (auch, wenn einer schon verbunden ist).
    for (const conn of this.owner.bridges.list) {
      const on = () => {
        if (conn.link.tenants) this.reconcile(conn).catch((err) => this.log(`Mandanten: Abgleich mit „${conn.name}“ gescheitert: ${err.message}`));
      };
      this.onConnected.set(conn, on);
      conn.link.on('connected', on);
    }
    await Promise.all(
      Object.entries(this.tenants)
        .filter(([, e]) => e.state !== 'deleting' && e.link)
        .map(([id, e]) => this.instance(id, e).catch((err) => this.log(`Mandant ${short(id)}: Start gescheitert: ${err.message}`))),
    );
    for (const conn of this.owner.bridges.list) if (conn.link.tenants) this.onConnected.get(conn)();
    this.timer = setInterval(() => this.sweep().catch((err) => this.log(`Mandanten: Aufräumen gescheitert: ${err.stack || err}`)), this.limits.sweepMs);
    this.timer.unref?.();
  }

  async stop() {
    this.stopped = true;
    clearInterval(this.timer);
    for (const [conn, on] of this.onConnected) conn.link.off('connected', on);
    this.onConnected.clear();
    const all = [...this.instances.values()];
    this.instances.clear();
    await Promise.all(all.map(async (x) => (await x.started.catch(() => x.gw)).stop?.()));
    this.reg.flush();
  }

  /** Gateway-Instanz des Mandanten (gestartet); einmal je Mandant. */
  instance(id, e = this.tenants[id]) {
    const have = this.instances.get(id);
    if (have) return have.started;
    if (!e?.link) return Promise.reject(new Error('ohne Link'));
    let gw;
    try {
      gw = this.createGateway({
        ...this.base,
        dataDir: this.dirOf(id),
        bridges: [{ name: e.bridge, socketPath: e.link.socket, token: e.link.token }],
        callSockets: { [e.bridge]: 'auto' },
        name: e.name || this.nameFor(null),
        mediaMaxBytes: this.mediaMaxBytes,
        compat: false,
        listen: null,
        now: this.now,
        log: (m) => this.log(`Mandant ${short(id)}: ${m}`),
        tenant: { id, bridge: e.bridge },
        hooks: this.hooksFor(id),
      });
    } catch (err) {
      return Promise.reject(err);
    }
    const x = { gw, started: null };
    x.started = Promise.resolve()
      .then(() => gw.start())
      .then(
        () => gw,
        async (err) => {
          // Nicht gestartet: vergessen (der nächste Versuch baut neu), Halbgestartetes beenden.
          if (this.instances.get(id) === x) this.instances.delete(id);
          await Promise.resolve(gw.stop()).catch(() => {});
          throw err;
        },
      );
    this.instances.set(id, x);
    return x.started;
  }

  /** Laufende Instanz oder null. */
  gateway(id) {
    return this.instances.get(id)?.gw || null;
  }

  hooksFor(id) {
    return {
      accountAllowed: (account) => this.accountAllowed(id, account),
      onBound: (account) => this.onBound(id, account),
      onUnbound: (reason) => this.onUnbound(id, reason),
      onActivity: () => this.onActivity(id),
    };
  }

  // ---------------------------------------------------------------- Haken der Instanzen

  /** Darf dieses Konto den Mandanten binden? true oder „taken“. */
  accountAllowed(id, account) {
    if (this.owner.owner.account && this.owner.owner.account === account) return 'taken';
    const e = this.tenants[id];
    const h = sha256(account);
    for (const [other, x] of Object.entries(this.tenants)) {
      if (other !== id && x.state === 'bound' && x.bridge === e?.bridge && x.account === h) return 'taken';
    }
    return true;
  }

  onBound(id, account) {
    const e = this.tenants[id];
    if (!e || e.state === 'deleting') return;
    const now = this.now();
    e.state = 'bound';
    e.boundAt = now;
    e.account = sha256(account);
    e.lastActivity = now;
    delete e.expiresAt;
    this.reg.saveNow();
    this.log(`Mandant ${short(id)} gebunden (Bridge „${e.bridge}“)`);
  }

  /** Kopplung in der App aufgehoben (net-unpair): sofort löschen samt Abmelden im Netz – nach der Quittung. */
  onUnbound(id, reason) {
    this.delete(id, { logout: true, reason: reason || 'unpair', delayMs: this.limits.unpairDelayMs }).catch((err) => this.log(`Mandant ${short(id)}: Löschen gescheitert: ${err.message}`));
  }

  onActivity(id) {
    const e = this.tenants[id];
    if (!e || e.state !== 'bound') return;
    const now = this.now();
    const before = e.lastActivity || 0;
    e.lastActivity = now;
    if (now - before >= ACTIVITY_SAVE_MS) this.reg.save();
    else this.reg.touch();
  }

  // ---------------------------------------------------------------- Plätze und Reservierung

  /** Besitzer-Link mit tenant.v1 (verbunden) zum Namen; ohne Namen der erste solche. */
  bridgeFor(name) {
    if (!name) return this.owner.bridges.list.find((c) => c.link?.tenants) || null;
    const conn = this.owner.bridges.get(String(name).toLowerCase());
    return conn?.link?.tenants ? conn : null;
  }

  /** Mandanten (alle Zustände) einer Bridge – die Bridge zählt sie, bis tenant.delete durch ist. */
  countFor(bridge) {
    return Object.values(this.tenants).filter((e) => e.bridge === bridge).length;
  }

  openReservations() {
    const now = this.now();
    return Object.values(this.tenants).filter((e) => e.state === 'reserved' && (e.expiresAt || 0) > now).length;
  }

  /** Name einer Mandanten-Bridge in der App („WhatsApp-Bridge“). */
  nameFor(conn) {
    const n = conn?.networks?.[0];
    const network = n?.displayName || n?.id || conn?.name || 'Netz';
    return this.namePattern.replace(/\{network\}/g, network).slice(0, 64);
  }

  /** Plätze je Bridge (nur verbundene mit tenant.v1). */
  capacity() {
    const bridges = [];
    for (const conn of this.owner.bridges.list) {
      const t = conn.link?.tenants;
      if (!t) continue;
      const n = conn.networks[0] || {};
      bridges.push({ bridge: conn.name, network: n.id || '', name: n.displayName || n.id || conn.name, free: Math.max(0, t.max - this.countFor(conn.name)), max: t.max });
    }
    return { open: this.open, bridges };
  }

  /**
   * Neuen Mandanten reservieren: tenant.create, Instanz starten, Kopplung. operator (control.sock): ohne „open“, ohne
   * Grenzen für offene Reservierungen und je Stunde. Liefert {id, bridge, link, contact, code, key, expiresAt, name};
   * wirft TenantError (full, closed, busy, unknown, rate).
   */
  async reserve(bridgeName, { ttlMs = null, operator = false } = {}) {
    if (this.stopped) throw new TenantError('busy', 'Gateway wird beendet');
    if (!operator && !this.open) throw new TenantError('closed', 'Anbindungen über die Seite sind geschlossen (open off)');
    const conn = this.bridgeFor(bridgeName);
    if (!conn) throw new TenantError('unknown', `Keine verbundene Bridge${bridgeName ? ` „${bridgeName}“` : ''} mit Mandanten (tenant.v1)`);
    const { max } = conn.link.tenants;
    if (this.countFor(conn.name) >= max) throw new TenantError('full', `Bridge „${conn.name}“: alle ${max} Plätze belegt`);
    const now = this.now();
    if (!operator) {
      if (this.openReservations() >= this.limits.reservedMax) throw new TenantError('busy', `Schon ${this.limits.reservedMax} offene Reservierungen`);
      this.recent = this.recent.filter((t) => now - t < HOUR);
      if (this.recent.length >= this.limits.perHour) throw new TenantError('rate', `Schon ${this.limits.perHour} Reservierungen in der letzten Stunde`);
      this.recent.push(now);
    }
    const ttl = Math.min(Math.max(Number(ttlMs) || this.limits.reserveTtlMs, MINUTE), this.limits.maxReserveTtlMs);
    let id;
    do id = crypto.randomBytes(8).toString('hex');
    while (this.tenants[id]);
    const n = conn.networks[0] || {};
    const e = { bridge: conn.name, state: 'reserved', name: this.nameFor(conn), network: n.displayName || n.id || '', createdAt: now, expiresAt: now + ttl };
    // Erst eintragen (zählt sofort), dann bei der Bridge anlegen – ein Absturz dazwischen hinterlässt höchstens einen
    // Eintrag ohne Link, den der nächste Start löscht.
    this.tenants[id] = e;
    this.reg.saveNow();
    this.creating.add(id);
    let link;
    try {
      link = await conn.link.tenantCreate(id);
    } catch (err) {
      delete this.tenants[id];
      this.reg.saveNow();
      if (err.code === 'capacity') throw new TenantError('full', `Bridge „${conn.name}“ hat keinen Platz mehr`);
      // Vielleicht doch angelegt (Zeitüberschreitung): nicht liegen lassen.
      conn.link.tenantDelete(id, false).catch(() => {});
      this.log(`Mandanten: tenant.create bei „${conn.name}“ gescheitert: ${err.message}`);
      throw new TenantError('busy', `Bridge „${conn.name}“: ${err.message}`);
    } finally {
      this.creating.delete(id);
    }
    if (this.tenants[id] !== e || e.state !== 'reserved') throw new TenantError('busy', 'Reservierung wurde inzwischen gelöscht');
    e.link = { socket: link.socket, token: link.token };
    this.reg.saveNow();
    let gw;
    try {
      gw = await this.instance(id, e);
    } catch (err) {
      this.log(`Mandant ${short(id)}: Instanz startet nicht (${err.message}) – Reservierung zurückgenommen`);
      this.delete(id, { logout: false, reason: 'Start gescheitert' }).catch(() => {});
      throw new TenantError('busy', `Instanz startet nicht: ${err.message}`);
    }
    const p = gw.startPairing({ ttlMs: ttl });
    e.expiresAt = p.expiresAt;
    this.reg.saveNow();
    this.log(`Mandant ${short(id)} reserviert an Bridge „${conn.name}“ (${this.countFor(conn.name)}/${max}${operator ? ', Betreiber' : ''}), Kopplung bis ${new Date(p.expiresAt).toISOString()}`);
    return { id, bridge: conn.name, link: p.bridge, contact: p.contact, code: p.code, key: p.key, expiresAt: p.expiresAt, name: e.name };
  }

  // ---------------------------------------------------------------- Liste und Löschen

  /** Mandanten für `meshup-gateway tenants` – ohne Konten und Token. */
  list() {
    return Object.entries(this.tenants).map(([id, e]) => {
      const gw = this.gateway(id);
      return {
        id,
        bridge: e.bridge,
        state: e.state,
        name: e.name || null,
        key: gw ? gw.myKey.slice(0, 16) : null,
        createdAt: e.createdAt || 0,
        ...(e.state === 'reserved' ? { expiresAt: e.expiresAt || 0 } : {}),
        boundAt: e.boundAt || null,
        lastActivity: e.lastActivity || null,
        loggedIn: !!e.loggedIn,
        loginAt: e.loginAt || null,
        loggedOutAt: e.loggedOutAt || null,
        ...(e.deleteAt ? { deleteAt: e.deleteAt, deleteReason: e.deleteReason } : {}),
        devices: gw?.owner.bound ? gw.owner.devices().length : 0,
        connected: gw ? gw.bridges.list.some((c) => c.connected) : false,
      };
    });
  }

  /** Kurz für `meshup-gateway status`. */
  summary() {
    const by = { reserved: 0, bound: 0, deleting: 0 };
    for (const e of Object.values(this.tenants)) by[e.state] = (by[e.state] || 0) + 1;
    return { open: this.open, count: Object.keys(this.tenants).length, ...by, bridges: this.capacity().bridges };
  }

  /**
   * Mandanten löschen: state deleting (gespeichert) → Instanz stoppen → tenant.delete {id, logout} → Datenordner und
   * Eintrag weg. Ist der Besitzer-Link gerade weg, bleibt es bei deleting und sweep bzw. das nächste Verbinden versucht es
   * erneut ({ok: true, pending: true}). Unbekannte ID: {ok: true, gone: true}. logout: Standard ja; beim Wiederholen (ohne
   * Angabe) gilt, was beim ersten Mal gesagt wurde.
   */
  delete(id, { logout = null, reason = 'Betreiber', delayMs = 0 } = {}) {
    const running = this.deleting.get(id);
    if (running) return running;
    const e = this.tenants[id];
    if (!e) return Promise.resolve({ ok: true, gone: true });
    if (e.state !== 'deleting') {
      e.state = 'deleting';
      e.logout = logout ?? true;
      e.deleteReason = reason;
      e.deletingSince = this.now();
      this.reg.saveNow();
      this.log(`Mandant ${short(id)} wird gelöscht (${reason}${e.logout ? ', mit Abmelden im Netz' : ''})`);
    } else if (logout === true && !e.logout) {
      e.logout = true;
      this.reg.saveNow();
    }
    const p = this.runDelete(id, e, delayMs).finally(() => this.deleting.delete(id));
    this.deleting.set(id, p);
    return p;
  }

  async runDelete(id, e, delayMs) {
    if (delayMs) await sleep(delayMs);
    const x = this.instances.get(id);
    if (x) {
      this.instances.delete(id);
      try {
        const gw = await x.started.catch(() => x.gw);
        await gw.stop();
      } catch (err) {
        this.log(`Mandant ${short(id)}: Stoppen gescheitert: ${err.message}`);
      }
    }
    const conn = this.owner.bridges.get(e.bridge);
    if (conn) {
      // Besitzer-Link weg bzw. (noch) ohne tenant.v1: später erneut (sweep, nächstes Verbinden).
      if (!conn.link?.tenants) return { ok: true, pending: true };
      try {
        await conn.link.tenantDelete(id, !!e.logout);
      } catch (err) {
        const now = this.now();
        if (!e.deleteLoggedAt || now - e.deleteLoggedAt >= DELETE_LOG_MS) {
          e.deleteLoggedAt = now;
          this.log(`Mandant ${short(id)}: tenant.delete gescheitert (${err.message}) – neuer Versuch später`);
        }
        return { ok: true, pending: true, error: err.message };
      }
    } else {
      this.log(`Mandant ${short(id)}: Bridge „${e.bridge}“ nicht mehr eingerichtet – nur hier gelöscht`);
    }
    fs.rmSync(this.dirOf(id), { recursive: true, force: true });
    if (this.tenants[id] === e) delete this.tenants[id];
    this.reg.saveNow();
    this.log(`Mandant ${short(id)} gelöscht`);
    return { ok: true };
  }

  // ---------------------------------------------------------------- Fristen

  /** Jede Minute (Tests: direkt): Reservierungen, Fristen gebundener Mandanten, unterbrochenes Löschen. */
  async sweep() {
    if (this.stopped) return;
    const now = this.now();
    const jobs = [];
    for (const [id, e] of Object.entries(this.tenants)) {
      if (e.state === 'deleting') {
        if (!this.deleting.has(id)) jobs.push(this.delete(id));
        continue;
      }
      const gw = this.gateway(id);
      // Gebunden, aber nicht gespeichert (Absturz zwischen Binden und Registry): nachholen.
      if (e.state === 'reserved' && gw?.owner.bound) this.onBound(id, gw.owner.account);
      if (e.state === 'reserved') {
        if (now >= (e.expiresAt || 0)) jobs.push(this.delete(id, { logout: false, reason: 'Reservierung abgelaufen' }));
        continue;
      }
      if (e.state === 'bound') jobs.push(this.checkBound(id, e, gw, now));
    }
    await Promise.all(jobs);
  }

  /** Fristen eines gebundenen Mandanten (siehe Kopf). */
  async checkBound(id, e, gw, now) {
    const L = this.limits;
    let changed = false;
    // Netz-Login aus dem Spiegel der Instanz (ohne laufende Instanz bleibt der letzte Stand).
    const loggedIn = gw ? hasLogin(gw) : !!e.loggedIn;
    if (loggedIn !== !!e.loggedIn) {
      e.loggedIn = loggedIn;
      changed = true;
    }
    if (loggedIn) {
      if (!e.loginAt) e.loginAt = now;
      if (e.loggedOutAt) delete e.loggedOutAt;
      changed ||= e.loginAt === now;
    } else if (e.loginAt && !e.loggedOutAt) {
      e.loggedOutAt = now;
      changed = true;
    }
    const active = Math.max(e.lastActivity || 0, e.boundAt || 0);
    let reason = null;
    if (!e.loginAt && now - (e.boundAt || 0) >= L.noLoginMs) reason = 'nologin';
    else if (e.loggedOutAt && now - e.loggedOutAt >= L.loggedOutMs) reason = 'loggedout';
    else if (now - active >= L.inactiveMs) reason = 'inactive';
    if (!reason) {
      if (e.deleteAt) {
        this.log(`Mandant ${short(id)}: Löschen (${e.deleteReason}) abgesagt – wieder in Ordnung`);
        delete e.deleteAt;
        delete e.deleteReason;
        changed = true;
      }
      e.warned ??= {};
      if (e.loggedOutAt && now - e.loggedOutAt >= L.loggedOutMs - L.warnLoggedOutMs && e.warned.loggedout !== e.loggedOutAt) {
        e.warned.loggedout = e.loggedOutAt;
        changed = true;
        this.notice(gw, id, 'warn-loggedout', e);
      }
      if (now - active >= L.inactiveMs - L.warnInactiveMs && e.warned.inactive !== active) {
        e.warned.inactive = active;
        changed = true;
        this.notice(gw, id, 'warn-inactive', e);
      }
      if (changed) this.reg.save();
      return;
    }
    if (!e.deleteAt) {
      e.deleteAt = now + L.noticeGraceMs;
      e.deleteReason = reason;
      this.reg.saveNow();
      this.log(`Mandant ${short(id)}: Frist abgelaufen (${reason}) – Hinweis an die Geräte, danach löschen`);
      this.notice(gw, id, reason, e);
      return;
    }
    if (changed) this.reg.save();
    // Hinweis zugestellt (alle Warteschlangen leer) oder Wartezeit vorbei: löschen.
    const delivered = !!gw && gw.owner.bound && gw.owner.devices().every((d) => gw.queue.count(d) === 0);
    if (now >= e.deleteAt || delivered) await this.delete(id, { logout: true, reason: e.deleteReason || reason });
  }

  /** Hinweis an alle Geräte des Mandanten (weckt). */
  notice(gw, id, kind, e) {
    if (!gw?.owner.bound) return;
    const L = this.limits;
    const net = e.network || 'dem Netz';
    const days = (ms) => Math.round(ms / DAY);
    const where = 'Einstellungen → Erweitert → Verbundene Netze';
    const text = {
      nologin: `Diese Anbindung („${e.name}“) wird jetzt entfernt: In den ${Math.round(L.noLoginMs / HOUR)} Stunden nach der Kopplung gab es keine Anmeldung bei ${net}. Eine neue Anbindung bekommst du dort, wo du diese bekommen hast.`,
      loggedout: `Diese Anbindung („${e.name}“) wird jetzt entfernt: Du warst ${days(L.loggedOutMs)} Tage bei ${net} abgemeldet.`,
      inactive: `Diese Anbindung („${e.name}“) wird jetzt entfernt: Seit ${days(L.inactiveMs)} Tagen hat sich keines deiner Geräte gemeldet.`,
      'warn-loggedout': `Du bist bei ${net} abgemeldet. Melde dich unter ${where} wieder an – sonst wird diese Anbindung in ${days(L.warnLoggedOutMs) || 1} Tag(en) entfernt.`,
      'warn-inactive': `Seit ${days(L.inactiveMs - L.warnInactiveMs)} Tagen hat sich keines deiner Geräte bei dieser Bridge gemeldet. Ohne Lebenszeichen (MeshUp öffnen genügt) wird die Anbindung in ${days(L.warnInactiveMs)} Tagen entfernt.`,
      reset: `Diese Anbindung musste bei der Bridge neu angelegt werden. Bitte melde dich unter ${where} erneut bei ${net} an.`,
    }[kind];
    if (!text) return;
    try {
      gw.sendText(text, { wake: true });
    } catch (err) {
      this.log(`Mandant ${short(id)}: Hinweis nicht verschickt: ${err.message}`);
    }
  }

  // ---------------------------------------------------------------- Abgleich mit der Bridge

  /**
   * Nach dem Verbinden des Besitzer-Links (tenant.v1): tenant.list mit der Registry abgleichen. Nur bei der Bridge → löschen
   * (mit Abmelden); nur hier (nicht deleting) → neu anlegen; deleting → Löschen fortsetzen.
   */
  async reconcile(conn) {
    if (this.stopped || !conn.link?.tenants) return;
    const { tenants } = await conn.link.tenantList();
    const there = new Set(tenants.map((t) => t.id));
    const jobs = [];
    for (const t of tenants) {
      if (this.tenants[t.id] || this.creating.has(t.id)) continue;
      this.log(`Mandanten: ${short(t.id)} gibt es nur bei der Bridge „${conn.name}“ – wird dort gelöscht (mit Abmelden)`);
      jobs.push(conn.link.tenantDelete(t.id, true).catch((err) => this.log(`Mandanten: Löschen von ${short(t.id)} bei „${conn.name}“ gescheitert: ${err.message}`)));
    }
    const now = this.now();
    for (const [id, e] of Object.entries(this.tenants)) {
      if (e.bridge !== conn.name || this.creating.has(id)) continue;
      if (e.state === 'deleting') {
        if (!this.deleting.has(id)) jobs.push(this.delete(id));
        continue;
      }
      if (there.has(id)) continue;
      if (e.state === 'reserved' && now >= (e.expiresAt || 0)) {
        jobs.push(this.delete(id, { logout: false, reason: 'Reservierung abgelaufen' }));
        continue;
      }
      this.log(`Mandanten: ${short(id)} fehlt bei der Bridge „${conn.name}“ – neu angelegt (leerer Kindprozess, neu anmelden)`);
      jobs.push(
        conn.link
          .tenantCreate(id)
          .then((link) => this.relink(id, e, link))
          .catch((err) => this.log(`Mandanten: Neuanlegen von ${short(id)} bei „${conn.name}“ gescheitert: ${err.message}`)),
      );
    }
    await Promise.all(jobs);
  }

  /**
   * Mandant bei der Bridge neu angelegt: neuer Socket bzw. Token für die Instanz (der Link verbindet neu), Logins im
   * Spiegel gelten als abgemeldet, Hinweis an die Geräte.
   */
  async relink(id, e, link) {
    if (this.tenants[id] !== e || e.state === 'deleting') return;
    e.link = { socket: link.socket, token: link.token };
    this.reg.saveNow();
    const x = this.instances.get(id);
    if (!x) {
      await this.instance(id, e);
      return;
    }
    const gw = await x.started;
    const conn = gw.bridges.list[0];
    if (conn) {
      conn.socketPath = link.socket;
      conn.token = link.token;
      if (conn.link) {
        conn.link.socketPath = link.socket;
        conn.link.token = link.token;
        conn.link.reconnect();
      }
    }
    const st = gw.state.data;
    let reset = false;
    for (const l of Object.values(st.logins || {})) {
      if (!l?.login || LOGGED_OUT.has(String(l.state || '').toUpperCase())) continue;
      const next = { ...l, state: 'LOGGED_OUT', error: 'tenant-reset', message: 'Anbindung neu angelegt – bitte neu anmelden', at: this.now() };
      st.logins[l.login] = next;
      gw.deliver({ forNet: translate.netState(next), forCompat: null, kind: 'net' });
      reset = true;
    }
    if (reset) gw.state.save('mirror');
    if (e.state === 'bound') this.notice(gw, id, 'reset', e);
  }
}

module.exports = { TenantManager, TenantError, LIMITS, hasLogin, ERRORS };
