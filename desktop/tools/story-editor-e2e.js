'use strict';

/**
 * Ende-zu-Ende-Test des Status-Editors am Computer (Stufe 40, renderer/storyeditor.js) ohne echtes Handy – samt
 * Bildschirmfotos. Startet MeshUp unsichtbar und koppelt ein simuliertes Handy (phone-sim.js) mit Stickern („Tiere“,
 * Favoriten) und fremden Status (Lucas, Oma Gerda über WhatsApp). Geprüft wird über das DevTools-Protokoll mit echten
 * Maus- und Tastaturereignissen:
 *
 *  - Foto als Status: schwarzer Editor wie in der App, oben rechts die runden Werkzeuge (Emojis und Sticker, Text, Zeichnen,
 *    Zuschneiden), unten Bildunterschrift, „Status (…)“ und Senden,
 *  - Text mit Farbe, Größe und Hervorhebung „Hintergrund“, Emoji aus der Auswahl, Sticker aus dem Reiter „Sticker“,
 *    Zeichnen mit Farbe und Pinselstärke,
 *  - Ziehen (rastet in der Mitte ein), Mausrad (Größe), Umschalt + Mausrad (Drehen), Entf und Strg+Z, Tab wählt Ebenen,
 *    Doppelklick schreibt Text neu,
 *  - Zuschneiden nur ohne Ebenen (wie in der App),
 *  - „storyPost“ trägt overlays und strokes wie DesktopStoryOverlays.kt sie liest; Bildunterschrift bleibt,
 *  - älteres Handy (Stufe 39): Werkzeuge gesperrt mit Hinweis, „storyPost“ ohne Ebenen,
 *  - Status-Übersicht mit Ringen je Status und Filter-Chips, Betrachter (Balken, Kopf, Antwortfeld).
 *
 *   node tools/story-editor-e2e.js [--dir <absoluter Datenordner>] [--shots <Ordner>] [--port 47647] [--debug-port 9647]
 *
 * Bildschirmfotos (mit --shots): editor-*, list-*, viewer-* je hell und dunkel. Das Handy brennt die Ebenen ein – für das
 * Foto des Betrachters macht der Test das hier nach (MeshStoryEditor.paintAll auf dem Foto, wie StoryOverlays.kt).
 */
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawn } = require('node:child_process');
const { KeyPair } = require('../src/main/noise');
const { connectPhone, parsePairing, demoHandler, demoStoryAuthors } = require('./phone-sim');
const { PAINT_SOURCE } = require('./screens-paint');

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
    const vks = { Escape: 27, ArrowRight: 39, ArrowDown: 40, ArrowUp: 38, ArrowLeft: 37, Home: 36, Enter: 13, Tab: 9, Delete: 46, Backspace: 8, z: 90 };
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

