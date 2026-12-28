'use strict';

/**
 * Ende-zu-Ende-Test der Emoji-Auswahl und der „:“-Vorschläge am Computer ohne echtes Handy (wie bei Element bzw.
 * Discord). Startet MeshUp unsichtbar und koppelt ein simuliertes Handy (Beispieldaten aus phone-sim.js). Geprüft
 * wird über das DevTools-Protokoll mit echten Tasten und Mausklicks:
 *
 *  - Panel: Suche oben, Kategorien als Leiste (springen, beim Scrollen hervorgehoben), Gruppen erst in Sicht
 *    gezeichnet, Vorschau mit Namen und :kurzcode:, Hautfarbe (gemerkt), Tastatur (Tab, Pfeile, Enter, Esc),
 *    Einfügen am Cursor mit Strg+Z, „Zuletzt verwendet“ nach einer Auswahl als erste Kategorie,
 *  - „:“-Vorschläge: „:bee“ → Liste über dem Feld (🐝 :bee:, 🍺 :beer:, …), ↑/↓, Enter übernimmt ohne zu senden,
 *    Tab, Klick, Esc (das Getippte bleibt, Enter sendet es dann); „:bee:“ wird sofort zu 🐝 (Strg+Z holt es zurück);
 *    „12:30“, „https://x“, „:Data“ (Großbuchstabe) und „:data“ (kein Treffer, der so beginnt) lösen nichts aus –
 *    Enter sendet; Entwurf, Bearbeiten, Status-Text,
 *  - Reaktionen: „+“ neben den schnellen Reaktionen öffnet die Auswahl und reagiert,
 *  - hell und dunkel (Bildschirmfotos mit --shots).
 *
 *   node tools/emoji-e2e.js --dir <absoluter Datenordner> [--port 47645] [--debug-port 9503] [--keep] [--shots <Ordner>]
 */
const fs = require('node:fs');
const path = require('node:path');
const { spawn } = require('node:child_process');
const { KeyPair } = require('../src/main/noise');
const { connectPhone, parsePairing, demoHandler } = require('./phone-sim');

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

const KEYS = {
  Enter: { code: 'Enter', keyCode: 13, text: '\r' },
  Tab: { code: 'Tab', keyCode: 9 },
  Escape: { code: 'Escape', keyCode: 27 },
  ArrowDown: { code: 'ArrowDown', keyCode: 40 },
  ArrowUp: { code: 'ArrowUp', keyCode: 38 },
  ArrowRight: { code: 'ArrowRight', keyCode: 39 },
  ArrowLeft: { code: 'ArrowLeft', keyCode: 37 },
  Backspace: { code: 'Backspace', keyCode: 8 },
  z: { code: 'KeyZ', keyCode: 90 },
};

/** Seite der Oberfläche über das DevTools-Protokoll (wie in composer-e2e.js). */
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
    this.dark = false;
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

  /** Tippen wie über die Tastatur ins gerade fokussierte Feld (input-Ereignis „insertText“). */
  async type(text) {
    await this.send('Input.insertText', { text });
  }

  /** Zeichen für Zeichen – so kommt der schließende Doppelpunkt wie getippt für sich. */
  async typeChars(text) {
    for (const c of text) await this.type(c);
  }

  async key(key, { ctrl = false, shift = false } = {}) {
    const k = KEYS[key] || { code: key, keyCode: key.toUpperCase().charCodeAt(0) };
    const modifiers = (ctrl ? 2 : 0) | (shift ? 8 : 0);
    const base = { key, code: k.code, windowsVirtualKeyCode: k.keyCode, nativeVirtualKeyCode: k.keyCode, modifiers };
    await this.send('Input.dispatchKeyEvent', { type: k.text && !ctrl ? 'keyDown' : 'rawKeyDown', ...base, ...(k.text && !ctrl ? { text: k.text, unmodifiedText: k.text } : {}) });
    await this.send('Input.dispatchKeyEvent', { type: 'keyUp', ...base });
  }

  /** Echter Mausklick mitten auf das Element zum Selektor (bzw. dessen Ausdruck). */
  async click(selectorOrExpr) {
    const expr = selectorOrExpr.startsWith('(') ? selectorOrExpr : `document.querySelector(${JSON.stringify(selectorOrExpr)})`;
    const { x, y } = await this.eval(`(() => { const r = ${expr}.getBoundingClientRect(); return { x: r.x + r.width / 2, y: r.y + r.height / 2 }; })()`);
    await this.send('Input.dispatchMouseEvent', { type: 'mouseMoved', x, y, button: 'none', buttons: 0 });
    await sleep(30);
    await this.send('Input.dispatchMouseEvent', { type: 'mousePressed', x, y, button: 'left', buttons: 1, clickCount: 1 });
    await this.send('Input.dispatchMouseEvent', { type: 'mouseReleased', x, y, button: 'left', buttons: 0, clickCount: 1 });
  }

  async hover(selectorOrExpr) {
    const expr = selectorOrExpr.startsWith('(') ? selectorOrExpr : `document.querySelector(${JSON.stringify(selectorOrExpr)})`;
    const { x, y } = await this.eval(`(() => { const r = ${expr}.getBoundingClientRect(); return { x: r.x + r.width / 2, y: r.y + r.height / 2 }; })()`);
    await this.send('Input.dispatchMouseEvent', { type: 'mouseMoved', x, y, button: 'none', buttons: 0 });
    await sleep(50);
  }

  async emulate(dark) {
    this.dark = dark;
    await this.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: dark ? 'dark' : 'light' }] });
  }

  /** Bildschirmfoto nach dir/name(-dunkel).png – der untere Teil des Gesprächs bzw. clip. */
  async shot(dir, name, clip = null) {
    if (!dir) return;
    const area = clip || (await this.eval(`(() => { const c = document.getElementById('conversation').getBoundingClientRect(); return { x: c.x, y: Math.max(0, c.bottom - 580), width: Math.min(c.width, 620), height: Math.min(580, c.bottom), scale: 1 }; })()`));
    const r = await this.send('Page.captureScreenshot', { format: 'png', clip: { scale: 1, ...area } });
    fs.writeFileSync(path.join(dir, `${name}${this.dark ? '-dunkel' : ''}.png`), Buffer.from(r.data, 'base64'));
  }

  close() {
    this.ws.close();
  }
}

