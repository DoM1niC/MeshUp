'use strict';

/**
 * Bridge-Gateway (Plan „MeshUp-Bridges“ §5.1, §5.9, §10 P2): ein vollwertiger MeshUp-Teilnehmer mit eigenem Schlüssel B,
 * der den Bridge-Link der Bridge (meshup-bridge, Go, AGPL) in MeshUp-Umschläge an alle Geräte des Besitzerkontos A
 * übersetzt – und zurück.
 *
 *   meshup-bridge ──(Unix-Socket, CBOR, seq/ack)── Gateway ──(Noise X/XX, Payloads)── Geräte von A
 *
 *  - Für A ist die Bridge ein gewöhnlicher **Kontakt** (Plan §4.4): Hello, Profil, Umschläge mit Quittung. Zweitgeräte
 *    schicken ihr ihre signierte Geräteliste in der Absender-Hülle (mdd), das Hauptgerät als Payload bzw. Frame DEVICES.
 *  - **Zustellung**: jedes Ereignis an jedes wirksame Gerät von A (Fan-out mit Mehrgeräte-Hülle md, ohne Liste ein Umschlag
 *    an A), je Gerät in eine verschlüsselte Warteschlange (queue.js, 14 Tage) und sofort über eine bestehende Verbindung;
 *    schläft das Gerät, ein Weckruf an seine Push-Adresse (waker.js, höchstens alle 30 s, stille Einträge wecken nie).
 *    Bekam das Gerät einen Umschlag schon, quittierte ihn aber nicht, weckt das Gateway seinetwegen nur noch selten
 *    ([REWAKE_MS], dann gar nicht mehr) – sonst weckte ein Umschlag, den die App nicht verarbeiten kann, das Handy jede
 *    Minute, bis er nach 14 Tagen abläuft.
 *  - **Form je Gerät**: Geräte mit Hello.FEATURE_NETWORKS bekommen die Net*-Payloads (P3), alle anderen – nur im
 *    Kompatibilitätsmodus – Textnachrichten „[WA] Name: Text“ (compat.js, Übergang bis P3, Standard aus).
 *  - **Berechtigung**: Gebunden wird A beim ersten gültigen Kontakt mit dem Kopplungsgeheimnis (pairing.js). Danach nimmt
 *    das Gateway nur von A und den Geräten seiner gültig signierten Liste etwas an; Widerrufene werden abgewiesen.
 *  - **Bridge-Link** (bridgelink.js): alle dauerhaften Nachrichten werden erst in die Warteschlangen übernommen, dann
 *    bestätigt; der Spiegel der Chats, Ghosts und Logins (state.json) dient dem Schnappschuss für neue Geräte.
 */
const crypto = require('node:crypto');
const path = require('node:path');
const envelope = require('../mesh/envelope');
const payload = require('../mesh/payload');
const devicelist = require('../mesh/devicelist');
const { FrameType } = require('../mesh/securelink');
const { EnvelopeQueue } = require('./queue');
const { Owner, FEATURE_DEVICE_LISTS, FEATURE_MULTI_DEVICE, FEATURE_DEVICE_SYNC } = require('./owner');
const { Pairing, secretFromText, links } = require('./pairing');
const { BridgeLink } = require('./bridgelink');
const { Peers } = require('./peers');
const { Waker } = require('./waker');
const { JsonFile, SeenStore, loadIdentity, ensureDir } = require('./store');
const translate = require('./translate');
const { Compat } = require('./compat');

const VERSION = '0.1.0';
/** Was das Gateway im Hello und in Hüllen nennt: Gerätelisten, Absender-Hülle (mdd), Push-Adressen je Gerät. */
const FEATURES = FEATURE_DEVICE_LISTS | FEATURE_MULTI_DEVICE | FEATURE_DEVICE_SYNC;
const MAX_CLOCK_SKEW_MS = 24 * 3600 * 1000;
const MAX_TTL_MS = 31 * 24 * 3600 * 1000;
const LOGIN_TTL_MS = 10 * 60 * 1000;
const DIRECT_PUSH_LIMIT = 500;
const INVENTORY_LIMIT = 1000;
const SWEEP_MS = 60000;
const PRE_PAIRING_MS = 15 * 60 * 1000;
/** So weit zurück gehen beim Verbindungsaufbau die eigenen Quittungen noch einmal raus. */
const DONE_SYNC_MS = 24 * 3600 * 1000;
/** Netz-Ereignisse in einem Umschlag: lieber teilen als zu groß werden (Envelope.MAX_SIZE 768 KiB). */
const BACKFILL_BUDGET = 512 * 1024;
/**
 * Erneut wecken für Umschläge, die das Gerät schon bekam, aber nicht quittierte (ab der Übergabe bzw. dem letzten solchen
 * Weckruf): nach 1, 5, 15 und 60 Minuten, danach nicht mehr. Neues Weckendes weckt wie immer; eine Quittung des Geräts
 * fängt wieder von vorn an.
 */
const REWAKE_MS = [60 * 1000, 5 * 60 * 1000, 15 * 60 * 1000, 60 * 60 * 1000];

const newId = () => crypto.randomUUID();

