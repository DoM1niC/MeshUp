'use strict';

/**
 * Gegenstelle für den End-to-End-Test des iOS-Cores (RelayInteropTests.swift): startet einen Mesh-Node aus relay/src mit
 * Postfach auf 127.0.0.1 (freier Port, Daten in einem temporären Ordner) und ein Gerät, das wie die App spricht – mit den
 * Modulen aus relay/src/mesh, die gegen die Vektoren der Android-App geprüft sind (relay/test/vectors.test.js): Steuerverbindung
 * mit Noise, Tunnel, SecureLink mit Hello, Umschläge (Noise_X), CBOR wie kotlinx, DONE, Postfach (mbox-*).
 *
 * Gesteuert über stdin (eine JSON-Zeile je Befehl), Ereignisse als JSON-Zeilen auf stdout:
 *   → {event:"ready", port, key}
 *   ← {cmd:"connect", watch:[hex], quiet?}   am Node anmelden; quiet = keine Tunnel (nur Postfach)
 *   ← {cmd:"connectLan", port}                direkt per TCP wie im WLAN (ohne Node)
 *   ← {cmd:"disconnect"}                      Tunnel und Steuerverbindung schließen
 *   ← {cmd:"send", to, id, text}              Textnachricht über den Tunnel
 *   ← {cmd:"read", to, ids}                   Lesebestätigung über den Tunnel
 *   ← {cmd:"openMailbox"}                     eigenes Postfach einrichten
 *   ← {cmd:"profile", to, intro, shared}      Profil mit Postfach-Hinweis für `to` über den Tunnel (shared: nimmt Sammel-Ablagen an)
 *   ← {cmd:"fetchMailbox"}                    eigenes Postfach abholen (öffnen, bestätigen) – Sammel-Ablagen samt Blob geöffnet
 *                                             (Ereignis payload mit via "mailbox-shared", replaces und ack des ersetzten Umschlags)
 *   ← {cmd:"putMailbox", to, hint:{id,label,token}, payload}  Inhalt (siehe encode) in das Postfach von `to` legen
 *   ← {cmd:"fanMailbox", targets:[{to, hint}], payload}  Sammel-Ablage wie die App (mesh/SharedContent.kt, mbox-fan): Inhalt
 *                                             einmal als Blob, je Ziel ein gewöhnlicher Umschlag (bleibt hier liegen, siehe
 *                                             sendHeld) und ein kleiner Payload.Shared, der ihn ersetzt
 *   ← {cmd:"sendHeld", envelopeId}            den gewöhnlichen Umschlag einer Sammel-Ablage doch noch über den Tunnel schicken
 *   ← {cmd:"mute", key}                       wie nach dem Schlaf des iPhones `key`: Node und Gegenstelle schweigen auf den offenen
 *                                             Verbindungen, ohne sie zu trennen; neue Tunnel lehnt die Gegenstelle ab
 *   ← {cmd:"mailboxStats"}                    Zähler des Postfachs am Node (fanned, fanItems, stored …)
 *   ← {cmd:"offerFile", to, id, size, name, mime}  Datei mit zufälligem Inhalt anbieten (Manifest in einer Nachricht, Blöcke
 *                                             auf Anfrage über FILE_* wie files/FileTransfers.kt; Bausteine aus relay/src/gateway/media.js)
 *   ← {cmd:"fetchFile", id}                   die Datei aus der empfangenen Nachricht `id` über FILE_QUERY/REQUEST laden
 *   → {event:"link"}, {event:"payload", via, type, fields, envelopeId, ackSecret}, {event:"done", id}, {event:"reply", …}
 *
 * Nur für Tests: verbindet ausschließlich mit dem eigenen, lokal gestarteten Node.
 */
const path = require('node:path');
const fs = require('node:fs');
const os = require('node:os');
const crypto = require('node:crypto');
const readline = require('node:readline');

const RELAY = path.resolve(__dirname, '../../../../relay');
const { Relay } = require(path.join(RELAY, 'src/relay'));
const { RelayClient } = require(path.join(RELAY, 'src/client'));
const { KeyPair } = require(path.join(RELAY, 'src/noise'));
const { SecureLink, FrameType } = require(path.join(RELAY, 'src/mesh/securelink'));
const envelope = require(path.join(RELAY, 'src/mesh/envelope'));
const cbor = require(path.join(RELAY, 'src/mesh/cbor'));
const { mailboxToken } = require(path.join(RELAY, 'src/mailbox'));
const payloads = require(path.join(RELAY, 'src/mesh/payload'));
const media = require(path.join(RELAY, 'src/gateway/media'));

