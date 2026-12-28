'use strict';

/**
 * MeshUp im Browser: dieselbe Oberfläche wie am Computer (src/renderer), aber statt Preload und Hauptprozess
 * steht hier window.meshup – mit denselben Funktionen wie src/preload.js. Das Handy verbindet sich nicht im
 * lokalen Netz, sondern durch einen Tunnel über den Mesh-Node (WebSocket, shared/relay.js); darin läuft das
 * unveränderte MSHD-Protokoll Ende-zu-Ende verschlüsselt (shared/link.js). Der Node sieht nur Chiffretext.
 *
 * Unterschiede zum Computer: kein Infobereich, keine Updates (der Code kommt jedes Mal frisch von der Seite),
 * kein Autostart; Dateien gehen über Auswahl bzw. Ziehen & Ablegen und landen als Download; geladene Medien
 * bleiben nur im Speicher (Profilbilder begrenzt auch übers Neuladen, avatars.js); Benachrichtigungen über die Notification API nach Erlaubnis; geweckt wird das Handy
 * über den Mesh-Node (meshup_node, internal/push). Anrufe laufen mit demselben Code wie am Computer, wo der Browser die
 * nötigen Schnittstellen hat (AudioWorklet, WebCodecs, MediaStreamTrackProcessor – Chrome, Edge, Brave …);
 * sonst sind die Knöpfe gesperrt und sagen warum.
 */
/* global __MESHUP_LAZY__ */
const bytes = require('../shared/bytes');
const { LinkEndpoint } = require('../shared/link');
const { RelayLink } = require('../shared/relay');
const { WebSocketSocket, hostOf } = require('../shared/wssocket');
const { PhoneWaker, validEndpoint } = require('../shared/wake');
const { TEXTS } = require('../shared/texts');
const { mimeOf } = require('../shared/mime');
const { isOutdated, UPDATE_URL } = require('../renderer/phonecompat');
const { WebStore } = require('./store');
const { AvatarStore } = require('./avatars');
const files = require('./files');

/** Abschnitt eines Videos (Stufe 19: trimStartMs, trimEndMs) – nur, wenn gültig gesetzt; sonst nichts. */
function trimOf(it) {
  const s = Number(it?.trimStartMs);
  const e = Number(it?.trimEndMs);
  return Number.isFinite(s) && Number.isFinite(e) && s >= 0 && e > s ? { trimStartMs: Math.round(s), trimEndMs: Math.round(e) } : {};
}

/** Umfrage an einem Feed-Beitrag (Stufe 65: poll {options, days}) – nur eine Liste von Texten; die Regeln prüft das Handy. */
function feedPollOf(poll) {
  const options = Array.isArray(poll?.options) ? poll.options.filter((o) => typeof o === 'string').slice(0, 6) : [];
  // Stufe 66: multi = Mehrfachauswahl – nur genannt, wenn sie an ist.
  return options.length ? { poll: { options, days: Number.isInteger(poll.days) ? poll.days : 0, ...(poll.multi === true ? { multi: true } : {}) } } : {};
}

/** Erwähnungen in der Bildunterschrift eines Teils (Stufe 29: mentions) – nur, wenn welche da sind; geprüft wird am Handy. */
function mentionsOf(it) {
  const list = Array.isArray(it?.mentions) ? it.mentions.filter((m) => m && typeof m.id === 'string') : [];
  return list.length ? { mentions: list.slice(0, 100).map((m) => ({ id: m.id, start: m.start, length: m.length })) } : {};
}

/**
 * Ebenen vom Status-Editor (Stufe 40: overlays, strokes – renderer/storylayers.js toRequest) – nur Listen mit Inhalt; die
 * Grenzen prüft das Handy (DesktopStoryOverlays.kt), hier nur gegen Unsinn gekappt.
 */
function storyLayersOf(it) {
  const overlays = Array.isArray(it?.overlays) ? it.overlays.filter((o) => o && typeof o === 'object').slice(0, 40) : [];
  const strokes = Array.isArray(it?.strokes) ? it.strokes.filter((x) => x && typeof x === 'object').slice(0, 200) : [];
  return overlays.length || strokes.length ? { overlays, strokes } : {};
}

/**
 * Musik unter einem Status (Stufe 68: music – renderer/storyeditor.js musicRequest): welcher Titel und welcher Ausschnitt; geholt
 * wird er am Handy, das auch die Grenzen prüft.
 */
function storyMusicOf(music) {
  const track = music?.track;
  if (!Number.isSafeInteger(track?.id)) return {};
  const text = (v) => String(v ?? '').slice(0, 300);
  return {
    music: {
      track: { id: track.id, title: text(track.title), artist: text(track.artist), album: text(track.album), seconds: Number(track.seconds) || 0 },
      startMs: Math.round(Number(music.startMs) || 0),
      endMs: Math.round(Number(music.endMs) || 0),
    },
  };
}

/** So lange heißt es nach dem Verlust „verbinde neu …“, danach wieder „Warte auf …“. */
const RECONNECT_SHOWN_MS = 2 * 60 * 1000;
/** So lange bleibt der Hinweis auf ein anderes Handy nach seinem letzten Versuch stehen. */
const OTHER_PHONE_MS = 10 * 60 * 1000;
/** Kam so lange nichts vom Handy, wird bei Nutzung (Fokus, Anfrage) kurz nachgefragt, ob es noch da ist. */
const PROBE_AFTER_SILENCE_MS = 5000;
/** Wartet mehr auf der Leitung zum Node, wird ein Videobild verworfen statt die Verzögerung zu vergrößern. */
const VIDEO_BACKLOG = 512 * 1024;
const MAX_FRAGMENTS = 64;
const DRAFTS_KEY = 'meshup.drafts';
const VIEWABLE = /^(image\/|video\/|audio\/|text\/plain|application\/pdf)/;

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

/** Skript der Seite nachladen (gleicher Ursprung, passt zur CSP script-src 'self'). */
function loadScript(src) {
  return new Promise((resolve, reject) => {
    const el = document.createElement('script');
    el.src = src;
    el.onload = () => resolve();
    el.onerror = () => {
      el.remove();
      reject(new Error(`${src} nicht geladen`));
    };
    document.head.append(el);
  });
}

/**
 * QR-Code-Bibliothek – nur zum Koppeln. Im Web-Build eine eigene Datei (qrcode.js, tools/build-web.js), die erst
 * beim ersten QR-Code nachkommt; unter Node (Tests) wie gewohnt.
 */
function qrLibrary() {
  if (!qrLibrary.p) {
    const lazy = typeof __MESHUP_LAZY__ !== 'undefined' && __MESHUP_LAZY__;
    qrLibrary.p = lazy ? loadScript('qrcode.js').then(() => globalThis.MeshQrCode) : Promise.resolve().then(() => require('qrcode'));
    qrLibrary.p.catch(() => {
      qrLibrary.p = null;
    });
  }
  return qrLibrary.p;
}

