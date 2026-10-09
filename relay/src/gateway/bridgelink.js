'use strict';

/**
 * Client des Bridge-Links (meshup-bridge, docs/bridge-link.md): Unix-Socket, „MSHB“ 0x01, danach Rahmen aus 4 Byte
 * Länge (Big Endian) und genau einem CBOR-Element, Hülle {t, id?, re?, seq?, b}. Senden kerndeterministisch
 * (mesh/cbor.js).
 *
 *  - **hello** zuerst, mit Instanz und höchster übernommener seq; die Bridge wiederholt alles danach.
 *  - **Dauerhafte Nachrichten** (net.state, net.chat, net.ghost, net.event, net.receipt, net.ack, net.backfill …) tragen
 *    eine seq. Sie gehen der Reihe nach an onDurable; erst wenn das durch ist (das Gateway hat sie in seine
 *    Warteschlangen übernommen) und der Stand gespeichert ist, bestätigt ack{upTo} sie. seq ≤ lastSeq ist doppelt.
 *  - **Schnappschuss**, wenn die Bridge resyncNeeded meldet (erster Kontakt, neue Instanz, Lücke): Anfrage snapshot,
 *    davor kommen alle Zustände, Chats und Ghosts ohne seq (onSnapshotItem).
 *  - **Anfragen** mit id (net.send, net.read, net.cmd, net.login.*, snapshot, media.*), Antwort result {ok, error, data}.
 *  - ping → pong; goodbye{replaced}: ein anderer Client hat übernommen – länger warten, nicht dagegen ankämpfen.
 *  - Abbruch: neu verbinden mit wachsender Pause (1 s … 30 s).
 *
 * Mehrere Bridges (bridges.js): je Bridge ein eigener BridgeLink mit eigenem Socket, Token, Instanz und seq. name und
 * title kennzeichnen ihn in Protokoll und Fehlern („Bridge für Snapchat nicht verbunden“).
 *
 * Anrufe (call.v2, 1.15): Nennen beide Seiten call.v2, trägt das hello der Bridge calls {socket, proto, audio, video,
 * group} – den Socket des Call-Links (calllink.js, docs/call-link.md). Signale und Ton laufen nur dort, nie hier.
 */
const net = require('node:net');
const { EventEmitter } = require('node:events');
const cbor = require('../mesh/cbor');

const MAGIC = Buffer.from([0x4d, 0x53, 0x48, 0x42, 0x01]); // „MSHB“ 1
const PROTO = 1;
const MINOR = 15;
/**
 * media.request, ghost.info, cmd.chat seit 1.1 (P5: Medien nachfordern, Kontakt-Info, Chat-Befehle); story.style und
 * status.v1 seit 1.2 (P6: Status in beide Richtungen, Gestaltung von Text-Status); rich.v1 seit 1.3 (P7: Standort,
 * Live-Standort, Kontakte, Termine, Umfragen); presence.v1 seit 1.4 (Online-Status: net.cmd presence, net.presence);
 * status.own seit 1.5 (eigene Status von einem anderen Gerät: fromMe ohne txn); favorites.v1 seit 1.6 (Favoriten des
 * Netzes: net.chat userLocal.favorite, net.cmd favorite); preview.v1 seit 1.7 (Linkvorschau: NetContent.preview); album.v1
 * seit 1.8 (Alben: NetContent.album an Fotos und Videos in beide Richtungen); call.v1 seit 1.9 (Anrufe im Netz:
 * NetContent.type "call" je Zustand statt des Hinweises des Connectors); statuspreview.v1 seit 1.10 (Linkvorschau an
 * Text-Status: NetContent.preview im Status-Chat in beide Richtungen); cookielogin.v1 seit 1.11 (Cookie-Login mit WebView:
 * net.login userAgent, waitForUrl, extractJs, hidden, Felder mit required und sources – das Gateway reicht sie 1:1 an die
 * Geräte weiter); videonote.v1 seit 1.12 (Videonotizen: NetContent.videoNote an Videos); mentions.v1 seit 1.13 (Erwähnungen:
 * NetContent.mentionSpans an msg und edit in beide Richtungen, dazu die IDs in mentions); member.v1 seit 1.14
 * (Mitglieder einer Netz-Gruppe entfernen, bannen, entbannen, einladen: net.cmd member, erlaubt laut caps.member_actions);
 * call.v2 seit 1.15 (Anrufe in MeshUp führen: calls im hello der Bridge, Call-Link mit eigenem Socket, NetCall.here).
 */
