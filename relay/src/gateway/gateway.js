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
 *  - **Medien** (media.js, P5): kleine Bilder und Sprachnachrichten in der Nachricht, große als Datei-Angebot auf Abruf
 *    aus dem eigenen Speicher (FILE_*-Frames); Medien der Geräte lädt das Gateway wie ein Empfänger und reicht sie per
 *    media.put an die Bridge. Profil- und Gruppenbilder auf Anfrage (NetCommand „avatar“).
 *  - **Verlauf** (net.backfill): still, in Umschläge geteilt; der Fortschritt geht als NetSync an verbundene Geräte.
 *  - **Status** (P6): Status der Kontakte als Payload.Story im Status-Chat – still (Status wecken nicht, sie kommen beim
 *    nächsten Kontakt mit) und mit der Restlaufzeit des Status als Lebensdauer des Umschlags; eigene Status gehen als
 *    NetSend mit Payload.Story an die Bridge (Foto bzw. Video vorher hochgeladen wie bei Nachrichten). Text-Status tragen
 *    mit statuspreview.v1 (Bridge-Link 1.10) ihre Linkvorschau in beide Richtungen, das Bild wie bei Nachrichten.
 *  - **Online-Status** (Bridge-Link 1.4, presence.v1): Geräte melden mit Frame NET_WATCH, dass gerade jemand in einen
 *    Netz-Chat schaut (alle 30 s wiederholt); über alle Geräte zusammengefasst geht daraus net.cmd presence an die Bridge.
 *    Ihr net.presence geht als Frame NET_PRESENCE nur an verbundene Geräte – flüchtig wie das Tippen: weckt nie, nichts
 *    wird für schlafende Geräte aufgehoben.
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
const { MediaStore, INLINE_MAX, THUMB_MAX } = require('./media');
const oggopus = require('./oggopus');
const fs = require('node:fs');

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
/** Kleine Medien holt das Gateway sofort (Inline); so lange wartet es darauf, sonst wird es ein Datei-Angebot. */
const INLINE_FETCH_MS = 25000;
const THUMB_FETCH_MS = 10000;
/** Probleme mit einem Medium (NetResult „file:<id>“) und der Fortschritt des Verlaufs sind nur kurz interessant. */
const SHORT_TTL_MS = 10 * 60 * 1000;
/** Fortschritt des Verlaufs: höchstens so oft an die Geräte; ohne neuen Verlauf so lange gilt er als fertig. */
const SYNC_EVERY_MS = 2000;
const SYNC_IDLE_MS = 20000;
/** Umschläge mit einem Status leben mindestens so lange (auch wenn er gleich abläuft – das Echo eines eigenen). */
const STORY_MIN_TTL_MS = 10 * 60 * 1000;
/** Ein Medium vom Gerät: so lange darf das Hochladen dauern, bevor die Sendung scheitert. */
const UPLOAD_DEADLINE_MS = 24 * 3600 * 1000;
/**
 * Teil eines Albums (album.v1): So lange wartet er höchstens auf frühere Teile desselben Albums, bevor er trotzdem an die
 * Bridge geht (sie hängt ihn auch dann an dasselbe Album, nur die Reihenfolge im Netz stimmt dann nicht mehr).
 */
const ALBUM_HOLD_MS = 5 * 60 * 1000;
/** Ursprüngliche Medien eigener Sendungen (für das Echo an die anderen Geräte) so lange aufheben. */
const SENT_MEDIA_TTL_MS = 3 * 24 * 3600 * 1000;
/** Ohne Größe vom Netz holt das Gateway ein Medium höchstens bis zu dieser Größe gleich ganz (sonst Beschreibung). */
const UNKNOWN_SIZE_MAX = 64 * 1024 * 1024;
/** So viele Umfragen merkt sich das Gateway (Options-IDs für Stimmen, P7). */
const MAX_POLLS = 5000;
/** So viele Anrufe merkt sich das Gateway, um älteren Apps je Anruf nur einen Hinweis zu schicken (call.v1). */
const MAX_CALLS_SEEN = 1000;
/** „Schaut hin“ (NET_WATCH) eines Geräts gilt so lange ohne Wiederholung (das Gerät wiederholt alle 30 s). */
const WATCH_TTL_MS = 75 * 1000;
/** So oft geht net.cmd presence für einen Chat erneut an die Bridge, solange jemand hinschaut. */
const WATCH_REFRESH_MS = 30 * 1000;
/** Den zuletzt gemeldeten Online-Status eines Kontakts so lange für ein Gerät, das den Chat neu öffnet. */
const PRESENCE_CACHE_MS = 10 * 60 * 1000;
const MAX_PRESENCE_CACHE = 2000;

const newId = () => crypto.randomUUID();

/** Größer lädt das Gateway eine Sprachnachricht nicht zum Umpacken in den Speicher (sie geht dann unverändert). */
const VOICE_REMUX_MAX = 32 * 1024 * 1024;

