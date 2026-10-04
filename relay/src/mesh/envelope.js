'use strict';

/**
 * Umschläge der App (mesh/protocol/Envelope.kt): die Einheit, die durchs Mesh wandert. Weiterleitende sehen
 * nur den Kopf – zufällige ID, Empfänger-Tag, Quittungs-Hash, Zeiten –, Absender und Inhalt stecken in einer
 * Noise_X-Nachricht an den statischen Schlüssel des Empfängers.
 *
 *   version(1) | id(16) | tag(16) | ackHash(16) | createdAt(8) | expiresAt(8) | hops(1) | body      (Big Endian)
 *
 * Der Kopf ohne hops geht als Prolog in den Handshake ein. Der Inhalt bekommt eine Länge vorangestellt und wird
 * auf ein Vielfaches von 128 Byte aufgefüllt. Das Quittungsgeheimnis (DONE) leitet nur der Empfänger aus dem
 * Ephemeral ab; Weiterleitende prüfen es gegen ackHash. Gegen Vektoren aus Envelope.kt geprüft.
 */
const crypto = require('node:crypto');
const { HandshakeState, KeyPair, dh, hmac, sha256 } = require('../noise');

const VERSION = 1;
const ID_SIZE = 16;
const TAG_SIZE = 16;
const HEADER_SIZE = 1 + ID_SIZE + TAG_SIZE + 16 + 8 + 8 + 1;
const MAX_SIZE = 768 * 1024;
const PAD_BLOCK = 128;
/** Noise_X: Ephemeral (32), verschlüsselter statischer Schlüssel (32 + 16) und MAC des Inhalts (16). */
const NOISE_OVERHEAD = 32 + 48 + 16;
/** Gültigkeit eigener Umschläge (MeshEngine.ENVELOPE_TTL_MS). */
const TTL_MS = 14 * 24 * 3600 * 1000;

const PROLOGUE_LABEL = Buffer.from('MeshUp-envelope/1');
const TAG_LABEL = Buffer.from('MeshUp-tag/1');
const ID_LABEL = Buffer.from('MeshUp-id/1');
const ACK_LABEL = 'MeshUp-ack/1';

class ProtocolError extends Error {}

function long8(v) {
  const b = Buffer.alloc(8);
  b.writeBigInt64BE(BigInt(v));
  return b;
}

class Envelope {
  constructor({ id, tag, ackHash, createdAt, expiresAt, hops = 0, body }) {
    this.id = id;
    this.tag = tag;
    this.ackHash = ackHash;
    this.createdAt = createdAt;
    this.expiresAt = expiresAt;
    this.hops = hops;
    this.body = body;
  }

  get size() {
    return HEADER_SIZE + this.body.length;
  }

  encode() {
    return Buffer.concat([
      Buffer.from([VERSION]),
      this.id,
      this.tag,
      this.ackHash,
      long8(this.createdAt),
      long8(this.expiresAt),
      Buffer.from([Math.max(0, Math.min(255, this.hops))]),
      this.body,
    ]);
  }

  prologue() {
    return prologue(this.id, this.tag, this.ackHash, this.createdAt, this.expiresAt);
  }

  static decode(bytes) {
    if (bytes.length < HEADER_SIZE + 48 || bytes.length > MAX_SIZE) throw new ProtocolError('Umschlaggröße ungültig');
    if (bytes[0] !== VERSION) throw new ProtocolError('Unbekannte Umschlagversion');
    let o = 1;
    const take = (n) => {
      const part = Buffer.from(bytes.subarray(o, o + n));
      o += n;
      return part;
    };
    const id = take(ID_SIZE);
    const tag = take(TAG_SIZE);
    const ackHash = take(16);
    const createdAt = Number(bytes.readBigInt64BE(o));
    const expiresAt = Number(bytes.readBigInt64BE(o + 8));
    o += 16;
    const hops = bytes[o++];
    return new Envelope({ id, tag, ackHash, createdAt, expiresAt, hops, body: Buffer.from(bytes.subarray(o)) });
  }
}

function prologue(id, tag, ackHash, createdAt, expiresAt) {
  return Buffer.concat([PROLOGUE_LABEL, id, tag, ackHash, long8(createdAt), long8(expiresAt)]);
}

/** Routing-Tag eines Empfängers: aus dem öffentlichen Schlüssel ableitbar, verrät ihn aber nicht direkt. */
function tagFor(publicKey) {
  return sha256(Buffer.concat([TAG_LABEL, publicKey])).subarray(0, TAG_SIZE);
}

