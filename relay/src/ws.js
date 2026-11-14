'use strict';

/**
 * WebSocket-Zugang zum Mesh-Node (RFC 6455, ohne Abhängigkeiten) – für MeshUp im Browser
 * (https://meshup.3xd.eu/web/). Browser können kein TCP; über WebSocket ist ein Browser für den Node
 * trotzdem ein gewöhnlicher Teilnehmer: Binär-Nachrichten tragen genau den Bytestrom, der sonst über TCP
 * liefe – „MSHR“ 0x01 + Noise für die Steuerverbindung, „MSHR“ 0x02 + Token für einen Datentunnel. Wo die
 * Nachrichtengrenzen liegen, spielt keine Rolle; ein Tunnel zwischen Browser (WebSocket) und Handy (TCP)
 * reicht die Bytes 1:1 durch, auch hier sieht der Node nur Chiffretext.
 *
 * Davor terminiert Caddy TLS (wss://mesh-node1.3xd.eu/ws → 127.0.0.1:47483, siehe deploy/meshup-fcm.caddy);
 * der Listener selbst hört nur auf localhost. Geprüft wird die Herkunft (Origin, Standard
 * https://meshup.3xd.eu und localhost für Tests), damit fremde Webseiten den Node nicht über die Browser
 * ihrer Besucher nutzen – gegen eigene Programme hilft das nicht, die können ohnehin TCP. Keine
 * Erweiterungen (permessage-deflate), keine Text-Nachrichten. Lebenszeichen: Ping nach 30 s Stille, nach
 * 75 s ohne jedes Lebenszeichen wird getrennt (Browser antworten von selbst mit Pong).
 *
 * WsSocket ist ein Duplex-Stream wie net.Socket (data/end/close, write, pipe, setTimeout, remoteAddress);
 * mit client: true spricht er die Gegenrichtung (maskiert) – für Tests und Werkzeuge.
 */
const crypto = require('node:crypto');
const http = require('node:http');
const net = require('node:net');
const { Duplex } = require('node:stream');
const { EventEmitter } = require('node:events');

const GUID = '258EAFA5-E914-47DA-95CA-C5AB0DC85B11';
const OP = Object.freeze({ CONT: 0x0, TEXT: 0x1, BINARY: 0x2, CLOSE: 0x8, PING: 0x9, PONG: 0xa });
const EMPTY = Buffer.alloc(0);
/** Größter Rahmen; der Browser schickt je Noise-Stück einen (≤ 64 KiB). Größere werden gestreamt, nicht gepuffert. */
const MAX_FRAME = 4 * 1024 * 1024;
const PING_MS = 30000;
const DEAD_MS = 75000;
/** So viel darf für Steuerrahmen (Pong) höchstens ungelesen auf der Leitung liegen. */
const MAX_BACKLOG = 1024 * 1024;
/** Nach dem eigenen Close so lange auf das der Gegenseite warten. */
const CLOSE_LINGER_MS = 2000;
const DEFAULT_ORIGINS = Object.freeze(['https://meshup.3xd.eu', 'http://localhost', 'http://127.0.0.1', 'http://[::1]']);
const DEFAULT_PATHS = Object.freeze(['/ws', '/']);

/** Sec-WebSocket-Accept zu einem Sec-WebSocket-Key. */
function acceptKey(key) {
  return crypto.createHash('sha1').update(`${key}${GUID}`).digest('base64');
}

/**
 * Darf eine Seite dieser Herkunft verbinden? Einträge wie „https://meshup.3xd.eu“ – ohne Port passt jeder
 * Port; „*“ erlaubt alles, auch Programme ohne Origin-Kopf.
 */
function originAllowed(origin, allowed) {
  if (allowed.includes('*')) return true;
  if (typeof origin !== 'string' || !origin || origin === 'null') return false;
  let o;
  try {
    o = new URL(origin);
  } catch {
    return false;
  }
  return allowed.some((entry) => {
    try {
      const a = new URL(entry);
      return a.protocol === o.protocol && a.hostname === o.hostname && (!a.port || a.port === o.port);
    } catch {
      return false;
    }
  });
}

