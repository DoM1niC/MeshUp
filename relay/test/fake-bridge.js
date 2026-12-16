'use strict';

/**
 * Simulierte Bridge für die Gateway-Tests: Server des Bridge-Links wie meshup-bridge (docs/bridge-link.md) – Präambel,
 * Rahmen mit CBOR, hello mit Instanz und resyncNeeded, dauerhafte Nachrichten mit seq bis zum ack (Ausgangswarteschlange,
 * Wiederholung ab lastSeq), Schnappschuss, net.send mit result, net.ack und Echo. Ein Client zugleich; ein neuer ersetzt
 * den alten (goodbye replaced). Standard ist WhatsApp; network, displayName, login und loginFlows machen daraus eine
 * Bridge für ein anderes Netz (mehrere Bridges, gateway-multi.test.js). replies[t](b) beantwortet beliebige Anfragen.
 *
 * Mandanten (Bridge-Link 1.18, tenant.v1; enableTenants): hello.tenants {max, used}, tenant.create/delete/list – je
 * Mandant eine weitere FakeBridge als „Kindprozess“ an <dir>/<id>/link.sock mit eigenem Token (token: hello mit falschem
 * Token wird abgewiesen).
 */
const fs = require('node:fs');
const path = require('node:path');
const net = require('node:net');
const crypto = require('node:crypto');
const { EventEmitter } = require('node:events');
const cbor = require('../src/mesh/cbor');

const MAGIC = Buffer.from([0x4d, 0x53, 0x48, 0x42, 0x01]);
const SERVER = 'bridge.meshup.invalid';

class FakeBridge extends EventEmitter {
  constructor({
    socketPath,
    instance = crypto.randomBytes(16).toString('hex'),
    owner = '@a_00000000:bridge.meshup.invalid',
    network = 'whatsapp',
    displayName = 'WhatsApp',
    login = '4935017672414',
    loginFlows = [{ id: 'phone', name: 'Pairing code' }],
    upstream = { 'go.mau.fi/mautrix-whatsapp': 'v0.2609.0' },
    version = 'v0.1.0-test',
    token = null,
  }) {
    super();
    this.socketPath = socketPath;
    this.instance = instance;
    this.owner = owner;
    this.network = network;
    this.displayName = displayName;
    this.login = login;
    this.loginFlows = loginFlows;
    this.upstream = upstream;
    this.version = version;
    /** Erwartetes link.token (null = egal); ein hello mit anderem wird abgewiesen (rejected zählt mit). */
    this.token = token;
    this.rejected = 0;
    /** Mandanten (tenant.v1): null = aus; sonst Höchstzahl. tenants: id → {id, createdAt, socket, token, child}. */
    this.tenantMax = null;
    this.tenantDir = null;
    this.tenants = new Map();
    this.tenantCreates = []; // IDs aus tenant.create
    this.tenantDeletes = []; // {id, logout} aus tenant.delete
    this.tenantDeleteDelayMs = 0;
    /** Antworten auf beliebige Anfragen: replies[t](b) → data bzw. {error}. */
    this.replies = {};
    this.seq = 0;
    this.outbox = []; // {seq, msg}
    this.client = null;
    this.chats = new Map();
    this.ghosts = new Map();
    this.states = new Map();
    this.sent = []; // net.send-Anfragen
    this.requests = []; // alle Anfragen
    this.acks = [];
    this.hellos = [];
    this.failSend = null; // {code, message, retryable} → net.ack ok:false
    this.autoAck = true;
    this.media = new Map(); // uri → {bytes, mime, expired, delayMs, noSize}
    this.uploads = new Map(); // uploadId → {name, mime, size, parts}
    this.uploaded = []; // fertige Uploads {uri, name, mime, bytes}
    this.mediaGets = []; // media.get-Anfragen (uri, offset, request, noRequest, max, at)
    /** Kennt media.get max (bei Überschreitung too_large, nichts gestreamt) – false wie eine ältere Bridge. */
    this.knowsMax = true;
    /** Gerade laufende (verzögerte) media.get und das Höchste davon. */
    this.activeGets = 0;
    this.maxActiveGets = 0;
    this.features = ['media.v1', 'backfill.v1', 'login.v1', 'cmd.v1', 'story.style', 'media.request', 'ghost.info', 'cmd.chat'];
    this.caps = { ffmpeg: false };
    /** Anrufe in MeshUp (call.v2): calls im hello ({socket, proto, audio, video, group}), null = keine. */
    this.calls = null;
  }

