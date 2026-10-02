'use strict';

/**
 * Simuliert die Handy-Seite (wie DesktopLink.kt/DesktopBridge.kt): verbindet sich mit dem
 * Computer, koppelt per QR-Inhalt und beantwortet Anfragen mit Beispieldaten. Für Tests und um
 * die Oberfläche ohne echtes Handy auszuprobieren:
 *
 *   node tools/phone-sim.js 'meshup://link?k=…&s=…&a=…&n=…&v=1'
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

/** Beispieldaten, damit die Oberfläche etwas zeigt. */
function demoHandler() {
  const now = Date.now();
  const min = 60000;
  const chats = [
    { id: 'g1', title: 'Schweden 2026', group: true, avatarId: null, lastText: 'Tom: 😅', lastKind: 0, lastOutgoing: false, lastStatus: 3, lastTime: now - 3 * min, unread: 2, muted: false, pinned: true, favorite: false, online: false, status: null, typing: false },
    { id: 'aa11', title: 'Lucas Brandt', group: false, avatarId: null, lastText: 'Bis morgen!', lastKind: 0, lastOutgoing: true, lastStatus: 3, lastTime: now - 42 * min, unread: 0, muted: false, pinned: false, favorite: true, online: true, status: 'online', typing: false },
    { id: 'bb22', title: 'Mama', group: false, avatarId: null, lastText: '📷 Foto', lastKind: 1, lastOutgoing: false, lastStatus: 3, lastTime: now - 26 * 60 * min, unread: 0, muted: false, pinned: false, favorite: false, online: false, status: 'zuletzt online gestern um 21:14', typing: false },
    { id: 'cc33', title: 'Steven Burghardt', group: false, avatarId: null, lastText: 'Lul. Nehm mit das ganze Ding', lastKind: 0, lastOutgoing: false, lastStatus: 3, lastTime: now - 3 * 24 * 60 * min, unread: 0, muted: true, pinned: false, favorite: false, online: false, status: '', typing: false },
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
      case 'react':
      case 'read':
      case 'close':
        return {};
      default:
        throw new Error('Nur auf dem Handy verfügbar');
    }
  };
}

module.exports = { connectPhone, parsePairing, demoHandler };

if (require.main === module) {
  (async () => {
    const pairing = parsePairing(process.argv[2] || '');
    const identity = KeyPair.generate();
    const phone = await connectPhone({
      address: pairing.addresses.find((a) => a.startsWith('127.')) || pairing.addresses[0],
      desktopKey: pairing.key,
      identity,
      secret: pairing.secret,
      name: 'Simuliertes Handy',
      handler: demoHandler(),
    });
    console.log('Verbunden mit', phone.info);
    phone.send({ t: 'event', e: 'chats', chats: (await demoHandler()({ t: 'chats' })).chats });
    console.log('Fehler/Ende:', (await phone.closed)?.message);
  })().catch((e) => {
    console.error(e.message);
    process.exit(1);
  });
}
