'use strict';

/**
 * Ende-zu-Ende-Test der Videonotizen im Chat ohne echtes Handy. Startet MeshUp unsichtbar und koppelt ein simuliertes
 * Handy (phone-sim.js) mit einem Chat voller Videonotizen (480 × 480 von ffmpeg, H.264 + AAC, file.videoNote wie
 * DesktopApi.kt): eingehend, eigene als Antwort auf eine, weitergeleitet, eine, die erst aufs Handy muss, dazu eine
 * Antwort, die eine Videonotiz zitiert, und ein gewöhnliches Video. Geprüft wird über das DevTools-Protokoll:
 *
 *  - rund ohne Blase (nicht als Video), Uhrzeit und Haken darunter, Zitat „📹 Videonotiz“ mit rundem Vorschaubild,
 *  - immer nur eine läuft stumm in Schleife – die am weitesten sichtbare, beim Scrollen keine,
 *  - Klick: größer, mit Ton von vorn, Ring läuft; erneut: hält an; weiter bis zum Ende: wieder klein und stumm,
 *  - weggescrollt mit Ton: wieder klein und stumm; nicht auf dem Handy: ein Klick holt sie dorthin,
 *  - ein Video ohne Kennzeichen (ältere Handys) bleibt ein Video,
 *  - hell und dunkel ohne Fehler in der Oberfläche.
 *
 *   node tools/videonote-e2e.js [--shots <Ordner>] [--dir <Arbeitsordner>] [--keep] [--port 47557] [--debug-port 9415]
 *
 * Videos und Datenordner liegen unter desktop/build-test/ (nicht /tmp – das liegt im Arbeitsspeicher) und werden danach
 * gelöscht (außer mit --keep oder eigenem --dir). Braucht ffmpeg.
 */
const fs = require('node:fs');
const path = require('node:path');
const { spawn, execFileSync } = require('node:child_process');
const { KeyPair } = require('../src/main/noise');
const { connectPhone, parsePairing, DemoFiles, makeDemoVideos } = require('./phone-sim');

const ROOT = path.join(__dirname, '..');
const arg = (name, fallback) => {
  const i = process.argv.indexOf(`--${name}`);
  return i >= 0 ? process.argv[i + 1] : fallback;
};
const flag = (name) => process.argv.includes(`--${name}`);
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const ME = 'ab'.repeat(32);
const PEER = 'a1'.repeat(32);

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

/** Seite der Oberfläche über das DevTools-Protokoll (wie in video-e2e.js). */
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
    const page = new Page(ws);
    await page.send('Runtime.enable');
    return page;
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

  /** Echter Mausklick in die Mitte von selector. */
  async clickCenter(selector) {
    const r = await this.eval(`(() => { const r = document.querySelector(${JSON.stringify(selector)}).getBoundingClientRect(); return { x: r.x + r.width / 2, y: r.y + r.height / 2 }; })()`);
    await this.send('Input.dispatchMouseEvent', { type: 'mouseMoved', x: r.x, y: r.y, button: 'none' });
    await this.send('Input.dispatchMouseEvent', { type: 'mousePressed', x: r.x, y: r.y, button: 'left', buttons: 1, clickCount: 1 });
    await this.send('Input.dispatchMouseEvent', { type: 'mouseReleased', x: r.x, y: r.y, button: 'left', buttons: 0, clickCount: 1 });
  }

  async theme(dark) {
    await this.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: dark ? 'dark' : 'light' }] });
    await sleep(dark ? 450 : 300);
  }

  /** Bildschirmfoto nach dir/name.png (offscreen gezeichnet). */
  async shot(dir, name) {
    if (!dir) return;
    const r = await this.send('Page.captureScreenshot', { format: 'png' });
    fs.writeFileSync(path.join(dir, `${name}.png`), Buffer.from(r.data, 'base64'));
  }
}