  /**
   * Ein Medium, das die Bridge per media.get liefert (expired: nur mit request: true; delayMs: erst so spät; noSize: ohne
   * size im ersten Block). phone (nur mit expired): „late“ = das Handy antwortet erst, wenn der Test phoneAnswers(uri)
   * aufruft – bis dahin wie mautrix-whatsapp „Phone did not respond in time“ (network_error, wiederholbar); „gone“ = das
   * Handy hat es auch nicht mehr (no_such_event); „rekeyed“ = das Handy lädt es neu hoch, aber neu verschlüsselt (wie
   * mautrix-whatsapp seit Herbst 2026: no_such_event „… doesn't match the message“). Liefert die URI.
   */
  addMedia(bytes, mime, { expired = false, uri = null, delayMs = 0, noSize = false, phone = null } = {}) {
    const u = uri || `mxc://${SERVER}/d${crypto.randomBytes(9).toString('base64url')}`;
    this.media.set(u, { bytes: Buffer.from(bytes), mime, expired, delayMs, noSize, phone, phoneAnswered: false });
    return u;
  }

  /** Das Handy beantwortet die Nachforderung zu uri (addMedia phone: „late“): Ab jetzt liefert media.get das Medium. */
  phoneAnswers(uri) {
    const m = this.media.get(uri);
    m.phoneAnswered = true;
    m.expired = false;
  }

  /** Medium streamen wie die Bridge (media.chunk zu 256 KiB, dann result) – mit max wie eine Bridge, die es kennt. */
  streamMedia(socket, msg, m, b, result) {
    if (this.knowsMax && b.max && m.bytes.length - (b.offset || 0) > b.max) return result(undefined, { code: 'too_large', message: 'media larger than max' });
    const CH = 256 * 1024;
    let offset = b.offset || 0;
    let first = true;
    do {
      const data = m.bytes.subarray(offset, offset + CH);
      const last = offset + data.length >= m.bytes.length;
      this.write(socket, { t: 'media.chunk', re: msg.id, b: { offset, data, ...(last ? { last: true } : {}), ...(first ? { mime: m.mime, ...(m.noSize ? {} : { size: m.bytes.length }) } : {}) } });
      first = false;
      offset += data.length;
    } while (offset < m.bytes.length);
    return result({ size: offset });
  }

  listen() {
    this.server = net.createServer((s) => this.accept(s));
    return new Promise((r) => this.server.listen(this.socketPath, r));
  }

  close() {
    this.client?.destroy();
    this.server?.close();
    for (const t of this.tenants.values()) t.child.close();
  }

  /** Mandanten einschalten (tenant.v1): höchstens max, Sockets unter dir/<id>/link.sock. */
  enableTenants({ max = 10, dir }) {
    this.tenantMax = max;
    this.tenantDir = dir;
    if (!this.features.includes('tenant.v1')) this.features.push('tenant.v1');
  }

  /**
   * Mandant anlegen wie der Supervisor der Bridge: Ordner, Token, „Kindprozess“ (eine FakeBridge mit eigenem Token, ohne
   * tenant.v1) – der Socket entsteht gleich danach (asynchron). Auch direkt aus Tests (Mandant, den das Gateway nicht kennt).
   */
  addTenant(id) {
    const dir = path.join(this.tenantDir, id);
    fs.mkdirSync(dir, { recursive: true, mode: 0o750 });
    const socket = path.join(dir, 'link.sock');
    const token = crypto.randomBytes(32).toString('hex');
    const child = new FakeBridge({
      socketPath: socket,
      token,
      owner: `@a_${id}:${SERVER}`,
      network: this.network,
      displayName: this.displayName,
      login: `${this.login}${parseInt(id.slice(0, 4), 16)}`,
      loginFlows: this.loginFlows,
      upstream: this.upstream,
      version: this.version,
    });
    child.features = this.features.filter((f) => f !== 'tenant.v1');
    child.caps = this.caps;
    const t = { id, createdAt: Date.now(), socket, token, child };
    this.tenants.set(id, t);
    child.listen().catch(() => {});
    return t;
  }

