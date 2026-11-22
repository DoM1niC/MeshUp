'use strict';

/**
 * Am Mesh-Node angemeldet sein (relay/README.md) – für MeshUp im Browser, dessen Handy sich nicht im lokalen
 * Netz, sondern durch einen Tunnel über den Node verbindet. Derselbe Code ginge am Computer über TCP; wie die
 * Verbindungen entstehen, bestimmt dial() (Browser: WebSocket, wssocket.js; Node: net.Socket).
 *
 * Steuerverbindung: „MSHR“ 0x01 · Noise_XX (Prolog „MeshUp-relay/1“) mit dem eigenen Schlüssel – derselbe wie
 * gegenüber dem Handy. Wir beobachten das gekoppelte Handy (watch), das Handy beobachtet uns; beide sehen so,
 * wann der andere am Node ist (presence). Ist der Browser da, fragt das Handy einen Tunnel an ({t: incoming,
 * from, token}); wir öffnen die Datenverbindung („MSHR“ 0x02 + Token) und reichen sie an LinkEndpoint.accept –
 * darin läuft das unveränderte MSHD-Protokoll, das Handy ist Noise-Initiator. Der Node sieht nur Chiffretext.
 *
 * Ist die Verbindung zum Node weg, wird mit wachsenden Pausen neu verbunden (1 s … 1 min); kick() versucht
 * sofort (Netz wieder da, Seite wieder sichtbar). Schweigt der Node 75 s, gilt die Verbindung als tot.
 */
const bytes = require('./bytes');
const { Emitter } = require('./emitter');
const { HandshakeState, EMPTY } = require('./noise');
const { Reader, frame } = require('./link');

const MAGIC_CONTROL = bytes.wrap(Uint8Array.of(0x4d, 0x53, 0x48, 0x52, 0x01)); // „MSHR“ 1
const MAGIC_DATA = bytes.wrap(Uint8Array.of(0x4d, 0x53, 0x48, 0x52, 0x02)); // „MSHR“ 2
const PROLOGUE = bytes.utf8('MeshUp-relay/1');
const CHUNK = 60000;
const MAX_MESSAGE = 1024 * 1024;
const HANDSHAKE_TIMEOUT_MS = 10000;
const REQUEST_TIMEOUT_MS = 10000;
const PING_MS = 30000;
const DEAD_MS = 75000;
const BACKOFF_MS = Object.freeze([1000, 2000, 5000, 10000, 30000, 60000]);
/** Höchstens so viele Tunnel gleichzeitig im Aufbau (gegen Fluten mit Anfragen). */
const MAX_OPENING = 4;

const unref = (timer) => {
  timer?.unref?.();
  return timer;
};

/** Eine Steuerverbindung zum Node: JSON in verschlüsselten Stücken wie in der App. */
class RelayControl extends Emitter {
  /** Handshake über einen frisch verbundenen Socket; info = Nachricht 2 des Nodes ({name, version, features, wake?}). */
  static async connect(socket, identity) {
    const timer = unref(setTimeout(() => socket.destroy(new Error('Mesh-Node antwortet nicht')), HANDSHAKE_TIMEOUT_MS));
    try {
      const reader = new Reader(socket);
      socket.write(MAGIC_CONTROL);
      const hs = new HandshakeState({ initiator: true, prologue: PROLOGUE, s: identity });
      socket.write(frame(await hs.writeMessageAsync()));
      let info = {};
      try {
        info = JSON.parse(bytes.text(await hs.readMessageAsync(await reader.readFrame())) || '{}') || {};
      } catch (e) {
        if (!(e instanceof SyntaxError)) throw e;
      }
      socket.write(frame(await hs.writeMessageAsync(bytes.utf8(JSON.stringify({ version: 1 })))));
      return new RelayControl(socket, reader, hs.split(), info, hs.remoteStaticKey);
    } catch (e) {
      socket.destroy();
      throw e;
    } finally {
      clearTimeout(timer);
    }
  }

  constructor(socket, reader, ciphers, info, nodeKey) {
    super();
    this.socket = socket;
    this.reader = reader;
    this.ciphers = ciphers;
    this.info = info && typeof info === 'object' ? info : {};
    this.nodeKey = nodeKey;
    this.lastReceived = Date.now();
    this.nextRef = 1;
    this.waiting = new Map();
    this.closedFlag = false;
    reader.onData = () => {
      this.lastReceived = Date.now();
    };
    socket.on('close', () => this.close());
    this.closed = this.loop().then(
      () => null,
      (e) => e,
    );
    this.closed.then((e) => this.close(e));
  }

  get features() {
    return Array.isArray(this.info.features) ? this.info.features.map(String) : [];
  }

