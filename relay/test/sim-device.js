'use strict';

/**
 * Ein simuliertes Gerät der App für die Gateway-Tests: meldet sich wie die App am Mesh-Node an (watch, Tunnel), spricht
 * SecureLink, öffnet und quittiert Umschläge (DONE), packt Mehrgeräte-Hüllen aus und schickt als Zweitgerät mit der
 * Absender-Hülle (mdd) samt signierter Geräteliste – alles mit den geprüften Modulen aus src/mesh.
 */
const net = require('node:net');
const { EventEmitter } = require('node:events');
const { RelayClient } = require('../src/client');
const { SecureLink, FrameType } = require('../src/mesh/securelink');
const envelope = require('../src/mesh/envelope');
const payload = require('../src/mesh/payload');
const devicelist = require('../src/mesh/devicelist');

const APP_FEATURES = 31; // Hello.FEATURES der App (ohne FEATURE_NETWORKS)
const NETWORKS = 32;

class SimDevice extends EventEmitter {
  /**
   * @param {{keys, account?: string, name?: string, features?: number, list?: {body, sig}, listVersion?: number, push?: string}} o
   *   account: Konto (Hex), Standard der eigene Schlüssel (Hauptgerät); list: signierte Liste (Zweitgerät schickt sie mit).
   */
  constructor({ keys, account = null, name = 'Sim', features = APP_FEATURES, list = null, listVersion = 0, push = null }) {
    super();
    this.keys = keys;
    this.key = keys.publicKey.toString('hex');
    this.account = account || this.key;
    this.name = name;
    this.features = features;
    this.list = list;
    this.listVersion = listVersion;
    this.push = push;
    this.tag = envelope.tagFor(keys.publicKey).toString('hex');
    this.inbox = []; // {payload, sender, envelopeId, hull}
    this.links = new Set();
    this.done = new Map(); // eigene Umschlag-ID → resolve
    this.pending = new Map(); // eigene Umschlag-ID → Bytes, bis zur Quittung (wie die App: neu bei jeder Verbindung)
    this.received = new Set();
    this.relay = null;
    /** Nach close(): Tunnel, die noch im Aufbau waren (Handshake lief), gleich wieder schließen – siehe attach. */
    this.closed = false;
    /** Rohe Sockets, deren Handshake noch läuft (close() bricht sie ab). */
    this.opening = new Set();
    /** false: Umschläge annehmen, aber nicht quittieren (wie eine App, deren Verarbeitung scheitert). */
    this.acking = true;
  }

  get secondary() {
    return this.account !== this.key;
  }

  hello() {
    return { name: this.name, devices: this.listVersion, features: this.features, ...(this.secondary ? { account: Buffer.from(this.account, 'hex') } : {}) };
  }

  /** Am Mesh-Node anmelden und watch schicken (wie RelayTransport). */
  async connectRelay(port, watch) {
    this.closed = false;
    this.relay = await RelayClient.connect({ host: '127.0.0.1', port, identity: this.keys });
    const relay = this.relay;
    // Tunnel öffnen; scheitert das (Node bzw. Gerät inzwischen geschlossen), bleibt es still wie in der App.
    const open = (m, initiator) =>
      relay
        .openData(m.token)
        .then((socket) => this.attach(socket, initiator))
        .catch(() => {});
    relay.on('incoming', (m) => open(m, false));
    relay.on('ready', (m) => open(m, true));
    const online = this.relay.next('online');
    this.relay.send({ t: 'watch', keys: watch });
    await Promise.race([online, new Promise((_, j) => setTimeout(() => j(new Error(`${this.name}: kein online`)), 4000).unref())]);
    return this.relay;
  }

  /** Tunnel zu key anfragen (wie die App, wenn etwas wartet). */
  connectTo(key) {
    this.relay.send({ t: 'connect', key, ref: Math.floor(Math.random() * 1e6) });
  }

  /** Direkt über TCP (LAN, feste Adresse). */
  async connectLan(port) {
    this.closed = false;
    const socket = net.connect(port, '127.0.0.1');
    await new Promise((r, j) => {
      socket.once('connect', r);
      socket.once('error', j);
    });
    return this.attach(socket, true, 'lan');
  }