/** Ebenen des gezeigten Teils (item.story) – über den Entwurf an der Sendeansicht. */
const DRAFT = "(() => { const d = window.__lastDraft; return d ? { layers: d.layers.map((l) => ({ id: l.id, kind: l.kind, text: l.text, sticker: l.sticker || null, x: l.x, y: l.y, scale: l.scale, rotation: l.rotation, size: l.size, color: l.color, highlight: l.highlight })), strokes: d.strokes.map((s) => ({ color: s.color, width: s.width, n: s.points.length })), history: d.history.size } : null; })()";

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
    let send = () => {};
    const handler = demoHandler(null, null, null, (m) => send(m));
    handler.addStickerDemo();
    // Fremde Status: Lucas (einer gesehen, einer neu) und Oma Gerda über WhatsApp – die Übersicht zeigt dann Filter-Chips.
    handler.storyAuthors.push(...demoStoryAuthors());
    handler.storyAuthors[0].stories[0].viewed = true;
    const identity = KeyPair.generate();
    phone = await connectPhone({ address: `127.0.0.1:${port}`, desktopKey: link.key, identity, secret: link.secret, name: 'Simuliertes Handy', handler, features: { calls: 1, api: 40, appVersion: '0.1.sim40' } });
    send = (m) => phone.send(m);
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 820, deviceScaleFactor: 1, mobile: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true && S.app?.phoneApi === 40'), 15000);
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

    // ------------------------------------------------------------ Aussehen wie in der App
    const look = await page.eval(`(() => {
      const v = document.querySelector('.send-dialog.sd-status');
      const tools = [...v.querySelectorAll('.sd-head .ste-tool')].map((b) => ({ label: b.getAttribute('aria-label'), disabled: b.disabled }));
      return { bg: getComputedStyle(v).backgroundColor, tools, caption: !!v.querySelector('.sd-capbox .sd-caption'), pill: v.querySelector('.sd-audience .sd-pill')?.textContent, send: !!v.querySelector('.sd-send .send') };
    })()`);
    check('Status-Editor schwarz wie in der App', look.bg === 'rgb(0, 0, 0)', look.bg);
    check(
      'Oben: Schließen links, rechts Emojis und Sticker, Text, Zeichnen, Zuschneiden – alle frei (Stufe 40)',
      JSON.stringify(look.tools.map((x) => x.label)) === JSON.stringify(['Schließen', 'Emojis und Sticker', 'Text', 'Zeichnen', 'Zuschneiden und drehen']) && look.tools.every((x) => !x.disabled),
      JSON.stringify(look.tools),
    );
    check('Unten Bildunterschrift, Empfänger und Senden', look.caption && /^Status/.test(look.pill || '') && look.send, JSON.stringify(look));
    const head = await page.eval(`(() => {
      const r = (e) => { const b = e.getBoundingClientRect(); return { x: Math.round(b.left), y: Math.round(b.top), w: Math.round(b.width), h: Math.round(b.height) }; };
      const h = document.querySelector('.send-dialog .sd-head');
      return { head: r(h), cols: getComputedStyle(h).gridTemplateColumns, kids: [...h.children].map((k) => ({ cls: k.className, ...r(k), dir: getComputedStyle(k).flexDirection })), tools: [...h.querySelectorAll('.ste-tool')].map(r), width: innerWidth };
    })()`);
    const inHead = head.tools.every((b) => b.y >= head.head.y && b.y + b.h <= head.head.y + head.head.h);
    const right = head.tools.slice(1).every((b) => b.x > head.width / 2);
    check('Werkzeuge im Kopf: Schließen links, die anderen rechts in einer Reihe', inHead && head.tools[0].x < 40 && right, JSON.stringify(head));

    // ------------------------------------------------------------ Text
    await page.clickOn('.sd-head .ste-tool[aria-label="Text"]');
    await waitFor('Text schreiben', () => page.eval("document.activeElement?.classList.contains('ste-input')"), 3000).catch(async (e) => {
      console.log(await page.eval("({ text: !!document.querySelector('.ste-text'), active: document.activeElement?.className, mode: document.querySelector('.send-dialog')?.className })"), page.problems);
      throw e;
    });
    await page.type('Sommer am See ☀️');
    // „A“ zweimal: Umrandung, dann Hintergrund; Farbe Gelb; größer am Regler.
    await page.clickOn('.ste-text .ste-a');
    await page.clickOn('.ste-text .ste-a');
    await page.clickOn('.ste-text .ste-color[aria-label="Gelb"]');
    const size = await page.center('.ste-text .ste-size');
    await page.click(size.x, size.top + size.h * 0.32);
    await sleep(150);
    await page.shots(shots, 'editor-text', ['dark']);
    await page.clickOn('.ste-text .ste-done');
    let d = await page.eval(DRAFT);
    const text = d?.layers.find((l) => l.kind === 'text');
    check('Text als Ebene: gelb, größer, Hintergrund', !!text && text.text === 'Sommer am See ☀️' && text.color === 0xfffdd835 && text.size > 1.3 && text.highlight.kind === 'box', JSON.stringify(text));
    check('Nach „Fertig“ wieder Kopf und Bildunterschrift', await page.eval("!document.querySelector('.send-dialog').classList.contains('ste-mode') && getComputedStyle(document.querySelector('.sd-head')).visibility === 'visible'"));

    // ------------------------------------------------------------ Ziehen: rastet in der Mitte ein
    const frame = await page.center('.ste-layer');
    const tx = frame.left + text.x * frame.w;
    const ty = frame.top + text.y * frame.h;
    await page.drag([[tx, ty], [tx + 20, ty - 40], [tx + 40, ty - 90], [tx + 3, ty - 0.27 * frame.h]]);
    d = await page.eval(DRAFT);
    const moved = d.layers.find((l) => l.kind === 'text');
    check('Text nach oben gezogen, waagerecht in der Mitte eingerastet', moved.y < text.y - 0.15 && moved.x === 0.5, JSON.stringify({ x: moved.x, y: moved.y }));

    // ------------------------------------------------------------ Emoji und Sticker
    await page.clickOn('.sd-head .ste-tool[aria-label="Emojis und Sticker"]');
    await waitFor('Emoji-Auswahl', () => page.eval("!!document.querySelector('.emoji-panel .ep-cell')"), 5000);
    await page.type('sonnenbrille');
    await sleep(200);
    await page.key('Enter');
    await waitFor('Emoji auf dem Bild', async () => (await page.eval(DRAFT)).layers.some((l) => l.kind === 'emoji'), 3000);
    // Emoji nach links unten, mit dem Mausrad größer.
    let emoji = (await page.eval(DRAFT)).layers.find((l) => l.kind === 'emoji');
    const ex0 = frame.left + emoji.x * frame.w;
    const ey0 = frame.top + emoji.y * frame.h;
    const ex = frame.left + frame.w * 0.26;
    const ey = frame.top + frame.h * 0.6;
    await page.drag([[ex0, ey0], [ex0 - 40, ey0 + 40], [ex, ey]]);
    for (let i = 0; i < 4; i++) await page.wheel(ex, ey, -100);
    await page.clickOn('.sd-head .ste-tool[aria-label="Emojis und Sticker"]');
    await waitFor('Emoji-Auswahl', () => page.eval("!!document.querySelector('.emoji-panel .ep-kinds')"), 5000);
    await page.clickOn('.emoji-panel .ep-kinds [data-kind="sticker"]');
    await waitFor('Sticker', () => page.eval("!!document.querySelector('.emoji-panel .stk-cell img')"), 8000);
    check('Sticker-Reiter wählt für den Status – ohne „Erstellen“', await page.eval("!document.querySelector('.emoji-panel .stk-create')"));
    await sleep(300);
    await page.shots(shots, 'editor-stickers');
    await page.clickOn('.emoji-panel .stk-cell');
    await waitFor('Sticker auf dem Bild', async () => (await page.eval(DRAFT)).layers.some((l) => l.kind === 'sticker'), 5000);
    let d2 = await page.eval(DRAFT);
    check('Emoji und Sticker als Ebenen', d2.layers.map((l) => l.kind).join(',') === 'text,emoji,sticker', JSON.stringify(d2.layers.map((l) => l.kind)));
    // Sticker nach rechts, mit Umschalt + Mausrad drehen; danach das Emoji anfassen – es kommt nach vorn.
    let sticker = d2.layers.find((l) => l.kind === 'sticker');
    const sx = frame.left + sticker.x * frame.w;
    const sy = frame.top + sticker.y * frame.h;
    await page.drag([[sx, sy], [sx + 30, sy + 30], [frame.left + frame.w * 0.7, frame.top + frame.h * 0.64]]);
    for (let i = 0; i < 3; i++) await page.wheel(frame.left + frame.w * 0.7, frame.top + frame.h * 0.64, 100, true);
    await page.drag([[ex, ey], [ex + 4, ey + 4], [ex + 8, ey + 10]]);
    d = await page.eval(DRAFT);
    emoji = d.layers.find((l) => l.kind === 'emoji');
    sticker = d.layers.find((l) => l.kind === 'sticker');
    check('Mausrad vergrößert das Emoji', emoji.scale > 1.3, String(emoji.scale));
    check('Umschalt + Mausrad dreht den Sticker', Math.abs(sticker.rotation) >= 10, String(sticker.rotation));
    check('Die bewegte Ebene liegt vorn (wie in der App)', d.layers.at(-1).kind === 'emoji', JSON.stringify(d.layers.map((l) => l.kind)));
    // Sticker wählen und am Griff oben ein Stück im Uhrzeigersinn drehen.
    await page.click(frame.left + sticker.x * frame.w, frame.top + sticker.y * frame.h);
    // Griff zum Drehen am gewählten Sticker: ein Stück im Uhrzeigersinn.
    const rot = await page.center('.ste-select .ste-h.rotate');
    const before = sticker.rotation;
    await page.drag([[rot.x, rot.y], [rot.x + 20, rot.y + 4], [rot.x + 45, rot.y + 18]]);
    sticker = (await page.eval(DRAFT)).layers.find((l) => l.kind === 'sticker');
    check('Griff oben dreht die gewählte Ebene', sticker.rotation !== before, `${before} → ${sticker.rotation}`);

    // ------------------------------------------------------------ Zeichnen
    await page.clickOn('.sd-head .ste-tool[aria-label="Zeichnen"]');
    await waitFor('Zeichnen', () => page.eval("document.querySelector('.send-dialog').classList.contains('ste-mode-draw') && !!document.querySelector('.ste-side')"), 3000);
    await page.clickOn('.ste-side .ste-color[aria-label="Pink"]');
    await page.clickOn('.ste-side .ste-brush[aria-label="Pinselstärke: Dick"]');
    const wave = [];
    for (let i = 0; i <= 40; i++) wave.push([frame.left + frame.w * (0.12 + i * 0.019), frame.top + frame.h * (0.82 + 0.04 * Math.sin(i / 3))]);
    await page.drag(wave);
    await page.clickOn('.ste-side .ste-color[aria-label="Weiß"]');
    await page.clickOn('.ste-side .ste-brush[aria-label="Pinselstärke: Dünn"]');
    const wave2 = wave.map(([x, y]) => [x, y + frame.h * 0.035]);
    await page.drag(wave2);
    await page.shots(shots, 'editor-draw', ['dark']);
    await page.clickOn('.ste-bar .ste-done');
    d = await page.eval(DRAFT);
    check('Zwei Striche: pink dick, weiß dünn', d.strokes.length === 2 && d.strokes[0].color === 0xffec407a && d.strokes[0].width === 0.024 && d.strokes[1].width === 0.006, JSON.stringify(d.strokes));

    // ------------------------------------------------------------ Tastatur: Tab, Entf, Strg+Z, Doppelklick
    await page.eval("document.querySelector('.ste-layer').focus()");
    await page.key('Tab');
    const selected = await page.eval("document.querySelector('.ste-layer').getAttribute('aria-label')");
    check('Tab wählt die erste Ebene (vorgelesen)', /Text „Sommer am See/.test(selected), selected);
    await page.key('Tab');
    await page.key('Delete');
    d = await page.eval(DRAFT);
    check('Entf entfernt die gewählte (das Emoji)', !d.layers.some((l) => l.kind === 'emoji'), JSON.stringify(d.layers.map((l) => l.kind)));
    await page.key('z', { code: 'KeyZ', modifiers: 2 });
    d = await page.eval(DRAFT);
    check('Strg+Z holt es zurück', d.layers.some((l) => l.kind === 'emoji'), JSON.stringify(d.layers.map((l) => l.kind)));
    check('Zuschneiden nur ohne Ebenen (wie „Drehen“ in der App)', await page.eval("!document.querySelector('.sd-head .ste-tool[aria-label=\"Zuschneiden und drehen\"]')"));
    check('Rückgängig im Kopf', await page.eval("!!document.querySelector('.sd-head .ste-tool[aria-label=\"Rückgängig\"]')"));
    // Text auswählen (Klick), dann Escape: Auswahl weg, die Ansicht bleibt offen.
    const t2 = d.layers.find((l) => l.kind === 'text');
    await page.click(frame.left + t2.x * frame.w, frame.top + t2.y * frame.h);
    await sleep(100);
    await page.shots(shots, 'editor');
    await page.key('Escape');
    check('Escape hebt erst die Auswahl auf', await page.eval("!!document.querySelector('.send-dialog') && document.querySelector('.ste-select').hidden"));
    await page.click(frame.left + t2.x * frame.w, frame.top + t2.y * frame.h, 2);
    await waitFor('Text neu schreiben', () => page.eval("document.activeElement?.classList.contains('ste-input') && document.activeElement.value.startsWith('Sommer')"), 3000);
    await page.key('Escape');
    check('Doppelklick öffnet den Text, Escape übernimmt', await page.eval("!document.querySelector('.ste-text') && !!document.querySelector('.send-dialog')"));

    // ------------------------------------------------------------ Posten
    await page.eval("(() => { const c = document.querySelector('.sd-caption'); c.focus(); })()");
    await page.type('Abends am See');
    const posts = handler.storyPosts.length;
    await page.clickOn('.sd-send .send');
    await waitFor('gepostet', () => handler.storyPosts.length > posts, 10000);
    const post = handler.storyPosts.at(-1);
    check('„storyPost“ mit Bildunterschrift', post.kind === 'image' && post.caption === 'Abends am See', JSON.stringify({ kind: post.kind, caption: post.caption }));
    check('… overlays: Text, Emoji, Sticker (von hinten nach vorn, wie zuletzt angefasst)', JSON.stringify(post.overlays?.map((o) => o.kind)) === JSON.stringify(['text', 'emoji', 'sticker']), JSON.stringify(post.overlays?.map((o) => o.kind)));
    const pt = post.overlays?.find((o) => o.kind === 'text');
    check('… Text mit Farbe, Größe und Hervorhebung wie die App sie liest', pt && pt.color === (0xfffdd835 | 0) && pt.size > 1.3 && pt.highlight?.kind === 'box' && pt.x === 0.5, JSON.stringify(pt));
    check('… Sticker mit ID aus der Sammlung', handler.stickerStore.has(post.overlays?.find((o) => o.kind === 'sticker')?.sticker));
    check('… zwei Striche', post.strokes?.length === 2 && post.strokes[0].points.length >= 2, JSON.stringify(post.strokes?.map((s) => s.points.length)));

    // Das Handy brennt ein – hier für das Bild im Betrachter nachgemacht (dieselben Maße).
    const own = (await handler({ t: 'stories' })).authors.find((a) => a.mine).stories.at(-1);
    // Sticker als Bytes vom Simulator (Standbild wie StickerStore.image) – aus meshup-media: ließe das Canvas nichts heraus.
    const stickerData = Object.fromEntries(
      (post.overlays || [])
        .filter((o) => o.kind === 'sticker')
        .map((o) => {
          const st = handler.stickerStore.get(o.sticker);
          return [o.sticker, (st.thumb || st.bytes).toString('base64')];
        }),
    );
    const burned = await page.eval(`(async () => {
      const stickerData = ${JSON.stringify(stickerData)};
      const fromB64 = async (b64) => {
        const img = new Image();
        img.src = URL.createObjectURL(new Blob([Uint8Array.from(atob(b64), (c) => c.charCodeAt(0))], { type: 'image/png' }));
        await img.decode();
        return img;
      };
      const L = MeshStoryLayers;
      const req = ${JSON.stringify({ overlays: post.overlays, strokes: post.strokes })};
      const raw = atob(${JSON.stringify(lake)});
      const img = await createImageBitmap(new Blob([Uint8Array.from(raw, (c) => c.charCodeAt(0))], { type: 'image/jpeg' }));
      const images = new Map();
      const layers = [];
      for (const [i, o] of req.overlays.entries()) {
        const l = { id: i + 1, kind: o.kind, text: o.text || '', sticker: o.sticker || null, color: L.unsigned(o.color ?? -1), x: o.x, y: o.y, scale: o.scale, rotation: o.rotation, size: o.size || 1, highlight: o.highlight ? { ...L.noHighlight(), ...o.highlight, color: o.highlight.color == null ? null : L.unsigned(o.highlight.color) } : L.noHighlight() };
        if (o.kind === 'sticker') images.set(o.sticker, await fromB64(stickerData[o.sticker]));
        layers.push(l);
      }
      const strokes = req.strokes.map((s) => ({ ...s, color: L.unsigned(s.color) }));
      const canvas = document.createElement('canvas');
      canvas.width = img.width;
      canvas.height = img.height;
      const g = canvas.getContext('2d');
      g.drawImage(img, 0, 0);
      MeshStoryEditor.paintAll(g, img.width, img.height, 1, { layers, strokes }, images);
      return canvas.toDataURL('image/jpeg', 0.9).split(',')[1];
    })()`).catch((e) => {
      console.warn(`Einbrennen nachgemacht: ${e.message}`);
      return null;
    });
    if (burned) handler.storyImages.set(own.id, { mime: 'image/jpeg', data: Buffer.from(burned, 'base64') });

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
    await page.eval(`openStoryViewer(S.stories.find((a) => a.mine).key, ${JSON.stringify(own.id)})`);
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

    // ------------------------------------------------------------ Video: Ebenen live über dem laufenden Video
    const clip = path.join(dir, 'hoch.mp4');
    require('node:child_process').execFileSync('ffmpeg', ['-v', 'error', '-y', '-f', 'lavfi', '-i', 'testsrc2=size=720x1280:rate=15:duration=4', '-pix_fmt', 'yuv420p', '-c:v', 'libx264', '-preset', 'ultrafast', clip]);
    await page.eval(`(async () => { const [f] = await api.registerPaths(${JSON.stringify([clip])}); openSendView({ items: [attachment(f)], status: true }); })()`);
    await waitFor('Video im Editor', () => page.eval("(() => { const v = document.querySelector('.send-dialog.sd-status .lp-frame video'); return !!v && v.readyState >= 2 && !!document.querySelector('.lp-frame .ste-layer') && document.querySelector('.lp-frame .ste-layer').clientWidth > 0; })()"), 10000);
    const playing = await waitFor('läuft in Schleife', () => page.eval("(() => { const v = document.querySelector('.lp-frame video'); return !v.paused && v.loop !== undefined ? { muted: v.muted } : null; })()"), 5000).catch(() => null);
    check('Video läuft gleich (stumm) wie im Editor der App', !!playing && playing.muted, JSON.stringify(playing));
    const vlook = await page.eval("[...document.querySelectorAll('.sd-head .ste-tool')].map((b) => b.getAttribute('aria-label'))");
    check('Video: Werkzeuge mit „Video zuschneiden“ statt Zuschneiden', JSON.stringify(vlook) === JSON.stringify(['Schließen', 'Emojis und Sticker', 'Text', 'Zeichnen', 'Video zuschneiden']), JSON.stringify(vlook));
    await page.clickOn('.sd-head .ste-tool[aria-label="Text"]');
    await waitFor('Text schreiben', () => page.eval("document.activeElement?.classList.contains('ste-input')"), 3000);
    await page.type('Testbild 📺');
    await page.clickOn('.ste-text .ste-a');
    await page.clickOn('.ste-text .ste-done');
    const vframe = await page.center('.lp-frame .ste-layer');
    const vbox = await page.center('.lp-frame video');
    check('Ebenen genau über dem Video', Math.abs(vframe.w - vbox.w) < 1 && Math.abs(vframe.h - vbox.h) < 1 && Math.abs(vframe.left - vbox.left) < 1, JSON.stringify({ vframe, vbox }));
    await sleep(500);
    await page.shots(shots, 'editor-video', ['dark']);
    const vposts = handler.storyPosts.length;
    await page.clickOn('.sd-send .send');
    await waitFor('Video gepostet', () => handler.storyPosts.length > vposts, 15000);
    const vpost = handler.storyPosts.at(-1);
    check('Video-Status mit overlays (Text mit Umrandung)', vpost.kind === 'video' && vpost.overlays?.length === 1 && vpost.overlays[0].text === 'Testbild 📺' && vpost.overlays[0].highlight?.kind === 'outline', JSON.stringify({ kind: vpost.kind, overlays: vpost.overlays }));

    // ------------------------------------------------------------ Älteres Handy (Stufe 39): gesperrt, ohne Ebenen
    await page.eval('S.app.phoneApi = 39');
    await open();
    const locked = await page.eval("[...document.querySelectorAll('.sd-head .ste-tool')].filter((b) => ['Text', 'Zeichnen', 'Emojis und Sticker'].includes(b.getAttribute('aria-label'))).map((b) => ({ disabled: b.disabled, title: b.title }))");
    check('Stufe 39: Text, Zeichnen, Emojis gesperrt mit Hinweis', locked.length === 3 && locked.every((x) => x.disabled && /aktualisier|Update/i.test(x.title)), JSON.stringify(locked));
    await page.shots(shots, 'editor-locked', ['dark']);
    const oldPosts = handler.storyPosts.length;
    await page.clickOn('.sd-send .send');
    await waitFor('gepostet', () => handler.storyPosts.length > oldPosts, 10000);
    check('… und „storyPost“ ohne overlays', !('overlays' in handler.storyPosts.at(-1)), JSON.stringify(Object.keys(handler.storyPosts.at(-1))));
    await page.eval('S.app.phoneApi = 40');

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