class Gateway {
  /**
   * @param {object} o
   * @param {string} o.dataDir Zustandsverzeichnis (Schlüssel B, owners.json, queue/ …)
   * @param {string[]} [o.nodes] Mesh-Nodes host:port (Steuerverbindung, Tunnel)
   * @param {string|null} [o.listen] LAN-Server host:port (optional)
   * @param {string[]} [o.advertise] Adressen für den Kopplungslink (a=…)
   * @param {string|null} [o.bridgeSocket] Unix-Socket des Bridge-Links
   * @param {string} [o.bridgeToken] Kopplungsgeheimnis des Bridge-Links (link.token der Bridge)
   * @param {string} [o.name] Name des Kontakts in der App
   * @param {boolean} [o.compat] Kompatibilitätsmodus (Standard aus)
   * @param {boolean} [o.wakeInsecure] Weckrufe auch an http:// (Tests, lokaler ntfy)
   * @param {string[]} [o.wakeHosts] nur an diese Rechner wecken (leer = alle)
   */
  constructor(o) {
    this.o = o;
    this.now = o.now || (() => Date.now());
    this.log = o.log || ((m) => console.log(m));
    ensureDir(o.dataDir);
    this.identity = loadIdentity(o.dataDir);
    this.myKey = this.identity.publicKey.toString('hex');
    this.myTag = envelope.tagFor(this.identity.publicKey).toString('hex');
    this.name = o.name || 'MeshUp-Bridge';
    this.owner = new Owner(path.join(o.dataDir, 'owners.json'), { now: this.now, log: this.log });
    this.pairing = new Pairing(path.join(o.dataDir, 'pairing.json'), { now: this.now, log: this.log });
    this.seen = new SeenStore(path.join(o.dataDir, 'seen.json'), this.now);
    this.state = new JsonFile(path.join(o.dataDir, 'state.json'), {});
    const st = this.state.data;
    st.link ??= { instance: '', lastSeq: 0 };
    st.bridge ??= null;
    st.chats ??= {};
    st.ghosts ??= {};
    st.logins ??= {};
    st.held ??= {};
    st.outbox ??= {};
    st.compat ??= {};
    this.queue = new EnvelopeQueue({ dir: path.join(o.dataDir, 'queue'), secret: this.identity.privateKey, now: this.now, log: this.log });
    this.waker = new Waker({
      fetch: o.fetch,
      now: this.now,
      interval: o.wakeIntervalMs,
      insecure: !!o.wakeInsecure,
      hosts: o.wakeHosts || [],
      log: this.log,
      onGone: (device) => this.owner.setPush(device, null),
    });
    this.compat = new Compat(this, st.compat, { enabled: !!o.compat });
    this.peers = new Peers({
      identity: this.identity,
      hello: () => this.hello(),
      nodes: o.nodes || [],
      listen: o.listen || null,
      log: this.log,
      shouldConnect: (key) => this.owner.isOwnerDevice(key),
      watchKeys: () => this.owner.devices(),
    });
    this.peers.on('session', (s) => this.onSession(s));
    this.peers.on('session-closed', (s) => this.onSessionClosed(s));
    this.peers.on('frame', (s, type, body) => this.onFrame(s, type, body).catch((err) => this.log(`Frame ${type} von ${s.key.slice(0, 8)}: ${err.stack || err}`)));
    this.bridge = o.bridgeSocket
      ? new BridgeLink({
          socketPath: o.bridgeSocket,
          token: o.bridgeToken || '',
          client: `meshup-gateway/${VERSION}`,
          state: st.link,
          saveState: (s) => {
            st.link = s;
            this.state.flush();
          },
          onDurable: (msg) => this.onBridgeDurable(msg),
          onSnapshotItem: (msg) => this.onBridgeDurable(msg, { snapshot: true }),
          log: this.log,
        })
      : null;
    if (this.bridge) {
      this.bridge.on('connected', (hello) => this.onBridgeConnected(hello));
      this.bridge.on('disconnected', () => this.onBridgeDisconnected());
      this.bridge.on('volatile', (msg) => this.onBridgeVolatile(msg));
    }
    /** Vor der Kopplung empfangene Push-Adressen und Gerätelisten je Gerät (nur im Speicher, 15 min). */
    this.prePairing = new Map();
    /** Umschlag-IDs, die gerade verarbeitet werden (doppelt ankommend). */
    this.processing = new Set();
    /** Laufende Übertragungen der Warteschlange je Verbindung. */
    this.flushing = new Map();
    /** Umschlag-ID → wann er dem Gerät zuerst über eine Verbindung übergeben wurde (nur im Speicher). */
    this.handed = new Map();
    /** Gerät → {n, at}: Weckrufe für übergebene, unquittierte Umschläge seit der letzten Quittung ([REWAKE_MS]). */
    this.rewakes = new Map();
  }

  /**
   * Bekommt das Gerät Net*-Payloads? Ja, wenn es Hello.FEATURE_NETWORKS nennt – oder mit --net-devices all (nur zum
   * Prüfen, dass ältere Apps die Typen still verwerfen; sie bekommen dann keinen Text im Kompatibilitätsmodus).
   */
  speaksNet(device) {
    return this.o.netDevices === 'all' || this.owner.speaksNet(device);
  }

  /** Eigenes Hello: ein Kontakt, der nichts für andere weiterreicht. */
  hello() {
    return { name: this.name, about: 'Bridge', relay: false, features: FEATURES };
  }

  async start() {
    await this.peers.start();
    this.bridge?.start();
    this.sweeper = setInterval(() => this.sweep(), SWEEP_MS);
    this.sweeper.unref?.();
    this.log(`MeshUp-Gateway ${VERSION} „${this.name}“, Schlüssel ${this.myKey}`);
    this.log(this.owner.bound ? `Besitzer ${this.owner.account.slice(0, 12)} mit ${this.owner.devices().length} Gerät(en)` : 'Noch kein Besitzer – koppeln mit: meshup-gateway pair');
    if (this.peers.lanPort) this.log(`LAN: ${this.o.listen} (Port ${this.peers.lanPort})`);
    if (this.compat.enabled) this.log('Kompatibilitätsmodus an: Netz-Nachrichten gehen als Text an Apps ohne Bridge-Unterstützung');
  }

  async stop() {
    clearInterval(this.sweeper);
    this.peers.stop();
    this.bridge?.stop();
    this.waker.close();
    this.state.flush();
    this.owner.json.flush();
    this.seen.json.flush();
  }

  // ---------------------------------------------------------------- Kopplung

  /** Neue Kopplung (meshup-gateway pair): Geheimnis, Links, Ablauf. */
  startPairing({ ttlMs, replace = false } = {}) {
    if (this.owner.bound && !replace) throw new Error(`Schon gekoppelt mit ${this.owner.account.slice(0, 12)} – neu koppeln nur mit --replace`);
    const { secret, expiresAt } = this.pairing.start({ ttlMs, replace });
    return { ...links({ bridgeKey: this.identity.publicKey, secret, addresses: this.o.advertise || this.o.nodes || [], name: this.name }), expiresAt, key: this.myKey };
  }

