'use strict';

/**
 * Ende-zu-Ende-Test der Nachrichteninfo am Computer ohne echtes Handy: Grund für noch nicht zugestellte Nachrichten
 * und Zustellweg. Startet MeshUp unsichtbar und koppelt ein simuliertes Handy (Beispieldaten aus phone-sim.js), das
 * im Chat „Lucas Brandt“ eine noch nicht zugestellte Nachricht hat. Geprüft wird über das DevTools-Protokoll:
 *
 *  - die Uhr an der Blase hat einen Hinweis und öffnet beim Klick die Nachrichteninfo rechts,
 *  - dort steht der Grund in der Sprache des Computers samt „seit … · läuft … ab“ und der Erklärung,
 *  - zugestellte Nachrichten zeigen den Weg mit Symbol („über WLAN“, weitergereicht mit Stationen),
 *  - eine Rundnachricht zeigt beides je Empfänger,
 *  - ein älteres Handy (ohne „pending“ und „route“) bekommt die bisherige Anzeige, ohne Fehler,
 *  - ein unbekannter Grund (neueres Handy) erscheint mit dem Text des Handys,
 *  - Netz-Chats (über eine Bridge, „net“ in der Antwort): Plakette „über WhatsApp“, im Einzelchat nur gemeldete Stände
 *    („Gelesen“, „Zugestellt“, „Gesendet“) bzw. „Gesendet“ mit Hinweis, bei Sprachnachrichten der Hinweis, dass
 *    „Abgespielt“ nicht gemeldet wird, „Wird gesendet …“; in der Gruppe „Gelesen von“ je Mitglied (neueste zuerst) ohne
 *    „Zugestellt an“, mit Hinweis; ein älteres Handy ohne „net“: „Gesendet“ und der Hinweis aufs Update.
 *
 *   node tools/msginfo-e2e.js --dir <absoluter Datenordner> [--port 47575] [--debug-port 9433] [--keep] [--shots <Ordner>]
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
const MIN = 60000;
const DAY = 24 * 60 * MIN;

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

/** Die WhatsApp-Chats (Einzelchat und Gruppe), wie DesktopApi sie liefert, mit eigenen Nachrichten in allen Ständen. */
function netChats(now) {
  const chat = (id, title, group) => ({ id, title, group, network: 'whatsapp', netLabel: 'WhatsApp', netKind: group ? 'group' : 'dm', peerKey: null, avatarId: null, lastText: '', lastKind: 0, lastOutgoing: true, lastStatus: 3, lastTime: now - 2 * MIN, unread: 0, muted: false, pinned: false, favorite: false, online: false, status: null, typing: false });
  const msg = (id, o) => ({ id, outgoing: true, sender: 'Du', senderKey: '', kind: 0, text: '', time: now - 30 * MIN, status: 1, deleted: false, forwarded: false, system: false, image: null, voice: null, file: null, link: null, location: null, reply: null, reactions: [], ...o });
  return {
    dm: chat('x:ac8bed5d:annaDm', 'Anna Beispiel', false),
    group: chat('x:ac8bed5d:wandern', 'Wandergruppe', true),
    dmMessages: [
      msg('nd1', { text: 'Bin gleich da 🚲', time: now - 40 * MIN, status: 3 }),
      msg('nd2', { kind: 3, voice: { ms: 5200, waveform: null, played: false, radio: false }, time: now - 20 * MIN, status: 3 }),
      msg('nd3', { text: 'Kommst du auch?', time: now - 8 * MIN, status: 1 }),
      msg('nd4', { text: 'Noch unterwegs …', time: now - MIN, status: 0 }),
    ],
    groupMessages: [
      msg('ng1', { text: 'Samstag um 9 am Parkplatz?', time: now - 50 * MIN, status: 3 }),
      msg('ng2', { text: 'Wer bringt Kaffee mit?', time: now - 3 * MIN, status: 1 }),
    ],
  };
}

