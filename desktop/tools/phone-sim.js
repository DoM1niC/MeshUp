'use strict';

/**
 * Simuliert die Handy-Seite (wie DesktopLink.kt/DesktopBridge.kt): verbindet sich mit dem
 * Computer, koppelt per QR-Inhalt und beantwortet Anfragen mit Beispieldaten. Für Tests und um
 * die Oberfläche ohne echtes Handy auszuprobieren:
 *
 *   node tools/phone-sim.js 'meshup://link?k=…&s=…&a=…&n=…&v=1' [--incoming] [--video] [--group] [--videos]
 *
 * Anrufe gehen auch (vereinfacht): Gewählte klingeln kurz und nehmen an, mit --incoming ruft
 * nach drei Sekunden „Lucas“ an (--video: als Videoanruf, --group: die Gruppe „Schweden 2026“).
 * Ton und Bild kommen als Echo zurück – im Gruppen-Videoanruf das eigene Bild von jedem, der drin ist.
 * Mit --sos meldet „Lucas“ nach zwei Sekunden einen Notruf (Ereignis „sos“), der nach einer Minute endet.
 *
 * Mit --videos hat der Chat „Mama“ Videos (mit ffmpeg erzeugt, H.264 + AAC, in desktop/build-test/
 * phone-sim): ein kurzes, ein hohes, ein GIF-artiges ohne Ton, ein langes, das langsam kommt, und
 * eins, das erst aufs Handy geladen werden muss. Dateien gehen in Stücken wie in DesktopApi.kt.
 */
const fs = require('node:fs');
const net = require('node:net');
const path = require('node:path');
const { execFileSync } = require('node:child_process');
const { KeyPair, HandshakeState, EMPTY } = require('../src/main/noise');
const { Reader, frame, MAGIC, PROLOGUE } = require('../src/main/link');

const CHUNK = 60000;
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

function parsePairing(uri) {
  const u = new URL(uri);
  if (u.protocol !== 'meshup:' || u.hostname !== 'link') throw new Error('Kein Kopplungs-Link');
  const p = u.searchParams;
  return {
    key: Buffer.from(p.get('k'), 'base64url'),
    secret: Buffer.from(p.get('s'), 'base64url'),
    addresses: (p.get('a') || '').split(',').filter(Boolean),
    // r=1: auch (bzw. nur) über den Mesh-Node erreichbar – MeshUp im Browser.
    relay: p.get('r') === '1',
    name: p.get('n') || 'Computer',
  };
}

/**
 * Verbindet sich als Handy. secret = null für eine bereits gekoppelte Verbindung; features geht
 * zusätzlich ins Hello (z. B. {calls: 1} für Anrufe über den Computer, {api: 4, appVersion, push}).
 * setSilent(true) lässt das Handy verstummen (keine Pongs, keine Antworten) – wie ein Handy, das
 * eingeschlafen ist, während die Verbindung offen bleibt. Statt address geht auch ein schon offener
 * socket – etwa ein Tunnel über den Mesh-Node (connectViaRelay).
 */
async function connectPhone({ address, socket: given = null, desktopKey, identity, secret, name = 'Testhandy', handler = () => ({}), features = {} }) {
  let socket = given;
  if (!socket) {
    const [host, port] = [address.slice(0, address.lastIndexOf(':')), Number(address.slice(address.lastIndexOf(':') + 1))];
    socket = net.connect({ host, port });
    await new Promise((resolve, reject) => {
      socket.once('connect', resolve);
      socket.once('error', reject);
    });
  }
  const reader = new Reader(socket);
  socket.write(MAGIC);
  const hs = new HandshakeState({ initiator: true, prologue: PROLOGUE, s: identity });
  socket.write(frame(hs.writeMessage()));
  const info = JSON.parse(hs.readMessage(await reader.readFrame()).toString() || '{}');
  if (!hs.remoteStaticKey.equals(desktopKey)) throw new Error('Unerwarteter Desktop-Schlüssel');
  const hello = { ...features, name, secret: secret ? secret.toString('base64url') : null, version: 1 };
  socket.write(frame(hs.writeMessage(Buffer.from(JSON.stringify(hello)))));
  const { send, recv } = hs.split();

  const write = (message) => {
    if (socket.destroyed) return;
    const bytes = Buffer.from(JSON.stringify(message));
    let offset = 0;
    do {
      const n = Math.min(CHUNK, bytes.length - offset);
      const plain = Buffer.alloc(1 + n);
      plain[0] = offset + n >= bytes.length ? 1 : 0;
      bytes.copy(plain, 1, offset, offset + n);
      socket.write(frame(send.encryptWithAd(EMPTY, plain)));
      offset += n;
    } while (offset < bytes.length);
  };

  const listeners = new Set();
  let silent = false;
  // Wie DesktopBridge.kt ab Stufe 9: Meldet sich der Computer ab ({t: 'unlinked'}), vergisst ihn das Handy.
  let unlinkedByComputer = false;
  const closed = (async () => {
    try {
      for (;;) {
        const parts = [];
        for (;;) {
          const plain = recv.decryptWithAd(EMPTY, await reader.readFrame());
          parts.push(plain.subarray(1));
          if (plain[0] & 1) break;
        }
        const m = JSON.parse(Buffer.concat(parts).toString());
        listeners.forEach((l) => l(m));
        if (m.t === 'unlinked') {
          unlinkedByComputer = true;
          socket.destroy();
          break;
        }
        if (silent) continue;
        if (m.t === 'ping') write({ t: 'pong' });
        else if (m.t !== 'pong' && typeof m.id === 'number') {
          // Wie DesktopBridge.kt: jede Anfrage für sich – ein langsames Dateistück hält die anderen nicht auf.
          Promise.resolve()
            .then(() => handler(m))
            .then(
              (r) => write({ ...r, id: m.id, ok: true }),
              // Ab Stufe 4 mit Code (z. B. UNKNOWN_REQUEST), ältere Apps nur mit Text.
              (e) => write({ id: m.id, ok: false, error: e.message, ...(e.code ? { code: e.code } : {}) }),
            );
        }
      }
    } catch (e) {
      return e;
    }
  })();
  return {
    info,
    send: write,
    onMessage: (l) => listeners.add(l),
    setSilent: (v) => {
      silent = !!v;
    },
    close: () => socket.destroy(),
    closed,
    socket,
    get unlinkedByComputer() {
      return unlinkedByComputer;
    },
  };
}

