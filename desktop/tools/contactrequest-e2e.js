'use strict';

/**
 * Ende-zu-Ende-Test: Kontaktanfrage aus einer Gruppe heraus am Computer (Funktionsstufe 31, „contactRequest“) – wie das
 * Blatt in der App, ohne echtes Handy. Startet MeshUp unsichtbar und koppelt ein simuliertes Handy (phone-sim.js) mit
 * Jana Weber in „Schweden 2026“, die kein gespeicherter Kontakt ist (Tom erwähnt sie, sie schreibt selbst). Geprüft wird über
 * das DevTools-Protokoll mit echten Mausklicks:
 *
 *  - Klick auf ihre Erwähnung bzw. ihren Namen am Absender: Karte an der Stelle mit Name, „Nicht in deinen Kontakten“ und
 *    „Kontaktanfrage senden“, „Nachricht schreiben“, „Kontaktinfo“; Esc schließt sie,
 *  - gespeicherte Kontakte (Steven): wie bisher gleich die Info rechts,
 *  - „Kontaktinfo“: die Info rechts, dort „Kontaktanfrage senden“ hervorgehoben; „Nachricht schreiben“: ihr Chat
 *    („mentionChat“),
 *  - „Kontaktanfrage senden“: „contactRequest“ {chat, member}, Hinweis „Kontaktanfrage an Jana Weber gesendet“, danach
 *    öffnet der Klick gleich die Info (sie ist jetzt Kontakt),
 *  - ältere Handy-App (Stufe 26): wie bisher gleich die Info,
 *  - hell und dunkel (Bildschirmfotos der Karte mit --shots).
 *
 *   node tools/contactrequest-e2e.js [--dir <absoluter Datenordner>] [--port 47589] [--debug-port 9589] [--shots <Ordner>]
 */
const fs = require('node:fs');
const os = require('node:os');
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

/** Seite der Oberfläche über das DevTools-Protokoll (wie in memberinfo-e2e.js). */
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

  /** Echter Mausklick mitten auf das Element zum Selektor (bzw. dessen Ausdruck). */
  async click(selectorOrExpr) {
    const expr = selectorOrExpr.startsWith('(') ? selectorOrExpr : `document.querySelector(${JSON.stringify(selectorOrExpr)})`;
    const { x, y } = await this.eval(`(() => { const el = ${expr}; el.scrollIntoView({ block: 'center', behavior: 'instant' }); const r = el.getBoundingClientRect(); return { x: r.x + r.width / 2, y: r.y + r.height / 2 }; })()`);
    await this.send('Input.dispatchMouseEvent', { type: 'mouseMoved', x, y, button: 'none', buttons: 0 });
    await sleep(30);
    await this.send('Input.dispatchMouseEvent', { type: 'mousePressed', x, y, button: 'left', buttons: 1, clickCount: 1 });
    await this.send('Input.dispatchMouseEvent', { type: 'mouseReleased', x, y, button: 'left', buttons: 0, clickCount: 1 });
  }

  async key(key, code, keyCode) {
    const base = { key, code, windowsVirtualKeyCode: keyCode, nativeVirtualKeyCode: keyCode };
    await this.send('Input.dispatchKeyEvent', { type: 'rawKeyDown', ...base });
    await this.send('Input.dispatchKeyEvent', { type: 'keyUp', ...base });
  }

  async emulate(dark) {
    this.dark = dark;
    await this.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: dark ? 'dark' : 'light' }] });
  }

  /** Bildschirmfoto der Karte samt Umgebung nach dir/name(-dunkel).png. */
  async shot(dir, name) {
    if (!dir) return;
    await sleep(300);
    const area = await this.eval(
      "(() => { const r = document.querySelector('.menu.contact-request:not(.leaving)').getBoundingClientRect(); return { x: Math.max(0, r.x - 40), y: Math.max(0, r.y - 60), width: r.width + 80, height: r.height + 100 }; })()",
    );
    const r = await this.send('Page.captureScreenshot', { format: 'png', clip: { scale: 1, ...area } });
    fs.writeFileSync(path.join(dir, `${name}${this.dark ? '-dunkel' : ''}.png`), Buffer.from(r.data, 'base64'));
  }

  close() {
    this.ws.close();
  }
}

