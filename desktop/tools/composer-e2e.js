'use strict';

/**
 * Ende-zu-Ende-Test des Knopfs rechts neben dem Eingabefeld am Computer ohne echtes Handy – wie in der App (M3 Expressive):
 * eine Fläche in der Akzentfarbe, leer mit Mikrofon als abgerundetes Quadrat, sobald Text da ist mit Senden als Kreis (die
 * Form wechselt, das Senden-Symbol ploppt kurz auf).
 * Startet MeshUp unsichtbar (Mikrofon: Chromium-Attrappe) und koppelt ein simuliertes Handy (Beispieldaten aus
 * phone-sim.js). Geprüft wird über das DevTools-Protokoll:
 *
 *  - leer = Mikrofon im abgerundeten Quadrat (Klick nimmt auf), nur Leerzeichen und Zeilenumbrüche zählen als leer,
 *  - Text tippen = Senden-Knopf mit Einblenden, Feld leeren = wieder Mikrofon, ohne dass sich etwas verschiebt,
 *  - von hier aus gesetzter Text schaltet genauso um: Emoji aus dem Feld (Klick sendet dann, statt aufzunehmen),
 *    Leeren nach dem Senden (mit Ausblenden), nicht gesendet (Text zurück), Entwurf beim Chatwechsel,
 *    Bearbeiten (Häkchen „Speichern“) und Abbrechen, Antworten,
 *  - Rechtsklick „Senden planen“ nur auf dem Senden-Knopf, gesperrte Sprachnachrichten (älteres Handy),
 *  - hell und dunkel in der Akzentfarbe, ohne Bewegung (prefers-reduced-motion) nur Überblenden.
 *
 *   node tools/composer-e2e.js --dir <absoluter Datenordner> [--port 47595] [--debug-port 9453] [--keep] [--shots <Ordner>]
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
/** Länger als Ein- und Ausblenden (0,2 s). */
const settle = () => sleep(350);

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

/** Seite der Oberfläche über das DevTools-Protokoll (wie in msginfo-e2e.js). */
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
    this.media = { dark: false, reduce: false };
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

  /** Tippen wie über die Tastatur (input-Ereignis). */
  async type(text) {
    await this.eval(`document.getElementById('input').focus()`);
    await this.send('Input.insertText', { text });
  }

  async key(key, keyCode) {
    await this.send('Input.dispatchKeyEvent', { type: 'rawKeyDown', key, code: key, windowsVirtualKeyCode: keyCode, nativeVirtualKeyCode: keyCode });
    await this.send('Input.dispatchKeyEvent', { type: 'keyUp', key, code: key, windowsVirtualKeyCode: keyCode, nativeVirtualKeyCode: keyCode });
  }

  /** Feld leeren wie von Hand: alles markieren, Rücktaste. */
  async clear() {
    await this.eval(`(() => { const i = document.getElementById('input'); i.focus(); i.select(); })()`);
    await this.key('Backspace', 8);
  }

  /** Echter Mausklick (links oder rechts) mitten auf den Platz rechts neben dem Feld. */
  async clickAction(button = 'left') {
    const { x, y } = await this.eval(`(() => { const r = document.getElementById('compose-action').getBoundingClientRect(); return { x: r.x + r.width / 2, y: r.y + r.height / 2 }; })()`);
    await this.send('Input.dispatchMouseEvent', { type: 'mouseMoved', x, y, button: 'none', buttons: 0 });
    await sleep(80);
    await this.send('Input.dispatchMouseEvent', { type: 'mousePressed', x, y, button, buttons: button === 'left' ? 1 : 2, clickCount: 1 });
    await this.send('Input.dispatchMouseEvent', { type: 'mouseReleased', x, y, button, buttons: 0, clickCount: 1 });
    // Maus wieder weg – sonst zeigt das Mikrofon den Hover-Kreis.
    await this.send('Input.dispatchMouseEvent', { type: 'mouseMoved', x: 5, y: 5, button: 'none', buttons: 0 });
  }

  async emulate(media) {
    Object.assign(this.media, media);
    await this.send('Emulation.setEmulatedMedia', {
      features: [
        { name: 'prefers-color-scheme', value: this.media.dark ? 'dark' : 'light' },
        { name: 'prefers-reduced-motion', value: this.media.reduce ? 'reduce' : 'no-preference' },
      ],
    });
  }

  /** Bildschirmfoto nach dir/name.png: der untere Teil des Gesprächs mit dem Eingabefeld. */
  async shot(dir, name) {
    if (!dir) return;
    const clip = await this.eval(`(() => { const c = document.getElementById('conversation').getBoundingClientRect(); return { x: c.x, y: c.bottom - 190, width: c.width, height: 190, scale: 1 }; })()`);
    const r = await this.send('Page.captureScreenshot', { format: 'png', clip });
    fs.writeFileSync(path.join(dir, `${name}${this.media.dark ? '-dunkel' : ''}.png`), Buffer.from(r.data, 'base64'));
  }

  close() {
    this.ws.close();
  }
}