  /**
   * Erstes gültiges Geheimnis: Konto binden, vorstellen, begrüßen. learned = was über das Gerät schon bekannt ist
   * (Fähigkeiten aus Hello bzw. Hülle, Push-Adresse, Geräteliste) – vor dem Schnappschuss übernommen.
   */
  async bindOwner(account, device, secret, how, learned = {}) {
    const v = this.pairing.verify(secret);
    if (!v.ok) {
      this.log(`Kopplung von ${account.slice(0, 12)} abgelehnt: ${v.reason}`);
      return { ok: false, reason: v.reason };
    }
    const old = this.owner.account;
    if (old && old !== account) for (const d of this.owner.devices()) this.queue.clear(d);
    this.owner.bind(account);
    this.compat.reset();
    this.state.flush();
    if (learned.list) this.owner.receiveList(learned.list, device);
    if (learned.helloFeatures) this.owner.setFeatures(device, learned.helloFeatures, { fromHello: true });
    if (learned.features) this.owner.setFeatures(device, learned.features);
    if (learned.push) this.owner.setPush(device, learned.push);
    this.peers.updateWatch();
    this.log(`Gekoppelt (${how}) mit Konto ${account.slice(0, 12)} über Gerät ${device.slice(0, 8)}`);
    this.sendProfile();
    // Apps mit Net*-Payloads zeigen die Kopplung in „Verbundene Netze“ (NetResult), ältere bekommen den Hinweis als Text.
    const greeting =
      `✓ Gekoppelt mit „${this.name}“. Diese Bridge nimmt ab jetzt nur noch von deinen Geräten Nachrichten an.` +
      (this.compat.enabled ? '\n\nKompatibilitätsmodus ist an: Netz-Nachrichten erscheinen hier als Text. /hilfe zeigt die Befehle.' : '\n\n/hilfe zeigt die Befehle.');
    this.deliver({
      forNet: { $type: 'net-result', id: 'net-pair', ok: true, data: JSON.stringify({ key: this.myKey }) },
      forCompat: { $type: 'msg', id: newId(), sentAt: this.now(), text: greeting },
      kind: 'text',
    });
    for (const d of this.owner.devices()) if (this.speaksNet(d)) this.sendSnapshot(d);
    return { ok: true };
  }

  // ---------------------------------------------------------------- Zustellung an die Geräte des Besitzers

  /**
   * Umschläge an die Geräte des Besitzers. forNet/forCompat: Payload für Geräte mit bzw. ohne Net*-Payloads (null = für
   * diese nichts); all: für alle gleich. only: nur an diese Geräte. wake: darf wecken. ttl: Lebensdauer.
   */
  deliver({ all = null, forNet = all, forCompat = all, only = null, wake = false, ttl = envelope.TTL_MS, kind = '', ref = null }) {
    const targets = this.owner.targets();
    if (!targets) return [];
    const ids = [];
    for (const device of targets.keys) {
      if (only && !only.includes(device)) continue;
      const p = this.speaksNet(device) ? forNet : forCompat;
      if (!p) continue;
      const inner = payload.encodePayload(p);
      const bytes = targets.single ? inner : payload.encodePayload({ $type: 'md', listVersion: targets.listVersion, inner, features: FEATURES });
      ids.push(this.enqueue(device, bytes, { wake, ttl, kind, ref }));
    }
    return ids;
  }

  enqueue(device, bytes, { wake, ttl, kind, ref }) {
    const now = this.now();
    const { envelope: env } = envelope.seal(this.identity, Buffer.from(device, 'hex'), bytes, now, ttl);
    const id = env.id.toString('hex');
    this.queue.add(device, id, env.encode(), { expiresAt: env.expiresAt, ackHash: env.ackHash.toString('hex'), wake, kind, ref });
    if (this.peers.hasSession(device)) this.flushDevice(device);
    else {
      this.peers.requestTunnel(device);
      if (wake) this.wake(device);
    }
    return id;
  }

  /**
   * Gerät wecken, wenn für es etwas Weckendes wartet ([since]: eingereiht ab dann). Hat es alles davon schon bekommen und
   * nur nicht quittiert, zählt der Weckruf als erneuter ([REWAKE_MS]) und wird nicht aufgeschoben.
   */
  wake(device, since = 0) {
    const push = this.owner.info(device)?.push;
    if (!push || !this.wakeNeeded(device, since)) return;
    if (this.hasFresh(device, since)) {
      this.waker.wake(device, push, () => !this.peers.hasSession(device) && this.wakeNeeded(device));
      return;
    }
    if (!this.waker.wake(device, push, () => false)) return;
    const r = this.rewakes.get(device) || { n: 0, at: 0 };
    r.n++;
    r.at = this.now();
    this.rewakes.set(device, r);
    this.log(`Gerät ${device.slice(0, 8)} quittiert Übergebenes nicht – erneuter Weckruf ${r.n}/${REWAKE_MS.length}`);
  }

  /** Wartet für das Gerät Weckendes (ab [since] eingereiht), das es noch nie über eine Verbindung bekam? */
  hasFresh(device, since = 0) {
    return this.queue.list(device).some((e) => e.wake && e.queuedAt >= since && !this.handed.has(e.id));
  }

  /**
   * Soll das schlafende Gerät geweckt werden? Ja für Weckendes, das es noch nicht bekam. Bekam es alles schon (nur die
   * Quittung fehlt – es schlief gleich wieder ein, oder die App kann den Umschlag nicht verarbeiten), nur noch nach den
   * Abständen aus [REWAKE_MS], danach nicht mehr: Die Umschläge bleiben und gehen mit, sobald es sich wieder verbindet.
   */
  wakeNeeded(device, since = 0) {
    const waiting = this.queue.list(device).filter((e) => e.wake && e.queuedAt >= since);
    if (!waiting.length) return false;
    if (waiting.some((e) => !this.handed.has(e.id))) return true;
    const r = this.rewakes.get(device) || { n: 0, at: 0 };
    const gap = REWAKE_MS[r.n];
    if (gap === undefined) return false;
    const last = Math.max(r.at, ...waiting.map((e) => this.handed.get(e.id)));
    return this.now() - last >= gap;
  }

  /** Warteschlange eines Geräts über seine Verbindung leeren (Umschläge direkt, wie MeshEngine.onLinkUp). */
  flushDevice(device) {
    const s = this.peers.session(device);
    if (!s) return;
    if (this.flushing.get(s)) {
      this.flushing.set(s, 'again');
      return;
    }
    this.flushing.set(s, true);
    (async () => {
      try {
        do {
          this.flushing.set(s, true);
          for (const e of this.queue.list(device)) {
            if (!s.usable) return;
            if (s.known.has(e.id)) continue;
            const bytes = this.queue.read(e.id);
            if (!bytes) continue;
            s.known.add(e.id);
            await s.link.sendAsync(FrameType.ENVELOPE, bytes);
            if (!this.handed.has(e.id)) this.handed.set(e.id, this.now());
          }
        } while (this.flushing.get(s) === 'again');
      } finally {
        this.flushing.delete(s);
      }
    })();
  }

