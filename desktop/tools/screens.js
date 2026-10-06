'use strict';

/**
 * Bildschirmfotos von MeshUp Desktop für die Landingpage (site/assets/screens). Startet MeshUp unsichtbar mit eigenem
 * Datenordner, koppelt ein simuliertes Handy (phone-sim.js) mit erfundenen Demodaten – dieselben Personen, Chats und
 * selbst gemalten Bilder wie in der App (app/src/debug/…/demo/DemoData.kt), auf Deutsch oder Englisch – und zieht
 * Bildschirmfotos in fester Fenstergröße über das DevTools-Protokoll (Page.captureScreenshot, wie die *-e2e.js).
 *
 *   node tools/screens.js --out <Ordner> [--dir <absoluter Datenordner>] [--langs "de en"] [--themes "dark light"]
 *                         [--width 1440] [--height 900] [--scale 2] [--port 47596] [--debug-port 9406]
 *                         [--scenes "chat group settings profile calls"]
 *
 * Ergebnis: desktop-chat-<theme>-<sprache>.png und desktop-group-<theme>-<sprache>.png (unverkleinert, 2880×1800);
 * tools/screens-pack.py macht daraus WebP und screens.json. Uhrzeiten beziehen sich auf heute 09:41 wie die Uhr auf den
 * Handy-Bildern. Kartenausschnitte kommen von den OSM-Kachelservern (mit eigenem User-Agent, wenige Kacheln).
 *
 * Für die Szene „devices“ der App (tools/screens-android.sh) dient derselbe Aufruf mit --serve-link: MeshUp läuft dann
 * unsichtbar, gibt den Kopplungslink aus („PAIRING meshup://link?…“) und wartet, bis es beendet wird.
 *
 *   node tools/screens.js --serve-link --dir <absoluter Datenordner> [--port 47597] [--extra 10.0.2.2:47597]
 *
 * Fasst nie ~/.config/MeshUp oder die Zwischenablage an: eigener Datenordner (MESHUP_DATA_DIR), unsichtbar
 * (MESHUP_HIDDEN, MESHUP_NO_TRAY), ohne Updates.
 */
const crypto = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const { spawn } = require('node:child_process');
const { KeyPair } = require('../src/main/noise');
const { connectPhone, parsePairing } = require('./phone-sim');
const { PAINT_SOURCE } = require('./screens-paint');
const VW = require('../src/renderer/voicewave');

const ROOT = path.join(__dirname, '..');
const arg = (name, fallback) => {
  const i = process.argv.indexOf(`--${name}`);
  return i >= 0 ? process.argv[i + 1] : fallback;
};
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

async function waitFor(what, fn, timeout = 15000, interval = 100) {
  const until = Date.now() + timeout;
  let last;
  for (;;) {
    try {
      last = await fn();
      if (last) return last;
    } catch (e) {
      last = e;
    }
    if (Date.now() > until) throw new Error(`Zeitüberschreitung: ${what}${last instanceof Error ? ` (${last.message})` : ''}`);
    await sleep(interval);
  }
}

/** Seite der Oberfläche über das DevTools-Protokoll (wie in poll-e2e.js). */
class Page {
  static async open(port) {
    const target = await waitFor(
      'Seite der Oberfläche',
      async () => (await (await fetch(`http://127.0.0.1:${port}/json/list`)).json()).find((t) => t.type === 'page' && /index\.html$/.test(t.url)),
      30000,
      250,
    );
    const ws = new WebSocket(target.webSocketDebuggerUrl);
    await new Promise((resolve, reject) => {
      ws.onopen = resolve;
      ws.onerror = reject;
    });
    return new Page(ws);
  }

  constructor(ws) {
    this.ws = ws;
    this.next = 1;
    this.pending = new Map();
    ws.onmessage = (e) => {
      const m = JSON.parse(e.data);
      const p = this.pending.get(m.id);
      if (!p) return;
      this.pending.delete(m.id);
      if (m.error) p.reject(new Error(m.error.message));
      else p.resolve(m.result);
    };
  }

  send(method, params = {}) {
    const id = this.next++;
    this.ws.send(JSON.stringify({ id, method, params }));
    return new Promise((resolve, reject) => this.pending.set(id, { resolve, reject }));
  }

  async eval(expression) {
    const r = await this.send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true });
    if (r.exceptionDetails) throw new Error(r.exceptionDetails.exception?.description || r.exceptionDetails.text);
    return r.result.value;
  }

  close() {
    this.ws.close();
  }
}

function startElectron({ dir, port, debugPort, lang, extra }) {
  fs.mkdirSync(dir, { recursive: true });
  const log = fs.createWriteStream(path.join(dir, 'electron.log'));
  const env = {
    ...process.env,
    MESHUP_HIDDEN: '1',
    MESHUP_NO_TRAY: '1',
    MESHUP_NO_UPDATE: '1',
    MESHUP_PRINT_PAIRING: '1',
    MESHUP_DATA_DIR: path.join(dir, 'data'),
    MESHUP_PORT: String(port),
  };
  if (extra) env.MESHUP_EXTRA_ADDR = extra;
  delete env.ELECTRON_RUN_AS_NODE;
  const args = [ROOT, `--lang=${lang}`];
  if (debugPort) args.push(`--remote-debugging-port=${debugPort}`);
  const child = spawn(require('electron'), args, { env, stdio: ['ignore', 'pipe', 'pipe'] });
  child.stderr.pipe(log);
  const exited = new Promise((resolve) => child.once('exit', resolve));
  const pairing = new Promise((resolve, reject) => {
    let text = '';
    child.stdout.on('data', (d) => {
      log.write(d);
      text += d;
      const m = /PAIRING (\S+)/.exec(text);
      if (m) resolve(m[1]);
    });
    child.once('exit', (code) => reject(new Error(`Electron beendet (${code})`)));
  });
  const stop = async () => {
    child.kill('SIGTERM');
    if (!(await Promise.race([exited.then(() => true), sleep(5000).then(() => false)]))) child.kill('SIGKILL');
    log.end();
  };
  return { child, pairing, exited, stop };
}