function isLoopback(address) {
  return address === '127.0.0.1' || address === '::1' || address === '::ffff:127.0.0.1';
}

/** Adresse ohne IPv4-in-IPv6-Vorsatz (::ffff:10.0.0.1 → 10.0.0.1). */
function plainAddress(address) {
  return address.startsWith('::ffff:') && net.isIPv4(address.slice(7)) ? address.slice(7) : address;
}

/**
 * Darf [peer] die Absenderadresse vorgeben (X-Real-IP bzw. X-Forwarded-For)? localhost immer (Caddy auf demselben Rechner),
 * sonst nur die Adressen aus [trusted] (--trusted-proxies: Caddy auf einem anderen Rechner, etwa dem Router).
 */
function isTrustedProxy(peer, trusted = []) {
  const p = plainAddress(String(peer || ''));
  return isLoopback(p) || trusted.some((t) => plainAddress(String(t)) === p);
}

/** Absenderadresse: hinter Caddy (localhost bzw. [trusted]) aus X-Real-IP bzw. X-Forwarded-For. */
function clientAddress(req, trusted = []) {
  const peer = req.socket.remoteAddress || '';
  if (isTrustedProxy(peer, trusted)) {
    const real = req.headers['x-real-ip'];
    if (typeof real === 'string' && net.isIP(real.trim())) return real.trim();
    const forwarded = req.headers['x-forwarded-for'];
    const last = typeof forwarded === 'string' ? forwarded.split(',').pop().trim() : '';
    if (net.isIP(last)) return last;
  }
  return peer;
}

function frameHeader(opcode, length, masked) {
  let header;
  if (length < 126) {
    header = Buffer.alloc(2);
    header[1] = length;
  } else if (length < 65536) {
    header = Buffer.alloc(4);
    header[1] = 126;
    header.writeUInt16BE(length, 2);
  } else {
    header = Buffer.alloc(10);
    header[1] = 127;
    header.writeBigUInt64BE(BigInt(length), 2);
  }
  header[0] = 0x80 | opcode;
  if (masked) header[1] |= 0x80;
  return header;
}

/** bytes mit mask XOR-en, ab Position offset im Rahmen (in place). */
function unmask(bytes, mask, offset) {
  for (let i = 0; i < bytes.length; i++) bytes[i] ^= mask[(offset + i) & 3];
  return bytes;
}

class ProtocolError extends Error {
  constructor(code, message) {
    super(message);
    this.closeCode = code;
  }
}

/** Eine WebSocket-Verbindung als Bytestrom (Duplex), wie ein net.Socket. */
class WsSocket extends Duplex {
  /**
   * @param {import('node:net').Socket} raw die TCP-Verbindung nach dem Handshake
   * @param {{client?: boolean, head?: Buffer, maxFrame?: number, pingMs?: number, deadMs?: number, address?: string|null}} [options]
   *   client: wir sind die Client-Seite (maskieren selbst); head: schon gelesene Bytes nach dem Handshake;
   *   address: Absender laut Proxy (sonst die der TCP-Verbindung).
   */
  constructor(raw, { client = false, head = EMPTY, maxFrame = MAX_FRAME, pingMs = PING_MS, deadMs = DEAD_MS, address = null } = {}) {
    super({ allowHalfOpen: false });
    this.raw = raw;
    this.client = client;
    this.maxFrame = maxFrame;
    this.forwarded = address;
    this.pendingBytes = EMPTY;
    /** Laufender Rahmen: {opcode, fin, length, mask, received, control: Buffer[]} oder null (Kopf fehlt noch). */
    this.frame = null;
    /** Eine geteilte Binär-Nachricht ist offen (Fortsetzungsrahmen erlaubt). */
    this.fragmented = false;
    this.closeSent = false;
    this.closeReceived = false;
    this.closeCode = null;
    this.lastReceived = Date.now();
    this.lastActivity = Date.now();
    this.idleMs = 0;
    this.idleTimer = null;
    this.lingerTimer = null;
    raw.setNoDelay?.(true);
    raw.on('data', (d) => this.onRaw(d));
    raw.on('end', () => this.onRawGone());
    raw.on('close', () => this.onRawGone());
    raw.on('error', (e) => this.destroy(e));
    this.heartbeat = setInterval(() => this.beat(pingMs, deadMs), Math.max(250, Math.min(pingMs, deadMs) / 3));
    this.heartbeat.unref?.();
    if (head?.length) this.onRaw(head);
  }

