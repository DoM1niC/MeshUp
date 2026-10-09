'use strict';

/**
 * Simulierte Anrufseite der Bridge für die Gateway-Tests: Server des Call-Links 1.0 (docs/call-link.md) wie später
 * meshup-bridge pkg/calllink – Präambel „MSHC“ 0x01, Rahmen u32 BE len | kind | body, CTL als CBOR, hello mit Prüfung von
 * token und instance, genau eine Sitzung (eine neue ersetzt die alte mit bye{replaced}), pong auf ping. Sie merkt sich alles,
 * was vom Gateway kommt (hellos, ctl, sigs, media), und schickt SIG, AUD und CTL auf Zuruf. pause() hört auf zu lesen (Stau
 * im Socket des Gateways), silent schweigt (das Gateway soll die Verbindung nach 15 s für tot halten).
 */
const net = require('node:net');
const { EventEmitter } = require('node:events');
const cbor = require('../src/mesh/cbor');

const MAGIC = Buffer.from([0x4d, 0x53, 0x48, 0x43, 0x01]);
const Kind = { CTL: 0x00, SIG: 0x40, AUD: 0x41, VID: 0x42 };

class FakeCallBridge extends EventEmitter {
  /**
   * @param {{socketPath: string, token?: string, instance?: string|null, hello?: object}} o
   *   token/instance: was das hello des Gateways nennen muss (instance null = egal); hello: Felder des eigenen hello.
   */
  constructor({ socketPath, token = '', instance = null, hello = {} }) {
    super();
    this.socketPath = socketPath;
    this.token = token;
    this.instance = instance;
    this.helloFields = { bridge: 'meshup-bridge/test', maxActive: 1, audio: true, video: false, group: false, ...hello };
    this.client = null;
    this.hellos = [];
    this.ctl = [];
    this.sigs = [];
    this.media = [];
    this.pings = 0;
    this.accepted = 0;
    /** Statt hello: bye mit diesem Grund und schließen. */
    this.refuse = null;
    /** Auf nichts mehr antworten (kein pong). */
    this.silent = false;
  }

  listen() {
    this.server = net.createServer((s) => this.accept(s));
    return new Promise((r) => this.server.listen(this.socketPath, r));
  }

  close() {
    this.client?.destroy();
    this.server?.close();
  }

  /** Verbindung zum Gateway hart trennen (Abriss). */
  drop() {
    this.client?.destroy();
    this.client = null;
  }

  accept(socket) {
    this.accepted++;
    let buf = Buffer.alloc(0);
    let greeted = false;
    socket.write(MAGIC);
    socket.on('data', (d) => {
      buf = Buffer.concat([buf, d]);
      if (!greeted) {
        if (buf.length < 5) return;
        if (!buf.subarray(0, 5).equals(MAGIC)) return socket.destroy();
        buf = buf.subarray(5);
        greeted = true;
      }
      while (buf.length >= 4) {
        const len = buf.readUInt32BE(0);
        if (buf.length < 4 + len) break;
        const kind = buf[4];
        const body = Buffer.from(buf.subarray(5, 4 + len));
        buf = buf.subarray(4 + len);
        this.onFrame(socket, kind, body);
      }
    });
    socket.on('error', () => {});
    socket.on('close', () => {
      if (this.client === socket) {
        this.client = null;
        this.emit('closed');
      }
    });
  }

  onFrame(socket, kind, body) {
    if (kind === Kind.CTL) {
      const msg = cbor.decode(body);
      if (msg.t === 'hello') return this.onHello(socket, msg);
      if (socket !== this.client) return undefined;
      if (msg.t === 'ping') {
        this.pings++;
        if (!this.silent) this.writeCtl(socket, { t: 'pong' });
        return undefined;
      }
      if (msg.t === 'pong') return undefined;
      this.ctl.push(msg);
      this.emit('ctl', msg);
      return undefined;
    }
    if (socket !== this.client) return undefined;
    const key = body.subarray(0, 32).toString('hex');
    const rest = body.subarray(32);
    if (kind === Kind.SIG) {
      this.sigs.push({ key, body: rest });
      this.emit('sig', key, rest);
    } else {
      this.media.push({ kind, key, body: rest });
      this.emit('media', kind, key, rest);
    }
    return undefined;
  }

  onHello(socket, msg) {
    this.hellos.push(msg);
    const why = this.refuse || (this.token && msg.token !== this.token ? 'unauthorized' : null) || (this.instance && msg.instance !== this.instance ? 'instance' : null);
    if (why) {
      this.writeCtl(socket, { t: 'bye', reason: why });
      socket.end();
      return;
    }
    if (this.client && this.client !== socket) {
      this.writeCtl(this.client, { t: 'bye', reason: 'replaced' });
      this.client.destroy();
    }
    this.client = socket;
    this.writeCtl(socket, { t: 'hello', proto: 1, minor: 0, ...this.helloFields });
    this.emit('hello', msg);
  }

  write(socket, kind, key, body) {
    if (!socket || socket.destroyed) return false;
    const k = key ? Buffer.from(key, 'hex') : Buffer.alloc(0);
    const head = Buffer.alloc(5);
    head.writeUInt32BE(1 + k.length + body.length, 0);
    head[4] = kind;
    return socket.write(Buffer.concat([head, k, body]));
  }

  writeCtl(socket, msg) {
    return this.write(socket, Kind.CTL, null, cbor.encode(msg));
  }

  sendCtl(msg) {
    return this.writeCtl(this.client, msg);
  }

  sendSig(key, body) {
    return this.write(this.client, Kind.SIG, key, Buffer.from(body));
  }

  sendAud(key, body) {
    return this.write(this.client, Kind.AUD, key, Buffer.from(body));
  }

  sendVid(key, body) {
    return this.write(this.client, Kind.VID, key, Buffer.from(body));
  }

  /** Beliebige Bytes (kaputte Rahmen). */
  sendRaw(bytes) {
    return this.client?.write(bytes);
  }

  /** Nicht mehr lesen: Beim Gateway staut sich, was es schickt. */
  pause() {
    this.client?.pause();
  }

  resume() {
    this.client?.resume();
  }

  /** Wartet auf ein Ereignis (hello, ctl, sig, media, closed), für das test(...args) gilt. */
  waitFor(event, test = () => true, timeoutMs = 4000) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.off(event, on);
        reject(new Error(`Call-Bridge: ${event} kam nicht`));
      }, timeoutMs);
      const on = (...args) => {
        if (!test(...args)) return;
        clearTimeout(timer);
        this.off(event, on);
        resolve(args);
      };
      this.on(event, on);
    });
  }
}

module.exports = { FakeCallBridge, MAGIC, Kind };