  sendDone(entries, except = null) {
    if (!entries.length) return;
    const body = Buffer.concat(entries.flatMap(([id, secret]) => [Buffer.from(id, 'hex'), secret]));
    for (const s of this.peers.sessions.values()) if (s !== except && s.usable) s.send(FrameType.DONE, body);
  }

  /** Text vom Gateway an alle Geräte (Begrüßung, Antworten auf Befehle). */
  sendText(text, { only = null, wake = false, replyTo = null } = {}) {
    return this.deliver({ all: { $type: 'msg', id: newId(), sentAt: this.now(), text, ...(replyTo ? { replyTo } : {}) }, only, wake, kind: 'text' });
  }

  sendProfile(only = null) {
    this.deliver({ all: { $type: 'profile', name: this.name, about: 'Bridge', version: this.owner.data.profileVersion || 1 }, only, kind: 'profile' });
  }

  netHello() {
    const b = this.state.data.bridge;
    const ours = new Set(require('./bridgelink').FEATURES);
    return {
      $type: 'net-hello',
      version: b?.version || '',
      sourceUrl: b?.sourceUrl || '',
      upstream: b?.upstream || {},
      networks: (b?.networks || []).map((n) => ({
        id: n.id,
        displayName: n.displayName || n.id,
        loginFlows: (n.loginFlows || []).map((f) => ({ id: f.id, name: f.name || f.id, description: f.description || '' })),
        caps: n.caps ? JSON.stringify(n.caps) : null,
      })),
      gateway: VERSION,
      connected: !!this.bridge?.connected,
      features: (b?.features || []).filter((f) => ours.has(f)),
      owner: b?.owner || '',
    };
  }

  /** Schnappschuss für ein Gerät mit Net*-Payloads (Plan §5.9): NetHello, Zustände, Chats, Ghosts – still. */
  sendSnapshot(device) {
    const st = this.state.data;
    const only = [device];
    this.deliver({ forNet: this.netHello(), forCompat: null, only, kind: 'snapshot' });
    for (const s of Object.values(st.logins)) this.deliver({ forNet: translate.netState(s), forCompat: null, only, kind: 'snapshot' });
    for (const c of Object.values(st.chats)) this.deliver({ forNet: translate.netChat(c), forCompat: null, only, kind: 'snapshot' });
    for (const g of Object.values(st.ghosts)) this.deliver({ forNet: translate.netGhost(g), forCompat: null, only, kind: 'snapshot' });
    const info = this.owner.info(device);
    if (info) {
      info.snapshotAt = this.now();
      this.owner.json.save();
    }
  }

  // ---------------------------------------------------------------- Verbindungen

  onSession(s) {
    const device = s.key;
    if (this.owner.isOwnerDevice(device)) {
      this.owner.setFeatures(device, s.hello.features || 0, { fromHello: true });
      this.owner.seen(device);
      this.waker.connected(device);
      // Hello nennt eine neuere Geräteliste: anfragen (DeviceLists.linkUp).
      if (this.owner.bound && (s.hello.devices || 0) > this.owner.listVersion) s.send(FrameType.DEVICES_REQUEST);
      // Linkprofil anfragen: Es trägt die Push-Adresse dieses Geräts (die App schickt sie nur Kontakten).
      s.send(FrameType.PROFILE_REQUEST);
      if (this.speaksNet(device) && !this.owner.info(device)?.snapshotAt) this.sendSnapshot(device);
    }
    this.flushDevice(device);
    // Quittungen der letzten Zeit (MeshEngine.onLinkUp, Schritt 3): Ging eine verloren, weil die Verbindung gerade
    // wechselte, wartet das Gerät sonst bis zum nächsten Neuverbinden.
    const recent = this.seen.recent(this.now() - DONE_SYNC_MS);
    for (let i = 0; i < recent.length; i += 1000) s.send(FrameType.DONE, Buffer.concat(recent.slice(i, i + 1000).flatMap(([id, secret]) => [Buffer.from(id, 'hex'), secret])));
    // Inventar der übrigen Warteschlangen: Geräte mit Weiterleitung nehmen sie für die anderen eigenen Geräte mit.
    const others = this.owner
      .devices()
      .filter((d) => d !== device)
      .flatMap((d) => this.queue.list(d))
      .slice(-INVENTORY_LIMIT);
    if (others.length) s.send(FrameType.INVENTORY, Buffer.concat(others.map((e) => Buffer.concat([Buffer.from(e.id, 'hex'), envelope.tagFor(Buffer.from(this.queue.owner.get(e.id), 'hex'))]))));
  }

  onSessionClosed(s) {
    // Wartet noch etwas Weckendes, gleich wecken (das Gerät schläft vermutlich ein) – Übergebenes nur nach REWAKE_MS.
    if (this.owner.isOwnerDevice(s.key)) this.wake(s.key, s.since);
  }

  async onFrame(s, type, body) {
    switch (type) {
      case FrameType.ENVELOPE:
        await this.onEnvelope(s, body);
        break;
      case FrameType.INVENTORY: {
        const want = [];
        for (let i = 0; i + 32 <= body.length; i += 32) {
          const id = body.subarray(i, i + 16).toString('hex');
          const tag = body.subarray(i + 16, i + 32).toString('hex');
          s.known.add(id);
          if (tag === this.myTag && !this.seen.get(id) && !this.processing.has(id) && !this.state.data.held[id]) want.push(id);
        }
        if (want.length) s.send(FrameType.WANT, Buffer.concat(want.slice(0, 1000).map((id) => Buffer.from(id, 'hex'))));
        break;
      }
      case FrameType.WANT:
        for (let i = 0; i + 16 <= body.length; i += 16) {
          const id = body.subarray(i, i + 16).toString('hex');
          const bytes = this.queue.read(id);
          if (bytes && !s.known.has(id)) {
            s.known.add(id);
            s.send(FrameType.ENVELOPE, bytes);
          }
        }
        break;
      case FrameType.DONE:
        this.onDone(s, body);
        break;
      case FrameType.PROFILE_REQUEST:
        s.send(FrameType.PROFILE, payload.encodeClass('LinkProfile', { name: this.name, about: 'Bridge' }));
        break;
      case FrameType.PROFILE: {
        let p;
        try {
          p = payload.decodeClass('LinkProfile', body);
        } catch {
          break;
        }
        if (p.pushEndpoint) this.owner.setPush(s.key, p.pushEndpoint);
        break;
      }
      case FrameType.DEVICES: {
        const signed = devicelist.decodeSigned(body);
        if (signed) this.receiveList(signed, s.key);
        break;
      }
      case FrameType.NET_SIGNAL: {
        if (!this.owner.isOwnerDevice(s.key) || !this.bridge?.connected) break;
        try {
          const sig = payload.decodeClass('NetSignal', body);
          this.bridge.notify('net.typing', { chatId: sig.chatId, typing: sig.typing, ...(sig.recording ? { recording: true } : {}) });
        } catch {
          // kaputt: überlesen
        }
        break;
      }
      default:
        break; // Tippen, Präsenz, Anrufe, Dateien … kennt die Bridge (noch) nicht
    }
  }

