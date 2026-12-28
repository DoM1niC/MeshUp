'use strict';

/**
 * Bildschirmfotos von MeshUp Desktop für die Landingpage (meshup_landing, assets/screens). Startet MeshUp unsichtbar mit eigenem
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
 * Weitere Szenen zum Prüfen der Oberfläche (Gruppenstil wie in der App) – mit ihnen meldet das Handy die aktuelle Stufe
 * (sonst 19, --api ändert das) und die Liste bekommt Netz-Chats und eine Broadcast-Liste dazu:
 *   contact (Kontaktinfo), members (große Gruppe mit Suche), member (Info zu einem Mitglied, Kontaktanfrage), netinfo
 *   (WhatsApp-Chat), netgroup (WhatsApp-Gruppe mit „… und n weitere“), netadd (Mitglieder hinzufügen), broadcastinfo,
 *   msginfo (Nachrichteninfo in Gruppe und Einzelchat), newchat, newgroup, newbroadcast, storyprivacy, netlogin, thread
 *   (Stufe 36: Zusammenfassung unter der Wurzel, Menü mit „Im Thread antworten“, Thread-Ansicht – prüft dabei, dass Senden im
 *   Thread thread mitschickt), threads (Liste „Threads“ rechts, Alle und Meine, mit offenem Thread), readmarks (Lesestand wie in
 *   Matrix-Gruppen: Bilder unter der Nachricht mit „+N“, beim Klick „Gelesen von N Personen“), netblock (Stufe 42: Netz-
 *   Einzelchat im Netz blockieren – Menü, Rückfrage mit „Auch melden“, Hinweis statt der Eingabe, Info), netsearch (Stufe 42:
 *   „Neuer Chat“ mit „Weitere Treffer in Telegram“ aus der Suche der Bridge), netpoll (Stufe 43: Telegram-Gruppe
 *   mit Umfragen, deren Zahlen über die Bridge kommen – „Anonym · N Stimmen“, eine beendete, Abstimmungsdetails ohne Namen –
 *   und einer Einmal-Ansicht aus Telegram; prüft dabei, dass der Computer mit „pollResults“ nachfragt), design (Chat im Stil
 *   der App, M3 Expressive: Gruppen eng gestapelter Blasen mit der Zeit darunter, randloses Foto und Album, Dokument, Link,
 *   verpasster Anruf, Zitate mit Symbol, Reaktions-Chips, Tipp-Anzeige; dazu die Antwort-Leiste im Feld samt per Klick
 *   gezeigter Zeit und der Knopf „Nach unten“ mit der Zahl neuer Nachrichten), chatlist (Stufe 44: Chatliste wie in der App –
 *   „Archiviert“ oben, Filter-Chips mit Haken und Zahlen samt Netz-Chips, Netz-Symbol am Profilbild, „schreibt …“ mit Punkten;
 *   Menü mit „Archivieren“ und Hinweis mit „Rückgängig“ (prüft „chatSet“ mit archived), Archiv-Ansicht, Menü „Neu“ am „+“ und
 *   die Vorschau eines Chats über „more“).
 * Infoseiten, die nicht ins Fenster passen, gibt es zusätzlich ganz nach unten gescrollt (…-end-…).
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
const { giveFiles } = require('./page-files');
const VW = require('../src/renderer/voicewave');
const { API_LEVEL } = require('../src/renderer/phonecompat');

const ROOT = path.join(__dirname, '..');
/** Szenen, für die das Handy die aktuelle Stufe meldet und die Liste weitere Chats bekommt (siehe Kopf). */
const EXTRA_SCENES = ['contact', 'members', 'member', 'netinfo', 'netgroup', 'netadd', 'broadcastinfo', 'msginfo', 'newchat', 'newgroup', 'newbroadcast', 'storyprivacy', 'netlogin', 'thread', 'threads', 'readmarks', 'netblock', 'netsearch', 'netpoll', 'chatlist'];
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
function demo(lang, { extras = false, readMarks = false, netPoll = false, design = false, chatList = false } = {}) {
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

  // Lesestand wie in Matrix-Gruppen (Szene „readmarks“, readmarks.js): Wer bis wohin gelesen hat, zuletzt gelesen zuerst.
  if (readMarks) {
    const reader = (slot, time) => ({ key: key(slot), name: name(slot), avatarId: P[slot].avatarId, at: time });
    const extra = ['papa', 'tom', 'nina', 'lena', 'mehmet', 'jonas'].filter((slot) => P[slot]);
    messages[hiking].find((m) => m.id === 'h11').readers = [reader('sophie', at(0, 9, 39)), ...extra.map((slot, i) => reader(slot, at(0, 9, 38 - i)))];
    messages[hiking].find((m) => m.id === 'h9').readers = [reader('clara', at(0, 9, 20))];
  }

  // Threads (Stufe 36, wie Element): Antworten stehen nicht in der Haupt-Timeline, die Wurzel trägt threadInfo. replyTo ist
  // entweder eine echte Antwort im Thread (Zitat) oder mit replyFallback nur der Rückfall für Geräte ohne Threads.
  const threadReplies = {};
  const threadReply = (root, id, o) => {
    const m = msg('__thread', id, { thread: root, ...o });
    messages.__thread.pop();
    (threadReplies[root] ||= []).push(m);
    return m;
  };
  const quote = (m) => ({ id: m.id, kind: m.kind, text: m.text, sender: m.outgoing ? tr('Du', 'You') : m.sender });
  const h10 = messages[hiking].find((m) => m.id === 'h10');
  const t1 = threadReply('h10', 'h10t1', from('lena', { text: tr('Kann mich jemand mitnehmen? 🙏', 'Can someone give me a lift? 🙏'), time: at(0, 9, 39), reply: quote(h10), replyFallback: true }));
  const t2 = threadReply('h10', 'h10t2', from('jonas', { text: tr('Klar, ich hol dich um 7:10 ab 🚲➡️🚗', "Sure, I'll pick you up at 7:10 🚲➡️🚗"), time: at(0, 9, 40), reply: quote(t1), reactions: [{ emoji: '🙏', count: 1, mine: false }] }));
  threadReply('h10', 'h10t3', { outgoing: true, text: tr('Ich bringe eine Thermoskanne Tee mit ☕', "I'll bring a flask of tea ☕"), time: at(0, 9, 40) + 30000, reply: quote(t2), replyFallback: true });
  const t4 = threadReply('h10', 'h10t4', from('mehmet', { text: tr('Ich komme direkt hin, bin schon in der Gegend 👍', "I'll come straight there, I'm nearby anyway 👍"), time: at(0, 9, 41), reply: quote(t2), replyFallback: true }));
  const h5 = messages[hiking].find((m) => m.id === 'h5');
  threadReply('h5', 'h5t1', from('clara', { text: tr('Die haben auch Kletterkurse für Anfänger!', 'They do beginner climbing courses too!'), time: at(1, 19, 2), reply: quote(h5), replyFallback: true }));
  const h5last = threadReply('h5', 'h5t2', from('sophie', { text: tr('Oh, da wäre ich dabei 🧗‍♀️', "Oh, I'd be up for that 🧗‍♀️"), time: at(1, 19, 10), reply: quote(h5), replyFallback: true }));
  delete messages.__thread;
  const threadInfo = (rootId, last, { unread = 0, mine = false } = {}) => ({
    count: threadReplies[rootId].length,
    lastAt: last.time,
    lastSender: last.outgoing ? tr('Du', 'You') : last.sender,
    lastSenderKey: last.senderKey,
    lastText: last.text,
    lastKind: last.kind,
    unread,
    mine,
  });
  h10.threadInfo = threadInfo('h10', t4, { unread: 1, mine: true });
  h5.threadInfo = threadInfo('h5', h5last);
  /** Anfragen, die beim Senden ankamen (Szene „thread“ prüft, dass thread mitgeht). */
  const sent = [];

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

  // Chat-Design wie in der App (Szene „design“): Gruppen eng gestapelter Blasen, randloses Foto und Album, Dokument,
  // Linkvorschau, verpasster Anruf, Zitate mit Symbol, bearbeitet, Sprachnachricht, Reaktionen als Chips, Ben tippt gerade.
  const ben = key('ben');
  if (design) {
    msg(ben, 'd1', from('ben', { text: tr('Hey! Hier die Fotos vom Lauf heute früh 🏃', 'Hey! Here are the photos from this morning’s run 🏃'), time: at(0, 8, 10) }));
    msg(ben, 'd2', from('ben', { kind: 1, image: photo('d2', 'forest', 1600, 1100, 31), time: at(0, 8, 10) + 20000 }));
    ['d3', 'd4', 'd5'].forEach((id, i) => msg(ben, id, from('ben', { kind: 1, image: photo(id, i % 2 ? 'forest' : 'lake', 1200, 900, 40 + i), album: { id: 'alb1', index: i }, time: at(0, 8, 11) })));
    msg(ben, 'd6', { outgoing: true, text: tr('Wow, die sind richtig gut geworden!', 'Wow, these turned out great!'), time: at(0, 8, 15) });
    msg(ben, 'd7', { outgoing: true, text: tr('Schickst du mir noch den Trainingsplan?', 'Could you send me the training plan?'), time: at(0, 8, 15) + 30000 });
    msg(ben, 'd8', from('ben', { kind: 5, file: { name: tr('Trainingsplan_Herbst.pdf', 'Training_plan_autumn.pdf'), size: 245760, mime: 'application/pdf', complete: true, chunks: 1, have: 1 }, time: at(0, 8, 20) }));
    msg(ben, 'd9', from('ben', {
      text: tr('Und hier die Infos zum Lauftreff: https://lauftreff.example.org', 'And here’s the running club info: https://runclub.example.org'),
      link: { url: tr('https://lauftreff.example.org', 'https://runclub.example.org'), title: tr('Lauftreff Lindenstraße', 'Maple Street Run Club'), description: tr('Jeden Dienstag und Donnerstag um 18:30 am Sportplatz.', 'Every Tuesday and Thursday at 6:30 pm at the track.'), hasImage: false },
      time: at(0, 8, 21),
    }));
    msg(ben, 'd10', from('ben', { kind: 4, text: tr('Verpasster Sprachanruf', 'Missed voice call'), call: { missed: true, sec: 0 }, time: at(0, 8, 40) }));
    msg(ben, 'd11', { outgoing: true, edited: true, text: tr('Danke! Ich les ihn mir heute Abend durch.', 'Thanks! I’ll read it tonight.'), reply: { id: 'd8', kind: 5, text: tr('📎 Trainingsplan_Herbst.pdf', '📎 Training_plan_autumn.pdf'), sender: name('ben') }, time: at(0, 8, 42) });
    msg(ben, 'd12', { outgoing: true, kind: 3, voice: { ms: 8000, waveform: waveform(8, 3), played: true, heard: true, radio: false, ready: true }, time: at(0, 8, 43) });
    msg(ben, 'd13', from('ben', { text: tr('Klingt gut, bis Dienstag! 👍', 'Sounds good, see you Tuesday! 👍'), reply: { id: 'd12', kind: 3, text: tr('Sprachnachricht', 'Voice message'), sender: tr('Du', 'You') }, reactions: [{ emoji: '👍', count: 1, mine: true }, { emoji: '🔥', count: 2, mine: false }], time: at(0, 9, 5) }));
  }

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
    ...(design ? [direct('ben', { lastText: tr('Klingt gut, bis Dienstag! 👍', 'Sounds good, see you Tuesday! 👍'), lastTime: at(0, 9, 5), typing: true, status: tr('online', 'online'), online: true })] : []),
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

  // ---------------------------------------------------------------- Für die weiteren Szenen (Infoseiten, Auswahl)
  const shortId = (k) => k.slice(0, 16);
  const contactSlots = ['lena', 'jonas', 'sophie', 'mehmet', 'clara', 'lukas', 'paul', 'mia', 'ben', 'mama', 'papa'];
  const contacts = contactSlots
    .map((s) => ({ key: key(s), name: name(s), about: P[s].about, avatarId: P[s].avatarId, shortId: shortId(key(s)), verified: s === 'lena' || s === 'mama', blocked: false }))
    .sort((a, b) => a.name.localeCompare(b.name));
  const groupsOf = (slot) => [hiking, 'neighbors', band, family].filter((g) => (g === hiking ? hikingMembers.includes(slot) : g === 'neighbors' ? slot === 'nina' || slot === 'mia' : g === band ? slot === 'paul' : slot === 'mama' || slot === 'papa')).map((g) => ({ id: g, title: chats.find((c) => c.id === g)?.title, avatarId: groupAvatar[g] }));
  // Einzelchat mit [slot] als Info (wie DesktopApi.chatInfo bzw. memberInfo).
  const personInfo = (slot, o = {}) => ({
    group: false,
    key: key(slot),
    shortId: shortId(key(slot)),
    name: name(slot),
    alias: null,
    about: P[slot].about || null,
    avatarId: P[slot].avatarId,
    bannerId: null,
    saved: contactSlots.includes(slot),
    verified: slot === 'lena',
    blocked: false,
    disappearing: 0,
    groups: groupsOf(slot),
    ...o,
  });
  chatInfo[lena] = personInfo('lena');
  // Nachbarn: große Gruppe (Suche ab 15 Mitgliedern), ich bin kein Admin; Nina ist kein Kontakt (Kontaktanfrage).
  const extraNames = de
    ? ['Herbert Maier', 'Gisela Wolf', 'Kemal Arslan', 'Julia Brandt', 'Stefan Koch', 'Petra Lang', 'Uwe Krause', 'Sabine Roth', 'Ahmet Demir', 'Monika Frank', 'Dieter Busch', 'Laura Engel', 'Frank Vogel', 'Heike Jung', 'Rainer Haas', 'Elif Kaya', 'Bernd Ziegler', 'Anja Lorenz']
    : ['Harold Moore', 'Gloria West', 'Kevin Arnold', 'Julia Brandt', 'Steven Cook', 'Patricia Long', 'Owen Cross', 'Sabrina Ross', 'Adam Dean', 'Monica Frank', 'Dennis Bush', 'Laura Angel', 'Frank Fowler', 'Heather Young', 'Ray Hayes', 'Ellie Kay', 'Bernard Zane', 'Annie Lawson'];
  const neighborKey = (i) => keyOf(`neighbor/${i}`);
  chatInfo.neighbors = {
    group: true,
    title: tr('Nachbarn Lindenstraße 🏡', 'Maple Street Neighbors 🏡'),
    avatarId: groupAvatar.neighbors,
    bannerId: null,
    active: true,
    admin: false,
    anonymous: false,
    disappearing: 7 * day,
    members: [
      { key: me, name: myName, about: tr('Hier und jetzt ✨', 'Here and now ✨'), admin: false, anonymous: false, me: true, avatarId: myAvatar },
      { key: key('nina'), name: name('nina'), about: P.nina.about, admin: true, anonymous: false, me: false, avatarId: P.nina.avatarId, request: true },
      { key: key('mia'), name: name('mia'), about: P.mia.about, admin: false, anonymous: false, me: false, avatarId: null },
      ...extraNames.map((n, i) => ({ key: neighborKey(i), name: n, about: i % 3 ? null : tr('Hallo! Ich benutze MeshUp.', "Hey there! I'm using MeshUp."), admin: i === 4, anonymous: false, me: false, avatarId: null, request: true })),
    ],
  };
  // WhatsApp: ein Einzelchat, eine große Gruppe (gekürzte Liste, „… und 214 weitere“) – über die eigene Bridge.
  const waTom = 'net-wa-tom';
  const waGroup = 'net-wa-club';
  const ghost = (s) => `x:whatsapp:${s}`;
  const waSecurity = tr(
    'Nachrichten in WhatsApp-Chats sind nur auf dem Weg zwischen MeshUp und deiner Bridge verschlüsselt.',
    'Messages in WhatsApp chats are only encrypted between MeshUp and your bridge.',
  );
  const tomAvatar = avatarId('tom', 'leaf', 0xffaed581, 0xff33691e, 31);
  const clubAvatar = avatarOfGroup('club', 'sun', 0xffffd54f, 0xffef6c00);
  chatInfo[waTom] = {
    group: false,
    network: 'whatsapp',
    netLabel: 'WhatsApp',
    netKind: 'dm',
    title: name('tom'),
    avatarId: tomAvatar,
    phones: [tr('+49 171 2345678', '+44 7700 900123')],
    identifiers: [],
    about: tr('Lieber spät als nie ⏰', 'Better late than never ⏰'),
    aboutAt: at(12, 10, 0),
    status: tr('zuletzt online heute um 08:12', 'last seen today at 8:12 AM'),
    security: waSecurity,
    members: [],
    active: true,
    disappearing: 0,
  };
  // Telegram (Stufe 42): ein Einzelchat, dessen Netz blockieren und melden kann; WhatsApp blockiert ohne Melden.
  const tgEva = 'net-tg-eva';
  const evaAvatar = avatarId('eva', 'heart', 0xff80deea, 0xff00838f, 47);
  const tgSecurity = tr(
    'Nachrichten in Telegram-Chats sind nur auf dem Weg zwischen MeshUp und deiner Bridge verschlüsselt.',
    'Messages in Telegram chats are only encrypted between MeshUp and your bridge.',
  );
  chatInfo[tgEva] = {
    group: false,
    network: 'telegram',
    netLabel: 'Telegram',
    netKind: 'dm',
    title: 'Eva Lindner',
    avatarId: evaAvatar,
    phones: [],
    identifiers: ['@evalindner'],
    security: tgSecurity,
    members: [],
    active: true,
    disappearing: 0,
    netBlocked: false,
    netCaps: { block: true, blockSpam: true, noUnblock: false },
  };
  chatInfo[waTom].netBlocked = false;
  chatInfo[waTom].netCaps = { block: true, blockSpam: false, noUnblock: false };
  const clubNames = de
    ? ['Trainer Bernd', 'Kathrin Ott', 'Markus Jäger', 'Selin Aydın', 'Tobias Brenner', 'Vanessa Kühn', 'Oliver Seidel', 'Ramona Beck', 'Dennis Graf', 'Yvonne Hahn', 'Marco Pohl', 'Steffi Kraus', 'Timo Wendt', 'Carina Albrecht', 'Ralf Schuster', 'Bianca Thiel', 'Sven Busch', 'Nadine Pfeiffer', 'Erik Sommer']
    : ['Coach Bernie', 'Kathy Otis', 'Mark Hunter', 'Selina Ayers', 'Toby Brenner', 'Vanessa Kuhn', 'Oliver Sutton', 'Ramona Beck', 'Dennis Grant', 'Yvonne Hart', 'Marco Pope', 'Steph Kraus', 'Tim Wendt', 'Carina Albright', 'Ralph Shuster', 'Bianca Teal', 'Sven Bush', 'Nadine Piper', 'Eric Summers'];
  chatInfo[waGroup] = {
    group: true,
    network: 'whatsapp',
    netLabel: 'WhatsApp',
    netKind: 'group',
    title: tr('TSV Laufgruppe 🏃', 'Running Club 🏃'),
    avatarId: clubAvatar,
    phones: [],
    identifiers: [],
    about: tr('Dienstags und donnerstags 18:30 am Sportplatz', 'Tuesdays and Thursdays 6:30 pm at the track'),
    security: waSecurity,
    active: true,
    disappearing: 0,
    memberCount: 234,
    memberActions: ['invite', 'kick', 'ban'],
    members: [
      { key: ghost('me'), name: myName, me: true, admin: true, mentionName: myName, detail: null, avatarId: myAvatar },
      { key: ghost('ben'), name: name('ben'), me: false, admin: true, mentionName: name('ben'), detail: null, avatarId: P.ben.avatarId },
      ...clubNames.map((n, i) => ({ key: ghost(`m${i}`), name: n, me: false, admin: i === 0, mentionName: n, detail: null, avatarId: null })),
    ],
  };
  // Broadcast-Liste mit vier Empfängern.
  const bl = 'bl-party';
  const blSlots = ['lena', 'jonas', 'sophie', 'clara'];
  chatInfo[bl] = {
    group: false,
    broadcast: true,
    title: tr('Einladung Grillfest', 'BBQ invitation'),
    name: tr('Einladung Grillfest', 'BBQ invitation'),
    autoName: tr('4 Empfänger', '4 recipients'),
    max: 256,
    recipients: blSlots.map((s) => ({ key: key(s), name: name(s), about: P[s].about, avatarId: P[s].avatarId })),
  };
  msg(bl, 'bl1', { outgoing: true, broadcast: true, text: tr('Samstag ab 17 Uhr bei uns im Garten 🔥', 'Saturday from 5 pm in our garden 🔥'), time: at(2, 19, 4) });
  msg(waTom, 'w1', from('tom', { text: tr('Bin in 10 Minuten da!', "I'll be there in 10 minutes!"), time: at(0, 8, 2) }));
  msg(tgEva, 't1', { sender: 'Eva Lindner', senderKey: 'x:telegram:eva', text: tr('Hi! Wir kennen uns vom Lauftreff, oder? 😊', 'Hi! We know each other from the running club, right? 😊'), time: at(0, 9, 12) });
  msg(waGroup, 'w2', from('ben', { text: tr('Heute Intervalle – 6 × 800 m 💪', 'Intervals today – 6 × 800 m 💪'), time: at(0, 7, 45) }));
  if (extras) {
    chats.push(
      { ...direct('tom', { lastText: tr('Bin in 10 Minuten da!', "I'll be there in 10 minutes!"), lastTime: at(0, 8, 2) }), id: waTom, avatarId: tomAvatar, peerKey: ghost('tom'), network: 'whatsapp', netLabel: 'WhatsApp', netKind: 'dm', saved: false, netBlocked: false, netCaps: { block: true, blockSpam: false, noUnblock: false } },
      { ...direct('tom', { lastText: tr('Hi! Wir kennen uns vom Lauftreff, oder? 😊', 'Hi! We know each other from the running club, right? 😊'), lastTime: at(0, 9, 12) }), id: tgEva, title: 'Eva Lindner', avatarId: evaAvatar, peerKey: 'x:telegram:eva', network: 'telegram', netLabel: 'Telegram', netKind: 'dm', saved: false, netBlocked: false, netCaps: { block: true, blockSpam: true, noUnblock: false } },
      { ...group(waGroup, chatInfo[waGroup].title, { lastText: `${name('ben')}: ${tr('Heute Intervalle – 6 × 800 m 💪', 'Intervals today – 6 × 800 m 💪')}`, lastTime: at(0, 7, 45), unread: chatList ? 5 : 0 }), avatarId: clubAvatar, network: 'whatsapp', netLabel: 'WhatsApp', netKind: 'group' },
      { ...group(bl, chatInfo[bl].title, { lastText: tr('Samstag ab 17 Uhr bei uns im Garten 🔥', 'Saturday from 5 pm in our garden 🔥'), lastOutgoing: true, lastTime: at(2, 19, 4) }), group: false, broadcast: true, avatarId: null },
    );
  }
  // Chatliste wie in der App (Szene „chatlist“, Stufe 44): drei archivierte (einer ungelesen), Jonas tippt gerade.
  if (chatList) {
    for (const c of chats) {
      if (c.id === key('paul') || c.id === key('mia')) c.archived = true;
      if (c.id === 'neighbors') Object.assign(c, { archived: true, unread: 2 });
      if (c.id === key('jonas')) c.typing = true;
    }
  }
  // Telegram-Gruppe (Szene „netpoll“, Stufe 43): Umfragen, deren Zahlen über die Bridge kommen (pollresults.v1 – anonym, wie
  // DesktopNetPolls.bubble), eine im Netz beendet, dazu eine Einmal-Ansicht aus Telegram (nur am Handy zu öffnen).
  const tgGroup = 'net-tg-dev';
  const netPolls = {};
  const pollAsks = [];
  if (netPoll) {
    const tgAvatar = avatarOfGroup('tgdev', 'planet', 0xff4fc3f7, 0xff0d47a1);
    const tgSecurity = tr('Nachrichten in Telegram-Chats sind nur auf dem Weg zwischen MeshUp und deiner Bridge verschlüsselt.', 'Messages in Telegram chats are only encrypted between MeshUp and your bridge.');
    chatInfo[tgGroup] = { group: true, network: 'telegram', netLabel: 'Telegram', netKind: 'group', title: tr('Kotlin-Stammtisch 💬', 'Kotlin Meetup 💬'), avatarId: tgAvatar, phones: [], identifiers: [], about: '', security: tgSecurity, active: true, disappearing: 0, members: [] };
    const answer = (texts, counts, chosen) => texts.map((text, i) => ({ text, count: counts[i], mine: chosen.includes(i), recent: [] }));
    const results = (counts, total, chosen, closed) => ({ closed, totalVoters: total, answers: counts.map((voters, i) => ({ index: i, voters, chosen: chosen.includes(i) })) });
    const tgPoll = (id, question, texts, counts, total, chosen, { multiple = false, closed = false } = {}) => {
      netPolls[id] = { question, multiple, netResults: true, voters: total, endsAt: null, closedAt: null, canClose: false, options: answer(texts, counts, chosen), results: results(counts, total, chosen, closed) };
    };
    tgPoll('tg2', tr('Welches Thema beim nächsten Treffen?', 'Topic for the next meetup?'), de ? ['Coroutines im Detail', 'Compose Multiplatform', 'Kotlin 2.4 – was ist neu?'] : ['Coroutines deep dive', 'Compose Multiplatform', 'Kotlin 2.4 – what’s new?'], [9, 17, 12], 31, [1], { multiple: true });
    tgPoll('tg4', tr('Pizza oder Burger danach?', 'Pizza or burgers afterwards?'), ['Pizza 🍕', 'Burger 🍔'], [14, 9], 23, [0], { closed: true });
    msg(tgGroup, 'tg1', from('paul', { text: tr('Moin zusammen! Stimmt mal ab, worüber wir reden 👇', 'Hi all! Vote on what we should talk about 👇'), time: at(0, 8, 30) }));
    msg(tgGroup, 'tg2', from('paul', { kind: 7, text: netPolls.tg2.question, time: at(0, 8, 31) }));
    msg(tgGroup, 'tg3', from('nina', { kind: 1, viewOnce: { kind: 'photo', opened: false, ms: 0 }, time: at(0, 9, 2), forwardable: false, canStar: false }));
    msg(tgGroup, 'tg4', from('ben', { kind: 7, text: netPolls.tg4.question, time: at(0, 9, 20) }));
    chats.push({ ...group(tgGroup, chatInfo[tgGroup].title, { lastText: `${name('ben')}: 📊 ${netPolls.tg4.question}`, lastTime: at(0, 9, 20) }), avatarId: tgAvatar, network: 'telegram', netLabel: 'Telegram', netKind: 'group' });
  }
  // Nachrichteninfo: in der Gruppe nach Stand, im Einzelchat mit Weg (wie DesktopApi.info).
  const receipt = (slot, sent, o) => ({ key: key(slot), name: name(slot), avatarId: P[slot].avatarId, sent, delivered: null, read: null, opened: null, ...o });
  const infos = {
    h9: () => {
      const t0 = at(0, 9, 16);
      return {
        time: t0,
        sentAt: t0,
        edited: 0,
        group: true,
        receipts: [
          receipt('lena', t0, { delivered: t0 + min, read: t0 + 3 * min, route: { via: 'wifi', text: tr('über WLAN', 'over Wi-Fi') } }),
          receipt('sophie', t0, { delivered: t0 + min, read: t0 + 18 * min, route: { via: 'internet', text: tr('über das Internet', 'over the internet') } }),
          receipt('jonas', t0, { delivered: t0 + 2 * min, route: { via: 'relayed', stations: 2, last: 'bluetooth', text: tr('über andere Geräte weitergereicht (2 Stationen), zuletzt über Bluetooth', 'passed on by other devices (2 hops), last over Bluetooth') } }),
          receipt('mehmet', t0, { delivered: t0 + 6 * min }),
          receipt('clara', t0, {
            pending: { reason: 'offline', at: t0 + min, since: t0, expires: t0 + 14 * day, handedOn: true, text: tr(`${name('clara')} ist gerade nicht erreichbar`, `${name('clara')} can't be reached right now`) },
          }),
        ],
      };
    },
    l10: () => {
      const t0 = at(0, 9, 38);
      return { time: t0, sentAt: t0, edited: 0, group: false, receipts: [receipt('lena', t0, { delivered: t0 + 0.2 * min, read: t0 + min, route: { via: 'wifi', text: tr('über WLAN', 'over Wi-Fi') } })] };
    },
  };
  // Neuer Chat: Kontakte im Netz (Stufe 15/17) unter den MeshUp-Kontakten.
  const netTargets = [
    { id: waTom, title: name('tom'), subtitle: tr('+49 171 2345678', '+44 7700 900123'), avatarId: tomAvatar, group: false },
    { id: 'wa-new-1', title: tr('Oma Gerda', 'Grandma Rose'), subtitle: tr('+49 160 9876543', '+44 7700 900456'), avatarId: null, group: false },
    { id: 'wa-new-2', title: tr('Fahrradwerkstatt Kurz', 'Bike Repair Shop'), subtitle: tr('+49 89 1234567', '+44 20 7946 0000'), avatarId: null, group: false },
  ];
  // Ein zweites Netz mit vielen Kontakten: In „Neuer Chat“ gliedern dann Buchstaben die Liste (Chip „Matrix“ unten).
  const matrixTargets = [
    'Alina Berg', 'Arne Vogt', 'Bastian Kühn', 'Bea Lorenz', 'Carla Nowak', 'Chris Adler', 'Daria Engel', 'David Roth', 'Elif Kaya',
    'Emil Hartmann', 'Finn Wagner', 'Frieda Sommer', 'Gregor Lang', 'Hanna Busch', 'Ida Krüger', 'Jonas Peters', 'Klara Wolf',
    'Lena Brandt', 'Malte Jung', 'Nora Fischer', 'Ole Schmitt', 'Paula Graf', 'Quentin Herz', 'Rosa Maier', 'Sami Yilmaz',
    'Tara König', 'Uwe Seidel', 'Vera Klein', 'Wanda Frank', 'Yusuf Demir', 'Zoe Albrecht',
  ].map((title, i) => ({ id: `mx-${i}`, title, subtitle: `@${title.split(' ')[0].toLowerCase()}:matrix.org`, avatarId: null, group: false }));
  // Telegram (Stufe 42): die eigene Kontaktliste ist kurz, die Suche der Bridge findet mehr („Weitere Treffer in Telegram“).
  const tgTargets = [{ id: tgEva, title: 'Eva Lindner', subtitle: '@evalindner', avatarId: evaAvatar, group: false, newChat: false }];
  const tgHits = [
    { id: tgEva, title: 'Eva Lindner', subtitle: 'evalindner', avatarId: evaAvatar, newChat: false },
    { id: 'x:telegram:4711', title: 'Evelyn Brooks', subtitle: 'evelynb', avatarId: null, newChat: true },
    { id: 'x:telegram:4712', title: tr('Kevin Hartmann', 'Kevin Hart'), subtitle: 'kev_h', avatarId: null, newChat: true },
    { id: 'x:telegram:4713', title: 'Evento', subtitle: 'eventobot', avatarId: null, newChat: true, bot: true },
  ].map((x) => ({ group: false, broadcast: false, netLabel: 'Telegram', favorite: false, bot: false, ...x }));
  const privacy = { mode: 'except', except: [key('papa'), key('mehmet')], only: [], allowSave: true };
  // Verbundene Netze (Stufe 27): WhatsApp angemeldet, Signal und Telegram noch nicht.
  const bridge = 'bb'.repeat(32);
  const netLogins = {
    networks: [
      { bridge, bridgeName: tr('Meine Bridge', 'My bridge'), network: 'whatsapp', name: 'WhatsApp', online: true, flows: [{ id: 'qr', name: tr('QR-Code', 'QR code'), text: tr('Zum Scannen mit dem Handy', 'Scan it with your phone'), phoneOnly: false }], logins: [{ id: 'wa1', name: tr('+49 170 1112223', '+44 7700 900789'), status: 'connected', statusText: tr('Verbunden', 'Connected') }] },
      { bridge, bridgeName: tr('Meine Bridge', 'My bridge'), network: 'signal', name: 'Signal', online: true, flows: [{ id: 'qr', name: tr('QR-Code', 'QR code'), text: tr('Zum Scannen mit dem Handy', 'Scan it with your phone'), phoneOnly: false }], logins: [] },
      { bridge, bridgeName: tr('Meine Bridge', 'My bridge'), network: 'telegram', name: 'Telegram', online: true, flows: [{ id: 'phone', name: tr('Telefonnummer', 'Phone number'), text: tr('Der Code kommt in der Telegram-App', 'The code arrives in the Telegram app'), phoneOnly: false }], logins: [] },
    ],
    active: [],
  };
  /** Ereignisse ans Computer schicken (setzt shoot, sobald das Handy verbunden ist). */
  const events = { send: () => {} };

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
        return { chat: req.chat, messages: (messages[req.chat] || []).map((m) => (polls[m.id] ? { ...m, poll: pollJson(polls[m.id]) } : netPolls[m.id] ? { ...m, poll: netPolls[m.id] } : m)) };
      // Stufe 43: Ergebnis einer Netz-Umfrage nachfragen (DesktopNetPolls) – hier steht es schon fest.
      case 'pollResults':
        pollAsks.push(req);
        return { results: netPolls[req.message]?.results ?? null };
      // Threads (Stufe 36): Antworten des Threads, die Liste aller Threads eines Chats.
      case 'thread':
        return { chat: req.chat, root: req.root, rootMessage: (messages[req.chat] || []).find((m) => m.id === req.root) || null, messages: threadReplies[req.root] || [] };
      case 'threadMore':
        return { chat: req.chat, root: req.root, messages: [] };
      case 'threads':
        return {
          chat: req.chat,
          threads: (messages[req.chat] || []).filter((m) => m.threadInfo).map((m) => ({ root: m.id, rootMessage: m, ...m.threadInfo })).sort((a, b) => b.lastAt - a.lastAt),
        };
      case 'threadClose':
        return {};
      case 'send':
        sent.push(req);
        return {};
      // Ältere Nachrichten vor before (die neuesten limit davon) – auch für die Vorschau in der Chatliste (before in der Zukunft).
      case 'more':
        return { chat: req.chat, messages: (messages[req.chat] || []).filter((m) => m.time < (req.before ?? Infinity)).slice(-(req.limit || 80)) };
      // Chat anheften, stumm, Favorit, archivieren (Stufe 44): Stand übernehmen und die Liste schicken wie das Handy.
      case 'chatSet': {
        const c = chats.find((x) => x.id === req.chat);
        if (!c) throw new Error('Chat nicht gefunden');
        for (const k of ['pinned', 'muted', 'favorite', 'archived']) if (typeof req[k] === 'boolean') c[k] = req[k];
        sent.push(req);
        setTimeout(() => events.send({ t: 'event', e: 'chats', chats }), 50);
        return {};
      }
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
      case 'memberInfo': {
        // Wie DesktopApi.memberInfo (Stufe 26): Nina aus den Nachbarn ist kein Kontakt – Kontaktanfrage (Stufe 31).
        const slot = Object.keys(P).find((s) => key(s) === req.member);
        if (!slot) throw new Error('Nicht erlaubt');
        const found = chats.find((c) => c.peerKey === req.member && !c.network);
        return personInfo(slot, { request: !contactSlots.includes(slot), saved: contactSlots.includes(slot), chat: found?.id ?? null, disappearing: found ? 0 : null });
      }
      case 'contacts':
        return { contacts };
      case 'forwardTargets': {
        const q = String(req.query || '').toLowerCase();
        const hit = (x) => !q || x.title.toLowerCase().includes(q);
        return {
          sections: [
            { section: 'network', network: 'WhatsApp', targets: netTargets.filter(hit) },
            { section: 'network', network: 'Matrix', targets: matrixTargets.filter(hit) },
            { section: 'network', network: 'Telegram', targets: tgTargets.filter(hit) },
          ],
          loading: null,
        };
      }
      // Stufe 42: im Netz blockieren (wie DesktopApi.netBlock) – der neue Stand kommt wie vom Handy mit „chats“.
      case 'netBlock': {
        const c = chats.find((x) => x.id === req.chat);
        if (!c?.netCaps?.block) throw new Error('Nicht erlaubt');
        c.netBlocked = !!req.block;
        if (chatInfo[req.chat]) chatInfo[req.chat].netBlocked = !!req.block;
        sent.push(req);
        setTimeout(() => events.send({ t: 'event', e: 'chats', chats }), 50);
        return { blocked: !!req.block };
      }
      // Stufe 42: Suche im Netz (wie DesktopApi.netSearch) – ohne Text nur, wo sich suchen lässt.
      case 'netSearch': {
        const q = String(req.query || '').trim().toLowerCase();
        sent.push(req);
        const targets = q.length >= 2 ? tgHits.filter((x) => x.title.toLowerCase().includes(q) || x.subtitle.includes(q)) : [];
        return { query: q.length >= 2 ? q : '', networks: [{ network: 'telegram', label: 'Telegram', targets }] };
      }
      case 'netMemberCandidates':
        return { contacts: netTargets.filter((x) => !x.group).map((x) => ({ key: ghost(x.id), name: x.title, about: x.subtitle, avatarId: x.avatarId })), phone: true, byId: false };
      case 'info':
        if (infos[req.message]) return infos[req.message]();
        throw new Error('Nur auf dem Handy verfügbar');
      case 'storyPrivacy':
        return { ...privacy };
      // Leer, damit kein Hinweis „Nur auf dem Handy verfügbar“ im Bild steht.
      case 'stories':
        return { authors: [] };
      case 'liveMap':
        return { live: [] };
      case 'sosAlerts':
        return { alerts: [] };
      case 'netLogins':
        return netLogins;
      case 'netLoginStart': {
        const n = netLogins.networks.find((x) => x.network === req.network);
        netLogins.active = [{ bridge: req.bridge, network: req.network, name: n?.name, flow: req.flow, process: 'p1', error: null, step: null }];
        setTimeout(() => {
          const step = { type: 'user_input', step: 'phone', instructions: tr('Gib deine Telefonnummer ein, mit der du bei Telegram angemeldet bist.', 'Enter the phone number you use for Telegram.'), fields: [{ id: 'phone', type: 'phone_number', name: tr('Telefonnummer', 'Phone number'), hint: tr('mit Ländervorwahl, etwa +49 …', 'with country code, e.g. +44 …'), pattern: '\\+[0-9]{6,15}', optional: false }], phoneOnly: false };
          netLogins.active = [{ ...netLogins.active[0], step }];
          events.send({ t: 'event', e: 'netLogins', ...netLogins });
        }, 200);
        return {};
      }
      case 'netLoginClose':
        netLogins.active = [];
        setTimeout(() => events.send({ t: 'event', e: 'netLogins', ...netLogins }), 50);
        return {};
      case 'votes': {
        // Netz-Umfrage mit Zahlen über die Bridge (Stufe 43, DesktopNetPolls.details): count je Antwort, keine Wählenden.
        const np = netPolls[req.message];
        if (np) return { question: np.question, multiple: np.multiple, options: np.options.map((o) => ({ text: o.text, count: o.count, voters: [] })), endsAt: null, closedAt: null, canClose: false, netResults: true, results: np.results };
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
  return { paint, handler, maps, locations, events, sent, pollAsks, messages, chats: { lena, hiking, neighbors: 'neighbors', waTom, waGroup, bl, tgEva, tgGroup, ben, mehmet: key('mehmet') }, people: { nina: { key: key('nina'), name: name('nina'), avatarId: P.nina.avatarId } } };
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

async function shoot(lang, { out, dir, themes, scenes, width, height, scale, port, debugPort, api }) {
  const app = startElectron({ dir: path.join(dir, lang), port, debugPort, lang });
  let page = null;
  let phone = null;
  try {
    const link = parsePairing(await app.pairing);
    page = await Page.open(debugPort);
    await page.eval(PAINT_SOURCE);
    const extras = scenes.some((x) => EXTRA_SCENES.includes(x));
    const data = demo(lang, { extras, readMarks: scenes.includes('readmarks'), netPoll: scenes.includes('netpoll'), design: scenes.includes('design'), chatList: scenes.includes('chatlist') });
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
      features: { calls: 1, api: api ?? (extras ? API_LEVEL : 19), appVersion: 'dev' },
    });
    data.events.send = (m) => phone.send(m);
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
    /** Leiste rechts ganz nach unten – nur, wenn sie nicht ins Fenster passt. */
    const panelEnd = async (name) => {
      const more = await page.eval("(() => { const b = document.querySelector('#panel .panel-body'); if (!b || b.scrollHeight <= b.clientHeight + 4) return false; b.scrollTop = b.scrollHeight; return true; })()");
      if (!more) return;
      await sleep(400);
      await capture(name);
    };
    /** Chat öffnen, Leiste rechts mit der Info, Bilder geladen. */
    const openInfo = async (chat, ready = '#panel .info-hero h2') => {
      await page.eval(`closeFloating(); showSection('chats'); openChat(${JSON.stringify(chat)})`);
      await waitFor('Chat offen', () => page.eval(`S.open === ${JSON.stringify(chat)} && !!document.querySelector('.conv-who')`), 8000);
      await page.eval("openPanel('info')");
      await waitFor('Info', () => page.eval(`!!document.querySelector(${JSON.stringify(ready)})`), 8000);
      await settle();
    };
    /** Eine weitere Szene, falls gewünscht; danach alles zu (Leiste, Dialoge, Chat). */
    const shot = async (scene, theme, fn) => {
      if (!scenes.includes(scene)) return;
      await fn(`desktop-${scene}-${theme}-${lang}`, `desktop-${scene}-end-${theme}-${lang}`);
      await page.eval("closeFloating(); document.querySelectorAll('.overlay').forEach((o) => o.remove()); S.panel = null; closeChat(); showSection('chats')");
      await sleep(200);
    };
    /** Weitere Szenen (Infoseiten, Auswahl, Status-Datenschutz, Netze) – siehe Kopf der Datei. */
    const extraScenes = async (theme) => {
      await shot('contact', theme, async (name, end) => {
        await openInfo(data.chats.lena);
        await capture(name);
        await panelEnd(end);
      });
      await shot('members', theme, async (name, end) => {
        await openInfo(data.chats.neighbors);
        await page.eval("document.querySelector('#panel .member-search')?.scrollIntoView({ block: 'start' })");
        await sleep(300);
        await capture(name);
        await page.eval("(() => { const i = document.querySelector('#panel .member-search input'); i.value = 'an'; i.dispatchEvent(new Event('input')); })()");
        await sleep(300);
        await capture(end.replace('-end-', '-search-'));
        await page.eval("(() => { const i = document.querySelector('#panel .member-search input'); i.value = ''; i.dispatchEvent(new Event('input')); })()");
        await panelEnd(end);
      });
      await shot('member', theme, async (name, end) => {
        await page.eval(`closeFloating(); showSection('chats'); openChat(${JSON.stringify(data.chats.neighbors)})`);
        await waitFor('Chat offen', () => page.eval(`S.open === ${JSON.stringify(data.chats.neighbors)}`), 8000);
        await page.eval(`openMemberInfo(${JSON.stringify(data.chats.neighbors)}, ${JSON.stringify(data.people.nina)})`);
        await waitFor('Info zum Mitglied', () => page.eval("!!document.querySelector('#panel .member-info .info-pills')"), 8000);
        await settle();
        await capture(name);
        await panelEnd(end);
      });
      await shot('netinfo', theme, async (name, end) => {
        await openInfo(data.chats.waTom);
        await capture(name);
        await panelEnd(end);
      });
      await shot('netgroup', theme, async (name, end) => {
        await openInfo(data.chats.waGroup);
        await capture(name);
        await panelEnd(end);
      });
      await shot('netadd', theme, async (name) => {
        await openInfo(data.chats.waGroup);
        await page.eval("document.querySelector('#panel .member-row.add').click()");
        await waitFor('Auswahl', () => page.eval("!!document.querySelector('.dialog.pick .pick-row')"), 8000);
        await page.eval("document.querySelector('.dialog.pick .pick-row input').click()");
        await settle();
        await capture(name);
      });
      await shot('broadcastinfo', theme, async (name, end) => {
        await openInfo(data.chats.bl);
        await capture(name);
        await panelEnd(end);
      });
      await shot('msginfo', theme, async (name, end) => {
        await page.eval(`closeFloating(); showSection('chats'); openChat(${JSON.stringify(data.chats.hiking)})`);
        await waitFor('Chat offen', () => page.eval("S.msgs.some((m) => m.id === 'h9')"), 8000);
        await page.eval("openMessageInfo(S.msgs.find((m) => m.id === 'h9'))");
        await waitFor('Nachrichteninfo', () => page.eval("!!document.querySelector('#panel .msginfo-card')"), 8000);
        await settle();
        await capture(name);
        await panelEnd(end);
        await page.eval(`closeFloating(); openChat(${JSON.stringify(data.chats.lena)})`);
        await waitFor('Chat offen', () => page.eval("S.msgs.some((m) => m.id === 'l10')"), 8000);
        await page.eval("openMessageInfo(S.msgs.find((m) => m.id === 'l10'))");
        await waitFor('Nachrichteninfo', () => page.eval("!!document.querySelector('#panel .msginfo-status')"), 8000);
        await settle();
        await capture(name.replace('-msginfo-', '-msginfo1-'));
      });
      await shot('newchat', theme, async (name) => {
        await page.eval('showContacts()');
        await waitFor('Kontakte', () => page.eval("document.querySelectorAll('#contact-list .chat-row').length > 5"), 8000);
        await waitFor('Netz-Kontakte', () => page.eval('!!S.netTargets'), 8000);
        await settle();
        await capture(name);
        await page.eval("document.getElementById('contact-list').scrollTop = 1e6");
        await sleep(300);
        await capture(name.replace('-newchat-', '-newchat-end-'));
        // Chip „Matrix“ in der Leiste unten: nur dieses Netz, nach Anfangsbuchstaben gegliedert.
        await page.eval("[...document.querySelectorAll('#net-filter .net-chip')].find((b) => b.textContent === 'Matrix').click()");
        await sleep(300);
        await capture(name.replace('-newchat-', '-newchat-net-'));
      });
      await shot('newgroup', theme, async (name) => {
        await page.eval('newGroup()');
        await waitFor('Auswahl', () => page.eval("document.querySelectorAll('.dialog.pick .pick-row').length > 3"), 8000);
        await page.eval("document.querySelectorAll('.dialog.pick .pick-row input')[1].click(); document.querySelectorAll('.dialog.pick .pick-row input')[2].click()");
        await settle();
        await capture(name);
      });
      await shot('newbroadcast', theme, async (name) => {
        await page.eval('newBroadcast()');
        await waitFor('Auswahl', () => page.eval("document.querySelectorAll('.dialog.pick .pick-row').length > 3"), 8000);
        await page.eval("document.querySelectorAll('.dialog.pick .pick-row input')[0].click()");
        await settle();
        await capture(name);
      });
      await shot('storyprivacy', theme, async (name) => {
        await page.eval("showSection('status'); storyPrivacyDialog()");
        await waitFor('Status-Datenschutz', () => page.eval("!!document.querySelector('.dialog.sp-dialog')"), 8000);
        await settle();
        await capture(name);
        await page.eval("document.querySelectorAll('.sp-dialog .sp-row input')[2].click()");
        await waitFor('Auswahl', () => page.eval("document.querySelectorAll('.dialog.pick .pick-row').length > 3"), 8000);
        await settle();
        await capture(name.replace('-storyprivacy-', '-storyprivacy-pick-'));
      });
      await shot('thread', theme, async (name) => {
        // Zusammenfassung unter der Wurzel (Sophie: „7:30 am Parkplatz“) mit ungelesener Antwort.
        await page.eval(`closeFloating(); showSection('chats'); openChat(${JSON.stringify(data.chats.hiking)})`);
        await waitFor('Zusammenfassung', () => page.eval("!!document.querySelector('.thread-summary-row .thread-summary')"), 8000);
        await page.eval('scrollToBottom()');
        await settle();
        await capture(name.replace('-thread-', '-threadsummary-'));
        // Menü an einer Nachricht: „Im Thread antworten“ gleich unter „Antworten“.
        await page.eval("(() => { const b = document.querySelector('.msg[data-id=\"h9\"] .bubble').getBoundingClientRect(); openMessageMenu(msgById('h9'), null, { x: b.left + 40, y: b.top + 10 }); })()");
        await waitFor('Menü', () => page.eval("!!document.querySelector('.menu.with-icons')"), 3000);
        await sleep(300);
        await capture(name.replace('-thread-', '-threadmenu-'));
        await page.eval('closeFloating()');
        // Die Thread-Ansicht: Wurzel oben, „4 Antworten“, die Antworten mit echtem Zitat bzw. ohne (Rückfall).
        await page.eval("document.querySelector('.thread-summary-row[data-root=\"h10\"] .thread-summary').click()");
        await waitFor('Thread', () => page.eval("!!document.querySelector('.conversation.in-thread .thread-root') && document.querySelectorAll('.conversation.in-thread .msg').length >= 5"), 8000);
        await settle();
        await capture(name);
        // Senden im Thread: thread geht mit, dieselbe Eingabeleiste wie im Chat.
        await page.eval("(() => { const i = document.getElementById('input'); i.value = 'Test im Thread'; i.dispatchEvent(new Event('input')); send(); })()");
        await waitFor('send mit thread', () => data.sent.some((r) => r.thread === 'h10' && r.text === 'Test im Thread'), 5000);
        // Zurück in den Chat.
        await page.eval('closeThread()');
        await waitFor('Haupt-Timeline', () => page.eval("!document.querySelector('.conversation.in-thread') && !!document.querySelector('.thread-summary')"), 5000);
      });
      await shot('readmarks', theme, async (name) => {
        // Lesestand (Matrix-Gruppen): Bilder rechts unter der Nachricht, „+N“, ein Klick zeigt „Gelesen von N Personen“.
        await page.eval(`closeFloating(); showSection('chats'); openChat(${JSON.stringify(data.chats.hiking)})`);
        await waitFor('Lesestand', () => page.eval("document.querySelectorAll('.read-marks-row .read-marks').length === 2"), 8000);
        await page.eval('scrollToBottom()');
        await settle();
        await capture(name);
        const faces = await page.eval("[...document.querySelectorAll('.read-marks-row')].map((r) => [r.querySelectorAll('.avatar').length, r.querySelector('.rm-more')?.textContent || ''])");
        if (JSON.stringify(faces) !== JSON.stringify([[1, ''], [4, '+3']])) throw new Error(`Lesestand: ${JSON.stringify(faces)}`);
        await page.eval("[...document.querySelectorAll('.read-marks-row .read-marks')].pop().click()");
        await waitFor('Gelesen von', () => page.eval("document.querySelectorAll('.read-marks-pop .rm-item').length === 7"), 3000);
        await sleep(300);
        await capture(name.replace('-readmarks-', '-readmarks-pop-'));
        // Klick auf einen Leser: seine Info rechts (wie das Bild am Absender).
        const first = await page.eval("document.querySelector('.read-marks-pop .rm-item .rm-name').textContent");
        await page.eval("document.querySelector('.read-marks-pop .rm-item').click()");
        await waitFor('Info zum Leser', () => page.eval(`S.panel === 'member' && S.member?.name === ${JSON.stringify(first)} && !document.querySelector('.read-marks-pop:not(.leaving)')`), 5000);
        await settle();
        await capture(name.replace('-readmarks-', '-readmarks-info-'));
        await page.eval('closeFloating()');
      });
      await shot('netpoll', theme, async (name) => {
        // Stufe 43: Telegram-Umfragen mit Zahlen über die Bridge – „Anonym · N Stimmen“, „Beendet“, keine Profilbilder.
        await page.eval(`closeFloating(); showSection('chats'); openChat(${JSON.stringify(data.chats.tgGroup)})`);
        await waitFor('Umfragen', () => page.eval("document.querySelectorAll('.poll .poll-anon').length === 2 && !!document.querySelector('.view-once')"), 8000);
        await waitFor('pollResults', () => ['tg2', 'tg4'].every((id) => data.pollAsks.some((r) => r.message === id)), 5000);
        await page.eval('scrollToBottom()');
        await settle();
        await capture(name);
        const shown = await page.eval("[...document.querySelectorAll('.poll')].map((p) => [p.querySelector('.poll-anon').textContent, [...p.querySelectorAll('.poll-count')].map((c) => c.textContent).join('/'), p.querySelectorAll('.poll-voters').length, p.querySelector('.poll-hint').textContent])");
        if (shown.length !== 2 || shown[0][1] !== '9/17/12' || shown[1][1] !== '14/9' || shown.some((x) => x[2] !== 0)) throw new Error(`Umfragen: ${JSON.stringify(shown)}`);
        await page.eval("document.querySelector('.poll .poll-votes').click()");
        await waitFor('Abstimmungsdetails', () => page.eval("!!document.querySelector('.votes-dialog .votes-anon:not([hidden])') && document.querySelectorAll('.votes-dialog .votes-card').length === 3"), 5000);
        await sleep(300);
        await capture(name.replace('-netpoll-', '-netpoll-votes-'));
        const counts = await page.eval("[...document.querySelectorAll('.votes-dialog .votes-count')].map((c) => c.textContent)");
        if (!counts[1].startsWith('17')) throw new Error(`Details: ${JSON.stringify(counts)}`);
      });
      await shot('threads', theme, async (name) => {
        await page.eval(`closeFloating(); showSection('chats'); openChat(${JSON.stringify(data.chats.hiking)})`);
        await waitFor('Chat offen', () => page.eval(`S.open === ${JSON.stringify(data.chats.hiking)} && !!document.querySelector('.thread-summary')`), 8000);
        // Menü ⋮ im Chatkopf: „Threads“ mit der Zahl ungelesener Antworten.
        await waitFor('Liste der Threads', () => page.eval('Array.isArray(threadListNow())'), 8000);
        await page.eval("document.getElementById('conv-menu').click()");
        await waitFor('Menü', () => page.eval("!!document.querySelector('.menu.chat-menu .menu-count')"), 3000);
        await sleep(300);
        await capture(name.replace('-threads-', '-threadsmenu-'));
        await page.eval('closeFloating(); openThreadsPanel()');
        await waitFor('Threads', () => page.eval("document.querySelectorAll('#panel .thread-row').length >= 2"), 8000);
        await settle();
        await capture(name);
        await page.eval("[...document.querySelectorAll('#panel .seg-buttons button')][1].click()");
        await waitFor('Meine', () => page.eval("document.querySelectorAll('#panel .thread-row').length === 1"), 3000);
        await sleep(200);
        await capture(name.replace('-threads-', '-threads-mine-'));
        // Wie bei Element: Thread offen, die Liste daneben.
        await page.eval("[...document.querySelectorAll('#panel .seg-buttons button')][0].click()");
        await page.eval("document.querySelector('#panel .thread-row').click()");
        await waitFor('Thread', () => page.eval("!!document.querySelector('.conversation.in-thread .thread-root') && !!document.querySelector('#panel .thread-row.on')"), 8000);
        await settle();
        await capture(name.replace('-threads-', '-threads-open-'));
        await page.eval('closeThread()');
      });
      await shot('netblock', theme, async (name) => {
        // Menü ⋮ im Netz-Einzelchat: „Blockieren“ (WhatsApp – ohne Melden).
        await page.eval(`closeFloating(); showSection('chats'); openChat(${JSON.stringify(data.chats.waTom)})`);
        await waitFor('Chat offen', () => page.eval(`S.open === ${JSON.stringify(data.chats.waTom)} && !!document.getElementById('input')`), 8000);
        await page.eval("document.getElementById('conv-menu').click()");
        await waitFor('Menü', () => page.eval("[...document.querySelectorAll('.menu.chat-menu button')].some((b) => b.classList.contains('danger') && /blockieren|block/i.test(b.textContent))"), 3000);
        await settle();
        await capture(name.replace('-netblock-', '-netblock-menu-'));
        await page.eval('closeFloating()');
        // Telegram: Rückfrage mit „Auch melden“.
        await page.eval(`closeFloating(); openChat(${JSON.stringify(data.chats.tgEva)})`);
        await waitFor('Chat offen', () => page.eval(`S.open === ${JSON.stringify(data.chats.tgEva)} && !!document.getElementById('input')`), 8000);
        await page.eval('netBlockDialog(currentChat())');
        await waitFor('Rückfrage', () => page.eval("!!document.querySelector('.dialog .net-block-report input')"), 3000);
        await page.eval("document.querySelector('.dialog .net-block-report input').click()");
        await settle();
        await capture(name.replace('-netblock-', '-netblock-dialog-'));
        await page.eval("document.querySelector('.overlay .dialog .buttons button.danger').click()");
        await waitFor('netBlock gesendet', () => data.sent.some((r) => r.t === 'netBlock' && r.chat === data.chats.tgEva && r.block === true && r.reportSpam === true), 5000);
        // Blockiert: statt der Eingabe der Hinweis.
        await waitFor('Hinweis statt Eingabe', () => page.eval("!!document.querySelector('#composer .net-blocked-bar') && !document.getElementById('input')"), 5000);
        await settle();
        await capture(name);
        // Info: „… nicht mehr blockieren“.
        await page.eval("openPanel('info')");
        await waitFor('Info', () => page.eval("[...document.querySelectorAll('#panel .info-action.danger')].some((b) => /Eva/.test(b.textContent))"), 8000);
        await settle();
        await capture(name.replace('-netblock-', '-netblock-info-'));
        // Freigeben über den Hinweis: wieder die Eingabe.
        await page.eval("document.querySelector('#composer .net-blocked-bar').click()");
        await waitFor('Rückfrage freigeben', () => page.eval("!!document.querySelector('.overlay .dialog')"), 3000);
        await page.eval("[...document.querySelectorAll('.overlay .dialog .buttons button')].at(-1).click()");
        await waitFor('netBlock freigeben', () => data.sent.some((r) => r.t === 'netBlock' && r.chat === data.chats.tgEva && r.block === false), 5000);
        await waitFor('Eingabe wieder da', () => page.eval("!!document.getElementById('input') && !document.querySelector('#composer .net-blocked-bar')"), 5000);
      });
      await shot('netsearch', theme, async (name) => {
        await page.eval('showContacts()');
        await waitFor('Netze mit Suche', () => page.eval("[...document.querySelectorAll('#net-filter .net-chip')].some((b) => b.textContent === 'Telegram')"), 8000);
        await page.eval("[...document.querySelectorAll('#net-filter .net-chip')].find((b) => b.textContent === 'Telegram').click()");
        await page.eval("(() => { const i = document.querySelector('.side-head + .search input, label.search input'); i.value = 'ev'; i.dispatchEvent(new Event('input')); })()");
        await waitFor('Treffer der Suche', () => page.eval("document.querySelectorAll('#contact-list .chat-row').length >= 4 && [...document.querySelectorAll('#contact-list .list-label')].some((l) => /Telegram/.test(l.textContent))"), 8000);
        await waitFor('netSearch gesendet', () => data.sent.some((r) => r.t === 'netSearch' && r.query === 'ev'), 3000);
        // Eva steht schon als Kontakt darüber – unter „Weitere Treffer“ nicht noch einmal.
        const titles = await page.eval("[...document.querySelectorAll('#contact-list .chat-row .title')].map((x) => x.textContent)");
        if (titles.filter((x) => x === 'Eva Lindner').length !== 1) throw new Error(`Dubletten: ${JSON.stringify(titles)}`);
        await settle();
        await capture(name);
      });
      await shot('chatlist', theme, async (name) => {
        // Chatliste wie in der App (Stufe 44): „Archiviert“ oben, Chips mit Haken und Zahlen, Netz-Symbol am Bild, „schreibt …“.
        await page.eval(`closeFloating(); showSection('chats'); setChatFilter('all'); openChat(${JSON.stringify(data.chats.lena)})`);
        await waitFor('Liste mit Archiv', () => page.eval("!!document.querySelector('#chat-list .archived-entry') && !!document.querySelector('.chat-row .typing-dots') && document.querySelectorAll('.msg').length > 3"), 8000);
        await settle();
        await capture(name);
        // Menü zum Chat mit „Archivieren“, danach der Hinweis mit „Rückgängig“.
        const mehmet = JSON.stringify(data.chats.mehmet);
        await page.eval(`openChatListMenu(${mehmet}, { anchor: CL.rows.get(${mehmet}).querySelector('.row-menu') })`);
        await waitFor('Menü', () => page.eval("!!document.querySelector('.chat-list-menu [data-action=\"archiveChat\"]')"), 3000);
        await sleep(300);
        await capture(name.replace('-chatlist-', '-chatlist-menu-'));
        await page.eval("document.querySelector('.chat-list-menu [data-action=\"archiveChat\"]').click()");
        await waitFor('archiviert', () => data.sent.some((r) => r.t === 'chatSet' && r.chat === data.chats.mehmet && r.archived === true), 3000);
        await waitFor('Rückgängig', () => page.eval("!!document.querySelector('#toast:not([hidden]) .toast-action') && !CL.rows.get(" + mehmet + ")?.isConnected"), 3000);
        await sleep(400);
        await capture(name.replace('-chatlist-', '-chatlist-undo-'));
        await page.eval("document.querySelector('#toast .toast-action').click()");
        await waitFor('zurück', () => data.sent.some((r) => r.t === 'chatSet' && r.chat === data.chats.mehmet && r.archived === false), 3000);
        // Archiv-Ansicht.
        await page.eval('openArchive()');
        await waitFor('Archiv', () => page.eval("S.sideMode === 'archived' && document.querySelectorAll('#chat-list .chat-row').length >= 3"), 3000);
        await settle();
        await capture(name.replace('-chatlist-', '-chatlist-archive-'));
        await page.eval('leaveArchive()');
        // „+“ als Menü (Neuer Chat, Neue Gruppe, Neuer Broadcast).
        await page.eval("document.querySelector('.side-head .fab-btn').click()");
        await waitFor('Menü Neu', () => page.eval("!!document.querySelector('.menu.fab-menu')"), 3000);
        await sleep(300);
        await capture(name.replace('-chatlist-', '-chatlist-new-'));
        await page.eval('closeFloating()');
        // Vorschau am Profilbild (ohne Lesebestätigung, über „more“).
        await page.eval(`openPeek(${JSON.stringify(data.chats.hiking)}, CL.rows.get(${JSON.stringify(data.chats.hiking)}).querySelector('.avatar-wrap'))`);
        await waitFor('Vorschau', () => page.eval("document.querySelectorAll('.chat-peek .peek-msg').length > 3"), 5000);
        await settle();
        await capture(name.replace('-chatlist-', '-chatlist-peek-'));
        await page.eval('closeFloating()');
        // Filter „Ungelesen“ mit Haken und Zahl.
        await page.eval("setChatFilter('unread')");
        await settle();
        await capture(name.replace('-chatlist-', '-chatlist-unread-'));
        // Netz-Chip „WhatsApp“ mit seiner Zahl (gilt statt des Filters).
        await page.eval("setChatFilter('all', 'whatsapp')");
        await settle();
        await capture(name.replace('-chatlist-', '-chatlist-net-'));
        await page.eval("setChatFilter('all')");
        // „+“ neben dem Eingabefeld: Anhang-Menü wie die Leiste der App (runde farbige Knöpfe).
        await page.eval(`openChat(${JSON.stringify(data.chats.lena)}); openAttachMenu(document.querySelector('.compose-plus'))`);
        await waitFor('Anhang-Menü', () => page.eval("document.querySelectorAll('.menu.attach-menu .attach-dot').length >= 3"), 3000);
        await sleep(400);
        await capture(name.replace('-chatlist-', '-chatlist-attach-'));
        await page.eval('closeFloating()');
      });
      await shot('netlogin', theme, async (name) => {
        await page.eval("showSection('settings'); openSettingsPage('networks')");
        await waitFor('Verbundene Netze', () => page.eval("!!document.querySelector('.settings-list[data-page=\"networks\"] .set-heading')"), 8000);
        await settle();
        await capture(name);
        await page.eval("[...document.querySelectorAll('.settings-list[data-page=\"networks\"] button.set-row')].at(-1).click()");
        await waitFor('Anmeldung', () => page.eval("!!document.querySelector('.dialog.netlogin input')"), 8000);
        await settle();
        await capture(name.replace('-netlogin-', '-netlogin-dialog-'));
        await page.eval("document.querySelector('.dialog.netlogin > .buttons:last-child button').click()");
        await page.eval("openSettingsPage(null)");
      });
    };
    for (const theme of themes) {
      await page.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: theme }] });
      // Chat mit Chatliste: Hauptchat offen, ganz unten.
      await page.eval('closeFloating(); S.panel = null;');
      if (scenes.includes('chat')) {
        await page.eval(`openChat(${JSON.stringify(data.chats.lena)})`);
        await waitFor('Chat offen', () => page.eval("document.querySelectorAll('.msg').length > 5"));
        await settle();
        await capture(`desktop-chat-${theme}-${lang}`);
      }
      if (scenes.includes('group')) {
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
        if (extras) await panelEnd(`desktop-group-end-${theme}-${lang}`);
      }
      if (scenes.includes('design')) {
        // Chat-Design wie in der App: Gruppen, randlose Medien, Karten, Zitate mit Symbol, Reaktions-Chips, Tipp-Anzeige.
        await page.eval(`closeFloating(); S.panel = null; showSection('chats'); openChat(${JSON.stringify(data.chats.ben)})`);
        await waitFor('Chat offen', () => page.eval("!!document.querySelector('.msg[data-id=\"d13\"]') && !!document.querySelector('.typing-row')"), 8000);
        await settle();
        await page.eval('scrollToBottom()');
        await sleep(300);
        await capture(`desktop-design-${theme}-${lang}`);
        // Antworten auf die Sprachnachricht (Leiste im Feld) und Zeit einer Blase mitten in der Gruppe per Klick.
        await page.eval("startReply(S.msgs.find((m) => m.id === 'd12')); document.querySelector('.msg[data-id=\"d6\"] .bubble .text').click()");
        await waitFor('Zeit gezeigt', () => page.eval("document.querySelector('.msg[data-id=\"d6\"]').classList.contains('reveal') && !!document.querySelector('#composer .reply-bar')"), 3000);
        await page.eval("document.querySelector('.msg[data-id=\"d6\"]').scrollIntoView({ block: 'center' })");
        await sleep(400);
        await capture(`desktop-design-reply-${theme}-${lang}`);
        await page.eval('S.replyTo = null; renderComposer()');
        // Weiter oben lesen, unten kommt Neues: Zahl am Knopf „Nach unten“.
        await page.eval("document.getElementById('messages').scrollTop = 0");
        await sleep(400);
        const list = data.messages[data.chats.ben];
        list.push({ ...list.find((m) => m.id === 'd13'), id: 'd14', text: lang === 'de' ? 'Ach, und bring Wasser mit 💧' : 'Oh, and bring water 💧', reply: null, reactions: [], time: Date.now() });
        data.events.send({ t: 'event', e: 'messages', chat: data.chats.ben, messages: list });
        await waitFor('Zahl am Knopf', () => page.eval("!document.querySelector('#to-bottom .tb-badge').hidden"), 5000);
        await sleep(400);
        await capture(`desktop-design-new-${theme}-${lang}`);
        list.pop();
      }
      await page.eval('closeChat()');
      await extraScenes(theme);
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
        await giveFiles(page, [clip]);
        await page.eval(`(async () => { const [f] = TEST_FILES; openSendView({ items: [attachment(f)], status: true }); })()`);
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
    api: arg('api', null) == null ? null : Number(arg('api', null)),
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
