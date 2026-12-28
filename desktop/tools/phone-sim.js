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
 * Mit --api 16 meldet es Stufe 16: „Medien, Links und Doks“ je Chat (gallery), Anrufliste (calls, auch als Ereignis) und
 * eigenes Profil bearbeiten (profileSet, Profilbild per upload) – ohne --api wie bisher Stufe 7. Mit --api 18 dazu Status
 * vom Computer: Text, Foto und Video posten (storyPost, das Video laut mime bzw. Kopf der Datei, im Profil storyVideoMaxMs)
 * und „Status-Datenschutz“ (storyPrivacy, storyPrivacySet). Mit --api 19 Videos zuschneiden: trimStartMs/trimEndMs an
 * storyPost und an den Videos in sendMedia, geprüft wie das Handy (Länge aus dem MP4). Mit --api 20 aus dem Status in den
 * Chat (storyChat); mit --stories gibt es dafür fremde Status: Lucas (MeshUp-Kontakt, Chat „Lucas Brandt“) und Oma Gerda
 * (über WhatsApp, ihr Einzelchat entsteht erst „über die Bridge“). Mit --api 21 Erwähnungen (mentions an Nachrichten, mention
 * in der Chatliste, mentionName/detail in „chatInfo“, „mentionChat“); mit --mentions erwähnt Tom in „Schweden 2026“ mich,
 * Steven und alle. Mit --api 26 die Info zu einem Gruppenmitglied („memberInfo“, ohne einen Chat anzulegen). Mit --api 31
 * Kontaktanfragen aus der Gruppe heraus (request an den Mitgliedern, „contactRequest“); mit --strangers ist Jana Weber in
 * „Schweden 2026“, aber kein Kontakt – Tom erwähnt sie, sie schreibt selbst. Mit --api 35 Sticker; mit --stickers schickt
 * Lucas Sticker (Foto, großes animiertes, das erst aufs Handy muss, Lottie), dazu Favoriten, „Zuletzt benutzt“ und das Paket
 * „Tiere“. Mit --api 45 eigene Listen der Chatliste (chatLists, chatListSet, chatListDelete, chatListAdd, Ereignis „chatLists“);
 * mit --lists gibt es „👪 Familie“ (Mama, Schweden 2026) und „Arbeit“. Mit --api 46 --communities
 * eine WhatsApp-Community („Sportverein Nord“ mit Ankündigungen, „Vorstand“, „Training“
 * – nur Admins senden – und der nicht beigetretenen „Zeltlager 2027“) samt „community“ und promote/demote (DemoCommunities).
 * Mit --api 68 der volle Status-Editor: Wetter (storyWeather) und Musik (storyMusic) mit festen Antworten, storyPost mit
 * overlay, music und linkCard (demoStoryTools).
 * Mit --api 69 der KI-Assistent (eingeschaltet, mit Vorlesen und Sprachnachrichten als Text) und die eigene Abwesenheit
 * (demoAssistant).
 * Mit --api 66 --feed der Feed (DemoFeed; ab 66 mit Mehrfachauswahl, „Umfrage beenden“, „Stimmen ansehen“ und dem Bearbeiten geplanter Beiträge; ab 65 mit Umfragen, geplanten Beiträgen und Fotos in hoher Qualität; ab 63 mit Bearbeiten, Erwähnungen, GIFs, Zuschneiden und Hinweisen, ab 64 mit Folge-Anfragen, Suche, Einstellungen, Entwurf, Blockieren): Zeitleiste mit Fotos, Video, Linkkarte, Hashtags, Reaktionen und Kommentaren,
 * Personen, Posten, Teilen – „feed“, „feedMedia“ und das Ereignis „feed“.
 * Beantwortet werden die Anfragen auf jeder Stufe.
 *
 * Mit --videos hat der Chat „Mama“ Videos (mit ffmpeg erzeugt, H.264 + AAC, in desktop/build-test/
 * phone-sim): ein kurzes, ein hohes, ein GIF-artiges ohne Ton, ein langes, das langsam kommt, und
 * eins, das erst aufs Handy geladen werden muss. Dateien gehen in Stücken wie in DesktopApi.kt.
 */
const crypto = require('node:crypto');
const fs = require('node:fs');
const net = require('node:net');
const path = require('node:path');
const { execFileSync } = require('node:child_process');
const { KeyPair, HandshakeState, EMPTY } = require('../src/main/noise');
const { Reader, frame, MAGIC, PROLOGUE } = require('../src/main/link');
const MeshMentions = require('../src/renderer/mentions');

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
/** Mitglieder der Demo-Gruppe „Schweden 2026“ (ohne mich); mentionName = so heißen sie in der Gruppe (Stufe 21). */
const GROUP_MEMBERS = [
  { key: 'd4'.repeat(32), name: 'Tom', mentionName: 'Tom Kälkert' },
  { key: 'c3'.repeat(32), name: 'Steven', mentionName: 'Steven Burghardt' },
  { key: 'a1'.repeat(32), name: 'Lucas', mentionName: 'Lucas Brandt' },
];

/** Stufe 31 (--strangers): Mitglied von „Schweden 2026“, das kein gespeicherter Kontakt ist. */
const STRANGER = { key: 'e5'.repeat(32), name: 'Jana Weber', mentionName: 'Jana Weber' };

/**
 * Erwähnungen einer Nachricht wie DesktopMentions.json: nur bekannte IDs, me für mich und „*“, name = wie ich die Person
 * kenne (null = wie gesendet), open = Klick öffnet den Chat mit ihr.
 */
function mentionsJson(spans, me, outgoing = false, extra = []) {
  const known = new Map([...GROUP_MEMBERS, ...extra].map((m) => [m.key, m]));
  return (spans || [])
    .filter((s) => s.id === '*' || s.id === me || known.has(s.id))
    .map((s) => ({ id: s.id, start: s.start, length: s.length, me: !outgoing && (s.id === '*' || s.id === me), name: known.get(s.id)?.name ?? null, open: known.has(s.id) }));
}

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
    /** Anruf zu Ende (call, connectedAt, reason) – für die Anrufliste (Stufe 16, demoHandler). */
    this.onEnded = null;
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
    if (this.call && this.call.phase !== 'ended') this.onEnded?.(this.call, this.connectedAt, reason);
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
    // Netz-Chat (WhatsApp über die Bridge, Stufe 25): Video nur mit canVideo, der Weg führt zur Bridge, Netz und Name im Ereignis.
    if (chat.network && !chat.canVideo) video = false;
    const net = chat.network ? { network: chat.network, netLabel: chat.netLabel || chat.network } : {};
    const profile = video ? (group ? GROUP_PROFILE : VIDEO_PROFILE) : null;
    return { id: `demo-${Date.now()}`, phase: outgoing ? 'calling' : 'incoming', outgoing, video, group, chat: chat.id, name: chat.title, avatar: chat.avatarId, peerKey: group ? null : chat.peerKey, caller: group && !outgoing ? 'Tom' : null, participants, elapsed: null, muted: false, device: here ? 'desktop' : 'phone', here, cameraOn: video, screenSharing: false, remoteCamera: false, remotePaused: false, transport: chat.network ? 'Relay' : 'WLAN', profile, endReason: null, ...net };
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

const CRC_TABLE = Array.from({ length: 256 }, (_, n) => {
  let c = n;
  for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
  return c >>> 0;
});

function crc32(bytes) {
  let c = 0xffffffff;
  for (const b of bytes) c = CRC_TABLE[(c ^ b) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}

/**
 * Beispielbild als PNG (Verlauf von rgb nach dunkel) in w × h – für Fotos in „Medien, Links und Doks“ (Stufe 16), damit
 * die Übersicht ohne echte Fotos etwas zeigt. Das Handy schickt JPEG; der Computer nimmt den Typ aus der Antwort.
 */
function demoPng(w, h, [r, g, b]) {
  const chunk = (type, data) => {
    const len = Buffer.alloc(4);
    len.writeUInt32BE(data.length);
    const body = Buffer.concat([Buffer.from(type, 'ascii'), data]);
    const crc = Buffer.alloc(4);
    crc.writeUInt32BE(crc32(body));
    return Buffer.concat([len, body, crc]);
  };
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(w, 0);
  ihdr.writeUInt32BE(h, 4);
  ihdr[8] = 8; // Bit je Kanal
  ihdr[9] = 2; // RGB
  const raw = Buffer.alloc((w * 3 + 1) * h);
  for (let y = 0; y < h; y++) {
    const row = y * (w * 3 + 1);
    for (let x = 0; x < w; x++) {
      const f = 1 - 0.55 * ((x / w + y / h) / 2);
      raw[row + 1 + x * 3] = Math.round(r * f);
      raw[row + 2 + x * 3] = Math.round(g * f);
      raw[row + 3 + x * 3] = Math.round(b * f);
    }
  }
  const zlib = require('node:zlib');
  return Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), chunk('IHDR', ihdr), chunk('IDAT', zlib.deflateSync(raw)), chunk('IEND', Buffer.alloc(0))]);
}

/**
 * Sticker-Bild als PNG mit Durchsichtigkeit (Stufe 35): eine Scheibe in rgb mit hellem Glanzpunkt auf durchsichtigem Grund.
 * Das Handy schickt WebP; der Computer nimmt den Typ aus der Antwort.
 */
function demoStickerPng(size, [r, g, b]) {
  const chunk = (type, data) => {
    const len = Buffer.alloc(4);
    len.writeUInt32BE(data.length);
    const body = Buffer.concat([Buffer.from(type, 'ascii'), data]);
    const crc = Buffer.alloc(4);
    crc.writeUInt32BE(crc32(body));
    return Buffer.concat([len, body, crc]);
  };
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(size, 0);
  ihdr.writeUInt32BE(size, 4);
  ihdr[8] = 8;
  ihdr[9] = 6; // RGBA
  const raw = Buffer.alloc((size * 4 + 1) * size);
  const c = size / 2;
  for (let y = 0; y < size; y++) {
    const row = y * (size * 4 + 1);
    for (let x = 0; x < size; x++) {
      const d = Math.hypot(x + 0.5 - c, y + 0.5 - c);
      const a = Math.max(0, Math.min(1, size * 0.42 - d + 0.5));
      const shine = Math.hypot(x - size * 0.38, y - size * 0.36) < size * 0.08;
      raw.set(shine ? [255, 255, 255, Math.round(a * 255)] : [r, g, b, Math.round(a * 255)], row + 1 + x * 4);
    }
  }
  const zlib = require('node:zlib');
  return Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), chunk('IHDR', ihdr), chunk('IDAT', zlib.deflateSync(raw)), chunk('IEND', Buffer.alloc(0))]);
}

/** Lottie-Sticker (Stufe 35): ein hüpfender orangefarbener Ball, zwei Sekunden in Schleife. */
function demoLottie() {
  const key = (t, y) => ({ t, s: [256, y, 0], i: { x: [0.5], y: [1] }, o: { x: [0.5], y: [0] } });
  return {
    v: '5.7.4', fr: 30, ip: 0, op: 60, w: 512, h: 512, nm: 'Ball', ddd: 0, assets: [],
    layers: [{
      ddd: 0, ind: 1, ty: 4, nm: 'Ball', sr: 1, ao: 0, ip: 0, op: 60, st: 0, bm: 0,
      ks: { o: { a: 0, k: 100 }, r: { a: 0, k: 0 }, p: { a: 1, k: [key(0, 150), key(30, 360), { t: 60, s: [256, 150, 0] }] }, a: { a: 0, k: [0, 0, 0] }, s: { a: 0, k: [100, 100, 100] } },
      shapes: [{ ty: 'gr', nm: 'Kreis', it: [
        { ty: 'el', nm: 'Ellipse', p: { a: 0, k: [0, 0] }, s: { a: 0, k: [200, 200] } },
        { ty: 'fl', nm: 'Farbe', c: { a: 0, k: [1, 0.55, 0, 1] }, o: { a: 0, k: 100 } },
        { ty: 'tr', p: { a: 0, k: [0, 0] }, a: { a: 0, k: [0, 0] }, s: { a: 0, k: [100, 100] }, r: { a: 0, k: 0 }, o: { a: 0, k: 100 } },
      ] }],
    }],
  };
}

/** Typ eines Bildes an seinen ersten Bytes (JPEG, PNG, GIF, WebP); null = kein Bild, das das Handy lesen könnte. */
function imageMime(bytes) {
  if (bytes.length >= 3 && bytes[0] === 0xff && bytes[1] === 0xd8 && bytes[2] === 0xff) return 'image/jpeg';
  if (bytes.length >= 8 && bytes.subarray(0, 8).equals(Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]))) return 'image/png';
  if (bytes.length >= 6 && /^GIF8[79]a$/.test(bytes.subarray(0, 6).toString('latin1'))) return 'image/gif';
  if (bytes.length >= 12 && bytes.subarray(0, 4).toString('latin1') === 'RIFF' && bytes.subarray(8, 12).toString('latin1') === 'WEBP') return 'image/webp';
  return null;
}

/** Hauptmarken von Bildern im ISO-Container (HEIC, AVIF …) – wie DesktopStories.kt Fotos, keine Videos. */
const IMAGE_BRANDS = new Set(['heic', 'heix', 'heim', 'heis', 'hevc', 'hevx', 'hevm', 'hevs', 'mif1', 'mif2', 'msf1', 'avif', 'avis', 'avio']);

/** Video am Kopf der Datei wie DesktopStories.sniffsAsVideo: MP4, MOV, 3GP (nicht HEIC/AVIF), WebM bzw. Matroska, AVI. */
function sniffsAsVideo(bytes) {
  const ascii = (from, len) => (bytes.length >= from + len ? bytes.subarray(from, from + len).toString('latin1') : null);
  if (ascii(4, 4) === 'ftyp') return ascii(8, 4) != null && !IMAGE_BRANDS.has(ascii(8, 4).toLowerCase());
  if (bytes.length >= 4 && bytes[0] === 0x1a && bytes[1] === 0x45 && bytes[2] === 0xdf && bytes[3] === 0xa3) return true;
  return ascii(0, 4) === 'RIFF' && ascii(8, 4) === 'AVI ';
}

/** Dauer eines MP4/MOV in ms aus „mvhd“; null, wenn sie nicht darin steht. */
function mp4DurationMs(bytes) {
  const i = bytes.indexOf('mvhd');
  if (i < 4 || bytes.length < i + (bytes[i + 4] === 1 ? 36 : 24)) return null;
  const v1 = bytes[i + 4] === 1;
  const scale = bytes.readUInt32BE(i + (v1 ? 24 : 16));
  const duration = v1 ? Number(bytes.readBigUInt64BE(i + 28)) : bytes.readUInt32BE(i + 20);
  return scale ? Math.round((duration * 1000) / scale) : null;
}

/**
 * Videostatus höchstens so lang (Stories.MAX_VIDEO_MS, im Profil storyVideoMaxMs – Stufe 18 mit 30 s, seit Stufe 19 90 s);
 * ohne Zuschnitt kürzt das Handy auf den Anfang.
 */
const STORY_VIDEO_MAX_MS = 90000;

/** So weit darf das gewünschte Ende hinter der Länge liegen (VideoTrim.END_SLACK_MS) – Computer messen anders. */
const TRIM_END_SLACK_MS = 500;

/**
 * Stufe 40: Ebenen vom Status-Editor an „storyPost“ (overlays, strokes) wie DesktopStoryOverlays.parse am Handy – nachsichtig:
 * unbekannte Arten, Ebenen ohne Text bzw. Sticker und Striche ohne Punkte fallen weg, Zahlen auf ihre Grenzen, höchstens
 * 40 Ebenen, 200 Striche mit je 2000 Punkten, Text bis 700 Zeichen. Der Simulator brennt nichts ein, er merkt sich nur, was
 * ankam (storyPosts). null, wenn nichts bleibt – wie bei älteren Computern ohne die Felder.
 */
function storyLayersOf(req) {
  const num = (v) => (typeof v === 'number' && Number.isFinite(v) ? v : null);
  const clamp = (v, a, b) => Math.min(b, Math.max(a, v));
  const str = (v) => (typeof v === 'string' ? v : null);
  const text = (v) => {
    const s = str(v)?.trim();
    if (!s) return null;
    if (s.length <= 700) return s;
    const cut = /[\uD800-\uDBFF]/.test(s[699]) ? 699 : 700;
    return s.slice(0, cut).trimEnd() || null;
  };
  const color = (v, fallback) => {
    const n = num(v);
    return n == null || n < -2147483648 || n > 0xffffffff ? fallback : (n | 0xff000000) | 0;
  };
  const overlays = (Array.isArray(req.overlays) ? req.overlays : [])
    .filter((o) => o && typeof o === 'object' && !Array.isArray(o))
    .map((o) => {
      const base = { x: clamp(num(o.x) ?? 0.5, 0, 1), y: clamp(num(o.y) ?? 0.5, 0, 1), scale: num(o.scale) > 0 ? clamp(o.scale, 0.3, 6) : 1, rotation: (num(o.rotation) ?? 0) % 360 };
      if (o.kind === 'text') {
        const t = text(o.text);
        const hl = o.highlight && typeof o.highlight === 'object' && ['outline', 'box'].includes(o.highlight.kind) ? { kind: o.highlight.kind, color: num(o.highlight.color) == null ? null : color(o.highlight.color, null), alpha: num(o.highlight.alpha), weight: ['thin', 'thick'].includes(o.highlight.weight) ? o.highlight.weight : 'medium' } : null;
        return t ? { kind: 'text', text: t, color: color(o.color, -1), size: clamp(num(o.size) ?? 1, 0.5, 3), highlight: hl, ...base } : null;
      }
      if (o.kind === 'emoji') {
        const t = text(o.text);
        return t ? { kind: 'emoji', text: t, ...base } : null;
      }
      if (o.kind === 'sticker') {
        const id = str(o.sticker)?.trim();
        return id && id.length <= 128 ? { kind: 'sticker', sticker: id, ...base } : null;
      }
      return null;
    })
    .filter(Boolean)
    .slice(0, 40);
  const strokes = (Array.isArray(req.strokes) ? req.strokes : [])
    .filter((x) => x && typeof x === 'object' && !Array.isArray(x))
    .map((x) => {
      const points = (Array.isArray(x.points) ? x.points : [])
        .filter((p) => Array.isArray(p) && p.length >= 2 && num(p[0]) != null && num(p[1]) != null)
        .slice(0, 2000)
        .map(([a, b]) => [clamp(a, 0, 1), clamp(b, 0, 1)]);
      return points.length ? { color: color(x.color, 0xffe53935 | 0), width: num(x.width) > 0 ? clamp(x.width, 0.002, 0.1) : 0.012, points } : null;
    })
    .filter(Boolean)
    .slice(0, 200);
  return overlays.length || strokes.length ? { overlays, strokes } : null;
}

/**
 * Zuschnitt vom Computer wie DesktopVideoTrim.kt und VideoTrim.check (Stufe 19): trimStartMs/trimEndMs in ms der Quelle,
 * je optional; null = keiner. Nicht an Videos ([video] false), keine Zahl, ungültig (0 ≤ Anfang < Ende ≤ Länge, bis
 * 500 ms darüber gilt als Ende; mit [maxMs] höchstens so lang): BAD_REQUEST; Länge nicht lesbar ([durationMs] null): VIDEO.
 */
function trimOf(req, video, durationMs, maxMs) {
  const field = (v) => (v == null ? null : typeof v === 'number' && Number.isFinite(v) && Math.abs(v) <= 1e15 ? Math.round(v) : NaN);
  const startMs = field(req.trimStartMs);
  const endMs = field(req.trimEndMs);
  const bad = () => coded('Ungültige Anfrage', 'BAD_REQUEST');
  if (Number.isNaN(startMs) || Number.isNaN(endMs)) throw bad();
  if (startMs == null && endMs == null) return null;
  if (!video) throw bad();
  if (durationMs == null) throw coded('Video konnte nicht gelesen werden', 'VIDEO');
  const start = startMs ?? 0;
  const known = durationMs > 0;
  if (start < 0) throw bad();
  let end = endMs;
  if (end == null) {
    if (!known) throw bad();
    end = maxMs != null ? Math.min(durationMs, start + maxMs) : durationMs;
  }
  if (known && end > durationMs + TRIM_END_SLACK_MS) throw bad();
  if (known) end = Math.min(end, durationMs);
  if (end <= start || (maxMs != null && end - start > maxMs)) throw bad();
  return { startMs: start, endMs: end };
}

