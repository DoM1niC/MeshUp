'use strict';

/**
 * Weiche für Anrufe über eine Bridge (Stufe 3, „Bridge in der Mitte“, docs/call-link.md): Die Bridge spricht selbst das
 * MeshUp-Anrufprotokoll (CallSignal, CALL_AUDIO); das Gateway reicht die Frames zwischen den Geräten des Besitzers und der
 * Bridge durch – je Bridge über einen eigenen Call-Link (calllink.js) – und kümmert sich um das, was nur es kann:
 *
 *  - **Routing** (mehrere Bridges): Ein Signal eines Geräts geht an die Bridge seines Netz-Chats (net.chatId,
 *    bridges.forChat); die Chat-ID wird dabei in die der Bridge übersetzt (outChat) und zurück (aliases), nur dann wird das
 *    Signal neu kodiert – sonst geht es byte-genau durch. Signale ohne net (ACCEPT, END, RESUME der App) folgen der
 *    Zuordnung (Gerät, callId) → Bridge, die das erste Signal mit net bzw. das erste Signal der Bridge angelegt hat. Sie
 *    bleibt nach END/REJECT (höchstens 1000): Späte Signale zu beendeten Anrufen beantwortet die Bridge selbst. Ton (AUD)
 *    folgt „Gerät telefoniert mit Bridge X“ aus dem CTL media der Bridge (sie schaltet es schon beim ACCEPT ein).
 *  - **Nur Besitzergeräte** (owner.js) und nur Geräte, die im Hello das Bit FEATURE_NET_CALLS (64) nennen. Ältere Apps
 *    bekommen nichts; rufen sie den Kontakt der Bridge an, lehnt das Gateway gleich ab (REJECT REASON_DECLINED) statt sie
 *    45 s ins Leere klingeln zu lassen.
 *  - **Ersatz-Ablehnung**, wenn keine passende Bridge mit Call-Link da ist: OFFER → REJECT (Bit 64 und Netz-Chat:
 *    REASON_NET_UNAVAILABLE, sonst REASON_DECLINED), RESUME → END, alles andere wird überlesen.
 *  - **Geräte-Feed** (CTL devices/dev): nach dem hello alle Geräte, danach jede Änderung (verbunden, Fähigkeiten, Weckbar,
 *    Name, entfernt) – die Bridge klingelt damit nur Geräte an, die es können, und weiß, wen sie wecken lassen muss.
 *  - **Wecken** (CTL wake): dringender Weckruf (waker.js: 5 s Sperre, TTL 30) und Tunnel sofort (peers.urgentTunnel).
 *  - **Echtzeitbetrieb** (CTL media on/off): Solange ein Gerät telefoniert, hält das Gateway Massenverkehr zu ihm zurück
 *    (pace: kleine Umschläge gedrosselt, große bis zum Ende; FILE_REQUEST zurückgestellt), speichert seltener und misst die
 *    Verzögerung der Ereignisschleife (Log, Status, CTL stat).
 */
const { EventEmitter } = require('node:events');
const { monitorEventLoopDelay } = require('node:perf_hooks');
const payload = require('../mesh/payload');
const { FrameType } = require('../mesh/securelink');
const { FEATURE_NET_CALLS } = require('./owner');
const { CallLink, Kind } = require('./calllink');

/**
 * Bild an ein Gerät (CALL_VIDEO): ab so viel Ungeschriebenem im Socket verwerfen. Größer als beim Ton (4,6 KiB), damit
 * ein Schlüsselbild in mehreren Fragmenten nicht mittendrin abreißt; die App fordert bei einer Lücke ein neues an.
 */
const VIDEO_REALTIME_MAX = 96 * 1024;

/**
 * CallSignal-Typen und -Gründe (Payload.kt; 4–6 neu mit Stufe 3). VIDEO_* (Wechsel zu Video mitten im Anruf, Feld upgrade)
 * reicht das Gateway wie jedes Signal durch – ohne Netz-Chat über die Zuordnung (Gerät, Anruf); ohne Bridge überliest es sie.
 */