const FEATURES = [
  'media.v1', 'backfill.v1', 'login.v1', 'cmd.v1', 'story.style', 'media.request', 'ghost.info', 'cmd.chat', 'status.v1', 'rich.v1', 'presence.v1',
  'status.own', 'favorites.v1', 'preview.v1', 'album.v1', 'call.v1', 'statuspreview.v1', 'cookielogin.v1', 'videonote.v1',
  'mentions.v1', 'member.v1', 'call.v2',
];
const MAX_FRAME = 4 * 1024 * 1024;
const ABSOLUTE_MAX_FRAME = 16 * 1024 * 1024;
const DURABLE = new Set(['net.state', 'net.chat', 'net.chat.gone', 'net.ghost', 'net.event', 'net.receipt', 'net.ack', 'net.backfill']);
const REQUEST_TIMEOUT_MS = 30000;
/** Bestätigungen gebündelt: höchstens so oft (davor wird state.json geschrieben). */
const ACK_DELAY_MS = 50;

class LinkError extends Error {
  constructor(error) {
    super(error?.message ? `${error.code}: ${error.message}` : error?.code || 'Fehler');
    this.code = error?.code || 'internal';
    this.retryable = !!error?.retryable;
    /** Meldung der Bridge ohne Code davor – so geht sie an die Geräte (etwa „Nur Admins dürfen …“); null = keine. */
    this.detail = typeof error?.message === 'string' && error.message ? error.message : null;
  }
}

class BridgeLink extends EventEmitter {
  /**
   * @param {{socketPath: string, token?: string, client?: string, state: {instance?: string, lastSeq?: number},
   *          saveState: (s) => void, onDurable: (msg) => Promise<void>|void, onSnapshotItem?: (msg) => void,
   *          log?: Function, connect?: () => net.Socket, name?: string, title?: () => string, features?: string[],
   *          ackDelay?: () => number}} o
   *   state/saveState: Instanz und letzte seq (dauerhaft, vor jedem ack gespeichert). name: Name der Bridge im Protokoll
   *   (bei mehreren), title: wie sie in Fehlern heißt (Standard „Bridge“). features: was das Gateway im hello nennt (Standard
   *   alle; ohne Call-Link fehlt call.v2). ackDelay: Bündelung der Bestätigungen (während eines Anrufs seltener).
   */
  constructor({ socketPath, token = '', client = 'meshup-gateway/0.1.0', state, saveState, onDurable, onSnapshotItem = () => {}, log = () => {}, connect = null, name = '', title = null, features = FEATURES, ackDelay = () => ACK_DELAY_MS }) {
    super();
    this.socketPath = socketPath;
    this.name = name;
    this.titleFn = title || (() => 'Bridge');
    this.tag = name ? `Bridge-Link „${name}“` : 'Bridge-Link';
    this.token = token;
    this.client = client;
    this.state = { instance: state?.instance || '', lastSeq: state?.lastSeq || 0 };
    this.saveState = saveState;
    this.onDurable = onDurable;
    this.onSnapshotItem = onSnapshotItem;
    this.log = log;
    this.connectFn = connect || (() => net.connect(this.socketPath));
    this.socket = null;
    this.connected = false;
    this.server = null; // hello der Bridge
    this.nextId = 1;
    this.pending = new Map();
    this.chain = Promise.resolve();
    this.ackTimer = null;
    this.ackedSeq = this.state.lastSeq;
    this.stopped = true;
    this.backoff = 1000;
    this.inSnapshot = false;
    this.features = features;
    this.ackDelay = ackDelay;
  }

  /** Wie die Bridge in Fehlern heißt („Bridge für Snapchat“). */
  get title() {
    return this.titleFn();
  }

  start() {
    if (!this.stopped) return;
    this.stopped = false;
    this.connectLoop();
  }

  stop() {
    this.stopped = true;
    clearTimeout(this.retryTimer);
    clearTimeout(this.ackTimer);
    this.ackTimer = null;
    // Übernommenes festhalten (ohne ack): nach dem Neustart nennt hello es als lastSeq.
    if (this.state.lastSeq > this.ackedSeq) this.saveState({ ...this.state });
    this.socket?.destroy();
  }

