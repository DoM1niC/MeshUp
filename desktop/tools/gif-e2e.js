'use strict';

/**
 * Ende-zu-Ende-Test der GIFs im Chat ohne echtes Handy. Startet MeshUp unsichtbar und koppelt ein simuliertes Handy
 * (phone-sim.js) mit einem Chat voller GIFs: GIF als Video (file.gif, wie WhatsApp sie schickt), GIF-Datei mit und ohne
 * Vorschaubild, eine noch nicht auf dem Handy und ein Foto. Geprüft wird über das DevTools-Protokoll und an der Leitung:
 *
 *  - GIF als Video: Vorschaubild, dann stumm in Schleife von selbst (video.js, autoGif) – kein „media“ für die Datei,
 *  - GIF-Datei: läuft animiert in der Blase, geladen über fileInfo/fileChunk (meshup-media:), mit Vorschaubild zuerst
 *    dieses; ohne Vorschaubild und nicht auf dem Handy die Dateizeile statt einer leeren Blase,
 *  - neu gezeichnete Zeilen fragen weder die Datei noch Fehlschläge erneut an,
 *  - Vollbild: GIF-Datei animiert (Datei), GIF-Video stumm in Schleife,
 *  - Fotos verkleinert vom Handy (media mit preview), das Vollbild mit dem Foto selbst.
 *
 *   node tools/gif-e2e.js [--shots <Ordner>] [--dir <Arbeitsordner>] [--keep] [--port 47931] [--debug-port 9931]
 *
 * Braucht ffmpeg (Videos und GIFs). Arbeitsordner unter desktop/build-test/.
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

  async shot(dir, name) {
    if (!dir) return;
    const r = await this.send('Page.captureScreenshot', { format: 'png' });
    fs.writeFileSync(path.join(dir, `${name}.png`), Buffer.from(r.data, 'base64'));
  }
}

/** Animiertes GIF (zwei Sekunden, zehn Bilder) und ein Standbild davon als Vorschaubild wie vom Handy. */
function makeGifs(dir) {
  fs.mkdirSync(dir, { recursive: true });
  const ffmpeg = (args) => execFileSync('ffmpeg', ['-hide_banner', '-loglevel', 'error', '-y', ...args]);
  const gif = path.join(dir, 'anim.gif');
  const thumb = path.join(dir, 'anim.jpg');
  if (!fs.existsSync(gif)) ffmpeg(['-f', 'lavfi', '-i', 'testsrc2=size=240x180:rate=5', '-t', '2', gif]);
  if (!fs.existsSync(thumb)) ffmpeg(['-i', gif, '-frames:v', '1', '-q:v', '5', thumb]);
  return { bytes: fs.readFileSync(gif), thumb: fs.readFileSync(thumb), w: 240, h: 180 };
}

