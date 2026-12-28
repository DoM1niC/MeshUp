'use strict';

/**
 * Verbindung zum Handy – der Teil, den MeshUp am Computer (Node/Electron, src/main/link.js) und MeshUp im
 * Browser (src/web) teilen. Wie die Bytes herkommen, ist hier egal: Ein „Socket“ ist alles mit
 * on/once/off('data'|'end'|'close'|'error'), write, end, destroy – ein net.Socket im lokalen Netz oder ein
 * Tunnel über den Mesh-Node (WebSocket im Browser, relay.js). Ablauf wie in DesktopLink.kt:
 *
 *   „MSHD“ 0x01 · Noise_XX (Prolog „MeshUp-desktop/1“), jede Noise-Nachricht als u16-Länge + Bytes.
 *   Nachricht 2 trägt {name, app, version, api, appVersion, kind?}, Nachricht 3 vom Handy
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
 * Adresse nur im Hello. Kann dieser Computer eine Adresse gar nicht wecken (Browser: Rechner beim Mesh-Node nicht
 * freigegeben), bestätigt er {t: 'pushOk', push: null} – das Handy hält die Verbindung dann wie ohne Push.
 *
 * Meldet man am Computer das Handy ab, während es verbunden ist, bekommt es vorher {t: 'unlinked'} – ein Handy ab
 * Stufe 9 vergisst den Computer dann ebenfalls (wie umgekehrt), ältere übergehen die Nachricht.
 *
 * Lebenszeichen: Es zählt nur, was vom Handy ankommt (siehe Liveness) – Node rechnet beim
 * Socket-Timeout auch das eigene Schreiben mit, die eigenen Pings hielten ein verstummtes Handy
 * sonst ewig „verbunden“.
 */
const bytes = require('./bytes');
const { Emitter } = require('./emitter');
const { HandshakeState, EMPTY, sha256 } = require('./noise');
const { API_LEVEL, levelOf, requiredLevel, isUnknownRequest } = require('../renderer/phonecompat');

const MAGIC = bytes.wrap(Uint8Array.of(0x4d, 0x53, 0x48, 0x44, 0x01)); // „MSHD“ 1
const PROLOGUE = bytes.utf8('MeshUp-desktop/1');
const CHUNK = 60000;
const MAX_MESSAGE = 16 * 1024 * 1024;
const HANDSHAKE_TIMEOUT_MS = 10000;
const REQUEST_TIMEOUT_MS = 20000;
const SECRET_LIFETIME_MS = 10 * 60 * 1000;
/** Nach der Absage bzw. dem Abmelden so lange auf das Schließen durch das Handy warten. */
const REJECT_LINGER_MS = 2000;
/**
 * Bis das Handy angenommen ist, kann sich jeder im lokalen Netz verbinden: Höchstens so viel Ungelesenes (Byte) wartet je
 * Verbindung – ein Handshake ist kaum 130 KB groß, dahinter kommen nur die ersten Ereignisse des Handys – und höchstens so
 * viele Handshakes laufen zugleich. Vorher ließ sich der Speicher bis zum Zeitlimit mit beliebig vielen Daten füllen.
 */
const HANDSHAKE_BUFFER = 4 * 1024 * 1024;
const MAX_HANDSHAKES = 16;
/** Was ein wartendes Stück außer seinen Bytes etwa kostet – viele winzige Stücke zählen damit mit. */
const CHUNK_OVERHEAD = 256;
/** Rechnet mit mindestens so viel Durchsatz (Byte/s), wenn eigene große Sendungen unterwegs sind. */
const MIN_RATE = 32 * 1024;

/**
 * Zeiten der Lebenszeichen in ms. Aktiv (Fenster im Vordergrund, Anruf, offene Anfragen): spätestens
 * alle 10 s selbst etwas senden, nach 20 s ohne alles vom Handy gilt es als weg; sonst 25 s und 45 s.
 * probe: nach dem Aufwachen oder bei Nutzung nach langer Stille – Antwort binnen 6 s.
 */
const TIMING = Object.freeze({ pingActive: 10000, pingIdle: 25000, deadActive: 20000, deadIdle: 45000, probe: 6000, tick: 1000 });
/**
 * Kam die Prüfung so viel später als geplant, lief die Uhr hier nicht richtig: Browser drosseln Zeitgeber eines Tabs im
 * Hintergrund (nach einigen Minuten auf einen je Minute), und ein Rechner im Ruhezustand hält sie ganz an. Die Stille seit
 * dem letzten Lebenszeichen sagt dann nichts – in der Zeit ging auch kein eigener Ping hinaus. Statt zu trennen, wird
 * nachgefragt; erst wenn darauf bis zur nächsten Prüfung nichts kam, ist das Handy weg.
 */