  connectLoop() {
    if (this.stopped) return;
    let socket;
    try {
      socket = this.connectFn();
    } catch (err) {
      this.scheduleRetry(err);
      return;
    }
    this.socket = socket;
    let buf = Buffer.alloc(0);
    let greeted = false;
    let failed = null;
    const onData = (d) => {
      buf = buf.length ? Buffer.concat([buf, d]) : d;
      try {
        if (!greeted) {
          if (buf.length < 5) return;
          const magic = buf.subarray(0, 5);
          buf = buf.subarray(5);
          if (!magic.subarray(0, 4).equals(MAGIC.subarray(0, 4))) throw new Error('Kein Bridge-Link');
          if (magic[4] !== PROTO) throw new Error(`Bridge spricht Version ${magic[4]}`);
          greeted = true;
          this.sendRaw({ t: 'hello', b: this.helloBody() });
        }
        while (buf.length >= 4) {
          const len = buf.readUInt32BE(0);
          if (len === 0 || len > Math.min(this.maxFrame || MAX_FRAME, ABSOLUTE_MAX_FRAME)) throw new Error(`Rahmen ungültig (${len} Byte)`);
          if (buf.length < 4 + len) break;
          const frame = buf.subarray(4, 4 + len);
          buf = buf.subarray(4 + len);
          this.handle(cbor.decode(frame));
        }
      } catch (err) {
        failed = err;
        socket.destroy();
      }
    };
    socket.on('connect', () => {
      socket.write(MAGIC);
    });
    socket.on('data', onData);
    socket.on('error', (err) => {
      failed = failed || err;
    });
    socket.on('close', () => {
      const was = this.connected;
      this.connected = false;
      this.socket = null;
      for (const p of this.pending.values()) p.reject(new LinkError({ code: 'network_error', message: `${this.title} getrennt`, retryable: true }));
      this.pending.clear();
      if (was) this.emit('disconnected', failed);
      this.scheduleRetry(failed);
    });
  }

  scheduleRetry(err) {
    if (this.stopped) return;
    if (err && this.backoff >= 8000) this.log(`${this.tag}: ${err.message || err} – neuer Versuch in ${Math.round(this.backoff / 1000)} s`);
    clearTimeout(this.retryTimer);
    this.retryTimer = setTimeout(() => this.connectLoop(), this.replacedUntil > Date.now() ? Math.max(this.backoff, 60000) : this.backoff);
    this.retryTimer.unref?.();
    this.backoff = Math.min(this.backoff * 2, 30000);
  }

  helloBody() {
    return {
      proto: PROTO,
      minor: MINOR,
      features: this.features,
      maxFrame: MAX_FRAME,
      client: this.client,
      ...(this.token ? { token: this.token } : {}),
      ...(this.state.instance ? { instance: this.state.instance } : {}),
      ...(this.state.lastSeq ? { lastSeq: this.state.lastSeq } : {}),
    };
  }

  sendRaw(msg) {
    if (!this.socket || this.socket.destroyed) return false;
    const body = cbor.encode(msg);
    const head = Buffer.alloc(4);
    head.writeUInt32BE(body.length, 0);
    this.socket.write(Buffer.concat([head, body]));
    return true;
  }

  handle(msg) {
    const t = msg?.t;
    const b = msg?.b ?? {};
    switch (t) {
      case 'hello':
        this.onHello(b);
        return;
      case 'ping':
        this.sendRaw({ t: 'pong' });
        return;
      case 'pong':
        return;
      case 'goodbye':
        this.log(`${this.tag}: goodbye (${b.reason})`);
        if (b.reason === 'replaced') this.replacedUntil = Date.now() + 60000;
        this.emit('goodbye', b.reason);
        return;
      case 'result': {
        const p = this.pending.get(msg.re);
        if (!p) return;
        this.pending.delete(msg.re);
        clearTimeout(p.timer);
        if (b.ok) p.resolve(b.data ?? null);
        else p.reject(new LinkError(b.error));
        return;
      }
      case 'media.chunk': {
        const p = this.pending.get(msg.re);
        if (p?.idle) p.timer.refresh();
        p?.onChunk?.(b);
        return;
      }
      default:
        break;
    }
    if (DURABLE.has(t) && msg.seq != null) {
      const seq = Number(msg.seq);
      this.chain = this.chain.then(() => this.durable(seq, msg)).catch((err) => {
        // Verarbeitung gescheitert: nicht bestätigen – nach dem Neuverbinden kommt sie wieder.
        this.log(`${this.tag}: ${t} (seq ${seq}) nicht verarbeitet: ${err.message} – Verbindung neu`);
        this.socket?.destroy();
      });
      return;
    }
    if (DURABLE.has(t)) {
      // Ohne seq: Teil eines Schnappschusses.
      this.onSnapshotItem(msg);
      return;
    }
    this.emit('volatile', msg); // net.login, net.typing, net.presence
  }

