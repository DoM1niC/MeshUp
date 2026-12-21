'use strict';

/**
 * MeshUp Mesh-Node: verbindet Geräte über Netzgrenzen hinweg. Gespeichert wird nur das freiwillige
 * Verzeichnis (Prüfsummen von Telefonnummern/E-Mail-Adressen, siehe directory.js) und – nur wenn der
 * Betreiber es einschaltet – das Postfach (Ende-zu-Ende-verschlüsselte Umschläge bis zur Abholung, höchstens
 * einige Tage, siehe mailbox.js); keine Kontakte, keine Liste der Geräte.
 *
 * Steuerverbindung (Gerät → Node, TCP):
 *   „MSHR“ 0x01 · Noise_XX_25519_ChaChaPoly_SHA256 (Prolog „MeshUp-relay/1“), Nachrichten als
 *   u16-Länge + Bytes. Nachricht 2 trägt {name, version, features}, Nachricht 3 {version}. Der
 *   statische Schlüssel des Geräts ist sein MeshUp-Schlüssel – der Node kennt so, wer verbunden ist.
 *   Danach JSON in verschlüsselten Stücken (u16-Länge | Chiffretext, Klartext Flag | ≤ 60000 Byte).
 *
 *   Gerät → Node: {t:"watch", keys:[hex…]}   wessen Erreichbarkeit es wissen will (Kontakte)
 *                 {t:"connect", key, ref}     Tunnel zu einem Gerät anfragen
 *                 {t:"gate"}                  Tunnel zu mir erst melden, wenn ich zusage (nur mit feature "gate")
 *                 {t:"decline", token}        angebotenen Tunnel ablehnen (etwa von einem blockierten Kontakt)
 *                 {t:"ping"} / {t:"pong"}
 *   Node → Gerät: {t:"online", keys:[…]}      beobachtete Geräte, die gerade verbunden sind
 *                 {t:"presence", key, online} Änderung (nur wenn beide einander beobachten)
 *                 {t:"pending", ref}          Anfrage angekommen, das Ziel entscheidet noch (nur bei "gate")
 *                 {t:"ready", ref, token}     Tunnel angenommen: Datenverbindung öffnen (Initiator)
 *                 {t:"incoming", from, token} jemand will einen Tunnel (Antwortender)
 *                 {t:"unavailable", ref}      Gerät nicht verbunden (oder lehnt ab – das sieht der Anfragende nicht)
 *
 *   Zusage ("gate"): Sonst verriete schon „ready“, dass das Ziel am Node ist – auch einem, den es blockiert hat. Hat das
 *   Ziel "gate" gemeldet, bekommt es „incoming“, der Anfragende erst „pending“ und „ready“, sobald die Datenverbindung des
 *   Ziels mit dem Token ankommt (nur das Ziel kennt es da schon). Lehnt es ab oder schweigt es, heißt es „unavailable“ –
 *   wie für ein Gerät, das nicht da ist, und wie dort erst nach einer kurzen zufälligen Pause (UNAVAILABLE_*).
 *
 *   Verzeichnis (nur wenn features "dir" enthält; ältere Nodes ignorieren die Nachrichten):
 *   Gerät → Node: {t:"dir-register", ids:[hex…], ttl?, ref}  eigene Kennungen (ersetzt die bisherigen)
 *                 {t:"dir-remove", ids?, ref}               genannte bzw. alle eigenen Kennungen entfernen
 *                 {t:"dir-lookup", ids:[hex…], ref}         Kennungen nachschlagen
 *   Node → Gerät: {t:"dir-registered", ref, ids, taken, expires, full?, limited?, retryAfter?}
 *                 {t:"dir-removed", ref, removed}
 *                 {t:"dir-result", ref, matches:[{id, key}], limited?, retryAfter?}
 *
 *   Weckrufe (nur wenn features "wake" enthält, siehe wake.js – für MeshUp im Browser):
 *   Gerät → Node: {t:"wake", push, ref}                     Handy über seine Push-Adresse wecken
 *   Node → Gerät: {t:"woken", ref, status, retryAfter?}
 *
 *   Postfach (nur wenn features "mbox" enthält, siehe mailbox.js): Umschläge für gerade nicht erreichbare Empfänger
 *   ablegen und abholen – mbox-open, mbox-close, mbox-fetch, mbox-ack, mbox-put; mit Fähigkeit `fan` (mbox.fan) auch
 *   Sammel-Ablagen (mbox-fan: ein Blob, viele Postfächer).
 *   Mit eigenem APNs-Gateway nennt ein iPhone dort auch sein VoIP-Token; fragt jemand wiederholt vergeblich einen Tunnel
 *   zu ihm an (ein Anruf), weckt der Node es per VoIP-Push (callwake.js).
 *
 * Datenverbindung: „MSHR“ 0x02 + 16 Byte Token. Kommen beide Seiten mit demselben Token, leitet der
 * Node die Bytes 1:1 weiter. Darin läuft die normale Ende-zu-Ende-Verbindung der App (Noise) –
 * der Node sieht nur Chiffretext.
 *
 * Beides geht auch über WebSocket (listenWs, ws.js): Binär-Nachrichten tragen denselben Bytestrom, ein
 * Browser ist für den Node damit ein gewöhnlicher Teilnehmer; Tunnel zwischen WebSocket und TCP gehen auch.
 */