let appleRequests = [];
const u16 = (v) => {
  const b = Buffer.alloc(2);
  b.writeUInt16BE(v);
  return b;
};
const u32 = (v) => {
  const b = Buffer.alloc(4);
  b.writeUInt32BE(v);
  return b;
};
let out = (o) => process.stdout.write(JSON.stringify(o) + '\n');
/** Ereignisse anders ausgeben (Demo-Skript). */
function setOutput(fn) {
  out = fn;
}
const hmac = (key, ...parts) => {
  const h = crypto.createHmac('sha256', key);
  for (const p of parts) h.update(p);
  return h.digest();
};

/** Werte für JSON: Buffer → Hex (rekursiv). */
function plain(v) {
  if (Buffer.isBuffer(v)) return v.toString('hex');
  if (Array.isArray(v)) return v.map(plain);
  if (typeof v === 'bigint') return Number(v);
  if (v && typeof v === 'object' && !(v instanceof Map)) {
    const o = {};
    for (const k of Object.keys(v)) o[k] = plain(v[k]);
    return o;
  }
  return v;
}

/** Inhalte wie kotlinx (Payload.kt): Liste [Typ, Map] mit unbestimmter Länge, Felder in Deklarationsreihenfolge. */
function encode(p) {
  const w = new cbor.Writer();
  w.startArray();
  w.text(p.type);
  w.startMap();
  switch (p.type) {
    case 'msg':
      w.text('id');
      w.text(p.id);
      w.text('sentAt');
      w.int(p.sentAt ?? Date.now());
      w.text('text');
      w.text(p.text);
      break;
    case 'read':
      w.text('ids');
      w.startArray();
      for (const id of p.ids) w.text(id);
      w.end();
      w.text('at');
      w.int(p.at ?? Date.now());
      break;
    case 'profile':
      w.text('name');
      w.text(p.name);
      w.text('version');
      w.int(p.version);
      if (p.intro) {
        w.text('intro');
        w.bool(true);
      }
      w.text('nodes');
      w.startArray();
      for (const n of p.nodes ?? []) w.text(n);
      w.end();
      w.text('mailboxes');
      w.startArray();
      for (const h of p.mailboxes ?? []) {
        w.startMap();
        w.text('node');
        w.text(h.node);
        for (const k of ['id', 'label', 'token']) {
          w.text(k);
          w.bstr(Buffer.from(h[k], 'hex'));
        }
        if (h.shared) {
          w.text('shared');
          w.bool(true);
        }
        w.end();
      }
      w.end();
      break;
    case 'route':
      w.text('entries');
      w.startArray();
      for (const e of p.entries) {
        w.startMap();
        w.text('envelope');
        w.bstr(Buffer.from(e.envelope, 'hex'));
        w.text('via');
        w.int(e.via);
        w.text('hops');
        w.int(e.hops);
        if (e.ack) {
          w.text('ack');
          w.bstr(Buffer.from(e.ack, 'hex'));
        }
        w.end();
      }
      w.end();
      break;
    case 'shared':
      // Payload.Shared: Blob-ID, Schlüssel, Größe, ersetzter Umschlag samt Quittungsgeheimnis (Buffer).
      w.text('blob');
      w.bstr(p.blob);
      w.text('key');
      w.bstr(p.key);
      w.text('size');
      w.int(p.size);
      if (p.replaces) {
        w.text('replaces');
        w.bstr(p.replaces);
      }
      if (p.ack) {
        w.text('ack');
        w.bstr(p.ack);
      }
      break;
    default:
      throw new Error(`unbekannter Typ ${p.type}`);
  }
  w.end();
  w.end();
  return w.result();
}

/** Sammel-Ablage wie mesh/SharedContent.kt: ChaCha20-Poly1305, Nonce 0, AD „MeshUp-shared/1“; ID = SHA-256(Blob)[0..16). */
const SHARED_AD = Buffer.from('MeshUp-shared/1');
function sealShared(inner, key = crypto.randomBytes(32)) {
  const cipher = crypto.createCipheriv('chacha20-poly1305', key, Buffer.alloc(12), { authTagLength: 16 });
  cipher.setAAD(SHARED_AD);
  const data = Buffer.concat([cipher.update(inner), cipher.final(), cipher.getAuthTag()]);
  return { id: crypto.createHash('sha256').update(data).digest().subarray(0, 16), key, data };
}

