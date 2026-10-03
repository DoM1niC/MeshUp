'use strict';

/**
 * Verbindung zum Handy. Der Computer lauscht, das Handy verbindet sich (es kennt Adresse und
 * Schlüssel aus dem QR-Code oder findet uns per mDNS). Ablauf wie in DesktopLink.kt:
 *
 *   „MSHD“ 0x01 · Noise_XX (Prolog „MeshUp-desktop/1“), jede Noise-Nachricht als u16-Länge + Bytes.
 *   Nachricht 2 trägt {name, app, version, api, appVersion}, Nachricht 3 vom Handy
 *   {name, secret|null, version, calls?, api?, appVersion?, push?} (Felder siehe phonecompat.js).
 *   Danach JSON in Stücken: u16-Länge | Chiffretext, Klartext = Flag (Bit 0 = letztes) | ≤ 60000 Byte.
 *
 * Ein neues Handy wird nur mit dem aktuellen Kopplungsgeheimnis angenommen, danach reicht sein
 * Schlüssel. Wer abgewiesen wird, bekommt vorher noch verschlüsselt {t: 'rejected', reason} mit
 * reason 'unknown-phone' (hier ist ein anderes Handy gekoppelt), 'not-paired' (gar keins) oder
 * 'pairing-expired' (Code abgelaufen). Ein Handy ab Stufe 4 versucht es dann nur noch selten;
 * ältere übergehen die Nachricht.
 *
 * Ändert sich die Push-Adresse des Handys während der Verbindung (Push an oder aus, neues FCM-Token, andere
 * ntfy-Adresse), schickt ein Handy ab Stufe 8 {t: 'push', push}; der Computer merkt sie sich (Weckrufe, wake.js)
 * und bestätigt mit {t: 'pushOk', push} – erst dann verlässt sich das Handy darauf. Ältere Handys schicken die
 * Adresse nur im Hello.
 *
 * Lebenszeichen: Es zählt nur, was vom Handy ankommt (siehe Liveness) – Node rechnet beim
 * Socket-Timeout auch das eigene Schreiben mit, die eigenen Pings hielten ein verstummtes Handy
 * sonst ewig „verbunden“.
 */
const crypto = require('node:crypto');
const net = require('node:net');
const os = require('node:os');
const { EventEmitter } = require('node:events');
const { HandshakeState, EMPTY, sha256 } = require('./noise');
const { API_LEVEL, levelOf, requiredLevel, isUnknownRequest } = require('../renderer/phonecompat');

const MAGIC = Buffer.from([0x4d, 0x53, 0x48, 0x44, 0x01]); // „MSHD“ 1
const PROLOGUE = Buffer.from('MeshUp-desktop/1');
const CHUNK = 60000;
const MAX_MESSAGE = 16 * 1024 * 1024;
const DEFAULT_PORT = 47475;
const HANDSHAKE_TIMEOUT_MS = 10000;
const REQUEST_TIMEOUT_MS = 20000;
const SECRET_LIFETIME_MS = 10 * 60 * 1000;
/** Nach der Absage so lange auf das Schließen durch das Handy warten. */
const REJECT_LINGER_MS = 2000;
/** Rechnet mit mindestens so viel Durchsatz (Byte/s), wenn eigene große Sendungen unterwegs sind. */
const MIN_RATE = 32 * 1024;

/**
 * Zeiten der Lebenszeichen in ms. Aktiv (Fenster im Vordergrund, Anruf, offene Anfragen): spätestens
 * alle 10 s selbst etwas senden, nach 20 s ohne alles vom Handy gilt es als weg; sonst 25 s und 45 s.
 * probe: nach dem Aufwachen oder bei Nutzung nach langer Stille – Antwort binnen 6 s.
 */
const TIMING = Object.freeze({ pingActive: 10000, pingIdle: 25000, deadActive: 20000, deadIdle: 45000, probe: 6000, tick: 1000 });

