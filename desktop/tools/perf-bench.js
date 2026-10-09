'use strict';

/**
 * Leistungsmessung der Oberfläche am Computer ohne echtes Handy: Startet MeshUp unsichtbar, koppelt ein simuliertes Handy
 * (phone-sim.js) mit 60 Chats und einem langen Verlauf (600 Nachrichten mit Fotos, Antworten, Reaktionen und
 * Sprachnachrichten über zwei Wochen) und misst über das DevTools-Protokoll:
 *
 *  - Chatliste: Ereignis „chats“ (ein Chat rückt mit neuer Nachricht nach oben) – Hauptthread-Zeit je Ereignis
 *    (Skript, Stil, Layout aus Performance.getMetrics) und neu erzeugte DOM-Knoten,
 *  - Chatwechsel: openChat bis die Nachrichten stehen (samt Anfrage ans Handy), zweiter Wechsel zurück (Zwischenspeicher),
 *  - Ereignis „messages“ im langen Verlauf: nur ein Haken ändert sich bzw. eine neue Nachricht kommt dazu,
 *  - Scrollen durch den langen Verlauf per Mausrad (lädt ältere Seiten nach): Bildabstände (Mittel, 95. Perzentil,
 *    Bilder über 33 ms) und Lange Aufgaben,
 *  - Anfragen ans Handy beim Chatwechsel.
 *
 *   node tools/perf-bench.js --dir <absoluter Datenordner> [--port 47640] [--debug-port 9640] [--json <Datei>] [--label vorher] [--app <anderer desktop-Ordner, etwa ein älterer Stand>] [--verbose]
 *
 * Die Zahlen sind unsichtbar gezeichnet (offscreen) und daher nur untereinander vergleichbar (vorher/nachher).
 */
const fs = require('node:fs');
const path = require('node:path');
const { spawn } = require('node:child_process');
const { KeyPair } = require('../src/main/noise');
const { connectPhone, parsePairing, demoHandler } = require('./phone-sim');
const { png } = require('./web-harness');
const VW = require('../src/renderer/voicewave');

const ROOT = path.join(__dirname, '..');
const arg = (name, fallback) => {
  const i = process.argv.indexOf(`--${name}`);
  return i >= 0 ? process.argv[i + 1] : fallback;
};
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const MIN = 60000;

async function waitFor(what, fn, timeout = 15000, interval = 50) {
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
      if (m.method === 'Runtime.exceptionThrown') this.problems.push(m.params.exceptionDetails.exception?.description || m.params.exceptionDetails.text);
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

  /** Summen aus Performance.getMetrics (Sekunden bzw. Zähler). */
  async metrics() {
    const { metrics } = await this.send('Performance.getMetrics');
    return Object.fromEntries(metrics.map((m) => [m.name, m.value]));
  }

  close() {
    this.ws.close();
  }
}

// ------------------------------------------------------------------ Testdaten

/** Wenige gemalte Fotos (verschiedene Seitenverhältnisse), reihum verwendet. */
function photos() {
  const sizes = [
    [320, 240],
    [240, 320],
    [360, 200],
    [300, 300],
  ];
  return sizes.map(([w, h], k) => ({
    w,
    h,
    data: png(w, h, (x, y) => [(x * (k + 3)) & 255, (y * 2 + k * 60) & 255, ((x + y) * (k + 1)) & 255]).toString('base64'),
  }));
}

function avatarPng(seed) {
  return png(64, 64, (x, y) => [(x * 4 + seed * 37) & 255, (y * 4 + seed * 13) & 255, (seed * 71) & 255]).toString('base64');
}

const WORDS = 'Hallo wie geht es dir heute ich bin gerade unterwegs und melde mich später noch einmal bei dir wegen dem Wochenende Zelt Gaskocher Fahrrad Bahnhof morgen früh passt das'.split(' ');

function sentence(i, n) {
  const out = [];
  for (let k = 0; k < n; k++) out.push(WORDS[(i * 7 + k * 3) % WORDS.length]);
  return `${out.join(' ')}${i % 5 === 0 ? ' 😄' : ''}`;
}

