'use strict';

/**
 * Ende-zu-Ende-Test: Banner „… ist abwesend“ über dem Verlauf (Funktionsstufe 67, away.js; data.Away der App) ohne echtes Handy.
 * Startet MeshUp unsichtbar, koppelt ein simuliertes Handy (phone-sim.js) und prüft über das DevTools-Protokoll:
 *
 *  - laufende Abwesenheit: Banner mit Name, Zeitraum und Text; ein künftiger und ein vergangener Zeitraum: keins,
 *  - ein neuer Stand vom Handy blendet es im offenen Chat ein und aus, ohne die Eingabe anzutasten,
 *  - Beginn und Ende bestimmt der Computer selbst – ohne neue Nachricht vom Handy.
 *
 *   node tools/away-e2e.js [--dir <absoluter Datenordner>] [--port 47571] [--debug-port 9571] [--shots <Ordner>]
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

/** Seite der Oberfläche über das DevTools-Protokoll (wie in viewonce-e2e.js). */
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
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-away-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47571));
  const debugPort = Number(arg('debug-port', 9571));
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
    const demo = demoHandler();
    /** Die Demo-Chats, der erste Einzelchat mit [away]. */
    const chatsWith = async (away) => {
      const { chats } = await demo({ t: 'chats' });
      const peer = chats.find((c) => !c.group && !c.network && c.peerKey);
      return { peer, chats: chats.map((c) => (c.id === peer.id ? { ...c, away } : c)) };
    };
    const HOUR = 3600_000;
    let away = { from: Date.now() - HOUR, until: Date.now() + 48 * HOUR, text: 'Im Urlaub <b>ohne</b> Netz' };
    const handler = async (req) => (req.t === 'chats' ? { ...(await demo(req)), chats: (await chatsWith(away)).chats } : demo(req));
    phone = await connectPhone({
      address: `127.0.0.1:${port}`,
      desktopKey: link.key,
      identity: KeyPair.generate(),
      secret: link.secret,
      name: 'Simuliertes Handy',
      handler,
      features: { calls: 1, api: 67, appVersion: '0.1.sim67' },
    });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1200, height: 860, deviceScaleFactor: 1, mobile: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true && S.app?.phoneApi === 67'), 15000);
    await waitFor('Ladebildschirm weg', () => page.eval("!document.getElementById('boot') && S.chats.length > 0"), 15000);
    await page.eval('MeshMotion.setEnabled(false)');

    const { peer } = await chatsWith(null);
    const bar = () =>
      page.eval(`(() => {
        const b = document.getElementById('away-bar');
        return { hidden: !b || b.hidden || b.offsetHeight === 0, line: b?.children[0]?.textContent ?? '', text: b?.querySelector('.away-text')?.textContent ?? '', tags: b?.querySelectorAll('b').length ?? 0, height: b?.offsetHeight ?? 0 };
      })()`);
    const set = async (value) => {
      away = value;
      phone.send({ t: 'event', e: 'chats', chats: (await chatsWith(value)).chats });
    };
    const shown = (want) => waitFor(want ? 'Banner da' : 'Banner weg', async () => { const b = await bar(); return b.hidden !== want ? b : null; });

    await page.eval(`openChat(${JSON.stringify(peer.id)})`);
    await waitFor('Chat offen', () => page.eval(`S.open === ${JSON.stringify(peer.id)} && !!document.getElementById('input')`));
    let b = await shown(true);
    check('Laufende Abwesenheit: Name und Zeitraum', b.line.startsWith(`${peer.title} ist abwesend: `) && / – /.test(b.line), JSON.stringify(b));
    check('Eigener Text darunter, als Text und nicht als HTML', b.text === 'Im Urlaub <b>ohne</b> Netz' && b.tags === 0, JSON.stringify(b));
    check('Klein: höchstens zwei Zeilen', b.height <= 52, `${b.height}px`);
    await page.shot(shots, 'away-desktop-01');
    await page.shot(shots, 'away-desktop-01', true);

    // Angefangene Eingabe: Text, Fokus und das Feld selbst müssen den Wechsel des Banners überstehen.
    const field = () =>
      page.eval(`(() => {
        const i = document.getElementById('input');
        return { text: i.textContent || i.value, focus: document.activeElement === i, same: i === window.__field, active: document.activeElement?.id || document.activeElement?.tagName };
      })()`);
    await page.eval(`(() => { const i = window.__field = document.getElementById('input'); i.focus(); document.execCommand('insertText', false, 'angefangen'); })()`);
    const before = await field();
    await set(null);
    await shown(false);
    const after = await field();
    check('Beendet: Banner weg, die angefangene Eingabe bleibt samt Fokus', after.text === 'angefangen' && after.same && after.focus === before.focus && before.focus, JSON.stringify({ before, after }));

    await set({ from: Date.now() - 2 * HOUR, until: Date.now() - HOUR, text: '' });
    await sleep(300);
    check('Vergangener Zeitraum: kein Banner', (await bar()).hidden);

    // Beginnt in 1,5 s und dauert 2 s – das Handy meldet dazu nichts mehr.
    const from = Date.now() + 1500;
    await set({ from, until: from + 2000, text: '' });
    await sleep(300);
    check('Künftiger Zeitraum: noch kein Banner', (await bar()).hidden);
    b = await shown(true);
    check('Erscheint zu Beginn von selbst, ohne Text nur eine Zeile', Date.now() >= from && b.text === '' && b.height <= 34, JSON.stringify(b));
    await shown(false);
    check('Verschwindet am Ende von selbst', Date.now() >= from + 2000);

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
