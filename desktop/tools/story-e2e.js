'use strict';

/**
 * Ende-zu-Ende-Test „Status-Zitat öffnet den Status“ am Computer ohne echtes Handy. Startet MeshUp unsichtbar und
 * koppelt ein simuliertes Handy (phone-sim.js) mit einem Chat voller Antworten auf Status. Geprüft wird über das
 * DevTools-Protokoll:
 *
 *  - eigene Antwort auf einen fremden Status: Klick aufs Zitat öffnet dessen Status genau dort (nicht beim ersten),
 *    nach dem letzten Status dieses Kontakts zurück in den Chat – kein Weiterlaufen zu anderen,
 *  - fremde Antwort auf meinen Status: öffnet meinen Status mit Aufrufen und Likes,
 *  - stummgeschalteter Verfasser: öffnet trotzdem,
 *  - abgelaufen bzw. gelöscht: Zitat „nicht mehr verfügbar“, Klick zeigt nur einen Hinweis; ebenso, wenn der Status
 *    erst nach dem Anzeigen gelöscht wurde,
 *  - Nachricht eines älteren Handys (ohne storyId): Zitat wie bisher, nicht anklickbar,
 *  - Textstatus in der Größe vom Handy (textScale): ohne Angabe (älteres Handy) automatisch, mit doppelter Größe
 *    doppelt so groß, zu groß für die Fläche kleiner statt abgeschnitten – auch nach dem Verkleinern des Fensters,
 *  - eigener Status, am Handy in WhatsApp gepostet (Bridge-Link status.own): unter „Mein Status“ mit „in WhatsApp
 *    gepostet“ und Aufrufen aus WhatsApp, die Antwort eines Kontakts öffnet ihn; Löschen sagt, dass er auch bei WhatsApp
 *    gelöscht wird (bzw. dort bleibt, wenn das Handy die Bridge nicht erreicht); bei zwei eigenen Nummern an der Bridge
 *    mit der Nummer („in WhatsApp gepostet · …2414“, netAccount),
 *  - Bild aus der Zwischenablage als Status (Strg+V): in der Status-Übersicht, im Textstatus (der Text wird zur
 *    Bildunterschrift) und im Foto-Dialog (ersetzt das Bild); gepostet wird das eingefügte PNG mit Bildunterschrift,
 *  - aus dem Status in den Chat (Stufe 20): Avatar und Name eines fremden Status sind ein Knopf „Chat öffnen“ (per Klick
 *    und Tastatur), dazu das Menü ⋮ mit „Chat öffnen“ und „Stummschalten“ (über dem Betrachter, Pfeiltasten, Escape bzw.
 *    Klick daneben schließt nur das Menü); Menü, Rückfrage und die Suche nach dem Chat halten den Status an. Lucas
 *    (MeshUp-Kontakt) über „storyChat“, Oma Gerda über WhatsApp – Bridge nicht erreichbar: Hinweis „Chat konnte nicht
 *    geöffnet werden“, sonst entsteht ihr Einzelchat dort. Eigener Status: nur Anzeige. Dasselbe Handy mit Stufe 19:
 *    Lucas über „startChat“, bei Gerda kein Weg (nur Anzeige, im Menü nur „Stummschalten“),
 *  - Linkvorschau über einem Foto bzw. Video: „×“ blendet die Karte aus, bis der Status das nächste Mal gezeigt wird (der
 *    Link bleibt in der Bildunterschrift), am Textstatus ohne „×“,
 *  - Textstatus schreiben wie in der App: Editor in voller Größe im Rahmen des Betrachters, Schrift automatisch nach Länge
 *    und kleiner statt abgeschnitten, „T“ und Palette, Empfänger-Pille, Senden-Knopf erst mit Text; ab Stufe 61 die
 *    Schriftgröße („A“, Strg+Mausrad) als textScale an „storyPost“, darunter gesperrt.
 *
 *   node tools/story-e2e.js --dir <absoluter Datenordner> [--port 47565] [--debug-port 9423] [--keep] [--shots <Ordner>]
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

  async key(key, code = key) {
    const vk = { Escape: 27, ArrowRight: 39, ArrowDown: 40, ArrowUp: 38, Home: 36, Enter: 13, Tab: 9 }[key] || 0;
    // Enter mit Text – sonst löst es an einem Knopf keinen Klick aus.
    await this.send('Input.dispatchKeyEvent', { type: 'keyDown', key, code, windowsVirtualKeyCode: vk, nativeVirtualKeyCode: vk, ...(key === 'Enter' ? { text: '\r' } : {}) });
    await this.send('Input.dispatchKeyEvent', { type: 'keyUp', key, code, windowsVirtualKeyCode: vk, nativeVirtualKeyCode: vk });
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

/**
 * Handy mit Status: Lucas hat zwei, ich einen; im Chat mit Lucas Antworten in beide Richtungen, eine auf einen
 * abgelaufenen Status und eine von einem älteren Handy (nur „story“, ohne storyId).
 */