/**
 * Am Mesh-Node angemeldet bleiben wie das Handy (RelayTransport.kt): Steuerverbindung per TCP mit dem eigenen
 * Schlüssel, den Computer bzw. Browser beobachten (watch), Erreichbarkeit verfolgen. tunnel() fragt einen Tunnel
 * an (connect), öffnet die Datenverbindung und liefert den Socket – darin dann connectPhone({socket}).
 */
async function phoneAtRelay({ host, port, identity, watch = [] }) {
  const { RelayControl, MAGIC_DATA } = require('../src/shared/relay');
  const dial = () =>
    new Promise((resolve, reject) => {
      const s = net.connect({ host, port });
      s.once('connect', () => resolve(s));
      s.once('error', reject);
    });
  const control = await RelayControl.connect(await dial(), identity);
  const online = new Set();
  const changes = new Set();
  control.on('message', (m) => {
    if (m.t === 'online') {
      online.clear();
      (m.keys || []).forEach((k) => online.add(k));
    } else if (m.t === 'presence') {
      if (m.online) online.add(m.key);
      else online.delete(m.key);
    } else {
      return;
    }
    changes.forEach((fn) => fn());
  });
  control.send({ t: 'watch', keys: watch });
  return {
    control,
    online,
    /** Wartet, bis key am Node erreichbar ist (gegenseitig beobachtet). */
    waitOnline(key, timeoutMs = 10000) {
      if (online.has(key)) return Promise.resolve();
      return new Promise((resolve, reject) => {
        const timer = setTimeout(() => {
          changes.delete(check);
          reject(new Error(`${key.slice(0, 8)} nicht am Mesh-Node`));
        }, timeoutMs);
        function check() {
          if (!online.has(key)) return;
          clearTimeout(timer);
          changes.delete(check);
          resolve();
        }
        changes.add(check);
      });
    },
    async tunnel(key) {
      const reply = await control.request({ t: 'connect', key });
      if (!reply || reply.t !== 'ready') throw new Error(`Kein Tunnel zu ${key.slice(0, 8)} (${reply?.t || 'keine Antwort'})`);
      const socket = await dial();
      socket.write(Buffer.concat([MAGIC_DATA, Buffer.from(reply.token, 'base64')]));
      return socket;
    },
    close: () => control.close(),
  };
}

const VIDEO_PROFILE = { width: 640, height: 480, fps: 24, bitrate: 800000, maxPacket: 49152 };
const GROUP_PROFILE = { width: 480, height: 360, fps: 20, bitrate: 450000, maxPacket: 49152 };
/** Mitglieder der Demo-Gruppe „Schweden 2026“ (ohne mich). */
const GROUP_MEMBERS = [
  { key: 'd4'.repeat(32), name: 'Tom' },
  { key: 'c3'.repeat(32), name: 'Steven' },
  { key: 'a1'.repeat(32), name: 'Lucas' },
];

/**
 * Anrufe zum Ausprobieren – der CallManager des Handys stark vereinfacht (Protokoll: Ereignis
 * „call“, Anfragen callStart … callSignal). Ton und Bild des Computers kommen als Echo zurück.
 */
class DemoCalls {
  constructor(chats) {
    this.chats = chats;
    this.phone = null;
    this.call = null;
    this.connectedAt = null;
    this.timers = [];
  }

  attach(phone) {
    this.phone = phone;
    phone.onMessage((m) => {
      const c = this.call;
      if (!c?.here || c.phase !== 'connected') return;
      const k = c.peerKey || c.participants?.[0]?.key || 'echo';
      if (m.t === 'ca') phone.send({ t: 'event', e: 'ca', k, d: m.d });
      else if (m.t === 'cv') {
        // Gruppe: jeder mit Kamera schickt (scheinbar) dasselbe Bild – je Absender eigene Nummern, wie echt.
        const from = c.group ? c.participants.filter((p) => p.state === 'joined' && p.camera).map((p) => p.key) : [k];
        for (const key of from) for (const d of m.f) phone.send({ t: 'event', e: 'cv', k: key, d });
      }
    });
  }

  set(call) {
    this.call = call;
    this.phone.send({ t: 'event', e: 'call', call });
  }

  update(patch) {
    if (patch.phase === 'connected' && !this.connectedAt) this.connectedAt = Date.now();
    this.set({ ...this.call, ...patch, elapsed: this.connectedAt ? Date.now() - this.connectedAt : null });
  }

  later(ms, fn) {
    this.timers.push(setTimeout(fn, ms));
  }

  end(reason) {
    this.timers.forEach(clearTimeout);
    this.timers = [];
    this.update({ phase: 'ended', endReason: reason, here: false });
    this.connectedAt = null;
    this.later(1500, () => this.set(null));
  }

  /** Anruf zu einem Chat; Gruppen mit den gewählten (members) bzw. den ersten zwei Mitgliedern. */
  create(chatId, { video = false, outgoing = true, here = true, members = null } = {}) {
    const chat = this.chats.find((c) => c.id === chatId);
    if (!chat) throw new Error('Chat nicht gefunden');
    if (this.call) throw new Error('Es läuft bereits ein Anruf');
    const group = !!chat.group;
    const invited = members ? GROUP_MEMBERS.filter((m) => members.includes(m.key)) : GROUP_MEMBERS.slice(0, 2);
    if (group && video && invited.length > 3) throw new Error('Gruppen-Videoanrufe gehen mit höchstens 4 Teilnehmern');
    const participants = group ? invited.map((m, i) => ({ key: m.key, name: m.name, avatar: null, state: outgoing ? 'ringing' : i === 0 ? 'joined' : 'ringing', camera: false })) : [];
    const profile = video ? (group ? GROUP_PROFILE : VIDEO_PROFILE) : null;
    return { id: `demo-${Date.now()}`, phase: outgoing ? 'calling' : 'incoming', outgoing, video, group, chat: chat.id, name: chat.title, avatar: chat.avatarId, peerKey: group ? null : chat.peerKey, caller: group && !outgoing ? 'Tom' : null, participants, elapsed: null, muted: false, device: here ? 'desktop' : 'phone', here, cameraOn: video, screenSharing: false, remoteCamera: false, remotePaused: false, transport: 'WLAN', profile, endReason: null };
  }