/** Nachrichten des Testchats; file kommt bei jeder Liste frisch aus DemoFiles (wie DesktopApi.kt). */
function chatMessages(now) {
  const min = 60000;
  const base = (id, o) => ({ id, outgoing: false, sender: 'Lucas Brandt', senderKey: PEER, kind: 0, text: null, time: now, status: 3, deleted: false, edited: false, forwarded: false, system: false, image: null, voice: null, file: null, link: null, location: null, reply: null, album: null, reactions: [], canEdit: false, forwardable: true, ...o });
  const file = (id, o) => base(id, { kind: 5, ...o });
  const mine = { outgoing: true, sender: 'Du', senderKey: ME };
  const filler = (id, minute) => base(id, { text: 'Kurz dazwischen, damit sich der Verlauf scrollen lässt. '.repeat(3), time: now - minute * min });
  return [
    base('t1', { text: 'Ich schick dir mal eine Videonotiz 📹', time: now - 40 * min }),
    file('n1', { time: now - 39 * min }),
    filler('f1', 38),
    file('n2', { ...mine, time: now - 37 * min, reply: { id: 'n1', kind: 5, sender: 'Lucas Brandt', text: '📹 Videonotiz' } }),
    base('r1', { ...mine, text: 'Hast du die gesehen?', time: now - 36 * min, reply: { id: 'n2', kind: 5, sender: 'Du', text: '📹 Videonotiz' } }),
    filler('f2', 35),
    file('nfwd', { forwarded: true, time: now - 34 * min }),
    filler('f3', 33),
    file('vold', { time: now - 32 * min }),
    filler('f4', 31),
    file('nphone', { time: now - 30 * min }),
  ];
}

/** Übrig gebliebene Electron-Prozesse dieses Laufs (am Datenordner erkennbar) per PID beenden. */
function killLeftovers(dataDir) {
  let out = '';
  try {
    out = execFileSync('ps', ['-eo', 'pid=,args='], { encoding: 'utf8' });
  } catch {
    return 0;
  }
  let n = 0;
  for (const line of out.split('\n')) {
    const m = /^\s*(\d+)\s+(.*)$/.exec(line);
    if (!m || !m[2].includes(dataDir) || Number(m[1]) === process.pid) continue;
    try {
      process.kill(Number(m[1]), 'SIGKILL');
      n++;
    } catch {
      // schon weg
    }
  }
  return n;
}

