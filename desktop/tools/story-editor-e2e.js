'use strict';

/**
 * Ende-zu-Ende-Test des Status-Editors am Computer (renderer/storyeditor.js) ohne echtes Handy – samt Bildschirmfotos. Startet
 * MeshUp unsichtbar und koppelt ein simuliertes Handy (phone-sim.js, Stufe 68) mit Stickern, fremden Status und festen Antworten
 * für Wetter und Musik. Bedient wird über das DevTools-Protokoll mit echten Maus- und Tastaturereignissen:
 *
 *  - Foto: Text mit Farbe, Größe und Kasten, Emoji, Sticker, weiteres Foto, Stift/Marker/Neon/Radierer, Ziehen (Einrasten,
 *    Papierkorb), Mausrad, Griffe, Tastatur, Klick auf einen Text schreibt ihn neu, Zuschneiden nur ohne Ebenen,
 *  - Farbfläche: schlichter Text geht als Textstatus hinaus; zweiter Text (Klick daneben), Schriften, Schnitt, Ausrichtung,
 *    Neon, eigene Farbe, Verlauf; ein Link steht in der Bildunterschrift,
 *  - Wetterkarte (Suche, zuletzt gewählte Orte, Standort des Handys, ausgeschaltet) und Musikkarte (Lieblingssongs, Suche,
 *    Ausschnitt), Antippen wechselt breit und 1:1, der Ausschnitt läuft in Schleife und geht als „music“ mit,
 *  - Rückfrage vor dem Verwerfen,
 *  - das gesendete Bild gleicht der Vorschau im Editor (Bildpunkte verglichen), bei Videos das Bild darüber,
 *  - der Grafikprozess stürzt ab: Editor und fertiges Bild zeigen danach noch alles,
 *  - ältere Handys: Fotos und Farbflächen gehen immer; Stufe 67 Videos nur mit dem bisherigen Umfang, Stufe 39 Videos ohne,
 *  - Status-Übersicht mit Ringen je Status und Filter-Chips, Betrachter (Balken, Kopf, Antwortfeld).
 *
 *   node tools/story-editor-e2e.js [--dir <absoluter Datenordner>] [--shots <Ordner>] [--port 47647] [--debug-port 9647]
 *
 * Bildschirmfotos (mit --shots): editor-*, list-*, viewer-*, dazu sent-* (was beim Handy ankam) zum Vergleichen.
 */
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawn } = require('node:child_process');
const { KeyPair } = require('../src/main/noise');
const { connectPhone, parsePairing, demoHandler, demoStoryAuthors } = require('./phone-sim');
const { PAINT_SOURCE } = require('./screens-paint');
const { giveFiles } = require('./page-files');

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

/** Seite der Oberfläche über das DevTools-Protokoll (wie in story-e2e.js), dazu Maus und Tastatur. */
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

  /** Mittelpunkt eines Elements (CSS-Selektor) im Fenster. */
  async center(selector) {
    return waitFor(`Element ${selector}`, () => this.eval(`(() => { const e = document.querySelector(${JSON.stringify(selector)}); if (!e) return null; const r = e.getBoundingClientRect(); return { x: r.left + r.width / 2, y: r.top + r.height / 2, w: r.width, h: r.height, left: r.left, top: r.top }; })()`), 5000);
  }

  async mouse(type, x, y, extra = {}) {
    await this.send('Input.dispatchMouseEvent', { type, x, y, button: type === 'mouseMoved' && !extra.buttons ? 'none' : 'left', clickCount: type === 'mouseMoved' ? 0 : 1, ...extra });
  }

  async click(x, y, clickCount = 1) {
    await this.mouse('mouseMoved', x, y);
    await this.mouse('mousePressed', x, y, { clickCount });
    await this.mouse('mouseReleased', x, y, { clickCount });
    await sleep(60);
  }

  async clickOn(selector) {
    const c = await this.center(selector);
    await this.click(c.x, c.y);
    return c;
  }

  /** Ziehen mit gedrückter Maus über die Punkte [[x, y], …]. */
  async drag(points) {
    const [x0, y0] = points[0];
    await this.mouse('mouseMoved', x0, y0);
    await this.mouse('mousePressed', x0, y0);
    for (const [x, y] of points.slice(1)) {
      await this.mouse('mouseMoved', x, y, { buttons: 1 });
      await sleep(8);
    }
    const [x1, y1] = points.at(-1);
    await this.mouse('mouseReleased', x1, y1);
    await sleep(60);
  }

  async wheel(x, y, deltaY, shift = false) {
    await this.send('Input.dispatchMouseEvent', { type: 'mouseWheel', x, y, deltaX: 0, deltaY, modifiers: shift ? 8 : 0 });
    await sleep(60);
  }

  async key(key, { code = key, modifiers = 0, vk = 0 } = {}) {
    const vks = { ' ': 32, Escape: 27, ArrowRight: 39, ArrowDown: 40, ArrowUp: 38, ArrowLeft: 37, Home: 36, Enter: 13, Tab: 9, Delete: 46, Backspace: 8, z: 90 };
    const k = vk || vks[key] || 0;
    await this.send('Input.dispatchKeyEvent', { type: 'rawKeyDown', key, code, modifiers, windowsVirtualKeyCode: k, nativeVirtualKeyCode: k });
    await this.send('Input.dispatchKeyEvent', { type: 'keyUp', key, code, modifiers, windowsVirtualKeyCode: k, nativeVirtualKeyCode: k });
    await sleep(80);
  }

  async type(text) {
    await this.send('Input.insertText', { text });
    await sleep(60);
  }

  async theme(dark) {
    await this.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: dark ? 'dark' : 'light' }] });
    await sleep(350);
  }

  /** Bildschirmfoto in hell und dunkel: <name>-light.png, <name>-dark.png. */
  async shots(dir, name, themes = ['light', 'dark']) {
    if (!dir) return;
    for (const theme of themes) {
      await this.theme(theme === 'dark');
      const r = await this.send('Page.captureScreenshot', { format: 'png' });
      const file = path.join(dir, `${name}-${theme}.png`);
      fs.writeFileSync(file, Buffer.from(r.data, 'base64'));
      console.log(`  📷 ${file}`);
    }
    await this.theme(false);
  }

  close() {
    this.ws.close();
  }
}

/** Den Grafikprozess abstürzen lassen (Chromium startet ihn gleich neu) und warten, bis die Seite wieder zeichnet. */
async function crashGpu(debugPort) {
  const { webSocketDebuggerUrl } = await (await fetch(`http://127.0.0.1:${debugPort}/json/version`)).json();
  const ws = new WebSocket(webSocketDebuggerUrl);
  await new Promise((resolve, reject) => {
    ws.onopen = resolve;
    ws.onerror = reject;
  });
  ws.send(JSON.stringify({ id: 1, method: 'Browser.crashGpuProcess' }));
  await sleep(3000);
  ws.close();
}

