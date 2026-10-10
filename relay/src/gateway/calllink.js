'use strict';

/**
 * Client des Call-Links 1.0 (docs/call-link.md): je Bridge ein eigener Unix-Socket (call.sock) neben dem Bridge-Link, nur
 * für Anrufe in Echtzeit – Signale (CallSignal) und Ton (CALL_AUDIO) zwischen den Geräten des Besitzers und der Bridge, die
 * selbst das MeshUp-Anrufprotokoll spricht. Getrennt vom Bridge-Link, weil die Bridge dort Anfragen synchron abarbeitet
 * (media.get blockiert Sekunden) und das Gateway dauerhafte Nachrichten seriell hinter Medien verarbeitet.
 *
 *   Präambel  „MSHC“ 0x01, in beide Richtungen
 *   Rahmen    u32 BE len | u8 kind | body      (len zählt kind und body: 1 … 1 MiB)
 *   kind      0x00 CTL  CBOR-Map {t, …} (kerndeterministisch, mesh/cbor.js)
 *             0x40 SIG  key[32] | CallSignal-CBOR (Inhalt des Frames CALL_SIGNAL)
 *             0x41 AUD  key[32] | CALL_AUDIO (seq u16 BE | ADPCM, 165 B je 20 ms)
 *             0x42 VID  key[32] | CALL_VIDEO (reserviert für Stufe 4)
 *
 *  - Das Gateway schickt Präambel und hello sofort (proto, minor, token und instance der Bridge-Link-Sitzung, Schlüssel B,
 *    Konto A); die Bridge antwortet mit ihrem hello – oder mit bye{reason} und schließt. Vorher gilt nur CTL.
 *  - ping alle 5 s (beide Seiten); kommt 15 s lang kein Byte, ist die Verbindung tot. Neu verbinden mit wachsender Pause
 *    1 s … 30 s, nach bye{replaced} (ein anderes Gateway hat übernommen) mindestens 60 s.
 *  - SIG und CTL gehen nie verloren, solange die Verbindung steht; AUD und VID verwirft der Client, sobald mehr als 64 KiB
 *    ungeschrieben im Socket liegen – lieber eine Lücke als Ton mit wachsender Verzögerung.
 *  - Unbekannte kinds und CTL-Typen werden überlesen (spätere Versionen); ein kaputter Rahmen beendet die Verbindung.
 */
const net = require('node:net');
const { EventEmitter } = require('node:events');
const cbor = require('../mesh/cbor');
const { ByteQueue } = require('./bytequeue');

const MAGIC = Buffer.from([0x4d, 0x53, 0x48, 0x43, 0x01]); // „MSHC“ 1
const PROTO = 1;
const MINOR = 0;
/** Arten der Rahmen – SIG, AUD und VID absichtlich gleich dem FrameType der App. */
const Kind = { CTL: 0x00, SIG: 0x40, AUD: 0x41, VID: 0x42 };
const KEY_LEN = 32;
const MAX_FRAME = 1024 * 1024;
const PING_MS = 5000;
const DEAD_MS = 15000;
const HELLO_TIMEOUT_MS = 10000;
/** Ab so viel Ungeschriebenem im Socket verwirft der Client Ton und Bild. */
const MEDIA_BACKLOG_MAX = 64 * 1024;
const REPLACED_WAIT_MS = 60000;
const BACKOFF_MIN_MS = 1000;
const BACKOFF_MAX_MS = 30000;

class CallLinkError extends Error {}

/** Rahmen auf der Leitung: u32 BE len | kind | [key] | body. */
function encodeFrame(kind, key, body) {
  const len = 1 + (key ? KEY_LEN : 0) + body.length;
  if (len > MAX_FRAME) throw new CallLinkError(`Rahmen zu groß (${len} Byte)`);
  const out = Buffer.allocUnsafe(4 + len);
  out.writeUInt32BE(len, 0);
  out[4] = kind;
  if (key) key.copy(out, 5);
  body.copy(out, 5 + (key ? KEY_LEN : 0));
  return out;
}

function keyBytes(key) {
  const k = Buffer.isBuffer(key) ? key : Buffer.from(String(key), 'hex');
  if (k.length !== KEY_LEN) throw new CallLinkError('Schlüssel ungültig');
  return k;
}

