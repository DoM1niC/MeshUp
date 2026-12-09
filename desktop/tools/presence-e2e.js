'use strict';

/**
 * Ende-zu-Ende-Test für den Online-Status in Netz-Chats und große Profilbilder am Computer (Stufe 13) ohne echtes Handy.
 * Startet MeshUp unsichtbar und koppelt ein simuliertes Handy (phone-sim.js) mit einem WhatsApp-Einzelchat
 * „Anna Beispiel“. Geprüft wird über das DevTools-Protokoll:
 *
 *  - Kopf: „online“ bzw. „zuletzt online …“ aus `status`, „schreibt …“ geht vor, ohne Status „über WhatsApp“,
 *  - „netWatch“: an, sobald das Fenster vorn, der Netz-Chat offen ist und man im Fenster etwas tut (alle 30 s wiederholt),
 *    aus nach 30 s ohne Eingabe, beim Verlassen des Chats bzw. wenn das Fenster nach hinten geht; mit älterer App
 *    (Stufe 12) gar nicht,
 *  - Netz-Info mit dem Online-Status; ein Klick aufs Profilbild öffnet es groß (auch in der Kontaktinfo eines
 *    MeshUp-Kontakts), Escape schließt; die offene Info folgt dem Online-Status samt Info-Text (bei Steam das Spiel).
 *
 * Farben im hellen Schema (Emulation), unabhängig vom System.
 *
 *   node tools/presence-e2e.js --dir <absoluter Datenordner> [--port 47746] [--debug-port 9746] [--shots <Ordner>]
 */
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawn } = require('node:child_process');
const { KeyPair } = require('../src/main/noise');
const { connectPhone, parsePairing, demoHandler } = require('./phone-sim');
const { waitFor, sleep, png } = require('./web-harness');

const ROOT = path.join(__dirname, '..');
const arg = (name, fallback) => {
  const i = process.argv.indexOf(`--${name}`);
  return i >= 0 ? process.argv[i + 1] : fallback;
};

const results = [];
function check(name, ok, detail = '') {
  results.push({ name, ok: !!ok, detail });
  console.log(`${ok ? '✔' : '✘'} ${name}${detail ? ` – ${detail}` : ''}`);
  return !!ok;
}

/** Seite der Oberfläche über das DevTools-Protokoll (wie in netrich-e2e.js). */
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

