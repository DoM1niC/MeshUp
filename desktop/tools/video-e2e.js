'use strict';

/**
 * Ende-zu-Ende-Test der Videos im Chat ohne echtes Handy. Startet MeshUp unsichtbar und koppelt ein
 * simuliertes Handy (phone-sim.js) mit einem Chat voller Videos (mit ffmpeg erzeugt, H.264 + AAC):
 * eingehend, eigenes hochkant mit Bildunterschrift, weitergeleitet, als Zitat in einer Antwort, als
 * Antwort, im Album, GIF-artig ohne Ton, eins, das erst aufs Handy muss, und zwei große, die langsam
 * in Stücken kommen. Geprüft wird über das DevTools-Protokoll und an der Leitung:
 *
 *  - Abspielen in der Blase (currentTime steigt, Größe der Blase bleibt), Spulen per Leiste und
 *    Tastatur, Leertaste, Ton aus, nur ein Video zugleich, Weiterlaufen beim Neuzeichnen der Liste,
 *    Anhalten beim Wegscrollen,
 *  - Vollbild: Übergabe an die Vollbildansicht an derselben Stelle (dasselbe Element), echtes
 *    Vollbild (angefragt), Escape erst raus aus dem Vollbild, dann zurück in die Blase,
 *  - Laden in Stücken: spielt, bevor alles da ist, mit Fortschritt; Spulen ans Ende während des
 *    Ladens; danach liegt die Datei im Zwischenspeicher; Abbrechen räumt auf,
 *  - GIF-artige: stumm in Schleife, beim nächsten Mal von selbst; Album → Vollbildansicht mit Spieler;
 *    nicht auf dem Handy → lädt dort und spielt; Zitat mit Vorschaubild,
 *  - der Knopf „Nach unten“ verdeckt nichts (Antwort- und Bearbeiten-Leiste mit ✕, Sendekarte, geplante
 *    Nachrichten, Pin-Leiste),
 *  - meldet das Handy file.audio, läuft ein Video ohne Ton gleich als GIF (Chat „Mia“).
 *
 *   node tools/video-e2e.js [--shots <Ordner>] [--dir <Arbeitsordner>] [--keep] [--port 47555] [--debug-port 9413]
 *
 * Videos und Datenordner liegen unter desktop/build-test/ (nicht /tmp – das liegt im Arbeitsspeicher)
 * und werden danach gelöscht (außer mit --keep oder eigenem --dir). Braucht ffmpeg.
 */
const fs = require('node:fs');
const path = require('node:path');
const { spawn, execFileSync } = require('node:child_process');
const { KeyPair } = require('../src/main/noise');
const { connectPhone, parsePairing, DemoFiles, makeDemoVideos } = require('./phone-sim');

const ROOT = path.join(__dirname, '..');
const arg = (name, fallback) => {
  const i = process.argv.indexOf(`--${name}`);
  return i >= 0 ? process.argv[i + 1] : fallback;
};
const flag = (name) => process.argv.includes(`--${name}`);
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const ME = 'ab'.repeat(32);
const PEER = 'a1'.repeat(32);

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

/** Seite der Oberfläche über das DevTools-Protokoll (wie in voice-e2e.js). */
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
    const page = new Page(ws);
    await page.send('Runtime.enable');
    return page;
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

  click(selector) {
    return this.eval(`(() => { const el = document.querySelector(${JSON.stringify(selector)}); if (!el) throw new Error('nicht da: ${selector}'); el.click(); return true; })()`);
  }

  async mouse(type, x, y) {
    await this.send('Input.dispatchMouseEvent', { type, x, y, button: type === 'mouseMoved' ? 'none' : 'left', buttons: type === 'mousePressed' ? 1 : 0, clickCount: 1 });
  }

  /** Taste wie vom Nutzer (geht an das fokussierte Element). */
  async key(key, code, keyCode) {
    await this.send('Input.dispatchKeyEvent', { type: 'keyDown', key, code, windowsVirtualKeyCode: keyCode, nativeVirtualKeyCode: keyCode, ...(key === ' ' ? { text: ' ' } : {}) });
    await this.send('Input.dispatchKeyEvent', { type: 'keyUp', key, code, windowsVirtualKeyCode: keyCode, nativeVirtualKeyCode: keyCode });
  }

  async theme(dark) {
    await this.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: dark ? 'dark' : 'light' }] });
    await sleep(dark ? 450 : 300);
  }

  /** Bildschirmfoto nach dir/name.png (offscreen gezeichnet). */
  async shot(dir, name) {
    if (!dir) return;
    const r = await this.send('Page.captureScreenshot', { format: 'png' });
    fs.writeFileSync(path.join(dir, `${name}.png`), Buffer.from(r.data, 'base64'));
  }
}

/** Nachrichten des Testchats; file kommt bei jeder Liste frisch aus DemoFiles (wie DesktopApi.kt). */
function chatMessages(now) {
  const min = 60000;
  const base = (id, o) => ({ id, outgoing: false, sender: 'Lucas Brandt', senderKey: PEER, kind: 0, text: null, time: now, status: 3, deleted: false, edited: false, forwarded: false, system: false, image: null, voice: null, file: null, link: null, location: null, reply: null, album: null, reactions: [], canEdit: false, forwardable: true, ...o });
  const video = (id, o) => base(id, { kind: 5, ...o });
  const mine = { outgoing: true, sender: 'Du', senderKey: ME };
  return [
    base('t1', { text: 'Schau mal, vom Wochenende 🎬', time: now - 30 * min }),
    video('v1', { time: now - 29 * min }),
    video('v3', { forwarded: true, time: now - 28 * min }),
    base('r1', { text: 'Wie geil ist das denn 😂', time: now - 27 * min, reply: { id: 'v1', kind: 5, sender: 'Lucas Brandt', text: 'Datei' } }),
    video('v2', { ...mine, text: 'Hier der Clip von gestern', time: now - 26 * min }),
    video('v4', { ...mine, time: now - 25 * min, reply: { id: 't1', kind: 0, sender: 'Lucas Brandt', text: 'Schau mal, vom Wochenende 🎬' } }),
    base('a1', { kind: 1, image: { w: 640, h: 360 }, album: { id: 'al1', index: 0 }, time: now - 24 * min }),
    video('a2', { album: { id: 'al1', index: 1 }, time: now - 24 * min + 1 }),
    video('a3', { album: { id: 'al1', index: 2 }, time: now - 24 * min + 2 }),
    video('vgif', { time: now - 23 * min }),
    video('vphone', { time: now - 22 * min }),
    video('vbig', { time: now - 21 * min }),
    video('vcancel', { text: 'Langsam, zum Abbrechen', time: now - 20 * min }),
  ];
}

