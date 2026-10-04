'use strict';

/**
 * Ende-zu-Ende-Test für Standort, Umfragen und Karten in Netz-Chats am Computer (Stufe 12, P7) ohne echtes Handy.
 * Startet MeshUp unsichtbar und koppelt ein simuliertes Handy (phone-sim.js) mit einem zusätzlichen WhatsApp-Chat
 * „Anna Beispiel“: Standort aus dem Fehlerbericht (nur Koordinaten), Ort mit Name und Anschrift, Beginn eines
 * Live-Standorts im Netz, Umfrage mit Stimmen, Kontakt- und Terminkarte. Geprüft wird über das DevTools-Protokoll:
 *
 *  - Standortblasen: „Standort“ mit Koordinaten, „Zwinger“ mit Anschrift, „Live-Standort (in WhatsApp)“ mit Hinweis,
 *  - Umfrage und Karten erscheinen wie in anderen Chats,
 *  - „Umfrage“ im Anhang-Menü (Stufe 12, mit älterer App gesperrt), das Formular ohne „Endet“; Senden schickt kein endsAt,
 *  - „Weiterleiten an …“: der WhatsApp-Chat mit der Plakette „über WhatsApp“, MeshUp-Chats ohne.
 *
 *   node tools/netrich-e2e.js --dir <absoluter Datenordner> [--port 47546] [--debug-port 9404] [--shots <Ordner>]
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

/** Der WhatsApp-Chat, wie DesktopApi ihn mit Stufe 12 liefert. */
function netChat(now) {
  const min = 60000;
  const msg = (id, o) => ({ id, outgoing: false, sender: 'Anna Beispiel', senderKey: 'x:ac8bed5d:whatsapp:anna', kind: 0, text: '', time: now - 10 * min, status: 3, deleted: false, forwarded: false, system: false, image: null, voice: null, file: null, link: null, location: null, reply: null, reactions: [], ...o });
  const loc = (lat, lon, extra = {}) => ({ lat, lon, accuracy: 0, live: false, until: 0, updated: now - 9 * min, inNetwork: false, ...extra });
  const anna = { key: 'x:ac8bed5d:whatsapp:anna', name: 'Anna Beispiel', avatarId: null, mine: false };
  const me = { key: 'ab'.repeat(32), name: 'Anna', avatarId: null, mine: true };
  return {
    chat: { id: 'x:ac8bed5d:anna', title: 'Anna Beispiel', group: false, network: 'whatsapp', netLabel: 'WhatsApp', netKind: 'dm', peerKey: null, avatarId: null, lastText: '📍 Standort', lastKind: 6, lastOutgoing: false, lastStatus: 3, lastTime: now - 2 * min, unread: 0, muted: false, pinned: true, favorite: false, online: false, status: null, typing: false },
    messages: [
      msg('n1', { kind: 6, location: loc(50.95265, 13.96065), time: now - 9 * min }),
      msg('n2', { kind: 6, text: 'Zwinger\nSophienstraße, 01067 Dresden', location: loc(51.052926, 13.733923), time: now - 8 * min }),
      msg('n3', { kind: 6, text: 'Bin auf dem Weg zu dir', location: loc(51.0504, 13.7373, { accuracy: 12, inNetwork: true }), time: now - 7 * min }),
      msg('n4', { kind: 7, text: 'Wann gehen wir wandern?', time: now - 6 * min, poll: { multiple: true, voters: 2, endsAt: null, closedAt: null, canClose: false, options: [
        { text: 'Freitag', count: 0, mine: false, recent: [] },
        { text: 'Samstag', count: 1, mine: false, recent: [anna] },
        { text: 'Sonntag', count: 1, mine: true, recent: [me] },
      ] } }),
      msg('n5', { kind: 9, text: 'Erika Mustermann', time: now - 5 * min, card: { type: 'contact', file: false, contacts: [{ name: 'Erika Mustermann', org: 'Beispiel GmbH', title: null, phones: [{ value: '+49 170 1234567', label: 'Mobil' }], emails: [], addresses: [], urls: [], birthday: null, note: null, photo: null }] } }),
      msg('n6', { kind: 10, text: 'Grillabend im Garten', time: now - 4 * min, card: { type: 'event', file: false, event: { title: 'Grillabend im Garten', allDay: false, start: now + 3 * 86400000, end: now + 3 * 86400000 + 3 * 3600000, startDate: null, endDate: null, zone: 'Z', location: 'Gartenweg 3, Dresden', description: 'Bitte Salat oder Würstchen mitbringen.', url: null, repeat: null } } }),
    ],
  };
}

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-netrich-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47546));
  const debugPort = Number(arg('debug-port', 9404));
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
    const net = netChat(Date.now());
    const rpcs = [];
    const handler = async (req) => {
      rpcs.push(req);
      if (req.t === 'open' && req.chat === net.chat.id) return { chat: req.chat, messages: net.messages };
      if (req.t === 'more' && req.chat === net.chat.id) return { chat: req.chat, messages: [] };
      if (req.t === 'poll' && req.chat === net.chat.id) return { messageId: `np${Date.now()}` };
      const r = await demo(req);
      if (req.t === 'chats') return { chats: [net.chat, ...r.chats] };
      return r;
    };
    phone = await connectPhone({
      address: `127.0.0.1:${port}`,
      desktopKey: link.key,
      identity: KeyPair.generate(),
      secret: link.secret,
      name: 'Simuliertes Handy',
      handler,
      features: { calls: 1, api: 12, appVersion: '0.1.sim' },
    });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1100, height: 900, deviceScaleFactor: 1, mobile: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true'), 15000);
    await page.eval(`openChat('${net.chat.id}')`);
    await waitFor('Netz-Chat offen', () => page.eval("!!document.querySelector('.msg[data-id=\"n3\"] .location')"));

    const title = (id) => page.eval(`document.querySelector('.msg[data-id="${id}"] .location .loc-title')?.textContent || ''`);
    const sub = (id) => page.eval(`document.querySelector('.msg[data-id="${id}"] .location .loc-sub')?.textContent || ''`);
    check('Standort aus dem Fehlerbericht: Karte mit „Standort“ und Koordinaten', (await title('n1')) === 'Standort' && (await sub('n1')) === '50.95265, 13.96065', `${await title('n1')} / ${await sub('n1')}`);
    check('Ort mit Name und Anschrift', (await title('n2')) === 'Zwinger' && (await sub('n2')) === 'Sophienstraße, 01067 Dresden', `${await title('n2')} / ${await sub('n2')}`);
    check('Live-Standort im Netz: Titel mit dem Netz, Hinweis und Beschriftung', (await title('n3')) === 'Live-Standort (in WhatsApp)' && (await sub('n3')).includes('nur WhatsApp auf dem Handy') && (await sub('n3')).includes('Bin auf dem Weg zu dir'), `${await title('n3')} / ${await sub('n3')}`);
    check('Umfrage im Netz-Chat', await page.eval("!!document.querySelector('.msg[data-id=\"n4\"] .poll')"));
    check('Kontakt- und Terminkarte', await page.eval("!!document.querySelector('.msg[data-id=\"n5\"] .card, .msg[data-id=\"n5\"] [class*=card]') && !!document.querySelector('.msg[data-id=\"n6\"] [class*=card]')"));
    await waitFor('Karten geladen', () => page.eval("document.querySelectorAll('.location .map.has-image').length >= 1"), 15000).catch(() => {});
    await page.eval("document.querySelector('.msg[data-id=\"n1\"]').scrollIntoView({ block: 'start' })");
    await page.shot(shots, 'p7a-desktop-01-standorte');
    await page.eval("document.querySelector('.msg[data-id=\"n6\"]').scrollIntoView({ block: 'end' })");
    await page.shot(shots, 'p7a-desktop-02-umfrage-karten');
    await page.shot(shots, 'p7a-desktop-02-umfrage-karten', true);

    // Anhang-Menü: Umfrage ab Stufe 12, Formular ohne „Endet“.
    await page.eval("openAttachMenu(document.getElementById('compose-action') || document.body)");
    const pollItem = () => page.eval("[...document.querySelectorAll('.attach-menu:not(.leaving) button')].find((b) => b.textContent.includes('Umfrage'))?.disabled");
    check('„Umfrage“ im Anhang-Menü des Netz-Chats (Stufe 12)', (await pollItem()) === false, String(await pollItem()));
    await page.eval('closeFloating()');
    await page.eval('pollDialog()');
    await waitFor('Formular offen', () => page.eval("!!document.querySelector('.poll-dialog')"));
    check('Formular im Netz-Chat ohne „Endet“', await page.eval("!document.querySelector('.poll-dialog .poll-ends-select')"));
    await page.shot(shots, 'p7a-desktop-03-umfrage-ohne-laufzeit');
    await page.send('Input.insertText', { text: 'Pizza oder Pasta?' });
    await page.eval(`(() => { const f = [...document.querySelectorAll('.poll-dialog .poll-field input, .poll-dialog .poll-fields input')]; f[0].value = 'Pizza'; f[0].dispatchEvent(new Event('input', { bubbles: true })); return f.length; })()`);
    await page.eval(`(() => { const f = [...document.querySelectorAll('.poll-dialog .poll-field input, .poll-dialog .poll-fields input')]; f[1].value = 'Pasta'; f[1].dispatchEvent(new Event('input', { bubbles: true })); return f.length; })()`);
    await waitFor('Senden aktiv', () => page.eval("document.querySelector('.poll-dialog .poll-send')?.disabled === false"));
    await page.eval("document.querySelector('.poll-dialog .poll-send').click()");
    const sent = await waitFor('poll an das Handy', () => rpcs.find((r) => r.t === 'poll' && r.chat === net.chat.id));
    check('Umfrage geht ans Handy, ohne endsAt', sent.question === 'Pizza oder Pasta?' && !sent.endsAt && sent.options.join('|') === 'Pizza|Pasta', JSON.stringify(sent));

    // Ältere App (Stufe 11): Umfrage im Netz-Chat gesperrt.
    await page.eval('S.app.phoneApi = 11');
    await page.eval("openAttachMenu(document.getElementById('compose-action') || document.body)");
    check('Ältere Handy-App: „Umfrage“ im Netz-Chat gesperrt', (await pollItem()) === true, String(await pollItem()));
    await page.eval('closeFloating()');
    await page.eval('S.app.phoneApi = 12');

    // Weiterleiten-Dialog: Netz-Chats mit der Plakette wie in der Chatliste, MeshUp-Chats ohne.
    await page.eval("forwardDialog([{ id: 'n1' }])");
    await waitFor('Weiterleiten-Dialog offen', () => page.eval("document.querySelectorAll('.dialog.pick .pick-row').length > 1"));
    const rows = await page.eval("[...document.querySelectorAll('.dialog.pick .pick-row')].map((r) => [r.querySelector('.pick-title')?.textContent, r.querySelector('.net-badge')?.textContent || ''])");
    const annaRow = rows.find(([t]) => t === 'Anna Beispiel');
    check('Weiterleiten: WhatsApp-Chat mit Plakette „über WhatsApp“', annaRow?.[1].includes('WhatsApp'), JSON.stringify(annaRow));
    check('Weiterleiten: MeshUp-Chats ohne Plakette', rows.length > 1 && rows.filter(([t]) => t !== 'Anna Beispiel').every(([, b]) => !b), `${rows.length} Zeilen`);
    await page.shot(shots, 'share-net-desktop-weiterleiten');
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
