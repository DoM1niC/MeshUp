'use strict';

/**
 * Ende-zu-Ende-Test „Ton und Speichern im Status“ am Computer ohne echtes Handy. Startet MeshUp unsichtbar (helles
 * Schema erzwungen) und koppelt ein simuliertes Handy (phone-sim.js) mit drei Status von Lucas: Video (mit ffmpeg
 * erzeugt, H.264 + AAC), Foto und Text. Geprüft wird über das DevTools-Protokoll:
 *
 *  - Lautsprecher-Symbol nur bei Video-Status; ohne eigene Wahl mit Ton,
 *  - Klick bzw. Taste M schaltet video.muted um und merkt es (localStorage), auch über ein Neuladen hinweg;
 *    ein Menü „Ton automatisch“ gibt es nicht mehr (Rechtsklick, Umschalt+M schaltet wie M),
 *  - sperrt der Browser Ton ohne Klick (Autoplay), läuft es stumm mit Symbol „stumm“, ein Klick schaltet den Ton ein,
 *  - „Speichern“: Video und Foto genau mit den Bytes vom Handy (das Video aus dem Zwischenspeicher, ohne neuen
 *    Download), Textstatus als PNG 1080 × 1920 in der Farbe des Status – alles in den Test-Ordner (MESHUP_SAVE_DIR),
 *  - Lesbarkeit auf Hellem: weißes Foto und fast weißes Video füllen den Rahmen, oben und unten liegt ein weicher
 *    Verlauf, Schrift und Symbole haben Schatten, die Balken einen dunklen Rand; Textstatus auf Weiß bzw. Gelb (aus
 *    WhatsApp) und eigene auf Hellgrau bekommen dunkle Bedienelemente und dunkle Schrift (auch im gespeicherten PNG);
 *    Überfahren eines Knopfs bleibt im hellen Schema dunkel hinterlegt,
 *  - „Erneut versuchen“ bei einem Video, das nicht geladen werden konnte (echte Mausklicks): Der Status bleibt stehen – auch
 *    gleich nach dem Fehler, nach erneutem Scheitern, beim Doppelklick und beim Klick auf den Ladekreis.
 *
 *   node tools/story-media-e2e.js --dir <absoluter Datenordner> [--port 47512] [--debug-port 9512] [--keep] [--shots <Ordner>]
 */
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawn, execFileSync } = require('node:child_process');
const { KeyPair } = require('../src/main/noise');
const { connectPhone, parsePairing, demoHandler, DemoFiles, makeDemoVideos } = require('./phone-sim');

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

/** Seite der Oberfläche über das DevTools-Protokoll (wie in story-e2e.js). */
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

  async key(key, { shift = false } = {}) {
    const codes = { Escape: [27, 'Escape'], ArrowRight: [39, 'ArrowRight'], m: [77, 'KeyM'], M: [77, 'KeyM'] };
    const [vk, code] = codes[key] || [0, key];
    const text = key.length === 1 ? key : undefined;
    const modifiers = shift ? 8 : 0;
    await this.send('Input.dispatchKeyEvent', { type: 'keyDown', key, code, text, modifiers, windowsVirtualKeyCode: vk, nativeVirtualKeyCode: vk });
    await this.send('Input.dispatchKeyEvent', { type: 'keyUp', key, code, modifiers, windowsVirtualKeyCode: vk, nativeVirtualKeyCode: vk });
    await sleep(80);
  }

  /** Helles Schema erzwingen (das System des Nutzers ist abends dunkel). */
  light() {
    return this.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: 'light' }] });
  }

  async shot(dir, name, dark = false) {
    if (!dir) return;
    if (dark) await this.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: 'dark' }] });
    else await this.light();
    await sleep(dark ? 400 : 250);
    const r = await this.send('Page.captureScreenshot', { format: 'png' });
    fs.writeFileSync(path.join(dir, `${name}${dark ? '-dunkel' : ''}.png`), Buffer.from(r.data, 'base64'));
    if (dark) await this.light();
  }

  close() {
    this.ws.close();
  }
}

/** Breite und Höhe aus dem IHDR einer PNG-Datei (null, wenn es keine ist). */
function pngSize(bytes) {
  const sig = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
  if (bytes.length < 24 || !bytes.subarray(0, 8).equals(sig) || bytes.toString('latin1', 12, 16) !== 'IHDR') return null;
  return { width: bytes.readUInt32BE(16), height: bytes.readUInt32BE(20) };
}

/**
 * Helle Medien mit ffmpeg: ein fast weißes Foto im Hochformat (1080 × 1920, verschneite Ebene mit ein paar grauen
 * Flecken) und ein fast weißes Video mit Ton (360 × 640, 4 s, weicher Verlauf Weiß–Hellgelb–Hellblau).
 */