/** Langer Gruppenverlauf: 600 Nachrichten über 14 Tage. */
function longChat(now, pics) {
  const people = [
    ['Tom Kälkert', 'dd44'],
    ['Steven Burghardt', 'cc33'],
    ['Lucas Brandt', 'aa11'],
  ];
  const wave = VW.toBase64(Uint8Array.from({ length: 100 }, (_, k) => 20 + ((k * 37) % 200)));
  const list = [];
  const count = 600;
  for (let i = 0; i < count; i++) {
    const time = now - (count - i) * 33 * MIN;
    const outgoing = i % 3 === 1;
    const [sender, senderKey] = outgoing ? ['Du', ''] : people[i % people.length];
    const base = { id: `L${i}`, outgoing, sender, senderKey, kind: 0, text: '', time, status: 3, deleted: false, forwarded: false, system: false, image: null, voice: null, file: null, link: null, location: null, reply: null, reactions: [], canEdit: outgoing, canRevoke: outgoing, canStar: true, forwardable: true };
    if (i % 11 === 4) {
      const p = pics[i % pics.length];
      list.push({ ...base, kind: 1, image: { w: p.w, h: p.h }, text: i % 2 ? sentence(i, 4) : '' });
    } else if (i % 17 === 9) {
      list.push({ ...base, kind: 3, voice: { ms: 3000 + (i % 40) * 1000, waveform: wave, played: true } });
    } else {
      const m = { ...base, text: sentence(i, 3 + (i % 23)) };
      if (i % 9 === 2 && i > 0) m.reply = { id: `L${i - 1}`, sender: list[i - 1].sender, text: list[i - 1].text || 'Foto', kind: list[i - 1].kind };
      if (i % 7 === 3) m.reactions = [{ emoji: '👍', count: 1 + (i % 3), mine: i % 2 === 0 }];
      list.push(m);
    }
  }
  return list;
}

function handlerWith(base, now) {
  const pics = photos();
  const long = longChat(now, pics);
  const extraChats = Array.from({ length: 60 }, (_, i) => ({
    id: `x${i}`,
    title: `Kontakt ${String(i + 1).padStart(2, '0')}`,
    group: i % 6 === 0,
    peerKey: `${(i % 9) + 1}e`.repeat(32),
    avatarId: i % 3 === 0 ? `av${i}` : null,
    lastText: sentence(i, 6),
    lastKind: 0,
    lastOutgoing: i % 2 === 0,
    lastStatus: 3,
    lastTime: now - (i + 2) * 97 * MIN,
    unread: i % 8 === 0 ? 3 : 0,
    muted: false,
    pinned: false,
    favorite: false,
    online: i % 5 === 0,
    status: '',
    typing: false,
  }));
  // delay: künstlich langsames Handy je Anfrage (ms), etwa { open: 900 } für den Platzhalter beim ersten Öffnen.
  const state = { chats: null, long, rpcs: [], delay: {} };
  const handler = async (req) => {
    state.rpcs.push(req.t);
    if (state.delay[req.t]) await sleep(state.delay[req.t]);
    if (req.t === 'chats') {
      const demo = await base(req);
      state.chats ||= [{ id: 'long1', title: 'Langer Verlauf', group: true, avatarId: 'av-long', lastText: long.at(-1).text, lastKind: 0, lastOutgoing: false, lastStatus: 3, lastTime: long.at(-1).time, unread: 0, muted: false, pinned: false, favorite: false, online: false, status: null, typing: false }, ...demo.chats, ...extraChats];
      return { chats: state.chats };
    }
    if (req.t === 'open' && req.chat === 'long1') return { chat: 'long1', messages: state.long.slice(-80), pins: [], canPin: true, scheduled: [] };
    if (req.t === 'more' && req.chat === 'long1') {
      const older = state.long.filter((m) => m.time < req.before);
      return { chat: 'long1', messages: older.slice(-(req.limit || 80)) };
    }
    if (req.t === 'avatar') return { data: avatarPng(String(req.avatarId).length + String(req.avatarId).charCodeAt(2)), mime: 'image/png' };
    if (req.t === 'media' && /^L\d+$/.test(req.message)) {
      const p = pics[Number(req.message.slice(1)) % pics.length];
      return { data: p.data, mime: 'image/png' };
    }
    return base(req);
  };
  return { handler, state };
}

// ------------------------------------------------------------------ Messen

/**
 * Eingefügte Elemente zählen (MutationObserver auf dem ganzen Dokument). Je Durchgang zählt ein Element samt Inhalt nur
 * einmal – auch wenn es erst eingehängt und dann noch befüllt wurde (beides landet im selben Durchgang).
 */
const COUNT_NODES = `(() => {
  window.__added = 0;
  window.__addedObserver?.disconnect();
  window.__addedObserver = new MutationObserver((records) => {
    const added = new Set();
    for (const r of records) for (const n of r.addedNodes) if (n.nodeType === 1) added.add(n);
    for (const n of added) {
      let p = n.parentNode;
      while (p && !added.has(p)) p = p.parentNode;
      if (!p) window.__added += 1 + n.getElementsByTagName('*').length;
    }
  });
  window.__addedObserver.observe(document.body, { childList: true, subtree: true });
})()`;

