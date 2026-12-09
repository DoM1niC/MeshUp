'use strict';

/**
 * Direkte Verbindung zwischen zwei MeshUp-Teilnehmern (mesh/link/SecureLink.kt): „MSHU“ 0x01, dann Noise_XX mit Prolog
 * „MeshUp-link/1“, je Noise-Nachricht `u16 Länge | Bytes`. Nachricht 2 trägt das Hello des Antwortenden, Nachricht 3 das
 * des Initiators (CBOR wie kotlinx, mesh/payload.js). Danach Frames `Typ | Inhalt`, geteilt in Stücke zu höchstens 60000
 * Byte, jedes mit Flag-Byte (Bit 0 = letztes) verschlüsselt.
 *
 * Läuft über jeden Bytestrom wie ein Socket: TCP im LAN oder ein Tunnel über den Mesh-Node (MSHR 0x02 + Token). Der Node
 * sieht darin nur Chiffretext. Gegen Vektoren aus SecureLink.kt geprüft (test/vectors/kotlin.json, secureLink).
 */
const { EventEmitter } = require('node:events');
const { HandshakeState, EMPTY } = require('../noise');
const { Reader, frame: noiseFrame } = require('../relay');
const { encodeClass, decodeClass } = require('./payload');

const MAGIC = Buffer.from([0x4d, 0x53, 0x48, 0x55, 0x01]); // „MSHU“ 1
const PROLOGUE = Buffer.from('MeshUp-link/1');
const CHUNK = 60000;
const MAX_FRAME = 768 * 1024 + 64 * 1024;
/** Stücke je Frame: Alle Absender teilen zu 60000 Byte (höchstens 14). Sonst hielten leere Stücke ohne Ende den Speicher. */
const MAX_PARTS = 1024;
const HANDSHAKE_TIMEOUT_MS = 20000;

/** Frame-Typen wie FrameType in SecureLink.kt (soweit das Gateway sie braucht oder kennt). */
const FrameType = {
  PING: 0x01,
  PONG: 0x02,
  ENVELOPE: 0x10,
  INVENTORY: 0x11,
  WANT: 0x12,
  DONE: 0x13,
  PROFILE_REQUEST: 0x20,
  PROFILE: 0x21,
  DEVICES_REQUEST: 0x22,
  DEVICES: 0x23,
  PAIR: 0x24,
  PAIR_DATA: 0x25,
  PSEUDONYM: 0x26,
  GAP: 0x27,
  TYPING: 0x30,
  PRESENCE: 0x31,
  NET_SIGNAL: 0x32,
  NET_PRESENCE: 0x33,
  NET_WATCH: 0x34,
  CALL_SIGNAL: 0x40,
  CALL_AUDIO: 0x41,
  CALL_VIDEO: 0x42,
  FILE_QUERY: 0x50,
  FILE_HAVE: 0x51,
  FILE_REQUEST: 0x52,
  FILE_CHUNK: 0x53,
  SOS: 0x60,
};

/** Bytes eines Frames auf der Leitung (verschlüsselt mit cipher, in Stücken). */
function encodeFrame(cipher, type, body = EMPTY) {
  if (body.length + 1 > MAX_FRAME) throw new Error('Frame zu groß');
  const f = Buffer.concat([Buffer.from([type]), body]);
  const out = [];
  let offset = 0;
  for (;;) {
    const n = Math.min(CHUNK, f.length - offset);
    const last = offset + n >= f.length;
    const plain = Buffer.alloc(1 + n);
    plain[0] = last ? 1 : 0;
    f.copy(plain, 1, offset, offset + n);
    out.push(noiseFrame(cipher.encryptWithAd(EMPTY, plain)));
    offset += n;
    if (last) break;
  }
  return Buffer.concat(out);
}