/** Liest genau n Byte aus einem Socket (wartet, bis genug da ist). */
class Reader {
  constructor(socket) {
    this.chunks = [];
    this.length = 0;
    this.waiter = null;
    this.error = null;
    this.ended = false;
    /** Wird bei jedem empfangenen Stück Daten aufgerufen (Lebenszeichen). */
    this.onData = null;
    socket.on('data', (d) => {
      this.chunks.push(d);
      this.length += d.length;
      this.onData?.(d.length);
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
 * DISCONNECTED, SILENT, OUTDATED). main.js zeigt dafür einen Text in der Sprache des Systems an.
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

/**
 * Lebenszeichen einer Verbindung, ohne Zeitgeber (die Uhr lässt sich für Tests ersetzen). Tot ist
 * die Verbindung, wenn vom Handy zu lange nichts kam – nicht, wenn wir selbst nichts gesendet haben.
 * Ein Ping (das Handy antwortet mit Pong, auch ältere Apps) geht raus, wenn wir pingMs lang nichts
 * gesendet haben – damit das Handy uns nicht für tot hält – oder pingMs lang nichts bekommen haben,
 * etwa während eines Anrufs, in dem nur wir Ton schicken. Große eigene Sendungen (Dateien ans Handy)
 * verlängern die Frist: Die Antwort steht dort in der Schlange hinter unseren Daten.
 */
class Liveness {
  /** @param {{now?: () => number, minRate?: number}} [options] */
  constructor({ now = Date.now, minRate = MIN_RATE } = {}) {
    this.now = now;
    this.minRate = minRate;
    const t = now();
    this.lastReceived = t;
    this.lastSent = t;
    this.lastPing = t;
    this.sentSince = 0;
    this.probeUntil = 0;
  }

  /** Etwas vom Handy angekommen. */
  received() {
    this.lastReceived = this.now();
    this.sentSince = 0;
    this.probeUntil = 0;
  }

  /** Selbst gesendet (Byte). */
  sent(bytes) {
    this.lastSent = this.now();
    this.sentSince += bytes;
  }

  /** Ein Ping ist raus. */
  pinged() {
    this.lastPing = this.now();
  }

  /** Jetzt eine Antwort verlangen: Kommt binnen ms nichts, gilt die Verbindung als tot. */
  probe(ms) {
    const until = this.now() + ms;
    if (!this.probeUntil || until < this.probeUntil) this.probeUntil = until;
  }

  /**
   * 'dead', 'ping' oder null. pingMs: spätestens dann selbst etwas senden; deadMs: so lange darf vom
   * Handy nichts kommen.
   */
  check(pingMs, deadMs) {
    const now = this.now();
    const backlog = (this.sentSince / this.minRate) * 1000;
    if (this.probeUntil && now >= this.probeUntil + backlog) return 'dead';
    if (now - this.lastReceived >= deadMs + backlog) return 'dead';
    if (now - this.lastSent >= pingMs) return 'ping';
    if (now - this.lastReceived >= pingMs && now - this.lastPing >= pingMs) return 'ping';
    return null;
  }
}

/** Eine verschlüsselte Sitzung mit dem Handy: Anfragen mit Antwort und Ereignisse. */
class Session extends EventEmitter {
  /**
   * @param {{timing?: typeof TIMING, now?: () => number}} [options] timing/now nur für Tests
   */
  constructor(socket, reader, ciphers, phoneKey, phoneName, { timing = TIMING, now = Date.now } = {}) {
    super();
    this.socket = socket;
    this.reader = reader;
    this.send_ = ciphers.send;
    this.recv = ciphers.recv;
    this.phoneKey = phoneKey;
    this.phoneName = phoneName;
    /** Anrufe über den Computer: ab 1, wenn das Handy es im Hello meldet (ältere App: 0). */
    this.calls = 0;
    /** Funktionsstufe der App auf dem Handy (phonecompat.js); null = ältere App ohne Angabe. */
    this.api = null;
    /** Hat das Handy die Stufe selbst gemeldet? Dann gilt sie – sonst ist sie erschlossen. */
    this.apiReported = false;
    /** Version der App auf dem Handy, wenn sie sie meldet. */
    this.appVersion = null;
    /** Push-Adresse zum Wecken des Handys (wake.js), wenn es sie meldet. */
    this.push = null;
    this.address = `${socket.remoteAddress}:${socket.remotePort}`;
    this.pending = new Map();
    this.nextId = 1;
    this.closed = false;
    /** Wird der Computer gerade benutzt (Fenster vorn, Anruf)? Dann kurze Lebenszeichen. */
    this.active = false;
    this.timing = timing;
    this.liveness = new Liveness({ now });
    reader.onData = () => this.liveness.received();
    this.ticker = setInterval(() => this.tick(), timing.tick);
    this.ticker.unref?.();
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
    this.liveness.sent(bytes.length);
  }

  trySend(message) {
    try {
      this.send(message);
    } catch {
      // Verbindung schon zu — close() räumt auf.
    }
  }

  /** Fenster vorn oder Anruf: kurze Lebenszeichen, ein verschwundenes Handy fällt schneller auf. */
  setActive(active) {
    this.active = !!active;
  }

  /** Lebt die Verbindung noch? Ping senden; kommt binnen ms nichts zurück, wird getrennt. */
  probe(ms = this.timing.probe) {
    if (this.closed) return;
    this.liveness.probe(ms);
    this.ping();
  }

  ping() {
    this.liveness.pinged();
    this.trySend({ t: 'ping' });
  }

  /** So lange kam nichts mehr vom Handy (ms). */
  silentFor() {
    return this.liveness.now() - this.liveness.lastReceived;
  }

  tick() {
    if (this.closed) return;
    const busy = this.active || this.pending.size > 0;
    const t = this.timing;
    const state = this.liveness.check(busy ? t.pingActive : t.pingIdle, busy ? t.deadActive : t.deadIdle);
    if (state === 'dead') {
      const silent = Math.round(this.silentFor() / 1000);
      const sent = Math.round(this.liveness.sentSince / 1024);
      this.close(linkError('SILENT', `Das Handy antwortet nicht mehr (seit ${silent} s still, ${sent} KiB unbeantwortet gesendet)`));
    } else if (state === 'ping') {
      this.ping();
    }
  }

  /**
   * Anfrage an das Handy, z. B. request('chats'). Liefert die Antwort ohne id/ok. Kann die App auf
   * dem Handy das nicht (zu alt), gibt es den Fehler OUTDATED – gar nicht erst gesendet, wenn die
   * Stufe schon bekannt ist.
   */
  request(t, params = {}, timeoutMs = REQUEST_TIMEOUT_MS) {
    if (this.api != null && requiredLevel(t) > this.api) return Promise.reject(linkError('OUTDATED', 'MeshUp auf dem Handy ist zu alt'));
    const id = this.nextId++;
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(id);
        reject(linkError('NO_RESPONSE', 'Das Handy antwortet nicht'));
      }, timeoutMs);
      this.pending.set(id, { resolve, reject, timer, t });
      try {
        this.send({ ...params, id, t });
      } catch (e) {
        clearTimeout(timer);
        this.pending.delete(id);
        reject(e);
      }
    });
  }

  /**
   * Ältere App ohne Stufe im Hello (1 oder 2): einmal mit einer Anfrage der Stufe 2 nachsehen –
   * die Suche ohne Text kostet auf dem Handy nichts.
   */
  async detectApi() {
    if (this.api != null) return this.api;
    try {
      await this.request('search', { query: '' }, 10000);
      if (this.api == null) {
        this.api = 2;
        this.emit('api', this.api);
      }
    } catch {
      // OUTDATED hat die Stufe schon gesetzt (markOutdated); sonst bleibt sie unbekannt.
    }
    return this.api;
  }

  /**
   * Das Handy kennt die Anfrage t nicht: Seine Stufe liegt darunter. Eine selbst gemeldete Stufe bleibt –
   * dann ging es um etwas innerhalb der Anfrage (z. B. eine neue Gruppenaktion).
   */
  markOutdated(t) {
    const below = requiredLevel(t) - 1;
    if (below < 1 || this.apiReported) return;
    const api = this.api == null ? below : Math.min(this.api, below);
    if (api === this.api) return;
    this.api = api;
    this.emit('api', api);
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
    // Das Handy hat diesen Computer abgemeldet (ab Stufe 4, sonst merkt er es erst beim nächsten Versuch).
    if (m.t === 'unlinked') return this.emit('unlinked');
    if (m.t === 'push') return this.updatePush(m.push);
    if (typeof m.id === 'number' && this.pending.has(m.id)) {
      const p = this.pending.get(m.id);
      this.pending.delete(m.id);
      clearTimeout(p.timer);
      const { id, ok, error, code, ...result } = m;
      if (ok) {
        p.resolve(result);
      } else if (isUnknownRequest(code, error)) {
        // Statt „Unbekannte Anfrage“: Die App auf dem Handy ist zu alt dafür.
        this.markOutdated(p.t);
        p.reject(linkError('OUTDATED', error || 'Unbekannte Anfrage'));
      } else if (error) {
        // Ab Stufe 4 mit Code; bekannte Codes übersetzt main.js, sonst bleibt der Text vom Handy.
        p.reject(Object.assign(new Error(error), typeof code === 'string' ? { code } : {}));
      } else {
        p.reject(linkError('PHONE_ERROR', 'Fehler auf dem Handy'));
      }
    }
    return undefined;
  }

  /**
   * Neue Push-Adresse des Handys (ab Stufe 8, null = Push aus): übernehmen, melden ('push' – der Server speichert sie
   * für Weckrufe auch ohne Verbindung) und erst danach bestätigen.
   */
  updatePush(push) {
    this.push = typeof push === 'string' && push ? push.slice(0, 512) : null;
    this.emit('push', this.push);
    this.trySend({ t: 'pushOk', push: this.push });
  }

  close(error) {
    if (this.closed) return;
    this.closed = true;
    clearInterval(this.ticker);
    for (const p of this.pending.values()) {
      clearTimeout(p.timer);
      p.reject(linkError('DISCONNECTED', 'Verbindung zum Handy getrennt'));
    }
    this.pending.clear();
    this.socket.destroy();
    this.emit('close', error);
  }
}