function openShared(s, data) {
  if (!data || data.length !== Number(s.size) || data.length < 16) return null;
  const id = crypto.createHash('sha256').update(data).digest().subarray(0, 16);
  if (!id.equals(Buffer.from(s.blob))) return null;
  const decipher = crypto.createDecipheriv('chacha20-poly1305', Buffer.from(s.key), Buffer.alloc(12), { authTagLength: 16 });
  decipher.setAAD(SHARED_AD);
  decipher.setAuthTag(data.subarray(data.length - 16));
  try {
    return Buffer.concat([decipher.update(data.subarray(0, data.length - 16)), decipher.final()]);
  } catch {
    return null;
  }
}

class Peer {
  constructor(port, name = 'Anna (JS)') {
    this.port = port;
    this.name = name;
    this.keys = KeyPair.generate();
    this.key = this.keys.publicKey.toString('hex');
    this.tag = envelope.tagFor(this.keys.publicKey).toString('hex');
    this.master = crypto.randomBytes(32);
    this.links = new Set();
    this.pending = new Map(); // eigene Umschlag-ID → Bytes, bis DONE
    this.received = new Set();
    this.relay = null;
    this.quiet = false;
    this.files = new Map(); // Datei-ID (hex) → {fileId, key, chunkSize, size, hashes, chunks: [Buffer|null], done}
    this.offers = new Map(); // Nachrichten-ID → FileOffer aus empfangenen Nachrichten
    this.held = new Map(); // gewöhnliche Umschläge einer Sammel-Ablage (ID → Bytes), bis sendHeld
    this.node = null; // der lokal gestartete Node (mailboxStats)
  }

  get link() {
    for (const l of this.links) if (!l.closed) return l;
    return null;
  }

  hello() {
    // Wie die App ohne Mehrgeräte (Hello.FEATURES ohne Netze wäre 31 – hier eine ältere Version ohne Merkmale).
    return { name: this.name };
  }

  async connect(watch, quiet) {
    this.quiet = !!quiet;
    this.relay = await RelayClient.connect({ host: '127.0.0.1', port: this.port, identity: this.keys });
    this.nodeKey = this.relay.relayKey;
    this.relay.send({ t: 'gate' });
    this.relay.on('incoming', async (m) => {
      if (this.quiet) return this.relay.send({ t: 'decline', token: m.token });
      this.attach(await this.relay.openData(m.token), false).catch((e) => out({ event: 'error', message: String(e) }));
    });
    this.relay.on('ready', async (m) => {
      this.attach(await this.relay.openData(m.token), true).catch((e) => out({ event: 'error', message: String(e) }));
    });
    this.relay.on('online', (m) => {
      if (this.quiet) return;
      // Kleinerer Schlüssel fragt zuerst – hier fragt die Gegenstelle immer selbst an, doppelte Tunnel löst die App auf.
      for (const k of m.keys) this.relay.send({ t: 'connect', key: k, ref: Math.floor(Math.random() * 1e6) });
    });
    this.relay.on('presence', (m) => {
      if (!this.quiet && m.online && !this.link) this.relay.send({ t: 'connect', key: m.key, ref: Math.floor(Math.random() * 1e6) });
    });
    const online = this.relay.next('online');
    this.relay.send({ t: 'watch', keys: quiet ? [] : watch });
    await online;
    out({ event: 'connected', nodeKey: this.nodeKey.toString('hex') });
  }

  async attach(socket, initiator) {
    const link = await SecureLink.handshake(socket, { identity: this.keys, hello: this.hello(), initiator });
    this.links.add(link);
    link.on('close', () => {
      this.links.delete(link);
      // Doppelte Verbindung aufgelöst: Unquittiertes über die verbliebene noch einmal (wie sim-device.js).
      const other = this.link;
      if (other) for (const bytes of this.pending.values()) other.send(FrameType.ENVELOPE, bytes);
      out({ event: 'link-closed' });
    });
    link.on('frame', (type, body) => this.onFrame(link, type, body));
    link.start();
    for (const bytes of this.pending.values()) link.send(FrameType.ENVELOPE, bytes);
    out({
      event: 'link',
      remoteKey: link.remoteKeyHex,
      remoteName: link.remoteHello.name,
      remoteRelay: link.remoteHello.relay,
      remoteFeatures: link.remoteHello.features,
    });
  }