/** Chat „Mia“: ein kurzes Video ohne Ton und eins mit – ob mit Ton, sagt das Handy (file.audio). */
function miaMessages(now) {
  const base = { outgoing: false, sender: 'Mia', senderKey: 'd4'.repeat(32), kind: 5, text: null, status: 3, deleted: false, edited: false, forwarded: false, system: false, image: null, voice: null, file: null, link: null, location: null, reply: null, album: null, reactions: [], canEdit: false, forwardable: true };
  return [
    { ...base, id: 'vsilent', time: now - 4 * 86400000 },
    { ...base, id: 'vtone', time: now - 4 * 86400000 + 60000 },
  ];
}

/** Übrig gebliebene Electron-Prozesse dieses Laufs (am Datenordner erkennbar) per PID beenden. */
function killLeftovers(dataDir) {
  let out = '';
  try {
    out = execFileSync('ps', ['-eo', 'pid=,args='], { encoding: 'utf8' });
  } catch {
    return 0;
  }
  let n = 0;
  for (const line of out.split('\n')) {
    const m = /^\s*(\d+)\s+(.*)$/.exec(line);
    if (!m || !m[2].includes(dataDir) || Number(m[1]) === process.pid) continue;
    try {
      process.kill(Number(m[1]), 'SIGKILL');
      n++;
    } catch {
      // schon weg
    }
  }
  return n;
}