  async durable(seq, msg) {
    if (seq <= this.state.lastSeq) {
      this.scheduleAck();
      return;
    }
    await this.onDurable(msg);
    this.state.lastSeq = seq;
    this.scheduleAck();
  }

  /** Bestätigen, sobald der Stand gespeichert ist – gebündelt, höchstens alle 50 ms (während eines Anrufs seltener). */
  scheduleAck() {
    if (this.ackTimer) return;
    this.ackTimer = setTimeout(() => {
      this.ackTimer = null;
      this.flushAck();
    }, this.ackDelay());
    this.ackTimer.unref?.();
  }

  flushAck() {
    if (this.stopped || this.state.lastSeq === 0 || this.state.lastSeq <= this.ackedSeq) return;
    this.saveState({ ...this.state });
    if (this.sendRaw({ t: 'ack', b: { upTo: this.state.lastSeq } })) this.ackedSeq = this.state.lastSeq;
  }

  onHello(b) {
    this.server = b;
    this.maxFrame = Math.min(MAX_FRAME, Number(b.maxFrame) || MAX_FRAME);
    const instance = b.bridge?.instance || '';
    const newInstance = instance && instance !== this.state.instance;
    if (newInstance) {
      // Neue Datenbank der Bridge: die seq beginnt von vorn.
      if (this.state.instance) this.log(`${this.tag}: neue Instanz ${instance.slice(0, 8)} – Zählung beginnt neu`);
      this.state = { instance, lastSeq: 0 };
      this.ackedSeq = 0;
      this.saveState({ ...this.state });
    }
    this.connected = true;
    this.backoff = 1000;
    this.log(`${this.tag} verbunden: meshup-bridge ${b.bridge?.version ?? '?'}${b.resyncNeeded ? ' (Schnappschuss nötig)' : ''}`);
    this.emit('connected', b);
    if (b.resyncNeeded || newInstance) this.snapshot().catch((err) => this.log(`${this.tag}: Schnappschuss fehlgeschlagen: ${err.message}`));
  }

  async snapshot() {
    this.inSnapshot = true;
    try {
      const data = await this.request('snapshot', {}, { timeoutMs: 120000 });
      this.emit('snapshot', data);
      return data;
    } finally {
      this.inSnapshot = false;
    }
  }

  /**
   * Anfrage mit id; liefert result.data oder wirft LinkError (code, retryable). idle: Die Frist beginnt mit jedem
   * media.chunk neu (große Medien).
   */
  request(t, body = {}, { timeoutMs = REQUEST_TIMEOUT_MS, onChunk = null, idle = false } = {}) {
    if (!this.connected) return Promise.reject(new LinkError({ code: 'network_error', message: `${this.title} nicht verbunden`, retryable: true }));
    const id = this.nextId++;
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(id);
        reject(new LinkError({ code: 'timeout', message: `${t}: keine Antwort`, retryable: true }));
      }, timeoutMs);
      timer.unref?.();
      this.pending.set(id, { resolve, reject, timer, onChunk, idle });
      this.sendRaw({ t, id, b: body });
    });
  }

  /** Hat die verbundene Bridge das Feature im hello genannt? */
  has(feature) {
    return this.connected && Array.isArray(this.server?.features) && this.server.features.includes(feature);
  }

  /**
   * Anrufe in MeshUp (call.v2): calls aus dem hello der Bridge – {socket (absolut), proto 1, audio, video, group} – oder
   * null (nicht verbunden, eine Seite ohne call.v2, kein bzw. unbrauchbares calls).
   */
  get calls() {
    const c = this.server?.calls;
    if (!this.connected || !this.features.includes('call.v2') || !this.has('call.v2') || !c || typeof c !== 'object') return null;
    if (typeof c.socket !== 'string' || !c.socket.startsWith('/') || Number(c.proto) !== 1) return null;
    return { socket: c.socket, proto: 1, audio: c.audio !== false, video: !!c.video, group: !!c.group };
  }

  /** Ohne Antwort (net.typing). */
  notify(t, body) {
    return this.connected && this.sendRaw({ t, b: body });
  }
}

module.exports = { BridgeLink, LinkError, DURABLE, FEATURES };
