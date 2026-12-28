'use strict';

/**
 * Ende-zu-Ende-Test: KI-Assistent, „In Text umwandeln“, „Vorlesen“ und die eigene Abwesenheit am Computer (Funktionsstufe 69,
 * assistant.js) ohne echtes Handy. Startet MeshUp unsichtbar, koppelt ein simuliertes Handy (phone-sim.js) und prüft über das
 * DevTools-Protokoll:
 *
 *  - Einstellungen: Zeilen und Seiten, Schalter, Modell, Anweisungen, Fehler des KI-Servers, ohne eingetragenen Server alles gesperrt,
 *  - Modus je Chat in der Info, Banner bei „Auf jede Nachricht“, in Gruppen nicht wählbar,
 *  - Sprachnachricht: Knopf, läuft, Text, Fehlschlag mit „Noch einmal“; lange Texte gekürzt,
 *  - Vorlesen: alle Stücke der Reihe nach, Leiste, Beenden, Chatwechsel; danach hängt kein Ton mehr im Speicher,
 *  - Abwesenheit eintragen, Prüfung des Zeitraums, beenden,
 *  - ein Handy der Stufe 68: nichts davon ist zu sehen.
 *
 *   node tools/assistant-e2e.js [--dir <absoluter Datenordner>] [--port 47581] [--debug-port 9581] [--shots <Ordner>]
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
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-assistant-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47581));
  const debugPort = Number(arg('debug-port', 9581));
  const shots = arg('shots', null);
  if (shots) fs.mkdirSync(shots, { recursive: true });
  const log = fs.createWriteStream(path.join(dir, 'electron.log'));
  const env = { ...process.env, MESHUP_HIDDEN: '1', MESHUP_NO_TRAY: '1', MESHUP_NO_UPDATE: '1', MESHUP_PRINT_PAIRING: '1', MESHUP_DATA_DIR: path.join(dir, 'data'), MESHUP_PORT: String(port) };
  delete env.ELECTRON_RUN_AS_NODE;
  const child = spawn(require('electron'), [ROOT, `--remote-debugging-port=${debugPort}`, '--lang=de', '--autoplay-policy=no-user-gesture-required'], { env, stdio: ['ignore', 'pipe', 'pipe'] });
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
    const identity = KeyPair.generate();
    const demo = demoHandler(null, null, null, (m) => phone?.send(m));
    const ai = demo.assistant;
    // Die Kontaktinfo kennt der Simulator nur für die Gruppe.
    const contact = { group: false, key: 'aa11'.repeat(16), name: 'Lucas Brandt', alias: null, shortId: 'AAAA-1111', verified: true, saved: true, blocked: false, about: null, avatarId: null, disappearing: 0, groups: [] };
    const handler = (req) => (req.t === 'chatInfo' && req.chat === 'aa11' ? contact : demo(req));
    const connect = (api, secret) =>
      connectPhone({
        address: `127.0.0.1:${port}`,
        desktopKey: link.key,
        identity,
        secret,
        name: 'Simuliertes Handy',
        handler,
        features: { calls: 1, api, appVersion: `0.1.sim${api}` },
      });
    phone = await connect(69, link.secret);
    ai.change({});
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 900, deviceScaleFactor: 1, mobile: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true && S.app?.phoneApi === 69'), 15000);
    await waitFor('Ladebildschirm weg', () => page.eval("!document.getElementById('boot') && S.chats.length > 0"), 15000);
    await page.eval('MeshMotion.setEnabled(false)');
    // Jeder angelegte Ton und jede freigegebene Adresse zählt – am Ende darf nichts übrig sein.
    await page.eval(`(() => {
      const open = window.__blobs = new Set();
      const { createObjectURL, revokeObjectURL } = URL;
      URL.createObjectURL = (b) => { const u = createObjectURL.call(URL, b); if (/^audio/.test(b.type)) open.add(u); return u; };
      URL.revokeObjectURL = (u) => { open.delete(u); return revokeObjectURL.call(URL, u); };
    })()`);
    const js = (v) => JSON.stringify(v);
    const text = (sel) => page.eval(`document.querySelector(${js(sel)})?.textContent ?? null`);
    const visible = (sel) => page.eval(`(() => { const e = document.querySelector(${js(sel)}); return !!e && !e.hidden && e.offsetHeight > 0; })()`);
    /** Zeile der Einstellungen bzw. der Info, deren Titel so heißt. */
    const row = (title) => `[...document.querySelectorAll('.set-row, .info-action')].find((r) => (r.querySelector('.set-title, .info-text')?.textContent ?? '') === ${js(title)})`;
    const clickRow = async (title) => {
      await waitFor(`Zeile „${title}“`, () => page.eval(`!!${row(title)}`));
      await page.eval(`(() => { const r = ${row(title)}; (r.querySelector('input') || r).click(); })()`);
    };
    const sub = (title) => page.eval(`${row(title)}?.querySelector('.set-sub, .info-sub')?.textContent ?? null`);
    const button = (scope, label) => page.eval(`(() => { const b = [...document.querySelectorAll(${js(`${scope} button`)})].find((x) => x.textContent.trim() === ${js(label)}); b?.click(); return !!b; })()`);
    const pick = async (label) => {
      await waitFor('Auswahl', () => page.eval("!!document.querySelector('.dialog .radio-list')"));
      await page.eval(`[...document.querySelectorAll('.dialog .radio-row')].find((r) => r.textContent === ${js(label)})?.querySelector('input').click()`);
      await button('.dialog', 'OK');
    };
    const settings = (p) => page.eval(`showSection('settings'); openSettingsPage(${js(p)})`);
    const asked = (t) => ai.asked.filter((a) => a.t === t);

    // ---- Einstellungen → KI-Assistent
    ai.change({ complete: false });
    await settings(null);
    await waitFor('Zeile KI-Assistent', async () => (await sub('KI-Assistent')) === 'Antwortet in Chats, die du auswählst');
    check('Einstellungen haben „KI-Assistent“ und „Abwesenheit“', (await sub('Abwesenheit')) === 'Keine Abwesenheit eingetragen');
    await clickRow('KI-Assistent');
    const locked = await waitFor('Seite ohne Server', () => page.eval(`(() => { const r = ${row('KI-Assistent verwenden')}; return r && { off: r.querySelector('input').disabled, sub: r.querySelector('.set-sub').textContent }; })()`));
    check('Ohne eingetragenen Server gesperrt, mit Hinweis aufs Handy', locked.off && /am Handy/.test(locked.sub) && /Erweitert > KI-Assistent/.test(await text('.settings-list')), js(locked));
    ai.change({ complete: true });
    await waitFor('entsperrt', () => page.eval(`${row('KI-Assistent verwenden')}?.querySelector('input').disabled === false`));
    await clickRow('KI-Assistent verwenden');
    await waitFor('eingeschaltet', () => ai.state.enabled && page.eval(`${row('KI-Assistent verwenden')}?.querySelector('input').checked`));
    check('Schalter geht ans Handy', asked('assistantSet').length === 1 && asked('assistantSet')[0].enabled === true && Object.keys(asked('assistantSet')[0]).length === 2, js(asked('assistantSet')));
    await clickRow('Modell');
    await pick('qwen3.6-27b');
    await waitFor('Modell gewählt', async () => (await sub('Modell')) === 'qwen3.6-27b');
    check('Modell aus der Liste des Servers', ai.state.model === 'qwen3.6-27b');
    ai.fail = 'Der Server lehnt das Token ab';
    await clickRow('Verbindung testen');
    check('Fehler des KI-Servers steht an der Zeile', !!(await waitFor('Fehler', async () => (await sub('Verbindung testen')) === 'Der Server lehnt das Token ab')));
    await clickRow('Eigene Anweisungen');
    await waitFor('Feld', () => page.eval("!!document.querySelector('.dialog textarea')"));
    await page.eval("document.querySelector('.dialog textarea').value = 'Duze alle. <b>Kurz</b>'");
    await button('.dialog', 'Speichern');
    await waitFor('Anweisungen', async () => (await sub('Eigene Anweisungen')) === 'Duze alle. <b>Kurz</b>');
    check('Anweisungen gespeichert, als Text und nicht als HTML', ai.state.instructions === 'Duze alle. <b>Kurz</b>');
    await clickRow('Nachdenken (Effort)');
    await pick('Sehr hoch');
    await waitFor('Stufe', () => ai.state.effort === 'xhigh');
    await clickRow('Sprachnachrichten in Text');
    await waitFor('Umwandeln an', () => ai.state.transcribe);
    await clickRow('Nachrichten vorlesen');
    await waitFor('Vorlesen an', () => ai.state.speak);
    await clickRow('Stimme');
    await pick('Emma');
    await waitFor('Stimme', async () => ai.state.voice === 'emma' && (await sub('Stimme')) === 'Emma');
    check('Nachdenken, Umwandeln, Vorlesen und Stimme eingestellt', true);
    await page.shot(shots, 'assistant-01-seite');
    await page.shot(shots, 'assistant-01-seite', true);

    // ---- Modus je Chat
    await page.eval("openChat('aa11')");
    await waitFor('Chat offen', () => page.eval("S.open === 'aa11' && !!document.querySelector('.voice[data-voice-id=a4]')"));
    check('Noch kein Banner', !(await visible('#assistant-bar')));
    await page.eval("openPanel('info')");
    await waitFor('Zeile in der Info', () => visible('#assistant-info'));
    check('Info zeigt „Aus“', (await text('#assistant-info .info-sub')) === 'Aus');
    await page.eval("document.getElementById('assistant-info').click()");
    await pick('Auf jede Nachricht');
    await waitFor('Banner', () => visible('#assistant-bar'));
    check('Banner und Zeile ziehen nach', (await text('#assistant-info .info-sub')) === 'Auf jede Nachricht' && (await text('#assistant-bar')) === 'Der KI-Assistent antwortet hier auf jede Nachricht');
    check('Seite listet den Chat', !!(await waitFor('Chat in der Liste', async () => (await sub('Lucas Brandt')) === 'Auf jede Nachricht')));
    await page.shot(shots, 'assistant-02-chat');
    await page.shot(shots, 'assistant-02-chat', true);
    await page.eval("openChat('g1')");
    await waitFor('Gruppe offen', () => page.eval("S.open === 'g1' && S.msgs.length > 0"));
    await page.eval("openPanel('info')");
    await waitFor('Zeile in der Gruppeninfo', () => visible('#assistant-info'));
    await page.eval("document.getElementById('assistant-info').click()");
    const options = await waitFor('Auswahl', () => page.eval("[...document.querySelectorAll('.dialog .radio-row')].map((r) => r.textContent)").then((o) => o.length && o));
    check('Gruppe: höchstens auf Zuruf', js(options) === js(['Aus', 'Nur auf Zuruf mit @ki']), js(options));
    await button('.dialog', 'Abbrechen');

    // ---- Sprachnachricht als Text
    await page.eval("openChat('aa11')");
    await waitFor('Chat offen', () => page.eval("S.open === 'aa11' && !!document.querySelector('.voice[data-voice-id=a4] .v-text button')"));
    const V = '.voice[data-voice-id=a4] .v-text';
    check('Knopf „In Text umwandeln“', (await text(V)) === 'In Text umwandeln');
    ai.fail = 'Server nicht erreichbar';
    await page.eval(`document.querySelector(${js(V)} + ' button').click()`);
    await waitFor('läuft', async () => (await text(V)) === 'Wird umgewandelt …');
    await waitFor('Fehlschlag', async () => /Server nicht erreichbar.*Noch einmal/.test(await text(V)));
    const long = Array.from({ length: 40 }, (_, i) => `Satz Nummer ${i + 1} der Sprachnachricht.`).join(' ');
    ai.texts.set('a4', long);
    await page.eval(`document.querySelector(${js(V)} + ' button').click()`);
    await waitFor('Text', async () => (await text(`${V} .v-text-body`)) === long);
    await waitFor('gekürzt', () => visible(`${V} button`));
    const cut = await page.eval(`document.querySelector(${js(`${V} .v-text-body`)}).offsetHeight`);
    await button(V, 'Mehr anzeigen');
    const full = await page.eval(`document.querySelector(${js(`${V} .v-text-body`)}).offsetHeight`);
    check('Text steht da, lang auf acht Zeilen gekürzt, „Mehr anzeigen“ zeigt alles', cut <= 8 * 19 + 1 && full > cut, `${cut} → ${full}`);
    await page.eval('renderMessages()');
    check('Übersteht das Neuzeichnen', (await text(`${V} .v-text-body`)) === long);
    await page.shot(shots, 'assistant-03-text');
    await page.shot(shots, 'assistant-03-text', true);

    // ---- Vorlesen
    const menu = (id) => page.eval(`openMessageMenu(msgById(${js(id)}), document.querySelector('.msg[data-id=${id}] .bubble')); [...document.querySelectorAll('.menu button')].map((b) => b.textContent.trim())`);
    const parts = (id) => asked('speak').filter((a) => a.message === id).map((a) => a.part);
    check('Menü einer Nachricht hat „Vorlesen“', (await menu('a2')).includes('Vorlesen'));
    await button('.menu', 'Vorlesen');
    await waitFor('Leiste', async () => (await visible('#speak-bar')) && /Wird vorgelesen/.test(await text('#speak-bar')), 10000);
    await page.shot(shots, 'assistant-04-vorlesen');
    await waitFor('fertig vorgelesen', async () => !(await visible('#speak-bar')), 15000);
    check('Beide Stücke gesprochen, danach ist die Leiste weg', [...new Set(parts('a2'))].join() === '0,1', parts('a2').join());
    check('Kein Ton bleibt im Speicher', (await page.eval('window.__blobs.size')) === 0);
    await menu('a2');
    await button('.menu', 'Vorlesen');
    await waitFor('läuft wieder', async () => /Wird vorgelesen/.test((await text('#speak-bar')) || ''), 10000);
    await page.eval("document.querySelector('#speak-bar button').click()");
    check('„Vorlesen beenden“ hört sofort auf', !(await visible('#speak-bar')) && (await page.eval('window.__blobs.size')) === 0);
    await menu('a1');
    await button('.menu', 'Vorlesen');
    await page.eval("openChat('g1')");
    await sleep(1200);
    check('Chat verlassen beendet es', !(await visible('#speak-bar')) && (await page.eval('window.__blobs.size')) === 0);
    await waitFor('Gruppe offen', () => page.eval("S.open === 'g1' && !!document.querySelector('.msg[data-id=m2]')"));
    ai.fail = 'Der Server ist gerade ausgelastet';
    await menu('m2');
    await button('.menu', 'Vorlesen');
    await waitFor('Fehler', async () => /ausgelastet/.test((await text('#speak-bar')) || ''));
    check('Fehler steht in der Leiste, bis man sie schließt', await visible('#speak-bar.failed'));
    await page.eval("document.querySelector('#speak-bar button').click()");
    ai.change({ speak: false });
    await waitFor('Vorlesen aus', async () => !(await menu('m2')).includes('Vorlesen'));
    await page.eval('closeFloating()');
    check('Ausgeschaltet: kein „Vorlesen“ im Menü', true);

    // ---- Abwesenheit
    await settings('away');
    const field = (key) => `[data-away=${key}]`;
    await waitFor('Felder', () => visible(field('until')));
    const fill = (key, value) => page.eval(`(() => { const e = document.querySelector(${js(field(key))}); e.value = ${js(value)}; e.dispatchEvent(new Event('input', { bubbles: true })); })()`);
    const save = () => page.eval("(() => { const b = document.querySelector('.settings-list .proxy-save'); return { off: b.disabled, label: b.textContent }; })()");
    check('Ohne Ende nicht einzutragen', (await save()).off);
    const day = (n) => { const d = new Date(Date.now() + n * 86400_000); d.setHours(9, 30, 0, 0); return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}T09:30`; };
    await fill('from', day(5));
    await fill('until', day(3));
    check('Ende vor Beginn: Hinweis, gesperrt', (await save()).off && /Ende muss nach dem Beginn/.test(await text('.settings-list')));
    await fill('from', '');
    await fill('text', 'Im Urlaub <b>ohne</b> Netz');
    check('Vorschau wie bei den Kontakten', /ist abwesend: .* – /.test(await text('.away-preview')) && (await text('.away-preview .away-text')) === 'Im Urlaub <b>ohne</b> Netz');
    await page.shot(shots, 'assistant-05-abwesenheit');
    await page.shot(shots, 'assistant-05-abwesenheit', true);
    await button('.settings-list', 'Eintragen');
    await waitFor('eingetragen', async () => ai.away && /^Du bist als abwesend/.test(await page.eval("document.querySelector('.set-info .set-title')?.textContent")));
    check('Ab sofort: den Beginn setzt das Handy', !('from' in asked('awaySet').at(-1)) && ai.away.text === 'Im Urlaub <b>ohne</b> Netz', js(asked('awaySet').at(-1)));
    check('Unverändert: nichts zu übernehmen', (await save()).off && (await save()).label === 'Änderung übernehmen');
    await button('.settings-list', 'Abwesenheit beenden');
    await waitFor('beendet', async () => ai.away === null && (await page.eval("document.querySelector('.set-info .set-title')?.textContent")) === 'Keine Abwesenheit eingetragen');
    check('Beendet', true);

    // ---- älteres Handy
    ai.state.enabled = false;
    phone.close();
    await waitFor('getrennt', () => page.eval('S.app?.connected === false'), 15000);
    phone = await connect(68, null);
    await waitFor('verbunden mit Stufe 68', () => page.eval('S.app?.connected === true && S.app?.phoneApi === 68'), 15000);
    await settings(null);
    await page.eval("openChat('aa11')");
    await waitFor('Chat offen', () => page.eval("S.open === 'aa11' && !!document.querySelector('.voice[data-voice-id=a4]')"));
    check('Handy der Stufe 68: keine Zeilen in den Einstellungen', !(await page.eval(`!!${row('KI-Assistent')} || !!${row('Abwesenheit')}`)));
    // Die Chatliste des neuen Handys kommt erst auf Nachfrage (sessionpush.js).
    check('… und kein Banner', await waitFor('Banner weg', async () => !(await visible('#assistant-bar'))));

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
