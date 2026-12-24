#!/usr/bin/env node
'use strict';

/**
 * Ende-zu-Ende-Test: In einem Netz anmelden am Computer (Funktionsstufe 27, „netLogins“ …) – ohne echtes Handy. Startet
 * MeshUp unsichtbar und koppelt ein simuliertes Handy (phone-sim.js) mit einer Bridge, die Signal (QR-Code), Telegram
 * (Telefonnummer), Discord (Auswahlfeld) und LinkedIn (nur Web-Anmeldung am Handy) anbietet. Geprüft wird über das DevTools-Protokoll mit echten
 * Mausklicks:
 *
 *  - Einstellungen → „Verbundene Netze“ mit den Netzen, Logins und Wegen; LinkedIn per Cookies gesperrt („nur am Handy“),
 *  - Signal: Anmelden → „netLoginStart“, der Dialog zeigt den QR-Code (SVG vom Handy) mit Anleitung, dann „angemeldet“,
 *    „Schließen“ → „netLoginClose“,
 *  - Telegram: Eingabefeld für die Nummer, „Weiter“ erst mit gültiger Eingabe → „netLoginSubmit“ mit der Nummer,
 *  - Discord: Auswahlfeld für die Zwei-Faktor-Anmeldung, „Weiter“ erst mit Auswahl → „netLoginSubmit“ mit dem Wert der
 *    Bridge (nicht dem übersetzten Text),
 *  - ältere Handy-App (Stufe 26): keine Zeile in den Einstellungen.
 *
 *   node tools/netlogin-e2e.js [--dir <absoluter Datenordner>] [--shots <Ordner>] [--port 47573] [--debug-port 9573]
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

/** Seite der Oberfläche über das DevTools-Protokoll (wie in mention-e2e.js). */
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

  /** Bildschirmfoto der Leiste rechts nach dir/name(-dunkel).png. */
  async shot(dir, name) {
    if (!dir) return;
    await sleep(300);
    const area = await this.eval("(() => { const r = document.getElementById('panel').getBoundingClientRect(); return { x: r.x, y: r.y, width: r.width, height: r.height }; })()");
    const r = await this.send('Page.captureScreenshot', { format: 'png', clip: { scale: 1, ...area } });
    fs.writeFileSync(path.join(dir, `${name}${this.dark ? '-dunkel' : ''}.png`), Buffer.from(r.data, 'base64'));
  }

  close() {
    this.ws.close();
  }
}


const BRIDGE = 'bb'.repeat(32);
// Ein QR-Code-Bild wie vom Handy (DesktopNetLogin.qrSvg) – hier ein festes kleines SVG.
const QR = `data:image/svg+xml;base64,${Buffer.from('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 3 3"><rect width="3" height="3" fill="#fff"/><path d="M0,0h1v1h-1z"/></svg>').toString('base64')}`;

/** Auswahlfeld wie bei Discord mit Zwei-Faktor-Anmeldung (DesktopNetLogin.stepJson: Wert der Bridge, Text der App). */
const MFA = {
  type: 'user_input',
  step: 'mfa',
  instructions: 'Choose how you’d like to verify',
  fields: [
    {
      id: 'mfa_method',
      type: 'select',
      name: 'Verification Method',
      optional: false,
      options: [
        { value: 'Text me a code', label: 'Code per SMS schicken' },
        { value: 'Use my authenticator app', label: 'Code aus der Authenticator-App' },
      ],
    },
  ],
  phoneOnly: false,
};

/** Bridge und Anmeldungen wie DesktopNetLogin.json am Handy. */
class Logins {
  constructor() {
    this.active = [];
    this.asked = [];
    this.push = null;
  }

  networks() {
    return [
      { bridge: BRIDGE, bridgeName: 'Meine Bridge', network: 'signal', name: 'Signal', online: true, flows: [{ id: 'qr', name: 'QR-Code', text: 'Zum Scannen mit dem Handy', phoneOnly: false }], logins: [] },
      { bridge: BRIDGE, bridgeName: 'Meine Bridge', network: 'telegram', name: 'Telegram', online: true, flows: [{ id: 'phone', name: 'Telefonnummer', text: 'Der Code kommt in der Telegram-App', phoneOnly: false }], logins: [] },
      { bridge: BRIDGE, bridgeName: 'Meine Bridge', network: 'discord', name: 'Discord', online: true, flows: [{ id: 'machine', name: 'Zugangsdaten', text: 'Mit Passwort', phoneOnly: false }], logins: [] },
      { bridge: BRIDGE, bridgeName: 'Meine Bridge', network: 'linkedin', name: 'LinkedIn', online: true, flows: [{ id: 'cookies', name: 'Im Browser anmelden', text: '', phoneOnly: true }], logins: [{ id: 'li1', name: 'Anna Berger', status: 'connected', statusText: 'Verbunden' }] },
    ];
  }

  state() {
    return { networks: this.networks(), active: this.active };
  }

  emit() {
    this.push?.(this.state());
  }