function makeLightMedia(dir) {
  fs.mkdirSync(dir, { recursive: true });
  const ffmpeg = (args) => execFileSync('ffmpeg', ['-hide_banner', '-loglevel', 'error', '-y', ...args]);
  const photo = path.join(dir, 'weiss.jpg');
  const video = path.join(dir, 'hell.mp4');
  if (!fs.existsSync(photo)) {
    const boxes = ['x=0:y=1000:w=1080:h=40:color=0xDCE3EB', 'x=300:y=900:w=60:h=110:color=0x2E4636', 'x=700:y=930:w=45:h=80:color=0x6F8478'];
    ffmpeg(['-f', 'lavfi', '-i', 'color=c=white:s=1080x1920', '-frames:v', '1', '-vf', boxes.map((b) => `drawbox=${b}:t=fill`).join(','), '-q:v', '3', photo]);
  }
  if (!fs.existsSync(video)) {
    ffmpeg([
      ...['-f', 'lavfi', '-i', 'gradients=s=360x640:d=4:r=24:c0=0xFFFFFF:c1=0xFFF4CC:c2=0xEAF4FF:nb_colors=3:speed=0.015:seed=7'],
      ...['-f', 'lavfi', '-i', 'sine=frequency=660:sample_rate=48000', '-t', '4'],
      ...['-c:v', 'libx264', '-preset', 'veryfast', '-pix_fmt', 'yuv420p', '-movflags', '+faststart', '-c:a', 'aac', '-b:a', '64k', video],
    ]);
  }
  return { photo: fs.readFileSync(photo), video: { bytes: fs.readFileSync(video), w: 360, h: 640, ms: 4000 } };
}

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-story-media-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const dataDir = path.join(dir, 'data');
  fs.rmSync(dataDir, { recursive: true, force: true });
  const saveDir = path.join(dir, 'saved');
  fs.rmSync(saveDir, { recursive: true, force: true });
  fs.mkdirSync(saveDir, { recursive: true });
  const port = Number(arg('port', 47512));
  const debugPort = Number(arg('debug-port', 9512));
  const shots = arg('shots', null) ? path.resolve(arg('shots', null)) : null;
  if (shots) fs.mkdirSync(shots, { recursive: true });

  console.log('Video mit ffmpeg …');
  const v = makeDemoVideos(path.join(dir, 'videos'));
  const video = v['hoch.mp4'];
  const photo = v['clip.mp4'].thumb;
  const light = makeLightMedia(path.join(dir, 'videos'));
  const files = new DemoFiles();
  files.add('vid-1', { ...video, name: 'Status_vid-1.mp4', audio: true });
  files.add('vid-light', { ...light.video, name: 'Status_vid-light.mp4', audio: true });
  // Kommt langsam vom Handy: Der Betrachter ist zu, bevor es da ist (darf dann nicht im Hintergrund spielen).
  files.add('vid-slow', { ...video, name: 'Status_vid-slow.mp4', audio: true, delayMs: 1500 });

  const now = Date.now();
  const min = 60000;
  const lucas = 'a1'.repeat(32);
  const story = (id, o) => ({ id, kind: 2, text: '', background: '#0078D4', font: 0, w: 0, h: 0, ms: 0, created: now - 60 * min, expires: now + 20 * 60 * min, viewed: false, views: null, likes: null, liked: false, hasMedia: false, video: false, ...o });
  const stories = [
    story('vid-1', { kind: 1, video: true, hasMedia: true, w: video.w, h: video.h, ms: video.ms, text: 'Abendrunde im Park 🌳', created: now - 50 * min }),
    story('img-1', { kind: 0, hasMedia: true, w: 320, h: 180, text: 'Am See', created: now - 40 * min }),
    story('txt-1', { kind: 2, text: 'Wer hat Lust auf *Kino* heute Abend? 🍿', background: '#7B47B8', created: now - 30 * min }),
    story('vid-slow', { kind: 1, video: true, hasMedia: true, w: video.w, h: video.h, ms: video.ms, text: 'Langsam', created: now - 5 * min }),
  ];
  // Helles: weißes Foto, fast weißes Video, Textstatus aus WhatsApp auf Weiß und Gelb – und eigene mit Aufrufen.
  const mia = 'b2'.repeat(32);
  const me = 'ab'.repeat(32);
  const wa = { network: 'whatsapp', netLabel: 'WhatsApp', canLike: false };
  const lightStories = [
    story('img-white', { kind: 0, hasMedia: true, w: 1080, h: 1920, text: 'Neuschnee über Nacht ❄️', created: now - 28 * min }),
    story('vid-light', { kind: 1, video: true, hasMedia: true, w: light.video.w, h: light.video.h, ms: light.video.ms, text: 'Morgenlicht ☀️', created: now - 26 * min }),
    story('txt-white', { kind: 2, text: 'Heute ganz in Weiß 🤍', background: '#FFFFFF', created: now - 24 * min, ...wa }),
    story('txt-yellow', { kind: 2, text: 'Sonne satt! 🌻', background: '#FFEB3B', font: 1, created: now - 22 * min, ...wa }),
  ];
  const ownStories = [
    story('own-white', { kind: 0, hasMedia: true, w: 1080, h: 1920, text: 'Winterspaziergang ⛄', created: now - 20 * min, viewed: true, views: 3, likes: 1 }),
    story('own-light', { kind: 2, text: 'Gruß vom Handy 📱', background: '#E0E0E0', created: now - 18 * min, viewed: true, views: 2, likes: 0, ...wa, alsoNet: true }),
  ];
  // Paul: ein Video, das erst nicht zu holen ist (retry.fails Versuche), dahinter noch ein Status. Je Fall eine neue ID, sonst
  // läge es schon im Zwischenspeicher.
  const paul = 'c3'.repeat(32);
  const retry = { n: 0, fails: 0, delayMs: 0 };
  const paulStories = () => [
    story(`vid-retry-${retry.n}`, { kind: 1, video: true, hasMedia: true, w: video.w, h: video.h, ms: video.ms, text: '', created: now - 9 * min }),
    story('txt-after', { text: 'Danach', created: now - 8 * min }),
    story('txt-last', { text: 'Und noch einer', created: now - 7 * min }),
  ];
  const demo = demoHandler();
  const rpcs = [];
  const handler = async (req) => {
    rpcs.push(req);
    if (req.t === 'fileInfo' && /^vid-retry-/.test(req.story || '')) {
      if (retry.fails > 0) {
        retry.fails--;
        throw new Error('Nur auf dem Handy verfügbar');
      }
      files.add(req.story, { ...video, name: `Status_${req.story}.mp4`, audio: true, delayMs: retry.delayMs });
    }
    // Dateien eines Status kommen wie in DesktopApi.kt über {story} statt {message}.
    if (req.story && ['fileInfo', 'fileChunk', 'download'].includes(req.t)) {
      const r = await files.handle({ ...req, message: req.story });
      if (r !== undefined) return r;
    }
    switch (req.t) {
      case 'stories':
        return {
          authors: [
            { key: lucas, mine: false, name: 'Lucas Brandt', avatarId: null, unseen: true, muted: false, stories },
            { key: mia, mine: false, name: 'Mia Krüger', avatarId: null, unseen: true, muted: false, stories: lightStories },
            { key: paul, mine: false, name: 'Paul Wolf', avatarId: null, unseen: true, muted: false, stories: paulStories() },
            { key: me, mine: true, name: 'Anna', avatarId: null, unseen: false, muted: false, stories: ownStories },
          ],
        };
      case 'storySeen':
        return {};
      case 'storyMedia':
        if (req.story === 'img-1') return { mime: 'image/jpeg', data: photo.toString('base64') };
        if (req.story === 'img-white' || req.story === 'own-white') return { mime: 'image/jpeg', data: light.photo.toString('base64') };
        throw new Error('Kein Foto');
      default:
        return demo(req);
    }
  };

  const log = fs.createWriteStream(path.join(dir, 'electron.log'));
  const env = { ...process.env, MESHUP_HIDDEN: '1', MESHUP_NO_TRAY: '1', MESHUP_NO_UPDATE: '1', MESHUP_PRINT_PAIRING: '1', MESHUP_DATA_DIR: dataDir, MESHUP_PORT: String(port), MESHUP_SAVE_DIR: saveDir };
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
    phone = await connectPhone({
      address: `127.0.0.1:${port}`,
      desktopKey: link.key,
      identity: KeyPair.generate(),
      secret: link.secret,
      name: 'Simuliertes Handy',
      handler,
      features: { calls: 1, api: 12, appVersion: '0.1.sim' },
    });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.light();
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1100, height: 760, deviceScaleFactor: 1, mobile: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true'), 15000);
    await page.eval("localStorage.removeItem('storySound')");

    const open = async (id) => {
      await page.eval('loadStories()');
      await waitFor('Status geladen', () => page.eval(`(S.stories || []).some((a) => a.stories.some((s) => s.id === '${id}'))`));
      await page.eval(`openStoryViewer('${lucas}', '${id}')`);
    };
    const state = () =>
      page.eval(`(() => {
        const v = document.querySelector('.story-viewer .sv-stage video');
        const b = document.querySelector('.story-viewer .sv-sound');
        const shown = !!b && b.isConnected && !!b.closest('.sv-head');
        return { video: !!v, muted: v ? v.muted : null, playing: v ? !v.paused && v.readyState >= 2 : null, sound: shown, pressed: shown ? b.getAttribute('aria-pressed') : null,
          title: shown ? b.title : null, label: shown ? b.getAttribute('aria-label') : null, save: !!document.querySelector('.story-viewer .sv-head .sv-save'),
          stored: localStorage.getItem('storySound'), text: document.querySelector('.story-viewer .sv-text')?.textContent || null,
          img: !!document.querySelector('.story-viewer .sv-stage img') };
      })()`);
    const toast = () => page.eval("(() => { const t = document.getElementById('toast'); return t && !t.hidden ? t.textContent : ''; })()");
    const clearToast = () => page.eval("(() => { const t = document.getElementById('toast'); if (t) { t.hidden = true; t.textContent = ''; } })()");
    const hold = () => page.eval("document.querySelector('.sv-stage').dispatchEvent(new PointerEvent('pointerdown'))");
    const savedFiles = () => fs.readdirSync(saveDir).sort();
    const chunks = () => files.log.filter((e) => e.t === 'fileChunk').length;

    // ------------------------------------------------------------ Ohne eigene Wahl: mit Ton
    await open('vid-1');
    let s = await waitFor('Video läuft', async () => {
      const x = await state();
      return x.video && x.playing ? x : null;
    }, 15000);
    check('Video-Status: Lautsprecher-Symbol oben, ohne eigene Wahl mit Ton', s.sound && s.muted === false && s.pressed === 'false' && s.stored === null, JSON.stringify(s));
    check(
      '… beschriftet „Ton ausschalten“ (Taste M im Hinweis)',
      s.label === 'Ton ausschalten' && s.title === 'Ton ausschalten (M)',
      JSON.stringify({ label: s.label, title: s.title }),
    );
    check('… und „Speichern“ im Kopf', s.save);
    await page.shot(shots, 'status-video-mit-ton');

    // ------------------------------------------------------------ Klick und Taste M, gemerkt
    await hold();
    await page.eval("document.querySelector('.story-viewer .sv-sound').click()");
    s = await state();
    check('Klick aufs Symbol: stumm, gemerkt („off“)', s.muted === true && s.pressed === 'true' && s.stored === 'off' && s.label === 'Ton einschalten', JSON.stringify(s));
    await page.shot(shots, 'status-video-stumm');
    await page.key('m');
    s = await state();
    check('Taste M: wieder mit Ton, gemerkt („on“)', s.muted === false && s.stored === 'on' && s.pressed === 'false', JSON.stringify(s));
    await page.key('m');
    s = await state();
    check('Taste M noch einmal: stumm', s.muted === true && s.stored === 'off', JSON.stringify(s));

    // ------------------------------------------------------------ Keine Automatik mehr (wie bei WhatsApp)
    await page.eval("document.querySelector('.story-viewer .sv-sound').dispatchEvent(new MouseEvent('contextmenu', { bubbles: true, cancelable: true }))");
    check('Rechtsklick aufs Symbol: kein Menü „Ton automatisch“ mehr', await page.eval("!document.querySelector('.sv-sound-menu')"));
    await page.key('M', { shift: true });
    s = await state();
    check('Umschalt+M schaltet nur um wie M (mit Ton, „on“)', s.muted === false && s.stored === 'on', JSON.stringify(s));
    await page.key('m');
    s = await state();
    check('… und wieder stumm per M (für die weiteren Prüfungen)', s.stored === 'off' && s.muted === true, JSON.stringify(s));

    // ------------------------------------------------------------ Speichern: Video aus dem Zwischenspeicher
    await clearToast();
    const before = chunks();
    await page.eval("document.querySelector('.story-viewer .sv-save').click()");
    // Erst der Hinweis heißt „fertig geschrieben“.
    const t1 = await waitFor('Hinweis', toast, 10000);
    const mp4 = savedFiles().find((f) => f.endsWith('.mp4'));
    check('Video gespeichert als MeshUp_Status_….mp4 mit den Bytes vom Handy', /^MeshUp_Status_\d{8}_\d{6}\.mp4$/.test(mp4) && fs.readFileSync(path.join(saveDir, mp4)).equals(video.bytes), mp4);
    check('… aus dem Zwischenspeicher, ohne das Video neu zu laden', chunks() === before, `${chunks() - before} neue Stücke`);
    check('… mit Hinweis „Gespeichert: …“', t1.startsWith('Gespeichert: ') && t1.endsWith(mp4), t1);

    // ------------------------------------------------------------ Foto und Text: kein Symbol, Speichern
    await page.key('ArrowRight');
    s = await waitFor('Foto', async () => {
      const x = await state();
      return x.img ? x : null;
    });
    check('Foto-Status: kein Lautsprecher-Symbol, aber „Speichern“', !s.sound && s.save, JSON.stringify(s));
    await page.key('m');
    check('Taste M beim Foto ändert nichts', (await state()).stored === 'off');
    await hold();
    await clearToast();
    await page.eval("document.querySelector('.story-viewer .sv-save').click()");
    await waitFor('Hinweis', toast, 8000);
    const jpg = savedFiles().find((f) => f.endsWith('.jpg'));
    check('Foto gespeichert als MeshUp_Status_….jpg mit den Bytes vom Handy', /^MeshUp_Status_\d{8}_\d{6}\.jpg$/.test(jpg) && fs.readFileSync(path.join(saveDir, jpg)).equals(photo), jpg);

    await page.key('ArrowRight');
    s = await waitFor('Text', async () => {
      const x = await state();
      return x.text ? x : null;
    });
    check('Text-Status: kein Lautsprecher-Symbol, aber „Speichern“', !s.sound && s.save, JSON.stringify(s));
    await hold();
    await page.shot(shots, 'status-text-betrachter');
    await clearToast();
    await page.eval("document.querySelector('.story-viewer .sv-save').click()");
    await waitFor('Hinweis', toast, 8000);
    const png = savedFiles().find((f) => f.endsWith('.png'));
    const pngBytes = fs.readFileSync(path.join(saveDir, png));
    const size = pngSize(pngBytes);
    check('Text gespeichert als PNG 1080 × 1920', /^MeshUp_Status_\d{8}_\d{6}\.png$/.test(png) && size?.width === 1080 && size?.height === 1920, `${png} ${JSON.stringify(size)}`);
    if (shots) fs.copyFileSync(path.join(saveDir, png), path.join(shots, 'status-text-als-bild.png'));
    // Inhalt des Bildes: Ecke in der Farbe des Status, in der Mitte weißer Text.
    const pixels = await page.eval(`(async () => {
      const s = S.stories[0].stories.find((x) => x.id === 'txt-1');
      const bytes = await textStoryImage(s);
      const bmp = await createImageBitmap(new Blob([bytes], { type: 'image/png' }));
      const c = new OffscreenCanvas(bmp.width, bmp.height);
      const ctx = c.getContext('2d');
      ctx.drawImage(bmp, 0, 0);
      const corner = [...ctx.getImageData(10, 10, 1, 1).data];
      const band = ctx.getImageData(0, 700, bmp.width, 520).data;
      let white = 0;
      for (let i = 0; i < band.length; i += 4) if (band[i] > 240 && band[i + 1] > 240 && band[i + 2] > 240) white++;
      return { corner, white };
    })()`);
    check('… Hintergrund in der Farbe des Status (#7B47B8)', pixels.corner[0] === 0x7b && pixels.corner[1] === 0x47 && pixels.corner[2] === 0xb8, JSON.stringify(pixels.corner));
    check('… mit weißem Text in der Mitte', pixels.white > 5000, `${pixels.white} weiße Pixel`);
    await page.key('Escape');

    // ------------------------------------------------------------ Neu laden: Wahl bleibt
    await page.eval('location.reload()');
    await sleep(500);
    await waitFor('wieder verbunden', () => page.eval('S.app?.connected === true'), 15000);
    await page.light();
    await open('vid-1');
    s = await waitFor('Video nach dem Neuladen', async () => {
      const x = await state();
      return x.video && x.playing ? x : null;
    }, 15000);
    check('Nach dem Neuladen: gemerkt stumm', s.muted === true && s.pressed === 'true' && s.stored === 'off', JSON.stringify(s));
    await page.key('Escape');

    // ------------------------------------------------------------ Autoplay-Sperre des Browsers
    await page.eval(`(() => {
      localStorage.removeItem('storySound');
      window.__play = HTMLMediaElement.prototype.play;
      HTMLMediaElement.prototype.play = function () {
        return this.muted ? window.__play.call(this) : Promise.reject(new DOMException('Ton ohne Klick gesperrt', 'NotAllowedError'));
      };
    })()`);
    await open('vid-1');
    s = await waitFor('Video stumm trotz „automatisch“', async () => {
      const x = await state();
      return x.video && x.playing ? x : null;
    }, 15000);
    check('Autoplay mit Ton gesperrt: läuft stumm, Symbol „stumm“, Wahl bleibt automatisch', s.muted === true && s.pressed === 'true' && s.stored === null, JSON.stringify(s));
    await page.shot(shots, 'status-video-autoplay-gesperrt');
    await page.eval("document.querySelector('.story-viewer .sv-sound').click()");
    s = await state();
    check('… ein Klick schaltet den Ton ein', s.muted === false && s.pressed === 'false' && s.stored === 'on' && s.playing, JSON.stringify(s));
    await page.eval('HTMLMediaElement.prototype.play = window.__play');
    await page.key('Escape');

    // ------------------------------------------------------------ Geschlossen heißt still
    // Ein Video, das erst nach dem Schließen vom Handy kommt, und „Pause aus“ beim Verlassen des Antwortfelds während des
    // Schließens spielten früher unsichtbar im Hintergrund (losgelöstes <video>).
    await page.eval(`(() => {
      window.__detached = 0;
      window.__play2 = HTMLMediaElement.prototype.play;
      HTMLMediaElement.prototype.play = function () {
        if (!this.isConnected) window.__detached++;
        return window.__play2.call(this);
      };
    })()`);
    await page.eval(`openStoryViewer('${lucas}', 'vid-slow')`);
    await sleep(400);
    await page.key('Escape');
    await sleep(6000);
    let quiet = await page.eval(`({ detached: window.__detached, viewer: !!document.querySelector('.story-viewer:not(.leaving)') })`);
    check('Status zu, bevor das Video vom Handy da ist: es spielt nicht im Hintergrund', quiet.detached === 0 && !quiet.viewer, JSON.stringify(quiet));
    await open('vid-1');
    await waitFor('Video läuft wieder', async () => ((await state()).playing ? true : null), 15000);
    await page.eval("document.querySelector('.story-viewer .sv-reply input')?.focus()");
    await page.key('Escape');
    await sleep(300);
    if (await page.eval("!!document.querySelector('.story-viewer:not(.leaving)')")) await page.key('Escape');
    await sleep(1500);
    quiet = await page.eval(`({ detached: window.__detached, viewer: !!document.querySelector('.story-viewer:not(.leaving)') })`);
    check('… und nach dem Schließen aus dem Antwortfeld heraus ebenso', quiet.detached === 0 && !quiet.viewer, JSON.stringify(quiet));
    await page.eval('HTMLMediaElement.prototype.play = window.__play2');

    // ------------------------------------------------------------ „Erneut versuchen“ bleibt beim Status
    // Mit echten Mausklicks: Geblättert wird bei pointerup auf der Bühne, das löst element.click() nicht aus.
    const STAGE = '.story-viewer:not(.leaving) .sv-stage';
    const mouse = async (sel, { times = 1, gap = 80 } = {}) => {
      const p = await page.eval(`(() => { const r = document.querySelector('${sel}').getBoundingClientRect(); return { x: r.x + r.width / 2, y: r.y + r.height / 2 }; })()`);
      await page.send('Input.dispatchMouseEvent', { type: 'mouseMoved', ...p });
      for (let i = 1; i <= times; i++) {
        if (i > 1) await sleep(gap);
        await page.send('Input.dispatchMouseEvent', { type: 'mousePressed', button: 'left', clickCount: i, ...p });
        await sleep(30);
        await page.send('Input.dispatchMouseEvent', { type: 'mouseReleased', button: 'left', clickCount: i, ...p });
      }
    };
    /** Welcher Status (0 = das Video) und was auf der Bühne steht. */
    const shown = () =>
      page.eval(`(() => {
        const st = document.querySelector('${STAGE}');
        if (!st) return 'zu';
        const n = [...st.parentNode.querySelectorAll('.sv-seg')].findIndex((x) => x.classList.contains('on'));
        const v = st.querySelector('video');
        return n + (v ? (v.paused ? ' Video steht' : ' Video läuft') : st.querySelector('.pill') ? ' Fehler' : st.querySelector('.spinner') ? ' lädt' : ' anderes');
      })()`);
    const openFailed = async (fails, delayMs = 0) => {
      Object.assign(retry, { n: retry.n + 1, fails, delayMs });
      const id = `vid-retry-${retry.n}`;
      await page.eval('loadStories()');
      await waitFor('Status geladen', () => page.eval(`(S.stories || []).some((a) => a.stories.some((s) => s.id === '${id}'))`));
      await page.eval(`openStoryViewer('${paul}', '${id}')`);
      await waitFor('Hinweis „Erneut versuchen“', async () => (await shown()) === '0 Fehler');
    };
    const playing = () => waitFor('Video läuft nach „Erneut versuchen“', async () => (await shown()) === '0 Video läuft', 5000).then(() => true, () => false);

    await openFailed(1);
    await page.shot(shots, 'status-video-erneut-versuchen');
    await mouse(`${STAGE} .pill`);
    check('„Erneut versuchen“: das Video lädt und läuft, der Status bleibt', await playing(), await shown());
    await page.key('Escape');

    await openFailed(1);
    await mouse(`${STAGE} .pill`);
    check('… auch beim Klick gleich nach dem Fehler', await playing(), await shown());
    await page.key('Escape');

    await openFailed(3);
    const seen = [];
    for (let i = 0; i < 3; i++) {
      await waitFor('wieder der Hinweis', async () => /Fehler|anderes/.test(await shown()));
      seen.push(await shown());
      if (/Fehler/.test(seen.at(-1))) await mouse(`${STAGE} .pill`);
    }
    check('… scheitert es wieder, lässt es sich gleich noch einmal versuchen', seen.every((x) => x === '0 Fehler') && (await playing()), `${seen.join(', ')} → ${await shown()}`);
    await page.key('Escape');

    await openFailed(1);
    await mouse(`${STAGE} .pill`, { times: 2 });
    check('… Doppelklick: der zweite Klick blättert nicht weiter (Video sofort da)', await playing(), await shown());
    await page.key('Escape');

    await openFailed(1, 8000);
    await mouse(`${STAGE} .pill`, { times: 2 });
    await sleep(800);
    await mouse(STAGE);
    // Länger als ein Status gezeigt wird (STORY_SHOW_MS): Beim Laden steht die Zeit still.
    await sleep(6600);
    check('… Klick auf den Ladekreis: weder sofort noch nach Ablauf der Anzeigezeit beim nächsten Status', (await shown()) === '0 lädt', await shown());
    check('… danach läuft das Video', await playing(), await shown());
    await page.key('ArrowRight');
    await waitFor('nächster Status', async () => (await shown()) === '1 anderes', 2000).catch(() => {});
    check('Pfeiltaste blättert weiter wie bisher', (await shown()) === '1 anderes', await shown());
    await page.key('Escape');

    // ------------------------------------------------------------ Helles: Bedienelemente bleiben lesbar
    // Farben und Schatten, wie sie berechnet ankommen; Helligkeit als relative Leuchtdichte (0 schwarz … 1 weiß).
    const chrome = () =>
      page.eval(`(() => {
        const f = document.querySelector('.story-viewer:not(.leaving) .sv-frame');
        if (!f) return null;
        const parse = (c) => { const m = /rgba?\\(([^)]+)\\)/.exec(c || ''); return m ? m[1].split(',').map((x) => parseFloat(x)) : null; };
        const lum = (c) => {
          const v = parse(c);
          if (!v) return null;
          const [r, g, b] = v.slice(0, 3).map((x) => x / 255).map((x) => (x <= 0.04045 ? x / 12.92 : ((x + 0.055) / 1.055) ** 2.4));
          return Math.round((0.2126 * r + 0.7152 * g + 0.0722 * b) * 1000) / 1000;
        };
        const css = (el, pseudo) => getComputedStyle(el, pseudo);
        const name = f.querySelector('.sv-who b');
        const close = [...f.querySelectorAll('.sv-head .icon-btn')].pop();
        const media = f.querySelector('.sv-stage img, .sv-stage video');
        const fr = f.getBoundingClientRect();
        const mr = media ? media.getBoundingClientRect() : null;
        const head = f.querySelector('.sv-head').getBoundingClientRect();
        const fill = f.querySelector('.sv-bars .sv-seg.on i');
        const track = f.querySelector('.sv-bars .sv-seg > span');
        const input = f.querySelector('.sv-reply input');
        const views = f.querySelector('.sv-views');
        const text = f.querySelector('.sv-text');
        const caption = f.querySelector('.sv-caption');
        const foot = f.querySelector('.sv-foot');
        const cr = caption ? caption.getBoundingClientRect() : null;
        const ft = foot.getBoundingClientRect();
        return {
          onLight: f.classList.contains('sv-on-light'),
          name: lum(css(name).color),
          nameShadow: css(name).textShadow,
          icon: lum(css(close).color),
          iconShadow: css(close.querySelector('.icon')).filter,
          topScrim: css(f, '::before').backgroundImage,
          bottomScrim: css(foot, '::before').backgroundImage,
          fill: fill ? lum(css(fill).backgroundColor) : null,
          trackShadow: css(track).boxShadow,
          input: input ? lum(css(input).color) : null,
          views: views ? lum(css(views).color) : null,
          viewsShadow: views ? css(views).textShadow : null,
          text: text ? lum(css(text).color) : null,
          caption: caption ? lum(css(caption).color) : null,
          captionShadow: caption ? css(caption).textShadow : null,
          // Die Bildunterschrift steht über dem Antwortfeld, nicht darunter versteckt.
          captionAboveFoot: cr ? cr.bottom <= ft.bottom + 1 && (foot.contains(caption) || cr.bottom <= ft.top + 1) : null,
          mediaBehindHead: mr ? mr.top <= head.top + 1 : null,
          mediaInFrame: mr ? mr.top >= fr.top - 1 && mr.bottom <= fr.bottom + 1 && mr.left >= fr.left - 1 && mr.right <= fr.right + 1 : null,
        };
      })()`);
    const openLight = async (key, id, what) => {
      await page.eval('loadStories()');
      await waitFor('Status geladen', () => page.eval(`(S.stories || []).some((a) => a.stories.some((s) => s.id === '${id}'))`));
      await page.eval(`openStoryViewer('${key}', '${id}')`);
      return waitFor(
        what,
        async () => {
          const ready = await page.eval(
            "(() => { const st = document.querySelector('.story-viewer:not(.leaving) .sv-stage'); if (!st) return false; const img = st.querySelector('img'); const v = st.querySelector('video'); return !!(st.querySelector('.sv-text') || (img && img.complete && img.naturalWidth) || (v && v.readyState >= 2)); })()",
          );
          return ready ? chrome() : null;
        },
        15000,
      );
    };
    const onMedia = (x) =>
      !!x && !x.onLight && x.name > 0.9 && x.icon > 0.9 && x.nameShadow !== 'none' && /drop-shadow/.test(x.iconShadow) && /gradient/.test(x.topScrim) && /gradient/.test(x.bottomScrim) && x.trackShadow !== 'none';
    const darkChrome = (x) => !!x && x.onLight && x.name < 0.1 && x.icon < 0.1 && (x.fill === null || x.fill < 0.1) && x.text < 0.1;
    await page.light();
    // Der Hinweis vom Speichern davor soll nicht über den Bildschirmfotos liegen.
    await clearToast();

    let c = await openLight(mia, 'img-white', 'weißes Foto');
    await hold();
    check('Weißes Foto: füllt den Rahmen hinter Kopf und Antwortfeld, ragt nicht hinaus', c.mediaInFrame && c.mediaBehindHead, JSON.stringify(c));
    check('… oben und unten weicher Verlauf, weiße Schrift und Symbole mit Schatten, Balken mit Rand', onMedia(c), JSON.stringify(c));
    check('… Bildunterschrift über dem Antwortfeld, weiß mit Schatten', c.caption > 0.9 && c.captionShadow !== 'none' && c.captionAboveFoot, JSON.stringify(c));
    check('… Antwortfeld weiß beschriftet', c.input > 0.9, JSON.stringify(c));
    await page.shot(shots, 'hell-foto-weiss');
    await page.shot(shots, 'hell-foto-weiss', true);
    // Überfahren im hellen Schema: Knöpfe bleiben dunkel hinterlegt (nicht die helle Farbe der Listen).
    const closeBox = await page.eval(
      "(() => { const b = [...document.querySelectorAll('.story-viewer .sv-head .icon-btn')].pop().getBoundingClientRect(); return { x: b.x + b.width / 2, y: b.y + b.height / 2 }; })()",
    );
    await page.send('Input.dispatchMouseEvent', { type: 'mouseMoved', x: closeBox.x, y: closeBox.y });
    await sleep(300);
    const hover = await page.eval(
      "(() => { const b = [...document.querySelectorAll('.story-viewer .sv-head .icon-btn')].pop(); const m = /rgba?\\(([^)]+)\\)/.exec(getComputedStyle(b).backgroundColor); const v = m ? m[1].split(',').map(Number) : [0, 0, 0, 0]; return { hover: b.matches(':hover'), alpha: v.length > 3 ? v[3] : 1, color: getComputedStyle(b).color }; })()",
    );
    check('Überfahren im hellen Schema: Knopf halbdurchsichtig hinterlegt, Symbol bleibt weiß', hover.hover && hover.alpha <= 0.3 && /255, 255, 255/.test(hover.color), JSON.stringify(hover));
    await page.shot(shots, 'hell-foto-weiss-ueberfahren');
    await page.send('Input.dispatchMouseEvent', { type: 'mouseMoved', x: 5, y: 5 });
    await page.key('Escape');

    c = await openLight(mia, 'vid-light', 'fast weißes Video');
    await hold();
    const soundShadow = await page.eval("getComputedStyle(document.querySelector('.story-viewer .sv-sound .icon')).filter");
    check('Fast weißes Video: im Rahmen, Verlauf und Schatten wie beim Foto, Lautsprecher mit Schatten', c.mediaInFrame && onMedia(c) && /drop-shadow/.test(soundShadow), JSON.stringify({ ...c, soundShadow }));
    await page.shot(shots, 'hell-video');
    await page.key('Escape');

    c = await openLight(mia, 'txt-white', 'Textstatus auf Weiß');
    await hold();
    const badge = await page.eval("!!document.querySelector('.story-viewer .sv-who .net-badge')");
    check('Textstatus auf Weiß (aus WhatsApp): dunkle Schrift, Symbole, Balken und Antwortfeld', darkChrome(c) && c.input < 0.1 && badge, JSON.stringify({ ...c, badge }));
    check('… ohne dunklen Verlauf', c.topScrim === 'none' && c.bottomScrim === 'none', JSON.stringify(c));
    await page.shot(shots, 'hell-text-weiss');
    await page.shot(shots, 'hell-text-weiss', true);
    // Gespeichert wie angezeigt: dunkler Text auf Weiß.
    const whitePng = await page.eval(`(async () => {
      const s = S.stories.find((a) => a.key === '${mia}').stories.find((x) => x.id === 'txt-white');
      const bytes = await textStoryImage(s);
      const bmp = await createImageBitmap(new Blob([bytes], { type: 'image/png' }));
      const cv = new OffscreenCanvas(bmp.width, bmp.height);
      const ctx = cv.getContext('2d');
      ctx.drawImage(bmp, 0, 0);
      const band = ctx.getImageData(0, 700, bmp.width, 520).data;
      let dark = 0;
      for (let i = 0; i < band.length; i += 4) if (band[i] < 60 && band[i + 1] < 60 && band[i + 2] < 60) dark++;
      return dark;
    })()`);
    check('… gespeichert als PNG mit dunkler Schrift', whitePng > 3000, `${whitePng} dunkle Pixel`);
    await page.key('ArrowRight');
    c = await waitFor('Textstatus auf Gelb', async () => {
      const x = await chrome();
      return x && x.text !== null && (await page.eval("document.querySelector('.story-viewer .sv-text')?.textContent || ''")).includes('Sonne') ? x : null;
    });
    await hold();
    check('Textstatus auf Gelb: ebenso dunkel', darkChrome(c) && c.input < 0.1, JSON.stringify(c));
    await page.shot(shots, 'hell-text-gelb');
    await page.key('Escape');

    c = await openLight(me, 'own-white', 'eigenes weißes Foto');
    await hold();
    check('Eigenes weißes Foto: „Aufrufe“ weiß mit Schatten über dem Verlauf', onMedia(c) && c.views > 0.9 && c.viewsShadow !== 'none', JSON.stringify(c));
    await page.shot(shots, 'hell-eigenes-foto');
    await page.key('ArrowRight');
    c = await waitFor('eigener Textstatus auf Hellgrau', async () => {
      const x = await chrome();
      return x && x.text !== null ? x : null;
    });
    await hold();
    const posted = await page.eval("document.querySelector('.story-viewer .sv-who span')?.textContent || ''");
    check('Eigener Textstatus auf Hellgrau (in WhatsApp gepostet): „Aufrufe“ und Kopf dunkel', darkChrome(c) && c.views < 0.1 && /in WhatsApp gepostet/.test(posted), JSON.stringify({ ...c, posted }));
    await page.shot(shots, 'hell-eigener-text');
    await page.shot(shots, 'hell-eigener-text', true);
    await page.key('Escape');

    c = await openLight(lucas, 'txt-1', 'Textstatus auf Lila');
    check('Textstatus auf kräftiger Farbe (Lila): weiße Schrift und Symbole wie bisher', !c.onLight && c.text > 0.9 && c.name > 0.9 && c.icon > 0.9, JSON.stringify(c));
    await page.key('Escape');

    check('Der Verfasser erfährt nichts: keine Anfrage außer Status, Gesehen, Foto und Dateistücken', rpcs.filter((r) => /^story/.test(r.t)).every((r) => ['stories', 'storySeen', 'storyMedia'].includes(r.t)), [...new Set(rpcs.map((r) => r.t))].join(', '));
    const problems = page.problems.filter((p) => !/Electron Security Warning/.test(p));
    check('Keine Fehler oder Warnungen in der Oberfläche', problems.length === 0, problems.slice(0, 5).join(' | '));
  } finally {
    phone?.close();
    page?.close();
    child.kill('SIGTERM');
    const done = await Promise.race([exited.then(() => true), sleep(5000).then(() => false)]);
    if (!done) child.kill('SIGKILL');
    log.end();
    if (!process.argv.includes('--keep') && !arg('dir', null)) fs.rmSync(dir, { recursive: true, force: true });
  }
  const failed = results.filter((r) => !r.ok);
  console.log(`\n${results.length - failed.length}/${results.length} Prüfungen bestanden`);
  return failed.length ? 1 : 0;
}

main().then(
  (code) => process.exit(code),
  (e) => {
    console.error('Abbruch:', e.message);
    process.exit(2);
  },
);
