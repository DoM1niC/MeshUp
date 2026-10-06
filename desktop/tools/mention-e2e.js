'use strict';

/**
 * Ende-zu-Ende-Test der Erwähnungen in Gruppen (@Name, Funktionsstufe 21) am Computer ohne echtes Handy. Startet MeshUp
 * unsichtbar und koppelt ein simuliertes Handy (Beispieldaten aus phone-sim.js, Tom erwähnt in „Schweden 2026“ mich,
 * Steven und alle). Geprüft wird über das DevTools-Protokoll mit echten Tasten und Mausklicks:
 *
 *  - Chatliste: „@“ an der Gruppe mit ungelesener Erwähnung,
 *  - Blase: Erwähnungen hervorgehoben, meine und „@alle“ stärker, mit dem Namen, unter dem ich die Person kenne; Klick
 *    öffnet den Chat mit ihr samt Info („mentionChat“),
 *  - Vorschläge nach „@“ wie bei WhatsApp: direkt über dem Feld, so breit wie dieses, in seiner Farbe; zuerst „@alle“ mit
 *    Erklärung, dann die Mitglieder ohne mich, gefiltert; Enter, Tab und Klick übernehmen („@Name “, ohne zu senden), Esc
 *    schließt; nicht im Einzelchat und nicht mit einer älteren App auf dem Handy,
 *  - Senden und Bearbeiten mit den Erwähnungen („send“/„edit“ mit mentions), Rücktaste in eine Erwähnung hinein löscht
 *    sie ganz, der Entwurf behält sie über einen Chatwechsel,
 *  - hell und dunkel (Bildschirmfotos mit --shots).
 *
 *   node tools/mention-e2e.js --dir <absoluter Datenordner> [--port 47665] [--debug-port 9525] [--keep] [--shots <Ordner>]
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

/** Zustand von Liste, Feld, Blase und Chatliste. */
const STATE = `(() => {
  const list = document.querySelector('.mention-suggest');
  const input = document.getElementById('input');
  const box = document.querySelector('.compose-box');
  const bubble = document.querySelector('.msg[data-id="mn1"] .text');
  const lr = list?.getBoundingClientRect();
  const br = box?.getBoundingClientRect();
  return {
    list: list ? [...list.querySelectorAll('.ms-item')].map((x) => x.querySelector('.ms-name').textContent + (x.querySelector('.ms-detail') ? ' | ' + x.querySelector('.ms-detail').textContent : '')) : null,
    listIds: list ? [...list.querySelectorAll('.ms-item')].map((x) => x.dataset.mention) : null,
    listSel: list ? [...list.children].findIndex((x) => x.classList.contains('selected')) : -1,
    listAbove: lr && br ? Math.round(lr.bottom) <= Math.round(br.top) && Math.round(br.top - lr.bottom) <= 10 : null,
    listWidth: lr && br ? Math.abs(Math.round(lr.width) - Math.round(br.width)) <= 2 && Math.abs(Math.round(lr.left) - Math.round(br.left)) <= 2 : null,
    listBg: list ? getComputedStyle(list).backgroundColor : null,
    boxBg: box ? getComputedStyle(box).backgroundColor : null,
    value: input?.value ?? null,
    caret: input?.selectionStart ?? null,
    mentions: input ? fieldMentions(input) : null,
    bubble: bubble ? bubble.textContent : null,
    marks: bubble ? [...bubble.querySelectorAll('.mention')].map((x) => ({ text: x.textContent, me: x.classList.contains('me'), link: x.getAttribute('role') === 'link', id: x.dataset.mention, weight: getComputedStyle(x).fontWeight })) : [],
    badge: !!document.querySelector('.chat-row[data-chat="g1"] .mention-badge'),
    badgeOther: !!document.querySelector('.chat-row[data-chat="aa11"] .mention-badge'),
    open: S.open,
    panel: S.panel,
  };
})()`;

