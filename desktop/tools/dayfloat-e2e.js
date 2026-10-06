'use strict';

/**
 * Ende-zu-Ende-Test des schwebenden Datums am Computer (dayfloat.js) ohne echtes Handy: Startet MeshUp unsichtbar
 * und koppelt ein simuliertes Handy, dessen Chat „Lucas Brandt“ Nachrichten über sechs Tage hat. Geprüft wird über
 * das DevTools-Protokoll:
 *
 *  - beim Öffnen des Chats keine Pille,
 *  - mit dem Mausrad erscheint sie mit dem Tag der obersten sichtbaren Nachricht und blendet danach aus,
 *  - sie weicht einem Trenner, der in ihren Streifen reicht, und steht nicht über dem Trenner ihres Tages,
 *  - Scrollen ohne den Nutzer (Neues kommt an, Liste springt) zeigt sie nicht,
 *  - sie nimmt keine Klicks an und ist für den Bildschirmleser verborgen; die Trenner sind Überschriften.
 *
 *   node tools/dayfloat-e2e.js --dir <absoluter Datenordner> [--port 47576] [--debug-port 9434] [--keep] [--shots <Ordner>]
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
const MIN = 60000;
const DAY = 24 * 60 * MIN;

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

  async capture(dir, name) {
    if (!dir) return;
    const r = await this.send('Page.captureScreenshot', { format: 'png' });
    fs.writeFileSync(path.join(dir, `${name}.png`), Buffer.from(r.data, 'base64'));
  }

  async scheme(dark) {
    await this.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: dark ? 'dark' : 'light' }] });
    await sleep(300);
  }

  close() {
    this.ws.close();
  }
}

/** Sechs Tage zu je zwölf Nachrichten, abwechselnd hin und her, unterschiedlich lang (wie DesktopApi.messageJson). */
function history() {
  const now = Date.now();
  const midnight = new Date();
  midnight.setHours(0, 0, 0, 0);
  const texts = [
    'Hey, wie sieht’s aus?',
    'Gut! Ich bin gerade unterwegs und melde mich später noch mal ausführlicher, wenn ich zu Hause bin.',
    'Alles klar 👍',
    'Hast du die Fotos vom Wochenende schon gesehen? Die vom See sind richtig schön geworden.',
    'Noch nicht, schick mal',
    'Mach ich heute Abend.',
  ];
  const list = [];
  for (let d = 5; d >= 0; d--) {
    for (let i = 0; i < 12; i++) {
      const time = d > 0 ? midnight.getTime() - d * DAY + 9 * 60 * MIN + i * 40 * MIN : Math.max(midnight.getTime() + i * 1000, now - (12 - i) * 2 * MIN);
      list.push({
        id: `d${d}m${i}`,
        outgoing: i % 2 === 1,
        sender: i % 2 ? 'Du' : 'Lucas Brandt',
        senderKey: i % 2 ? '' : 'aa11',
        kind: 0,
        text: `${texts[(i + d) % texts.length]} (${d}/${i})`,
        time,
        status: 3,
        deleted: false,
        forwarded: false,
        system: false,
        image: null,
        voice: null,
        file: null,
        link: null,
        location: null,
        reply: null,
        reactions: [],
      });
    }
  }
  return list;
}

function handlerWith(demo) {
  const messages = history();
  return async (req) => {
    if (req.t === 'open' && req.chat === 'aa11') return { chat: 'aa11', messages };
    if (req.t === 'more' && req.chat === 'aa11') return { chat: 'aa11', messages: [] };
    return demo(req);
  };
}

/** Zustand der Pille und was oben in der Liste steht. */
const STATE = `(() => {
  const box = document.getElementById('messages');
  const pill = document.getElementById('day-float');
  const top = box.getBoundingClientRect().top;
  const first = [...box.children].find((el) => el.dataset.time && el.getBoundingClientRect().bottom > top);
  return {
    shown: pill.classList.contains('show'),
    text: pill.firstChild.textContent,
    opacity: getComputedStyle(pill).opacity,
    topDay: first ? dayHeader(Number(first.dataset.time)) : null,
    topIsDay: first ? first.classList.contains('day') : false,
  };
})()`;

