'use strict';

/**
 * Verbindung zum Handy. Der Computer lauscht, das Handy verbindet sich (es kennt Adresse und
 * Schlüssel aus dem QR-Code oder findet uns per mDNS). Ablauf wie in DesktopLink.kt:
 *
 *   „MSHD“ 0x01 · Noise_XX (Prolog „MeshUp-desktop/1“), jede Noise-Nachricht als u16-Länge + Bytes.
 *   Nachricht 2 trägt {name, app, version}, Nachricht 3 vom Handy {name, secret|null, version, calls?}.
 *   Danach JSON in Stücken: u16-Länge | Chiffretext, Klartext = Flag (Bit 0 = letztes) | ≤ 60000 Byte.
 *
 * Ein neues Handy wird nur mit dem aktuellen Kopplungsgeheimnis angenommen, danach reicht sein Schlüssel.
 */
const crypto = require('node:crypto');
const net = require('node:net');
const os = require('node:os');
const { EventEmitter } = require('node:events');
const { HandshakeState, EMPTY, sha256 } = require('./noise');

const MAGIC = Buffer.from([0x4d, 0x53, 0x48, 0x44, 0x01]); // „MSHD“ 1
const PROLOGUE = Buffer.from('MeshUp-desktop/1');
const CHUNK = 60000;
const MAX_MESSAGE = 16 * 1024 * 1024;
const DEFAULT_PORT = 47475;
const HANDSHAKE_TIMEOUT_MS = 10000;
const IDLE_TIMEOUT_MS = 90000;
const PING_INTERVAL_MS = 30000;
const REQUEST_TIMEOUT_MS = 20000;
const SECRET_LIFETIME_MS = 10 * 60 * 1000;

/** Liest genau n Byte aus einem Socket (wartet, bis genug da ist). */
class Reader {
  constructor(socket) {
    this.chunks = [];
    this.length = 0;
    this.waiter = null;
    this.error = null;
    this.ended = false;
    socket.on('data', (d) => {
      this.chunks.push(d);
      this.length += d.length;
      this.wake();
    });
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
}

function frame(bytes) {
  const out = Buffer.alloc(2 + bytes.length);
  out.writeUInt16BE(bytes.length, 0);
  bytes.copy(out, 2);
  return out;
}

/**
 * Fehler einer Anfrage mit festem Code (NOT_CONNECTED, TOO_LARGE, NO_RESPONSE, PHONE_ERROR,
 * DISCONNECTED). main.js zeigt dafür einen Text in der Sprache des Systems an.
 */
function linkError(code, message) {
  return Object.assign(new Error(message), { code });
}

/** Kennung im mDNS-Eintrag: SHA-256 des öffentlichen Schlüssels, erste 16 Hex-Zeichen. */
function discoveryId(publicKey) {
  return sha256(publicKey).toString('hex').slice(0, 16);
}

/** Eigene IPv4-Adressen im lokalen Netz (für den QR-Code). */
function localAddresses(port) {
  const out = [];
  for (const list of Object.values(os.networkInterfaces())) {
    for (const a of list || []) {
      if (a.family === 'IPv4' && !a.internal) out.push(`${a.address}:${port}`);
    }
  }
  return out;
}

/** Eine verschlüsselte Sitzung mit dem Handy: Anfragen mit Antwort und Ereignisse. */
class Session extends EventEmitter {
  constructor(socket, reader, ciphers, phoneKey, phoneName) {
    super();
    this.socket = socket;
    this.reader = reader;
    this.send_ = ciphers.send;
    this.recv = ciphers.recv;
    this.phoneKey = phoneKey;
    this.phoneName = phoneName;
    /** Anrufe über den Computer: ab 1, wenn das Handy es im Hello meldet (ältere App: 0). */
    this.calls = 0;
    this.address = `${socket.remoteAddress}:${socket.remotePort}`;
    this.pending = new Map();
    this.nextId = 1;
    this.closed = false;
    this.pinger = setInterval(() => this.trySend({ t: 'ping' }), PING_INTERVAL_MS);
    socket.setTimeout(IDLE_TIMEOUT_MS);
    socket.on('timeout', () => socket.destroy(new Error('Zeitüberschreitung')));
    socket.on('close', () => this.close());
    this.loop().catch((e) => this.close(e));
  }