const STEVEN = 'c3'.repeat(32);
const JANA = 'e5'.repeat(32);

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-contactrequest-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  fs.rmSync(path.join(dir, 'data'), { recursive: true, force: true });
  const port = Number(arg('port', 47589));
  const debugPort = Number(arg('debug-port', 9589));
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
    demo.addMentionDemo();
    demo.addStrangerDemo();
    const asked = [];
    const handler = async (req) => {
      if (['memberInfo', 'mentionChat', 'contactRequest', 'chatInfo'].includes(req.t)) asked.push({ t: req.t, chat: req.chat ?? null, member: req.member ?? null });
      return demo(req);
    };
    phone = await connectPhone({ address: `127.0.0.1:${port}`, desktopKey: link.key, identity: KeyPair.generate(), secret: link.secret, name: 'Simuliertes Handy', handler, features: { calls: 1, api: 31, appVersion: '0.1.sim' } });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 860, deviceScaleFactor: 1, mobile: false });
    await page.emulate(false);
    await waitFor('verbunden', () => page.eval('S.app?.connected === true && S.chatsLoaded === true'), 15000);
    check('Handy meldet Stufe 31', (await page.eval('S.app?.phoneApi')) === 31, String(await page.eval('S.app?.phoneApi')));

    const card = () =>
      page.eval(`(() => {
        const c = document.querySelector('.menu.contact-request:not(.leaving)');
        if (!c) return null;
        return {
          name: c.querySelector('.cr-name')?.textContent ?? null,
          sub: c.querySelector('.cr-sub')?.textContent ?? null,
          buttons: [...c.querySelectorAll('button')].map((b) => b.textContent),
          primary: c.querySelector('button.primary')?.textContent ?? null,
          focused: document.activeElement?.closest('.menu.contact-request') === c,
          rect: (() => { const r = c.getBoundingClientRect(); return { left: r.left, top: r.top, right: r.right, bottom: r.bottom }; })(),
        };
      })()`);
    const cardShown = () => waitFor('Karte', card, 4000);
    const cardButton = (label) => `([...document.querySelectorAll('.menu.contact-request:not(.leaving) button')].find((b) => b.textContent === ${JSON.stringify(label)}))`;
    const memberShown = (key) =>
      waitFor(`Info zu ${key.slice(0, 8)}`, async () => {
        const s = await page.eval(
          "(() => { const b = document.querySelector('#panel .member-info'); return { panel: S.panel, key: b?.dataset.key ?? null, loading: !!document.querySelector('#panel .spinner'), text: b?.textContent ?? '', request: b?.querySelector('.info-action.accent')?.textContent ?? null }; })()",
        );
        return s.panel === 'member' && s.key === key && !s.loading ? s : null;
      });
    const mentionOf = (msgId, key) => `.msg[data-id="${msgId}"] .mention[role="link"][data-mention="${key}"]`;
    // Die Leiste rechts gleitet hinaus und der Verlauf wird breiter: erst klicken, wenn alles steht (sonst misst der Klick
    // eine Stelle, an der die Erwähnung gleich nicht mehr ist).
    const closePanel = async () => {
      await page.eval('closePanel()');
      let last = null;
      await waitFor(
        'Verlauf steht still',
        async () => {
          const now = await page.eval(`JSON.stringify(document.querySelector('${mentionOf('st1', JANA)}')?.getBoundingClientRect())`);
          const same = now === last;
          last = now;
          return same;
        },
        5000,
        200,
      );
    };
    const askedSince = (n) => asked.slice(n);

    await page.eval("openChat('g1')");
    await waitFor('Verlauf', () => page.eval(`!!document.querySelector('${mentionOf('st1', JANA)}')`), 8000);

    // ------------------------------------------------------------ Erwähnung eines Mitglieds ohne gespeicherten Kontakt
    let n = asked.length;
    await page.click(mentionOf('st1', JANA));
    let c = await cardShown();
    check('Klick auf die Erwähnung: Karte mit Name und „Nicht in deinen Kontakten“', c.name === 'Jana Weber' && c.sub === 'Nicht in deinen Kontakten', JSON.stringify(c));
    check('Drei Aktionen, „Kontaktanfrage senden“ hervorgehoben', c.buttons.join('|') === 'Kontaktanfrage senden|Nachricht schreiben|Kontaktinfo' && c.primary === 'Kontaktanfrage senden', c.buttons.join('|'));
    const anchor = await page.eval(`(() => { const r = document.querySelector('${mentionOf('st1', JANA)}').getBoundingClientRect(); return { left: r.left, right: r.right, bottom: r.bottom }; })()`);
    check('Die Karte steht an der Erwähnung', Math.abs(c.rect.top - anchor.bottom) < 40 || Math.abs(c.rect.bottom - anchor.bottom) < 80, JSON.stringify({ card: c.rect, anchor }));
    check('Fokus auf der ersten Aktion (Tastatur)', c.focused);
    check('Gefragt wird nur die Mitgliederliste – keine Info, keine Anfrage', askedSince(n).every((a) => a.t === 'chatInfo'), JSON.stringify(askedSince(n)));
    check('Keine Leiste rechts', (await page.eval('S.panel')) === null, String(await page.eval('S.panel')));
    await page.shot(shots, 'kontaktanfrage-01-karte');
    await page.key('Escape', 'Escape', 27);
    await waitFor('Karte zu', async () => !(await card()), 3000).catch(() => false);
    check('Esc schließt die Karte', !(await card()));

    // ------------------------------------------------------------ Gespeicherter Kontakt: wie bisher die Info
    n = asked.length;
    await page.click(mentionOf('mn1', STEVEN));
    let s = await memberShown(STEVEN);
    check('Gespeicherter Kontakt (Steven): gleich die Info rechts, keine Karte', !(await card()) && askedSince(n).some((a) => a.t === 'memberInfo' && a.member === STEVEN), JSON.stringify(askedSince(n)));
    check('… ohne „Kontaktanfrage senden“', s.request === null, String(s.request));
    await closePanel();

    // ------------------------------------------------------------ „Kontaktinfo“ und „Nachricht schreiben“
    await page.click('.msg[data-id="st2"] .sender');
    c = await cardShown();
    check('Klick auf den Namen am Absender: dieselbe Karte', c.name === 'Jana Weber', JSON.stringify(c));
    n = asked.length;
    await page.click(cardButton('Kontaktinfo'));
    s = await memberShown(JANA);
    check('„Kontaktinfo“: die Info rechts, die Karte ist zu', !(await card()) && /Nicht in deinen Kontakten/.test(s.text), s.text.slice(0, 120));
    check('… mit „Kontaktanfrage senden“ (hervorgehoben)', s.request === 'Kontaktanfrage senden', String(s.request));
    check('… gefragt „memberInfo“, keine Anfrage gesendet', askedSince(n).some((a) => a.t === 'memberInfo' && a.member === JANA) && !askedSince(n).some((a) => a.t === 'contactRequest'), JSON.stringify(askedSince(n)));
    await closePanel();

    // Ältere Handy-App (Stufe 26): wie bisher gleich die Info – auch ohne gespeicherten Kontakt.
    await page.eval('S.app.phoneApi = 26');
    await page.click(mentionOf('st1', JANA));
    s = await memberShown(JANA);
    check('Stufe 26: Klick auf die Erwähnung öffnet wie bisher gleich die Info', !(await card()) && s.request === null, JSON.stringify({ request: s.request }));
    await page.eval('S.app.phoneApi = 31');
    await closePanel();

    n = asked.length;
    await page.click(mentionOf('st1', JANA));
    await cardShown();
    await page.click(cardButton('Nachricht schreiben'));
    await waitFor('Chat mit Jana', async () => (await page.eval('S.open')) === JANA, 4000).catch(() => false);
    check('„Nachricht schreiben“: ihr Chat über „mentionChat“', (await page.eval('S.open')) === JANA && askedSince(n).some((a) => a.t === 'mentionChat' && a.member === JANA), JSON.stringify(askedSince(n)));

    // ------------------------------------------------------------ „Kontaktanfrage senden“
    await page.eval("openChat('g1')");
    await waitFor('Verlauf', () => page.eval(`!!document.querySelector('${mentionOf('st1', JANA)}')`), 8000);
    await page.emulate(true);
    await page.click(mentionOf('st1', JANA));
    await cardShown();
    const colors = await page.eval(
      "(() => { const c = document.querySelector('.menu.contact-request'); return { bg: getComputedStyle(c).backgroundColor, name: getComputedStyle(c.querySelector('.cr-name')).color }; })()",
    );
    check('Dunkel: Karte dunkel, Name hell', colors.bg !== 'rgb(255, 255, 255)' && colors.name !== 'rgb(0, 0, 0)', JSON.stringify(colors));
    await page.shot(shots, 'kontaktanfrage-01-karte');
    await page.emulate(false);
    n = asked.length;
    await page.click(cardButton('Kontaktanfrage senden'));
    await waitFor('Hinweis', async () => /Kontaktanfrage an Jana Weber gesendet/.test(await page.eval("document.getElementById('toast').textContent")), 4000).catch(() => false);
    check('Hinweis „Kontaktanfrage an Jana Weber gesendet“', /Kontaktanfrage an Jana Weber gesendet/.test(await page.eval("document.getElementById('toast').textContent")), await page.eval("document.getElementById('toast').textContent"));
    check('„contactRequest“ mit Gruppe und Mitglied – die Herkunft legt das Handy fest', askedSince(n).filter((a) => a.t === 'contactRequest').map((a) => `${a.chat}:${a.member}`).join() === `g1:${JANA}`, JSON.stringify(askedSince(n)));
    check('Die Karte ist zu', !(await card()));
    check('Das Handy hat sie jetzt als Kontakt', demo.contactRequests.length === 1);

    // Danach ist sie Kontakt: Der Klick öffnet gleich die Info (die Mitgliederliste kommt neu).
    n = asked.length;
    await page.click(mentionOf('st1', JANA));
    s = await memberShown(JANA);
    check('Danach: Klick auf die Erwähnung öffnet gleich die Info', !(await card()) && s.request === null && !/Nicht in deinen Kontakten/.test(s.text), JSON.stringify({ request: s.request, asked: askedSince(n) }));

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