  handle(req) {
    this.asked.push(req);
    if (req.t === 'netLogins') return this.state();
    if (req.t === 'netLoginStart') {
      const name = { signal: 'Signal', telegram: 'Telegram', discord: 'Discord' }[req.network];
      this.active = [{ bridge: req.bridge, network: req.network, name, flow: req.flow, process: 'p1', error: null, step: null }];
      setTimeout(() => {
        const step =
          req.network === 'signal'
            ? { type: 'display_and_wait', step: 'qr', instructions: 'Scan', how: 'In Signal auf dem Handy: Einstellungen → Verknüpfte Geräte', display: { type: 'qr', data: 'sgnl://linkdevice?x', expiresAt: Date.now() + 30000, qr: QR }, fields: [], phoneOnly: false }
            : { type: 'user_input', step: 'phone', instructions: 'Nummer eingeben', fields: [{ id: 'phone', type: 'phone_number', name: 'Telefonnummer', hint: 'mit Ländervorwahl', pattern: '\\+[0-9]{6,15}', optional: false }], phoneOnly: false };
        this.active = [{ ...this.active[0], step: req.network === 'discord' ? MFA : step }];
        this.emit();
      }, 200);
      return {};
    }
    if (req.t === 'netLoginSubmit') {
      setTimeout(() => {
        this.active = [{ ...this.active[0], step: { type: 'complete', step: 'done', fields: [], phoneOnly: false, loginId: 't1' } }];
        this.emit();
      }, 200);
      return {};
    }
    if (req.t === 'netLoginClose') {
      this.active = [];
      setTimeout(() => this.emit(), 50);
      return {};
    }
    return null;
  }
}

