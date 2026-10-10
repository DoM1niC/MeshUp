'use strict';

/**
 * Ende-zu-Ende-Test „Unten bleibt unten“ am Computer (app.js: stickToBottom, followsEnd, renderMessages, linkCardEl) ohne
 * echtes Handy: Startet MeshUp unsichtbar und koppelt ein simuliertes Handy, dessen Chats gegen Ende Link-Vorschauen mit
 * Bild (verschiedene Formen), eine Standortkarte und ein Foto haben. Die Bilder kommen sofort oder verzögert. Gemessen
 * wird über das DevTools-Protokoll der Abstand des sichtbaren Bereichs zum Ende des Verlaufs – am Schluss und
 * zwischendurch in jedem Frame, in dem eine Zeile ihre Größe ändert (nach dem Nachziehen, vor dem Zeichnen):
 *
 *  - erstes Öffnen, Bilder sofort bzw. 300–1500 ms verzögert: Das Ende ist im Bild, auch zwischendurch,
 *  - erneutes Öffnen (gemerkter Chat, Bilder schon geladen – sie stehen vor dem ersten Scroll-Ereignis da): Das Ende ist
 *    im Bild. Vor der Korrektur blieb der Verlauf hier einige Hundert Pixel über dem Ende stehen,
 *  - Link-Karten haben ihren Bildplatz von Anfang an (die Blase wird nicht höher, wenn das Bild kommt),
 *  - wächst unten nachträglich etwas (Inhalt einer Blase, andere Schrift), bleibt das Ende im Bild,
 *  - Gegenproben: Wer ein Stück oder weit hochgescrollt hat, bleibt stehen, wenn unten etwas wächst oder Neues kommt;
 *    „Ältere laden“ hält die Stelle; neue Nachrichten unten gleiten herein; ein Chatwechsel zeigt das Ende, zurück steht
 *    die gemerkte Stelle,
 *  - keine Fehler (auch keine Schleife des ResizeObservers).
 *
 * Mit --app läuft er gegen einen anderen desktop-Ordner, etwa den Stand vor der Korrektur.
 *
 *   node tools/scroll-e2e.js --dir <absoluter Datenordner> [--port 47657] [--debug-port 9517] [--size 1100x720] [--app <Ordner>] [--keep] [--shots <Ordner>]
 */
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawn } = require('node:child_process');
const { KeyPair } = require('../src/main/noise');
const { connectPhone, parsePairing, demoHandler } = require('./phone-sim');
const { png } = require('./web-harness');

const ROOT = path.join(__dirname, '..');
const arg = (name, fallback) => {
  const i = process.argv.indexOf(`--${name}`);
  return i >= 0 ? process.argv[i + 1] : fallback;
};
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const MIN = 60000;
/** Seitengröße von „open“ und „more“ wie in app.js. */
const PAGE = 80;
/** Nachrichten je Chat: eine erste Seite und ältere zum Nachladen. */
const COUNT = 120;
/** Link-Vorschauen mit Bild, gezählt vom Ende (1 = letzte Nachricht). */
const LINKS = [1, 2, 3, 5, 6, 9, 12, 14];
const LOCATION = 7;
const PHOTO = 11;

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

/** Seite der Oberfläche über das DevTools-Protokoll (wie in dayfloat-e2e.js). */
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

  async capture(dir, name) {
    if (!dir) return;
    const r = await this.send('Page.captureScreenshot', { format: 'png' });
    fs.writeFileSync(path.join(dir, `${name}.png`), Buffer.from(r.data, 'base64'));
  }

  close() {
    this.ws.close();
  }
}

function message(id, o) {
  return { id, outgoing: false, sender: '', senderKey: '', kind: 0, text: '', time: Date.now(), status: 3, deleted: false, forwarded: false, system: false, image: null, voice: null, file: null, link: null, location: null, reply: null, reactions: [], ...o };
}

/**
 * Verlauf eines Chats (wie DesktopApi.messageJson): Text hin und her, gegen Ende Link-Vorschauen mit Bild in drei Formen
 * (nur Titel; Titel und Beschreibung; nur die Adresse), dazwischen ein Standort und ein Foto.
 */
