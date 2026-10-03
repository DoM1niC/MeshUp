'use strict';

/**
 * Simuliert die Handy-Seite (wie DesktopLink.kt/DesktopBridge.kt): verbindet sich mit dem
 * Computer, koppelt per QR-Inhalt und beantwortet Anfragen mit Beispieldaten. Für Tests und um
 * die Oberfläche ohne echtes Handy auszuprobieren:
 *
 *   node tools/phone-sim.js 'meshup://link?k=…&s=…&a=…&n=…&v=1' [--incoming] [--video] [--group]
 *
 * Anrufe gehen auch (vereinfacht): Gewählte klingeln kurz und nehmen an, mit --incoming ruft
 * nach drei Sekunden „Lucas“ an (--video: als Videoanruf, --group: die Gruppe „Schweden 2026“).
 * Ton und Bild kommen als Echo zurück – im Gruppen-Videoanruf das eigene Bild von jedem, der drin ist.
 * Mit --sos meldet „Lucas“ nach zwei Sekunden einen Notruf (Ereignis „sos“), der nach einer Minute endet.
 */
const net = require('node:net');
const { KeyPair, HandshakeState, EMPTY } = require('../src/main/noise');
const { Reader, frame, MAGIC, PROLOGUE } = require('../src/main/link');

const CHUNK = 60000;

function parsePairing(uri) {
  const u = new URL(uri);
  if (u.protocol !== 'meshup:' || u.hostname !== 'link') throw new Error('Kein Kopplungs-Link');
  const p = u.searchParams;
  return {
    key: Buffer.from(p.get('k'), 'base64url'),
    secret: Buffer.from(p.get('s'), 'base64url'),
    addresses: (p.get('a') || '').split(',').filter(Boolean),
    name: p.get('n') || 'Computer',
  };
}

/**
 * Verbindet sich als Handy. secret = null für eine bereits gekoppelte Verbindung; features geht
 * zusätzlich ins Hello (z. B. {calls: 1} für Anrufe über den Computer).
 */
async function connectPhone({ address, desktopKey, identity, secret, name = 'Testhandy', handler = () => ({}), features = {} }) {
  const [host, port] = [address.slice(0, address.lastIndexOf(':')), Number(address.slice(address.lastIndexOf(':') + 1))];
  const socket = net.connect({ host, port });
  await new Promise((resolve, reject) => {
    socket.once('connect', resolve);
    socket.once('error', reject);
  });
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
        if (m.t === 'ping') write({ t: 'pong' });
        else if (m.t !== 'pong' && typeof m.id === 'number') {
          try {
            write({ ...(await handler(m)), id: m.id, ok: true });
          } catch (e) {
            write({ id: m.id, ok: false, error: e.message });
          }
        }
      }
    } catch (e) {
      return e;
    }
  })();
  return { info, send: write, onMessage: (l) => listeners.add(l), close: () => socket.destroy(), closed, socket };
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

