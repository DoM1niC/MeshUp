'use strict';

/**
 * Verbindungen des Gateways zu den Geräten des Besitzers – so, wie die App sie zu einem Kontakt hält (MeshEngine,
 * RelayTransport, TcpTransport), damit eine unveränderte App das Gateway für einen gewöhnlichen Kontakt hält:
 *
 *  - **Mesh-Node** (ausgehend, keine eingehenden Ports nötig): Steuerverbindung MSHR 0x01 mit Schlüssel B, `watch` auf die
 *    Geräte des Besitzers; ist eins da (online/presence), wird ein Tunnel angefragt (connect → ready → MSHR 0x02 + Token).
 *    Wie die App: das Gerät mit dem kleineren Schlüssel fragt sofort, das andere nach 4 s; angefragt wird je Gerät höchstens
 *    alle 30 s. Tunnel, um die ein Gerät bittet (incoming), werden immer angenommen – auch von Unbekannten (Kopplung); was
 *    sie schicken dürfen, entscheidet das Gateway.
 *  - **LAN** (optional, --listen): TCP-Server; die App verbindet sich über eine feste Adresse (Einstellungen → Mesh →
 *    feste Adressen) oder einen Tunnel. mDNS-Werbung macht das Gateway nicht.
 *
 * In jedem Strom läuft SecureLink (Noise XX Ende-zu-Ende Gerät ↔ Gateway). Doppelte Verbindungen zu einem Gerät löst das
 * Gateway nach derselben Regel auf wie die App (MeshEngine.prefer): bessere Technik (LAN vor Mesh-Node), sonst die, deren
 * Initiator den kleineren Schlüssel hat, sonst die neuere – nachdem geprüft ist, dass die alte noch antwortet; was das Gerät
 * währenddessen über die neue schickt, wird noch gelesen. Lebenszeichen wie in der App: PING alle 20 s, nach 70 s Stille ist
 * die Verbindung tot. Wie in der App geht vor dem ersten Umschlag nach 15 s Stille ein PING raus; kommt binnen 5 s nichts, ist
 * der Tunnel tot (Netzwechsel, Funkloch des Handys) – getrennt wird gleich, und das Gateway weckt das Gerät, statt bis zu 70 s
 * ins Leere zu schreiben.
 *
 * Anrufe über eine Bridge (Call-Link, calls.js): Ton geht mit sendRealtime raus – verworfen statt gestaut, wenn schon zu viel
 * ungeschrieben im Socket liegt. Ruft die Bridge ein schlafendes Gerät (wake), fragt urgentTunnel den Tunnel sofort an und,
 * sobald das Gerät am Node auftaucht, ohne die 4 s für die zweite Seite und ohne die 30-s-Sperre.
 */
const net = require('node:net');
const { EventEmitter } = require('node:events');
const { RelayClient } = require('../client');
const { SecureLink, FrameType } = require('../mesh/securelink');

const MEDIUM = { lan: 2, relay: 0 };
const KEEPALIVE_MS = 20000;
const LINK_TIMEOUT_MS = 70000;
const TICK_MS = 2000;
const PROBE_TIMEOUT_MS = 5000;
const TUNNEL_RETRY_MS = 30000;
const SECOND_SIDE_DELAY_MS = 4000;
const RECHECK_MS = 15000;
const NODE_SILENCE_MS = 95000;
/** So lange still: vor dem nächsten Umschlag erst nachfragen (Session.probeIfQuiet), Antwortfrist darauf. */
const QUIET_MS = 15000;
const QUIET_REPLY_MS = 5000;
/** Echtzeit (Anrufton): ab so viel Ungeschriebenem im Socket verwerfen – rund 25 Pakete, eine halbe Sekunde Ton. */
const REALTIME_MAX = 4608;
/** So lange gilt ein Gerät nach urgentTunnel als dringend (Klingeln dauert höchstens 90 s, die App wacht vorher auf). */
const URGENT_MS = 60000;

