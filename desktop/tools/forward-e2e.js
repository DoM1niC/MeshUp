'use strict';

/**
 * Ende-zu-Ende-Test „Weiterleiten an …“ am Computer mit Kontakten ohne Chat (Stufe 15), ohne echtes Handy. Startet
 * MeshUp unsichtbar und koppelt ein simuliertes Handy (phone-sim.js), das „forwardTargets“ wie DesktopApi beantwortet:
 * Zuletzt (die Chats, darunter ein WhatsApp-Chat), Kontakte (MeshUp-Kontakt ohne Chat) und „Über WhatsApp“ (Kontakte im
 * Netz ohne Chat, Favorit oben) – beim ersten Mal kommt die Kontaktliste des Netzes noch. Geprüft wird über das
 * DevTools-Protokoll:
 *
 *  - Abschnitte und Zeilen wie in der App, „Kontakte werden geladen …“ und danach die Kontakte des Netzes,
 *  - die Suche fragt das Handy (Name bzw. Nummer, „0170 333“ findet Carl), die Auswahl bleibt dabei erhalten,
 *  - „forward“ schickt `targets` (nicht `chats`), der Knopf dreht, solange das Handy Chats anlegt; danach der Hinweis
 *    „Chat mit Emil … nicht möglich: WhatsApp-Bridge antwortet nicht“ und „An 2 Chats weitergeleitet“,
 *  - „Neuer Chat“ mit Kontakten im Netz (Stufe 17, „startTarget“): Liste „Über WhatsApp“, Chat öffnen bzw. Grund der Bridge,
 *    bei Stufe 16 gesperrt,
 *  - ältere Handys (Stufe 14) bzw. ein Handy, das „forwardTargets“ ablehnt: wie bisher nur die Chats, `forward` mit `chats`.
 *
 *   node tools/forward-e2e.js --dir <absoluter Datenordner> [--port 47547] [--debug-port 9405] [--shots <Ordner>]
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

const WA_CHAT = { id: 'x:ac8bed5d:anna', title: 'Anna Beispiel', group: false, network: 'whatsapp', netLabel: 'WhatsApp', netKind: 'dm', peerKey: null, avatarId: null, lastText: 'Bis bald', lastKind: 0, lastOutgoing: false, lastStatus: 3, lastTime: Date.now() - 120000, unread: 0, muted: false, pinned: false, favorite: false, online: false, status: null, typing: false };
const DORA = { id: 'dd'.repeat(32), title: 'Dora Muster', subtitle: 'Bin im Urlaub', avatarId: null, group: false, broadcast: false, netLabel: null, favorite: false, newChat: true };
const NET = [
  { id: 'x:ac8bed5d:whatsapp:lid-7', title: 'Yvonne Favorit', subtitle: '+49 170 7778888', phones: ['+491707778888'], favorite: true },
  { id: 'x:ac8bed5d:whatsapp:lid-3', title: 'Carl Kontakt', subtitle: '+49 170 3334444', phones: ['+491703334444'], favorite: false },
  { id: 'x:ac8bed5d:whatsapp:lid-5', title: 'Emil Ohnenetz', subtitle: '+49 170 5556666', phones: ['+491705556666'], favorite: false },
].map((p) => ({ avatarId: null, group: false, broadcast: false, netLabel: 'WhatsApp', newChat: true, ...p }));

/** Wie ChatTargets.phoneMatches auf dem Handy: nur Ziffern, führende Nullen egal, mindestens drei. */
function phoneMatches(query, phones) {
  if (!phones?.length || /\p{L}/u.test(query)) return false;
  const digits = query.replace(/\D/g, '').replace(/^0+/, '');
  return digits.length >= 3 && phones.some((p) => p.replace(/\D/g, '').includes(digits));
}