/** Zustand von Panel, Liste und Feld. */
const STATE = `(() => {
  const panel = document.querySelector('.emoji-panel');
  const list = document.querySelector('.emoji-suggest');
  const input = document.getElementById('input');
  const active = document.activeElement;
  const body = panel?.querySelector('.ep-body');
  return {
    panel: !!panel,
    floating: !!panel?.classList.contains('floating'),
    tabs: panel ? [...panel.querySelectorAll('.ep-tab')].map((b) => b.dataset.key) : [],
    activeTab: panel?.querySelector('.ep-tab.active')?.dataset.key || null,
    titles: panel ? [...panel.querySelectorAll('.ep-title')].map((x) => x.textContent) : [],
    sections: panel ? [...panel.querySelectorAll('.ep-section')].map((x) => ({ key: x.dataset.key, filled: x.querySelector('.ep-grid').children.length })) : [],
    cells: panel ? panel.querySelectorAll('.ep-cell').length : 0,
    firstCells: panel ? [...panel.querySelectorAll('.ep-cell')].slice(0, 12).map((b) => b.textContent) : [],
    empty: panel?.querySelector('.ep-empty')?.textContent || null,
    preview: panel ? { big: panel.querySelector('.ep-big')?.textContent || null, name: panel.querySelector('.ep-name')?.textContent || null, code: panel.querySelector('.ep-code')?.textContent || null, hint: panel.querySelector('.ep-hint')?.textContent || null } : null,
    skinBtn: panel?.querySelector('.ep-skin-btn')?.textContent || null,
    scrollTop: body ? Math.round(body.scrollTop) : null,
    focus: active === input ? 'input' : active?.classList.contains('ep-search') ? 'search' : active?.classList.contains('ep-cell') ? 'cell:' + active.textContent : active?.classList.contains('ep-skin-btn') ? 'skin' : active?.classList.contains('ep-tab') ? 'tab:' + active.dataset.key : active?.tagName || null,
    search: panel?.querySelector('.ep-search')?.value ?? null,
    list: list ? [...list.querySelectorAll('.es-item')].map((x) => x.querySelector('.es-emoji').textContent + ' ' + x.querySelector('.es-code').textContent) : null,
    listSel: list ? [...list.children].findIndex((x) => x.classList.contains('selected')) : -1,
    listVisible: list ? Math.round(list.clientHeight / list.children[0].offsetHeight) : 0,
    listScrolls: list ? list.scrollHeight > list.clientHeight : false,
    listAbove: list ? Math.round(list.getBoundingClientRect().bottom) <= Math.round(document.querySelector('.compose-box').getBoundingClientRect().top) : null,
    value: input?.value ?? null,
    caret: input?.selectionStart ?? null,
    draft: S.drafts.get(S.open) ?? null,
    ready: !!document.getElementById('compose-action')?.classList.contains('ready'),
  };
})()`;