  onDone(s, body) {
    const confirmed = [];
    for (let i = 0; i + 48 <= body.length; i += 48) {
      const id = body.subarray(i, i + 16).toString('hex');
      const secret = Buffer.from(body.subarray(i + 16, i + 48));
      s.known.add(id);
      const e = this.queue.entry(id);
      if (!e || !envelope.verifyAck(Buffer.from(e.ackHash, 'hex'), secret)) continue;
      this.queue.remove(id);
      this.handed.delete(id);
      // Das Gerät quittiert wieder: erneute Weckrufe fangen von vorn an.
      this.rewakes.delete(e.device);
      confirmed.push([id, secret]);
      this.compat.onDelivered(e);
    }
    // Andere Geräte mit einer Kopie (Weiterleitung) dürfen sie verwerfen.
    this.sendDone(confirmed, s);
  }

  receiveList(signed, fromDevice) {
    const before = new Set(this.owner.devices());
    const r = this.owner.receiveList(signed, fromDevice);
    if (!r.changed) return r;
    for (const d of r.newlyRevoked) this.queue.clear(d);
    this.peers.updateWatch();
    // Neue Geräte: Profil (Name des Kontakts) und – mit Net*-Payloads – den Schnappschuss.
    for (const d of this.owner.devices()) {
      if (before.has(d)) continue;
      this.sendProfile([d]);
    }
    for (const d of r.newlyRevoked) this.peers.session(d)?.close();
    return r;
  }

  // ---------------------------------------------------------------- Umschläge an B

  async onEnvelope(s, bytes) {
    let env;
    try {
      env = envelope.Envelope.decode(bytes);
    } catch {
      return;
    }
    const id = env.id.toString('hex');
    s.known.add(id);
    const now = this.now();
    if (env.expiresAt <= now || env.createdAt > now + MAX_CLOCK_SKEW_MS || env.expiresAt > now + MAX_TTL_MS) return;
    if (!envelope.hasValidId(env)) return;
    // Das Gateway reicht nichts weiter: nur, was an B geht.
    if (env.tag.toString('hex') !== this.myTag) return;
    const done = this.seen.get(id);
    if (done) {
      s.send(FrameType.DONE, Buffer.concat([env.id, done]));
      return;
    }
    if (this.processing.has(id) || this.state.data.held[id]) return;
    let opened;
    try {
      opened = envelope.open(this.identity, env);
    } catch (err) {
      this.log(`Umschlag ${id.slice(0, 8)} ließ sich nicht öffnen: ${err.message}`);
      return;
    }
    this.processing.add(id);
    let outcome;
    try {
      outcome = await this.onContent(opened.senderKey.toString('hex'), opened.payload, { envelopeId: id, ackSecret: opened.ackSecret, expiresAt: env.expiresAt, session: s });
    } catch (err) {
      this.log(`Umschlag ${id.slice(0, 8)}: Verarbeitung fehlgeschlagen – keine Quittung (${err.stack || err})`);
      return;
    } finally {
      this.processing.delete(id);
    }
    if (outcome === 'reject') {
      // Fremd bzw. widerrufen: quittieren (sonst schickt es immer wieder), aber nichts merken – und die direkte
      // Verbindung dieses Geräts schließen, damit es das Gateway nicht weiter beschäftigt.
      s.send(FrameType.DONE, Buffer.concat([env.id, opened.ackSecret]));
      if (s.key === opened.senderKey.toString('hex')) setTimeout(() => s.close(), 500).unref?.();
      return;
    }
    if (outcome === 'hold') {
      this.state.data.held[id] = { ackSecret: opened.ackSecret.toString('hex'), expiresAt: env.expiresAt, at: now };
      this.state.save();
      return;
    }
    this.ack(id, opened.ackSecret, env.expiresAt);
  }

  ack(id, ackSecret, expiresAt) {
    this.seen.add(id, ackSecret, expiresAt);
    this.sendDone([[id, ackSecret]]);
  }

  /** Zurückgehaltene Quittung jetzt schicken (Kompatibilitätsmodus: die Bridge hat die Sendung bestätigt). */
  releaseHeld(id) {
    const h = this.state.data.held[id];
    if (!h) return;
    delete this.state.data.held[id];
    this.state.save();
    this.ack(id, Buffer.from(h.ackSecret, 'hex'), h.expiresAt);
  }