/** Datei einer Sprachnachricht als sauberes Ogg Opus (oggopus.js); was kein Ogg Opus oder zu groß ist, bleibt die Datei. */
function voiceSource(file) {
  if (fs.statSync(file).size > VOICE_REMUX_MAX) return file;
  const data = fs.readFileSync(file);
  const fixed = oggopus.remux(data);
  return fixed === data ? file : fixed;
}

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
    st.sentMedia ??= {};
    // Umfragen in Netz-Chats (P7): Options-IDs des Netzes je Umfrage (Ereignis-ID bzw. txn) – Stimmen tragen dort IDs,
    // in MeshUp den Index der Antwort.
    st.polls ??= {};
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
    this.media = new MediaStore({
      dir: path.join(o.dataDir, 'media'),
      bridge: () => this.bridge,
      maxBytes: o.mediaMaxBytes,
      ttlMs: o.mediaTtlMs,
      now: this.now,
      log: this.log,
      sendFrame: (device, type, body) => this.peers.send(device, type, body),
      onProblem: (device, fileId, error) =>
        this.deliver({ forNet: { $type: 'net-result', id: `file:${fileId}`, ok: false, error: translate.netError(error) }, forCompat: null, only: [device], ttl: SHORT_TTL_MS, kind: 'net' }),
    });
    /** Fortschritt des Verlaufs (NetSync): Chats mit Verlauf seit Beginn, fertige, Nachrichten. */
    this.sync = { chats: new Set(), done: new Set(), messages: 0, lastAt: 0, sentAt: 0, active: false, timer: null };
    this.sweeps = 0;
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
    /** Online-Status (presence.v1): Chat → (Gerät → gilt bis), wer gerade hinschaut; nur im Speicher. */
    this.watching = new Map();
    /** Anrufe im Netz (call.v1), deren erstes Ereignis schon draußen ist (Chat + Anruf-ID); nur im Speicher. */
    this.callsSeen = new Set();
    this.watchTimer = null;
    /** Ghost → zuletzt gemeldeter Online-Status (für Geräte, die einen schon beobachteten Chat öffnen); nur im Speicher. */
    this.presence = new Map();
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
    this.mediaTicker = setInterval(() => this.media.tick(), 5000);
    this.mediaTicker.unref?.();
    this.log(`MeshUp-Gateway ${VERSION} „${this.name}“, Schlüssel ${this.myKey}`);
    this.log(this.owner.bound ? `Besitzer ${this.owner.account.slice(0, 12)} mit ${this.owner.devices().length} Gerät(en)` : 'Noch kein Besitzer – koppeln mit: meshup-gateway pair');
    if (this.peers.lanPort) this.log(`LAN: ${this.o.listen} (Port ${this.peers.lanPort})`);
    if (this.compat.enabled) this.log('Kompatibilitätsmodus an: Netz-Nachrichten gehen als Text an Apps ohne Bridge-Unterstützung');
  }

  async stop() {
    clearInterval(this.sweeper);
    clearInterval(this.mediaTicker);
    clearTimeout(this.sync.timer);
    clearInterval(this.watchTimer);
    this.watchTimer = null;
    this.media.flush();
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
      this.media.onSession(device);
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
    this.media.onSessionClosed(s.key);
    this.dropWatches(s.key);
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
      case FrameType.FILE_QUERY:
      case FrameType.FILE_HAVE:
      case FrameType.FILE_REQUEST:
      case FrameType.FILE_CHUNK:
        if (!this.owner.isOwnerDevice(s.key) || body.length < 2) break;
        try {
          if (type === FrameType.FILE_QUERY) this.media.onQuery(s.key, body);
          else if (type === FrameType.FILE_REQUEST) this.media.onRequest(s.key, body);
          else if (type === FrameType.FILE_HAVE) this.media.onHave(s.key, body);
          else this.media.onChunk(s.key, body);
        } catch (err) {
          this.log(`Datei-Frame ${type} von ${s.key.slice(0, 8)}: ${err.message}`);
        }
        break;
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
      case FrameType.NET_WATCH: {
        if (!this.owner.isOwnerDevice(s.key)) break;
        let w;
        try {
          w = payload.decodeClass('NetWatch', body);
        } catch {
          break; // kaputt: überlesen
        }
        this.onWatch(s.key, w.chatId, w.watching);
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
        // Medien und Profilbilder macht das Gateway selbst (es hält Speicher und Angebote); alles andere die Bridge.
        if (p.cmd === 'avatar') this.cmdAvatar(sender, p.id, args);
        else if (p.cmd === 'media_request') this.cmdMediaRequest(sender, p.id, args);
        else this.bridgeRequest('net.cmd', { cmd: p.cmd, args }, sender, p.id);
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

  /**
   * NetSend eines Geräts mit Net*-Payloads → net.send; das Ergebnis kommt als net.ack und Echo von der Bridge. Trägt die
   * Nachricht ein Medium, wird es vorher hochgeladen (uploadMedia) – die Sendung wartet so lange in der Ausgangsliste.
   * Ebenso das Vorschaubild einer Linkvorschau (preview.v1, an Text-Status statuspreview.v1): Bei WhatsApp schickt der
   * Absender die Vorschau mit.
   */
  async netSend(sender, p) {
    let content = null;
    let album = null;
    try {
      const inner = payload.decodePayload(p.inner);
      if (inner.viewOnce) throw new translate.Unsupported('„Einmal ansehen“ geht nicht über die Bridge');
      // Teil eines Albums (album.v1): Die Teile gehen in ihrer Reihenfolge an die Bridge (albumWaiting).
      if (inner.$type === 'msg' && inner.album && this.sendOptions().album) album = translate.albumInfo(inner.album);
      if (!translate.hasMedia(inner)) {
        const opts = this.sendOptions();
        content = translate.payloadToContent(inner, null, opts);
        // Vorschau mit Bild: erst das Bild zur Bridge (uploadMedia), dann senden.
        if (content.preview && inner.link?.image?.length) content = null;
      }
      if (content?.poll) this.rememberPoll(p.txn, content.poll);
    } catch (err) {
      this.deliver({ forNet: { $type: 'net-ack', chatId: p.chatId, ok: false, txn: p.txn, error: { code: err.code || 'bad_request', message: err.message, retryable: false } }, forCompat: null });
      return;
    }
    if (content) {
      this.queueSend(p.txn, p.chatId, content, { login: p.login ?? undefined, device: sender });
      return;
    }
    if (this.state.data.outbox[p.txn]) return; // schon unterwegs (doppelt angekommen)
    this.log(`Sendung ${String(p.txn).slice(0, 8)} mit Medium von Gerät ${String(sender).slice(0, 8)} – wird hochgeladen`);
    this.state.data.outbox[p.txn] = {
      chatId: p.chatId,
      content: null,
      inner: Buffer.from(p.inner).toString('base64'),
      login: p.login ?? undefined,
      device: sender,
      at: this.now(),
      tries: 0,
      stage: 'media',
      ...(album ? { album: { id: album.id, index: album.index } } : {}),
    };
    this.state.save();
    this.uploadMedia(p.txn);
  }

  /**
   * Medium einer Sendung zur Bridge bringen: Bild bzw. Sprachnachricht aus der Nachricht, Datei-Angebote vom Gerät laden
   * (media.js), dann media.put in Blöcken. Danach geht die Sendung mit der URI der Bridge raus (trySend).
   */
  async uploadMedia(txn) {
    const o = this.state.data.outbox[txn];
    if (!o || o.stage !== 'media' || this.uploading?.has(txn) || !this.bridge?.connected) return;
    this.uploading ??= new Set();
    this.uploading.add(txn);
    let plain = null;
    try {
      const inner = payload.decodePayload(Buffer.from(o.inner, 'base64'));
      const ffmpeg = (this.state.data.bridge?.networks || []).some((n) => n.caps?.ffmpeg);
      let uploaded = null;
      let previewImage = null;
      if (!translate.hasMedia(inner)) {
        // Nur das Vorschaubild einer Linkvorschau. Scheitert es endgültig, geht die Vorschau ohne Bild raus.
        try {
          const mime = sniffImage(inner.link.image);
          previewImage = (await this.putMedia(Buffer.from(inner.link.image), { name: `vorschau${extOf(mime)}`, mime, kind: 'image' })).uri;
        } catch (err) {
          if (err.retryable && this.now() - o.at < UPLOAD_DEADLINE_MS) throw err;
          this.log(`Vorschaubild für ${String(txn).slice(0, 8)} nicht hochgeladen (${err.message}) – Vorschau ohne Bild`);
        }
        o.content = translate.payloadToContent(inner, null, { ...this.sendOptions(), previewImage });
        o.stage = 'send';
        this.state.save();
        this.uploading.delete(txn);
        this.trySend(txn);
        return;
      }
      if (inner.image) {
        // Nachricht (imageWidth/imageHeight) bzw. Status (width/height).
        const mime = sniffImage(inner.image);
        uploaded = await this.putMedia(inner.image, { name: `foto${extOf(mime)}`, mime, kind: translate.mediaKindFor(mime), w: inner.imageWidth || inner.width, h: inner.imageHeight || inner.height });
      } else if (inner.audio) {
        // Sprachnachricht als sauberes Ogg Opus (oggopus.js) – so wie Android sie aufnimmt, spielt WhatsApp auf dem iPhone sie nicht ab.
        uploaded = await this.putMedia(oggopus.remux(Buffer.from(inner.audio)), { name: 'Sprachnachricht.ogg', mime: 'audio/ogg; codecs=opus', kind: 'audio', voice: true, durationMs: inner.audioDurationMs, waveform: inner.waveform });
      } else {
        const offer = inner.file;
        if (this.now() - o.at > UPLOAD_DEADLINE_MS) throw Object.assign(new Error('Die Datei kam nicht rechtzeitig vom Gerät'), { code: 'timeout' });
        plain = await this.media.receiveOffer(o.device, offer);
        const voice = inner.audioDurationMs > 0 && String(offer.mime).startsWith('audio/');
        const kind = translate.mediaKindFor(offer.mime, { voice, gifAsVideo: ffmpeg, videoConvert: ffmpeg });
        uploaded = await this.putMedia(voice ? voiceSource(plain.path) : plain.path, {
          name: offer.name,
          mime: voice ? 'audio/ogg; codecs=opus' : offer.mime,
          kind,
          w: offer.width,
          h: offer.height,
          durationMs: voice ? inner.audioDurationMs : offer.durationMs,
          voice,
          waveform: voice ? inner.waveform : null,
          gif: offer.mime === 'image/gif' && kind === 'video',
        });
        this.media.adoptUpload(offer);
      }
      o.content = translate.payloadToContent(inner, uploaded, this.sendOptions());
      o.stage = 'send';
      // Für das Echo an die anderen eigenen Geräte: die Nachricht, wie dieses Gerät sie geschickt hat (dieselbe Datei).
      this.state.data.sentMedia[txn] = { inner: o.inner, at: this.now() };
      this.state.save();
      this.log(`Medium für ${String(txn).slice(0, 8)} bei der Bridge (${uploaded.kind}, ${uploaded.size} Byte)`);
      this.uploading.delete(txn);
      this.trySend(txn);
    } catch (err) {
      this.uploading.delete(txn);
      if (err.retryable && this.now() - o.at < UPLOAD_DEADLINE_MS) {
        this.log(`Medium für ${String(txn).slice(0, 8)}: ${err.message} – später erneut`);
        return;
      }
      delete this.state.data.outbox[txn];
      this.state.save();
      this.releaseAlbum(o);
      this.log(`Medium für ${String(txn).slice(0, 8)} gescheitert: ${err.message}`);
      this.deliver({ forNet: { $type: 'net-ack', chatId: o.chatId, ok: false, txn, error: { code: err.code || 'internal', message: err.message, retryable: false } }, forCompat: null });
    } finally {
      if (plain) this.media.releasePlain(plain.path);
    }
  }

  /** Bytes bzw. eine Datei per media.put/media.chunk zur Bridge; liefert die Beschreibung für NetContent.media. */
  async putMedia(source, meta) {
    const isFile = typeof source === 'string';
    const size = isFile ? fs.statSync(source).size : source.length;
    const put = await this.bridge.request('media.put', { name: meta.name, mime: meta.mime, size });
    const uploadId = put?.uploadId;
    if (!uploadId) throw Object.assign(new Error('Die Bridge nahm den Upload nicht an'), { code: 'internal', retryable: true });
    const CHUNK = 256 * 1024;
    let uri = null;
    const fd = isFile ? fs.openSync(source, 'r') : null;
    try {
      for (let offset = 0; offset < size; offset += CHUNK) {
        const len = Math.min(CHUNK, size - offset);
        let data;
        if (isFile) {
          data = Buffer.alloc(len);
          fs.readSync(fd, data, 0, len, offset);
        } else {
          data = Buffer.from(source.subarray(offset, offset + len));
        }
        const last = offset + len >= size;
        const r = await this.bridge.request('media.chunk', { uploadId, offset, data, ...(last ? { last: true } : {}) }, { timeoutMs: 60000 });
        if (last) uri = r?.uri;
      }
    } finally {
      if (fd != null) fs.closeSync(fd);
    }
    if (!uri) throw Object.assign(new Error('Die Bridge lieferte keine URI'), { code: 'internal', retryable: true });
    return translate.stripEmpty({
      uri,
      kind: meta.kind,
      mime: meta.mime,
      name: meta.name,
      size,
      w: meta.w || 0,
      h: meta.h || 0,
      durationMs: meta.durationMs || 0,
      voice: !!meta.voice,
      gif: !!meta.gif,
      waveform: meta.waveform?.length ? Buffer.from(meta.waveform) : null,
    });
  }

  /** NetCommand „avatar“: Profil- bzw. Gruppenbild aus dem Speicher des Gateways bzw. von der Bridge (Base64 im NetResult). */
  async cmdAvatar(device, replyId, args) {
    const reply = (ok, data, error) =>
      this.deliver({ forNet: { $type: 'net-result', id: replyId, ok, data: data ? JSON.stringify(data) : null, error: translate.netError(error) }, forCompat: null, only: [device], ttl: SHORT_TTL_MS, kind: 'net' });
    const uri = String(args.uri || '');
    if (!uri.startsWith('mxc://')) return reply(false, null, { code: 'bad_request', message: 'uri fehlt' });
    try {
      const { bytes, mime } = await this.media.avatar(uri);
      reply(true, { uri, mime: mime || sniffImage(bytes), image: bytes.toString('base64') });
    } catch (err) {
      reply(false, { uri }, { code: err.code || 'internal', message: err.message, retryable: !!err.retryable });
    }
  }

  /** NetCommand „media_request“: Medium, das der Netz-Server nicht mehr hat, beim Handy nachfordern. */
  async cmdMediaRequest(device, replyId, args) {
    const reply = (ok, data, error) =>
      this.deliver({ forNet: { $type: 'net-result', id: replyId, ok, data: data ? JSON.stringify(data) : null, error: translate.netError(error) }, forCompat: null, only: [device], ttl: SHORT_TTL_MS, kind: 'net' });
    const fileId = String(args.fileId || '');
    if (!/^[0-9a-f]{32}$/.test(fileId)) return reply(false, null, { code: 'bad_request', message: 'fileId fehlt' });
    try {
      await this.media.request(fileId);
      reply(true, { fileId, state: 'ok' });
      // Alle Geräte, die schon danach gefragt hatten, erfahren es: „wieder da“.
      for (const d of this.owner.devices()) {
        if (d !== device) this.deliver({ forNet: { $type: 'net-result', id: `file:${fileId}`, ok: true, data: JSON.stringify({ state: 'ok' }) }, forCompat: null, only: [d], ttl: SHORT_TTL_MS, kind: 'net' });
      }
    } catch (err) {
      reply(false, { fileId }, { code: err.code || 'internal', message: err.message, retryable: !!err.retryable });
    }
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
    if (o.stage === 'media') {
      this.uploadMedia(txn);
      return;
    }
    if (this.albumWaiting(txn, o)) return;
    o.inFlight = true;
    o.tries += 1;
    this.bridge
      .request('net.send', stripUndefined({ chatId: o.chatId, txn, inner: o.content, login: o.login }))
      .then(
        (data) => {
          delete this.state.data.outbox[txn];
          this.state.save();
          this.releaseAlbum(o);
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
          this.releaseAlbum(o);
          this.log(`net.send ${txn.slice(0, 8)} abgelehnt: ${err.message}`);
          const error = { code: err.code, message: err.message, retryable: false };
          this.deliver({ forNet: { $type: 'net-ack', chatId: o.chatId, ok: false, txn, error }, forCompat: null });
          this.compat.onSendFailed(txn, error);
        },
      );
  }

  /**
   * Teil eines Albums (album.v1), dessen frühere Teile noch in der Ausgangsliste stehen (etwa weil ein Video vom Gerät
   * länger lädt als das Foto danach)? Dann wartet er – die Bridge sendet die Teile in der Reihenfolge, in der sie kommen,
   * und so erscheinen sie im Netz. Höchstens ALBUM_HOLD_MS ab dem Moment, in dem er bereit war.
   */
  albumWaiting(txn, o) {
    if (!o.album) return false;
    o.readyAt ??= this.now();
    if (this.now() - o.readyAt > ALBUM_HOLD_MS) return false;
    return Object.entries(this.state.data.outbox).some(([t, x]) => t !== txn && x.chatId === o.chatId && x.album?.id === o.album.id && x.album.index < o.album.index);
  }

  /** Ein Teil eines Albums ist durch (gesendet oder gescheitert): die übrigen Teile desselben Albums erneut anstoßen. */
  releaseAlbum(o) {
    if (!o?.album) return;
    for (const [t, x] of Object.entries(this.state.data.outbox)) {
      if (x.chatId === o.chatId && x.album?.id === o.album.id) this.trySend(t);
    }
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
    // Schaut gerade jemand hin, erfährt es auch eine neu gestartete Bridge gleich.
    for (const chatId of this.watching.keys()) this.presenceToBridge(chatId, true);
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
        await this.onNetEvent(b);
        break;
      case 'net.receipt':
        // Ohne Zeit der Bridge gilt, wann sie sich meldete – die Geräte bekommen es vielleicht erst viel später.
        this.deliver({ forNet: { $type: 'net-rr', chatId: b.chatId, reader: b.reader, upTo: b.upTo, at: b.at || Date.now(), delivered: !!b.delivered }, forCompat: null, kind: 'net' });
        this.compat.onReceipt(b);
        break;
      case 'net.ack':
        this.deliver({
          // „at“: Zustellungen nennen im Netz keine Zeit – die Nachrichteninfo zeigt, wann die Bridge sie meldete.
          forNet: { $type: 'net-ack', chatId: b.chatId, ok: !!b.ok, txn: b.txn ?? null, eventId: b.eventId ?? null, error: translate.netError(b.error), deliveredTo: b.deliveredTo || [], at: b.at || Date.now() },
          forCompat: null,
          kind: 'net',
        });
        this.compat.onAck(b);
        break;
      case 'net.backfill':
        await this.onBackfill(b);
        break;
      default:
        break;
    }
  }

  /**
   * Was translate beim Senden wissen muss: kann die Bridge Kontakte und Termine (rich.v1), Linkvorschauen (preview.v1, an
   * Text-Status statuspreview.v1) bzw. Alben (album.v1), Options-IDs der Umfragen.
   */
  sendOptions() {
    const features = this.state.data.bridge?.features || [];
    return {
      rich: features.includes('rich.v1'),
      preview: features.includes('preview.v1'),
      statusPreview: features.includes('statuspreview.v1'),
      album: features.includes('album.v1'),
      pollIds: (id) => this.pollIds(id),
    };
  }

  /** Options-IDs einer Umfrage merken (Ereignis-ID aus dem Netz bzw. txn einer eigenen); die ältesten fallen weg. */
  rememberPoll(id, poll) {
    const ids = (poll?.options || []).map((o) => String(o.id));
    if (!id || ids.length < 2) return;
    const polls = this.state.data.polls;
    if (JSON.stringify(polls[id]?.ids) === JSON.stringify(ids)) return;
    polls[id] = { ids, at: this.now() };
    const keys = Object.keys(polls);
    if (keys.length > MAX_POLLS) {
      keys.sort((a, b) => polls[a].at - polls[b].at);
      for (const k of keys.slice(0, keys.length - MAX_POLLS)) delete polls[k];
    }
    this.state.save();
  }

  pollIds(id) {
    return this.state.data.polls[id]?.ids || null;
  }

  /**
   * NetEvent für die Geräte; prepared = vorbereitete Medienfelder (prepareMedia) oder null, previewImage = Bytes des
   * Vorschaubilds einer Linkvorschau (previewImage) oder null.
   */
  netEventPayload(ev, prepared = null, previewImage = null) {
    if (ev.inner?.type === 'msg' && ev.inner.poll) {
      this.rememberPoll(ev.eventId, ev.inner.poll);
      if (ev.txn) this.rememberPoll(ev.txn, ev.inner.poll);
    }
    const { inner, notice, call } = translate.contentToPayload(ev, prepared, { pollIds: (id) => this.pollIds(id), previewImage });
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
      // Medien als Byte-String: Alle Apps mit Net*-Payloads lesen ihn (MediaBytesSerializer), er ist halb so groß.
      inner: inner ? payload.encodePayload(inner, payload.BYTE_STRINGS) : null,
      notice,
      silent: !!ev.silent,
      // Anruf im Netz (Bridge-Link 1.9, call.v1): ältere Apps überlesen das Feld und zeigen den Hinweis.
      call: call || null,
    };
  }

  /**
   * Erstes Ereignis dieses Anrufs (call.v1)? Nur daran hängt der Hinweis für ältere Apps – sie zeigen jeden Hinweis als
   * eigene Zeile, ein Anruf kommt aber in mehreren Zuständen.
   */
  firstCallEvent(chatId, callId) {
    const key = `${chatId}\u0000${callId}`;
    if (this.callsSeen.has(key)) return false;
    this.callsSeen.add(key);
    if (this.callsSeen.size > MAX_CALLS_SEEN) this.callsSeen.delete(this.callsSeen.values().next().value);
    return true;
  }

  /**
   * Medium eines Netz-Ereignisses vorbereiten (P5): Bilder, Sticker und Sprachnachrichten bis 600 KiB holt das Gateway sofort
   * und legt sie in die Nachricht; alles andere – und im Verlauf alles – wird ein Datei-Angebot, geladen erst, wenn ein
   * Gerät es annimmt. null = als Beschreibung (kein Medium, animierter Sticker, Größe unbekannt im Verlauf).
   */
  async prepareMedia(ev, { backfill = false } = {}) {
    const c = ev.inner;
    const m = c && (c.type === 'msg' || c.type === 'story') ? c.media : null;
    if (!m?.uri) return null;
    // Echo einer eigenen Sendung: die Nachricht so, wie das Gerät sie geschickt hat – dieselbe Datei für alle Geräte.
    if (ev.fromMe && ev.txn && this.state.data.sentMedia[ev.txn]) return sentMediaFields(this.state.data.sentMedia[ev.txn]);
    const mime = String(m.mime || '').toLowerCase();
    const kind = m.kind || 'file';
    if (mime === 'video/lottie+json' || mime === 'application/was') return null; // animierte Sticker: nur Beschreibung
    const voice = kind === 'audio' && (!!m.voice || mime.startsWith('audio/ogg'));
    const picture = (kind === 'image' || kind === 'sticker') && /^image\/(jpeg|png|webp)/.test(mime);
    const meta = {
      uri: m.uri,
      name: m.name || defaultMediaName(kind, mime),
      mime: m.mime || defaultMime(kind),
      size: Number(m.size) || 0,
      width: m.w || 0,
      height: m.h || 0,
      durationMs: m.durationMs || 0,
      chatId: ev.chatId,
      eventId: ev.eventId,
    };
    const voiceFields = voice ? { audioDurationMs: meta.durationMs, ...(m.waveform?.length ? { waveform: Buffer.from(m.waveform) } : {}) } : {};
    let expired = null;
    if ((picture || voice) && !backfill && (!meta.size || meta.size <= INLINE_MAX)) {
      try {
        const { bytes } = await this.media.fetchBytes(m.uri, { max: INLINE_MAX, timeoutMs: INLINE_FETCH_MS });
        if (voice) return { audio: bytes, ...voiceFields };
        return { image: bytes, imageWidth: meta.width, imageHeight: meta.height };
      } catch (err) {
        this.log(`Medium ${ev.eventId.slice(0, 10)} nicht inline (${err.code}: ${err.message}) – als Datei-Angebot`);
        if (err.code === 'media_expired') expired = { code: err.code, message: err.message, retryable: false };
        if (err.code === 'too_large' && !meta.size) meta.size = 0;
      }
    }
    if (!meta.size) {
      // Ohne Größe kein Angebot auf Abruf (die Blöcke stehen im Angebot): im Verlauf als Beschreibung, sonst ganz holen.
      if (backfill || expired) return null;
      try {
        const { bytes, mime: got } = await this.media.fetchBytes(m.uri, { max: UNKNOWN_SIZE_MAX, timeoutMs: 120000 });
        const thumb = await this.thumbnail(m);
        return { file: this.media.offerBytes({ ...meta, mime: got || meta.mime }, bytes, thumb), ...voiceFields };
      } catch (err) {
        this.log(`Medium ${ev.eventId.slice(0, 10)} ohne Größe nicht geholt: ${err.message}`);
        return null;
      }
    }
    const thumb = await this.thumbnail(m);
    const offer = this.media.offerRemote(meta, thumb);
    if (expired) {
      const e = this.media.entry(Buffer.from(offer.fileId).toString('hex'));
      e.state = 'expired';
      e.error = expired;
      this.media.save();
    }
    return { file: offer, ...voiceFields };
  }

  /**
   * Vorschaubild einer Linkvorschau (preview.v1 bzw. an Text-Status statuspreview.v1; JPEG aus dem Blob-Speicher der Bridge,
   * bei WhatsApp das Vorschaubild der Nachricht) oder null. Die App verkleinert es selbst.
   */
  async previewImage(ev) {
    const type = ev.inner?.type;
    const pv = (type === 'msg' || type === 'story') && !ev.inner.media ? ev.inner.preview : null;
    if (!pv?.image) return null;
    try {
      const { bytes } = await this.media.fetchBytes(pv.image, { max: THUMB_MAX, timeoutMs: THUMB_FETCH_MS });
      return bytes.length && /^image\/(jpeg|png|webp)$/.test(sniffImage(bytes)) ? bytes : null;
    } catch (err) {
      this.log(`Vorschaubild von ${String(ev.eventId).slice(0, 10)} nicht geholt: ${err.message}`);
      return null;
    }
  }

  /** Vorschaubild eines Mediums (klein, aus dem Blob-Speicher der Bridge) oder null. */
  async thumbnail(m) {
    if (!m.thumb) return null;
    try {
      const { bytes } = await this.media.fetchBytes(m.thumb, { max: THUMB_MAX, timeoutMs: THUMB_FETCH_MS });
      return bytes.length ? bytes : null;
    } catch {
      return null;
    }
  }

  async onNetEvent(ev) {
    const status = st(this).chats[ev.chatId]?.kind === 'status';
    const silent = !!ev.silent || status;
    // Status leben 24 h ab der Zeit des Netzes: abgelaufene gar nicht erst, sonst nur so lange wie der Status. Das Echo eines
    // eigenen Status (txn) kommt trotzdem – es verknüpft ihn; ein eigener vom Handy (status.own, ohne txn) nicht.
    let ttl = envelope.TTL_MS;
    if (ev.inner?.type === 'story') {
      const left = (ev.at || this.now()) + translate.STORY_TTL_MS - this.now();
      if (left <= 0 && !(ev.fromMe && ev.txn)) {
        this.log(`Status ${String(ev.eventId).slice(0, 10)} schon abgelaufen – nicht zugestellt`);
        return;
      }
      ttl = Math.min(envelope.TTL_MS, Math.max(STORY_MIN_TTL_MS, left));
    }
    let prepared = null;
    try {
      prepared = await this.prepareMedia(ev);
    } catch (err) {
      this.log(`Medium von ${String(ev.eventId).slice(0, 10)}: ${err.message} – als Beschreibung`);
    }
    const previewImage = await this.previewImage(ev);
    let p = this.netEventPayload(ev, prepared, previewImage);
    if (prepared && envelope.sealedSize(p.inner.length + 1024) > envelope.MAX_SIZE) {
      // Zu groß für einen Umschlag (Bild am Rand der Grenze): als Datei-Angebot.
      try {
        prepared = await this.prepareMedia(ev, { backfill: true });
      } catch {
        prepared = null;
      }
      p = this.netEventPayload(ev, prepared, previewImage);
    }
    // Die Linkvorschau notfalls ohne Bild.
    if (previewImage && p.inner && envelope.sealedSize(p.inner.length + 1024) > envelope.MAX_SIZE) p = this.netEventPayload(ev, prepared);
    // Im Status-Chat ist alles still – auch wenn die Bridge es nicht eigens sagt.
    if (silent) p.silent = true;
    if (p.call && !this.firstCallEvent(p.chatId, p.call.id)) p.notice = null;
    this.deliver({ forNet: p, forCompat: null, wake: !silent && !ev.fromMe, ttl, kind: status ? 'status' : 'net' });
    this.compat.onEvent(ev, silent);
  }

  async onBackfill(b) {
    const events = [];
    for (const ev of b.events || []) {
      let prepared = null;
      try {
        // Im Verlauf nichts sofort holen: alles wird ein Angebot auf Abruf, damit WhatsApp nicht alles auf einmal zieht.
        // Linkvorschauen kommen dort ohne Bild.
        prepared = await this.prepareMedia(ev, { backfill: true });
      } catch {
        prepared = null;
      }
      events.push(this.netEventPayload(ev, prepared));
    }
    if (b.forward) this.noteSync(b.chatId, events.length, !b.more);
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

  /**
   * Verlauf eines Chats kam an: Fortschritt merken und – höchstens alle 2 s – als NetSync an die verbundenen Geräte („Verlauf
   * wird übertragen … 12 von 40 Chats“). Ohne neuen Verlauf für 20 s gilt die Übertragung als fertig (active: false).
   */
  noteSync(chatId, messages, done) {
    const s = this.sync;
    const now = this.now();
    if (!s.active) {
      s.chats.clear();
      s.done.clear();
      s.messages = 0;
      s.active = true;
      s.sentAt = 0;
    }
    s.chats.add(chatId);
    if (done) s.done.add(chatId);
    s.messages += messages;
    s.lastAt = now;
    if (now - s.sentAt >= SYNC_EVERY_MS) this.sendSync();
    clearTimeout(s.timer);
    s.timer = setTimeout(() => this.syncIdle(), this.o.syncIdleMs || SYNC_IDLE_MS);
    s.timer.unref?.();
  }

  syncIdle() {
    const s = this.sync;
    if (!s.active) return;
    if (this.now() - s.lastAt < (this.o.syncIdleMs || SYNC_IDLE_MS)) {
      s.timer = setTimeout(() => this.syncIdle(), this.o.syncIdleMs || SYNC_IDLE_MS);
      s.timer.unref?.();
      return;
    }
    s.active = false;
    this.sendSync();
  }

  sendSync() {
    const s = this.sync;
    s.sentAt = this.now();
    const visible = Object.values(this.state.data.chats).filter((c) => c.kind !== 'status' && c.kind !== 'space').length;
    const p = { $type: 'net-sync', active: s.active, chats: Math.max(visible, s.chats.size), chatsDone: s.done.size, messages: s.messages, at: s.sentAt };
    const connected = this.owner.devices().filter((d) => this.peers.hasSession(d) && this.speaksNet(d));
    if (connected.length) this.deliver({ forNet: p, forCompat: null, only: connected, ttl: SHORT_TTL_MS, kind: 'sync' });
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
    } else if (msg.t === 'net.presence') {
      const p = translate.netPresence(b, this.now());
      if (!p) return;
      this.rememberPresence(p);
      // Nur an verbundene Geräte: Der Online-Status weckt nie und wird für schlafende Geräte nicht aufgehoben.
      const body = payload.encodeClass('NetPresence', p);
      for (const d of connected) this.peers.send(d, FrameType.NET_PRESENCE, body);
    }
  }

  // ---------------------------------------------------------------- Online-Status (Bridge-Link 1.4, presence.v1)

  /**
   * NET_WATCH eines Geräts: In diesem Netz-Chat schaut gerade jemand hin (App im Vordergrund mit offenem Chat bzw.
   * Computer-Fenster fokussiert; alle 30 s wiederholt) bzw. nicht mehr. Über alle Geräte zusammengefasst wird daraus
   * net.cmd presence: active beim ersten Gerät und alle WATCH_REFRESH_MS, solange eins hinschaut; false beim letzten.
   */
  onWatch(device, chatId, watching) {
    const chat = typeof chatId === 'string' ? this.state.data.chats[chatId] : null;
    if (!chat) return;
    let devices = this.watching.get(chatId);
    if (watching) {
      const first = !devices || devices.size === 0;
      const fresh = !devices?.has(device);
      if (!devices) this.watching.set(chatId, (devices = new Map()));
      devices.set(device, this.now() + WATCH_TTL_MS);
      if (first) this.presenceToBridge(chatId, true);
      // Schaut schon ein anderes Gerät hin, schickt die Bridge den bekannten Stand nicht noch einmal – das Gateway schon.
      else if (fresh) this.sendCachedPresence(device, chat);
      this.scheduleWatchRefresh();
    } else if (devices?.delete(device) && devices.size === 0) {
      this.watching.delete(chatId);
      this.presenceToBridge(chatId, false);
    }
  }

  /** Verbindung zu einem Gerät weg: Es schaut nirgends mehr hin. */
  dropWatches(device) {
    for (const [chatId, devices] of this.watching) {
      if (devices.delete(device) && devices.size === 0) {
        this.watching.delete(chatId);
        this.presenceToBridge(chatId, false);
      }
    }
  }

  scheduleWatchRefresh() {
    if (this.watchTimer) return;
    this.watchTimer = setInterval(() => this.refreshWatches(), WATCH_REFRESH_MS);
    this.watchTimer.unref?.();
  }

  /** Abgelaufenes Hinschauen beenden, den Rest bei der Bridge auffrischen. */
  refreshWatches() {
    const now = this.now();
    for (const [chatId, devices] of this.watching) {
      for (const [d, until] of devices) if (until <= now || !this.peers.hasSession(d)) devices.delete(d);
      if (devices.size === 0) {
        this.watching.delete(chatId);
        this.presenceToBridge(chatId, false);
      } else {
        this.presenceToBridge(chatId, true);
      }
    }
    if (this.watching.size === 0 && this.watchTimer) {
      clearInterval(this.watchTimer);
      this.watchTimer = null;
    }
  }

  /** net.cmd presence – nur an eine Bridge, die presence.v1 kann. */
  presenceToBridge(chatId, active) {
    if (!this.bridge?.has('presence.v1')) return;
    this.bridge.request('net.cmd', { cmd: 'presence', args: { chatId, active } }).then(
      () => {
        this.presenceError = null;
      },
      (err) => {
        // Einmal je Fehlerart melden, nicht alle 30 s.
        if (this.presenceError === err.code) return;
        this.presenceError = err.code;
        this.log(`Bridge: Online-Status (${active ? 'an' : 'aus'}) fehlgeschlagen: ${err.message}`);
      },
    );
  }

  rememberPresence(p) {
    this.presence.delete(p.ghostId);
    this.presence.set(p.ghostId, { ...p, receivedAt: this.now() });
    if (this.presence.size > MAX_PRESENCE_CACHE) this.presence.delete(this.presence.keys().next().value);
  }

  /** Den zuletzt gemeldeten Online-Status des Gegenübers eines Einzelchats an ein Gerät (falls frisch genug). */
  sendCachedPresence(device, chat) {
    const p = chat?.dmWith ? this.presence.get(chat.dmWith) : null;
    if (!p || this.now() - p.receivedAt > PRESENCE_CACHE_MS) return;
    const { receivedAt, ...body } = p;
    this.peers.send(device, FrameType.NET_PRESENCE, payload.encodeClass('NetPresence', body));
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
    for (const [txn, m] of Object.entries(this.state.data.sentMedia)) {
      if (now - (m.at || 0) > SENT_MEDIA_TTL_MS) delete this.state.data.sentMedia[txn];
    }
    // Medien-Speicher: Ablauf und Größe alle zehn Minuten.
    if (++this.sweeps % 10 === 0) this.media.sweep();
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
      media: this.media.stats(),
      pairing: this.pairing.active,
      watching: this.watching.size,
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

/** Bildformat an den ersten Bytes (die App schickt Fotos als JPEG, Sticker bzw. Bildschirmfotos auch als PNG/WebP). */
function sniffImage(bytes) {
  const b = Buffer.from(bytes || []);
  if (b.length >= 3 && b[0] === 0xff && b[1] === 0xd8 && b[2] === 0xff) return 'image/jpeg';
  if (b.length >= 8 && b.subarray(0, 8).equals(Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]))) return 'image/png';
  if (b.length >= 12 && b.subarray(0, 4).toString('latin1') === 'RIFF' && b.subarray(8, 12).toString('latin1') === 'WEBP') return 'image/webp';
  if (b.length >= 6 && b.subarray(0, 3).toString('latin1') === 'GIF') return 'image/gif';
  return 'image/jpeg';
}