  send(message) {
    if (this.closed) throw linkError('NOT_CONNECTED', 'Nicht verbunden');
    const bytes = Buffer.from(JSON.stringify(message), 'utf8');
    if (bytes.length > MAX_MESSAGE) throw linkError('TOO_LARGE', 'Nachricht zu groß');
    let offset = 0;
    do {
      const n = Math.min(CHUNK, bytes.length - offset);
      const last = offset + n >= bytes.length;
      const plain = Buffer.alloc(1 + n);
      plain[0] = last ? 1 : 0;
      bytes.copy(plain, 1, offset, offset + n);
      this.socket.write(frame(this.send_.encryptWithAd(EMPTY, plain)));
      offset += n;
    } while (offset < bytes.length);
  }

  trySend(message) {
    try {
      this.send(message);
    } catch {
      // Verbindung schon zu — close() räumt auf.
    }
  }

  /** Anfrage an das Handy, z. B. request('chats'). Liefert die Antwort ohne id/ok. */
  request(t, params = {}, timeoutMs = REQUEST_TIMEOUT_MS) {
    const id = this.nextId++;
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(id);
        reject(linkError('NO_RESPONSE', 'Das Handy antwortet nicht'));
      }, timeoutMs);
      this.pending.set(id, { resolve, reject, timer });
      try {
        this.send({ ...params, id, t });
      } catch (e) {
        clearTimeout(timer);
        this.pending.delete(id);
        reject(e);
      }
    });
  }

  async loop() {
    while (!this.closed) {
      const parts = [];
      let size = 0;
      for (;;) {
        const plain = this.recv.decryptWithAd(EMPTY, await this.reader.readFrame());
        if (plain.length === 0) throw new Error('Leeres Stück');
        size += plain.length - 1;
        if (size > MAX_MESSAGE) throw new Error('Nachricht zu groß');
        parts.push(plain.subarray(1));
        if (plain[0] & 1) break;
      }
      this.dispatch(JSON.parse(Buffer.concat(parts).toString('utf8')));
    }
  }

  dispatch(m) {
    if (!m || typeof m !== 'object') return;
    if (m.t === 'ping') return this.trySend({ t: 'pong' });
    if (m.t === 'pong') return undefined;
    if (m.t === 'event') return this.emit('event', m);
    if (typeof m.id === 'number' && this.pending.has(m.id)) {
      const p = this.pending.get(m.id);
      this.pending.delete(m.id);
      clearTimeout(p.timer);
      const { id, ok, error, ...result } = m;
      if (ok) p.resolve(result);
      else p.reject(error ? new Error(error) : linkError('PHONE_ERROR', 'Fehler auf dem Handy'));
    }
    return undefined;
  }

  close(error) {
    if (this.closed) return;
    this.closed = true;
    clearInterval(this.pinger);
    for (const p of this.pending.values()) {
      clearTimeout(p.timer);
      p.reject(linkError('DISCONNECTED', 'Verbindung zum Handy getrennt'));
    }
    this.pending.clear();
    this.socket.destroy();
    this.emit('close', error);
  }
}

/**
 * Lauscht auf Verbindungen vom Handy. Ereignisse: 'session' (neue Sitzung), 'paired'
 * (neues Handy gekoppelt), 'pairing' (neuer QR-Code), 'closed' (Sitzung beendet).
 */
class DesktopServer extends EventEmitter {
  /**
   * @param {{identity: import('./noise').KeyPair, store: import('./store').Store, name: string,
   *          port?: number, extraAddresses?: string[]}} options
   */
  constructor({ identity, store, name, port = DEFAULT_PORT, extraAddresses = [] }) {
    super();
    this.identity = identity;
    this.store = store;
    this.name = name;
    this.preferredPort = port;
    this.extraAddresses = extraAddresses;
    this.server = null;
    this.port = 0;
    this.session = null;
    this.secret = null;
    this.secretExpires = 0;
    this.rotateTimer = null;
  }

  get discoveryId() {
    return discoveryId(this.identity.publicKey);
  }

  async start() {
    this.server = net.createServer((socket) => {
      this.accept(socket).catch((e) => {
        socket.destroy();
        this.emit('rejected', e);
      });
    });
    try {
      await this.listen(this.preferredPort);
    } catch (e) {
      if (e.code !== 'EADDRINUSE') throw e;
      await this.listen(0); // Port belegt: irgendeinen freien nehmen, steht ja im QR-Code und im mDNS-Eintrag.
    }
    this.port = this.server.address().port;
    this.rotateSecret();
  }