const LATE_TICK_MS = 5000;

/** Zeitgeber, der den Prozess nicht wach hält (Node); im Browser ein gewöhnlicher. */
function unref(timer) {
  timer?.unref?.();
  return timer;
}

/**
 * Liest genau n Byte aus einem Socket (wartet, bis genug da ist). Empfangenes liegt als Liste von Stücken vor, head zeigt
 * aufs erste noch nicht ganz gelesene, offset in dieses hinein: Gelesen wird nur, was gebraucht wird. Vorher fügte jedes
 * read alle wartenden Stücke zusammen und kopierte den Rest – bei großem Rückstau (Datei-Stücke vom Handy) je Nachricht
 * einmal alles.
 */
class Reader {
  /** limit: höchstens so viel darf ungelesen warten (Byte), darüber geht die Verbindung zu – bis lift(). */
  constructor(socket, limit = Infinity) {
    this.limit = limit;
    this.chunks = [];
    this.head = 0;
    this.offset = 0;
    this.length = 0;
    this.waiter = null;
    this.error = null;
    this.ended = false;
    /** Wird bei jedem empfangenen Stück Daten aufgerufen (Lebenszeichen). */
    this.onData = null;
    /** Nichts mehr aufheben (discard) – es liest niemand mehr. */
    this.closed = false;
    this.listener = (d) => {
      if (this.closed) return;
      this.chunks.push(d);
      this.length += d.length;
      if (this.length + this.chunks.length * CHUNK_OVERHEAD > this.limit) {
        this.discard();
        this.error = new Error('Zu viele Daten vor der Anmeldung');
        socket.destroy();
      }
      this.onData?.(d.length);
      this.wake();
    };
    socket.on('data', this.listener);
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

  /** Das Handy ist angenommen: Ab jetzt darf beliebig viel warten (Dateien kommen in großen Stücken). */
  lift() {
    this.limit = Infinity;
  }

  /** Abgewiesen bzw. zu viel: Wartendes verwerfen und nichts mehr aufheben. */
  discard() {
    this.closed = true;
    this.chunks = [];
    this.head = 0;
    this.offset = 0;
    this.length = 0;
  }

  async read(n) {
    while (this.length < n) {
      if (this.error) throw this.error;
      if (this.ended) throw new Error('Verbindung geschlossen');
      await new Promise((resolve) => {
        this.waiter = resolve;
      });
    }
    const out = bytes.alloc(n);
    let filled = 0;
    while (filled < n) {
      const chunk = this.chunks[this.head];
      const take = Math.min(chunk.length - this.offset, n - filled);
      out.set(chunk.subarray(this.offset, this.offset + take), filled);
      filled += take;
      this.offset += take;
      if (this.offset === chunk.length) {
        this.chunks[this.head++] = null;
        this.offset = 0;
      }
    }
    this.length -= n;
    // Gelesene Stücke ab und zu vorn abschneiden (nicht bei jedem read – das wäre wieder eine Kopie der Liste).
    if (this.head === this.chunks.length) {
      this.chunks = [];
      this.head = 0;
    } else if (this.head > 64 && this.head * 2 > this.chunks.length) {
      this.chunks = this.chunks.slice(this.head);
      this.head = 0;
    }
    return out;
  }

  async readFrame() {
    const len = bytes.readU16(await this.read(2));
    if (len === 0) throw new Error('Leere Nachricht');
    return this.read(len);
  }
}

function frame(data) {
  const out = bytes.alloc(2 + data.length);
  out[0] = data.length >> 8;
  out[1] = data.length & 0xff;
  out.set(data, 2);
  return out;
}

/**
 * Fehler einer Anfrage mit festem Code (NOT_CONNECTED, TOO_LARGE, NO_RESPONSE, PHONE_ERROR,
 * DISCONNECTED, SILENT, OUTDATED). Die Oberfläche zeigt dafür einen Text in ihrer Sprache an.
 */
function linkError(code, message) {
  return Object.assign(new Error(message), { code });
}

/** Kennung im mDNS-Eintrag: SHA-256 des öffentlichen Schlüssels, erste 16 Hex-Zeichen. */
function discoveryId(publicKey) {
  return bytes.hex(sha256(publicKey)).slice(0, 16);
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
  sent(count) {
    this.lastSent = this.now();
    this.sentSince += count;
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
class Session extends Emitter {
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
    /** Kann dieser Computer die Adresse wecken? (LinkEndpoint.canWake; sonst Bestätigung mit null) */
    this.canWake = () => true;
    this.address = socket.label || `${socket.remoteAddress}:${socket.remotePort}`;
    this.pending = new Map();
    this.nextId = 1;
    this.closed = false;
    /** Wird der Computer gerade benutzt (Fenster vorn, Anruf)? Dann kurze Lebenszeichen. */
    this.active = false;
    this.timing = timing;
    this.liveness = new Liveness({ now });
    reader.onData = () => this.liveness.received();
    this.lastTick = now();
    this.ticker = unref(setInterval(() => this.tick(), timing.tick));
    socket.on('close', () => this.close());
    this.loop().catch((e) => this.close(e));
  }

  send(message) {
    if (this.closed) throw linkError('NOT_CONNECTED', 'Nicht verbunden');
    const data = bytes.utf8(JSON.stringify(message));
    if (data.length > MAX_MESSAGE) throw linkError('TOO_LARGE', 'Nachricht zu groß');
    let offset = 0;
    do {
      const n = Math.min(CHUNK, data.length - offset);
      const last = offset + n >= data.length;
      const plain = bytes.alloc(1 + n);
      plain[0] = last ? 1 : 0;
      plain.set(data.subarray(offset, offset + n), 1);
      this.socket.write(frame(this.send_.encryptWithAd(EMPTY, plain)));
      offset += n;
    } while (offset < data.length);
    this.liveness.sent(data.length);
  }

  trySend(message) {
    try {
      this.send(message);
    } catch {
      // Verbindung schon zu — close() räumt auf.
    }
  }

  /** Wie viele Bytes noch auf der Leitung zum Handy warten (Anrufe verwerfen dann Bilder). */
  get backlog() {
    return Number(this.socket.writableLength) || 0;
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
    const now = this.liveness.now();
    const late = now - this.lastTick >= this.timing.tick + LATE_TICK_MS;
    this.lastTick = now;
    // Verspätet (gedrosselter Tab, Ruhezustand): nachfragen statt nach der Stille zu urteilen – außer eine frühere
    // Nachfrage blieb schon unbeantwortet (dann entscheidet check unten).
    if (late && !this.liveness.probeUntil) {
      this.probe();
      return;
    }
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
      this.dispatch(JSON.parse(bytes.text(bytes.concat(parts))));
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
        // Ab Stufe 4 mit Code; bekannte Codes übersetzt die Oberfläche, sonst bleibt der Text vom Handy.
        p.reject(Object.assign(new Error(error), typeof code === 'string' ? { code } : {}));
      } else {
        p.reject(linkError('PHONE_ERROR', 'Fehler auf dem Handy'));
      }
    }
    return undefined;
  }