/** Zustand des Knopfs rechts neben dem Eingabefeld. */
const STATE = `(() => {
  const a = document.getElementById('compose-action');
  if (!a) return null;
  const mic = document.getElementById('mic-btn');
  const send = document.getElementById('send-btn');
  const input = document.getElementById('input');
  const r = a.getBoundingClientRect();
  const hit = document.elementFromPoint(r.x + r.width / 2, r.y + r.height / 2)?.closest('button');
  const cs = (el) => getComputedStyle(el);
  const shown = (el) => cs(el).visibility === 'visible' && cs(el).opacity !== '0' && !el.inert;
  const iconOf = (el) => Object.keys(ICONS).find((k) => ICONS[k] === el.querySelector('path')?.getAttribute('d')) || null;
  const probe = document.body.appendChild(Object.assign(document.createElement('i'), { style: 'color: var(--accent); background: var(--text-2); border-color: var(--on-accent)' }));
  const accent = cs(probe).color;
  const text2 = cs(probe).backgroundColor;
  const onAccent = cs(probe).borderTopColor;
  probe.remove();
  // Die Fläche hinter beiden Knöpfen (::before), deren Form wechselt.
  const plate = getComputedStyle(a, '::before');
  return {
    ready: a.classList.contains('ready'),
    mic: shown(mic),
    send: shown(send),
    hit: hit === mic ? 'mic' : hit === send ? 'send' : hit ? hit.className : null,
    micClass: mic.className,
    plateBg: plate.backgroundColor,
    plateRadius: plate.borderTopLeftRadius,
    onAccent,
    micBg: cs(mic).backgroundColor,
    micColor: cs(mic).color,
    micIcon: iconOf(mic),
    micTitle: mic.title,
    micLabel: mic.getAttribute('aria-label'),
    micDisabled: mic.disabled,
    sendBg: cs(send).backgroundColor,
    sendColor: cs(send).color,
    sendRound: cs(send).borderRadius === '50%',
    sendIcon: iconOf(send),
    sendTitle: send.title,
    sendLabel: send.getAttribute('aria-label'),
    sendHiddenTransform: cs(send).transform,
    accent,
    text2,
    slot: [r.x, r.y, r.width, r.height].map(Math.round).join(','),
    box: Math.round(document.querySelector('.compose-box').getBoundingClientRect().width),
    value: input.value,
    focused: document.activeElement === input,
    draft: S.drafts.get(S.open) ?? null,
  };
})()`;

/** Deckkraft und Maßstab des Senden-Knopfs je Bild, ms lang. */
const SAMPLE = (ms) => `new Promise((resolve) => {
  const out = [];
  const t0 = performance.now();
  const step = () => {
    const b = document.getElementById('send-btn');
    if (b) {
      const cs = getComputedStyle(b);
      const m = /matrix\\(([^,]+)/.exec(cs.transform);
      out.push({ o: Number(cs.opacity), s: m ? Number(m[1]) : 1, v: cs.visibility });
    }
    if (performance.now() - t0 < ${ms}) requestAnimationFrame(step);
    else resolve(out);
  };
  requestAnimationFrame(step);
})`;