/** Fehler mit Code wie DesktopApi.fail (ab Stufe 4). */
function coded(message, code) {
  return Object.assign(new Error(message), { code });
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

  add(id, { bytes, name, mime = 'video/mp4', thumb = null, w = 0, h = 0, ms = 0, delayMs = 0, onPhone = true, phoneMs = 200, own = false, audio = null, videoNote = false, gif = false }) {
    const chunkSize = chunkSizeFor(bytes.length);
    const chunks = Math.max(1, Math.ceil(bytes.length / chunkSize));
    this.files.set(id, { bytes, name, mime, thumb, w, h, ms, delayMs, chunkSize, chunks, have: onPhone ? chunks : 0, wanted: false, phoneMs, own, audio, videoNote, gif, timer: null });
  }

  /** „file“ im Nachrichten-JSON wie messageJson in DesktopApi.kt. */
  json(id) {
    const f = this.files.get(id);
    const complete = f.have >= f.chunks;
    // videoNote und gif wie DesktopApi.kt (Videonotiz, rund im Chat; GIF als Video); ältere Handys schicken sie nicht.
    return { name: f.name, size: f.bytes.length, mime: f.mime, complete, have: f.have, chunks: f.chunks, own: f.own, wanted: f.wanted, thumb: !!f.thumb, w: f.w, h: f.h, ms: f.ms, audio: complete ? f.audio : null, videoNote: f.videoNote, gif: f.gif };
  }

  /** Antwort auf eine Anfrage nach Dateien; undefined, wenn sie keine ist. */
  async handle(req) {
    const id = req.message;
    if (!['fileInfo', 'fileChunk', 'download', 'media'].includes(req.t) || !this.files.has(id)) return undefined;
    const f = this.files.get(id);
    this.log.push({ t: req.t, id, index: req.index, wait: req.wait, thumb: req.thumb, at: Date.now() });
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
    // Videonotiz: quadratisch wie aus der App (480 × 480, H.264 + AAC), kurz – zum Testen des Endes.
    'note.mp4': { w: 480, h: 480, ms: 2500, args: ['-f', 'lavfi', '-i', 'testsrc2=size=480x480:rate=30', ...tone(520), '-t', '2.5', ...h264('700k'), '-c:a', 'aac', '-b:a', '64k'] },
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

/** WAV, Mono, 16 Bit: ein sehr leiser, an- und abschwellender Ton – die Wellenform hat etwas zu zeigen. */
function wav(seconds, rate = 8000) {
  const n = seconds * rate;
  const b = Buffer.alloc(44 + n * 2);
  b.write('RIFF', 0);
  b.writeUInt32LE(36 + n * 2, 4);
  b.write('WAVEfmt ', 8);
  b.writeUInt32LE(16, 16);
  b.writeUInt16LE(1, 20);
  b.writeUInt16LE(1, 22);
  b.writeUInt32LE(rate, 24);
  b.writeUInt32LE(rate * 2, 28);
  b.writeUInt16LE(2, 32);
  b.writeUInt16LE(16, 34);
  b.write('data', 36);
  b.writeUInt32LE(n * 2, 40);
  for (let i = 0; i < n; i++) b.writeInt16LE(Math.round(200 * (0.2 + 0.8 * Math.abs(Math.sin((i / rate) * 0.9))) * Math.sin((i / rate) * 440 * 2 * Math.PI)), 44 + i * 2);
  return b;
}

/**
 * KI-Assistent, Sprachnachrichten als Text, Vorlesen und Abwesenheit (Stufe 69) mit festen Antworten wie DesktopAssistant.kt; der KI-Server
 * selbst kommt nicht vor. state ist, was „assistant“ meldet; asked, was gefragt wurde. fail: Text, mit dem die nächste Anfrage an den
 * KI-Server scheitert. texts: Nachricht → erkannter Text; slow: so oft heißt es vorher „läuft noch“.
 */
function demoAssistant({ chats, emit, find }) {
  const direct = (c) => (c.network ? c.netKind === 'dm' : !c.group && !c.broadcast);
  const modes = new Map();
  const waits = new Map();
  const ai = {
    asked: [],
    fail: null,
    slow: 1,
    texts: new Map(),
    away: null,
    state: { complete: true, primary: true, enabled: false, model: '', instructions: '', web: false, effort: 'auto', pictures: true, transcribe: false, speak: false, voice: '', problem: null },
    /** Chats nennen den Modus nur, solange der Assistent eingeschaltet ist. */
    field: (c) => (ai.state.complete && ai.state.enabled && ai.state.primary && !c.broadcast ? { assistant: modes.get(c.id) || 'off' } : {}),
    change(patch) {
      Object.assign(ai.state, patch);
      emit?.({ t: 'event', e: 'assistant', ...ai.state });
      emit?.({ t: 'event', e: 'chats', chats: ai.withModes(chats) });
      return { ...ai.state };
    },
    withModes: (list) => list.map((c) => ({ ...c, ...ai.field(c) })),
    /** Beim ersten Mal „läuft“, danach fertig – wie eine Antwort, die länger braucht. */
    ready(key) {
      const n = waits.get(key) || 0;
      waits.set(key, n + 1);
      if (n < ai.slow) return false;
      waits.delete(key);
      return true;
    },
    handle(req) {
      const { id, ...asked } = req;
      ai.asked.push(asked);
      const failing = () => {
        const text = ai.fail;
        ai.fail = null;
        return text;
      };
      switch (req.t) {
        case 'assistant':
          return { ...ai.state };
        case 'assistantSet': {
          const { t, ...patch } = asked;
          if (!ai.state.complete && (patch.enabled || patch.transcribe || patch.speak)) throw coded('Trage zuerst am Handy die Adresse deines KI-Servers ein', 'ASSISTANT_MISSING');
          return ai.change(patch);
        }
        case 'assistantLists': {
          const text = failing();
          if (text) throw coded(text, 'TOOL_FAILED');
          return { names: req.list === 'voices' ? ['emma', 'jonas'] : ['gemma-4-31b', 'qwen3.6-27b'] };
        }
        case 'assistantMode': {
          const c = chats.find((x) => x.id === req.chat);
          if (!c) throw coded('Chat nicht gefunden', 'CHAT_NOT_FOUND');
          if (req.mode === 'every' && !direct(c)) throw coded('Hier nicht erlaubt', 'NOT_ALLOWED');
          modes.set(c.id, req.mode);
          ai.change({});
          return { mode: req.mode };
        }
        case 'transcribe': {
          if (!req.start && !waits.has(`t${req.message}`)) return { state: 'none' };
          if (req.start && !ai.state.transcribe) throw coded('Das ist am Handy ausgeschaltet', 'ASSISTANT_OFF');
          if (!ai.ready(`t${req.message}`)) return { state: 'running' };
          const text = failing();
          return text ? { state: 'failed', reason: text, again: true } : { state: 'done', text: ai.texts.get(req.message) ?? '' };
        }
        case 'speak': {
          if (!ai.state.speak) throw coded('Das ist am Handy ausgeschaltet', 'ASSISTANT_OFF');
          const parts = String(find(req.message)?.text ?? '').split(/(?<=[.!?])\s+/).filter(Boolean);
          if (!parts.length) throw coded('Kein Text', 'NO_TEXT');
          if (!ai.ready(`s${req.message}/${req.part}`)) return { parts: parts.length, ready: false };
          const text = failing();
          if (text) throw coded(text, 'TOOL_FAILED');
          return { parts: parts.length, ready: true, mime: 'audio/wav', data: wav(1).toString('base64') };
        }
        case 'away':
          return ai.away && ai.away.until > Date.now() ? { ...ai.away } : {};
        default: {
          if (req.until == null) ai.away = null;
          else {
            const from = req.from ?? Date.now();
            if (!(req.until > from && req.until > Date.now())) throw coded('Ungültige Anfrage', 'BAD_REQUEST');
            ai.away = { from, until: req.until, text: String(req.text ?? '').trim() };
          }
          return ai.away ? { ...ai.away } : {};
        }
      }
    },
  };
  return ai;
}

/**
 * Wetter und Musik für den Status-Editor (Stufe 68) mit festen Antworten, geformt wie DesktopStoryTools.kt am Handy – ohne einen
 * der beiden Dienste zu fragen. Zum Prüfen: .asked (was gefragt wurde), .weather/.music (Schalter und Orte), .loads (Aufrufe von
 * „load“ je Titel, erst der zweite meldet ready), .fail (Text: die nächste Anfrage scheitert damit).
 */
function demoStoryTools() {
  const places = [
    { name: 'Hamburg', details: 'Hamburg, Deutschland', lat: 53.55, lon: 9.99 },
    { name: 'Hamm', details: 'Nordrhein-Westfalen, Deutschland', lat: 51.68, lon: 7.82 },
    { name: 'Tromsø', details: 'Troms, Norwegen', lat: 69.65, lon: 18.96 },
  ];
  const tracks = [
    { id: 11, title: 'Nordlicht', artist: 'Die Beispiele', album: 'Winter', seconds: 24 },
    { id: 12, title: 'Sommer am See', artist: 'Die Beispiele', album: 'Sommer am See', seconds: 200 },
    { id: 13, title: 'Ein ziemlich langer Titel, der auf keiner Karte ganz Platz hat', artist: 'Orchester der Stadtwerke', album: '', seconds: 61 },
  ];
  const files = new Map();
  const tools = {
    asked: [],
    fail: null,
    loads: new Map(),
    weather: { enabled: true, places: [places[2]] },
    music: { enabled: true },
    /** Datei eines geladenen Titels für „fileInfo“/„fileChunk“ (storyMusic). */
    file: (id) => files.get(Number(id)) ?? null,
    track: (id) => tracks.find((t) => t.id === Number(id)) ?? null,
    handle(req) {
      // Zuletzt gewählte Orte ohne Koordinaten, wie das Handy.
      const recent = () => tools.weather.places.map(({ name, details }) => ({ name, details }));
      if (req.t === 'storyTools') return { weather: { enabled: tools.weather.enabled, places: recent() }, music: { ...tools.music } };
      const { id, ...asked } = req;
      tools.asked.push(asked);
      if (tools.fail) {
        const text = tools.fail;
        tools.fail = null;
        throw coded(text, 'TOOL_FAILED');
      }
      if (req.t === 'storyWeather') {
        if (!tools.weather.enabled) throw coded('Wetter im Status ist am Handy ausgeschaltet', 'WEATHER_OFF');
        if (req.action === 'search') return { places: places.filter((p) => p.name.toLowerCase().startsWith(String(req.query ?? '').trim().toLowerCase())) };
        if (req.action === 'here') return { weather: { name: 'Lüneburg', kind: 'partly_cloudy', celsius: 7.6, low: 3.1, high: 9.4, night: true, fahrenheit: false }, places: recent() };
        const p = places.find((x) => x.name === req.name);
        if (!p) throw coded('Ungültige Anfrage', 'BAD_REQUEST');
        tools.weather.places = [p, ...tools.weather.places.filter((x) => x.name !== p.name)].slice(0, 5);
        return { weather: { name: p.name, kind: p.name === 'Tromsø' ? 'snow' : 'rain', celsius: p.name === 'Tromsø' ? -4.2 : 12.4, low: p.name === 'Tromsø' ? -8 : 9.2, high: p.name === 'Tromsø' ? -1 : 15.8, night: false, fahrenheit: false }, places: recent() };
      }
      if (!tools.music.enabled) throw coded('3DNS Music ist am Handy ausgeschaltet', 'MUSIC_OFF');
      switch (req.action) {
        case 'start':
          return { now: tracks[1], liked: [tracks[0], tracks[2]] };
        case 'search': {
          const q = String(req.query ?? '').trim().toLowerCase();
          return { tracks: tracks.filter((t) => `${t.title} ${t.artist} ${t.album}`.toLowerCase().includes(q)) };
        }
        case 'cover':
          // Der letzte Titel hat kein Cover.
          return Number(req.track) === 13 ? {} : { mime: 'image/png', data: demoPng(64, 64, Number(req.track) === 11 ? [40, 90, 120] : [190, 110, 40]).toString('base64') };
        case 'load': {
          const track = tools.track(req.track);
          if (!track) throw coded('Diesen Titel hat dein Server nicht als Datei. Wähle einen anderen.', 'TOOL_FAILED');
          const n = (tools.loads.get(track.id) || 0) + 1;
          tools.loads.set(track.id, n);
          if (n < 2) return { ready: false, progress: 0.5 };
          if (!files.has(track.id)) files.set(track.id, { name: 'music', mime: 'audio/wav', bytes: wav(track.seconds) });
          return { ready: true, progress: 1 };
        }
        default:
          throw coded('Ungültige Anfrage', 'BAD_REQUEST');
      }
    },
  };
  return tools;
}

/**
 * Beispieldaten, damit die Oberfläche etwas zeigt; calls = DemoCalls für Anrufe, sos = DemoSos für
 * Notrufe, files = DemoFiles mit Videos für „Mama“, emit = Ereignis an den Computer (etwa phone.send) – Stufe 16:
 * „profile“ nach „profileSet“, „calls“, wenn ein Demo-Anruf endet. Dazu wie DesktopApi.kt „gallery“ (Medien, Links und
 * Doks je Chat, mit älteren Fotos, Dokumenten und Links nur dort), „calls“ (Anrufliste), „upload“ und „avatar“.
 * Stufe 18: „storyPrivacy“/„storyPrivacySet“ (Stand bleibt, Schlüssel der Demo-Kontakte) und „storyPost“ mit Text, Foto
 * oder Video (Video laut mime oder Kopf der Datei) – jeder gepostete steht als eigener Status in „stories“ (vorher ist die
 * Liste leer) samt Ereignis „stories“, Foto bzw. Vorschaubild per „storyMedia“, das Video per „fileInfo“/„fileChunk“ mit
 * story. Was gepostet wurde, steht zum Prüfen in handler.storyPosts.
 * Stufe 40: „storyPost“ mit overlays/strokes (Status-Editor am Computer) – gelesen wie am Handy ([storyLayersOf]), in
 * handler.storyPosts dann mit overlays und strokes (eingebrannt wird nichts).
 * Stufe 68: „storyTools“, „storyWeather“ und „storyMusic“ aus [demoStoryTools] (handler.storyTools); „storyPost“ mit overlay
 * (Bytes des Bildes über dem Video), music und linkCard: false in handler.storyPosts. Ein Bild mit Musik wird am Handy zum
 * Video, hier bleibt es das Bild.
 * Stufe 69: „assistant“ und die übrigen Anfragen dieser Stufe aus [demoAssistant] (handler.assistant); in „chats“ steht assistant,
 * sobald er eingeschaltet ist.
 * Stufe 19: Zuschnitt (trimStartMs/trimEndMs) an „storyPost“ und an den Videos in „sendMedia“ wie das Handy geprüft
 * ([trimOf]); „sendMedia“ nimmt die Dateien aus „upload“ an, antwortet mit {job} und meldet gleich darauf das Ereignis
 * „progress“ mit done – gesendet wird nichts, was ankam, steht zum Prüfen in handler.mediaSends (je Teil trim; ab Stufe 29
 * auch mentions der Bildunterschrift, um den Leerraum davor verschoben wie DesktopMentions.caption; ab Stufe 48 viewOnce –
 * geprüft wie DesktopViewOnce.choice, Netz-Chats laut netCaps, auch die eines Tests in handler.extraChats).
 * Stufe 20: fremde Status stehen in handler.storyAuthors (leer; Verfasser wie in „stories“, dazu bridgeDown: Die Bridge
 * antwortet nicht) – „storyChat“ liefert den Chat mit dem Verfasser wie DesktopApi.storyChat, „startChat“ (ältere Handys)
 * den Einzelchat eines MeshUp-Kontakts, beide legen ihn bei Bedarf an (Ereignis „chats“); „storyMute“ schaltet stumm.
 * Was gefragt wurde, steht in handler.storyChats.
 * Stufe 33: Betrachter eigener Status in handler.storyViewers (Status-ID → [{key, name, at, liked, netLabel, network,
 * bridgeDown}]) – „storyViews“ nennt sie wie das Handy, „storyChat“ mit viewer liefert den Chat mit einem davon.
 */
function demoHandler(calls = null, sos = null, files = null, emit = null) {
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
  // Ankündigungsgruppe (Plan Etappe 2, data.Tallies): others[i] = Stimmen anderer nur als Zahl, othersVoters = so viele Abstimmende.
  const pollJson = (p) => ({
    multiple: p.multiple,
    voters: voted(p).length + (p.othersVoters || 0),
    endsAt: p.endsAt || null,
    closedAt: p.closedAt || null,
    canClose: !!p.own && !p.closedAt,
    options: p.options.map((text, i) => {
      const by = voted(p).filter(([, v]) => v.choices.includes(i));
      return { text, count: by.length + (p.others?.[i] || 0), mine: by.some(([k]) => k === me), recent: by.slice(0, 3).map(([k]) => people.get(k)) };
    }),
  });
  // Wer wie reagiert hat (DesktopApi.reactors) – je Nachricht, sonst leer.
  const reactors = {};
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
  // Stufe 16: eigenes Profil („profileSet“), Bilder dazu per „avatar“, Dateien vom Computer („upload“).
  // Stufe 18 ohne eigene Stufe: storyVideoMaxMs – so lang wird ein Videostatus höchstens (seit Stufe 19 90 s).
  const profile = { name: 'Anna', about: 'Hallo!', key: me, shortId: 'abcd1234', avatarId: null, storyVideoMaxMs: STORY_VIDEO_MAX_MS };
  const avatars = new Map();
  const uploads = new Map();
  const UPLOAD_ERROR = 'Übertragung vom Computer unvollständig – bitte noch einmal';
  const BAD_REQUEST = 'Ungültige Anfrage';
  // Kontakte wie „contacts“ (alle gespeichert, keiner blockiert) – auch die Auswahl im „Status-Datenschutz“.
  const contactList = [...recipients, { key: 'd4'.repeat(32), name: 'Tom Kälkert', about: 'Zelt!', avatarId: null }].map((c) => ({ ...c, shortId: c.key.slice(0, 16), verified: false, blocked: false }));
  // Stufe 18: „Status-Datenschutz“ wie SettingsRepository (beide Listen bleiben gespeichert) und eigene Status vom Computer.
  const privacy = { mode: 'contacts', except: [], only: [] };
  const myStories = [];
  /** Datei je Videostatus (story → {bytes, mime, name}) für „fileInfo“/„fileChunk“ und Foto bzw. Vorschaubild für „storyMedia“. */
  const storyFiles = new Map();
  const storyImages = new Map();
  const storyPosts = [];
  // Stufe 68: Wetter und Musik für den Status-Editor.
  const storyTools = demoStoryTools();
  // Stufe 69: KI-Assistent, Sprachnachrichten als Text, Vorlesen und Abwesenheit.
  const assistant = demoAssistant({ chats, emit, find: (id) => Object.values(messages).flat().find((m) => m.id === id) });
  /** Chatliste wie das Handy sie schickt: ab Stufe 69 mit dem Modus des Assistenten, solange er eingeschaltet ist. */
  const chatsNow = () => (assistant.state.enabled ? assistant.withModes(chats) : chats);
  // Stufe 19: was „sendMedia“ bekam (je Teil mit dem geprüften Zuschnitt).
  const mediaSends = [];
  // Stufe 20: fremde Status (Verfasser wie in „stories“, dazu bridgeDown) und was „storyChat“/„startChat“ lieferten.
  const storyAuthors = [];
  const storyChats = [];
  // Stufe 33: Betrachter eigener Status (Status-ID → Liste).
  const storyViewers = new Map();
  const storiesJson = () => ({
    authors: [
      ...(myStories.length ? [{ key: me, mine: true, name: profile.name, avatarId: profile.avatarId, network: null, netLabel: null, unseen: false, muted: false, stories: myStories }] : []),
      ...storyAuthors.map(({ bridgeDown, ...a }) => a),
    ],
    netStatus: null,
  });
  /**
   * Einzelchat mit [key] wie ChatRepository.chatForStory bzw. startChat: MeshUp-Kontakte über peerKey (neu mit dem Schlüssel
   * als ID wie in der App), Kontakte in einem anderen Netz über ihren Netz-Chat (neu wie über die Bridge angelegt).
   */
  const netChats = new Map();
  const directChat = (key, name, network = null, netLabel = null) => {
    const found = network ? netChats.get(key) : chats.find((c) => !c.group && !c.broadcast && c.peerKey === key)?.id;
    if (found && chats.some((c) => c.id === found)) return found;
    const id = network ? `net${chats.length}${Date.now()}` : key;
    const base = { id, title: name || `~${key.slice(0, 8)}`, group: false, avatarId: null, lastText: null, lastKind: null, lastOutgoing: null, lastStatus: null, lastTime: 0, unread: 0, muted: false, pinned: false, favorite: false, online: false, status: '', typing: false };
    chats.unshift(network ? { ...base, peerKey: null, network, netLabel, netKind: 'dm' } : { ...base, peerKey: key });
    if (network) netChats.set(key, id);
    emit?.({ t: 'event', e: 'chats', chats: chatsNow() });
    return id;
  };
  const storiesChanged = () => emit?.({ ...storiesJson(), t: 'event', e: 'stories' });
  // Eigene Listen der Chatliste (Stufe 45) wie DesktopChatLists.kt: Listen in der Reihenfolge der Chips, an den Chats lists.
  const chatLists = [];
  const LIST_COLORS = ['green', 'teal', 'blue', 'indigo', 'purple', 'pink', 'red', 'orange', 'amber', 'brown'];
  const listsJson = () =>
    chatLists.map((l) => ({ id: l.id, name: l.name, emoji: l.emoji, color: l.color, chats: chats.filter((c) => (c.lists || []).includes(l.id)).map((c) => c.id).sort() }));
  const setInList = (c, id, on) => {
    const ids = new Set(c.lists || []);
    if (on) ids.add(id);
    else ids.delete(id);
    if (ids.size) c.lists = [...ids].sort();
    else delete c.lists;
  };
  const listsChanged = () => {
    emit?.({ t: 'event', e: 'chatLists', lists: listsJson() });
    emit?.({ t: 'event', e: 'chats', chats: chatsNow() });
  };
  const listOf = (id) => {
    const l = chatLists.find((x) => x.id === id);
    if (!l) throw coded('Diese Liste gibt es nicht mehr', 'LIST_NOT_FOUND');
    return l;
  };
  /** Eigener Status wie storyJson in DesktopApi.kt. */
  const ownStory = (kind, o) => {
    const created = Date.now();
    const story = { id: `st${created}${myStories.length}`, kind, text: null, background: '#0078D4', font: 0, textScale: 1, w: 0, h: 0, ms: 0, created, expires: created + 24 * 60 * min, viewed: true, views: 0, likes: 0, liked: false, hasMedia: kind !== 2, video: kind === 1, network: null, netLabel: null, canLike: true, alsoNet: false, netAccount: null, link: null, ...o };
    myStories.push(story);
    storiesChanged();
    return story.id;
  };
  // Ältere Fotos, Dokumente und Links je Chat – nur in „Medien, Links und Doks“ (gallery), im Chat selbst stehen sie nicht
  // (die Demo hat keine ältere Geschichte für „more“). Fotos kommen als PNG (demoPng), Dokumente sind klein.
  const day = 24 * 60 * min;
  const galleryImages = new Map();
  const galleryDocs = new Map();
  const photo = (id, o, [w, h], rgb) => {
    galleryImages.set(id, { w, h, rgb });
    return msg(id, { kind: 1, image: { w, h }, ...o });
  };
  const doc = (id, o, name, mime, content) => {
    const bytes = Buffer.from(content);
    galleryDocs.set(id, { bytes, name, mime });
    const file = { name, size: bytes.length, mime, complete: true, have: 1, chunks: 1, own: !!o.outgoing, wanted: false, thumb: false, w: 0, h: 0, ms: 0, audio: null, music: null };
    return msg(id, { kind: 5, file, ...o });
  };
  const linked = (id, o, url, title, description) => msg(id, { text: url, link: { url, title, description, hasImage: false }, ...o });
  const tom = { sender: 'Tom Kälkert', senderKey: 'dd44' };
  const steven = { sender: 'Steven Burghardt', senderKey: 'cc33' };
  const own = { outgoing: true, sender: 'Du' };
  const older = {
    g1: [
      photo('gp1', { ...tom, text: 'Der See vom letzten Jahr', time: now - 9 * day }, [1600, 1200], [52, 120, 190]),
      photo('gp2', { ...steven, time: now - 9 * day + 2 * min, album: { id: 'ga1', index: 0 } }, [1200, 1600], [70, 150, 90]),
      photo('gp3', { ...steven, time: now - 9 * day + 2 * min + 1, album: { id: 'ga1', index: 1 } }, [1600, 1200], [200, 140, 60]),
      photo('gp4', { ...own, time: now - 8 * day }, [1080, 1080], [180, 80, 120]),
      doc('gd1', { ...tom, time: now - 7 * day }, 'Packliste.pdf', 'application/pdf', '%PDF-1.4\n% Demo\n'),
      doc('gd2', { ...own, text: 'Die Route', time: now - 6 * day }, 'Route_Schweden.gpx', 'application/gpx+xml', '<gpx version="1.1"/>'),
      linked('gl1', { ...tom, time: now - 5 * day }, 'https://3dns.eu/faehre', 'Fähre nach Trelleborg', 'Abfahrten und Preise'),
    ],
    aa11: [
      photo('ap1', { sender: 'Lucas Brandt', senderKey: 'aa11', time: now - 4 * day }, [1600, 900], [90, 90, 160]),
      linked('al1', { ...own, time: now - 3 * day }, 'https://git.3dns.eu/dom1nic/meshup', 'MeshUp', 'Nachrichten übers Mesh'),
    ],
    bb22: [
      photo('bp1', { sender: 'Mama', senderKey: 'bb22', text: 'Opa im Garten', time: now - 30 * day }, [1200, 1600], [120, 170, 80]),
      photo('bp2', { sender: 'Mama', senderKey: 'bb22', time: now - 29 * day }, [1600, 1200], [210, 180, 120]),
    ],
    cc33: [doc('cd1', { ...steven, time: now - 10 * day }, 'Angebot_Zelt.txt', 'text/plain', 'Zelt für 4 Personen, 120 €')],
  };
  const isMedia = (m) => m.kind === 1 || (m.kind === 5 && /^(image|video)\//.test(m.file?.mime || ''));
  const isDoc = (m) => m.kind === 5 && !isMedia(m);
  const isLink = (m) => !!m.link;
  const GALLERY_TABS = { media: isMedia, docs: isDoc, links: isLink };
  // Anrufliste wie DesktopCallLog.kt (Stufe 16), neueste zuerst; dazu Demo-Anrufe, sobald sie enden.
  const callLog = [
    { id: 'cl1', chat: 'aa11', peerKey: 'a1'.repeat(32), title: 'Lucas Brandt', avatarId: null, group: false, network: null, netLabel: null, outgoing: false, status: 'missed', missed: true, video: false, time: now - 35 * min, sec: 0 },
    { id: 'cl2', chat: 'g1', peerKey: null, title: 'Schweden 2026', avatarId: null, group: true, network: null, netLabel: null, outgoing: true, status: 'answered', missed: false, video: true, time: now - 3 * 60 * min, sec: 1520 },
    { id: 'cl3', chat: 'bb22', peerKey: 'b2'.repeat(32), title: 'Mama', avatarId: null, group: false, network: null, netLabel: null, outgoing: true, status: 'answered', missed: false, video: false, time: now - 26 * 60 * min, sec: 754 },
    { id: 'cl4', chat: 'bb22', peerKey: 'b2'.repeat(32), title: 'Mama', avatarId: null, group: false, network: null, netLabel: null, outgoing: true, status: 'unanswered', missed: false, video: false, time: now - 27 * 60 * min, sec: 0 },
    { id: 'cl5', chat: 'cc33', peerKey: 'c3'.repeat(32), title: 'Steven Burghardt', avatarId: null, group: false, network: null, netLabel: null, outgoing: false, status: 'declined', missed: false, video: true, time: now - 3 * day, sec: 0 },
    // Chat gelöscht: chat null, zurückrufen über startChat mit peerKey.
    { id: 'cl6', chat: null, peerKey: 'd4'.repeat(32), title: 'Tom Kälkert', avatarId: null, group: false, network: null, netLabel: null, outgoing: false, status: 'answered', missed: false, video: false, time: now - 5 * day, sec: 63 },
    // Anruf in WhatsApp (über die Bridge): kein MeshUp-Kontakt, zurückrufen nur am Handy.
    { id: 'cl7', chat: null, peerKey: null, title: 'Oma Gerda', avatarId: null, group: false, network: 'whatsapp', netLabel: 'WhatsApp', outgoing: false, status: 'missed', missed: true, video: false, time: now - 6 * day, sec: 0 },
    { id: 'cl8', chat: 'aa11', peerKey: 'a1'.repeat(32), title: 'Lucas Brandt', avatarId: null, group: false, network: null, netLabel: null, outgoing: false, status: 'failed', missed: false, video: false, time: now - 8 * day, sec: 0 },
  ];
  if (calls) {
    calls.onEnded = (c, connectedAt, reason) => {
      const end = Date.now();
      const status = connectedAt ? 'answered' : reason === 'Abgelehnt' ? 'declined' : c.outgoing ? 'unanswered' : 'missed';
      const sec = connectedAt ? Math.round((end - connectedAt) / 1000) : 0;
      callLog.unshift({ id: `cl${end}`, chat: c.chat, peerKey: c.group ? null : c.peerKey, title: c.name, avatarId: c.avatar ?? null, group: !!c.group, network: c.network || null, netLabel: c.netLabel || null, ...(c.network ? { canCall: true } : {}), outgoing: !!c.outgoing, status, missed: status === 'missed', video: !!c.video, time: end - sec * 1000, sec });
      emit?.({ t: 'event', e: 'calls', calls: callLog.slice(0, 100) });
    };
  }
  const intIn = (v, dflt, lo, hi) => Math.min(hi, Math.max(lo, Number.isInteger(v) ? v : dflt));
  const fileOrDemo = (req, fallback) => (files ? files.handle(req).then((r) => r ?? fallback()) : fallback());
  // Stand der Dateien (auf dem Handy geladen …) immer frisch, wie bei jeder Liste aus DesktopApi.kt.
  const fresh = (m) => (files?.files.has(m.id) ? { ...m, file: files.json(m.id) } : m);
  const textSends = [];
  const edits = [];
  const mentionChats = [];
  // Stufe 26: gefragte Infos zu Mitgliedern; bin ich Admin in „Schweden 2026“, gibt es dort ein anonymes Mitglied?
  const memberInfos = [];
  const group = { admin: true, anonymous: null };
  // Stufe 31: Mitglieder ohne gespeicherten Kontakt (--strangers) und die gesendeten Kontaktanfragen.
  const strangers = [];
  const contactRequests = [];
  // Stufe 35: Sticker wie DesktopApi (Vertrag in renderer/phonecompat.js) – gespeichert je SHA-256 (id), Favoriten und
  // „Zuletzt benutzt“ als Listen von IDs, Pakete; was am Computer erstellt bzw. gesendet wurde, zum Prüfen in Tests.
  const stickerStore = new Map();
  const stickerSets = { recent: [], favorites: [], packs: [] };
  const stickerCreates = [];
  const stickerSends = [];
  const stickerLoads = [];
  /** Nachricht → Zeitgeber, solange ihr Sticker aufs Handy lädt (nicht an der Nachricht: die geht als JSON raus). */
  const stickerTimers = new Map();
  const stickerOf = (id) => stickerStore.get(id) || null;
  const stickerEntry = (id) => {
    const s = stickerStore.get(id);
    return { id, emoji: s.emoji, animated: s.animated, lottie: s.lottie };
  };
  const putSticker = (bytes, mime, o = {}) => {
    const id = crypto.createHash('sha256').update(bytes).digest('hex');
    if (!stickerStore.has(id)) stickerStore.set(id, { id, bytes, mime, emoji: o.emoji ?? null, animated: !!o.animated, lottie: !!o.lottie, label: o.label ?? null, thumb: o.thumb ?? null });
    return id;
  };
  const packJson = (p) => ({ id: p.id, name: p.name, publisher: p.publisher });
  /** sticker an einer Nachricht wie DesktopApi.stickerJson; ready: liegt das Medium auf dem Handy? */
  const stickerJson = (id, ready = true) => {
    const s = stickerStore.get(id);
    const pack = stickerSets.packs.find((p) => p.ids.includes(id));
    return { id, emoji: s.emoji, animated: s.animated, lottie: s.lottie, pack: pack ? packJson(pack) : null, fav: stickerSets.favorites.includes(id), ready, label: s.label };
  };
  /** Nachricht mit Sticker: Art 1 (Foto) bzw. 5 (Datei – großes animiertes WebP, Lottie). */
  const stickerMessage = (mid, id, o = {}) => {
    const s = stickerStore.get(id);
    const asFile = s.lottie || s.animated;
    const file = asFile ? { name: s.lottie ? 'sticker.json' : 'sticker.webp', size: s.bytes.length, mime: s.mime, complete: o.ready !== false, have: 1, chunks: 1, own: !!o.outgoing, wanted: false, thumb: !!s.thumb, w: 512, h: 512, ms: 0, audio: null } : null;
    return msg(mid, { kind: asFile ? 5 : 1, text: '', image: asFile ? null : { w: 512, h: 512 }, file, sticker: stickerJson(id, o.ready !== false), ...o, ready: undefined });
  };
  const stickerChanged = () => emit?.({ t: 'event', e: 'stickers' });
  const messagesChanged = (chat) => emit?.({ t: 'event', e: 'messages', chat, messages: (messages[chat] || []).map(fresh) });
  /** Nachrichten mit diesem Sticker auf den neuen Stand (fav, Paket) bringen. */
  const refreshStickerMessages = (id) => {
    for (const [chat, list] of Object.entries(messages)) {
      let changed = false;
      for (const m of list) {
        if (m.sticker?.id !== id) continue;
        m.sticker = stickerJson(id, m.sticker.ready);
        changed = true;
      }
      if (changed) messagesChanged(chat);
    }
  };
  const stickerMessageOf = (id) => Object.values(messages).flat().find((m) => m.id === id && m.sticker) || null;
  // Stufe 41: Bilder eigener Emoji der Netze – SHA-256 → {mime, bytes} (wie filesDir/emoji am Handy).
  const customEmojis = new Map();
  const putCustomEmoji = (bytes, mime = 'image/png') => {
    const id = crypto.createHash('sha256').update(bytes).digest('hex');
    customEmojis.set(id, { mime, bytes });
    return id;
  };
  // Stufe 39: geteilte Sticker-Pakete – Nachricht → {local, name, publisher, ids} (local = Paket-ID beim Hinzufügen).
  const sharedPacks = new Map();
  const packMessageOf = (id) => Object.values(messages).flat().find((m) => m.id === id && m.stickerPack) || null;
  const useRecent = (id) => {
    stickerSets.recent = [id, ...stickerSets.recent.filter((x) => x !== id)].slice(0, 30);
  };
  const members = () => [...GROUP_MEMBERS, ...strangers];
  const saved = (key) => contactList.some((c) => c.key === key);
  // Stufe 46 (--communities): Beispiel-Community (DemoCommunities), erst mit addCommunityDemo.
  let communities = null;
  // Stufe 47: MeshUp-Community ohne Bridge (DemoMeshCommunities), erst mit addMeshCommunityDemo.
  let meshCommunities = null;
  // Stufe 62 (--feed): Feed (DemoFeed), erst mit addFeedDemo.
  let feed = null;
  const handler = (req) => fileOrDemo(req, () => {
    switch (req.t) {
      case 'feed':
        if (!feed) throw coded('Unbekannte Anfrage', 'UNKNOWN_REQUEST');
        return feed.handle(req);
      case 'feedMedia':
        if (!feed) throw coded('Unbekannte Anfrage', 'UNKNOWN_REQUEST');
        return feed.media(req);
      case 'forwardTargets':
        // Nur mit dem Feed (für „In Chat teilen“): die Chats als „Zuletzt“ – sonst wie bisher unbekannt.
        if (!feed) throw new Error('Nur auf dem Handy verfügbar');
        return feed.targets();
      case 'community':
        if (meshCommunities?.handles(req)) return meshCommunities.handle(req, communities);
        if (!communities) throw new Error('Nur auf dem Handy verfügbar');
        return communities.handle(req);
      case 'netMember': {
        const r = communities?.member(req);
        if (r) return r;
        throw new Error('Nur auf dem Handy verfügbar');
      }
      case 'profile':
        return { ...profile };
      case 'avatar': {
        // Eigenes Profilbild nach „profileSet“; sonst wie bisher.
        const a = avatars.get(req.avatarId);
        if (!a) throw new Error('Nur auf dem Handy verfügbar');
        return { mime: a.mime, data: a.data.toString('base64') };
      }
      case 'upload': {
        // Wie DesktopApi.upload: Stücke der Reihe nach, offset 0 beginnt neu.
        const offset = Number(req.offset) || 0;
        const prev = offset === 0 ? Buffer.alloc(0) : uploads.get(req.upload)?.bytes;
        if (!req.upload || !prev || prev.length !== offset) throw coded(UPLOAD_ERROR, 'UPLOAD');
        const bytes = Buffer.concat([prev, Buffer.from(String(req.data || ''), 'base64')]);
        uploads.set(req.upload, { name: req.name, bytes });
        return { received: bytes.length };
      }
      case 'profileSet': {
        // Wie DesktopApi.profileSet (Stufe 16): erst alles prüfen, dann speichern; danach das Ereignis „profile“.
        const name = req.name == null ? null : String(req.name).trim();
        const remove = req.avatarRemove === true;
        if (name === '') throw coded('Der Name darf nicht leer sein', 'NAME_EMPTY');
        if (req.avatarUpload != null && remove) throw coded('Ungültige Anfrage', 'BAD_REQUEST');
        let picture = null;
        if (req.avatarUpload != null) {
          const bytes = uploads.get(String(req.avatarUpload))?.bytes;
          if (!bytes || (req.avatarSize != null && bytes.length !== Number(req.avatarSize))) throw coded(UPLOAD_ERROR, 'UPLOAD');
          const mime = imageMime(bytes);
          uploads.delete(String(req.avatarUpload));
          if (!mime) throw coded('Bild konnte nicht gelesen werden', 'IMAGE');
          picture = { mime, data: bytes };
        }
        if (name == null && req.about == null && !picture && !remove) return {};
        if (name != null) profile.name = name.slice(0, 64);
        if (req.about != null) profile.about = String(req.about).trim().slice(0, 140);
        if (picture) {
          // Wie das Handy: der Name des Bildes trägt seinen Hash (ändert sich mit dem Bild).
          profile.avatarId = `me_${crypto.createHash('sha256').update(picture.data).digest('hex').slice(0, 12)}.jpg`;
          avatars.set(profile.avatarId, picture);
        } else if (remove) {
          profile.avatarId = null;
        }
        emit?.({ ...profile, t: 'event', e: 'profile' });
        return {};
      }
      case 'gallery': {
        // Wie DesktopApi.gallery (Stufe 16): „Medien, Links und Doks“ eines Chats, neueste zuerst nach (time, id), seitenweise.
        if (!req.chat) throw coded('Chat fehlt', 'CHAT_MISSING');
        if (!chats.some((c) => c.id === req.chat)) throw coded('Chat nicht gefunden', 'CHAT_NOT_FOUND');
        const inTab = Object.hasOwn(GALLERY_TABS, req.tab) ? GALLERY_TABS[req.tab] : null;
        if (!inTab) throw coded('Ungültige Anfrage', 'BAD_REQUEST');
        const all = [...(messages[req.chat] || []), ...(older[req.chat] || [])].map(fresh).filter((m) => !m.deleted && !m.viewOnce && (m.kind === 1 || m.kind === 5 || isLink(m)));
        const limit = intIn(req.limit, 60, 1, 200);
        const before = typeof req.beforeTime === 'number' ? req.beforeTime : null;
        const beforeId = String(req.beforeId ?? '');
        const list = all
          .filter(inTab)
          .filter((m) => before == null || m.time < before || (m.time === before && m.id < beforeId))
          .sort((a, b) => b.time - a.time || (a.id < b.id ? 1 : a.id > b.id ? -1 : 0));
        const r = { chat: req.chat, items: list.slice(0, limit).map((m) => ({ ...m, chat: req.chat })), more: list.length > limit };
        if (before == null) r.counts = { media: all.filter(isMedia).length, docs: all.filter(isDoc).length, links: all.filter(isLink).length, total: all.length };
        return r;
      }
      case 'media': {
        // Stufe 39: Vorschaubild einer Paketkarte (pack: i).
        if (req.pack != null) {
          const sp = sharedPacks.get(String(req.message));
          const id = sp?.ids[Number(req.pack)];
          if (!id || !packMessageOf(String(req.message))) throw coded('Datei nicht vorhanden', 'FILE_MISSING');
          return { mime: 'image/png', data: stickerOf(id).bytes.toString('base64') };
        }
        // Stufe 35: das Medium eines Stickers (sticker: true) bzw. sein Standbild (thumb). Liegt es noch nicht auf dem Handy,
        // lädt es das (wie aus dem Netz) und schickt die Nachricht danach mit ready: true erneut.
        const sm = stickerMessageOf(req.message);
        if (sm && (req.sticker || req.thumb)) {
          const s = stickerOf(sm.sticker.id);
          if (req.thumb) {
            if (!s.thumb) throw new Error('Nur auf dem Handy verfügbar');
            return { mime: 'image/png', data: s.thumb.toString('base64') };
          }
          if (!sm.sticker.ready) {
            stickerLoads.push(sm.id);
            if (!stickerTimers.has(sm.id)) {
              stickerTimers.set(sm.id, setTimeout(() => {
                sm.sticker = { ...stickerJson(s.id), ready: true };
                if (sm.file) sm.file = { ...sm.file, complete: true };
                const chat = Object.keys(messages).find((c) => messages[c].includes(sm));
                messagesChanged(chat);
              }, handler.stickerLoadMs));
            }
            throw coded('Der Sticker wird noch aufs Handy geladen', 'STICKER_LOADING');
          }
          return { mime: s.mime, data: s.bytes.toString('base64') };
        }
        // Fotos aus „Medien, Links und Doks“ (auch als Vorschau); sonst wie bisher nur auf dem Handy.
        const img = galleryImages.get(req.message);
        if (!img || req.link || req.map || req.card || req.cover) throw new Error('Nur auf dem Handy verfügbar');
        return { mime: 'image/png', data: demoPng(Math.round(img.w / 8), Math.round(img.h / 8), img.rgb).toString('base64') };
      }
      case 'fileInfo':
      case 'fileChunk':
      case 'download': {
        // Dokumente aus „Medien, Links und Doks“ (klein) bzw. Videostatus vom Computer (story): ganz auf dem Handy; storyMusic
        // (Stufe 68): der mit „storyMusic“ load geholte Titel.
        // Stufe 65: mit photo ein Foto des Beitrags in hoher Qualität (DemoFeed.photos) – das kann am Handy selbst noch laden.
        const d = req.feed != null ? feed?.file(req.feed, req.photo) : req.story != null ? storyFiles.get(req.story) : req.storyMusic != null ? storyTools.file(req.storyMusic) : galleryDocs.get(req.message);
        if (!d) throw new Error('Nur auf dem Handy verfügbar');
        const loading = d.ready === false;
        if (req.t === 'download') {
          if (loading) d.wanted = true;
          return {};
        }
        const chunkSize = chunkSizeFor(d.bytes.length);
        const chunks = Math.max(1, Math.ceil(d.bytes.length / chunkSize));
        if (req.t === 'fileInfo') return { name: d.name, mime: d.mime, size: d.bytes.length, chunkSize, chunks, have: loading ? 0 : chunks, complete: !loading, wanted: !!d.wanted };
        if (loading) throw coded('Die Datei ist noch nicht vollständig auf dem Handy', 'FILE_INCOMPLETE');
        const index = Number(req.index) || 0;
        if (index < 0 || index >= chunks) throw new Error('Die Datei ist noch nicht vollständig auf dem Handy');
        return { index, data: d.bytes.subarray(index * chunkSize, (index + 1) * chunkSize).toString('base64') };
      }
      case 'calls':
        // Anrufliste wie DesktopApi (Stufe 16), neueste zuerst.
        return { calls: callLog.slice(0, intIn(req.limit, 100, 1, 300)) };
      case 'storyPrivacy':
        // Wie DesktopApi (Stufe 18): Art und beide Listen, so wie gespeichert.
        return { mode: privacy.mode, except: [...privacy.except].sort(), only: [...privacy.only].sort() };
      case 'storyPrivacySet': {
        // Wie DesktopStories.privacyChange/privacyKeys: nur die Liste der gewählten Art; fehlt sie, bleibt die gespeicherte;
        // Schlüssel, die die Auswahl nicht anbietet und die nicht schon darin stehen, fallen weg; leer ist erlaubt.
        if (!['contacts', 'except', 'only'].includes(req.mode)) throw coded(BAD_REQUEST, 'BAD_REQUEST');
        if (req.mode !== 'contacts') {
          const list = req[req.mode];
          if (list != null && !Array.isArray(list)) throw coded(BAD_REQUEST, 'BAD_REQUEST');
          if (list != null) {
            const stored = privacy[req.mode];
            const offered = new Set(contactList.filter((c) => !c.blocked).map((c) => c.key));
            privacy[req.mode] = [...new Set(list.filter((k) => typeof k === 'string' && (offered.has(k) || stored.includes(k))))];
          }
        }
        privacy.mode = req.mode;
        return {};
      }
      case 'stories':
        return storiesJson();
      case 'storyTools':
      case 'storyWeather':
      case 'storyMusic':
        return storyTools.handle(req);
      case 'assistant':
      case 'assistantSet':
      case 'assistantLists':
      case 'assistantMode':
      case 'transcribe':
      case 'speak':
      case 'away':
      case 'awaySet':
        return assistant.handle(req);
      case 'storyPost': {
        // Wie DesktopApi.storyPost: Text, sonst die Datei aus „upload“ – ab Stufe 18 auch als Video (laut mime oder Kopf).
        const alsoNet = req.alsoNet === true;
        const caption = req.caption == null ? null : String(req.caption).trim().slice(0, 700) || null;
        if (req.upload == null) {
          const text = String(req.text ?? '').trim();
          if (!text) throw coded('Kein Text', 'NO_TEXT');
          storyPosts.push({ kind: 'text', text, alsoNet, background: req.background ?? null, font: Number(req.font) || 0 });
          return { story: ownStory(2, { text: text.slice(0, 700), background: /^#[0-9a-f]{6}$/i.test(req.background ?? '') ? req.background.toUpperCase() : '#0078D4', font: Number(req.font) || 0, hasMedia: false, alsoNet }) };
        }
        const up = uploads.get(String(req.upload));
        if (!up || (req.size != null && up.bytes.length !== Number(req.size))) throw coded(UPLOAD_ERROR, 'UPLOAD');
        uploads.delete(String(req.upload));
        const video = /^video\//i.test(String(req.mime ?? '').trim()) || sniffsAsVideo(up.bytes);
        // Stufe 40: Text, Emojis, Sticker und Zeichnungen vom Editor am Computer (ohne die Felder wie bisher).
        const layers = storyLayersOf(req);
        // Stufe 68: durchsichtiges Bild über dem Video, Ton und „ohne Linkkarte“ (ohne die Felder wie bisher).
        const extra = {};
        if (req.overlay != null) {
          const over = uploads.get(String(req.overlay));
          if (!over || over.bytes.length !== Number(req.overlaySize)) throw coded(UPLOAD_ERROR, 'UPLOAD');
          uploads.delete(String(req.overlay));
          extra.overlay = over.bytes;
        }
        if (req.music != null) {
          const { track, startMs, endMs } = req.music;
          if (!storyTools.track(track?.id) || !(startMs >= 0 && endMs > startMs)) throw coded(BAD_REQUEST, 'BAD_REQUEST');
          extra.music = { track, startMs, endMs };
        }
        if (req.linkCard === false) extra.linkCard = false;
        // Stufe 19: Zuschnitt nur an Videos, höchstens 90 s – vor allem anderen geprüft wie DesktopApi.trimOf.
        const trim = trimOf(req, video, sniffsAsVideo(up.bytes) ? mp4DurationMs(up.bytes) : null, STORY_VIDEO_MAX_MS);
        if (video) {
          // Das Handy liest es erst beim Umwandeln – der Simulator nur am Kopf.
          if (!sniffsAsVideo(up.bytes)) throw coded('Video konnte nicht gelesen werden', 'VIDEO');
          // Er wandelt nicht um und kürzt nicht, nennt aber die Dauer, wie das Handy sie nach dem Kürzen hätte.
          const full = mp4DurationMs(up.bytes);
          storyPosts.push({ kind: 'video', mime: req.mime ?? null, size: up.bytes.length, name: up.name, caption, alsoNet, ms: full, trim, ...(layers || {}), ...extra });
          const ms = trim ? trim.endMs - trim.startMs : Math.min(full ?? STORY_VIDEO_MAX_MS, STORY_VIDEO_MAX_MS);
          const id = ownStory(1, { text: caption, w: 720, h: 1280, ms, alsoNet });
          storyFiles.set(id, { bytes: up.bytes, mime: 'video/mp4', name: `Status_${id}.mp4` });
          storyImages.set(id, { mime: 'image/png', data: demoPng(90, 160, [40, 40, 60]) });
          return { story: id };
        }
        const mime = imageMime(up.bytes);
        if (!mime) throw coded('Bild konnte nicht gelesen werden', 'IMAGE');
        storyPosts.push({ kind: 'image', mime, size: up.bytes.length, name: up.name, caption, alsoNet, ...(layers || {}), ...extra });
        const id = ownStory(0, { text: caption, alsoNet });
        storyImages.set(id, { mime, data: up.bytes });
        return { story: id };
      }
      case 'sendMedia': {
        // Wie DesktopApi.sendMedia: Dateien aus „upload“; Videos ab Stufe 19 mit Zuschnitt – alles geprüft, bevor etwas
        // gesendet würde. Der Simulator sendet nichts, er meldet nur „fertig“.
        if (!req.chat) throw coded('Chat fehlt', 'CHAT_MISSING');
        const list = (Array.isArray(req.items) ? req.items : []).filter((it) => it && typeof it === 'object');
        const items = list.map((it) => {
          const up = uploads.get(String(it.upload));
          if (!up || (it.size != null && up.bytes.length !== Number(it.size))) throw coded(UPLOAD_ERROR, 'UPLOAD');
          const as = typeof it.as === 'string' ? it.as : 'file';
          const trim = trimOf(it, as === 'video', mp4DurationMs(up.bytes), null);
          // Stufe 29: Erwähnungen in der Bildunterschrift – Leerraum außen weg, die Bereiche rücken mit (DesktopMentions.caption).
          const raw = it.caption == null ? '' : String(it.caption);
          const shown = MeshMentions.trimmed(raw, Array.isArray(it.mentions) ? it.mentions : [], raw.length);
          const caption = shown.text || null;
          return { name: it.name ?? up.name, mime: it.mime ?? 'application/octet-stream', as, size: up.bytes.length, caption, mentions: caption ? shown.mentions : [], trim };
        });
        if (!items.length) throw coded(UPLOAD_ERROR, 'UPLOAD');
        // Stufe 48: „Einmal ansehen“ wie DesktopViewOnce.choice – genau ein Foto bzw. Video, im Netz-Chat nur laut
        // netCaps.viewOnce/viewOnceKinds (Chats der Demo und handler.extraChats); ohne Bildunterschrift.
        const viewOnce = req.viewOnce === true;
        if (viewOnce) {
          const c = [...chats, ...handler.extraChats].find((x) => x.id === req.chat);
          const kind = items.length === 1 ? items[0].as : null;
          const kinds = Array.isArray(c?.netCaps?.viewOnceKinds) ? c.netCaps.viewOnceKinds : ['image', 'video'];
          const ok = (kind === 'image' || kind === 'video') && (!c?.network || (c.netCaps?.viewOnce === true && kinds.includes(kind)));
          if (!ok) throw coded('„Einmal ansehen“ geht hier nicht – nur für ein einzelnes Foto oder Video, in Chats anderer Netze nur, wo das Netz es kann', 'VIEW_ONCE');
          items[0] = { ...items[0], caption: null, mentions: [] };
        }
        for (const it of list) uploads.delete(String(it.upload));
        const job = `job${Date.now()}${mediaSends.length}`;
        mediaSends.push({ chat: req.chat, quality: req.quality ?? null, replyTo: req.replyTo ?? null, job, items, viewOnce });
        setTimeout(() => emit?.({ t: 'event', e: 'progress', chat: req.chat, job, done: true, error: null }), 0);
        return { job };
      }
      case 'storyChat': {
        // Stufe 33: viewer = Betrachter eines eigenen Status („Gesehen von“) – sein Einzelchat wie ChatRepository.chatForViewer.
        if (req.viewer != null) {
          const own = myStories.find((x) => x.id === req.story);
          if (!own) throw coded('Bei dieser Nachricht nicht möglich', 'NOT_ALLOWED');
          const v = (storyViewers.get(own.id) ?? []).find((x) => x.key === req.viewer);
          if (!v || v.bridgeDown) throw coded('Chat ließ sich nicht anlegen', 'START_FAILED');
          const chat = directChat(v.key, v.name, v.network || null, v.netLabel || null);
          storyChats.push({ t: 'storyChat', story: req.story, viewer: req.viewer, chat });
          return { chat };
        }
        // Wie DesktopApi.storyChat (Stufe 20) mit ChatRepository.chatForStory: eigener Status NOT_ALLOWED; MeshUp-Kontakt:
        // sein Einzelchat; Kontakt in einem anderen Netz: der Einzelchat dort – antwortet die Bridge nicht, START_FAILED.
        if (myStories.some((x) => x.id === req.story)) throw coded('Bei dieser Nachricht nicht möglich', 'NOT_ALLOWED');
        const author = storyAuthors.find((a) => a.stories.some((x) => x.id === req.story));
        if (!author) throw coded('Status nicht gefunden', 'STORY_NOT_FOUND');
        if (author.network && author.bridgeDown) throw coded('Chat ließ sich nicht anlegen', 'START_FAILED');
        const chat = directChat(author.key, author.name, author.network || null, author.netLabel || null);
        storyChats.push({ t: 'storyChat', story: req.story, chat });
        return { chat };
      }
      case 'startChat': {
        // Wie DesktopApi „startChat“ (ältere Handys auch aus dem Status): nur MeshUp-Schlüssel, der Einzelchat bei Bedarf neu.
        const key = String(req.key ?? '');
        if (!/^[0-9a-f]{64}$/.test(key)) throw coded('Kontakt fehlt', 'CONTACT_MISSING');
        const chat = directChat(key, contactList.find((c) => c.key === key)?.name || storyAuthors.find((a) => a.key === key)?.name);
        storyChats.push({ t: 'startChat', key, chat });
        return { chat };
      }
      case 'storyMute': {
        // Wie DesktopApi: MeshUp-Schlüssel oder Kontakt in einem anderen Netz (x:-ID), sonst CONTACT_MISSING.
        const key = String(req.key ?? '');
        if (!/^[0-9a-f]{64}$/.test(key) && !/^x:[0-9a-f]{8}:[a-z0-9]{1,32}:[A-Za-z0-9._=-]{1,96}$/.test(key)) throw coded('Kontakt fehlt', 'CONTACT_MISSING');
        const author = storyAuthors.find((a) => a.key === key);
        if (author) {
          author.muted = req.muted !== false;
          storiesChanged();
        }
        return {};
      }
      case 'storyMedia':
      case 'storyDelete':
      case 'storyViews':
      case 'storySeen': {
        // Nur die eben vom Computer geposteten – alle anderen wie bisher nur auf dem Handy; fremde (Stufe 20) gesehen.
        const i = myStories.findIndex((x) => x.id === req.story);
        const other = storyAuthors.flatMap((a) => a.stories).find((x) => x.id === req.story);
        if (i < 0 && other && req.t === 'storySeen') {
          other.viewed = true;
          return {};
        }
        if (i < 0) throw new Error('Nur auf dem Handy verfügbar');
        if (req.t === 'storyMedia') {
          const img = storyImages.get(req.story);
          return { mime: img.mime, data: img.data.toString('base64') };
        }
        if (req.t === 'storyViews') return { views: (storyViewers.get(req.story) ?? []).map(({ key, name, at, liked, netLabel }) => ({ key, name, at, liked: !!liked, netLabel: netLabel ?? null })) };
        if (req.t === 'storyDelete') {
          myStories.splice(i, 1);
          storyFiles.delete(req.story);
          storyImages.delete(req.story);
          storiesChanged();
        }
        return {};
      }
      case 'stickers':
        return {
          recent: stickerSets.recent.map(stickerEntry),
          favorites: stickerSets.favorites.map(stickerEntry),
          packs: stickerSets.packs.map((p) => ({ ...packJson(p), stickers: p.ids.map(stickerEntry) })),
        };
      case 'stickerMedia': {
        // Die Sticker-ID heißt sticker – id ist die Nummer der Anfrage (wie DesktopApi).
        const s = stickerOf(String(req.sticker || ''));
        if (!s) throw coded('Sticker nicht gefunden', 'STICKER_NOT_FOUND');
        // still: Standbild (animierte, Lottie) – hier das Vorschaubild.
        if (req.still && s.thumb) return { mime: 'image/png', data: s.thumb.toString('base64') };
        return { mime: s.mime, data: s.bytes.toString('base64') };
      }
      case 'customEmoji': {
        // Stufe 41: Bild eines eigenen Emojis (DesktopApi.customEmojiMedia) – nur gültige Kennungen.
        const id = typeof req.emoji === 'string' ? req.emoji.toLowerCase() : '';
        if (!/^[0-9a-f]{64}$/.test(id)) throw coded('Ungültige Anfrage', 'BAD_REQUEST');
        const e = customEmojis.get(id);
        if (!e) throw coded('Datei fehlt', 'FILE_MISSING');
        return { mime: e.mime, data: e.bytes.toString('base64') };
      }
      case 'stickerSend': {
        if (!chats.some((c) => c.id === req.chat)) throw coded('Chat nicht gefunden', 'CHAT_NOT_FOUND');
        const s = stickerOf(String(req.sticker || ''));
        if (!s) throw coded('Sticker nicht gefunden', 'STICKER_NOT_FOUND');
        stickerSends.push({ chat: req.chat, sticker: s.id, replyTo: req.replyTo ?? null });
        const reply = req.replyTo ? Object.values(messages).flat().find((m) => m.id === req.replyTo) : null;
        (messages[req.chat] ||= []).push(stickerMessage(`sk${Date.now()}${stickerSends.length}`, s.id, { outgoing: true, sender: 'Du', time: Date.now(), status: 1, reply: reply ? { id: reply.id, kind: reply.kind, sender: reply.sender, text: reply.text || '' } : null }));
        useRecent(s.id);
        messagesChanged(req.chat);
        stickerChanged();
        return {};
      }
      case 'stickerFav': {
        const id = req.message != null ? stickerMessageOf(String(req.message))?.sticker.id : String(req.sticker || '');
        if (!id || !stickerOf(id)) throw coded('Sticker nicht gefunden', 'STICKER_NOT_FOUND');
        if (typeof req.fav !== 'boolean') throw coded(BAD_REQUEST, 'BAD_REQUEST');
        stickerSets.favorites = stickerSets.favorites.filter((x) => x !== id);
        if (req.fav) stickerSets.favorites.unshift(id);
        refreshStickerMessages(id);
        stickerChanged();
        return {};
      }
      case 'stickerPackAdd': {
        // Wie DesktopApi.stickerPackAdd: das geteilte Paket bei den eigenen Stickern anlegen (schon da: bleibt es).
        const m = packMessageOf(String(req.message || ''));
        const sp = m && sharedPacks.get(m.id);
        if (!sp) throw coded('Nachricht nicht gefunden', 'MESSAGE_NOT_FOUND');
        if (!m.stickerPack.ready) throw coded('Die Datei ist noch nicht vollständig auf dem Handy', 'FILE_INCOMPLETE');
        let pack = stickerSets.packs.find((p) => p.id === sp.local);
        if (!pack) {
          pack = { id: sp.local, name: sp.name, publisher: sp.publisher, ids: [...sp.ids] };
          stickerSets.packs.push(pack);
          stickerChanged();
        }
        m.stickerPack = { ...m.stickerPack, added: true };
        messagesChanged(Object.keys(messages).find((c) => messages[c].includes(m)));
        return { pack: pack.id, name: pack.name };
      }
      case 'stickerToPack': {
        const id = stickerMessageOf(String(req.message || ''))?.sticker.id;
        if (!id) throw coded('Sticker nicht gefunden', 'STICKER_NOT_FOUND');
        let pack = null;
        if (req.pack != null) {
          pack = stickerSets.packs.find((p) => p.id === req.pack);
          if (!pack) throw coded('Paket nicht gefunden', 'PACK_NOT_FOUND');
        } else if (typeof req.newPack === 'string' && req.newPack.trim()) {
          pack = { id: `pk${stickerSets.packs.length + 1}`, name: req.newPack.trim().slice(0, 64), publisher: profile.name, ids: [] };
          stickerSets.packs.push(pack);
        } else {
          throw coded(BAD_REQUEST, 'BAD_REQUEST');
        }
        if (!pack.ids.includes(id)) pack.ids.push(id);
        refreshStickerMessages(id);
        stickerChanged();
        return { pack: pack.id };
      }
      case 'stickerCreate': {
        // Wie DesktopApi.stickerCreate: erst alles prüfen (Upload, Bild, Ziel), dann speichern; Ziel ohne Angabe: Favoriten.
        const up = uploads.get(String(req.upload || ''));
        if (!up || (req.size != null && up.bytes.length !== Number(req.size))) throw coded(UPLOAD_ERROR, 'UPLOAD');
        const mime = imageMime(up.bytes);
        if (mime !== 'image/webp' && mime !== 'image/png') throw coded('Bild konnte nicht gelesen werden', 'IMAGE');
        let pack = null;
        if (req.pack != null) {
          pack = stickerSets.packs.find((p) => p.id === req.pack);
          if (!pack) throw coded('Paket nicht gefunden', 'PACK_NOT_FOUND');
        }
        if (req.send != null && !chats.some((c) => c.id === req.send)) throw coded('Chat nicht gefunden', 'CHAT_NOT_FOUND');
        uploads.delete(String(req.upload));
        if (!pack && typeof req.newPack === 'string' && req.newPack.trim()) {
          pack = { id: `pk${stickerSets.packs.length + 1}`, name: req.newPack.trim().slice(0, 64), publisher: profile.name, ids: [] };
          stickerSets.packs.push(pack);
        }
        const id = putSticker(up.bytes, mime, { emoji: typeof req.emoji === 'string' && req.emoji ? req.emoji : null });
        stickerCreates.push({ id, mime, size: up.bytes.length, name: req.name ?? null, emoji: req.emoji ?? null, pack: pack?.id ?? null, fav: req.fav === true || !pack, send: req.send ?? null, replyTo: req.replyTo ?? null });
        if (pack && !pack.ids.includes(id)) pack.ids.push(id);
        if ((req.fav === true || !pack) && !stickerSets.favorites.includes(id)) stickerSets.favorites.unshift(id);
        if (req.send != null) {
          const reply = req.replyTo ? Object.values(messages).flat().find((m) => m.id === req.replyTo) : null;
          (messages[req.send] ||= []).push(stickerMessage(`sk${Date.now()}c`, id, { outgoing: true, sender: 'Du', time: Date.now(), status: 1, reply: reply ? { id: reply.id, kind: reply.kind, sender: reply.sender, text: reply.text || '' } : null }));
          useRecent(id);
          messagesChanged(req.send);
        }
        stickerChanged();
        return { sticker: id };
      }
      case 'chats':
        return { chats: chatsNow() };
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
      case 'reactors':
        return { reactions: reactors[req.message] || [] };
      case 'votes': {
        const p = pollOf(req.message);
        return {
          question: p.question,
          multiple: p.multiple,
          options: p.options.map((text, i) => {
            const voters = voted(p).filter(([, v]) => v.choices.includes(i)).map(([k, v]) => ({ ...people.get(k), at: v.at }));
            // Wie DesktopApi.pollVoters: Platzhalter aus dem Stand einer Ankündigung nur als Zahl (count, others).
            return p.others?.[i] ? { text, voters, count: voters.length + p.others[i], others: p.others[i] } : { text, voters };
          }),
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
        // Stufe 21: mit Erwähnungen – sie stehen an der Nachricht wie bei DesktopMentions.json.
        textSends.push({ chat: req.chat, text: req.text, mentions: req.mentions ?? null });
        const list = (messages[req.chat] ||= []);
        const mentions = mentionsJson(req.mentions, me, true);
        list.push(msg(`x${Date.now()}`, { outgoing: true, sender: 'Du', text: req.text, time: Date.now(), status: 1, ...(mentions.length ? { mentions } : {}) }));
        // Mit Erwähnungen gleich der neue Verlauf (wie das Handy nach dem Speichern) – sonst wie bisher erst beim nächsten.
        if (mentions.length) emit?.({ t: 'event', e: 'messages', chat: req.chat, messages: list.map(fresh) });
        return { messageId: 'x' };
      }
      case 'edit': {
        edits.push({ message: req.message, text: req.text, mentions: req.mentions ?? null });
        const m = Object.values(messages).flat().find((x) => x.id === req.message);
        if (!m?.outgoing) throw coded('Nicht erlaubt', 'NOT_ALLOWED');
        m.text = req.text;
        m.edited = true;
        m.mentions = mentionsJson(req.mentions, me, true);
        return {};
      }
      case 'mentionChat': {
        // Wie DesktopApi.mentionChat (Stufe 21): Einzelchat mit einem erwähnten Mitglied, nie mit mir.
        mentionChats.push({ chat: req.chat, member: req.member });
        const member = members().find((m) => m.key === req.member);
        if (!member) throw coded('Nicht erlaubt', 'NOT_ALLOWED');
        const found = chats.find((c) => !c.group && !c.broadcast && c.peerKey === member.key);
        return { chat: found ? found.id : member.key };
      }
      case 'memberInfo': {
        // Wie DesktopApi.memberInfo (Stufe 26): wie „chatInfo“ eines Einzelchats, ohne einen anzulegen – nicht zu mir und
        // nicht zu anonymen Mitgliedern.
        memberInfos.push({ chat: req.chat, member: req.member });
        const member = req.chat === 'g1' ? members().find((m) => m.key === req.member) : null;
        if (!member) throw coded('Nicht erlaubt', 'NOT_ALLOWED');
        const found = chats.find((c) => !c.group && !c.broadcast && c.peerKey === member.key);
        const contact = contactList.find((c) => c.key === member.key);
        return {
          // Stufe 31: Anfrage möglich (kein gespeicherter Kontakt).
          request: !saved(member.key),
          group: false,
          key: member.key,
          shortId: member.key.slice(0, 16),
          name: contact?.name ?? found?.title ?? member.mentionName,
          alias: null,
          about: contact?.about ?? null,
          avatarId: null,
          bannerId: null,
          saved: !!(contact || found),
          verified: false,
          blocked: false,
          disappearing: found ? 0 : null,
          groups: [{ id: 'g1', title: 'Schweden 2026', avatarId: null }],
          chat: found?.id ?? null,
        };
      }
      case 'contactRequest': {
        // Wie DesktopApi.contactRequest (Stufe 31): nur Mitglieder von „Schweden 2026“; schon gespeichert → sent: false.
        const member = req.chat === 'g1' ? members().find((m) => m.key === req.member) : null;
        if (!member) throw coded('Nicht erlaubt', 'NOT_ALLOWED');
        contactRequests.push({ chat: req.chat, member: req.member });
        if (saved(member.key)) return { sent: false };
        contactList.push({ key: member.key, name: member.mentionName, about: '', avatarId: null, shortId: member.key.slice(0, 16), verified: false, blocked: false });
        return { sent: true };
      }
      case 'group': {
        // Stufe 59: Gruppen der MeshUp-Community-Demo (Moderatoren).
        const r = meshCommunities?.groupAction(req);
        if (r) return r;
        throw new Error('Nur auf dem Handy verfügbar');
      }
      case 'chatInfo':
        if (meshCommunities?.info(req.chat)) return meshCommunities.info(req.chat);
        if (communities?.info(req.chat)) return communities.info(req.chat);
        if (req.chat === 'bl11') {
          return { group: false, broadcast: true, title: chats.find((c) => c.id === 'bl11').title, name: null, autoName: `${recipients.length} Empfänger`, max: 256, recipients };
        }
        if (req.chat !== 'g1') throw new Error('Nur auf dem Handy verfügbar');
        return {
          group: true,
          title: 'Schweden 2026',
          avatarId: null,
          active: true,
          admin: group.admin,
          anonymous: false,
          disappearing: 0,
          members: [
            { key: 'ab'.repeat(32), name: 'Anna', mentionName: 'Anna', detail: null, me: true, admin: group.admin, anonymous: false, avatarId: null },
            ...members().map((m) => ({ ...m, detail: m.mentionName !== m.name ? m.mentionName : null, me: false, admin: false, anonymous: false, avatarId: null, request: !saved(m.key) })),
            ...(group.anonymous ? [{ ...group.anonymous, mentionName: group.anonymous.name, detail: null, me: false, admin: false, anonymous: true, avatarId: null }] : []),
          ],
        };
      case 'contacts':
        return { contacts: contactList.map((c) => ({ ...c })) };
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
      case 'chatLists':
        return { lists: listsJson() };
      case 'chatListSet': {
        const name = String(req.name ?? '').trim().slice(0, 40);
        if (!name) throw coded('Der Name darf nicht leer sein', 'NAME_EMPTY');
        // Die Liste heißt „list“ – „id“ ist die Kennung der Anfrage.
        const l = req.list ? listOf(req.list) : { id: crypto.randomUUID() };
        if (!req.list) chatLists.push(l);
        Object.assign(l, { name, emoji: req.emoji || null, color: LIST_COLORS.includes(req.color) ? req.color : l.color || 'green' });
        if (Array.isArray(req.chats)) for (const c of chats) setInList(c, l.id, req.chats.includes(c.id));
        listsChanged();
        return { list: l.id };
      }
      case 'chatListDelete': {
        const l = listOf(req.list);
        chatLists.splice(chatLists.indexOf(l), 1);
        for (const c of chats) setInList(c, l.id, false);
        listsChanged();
        return {};
      }
      case 'chatListAdd': {
        const l = listOf(req.list);
        const c = chats.find((x) => x.id === req.chat);
        if (!c) throw coded('Chat nicht gefunden', 'CHAT_NOT_FOUND');
        setInList(c, l.id, req.on !== false);
        listsChanged();
        return {};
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
  handler.storyPosts = storyPosts;
  handler.storyTools = storyTools;
  handler.assistant = assistant;
  // Stufe 45: eigene Listen – „Familie“ mit Mama und der Gruppe (für Bildschirmfotos, --lists).
  handler.chatLists = chatLists;
  handler.addListDemo = () => {
    const l = { id: '0b8a9c1e-1111-4222-8333-944445555666', name: 'Familie', emoji: '👪', color: 'pink' };
    chatLists.push(l, { id: '1b8a9c1e-1111-4222-8333-944445555666', name: 'Arbeit', emoji: null, color: 'indigo' });
    for (const c of chats) if (c.id === 'bb22' || c.id === 'g1') setInList(c, l.id, true);
  };
  // Foto bzw. Vorschaubild je eigenem Status (Story-ID → {mime, data}) – Werkzeuge können es ersetzen (story-editor-e2e.js).
  handler.storyImages = storyImages;
  handler.mediaSends = mediaSends;
  // Stufe 48: Netz-Chats eines Tests (mit netCaps), die „sendMedia“ mit viewOnce prüft wie das Handy.
  handler.extraChats = [];
  handler.storyAuthors = storyAuthors;
  handler.storyChats = storyChats;
  handler.storyViewers = storyViewers;
  // Stufe 21: was mit Erwähnungen gesendet bzw. bearbeitet wurde und welche Erwähnung angeklickt.
  handler.textSends = textSends;
  handler.edits = edits;
  handler.mentionChats = mentionChats;
  // Stufe 26: Infos zu Mitgliedern; Admin-Rolle und ein anonymes Mitglied ({key, name}) in „Schweden 2026“ umschalten.
  handler.memberInfos = memberInfos;
  handler.setGroupAdmin = (admin) => {
    group.admin = !!admin;
  };
  handler.setAnonymousMember = (member) => {
    group.anonymous = member;
  };
  // Stufe 31: gesendete Kontaktanfragen.
  handler.contactRequests = contactRequests;
  // Stufe 35: Sticker – was am Computer erstellt bzw. gesendet und welche Sticker erst geladen wurden.
  handler.stickerCreates = stickerCreates;
  handler.stickerSends = stickerSends;
  handler.stickerLoads = stickerLoads;
  handler.stickerSets = stickerSets;
  handler.stickerStore = stickerStore;
  /** So lange braucht ein Sticker, der erst aufs Handy muss (Tests stellen kürzer). */
  handler.stickerLoadMs = 1200;
  /**
   * Lucas schickt Sticker (--stickers): ein Foto-Sticker (😂, aus dem Paket „Tiere“), ein großes animiertes, das erst aufs
   * Handy muss (mit Standbild), ein Lottie-Sticker (mit Standbild), dazu ein eigener aus den Favoriten und eine Antwort auf
   * den ersten. Favoriten, „Zuletzt benutzt“ und das Paket gleich mit. Stufe 39: zwei geteilte Sticker-Pakete (eins lädt noch).
   */
  handler.addStickerDemo = () => {
    const laugh = putSticker(demoStickerPng(512, [250, 190, 40]), 'image/png', { emoji: '😂', label: 'Lachender Smiley' });
    const heart = putSticker(demoStickerPng(512, [225, 40, 70]), 'image/png', { emoji: '❤️' });
    const dog = putSticker(demoStickerPng(512, [150, 100, 60]), 'image/png', { emoji: '🐶' });
    const cat = putSticker(demoStickerPng(512, [120, 120, 130]), 'image/png', { emoji: '🐱' });
    const big = putSticker(demoStickerPng(384, [40, 160, 220]), 'image/png', { emoji: '🎉', animated: true, thumb: demoStickerPng(128, [40, 160, 220]) });
    const ball = putSticker(Buffer.from(JSON.stringify(demoLottie())), 'application/x-lottie+json', { emoji: '⚽', animated: true, lottie: true, thumb: demoStickerPng(128, [255, 140, 0]) });
    stickerSets.packs.push({ id: 'pk1', name: 'Tiere', publisher: 'Lucas Brandt', ids: [laugh, dog, cat] });
    stickerSets.favorites.push(heart, ball);
    stickerSets.recent.push(laugh, heart);
    const lucas = { sender: 'Lucas Brandt', senderKey: 'aa11' };
    const t0 = Date.now() - 8 * 60000;
    messages.aa11.push(
      stickerMessage('sk1', laugh, { ...lucas, time: t0 }),
      stickerMessage('sk2', heart, { outgoing: true, sender: 'Du', time: t0 + 60000, status: 3 }),
      stickerMessage('sk3', big, { ...lucas, time: t0 + 120000, ready: false }),
      stickerMessage('sk4', ball, { ...lucas, time: t0 + 180000 }),
      msg('sk5', { ...lucas, text: 'Der ist gut 😂', time: t0 + 240000, reply: { id: 'sk1', kind: 1, sender: 'Lucas Brandt', text: '😂 Sticker' } }),
    );
    // Stufe 39: Lucas teilt sein Paket „Haustiere“ (Art 12), dazu ein großes, das noch aufs Handy lädt.
    sharedPacks.set('sp1', { local: 'pk-lucas-haustiere', name: 'Haustiere', publisher: 'Lucas Brandt', ids: [dog, cat, laugh] });
    sharedPacks.set('sp2', { local: 'pk-lucas-gross', name: 'Großes Paket', publisher: null, ids: [heart] });
    const packMsg = (id, time, o) => msg(id, { ...lucas, kind: 12, time, text: `Sticker-Paket „${o.name}“`, stickerPack: { publisher: null, added: false, ready: true, ...o } });
    messages.aa11.push(
      packMsg('sp1', t0 + 300000, { name: 'Haustiere', count: 3, publisher: 'Lucas Brandt', previews: 3 }),
      packMsg('sp2', t0 + 360000, { name: 'Großes Paket', count: 60, previews: 1, ready: false }),
    );
    return { laugh, heart, dog, cat, big, ball };
  };
  /**
   * Stufe 41 (--emoji): eigene Emoji der Netze wie aus Steam – in „Schweden 2026“ schreibt Tom mit zwei Emoticons und einer
   * Erwähnung, schickt nur Emoticons (groß) und reagiert mit einem; die Bilder liefert „customEmoji“.
   */
  handler.addCustomEmojiDemo = () => {
    const happy = putCustomEmoji(demoStickerPng(54, [250, 190, 40]));
    const sad = putCustomEmoji(demoStickerPng(54, [70, 130, 220]));
    const e = (id, name, start, o = {}) => ({ start, length: name.length, name, id, animated: false, w: 54, h: 54, ...o });
    const tom = { sender: 'Tom Kälkert', senderKey: 'dd44' };
    const text = '*Gewonnen* :steamhappy: @Anna schau :steamsad:';
    const time = Date.now() - 900;
    messages.g1.push(
      msg('ce1', {
        ...tom,
        text,
        time,
        mentions: mentionsJson([{ id: me, start: 24, length: 5 }], me),
        emojis: [e(happy, ':steamhappy:', 11), e(sad, ':steamsad:', 36)],
        reactions: [{ emoji: ':steamhappy:', count: 2, mine: false, image: happy }, { emoji: '👍', count: 1, mine: true }],
      }),
      msg('ce2', { ...tom, text: ':steamhappy: :steamhappy:', time: time + 100, emojis: [e(happy, ':steamhappy:', 0), e(happy, ':steamhappy:', 13)] }),
    );
    return { happy, sad };
  };
  handler.customEmojis = customEmojis;
  /** Jana Weber (kein Kontakt) in „Schweden 2026“: Tom erwähnt sie, sie schreibt selbst (Name und Bild am Absender). */
  handler.addStrangerDemo = () => {
    if (!strangers.includes(STRANGER)) strangers.push(STRANGER);
    const text = '@Jana Weber kommt auch mit';
    messages.g1.push(msg('st1', { sender: 'Tom Kälkert', senderKey: 'dd44', text, time: Date.now() - 2000, mentions: mentionsJson([{ id: STRANGER.key, start: 0, length: 11 }], me, false, strangers) }));
    messages.g1.push(msg('st2', { sender: STRANGER.mentionName, senderKey: STRANGER.key, text: 'Hallo zusammen!', time: Date.now() - 1500 }));
  };
  /** Stufe 45: Beispiel-Community (DemoCommunities) in der Chatliste und für „community“. */
  handler.addCommunityDemo = () => {
    communities ??= new DemoCommunities(chats, emit);
    // Stufe 53: Bild von „Zeltlager 2027“ (nicht beigetreten) laut Bridge.
    avatars.set('cg-zelt', { mime: 'image/png', data: demoPng(96, 96, [40, 140, 200]) });
    return communities;
  };
  /** Stufe 62: Feed (DemoFeed) für „feed“, „feedMedia“ und das Video eines Beitrags; „In Chat teilen“ legt die Nachricht in den Chat. */
  handler.addFeedDemo = () => {
    feed ??= new DemoFeed({
      emit,
      uploads,
      profile,
      chats,
      share: (chat, text, link) => {
        const list = (messages[chat] ||= []);
        list.push(msg(`fs${Date.now()}${list.length}`, { outgoing: true, sender: 'Du', text, link, time: Date.now(), status: 1 }));
        emit?.({ t: 'event', e: 'messages', chat, messages: list.map(fresh) });
      },
    });
    return feed;
  };
  /** Stufe 47: MeshUp-Community (DemoMeshCommunities) in der Chatliste und für „community“. */
  handler.addMeshCommunityDemo = () => {
    meshCommunities ??= new DemoMeshCommunities(chats, emit);
    // Plan Etappe 2: Im „Sonntagslauf“ (nur Admins senden, ich nicht) kommen Reaktionen und Stimmen der anderen nur als Zähler
    // (data.Tallies) – meine eigene mit Namen, die anderen als „N weitere Mitglieder“.
    const kai = { sender: 'Kai Brunner', senderKey: 'c1'.repeat(32) };
    messages[DemoMeshCommunities.SONNTAG] ||= [
      msg('mt1', { ...kai, text: 'Strecke B heute', time: now - 95 * min, reactions: [{ emoji: '❤️', count: 4, mine: true }] }),
      msg('pt1', { ...kai, kind: 7, text: 'Welche Strecke am Sonntag?', time: now - 90 * min }),
    ];
    reactors.mt1 = [
      { key: me, name: 'Anna', emoji: '❤️', mine: true, image: null },
      { key: '#t:❤️', name: '3 weitere Mitglieder', emoji: '❤️', mine: false, others: 3 },
    ];
    polls.pt1 = {
      question: 'Welche Strecke am Sonntag?',
      multiple: false,
      options: ['Strecke A', 'Strecke B'],
      votes: new Map([[me, { choices: [1], at: now - 80 * min }]]),
      others: [2, 3],
      othersVoters: 5,
    };
    // Stufe 53: Vorschaubild von „Intervalltraining“ (nicht beigetreten) aus dem Community-Stand.
    avatars.set(DemoMeshCommunities.THUMB, { mime: 'image/png', data: demoPng(96, 96, [230, 120, 40]) });
    return meshCommunities;
  };
  /** Tom erwähnt mich, Steven und alle in „Schweden 2026“ (ungelesen: „@“ in der Chatliste). */
  handler.addMentionDemo = () => {
    const text = '@Anna kannst du @Steven Burghardt fragen? @alle bitte bis Freitag';
    const spans = [
      { id: me, start: 0, length: 5 },
      { id: GROUP_MEMBERS[1].key, start: 16, length: 17 },
      { id: '*', start: 42, length: 5 },
    ];
    messages.g1.push(msg('mn1', { sender: 'Tom Kälkert', senderKey: 'dd44', text, time: Date.now() - 1000, mentions: mentionsJson(spans, me) }));
    const g = chats.find((c) => c.id === 'g1');
    Object.assign(g, { lastText: `Tom: ${text}`, lastTime: Date.now() - 1000, lastId: 'mn1', unread: 3, mention: true });
  };
  return handler;
}

/**
 * Fremde Status (--stories, Stufe 20): Lucas (MeshUp-Kontakt mit Chat „Lucas Brandt“) mit zwei Textstatus und Oma Gerda
 * über WhatsApp (Kontakt in einem anderen Netz, ihr Einzelchat entsteht erst über die Bridge).
 */
function demoStoryAuthors() {
  const now = Date.now();
  const min = 60000;
  const story = (id, o) => ({ id, kind: 2, text: '', background: '#0078D4', font: 0, textScale: 1, w: 0, h: 0, ms: 0, created: now - 60 * min, expires: now + 20 * 60 * min, viewed: false, views: null, likes: null, liked: false, hasMedia: false, video: false, network: null, netLabel: null, canLike: true, alsoNet: false, netAccount: null, link: null, ...o });
  return [
    { key: 'a1'.repeat(32), mine: false, name: 'Lucas Brandt', avatarId: null, network: null, netLabel: null, unseen: true, muted: false, stories: [story('demo-lucas-0', { text: 'Morgens am See 🌅', background: '#1F7A72', created: now - 90 * min }), story('demo-lucas-1', { text: 'Neues Fahrrad! 🚲', background: '#7B47B8', created: now - 30 * min })] },
    { key: 'x:0a1b2c3d:whatsapp:4915112345678', mine: false, name: 'Oma Gerda', avatarId: null, network: 'whatsapp', netLabel: 'WhatsApp', unseen: true, muted: false, stories: [story('demo-gerda-0', { text: 'Grüße aus dem Garten 🌻', background: '#E65100', created: now - 15 * min, network: 'whatsapp', netLabel: 'WhatsApp', canLike: false })] },
  ];
}

/**
 * Stufe 46 (--communities): eine WhatsApp-Community wie DesktopApi sie liefert – „Sportverein Nord“ (ich Admin, Bridge mit
 * community.v1) mit Ankündigungen, „Vorstand“ (ich Admin), „Training“ (nur Admins senden, ich nicht) und laut Bridge
 * „Zeltlager 2027“ (nicht beigetreten); dazu die eigene Gruppe „Grillclub“ (Admin, ohne Community) zum Hinzufügen. Die
 * Befehle („community“, „netMember“ promote/demote) stehen in commands und ändern den Stand wie die Bridge.
 */
class DemoCommunities {
  static SPACE = 'x:ac8bed5d:verein';

  constructor(chats, emit) {
    this.chats = chats;
    this.emit = emit;
    this.commands = [];
    this.members = [];
    // Beitreten kann WhatsApp über die Bridge nicht (whatsmeow nur per Einladungslink) – für Tests einschaltbar.
    this.joinable = false;
    this.feature = true;
    // Stufe 53: Bilder nicht beigetretener Gruppen; Entfernen aus der Community nur, wo das Netz „remove“ nennt (Matrix).
    // Stufe 60: Moderatoren in Netz-Communitys (Bridge-Link 1.30, Matrix) – roles am Mitglied, memberRole mit moderator.
    this.modsApi = false;
    this.gapsApi = false;
    this.removable = false;
    const now = Date.now();
    const min = 60000;
    const S = DemoCommunities.SPACE;
    const net = () => ({ network: 'whatsapp', netLabel: 'WhatsApp', netCaps: { reply: true, react: true, community: this.feature } });
    const base = { group: true, avatarId: null, lastOutgoing: false, lastStatus: 3, muted: false, pinned: false, favorite: false, online: false, status: null, typing: false, peerKey: null };
    this.make = (id, title, o) => ({ ...base, ...net(), id, title, netKind: 'group', lastText: null, lastKind: null, lastTime: 0, unread: 0, parent: null, announce: false, locked: false, defaultSub: false, selfAdmin: false, topic: null, ...o });
    this.space = this.make(S, 'Sportverein Nord', { netKind: 'space', selfAdmin: true, topic: 'Alles rund um den Verein – Training, Termine und Fahrten.' });
    this.groups = [
      this.make('x:ac8bed5d:verein-ann', 'Sportverein Nord', { parent: S, defaultSub: true, announce: true, locked: true, selfAdmin: true, lastText: 'Jahreshauptversammlung am Freitag 19 Uhr', lastKind: 0, lastTime: now - 20 * min, unread: 1, lastId: 'cm1' }),
      this.make('x:ac8bed5d:verein-vorstand', 'Vorstand', { parent: S, selfAdmin: true, lastText: 'Lea: Haushalt ist fertig', lastKind: 0, lastTime: now - 45 * min, lastId: 'cm2' }),
      this.make('x:ac8bed5d:verein-training', 'Training', { parent: S, announce: true, lastText: 'Trainer: Heute fällt das Training aus', lastKind: 0, lastTime: now - 3 * 60 * min, lastId: 'cm3' }),
    ];
    this.grill = this.make('x:ac8bed5d:grillclub', 'Grillclub', { selfAdmin: true, lastText: 'Wer bringt Kohle?', lastKind: 0, lastTime: now - 26 * 60 * min, lastId: 'cm4' });
    this.remote = [
      { id: '120363001@g.us', chat: this.groups[0].id, name: 'Sportverein Nord', defaultSub: true, joined: true },
      { id: '120363002@g.us', chat: this.groups[1].id, name: 'Vorstand', defaultSub: false, joined: true },
      { id: '120363003@g.us', chat: this.groups[2].id, name: 'Training', defaultSub: false, joined: true },
      { id: '120363004@g.us', chat: null, name: 'Zeltlager 2027', defaultSub: false, joined: false },
    ];
    this.contacts = [
      { key: 'x:ac8bed5d:whatsapp:lid-1', name: 'Lea Vogt', about: '+49 170 1111111', avatarId: null },
      { key: 'x:ac8bed5d:whatsapp:lid-2', name: 'Paul Kern', about: '+49 170 2222222', avatarId: null },
    ];
    this.people = new Map([
      ['x:ac8bed5d:verein-vorstand', [
        { key: 'ab'.repeat(32), name: 'Anna', me: true, admin: true },
        { key: 'x:ac8bed5d:whatsapp:lid-1', name: 'Lea Vogt', me: false, admin: false },
        { key: 'x:ac8bed5d:whatsapp:lid-2', name: 'Paul Kern', me: false, admin: true },
      ]],
    ]);
    chats.unshift(this.space, ...this.groups, this.grill);
    // Stufe 50: Mitglieder der Community wie DesktopApi.communityMembers (ich, Admins, Moderatoren, Namen; memberCount 214).
    this.roster = [
      { key: 'ab'.repeat(32), name: 'Du', role: 'admin', mine: true, invited: false, anonymous: false, avatarId: null },
      { key: 'x:ac8bed5d:whatsapp:lid-2', name: 'Paul Kern', role: 'admin', mine: false, invited: false, anonymous: false, avatarId: null },
      { key: 'x:ac8bed5d:whatsapp:lid-5', name: 'Mara Moder', role: 'moderator', mine: false, invited: false, anonymous: false, avatarId: null },
      ...['Bea Brandt', 'Cem Arslan', 'Dana Voss', 'Eli Hahn'].map((name, i) => ({ key: `x:ac8bed5d:whatsapp:lid-${10 + i}`, name, role: 'member', mine: false, invited: false, anonymous: false, avatarId: null })),
    ];
    this.memberCount = 214;
    this.inviteCode = 'AbCdEf123456';
    this.dms = [];
  }

  changed() {
    this.emit?.({ t: 'event', e: 'chats', chats: this.chats });
  }

  /** Ohne community.v1 der Bridge: nur die Anzeige. */
  setFeature(on) {
    this.feature = !!on;
    for (const c of this.chats) if (c.network === 'whatsapp' && c.netCaps) c.netCaps = { ...c.netCaps, community: this.feature };
    this.changed();
  }

  chatOf(id) {
    return this.chats.find((c) => c.id === id) || null;
  }

  /** „chatInfo“ einer Gruppe der Demo wie DesktopApi.netChatInfo (Stufe 46: topic, community, groupSettings, promote/demote). */
  info(id) {
    const c = this.chatOf(id);
    if (!c || c.netKind === 'space' || !(c.parent === DemoCommunities.SPACE || c.id === this.grill.id)) return null;
    const members = (this.people.get(id) || [{ key: 'ab'.repeat(32), name: 'Anna', me: true, admin: c.selfAdmin }]).map((m) => ({ ...m, avatarId: null, mentionName: m.name, detail: null }));
    return {
      group: true, network: 'whatsapp', netLabel: 'WhatsApp', netKind: 'group', title: c.title, avatarId: null, active: true, disappearing: 0, phones: [], identifiers: [],
      security: 'Nachrichten in WhatsApp-Chats sind nur auf dem Weg zwischen MeshUp und der Bridge verschlüsselt.',
      memberCount: members.length, memberActions: c.selfAdmin ? ['kick', 'invite', 'revoke', 'promote', 'demote'] : ['invite'], reason: false, banned: [], invited: [],
      topic: c.topic, community: c.parent ? { id: this.space.id, title: this.space.title } : null,
      groupSettings: { announce: !!c.announce, locked: !!c.locked, canChange: !!c.selfAdmin && this.feature, canAnnounce: !c.defaultSub },
      netCaps: c.netCaps,
      members,
    };
  }

  /** „netMember“ promote/demote in der Demo (andere Aktionen: null = nicht zuständig). */
  member(req) {
    const list = this.people.get(req.chat);
    if (!list || !['promote', 'demote'].includes(req.action)) return null;
    this.members.push({ chat: req.chat, member: req.member, action: req.action });
    const m = list.find((x) => x.key === req.member);
    if (m) m.admin = req.action === 'promote';
    return {};
  }

  fail(message, code = 'NET_SETTING') {
    throw Object.assign(new Error(message), { code });
  }

  /** „community“ {action, …} wie DesktopApi.community. */
  async handle(req) {
    const { action } = req;
    this.commands.push(JSON.parse(JSON.stringify({ ...req, t: undefined, id: undefined })));
    const now = Date.now();
    if (action === 'networks') return { networks: this.feature ? [{ bridge: 'ac8bed5d'.repeat(8), network: 'whatsapp', login: 'l1', label: 'WhatsApp', account: null, maxName: 25 }] : [] };
    if (action === 'create') {
      const id = `x:ac8bed5d:neu${this.commands.length}`;
      this.chats.unshift(this.make(id, req.name, { netKind: 'space', selfAdmin: true, topic: req.description || null }));
      this.changed();
      return { chat: id };
    }
    if (req.chat !== DemoCommunities.SPACE && !['settings', 'info'].includes(action)) this.fail('Chat nicht gefunden', 'CHAT_NOT_FOUND');
    switch (action) {
      case 'groups':
        await new Promise((r) => setTimeout(r, 150));
        return { groups: this.remote.map((g) => ({ ...g, avatarId: this.gapsApi && !g.joined ? 'cg-zelt' : undefined })), canJoin: this.joinable };
      case 'join': {
        if (!this.joinable) this.fail('Einer Gruppe der Community kannst du nur am Handy beitreten.');
        const g = this.remote.find((x) => x.id === req.remote);
        if (!g) this.fail('Ungültige Anfrage', 'BAD_REQUEST');
        const id = `x:ac8bed5d:join-${g.id.split('@')[0]}`;
        g.joined = true;
        g.chat = id;
        this.chats.push(this.make(id, g.name, { parent: DemoCommunities.SPACE, lastTime: now }));
        this.changed();
        return { chat: id };
      }
      case 'linkable':
        return { groups: this.grill.parent ? [] : [{ id: this.grill.id, title: this.grill.title, avatarId: null }] };
      case 'link': {
        const c = this.chatOf(req.group);
        if (!c) this.fail('Chat nicht gefunden', 'CHAT_NOT_FOUND');
        c.parent = DemoCommunities.SPACE;
        this.remote.push({ id: '120363005@g.us', chat: c.id, name: c.title, defaultSub: false, joined: true });
        this.changed();
        return {};
      }
      case 'unlink': {
        const c = this.chatOf(req.group);
        if (!c) this.fail('Chat nicht gefunden', 'CHAT_NOT_FOUND');
        c.parent = null;
        this.remote = this.remote.filter((g) => g.chat !== c.id);
        this.changed();
        return {};
      }
      case 'contacts':
        return { contacts: this.contacts.map((c) => ({ ...c })) };
      // Stufe 50: Mitglieder sehen und einladen.
      case 'members': {
        // Stufe 60: was ich an der Rolle ändern darf – wie CommunityMembers.roleActions mit Moderatoren (Matrix-Space).
        const roles = (m) => {
          if (m.mine || m.invited || m.anonymous) return [];
          if (m.role === 'admin') return ['demote'];
          return m.role === 'moderator' ? ['promote', 'unmoderator'] : ['promote', 'moderator'];
        };
        const members = this.roster.map((m) => ({ ...m, ...(this.modsApi ? { roles: roles(m) } : {}) }));
        return { members, count: this.memberCount, partial: !this.feature, canInvite: this.feature, canInviteLink: this.feature, canRemove: this.gapsApi && this.removable };
      }
      // Stufe 58/60: Rolle am Mitglied der Community (admin bzw. moderator).
      case 'memberRole': {
        const m = this.roster.find((x) => x.key === req.member && !x.mine);
        if (!this.modsApi || !m) this.fail('Nicht erlaubt', 'NOT_ALLOWED');
        if (typeof req.moderator === 'boolean') m.role = req.moderator ? 'moderator' : 'member';
        else if (typeof req.admin === 'boolean') m.role = req.admin ? 'admin' : 'member';
        else this.fail('Ungültige Anfrage', 'BAD_REQUEST');
        return {};
      }
      // Stufe 53: aus der Community entfernen (Netz: member kick am space über die Bridge).
      case 'removeInfo':
        if (!this.removable) this.fail('Nicht erlaubt', 'NOT_ALLOWED');
        return { groups: 0, ban: false };
      case 'removeMember': {
        const m = this.roster.find((x) => x.key === req.member && !x.mine);
        if (!this.removable || !m) this.fail('Nicht erlaubt', 'NOT_ALLOWED');
        this.roster = this.roster.filter((x) => x !== m);
        this.memberCount--;
        return { removed: 1 };
      }
      case 'addMembers': {
        let added = 0;
        for (const key of req.members || []) {
          const c = this.contacts.find((x) => x.key === key);
          if (!c || this.roster.some((m) => m.key === key)) continue;
          this.roster.push({ key, name: c.name, role: 'member', mine: false, invited: false, anonymous: false, avatarId: null });
          this.memberCount++;
          added++;
        }
        return { added, failed: [] };
      }
      case 'inviteLink':
        if (req.reset) this.inviteCode = 'NeuerCode999';
        return { link: `https://chat.whatsapp.com/${this.inviteCode}`, resettable: true, joinRule: null, text: `https://chat.whatsapp.com/${this.inviteCode}` };
      case 'memberChat': {
        const m = this.roster.find((x) => x.key === req.member && !x.mine);
        if (!m) this.fail('Chat nicht gefunden', 'CHAT_NOT_FOUND');
        const id = `x:ac8bed5d:dm-${m.key.split(':').at(-1)}`;
        if (!this.chatOf(id)) {
          this.chats.push({ ...this.make(id, m.name, { netKind: 'dm', group: false, lastTime: now }), peerKey: m.key });
          this.dms.push(id);
          this.changed();
        }
        return { chat: id };
      }
      case 'createGroup': {
        const id = `x:ac8bed5d:gruppe${this.commands.length}`;
        this.chats.push(this.make(id, req.name, { parent: DemoCommunities.SPACE, selfAdmin: true, lastTime: now }));
        this.remote.push({ id: `12036301${this.commands.length}@g.us`, chat: id, name: req.name, defaultSub: false, joined: true });
        this.changed();
        return { chat: id };
      }
      case 'settings': {
        const c = this.chatOf(req.chat);
        if (!c?.selfAdmin) this.fail('Nicht erlaubt', 'NOT_ALLOWED');
        if (typeof req.announce === 'boolean') c.announce = req.announce;
        if (typeof req.locked === 'boolean') c.locked = req.locked;
        this.changed();
        return {};
      }
      case 'info': {
        const c = this.chatOf(req.chat);
        if (!c?.selfAdmin) this.fail('Nicht erlaubt', 'NOT_ALLOWED');
        if (typeof req.name === 'string') c.title = req.name;
        if (typeof req.description === 'string') c.topic = req.description || null;
        this.changed();
        return {};
      }
      default:
        this.fail('Ungültige Anfrage', 'BAD_REQUEST');
    }
    return {};
  }
}

/**
 * Stufe 47: eine MeshUp-Community wie DesktopApi sie liefert (data.MeshCommunities, ohne Bridge) – „Lauftreff Süd“ (ich Admin)
 * mit Ankündigungen (nur Admins senden, ich Admin), „Sonntagslauf“ (nur Admins senden, ich nicht) und laut Community-Stand
 * „Intervalltraining“ (nicht beigetreten, 9 Mitglieder); dazu die eigene MeshUp-Gruppe „Bergtour“ (Admin, ohne Community) zum
 * Hinzufügen. Befehle („community“) stehen in commands und ändern den Stand wie das Handy.
 */
class DemoMeshCommunities {
  static COMMUNITY = 'c0ffee00-0000-8000-8000-00000000c001';
  static ANN = 'a0000000-0000-8000-8000-00000000a001';
  static SONNTAG = 'a0000000-0000-8000-8000-00000000a002';
  static INTERVALL = 'a0000000-0000-8000-8000-00000000a003';
  static BERG = 'a0000000-0000-8000-8000-00000000a004';
  /** Stufe 53: Bild-ID des Vorschaubilds von „Intervalltraining“. */
  static THUMB = 'cg-intervall';

  constructor(chats, emit) {
    this.chats = chats;
    this.emit = emit;
    this.commands = [];
    const now = Date.now();
    const min = 60000;
    const C = DemoMeshCommunities.COMMUNITY;
    const base = { avatarId: null, lastOutgoing: false, lastStatus: 3, muted: false, pinned: false, favorite: false, online: false, status: null, typing: false, peerKey: null, network: null, active: true };
    this.group = (id, title, o) => ({ ...base, group: true, id, title, lastText: null, lastKind: null, lastTime: 0, unread: 0, parent: null, announce: false, defaultSub: false, selfAdmin: false, topic: null, admin: false, ...o });
    this.community = { ...base, group: false, id: C, title: 'Lauftreff Süd', community: true, selfAdmin: true, topic: 'Laufen in der Gruppe – drei Strecken, jede Woche.', lastText: null, lastKind: null, lastTime: 0, unread: 0 };
    this.groups = [
      this.group(DemoMeshCommunities.ANN, 'Lauftreff Süd', { parent: C, defaultSub: true, announce: true, selfAdmin: true, admin: true, lastText: 'Samstag 9 Uhr am Stadion', lastKind: 0, lastTime: now - 10 * min, unread: 2, lastId: 'mc1' }),
      this.group(DemoMeshCommunities.SONNTAG, 'Sonntagslauf', { parent: C, announce: true, lastText: 'Kai: Strecke B heute', lastKind: 0, lastTime: now - 90 * min, lastId: 'mc2' }),
    ];
    this.berg = this.group(DemoMeshCommunities.BERG, 'Bergtour', { selfAdmin: true, admin: true, lastText: 'Wer fährt mit?', lastKind: 0, lastTime: now - 30 * 60 * min, lastId: 'mc3' });
    this.state = [
      { id: DemoMeshCommunities.ANN, name: 'Lauftreff Süd', defaultSub: true, members: 14 },
      { id: DemoMeshCommunities.SONNTAG, name: 'Sonntagslauf', defaultSub: false, members: 6 },
      { id: DemoMeshCommunities.INTERVALL, name: 'Intervalltraining', defaultSub: false, members: 9 },
    ];
    this.pending = new Set();
    this.link = 'meshup://community?c=c0ffee00-0000-8000-8000-00000000c001&g=a0000000-0000-8000-8000-00000000a001&s=AAAAAAAAAAAAAAAAAAAAAA&a=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA&n=Lauftreff%20S%C3%BCd';
    this.contacts = [
      { key: 'c1'.repeat(32), name: 'Kai Brunner', about: 'Läuft gern', avatarId: null },
      { key: 'c2'.repeat(32), name: 'Mia Hofer', about: null, avatarId: null },
    ];
    chats.unshift(this.community, ...this.groups, this.berg);
    // Stufe 50: Mitglieder = Mitglieder der Ankündigungsgruppe (ich Admin, Kai Mitglied).
    this.roster = [
      { key: 'ab'.repeat(32), name: 'Du', role: 'admin', mine: true, invited: false, anonymous: false, avatarId: null },
      { key: 'c1'.repeat(32), name: 'Kai Brunner', role: 'member', mine: false, invited: false, anonymous: false, avatarId: null },
    ];
    // Stufe 51: Einladungen als Anfrage – eingehende (invites, Ereignis „communityInvites“) und eigene (sent: {key, name, declined}).
    this.invitesApi = false;
    this.invites = [];
    this.sent = [];
    // Stufe 53: Community löschen, Mitglieder entfernen, Bilder nicht beigetretener Gruppen.
    this.rolesApi = false;
    this.gapsApi = false;
    // Stufe 56: Gruppenanrufe ein/aus (callsOff an „chats“, groupSettings.calls/canCalls, settings {calls}).
    this.callsApi = false;
    // Stufe 59: Moderatoren in MeshUp-Gruppen – weitere Mitglieder in „chatInfo“ (moderator je Mitglied, canModerators), „group“.
    this.modApi = false;
    this.selfModerator = false;
    this.groupMembers = [
      { key: 'c1'.repeat(32), name: 'Kai Brunner', mentionName: 'Kai', detail: null, me: false, admin: false, moderator: false, anonymous: false, avatarId: null },
      { key: 'd4'.repeat(32), name: 'Lea Sommer', mentionName: 'Lea', detail: null, me: false, admin: false, moderator: false, anonymous: false, avatarId: null },
    ];
    // Gesperrte (Stufe 59: „ban“/„unban“, nur Admins und Moderatoren sehen die Liste).
    this.groupBans = [];
  }

  /** Stufe 59: „group“ {chat, action, …} an einer Gruppe der Demo (Moderatoren, aufnehmen, entfernen); null = nicht von hier. */
  groupAction(req) {
    const c = this.chatOf(req.chat);
    if (!c || c.community || c.network || !this.groups.concat(this.berg).includes(c)) return null;
    this.commands.push(JSON.parse(JSON.stringify({ ...req, t: undefined, id: undefined })));
    const m = this.groupMembers.find((x) => x.key === req.key);
    if (req.action === 'moderator') {
      if (!this.modApi || !c.selfAdmin || this.selfModerator || !m || m.admin) this.fail('Nicht erlaubt');
      m.moderator = req.moderator === true;
    } else if (req.action === 'remove') {
      if (!m || (!c.selfAdmin && (!this.selfModerator || m.admin || m.moderator))) this.fail('Nicht erlaubt');
      this.groupMembers = this.groupMembers.filter((x) => x !== m);
    } else if (req.action === 'add') {
      if (!c.selfAdmin && !this.selfModerator) this.fail('Nicht erlaubt');
    } else if (req.action === 'ban') {
      if (!this.modApi || !m || m.admin || (!c.selfAdmin && (!this.selfModerator || m.moderator))) this.fail('Nicht erlaubt');
      this.groupMembers = this.groupMembers.filter((x) => x !== m);
      this.groupBans.push({ key: m.key, name: m.name, member: m });
    } else if (req.action === 'unban') {
      const b = this.groupBans.find((x) => x.key === req.key);
      if (!this.modApi || !b || (!c.selfAdmin && !this.selfModerator)) this.fail('Nicht erlaubt');
      this.groupBans = this.groupBans.filter((x) => x !== b);
    }
    return {};
  }

  /** Stufe 56 einschalten: wie ein Handy ab DB 56 – die Ankündigungsgruppe hat Gruppenanrufe aus, die übrigen an. */
  enableGroupCalls() {
    this.callsApi = true;
    for (const c of this.groups.concat(this.berg)) c.callsOff = c.defaultSub === true;
    this.changed();
  }

  /** Stufe 51: Ereignis „communityInvites“ wie DesktopApi.pushCommunityInvites. */
  pushInvites() {
    this.emit?.({ t: 'event', e: 'communityInvites', invites: this.invites.map((i) => ({ ...i })) });
  }

  changed() {
    this.emit?.({ t: 'event', e: 'chats', chats: this.chats });
  }

  chatOf(id) {
    return this.chats.find((c) => c.id === id) || null;
  }

  /** Geht die Anfrage an eine MeshUp-Community (bzw. „create“ mit mesh, „settings“ einer MeshUp-Gruppe, „networks“)? */
  handles(req) {
    if (req.action === 'networks') return true;
    // Stufe 51: Einladungen betreffen (noch) keine bekannte Community.
    if (req.action === 'invites' || req.action === 'inviteAnswer') return true;
    if (req.action === 'create') return req.mesh === true;
    const c = this.chatOf(req.chat);
    return !!c && !c.network && (c.community === true || req.action === 'settings');
  }

  /** „chatInfo“ einer MeshUp-Gruppe der Demo (Stufe 47: topic, community, groupSettings mit canLock: false). */
  info(id) {
    const c = this.chatOf(id);
    if (!c || c.community || c.network || !this.groups.concat(this.berg).includes(c)) return null;
    const community = c.parent ? { id: this.community.id, title: this.community.title } : null;
    return {
      group: true, title: c.title, avatarId: null, bannerId: null, active: true, admin: !!c.selfAdmin, anonymous: false, disappearing: 0,
      topic: c.topic, community,
      groupSettings: {
        announce: !!c.announce, locked: false, canChange: !!c.selfAdmin, canAnnounce: !c.defaultSub, canLock: false,
        ...(this.callsApi ? { calls: c.callsOff !== true, canCalls: true } : {}),
      },
      members: [
        { key: 'ab'.repeat(32), name: 'Anna', mentionName: 'Anna', detail: null, me: true, admin: !!c.selfAdmin, anonymous: false, avatarId: null, ...(this.modApi ? { moderator: this.selfModerator } : {}) },
        ...(this.modApi ? this.groupMembers.map((x) => ({ ...x })) : []),
      ],
      ...(this.modApi ? { moderator: this.selfModerator && !c.selfAdmin, canModerators: !!c.selfAdmin } : {}),
      ...(this.modApi && (c.selfAdmin || this.selfModerator) ? { banned: this.groupBans.map((b) => ({ key: b.key, name: b.name })) } : {}),
    };
  }

  fail(message, code = 'NOT_ALLOWED') {
    throw Object.assign(new Error(message), { code });
  }

  /** „community“ {action, …} wie DesktopApi.meshCommunity; [net] = die Netz-Demo für „networks“. */
  async handle(req, net) {
    const { action } = req;
    this.commands.push(JSON.parse(JSON.stringify({ ...req, t: undefined, id: undefined })));
    const C = DemoMeshCommunities.COMMUNITY;
    if (action === 'networks') {
      const mesh = { mesh: true, bridge: null, network: null, login: null, label: 'MeshUp', account: null, maxName: 64 };
      const rest = net ? (await net.handle(req)).networks : [];
      return { networks: [mesh, ...rest] };
    }
    if (action === 'create') {
      const id = `c0ffee00-0000-8000-8000-0000000${String(this.commands.length).padStart(5, '0')}`;
      this.chats.unshift({ ...this.community, id, title: req.name, topic: req.description || null });
      this.changed();
      return { chat: id };
    }
    if (action === 'settings') {
      const c = this.chatOf(req.chat);
      if (!c?.selfAdmin) this.fail('Nicht erlaubt');
      if (req.announce === false && c.defaultSub) this.fail('Nicht erlaubt');
      if (typeof req.announce !== 'boolean' && typeof req.calls !== 'boolean') this.fail('Ungültige Anfrage', 'BAD_REQUEST');
      if (typeof req.announce === 'boolean') {
        // Wie ChatRepository.setAnnounce: „nur Admins senden“ an schaltet auch Gruppenanrufe aus (Stufe 56).
        if (req.announce && !c.announce && this.callsApi) c.callsOff = true;
        c.announce = req.announce;
      }
      if (typeof req.calls === 'boolean') {
        if (!this.callsApi) this.fail('Ungültige Anfrage', 'BAD_REQUEST');
        c.callsOff = !req.calls;
      }
      this.changed();
      return {};
    }
    if (action === 'invites') return { invites: this.invites.map((i) => ({ ...i })) };
    if (action === 'inviteAnswer') {
      const inv = this.invites.find((i) => i.id === req.invite);
      if (!inv) this.fail('Chat nicht gefunden', 'CHAT_NOT_FOUND');
      if (req.accept === true) inv.state = 'accepted';
      else this.invites = this.invites.filter((i) => i !== inv);
      this.pushInvites();
      return {};
    }
    if (req.chat !== C) this.fail('Chat nicht gefunden', 'CHAT_NOT_FOUND');
    switch (action) {
      case 'groups':
        return {
          groups: this.state.map((g) => {
            const chat = this.chatOf(g.id);
            const avatarId = this.gapsApi && !chat && g.id === DemoMeshCommunities.INTERVALL ? DemoMeshCommunities.THUMB : undefined;
            return { id: g.id, chat: chat ? chat.id : null, name: g.name, defaultSub: g.defaultSub, joined: !!chat, members: g.members, pending: this.pending.has(g.id), avatarId };
          }),
          canJoin: true,
        };
      case 'join':
        if (!this.state.some((g) => g.id === req.remote)) this.fail('Ungültige Anfrage', 'BAD_REQUEST');
        this.pending.add(req.remote);
        return { pending: true };
      case 'linkable':
        return { groups: this.berg.parent ? [] : [{ id: this.berg.id, title: this.berg.title, avatarId: null }] };
      case 'link': {
        const c = this.chatOf(req.group);
        if (!c) this.fail('Chat nicht gefunden', 'CHAT_NOT_FOUND');
        c.parent = C;
        this.state.push({ id: c.id, name: c.title, defaultSub: false, members: 4 });
        this.changed();
        return {};
      }
      case 'unlink': {
        const c = this.chatOf(req.group);
        if (!c) this.fail('Chat nicht gefunden', 'CHAT_NOT_FOUND');
        c.parent = null;
        this.state = this.state.filter((g) => g.id !== c.id);
        this.changed();
        return {};
      }
      case 'contacts':
        return { contacts: this.contacts.map((c) => ({ ...c })) };
      case 'createGroup': {
        const id = `a0000000-0000-8000-8000-0000000${String(this.commands.length).padStart(5, '0')}`;
        this.chats.push(this.group(id, req.name, { parent: C, selfAdmin: true, admin: true, lastTime: Date.now() }));
        this.state.push({ id, name: req.name, defaultSub: false, members: 1 + (req.members || []).length });
        this.changed();
        return { chat: id };
      }
      case 'info': {
        if (typeof req.name === 'string') this.community.title = req.name;
        if (typeof req.description === 'string') this.community.topic = req.description || null;
        this.changed();
        return {};
      }
      case 'invite':
        return { link: this.link, text: `Tritt meiner MeshUp-Community „${this.community.title}“ bei:\n${this.link}` };
      // Stufe 50: Mitglieder sehen und einladen.
      case 'members': {
        // Stufe 51: eigene Einladungen als invited (mit declined) am Ende.
        const sent = this.invitesApi
          ? this.sent.filter((s) => !this.roster.some((m) => m.key === s.key)).map((s) => ({ key: s.key, name: s.name, role: 'member', mine: false, invited: true, declined: !!s.declined, anonymous: false, avatarId: null }))
          : [];
        const canRemove = this.gapsApi && this.community.selfAdmin === true && !this.community.dissolved;
        // Stufe 58: je Mitglied, was ich an seiner Rolle ändern darf (wie CommunityMembers.roleActions am Handy).
        const roles = (m) => (!canRemove || m.mine || m.invited || m.anonymous ? [] : m.role === 'admin' ? ['demote'] : ['promote']);
        const listed = this.roster.map((m) => ({ ...m, ...(this.rolesApi ? { roles: roles(m) } : {}) }));
        return { members: [...listed, ...sent], count: this.roster.length, partial: false, canInvite: true, canInviteLink: true, canRemove };
      }
      // Stufe 58: Admin der Community machen bzw. als Admin entfernen (MeshUp: über die Ankündigungsgruppe).
      case 'memberRole': {
        const m = this.roster.find((x) => x.key === req.member);
        if (!this.rolesApi || !m || m.mine || typeof req.admin !== 'boolean') this.fail('Nicht erlaubt');
        m.role = req.admin ? 'admin' : 'member';
        return {};
      }
      // Stufe 53: aus der Community entfernen (wie MeshCommunities.removeMember – Admins nicht, ich nicht).
      case 'removeInfo':
        if (!this.gapsApi) this.fail('Ungültige Anfrage', 'BAD_REQUEST');
        return { groups: 1, ban: true };
      case 'removeMember': {
        const m = this.roster.find((x) => x.key === req.member);
        if (!this.gapsApi || !m || m.mine || m.role !== 'member') this.fail('Nicht erlaubt');
        this.roster = this.roster.filter((x) => x !== m);
        return { removed: 1 + (req.groups ? 1 : 0) };
      }
      // Stufe 53: Community löschen (auflösen) bzw. die aufgelöste aus der Liste nehmen.
      case 'dissolve': {
        if (!this.gapsApi || !this.community.selfAdmin) this.fail('Nicht erlaubt');
        Object.assign(this.community, { dissolved: true, selfAdmin: false });
        for (const c of this.chats) if (c.parent === C && c.id !== DemoMeshCommunities.ANN) c.parent = null;
        const ann = this.chatOf(DemoMeshCommunities.ANN);
        if (ann) ann.active = false;
        this.state = this.state.filter((g) => g.defaultSub);
        this.changed();
        return {};
      }
      case 'dismiss': {
        if (!this.community.dissolved) this.fail('Nicht erlaubt');
        this.chats.splice(this.chats.indexOf(this.community), 1);
        this.changed();
        return {};
      }
      case 'addMembers': {
        let added = 0;
        for (const key of req.members || []) {
          const c = this.contacts.find((x) => x.key === key);
          if (!c || this.roster.some((m) => m.key === key)) continue;
          if (this.invitesApi) {
            // Stufe 51: eine Einladung statt direkt hinzufügen (eine abgelehnte wird ersetzt).
            this.sent = this.sent.filter((s) => s.key !== key).concat({ key, name: c.name, declined: false });
          } else {
            this.roster.push({ key, name: c.name, role: 'member', mine: false, invited: false, anonymous: false, avatarId: null });
          }
          added++;
        }
        return this.invitesApi ? { added, invited: added, failed: [] } : { added, failed: [] };
      }
      case 'inviteRevoke': {
        const before = this.sent.length;
        this.sent = this.sent.filter((s) => s.key !== req.member);
        if (this.sent.length === before) this.fail('Nicht erlaubt');
        return {};
      }
      case 'inviteLink':
        if (req.reset) this.link = this.link.replace('AAAAAAAAAAAAAAAAAAAAAA', 'BBBBBBBBBBBBBBBBBBBBBB');
        return { link: this.link, resettable: true, joinRule: null, text: `Tritt meiner MeshUp-Community „${this.community.title}“ bei:\n${this.link}` };
      case 'inviteReset':
        this.link = this.link.replace('AAAAAAAAAAAAAAAAAAAAAA', 'BBBBBBBBBBBBBBBBBBBBBB');
        return { link: this.link, text: this.link };
      case 'leave': {
        const leave = new Set([C, DemoMeshCommunities.ANN, ...(req.groups ? this.state.map((g) => g.id) : [])]);
        for (let i = this.chats.length - 1; i >= 0; i--) if (leave.has(this.chats[i].id)) this.chats.splice(i, 1);
        this.changed();
        return {};
      }
      default:
        this.fail('Ungültige Anfrage', 'BAD_REQUEST');
    }
    return {};
  }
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

/**
 * Feed (Stufe 62, DesktopFeeds.kt) zum Ausprobieren und für tools/feed-e2e.js – erst mit handler.addFeedDemo() bzw. --feed.
 * Ich (Anna) folge Lucas (folgt mir auch) und Tom (ausgeblendet), Steven folgt mir, Mama ist ein Vorschlag; Jana ist kein
 * Kontakt (ihr Beitrag kommt als von Lucas geteilt). Beiträge wie DesktopFeeds.postJson: Fotos (1–3), ein Video, Linkkarte,
 * Hashtags, Reaktionen, Kommentare mit Bezug, dazu ältere Beiträge zum Blättern. Anfragen ändern den Stand wie das Handy und
 * melden es mit dem Ereignis „feed“; was ankam, steht in requests.
 *
 * Stufe 63 (api, vorbelegt; mit 62 verhält sich das Handy wie zuvor): „edit“ (mit mentions) und „mentionable“, „send“ mit mentions, mit
 * trimStartMs/trimEndMs (steht am Beitrag als trim) und einer GIF-Datei (am Beitrag gif statt video); notice(…) schickt das
 * Ereignis „feedNotice“.
 *
 * Stufe 64: request(key) lässt eine Folge-Anfrage eintreffen („people“ nennt sie in requests, „answerRequest“ beantwortet
 * sie), „followLink“, „timeline“ mit query, „prefs“/„setPrefs“, „boost“ mit comment, „draft“/„saveDraft“, „block“; am Video
 * ready und size (das Beispielvideo p2 gilt als noch nicht geladen, selbst gepostete liegen ganz vor), autoplay an den
 * Antworten.
 * Stufe 65: Umfragen (poll am Beitrag, „vote“, poll an „send“ – arrive({… poll: {options, counts, endsAt, myVote}}) legt eine
 * an), geplante Beiträge („schedule“, „scheduled“ – auch an „author“ beim eigenen Konto –, „cancelScheduled“,
 * „postScheduled“; runDue() postet Fälliges wie der Wecker des Handys) und Fotos in hoher Qualität (hqPhotos an
 * „prefs“/„setPrefs“; ist es an, tragen selbst gepostete Fotos full und kommen als Datei mit feed + photo; addHqPhoto legt
 * eine fremde Datei an, die am Handy noch lädt – photoArrived lässt sie ankommen).
 * Stufe 66: Mehrfachauswahl (poll nennt multi, myVotes, voters, closedAt, own; „vote“ nimmt options, poll an „send“ und
 * „schedule“ nimmt multi), „endPoll“ und „voters“ an der eigenen Umfrage (voteArrived(post, key, options) lässt die Stimme
 * eines Followers eintreffen), „editScheduled“ (an Ort und Stelle mit media keep | none, mit uploads als neuer Plan) und an
 * geplanten Beiträgen pollMulti, mentions, trimStartMs/trimEndMs.
 */
class DemoFeed {
  static ME = 'ab'.repeat(32);
  static LUCAS = 'a1'.repeat(32);
  static MAMA = 'b2'.repeat(32);
  static STEVEN = 'c3'.repeat(32);
  static TOM = 'd4'.repeat(32);
  static JANA = 'e5'.repeat(32);
  static NORA = 'f6'.repeat(32);
  static SHARE_PREFIX = 'https://meshup.3xd.eu/p/';

  /** uploads: Map der hochgeladenen Dateien (upload → {name, bytes}); share(chat, text, link): Nachricht in einen Chat legen. */
  constructor({ emit, uploads, profile, chats, share }) {
    const F = DemoFeed;
    this.emit = emit;
    this.uploads = uploads;
    this.profile = profile;
    this.chats = chats;
    this.share = share;
    this.requests = [];
    /** „Wer darf mir folgen“: everyone | contacts | approve (ab Stufe 63). */
    this.policy = 'everyone';
    /** Funktionsstufe, als die sich der Feed des Handys verhält (63: Bearbeiten, Erwähnungen, GIFs, Zuschneiden; 64: Anfragen, Suche, Einstellungen …). */
    this.api = 66;
    /** Stufe 64: Einstellungen des Feeds (FeedPrefs), Entwurf, Blockierte. Stufe 65: hqPhotos („Fotos in hoher Qualität“). */
    this.prefs = { keepDays: 90, autoplayVideos: true, notifyFollowers: true, notifyComments: true, notifyReactions: true, notifyMentions: true, hqPhotos: false };
    /** Stufe 65: Dateien der Fotos in hoher Qualität ("<Konto>/<ID>#<Nummer>" → {bytes, mime, name, ready, wanted}). */
    this.photos = new Map();
    /** Stufe 65: geplante Beiträge ({id, at, text, files, video, gif, trim, mentions, poll, thumb, failed}); „Wecker und Erinnerungen“ erlaubt? */
    this.scheduled = [];
    this.exactAlarms = true;
    this.draft = '';
    this.blocked = new Set();
    this.fresh = 2;
    this.seq = 0;
    this.images = new Map();
    this.videos = new Map();
    this.names = new Map([[F.ME, profile.name], [F.LUCAS, 'Lucas Brandt'], [F.MAMA, 'Mama'], [F.STEVEN, 'Steven Burghardt'], [F.TOM, 'Tom Kälkert'], [F.NORA, 'Nora Lindqvist']]);
    this.contacts = new Set([F.LUCAS, F.MAMA, F.STEVEN, F.TOM]);
    this.people = new Map([
      [F.LUCAS, { following: 2, follower: true, muted: false }],
      [F.STEVEN, { following: 0, follower: true, muted: false }],
      [F.TOM, { following: 2, follower: false, muted: true }],
    ]);
    /** Wer auf meine Beiträge reagiert hat: Beitrag → [{key, emoji, at}]. */
    this.likers = new Map();
    this.posts = [];
    const now = Date.now();
    const min = 60000;
    const img = (name, w, h, rgb) => {
      const id = `feed_${name}-0123456789ab.jpg`;
      this.images.set(id, demoPng(Math.round(w / 10), Math.round(h / 10), rgb));
      return { id, w, h };
    };
    const add = (o) => {
      this.posts.push({ text: null, images: [], video: null, link: null, reply: null, quote: null, boost: null, hint: null, likes: 0, replies: 0, reactions: [], myReaction: null, ...o });
    };
    add({
      author: F.LUCAS, id: 'p1', at: now - 12 * min, text: 'Drei Tage am See – so darf es bleiben! #urlaub #schweden\nPackliste: https://3dns.eu/packliste',
      images: [img('p1-1', 1600, 1200, [52, 120, 190]), img('p1-2', 1200, 1600, [70, 150, 90]), img('p1-3', 1600, 1200, [200, 140, 60])],
      link: { url: 'https://3dns.eu/packliste', title: 'Packliste Schweden', description: 'Zelt, Gaskocher und alles, was dazugehört', image: img('p1-link', 400, 400, [30, 30, 80]) },
      likes: 3, replies: 2, reactions: [{ emoji: '❤️', count: 2 }, { emoji: '👍', count: 1 }],
    });
    add({ author: F.ME, id: 'c1', at: now - 10 * min, text: 'Neid! Nächstes Jahr komme ich mit.', reply: { author: F.LUCAS, id: 'p1' } });
    add({ author: F.STEVEN, id: 'c2', at: now - 9 * min, text: 'Ich auch 🙋', reply: { author: F.LUCAS, id: 'p1' }, quote: { author: F.ME, id: 'c1' } });
    const thumb = img('p2-thumb', 720, 1280, [40, 40, 60]);
    add({ author: F.LUCAS, id: 'p2', at: now - 30 * min, text: 'Sonnenuntergang vom Steg', video: { ms: 42000, w: 720, h: 1280, thumb, ready: false } });
    this.videos.set(`${F.LUCAS}/p2`, { bytes: Buffer.from('demo-video-des-feeds'.repeat(64)), mime: 'video/mp4', name: 'Feed_p2.mp4' });
    add({ author: F.ME, id: 'p3', at: now - 55 * min, text: 'Erster eigener Beitrag vom Computer aus 😎 #urlaub', images: [img('p3-1', 1080, 1080, [180, 80, 120])], likes: 1, replies: 1, reactions: [{ emoji: '🎉', count: 1 }] });
    this.likers.set('p3', [{ key: F.LUCAS, emoji: '🎉', at: now - 50 * min }]);
    add({ author: F.STEVEN, id: 'c3', at: now - 40 * min, text: 'Läuft!', reply: { author: F.ME, id: 'p3' } });
    add({ author: F.LUCAS, id: 'b1', at: now - 90 * min, text: 'Wer kommt am Samstag zum Hafenfest? #hafenfest', boost: { author: F.JANA, id: 'j1', name: 'Jana Weber', at: now - 120 * min }, likes: 4, reactions: [{ emoji: '❤️', count: 4 }] });
    add({ author: F.TOM, id: 'p4', at: now - 100 * min, text: 'Ausgeblendeter Beitrag von Tom' });
    for (let i = 1; i <= 34; i++) add({ author: F.LUCAS, id: `old${i}`, at: now - (200 + i) * min, text: `Älterer Beitrag ${i}` });
  }

  nameOf(key, hint = null) {
    return this.names.get(key) || hint || `~${key.slice(0, 8)}`;
  }

  person(key) {
    const s = this.people.get(key) || { following: 0, follower: false, muted: false };
    return {
      key, name: this.nameOf(key), avatarId: null, mine: key === DemoFeed.ME, contact: this.contacts.has(key), following: s.following, follower: s.follower, muted: s.muted,
      ...(this.api >= 64 ? { requestAt: s.follower ? 0 : s.requestAt || 0 } : {}),
    };
  }

  /** Stufe 64: Video wie DesktopFeeds.postJson – ready (liegt am Handy ganz vor) und size. */
  videoJson(p) {
    const file = this.videos.get(`${p.author}/${p.id}`);
    return { ms: p.video.ms, w: p.video.w, h: p.video.h, thumbId: p.video.thumb?.id ?? null, ...(this.api >= 64 ? { ready: !!file && p.video.ready !== false, size: file ? file.bytes.length : 0 } : {}) };
  }

  /** Meine Stimme an der Umfrage q als Liste der gewählten Antworten (Stufe 66: myVotes; davor myVote). */
  static myVotes(q) {
    const list = Array.isArray(q.myVotes) ? q.myVotes : Number.isInteger(q.myVote) && q.myVote >= 0 ? [q.myVote] : [];
    return [...new Set(list.filter((i) => Number.isInteger(i) && i >= 0 && i < q.options.length))].sort((a, b) => a - b);
  }

  /** Ist die Umfrage q zu Ende? Abgelaufen oder (Stufe 66) vom Verfasser vorzeitig beendet – wie Feeds.pollEnded. */
  static pollEnded(q, now = Date.now()) {
    return q.closedAt > 0 || (q.endsAt > 0 && q.endsAt <= now);
  }

  /** Stufe 65: Umfrage wie DesktopFeeds.pollJson – oder null. Stufe 66: dazu multi, myVotes, voters, closedAt, own. */
  pollJson(p) {
    const q = p.reply ? null : p.poll;
    if (!q) return null;
    const counts = q.options.map((_, i) => Math.max(0, q.counts?.[i] || 0));
    const mine = DemoFeed.myVotes(q);
    const total = counts.reduce((a, b) => a + b, 0);
    const older = { options: [...q.options], endsAt: q.endsAt || 0, counts, total, myVote: mine.length ? mine[0] : -1, ended: this.api >= 66 ? DemoFeed.pollEnded(q) : q.endsAt > 0 && q.endsAt <= Date.now() };
    if (this.api < 66) return older;
    const multi = q.multi === true;
    return { ...older, multi, myVotes: multi ? mine : mine.slice(0, 1), voters: multi ? Math.max(q.voters || 0, ...counts) : total, closedAt: q.closedAt || 0, own: p.author === DemoFeed.ME && !p.boost };
  }

  /**
   * Stufe 65: Umfrage eines neuen Beitrags wie DesktopFeeds.pollOf + Feeds.newPoll: {options, days, multi} | null (keine) –
   * Unsinn wirft BAD_REQUEST. Stufe 66: multi (Mehrfachauswahl); ältere Handys überlesen das Feld.
   */
  pollDraft(req) {
    if (req.poll == null) return null;
    const bad = coded('Ungültige Anfrage', 'BAD_REQUEST');
    if (this.api < 65) return null;
    if (typeof req.poll !== 'object' || !Array.isArray(req.poll.options) || req.poll.options.some((o) => typeof o !== 'string')) throw bad;
    const options = req.poll.options.map((o) => o.replace(/[\r\n]/g, ' ').trim().slice(0, 80).trim()).filter(Boolean);
    const days = req.poll.days ?? 0;
    if (options.length < 2 || options.length > 6 || ![1, 3, 7, 0].includes(days)) throw bad;
    if (this.api >= 66 && req.poll.multi != null && typeof req.poll.multi !== 'boolean') throw bad;
    return { options, days, multi: this.api >= 66 && req.poll.multi === true };
  }

  /** Stufe 65: Liste „Geplant“ wie DesktopFeeds.scheduledJson, der nächste zuerst. Stufe 66: dazu, was das Bearbeiten braucht. */
  scheduledJson() {
    return [...this.scheduled]
      .sort((a, b) => a.at - b.at)
      .map((s) => ({
        id: s.id, at: s.at, text: s.text, images: s.video || s.gif ? 0 : s.files.length, video: !!s.video, gif: !!s.gif, poll: s.poll ? [...s.poll.options] : [], pollDays: s.poll?.days || 0, thumbId: s.thumb, failed: !!s.failed,
        ...(this.api >= 66 ? { pollMulti: s.poll?.multi === true, mentions: s.mentions || [], trimStartMs: s.trim?.startMs ?? null, trimEndMs: s.trim?.endMs ?? null } : {}),
      }));
  }

  /** Stufe 66: Stimme eines Followers an meiner Umfrage trifft ein (FeedRepository.receiveVote) – options leer nimmt sie zurück. */
  voteArrived(post, key, options, at = Date.now()) {
    const p = this.posts.find((x) => x.author === DemoFeed.ME && x.id === post && x.poll && !x.boost);
    if (!p || DemoFeed.pollEnded(p.poll)) return false;
    const votes = (p.poll.votes || []).filter((v) => v.key !== key);
    const chosen = [...new Set(options)].filter((i) => Number.isInteger(i) && i >= 0 && i < p.poll.options.length);
    if (chosen.length) votes.unshift({ key, options: p.poll.multi ? chosen : chosen.slice(0, 1), at });
    this.recount(p, votes);
    this.changed();
    return true;
  }

  /** Stand der eigenen Umfrage aus den einzelnen Stimmen (FeedRepository.recount) – am Beitrag und an seinen Abbildern. */
  recount(p, votes) {
    const counts = p.poll.options.map((_, i) => votes.filter((v) => v.options.includes(i)).length);
    const poll = { ...p.poll, votes, counts, voters: votes.length };
    for (const x of this.posts) if (x === p || (x.boost && x.boost.author === p.author && x.boost.id === p.id && x.poll)) x.poll = poll;
  }

  /** Stufe 65: Fälliges posten wie der Wecker des Handys (ScheduledMessages) – liefert die Zahl. */
  runDue(now = Date.now()) {
    const due = this.scheduled.filter((s) => s.at <= now && !s.failed);
    for (const s of due) this.postScheduled(s);
    if (due.length) this.changed();
    return due.length;
  }

  postScheduled(s) {
    this.scheduled = this.scheduled.filter((x) => x !== s);
    if (s.thumb) this.images.delete(s.thumb);
    return this.publish({ text: s.text || null, files: s.files, video: !!s.video, gif: !!s.gif, trim: s.trim, mentions: s.mentions, poll: s.poll });
  }

  /** Stufe 65: fremdes Foto in hoher Qualität – die Datei zu Foto index des Beitrags; ready false = lädt am Handy noch. */
  addHqPhoto(author, id, index, bytes, ready = true) {
    this.photos.set(`${author}/${id}#${index}`, { bytes, mime: 'image/png', name: `Feed_${id}_${index + 1}.png`, ready, wanted: false });
  }

  /** Stufe 65: Die Datei ist am Handy angekommen – Ereignis „feed“. */
  photoArrived(author, id, index) {
    const f = this.photos.get(`${author}/${id}#${index}`);
    if (f) f.ready = true;
    this.changed();
  }

  /**
   * Neuen eigenen Beitrag anlegen („send“ bzw. ein geplanter, der fällig ist): files = [{bytes, mime}], video/gif = die eine
   * Datei ist ein Video bzw. GIF. Liefert die ID.
   */
  publish({ text, files, video, gif, trim = null, mentions = [], poll = null, reply = null, quote = null }) {
    const F = DemoFeed;
    const id = `n${++this.seq}`;
    const post = { author: F.ME, id, at: Date.now(), text, images: [], video: null, link: null, reply, quote: reply ? quote : null, boost: null, likes: 0, replies: 0, reactions: [], myReaction: null };
    if (trim) post.trim = trim;
    if (this.api >= 63) post.mentions = mentions;
    // Stufe 65: Das Ende der Umfrage zählt ab dem Posten.
    if (poll) post.poll = { options: poll.options, endsAt: poll.days > 0 ? Date.now() + poll.days * 86400000 : 0, counts: poll.options.map(() => 0), myVote: -1, myVotes: [], multi: poll.multi === true, voters: 0, closedAt: 0, votes: [] };
    if (gif) {
      post.gif = { w: 320, h: 240, thumb: null, size: files[0].bytes.length };
      this.videos.set(`${F.ME}/${id}`, { bytes: files[0].bytes, mime: 'image/gif', name: `Feed_${id}.gif` });
    } else if (video) {
      post.video = { ms: trim ? trim.endMs - trim.startMs : 5000, w: 640, h: 360, thumb: null };
      this.videos.set(`${F.ME}/${id}`, { bytes: files[0].bytes, mime: 'video/mp4', name: `Feed_${id}.mp4` });
    } else {
      post.images = files.map((f, i) => {
        const image = `feed_${id}-${i + 1}-0123456789ab.jpg`;
        this.images.set(image, f.bytes);
        // Stufe 65, „Fotos in hoher Qualität“: jedes Foto dazu als eigene Datei (hier dieselben Bytes), die eigene liegt ganz vor.
        if (this.api >= 65 && this.prefs.hqPhotos) this.photos.set(`${F.ME}/${id}#${i}`, { bytes: f.bytes, mime: 'image/jpeg', name: `Feed_${id}_${i + 1}.jpg`, ready: true, wanted: false });
        return { id: image, w: 800, h: 600 };
      });
    }
    this.posts.push(post);
    if (reply) {
      const parent = this.posts.find((p) => p.author === reply.author && p.id === reply.id);
      if (parent) parent.replies++;
    }
    return id;
  }

  /** Hochgeladene Dateien einer Anfrage (uploads) abholen: [{name, bytes, mime}] – unvollständig wirft UPLOAD. */
  takeUploads(ups) {
    return ups.map((u) => {
      const f = this.uploads.get(u.upload);
      if (!f || (u.size != null && f.bytes.length !== u.size)) throw coded('Übertragung vom Computer unvollständig – bitte noch einmal', 'UPLOAD');
      this.uploads.delete(u.upload);
      return { ...f, mime: u.mime || null };
    });
  }

  /** Offene Folge-Anfragen, neueste zuerst (FeedLists.requests). */
  openRequests() {
    return [...this.people].filter(([, s]) => s.requestAt > 0 && !s.follower).sort((a, b) => b[1].requestAt - a[1].requestAt).map(([k]) => k);
  }

  /** Stufe 64: Folge-Anfrage von key trifft ein („Jede Anfrage bestätigen“) – Ereignis „feed“ und Hinweis „request“. */
  request(key, at = Date.now()) {
    const s = this.people.get(key) || { following: 0, follower: false, muted: false };
    s.requestAt = at;
    this.people.set(key, s);
    this.changed();
    this.notice({ kind: 'request', key });
  }

  /** Beitrag wie DesktopFeeds.postJson. */
  json(p) {
    const F = DemoFeed;
    const target = p.boost ? p.boost.author : p.author;
    return {
      author: p.author,
      id: p.id,
      name: this.nameOf(p.author),
      avatarId: null,
      mine: p.author === F.ME,
      at: p.at,
      text: p.text,
      // Stufe 65: full = die Datei in voller Qualität (ready: liegt am Handy ganz vor) – null: nur die Vorschau.
      images: this.api >= 65
        ? p.images.map((img, i) => {
            const f = this.photos.get(`${p.author}/${p.id}#${i}`);
            return { ...img, full: f ? { ready: f.ready !== false, size: f.bytes.length } : null };
          })
        : p.images,
      video: p.video ? { ms: p.video.ms, w: p.video.w, h: p.video.h, thumbId: p.video.thumb?.id ?? null } : null,
      link: p.link ? { url: p.link.url, title: p.link.title, description: p.link.description, imageId: p.link.image?.id ?? null } : null,
      reply: p.reply,
      quote: p.quote ? { ...p.quote, name: this.nameOf(p.quote.author) } : null,
      boost: p.boost ? { author: p.boost.author, id: p.boost.id, name: this.nameOf(p.boost.author, p.boost.name), avatarId: null, contact: this.contacts.has(p.boost.author), at: p.boost.at } : null,
      likes: p.likes,
      replies: p.replies,
      reactions: p.reactions,
      myReaction: p.myReaction,
      canBoost: target !== F.ME && !p.reply,
      canDelete: p.author === F.ME || (!!p.reply && p.reply.author === F.ME),
      contact: this.contacts.has(p.author),
      ...(this.api >= 63
        ? {
            // Ein GIF steht nicht in video; sein erstes Bild zusätzlich als Foto (für ältere Computer).
            video: p.video && !p.gif ? this.videoJson(p) : null,
            gif: p.gif ? { w: p.gif.w, h: p.gif.h, thumbId: p.gif.thumb?.id ?? null, size: p.gif.size } : null,
            mentions: p.mentions || [],
            editedAt: p.editedAt || 0,
            canEdit: p.author === F.ME && !p.boost,
          }
        : {}),
      // Stufe 64: eigener Text des Teilenden an einem geteilten Beitrag.
      ...(this.api >= 64 ? { comment: p.boost && p.comment ? p.comment : null } : {}),
      // Stufe 65: Umfrage.
      ...(this.api >= 65 ? { poll: this.pollJson(p) } : {}),
    };
  }

  /** Erwähnungen einer Anfrage wie FeedRepository: brauchbare Bereiche im Text, nur wer mir folgt. */
  mentionsOf(text, mentions) {
    if (!text || !Array.isArray(mentions)) return [];
    return mentions
      .filter((m) => m && this.people.get(m.id)?.follower && Number.isInteger(m.start) && Number.isInteger(m.length) && text[m.start] === '@' && m.start + m.length <= text.length)
      .map((m) => ({ id: m.id, start: m.start, length: m.length }));
  }

  /** Stufe 63: Hinweis wie Notifier.notifyFeed – Ereignis „feedNotice“ (kind follow | comment | answer | reaction | mention). */
  notice({ kind, key, author = null, post = null, text = null, others = 0, item = null }) {
    if (this.api < 63) return;
    this.emit?.({ t: 'event', e: 'feedNotice', kind, key, name: this.nameOf(key), avatarId: null, author: post ? author : null, post: author ? post : null, text: kind === 'follow' ? null : text, others, ...(item ? { item } : {}) });
  }

  find(author, id) {
    return this.posts.find((p) => p.author === author && p.id === id) || this.posts.find((p) => p.boost && p.boost.author === author && p.boost.id === id) || null;
  }

  /** Zeitleiste wie FeedDao.observeTimeline: keine Kommentare, ohne Ausgeblendete, neueste zuerst. */
  timeline() {
    const muted = (key) => this.people.get(key)?.muted === true;
    return this.posts.filter((p) => !p.reply && !muted(p.author) && !(p.boost && muted(p.boost.author))).sort((a, b) => b.at - a.at || (a.id < b.id ? -1 : 1));
  }

  page(list, req) {
    const limit = Math.min(100, Math.max(1, Number(req.limit) || 30));
    const rest = req.beforeAt == null ? list : list.filter((p) => p.at < req.beforeAt || (p.at === req.beforeAt && p.id > String(req.beforeId || '')));
    return { posts: rest.slice(0, limit).map((p) => this.json(p)), more: rest.length > limit };
  }

  static tags(text) {
    return [...new Set([...String(text || '').matchAll(/(?<![\p{L}\p{N}_#])#([\p{L}\p{N}_]{2,50})/gu)].map((m) => m[1].toLowerCase()))];
  }

  changed() {
    this.emit?.({ t: 'event', e: 'feed', new: this.fresh });
  }

  /** Neuer fremder Beitrag trifft ein (für Tests): Punkt an der Leiste, Ereignis „feed“. */
  arrive(o) {
    this.posts.push({ text: null, images: [], video: null, link: null, reply: null, quote: null, boost: null, likes: 0, replies: 0, reactions: [], myReaction: null, at: Date.now(), ...o });
    if (!o.reply) this.fresh++;
    this.changed();
  }

  media(req) {
    const data = this.images.get(String(req.image));
    if (!data) throw coded('Datei nicht gefunden', 'FILE_MISSING');
    return { mime: 'image/png', data: data.toString('base64') };
  }

  /** Video eines Beitrags für „fileInfo“/„fileChunk“ (feed: "<Konto>/<ID>") – mit photo (Stufe 65) eins seiner Fotos in hoher Qualität. */
  file(ref, photo = null) {
    if (photo != null) return (this.api >= 65 && this.photos.get(`${ref}#${photo}`)) || null;
    return this.videos.get(String(ref)) || null;
  }

  targets() {
    return {
      sections: [{ section: 'recent', network: null, targets: this.chats.filter((c) => !c.broadcast).map((c) => ({ id: c.id, title: c.title, subtitle: null, avatarId: null, group: !!c.group, broadcast: false, netLabel: null, favorite: false, newChat: false })) }],
      loading: null,
    };
  }

  handle(req) {
    const F = DemoFeed;
    const bad = () => coded('Ungültige Anfrage', 'BAD_REQUEST');
    this.requests.push(req);
    const postOf = () => {
      const p = this.find(req.author, req.post);
      if (!p) throw coded('Nachricht nicht gefunden', 'MESSAGE_NOT_FOUND');
      return p;
    };
    const original = (p) => (p.boost ? this.posts.find((x) => x.author === p.boost.author && x.id === p.boost.id) || p : p);
    switch (req.action) {
      case 'timeline': {
        const all = this.timeline();
        const tag = req.tag ? String(req.tag).toLowerCase() : null;
        const counts = new Map();
        for (const p of all) for (const t of DemoFeed.tags(p.text)) counts.set(t, (counts.get(t) || 0) + 1);
        const tags = [...counts].sort((a, b) => b[1] - a[1] || (a[0] < b[0] ? -1 : 1)).slice(0, 12).map(([t]) => t);
        // Stufe 64: Suche im Text (wie FeedDao.observeFiltered – irgendwo im Text, Groß-/Kleinschreibung egal).
        const query = this.api >= 64 && typeof req.query === 'string' && req.query.trim() ? req.query.trim().slice(0, 100).toLowerCase() : null;
        const shown = all.filter((p) => (!tag || DemoFeed.tags(p.text).includes(tag)) && (!query || String(p.text || '').toLowerCase().includes(query)));
        return { ...this.page(shown, req), tags, new: this.fresh, ...(this.api >= 64 ? { requests: this.openRequests().length, autoplay: this.prefs.autoplayVideos } : {}) };
      }
      case 'author': {
        if (!/^[0-9a-f]{64}$/.test(req.key || '')) throw bad();
        const mine = req.key === F.ME;
        const list = this.posts.filter((p) => p.author === req.key && !p.reply).sort((a, b) => b.at - a.at);
        const states = [...this.people.values()];
        return {
          person: this.person(req.key), ...this.page(list, req), followers: mine ? states.filter((s) => s.follower).length : null, following: mine ? states.filter((s) => s.following).length : null,
          ...(this.api >= 64 ? { requests: mine ? this.openRequests().length : null, autoplay: this.prefs.autoplayVideos } : {}),
          // Stufe 65: Liste „Geplant“ im eigenen Feed.
          ...(this.api >= 65 ? { scheduled: mine ? this.scheduledJson() : null, exactAlarms: mine ? this.exactAlarms : null } : {}),
        };
      }
      case 'post': {
        const p = this.find(req.author, req.post);
        if (!p) return { found: false, person: this.person(req.author) };
        const t = p.boost ? p.boost : p;
        const replies = this.posts.filter((x) => x.reply && x.reply.author === t.author && x.reply.id === t.id).sort((a, b) => a.at - b.at);
        return { found: true, post: this.json(p), replies: replies.map((x) => this.json(x)), ...(this.api >= 64 ? { autoplay: this.prefs.autoplayVideos } : {}) };
      }
      case 'people': {
        const by = (f) => [...this.people].filter(([, s]) => f(s)).map(([k]) => this.person(k)).sort((a, b) => a.name.localeCompare(b.name));
        const suggestions = [...this.contacts].map((k) => this.person(k)).sort((a, b) => (a.following ? 1 : 0) - (b.following ? 1 : 0) || a.name.localeCompare(b.name));
        return {
          following: by((s) => s.following), followers: by((s) => s.follower), suggestions, muted: by((s) => s.muted), policy: this.policy,
          ...(this.api >= 64 ? { requests: this.openRequests().map((k) => this.person(k)) } : {}),
        };
      }
      case 'send': {
        const text = String(req.text ?? '').trim().slice(0, 2000) || null;
        const ups = Array.isArray(req.uploads) ? req.uploads : [];
        if (ups.length > 4) throw bad();
        if (!text && !ups.length) throw coded('Kein Text', 'NO_TEXT');
        // Stufe 65: Umfrage – nur mit Text (ihrer Frage) und nicht an einem Kommentar.
        const poll = this.pollDraft(req);
        if (poll && req.reply) throw bad();
        if (poll && !text) throw coded('Kein Text', 'NO_TEXT');
        const files = this.takeUploads(ups);
        const video = files.length === 1 && /^video\//.test(files[0].mime || '');
        // Stufe 63: eine einzelne GIF-Datei unverändert (FeedRepository.postGif); Erwähnungen nur von Followern; Zuschnitt nur
        // an einem Video.
        const gif = this.api >= 63 && files.length === 1 && (files[0].mime === 'image/gif' || files[0].bytes.subarray(0, 4).toString('latin1') === 'GIF8');
        let trim = null;
        if (this.api >= 63 && (req.trimStartMs != null || req.trimEndMs != null)) {
          if (!video || !(Number(req.trimStartMs) >= 0) || !(Number(req.trimEndMs) > Number(req.trimStartMs)) || req.trimEndMs - req.trimStartMs > 180000) throw bad();
          trim = { startMs: req.trimStartMs, endMs: req.trimEndMs };
        }
        const id = this.publish({ text, files, video, gif, trim, mentions: this.mentionsOf(text, req.mentions), poll, reply: req.reply || null, quote: req.quote || null });
        this.changed();
        return { post: id };
      }
      // ---- Stufe 65
      case 'vote': {
        if (this.api < 65) throw bad();
        const p = original(postOf());
        const option = req.option ?? null;
        if (option !== null && (!Number.isInteger(option) || option < 0 || option >= 6)) throw bad();
        if (!p.poll || p.reply) throw coded('Bei dieser Nachricht nicht möglich', 'NOT_ALLOWED');
        if (option !== null && option >= p.poll.options.length) throw bad();
        // Stufe 66: options = die ganze Stimme (DesktopFeeds.voteMask) – mehrere nur bei Mehrfachauswahl; sonst option.
        let next = option === null ? [] : [option];
        if (this.api >= 66 && req.options != null) {
          const list = req.options;
          if (!Array.isArray(list) || list.some((i) => !Number.isInteger(i) || i < 0 || i >= p.poll.options.length) || new Set(list).size !== list.length || (!p.poll.multi && list.length > 1)) throw bad();
          next = [...list].sort((a, b) => a - b);
        }
        const before = DemoFeed.myVotes(p.poll);
        // Wie FeedRepository.vote: nach dem Ende bzw. ohne Änderung geschieht nichts.
        if (DemoFeed.pollEnded(p.poll) || before.join() === next.join()) return { changed: false };
        const mine = { myVote: next.length ? next[0] : -1, myVotes: next };
        if (p.author === F.ME) {
          // Am eigenen Beitrag zählt dieses Gerät selbst (feed_votes).
          const votes = (p.poll.votes || []).filter((v) => v.key !== F.ME);
          if (next.length) votes.unshift({ key: F.ME, options: next, at: Date.now() });
          p.poll = { ...p.poll, ...mine };
          this.recount(p, votes);
        } else {
          const counts = p.poll.options.map((_, i) => Math.max(0, (p.poll.counts?.[i] || 0) - (before.includes(i) ? 1 : 0) + (next.includes(i) ? 1 : 0)));
          const voters = Math.max(0, (p.poll.voters || 0) - (before.length ? 1 : 0) + (next.length ? 1 : 0));
          const poll = { ...p.poll, counts, voters, ...mine };
          // Am Beitrag und an seinen geteilten Abbildern (FeedDao.setVote).
          for (const x of this.posts) if (x === p || (x.boost && x.boost.author === p.author && x.boost.id === p.id)) x.poll = poll;
        }
        this.changed();
        return { changed: true };
      }
      // ---- Stufe 66
      case 'endPoll':
      case 'voters': {
        if (this.api < 66 || typeof req.post !== 'string') throw bad();
        const p = this.posts.find((x) => x.author === F.ME && x.id === req.post);
        if (!p) throw coded('Nachricht nicht gefunden', 'MESSAGE_NOT_FOUND');
        if (!p.poll || p.boost || p.reply) throw coded('Bei dieser Nachricht nicht möglich', 'NOT_ALLOWED');
        if (req.action === 'voters') {
          const votes = p.poll.votes || [];
          return {
            options: p.poll.options.map((text, i) => ({ text, voters: votes.filter((v) => v.options.includes(i)).map((v) => ({ key: v.key, name: this.nameOf(v.key), avatarId: null, at: v.at })) })),
            voters: votes.length,
            multi: p.poll.multi === true,
          };
        }
        // Wie FeedRepository.endPoll: nur einmal – der Stand jetzt ist der Endstand.
        if (DemoFeed.pollEnded(p.poll)) return { ended: false };
        const poll = { ...p.poll, closedAt: Date.now() };
        for (const x of this.posts) if (x === p || (x.boost && x.boost.author === p.author && x.boost.id === p.id && x.poll)) x.poll = poll;
        this.changed();
        return { ended: true };
      }
      case 'editScheduled': {
        if (this.api < 66 || typeof req.scheduled !== 'string') throw bad();
        if (req.media != null && req.media !== 'keep' && req.media !== 'none') throw bad();
        const at = Number(req.at);
        if (!(at > Date.now()) || at - Date.now() > 366 * 86400000) throw coded('Bitte einen Zeitpunkt in der Zukunft wählen (höchstens ein Jahr im Voraus).', 'FAILED');
        const text = String(req.text ?? '').trim().slice(0, 2000) || null;
        const ups = Array.isArray(req.uploads) ? req.uploads : [];
        if (req.reply || ups.length > 4) throw bad();
        const poll = this.pollDraft(req);
        const s = this.scheduled.find((x) => x.id === req.scheduled);
        // Gibt es ihn nicht mehr (inzwischen gepostet bzw. gelöscht), bleibt alles, wie es ist.
        if (!s) throw coded('Senden fehlgeschlagen', 'SEND_FAILED');
        const mentions = this.mentionsOf(text, req.mentions);
        if (!ups.length) {
          // An Ort und Stelle (FeedRepository.updateScheduled): Die Kopien bleiben – oder fallen weg.
          const keep = req.media !== 'none' && s.files.length > 0;
          if (!text && (poll || !keep)) throw coded('Kein Text', 'NO_TEXT');
          if (!keep) {
            if (s.thumb) this.images.delete(s.thumb);
            Object.assign(s, { files: [], video: false, gif: false, trim: null, thumb: null });
          }
          Object.assign(s, { at, text: text || '', mentions, poll, failed: false });
          this.changed();
          return { scheduled: s.id };
        }
        // Neue Dateien: ein neuer Plan ersetzt den alten samt seinen Kopien (FeedRepository.schedule mit replaces).
        if (!text && poll) throw coded('Kein Text', 'NO_TEXT');
        const files = this.takeUploads(ups);
        const video = files.length === 1 && /^video\//.test(files[0].mime || '');
        const gif = files.length === 1 && !video && (files[0].mime === 'image/gif' || files[0].bytes.subarray(0, 4).toString('latin1') === 'GIF8');
        let trim = null;
        if (req.trimStartMs != null || req.trimEndMs != null) {
          if (!video || !(Number(req.trimStartMs) >= 0) || !(Number(req.trimEndMs) > Number(req.trimStartMs)) || req.trimEndMs - req.trimStartMs > 180000) throw bad();
          trim = { startMs: req.trimStartMs, endMs: req.trimEndMs };
        }
        const id = `s${++this.seq}`;
        let thumb = null;
        if (!video && !gif) {
          thumb = `thumb-${id}.jpg`;
          this.images.set(thumb, files[0].bytes);
        }
        if (s.thumb) this.images.delete(s.thumb);
        this.scheduled = this.scheduled.filter((x) => x !== s);
        this.scheduled.push({ id, at, text: text || '', files, video, gif, trim, mentions, poll, thumb, failed: false });
        this.changed();
        return { scheduled: id };
      }
      case 'schedule': {
        if (this.api < 65) throw bad();
        const at = Number(req.at);
        if (!(at > Date.now()) || at - Date.now() > 366 * 86400000) throw coded('Bitte einen Zeitpunkt in der Zukunft wählen (höchstens ein Jahr im Voraus).', 'FAILED');
        const text = String(req.text ?? '').trim().slice(0, 2000) || null;
        const ups = Array.isArray(req.uploads) ? req.uploads : [];
        if (req.reply || ups.length > 4) throw bad();
        const poll = this.pollDraft(req);
        if (!text && (poll || !ups.length)) throw coded('Kein Text', 'NO_TEXT');
        const files = this.takeUploads(ups);
        const video = files.length === 1 && /^video\//.test(files[0].mime || '');
        const gif = files.length === 1 && !video && (files[0].mime === 'image/gif' || files[0].bytes.subarray(0, 4).toString('latin1') === 'GIF8');
        let trim = null;
        if (req.trimStartMs != null || req.trimEndMs != null) {
          if (!video || !(Number(req.trimStartMs) >= 0) || !(Number(req.trimEndMs) > Number(req.trimStartMs)) || req.trimEndMs - req.trimStartMs > 180000) throw bad();
          trim = { startMs: req.trimStartMs, endMs: req.trimEndMs };
        }
        const id = `s${++this.seq}`;
        // Vorschaubild des ersten Fotos (ScheduledFiles.thumbOf) – hier das Foto selbst.
        let thumb = null;
        if (files.length && !video && !gif) {
          thumb = `thumb-${id}.jpg`;
          this.images.set(thumb, files[0].bytes);
        }
        this.scheduled.push({ id, at, text: text || '', files, video, gif, trim, mentions: this.mentionsOf(text, req.mentions), poll, thumb, failed: false });
        this.changed();
        return { scheduled: id };
      }
      case 'scheduled':
        if (this.api < 65) throw bad();
        return { scheduled: this.scheduledJson(), exactAlarms: this.exactAlarms };
      case 'cancelScheduled': {
        if (this.api < 65 || typeof req.scheduled !== 'string') throw bad();
        const s = this.scheduled.find((x) => x.id === req.scheduled);
        if (s) {
          this.scheduled = this.scheduled.filter((x) => x !== s);
          if (s.thumb) this.images.delete(s.thumb);
          this.changed();
        }
        return {};
      }
      case 'postScheduled': {
        if (this.api < 65 || typeof req.scheduled !== 'string') throw bad();
        const s = this.scheduled.find((x) => x.id === req.scheduled);
        if (!s) throw coded('Senden fehlgeschlagen', 'SEND_FAILED');
        this.postScheduled(s);
        this.changed();
        return {};
      }
      case 'react': {
        const p = original(postOf());
        const emoji = typeof req.emoji === 'string' && req.emoji ? req.emoji : null;
        const counts = new Map(p.reactions.map((r) => [r.emoji, r.count]));
        if (p.myReaction) counts.set(p.myReaction, (counts.get(p.myReaction) || 0) - 1);
        if (emoji) counts.set(emoji, (counts.get(emoji) || 0) + 1);
        const reactions = [...counts].filter(([, n]) => n > 0).map(([e, count]) => ({ emoji: e, count })).sort((a, b) => b.count - a.count);
        const likes = reactions.reduce((n, r) => n + r.count, 0);
        // Wie FeedDao.setLiked/showReactions: am Beitrag und an seinen geteilten Abbildern.
        for (const x of this.posts) if (x === p || (x.boost && x.boost.author === p.author && x.boost.id === p.id)) Object.assign(x, { reactions, likes, myReaction: emoji });
        this.changed();
        return {};
      }
      case 'boost': {
        const p = postOf();
        const t = p.boost ? p.boost : { author: p.author, id: p.id, name: this.nameOf(p.author), at: p.at };
        if (t.author === F.ME || p.reply) throw coded('Bei dieser Nachricht nicht möglich', 'NOT_ALLOWED');
        const id = `n${++this.seq}`;
        // Stufe 64: mit eigenem Text (comment) – ältere Handys überlesen ihn.
        const comment = this.api >= 64 ? String(req.comment ?? '').trim().slice(0, 2000) || null : null;
        this.posts.push({ ...p, author: F.ME, id, at: Date.now(), boost: { author: t.author, id: t.id, name: t.name, at: t.at }, comment });
        this.changed();
        return { post: id };
      }
      case 'delete': {
        const author = req.author ?? F.ME;
        const i = this.posts.findIndex((p) => p.author === author && p.id === req.post);
        if (i < 0) throw coded('Nachricht nicht gefunden', 'MESSAGE_NOT_FOUND');
        const p = this.posts[i];
        if (!(p.author === F.ME || (p.reply && p.reply.author === F.ME))) throw coded('Bei dieser Nachricht nicht möglich', 'NOT_ALLOWED');
        this.posts.splice(i, 1);
        if (p.reply) {
          const parent = this.posts.find((x) => x.author === p.reply.author && x.id === p.reply.id);
          if (parent) parent.replies = Math.max(0, parent.replies - 1);
        } else {
          this.posts = this.posts.filter((x) => !(x.reply && x.reply.author === p.author && x.reply.id === p.id));
        }
        this.changed();
        return {};
      }
      case 'follow': {
        if (!/^[0-9a-f]{64}$/.test(req.key || '') || req.key === F.ME) throw bad();
        const s = this.people.get(req.key) || { following: 0, follower: false, muted: false };
        // Angefragt, bis das Gegenüber bestätigt – in der Demo bestätigt Mama nie, alle anderen sofort.
        s.following = req.follow === false ? 0 : req.key === F.MAMA ? 1 : 2;
        this.people.set(req.key, s);
        if (req.follow === false) this.posts = this.posts.filter((p) => p.author !== req.key || (p.reply && p.reply.author === F.ME));
        this.changed();
        return {};
      }
      case 'removeFollower': {
        const s = this.people.get(req.key);
        if (s) s.follower = false;
        this.changed();
        return {};
      }
      case 'mute': {
        if (!/^[0-9a-f]{64}$/.test(req.key || '') || req.key === F.ME) throw bad();
        const s = this.people.get(req.key) || { following: 0, follower: false, muted: false };
        s.muted = req.muted !== false;
        this.people.set(req.key, s);
        this.changed();
        return {};
      }
      case 'share': {
        const p = original(postOf());
        const url = `${F.SHARE_PREFIX}${p.author}/${p.id}`;
        const ids = (Array.isArray(req.targets) ? req.targets : []).filter((id) => this.chats.some((c) => c.id === id && !c.broadcast));
        for (const chat of ids) this.share(chat, url, { url, title: this.nameOf(p.author), description: p.text, hasImage: false });
        return { sent: ids.length, skipped: 0, reason: null, chats: ids.length, failed: [] };
      }
      case 'likers':
        return { likers: (this.likers.get(req.post) || []).map((l) => ({ key: l.key, name: this.nameOf(l.key), avatarId: null, emoji: l.emoji, at: l.at })) };
      case 'policy':
        // „approve“ (jede Anfrage bestätigen) kennt das Handy ab Stufe 63.
        if (!['everyone', 'contacts', ...(this.api >= 63 ? ['approve'] : [])].includes(req.policy)) throw bad();
        this.policy = req.policy;
        return {};
      case 'seen':
        this.fresh = 0;
        this.changed();
        return {};
      case 'edit': {
        if (this.api < 63) throw bad();
        const p = this.posts.find((x) => x.author === F.ME && x.id === req.post);
        if (!p) throw coded('Nachricht nicht gefunden', 'MESSAGE_NOT_FOUND');
        if (p.boost) throw coded('Bei dieser Nachricht nicht möglich', 'NOT_ALLOWED');
        const text = String(req.text ?? '').trim().slice(0, 2000) || null;
        if (!text && !p.images.length && !p.video && !p.gif) throw coded('Kein Text', 'NO_TEXT');
        const mentions = this.mentionsOf(text, req.mentions);
        if (text !== p.text || JSON.stringify(mentions) !== JSON.stringify(p.mentions || [])) {
          // Wie FeedDao.setText: neuer Text mit seinen Erwähnungen, „bearbeitet“.
          Object.assign(p, { text, editedAt: Date.now(), mentions });
          this.changed();
        }
        return {};
      }
      case 'mentionable': {
        if (this.api < 63) throw bad();
        return { people: [...this.people].filter(([, st]) => st.follower).map(([k]) => this.person(k)).sort((a, b) => a.name.localeCompare(b.name)) };
      }
      // ---- Stufe 64
      case 'answerRequest': {
        if (this.api < 64 || !/^[0-9a-f]{64}$/.test(req.key || '') || typeof req.accept !== 'boolean') throw bad();
        const st = this.people.get(req.key);
        // Wie FeedRepository.answerRequest: ohne offene Anfrage geschieht nichts.
        if (st?.requestAt > 0) {
          st.follower = req.accept;
          st.requestAt = 0;
          this.changed();
        }
        return {};
      }
      case 'followLink':
        if (this.api < 64) throw bad();
        return { link: `meshup://add?k=${Buffer.from(F.ME, 'hex').toString('base64url')}&n=${encodeURIComponent(this.profile.name)}&f=1` };
      case 'prefs':
      case 'setPrefs': {
        if (this.api < 64) throw bad();
        if (req.action === 'setPrefs') {
          const next = { ...this.prefs };
          if (req.keepDays != null) {
            if (![30, 90, 365, 0].includes(req.keepDays)) throw bad();
            next.keepDays = req.keepDays;
          }
          // Stufe 65: hqPhotos – ältere Handys überlesen es.
          for (const f of ['autoplayVideos', 'notifyFollowers', 'notifyComments', 'notifyReactions', 'notifyMentions', ...(this.api >= 65 ? ['hqPhotos'] : [])]) {
            if (req[f] == null) continue;
            if (typeof req[f] !== 'boolean') throw bad();
            next[f] = req[f];
          }
          this.prefs = next;
          this.changed();
        }
        const { hqPhotos, ...older } = this.prefs;
        return { prefs: this.api >= 65 ? { ...older, hqPhotos } : older, keepChoices: [30, 90, 365, 0], policy: this.policy };
      }
      case 'draft':
        if (this.api < 64) throw bad();
        return { text: this.draft };
      case 'saveDraft':
        if (this.api < 64) throw bad();
        this.draft = String(req.text ?? '').trim() ? String(req.text).slice(0, 2000) : '';
        return {};
      case 'block': {
        if (this.api < 64 || !/^[0-9a-f]{64}$/.test(req.key || '')) throw bad();
        if (req.key === F.ME) throw coded('Bei dieser Nachricht nicht möglich', 'NOT_ALLOWED');
        // Wie FeedRepository.onBlocked: Er folgt mir nicht mehr, ich ihm nicht mehr, seine Beiträge und Kommentare verschwinden.
        this.blocked.add(req.key);
        this.people.delete(req.key);
        this.contacts.delete(req.key);
        const gone = this.posts.filter((x) => x.author === req.key);
        this.posts = this.posts.filter((x) => x.author !== req.key);
        for (const x of gone) {
          if (!x.reply) continue;
          const parent = this.posts.find((y) => y.author === x.reply.author && y.id === x.reply.id);
          if (parent) parent.replies = Math.max(0, parent.replies - 1);
        }
        this.changed();
        return {};
      }
      default:
        throw bad();
    }
  }
}

module.exports = { connectPhone, phoneAtRelay, parsePairing, demoHandler, demoStoryAuthors, storyLayersOf, DemoCalls, DemoSos, DemoFiles, DemoCommunities, DemoMeshCommunities, DemoFeed, demoFiles, makeDemoVideos, chunkSizeFor, demoPng, demoStickerPng, demoLottie };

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
  // koppeln, auch mit gespeichertem Schlüssel), --name <Name>, --api <n> (Stufe im Hello, ohne: 7; ab 16 kommt die
  // Anrufliste auch als Ereignis, wenn der Computer sie kennt; 19: Videos zuschneiden; 20: aus dem Status in den Chat),
  // --stories (fremde Status von Lucas und – über WhatsApp – Oma Gerda).
  (async () => {
    const pairing = parsePairing(process.argv[2] || '');
    const { identity, known } = simIdentity();
    const old = process.argv.includes('--old');
    const api = Number(arg('api')) || 7;
    // Wie DesktopBridge: die Anrufliste als Ereignis nur, wenn beide Stufe 16 können.
    const callLogEvents = () => api >= 16 && Number(phone?.info?.api) >= 16;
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
    const handler = demoHandler(calls, sos, files, (m) => (m.e !== 'calls' || callLogEvents()) && phone?.send(m));
    if (process.argv.includes('--stories')) handler.storyAuthors.push(...demoStoryAuthors());
    if (process.argv.includes('--mentions')) handler.addMentionDemo();
    if (process.argv.includes('--communities')) handler.addCommunityDemo();
    if (process.argv.includes('--feed')) handler.addFeedDemo();
    if (process.argv.includes('--strangers')) handler.addStrangerDemo();
    if (process.argv.includes('--stickers')) handler.addStickerDemo();
    if (process.argv.includes('--emoji')) handler.addCustomEmojiDemo();
    if (process.argv.includes('--lists')) handler.addListDemo();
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
      features: old ? {} : { calls: 1, api, appVersion: '0.1.sim' },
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
    if (callLogEvents()) phone.send({ t: 'event', e: 'calls', calls: (await handler({ t: 'calls' })).calls });
    // Eigene Listen (Stufe 45) schickt das Handy beim Verbinden selbst.
    if (api >= 45) phone.send({ t: 'event', e: 'chatLists', lists: (await handler({ t: 'chatLists' })).lists });
    if (api >= 69) await handler({ t: 'assistantSet', enabled: true, transcribe: true, speak: true });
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
