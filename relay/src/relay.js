'use strict';

/**
 * MeshUp Mesh-Node: verbindet Geräte über Netzgrenzen hinweg, ohne etwas zu speichern.
 *
 * Steuerverbindung (Gerät → Node, TCP):
 *   „MSHR“ 0x01 · Noise_XX_25519_ChaChaPoly_SHA256 (Prolog „MeshUp-relay/1“), Nachrichten als
 *   u16-Länge + Bytes. Nachricht 2 trägt {name, version}, Nachricht 3 {version}. Der statische
 *   Schlüssel des Geräts ist sein MeshUp-Schlüssel – der Node kennt so, wer verbunden ist.
 *   Danach JSON in verschlüsselten Stücken (u16-Länge | Chiffretext, Klartext Flag | ≤ 60000 Byte).
 *
 *   Gerät → Node: {t:"watch", keys:[hex…]}   wessen Erreichbarkeit es wissen will (Kontakte)
 *                 {t:"connect", key, ref}     Tunnel zu einem Gerät anfragen
 *                 {t:"ping"} / {t:"pong"}
 *   Node → Gerät: {t:"online", keys:[…]}      beobachtete Geräte, die gerade verbunden sind
 *                 {t:"presence", key, online} Änderung (nur wenn beide einander beobachten)
 *                 {t:"ready", ref, token}     Tunnel angenommen: Datenverbindung öffnen (Initiator)
 *                 {t:"incoming", from, token} jemand will einen Tunnel (Antwortender)
 *                 {t:"unavailable", ref}      Gerät nicht verbunden
 *
 * Datenverbindung: „MSHR“ 0x02 + 16 Byte Token. Kommen beide Seiten mit demselben Token, leitet der
 * Node die Bytes 1:1 weiter. Darin läuft die normale Ende-zu-Ende-Verbindung der App (Noise) –
 * der Node sieht nur Chiffretext und speichert nichts.
 */
const crypto = require('node:crypto');
const net = require('node:net');
const { EventEmitter } = require('node:events');
const { HandshakeState, EMPTY } = require('./noise');

const MAGIC_CONTROL = Buffer.from([0x4d, 0x53, 0x48, 0x52, 0x01]); // „MSHR“ 1
const MAGIC_DATA = Buffer.from([0x4d, 0x53, 0x48, 0x52, 0x02]); // „MSHR“ 2
const PROLOGUE = Buffer.from('MeshUp-relay/1');
const CHUNK = 60000;
const MAX_MESSAGE = 1024 * 1024;
const HANDSHAKE_TIMEOUT_MS = 10000;
const IDLE_TIMEOUT_MS = 90000;
const PING_INTERVAL_MS = 30000;
// Geräte pingen alle 30 s und antworten auf unsere Pings: so lange Stille heißt „weg" (Netzwechsel, Funkloch).
const SILENT_TIMEOUT_MS = 75000;
const TOKEN_TTL_MS = 20000;
const DATA_IDLE_TIMEOUT_MS = 180000;
const KEY_PATTERN = /^[0-9a-f]{64}$/;