/** Ebenen des gezeigten Teils (item.story) – über den Entwurf an der Sendeansicht. */
const DRAFT = "(() => { const d = window.__lastDraft; return d ? { fill: d.fill || null, layers: d.layers.map((l) => ({ id: l.id, kind: l.kind, text: l.text, sticker: l.sticker || null, x: l.x, y: l.y, scale: l.scale, rotation: l.rotation, size: l.size, color: l.color, highlight: l.highlight, format: l.format, square: l.square, w: l.w, h: l.h })), strokes: d.strokes.map((s) => ({ color: s.color, width: s.width, brush: s.brush, n: s.points.length })), history: d.history.size } : null; })()";

/**
 * Was der Editor gerade zeigt, in der Größe der Bühne: Foto bzw. Farbfläche, darüber die Ebenen. over: nur die Ebenen (Video).
 * → window.__seen (Canvas)
 */
const SEEN = (over) => `(() => {
  const layer = document.querySelector('.ste-layer canvas');
  const c = document.createElement('canvas');
  c.width = layer.width;
  c.height = layer.height;
  const g = c.getContext('2d');
  const img = document.querySelector('.ste-media img');
  if (${!over} && img) g.drawImage(img, 0, 0, c.width, c.height);
  g.drawImage(layer, 0, 0);
  window.__seen = c;
  return { w: c.width, h: c.height };
})()`;