  connect(here) {
    const c = this.call;
    const participants = c.participants.map((p, i) => {
      const state = i === 0 ? 'joined' : p.state;
      return { ...p, state, camera: c.video && state === 'joined' };
    });
    this.update({ phase: 'connected', here, device: here ? 'desktop' : 'phone', remoteCamera: c.video, participants });
    // Im Gruppenanruf kommt der Zweite etwas später dazu.
    if (c.group && participants.length > 1) {
      this.later(4000, () => {
        if (!this.call || this.call.phase !== 'connected') return;
        this.update({ participants: this.call.participants.map((p) => ({ ...p, state: 'joined', camera: this.call.video })) });
      });
    }
  }

  /** Eingehender Anruf (Handy und Computer klingeln). */
  ring(chatId, video) {
    this.set(this.create(chatId, { video, outgoing: false, here: false }));
    this.later(45000, () => this.call?.phase === 'incoming' && this.end('Verpasst'));
  }

  handle(req) {
    const c = this.call;
    switch (req.t) {
      case 'callStart':
        this.set(this.create(req.chat, { video: !!req.video, members: Array.isArray(req.members) ? req.members : null }));
        this.later(800, () => this.update({ phase: 'ringing' }));
        this.later(3000, () => this.connect(true));
        break;
      case 'callJoin':
        this.set(this.create(req.chat, { outgoing: false }));
        this.connect(true);
        break;
      case 'callAccept':
        if (c?.phase !== 'incoming') throw new Error('Kein eingehender Anruf');
        this.call = { ...c, cameraOn: c.video && !!req.camera };
        this.connect(true);
        break;
      case 'callDecline':
        this.end('Abgelehnt');
        break;
      case 'callHangUp':
        if (!c) throw new Error('Kein Anruf');
        this.end('Anruf beendet');
        break;
      case 'callTake':
        this.update({ here: true, device: 'desktop' });
        break;
      case 'callTransfer':
        this.update({ here: false, device: 'phone' });
        break;
      case 'callMute':
        this.update({ muted: !!req.muted });
        break;
      case 'callCamera':
        // Wie DesktopCalls/CallManager: on = es kommt Bild, screen = es ist der geteilte Bildschirm.
        this.update({ cameraOn: !!req.on && !req.screen, screenSharing: !!req.on && !!req.screen });
        break;
      case 'callSignal':
        break;
      default:
        throw new Error('Unbekannte Anfrage');
    }
    return {};
  }
}

/** Blockgröße wie FileTransfers.chunkSizeFor in der App: höchstens 4096 Blöcke, je 256–512 KiB. */
function chunkSizeFor(size) {
  const rounded = Math.ceil(Math.ceil(size / 4096) / 65536) * 65536;
  return Math.min(512 * 1024, Math.max(256 * 1024, rounded));
}

/**
 * Dateien der simulierten Nachrichten wie DesktopApi.kt: fileInfo, fileChunk (mit wait: auf fehlende
 * Stücke kurz warten wie neuere Apps), download und media mit thumb. Je Datei lässt sich einstellen,
 * wie langsam Stücke kommen (delayMs, auch je Stück als Funktion) und ob sie schon auf dem Handy ist
 * (onPhone: false – nach download kommt dann alle phoneMs ein Stück dazu; onChange meldet das, z. B.
 * für „messages“). audio (true/false) meldet wie neuere Apps, ob ein Video Ton hat – erst, wenn es
 * ganz auf dem Handy ist; ohne audio wie ältere Apps (der Computer erkennt es beim Abspielen).
 */
class DemoFiles {
  constructor(onChange = () => {}) {
    this.files = new Map();
    this.onChange = onChange;
    /** Alle Anfragen nach Dateien (zum Prüfen in Tests). */
    this.log = [];
  }

  add(id, { bytes, name, mime = 'video/mp4', thumb = null, w = 0, h = 0, ms = 0, delayMs = 0, onPhone = true, phoneMs = 200, own = false, audio = null }) {
    const chunkSize = chunkSizeFor(bytes.length);
    const chunks = Math.max(1, Math.ceil(bytes.length / chunkSize));
    this.files.set(id, { bytes, name, mime, thumb, w, h, ms, delayMs, chunkSize, chunks, have: onPhone ? chunks : 0, wanted: false, phoneMs, own, audio, timer: null });
  }

  /** „file“ im Nachrichten-JSON wie messageJson in DesktopApi.kt. */
  json(id) {
    const f = this.files.get(id);
    const complete = f.have >= f.chunks;
    return { name: f.name, size: f.bytes.length, mime: f.mime, complete, have: f.have, chunks: f.chunks, own: f.own, wanted: f.wanted, thumb: !!f.thumb, w: f.w, h: f.h, ms: f.ms, audio: complete ? f.audio : null };
  }

  /** Antwort auf eine Anfrage nach Dateien; undefined, wenn sie keine ist. */
  async handle(req) {
    const id = req.message;
    if (!['fileInfo', 'fileChunk', 'download', 'media'].includes(req.t) || !this.files.has(id)) return undefined;
    const f = this.files.get(id);
    this.log.push({ t: req.t, id, index: req.index, wait: req.wait, at: Date.now() });
    switch (req.t) {
      case 'fileInfo':
        return { name: f.name, mime: f.mime, size: f.bytes.length, chunkSize: f.chunkSize, chunks: f.chunks, have: f.have, complete: f.have >= f.chunks, wanted: f.wanted };
      case 'download':
        if (f.have < f.chunks && !f.timer) {
          f.wanted = true;
          f.timer = setInterval(() => {
            f.have = Math.min(f.chunks, f.have + 1);
            if (f.have >= f.chunks) {
              clearInterval(f.timer);
              f.wanted = false;
            }
            this.onChange(id);
          }, f.phoneMs);
          this.onChange(id);
        }
        return {};
      case 'media':
        if (!req.thumb || !f.thumb) throw new Error('Nur auf dem Handy verfügbar');
        return { mime: 'image/jpeg', data: f.thumb.toString('base64') };
      default: {
        const index = Number(req.index) || 0;
        const delay = typeof f.delayMs === 'function' ? f.delayMs(index) : f.delayMs;
        if (delay) await sleep(delay);
        // Wie die vorgeschlagene Ergänzung in DesktopApi.kt: höchstens 10 s auf das Stück warten.
        for (const until = Date.now() + 10000; req.wait && index >= f.have && Date.now() < until; ) await sleep(50);
        if (index >= f.have) throw new Error('Die Datei ist noch nicht vollständig auf dem Handy');
        return { index, data: f.bytes.subarray(index * f.chunkSize, (index + 1) * f.chunkSize).toString('base64') };
      }
    }
  }