async function main() {
  fs.mkdirSync(path.join(ROOT, 'build-test'), { recursive: true });
  const dir = path.resolve(arg('dir', null) || fs.mkdtempSync(path.join(ROOT, 'build-test', 'mention-e2e-')));
  fs.mkdirSync(dir, { recursive: true });
  fs.rmSync(path.join(dir, 'data'), { recursive: true, force: true });
  const port = Number(arg('port', 47665));
  const debugPort = Number(arg('debug-port', 9525));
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
    let emit = null;
    const demo = demoHandler(null, null, null, (m) => emit?.(m));
    demo.addMentionDemo();
    const ME = 'ab'.repeat(32);
    const STEVEN = 'c3'.repeat(32);
    const LUCAS = 'a1'.repeat(32);
    const TOM = 'd4'.repeat(32);
    phone = await connectPhone({ address: `127.0.0.1:${port}`, desktopKey: link.key, identity: KeyPair.generate(), secret: link.secret, name: 'Simuliertes Handy', handler: (req) => demo(req), features: { calls: 1, api: 21, appVersion: '0.1.sim' } });
    emit = (m) => phone.send(m);
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1100, height: 720, deviceScaleFactor: 1, mobile: false });
    await page.emulate(false);
    await waitFor('verbunden', () => page.eval('S.app?.connected === true && S.chatsLoaded === true'), 15000);
    await page.eval('MeshMotion.setEnabled(false)');
    const get = () => page.eval(STATE);
    const nextFrame = () => page.eval('new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r)))');
    const focusInput = () => page.eval(`document.getElementById('input').focus()`);
    const clearInput = async () => {
      await page.eval(`(() => { const i = document.getElementById('input'); i.focus(); i.select(); })()`);
      await page.key('Backspace');
      await sleep(30);
    };

    // ------------------------------------------------------------ Chatliste und Blase
    let s = await get();
    check('Chatliste: „@“ an der Gruppe mit ungelesener Erwähnung, nicht an anderen', s.badge && !s.badgeOther, JSON.stringify({ badge: s.badge, other: s.badgeOther }));
    await page.eval("openChat('g1')");
    await waitFor('Chat offen', () => page.eval("!!document.querySelector('.msg[data-id=\"mn1\"] .mention') && !!document.getElementById('compose-action')"));
    await sleep(300);
    s = await get();
    check(
      'Blase: Name, unter dem ich Steven kenne, statt des gesendeten – der übrige Text bleibt',
      s.bubble === '@Anna kannst du @Steven fragen? @alle bitte bis Freitag',
      JSON.stringify(s.bubble),
    );
    const [anna, steven, all] = s.marks;
    check('… drei Erwähnungen hervorgehoben', s.marks.length === 3, JSON.stringify(s.marks));
    check('… meine („@Anna“) und „@alle“ stärker, nicht antippbar', anna?.me && all?.me && !anna.link && !all.link && Number(anna.weight) >= 700, JSON.stringify([anna, all]));
    check('… „@Steven“ antippbar, halbfett', steven?.link && !steven.me && steven.id === STEVEN && Number(steven.weight) >= 600 && Number(steven.weight) < 700, JSON.stringify(steven));
    await page.shot(shots, 'erwaehnung-blase');

    // Klick auf „@Steven“: Chat mit ihm samt Info.
    await page.click(`(document.querySelector('.msg[data-id="mn1"] .mention[role="link"]'))`);
    await waitFor('Chat mit Steven', async () => (await get()).open === 'cc33', 4000).catch(() => false);
    s = await get();
    check('Klick auf „@Steven“ öffnet den Chat mit ihm und seine Info („mentionChat“)', s.open === 'cc33' && s.panel === 'info' && demo.mentionChats.at(-1)?.member === STEVEN && demo.mentionChats.at(-1)?.chat === 'g1', JSON.stringify({ open: s.open, panel: s.panel, asked: demo.mentionChats }));
    await page.eval('closePanel()');

    // ------------------------------------------------------------ Einzelchat: keine Vorschläge
    await page.eval("openChat('aa11')");
    await waitFor('Einzelchat', () => page.eval("S.open === 'aa11' && !!document.getElementById('input')"));
    await sleep(200);
    await clearInput();
    await focusInput();
    await page.typeChars('@');
    await nextFrame();
    s = await get();
    check('Einzelchat: „@“ zeigt keine Liste', s.list === null, JSON.stringify(s.list));
    await clearInput();

    // ------------------------------------------------------------ Vorschläge in der Gruppe
    await page.eval("openChat('g1')");
    await waitFor('Gruppe', () => page.eval("S.open === 'g1' && !!document.getElementById('input')"));
    await sleep(200);
    await clearInput();
    await focusInput();
    await page.typeChars('@');
    await waitFor('Liste', async () => !!(await get()).list, 4000).catch(() => false);
    s = await get();
    check(
      '„@“: zuerst „@alle“ mit Erklärung, dann die Mitglieder ohne mich (Name, darunter der Name in der Gruppe)',
      s.list?.[0] === '@alle | Erwähne alle Mitglieder in diesem Chat.' && JSON.stringify(s.listIds?.slice(1)) === JSON.stringify([LUCAS, STEVEN, TOM]) && !s.listIds.includes(ME),
      JSON.stringify(s.list),
    );
    check('… direkt über dem Feld und so breit wie dieses', s.listAbove && s.listWidth, JSON.stringify({ above: s.listAbove, width: s.listWidth }));
    check('… in der Farbe des Felds', s.listBg === s.boxBg, `${s.listBg} / ${s.boxBg}`);
    await page.shot(shots, 'erwaehnung-vorschlaege');
    await page.typeChars('st');
    await nextFrame();
    s = await get();
    check('„@st“: nur noch Steven', JSON.stringify(s.listIds) === JSON.stringify([STEVEN]), JSON.stringify(s.list));
    await page.key('Enter');
    await nextFrame();
    s = await get();
    check(
      '… Enter übernimmt „@Steven Burghardt “ (Name in der Gruppe), ohne zu senden',
      s.value === '@Steven Burghardt ' && s.list === null && demo.textSends.length === 0 && s.caret === 18,
      JSON.stringify({ value: s.value, caret: s.caret, list: s.list }),
    );
    check('… und merkt die Erwähnung', JSON.stringify(s.mentions) === JSON.stringify([{ id: STEVEN, start: 0, length: 17 }]), JSON.stringify(s.mentions));
    await page.typeChars('und ');
    await page.typeChars('@al');
    await nextFrame();
    s = await get();
    check('„@al“: nur „@alle“ (kein Name und kein Wort darin beginnt so)', s.listIds?.[0] === '*' && s.listIds.length === 1, JSON.stringify(s.list));
    await page.key('Tab');
    await nextFrame();
    await page.typeChars('hallo');
    s = await get();
    check('… Tab übernimmt „@alle “', s.value === '@Steven Burghardt und @alle hallo' && s.mentions?.[1]?.id === '*' && s.mentions[1].start === 22, JSON.stringify({ value: s.value, mentions: s.mentions }));
    await page.key('Enter');
    await waitFor('gesendet', () => demo.textSends.length > 0, 3000).catch(() => false);
    const sent = demo.textSends.at(-1);
    check(
      'Senden: Text und Erwähnungen an das Handy („send“ mit mentions)',
      sent?.text === '@Steven Burghardt und @alle hallo' && JSON.stringify(sent.mentions) === JSON.stringify([{ id: STEVEN, start: 0, length: 17 }, { id: '*', start: 22, length: 5 }]),
      JSON.stringify(sent),
    );
    await sleep(300);
    s = await get();
    check('… danach leer, ohne Erwähnungen', s.value === '' && s.mentions?.length === 0, JSON.stringify({ value: s.value, mentions: s.mentions }));
    const ownMarks = await waitFor('eigene Blase', () => page.eval(`(() => { const b = [...document.querySelectorAll('.msg.out')].at(-1); const m = b && [...b.querySelectorAll('.mention')]; return m?.length ? m.map((x) => x.className) : null; })()`), 3000).catch(() => null);
    check('Eigene Nachricht: Erwähnungen hervorgehoben, „@alle“ darin aber nicht wie meine', ownMarks?.length === 2 && ownMarks.every((c) => c === 'mention'), JSON.stringify(ownMarks));

    // ------------------------------------------------------------ Rücktaste, Klick, Esc
    await focusInput();
    await page.typeChars('@lu');
    await nextFrame();
    await page.click(`(document.querySelector('.ms-item[data-mention="${LUCAS}"]'))`);
    await nextFrame();
    s = await get();
    check('Klick auf Lucas übernimmt „@Lucas Brandt “', s.value === '@Lucas Brandt ' && s.mentions?.[0]?.id === LUCAS, JSON.stringify({ value: s.value, mentions: s.mentions }));
    await focusInput();
    await page.key('Backspace');
    await nextFrame();
    s = await get();
    check('Rücktaste: erst das Leerzeichen, die Erwähnung bleibt', s.value === '@Lucas Brandt' && s.mentions?.length === 1, JSON.stringify({ value: s.value, mentions: s.mentions }));
    await page.key('Backspace');
    await nextFrame();
    s = await get();
    check('… dann ist die ganze Erwähnung weg (nicht nur ein Buchstabe)', s.value === '' && s.mentions?.length === 0, JSON.stringify({ value: s.value, mentions: s.mentions }));
    await page.typeChars('Hi @to');
    await nextFrame();
    await page.key('ArrowDown');
    await page.key('Escape');
    await nextFrame();
    s = await get();
    check('Esc schließt die Liste, „Hi @to“ bleibt stehen', s.list === null && s.value === 'Hi @to', JSON.stringify({ list: s.list, value: s.value }));
    await clearInput();

    // ------------------------------------------------------------ Entwurf und Bearbeiten
    await focusInput();
    await page.typeChars('@to');
    await nextFrame();
    await page.key('Enter');
    await page.typeChars('kommst du?');
    await page.eval("openChat('aa11')");
    await sleep(200);
    await page.eval("openChat('g1')");
    await waitFor('Gruppe wieder', () => page.eval("S.open === 'g1' && !!document.getElementById('input')"));
    await sleep(200);
    s = await get();
    check('Entwurf behält die Erwähnung über den Chatwechsel', s.value === '@Tom Kälkert kommst du?' && s.mentions?.[0]?.id === TOM && s.mentions[0].length === 12, JSON.stringify({ value: s.value, mentions: s.mentions }));
    await clearInput();
    const own = await page.eval("S.msgs.filter((m) => m.outgoing && m.mentions?.length).at(-1)?.id || null");
    check('Gesendete Nachricht steht mit ihren Erwähnungen im Verlauf', !!own, String(own));
    if (own) {
      await page.eval(`startEdit(S.msgs.find((m) => m.id === ${JSON.stringify(own)}))`);
      await sleep(100);
      s = await get();
      check('Bearbeiten: Erwähnungen bleiben erhalten', JSON.stringify(s.mentions) === JSON.stringify([{ id: STEVEN, start: 0, length: 17 }, { id: '*', start: 22, length: 5 }]), JSON.stringify(s.mentions));
      await page.typeChars('!');
      await page.key('Enter');
      await waitFor('bearbeitet', () => demo.edits.length > 0, 3000).catch(() => false);
      const e = demo.edits.at(-1);
      check('… „edit“ mit Text und Erwähnungen', e?.text === '@Steven Burghardt und @alle hallo!' && e.mentions?.length === 2, JSON.stringify(e));
    }

    // ------------------------------------------------------------ Ältere App auf dem Handy
    await page.eval('S.app.phoneApi = 20');
    await clearInput();
    await focusInput();
    await page.typeChars('@');
    await nextFrame();
    await sleep(200);
    s = await get();
    check('Handy unter Stufe 21: keine Vorschläge (Erwähnungen dort nur als Text)', s.list === null, JSON.stringify(s.list));
    // Statt Stille ein Hinweis, warum nichts kommt – einmal je Sitzung.
    const hint = await page.eval("(() => { const t = document.getElementById('toast'); return t && !t.hidden ? t.textContent : null; })()");
    check('… mit Hinweis, dass das Handy aktualisiert werden muss', /Handy|phone/.test(hint || ''), hint);
    await page.eval('S.app.phoneApi = 21');
    await clearInput();

    // ------------------------------------------------------------ Dunkel
    await page.emulate(true);
    await sleep(300);
    await focusInput();
    await page.typeChars('@');
    await waitFor('Liste dunkel', async () => !!(await get()).list, 3000).catch(() => false);
    s = await get();
    check('Dunkel: Liste in der Farbe des Felds', s.listBg === s.boxBg && s.listBg !== 'rgb(255, 255, 255)', `${s.listBg} / ${s.boxBg}`);
    await page.shot(shots, 'erwaehnung-vorschlaege');
    await page.key('Escape');
    await clearInput();
    await page.shot(shots, 'erwaehnung-blase');
    await page.emulate(false);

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