/** Hello des Handys (dritte Handshake-Nachricht); kaputtes JSON gilt als leer. */
function parseHello(bytes) {
  try {
    const hello = JSON.parse(bytes.toString('utf8') || '{}');
    return hello && typeof hello === 'object' ? hello : {};
  } catch {
    return {};
  }
}

/**
 * Absage verschlüsselt mitteilen und die Verbindung ordentlich beenden – das Handy liest sie, bevor
 * es das Ende sieht. Wartet, bis es zugemacht hat (höchstens REJECT_LINGER_MS).
 */
function sendRejection(socket, cipher, reason) {
  return new Promise((resolve) => {
    const body = Buffer.from(JSON.stringify({ t: 'rejected', reason }), 'utf8');
    const plain = Buffer.concat([Buffer.from([1]), body]);
    const timer = setTimeout(() => {
      socket.destroy();
      resolve();
    }, REJECT_LINGER_MS);
    timer.unref?.();
    socket.once('close', () => {
      clearTimeout(timer);
      resolve();
    });
    socket.end(frame(cipher.encryptWithAd(EMPTY, plain)));
  });
}

/**
 * Lauscht auf Verbindungen vom Handy. Ereignisse: 'session' (neue Sitzung), 'paired'
 * (neues Handy gekoppelt), 'pairing' (neuer QR-Code), 'closed' (Sitzung beendet), 'rejected'
 * (Verbindung abgewiesen; bei einem Handy mit gültigem Handshake mit code 'REJECTED', reason und
 * phone {key, name}), 'unlinked' (das Handy hat diesen Computer abgemeldet), 'push' (neue Push-Adresse
 * während der Verbindung, schon gespeichert).
 */