/** Gerätename für das Handy, z. B. „Browser (Firefox, Linux)“. */
function browserName(nav = globalThis.navigator) {
  const ua = String(nav?.userAgent || '');
  const brands = (nav?.userAgentData?.brands || []).map((b) => b.brand);
  let browser = 'Browser';
  if (/Edg\//.test(ua) || brands.includes('Microsoft Edge')) browser = 'Edge';
  else if (/OPR\//.test(ua) || brands.includes('Opera')) browser = 'Opera';
  else if (brands.includes('Brave')) browser = 'Brave';
  else if (/Firefox\//.test(ua)) browser = 'Firefox';
  else if (/Electron\//.test(ua)) browser = 'Electron';
  else if (/Chrome\//.test(ua) || brands.includes('Google Chrome') || brands.includes('Chromium')) browser = 'Chrome';
  else if (/Safari\//.test(ua)) browser = 'Safari';
  const platform = String(nav?.userAgentData?.platform || ua);
  let os = '';
  if (/Android/i.test(platform)) os = 'Android';
  else if (/iPhone|iPad|iOS/i.test(platform)) os = 'iOS';
  else if (/CrOS|Chrome OS/i.test(platform)) os = 'ChromeOS';
  else if (/Win/i.test(platform)) os = 'Windows';
  else if (/Mac/i.test(platform)) os = 'macOS';
  else if (/Linux|X11/i.test(platform)) os = 'Linux';
  return `Browser (${[browser === 'Browser' ? null : browser, os || null].filter(Boolean).join(', ') || '?'})`.slice(0, 64);
}

/** Hat dieser Browser, was der Anruf-Code braucht (src/renderer/callaudio.js, callvideo.js)? */
function callsSupported(g = globalThis) {
  return (
    typeof g.AudioWorkletNode === 'function' &&
    typeof g.VideoEncoder === 'function' &&
    typeof g.VideoDecoder === 'function' &&
    typeof g.MediaStreamTrackProcessor === 'function' &&
    !!g.navigator?.mediaDevices?.getUserMedia
  );
}

/** Entwürfe je Chat im localStorage – überstehen Neuladen und Schließen des Tabs (Map wie in app.js). */
class DraftMap extends Map {
  constructor() {
    super();
    try {
      for (const [k, v] of JSON.parse(localStorage.getItem(DRAFTS_KEY) || '[]')) if (typeof v === 'string' && v) super.set(k, v);
    } catch {
      // kaputt oder gesperrt – dann ohne
    }
    this.timer = null;
  }

  set(k, v) {
    if (v) super.set(k, v);
    else super.delete(k);
    this.save();
    return this;
  }

  delete(k) {
    const had = super.delete(k);
    this.save();
    return had;
  }

  /** Alle Entwürfe weg – auch im localStorage, und zwar gleich (anderes Handy gekoppelt: Die Seite lädt danach neu). */
  clear() {
    super.clear();
    clearTimeout(this.timer);
    if (this.closed) return;
    try {
      localStorage.removeItem(DRAFTS_KEY);
    } catch {
      // gesperrt
    }
  }

  /**
   * Nichts mehr schreiben – beim Abmelden und wenn ein anderer Tab übernommen hat. Ein Speichern, das noch in den 300 ms
   * wartet (oder eins, das die Oberfläche danach noch auslöst), schrieb die Entwürfe sonst zurück in den localStorage.
   */
  discard() {
    clearTimeout(this.timer);
    this.closed = true;
    super.clear();
  }

  save() {
    clearTimeout(this.timer);
    if (this.closed) return;
    this.timer = setTimeout(() => {
      if (this.closed) return;
      try {
        localStorage.setItem(DRAFTS_KEY, JSON.stringify([...this.entries()].slice(-200)));
      } catch {
        // voll oder gesperrt
      }
    }, 300);
  }
}

/** Anrufe wie src/main/call.js (CallBridge): Ton und Bild zwischen Verbindung und Oberfläche, Klingeln, wach halten. */
class WebCalls {
  constructor(client) {
    this.client = client;
    this.current = null;
    this.ringing = null;
    this.note = null;
    this.wakeLock = null;
    this.awake = false; // gewünscht (die Sperre kann der Browser zwischendurch freigeben)
  }

  onEvent(m) {
    if (m.e === 'ca' || m.e === 'cv') {
      if (typeof m.d === 'string') this.client.emit('callMedia', m.e === 'ca' ? 'a' : 'v', String(m.k || ''), new Uint8Array(bytes.fromBase64(m.d)));
      return true;
    }
    if (m.e === 'call') this.onCall(m.call || null);
    return false;
  }

  sendAudio(data) {
    const session = this.client.endpoint?.session;
    if (!session || !(data instanceof Uint8Array) || data.length < 5 || data.length > 1024) return;
    session.trySend({ t: 'ca', d: bytes.base64(data) });
  }

  sendVideo(fragments) {
    const session = this.client.endpoint?.session;
    if (!session || !Array.isArray(fragments) || !fragments.length || fragments.length > MAX_FRAGMENTS) return;
    if (!fragments.every((f) => f instanceof Uint8Array)) return;
    if (session.backlog > VIDEO_BACKLOG) {
      this.client.emit('event', { t: 'event', e: 'callVideoDrop' });
      return;
    }
    session.trySend({ t: 'cv', f: fragments.map((f) => bytes.base64(f)) });
  }

  reset() {
    this.onCall(null);
  }

  snapshot() {
    if (!this.current) return null;
    const { call, at } = this.current;
    return call.elapsed == null ? call : { ...call, elapsed: call.elapsed + (Date.now() - at) };
  }

  onCall(call) {
    const active = !!call && call.phase !== 'ended';
    this.current = active ? { call, at: Date.now() } : null;
    this.client.updateActivity();
    this.keepAwake(active && call.here && call.video);
    const ringing = active && call.phase === 'incoming' ? call.id : null;
    if (ringing && ringing !== this.ringing) {
      this.ringing = ringing;
      this.attention(call);
    } else if (!ringing && this.ringing) {
      this.ringing = null;
      this.note?.close();
      this.note = null;
    }
  }

  /**
   * Videoanruf hier: Bildschirm nicht abdunkeln (Screen Wake Lock, wo vorhanden). Der Browser gibt die Sperre selbst frei, sobald
   * der Tab im Hintergrund ist – beim Zurückkommen holt visible() sie neu.
   */
  keepAwake(on) {
    this.awake = !!on;
    if (!on) {
      this.wakeLock?.release().catch(() => {});
      this.wakeLock = null;
      return;
    }
    if (this.wakeLock || !navigator.wakeLock || document.visibilityState !== 'visible') return;
    navigator.wakeLock
      .request('screen')
      .then((lock) => {
        this.wakeLock = lock;
        lock.addEventListener('release', () => {
          if (this.wakeLock === lock) this.wakeLock = null;
        });
        // Inzwischen aufgelegt.
        if (!this.awake) this.keepAwake(false);
      })
      .catch(() => {});
  }

  /** Die Seite ist wieder sichtbar. */
  visible() {
    if (this.awake) this.keepAwake(true);
  }

  /** Es klingelt, die Seite ist nicht vorn: Benachrichtigung (geklingelt wird in der Oberfläche). */
  attention(call) {
    if (this.client.visible()) return;
    const texts = this.client.texts;
    let body = call.video ? texts.CALL_VIDEO : texts.CALL_VOICE;
    if (call.group && call.caller) body = (call.video ? texts.CALL_GROUP_VIDEO_FROM : texts.CALL_GROUP_FROM).replace('{name}', call.caller);
    else if (call.group) body = call.video ? texts.CALL_GROUP_VIDEO : texts.CALL_GROUP;
    this.client.showNotification({ title: String(call.name || 'MeshUp'), body, avatarId: call.avatar || null, tag: `call-${call.id}`, urgent: true }).then((note) => {
      if (this.ringing === call.id) this.note = note;
      else note?.close();
    });
  }
}

class WebClient {
  /**
   * @param {{relayUrl: string, version?: string}} config relayUrl: WebSocket des Mesh-Nodes (Standard
   *   wss://mesh-node1.3xd.eu/ws); version: Stand dieses Builds.
   */
  constructor({ relayUrl, version = 'dev' }) {
    this.relayUrl = relayUrl;
    this.relayLabel = hostOf(relayUrl);
    this.version = version;
    this.listeners = new Map();
    this.texts = /^de(-|$)/i.test(String(navigator.language || '')) ? TEXTS.de : TEXTS.en;
    this.store = null;
    this.endpoint = null;
    this.link = null;
    this.linkState = { state: 'waiting', since: Date.now() };
    this.otherPhone = null;
    this.waker = new PhoneWaker({ send: (url) => this.wakeViaNode(url) });
    this.wakeTimer = null;
    this.local = new files.LocalFiles();
    this.cache = new files.MediaCache();
    this.downloads = new files.Downloads(this.cache, (data) => this.emit('transfer', data));
    this.calls = new WebCalls(this);
    this.callsSupported = callsSupported();
    this.icons = new Map();
    this.avatars = new AvatarStore();
    /** Benachrichtigungen zu Nachrichten: Chat → stehende (je Chat eine), Chat → Kennung der noch ladenden. */
    this.chatNotes = new Map();
    this.chatNotesPending = new Map();
    this.chatNotesSeq = 0;
    this.sosKnown = new Set();
    this.qrCache = { uri: null, svg: null };
    /** QR-Code auch gekoppelt im Zustand (Dialog „Anderes Handy koppeln“ war offen, pairingQr). */
    this.qrWanted = false;
    this.drafts = new DraftMap();
    this.stopped = false;
    this.ready = new Promise((resolve, reject) => {
      this.resolveReady = resolve;
      this.rejectReady = reject;
    });
    this.ready.catch(() => {});
    this.api = this.createApi();
  }

  on(name, fn) {
    if (!this.listeners.has(name)) this.listeners.set(name, new Set());
    this.listeners.get(name).add(fn);
    return () => this.listeners.get(name)?.delete(fn);
  }

  emit(name, ...args) {
    // Konto gewechselt (forgetAccount): Bis die Seite neu geladen ist, erfährt die alte Oberfläche nichts vom neuen Handy.
    if (this.resetting && name !== 'reset') return;
    for (const fn of this.listeners.get(name) || []) {
      try {
        fn(...args);
      } catch (e) {
        console.error(e);
      }
    }
  }

  errorMessage(e) {
    return (e?.code && Object.hasOwn(this.texts, e.code) && this.texts[e.code]) || e?.message || String(e);
  }

  visible() {
    return document.visibilityState === 'visible' && document.hasFocus();
  }

  // ---------------------------------------------------------------- Start

  /** Nach dem Erhalt der Tab-Sperre: Speicher, Schlüssel, Node. */
  async start() {
    try {
      this.store = await WebStore.open();
      const identity = await this.store.identity();
      this.endpoint = new LinkEndpoint({
        identity,
        store: this.store,
        name: browserName(),
        appVersion: this.version,
        kind: 'browser',
        relay: this.relayLabel,
        canWake: (push) => this.hostAllowed(push),
      });
      this.link = new RelayLink({
        dial: () => WebSocketSocket.connect(this.relayUrl),
        identity,
        onTunnel: (socket) =>
          this.endpoint.accept(socket).catch((e) => {
            socket.destroy();
            this.onRejected(e);
          }),
      });
      this.wire();
      this.endpoint.rotateSecret();
      if (this.store.phone) this.link.watch([this.store.phone.key]);
      this.link.start();
      this.resolveReady();
    } catch (e) {
      this.rejectReady(e);
      throw e;
    }
  }

  wire() {
    const { endpoint, link } = this;
    endpoint.on('pairing', () => this.pushState());
    // Handy, dessen Inhalte diese Seite gerade zeigt bzw. gemerkt hat. Koppelt ein anderes (Dialog „Anderes Handy koppeln“),
    // bleibt vom bisherigen nichts – dasselbe Handy, das nur neu koppelt oder verbindet, ändert nichts.
    this.account = this.store.phone?.key || null;
    endpoint.on('paired', (session) => {
      link.watch([session.phoneKey]);
      if (this.account && this.account !== session.phoneKey) this.forgetAccount();
      this.account = session.phoneKey;
    });
    endpoint.on('session', (session) => {
      this.linkState = { state: 'connected', since: Date.now() };
      this.icons.clear();
      if (this.otherPhone?.key === session.phoneKey) this.otherPhone = null;
      console.log(`Verbunden mit ${session.phoneName || 'Handy'} über ${this.relayLabel} (Stufe ${session.api ?? 'unbekannt'}${session.appVersion ? `, ${session.appVersion}` : ''})`);
      this.waker.reset();
      clearTimeout(this.wakeTimer);
      // Neue Verbindung: Die Oberfläche erfährt es vor dem ersten Ereignis – die erste Chatliste ist der Rückstau
      // (renderer/notifyrules.js).
      this.emit('event', { e: 'session', since: this.linkState.since });
      session.on('event', (m) => {
        if (this.calls.onEvent(m)) return;
        this.onSos(m);
        this.emit('event', m);
      });
      session.on('api', () => this.pushState());
      this.updateActivity();
      if (session.api == null) session.detectApi();
      this.pushState();
    });
    endpoint.on('closed', (session, error) => {
      if (!endpoint.session) {
        this.calls.reset();
        this.linkState = { state: error?.code === 'SILENT' ? 'sleeping' : 'lost', since: Date.now() };
        console.log(`Verbindung zu ${session.phoneName || 'Handy'} getrennt: ${error?.message || 'vom Handy beendet'}`);
        this.wakeSoon(10000);
        setTimeout(() => this.pushState(), RECONNECT_SHOWN_MS + 1000);
      }
      this.pushState();
    });
    endpoint.on('push', () => this.pushState());
    endpoint.on('unlinked', (session) => {
      console.log(`${session.phoneName || 'Das Handy'} hat diesen Browser abgemeldet`);
      link.watch([]);
      // Vom Handy aus abgemeldet: wie ein anderes Handy – nichts vom bisherigen Konto bleibt, die Seite lädt neu (Kopplung).
      this.account = null;
      this.forgetAccount();
    });
    link.on('state', () => {
      this.pushState();
      // Wieder am Node: Schläft das Handy, gleich wecken.
      if (link.state === 'online' && this.store.phone && !endpoint.session) this.wakeSoon(4000);
    });
    link.on('presence', (key, online) => {
      if (key !== this.store.phone?.key) return;
      if (!online && !endpoint.session) this.wakeSoon(8000);
      this.pushState();
    });
    window.addEventListener('focus', () => {
      this.emit('focus', true);
      this.onUserActive();
    });
    window.addEventListener('blur', () => {
      this.emit('focus', false);
      this.updateActivity();
    });
    document.addEventListener('visibilitychange', () => {
      this.updateActivity();
      if (document.visibilityState === 'visible') {
        link.kick();
        this.calls.visible();
        this.onUserActive();
      }
    });
    window.addEventListener('online', () => link.kick());
    // Weiter wecken, solange die Seite offen und sichtbar und das Handy weg ist (wake.js verteilt die Versuche).
    setInterval(() => {
      if (!endpoint.session && document.visibilityState === 'visible') this.wakePhone();
    }, 60000);
    if (this.store.phone) this.wakeSoon(8000);
  }

  /** Ein anderer Tab übernimmt bzw. Abmelden: Verbindungen zu, nichts mehr anzeigen. */
  shutdown() {
    this.stopped = true;
    clearTimeout(this.wakeTimer);
    this.link?.stop();
    this.endpoint?.stop();
    this.calls.reset();
    this.store?.close();
  }

  // ---------------------------------------------------------------- Zustand

  linkInfo() {
    const session = this.endpoint.session;
    if (!session && this.link.state !== 'online') return { state: 'node', since: this.link.since, wake: this.waker.last };
    const st = this.linkState;
    const shown = st.state !== 'connected' && st.state !== 'waiting' && Date.now() - st.since > RECONNECT_SHOWN_MS ? 'waiting' : st.state;
    return { state: shown, since: st.since, wake: this.waker.last };
  }

  recentOtherPhone() {
    const o = this.otherPhone;
    if (!o || Date.now() - o.at > OTHER_PHONE_MS || o.key === this.store.phone?.key) return null;
    return { name: o.name, at: o.at };
  }

  async qrSvg(uri) {
    if (this.qrCache.uri !== uri) {
      const QRCode = await qrLibrary();
      const svg = await QRCode.toString(uri, { type: 'svg', margin: 1, errorCorrectionLevel: 'Q', color: { dark: '#111b21', light: '#ffffff' } });
      this.qrCache = { uri, svg: `data:image/svg+xml;charset=utf-8,${encodeURIComponent(svg)}` };
    }
    return this.qrCache.svg;
  }

  /** Darf der Mesh-Node an diese Push-Adresse wecken (meshup_node: --wake-hosts, --fcm-hosts)? */
  hostAllowed(push) {
    try {
      const u = new URL(push);
      const host = u.port ? `${u.hostname}:${u.port}` : u.hostname;
      return this.link.wakeHosts.includes(host.toLowerCase());
    } catch {
      return false;
    }
  }

  canWakePhone() {
    const push = this.store.phone?.push;
    return !!validEndpoint(push) && this.hostAllowed(push);
  }

  async state() {
    const { endpoint, store, link } = this;
    const session = endpoint.session;
    const pairing = endpoint.pairing();
    return {
      web: true,
      name: endpoint.name,
      paired: !!store.phone,
      phone: store.phone,
      connected: !!session,
      link: this.linkInfo(),
      calls: session && this.callsSupported ? session.calls : 0,
      call: session ? this.calls.snapshot() : null,
      phoneApi: session ? session.api : null,
      phoneVersion: session?.appVersion || store.phone?.appVersion || null,
      outdated: !!session && isOutdated(session.api),
      updateUrl: UPDATE_URL,
      otherPhone: this.recentOtherPhone(),
      canWake: this.canWakePhone(),
      // Den QR-Code (und seine Bibliothek) nur, solange er gebraucht wird: zum Koppeln bzw. für „Anderes Handy koppeln“
      // (pairingQr) – gekoppelt startet die Seite ohne ihn.
      pairing: { ...pairing, qr: store.phone && !this.qrWanted ? (this.qrCache.uri === pairing.uri ? this.qrCache.svg : null) : await this.qrSvg(pairing.uri) },
      relay: { url: this.relayUrl, label: this.relayLabel, state: link.state, since: link.since, phoneOnline: !!store.phone && link.isOnline(store.phone.key) },
      origin: location.origin,
      unsupported: this.callsSupported ? [] : ['calls'],
      version: this.version,
    };
  }

  pushState() {
    if (this.stopped || this.statePending) return;
    this.statePending = true;
    queueMicrotask(async () => {
      this.statePending = false;
      if (this.stopped) return;
      try {
        this.emit('state', await this.state());
      } catch (e) {
        console.error(e);
      }
    });
  }

  // ---------------------------------------------------------------- Handy

  phone() {
    const session = this.endpoint?.session;
    if (!session) throw Object.assign(new Error(this.texts.NOT_CONNECTED), { code: 'NOT_CONNECTED' });
    return session;
  }

  updateActivity() {
    const focused = document.visibilityState === 'visible' && document.hasFocus();
    this.endpoint?.session?.setActive(focused || !!this.calls.current);
  }

  onUserActive() {
    this.updateActivity();
    const session = this.endpoint?.session;
    if (session) {
      if (session.silentFor() > PROBE_AFTER_SILENCE_MS) session.probe();
    } else {
      this.wakePhone({ user: true });
    }
  }

  wakeSoon(delay, user = false) {
    clearTimeout(this.wakeTimer);
    this.wakeTimer = setTimeout(() => this.wakePhone({ user }), delay);
  }

  /**
   * Holt das Handy heran, solange es nicht verbunden ist: Ist es am Node, klopft die Seite dort an (das Handy verbindet
   * daraufhin sofort, statt auf seinen nächsten Versuch zu warten – im Standby kann der dauern); sonst weckt sie es über
   * seine Push-Adresse.
   */
  async wakePhone({ user = false } = {}) {
    if (this.stopped || !this.store?.phone || this.endpoint.session || this.link.state !== 'online') return;
    if (this.link.isOnline(this.store.phone.key)) {
      this.link.knock();
      return;
    }
    const push = this.store.phone.push;
    if (!push) return;
    if (!this.canWakePhone()) return;
    const sent = await this.waker.wake(push, { user });
    if (sent === null) return;
    console.log(sent ? 'Weckruf ans Handy gesendet (über den Mesh-Node)' : 'Weckruf ans Handy fehlgeschlagen');
    this.pushState();
  }

  async wakeViaNode(url) {
    const r = await this.link.wake(url);
    if (r.status === 'gone' && this.store.phone?.push === url) this.store.setPhone({ ...this.store.phone, push: null });
    return r.status === 'sent' || r.status === 'pending';
  }

  onRejected(e) {
    console.warn('Verbindung abgelehnt:', e.message, e.phone?.name ? `(${e.phone.name})` : '');
    if (e.code !== 'REJECTED' || !e.phone || (e.reason !== 'unknown-phone' && e.reason !== 'not-paired')) return;
    const fresh = !this.recentOtherPhone() || this.otherPhone?.key !== e.phone.key;
    this.otherPhone = { key: e.phone.key, name: e.phone.name, at: Date.now() };
    if (fresh) this.pushState();
  }

  /**
   * Bild vom Handy für die Oberfläche ({url, size, blob}, blob:-Adresse – die Oberfläche gibt sie frei): Profilbilder
   * zuerst aus dem Speicher über das Neuladen hinweg (avatars.js), alles andere vom Handy.
   */
  async mediaCached(t, params) {
    const avatar = t === 'avatar' && typeof params?.avatarId === 'string' ? params.avatarId : null;
    let blob = avatar ? await this.avatars.get(avatar) : null;
    if (!blob) {
      const r = await this.phone().request(t, params || {});
      blob = new Blob([bytes.fromBase64(r.data || '')], { type: r.mime || 'application/octet-stream' });
      if (avatar) this.avatars.put(avatar, blob);
    }
    return { url: URL.createObjectURL(blob), size: blob.size, blob };
  }

  // ---------------------------------------------------------------- Benachrichtigungen

  /** Profilbild für Benachrichtigungen (data:-Adresse) – höchstens 1,5 s warten, sonst das Symbol von MeshUp. */
  async iconFor(avatarId) {
    if (typeof avatarId !== 'string' || !avatarId) return 'icon-192.png';
    let pending = this.icons.get(avatarId);
    if (!pending) {
      pending = (async () => {
        try {
          const r = await this.endpoint.session?.request('avatar', { avatarId });
          return r?.data ? `data:${r.mime || 'image/jpeg'};base64,${r.data}` : null;
        } catch {
          return null;
        }
      })();
      this.icons.set(avatarId, pending);
      if (this.icons.size > 64) this.icons.delete(this.icons.keys().next().value);
      pending.then((icon) => {
        if (!icon && this.icons.get(avatarId) === pending) this.icons.delete(avatarId);
      });
    }
    const icon = await Promise.race([pending, sleep(1500).then(() => null)]);
    return icon || 'icon-192.png';
  }

  /**
   * Systembenachrichtigung (Notification API), wenn erlaubt; Klick holt die Seite nach vorn und öffnet den Chat (thread:
   * eine Nachricht in einem Thread, Stufe 36 – dann ihn). wanted: nach dem Laden des Profilbilds noch einmal gefragt – false,
   * und sie erscheint nicht (inzwischen gelesen).
   */
  async showNotification({ title, body, avatarId = null, chat = null, thread = null, silent = false, tag = null, urgent = false, renotify = false, wanted = null, onClick = null }) {
    if (typeof Notification !== 'function' || Notification.permission !== 'granted') return null;
    const icon = await this.iconFor(avatarId);
    if (wanted && !wanted()) return null;
    const name = tag || (chat ? `chat-${chat}` : undefined);
    try {
      // renotify: Dieselbe Kennung ersetzt die vorige Benachrichtigung des Chats – und meldet sich trotzdem wieder.
      const note = new Notification(String(title || 'MeshUp'), { body: String(body || ''), icon, silent, tag: name, renotify: !!(renotify && name), requireInteraction: urgent });
      note.onclick = () => {
        window.focus();
        note.close();
        if (onClick) onClick();
        else if (chat) this.emit('openChat', thread ? { chat, thread } : chat);
      };
      return note;
    } catch {
      return null;
    }
  }

  /** Kann dieser Browser Knöpfe an Benachrichtigungen (nur über den Service Worker; Chromium ja, Firefox und Safari nicht)? */
  canNoteActions() {
    return typeof Notification === 'function' && Notification.permission === 'granted' && Number(Notification.maxActions) >= 2 && !!navigator.serviceWorker?.controller;
  }

  /**
   * Benachrichtigung des Feeds mit Knöpfen „Gefällt mir“ und „Antworten“ – über den Service Worker (sw.js, „notificationclick“),
   * der den Klick an diese Seite zurückgibt ([onFeedNoteClick]). Eine Direktantwort kennt der Browser nicht: „Antworten“ öffnet
   * den Beitrag. Liefert, ob sie gezeigt wurde (sonst zeigt der Aufrufer die einfache).
   */
  async showFeedNote(n, target) {
    try {
      if (!this.feedNoteListening) {
        this.feedNoteListening = true;
        navigator.serviceWorker.addEventListener('message', (e) => this.onFeedNoteClick(e.data));
      }
      const reg = await navigator.serviceWorker.ready;
      const icon = await this.iconFor(n.avatarId);
      const label = (v, fallback) => String(n.act.labels?.[v] || fallback).slice(0, 40);
      await reg.showNotification(String(n.title || 'MeshUp'), {
        body: String(n.body || ''),
        icon,
        silent: !!n.silent,
        tag: String(n.tag).slice(0, 200),
        renotify: true,
        actions: [
          { action: 'like', title: label('like', 'Like') },
          { action: 'reply', title: label('reply', 'Reply') },
        ],
        data: { meshup: 'feed', target, like: n.act.like, send: n.act.send },
      });
      return true;
    } catch {
      return false;
    }
  }

  /** Abgemeldet bzw. anderes Handy: Die Benachrichtigungen des Feeds hält der Service Worker, nicht diese Seite – alle schließen. */
  async closeFeedNotes() {
    try {
      const reg = await navigator.serviceWorker?.getRegistration();
      for (const note of (await reg?.getNotifications()) || []) if (note.data?.meshup === 'feed') note.close();
    } catch {
      // ohne Service Worker gibt es keine
    }
  }

  /** Klick auf eine solche Benachrichtigung bzw. einen ihrer Knöpfe (vom Service Worker): an die Oberfläche (feed.js). */
  onFeedNoteClick(m) {
    if (m?.t !== 'meshup-feed-note' || m.note?.meshup !== 'feed') return;
    const { target, like, send } = m.note;
    if (m.action === 'like') this.emit('feedNoteAction', { action: { kind: 'like', like }, target });
    else if (m.action === 'reply') this.emit('feedNoteAction', { action: { kind: 'reply', text: '', send }, target });
    else this.emit('openFeed', target);
  }

  /**
   * Benachrichtigung zu einer Nachricht wie am Computer (main/chatnotes.js): je Chat eine (Tag „chat-…“), die nächste
   * ersetzt sie; dieselbe Nachricht (key) nicht zweimal. Wird der Chat gelesen, während das Profilbild noch lädt,
   * erscheint sie nicht mehr.
   */
  async notifyChat({ title, body, avatarId = null, chat, thread = null, key = null, silent = false }) {
    if (key && this.chatNotes.get(chat)?.meshKey === key) return;
    const ticket = ++this.chatNotesSeq;
    this.chatNotesPending.set(chat, ticket);
    const note = await this.showNotification({ title, body, avatarId, chat, thread, silent, renotify: true, wanted: () => this.chatNotesPending.get(chat) === ticket });
    if (this.chatNotesPending.get(chat) === ticket) this.chatNotesPending.delete(chat);
    if (!note) return;
    note.meshKey = key;
    // Die vorige mit demselben Tag hat der Browser schon ersetzt.
    this.chatNotes.set(chat, note);
    note.onclose = () => {
      if (this.chatNotes.get(chat) === note) this.chatNotes.delete(chat);
    };
  }

  /** Chat gelesen (am Handy oder hier), stumm, abgemeldet: seine Benachrichtigung schließen; chat null = alle. */
  closeChatNotes(chat = null) {
    const chats = chat == null ? [...new Set([...this.chatNotes.keys(), ...this.chatNotesPending.keys()])] : [chat];
    for (const id of chats) {
      this.chatNotesPending.delete(id);
      const note = this.chatNotes.get(id);
      this.chatNotes.delete(id);
      note?.close();
    }
  }

  /** Neuer Notruf: dringende Benachrichtigung (angezeigt wird er in der Oberfläche, renderer/sos.js). */
  onSos(m) {
    if (!m || m.e !== 'sos' || !Array.isArray(m.alerts)) return;
    for (const a of m.alerts) {
      if (!a || typeof a.id !== 'string' || this.sosKnown.has(a.id)) continue;
      this.sosKnown.add(a.id);
      if (a.endedAt > 0) continue;
      this.showNotification({ title: String(this.texts.SOS_TITLE).replace('{name}', a.name || '?'), body: a.text || this.texts.SOS_BODY, avatarId: a.avatarId || null, tag: `sos-${a.id}`, urgent: true });
    }
    // Wie am Computer (main/sos.js): nicht jede Kennung für immer.
    if (this.sosKnown.size > 500) this.sosKnown = new Set([...this.sosKnown].slice(-200));
  }

  // ---------------------------------------------------------------- Abmelden

  /**
   * Ein anderes Handy wurde gekoppelt: Was diese Seite vom bisherigen Konto hält, geht – Benachrichtigungen, Entwürfe
   * (localStorage), ausgewählte und geladene Dateien (blob:-Adressen), gemerkte Profilbilder (Cache Storage). Dann lädt die
   * Seite neu (Ereignis 'reset', main.js): Das ist der Anfangszustand der Oberfläche samt allem, was sie im Speicher hält;
   * das neue Handy ist da schon gespeichert und verbindet sich gleich wieder. Bis dahin erfährt die alte Oberfläche nichts mehr.
   * „Abmelden“ (logout) löscht ohnehin alles und lädt neu.
   */
  forgetAccount() {
    if (this.resetting) return this.resetting;
    this.closeChatNotes();
    this.closeFeedNotes();
    this.calls.reset();
    this.drafts.clear();
    this.drafts.discard();
    this.local.clear();
    this.cache.clear();
    this.icons.clear();
    this.sosKnown.clear();
    try {
      document.title = 'MeshUp';
      navigator.clearAppBadge?.().catch(() => {});
    } catch {
      // ohne Zähler
    }
    // Erst wenn das neue Handy gespeichert ist (IndexedDB, store.queue) – sonst kennte die neu geladene Seite noch das alte.
    this.resetting = Promise.allSettled([this.avatars.clear(), Promise.resolve().then(() => this.store.queue)]).then(() => this.emit('reset'));
    return this.resetting;
  }

  /** „Abmelden“: dem Handy Bescheid geben, dann alles löschen, was dieser Browser gespeichert hat. */
  async logout() {
    const session = this.endpoint?.session;
    this.endpoint?.unlink({ notify: true });
    this.closeChatNotes();
    this.closeFeedNotes();
    if (session) await Promise.race([new Promise((resolve) => session.once('close', resolve)), sleep(2500)]);
    this.shutdown();
    this.drafts.discard();
    this.local.clear();
    this.cache.clear();
    await WebStore.wipe();
    this.emit('logout');
  }

  // ---------------------------------------------------------------- window.meshup

  createApi() {
    const c = this;
    const call = (fn) => async (...args) => {
      await c.ready;
      try {
        return await fn(...args);
      } catch (e) {
        throw new Error(c.errorMessage(e));
      }
    };
    const on = (name) => (cb) => c.on(name, cb);
    const describeAll = (list) => Array.from(list || []).slice(0, 30).map((f) => c.local.describe(f));
    const source = (it) => {
      const file = it.token ? c.local.file(it.token) : null;
      if (it.token && !file) throw Object.assign(new Error(c.texts.FILE_GONE), { code: 'FILE_GONE' });
      return file ? { file, name: it.name } : { bytes: it.bytes, name: it.name };
    };
    const media = async (ref, name, wait) => c.downloads.get(c.phone(), ref, name, { wait });
    return Object.freeze({
      state: call(() => c.state()),
      rpc: call(async (t, params) => {
        const session = c.phone();
        if (session.silentFor() > PROBE_AFTER_SILENCE_MS) session.probe();
        return session.request(String(t), params || {});
      }),
      unlink: call(() => c.logout()),
      refreshPairing: call(() => {
        c.endpoint.rotateSecret();
        return c.state();
      }),
      // QR-Code zum Koppeln eines anderen Handys (Dialog „Anderes Handy koppeln“) – ab dann auch im Zustand.
      pairingQr: call(async () => {
        c.qrWanted = true;
        return c.qrSvg(c.endpoint.pairing().uri);
      }),
      wakePhone: call(async () => {
        c.waker.reset();
        await c.wakePhone({ user: true });
        return c.state();
      }),
      notify: (n) => {
        // Feed (Stufe 63, renderer/feed.js onFeedNotice): je Beitrag und Art eine (tag); der Klick öffnet den Beitrag bzw. den
        // Feed des Kontos.
        if (n && n.feed && typeof n.feed === 'object' && n.tag) {
          const target = { author: n.feed.author, id: n.feed.id, key: n.feed.key };
          // Kommentar, Antwort, Erwähnung: mit Knöpfen „Gefällt mir“/„Antworten“, wo der Browser sie kann (showFeedNote).
          if (n.act && c.canNoteActions()) {
            c.showFeedNote(n, target).then((shown) => {
              if (!shown) c.showNotification({ title: n.title, body: n.body, avatarId: n.avatarId, silent: !!n.silent, tag: String(n.tag).slice(0, 200), renotify: true, onClick: () => c.emit('openFeed', target) });
            });
            return;
          }
          c.showNotification({ title: n.title, body: n.body, avatarId: n.avatarId, silent: !!n.silent, tag: String(n.tag).slice(0, 200), renotify: true, onClick: () => c.emit('openFeed', target) });
          return;
        }
        if (!n || !n.chat) return;
        c.notifyChat({ title: n.title, body: n.body, avatarId: n.avatarId, chat: String(n.chat), thread: n.thread ? String(n.thread) : null, key: n.key ? String(n.key) : null, silent: !!n.silent });
      },
      closeNotifications: (chat) => c.closeChatNotes(chat == null ? null : String(chat)),
      badge: (count) => {
        const n = Math.max(0, Number(count) || 0);
        document.title = n ? `(${n}) MeshUp` : 'MeshUp';
        if (n) navigator.setAppBadge?.(n).catch(() => {});
        else navigator.clearAppBadge?.().catch(() => {});
      },
      openExternal: (url) => {
        try {
          const u = new URL(String(url));
          if (u.protocol === 'https:' || u.protocol === 'http:') window.open(u.toString(), '_blank', 'noopener,noreferrer');
        } catch {
          // keine gültige Adresse
        }
      },
      onState: on('state'),
      onEvent: on('event'),
      onOpenChat: on('openChat'),
      onOpenFeed: on('openFeed'),
      onFeedNoteAction: on('feedNoteAction'),
      onFocus: on('focus'),

      // Dateien: Im Browser gibt es keine Pfade. Abgelegte Dateien bekommen eine Kennung statt eines Pfads – so
      // werden auch große Videos beim Senden stückweise gelesen statt ganz in den Speicher.
      pathOf: (file) => (file instanceof Blob ? `web-file:${c.local.add(file)}` : ''),
      registerPaths: async (paths) =>
        (Array.isArray(paths) ? paths : [])
          .map((p) => /^web-file:([0-9a-f]+)$/.exec(String(p))?.[1])
          .map((token) => token && c.local.file(token))
          .filter(Boolean)
          .slice(0, 30)
          .map((f) => c.local.describe(f)),
      // Gesendet bzw. verworfen (renderer/media.js releaseFiles): Der Speicher hielte die Datei sonst bis zum Neuladen.
      releaseFiles: (tokens) => c.local.release(tokens),
      pickFiles: async (opts = {}) => describeAll(await files.pickFiles(opts)),
      clipboardFiles: async () => {
        try {
          for (const item of (await navigator.clipboard?.read?.()) || []) {
            const type = item.types.find((x) => x === 'image/png') || item.types.find((x) => /^image\//.test(x));
            if (type) return { files: [], image: new Uint8Array(await (await item.getType(type)).arrayBuffer()) };
          }
        } catch {
          // keine Erlaubnis – dann eben nichts
        }
        return { files: [], image: null };
      },
      copyImage: call(async (data) => {
        const bitmap = await createImageBitmap(new Blob([data]));
        const canvas = document.createElement('canvas');
        canvas.width = bitmap.width;
        canvas.height = bitmap.height;
        canvas.getContext('2d').drawImage(bitmap, 0, 0);
        bitmap.close();
        const png = await new Promise((resolve) => canvas.toBlob(resolve, 'image/png'));
        await navigator.clipboard.write([new ClipboardItem({ 'image/png': png })]);
      }),
      copyText: call((text) => navigator.clipboard.writeText(String(text ?? ''))),
      // QR-Code zu einem Text als SVG-Adresse (Feed, Stufe 64: „Folge mir“-Link) – die Bibliothek kommt wie beim Koppeln nach.
      textQr: call(async (text) => {
        const value = String(text ?? '').slice(0, 2000);
        if (!value) throw new Error('Kein Text');
        const QRCode = await qrLibrary();
        const svg = await QRCode.toString(value, { type: 'svg', margin: 1, errorCorrectionLevel: 'Q', color: { dark: '#111b21', light: '#ffffff' } });
        return `data:image/svg+xml;charset=utf-8,${encodeURIComponent(svg)}`;
      }),
      // at (Stufe 30): planen statt gleich senden – dieselben Uploads, dann „scheduleMedia“. thread (Stufe 36): im Thread.
      // viewOnce (Stufe 48): „Einmal ansehen“.
      sendMedia: call(async ({ chat, items, quality, replyTo, at, thread, viewOnce }) => {
        const session = c.phone();
        const list = (Array.isArray(items) ? items : []).slice(0, 30);
        const total = list.reduce((n, it) => n + (Number(it.size) || 0), 0);
        const uploaded = [];
        let done = 0;
        for (const it of list) {
          const base = done;
          const r = await files.upload(session, source(it), (sent) => c.emit('transfer', { chat, kind: 'upload', sent: base + sent, total }));
          done += r.size;
          // trimStartMs/trimEndMs (Stufe 19): Abschnitt eines Videos, ältere Handys überlesen sie.
          uploaded.push({ upload: r.upload, size: r.size, name: it.name, mime: it.mime, as: it.as, caption: it.caption || null, ...trimOf(it), ...mentionsOf(it) });
        }
        c.emit('transfer', { chat, kind: 'upload', done: true });
        const inThread = thread ? { thread: String(thread) } : {};
        // viewOnce (Stufe 48): „Einmal ansehen“ für genau ein Foto bzw. Video – ältere Handys überlesen es.
        const once = viewOnce === true ? { viewOnce: true } : {};
        if (at) return session.request('scheduleMedia', { chat, quality, replyTo: replyTo || null, ...inThread, ...once, items: uploaded, at });
        return session.request('sendMedia', { chat, quality, replyTo: replyTo || null, ...inThread, ...once, items: uploaded });
      }),
      sendVoice: call(async ({ chat, bytes: data, durationMs, waveform, replyTo, thread }) => {
        const session = c.phone();
        const r = await files.upload(session, { bytes: data, name: 'voice.webm' });
        return session.request('sendVoice', { chat, upload: r.upload, size: r.size, durationMs, waveform, replyTo: replyTo || null, ...(thread ? { thread: String(thread) } : {}) }, 60000);
      }),
      postStoryImage: call(async ({ token, bytes: data, name, mime, size, caption, alsoNet, trimStartMs, trimEndMs, overlays, strokes, overlay, music, linkCard }) => {
        const session = c.phone();
        // Fortschritt wie beim Senden im Chat (Ring an „Mein Status“, renderer/sendview.js): story statt chat.
        const r = await files.upload(session, source({ token, bytes: data, name: name || 'status.png' }), (sent) => c.emit('transfer', { story: true, kind: 'upload', sent, total: size || data?.length || sent }));
        // Stufe 68: das fertig gezeichnete, durchsichtige Bild über dem Video.
        const over = overlay ? await files.upload(session, { bytes: overlay, name: 'overlay.png' }) : null;
        c.emit('transfer', { story: true, kind: 'upload', done: true });
        // alsoNet (Stufe 12): auch als Status im Netz einer Bridge; mime (Stufe 18): Videos als Video-Status – das Handy
        // rechnet sie erst um (bis zu 5 Minuten warten). Ältere Handys überlesen beides. overlays/strokes (Stufe 40): Ebenen
        // vom Status-Editor (renderer/storyeditor.js) als Daten, nur noch für Videos an Handys unter Stufe 68. Ab da: overlay
        // (Bild über dem Video), music (Titel und Ausschnitt als Ton) und linkCard: false (Bild einer Farbfläche ohne Linkkarte).
        return session.request('storyPost', { upload: r.upload, size: r.size, caption: caption || null, ...(mime ? { mime } : {}), ...trimOf({ trimStartMs, trimEndMs }), ...(alsoNet ? { alsoNet: true } : {}), ...storyLayersOf({ overlays, strokes }), ...(over ? { overlay: over.upload, overlaySize: over.size } : {}), ...storyMusicOf(music), ...(linkCard === false ? { linkCard: false } : {}) }, 300000);
      }),
      // Feed (Stufe 62, renderer/feed.js): Fotos (bis zu vier) bzw. ein Video hochladen, dann der Beitrag bzw. Kommentar.
      // Stufe 63: mentions und trimStartMs/trimEndMs gehen mit. Stufe 65: poll = Umfrage am Beitrag; mit at wird der Beitrag
      // für diesen Zeitpunkt geplant („schedule“) statt gepostet.
      feedPost: call(async ({ text, files: list, reply, quote, mentions, trimStartMs, trimEndMs, poll, at, scheduled }) => {
        const session = c.phone();
        const items = (Array.isArray(list) ? list : []).slice(0, 4);
        const total = items.reduce((n, it) => n + (Number(it.size) || it.bytes?.length || 0), 0);
        const uploads = [];
        let done = 0;
        for (const it of items) {
          const base = done;
          const r = await files.upload(session, source({ token: it.token, bytes: it.bytes, name: it.name || 'feed.jpg' }), (sent) => c.emit('transfer', { feed: true, kind: 'upload', sent: base + sent, total }));
          done += r.size;
          uploads.push({ upload: r.upload, size: r.size, ...(it.mime ? { mime: String(it.mime) } : {}) });
        }
        c.emit('transfer', { feed: true, kind: 'upload', done: true });
        const more = { ...mentionsOf({ mentions }), ...trimOf({ trimStartMs, trimEndMs }), ...feedPollOf(poll) };
        // Stufe 66: mit scheduled ersetzen die Uploads die Medien dieses geplanten Beitrags („editScheduled“).
        if (at != null && scheduled) return session.request('feed', { action: 'editScheduled', scheduled: String(scheduled), text: text || null, at: Number(at), uploads, ...more }, 300000);
        if (at != null) return session.request('feed', { action: 'schedule', text: text || null, at: Number(at), uploads, ...more }, 300000);
        return session.request('feed', { action: 'send', text: text || null, uploads, ...(reply ? { reply } : {}), ...(quote ? { quote } : {}), ...more }, 300000);
      }),
      // Eigenes Profilbild (Stufe 16): hochladen, das Handy schneidet zu und verteilt es wie in der App.
      setProfilePhoto: call(async ({ token, bytes: data, name }) => {
        const session = c.phone();
        const r = await files.upload(session, source({ token, bytes: data, name: name || 'profile.png' }));
        return session.request('profileSet', { avatarUpload: r.upload }, 60000);
      }),
      mediaFile: call(async (ref, name) => ({ url: (await media(ref, name, false)).url })),
      // Bild vom Handy als blob:-Adresse samt Blob; Profilbilder übers Neuladen hinweg gemerkt (avatars.js).
      mediaCached: call((t, params) => c.mediaCached(String(t), params)),
      // Bytes einer Datei vom Handy (etwa „Bild kopieren“ bei einem Foto als Datei) – aus dem Speicher bzw. geladen.
      mediaBytes: call(async (ref, name) => new Uint8Array(await (await media(ref, name, false)).blob.arrayBuffer())),
      // Kachel der Karte (Stufe 24) vom Handy als blob:-Adresse; {off: true}, wenn Kartenausschnitte dort aus sind.
      mapTile: call(async (z, x, y) => {
        try {
          const r = await c.phone().request('mapTile', { z, x, y });
          return { url: URL.createObjectURL(new Blob([bytes.fromBase64(r.data || '')], { type: r.mime || 'image/png' })) };
        } catch (e) {
          if (e?.code === 'MAPS_OFF') return { off: true };
          throw e;
        }
      }),
      // Datei vom Handy als Anhang wie eine vom Computer (Bytes, eigene blob:-Adresse) – etwa als Status.
      mediaLocal: call(async (ref, name) => {
        const entry = await media(ref, name, false);
        const bytes = new Uint8Array(await entry.blob.arrayBuffer());
        return { bytes, name, size: bytes.length, mime: entry.blob.type, url: URL.createObjectURL(entry.blob) };
      }),
      // Videos und Musik: Im Browser erst ganz geladen (Fortschritt über onTransfer), dann aus dem Speicher.
      mediaStream: call(async (ref, name) => {
        const cached = c.cache.get(ref, name);
        const entry = cached || (await media(ref, name, true));
        return { url: entry.url, size: entry.size, received: entry.size, complete: true };
      }),
      cancelMedia: call((ref, name) => c.downloads.cancel(ref, name)),
      openFile: call(async (ref, name) => {
        const entry = await media(ref, name, false);
        if (VIEWABLE.test(entry.blob.type)) window.open(entry.url, '_blank');
        else {
          files.saveBlob(entry.blob, name);
          c.cache.release(ref, name);
        }
      }),
      saveFile: call(async (ref, name, cacheName) => {
        const saved = files.saveBlob((await media(ref, cacheName || name, false)).blob, name);
        // Große Dateien nach dem Speichern gleich frei (saveBlob hat seine eigene Adresse).
        c.cache.release(ref, cacheName || name);
        return saved;
      }),
      saveBytes: call(async (data, name) => files.saveBlob(new Blob([data], { type: mimeOf(name) }), name)),
      // Kontakt bzw. Termin (Karte): als .vcf/.ics herunterladen – das System öffnet sie mit der passenden App.
      openBytes: call(async (data, name) => {
        if (!/\.(vcf|ics)$/i.test(String(name || ''))) throw new Error('Nur .vcf und .ics');
        const type = /\.ics$/i.test(name) ? 'text/calendar' : 'text/vcard';
        files.saveBlob(new Blob([data], { type }), name);
      }),
      showFile: () => {},
      onTransfer: on('transfer'),

      // Anrufe: wie am Computer (renderer/call.js); Bildschirm teilen wählt der Browser selbst aus.
      callAudio: (data) => c.calls.sendAudio(data),
      callVideo: (fragments) => c.calls.sendVideo(fragments),
      onCallMedia: on('callMedia'),
      onScreenPick: () => () => {},
      screenPicked: () => {},

      // Nur im Browser: Entwürfe überstehen das Neuladen.
      drafts: () => c.drafts,
    });
  }
}

module.exports = { WebClient, browserName, callsSupported, DraftMap };