const crypto = require('node:crypto');
const net = require('node:net');
const { EventEmitter } = require('node:events');
const { HandshakeState, EMPTY } = require('./noise');
const { Directory, DailyQuota, directorySecret, validIds } = require('./directory');
const { WsServer } = require('./ws');
const { Mailboxes, MAX_FAN_MESSAGE } = require('./mailbox');
const { CallWaker } = require('./callwake');

const MAGIC_CONTROL = Buffer.from([0x4d, 0x53, 0x48, 0x52, 0x01]); // „MSHR“ 1
const MAGIC_DATA = Buffer.from([0x4d, 0x53, 0x48, 0x52, 0x02]); // „MSHR“ 2
const PROLOGUE = Buffer.from('MeshUp-relay/1');
const CHUNK = 60000;
// Postfach: ein Umschlag bis 768 KiB als Base64 (1 MiB) samt JSON drumherum; eine Sammel-Ablage (Blob samt Einträgen) bis 2 MiB.
const MAX_MESSAGE = Math.max(1280 * 1024, MAX_FAN_MESSAGE);
// Stücke je Nachricht: Alle Absender teilen zu 60000 Byte (gut 35 Stücke). Ohne Grenze hielte der Node beliebig viele leere
// oder winzige Stücke einer nie beendeten Nachricht im Speicher – die Größe allein zählt die nicht.
const MAX_PARTS = 1024;
const HANDSHAKE_TIMEOUT_MS = 10000;
const IDLE_TIMEOUT_MS = 90000;
const PING_INTERVAL_MS = 30000;
// Geräte pingen alle 30 s und antworten auf unsere Pings: so lange Stille heißt „weg" (Netzwechsel, Funkloch).
const SILENT_TIMEOUT_MS = 75000;
const TOKEN_TTL_MS = 20000;
// „unavailable“ auf connect frühestens nach so viel plus Zufall – ob das Ziel fehlt oder ablehnt, sieht man nicht an der Zeit.
const UNAVAILABLE_MIN_MS = 150;
const UNAVAILABLE_JITTER_MS = 350;
const DATA_IDLE_TIMEOUT_MS = 180000;
// ref einer Tunnelanfrage: geht an den Anfragenden zurück und liegt bis dahin beim Token – nur Zahl oder kurzer Text.
const MAX_REF_LENGTH = 64;
const KEY_PATTERN = /^[0-9a-f]{64}$/;

const DEFAULT_LIMITS = {
  maxClients: 20000,
  // Steuerverbindungen je Adresse (IPv6: /64) – sonst belegt ein einzelner Rechner alle Plätze (Schlüssel kosten nichts).
  // Großzügig: Hinter einem Mobilfunk- oder Firmen-NAT teilen sich viele Geräte eine Adresse.
  clientsPerIp: 256,
  maxWatch: 5000,
  // Beobachtete Schlüssel zusammen – je Adresse und insgesamt (je Eintrag rund 200 Byte im Speicher). Was darüber
  // hinausgeht, wird nicht beobachtet.
  watchPerIp: 100000,
  watchTotal: 1000000,
  // watch je Verbindung: Die App schickt es bei jeder Änderung ihrer Kontakte (und beim Verbinden) – mehr als das wird
  // aufgeschoben (das letzte gilt, sobald wieder Platz ist), nicht verworfen. watchWindowMs nur für Tests.
  watchesPerMinute: 30,
  watchWindowMs: 60000,
  maxTunnelsPerClient: 64,
  // Zusage ("gate"): so lange wartet der Node auf die Datenverbindung des Ziels – unter der Antwortfrist der Apps (6 s).
  gateTimeoutMs: 4000,
  connectsPerMinute: 120,
  // Offene Tunnel-Token (angefragt, Datenverbindungen noch nicht beide da) je Adresse (IPv6: /64) der Anfragenden.
  pendingPerIp: 64,
  // Protokollkennung und Anmeldung (bzw. Token einer Datenverbindung) müssen in dieser Zeit da sein – eine feste Frist,
  // kein Leerlauf-Limit: Wer alle paar Sekunden ein Byte schickt, hielte die Verbindung sonst beliebig lange offen.
  handshakeTimeoutMs: HANDSHAKE_TIMEOUT_MS,
  // So viel darf auf einer Steuerverbindung höchstens ungesendet liegen (eine Abholung aus dem Postfach sind gut 2 MiB).
  // Wer mehr auflaufen lässt, liest nicht – die Verbindung wird getrennt, statt dass der Node unbegrenzt puffert.
  maxBacklog: 8 * 1024 * 1024,
  // Verzeichnis
  dirRequestsPerMinute: 20, // je Verbindung, alle Verzeichnis-Anfragen zusammen
  dirLookupIds: 1000, // höchstens so viele Kennungen je Anfrage
  dirLookupsPerKeyPerDay: 5000, // nachgeschlagene Kennungen je Schlüssel und Tag
  dirLookupsPerIpPerDay: 10000, // … je Adresse (IPv6: /64) und Tag – neue Schlüssel kosten nichts
  dirClaimsPerIpPerDay: 50, // neu belegte Kennungen je Adresse und Tag (Erneuern zählt nicht)
  dirIdsPerKey: 4,
  dirEntries: 200000,
};

const DIR_SWEEP_MS = 60000;

/**
 * Eimer für Kontingente je Adresse: IPv4 einzeln, IPv6 je /64 (ein Anschluss bekommt meist ein
 * ganzes /64 und könnte sonst beliebig viele Adressen nutzen).
 */