async function main() {
  fs.mkdirSync(path.join(ROOT, 'build-test'), { recursive: true });
  const dir = path.resolve(arg('dir', null) || fs.mkdtempSync(path.join(ROOT, 'build-test', 'emoji-e2e-')));
  fs.mkdirSync(dir, { recursive: true });
  fs.rmSync(path.join(dir, 'data'), { recursive: true, force: true });
  const port = Number(arg('port', 47645));
  const debugPort = Number(arg('debug-port', 9503));
  const shots = arg('shots', null) && path.resolve(arg('shots'));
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
    const demo = demoHandler();
    const state = { sent: [], reacts: [] };
    const handler = async (req) => {
      if (req.t === 'send') state.sent.push(req);
      if (req.t === 'react') state.reacts.push(req);
      return demo(req);
    };
    phone = await connectPhone({ address: `127.0.0.1:${port}`, desktopKey: link.key, identity: KeyPair.generate(), secret: link.secret, name: 'Simuliertes Handy', handler, features: { calls: 1, api: 8, appVersion: '0.1.sim' } });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1100, height: 720, deviceScaleFactor: 1, mobile: false });
    await page.emulate(false);
    await waitFor('verbunden', () => page.eval('S.app?.connected === true'), 15000);
    // Geprüft werden Abläufe, nicht Bewegung: Animationen aus (wie „Animationen: Aus“ im Menü), damit Geschlossenes sofort
    // aus dem DOM ist. Die Übergänge selbst prüft motion-e2e.js.
    await page.eval('MeshMotion.setEnabled(false)');
    await page.eval("openChat('aa11')");
    await waitFor('Chat offen', () => page.eval("!!document.querySelector('.msg[data-id=\"a3\"]') && !!document.getElementById('compose-action')"));
    await sleep(300);
    const get = () => page.eval(STATE);
    const focusInput = () => page.eval(`document.getElementById('input').focus()`);
    const clearInput = async () => {
      await page.eval(`(() => { const i = document.getElementById('input'); i.focus(); i.select(); })()`);
      await page.key('Backspace');
      await sleep(30);
    };
    const nextFrame = () => page.eval('new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r)))');

    // ------------------------------------------------------------ Was die Schrift kann
    const version = await page.eval('MeshEmoji.supportedVersion()');
    check('Schrift geprüft: Emoji-Version erkannt', typeof version === 'number' && version >= 11, `bis Emoji ${version} (${await page.eval('MeshEmoji.source')})`);

    // ------------------------------------------------------------ Panel öffnen: Suche, Kategorien, lazy
    const t0 = Date.now();
    await page.click('.compose-box .icon-btn');
    await waitFor('Panel', () => page.eval(`!!document.querySelector('.emoji-panel .ep-cell')`), 3000);
    const openMs = await page.eval(`(() => { const t = performance.now(); toggleEmojiPanel(document.getElementById('input')); toggleEmojiPanel(document.getElementById('input')); return Math.round(performance.now() - t); })()`);
    let s = await get();
    check('Panel offen, Fokus im Suchfeld', s.panel && s.focus === 'search' && !s.floating, JSON.stringify({ focus: s.focus }));
    check('8 Kategorien in der Leiste (noch nichts zuletzt verwendet)', JSON.stringify(s.tabs) === JSON.stringify(['people', 'nature', 'food', 'activity', 'travel', 'objects', 'symbols', 'flags']), s.tabs.join(' '));
    check('… Abschnitte mit Überschrift, „Smileys & Menschen“ hervorgehoben', s.titles[0] === 'Smileys & Menschen' && s.titles.at(-1) === 'Flaggen' && s.activeTab === 'people', s.titles.join(' | '));
    const total = await page.eval('MeshEmoji.groups(MeshEmoji.supportedVersion()).reduce((n, g) => n + g.items.length, 0)');
    check('Lazy: nur die erste Gruppe gezeichnet, die übrigen noch leer', s.sections[0].filled > 400 && s.sections.slice(2).every((x) => x.filled === 0) && s.cells < total / 2, `${s.cells} von ${total} Emojis im DOM`);
    check('Öffnen flott', openMs < 120, `${openMs} ms für Öffnen + Schließen (erstes Öffnen inkl. Klick ${Date.now() - t0} ms)`);
    check('Vorschau zeigt erst den Tipp', s.preview.hint === 'Tipp: :biene im Eingabefeld tippen', JSON.stringify(s.preview));
    await page.shot(shots, 'panel');

    // Hover: Name und Kurzcode.
    await page.hover(`(document.querySelector('.ep-cell'))`);
    s = await get();
    check('Hover zeigt Namen und :kurzcode:', s.preview.big === '😀' && s.preview.name === 'Grinsendes Gesicht' && s.preview.code === ':grinning:', JSON.stringify(s.preview));

    // Kategorie anspringen; beim Scrollen hervorgehoben.
    await page.click(`.ep-tab[data-key="flags"]`);
    await nextFrame();
    s = await get();
    const flags = s.sections.find((x) => x.key === 'flags');
    check('Klick auf „Flaggen“ springt hin und zeichnet die Gruppe', s.activeTab === 'flags' && flags.filled > 200 && s.scrollTop > 2000, `scrollTop ${s.scrollTop}, ${flags.filled} Flaggen`);
    await page.eval(`(() => { const b = document.querySelector('.ep-body'); b.scrollTop = document.querySelector('.ep-section[data-key="food"]').offsetTop + 40; })()`);
    await waitFor('Hervorhebung beim Scrollen', async () => (await get()).activeTab === 'food', 2000).catch(() => false);
    s = await get();
    check('Beim Scrollen: Abschnitt „Essen & Trinken“ hervorgehoben und gezeichnet', s.activeTab === 'food' && s.sections.find((x) => x.key === 'food').filled > 100, s.activeTab);

    // ------------------------------------------------------------ Suche
    await page.click('.ep-search');
    await page.type('biene');
    await nextFrame();
    s = await get();
    check('Suche „biene“ (deutsch): 🐝 zuerst, Abschnitt „Suchergebnisse“', s.firstCells[0] === '🐝' && s.titles[0] === 'Suchergebnisse' && s.activeTab === null, `${s.firstCells.slice(0, 5).join(' ')} | ${s.titles.join(' ')}`);
    await page.hover(`(document.querySelector('.ep-cell'))`);
    s = await get();
    check('… Vorschau „Biene“ mit dem passenden Kurzcode', s.preview.name === 'Biene' && s.preview.code === ':biene:', JSON.stringify(s.preview));
    await page.eval(`(() => { const i = document.querySelector('.ep-search'); i.select(); })()`);
    await page.type('thumbs');
    await nextFrame();
    s = await get();
    check('Suche „thumbs“ (Kurzcode): 👍 👎', s.firstCells[0] === '👍' && s.firstCells[1] === '👎', s.firstCells.slice(0, 4).join(' '));
    await page.eval(`(() => { const i = document.querySelector('.ep-search'); i.select(); })()`);
    await page.type('xyzzyq');
    await nextFrame();
    s = await get();
    check('Nichts gefunden: Hinweis', s.empty === 'Keine Emojis gefunden' && s.cells === 0, s.empty);
    await page.eval(`document.querySelector('.ep-search').select()`);
    await page.key('Backspace');
    s = await get();
    check('Suche geleert: wieder alle Kategorien, oben sofort gezeichnet', s.titles.length === 8 && s.sections[0].filled > 400 && s.activeTab === 'people' && s.scrollTop === 0, `${s.titles.length} Abschnitte, ${s.sections[0].filled} gezeichnet`);
    await page.eval(`(() => { const i = document.querySelector('.ep-search'); i.select(); })()`);
    await page.type('herz');
    await nextFrame();
    await page.shot(shots, 'panel-suche');

    // ------------------------------------------------------------ Tastatur
    const herz = (await get()).firstCells;
    await page.key('ArrowDown');
    s = await get();
    check('↓ aus der Suche: erstes Emoji fokussiert', s.focus === `cell:${herz[0]}`, s.focus);
    await page.key('ArrowRight');
    await page.key('ArrowRight');
    await page.key('ArrowLeft');
    s = await get();
    check('→ → ←: zweites Emoji', s.focus === `cell:${herz[1]}`, s.focus);
    await page.key('Enter');
    await sleep(50);
    s = await get();
    check('Enter fügt ins Feld ein, Fokus bleibt im Panel, Panel bleibt offen', s.value === herz[1] && s.focus === `cell:${herz[1]}` && s.panel && s.ready && s.draft === herz[1], JSON.stringify({ value: s.value, focus: s.focus }));
    // Tab bleibt im Panel: Emoji → Suche → Hautfarbe → Leiste → Emoji.
    const tabs = [];
    for (let i = 0; i < 4; i++) {
      await page.key('Tab');
      tabs.push((await get()).focus);
    }
    check('Tab wechselt Suche → Hautfarbe → Leiste → Emojis (bleibt im Panel)', tabs[0] === 'search' && tabs[1] === 'skin' && tabs[2].startsWith('tab:') && tabs[3] === `cell:${herz[1]}`, tabs.join(' → '));
    await page.key('Escape');
    s = await get();
    check('Esc schließt das Panel, Fokus zurück ins Feld', !s.panel && s.focus === 'input', JSON.stringify({ panel: s.panel, focus: s.focus }));
    await page.key('z', { ctrl: true });
    await sleep(50);
    s = await get();
    check('Strg+Z nimmt das Emoji aus der Auswahl zurück', s.value === '', JSON.stringify(s.value));

    // Mausklick fügt am Cursor ein, Panel bleibt offen.
    await page.type('Hallo Welt');
    await page.eval(`document.getElementById('input').setSelectionRange(5, 5)`);
    await page.click('.compose-box .icon-btn');
    await waitFor('Panel', () => page.eval(`!!document.querySelector('.emoji-panel .ep-cell')`), 3000);
    await page.click(`(document.querySelectorAll('.ep-section[data-key="people"] .ep-cell')[0])`);
    await page.click(`(document.querySelectorAll('.ep-section[data-key="people"] .ep-cell')[1])`);
    await sleep(50);
    s = await get();
    check('Klicks fügen am Cursor ein (😀😃), Panel bleibt offen', s.value === 'Hallo😀😃 Welt' && s.panel && s.caret === 'Hallo😀😃'.length, JSON.stringify({ value: s.value, caret: s.caret }));

    // Hautfarbe wählen, gemerkt.
    await page.click('.ep-skin-btn');
    const skinOptions = await page.eval(`[...document.querySelectorAll('.ep-skin')].map((b) => b.textContent)`);
    check('Hautfarbe: sechs Möglichkeiten', skinOptions.length === 6, skinOptions.join(' '));
    await page.click(`(document.querySelectorAll('.ep-skin')[3])`);
    await page.click('.ep-search');
    await page.type('thumbsup');
    await nextFrame();
    s = await get();
    check('Mittlere Hautfarbe: 👍🏽 in der Auswahl', s.firstCells[0] === '👍🏽' && s.skinBtn === '✋🏽', `${s.firstCells[0]} ${s.skinBtn}`);
    await page.shot(shots, 'panel-hautfarbe');
    check('… gemerkt (localStorage)', (await page.eval(`localStorage.getItem('emojiSkin')`)) === '3');
    await page.key('Enter');
    await sleep(50);
    s = await get();
    check('Enter im Suchfeld wählt den ersten Treffer', s.value === 'Hallo😀😃👍🏽 Welt' && s.focus === 'search', JSON.stringify(s.value));
    await page.key('Escape');

    // ------------------------------------------------------------ Zuletzt verwendet
    await page.click('.compose-box .icon-btn');
    await waitFor('Panel', () => page.eval(`!!document.querySelector('.emoji-panel .ep-cell')`), 3000);
    s = await get();
    check('„Zuletzt verwendet“ als erste Kategorie', s.tabs[0] === 'recent' && s.titles[0] === 'Zuletzt verwendet' && s.activeTab === 'recent', `${s.tabs.join(' ')} | ${s.titles[0]}`);
    const recentCells = s.firstCells.slice(0, s.sections[0].filled);
    check('… mit den gewählten Emojis, das neueste zuerst, in der gewählten Hautfarbe', recentCells.join(' ') === `👍🏽 😃 😀 ${herz[1]}`, recentCells.join(' '));
    check('… gespeichert', (await page.eval(`JSON.parse(localStorage.getItem('emojiRecent')).map((x) => x[0]).join(' ')`)).includes('👍'));
    await page.shot(shots, 'panel-zuletzt');
    // Zurück auf gelb.
    await page.click('.ep-skin-btn');
    await page.click(`(document.querySelectorAll('.ep-skin')[0])`);
    s = await get();
    check('Hautfarbe zurück auf Standard: sofort umgezeichnet', s.firstCells[0] === '👍' && s.skinBtn === '✋', `${s.firstCells[0]} ${s.skinBtn}`);
    await page.key('Escape');
    await clearInput();

    // ------------------------------------------------------------ „:“-Vorschläge
    await focusInput();
    await page.type(':bee');
    await nextFrame();
    s = await get();
    const list = s.list || [];
    check('„:bee“: Liste über dem Feld', !!s.list && s.listAbove, JSON.stringify({ list: !!s.list, above: s.listAbove }));
    check('… 🐝 :bee:, 🍺 :beer:, 🍻 :beers:, 🪲 :beetle: zuerst', list.slice(0, 4).join(', ') === '🐝 :bee:, 🍺 :beer:, 🍻 :beers:, 🪲 :beetle:', list.slice(0, 7).join(', '));
    check('… 🐞 dabei, höchstens 10 sichtbar, scrollbar', list.slice(0, 8).some((x) => x.startsWith('🐞')) && s.listVisible <= 10 && s.listVisible >= 8 && s.listScrolls, `${s.listVisible} sichtbar von ${list.length}`);
    await page.shot(shots, 'vorschlaege');
    await page.key('ArrowDown');
    await page.key('ArrowDown');
    s = await get();
    check('↓ ↓ wählt den dritten', s.listSel === 2, String(s.listSel));
    await page.key('ArrowUp');
    await page.key('ArrowUp');
    s = await get();
    check('↑ ↑ zurück zum ersten', s.listSel === 0, String(s.listSel));
    const sentBefore = state.sent.length;
    await page.key('Enter');
    await sleep(200);
    s = await get();
    check('Enter übernimmt 🐝 – ohne zu senden', s.value === '🐝' && !s.list && state.sent.length === sentBefore, JSON.stringify({ value: s.value, list: s.list, sent: state.sent.length - sentBefore }));
    check('… Entwurf gemerkt, Senden-Knopf bereit', s.draft === '🐝' && s.ready);
    await page.key('z', { ctrl: true });
    await sleep(50);
    s = await get();
    check('Strg+Z holt „:bee“ zurück', s.value === ':bee', JSON.stringify(s.value));
    await clearInput();

    // Direkt mit schließendem Doppelpunkt.
    await page.typeChars('Hallo :bee:');
    await sleep(50);
    s = await get();
    check('„:bee:“ wird sofort zu 🐝', s.value === 'Hallo 🐝' && !s.list && s.draft === 'Hallo 🐝', JSON.stringify(s.value));
    await page.typeChars(':+1:');
    await sleep(50);
    s = await get();
    check('… auch direkt dahinter („:+1:“ → 👍)', s.value === 'Hallo 🐝👍', JSON.stringify(s.value));
    await page.key('z', { ctrl: true });
    await sleep(50);
    s = await get();
    check('Strg+Z holt „:+1:“ zurück', s.value === 'Hallo 🐝:+1:', JSON.stringify(s.value));
    await clearInput();

    // Tab übernimmt, Klick übernimmt.
    await page.typeChars('Haha :jo');
    await nextFrame();
    await page.key('Tab');
    await sleep(50);
    s = await get();
    check('Tab übernimmt („:jo“ → 😂)', s.value === 'Haha 😂' && s.focus === 'input', JSON.stringify(s.value));
    await page.typeChars(' :bee');
    await nextFrame();
    await page.click(`(document.querySelectorAll('.emoji-suggest .es-item')[2])`);
    await sleep(50);
    s = await get();
    check('Klick übernimmt (🍻), Fokus bleibt im Feld', s.value === 'Haha 😂 🍻' && s.focus === 'input' && !s.list, JSON.stringify(s.value));
    // Zuletzt verwendet leicht bevorzugt: 🍻 jetzt vor 🍺.
    await page.typeChars(' :bee');
    await nextFrame();
    s = await get();
    check('Zuletzt verwendet leicht bevorzugt: 🍻 vor 🍺, 🐝 bleibt vorn', s.list?.[0] === '🐝 :bee:' && s.list?.[1] === '🍻 :beers:', (s.list || []).slice(0, 3).join(', '));
    // Esc schließt und bleibt für diesen „:“ zu.
    await page.key('Escape');
    await page.type('t');
    await nextFrame();
    s = await get();
    check('Esc schließt; weitertippen öffnet für denselben „:“ nicht wieder', !s.list && s.value.endsWith(':beet'), JSON.stringify({ list: s.list, value: s.value }));
    await page.type(' :be');
    await nextFrame();
    s = await get();
    check('… ein neuer „:“ schon', !!s.list, JSON.stringify(s.list?.slice(0, 2)));
    await page.key('Escape');
    await clearInput();

    // Nicht in Uhrzeiten und URLs.
    for (const text of ['Um 12:30', 'https://x', 'Treffen 12:30:', 'http://bee:']) {
      await page.typeChars(text);
      await nextFrame();
      s = await get();
      check(`„${text}“ löst nichts aus`, !s.list && s.value === text, JSON.stringify({ list: s.list, value: s.value }));
      await clearInput();
    }
    await page.typeChars(':b');
    await nextFrame();
    check('„:b“ (1 Zeichen): noch keine Liste', !(await get()).list);
    await clearInput();

    // Ohne Liste sendet Enter wie immer.
    await page.typeChars(':bee');
    await nextFrame();
    await page.key('Enter');
    await page.key('Enter');
    await waitFor('gesendet', () => state.sent.length === sentBefore + 1, 3000).catch(() => false);
    check('Liste zu: Enter sendet „🐝“', state.sent.at(-1)?.text === '🐝', JSON.stringify(state.sent.map((x) => x.text)));
    await sleep(300);


    // Bearbeiten.
    await page.eval(`startEdit(S.msgs.find((m) => m.id === 'a3'))`);
    await sleep(100);
    await page.eval(`(() => { const i = document.getElementById('input'); i.focus(); i.setSelectionRange(i.value.length, i.value.length); })()`);
    await page.typeChars(' :wave:');
    await sleep(50);
    s = await get();
    check('Beim Bearbeiten: „:wave:“ → 👋', s.value === 'Bis morgen! 👋', JSON.stringify(s.value));
    await page.typeChars(' :sun');
    await nextFrame();
    await page.key('Enter');
    await sleep(100);
    s = await get();
    check('… Enter übernimmt, statt zu speichern', s.value.startsWith('Bis morgen! 👋 ') && !s.value.includes(':sun') && (await page.eval('!!S.editing')), JSON.stringify(s.value));
    await page.key('Escape');
    check('Esc bricht danach das Bearbeiten ab', await page.eval('!S.editing && S.open === "aa11"'));
    await sleep(100);

    // Status-Text.
    await page.eval('textStatusDialog()');
    await waitFor('Status-Dialog', () => page.eval(`!!document.querySelector('.ste-input')`), 3000);
    await sleep(150);
    await page.typeChars('Sonne :sunny:');
    await sleep(50);
    const status = await page.eval(`document.querySelector('.ste-input').value`);
    check('Status-Text: „:sunny:“ → ☀️', status === 'Sonne ☀️', JSON.stringify(status));
    await page.typeChars(' :hear');
    await nextFrame();
    const statusList = await page.eval(`!!document.querySelector('.emoji-suggest')`);
    await page.key('Escape');
    const stillOpen = await page.eval(`!!document.querySelector('.ste-input')`);
    check('… Vorschläge auch dort; Esc schließt erst die Liste', statusList && stillOpen);
    await page.eval(`document.querySelector('.send-dialog')?.closeView()`);

    // ------------------------------------------------------------ Reaktionen: „+“
    // Knöpfe an der Nachricht: Der erneute Klick auf „Reagieren“ bzw. den Pfeil schließt nur.
    const rowBtn = (title) => `(() => { const row = document.querySelector('.msg[data-id="a1"]'); showRowActions(row); return [...row.querySelectorAll(':scope > .actions button')].find((b) => b.title === t('${title}')); })()`;
    const floats = () => page.eval(`({ pop: !!document.querySelector('.popover:not(.leaving)'), menu: !!document.querySelector('.menu:not(.leaving)'), panel: !!document.querySelector('.emoji-panel.floating:not(.leaving)') })`);
    await page.eval(`${rowBtn('react')}.click()`);
    const react1 = await floats();
    await page.eval(`${rowBtn('react')}.click()`);
    const react2 = await floats();
    check('„Reagieren“ an der Nachricht: zweiter Klick schließt die Reaktionen', react1.pop && !react2.pop && !react2.menu, JSON.stringify([react1, react2]));
    await page.eval(`${rowBtn('more_options')}.click()`);
    const more1 = await floats();
    await page.eval(`${rowBtn('more_options')}.click()`);
    const more2 = await floats();
    await page.eval(`${rowBtn('more_options')}.click()`);
    await page.eval(`${rowBtn('react')}.click()`);
    const swap = await floats();
    check('Pfeil an der Nachricht: zweiter Klick schließt das Menü, der andere Knopf öffnet gleich seins', more1.menu && !more2.menu && !more2.pop && swap.pop && !swap.menu, JSON.stringify([more1, more2, swap]));
    await page.eval(`document.querySelector('.popover button.more').click()`);
    await waitFor('Auswahl am Knopf', () => page.eval(`!!document.querySelector('.emoji-panel.floating .ep-cell')`), 3000);
    await page.eval(`${rowBtn('react')}.click()`);
    const picker = await floats();
    check('… auch die Emoji-Auswahl schließt der Knopf wieder', !picker.panel && !picker.pop, JSON.stringify(picker));
    await page.eval(`closeFloating()`);
    await page.eval(`openReactions(S.msgs.find((m) => m.id === 'a1'), document.querySelector('.msg[data-id="a1"] .bubble'))`);
    const quick = await page.eval(`[...document.querySelectorAll('.popover button')].map((b) => b.textContent || b.getAttribute('aria-label'))`);
    check('Schnelle Reaktionen mit „+“ am Ende', quick.length === 7 && quick.at(-1) === 'Weitere Emojis', quick.join(' '));
    await page.click('.popover button.more');
    await waitFor('Auswahl für Reaktionen', () => page.eval(`!!document.querySelector('.emoji-panel.floating .ep-cell')`), 3000);
    s = await get();
    check('„+“ öffnet die Auswahl neben der Nachricht (Fokus in der Suche)', s.floating && s.focus === 'search' && s.tabs[0] === 'recent');
    await page.shot(shots, 'reaktion', { x: 0, y: 0, width: 1100, height: 720 });
    await page.type('bee');
    await page.key('Enter');
    await waitFor('react', () => state.reacts.length === 1, 3000).catch(() => false);
    s = await get();
    check('Gewählt: reagiert mit 🐝, Auswahl zu', state.reacts[0]?.emoji === '🐝' && state.reacts[0]?.message === 'a1' && !s.panel, JSON.stringify(state.reacts));

    // ------------------------------------------------------------ Reaktionen per Rechtsklick auf reine Emojis (ohne Blase)
    await page.eval("openChat('g1')");
    await waitFor('Gruppe offen', () => page.eval(`!!document.querySelector('.msg[data-id="m5"] .big-emoji')`), 5000);
    await page.eval(`(() => {
      closeFloating();
      const el = document.querySelector('.msg[data-id="m5"] .big-emoji');
      const r = el.getBoundingClientRect();
      el.dispatchEvent(new MouseEvent('contextmenu', { bubbles: true, cancelable: true, clientX: r.x + 5, clientY: r.y + 5 }));
    })()`);
    await page.eval(`[...document.querySelectorAll('.menu.with-icons button')].find((b) => b.textContent === 'Reagieren').click()`);
    const bigReact = await page.eval(`(() => {
      const pop = document.querySelector('.popover');
      const el = document.querySelector('.msg[data-id="m5"] .big-emoji');
      if (!pop) return null;
      const p = pop.getBoundingClientRect();
      const e = el.getBoundingClientRect();
      return { buttons: pop.querySelectorAll('button').length, near: Math.abs(p.bottom - e.top) < 40 || Math.abs(p.top - e.bottom) < 40 };
    })()`);
    check('Rechtsklick auf reine Emojis → „Reagieren“: Leiste erscheint an der Nachricht', bigReact?.buttons === 7 && bigReact.near, JSON.stringify(bigReact));
    await page.eval('closeFloating()');
    await page.eval("openChat('aa11')");
    await waitFor('Chat wieder offen', () => page.eval("!!document.querySelector('.msg[data-id=\"a3\"]') && !!document.getElementById('input')"), 5000);

    // ------------------------------------------------------------ Dunkel
    await page.emulate(true);
    await waitFor('dunkel', () => page.eval(`matchMedia('(prefers-color-scheme: dark)').matches && !!document.getElementById('input')`), 3000);
    await sleep(300);
    await page.click('.compose-box .icon-btn');
    await waitFor('Panel', () => page.eval(`!!document.querySelector('.emoji-panel .ep-cell')`), 3000);
    const colors = await page.eval(`(() => { const p = document.querySelector('.emoji-panel'); const probe = document.body.appendChild(Object.assign(document.createElement('i'), { style: 'color: var(--raised)' })); const c = getComputedStyle(probe).color; probe.remove(); return { bg: getComputedStyle(p).backgroundColor, panel: c, text: getComputedStyle(document.querySelector('.ep-title')).color }; })()`);
    // Schwebende Flächen wie in der App auf surfaceContainer (--raised), nicht auf dem Hintergrund.
    check('Dunkel: Panel in der dunklen Fläche', colors.bg === colors.panel && colors.bg === 'rgb(26, 33, 37)', JSON.stringify(colors));
    await page.shot(shots, 'panel');
    await page.click(`.ep-tab[data-key="nature"]`);
    await nextFrame();
    await page.shot(shots, 'panel-tiere');
    await page.key('Escape');
    await clearInput();
    await focusInput();
    await page.type(':bee');
    await nextFrame();
    const darkList = await page.eval(`getComputedStyle(document.querySelector('.emoji-suggest')).backgroundColor`);
    check('Dunkel: Vorschläge in der dunklen Fläche', darkList === 'rgb(26, 33, 37)', darkList);
    await page.shot(shots, 'vorschlaege');
    await page.key('Escape');
    await clearInput();
    await page.emulate(false);

    // ------------------------------------------------------------ Doppelpunkt vor einem Wort
    // Kurzcodes sind klein, Vorschläge nur mit einem Treffer, der so beginnt (am Ende: Gesendetes verschiebt den Verlauf).
    const sendNow = async () => {
      const before = state.sent.length;
      await page.key('Enter');
      await waitFor('gesendet', () => state.sent.length > before, 3000).catch(() => false);
      await sleep(150);
      await focusInput();
      return state.sent.length > before ? state.sent.at(-1).text : null;
    };
    await waitFor('hell', () => page.eval(`!matchMedia('(prefers-color-scheme: dark)').matches && !!document.getElementById('input')`), 3000);
    await sleep(300);
    await clearInput();
    await focusInput();
    await page.typeChars('Siehe :Data');
    await nextFrame();
    s = await get();
    check('„:Data“ (Großbuchstabe): keine Liste', !s.list && s.value === 'Siehe :Data', JSON.stringify({ list: s.list?.slice(0, 3), value: s.value }));
    check('… Enter sendet „Siehe :Data“', (await sendNow()) === 'Siehe :Data', JSON.stringify(state.sent.at(-1)?.text));
    await page.typeChars(':data');
    await nextFrame();
    s = await get();
    check('„:data“: kein Kurzcode oder Name beginnt so – keine Liste (vorher 📈 über ein Stichwort)', !s.list && s.value === ':data', JSON.stringify({ list: s.list?.slice(0, 3), value: s.value }));
    check('… Enter sendet „:data“', (await sendNow()) === ':data', JSON.stringify(state.sent.at(-1)?.text));
    await page.typeChars('Ein :hea');
    await nextFrame();
    s = await get();
    check('„:hea“: Liste (❤️ :heart: beginnt so)', s.list?.some((x) => x.includes(':heart:')), JSON.stringify(s.list?.slice(0, 3)));
    await page.key('Escape');
    await nextFrame();
    s = await get();
    check('… Esc schließt, „Ein :hea“ bleibt stehen', !s.list && s.value === 'Ein :hea', JSON.stringify({ list: s.list, value: s.value }));
    check('… Enter sendet dann „Ein :hea“', (await sendNow()) === 'Ein :hea', JSON.stringify(state.sent.at(-1)?.text));
    await page.typeChars(':biene');
    await nextFrame();
    s = await get();
    check('„:biene“: Liste mit 🐝 (deutscher Name beginnt so)', s.list?.[0]?.startsWith('🐝'), JSON.stringify(s.list?.slice(0, 2)));
    await page.key('Enter');
    await sleep(100);
    s = await get();
    check('… Enter übernimmt 🐝 ohne zu senden', s.value === '🐝' && !s.list, JSON.stringify(s.value));
    await clearInput();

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
