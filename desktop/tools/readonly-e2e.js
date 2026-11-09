'use strict';

/**
 * Ende-zu-Ende-Test: Schreibrechte in Netz-Chats (Funktionsstufe 49, communities.js writeNotice; Bridge-Link 1.25 readonly.v1)
 * ohne echtes Handy. Startet MeshUp unsichtbar und koppelt ein simuliertes Handy (phone-sim.js, Stufe 49) mit Netz-Chats, wie
 * DesktopWriteAccess.kt sie liefert. Geprüft wird über das DevTools-Protokoll, dass statt der Eingabe der Hinweis steht – ohne
 * Eingabefeld, Anhängen, Aufnahme und Emoji – und mit welchem Text:
 *
 *  - WhatsApp-Gruppe mit „nur Admins senden“ (writeNotice admins, announce): „Nur Admins können Nachrichten senden“,
 *  - Matrix-Raum mit Schreibstufe 50 (moderators): „Nur Admins und Moderatoren können Nachrichten senden“,
 *  - Matrix-Raum mit Schreibstufe 75 (level): „Schreiben erst ab Stufe 75 – du hast 25“,
 *  - Telegram-Kanal (denied): „Du darfst in diesem Chat nicht schreiben“,
 *  - readOnly false trotz announce: die Eingabe; ein neuer Stand vom Handy schaltet live um (Hinweis ↔ Eingabe),
 *  - ältere Handy-App (Stufe 48, ohne readOnly): wie bisher „Nur Admins …“ bei announce ohne selfAdmin.
 *
 *   node tools/readonly-e2e.js [--dir <absoluter Datenordner>] [--port 47559] [--debug-port 9559] [--shots <Ordner>]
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

/** Netz-Gruppen, wie DesktopApi sie ab Stufe 49 liefert (readOnly, writeNotice, sendLevel, ownLevel; announce seit 46). */
function netChats(now, writable = true) {
  const base = (id, title, network, netLabel, extra) => ({
    id,
    title,
    group: true,
    network,
    netLabel,
    netKind: 'group',
    peerKey: null,
    avatarId: null,
    lastText: 'Hallo',
    lastKind: 0,
    lastOutgoing: false,
    lastStatus: 3,
    lastTime: now - 60000,
    unread: 0,
    muted: false,
    pinned: true,
    favorite: false,
    online: false,
    status: null,
    typing: false,
    active: true,
    netCaps: { reply: true, react: true, edit: true, delete: true, images: true, videos: true, audio: true, voice: true, files: true, typing: true },
    ...extra,
  });
  return [
    base('x:ac8bed5d:wa-ansage', 'Familie (nur Admins)', 'whatsapp', 'WhatsApp', { announce: true, selfAdmin: false, readOnly: true, writeNotice: 'admins' }),
    base('x:ac8bed5d:mx-mod', 'Ankündigungen', 'matrix', 'Matrix', { announce: true, readOnly: true, writeNotice: 'moderators' }),
    base('x:ac8bed5d:mx-75', 'Redaktion', 'matrix', 'Matrix', { readOnly: true, writeNotice: 'level', sendLevel: 75, ownLevel: 25 }),
    base('x:ac8bed5d:tg-kanal', 'Nachrichten', 'telegram', 'Telegram', { readOnly: true, writeNotice: 'denied' }),
    // Moderator mit Schreibrecht: announce (Stufe über users_default), aber readOnly false – die Eingabe.
    base('x:ac8bed5d:mx-frei', 'Team', 'matrix', 'Matrix', writable ? { announce: true, readOnly: false } : { announce: true, readOnly: true, writeNotice: 'admins' }),
  ];
}

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-readonly-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47559));
  const debugPort = Number(arg('debug-port', 9559));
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
    let nets = netChats(Date.now());
    const handler = async (req) => {
      if ((req.t === 'open' || req.t === 'more') && nets.some((c) => c.id === req.chat)) return { chat: req.chat, messages: [] };
      const r = await demo(req);
      if (req.t === 'chats') return { chats: [...nets, ...r.chats] };
      return r;
    };
    phone = await connectPhone({
      address: `127.0.0.1:${port}`,
      desktopKey: link.key,
      identity: KeyPair.generate(),
      secret: link.secret,
      name: 'Simuliertes Handy',
      handler,
      features: { calls: 1, api: 49, appVersion: '0.1.sim49' },
    });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1200, height: 860, deviceScaleFactor: 1, mobile: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true && S.app?.phoneApi === 49'), 15000);
    await waitFor('Ladebildschirm weg', () => page.eval("!document.getElementById('boot') && S.chats.length > 0"), 15000);
    await page.eval('MeshMotion.setEnabled(false)');

    /** Stand der Eingabe im offenen Chat: Hinweis (Text, Art) bzw. Eingabefeld und Knöpfe. */
    const composer = () =>
      page.eval(`(() => {
        const box = document.getElementById('composer');
        const bar = box?.querySelector('.community-locked-bar');
        return {
          notice: bar ? bar.textContent : null,
          kind: bar?.getAttribute('data-notice') ?? null,
          role: bar?.getAttribute('role') ?? null,
          input: !!box?.querySelector('#input'),
          buttons: box ? box.querySelectorAll('button').length : -1,
        };
      })()`);
    const open = async (chat) => {
      await page.eval(`openChat(${JSON.stringify(chat)})`);
      await waitFor(`Chat ${chat} offen`, () => page.eval(`S.open === ${JSON.stringify(chat)} && !!document.getElementById('composer')?.firstChild`));
      return composer();
    };
    const noticeOnly = (c, text, kind) => c.notice === text && c.kind === kind && c.role === 'note' && !c.input && c.buttons === 0;

    let c = await open('x:ac8bed5d:wa-ansage');
    check('WhatsApp „nur Admins senden“: Hinweis statt Eingabe', noticeOnly(c, 'Nur Admins können Nachrichten senden', 'admins'), JSON.stringify(c));
    await page.shot(shots, 'readonly-desktop-01-admins');
    await page.shot(shots, 'readonly-desktop-01-admins', true);
    c = await open('x:ac8bed5d:mx-mod');
    check('Matrix Stufe 50: Admins und Moderatoren', noticeOnly(c, 'Nur Admins und Moderatoren können Nachrichten senden', 'moderators'), JSON.stringify(c));
    c = await open('x:ac8bed5d:mx-75');
    check('Matrix Stufe 75: mit den Zahlen', noticeOnly(c, 'Schreiben erst ab Stufe 75 – du hast 25', 'level'), JSON.stringify(c));
    await page.shot(shots, 'readonly-desktop-02-stufe');
    c = await open('x:ac8bed5d:tg-kanal');
    check('Telegram-Kanal: allgemein', noticeOnly(c, 'Du darfst in diesem Chat nicht schreiben', 'denied'), JSON.stringify(c));
    c = await open('x:ac8bed5d:mx-frei');
    check('readOnly false trotz announce: die Eingabe', c.notice === null && c.input, JSON.stringify(c));

    // Neuer Stand vom Handy (Rechte im Netz geändert): live Hinweis statt Eingabe – und zurück.
    nets = netChats(Date.now(), false);
    phone.send({ t: 'event', e: 'chats', chats: [...nets, ...(await demo({ t: 'chats' })).chats] });
    c = await waitFor('Hinweis nach neuem Stand', async () => {
      const s = await composer();
      return s.notice ? s : null;
    });
    check('Rechte entzogen: Hinweis erscheint im offenen Chat', noticeOnly(c, 'Nur Admins können Nachrichten senden', 'admins'), JSON.stringify(c));
    nets = netChats(Date.now(), true);
    phone.send({ t: 'event', e: 'chats', chats: [...nets, ...(await demo({ t: 'chats' })).chats] });
    c = await waitFor('Eingabe nach neuem Stand', async () => {
      const s = await composer();
      return s.input ? s : null;
    });
    check('Rechte zurück: Eingabe wieder da', c.notice === null && c.input, JSON.stringify(c));

    // Ältere Handy-App (Stufe 48): kein readOnly – wie bisher announce ohne selfAdmin.
    const old = nets.map(({ readOnly, writeNotice, sendLevel, ownLevel, ...rest }) => rest);
    phone.send({ t: 'event', e: 'chats', chats: [...old, ...(await demo({ t: 'chats' })).chats] });
    c = await waitFor('Hinweis wie Stufe 46', async () => {
      const s = await composer();
      return s.notice ? s : null;
    });
    check('Ohne readOnly (älteres Handy): „Nur Admins …“ bei announce', noticeOnly(c, 'Nur Admins können Nachrichten senden', 'admins'), JSON.stringify(c));
    c = await open('x:ac8bed5d:mx-75');
    check('Ohne readOnly und ohne announce: die Eingabe', c.notice === null && c.input, JSON.stringify(c));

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
