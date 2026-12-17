'use strict';

/**
 * Ende-zu-Ende-Test: Selbstheilung des offenen Verlaufs (renderer/timelinesync.js) ohne echtes Handy. Startet MeshUp unsichtbar
 * und koppelt ein simuliertes Handy (phone-sim.js), das – wie am 2026-12-16 beobachtet – den offenen Chat nicht mehr beobachtet:
 * Neue Nachrichten kommen nur noch mit der Chatliste („chats“), nie mit „messages“. Geprüft über das DevTools-Protokoll:
 *
 *  - Normalfall (Chatliste und „messages“ kommen beide): kein zusätzliches „open“,
 *  - nur die Chatliste kennt die neue Nachricht: nach einigen Sekunden öffnet der Computer den Chat am Handy neu, die Nachricht
 *    steht im Verlauf,
 *  - am Computer geschrieben: Die wartende Blase (Uhr) wird zur echten Nachricht, auch ohne „messages“,
 *  - nennt die Chatliste eine Nachricht, die das Handy im Verlauf nie liefert: genau ein Neuöffnen, keine Schleife,
 *  - ältere Handys ohne lastId: nie.
 *
 *   node tools/timelinesync-e2e.js [--dir <absoluter Datenordner>] [--port 47561] [--debug-port 9561]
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

/** Seite der Oberfläche über das DevTools-Protokoll (wie in readonly-e2e.js). */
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

  close() {
    this.ws.close();
  }
}

const CHAT = 'x:ac8bed5d:sabine';