function addressBucket(address) {
  if (typeof address !== 'string' || !address) return 'unbekannt';
  let a = address.split('%')[0];
  if (a.toLowerCase().startsWith('::ffff:') && net.isIPv4(a.slice(7))) a = a.slice(7);
  if (!net.isIPv6(a)) return a;
  const [head, tail] = a.split('::');
  const h = head ? head.split(':') : [];
  const t = tail ? tail.split(':') : [];
  const groups = tail === undefined ? h : [...h, ...Array(Math.max(0, 8 - h.length - t.length)).fill('0'), ...t];
  return `${groups.slice(0, 4).map((g) => (parseInt(g, 16) || 0).toString(16)).join(':')}::/64`;
}

class Reader {
  constructor(socket) {
    this.chunks = [];
    this.length = 0;
    this.waiter = null;
    this.error = null;
    this.ended = false;
    this.paused = false;
    this.onData = (d) => {
      this.chunks.push(d);
      this.length += d.length;
      this.wake();
    };
    socket.on('data', this.onData);
    const end = () => {
      this.ended = true;
      this.wake();
    };
    socket.on('end', end);
    socket.on('close', end);
    socket.on('error', (e) => {
      this.error = e;
      this.wake();
    });
  }

  wake() {
    const w = this.waiter;
    this.waiter = null;
    if (w) w();
  }

  async read(n) {
    while (this.length < n) {
      if (this.error) throw this.error;
      if (this.ended) throw new Error('Verbindung geschlossen');
      await new Promise((resolve) => {
        this.waiter = resolve;
      });
    }
    const all = this.chunks.length === 1 ? this.chunks[0] : Buffer.concat(this.chunks);
    const out = Buffer.from(all.subarray(0, n));
    const rest = all.subarray(n);
    this.chunks = rest.length ? [rest] : [];
    this.length = rest.length;
    return out;
  }

  async readFrame() {
    const len = (await this.read(2)).readUInt16BE(0);
    if (len === 0) throw new Error('Leere Nachricht');
    return this.read(len);
  }

  /** Bereits gepufferte Bytes herausgeben und aufhören zu lesen (für die Weiterleitung). */
  detach(socket) {
    socket.off('data', this.onData);
    // Bis zur Weiterleitung anhalten – sonst gingen Bytes ohne Empfänger verloren. pipe() setzt fort.
    socket.pause();
    const rest = this.chunks.length ? Buffer.concat(this.chunks) : EMPTY;
    this.chunks = [];
    this.length = 0;
    return rest;
  }
}

function frame(bytes) {
  const out = Buffer.alloc(2 + bytes.length);
  out.writeUInt16BE(bytes.length, 0);
  bytes.copy(out, 2);
  return out;
}

/** Eine Steuerverbindung eines Geräts. */
class Client {
  constructor(relay, socket, reader, ciphers, key, browser = false) {
    this.relay = relay;
    this.socket = socket;
    this.reader = reader;
    this.send_ = ciphers.send;
    this.recv = ciphers.recv;
    this.key = key;
    /** Per WebSocket verbunden (MeshUp im Browser) – nur für die Statistik. */
    this.browser = browser;
    if (browser) relay.browsers += 1;
    this.address = addressBucket(socket.remoteAddress);
    this.watch = new Set();
    this.tunnels = 0;
    this.connectTimes = [];
    this.dirTimes = [];
    this.watchTimes = [];
    /** Aufgeschobenes watch (zu viele in einer Minute): das letzte, angewandt, sobald wieder Platz ist. */
    this.pendingWatch = null;
    this.watchTimer = null;
    // Tunnel zu diesem Gerät erst nach seiner Zusage melden ({t:"gate"}).
    this.gate = false;
    this.closed = false;
    this.lastReceived = Date.now();
    this.pinger = setInterval(() => this.send({ t: 'ping' }), PING_INTERVAL_MS);
    socket.setTimeout(IDLE_TIMEOUT_MS);
    socket.on('timeout', () => socket.destroy());
    socket.on('close', () => this.close());
  }

  /** [onFlushed]: wenn die Nachricht an das Netz übergeben ist – auch, wenn die Verbindung vorher wegfällt (Postfach). */
  send(message, onFlushed = null) {
    if (this.closed) {
      if (onFlushed) process.nextTick(onFlushed);
      return;
    }
    // Liest die Gegenseite nicht (schickt aber weiter Anfragen), staut sich nichts unbegrenzt bei uns auf.
    if (this.socket.writableLength > this.relay.limits.maxBacklog) {
      this.socket.destroy();
      if (onFlushed) process.nextTick(onFlushed);
      return;
    }
    try {
      const bytes = Buffer.from(JSON.stringify(message));
      let offset = 0;
      do {
        const n = Math.min(CHUNK, bytes.length - offset);
        const plain = Buffer.alloc(1 + n);
        const last = offset + n >= bytes.length;
        plain[0] = last ? 1 : 0;
        bytes.copy(plain, 1, offset, offset + n);
        this.socket.write(frame(this.send_.encryptWithAd(EMPTY, plain)), last && onFlushed ? () => onFlushed() : undefined);
        offset += n;
      } while (offset < bytes.length);
    } catch {
      this.socket.destroy();
      if (onFlushed) process.nextTick(onFlushed);
    }
  }