const DEFAULT_LIMITS = {
  maxClients: 20000,
  maxWatch: 5000,
  maxTunnelsPerClient: 64,
  connectsPerMinute: 120,
  pendingPerIp: 64,
};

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
  constructor(relay, socket, reader, ciphers, key) {
    this.relay = relay;
    this.socket = socket;
    this.reader = reader;
    this.send_ = ciphers.send;
    this.recv = ciphers.recv;
    this.key = key;
    this.watch = new Set();
    this.tunnels = 0;
    this.connectTimes = [];
    this.closed = false;
    this.lastReceived = Date.now();
    this.pinger = setInterval(() => this.send({ t: 'ping' }), PING_INTERVAL_MS);
    socket.setTimeout(IDLE_TIMEOUT_MS);
    socket.on('timeout', () => socket.destroy());
    socket.on('close', () => this.close());
  }

  send(message) {
    if (this.closed) return;
    try {
      const bytes = Buffer.from(JSON.stringify(message));
      let offset = 0;
      do {
        const n = Math.min(CHUNK, bytes.length - offset);
        const plain = Buffer.alloc(1 + n);
        plain[0] = offset + n >= bytes.length ? 1 : 0;
        bytes.copy(plain, 1, offset, offset + n);
        this.socket.write(frame(this.send_.encryptWithAd(EMPTY, plain)));
        offset += n;
      } while (offset < bytes.length);
    } catch {
      this.socket.destroy();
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

  close() {
    if (this.closed) return;
    this.closed = true;
    clearInterval(this.pinger);
    this.socket.destroy();
    this.relay.removeClient(this);
  }
}

class Relay extends EventEmitter {
  /**
   * @param {{identity: import('./noise').KeyPair, name?: string, limits?: object, log?: (msg: string) => void}} options
   */
  constructor({ identity, name = 'mesh-node', limits = {}, log = () => {} }) {
    super();
    this.identity = identity;
    this.name = name;
    this.limits = { ...DEFAULT_LIMITS, ...limits };
    this.log = log;
    this.clients = new Map(); // Schlüssel → Client
    this.pending = new Map(); // Token → {expires, sockets: [], a, b}
    this.watchers = new Map(); // Schlüssel → Set<Client>, die ihn beobachten
    this.servers = [];
    this.tunnels = 0;
    this.sweeper = setInterval(() => this.sweep(), 5000);
    this.sweeper.unref?.();
  }

  stats() {
    return { clients: this.clients.size, tunnels: this.tunnels, pending: this.pending.size };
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
    this.servers.push(server);
    return server.address().port;
  }

  close() {
    clearInterval(this.sweeper);
    for (const s of this.servers) s.close();
    for (const c of [...this.clients.values()]) c.close();
    for (const p of this.pending.values()) p.sockets.forEach((s) => s.destroy());
    this.pending.clear();
  }

  async accept(socket) {
    socket.setNoDelay(true);
    socket.setTimeout(HANDSHAKE_TIMEOUT_MS);
    socket.once('timeout', () => socket.destroy());
    socket.on('error', () => {});
    const reader = new Reader(socket);
    const magic = await reader.read(5);
    if (magic.equals(MAGIC_DATA)) return this.acceptData(socket, reader);
    if (!magic.equals(MAGIC_CONTROL)) throw new Error('Unbekanntes Protokoll');
    if (this.clients.size >= this.limits.maxClients) throw new Error('Node voll');

    const hs = new HandshakeState({ initiator: false, prologue: PROLOGUE, s: this.identity });
    hs.readMessage(await reader.readFrame());
    socket.write(frame(hs.writeMessage(Buffer.from(JSON.stringify({ name: this.name, version: 1 })))));
    hs.readMessage(await reader.readFrame());
    const key = hs.remoteStaticKey.toString('hex');
    socket.removeAllListeners('timeout');

    const client = new Client(this, socket, reader, hs.split(), key);
    // Ein Gerät, eine Steuerverbindung: eine ältere wird ersetzt.
    this.clients.get(key)?.close();
    this.clients.set(key, client);
    this.log(`+ ${key.slice(0, 12)} (${this.clients.size} verbunden)`);
    client.loop().catch(() => client.close());
  }

  removeClient(client) {
    if (this.clients.get(client.key) !== client) return;
    this.clients.delete(client.key);
    // Nur wer mich sehen durfte (gegenseitig beobachtet), erfährt, dass ich weg bin.
    for (const watcher of this.watchers.get(client.key) || []) {
      if (!watcher.closed && this.mutual(watcher, client)) watcher.send({ t: 'presence', key: client.key, online: false });
    }
    for (const k of client.watch) this.watchers.get(k)?.delete(client);
    this.log(`- ${client.key.slice(0, 12)} (${this.clients.size} verbunden)`);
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
        const keys = Array.isArray(m.keys) ? m.keys.filter((k) => typeof k === 'string' && KEY_PATTERN.test(k)).slice(0, this.limits.maxWatch) : [];
        for (const k of client.watch) this.watchers.get(k)?.delete(client);
        client.watch = new Set(keys);
        for (const k of keys) {
          if (!this.watchers.has(k)) this.watchers.set(k, new Set());
          this.watchers.get(k).add(client);
        }
        const online = keys.filter((k) => {
          const other = this.clients.get(k);
          return other && this.mutual(client, other);
        });
        client.send({ t: 'online', keys: online });
        // Wer mich beobachtet und den ich jetzt auch beobachte, erfährt, dass ich da bin.
        for (const k of online) this.clients.get(k)?.send({ t: 'presence', key: client.key, online: true });
        break;
      }
      case 'connect': {
        const ref = m.ref;
        const target = typeof m.key === 'string' ? this.clients.get(m.key) : null;
        if (!target || target === client || !client.allowConnect() || client.tunnels >= this.limits.maxTunnelsPerClient || target.tunnels >= this.limits.maxTunnelsPerClient) {
          client.send({ t: 'unavailable', ref });
          break;
        }
        const token = crypto.randomBytes(16);
        this.pending.set(token.toString('hex'), { expires: Date.now() + TOKEN_TTL_MS, sockets: [], a: client, b: target });
        target.send({ t: 'incoming', from: client.key, token: token.toString('base64') });
        client.send({ t: 'ready', ref, token: token.toString('base64') });
        break;
      }
      default:
        break;
    }
  }

  async acceptData(socket, reader) {
    const token = (await reader.read(16)).toString('hex');
    const p = this.pending.get(token);
    if (!p || p.expires < Date.now() || p.sockets.length >= 2) throw new Error('Unbekanntes Token');
    socket.removeAllListeners('timeout');
    const rest = reader.detach(socket);
    p.sockets.push({ socket, rest });
    if (p.sockets.length < 2) return;
    this.pending.delete(token);
    const [x, y] = p.sockets;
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
    for (const [token, p] of this.pending) {
      if (p.expires < now) {
        p.sockets.forEach((s) => s.socket.destroy());
        this.pending.delete(token);
      }
    }
  }
}

module.exports = { Relay, Reader, frame, MAGIC_CONTROL, MAGIC_DATA, PROLOGUE };