function storyPhone() {
  const demo = demoHandler();
  const now = Date.now();
  const min = 60000;
  const me = 'ab'.repeat(32);
  const lucas = 'a1'.repeat(32);
  const mia = 'b2'.repeat(32);
  // Kontakt in einem anderen Netz (x:-ID wie NetIds.ghost).
  const gerda = 'x:0a1b2c3d:whatsapp:4915112345678';
  const story = (id, o) => ({ id, kind: 2, text: '', background: '#0078D4', font: 0, w: 0, h: 0, ms: 0, created: now - 60 * min, expires: now + 20 * 60 * min, viewed: true, views: null, likes: null, liked: false, hasMedia: false, video: false, ...o });
  const state = {
    muted: false,
    lucas: [story('lucas-0', { text: 'Morgens am See 🌅', background: '#1F7A72', created: now - 90 * min }), story('lucas-1', { text: 'Neues Fahrrad! 🚲', background: '#7B47B8', created: now - 30 * min })],
    mine: [
      story('own-1', { text: 'Sonntag am See 🌊', background: '#B23A6B', views: 2, likes: 1 }),
      // Am Handy in WhatsApp gepostet (status.own): mit Netz, Aufrufe kommen aus WhatsApp.
      // Zwei eigene Nummern an der Bridge (Bridge-Link 1.6): über welche gepostet (netAccount).
      story('own-wa', { text: 'Gruß vom Handy 📱', background: '#7E57C2', created: now - 10 * min, views: 3, likes: 0, network: 'whatsapp', netLabel: 'WhatsApp', alsoNet: true, canLike: false, netAccount: '…2414' }),
    ],
    // Textstatus mit Schriftgröße vom Handy – erst für den letzten Abschnitt.
    mia: [],
    // Aus dem Status in den Chat (Stufe 20): Oma Gerda über WhatsApp, ihr Einzelchat entsteht erst „über die Bridge“;
    // bridgeDown = die Bridge antwortet nicht, chatDelayMs = so lange sucht das Handy den Chat.
    gerda: [],
    gerdaMuted: false,
    gerdaChat: null,
    bridgeDown: false,
    chatDelayMs: 0,
    // Neue Chats ans Computer melden (Ereignis „chats“) – setzt main nach dem Verbinden.
    push: null,
  };
  const msg = (id, o) => ({ id, outgoing: false, sender: 'Lucas Brandt', senderKey: lucas, kind: 0, text: '', time: now, status: 3, deleted: false, forwarded: false, system: false, image: null, voice: null, file: null, link: null, location: null, reply: null, reactions: [], story: false, storyId: null, storyGone: null, ...o });
  const messages = () => [
    msg('r1', { outgoing: true, sender: 'Du', senderKey: me, text: 'Wow, wie schnell fährt das? 😄', time: now - 25 * min, story: true, storyId: 'lucas-1', storyGone: !state.lucas.some((s) => s.id === 'lucas-1') }),
    msg('r2', { text: 'Da will ich auch hin!', time: now - 20 * min, story: true, storyId: 'own-1', storyGone: false }),
    msg('r3', { outgoing: true, sender: 'Du', senderKey: me, text: 'Schöne Farben gestern', time: now - 15 * min, story: true, storyId: 'lucas-alt', storyGone: true }),
    msg('r4', { text: 'Antwort von einer älteren Version', time: now - 10 * min, story: true }),
    msg('r5', { text: 'Schöner Gruß vom Handy!', time: now - 5 * min, story: true, storyId: 'own-wa', storyGone: !state.mine.some((s) => s.id === 'own-wa') }),
  ];
  const authors = () => [
    { key: me, mine: true, name: 'Anna', avatarId: null, unseen: false, muted: false, stories: state.mine },
    ...(state.lucas.length ? [{ key: lucas, mine: false, name: 'Lucas Brandt', avatarId: null, unseen: false, muted: state.muted, stories: state.lucas }] : []),
    ...(state.mia.length ? [{ key: mia, mine: false, name: 'Mia Krüger', avatarId: null, unseen: false, muted: false, stories: state.mia }] : []),
    ...(state.gerda.length ? [{ key: gerda, mine: false, name: 'Oma Gerda', avatarId: null, network: 'whatsapp', netLabel: 'WhatsApp', unseen: true, muted: state.gerdaMuted, stories: state.gerda }] : []),
  ];
  /** Chatliste wie vom Handy – mit Gerdas Netz-Chat, sobald es ihn gibt. */
  const chatList = async () => {
    const { chats } = await demo({ t: 'chats' });
    const net = state.gerdaChat ? [{ ...chats.find((c) => c.id === 'cc33'), id: state.gerdaChat, title: 'Oma Gerda', peerKey: null, network: 'whatsapp', netLabel: 'WhatsApp', netKind: 'dm', muted: false, lastText: null, lastKind: null, lastTime: 0 }] : [];
    return [...net, ...chats];
  };
  const rpcs = [];
  const uploads = new Map();
  const handler = async (req) => {
    rpcs.push(req);
    switch (req.t) {
      case 'chats':
        return { chats: await chatList() };
      case 'storyChat': {
        // Wie DesktopApi.storyChat (Stufe 20): Das Handy sucht den Chat bzw. legt ihn im Netz an – das dauert.
        await sleep(state.chatDelayMs);
        if (state.mine.some((s) => s.id === req.story)) throw Object.assign(new Error('Bei dieser Nachricht nicht möglich'), { code: 'NOT_ALLOWED' });
        if (state.lucas.some((s) => s.id === req.story)) return { chat: 'aa11' };
        if (!state.gerda.some((s) => s.id === req.story)) throw Object.assign(new Error('Status nicht gefunden'), { code: 'STORY_NOT_FOUND' });
        if (!state.gerdaChat) {
          if (state.bridgeDown) throw Object.assign(new Error('Chat ließ sich nicht anlegen'), { code: 'START_FAILED' });
          state.gerdaChat = 'wa-gerda';
          state.push?.(await chatList());
        }
        return { chat: state.gerdaChat };
      }
      case 'startChat':
        // Ältere Handys (bis Stufe 19): nur MeshUp-Kontakte über den Schlüssel.
        if (req.key === lucas) return { chat: 'aa11' };
        throw Object.assign(new Error('Kontakt fehlt'), { code: 'CONTACT_MISSING' });
      case 'storyMute':
        if (req.key === lucas) state.muted = req.muted !== false;
        else if (req.key === gerda) state.gerdaMuted = req.muted !== false;
        return {};
      case 'upload': {
        const parts = uploads.get(req.upload) || [];
        parts.push(Buffer.from(req.data || '', 'base64'));
        uploads.set(req.upload, parts);
        return {};
      }
      case 'storyPost':
        return {};
      case 'open':
        if (req.chat === 'aa11') return { chat: req.chat, messages: messages() };
        return demo(req);
      case 'stories':
        return { authors: authors() };
      case 'storySeen':
        return {};
      case 'storyViews':
        return { views: req.story === 'own-1' ? [{ key: lucas, name: 'Lucas Brandt', at: now - 20 * min, liked: true }, { key: 'c3'.repeat(32), name: 'Steven Burghardt', at: now - 40 * min, liked: false }] : [] };
      case 'storyDelete':
        // Im Netz gepostet: Das Handy hat die Bridge nicht erreicht – dort bleibt er (netDeleted: false).
        state.mine = state.mine.filter((s) => s.id !== req.story);
        return req.story === 'own-wa' ? { netDeleted: false } : {};
      default:
        return demo(req);
    }
  };
  return { handler, state, rpcs, uploads, messages, story, mia, lucas, gerda };
}

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-story-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47565));
  const debugPort = Number(arg('debug-port', 9423));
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
    const sim = storyPhone();
    const identity = KeyPair.generate();
    // Stufe 20 (aus dem Status in den Chat); am Ende dasselbe Handy mit älterer App (Stufe 19), schon gekoppelt.
    const connect = async (secret, api) => {
      phone = await connectPhone({ address: `127.0.0.1:${port}`, desktopKey: link.key, identity, secret, name: 'Simuliertes Handy', handler: sim.handler, features: { calls: 1, api, appVersion: `0.1.sim${api}` } });
      sim.state.push = (chats) => phone.send({ t: 'event', e: 'chats', chats });
    };
    await connect(link.secret, 20);
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1100, height: 720, deviceScaleFactor: 1, mobile: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true'), 15000);
    // Geprüft werden Abläufe, nicht Bewegung: Animationen aus (wie „Animationen: Aus“ im Menü), damit Geschlossenes sofort
    // aus dem DOM ist. Die Übergänge selbst prüft motion-e2e.js.
    await page.eval('MeshMotion.setEnabled(false)');
    await page.eval("openChat('aa11')");
    await waitFor('Antworten im Chat', () => page.eval("document.querySelectorAll('.msg .quote').length === 5"));

    const quote = (id) => `document.querySelector('.msg[data-id="${id}"] .quote')`;
    const viewer = () => page.eval("(() => { const v = document.querySelector('.story-viewer'); if (!v) return null; const bars = [...v.querySelectorAll('.sv-bars .sv-seg')]; return { who: v.querySelector('.sv-who b')?.textContent, text: v.querySelector('.sv-text')?.textContent, bars: bars.length, on: bars.findIndex((b) => b.classList.contains('on')), views: v.querySelector('.sv-views')?.textContent || null, like: !!v.querySelector('.sv-like') }; })()");
    // Hinweise erscheinen im einen Element #toast (app.js toast()).
    const toasts = () => page.eval("(() => { const t = document.getElementById('toast'); return t && !t.hidden ? [t.textContent] : []; })()");
    const clearToasts = () => page.eval("(() => { const t = document.getElementById('toast'); if (t) { t.hidden = true; t.textContent = ''; } })()");

    // ------------------------------------------------------------ Darstellung der Zitate
    const quotes = await page.eval(
      "['r1', 'r2', 'r3', 'r4'].map((id) => { const q = document.querySelector('.msg[data-id=\"' + id + '\"] .quote'); return { id, text: q.querySelector('.q-text').textContent, clickable: q.classList.contains('clickable'), gone: q.classList.contains('gone') }; })",
    );
    check('Verfügbare Status: Zitat anklickbar', quotes[0].clickable && quotes[1].clickable && !quotes[0].gone && !quotes[1].gone, JSON.stringify(quotes.slice(0, 2)));
    check('Abgelaufener Status: „nicht mehr verfügbar“, trotzdem anklickbar (Hinweis)', quotes[2].gone && quotes[2].clickable && quotes[2].text === 'Status nicht mehr verfügbar', JSON.stringify(quotes[2]));
    check('Älteres Handy ohne storyId: Zitat wie bisher, nicht anklickbar', !quotes[3].clickable && !quotes[3].gone && quotes[3].text === 'Statusmeldung', JSON.stringify(quotes[3]));
    await page.eval(`${quote('r3')}.scrollIntoView({ block: 'center' })`);
    await page.shot(shots, 'zitate');
    await page.shot(shots, 'zitate', true);

    // ------------------------------------------------------------ Eigene Antwort auf einen fremden Status
    await page.eval(`${quote('r1')}.click()`);
    let v = await waitFor('Betrachter offen', viewer);
    check('Eigene Antwort: öffnet den Status von Lucas', v.who === 'Lucas Brandt', JSON.stringify(v));
    check('… genau beim beantworteten (2. von 2), nicht beim ersten', v.bars === 2 && v.on === 1 && v.text === 'Neues Fahrrad! 🚲', JSON.stringify(v));
    check('… mit Herz zum Liken', v.like);
    // Zeitleiste und Pfeile wie bei WhatsApp Web: Abschnitt anklicken springt, Pfeile blättern, neben dem Rahmen.
    const nav = () =>
      page.eval(
        "(() => { const v = document.querySelector('.story-viewer'); const f = v.querySelector('.sv-frame').getBoundingClientRect(); const p = v.querySelector('.sv-nav.prev'); const n = v.querySelector('.sv-nav.next').getBoundingClientRect(); const seg = v.querySelector('.sv-seg').getBoundingClientRect(); return { prevHidden: p.hidden, prevOutside: p.hidden || p.getBoundingClientRect().right <= f.left, nextOutside: n.left >= f.right, nextMiddle: Math.abs((n.top + n.bottom) / 2 - (f.top + f.bottom) / 2) < 2, segHeight: seg.height }; })()",
      );
    await page.eval("document.querySelectorAll('.sv-seg')[0].click()");
    v = await waitFor('erster Status nach Klick auf den Abschnitt', async () => {
      const x = await viewer();
      return x && x.on === 0 ? x : null;
    });
    let n = await nav();
    check('Klick auf den 1. Abschnitt der Zeitleiste: zeigt den 1. Status', v.on === 0 && v.text !== 'Neues Fahrrad! 🚲', JSON.stringify(v));
    check('… Abschnitt mit Trefferfläche über dem 3-px-Balken, Pfeil zurück am Anfang ausgeblendet', n.segHeight >= 14 && n.prevHidden, JSON.stringify(n));
    check('… Pfeil weiter mittig rechts neben dem Rahmen', n.nextOutside && n.nextMiddle, JSON.stringify(n));
    await page.eval("document.querySelector('.sv-nav.next').click()");
    v = await waitFor('zweiter Status nach dem Pfeil', async () => {
      const x = await viewer();
      return x && x.on === 1 ? x : null;
    });
    n = await nav();
    check('Pfeil weiter: 2. Status, jetzt auch mit Pfeil zurück links neben dem Rahmen', v.text === 'Neues Fahrrad! 🚲' && !n.prevHidden && n.prevOutside, JSON.stringify({ v, n }));
    await page.eval("document.querySelector('.sv-nav.prev').click()");
    v = await waitFor('wieder erster Status nach dem Pfeil zurück', async () => {
      const x = await viewer();
      return x && x.on === 0 ? x : null;
    });
    check('Pfeil zurück: wieder der 1. Status', v.on === 0, JSON.stringify(v));
    await page.eval("document.querySelectorAll('.sv-seg')[1].click()");
    v = await waitFor('zweiter Status nach Klick auf den Abschnitt', async () => {
      const x = await viewer();
      return x && x.on === 1 ? x : null;
    });
    // Anhalten, damit das Bildschirmfoto den Status zeigt (Druck auf die Bühne).
    await page.eval("document.querySelector('.sv-stage').dispatchEvent(new PointerEvent('pointerdown'))");
    await page.shot(shots, 'status-von-lucas');
    await page.shot(shots, 'status-von-lucas', true);
    await page.eval("document.querySelector('.sv-stage').dispatchEvent(new PointerEvent('pointerup', { clientX: 99999 }))");
    // Das war der letzte Status von Lucas: weiter heißt zurück in den Chat (nicht zu meinem Status).
    if (await page.eval("!!document.querySelector('.story-viewer')")) await page.key('ArrowRight');
    await waitFor('Betrachter zu', async () => !(await page.eval("!!document.querySelector('.story-viewer')")), 3000);
    check('Nach dem letzten Status zurück in den Chat, kein Weiterlaufen zu anderen', (await page.eval('S.open')) === 'aa11');

    // ------------------------------------------------------------ Fremde Antwort auf meinen Status
    await page.eval(`${quote('r2')}.click()`);
    v = await waitFor('Betrachter offen', viewer);
    check('Fremde Antwort: öffnet meinen Status mit Aufrufen und Likes', v.who === 'Mein Status' && v.text === 'Sonntag am See 🌊' && /2 Aufrufe/.test(v.views || '') && /1/.test((v.views || '').replace('2 Aufrufe', '')), JSON.stringify(v));
    // „Von … angesehen“: ✕ rechts oben in der Karte statt „Schließen“ darunter.
    await page.eval("document.querySelector('.story-viewer .sv-views').click()");
    const sheet = await waitFor('Betrachterliste', () => page.eval(`(() => {
      const card = document.querySelector('.story-viewer .sv-viewers');
      const x = card?.querySelector('.sv-count .sv-viewers-close');
      if (!card || !x) return null;
      const c = card.getBoundingClientRect();
      const b = x.getBoundingClientRect();
      return { right: c.right - b.right, top: b.top - c.top, label: x.getAttribute('aria-label'), rows: card.querySelectorAll('.info-row').length, linkBtn: !!document.querySelector('.story-viewer .sv-foot .link-btn') };
    })()`), 5000).catch(() => null);
    check('„Von 2 angesehen“: ✕ oben rechts in der Karte, kein „Schließen“ mehr darunter', !!sheet && sheet.right >= 0 && sheet.right <= 12 && sheet.top >= 0 && sheet.top <= 12 && sheet.label === 'Schließen' && sheet.rows === 2 && !sheet.linkBtn, JSON.stringify(sheet));
    await page.shot(shots, 'gesehen-von');
    await page.eval("document.querySelector('.story-viewer .sv-viewers-close').click()");
    check('… ✕ schließt die Liste, der Status bleibt offen', await page.eval("!!document.querySelector('.story-viewer .sv-views') && !document.querySelector('.story-viewer .sv-viewers')"));
    await page.eval("document.querySelector('.sv-stage').dispatchEvent(new PointerEvent('pointerdown'))");
    await page.shot(shots, 'mein-status');
    await page.key('Escape');
    check('Escape schließt, der Chat bleibt offen', (await page.eval("!document.querySelector('.story-viewer') && S.open === 'aa11'")));

    // ------------------------------------------------------------ Eigener Status, am Handy in WhatsApp gepostet (status.own)
    await page.eval(`${quote('r5')}.scrollIntoView({ block: 'center' })`);
    check('Antwort auf den Handy-Status: Zitat anklickbar', await page.eval(`${quote('r5')}.classList.contains('clickable') && !${quote('r5')}.classList.contains('gone')`));
    await page.eval(`${quote('r5')}.click()`);
    v = await waitFor('Betrachter offen', viewer);
    const sub = await page.eval("document.querySelector('.story-viewer .sv-who span')?.textContent || ''");
    check('Öffnet meinen Handy-Status (2. von 2) mit „in WhatsApp gepostet“', v.who === 'Mein Status' && v.on === 1 && v.text === 'Gruß vom Handy 📱' && /in WhatsApp gepostet/.test(sub) && !/über/.test(sub), JSON.stringify({ ...v, sub }));
    check('… bei zwei eigenen Nummern mit der Nummer („· …2414“)', /in WhatsApp gepostet · …2414/.test(sub), sub);
    check('… mit Aufrufen aus WhatsApp', /3 Aufrufe/.test(v.views || ''), v.views);
    await page.eval("document.querySelector('.sv-stage').dispatchEvent(new PointerEvent('pointerdown'))");
    await page.shot(shots, 'mein-status-whatsapp');
    // Löschen: Das Handy erreicht die Bridge (netStatus) – „auch bei WhatsApp“.
    await page.eval("S.storiesNet = { label: 'WhatsApp', default: false }");
    await page.eval("document.querySelector('.story-viewer .sv-head button[title=\"Löschen\"]')?.click()");
    const dlg = await waitFor('Löschen-Dialog', () => page.eval("document.querySelector('.overlay .dialog p')?.textContent || null"), 3000);
    check('Löschen fragt: auch bei WhatsApp', dlg === 'Er wird auch bei WhatsApp gelöscht.', dlg);
    await page.shot(shots, 'loeschen-whatsapp');
    await clearToasts();
    await page.eval("[...document.querySelectorAll('.overlay .dialog button')].pop().click()");
    await waitFor('Hinweis nach dem Löschen', async () => (await toasts()).length > 0, 3000);
    check('Bridge nicht erreicht: Hinweis, dass er bei WhatsApp bleibt', (await toasts())[0] === 'Bei WhatsApp nicht gelöscht – dort bleibt der Status bestehen.', JSON.stringify(await toasts()));
    check('… gelöscht beim Handy angefragt', sim.rpcs.some((r) => r.t === 'storyDelete' && r.story === 'own-wa'));
    await waitFor('Betrachter zu', async () => !(await page.eval("!!document.querySelector('.story-viewer')")), 3000);
    await page.eval('S.storiesNet = null');

    // ------------------------------------------------------------ Stummgeschaltet: öffnet trotzdem
    sim.state.muted = true;
    await page.eval(`${quote('r1')}.click()`);
    v = await waitFor('Betrachter offen', viewer);
    check('Stummgeschalteter Verfasser: öffnet trotzdem beim beantworteten Status', v.who === 'Lucas Brandt' && v.on === 1, JSON.stringify(v));
    await page.key('Escape');
    sim.state.muted = false;

    // ------------------------------------------------------------ Abgelaufen bzw. gelöscht
    await clearToasts();
    await page.eval(`${quote('r3')}.click()`);
    await waitFor('Hinweis', async () => (await toasts()).length > 0, 3000);
    check('Abgelaufen: Hinweis statt Betrachter', JSON.stringify(await toasts()) === JSON.stringify(['Status nicht mehr verfügbar']) && !(await page.eval("!!document.querySelector('.story-viewer')")), JSON.stringify(await toasts()));
    await page.shot(shots, 'nicht-mehr-verfuegbar');
    await page.shot(shots, 'nicht-mehr-verfuegbar', true);

    // Lucas löscht seinen Status, nachdem die Antwort schon angezeigt wurde: Klick fragt das Handy frisch.
    sim.state.lucas = [];
    await clearToasts();
    await page.eval(`${quote('r1')}.click()`);
    await waitFor('Hinweis', async () => (await toasts()).length > 0, 3000);
    check('Erst danach gelöscht: Hinweis, kein Betrachter', (await toasts())[0] === 'Status nicht mehr verfügbar' && !(await page.eval("!!document.querySelector('.story-viewer')")));
    // Mit der nächsten Nachrichtenliste vom Handy wird das Zitat als „nicht mehr verfügbar“ gezeigt.
    phone.send({ t: 'event', e: 'messages', chat: 'aa11', messages: sim.messages() });
    await waitFor('Zitat aktualisiert', () => page.eval(`${quote('r1')}.classList.contains('gone')`), 3000);
    check('… und das Zitat zeigt es mit der nächsten Liste an', (await page.eval(`${quote('r1')}.querySelector('.q-text').textContent`)) === 'Status nicht mehr verfügbar');

    // ------------------------------------------------------------ Textstatus in der Größe vom Handy (textScale)
    const long = 'Ein langer Textstatus mit vielen Wörtern, der am Handy mit zwei Fingern ganz groß gezogen wurde. '.repeat(2).trim();
    sim.state.mia = [
      sim.story('mia-0', { text: 'Vom älteren Handy ohne Größe', background: '#0078D4' }),
      sim.story('mia-1', { text: 'Groß! 🎉', background: '#E65100', textScale: 2 }),
      sim.story('mia-2', { text: long, background: '#2E7D4F', textScale: 4 }),
    ];
    await clearToasts();
    await page.eval('loadStories()');
    await waitFor('Status von Mia geladen', () => page.eval("(S.stories || []).some((a) => a.stories.some((s) => s.id === 'mia-2'))"));
    // Passt: innerhalb des Rands – oben und unten bleibt frei für Balken, Kopf und Antwortfeld, die über dem Status liegen.
    const textInfo = () =>
      page.eval(
        "(() => { const t = document.querySelector('.sv-text'); if (!t) return null; const cs = getComputedStyle(t); const pad = parseFloat(cs.paddingTop) + parseFloat(cs.paddingBottom); return { text: t.textContent, size: parseFloat(cs.fontSize), line: parseFloat(cs.lineHeight), width: t.clientWidth, pad, fits: t.firstElementChild.offsetHeight <= t.clientHeight - pad + 1 && t.scrollWidth <= t.clientWidth + 1 }; })()",
      );
    const shown = (text) => waitFor(`Textstatus „${text.slice(0, 20)}“`, async () => {
      const i = await textInfo();
      return i && i.text === text ? i : null;
    });
    const hold = () => page.eval("document.querySelector('.sv-stage').dispatchEvent(new PointerEvent('pointerdown'))");
    await page.eval(`openStoryViewer('${sim.mia}', 'mia-0')`);
    let tx = await shown('Vom älteren Handy ohne Größe');
    await hold();
    // Der Rahmen steht für ein Handy von 400 dp Breite: Schrift und Rand wachsen mit ihm.
    let k = tx.width / 400;
    check('Älteres Handy ohne textScale: automatische Größe wie am Handy (kurzer Text 38)', Math.abs(tx.size - 38 * k) < 0.6 && tx.fits, JSON.stringify({ ...tx, soll: 38 * k }));
    await page.key('ArrowRight');
    tx = await shown('Groß! 🎉');
    await hold();
    check('textScale 2: doppelt so groß, Zeilenhöhe 1,2', Math.abs(tx.size - 76 * k) < 0.6 && Math.abs(tx.line - 1.2 * tx.size) < 0.6 && tx.fits, JSON.stringify({ ...tx, soll: 76 * k }));
    await page.shot(shots, 'textstatus-gross');
    await page.shot(shots, 'textstatus-gross', true);
    await page.key('ArrowRight');
    tx = await shown(long);
    await hold();
    check('textScale 4, passt nicht: kleiner statt abgeschnitten (höchstens bis zur Hälfte)', tx.fits && tx.size < 24 * 4 * k && tx.size >= 24 * 0.5 * k - 0.6, JSON.stringify({ ...tx, gewuenscht: 96 * k }));
    await page.shot(shots, 'textstatus-angepasst');
    await page.shot(shots, 'textstatus-angepasst', true);
    // Kleineres Fenster: Der Rahmen schrumpft, der Text passt sich an und bleibt ganz sichtbar. Angepasst wird im
    // ResizeObserver, also mit dem nächsten Bild – vorher kann die Abfrage schon die neue Breite mit der alten Schrift
    // sehen. Deshalb auf den angepassten Stand warten.
    await page.send('Emulation.setDeviceMetricsOverride', { width: 900, height: 480, deviceScaleFactor: 1, mobile: false });
    const adapted = (i) => !!i && i.width < tx.width && i.fits && i.size < tx.size;
    const small = await waitFor('angepasst nach dem Verkleinern', async () => {
      const i = await textInfo();
      return adapted(i) ? i : null;
    }).catch(() => textInfo());
    check('Kleineres Fenster: Text wird kleiner und bleibt ganz sichtbar', adapted(small), JSON.stringify(small));
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1100, height: 720, deviceScaleFactor: 1, mobile: false });
    await page.key('Escape');

    check('Für Zitate wurden nur Status, Ansichten und Gesehen angefragt (und das eine Löschen)', sim.rpcs.filter((r) => /^story/.test(r.t)).every((r) => ['stories', 'storySeen', 'storyViews', 'storyMedia', 'storyDelete'].includes(r.t)));

    // Bild aus der Zwischenablage als Status (Strg+V): in der Status-Übersicht, im Textstatus (Text wird Bildunterschrift)
    // und im Foto-Dialog (ersetzt das Bild). Die echte Zwischenablage bleibt unberührt – nur Einfügen-Ereignisse mit eigenem
    // Inhalt, der Knopf „Einfügen“ wird nur gesucht, nicht gedrückt.
    const pasteImage = (target, w, h) => page.eval(`(async () => {
      const c = document.createElement('canvas'); c.width = ${w}; c.height = ${h};
      const g = c.getContext('2d'); g.fillStyle = '#3a6'; g.fillRect(0, 0, ${w}, ${h});
      const blob = await new Promise((r) => c.toBlob(r, 'image/png'));
      const dt = new DataTransfer(); dt.items.add(new File([blob], 'image.png', { type: 'image/png' }));
      const el = ${target};
      el.dispatchEvent(new ClipboardEvent('paste', { clipboardData: dt, bubbles: true, cancelable: true }));
    })()`);
    // Foto-Status in der Sendeansicht (sendview.js): Bild in der Mitte, Bildunterschrift unten.
    const photoDialog = (w) => waitFor(`Foto-Dialog (${w} px)`, () => page.eval(`(() => {
      const img = document.querySelector('.send-dialog.sd-status .sd-stage img');
      if (!img?.complete || img.naturalWidth !== ${w}) return null;
      return { w: img.naturalWidth, caption: document.querySelector('.send-dialog .sd-caption').value };
    })()`), 5000).catch(() => null);
    await page.eval("S.sideMode = 'status'; renderSidebar(); document.activeElement?.blur()");
    await waitFor('Status-Übersicht', () => page.eval("!!document.querySelector('#sidebar .my-status')"));
    // Neuer Status wie bei WhatsApp Web: „+“ oben öffnet ein Menü – ebenso ein Klick auf „Mein Status“ ohne eigenen Status.
    await page.eval("document.querySelector('#sidebar .side-head .status-add').click()");
    const addMenu = await page.eval("[...document.querySelectorAll('.menu.status-add-menu:not(.leaving) button')].map((b) => b.textContent)");
    // „Fotos & Videos“ ab Stufe 18 (Video-Status), sonst „Foto“.
    check('Status-Übersicht: „+“ öffnet Foto (bzw. Fotos & Videos), „Text“, „Aus der Zwischenablage“', /^(Foto|Fotos & Videos)\|Text\|Aus der Zwischenablage$/.test(addMenu.join('|')), addMenu.join('|'));
    await page.eval('closeFloating()');
    await sleep(200);
    const ownMenu = await page.eval("(() => { const mine = S.stories?.some((a) => a.mine); document.querySelector('#sidebar .my-status .story-add-badge').click(); return { mine, open: !!document.querySelector('.menu.status-add-menu:not(.leaving)') }; })()");
    check('… ebenso das „+“ am Bild von „Mein Status“', ownMenu.open, JSON.stringify(ownMenu));
    await page.eval('closeFloating()');
    await sleep(200);
    // Ohne eigenen Status öffnet ein Klick auf die Zeile „Mein Status“ dasselbe Menü – und es bleibt offen (der Klick lief
    // früher bis zum Dokument weiter und schloss es sofort wieder).
    const rowMenu = await page.eval(`(async () => {
      const saved = S.stories;
      S.stories = (S.stories || []).filter((a) => !a.mine);
      renderSidebar();
      document.querySelector('#sidebar .my-status').click();
      await new Promise((r) => setTimeout(r, 300));
      const items = [...document.querySelectorAll('.menu.status-add-menu:not(.leaving) button')].map((b) => b.textContent);
      closeFloating();
      S.stories = saved;
      renderSidebar();
      return items;
    })()`);
    check('… und ein Klick auf „Mein Status“ ohne eigenen Status: Menü bleibt offen', rowMenu.length === 3, JSON.stringify(rowMenu));
    await sleep(200);
    await page.shot(shots, 'status-einfuegen');
    await page.shot(shots, 'status-einfuegen', true);
    await page.eval(`(() => { const dt = new DataTransfer(); dt.setData('text/plain', 'nur Text'); document.body.dispatchEvent(new ClipboardEvent('paste', { clipboardData: dt, bubbles: true, cancelable: true })); })()`);
    await sleep(300);
    check('Text eingefügt: kein Dialog', !(await page.eval("!!document.querySelector('.overlay, .send-dialog')")));
    await pasteImage('document.body', 64, 48);
    let pd = await photoDialog(64);
    check('Strg+V in der Status-Übersicht: Foto-Dialog mit dem Bild', !!pd, JSON.stringify(pd));
    await page.eval(`(() => { const c = document.querySelector('.send-dialog .sd-caption'); c.value = 'Vom Bildschirm 📸'; c.dispatchEvent(new Event('input')); document.querySelector('.send-dialog .send').click(); })()`);
    const posted = await waitFor('Status gepostet', () => sim.rpcs.find((r) => r.t === 'storyPost'), 10000).catch(() => null);
    const bytes = posted ? Buffer.concat(sim.uploads.get(posted.upload) || []) : Buffer.alloc(0);
    check('… gepostet mit Bildunterschrift und dem eingefügten PNG', posted?.caption === 'Vom Bildschirm 📸' && bytes.subarray(1, 4).toString() === 'PNG' && posted.size === bytes.length, JSON.stringify({ caption: posted?.caption, size: posted?.size, bytes: bytes.length }));
    await page.eval('textStatusDialog()');
    await page.eval(`(() => { const x = document.querySelector('.story-text-input'); x.value = 'Gruß aus dem Büro'; })()`);
    await pasteImage("document.querySelector('.story-text-input')", 40, 30);
    pd = await photoDialog(40);
    check('Bild im Textstatus eingefügt: Foto-Dialog, Text als Bildunterschrift', pd?.caption === 'Gruß aus dem Büro' && (await page.eval("!document.querySelector('.overlay:not(.leaving)') && document.querySelectorAll('.send-dialog').length === 1")), JSON.stringify(pd));
    await pasteImage("document.querySelector('.send-dialog .sd-caption')", 32, 32);
    pd = await photoDialog(32);
    check('Bild im Foto-Dialog eingefügt: ersetzt das Bild, Bildunterschrift bleibt', pd?.caption === 'Gruß aus dem Büro', JSON.stringify(pd));
    await page.shot(shots, 'status-eingefuegt');
    await page.eval("document.querySelector('.send-dialog .sd-head .icon-btn').click()");
    check('Abbrechen: nichts weiter gepostet', sim.rpcs.filter((r) => r.t === 'storyPost').length === 1);

    // ------------------------------------------------------------ Ziehen & Ablegen in der Status-Übersicht
    const dragFiles = (target, type, files) => page.eval(`(async () => {
      const dt = new DataTransfer();
      for (const [name, mime, w, h] of ${JSON.stringify(files)}) {
        let blob = new Blob(['Hallo'], { type: mime });
        if (mime === 'image/png') {
          const c = document.createElement('canvas'); c.width = w; c.height = h;
          c.getContext('2d').fillRect(0, 0, w, h);
          blob = await new Promise((r) => c.toBlob(r, 'image/png'));
        }
        dt.items.add(new File([blob], name, { type: mime }));
      }
      ${target}.dispatchEvent(new DragEvent('${type}', { dataTransfer: dt, bubbles: true, cancelable: true }));
      return !!document.querySelector('.status-drop-hint');
    })()`);
    await page.eval("showSection('status')");
    await waitFor('Status-Übersicht', () => page.eval("!!document.querySelector('#sidebar .my-status')"));
    const hinted = await dragFiles("document.querySelector('#sidebar .chat-list')", 'dragover', [['foto.png', 'image/png', 56, 42]]);
    check('Datei über die Status-Liste gezogen: Hinweis „… hier ablegen für einen neuen Status“', hinted && /hier ablegen für einen neuen Status/.test(await page.eval("document.querySelector('#sidebar .status-drop-hint')?.textContent || ''")));
    await page.shot(shots, 'status-ablegen');
    await dragFiles("document.querySelector('#sidebar .chat-list')", 'drop', [['foto.png', 'image/png', 56, 42]]);
    pd = await photoDialog(56);
    check('… abgelegt: Foto-Dialog mit dem Bild, der Hinweis ist weg', !!pd && !(await page.eval("!!document.querySelector('.status-drop-hint')")), JSON.stringify(pd));
    await page.eval("document.querySelector('.send-dialog .sd-head .icon-btn').click()");
    await waitFor('Dialog zu', () => page.eval("!document.querySelector('.send-dialog')"), 3000).catch(() => null);
    await dragFiles("document.querySelector('#sidebar .chat-list')", 'drop', [['notiz.txt', 'text/plain']]);
    await sleep(300);
    check('… eine Textdatei: kein Dialog, nur der Hinweis „Nur Fotos …“', !(await page.eval("!!document.querySelector('.send-dialog')")) && /Nur Fotos/.test(await page.eval("document.getElementById('toast')?.textContent || ''")), await page.eval("document.getElementById('toast')?.textContent || ''"));
    const chatOpen = await page.eval('S.open');
    const convHint = chatOpen ? await dragFiles("document.querySelector('#conversation')", 'dragover', [['foto.png', 'image/png', 8, 8]]) : false;
    check('… über einem offenen Chat daneben kein Status-Hinweis (der Chat nimmt die Datei selbst)', !convHint, String(chatOpen));
    await dragFiles("document.querySelector('#sidebar .chat-list')", 'dragleave', []);
    await page.eval("document.querySelectorAll('.status-drop-hint').forEach((el) => el.remove())");
    check('Ablegen: nichts gepostet', sim.rpcs.filter((r) => r.t === 'storyPost').length === 1);

    // ------------------------------------------------------------ Status-Datenschutz (Stufe 18)
    await page.eval("showSection('status')");
    await waitFor('Status-Übersicht', () => page.eval("!!document.querySelector('#sidebar .my-status')"));
    await page.eval("document.querySelector('#sidebar .side-head .icon-btn').click()");
    await waitFor('Menü ⋮', () => page.eval("!!document.querySelector('.menu.status-more-menu button')"), 3000);
    await page.eval("document.querySelector('.menu.status-more-menu button').click()");
    const privacy = await waitFor('Status-Datenschutz', () => page.eval("(() => { const rows = [...document.querySelectorAll('.sp-dialog .sp-row')]; return rows.length === 3 ? rows.map((r) => [r.querySelector('.set-title').textContent, r.querySelector('input').checked]) : null; })()"), 5000).catch(() => null);
    check('Status-Datenschutz: Meine Kontakte (gewählt), … außer, Nur teilen mit', JSON.stringify(privacy) === JSON.stringify([['Meine Kontakte', true], ['Meine Kontakte außer …', false], ['Nur teilen mit …', false]]), JSON.stringify(privacy));
    await page.shot(shots, 'status-datenschutz');
    await page.eval("document.querySelectorAll('.sp-dialog .sp-row input')[2].click()");
    await waitFor('Kontakte wählen', () => page.eval("!!document.querySelector('.dialog.pick .pick-row input')"), 5000);
    const chosenKey = await page.eval("(() => { const row = document.querySelector('.dialog.pick .pick-row'); row.querySelector('input').click(); return S.contacts?.find((c) => c.name === row.querySelector('.pick-title').firstChild.textContent)?.key || null; })()");
    await page.eval("document.querySelector('.dialog.pick .send').click()");
    const set = await waitFor('storyPrivacySet', () => sim.rpcs.find((r) => r.t === 'storyPrivacySet'), 5000).catch(() => null);
    check('… „Nur teilen mit“ + ein Kontakt: gespeichert auf dem Handy', set?.mode === 'only' && set.only?.length === 1 && (!chosenKey || set.only[0] === chosenKey), JSON.stringify(set));
    await pasteImage('document.body', 64, 48);
    await photoDialog(64);
    const pill = await waitFor('Pille', () => page.eval("document.querySelector('.send-dialog .sd-audience .sd-pill')?.textContent"), 5000).catch(() => null);
    check('… die Sendeansicht sagt „Status (nur 1)“', pill === 'Status (nur 1)', String(pill));
    await page.eval("document.querySelector('.send-dialog .sd-head .icon-btn').click()");

    // ------------------------------------------------------------ Video-Status zuschneiden (Stufe 19)
    const clip = path.join(dir, 'status-12s.mp4');
    require('node:child_process').execFileSync('ffmpeg', ['-v', 'error', '-y', '-f', 'lavfi', '-i', 'testsrc2=size=320x240:rate=10:duration=12', '-pix_fmt', 'yuv420p', '-c:v', 'libx264', '-preset', 'ultrafast', clip]);
    await page.eval(`(async () => { const [f] = await api.registerPaths(${JSON.stringify([clip])}); openSendView({ items: [attachment(f)], status: true }); })()`);
    await waitFor('Video in der Vorschau', () => page.eval("(() => { const v = document.querySelector('.send-dialog .lp video'); return !!v && v.readyState >= 1; })()"), 8000);
    check('Video-Status: eigener Player (ohne Steuerleiste des Browsers)', await page.eval("(() => { const v = document.querySelector('.send-dialog .lp video'); return !v.controls && !!document.querySelector('.send-dialog .lp-bar .lp-seek'); })()"));
    await page.eval("[...document.querySelectorAll('.send-dialog .sd-tools .icon-btn')].find((b) => b.getAttribute('aria-label') === t('video_trim')).click()");
    await waitFor('Editor', () => page.eval("/^0:00 – 0:12/.test(document.querySelector('.trim-info')?.textContent || '')"), 8000);
    // Anfang mit Umschalt+→ um 5 s nach hinten, Ende mit ← um 0,5 s nach vorn.
    await page.eval("(() => { const s = document.querySelector('.trim-handle.start'); s.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowRight', shiftKey: true, bubbles: true })); const e = document.querySelector('.trim-handle.end'); e.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowLeft', bubbles: true })); })()");
    const trimText = await page.eval("document.querySelector('.trim-info').textContent");
    check('Editor: Anfang 0:05, Ende 0:11,5, Länge 0:06,5 (auf Zehntel)', /^0:05 – 0:11,5 · 0:06,5/.test(trimText), trimText);
    // „Fertig“ oben rechts in der Kopfzeile, nicht in einer zweiten Zeile hinter der Vorschau.
    const doneSpot = await page.eval(`(() => {
      const head = document.querySelector('.send-dialog .sd-head').getBoundingClientRect();
      const done = document.querySelector('.send-dialog .sd-done').getBoundingClientRect();
      const view = document.querySelector('.trim-view').getBoundingClientRect();
      return { inHead: done.top >= head.top && done.bottom <= head.bottom, right: done.right > head.right - 80, aboveView: done.bottom <= view.top + 1 };
    })()`);
    check('… „Fertig“ oben rechts in der Kopfzeile, über der Vorschau', doneSpot.inHead && doneSpot.right && doneSpot.aboveView, JSON.stringify(doneSpot));
    await page.shot(shots, 'zuschneiden');
    await page.shot(shots, 'video-zuschneiden');
    await page.eval("document.querySelector('.send-dialog .sd-done').click()");
    check('… übernommen: Vorschaubild als bearbeitet markiert', await page.eval("!!document.querySelector('.send-dialog .sd-thumb.edited')"));
    await page.eval("showSection('status')");
    await page.eval("document.querySelector('.send-dialog .send').click()");
    // Wie in der App: Ring an „Mein Status“ und „Wird hochgeladen … %“ bzw. „Wird gesendet … %“, solange er unterwegs ist.
    const ring = await waitFor('Fortschritt an „Mein Status“', () => page.eval("(() => { const r = document.querySelector('#sidebar .my-status .story-ring.upload'); return r ? { p: r.style.getPropertyValue('--p'), text: document.querySelector('#sidebar .my-status .preview').textContent } : null; })()"), 8000).catch(() => null);
    check('Status unterwegs: Ring an „Mein Status“ mit Prozent', !!ring && ring.p !== '' && /^Wird (hochgeladen|gesendet) … \d+ %$/.test(ring.text), JSON.stringify(ring));
    const videoPost = await waitFor('Video-Status gepostet', () => sim.rpcs.find((r) => r.t === 'storyPost' && /^video\//.test(r.mime || '')), 15000).catch(() => null);
    // Großzügig: Nach dem Hochladen schickt das (simulierte) Handy erst noch weiter – unter Last dauert das länger als 8 s.
    await waitFor('Ring weg', () => page.eval("!document.querySelector('#sidebar .my-status .story-ring.upload')"), 15000).catch(() => null);
    check('… danach wieder „Mein Status“ ohne Ring', await page.eval("!document.querySelector('#sidebar .my-status .story-ring.upload')"));
    check('… ans Handy mit mime video/mp4 und trimStartMs 5000, trimEndMs 11500', videoPost?.mime === 'video/mp4' && videoPost.trimStartMs === 5000 && videoPost.trimEndMs === 11500, JSON.stringify(videoPost && { mime: videoPost.mime, trimStartMs: videoPost.trimStartMs, trimEndMs: videoPost.trimEndMs }));

    // ------------------------------------------------------------ Aus dem Status in den Chat (Stufe 20)
    // Wie in der App: Avatar und Name eines fremden Status bzw. „Chat öffnen“ im Menü ⋮ führen in den Chat mit dem
    // Verfasser; solange Menü, Rückfrage oder die Suche nach dem Chat laufen, hält der Status an.
    // Unsichtbares Fenster: Fokus vortäuschen, sonst kommen Tasten an Knöpfen nicht an.
    await page.send('Emulation.setFocusEmulationEnabled', { enabled: true });
    const t0 = Date.now();
    sim.state.muted = false;
    sim.state.lucas = [sim.story('lucas-2', { text: 'Grillen heute Abend? 🔥', background: '#1F7A72', created: t0 - 5 * 60000 })];
    sim.state.gerda = [sim.story('gerda-0', { text: 'Grüße aus dem Garten 🌻', background: '#E65100', created: t0 - 3 * 60000, network: 'whatsapp', netLabel: 'WhatsApp', canLike: false, viewed: false })];
    await page.eval('loadStories()');
    await waitFor('Status von Lucas und Gerda', () => page.eval("['lucas-2', 'gerda-0'].every((id) => (S.stories || []).some((a) => a.stories.some((s) => s.id === id)))"));
    const head = () =>
      page.eval(
        "(() => { const v = document.querySelector('.story-viewer'); if (!v) return null; const a = v.querySelector('.sv-author'); const more = v.querySelector('.sv-more'); return { who: v.querySelector('.sv-who b')?.textContent, tag: a?.tagName, title: a?.title || null, more: more ? more.getAttribute('aria-label') : null, busy: a?.getAttribute('aria-busy') || null }; })()",
      );
    const fill = () => page.eval("parseFloat(document.querySelector('.story-viewer .sv-bars .on i')?.style.width || '0')");
    /** Läuft der Status (die Zeit schreitet fort)? Zwei Messungen im Abstand von 350 ms. */
    const running = async () => {
      const a = await fill();
      await sleep(350);
      return (await fill()) > a;
    };
    const viewerOpen = () => page.eval("!!document.querySelector('.story-viewer')");
    const menuItems = () => page.eval("[...document.querySelectorAll('.menu.sv-menu:not(.leaving) button')].map((b) => b.dataset.action + ':' + b.textContent)");
    const openMenu = async () => {
      await page.eval("document.querySelector('.story-viewer .sv-more').click()");
      return waitFor('Menü ⋮', async () => ((await menuItems()).length ? menuItems() : null), 3000);
    };
    /** Liegt das Element obenauf (nicht verdeckt, etwa vom Betrachter)? */
    const onTop = (sel) =>
      page.eval(`(() => { const el = document.querySelector(${JSON.stringify(sel)}); if (!el) return false; const r = el.getBoundingClientRect(); const hit = document.elementFromPoint(r.left + r.width / 2, r.top + r.height / 2); return !!hit && el.contains(hit); })()`);
    const shownBy = (who) => waitFor(`Status von ${who}`, async () => (await head())?.who === who);

    // Eigener Status: nur Anzeige, kein Menü ⋮.
    await page.eval('openStoryViewer(S.stories.find((a) => a.mine).key)');
    let hd = await shownBy('Mein Status').then(head);
    check('Eigener Status: Avatar und Name nur Anzeige, ohne Menü ⋮', hd.tag === 'DIV' && hd.title === null && hd.more === null, JSON.stringify(hd));
    await page.key('Escape');

    // Lucas (MeshUp-Kontakt): Avatar und Name sind ein Knopf „Chat öffnen“, daneben ⋮.
    await page.eval("closeChat(); showSection('status')");
    await page.eval(`openStoryViewer('${sim.lucas}')`);
    hd = await shownBy('Lucas Brandt').then(head);
    check('Fremder Status: Avatar und Name als Knopf „Chat öffnen“, daneben ⋮ (Menü)', hd.tag === 'BUTTON' && hd.title === 'Chat öffnen' && hd.more === 'Menü', JSON.stringify(hd));
    check('… der Status läuft', await running());
    await page.shot(shots, 'status-kopf');
    await page.shot(shots, 'status-kopf', true);

    // Menü ⋮ wie in der App; solange es offen ist, hält der Status an.
    let items = await openMenu();
    check('Menü ⋮: „Chat öffnen“ und „Stummschalten“', JSON.stringify(items) === JSON.stringify(['chat:Chat öffnen', 'mute:Stummschalten']), JSON.stringify(items));
    check('… über dem Betrachter (nicht verdeckt)', await onTop('.menu.sv-menu'));
    check('… solange offen, hält der Status an', !(await running()));
    await page.shot(shots, 'status-menue');
    await page.shot(shots, 'status-menue', true);
    await page.key('Home');
    const first = await page.eval('document.activeElement?.dataset?.action || null');
    await page.key('ArrowDown');
    const second = await page.eval('document.activeElement?.dataset?.action || null');
    check('… Pos1 und Pfeiltasten wählen die Einträge', first === 'chat' && second === 'mute', `${first} → ${second}`);
    await page.key('Escape');
    check(
      'Escape schließt nur das Menü (Fokus zurück auf ⋮), der Betrachter bleibt',
      (await menuItems()).length === 0 && (await viewerOpen()) && (await page.eval("!!document.activeElement?.classList.contains('sv-more')")),
    );
    check('… und der Status läuft weiter', await running());

    // Klick daneben (auf den Status): schließt nur das Menü, blättert nicht weiter.
    await openMenu();
    await page.eval(
      "(() => { const st = document.querySelector('.story-viewer .sv-stage'); st.dispatchEvent(new PointerEvent('pointerdown', { bubbles: true })); st.dispatchEvent(new PointerEvent('pointerup', { bubbles: true, clientX: 99999 })); st.dispatchEvent(new MouseEvent('click', { bubbles: true })); })()",
    );
    await sleep(150);
    check('Klick neben das Menü: nur das Menü zu, kein Weiterblättern', (await menuItems()).length === 0 && (await head())?.who === 'Lucas Brandt' && (await running()));

    // Stummschalten aus dem Menü: Rückfrage über dem Betrachter, solange hält der Status an.
    await openMenu();
    await page.eval("document.querySelector('.menu.sv-menu button[data-action=\"mute\"]').click()");
    const muteTitle = await waitFor('Rückfrage', () => page.eval("document.querySelector('.overlay:not(.leaving) .dialog h3')?.textContent || null"), 3000);
    check('„Stummschalten“: Rückfrage wie in der Liste', muteTitle === 'Status von Lucas Brandt stummschalten?', muteTitle);
    check('… über dem Betrachter (nicht verdeckt)', await onTop('.overlay .dialog'));
    check('… solange hält der Status an', !(await running()));
    await page.shot(shots, 'status-stummschalten');
    await page.eval("[...document.querySelectorAll('.overlay .dialog button')].pop().click()");
    const muted = await waitFor('storyMute', () => sim.rpcs.some((r) => r.t === 'storyMute' && r.key === sim.lucas && r.muted === true), 3000).catch(() => false);
    check('… bestätigt: ans Handy (storyMute), der Status läuft weiter', muted && (await running()));
    items = await openMenu();
    check('… danach im Menü „Stummschaltung aufheben“', items[1] === 'unmute:Stummschaltung aufheben', JSON.stringify(items));
    // Escape in der Rückfrage schließt nur sie – nicht den Betrachter dahinter.
    await page.eval("document.querySelector('.menu.sv-menu button[data-action=\"unmute\"]').click()");
    await waitFor('Rückfrage', () => page.eval("!!document.querySelector('.overlay:not(.leaving) .dialog')"), 3000);
    await page.key('Escape');
    check(
      'Escape in der Rückfrage: nur sie zu, der Status läuft weiter',
      !(await page.eval("!!document.querySelector('.overlay:not(.leaving)')")) && (await viewerOpen()) && (await running()) && !sim.rpcs.some((r) => r.t === 'storyMute' && r.muted === false),
    );

    // Klick auf Avatar und Name: Das Handy sucht den Chat (hier 1,2 s) – so lange hält der Status an, dann schließt der
    // Betrachter, und der Chat mit Lucas ist offen, links die Chats.
    sim.state.chatDelayMs = 1200;
    await page.eval("document.querySelector('.story-viewer .sv-author').click()");
    await sleep(150);
    hd = await head();
    check('Klick auf Avatar und Name: Status hält an, solange das Handy den Chat sucht', hd?.busy === 'true' && !(await running()), JSON.stringify(hd));
    await page.shot(shots, 'status-chat-suchen');
    await waitFor('Betrachter zu', async () => !(await viewerOpen()), 5000).catch(() => null);
    let opened = await page.eval('({ viewer: !!document.querySelector(".story-viewer"), open: S.open, side: S.sideMode })');
    check('… dann zu, der Chat mit Lucas ist offen (links die Chats)', !opened.viewer && opened.open === 'aa11' && opened.side === 'chats', JSON.stringify(opened));
    check('… gefragt mit storyChat {story}', sim.rpcs.some((r) => r.t === 'storyChat' && r.story === 'lucas-2'));
    sim.state.chatDelayMs = 0;

    // Per Tastatur: Fokus auf Avatar und Name, Enter öffnet den Chat.
    await page.eval('closeChat()');
    await page.eval(`openStoryViewer('${sim.lucas}')`);
    await shownBy('Lucas Brandt');
    await page.eval("document.querySelector('.story-viewer .sv-author').focus()");
    check('Avatar und Name per Tastatur erreichbar', await page.eval("document.activeElement?.classList.contains('sv-author') && document.activeElement.tabIndex === 0"));
    await page.key('Enter');
    await waitFor('Betrachter zu', async () => !(await viewerOpen()), 5000).catch(() => null);
    check('… Enter öffnet den Chat', !(await viewerOpen()) && (await page.eval('S.open')) === 'aa11');

    // Oma Gerda (über WhatsApp): Antwortet die Bridge nicht, gibt es einen Hinweis, und der Status läuft weiter.
    sim.state.bridgeDown = true;
    await page.eval('closeChat()');
    await page.eval(`openStoryViewer('${sim.gerda}')`);
    hd = await shownBy('Oma Gerda').then(head);
    check('Status aus WhatsApp: ebenfalls „Chat öffnen“ (Stufe 20)', hd.tag === 'BUTTON' && hd.title === 'Chat öffnen' && hd.more === 'Menü', JSON.stringify(hd));
    items = await openMenu();
    check('… Menü mit „Chat öffnen“ und „Stummschalten“', JSON.stringify(items) === JSON.stringify(['chat:Chat öffnen', 'mute:Stummschalten']), JSON.stringify(items));
    await clearToasts();
    await page.eval("document.querySelector('.menu.sv-menu button[data-action=\"chat\"]').click()");
    await waitFor('Hinweis', async () => (await toasts()).length > 0, 5000).catch(() => null);
    check('Bridge antwortet nicht: Hinweis „Chat konnte nicht geöffnet werden“, der Betrachter bleibt', (await toasts())[0] === 'Chat konnte nicht geöffnet werden' && (await viewerOpen()), JSON.stringify(await toasts()));
    check('… und der Status läuft weiter', await running());
    await page.shot(shots, 'status-chat-fehler');
    // Wieder erreichbar: Der Einzelchat in WhatsApp entsteht, der Betrachter schließt, der Chat ist offen.
    sim.state.bridgeDown = false;
    await page.eval("document.querySelector('.story-viewer .sv-author').click()");
    await waitFor('Betrachter zu', async () => !(await viewerOpen()), 5000).catch(() => null);
    await waitFor('Netz-Chat in der Liste', () => page.eval("S.chats.some((c) => c.id === 'wa-gerda')"), 3000).catch(() => null);
    opened = await page.eval("({ viewer: !!document.querySelector('.story-viewer'), open: S.open, net: S.chats.find((c) => c.id === 'wa-gerda')?.network || null })");
    check('… erreichbar: Einzelchat in WhatsApp angelegt und offen', !opened.viewer && opened.open === 'wa-gerda' && opened.net === 'whatsapp', JSON.stringify(opened));

    // ------------------------------------------------------------ Älteres Handy (Stufe 19): ohne „storyChat“
    phone.close();
    await waitFor('getrennt', () => page.eval('S.app?.connected === false'), 15000);
    await connect(null, 19);
    await waitFor('Stufe 19', () => page.eval('S.app?.connected === true && S.app?.phoneApi === 19'), 15000);
    await page.eval('closeChat(); loadStories()');
    await waitFor('Status geladen', () => page.eval(`(S.stories || []).some((a) => a.key === '${sim.gerda}')`));
    const storyChats = sim.rpcs.filter((r) => r.t === 'storyChat').length;
    // Status aus WhatsApp: kein Weg in den Chat – nur Anzeige, im Menü nur Stummschalten.
    await page.eval(`openStoryViewer('${sim.gerda}')`);
    hd = await shownBy('Oma Gerda').then(head);
    check('Älteres Handy, Status aus WhatsApp: Avatar und Name nur Anzeige', hd.tag === 'DIV' && hd.title === null && hd.more === 'Menü', JSON.stringify(hd));
    items = await openMenu();
    check('… im Menü nur „Stummschalten“', JSON.stringify(items) === JSON.stringify(['mute:Stummschalten']), JSON.stringify(items));
    await page.key('Escape');
    await page.key('Escape');
    // MeshUp-Kontakt: über „startChat“ mit dem Schlüssel.
    await page.eval(`openStoryViewer('${sim.lucas}')`);
    hd = await shownBy('Lucas Brandt').then(head);
    check('Älteres Handy, MeshUp-Kontakt: Avatar und Name trotzdem „Chat öffnen“', hd.tag === 'BUTTON' && hd.title === 'Chat öffnen', JSON.stringify(hd));
    await page.eval("document.querySelector('.story-viewer .sv-author').click()");
    await waitFor('Betrachter zu', async () => !(await viewerOpen()), 5000).catch(() => null);
    opened = await page.eval("({ viewer: !!document.querySelector('.story-viewer'), open: S.open })");
    check(
      '… über startChat {key}, ohne storyChat – der Chat mit Lucas ist offen',
      !opened.viewer && opened.open === 'aa11' && sim.rpcs.some((r) => r.t === 'startChat' && r.key === sim.lucas) && sim.rpcs.filter((r) => r.t === 'storyChat').length === storyChats,
      JSON.stringify(opened),
    );

    // ------------------------------------------------------------ Linkvorschau über einem Foto ausblenden
    // Über Foto und Video verdeckt die Linkkarte das Bild: „×“ blendet sie aus – nur bis der Status das nächste Mal gezeigt
    // wird; es öffnet weder den Link noch blättert es. Am Textstatus (Karte unter dem Text) gibt es kein „×“.
    const linkOf = { url: 'https://example.org/seite', title: 'Beispielseite', description: 'Eine Beschreibung', imageId: null };
    sim.state.lucas = [
      sim.story('lucas-link', { kind: 0, hasMedia: true, w: 800, h: 600, text: 'Schau mal https://example.org/seite', link: linkOf }),
      sim.story('lucas-textlink', { text: 'Lies https://example.org/seite', background: '#1F7A72', link: linkOf }),
    ];
    await page.eval('closeChat(); loadStories()');
    await waitFor('Status mit Link geladen', () => page.eval("(S.stories || []).some((a) => a.stories.some((s) => s.id === 'lucas-link'))"));
    const linkCard = () =>
      page.eval(
        "(() => { const v = document.querySelector('.story-viewer'); if (!v) return null; const c = v.querySelector('.sv-foot .sv-link'); const t = v.querySelector('.sv-text .sv-link'); const x = c?.querySelector('.sv-link-hide'); const on = [...v.querySelectorAll('.sv-bars .sv-seg')].findIndex((b) => b.classList.contains('on') || b.classList.contains('active')); return { card: !!c, hide: !!x, label: x?.getAttribute('aria-label') || null, inside: !!x && x.getBoundingClientRect().right <= c.getBoundingClientRect().right && x.getBoundingClientRect().top >= c.getBoundingClientRect().top, capLink: !!v.querySelector('.sv-caption a[data-url]'), textCard: !!t, textHide: !!t?.querySelector('.sv-link-hide'), on }; })()",
      );
    await page.eval(`openStoryViewer('${sim.lucas}')`);
    let lc = await waitFor('Foto-Status mit Linkkarte', async () => { const x = await linkCard(); return x?.card ? x : null; }, 5000).catch(() => linkCard());
    check('Foto-Status mit Link: Karte über der Bildunterschrift, mit „×“ „Linkvorschau ausblenden“ in der Karte', !!lc && lc.card && lc.hide && lc.label === 'Linkvorschau ausblenden' && lc.inside && lc.capLink, JSON.stringify(lc));
    await page.shot(shots, 'linkkarte');
    await page.eval("document.querySelector('.story-viewer .sv-link-hide').click()");
    lc = await linkCard();
    check('… „×“ blendet die Karte aus: Betrachter bleibt beim selben Status, der Link in der Bildunterschrift bleibt', !!lc && !lc.card && lc.capLink && !lc.textCard, JSON.stringify(lc));
    await page.shot(shots, 'linkkarte-aus');
    await page.eval("document.querySelector('.sv-nav.next').click()");
    lc = await waitFor('Textstatus mit Linkkarte', async () => { const x = await linkCard(); return x?.textCard ? x : null; }, 5000).catch(() => linkCard());
    check('Textstatus mit Link: Karte unter dem Text, ohne „×“', !!lc && lc.textCard && !lc.textHide, JSON.stringify(lc));
    await page.eval("document.querySelector('.sv-nav.prev').click()");
    lc = await waitFor('zurück beim Foto-Status', async () => { const x = await linkCard(); return x?.card ? x : null; }, 5000).catch(() => linkCard());
    check('… beim nächsten Anzeigen ist die Karte wieder da (nur vorübergehend ausgeblendet)', !!lc && lc.card && lc.hide, JSON.stringify(lc));
    await page.key('Escape');
    await waitFor('Betrachter zu', async () => !(await viewerOpen()), 5000).catch(() => null);

    // ------------------------------------------------------------ Textstatus schreiben wie in der App
    // Älteres Handy (Stufe 19): der Editor in voller Größe, die Größenwahl gesperrt, „storyPost“ ohne textScale.
    const editor = () => page.eval("(() => { const d = document.querySelector('.ts-dialog'); if (!d) return null; const f = d.querySelector('.ts-frame').getBoundingClientRect(); const x = d.querySelector('.story-text-input'); const r = x.getBoundingClientRect(); const size = [...d.querySelectorAll('.ts-top .ste-round')].filter((b) => b.querySelector('.ts-glyph.small, .ts-glyph.large')); return { w: Math.round(f.width), h: Math.round(f.height), bg: getComputedStyle(d.querySelector('.ts-frame')).backgroundColor, font: parseFloat(getComputedStyle(x).fontSize), cls: x.className, mid: Math.abs((r.top + r.bottom) / 2 - (f.top + f.bottom) / 2) < 2, inside: r.top >= f.top + 96 * f.width / 400 - 1 && r.bottom <= f.bottom - 96 * f.width / 400 + 1, send: !d.querySelector('.ts-send').hidden, sizeOff: size.map((b) => b.disabled), pills: [...d.querySelectorAll('.sd-pill')].map((b) => b.textContent), focus: document.activeElement === x }; })()");
    const typeStatus = (text) => page.eval(`(() => { const x = document.querySelector('.story-text-input'); x.value = ${JSON.stringify(text)}; x.dispatchEvent(new Event('input')); })()`);
    const textPosts = () => sim.rpcs.filter((r) => r.t === 'storyPost' && r.text);
    await page.eval("showSection('status'); textStatusDialog()");
    let ed = await waitFor('Textstatus-Editor', async () => (await editor()) || null, 3000).catch(() => null);
    check('Textstatus: Editor in voller Größe im Rahmen des Betrachters (9:16), nicht als kleiner Dialog', !!ed && ed.h >= 600 && Math.abs(ed.w / ed.h - 9 / 16) < 0.01 && !(await page.eval("!!document.querySelector('.story-dialog, .overlay:not(.leaving)')")), JSON.stringify(ed));
    check('… Feld hat den Fokus, Hinweis in der Größe wie in der App (38 auf 400 breit), kein Senden-Knopf ohne Text', ed.focus && Math.abs(ed.font - (38 * ed.w) / 400) < 0.6 && !ed.send && ed.mid, JSON.stringify(ed));
    check('… unten wer ihn sieht; Größenwahl gesperrt (älteres Handy)', /^Status \(/.test(ed.pills[0]) && JSON.stringify(ed.sizeOff) === '[true,true]', JSON.stringify(ed));
    await typeStatus('Kurz');
    ed = await editor();
    check('… Text mittig in der Größe des fertigen Status, Senden-Knopf da', ed.send && ed.mid && Math.abs(ed.font - (38 * ed.w) / 400) < 0.6, JSON.stringify(ed));
    await typeStatus('Ein etwas längerer Status, der über mehrere Zeilen geht und deshalb kleiner gesetzt wird.');
    ed = await editor();
    check('… längerer Text automatisch kleiner (30 auf 400 breit)', Math.abs(ed.font - (30 * ed.w) / 400) < 0.6 && ed.mid && ed.inside, JSON.stringify(ed));
    await typeStatus('Zeile\n'.repeat(35).trim());
    ed = await editor();
    check('… zu viel für die Fläche: kleiner statt abgeschnitten', ed.font < (19 * ed.w) / 400 - 0.5 && ed.inside, JSON.stringify(ed));
    await typeStatus('Sonne im Büro');
    await page.eval("document.querySelector('.ts-dialog .ts-font').click(); document.querySelector('.ts-dialog .ts-color').click()");
    await sleep(300);
    ed = await editor();
    check('… „T“ wechselt die Schrift, die Palette die Farbe', /font-1/.test(ed.cls) && ed.bg === 'rgb(123, 71, 184)', JSON.stringify(ed));
    await clearToasts();
    await page.shot(shots, 'textstatus-editor');
    await page.key('Escape');
    check('… Esc schließt, nichts gepostet', !(await editor()) && textPosts().length === 0);
    await page.eval('textStatusDialog()');
    await waitFor('Textstatus-Editor', async () => (await editor()) || null, 3000).catch(() => null);
    await typeStatus('Sonne im Büro');
    await page.eval("document.querySelector('.ts-dialog .ts-color').click(); document.querySelector('.ts-dialog .ts-send').click()");
    let textPost = await waitFor('Textstatus gepostet', () => textPosts()[0], 5000).catch(() => null);
    check('… gepostet mit Text, Farbe und Schrift, ohne textScale', textPost?.text === 'Sonne im Büro' && textPost.background === '#7B47B8' && textPost.font === 0 && !('textScale' in textPost) && !(await editor()), JSON.stringify(textPost));

    // Handy ab Stufe 61: Schrift größer bzw. kleiner („A“, Strg+Mausrad) geht als textScale mit.
    phone.close();
    await waitFor('getrennt', () => page.eval('S.app?.connected === false'), 15000);
    await connect(null, 61);
    await waitFor('Stufe 61', () => page.eval('S.app?.connected === true && S.app?.phoneApi === 61'), 15000);
    await page.eval('textStatusDialog()');
    await waitFor('Textstatus-Editor', async () => (await editor()) || null, 3000).catch(() => null);
    await typeStatus('Größer bitte');
    const before = await editor();
    await page.eval("document.querySelector('.ts-dialog .ts-glyph.large').parentElement.click(); document.querySelector('.ts-dialog .ts-glyph.large').parentElement.click()");
    ed = await editor();
    check('Stufe 61: „Schrift größer“ vergrößert (zweimal 1,15)', JSON.stringify(before.sizeOff) === '[false,false]' && Math.abs(ed.font / before.font - 1.15 * 1.15) < 0.01 && ed.mid, JSON.stringify({ before: before.font, now: ed.font }));
    await page.eval("document.querySelector('.ts-dialog .ts-frame').dispatchEvent(new WheelEvent('wheel', { deltaY: 100, ctrlKey: true, bubbles: true, cancelable: true }))");
    const wheeled = await editor();
    check('… Strg+Mausrad nach unten verkleinert', wheeled.font < ed.font - 0.5, JSON.stringify({ before: ed.font, now: wheeled.font }));
    await page.eval("document.querySelector('.ts-dialog .ts-glyph.large').parentElement.click()");
    ed = await editor();
    await page.eval("document.querySelector('.story-text-input').dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', ctrlKey: true, bubbles: true, cancelable: true }))");
    textPost = await waitFor('Textstatus gepostet', () => textPosts()[1], 5000).catch(() => null);
    check('… Strg+Enter postet mit textScale wie gezeigt', textPost?.text === 'Größer bitte' && Math.abs(textPost.textScale - ed.font / before.font) < 0.01 && textPost.textScale > 1, JSON.stringify(textPost));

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