const message = (id, time, o = {}) => ({
  id,
  outgoing: false,
  sender: 'Sabine',
  senderKey: '',
  kind: 0,
  text: id,
  time,
  status: 2,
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
  ...o,
});

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-timelinesync-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47561));
  const debugPort = Number(arg('debug-port', 9561));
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
    const t0 = Date.now() - 10 * 60000;
    // Verlauf am Handy; „ghost“ nennt nur die Chatliste (etwa eine Nachricht, die der Verlauf nicht zeigt).
    const history = [message('m1', t0), message('m2', t0 + 1000)];
    let withLastId = true;
    let lastOverride = null;
    const opens = [];
    const sabine = () => {
      const last = lastOverride || history[history.length - 1];
      return {
        id: CHAT,
        title: 'Sabine',
        group: false,
        network: 'whatsapp',
        netLabel: 'WhatsApp',
        netKind: 'direct',
        peerKey: null,
        avatarId: null,
        lastText: last.text,
        lastKind: 0,
        lastOutgoing: !!last.outgoing,
        lastStatus: last.status,
        lastTime: last.time,
        ...(withLastId ? { lastId: last.id } : {}),
        unread: 0,
        muted: false,
        pinned: true,
        favorite: false,
        online: false,
        status: null,
        typing: false,
        active: true,
        netCaps: { reply: true, react: true, edit: true, delete: true, images: true, videos: true, audio: true, voice: true, files: true, typing: true },
      };
    };
    const allChats = async () => [sabine(), ...(await demo({ t: 'chats' })).chats];
    const handler = async (req) => {
      if (req.chat === CHAT) {
        if (req.t === 'open') {
          opens.push(Date.now());
          return { chat: CHAT, messages: history.slice() };
        }
        if (req.t === 'more') return { chat: CHAT, messages: [] };
        if (req.t === 'send') {
          // Wie das Handy: gespeichert und gesendet – der Verlauf am Computer erfährt es (hier) nie per „messages“.
          history.push(message(`x${Date.now()}`, Date.now(), { outgoing: true, sender: 'Du', text: req.text, status: 3 }));
          return { messageId: history[history.length - 1].id };
        }
        if (req.t === 'read' || req.t === 'typing' || req.t === 'netWatch') return {};
      }
      const r = await demo(req);
      if (req.t === 'chats') return { chats: await allChats() };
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
    const pushChats = async () => phone.send({ t: 'event', e: 'chats', chats: await allChats() });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await waitFor('verbunden', () => page.eval('S.app?.connected === true'), 15000);
    await waitFor('Ladebildschirm weg', () => page.eval("!document.getElementById('boot') && S.chats.length > 0"), 15000);
    await page.eval('MeshMotion.setEnabled(false)');
    const ids = () => page.eval('S.msgs.map((m) => m.id)');
    const rowKeys = () => page.eval("[...document.querySelectorAll('#messages > .msg')].map((e) => e._key)");

    await page.eval(`openChat(${JSON.stringify(CHAT)})`);
    await waitFor('Chat offen', async () => (await ids()).includes('m2'));
    const sichtbar = await page.eval('document.visibilityState');
    check('Fenster gilt als sichtbar (sonst zeichnet der Verlauf erst später)', sichtbar === 'visible', sichtbar);
    // Nach dem Öffnen erst die Schonfrist verstreichen lassen (TS.openAt).
    await sleep(4500);
    const opensStart = opens.length;

    // 1) Normalfall: neue Nachricht mit „messages“ und Chatliste – kein zusätzliches „open“.
    history.push(message('m3', Date.now()));
    phone.send({ t: 'event', e: 'messages', chat: CHAT, messages: history.slice() });
    await pushChats();
    await waitFor('m3 im Verlauf', async () => (await ids()).includes('m3'));
    await sleep(5500);
    check('Normalfall: kein zusätzliches „open“', opens.length === opensStart, `open: ${opens.length - opensStart}`);

    // 2) Das Handy beobachtet den Chat nicht mehr: nur die Chatliste kennt m4.
    history.push(message('m4', Date.now(), { text: '🤣' }));
    await pushChats();
    await sleep(1500);
    check('Kurz danach noch kein Neuöffnen (ein „messages“ hat Zeit)', opens.length === opensStart && !(await ids()).includes('m4'));
    const healed = await waitFor('m4 nach dem Neuöffnen im Verlauf', async () => (await ids()).includes('m4'), 8000).catch(() => false);
    check('Nur in der Chatliste: Chat am Handy neu geöffnet, Nachricht im Verlauf', healed && opens.length === opensStart + 1, `open: ${opens.length - opensStart}`);
    check('… und gezeichnet', (await rowKeys()).includes('m4'));

    // 3) Am Computer geschrieben: Die Uhr verschwindet, auch wenn „messages“ ausbleibt.
    const opensBeforeSend = opens.length;
    await page.eval(`(() => { const i = document.getElementById('input'); i.value = 'mega 😆'; i.dispatchEvent(new Event('input', { bubbles: true })); return true; })()`);
    await page.eval('send()');
    await waitFor('wartende Blase', async () => (await ids()).some((id) => id.startsWith('pending-')), 3000);
    await pushChats();
    const sent = await waitFor(
      'eigene Nachricht übernommen',
      async () => {
        const list = await ids();
        return !list.some((id) => id.startsWith('pending-')) && list.includes(history[history.length - 1].id);
      },
      9000,
    ).catch(() => false);
    check('Am Computer geschrieben: wartende Blase wird zur gesendeten Nachricht', sent, `open: ${opens.length - opensBeforeSend}`);
    const clock = await page.eval("[...document.querySelectorAll('#messages > .msg')].filter((e) => String(e._key).startsWith('pending-')).length");
    check('… keine Zeile mehr mit Uhr', clock === 0, `pending-Zeilen: ${clock}`);

    // 4) Chatliste nennt eine Nachricht, die der Verlauf nie bringt: genau einmal neu öffnen, dann Ruhe.
    const opensBeforeGhost = opens.length;
    lastOverride = message('ghost', Date.now() + 1000);
    await pushChats();
    await sleep(6000);
    await pushChats();
    await sleep(6000);
    check('Unerreichbare letzte Nachricht: genau ein Neuöffnen, keine Schleife', opens.length === opensBeforeGhost + 1, `open: ${opens.length - opensBeforeGhost}`);

    // 5) Älteres Handy ohne lastId: nie.
    lastOverride = null;
    withLastId = false;
    const opensBeforeOld = opens.length;
    history.push(message('m5', Date.now() + 2000));
    await pushChats();
    await sleep(6000);
    check('Ohne lastId (älteres Handy): kein Neuöffnen', opens.length === opensBeforeOld, `open: ${opens.length - opensBeforeOld}`);

    const problems = page.problems.filter((p) => !/Electron Security Warning|Verlauf hinkt der Chatliste hinterher/.test(p));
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