/**
 * Wie vom Nutzer gescrollt (ein Mausrad-Ereignis merkt die Absicht vor), dann genau so, dass [selector] mit seiner
 * Oberkante [offset] px unter dem oberen Rand der Liste steht.
 */
const placeTop = (selector, offset) => `(() => {
  const box = document.getElementById('messages');
  box.dispatchEvent(new WheelEvent('wheel', { deltaY: -1, bubbles: true }));
  const el = box.querySelector(${JSON.stringify(selector)});
  box.scrollTop += el.getBoundingClientRect().top - box.getBoundingClientRect().top - ${offset};
  return Math.round(el.getBoundingClientRect().top - box.getBoundingClientRect().top);
})()`;

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-dayfloat-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47576));
  const debugPort = Number(arg('debug-port', 9434));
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
    phone = await connectPhone({
      address: `127.0.0.1:${port}`,
      desktopKey: link.key,
      identity: KeyPair.generate(),
      secret: link.secret,
      name: 'Simuliertes Handy',
      handler: handlerWith(demoHandler()),
      features: { calls: 1, api: 6, appVersion: '0.1.sim' },
    });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1100, height: 720, deviceScaleFactor: 1, mobile: false });
    await page.scheme(false);
    await waitFor('verbunden', () => page.eval('S.app?.connected === true'), 15000);
    await page.eval("openChat('aa11')");
    await waitFor('Verlauf im Chat', () => page.eval("!!document.querySelector('.msg[data-id=\"d0m11\"]')"));
    await sleep(300);

    // ------------------------------------------------------------ Öffnen: keine Pille
    let s = await page.eval(STATE);
    check('Beim Öffnen des Chats keine Pille', !s.shown && s.opacity === '0', JSON.stringify(s));
    check('Pille für den Bildschirmleser verborgen', (await page.eval("document.getElementById('day-float').getAttribute('aria-hidden')")) === 'true');
    check('Trenner sind Überschriften', await page.eval("[...document.querySelectorAll('#messages .day')].every((d) => d.getAttribute('role') === 'heading')"));
    check('Trenner kleben nicht mehr oben', (await page.eval("getComputedStyle(document.querySelector('#messages .day')).position")) === 'static');

    // ------------------------------------------------------------ Mausrad: Pille mit dem Tag oben
    const box = await page.eval("(() => { const r = document.getElementById('messages').getBoundingClientRect(); return { x: r.left + r.width / 2, y: r.top + r.height / 2 }; })()");
    const before = await page.eval("document.getElementById('messages').scrollTop");
    let last = -1;
    // Steht nach dem Scrollen gerade ein Trenner oben, weicht die Pille ihm absichtlich aus – dann noch ein Stück weiter
    // (wo die Zeilen liegen, hängt an Schrift und Fenster).
    for (let n = 0, delta = -700; n < 4; n++, delta = -160) {
      const from = await page.eval("document.getElementById('messages').scrollTop");
      await page.send('Input.dispatchMouseEvent', { type: 'mouseWheel', x: box.x, y: box.y, deltaX: 0, deltaY: delta });
      // Sanftes Scrollen abwarten (scrollTop steht still), dann innerhalb der Sekunde danach prüfen.
      last = -1;
      await waitFor('Mausrad gescrollt', async () => {
        const now = await page.eval("document.getElementById('messages').scrollTop");
        const still = now === last && now < from;
        last = now;
        return still;
      }, 3000, 80);
      await sleep(60);
      s = await page.eval(STATE);
      if (!s.topIsDay) break;
    }
    check('Mausrad: Pille erscheint mit dem Tag der obersten Nachricht', s.shown && s.text === s.topDay, `${JSON.stringify(s)} (${before} → ${last})`);
    await page.capture(shots, 'computer-mausrad');
    check('Pille nimmt keine Klicks an', await page.eval("(() => { const r = document.querySelector('#day-float span').getBoundingClientRect(); const el = document.elementFromPoint(r.left + r.width / 2, r.top + r.height / 2); return !!el && !el.closest('#day-float'); })()"));
    await sleep(1900);
    s = await page.eval(STATE);
    check('Gut eine Sekunde nach dem Scrollen ausgeblendet', !s.shown && s.opacity === '0', JSON.stringify(s));

    // ------------------------------------------------------------ Mitten in einem Tag
    await page.eval(placeTop('.msg[data-id="d3m6"]', -10));
    await sleep(150);
    s = await page.eval(STATE);
    const day3 = await page.eval("dayHeader(S.msgs.find((m) => m.id === 'd3m6').time)");
    check('Oben angeschnittene Nachricht gibt den Tag vor', s.shown && s.text === day3, `${JSON.stringify(s)} erwartet ${day3}`);
    await page.capture(shots, 'computer-pille');
    await page.scheme(true);
    await page.eval(placeTop('.msg[data-id="d3m6"]', -10));
    await sleep(200);
    s = await page.eval(STATE);
    check('… auch dunkel', s.shown && s.text === day3, JSON.stringify(s));
    await page.capture(shots, 'computer-pille-dunkel');
    await page.scheme(false);
    // Der Wechsel hell/dunkel baut den Chat neu auf (Liste unten); erst danach weiter.
    await sleep(1900);

    // ------------------------------------------------------------ Trenner: keine doppelte Anzeige
    // Trenner des nächsten Tages 15 px unter dem oberen Rand: Die Pille läge halb über ihm.
    const sep2 = '.day[data-time="' + (await page.eval("String(S.msgs.find((m) => m.id === 'd2m0').time)")) + '"]';
    await page.eval(placeTop(sep2, 15));
    await sleep(250);
    s = await page.eval(STATE);
    check('Trenner im Streifen unter dem Rand: Pille weicht', !s.shown, JSON.stringify(s));
    await page.capture(shots, 'computer-trenner-im-streifen');
    // Weiter unten: wieder die Pille mit dem Tag darüber.
    await page.eval(placeTop(sep2, 90));
    await sleep(250);
    s = await page.eval(STATE);
    check('Trenner weiter unten: Pille mit dem Tag darüber', s.shown && s.text === day3, JSON.stringify(s));
    await page.capture(shots, 'computer-trenner-weiter-unten');
    // Trenner des Tages oben angeschnitten: Er zeigt das Datum schon.
    await page.eval(placeTop(sep2, -4));
    await sleep(250);
    s = await page.eval(STATE);
    check('Trenner des Tages oben: keine Pille darüber', !s.shown && s.topIsDay, JSON.stringify(s));
    await page.capture(shots, 'computer-trenner-oben');

    // ------------------------------------------------------------ Ohne den Nutzer: keine Pille
    await sleep(1900);
    await page.eval("document.getElementById('messages').scrollTop -= 500");
    await sleep(300);
    s = await page.eval(STATE);
    check('Scrollen ohne Nutzer (Liste springt) zeigt keine Pille', !s.shown, JSON.stringify(s));
    await page.eval('scrollToBottom()');
    await sleep(1900);
    await page.eval(
      "S.msgs = [...S.msgs, { id: 'neu1', outgoing: false, sender: 'Lucas Brandt', senderKey: 'aa11', kind: 0, text: 'Neue Nachricht', time: Date.now(), status: 3, reactions: [] }]; renderMessages();",
    );
    await sleep(300);
    s = await page.eval(STATE);
    check('Neue Nachricht unten: keine Pille', !s.shown && (await page.eval('S.atBottom')), JSON.stringify(s));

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