  /**
   * Neue Push-Adresse des Handys (ab Stufe 8, null = Push aus): übernehmen, melden ('push' – der Server speichert sie
   * für Weckrufe auch ohne Verbindung) und erst danach bestätigen – mit null, wenn dieser Computer sie nicht wecken kann.
   */
  updatePush(push) {
    this.push = typeof push === 'string' && push ? push.slice(0, 512) : null;
    this.emit('push', this.push);
    this.trySend({ t: 'pushOk', push: this.push && this.canWake(this.push) ? this.push : null });
  }

  /** Letzte Nachricht senden und ordentlich beenden – sie kommt noch an, bevor die Verbindung zugeht. */
  finish(message) {
    if (this.closed) return;
    this.trySend(message);
    try {
      this.socket.end();
    } catch {
      // schon zu
    }
    unref(setTimeout(() => this.close(), REJECT_LINGER_MS));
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
function parseHello(data) {
  try {
    const hello = JSON.parse(bytes.text(data) || '{}');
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
    const body = bytes.utf8(JSON.stringify({ t: 'rejected', reason }));
    const plain = bytes.concat([Uint8Array.of(1), body]);
    const timer = unref(
      setTimeout(() => {
        socket.destroy();
        resolve();
      }, REJECT_LINGER_MS),
    );
    socket.once('close', () => {
      clearTimeout(timer);
      resolve();
    });
    socket.end(frame(cipher.encryptWithAd(EMPTY, plain)));
  });
}

/**
 * Gegenstelle für das Handy: Kopplungsgeheimnis, Handshake, Annahme bzw. Absage, die aktuelle Sitzung.
 * Woher die Verbindungen kommen, entscheiden die Unterklassen (DesktopServer: TCP im lokalen Netz; im Browser:
 * Tunnel über den Mesh-Node). Ereignisse: 'session' (neue Sitzung), 'paired' (neues Handy gekoppelt), 'pairing'
 * (neuer QR-Code), 'closed' (Sitzung beendet), 'rejected' (Verbindung abgewiesen; bei einem Handy mit gültigem
 * Handshake mit code 'REJECTED', reason und phone {key, name}), 'unlinked' (das Handy hat diesen Computer
 * abgemeldet), 'push' (neue Push-Adresse während der Verbindung, schon gespeichert).
 *
 * store: {phone, setPhone(phone), touchPhone(name, details), clearPhone()} – phone = {key, name, pairedAt,
 * lastSeen, push, appVersion} oder null.
 */
class LinkEndpoint extends Emitter {
  /**
   * @param {{identity: import('./noise').KeyPair, store: object, name: string, appVersion?: string|null,
   *          timing?: typeof TIMING, kind?: string|null, relay?: string|null, canWake?: (push: string) => boolean}} options
   *   kind: Art im Handshake (z. B. 'browser', ältere Handys übergehen sie); relay: über welchen Mesh-Node dieser
   *   Computer erreichbar ist (steht dann als r=1 im QR-Code); canWake: kann er diese Push-Adresse wecken?
   */
  constructor({ identity, store, name, appVersion = null, timing = TIMING, kind = null, relay = null, canWake = () => true }) {
    super();
    this.identity = identity;
    this.store = store;
    this.name = name;
    this.appVersion = appVersion;
    this.timing = timing;
    this.kind = kind;
    this.relay = relay;
    this.canWake = canWake;
    this.session = null;
    this.secret = null;
    this.secretExpires = 0;
    this.rotateTimer = null;
    /** Verbindungen, die noch nicht angenommen sind (die älteste zuerst). */
    this.handshakes = new Set();
  }