  send(message) {
    if (this.closedFlag) return;
    try {
      const data = bytes.utf8(JSON.stringify(message));
      let offset = 0;
      do {
        const n = Math.min(CHUNK, data.length - offset);
        const plain = bytes.alloc(1 + n);
        plain[0] = offset + n >= data.length ? 1 : 0;
        plain.set(data.subarray(offset, offset + n), 1);
        this.socket.write(frame(this.ciphers.send.encryptWithAd(EMPTY, plain)));
        offset += n;
      } while (offset < data.length);
    } catch {
      this.socket.destroy();
    }
  }

  /** Anfrage mit eigener ref; liefert die Antwort mit derselben ref – oder null (keine Antwort, getrennt). */
  request(message, timeoutMs = REQUEST_TIMEOUT_MS) {
    if (this.closedFlag) return Promise.resolve(null);
    const ref = this.nextRef++;
    return new Promise((resolve) => {
      const timer = unref(
        setTimeout(() => {
          this.waiting.delete(ref);
          resolve(null);
        }, timeoutMs),
      );
      this.waiting.set(ref, (reply) => {
        clearTimeout(timer);
        resolve(reply);
      });
      this.send({ ...message, ref });
    });
  }

  async loop() {
    for (;;) {
      const parts = [];
      let size = 0;
      for (;;) {
        const plain = this.ciphers.recv.decryptWithAd(EMPTY, await this.reader.readFrame());
        if (plain.length === 0) throw new Error('Leeres Stück');
        size += plain.length - 1;
        if (size > MAX_MESSAGE) throw new Error('Nachricht zu groß');
        parts.push(plain.subarray(1));
        if (plain[0] & 1) break;
      }
      let m;
      try {
        m = JSON.parse(bytes.text(bytes.concat(parts)));
      } catch {
        continue;
      }
      if (!m || typeof m !== 'object') continue;
      if (m.t === 'ping') this.send({ t: 'pong' });
      if (m.ref != null && this.waiting.has(m.ref)) {
        const done = this.waiting.get(m.ref);
        this.waiting.delete(m.ref);
        done(m);
      }
      this.emit('message', m);
    }
  }

  close(error) {
    if (this.closedFlag) return;
    this.closedFlag = true;
    for (const done of this.waiting.values()) done(null);
    this.waiting.clear();
    this.socket.destroy();
    this.emit('close', error);
  }
}

/**
 * Bleibt am Node angemeldet, beobachtet Schlüssel und nimmt Tunnel an. Ereignisse: 'state' (connecting, online,
 * offline – nicht erreichbar, neuer Versuch folgt), 'presence' (key, online), 'tunnel' (socket, from – schon
 * an onTunnel gegeben), 'error' (Fehler beim Tunnel, nur zur Info).
 */
class RelayLink extends Emitter {
  /**
   * @param {{dial: () => Promise<object>, identity: import('./noise').KeyPair, onTunnel: (socket: object, from: string) => void,
   *          accept?: (from: string) => boolean, backoff?: number[], pingMs?: number, deadMs?: number}} options
   *   dial: neue Verbindung zum Node (für die Steuerverbindung und jede Datenverbindung); onTunnel: angenommene
   *   Datenverbindung, die Bytes des Handys folgen; accept: von wem Tunnel angenommen werden.
   */
  constructor({ dial, identity, onTunnel, accept = () => true, backoff = BACKOFF_MS, pingMs = PING_MS, deadMs = DEAD_MS }) {
    super();
    this.dial = dial;
    this.identity = identity;
    this.onTunnel = onTunnel;
    this.accept = accept;
    this.backoff = backoff;
    this.pingMs = pingMs;
    this.deadMs = deadMs;
    this.running = false;
    this.control = null;
    this.watching = [];
    this.online = new Set();
    this.state = 'connecting';
    this.since = Date.now();
    this.error = null;
    this.opening = 0;
    this.kickResolve = null;
    this.info = {};
  }

  get features() {
    return this.control?.features || [];
  }

  /** Rechner, an deren Push-Adressen der Node für uns wecken darf (relay/src/wake.js); leer: keine Weckrufe. */
  get wakeHosts() {
    if (!this.features.includes('wake')) return [];
    const hosts = this.info?.wake?.hosts;
    return Array.isArray(hosts) ? hosts.map((h) => String(h).toLowerCase()) : [];
  }

  setState(state, error = null) {
    this.error = error;
    if (state === this.state) return;
    this.state = state;
    this.since = Date.now();
    this.emit('state', state, error);
  }

  start() {
    if (this.running) return;
    this.running = true;
    this.loop();
  }

  stop() {
    this.running = false;
    this.kick();
    this.control?.close();
  }

  /** Wartende Versuche sofort starten (Netz wieder da, Seite wieder sichtbar); eine stumme Verbindung prüfen. */
  kick() {
    const r = this.kickResolve;
    this.kickResolve = null;
    r?.();
    this.control?.send({ t: 'ping' });
  }

