'use strict';

/**
 * Ende-zu-Ende-Test der Benachrichtigungen am Computer ohne echtes Handy. Startet MeshUp unsichtbar
 * mit MESHUP_NOTIFY_LOG (Benachrichtigungen landen als JSON-Zeilen in einer Datei statt auf dem
 * Bildschirm), koppelt ein simuliertes Handy (phone-sim.js) mit Chats mit und ohne Profilbild und
 * meldet neue Nachrichten. Geprüft wird: Titel und Text, das Profilbild des Absenders bzw. der
 * Gruppe – mittig quadratisch zugeschnitten, 128 × 128, rund mit durchsichtigen Ecken –, das Symbol
 * von MeshUp ohne Bild, stumme Chats ohne Benachrichtigung und dass ein Bild nur einmal geladen wird.
 *
 *   node tools/notify-e2e.js [--dir <Datenordner>] [--port 47525] [--debug-port 9383] [--keep] [--shots <Ordner>]
 *
 * --shots legt die runden Bilder als PNG ab.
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
    let chats = [
      { ...base, id: 'aa11', title: 'Anna Berger', group: false, peerKey: 'a1'.repeat(32), avatarId: 'anna.jpg', lastText: 'Hallo!', lastTime: now - 60000, unread: 0 },
      { ...base, id: 'g1', title: 'Gartenfreunde', group: true, avatarId: 'garten.jpg', lastText: 'Tom: Morgen?', lastTime: now - 50000, unread: 0 },
      { ...base, id: 'bb22', title: 'Ben', group: false, peerKey: 'b2'.repeat(32), avatarId: null, lastText: 'Ok', lastTime: now - 40000, unread: 0 },
      { ...base, id: 'cc33', title: 'Leise', group: false, peerKey: 'c3'.repeat(32), avatarId: 'anna.jpg', lastText: 'pst', lastTime: now - 30000, unread: 0, muted: true },
    ];
    const handler = (req) => {
      switch (req.t) {
        case 'profile':
          return { name: 'Ich', about: '', key: 'ab'.repeat(32), shortId: 'abcd1234', avatarId: null };
        case 'chats':
          return { chats };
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
    phone = await connectPhone({ address: `127.0.0.1:${port}`, desktopKey: link.key, identity: KeyPair.generate(), secret: link.secret, name: 'Simuliertes Handy', handler });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await waitFor('verbunden', () => page.eval('S.app?.connected === true'), 15000);
    await waitFor('Chatliste', () => page.eval('S.chats?.length === 4'));
    // Ab hier sind die Zähler bekannt; neue ungelesene Nachrichten melden.
    const notes = () => (fs.existsSync(notesFile) ? fs.readFileSync(notesFile, 'utf8').trim().split('\n').filter(Boolean).map((l) => JSON.parse(l)) : []);
    const bump = (id, text) => {
      chats = chats.map((c) => (c.id === id ? { ...c, unread: c.unread + 1, lastText: text, lastTime: Date.now() } : c));
    };
    bump('aa11', 'Kommst du heute?');
    bump('g1', 'Tom: Grillen um 18 Uhr');
    bump('bb22', 'Bin da');
    bump('cc33', 'stumm');
    phone.send({ t: 'event', e: 'chats', chats });
    await waitFor('drei Benachrichtigungen', () => notes().length >= 3);
    await sleep(500);
    const first = notes();
    check('Drei Benachrichtigungen, die stumme nicht', first.length === 3 && !first.some((n) => n.chat === 'cc33'), first.map((n) => n.chat).join(', '));
    const byChat = Object.fromEntries(first.map((n) => [n.chat, n]));
    check('Titel und Text wie in der Chatliste', byChat.aa11?.title === 'Anna Berger' && byChat.aa11?.body === 'Kommst du heute?' && byChat.g1?.title === 'Gartenfreunde', JSON.stringify(byChat.aa11));
    check('Mit Profilbild: Absender und Gruppe, 128 × 128', byChat.aa11?.icon?.width === 128 && byChat.aa11?.icon?.height === 128 && byChat.g1?.icon?.width === 128, JSON.stringify([byChat.aa11?.icon, byChat.g1?.icon]));
    check('Ohne Profilbild: Symbol von MeshUp', byChat.bb22?.icon === 'app', JSON.stringify(byChat.bb22?.icon));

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
    // holt die Profilbilder für die Chatliste selbst – darum zählen nur die Anfragen ab hier.)
    const askedBefore = asked.length;
    bump('aa11', 'Hallo?');
    phone.send({ t: 'event', e: 'chats', chats });
    await waitFor('vierte Benachrichtigung', () => notes().length >= 4);
    const fourth = notes()[3];
    check('Nächste Nachricht wieder mit Profilbild', fourth.chat === 'aa11' && fourth.icon?.width === 128, JSON.stringify(fourth));
    check('Profilbild beim zweiten Mal aus dem Zwischenspeicher', asked.length === askedBefore && asked.includes('anna.jpg') && asked.includes('garten.jpg'), JSON.stringify(asked));
    check('Keine Fehler in der Oberfläche', page.problems.length === 0, page.problems.slice(0, 3).join(' | '));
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