  listen(port) {
    return new Promise((resolve, reject) => {
      const onError = (e) => reject(e);
      this.server.once('error', onError);
      this.server.listen(port, () => {
        this.server.off('error', onError);
        resolve();
      });
    });
  }

  stop() {
    clearTimeout(this.rotateTimer);
    this.session?.close();
    this.server?.close();
  }

  /** Neues Kopplungsgeheimnis — gilt zehn Minuten oder bis zur nächsten Kopplung. */
  rotateSecret() {
    this.secret = crypto.randomBytes(16);
    this.secretExpires = Date.now() + SECRET_LIFETIME_MS;
    clearTimeout(this.rotateTimer);
    this.rotateTimer = setTimeout(() => this.rotateSecret(), SECRET_LIFETIME_MS);
    this.rotateTimer.unref?.();
    this.emit('pairing', this.pairing());
  }

  addresses() {
    return [...new Set([...this.extraAddresses, ...localAddresses(this.port)])].slice(0, 8);
  }

  /** Inhalt des QR-Codes: meshup://link?k=…&s=…&a=…&n=…&v=1 */
  pairing() {
    // encodeURIComponent statt URLSearchParams: kein „+“ für Leerzeichen, das liest jeder Parser gleich.
    const params = {
      k: this.identity.publicKey.toString('base64url'),
      s: this.secret.toString('base64url'),
      a: this.addresses().join(','),
      n: this.name,
      v: '1',
    };
    const query = Object.entries(params).map(([k, v]) => `${k}=${encodeURIComponent(v)}`).join('&');
    return { uri: `meshup://link?${query}`, expires: this.secretExpires, addresses: this.addresses() };
  }

  async accept(socket) {
    socket.setNoDelay(true);
    socket.setTimeout(HANDSHAKE_TIMEOUT_MS);
    socket.once('timeout', () => socket.destroy(new Error('Handshake dauert zu lange')));
    const reader = new Reader(socket);
    const magic = await reader.read(MAGIC.length);
    if (!magic.equals(MAGIC)) throw new Error('Kein MeshUp-Handy');
    const hs = new HandshakeState({ initiator: false, prologue: PROLOGUE, s: this.identity });
    hs.readMessage(await reader.readFrame());
    const info = { name: this.name, app: 'MeshUp Desktop', version: 1 };
    socket.write(frame(hs.writeMessage(Buffer.from(JSON.stringify(info)))));
    const hello = JSON.parse(hs.readMessage(await reader.readFrame()).toString('utf8') || '{}');
    const phoneKey = hs.remoteStaticKey.toString('hex');
    // Ohne Namen zeigt die Oberfläche „dein Handy“ bzw. „your phone“.
    const phoneName = String(hello.name || '').slice(0, 64);

    let paired = false;
    if (typeof hello.secret === 'string') {
      const given = Buffer.from(hello.secret, 'base64url');
      const valid = given.length === this.secret.length && crypto.timingSafeEqual(given, this.secret) && Date.now() < this.secretExpires;
      if (!valid) throw new Error('Kopplungsgeheimnis ungültig oder abgelaufen');
      paired = true;
    } else if (this.store.phone?.key !== phoneKey) {
      throw new Error('Unbekanntes Handy');
    }

    socket.removeAllListeners('timeout');
    const session = new Session(socket, reader, hs.split(), phoneKey, phoneName);
    session.calls = Math.max(0, Math.floor(Number(hello.calls) || 0));
    if (paired) {
      this.store.setPhone({ key: phoneKey, name: phoneName, pairedAt: Date.now(), lastSeen: Date.now() });
      this.rotateSecret(); // Ein QR-Code koppelt genau ein Handy.
      this.emit('paired', session);
    } else {
      this.store.touchPhone(phoneName);
    }
    const previous = this.session;
    this.session = session;
    previous?.close();
    session.on('close', () => {
      if (this.session === session) this.session = null;
      this.emit('closed', session);
    });
    this.emit('session', session);
  }

  /** Handy abmelden: Verbindung trennen und vergessen. */
  unlink() {
    this.store.clearPhone();
    this.session?.close();
    this.rotateSecret();
  }
}

module.exports = { DesktopServer, Session, Reader, frame, discoveryId, MAGIC, PROLOGUE, DEFAULT_PORT };