  onFrame(link, type, body) {
    if (link.muted) return;
    switch (type) {
      case FrameType.PING:
        link.send(FrameType.PONG);
        break;
      case FrameType.ENVELOPE:
        this.onEnvelope(body, 'link', link);
        break;
      case FrameType.DONE:
        for (let i = 0; i + 48 <= body.length; i += 48) {
          const id = body.subarray(i, i + 16).toString('hex');
          if (this.pending.delete(id)) out({ event: 'done', id });
        }
        break;
      case FrameType.PRESENCE:
        out({ event: 'presence', fields: plain(cbor.decode(body)) });
        break;
      case FrameType.FILE_QUERY:
      case FrameType.FILE_HAVE:
      case FrameType.FILE_REQUEST:
      case FrameType.FILE_CHUNK:
        this.onFileFrame(link, type, body);
        break;
      default:
        out({ event: 'frame', type });
    }
  }

  onEnvelope(bytes, via, link, blob = null) {
    const env = envelope.Envelope.decode(bytes);
    if (env.tag.toString('hex') !== this.tag) return;
    const opened = envelope.open(this.keys, env);
    const id = env.id.toString('hex');
    if (link) link.send(FrameType.DONE, Buffer.concat([env.id, opened.ackSecret]));
    if (this.received.has(id)) return;
    this.received.add(id);
    const v = cbor.decode(opened.payload);
    // Sammel-Ablage: Inhalt aus dem Blob, Zustellweg und Quittung gelten für den ersetzten Umschlag.
    if (v[0] === 'shared') {
      const inner = openShared(v[1], blob);
      if (!inner) return out({ event: 'shared-invalid', envelopeId: id });
      const replaces = v[1].replaces ? Buffer.from(v[1].replaces).toString('hex') : null;
      if (replaces && this.received.has(replaces)) return;
      if (replaces) this.received.add(replaces);
      const w = cbor.decode(inner);
      return out({
        event: 'payload',
        via: 'mailbox-shared',
        sender: opened.senderKey.toString('hex'),
        envelopeId: replaces ?? id,
        smallId: id,
        ackSecret: v[1].ack ? Buffer.from(v[1].ack).toString('hex') : null,
        hops: env.hops,
        type: w[0],
        fields: plain(w[1]),
        blobSize: blob.length,
      });
    }
    // Datei-Angebote merken (fetchFile) – gelesen mit dem Codec wie kotlinx (relay/src/mesh/payload.js).
    try {
      const p = payloads.decodePayload(opened.payload);
      const offer = p.file || p.viewOnce?.file;
      if (p.$type === 'msg' && offer) this.offers.set(p.id, offer);
    } catch {}
    out({
      event: 'payload',
      via,
      sender: opened.senderKey.toString('hex'),
      envelopeId: id,
      hops: env.hops,
      ackSecret: opened.ackSecret.toString('hex'),
      type: v[0],
      fields: plain(v[1]),
    });
  }

  seal(to, p) {
    const { envelope: env } = envelope.seal(this.keys, Buffer.from(to, 'hex'), encode(p), Date.now());
    return env;
  }

  /**
   * Sammel-Ablage wie die App (Outbox.sealDirect, Mailbox.fanOut): der Inhalt einmal als Blob; je Ziel ein gewöhnlicher Umschlag
   * (bleibt hier, bis sendHeld) und ein kleiner Umschlag mit Payload.Shared, der ihn samt Quittungsgeheimnis ersetzt.
   */
  async fan(c) {
    const blob = sealShared(encode(c.payload));
    const items = [];
    const envelopes = [];
    for (const t of c.targets) {
      const to = Buffer.from(t.to, 'hex');
      const full = envelope.seal(this.keys, to, encode(c.payload), Date.now());
      const fullId = full.envelope.id;
      this.held.set(fullId.toString('hex'), full.envelope.encode());
      const pointer = { type: 'shared', blob: blob.id, key: blob.key, size: blob.data.length, replaces: fullId, ack: full.ackSecret };
      const small = envelope.seal(this.keys, to, encode(pointer), Date.now()).envelope;
      items.push({ id: t.hint.id, label: t.hint.label, token: t.hint.token, env: small.encode().toString('base64'), wake: true });
      envelopes.push({ envelopeId: fullId.toString('hex'), smallId: small.id.toString('hex') });
    }
    const reply = await this.relay.request({ t: 'mbox-fan', blob: blob.data.toString('base64'), items });
    return { ...reply, blobId: blob.id.toString('hex'), envelopes };
  }