  async loop() {
    while (!this.closed) {
      const parts = [];
      let size = 0;
      for (;;) {
        const plain = this.recv.decryptWithAd(EMPTY, await this.reader.readFrame());
        this.lastReceived = Date.now();
        if (plain.length === 0) throw new Error('Leeres Stück');
        size += plain.length - 1;
        if (size > MAX_MESSAGE) throw new Error('Nachricht zu groß');
        if (parts.length >= MAX_PARTS) throw new Error('Nachricht in zu vielen Stücken');
        parts.push(plain.subarray(1));
        if (plain[0] & 1) break;
      }
      this.relay.handle(this, JSON.parse(Buffer.concat(parts).toString('utf8')));
    }
  }

  /** Höchstens n Tunnelanfragen pro Minute – gegen das Abfragen fremder Erreichbarkeit. */
  allowConnect() {
    const now = Date.now();
    this.connectTimes = this.connectTimes.filter((t) => now - t < 60000);
    if (this.connectTimes.length >= this.relay.limits.connectsPerMinute) return false;
    this.connectTimes.push(now);
    return true;
  }

  /** Höchstens n watch pro Minute (bzw. watchWindowMs); sonst: wie lange bis zum nächsten freien Platz (ms). */
  watchDelay() {
    const now = Date.now();
    const windowMs = this.relay.limits.watchWindowMs;
    this.watchTimes = this.watchTimes.filter((t) => now - t < windowMs);
    if (this.watchTimes.length < this.relay.limits.watchesPerMinute) {
      this.watchTimes.push(now);
      return 0;
    }
    return Math.max(1, this.watchTimes[0] + windowMs - now);
  }

  /** Höchstens n Verzeichnis-Anfragen pro Minute auf dieser Verbindung. */
  allowDirectory() {
    const now = Date.now();
    this.dirTimes = this.dirTimes.filter((t) => now - t < 60000);
    if (this.dirTimes.length >= this.relay.limits.dirRequestsPerMinute) return false;
    this.dirTimes.push(now);
    return true;
  }

  close() {
    if (this.closed) return;
    this.closed = true;
    if (this.browser) this.relay.browsers -= 1;
    clearInterval(this.pinger);
    clearTimeout(this.watchTimer);
    this.pendingWatch = null;
    this.socket.destroy();
    this.relay.removeClient(this);
  }
}

class Relay extends EventEmitter {
  /**
   * @param {{identity: import('./noise').KeyPair, name?: string, limits?: object, log?: (msg: string) => void,
   *          directory?: boolean, directoryFile?: string|null, now?: () => number,
   *          waker?: import('./wake').WakeProxy|null, meter?: import('./stats').NodeStats|null,
   *          mailbox?: false|{dir?: string|null, limits?: object}}} options
   *   directory: freiwilliges Verzeichnis anbieten (Standard ja); directoryFile: Datei dafür (sonst nur
   *   im Speicher); now: Uhr für Verzeichnis und Kontingente (Tests); waker: Weckrufe im Auftrag von
   *   Teilnehmern (Browser, siehe wake.js) – ohne: keine; meter: öffentliche Statistik (stats.js) – bekommt
   *   nur Ereignisse und Zahlen, keine Adressen; mailbox: Postfach anbieten (mailbox.js, Standard aus) – dir: Ordner
   *   dafür (sonst nur im Speicher), limits: Grenzen. exemptAddresses: Adressen (IPv6 je /64), für die die Grenze offener
   *   Tunnel-Token je Adresse (pendingPerIp) nicht gilt – etwa ein Bridge-Gateway mit Mandanten, dessen Instanzen alle
   *   von derselben Adresse kommen (--exempt-addresses; Standard keine). Grenzen je Verbindung bzw. Schlüssel bleiben.
   */
  constructor({ identity, name = 'mesh-node', limits = {}, log = () => {}, directory = true, directoryFile = null, now = () => Date.now(), waker = null, meter = null, mailbox = false, exemptAddresses = [] }) {
    super();
    this.identity = identity;
    this.name = name;
    this.limits = { ...DEFAULT_LIMITS, ...limits };
    this.exempt = new Set(exemptAddresses.map((a) => addressBucket(String(a).trim())).filter((a) => a !== 'unbekannt'));
    this.log = log;
    this.clients = new Map(); // Schlüssel → Client
    this.pending = new Map(); // Token → {expires, sockets: [], a, b, address, ref, askedAt, gated, accepted, gateTimer}
    this.pendingByIp = new Map(); // Adresse der Anfragenden → Zahl offener Token
    this.watchers = new Map(); // Schlüssel → Set<Client>, die ihn beobachten (leere Sets fliegen raus)
    this.byIp = new Map(); // Adresse → {clients, watched}: Steuerverbindungen und beobachtete Schlüssel
    this.watched = 0; // beobachtete Schlüssel aller Verbindungen
    this.servers = [];
    this.wsServers = [];
    this.waker = waker?.enabled ? waker : null;
    this.meter = meter;
    this.tunnels = 0;
    this.browsers = 0;
    this.directory = null;
    if (directory) {
      this.directory = new Directory({
        secret: directorySecret(identity.privateKey),
        file: directoryFile,
        now,
        maxIdsPerKey: this.limits.dirIdsPerKey,
        maxEntries: this.limits.dirEntries,
        log,
      });
      this.directory.load();
      this.lookupsPerKey = new DailyQuota(this.limits.dirLookupsPerKeyPerDay, now);
      this.lookupsPerIp = new DailyQuota(this.limits.dirLookupsPerIpPerDay, now);
      this.claimsPerIp = new DailyQuota(this.limits.dirClaimsPerIpPerDay, now);
      this.lastDirSweep = 0;
    }
    this.mailbox = null;
    if (mailbox) {
      this.mailbox = new Mailboxes({
        dir: mailbox.dir ?? null,
        secret: crypto.createHmac('sha256', identity.privateKey).update('MeshUp-mailbox/1').digest(),
        limits: mailbox.limits,
        exempt: this.exempt,
        now,
        log,
        waker: this.waker,
        meter,
      });
      this.mailbox.load();
      this.lastMailboxSweep = 0;
    }
    // Anrufe an iPhones ohne Verbindung (VoIP-Push, callwake.js): nur mit Postfach und eigenem APNs-Gateway.
    this.callWake = this.mailbox?.voipEnabled ? new CallWaker({ mailbox: this.mailbox, apns: this.waker.apns, log }) : null;
    this.sweeper = setInterval(() => this.sweep(), 5000);
    this.sweeper.unref?.();
  }