async function main() {
  const dir = path.resolve(arg('dir', null) || path.join(ROOT, 'build-test', `video-e2e-${process.pid}`));
  fs.mkdirSync(dir, { recursive: true });
  const dataDir = path.join(dir, 'data');
  fs.rmSync(dataDir, { recursive: true, force: true });
  const port = Number(arg('port', 47555));
  const debugPort = Number(arg('debug-port', 9413));
  const shots = arg('shots', null) ? path.resolve(arg('shots', null)) : null;
  if (shots) fs.mkdirSync(shots, { recursive: true });

  console.log('Videos mit ffmpeg …');
  const v = makeDemoVideos(path.join(dir, 'videos'));
  const now = Date.now();
  const messages = chatMessages(now);
  let phone = null;
  let pushTimer = null;
  const files = new DemoFiles(() => {
    // Fortschritt auf dem Handy: neue Liste wie in der App (entprellt).
    clearTimeout(pushTimer);
    pushTimer = setTimeout(() => pushMessages(), 150);
  });
  files.add('v1', { ...v['clip.mp4'], name: 'VID_Wochenende.mp4' });
  files.add('v3', { ...v['clip.mp4'], name: 'VID_weitergeleitet.mp4' });
  files.add('v2', { ...v['hoch.mp4'], name: 'VID_gestern.mp4', own: true });
  files.add('v4', { ...v['clip.mp4'], name: 'VID_Antwort.mp4', own: true });
  files.add('a2', { ...v['clip.mp4'], name: 'VID_Album1.mp4' });
  files.add('a3', { ...v['hoch.mp4'], name: 'VID_Album2.mp4' });
  files.add('vgif', { ...v['gif.mp4'], name: 'VID_gif.mp4' });
  files.add('vphone', { ...v['clip.mp4'], name: 'VID_spaeter.mp4', onPhone: false, phoneMs: 120 });
  files.add('vbig', { ...v['lang.mp4'], name: 'VID_lang.mp4', delayMs: 250 });
  // Langsames Handy: Der Anfang (das erste Stück) braucht, die nächsten kommen schon – so zeigt der
  // Ladekreis Fortschritt, während die Wiedergabe noch wartet.
  files.add('vcancel', { ...v['lang.mp4'], name: 'VID_abbrechen.mp4', delayMs: (i) => (i === 0 ? 4000 : 700) });
  // Chat „Mia“: Das Handy meldet, ob ein Video Ton hat (file.audio wie neuere Apps).
  files.add('vsilent', { ...v['gif.mp4'], name: 'VID_still.mp4', audio: false });
  files.add('vtone', { ...v['clip.mp4'], name: 'VID_ton.mp4', audio: true });
  const mia = miaMessages(now);
  const fresh = (list = messages) => list.map((m) => (files.files.has(m.id) ? { ...m, file: files.json(m.id) } : m));
  const pushMessages = () => phone?.send({ t: 'event', e: 'messages', chat: 'aa11', messages: fresh() });
  const chunkLog = (id) => files.log.filter((e) => e.t === 'fileChunk' && e.id === id);
  const chats = [
    { id: 'aa11', title: 'Lucas Brandt', group: false, peerKey: PEER, avatarId: null, lastText: '🎥 Video', lastKind: 5, lastOutgoing: false, lastStatus: 3, lastTime: now - 20 * 60000, unread: 0, muted: false, pinned: false, favorite: false, online: true, status: 'online', typing: false },
    { id: 'cc33', title: 'Steven Burghardt', group: false, peerKey: 'c3'.repeat(32), avatarId: null, lastText: 'Bis dann', lastKind: 0, lastOutgoing: false, lastStatus: 3, lastTime: now - 3 * 86400000, unread: 0, muted: false, pinned: false, favorite: false, online: false, status: '', typing: false },
    { id: 'dd44', title: 'Mia', group: false, peerKey: 'd4'.repeat(32), avatarId: null, lastText: '🎥 Video', lastKind: 5, lastOutgoing: false, lastStatus: 3, lastTime: now - 4 * 86400000, unread: 0, muted: false, pinned: false, favorite: false, online: false, status: '', typing: false },
  ];
  const handler = async (req) => {
    const r = await files.handle(req);
    if (r !== undefined) return r;
    switch (req.t) {
      case 'profile':
        return { name: 'Anna', about: '', key: ME, shortId: 'abcd1234', avatarId: null };
      case 'chats':
        return { chats };
      case 'open':
        return { chat: req.chat, messages: req.chat === 'aa11' ? fresh() : req.chat === 'dd44' ? fresh(mia) : [] };
      case 'more':
        return { chat: req.chat, messages: [] };
      case 'media':
        // Das Foto im Album.
        if (req.message === 'a1') return { mime: 'image/jpeg', data: v['clip.mp4'].thumb.toString('base64') };
        throw new Error('Nur auf dem Handy verfügbar');
      case 'read':
      case 'close':
      case 'typing':
        return {};
      default:
        throw new Error('Nur auf dem Handy');
    }
  };

  const log = fs.createWriteStream(path.join(dir, 'electron.log'));
  const env = {
    ...process.env,
    MESHUP_HIDDEN: '1',
    MESHUP_NO_TRAY: '1',
    MESHUP_NO_UPDATE: '1',
    MESHUP_PRINT_PAIRING: '1',
    MESHUP_DATA_DIR: dataDir,
    MESHUP_PORT: String(port),
  };
  delete env.ELECTRON_RUN_AS_NODE;
  const child = spawn(require(path.join(ROOT, 'node_modules', 'electron')), [ROOT, `--remote-debugging-port=${debugPort}`, '--lang=de'], { env, stdio: ['ignore', 'pipe', 'pipe'] });
  console.log(`Electron PID ${child.pid}`);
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
  try {
    const link = parsePairing(await pairing);
    phone = await connectPhone({ address: `127.0.0.1:${port}`, desktopKey: link.key, identity: KeyPair.generate(), secret: link.secret, name: 'Simuliertes Handy', handler });
    page = await Page.open(debugPort);
    await waitFor('Chatliste', () => page.eval(`S.chats.length > 0 && !!document.querySelector('.chat-row')`), 20000, 200);
    await page.eval(`openChat('aa11')`);
    await waitFor('Videos im Chat', () => page.eval(`document.querySelectorAll('#messages .image.video[data-vid]').length >= 8`), 10000);
    await run(page, { shots, files, chunkLog, pushMessages, dataDir, messages });
    check('Keine Fehler in der Oberfläche', page.problems.length === 0, page.problems.slice(0, 4).join(' | '));
  } catch (e) {
    // Für die Fehlersuche: was die Oberfläche meldete und wo sie stand.
    if (page) {
      console.log('Meldungen der Oberfläche:', page.problems.slice(0, 8));
      console.log('Stand:', await page.eval(`JSON.stringify({ open: S.open, msgs: S.msgs.length, boxes: document.querySelectorAll('#messages [data-vid]').length, players: [...VP.players.keys()] })`).catch((x) => x.message));
    }
    throw e;
  } finally {
    files.stop();
    clearTimeout(pushTimer);
    page?.ws.close();
    phone?.close?.();
    child.kill();
    await Promise.race([exited, sleep(5000)]);
    const left = killLeftovers(dataDir);
    if (left) console.log(`${left} übrig gebliebene Prozesse beendet`);
    if (!flag('keep') && !arg('dir', null)) fs.rmSync(dir, { recursive: true, force: true });
  }
  const failed = results.filter((r) => !r.ok);
  console.log(`\n${results.length - failed.length}/${results.length} bestanden`);
  if (failed.length) process.exitCode = 1;
}

/** Zustand eines Videos in der Blase bzw. in der Vollbildansicht. */
function videoState(page, id, where = '#messages') {
  return page.eval(`(() => {
    const box = document.querySelector(${JSON.stringify(`${where} [data-vid="${id}"]`)});
    if (!box) return null;
    const v = box.querySelector('video');
    const r = box.getBoundingClientRect();
    return { player: box.classList.contains('vp'), cls: box.className, time: v ? v.currentTime : null, paused: v ? v.paused : null, muted: v ? v.muted : null, loop: v ? v.loop : null, tag: v ? v.__tag || null : null, w: r.width, h: r.height };
  })()`);
}

async function scrollTo(page, selector) {
  await page.eval(`document.querySelector(${JSON.stringify(selector)}).scrollIntoView({ block: 'center' })`);
  await sleep(350);
}

/** Maus über das Video – die Leiste erscheint. */
async function hover(page, selector) {
  const r = await page.eval(`(() => { const r = document.querySelector(${JSON.stringify(selector)}).getBoundingClientRect(); return { x: r.x + r.width / 2, y: r.y + r.height / 3 }; })()`);
  await page.mouse('mouseMoved', r.x, r.y);
  await sleep(250);
}

/** Klick auf die Fortschrittsleiste bei fraction (echte Mausereignisse). */
async function seekBar(page, selector, fraction) {
  await hover(page, selector);
  const r = await page.eval(`(() => { const r = document.querySelector(${JSON.stringify(`${selector} .vp-seek`)}).getBoundingClientRect(); return { x: r.x, y: r.y, w: r.width, h: r.height }; })()`);
  const x = r.x + r.w * fraction;
  const y = r.y + r.h / 2;
  await page.mouse('mouseMoved', x, y);
  await sleep(100);
  await page.mouse('mousePressed', x, y);
  await page.mouse('mouseReleased', x, y);
  await sleep(400);
}