async function run(api, debugPort, port, dir) {
  const log = fs.createWriteStream(path.join(dir, `electron-${api}.log`));
  const env = { ...process.env, MESHUP_HIDDEN: '1', MESHUP_NO_TRAY: '1', MESHUP_NO_UPDATE: '1', MESHUP_PRINT_PAIRING: '1', MESHUP_DATA_DIR: path.join(dir, `data-${api}`), MESHUP_PORT: String(port) };
  delete env.ELECTRON_RUN_AS_NODE;
  fs.rmSync(env.MESHUP_DATA_DIR, { recursive: true, force: true });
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
    const logins = new Logins();
    const handler = async (req) => {
      if (api >= 27 && req.t.startsWith('netLogin')) return logins.handle(req);
      return demo(req);
    };
    phone = await connectPhone({ address: `127.0.0.1:${port}`, desktopKey: link.key, identity: KeyPair.generate(), secret: link.secret, name: 'Simuliertes Handy', handler, features: { calls: 1, api, appVersion: '0.1.sim' } });
    logins.push = (st) => phone.send({ t: 'event', e: 'netLogins', ...st });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 860, deviceScaleFactor: 1, mobile: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true && S.chatsLoaded === true'), 15000);
    await page.click('[data-section="settings"]');
    await sleep(500);
    const rowText = () => page.eval(`[...document.querySelectorAll('.settings-list .set-row')].map((r) => r.textContent).find((x) => x.includes('Verbundene Netze')) || null`);
    if (api < 27) {
      check('Stufe 26: keine Zeile „Verbundene Netze“', !(await rowText()));
      return;
    }
    const row = await waitFor('Zeile „Verbundene Netze“', rowText, 8000);
    check('Zeile „Verbundene Netze“ mit verbundenem Konto', row.includes('LinkedIn'), row);
    await page.click(`([...document.querySelectorAll('.settings-list .set-row')].find((r) => r.textContent.includes('Verbundene Netze')))`);
    await waitFor('Seite', () => page.eval(`!!document.querySelector('.settings-list[data-page="networks"]')`));
    const rows = await page.eval(`[...document.querySelectorAll('.settings-list[data-page="networks"] .set-row')].map((r) => ({ text: r.textContent, disabled: !!r.disabled }))`);
    check('Netze und Wege', rows.some((r) => r.text.includes('Anmelden: QR-Code')) && rows.some((r) => r.text.includes('Anmelden: Telefonnummer')), rows.map((r) => r.text).join(' | '));
    const li = rows.find((r) => r.text.includes('Im Browser anmelden'));
    check('LinkedIn per Cookies nur am Handy (gesperrt)', li && li.disabled && li.text.includes('Nur in der MeshUp-App am Handy'), li?.text);
    check('Login mit Zustand', rows.some((r) => r.text.includes('Anna Berger') && r.text.includes('Verbunden')));

    // Signal: QR-Code
    await page.click(`([...document.querySelectorAll('.settings-list[data-page="networks"] .set-row')].find((r) => r.textContent.includes('Anmelden: QR-Code')))`);
    await waitFor('QR-Code im Dialog', () => page.eval(`!!document.querySelector('.dialog.netlogin .netlogin-qr img')`), 5000);
    const dlg = await page.eval(`document.querySelector('.dialog.netlogin').textContent`);
    check('Dialog mit Anleitung und Restzeit', dlg.includes('Bei Signal anmelden') && dlg.includes('Verknüpfte Geräte') && /Neuer Code in \d+ s/.test(dlg), dlg);
    const start = logins.asked.find((r) => r.t === 'netLoginStart');
    check('netLoginStart', start && start.network === 'signal' && start.flow === 'qr' && start.bridge === BRIDGE, JSON.stringify(start));
    logins.active = [{ ...logins.active[0], step: { type: 'complete', step: 'done', fields: [], phoneOnly: false } }];
    logins.emit();
    await waitFor('angemeldet', () => page.eval(`(document.querySelector('.dialog.netlogin')?.textContent || '').includes('Bei Signal angemeldet')`));
    await page.click(`([...document.querySelectorAll('.dialog.netlogin .buttons button')].find((b) => b.textContent === 'Schließen'))`);
    await waitFor('Dialog zu', () => page.eval(`!document.querySelector('.dialog.netlogin')`));
    check('Schließen → netLoginClose', logins.asked.some((r) => r.t === 'netLoginClose' && r.bridge === BRIDGE));

    // Telegram: Telefonnummer
    await page.click(`([...document.querySelectorAll('.settings-list[data-page="networks"] .set-row')].find((r) => r.textContent.includes('Anmelden: Telefonnummer')))`);
    await waitFor('Eingabefeld', () => page.eval(`!!document.querySelector('.dialog.netlogin input')`), 5000);
    const disabledBefore = await page.eval(`[...document.querySelectorAll('.dialog.netlogin .buttons button')].find((b) => b.textContent === 'Weiter').disabled`);
    check('„Weiter“ erst mit Eingabe', disabledBefore === true);
    await page.click('.dialog.netlogin input');
    await page.send('Input.insertText', { text: '+491701234567' });
    await sleep(100);
    const disabledAfter = await page.eval(`[...document.querySelectorAll('.dialog.netlogin .buttons button')].find((b) => b.textContent === 'Weiter').disabled`);
    check('„Weiter“ mit gültiger Nummer', disabledAfter === false);
    await page.click(`([...document.querySelectorAll('.dialog.netlogin .buttons button')].find((b) => b.textContent === 'Weiter'))`);
    await waitFor('angemeldet (Telegram)', () => page.eval(`(document.querySelector('.dialog.netlogin')?.textContent || '').includes('Bei Telegram angemeldet')`), 5000);
    const submit = logins.asked.find((r) => r.t === 'netLoginSubmit');
    check('netLoginSubmit mit der Nummer', submit && submit.input?.phone === '+491701234567' && submit.process === 'p1', JSON.stringify(submit));
    await page.key('Escape', 'Escape', 27);
    await waitFor('Esc schließt', () => page.eval(`!document.querySelector('.dialog.netlogin')`));

    // Discord: Auswahlfeld
    const next = `[...document.querySelectorAll('.dialog.netlogin .buttons button')].find((b) => b.textContent === 'Weiter')`;
    await page.click(`([...document.querySelectorAll('.settings-list[data-page="networks"] .set-row')].find((r) => r.textContent.includes('Anmelden: Zugangsdaten')))`);
    await waitFor('Auswahlfeld', () => page.eval(`document.querySelectorAll('.dialog.netlogin .netlogin-choice input[type="radio"]').length === 2`), 5000);
    check('Auswahl: nichts vorbelegt, „Weiter“ gesperrt', await page.eval(`!document.querySelector('.netlogin-choice input:checked') && ${next}.disabled`));
    await page.click(`([...document.querySelectorAll('.netlogin-choice')].find((l) => l.textContent.includes('Authenticator')))`);
    await sleep(100);
    check('Auswahl per Klick auf den Text', await page.eval(`document.querySelector('.netlogin-choice input:checked')?.value === 'Use my authenticator app' && !${next}.disabled`));
    if (arg('shots', null)) {
      const r = await page.send('Page.captureScreenshot', { format: 'png' });
      fs.writeFileSync(path.join(arg('shots', null), 'netlogin-auswahl.png'), Buffer.from(r.data, 'base64'));
    }
    await page.click(`(${next})`);
    await waitFor('angemeldet (Discord)', () => page.eval(`(document.querySelector('.dialog.netlogin')?.textContent || '').includes('Bei Discord angemeldet')`), 5000);
    const choice = logins.asked.filter((r) => r.t === 'netLoginSubmit').at(-1);
    check('netLoginSubmit mit dem Wert der Bridge', choice?.input?.mfa_method === 'Use my authenticator app', JSON.stringify(choice));
    await page.key('Escape', 'Escape', 27);
    await waitFor('Esc schließt (Discord)', () => page.eval(`!document.querySelector('.dialog.netlogin')`));
    check('keine Fehler in der Konsole', page.problems.length === 0, page.problems.join(' | '));
  } finally {
    page?.close();
    phone?.close();
    child.kill();
    await exited;
  }
}

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-netlogin-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47573));
  const debugPort = Number(arg('debug-port', 9573));
  await run(27, debugPort, port, dir);
  await run(26, debugPort + 1, port + 1, dir);
  const failed = results.filter((r) => !r.ok);
  console.log(failed.length ? `\n${failed.length} von ${results.length} Prüfungen gescheitert` : `\nAlle ${results.length} Prüfungen bestanden`);
  process.exit(failed.length ? 1 : 0);
}

main().catch((e) => {
  console.error(e);
  process.exit(1);
});