  get remoteAddress() {
    return this.forwarded || this.raw.remoteAddress;
  }

  get remotePort() {
    return this.raw.remotePort;
  }

  setNoDelay(on = true) {
    this.raw.setNoDelay?.(on);
    return this;
  }

  /**
   * Wie net.Socket#setTimeout: 'timeout' nach ms ohne Daten in einer der beiden Richtungen. Anders als dort
   * zählen die eigenen Pings nicht – sonst liefe ein verlassener Tunnel nie ab.
   */
  setTimeout(ms, callback) {
    if (callback) this.once('timeout', callback);
    clearTimeout(this.idleTimer);
    this.idleTimer = null;
    this.idleMs = Math.max(0, Number(ms) || 0);
    if (this.idleMs > 0) this.scheduleIdle(this.idleMs);
    return this;
  }

  scheduleIdle(delay) {
    this.idleTimer = setTimeout(() => {
      this.idleTimer = null;
      if (!this.idleMs || this.destroyed) return;
      const idle = Date.now() - this.lastActivity;
      if (idle >= this.idleMs) this.emit('timeout');
      else this.scheduleIdle(this.idleMs - idle);
    }, delay);
    this.idleTimer.unref?.();
  }

  beat(pingMs, deadMs) {
    if (this.destroyed || this.closeSent) return;
    const silent = Date.now() - this.lastReceived;
    if (silent >= deadMs) this.destroy(Object.assign(new Error('WebSocket antwortet nicht mehr'), { code: 'WS_SILENT' }));
    else if (silent >= pingMs) this.sendControl(OP.PING, EMPTY);
  }

  // ---------------------------------------------------------------- lesen

  onRaw(chunk) {
    this.lastReceived = Date.now();
    this.pendingBytes = this.pendingBytes.length ? Buffer.concat([this.pendingBytes, chunk]) : chunk;
    try {
      while (this.pendingBytes.length && !this.destroyed) {
        if (!this.frame && !this.readHeader()) return;
        this.readPayload();
      }
    } catch (e) {
      this.fail(e instanceof ProtocolError ? e.closeCode : 1002, e.message);
    }
  }

  /** Rahmenkopf lesen; false, wenn er noch nicht vollständig da ist. */
  readHeader() {
    const b = this.pendingBytes;
    if (b.length < 2) return false;
    const fin = (b[0] & 0x80) !== 0;
    if (b[0] & 0x70) throw new ProtocolError(1002, 'Reservierte Bits gesetzt');
    const opcode = b[0] & 0x0f;
    const masked = (b[1] & 0x80) !== 0;
    let length = b[1] & 0x7f;
    let offset = 2;
    if (length === 126) {
      if (b.length < 4) return false;
      length = b.readUInt16BE(2);
      offset = 4;
    } else if (length === 127) {
      if (b.length < 10) return false;
      const big = b.readBigUInt64BE(2);
      if (big > BigInt(this.maxFrame)) throw new ProtocolError(1009, 'Rahmen zu groß');
      length = Number(big);
      offset = 10;
    }
    if (masked !== !this.client) throw new ProtocolError(1002, this.client ? 'Maskierter Rahmen vom Server' : 'Unmaskierter Rahmen vom Client');
    if (b.length < offset + (masked ? 4 : 0)) return false;
    const mask = masked ? Buffer.from(b.subarray(offset, offset + 4)) : null;
    offset += masked ? 4 : 0;
    const control = opcode >= 0x8;
    if (control) {
      if (!fin || length > 125) throw new ProtocolError(1002, 'Ungültiger Steuerrahmen');
      if (![OP.CLOSE, OP.PING, OP.PONG].includes(opcode)) throw new ProtocolError(1002, 'Unbekannter Steuerrahmen');
    } else if (opcode === OP.TEXT) {
      throw new ProtocolError(1003, 'Nur Binär-Nachrichten');
    } else if (opcode === OP.BINARY) {
      if (this.fragmented) throw new ProtocolError(1002, 'Neue Nachricht mitten in einer geteilten');
      this.fragmented = !fin;
    } else if (opcode === OP.CONT) {
      if (!this.fragmented) throw new ProtocolError(1002, 'Fortsetzung ohne Anfang');
      this.fragmented = !fin;
    } else {
      throw new ProtocolError(1002, 'Unbekannter Rahmen');
    }
    if (length > this.maxFrame) throw new ProtocolError(1009, 'Rahmen zu groß');
    this.frame = { opcode, length, mask, received: 0, control: control ? [] : null };
    this.pendingBytes = b.subarray(offset);
    if (length === 0) this.endFrame();
    return true;
  }