  /** Was dieser Node zusätzlich kann (Handshake-Nachricht 2); ältere Apps ignorieren das Feld. */
  features() {
    return ['gate', ...(this.directory ? ['dir'] : []), ...(this.waker ? ['wake'] : []), ...(this.mailbox ? ['mbox'] : [])];
  }

  /** Handshake-Nachricht 2: Name, Version, Fähigkeiten – mit Weckrufen auch, an welche Rechner, mit Postfach dessen Grenzen. */
  hello() {
    return {
      name: this.name,
      version: 1,
      features: this.features(),
      ...(this.waker ? { wake: this.waker.info() } : {}),
      ...(this.mailbox ? { mbox: this.mailbox.info() } : {}),
    };
  }

  /** Für die öffentliche Statistik: nur Anzahlen. */
  usage() {
    const out = { devices: this.clients.size, browser: this.browsers, tunnels: this.tunnels, directory: this.directory ? this.directory.size : null };
    return this.mailbox ? { ...out, mailbox: this.mailbox.usage() } : out;
  }

  stats() {
    const base = { clients: this.clients.size, tunnels: this.tunnels, pending: this.pending.size };
    if (this.wsServers.length) base.ws = this.wsServers.reduce((n, w) => n + w.connections, 0);
    if (this.waker) base.wake = this.waker.stats();
    if (this.mailbox) base.mailbox = this.mailbox.stats();
    if (this.callWake) base.callWake = this.callWake.stats();
    return this.directory ? { ...base, directory: this.directory.size } : base;
  }

  async listen(port, host) {
    const server = net.createServer((socket) => {
      this.accept(socket).catch((e) => {
        socket.destroy();
        this.emit('rejected', e);
      });
    });
    await new Promise((resolve, reject) => {
      server.once('error', reject);
      server.listen({ port, host, ipv6Only: false }, () => {
        server.off('error', reject);
        resolve();
      });
    });
    // Fehler beim Annehmen (etwa keine freien Dateinummern mehr) beenden sonst den ganzen Prozess.
    server.on('error', (e) => this.log(`Fehler am Listener: ${e.code || e.message}`));
    this.servers.push(server);
    return server.address().port;
  }

  /**
   * WebSocket-Zugang (ws.js) – für Browser, davor Caddy mit TLS. options: origins (erlaubte Herkunft),
   * paths, socketOptions (Tests). Liefert den Port.
   */
  async listenWs(port, host = '127.0.0.1', options = {}) {
    const ws = new WsServer({
      ...options,
      onSocket: (socket) => {
        this.accept(socket, true).catch((e) => {
          socket.destroy();
          this.emit('rejected', e);
        });
      },
    });
    const actual = await ws.listen(port, host);
    this.wsServers.push(ws);
    return actual;
  }

  close() {
    clearInterval(this.sweeper);
    for (const s of this.servers) s.close();
    for (const w of this.wsServers) w.close();
    for (const c of [...this.clients.values()]) c.close();
    for (const p of this.pending.values()) {
      clearTimeout(p.gateTimer);
      p.sockets.forEach((s) => s.socket.destroy());
    }
    this.pending.clear();
    this.pendingByIp.clear();
    this.directory?.close();
    this.mailbox?.close();
  }

  /** browser: kam per WebSocket (listenWs). */
  async accept(socket, browser = false) {
    socket.setNoDelay(true);
    socket.setTimeout(HANDSHAKE_TIMEOUT_MS);
    socket.once('timeout', () => socket.destroy());
    socket.on('error', () => {});
    // Feste Frist bis zur Anmeldung bzw. zum Token – das Leerlauf-Limit oben beginnt mit jedem Byte neu.
    const deadline = setTimeout(() => socket.destroy(), this.limits.handshakeTimeoutMs);
    deadline.unref?.();
    socket.once('close', () => clearTimeout(deadline));
    const reader = new Reader(socket);
    const magic = await reader.read(5);
    if (magic.equals(MAGIC_DATA)) return this.acceptData(socket, reader, deadline);
    if (!magic.equals(MAGIC_CONTROL)) throw new Error('Unbekanntes Protokoll');
    if (this.clients.size >= this.limits.maxClients) throw new Error('Node voll');
    const address = addressBucket(socket.remoteAddress);
    if (!this.exempt.has(address) && (this.byIp.get(address)?.clients ?? 0) >= this.limits.clientsPerIp) throw new Error('Zu viele Verbindungen dieser Adresse');

    const hs = new HandshakeState({ initiator: false, prologue: PROLOGUE, s: this.identity });
    hs.readMessage(await reader.readFrame());
    socket.write(frame(hs.writeMessage(Buffer.from(JSON.stringify(this.hello())))));
    hs.readMessage(await reader.readFrame());
    const key = hs.remoteStaticKey.toString('hex');
    socket.removeAllListeners('timeout');
    clearTimeout(deadline);

    const client = new Client(this, socket, reader, hs.split(), key, browser);
    this.countIp(client.address, 'clients', 1);
    // Ein Gerät, eine Steuerverbindung: eine ältere wird ersetzt.
    this.clients.get(key)?.close();
    this.clients.set(key, client);
    this.meter?.login(key);
    this.log(`+ ${key.slice(0, 12)} (${this.clients.size} verbunden)`);
    client.loop().catch(() => client.close());
  }