/** "host:port" bzw. "[v6]:port" → {host, port}. */
function parseAddress(address, defaultPort) {
  const t = String(address).trim();
  const m = /^\[([^\]]+)\](?::(\d+))?$/.exec(t) || /^([^:]+)(?::(\d+))?$/.exec(t);
  if (!m) throw new Error(`Ungültige Adresse ${address}`);
  return { host: m[1], port: m[2] ? Number(m[2]) : defaultPort };
}

class Session {
  constructor(link, kind) {
    this.link = link;
    this.kind = kind;
    this.key = link.remoteKeyHex;
    this.hello = link.remoteHello;
    this.medium = MEDIUM[kind] ?? 0;
    this.since = Date.now();
    this.lastPing = 0;
    this.known = new Set();
  }

  get usable() {
    return !this.link.closed;
  }

  /** Frames lesen – höchstens einmal je Verbindung. */
  start() {
    if (this.started) return;
    this.started = true;
    this.link.start();
  }

  get lastReceived() {
    return this.link.lastReceived;
  }

  /** Erster Umschlag nach Stille: vorher ein PING – antwortet nichts, trennt Peers.tick nach QUIET_REPLY_MS. */
  probeIfQuiet(now = Date.now()) {
    if (now - this.lastReceived <= QUIET_MS || this.quietProbeAt > this.lastReceived) return;
    this.link.send(FrameType.PING);
    if (!this.link.closed) this.quietProbeAt = now;
  }

  send(type, body) {
    if (type === FrameType.ENVELOPE) this.probeIfQuiet();
    return this.link.send(type, body);
  }

  close() {
    this.link.close();
  }
}

class Peers extends EventEmitter {
  /**
   * @param {{identity, hello: () => object, nodes?: string[], listen?: string|null, shouldConnect: (key: string) => boolean,
   *          watchKeys: () => string[], log?: Function, dial?: ((host: string, port: number) => Promise<import('node:net').Socket>)|null}} o
   *   hello: eigenes Hello (Name, relay: false, features); shouldConnect: Tunnel zu diesem Gerät anfragen?
   *   dial: Verbindung zum Node selbst aufbauen (über einen Proxy, proxy.js) – für die Steuer- und alle Datenverbindungen;
   *   ohne: direkt per TCP. LAN-Verbindungen (listen) sind immer direkt.
   */
  constructor({ identity, hello, nodes = [], listen = null, shouldConnect, watchKeys, log = () => {}, dial = null }) {
    super();
    this.dial = dial;
    this.identity = identity;
    this.myKey = identity.publicKey.toString('hex');
    this.hello = hello;
    this.nodes = nodes;
    this.listenAddress = listen;
    this.shouldConnect = shouldConnect;
    this.watchKeys = watchKeys;
    this.log = log;
    this.sessions = new Map(); // Schlüssel → Session (die gültige)
    this.relays = new Map(); // Node → {client, online:Set, refs:Map, asked:Map}
    this.stopped = true;
    this.server = null;
    this.ticker = null;
    /** Schlüssel → bis wann dringend verbinden (urgentTunnel). */
    this.urgent = new Map();
  }

  async start() {
    this.stopped = false;
    for (const node of this.nodes) this.runNode(node);
    if (this.listenAddress) {
      const { host, port } = parseAddress(this.listenAddress, 47474);
      this.server = net.createServer((socket) => this.accept(socket, 'lan', false, `${socket.remoteAddress}:${socket.remotePort}`));
      await new Promise((resolve, reject) => {
        this.server.once('error', reject);
        this.server.listen({ host, port }, () => {
          this.server.off('error', reject);
          // Fehler im Betrieb (etwa keine Dateideskriptoren mehr beim Annehmen): melden – ohne Listener beendete ein
          // 'error' des Servers den Prozess.
          this.server.on('error', (err) => this.log(`LAN-Server: ${err.message}`));
          resolve();
        });
      });
      this.lanPort = this.server.address().port;
    }
    this.ticker = setInterval(() => this.tick(), TICK_MS);
    this.ticker.unref?.();
  }

