'use strict';

/**
 * Ende-zu-Ende-Test „Ton und Speichern im Status“ am Computer ohne echtes Handy. Startet MeshUp unsichtbar (helles
 * Schema erzwungen) und koppelt ein simuliertes Handy (phone-sim.js) mit drei Status von Lucas: Video (mit ffmpeg
 * erzeugt, H.264 + AAC), Foto und Text. Geprüft wird über das DevTools-Protokoll:
 *
 *  - Lautsprecher-Symbol nur bei Video-Status; ohne eigene Wahl mit Ton,
 *  - Klick bzw. Taste M schaltet video.muted um und merkt es (localStorage), auch über ein Neuladen hinweg;
 *    Umschalt+M bzw. Rechtsklick → „Ton automatisch“ (mit Haken) stellt zurück auf automatisch,
 *  - sperrt der Browser Ton ohne Klick (Autoplay), läuft es stumm mit Symbol „stumm“, ein Klick schaltet den Ton ein,
 *  - „Speichern“: Video und Foto genau mit den Bytes vom Handy (das Video aus dem Zwischenspeicher, ohne neuen
 *    Download), Textstatus als PNG 1080 × 1920 in der Farbe des Status – alles in den Test-Ordner (MESHUP_SAVE_DIR).
 *
 *   node tools/story-media-e2e.js --dir <absoluter Datenordner> [--port 47512] [--debug-port 9512] [--keep] [--shots <Ordner>]
 */
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawn } = require('node:child_process');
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

  async shot(dir, name) {
    if (!dir) return;
    await this.light();
    await sleep(250);
    const r = await this.send('Page.captureScreenshot', { format: 'png' });
    fs.writeFileSync(path.join(dir, `${name}.png`), Buffer.from(r.data, 'base64'));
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
  const files = new DemoFiles();
  files.add('vid-1', { ...video, name: 'Status_vid-1.mp4', audio: true });

  const now = Date.now();
  const min = 60000;
  const lucas = 'a1'.repeat(32);
  const story = (id, o) => ({ id, kind: 2, text: '', background: '#0078D4', font: 0, w: 0, h: 0, ms: 0, created: now - 60 * min, expires: now + 20 * 60 * min, viewed: false, views: null, likes: null, liked: false, hasMedia: false, video: false, ...o });
  const stories = [
    story('vid-1', { kind: 1, video: true, hasMedia: true, w: video.w, h: video.h, ms: video.ms, text: 'Abendrunde im Park 🌳', created: now - 50 * min }),
    story('img-1', { kind: 0, hasMedia: true, w: 320, h: 180, text: 'Am See', created: now - 40 * min }),
    story('txt-1', { kind: 2, text: 'Wer hat Lust auf *Kino* heute Abend? 🍿', background: '#7B47B8', created: now - 30 * min }),
  ];
  const demo = demoHandler();
  const rpcs = [];
  const handler = async (req) => {
    rpcs.push(req);
    // Dateien eines Status kommen wie in DesktopApi.kt über {story} statt {message}.
    if (req.story && ['fileInfo', 'fileChunk', 'download'].includes(req.t)) {
      const r = await files.handle({ ...req, message: req.story });
      if (r !== undefined) return r;
    }
    switch (req.t) {
      case 'stories':
        return { authors: [{ key: lucas, mine: false, name: 'Lucas Brandt', avatarId: null, unseen: true, muted: false, stories }] };
      case 'storySeen':
        return {};
      case 'storyMedia':
        if (req.story === 'img-1') return { mime: 'image/jpeg', data: photo.toString('base64') };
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
      '… beschriftet „Ton ausschalten“ (Taste M und Umschalt+M im Hinweis)',
      s.label === 'Ton ausschalten' && s.title.startsWith('Ton ausschalten (M)\n') && s.title.includes('Umschalt+M'),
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

    // ------------------------------------------------------------ Zurück auf automatisch
    await clearToast();
    await page.key('M', { shift: true });
    s = await state();
    check('Umschalt+M: zurück auf automatisch – Eintrag weg, mit Ton', s.stored === null && s.muted === false && s.pressed === 'false', JSON.stringify(s));
    check('… Hinweis „Ton wieder automatisch“', (await toast()) === 'Ton wieder automatisch', await toast());
    await page.key('m');
    const soundMenu = async () => {
      await page.eval("document.querySelector('.story-viewer .sv-sound').dispatchEvent(new MouseEvent('contextmenu', { bubbles: true, cancelable: true }))");
      return page.eval(`(() => {
        const b = document.querySelector('.sv-sound-menu:not(.leaving) .sv-sound-auto');
        if (!b) return null;
        const r = b.getBoundingClientRect();
        const top = document.elementFromPoint(r.x + r.width / 2, r.y + r.height / 2);
        return { text: b.textContent, checked: b.getAttribute('aria-checked'), role: b.getAttribute('role'), onTop: !!top && b.contains(top), icon: getComputedStyle(b.querySelector('.icon')).visibility };
      })()`);
    };
    let menu = await soundMenu();
    check('Rechtsklick aufs Symbol (eigene Wahl stumm): „Ton automatisch“ ohne Haken, über dem Betrachter', menu?.text === 'Ton automatisch' && menu.checked === 'false' && menu.role === 'menuitemcheckbox' && menu.onTop && menu.icon === 'hidden', JSON.stringify(menu));
    await page.shot(shots, 'status-ton-automatisch-menue');
    await page.eval("document.querySelector('.sv-sound-menu:not(.leaving) .sv-sound-auto').click()");
    s = await state();
    check('… antippen: automatisch, mit Ton', s.stored === null && s.muted === false && s.pressed === 'false', JSON.stringify(s));
    menu = await soundMenu();
    check('Wieder Rechtsklick: mit Haken', menu?.checked === 'true' && menu.icon === 'visible', JSON.stringify(menu));
    await page.key('Escape');
    check('… Esc schließt nur das Menü, der Betrachter bleibt', await page.eval("!document.querySelector('.sv-sound-menu:not(.leaving)') && !!document.querySelector('.story-viewer:not(.leaving)')"));
    menu = await soundMenu();
    await page.eval("document.querySelector('.sv-sound-menu:not(.leaving) .sv-sound-auto').click()");
    s = await state();
    check('Abhaken hält fest, was zu hören ist (mit Ton, „on“)', s.stored === 'on' && s.muted === false, JSON.stringify(s));
    await page.key('m');
    s = await state();
    check('… danach wieder stumm per M (für die weiteren Prüfungen)', s.stored === 'off' && s.muted === true, JSON.stringify(s));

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