/** Zwei Bilder abwarten – danach ist alles gezeichnet. */
const FRAMES = 'new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(() => r(true))))';

async function measure(page, label, run, repeat = 1) {
  const out = [];
  for (let k = 0; k < repeat; k++) {
    await page.eval(COUNT_NODES);
    const before = await page.metrics();
    const t0 = Date.now();
    await run(k);
    await page.eval(FRAMES);
    const wall = Date.now() - t0;
    const after = await page.metrics();
    const added = await page.eval('window.__added');
    const ms = (key) => (after[key] - before[key]) * 1000;
    out.push({ wall, script: ms('ScriptDuration'), style: ms('RecalcStyleDuration'), layout: ms('LayoutDuration'), task: ms('TaskDuration'), layouts: after.LayoutCount - before.LayoutCount, added });
    await sleep(120);
  }
  const med = (key) => {
    const v = out.map((o) => o[key]).sort((a, b) => a - b);
    return v[Math.floor(v.length / 2)];
  };
  const r = { label, repeat, wall: med('wall'), task: med('task'), script: med('script'), style: med('style'), layout: med('layout'), layouts: med('layouts'), added: med('added') };
  if (process.argv.includes('--verbose')) console.log(`  je Lauf: ${out.map((o) => `${o.task.toFixed(1)} ms/${o.added}`).join(', ')}`);
  console.log(
    `${label.padEnd(46)} Hauptthread ${r.task.toFixed(1).padStart(6)} ms (Skript ${r.script.toFixed(1)}, Stil ${r.style.toFixed(1)}, Layout ${r.layout.toFixed(1)}; ${r.layouts}×)  Wand ${String(r.wall).padStart(4)} ms  neue Elemente ${r.added}`,
  );
  return r;
}

/** Mausrad nach oben durch den Verlauf; Bildabstände je requestAnimationFrame und Lange Aufgaben. */
async function scrollRun(page, steps, delta) {
  await page.eval(`(() => {
    window.__frames = [];
    window.__long = [];
    window.__scrolling = true;
    let last = performance.now();
    const step = (now) => { window.__frames.push(now - last); last = now; if (window.__scrolling) requestAnimationFrame(step); };
    requestAnimationFrame(step);
    try {
      window.__po?.disconnect();
      window.__po = new PerformanceObserver((l) => { for (const e of l.getEntries()) window.__long.push(e.duration); });
      window.__po.observe({ type: 'longtask', buffered: false });
    } catch {}
  })()`);
  const box = await page.eval(`(() => { const r = document.getElementById('messages').getBoundingClientRect(); return { x: r.x + r.width / 2, y: r.y + r.height / 2 }; })()`);
  for (let i = 0; i < steps; i++) {
    await page.send('Input.dispatchMouseEvent', { type: 'mouseWheel', x: box.x, y: box.y, deltaX: 0, deltaY: delta });
    await sleep(16);
  }
  await sleep(300);
  const r = await page.eval(`(() => { window.__scrolling = false; return { frames: window.__frames.slice(1), long: window.__long, loaded: S.msgs.length, top: document.getElementById('messages').scrollTop }; })()`);
  const f = r.frames.slice().sort((a, b) => a - b);
  const p95 = f[Math.floor(f.length * 0.95)] || 0;
  const avg = f.reduce((a, b) => a + b, 0) / (f.length || 1);
  const slow = f.filter((x) => x > 33).length;
  const longSum = r.long.reduce((a, b) => a + b, 0);
  return { frames: f.length, avg, p95, max: f.at(-1) || 0, slow, longTasks: r.long.length, longSum, loaded: r.loaded };
}

/**
 * MeshUp unsichtbar starten (eigener Datenordner, eigene Ports) und das simulierte Handy mit den Testdaten koppeln.
 * Auch für andere Werkzeuge (motion-e2e.js): liefert Seite, Handy, Zustand der Testdaten und close().
 */