  async attach(socket, initiator, kind = 'relay') {
    // Bauen Gerät und Gateway zugleich einen Tunnel auf, kann einer noch im Handshake sein, wenn der Test das Gerät schon
    // schließt (unter Last häufiger). Er darf danach nicht als Verbindung weiterleben – das Gateway hielte das Gerät sonst
    // für verbunden.
    if (this.closed) {
      socket.destroy();
      throw new Error(`${this.name}: geschlossen`);
    }
    this.opening.add(socket);
    let link;
    try {
      link = await SecureLink.handshake(socket, { identity: this.keys, hello: this.hello(), initiator });
    } finally {
      this.opening.delete(socket);
    }
    if (this.closed) {
      link.close();
      throw new Error(`${this.name}: geschlossen`);
    }
    link.medium = kind === 'lan' ? 2 : 0;
    link.seq = this.linkSeq = (this.linkSeq || 0) + 1;
    this.links.add(link);
    link.on('close', () => {
      this.links.delete(link);
      // Doppelte Verbindung aufgelöst: was auf der geschlossenen unterwegs war, über die verbliebene noch einmal.
      const other = this.link;
      if (other) for (const bytes of this.pending.values()) other.send(FrameType.ENVELOPE, bytes);
      this.emit('link-closed', link);
    });
    link.on('frame', (type, body) => this.onFrame(link, type, body));
    link.start();
    // Wie MeshEngine.onLinkUp: Unquittiertes an das Gegenüber gleich wieder schicken.
    for (const bytes of this.pending.values()) link.send(FrameType.ENVELOPE, bytes);
    this.emit('link', link);
    return link;
  }

  /**
   * Die Verbindung, über die das Gerät sendet. Bei Doppelten (Gerät und Gateway bauen zugleich einen Tunnel auf) wählt
   * es wie die App (MeshEngine.prefer) und das Gateway: bessere Technik (LAN vor Mesh-Node), sonst die, deren Initiator
   * den kleineren Schlüssel hat, sonst die neuere. Die weichende schließt das Gateway.
   */
  get link() {
    let best = null;
    for (const l of this.links) if (!l.closed && (!best || this.prefer(l, best))) best = l;
    return best;
  }

  prefer(a, b) {
    if (a.medium !== b.medium) return a.medium > b.medium;
    const aInit = a.initiator ? this.key : a.remoteKeyHex;
    const bInit = b.initiator ? this.key : b.remoteKeyHex;
    if (aInit !== bInit) return aInit < bInit;
    return a.seq > b.seq;
  }

  onFrame(link, type, body) {
    switch (type) {
      case FrameType.PING:
        link.send(FrameType.PONG);
        break;
      case FrameType.ENVELOPE:
        this.onEnvelope(link, body);
        break;
      case FrameType.INVENTORY: {
        const want = [];
        for (let i = 0; i + 32 <= body.length; i += 32) {
          if (body.subarray(i + 16, i + 32).toString('hex') === this.tag) want.push(body.subarray(i, i + 16));
        }
        if (want.length) link.send(FrameType.WANT, Buffer.concat(want));
        break;
      }
      case FrameType.DONE:
        for (let i = 0; i + 48 <= body.length; i += 48) {
          const id = body.subarray(i, i + 16).toString('hex');
          this.done.get(id)?.();
          this.done.delete(id);
          this.pending.delete(id);
          this.emit('done', id);
        }
        break;
      case FrameType.DEVICES_REQUEST:
        if (this.list) link.send(FrameType.DEVICES, devicelist.encodeSigned(this.list));
        break;
      default:
        this.emit('frame', type, body);
    }
  }