  send(to, p) {
    const env = this.seal(to, p);
    const bytes = env.encode();
    const id = env.id.toString('hex');
    this.pending.set(id, bytes);
    const link = this.link;
    if (!link) throw new Error('keine Verbindung');
    link.send(FrameType.ENVELOPE, bytes);
    return id;
  }

  // ---------------------------------------------------------------- Dateien (FILE_QUERY 0x50 … FILE_CHUNK 0x53)

  onFileFrame(link, type, body) {
    if (type === FrameType.FILE_QUERY) {
      const count = body.readUInt16BE(0);
      const entries = [];
      for (let i = 0; i < count; i++) {
        const id = body.subarray(2 + i * 16, 18 + i * 16);
        const f = this.files.get(id.toString('hex'));
        if (f && f.chunks.every(Boolean)) entries.push(Buffer.concat([id, Buffer.from([1, 0, 0])]));
      }
      if (entries.length) link.send(FrameType.FILE_HAVE, Buffer.concat([u16(entries.length), ...entries]));
      out({ event: 'file-query', count });
    } else if (type === FrameType.FILE_HAVE) {
      let pos = 2;
      for (let i = 0; i < body.readUInt16BE(0); i++) {
        const id = body.subarray(pos, pos + 16).toString('hex');
        const flags = body[pos + 16];
        const len = body.readUInt16BE(pos + 17);
        const bits = new media.Bits(this.files.get(id)?.chunks.length ?? 0, body.subarray(pos + 19, pos + 19 + len));
        pos += 19 + len;
        const f = this.files.get(id);
        if (!f || f.done) continue;
        const missing = f.chunks.map((c, k) => k).filter((k) => !f.chunks[k] && (flags & 1 || bits.has(k)));
        out({ event: 'file-have', complete: !!(flags & 1), bits: len });
        for (let k = 0; k < missing.length; k += 16) {
          const pick = missing.slice(k, k + 16);
          link.send(FrameType.FILE_REQUEST, Buffer.concat([f.fileId, u16(pick.length), ...pick.map(u32)]));
        }
      }
    } else if (type === FrameType.FILE_REQUEST) {
      const id = body.subarray(0, 16);
      const f = this.files.get(id.toString('hex'));
      const count = body.readUInt16BE(16);
      for (let i = 0; i < count; i++) {
        const index = body.readUInt32BE(18 + i * 4);
        const enc = f?.chunks[index];
        if (enc) link.send(FrameType.FILE_CHUNK, Buffer.concat([id, u32(index), enc]));
      }
      out({ event: 'file-request', count });
    } else if (type === FrameType.FILE_CHUNK) {
      const id = body.subarray(0, 16).toString('hex');
      const index = body.readUInt32BE(16);
      const enc = body.subarray(20);
      const f = this.files.get(id);
      if (!f || f.done || f.chunks[index]) return;
      const expected = f.hashes.subarray(index * 32, index * 32 + 32);
      if (!crypto.createHash('sha256').update(enc).digest().equals(expected)) return out({ event: 'file-bad-chunk', index });
      f.chunks[index] = Buffer.from(enc);
      if (f.chunks.every(Boolean)) {
        f.done = true;
        const plainBytes = Buffer.concat(f.chunks.map((c, k) => media.openChunk(f.key, f.fileId, k, c)));
        out({ event: 'file-complete', id, size: plainBytes.length, sha256: crypto.createHash('sha256').update(plainBytes).digest('hex') });
      }
    }
  }

