'use strict';

/**
 * Gerätezugang zum Mesh-Node (Referenz für die App und für Tests): Steuerverbindung mit
 * Noise-Anmeldung, JSON-Nachrichten, Datenverbindungen per Token. Statt TCP geht auch jeder andere
 * Bytestrom wie ein Socket – etwa WebSocket (dial: () => connectWs(…), wie ein Browser).
 */
const net = require('node:net');
const { EventEmitter } = require('node:events');
const { HandshakeState, EMPTY } = require('./noise');
const { Reader, frame, MAGIC_CONTROL, MAGIC_DATA, PROLOGUE } = require('./relay');

const CHUNK = 60000;
/** Verbinden samt Anmeldung (Noise) höchstens so lange – sonst hing ein stummer Node den Aufrufer für immer auf. */
const CONNECT_TIMEOUT_MS = 10000;

function connectSocket(host, port) {
  return new Promise((resolve, reject) => {
    const socket = net.connect({ host, port });
    socket.once('connect', () => resolve(socket));
    socket.once('error', reject);
  });
}

class RelayClient extends EventEmitter {
  /**
   * dial: eigene Verbindung (z. B. WebSocket) statt TCP zu host:port – auch für die Datenverbindungen. timeoutMs: Frist für
   * Verbindungsaufbau und Anmeldung; danach wird der Socket geschlossen und connect scheitert.
   */
  static async connect({ host, port, identity, dial = null, timeoutMs = CONNECT_TIMEOUT_MS }) {
    const open = dial || (() => connectSocket(host, port));
    let socket = null;
    let expired = false;
    let timer = null;
    const deadline = new Promise((_, reject) => {
      timer = setTimeout(() => {
        expired = true;
        socket?.destroy();
        reject(new Error(`Mesh-Node antwortet nicht (${Math.round(timeoutMs / 1000)} s)`));
      }, timeoutMs);
      timer.unref?.();
    });
    const handshake = (async () => {
      socket = await open();
      if (expired) {
        socket.destroy();
        throw new Error('zu spät verbunden');
      }
      const reader = new Reader(socket);
      socket.write(MAGIC_CONTROL);
      const hs = new HandshakeState({ initiator: true, prologue: PROLOGUE, s: identity });
      socket.write(frame(hs.writeMessage()));
      const info = JSON.parse(hs.readMessage(await reader.readFrame()).toString() || '{}');
      socket.write(frame(hs.writeMessage(Buffer.from(JSON.stringify({ version: 1 })))));
      return new RelayClient(socket, reader, hs.split(), info, hs.remoteStaticKey, open);
    })();
    // Verliert die Anmeldung gegen die Frist: Fehler egal, eine doch noch fertige Verbindung schließen.
    handshake.then(
      (client) => expired && client.close(),
      () => {},
    );
    try {
      return await Promise.race([handshake, deadline]);
    } finally {
      clearTimeout(timer);
    }
  }

  constructor(socket, reader, ciphers, info, relayKey, open) {
    super();
    this.socket = socket;
    this.reader = reader;
    this.ciphers = ciphers;
    this.info = info;
    this.relayKey = relayKey;
    this.open = open;
    this.closed = (async () => {
      try {
        for (;;) {
          const parts = [];
          for (;;) {
            const plain = ciphers.recv.decryptWithAd(EMPTY, await reader.readFrame());
            parts.push(plain.subarray(1));
            if (plain[0] & 1) break;
          }
          const m = JSON.parse(Buffer.concat(parts).toString());
          if (m.t === 'ping') this.send({ t: 'pong' });
          this.emit('message', m);
          this.emit(m.t, m);
        }
      } catch (e) {
        this.emit('close', e);
        return e;
      }
    })();
  }

  send(message) {
    const bytes = Buffer.from(JSON.stringify(message));
    let offset = 0;
    do {
      const n = Math.min(CHUNK, bytes.length - offset);
      const plain = Buffer.alloc(1 + n);
      plain[0] = offset + n >= bytes.length ? 1 : 0;
      bytes.copy(plain, 1, offset, offset + n);
      this.socket.write(frame(this.ciphers.send.encryptWithAd(EMPTY, plain)));
      offset += n;
    } while (offset < bytes.length);
  }

  next(type) {
    return new Promise((resolve) => this.once(type, resolve));
  }

  /** Anfrage mit eigener ref (z. B. ans Verzeichnis); liefert die Antwort mit derselben ref. */
  request(message) {
    this.nextRef = (this.nextRef || 0) + 1;
    const ref = this.nextRef;
    return new Promise((resolve) => {
      const onMessage = (m) => {
        if (m.ref !== ref) return;
        this.off('message', onMessage);
        resolve(m);
      };
      this.on('message', onMessage);
      this.send({ ...message, ref });
    });
  }

  /**
   * Anfrage mit eigener ref, deren Antwort aus mehreren Nachrichten besteht (etwa mbox-fetch: mbox-item … mbox-fetched):
   * alle Nachrichten mit derselben ref bis einschließlich der vom Typ [last].
   */
  requestAll(message, last) {
    this.nextRef = (this.nextRef || 0) + 1;
    const ref = this.nextRef;
    const out = [];
    return new Promise((resolve) => {
      const onMessage = (m) => {
        if (m.ref !== ref) return;
        out.push(m);
        if (m.t !== last) return;
        this.off('message', onMessage);
        resolve(out);
      };
      this.on('message', onMessage);
      this.send({ ...message, ref });
    });
  }

  /** Datenverbindung zum Token öffnen; danach ist der Socket ein durchgereichter Tunnel. */
  async openData(tokenBase64) {
    const socket = await this.open();
    socket.write(Buffer.concat([MAGIC_DATA, Buffer.from(tokenBase64, 'base64')]));
    return socket;
  }

  close() {
    this.socket.destroy();
  }
}

module.exports = { RelayClient };
