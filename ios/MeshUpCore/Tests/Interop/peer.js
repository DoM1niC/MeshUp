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
 *   ← {cmd:"profile", to, intro}              Profil mit Postfach-Hinweis für `to` über den Tunnel
 *   ← {cmd:"fetchMailbox"}                    eigenes Postfach abholen (öffnen, bestätigen)
 *   ← {cmd:"putMailbox", to, hint:{id,label,token}, payload}  Inhalt (siehe encode) in das Postfach von `to` legen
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

let appleRequests = [];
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
    default:
      throw new Error(`unbekannter Typ ${p.type}`);
  }
  w.end();
  w.end();
  return w.result();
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
      default:
        out({ event: 'frame', type });
    }
  }

  onEnvelope(bytes, via, link) {
    const env = envelope.Envelope.decode(bytes);
    if (env.tag.toString('hex') !== this.tag) return;
    const opened = envelope.open(this.keys, env);
    const id = env.id.toString('hex');
    if (link) link.send(FrameType.DONE, Buffer.concat([env.id, opened.ackSecret]));
    if (this.received.has(id)) return;
    this.received.add(id);
    const v = cbor.decode(opened.payload);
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
            version: 2,
            intro: !!c.intro,
            nodes: [],
            mailboxes: [this.hintFor(c.to, `127.0.0.1:${this.port}`)],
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
          this.onEnvelope(Buffer.from(m.env, 'base64'), 'mailbox', null);
        }
        if (ids.length) await this.relay.request({ t: 'mbox-ack', ids });
        return { count: ids.length };
      }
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
