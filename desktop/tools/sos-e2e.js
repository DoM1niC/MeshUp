'use strict';

/**
 * Ende-zu-Ende-Test der Notrufe am Computer ohne echtes Handy. Startet MeshUp unsichtbar, koppelt ein
 * simuliertes Handy (phone-sim.js) und spielt dessen SosManager: Ereignis „sos“ mit laufenden und
 * beendeten Notrufen, Anfragen sosAlerts und sosRespond. Geprüft wird über das DevTools-Protokoll:
 * Hinweisfenster mit Name, Text und Herkunft, „Ich komme“ geht ans Handy, die Pille oben bleibt,
 * solange der Notruf läuft, ein beendeter verschwindet.
 *
 *   node tools/sos-e2e.js [--dir <Datenordner>] [--port 47515] [--debug-port 9373] [--keep] [--shots <Ordner>]
 */
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawn } = require('node:child_process');
const { KeyPair } = require('../src/main/noise');
const { connectPhone, parsePairing } = require('./phone-sim');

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

/** Seite der Oberfläche über das DevTools-Protokoll. */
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

  click(selector) {
    return this.eval(`(() => { const el = document.querySelector(${JSON.stringify(selector)}); if (!el) throw new Error('nicht da: ${selector}'); el.click(); return true; })()`);
  }

  async shot(dir, name, dark = false) {
    if (!dir) return;
    await this.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: dark ? 'dark' : 'light' }] });
    await sleep(dark ? 400 : 250);
    const r = await this.send('Page.captureScreenshot', { format: 'png' });
    fs.writeFileSync(path.join(dir, `${name}${dark ? '-dunkel' : ''}.png`), Buffer.from(r.data, 'base64'));
    if (dark) await this.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: 'light' }] });
  }

  close() {
    this.ws.close();
  }
}

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-sos-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47515));
  const debugPort = Number(arg('debug-port', 9373));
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
    const now = Date.now();
    const anna = {
      id: 'f0'.repeat(16),
      key: 'a1'.repeat(32),
      name: 'Anna Berger',
      contact: true,
      avatarId: null,
      text: 'Am Grat gestürzt, Knöchel verletzt',
      lat: 47.050312,
      lon: 8.309276,
      accuracy: 18,
      locatedAt: now - 40000,
      receivedAt: now - 120000,
      updatedAt: now - 40000,
      endedAt: 0,
      direct: false,
      nearby: true,
      hops: 2,
      response: 0,
    };
    let alerts = [];
    const rpcs = [];
    const push = () => phone.send({ t: 'event', e: 'sos', alerts });
    const handler = (req) => {
      rpcs.push(req);
      switch (req.t) {
        case 'profile':
          return { name: 'Ben', about: '', key: 'ab'.repeat(32), shortId: 'abcd1234', avatarId: null };
        case 'chats':
          return { chats: [] };
        case 'sosAlerts':
          return { alerts };
        case 'sosRespond': {
          const a = alerts.find((x) => x.id === req.sos);
          if (!a) throw new Error('Notruf nicht gefunden');
          a.response = Math.max(a.response, req.kind === 'coming' ? 2 : 1);
          setTimeout(push, 50);
          return {};
        }
        case 'read':
        case 'close':
          return {};
        default:
          throw new Error('Nur auf dem Handy');
      }
    };
    phone = await connectPhone({
      address: `127.0.0.1:${port}`,
      desktopKey: link.key,
      identity: KeyPair.generate(),
      secret: link.secret,
      name: 'Simuliertes Handy',
      handler,
    });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await waitFor('verbunden', () => page.eval('S.app?.connected === true'), 15000);
    await waitFor('Oberfläche fragt laufende Notrufe ab', () => rpcs.some((r) => r.t === 'sosAlerts'));
    check('Beim Verbinden fragt die Oberfläche laufende Notrufe ab (sosAlerts)', true);
    check('Ohne Notruf nichts zu sehen', await page.eval("document.getElementById('sos-layer')?.childElementCount === 0"));

    // ------------------------------------------------------------ Neuer Notruf
    alerts = [anna];
    push();
    await waitFor('Hinweisfenster', () => page.eval("!!document.querySelector('.sos-dialog')"));
    const text = await page.eval("document.querySelector('.sos-dialog').innerText");
    check('Hinweisfenster mit Name, Text und Herkunft', /Anna Berger braucht Hilfe/.test(text) && /Knöchel verletzt/.test(text) && /2-mal weitergereicht/.test(text), text.replace(/\n/g, ' | '));
    check('Pille „Notruf“ oben', await page.eval("document.querySelectorAll('.sos-pill').length === 1"));
    check('„Karte öffnen“, weil ein Standort da ist', await page.eval("[...document.querySelectorAll('.sos-actions button')].some((b) => /Karte/.test(b.textContent))"));
    await page.shot(shots, 'sos-01-hinweis');
    await page.shot(shots, 'sos-01-hinweis', true);

    // ------------------------------------------------------------ „Ich komme“
    await page.click('.sos-replies .sos-primary');
    await waitFor('sosRespond kommt am Handy an', () => rpcs.some((r) => r.t === 'sosRespond' && r.sos === anna.id && r.kind === 'coming'));
    check('„Ich komme“ geht als sosRespond (coming) ans Handy', true);
    await waitFor('Fenster zu, Pille bleibt', () => page.eval("!document.querySelector('.sos-dialog') && document.querySelectorAll('.sos-pill').length === 1"));
    check('Nach der Antwort: Fenster zu, Pille bleibt, solange der Notruf läuft', true);
    await page.click('.sos-pill');
    await waitFor('wieder offen', () => page.eval("!!document.querySelector('.sos-dialog')"));
    check('Pille öffnet das Fenster wieder, mit Hinweis auf die eigene Antwort', /„Ich komme“ geantwortet/.test(await page.eval("document.querySelector('.sos-dialog').innerText")));
    check('Antwortknöpfe gesperrt', await page.eval("[...document.querySelectorAll('.sos-replies button')].every((b) => b.disabled)"));
    await page.shot(shots, 'sos-02-geantwortet');
    await page.eval("document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))");
    await waitFor('Escape schließt', () => page.eval("!document.querySelector('.sos-dialog')"));

    // ------------------------------------------------------------ Beendet
    alerts = [{ ...anna, endedAt: Date.now(), response: 2 }];
    push();
    await waitFor('beendet: nichts mehr zu sehen', () => page.eval("document.getElementById('sos-layer').childElementCount === 0"));
    check('Beendeter Notruf: Pille und Fenster verschwinden', true);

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