class CallLink extends EventEmitter {
  /**
   * @param {{socketPath: string, hello: () => object, name?: string, log?: Function, connect?: () => net.Socket,
   *          now?: () => number, pingMs?: number, deadMs?: number, helloTimeoutMs?: number, backoffMs?: number}} o
   *   hello: Felder des eigenen hello beim Verbinden (token, instance, gateway, owner – siehe docs/call-link.md §3).
   */
  constructor({ socketPath, hello, name = '', log = () => {}, connect = null, now = () => Date.now(), pingMs = PING_MS, deadMs = DEAD_MS, helloTimeoutMs = HELLO_TIMEOUT_MS, backoffMs = BACKOFF_MIN_MS }) {
    super();
    this.socketPath = socketPath;
    this.helloFn = hello;
    this.name = name;
    this.tag = name ? `Call-Link „${name}“` : 'Call-Link';
    this.log = log;
    this.connectFn = connect || (() => net.connect(this.socketPath));
    this.now = now;
    this.pingMs = pingMs;
    this.deadMs = deadMs;
    this.helloTimeoutMs = helloTimeoutMs;
    this.backoffMin = backoffMs;
    this.backoff = backoffMs;
    this.socket = null;
    this.connected = false;
    /** hello der Bridge (bridge, maxActive, audio, video, group). */
    this.server = null;
    this.stopped = true;
    this.replacedUntil = 0;
    this.stats = { connects: 0, sent: { ctl: 0, sig: 0, aud: 0, vid: 0 }, recv: { ctl: 0, sig: 0, aud: 0, vid: 0 }, dropped: 0, ignored: 0, backlogMax: 0 };
  }

  start() {
    if (!this.stopped) return;
    this.stopped = false;
    this.connectLoop();
  }

  stop() {
    this.stopped = true;
    clearTimeout(this.retryTimer);
    const s = this.socket;
    if (!s) return;
    if (this.connected) {
      // Abmelden: Die Bridge weiß dann, dass es kein Abbruch war (sie hält laufende Anrufe trotzdem die Nachfrist lang).
      this.sendCtl({ t: 'bye', reason: 'shutdown' });
      s.end();
      setTimeout(() => s.destroy(), 1000).unref?.();
    } else {
      s.destroy();
    }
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
    // Blöcke sammeln statt bei jedem Datenblock alles neu aneinanderzuhängen (Ton kommt in vielen kleinen Stücken).
    const buf = new ByteQueue();
    let greeted = false;
    let failed = null;
    let ticker = null;
    const since = this.now();
    this.lastRecv = since;
    this.lastPing = since;
    const fail = (err) => {
      failed = failed || err;
      socket.destroy();
    };
    socket.on('connect', () => {
      try {
        socket.write(Buffer.concat([MAGIC, encodeFrame(Kind.CTL, null, cbor.encode({ t: 'hello', ...this.helloBody() }))]));
      } catch (err) {
        fail(err);
        return;
      }
      ticker = setInterval(() => this.tick(socket, since, fail), Math.min(1000, this.pingMs));
      ticker.unref?.();
    });
    socket.on('data', (d) => {
      this.lastRecv = this.now();
      buf.push(d);
      try {
        if (!greeted) {
          if (buf.length < MAGIC.length) return;
          const magic = buf.take(MAGIC.length);
          if (!magic.subarray(0, 4).equals(MAGIC.subarray(0, 4))) throw new CallLinkError('Kein Call-Link');
          if (magic[4] !== PROTO) throw new CallLinkError(`Bridge spricht Call-Link ${magic[4]}`);
          greeted = true;
        }
        while (buf.length >= 4) {
          const len = buf.peek(4).readUInt32BE(0);
          if (len === 0 || len > MAX_FRAME) throw new CallLinkError(`Rahmen ungültig (${len} Byte)`);
          if (buf.length < 4 + len) break;
          buf.skip(4);
          const frame = buf.take(len);
          const kind = frame[0];
          const body = frame.subarray(1);
          this.onFrame(kind, body);
          if (socket.destroyed) return;
        }
      } catch (err) {
        fail(err);
      }
    });
    socket.on('error', (err) => {
      failed = failed || err;
    });
    socket.on('close', () => {
      clearInterval(ticker);
      const was = this.connected;
      this.connected = false;
      this.server = null;
      if (this.socket === socket) this.socket = null;
      if (was) {
        this.log(`${this.tag} getrennt${failed ? `: ${failed.message}` : ''}`);
        this.emit('disconnected', failed);
      }
      this.scheduleRetry(failed);
    });
  }

  /** Lebenszeichen: ping alle pingMs; ohne hello bzw. ohne jedes Byte zu lange → tot. */
  tick(socket, since, fail) {
    if (socket !== this.socket || socket.destroyed) return;
    const now = this.now();
    if (!this.connected && now - since > this.helloTimeoutMs) {
      fail(new CallLinkError('kein hello der Bridge'));
      return;
    }
    if (now - this.lastRecv > this.deadMs) {
      fail(new CallLinkError(`seit ${Math.round((now - this.lastRecv) / 1000)} s nichts von der Bridge`));
      return;
    }
    if (this.connected && now - this.lastPing >= this.pingMs) {
      this.lastPing = now;
      this.sendCtl({ t: 'ping' });
    }
  }