const Type = { OFFER: 1, RINGING: 2, ACCEPT: 3, REJECT: 4, END: 5, KEYFRAME: 8, RESUME: 10, VIDEO_REQUEST: 16, VIDEO_ACCEPT: 17, VIDEO_DECLINE: 18 };
const Reason = { DECLINED: 0, BUSY: 1, ELSEWHERE: 2, DECLINED_ELSEWHERE: 3, NET_FAILED: 4, NET_UNAVAILABLE: 5, NO_ANSWER: 6 };

/** So viele Zuordnungen (Gerät, Anruf) → Bridge merkt sich das Gateway (nur im Speicher). */
const ROUTES_MAX = 1000;
const TICK_MS = 1000;
/** Geräte-Feed: Änderungen, die nicht über Verbindungen kommen (Hülle, Push-Adresse), spätestens so schnell. */
const DEV_SYNC_MS = 2000;
/** Zähler an die Bridge (CTL stat) und Messung der Ereignisschleife, solange ein Gerät telefoniert. */
const STAT_MS = 5000;
/** Kommt so lange kein Ton (in keiner Richtung), endet der Echtzeitbetrieb – falls die Bridge media off nie schickt. */
const MEDIA_STALE_MS = 90000;
/** Massenverkehr zu einem telefonierenden Gerät: höchstens so schnell, nur bei fast leerem Socket, Großes erst danach. */
const BULK_RATE = 32 * 1024;
const BULK_BURST = 8 * 1024;
const BULK_WRITABLE_MAX = 2 * 1024;
const BULK_HOLD_OVER = 64 * 1024;
const BULK_POLL_MS = 20;
/** FILE_REQUEST während eines Anrufs höchstens so lange aufheben (die App fragt nach 20 s ohnehin erneut). */
const FILE_DEFER_MS = 30000;
/** Ereignisschleife: Stockungen ab so viel ins Log, Zusammenfassung so oft. */
const LAG_WARN_MS = 50;
const LAG_SUMMARY_MS = 60000;

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

function keyHex(k) {
  if (Buffer.isBuffer(k) && k.length === 32) return k.toString('hex');
  if (typeof k === 'string' && /^[0-9a-f]{64}$/.test(k)) return k;
  return null;
}

const ms = (ns) => Math.round((ns / 1e6) * 10) / 10;

class NetCallSwitch extends EventEmitter {
  /**
   * @param {object} gw Gateway (owner, peers, waker, bridges, identity, log)
   * @param {{client?: string, callSocketFor: (conn) => string, linkOptions?: object}} o
   *   callSocketFor: „auto“, „off“ oder ein Pfad je Bridge (--call-socket); linkOptions: an CallLink (Tests).
   */
  constructor(gw, { client = 'meshup-gateway', callSocketFor = () => 'auto', linkOptions = {} } = {}) {
    super();
    this.gw = gw;
    this.client = client;
    this.callSocketFor = callSocketFor;
    this.linkOptions = linkOptions;
    /** Bridge-Name → {conn, link, path, known: Map(Gerät → Stand) | null}. */
    this.links = new Map();
    /** `${Gerät}\0${callId}` → Bridge-Name. */
    this.routes = new Map();
    /** Gerät → laufender Echtzeitbetrieb {bridge, callId, since, lastAudio, sent, dropped, recv, droppedBridge, queuedMax}. */
    this.calls = new Map();
    /** Gerät → {tokens, at} (Drosselung des Massenverkehrs). */
    this.pacers = new Map();
    /** Gerät → Map(Anfrage hex → {body, at}) zurückgestellter FILE_REQUEST. */
    this.deferred = new Map();
    /** Gerät → Name aus dem letzten Hello. */
    this.names = new Map();
    this.loop = null;
    this.lag = null;
    this.lagSummaryAt = 0;
    this.timer = null;
    this.ticks = 0;
    this.counts = { fromDevice: 0, toDevice: 0, toBridge: 0, fromBridge: 0, fallback: 0, notCapable: 0, notConnected: 0, bad: 0, audioNoCall: 0, wakes: 0 };
  }

  // ---------------------------------------------------------------- Call-Links je Bridge

  /** Pfad des Call-Links einer Bridge: aus ihrem hello (calls.socket) bzw. --call-socket; null = keiner. */
  desiredPath(conn) {
    const calls = conn.link?.calls;
    if (!calls) return null;
    const cfg = this.callSocketFor(conn) || 'auto';
    if (cfg === 'off') return null;
    return cfg === 'auto' ? calls.socket : cfg;
  }