  /**
   * Inhalt eines Umschlags von Gerät sender. Liefert 'ack' (quittieren), 'hold' (Quittung später, releaseHeld) oder
   * 'reject' (nach der Kopplung von einem Gerät, das nicht zum Besitzer gehört).
   */
  async onContent(sender, bytes, ctx) {
    let p;
    try {
      p = payload.decodePayload(bytes);
    } catch (err) {
      // Wie die App: unbekannte Typen und kaputte Inhalte still verwerfen, aber quittieren.
      this.log(`Unbekannter Inhalt von ${sender.slice(0, 8)}: ${err.message}`);
      return 'ack';
    }
    let features = 0;
    let push = null;
    let list = null;
    if (p.$type === 'md' || p.$type === 'mdd') {
      if (p.$type === 'mdd') this.log(`Absender-Hülle von Gerät ${sender.slice(0, 8)}${p.listBody ? ' mit Geräteliste' : ''}`);
      features = p.features | FEATURE_DEVICE_LISTS | (p.$type === 'mdd' ? FEATURE_MULTI_DEVICE : 0);
      if (p.$type === 'mdd') {
        push = p.push;
        if (p.listBody && p.listSig) list = { body: p.listBody, sig: p.listSig };
      }
      try {
        p = payload.decodePayload(p.inner);
      } catch (err) {
        this.log(`Unlesbarer Inhalt in Mehrgeräte-Hülle von ${sender.slice(0, 8)}: ${err.message}`);
        return 'ack';
      }
      if (p.$type === 'md' || p.$type === 'mdd') return 'ack'; // nie verschachtelt
    }

    // Noch kein Besitzer (oder neu koppeln erlaubt): nur die Kopplung.
    const pairingTry = p.$type === 'net-pair' ? p.secret : p.$type === 'msg' ? secretFromText(p.text) : null;
    if (!this.owner.bound || (pairingTry && this.pairing.replace && !this.owner.isOwnerDevice(sender))) {
      if (!pairingTry) {
        // Vorstellung und Geräteliste kommen gleich nach dem Hinzufügen, also vor dem Code: für die Kopplung merken.
        if (p.$type === 'profile' || p.$type === 'devices') {
          const pre = this.prePairing.get(sender) || { at: this.now() };
          if (p.$type === 'profile') pre.push = p.pushEndpoint;
          else pre.list = { body: p.body, sig: p.sig };
          this.prePairing.set(sender, pre);
          if (this.prePairing.size > 100) this.prePairing.delete(this.prePairing.keys().next().value);
        }
        this.log(`Inhalt (${p.$type}) von ${sender.slice(0, 8)} vor der Kopplung – verworfen`);
        return 'ack';
      }
      const account = this.accountFor(sender, list);
      if (!account) return 'ack';
      const helloFeatures = ctx.session?.key === sender ? ctx.session.hello.features : 0;
      const pre = this.prePairing.get(sender);
      const fresh = pre && this.now() - pre.at < PRE_PAIRING_MS ? pre : {};
      const r = await this.bindOwner(account, sender, pairingTry, p.$type === 'net-pair' ? 'NetPair' : 'Code als Text', {
        list: list || fresh.list,
        features,
        push: push || fresh.push,
        helloFeatures,
      });
      if (r.ok) this.prePairing.delete(sender);
      if (!r.ok && p.$type === 'net-pair') {
        // Antwort nur an dieses Gerät, ohne es zu binden: ein Umschlag direkt, ohne Warteschlange des Besitzers.
        this.replyUnbound(sender, { $type: 'net-result', id: 'net-pair', ok: false, error: { code: 'not_allowed', message: r.reason, retryable: false } });
      }
      return 'ack';
    }

    // Gebunden: Geräteliste aus der Absender-Hülle zuerst übernehmen, dann zuordnen.
    if (list) this.receiveList(list, sender);
    if (!this.owner.isOwnerDevice(sender)) {
      if (this.owner.isRevoked(sender)) this.log(`Abgewiesen: widerrufenes Gerät ${sender.slice(0, 8)} (${p.$type})`);
      else this.log(`Abgewiesen: ${sender.slice(0, 8)} gehört nicht zum Besitzer (${p.$type})`);
      return 'reject';
    }
    this.owner.seen(sender);
    if (features) this.owner.setFeatures(sender, features);
    if (push) this.owner.setPush(sender, push);
    return this.dispatch(sender, p, ctx);
  }

  /** Konto hinter einem Gerät vor der Kopplung: das Gerät selbst (Hauptgerät, D0 = A) oder laut mitgeschickter Liste. */
  accountFor(sender, list) {
    if (!list) return sender;
    const body = devicelist.decodeBody(list.body);
    if (!body) return null;
    const account = body.account.toString('hex');
    const r = devicelist.check(account, list);
    if (!r.valid || !r.list.devices.some((d) => d.key === sender)) {
      this.log(`Kopplung über ${sender.slice(0, 8)}: Geräteliste ungültig (${r.reason ?? 'Gerät fehlt'})`);
      return null;
    }
    return account;
  }

  /** Ein einzelner Umschlag an ein Gerät, das (noch) nicht zum Besitzer gehört – nur für die Antwort auf NetPair. */
  replyUnbound(device, p) {
    const { envelope: env } = envelope.seal(this.identity, Buffer.from(device, 'hex'), payload.encodePayload(p), this.now(), LOGIN_TTL_MS);
    const id = env.id.toString('hex');
    this.queue.add(device, id, env.encode(), { expiresAt: env.expiresAt, ackHash: env.ackHash.toString('hex'), wake: false, kind: 'reply' });
    this.flushDevice(device);
  }

  async dispatch(sender, p, ctx) {
    switch (p.$type) {
      case 'devices':
        this.receiveList({ body: p.body, sig: p.sig }, sender);
        return 'ack';
      case 'profile':
        if (p.pushEndpoint !== undefined) this.owner.setPush(sender, p.pushEndpoint);
        if (p.intro) this.sendProfile();
        return 'ack';
      case 'net-pair':
        // Schon gekoppelt: bestätigen und den Schnappschuss schicken.
        this.deliver({ forNet: { $type: 'net-result', id: 'net-pair', ok: true, data: JSON.stringify({ key: this.myKey }) }, forCompat: null, only: [sender] });
        if (this.speaksNet(sender)) this.sendSnapshot(sender);
        return 'ack';
      case 'net-unpair':
        this.log(`Kopplung aufgehoben von Gerät ${sender.slice(0, 8)}`);
        for (const d of this.owner.devices()) this.queue.clear(d);
        this.owner.unbind();
        this.compat.reset();
        this.peers.updateWatch();
        return 'ack';
      case 'net-send':
        await this.netSend(sender, p);
        return 'ack';
      case 'net-read':
        this.bridgeRequest('net.read', { chatId: p.chatId, eventId: p.eventId, at: p.at || this.now() });
        this.mirrorRead(sender, p.chatId, p.eventId, p.at || this.now());
        return 'ack';
      case 'net-login-start':
        this.bridgeRequest('net.login.start', { flow: p.flow, network: p.network ?? undefined, override: p.override ?? undefined }, sender, 'net-login-start');
        return 'ack';
      case 'net-login-submit':
        this.bridgeRequest('net.login.submit', { process: p.process, input: nonEmpty(p.input), cookies: nonEmpty(p.cookies), webauthn: p.webauthn ?? undefined }, sender, 'net-login-submit');
        return 'ack';
      case 'net-login-cancel':
        this.bridgeRequest('net.login.cancel', { process: p.process });
        return 'ack';
      case 'net-logout':
        this.bridgeRequest('net.logout', { login: p.login }, sender, 'net-logout');
        return 'ack';
      case 'net-cmd': {
        let args;
        try {
          args = p.args ? JSON.parse(p.args) : {};
        } catch {
          args = {};
        }
        this.bridgeRequest('net.cmd', { cmd: p.cmd, args }, sender, p.id);
        return 'ack';
      }
      default:
        return this.compat.onOwnerPayload(sender, p, ctx);
    }
  }

