'use strict';

/**
 * Ende-zu-Ende-Test: WhatsApp-Anrufe am Computer (Funktionsstufe 25), ohne echtes Handy. Startet MeshUp unsichtbar und koppelt
 * ein simuliertes Handy (phone-sim.js) mit einem WhatsApp-Einzelchat („Oma Gerda“, canCall) und einem ohne Anrufe („Jens“).
 * Geprüft wird über das DevTools-Protokoll:
 *
 *  - Chatkopf: nur ein Knopf „Über WhatsApp anrufen“ (kein Video) – im Chat ohne canCall keiner,
 *  - Anruf: „callStart“ mit dem Netz-Chat und video: false kommt beim Handy an; die Ansicht zeigt „Ton über deine Bridge“
 *    statt „Ende-zu-Ende-verschlüsselt“ und „über WhatsApp“ statt des Wegs zur Bridge – schon vor der ersten Antwort,
 *  - eingehend: „WhatsApp-Anruf“ statt „Eingehender Sprachanruf“,
 *  - Anruf-Eintrag im Chat ruft zurück, die Anrufliste zeigt am Netz-Eintrag mit canCall den Knopf,
 *  - ältere Handy-App (Stufe 24): keine Knöpfe.
 *
 *   node tools/netcall-e2e.js [--dir <absoluter Datenordner>] [--port 47553] [--debug-port 9553] [--shots <Ordner>]
 */
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawn } = require('node:child_process');
const { KeyPair } = require('../src/main/noise');
const { connectPhone, parsePairing, demoHandler, DemoCalls } = require('./phone-sim');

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

/** Seite der Oberfläche über das DevTools-Protokoll (wie in netmember-e2e.js). */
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

  async shot(dir, name) {
    if (!dir) return;
    await sleep(250);
    const r = await this.send('Page.captureScreenshot', { format: 'png' });
    fs.writeFileSync(path.join(dir, `${name}.png`), Buffer.from(r.data, 'base64'));
  }

  close() {
    this.ws.close();
  }
}

const GERDA = 'x:0a1b2c3d:wa-gerda';
const JENS = 'x:0a1b2c3d:wa-jens';