function history(chat, name, now) {
  const list = [];
  for (let i = 0; i < COUNT; i++) {
    const fromEnd = COUNT - i;
    const out = i % 3 === 1;
    const o = { outgoing: out, sender: out ? 'Du' : name, senderKey: out ? '' : chat, time: now - fromEnd * 3 * MIN };
    const id = `${chat}-${i}`;
    if (LINKS.includes(fromEnd)) {
      const url = `https://example.org/artikel/${chat}/${i}`;
      const form = fromEnd % 3;
      list.push(message(id, { ...o, text: url, link: { url, title: form === 2 ? null : `Artikel ${i}: Was es Neues gibt`, description: form === 1 ? 'Eine kurze Beschreibung der Seite.' : null, hasImage: true } }));
    } else if (fromEnd === LOCATION) {
      list.push(message(id, { ...o, kind: 6, text: 'Café am Markt\nMarktplatz 1, 12345 Musterstadt', location: { lat: 52.52, lon: 13.405, accuracy: 12, live: false } }));
    } else if (fromEnd === PHOTO) {
      list.push(message(id, { ...o, kind: 1, image: { w: 1200, h: 800 } }));
    } else {
      list.push(message(id, { ...o, text: `Nachricht ${i}: ${'und noch ein paar Worte '.repeat(1 + (i % 5) * 2)}`.trim() }));
    }
  }
  return list;
}

const b64 = (buf) => buf.toString('base64');
const LINK_PNG = b64(png(240, 240, (x, y) => [40 + (x % 200), 90, 160 + (y % 90)]));
const MAP_PNG = b64(png(320, 150, (x, y) => [200, 220 - (y % 40), 190 + (x % 60)]));
const PHOTO_PNG = b64(png(300, 200, (x, y) => [x % 255, y % 255, 120]));

// ------------------------------------------------------------------ Messungen in der Seite

/** Abstand zum Ende, S.atBottom, Stelle, ob Bilder der Link-Karten und die Karte da sind, „Nach unten“ sichtbar. */
const STATE = `(() => {
  const b = document.getElementById('messages');
  return {
    gap: Math.round(b.scrollHeight - b.scrollTop - b.clientHeight),
    atBottom: S.atBottom,
    top: Math.round(b.scrollTop),
    imgs: b.querySelectorAll('.link-card img').length,
    map: !!b.querySelector('.location .map img'),
    // Bilder laden erst, wenn sie (fast) zu sehen sind (mediaload.js: 600 px um den sichtbaren Bereich): Was so nah ist
    // und noch fehlt, steht noch aus.
    due: (() => {
      const r = b.getBoundingClientRect();
      const near = (el) => {
        const e = el.getBoundingClientRect();
        return e.bottom > r.top - 600 && e.top < r.bottom + 600;
      };
      return [...b.querySelectorAll('.link-card .lc-img:not(:has(img)), .location .map:not(.has-image)')].filter(near).length;
    })(),
    button: !document.getElementById('to-bottom').hidden,
  };
})()`;

/**
 * Sonde: eigener ResizeObserver auf Liste und Zeilen, angelegt nach dem der App – er meldet sich im selben Frame danach,
 * also nach dem Nachziehen und vor dem Zeichnen. Er schreibt den Abstand zum Ende mit, solange der Verlauf dem Ende folgt.
 * Neue Listen und Zeilen meldet ein MutationObserver an.
 */
const PROBE = `(() => {
  if (window.__probe) return true;
  window.__gaps = [];
  const ro = new ResizeObserver(() => {
    const b = document.getElementById('messages');
    if (b && S.atBottom) window.__gaps.push(Math.round(b.scrollHeight - b.scrollTop - b.clientHeight));
  });
  const watch = (el) => {
    if (el.id === 'messages') {
      ro.observe(el);
      for (const c of el.children) ro.observe(c);
    } else if (el.parentElement?.id === 'messages') ro.observe(el);
    else if (el.querySelector?.('#messages')) watch(el.querySelector('#messages'));
  };
  window.__probe = new MutationObserver((list) => { for (const r of list) for (const n of r.addedNodes) if (n.nodeType === 1) watch(n); });
  window.__probe.observe(document.getElementById('conversation'), { childList: true, subtree: true });
  const b = document.getElementById('messages');
  if (b) watch(b);
  return true;
})()`;
const PROBE_RESET = 'window.__gaps = []';
const PROBE_READ = '({ frames: window.__gaps.length, max: Math.max(0, ...window.__gaps) })';