  readPayload() {
    const f = this.frame;
    if (!f) return;
    const n = Math.min(f.length - f.received, this.pendingBytes.length);
    if (n <= 0) return;
    // Kopie: Den Puffer der TCP-Verbindung nicht verändern (er kann noch anderswo hängen).
    const part = Buffer.from(this.pendingBytes.subarray(0, n));
    this.pendingBytes = this.pendingBytes.subarray(n);
    if (f.mask) unmask(part, f.mask, f.received);
    f.received += n;
    if (f.control) {
      f.control.push(part);
    } else {
      this.lastActivity = Date.now();
      // Gegendruck: Liest niemand, hält die TCP-Verbindung an (_read setzt fort).
      if (!this.push(part)) this.raw.pause();
    }
    if (f.received >= f.length) this.endFrame();
  }

  endFrame() {
    const f = this.frame;
    this.frame = null;
    if (!f.control) return;
    const payload = Buffer.concat(f.control);
    if (f.opcode === OP.PING) this.sendControl(OP.PONG, payload);
    else if (f.opcode === OP.CLOSE) this.onClose(payload);
  }

  onClose(payload) {
    this.closeReceived = true;
    this.closeCode = payload.length >= 2 ? payload.readUInt16BE(0) : 1005;
    if (!this.closeSent) this.sendClose(payload.length >= 2 ? this.closeCode : 1000);
    this.push(null);
    this.raw.end();
  }

  /** TCP-Verbindung weg (mit oder ohne Close): Strom beenden. */
  onRawGone() {
    if (this.destroyed) return;
    this.push(null);
    this.destroy();
  }

  fail(code, reason) {
    if (this.destroyed) return;
    this.sendClose(code, reason);
    this.destroy(Object.assign(new Error(reason), { code: 'WS_PROTOCOL', closeCode: code }));
  }

  _read() {
    if (this.raw.isPaused?.()) this.raw.resume();
  }

  // ---------------------------------------------------------------- schreiben

  /** Rahmen auf die Leitung; als Client mit eigener Maske (Kopie der Bytes). */
  writeFrame(opcode, payload, callback) {
    const header = frameHeader(opcode, payload.length, this.client);
    if (!this.client) {
      if (payload.length === 0) return this.raw.write(header, callback);
      this.raw.cork();
      this.raw.write(header);
      const ok = this.raw.write(payload, callback);
      this.raw.uncork();
      return ok;
    }
    const mask = crypto.randomBytes(4);
    return this.raw.write(Buffer.concat([header, mask, unmask(Buffer.from(payload), mask, 0)]), callback);
  }

  sendControl(opcode, payload) {
    if (this.raw.destroyed || !this.raw.writable || this.closeSent) return;
    // Liest die Gegenseite nicht (Ping-Flut ohne Lesen), staut sich nichts bei uns auf.
    if (this.raw.writableLength > MAX_BACKLOG) {
      this.destroy(Object.assign(new Error('WebSocket liest nicht'), { code: 'WS_BACKLOG' }));
      return;
    }
    this.writeFrame(opcode, payload.subarray(0, 125));
  }