/** Antwort auf „forwardTargets“ wie DesktopApi (Stufe 15); [netReady] = die Kontaktliste des Netzes ist schon da. */
function forwardTargets(chats, query, netReady) {
  const q = query.trim().toLowerCase();
  const hit = (tg) => !q || tg.title.toLowerCase().includes(q) || phoneMatches(q, tg.phones);
  const recent = chats
    .filter((c) => !c.group || c.active !== false)
    .map((c) => ({ id: c.id, title: c.title, subtitle: null, avatarId: c.avatarId, group: !!c.group, broadcast: !!c.broadcast, netLabel: c.netLabel || null, favorite: false, newChat: false }));
  const sections = [
    { section: 'recent', network: null, targets: recent.filter(hit) },
    { section: 'contacts', network: null, targets: [DORA].filter(hit) },
    ...(netReady ? [{ section: 'network', network: 'WhatsApp', targets: NET.filter(hit).map(({ phones, ...t }) => t) }] : []),
  ].filter((s) => s.targets.length);
  return { sections, loading: netReady ? null : 'WhatsApp' };
}

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-forward-e2e-'));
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
    let asked = 0;
    let refuseTargets = false;
    let chats = [];
    const handler = async (req) => {
      rpcs.push(req);
      if (req.t === 'forwardTargets') {
        if (refuseTargets) throw Object.assign(new Error('Unbekannte Anfrage'), { code: 'UNKNOWN_REQUEST' });
        asked++;
        // Beim ersten Mal lädt das Handy die Kontaktliste des Netzes noch.
        return forwardTargets(chats, req.query || '', asked > 1);
      }
      // Stufe 17: „Neuer Chat“ mit einem Kontakt im Netz – Emil scheitert an der Bridge, die anderen bekommen ihren Chat.
      if (req.t === 'startTarget') {
        await sleep(300);
        if (req.target === NET[2].id) throw Object.assign(new Error('Diese Nummer ist nicht im Netz'), { code: 'START_FAILED' });
        return { chat: `x:ac8bed5d:dm:${req.target.split(':').pop()}` };
      }
      if (req.t === 'open' && /^x:/.test(req.chat)) return { chat: req.chat, messages: [], scheduled: [], exactAlarms: true, canPin: false, pins: [] };
      if (req.t === 'forward') {
        // Chats anlegen dauert (create_dm über die Bridge) – solange dreht der Knopf.
        await sleep(1200);
        if (req.targets) {
          const failed = req.targets.includes(NET[2].id) ? [{ title: NET[2].title, reason: 'WhatsApp-Bridge antwortet nicht' }] : [];
          const n = req.targets.length - failed.length;
          return { sent: n, skipped: 0, reason: null, chats: n, failed };
        }
        return { sent: req.chats.length, skipped: 0, reason: null };
      }
      const r = await demo(req);
      if (req.t === 'chats') {
        chats = [WA_CHAT, ...r.chats];
        return { chats };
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
      features: { calls: 1, api: 17, appVersion: '0.1.sim' },
    });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: 'light' }] });
    await page.send('Emulation.setFocusEmulationEnabled', { enabled: true });
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1100, height: 900, deviceScaleFactor: 1, mobile: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true && S.app?.phoneApi === 17'), 15000);
    await waitFor('Chatliste', () => page.eval("document.querySelectorAll('#chat-list .chat-row').length > 3"));

    const rows = () => page.eval("[...document.querySelectorAll('.dialog.pick .pick-list > *')].map((el) => el.classList.contains('pick-section') ? '# ' + el.textContent : el.classList.contains('pick-row') ? [el.querySelector('.pick-title')?.firstChild?.textContent, el.querySelector('.pick-title small')?.textContent || '', el.querySelector('.net-badge')?.textContent || '', el.querySelector('input').checked] : el.textContent)");
    const pick = (title) => page.eval(`(() => { const r = [...document.querySelectorAll('.dialog.pick .pick-row')].find((el) => el.querySelector('.pick-title')?.firstChild?.textContent === ${JSON.stringify(title)}); r.querySelector('input').click(); return true; })()`);
    const searchFor = (text) => page.eval(`(() => { const i = document.querySelector('.dialog.pick input[type=search]'); i.value = ${JSON.stringify(text)}; i.dispatchEvent(new Event('input')); })()`);

    // ------------------------------------------------------------ Stufe 15: Auswahl vom Handy
    await page.eval("forwardDialog([{ id: 'm1' }])");
    await waitFor('Auswahl vom Handy', () => page.eval("document.querySelectorAll('.dialog.pick .pick-row').length > 3"));
    let list = await rows();
    check('Abschnitte wie in der App: Zuletzt, Kontakte', list.includes('# Zuletzt') && list.includes('# Kontakte') && list.indexOf('# Zuletzt') < list.indexOf('# Kontakte'), JSON.stringify(list.filter((r) => typeof r === 'string')));
    check('Kontaktliste des Netzes kommt noch: „Über WhatsApp“ mit „Kontakte werden geladen …“', list.includes('# Über WhatsApp') && list.some((r) => typeof r === 'string' && r.includes('Kontakte werden geladen')));
    const anna = list.find((r) => Array.isArray(r) && r[0] === 'Anna Beispiel');
    check('WhatsApp-Chat unter „Zuletzt“ mit Plakette', anna?.[2].includes('WhatsApp'), JSON.stringify(anna));
    const dora = list.find((r) => Array.isArray(r) && r[0] === 'Dora Muster');
    check('MeshUp-Kontakt ohne Chat unter „Kontakte“ (mit Info)', dora?.[1] === 'Bin im Urlaub', JSON.stringify(dora));
    await page.shot(shots, 'forward-01-kontakte-laden');

    await waitFor('Kontakte des Netzes da', () => page.eval("[...document.querySelectorAll('.dialog.pick .pick-title')].some((el) => el.textContent.includes('Carl Kontakt'))"), 6000);
    list = await rows();
    const net = list.slice(list.indexOf('# Über WhatsApp') + 1).filter(Array.isArray);
    check('„Über WhatsApp“: Favorit oben, dann alphabetisch', net.map((r) => r[0]).join('|') === 'Yvonne Favorit|Carl Kontakt|Emil Ohnenetz', net.map((r) => r[0]).join('|'));
    check('… mit Nummer, ohne Plakette (die Überschrift sagt es)', net.every((r) => r[1].startsWith('+49') && !r[2]), JSON.stringify(net));
    check('„Kontakte werden geladen …“ ist weg', !list.some((r) => typeof r === 'string' && r.includes('Kontakte werden geladen')));
    check('Das Handy wurde noch einmal gefragt', asked >= 2, String(asked));
    await page.shot(shots, 'forward-02-ueber-whatsapp');
    await page.shot(shots, 'forward-02-ueber-whatsapp', true);

    // Auswahl, dann suchen: Die Suche läuft auf dem Handy (auch nach der Nummer), die Auswahl bleibt.
    await pick('Dora Muster');
    await pick('Emil Ohnenetz');
    const before = rpcs.filter((r) => r.t === 'forwardTargets').length;
    await searchFor('0170 333');
    await waitFor('Suche beim Handy', () => rpcs.some((r) => r.t === 'forwardTargets' && r.query === '0170 333'));
    await waitFor('nur Carl', async () => (await rows()).filter(Array.isArray).map((r) => r[0]).join('|') === 'Carl Kontakt');
    check('Suche nach der Nummer fragt das Handy einmal (entprellt)', rpcs.filter((r) => r.t === 'forwardTargets').length - before === 1, String(rpcs.filter((r) => r.t === 'forwardTargets').length - before));
    await pick('Carl Kontakt');
    const names = await page.eval("document.querySelector('.dialog.pick .pick-names').textContent");
    check('Auswahl bleibt beim Suchen erhalten', names === 'Dora Muster, Emil Ohnenetz, Carl Kontakt', names);
    await page.shot(shots, 'forward-03-suche-nummer');
    await searchFor('');
    await waitFor('alles wieder da', async () => (await rows()).filter(Array.isArray).length > 5);
    list = await rows();
    check('Nach der Suche: gewählte Zeilen abgehakt', ['Dora Muster', 'Emil Ohnenetz', 'Carl Kontakt'].every((n) => list.find((r) => Array.isArray(r) && r[0] === n)?.[3] === true));

    // Weiterleiten: targets statt chats; der Knopf dreht, bis das Handy die Chats angelegt hat.
    await page.eval("document.querySelector('.dialog.pick .send').click()");
    const fwd = await waitFor('forward ans Handy', () => rpcs.find((r) => r.t === 'forward'));
    check('„forward“ mit targets (Auswahlreihenfolge), ohne chats', JSON.stringify(fwd.targets) === JSON.stringify([DORA.id, NET[2].id, NET[1].id]) && !fwd.chats && fwd.messages[0] === 'm1', JSON.stringify(fwd));
    const busy = await page.eval("(() => { const b = document.querySelector('.dialog.pick .send'); return !!b && b.classList.contains('busy') && b.disabled; })()");
    check('Knopf dreht, Dialog bleibt offen, solange Chats angelegt werden', busy);
    await page.shot(shots, 'forward-04-legt-chats-an');
    await waitFor('Dialog zu', () => page.eval("!document.querySelector('.dialog.pick')"), 6000);
    const toastText = await waitFor('Hinweis', () => page.eval("document.getElementById('toast')?.textContent"));
    check(
      'Hinweis: Emil ging nicht (Bridge antwortet nicht), an 2 Chats weitergeleitet',
      toastText.includes('Chat mit Emil Ohnenetz nicht möglich: WhatsApp-Bridge antwortet nicht') && toastText.includes('An 2 Chats weitergeleitet'),
      toastText,
    );
    await page.shot(shots, 'forward-05-hinweis');

    // ------------------------------------------------------------ Neuer Chat mit Kontakten im Netz (Stufe 17)
    // Mit Netzen schwebt unten die Leiste: „MeshUp“ zuerst gewählt, der Chip „WhatsApp“ zeigt die Kontakte im Netz.
    const whatsappChip = "[...document.querySelectorAll('#net-filter .net-chip')].find((b) => b.textContent === 'WhatsApp')";
    await page.eval("S.app.phoneApi = 17; showContacts()");
    await waitFor('Leiste mit „WhatsApp“', () => page.eval(`!!${whatsappChip} && !document.getElementById('net-filter').hidden`), 6000);
    const meshFirst = await page.eval("document.querySelector('#net-filter .net-chip[aria-pressed=\"true\"]')?.textContent");
    check('Neuer Chat: Leiste mit „MeshUp“ (gewählt) und „WhatsApp“', meshFirst === 'MeshUp', String(meshFirst));
    await page.eval(`${whatsappChip}.click()`);
    await waitFor('Kontakte im Netz', () => page.eval(`document.querySelectorAll('#contact-list .chat-row').length >= ${NET.length}`), 6000);
    const netRows = await page.eval("[...document.querySelectorAll('#contact-list .chat-row .title')].map((t) => t.textContent)");
    check('Chip „WhatsApp“: die Kontakte im Netz', NET.every((n) => netRows.includes(n.title)), netRows.join(' | '));
    await page.shot(shots, 'neuer-chat-whatsapp');
    await page.eval(`[...document.querySelectorAll('#contact-list .chat-row')].find((r) => r.textContent.includes(${JSON.stringify(NET[1].title)})).click()`);
    const started = await waitFor('startTarget ans Handy', () => rpcs.find((r) => r.t === 'startTarget'));
    check('Klick auf Carl: „startTarget“ mit seiner ID aus der Auswahl', started.target === NET[1].id, JSON.stringify(started));
    await waitFor('Chat offen', () => page.eval("S.open === 'x:ac8bed5d:dm:lid-3' && S.sideMode === 'chats'"), 4000);
    check('… danach ist sein Chat offen, die Seitenleiste zurück bei den Chats', true);
    await page.eval("closeChat(); showContacts()");
    await waitFor('Leiste mit „WhatsApp“', () => page.eval(`!!${whatsappChip}`), 6000);
    await page.eval(`${whatsappChip}.click()`);
    await waitFor('Kontakte im Netz', () => page.eval(`document.querySelectorAll('#contact-list .chat-row').length >= ${NET.length}`), 6000);
    await page.eval(`[...document.querySelectorAll('#contact-list .chat-row')].find((r) => r.textContent.includes(${JSON.stringify(NET[2].title)})).click()`);
    const failToast = await waitFor('Hinweis', () => page.eval("document.getElementById('toast')?.textContent?.includes('nicht im Netz') && document.getElementById('toast').textContent"), 4000);
    check('Emil: Grund der Bridge als Hinweis, „Neuer Chat“ bleibt offen', !!failToast && (await page.eval("S.sideMode === 'contacts' && !document.querySelector('#contact-list .chat-row.busy')")), String(failToast));
    await page.eval("S.app.phoneApi = 16; renderContactRows()");
    const startsBefore = rpcs.filter((r) => r.t === 'startTarget').length;
    const locked = await page.eval(`(() => { const r = [...document.querySelectorAll('#contact-list .chat-row')].find((x) => x.textContent.includes(${JSON.stringify(NET[0].title)})); r.click(); return r.classList.contains('locked') && /aktualisieren|Update|neuer/i.test(r.title); })()`);
    await sleep(300);
    check('Stufe 16: Kontakte im Netz ohne Chat gesperrt (mit Hinweis), kein „startTarget“', locked && rpcs.filter((r) => r.t === 'startTarget').length === startsBefore);
    await page.eval("S.app.phoneApi = 15; S.sideMode = 'chats'; renderSidebar()");

    // ------------------------------------------------------------ Ältere Handys: nur Chats
    await page.eval('S.app.phoneApi = 14');
    const askedBefore = rpcs.filter((r) => r.t === 'forwardTargets').length;
    await page.eval("forwardDialog([{ id: 'm2' }])");
    await waitFor('Chats im Dialog', () => page.eval("document.querySelectorAll('.dialog.pick .pick-row').length > 3"));
    list = await rows();
    check('Stufe 14: keine Abschnitte, keine Kontakte ohne Chat', !list.some((r) => typeof r === 'string') && !list.some((r) => Array.isArray(r) && (r[0] === 'Dora Muster' || r[0] === 'Carl Kontakt')), `${list.length} Zeilen`);
    check('Stufe 14: das Handy wird nicht nach der Auswahl gefragt', rpcs.filter((r) => r.t === 'forwardTargets').length === askedBefore);
    await pick('Anna Beispiel');
    await page.eval("document.querySelector('.dialog.pick .send').click()");
    const old = await waitFor('forward mit chats', () => rpcs.find((r) => r.t === 'forward' && r.messages[0] === 'm2'));
    check('Stufe 14: „forward“ mit chats wie bisher', JSON.stringify(old.chats) === JSON.stringify([WA_CHAT.id]) && !old.targets, JSON.stringify(old));
    await waitFor('Dialog zu', () => page.eval("!document.querySelector('.dialog.pick')"));

    // Handy meldet Stufe 15, kennt „forwardTargets“ aber nicht: ebenfalls die Chats.
    await page.eval('S.app.phoneApi = 15');
    refuseTargets = true;
    await page.eval("forwardDialog([{ id: 'm3' }])");
    await waitFor('Rückfall auf Chats', async () => {
      const r = await rows();
      return r.length > 3 && r.every(Array.isArray);
    });
    check('Abgelehnte Anfrage: Rückfall auf die Chats', (await rows()).some((r) => Array.isArray(r) && r[0] === 'Anna Beispiel'));
    await page.eval("document.querySelector('.dialog.pick')?.closest('.overlay')?.remove()");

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