  /** Zähler je Adresse (byIp) ändern; ohne Rest fliegt der Eintrag raus. */
  countIp(address, field, n) {
    const e = this.byIp.get(address) || { clients: 0, watched: 0 };
    e[field] += n;
    if (e.clients > 0 || e.watched > 0) this.byIp.set(address, e);
    else this.byIp.delete(address);
  }

  removeClient(client) {
    this.countIp(client.address, 'clients', -1);
    this.mailbox?.disconnect(client);
    if (this.clients.get(client.key) !== client) {
      // Schon ersetzt: still austragen, was sie beobachtete.
      this.unwatch(client);
      return;
    }
    this.clients.delete(client.key);
    // Nur wer mich sehen durfte (gegenseitig beobachtet), erfährt, dass ich weg bin.
    for (const watcher of this.watchers.get(client.key) || []) {
      if (!watcher.closed && this.mutual(watcher, client)) watcher.send({ t: 'presence', key: client.key, online: false });
    }
    this.unwatch(client);
    this.log(`- ${client.key.slice(0, 12)} (${this.clients.size} verbunden)`);
  }

  /** client beobachtet nichts mehr; leere Einträge fliegen raus (sonst wuchs watchers mit jedem je beobachteten Schlüssel). */
  unwatch(client) {
    for (const k of client.watch) {
      const set = this.watchers.get(k);
      if (!set) continue;
      set.delete(client);
      if (!set.size) this.watchers.delete(k);
    }
    this.watched -= client.watch.size;
    this.countIp(client.address, 'watched', -client.watch.size);
    client.watch = new Set();
  }

  /** Erreichbarkeit nur melden, wenn beide einander beobachten (also Kontakte sind). */
  mutual(a, b) {
    return a.watch.has(b.key) && b.watch.has(a.key);
  }

  handle(client, m) {
    if (!m || typeof m !== 'object') return;
    switch (m.t) {
      case 'ping':
        client.send({ t: 'pong' });
        break;
      case 'pong':
        break;
      case 'watch': {
        // Gedrosselt (bis zu 5000 Schlüssel je Nachricht): zu viele in einer Minute → das letzte gilt, sobald wieder Platz ist.
        const delay = client.watchDelay();
        if (delay > 0) {
          client.pendingWatch = m;
          if (!client.watchTimer) {
            client.watchTimer = setTimeout(() => {
              client.watchTimer = null;
              const next = client.pendingWatch;
              client.pendingWatch = null;
              if (next && !client.closed) this.handle(client, next);
            }, delay);
            client.watchTimer.unref?.();
          }
          break;
        }
        this.applyWatch(client, m);
        break;
      }
      case 'connect': {
        // Nur Zahl oder kurzer Text (die Apps zählen hoch): ref liegt bis zu 20 s beim Token und geht ein- bis zweimal zurück.
        const ref = typeof m.ref === 'number' || (typeof m.ref === 'string' && m.ref.length <= MAX_REF_LENGTH) ? m.ref : undefined;
        const askedAt = Date.now();
        const target = typeof m.key === 'string' ? this.clients.get(m.key) : null;
        // Wiederholt vergeblich angefragt (ein Anruf) an ein iPhone mit VoIP-Token: wecken (callwake.js).
        if (this.callWake && typeof m.key === 'string') this.callWake.connect(client.key, m.key, target || null);
        if (
          !target ||
          target === client ||
          !client.allowConnect() ||
          client.tunnels >= this.limits.maxTunnelsPerClient ||
          target.tunnels >= this.limits.maxTunnelsPerClient ||
          (!this.exempt.has(client.address) && (this.pendingByIp.get(client.address) || 0) >= this.limits.pendingPerIp)
        ) {
          this.unavailable(client, ref, askedAt);
          break;
        }
        const token = crypto.randomBytes(16);
        const hex = token.toString('hex');
        const p = { expires: askedAt + TOKEN_TTL_MS, sockets: [], a: client, b: target, address: client.address, ref, askedAt, gated: target.gate };
        this.addPending(hex, p);
        target.send({ t: 'incoming', from: client.key, token: token.toString('base64') });
        if (p.gated) {
          // Erst die Zusage des Ziels (seine Datenverbindung) – bis dahin weiß der Anfragende nicht, ob es da ist.
          client.send({ t: 'pending', ref });
          p.gateTimer = setTimeout(() => this.refuseTunnel(hex), this.limits.gateTimeoutMs);
          p.gateTimer.unref?.();
        } else {
          client.send({ t: 'ready', ref, token: token.toString('base64') });
        }
        break;
      }
      case 'gate':
        client.gate = true;
        break;
      case 'decline': {
        let hex = null;
        try {
          hex = typeof m.token === 'string' ? Buffer.from(m.token, 'base64').toString('hex') : null;
        } catch {
          hex = null;
        }
        const p = hex ? this.pending.get(hex) : null;
        if (p && p.b === client && p.gated && !p.accepted) this.refuseTunnel(hex);
        break;
      }
      case 'dir-register':
      case 'dir-remove':
      case 'dir-lookup':
        if (this.directory) this.handleDirectory(client, m);
        break;
      case 'wake':
        if (this.waker) this.handleWake(client, m);
        break;
      case 'mbox-open':
      case 'mbox-close':
      case 'mbox-fetch':
      case 'mbox-ack':
      case 'mbox-put':
      case 'mbox-fan':
        // Inhalte, Kennungen und Absender protokolliert das Postfach nicht.
        if (this.mailbox) this.mailbox.handle(client, m);
        break;
      default:
        break;
    }
  }

