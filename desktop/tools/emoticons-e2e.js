'use strict';

/**
 * Ende-zu-Ende-Test der Emoticons am Computer ohne echtes Handy („:)“ → 🙂 beim Tippen, emoticons.js). Startet MeshUp
 * unsichtbar und koppelt ein simuliertes Handy (Beispieldaten aus phone-sim.js). Geprüft wird über das
 * DevTools-Protokoll mit echten Tasten:
 *
 *  - Leerzeichen bzw. Umschalt+Enter schließt ab → Emoji, Cursor dahinter; Rücktaste holt das Emoticon zurück und
 *    es bleibt dort; Strg+Z ebenso; Enter sendet ein Emoticon am Ende als Emoji,
 *  - nichts in Links, Uhrzeiten, Code, mitten im Wort, „:Data“; „:-P“ und „:Data“ zeigen keine :-Vorschläge (Enter
 *    sendet), „:bee“ und „:bee:“ gehen wie bisher (ohne doppelt zu ersetzen),
 *  - Neuzeichnen des Eingabefelds behält das Gedächtnis, Bearbeiten (vorbelegter Text bleibt), Text-Status,
 *  - Bildunterschriften im Sendedialog (je Teil, beim Wechsel und beim Senden ersetzt) und beim Foto-Status,
 *  - Schalter in Einstellungen → Chats (aus = bleibt, wie getippt; nicht mehr im ⋮-Menü), Bildschirmfotos im hellen Schema.
 *
 *   node tools/emoticons-e2e.js --dir <absoluter Datenordner> [--port 47571] [--debug-port 9571] [--keep] [--shots <Ordner>]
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
/** Kleines PNG (2 × 2 Pixel) für den Sendedialog und den Foto-Status. */
const PNG = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAEElEQVR4nGPQqDgBRAwQCgAk7gWh8YchJQAAAABJRU5ErkJggg==', 'base64');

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
  Backspace: { code: 'Backspace', keyCode: 8 },
  Escape: { code: 'Escape', keyCode: 27 },
  ArrowLeft: { code: 'ArrowLeft', keyCode: 37 },
  z: { code: 'KeyZ', keyCode: 90 },
};

/** Seite der Oberfläche über das DevTools-Protokoll (wie in emoji-e2e.js). */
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

  /** Zeichen für Zeichen wie über die Tastatur ins fokussierte Feld (je ein input-Ereignis „insertText“). */
  async typeChars(text) {
    for (const c of text) await this.send('Input.insertText', { text: c });
  }

  async key(key, { ctrl = false, shift = false } = {}) {
    const k = KEYS[key];
    const modifiers = (ctrl ? 2 : 0) | (shift ? 8 : 0);
    const base = { key, code: k.code, windowsVirtualKeyCode: k.keyCode, nativeVirtualKeyCode: k.keyCode, modifiers };
    await this.send('Input.dispatchKeyEvent', { type: k.text && !ctrl ? 'keyDown' : 'rawKeyDown', ...base, ...(k.text && !ctrl ? { text: k.text, unmodifiedText: k.text } : {}) });
    await this.send('Input.dispatchKeyEvent', { type: 'keyUp', ...base });
  }

  async click(selector) {
    const { x, y } = await this.eval(`(() => { const r = document.querySelector(${JSON.stringify(selector)}).getBoundingClientRect(); return { x: r.x + r.width / 2, y: r.y + r.height / 2 }; })()`);
    await this.send('Input.dispatchMouseEvent', { type: 'mouseMoved', x, y, button: 'none', buttons: 0 });
    await sleep(30);
    await this.send('Input.dispatchMouseEvent', { type: 'mousePressed', x, y, button: 'left', buttons: 1, clickCount: 1 });
    await this.send('Input.dispatchMouseEvent', { type: 'mouseReleased', x, y, button: 'left', buttons: 0, clickCount: 1 });
  }

  /** Bildschirmfoto nach dir/name.png – der untere Teil des Gesprächs bzw. clip. */
  async shot(dir, name, clip = null) {
    if (!dir) return;
    const area = clip || (await this.eval(`(() => { const c = document.getElementById('conversation').getBoundingClientRect(); return { x: c.x, y: Math.max(0, c.bottom - 300), width: Math.min(c.width, 620), height: Math.min(300, c.bottom) }; })()`));
    const r = await this.send('Page.captureScreenshot', { format: 'png', clip: { scale: 1, ...area } });
    fs.writeFileSync(path.join(dir, `${name}.png`), Buffer.from(r.data, 'base64'));
  }

  close() {
    this.ws.close();
  }
}