  offerFile(c) {
    const content = crypto.randomBytes(c.size);
    const fileId = crypto.randomBytes(16);
    const key = crypto.randomBytes(32);
    const chunkSize = media.chunkSizeFor(content.length);
    const chunks = [];
    for (let i = 0; i * chunkSize < content.length; i++) {
      chunks.push(media.sealChunk(key, fileId, i, content.subarray(i * chunkSize, (i + 1) * chunkSize)));
    }
    const hashes = Buffer.concat(chunks.map((e) => crypto.createHash('sha256').update(e).digest()));
    this.files.set(fileId.toString('hex'), { fileId, key, chunkSize, size: content.length, hashes, chunks, done: true });
    const file = { fileId, name: c.name, mime: c.mime, size: content.length, chunkSize, key, hashes, durationMs: c.durationMs ?? 0 };
    const msg = { $type: 'msg', id: c.id, sentAt: Date.now(), text: c.text ?? null, file };
    if (c.audioDurationMs) msg.audioDurationMs = c.audioDurationMs;
    const env = envelope.seal(this.keys, Buffer.from(c.to, 'hex'), payloads.encodePayload(msg), Date.now()).envelope;
    const bytes = env.encode();
    this.pending.set(env.id.toString('hex'), bytes);
    this.link.send(FrameType.ENVELOPE, bytes);
    return { fileId: fileId.toString('hex'), sha256: crypto.createHash('sha256').update(content).digest('hex'), chunks: chunks.length };
  }

  fetchFile(c) {
    const offer = this.offers.get(c.id);
    if (!offer) throw new Error(`kein Angebot in ${c.id}`);
    const fileId = Buffer.from(offer.fileId);
    const count = Math.ceil(Number(offer.size) / offer.chunkSize);
    this.files.set(fileId.toString('hex'), {
      fileId, key: Buffer.from(offer.key), chunkSize: offer.chunkSize, size: Number(offer.size), hashes: Buffer.from(offer.hashes),
      chunks: new Array(count).fill(null), done: false,
    });
    this.link.send(FrameType.FILE_QUERY, Buffer.concat([u16(1), fileId]));
    return { fileId: fileId.toString('hex'), chunks: count, name: offer.name, mime: offer.mime };
  }

  mailbox() {
    const key = hmac(this.master, Buffer.from('MeshUp-mailbox-key/1'), this.nodeKey);
    const id = hmac(this.master, Buffer.from('MeshUp-mailbox-id/1'), this.nodeKey).subarray(0, 16);
    return { id, key };
  }

  hintFor(contactHex, node) {
    const { id, key } = this.mailbox();
    const label = hmac(this.master, Buffer.from('MeshUp-mailbox-label/1'), this.nodeKey, Buffer.from(contactHex, 'hex')).subarray(0, 16);
    return { node, id: id.toString('hex'), label: label.toString('hex'), token: mailboxToken(key, label).toString('hex') };
  }

  async command(c) {
    switch (c.cmd) {
      case 'connect':
        await this.connect(c.watch || [], c.quiet);
        return {};
      case 'appleRequests':
        return { requests: appleRequests };
      case 'connectLan': {
        // Direkt per TCP wie im WLAN (TcpTransport der App) – ohne Mesh-Node.
        const socket = require('node:net').connect(c.port, '127.0.0.1');
        await new Promise((resolve, reject) => {
          socket.once('connect', resolve);
          socket.once('error', reject);
        });
        await this.attach(socket, true);
        return {};
      }
      case 'disconnect':
        for (const l of this.links) l.close();
        this.relay?.close();
        this.relay = null;
        return {};
      case 'send':
        return { envelopeId: this.send(c.to, { type: 'msg', id: c.id, text: c.text }) };
      case 'read':
        return { envelopeId: this.send(c.to, { type: 'read', ids: c.ids }) };
      case 'profile':
        return {
          envelopeId: this.send(c.to, {
            type: 'profile',
            name: this.name,
            version: c.version ?? 2,
            intro: !!c.intro,
            nodes: [],
            mailboxes: [{ ...this.hintFor(c.to, `127.0.0.1:${this.port}`), shared: !!c.shared }],
          }),
        };
      case 'openMailbox': {
        const { id, key } = this.mailbox();
        return this.relay.request({ t: 'mbox-open', id: id.toString('hex'), key: key.toString('hex') });
      }
      case 'fetchMailbox': {
        const replies = await this.relay.requestAll({ t: 'mbox-fetch' }, 'mbox-fetched');
        const ids = [];
        for (const m of replies.filter((r) => r.t === 'mbox-item')) {
          ids.push(m.id);
          this.onEnvelope(Buffer.from(m.env, 'base64'), 'mailbox', null, m.blob ? Buffer.from(m.blob, 'base64') : null);
        }
        if (ids.length) await this.relay.request({ t: 'mbox-ack', ids });
        return { count: ids.length };
      }
      case 'fanMailbox':
        return this.fan(c);
      case 'sendHeld': {
        const bytes = this.held.get(c.envelopeId);
        if (!bytes || !this.link) throw new Error('kein Umschlag bzw. keine Verbindung');
        this.pending.set(c.envelopeId, bytes);
        this.link.send(FrameType.ENVELOPE, bytes);
        return {};
      }
      case 'mute': {
        const client = this.node.clients.get(c.key);
        if (!client) throw new Error('nicht am Node');
        client.send = () => {};
        this.quiet = true;
        for (const l of this.links) {
          l.muted = true;
          l.send = () => {};
        }
        return { links: this.links.size };
      }
      case 'mailboxStats':
        return this.node.mailbox.stats();
      case 'offerFile':
        return this.offerFile(c);
      case 'fetchFile':
        return this.fetchFile(c);
      case 'putMailbox': {
        const env = this.seal(c.to, c.payload);
        const reply = await this.relay.request({
          t: 'mbox-put',
          id: c.hint.id,
          label: c.hint.label,
          token: c.hint.token,
          env: env.encode().toString('base64'),
          wake: c.payload.type === 'msg',
        });
        return { ...reply, envelopeId: env.id.toString('hex') };
      }
      default:
        throw new Error(`unbekannter Befehl ${c.cmd}`);
    }
  }
}

