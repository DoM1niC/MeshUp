'use strict';

/**
 * Ende-zu-Ende-Test der Benachrichtigungen am Computer ohne echtes Handy. Startet MeshUp unsichtbar
 * mit MESHUP_NOTIFY_LOG (Benachrichtigungen landen als JSON-Zeilen in einer Datei statt auf dem
 * Bildschirm, ebenso das Schließen {t: 'close'} und der Zähler am Symbol {t: 'badge'} – das Dock des
 * Nutzers bleibt unberührt), koppelt ein simuliertes Handy (phone-sim.js) mit Chats mit und ohne
 * Profilbild und meldet neue Nachrichten. Geprüft wird: Titel und Text, das Profilbild des Absenders
 * bzw. der Gruppe – mittig quadratisch zugeschnitten, 128 × 128, rund mit durchsichtigen Ecken –, das
 * Symbol von MeshUp ohne Bild, stumme Chats ohne Benachrichtigung, dass ein Bild nur einmal geladen
 * wird und die Regeln aus renderer/notifyrules.js: kein Rückstau nach dem Verbinden (nur ganz frische
 * Nachrichten), je Nachricht genau eine Benachrichtigung, je Chat eine (die nächste ersetzt sie),
 * doppelte Ereignisse ohne zweite, am Handy gelesen schließt sie und setzt den Zähler zurück, keine
 * zum offenen Chat bei Fenster vorn. Dazu der Lese-Stand eigener Nachrichten: Eine eigene Bildnachricht
 * wird am Handy gelesen – der Haken unter dem Bild und in der Chatliste wird blau.
 *
 *   node tools/notify-e2e.js [--dir <Datenordner>] [--port 47525] [--debug-port 9383] [--keep] [--shots <Ordner>]
 *
 * --shots legt die runden Bilder und ein Bildschirmfoto mit dem blauen Haken als PNG ab.
 */
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const zlib = require('node:zlib');
const { spawn } = require('node:child_process');
const { KeyPair } = require('../src/main/noise');
const { connectPhone, parsePairing } = require('./phone-sim');

const ROOT = path.join(__dirname, '..');
const arg = (name, fallback) => {
  const i = process.argv.indexOf(`--${name}`);
  return i >= 0 ? process.argv[i + 1] : fallback;
};
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

const results = [];
function check(name, ok, detail = '') {
  results.push({ name, ok: !!ok, detail });
  console.log(`${ok ? '✔' : '✘'} ${name}${detail ? ` – ${detail}` : ''}`);
  return !!ok;
}