class DesktopServer extends EventEmitter {
  /**
   * @param {{identity: import('./noise').KeyPair, store: import('./store').Store, name: string,
   *          port?: number, extraAddresses?: string[], appVersion?: string, timing?: typeof TIMING}} options
   */
  constructor({ identity, store, name, port = DEFAULT_PORT, extraAddresses = [], appVersion = null, timing = TIMING }) {
    super();
    this.identity = identity;
    this.store = store;
    this.name = name;
    this.preferredPort = port;
    this.extraAddresses = extraAddresses;
    this.appVersion = appVersion;
    this.timing = timing;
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
    const info = { name: this.name, app: 'MeshUp Desktop', version: 1, api: API_LEVEL, appVersion: this.appVersion };
    socket.write(frame(hs.writeMessage(Buffer.from(JSON.stringify(info)))));
    const hello = parseHello(hs.readMessage(await reader.readFrame()));
    const phoneKey = hs.remoteStaticKey.toString('hex');
    // Ohne Namen zeigt die Oberfläche „dein Handy“ bzw. „your phone“.
    const phoneName = String(hello.name || '').slice(0, 64);

    let paired = false;
    let refusal = null;
    if (typeof hello.secret === 'string') {
      const given = Buffer.from(hello.secret, 'base64url');
      const valid = given.length === this.secret.length && crypto.timingSafeEqual(given, this.secret) && Date.now() < this.secretExpires;
      if (valid) paired = true;
      else refusal = { reason: 'pairing-expired', message: 'Kopplungsgeheimnis ungültig oder abgelaufen' };
    } else if (this.store.phone?.key !== phoneKey) {
      refusal = { reason: this.store.phone ? 'unknown-phone' : 'not-paired', message: 'Unbekanntes Handy' };
    }

    socket.removeAllListeners('timeout');
    socket.setTimeout(0);
    const ciphers = hs.split();
    if (refusal) {
      await sendRejection(socket, ciphers.send, refusal.reason);
      throw Object.assign(new Error(refusal.message), { code: 'REJECTED', reason: refusal.reason, phone: { key: phoneKey, name: phoneName } });
    }

    const session = new Session(socket, reader, ciphers, phoneKey, phoneName, { timing: this.timing });
    session.calls = Math.max(0, Math.floor(Number(hello.calls) || 0));
    session.api = levelOf(hello);
    session.apiReported = Number.isInteger(hello.api) && hello.api >= 1;
    session.appVersion = typeof hello.appVersion === 'string' && hello.appVersion ? hello.appVersion.slice(0, 32) : null;
    session.push = typeof hello.push === 'string' ? hello.push.slice(0, 512) : null;
    const details = { push: session.push, appVersion: session.appVersion };
    if (paired) {
      this.store.setPhone({ key: phoneKey, name: phoneName, pairedAt: Date.now(), lastSeen: Date.now(), ...details });
      this.rotateSecret(); // Ein QR-Code koppelt genau ein Handy.
      this.emit('paired', session);
    } else {
      this.store.touchPhone(phoneName, details);
    }
    const previous = this.session;
    this.session = session;
    previous?.close();
    session.on('close', (error) => {
      if (this.session === session) this.session = null;
      this.emit('closed', session, error);
    });
    // Neue Push-Adresse während der Verbindung: gleich speichern, damit Weckrufe nach einem Verlust sie nehmen.
    session.on('push', (push) => {
      if (this.store.phone?.key === session.phoneKey) this.store.setPhone({ ...this.store.phone, push });
      this.emit('push', session);
    });
    session.once('unlinked', () => {
      if (this.store.phone?.key !== session.phoneKey) return;
      this.unlink();
      this.emit('unlinked', session);
    });
    // Gleich ein Lebenszeichen: Das Handy weiß damit sofort, dass es angenommen ist.
    session.ping();
    this.emit('session', session);
  }

  /** Handy abmelden: Verbindung trennen und vergessen. */
  unlink() {
    this.store.clearPhone();
    this.session?.close();
    this.rotateSecret();
  }
}

module.exports = { DesktopServer, Session, Liveness, Reader, frame, discoveryId, linkError, MAGIC, PROLOGUE, DEFAULT_PORT, TIMING };