async function main() {
  const dir = path.resolve(arg('dir', null) || path.join(ROOT, 'build-test', `videonote-e2e-${process.pid}`));
  fs.mkdirSync(dir, { recursive: true });
  const dataDir = path.join(dir, 'data');
  fs.rmSync(dataDir, { recursive: true, force: true });
  const port = Number(arg('port', 47557));
  const debugPort = Number(arg('debug-port', 9415));
  const shots = arg('shots', null) ? path.resolve(arg('shots', null)) : null;
  if (shots) fs.mkdirSync(shots, { recursive: true });

  console.log('Videos mit ffmpeg …');
  const v = makeDemoVideos(path.join(dir, 'videos'));
  const now = Date.now();
  const messages = chatMessages(now);
  let phone = null;
  let pushTimer = null;
  const files = new DemoFiles(() => {
    clearTimeout(pushTimer);
    pushTimer = setTimeout(() => pushMessages(), 150);
  });
  const note = { ...v['note.mp4'], videoNote: true };
  files.add('n1', { ...note, name: 'PTV_20261006_120000.mp4' });
  files.add('n2', { ...note, name: 'PTV_20261006_120100.mp4', own: true });
  files.add('nfwd', { ...note, name: 'PTV_20261006_120200.mp4' });
  files.add('nphone', { ...note, name: 'PTV_20261006_120300.mp4', onPhone: false, phoneMs: 120 });
  // Ein Video ohne Kennzeichen (oder von einem älteren Handy): bleibt ein Video.
  files.add('vold', { ...v['clip.mp4'], name: 'VID_alt.mp4' });
  const fresh = () => messages.map((m) => (files.files.has(m.id) ? { ...m, file: files.json(m.id) } : m));
  const pushMessages = () => phone?.send({ t: 'event', e: 'messages', chat: 'aa11', messages: fresh() });
  const chats = [
    { id: 'aa11', title: 'Lucas Brandt', group: false, peerKey: PEER, avatarId: null, lastText: '📹 Videonotiz', lastKind: 5, lastOutgoing: false, lastStatus: 3, lastTime: now - 30 * 60000, unread: 0, muted: false, pinned: false, favorite: false, online: true, status: 'online', typing: false },
  ];
  const handler = async (req) => {
    const r = await files.handle(req);
    if (r !== undefined) return r;
    switch (req.t) {
      case 'profile':
        return { name: 'Anna', about: '', key: ME, shortId: 'abcd1234', avatarId: null };
      case 'chats':
        return { chats };
      case 'open':
        return { chat: req.chat, messages: req.chat === 'aa11' ? fresh() : [] };
      case 'more':
        return { chat: req.chat, messages: [] };
      case 'read':
      case 'close':
      case 'typing':
        return {};
      default:
        throw new Error('Nur auf dem Handy');
    }
  };

  const log = fs.createWriteStream(path.join(dir, 'electron.log'));
  const env = {
    ...process.env,
    MESHUP_HIDDEN: '1',
    MESHUP_NO_TRAY: '1',
    MESHUP_NO_UPDATE: '1',
    MESHUP_PRINT_PAIRING: '1',
    MESHUP_DATA_DIR: dataDir,
    MESHUP_PORT: String(port),
  };
  delete env.ELECTRON_RUN_AS_NODE;
  const child = spawn(require(path.join(ROOT, 'node_modules', 'electron')), [ROOT, `--remote-debugging-port=${debugPort}`, '--lang=de'], { env, stdio: ['ignore', 'pipe', 'pipe'] });
  console.log(`Electron PID ${child.pid}`);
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
  try {
    const link = parsePairing(await pairing);
    phone = await connectPhone({ address: `127.0.0.1:${port}`, desktopKey: link.key, identity: KeyPair.generate(), secret: link.secret, name: 'Simuliertes Handy', handler });
    page = await Page.open(debugPort);
    await waitFor('Chatliste', () => page.eval(`S.chats.length > 0 && !!document.querySelector('.chat-row')`), 20000, 200);
    await page.eval(`openChat('aa11')`);
    await waitFor('Videonotizen im Chat', () => page.eval(`document.querySelectorAll('#messages .vnote-wrap[data-vnote]').length >= 4`), 10000);
    await run(page, { shots, files });
    check('Keine Fehler in der Oberfläche', page.problems.length === 0, page.problems.slice(0, 4).join(' | '));
  } catch (e) {
    if (page) {
      console.log('Meldungen der Oberfläche:', page.problems.slice(0, 8));
      console.log('Stand:', await page.eval(`JSON.stringify({ open: S.open, msgs: S.msgs.length, notes: document.querySelectorAll('#messages [data-vnote]').length, player: VN.player && VN.player.id, want: VN.want })`).catch((x) => x.message));
    }
    throw e;
  } finally {
    files.stop();
    clearTimeout(pushTimer);
    page?.ws.close();
    phone?.close?.();
    child.kill();
    await Promise.race([exited, sleep(5000)]);
    const left = killLeftovers(dataDir);
    if (left) console.log(`${left} übrig gebliebene Prozesse beendet`);
    if (!flag('keep') && !arg('dir', null)) fs.rmSync(dir, { recursive: true, force: true });
  }
  const failed = results.filter((r) => !r.ok);
  console.log(`\n${results.length - failed.length}/${results.length} bestanden`);
  if (failed.length) process.exitCode = 1;
}

/** Zustand einer Videonotiz im Chat. */
function noteState(page, id) {
  return page.eval(`(() => {
    const wrap = document.querySelector('#messages [data-vnote="${id}"]');
    if (!wrap) return null;
    const v = wrap.querySelector('video');
    const r = wrap.getBoundingClientRect();
    const arc = wrap.querySelector('.vnote-ring .arc');
    return {
      cls: wrap.className, playing: wrap.classList.contains('playing'), loud: wrap.classList.contains('loud'),
      video: !!v, time: v ? v.currentTime : null, paused: v ? v.paused : null, muted: v ? v.muted : null, loop: v ? v.loop : null,
      w: r.width, ring: getComputedStyle(wrap.querySelector('.vnote-ring')).opacity, offset: arc ? parseFloat(arc.style.strokeDashoffset) : null,
      badge: (() => { const b = wrap.querySelector('.vnote-badge'); return b.hidden ? '' : b.querySelector('svg') ? 'icon' : b.textContent; })(),
      label: wrap.querySelector('.vnote-time').textContent,
    };
  })()`);
}