/**
 * Mit MESHUP_FAKE_APNS=1: Der Node weckt über das APNs-Gateway (relay/src/apns.js) unter dem Namen „push.test“ – an einen
 * HTTP/2-Ersatz für Apple auf diesem Rechner, der die Anfragen mitschreibt (Befehl appleRequests).
 */
async function fakeApns() {
  const http2 = require('node:http2');
  const { ApnsGateway } = require(path.join(RELAY, 'src/apns'));
  const { WakeProxy } = require(path.join(RELAY, 'src/wake'));
  const requests = [];
  const server = http2.createServer();
  server.on('stream', (stream, headers) => {
    stream.on('data', () => {});
    stream.on('end', () => {
      requests.push({ path: headers[':path'], topic: headers['apns-topic'] });
      stream.respond({ ':status': 200 });
      stream.end();
    });
  });
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  const { privateKey } = crypto.generateKeyPairSync('ec', { namedCurve: 'P-256' });
  const apns = new ApnsGateway({
    keyPem: privateKey.export({ type: 'pkcs8', format: 'pem' }),
    teamId: 'TEAMTEST01',
    keyId: 'KEYTEST001',
    origin: `http://127.0.0.1:${server.address().port}`,
  });
  return { waker: new WakeProxy({ apnsHosts: ['push.test'], apns }), requests, close: () => (apns.close(), server.close()) };
}

async function main() {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-ios-interop-'));
  const apple = process.env.MESHUP_FAKE_APNS ? await fakeApns() : null;
  appleRequests = apple ? apple.requests : [];
  const relay = new Relay({
    identity: KeyPair.generate(),
    name: 'ios-interop',
    mailbox: { dir: path.join(dir, 'mailbox'), limits: {} },
    log: () => {},
    ...(apple ? { waker: apple.waker } : {}),
  });
  const port = await relay.listen(0, '127.0.0.1');
  const peer = new Peer(port);
  peer.node = relay;
  out({ event: 'ready', port, key: peer.key });
  const finish = () => {
    apple?.close();
    relay.close();
    fs.rmSync(dir, { recursive: true, force: true });
    process.exit(0);
  };
  const rl = readline.createInterface({ input: process.stdin });
  rl.on('line', async (line) => {
    let c;
    try {
      c = JSON.parse(line);
      const result = await peer.command(c);
      out({ event: 'reply', cmd: c.cmd, ...plain(result) });
    } catch (e) {
      out({ event: 'reply', cmd: c?.cmd, error: String(e && e.stack ? e.stack : e) });
    }
  });
  rl.on('close', finish);
  process.on('SIGTERM', finish);
}

if (require.main === module) {
  main().catch((e) => {
    out({ event: 'fatal', message: String(e && e.stack ? e.stack : e) });
    process.exit(1);
  });
}

module.exports = { Peer, encode, plain, Relay, KeyPair, setOutput };