  get discoveryId() {
    return discoveryId(this.identity.publicKey);
  }

  stop() {
    clearTimeout(this.rotateTimer);
    this.session?.close();
  }

  /** Neues Kopplungsgeheimnis — gilt zehn Minuten oder bis zur nächsten Kopplung. */
  rotateSecret() {
    this.secret = bytes.random(16);
    this.secretExpires = Date.now() + SECRET_LIFETIME_MS;
    clearTimeout(this.rotateTimer);
    this.rotateTimer = unref(setTimeout(() => this.rotateSecret(), SECRET_LIFETIME_MS));
    this.emit('pairing', this.pairing());
  }

  /** Adressen im lokalen Netz für den QR-Code (DesktopServer); im Browser keine. */
  addresses() {
    return [];
  }

  /**
   * Inhalt des QR-Codes: meshup://link?k=…&s=…&a=…&r=1&n=…&v=1 – a: Adressen im lokalen Netz, r=1: auch über den
   * Mesh-Node erreichbar (Handy ab Stufe 9; ältere brauchen a und übergehen r).
   */
  pairing() {
    const addresses = this.addresses();
    const params = {
      k: bytes.base64url(this.identity.publicKey),
      s: bytes.base64url(this.secret),
      ...(addresses.length ? { a: addresses.join(',') } : {}),
      ...(this.relay ? { r: '1' } : {}),
      n: this.name,
      v: '1',
    };
    // encodeURIComponent statt URLSearchParams: kein „+“ für Leerzeichen, das liest jeder Parser gleich.
    const query = Object.entries(params).map(([k, v]) => `${k}=${encodeURIComponent(v)}`).join('&');
    return { uri: `meshup://link?${query}`, expires: this.secretExpires, addresses, relay: this.relay };
  }

  /**
   * Neue Verbindung vom Handy annehmen (oder abweisen). Wirft bei Fehlern; der Aufrufer schließt dann den Socket
   * und meldet 'rejected'.
   */
  async accept(socket) {
    this.handshakes.add(socket);
    if (this.handshakes.size > MAX_HANDSHAKES) this.shedHandshake();
    try {
      await this.establish(socket);
    } finally {
      this.handshakes.delete(socket);
    }
  }