/** Wie viele Videonotizen laufen gerade (und welche). */
const runningNotes = (page) => page.eval(`[...document.querySelectorAll('#messages .vnote-wrap')].filter((w) => { const v = w.querySelector('video'); return v && !v.paused; }).map((w) => w.dataset.vnote)`);

async function scrollNote(page, id) {
  await page.eval(`document.querySelector('#messages [data-vnote="${id}"]').scrollIntoView({ block: 'center' })`);
  await sleep(600);
}

async function run(page, { shots, files }) {
  await page.theme(false);

  // ---------------------------------------------------------------- Darstellung
  const look = await page.eval(`(() => {
    const notes = [...document.querySelectorAll('#messages .vnote-wrap')].map((w) => w.dataset.vnote);
    const asVideo = [...document.querySelectorAll('#messages .image.video[data-vid]')].map((b) => b.dataset.vid);
    const n1 = document.querySelector('#messages [data-vnote="n1"]');
    const circle = getComputedStyle(n1.querySelector('.vnote')).borderRadius;
    const bubble = !!n1.closest('.bubble');
    // Wie in der App steht die Zeit im Verlauf unter der Gruppe (keine Pille am Kreis).
    const meta = document.querySelector('#messages .msg[data-id="n2"] .meta-below .meta');
    const pill = !!document.querySelector('#messages .msg[data-id="n2"] .note-meta-row');
    return { notes, asVideo, circle, bubble, meta: meta ? meta.textContent : null, tick: !!meta?.querySelector('.tick'), pill };
  })()`);
  check('Videonotizen rund ohne Blase', look.notes.length === 4 && look.circle === '50%' && !look.bubble, look.notes.join(', '));
  check('Video ohne Kennzeichen bleibt ein Video', look.asVideo.includes('vold') && !look.asVideo.some((id) => look.notes.includes(id)), look.asVideo.join(', '));
  check('Uhrzeit und Haken unter dem Kreis (wie unter jeder Gruppe)', /\d{1,2}:\d{2}/.test(look.meta || '') && look.tick && !look.pill, `„${look.meta}“`);
  const quote = await page.eval(`(() => {
    const q = document.querySelector('#messages .msg[data-id="r1"] .quote');
    return { text: q.querySelector('.q-text').textContent, round: !!q.querySelector('.q-thumb.round'), play: !!q.querySelector('.q-thumb .icon') };
  })()`);
  check('Zitat: „Videonotiz“ mit rundem Vorschaubild (ohne Emoji)', quote.text === 'Videonotiz' && quote.round && !quote.play, `„${quote.text}“`);
  const head = await page.eval(`(() => { const h = document.querySelector('#messages .msg[data-id="n2"] .note-head .quote .q-text'); return h ? h.textContent : null; })()`);
  check('Antwort-Videonotiz zeigt das Zitat über dem Kreis', head === 'Videonotiz', `„${head}“`);
  const fwd = await page.eval(`!!document.querySelector('#messages .msg[data-id="nfwd"] .note-head .forwarded')`);
  check('Weitergeleitete Videonotiz: „Weitergeleitet“ über dem Kreis', fwd);

  // ---------------------------------------------------------------- Stumm in Schleife, immer nur eine
  await scrollNote(page, 'n1');
  await waitFor('n1 läuft stumm', async () => {
    const s = await noteState(page, 'n1');
    return s.video && s.paused === false && s.time > 0.2 ? s : null;
  }, 10000, 100);
  const muted = await noteState(page, 'n1');
  check('Die sichtbare läuft stumm in Schleife', muted.muted && muted.loop && !muted.loud && muted.ring === '0', `t=${muted.time.toFixed(2)} s, „${muted.label}“`);
  const running = await runningNotes(page);
  check('Immer nur eine läuft', running.length === 1 && running[0] === 'n1', running.join(', '));
  await page.shot(shots, 'videonotiz-chat');

  // Beim Scrollen hält sie an, danach läuft sie (bzw. die nun sichtbare) weiter.
  await page.eval(`(() => { const m = document.getElementById('messages'); m.scrollTop += 2; m.dispatchEvent(new Event('scroll')); })()`);
  await sleep(60);
  const scrolling = await runningNotes(page);
  check('Beim Scrollen läuft keine', scrolling.length === 0, scrolling.join(', '));
  await waitFor('nach dem Scrollen wieder eine', async () => (await runningNotes(page)).length === 1, 3000, 50);

  // ---------------------------------------------------------------- Klick: größer, mit Ton, Ring
  const small = await noteState(page, 'n1');
  await page.clickCenter('#messages [data-vnote="n1"]');
  const loud = await waitFor('n1 mit Ton', async () => {
    const s = await noteState(page, 'n1');
    return s.loud && s.paused === false && s.time > 0.3 ? s : null;
  }, 8000, 50);
  await sleep(350);
  const loud2 = await noteState(page, 'n1');
  check('Klick: mit Ton von vorn', loud.muted === false && loud.loop === false, `t=${loud.time.toFixed(2)} s`);
  check('Klick: etwas größer', loud2.w > small.w * 1.1 && loud2.w < small.w * 1.2, `${small.w.toFixed(0)} → ${loud2.w.toFixed(0)} px`);
  check('Ring läuft außen herum', loud2.ring === '1' && loud2.offset < loud.offset, `Versatz ${loud.offset.toFixed(1)} → ${loud2.offset.toFixed(1)}`);
  check('Unten die Stelle statt der Länge', /^0:0[0-2]$/.test(loud2.label), `„${loud2.label}“`);
  await page.shot(shots, 'videonotiz-mit-ton');

  await page.clickCenter('#messages [data-vnote="n1"]');
  await sleep(250);
  const paused = await noteState(page, 'n1');
  check('Erneut klicken hält an (Play in der Mitte)', paused.paused && paused.loud && paused.badge === 'icon', paused.cls);
  await page.clickCenter('#messages [data-vnote="n1"]');
  const back = await waitFor('nach dem Ende wieder klein und stumm', async () => {
    const s = await noteState(page, 'n1');
    return !s.loud && s.muted ? s : null;
  }, 8000, 100);
  await sleep(500);
  const looping = await noteState(page, 'n1');
  check('Am Ende wieder klein und stumm in Schleife', !back.loud && looping.loop && looping.paused === false && Math.abs(looping.w - small.w) < 2, `${looping.w.toFixed(0)} px`);

  // ---------------------------------------------------------------- Weggescrollt mit Ton
  await page.clickCenter('#messages [data-vnote="n1"]');
  await waitFor('n1 wieder mit Ton', async () => (await noteState(page, 'n1')).loud, 4000, 50);
  await page.eval(`document.getElementById('messages').scrollTop = document.getElementById('messages').scrollHeight`);
  await sleep(700);
  const away = await noteState(page, 'n1');
  check('Weggescrollt: Ton aus, wieder klein', !away.loud, away.cls);

  // ---------------------------------------------------------------- Noch nicht auf dem Handy
  await scrollNote(page, 'nphone');
  const missing = await noteState(page, 'nphone');
  check('Nicht auf dem Handy: Laden-Symbol, läuft nicht', missing.badge === 'icon' && !missing.video, missing.cls);
  await page.clickCenter('#messages [data-vnote="nphone"]');
  await waitFor('Handy lädt', () => files.log.some((e) => e.t === 'download' && e.id === 'nphone'), 4000, 50);
  check('Klick holt sie aufs Handy', true);
  await waitFor('danach fertig und stumm', async () => {
    const s = await noteState(page, 'nphone');
    return s.cls.includes('ready') && s.video && s.paused === false ? s : null;
  }, 15000, 100);
  check('Fertig auf dem Handy: läuft stumm', true);

  // ---------------------------------------------------------------- Dunkel
  await page.theme(true);
  await scrollNote(page, 'n2');
  await page.shot(shots, 'videonotiz-dunkel');
  const dark = await page.eval(`getComputedStyle(document.querySelector('#messages .msg[data-id="n2"] .vnote')).borderTopColor`);
  check('Dunkel: Rand in der Blasenfarbe', !!dark && dark !== 'rgba(0, 0, 0, 0)', dark);
  await page.theme(false);
}

main().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
