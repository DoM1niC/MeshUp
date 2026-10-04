'use strict';

/**
 * Ende-zu-Ende-Test der Bitte um den Live-Standort am Computer ohne echtes Handy (Funktionsstufe 7). Startet MeshUp
 * unsichtbar und koppelt ein simuliertes Handy mit den Beispieldaten aus phone-sim.js. Geprüft wird über das
 * DevTools-Protokoll:
 *
 *  - eingehend (Lucas): „Lucas Brandt möchte deinen Live-Standort sehen“, „Gilt bis …“, Ablehnen/Teilen;
 *    „Teilen“ fragt die Dauer wie in der App (15 Minuten, 1 Stunde vorgewählt, 8 Stunden) und schickt locationShare;
 *    meldet das Handy confirmOnPhone (App dort nicht offen), steht „Auf dem Handy bestätigen“ da; nach dem Bestätigen
 *    auf dem Handy „Du hast deinen Live-Standort geteilt“ und die Live-Standort-Blase,
 *  - ablehnen (Mama): locationDecline, danach „Du hast abgelehnt“ ohne Knöpfe,
 *  - eigene (Steven): abgelehnte zeigt „Abgelehnt“; „Live-Standort anfragen“ im Anhang-Menü schickt locationRequest,
 *    die neue Blase „Wartet auf Antwort · bis …“; eine zweite Anfrage lehnt das Handy ab (Hinweis),
 *  - Ablauf von selbst (Uhr des Computers), kein Menüeintrag in Gruppen, ältere Handy-App (Stufe 6): gesperrt,
 *    und eine Anfrage ohne locationRequest (ältere App) bleibt eine Textnachricht.
 *
 *   node tools/locreq-e2e.js --dir <absoluter Datenordner> [--port 47547] [--debug-port 9405] [--keep] [--shots <Ordner>]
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

/** Seite der Oberfläche über das DevTools-Protokoll (wie in poll-e2e.js). */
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

  /** Bildschirmfoto; [show] = ID einer Nachricht, die danach ganz zu sehen sein soll (der Farbwechsel zeichnet alles neu). */
  async shot(dir, name, dark = false, show = null) {
    if (!dir) return;
    await this.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: dark ? 'dark' : 'light' }] });
    await sleep(dark ? 400 : 250);
    if (show) await this.eval(`document.querySelector('.msg[data-id="${show}"]')?.scrollIntoView({ block: 'center' })`);
    const r = await this.send('Page.captureScreenshot', { format: 'png' });
    fs.writeFileSync(path.join(dir, `${name}${dark ? '-dunkel' : ''}.png`), Buffer.from(r.data, 'base64'));
    if (dark) await this.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: 'light' }] });
  }

  close() {
    this.ws.close();
  }
}

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-locreq-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47547));
  const debugPort = Number(arg('debug-port', 9405));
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
    const rpcs = [];
    const handler = (req) => {
      rpcs.push(req);
      return demo(req);
    };
    phone = await connectPhone({
      address: `127.0.0.1:${port}`,
      desktopKey: link.key,
      identity: KeyPair.generate(),
      secret: link.secret,
      name: 'Simuliertes Handy',
      handler,
      features: { calls: 1, api: 7, appVersion: '0.1.sim' },
    });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1100, height: 680, deviceScaleFactor: 1, mobile: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true'), 15000);
    // Geprüft werden Abläufe, nicht Bewegung: Animationen aus (wie „Animationen: Aus“ im Menü), damit Geschlossenes sofort
    // aus dem DOM ist. Die Übergänge selbst prüft motion-e2e.js.
    await page.eval('MeshMotion.setEnabled(false)');
    check('Handy meldet Stufe 7', (await page.eval('S.app.phoneApi')) === 7);

    const push = async (chat, extra = []) => phone.send({ t: 'event', e: 'messages', chat, messages: [...(await demo({ t: 'open', chat })).messages, ...extra] });
    const card = (id, js) => page.eval(`(() => { const b = document.querySelector('.msg[data-id="${id}"] .locreq'); return b ? ${js} : null; })()`);
    const status = (id) => card(id, "b.querySelector('.locreq-status').textContent");
    const attachItems = () =>
      page.eval("(() => { openAttachMenu(document.querySelectorAll('.compose-box .icon-btn')[1]); return [...document.querySelectorAll('.attach-menu button')].map((b) => b.textContent + (b.disabled ? ' (gesperrt)' : '')); })()");

    // ------------------------------------------------------------ Eingehend: ansehen und teilen
    await page.eval("openChat('aa11')");
    await waitFor('Anfrage von Lucas', () => card('lr1', 'true'));
    const head = await card('lr1', "({ title: b.querySelector('.locreq-title').textContent, buttons: [...b.querySelectorAll('.locreq-actions button')].map((x) => x.textContent) })");
    check('Eingehend: „Lucas Brandt möchte deinen Live-Standort sehen“', head.title === 'Lucas Brandt möchte deinen Live-Standort sehen', head.title);
    check('Stand „Gilt bis …“', /^Gilt bis (morgen, )?\d\d:\d\d$/.test(await status('lr1')), await status('lr1'));
    check('Knöpfe Ablehnen und Teilen', JSON.stringify(head.buttons) === JSON.stringify(['Ablehnen', 'Teilen']), JSON.stringify(head.buttons));
    check('Zitat-Vorschau „📍 bittet um deinen Live-Standort“', (await page.eval("replyText(S.msgs.find((m) => m.id === 'lr1'))")) === '📍 bittet um deinen Live-Standort');
    await page.shot(shots, 'anfrage-eingehend', false, 'lr1');
    await page.shot(shots, 'anfrage-eingehend', true, 'lr1');

    await page.click('.msg[data-id="lr1"] .locreq-share');
    await waitFor('Dauer wählen', () => page.eval("!!document.querySelector('.locreq-dialog')"));
    const options = await page.eval("[...document.querySelectorAll('.locreq-dialog .radio-row')].map((r) => r.textContent + (r.querySelector('input').checked ? ' ✓' : ''))");
    check('Dauer wie in der App: 15 Minuten, 1 Stunde (vorgewählt), 8 Stunden', JSON.stringify(options) === JSON.stringify(['15 Minuten', '1 Stunde ✓', '8 Stunden']), JSON.stringify(options));
    await page.shot(shots, 'anfrage-dauer');
    await page.eval("document.querySelectorAll('.locreq-dialog .radio-row input')[0].click()");
    await page.click('.locreq-dialog .locreq-confirm-share');
    const share = await waitFor('locationShare am Handy', () => rpcs.find((r) => r.t === 'locationShare'));
    check('„Teilen“ schickt locationShare mit 15 Minuten', share.message === 'lr1' && share.duration === 15 * 60000, JSON.stringify(share));
    await waitFor('„Auf dem Handy bestätigen“', () => card('lr1', "!!b.querySelector('.locreq-confirm')"));
    check(
      'App auf dem Handy nicht offen: „Auf dem Handy bestätigen“ statt der Knöpfe',
      await card('lr1', "b.querySelector('.locreq-confirm').textContent === 'Auf dem Handy bestätigen' && !b.querySelector('.locreq-actions')"),
    );
    await page.eval("document.getElementById('toast').hidden = true");
    await page.shot(shots, 'anfrage-bestaetigen', false, 'lr1');
    await page.shot(shots, 'anfrage-bestaetigen', true, 'lr1');

    // Auf dem Handy bestätigt: geteilt, Live-Standort im Chat.
    await demo({ t: 'simLocationConfirm', message: 'lr1', duration: 15 * 60000 });
    await push('aa11');
    await waitFor('geteilt', () => card('lr1', "b.classList.contains('shared')"));
    check('Danach „Du hast deinen Live-Standort geteilt“, der Hinweis ist weg', (await status('lr1')) === 'Du hast deinen Live-Standort geteilt' && !(await card('lr1', "!!b.querySelector('.locreq-confirm')")));
    check('… und der Live-Standort steht im Chat', await page.eval("!!document.querySelector('.msg .location .live')"));
    await page.shot(shots, 'anfrage-geteilt', false, 'lr1');
    await page.shot(shots, 'anfrage-geteilt', true, 'lr1');

    // ------------------------------------------------------------ Ablehnen
    await page.eval("openChat('bb22')");
    await waitFor('Anfrage von Mama', () => card('lr3', "!!b.querySelector('.locreq-decline')"));
    await page.click('.msg[data-id="lr3"] .locreq-decline');
    await waitFor('locationDecline am Handy', () => rpcs.some((r) => r.t === 'locationDecline' && r.message === 'lr3'));
    check('„Ablehnen“ schickt locationDecline', true);
    await push('bb22');
    await waitFor('abgelehnt', () => card('lr3', "b.classList.contains('declined')"));
    check('Danach „Du hast abgelehnt“, keine Knöpfe mehr', (await status('lr3')) === 'Du hast abgelehnt' && !(await card('lr3', "!!b.querySelector('.locreq-actions')")));

    // ------------------------------------------------------------ Eigene Anfragen
    await page.eval("openChat('cc33')");
    await waitFor('eigene Anfrage an Steven', () => card('lr2', 'true'));
    check(
      'Eigene, abgelehnte: „Du hast um den Live-Standort gebeten“ · „Abgelehnt“',
      (await card('lr2', "b.querySelector('.locreq-title').textContent")) === 'Du hast um den Live-Standort gebeten' && (await status('lr2')) === 'Abgelehnt',
    );
    let items = await attachItems();
    check('Anhang-Menü im Einzelchat: „Live-Standort anfragen“', items.includes('Live-Standort anfragen'), JSON.stringify(items));
    await page.shot(shots, 'anhang-menue');
    await page.eval("[...document.querySelectorAll('.attach-menu button')].find((b) => b.textContent === 'Live-Standort anfragen').click()");
    const request = await waitFor('locationRequest am Handy', () => rpcs.find((r) => r.t === 'locationRequest'));
    check('Schickt locationRequest für den Chat', request.chat === 'cc33', JSON.stringify(request));
    await push('cc33');
    const newId = (await demo({ t: 'open', chat: 'cc33' })).messages.at(-1).id;
    await waitFor('neue eigene Anfrage', () => card(newId, "b.classList.contains('open')"));
    check('Neue eigene: „Wartet auf Antwort · bis …“', /^Wartet auf Antwort · bis (morgen, )?\d\d:\d\d$/.test(await status(newId)), await status(newId));
    await page.shot(shots, 'anfrage-ausgehend', false, newId);
    await page.shot(shots, 'anfrage-ausgehend', true, newId);
    await attachItems();
    await page.eval("[...document.querySelectorAll('.attach-menu button')].find((b) => b.textContent === 'Live-Standort anfragen').click()");
    await waitFor('Hinweis', () => page.eval("!document.getElementById('toast').hidden && document.getElementById('toast').textContent === 'Du hast schon um den Live-Standort gebeten'"));
    check('Zweite Anfrage: das Handy lehnt ab, Hinweis „Du hast schon um den Live-Standort gebeten“', rpcs.filter((r) => r.t === 'locationRequest').length === 2);

    // ------------------------------------------------------------ Ablauf von selbst
    const soon = Date.now() + 2000;
    const expiring = { id: 'lr9', outgoing: false, sender: 'Mama', senderKey: 'bb22', kind: 8, text: '📍 …', time: Date.now(), status: 3, deleted: false, reactions: [], locationRequest: { state: 'open', until: soon, canAnswer: true } };
    await page.eval("openChat('bb22')");
    await waitFor('Chat Mama', () => card('lr3', 'true'));
    await push('bb22', [expiring]);
    await waitFor('kurze Anfrage', () => card('lr9', "!!b.querySelector('.locreq-share')"));
    await waitFor('von selbst abgelaufen', () => card('lr9', "b.classList.contains('expired')"), 6000, 100);
    check('Zum Ende von selbst „Abgelaufen“, ohne Knöpfe', (await status('lr9')) === 'Abgelaufen' && !(await card('lr9', "!!b.querySelector('.locreq-actions')")));

    // ------------------------------------------------------------ Gruppe, ältere Handy-App
    await page.eval("openChat('g1')");
    await waitFor('Gruppe offen', () => page.eval("!!document.querySelector('.msg[data-id=\"p1\"]')"));
    items = await attachItems();
    check('Gruppe: kein „Live-Standort anfragen“', !items.some((x) => x.startsWith('Live-Standort anfragen')), JSON.stringify(items));
    await page.eval('closeFloating()');

    await page.eval('S.app.phoneApi = 6');
    await page.eval("openChat('cc33')");
    await waitFor('Chat Steven', () => card('lr2', 'true'));
    items = await attachItems();
    check('Ältere Handy-App: „Live-Standort anfragen“ gesperrt', items.includes('Live-Standort anfragen (gesperrt)'), JSON.stringify(items));
    await page.eval('closeFloating()');
    const pending = { ...expiring, id: 'lr8', locationRequest: { state: 'open', until: Date.now() + 3600000, canAnswer: true } };
    await page.eval("openChat('bb22')");
    await waitFor('Chat Mama', () => card('lr3', 'true'));
    await push('bb22', [pending]);
    await waitFor('offene Anfrage', () => card('lr8', "!!b.querySelector('.locreq-share')"));
    check('Ältere Handy-App: Teilen und Ablehnen gesperrt', await card('lr8', "[...b.querySelectorAll('.locreq-actions button')].every((x) => x.disabled && x.title.includes('aktualisieren'))"));
    // Eine ältere App schickt Art 8 nie – und ohne locationRequest bleibt es der Text.
    const plain = { ...expiring, id: 'lr7', text: '📍 Bitte teile deinen Live-Standort mit mir (Anhang → Standort → Live-Standort teilen).', locationRequest: undefined };
    await push('bb22', [plain]);
    await waitFor('Textblase', () => page.eval("!!document.querySelector('.msg[data-id=\"lr7\"] .text')"));
    check('Ohne locationRequest: gewöhnliche Textnachricht', await page.eval("!document.querySelector('.msg[data-id=\"lr7\"] .locreq') && document.querySelector('.msg[data-id=\"lr7\"] .text').textContent.startsWith('📍 Bitte teile')"));
    await page.eval('S.app.phoneApi = 7');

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