class SecureLink extends EventEmitter {
  /**
   * Handshake als Initiator oder Antwortender. hello = Hello-Objekt (siehe payload.js, CLASSES.Hello).
   * e nur für Tests mit festem Ephemeral. Wirft bei Fehlern und schließt dann den Socket.
   */
  static async handshake(socket, { identity, hello, initiator, e = null, timeoutMs = HANDSHAKE_TIMEOUT_MS, description = '' }) {
    const reader = socket.meshReader || new Reader(socket);
    const timer = setTimeout(() => socket.destroy(new Error('Handshake: Zeitüberschreitung')), timeoutMs);
    timer.unref?.();
    try {
      const hs = new HandshakeState({ initiator, prologue: PROLOGUE, s: identity, e });
      const mine = encodeClass('Hello', hello);
      let remoteHelloBytes;
      if (initiator) {
        socket.write(Buffer.concat([MAGIC, noiseFrame(hs.writeMessage())]));
        remoteHelloBytes = hs.readMessage(await reader.readFrame());
        socket.write(noiseFrame(hs.writeMessage(mine)));
      } else {
        const magic = await reader.read(MAGIC.length);
        if (!magic.equals(MAGIC)) throw new Error('Kein MeshUp-Gegenüber');
        hs.readMessage(await reader.readFrame());
        socket.write(noiseFrame(hs.writeMessage(mine)));
        remoteHelloBytes = hs.readMessage(await reader.readFrame());
      }
      let remoteHello;
      try {
        remoteHello = decodeClass('Hello', remoteHelloBytes);
      } catch (err) {
        throw new Error(`Ungültiges Hello: ${err.message}`);
      }
      const { send, recv } = hs.split();
      return new SecureLink(socket, reader, send, recv, Buffer.from(hs.remoteStaticKey), remoteHello, initiator, description, hs.handshakeHash);
    } catch (err) {
      socket.destroy();
      throw err;
    } finally {
      clearTimeout(timer);
    }
  }

  constructor(socket, reader, send, recv, remoteKey, remoteHello, initiator, description, handshakeHash) {
    super();
    this.socket = socket;
    this.reader = reader;
    this.sendCipher = send;
    this.recvCipher = recv;
    this.remoteKey = remoteKey;
    this.remoteKeyHex = remoteKey.toString('hex');
    this.remoteHello = remoteHello;
    this.initiator = initiator;
    this.description = description;
    this.handshakeHash = handshakeHash;
    this.closed = false;
    this.lastReceived = Date.now();
    socket.on('close', () => this.close());
    socket.on('error', () => this.close());
  }

  /** Liest Frames, bis die Verbindung endet; jedes als 'frame' (type, body). */
  start() {
    (async () => {
      try {
        while (!this.closed) {
          const parts = [];
          let size = 0;
          for (;;) {
            const plain = this.recvCipher.decryptWithAd(EMPTY, await this.reader.readFrame());
            if (plain.length === 0) throw new Error('Leeres Stück');
            size += plain.length - 1;
            if (size > MAX_FRAME) throw new Error('Frame zu groß');
            if (parts.length >= MAX_PARTS) throw new Error('Frame in zu vielen Stücken');
            parts.push(plain.subarray(1));
            if (plain[0] & 1) break;
          }
          const bytes = Buffer.concat(parts);
          if (bytes.length === 0) throw new Error('Frame ohne Typ');
          this.lastReceived = Date.now();
          this.emit('frame', bytes[0], Buffer.from(bytes.subarray(1)));
        }
      } catch (err) {
        if (!this.closed) this.emit('error-info', err);
      } finally {
        this.close();
      }
    })();
    return this;
  }

  /** Frame senden; false = Puffer voll (auf 'drain' des Sockets warten, siehe sendAsync). */
  send(type, body = EMPTY) {
    if (this.closed) return false;
    try {
      return this.socket.write(encodeFrame(this.sendCipher, type, body));
    } catch {
      this.close();
      return false;
    }
  }

  /** Wie send, wartet aber, bis der Socket wieder aufnehmen kann – für viele Umschläge am Stück. */
  async sendAsync(type, body = EMPTY) {
    if (!this.send(type, body) && !this.closed) {
      await new Promise((resolve) => {
        const done = () => {
          this.socket.off('drain', done);
          this.socket.off('close', done);
          resolve();
        };
        this.socket.once('drain', done);
        this.socket.once('close', done);
      });
    }
    return !this.closed;
  }

  close() {
    if (this.closed) return;
    this.closed = true;
    this.socket.destroy();
    this.emit('close');
  }
}

module.exports = { SecureLink, FrameType, encodeFrame, MAGIC, PROLOGUE, CHUNK, MAX_FRAME };