  /** Anfrage an die Bridge; mit replyId bekommt das Gerät das Ergebnis als NetResult. */
  bridgeRequest(t, body, device = null, replyId = null) {
    const reply = (ok, data, error) => {
      if (!device || !replyId) return;
      this.deliver({ forNet: { $type: 'net-result', id: replyId, ok, data: data == null ? null : JSON.stringify(data), error: translate.netError(error) }, forCompat: null, only: [device] });
    };
    if (!this.bridge?.connected) {
      reply(false, null, { code: 'network_error', message: 'Bridge nicht verbunden', retryable: true });
      return Promise.resolve(null);
    }
    return this.bridge.request(t, stripUndefined(body)).then(
      (data) => {
        reply(true, data, null);
        return data;
      },
      (err) => {
        this.log(`Bridge: ${t} fehlgeschlagen: ${err.message}`);
        reply(false, null, { code: err.code, message: err.message, retryable: err.retryable });
        return null;
      },
    );
  }

  /** NetSend eines Geräts mit Net*-Payloads → net.send; das Ergebnis kommt als net.ack und Echo von der Bridge. */
  async netSend(sender, p) {
    let content;
    try {
      content = translate.payloadToContent(payload.decodePayload(p.inner));
    } catch (err) {
      this.deliver({ forNet: { $type: 'net-ack', chatId: p.chatId, ok: false, txn: p.txn, error: { code: err.code || 'bad_request', message: err.message, retryable: false } }, forCompat: null });
      return;
    }
    this.queueSend(p.txn, p.chatId, content, { login: p.login ?? undefined, device: sender });
  }

  /** Sendung an die Bridge, dauerhaft bis zur Antwort; ist die Bridge weg, beim Wiederverbinden erneut (txn macht es idempotent). */
  queueSend(txn, chatId, content, { login, device, compat = false } = {}) {
    this.log(`Sendung ${String(txn).slice(0, 8)} (${content.type}) von Gerät ${String(device).slice(0, 8)}${compat ? ', Kompatibilitätsmodus' : ''}`);
    this.state.data.outbox[txn] = { chatId, content, login, device, compat, at: this.now(), tries: 0 };
    this.state.save();
    this.trySend(txn);
  }

  trySend(txn) {
    const o = this.state.data.outbox[txn];
    if (!o || !this.bridge?.connected || o.inFlight) return;
    o.inFlight = true;
    o.tries += 1;
    this.bridge
      .request('net.send', stripUndefined({ chatId: o.chatId, txn, inner: o.content, login: o.login }))
      .then(
        (data) => {
          delete this.state.data.outbox[txn];
          this.state.save();
          this.compat.onSendAccepted(txn, data?.eventId, !!data?.duplicate);
        },
        (err) => {
          o.inFlight = false;
          if (err.retryable && o.tries < 20) {
            this.state.save();
            return; // beim nächsten Verbinden bzw. im Aufräumen erneut
          }
          delete this.state.data.outbox[txn];
          this.state.save();
          this.log(`net.send ${txn.slice(0, 8)} abgelehnt: ${err.message}`);
          const error = { code: err.code, message: err.message, retryable: false };
          this.deliver({ forNet: { $type: 'net-ack', chatId: o.chatId, ok: false, txn, error }, forCompat: null });
          this.compat.onSendFailed(txn, error);
        },
      );
  }

  /** NetRead eines Geräts an die anderen eigenen Geräte spiegeln (Plan §5.4). */
  mirrorRead(sender, chatId, eventId, at) {
    const owner = this.state.data.bridge?.owner || 'self';
    const others = this.owner.devices().filter((d) => d !== sender);
    if (others.length) this.deliver({ forNet: { $type: 'net-rr', chatId, reader: owner, upTo: eventId, at }, forCompat: null, only: others, kind: 'net' });
  }

  // ---------------------------------------------------------------- Bridge-Link

  onBridgeConnected(hello) {
    const b = hello.bridge || {};
    const st = this.state.data;
    const changed = JSON.stringify(st.bridge) !== JSON.stringify({ ...b, features: hello.features || [] });
    st.bridge = { ...b, features: hello.features || [] };
    this.state.save();
    if (b.owner && this.owner.bound && !b.owner.startsWith(`@a_${this.owner.account.slice(0, 8)}`)) {
      this.log(`Hinweis: Die Bridge nennt Besitzer ${b.owner}, gekoppelt ist ${this.owner.account.slice(0, 8)} (meshup.owner in der Bridge-Konfiguration)`);
    }
    if (changed || !this.wasConnected) this.deliver({ forNet: this.netHello(), forCompat: null, kind: 'net' });
    this.wasConnected = true;
    for (const txn of Object.keys(st.outbox)) {
      st.outbox[txn].inFlight = false;
      this.trySend(txn);
    }
    this.compat.onBridgeState(true);
  }

  onBridgeDisconnected() {
    this.deliver({ forNet: this.netHello(), forCompat: null, kind: 'net' });
    this.compat.onBridgeState(false);
  }