const between = (frames, key, lo, hi) => frames.some((f) => f[key] > lo && f[key] < hi);
const brief = (frames) => frames.map((f) => `${f.o.toFixed(2)}/${f.s.toFixed(2)}`).join(' ');

async function main() {
  fs.mkdirSync(path.join(ROOT, 'build-test'), { recursive: true });
  const dir = path.resolve(arg('dir', null) || fs.mkdtempSync(path.join(ROOT, 'build-test', 'composer-e2e-')));
  fs.mkdirSync(dir, { recursive: true });
  fs.rmSync(path.join(dir, 'data'), { recursive: true, force: true });
  const port = Number(arg('port', 47595));
  const debugPort = Number(arg('debug-port', 9453));
  const shots = arg('shots', null) && path.resolve(arg('shots'));
  if (shots) fs.mkdirSync(shots, { recursive: true });
  const log = fs.createWriteStream(path.join(dir, 'electron.log'));
  const env = { ...process.env, MESHUP_HIDDEN: '1', MESHUP_NO_TRAY: '1', MESHUP_NO_UPDATE: '1', MESHUP_PRINT_PAIRING: '1', MESHUP_DATA_DIR: path.join(dir, 'data'), MESHUP_PORT: String(port) };
  delete env.ELECTRON_RUN_AS_NODE;
  const child = spawn(require('electron'), [ROOT, `--remote-debugging-port=${debugPort}`, '--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream', '--lang=de'], {
    env,
    stdio: ['ignore', 'pipe', 'pipe'],
  });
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
    const state = { sent: [], failSend: false };
    const handler = async (req) => {
      if (req.t === 'send') {
        if (state.failSend) throw new Error('Handy gerade nicht erreichbar');
        state.sent.push(req);
      }
      return demo(req);
    };
    phone = await connectPhone({ address: `127.0.0.1:${port}`, desktopKey: link.key, identity: KeyPair.generate(), secret: link.secret, name: 'Simuliertes Handy', handler, features: { calls: 1, api: 8, appVersion: '0.1.sim' } });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1100, height: 720, deviceScaleFactor: 1, mobile: false });
    await page.emulate({ dark: false, reduce: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true'), 15000);
    await page.eval("openChat('aa11')");
    await waitFor('Chat offen', () => page.eval("!!document.querySelector('.msg[data-id=\"a3\"]') && !!document.getElementById('compose-action')"));
    await settle();
    const get = () => page.eval(STATE);

    // ------------------------------------------------------------ Leer: Mikrofon im abgerundeten Quadrat
    const empty = await get();
    check('Leer: Mikrofon sichtbar, Senden-Knopf nicht', empty.mic && !empty.send && !empty.ready && empty.hit === 'mic', JSON.stringify({ mic: empty.mic, send: empty.send, hit: empty.hit }));
    check(
      '… im abgerundeten Quadrat (16 px) in der Akzentfarbe wie in der App',
      empty.plateBg === empty.accent && empty.plateRadius === '16px' && empty.micColor === empty.onAccent && empty.micIcon === 'mic',
      `Fläche ${empty.plateBg} (${empty.plateRadius}), Symbol ${empty.micColor}`,
    );
    check('… Tooltip und aria-label „Sprachnachricht aufnehmen“', empty.micTitle === 'Sprachnachricht aufnehmen' && empty.micLabel === 'Sprachnachricht aufnehmen' && !empty.micDisabled);
    await page.shot(shots, 'eingabe-leer');

    // Nur Leerzeichen und Zeilenumbrüche zählen als leer.
    await page.type('   \n  ');
    await settle();
    const blank = await get();
    check('Nur Leerzeichen/Zeilenumbrüche: weiter Mikrofon', blank.mic && !blank.send && blank.value === '   \n  ', JSON.stringify(blank.value));
    await page.clear();

    // ------------------------------------------------------------ Tippen: Senden-Knopf blendet ein
    let sampling = page.eval(SAMPLE(450));
    await page.type('Hallo Lucas');
    let frames = await sampling;
    const typed = await get();
    check('Text getippt: Senden-Knopf statt Mikrofon', typed.send && !typed.mic && typed.ready && typed.hit === 'send', JSON.stringify({ mic: typed.mic, send: typed.send, hit: typed.hit }));
    check('… rund in der Akzentfarbe mit Papierflieger (die Fläche wird zum Kreis)', typed.sendRound && typed.plateBg === typed.accent && typed.plateRadius === '26px' && typed.sendColor === typed.onAccent && typed.sendIcon === 'send', `${typed.plateBg} ${typed.plateRadius} (Akzent ${typed.accent})`);
    check('… Tooltip und aria-label „Senden“', typed.sendTitle === 'Senden' && typed.sendLabel === 'Senden');
    check('… blendet ein und ploppt auf (Zwischenwerte)', between(frames, 'o', 0.05, 0.95) && between(frames, 's', 0.45, 0.98) && frames.at(-1).o === 1 && frames.at(-1).s === 1, brief(frames.slice(0, 12)));
    check('… nichts verschiebt sich (Platz und Eingabefeld gleich groß)', typed.slot === empty.slot && typed.box === empty.box, `${empty.slot} → ${typed.slot}, Feld ${empty.box} → ${typed.box}`);
    await page.shot(shots, 'eingabe-text');

    // Rechtsklick: „Senden planen“ nur auf dem Senden-Knopf.
    await page.clickAction('right');
    const menu = await page.eval(`[...document.querySelectorAll('.menu button')].map((b) => b.textContent)`);
    check('Rechtsklick auf Senden: „Senden planen“', JSON.stringify(menu) === '["Senden planen"]', JSON.stringify(menu));
    await page.eval('closeFloating()');

    // ------------------------------------------------------------ Leeren: wieder Mikrofon
    sampling = page.eval(SAMPLE(450));
    await page.clear();
    frames = await sampling;
    await settle();
    const cleared = await get();
    check('Feld geleert: wieder Mikrofon', cleared.mic && !cleared.send && cleared.value === '' && cleared.hit === 'mic');
    check('… Senden-Knopf blendet aus (Zwischenwerte, dann unsichtbar)', between(frames, 'o', 0.05, 0.95) && frames.at(-1).v === 'hidden', brief(frames.slice(0, 12)));
    check('… ausgeblendet verkleinert', /^matrix\(0\.4, 0, 0, 0\.4/.test(cleared.sendHiddenTransform), cleared.sendHiddenTransform);
    await page.clickAction('right');
    check('Rechtsklick auf das Mikrofon: kein Menü', await page.eval(`!document.querySelector('.menu')`));
    await page.eval('closeFloating()');

    // ------------------------------------------------------------ Emoji aus dem Feld
    await page.eval(`document.querySelector('.compose-box .icon-btn').click()`);
    await waitFor('Emoji-Feld', () => page.eval(`!!document.querySelector('.emoji-panel .ep-cell')`), 3000);
    const emoji = await page.eval(`(() => { const b = document.querySelector('.emoji-panel .ep-cell'); b.click(); return b.textContent; })()`);
    await page.eval('closeFloating()');
    await settle();
    const withEmoji = await get();
    check('Emoji eingefügt: Senden-Knopf statt Mikrofon', withEmoji.send && !withEmoji.mic && withEmoji.value === emoji && withEmoji.hit === 'send', JSON.stringify({ value: withEmoji.value, send: withEmoji.send }));
    check('… als Entwurf gemerkt', withEmoji.draft === emoji);
    // Ein Klick sendet jetzt – vorher blieb das Mikrofon und der Klick nahm auf.
    sampling = page.eval(SAMPLE(450));
    await page.clickAction();
    frames = await sampling;
    await waitFor('send am Handy', () => state.sent.length === 1, 3000).catch(() => false);
    await settle();
    const afterSend = await get();
    check('Klick nach dem Emoji sendet (keine Aufnahme)', state.sent[0]?.text === emoji && (await page.eval('!S.recording')), JSON.stringify(state.sent.map((s) => s.text)));
    check('Nach dem Senden: wieder Mikrofon, Feld leer, Fokus im Feld', afterSend.mic && !afterSend.send && afterSend.value === '' && afterSend.draft === '' && afterSend.focused);
    check('… Senden-Knopf blendet nach dem Senden aus', between(frames, 'o', 0.05, 0.95) && frames.at(-1).v === 'hidden', brief(frames.slice(0, 12)));

    // Mit Enter senden.
    await page.type('Bis gleich!');
    await page.key('Enter', 13);
    await waitFor('send (Enter)', () => state.sent.length === 2, 3000).catch(() => false);
    await settle();
    const afterEnter = await get();
    check('Enter sendet, danach Mikrofon', state.sent[1]?.text === 'Bis gleich!' && afterEnter.mic && !afterEnter.send && afterEnter.value === '');
    check('… und man tippt gleich weiter (Fokus im Feld)', afterEnter.focused);

    // ------------------------------------------------------------ Nicht gesendet: Text zurück
    state.failSend = true;
    await page.type('Geht das?');
    await page.key('Enter', 13);
    await waitFor('Text zurück im Feld', () => page.eval(`document.getElementById('input').value === 'Geht das?'`), 3000).catch(() => false);
    await settle();
    const failed = await get();
    check('Nicht gesendet: Text zurück mit Senden-Knopf', failed.value === 'Geht das?' && failed.send && !failed.mic && failed.draft === 'Geht das?', JSON.stringify({ value: failed.value, send: failed.send }));
    state.failSend = false;

    // ------------------------------------------------------------ Entwurf beim Chatwechsel
    await page.eval("openChat('bb22')");
    await waitFor('Mama offen', () => page.eval(`S.open === 'bb22' && !!document.getElementById('compose-action')`), 3000);
    await settle();
    const other = await get();
    check('Anderer Chat ohne Entwurf: Mikrofon', other.mic && !other.send && other.value === '');
    await page.eval("openChat('aa11')");
    await waitFor('Lucas wieder offen', () => page.eval(`S.open === 'aa11' && !!document.getElementById('compose-action')`), 3000);
    await settle();
    const restored = await get();
    check('Zurück: Entwurf wiederhergestellt mit Senden-Knopf', restored.value === 'Geht das?' && restored.send && !restored.mic);

    // Neu gezeichnet (etwa nach einem Ereignis vom Handy), während man tippt: Text, Fokus und Cursor bleiben.
    await page.eval(`(() => { const i = document.getElementById('input'); i.focus(); i.setSelectionRange(3, 3); renderComposer(); })()`);
    const redrawn = await page.eval(`(() => { const i = document.getElementById('input'); return { value: i.value, focused: document.activeElement === i, caret: i.selectionStart, ready: document.getElementById('compose-action').classList.contains('ready') }; })()`);
    check('Neu gezeichnet: Text, Fokus, Cursor und Senden-Knopf bleiben', redrawn.value === 'Geht das?' && redrawn.focused && redrawn.caret === 3 && redrawn.ready, JSON.stringify(redrawn));

    // Antworten zeichnet das Eingabefeld neu – der Text bleibt.
    await page.eval(`startReply(S.msgs.find((m) => m.id === 'a1'))`);
    await settle();
    const reply = await get();
    check('Antworten: getippter Text bleibt, Senden-Knopf bleibt', reply.value === 'Geht das?' && reply.send && !!(await page.eval(`document.querySelector('#composer .reply-bar')`)));
    await page.eval(`(() => { S.replyTo = null; renderComposer(); })()`);

    // ------------------------------------------------------------ Bearbeiten: Häkchen „Speichern“
    await page.eval(`startEdit(S.msgs.find((m) => m.id === 'a3'))`);
    await settle();
    const edit = await get();
    check('Bearbeiten: Senden-Knopf mit Häkchen „Speichern“', edit.send && !edit.mic && edit.sendIcon === 'check' && edit.sendTitle === 'Speichern' && edit.sendLabel === 'Speichern' && edit.value === 'Bis morgen!');
    // Beim Bearbeiten fehlt wie in der App der „+“-Knopf (44 px + 8 px Abstand) – das Feld wird um so viel breiter.
    check('… der Knopf bleibt, wo er ist; ohne „+“ wird das Feld breiter', edit.slot === empty.slot && edit.box === empty.box + 52 && !(await page.eval(`document.querySelector('.compose-plus')`)), `${edit.slot}, Feld ${empty.box} → ${edit.box}`);
    // Hinweis „Nicht gesendet“ von eben nicht mit aufs Bild.
    await page.eval(`document.getElementById('toast').hidden = true`);
    await page.shot(shots, 'eingabe-bearbeiten');
    await page.clear();
    await settle();
    const editEmpty = await get();
    check('… auch geleert bleibt das Häkchen', editEmpty.send && !editEmpty.mic && editEmpty.sendIcon === 'check');
    await page.eval(`document.querySelector('#composer .reply-bar.edit .icon-btn').click()`);
    await settle();
    const cancelled = await get();
    check('Bearbeiten abgebrochen: Entwurf zurück mit Senden-Knopf', cancelled.value === 'Geht das?' && cancelled.send && cancelled.sendIcon === 'send' && cancelled.sendTitle === 'Senden');
    await page.clear();
    await page.eval(`startEdit(S.msgs.find((m) => m.id === 'a3'))`);
    await settle();
    await page.key('Escape', 27);
    await settle();
    const escaped = await get();
    check('Bearbeiten mit Escape abgebrochen (leerer Entwurf): Mikrofon', escaped.mic && !escaped.send && escaped.value === '');

    // ------------------------------------------------------------ Mikrofon: Aufnahme bzw. gesperrt
    await page.clickAction();
    const recording = await waitFor('Aufnahmeleiste', () => page.eval(`!!document.querySelector('.compose-row.recording') && !!S.recording`), 5000).catch(() => false);
    check('Klick aufs Mikrofon nimmt auf', recording);
    await page.eval('stopRecording(true)');
    await waitFor('Eingabe zurück', () => page.eval(`!S.recording && !!document.getElementById('compose-action')`), 5000);
    check('… abgebrochen: wieder Mikrofon', (await get()).mic);
    await page.eval(`(() => { S.app = { ...S.app, phoneApi: 1 }; renderComposer(); })()`);
    const locked = await get();
    check('Älteres Handy: Mikrofon gesperrt mit Hinweis', locked.micDisabled && locked.micTitle.startsWith('Sprachnachricht aufnehmen – ') && locked.micLabel === locked.micTitle, locked.micTitle);
    await page.type('Text geht trotzdem');
    await settle();
    const lockedText = await get();
    check('… Text: Senden-Knopf trotzdem bereit', lockedText.send && !lockedText.mic);
    await page.clear();
    await page.eval(`(() => { S.app = { ...S.app, phoneApi: 8 }; renderComposer(); })()`);

    // ------------------------------------------------------------ Dunkel
    await page.emulate({ dark: true });
    await waitFor('dunkel', () => page.eval(`matchMedia('(prefers-color-scheme: dark)').matches && !!document.getElementById('compose-action')`), 3000);
    await settle();
    const darkEmpty = await get();
    check('Dunkel leer: Mikrofon im Quadrat in der dunklen Akzentfarbe', darkEmpty.mic && darkEmpty.plateBg === darkEmpty.accent && darkEmpty.plateRadius === '16px' && darkEmpty.micColor === darkEmpty.onAccent, `${darkEmpty.plateBg} / ${darkEmpty.micColor}`);
    await page.shot(shots, 'eingabe-leer');
    await page.type('Hallo Lucas');
    await settle();
    const darkTyped = await get();
    check('Dunkel mit Text: Senden-Knopf in der dunklen Akzentfarbe', darkTyped.send && darkTyped.plateBg === darkTyped.accent && darkTyped.accent === 'rgb(77, 166, 255)', `${darkTyped.plateBg} / ${darkTyped.sendColor}`);
    await page.shot(shots, 'eingabe-text');
    // Hell/dunkel umschalten zeichnet alles neu – der getippte Text bleibt.
    await page.emulate({ dark: false });
    await waitFor('hell', () => page.eval(`!matchMedia('(prefers-color-scheme: dark)').matches && !!document.getElementById('compose-action')`), 3000);
    await settle();
    const light = await get();
    check('Zurück auf hell: Text und Senden-Knopf bleiben', light.value === 'Hallo Lucas' && light.send);
    await page.clear();
    await settle();

    // ------------------------------------------------------------ Höhe nach dem Senden
    const height = () => page.eval(`document.getElementById('input').getBoundingClientRect().height`);
    const single = await height();
    await page.type('Zeile 1\nZeile 2\nZeile 3\nZeile 4');
    await settle();
    const tall = await height();
    await page.key('Enter', 13);
    await waitFor('gesendet und geleert', () => page.eval(`document.getElementById('input').value === ''`), 3000);
    await settle();
    const after = await height();
    check('Mehrzeilig gesendet: Eingabefeld wieder einzeilig', tall > single + 20 && Math.abs(after - single) < 2, `${Math.round(single)} → ${Math.round(tall)} → ${Math.round(after)} px`);

    // ------------------------------------------------------------ Ohne Bewegung
    await page.emulate({ reduce: true });
    await settle();
    sampling = page.eval(SAMPLE(450));
    await page.type('Ruhig bitte');
    frames = await sampling;
    const calm = await get();
    check('prefers-reduced-motion: kein Aufploppen, nur Überblenden', calm.send && frames.every((f) => f.s === 1) && between(frames, 'o', 0.05, 0.95), brief(frames.slice(0, 12)));
    await page.clear();
    await settle();
    check('… ausgeblendet ohne Verkleinern', (await get()).sendHiddenTransform === 'none');
    await page.emulate({ reduce: false });

    // ------------------------------------------------------------ Langsame Verbindung: Nachricht bleibt stehen
    // Das Handy schickt die neueste Seite bei jeder Änderung – oft bevor es die eben geschriebene Nachricht gespeichert hat.
    // Die wartende Zeile darf dabei nicht verschwinden, und mit der echten Nachricht gibt es sie genau einmal.
    const slow = await page.eval(`(async () => {
      const text = 'Langsame Leitung ' + Date.now();
      const phoneList = S.msgs.filter((m) => !m.id.startsWith('pending-'));
      S.msgs = [...S.msgs, { id: 'pending-' + Date.now(), outgoing: true, sender: 'Du', senderKey: '', kind: KIND.TEXT, text, time: Date.now(), status: STATUS.PENDING, reactions: [] }];
      renderMessages(true);
      const rows = () => [...document.querySelectorAll('#messages .msg')].filter((el) => el.textContent.includes(text)).length;
      const before = rows();
      // Seite vom Handy ohne die neue Nachricht (etwa wegen einer Lesebestätigung).
      onEvent({ e: 'messages', chat: S.open, messages: phoneList });
      await new Promise((r) => setTimeout(r, 50));
      const during = rows();
      // Jetzt mit ihr (die Uhr des Handys eine Sekunde nach).
      onEvent({ e: 'messages', chat: S.open, messages: [...phoneList, { id: 'x-slow', outgoing: true, sender: 'Du', senderKey: '', kind: KIND.TEXT, text, time: Date.now() - 1000, status: 1, reactions: [] }] });
      await new Promise((r) => setTimeout(r, 50));
      // Nur diese: Frühere Sendungen dieses Tests meldet das simulierte Handy nicht zurück, sie warten noch.
      return { before, during, after: rows(), pending: S.msgs.filter((m) => m.id.startsWith('pending-') && m.text === text).length };
    })()`);
    check('Langsame Verbindung: eben gesendete Nachricht bleibt stehen, wenn das Handy eine Seite ohne sie schickt', slow.before === 1 && slow.during === 1, JSON.stringify(slow));
    check('… mit der echten Nachricht vom Handy genau einmal, nicht mehr wartend', slow.after === 1 && slow.pending === 0, JSON.stringify(slow));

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
