'use strict';

/**
 * Mandanten (Bridge-Link 1.18, tenant.v1): weitere MeshUp-Konten an denselben Bridge-Instanzen. Der Besitzer – das
 * bisherige eine Konto des Gateways – bleibt völlig unverändert. **Ein Mandant = ein MeshUp-Konto über alle Netze**: eine
 * Kopplung, ein Schlüssel B_i, eine Bridge in der App – wie beim Besitzer zeigt die App unter „Verbundene Netze“ alle Netze,
 * der Nutzer meldet sich bei denen an, die er will. Das Gateway hält je Mandant eine eigene Gateway-Instanz im selben
 * Prozess (gateway.js): eigener Schlüssel, eigener Datenordner, kein Steuer-Socket, und darin je Bridge des Haupt-Gateways
 * mit tenant.v1 eine Bridge – zunächst **schlafend** (bridges.js): kein Kindprozess, kein Link, das hello ist eine Vorlage
 * aus dem der Besitzer-Bridge. Erst wenn sich der Mandant bei einem Netz anmeldet (net-login-start), legt die Bridge seinen
 * Kindprozess an (tenant.create am Besitzer-Link) und die Instanz verbindet sich mit ihm. Netze, die er nie nutzt, kosten
 * nichts. Die Bridge nimmt für alle ihre Instanzen dieselbe Mandanten-ID.
 *
 *   Seite /bridge ──provision.sock──┐                      ┌── Besitzer-Links: tenant.create/delete/list ──► Bridges
 *   meshup-gateway reserve ─control─┴► TenantManager ──────┤
 *                                       je Mandant Gateway └── Mandanten-Links (eigene Token) ◄── Kindprozesse (nur geweckte)
 *
 *  - **Registry** <data>/tenants.json (0600): {version: 2, open, tenants: {<id>: {state, createdAt, expiresAt, boundAt,
 *    account, lastActivity, bridges: {<name>: {socket, token, createdAt}}, loginAt, loggedOutAt, …}}}; state ist reserved,
 *    bound oder deleting, account die SHA-256 des Kontos (Hex), nie das Konto selbst; bridges die geweckten Bridges (je
 *    Socket und Token des Kindprozesses). Version 1 (je Mandant eine Bridge: bridge, link) wird beim Laden umgeschrieben
 *    (bridges = {[bridge]: link}). Datenordner je Mandant <data>/tenants/<id>/ (0700) – darin dieselben Dateien wie beim
 *    Besitzer (store.js).
 *  - **Plätze**: höchstens [max] Mandanten (Konten) je Gateway (--tenant-max, Standard 15; löschende zählen nicht mehr).
 *    hello.tenants.max einer Bridge begrenzt nur, wie viele davon bei ihr gleichzeitig angemeldet sind (eigene Zählung der
 *    Einträge mit dieser Bridge in bridges, geprüft beim Aufwecken; die Bridge hat mit „capacity“ das letzte Wort).
 *  - **Reservieren** (reserve; control.sock „reserve“, provision.sock der Landingpage): mindestens eine Bridge mit
 *    tenant.v1 verbunden, ein Platz frei, für die Seite außerdem „open“, weniger als [LIMITS.reservedMax] offene
 *    Reservierungen und höchstens [LIMITS.perHour] in der Stunde. Dann: zufällige ID (16 Hex) → Gateway-Instanz mit allen
 *    Bridges schlafend → Kopplung (startPairing, Standard 30 min). Der Kopplungslink ist derselbe wie beim Besitzer
 *    (meshup://bridge?k=B_i&s=…&a=…&n=…&v=1) – die App braucht nichts Neues. Bei den Bridges entsteht noch nichts.
 *  - **Kopplung**: Nach gültigem Geheimnis fragt die Instanz accountAllowed: nicht der Besitzer des Haupt-Gateways, kein
 *    anderer gebundener Mandant mit demselben Konto – sonst „taken“ (die Kopplung bleibt offen).
 *  - **Aufwecken** (Haken wake, net-login-start für ein Netz einer schlafenden Bridge): Besitzer-Link verbunden mit
 *    tenant.v1, Platz bei der Bridge → tenant.create {id} → {socket, token} in die Registry → die Instanz startet den Link
 *    und reicht den Login-Start weiter. capacity → Meldung „Für <Netz> sind gerade alle Plätze belegt …“ an das Gerät.
 *    Andere Anfragen an eine schlafende Bridge wecken sie nicht (not_logged_in bzw. leer). Nach einem Neustart laufen die
 *    geweckten Bridges normal, die übrigen schlafen weiter.
 *  - **Fristen** (sweep jede Minute, Uhr injizierbar) über alle Netze: reserviert und abgelaufen → löschen (ohne
 *    Abmelden); gebunden, aber [LIMITS.noLoginMs] ohne jeden Netz-Login, [LIMITS.loggedOutMs] bei allen abgemeldet bzw.
 *    [LIMITS.inactiveMs] ohne Lebenszeichen eines Geräts → Hinweis an die Geräte (weckt), nach Zustellung bzw. spätestens
 *    [LIMITS.noticeGraceMs] löschen (mit Abmelden). Vorwarnungen: abgemeldet einen Tag vorher, ohne Lebenszeichen an Tag
 *    23. Hebt die App die Kopplung auf (net-unpair), wird sofort gelöscht (mit Abmelden).
 *  - **Löschen**: state deleting (gespeichert) → Instanz stoppen → tenant.delete an jede Bridge in bridges (jede, die es
 *    bestätigt, fällt aus bridges; die übrigen wiederholt, bis sie es bestätigen – ein Besitzer-Link kann gerade weg sein)
 *    → Datenordner weg → Eintrag weg.
 *  - **Abgleich** nach jedem Verbinden eines Besitzer-Links mit tenant.v1: tenant.list → Mandanten der Bridge, die hier
 *    unbekannt sind oder diese Bridge nicht in bridges haben → tenant.delete {logout: true}; Einträge mit dieser Bridge in
 *    bridges, die ihr fehlen (nicht deleting) → tenant.create erneut (leerer Kindprozess: die Logins dieses Netzes gelten als
 *    abgemeldet, der Nutzer bekommt einen Hinweis und meldet sich neu an). Dazu bekommen schlafende Bridges der Instanzen
 *    die neue Vorlage; fehlt einer Instanz eine Bridge mit tenant.v1 (später eingeschaltet), startet sie neu.
 *
 * Grenzen der Mesh-Node: Alle Instanzen kommen von derselben Adresse (README, „Mandanten“) – relay.js zählt offene
 * Tunnel-Token je Adresse (pendingPerIp), das FCM-Gateway Weckrufe je Adresse (perIp); bei vielen Mandanten die Adresse
 * des Gateways an der Node mit --exempt-addresses ausnehmen.
 */