function ackHashOf(ackSecret) {
  return sha256(ackSecret).subarray(0, 16);
}

function verifyAck(envelopeAckHash, ackSecret) {
  return ackSecret?.length === 32 && crypto.timingSafeEqual(ackHashOf(ackSecret), envelopeAckHash);
}

function derive(secret, label) {
  return hmac(secret, Buffer.from(label, 'utf8'));
}

function idOf(tag, ackHash, createdAt, expiresAt, ephemeralPublic) {
  return sha256(Buffer.concat([ID_LABEL, tag, ackHash, long8(createdAt), long8(expiresAt), ephemeralPublic])).subarray(0, ID_SIZE);
}

function paddedSize(size) {
  return Math.ceil((4 + size) / PAD_BLOCK) * PAD_BLOCK;
}

function pad(data) {
  const out = Buffer.alloc(paddedSize(data.length));
  out.writeInt32BE(data.length, 0);
  data.copy(out, 4);
  return out;
}

function unpad(padded) {
  if (padded.length < 4) throw new ProtocolError('Inhalt zu kurz');
  const len = padded.readInt32BE(0);
  if (len < 0 || len > padded.length - 4) throw new ProtocolError('Inhaltslänge ungültig');
  return Buffer.from(padded.subarray(4, 4 + len));
}

/** Größe des fertigen Umschlags für payloadSize Byte Inhalt. */
function sealedSize(payloadSize) {
  return HEADER_SIZE + NOISE_OVERHEAD + paddedSize(payloadSize);
}

/**
 * Versiegelt payload von sender (KeyPair) an recipientKey (32 Byte). ephemeral nur für Tests.
 * @returns {{envelope: Envelope, ackSecret: Buffer}}
 */
function seal(sender, recipientKey, payload, createdAt, ttlMillis = TTL_MS, ephemeral = KeyPair.generate()) {
  const ackSecret = derive(dh(ephemeral, recipientKey), ACK_LABEL);
  const ackHash = ackHashOf(ackSecret);
  const tag = tagFor(recipientKey);
  const expiresAt = createdAt + ttlMillis;
  const id = idOf(tag, ackHash, createdAt, expiresAt, ephemeral.publicKey);
  const hs = new HandshakeState({
    pattern: 'X',
    initiator: true,
    prologue: prologue(id, tag, ackHash, createdAt, expiresAt),
    s: sender,
    e: ephemeral,
    rs: recipientKey,
  });
  const body = hs.writeMessage(pad(payload));
  const envelope = new Envelope({ id, tag, ackHash, createdAt, expiresAt, hops: 0, body });
  if (envelope.size > MAX_SIZE) throw new ProtocolError('Nachricht zu groß');
  return { envelope, ackSecret };
}

function hasValidId(envelope) {
  if (envelope.body.length < 32) return false;
  const expected = idOf(envelope.tag, envelope.ackHash, envelope.createdAt, envelope.expiresAt, envelope.body.subarray(0, 32));
  return crypto.timingSafeEqual(expected, envelope.id);
}

/** Öffnet einen Umschlag an me (KeyPair). @returns {{senderKey: Buffer, payload: Buffer, ackSecret: Buffer}} */
function open(me, envelope) {
  if (!hasValidId(envelope)) throw new ProtocolError('Umschlag-ID passt nicht zum Inhalt');
  const hs = new HandshakeState({ pattern: 'X', initiator: false, prologue: envelope.prologue(), s: me });
  const padded = hs.readMessage(envelope.body);
  const senderKey = hs.remoteStaticKey;
  if (!senderKey) throw new ProtocolError('Absender fehlt');
  const ackSecret = derive(dh(me, envelope.body.subarray(0, 32)), ACK_LABEL);
  if (!verifyAck(envelope.ackHash, ackSecret)) throw new ProtocolError('Quittungs-Hash passt nicht');
  return { senderKey: Buffer.from(senderKey), payload: unpad(padded), ackSecret };
}

module.exports = {
  Envelope,
  ProtocolError,
  seal,
  open,
  tagFor,
  ackHashOf,
  verifyAck,
  hasValidId,
  sealedSize,
  idOf,
  VERSION,
  HEADER_SIZE,
  MAX_SIZE,
  TTL_MS,
};