/** Vergleich mit einem gesendeten Bild (base64), auf dieselbe Größe gebracht: mittlere und größte Abweichung je 16er-Kachel (0…255). */
const DIFF = (b64, mime) => `(async () => {
  const seen = window.__seen;
  const sent = await createImageBitmap(new Blob([Uint8Array.from(atob(${JSON.stringify(b64)}), (c) => c.charCodeAt(0))], { type: ${JSON.stringify(mime)} }));
  const c = document.createElement('canvas');
  c.width = seen.width;
  c.height = seen.height;
  const g = c.getContext('2d');
  g.imageSmoothingQuality = 'high';
  g.drawImage(sent, 0, 0, c.width, c.height);
  // Durchsichtiges auf Grau, damit auch die Deckkraft zählt.
  const flat = (from) => {
    const f = document.createElement('canvas');
    f.width = seen.width;
    f.height = seen.height;
    const x = f.getContext('2d');
    x.fillStyle = '#808080';
    x.fillRect(0, 0, f.width, f.height);
    x.drawImage(from, 0, 0);
    return x.getImageData(0, 0, f.width, f.height).data;
  };
  const a = flat(seen);
  const b = flat(c);
  let sum = 0;
  const tiles = new Map();
  for (let i = 0; i < a.length; i += 4) {
    const d = (Math.abs(a[i] - b[i]) + Math.abs(a[i + 1] - b[i + 1]) + Math.abs(a[i + 2] - b[i + 2])) / 3;
    sum += d;
    const p = i / 4;
    const key = Math.floor((p % seen.width) / 16) + ',' + Math.floor(p / seen.width / 16);
    tiles.set(key, (tiles.get(key) || 0) + d / 256);
  }
  return { mean: Math.round((sum / (a.length / 4)) * 100) / 100, tile: Math.round(Math.max(...tiles.values()) * 10) / 10, sent: [sent.width, sent.height] };
})()`;

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-story-editor-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47647));
  const debugPort = Number(arg('debug-port', 9647));
  const shots = arg('shots', null);
  if (shots) fs.mkdirSync(shots, { recursive: true });
  const log = fs.createWriteStream(path.join(dir, 'electron.log'));
  const env = { ...process.env, MESHUP_HIDDEN: '1', MESHUP_NO_TRAY: '1', MESHUP_NO_UPDATE: '1', MESHUP_PRINT_PAIRING: '1', MESHUP_DATA_DIR: path.join(dir, 'data'), MESHUP_PORT: String(port) };
  delete env.ELECTRON_RUN_AS_NODE;
  const child = spawn(require('electron'), [ROOT, `--remote-debugging-port=${debugPort}`, '--lang=de', '--mute-audio'], { env, stdio: ['ignore', 'pipe', 'pipe'] });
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
    let send = () => {};
    const handler = demoHandler(null, null, null, (m) => send(m));
    handler.addStickerDemo();
    // Fremde Status: Lucas (einer gesehen, einer neu) und Oma Gerda über WhatsApp – die Übersicht zeigt dann Filter-Chips.
    handler.storyAuthors.push(...demoStoryAuthors());
    handler.storyAuthors[0].stories[0].viewed = true;
    let refuse = false; // das nächste „storyPost“ scheitert
    const identity = KeyPair.generate();
    phone = await connectPhone({ address: `127.0.0.1:${port}`, desktopKey: link.key, identity, secret: link.secret, name: 'Simuliertes Handy', handler: (m, ...rest) => {
      if (m.t !== 'storyPost' || !refuse) return handler(m, ...rest);
      refuse = false;
      throw Object.assign(new Error('Nicht genug Speicher'), { code: 'TOOL_FAILED' });
    }, features: { calls: 1, api: 68, appVersion: '0.1.sim68' } });
    send = (m) => phone.send(m);
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 820, deviceScaleFactor: 1, mobile: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true && S.app?.phoneApi === 68'), 15000);
    // Der Ladebildschirm liegt über allem, bis die Chatliste da ist (boot.js).
    await waitFor('Ladebildschirm weg', () => page.eval("!document.getElementById('boot') && S.chats.length > 0"), 15000);
    await page.eval('MeshMotion.setEnabled(false)');
    await page.eval(PAINT_SOURCE);
    const lake = await page.eval("window.__paint.scene('lake', 1080, 1440, 11)");
    // Der Entwurf des gezeigten Teils – nur für den Test lesbar (am Element der Sendeansicht).
    const open = async () => {
      await page.eval(`(() => {
        showSection('status');
        const raw = atob(${JSON.stringify(lake)});
        const bytes = Uint8Array.from(raw, (c) => c.charCodeAt(0));
        const file = { bytes, name: 'see.jpg', size: bytes.length, mime: 'image/jpeg', url: URL.createObjectURL(new Blob([bytes], { type: 'image/jpeg' })) };
        openSendView({ items: [attachment(file)], status: true });
      })()`);
      await waitFor('Editor', () => page.eval("(() => { const i = document.querySelector('.send-dialog.sd-status .sd-stage .ste-media img'); return !!i && i.complete && i.naturalWidth > 0 && document.querySelector('.ste-layer').clientWidth > 0; })()"), 8000);
      await sleep(300);
    };
    // Den Entwurf des gezeigten Teils liest der Test über MeshStoryEditor.draftOf (derselbe, an dem der Editor arbeitet).
    await page.eval(`(() => {
      const orig = openSendView;
      window.openSendView = (opts) => {
        window.__lastDraft = opts?.items?.[0] ? MeshStoryEditor.draftOf(opts.items[0]) : null;
        return orig(opts);
      };
    })()`);
    await open();

    const T = { photo: '.ste-tool-photo', emoji: '.ste-tool-emoji', text: '.ste-tool-text', draw: '.ste-tool-draw', fill: '.ste-tool-fill', music: '.ste-tool-music', weather: '.ste-tool-weather' };
    const draft = () => page.eval(DRAFT);
    const kinds = async () => (await draft()).layers.map((l) => l.kind).join(',');
    const labels = () => page.eval("[...document.querySelectorAll('.sd-head .ste-tool')].map((b) => b.getAttribute('aria-label'))");
    const has = (selector) => page.eval(`!!document.querySelector(${JSON.stringify(selector)})`);
    const writing = () => waitFor('Text schreiben', () => page.eval("document.activeElement?.classList.contains('ste-input')"), 5000);
    /** Mitte einer Ebene im Fenster. */
    const at = async (l) => {
      const f = await page.center('.ste-layer');
      return [f.left + l.x * f.w, f.top + l.y * f.h];
    };
    const layer = async (kind) => (await draft()).layers.find((l) => l.kind === kind);
    /** Senden und auf den Eintrag am Handy warten. */
    const post = async (click = '.sd-send .send') => {
      const n = handler.storyPosts.length;
      await page.clickOn(click);
      await waitFor('gepostet', () => handler.storyPosts.length > n, 15000);
      await waitFor('Ansicht zu', () => page.eval("!document.querySelector('.send-dialog:not(.leaving)')"), 5000);
      return handler.storyPosts.at(-1);
    };
    /** Das Bild des zuletzt geposteten eigenen Status, so wie es beim Handy ankam. */
    const sentImage = async () => {
      const own = (await handler({ t: 'stories' })).authors.find((a) => a.mine).stories.at(-1);
      return { id: own.id, ...handler.storyImages.get(own.id) };
    };
    const keepSent = (name, bytes, ext) => shots && fs.writeFileSync(path.join(shots, `sent-${name}.${ext}`), bytes);
    /** Vorschau und Ergebnis: dieselbe Zeichenroutine, also höchstens Rundung und JPEG dazwischen. */
    const same = async (name, bytes, mime) => {
      const d = await page.eval(DIFF(Buffer.from(bytes).toString('base64'), mime));
      check(`${name}: gesendet wird, was der Editor zeigt`, d.mean < 4 && d.tile < 40, JSON.stringify(d));
      return d;
    };
    const openCanvas = async () => {
      await page.eval("showSection('status'); textStatusDialog()");
      await writing();
      await sleep(150);
    };

    // ------------------------------------------------------------ Aussehen wie in der App
    const look = await page.eval(`(() => {
      const v = document.querySelector('.send-dialog.sd-status');
      const tools = [...v.querySelectorAll('.sd-head .ste-tool')].map((b) => ({ label: b.getAttribute('aria-label'), disabled: b.disabled }));
      return { bg: getComputedStyle(v).backgroundColor, tools, caption: !!v.querySelector('.sd-capbox .sd-caption'), pill: v.querySelector('.sd-audience .sd-pill')?.textContent, send: !!v.querySelector('.sd-send .send') };
    })()`);
    check('Status-Editor schwarz wie in der App', look.bg === 'rgb(0, 0, 0)', look.bg);
    check(
      'Oben: Schließen links, rechts die Werkzeuge in der Reihenfolge der App, alle frei (Stufe 68)',
      JSON.stringify(look.tools.map((x) => x.label)) === JSON.stringify(['Schließen', 'Musik hinzufügen', 'Wetter hinzufügen', 'Foto hinzufügen', 'Emojis und Sticker', 'Text', 'Zeichnen', 'Zuschneiden und drehen']) && look.tools.every((x) => !x.disabled),
      JSON.stringify(look.tools),
    );
    check('Unten Bildunterschrift, Empfänger und Senden', look.caption && /^Status/.test(look.pill || '') && look.send, JSON.stringify(look));
    const head = await page.eval(`(() => {
      const r = (e) => { const b = e.getBoundingClientRect(); return { x: Math.round(b.left), y: Math.round(b.top), w: Math.round(b.width), h: Math.round(b.height) }; };
      const h = document.querySelector('.send-dialog .sd-head');
      return { head: r(h), tools: [...h.querySelectorAll('.ste-tool')].map(r), width: innerWidth };
    })()`);
    const inHead = head.tools.every((b) => b.y >= head.head.y && b.y + b.h <= head.head.y + head.head.h && b.y === head.tools[0].y);
    check('Werkzeuge im Kopf: Schließen links, die anderen rechts in einer Reihe', inHead && head.tools[0].x < 40 && head.tools.slice(1).every((b) => b.x > head.width / 2), JSON.stringify(head));

    // ------------------------------------------------------------ Text auf dem Foto
    await page.clickOn(T.text);
    await writing();
    await page.type('Sommer am See ☀️');
    check('Reiter unten: Schrift, Schnitt, Farbe, Effekt – auf einem Foto ohne Hintergrund', JSON.stringify(await page.eval("[...document.querySelectorAll('.ste-tab')].map((b) => b.getAttribute('aria-label'))")) === JSON.stringify(['Schrift', 'Schnitt und Ausrichtung', 'Textfarbe', 'Effekt']), JSON.stringify(await page.eval("[...document.querySelectorAll('.ste-tab')].map((b) => b.getAttribute('aria-label'))")));
    await page.clickOn('.ste-tab-color');
    await page.clickOn('.ste-color[aria-label="Gelb"]');
    await page.clickOn('.ste-tab-effect');
    await page.clickOn('.ste-kind-box');
    const size = await page.center('.ste-text .ste-size');
    await page.click(size.x, size.top + size.h * 0.32);
    await sleep(150);
    await page.shots(shots, 'editor-text', ['dark']);
    await page.clickOn('.ste-text .ste-done');
    let d = await draft();
    const text = d?.layers.find((l) => l.kind === 'text');
    check('Text als Ebene: gelb, größer, Kasten', !!text && text.text === 'Sommer am See ☀️' && text.color === 0xfffdd835 && text.size > 1.3 && text.highlight.kind === 'box', JSON.stringify(text));
    check('Nach „Fertig“ wieder Kopf und Bildunterschrift', await page.eval("!document.querySelector('.send-dialog').classList.contains('ste-mode') && getComputedStyle(document.querySelector('.sd-head')).visibility === 'visible'"));

    // ------------------------------------------------------------ Ziehen: rastet in der Mitte ein
    const frame = await page.center('.ste-layer');
    let [tx, ty] = await at(text);
    await page.drag([[tx, ty], [tx + 20, ty - 40], [tx + 40, ty - 90], [tx + 3, ty - 0.27 * frame.h]]);
    const moved = await layer('text');
    check('Text nach oben gezogen, waagerecht in der Mitte eingerastet', moved.y < text.y - 0.15 && moved.x === 0.5, JSON.stringify({ x: moved.x, y: moved.y }));

    // ------------------------------------------------------------ Emoji und Sticker
    await page.clickOn(T.emoji);
    await waitFor('Emoji-Auswahl', () => has('.emoji-panel .ep-cell'), 5000);
    await page.type('sonnenbrille');
    await sleep(200);
    await page.key('Enter');
    await waitFor('Emoji auf dem Bild', () => layer('emoji'), 3000);
    const [ex0, ey0] = await at(await layer('emoji'));
    const ex = frame.left + frame.w * 0.26;
    const ey = frame.top + frame.h * 0.6;
    await page.drag([[ex0, ey0], [ex0 - 40, ey0 + 40], [ex, ey]]);
    for (let i = 0; i < 4; i++) await page.wheel(ex, ey, -100);
    await page.clickOn(T.emoji);
    await waitFor('Emoji-Auswahl', () => has('.emoji-panel .ep-kinds'), 5000);
    await page.clickOn('.emoji-panel .ep-kinds [data-kind="sticker"]');
    await waitFor('Sticker', () => has('.emoji-panel .stk-cell img'), 8000);
    check('Sticker-Reiter wählt für den Status – ohne „Erstellen“', !(await has('.emoji-panel .stk-create')));
    await sleep(300);
    await page.shots(shots, 'editor-stickers', ['dark']);
    await page.clickOn('.emoji-panel .stk-cell');
    await waitFor('Sticker auf dem Bild', () => layer('sticker'), 5000);
    check('Emoji und Sticker als Ebenen', (await kinds()) === 'text,emoji,sticker', await kinds());
    // Sticker nach rechts, mit Umschalt + Mausrad drehen; danach das Emoji anfassen – es kommt nach vorn.
    const [sx, sy] = await at(await layer('sticker'));
    const st = [frame.left + frame.w * 0.7, frame.top + frame.h * 0.64];
    await page.drag([[sx, sy], [sx + 30, sy + 30], st]);
    for (let i = 0; i < 3; i++) await page.wheel(...st, 100, true);
    await page.drag([[ex, ey], [ex + 4, ey + 4], [ex + 8, ey + 10]]);
    let sticker = await layer('sticker');
    check('Mausrad vergrößert das Emoji', (await layer('emoji')).scale > 1.3, String((await layer('emoji')).scale));
    check('Umschalt + Mausrad dreht den Sticker', Math.abs(sticker.rotation) >= 10, String(sticker.rotation));
    check('Die bewegte Ebene liegt vorn (wie in der App)', (await kinds()) === 'text,sticker,emoji', await kinds());
    await page.click(...(await at(sticker)));
    const rot = await page.center('.ste-select .ste-h.rotate');
    const before = sticker.rotation;
    await page.drag([[rot.x, rot.y], [rot.x + 20, rot.y + 4], [rot.x + 45, rot.y + 18]]);
    sticker = await layer('sticker');
    check('Griff oben dreht die gewählte Ebene', sticker.rotation !== before, `${before} → ${sticker.rotation}`);

    // ------------------------------------------------------------ Papierkorb
    // Ein zweites Emoji in den Papierkorb ziehen.
    await page.clickOn(T.emoji);
    await waitFor('Emoji-Auswahl', () => has('.emoji-panel .ep-kinds'), 5000);
    // Der zuletzt gewählte Reiter (Sticker) bleibt wie in der App.
    await page.clickOn('.emoji-panel .ep-kinds [data-kind="emoji"]');
    await waitFor('Emojis', () => page.eval("document.querySelector('.emoji-panel .ep-cell')?.getClientRects().length > 0"), 5000);
    await sleep(200);
    await page.clickOn('.emoji-panel .ep-cell');
    await waitFor('zweites Emoji', async () => (await draft()).layers.filter((l) => l.kind === 'emoji').length === 2, 3000);
    await page.key('Escape');
    const extra = (await draft()).layers.at(-1);
    const [bx, by] = await at(extra);
    const bin = [frame.left + frame.w / 2, frame.top + frame.h * 0.94];
    await page.mouse('mouseMoved', bx, by);
    await page.mouse('mousePressed', bx, by);
    await page.mouse('mouseMoved', bx + 30, by + 60, { buttons: 1 });
    await page.mouse('mouseMoved', ...bin, { buttons: 1 });
    await sleep(120);
    const trash = await page.eval("(() => { const e = document.querySelector('.ste-trash'); return { shown: !e.hidden, over: e.classList.contains('over') }; })()");
    await page.shots(shots, 'editor-trash', ['dark']);
    await page.mouse('mouseReleased', ...bin);
    await sleep(100);
    check('Papierkorb erscheint beim Ziehen, darüber losgelassen ist die Ebene weg', trash.shown && trash.over && (await draft()).layers.filter((l) => l.kind === 'emoji').length === 1 && (await page.eval("document.querySelector('.ste-trash').hidden")), JSON.stringify(trash));

    // ------------------------------------------------------------ Zeichnen: Stift, Marker, Neon, Radierer
    await page.clickOn(T.draw);
    await waitFor('Zeichnen', () => page.eval("document.querySelector('.send-dialog').classList.contains('ste-mode-draw') && document.querySelectorAll('.ste-brush').length === 4"), 3000);
    const wave = (y) => Array.from({ length: 41 }, (_, i) => [frame.left + frame.w * (0.12 + i * 0.019), frame.top + frame.h * (y + 0.02 * Math.sin(i / 3))]);
    await page.clickOn('.ste-panel .ste-color[aria-label="Pink"]');
    const width = await page.center('.ste-size');
    await page.click(width.x, width.top + width.h * 0.3);
    await page.drag(wave(0.78));
    await page.clickOn('.ste-brush.marker');
    await page.clickOn('.ste-panel .ste-color[aria-label="Gelb"]');
    await page.drag(wave(0.84));
    await page.clickOn('.ste-brush.neon');
    await page.clickOn('.ste-panel .ste-color[aria-label="Blau"]');
    await page.drag(wave(0.9));
    await page.clickOn('.ste-brush.eraser');
    check('Der Radierer hat keine Farbe', await page.eval("document.querySelector('.ste-palette').inert === true"));
    await page.drag([[frame.left + frame.w * 0.5, frame.top + frame.h * 0.74], [frame.left + frame.w * 0.5, frame.top + frame.h * 0.82], [frame.left + frame.w * 0.5, frame.top + frame.h * 0.95]]);
    await page.shots(shots, 'editor-draw', ['dark']);
    await page.clickOn('.ste-bar .ste-done');
    d = await draft();
    check('Vier Striche mit Pinsel und Breite', d.strokes.map((s) => s.brush).join(',') === 'pen,marker,neon,eraser' && d.strokes[0].color === 0xffec407a && d.strokes[0].width > 0.012, JSON.stringify(d.strokes));

    // ------------------------------------------------------------ Tastatur: Tab, Entf, Strg+Z; Klick auf den Text
    await page.eval("document.querySelector('.ste-layer').focus()");
    await page.key('Tab');
    const selected = await page.eval("document.querySelector('.ste-layer').getAttribute('aria-label')");
    check('Tab wählt die erste Ebene (vorgelesen)', /Text „Sommer am See/.test(selected), selected);
    const count = d.layers.length;
    for (let i = 1; i < count; i++) await page.key('Tab');
    const lastKind = d.layers.at(-1).kind;
    await page.key('Delete');
    d = await draft();
    check('Entf entfernt die gewählte (die vorderste)', d.layers.length === count - 1, JSON.stringify(d.layers.map((l) => l.kind)));
    await page.key('z', { code: 'KeyZ', modifiers: 2 });
    d = await draft();
    check('Strg+Z holt sie zurück', d.layers.length === count && d.layers.at(-1).kind === lastKind, JSON.stringify(d.layers.map((l) => l.kind)));
    const now = await labels();
    check('Zuschneiden nur ohne Ebenen, dafür Rückgängig im Kopf', !now.includes('Zuschneiden und drehen') && now.includes('Rückgängig'), JSON.stringify(now));
    const t2 = await layer('text');
    await page.click(...(await at(t2)));
    await waitFor('Text neu schreiben', () => page.eval("document.activeElement?.classList.contains('ste-input') && document.activeElement.value.startsWith('Sommer')"), 3000);
    await page.key('Escape');
    check('Klick auf den Text schreibt ihn neu, Escape übernimmt', !(await has('.ste-text')) && (await has('.send-dialog')));
    check('… danach ist er gewählt', await page.eval("!document.querySelector('.ste-select').hidden"));
    await page.shots(shots, 'editor');
    await page.key('Escape');
    check('Escape hebt erst die Auswahl auf', await page.eval("!!document.querySelector('.send-dialog') && document.querySelector('.ste-select').hidden"));

    // ------------------------------------------------------------ Rückfrage vor dem Verwerfen
    await page.key('Escape');
    await waitFor('Rückfrage', () => page.eval("/Status verwerfen/.test(document.querySelector('.overlay:not(.send-dialog) .dialog')?.textContent || '')"), 3000);
    await sleep(200);
    await page.shots(shots, 'editor-discard', ['dark']);
    await page.eval("[...document.querySelectorAll('.overlay:not(.send-dialog) .dialog button')].find((b) => /Weiter/.test(b.textContent)).click()");
    await sleep(250);
    check('„Weiter bearbeiten“: alles noch da', (await has('.send-dialog')) && (await draft()).layers.length === count);

    // ------------------------------------------------------------ Foto posten: fertiges Bild wie die Vorschau
    await page.eval("document.querySelector('.sd-caption').focus()");
    await page.type('Abends am See');
    await page.eval(SEEN(false));
    let sent = await post();
    check('„storyPost“ als fertiges Foto mit Bildunterschrift, ohne Ebenen als Daten', sent.kind === 'image' && sent.mime === 'image/jpeg' && sent.caption === 'Abends am See' && !('overlays' in sent) && !('strokes' in sent), JSON.stringify(sent));
    let img = await sentImage();
    keepSent('foto', img.data, 'jpg');
    const first = await same('Foto', img.data, img.mime);
    check('… in der Auflösung des Fotos', first.sent.join('x') === '1080x1440', first.sent.join('x'));

    // ------------------------------------------------------------ Übersicht und Betrachter
    await page.eval("showSection('status'); loadStories()");
    await waitFor('Übersicht', () => page.eval("document.querySelectorAll('#sidebar .story-ring.seg').length >= 3"), 8000);
    const list = await page.eval(`(() => {
      const rows = [...document.querySelectorAll('#sidebar .chat-row')].map((r) => ({ title: r.querySelector('.title')?.textContent, arcs: r.querySelectorAll('.story-ring-arcs path').length, on: r.querySelectorAll('.story-ring-arcs path.on').length }));
      const chips = [...document.querySelectorAll('#sidebar .story-filters button')].map((b) => b.textContent);
      return { rows, chips };
    })()`);
    check('Ringe je Status wie in der App: Lucas 2 Bögen, einer neu', list.rows.some((r) => r.title === 'Lucas Brandt' && r.arcs === 2 && r.on === 1), JSON.stringify(list.rows));
    check('Filter-Chips Alle, MeshUp, WhatsApp', JSON.stringify(list.chips) === JSON.stringify(['Alle', 'MeshUp', 'WhatsApp']), JSON.stringify(list.chips));
    await page.eval("(() => { const t = document.getElementById('toast'); if (t) t.hidden = true; })()");
    await sleep(200);
    await page.shots(shots, 'list');
    await page.eval("[...document.querySelectorAll('#sidebar .story-filters button')].find((b) => b.textContent === 'WhatsApp').click()");
    const filtered = await page.eval("[...document.querySelectorAll('#sidebar .chat-row:not(.my-status) .title')].map((x) => x.textContent)");
    check('Chip „WhatsApp“ zeigt nur Status von dort', JSON.stringify(filtered) === JSON.stringify(['Oma Gerda']), JSON.stringify(filtered));
    await page.eval("[...document.querySelectorAll('#sidebar .story-filters button')][0].click()");
    await page.eval(`openStoryViewer(S.stories.find((a) => a.mine).key, ${JSON.stringify(img.id)})`);
    await waitFor('Betrachter mit Foto', () => page.eval("(() => { const i = document.querySelector('.story-viewer .sv-stage > img'); return !!i && i.complete && i.naturalWidth > 0; })()"), 8000);
    await page.eval("(() => { const v = document.querySelector('.story-viewer'); v.dispatchEvent(new Event('pointerdown')); })()");
    await sleep(400);
    await page.shots(shots, 'viewer-own');
    await page.key('Escape');
    await page.eval("openStoryViewer('a1'.repeat(32))");
    await waitFor('Betrachter Lucas', () => page.eval("document.querySelector('.story-viewer .sv-who b')?.textContent === 'Lucas Brandt'"), 5000);
    await sleep(300);
    await page.shots(shots, 'viewer');
    await page.key('Escape');

    // ------------------------------------------------------------ Farbfläche: schlichter Text ist ein Textstatus
    await openCanvas();
    check('Status ohne Foto öffnet sich zum Schreiben, mit „Hintergrund“ als fünftem Reiter', await has('.ste-text.on-fill .ste-tab-fill'));
    await page.type('Guten Morgen');
    await page.clickOn('.ste-tab-font');
    await page.clickOn('.ste-font[data-font="serif"]');
    await page.clickOn('.ste-tab-fill');
    await page.clickOn('.ste-fill-dot:nth-child(2)');
    await page.shots(shots, 'editor-canvas', ['dark']);
    check('… der Reiter zeigt den gewählten Hintergrund, getippt wird gleich weiter', await page.eval("getComputedStyle(document.querySelector('.ste-tab-fill .ste-dot')).backgroundColor === 'rgb(123, 71, 184)' && document.activeElement.classList.contains('ste-input')"));
    let n = handler.storyPosts.length;
    await page.key('Enter', { modifiers: 2 });
    await waitFor('Textstatus', () => handler.storyPosts.length > n, 8000);
    sent = handler.storyPosts.at(-1);
    check('Schlichter Text auf einer Farbe geht als Textstatus hinaus (Strg+Enter)', sent.kind === 'text' && sent.text === 'Guten Morgen' && sent.background === '#7B47B8' && sent.font === 1, JSON.stringify(sent));

    // ------------------------------------------------------------ Farbfläche mit allem: wird ein Bild
    await sleep(300);
    await openCanvas();
    await page.type('Mehr auf https://3dns.eu');
    await page.clickOn('.ste-tab-format');
    await page.clickOn('.ste-cut-bold');
    await page.clickOn('.ste-align-left');
    await page.clickOn('.ste-tab-color');
    await page.clickOn('.ste-color.custom');
    check('Eigene Farbe mit zwei Reglern', await page.eval("document.querySelectorAll('.ste-custom').length === 2"));
    await page.shots(shots, 'editor-color', ['dark']);
    await page.clickOn('.ste-text .ste-done');
    const cf = await page.center('.ste-layer');
    // Klick neben den Text: ein weiterer an einer freien Stelle.
    await page.key('Escape');
    await page.click(cf.left + cf.w * 0.5, cf.top + cf.h * 0.15);
    await writing();
    await page.type('Neon!');
    check('Beim Schreiben eines weiteren Texts ist abgedunkelt, was schon da ist', await page.eval("getComputedStyle(document.querySelector('.ste-text')).backgroundColor === 'rgba(0, 0, 0, 0.6)'"));
    await page.clickOn('.ste-tab-font');
    await page.clickOn('.ste-font[data-font="brush"]');
    await page.clickOn('.ste-tab-effect');
    await page.clickOn('.ste-kind-neon');
    await page.shots(shots, 'editor-neon', ['dark']);
    await page.clickOn('.ste-text .ste-done');
    d = await draft();
    check('Zweiter Text mit eigener Schrift und Neon, an einer freien Stelle', d.layers.length === 2 && d.layers[1].format.font === 'brush' && d.layers[1].highlight.kind === 'neon' && d.layers[1].y !== d.layers[0].y, JSON.stringify(d.layers));
    await page.clickOn(T.fill);
    const gradient = await page.eval("[...document.querySelectorAll('.ste-fill-dot')].findIndex((b) => /gradient/.test(b.style.background)) + 1");
    await page.clickOn(`.ste-fill-dot:nth-child(${gradient})`);
    await page.clickOn('.ste-bar .ste-done');
    check('Verlauf als Hintergrund', (await draft()).fill.length > 1);

    // ------------------------------------------------------------ Foto als Ebene (aus der Zwischenablage – die Dateiauswahl des Systems lässt sich hier nicht bedienen)
    const second = await page.eval("window.__paint.scene('forest', 600, 400, 5)").catch(() => lake);
    await page.eval(`(() => {
      const dt = new DataTransfer();
      dt.items.add(new File([Uint8Array.from(atob(${JSON.stringify(second)}), (c) => c.charCodeAt(0))], 'zweites.jpg', { type: 'image/jpeg' }));
      document.querySelector('.send-dialog').dispatchEvent(new ClipboardEvent('paste', { clipboardData: dt, bubbles: true, cancelable: true }));
    })()`);
    await waitFor('Foto auf der Fläche', () => layer('photo'), 5000);
    const [px, py] = await at(await layer('photo'));
    await page.drag([[px, py], [px - 20, py + 60], [cf.left + cf.w * 0.3, cf.top + cf.h * 0.83]]);
    for (let i = 0; i < 4; i++) await page.wheel(cf.left + cf.w * 0.3, cf.top + cf.h * 0.83, 120);
    await page.key('Escape');
    check('Foto als Ebene, am Mausrad verkleinert', (await layer('photo')).scale < 0.9, JSON.stringify(await layer('photo')));

    // ------------------------------------------------------------ Wetterkarte
    const asked = () => handler.storyTools.asked;
    await page.clickOn(T.weather);
    await waitFor('Wetter-Auswahl', () => has('.sp-weather .pick-row'), 3000);
    check('Von selbst fragt sie nichts ab', !asked().some((a) => a.t === 'storyWeather'), JSON.stringify(asked()));
    const rows = () => page.eval("[...document.querySelectorAll('.sp-list .pick-title')].map((x) => x.childNodes[0].textContent)");
    check('Zuerst Standort und zuletzt gewählte Orte', JSON.stringify(await rows()) === JSON.stringify(['Aktueller Standort', 'Tromsø']), JSON.stringify(await rows()));
    await page.shots(shots, 'pick-weather');
    await page.type('ham');
    await waitFor('Treffer', async () => (await rows()).join() === 'Hamburg,Hamm', 4000);
    await page.clickOn('.sp-list .pick-row');
    await waitFor('Wetterkarte', () => layer('weather'), 5000);
    let card = await layer('weather');
    check('Wetterkarte breit unter den Texten, eine Suche für drei Buchstaben', card.w === 960 && card.h === 240 && asked().filter((a) => a.action === 'search').length === 1, JSON.stringify(card));
    await page.click(...(await at(card)));
    card = await layer('weather');
    check('Antippen wechselt auf 1:1', card.square === true && card.h === 960, JSON.stringify(card));
    await page.shots(shots, 'editor-weather-square', ['dark']);
    await page.click(...(await at(card)));
    card = await layer('weather');
    check('… und zurück', card.square === false && card.h === 240, JSON.stringify(card));
    await page.key('Escape');
    // Dienst antwortet nicht: Text des Handys in der Auswahl; dann der Standort.
    await page.clickOn(T.weather);
    await waitFor('Wetter-Auswahl', () => has('.sp-weather .pick-row'), 3000);
    check('Hamburg steht jetzt bei „Zuletzt“', (await rows())[1] === 'Hamburg', JSON.stringify(await rows()));
    handler.storyTools.fail = 'Wetterdienst nicht erreichbar. Prüfe deine Internetverbindung.';
    await page.clickOn('.sp-list .pick-row');
    await waitFor('Fehler', () => page.eval("/nicht erreichbar/.test(document.querySelector('.sp-list [role=alert]')?.textContent || '')"), 3000);
    await page.clickOn('.sp-list .pick-row');
    await waitFor('zweite Wetterkarte', async () => (await draft()).layers.filter((l) => l.kind === 'weather').length === 2, 5000);
    const answer = JSON.stringify(await page.eval('window.__lastDraft.layers.filter((l) => l.kind === "weather").map((l) => l.weather)'));
    check('Standort des Handys: Name und Wetter, keine Koordinaten', /Lüneburg/.test(answer) && !/lat|lon/.test(answer), answer);
    await page.key('z', { code: 'KeyZ', modifiers: 2 });

    // ------------------------------------------------------------ Musik
    await page.clickOn(T.music);
    await waitFor('Musik-Auswahl', async () => (await rows()).length === 3, 5000);
    check('Läuft gerade und Lieblingssongs', (await rows()).slice(0, 2).join('|') === 'Sommer am See|Nordlicht', JSON.stringify(await rows()));
    await waitFor('Cover', () => has('.sp-cover img'), 4000);
    await page.shots(shots, 'pick-music');
    await page.type('nord');
    await waitFor('Treffer', async () => (await rows()).join() === 'Nordlicht', 4000);
    await page.clickOn('.sp-list .pick-row');
    await waitFor('Ausschnitt', () => page.eval("!!document.querySelector('.sp-use') && !document.querySelector('.sp-use').disabled"), 15000);
    await sleep(500);
    await page.shots(shots, 'pick-music-trim', ['dark']);
    const waves = await page.eval("document.querySelectorAll('.sp-trim-host .trim-editor i, .sp-trim-host .trim-editor canvas').length");
    check('Ausschnitt mit Wellenform', waves > 0, String(waves));
    await page.clickOn('.sp-use');
    await waitFor('Musikkarte', () => layer('music'), 5000);
    card = await layer('music');
    const range = await page.eval('window.__lastDraft.layers.find((l) => l.kind === "music").music.range');
    check('Musikkarte, vorgeschlagen ist das ganze Lied (24 s, höchstens 30 s wie in der App)', range.startMs === 0 && range.endMs === 24000 && card.w === 960, JSON.stringify({ range, card }));
    check('Knopf heißt jetzt „Ausschnitt wählen“', (await labels()).includes('Ausschnitt wählen'), JSON.stringify(await labels()));
    await page.key('Escape');
    await sleep(200);
    await page.shots(shots, 'editor-cards', ['dark']);

    // ------------------------------------------------------------ Grafikprozess startet neu (Treiber, Absturz): was auf der Grafikkarte lag, ist danach leer
    const finished = () => page.eval("MeshStoryEditor.render({ story: window.__lastDraft, as: 'canvas', name: 'status' }).then((r) => { let s = ''; for (let i = 0; i < r.bytes.length; i += 32768) s += String.fromCharCode(...r.bytes.subarray(i, i + 32768)); return btoa(s); })");
    const whole = await finished();
    await crashGpu(debugPort);
    await page.eval(SEEN(false));
    const shown = await page.eval(DIFF(whole, 'image/jpeg'));
    check('Nach einem Neustart des Grafikprozesses zeigt der Editor alle Ebenen', shown.mean < 4 && shown.tile < 40, JSON.stringify(shown));
    await page.eval(`(async () => { window.__seen = await createImageBitmap(new Blob([Uint8Array.from(atob(${JSON.stringify(await finished())}), (c) => c.charCodeAt(0))], { type: 'image/jpeg' })); })()`);
    const again = await page.eval(DIFF(whole, 'image/jpeg'));
    check('… und das fertige Bild hat Foto und Karten noch', again.mean < 1 && again.tile < 10, JSON.stringify(again));

    await page.eval(SEEN(false));
    sent = await post();
    check('Als Bild mit Musik, ohne Linkkarte; der Link steht in der Bildunterschrift', sent.kind === 'image' && sent.linkCard === false && sent.caption === 'Mehr auf https://3dns.eu' && sent.music?.track.title === 'Nordlicht' && sent.music.endMs - sent.music.startMs === 24000, JSON.stringify(sent));
    img = await sentImage();
    keepSent('farbflaeche', img.data, 'jpg');
    const canvasDiff = await same('Farbfläche', img.data, img.mime);
    check('… in 1080 × 1920', canvasDiff.sent.join('x') === '1080x1920', canvasDiff.sent.join('x'));
    check('Der Computer hat Adresse und Token der Musik nie gesehen', !(await page.eval("JSON.stringify(S.storyTools)")).match(/https|token/i));

    // ------------------------------------------------------------ Karte allein auf leerer Fläche; am Handy ausgeschaltet
    await openCanvas();
    await page.key('Escape');
    await page.clickOn(T.weather);
    await waitFor('Wetter-Auswahl', () => has('.sp-weather .pick-row'), 3000);
    await page.clickOn('.sp-list .pick-row:nth-of-type(2)');
    await waitFor('Wetterkarte', () => layer('weather'), 5000);
    card = await layer('weather');
    check('Allein auf leerer Fläche gleich 1:1 und groß', card.square === true && card.scale === 1.9, JSON.stringify(card));
    await page.key('Escape');
    await sleep(150);
    await page.shots(shots, 'editor-weather', ['dark']);
    await page.eval(SEEN(false));
    sent = await post();
    img = await sentImage();
    keepSent('wetter', img.data, 'jpg');
    check('Ohne Text keine Bildunterschrift, ohne Musik kein Ton', sent.kind === 'image' && !sent.caption && !sent.music, JSON.stringify(sent));
    await same('Wetterkarte', img.data, img.mime);
    handler.storyTools.weather.enabled = false;
    handler.storyTools.music.enabled = false;
    await openCanvas();
    await page.key('Escape');
    await waitFor('ohne Wetter und Musik', async () => !(await has(T.weather)) && !(await has(T.music)), 3000).catch(() => {});
    check('Am Handy ausgeschaltet: kein Wetter- und kein Musik-Knopf', !(await has(T.weather)) && !(await has(T.music)), JSON.stringify(await labels()));
    await page.key('Escape');
    const asking = await has('.overlay:not(.send-dialog):not(.leaving) .dialog');
    const closed = await waitFor('Ansicht zu', () => page.eval("!document.querySelector('.send-dialog:not(.leaving)')"), 3000).catch(() => false);
    check('Leer geschlossen ohne Rückfrage', !asking && closed, JSON.stringify({ asking, closed }));
    handler.storyTools.weather.enabled = true;
    handler.storyTools.music.enabled = true;

    // ------------------------------------------------------------ Video: Ebenen live über dem laufenden Video
    const clip = path.join(dir, 'hoch.mp4');
    require('node:child_process').execFileSync('ffmpeg', ['-v', 'error', '-y', '-f', 'lavfi', '-i', 'testsrc2=size=720x1280:rate=15:duration=4', '-pix_fmt', 'yuv420p', '-c:v', 'libx264', '-preset', 'ultrafast', clip]);
    const openVideo = async () => {
      await giveFiles(page, [clip]);
      await page.eval(`(async () => { const [f] = TEST_FILES; openSendView({ items: [attachment(f)], status: true }); })()`);
      await waitFor('Video im Editor', () => page.eval("(() => { const v = document.querySelector('.send-dialog.sd-status .lp-frame video'); return !!v && v.readyState >= 2 && !!document.querySelector('.lp-frame .ste-layer') && document.querySelector('.lp-frame .ste-layer').clientWidth > 0; })()"), 10000);
      await sleep(300);
    };
    await openVideo();
    const playing = await waitFor('läuft in Schleife', () => page.eval("(() => { const v = document.querySelector('.lp-frame video'); return !v.paused && v.loop !== undefined ? { muted: v.muted } : null; })()"), 5000).catch(() => null);
    check('Video läuft gleich (stumm) wie im Editor der App', !!playing && playing.muted, JSON.stringify(playing));
    check('Video: „Video zuschneiden“ statt Zuschneiden', (await labels()).at(-1) === 'Video zuschneiden', JSON.stringify(await labels()));
    await page.clickOn(T.text);
    await writing();
    await page.type('Testbild 📺');
    await page.clickOn('.ste-tab-effect');
    await page.clickOn('.ste-kind-neon');
    await page.clickOn('.ste-text .ste-done');
    await page.key('Escape');
    await page.clickOn(T.music);
    await waitFor('Musik-Auswahl', async () => (await rows()).length === 3, 5000);
    await page.clickOn('.sp-list .pick-row:nth-of-type(2)');
    await waitFor('Ausschnitt', () => page.eval("!!document.querySelector('.sp-use') && !document.querySelector('.sp-use').disabled"), 15000);
    await page.clickOn('.sp-use');
    await waitFor('Musikkarte', () => layer('music'), 5000);
    await page.key('Escape');
    const vframe = await page.center('.lp-frame .ste-layer');
    const vbox = await page.center('.lp-frame video');
    check('Ebenen genau über dem Video', Math.abs(vframe.w - vbox.w) < 1 && Math.abs(vframe.h - vbox.h) < 1 && Math.abs(vframe.left - vbox.left) < 1, JSON.stringify({ vframe, vbox }));
    await sleep(400);
    await page.shots(shots, 'editor-video', ['dark']);
    await page.eval(SEEN(true));
    sent = await post();
    check('Video-Status mit fertigem Bild darüber und Musik, höchstens so lang wie das Video', sent.kind === 'video' && sent.overlay?.length > 1000 && !('overlays' in sent) && sent.music && sent.music.endMs - sent.music.startMs <= 4100, JSON.stringify({ ...sent, overlay: sent.overlay?.length }));
    keepSent('video-overlay', sent.overlay, 'png');
    const over = await same('Video', sent.overlay, 'image/png');
    check('… 720 breit, durchsichtig', over.sent.join('x') === '720x1280', over.sent.join('x'));

    // ------------------------------------------------------------ Handy auf Stufe 67: Fotos ganz, Videos im bisherigen Umfang
    await page.eval('S.app.phoneApi = 67; S.storyTools = null');
    await openVideo();
    let locked = await page.eval("[...document.querySelectorAll('.sd-head .ste-tool')].filter((b) => b.disabled).map((b) => ({ label: b.getAttribute('aria-label'), title: b.title }))");
    check('Stufe 67, Video: Musik, Wetter und Foto gesperrt mit Hinweis', locked.map((x) => x.label).join() === 'Musik hinzufügen,Wetter hinzufügen,Foto hinzufügen' && locked.every((x) => /aktualisier|Update/i.test(x.title)), JSON.stringify(locked));
    await page.shots(shots, 'editor-locked', ['dark']);
    await page.clickOn(T.text);
    await writing();
    await page.type('Alt');
    await page.clickOn('.ste-tab-effect');
    const effects = await page.eval("[...document.querySelectorAll('.ste-tab-body .ste-options .ste-option')].map((b) => b.getAttribute('aria-label'))");
    check('… nur Umrandung und Kasten, keine Schriften', effects.length === 3 && !(await has('.ste-tab-font')), JSON.stringify(effects));
    await page.clickOn('.ste-kind-outline');
    await page.clickOn('.ste-text .ste-done');
    sent = await post();
    check('… Ebenen als Daten wie bisher', sent.kind === 'video' && !sent.overlay && sent.overlays?.length === 1 && sent.overlays[0].text === 'Alt' && sent.overlays[0].highlight?.kind === 'outline', JSON.stringify({ kind: sent.kind, overlays: sent.overlays }));

    // ------------------------------------------------------------ Stufe 39: Video ohne Ebenen, Fotos trotzdem ganz
    await page.eval('S.app.phoneApi = 39');
    await openVideo();
    locked = await page.eval("[...document.querySelectorAll('.sd-head .ste-tool')].filter((b) => b.disabled).map((b) => b.getAttribute('aria-label'))");
    check('Stufe 39, Video: alle Ebenen gesperrt', locked.includes('Text') && locked.includes('Zeichnen') && locked.includes('Emojis und Sticker'), JSON.stringify(locked));
    sent = await post();
    check('… und „storyPost“ ohne Ebenen', !('overlays' in sent) && !('overlay' in sent), JSON.stringify(Object.keys(sent)));
    await open();
    await page.clickOn(T.text);
    await writing();
    await page.type('Geht immer');
    await page.clickOn('.ste-text .ste-done');
    sent = await post();
    check('Stufe 39, Foto: Text geht trotzdem – das Bild ist fertig', sent.kind === 'image' && !('overlays' in sent), JSON.stringify(sent));
    await page.eval('S.app.phoneApi = 68');

    // ------------------------------------------------------------ Senden scheitert: der Entwurf kommt wieder
    await openCanvas();
    await page.type('Nicht verlieren');
    await page.clickOn('.ste-tab-effect');
    await page.clickOn('.ste-kind-shadow');
    refuse = true;
    n = handler.storyPosts.length;
    await page.key('Enter', { modifiers: 2 });
    await waitFor('abgelehnt', () => !refuse, 8000);
    const back = await waitFor('Entwurf wieder da', () => page.eval("(() => { const l = window.__lastDraft?.layers?.[0]; return document.querySelector('.send-dialog.sd-canvas:not(.leaving) .ste-layer') && l ? { text: l.text, kind: l.highlight.kind } : null; })()"), 5000).catch(() => null);
    check('Senden scheitert: die Ansicht kommt mit dem Entwurf wieder, nichts gepostet', back?.text === 'Nicht verlieren' && back.kind === 'shadow' && handler.storyPosts.length === n, JSON.stringify(back));
    sent = await post();
    check('… und lässt sich dann senden', sent.kind === 'image', JSON.stringify(sent));

    // ------------------------------------------------------------ Schmal wie im Browser am Handy: nichts ragt hinaus
    await page.send('Emulation.setDeviceMetricsOverride', { width: 390, height: 780, deviceScaleFactor: 1, mobile: false });
    const outside = () =>
      page.eval(`[...document.querySelectorAll('.send-dialog button, .send-dialog .ste-panel, .send-dialog .ste-size, .send-dialog .ste-layer')]
        .filter((e) => e.getClientRects().length && getComputedStyle(e).visibility !== 'hidden' && !e.closest('.ste-options, .ste-colors, .ste-fills, .ste-select, .sd-strip'))
        .filter((e) => { const r = e.getBoundingClientRect(); return r.left < -1 || r.right > innerWidth + 1 || r.top < -1 || r.bottom > innerHeight + 1; })
        .map((e) => e.className)`);
    // Was in der Mitte eines Knopfs wirklich getroffen wird – verdeckt zählt nicht.
    const covered = (selector) =>
      page.eval(`[...document.querySelectorAll(${JSON.stringify(selector)})].filter((b) => { const r = b.getBoundingClientRect(); return !b.contains(document.elementFromPoint(r.left + r.width / 2, r.top + r.height / 2)); }).map((b) => b.getAttribute('aria-label'))`);
    const noToast = () => page.eval("(() => { const x = document.getElementById('toast'); if (x) x.hidden = true; })()");
    await openCanvas();
    await noToast();
    await page.type('Schmal');
    await page.clickOn('.ste-tab-effect');
    await page.clickOn('.ste-kind-shadow');
    let out = await outside();
    check('Schmal: beim Schreiben ragt nichts hinaus', out.length === 0, JSON.stringify(out));
    await page.shots(shots, 'editor-narrow-text', ['dark']);
    await page.clickOn('.ste-text .ste-done');
    await sleep(200);
    out = await outside();
    let hidden = await covered('.sd-head .ste-tool, .sd-bottom .send');
    check('… alle Werkzeuge erreichbar, nichts verdeckt sie', out.length === 0 && (await labels()).length >= 9 && hidden.length === 0, JSON.stringify({ out, hidden }));
    await page.shots(shots, 'editor-narrow', ['dark']);
    await page.clickOn(T.draw);
    await sleep(200);
    out = await outside();
    hidden = await covered('.ste-bar button');
    check('… beim Zeichnen ragt nichts hinaus, Pinsel und „Fertig“ erreichbar', (await has('.ste-brushes')) && out.length === 0 && hidden.length === 0, JSON.stringify({ out, hidden }));
    await page.shots(shots, 'editor-narrow-draw', ['dark']);
    await page.eval("document.querySelector('.send-dialog').closeView()");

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