const crypto = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const { JsonFile } = require('./store');
const { TENANT_ID, LinkError } = require('./bridgelink');
const { NAME } = require('./bridges');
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
  /** Gebunden, aber so lange bei keinem Netz angemeldet. */
  noLoginMs: 6 * HOUR,
  /** So lange bei allen Netzen abgemeldet (Login weg bzw. ungültig); Vorwarnung so lange vorher. */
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

/** Mandanten (Konten) je Gateway, wenn nichts anderes gesagt ist (--tenant-max). */
const DEFAULT_MAX = 15;
/** Name der Mandanten-Bridge in der App, wenn nichts anderes gesagt ist (--tenant-name). */
const DEFAULT_NAME = 'MeshUp-Bridge';
/** „Zuletzt aktiv“ höchstens so oft eigens speichern (sonst mit dem nächsten Schreiben bzw. beim Beenden). */
const ACTIVITY_SAVE_MS = 10 * MINUTE;
/** Gescheitertes Löschen höchstens so oft je Mandant ins Protokoll. */
const DELETE_LOG_MS = 30 * MINUTE;
/** Login-Zustände, die „abgemeldet“ heißen (alles andere – verbunden, verbindet, gestört – zählt als angemeldet). */
const LOGGED_OUT = new Set(['LOGGED_OUT', 'BAD_CREDENTIALS']);
const STATES = new Set(['reserved', 'bound', 'deleting']);
/** Fehler von reserve (provision.sock: genau diese Codes). */
const ERRORS = new Set(['full', 'closed', 'busy', 'unknown', 'rate']);
/** Nicht in der Vorlage einer schlafenden Bridge: Mandanten haben keine Anrufe, und tenant.v1 gilt nur am Besitzer-Link. */
const TEMPLATE_DROP_FEATURES = new Set(['call.v2', 'tenant.v1']);
/** … und diese Felder des hello gehören dem Besitzer (sein Matrix-Konto, seine Instanz und seq, sein Call-Link, die Plätze). */
const TEMPLATE_DROP_FIELDS = ['owner', 'instance', 'oldestSeq', 'latestSeq', 'calls', 'tenants'];

const sha256 = (hex) => crypto.createHash('sha256').update(Buffer.from(hex, 'hex')).digest('hex');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms).unref?.());
const short = (id) => String(id).slice(0, 8);
const creatingKey = (id, bridge) => `${id}/${bridge}`;

class TenantError extends Error {
  /** code: full, closed, busy, unknown oder rate (ERRORS). */
  constructor(code, message) {
    super(message);
    this.code = ERRORS.has(code) ? code : 'busy';
  }
}

/** Hat die Instanz einen Netz-Login (irgendeines Netzes), der nicht abgemeldet ist (aus ihrem Spiegel)? */
function hasLogin(gw) {
  return Object.values(gw.state.data.logins || {}).some((l) => l && l.login && !LOGGED_OUT.has(String(l.state || '').toUpperCase()));
}

/**
 * Vorlage einer schlafenden Bridge aus dem hello der Besitzer-Bridge (Netze, Login-Abläufe, caps, Features) – ohne
 * call.v2/calls und tenant.v1/tenants, ohne Besitzer, Instanz und seq. null ohne hello.
 */
function template(hello) {
  if (!hello || typeof hello !== 'object') return null;
  const out = { ...hello };
  for (const k of TEMPLATE_DROP_FIELDS) delete out[k];
  out.features = (Array.isArray(hello.features) ? hello.features : []).filter((f) => !TEMPLATE_DROP_FEATURES.has(f));
  return out;
}

/** Name der Mandanten-Bridge aus --tenant-name; {network} (v1) gibt es nicht mehr – aus „{network}-Bridge“ wird „MeshUp-Bridge“. */
function tenantName(pattern) {
  const n = String(pattern || '').replace(/\{network\}/g, 'MeshUp').trim().slice(0, 64);
  return n || DEFAULT_NAME;
}