/** Netz-Einzelchat, wie DesktopApi ihn liefert (Stufe 25: canCall). */
function netChat(id, title, canCall, now) {
  return {
    id,
    title,
    group: false,
    peerKey: null,
    network: 'whatsapp',
    netLabel: 'WhatsApp',
    netKind: 'dm',
    canCall,
    canVideo: canCall,
    avatarId: null,
    lastText: 'Verpasster Sprachanruf',
    lastKind: 4,
    lastOutgoing: false,
    lastStatus: 3,
    lastTime: now - 5 * 60000,
    unread: 0,
    muted: false,
    pinned: false,
    favorite: false,
    online: false,
    status: null,
    typing: false,
  };
}

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-netcall-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47553));
  const debugPort = Number(arg('debug-port', 9553));
  const shots = arg('shots', null);
  if (shots) fs.mkdirSync(shots, { recursive: true });
  const log = fs.createWriteStream(path.join(dir, 'electron.log'));
  const env = { ...process.env, MESHUP_HIDDEN: '1', MESHUP_NO_TRAY: '1', MESHUP_NO_UPDATE: '1', MESHUP_PRINT_PAIRING: '1', MESHUP_DATA_DIR: path.join(dir, 'data'), MESHUP_PORT: String(port) };
  delete env.ELECTRON_RUN_AS_NODE;
  // Kamera- und Mikrofon-Attrappe (wie call-e2e.js): nie die echten Geräte des Rechners.
  const child = spawn(require('electron'), [ROOT, `--remote-debugging-port=${debugPort}`, '--use-fake-device-for-media-stream', '--lang=de'], {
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
    const now = Date.now();
    const gerda = netChat(GERDA, 'Oma Gerda', true, now);
    const jens = netChat(JENS, 'Jens', false, now);
    const { chats } = await demoHandler()({ t: 'chats' });
    const calls = new DemoCalls([gerda, jens, ...chats]);
    const demo = demoHandler(calls, null, null, (m) => phone?.send(m));
    const started = [];
    let api = 25;
    // Wie DesktopApi: ältere Handys (Stufe 24) schicken canCall nicht.
    const strip = (c) => (api >= 25 ? c : { ...c, canCall: undefined });
    const callMsg = { id: 'wa-call-1', outgoing: false, sender: '', senderKey: '', kind: 4, text: 'Verpasster Sprachanruf', time: now - 5 * 60000, status: 3, deleted: false, forwarded: false, system: false, image: null, voice: null, file: null, link: null, location: null, reply: null, reactions: [], call: { missed: true, sec: 0 } };
    const handler = async (req) => {
      if ((req.t === 'open' || req.t === 'more') && (req.chat === GERDA || req.chat === JENS)) return { chat: req.chat, messages: req.t === 'open' ? [{ ...callMsg, id: `${callMsg.id}-${req.chat}` }] : [] };
      if (req.t === 'callStart') started.push({ chat: req.chat, video: req.video });
      const r = await demo(req);
      if (req.t === 'chats') return { chats: [strip(gerda), strip(jens), ...r.chats] };
      if (req.t === 'calls') {
        const entry = { id: 'cl-wa', chat: GERDA, peerKey: null, title: 'Oma Gerda', avatarId: null, group: false, network: 'whatsapp', netLabel: 'WhatsApp', canCall: true, outgoing: false, status: 'missed', missed: true, video: false, time: now - 5 * 60000, sec: 0 };
        return { ...r, calls: [strip(entry), ...(r.calls || [])] };
      }
      return r;
    };
    phone = await connectPhone({
      address: `127.0.0.1:${port}`,
      desktopKey: link.key,
      identity: KeyPair.generate(),
      secret: link.secret,
      name: 'Simuliertes Handy',
      handler,
      features: { calls: 1, api: 25, appVersion: '0.1.sim' },
    });
    calls.attach(phone);
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 900, deviceScaleFactor: 1, mobile: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true'), 15000);
    check('Handy meldet Stufe 25', (await page.eval('S.app?.phoneApi')) === 25, String(await page.eval('S.app?.phoneApi')));
    await waitFor('Chatliste mit Oma Gerda', () => page.eval(`S.chats.some((c) => c.id === '${GERDA}')`), 8000);

    const headButtons = () => page.eval("[...document.querySelectorAll('#call-btns button')].map((b) => ({ title: b.title, disabled: b.disabled }))");
    await page.eval(`openChat('${GERDA}')`);
    const btns = await waitFor('Anrufknopf im Chatkopf', async () => {
      const b = await headButtons();
      return b.length ? b : null;
    });
    check(
      'Chatkopf: „Videoanruf über WhatsApp“ und „Über WhatsApp anrufen“ (canVideo)',
      btns.length === 2 && btns[0].title === 'Videoanruf über WhatsApp' && btns[1].title === 'Über WhatsApp anrufen' && !btns[1].disabled,
      JSON.stringify(btns),
    );
    check('Anruf-Eintrag im Chat ist ein Rückruf', await waitFor('Anruf-Eintrag', () => page.eval("document.querySelector('#messages .call.call-back')?.title === 'Über WhatsApp anrufen'")));
    await page.shot(shots, 'netcall-01-chat');

    await page.eval(`openChat('${JENS}')`);
    await sleep(400);
    check('Netz-Chat ohne canCall: keine Anrufknöpfe', (await headButtons()).length === 0, JSON.stringify(await headButtons()));
    check('… und kein Rückruf am Anruf-Eintrag', await waitFor('Anruf-Eintrag (Jens)', () => page.eval("!!document.querySelector('#messages .call') && !document.querySelector('#messages .call.call-back')")));

    // Anrufen: Die Ansicht zeigt gleich „Ton über deine Bridge“ und „über WhatsApp“.
    await page.eval(`openChat('${GERDA}')`);
    await waitFor('Knöpfe', async () => (await headButtons()).length === 2);
    await page.eval("document.querySelector('#call-btns button[title=\"Über WhatsApp anrufen\"]').click()");
    const head = () => page.eval("document.querySelector('#call-layer .call-head')?.textContent || ''");
    const layerText = () => page.eval("document.getElementById('call-layer')?.textContent || ''");
    await waitFor('Anrufansicht', async () => (await head()).length > 0, 5000);
    const firstHead = await head();
    check('Sofort „Ton über deine Bridge“ statt „Ende-zu-Ende-verschlüsselt“', /Ton über deine Bridge/.test(firstHead) && !/Ende-zu-Ende/.test(firstHead), firstHead);
    await waitFor('callStart beim Handy', () => started.length > 0, 5000);
    check('„callStart“ mit dem Netz-Chat und ohne Video', started[0]?.chat === GERDA && started[0]?.video === false, JSON.stringify(started[0]));
    await waitFor('verbunden', () => page.eval("CALL.call?.phase === 'connected'"), 8000);
    const connected = await layerText();
    check('Im Gespräch „über WhatsApp“, nicht der Weg zur Bridge', /über WhatsApp/.test(connected) && !/über Relay/.test(connected), connected.slice(0, 160));
    check('Im Gespräch weiter „Ton über deine Bridge“', /Ton über deine Bridge/.test(await head()) && !/Ende-zu-Ende/.test(connected));
    check('Keine Kamera und kein Bildschirm im Sprachanruf', !(await page.eval("!!document.querySelector('#call-layer .call-ctl.camera, #call-layer .call-ctl.screen')")));
    await page.shot(shots, 'netcall-02-connected');
    await page.eval("document.querySelector('#call-layer .call-ctl.end button').click()");
    await waitFor('aufgelegt', () => page.eval('!CALL.call || CALL.call.phase === "ended"'), 5000);
    await waitFor('Anruf weg', () => page.eval('!CALL.call'), 5000);

    // Videoanruf über WhatsApp (canVideo): callStart mit video, Kamera-Knopf im Anruf.
    await page.eval("document.querySelector('#call-btns button[title=\"Videoanruf über WhatsApp\"]').click()");
    await waitFor('callStart (Video) beim Handy', () => started.length > 1, 5000);
    check('„callStart“ mit video: true über den Video-Knopf', started[1]?.chat === GERDA && started[1]?.video === true, JSON.stringify(started[1]));
    await waitFor('Videoanruf verbunden', () => page.eval("CALL.call?.phase === 'connected' && CALL.call.video === true"), 8000);
    check('Im Videoanruf: Kamera-Knopf, „Ton über deine Bridge“', (await page.eval("!!document.querySelector('#call-layer .call-ctl.camera')")) && /Ton über deine Bridge/.test(await head()));
    await page.shot(shots, 'netcall-02b-video');
    await page.eval("document.querySelector('#call-layer .call-ctl.end button').click()");
    await waitFor('Video aufgelegt', () => page.eval('!CALL.call'), 6000);

    // Eingehend: „WhatsApp-Anruf“.
    calls.ring(GERDA, false);
    await waitFor('eingehender Anruf', () => page.eval("CALL.call?.phase === 'incoming'"), 5000);
    const incoming = await page.eval("document.getElementById('call-layer')?.textContent || document.getElementById('call-bar')?.textContent || ''");
    check('Eingehend „WhatsApp-Anruf“ und „Ton über deine Bridge“', /WhatsApp-Anruf/.test(incoming) && !/Eingehender Sprachanruf/.test(incoming), incoming.slice(0, 160));
    await page.shot(shots, 'netcall-03-incoming');
    await page.eval('declineCall()');
    await waitFor('abgelehnt', () => page.eval('!CALL.call'), 5000);

    // Eingehender Videoanruf aus WhatsApp (canVideo): „WhatsApp-Videoanruf“.
    calls.ring(GERDA, true);
    await waitFor('eingehender Videoanruf', () => page.eval("CALL.call?.phase === 'incoming' && CALL.call.video === true"), 5000);
    const incomingVideo = await page.eval("document.getElementById('call-layer')?.textContent || document.getElementById('call-bar')?.textContent || ''");
    check('Eingehend „WhatsApp-Videoanruf“', /WhatsApp-Videoanruf/.test(incomingVideo), incomingVideo.slice(0, 160));
    await page.shot(shots, 'netcall-03b-incoming-video');
    await page.eval('declineCall()');
    await waitFor('abgelehnt (Video)', () => page.eval('!CALL.call'), 5000);

    // Anrufliste: Rückruf am Netz-Eintrag mit canCall.
    await page.eval("S.sideMode = 'calls'; renderSidebar()");
    const again = await waitFor('Anrufliste', () => page.eval("[...document.querySelectorAll('#call-list .call-row')].find((r) => /Oma Gerda/.test(r.textContent))?.querySelector('.call-again')?.title || null"), 8000);
    check('Anrufliste: Rückruf „Über WhatsApp anrufen“', again === 'Über WhatsApp anrufen', again);
    await page.shot(shots, 'netcall-04-calllog');

    // Ältere Handy-App (Stufe 24): keine Knöpfe.
    api = 24;
    await page.eval('S.app.phoneApi = 24');
    await page.eval("S.sideMode = 'chats'; renderSidebar()");
    // Wie nach dem Neuverbinden: Chatliste ohne canCall, Chat neu geöffnet.
    await page.eval(`openChat('aa11')`);
    await page.eval(`S.chats = S.chats.map((c) => ({ ...c, canCall: undefined })); openChat('${GERDA}')`);
    await sleep(400);
    check('Ältere Handy-App: keine Anrufknöpfe in Netz-Chats', (await headButtons()).length === 0, JSON.stringify(await headButtons()));
    check('Ältere Handy-App: kein Rückruf am Anruf-Eintrag', !(await page.eval("!!document.querySelector('#messages .call.call-back')")));

    const problems = page.problems.filter((p) => !/Electron Security Warning/.test(p));
    check('Keine Fehler oder Warnungen in der Oberfläche', problems.length === 0, problems.slice(0, 5).join(' | '));
  } catch (e) {
    if (page?.problems.length) console.error(page.problems.slice(0, 5).join('\n'));
    throw e;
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