  stop() {
    this.stopped = true;
    clearInterval(this.ticker);
    this.server?.close();
    for (const r of this.relays.values()) r.client?.close();
    for (const s of this.sessions.values()) s.close();
    this.sessions.clear();
  }

  // ---------------------------------------------------------------- Mesh-Node

  async runNode(node) {
    let backoff = 2000;
    const { host, port } = parseAddress(node, 47480);
    while (!this.stopped) {
      let client;
      try {
        client = await RelayClient.connect({ host, port, identity: this.identity, dial: this.dial ? () => this.dial(host, port) : null });
      } catch (err) {
        this.log(`Mesh-Node ${node} nicht erreichbar: ${err.message}`);
        await new Promise((r) => setTimeout(r, backoff).unref?.());
        backoff = Math.min(backoff * 2, 60000);
        continue;
      }
      // Während des Verbindens beendet (etwa ein Mandant, der gleich nach dem Start gelöscht wird): nicht offen lassen.
      if (this.stopped) {
        client.close();
        break;
      }
      backoff = 2000;
      const r = { client, node, online: new Set(), refs: new Map(), asked: new Map(), nextRef: 1, lastMessage: Date.now(), watching: '' };
      this.relays.set(node, r);
      this.log(`Mit Mesh-Node ${node} verbunden (${client.info?.name ?? '?'})`);
      client.on('message', (m) => this.onRelayMessage(r, m));
      this.updateWatch();
      const err = await client.closed;
      this.relays.delete(node);
      if (!this.stopped) this.log(`Mesh-Node ${node} getrennt: ${err?.message ?? 'geschlossen'}`);
      await new Promise((resolve) => setTimeout(resolve, 1000).unref?.());
    }
  }

  /** Beobachtete Schlüssel neu setzen (Besitzer gebunden, Geräteliste geändert). */
  updateWatch() {
    const keys = [...new Set(this.watchKeys())].filter((k) => k !== this.myKey);
    const sig = keys.join(',');
    for (const r of this.relays.values()) {
      if (r.watching === sig) continue;
      r.watching = sig;
      r.client.send({ t: 'watch', keys });
    }
  }

  onRelayMessage(r, m) {
    r.lastMessage = Date.now();
    switch (m.t) {
      case 'online':
        r.online = new Set(m.keys || []);
        for (const k of r.online) this.onPeerOnline(r, k);
        break;
      case 'presence':
        if (m.online) {
          r.online.add(m.key);
          r.asked.delete(m.key);
          this.onPeerOnline(r, m.key);
        } else {
          r.online.delete(m.key);
        }
        break;
      case 'ready': {
        const key = r.refs.get(m.ref);
        r.refs.delete(m.ref);
        if (!key || !m.token) break;
        this.openTunnel(r, m.token, true, key);
        break;
      }
      case 'incoming':
        if (m.token) this.openTunnel(r, m.token, false, m.from);
        break;
      case 'unavailable': {
        const key = r.refs.get(m.ref);
        r.refs.delete(m.ref);
        if (key) r.asked.delete(key);
        break;
      }
      default:
        break;
    }
  }

  onPeerOnline(r, key) {
    if (this.hasSession(key) || !this.shouldConnect(key)) return;
    if (this.isUrgent(key)) this.requestTunnel(key, r, { force: true });
    else if (this.myKey < key) this.requestTunnel(key, r);
    else {
      setTimeout(() => {
        if (!this.hasSession(key)) this.requestTunnel(key, r);
      }, SECOND_SIDE_DELAY_MS).unref?.();
    }
  }

  /** Tunnel zu key anfragen – über den Node, an dem er gemeldet ist (sonst über alle); höchstens alle 30 s. */
  requestTunnel(key, via = null, { force = false } = {}) {
    if (key === this.myKey || this.hasSession(key)) return false;
    const relays = via ? [via] : [...this.relays.values()].sort((a, b) => Number(b.online.has(key)) - Number(a.online.has(key)));
    for (const r of relays) {
      const last = r.asked.get(key) || 0;
      if (!force && Date.now() - last < TUNNEL_RETRY_MS) continue;
      r.asked.set(key, Date.now());
      const ref = r.nextRef++;
      r.refs.set(ref, key);
      r.client.send({ t: 'connect', key, ref });
      return true;
    }
    return false;
  }