  /** Mandant entfernen (Kindprozess beenden, Ordner weg) – ohne das Gateway zu fragen (Tests: Bridge hat ihn verloren). */
  dropTenant(id) {
    const t = this.tenants.get(id);
    if (!t) return;
    t.child.close();
    this.tenants.delete(id);
    fs.rmSync(path.join(this.tenantDir, id), { recursive: true, force: true });
  }

  accept(socket) {
    let buf = Buffer.alloc(0);
    let greeted = false;
    socket.on('data', (d) => {
      buf = Buffer.concat([buf, d]);
      if (!greeted) {
        if (buf.length < 5) return;
        if (!buf.subarray(0, 5).equals(MAGIC)) return socket.destroy();
        buf = buf.subarray(5);
        greeted = true;
        socket.write(MAGIC);
      }
      while (buf.length >= 4) {
        const len = buf.readUInt32BE(0);
        if (buf.length < 4 + len) break;
        const msg = cbor.decode(buf.subarray(4, 4 + len));
        buf = buf.subarray(4 + len);
        this.handle(socket, msg);
      }
    });
    socket.on('error', () => {});
    socket.on('close', () => {
      if (this.client === socket) this.client = null;
    });
  }

  write(socket, msg) {
    const body = cbor.encode(msg);
    const head = Buffer.alloc(4);
    head.writeUInt32BE(body.length);
    socket.write(Buffer.concat([head, body]));
  }