  pause(ms) {
    return new Promise((resolve) => {
      const timer = setTimeout(done, ms);
      function done() {
        clearTimeout(timer);
        resolve();
      }
      this.kickResolve = done;
    });
  }

  /** Diese Schlüssel beobachten (das gekoppelte Handy); der Node meldet sie nur, wenn sie uns auch beobachten. */
  watch(keys) {
    this.watching = [...new Set((keys || []).filter((k) => /^[0-9a-f]{64}$/.test(k)))];
    for (const k of [...this.online]) {
      if (!this.watching.includes(k)) this.setOnline(k, false);
    }
    this.control?.send({ t: 'watch', keys: this.watching });
  }

  /**
   * Anklopfen: dieselben Schlüssel noch einmal beobachten. Der Node meldet uns dem Handy dann erneut als erreichbar –
   * ein Handy am Node, das gerade nicht verbindet (wartet auf den nächsten Versuch, schläft im Standby), versucht es
   * daraufhin sofort. Ältere Apps übergehen die wiederholte Meldung.
   */
  knock() {
    if (this.watching.length) this.control?.send({ t: 'watch', keys: this.watching });
  }

  isOnline(key) {
    return this.online.has(key);
  }

  setOnline(key, online) {
    if (this.online.has(key) === online) return;
    if (online) this.online.add(key);
    else this.online.delete(key);
    this.emit('presence', key, online);
  }

  /** Handy über seine Push-Adresse wecken lassen (Node mit „wake“); {status} wie relay/src/wake.js, sonst 'unavailable'. */
  async wake(push) {
    if (!this.control || !this.features.includes('wake')) return { status: 'unavailable' };
    const reply = await this.control.request({ t: 'wake', push });
    return reply ? { status: String(reply.status || 'failed'), retryAfter: reply.retryAfter } : { status: 'failed' };
  }

  async loop() {
    let attempt = 0;
    while (this.running) {
      if (attempt === 0) this.setState('connecting');
      let control;
      try {
        control = await RelayControl.connect(await this.dial(), this.identity);
      } catch (e) {
        attempt += 1;
        this.setState('offline', e);
        if (!this.running) break;
        await this.pause(this.backoff[Math.min(attempt - 1, this.backoff.length - 1)]);
        continue;
      }
      if (!this.running) {
        control.close();
        break;
      }
      attempt = 0;
      await this.serve(control);
      if (this.running) await this.pause(500);
    }
  }

  async serve(control) {
    this.control = control;
    this.info = control.info;
    this.setState('online');
    control.send({ t: 'watch', keys: this.watching });
    control.on('message', (m) => this.onMessage(m));
    let lastPing = Date.now();
    const heartbeat = setInterval(() => {
      const now = Date.now();
      if (now - control.lastReceived > this.deadMs) control.close(new Error('Mesh-Node antwortet nicht mehr'));
      else if (now - lastPing >= this.pingMs) {
        lastPing = now;
        control.send({ t: 'ping' });
      }
    }, Math.min(5000, this.pingMs / 2));
    unref(heartbeat);
    const error = await control.closed;
    clearInterval(heartbeat);
    this.control = null;
    for (const k of [...this.online]) this.setOnline(k, false);
    if (this.running) this.setState('connecting', error);
  }

  onMessage(m) {
    switch (m.t) {
      case 'online': {
        const keys = new Set(Array.isArray(m.keys) ? m.keys : []);
        for (const k of this.watching) this.setOnline(k, keys.has(k));
        break;
      }
      case 'presence':
        if (this.watching.includes(m.key)) this.setOnline(m.key, m.online === true);
        break;
      case 'incoming':
        if (typeof m.token === 'string' && typeof m.from === 'string') this.openTunnel(m.token, m.from);
        break;
      default:
        break;
    }
  }

  /** Datenverbindung zum Token öffnen und an onTunnel geben (das Handy schickt gleich „MSHD“). */
  async openTunnel(token, from) {
    if (!this.accept(from) || this.opening >= MAX_OPENING) return;
    let tokenBytes;
    try {
      tokenBytes = bytes.fromBase64(token);
    } catch {
      return;
    }
    if (tokenBytes.length !== 16) return;
    this.opening += 1;
    let socket;
    try {
      socket = await this.dial();
      socket.write(bytes.concat([MAGIC_DATA, tokenBytes]));
    } catch (e) {
      this.opening -= 1;
      socket?.destroy();
      this.emit('error', e);
      return;
    }
    this.opening -= 1;
    this.emit('tunnel', socket, from);
    this.onTunnel(socket, from);
  }
}

module.exports = { RelayControl, RelayLink, MAGIC_CONTROL, MAGIC_DATA, PROLOGUE };