/** Wartet, bis der Ladekreis in der Blase Fortschritt zeigt (noch lädt, erste Stücke da). */
const loadingRing = (page, id) =>
  waitFor('Ladekreis mit Fortschritt', () => page.eval(`(() => {
    const box = document.querySelector('#messages [data-vid="${id}"]');
    const arc = box.querySelector('.vp-center .vp-ring:not(.indeterminate) .arc');
    return box.classList.contains('vp-loading') && arc ? { offset: parseFloat(arc.style.strokeDashoffset), meta: box.querySelector('.video-meta span').textContent } : null;
  })()`), 8000, 50);

const playing = (page, id, where) => waitFor(`${id} spielt`, async () => {
  const s = await videoState(page, id, where);
  return s && s.paused === false && s.time > 0.3 ? s : null;
}, 20000, 100);

async function run(page, { shots, files, chunkLog, pushMessages, dataDir, messages }) {
  // Hell, egal wie das System steht (dunkel kommt am Ende).
  await page.theme(false);
  // ---------------------------------------------------------------- Vorschaubilder
  await page.eval(`document.getElementById('messages').scrollTop = 0`);
  await sleep(600);
  const idle = await page.eval(`(() => {
    const box = document.querySelector('#messages [data-vid="v1"]');
    return { badge: !!box.querySelector('.play-badge'), meta: box.querySelector('.video-meta').textContent, thumb: box.querySelector('img').naturalWidth, ratio: getComputedStyle(box).aspectRatio };
  })()`);
  check('Vorschaubild mit Play-Knopf, Dauer und Größe', idle.badge && /0:08/.test(idle.meta) && /(KB|MB)/.test(idle.meta) && idle.thumb > 0, `„${idle.meta}“, Vorschaubild ${idle.thumb} px breit`);
  const quote = await page.eval(`(() => {
    const q = document.querySelector('#messages .msg[data-id="r1"] .quote');
    return { thumb: q.classList.contains('with-thumb'), left: q.firstElementChild?.classList.contains('q-thumb'), text: q.querySelector('.q-text').textContent, img: !!q.querySelector('.q-thumb img')?.getAttribute('src') };
  })()`);
  // Wie in der App (Stil von Element X): Vorschaubild links, kein Emoji vor dem Text.
  check('Antwort mit Video-Zitat: „Video“ und Vorschaubild links', quote.thumb && quote.left && quote.text === 'Video' && quote.img, `„${quote.text}“`);
  await page.eval(`startReply(S.msgs.find((m) => m.id === 'v2'))`);
  const bar = await page.eval(`(() => { const q = document.querySelector('.reply-bar .quote'); return { text: q.querySelector('.q-text').textContent, thumb: !!q.querySelector('.q-thumb') }; })()`);
  check('Antworten auf ein Video: Leiste über der Eingabe mit Vorschaubild', bar.thumb && bar.text === 'Hier der Clip von gestern', `„${bar.text}“`);
  await page.shot(shots, 'video-antworten');
  await page.eval(`S.replyTo = null; renderComposer()`);
  await page.shot(shots, 'video-chat');

  // ---------------------------------------------------------------- In der Blase abspielen
  const before = await videoState(page, 'v1');
  await page.click('#messages [data-vid="v1"]');
  const first = await playing(page, 'v1');
  await sleep(700);
  const later = await videoState(page, 'v1');
  check('Spielt in der Blase (currentTime steigt)', later.player && later.time > first.time + 0.4, `${first.time.toFixed(2)} s → ${later.time.toFixed(2)} s`);
  check('Größe der Blase bleibt (Seitenverhältnis)', Math.abs(later.w - before.w) < 1 && Math.abs(later.h - before.h) < 1, `${before.w}×${before.h} → ${later.w}×${later.h}`);
  // Zeit und Häkchen stehen im Verlauf unter der Blase (wie in der App) – nichts auf dem Video, das der Leiste weichen müsste.
  const meta = await page.eval(`[!!document.querySelector('#messages .msg[data-id="v1"] .meta.on-image'), !!document.querySelector('#messages .msg[data-id="v1"] .meta-below .meta')]`);
  check('Zeit und Häkchen unter der Blase, nicht auf dem Video', !meta[0] && meta[1], JSON.stringify(meta));
  const rendered = await page.eval(`(() => { const v = document.querySelector('#messages [data-vid="v1"] video'); return { w: v.videoWidth, h: v.videoHeight, frame: document.querySelector('#messages [data-vid="v1"]').classList.contains('has-frame') }; })()`);
  check('Bild ist da (H.264 dekodiert)', rendered.w === 640 && rendered.h === 360 && rendered.frame, `${rendered.w}×${rendered.h}`);
  await hover(page, '#messages [data-vid="v1"]');
  const ui = await page.eval(`(() => { const box = document.querySelector('#messages [data-vid="v1"]'); return { bar: getComputedStyle(box.querySelector('.vp-bar')).opacity, time: box.querySelector('.vp-time').textContent }; })()`);
  check('Leiste mit Zeit erscheint über dem Video', Number(ui.bar) > 0.5 && /^0:0\d \/ 0:08$/.test(ui.time), `„${ui.time}“`);
  await page.shot(shots, 'video-abspielen');

  // Spulen über die Leiste (echte Maus) und mit der Tastatur.
  await seekBar(page, '#messages [data-vid="v1"]', 0.75);
  const sought = await videoState(page, 'v1');
  check('Klick auf die Leiste spult (75 % → 6 s)', Math.abs(sought.time - 6) < 0.6 && !sought.paused, `${sought.time.toFixed(2)} s`);
  await page.eval(`document.querySelector('#messages [data-vid="v1"]').focus()`);
  await page.key('ArrowLeft', 'ArrowLeft', 37);
  await sleep(250);
  const back = await videoState(page, 'v1');
  check('← spult 5 s zurück', back.time < sought.time - 4 && back.time > sought.time - 5.8, `${sought.time.toFixed(2)} → ${back.time.toFixed(2)} s`);
  await page.key(' ', 'Space', 32);
  await sleep(250);
  const paused = await videoState(page, 'v1');
  await page.key(' ', 'Space', 32);
  await sleep(500);
  const resumed = await videoState(page, 'v1');
  check('Leertaste hält an und spielt weiter (Fokus auf dem Video)', paused.paused === true && resumed.paused === false && resumed.time > paused.time);
  await page.click('#messages [data-vid="v1"] .vp-mute');
  const muted = await videoState(page, 'v1');
  await page.click('#messages [data-vid="v1"] .vp-mute');
  const unmuted = await videoState(page, 'v1');
  check('Ton aus und wieder an', muted.muted === true && unmuted.muted === false);
  check('Ton erkannt und gemerkt', (await page.eval(`localStorage.getItem('videoaudio:v1')`)) === '1');

  // ---------------------------------------------------------------- Nur eins zugleich, Neuzeichnen, Wegscrollen
  await page.click('#messages [data-vid="v3"]');
  await playing(page, 'v3');
  const both = await page.eval(`(() => {
    const vs = [...document.querySelectorAll('video')];
    const box = document.getElementById('messages').getBoundingClientRect();
    const r = document.querySelector('#messages [data-vid="v1"]').getBoundingClientRect();
    return { running: vs.filter((v) => !v.paused).length, v1Visible: r.top >= box.top && r.bottom <= box.bottom };
  })()`);
  const v1 = await videoState(page, 'v1');
  check('Es läuft immer nur ein Video (das vorige hält an, obwohl sichtbar)', both.running === 1 && v1.paused === true && both.v1Visible, `${both.running} laufen`);
  check('Weitergeleitetes Video spielt in der Blase', !!(await page.eval(`!!document.querySelector('#messages .msg[data-id="v3"] .forwarded') && !document.querySelector('#messages [data-vid="v3"] video').paused`)));
  await page.eval(`document.querySelector('#messages [data-vid="v3"] video').__tag = 'v3'`);
  const t0 = (await videoState(page, 'v3')).time;
  // Neue Liste vom Handy mit einer Reaktion am laufenden Video: Nur diese Blase wird neu gezeichnet (der Spieler wird dabei
  // umgehängt), unveränderte Blasen bleiben dieselben Elemente.
  await page.eval(`document.querySelector('#messages .msg[data-id="t1"]').__old = true`);
  messages.find((m) => m.id === 'v3').reactions = [{ emoji: '👍', count: 1, mine: false }];
  pushMessages();
  await waitFor('neu gezeichnet', () => page.eval(`!!document.querySelector('#messages .msg[data-id="v3"] .reactions')`), 3000);
  await sleep(400);
  const kept = await videoState(page, 'v3');
  check('Läuft beim Neuzeichnen seiner Blase einfach weiter (dasselbe Element)', kept.tag === 'v3' && kept.paused === false && kept.time > t0, `${t0.toFixed(2)} → ${kept.time.toFixed(2)} s`);
  check('… unveränderte Blasen bleiben stehen (nicht neu gebaut)', await page.eval(`document.querySelector('#messages .msg[data-id="t1"]').__old === true`));
  await page.eval(`document.getElementById('messages').scrollTop = document.getElementById('messages').scrollHeight`);
  await sleep(600);
  check('Aus dem Bild gescrollt: hält an', (await videoState(page, 'v3')).paused === true);

  // Eigene Blase, hochkant mit Bildunterschrift.
  await scrollTo(page, '#messages [data-vid="v2"]');
  await page.click('#messages [data-vid="v2"]');
  const own = await playing(page, 'v2');
  check('Eigenes Video (hochkant, mit Bildunterschrift) spielt', own.player && own.h > own.w, `${own.w}×${own.h}`);
  await hover(page, '#messages [data-vid="v2"]');
  await page.shot(shots, 'video-eigene-blase');
  await page.click('#messages [data-vid="v2"] .vp-play');

  // ---------------------------------------------------------------- Vollbild
  await scrollTo(page, '#messages [data-vid="v1"]');
  await page.click('#messages [data-vid="v1"] .vp-play');
  await playing(page, 'v1');
  await page.eval(`document.querySelector('#messages [data-vid="v1"] video').__tag = 'v1'`);
  await sleep(300);
  const handoff = (await videoState(page, 'v1')).time;
  await page.click('#messages [data-vid="v1"] .vp-full');
  await waitFor('Vollbildansicht', () => page.eval(`!!document.querySelector('.viewer [data-vid="v1"]')`), 3000);
  await sleep(500);
  const inViewer = await videoState(page, 'v1', '.viewer');
  check('Vollbild übernimmt das laufende Video an derselben Stelle', inViewer.tag === 'v1' && inViewer.paused === false && inViewer.time >= handoff, `${handoff.toFixed(2)} → ${inViewer.time.toFixed(2)} s`);
  check('In der Blase steht solange das Vorschaubild', !!(await page.eval(`(() => { const b = document.querySelector('#messages [data-vid="v1"]'); return b && !b.classList.contains('vp') && !!b.querySelector('.play-badge'); })()`)));
  await hover(page, '.viewer [data-vid="v1"]');
  await page.shot(shots, 'video-vollbildansicht');
  // Echtes Vollbild nur anfragen (das unsichtbare Fenster soll unsichtbar bleiben).
  await page.eval(`window.__fs = []; Element.prototype.requestFullscreen = function () { window.__fs.push(this.dataset.vid || this.className); return Promise.resolve(); }`);
  await page.click('.viewer [data-vid="v1"] .vp-full');
  check('Vollbild-Knopf in der Ansicht fragt echtes Vollbild an', JSON.stringify(await page.eval('window.__fs')) === '["v1"]');
  await page.eval(`(() => {
    const box = document.querySelector('.viewer [data-vid="v1"]');
    window.__exit = 0;
    Object.defineProperty(document, 'fullscreenElement', { configurable: true, get: () => box });
    document.exitFullscreen = () => { window.__exit++; Object.defineProperty(document, 'fullscreenElement', { configurable: true, get: () => null }); return Promise.resolve(); };
  })()`);
  await page.key('Escape', 'Escape', 27);
  await sleep(200);
  const stillOpen = await page.eval(`[!!document.querySelector('.viewer'), window.__exit]`);
  check('Escape verlässt erst das echte Vollbild, die Ansicht bleibt', stillOpen[0] === true && stillOpen[1] === 1);
  await page.eval(`delete document.fullscreenElement; delete document.exitFullscreen`);
  await sleep(500);
  await page.key('Escape', 'Escape', 27);
  await waitFor('Ansicht zu', () => page.eval(`!document.querySelector('.viewer')`), 3000);
  await sleep(300);
  const returned = await videoState(page, 'v1');
  check('Zweites Escape schließt – das Video läuft in der Blase weiter', returned.tag === 'v1' && returned.paused === false && returned.time > inViewer.time, `${inViewer.time.toFixed(2)} → ${returned.time.toFixed(2)} s`);
  await page.click('#messages [data-vid="v1"] .vp-play');

  // ---------------------------------------------------------------- Laden in Stücken
  await scrollTo(page, '#messages [data-vid="vbig"]');
  await page.click('#messages [data-vid="vbig"]');
  const sampleLoad = () =>
    page.eval(`(() => {
      const box = document.querySelector('#messages [data-vid="vbig"]');
      const v = box.querySelector('video');
      return { loading: box.classList.contains('vp-loading'), ring: !!box.querySelector('.vp-center .vp-ring'), progress: S.downloads.get('m:vbig') ?? null, pill: box.querySelector('.vp-dl').hidden ? null : box.querySelector('.vp-dl').textContent, playing: !!v && !v.paused && v.currentTime > 0.2 };
    })()`);
  const samples = [];
  let startedAt = null;
  for (const until = Date.now() + 25000; Date.now() < until; ) {
    const s = await sampleLoad();
    samples.push(s);
    if (s.playing) {
      startedAt = chunkLog('vbig').length;
      break;
    }
    await sleep(40);
  }
  const total = files.json('vbig').chunks;
  check('Klick zeigt den Ladekreis mit ✕', samples.some((s) => s.loading && s.ring), `${samples.filter((s) => s.loading).length} Proben beim Laden`);
  check('Spielt, bevor die Datei ganz da ist (Streaming)', startedAt !== null && startedAt < total, `nach ${startedAt} von ${total} Stücken`);
  await sleep(300);
  const pill = await sampleLoad();
  check('Beim Abspielen Ladeanzeige mit MB, solange es lädt', !!pill.pill && /\/.*(MB|KB)/.test(pill.pill), `„${pill.pill}“`);
  await hover(page, '#messages [data-vid="vbig"]');
  await page.shot(shots, 'video-streamen');
  await seekBar(page, '#messages [data-vid="vbig"]', 0.8);
  const farAt = Date.now();
  const far = await waitFor('nach dem Spulen weiter', async () => {
    const s = await videoState(page, 'vbig');
    return s && !s.paused && s.time > 32.3 ? s : null;
  }, 15000, 100);
  check('Spulen während des Ladens: Stelle wird vorgezogen und spielt', far.time > 32 && far.time < 36, `${far.time.toFixed(2)} s nach ${((Date.now() - farAt) / 1000).toFixed(1)} s, ${chunkLog('vbig').length}/${total} Stücke geholt`);
  await waitFor('ganz geladen', async () => {
    const s = await sampleLoad();
    samples.push(s);
    return s.pill === null && !s.loading;
  }, 30000, 100);
  const shares = samples.map((s) => s.progress).filter((p) => p !== null);
  check('Fortschritt steigt stetig bis zum Ende', new Set(shares).size >= 5 && shares.every((p, i) => i === 0 || p >= shares[i - 1]), `${new Set(shares).size} Stände, ${shares.slice(0, 3).map((p) => `${Math.round(p * 100)} %`).join(', ')} …`);
  const cache = path.join(dataDir, 'media-cache');
  const cached = fs.readdirSync(cache).flatMap((d) => fs.readdirSync(path.join(cache, d)).map((f) => ({ f, size: fs.statSync(path.join(cache, d, f)).size })));
  const big = cached.find((x) => x.f === 'VID_lang.mp4');
  check('Danach liegt die Datei ganz im Zwischenspeicher', big && big.size === files.json('vbig').size, big ? `${big.size} Bytes` : cached.map((x) => x.f).join(', '));
  check('Jedes Stück nur einmal vom Handy', new Set(chunkLog('vbig').map((e) => e.index)).size === chunkLog('vbig').length);
  await page.click('#messages [data-vid="vbig"] .vp-play');

  // Abbrechen während des Ladens.
  await scrollTo(page, '#messages [data-vid="vcancel"]');
  await page.click('#messages [data-vid="vcancel"]');
  const ringState = await loadingRing(page, 'vcancel');
  check('Ladekreis zeigt den Fortschritt in der Blase', ringState.offset > 100 && ringState.offset < 131, `Versatz ${ringState.offset.toFixed(1)} von 131,9 · „${ringState.meta}“`);
  await page.shot(shots, 'video-laden');
  await page.click('#messages [data-vid="vcancel"] .vp-center');
  await sleep(200);
  const reset = await page.eval(`(() => { const b = document.querySelector('#messages [data-vid="vcancel"]'); return { player: b.classList.contains('vp'), badge: !!b.querySelector('.play-badge') }; })()`);
  const asked = chunkLog('vcancel').length;
  await sleep(4000);
  const part = fs.readdirSync(cache).some((d) => fs.readdirSync(path.join(cache, d)).some((f) => f.startsWith('VID_abbrechen')));
  check('Abbrechen: zurück zum Vorschaubild', !reset.player && reset.badge);
  check('Abbrechen: keine weiteren Stücke, halbe Datei gelöscht', chunkLog('vcancel').length === asked && !part, `${asked} Anfragen, danach ${chunkLog('vcancel').length}`);

  // ---------------------------------------------------------------- GIF-artig, Album, nicht auf dem Handy
  await scrollTo(page, '#messages [data-vid="vgif"]');
  await page.click('#messages [data-vid="vgif"]');
  await playing(page, 'vgif');
  await waitFor('als GIF erkannt', () => page.eval(`document.querySelector('#messages [data-vid="vgif"]').classList.contains('vp-gif')`), 5000);
  const gif = await page.eval(`(() => { const b = document.querySelector('#messages [data-vid="vgif"]'); const v = b.querySelector('video'); return { loop: v.loop, muted: v.muted, mute: b.querySelector('.vp-mute').hidden, label: !b.querySelector('.vp-gif-label').hidden, stored: localStorage.getItem('videoaudio:vgif') }; })()`);
  check('Kurz und ohne Ton: stumm in Schleife, „GIF“ statt Ton-Knopf', gif.loop && gif.muted && gif.mute && gif.label && gif.stored === '0', JSON.stringify(gif));
  await sleep(3200);
  check('… läuft über das Ende hinaus weiter', (await videoState(page, 'vgif')).paused === false);
  await page.shot(shots, 'video-gif');
  await page.eval(`openChat('cc33')`);
  await sleep(300);
  await page.eval(`openChat('aa11')`);
  await waitFor('Chat wieder da', () => page.eval(`!!document.querySelector('#messages [data-vid="vgif"]')`), 5000);
  await scrollTo(page, '#messages [data-vid="vgif"]');
  const auto = await playing(page, 'vgif');
  check('Beim nächsten Mal startet das GIF von selbst (stumm)', auto.muted && auto.loop, JSON.stringify({ muted: auto.muted, loop: auto.loop }));
  check('Chatwechsel räumt die übrigen Spieler auf', (await page.eval(`[...VP.players.keys()].join(',')`)) === 'vgif');

  await scrollTo(page, '#messages .msg[data-ids~="a2"]');
  await page.shot(shots, 'video-album');
  await page.click('#messages .tile[data-mid="a2"]');
  await waitFor('Vollbildansicht', () => page.eval(`!!document.querySelector('.viewer [data-vid="a2"]')`), 3000);
  const tile = await playing(page, 'a2', '.viewer');
  check('Album: Klick auf ein Video öffnet die Vollbildansicht mit Spieler', tile.player && tile.time > 0.3);
  await page.key('ArrowRight', 'ArrowRight', 39);
  const next = await playing(page, 'a3', '.viewer');
  check('Weiterblättern: nächstes Video spielt, das vorige ist weg', next.player && !(await page.eval(`VP.players.has('a2')`)));
  await page.key('Escape', 'Escape', 27);
  await waitFor('Ansicht zu', () => page.eval(`!document.querySelector('.viewer')`), 3000);
  check('Nach dem Schließen läuft nichts aus dem Album weiter', !(await page.eval(`VP.players.has('a3')`)));

  await scrollTo(page, '#messages [data-vid="vphone"]');
  check('Nicht auf dem Handy: Download-Symbol', !!(await page.eval(`!!document.querySelector('#messages [data-vid="vphone"] .play-badge svg')`)));
  await page.click('#messages [data-vid="vphone"]');
  await playing(page, 'vphone');
  const asks = files.log.filter((e) => e.id === 'vphone');
  check('… Klick lässt das Handy laden und spielt, sobald genug da ist', asks.some((e) => e.t === 'download') && asks.some((e) => e.t === 'fileChunk' && e.wait === true), `${asks.filter((e) => e.t === 'fileChunk').length} Stück-Anfragen mit wait`);

  // ---------------------------------------------------------------- Dunkel
  if (shots) {
    await page.theme(true);
    await page.eval(`document.getElementById('messages').scrollTop = 0`);
    await sleep(500);
    await page.shot(shots, 'video-chat-dunkel');
    await scrollTo(page, '#messages [data-vid="v1"]');
    await page.click('#messages [data-vid="v1"]');
    await playing(page, 'v1');
    await hover(page, '#messages [data-vid="v1"]');
    await page.shot(shots, 'video-abspielen-dunkel');
    await scrollTo(page, '#messages [data-vid="v2"]');
    await page.click('#messages [data-vid="v2"]');
    await playing(page, 'v2');
    await hover(page, '#messages [data-vid="v2"]');
    await page.shot(shots, 'video-eigene-blase-dunkel');
    await scrollTo(page, '#messages [data-vid="vcancel"]');
    await page.click('#messages [data-vid="vcancel"]');
    await loadingRing(page, 'vcancel');
    await page.shot(shots, 'video-laden-dunkel');
    await page.click('#messages [data-vid="vcancel"] .vp-center');
    await scrollTo(page, '#messages .msg[data-ids~="a2"]');
    await page.shot(shots, 'video-album-dunkel');
    await page.click('#messages .tile[data-mid="a2"]');
    await playing(page, 'a2', '.viewer');
    await hover(page, '.viewer [data-vid="a2"]');
    await page.shot(shots, 'video-vollbildansicht-dunkel');
    await page.key('Escape', 'Escape', 27);
    await page.theme(false);
  }

  await toBottomLayout(page, shots);
  await audioFromPhone(page, shots);
}