  stop() {
    for (const f of this.files.values()) clearInterval(f.timer);
  }
}

/**
 * Videos für Tests und --videos, mit ffmpeg erzeugt (H.264 + AAC, moov vorn) und je ein Vorschaubild
 * wie vom Handy (JPEG). Liegen sie schon in dir, werden sie wiederverwendet. Liefert je Name
 * {bytes, thumb, w, h, ms}.
 */
function makeDemoVideos(dir) {
  fs.mkdirSync(dir, { recursive: true });
  const ffmpeg = (args) => execFileSync('ffmpeg', ['-hide_banner', '-loglevel', 'error', '-y', ...args]);
  const tone = (freq) => ['-f', 'lavfi', '-i', `sine=frequency=${freq}:sample_rate=48000`];
  const h264 = (bitrate) => ['-c:v', 'libx264', '-preset', 'veryfast', '-pix_fmt', 'yuv420p', '-b:v', bitrate, '-g', '30', '-movflags', '+faststart'];
  // Feste Bitrate (mit Füllbytes) – das Testbild allein wäre viel kleiner, zum Streamen soll es Stücke geben.
  const cbr = (bitrate) => [...h264(bitrate), '-minrate', bitrate, '-maxrate', bitrate, '-bufsize', bitrate, '-x264-params', 'nal-hrd=cbr'];
  const specs = {
    // Kurz, mit Ton; testsrc zeigt eine laufende Bildnummer – so sieht man auf Bildschirmfotos, dass es läuft.
    'clip.mp4': { w: 640, h: 360, ms: 8000, args: ['-f', 'lavfi', '-i', 'testsrc=size=640x360:rate=30', ...tone(440), '-t', '8', ...h264('900k'), '-c:a', 'aac', '-b:a', '96k'] },
    // Hochkant wie vom Handy.
    'hoch.mp4': { w: 360, h: 640, ms: 6000, args: ['-f', 'lavfi', '-i', 'testsrc2=size=360x640:rate=30', ...tone(660), '-t', '6', ...h264('800k'), '-c:a', 'aac', '-b:a', '96k'] },
    // GIF-artig: kurz, ohne Ton.
    'gif.mp4': { w: 400, h: 400, ms: 3000, args: ['-f', 'lavfi', '-i', 'testsrc2=size=400x400:rate=25', '-t', '3', ...h264('500k'), '-an'] },
    // Lang und groß genug zum Streamen (etwa 40 Stücke).
    'lang.mp4': { w: 640, h: 360, ms: 40000, args: ['-f', 'lavfi', '-i', 'testsrc=size=640x360:rate=30', ...tone(330), '-t', '40', ...cbr('2000k'), '-c:a', 'aac', '-b:a', '96k'] },
  };
  const out = {};
  for (const [name, s] of Object.entries(specs)) {
    const file = path.join(dir, name);
    const thumb = `${file}.jpg`;
    if (!fs.existsSync(file)) ffmpeg([...s.args, file]);
    if (!fs.existsSync(thumb)) ffmpeg(['-ss', '1', '-i', file, '-frames:v', '1', '-vf', 'scale=320:-2', '-q:v', '5', thumb]);
    out[name] = { bytes: fs.readFileSync(file), thumb: fs.readFileSync(thumb), w: s.w, h: s.h, ms: s.ms };
  }
  return out;
}

/** Notrufe zum Ausprobieren – wie der SosManager des Handys (Ereignis „sos“, Anfragen sosAlerts/sosRespond). */
class DemoSos {
  constructor() {
    this.alerts = [];
    this.phone = null;
  }

  attach(phone) {
    this.phone = phone;
  }

  push() {
    this.phone?.send({ t: 'event', e: 'sos', alerts: this.alerts });
  }

  raise() {
    const now = Date.now();
    this.alerts = [
      { id: 'f0'.repeat(16), key: 'a1'.repeat(32), name: 'Lucas Brandt', contact: true, avatarId: null, text: 'Am Grat gestürzt, Knöchel verletzt', lat: 47.050312, lon: 8.309276, accuracy: 18, locatedAt: now, receivedAt: now, updatedAt: now, endedAt: 0, direct: true, nearby: false, hops: 0, response: 0 },
    ];
    this.push();
  }

  end() {
    this.alerts.forEach((a) => (a.endedAt = Date.now()));
    this.push();
  }

  handle(req) {
    if (req.t === 'sosAlerts') return { alerts: this.alerts };
    if (req.t === 'sosRespond') {
      const a = this.alerts.find((x) => x.id === req.sos);
      if (!a) throw new Error('Notruf nicht gefunden');
      a.response = Math.max(a.response, req.kind === 'coming' ? 2 : 1);
      this.push();
      return {};
    }
    throw new Error('Unbekannte Anfrage');
  }
}

/**
 * Beispieldaten, damit die Oberfläche etwas zeigt; calls = DemoCalls für Anrufe, sos = DemoSos für
 * Notrufe, files = DemoFiles mit Videos für „Mama“.
 */