function chatMessages(now) {
  const min = 60000;
  const base = (id, o) => ({ id, outgoing: false, sender: 'Lucas Brandt', senderKey: PEER, kind: 5, text: null, time: now, status: 3, deleted: false, edited: false, forwarded: false, system: false, image: null, voice: null, file: null, link: null, location: null, reply: null, album: null, reactions: [], canEdit: false, forwardable: true, ...o });
  return [
    base('p1', { kind: 1, image: { w: 640, h: 360 }, time: now - 12 * min }),
    base('gvid', { time: now - 11 * min }),
    base('gthumb', { time: now - 10 * min }),
    base('gfile', { time: now - 9 * min }),
    base('gfar', { time: now - 8 * min }),
    base('t1', { kind: 0, text: 'GIFs 🎉', time: now - 7 * min }),
  ];
}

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
  const dir = path.resolve(arg('dir', null) || path.join(ROOT, 'build-test', `gif-e2e-${process.pid}`));
  fs.mkdirSync(dir, { recursive: true });
  const dataDir = path.join(dir, 'data');
  fs.rmSync(dataDir, { recursive: true, force: true });
  const port = Number(arg('port', 47931));
  const debugPort = Number(arg('debug-port', 9931));
  const shots = arg('shots', null) ? path.resolve(arg('shots', null)) : null;
  if (shots) fs.mkdirSync(shots, { recursive: true });

  console.log('Videos und GIFs mit ffmpeg …');
  const v = makeDemoVideos(path.join(dir, 'videos'));
  const g = makeGifs(path.join(dir, 'gifs'));
  const now = Date.now();
  const messages = chatMessages(now);
  let phone = null;
  const files = new DemoFiles(() => {});
  // GIF als Video wie aus WhatsApp: MP4 ohne Ton, file.gif vom Handy.
  files.add('gvid', { ...v['gif.mp4'], name: 'VID_gif.mp4', gif: true });
  files.add('gthumb', { bytes: g.bytes, thumb: g.thumb, w: g.w, h: g.h, name: 'mit-vorschau.gif', mime: 'image/gif' });
  files.add('gfile', { bytes: g.bytes, w: g.w, h: g.h, name: 'ohne-vorschau.gif', mime: 'image/gif' });
  files.add('gfar', { bytes: g.bytes, w: g.w, h: g.h, name: 'noch-nicht-da.gif', mime: 'image/gif', onPhone: false });
  const fresh = () => messages.map((m) => (files.files.has(m.id) ? { ...m, file: files.json(m.id) } : m));
  const pushMessages = () => phone?.send({ t: 'event', e: 'messages', chat: 'aa11', messages: fresh() });
  const requests = [];
  // 130 Fotos für die Übersicht (drei Seiten), neueste zuerst, über zwei Monate.
  const gallery = Array.from({ length: 130 }, (_, i) => ({ id: `gp${String(i).padStart(3, '0')}`, chat: 'aa11', outgoing: false, sender: 'Lucas Brandt', senderKey: PEER, kind: 1, text: null, time: now - (i + 1) * 9 * 3600000, status: 3, image: { w: 640, h: 360 }, file: null, link: null, reactions: [] }));
  const chats = [
    { id: 'aa11', title: 'Lucas Brandt', group: false, peerKey: PEER, avatarId: null, lastText: 'GIFs 🎉', lastKind: 0, lastOutgoing: false, lastStatus: 3, lastTime: now - 7 * 60000, unread: 0, muted: false, pinned: false, favorite: false, online: true, status: 'online', typing: false },
  ];
  const handler = async (req) => {
    requests.push(req);
    const r = await files.handle(req);
    if (r !== undefined) return r;
    switch (req.t) {
      case 'profile':
        return { name: 'Anna', about: '', key: ME, shortId: 'abcd1234', avatarId: null };
      case 'chats':
        return { chats };
      case 'open':
        return { chat: req.chat, messages: req.chat === 'aa11' ? fresh() : [] };
      case 'more':
        return { chat: req.chat, messages: [] };
      case 'media':
        // Das Foto (verkleinert oder ganz – im Test dasselbe Bild), ebenso die Fotos der Übersicht.
        if (req.message === 'p1' || /^gp\d+$/.test(req.message)) return { mime: 'image/jpeg', data: v['clip.mp4'].thumb.toString('base64') };
        throw new Error('Nur auf dem Handy verfügbar');
      case 'gallery': {
        // „Medien, Links und Doks“ (Stufe 16) seitenweise wie DesktopApi.gallery – hier nur Fotos.
        const list = gallery.filter((m) => req.beforeTime == null || m.time < req.beforeTime || (m.time === req.beforeTime && m.id < req.beforeId));
        const limit = Math.min(200, Number(req.limit) || 60);
        return { chat: req.chat, items: req.tab === 'media' ? list.slice(0, limit) : [], more: req.tab === 'media' && list.length > limit, counts: req.beforeTime == null ? { media: gallery.length, docs: 0, links: 0, total: gallery.length } : undefined };
      }
      case 'read':
      case 'close':
      case 'typing':
        return {};
      default:
        throw new Error('Nur auf dem Handy');
    }
  };

  const log = fs.createWriteStream(path.join(dir, 'electron.log'));
  const env = { ...process.env, MESHUP_HIDDEN: '1', MESHUP_NO_TRAY: '1', MESHUP_NO_UPDATE: '1', MESHUP_PRINT_PAIRING: '1', MESHUP_DATA_DIR: dataDir, MESHUP_PORT: String(port) };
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
    await waitFor('Nachrichten', () => page.eval(`!!document.querySelector('#messages .msg[data-id="t1"]')`), 10000);
    await run(page, { shots, files, requests, pushMessages });
    check('Keine Fehler in der Oberfläche', page.problems.length === 0, page.problems.slice(0, 4).join(' | '));
  } catch (e) {
    check('Ablauf ohne Ausnahme', false, e.message);
    if (page) console.log('Meldungen der Oberfläche:', page.problems.slice(0, 8));
  } finally {
    files.stop();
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

/** Datei-Anfragen („media“ ohne Vorschaubild, fileInfo …) zu einer Nachricht. */
const asked = (requests, id, t) => requests.filter((r) => r.message === id && r.t === t);

async function run(page, { shots, files, requests, pushMessages }) {
  await page.eval(`document.getElementById('messages').scrollTop = 0`);
  // ---------------------------------------------------------------- GIF als Video
  const gvid = await waitFor(
    'GIF-Video läuft von selbst',
    () =>
      page.eval(`(() => {
        const box = document.querySelector('#messages [data-vid="gvid"]');
        const v = box?.querySelector('video');
        return v && !v.paused && v.currentTime > 0.2 ? { loop: v.loop, muted: v.muted, thumb: !!box.querySelector('img.vp-thumb')?.getAttribute('src'), gif: box.classList.contains('vp-gif'), label: box.querySelector('.vp-gif-label')?.hidden === false } : null;
      })()`),
    15000,
    100,
  );
  check('GIF als Video: Vorschaubild, dann stumm in Schleife von selbst', gvid.thumb && gvid.loop && gvid.muted && gvid.gif && gvid.label, JSON.stringify(gvid));
  check('GIF als Video: keine Anfrage „media“ nach der ganzen Datei', asked(requests, 'gvid', 'media').every((r) => r.thumb === true), JSON.stringify(asked(requests, 'gvid', 'media')));

  // ---------------------------------------------------------------- GIF-Dateien
  const gif = (id) =>
    page.eval(`(() => {
      const row = document.querySelector('#messages .msg[data-id="${id}"]');
      const img = row?.querySelector('.file-image img');
      return { image: !!img, src: img?.getAttribute('src') || '', w: img?.naturalWidth || 0, file: !!row?.querySelector('.attachment'), label: row?.querySelector('.file-image-size')?.textContent || '' };
    })()`);
  const gfile = await waitFor('GIF ohne Vorschaubild geladen', async () => {
    const s = await gif('gfile');
    return s.src.startsWith('meshup-media:') && s.w > 0 ? s : null;
  }, 15000, 100);
  check('GIF-Datei ohne Vorschaubild: läuft in der Blase (die Datei über fileInfo/fileChunk)', gfile.image && gfile.label === 'GIF' && asked(requests, 'gfile', 'fileChunk').length > 0, JSON.stringify(gfile));
  const gthumb = await waitFor('GIF mit Vorschaubild: am Ende die Datei', async () => {
    const s = await gif('gthumb');
    return s.src.startsWith('meshup-media:') && s.w > 0 ? s : null;
  }, 15000, 100);
  check('GIF-Datei mit Vorschaubild: erst das Vorschaubild, dann animiert', gthumb.image && asked(requests, 'gthumb', 'media').some((r) => r.thumb === true), JSON.stringify(gthumb));
  const animated = await page.eval(`(() => {
    // Animiert: Das GIF hat zehn Bilder – ein Bild-Element mit der Datei zeigt sie (naturalWidth wie das GIF).
    const img = document.querySelector('#messages .msg[data-id="gfile"] .file-image img');
    return { w: img.naturalWidth, h: img.naturalHeight };
  })()`);
  check('GIF-Datei: in voller Größe (240 × 180)', animated.w === 240 && animated.h === 180, JSON.stringify(animated));
  const gfar = await gif('gfar');
  check('GIF ohne Vorschaubild, noch nicht auf dem Handy: Dateizeile statt leerer Blase', !gfar.image && gfar.file, JSON.stringify(gfar));
  check('Keine Anfrage „media“ ohne Vorschaubild für GIF-Dateien', ['gfile', 'gthumb', 'gfar'].every((id) => asked(requests, id, 'media').every((r) => r.thumb === true)), JSON.stringify(requests.filter((r) => r.t === 'media')));
  await page.shot(shots, 'gif-chat');

  // ---------------------------------------------------------------- Neu zeichnen
  const before = { info: asked(requests, 'gfile', 'fileInfo').length, media: requests.filter((r) => r.t === 'media').length };
  for (let i = 0; i < 3; i++) {
    pushMessages();
    await sleep(300);
  }
  await page.eval(`renderConversation(); true`);
  await sleep(800);
  const after = { info: asked(requests, 'gfile', 'fileInfo').length, media: requests.filter((r) => r.t === 'media').length };
  check('Neu gezeichnet: keine weiteren Anfragen nach Datei oder Bildern', after.info === before.info && after.media === before.media, `${JSON.stringify(before)} → ${JSON.stringify(after)}`);
  const still = await gif('gfile');
  check('… und das GIF steht weiter da', still.src.startsWith('meshup-media:') && still.w > 0, JSON.stringify(still));

  // ---------------------------------------------------------------- Foto verkleinert
  const photo = requests.filter((r) => r.t === 'media' && r.message === 'p1');
  check('Foto in der Blase: verkleinert vom Handy (preview)', photo.length >= 1 && photo.every((r) => r.preview === 640), JSON.stringify(photo));

  // ---------------------------------------------------------------- Vollbild
  await page.eval(`openViewer('gfile'); true`);
  const viewerGif = await waitFor('GIF im Vollbild', () =>
    page.eval(`(() => { const img = document.querySelector('.viewer .v-body img'); return img && img.getAttribute('src')?.startsWith('meshup-media:') && img.naturalWidth > 0 ? { w: img.naturalWidth } : null; })()`),
  );
  check('Vollbild: GIF-Datei animiert (die Datei selbst)', viewerGif.w === 240, JSON.stringify(viewerGif));
  await page.shot(shots, 'gif-vollbild');
  await page.eval(`document.querySelector('.viewer')?.closeViewer?.() ?? document.querySelector('.viewer')?.remove(); true`);
  await sleep(300);
  await page.eval(`openViewer('gvid'); true`);
  const viewerVideo = await waitFor('GIF-Video im Vollbild', () =>
    page.eval(`(() => { const v = document.querySelector('.viewer video'); return v && !v.paused && v.currentTime > 0.2 ? { loop: v.loop, muted: v.muted } : null; })()`),
    15000,
    100,
  ).catch(async (e) => {
    console.log('Stand:', await page.eval(`(() => { const v = document.querySelector('.viewer video'); const box = document.querySelector('.viewer [data-vid]'); return JSON.stringify({ v: !!v, paused: v?.paused, t: v?.currentTime, src: v?.getAttribute('src'), cls: box?.className, err: v?.error?.code, rs: v?.readyState, want: VP.viewer?.wantPlay, state: VP.viewer?.state }); })()`));
    throw e;
  });
  check('Vollbild: GIF als Video stumm in Schleife', viewerVideo.loop && viewerVideo.muted, JSON.stringify(viewerVideo));
  await page.eval(`document.querySelector('.viewer')?.closeViewer?.() ?? document.querySelector('.viewer')?.remove(); true`);
  await sleep(300);
  await page.eval(`openViewer('p1'); true`);
  await waitFor('Foto im Vollbild', () => page.eval(`!!document.querySelector('.viewer .v-body img')?.naturalWidth`));
  const full = requests.filter((r) => r.t === 'media' && r.message === 'p1' && r.preview == null);
  check('Vollbild eines Fotos: das Foto selbst (ohne preview)', full.length === 1, JSON.stringify(full));
  await page.eval(`document.querySelector('.viewer')?.closeViewer?.(); true`);
  await sleep(300);

  // ---------------------------------------------------------------- Medien des Chats (Übersicht)
  await page.eval(`openGallery('media'); true`);
  await waitFor('erste Seite der Übersicht', () => page.eval(`document.querySelectorAll('#gallery-body .gallery-tile').length === 60`), 10000);
  await page.eval(`document.querySelector('#gallery-body .gallery-tile').__erste = true; true`);
  await sleep(800);
  const firstPage = requests.filter((r) => r.t === 'media' && /^gp/.test(r.message));
  check('Übersicht: nur sichtbare Kacheln geladen, verkleinert (preview)', firstPage.length > 0 && firstPage.length < 60 && firstPage.every((r) => r.preview === 640), `${firstPage.length} Anfragen`);
  for (let i = 0; i < 3; i++) {
    await page.eval(`(() => { const b = document.getElementById('gallery-body'); b.scrollTop = b.scrollHeight; b.dispatchEvent(new Event('scroll')); return true; })()`);
    await sleep(600);
  }
  await waitFor('alle Seiten der Übersicht', () => page.eval(`document.querySelectorAll('#gallery-body .gallery-tile').length === 130`), 10000);
  const kept = await page.eval(`document.querySelector('#gallery-body .gallery-tile').__erste === true`);
  check('Übersicht: weitere Seiten angehängt, vorhandene Kacheln bleiben', kept);
  const months = await page.eval(`[...document.querySelectorAll('#gallery-body .gallery-month')].map((m) => m.textContent)`);
  check('Übersicht: jeder Monat einmal, auch über Seiten hinweg', new Set(months).size === months.length && months.length >= 2, months.join(', '));
  void files;
}

main();