/** [args]: weitere Startargumente; [env]: Umgebung ändern (null entfernt eine Variable, etwa MESHUP_HIDDEN für ein sichtbares Fenster). */
async function launch({ dir, port, debugPort, width = 1280, height = 800, app = ROOT, args = [], env: extraEnv = {} }) {
  fs.mkdirSync(dir, { recursive: true });
  fs.rmSync(path.join(dir, 'data'), { recursive: true, force: true });
  const log = fs.createWriteStream(path.join(dir, 'electron.log'));
  const env = { ...process.env, MESHUP_HIDDEN: '1', MESHUP_NO_TRAY: '1', MESHUP_NO_UPDATE: '1', MESHUP_PRINT_PAIRING: '1', MESHUP_DATA_DIR: path.join(dir, 'data'), MESHUP_PORT: String(port) };
  delete env.ELECTRON_RUN_AS_NODE;
  for (const [key, value] of Object.entries(extraEnv)) {
    if (value == null) delete env[key];
    else env[key] = String(value);
  }
  const child = spawn(require('electron'), [app, `--remote-debugging-port=${debugPort}`, '--lang=de', ...args], { env, stdio: ['ignore', 'pipe', 'pipe'] });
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
  const close = async () => {
    phone?.close();
    page?.close();
    child.kill('SIGTERM');
    const done = await Promise.race([exited.then(() => true), sleep(5000).then(() => false)]);
    if (!done) child.kill('SIGKILL');
    log.end();
  };
  try {
    const link = parsePairing(await pairing);
    const { handler, state } = handlerWith(demoHandler(), Date.now());
    phone = await connectPhone({ address: `127.0.0.1:${port}`, desktopKey: link.key, identity: KeyPair.generate(), secret: link.secret, name: 'Simuliertes Handy', handler, features: { calls: 1, api: 12, appVersion: '0.1.sim' } });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Performance.enable');
    await page.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: 'light' }] });
    await page.send('Emulation.setDeviceMetricsOverride', { width, height, deviceScaleFactor: 1, mobile: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true'), 20000);
    await waitFor('Chatliste', () => page.eval("document.querySelectorAll('#chat-list .chat-row').length >= 60"), 20000);
    return { page, phone, state, close };
  } catch (e) {
    await close();
    throw e;
  }
}