function demoHandler(calls = null, sos = null, files = null) {
  const now = Date.now();
  const min = 60000;
  const chats = [
    { id: 'g1', title: 'Schweden 2026', group: true, avatarId: null, lastText: 'Tom: 😅', lastKind: 0, lastOutgoing: false, lastStatus: 3, lastTime: now - 3 * min, unread: 2, muted: false, pinned: true, favorite: false, online: false, status: null, typing: false },
    { id: 'aa11', title: 'Lucas Brandt', group: false, peerKey: 'a1'.repeat(32), avatarId: null, lastText: 'Bis morgen!', lastKind: 0, lastOutgoing: true, lastStatus: 3, lastTime: now - 42 * min, unread: 0, muted: false, pinned: false, favorite: true, online: true, status: 'online', typing: false },
    { id: 'bb22', title: 'Mama', group: false, peerKey: 'b2'.repeat(32), avatarId: null, lastText: '📷 Foto', lastKind: 1, lastOutgoing: false, lastStatus: 3, lastTime: now - 26 * 60 * min, unread: 0, muted: false, pinned: false, favorite: false, online: false, status: 'zuletzt online gestern um 21:14', typing: false },
    { id: 'cc33', title: 'Steven Burghardt', group: false, peerKey: 'c3'.repeat(32), avatarId: null, lastText: 'Lul. Nehm mit das ganze Ding', lastKind: 0, lastOutgoing: false, lastStatus: 3, lastTime: now - 3 * 24 * 60 * min, unread: 0, muted: true, pinned: false, favorite: false, online: false, status: '', typing: false },
    // Broadcast-Liste: Untertitel = Empfänger, keine Anrufe und Reaktionen.
    { id: 'bl11', title: '3 Empfänger', group: false, broadcast: true, avatarId: null, lastText: 'Grillen am Samstag um 18 Uhr – wer ist dabei?', lastKind: 0, lastOutgoing: true, lastStatus: 2, lastTime: now - 20 * min, unread: 0, muted: false, pinned: false, favorite: false, online: false, status: 'Lucas Brandt, Mama, Steven Burghardt', typing: false },
  ];
  const msg = (id, o) => ({ id, outgoing: false, sender: '', senderKey: '', kind: 0, text: '', time: now, status: 3, deleted: false, forwarded: false, system: false, image: null, voice: null, file: null, link: null, location: null, reply: null, reactions: [], ...o });
  // Umfragen wie DesktopApi.pollJson/pollVoters: Antworten und wer was wann gewählt hat (Schlüssel → Auswahl).
  const me = 'ab'.repeat(32);
  const people = new Map([[me, { key: me, name: 'Anna', avatarId: null, mine: true }], ...GROUP_MEMBERS.map((m) => [m.key, { key: m.key, name: m.name, avatarId: null, mine: false }])]);
  const polls = {
    p1: {
      question: 'Wann fahren wir los? 🚗',
      multiple: true,
      options: ['Freitag nach der Arbeit', 'Samstag ganz früh', 'Sonntag – dann aber mit dem großen Zelt, dem Gaskocher und allem, was dazugehört'],
      votes: new Map([
        [GROUP_MEMBERS[0].key, { choices: [0], at: now - 20 * min }],
        [GROUP_MEMBERS[1].key, { choices: [0, 2], at: now - 4 * min }],
        [GROUP_MEMBERS[2].key, { choices: [1], at: now - 20000 }],
      ]),
    },
    p2: {
      question: 'Pizza oder Pasta heute Abend?',
      multiple: false,
      // Eigene Umfrage (im Chat von „Du“): lässt sich beenden.
      own: true,
      options: ['Pizza 🍕', 'Pasta 🍝'],
      votes: new Map([[me, { choices: [0], at: now - 40 * min }], [GROUP_MEMBERS[2].key, { choices: [0], at: now - 41 * min }]]),
    },
  };
  const voted = (p) => [...p.votes].filter(([, v]) => v.choices.length).sort((a, b) => b[1].at - a[1].at);
  // Laufzeit und Ende wie in DesktopApi.pollJson (Stufe 6): endsAt, closedAt, canClose (eigene, offene).
  const ended = (p) => !!p.closedAt || (!!p.endsAt && p.endsAt <= Date.now());
  const pollJson = (p) => ({
    multiple: p.multiple,
    voters: voted(p).length,
    endsAt: p.endsAt || null,
    closedAt: p.closedAt || null,
    canClose: !!p.own && !p.closedAt,
    options: p.options.map((text, i) => {
      const by = voted(p).filter(([, v]) => v.choices.includes(i));
      return { text, count: by.length, mine: by.some(([k]) => k === me), recent: by.slice(0, 3).map(([k]) => people.get(k)) };
    }),
  });
  const pollOf = (id) => {
    if (!polls[id]) throw new Error('Umfrage nicht gefunden');
    return polls[id];
  };
  // Bitte um den Live-Standort wie in DesktopApi (Stufe 7): Stand je Anfrage, offen wird mit der Zeit abgelaufen.
  const LOCREQ_TEXT = '📍 Bitte teile deinen Live-Standort mit mir (Anhang → Standort → Live-Standort teilen).';
  const locreqs = {
    lr1: { state: 'open', until: now - 10 * min + 24 * 60 * min },
    lr2: { state: 'declined', until: now - 2 * 60 * min + 24 * 60 * min },
    lr3: { state: 'open', until: now - 5 * min + 24 * 60 * min },
  };
  const locreqState = (r) => (r.state === 'open' && r.until <= Date.now() ? 'expired' : r.state);
  const locreqJson = (m) => ({ state: locreqState(locreqs[m.id]), until: locreqs[m.id].until, canAnswer: !m.outgoing && locreqState(locreqs[m.id]) === 'open' });
  /** Eingehende, offene Anfrage – sonst wie DesktopApi „Die Anfrage ist nicht mehr offen“. */
  const openRequest = (id) => {
    const m = Object.values(messages).flat().find((x) => x.id === id);
    if (!m || m.outgoing || !locreqs[id] || locreqState(locreqs[id]) !== 'open') throw new Error('Die Anfrage ist nicht mehr offen');
    return locreqs[id];
  };
  const messages = {
    g1: [
      msg('s1', { system: true, kind: 2, text: 'Lucas hat die Gruppe „Schweden 2026“ erstellt', time: now - 2 * 24 * 60 * min }),
      msg('m1', { sender: 'Steven Burghardt', senderKey: 'cc33', text: 'Geil', time: now - 2 * 24 * 60 * min + min }),
      msg('m2', { sender: 'Tom Kälkert', senderKey: 'dd44', text: 'Wer bringt das Zelt mit? Packliste: https://3dns.eu/packliste', time: now - 30 * min }),
      msg('m3', { outgoing: true, sender: 'Du', text: 'Ich! Und den Gaskocher 🔥', time: now - 28 * min, reactions: [{ emoji: '👍', count: 2, mine: false }] }),
      msg('p1', { sender: 'Tom Kälkert', senderKey: 'dd44', kind: 7, text: polls.p1.question, time: now - 25 * min }),
      msg('m4', { sender: 'Steven Burghardt', senderKey: 'cc33', text: 'Lul. Nehm mit das ganze Ding', time: now - 6 * min, reply: { sender: 'Du', text: 'Ich! Und den Gaskocher 🔥' } }),
      msg('m5', { sender: 'Tom Kälkert', senderKey: 'dd44', text: '😅', time: now - 3 * min }),
    ],
    aa11: [
      msg('a1', { sender: 'Lucas Brandt', senderKey: 'aa11', text: 'Hast du die neue Version schon?', time: now - 50 * min }),
      msg('a2', { outgoing: true, sender: 'Du', text: 'Ja, läuft super. Am Computer jetzt auch 😎', time: now - 45 * min }),
      msg('p2', { outgoing: true, sender: 'Du', kind: 7, text: polls.p2.question, time: now - 44 * min }),
      msg('a3', { outgoing: true, sender: 'Du', text: 'Bis morgen!', time: now - 42 * min }),
      msg('a4', { sender: 'Lucas Brandt', senderKey: 'aa11', kind: 3, voice: { ms: 4200, waveform: null, played: true, radio: true }, time: now - 41 * min }),
      // Kopie der Rundnachricht im Einzelchat – mit Megafon an der Uhrzeit.
      msg('bc2-copy', { outgoing: true, sender: 'Du', text: 'Grillen am Samstag um 18 Uhr – wer ist dabei?', time: now - 20 * min, broadcast: true }),
      // Lucas bittet um den Live-Standort (offen).
      msg('lr1', { sender: 'Lucas Brandt', senderKey: 'aa11', kind: 8, text: LOCREQ_TEXT, time: now - 10 * min }),
    ],
    bb22: [
      msg('b0', { sender: 'Mama', senderKey: 'bb22', text: 'Bist du schon unterwegs?', time: now - 6 * min }),
      msg('lr3', { sender: 'Mama', senderKey: 'bb22', kind: 8, text: LOCREQ_TEXT, time: now - 5 * min }),
    ],
    cc33: [
      msg('c1', { sender: 'Steven Burghardt', senderKey: 'cc33', text: 'Lul. Nehm mit das ganze Ding', time: now - 3 * 60 * min }),
      // Eigene Anfrage, die Steven abgelehnt hat.
      msg('lr2', { outgoing: true, sender: 'Du', kind: 8, text: LOCREQ_TEXT, time: now - 2 * 60 * min }),
    ],
    bl11: [
      msg('bcs', { system: true, kind: 2, text: 'Du hast eine Broadcast-Liste mit 3 Empfängern erstellt', time: now - 60 * min }),
      msg('bc1', { outgoing: true, sender: 'Du', text: 'Hallo zusammen! 👋', time: now - 59 * min, status: 3, canEdit: false, canRevoke: true, canStar: true, forwardable: true }),
      msg('bc2', { outgoing: true, sender: 'Du', text: 'Grillen am Samstag um 18 Uhr – wer ist dabei?', time: now - 20 * min, status: 2, canEdit: true, canRevoke: true, canStar: true, forwardable: true }),
    ],
  };
  const recipients = [
    { key: 'a1'.repeat(32), name: 'Lucas Brandt', about: 'Unterwegs', avatarId: null },
    { key: 'b2'.repeat(32), name: 'Mama', about: '', avatarId: null },
    { key: 'c3'.repeat(32), name: 'Steven Burghardt', about: 'Lul.', avatarId: null },
  ];
  if (files) {
    const video = (id, o) => msg(id, { kind: 5, sender: 'Mama', senderKey: 'bb22', file: files.json(id), ...o });
    messages.bb22 = [
      msg('b1', { sender: 'Mama', senderKey: 'bb22', text: 'Schau mal, Opa mit dem neuen Rasenmäher', time: now - 27 * 60 * min }),
      video('bv1', { time: now - 27 * 60 * min + min }),
      video('bv2', { outgoing: true, sender: 'Du', text: 'Und hier unser Garten', time: now - 26.5 * 60 * min }),
      msg('b2', { sender: 'Mama', senderKey: 'bb22', text: '😂😂', time: now - 26.4 * 60 * min, reply: { id: 'bv1', kind: 5, sender: 'Mama', text: 'Datei' } }),
      video('bv3', { forwarded: true, time: now - 26.3 * 60 * min }),
      video('bv4', { text: 'Das ganze Video', time: now - 26.2 * 60 * min }),
      video('bv5', { time: now - 26.1 * 60 * min }),
    ];
  }
  const fileOrDemo = (req, fallback) => (files ? files.handle(req).then((r) => r ?? fallback()) : fallback());
  // Stand der Dateien (auf dem Handy geladen …) immer frisch, wie bei jeder Liste aus DesktopApi.kt.
  const fresh = (m) => (files?.files.has(m.id) ? { ...m, file: files.json(m.id) } : m);
  return (req) => fileOrDemo(req, () => {
    switch (req.t) {
      case 'profile':
        return { name: 'Anna', about: 'Hallo!', key: 'ab'.repeat(32), shortId: 'abcd1234', avatarId: null };
      case 'chats':
        return { chats };
      case 'open':
      case 'more': {
        const list = req.t === 'open' ? messages[req.chat] || [] : [];
        return {
          chat: req.chat,
          messages: list.map((m) => fresh(polls[m.id] ? { ...m, poll: pollJson(polls[m.id]) } : locreqs[m.id] ? { ...m, locationRequest: locreqJson(m) } : m)),
        };
      }
      case 'poll': {
        const id = `p${Date.now()}`;
        const endsAt = Number(req.endsAt) || 0;
        if (endsAt && endsAt <= Date.now()) throw new Error('Umfrage ungültig');
        polls[id] = { question: req.question, multiple: !!req.multiple, options: req.options, votes: new Map(), own: true, endsAt, closedAt: 0 };
        (messages[req.chat] ||= []).push(msg(id, { outgoing: true, sender: 'Du', kind: 7, text: req.question, time: Date.now(), status: 1 }));
        return { messageId: id };
      }
      case 'vote': {
        // Wie ChatRepository.vote: nach dem Ende zählt nichts mehr.
        const p = pollOf(req.message);
        if (!ended(p)) p.votes.set(me, { choices: (req.choices || []).map(Number), at: Date.now() });
        return {};
      }
      case 'pollClose': {
        const p = pollOf(req.message);
        if (!p.own || p.closedAt) throw new Error('Nicht erlaubt');
        p.closedAt = Date.now();
        return {};
      }
      case 'votes': {
        const p = pollOf(req.message);
        return {
          question: p.question,
          multiple: p.multiple,
          options: p.options.map((text, i) => ({ text, voters: voted(p).filter(([, v]) => v.choices.includes(i)).map(([k, v]) => ({ ...people.get(k), at: v.at })) })),
          endsAt: p.endsAt || null,
          closedAt: p.closedAt || null,
          canClose: !!p.own && !p.closedAt,
        };
      }
      case 'locationRequest': {
        // Wie ChatRepository.requestLiveLocation: nur Einzelchats, höchstens eine offene eigene Anfrage je Chat.
        const chat = chats.find((c) => c.id === req.chat);
        if (!chat || chat.group || chat.broadcast) throw new Error('Nur in Einzelchats möglich');
        const list = (messages[req.chat] ||= []);
        if (list.some((m) => m.outgoing && locreqs[m.id] && locreqState(locreqs[m.id]) === 'open')) throw new Error('Du hast schon um den Live-Standort gebeten');
        const id = `lr${Date.now()}`;
        locreqs[id] = { state: 'open', until: Date.now() + 24 * 60 * min };
        list.push(msg(id, { outgoing: true, sender: 'Du', kind: 8, text: LOCREQ_TEXT, time: Date.now(), status: 1 }));
        return { messageId: id };
      }
      case 'locationDecline':
        openRequest(req.message).state = 'declined';
        return {};
      case 'locationShare': {
        // Wie ein Handy, dessen App gerade nicht offen ist: Android erlaubt den Standort dann nicht – auf dem Handy bestätigen.
        openRequest(req.message);
        if (![15 * min, 60 * min, 8 * 60 * min].includes(Number(req.duration))) throw new Error('Ungültige Dauer');
        return { confirmOnPhone: true };
      }
      case 'simLocationConfirm': {
        // Nur im Simulator: Auf dem Handy wurde „Teilen“ bestätigt – Anfrage geteilt, Live-Standort im Chat.
        const r = openRequest(req.message);
        r.state = 'shared';
        const chat = Object.keys(messages).find((c) => messages[c].some((m) => m.id === req.message));
        messages[chat].push(msg(`ll${Date.now()}`, { outgoing: true, sender: 'Du', kind: 6, location: { lat: 52.52, lon: 13.405, accuracy: 12, live: true, until: Date.now() + Number(req.duration || 60 * min), updated: Date.now() }, time: Date.now(), status: 2 }));
        return {};
      }
      case 'send': {
        const list = (messages[req.chat] ||= []);
        list.push(msg(`x${Date.now()}`, { outgoing: true, sender: 'Du', text: req.text, time: Date.now(), status: 1 }));
        return { messageId: 'x' };
      }
      case 'chatInfo':
        if (req.chat === 'bl11') {
          return { group: false, broadcast: true, title: chats.find((c) => c.id === 'bl11').title, name: null, autoName: `${recipients.length} Empfänger`, max: 256, recipients };
        }
        if (req.chat !== 'g1') throw new Error('Nur auf dem Handy verfügbar');
        return {
          group: true,
          title: 'Schweden 2026',
          avatarId: null,
          active: true,
          admin: true,
          anonymous: false,
          disappearing: 0,
          members: [{ key: 'ab'.repeat(32), name: 'Anna', me: true, admin: true, anonymous: false, avatarId: null }, ...GROUP_MEMBERS.map((m) => ({ ...m, me: false, admin: false, anonymous: false, avatarId: null }))],
        };
      case 'contacts':
        return { contacts: [...recipients, { key: 'd4'.repeat(32), name: 'Tom Kälkert', about: 'Zelt!', avatarId: null }].map((c) => ({ ...c, shortId: c.key.slice(0, 16), verified: false, blocked: false })) };
      case 'info': {
        // Nachrichteninfo einer Rundnachricht: Stand je Empfänger, wie neuere Apps mit Zustellweg („route“) bzw.
        // Grund („pending“, Text in der Sprache des Handys für Computer, die den Grund nicht kennen).
        const t0 = now - 20 * min;
        return {
          time: t0,
          sentAt: t0,
          edited: 0,
          // Mehrere Empfänger: wie in Gruppen nach Stand.
          group: true,
          receipts: [
            { key: recipients[0].key, name: recipients[0].name, sent: t0, delivered: t0 + min, read: t0 + 5 * min, opened: null, route: { via: 'wifi', text: 'über WLAN' } },
            {
              key: recipients[2].key,
              name: recipients[2].name,
              sent: t0,
              delivered: t0 + 2 * min,
              read: null,
              opened: null,
              route: { via: 'relayed', stations: 2, last: 'bluetooth', text: 'über andere Geräte weitergereicht (2 Stationen), zuletzt über Bluetooth' },
            },
            {
              key: recipients[1].key,
              name: recipients[1].name,
              sent: t0,
              delivered: null,
              read: null,
              opened: null,
              pending: {
                reason: 'woken',
                at: Date.now() - 3 * min,
                since: t0,
                expires: t0 + 14 * 24 * 60 * min,
                handedOn: true,
                text: `${recipients[1].name} wurde vor 3 Min. per Push geweckt – kommt an, sobald sich das Handy meldet`,
              },
            },
          ],
        };
      }
      case 'broadcast': {
        // Broadcast-Listen: anlegen, umbenennen, Empfänger ändern, löschen (vereinfacht).
        const list = chats.find((c) => c.id === (req.chat || 'bl11'));
        if (req.action === 'create') return { chat: 'bl11' };
        if (req.action === 'rename' && list) list.title = req.name?.trim() || `${recipients.length} Empfänger`;
        return {};
      }
      case 'react':
      case 'read':
      case 'played':
      case 'close':
      case 'typing':
        return {};
      default:
        if (calls && req.t.startsWith('call')) return calls.handle(req);
        if (sos && req.t.startsWith('sos')) return sos.handle(req);
        throw new Error('Nur auf dem Handy verfügbar');
    }
  });
}