async function waitFor(what, fn, timeout = 8000, interval = 50) {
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

/** Seite der Oberfläche über das DevTools-Protokoll. */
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
    this.problems = [];
    ws.onmessage = (e) => {
      const m = JSON.parse(e.data);
      if (m.method === 'Runtime.consoleAPICalled' && (m.params.type === 'error' || m.params.type === 'warning')) {
        this.problems.push(`${m.params.type}: ${m.params.args.map((a) => a.value ?? a.description ?? '').join(' ')}`);
      } else if (m.method === 'Runtime.exceptionThrown') {
        this.problems.push(`exception: ${m.params.exceptionDetails.exception?.description || m.params.exceptionDetails.text}`);
      }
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

/** Kleines PNG ohne Abhängigkeiten: [pixel](x, y) → [r, g, b]. */
function png(width, height, pixel) {
  const raw = Buffer.alloc((width * 3 + 1) * height);
  for (let y = 0; y < height; y++) {
    raw[y * (width * 3 + 1)] = 0;
    for (let x = 0; x < width; x++) raw.set(pixel(x, y), y * (width * 3 + 1) + 1 + x * 3);
  }
  const chunk = (type, data) => {
    const head = Buffer.alloc(8);
    head.writeUInt32BE(data.length, 0);
    head.write(type, 4, 'ascii');
    const crc = Buffer.alloc(4);
    crc.writeUInt32BE(zlib.crc32(Buffer.concat([head.subarray(4), data])) >>> 0, 0);
    return Buffer.concat([head, data, crc]);
  };
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(width, 0);
  ihdr.writeUInt32BE(height, 4);
  ihdr.set([8, 2, 0, 0, 0], 8);
  return Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), chunk('IHDR', ihdr), chunk('IDAT', zlib.deflateSync(raw)), chunk('IEND', Buffer.alloc(0))]);
}

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(ROOT, 'build-test', 'meshup-notify-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47525));
  const debugPort = Number(arg('debug-port', 9383));
  const shots = arg('shots', null);
  if (shots) fs.mkdirSync(shots, { recursive: true });
  const notesFile = path.join(dir, 'notes.jsonl');
  fs.rmSync(notesFile, { force: true });
  const log = fs.createWriteStream(path.join(dir, 'electron.log'));
  const env = {
    ...process.env,
    MESHUP_HIDDEN: '1',
    MESHUP_NO_TRAY: '1',
    MESHUP_NO_UPDATE: '1',
    MESHUP_PRINT_PAIRING: '1',
    MESHUP_NOTIFY_LOG: notesFile,
    MESHUP_DATA_DIR: path.join(dir, 'data'),
    MESHUP_PORT: String(port),
  };
  delete env.ELECTRON_RUN_AS_NODE;
  const child = spawn(require('electron'), [ROOT, `--remote-debugging-port=${debugPort}`, '--lang=de'], { env, stdio: ['ignore', 'pipe', 'pipe'] });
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
  let page = null;
  let phone = null;
  try {
    const link = parsePairing(await pairing);
    // Querformat: links rot, Mitte grün, rechts blau – nach dem mittigen Zuschnitt bleibt nur Grün.
    const anna = png(160, 100, (x) => (x < 30 ? [220, 0, 0] : x >= 130 ? [0, 0, 220] : [0, 180, 0]));
    // Hochformat für die Gruppe: oben und unten schwarz, Mitte gelb.
    const garden = png(90, 150, (_x, y) => (y < 30 || y >= 120 ? [0, 0, 0] : [230, 200, 0]));
    const avatars = { 'anna.jpg': anna, 'garten.jpg': garden };
    const asked = [];
    const base = { lastKind: 0, lastOutgoing: false, lastStatus: 3, muted: false, pinned: false, favorite: false, online: false, status: null, typing: false };
    const now = Date.now();
    // Wie ein neueres Handy mit lastId (Kennung der letzten Nachricht). „Alt“ hat zwei ungelesene Nachrichten von vor
    // 20 Minuten – Rückstau, zu dem es beim Verbinden keine Benachrichtigung geben darf.
    let chats = [
      { ...base, id: 'aa11', title: 'Anna Berger', group: false, peerKey: 'a1'.repeat(32), avatarId: 'anna.jpg', lastText: 'Hallo!', lastTime: now - 60000, lastId: 'aa11-0', unread: 0 },
      { ...base, id: 'g1', title: 'Gartenfreunde', group: true, avatarId: 'garten.jpg', lastText: 'Tom: Morgen?', lastTime: now - 50000, lastId: 'g1-0', unread: 0 },
      { ...base, id: 'bb22', title: 'Ben', group: false, peerKey: 'b2'.repeat(32), avatarId: null, lastText: 'Ok', lastTime: now - 40000, lastId: 'bb22-0', unread: 0 },
      { ...base, id: 'cc33', title: 'Leise', group: false, peerKey: 'c3'.repeat(32), avatarId: 'anna.jpg', lastText: 'pst', lastTime: now - 30000, lastId: 'cc33-0', unread: 0, muted: true },
      { ...base, id: 'dd44', title: 'Alt', group: false, peerKey: 'd4'.repeat(32), avatarId: null, lastText: 'Von vorhin', lastTime: now - 20 * 60000, lastId: 'dd44-0', unread: 2 },
    ];
    // Verlauf von Ben: eine eigene Bildnachricht ohne Bildunterschrift (Zeit und Haken liegen auf dem Bild).
    const message = (fields) => ({ outgoing: false, sender: 'Ben', senderKey: 'b2'.repeat(32), kind: 0, text: null, status: 3, deleted: false, forwarded: false, system: false, image: null, voice: null, file: null, link: null, location: null, reply: null, reactions: [], ...fields });
    let benMessages = [message({ id: 'bb22-0', text: 'Ok', time: now - 40000 }), message({ id: 'img1', outgoing: true, sender: 'Du', senderKey: '', kind: 1, time: now - 30000, status: 2, image: { w: 160, h: 100 } })];
    const handler = (req) => {
      switch (req.t) {
        case 'profile':
          return { name: 'Ich', about: '', key: 'ab'.repeat(32), shortId: 'abcd1234', avatarId: null };
        case 'chats':
          return { chats };
        case 'open':
          return { chat: req.chat, messages: req.chat === 'bb22' ? benMessages : [], pins: [], canPin: false, scheduled: [], exactAlarms: true };
        case 'media':
          return { data: anna.toString('base64'), mime: 'image/png' };
        case 'avatar': {
          asked.push(req.avatarId);
          const bytes = avatars[req.avatarId];
          if (!bytes) throw new Error('Datei nicht gefunden');
          return { data: bytes.toString('base64'), mime: 'image/jpeg' };
        }
        case 'stories':
          return { stories: [] };
        case 'read':
        case 'close':
        case 'typing':
          return {};
        default:
          throw new Error('Nur auf dem Handy');
      }
    };
    const identity = KeyPair.generate();
    phone = await connectPhone({ address: `127.0.0.1:${port}`, desktopKey: link.key, identity, secret: link.secret, name: 'Simuliertes Handy', handler });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await waitFor('verbunden', () => page.eval('S.app?.connected === true'), 15000);
    await waitFor('Chatliste', () => page.eval('S.chats?.length === 5'));
    // Wie die App schickt das Handy nach dem Verbinden die Liste auch von sich aus.
    const send = () => phone.send({ t: 'event', e: 'chats', chats });
    send();
    await sleep(800);
    const entries = () => (fs.existsSync(notesFile) ? fs.readFileSync(notesFile, 'utf8').trim().split('\n').filter(Boolean).map((l) => JSON.parse(l)) : []);
    // Benachrichtigungen (ohne t), geschlossene und der zuletzt gesetzte Zähler am Symbol.
    const notes = () => entries().filter((e) => !e.t);
    const closes = () => entries().filter((e) => e.t === 'close');
    const badge = () => entries().filter((e) => e.t === 'badge').pop()?.count ?? null;
    check('Rückstau beim Verbinden: keine Benachrichtigung (zwei alte Ungelesene)', notes().length === 0, JSON.stringify(notes()));
    check('Zähler am Symbol: Ungelesene ohne stumme Chats', badge() === 2, String(badge()));

    // Ab hier sind die Zähler bekannt; neue ungelesene Nachrichten melden.
    let seq = 0;
    const bump = (id, text) => {
      chats = chats.map((c) => (c.id === id ? { ...c, unread: c.unread + 1, lastText: text, lastTime: Date.now(), lastId: `${id}-${++seq}` } : c));
    };
    const patch = (id, fields) => {
      chats = chats.map((c) => (c.id === id ? { ...c, ...fields } : c));
    };
    bump('aa11', 'Kommst du heute?');
    bump('g1', 'Tom: Grillen um 18 Uhr');
    bump('bb22', 'Bin da');
    bump('cc33', 'stumm');
    send();
    await waitFor('drei Benachrichtigungen', () => notes().length >= 3);
    await sleep(500);
    const first = notes();
    check('Drei Benachrichtigungen, die stumme nicht', first.length === 3 && !first.some((n) => n.chat === 'cc33'), first.map((n) => n.chat).join(', '));
    const byChat = Object.fromEntries(first.map((n) => [n.chat, n]));
    check('Titel und Text wie in der Chatliste', byChat.aa11?.title === 'Anna Berger' && byChat.aa11?.body === 'Kommst du heute?' && byChat.g1?.title === 'Gartenfreunde', JSON.stringify(byChat.aa11));
    check('Mit Profilbild: Absender und Gruppe, 128 × 128', byChat.aa11?.icon?.width === 128 && byChat.aa11?.icon?.height === 128 && byChat.g1?.icon?.width === 128, JSON.stringify([byChat.aa11?.icon, byChat.g1?.icon]));
    check('Ohne Profilbild: Symbol von MeshUp', byChat.bb22?.icon === 'app', JSON.stringify(byChat.bb22?.icon));
    check('Zähler zählt mit (stummer Chat nicht)', badge() === 5, String(badge()));

    // Die Bilder in der Oberfläche auswerten (Canvas): rund, mittig zugeschnitten.
    const inspect = (file) =>
      page.eval(`(async () => {
        const img = new Image();
        img.src = 'data:image/png;base64,${fs.readFileSync(file).toString('base64')}';
        await img.decode();
        const c = document.createElement('canvas');
        c.width = img.width;
        c.height = img.height;
        const g = c.getContext('2d');
        g.drawImage(img, 0, 0);
        const px = (x, y) => [...g.getImageData(x, y, 1, 1).data];
        return { w: img.width, h: img.height, corners: [px(0, 0), px(127, 0), px(0, 127), px(127, 127)], center: px(64, 64), left: px(3, 64), top: px(64, 3) };
      })()`);
    if (byChat.aa11?.icon?.file) {
      const a = await inspect(byChat.aa11.icon.file);
      check('Rund: Ecken durchsichtig, Mitte deckend', a.corners.every((p) => p[3] === 0) && a.center[3] === 255, JSON.stringify({ corners: a.corners.map((p) => p[3]), center: a.center }));
      check('Querformat mittig zugeschnitten: am Rand Grün statt Rot', a.left[3] > 200 && a.left[1] > 120 && a.left[0] < 60, JSON.stringify(a.left));
      if (shots) fs.copyFileSync(byChat.aa11.icon.file, path.join(shots, 'benachrichtigung-anna.png'));
    }
    if (byChat.g1?.icon?.file) {
      const g = await inspect(byChat.g1.icon.file);
      check('Hochformat mittig zugeschnitten: oben Gelb statt Schwarz', g.top[3] > 200 && g.top[0] > 150 && g.top[1] > 120, JSON.stringify(g.top));
      if (shots) fs.copyFileSync(byChat.g1.icon.file, path.join(shots, 'benachrichtigung-gruppe.png'));
    }

    // Zweite Nachricht von Anna: Bild aus dem Zwischenspeicher, keine neue Anfrage. (Die Oberfläche
    // holt die Profilbilder für die Chatliste selbst – darum zählen nur die Anfragen ab hier.) Je Chat eine
    // Benachrichtigung: Die erste wird geschlossen, die neue trägt die Zahl der Ungelesenen im Titel.
    const askedBefore = asked.length;
    bump('aa11', 'Hallo?');
    send();
    await waitFor('vierte Benachrichtigung', () => notes().length >= 4);
    const fourth = notes()[3];
    check('Nächste Nachricht wieder mit Profilbild', fourth.chat === 'aa11' && fourth.icon?.width === 128, JSON.stringify(fourth));
    check('Profilbild beim zweiten Mal aus dem Zwischenspeicher', asked.length === askedBefore && asked.includes('anna.jpg') && asked.includes('garten.jpg'), JSON.stringify(asked));
    const order = entries()
      .filter((e) => e.chat === 'aa11')
      .map((e) => e.t || 'show');
    check('Je Chat eine: die vorige wird ersetzt (geschlossen), Zahl im Titel', order.join(',') === 'show,close,show' && fourth.title === 'Anna Berger (2)' && fourth.body === 'Hallo?', `${order.join(',')} · ${fourth.title}`);

    // Doppeltes Ereignis: dieselbe Liste noch zweimal, dann eine mit höherer Zahl, aber derselben letzten Nachricht.
    send();
    send();
    patch('aa11', { unread: 3 });
    send();
    await sleep(800);
    check('Doppeltes Ereignis: keine zweite Benachrichtigung', notes().length === 4, notes().map((n) => n.chat).join(', '));

    // Stummer Chat: auch weitere Nachrichten ohne Benachrichtigung.
    bump('cc33', 'noch leiser');
    send();
    await sleep(600);
    check('Stummer Chat: keine Benachrichtigung', !notes().some((n) => n.chat === 'cc33'), notes().map((n) => n.chat).join(', '));

    // Am Handy gelesen: Benachrichtigung schließen, Zähler zurück.
    patch('aa11', { unread: 0 });
    send();
    await waitFor('Anna geschlossen', () => closes().filter((c) => c.chat === 'aa11').length >= 2);
    await sleep(300);
    check('Am Handy gelesen: Benachrichtigung des Chats geschlossen, die anderen nicht', closes().filter((c) => c.chat === 'aa11').length === 2 && closes().length === 2, JSON.stringify(closes()));
    check('Zähler ohne den gelesenen Chat', badge() === 4, String(badge()));
    for (const id of ['g1', 'bb22', 'dd44']) patch(id, { unread: 0 });
    send();
    await waitFor('alle geschlossen', () => closes().length >= 4);
    await sleep(300);
    check('Alles am Handy gelesen: alle geschlossen, Zähler 0', closes().length === 4 && badge() === 0, `${closes().map((c) => c.chat).join(', ')} · Zähler ${badge()}`);
    // Verspätete Liste mit dem alten Stand: die gelesene Nachricht nicht wieder melden.
    patch('g1', { unread: 1 });
    send();
    patch('g1', { unread: 0 });
    send();
    await sleep(600);
    check('Verspätete Liste: gelesene Nachricht nicht wieder gemeldet', notes().length === 4, notes().map((n) => n.chat).join(', '));

    // Chat offen und Fenster vorn: keine Benachrichtigung (den Fokus stellt der Test nach – das Fenster ist unsichtbar).
    await page.eval("S.focused = true; openChat('bb22'); true");
    await waitFor('Ben offen', () => page.eval(`!!document.querySelector('.msg[data-id="img1"]')`));
    bump('bb22', 'Siehst du das?');
    send();
    await sleep(800);
    check('Offener Chat bei Fenster vorn: keine Benachrichtigung', notes().length === 4, notes().map((n) => n.chat).join(', '));
    await page.eval('S.focused = false; true');
    patch('bb22', { unread: 0 });
    send();

    // ------------------------------------------------------------ Lese-Stand eigener Nachrichten
    const tick = () =>
      page.eval(`(() => {
        const t = document.querySelector('.msg[data-id="img1"] .meta-below .meta .tick');
        const row = [...document.querySelectorAll('.chat-row')].find((r) => r.textContent.includes('Ben'));
        const lt = row?.querySelector('.preview .tick');
        const info = (el) => (el ? { read: el.classList.contains('read'), color: getComputedStyle(el).color, w: el.getBoundingClientRect().width } : null);
        return t ? { ...info(t), list: info(lt) } : null;
      })()`);
    const blue = (c) => {
      const m = /rgba?\((\d+), (\d+), (\d+)/.exec(c || '');
      return !!m && Number(m[3]) > 150 && Number(m[3]) > Number(m[1]) + 60;
    };
    const before = await tick();
    check('Eigenes Bild zugestellt: Haken unter dem Bild noch nicht blau', before && !before.read && !blue(before.color), JSON.stringify(before));
    // Ben sieht das Bild: Das Handy schickt den neuen Stand (Ereignis „messages“ des offenen Chats und die Chatliste).
    benMessages = benMessages.map((m) => (m.id === 'img1' ? { ...m, status: 3 } : m));
    phone.send({ t: 'event', e: 'messages', chat: 'bb22', messages: benMessages, pins: [], canPin: false, scheduled: [], exactAlarms: true });
    patch('bb22', { lastOutgoing: true, lastStatus: 3, lastKind: 1, lastText: '📷 Foto', lastId: 'img1', lastTime: Date.now() });
    send();
    const after = await waitFor('Haken gelesen', async () => {
      const r = await tick();
      return r?.read && r.list?.read ? r : null;
    });
    check('Am Handy gelesen: Haken unter dem Bild blau', after.read && blue(after.color), JSON.stringify(after));
    check('Chatliste: Haken der eigenen letzten Nachricht blau', after.list?.read && blue(after.list.color) && after.list.w <= 20, JSON.stringify(after.list));
    if (shots) {
      const shot = await page.send('Page.captureScreenshot', { format: 'png' });
      fs.writeFileSync(path.join(shots, 'haken-gelesen.png'), Buffer.from(shot.data, 'base64'));
    }
    await page.eval('closeChat(); true');

    // ------------------------------------------------------------ Neu verbinden: Rückstau
    const shownBefore = notes().length;
    phone.close();
    await waitFor('getrennt', () => page.eval('S.app?.connected === false'), 15000);
    // Inzwischen auf dem Handy: in „Alt“ eine Nachricht von vor 3 Minuten, ein neuer Chat mit einer von vor
    // 10 Minuten – beides Rückstau, längst auf dem Handy gemeldet. Bei den Gartenfreunden eine von eben.
    const reconnectAt = Date.now();
    patch('dd44', { unread: 1, lastText: 'Noch da?', lastTime: reconnectAt - 3 * 60000, lastId: 'dd44-spaet' });
    chats = [...chats, { ...base, id: 'ee55', title: 'Neu', group: false, peerKey: 'e5'.repeat(32), avatarId: null, lastText: 'Hallo von früher', lastTime: reconnectAt - 10 * 60000, lastId: 'ee55-1', unread: 1 }];
    bump('g1', 'Tom: Bin gleich da');
    phone = await connectPhone({ address: `127.0.0.1:${port}`, desktopKey: link.key, identity, secret: null, name: 'Simuliertes Handy', handler });
    await waitFor('wieder verbunden', () => page.eval('S.app?.connected === true'), 15000);
    send();
    await waitFor('Chatliste nach dem Verbinden', () => page.eval('S.chats?.length === 6'));
    await sleep(1000);
    const backlog = notes().slice(shownBefore);
    check('Rückstau nach dem Wiederverbinden: nur die frische Nachricht', backlog.length === 1 && backlog[0].chat === 'g1', backlog.map((n) => n.chat).join(', '));
    check('Zähler nach dem Wiederverbinden', badge() === 3, String(badge()));
    // Danach wieder live: Die nächste Nachricht in „Alt“ wird gemeldet.
    bump('dd44', 'Hallo?');
    send();
    await waitFor('Alt gemeldet', () => notes().length >= shownBefore + 2);
    check('Nach dem Rückstau: neue Nachricht wieder gemeldet', notes().pop().chat === 'dd44', JSON.stringify(notes().pop()));

    // ------------------------------------------------------------ Verbindung ersetzt
    // Das Handy verbindet neu, bevor der Computer das Ende der alten Verbindung bemerkt (anderes Netz). Die neue
    // Sitzung kennt den offenen Chat nicht – die Oberfläche lädt neu, sonst kämen dessen Haken nie mehr an.
    await page.eval("openChat('bb22'); true");
    await waitFor('Ben wieder offen', () => page.eval(`!!document.querySelector('.msg[data-id="img1"]')`));
    const askedNew = [];
    const requests = [];
    const recording = (req) => {
      askedNew.push(req.t);
      requests.push(req);
      return handler(req);
    };
    phone = await connectPhone({ address: `127.0.0.1:${port}`, desktopKey: link.key, identity, secret: null, name: 'Simuliertes Handy', handler: recording });
    await waitFor('offener Chat über die neue Verbindung geladen', () => askedNew.includes('open') && askedNew.includes('chats'), 10000).catch(() => null);
    check('Ersetzte Verbindung: Chatliste und offener Chat neu geladen', askedNew.includes('open') && askedNew.includes('chats'), askedNew.join(', '));
    // Fenster nicht vorn: Das Handy öffnet den Chat wieder, ohne ihn als gelesen zu markieren (read: false).
    const reopened = requests.find((r) => r.t === 'open');
    check('Wieder geöffnet ohne Fokus: open mit read: false, kein read', reopened?.read === false && !askedNew.includes('read'), JSON.stringify(reopened));

    // ------------------------------------------------------------ Neu verbunden, Fenster verborgen
    // Im Infobereich bzw. minimiert: Der offene Chat wird erst beim Sichtbarwerden wieder geöffnet – sonst setzte das
    // Handy blaue Haken und nähme die Benachrichtigung weg, ohne dass jemand hinsieht.
    await page.eval(`(() => {
      Object.defineProperty(document, 'visibilityState', { configurable: true, get: () => window.__testHidden ? 'hidden' : 'visible' });
      window.__testHidden = true;
      document.dispatchEvent(new Event('visibilitychange'));
      return true;
    })()`);
    patch('bb22', { unread: 1, lastText: 'Bist du da?', lastTime: Date.now(), lastId: 'bb22-hidden' });
    askedNew.length = 0;
    requests.length = 0;
    phone = await connectPhone({ address: `127.0.0.1:${port}`, desktopKey: link.key, identity, secret: null, name: 'Simuliertes Handy', handler: recording });
    await waitFor('Chatliste nach dem Verbinden im Hintergrund', () => askedNew.includes('chats'), 10000).catch(() => null);
    await sleep(1500);
    check('Verborgen neu verbunden: offener Chat nicht geöffnet, nicht gelesen', !askedNew.includes('open') && !askedNew.includes('read'), askedNew.join(', '));
    await page.eval(`(() => { window.__testHidden = false; document.dispatchEvent(new Event('visibilitychange')); return true; })()`);
    await waitFor('Chat beim Sichtbarwerden geöffnet', () => askedNew.includes('open'), 5000).catch(() => null);
    const shown = requests.find((r) => r.t === 'open');
    check('Sichtbar geworden: Chat wieder geöffnet mit read: false (Fenster nicht vorn)', shown?.chat === 'bb22' && shown.read === false && !askedNew.includes('read'), JSON.stringify(shown));
    await page.eval('delete document.visibilityState; delete window.__testHidden; true');

    // ------------------------------------------------------------ Was das Handy selbst schickt, nicht doppelt anfragen
    // Wie die App: gleich nach dem Verbinden Chatliste und Notrufe als Ereignis (DesktopBridge.run) – die Oberfläche fragt
    // sie dann nicht noch einmal an; was ausbleibt (Anrufliste, Live-Standorte), fragt sie nach kurzem Warten.
    askedNew.length = 0;
    phone = await connectPhone({ address: `127.0.0.1:${port}`, desktopKey: link.key, identity, secret: null, name: 'Simuliertes Handy', handler: recording });
    phone.send({ t: 'event', e: 'chats', chats });
    phone.send({ t: 'event', e: 'sos', alerts: [] });
    await waitFor('Profil nach dem Verbinden', () => askedNew.includes('profile'), 10000).catch(() => null);
    await sleep(3500);
    check('Neu verbunden: Chatliste und Notrufe nicht doppelt angefragt (kamen als Ereignis)', !askedNew.includes('chats') && !askedNew.includes('sosAlerts'), askedNew.join(', '));
    check('… was nicht kam, nach kurzem Warten je einmal', askedNew.filter((t) => t === 'liveMap').length === 1 && askedNew.filter((t) => t === 'netLogins').length === 1, askedNew.join(', '));

    // ------------------------------------------------------------ Im Hintergrund nur Zustand und Benachrichtigungen
    await waitFor('Ben offen', () => page.eval(`S.open === 'bb22' && !!document.querySelector('.msg[data-id="img1"]')`), 10000);
    await page.eval(`(() => {
      Object.defineProperty(document, 'visibilityState', { configurable: true, get: () => window.__testHidden ? 'hidden' : 'visible' });
      BG.closeMs = 500;
      window.__testHidden = true;
      document.dispatchEvent(new Event('visibilitychange'));
      return true;
    })()`);
    askedNew.length = 0;
    requests.length = 0;
    const preview = () => page.eval(`document.querySelector('.chat-row[data-chat="aa11"] .preview')?.textContent || ''`);
    const shownBefore2 = notes().length;
    const previewBefore = await preview();
    bump('aa11', 'Im Hintergrund angekommen');
    send();
    await waitFor('Benachrichtigung im Hintergrund', () => notes().length > shownBefore2, 5000).catch(() => null);
    check('Verborgen: Benachrichtigung kommt trotzdem', notes().length > shownBefore2, JSON.stringify(notes().pop()));
    check('Verborgen: Chatliste wird nicht neu gezeichnet', (await preview()) === previewBefore, `${previewBefore} → ${await preview()}`);
    await sleep(1200);
    check('Nach der Weile im Hintergrund: offener Chat am Handy geschlossen (close)', askedNew.includes('close'), askedNew.join(', '));
    await page.eval(`(() => { window.__testHidden = false; document.dispatchEvent(new Event('visibilitychange')); return true; })()`);
    await waitFor('Chatliste nachgezogen', async () => (await preview()).includes('Im Hintergrund angekommen'), 3000).catch(() => null);
    check('Sichtbar: Chatliste nachgezogen', (await preview()).includes('Im Hintergrund angekommen'), await preview());
    await waitFor('wieder geöffnet', () => askedNew.includes('open'), 5000).catch(() => null);
    const back = requests.find((r) => r.t === 'open');
    check('Sichtbar: Chat am Handy wieder geöffnet, nicht als gelesen (Fenster nicht vorn)', back?.chat === 'bb22' && back.read === false && !askedNew.includes('read'), JSON.stringify(back));
    await page.eval('delete document.visibilityState; delete window.__testHidden; BG.closeMs = 60000; true');

    // ------------------------------------------------------------ Teil-Updates (Stufe 28)
    // Nur der geänderte Chat samt Reihenfolge: die anderen Zeilen bleiben, wie sie sind.
    await page.eval(`document.querySelector('.chat-row[data-chat="g1"]').__mark = 1; true`);
    const leise = chats.find((c) => c.id === 'cc33');
    const order28 = ['cc33', ...chats.filter((c) => c.id !== 'cc33').map((c) => c.id)];
    phone.send({ t: 'event', e: 'chats', partial: true, chats: [{ ...leise, lastText: 'Teil-Update', lastTime: Date.now() }], order: order28 });
    const partialList = await waitFor('Teil-Update der Chatliste', () =>
      page.eval(`(() => { const rows = [...document.querySelectorAll('#chat-list .chat-row')].map((r) => r.dataset.chat); const leise = document.querySelector('.chat-row[data-chat="cc33"] .preview')?.textContent; return leise === 'Teil-Update' ? { rows, same: document.querySelector('.chat-row[data-chat="g1"]').__mark === 1, n: S.chats.length } : null; })()`),
    );
    check('Teil-Update „chats“: geänderter Chat oben, die anderen unverändert', partialList.rows[0] === 'cc33' && partialList.same && partialList.n === chats.length, JSON.stringify(partialList));
    // Verlauf: nur der Haken einer Nachricht, eine neue, eine gelöschte.
    const before28 = await page.eval(`S.msgs.map((m) => m.id).join(',')`);
    phone.send({ t: 'event', e: 'messages', chat: 'bb22', partial: true, messages: [{ ...benMessages[0], reactions: [{ emoji: '👍', count: 1, mine: false }] }, { ...benMessages[0], id: 'neu28', text: 'Neu per Teil-Update', time: Date.now() }], removed: ['img1'], pins: [], canPin: false, scheduled: [], exactAlarms: true });
    const after28 = await waitFor('Teil-Update des Verlaufs', () =>
      page.eval(`(() => { const ids = S.msgs.map((m) => m.id); return document.querySelector('.msg[data-id="neu28"]') && !document.querySelector('.msg[data-id="img1"]') ? { ids, reaction: !!document.querySelector('.msg[data-id="bb22-0"] .reactions') } : null; })()`),
    );
    check('Teil-Update „messages“: geändert, neu unten, gelöscht weg', after28.ids.join(',') === 'bb22-0,neu28' && after28.reaction, `${before28} → ${after28.ids.join(',')}`);
    // Passt ein Teil-Update nicht zum Stand (unbekannter Chat in order): die ganze Liste anfragen.
    askedNew.length = 0;
    phone.send({ t: 'event', e: 'chats', partial: true, chats: [], order: ['unbekannt', ...order28] });
    await waitFor('ganze Liste angefragt', () => askedNew.includes('chats'), 5000).catch(() => null);
    check('Teil-Update passt nicht: ganze Chatliste angefragt', askedNew.includes('chats'), askedNew.join(', '));
    // Die Chatliste läuft hier absichtlich ohne passenden Verlauf weiter – die Selbstheilung (timelinesync.js) meldet das.
    const problems = page.problems.filter((p) => !p.startsWith('warning: Verlauf hinkt der Chatliste hinterher'));
    check('Keine Fehler in der Oberfläche', problems.length === 0, problems.slice(0, 3).join(' | '));
  } catch (e) {
    check('Ablauf ohne Ausnahme', false, e.message);
  } finally {
    page?.close();
    phone?.close?.();
    child.kill();
    await Promise.race([exited, sleep(5000)]);
    if (!arg('dir', null) && !process.argv.includes('--keep')) fs.rmSync(dir, { recursive: true, force: true });
  }
  const failed = results.filter((r) => !r.ok).length;
  console.log(`\n${results.length - failed}/${results.length} Prüfungen bestanden`);
  process.exitCode = failed ? 1 : 0;
}

main();