  scheduleRetry(err) {
    if (this.stopped) return;
    if (err && this.backoff >= 8000) this.log(`${this.tag}: ${err.message || err} – neuer Versuch in ${Math.round(this.backoff / 1000)} s`);
    clearTimeout(this.retryTimer);
    const wait = this.replacedUntil > this.now() ? Math.max(this.backoff, this.replacedUntil - this.now()) : this.backoff;
    this.retryTimer = setTimeout(() => this.connectLoop(), wait);
    this.retryTimer.unref?.();
    this.backoff = Math.min(this.backoff * 2, BACKOFF_MAX_MS);
  }

  helloBody() {
    const h = this.helloFn?.() || {};
    const out = { proto: PROTO, minor: MINOR };
    for (const [k, v] of Object.entries(h)) if (v !== undefined && v !== null && v !== '') out[k] = v;
    return out;
  }

  onFrame(kind, body) {
    if (kind === Kind.CTL) {
      this.stats.recv.ctl++;
      const msg = cbor.decode(body);
      if (!msg || typeof msg !== 'object' || Array.isArray(msg) || msg instanceof Map || typeof msg.t !== 'string') throw new CallLinkError('CTL ohne t');
      this.onCtl(msg);
      return;
    }
    if (kind !== Kind.SIG && kind !== Kind.AUD && kind !== Kind.VID) {
      this.stats.ignored++;
      return;
    }
    if (body.length < KEY_LEN) throw new CallLinkError(`Rahmen 0x${kind.toString(16)} ohne Schlüssel`);
    if (!this.connected) {
      // Vor dem hello der Bridge gilt nur CTL.
      this.stats.ignored++;
      return;
    }
    const key = body.subarray(0, KEY_LEN).toString('hex');
    if (kind === Kind.SIG) {
      this.stats.recv.sig++;
      this.deliver('sig', key, Buffer.from(body.subarray(KEY_LEN)));
    } else {
      this.stats.recv[kind === Kind.AUD ? 'aud' : 'vid']++;
      this.deliver('media', kind, key, body.subarray(KEY_LEN));
    }
  }

  /** An die Weiche weitergeben – ein Fehler dort ist kein Fehler des Protokolls und trennt nicht. */
  deliver(event, ...args) {
    try {
      this.emit(event, ...args);
    } catch (err) {
      this.log(`${this.tag}: ${event} nicht verarbeitet: ${err.stack || err}`);
    }
  }

  onCtl(msg) {
    switch (msg.t) {
      case 'hello': {
        if (this.connected) return;
        const proto = Number(msg.proto);
        if (proto !== PROTO) throw new CallLinkError(`Bridge spricht Call-Link ${msg.proto}`);
        this.server = msg;
        this.connected = true;
        this.backoff = this.backoffMin;
        this.stats.connects++;
        this.log(`${this.tag} verbunden: ${msg.bridge || 'Bridge'}${msg.audio === false ? ' (ohne Ton)' : ''}`);
        this.deliver('connected', msg);
        return;
      }
      case 'ping':
        this.sendCtl({ t: 'pong' });
        return;
      case 'pong':
        return;
      case 'bye':
        this.log(`${this.tag}: bye (${msg.reason ?? '?'})`);
        if (msg.reason === 'replaced') this.replacedUntil = this.now() + REPLACED_WAIT_MS;
        this.emit('bye', msg.reason);
        return;
      default:
        if (this.connected) this.deliver('ctl', msg);
        else this.stats.ignored++;
    }
  }

  /** CTL an die Bridge (geht nie verloren, solange verbunden). */
  sendCtl(msg) {
    return this.write(Kind.CTL, null, cbor.encode(msg), 'ctl');
  }

  /** Signal eines Geräts (Inhalt des Frames CALL_SIGNAL) – geht nie verloren, solange verbunden. */
  sendSig(key, body) {
    return this.connected && this.write(Kind.SIG, keyBytes(key), body, 'sig');
  }

  /**
   * Ton (AUD) bzw. Bild (VID) eines Geräts; false = verworfen (nicht verbunden oder mehr als 64 KiB ungeschrieben).
   */
  sendMedia(kind, key, body) {
    if (!this.connected || !this.socket) return false;
    const backlog = this.socket.writableLength || 0;
    if (backlog > this.stats.backlogMax) this.stats.backlogMax = backlog;
    if (backlog > MEDIA_BACKLOG_MAX) {
      this.stats.dropped++;
      return false;
    }
    return this.write(kind, keyBytes(key), body, kind === Kind.AUD ? 'aud' : 'vid');
  }

  write(kind, key, body, what) {
    const s = this.socket;
    if (!s || s.destroyed || !s.writable) return false;
    s.write(encodeFrame(kind, key, Buffer.isBuffer(body) ? body : Buffer.from(body)));
    this.stats.sent[what]++;
    return true;
  }

  /** Ungeschriebenes im Socket (Diagnose). */
  get backlog() {
    return this.socket?.writableLength || 0;
  }
}

module.exports = { CallLink, CallLinkError, Kind, MAGIC, PROTO, MINOR, MAX_FRAME, KEY_LEN, MEDIA_BACKLOG_MAX, encodeFrame };