/** Videos für den Chat „Mama“ (--videos): kurz, hoch, GIF-artig, langsam, erst aufs Handy zu laden. */
function demoFiles(dir, onChange) {
  const v = makeDemoVideos(dir);
  const files = new DemoFiles(onChange);
  // Ob mit Ton, meldet das Handy wie neuere Apps – „VID_Opa“ läuft damit gleich als GIF.
  files.add('bv1', { ...v['clip.mp4'], name: 'VID_Rasenmaeher.mp4', audio: true });
  files.add('bv2', { ...v['hoch.mp4'], name: 'VID_Garten.mp4', own: true, audio: true });
  files.add('bv3', { ...v['gif.mp4'], name: 'VID_Opa.mp4', audio: false });
  files.add('bv4', { ...v['lang.mp4'], name: 'VID_Ganz.mp4', delayMs: 300, audio: true });
  files.add('bv5', { ...v['clip.mp4'], name: 'VID_Spaeter.mp4', onPhone: false, phoneMs: 250, audio: true });
  return files;
}

module.exports = { connectPhone, phoneAtRelay, parsePairing, demoHandler, DemoCalls, DemoSos, DemoFiles, demoFiles, makeDemoVideos, chunkSizeFor };

/** Was die erste Desktop-Version der App konnte (Stufe 1); alles andere: „Unbekannte Anfrage“. */
const STAGE_1 = new Set(['profile', 'chats', 'avatar', 'open', 'close', 'more', 'send', 'react', 'read', 'media']);