  /**
   * Eine Bridge hat (wieder) hello gesagt: Call-Link starten, wenn sie Anrufe anbietet (calls im hello, call.v2), stoppen,
   * wenn nicht mehr, neu starten, wenn sich der Pfad änderte. Fällt nur der Bridge-Link weg, bleibt der Call-Link (laufende
   * Anrufe gehen weiter, solange die Bridge ihn hält).
   */
  onBridge(conn) {
    const want = this.desiredPath(conn);
    const cur = this.links.get(conn.name);
    if (cur && cur.path === want) return;
    if (cur) {
      cur.link.removeAllListeners();
      cur.link.stop();
      this.linkDown(cur);
      this.links.delete(conn.name);
    }
    if (!want) return;
    const entry = { conn, path: want, link: null, known: null };
    entry.link = new CallLink({
      socketPath: want,
      name: this.gw.bridges.multi ? conn.name : '',
      log: this.gw.log,
      hello: () => this.helloFor(conn),
      ...this.linkOptions,
    });
    entry.link.on('connected', () => this.linkUp(entry));
    entry.link.on('disconnected', () => this.linkDown(entry));
    entry.link.on('sig', (key, body) => this.signalFromBridge(entry, key, body));
    entry.link.on('media', (kind, key, body) => this.mediaFromBridge(entry, kind, key, body));
    entry.link.on('ctl', (msg) => this.onCtl(entry, msg));
    this.links.set(conn.name, entry);
    entry.link.start();
    this.ensureTimer();
  }

  /** hello des Gateways: Token und Instanz der Bridge-Link-Sitzung, eigener Schlüssel B, Konto A. */
  helloFor(conn) {
    const account = this.gw.owner.account;
    return {
      client: this.client,
      token: conn.token || undefined,
      instance: conn.data?.link?.instance || conn.link?.server?.bridge?.instance || undefined,
      gateway: Buffer.from(this.gw.identity.publicKey),
      owner: account ? Buffer.from(account, 'hex') : undefined,
    };
  }

  linkUp(entry) {
    // Schnappschuss aller Geräte, danach nur Änderungen (syncDevices).
    const devices = this.deviceStates();
    entry.known = new Map();
    for (const [d, st] of devices) entry.known.set(d, JSON.stringify(st));
    entry.link.sendCtl({ t: 'devices', devices: [...devices].map(([d, st]) => this.devWire(d, st)) });
  }

  linkDown(entry) {
    entry.known = null;
    // Ohne Call-Link kein Ton: Echtzeitbetrieb der Geräte dieser Bridge endet (die Bridge meldet ihn nach dem
    // Neuverbinden wieder, wenn der Anruf noch läuft).
    for (const [d, c] of [...this.calls]) if (c.bridge === entry.conn.name) this.mediaOff(d, 'Call-Link getrennt');
  }

  /** Genau ein verbundener Call-Link (für Signale ohne net und ohne Zuordnung, etwa nach einem Neustart). */
  soleLink() {
    const up = [...this.links.values()].filter((e) => e.link.connected);
    return up.length === 1 ? up[0] : null;
  }

  ensureTimer() {
    if (this.timer) return;
    this.timer = setInterval(() => this.tick(), TICK_MS);
    this.timer.unref?.();
  }

  stop() {
    clearInterval(this.timer);
    this.timer = null;
    for (const e of this.links.values()) {
      e.link.removeAllListeners();
      e.link.stop();
    }
    this.links.clear();
    this.loop?.disable();
    this.loop = null;
  }

  // ---------------------------------------------------------------- Geräte

  /** Stand je Gerät des Besitzers: verbunden, Fähigkeiten (Hello-Bits), weckbar, Name. */
  deviceStates() {
    const out = new Map();
    const { owner, peers, waker } = this.gw;
    if (!owner.bound) return out;
    for (const d of owner.devices()) {
      const s = peers.session(d);
      if (s?.hello?.name) this.names.set(d, s.hello.name);
      const info = owner.info(d);
      const push = info?.push;
      out.set(d, {
        up: !!s,
        features: (s ? s.hello?.features : info?.features) | 0,
        wake: !!push && waker.allowed(push),
        name: this.names.get(d) || null,
      });
    }
    return out;
  }