/** Antwort des Handys auf „info“ in den Netz-Chats (DesktopApi.netMessageInfo); null bei anderen Nachrichten. */
function netInfo(id, now) {
  const anna = 'x:ac8bed5d:whatsapp:lid-111';
  const person = (key, name, o) => ({ key, name, avatarId: null, sent: null, delivered: null, read: null, opened: null, ...o });
  const net = (o) => ({ network: 'whatsapp', label: 'WhatsApp', state: 'sent', error: null, sent: null, read: null, delivered: null, played: null, readUnknown: false, deliveredUnknown: false, readByUnknown: false, hints: [], ...o });
  const hint = (key, text = '…') => ({ key, text });
  const ago = (min) => now - min * MIN;
  switch (id) {
    case 'nd1':
      return { time: ago(40), sentAt: ago(40), edited: 0, group: false, receipts: [person(anna, 'Anna Beispiel', { sent: ago(39), delivered: ago(39), read: ago(12) })], net: net({ sent: ago(40), delivered: ago(39), read: ago(12) }) };
    case 'nd2':
      return { time: ago(20), sentAt: ago(20), edited: 0, group: false, receipts: [person(anna, 'Anna Beispiel', { sent: ago(20), delivered: ago(20), read: ago(5) })], net: net({ sent: ago(20), delivered: ago(20), read: ago(5), hints: [hint('noPlayed')] }) };
    case 'nd3':
      return { time: ago(8), sentAt: ago(8), edited: 0, group: false, receipts: [], net: net({ sent: ago(8), hints: [hint('nothingYet')] }) };
    case 'nd4':
      return { time: ago(1), sentAt: ago(1), edited: 0, group: false, receipts: [], net: net({ state: 'sending' }) };
    case 'ng1':
      return {
        time: ago(50),
        sentAt: ago(50),
        edited: 0,
        group: true,
        receipts: [
          person('x:ac8bed5d:whatsapp:lid-111', 'Anna Beispiel', { sent: ago(45), delivered: ago(45), read: ago(45) }),
          person('x:ac8bed5d:whatsapp:lid-222', 'Ben Muster', { sent: ago(10), delivered: ago(10), read: ago(10) }),
          person('x:ac8bed5d:whatsapp:lid-333', 'Carla Weiß', { sent: ago(48), delivered: ago(48), read: ago(48) }),
        ],
        net: net({ sent: ago(50), hints: [hint('noGroupDelivery')] }),
      };
    case 'ng2':
      return { time: ago(3), sentAt: ago(3), edited: 0, group: true, receipts: [], net: net({ sent: ago(3), hints: [hint('nobodyRead'), hint('noGroupDelivery'), hint('kometenschweif', 'Hinweis vom neueren Handy')] }) };
    default:
      return null;
  }
}

/**
 * Das simulierte Handy um eine noch nicht zugestellte Nachricht im Chat „Lucas Brandt“ ergänzt; „info“ antwortet je
 * Nachricht wie eine neuere App (mit „pending“ bzw. „route“) – oder mit legacy wie eine ältere (ohne beides).
 */