/** Profilbild 640 × 640 wie aus WhatsApp: Kreis auf Blau. */
const AVATAR = png(640, 640, (x, y) => ((x - 320) ** 2 + (y - 300) ** 2 < 200 ** 2 ? [250, 200, 80] : [30, 120, 200]));

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-presence-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47746));
  const debugPort = Number(arg('debug-port', 9746));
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
    const now = Date.now();
    const net = {
      id: 'x:ac8bed5d:anna',
      title: 'Anna Beispiel',
      group: false,
      network: 'whatsapp',
      netLabel: 'WhatsApp',
      netKind: 'dm',
      peerKey: null,
      avatarId: 'av-anna',
      lastText: 'Bist du gerade da?',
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
    };
    const messages = [{ id: 'n1', outgoing: false, sender: 'Anna Beispiel', senderKey: 'x:ac8bed5d:whatsapp:anna', kind: 0, text: 'Bist du gerade da?', time: now - 60000, status: 3, deleted: false, forwarded: false, system: false, image: null, voice: null, file: null, link: null, location: null, reply: null, reactions: [] }];
    const watches = [];
    let current = { ...net };
    const handler = async (req) => {
      if (req.t === 'netWatch') {
        watches.push({ at: Date.now(), chat: req.chat, watching: req.watching });
        return {};
      }
      if (req.t === 'avatar' && (req.avatarId === 'av-anna' || req.avatarId === 'av-lucas')) return { data: AVATAR.toString('base64'), mime: 'image/png' };
      if (req.t === 'chatInfo' && req.chat === 'aa11') {
        return { key: 'a1'.repeat(32), name: 'Lucas Brandt', alias: null, avatarId: 'av-lucas', shortId: 'a1a1a1a1a1a1a1a1', verified: false, saved: true, blocked: false, about: 'Unterwegs', disappearing: 0, groups: [] };
      }
      if (req.t === 'open' && req.chat === net.id) return { chat: req.chat, messages };
      if (req.t === 'more' && req.chat === net.id) return { chat: req.chat, messages: [] };
      if (req.t === 'chatInfo' && req.chat === net.id) {
        // Wie das Handy bei Steam (NetPresenceRules.about): der Info-Text nur, solange online.
        const about = current.status === 'online' ? 'Im Hauptmenü' : null;
        return { group: false, network: 'whatsapp', netLabel: 'WhatsApp', netKind: 'dm', title: 'Anna Beispiel', avatarId: 'av-anna', status: current.status, lastSeen: 0, about, phones: ['+49 170 1111111'], identifiers: ['+491701111111'], security: 'Verschlüsselt bis zu deiner Bridge.', members: [] };
      }
      const r = await demo(req);
      if (req.t === 'chats') return { chats: [current, ...r.chats] };
      return r;
    };
    phone = await connectPhone({ address: `127.0.0.1:${port}`, desktopKey: link.key, identity: KeyPair.generate(), secret: link.secret, name: 'Simuliertes Handy', handler, features: { calls: 1, api: 13, appVersion: '0.1.sim' } });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1100, height: 760, deviceScaleFactor: 1, mobile: false });
    // Helles Schema, auch wenn das System dunkel ist (abends beim Nutzer).
    await page.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: 'light' }] });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true && S.app?.phoneApi === 13'), 15000);
    // Neue Chatliste vom Handy: wie ein Ereignis „chats“.
    const push = async (patch) => {
      current = { ...current, ...patch };
      await page.eval(`onChats(${JSON.stringify([current])}.concat(S.chats.filter((c) => c.id !== '${net.id}')))`);
    };
    const subtitle = () => page.eval("document.querySelector('.conv-head .who .status')?.textContent || ''");

    // 1) Fenster vorn, Netz-Chat offen: netWatch erst, wenn man im Fenster etwas tut (Klick); nach NW_IDLE_MS ohne Eingabe aus.
    await page.eval('S.focused = true; NW.input = 0');
    await page.eval(`openChat('${net.id}')`);
    await waitFor('Netz-Chat offen', () => page.eval("!!document.querySelector('.msg[data-id=\"n1\"]')"));
    check('Ohne Online-Status: „über WhatsApp“ im Kopf', (await subtitle()) === 'über WhatsApp', await subtitle());
    await sleep(400);
    check('Fenster vorn, aber unbenutzt: kein netWatch', watches.length === 0, JSON.stringify(watches));
    await page.eval("document.dispatchEvent(new PointerEvent('pointerdown', { bubbles: true }))");
    const first = await waitFor('netWatch an', () => watches.find((w) => w.watching && w.chat === net.id));
    check('Klick ins Fenster mit offenem Netz-Chat: netWatch an', !!first);
    let n = watches.length;
    // Leerlauf, der in 300 ms abläuft: Der Zeitgeber meldet von selbst ab.
    await page.eval('NW.input = Date.now() - NW_IDLE_MS + 300; clearTimeout(NW.idle); NW.idle = null; armNetIdle()');
    const idle = await waitFor('netWatch aus nach Leerlauf', () => watches.slice(n).find((w) => !w.watching));
    check('30 s ohne Eingabe: netWatch aus', idle.chat === net.id, JSON.stringify(idle));
    n = watches.length;
    await page.eval("document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Shift', bubbles: true }))");
    check('Taste gedrückt: netWatch wieder an', !!(await waitFor('netWatch nach Taste', () => watches.slice(n).find((w) => w.watching))));

    // 2) Kopf: online, schreibt … geht vor, zuletzt online.
    await push({ status: 'online' });
    check('Kopf: „online“', (await subtitle()) === 'online', await subtitle());
    await page.shot(shots, 'computer-01-kopf-online');
    await push({ typing: true });
    check('„schreibt …“ geht vor', (await subtitle()) === 'schreibt …', await subtitle());
    // Chatliste wie in der App: Punkte, dahinter „schreibt“ ohne „…“; im Verlauf die Blase mit Punkten.
    const listTyping = () => page.eval("document.querySelector('.chat-row .preview .typing')?.textContent || ''");
    check('Chatliste: „schreibt“ ohne „…“', (await waitFor('Tippen in der Chatliste', listTyping)) === 'schreibt', await listTyping());
    check('Chatliste: Punkte, kein Mikro beim Tippen', await page.eval("!!document.querySelector('.chat-row .preview .typing .typing-dots') && !document.querySelector('.chat-row .preview .typing .typing-mic')"));
    check('Verlauf: Blase mit Punkten', !!(await waitFor('Tipp-Blase', () => page.eval("!!document.querySelector('#messages .typing-bubble .typing-dots')"))));
    await page.shot(shots, 'computer-01b-tippt');
    await push({ recording: true });
    check('Kopf beim Aufnehmen: „nimmt Sprachnachricht auf …“', (await subtitle()) === 'nimmt Sprachnachricht auf …', await subtitle());
    check('Chatliste: pulsierendes Mikro vor den Punkten', !!(await waitFor('Mikro in der Chatliste', () => page.eval("(() => { const m = document.querySelector('.chat-row .preview .typing .typing-mic'); return !!m && m.nextElementSibling?.classList.contains('typing-dots') && getComputedStyle(m).animationName === 'typing-mic-pulse'; })()"))));
    check('Chatliste: „nimmt Sprachnachricht auf“ ohne „…“', (await listTyping()) === 'nimmt Sprachnachricht auf', await listTyping());
    check('Verlauf: Blase mit pulsierendem Mikro', !!(await waitFor('Mikro in der Blase', () => page.eval("(() => { const m = document.querySelector('#messages .typing-bubble .typing-mic'); return !!m && getComputedStyle(m).animationName === 'typing-mic-pulse'; })()"))));
    await page.shot(shots, 'computer-01c-nimmt-auf');
    await push({ recording: false });
    await push({ typing: false, status: 'zuletzt online heute um 14:03' });
    check('Kopf: „zuletzt online heute um 14:03“', (await subtitle()) === 'zuletzt online heute um 14:03', await subtitle());
    await page.shot(shots, 'computer-02-kopf-zuletzt-online');

    // 3) Fenster nach hinten: netWatch aus; wieder vorn: an.
    n = watches.length;
    await page.eval('S.focused = false; syncNetWatch()');
    const off = await waitFor('netWatch aus', () => watches.slice(n).find((w) => !w.watching));
    check('Fenster nach hinten: netWatch aus', off.chat === net.id, JSON.stringify(off));
    n = watches.length;
    await page.eval('S.focused = true; syncNetWatch()');
    check('Wieder vorn: netWatch an', !!(await waitFor('netWatch wieder an', () => watches.slice(n).find((w) => w.watching))));

    // 4) Netz-Info mit Online-Status; Profilbild groß.
    await push({ status: 'online' });
    await page.eval("openPanel('info')");
    await waitFor('Netz-Info', () => page.eval("!!document.querySelector('.info-hero h2')"));
    const infoSub = await waitFor('Online-Status in der Info', () => page.eval("[...document.querySelectorAll('.info-hero .info-sub')].map((e) => e.textContent).find((t) => t === 'online')"));
    check('Netz-Info: „online“', infoSub === 'online', String(infoSub));
    const clickable = await page.eval("(() => { const a = document.querySelector('.info-hero .avatar'); return a?.getAttribute('role') === 'button' && a.style.cursor === 'pointer'; })()");
    check('Profilbild in der Info ist anklickbar', clickable);
    await waitFor('Profilbild geladen', () => page.eval("!!document.querySelector('.info-hero .avatar img')"));
    await page.shot(shots, 'computer-03-netz-info');
    await page.eval("document.querySelector('.info-hero .avatar').click()");
    const big = await waitFor('Profilbild groß', () => page.eval("(() => { const i = document.querySelector('.viewer .v-body img'); return i && i.complete && i.naturalWidth ? i.naturalWidth : 0; })()"));
    check('Klick öffnet das Profilbild groß (640 px)', big === 640, String(big));
    check('Titel in der Ansicht', (await page.eval("document.querySelector('.viewer .v-info b')?.textContent")) === 'Anna Beispiel');
    await page.shot(shots, 'computer-04-profilbild-gross');
    await page.eval("document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))");
    check('Escape schließt die Ansicht', await waitFor('Ansicht zu', () => page.eval("!document.querySelector('.viewer')")));
    // Info bleibt offen, der Kontakt geht offline: Status und Info-Text ziehen nach, ohne die Info neu zu öffnen (wie in der App).
    const aboutShown = () => page.eval("[...document.querySelectorAll('#panel .info-text')].some((e) => e.textContent === 'Im Hauptmenü')");
    check('Info-Text, solange online', await aboutShown());
    await push({ status: 'zuletzt online heute um 00:52' });
    const followed = await waitFor('Info zieht nach', () => page.eval("[...document.querySelectorAll('.info-hero .info-sub')].some((e) => e.textContent === 'zuletzt online heute um 00:52')"), 5000).catch(() => false);
    check('Offene Info: „zuletzt online …“ ohne neues Öffnen', !!followed);
    check('Offline: Info-Text weg', !(await aboutShown()));
    check('Kein „online“ mehr in der Info', !(await page.eval("[...document.querySelectorAll('.info-hero .info-sub')].some((e) => e.textContent === 'online')")));
    await push({ status: 'online' });
    check('Wieder online: Info-Text da', !!(await waitFor('Info-Text wieder da', aboutShown, 5000).catch(() => false)));
    await page.eval('closePanel()');

    // 5) Chat verlassen: netWatch aus.
    n = watches.length;
    await page.eval('closeChat()');
    const left = await waitFor('netWatch aus beim Verlassen', () => watches.slice(n).find((w) => !w.watching));
    check('Chat verlassen: netWatch aus', left.chat === net.id);

    // 6) Ältere App (Stufe 12): kein netWatch, Status wie bisher ignoriert.
    await page.eval('S.app.phoneApi = 12');
    n = watches.length;
    await page.eval(`openChat('${net.id}')`);
    await sleep(400);
    check('Ältere Handy-App: kein netWatch', watches.length === n, String(watches.length - n));
    await page.eval('closeChat(); S.app.phoneApi = 13');

    // 7) Auch beim MeshUp-Kontakt öffnet ein Klick das Profilbild groß; eine Gruppe ohne Bild hat nur den Platzhalter.
    await page.eval("openChat('aa11')");
    await page.eval("openPanel('info')");
    await waitFor('Kontaktinfo', () => page.eval("document.querySelector('.info-hero h2')?.textContent === 'Lucas Brandt'"));
    await waitFor('Bild geladen', () => page.eval("!!document.querySelector('.info-hero .avatar img')"));
    await page.eval("document.querySelector('.info-hero .avatar').click()");
    check('MeshUp-Kontakt: Klick öffnet das Profilbild groß', !!(await waitFor('Ansicht', () => page.eval("!!document.querySelector('.viewer .v-body img')"))));
    await page.eval("document.querySelector('.viewer .v-tools .icon-btn').click()");
    await waitFor('Ansicht zu', () => page.eval("!document.querySelector('.viewer')"));
    await page.eval('closePanel()');
    await page.eval("openChat('g1')");
    await page.eval("openPanel('info')");
    await waitFor('Gruppeninfo', () => page.eval("document.querySelector('.info-hero h2')?.textContent === 'Schweden 2026'"));
    check('Gruppe ohne Bild: Platzhalter nicht anklickbar', await page.eval("document.querySelector('.info-hero .avatar')?.getAttribute('role') !== 'button'"));
    await page.eval('closePanel(); closeChat()');

    const problems = page.problems.filter((p) => !/Electron Security Warning/.test(p) && !/Nur auf dem Handy verfügbar/.test(p));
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