  devWire(d, st) {
    return { key: Buffer.from(d, 'hex'), up: st.up, features: st.features, wake: st.wake, ...(st.name ? { name: st.name } : {}) };
  }

  /** Änderungen der Geräte an alle verbundenen Call-Links (dev; entfernte mit gone). */
  syncDevices() {
    if (!this.links.size) return;
    const devices = this.deviceStates();
    for (const entry of this.links.values()) {
      if (!entry.link.connected || !entry.known) continue;
      for (const [d, st] of devices) {
        const sig = JSON.stringify(st);
        if (entry.known.get(d) === sig) continue;
        entry.known.set(d, sig);
        entry.link.sendCtl({ t: 'dev', ...this.devWire(d, st) });
      }
      for (const d of [...entry.known.keys()]) {
        if (devices.has(d)) continue;
        entry.known.delete(d);
        entry.link.sendCtl({ t: 'dev', key: Buffer.from(d, 'hex'), gone: true });
      }
    }
  }

  /** Nennt die Verbindung im Hello das Bit FEATURE_NET_CALLS? */
  capable(s) {
    return ((s?.hello?.features | 0) & FEATURE_NET_CALLS) !== 0;
  }

  // ---------------------------------------------------------------- Gerät → Bridge

  /** Frame CALL_SIGNAL, CALL_AUDIO bzw. CALL_VIDEO von einem Gerät. Fremde Geräte: überlesen (wie bisher). */
  fromDevice(s, type, body) {
    if (!this.gw.owner.isOwnerDevice(s.key)) return;
    if (type === FrameType.CALL_SIGNAL) this.signalFromDevice(s, body);
    else if (this.capable(s)) this.mediaFromDevice(s.key, type, body);
    else this.counts.notCapable++;
  }

  signalFromDevice(s, body) {
    const device = s.key;
    let sig;
    try {
      sig = payload.decodeClass('CallSignal', body);
    } catch {
      this.counts.bad++;
      return; // kaputt: überlesen
    }
    this.counts.fromDevice++;
    if (!this.capable(s)) {
      // Ältere App ruft den Kontakt der Bridge an (sie kennt keine Netz-Anrufe): gleich ablehnen.
      this.counts.notCapable++;
      this.fallback(device, sig, false);
      return;
    }
    const chatId = sig.net?.chatId || null;
    let entry = null;
    if (chatId) {
      const conn = this.gw.bridges.forChat(chatId);
      entry = (conn && this.links.get(conn.name)) || null;
    } else if (sig.type !== Type.OFFER) {
      entry = this.routeOf(device, sig.callId) || this.soleLink();
    }
    if (!entry?.link.connected) {
      this.fallback(device, sig, true);
      return;
    }
    let out = body;
    if (chatId) {
      const ext = this.gw.bridges.outChat(entry.conn, chatId);
      if (ext !== chatId) out = payload.encodeClass('CallSignal', { ...sig, net: { ...sig.net, chatId: ext } });
    }
    this.remember(device, sig.callId, entry.conn.name);
    entry.link.sendSig(device, out);
    this.counts.toBridge++;
  }

  mediaFromDevice(device, type, body) {
    const c = this.calls.get(device);
    const entry = c && this.links.get(c.bridge);
    if (!entry?.link.connected) {
      this.counts.audioNoCall++;
      return;
    }
    if (type === FrameType.CALL_VIDEO && !entry.link.server?.video) return;
    c.lastAudio = Date.now();
    c.recv++;
    if (!entry.link.sendMedia(type === FrameType.CALL_VIDEO ? Kind.VID : Kind.AUD, device, body)) c.droppedBridge++;
  }