  /** Beobachtete Schlüssel einer Verbindung setzen; wer gegenseitig beobachtet und da ist, erfährt es. */
  applyWatch(client, m) {
    const keys = Array.isArray(m.keys) ? m.keys.filter((k) => typeof k === 'string' && KEY_PATTERN.test(k)).slice(0, this.limits.maxWatch) : [];
    this.unwatch(client);
    const room = Math.min(this.limits.watchTotal - this.watched, this.exempt.has(client.address) ? Infinity : this.limits.watchPerIp - (this.byIp.get(client.address)?.watched ?? 0));
    client.watch = new Set(keys.slice(0, Math.max(0, room)));
    this.watched += client.watch.size;
    this.countIp(client.address, 'watched', client.watch.size);
    for (const k of client.watch) {
      if (!this.watchers.has(k)) this.watchers.set(k, new Set());
      this.watchers.get(k).add(client);
    }
    const online = [...client.watch].filter((k) => {
      const other = this.clients.get(k);
      return other && this.mutual(client, other);
    });
    client.send({ t: 'online', keys: online });
    // Wer mich beobachtet und den ich jetzt auch beobachte, erfährt, dass ich da bin.
    for (const k of online) this.clients.get(k)?.send({ t: 'presence', key: client.key, online: true });
  }

  /**
   * „unavailable“ auf connect – frühestens UNAVAILABLE_MIN_MS plus Zufall nach der Anfrage ([askedAt]): Ein Ziel, das ablehnt
   * („gate“), antwortet nach seiner Laufzeit; ein fehlendes sofort. So sieht man den Unterschied nicht an der Zeit.
   */
  unavailable(client, ref, askedAt) {
    const wait = askedAt + UNAVAILABLE_MIN_MS + Math.floor(Math.random() * UNAVAILABLE_JITTER_MS) - Date.now();
    if (wait <= 0) {
      client.send({ t: 'unavailable', ref });
      return;
    }
    setTimeout(() => {
      if (!client.closed) client.send({ t: 'unavailable', ref });
    }, wait).unref?.();
  }

  /** Ziel lehnt ab oder sagt nicht rechtzeitig zu („gate“): Token weg, der Anfragende hört „unavailable“. */
  refuseTunnel(token) {
    const p = this.dropPending(token);
    if (!p) return;
    clearTimeout(p.gateTimer);
    p.sockets.forEach((s) => s.socket.destroy());
    this.unavailable(p.a, p.ref, p.askedAt);
  }

  /** Offenes Tunnel-Token anlegen bzw. austragen – mitgezählt je Adresse (pendingPerIp). */
  addPending(token, p) {
    this.pending.set(token, p);
    this.pendingByIp.set(p.address, (this.pendingByIp.get(p.address) || 0) + 1);
  }

  dropPending(token) {
    const p = this.pending.get(token);
    if (!p) return null;
    this.pending.delete(token);
    const n = (this.pendingByIp.get(p.address) || 0) - 1;
    if (n > 0) this.pendingByIp.set(p.address, n);
    else this.pendingByIp.delete(p.address);
    return p;
  }

  /** Weckruf im Auftrag des Teilnehmers (Browser); die Antwort trägt dieselbe ref. */
  handleWake(client, m) {
    const ref = typeof m.ref === 'number' || typeof m.ref === 'string' ? m.ref : null;
    this.waker.wake(m.push, { client: client.key, address: client.address }).then((r) => client.send({ t: 'woken', ref, ...r }));
  }