/** Beispieldaten, damit die Oberfläche etwas zeigt; calls = DemoCalls für Anrufe, sos = DemoSos für Notrufe. */
function demoHandler(calls = null, sos = null) {
  const now = Date.now();
  const min = 60000;
  const chats = [
    { id: 'g1', title: 'Schweden 2026', group: true, avatarId: null, lastText: 'Tom: 😅', lastKind: 0, lastOutgoing: false, lastStatus: 3, lastTime: now - 3 * min, unread: 2, muted: false, pinned: true, favorite: false, online: false, status: null, typing: false },
    { id: 'aa11', title: 'Lucas Brandt', group: false, peerKey: 'a1'.repeat(32), avatarId: null, lastText: 'Bis morgen!', lastKind: 0, lastOutgoing: true, lastStatus: 3, lastTime: now - 42 * min, unread: 0, muted: false, pinned: false, favorite: true, online: true, status: 'online', typing: false },
    { id: 'bb22', title: 'Mama', group: false, peerKey: 'b2'.repeat(32), avatarId: null, lastText: '📷 Foto', lastKind: 1, lastOutgoing: false, lastStatus: 3, lastTime: now - 26 * 60 * min, unread: 0, muted: false, pinned: false, favorite: false, online: false, status: 'zuletzt online gestern um 21:14', typing: false },
    { id: 'cc33', title: 'Steven Burghardt', group: false, peerKey: 'c3'.repeat(32), avatarId: null, lastText: 'Lul. Nehm mit das ganze Ding', lastKind: 0, lastOutgoing: false, lastStatus: 3, lastTime: now - 3 * 24 * 60 * min, unread: 0, muted: true, pinned: false, favorite: false, online: false, status: '', typing: false },
  ];
  const msg = (id, o) => ({ id, outgoing: false, sender: '', senderKey: '', kind: 0, text: '', time: now, status: 3, deleted: false, forwarded: false, system: false, image: null, voice: null, file: null, link: null, location: null, reply: null, reactions: [], ...o });
  const messages = {
    g1: [
      msg('s1', { system: true, kind: 2, text: 'Lucas hat die Gruppe „Schweden 2026“ erstellt', time: now - 2 * 24 * 60 * min }),
      msg('m1', { sender: 'Steven Burghardt', senderKey: 'cc33', text: 'Geil', time: now - 2 * 24 * 60 * min + min }),
      msg('m2', { sender: 'Tom Kälkert', senderKey: 'dd44', text: 'Wer bringt das Zelt mit? Packliste: https://3dns.eu/packliste', time: now - 30 * min }),
      msg('m3', { outgoing: true, sender: 'Du', text: 'Ich! Und den Gaskocher 🔥', time: now - 28 * min, reactions: [{ emoji: '👍', count: 2, mine: false }] }),
      msg('m4', { sender: 'Steven Burghardt', senderKey: 'cc33', text: 'Lul. Nehm mit das ganze Ding', time: now - 6 * min, reply: { sender: 'Du', text: 'Ich! Und den Gaskocher 🔥' } }),
      msg('m5', { sender: 'Tom Kälkert', senderKey: 'dd44', text: '😅', time: now - 3 * min }),
    ],
    aa11: [
      msg('a1', { sender: 'Lucas Brandt', senderKey: 'aa11', text: 'Hast du die neue Version schon?', time: now - 50 * min }),
      msg('a2', { outgoing: true, sender: 'Du', text: 'Ja, läuft super. Am Computer jetzt auch 😎', time: now - 45 * min }),
      msg('a3', { outgoing: true, sender: 'Du', text: 'Bis morgen!', time: now - 42 * min }),
      msg('a4', { sender: 'Lucas Brandt', senderKey: 'aa11', kind: 3, voice: { ms: 4200, waveform: null, played: true, radio: true }, time: now - 41 * min }),
    ],
  };
  return (req) => {
    switch (req.t) {
      case 'profile':
        return { name: 'Anna', about: 'Hallo!', key: 'ab'.repeat(32), shortId: 'abcd1234', avatarId: null };
      case 'chats':
        return { chats };
      case 'open':
      case 'more':
        return { chat: req.chat, messages: req.t === 'open' ? messages[req.chat] || [] : [] };
      case 'send': {
        const list = (messages[req.chat] ||= []);
        list.push(msg(`x${Date.now()}`, { outgoing: true, sender: 'Du', text: req.text, time: Date.now(), status: 1 }));
        return { messageId: 'x' };
      }
      case 'chatInfo':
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
      case 'react':
      case 'read':
      case 'close':
        return {};
      default:
        if (calls && req.t.startsWith('call')) return calls.handle(req);
        if (sos && req.t.startsWith('sos')) return sos.handle(req);
        throw new Error('Nur auf dem Handy verfügbar');
    }
  };
}

module.exports = { connectPhone, parsePairing, demoHandler, DemoCalls, DemoSos };

if (require.main === module) {
  (async () => {
    const pairing = parsePairing(process.argv[2] || '');
    const identity = KeyPair.generate();
    const { chats } = await demoHandler()({ t: 'chats' });
    const calls = new DemoCalls(chats);
    const sos = new DemoSos();
    const phone = await connectPhone({
      address: pairing.addresses.find((a) => a.startsWith('127.')) || pairing.addresses[0],
      desktopKey: pairing.key,
      identity,
      secret: pairing.secret,
      name: 'Simuliertes Handy',
      handler: demoHandler(calls, sos),
      features: { calls: 1 },
    });
    calls.attach(phone);
    sos.attach(phone);
    console.log('Verbunden mit', phone.info);
    phone.send({ t: 'event', e: 'chats', chats });
    phone.send({ t: 'event', e: 'call', call: null });
    if (process.argv.includes('--incoming')) setTimeout(() => calls.ring(process.argv.includes('--group') ? 'g1' : 'aa11', process.argv.includes('--video')), 3000);
    if (process.argv.includes('--sos')) {
      setTimeout(() => sos.raise(), 2000);
      setTimeout(() => sos.end(), 62000);
    }
    console.log('Fehler/Ende:', (await phone.closed)?.message);
  })().catch((e) => {
    console.error(e.message);
    process.exit(1);
  });
}