  /**
   * Ersatz-Ablehnung ohne passende Bridge bzw. Call-Link: OFFER → REJECT (Netz-Anruf eines fähigen Geräts:
   * REASON_NET_UNAVAILABLE, sonst REASON_DECLINED), RESUME → END; alles andere wird überlesen.
   */
  fallback(device, sig, capable) {
    let reply = null;
    if (sig.type === Type.OFFER) reply = { type: Type.REJECT, reason: capable && sig.net ? Reason.NET_UNAVAILABLE : Reason.DECLINED };
    else if (sig.type === Type.RESUME) reply = { type: Type.END, reason: Reason.DECLINED };
    if (!reply) return;
    this.counts.fallback++;
    this.forget(device, sig.callId);
    if (sig.type === Type.OFFER) {
      const why = !capable ? 'App ohne Netz-Anrufe' : sig.net ? 'keine Bridge mit Anrufen erreichbar' : 'kein Netz-Chat';
      this.gw.log(`Anruf von Gerät ${device.slice(0, 8)} abgelehnt: ${why}`);
    }
    this.gw.peers.send(device, FrameType.CALL_SIGNAL, payload.encodeClass('CallSignal', { callId: sig.callId, ...reply }));
  }

  routeKey(device, callId) {
    return `${device}\u0000${callId}`;
  }

  routeOf(device, callId) {
    const name = this.routes.get(this.routeKey(device, callId));
    return (name && this.links.get(name)) || null;
  }

  remember(device, callId, bridge) {
    const k = this.routeKey(device, callId);
    this.routes.delete(k);
    this.routes.set(k, bridge);
    if (this.routes.size > ROUTES_MAX) this.routes.delete(this.routes.keys().next().value);
  }

  forget(device, callId) {
    this.routes.delete(this.routeKey(device, callId));
  }

  // ---------------------------------------------------------------- Bridge → Gerät

  /** Ziel eines Frames der Bridge: verbundenes Besitzergerät mit Bit 64, sonst null (gezählt). */
  target(device) {
    if (!this.gw.owner.isOwnerDevice(device)) {
      this.counts.notCapable++;
      return null;
    }
    const s = this.gw.peers.session(device);
    if (!s) {
      this.counts.notConnected++;
      return null;
    }
    if (!this.capable(s)) {
      this.counts.notCapable++;
      return null;
    }
    return s;
  }

  signalFromBridge(entry, device, body) {
    this.counts.fromBridge++;
    // Schläft das Gerät, geht das Signal verloren – die Bridge lässt es wecken (wake) und schickt nach dev up erneut.
    if (!this.target(device)) return;
    let sig;
    try {
      sig = payload.decodeClass('CallSignal', body);
    } catch {
      this.counts.bad++;
      return;
    }
    let out = body;
    const ext = sig.net?.chatId;
    if (ext) {
      const internal = this.gw.bridges.knownInChat(entry.conn, ext);
      if (internal !== ext) out = payload.encodeClass('CallSignal', { ...sig, net: { ...sig.net, chatId: internal } });
    }
    this.remember(device, sig.callId, entry.conn.name);
    this.gw.peers.send(device, FrameType.CALL_SIGNAL, out);
    this.counts.toDevice++;
  }

  mediaFromBridge(entry, kind, device, body) {
    if (kind === Kind.VID && !entry.link.server?.video) return;
    const c = this.calls.get(device);
    if (!this.target(device)) {
      if (c) c.dropped++;
      return;
    }
    const backlog = this.gw.peers.backlog(device);
    const ok = kind === Kind.VID ? this.gw.peers.sendRealtime(device, kind, body, VIDEO_REALTIME_MAX) : this.gw.peers.sendRealtime(device, kind, body);
    if (!c) return;
    c.lastAudio = Date.now();
    if (backlog > c.queuedMax) c.queuedMax = backlog;
    if (ok) c.sent++;
    else c.dropped++;
  }

  // ---------------------------------------------------------------- CTL der Bridge

  onCtl(entry, msg) {
    switch (msg.t) {
      case 'wake':
        this.wake(entry, keyHex(msg.key), String(msg.callId ?? ''));
        return;
      case 'media': {
        const device = keyHex(msg.key);
        if (!device || !this.gw.owner.isOwnerDevice(device)) return;
        if (msg.on) this.mediaOn(entry, device, String(msg.callId ?? ''));
        else {
          const c = this.calls.get(device);
          if (c && c.bridge === entry.conn.name && (!msg.callId || !c.callId || c.callId === String(msg.callId))) this.mediaOff(device, 'Anruf beendet');
        }
        return;
      }
      default:
        // Unbekanntes (spätere Versionen): überlesen.
        return;
    }
  }