// ------------------------------------------------------------------ Demodaten

/** Schlüssel je Person: sieht zufällig aus, ist aber bei jeder Runde gleich. */
const keyOf = (slot) => crypto.createHash('sha256').update(`meshup-demo/contact/${slot}`).digest('hex');

/** Heute 09:41 (Ortszeit) – wie die Uhr auf den Handy-Bildern. */
function reference() {
  const d = new Date();
  d.setHours(9, 41, 0, 0);
  return d.getTime();
}

/** Glaubwürdige Wellenform einer Sprachnachricht (wie DemoData.voice in der App). */
function waveform(seconds, seed) {
  let a = seed >>> 0;
  const r = () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = Math.imul(a ^ (a >>> 15), a | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
  const frames = new Float32Array((seconds * 1000) / 50);
  let i = 0;
  while (i < frames.length) {
    const sentence = 0.35 + r() * 0.65;
    for (let w = 3 + Math.floor(r() * 6); w > 0; w--) {
      const word = 6 + Math.floor(r() * 14);
      const loud = sentence * (0.4 + r() * 0.6);
      for (let k = 0; k < word && i + k < frames.length; k++) frames[i + k] = loud * (0.25 + 0.75 * Math.abs(Math.sin(k * (0.9 + r() * 0.5)))) * (0.8 + r() * 0.2);
      i += word;
      const gap = 1 + Math.floor(r() * 4);
      for (let k = 0; k < gap && i + k < frames.length; k++) frames[i + k] = 0.01 + r() * 0.02;
      i += gap;
    }
    const breath = 8 + Math.floor(r() * 14);
    for (let k = 0; k < breath && i + k < frames.length; k++) frames[i + k] = 0.003 + r() * 0.004;
    i += breath;
  }
  return VW.toBase64(VW.fromFrames(frames));
}

/**
 * Chats, Nachrichten und Bilder für [lang] – Inhalt wie DemoData.kt in der App. Liefert den Handler für das simulierte
 * Handy (Anfragen wie DesktopApi.kt) und die Malaufträge für Profilbilder und Fotos.
 */
function demo(lang) {
  const de = lang === 'de';
  const tr = (g, e) => (de ? g : e);
  const R = reference();
  const min = 60000;
  const day = 24 * 60 * min;
  /** Uhrzeit hh:mm vor d Tagen (Bezug heute 09:41). */
  const at = (d, hh, mm) => R - d * day + ((hh - 9) * 60 + (mm - 41)) * min;
  const me = 'ab'.repeat(32);
  const myName = tr('Anna Berger', 'Sarah Collins');

  const P = {
    lena: { de: 'Lena Hoffmann', en: 'Emma Clarke', motif: 'sun', from: 0xffff8a65, to: 0xff8e24aa, about: tr('Immer unterwegs 🌍', 'Always on the move 🌍') },
    jonas: { de: 'Jonas Weber', en: 'Noah Turner', motif: 'peak', from: 0xff4fc3f7, to: 0xff1565c0, about: tr('Radfahren, Kaffee, Code ☕', 'Cycling, coffee, code ☕') },
    sophie: { de: 'Sophie Krüger', en: 'Olivia Bennett', motif: 'waves', from: 0xff26c6da, to: 0xff00695c, about: tr('Lieber Meer als mehr 🌊', 'Salt in the air 🌊') },
    mehmet: { de: 'Mehmet Yılmaz', en: 'Liam Patel', about: tr('Bei der Arbeit', 'At work') },
    clara: { de: 'Clara Neumann', en: 'Grace Miller', motif: 'flower', from: 0xfff48fb1, to: 0xffad1457, about: '📚✨' },
    lukas: { de: 'Lukas Schmidt', en: 'Ethan Brooks', about: tr('Verfügbar', 'Available') },
    paul: { de: 'Paul Fischer', en: 'Lucas Reed', motif: 'planet', from: 0xff7986cb, to: 0xff283593, about: tr('🎸 Proberaum Do 19 Uhr', '🎸 Rehearsal Thu 7 pm') },
    mia: { de: 'Mia Wagner', en: 'Chloe Adams', about: tr('Hallo! Ich benutze MeshUp.', "Hey there! I'm using MeshUp.") },
    ben: { de: 'Ben Richter', en: 'Jack Wilson', motif: 'leaf', from: 0xff9ccc65, to: 0xff2e7d32, about: '🏃' },
    mama: { de: 'Mama', en: 'Mom', motif: 'bokeh', from: 0xffffb74d, to: 0xffe65100, about: '❤️' },
    papa: { de: 'Papa', en: 'Dad', about: '' },
    tom: { de: 'Tom Becker', en: 'Ryan Cooper', about: '' },
    nina: { de: 'Nina Schulz', en: 'Hannah Price', motif: 'moon', from: 0xff9575cd, to: 0xff311b92, about: '🌙' },
  };
  const name = (slot) => P[slot][lang];
  const key = (slot) => keyOf(slot);
  const paint = [];
  const avatarId = (id, motif, from, to, seed) => {
    paint.push({ id: `av-${id}`, kind: 'avatar', args: [motif, from, to, 192, seed] });
    return `av-${id}`;
  };
  Object.entries(P).forEach(([slot, p], i) => {
    p.avatarId = p.motif ? avatarId(slot, p.motif, p.from, p.to, i + 1) : null;
  });
  const myAvatar = avatarId('me', 'bokeh', 0xff4db6ac, 0xff1e3a8a, 7);
  const people = new Map([[me, { key: me, name: myName, avatarId: myAvatar, mine: true }]]);
  Object.keys(P).forEach((slot) => people.set(key(slot), { key: key(slot), name: name(slot), avatarId: P[slot].avatarId, mine: false }));

  const messages = {};
  const polls = {};
  const msg = (chat, id, o) => {
    const m = {
      id,
      outgoing: false,
      sender: '',
      senderKey: '',
      kind: 0,
      text: '',
      time: R,
      status: 3,
      deleted: false,
      edited: false,
      forwarded: false,
      broadcast: false,
      system: false,
      image: null,
      voice: null,
      file: null,
      link: null,
      location: null,
      reply: null,
      reactions: [],
      canStar: true,
      canEdit: false,
      canRevoke: false,
      forwardable: true,
      ...o,
    };
    if (m.outgoing) Object.assign(m, { sender: tr('Du', 'You'), senderKey: me, canRevoke: true });
    (messages[chat] ||= []).push(m);
    return m;
  };
  const from = (slot, o) => ({ sender: name(slot), senderKey: key(slot), ...o });
  const photo = (id, scene, w, h, seed) => {
    paint.push({ id, kind: 'scene', args: [scene, w, h, seed] });
    return { w, h };
  };

  // Lena: Text, Foto, Sprachnachricht, Zitat, Reaktionen, Häkchen, Datumstrenner.
  const lena = key('lena');
  msg(lena, 'l1', from('lena', { text: tr('Hast du am Wochenende schon was vor?', 'Any plans for the weekend?'), time: at(3, 18, 2) }));
  msg(lena, 'l2', { outgoing: true, text: tr('Noch nicht – warum? 😊', 'Not yet – why? 😊'), time: at(3, 18, 10) });
  msg(lena, 'l3', from('lena', { text: tr('Wir fahren an den See. Komm doch mit!', "We're heading to the lake. Come along!"), time: at(3, 18, 11) }));
  msg(lena, 'l4', { outgoing: true, text: tr('Ich schau mal, ob ich freibekomme 🤞', 'Let me check if I can get the day off 🤞'), time: at(3, 18, 25) });
  const caption = tr('Unser Ausblick heute Abend 😍', 'Our view tonight 😍');
  msg(lena, 'l5', from('lena', { kind: 1, text: caption, image: photo('l5', 'lake', 1600, 900, 11), time: at(1, 19, 12), reactions: [{ emoji: '❤️', count: 1, mine: true }] }));
  msg(lena, 'l6', { outgoing: true, text: tr('Wow, wie schön! Wo ist das?', 'Wow, gorgeous! Where is that?'), time: at(1, 19, 15) });
  msg(lena, 'l7', from('lena', { kind: 3, voice: { ms: 23000, waveform: waveform(23, 5), played: false, radio: false, ready: true }, time: at(0, 9, 12) }));
  msg(lena, 'l8', {
    outgoing: true,
    text: tr('Da will ich auch hin! Nimmst du mich nächstes Mal mit? 😄', 'I need to go there! Take me along next time? 😄'),
    time: at(0, 9, 30),
    reply: { id: 'l5', kind: 1, text: caption, sender: name('lena') },
    reactions: [{ emoji: '😂', count: 1, mine: false }],
  });
  msg(lena, 'l9', from('lena', { text: tr("Na klar! Samstag geht's los 🚗", "Of course! We're leaving on Saturday 🚗"), time: at(0, 9, 36) }));
  msg(lena, 'l10', { outgoing: true, text: tr('Bis gleich! 😊', 'See you soon! 😊'), time: at(0, 9, 38) });

  // Wanderfreunde: Treffpunkt, Visitenkarte, Umfrage, Reaktionen.
  const hiking = 'hiking';
  const hikingTitle = tr('Wanderfreunde 🏔️', 'Hiking Crew 🏔️');
  const hikingMembers = ['lena', 'jonas', 'sophie', 'mehmet', 'clara'];
  msg(hiking, 'h0', { system: true, kind: 2, text: tr(`Du hast die Gruppe „${hikingTitle}“ erstellt`, `You created the group “${hikingTitle}”`), time: at(4, 20, 15) });
  msg(hiking, 'h1', { outgoing: true, text: tr('Hallo zusammen! Hier planen wir unsere Touren 🥾', "Hi all! Let's plan our hikes here 🥾"), time: at(4, 20, 16) });
  msg(hiking, 'h2', from('lena', { text: tr('Super Idee! 🙌', 'Great idea! 🙌'), time: at(4, 20, 20) }));
  const [lat, lon] = de ? [47.6587, 11.3667] : [54.4325, -2.9631];
  msg(hiking, 'h3', from('sophie', { text: tr('Treffpunkt für Samstag 📍', 'Meeting point for Saturday 📍'), time: at(1, 18, 30) }));
  msg(hiking, 'h4', from('sophie', { kind: 6, location: { lat, lon, accuracy: 12, live: false, until: 0, updated: 0 }, time: at(1, 18, 31) }));
  const cardName = tr('Bergschule Gipfelglück', 'Summit Guides');
  msg(hiking, 'h5', from('mehmet', { text: tr('Falls wir mal einen Führer brauchen:', 'In case we ever need a guide:'), time: at(1, 18, 40) }));
  msg(hiking, 'h6', from('mehmet', {
    kind: 9,
    text: cardName,
    time: at(1, 18, 41),
    card: {
      type: 'contact',
      file: false,
      contacts: [{ name: cardName, org: tr('Bergführer & Kurse', 'Mountain guides & courses'), title: null, phones: [{ value: tr('+49 30 23125 555', '+44 20 7946 0958'), label: tr('Arbeit', 'Work') }], emails: [{ value: tr('info@gipfelglueck.example', 'hello@summitguides.example'), label: tr('E-Mail', 'Email') }], addresses: [], urls: [], birthday: null, note: null, photo: null }],
    },
  }));
  msg(hiking, 'h7', from('jonas', { text: tr('Wer kommt am Samstag mit? Stimmt mal ab 👇', "Who's in for Saturday? Vote below 👇"), time: at(0, 8, 55) }));
  polls.h8 = {
    question: tr("Wohin geht's am Samstag?", 'Where are we heading on Saturday?'),
    multiple: false,
    options: de ? ['Herzogstand – Heimgarten', 'Rund um den Tegernsee', 'Alpspitze (Klettersteig)'] : ['Eagle Ridge trail', 'Loop around Crystal Lake', 'Granite Spire via ferrata'],
    votes: new Map([
      [key('jonas'), { choices: [0], at: at(0, 8, 57) }],
      [key('lena'), { choices: [0], at: at(0, 9, 1) }],
      [key('mehmet'), { choices: [1], at: at(0, 9, 4) }],
      [key('clara'), { choices: [0], at: at(0, 9, 9) }],
      [me, { choices: [0], at: at(0, 9, 11) }],
    ]),
  };
  msg(hiking, 'h8', from('jonas', { kind: 7, text: polls.h8.question, time: at(0, 8, 56) }));
  msg(hiking, 'h9', { outgoing: true, text: tr('Ich bin dabei! Bringe Brotzeit mit 🥨', "Count me in! I'll bring snacks 🥨"), time: at(0, 9, 16), reactions: [{ emoji: '👍', count: 1, mine: false }, { emoji: '❤️', count: 1, mine: false }] });
  msg(hiking, 'h10', from('sophie', { text: tr('Super, dann 7:30 am Parkplatz! 🚗', 'Great, 7:30 at the car park then! 🚗'), time: at(0, 9, 35) }));
  msg(hiking, 'h11', from('clara', { text: tr('Ich bin auch dabei 🙋‍♀️', "I'm in too 🙋‍♀️"), time: at(0, 9, 37) }));

  // Weitere Chats für die Liste.
  const jonas = key('jonas');
  msg(jonas, 'j1', { outgoing: true, text: tr('Wie war die Radtour?', 'How was the bike ride?'), time: at(1, 17, 40) });
  msg(jonas, 'j2', from('jonas', { text: tr('Mega! 42 km bei bestem Wetter ☀️', 'Amazing! 42 km in perfect weather ☀️'), time: at(1, 17, 52) }));
  msg(jonas, 'j3', from('jonas', { kind: 3, voice: { ms: 14000, waveform: waveform(14, 9), played: false, radio: false, ready: true }, time: at(0, 9, 21) }));
  const band = 'band';
  msg(band, 'b1', from('paul', { text: tr('Neue Setlist ist online 🎶', 'New setlist is up 🎶'), time: at(0, 9, 2) }));
  const sophie = key('sophie');
  msg(sophie, 's1', from('sophie', { kind: 6, location: { lat: de ? 48.1642 : 51.5313, lon: de ? 11.6056 : -0.157, accuracy: 9, live: true, until: R + 52 * min, updated: R - min }, time: at(0, 8, 47) }));
  const family = 'family';
  msg(family, 'f1', from('mama', { kind: 1, text: tr('Morgenspaziergang 🌲', 'Morning walk 🌲'), image: photo('f1', 'forest', 1600, 1200, 21), time: at(0, 8, 15) }));

  const avatarOfGroup = (id, motif, a, b) => avatarId(id, motif, a, b, id.length * 7);
  const groupAvatar = {
    [hiking]: avatarOfGroup('hiking', 'peak', 0xff81c784, 0xff1b5e20),
    [band]: avatarOfGroup('band', 'music', 0xffffb74d, 0xffd84315),
    [family]: avatarOfGroup('family', 'heart', 0xffff8a80, 0xffc62828),
    neighbors: avatarOfGroup('neighbors', 'house', 0xff90caf9, 0xff1565c0),
  };
  const last = (chat) => messages[chat]?.[messages[chat].length - 1];
  const direct = (slot, o) => {
    const m = last(key(slot));
    return {
      id: key(slot),
      title: name(slot),
      group: false,
      broadcast: false,
      avatarId: P[slot].avatarId,
      lastText: null,
      lastKind: m ? m.kind : 0,
      lastOutgoing: m ? m.outgoing : false,
      lastStatus: 3,
      lastTime: m ? m.time : R,
      unread: 0,
      muted: false,
      pinned: false,
      favorite: false,
      online: false,
      status: tr('zuletzt online heute um 09:37', 'last seen today at 9:37 AM'),
      typing: false,
      peerKey: key(slot),
      saved: true,
      ...o,
    };
  };
  const group = (id, title, o) => {
    const m = last(id);
    return { id, title, group: true, broadcast: false, avatarId: groupAvatar[id], lastText: null, lastKind: m ? m.kind : 0, lastOutgoing: m ? m.outgoing : false, lastStatus: 3, lastTime: m ? m.time : R, unread: 0, muted: false, pinned: false, favorite: false, online: false, status: null, typing: false, admin: true, active: true, ...o };
  };
  const chats = [
    direct('lena', { lastText: tr('Bis gleich! 😊', 'See you soon! 😊'), pinned: true, status: tr('online', 'online'), online: true }),
    group(hiking, hikingTitle, { lastText: `${name('clara')}: ${tr('Ich bin auch dabei 🙋‍♀️', "I'm in too 🙋‍♀️")}`, unread: 2, pinned: true }),
    direct('jonas', { lastText: `🎤 ${tr('Sprachnachricht', 'Voice message')}`, unread: 1 }),
    group(band, tr('Band-Probe 🎸', 'Band Practice 🎸'), { lastText: `${name('paul')}: ${tr('Neue Setlist ist online 🎶', 'New setlist is up 🎶')}`, unread: 4, admin: false }),
    direct('sophie', { lastText: `📍 ${tr('Live-Standort', 'Live location')}` }),
    group(family, tr('Familie ❤️', 'Family ❤️'), { lastText: `${name('mama')}: 📷 ${tr('Morgenspaziergang 🌲', 'Morning walk 🌲')}`, muted: true, admin: false }),
    direct('mehmet', { lastText: tr('Danke dir, bis morgen! 🙏', 'Thanks, see you tomorrow! 🙏'), lastKind: 0, lastTime: at(1, 21, 5) }),
    direct('clara', { lastText: `📷 ${tr('Unvergesslich! 🎶', 'Unforgettable! 🎶')}`, lastKind: 1, lastOutgoing: true, lastTime: at(1, 12, 48), favorite: true }),
    direct('lukas', { lastText: tr('Verpasster Sprachanruf', 'Missed voice call'), lastKind: 4, lastTime: at(1, 11, 15) }),
    direct('paul', { lastText: tr('Klingt gut 👍', 'Sounds good 👍'), lastTime: at(2, 18, 30) }),
    direct('mia', { lastText: tr('Ja, bring ich dir mit!', "Yes, I'll bring it!"), lastOutgoing: true, lastTime: at(3, 14, 20) }),
    group('neighbors', tr('Nachbarn Lindenstraße 🏡', 'Maple Street Neighbors 🏡'), { lastText: `${name('nina')}: ${tr('Flohmarkt am Sonntag – wer macht mit? 🧺', "Yard sale on Sunday – who's joining? 🧺")}`, lastTime: at(4, 19, 12), admin: false }),
  ];

  const voted = (p) => [...p.votes].filter(([, v]) => v.choices.length).sort((a, b) => b[1].at - a[1].at);
  const pollJson = (p) => ({
    multiple: p.multiple,
    voters: voted(p).length,
    endsAt: null,
    closedAt: null,
    canClose: false,
    options: p.options.map((text, i) => {
      const by = voted(p).filter(([, v]) => v.choices.includes(i));
      return { text, count: by.length, mine: by.some(([k]) => k === me), recent: by.slice(0, 3).map(([k]) => people.get(k)) };
    }),
  });
  const chatInfo = {
    [hiking]: {
      group: true,
      title: hikingTitle,
      avatarId: groupAvatar[hiking],
      bannerId: null,
      active: true,
      admin: true,
      anonymous: false,
      disappearing: 0,
      members: [{ key: me, name: myName, about: tr('Hier und jetzt ✨', 'Here and now ✨'), admin: true, anonymous: false, me: true, avatarId: myAvatar }, ...hikingMembers.map((s) => ({ key: key(s), name: name(s), about: P[s].about, admin: false, anonymous: false, me: false, avatarId: P[s].avatarId }))],
    },
  };
  /** Kartenausschnitt je Standort-Nachricht (OSM-Kacheln, wird von außen gefüllt). */
  const maps = new Map();

  /** Anrufliste (Stufe 16) für den Bereich „Anrufe“ – passend zu „Verpasster Sprachanruf“ von Lukas in der Chatliste. */
  const call = (slot, o) => ({ chat: key(slot), peerKey: key(slot), title: name(slot), avatarId: P[slot].avatarId, group: false, network: null, netLabel: null, outgoing: false, status: 'answered', missed: false, video: false, sec: 0, ...o });
  const calls = [
    call('lena', { id: 'c1', outgoing: true, video: true, time: at(0, 8, 52), sec: 754 }),
    call('lukas', { id: 'c2', status: 'missed', missed: true, time: at(1, 11, 15) }),
    call('lukas', { id: 'c3', status: 'missed', missed: true, time: at(1, 11, 9) }),
    { id: 'c4', chat: hiking, peerKey: null, title: hikingTitle, avatarId: groupAvatar[hiking], group: true, network: null, netLabel: null, outgoing: false, status: 'answered', missed: false, video: true, time: at(1, 19, 30), sec: 1630 },
    call('mama', { id: 'c5', time: at(2, 17, 4), sec: 1312 }),
    call('jonas', { id: 'c6', outgoing: true, status: 'unanswered', time: at(2, 9, 58) }),
    call('sophie', { id: 'c7', video: true, time: at(3, 20, 15), sec: 2405 }),
    call('paul', { id: 'c8', outgoing: true, time: at(4, 12, 1), sec: 96 }),
  ];

  const handler = (images) => async (req) => {
    switch (req.t) {
      case 'profile':
        return { name: myName, about: tr('Hier und jetzt ✨', 'Here and now ✨'), key: me, shortId: '96e94eb7', avatarId: myAvatar, storyVideoMaxMs: 90000 };
      case 'chats':
        return { chats };
      case 'calls':
        return { calls };
      case 'gallery': {
        // „Medien, Links und Doks“ (Stufe 16): aus den Nachrichten des Chats, neueste zuerst, Aufteilung wie am Handy.
        const media = (m) => m.kind === 1 || (m.kind === 5 && /^(image|video)\//.test(m.file?.mime || ''));
        const docs = (m) => m.kind === 5 && !media(m);
        const links = (m) => !!m.link;
        const all = (messages[req.chat] || []).filter((m) => !m.deleted);
        const pick = { media, docs, links }[req.tab] || media;
        const items = all.filter(pick).sort((a, b) => b.time - a.time).filter((m) => !req.beforeTime || m.time < req.beforeTime).map((m) => ({ ...m, chat: req.chat }));
        const page = items.slice(0, req.limit || 60);
        const counts = req.beforeTime ? undefined : { media: all.filter(media).length, docs: all.filter(docs).length, links: all.filter(links).length, total: all.filter((m) => media(m) || docs(m) || links(m)).length };
        return { chat: req.chat, items: page, more: items.length > page.length, ...(counts ? { counts } : {}) };
      }
      case 'open':
        return { chat: req.chat, messages: (messages[req.chat] || []).map((m) => (polls[m.id] ? { ...m, poll: pollJson(polls[m.id]) } : m)) };
      case 'more':
        return { chat: req.chat, messages: [] };
      case 'avatar': {
        const data = images.get(req.avatarId);
        if (!data) throw new Error('Kein Bild');
        return { mime: 'image/jpeg', data };
      }
      case 'media': {
        if (req.map) {
          const data = await maps.get(req.message);
          if (!data) throw new Error('Keine Karte');
          return { mime: 'image/jpeg', data };
        }
        const data = images.get(req.message);
        if (!data) throw new Error('Nur auf dem Handy verfügbar');
        return { mime: 'image/jpeg', data };
      }
      case 'chatInfo':
        if (chatInfo[req.chat]) return chatInfo[req.chat];
        throw new Error('Nur auf dem Handy verfügbar');
      case 'votes': {
        const p = polls[req.message];
        return { question: p.question, multiple: p.multiple, options: p.options.map((text, i) => ({ text, voters: voted(p).filter(([, v]) => v.choices.includes(i)).map(([k, v]) => ({ ...people.get(k), at: v.at })) })), endsAt: null, closedAt: null, canClose: false };
      }
      case 'read':
      case 'played':
      case 'close':
      case 'typing':
      case 'react':
        return {};
      default:
        throw new Error('Nur auf dem Handy verfügbar');
    }
  };
  const locations = Object.values(messages).flat().filter((m) => m.location).map((m) => ({ id: m.id, ...m.location }));
  return { paint, handler, maps, locations, chats: { lena, hiking } };
}

// ------------------------------------------------------------------ Karten

/** Kartenausschnitt w×h um (lat, lon) aus OSM-Kacheln in Zoom z, im Fenster zusammengesetzt (JPEG, Base64). */
async function osmMap(page, lat, lon, w = 640, h = 300, z = 15) {
  const n = 2 ** z;
  const x = ((lon + 180) / 360) * n * 256;
  const rad = (lat * Math.PI) / 180;
  const y = ((1 - Math.log(Math.tan(rad) + 1 / Math.cos(rad)) / Math.PI) / 2) * n * 256;
  const left = Math.floor(x - w / 2);
  const top = Math.floor(y - h / 2);
  const tiles = [];
  for (let ty = Math.floor(top / 256); ty <= Math.floor((top + h - 1) / 256); ty++) {
    for (let tx = Math.floor(left / 256); tx <= Math.floor((left + w - 1) / 256); tx++) {
      const res = await fetch(`https://tile.openstreetmap.org/${z}/${tx}/${ty}.png`, { headers: { 'User-Agent': 'MeshUp-screens/1.0 (+https://git.3dns.eu/dom1nic/meshup)' } });
      if (!res.ok) throw new Error(`Kachel ${z}/${tx}/${ty}: HTTP ${res.status}`);
      tiles.push({ x: tx, y: ty, data: Buffer.from(await res.arrayBuffer()).toString('base64') });
    }
  }
  return page.eval(`window.__paint.map(${JSON.stringify(tiles)}, ${w}, ${h}, ${left}, ${top})`);
}

// ------------------------------------------------------------------ Ablauf

async function serveLink() {
  const dir = arg('dir', null);
  if (!dir || !path.isAbsolute(dir)) throw new Error('--dir <absoluter Datenordner> fehlt');
  const app = startElectron({ dir, port: Number(arg('port', 47597)), lang: arg('lang', 'de'), extra: arg('extra', null) });
  console.log(`PAIRING ${await app.pairing}`);
  const stop = () => app.stop().then(() => process.exit(0));
  process.on('SIGTERM', stop);
  process.on('SIGINT', stop);
  await app.exited;
}

async function shoot(lang, { out, dir, themes, scenes, width, height, scale, port, debugPort }) {
  const app = startElectron({ dir: path.join(dir, lang), port, debugPort, lang });
  let page = null;
  let phone = null;
  try {
    const link = parsePairing(await app.pairing);
    page = await Page.open(debugPort);
    await page.eval(PAINT_SOURCE);
    const data = demo(lang);
    const images = new Map();
    for (const job of data.paint) {
      const fn = job.kind === 'avatar' ? 'avatar' : 'scene';
      images.set(job.id, await page.eval(`window.__paint.${fn}(...${JSON.stringify(job.args)})`));
    }
    for (const l of data.locations) {
      data.maps.set(l.id, osmMap(page, l.lat, l.lon).catch((e) => console.warn(`Karte ${l.id}: ${e.message}`)));
    }
    await Promise.all(data.maps.values());
    phone = await connectPhone({
      address: `127.0.0.1:${port}`,
      desktopKey: link.key,
      identity: KeyPair.generate(),
      secret: link.secret,
      name: lang === 'de' ? 'Annas Handy' : "Sarah's phone",
      handler: data.handler(images),
      features: { calls: 1, api: 19, appVersion: 'dev' },
    });
    await page.send('Emulation.setDeviceMetricsOverride', { width, height, deviceScaleFactor: scale, mobile: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true && S.chats.length > 0'), 20000);
    const settle = async () => {
      // Bilder, Profilbilder und Karten fertig geladen, Schriften da.
      await waitFor('Bilder geladen', () => page.eval("[...document.images].every((i) => i.complete) && document.fonts.status === 'loaded'"), 10000);
      await sleep(600);
    };
    const capture = async (name) => {
      const r = await page.send('Page.captureScreenshot', { format: 'png', captureBeyondViewport: false });
      const file = path.join(out, `${name}.png`);
      fs.writeFileSync(file, Buffer.from(r.data, 'base64'));
      console.log(file);
    };
    for (const theme of themes) {
      await page.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: theme }] });
      // Chat mit Chatliste: Hauptchat offen, ganz unten.
      await page.eval('closeFloating(); S.panel = null;');
      await page.eval(`openChat(${JSON.stringify(data.chats.lena)})`);
      await waitFor('Chat offen', () => page.eval("document.querySelectorAll('.msg').length > 5"));
      await settle();
      await capture(`desktop-chat-${theme}-${lang}`);
      // Gruppe mit Umfrage und offenem Info-Panel.
      await page.eval(`openChat(${JSON.stringify(data.chats.hiking)})`);
      await waitFor('Umfrage', () => page.eval("!!document.querySelector('.msg .poll')"));
      await page.eval("openPanel('info')");
      await waitFor('Info-Panel', () => page.eval("!!document.querySelector('#panel .avatar')"), 8000);
      await settle();
      // Das Panel macht das Gespräch schmaler (höher) – wieder ganz nach unten.
      await page.eval('scrollToBottom()');
      await sleep(400);
      await capture(`desktop-group-${theme}-${lang}`);
      await page.eval('closeChat()');
      // Bereiche der Leiste links (nav.js), nur auf Wunsch (--scenes „… settings profile calls“).
      if (scenes.includes('send') || scenes.includes('crop')) {
        // Sendeansicht im Chat (sendview.js) mit dem gemalten Seebild – und auf Wunsch gleich im Zuschneiden.
        await page.eval(`closeFloating(); showSection('chats'); openChat(${JSON.stringify(data.chats.lena)})`);
        await waitFor('Chat offen', () => page.eval("document.querySelectorAll('.msg').length > 3"));
        await page.eval(`(() => {
          const raw = atob(${JSON.stringify(images.get('l5'))});
          const bytes = Uint8Array.from(raw, (c) => c.charCodeAt(0));
          const blob = new Blob([bytes], { type: 'image/jpeg' });
          openSendDialog([attachment({ bytes, name: 'see.jpg', size: bytes.length, mime: 'image/jpeg', url: URL.createObjectURL(blob) })]);
        })()`);
        await waitFor('Sendeansicht', () => page.eval("!!document.querySelector('.send-dialog .sd-stage img')"), 5000);
        await settle();
        if (scenes.includes('send')) await capture(`desktop-send-${theme}-${lang}`);
        if (scenes.includes('crop')) {
          await page.eval("document.querySelector('.send-dialog .sd-tools .icon-btn').click()");
          await waitFor('Zuschneiden', () => page.eval("!!document.querySelector('.send-dialog .crop-box')"), 5000);
          await page.eval("[...document.querySelectorAll('.sd-ratios button')].find((b) => b.textContent === '4:3').click()");
          await sleep(300);
          await capture(`desktop-crop-${theme}-${lang}`);
        }
        await page.eval("document.querySelector('.send-dialog')?.closeView?.(); closeChat()");
      }
      if (scenes.includes('statusvideo')) {
        // Status posten mit einem Video in Full HD (ffmpeg-Testbild): passt samt Steuerleiste in die Fläche.
        // 100 s – länger als ein Status darf (90 s), so zeigt der Editor die Grenze.
        const clip = path.join(require('node:os').tmpdir(), 'meshup-screens-status-100s.mp4');
        if (!fs.existsSync(clip)) {
          require('node:child_process').execFileSync('ffmpeg', ['-v', 'error', '-y', '-f', 'lavfi', '-i', 'testsrc2=size=1920x1080:rate=10:duration=100', '-pix_fmt', 'yuv420p', '-c:v', 'libx264', '-preset', 'ultrafast', clip]);
        }
        await page.eval(`(async () => { const [f] = await api.registerPaths(${JSON.stringify([clip])}); openSendView({ items: [attachment(f)], status: true }); })()`);
        await waitFor('Video', () => page.eval("(() => { const v = document.querySelector('.send-dialog .sd-stage video'); return !!v && v.readyState >= 1; })()"), 8000);
        await sleep(500);
        await capture(`desktop-statusvideo-${theme}-${lang}`);
        // Video zuschneiden (videotrim.js): Filmstreifen mit Griffen, höchstens 90 s.
        await page.eval("[...document.querySelectorAll('.send-dialog .sd-tools .icon-btn')].find((b) => b.getAttribute('aria-label') === t('video_trim'))?.click()");
        await waitFor('Filmstreifen', () => page.eval("!!document.querySelector('.send-dialog .trim-strip') && document.querySelector('.trim-info')?.textContent.length > 0"), 8000);
        await sleep(2500);
        await capture(`desktop-trim-${theme}-${lang}`);
        await page.eval("document.querySelector('.send-dialog')?.closeView?.()");
      }
      if (scenes.includes('menu')) {
        // Menü ⋮ im Chatkopf mit Symbolen und Trennern.
        await page.eval(`closeFloating(); showSection('chats'); openChat(${JSON.stringify(data.chats.lena)})`);
        await waitFor('Chat offen', () => page.eval("document.querySelectorAll('.msg').length > 3"));
        await page.eval("document.getElementById('conv-menu').click()");
        await waitFor('Menü', () => page.eval("!!document.querySelector('.menu.chat-menu')"), 3000);
        await settle();
        await capture(`desktop-menu-${theme}-${lang}`);
        await page.eval('closeFloating(); closeChat()');
      }
      if (scenes.includes('gallery')) {
        // „Medien, Links und Doks“ in der Leiste rechts (gallery.js).
        await page.eval(`closeFloating(); showSection('chats'); openChat(${JSON.stringify(data.chats.lena)})`);
        await waitFor('Chat offen', () => page.eval("document.querySelectorAll('.msg').length > 3"));
        await page.eval("openGallery('media')");
        await waitFor('Galerie', () => page.eval("!!document.querySelector('#panel .gallery-tile, #panel .empty-list')"), 8000);
        await settle();
        await capture(`desktop-gallery-${theme}-${lang}`);
        await page.eval('closeChat()');
      }
      for (const scene of scenes.filter((x) => ['settings', 'settings-chats', 'profile', 'calls'].includes(x))) {
        const [section, page2] = scene.split('-');
        await page.eval(`closeFloating(); closeChat(); showSection(${JSON.stringify(section)}); ${page2 ? `openSettingsPage(${JSON.stringify(page2)})` : ''}`);
        if (scene === 'calls') await waitFor('Anrufliste', () => page.eval("document.querySelectorAll('#call-list .call-row').length > 3"), 8000);
        await settle();
        await capture(`desktop-${scene}-${theme}-${lang}`);
      }
      await page.eval("showSection('chats')");
    }
  } finally {
    phone?.close();
    page?.close();
    await app.stop();
  }
}

async function main() {
  if (process.argv.includes('--serve-link')) return serveLink();
  const out = arg('out', null);
  if (!out) throw new Error('--out <Ordner> fehlt');
  fs.mkdirSync(out, { recursive: true });
  const dir = arg('dir', path.join(ROOT, 'build-test', 'screens'));
  if (!path.isAbsolute(dir)) throw new Error('--dir muss absolut sein');
  // Jede Runde mit frischem Datenordner (neuer Schlüssel, keine alten Kopplungen).
  fs.rmSync(dir, { recursive: true, force: true });
  const opts = {
    out,
    dir,
    themes: arg('themes', 'dark light').split(/\s+/).filter(Boolean),
    scenes: arg('scenes', 'chat group').split(/\s+/).filter(Boolean),
    width: Number(arg('width', 1440)),
    height: Number(arg('height', 900)),
    scale: Number(arg('scale', 2)),
    port: Number(arg('port', 47596)),
    debugPort: Number(arg('debug-port', 9406)),
  };
  for (const lang of arg('langs', 'de en').split(/\s+/).filter(Boolean)) await shoot(lang, opts);
}

main().then(
  () => process.exit(0),
  (e) => {
    console.error('Abbruch:', e.message);
    process.exit(1);
  },
);