/**
 * Meldet das Handy file.audio, weiß der Computer es vor dem ersten Abspielen: Das Video ohne Ton läuft
 * gleich stumm als GIF (nicht erst nach Klick und Erkennung), das mit Ton zeigt Dauer und Ton-Knopf.
 */
async function audioFromPhone(page, shots) {
  await page.eval(`openChat('dd44')`);
  await waitFor('Chat „Mia“', () => page.eval(`!!document.querySelector('#messages [data-vid="vsilent"]') && !!document.querySelector('#messages [data-vid="vtone"]')`), 5000);
  const auto = await playing(page, 'vsilent');
  const silent = await page.eval(`(() => { const b = document.querySelector('#messages [data-vid="vsilent"]'); return { gif: b.classList.contains('vp-gif'), label: !b.querySelector('.vp-gif-label').hidden, stored: localStorage.getItem('videoaudio:vsilent') }; })()`);
  check('Ohne Ton laut Handy: startet sofort stumm als GIF, ohne Klick und ohne Erkennung', auto.muted && auto.loop && silent.gif && silent.label && silent.stored === null, JSON.stringify({ muted: auto.muted, loop: auto.loop, ...silent }));
  const tone = await page.eval(`(() => { const b = document.querySelector('#messages [data-vid="vtone"]'); return { meta: b.querySelector('.video-meta span').textContent, player: VP.players.has('vtone') }; })()`);
  check('Mit Ton laut Handy: Vorschaubild mit Dauer, startet nicht von selbst', /^0:08/.test(tone.meta) && !tone.player, JSON.stringify(tone));
  await page.click('#messages [data-vid="vtone"]');
  const played = await playing(page, 'vtone');
  const mute = await page.eval(`(() => { const b = document.querySelector('#messages [data-vid="vtone"]'); return { mute: !b.querySelector('.vp-mute').hidden, gif: b.classList.contains('vp-gif'), stored: localStorage.getItem('videoaudio:vtone') }; })()`);
  check('… spielt mit Ton und Ton-Knopf, ohne eigene Erkennung', !played.muted && mute.mute && !mute.gif && mute.stored === null, JSON.stringify({ muted: played.muted, ...mute }));
  await page.shot(shots, 'video-ton-vom-handy');
  if (shots) {
    await page.theme(true);
    await page.shot(shots, 'video-ton-vom-handy-dunkel');
    await page.theme(false);
  }
}