  /** Dringend wecken: Push ohne 30-s-Sperre und Tunnel sofort, sobald das Gerät am Node ist. */
  wake(entry, device, callId) {
    if (!device || !this.gw.owner.isOwnerDevice(device)) return;
    this.counts.wakes++;
    if (this.gw.peers.hasSession(device)) {
      // Schon verbunden: Die Bridge hat einen alten Stand – noch einmal melden.
      entry.known?.delete(device);
      this.syncDevices();
      return;
    }
    const push = this.gw.owner.info(device)?.push;
    const pushed = push ? this.gw.waker.wake(device, push, () => !this.gw.peers.hasSession(device), { urgent: true }) : false;
    this.gw.peers.urgentTunnel(device);
    this.gw.log(`Anruf ${callId.slice(0, 12)}: Gerät ${device.slice(0, 8)} dringend ${pushed ? 'geweckt' : push ? 'verbunden (Weckruf eben erst)' : 'verbunden (keine Push-Adresse)'}`);
  }

  mediaOn(entry, device, callId) {
    const prev = this.calls.get(device);
    const now = Date.now();
    this.calls.set(device, { bridge: entry.conn.name, callId, since: prev?.since ?? now, lastAudio: now, sent: 0, dropped: 0, recv: 0, droppedBridge: 0, queuedMax: 0, statAt: now });
    if (prev) return;
    this.gw.log(`Gerät ${device.slice(0, 8)} telefoniert (${entry.conn.name}, Anruf ${callId.slice(0, 12)}) – Echtzeitbetrieb an`);
    this.updateLoopMonitor();
    this.emit('media', device, true);
  }

  mediaOff(device, why) {
    const c = this.calls.get(device);
    if (!c) return;
    this.calls.delete(device);
    this.pacers.delete(device);
    const secs = Math.round((Date.now() - c.since) / 1000);
    this.gw.log(`Gerät ${device.slice(0, 8)}: Echtzeitbetrieb aus (${why}, ${secs} s; Ton ${c.sent} gesendet, ${c.dropped} verworfen, ${c.recv} empfangen${c.droppedBridge ? `, ${c.droppedBridge} an die Bridge verworfen` : ''})`);
    this.updateLoopMonitor();
    this.emit('media', device, false);
  }

  /** Telefoniert das Gerät gerade (über eine Bridge)? */
  inCall(device) {
    return this.calls.has(device);
  }

  /** Telefoniert irgendein Gerät? */
  get active() {
    return this.calls.size > 0;
  }

  // ---------------------------------------------------------------- Massenverkehr während eines Anrufs

  /** Umschlag dieser Größe jetzt nicht senden (zu groß für die Zeit des Anrufs)? */
  holdBack(device, size) {
    return this.calls.has(device) && size > BULK_HOLD_OVER;
  }

  /**
   * Vor einem Umschlag an ein telefonierendes Gerät warten: bis der Socket fast leer ist und die Rate (32 KiB/s) es zulässt.
   * Ohne Anruf sofort.
   */
  async pace(device, s, size) {
    for (;;) {
      if (!this.calls.has(device) || !s.usable) return;
      let p = this.pacers.get(device);
      const now = Date.now();
      if (!p) this.pacers.set(device, (p = { tokens: BULK_BURST, at: now }));
      p.tokens = Math.min(BULK_BURST, p.tokens + ((now - p.at) * BULK_RATE) / 1000);
      p.at = now;
      if ((s.link.socket?.writableLength || 0) < BULK_WRITABLE_MAX && p.tokens >= Math.min(size, BULK_BURST)) {
        p.tokens -= size;
        return;
      }
      await sleep(BULK_POLL_MS);
    }
  }

  /** FILE_REQUEST eines telefonierenden Geräts zurückstellen (true) – bis zum Ende des Anrufs, höchstens 30 s alt. */
  deferFileRequest(device, body) {
    if (!this.calls.has(device)) return false;
    let d = this.deferred.get(device);
    if (!d) this.deferred.set(device, (d = new Map()));
    const k = body.toString('hex');
    d.delete(k);
    d.set(k, { body, at: Date.now() });
    return true;
  }