  handle(socket, msg) {
    const b = msg.b || {};
    switch (msg.t) {
      case 'hello': {
        this.hellos.push(b);
        if (this.token && b.token !== this.token) {
          this.rejected++;
          socket.destroy();
          return;
        }
        if (this.client && this.client !== socket) {
          this.write(this.client, { t: 'goodbye', b: { reason: 'replaced' } });
          this.client.destroy();
        }
        this.client = socket;
        const lastSeq = b.instance === this.instance ? b.lastSeq || 0 : 0;
        // hello.lastSeq bestätigt implizit.
        if (b.instance === this.instance) this.outbox = this.outbox.filter((e) => e.seq > lastSeq);
        const oldest = this.outbox[0]?.seq || 0;
        const resyncNeeded = b.instance !== this.instance || (oldest && lastSeq + 1 < oldest);
        this.write(socket, {
          t: 'hello',
          b: {
            proto: 1,
            minor: 1,
            features: this.features,
            maxFrame: 4194304,
            ...(resyncNeeded ? { resyncNeeded: true } : {}),
            // Wie die Bridge: calls nur, wenn das Gateway call.v2 nennt.
            ...(this.calls && (b.features || []).includes('call.v2') ? { calls: this.calls } : {}),
            // Mandanten (1.18): nur wenn beide tenant.v1 nennen.
            ...(this.tenantMax != null && (b.features || []).includes('tenant.v1') ? { tenants: { max: this.tenantMax, used: this.tenants.size } } : {}),
            bridge: {
              version: this.version,
              sourceUrl: 'https://example.invalid/meshup-bridge',
              upstream: this.upstream,
              networks: [{ id: this.network, displayName: this.displayName, loginFlows: this.loginFlows, caps: this.caps }],
              instance: this.instance,
              ...(oldest ? { oldestSeq: oldest, latestSeq: this.seq } : {}),
              owner: this.owner,
            },
          },
        });
        for (const e of this.outbox) this.write(socket, e.msg);
        this.emit('hello', b);
        return;
      }
      case 'ack':
        this.acks.push(b.upTo);
        this.outbox = this.outbox.filter((e) => e.seq > b.upTo);
        this.emit('ack', b.upTo);
        return;
      case 'pong':
        return;
      default:
        break;
    }
    if (msg.id == null) {
      this.emit('notify', msg);
      return;
    }
    this.requests.push(msg);
    this.emit('request', msg);
    const result = (data, error) => this.write(socket, { t: 'result', re: msg.id, b: error ? { ok: false, error } : { ok: true, ...(data !== undefined ? { data } : {}) } });
    if (this.replies[msg.t]) {
      const r = this.replies[msg.t](b);
      return r?.error ? result(undefined, r.error) : result(r ?? undefined);
    }
    switch (msg.t) {
      case 'snapshot':
        for (const s of this.states.values()) this.write(socket, { t: 'net.state', b: s });
        for (const c of this.chats.values()) this.write(socket, { t: 'net.chat', b: c });
        for (const g of this.ghosts.values()) this.write(socket, { t: 'net.ghost', b: g });
        result({ logins: this.states.size, chats: this.chats.size, ghosts: this.ghosts.size });
        return;
      case 'net.send': {
        const dup = this.sent.find((s) => s.txn === b.txn);
        const eventId = `$${crypto.createHash('sha256').update(b.txn).digest('base64url')}:${SERVER}`;
        if (dup) return result({ eventId, duplicate: true });
        this.sent.push(b);
        this.emit('send', b);
        result({ eventId });
        if (!this.autoAck) return;
        if (this.failSend) {
          this.emitDurable('net.ack', { txn: b.txn, chatId: b.chatId, ok: false, error: this.failSend });
          return;
        }
        this.emitDurable('net.ack', { txn: b.txn, chatId: b.chatId, eventId, ok: true });
        this.emitDurable('net.event', { network: this.network, chatId: b.chatId, eventId, sender: this.owner, at: Date.now(), fromMe: true, txn: b.txn, inner: b.inner });
        return;
      }
      case 'net.cmd': {
        // Eigene Antworten je Befehl (commands[cmd](args) → data bzw. {error}); sonst ein Echo.
        const fn = this.commands?.[b.cmd];
        if (!fn) return result({ echo: b.cmd });
        const r = fn(b.args || {});
        return r?.error ? result(undefined, r.error) : result(r ?? undefined);
      }
      case 'media.get': {
        this.mediaGets.push(Object.assign(b, { at: Date.now() }));
        const m = this.media.get(b.uri);
        if (!m) return result(undefined, { code: 'no_such_event', message: 'unknown media' });
        if (m.expired && !b.request) return result(undefined, { code: 'media_expired', message: 'Media is no longer available' });
        if (m.expired && m.phone === 'late') return result(undefined, { code: 'network_error', message: 'Phone did not respond in time', retryable: true });
        if (m.expired && m.phone === 'gone') return result(undefined, { code: 'no_such_event', message: 'This media was not found on your phone.' });
        if (m.expired && m.phone === 'rekeyed') return result(undefined, { code: 'no_such_event', message: "M_NOT_FOUND: Media on WhatsApp servers doesn't match the message" });
        if (m.expired && b.request) m.expired = false; // „vom Handy nachgefordert“
        if (!m.delayMs) return this.streamMedia(socket, msg, m, b, result);
        this.activeGets++;
        this.maxActiveGets = Math.max(this.maxActiveGets, this.activeGets);
        setTimeout(() => {
          this.activeGets--;
          if (!socket.destroyed) this.streamMedia(socket, msg, m, b, result);
        }, m.delayMs);
        return undefined;
      }
      case 'tenant.create': {
        if (this.tenantMax == null) return result(undefined, { code: 'unsupported', message: 'tenants disabled' });
        if (typeof b.id !== 'string' || !/^[0-9a-f]{16}$/.test(b.id)) return result(undefined, { code: 'bad_request', message: 'bad tenant id' });
        this.tenantCreates.push(b.id);
        const have = this.tenants.get(b.id);
        if (have) return result({ id: b.id, socket: have.socket, token: have.token });
        if (this.tenants.size >= this.tenantMax) return result(undefined, { code: 'capacity', message: 'no free tenant slot' });
        const t = this.addTenant(b.id);
        this.emit('tenant-create', t);
        return result({ id: b.id, socket: t.socket, token: t.token });
      }
      case 'tenant.delete': {
        if (this.tenantMax == null) return result(undefined, { code: 'unsupported', message: 'tenants disabled' });
        const done = () => {
          this.dropTenant(b.id);
          this.tenantDeletes.push({ id: b.id, logout: !!b.logout });
          this.emit('tenant-delete', { id: b.id, logout: !!b.logout });
          if (!socket.destroyed) result({});
        };
        if (this.tenantDeleteDelayMs) setTimeout(done, this.tenantDeleteDelayMs);
        else done();
        return undefined;
      }
      case 'tenant.list':
        if (this.tenantMax == null) return result(undefined, { code: 'unsupported', message: 'tenants disabled' });
        return result({ max: this.tenantMax, tenants: [...this.tenants.values()].map((t) => ({ id: t.id, createdAt: t.createdAt, running: true, restarts: 0 })) });
      case 'media.put': {
        const uploadId = crypto.randomBytes(12).toString('hex');
        this.uploads.set(uploadId, { name: b.name, mime: b.mime, size: b.size, parts: [], got: 0 });
        return result({ uploadId });
      }
      case 'media.chunk': {
        const up = this.uploads.get(b.uploadId);
        if (!up) return result(undefined, { code: 'bad_request', message: 'unknown uploadId' });
        if (b.offset !== up.got) return result(undefined, { code: 'bad_request', message: 'unexpected offset', retryable: true });
        up.parts.push(Buffer.from(b.data));
        up.got += b.data.length;
        if (!b.last) return result({ received: up.got });
        this.uploads.delete(b.uploadId);
        const bytes = Buffer.concat(up.parts);
        if (bytes.length !== up.size) return result(undefined, { code: 'bad_request', message: 'size mismatch' });
        const uri = `mxc://${SERVER}/u${crypto.randomBytes(8).toString('hex')}`;
        this.media.set(uri, { bytes, mime: up.mime, expired: false });
        this.uploaded.push({ uri, name: up.name, mime: up.mime, bytes });
        this.emit('upload', { uri, name: up.name, mime: up.mime, bytes });
        return result({ uri });
      }
      default:
        return result();
    }
  }