  onEnvelope(link, bytes) {
    const env = envelope.Envelope.decode(bytes);
    if (env.tag.toString('hex') !== this.tag) return;
    const opened = envelope.open(this.keys, env);
    const id = env.id.toString('hex');
    if (this.acking) link.send(FrameType.DONE, Buffer.concat([env.id, opened.ackSecret]));
    if (this.received.has(id)) return;
    this.received.add(id);
    let p = payload.decodePayload(opened.payload);
    let hull = null;
    if (p.$type === 'md') {
      hull = p;
      p = payload.decodePayload(p.inner);
    }
    const item = { payload: p, sender: opened.senderKey.toString('hex'), envelopeId: id, hull, createdAt: env.createdAt, expiresAt: env.expiresAt };
    this.inbox.push(item);
    this.emit('payload', item);
  }

  /**
   * Inhalt an to (Hex) schicken – als Zweitgerät in der Absender-Hülle mit Liste und Push-Adresse. Liefert die Umschlag-ID
   * und ein Promise, das bei der Quittung (DONE) erfüllt wird.
   */
  send(to, p, { wrap = this.secondary } = {}) {
    let bytes = payload.encodePayload(p);
    if (wrap) {
      bytes = payload.encodePayload({
        $type: 'mdd',
        listVersion: 0,
        inner: bytes,
        senderVersion: this.listVersion,
        listBody: this.list?.body ?? null,
        listSig: this.list?.sig ?? null,
        push: this.list ? this.push : null,
        features: this.features,
      });
    }
    const { envelope: env } = envelope.seal(this.keys, Buffer.from(to, 'hex'), bytes, Date.now());
    const id = env.id.toString('hex');
    const acked = new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error(`${this.name}: keine Quittung für ${p.$type}`)), 6000);
      this.done.set(id, () => {
        clearTimeout(timer);
        resolve();
      });
    });
    acked.catch(() => {});
    this.lastEnvelope = env.encode();
    this.pending.set(id, this.lastEnvelope);
    const link = this.link;
    if (!link) throw new Error(`${this.name}: keine Verbindung`);
    link.send(FrameType.ENVELOPE, this.lastEnvelope);
    return { id, acked, bytes: this.lastEnvelope };
  }

  /** Wartet auf einen Inhalt, für den test(item.payload) gilt (auch schon angekommene). */
  waitFor(test, timeoutMs = 4000, what = 'Inhalt') {
    const found = this.inbox.find((i) => test(i.payload, i));
    if (found) return Promise.resolve(found);
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.off('payload', on);
        reject(new Error(`${this.name}: ${what} kam nicht (${this.inbox.map((i) => i.payload.$type + (i.payload.text ? `:${i.payload.text.slice(0, 40)}` : '')).join(', ')})`));
      }, timeoutMs);
      const on = (item) => {
        if (!test(item.payload, item)) return;
        clearTimeout(timer);
        this.off('payload', on);
        resolve(item);
      };
      this.on('payload', on);
    });
  }

  waitLink(timeoutMs = 4000) {
    if (this.link) return Promise.resolve(this.link);
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error(`${this.name}: keine Verbindung`)), timeoutMs);
      this.once('link', (l) => {
        clearTimeout(timer);
        resolve(l);
      });
    });
  }

  close() {
    this.closed = true;
    for (const s of this.opening) s.destroy();
    for (const l of this.links) l.close();
    this.relay?.close();
  }
}

/** Signierte Geräteliste für Konto accountKeys mit weiteren Geräten (je {keys, kind}); revoked = Schlüssel (Buffer). */
function signedList(accountKeys, version, extra = [], revoked = []) {
  const now = Date.now();
  const devices = [
    { key: accountKeys.publicKey, kind: devicelist.KIND.PHONE, flags: devicelist.PRIMARY, addedAt: now - 1000, proof: null },
    ...extra.map((d) => ({ key: d.keys.publicKey, kind: d.kind ?? devicelist.KIND.PHONE, flags: 0, addedAt: now, proof: devicelist.proof(d.keys.privateKey, accountKeys.publicKey) })),
  ];
  return devicelist.sign(accountKeys.privateKey, { format: 1, account: accountKeys.publicKey, version, issuedAt: now, devices, revoked });
}

module.exports = { SimDevice, signedList, APP_FEATURES, NETWORKS };