  /**
   * Verzeichnis-Anfragen. Eingetragen wird immer für den angemeldeten Schlüssel der Verbindung –
   * fremde Einträge kann niemand ändern. Protokolliert wird davon nichts.
   */
  handleDirectory(client, m) {
    const ref = typeof m.ref === 'number' || typeof m.ref === 'string' ? m.ref : null;
    const reply = { 'dir-register': 'dir-registered', 'dir-remove': 'dir-removed', 'dir-lookup': 'dir-result' }[m.t];
    if (!client.allowDirectory()) {
      client.send({ t: reply, ref, limited: true, retryAfter: 60, ...(reply === 'dir-result' ? { matches: [] } : {}) });
      return;
    }
    const dir = this.directory;
    switch (m.t) {
      case 'dir-register': {
        const ids = validIds(m.ids, this.limits.dirIdsPerKey);
        // Neue Kennungen kosten Kontingent je Adresse – gegen massenhaftes Vorbelegen fremder Nummern.
        const claims = dir.newClaims(client.key, ids);
        if (claims > this.claimsPerIp.available(client.address)) {
          client.send({ t: reply, ref, ids: [], taken: [], limited: true, retryAfter: this.claimsPerIp.retryAfter(client.address) });
          return;
        }
        const ttl = Number.isFinite(m.ttl) ? m.ttl * 1000 : undefined;
        const result = dir.register(client.key, ids, ttl);
        this.claimsPerIp.consume(client.address, claims);
        client.send({ t: reply, ref, ids: result.accepted, taken: result.taken, expires: result.expires, ...(result.full ? { full: true } : {}) });
        break;
      }
      case 'dir-remove': {
        const removed = dir.remove(client.key, Array.isArray(m.ids) ? m.ids : undefined);
        client.send({ t: reply, ref, removed });
        break;
      }
      case 'dir-lookup': {
        const ids = validIds(m.ids, this.limits.dirLookupIds);
        const granted = Math.min(ids.length, this.lookupsPerKey.available(client.key), this.lookupsPerIp.available(client.address));
        this.lookupsPerKey.consume(client.key, granted);
        this.lookupsPerIp.consume(client.address, granted);
        this.meter?.lookups(granted);
        const out = { t: reply, ref, matches: dir.lookup(ids.slice(0, granted)) };
        if (granted < ids.length) {
          out.limited = true;
          out.retryAfter = Math.max(this.lookupsPerKey.retryAfter(client.key), this.lookupsPerIp.retryAfter(client.address));
        } else if (Array.isArray(m.ids) && m.ids.length > this.limits.dirLookupIds) {
          out.limited = true; // zu viele auf einmal: den Rest in einer weiteren Anfrage
        }
        client.send(out);
        break;
      }
      default:
        break;
    }
  }

  async acceptData(socket, reader, deadline = null) {
    const token = (await reader.read(16)).toString('hex');
    const p = this.pending.get(token);
    if (!p || p.expires < Date.now() || p.sockets.length >= 2) throw new Error('Unbekanntes Token');
    socket.removeAllListeners('timeout');
    clearTimeout(deadline);
    const rest = reader.detach(socket);
    p.sockets.push({ socket, rest });
    if (p.gated && !p.accepted) {
      // Zusage: Die erste Datenverbindung ist die des Ziels – der Anfragende kennt das Token erst mit „ready“.
      p.accepted = true;
      clearTimeout(p.gateTimer);
      if (!p.a.closed) p.a.send({ t: 'ready', ref: p.ref, token: Buffer.from(token, 'hex').toString('base64') });
    }
    if (p.sockets.length < 2) return;
    this.dropPending(token);
    const [x, y] = p.sockets;
    // Die erste Datenverbindung ist inzwischen weg (etwa ein Browser, der die Seite schloss): Die zweite hinge sonst ohne
    // Gegenüber bis zum Leerlauf-Limit, und der Tunnel zählte so lange mit.
    if (x.socket.destroyed || y.socket.destroyed) {
      x.socket.destroy();
      y.socket.destroy();
      return;
    }
    this.pipe(x, y, p.a, p.b);
  }

  pipe(x, y, a, b) {
    this.tunnels += 1;
    a.tunnels += 1;
    b.tunnels += 1;
    let done = false;
    const finish = () => {
      if (done) return;
      done = true;
      this.tunnels -= 1;
      a.tunnels -= 1;
      b.tunnels -= 1;
      x.socket.destroy();
      y.socket.destroy();
    };
    for (const s of [x.socket, y.socket]) {
      s.setTimeout(DATA_IDLE_TIMEOUT_MS);
      s.on('timeout', finish);
      s.on('close', finish);
      s.on('error', finish);
    }
    if (x.rest.length) y.socket.write(x.rest);
    if (y.rest.length) x.socket.write(y.rest);
    x.socket.pipe(y.socket);
    y.socket.pipe(x.socket);
    const meter = this.meter;
    if (meter) {
      meter.tunnel();
      meter.relayed(x.rest.length + y.rest.length);
      // Zusätzlich zu pipe(): zählt nur die Länge, Fluss und Gegendruck bleiben bei pipe().
      x.socket.on('data', (d) => meter.relayed(d.length));
      y.socket.on('data', (d) => meter.relayed(d.length));
    }
  }

  sweep() {
    const now = Date.now();
    // Eigene Pings zählen für socket.setTimeout als Aktivität – ein verschwundenes Gerät bliebe sonst
    // minutenlang „online", und Tunnelanfragen an es liefen ins Leere.
    for (const c of [...this.clients.values()]) {
      if (now - c.lastReceived > SILENT_TIMEOUT_MS) {
        this.log(`~ ${c.key.slice(0, 12)} antwortet nicht mehr`);
        c.close();
      }
    }
    for (const [token, p] of [...this.pending]) {
      if (p.expires < now) {
        clearTimeout(p.gateTimer);
        p.sockets.forEach((s) => s.socket.destroy());
        this.dropPending(token);
      }
    }
    this.waker?.sweep();
    if (this.directory && now - this.lastDirSweep >= DIR_SWEEP_MS) {
      this.lastDirSweep = now;
      this.directory.sweep();
      this.lookupsPerKey.sweep();
      this.lookupsPerIp.sweep();
      this.claimsPerIp.sweep();
    }
    if (this.mailbox && now - this.lastMailboxSweep >= DIR_SWEEP_MS) {
      this.lastMailboxSweep = now;
      this.mailbox.sweep();
      this.callWake?.sweep();
    }
  }
}

module.exports = { Relay, Reader, frame, addressBucket, MAGIC_CONTROL, MAGIC_DATA, PROLOGUE };