  /**
   * Dringend verbinden (eingehender Anruf über die Bridge): Tunnel sofort anfragen, ohne 30-s-Sperre; taucht das Gerät
   * erst später am Node auf (es wird gerade geweckt), gleich dann – ohne die 4 s für die zweite Seite. Gilt [ms] lang.
   */
  urgentTunnel(key, ms = URGENT_MS) {
    if (key === this.myKey) return false;
    this.urgent.set(key, Date.now() + ms);
    if (this.hasSession(key)) return false;
    return this.requestTunnel(key, null, { force: true });
  }

  isUrgent(key) {
    const until = this.urgent.get(key);
    if (!until) return false;
    if (until > Date.now()) return true;
    this.urgent.delete(key);
    return false;
  }

  async openTunnel(r, token, initiator, expectedKey) {
    let socket;
    try {
      socket = await r.client.openData(token);
    } catch (err) {
      this.log(`Tunnel über ${r.node} nicht geöffnet: ${err.message}`);
      return;
    }
    const session = await this.accept(socket, 'relay', initiator, `Mesh-Node ${r.node}`);
    if (session && expectedKey && session.key !== expectedKey) this.log(`Tunnel zu ${expectedKey.slice(0, 8)} landete bei ${session.key.slice(0, 8)}`);
    if (!session && expectedKey) r.asked.delete(expectedKey);
  }

  // ---------------------------------------------------------------- Verbindungen

  async accept(socket, kind, initiator, description) {
    socket.setNoDelay?.(true);
    socket.on('error', () => {});
    let link;
    try {
      link = await SecureLink.handshake(socket, { identity: this.identity, hello: this.hello(), initiator, description });
    } catch (err) {
      this.log(`Handshake (${description}) fehlgeschlagen: ${err.message}`);
      return null;
    }
    if (link.remoteKeyHex === this.myKey || this.stopped) {
      link.close();
      return null;
    }
    const session = new Session(link, kind);
    // Schon vor der Entscheidung über Doppelte: Was über eine weichende Verbindung noch ankommt, stammt vom selben,
    // geprüften Gerät (siehe register).
    link.on('frame', (type, body) => this.onFrame(session, type, body));
    const kept = await this.register(session);
    if (!kept) return null;
    link.on('close', () => this.unregister(session));
    this.urgent.delete(session.key);
    session.start();
    this.log(`Verbunden mit ${session.hello.name || '?'} (${session.key.slice(0, 8)}) über ${kind === 'lan' ? 'LAN' : 'Mesh-Node'}`);
    this.emit('session', session);
    return session;
  }

  /** Wie MeshEngine.prefer: soll a (neu) statt b (bestehend) gelten? */
  prefer(a, b) {
    if (!b.usable) return true;
    if (!a.usable) return false;
    if (a.medium !== b.medium) return a.medium > b.medium;
    const aInit = a.link.initiator ? this.myKey : a.key;
    const bInit = b.link.initiator ? this.myKey : b.key;
    if (aInit !== bInit) return aInit < bInit;
    return true;
  }

  async register(s) {
    const old = this.sessions.get(s.key);
    if (old && old.usable && !this.prefer(s, old)) {
      // Während der Prüfung schon lesen: Das Gerät hält die neue Verbindung womöglich für die gültige, bis es die andere
      // sieht (es hat sie als Erstes fertig), und schickt darüber – NET_WATCH, Tippen und andere einmalige Frames gingen
      // sonst ungelesen mit ihr verloren.
      s.start();
      // Lebt die bestehende überhaupt noch? Sonst übernimmt die neue (MeshEngine.probeRivals).
      if (await this.isAlive(old)) {
        s.close();
        return false;
      }
      this.log(`Verbindung zu ${s.key.slice(0, 8)} antwortet nicht mehr – die neue übernimmt`);
    }
    this.sessions.set(s.key, s);
    if (old && old !== s) old.close();
    return true;
  }