  sendClose(code, reason = '') {
    if (this.closeSent || this.raw.destroyed || !this.raw.writable) return;
    this.closeSent = true;
    const text = Buffer.from(String(reason).slice(0, 100), 'utf8').subarray(0, 123);
    const payload = Buffer.alloc(2 + text.length);
    payload.writeUInt16BE(code, 0);
    text.copy(payload, 2);
    this.writeFrame(OP.CLOSE, payload);
  }

  _write(chunk, _encoding, callback) {
    if (this.closeSent || this.raw.destroyed) {
      callback(Object.assign(new Error('WebSocket geschlossen'), { code: 'ERR_STREAM_DESTROYED' }));
      return;
    }
    this.lastActivity = Date.now();
    this.writeFrame(OP.BINARY, chunk, callback);
  }

  _final(callback) {
    this.sendClose(1000);
    this.raw.end();
    callback();
  }

  _destroy(error, callback) {
    clearInterval(this.heartbeat);
    clearTimeout(this.idleTimer);
    if (!this.raw.destroyed) {
      this.sendClose(error ? (error.closeCode || 1011) : 1000, error?.closeCode ? error.message : '');
      this.raw.end();
      // Bekommt die Gegenseite das Close nicht mehr mit, nach kurzer Zeit hart trennen.
      this.lingerTimer = setTimeout(() => this.raw.destroy(), CLOSE_LINGER_MS);
      this.lingerTimer.unref?.();
      this.raw.once('close', () => clearTimeout(this.lingerTimer));
    }
    callback(error);
  }
}

/**
 * HTTP-Listener, der WebSocket-Verbindungen annimmt und als WsSocket an onSocket gibt. Andere Anfragen
 * bekommen 426 bzw. 404.
 */