async function main() {
  const dir = path.resolve(arg('dir', path.join(ROOT, 'build-test', 'perf-bench')));
  const port = Number(arg('port', 47640));
  const debugPort = Number(arg('debug-port', 9640));
  const results = { label: arg('label', ''), at: new Date().toISOString(), runs: [] };
  const { page, phone, state, close } = await launch({ dir, port, debugPort, app: path.resolve(arg('app', ROOT)) });
  try {
    await sleep(800);

    // ------------------------------------------------------------ Chatliste: ein Chat rückt nach oben
    results.runs.push(
      await measure(
        page,
        'Ereignis „chats“ (Chat rückt nach oben)',
        async (k) => {
          const chats = state.chats.map((c) => ({ ...c }));
          const i = 10 + (k % 20);
          chats[i] = { ...chats[i], lastText: `Neu ${k}`, lastTime: Date.now(), unread: (chats[i].unread || 0) + 1 };
          const moved = chats.splice(i, 1)[0];
          chats.unshift(moved);
          state.chats = chats;
          phone.send({ t: 'event', e: 'chats', chats });
          await waitFor('Liste neu', () => page.eval(`document.querySelector('#chat-list .chat-row .preview')?.textContent.includes('Neu ${k}')`), 5000, 10);
        },
        9,
      ),
    );
    results.runs.push(await measure(page, 'Chatliste neu zeichnen (Minutentakt)', () => page.eval('renderChatList()'), 9));

    // ------------------------------------------------------------ Chatwechsel
    await page.eval("openChat('g1')");
    await waitFor('g1 offen', () => page.eval("!!document.querySelector('.msg[data-id=\"m5\"]')"));
    await sleep(300);
    state.rpcs.length = 0;
    results.runs.push(
      await measure(page, 'Chatwechsel → langer Verlauf (erstes Mal)', async () => {
        await page.eval("openChat('long1')");
        await waitFor('long1 offen', () => page.eval("!!document.querySelector('.msg[data-id=\"L599\"]')"), 8000, 5);
      }),
    );
    await sleep(500);
    results.runs.push(
      await measure(
        page,
        'Chatwechsel hin und zurück (g1 ↔ langer Verlauf)',
        async (k) => {
          const target = k % 2 === 0 ? 'g1' : 'long1';
          const probe = target === 'g1' ? 'm5' : 'L599';
          await page.eval(`openChat('${target}')`);
          await waitFor('offen', () => page.eval(`!!document.querySelector('.msg[data-id="${probe}"]')`), 8000, 5);
        },
        6,
      ),
    );
    results.rpcsPerSwitch = state.rpcs.filter((t) => !['avatar', 'media'].includes(t)).length / 7;
    results.rpcList = [...new Set(state.rpcs)];
    // Wie lange es aussieht, bis der Inhalt nach einem Wechsel steht (in der Seite gemessen, ohne Protokoll-Umweg).
    const visible = [];
    for (let k = 0; k < 6; k++) {
      const target = k % 2 === 0 ? 'g1' : 'long1';
      const probe = target === 'g1' ? 'm5' : 'L599';
      visible.push(
        await page.eval(`new Promise((resolve) => {
          const t0 = performance.now();
          openChat('${target}');
          const check = () => (document.querySelector('.msg[data-id="${probe}"]') ? requestAnimationFrame(() => resolve(performance.now() - t0)) : requestAnimationFrame(check));
          check();
        })`),
      );
      await sleep(200);
    }
    visible.sort((a, b) => a - b);
    results.switchVisibleMs = visible[Math.floor(visible.length / 2)];
    console.log(`Chatwechsel bis Inhalt sichtbar (Median)                 ${results.switchVisibleMs.toFixed(1)} ms; Anfragen je Wechsel ${results.rpcsPerSwitch.toFixed(1)} (${results.rpcList.join(', ')})`);

    // ------------------------------------------------------------ Ereignisse im langen Verlauf
    if ((await page.eval('S.open')) !== 'long1') {
      await page.eval("openChat('long1')");
      await waitFor('long1 offen', () => page.eval("!!document.querySelector('.msg[data-id=\"L599\"]')"));
    }
    await sleep(400);
    results.runs.push(
      await measure(
        page,
        'Ereignis „messages“: nur ein Haken ändert sich',
        async (k) => {
          const list = state.long.slice(-80).map((m) => ({ ...m }));
          const last = list.findLast((m) => m.outgoing);
          last.status = k % 2 ? 3 : 2;
          phone.send({ t: 'event', e: 'messages', chat: 'long1', messages: list, pins: [], canPin: true, scheduled: [] });
          await waitFor('Haken', () => page.eval(`S.msgs.find((m) => m.id === '${last.id}')?.status === ${last.status}`), 5000, 5);
        },
        9,
      ),
    );
    results.runs.push(
      await measure(
        page,
        'Ereignis „messages“: neue Nachricht kommt an',
        async (k) => {
          const m = { ...state.long.at(-2), id: `N${k}`, outgoing: false, sender: 'Tom Kälkert', senderKey: 'dd44', text: `Neue Nachricht ${k}`, time: Date.now(), reactions: [], reply: null, kind: 0, image: null, voice: null };
          state.long.push(m);
          phone.send({ t: 'event', e: 'messages', chat: 'long1', messages: state.long.slice(-80), pins: [], canPin: true, scheduled: [] });
          await waitFor('neu', () => page.eval(`!!document.querySelector('.msg[data-id="N${k}"]')`), 5000, 5);
        },
        9,
      ),
    );

    // ------------------------------------------------------------ Scrollen durch den langen Verlauf
    await page.eval("document.getElementById('messages').scrollTop = document.getElementById('messages').scrollHeight");
    await sleep(500);
    const scroll = await scrollRun(page, 260, -120);
    results.scroll = scroll;
    console.log(
      `Scrollen (260 Mausrad-Schritte nach oben)               ${scroll.frames} Bilder, Mittel ${scroll.avg.toFixed(1)} ms, 95 % ${scroll.p95.toFixed(1)} ms, max ${scroll.max.toFixed(0)} ms, >33 ms: ${scroll.slow}, Lange Aufgaben ${scroll.longTasks} (${scroll.longSum.toFixed(0)} ms), geladen ${scroll.loaded}`,
    );
    const dom = await page.eval("({ nodes: document.getElementsByTagName('*').length, msgs: document.querySelectorAll('#messages .msg').length })");
    results.dom = dom;
    console.log(`DOM danach: ${dom.nodes} Elemente, ${dom.msgs} Nachrichten im Verlauf`);
    if (page.problems.length) console.log(`Fehler in der Oberfläche: ${page.problems.slice(0, 5).join(' | ')}`);
    results.problems = page.problems;
  } finally {
    await close();
  }
  const json = arg('json', null);
  if (json) fs.writeFileSync(json, `${JSON.stringify(results, null, 2)}\n`);
  return 0;
}

module.exports = { launch, Page, waitFor, sleep, measure, scrollRun, COUNT_NODES, FRAMES };

if (require.main === module) {
  main().then(
    (code) => process.exit(code),
    (e) => {
      console.error('Abbruch:', e.message);
      process.exit(2);
    },
  );
}