function extOf(mime) {
  return { 'image/jpeg': '.jpg', 'image/png': '.png', 'image/webp': '.webp', 'image/gif': '.gif', 'video/mp4': '.mp4', 'audio/ogg': '.ogg' }[String(mime).split(';')[0]] || '';
}

function defaultMime(kind) {
  return { image: 'image/jpeg', sticker: 'image/webp', video: 'video/mp4', audio: 'audio/ogg' }[kind] || 'application/octet-stream';
}

/** Dateiname, wenn das Netz keinen nennt. */
function defaultMediaName(kind, mime) {
  const ext = extOf(mime) || extOf(defaultMime(kind));
  return { image: 'Bild', sticker: 'Sticker', video: 'Video', audio: 'Audio' }[kind] ? `${{ image: 'Bild', sticker: 'Sticker', video: 'Video', audio: 'Audio' }[kind]}${ext}` : `Datei${ext}`;
}

/** Medienfelder der Nachricht, wie das eigene Gerät sie geschickt hat (für das Echo an die anderen eigenen Geräte). */
function sentMediaFields(sent) {
  try {
    const m = payload.decodePayload(Buffer.from(sent.inner, 'base64'));
    const out = {};
    // Nachricht bzw. Status (width, height, durationMs).
    for (const k of ['image', 'imageWidth', 'imageHeight', 'audio', 'audioDurationMs', 'waveform', 'file', 'width', 'height', 'durationMs']) if (m[k] != null && m[k] !== 0) out[k] = m[k];
    return Object.keys(out).length ? out : null;
  } catch {
    return null;
  }
}

module.exports = { Gateway, VERSION, FEATURES };