const STATE = `(() => {
  const input = document.getElementById('input');
  return {
    value: input?.value ?? null,
    caret: input?.selectionStart ?? null,
    focus: document.activeElement === input,
    list: document.querySelector('.emoji-suggest') ? [...document.querySelectorAll('.emoji-suggest .es-code')].map((x) => x.textContent) : null,
    draft: S.drafts.get(S.open) ?? null,
    editing: !!S.editing,
  };
})()`;

async function main() {
  fs.mkdirSync(path.join(ROOT, 'build-test'), { recursive: true });
  const dir = path.resolve(arg('dir', null) || fs.mkdtempSync(path.join(ROOT, 'build-test', 'emoticons-e2e-')));
  fs.mkdirSync(dir, { recursive: true });
  fs.rmSync(path.join(dir, 'data'), { recursive: true, force: true });
  const port = Number(arg('port', 47571));
  const debugPort = Number(arg('debug-port', 9571));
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
    const state = { sent: [], edits: [], stories: [], media: [] };
    const handler = async (req) => {
      if (req.t === 'send') state.sent.push(req.text);
      if (req.t === 'edit') {
        state.edits.push(req.text);
        return {};
      }
      if (req.t === 'storyPost') {
        // Text-Status: text; Foto-Status: Bildunterschrift (caption).
        state.stories.push(req.upload ? { caption: req.caption } : req.text);
        return {};
      }
      if (req.t === 'upload') return {};
      if (req.t === 'sendMedia') {
        state.media.push(req.items.map((it) => it.caption));
        return {};
      }
      return demo(req);
    };
    phone = await connectPhone({ address: `127.0.0.1:${port}`, desktopKey: link.key, identity: KeyPair.generate(), secret: link.secret, name: 'Simuliertes Handy', handler, features: { calls: 1, api: 8, appVersion: '0.1.sim' } });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1100, height: 720, deviceScaleFactor: 1, mobile: false });
    // Helles Schema erzwingen – unabhängig vom System.
    await page.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: 'light' }] });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true'), 15000);
    await page.eval("localStorage.removeItem('emoticons'); openChat('aa11')");
    await waitFor('Chat offen', () => page.eval("!!document.querySelector('.msg[data-id=\"a3\"]') && !!document.getElementById('input')"));
    await sleep(300);
    const get = () => page.eval(STATE);
    const focusInput = () => page.eval(`document.getElementById('input').focus()`);
    const clearInput = async () => {
      await page.eval(`(() => { const i = document.getElementById('input'); i.focus(); i.select(); })()`);
      await page.key('Backspace');
      await sleep(30);
    };
    const nextFrame = () => page.eval('new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r)))');
    /** Enter und warten, bis das Handy die Nachricht hat; ihr Text. */
    const sendNow = async () => {
      const before = state.sent.length;
      await page.key('Enter');
      await waitFor('gesendet', () => state.sent.length > before, 3000).catch(() => false);
      await sleep(150);
      await focusInput();
      return state.sent.length > before ? state.sent.at(-1) : null;
    };

    // ------------------------------------------------------------ Ersetzen beim Tippen
    await focusInput();
    await page.typeChars('Hallo :) ');
    let s = await get();
    check('„Hallo :) “ → „Hallo 🙂 “, Cursor dahinter', s.value === 'Hallo 🙂 ' && s.caret === 9, JSON.stringify(s));
    check('… Entwurf hat das Emoji', s.draft === 'Hallo 🙂 ', JSON.stringify(s.draft));
    await page.typeChars('wie gehts? :D');
    await page.shot(shots, 'tippen');
    await clearInput();

    await page.typeChars('Na :-) <3 x');
    s = await get();
    check('Mit Nase und Herz: „Na 🙂 ❤️ x“', s.value === 'Na 🙂 ❤️ x' && s.caret === s.value.length, JSON.stringify(s));
    await clearInput();

    // ------------------------------------------------------------ Rückgängig
    await page.typeChars('Hallo :) ');
    await page.key('Backspace');
    s = await get();
    check('Rücktaste gleich danach: „Hallo :)“ zurück, Cursor dahinter', s.value === 'Hallo :)' && s.caret === 8, JSON.stringify(s));
    await page.typeChars(' ');
    s = await get();
    check('… Leerzeichen dahinter ersetzt dort nicht wieder', s.value === 'Hallo :) ', JSON.stringify(s.value));
    check('… und so gesendet', (await sendNow()) === 'Hallo :)', JSON.stringify(state.sent.at(-1)));

    await page.typeChars('x :) ');
    await page.key('z', { ctrl: true });
    await sleep(50);
    s = await get();
    check('Strg+Z holt das Emoticon zurück', s.value === 'x :) ', JSON.stringify(s.value));
    check('… bleibt beim Senden', (await sendNow()) === 'x :)', JSON.stringify(state.sent.at(-1)));

    await page.typeChars('a :( ');
    await page.key('ArrowLeft');
    await page.typeChars('b');
    s = await get();
    check('Nach Cursorbewegung ist die Rücktaste wieder normal (hier: weitergetippt)', s.value === 'a 🙁b ', JSON.stringify(s.value));
    await clearInput();

    // ------------------------------------------------------------ Senden
    await page.typeChars('Super :D');
    s = await get();
    check('Am Ende bleibt „:D“ beim Tippen stehen (es könnte „:Data“ werden)', s.value === 'Super :D', JSON.stringify(s.value));
    check('Enter sendet es als Emoji: „Super 😀“', (await sendNow()) === 'Super 😀', JSON.stringify(state.sent.at(-1)));
    s = await get();
    check('… Feld danach leer', s.value === '', JSON.stringify(s.value));

    await page.typeChars('Na :-P');
    await nextFrame();
    s = await get();
    check('„:-P“ zeigt keine :-Vorschläge (vorher 🔛 :on)', s.list === null, JSON.stringify(s.list));
    check('… Enter sendet „Na 😛“', (await sendNow()) === 'Na 😛', JSON.stringify(state.sent.at(-1)));

    // „:Data“: Kurzcodes sind kleingeschrieben – keine :-Vorschläge, Enter sendet gleich (vorher übernahm es 📅 o. Ä.).
    await page.typeChars(':Data');
    await nextFrame();
    s = await get();
    check('„:Data“ zeigt keine :-Vorschläge', s.list === null, JSON.stringify(s.list));
    check('… Enter sendet „:Data“, wie getippt', (await sendNow()) === ':Data', JSON.stringify(state.sent.at(-1)));

    await page.typeChars('Zeile :(');
    await page.key('Enter', { shift: true });
    s = await get();
    check('Umschalt+Enter (Zeilenumbruch) schließt ab: „Zeile 🙁⏎“', s.value === 'Zeile 🙁\n', JSON.stringify(s.value));
    await clearInput();

    // ------------------------------------------------------------ Nicht ersetzen
    for (const text of ['https://x.de/:D ', 'Um 8:30 ', '`a :) ', 'Hallo:) ', ':Data ', ':):) ', '(Seite 8) ']) {
      await page.typeChars(text);
      s = await get();
      check(`„${text.trim()}“ bleibt`, s.value === text, JSON.stringify(s.value));
      await clearInput();
    }

    // ------------------------------------------------------------ „:“-Vorschläge wie bisher
    await page.typeChars(':bee');
    await nextFrame();
    s = await get();
    check('„:bee“ zeigt die Liste wie bisher', s.list?.[0] === ':bee:', JSON.stringify(s.list?.slice(0, 2)));
    await page.key('Enter');
    await sleep(50);
    await page.typeChars(' :bee: :) ');
    s = await get();
    check('Übernommen bzw. „:bee:“ → 🐝 genau einmal, danach :) → 🙂', s.value === '🐝 🐝 🙂 ', JSON.stringify(s.value));
    await page.key('z', { ctrl: true });
    await sleep(50);
    s = await get();
    check('… Strg+Z nimmt nur das letzte Ersetzen zurück', s.value === '🐝 🐝 :) ', JSON.stringify(s.value));
    await clearInput();

    // ------------------------------------------------------------ Neuzeichnen
    await page.typeChars('Bis gleich :)');
    await page.eval('renderComposer()');
    await focusInput();
    await page.eval(`(() => { const i = document.getElementById('input'); i.setSelectionRange(i.value.length, i.value.length); })()`);
    s = await get();
    check('Neu gezeichnetes Feld mit demselben Entwurf', s.value === 'Bis gleich :)', JSON.stringify(s.value));
    check('… Enter sendet trotzdem „Bis gleich 🙂“', (await sendNow()) === 'Bis gleich 🙂', JSON.stringify(state.sent.at(-1)));
    await page.typeChars('A :) ');
    await page.key('Backspace');
    await page.eval('renderComposer()');
    await focusInput();
    check('Zurückgeholtes bleibt auch nach dem Neuzeichnen', (await sendNow()) === 'A :)', JSON.stringify(state.sent.at(-1)));

    // ------------------------------------------------------------ Bearbeiten
    await page.eval(`startEdit(S.msgs.find((m) => m.id === 'a3'))`);
    await sleep(100);
    await page.typeChars(' :) ');
    s = await get();
    check('Beim Bearbeiten: „Bis morgen! 🙂 “', s.value === 'Bis morgen! 🙂 ' && s.editing, JSON.stringify(s));
    await page.key('Enter');
    await waitFor('bearbeitet', () => state.edits.length === 1, 3000).catch(() => false);
    check('… gespeichert als „Bis morgen! 🙂“', state.edits[0] === 'Bis morgen! 🙂', JSON.stringify(state.edits));
    await sleep(100);
    await page.eval(`startEdit({ ...S.msgs.find((m) => m.id === 'a3'), text: 'Alt :)' })`);
    await sleep(100);
    await page.typeChars(' neu');
    await page.key('Enter');
    await waitFor('bearbeitet', () => state.edits.length === 2, 3000).catch(() => false);
    check('Vorbelegter Text einer bearbeiteten Nachricht bleibt: „Alt :) neu“', state.edits[1] === 'Alt :) neu', JSON.stringify(state.edits));
    await sleep(100);

    // ------------------------------------------------------------ Text-Status
    await page.eval('textStatusDialog()');
    await waitFor('Status-Dialog', () => page.eval(`!!document.querySelector('.story-text-input')`), 3000);
    await page.eval(`document.querySelector('.story-text-input').focus()`);
    await page.typeChars('Sonne :) und (y)');
    const status = await page.eval(`document.querySelector('.story-text-input').value`);
    check('Text-Status: „Sonne 🙂 und (y)“ beim Tippen', status === 'Sonne 🙂 und (y)', JSON.stringify(status));
    await page.eval(`[...document.querySelectorAll('.story-dialog .buttons button')].at(-1).click()`);
    await waitFor('Status gepostet', () => state.stories.length === 1, 3000).catch(() => false);
    check('… gepostet als „Sonne 🙂 und 👍“', state.stories[0] === 'Sonne 🙂 und 👍', JSON.stringify(state.stories));
    await sleep(200);

    // ------------------------------------------------------------ Bildunterschriften
    const pngA = path.join(dir, 'strand.png');
    const pngB = path.join(dir, 'meer.png');
    fs.writeFileSync(pngA, PNG);
    fs.writeFileSync(pngB, PNG);
    await page.eval(`(async () => {
      const files = await api.registerPaths(${JSON.stringify([pngA, pngB])});
      openSendDialog(files.map((f) => attachment(f)));
    })()`);
    await waitFor('Sendedialog', () => page.eval(`!!document.querySelector('.send-dialog .sd-caption')`), 5000);
    const caption = () => page.eval(`document.querySelector('.send-dialog .sd-caption').value`);
    await page.eval(`document.querySelector('.send-dialog .sd-caption').focus()`);
    await page.typeChars('Strand :) toll :D');
    check('Sendedialog: Bildunterschrift „Strand 🙂 toll :D“ beim Tippen', (await caption()) === 'Strand 🙂 toll :D', JSON.stringify(await caption()));
    await page.eval(`(() => { const t = document.getElementById('toast'); if (t) t.hidden = true; })()`);
    await page.shot(shots, 'bildunterschrift', await page.eval(`(() => { const r = document.querySelector('.send-dialog .sd-bottom').getBoundingClientRect(); return { x: r.x, y: Math.max(0, r.y - 10), width: r.width, height: r.height + 10 }; })()`));
    // Emoji-Knopf an der Bildunterschrift: Die Auswahl liegt über der Sendeansicht (vorher unsichtbar darunter).
    await page.eval("document.querySelector('.send-dialog .sd-emoji').click()");
    const picker = await waitFor('Emoji-Auswahl', () => page.eval("(() => { const p = document.querySelector('.emoji-panel:not(.leaving)'); const cell = p?.querySelector('.ep-cell'); if (!cell) return null; const r = cell.getBoundingClientRect(); return { onTop: p.contains(document.elementFromPoint(r.x + r.width / 2, r.y + r.height / 2)), emoji: cell.textContent }; })()"), 3000).catch(() => null);
    check('Sendeansicht: Emoji-Knopf öffnet die Auswahl obenauf', !!picker?.onTop, JSON.stringify(picker));
    const beforePick = await caption();
    await page.eval("document.querySelector('.emoji-panel .ep-cell').click()");
    await sleep(50);
    const picked = await caption();
    check('… gewähltes Emoji landet in der Bildunterschrift', !!picker?.emoji && picked.startsWith(beforePick) && picked.includes(picker.emoji), JSON.stringify(picked));
    await page.eval('closeFloating()');
    // Bildunterschrift wie vorher – die Prüfungen danach rechnen damit.
    await page.eval(`(() => { const c = document.querySelector('.send-dialog .sd-caption'); c.value = ${JSON.stringify(beforePick)}; c.dispatchEvent(new Event('input', { bubbles: true })); c.focus(); c.setSelectionRange(c.value.length, c.value.length); })()`);
    // Zum zweiten Teil: „:D“ am Ende des ersten ist dann fertig getippt.
    await page.eval(`document.querySelectorAll('.send-dialog .sd-thumb')[1].click()`);
    await sleep(50);
    check('… zweiter Teil: eigenes, leeres Feld', (await caption()) === '', JSON.stringify(await caption()));
    await page.eval(`document.querySelector('.send-dialog .sd-caption').focus()`);
    await page.typeChars('Meer <3 ');
    await page.key('Backspace');
    check('… Rücktaste holt „<3“ zurück', (await caption()) === 'Meer <3', JSON.stringify(await caption()));
    await page.typeChars(' und ;)');
    await page.eval(`document.querySelectorAll('.send-dialog .sd-thumb')[0].click()`);
    await sleep(50);
    check('Zurück zum ersten Teil: „Strand 🙂 toll 😀“', (await caption()) === 'Strand 🙂 toll 😀', JSON.stringify(await caption()));
    await page.eval(`document.querySelectorAll('.send-dialog .sd-thumb')[1].click()`);
    await sleep(50);
    await page.eval(`document.querySelector('.send-dialog .sd-caption').focus()`);
    await page.key('Enter');
    await waitFor('Medien gesendet', () => state.media.length === 1, 8000).catch(() => false);
    check('Enter sendet: „Strand 🙂 toll 😀“ und „Meer <3 und 😉“ (Zurückgeholtes bleibt)', JSON.stringify(state.media[0]) === JSON.stringify(['Strand 🙂 toll 😀', 'Meer <3 und 😉']), JSON.stringify(state.media));
    check('… Sendedialog zu', await page.eval(`!document.querySelector('.send-dialog:not(.leaving)')`));
    await sleep(200);

    await page.eval(`(async () => { const [f] = await api.registerPaths(${JSON.stringify([pngA])}); photoStatusDialog(f); })()`);
    // Foto-Status in der Sendeansicht (sendview.js): Bildunterschrift unten, „Senden“ rechts.
    await waitFor('Foto-Status', () => page.eval(`!!document.querySelector('.send-dialog.sd-status .sd-caption')`), 5000);
    await page.eval(`document.querySelector('.send-dialog .sd-caption').focus()`);
    await page.typeChars('Abendrot :) herrlich :O');
    const photoCaption = await page.eval(`document.querySelector('.send-dialog .sd-caption').value`);
    check('Foto-Status: „Abendrot 🙂 herrlich :O“ beim Tippen', photoCaption === 'Abendrot 🙂 herrlich :O', JSON.stringify(photoCaption));
    await page.eval(`document.querySelector('.send-dialog .send').click()`);
    await waitFor('Foto-Status gepostet', () => state.stories.length === 2, 8000).catch(() => false);
    check('… gepostet mit „Abendrot 🙂 herrlich 😮“', state.stories[1]?.caption === 'Abendrot 🙂 herrlich 😮', JSON.stringify(state.stories));
    await sleep(200);

    // ------------------------------------------------------------ Schalter in Einstellungen → Chats
    const SETTING = "document.querySelector('#sidebar .emoticons-setting input')";
    await page.eval("showSection('settings'); openSettingsPage('chats')");
    await waitFor('Einstellungen', () => page.eval(`!!${SETTING}`), 3000);
    const item = await page.eval(`(() => { const i = ${SETTING}; return { text: i.closest('.set-row').querySelector('.set-title').textContent, checked: i.checked, role: i.getAttribute('role') }; })()`);
    check('Einstellungen → Chats: „Emoticons in Emojis umwandeln“, an', item.text === 'Emoticons in Emojis umwandeln' && item.checked && item.role === 'switch', JSON.stringify(item));
    await page.shot(shots, 'einstellungen', await page.eval(`(() => { const r = document.getElementById('sidebar').getBoundingClientRect(); return { x: r.x, y: r.y, width: r.width, height: r.height }; })()`));
    await page.eval("showSection('chats'); document.querySelector('.side-head .icon-btn:last-child').click()");
    check('Im Menü ⋮ steht er nicht mehr', await page.eval("!!document.querySelector('.menu.main-menu') && !document.querySelector('.menu .emoticons-menu')"));
    await page.eval("closeFloating(); showSection('settings'); openSettingsPage('chats')");
    await page.eval(`${SETTING}.click()`);
    await sleep(100);
    check('Ausgeschaltet: gemerkt', (await page.eval(`localStorage.getItem('emoticons')`)) === '0');
    await page.eval("showSection('chats')");
    await focusInput();
    await page.typeChars('Aus :) ');
    s = await get();
    check('… „:) “ bleibt beim Tippen', s.value === 'Aus :) ', JSON.stringify(s.value));
    await page.typeChars(':D');
    check('… und beim Senden: „Aus :) :D“', (await sendNow()) === 'Aus :) :D', JSON.stringify(state.sent.at(-1)));
    await page.eval("showSection('settings'); openSettingsPage('chats')");
    const off = await page.eval(`${SETTING}.checked`);
    await page.eval(`${SETTING}.click()`);
    await sleep(100);
    check('Wieder an (Schalter stand auf aus)', off === false && (await page.eval(`localStorage.getItem('emoticons')`)) === '1', String(off));
    await page.eval("showSection('chats')");
    await focusInput();
    await page.typeChars('An :) ');
    s = await get();
    check('… ersetzt wieder', s.value === 'An 🙂 ', JSON.stringify(s.value));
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