function handlerWith(demo, state) {
  const now = Date.now();
  const lucas = { key: 'a1'.repeat(32), name: 'Lucas Brandt' };
  const waiting = { id: 'w1', outgoing: true, sender: 'Du', senderKey: '', kind: 0, text: 'Bist du schon unterwegs?', time: now - 5 * MIN, status: 0, deleted: false, forwarded: false, system: false, image: null, voice: null, file: null, link: null, location: null, reply: null, reactions: [] };
  const receipt = (o) => ({ key: lucas.key, name: lucas.name, avatarId: null, sent: null, delivered: null, read: null, opened: null, ...o });
  const strip = (r) => (state.legacy ? { ...r, receipts: r.receipts.map(({ pending, route, ...rest }) => rest) } : r);
  const nets = netChats(now);
  return async (req) => {
    state.rpcs.push(req);
    if (req.t === 'chats') {
      const r = await demo(req);
      return { ...r, chats: [nets.dm, nets.group, ...r.chats] };
    }
    if (req.t === 'open' && req.chat === nets.dm.id) return { chat: req.chat, messages: nets.dmMessages };
    if (req.t === 'open' && req.chat === nets.group.id) return { chat: req.chat, messages: nets.groupMessages };
    if (req.t === 'more' && (req.chat === nets.dm.id || req.chat === nets.group.id)) return { chat: req.chat, messages: [] };
    const net = req.t === 'info' ? netInfo(req.message, now) : null;
    // Älteres Handy: keine Zeilen in receipts, kein „net“ – wie DesktopApi.messageInfo vor dieser Version.
    if (net) return state.netLegacy ? { time: net.time, sentAt: net.sentAt, edited: 0, group: false, receipts: [] } : net;
    if (req.t === 'open' && req.chat === 'aa11') {
      const r = await demo(req);
      return { ...r, messages: [...r.messages, waiting] };
    }
    if (req.t === 'info' && req.message === 'w1') {
      const pending = state.unknownReason
        ? { reason: 'kometenschweif', text: 'Text vom neueren Handy' }
        : { reason: 'notWakeable', since: now - 5 * MIN, expires: now - 5 * MIN + 14 * DAY, handedOn: true, text: 'Lucas Brandt ist nicht per Push weckbar …' };
      return strip({ time: waiting.time, sentAt: waiting.time, edited: 0, group: false, receipts: [receipt({ sent: now - 4 * MIN, pending })] });
    }
    if (req.t === 'info' && req.message === 'a3') {
      const t0 = now - 42 * MIN;
      return strip({ time: t0, sentAt: t0, edited: 0, group: false, receipts: [receipt({ sent: t0, delivered: t0 + MIN, read: t0 + 3 * MIN, route: { via: 'relayed', stations: 2, last: 'bluetooth', text: '…' } })] });
    }
    if (req.t === 'info' && req.message === 'a2') {
      const t0 = now - 45 * MIN;
      return strip({ time: t0, sentAt: t0, edited: 0, group: false, receipts: [receipt({ sent: t0, delivered: t0 + 1000, read: null, route: { via: 'wifi', text: 'über WLAN' } })] });
    }
    if (req.t === 'info') return strip(await demo(req));
    return demo(req);
  };
}

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-msginfo-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47575));
  const debugPort = Number(arg('debug-port', 9433));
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
    const state = { rpcs: [], legacy: false, unknownReason: false, netLegacy: false };
    phone = await connectPhone({
      address: `127.0.0.1:${port}`,
      desktopKey: link.key,
      identity: KeyPair.generate(),
      secret: link.secret,
      name: 'Simuliertes Handy',
      handler: handlerWith(demoHandler(), state),
      features: { calls: 1, api: 13, appVersion: '0.1.sim' },
    });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1100, height: 720, deviceScaleFactor: 1, mobile: false });
    await page.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: 'light' }] });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true'), 15000);
    await page.eval("openChat('aa11')");
    await waitFor('wartende Nachricht im Chat', () => page.eval("!!document.querySelector('.msg[data-id=\"w1\"]')"));

    // ------------------------------------------------------------ Uhr an der Blase
    const hint = await page.eval("(() => { const el = document.querySelector('.msg[data-id=\"w1\"] .tick-hint'); return el ? el.title : null; })()");
    check('Uhr an der wartenden Nachricht mit Hinweis', hint === 'Noch nicht zugestellt – klicken für den Grund', String(hint));
    check('Zugestellte Nachrichten ohne Hinweis', await page.eval("!document.querySelector('.msg[data-id=\"a3\"] .tick-hint')"));
    await page.shot(shots, 'computer-uhr');
    await page.eval("document.querySelector('.msg[data-id=\"w1\"] .tick-hint').dispatchEvent(new MouseEvent('click', { bubbles: true }))");
    await waitFor('Nachrichteninfo offen', () => page.eval("S.panel === 'msginfo' && !!document.querySelector('.msginfo .info-explain')"));
    check('Klick auf die Uhr öffnet die Nachrichteninfo dieser Nachricht', (await page.eval('S.infoMessage')) === 'w1');
    const direct = await page.eval("document.querySelector('.panel-body.msginfo').innerText");
    check(
      'Grund in der Sprache des Computers',
      direct.includes('Lucas Brandt ist nicht per Push weckbar – kommt an, sobald Lucas Brandt MeshUp öffnet oder ein anderes Gerät sie mitbringt'),
      direct.replace(/\n/g, ' | ').slice(0, 300),
    );
    check('Darunter „seit … · an andere Geräte mitgegeben · läuft … ab“', direct.includes('seit 5 Min. · an andere Geräte mitgegeben · läuft in 14 Tagen ab'));
    check('… und die Erklärung', direct.includes('Ohne Server reisen Nachrichten direkt'));
    await page.shot(shots, 'computer-grund');
    await page.shot(shots, 'computer-grund', true);

    // ------------------------------------------------------------ Zustellweg
    await page.eval("openMessageInfo(S.msgs.find((m) => m.id === 'a3'))");
    await waitFor('Info zu a3', () => page.eval("S.infoMessage === 'a3' && !!document.querySelector('.msginfo .info-route')"));
    const route = await page.eval("(() => { const r = document.querySelector('.msginfo .info-route'); return { text: r.innerText, icon: !!r.querySelector('svg.icon') }; })()");
    check('Weitergereicht mit Stationen und letzter Strecke', route.text === 'über andere Geräte weitergereicht (2 Stationen), zuletzt über Bluetooth', route.text);
    check('… mit Symbol', route.icon);
    await page.shot(shots, 'computer-weg');
    await page.eval("openMessageInfo(S.msgs.find((m) => m.id === 'a2'))");
    await waitFor('Info zu a2', () => page.eval("S.infoMessage === 'a2' && document.querySelector('.msginfo .info-route')?.innerText === 'über WLAN'"));
    check('Direkt übergeben: „über WLAN“', true);

    // ------------------------------------------------------------ Rundnachricht: je Empfänger
    await page.eval("openChat('bl11')");
    await waitFor('Broadcast offen', () => page.eval("!!document.querySelector('.msg[data-id=\"bc2\"]')"));
    await page.eval("openMessageInfo(S.msgs.find((m) => m.id === 'bc2'))");
    await waitFor('Info zur Rundnachricht', () => page.eval("S.infoMessage === 'bc2' && document.querySelectorAll('.msginfo .info-route').length === 2"));
    const group = await page.eval("document.querySelector('.panel-body.msginfo').innerText");
    check('Rundnachricht: Weg je Empfänger', group.includes('über WLAN') && group.includes('(2 Stationen), zuletzt über Bluetooth'));
    check('… und der Grund für den, der sie noch nicht hat', group.includes('wurde vor 3 Min. per Push geweckt – kommt an, sobald sich das Handy meldet'), group.replace(/\n/g, ' | ').slice(0, 400));
    await page.shot(shots, 'computer-rundnachricht');
    await page.shot(shots, 'computer-rundnachricht', true);

    // ------------------------------------------------------------ Neueres Handy mit unbekanntem Grund
    state.unknownReason = true;
    await page.eval("openChat('aa11')");
    await waitFor('Chat wieder offen', () => page.eval("!!document.querySelector('.msg[data-id=\"w1\"]')"));
    await page.eval("openMessageInfo(S.msgs.find((m) => m.id === 'w1'))");
    await waitFor('Info mit unbekanntem Grund', () => page.eval("S.infoMessage === 'w1' && document.querySelector('.panel-body.msginfo')?.innerText.includes('Text vom neueren Handy')"));
    check('Unbekannter Grund: Text des Handys', true);

    // ------------------------------------------------------------ Älteres Handy ohne „pending“ und „route“
    state.unknownReason = false;
    state.legacy = true;
    await page.eval('closePanel()');
    await page.eval("openMessageInfo(S.msgs.find((m) => m.id === 'w1'))");
    await waitFor('Info ohne Grund', () => page.eval("S.infoMessage === 'w1' && !!document.querySelector('.msginfo .msginfo-status')"));
    const legacy = await page.eval("document.querySelector('.panel-body.msginfo').innerText");
    check('Älteres Handy: bisheriger Text „Unterwegs seit …“', /Unterwegs seit \d\d:\d\d/.test(legacy), legacy.replace(/\n/g, ' | ').slice(0, 200));
    check('… ohne Erklärung, Details und Weg', await page.eval("!document.querySelector('.msginfo .info-explain, .msginfo .info-details, .msginfo .info-route')"));
    await page.eval("openMessageInfo(S.msgs.find((m) => m.id === 'a3'))");
    await waitFor('Info zu a3 (alt)', () => page.eval("S.infoMessage === 'a3' && !!document.querySelector('.msginfo .msginfo-status')"));
    check('Älteres Handy: zugestellt ohne Weg', await page.eval("!document.querySelector('.msginfo .info-route')"));

    // ------------------------------------------------------------ Netz-Einzelchat (WhatsApp über die Bridge)
    state.legacy = false;
    await page.eval('closePanel()');
    const panelText = () => page.eval("document.querySelector('.panel-body.msginfo')?.innerText || ''");
    const flat = (text) => text.replace(/\n/g, ' | ').slice(0, 400);
    const openNetInfo = async (id, what) => {
      await page.eval(`openMessageInfo(S.msgs.find((m) => m.id === '${id}'))`);
      await waitFor(what, () => page.eval(`S.infoMessage === '${id}' && !!document.querySelector('.msginfo .msginfo-net') && !document.querySelector('.msginfo .spinner')`));
      return panelText();
    };
    const hasMessage = (id) => page.eval(`!!document.querySelector('.msg[data-id="${id}"]')`);
    await page.eval("openChat('x:ac8bed5d:annaDm')");
    await waitFor('Netz-Einzelchat offen', () => hasMessage('nd1'));
    const read = await openNetInfo('nd1', 'Info im Netz-Einzelchat');
    check('Netz-Einzelchat: Plakette „über WhatsApp“', await page.eval("document.querySelector('.msginfo .msginfo-net .net-badge')?.innerText.trim() === 'über WhatsApp'"));
    check('… Gelesen, Zugestellt und Gesendet mit Zeit', /Gelesen\nvor 12 Minuten/.test(read) && /Zugestellt\nvor 39 Minuten/.test(read) && /Gesendet\nvor 40 Minuten/.test(read), flat(read));
    check('… ohne „Noch nicht zugestellt“ und ohne Hinweis', !read.includes('Noch nicht zugestellt') && !(await page.eval("!!document.querySelector('.msginfo .msginfo-hints')")));
    await page.shot(shots, 'computer-netz-einzelchat');
    await page.shot(shots, 'computer-netz-einzelchat', true);
    const voice = await openNetInfo('nd2', 'Info zur Sprachnachricht');
    check('Sprachnachricht: kein „Abgespielt“, sondern der Hinweis', !voice.includes('Abgespielt') && voice.includes('Ob und wann die Sprachnachricht abgespielt wurde, gibt die Bridge aus WhatsApp nicht weiter.'), flat(voice));
    await page.shot(shots, 'computer-netz-sprachnachricht');
    const nothing = await openNetInfo('nd3', 'Info ohne Meldung');
    check('Nichts gemeldet: nur „Gesendet“ und der Hinweis', nothing.includes('Gesendet') && !nothing.includes('Gelesen') && !nothing.includes('Zugestellt') && nothing.includes('WhatsApp hat noch keine Zustellung gemeldet.'), flat(nothing));
    await page.shot(shots, 'computer-netz-nur-gesendet');
    const sending = await openNetInfo('nd4', 'Info einer wartenden Sendung');
    check('Noch nicht bei der Bridge: „Wird gesendet …“', sending.includes('Wird gesendet …') && sending.includes('Wartet auf die Bridge'), flat(sending));

    // ------------------------------------------------------------ Netz-Gruppe
    await page.eval("openChat('x:ac8bed5d:wandern')");
    await waitFor('Netz-Gruppe offen', () => hasMessage('ng1'));
    const grp = await openNetInfo('ng1', 'Info in der Netz-Gruppe');
    const readers = await page.eval("[...document.querySelectorAll('.msginfo .info-row .info-name')].map((e) => e.innerText)");
    check('Gruppe: „Gelesen von“ je Mitglied, neueste zuerst', grp.includes('Gelesen von') && JSON.stringify(readers) === JSON.stringify(['Ben Muster', 'Anna Beispiel', 'Carla Weiß']), JSON.stringify(readers));
    check('… mit Profilbild (bzw. Initialen) je Mitglied', (await page.eval("document.querySelectorAll('.msginfo .info-row .avatar').length")) === 3);
    // Höhe = Großbuchstaben (zugeschnitten, style.css .initials), Mitte = Mitte des Kreises – vorher saßen sie bis zu 2 px zu hoch.
    const initials = await page.eval(`[...document.querySelectorAll('.avatar .initials')].filter((e) => e.offsetParent).map((e) => {
      const [a, b] = [e.getBoundingClientRect(), e.parentElement.getBoundingClientRect()];
      return { text: e.textContent, off: a.top + a.height / 2 - b.top - b.height / 2, cap: a.height / parseFloat(getComputedStyle(e).fontSize) };
    })`);
    check('Initialen stehen mittig im Kreis', initials.length > 0 && initials.every((i) => Math.abs(i.off) < 0.1 && i.cap > 0.6 && i.cap < 0.8), JSON.stringify(initials));
    check('… ohne „Zugestellt an“, mit „Gesendet“ und Hinweis', !grp.includes('Zugestellt an') && grp.includes('Gesendet') && grp.includes('WhatsApp meldet in Gruppen nur, wer gelesen hat – nicht, an wen zugestellt wurde.'), flat(grp));
    await page.shot(shots, 'computer-netz-gruppe');
    await page.shot(shots, 'computer-netz-gruppe', true);
    const nobody = await openNetInfo('ng2', 'Info ohne Leser');
    check('Gruppe ohne Leser: beide Hinweise, kein „Gelesen von“', !nobody.includes('Gelesen von') && nobody.includes('WhatsApp hat noch keine Lesebestätigung gemeldet.') && nobody.includes('WhatsApp meldet in Gruppen nur'), flat(nobody));
    check('… unbekannter Hinweis (neueres Handy) mit dessen Text', nobody.includes('Hinweis vom neueren Handy'));

    // ------------------------------------------------------------ Älteres Handy ohne „net“
    state.netLegacy = true;
    await page.eval("openChat('x:ac8bed5d:annaDm')");
    await waitFor('Netz-Einzelchat wieder offen', () => hasMessage('nd1'));
    const old = await openNetInfo('nd1', 'Info vom älteren Handy');
    check('Älteres Handy: „Gesendet“ und Hinweis aufs Update, keine Striche', old.includes('Gesendet') && old.includes('Genaueres zu Chats über WhatsApp zeigt erst ein neueres MeshUp auf dem Handy.') && !old.includes('Gelesen'), flat(old));
    await page.shot(shots, 'computer-netz-altes-handy');
    state.netLegacy = false;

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
