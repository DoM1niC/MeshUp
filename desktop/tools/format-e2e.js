'use strict';

/**
 * Ende-zu-Ende-Test der Textformatierung wie bei WhatsApp am Computer ohne echtes Handy. Startet MeshUp unsichtbar mit
 * MESHUP_NOTIFY_LOG (Benachrichtigungen als JSON-Zeilen in einer Datei) und koppelt ein simuliertes Handy (phone-sim.js)
 * mit einem Chat voller Formate. Geprüft wird über das DevTools-Protokoll:
 *
 *  - Blase: fett, kursiv, durchgestrichen, Code, Monospace, Zitat, Listen, Link in Fett, keine Markierungen sichtbar,
 *    keine Formatierung an Wortgrenzen wie „2*3*4“ oder „snake_case_name“,
 *  - Zitat einer Antwort, Vorschau in der Chatliste (Dateinamen bleiben, wie sie sind),
 *  - Eingabefeld: Strg+B / Strg+I / Strg+Umschalt+X / Strg+Umschalt+M umschließen die Auswahl bzw. entfernen die
 *    Markierung, Strg+Z macht es rückgängig, Formatleiste bei markiertem Text, gesendet wird der Klartext mit Markierungen,
 *  - Benachrichtigung ohne Markierungen,
 *  - XSS-Versuch (HTML im Text) erscheint als Text, nichts davon läuft.
 *
 *   node tools/format-e2e.js --dir <absoluter Datenordner> [--port 47615] [--debug-port 9473] [--keep] [--shots <Ordner>]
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

  /** Taste wie über die Tastatur; modifiers: 2 = Strg, 8 = Umschalt. */
  async key(key, code, keyCode, modifiers = 0) {
    const base = { key, code, windowsVirtualKeyCode: keyCode, nativeVirtualKeyCode: keyCode, modifiers };
    await this.send('Input.dispatchKeyEvent', { type: 'rawKeyDown', ...base });
    await this.send('Input.dispatchKeyEvent', { type: 'keyUp', ...base });
  }

  /** Text ins Eingabefeld (leer) und Auswahl setzen. */
  async field(value, start, end) {
    await this.eval(`(() => {
      const i = document.getElementById('input');
      i.focus();
      i.value = ${JSON.stringify(value)};
      i.dispatchEvent(new Event('input', { bubbles: true }));
      i.setSelectionRange(${start}, ${end});
    })()`);
    await sleep(120);
  }

  input() {
    return this.eval(`(() => { const i = document.getElementById('input'); return { value: i.value, start: i.selectionStart, end: i.selectionEnd }; })()`);
  }

  async click(selector) {
    const { x, y } = await this.eval(`(() => { const r = document.querySelector(${JSON.stringify(selector)}).getBoundingClientRect(); return { x: r.x + r.width / 2, y: r.y + r.height / 2 }; })()`);
    await this.send('Input.dispatchMouseEvent', { type: 'mouseMoved', x, y, button: 'none', buttons: 0 });
    await this.send('Input.dispatchMouseEvent', { type: 'mousePressed', x, y, button: 'left', buttons: 1, clickCount: 1 });
    await this.send('Input.dispatchMouseEvent', { type: 'mouseReleased', x, y, button: 'left', buttons: 0, clickCount: 1 });
  }

  async theme(dark) {
    this.dark = dark;
    await this.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: dark ? 'dark' : 'light' }] });
  }

  /** Bildschirmfoto des Gesprächs nach dir/name(-dunkel).png. */
  async shot(dir, name) {
    if (!dir) return;
    const clip = await this.eval(`(() => { const c = document.getElementById('conversation').getBoundingClientRect(); return { x: c.x, y: c.y, width: c.width, height: c.height, scale: 1 }; })()`);
    const r = await this.send('Page.captureScreenshot', { format: 'png', clip });
    fs.writeFileSync(path.join(dir, `${name}${this.dark ? '-dunkel' : ''}.png`), Buffer.from(r.data, 'base64'));
  }

  close() {
    this.ws.close();
  }
}

// Eine Nachricht mit allen Formaten – dieselbe wie im Bildschirmfoto der App.
const ALL =
  '*fett* _kursiv_ ~durchgestrichen~ `code` und ```mono```\n' +
  '> Zitat mit *fett*\n' +
  '- eins\n' +
  '- zwei\n' +
  '1. erste\n' +
  'Link: *https://3dns.eu* und _www.3dns.eu_\n' +
  '2*3*4 snake_case_name';
const XSS = '<img src=x onerror="window.pwned=1"> *<b>fett</b>* <script>window.pwned=2</script> ```<i>mono</i>```';