  /** Zurückgestellte FILE_REQUEST eines Geräts (nicht älter als 30 s) – danach vergessen. */
  takeFileRequests(device) {
    const d = this.deferred.get(device);
    this.deferred.delete(device);
    if (!d) return [];
    const now = Date.now();
    return [...d.values()].filter((x) => now - x.at <= FILE_DEFER_MS).map((x) => x.body);
  }

  // ---------------------------------------------------------------- Takt: Feed, Zähler, Ereignisschleife

  tick() {
    this.ticks++;
    const now = Date.now();
    if (this.ticks % Math.round(DEV_SYNC_MS / TICK_MS) === 0) this.syncDevices();
    for (const [device, d] of this.deferred) {
      for (const [k, x] of d) if (now - x.at > FILE_DEFER_MS) d.delete(k);
      if (!d.size) this.deferred.delete(device);
    }
    if (!this.calls.size) return;
    for (const [device, c] of [...this.calls]) {
      if (now - c.lastAudio > MEDIA_STALE_MS) {
        this.mediaOff(device, `seit ${Math.round(MEDIA_STALE_MS / 1000)} s kein Ton`);
        continue;
      }
      if (now - c.statAt >= STAT_MS) this.sendStat(device, c, now);
    }
  }

  /** Zähler an die Bridge und Messung der Ereignisschleife (alle 5 s während eines Anrufs). */
  sendStat(device, c, now) {
    c.statAt = now;
    this.measureLoop();
    const entry = this.links.get(c.bridge);
    entry?.link.sendCtl({
      t: 'stat',
      key: Buffer.from(device, 'hex'),
      callId: c.callId,
      sent: c.sent,
      dropped: c.dropped,
      recv: c.recv,
      droppedBridge: c.droppedBridge,
      queuedMax: c.queuedMax,
      ...(this.lag ? { lagP99: this.lag.p99, lagMax: this.lag.max } : {}),
    });
    c.queuedMax = 0;
  }

  updateLoopMonitor() {
    if (this.calls.size && !this.loop) {
      this.loop = monitorEventLoopDelay({ resolution: 10 });
      this.loop.enable();
      this.lagSummaryAt = Date.now();
    } else if (!this.calls.size && this.loop) {
      this.measureLoop(true);
      this.loop.disable();
      this.loop = null;
    }
  }

  /** Verzögerung der Ereignisschleife seit der letzten Messung; Stockungen und alle 60 s eine Zusammenfassung ins Log. */
  measureLoop(final = false) {
    const h = this.loop;
    if (!h || h.count === 0) return;
    this.lag = { p50: ms(h.percentile(50)), p99: ms(h.percentile(99)), max: ms(h.max), at: Date.now() };
    h.reset();
    const now = Date.now();
    if (this.lag.max >= LAG_WARN_MS) this.gw.log(`Anruf: Ereignisschleife stockte bis ${this.lag.max} ms (p99 ${this.lag.p99} ms)`);
    else if (final || now - this.lagSummaryAt >= LAG_SUMMARY_MS) this.gw.log(`Anruf: Ereignisschleife p50 ${this.lag.p50} ms, p99 ${this.lag.p99} ms, max ${this.lag.max} ms`);
    if (final || now - this.lagSummaryAt >= LAG_SUMMARY_MS) this.lagSummaryAt = now;
  }

  stats() {
    return {
      links: [...this.links.values()].map((e) => ({
        bridge: e.conn.name,
        socket: e.path,
        connected: e.link.connected,
        server: e.link.server ? { bridge: e.link.server.bridge || null, maxActive: e.link.server.maxActive ?? null, audio: e.link.server.audio !== false, video: !!e.link.server.video } : null,
        backlog: e.link.backlog,
        ...e.link.stats,
      })),
      active: [...this.calls].map(([d, c]) => ({ device: d.slice(0, 8), bridge: c.bridge, callId: c.callId, since: c.since, sent: c.sent, dropped: c.dropped, recv: c.recv, droppedBridge: c.droppedBridge })),
      lag: this.calls.size ? this.lag : null,
      routes: this.routes.size,
      counts: this.counts,
    };
  }
}

module.exports = { NetCallSwitch, Type, Reason, FEATURE_NET_CALLS, BULK_RATE, BULK_HOLD_OVER, BULK_WRITABLE_MAX, FILE_DEFER_MS, MEDIA_STALE_MS };