function arg(name) {
  const i = process.argv.indexOf(`--${name}`);
  return i >= 0 ? process.argv[i + 1] : null;
}

/** Schlüssel des simulierten Handys – mit --keys <datei> über Neustarts gleich (dann ohne Geheimnis verbinden). */
function simIdentity() {
  const file = arg('keys');
  if (!file) return { identity: KeyPair.generate(), known: false };
  const fs = require('node:fs');
  try {
    return { identity: KeyPair.fromPrivate(Buffer.from(fs.readFileSync(file, 'utf8').trim(), 'hex')), known: true };
  } catch {
    const identity = KeyPair.generate();
    fs.writeFileSync(file, identity.privateKey.toString('hex'));
    return { identity, known: false };
  }
}

if (require.main === module) {
  // Weitere Schalter: --old (erste Desktop-Version der App: ohne Stufe, nur Chats), --silent-after <s>
  // (verstummt nach s Sekunden wie ein eingeschlafenes Handy), --keys <datei>, --pair (mit Geheimnis
  // koppeln, auch mit gespeichertem Schlüssel), --name <Name>.
  (async () => {
    const pairing = parsePairing(process.argv[2] || '');
    const { identity, known } = simIdentity();
    const old = process.argv.includes('--old');
    const { chats } = await demoHandler()({ t: 'chats' });
    const calls = new DemoCalls(chats);
    const sos = new DemoSos();
    // Videos für „Mama“: Fortschritt auf dem Handy kommt wie in der App als neue Nachrichtenliste.
    let phone = null;
    let pushTimer = null;
    const files = process.argv.includes('--videos')
      ? demoFiles(path.join(__dirname, '..', 'build-test', 'phone-sim'), () => {
          clearTimeout(pushTimer);
          pushTimer = setTimeout(async () => phone?.send({ t: 'event', e: 'messages', chat: 'bb22', messages: (await handler({ t: 'open', chat: 'bb22' })).messages }), 150);
        })
      : null;
    const handler = demoHandler(calls, sos, files);
    phone = await connectPhone({
      address: pairing.addresses.find((a) => a.startsWith('127.')) || pairing.addresses[0],
      desktopKey: pairing.key,
      identity,
      secret: known && !process.argv.includes('--pair') ? null : pairing.secret,
      name: arg('name') || 'Simuliertes Handy',
      handler: old
        ? (req) => {
            if (!STAGE_1.has(req.t)) throw new Error('Unbekannte Anfrage');
            return handler(req);
          }
        : handler,
      features: old ? {} : { calls: 1, api: 7, appVersion: '0.1.sim' },
    });
    calls.attach(phone);
    sos.attach(phone);
    phone.onMessage((m) => m.t === 'rejected' && console.log('Abgewiesen:', m.reason));
    const silentAfter = Number(arg('silent-after'));
    if (silentAfter > 0) {
      setTimeout(() => {
        console.log('Verstummt');
        phone.setSilent(true);
      }, silentAfter * 1000);
    }
    console.log('Verbunden mit', phone.info);
    phone.send({ t: 'event', e: 'chats', chats });
    phone.send({ t: 'event', e: 'call', call: null });
    if (process.argv.includes('--incoming')) setTimeout(() => calls.ring(process.argv.includes('--group') ? 'g1' : 'aa11', process.argv.includes('--video')), 3000);
    if (process.argv.includes('--sos')) {
      setTimeout(() => sos.raise(), 2000);
      setTimeout(() => sos.end(), 62000);
    }
    console.log('Fehler/Ende:', (await phone.closed)?.message);
    files?.stop();
  })().catch((e) => {
    console.error(e.message);
    process.exit(1);
  });
}
