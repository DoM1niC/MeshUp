'use strict';

/**
 * Ende-zu-Ende-Test der Umfragen am Computer ohne echtes Handy. Startet MeshUp unsichtbar und koppelt
 * ein simuliertes Handy mit den Beispieldaten aus phone-sim.js (Gruppe „Schweden 2026“ mit Umfrage).
 * Geprüft wird über das DevTools-Protokoll:
 *
 *  - „Abstimmung erstellen“: leer schließt Escape sofort; mit Eingabe fragen Escape, × und Klick daneben
 *    erst „Umfrage verwerfen?“ – Escape bzw. Abbrechen bleibt im Formular (Eingabe erhalten), Verwerfen schließt,
 *  - „Abstimmungsdetails“ live: Eine neue Stimme (Ereignis „messages“ mit geänderter Umfrage) lädt nach,
 *    ohne neues Fenster, ohne Bildlaufsprung, unveränderte Antworten bleiben stehen; ein Ereignis ohne
 *    Änderung lädt nichts,
 *  - Laufzeit und Beenden (Stufe 6): „Endet“ beim Erstellen schickt endsAt, die Blase zeigt „Endet heute/morgen
 *    um …“, sperrt sich zum Ende von selbst („Beendet“, Stern bei den meisten, keine Stimme mehr), „Umfrage
 *    beenden“ im Menü schickt pollClose, danach „Endergebnis“, Details „Beendet am …“; mit einem Handy der
 *    Stufe 5 gibt es weder „Endet“ noch „Umfrage beenden“.
 *
 *   node tools/poll-e2e.js --dir <absoluter Datenordner> [--port 47545] [--debug-port 9403] [--keep] [--shots <Ordner>]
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

/** Seite der Oberfläche über das DevTools-Protokoll (wie in sos-e2e.js). */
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

  /** Escape wie von der Tastatur (geht an das fokussierte Element und steigt zum Dokument auf). */
  async escape() {
    await this.send('Input.dispatchKeyEvent', { type: 'keyDown', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27, nativeVirtualKeyCode: 27 });
    await this.send('Input.dispatchKeyEvent', { type: 'keyUp', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27, nativeVirtualKeyCode: 27 });
    await sleep(80);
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
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-poll-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47545));
  const debugPort = Number(arg('debug-port', 9403));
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
      features: { calls: 1, api: 6, appVersion: '0.1.sim' },
    });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    // Niedriges Fenster: So lassen sich die Abstimmungsdetails scrollen.
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1000, height: 520, deviceScaleFactor: 1, mobile: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true'), 15000);
    // Geprüft werden Abläufe, nicht Bewegung: Animationen aus (wie „Animationen: Aus“ im Menü), damit Geschlossenes sofort
    // aus dem DOM ist. Die Übergänge selbst prüft motion-e2e.js.
    await page.eval('MeshMotion.setEnabled(false)');
    await page.eval("openChat('g1')");
    await waitFor('Umfrage im Chat', () => page.eval("!!document.querySelector('.msg[data-id=\"p1\"] .poll')"));

    // ------------------------------------------------------------ Abstimmung erstellen: Rückfrage
    const dialogs = () => page.eval("[...document.querySelectorAll('.overlay')].map((o) => o.querySelector('.poll-dialog') ? 'umfrage' : (o.querySelector('h3')?.textContent || '?'))");
    await page.eval('pollDialog()');
    await waitFor('Formular offen', () => page.eval("!!document.querySelector('.poll-dialog')"));
    await page.escape();
    check('Leeres Formular: Escape schließt sofort, ohne Rückfrage', (await dialogs()).length === 0, JSON.stringify(await dialogs()));

    await page.eval('pollDialog()');
    await waitFor('Formular offen', () => page.eval("document.activeElement?.classList.contains('poll-input')"));
    await page.send('Input.insertText', { text: 'Wohin am Samstag?' });
    check('Frage eingetippt', (await page.eval("document.querySelector('.poll-dialog .poll-input').value")) === 'Wohin am Samstag?');
    await page.escape();
    let open = await dialogs();
    check('Mit Eingabe: Escape fragt „Umfrage verwerfen?“, das Formular bleibt darunter', JSON.stringify(open) === JSON.stringify(['umfrage', 'Umfrage verwerfen?']), JSON.stringify(open));
    check('Rückfrage mit Abbrechen und Verwerfen, Fokus auf Abbrechen', (await page.eval("[...document.querySelectorAll('.overlay:last-child .buttons button')].map((b) => b.textContent).join('|') + '|' + document.activeElement?.textContent")) === 'Abbrechen|Verwerfen|Abbrechen');
    await page.shot(shots, 'umfrage-verwerfen');
    await page.shot(shots, 'umfrage-verwerfen', true);
    await page.escape();
    open = await dialogs();
    check('Escape in der Rückfrage bricht nur sie ab', JSON.stringify(open) === JSON.stringify(['umfrage']), JSON.stringify(open));
    check('… die Eingabe ist noch da und das Feld wieder fokussiert', await page.eval("document.querySelector('.poll-dialog .poll-input').value === 'Wohin am Samstag?' && document.activeElement === document.querySelector('.poll-dialog .poll-input')"));

    // Eine Antwort eintippen, Frage leeren: auch eine Antwort allein zählt als Eingabe.
    await page.eval("(() => { const q = document.querySelector('.poll-dialog .poll-input'); q.value = ''; q.dispatchEvent(new Event('input')); const a = document.querySelectorAll('.poll-fields .poll-input')[0]; a.focus(); })()");
    await page.send('Input.insertText', { text: 'Baggersee' });
    await page.click('.poll-dialog .pick-head .icon-btn');
    open = await dialogs();
    check('Nur eine Antwort eingetippt: × fragt ebenso nach', JSON.stringify(open) === JSON.stringify(['umfrage', 'Umfrage verwerfen?']), JSON.stringify(open));
    await page.click('.overlay:last-child .buttons button');
    check('Abbrechen bleibt im Formular', JSON.stringify(await dialogs()) === JSON.stringify(['umfrage']));
    // Klick daneben (auf den abgedunkelten Hintergrund).
    await page.eval("(() => { const o = [...document.querySelectorAll('.overlay')].find((x) => x.querySelector('.poll-dialog')); o.dispatchEvent(new MouseEvent('click', { bubbles: true })); })()");
    open = await dialogs();
    check('Klick daneben fragt ebenso nach', JSON.stringify(open) === JSON.stringify(['umfrage', 'Umfrage verwerfen?']), JSON.stringify(open));
    await page.click('.overlay:last-child .buttons button.danger');
    check('Verwerfen schließt Rückfrage und Formular', (await dialogs()).length === 0, JSON.stringify(await dialogs()));
    check('Verworfen wird nichts gesendet', !rpcs.some((r) => r.t === 'poll'));

    // ------------------------------------------------------------ Abstimmungsdetails live
    await page.eval("votersDialog(S.msgs.find((m) => m.id === 'p1'))");
    await waitFor('Details offen', () => page.eval("document.querySelectorAll('.votes-dialog .votes-card').length === 3"));
    const scrollable = await page.eval("(() => { const s = document.querySelector('.votes-dialog .dialog-scroll'); s.scrollTop = 60; return s.scrollHeight > s.clientHeight ? s.scrollTop : 0; })()");
    check('Details lassen sich scrollen (Fenster niedrig)', scrollable > 0, `scrollTop ${scrollable}`);
    await page.eval("(() => { const d = document.querySelector('.votes-dialog'); d.dataset.mark = 'alt'; document.querySelectorAll('.votes-card').forEach((c, i) => { c.dataset.mark = 'karte' + i; }); })()");
    const count = () => rpcs.filter((r) => r.t === 'votes').length;
    const before = count();
    // Ereignis ohne Änderung an der Umfrage (etwa eine neue Nachricht): nichts nachladen.
    phone.send({ t: 'event', e: 'messages', chat: 'g1', messages: (await demo({ t: 'open', chat: 'g1' })).messages });
    await sleep(400);
    check('Ereignis ohne neue Stimmen lädt die Details nicht nach', count() === before, `${count() - before} Anfragen`);
    await page.shot(shots, 'abstimmung-vorher');

    // Neue Stimme auf dem Handy („Du“ wählt „Samstag ganz früh“) – das Handy schickt die neue Nachrichtenliste.
    await demo({ t: 'vote', message: 'p1', choices: [1] });
    phone.send({ t: 'event', e: 'messages', chat: 'g1', messages: (await demo({ t: 'open', chat: 'g1' })).messages });
    await waitFor('neue Stimme in den Details', () => page.eval("[...document.querySelectorAll('.votes-card')][1]?.innerText.includes('Du')"), 4000);
    check('Neue Stimme erscheint in den offenen Details (Ereignis „messages“)', true);
    check('Genau einmal nachgeladen', count() === before + 1, `${count() - before} Anfragen`);
    const state = await page.eval("(() => { const d = document.querySelector('.votes-dialog'); const cards = [...document.querySelectorAll('.votes-card')]; return { same: d?.dataset.mark === 'alt', dialogs: document.querySelectorAll('.votes-dialog').length, scroll: document.querySelector('.votes-dialog .dialog-scroll').scrollTop, kept: cards.map((c) => c.dataset.mark || 'neu'), count: cards[1].querySelector('.votes-count').textContent, star: !!cards[1].querySelector('.votes-star') }; })()");
    check('Dasselbe Fenster, kein zweites', state.same && state.dialogs === 1, JSON.stringify(state));
    check('Kein Bildlaufsprung', state.scroll === scrollable, `scrollTop ${state.scroll}`);
    check('Unveränderte Antworten bleiben stehen, nur die geänderte ist neu', JSON.stringify(state.kept) === JSON.stringify(['karte0', 'neu', 'karte2']), JSON.stringify(state.kept));
    check('Anzahl und Stern der geänderten Antwort aktuell', state.count === '2 Stimmen' && state.star, `${state.count}, Stern ${state.star}`);
    await page.eval("document.querySelector('.votes-dialog .dialog-scroll').scrollTop = 0");
    await page.shot(shots, 'abstimmung-live');
    await page.shot(shots, 'abstimmung-live', true);
    await page.escape();
    check('Escape schließt die Details', await page.eval("!document.querySelector('.votes-dialog')"));
    // Danach lädt ein Ereignis nichts mehr.
    const after = count();
    await demo({ t: 'vote', message: 'p1', choices: [2] });
    phone.send({ t: 'event', e: 'messages', chat: 'g1', messages: (await demo({ t: 'open', chat: 'g1' })).messages });
    await sleep(400);
    check('Geschlossen: keine weiteren Anfragen', count() === after);

    // ------------------------------------------------------------ Laufzeit und Beenden (Stufe 6)
    const push = async () => phone.send({ t: 'event', e: 'messages', chat: 'g1', messages: (await demo({ t: 'open', chat: 'g1' })).messages });
    const bubble = (id, js) => page.eval(`(() => { const b = document.querySelector('.msg[data-id="${id}"] .poll'); return b ? ${js} : null; })()`);
    await page.eval('pollDialog()');
    await waitFor('Formular offen', () => page.eval("document.activeElement?.classList.contains('poll-input')"));
    await page.send('Input.insertText', { text: 'Wann grillen wir?' });
    for (const [i, text] of ['Samstag', 'Sonntag'].entries()) {
      await page.eval(`document.querySelectorAll('.poll-dialog .poll-fields .poll-input')[${i}].focus()`);
      await page.send('Input.insertText', { text });
    }
    check('„Endet“ im Formular (Handy mit Stufe 6), Standard „Nie“', await page.eval("document.querySelector('.poll-dialog .poll-ends-select')?.value === 'never'"));
    await page.eval("(() => { const s = document.querySelector('.poll-ends-select'); s.value = 'custom'; s.dispatchEvent(new Event('change')); })()");
    check('„Eigenes Datum …“ zeigt Datum und Uhrzeit (eine Stunde später vorgeschlagen)', await page.eval("(() => { const c = document.querySelector('.poll-ends-custom'); return !c.hidden && new Date(c.value).getTime() > Date.now() + 50 * 60000; })()"));
    // Ein Zeitpunkt in der Vergangenheit wird nicht gesendet.
    await page.eval("(() => { const c = document.querySelector('.poll-ends-custom'); c.value = '2020-01-01T10:00'; c.dispatchEvent(new Event('input')); })()");
    await page.click('.poll-dialog .poll-send');
    check('Vorbei: Hinweis statt Senden', (await page.eval("!document.querySelector('.poll-ends-error').hidden && !!document.querySelector('.poll-dialog')")) && !rpcs.some((r) => r.t === 'poll'));
    await page.eval("(() => { const s = document.querySelector('.poll-ends-select'); s.value = '3600000'; s.dispatchEvent(new Event('change')); })()");
    await page.shot(shots, 'umfrage-endet');
    await page.shot(shots, 'umfrage-endet', true);
    const sentAt = Date.now();
    await page.click('.poll-dialog .poll-send');
    const created = await waitFor('poll am Handy', () => rpcs.find((r) => r.t === 'poll'));
    check('Mit Laufzeit gesendet: endsAt ≈ jetzt + 1 Stunde', Math.abs(created.endsAt - (sentAt + 3600000)) < 60000, `${Math.round((created.endsAt - sentAt) / 60000)} Min.`);
    await push();
    const timed = (await demo({ t: 'open', chat: 'g1' })).messages.find((x) => x.text === 'Wann grillen wir?').id;
    await waitFor('Blase mit Laufzeit', () => bubble(timed, "!!b.querySelector('.poll-ends-line')"));
    const line = await bubble(timed, "b.querySelector('.poll-ends-line').textContent");
    check('Blase: „Endet heute/morgen um …“, abstimmen geht', /^Endet (heute|morgen) um \d/.test(line) && (await bubble(timed, "[...b.querySelectorAll('.poll-opt')].every((o) => !o.disabled)")), line);
    await page.eval(`document.querySelector('.msg[data-id="${timed}"]').scrollIntoView({ block: 'center' })`);
    await page.shot(shots, 'umfrage-laufzeit');

    // Ablauf: Umfrage, die in 2,5 s endet – die Blase sperrt sich von selbst (Uhr des Computers).
    const short = (await demo({ t: 'poll', chat: 'g1', question: 'Gleich vorbei?', options: ['Ja', 'Nein'], multiple: false, endsAt: Date.now() + 2500 })).messageId;
    await demo({ t: 'vote', message: short, choices: [0] });
    await push();
    await waitFor('kurze Umfrage da', () => bubble(short, "!!b.querySelector('.poll-ends-line')"));
    await waitFor('von selbst „Beendet“', () => bubble(short, "b.querySelector('.poll-hint').textContent === 'Beendet'"), 6000, 100);
    const endedState = await bubble(short, "({ disabled: [...b.querySelectorAll('.poll-opt')].every((o) => o.disabled), stars: b.querySelectorAll('.poll-star').length, line: !!b.querySelector('.poll-ends-line') })");
    check('Zum Ende von selbst „Beendet“: gesperrt, Stern bei den meisten', endedState.disabled && endedState.stars === 1 && !endedState.line, JSON.stringify(endedState));
    const votesBefore = rpcs.filter((r) => r.t === 'vote').length;
    await page.eval(`document.querySelectorAll('.msg[data-id="${short}"] .poll-opt')[1].click()`);
    await sleep(300);
    check('Nach dem Ende geht keine Stimme mehr ans Handy', rpcs.filter((r) => r.t === 'vote').length === votesBefore);
    await page.eval(`document.querySelector('.msg[data-id="${short}"]').scrollIntoView({ block: 'center' })`);
    await page.shot(shots, 'umfrage-beendet');
    await page.shot(shots, 'umfrage-beendet', true);
    // Details der abgelaufenen eigenen Umfrage: „Beendet am …“ – beenden (Endstand schicken) geht noch.
    await page.eval(`votersDialog(S.msgs.find((m) => m.id === '${short}'))`);
    await waitFor('Details', () => page.eval("!!document.querySelector('.votes-dialog')"));
    check('Details: „Beendet am …“ und „Umfrage beenden“ für die eigene', await page.eval("document.querySelector('.votes-end').textContent.startsWith('Beendet am ') && !document.querySelector('.votes-close-row').hidden"));
    await page.escape();

    // Beenden von Hand über das Menü der Nachricht.
    await page.eval(`openMessageMenu(S.msgs.find((m) => m.id === '${timed}'), null, { x: 300, y: 200 })`);
    await page.eval("[...document.querySelectorAll('.menu button')].find((b) => b.textContent === 'Umfrage beenden').click()");
    await waitFor('Rückfrage', () => page.eval("[...document.querySelectorAll('.overlay h3')].some((x) => x.textContent === 'Umfrage beenden?')"));
    check('Rückfrage „Umfrage beenden?“ mit „Danach kann niemand mehr abstimmen.“', await page.eval("document.querySelector('.overlay:last-child p')?.textContent === 'Danach kann niemand mehr abstimmen.'"));
    await page.shot(shots, 'umfrage-beenden');
    await page.click('.overlay:last-child .buttons button.danger');
    await waitFor('pollClose am Handy', () => rpcs.some((r) => r.t === 'pollClose' && r.message === timed));
    check('„Beenden“ schickt pollClose ans Handy', true);
    await push();
    await waitFor('Endergebnis', () => bubble(timed, "b.querySelector('.poll-hint').textContent === 'Endergebnis'"));
    check('Danach „Endergebnis“ in der Blase', true);
    await page.eval(`votersDialog(S.msgs.find((m) => m.id === '${timed}'))`);
    await waitFor('Details', () => page.eval("!!document.querySelector('.votes-dialog')"));
    check('Details: „Beendet am …“, kein „Umfrage beenden“ mehr', await page.eval("document.querySelector('.votes-end').textContent.startsWith('Beendet am ') && document.querySelector('.votes-close-row').hidden"));
    await page.shot(shots, 'umfrage-endergebnis-details', true);
    await page.escape();
    // Fremde Umfrage: kein „Umfrage beenden“ im Menü.
    await page.eval("openMessageMenu(S.msgs.find((m) => m.id === 'p1'), null, { x: 300, y: 200 })");
    check('Fremde Umfrage: kein „Umfrage beenden“', await page.eval("![...document.querySelectorAll('.menu button')].some((b) => b.textContent === 'Umfrage beenden')"));
    await page.eval('closeFloating()');

    // Handy mit Stufe 5 (ältere App): weder „Endet“ noch „Umfrage beenden“.
    await page.eval('S.app.phoneApi = 5');
    await page.eval('pollDialog()');
    check('Ältere Handy-App: kein „Endet“ im Formular', await page.eval("!!document.querySelector('.poll-dialog') && !document.querySelector('.poll-dialog .poll-ends-select')"));
    await page.escape();
    const own = (await demo({ t: 'poll', chat: 'g1', question: 'Ohne Ende?', options: ['A', 'B'], multiple: true })).messageId;
    await push();
    await waitFor('eigene Umfrage da', () => bubble(own, 'true'));
    await page.eval(`openMessageMenu(S.msgs.find((m) => m.id === '${own}'), null, { x: 300, y: 200 })`);
    check('Ältere Handy-App: „Umfrage beenden“ gesperrt', await page.eval("[...document.querySelectorAll('.menu button')].find((b) => b.textContent === 'Umfrage beenden')?.disabled === true"));
    await page.eval('closeFloating()');
    await page.eval('S.app.phoneApi = 6');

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