class TenantManager {
  /**
   * @param {object} o
   * @param {string} o.dataDir Datenordner des Haupt-Gateways (Registry und tenants/<id>/ darin)
   * @param {import('./gateway').Gateway} o.owner Haupt-Gateway: seine Bridges (Besitzer-Links) und sein Besitzer
   * @param {object} [o.base] Basisoptionen der Mandanten-Gateways (nodes, advertise, wakeHosts, wakeInsecure, netDevices …)
   * @param {string} [o.name] Name der Mandanten-Bridge in der App (--tenant-name, Standard „MeshUp-Bridge“)
   * @param {number} [o.max] höchstens so viele Mandanten (--tenant-max, Standard 15)
   * @param {number} [o.mediaMaxBytes] Medien-Speicher je Mandant (--tenant-media-max)
   * @param {object} [o.limits] Grenzen und Fristen (LIMITS; Tests kürzer)
   * @param {object} [o.gatewayOptions] weitere Optionen für jede Mandanten-Instanz (Tests: wakeConnectMs …)
   * @param {(o: object) => object} [o.createGateway] Gateway-Instanz bauen (Standard new Gateway)
   */
  constructor({ dataDir, owner, base = {}, name = DEFAULT_NAME, max = DEFAULT_MAX, mediaMaxBytes = 256 * 1024 * 1024, limits = {}, gatewayOptions = {}, now = () => Date.now(), log = (m) => console.log(m), createGateway = null }) {
    this.dataDir = dataDir;
    this.owner = owner;
    this.base = base;
    this.name = tenantName(name);
    this.max = Math.max(1, Math.floor(Number(max)) || DEFAULT_MAX);
    this.mediaMaxBytes = mediaMaxBytes;
    this.limits = { ...LIMITS, ...limits };
    this.gatewayOptions = gatewayOptions;
    this.now = now;
    this.log = log;
    this.createGateway = createGateway || ((o) => new (require('./gateway').Gateway)(o));
    // strict: Ohne diese Liste hielte der Abgleich alle Mandanten für unbekannt und meldete sie in ihren Netzen ab.
    this.reg = new JsonFile(path.join(dataDir, 'tenants.json'), { version: 2, open: true, tenants: {} }, { strict: true });
    this.normalize();
    /** id → {gw, started: Promise<gw>} */
    this.instances = new Map();
    /** id → Promise des laufenden Löschens. */
    this.deleting = new Map();
    /** „<id>/<bridge>“, für die gerade tenant.create läuft (der Abgleich lässt sie in Ruhe). */
    this.creating = new Set();
    /** Zeitpunkte der Reservierungen über die Seite (letzte Stunde, nur im Speicher). */
    this.recent = [];
    this.timer = null;
    this.stopped = false;
    /** Besitzer-Link → {on, off} (connected bzw. disconnected). */
    this.listeners = new Map();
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

  /**
   * Registry nach dem Laden prüfen und auf Version 2 bringen: v1-Einträge (bridge, link) → bridges {[bridge]: link};
   * Reservierungen ohne Link aus v1 (Absturz mitten in reserve) löschen – samt der einen Bridge, damit tenant.delete sie
   * erreicht; unbekannte Zustände löschen; geweckte Bridges ohne Socket bzw. Token fallen weg (der Abgleich räumt bei der
   * Bridge auf).
   */
  normalize() {
    const d = this.reg.data;
    if (!d || typeof d !== 'object' || typeof d.tenants !== 'object' || !d.tenants) this.reg.data = { version: 2, open: true, tenants: {} };
    const from = Number(this.reg.data.version) || 1;
    let changed = from !== 2;
    let migrated = 0;
    for (const [id, e] of Object.entries(this.tenants)) {
      if (!TENANT_ID.test(id) || !e || typeof e !== 'object') {
        delete this.tenants[id];
        changed = true;
        continue;
      }
      if ('bridge' in e || 'link' in e) {
        // Version 1: ein Mandant je Bridge.
        const bridge = typeof e.bridge === 'string' ? e.bridge.toLowerCase() : null;
        const bridges = {};
        if (bridge && NAME.test(bridge)) {
          if (e.link?.socket && e.link?.token) bridges[bridge] = { socket: String(e.link.socket), token: String(e.link.token), createdAt: e.createdAt || 0 };
          // Ohne Link: Absturz zwischen Eintragen und tenant.create – löschen, auch bei der Bridge (falls doch angelegt).
          else bridges[bridge] = { socket: null, token: null, createdAt: e.createdAt || 0 };
        }
        if (!e.link && e.state === 'reserved') {
          e.state = 'deleting';
          e.logout ??= false;
        }
        delete e.bridge;
        delete e.link;
        delete e.network;
        delete e.name;
        e.bridges = bridges;
        migrated++;
        changed = true;
      }
      if (!e.bridges || typeof e.bridges !== 'object' || Array.isArray(e.bridges)) {
        e.bridges = {};
        changed = true;
      }
      if (!STATES.has(e.state)) {
        e.logout = e.logout ?? e.state === 'bound';
        e.state = 'deleting';
        changed = true;
      }
      for (const [name, b] of Object.entries(e.bridges)) {
        const ok = NAME.test(name) && b && typeof b === 'object' && (e.state === 'deleting' || (b.socket && b.token));
        if (!ok) {
          delete e.bridges[name];
          changed = true;
        }
      }
    }
    this.reg.data.version = 2;
    this.reg.data.open ??= true;
    if (migrated) this.log(`Mandanten: tenants.json von Version ${from} auf 2 umgestellt (${migrated} Einträge – je Mandant jetzt alle Netze)`);
    if (changed) this.reg.saveNow();
  }

  dirOf(id) {
    return path.join(this.dataDir, 'tenants', id);
  }

  // ---------------------------------------------------------------- Start und Ende

  async start() {
    this.stopped = false;
    const ids = Object.keys(this.tenants);
    if (ids.length) this.log(`Mandanten: ${ids.length} in tenants.json (höchstens ${this.max})`);
    // Besitzer-Links: nach jedem Verbinden abgleichen und die Vorlagen auffrischen (auch, wenn einer schon verbunden ist);
    // Kommen und Gehen ändert, ob schlafende Bridges erreichbar sind.
    for (const conn of this.owner.bridges.list) {
      const l = { on: () => this.onOwnerConnected(conn), off: () => this.onOwnerDisconnected(conn) };
      this.listeners.set(conn, l);
      conn.link.on('connected', l.on);
      conn.link.on('disconnected', l.off);
    }
    await Promise.all(
      Object.entries(this.tenants)
        .filter(([, e]) => e.state !== 'deleting')
        .map(([id, e]) => this.instance(id, e).catch((err) => this.log(`Mandant ${short(id)}: Start gescheitert: ${err.message}`))),
    );
    for (const conn of this.owner.bridges.list) if (conn.link.connected) this.listeners.get(conn).on();
    this.timer = setInterval(() => this.sweep().catch((err) => this.log(`Mandanten: Aufräumen gescheitert: ${err.stack || err}`)), this.limits.sweepMs);
    this.timer.unref?.();
  }

  async stop() {
    this.stopped = true;
    clearInterval(this.timer);
    for (const [conn, l] of this.listeners) {
      conn.link.off('connected', l.on);
      conn.link.off('disconnected', l.off);
    }
    this.listeners.clear();
    const all = [...this.instances.values()];
    this.instances.clear();
    await Promise.all(all.map(async (x) => (await x.started.catch(() => x.gw)).stop?.()));
    this.reg.flush();
  }

  /** Bietet diese Bridge des Haupt-Gateways Mandanten an (tenant.v1 im letzten hello – auch, solange sie getrennt ist)? */
  offers(conn) {
    return !!conn?.knows('tenant.v1');
  }

  /**
   * Bridges einer Mandanten-Instanz in der Reihenfolge des Haupt-Gateways (die erste bekommt Anfragen ohne Hinweis auf ein
   * Netz): geweckte mit Socket und Token ihres Kindprozesses, alle übrigen mit tenant.v1 schlafend mit Vorlage.
   */
  bridgesFor(e) {
    const out = [];
    for (const conn of this.owner.bridges.list) {
      const b = e.bridges?.[conn.name];
      if (b?.socket && b?.token) out.push({ name: conn.name, socketPath: b.socket, token: b.token });
      else if (this.offers(conn)) out.push({ name: conn.name, sleeping: true, hello: template(conn.hello) });
    }
    return out;
  }

  /** Gateway-Instanz des Mandanten (gestartet); einmal je Mandant. */
  instance(id, e = this.tenants[id]) {
    const have = this.instances.get(id);
    if (have) return have.started;
    if (this.stopped) return Promise.reject(new Error('Gateway wird beendet'));
    if (!e || e.state === 'deleting') return Promise.reject(new Error('Mandant wird gelöscht'));
    const bridges = this.bridgesFor(e);
    if (!bridges.length) return Promise.reject(new Error('keine Bridge mit Mandanten (tenant.v1)'));
    let gw;
    try {
      gw = this.createGateway({
        ...this.base,
        ...this.gatewayOptions,
        dataDir: this.dirOf(id),
        bridges,
        callSockets: Object.fromEntries(bridges.map((b) => [b.name, 'auto'])),
        name: this.name,
        mediaMaxBytes: this.mediaMaxBytes,
        compat: false,
        listen: null,
        now: this.now,
        log: (m) => this.log(`Mandant ${short(id)}: ${m}`),
        tenant: { id },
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

  /** Instanz neu starten (eine Bridge mit tenant.v1 kam dazu): stoppen, mit den Bridges von jetzt neu bauen. */
  async restart(id) {
    const x = this.instances.get(id);
    if (x) {
      this.instances.delete(id);
      await Promise.resolve((await x.started.catch(() => x.gw)).stop()).catch(() => {});
    }
    const e = this.tenants[id];
    if (!this.stopped && e && e.state !== 'deleting') await this.instance(id, e);
  }

  hooksFor(id) {
    return {
      accountAllowed: (account) => this.accountAllowed(id, account),
      onBound: (account) => this.onBound(id, account),
      onUnbound: (reason) => this.onUnbound(id, reason),
      onActivity: () => this.onActivity(id),
      wake: (bridge) => this.wake(id, bridge),
      reachable: (bridge) => !!this.owner.bridges.get(bridge)?.link?.tenants,
    };
  }

  // ---------------------------------------------------------------- Besitzer-Links

  /** Ein Besitzer-Link ist (wieder) da: abgleichen (tenant.v1), Vorlagen und Erreichbarkeit in den Instanzen auffrischen. */
  onOwnerConnected(conn) {
    if (this.stopped) return;
    if (conn.link.tenants) this.reconcile(conn).catch((err) => this.log(`Mandanten: Abgleich mit „${conn.name}“ gescheitert: ${err.message}`));
    this.refresh(conn).catch((err) => this.log(`Mandanten: Auffrischen nach „${conn.name}“ gescheitert: ${err.message}`));
  }

  onOwnerDisconnected() {
    if (this.stopped) return;
    for (const x of this.instances.values()) x.started.then((gw) => gw.sleepersChanged()).catch(() => {});
  }

  /**
   * Nach dem Verbinden eines Besitzer-Links: Schlafende Bridges bekommen die neue Vorlage, die Geräte ggf. ein neues
   * NetHello; fehlt einer Instanz diese Bridge (tenant.v1 neu), startet sie neu; Mandanten ohne Instanz (Start scheiterte,
   * etwa ohne jede Bridge mit tenant.v1) starten jetzt.
   */
  async refresh(conn) {
    const offers = this.offers(conn);
    const tpl = offers ? template(conn.hello) : null;
    for (const [id, e] of Object.entries(this.tenants)) {
      if (this.stopped) return;
      if (e.state === 'deleting') continue;
      const x = this.instances.get(id);
      if (!x) {
        if (offers) await this.instance(id, e).catch((err) => this.log(`Mandant ${short(id)}: Start gescheitert: ${err.message}`));
        continue;
      }
      const gw = await x.started.catch(() => null);
      if (!gw || this.instances.get(id) !== x) continue;
      const c = gw.bridges.get(conn.name);
      if (!c && offers) {
        this.log(`Mandant ${short(id)}: Bridge „${conn.name}“ kann jetzt Mandanten – Instanz startet neu`);
        await this.restart(id).catch((err) => this.log(`Mandant ${short(id)}: Neustart gescheitert: ${err.message}`));
        continue;
      }
      if (c?.sleeping && tpl) gw.updateSleeping(conn.name, tpl);
      gw.sleepersChanged();
    }
  }

  // ---------------------------------------------------------------- Haken der Instanzen

  /** Darf dieses Konto den Mandanten binden? true oder „taken“ (Besitzer bzw. schon ein anderer Mandant – egal welche Netze). */
  accountAllowed(id, account) {
    if (this.owner.owner.account && this.owner.owner.account === account) return 'taken';
    const h = sha256(account);
    for (const [other, x] of Object.entries(this.tenants)) {
      if (other !== id && x.state === 'bound' && x.account === h) return 'taken';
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
    this.log(`Mandant ${short(id)} gebunden`);
  }

  /** Kopplung in der App aufgehoben (net-unpair): sofort löschen samt Abmelden in allen Netzen – nach der Quittung. */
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

  /**
   * Schlafende Bridge des Mandanten wecken (Haken wake, net-login-start): tenant.create am Besitzer-Link → {socket, token}
   * in die Registry. Schon geweckt → dasselbe. Wirft LinkError: capacity (alle Plätze dieses Netzes belegt, Meldung für
   * das Gerät), network_error (Besitzer-Link weg bzw. ohne tenant.v1, tenant.create gescheitert), not_allowed (Mandant
   * wird gelöscht).
   */
  async wake(id, bridge) {
    const e = this.tenants[id];
    const gone = () => new LinkError({ code: 'not_allowed', message: 'Diese Anbindung wird gerade entfernt', retryable: false });
    if (this.stopped) throw new LinkError({ code: 'network_error', message: 'Gateway wird beendet', retryable: true });
    if (!e || e.state === 'deleting') throw gone();
    const have = e.bridges[bridge];
    if (have?.socket && have?.token) return { socket: have.socket, token: have.token };
    const conn = this.owner.bridges.get(bridge);
    const t = conn?.link?.tenants;
    if (!t) throw new LinkError({ code: 'network_error', message: `${conn ? conn.title : `Bridge „${bridge}“`} nicht verbunden`, retryable: true });
    const full = () => new LinkError({ code: 'capacity', message: `Für ${conn.label} sind gerade alle Plätze belegt – bitte später noch einmal`, retryable: true });
    if (this.countFor(bridge) >= t.max) {
      this.log(`Mandant ${short(id)}: „${conn.name}“ voll (${t.max} Plätze) – Login abgelehnt`);
      throw full();
    }
    const key = creatingKey(id, bridge);
    this.creating.add(key);
    let link;
    try {
      link = await conn.link.tenantCreate(id);
    } catch (err) {
      if (err.code === 'capacity') {
        this.log(`Mandant ${short(id)}: „${conn.name}“ meldet keinen Platz mehr – Login abgelehnt`);
        throw full();
      }
      // Vielleicht doch angelegt (Zeitüberschreitung): nicht liegen lassen.
      conn.link.tenantDelete(id, false).catch(() => {});
      this.log(`Mandant ${short(id)}: tenant.create bei „${conn.name}“ gescheitert: ${err.message}`);
      throw new LinkError({ code: 'network_error', message: `${conn.title}: Anbindung nicht angelegt (${err.detail || err.message})`, retryable: true });
    } finally {
      this.creating.delete(key);
    }
    if (this.tenants[id] !== e || e.state === 'deleting') {
      conn.link.tenantDelete(id, false).catch(() => {});
      throw gone();
    }
    e.bridges[bridge] = { socket: link.socket, token: link.token, createdAt: this.now() };
    this.reg.saveNow();
    this.log(`Mandant ${short(id)}: bei „${conn.name}“ (${conn.label}) angelegt (${this.countFor(bridge)}/${t.max})`);
    return { socket: link.socket, token: link.token };
  }

  // ---------------------------------------------------------------- Plätze und Reservierung

  /** Einträge mit dieser Bridge in bridges (alle Zustände) – die Bridge zählt sie, bis tenant.delete durch ist. */
  countFor(bridge) {
    return Object.values(this.tenants).filter((e) => e.bridges?.[bridge]).length;
  }

  /** Mandanten, die einen Platz am Gateway belegen (alle außer löschenden). */
  activeCount() {
    return Object.values(this.tenants).filter((e) => e.state !== 'deleting').length;
  }

  openReservations() {
    const now = this.now();
    return Object.values(this.tenants).filter((e) => e.state === 'reserved' && (e.expiresAt || 0) > now).length;
  }

  /**
   * Plätze: free/max am Gateway (Konten; free 0, solange keine Bridge mit tenant.v1 verbunden ist – reserve ginge dann
   * nicht) und je Netz der verbundenen Bridges mit tenant.v1 die freien Plätze (hello.tenants.max minus eigene Zählung).
   */
  capacity() {
    const networks = [];
    for (const conn of this.owner.bridges.list) {
      const t = conn.link?.tenants;
      if (!t) continue;
      const free = Math.max(0, t.max - this.countFor(conn.name));
      for (const n of conn.networks) if (n?.id) networks.push({ network: n.id, name: n.displayName || n.id, free, max: t.max });
    }
    return { open: this.open, free: networks.length ? Math.max(0, this.max - this.activeCount()) : 0, max: this.max, networks };
  }

  /**
   * Neuen Mandanten reservieren: Instanz mit allen Bridges (schlafend) starten, Kopplung. Ein Bridge-Name (v1) wird
   * ignoriert. operator (control.sock): ohne „open“, ohne Grenzen für offene Reservierungen und je Stunde (an --tenant-max
   * gebunden). Liefert {id, link, contact, code, key, expiresAt, name, networks}; wirft TenantError (full, closed, busy,
   * unknown, rate).
   */
  async reserve(_bridge = null, { ttlMs = null, operator = false } = {}) {
    if (this.stopped) throw new TenantError('busy', 'Gateway wird beendet');
    if (!operator && !this.open) throw new TenantError('closed', 'Anbindungen über die Seite sind geschlossen (open off)');
    if (!this.owner.bridges.list.some((c) => c.link?.tenants)) throw new TenantError('unknown', 'Keine verbundene Bridge mit Mandanten (tenant.v1)');
    if (this.activeCount() >= this.max) throw new TenantError('full', `Alle ${this.max} Plätze belegt (--tenant-max)`);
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
    const e = { state: 'reserved', createdAt: now, expiresAt: now + ttl, bridges: {} };
    this.tenants[id] = e;
    this.reg.saveNow();
    let gw;
    try {
      gw = await this.instance(id, e);
    } catch (err) {
      this.log(`Mandant ${short(id)}: Instanz startet nicht (${err.message}) – Reservierung zurückgenommen`);
      this.delete(id, { logout: false, reason: 'Start gescheitert' }).catch(() => {});
      throw new TenantError('busy', `Instanz startet nicht: ${err.message}`);
    }
    if (this.tenants[id] !== e || e.state !== 'reserved') throw new TenantError('busy', 'Reservierung wurde inzwischen gelöscht');
    const p = gw.startPairing({ ttlMs: ttl });
    e.expiresAt = p.expiresAt;
    this.reg.saveNow();
    const networks = [...new Set(gw.bridges.list.flatMap((c) => c.networks.map((n) => n?.id).filter(Boolean)))];
    this.log(`Mandant ${short(id)} reserviert (${this.activeCount()}/${this.max}${operator ? ', Betreiber' : ''}; Netze ${networks.join(', ') || '–'}), Kopplung bis ${new Date(p.expiresAt).toISOString()}`);
    return { id, link: p.bridge, contact: p.contact, code: p.code, key: p.key, expiresAt: p.expiresAt, name: this.name, networks };
  }

  // ---------------------------------------------------------------- Liste und Löschen

  /** Mandanten für `meshup-gateway tenants` – ohne Konten und Token; je Mandant die angelegten (geweckten) Netze. */
  list() {
    return Object.entries(this.tenants).map(([id, e]) => {
      const gw = this.gateway(id);
      const bridges = Object.entries(e.bridges || {}).map(([name, b]) => {
        const c = gw?.bridges.get(name) || this.owner.bridges.get(name);
        return { bridge: name, networks: (c?.networks || []).map((n) => n?.id).filter(Boolean), connected: !!gw?.bridges.get(name)?.connected, createdAt: b.createdAt || 0 };
      });
      return {
        id,
        state: e.state,
        name: this.name,
        key: gw ? gw.myKey.slice(0, 16) : null,
        createdAt: e.createdAt || 0,
        ...(e.state === 'reserved' ? { expiresAt: e.expiresAt || 0 } : {}),
        boundAt: e.boundAt || null,
        lastActivity: e.lastActivity || null,
        loggedIn: !!e.loggedIn,
        loginAt: e.loginAt || null,
        loggedOutAt: e.loggedOutAt || null,
        ...(e.deleteAt ? { deleteAt: e.deleteAt, deleteReason: e.deleteReason } : {}),
        networks: [...new Set(bridges.flatMap((b) => b.networks))],
        bridges,
        devices: gw?.owner.bound ? gw.owner.devices().length : 0,
        connected: bridges.some((b) => b.connected),
      };
    });
  }

  /** Kurz für `meshup-gateway status`. */
  summary() {
    const by = { reserved: 0, bound: 0, deleting: 0 };
    for (const e of Object.values(this.tenants)) by[e.state] = (by[e.state] || 0) + 1;
    const c = this.capacity();
    return { open: this.open, count: Object.keys(this.tenants).length, ...by, free: c.free, max: c.max, networks: c.networks };
  }

  /**
   * Mandanten löschen: state deleting (gespeichert) → Instanz stoppen → tenant.delete {id, logout} an jede Bridge in bridges
   * → Datenordner und Eintrag weg. Ist ein Besitzer-Link gerade weg bzw. scheitert es dort, bleibt es bei deleting (mit den
   * übrigen Bridges) und sweep bzw. das nächste Verbinden versucht es erneut ({ok: true, pending: true}). Unbekannte ID:
   * {ok: true, gone: true}. logout: Standard ja; beim Wiederholen (ohne Angabe) gilt, was beim ersten Mal gesagt wurde.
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
      const nets = Object.keys(e.bridges).join(', ');
      this.log(`Mandant ${short(id)} wird gelöscht (${reason}${e.logout && nets ? ', mit Abmelden im Netz' : ''}${nets ? `; Bridges ${nets}` : ''})`);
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
    const errors = [];
    let pending = false;
    await Promise.all(
      Object.keys(e.bridges).map(async (name) => {
        const conn = this.owner.bridges.get(name);
        if (!conn) {
          this.log(`Mandant ${short(id)}: Bridge „${name}“ nicht mehr eingerichtet – dort nicht gelöscht`);
          delete e.bridges[name];
          return;
        }
        // Besitzer-Link weg bzw. (noch) ohne tenant.v1: später erneut (sweep, nächstes Verbinden).
        if (!conn.link?.tenants) {
          pending = true;
          return;
        }
        try {
          await conn.link.tenantDelete(id, !!e.logout);
          delete e.bridges[name];
          this.reg.saveNow();
        } catch (err) {
          pending = true;
          errors.push(`${name}: ${err.message}`);
        }
      }),
    );
    if (pending) {
      const now = this.now();
      if (errors.length && (!e.deleteLoggedAt || now - e.deleteLoggedAt >= DELETE_LOG_MS)) {
        e.deleteLoggedAt = now;
        this.log(`Mandant ${short(id)}: tenant.delete gescheitert (${errors.join('; ')}) – neuer Versuch später`);
      }
      this.reg.save();
      return { ok: true, pending: true, ...(errors.length ? { error: errors.join('; ') } : {}) };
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

  /** Fristen eines gebundenen Mandanten (siehe Kopf) – über alle Netze: angemeldet = irgendein Login nicht abgemeldet. */
  async checkBound(id, e, gw, now) {
    const L = this.limits;
    let changed = false;
    // Netz-Logins aus dem Spiegel der Instanz (ohne laufende Instanz bleibt der letzte Stand).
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
        this.notice(gw, id, 'warn-loggedout');
      }
      if (now - active >= L.inactiveMs - L.warnInactiveMs && e.warned.inactive !== active) {
        e.warned.inactive = active;
        changed = true;
        this.notice(gw, id, 'warn-inactive');
      }
      if (changed) this.reg.save();
      return;
    }
    if (!e.deleteAt) {
      e.deleteAt = now + L.noticeGraceMs;
      e.deleteReason = reason;
      this.reg.saveNow();
      this.log(`Mandant ${short(id)}: Frist abgelaufen (${reason}) – Hinweis an die Geräte, danach löschen`);
      this.notice(gw, id, reason);
      return;
    }
    if (changed) this.reg.save();
    // Hinweis zugestellt (alle Warteschlangen leer) oder Wartezeit vorbei: löschen.
    const delivered = !!gw && gw.owner.bound && gw.owner.devices().every((d) => gw.queue.count(d) === 0);
    if (now >= e.deleteAt || delivered) await this.delete(id, { logout: true, reason: e.deleteReason || reason });
  }

  /** Hinweis an alle Geräte des Mandanten (weckt); network: Netz für „reset“. */
  notice(gw, id, kind, network = null) {
    if (!gw?.owner.bound) return;
    const L = this.limits;
    const days = (ms) => Math.round(ms / DAY);
    const where = 'Einstellungen → Erweitert → Verbundene Netze';
    const name = this.name;
    const net = network || 'dem Netz';
    const text = {
      nologin: `Diese Anbindung („${name}“) wird jetzt entfernt: In den ${Math.round(L.noLoginMs / HOUR)} Stunden nach der Kopplung gab es bei keinem Netz eine Anmeldung. Eine neue Anbindung bekommst du dort, wo du diese bekommen hast.`,
      loggedout: `Diese Anbindung („${name}“) wird jetzt entfernt: Du warst ${days(L.loggedOutMs)} Tage bei keinem Netz angemeldet.`,
      inactive: `Diese Anbindung („${name}“) wird jetzt entfernt: Seit ${days(L.inactiveMs)} Tagen hat sich keines deiner Geräte gemeldet.`,
      'warn-loggedout': `Du bist bei keinem Netz mehr angemeldet. Melde dich unter ${where} wieder an – sonst wird diese Anbindung in ${days(L.warnLoggedOutMs) || 1} Tag(en) entfernt.`,
      'warn-inactive': `Seit ${days(L.inactiveMs - L.warnInactiveMs)} Tagen hat sich keines deiner Geräte bei dieser Bridge gemeldet. Ohne Lebenszeichen (MeshUp öffnen genügt) wird die Anbindung in ${days(L.warnInactiveMs)} Tagen entfernt.`,
      reset: `Die Anbindung an ${net} musste bei der Bridge neu angelegt werden. Bitte melde dich unter ${where} erneut bei ${net} an.`,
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
   * Nach dem Verbinden eines Besitzer-Links (tenant.v1): tenant.list mit der Registry abgleichen. Bei der Bridge, aber hier
   * unbekannt (und ohne Datenordner) bzw. ohne diese Bridge in bridges → dort löschen (mit Abmelden); in bridges, aber der Bridge fehlend (nicht
   * deleting) → neu anlegen; deleting → Löschen fortsetzen.
   */
  async reconcile(conn) {
    if (this.stopped || !conn.link?.tenants) return;
    const { tenants } = await conn.link.tenantList();
    const there = new Set(tenants.map((t) => t.id));
    const jobs = [];
    for (const t of tenants) {
      if (this.tenants[t.id]?.bridges?.[conn.name] || this.creating.has(creatingKey(t.id, conn.name))) continue;
      if (!this.tenants[t.id] && fs.existsSync(this.dirOf(t.id))) {
        // Hier liegen noch seine Daten: Dann fehlt er nur in tenants.json (Datei weg, alte Sicherung) – nichts Unwiderrufliches tun.
        this.log(`Mandanten: ${short(t.id)} steht nicht in tenants.json, seine Daten liegen aber noch hier – bei „${conn.name}“ nicht gelöscht. tenants.json aus einer Sicherung zurückholen oder den Ordner ${this.dirOf(t.id)} entfernen`);
        continue;
      }
      const why = this.tenants[t.id] ? 'ist dort nicht angelegt' : 'gibt es nur bei der Bridge';
      this.log(`Mandanten: ${short(t.id)} ${why} „${conn.name}“ – wird dort gelöscht (mit Abmelden)`);
      jobs.push(conn.link.tenantDelete(t.id, true).catch((err) => this.log(`Mandanten: Löschen von ${short(t.id)} bei „${conn.name}“ gescheitert: ${err.message}`)));
    }
    const now = this.now();
    for (const [id, e] of Object.entries(this.tenants)) {
      if (!e.bridges?.[conn.name] || this.creating.has(creatingKey(id, conn.name))) continue;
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
      const key = creatingKey(id, conn.name);
      this.creating.add(key);
      jobs.push(
        conn.link
          .tenantCreate(id)
          .then((link) => this.relink(id, e, conn, link))
          .catch((err) => this.log(`Mandanten: Neuanlegen von ${short(id)} bei „${conn.name}“ gescheitert: ${err.message}`))
          .finally(() => this.creating.delete(key)),
      );
    }
    await Promise.all(jobs);
  }

  /**
   * Mandant bei einer Bridge neu angelegt: neuer Socket bzw. Token für deren Link in der Instanz (er verbindet neu), die
   * Logins dieser Bridge im Spiegel gelten als abgemeldet, Hinweis an die Geräte.
   */
  async relink(id, e, ownerConn, link) {
    const name = ownerConn.name;
    if (this.tenants[id] !== e || e.state === 'deleting') return;
    e.bridges[name] = { socket: link.socket, token: link.token, createdAt: this.now() };
    this.reg.saveNow();
    const x = this.instances.get(id);
    if (!x) {
      await this.instance(id, e);
      return;
    }
    const gw = await x.started;
    const conn = gw.bridges.get(name);
    if (!conn) {
      await this.restart(id);
      return;
    }
    if (conn.sleeping) gw.awaken(conn, link);
    else {
      conn.socketPath = link.socket;
      conn.token = link.token;
      conn.data.socket = link.socket;
      if (conn.link) {
        conn.link.socketPath = link.socket;
        conn.link.token = link.token;
        conn.link.reconnect();
      }
    }
    const st = gw.state.data;
    let reset = false;
    for (const l of gw.bridges.loginsOf(conn)) {
      if (!l?.login || LOGGED_OUT.has(String(l.state || '').toUpperCase())) continue;
      const next = { ...l, state: 'LOGGED_OUT', error: 'tenant-reset', message: 'Anbindung neu angelegt – bitte neu anmelden', at: this.now() };
      st.logins[l.login] = next;
      gw.deliver({ forNet: translate.netState(next), forCompat: null, kind: 'net' });
      reset = true;
    }
    if (reset) gw.state.save('mirror');
    if (e.state === 'bound') this.notice(gw, id, 'reset', ownerConn.label);
  }
}

module.exports = { TenantManager, TenantError, LIMITS, hasLogin, template, tenantName, ERRORS, DEFAULT_MAX, DEFAULT_NAME };