  /**
   * Zu viele Handshakes zugleich: Der älteste von der Adresse, von der gerade die meisten kommen, geht zu – wer den
   * Computer mit Verbindungen überhäuft, verdrängt so sich selbst und nicht das Handy.
   */
  shedHandshake() {
    const from = (s) => s.remoteAddress || s.label || '';
    const counts = new Map();
    for (const s of this.handshakes) counts.set(from(s), (counts.get(from(s)) || 0) + 1);
    const most = Math.max(...counts.values());
    for (const s of this.handshakes) {
      if (counts.get(from(s)) !== most) continue;
      this.handshakes.delete(s);
      s.destroy(new Error('Zu viele Verbindungen ohne Anmeldung'));
      return;
    }
  }

  async establish(socket) {
    socket.setNoDelay?.(true);
    const timer = setTimeout(() => socket.destroy(new Error('Handshake dauert zu lange')), HANDSHAKE_TIMEOUT_MS);
    unref(timer);
    let hello;
    let hs;
    const reader = new Reader(socket, HANDSHAKE_BUFFER);
    try {
      const magic = await reader.read(MAGIC.length);
      if (!bytes.equal(magic, MAGIC)) throw new Error('Kein MeshUp-Handy');
      hs = new HandshakeState({ initiator: false, prologue: PROLOGUE, s: this.identity });
      await hs.readMessageAsync(await reader.readFrame());
      const info = { name: this.name, app: 'MeshUp Desktop', version: 1, api: API_LEVEL, appVersion: this.appVersion, ...(this.kind ? { kind: this.kind } : {}) };
      socket.write(frame(await hs.writeMessageAsync(bytes.utf8(JSON.stringify(info)))));
      hello = parseHello(await hs.readMessageAsync(await reader.readFrame()));
    } finally {
      clearTimeout(timer);
    }
    const phoneKey = bytes.hex(hs.remoteStaticKey);
    // Ohne Namen zeigt die Oberfläche „dein Handy“ bzw. „your phone“.
    const phoneName = String(hello.name || '').slice(0, 64);

    let paired = false;
    let refusal = null;
    if (typeof hello.secret === 'string') {
      let given = null;
      try {
        given = bytes.fromBase64(hello.secret);
      } catch {
        given = null;
      }
      const valid = !!this.secret && bytes.equal(given, this.secret) && Date.now() < this.secretExpires;
      if (valid) paired = true;
      else refusal = { reason: 'pairing-expired', message: 'Kopplungsgeheimnis ungültig oder abgelaufen' };
    } else if (this.store.phone?.key !== phoneKey) {
      refusal = { reason: this.store.phone ? 'unknown-phone' : 'not-paired', message: 'Unbekanntes Handy' };
    }

    const ciphers = hs.split();
    if (refusal) {
      reader.discard();
      await sendRejection(socket, ciphers.send, refusal.reason);
      throw Object.assign(new Error(refusal.message), { code: 'REJECTED', reason: refusal.reason, phone: { key: phoneKey, name: phoneName } });
    }

    reader.lift();
    const session = new Session(socket, reader, ciphers, phoneKey, phoneName, { timing: this.timing });
    session.canWake = (push) => this.canWake(push);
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
    // Die Adresse aus dem Hello kann dieser Computer nicht wecken (Browser): Das Handy soll sich nicht darauf verlassen.
    if (session.push && !this.canWake(session.push) && (session.api ?? 0) >= 8) session.trySend({ t: 'pushOk', push: null });
    this.emit('session', session);
  }

  /**
   * Handy abmelden: vergessen und Verbindung trennen. notify: Ist es gerade verbunden, erfährt es das
   * ({t: 'unlinked'}, ab Stufe 9 vergisst es diesen Computer dann auch).
   */
  unlink({ notify = false } = {}) {
    const session = this.session;
    this.store.clearPhone();
    if (session && notify) session.finish({ t: 'unlinked' });
    else session?.close();
    this.rotateSecret();
  }
}

module.exports = {
  LinkEndpoint,
  Session,
  Liveness,
  Reader,
  frame,
  discoveryId,
  linkError,
  parseHello,
  sendRejection,
  MAGIC,
  PROLOGUE,
  TIMING,
  CHUNK,
  MAX_MESSAGE,
  SECRET_LIFETIME_MS,
  HANDSHAKE_BUFFER,
  MAX_HANDSHAKES,
};