class WsServer extends EventEmitter {
  /**
   * @param {{onSocket: (ws: WsSocket) => void, origins?: string[], paths?: string[], maxConnections?: number,
   *          perAddress?: number, socketOptions?: object}} options
   *   perAddress: höchstens so viele gleichzeitige Verbindungen je Adresse (IPv6: je Adresse, nicht /64 – Browser
   *   haben selten viele); socketOptions gehen an WsSocket (Tests: kürzere Lebenszeichen); trustedProxies: Adressen, deren
   *   X-Real-IP gilt (außer localhost, siehe isTrustedProxy).
   */
  constructor({ onSocket, origins = DEFAULT_ORIGINS, paths = DEFAULT_PATHS, maxConnections = 20000, perAddress = 64, socketOptions = {}, trustedProxies = [] }) {
    super();
    this.onSocket = onSocket;
    this.origins = [...origins];
    this.paths = [...paths];
    this.maxConnections = maxConnections;
    this.perAddress = perAddress;
    this.socketOptions = socketOptions;
    this.trustedProxies = [...trustedProxies];
    this.sockets = new Set();
    this.byAddress = new Map();
    this.server = http.createServer((req, res) => {
      res.writeHead(426, { 'content-type': 'text/plain; charset=utf-8', upgrade: 'websocket', connection: 'Upgrade' });
      res.end('MeshUp Mesh-Node: nur WebSocket\n');
    });
    this.server.on('upgrade', (req, socket, head) => this.upgrade(req, socket, head));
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

  get connections() {
    return this.sockets.size;
  }

  upgrade(req, socket, head) {
    socket.on('error', () => {});
    const refuse = (status, text, headers = {}) => {
      const extra = Object.entries(headers).map(([k, v]) => `${k}: ${v}\r\n`).join('');
      socket.end(`HTTP/1.1 ${status} ${text}\r\nConnection: close\r\nContent-Length: 0\r\n${extra}\r\n`);
      this.emit('refused', { status, origin: req.headers.origin || null });
    };
    let pathname = '';
    try {
      pathname = new URL(req.url, 'http://node').pathname;
    } catch {
      // bleibt leer
    }
    if (!this.paths.includes(pathname)) return refuse(404, 'Not Found');
    if (req.method !== 'GET') return refuse(405, 'Method Not Allowed');
    if (String(req.headers.upgrade || '').toLowerCase() !== 'websocket') return refuse(400, 'Bad Request');
    if (!/\bupgrade\b/i.test(String(req.headers.connection || ''))) return refuse(400, 'Bad Request');
    if (req.headers['sec-websocket-version'] !== '13') return refuse(426, 'Upgrade Required', { 'Sec-WebSocket-Version': '13' });
    const key = String(req.headers['sec-websocket-key'] || '');
    if (Buffer.from(key, 'base64').length !== 16) return refuse(400, 'Bad Request');
    if (!originAllowed(req.headers.origin, this.origins)) return refuse(403, 'Forbidden');
    const address = clientAddress(req, this.trustedProxies);
    const fromAddress = this.byAddress.get(address) || 0;
    if (this.sockets.size >= this.maxConnections || fromAddress >= this.perAddress) return refuse(503, 'Service Unavailable');
    socket.write(`HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ${acceptKey(key)}\r\n\r\n`);
    const ws = new WsSocket(socket, { ...this.socketOptions, head, address });
    this.sockets.add(ws);
    this.byAddress.set(address, fromAddress + 1);
    ws.once('close', () => {
      this.sockets.delete(ws);
      const left = (this.byAddress.get(address) || 1) - 1;
      if (left > 0) this.byAddress.set(address, left);
      else this.byAddress.delete(address);
    });
    ws.on('error', () => {});
    this.onSocket(ws);
    return undefined;
  }

  close() {
    this.server.close();
    for (const ws of this.sockets) ws.destroy();
  }
}

/**
 * Als Client verbinden (Tests, Werkzeuge): ws://host:port/pfad, optional mit Origin. Liefert den WsSocket
 * nach erfolgreichem Handshake; sonst einen Fehler mit status (z. B. 403).
 */
function connectWs(url, { origin = null, headers = {}, socketOptions = {} } = {}) {
  const u = new URL(url);
  if (u.protocol !== 'ws:') throw new Error('Nur ws:// (TLS übernimmt Caddy)');
  return new Promise((resolve, reject) => {
    const socket = net.connect({ host: u.hostname.replace(/^\[|\]$/g, ''), port: Number(u.port || 80) });
    const key = crypto.randomBytes(16).toString('base64');
    let buffered = EMPTY;
    const fail = (e) => {
      socket.destroy();
      reject(e);
    };
    socket.once('error', fail);
    socket.once('connect', () => {
      const lines = [
        `GET ${u.pathname || '/'}${u.search} HTTP/1.1`,
        `Host: ${u.host}`,
        'Upgrade: websocket',
        'Connection: Upgrade',
        `Sec-WebSocket-Key: ${key}`,
        'Sec-WebSocket-Version: 13',
        ...(origin ? [`Origin: ${origin}`] : []),
        ...Object.entries(headers).map(([k, v]) => `${k}: ${v}`),
      ];
      socket.write(`${lines.join('\r\n')}\r\n\r\n`);
    });
    const onData = (d) => {
      buffered = Buffer.concat([buffered, d]);
      const end = buffered.indexOf('\r\n\r\n');
      if (end < 0) return;
      socket.off('data', onData);
      socket.off('error', fail);
      const head = buffered.subarray(0, end).toString('latin1').split('\r\n');
      const status = Number(/^HTTP\/1\.1 (\d{3})/.exec(head[0])?.[1] || 0);
      const accept = head.find((l) => /^sec-websocket-accept:/i.test(l))?.split(':')[1]?.trim();
      if (status !== 101) return fail(Object.assign(new Error(`WebSocket abgelehnt: ${head[0]}`), { status }));
      if (accept !== acceptKey(key)) return fail(new Error('Falscher Sec-WebSocket-Accept'));
      return resolve(new WsSocket(socket, { ...socketOptions, client: true, head: buffered.subarray(end + 4) }));
    };
    socket.on('data', onData);
  });
}

module.exports = { WsSocket, WsServer, connectWs, acceptKey, originAllowed, clientAddress, isTrustedProxy, frameHeader, OP, DEFAULT_ORIGINS, MAX_FRAME };