  /** Dauerhafte Nachricht mit seq (bis zum ack aufbewahrt). */
  emitDurable(t, b) {
    if (t === 'net.chat') this.chats.set(b.chatId, b);
    if (t === 'net.ghost') this.ghosts.set(b.ghostId, b);
    if (t === 'net.state') this.states.set(b.login, b);
    const seq = ++this.seq;
    const msg = { t, seq, b };
    this.outbox.push({ seq, msg });
    if (this.client) this.write(this.client, msg);
    return seq;
  }

  /** Flüchtig (net.login, net.typing). */
  emitVolatile(t, b) {
    if (this.client) this.write(this.client, { t, b });
  }

  /** Eine eingehende Textnachricht von einem Ghost. */
  incoming(chatId, sender, text, extra = {}) {
    const eventId = `$${crypto.randomBytes(12).toString('base64url')}:${SERVER}`;
    this.emitDurable('net.event', { network: this.network, login: this.login, chatId, eventId, sender, at: Date.now(), inner: { type: 'msg', text }, ...extra });
    return eventId;
  }

  /** Ein Chat mit einem Ghost (DM) samt Ghost und Login. */
  setupDm({ chatId = `!dm${crypto.randomBytes(4).toString('hex')}:${SERVER}`, ghostId = `@${this.network}_lid-227100908883975:${SERVER}`, name = 'Dominic', remoteId = '227100908883975@lid', avatar = undefined } = {}) {
    if (!this.states.size) this.emitDurable('net.state', { login: this.login, network: this.network, state: 'CONNECTED', remoteName: this.network === 'whatsapp' ? `+${this.login}` : this.login, at: Date.now() });
    this.emitDurable('net.ghost', { ghostId, network: this.network, name, identifiers: ['tel:+491701234567'], ...(avatar ? { avatar } : {}) });
    this.emitDurable('net.chat', { chatId, network: this.network, kind: 'dm', login: this.login, remoteId, name, dmWith: ghostId, members: [{ id: this.owner, membership: 'join' }, { id: ghostId, membership: 'join', name }] });
    return { chatId, ghostId };
  }

  /** Der Status-Chat (P6, kind status) – wie das Sammel-Portal „WhatsApp Status Broadcast“. */
  setupStatus({ chatId = `!status${crypto.randomBytes(4).toString('hex')}:${SERVER}` } = {}) {
    if (!this.states.size) this.emitDurable('net.state', { login: this.login, network: this.network, state: 'CONNECTED', remoteName: `+${this.login}`, at: Date.now() });
    this.emitDurable('net.chat', { chatId, network: this.network, kind: 'status', login: this.login, remoteId: 'status@broadcast', name: 'WhatsApp Status Broadcast', userLocal: { mutedUntil: -1 } });
    return { chatId };
  }

  /** Ein Status eines Ghosts im Status-Chat (inner: NetContent „story“); liefert die Ereignis-ID. */
  status(chatId, sender, inner, extra = {}) {
    const eventId = `$${crypto.randomBytes(12).toString('base64url')}:${SERVER}`;
    this.emitDurable('net.event', { network: this.network, login: this.login, chatId, eventId, sender, at: Date.now(), silent: true, inner: { type: 'story', ...inner }, ...extra });
    return eventId;
  }
}

module.exports = { FakeBridge, SERVER };