/**
 * „Nach unten“ verdeckt nichts: Der Knopf liegt in der Liste über allem, was darunter wächst (Antwort-
 * und Bearbeiten-Leiste, Sendekarte, geplante Nachrichten; dazu die Pin-Leiste oben), und das ✕ der
 * Leiste bleibt anklickbar – geprüft mit elementFromPoint.
 */
async function toBottomLayout(page, shots) {
  await page.eval(`document.getElementById('messages').scrollTop = 0`);
  await waitFor('Knopf „Nach unten“', () => page.eval(`!document.getElementById('to-bottom').hidden`), 3000);
  const layout = () =>
    page.eval(`(() => {
      const rect = (el) => (el && !el.hidden && el.getClientRects().length ? el.getBoundingClientRect() : null);
      const hit = (el) => { const r = rect(el); return !!r && document.elementFromPoint(r.x + r.width / 2, r.y + r.height / 2)?.closest('button') === el; };
      const btn = document.getElementById('to-bottom');
      const close = document.querySelector('#composer .reply-bar .icon-btn');
      const b = rect(btn);
      const list = rect(document.getElementById('messages'));
      const below = ['#sending-card', '#sched-bar', '#composer'].map((s) => rect(document.querySelector(s))).filter(Boolean);
      const c = rect(close);
      const apart = !c || b.right <= c.left || c.right <= b.left || b.bottom <= c.top || c.bottom <= b.top;
      return { inList: b.bottom <= list.bottom && b.top >= list.top, aboveBars: below.every((r) => b.bottom <= r.top), apart, closeFree: !close || hit(close), btnFree: hit(btn), gap: Math.round(Math.min(...below.map((r) => r.top)) - b.bottom) };
    })()`);
  const ok = (l) => l.inList && l.aboveBars && l.apart && l.closeFree && l.btnFree;
  await page.eval(`startReply(S.msgs.find((m) => m.id === 't1'))`);
  await sleep(200);
  const reply = await layout();
  check('„Nach unten“ über der Antwortleiste, ✕ frei', ok(reply), JSON.stringify(reply));
  await page.shot(shots, 'nach-unten-antwort');
  await page.eval(`startEdit(S.msgs.find((m) => m.id === 'v2'))`);
  await sleep(200);
  const edit = await layout();
  check('… über der Bearbeiten-Leiste, ✕ frei', ok(edit), JSON.stringify(edit));
  // Alles zugleich: Pin oben, Sendekarte, geplante Nachricht, Antwort.
  const now = Date.now();
  await page.eval(`(() => {
    applyChatExtras({ pins: [{ id: 't1', sender: 'Lucas Brandt', text: 'Schau mal, vom Wochenende 🎬', kind: 0, until: ${now + 86400000} }], canPin: true,
      scheduled: [{ id: 's1', text: 'Nicht vergessen: Zelt', at: ${now + 3600000} }] });
    setSending(S.open, { label: t('uploading'), progress: 0.4 });
    startReply(S.msgs.find((m) => m.id === 'v1'));
  })()`);
  await sleep(300);
  const all = await layout();
  check('… auch mit Pin-Leiste, Sendekarte und geplanten Nachrichten', ok(all), JSON.stringify(all));
  await page.shot(shots, 'nach-unten-alles');
  if (shots) {
    // Der Themawechsel baut das Gespräch neu und springt ans Ende – wieder hoch.
    await page.theme(true);
    await page.eval(`document.getElementById('messages').scrollTop = 0`);
    await waitFor('Knopf „Nach unten“', () => page.eval(`!document.getElementById('to-bottom').hidden`), 3000);
    await page.shot(shots, 'nach-unten-alles-dunkel');
    await page.theme(false);
  }
  await page.eval(`(() => { S.replyTo = null; renderComposer(); setSending(S.open, null); applyChatExtras({}); })()`);
}

main().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