  /** Dauerhafte Nachricht der Bridge (oder Teil eines Schnappschusses): in Spiegel und Warteschlangen übernehmen. */
  async onBridgeDurable(msg, { snapshot = false } = {}) {
    const b = msg.b || {};
    const st = this.state.data;
    switch (msg.t) {
      case 'net.state': {
        const old = st.logins[b.login];
        st.logins[b.login] = b;
        this.state.save();
        if (!snapshot || JSON.stringify(old) !== JSON.stringify(b)) this.deliver({ forNet: translate.netState(b), forCompat: null, kind: 'net' });
        this.compat.onLoginState(old, b);
        break;
      }
      case 'net.chat': {
        const old = st.chats[b.chatId];
        st.chats[b.chatId] = b;
        this.state.save();
        if (JSON.stringify(old) !== JSON.stringify(b)) this.deliver({ forNet: translate.netChat(b), forCompat: null, kind: 'net' });
        break;
      }
      case 'net.chat.gone':
        delete st.chats[b.chatId];
        this.state.save();
        this.deliver({ forNet: { $type: 'net-chat-gone', chatId: b.chatId, reason: b.reason ?? null }, forCompat: null, kind: 'net' });
        break;
      case 'net.ghost': {
        const old = st.ghosts[b.ghostId];
        st.ghosts[b.ghostId] = b;
        this.state.save();
        if (JSON.stringify(old) !== JSON.stringify(b)) this.deliver({ forNet: translate.netGhost(b), forCompat: null, kind: 'net' });
        break;
      }
      case 'net.event':
        this.onNetEvent(b);
        break;
      case 'net.receipt':
        this.deliver({ forNet: { $type: 'net-rr', chatId: b.chatId, reader: b.reader, upTo: b.upTo, at: b.at || 0, delivered: !!b.delivered }, forCompat: null, kind: 'net' });
        this.compat.onReceipt(b);
        break;
      case 'net.ack':
        this.deliver({
          forNet: { $type: 'net-ack', chatId: b.chatId, ok: !!b.ok, txn: b.txn ?? null, eventId: b.eventId ?? null, error: translate.netError(b.error), deliveredTo: b.deliveredTo || [] },
          forCompat: null,
          kind: 'net',
        });
        this.compat.onAck(b);
        break;
      case 'net.backfill':
        this.onBackfill(b);
        break;
      default:
        break;
    }
  }

  netEventPayload(ev) {
    const { inner, notice } = translate.contentToPayload(ev);
    return {
      $type: 'net-ev',
      chatId: ev.chatId,
      eventId: ev.eventId,
      sender: ev.sender,
      at: ev.at || 0,
      network: ev.network || '',
      login: ev.login ?? null,
      fromMe: !!ev.fromMe,
      txn: ev.txn ?? null,
      inner: inner ? payload.encodePayload(inner) : null,
      notice,
      silent: !!ev.silent,
    };
  }

  onNetEvent(ev) {
    const silent = !!ev.silent || st(this).chats[ev.chatId]?.kind === 'status';
    this.deliver({ forNet: this.netEventPayload(ev), forCompat: null, wake: !silent && !ev.fromMe, kind: 'net' });
    this.compat.onEvent(ev, silent);
  }

  onBackfill(b) {
    const events = (b.events || []).map((ev) => this.netEventPayload(ev));
    // In Stücke teilen, damit ein Umschlag nicht zu groß wird; der Verlauf weckt nie.
    let chunk = [];
    let size = 0;
    const flush = (more) => {
      if (!chunk.length && !more) return;
      this.deliver({ forNet: { $type: 'net-bf', chatId: b.chatId, events: chunk, forward: !!b.forward, more }, forCompat: null, kind: 'backfill' });
      chunk = [];
      size = 0;
    };
    for (const e of events) {
      const n = (e.inner?.length || 0) + 300;
      if (size + n > BACKFILL_BUDGET && chunk.length) flush(true);
      chunk.push(e);
      size += n;
    }
    if (chunk.length) flush(!!b.more);
  }

  onBridgeVolatile(msg) {
    const b = msg.b || {};
    const connected = this.owner.devices().filter((d) => this.peers.hasSession(d) && this.speaksNet(d));
    if (msg.t === 'net.login') {
      if (connected.length) this.deliver({ forNet: translate.netLoginStep(b), forCompat: null, only: connected, ttl: LOGIN_TTL_MS, kind: 'login' });
      this.compat.onLoginStep(b);
    } else if (msg.t === 'net.typing') {
      const body = payload.encodeClass('NetSignal', { chatId: b.chatId, typing: !!b.typing, user: b.user ?? null, recording: !!b.recording, timeoutMs: b.timeoutMs || 0 });
      for (const d of connected) this.peers.send(d, FrameType.NET_SIGNAL, body);
    }
  }

  // ---------------------------------------------------------------- Aufräumen, Zustand

  sweep() {
    const gone = this.queue.sweep();
    if (gone.length) this.log(`${gone.length} Umschläge abgelaufen`);
    this.seen.sweep();
    const now = this.now();
    for (const [id, h] of Object.entries(this.state.data.held)) {
      if (h.expiresAt <= now) delete this.state.data.held[id];
    }
    this.compat.sweep();
    for (const id of this.handed.keys()) if (!this.queue.entry(id)) this.handed.delete(id);
    // Schlafende Geräte mit Weckendem: erneut wecken (Waker begrenzt auf 30 s, Übergebenes nur nach REWAKE_MS).
    for (const d of this.owner.devices()) if (!this.peers.hasSession(d)) this.wake(d);
    for (const txn of Object.keys(this.state.data.outbox)) this.trySend(txn);
  }

  status() {
    const st = this.state.data;
    return {
      version: VERSION,
      key: this.myKey,
      name: this.name,
      owner: this.owner.account,
      devices: this.owner.devices().map((d) => ({
        key: d,
        connected: this.peers.hasSession(d),
        net: this.speaksNet(d),
        push: !!this.owner.info(d)?.push,
        queued: this.queue.count(d),
        lastSeen: this.owner.info(d)?.lastSeen || 0,
      })),
      listVersion: this.owner.listVersion,
      revoked: this.owner.data.revoked.length,
      bridge: { connected: !!this.bridge?.connected, version: st.bridge?.version || null, instance: st.link.instance, lastSeq: st.link.lastSeq },
      logins: Object.values(st.logins).map((l) => ({ login: l.login, network: l.network, state: l.state, remoteName: l.remoteName })),
      chats: Object.keys(st.chats).length,
      ghosts: Object.keys(st.ghosts).length,
      compat: this.compat.enabled,
      pairing: this.pairing.active,
      peers: this.peers.stats(),
      wake: this.waker.counts,
    };
  }
}

function st(g) {
  return g.state.data;
}

function nonEmpty(map) {
  return map && Object.keys(map).length ? map : undefined;
}

function stripUndefined(obj) {
  return Object.fromEntries(Object.entries(obj).filter(([, v]) => v !== undefined && v !== null));
}

module.exports = { Gateway, VERSION, FEATURES };