  async isAlive(s) {
    const since = Date.now();
    if (!s.send(FrameType.PING)) return false;
    const deadline = since + PROBE_TIMEOUT_MS;
    while (Date.now() < deadline && s.usable) {
      if (s.lastReceived >= since) return true;
      await new Promise((r) => setTimeout(r, 100));
    }
    return false;
  }

  unregister(s) {
    if (this.sessions.get(s.key) !== s) return;
    this.sessions.delete(s.key);
    this.log(`Getrennt von ${s.hello.name || '?'} (${s.key.slice(0, 8)})`);
    this.emit('session-closed', s);
    // Gleich wieder über den Node versuchen, wenn das Gerät dort ist.
    for (const r of this.relays.values()) {
      if (r.online.has(s.key)) {
        r.asked.delete(s.key);
        this.onPeerOnline(r, s.key);
      }
    }
  }

  onFrame(s, type, body) {
    switch (type) {
      case FrameType.PING:
        s.send(FrameType.PONG);
        return;
      case FrameType.PONG:
        return;
      default:
        this.emit('frame', s, type, body);
    }
  }

  hasSession(key) {
    return !!this.sessions.get(key)?.usable;
  }

  session(key) {
    const s = this.sessions.get(key);
    return s?.usable ? s : null;
  }

  send(key, type, body) {
    const s = this.session(key);
    return s ? (s.send(type, body), true) : false;
  }

  /**
   * Echtzeit (Anrufton, -bild): über die gerade gültige Verbindung – nach einem Wechsel also gleich über die neue –, aber
   * verworfen statt gestaut. false = keine Verbindung oder mehr als max Byte ungeschrieben im Socket.
   */
  sendRealtime(key, type, body, max = REALTIME_MAX) {
    const s = this.session(key);
    if (!s) return false;
    if ((s.link.socket?.writableLength || 0) > max) return false;
    s.send(type, body);
    return s.usable;
  }

  /** Ungeschriebenes im Socket der Verbindung zu key (0 ohne Verbindung). */
  backlog(key) {
    return this.session(key)?.link.socket?.writableLength || 0;
  }

  tick() {
    const now = Date.now();
    for (const s of [...this.sessions.values()]) {
      if (now - s.lastReceived > LINK_TIMEOUT_MS) {
        this.log(`Zeitüberschreitung bei ${s.key.slice(0, 8)}`);
        s.close();
        continue;
      }
      if (s.quietProbeAt > s.lastReceived && now - s.quietProbeAt > QUIET_REPLY_MS) {
        this.log(`${s.key.slice(0, 8)} antwortet nach Stille nicht – Verbindung getrennt`);
        s.close();
        continue;
      }
      if (now - s.lastPing >= KEEPALIVE_MS) {
        s.lastPing = now;
        s.send(FrameType.PING);
      }
    }
    for (const r of this.relays.values()) {
      if (now - r.lastMessage > NODE_SILENCE_MS) {
        this.log(`Mesh-Node ${r.node} schweigt – neu verbinden`);
        r.client.close();
        continue;
      }
      if (now - (r.lastRecheck || 0) >= RECHECK_MS) {
        r.lastRecheck = now;
        for (const k of r.online) this.onPeerOnline(r, k);
      }
    }
  }

  stats() {
    return {
      nodes: [...this.relays.keys()],
      sessions: [...this.sessions.values()].map((s) => ({ key: s.key.slice(0, 8), kind: s.kind, name: s.hello.name, since: s.since })),
      online: [...new Set([...this.relays.values()].flatMap((r) => [...r.online]))].map((k) => k.slice(0, 8)),
    };
  }
}

module.exports = { Peers, Session, parseAddress, QUIET_MS, QUIET_REPLY_MS, REALTIME_MAX, URGENT_MS };