/** Was die Blase zeigt (Text, Formate als Liste, Links, eingeschleuste Elemente). */
const BUBBLE = (id) => `(() => {
  const box = document.querySelector('.msg[data-id="${id}"] .text');
  if (!box) return null;
  const all = (sel) => [...box.querySelectorAll(sel)].map((e) => e.textContent);
  return {
    text: box.textContent,
    strong: all('strong'),
    em: all('em'),
    s: all('s'),
    code: all('code.fmt-code'),
    mono: all('code.fmt-mono'),
    quote: all('.fmt-quote'),
    bullet: all('.fmt-bullet'),
    numbered: all('.fmt-numbered'),
    links: [...box.querySelectorAll('a[data-url]')].map((a) => [a.textContent, a.dataset.url, !!a.closest('strong'), !!a.closest('em')]),
    injected: box.querySelectorAll('img, script, b, i').length,
    quoteStyle: (() => { const q = box.querySelector('.fmt-quote'); return q ? getComputedStyle(q).borderLeftWidth : null; })(),
    codeFont: (() => { const c = box.querySelector('code.fmt-code'); return c ? getComputedStyle(c).fontFamily : null; })(),
  };
})()`;

async function main() {
  fs.mkdirSync(path.join(ROOT, 'build-test'), { recursive: true });
  const dir = path.resolve(arg('dir', null) || fs.mkdtempSync(path.join(ROOT, 'build-test', 'format-e2e-')));
  fs.mkdirSync(dir, { recursive: true });
  fs.rmSync(path.join(dir, 'data'), { recursive: true, force: true });
  const port = Number(arg('port', 47615));
  const debugPort = Number(arg('debug-port', 9473));
  const shots = arg('shots', null) && path.resolve(arg('shots'));
  if (shots) fs.mkdirSync(shots, { recursive: true });
  const notesFile = path.join(dir, 'notes.jsonl');
  fs.rmSync(notesFile, { force: true });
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
    const demo = demoHandler();
    const now = Date.now();
    const base = { group: false, avatarId: null, lastOutgoing: false, lastStatus: 3, muted: false, pinned: false, favorite: false, online: false, status: null, typing: false };
    let chats = [
      { ...base, id: 'fmt1', title: 'Anna Berger', peerKey: 'f1'.repeat(32), lastText: '*Bis* _gleich_ 👋', lastKind: 0, lastTime: now - 60000, unread: 0 },
      { ...base, id: 'file1', title: 'Ben', peerKey: 'f2'.repeat(32), lastText: '📎 _entwurf_.pdf', lastKind: 5, lastTime: now - 120000, unread: 0 },
    ];
    const msg = (id, o) => ({ id, outgoing: false, sender: 'Anna Berger', senderKey: 'f1'.repeat(32), kind: 0, text: '', time: now, status: 3, deleted: false, forwarded: false, system: false, image: null, voice: null, file: null, link: null, location: null, reply: null, reactions: [], ...o });
    const messages = [
      msg('f1', { text: ALL, time: now - 5 * 60000 }),
      msg('x1', { text: XSS, time: now - 4 * 60000 }),
      msg('r1', { outgoing: true, sender: 'Du', senderKey: '', text: 'Genau so!', time: now - 3 * 60000, reply: { id: 'f1', kind: 0, sender: 'Anna Berger', text: ALL } }),
    ];
    const sent = [];
    const handler = (req) => {
      switch (req.t) {
        case 'chats':
          return { chats };
        case 'open':
        case 'more':
          if (req.chat === 'fmt1') return { chat: req.chat, messages: req.t === 'open' ? messages : [] };
          if (req.chat === 'file1') return { chat: req.chat, messages: [] };
          return demo(req);
        case 'send':
          sent.push(req);
          return { messageId: `s${sent.length}` };
        case 'stories':
          return { stories: [] };
        default:
          return demo(req);
      }
    };
    phone = await connectPhone({ address: `127.0.0.1:${port}`, desktopKey: link.key, identity: KeyPair.generate(), secret: link.secret, name: 'Simuliertes Handy', handler, features: { calls: 1, api: 8, appVersion: '0.1.sim' } });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1100, height: 760, deviceScaleFactor: 1, mobile: false });
    await page.theme(false);
    await waitFor('verbunden', () => page.eval('S.app?.connected === true'), 15000);
    await waitFor('Chatliste', () => page.eval('S.chats?.length === 2'));

    // ------------------------------------------------------------ Chatliste
    const list = await waitFor('Vorschau', () =>
      page.eval(`(() => {
        const rows = [...document.querySelectorAll('.chat-row .preview')];
        if (rows.length < 2) return null;
        return rows.map((p) => ({ text: p.textContent, strong: [...p.querySelectorAll('strong')].map((e) => e.textContent), em: [...p.querySelectorAll('em')].map((e) => e.textContent) }));
      })()`),
    );
    check('Chatliste: Vorschau formatiert, ohne Markierungen', list[0].text === 'Bis gleich 👋' && list[0].strong[0] === 'Bis' && list[0].em[0] === 'gleich', JSON.stringify(list[0]));
    check('Chatliste: Dateiname bleibt, wie er ist', list[1].text === '📎 _entwurf_.pdf' && !list[1].em.length, JSON.stringify(list[1]));
    const found = await page.eval(`(() => { S.query = 'bis gleich'; const n = visibleChats().length; S.query = ''; return n; })()`);
    check('Chatliste: Suche findet „bis gleich“ in „*Bis* _gleich_“', found === 1, String(found));

    // ------------------------------------------------------------ Benachrichtigungen (Chat nicht offen)
    // Nur die Benachrichtigungen – ohne Schließen ({t: 'close'}) und Zähler am Symbol ({t: 'badge'}).
    const notes = () => (fs.existsSync(notesFile) ? fs.readFileSync(notesFile, 'utf8').trim().split('\n').filter(Boolean).map((l) => JSON.parse(l)) : []).filter((n) => !n.t);
    chats = chats.map((c) =>
      c.id === 'fmt1'
        ? { ...c, unread: 1, lastText: '*Wichtig:* _bitte_ ~nicht~ `vergessen`\n- Brot\n- *Milch*', lastTime: Date.now() }
        : { ...c, unread: 1, lastText: '📎 _entwurf_.pdf', lastTime: Date.now() },
    );
    phone.send({ t: 'event', e: 'chats', chats });
    await waitFor('zwei Benachrichtigungen', () => notes().length >= 2);
    const byChat = Object.fromEntries(notes().map((n) => [n.chat, n]));
    check('Benachrichtigung ohne Markierungen', byChat.fmt1?.body === 'Wichtig: bitte nicht vergessen\n• Brot\n• Milch', JSON.stringify(byChat.fmt1?.body));
    check('Benachrichtigung: Dateiname unverändert', byChat.file1?.body === '📎 _entwurf_.pdf', JSON.stringify(byChat.file1?.body));

    // ------------------------------------------------------------ Blase
    await page.eval("openChat('fmt1')");
    await waitFor('Chat offen', () => page.eval(`!!document.querySelector('.msg[data-id="r1"]') && !!document.getElementById('input')`));
    await sleep(300);
    const b = await page.eval(BUBBLE('f1'));
    check('Blase: fett, kursiv, durchgestrichen', b.strong.includes('fett') && b.em.includes('kursiv') && b.s.includes('durchgestrichen'), JSON.stringify({ strong: b.strong, em: b.em, s: b.s }));
    check('Blase: Code und Monospace in Festbreitenschrift', b.code[0] === 'code' && b.mono[0] === 'mono' && /mono/i.test(b.codeFont || ''), JSON.stringify({ code: b.code, mono: b.mono, font: b.codeFont }));
    check('Blase: Zitat mit Strich, darin fett', b.quote[0] === 'Zitat mit fett' && b.strong.includes('fett') && b.quoteStyle === '3px', JSON.stringify({ quote: b.quote, border: b.quoteStyle }));
    check('Blase: Aufzählung mit „• “, nummerierte Liste', b.bullet.join('|') === '• eins|• zwei' && b.numbered[0] === '1. erste', JSON.stringify({ bullet: b.bullet, numbered: b.numbered }));
    check(
      'Blase: Links anklickbar, auch fett bzw. kursiv',
      JSON.stringify(b.links) === JSON.stringify([['https://3dns.eu', 'https://3dns.eu/', true, false], ['www.3dns.eu', 'https://www.3dns.eu', false, true]]),
      JSON.stringify(b.links),
    );
    check('Blase: Markierungen ausgeblendet, Wortgrenzen beachtet', !/[*_~`]/.test(b.text.replace('2*3*4 snake_case_name', '')) && b.text.endsWith('2*3*4 snake_case_name'), JSON.stringify(b.text));
    const q = await page.eval(`(() => { const t = document.querySelector('.msg[data-id="r1"] .quote .q-text'); return { text: t.textContent, strong: [...t.querySelectorAll('strong')].map((e) => e.textContent) }; })()`);
    check(
      'Zitat einer Antwort formatiert, ohne Markierungen',
      q.text.startsWith('fett kursiv durchgestrichen code und mono') && q.strong[0] === 'fett' && !/[*_~`]/.test(q.text.replace('2*3*4 snake_case_name', '')),
      JSON.stringify(q),
    );

    // ------------------------------------------------------------ XSS
    const x = await page.eval(BUBBLE('x1'));
    const xssRan = await page.eval('window.pwned ?? null');
    check(
      'XSS-Versuch erscheint als Text',
      x.injected === 0 && xssRan === null && x.text.includes('<img src=x onerror="window.pwned=1">') && x.strong[0] === '<b>fett</b>' && x.mono[0] === '<i>mono</i>' && x.text.includes('<script>'),
      JSON.stringify({ injected: x.injected, ran: xssRan, text: x.text }),
    );
    // Hell und dunkel; der Wechsel zeichnet die Oberfläche neu – danach kurz warten.
    await page.shot(shots, 'computer-blase');
    await page.theme(true);
    await sleep(600);
    await page.shot(shots, 'computer-blase');
    await page.theme(false);
    await sleep(600);

    // ------------------------------------------------------------ Eingabefeld: Tastenkürzel
    const CTRL = 2;
    const SHIFT = 8;
    await page.field('Hallo Welt', 6, 10);
    await page.key('b', 'KeyB', 66, CTRL);
    let f = await page.input();
    check('Strg+B umschließt die Auswahl', f.value === 'Hallo *Welt*' && f.start === 7 && f.end === 11, JSON.stringify(f));
    await page.key('b', 'KeyB', 66, CTRL);
    f = await page.input();
    check('Strg+B noch einmal entfernt die Markierung', f.value === 'Hallo Welt' && f.start === 6 && f.end === 10, JSON.stringify(f));
    await page.key('i', 'KeyI', 73, CTRL);
    f = await page.input();
    check('Strg+I kursiv', f.value === 'Hallo _Welt_', JSON.stringify(f));
    await page.key('z', 'KeyZ', 90, CTRL);
    f = await page.input();
    check('Strg+Z macht es rückgängig', f.value === 'Hallo Welt', JSON.stringify(f));
    await page.field('Hallo Welt', 6, 10);
    await page.key('X', 'KeyX', 88, CTRL | SHIFT);
    f = await page.input();
    check('Strg+Umschalt+X durchgestrichen', f.value === 'Hallo ~Welt~', JSON.stringify(f));
    await page.field('zeile 1\nzeile 2', 0, 15);
    await page.key('M', 'KeyM', 77, CTRL | SHIFT);
    f = await page.input();
    check('Strg+Umschalt+M Monospace (über Zeilen)', f.value === '```zeile 1\nzeile 2```' && f.start === 3 && f.end === 18, JSON.stringify(f));
    await page.field('eins\nzwei', 0, 9);
    await page.key('b', 'KeyB', 66, CTRL);
    f = await page.input();
    check('Mehrere Zeilen: je Zeile umschlossen', f.value === '*eins*\n*zwei*', JSON.stringify(f));
    check('Entwurf merkt den neuen Text', (await page.eval("S.drafts.get('fmt1')")) === '*eins*\n*zwei*');

    // ------------------------------------------------------------ Formatleiste bei markiertem Text
    await page.field('Hallo Welt', 6, 10);
    const bar = await waitFor('Formatleiste', () => page.eval(`(() => { const b = document.getElementById('format-bar'); return b && !b.hidden ? [...b.querySelectorAll('button')].map((x) => x.title) : null; })()`));
    check('Formatleiste erscheint bei markiertem Text', bar.length === 4 && bar[0] === 'Fett (Ctrl+B)' && bar[3] === 'Monospace (Ctrl+Shift+M)', JSON.stringify(bar));
    await page.shot(shots, 'computer-formatleiste');
    await page.click('#format-bar .fmt-format_strike');
    f = await page.input();
    check('Klick auf „Durchgestrichen“ umschließt die Auswahl', f.value === 'Hallo ~Welt~' && f.start === 7 && f.end === 11, JSON.stringify(f));
    await page.eval(`(() => { const i = document.getElementById('input'); i.setSelectionRange(i.value.length, i.value.length); i.dispatchEvent(new KeyboardEvent('keyup')); })()`);
    await sleep(100);
    check('Ohne Auswahl keine Formatleiste', await page.eval(`document.getElementById('format-bar').hidden`));

    // ------------------------------------------------------------ Senden: Klartext mit Markierungen
    await page.field('Das ist *fett*', 14, 14);
    await page.key('Enter', 'Enter', 13);
    await waitFor('gesendet', () => sent.length >= 1);
    check('Gesendet wird der Klartext mit Markierungen', sent[0].text === 'Das ist *fett*' && sent[0].chat === 'fmt1', JSON.stringify(sent[0]));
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