/** Oberste sichtbare Nachricht und ihr Abstand zum oberen Rand der Liste. */
const TOP_ROW = `(() => {
  const b = document.getElementById('messages');
  const top = b.getBoundingClientRect().top;
  const el = [...b.querySelectorAll(':scope > .msg')].find((r) => r.getBoundingClientRect().bottom > top + 1);
  return el ? { id: el.dataset.id, offset: Math.round(el.getBoundingClientRect().top - top) } : null;
})()`;
const rowOffset = (id) => `(() => { const b = document.getElementById('messages'); const el = b.querySelector('.msg[data-id="${id}"]'); return el ? Math.round(el.getBoundingClientRect().top - b.getBoundingClientRect().top) : null; })()`;

/** Inhalt einer Blase wächst nachträglich um px (wie eine Karte, ein Vorschaubild oder eine andere Schrift). */
const grow = (id, px) => `(() => {
  const bubble = document.querySelector('#messages .msg[data-id="${id}"] .bubble');
  const d = document.createElement('div');
  d.className = 'test-grow';
  d.style.height = '${px}px';
  bubble.append(d);
  return true;
})()`;

/** Zwei Frames abwarten (danach ist gezeichnet). */
const FRAMES = 'new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(() => r(true))))';

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-scroll-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47657));
  const debugPort = Number(arg('debug-port', 9517));
  const app = path.resolve(arg('app', ROOT));
  const shots = arg('shots', null);
  if (shots) fs.mkdirSync(shots, { recursive: true });
  fs.rmSync(path.join(dir, 'data'), { recursive: true, force: true });
  const log = fs.createWriteStream(path.join(dir, 'electron.log'));
  const env = { ...process.env, MESHUP_HIDDEN: '1', MESHUP_NO_TRAY: '1', MESHUP_NO_UPDATE: '1', MESHUP_PRINT_PAIRING: '1', MESHUP_DATA_DIR: path.join(dir, 'data'), MESHUP_PORT: String(port) };
  delete env.ELECTRON_RUN_AS_NODE;
  const child = spawn(require('electron'), [app, `--remote-debugging-port=${debugPort}`, '--lang=de'], { env, stdio: ['ignore', 'pipe', 'pipe'] });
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

  // ------------------------------------------------------------ Simuliertes Handy
  const now = Date.now();
  const chats = { aa11: history('aa11', 'Lucas Brandt', now), bb22: history('bb22', 'Mama', now), cc33: history('cc33', 'Steven Burghardt', now) };
  const ours = new Set(Object.values(chats).flatMap((list) => list.map((m) => m.id)));
  // Verzögerungen der Antworten (ms); die Link-Bilder je Nachricht gestaffelt.
  const delay = { open: 0, more: 0, link: () => 0, map: 0, photo: 0 };
  const demo = demoHandler();
  const handler = async (req) => {
    const list = chats[req.chat];
    if (req.t === 'open' && list) {
      await sleep(delay.open);
      return { chat: req.chat, messages: list.slice(-PAGE) };
    }
    if (req.t === 'more' && list) {
      await sleep(delay.more);
      return { chat: req.chat, messages: list.filter((m) => m.time < req.before).slice(-(req.limit || PAGE)) };
    }
    if (req.t === 'media' && ours.has(req.message)) {
      if (req.link) {
        await sleep(delay.link(req.message));
        return { mime: 'image/png', data: LINK_PNG };
      }
      if (req.map) {
        await sleep(delay.map);
        return { mime: 'image/png', data: MAP_PNG };
      }
      await sleep(delay.photo);
      return { mime: 'image/png', data: PHOTO_PNG };
    }
    return demo(req);
  };

  let page = null;
  let phone = null;
  /** Neue Nachricht im Chat, wie das Handy sie meldet (Ereignis „messages“ mit der neuesten Seite). */
  let added = 0;
  const arrive = (chat) => {
    const list = chats[chat];
    const id = `${chat}-neu${++added}`;
    list.push(message(id, { sender: 'Lucas Brandt', senderKey: chat, text: `Neue Nachricht ${added}`, time: Date.now() }));
    phone.send({ t: 'event', e: 'messages', chat, messages: list.slice(-PAGE) });
    return id;
  };
  try {
    const link = parsePairing(await pairing);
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
    const [width, height] = arg('size', '1100x720').split('x').map(Number);
    await page.send('Emulation.setDeviceMetricsOverride', { width, height, deviceScaleFactor: 1, mobile: false });
    await page.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: 'light' }] });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true'), 15000);
    await waitFor('Gesprächsbereich', () => page.eval("!!document.getElementById('conversation')"));
    await page.eval(PROBE);

    const state = () => page.eval(STATE);
    const settled = async (chat, ms = 400) => {
      await waitFor('Verlauf', () => page.eval(`!!document.querySelector('.msg[data-id="${chat}-${COUNT - 1}"]')`));
      await waitFor(
        'Bilder der Link-Karten und Karte',
        async () => {
          const s = await state();
          return s.imgs > 0 && s.due === 0;
        },
        10000,
      );
      await sleep(ms);
      return state();
    };
    /** Chat öffnen und warten, bis alles da ist; dazu die Sonde (größter Abstand in einem Frame, solange unten). */
    const open = async (chat) => {
      await page.eval(PROBE_RESET);
      await page.eval(`openChat('${chat}')`);
      const s = await settled(chat);
      return { ...s, probe: await page.eval(PROBE_READ) };
    };
    const measured = async () => ({ ...(await state()), probe: await page.eval(PROBE_READ) });
    const atEnd = (s) => s.gap <= 1 && s.atBottom && s.probe.max <= 1;
    const show = (s) => JSON.stringify(s);
    const center = await page.eval("(() => { const r = document.getElementById('conversation').getBoundingClientRect(); return { x: r.x + r.width / 2, y: r.y + r.height / 2 }; })()");
    /** Mausrad wie vom Nutzer, dann das sanfte Scrollen abwarten. */
    const wheel = async (deltaY) => {
      const from = (await state()).top;
      await page.send('Input.dispatchMouseEvent', { type: 'mouseWheel', x: center.x, y: center.y, deltaX: 0, deltaY });
      let last = -1;
      await waitFor(
        'Mausrad gescrollt',
        async () => {
          const top = (await state()).top;
          const still = top === last && top !== from;
          last = top;
          return still;
        },
        3000,
        80,
      );
      return state();
    };

    // ------------------------------------------------------------ Öffnen: das Ende im Bild
    let s = await open('aa11');
    check('Erstes Öffnen, Bilder sofort: Ende im Bild, auch zwischendurch', atEnd(s), show(s));
    await page.capture(shots, 'scroll-oeffnen-sofort');

    delay.link = (id) => 300 + (Number(id.split('-')[1]) % 5) * 300;
    delay.map = 900;
    delay.photo = 600;
    await page.eval(PROBE_RESET);
    await page.eval("openChat('bb22')");
    await waitFor('Verlauf', () => page.eval(`!!document.querySelector('.msg[data-id="bb22-${COUNT - 1}"]')`));
    // Bildplatz der Link-Karten von Anfang an: dieselbe Höhe vor und nach dem Bild.
    const cardHeights = "[...document.querySelectorAll('#messages .link-card')].map((c) => [Math.round(c.getBoundingClientRect().height), !!c.querySelector('img'), Math.round(c.querySelector('.lc-img')?.getBoundingClientRect().height || 0)])";
    const before = await page.eval(cardHeights);
    s = await settled('bb22');
    s.probe = await page.eval(PROBE_READ);
    const after = await page.eval(cardHeights);
    check('Erstes Öffnen, Bilder 300–1500 ms verzögert: Ende im Bild, auch zwischendurch', atEnd(s), show(s));
    check(
      'Link-Karte: Bildplatz von Anfang an, die Blase wird mit dem Bild nicht höher',
      before.length === LINKS.length && before.some(([, img]) => !img) && before.every(([hgt, , slot], i) => slot === 84 && after[i][0] === hgt),
      `vorher ${JSON.stringify(before)} nachher ${JSON.stringify(after)}`,
    );
    await page.capture(shots, 'scroll-oeffnen-verzoegert');

    // ------------------------------------------------------------ Erneut öffnen: Bilder stehen vor dem ersten Zeichnen da
    s = await open('aa11');
    check('Erneut öffnen (gemerkt, Bilder schon geladen): Ende im Bild', atEnd(s), show(s));
    delay.open = 200;
    s = await open('bb22');
    check('Erneut öffnen, Antwort des Handys nach 200 ms: Ende im Bild', atEnd(s), show(s));
    delay.open = 0;

    // ------------------------------------------------------------ Unten wächst etwas nach
    const last = `aa11-${COUNT - 1}`;
    await page.eval("openChat('aa11')");
    await settled('aa11', 300);
    await page.eval(PROBE_RESET);
    await page.eval(grow(last, 60));
    await page.eval(FRAMES);
    s = await measured();
    check('Letzte Blase wächst um 60 px: Ende bleibt im Bild', atEnd(s), show(s));
    await page.eval(`${grow(`aa11-${COUNT - 2}`, 180)} && ${grow(`aa11-${COUNT - 4}`, 180)}`);
    await page.eval(FRAMES);
    s = await measured();
    check('Zwei Blasen wachsen um je 180 px: Ende bleibt im Bild', atEnd(s), show(s));
    // Wie eine nachgeladene Schrift mit anderen Maßen: Alles bricht neu um.
    await page.eval("document.getElementById('messages').style.fontSize = '17px'");
    await page.eval(FRAMES);
    s = await measured();
    check('Andere Schrift (alles bricht neu um): Ende bleibt im Bild', atEnd(s), show(s));
    await page.capture(shots, 'scroll-gewachsen');
    await page.eval("document.getElementById('messages').style.fontSize = ''; document.querySelectorAll('.test-grow').forEach((d) => d.remove())");
    await page.eval(FRAMES);

    // ------------------------------------------------------------ Gegenprobe: ein Stück hochgescrollt
    const nudged = await wheel(-100);
    check('Ein Stück hochgescrollt: folgt dem Ende nicht mehr', !nudged.atBottom && nudged.gap > 2, show(nudged));
    await page.eval(grow(last, 120));
    await page.eval(FRAMES);
    s = await state();
    check('… unten wächst etwas: die Stelle bleibt', Math.abs(s.top - nudged.top) <= 1 && !s.atBottom, `${show(nudged)} → ${show(s)}`);

    // ------------------------------------------------------------ Gegenprobe: weit hochgescrollt
    await wheel(-700);
    s = await wheel(-700);
    const anchor = await page.eval(TOP_ROW);
    check('Weit hochgescrollt: folgt dem Ende nicht, „Nach unten“ erscheint', !s.atBottom && s.gap > 300 && s.button, show(s));
    await page.eval(grow(last, 200));
    await page.eval(FRAMES);
    let offset = await page.eval(rowOffset(anchor.id));
    check('… unten wächst etwas: die Stelle bleibt', Math.abs(offset - anchor.offset) <= 1 && !(await state()).atBottom, `${anchor.id}: ${anchor.offset} → ${offset}`);
    const newcomer = arrive('aa11');
    await waitFor('neue Nachricht', () => page.eval(`!!document.querySelector('.msg[data-id="${newcomer}"]')`));
    await page.eval(FRAMES);
    offset = await page.eval(rowOffset(anchor.id));
    s = await state();
    check('… eine neue Nachricht kommt: die Stelle bleibt', Math.abs(offset - anchor.offset) <= 1 && !s.atBottom && s.button, `${anchor.id}: ${anchor.offset} → ${offset} ${show(s)}`);
    await page.eval("document.querySelectorAll('.test-grow').forEach((d) => d.remove())");
    await page.eval(FRAMES);

    // ------------------------------------------------------------ Gegenprobe: „Ältere laden“ hält die Stelle
    delay.more = 400;
    await page.eval("document.getElementById('messages').scrollTop = 60");
    await page.eval(FRAMES);
    const top = await page.eval(TOP_ROW);
    await waitFor('ältere Nachrichten', () => page.eval(`S.msgs.length >= ${COUNT} && !S.loadingMore`), 8000);
    await page.eval(FRAMES);
    offset = await page.eval(rowOffset(top.id));
    s = await state();
    const oldest = await page.eval("!!document.querySelector('.msg[data-id=\"aa11-0\"]')");
    check('„Ältere laden“: die Stelle hält', Math.abs(offset - top.offset) <= 1 && !s.atBottom && oldest, `${top.id}: ${top.offset} → ${offset}, älteste da: ${oldest}`);
    delay.more = 0;

    // ------------------------------------------------------------ Nach unten, dann gleitet Neues herein
    await page.eval("document.getElementById('to-bottom').click()");
    await waitFor('unten', async () => (await state()).gap <= 1, 5000);
    await sleep(300);
    await page.eval(PROBE_RESET);
    const next = arrive('aa11');
    const glides = await waitFor('neue Nachricht', () => page.eval(`(() => { const el = document.querySelector('.msg[data-id="${next}"]'); return el ? { animations: el.getAnimations().length } : null; })()`), 5000, 10);
    await sleep(500);
    s = await measured();
    check('Unten: eine neue Nachricht gleitet herein, das Ende bleibt im Bild', glides.animations > 0 && atEnd(s), `${JSON.stringify(glides)} ${show(s)}`);

    // ------------------------------------------------------------ Chatwechsel
    await wheel(-700);
    const left = await page.eval(TOP_ROW);
    delay.link = (id) => 200 + (Number(id.split('-')[1]) % 4) * 250;
    s = await open('cc33');
    check('Chatwechsel aus der Mitte eines Verlaufs in einen neuen Chat: Ende im Bild', atEnd(s), show(s));
    await page.eval("openChat('aa11')");
    await page.eval(FRAMES);
    offset = await page.eval(rowOffset(left.id));
    s = await state();
    check('Zurück: die gemerkte Stelle steht wieder da', Math.abs(offset - left.offset) <= 2 && !s.atBottom, `${left.id}: ${left.offset} → ${offset}`);
    s = await open('bb22');
    check('Wechsel in einen Chat, der unten verlassen wurde: Ende im Bild', atEnd(s), show(s));
    await page.capture(shots, 'scroll-chatwechsel');

    // ------------------------------------------------------------ Knöpfe beim Überfahren: nur an der Zeile unter der Maus
    const rowCenter = (id) => page.eval(`(() => { const r = document.querySelector('.msg[data-id="${id}"] .bubble').getBoundingClientRect(); return { x: Math.round(r.x + r.width / 2), y: Math.round(r.y + r.height / 2) }; })()`);
    const actionCount = () => page.eval(`[...document.querySelectorAll('#messages .msg > .actions')].map((a) => a.childElementCount).filter((n) => n > 0).length`);
    const hoverRow = async (id) => {
      const p = await rowCenter(id);
      await page.send('Input.dispatchMouseEvent', { type: 'mouseMoved', x: p.x, y: p.y, button: 'none' });
      await sleep(150);
    };
    await hoverRow(`bb22-${COUNT - 1}`);
    const firstHover = await page.eval(`(() => { const a = document.querySelector('.msg[data-id="bb22-${COUNT - 1}"] > .actions'); return { buttons: a.childElementCount, shown: getComputedStyle(a).display }; })()`);
    await hoverRow(`bb22-${COUNT - 2}`);
    const second = await page.eval(`document.querySelector('.msg[data-id="bb22-${COUNT - 2}"] > .actions').childElementCount`);
    check('Überfahren: Knöpfe nur an der Zeile unter der Maus (eine gemeinsame Leiste)', firstHover.buttons >= 2 && firstHover.shown === 'flex' && second >= 2 && (await actionCount()) === 1, `${JSON.stringify(firstHover)} danach ${second}, Zeilen mit Knöpfen: ${await actionCount()}`);
    await page.send('Input.dispatchMouseEvent', { type: 'mouseMoved', x: 5, y: 5, button: 'none' });

    // ------------------------------------------------------------ Lange Verläufe nach oben begrenzt (nur am Ende)
    const trimmed = await page.eval(`(() => {
      const base = S.msgs.filter((m) => !m.id.startsWith('pending-'));
      const old = Array.from({ length: 420 }, (_, i) => ({ ...base[0], id: 'alt-' + i, time: base[0].time - (420 - i) * 60000, link: null, text: 'Alt ' + i }));
      S.msgs = [...old, ...base];
      renderMessages(true);
      const before = S.msgs.length;
      renderMessages();
      const b = document.getElementById('messages');
      return { before, after: S.msgs.length, hasMore: S.hasMore, last: S.msgs.at(-1).id, gap: Math.round(b.scrollHeight - b.scrollTop - b.clientHeight) };
    })()`);
    check('Am Ende: Verlauf über 400 auf die neuesten 240 gekürzt, unten bleibt unten', trimmed.after === 240 && trimmed.hasMore && trimmed.last === `bb22-${COUNT - 1}` && trimmed.gap <= 1, JSON.stringify(trimmed));
    const kept = await page.eval(`(() => {
      const base = S.msgs;
      const old = Array.from({ length: 420 }, (_, i) => ({ ...base[0], id: 'alt2-' + i, time: base[0].time - (420 - i) * 60000, text: 'Alt ' + i }));
      S.msgs = [...old, ...base];
      renderMessages(false, { trim: false });
      const n = S.msgs.length;
      document.getElementById('messages').scrollTop = 0;
      document.getElementById('messages').dispatchEvent(new Event('scroll'));
      S.loadingMore = true;
      renderMessages();
      S.loadingMore = false;
      return { n, after: S.msgs.length };
    })()`);
    check('… nicht beim Sprung zu einer älteren Nachricht und nicht weiter oben', kept.n === kept.after && kept.after > 400, JSON.stringify(kept));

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
