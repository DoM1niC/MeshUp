'use strict';

/**
 * Ende-zu-Ende-Test der Anrufe ohne echtes Handy. Startet MeshUp unsichtbar (Electron mit
 * Kamera- und Mikrofon-Attrappe), koppelt ein simuliertes Handy (phone-sim.js) mit „calls: 1“
 * und spielt dessen CallManager: Anrufzustände (Ereignis „call“), Ton als Sinus („ca“) und Bild
 * als echtes H.264 aus ffmpeg („cv“). Geprüft wird über das DevTools-Protokoll und an der
 * Leitung: Was sendet der Computer (dekodierbarer Ton mit Pegel vom Mikrofon, Videobilder mit
 * SPS/PPS als config), was spielt er ab und zeichnet er, und folgt er der Bedienung.
 *
 *   node tools/call-e2e.js [--dir <Datenordner>] [--port 47495] [--debug-port 9353] [--keep] [--shots <Ordner>]
 *
 * --keep lässt den Datenordner stehen (Protokoll von Electron in electron.log), --shots legt
 * Bildschirmfotos der Anrufansichten ab (hell und dunkel; das Fenster bleibt unsichtbar). Ohne
 * ffmpeg schickt das Handy die Bilder des Computers zurück statt eigener.
 */
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawn, execFileSync } = require('node:child_process');
const C = require('../src/renderer/callcodec');
const { KeyPair } = require('../src/main/noise');
const { connectPhone, parsePairing } = require('./phone-sim');

const ROOT = path.join(__dirname, '..');
const arg = (name, fallback) => {
  const i = process.argv.indexOf(`--${name}`);
  return i >= 0 ? process.argv[i + 1] : fallback;
};
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

const PEER = 'a1'.repeat(32);
const TOM = 'b2'.repeat(32);
const STEVEN = 'c3'.repeat(32);
const MIA = 'd4'.repeat(32);
const LENA = 'e5'.repeat(32);
const FAST = { width: 640, height: 480, fps: 24, bitrate: 800000, maxPacket: 49152 };
const RELAY = { width: 480, height: 360, fps: 20, bitrate: 350000, maxPacket: 16384 };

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

/** Seite der Oberfläche über das DevTools-Protokoll. */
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
    /** Fehler und Warnungen der Oberfläche (Konsole, nicht abgefangene Ausnahmen). */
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

  /** Bildschirmfoto (offscreen gezeichnet) nach dir/name.png; ohne dir nichts. */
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

function joinNals(bytes, units) {
  return Buffer.concat(units.flatMap((u) => [Buffer.from([0, 0, 0, 1]), Buffer.from(bytes.subarray(u.start, u.end))]));
}

/** Testbild als H.264 (Baseline) aus ffmpeg, je Bild wie MediaCodec in der App: config (SPS/PPS) und data. */
function h264Frames() {
  try {
    const raw = execFileSync(
      'ffmpeg',
      ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', 'testsrc2=size=640x480:rate=24', '-t', '10', '-c:v', 'libx264', '-profile:v', 'baseline', '-level', '3.0', '-pix_fmt', 'yuv420p', '-preset', 'veryfast', '-tune', 'zerolatency', '-x264-params', 'keyint=48:min-keyint=48:scenecut=0:aud=1:repeat-headers=1', '-bsf:v', 'h264_mp4toannexb', '-f', 'h264', '-'],
      { maxBuffer: 256 * 1024 * 1024 },
    );
    const frames = [];
    let current = null;
    for (const u of C.nalUnits(raw)) {
      if (u.type === 9 || !current) {
        current = [];
        frames.push(current);
        if (u.type === 9) continue;
      }
      current.push(u);
    }
    return frames
      .filter((list) => list.some((u) => u.type === 1 || u.type === 5))
      .map((list) => {
        const config = list.filter((u) => u.type === 7 || u.type === 8);
        return { keyframe: list.some((u) => u.type === 5), config: config.length ? joinNals(raw, config) : null, data: joinNals(raw, list.filter((u) => u.type === 1 || u.type === 5)) };
      });
  } catch (e) {
    console.log(`(kein ffmpeg: ${e.message.split('\n')[0]} – Bilder des Computers kommen zurück)`);
    return null;
  }
}

/** Was der Computer ans Handy schickt: Ton- und Bildpakete mit Ankunftszeit. */
class Wire {
  constructor(phone) {
    this.audio = [];
    this.video = [];
    phone.onMessage((m) => {
      if (m.t === 'ca') this.audio.push({ at: Date.now(), bytes: C.fromBase64(m.d) });
      else if (m.t === 'cv') this.video.push({ at: Date.now(), fragments: m.f.map((f) => C.fromBase64(f)) });
    });
  }

  /** Bilder ab Index from zusammengesetzt (wie auf der Gegenseite). */
  frames(from = 0) {
    const r = new C.VideoReassembler(() => 0);
    const out = [];
    for (const v of this.video.slice(from)) {
      for (const f of v.fragments) {
        const frame = r.accept(f);
        if (frame) out.push({ ...frame, at: v.at, fragments: v.fragments });
      }
    }
    return out;
  }
}

/** Ton eines Teilnehmers vom Handy: Sinus (oder Stille), 50 Pakete pro Sekunde ohne Drift. */
function streamAudio(phone, key, freq, amplitude) {
  const state = C.encoderState();
  const started = Date.now();
  let n = 0;
  const timer = setInterval(() => {
    const due = Math.floor((Date.now() - started) / 20);
    for (; n <= due; n++) {
      const pcm = new Int16Array(C.FRAME);
      for (let i = 0; i < C.FRAME; i++) pcm[i] = Math.round(amplitude * Math.sin((2 * Math.PI * freq * (n * C.FRAME + i)) / C.RATE));
      const packet = C.audioPacket(n & 0xffff, C.adpcmEncode(pcm, C.FRAME, state));
      phone.send({ t: 'event', e: 'ca', k: key, d: C.toBase64(packet) });
    }
  }, 5);
  return { stop: () => clearInterval(timer) };
}

/**
 * Bild der Gegenseite vom Handy: 24 Bilder pro Sekunde, jedes Fragment einzeln, Nummern laufen über
 * alle Ströme eines Anrufs weiter. skip(n) lässt die nächsten n Bilder aus (Lücke) – und ein direkt
 * folgendes Schlüsselbild auch, sonst wäre die Lücke gleich wieder geheilt und niemand fragte nach.
 */
function streamVideo(phone, key, frames, { rotation = 90, from = 0 } = {}) {
  const started = Date.now();
  let n = 0;
  let skipping = 0;
  const timer = setInterval(() => {
    const due = Math.floor(((Date.now() - started) * 24) / 1000);
    for (; n <= due; n++) {
      if (skipping > 0) {
        skipping--;
        if (skipping === 0 && frames[(n + 1) % frames.length].keyframe) skipping++;
        continue;
      }
      const f = frames[n % frames.length];
      const seq = from + n;
      const packets = C.splitFrame({ seq, timestampMs: Math.round((seq * 1000) / 24), keyframe: f.keyframe, rotation, width: 640, height: 480, config: f.keyframe ? f.config : null, data: f.data }, FAST.maxPacket);
      for (const p of packets) phone.send({ t: 'event', e: 'cv', k: key, d: C.toBase64(p) });
    }
  }, 10);
  return {
    stop: () => clearInterval(timer),
    skip: (count) => {
      skipping += count;
    },
    get next() {
      return from + n;
    },
  };
}

/** Bilder des Computers als H.264-Datei – ffmpeg sagt, ob sie sich dekodieren lassen. */
function decodableFrames(frames, dir) {
  const file = path.join(dir, 'vom-computer.h264');
  fs.writeFileSync(file, Buffer.concat(frames.map((f) => Buffer.concat([f.keyframe && f.config ? Buffer.from(f.config) : Buffer.alloc(0), Buffer.from(f.data)]))));
  try {
    const out = execFileSync('ffprobe', ['-v', 'error', '-count_frames', '-select_streams', 'v:0', '-show_entries', 'stream=nb_read_frames,width,height,profile', '-of', 'json', file]).toString();
    return JSON.parse(out).streams[0];
  } catch {
    return null;
  }
}

function meanLevel(packets) {
  const pcm = new Int16Array(C.FRAME);
  return packets.map((p) => (C.adpcmDecode(p.bytes, 2, p.bytes.length - 2, pcm) === C.FRAME ? C.meanLevel(pcm) : -1));
}

function chats(groupCall = null) {
  const now = Date.now();
  const base = { avatarId: null, lastKind: 0, lastOutgoing: false, lastStatus: 3, unread: 0, muted: false, pinned: false, favorite: false, online: false, typing: false, active: true, admin: false };
  return [
    { ...base, id: 'aa11', title: 'Lucas Brandt', group: false, peerKey: PEER, lastText: 'Bis morgen!', lastTime: now - 60000, status: 'online', online: true },
    { ...base, id: 'g1', title: 'Schweden 2026', group: true, peerKey: null, lastText: 'Tom: 😅', lastTime: now - 120000, status: null, groupCall },
  ];
}

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-call-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47495));
  const shots = arg('shots', null);
  if (shots) fs.mkdirSync(shots, { recursive: true });
  const debugPort = Number(arg('debug-port', 9353));
  const log = fs.createWriteStream(path.join(dir, 'electron.log'));
  const env = { ...process.env, MESHUP_HIDDEN: '1', MESHUP_NO_TRAY: '1', MESHUP_NO_UPDATE: '1', MESHUP_PRINT_PAIRING: '1', MESHUP_DATA_DIR: path.join(dir, 'data'), MESHUP_PORT: String(port) };
  delete env.ELECTRON_RUN_AS_NODE;
  const child = spawn(require('electron'), [ROOT, `--remote-debugging-port=${debugPort}`, '--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream', '--lang=de'], { env, stdio: ['ignore', 'pipe', 'pipe'] });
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
  const streams = [];
  try {
    const link = parsePairing(await pairing);
    const frames = h264Frames();

    // Simuliertes Handy: beantwortet Anfragen und merkt sich die Anruf-Befehle.
    const rpcs = [];
    let call = null;
    // Wie das Handy: elapsed = ms seit „verbunden“ zum Sendezeitpunkt.
    let since = null;
    const sendCall = (next) => {
      if (!next || next.id !== call?.id) since = next?.elapsed != null ? Date.now() - next.elapsed : null;
      call = next;
      phone.send({ t: 'event', e: 'call', call });
    };
    const update = (patch) => {
      if ('elapsed' in patch) since = patch.elapsed == null ? null : Date.now() - patch.elapsed;
      const next = { ...call, ...patch };
      if (since !== null && !('elapsed' in patch)) next.elapsed = Date.now() - since;
      sendCall(next);
    };
    const handler = (req) => {
      if (req.t.startsWith('call')) {
        rpcs.push({ ...req, at: Date.now() });
        return {};
      }
      switch (req.t) {
        case 'profile':
          return { name: 'Anna', about: '', key: 'ab'.repeat(32), shortId: 'abcd1234', avatarId: null };
        case 'chats':
          return { chats: chats() };
        case 'open':
          return { chat: req.chat, messages: [] };
        case 'read':
        case 'close':
        case 'typing':
          return {};
        default:
          throw new Error('Nur auf dem Handy');
      }
    };
    const rpc = (t, after = 0, match = () => true) => waitFor(`Anfrage ${t}`, () => rpcs.find((r) => r.t === t && r.at >= after && match(r)), 8000);
    phone = await connectPhone({
      address: `127.0.0.1:${port}`,
      desktopKey: link.key,
      identity: KeyPair.generate(),
      secret: link.secret,
      name: 'Simuliertes Handy',
      handler,
      features: { calls: 1 },
    });
    const wire = new Wire(phone);
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await waitFor('verbunden mit Anruf-Fähigkeit', () => page.eval('S.app?.connected && S.app.calls === 1 && S.chats.length === 2'), 15000);
    check('Hello mit „calls“ kommt in der Oberfläche an', true);
    const permissions = await page.eval("Promise.all(['camera', 'microphone', 'geolocation'].map((name) => navigator.permissions.query({ name }).then((p) => p.state)))");
    check('Kamera und Mikrofon für die eigene Oberfläche erlaubt, anderes nicht', permissions.join() === 'granted,granted,denied', permissions.join());

    // ------------------------------------------------------------ Knöpfe
    await page.eval("openChat('aa11')");
    const oneToOne = await waitFor('Knöpfe im Einzelchat', () => page.eval("document.querySelectorAll('#call-btns button').length"));
    check('Einzelchat: Video- und Sprachanruf im Chatkopf', oneToOne === 2, `${oneToOne} Knöpfe`);
    await page.shot(shots, '01-chatkopf');
    await page.shot(shots, '01-chatkopf', true);
    await page.eval("openChat('g1')");
    const group = await waitFor('Knopf in der Gruppe', () => page.eval("document.querySelectorAll('#call-btns button').length"));
    check('Gruppe: ein Knopf für den Gruppenanruf', group === 1);

    // „Beitreten“ bei laufendem Gruppenanruf.
    phone.send({ t: 'event', e: 'chats', chats: chats({ id: 'gc-join', count: 3 }) });
    await waitFor('Beitreten-Hinweis', () => page.eval("!!document.querySelector('.call-join-btn')"));
    await page.shot(shots, '02-beitreten');
    await page.shot(shots, '02-beitreten', true);
    check('Laufender Gruppenanruf: Hinweis mit „Beitreten“ und Symbol in der Chatliste', await page.eval("document.querySelector('.call-join-text span')?.textContent === '3 Teilnehmer' && !!document.querySelector('.chat-row .call-live')"));
    let mark = Date.now();
    await page.click('.call-join-btn');
    const join = await rpc('callJoin', mark);
    check('Beitreten schickt callJoin mit dem Chat', join.chat === 'g1');
    await waitFor('Mikrofon fürs Beitreten', () => page.eval('MeshCallAudio.running'));
    sendCall({ id: 'gc-join', phase: 'ended', group: true, video: false, chat: 'g1', name: 'Schweden 2026', participants: [], here: false, device: 'phone', endReason: 'Anruf beendet', muted: false });
    phone.send({ t: 'event', e: 'call', call: null });
    phone.send({ t: 'event', e: 'chats', chats: chats() });
    await waitFor('Ansicht nach Beitreten-Test zu', () => page.eval("!document.getElementById('call-layer') && !document.getElementById('call-bar') && !MeshCallAudio.running"), 8000);

    // ------------------------------------------------------------ Eingehender Sprachanruf
    await page.eval("openChat('aa11')");
    const voice = { id: 'v1', phase: 'incoming', outgoing: false, video: false, group: false, chat: 'aa11', name: 'Lucas Brandt', avatar: null, peerKey: PEER, caller: null, participants: [], elapsed: null, muted: false, device: 'phone', here: false, cameraOn: false, remoteCamera: false, remotePaused: false, transport: 'WLAN', profile: null, endReason: null };
    sendCall(voice);
    await waitFor('Klingeln', () => page.eval("!!document.querySelector('#call-layer .call-ctl.accept') && MeshCallTones.mode === 'ring'"));
    check('Eingehend: Anrufansicht mit Annehmen/Ablehnen, Klingelton läuft', true);
    await page.shot(shots, '03-eingehend');
    check('Chatkopf: keine neuen Anrufe während es klingelt', await page.eval("[...document.querySelectorAll('#call-btns button')].every((b) => b.disabled)"));
    mark = Date.now();
    await page.click('#call-layer .call-ctl.accept button');
    const accept = await rpc('callAccept', mark);
    check('Annehmen schickt callAccept', !!accept);
    check('Klingelton aus nach dem Annehmen', await page.eval("MeshCallTones.mode !== 'ring'"));
    update({ phase: 'connected', elapsed: 0, here: true, device: 'desktop' });
    const lucas = streamAudio(phone, PEER, 440, 8000);
    streams.push(lucas);
    await sleep(3500);
    const voiceAudio = wire.audio.slice();
    const lengths = new Set(voiceAudio.map((p) => p.bytes.length));
    const rate = voiceAudio.length ? (voiceAudio.length * 1000) / (voiceAudio[voiceAudio.length - 1].at - voiceAudio[0].at + 20) : 0;
    check('Computer sendet Ton: 20-ms-Pakete seq|ADPCM (165 Byte), etwa 50 pro Sekunde', voiceAudio.length > 100 && lengths.size === 1 && lengths.has(165) && rate > 40 && rate < 60, `${voiceAudio.length} Pakete, ${rate.toFixed(1)}/s`);
    const levels = meanLevel(voiceAudio);
    check('Ton des Computers ist dekodierbar und hat Pegel vom (Attrappen-)Mikrofon', levels.every((l) => l >= 0) && Math.max(...levels) > 300, `größter mittlerer Pegel ${Math.round(Math.max(...levels))}`);
    const played = await page.eval('MeshCallAudio.last');
    const peer = played?.peers?.find((p) => p[0] === PEER);
    check('Eingehender Ton wird abgespielt (Pegel am Ausgang)', !!peer && peer[2].played > 100 && played.out > 0.1, peer ? `gespielt ${peer[2].played}, verdeckt ${peer[2].concealed}, Ziel ${peer[2].target * 20} ms, Ausgang ${played.out.toFixed(2)}` : 'kein Absender');
    check('„Spricht gerade“ am Profilbild der Gegenseite', await page.eval("!!document.querySelector('.call-avatar.speaking')"));
    check('Anrufdauer läuft', /^0:0[2-4]$/.test(await page.eval("document.querySelector('#call-layer .call-status-text')?.textContent")));
    await page.shot(shots, '04-gespraech');

    // Stumm: Handy bekommt callMute, der Computer schickt keinen Ton mehr.
    mark = Date.now();
    await page.click('#call-layer .call-pill .call-ctl button');
    const mute = await rpc('callMute', mark);
    update({ muted: true });
    await sleep(300);
    let count = wire.audio.length;
    await sleep(700);
    check('Stumm: callMute {muted: true}, kein Ton mehr', mute.muted === true && wire.audio.length === count, `${wire.audio.length - count} Pakete danach`);
    mark = Date.now();
    await page.click('#call-layer .call-pill .call-ctl button');
    const unmute = await rpc('callMute', mark);
    update({ muted: false });
    await sleep(600);
    check('Ton wieder an: callMute {muted: false}, Ton fließt', unmute.muted === false && wire.audio.length > count + 10);

    // Verkleinern zur Leiste und zurück.
    await page.click('#call-layer .call-icon-btn');
    check('Verkleinern: schmale Leiste oben, Inhalt rutscht darunter', await page.eval("!!document.getElementById('call-bar') && !document.getElementById('call-layer') && document.body.classList.contains('has-call-bar')"));
    await page.shot(shots, '05-leiste');
    await page.shot(shots, '05-leiste', true);
    await page.click('#call-bar .call-bar-btn');
    check('„Zurück zum Anruf“ öffnet die Ansicht wieder', await page.eval("!!document.getElementById('call-layer')"));

    // Wiederverbinden: Piepen nur hier.
    update({ phase: 'reconnecting' });
    await waitFor('Piepen beim Wiederverbinden', () => page.eval("MeshCallTones.mode === 'reconnect'"));
    check('Verbindung wird wiederhergestellt: Piepen', true);
    update({ phase: 'connected', elapsed: 9000 });
    await waitFor('Piepen aus', () => page.eval('MeshCallTones.mode === null'));

    // Gerät wechseln: aufs Handy und zurück.
    mark = Date.now();
    await page.click('#call-layer .call-pill .call-ctl:nth-child(2) button');
    await rpc('callTransfer', mark);
    update({ here: false, device: 'phone' });
    await waitFor('Leiste „auf dem Handy“', () => page.eval("document.querySelector('#call-bar b')?.textContent === 'Anruf läuft auf dem Handy'"));
    await sleep(300);
    count = wire.audio.length;
    await sleep(600);
    check('Aufs Handy: callTransfer, Leiste „Anruf läuft auf dem Handy“, Mikrofon aus', wire.audio.length === count && !(await page.eval('MeshCallAudio.running')));
    await page.shot(shots, '06-auf-dem-handy');
    mark = Date.now();
    await page.click('#call-bar .call-bar-btn');
    await rpc('callTake', mark);
    update({ here: true, device: 'desktop' });
    await sleep(1200);
    check('Hierher holen: callTake, Ton läuft wieder hier', wire.audio.length > count + 20 && (await page.eval("!!document.getElementById('call-layer')")));

    // Auflegen.
    mark = Date.now();
    await page.click('#call-layer .call-ctl.end button');
    await rpc('callHangUp', mark);
    lucas.stop();
    update({ phase: 'ended', endReason: 'Anruf beendet', here: false });
    await sleep(200);
    check('Beendet: Grund wird angezeigt', (await page.eval("document.querySelector('#call-layer .call-status-text')?.textContent")) === 'Anruf beendet');
    phone.send({ t: 'event', e: 'call', call: null });
    await waitFor('alles aus', () => page.eval("!document.getElementById('call-layer') && !MeshCallAudio.running && MeshCallTones.mode === null"));
    check('Danach: Ansicht weg, Mikrofon und Töne aus', true);

    // ------------------------------------------------------------ Ausgehender Videoanruf
    mark = Date.now();
    await page.click('#call-btns button');
    const start = await rpc('callStart', mark);
    check('Videoanruf aus dem Chatkopf: callStart {chat, video: true}', start.chat === 'aa11' && start.video === true);
    const video = { ...voice, id: 'vid1', phase: 'calling', outgoing: true, video: true, here: true, device: 'desktop', cameraOn: true, remoteCamera: false, profile: FAST };
    sendCall(video);
    update({ phase: 'ringing' });
    await waitFor('Freizeichen', () => page.eval("MeshCallTones.mode === 'ringback'"));
    check('Klingelt beim Gegenüber: Freizeichen', true);
    await waitFor('Vorschau der Kamera', () => page.eval("!!document.querySelector('.call-preview')?.srcObject && !document.querySelector('.call-preview').hidden"));
    check('Eigene Kamera als Vorschau (gespiegelt)', (await page.eval("getComputedStyle(document.querySelector('.call-preview')).transform")).startsWith('matrix(-1'));
    let videoFrom = wire.video.length;
    update({ phase: 'connected', elapsed: 0, remoteCamera: true });
    const lucasAudio = streamAudio(phone, PEER, 523, 6000);
    streams.push(lucasAudio);
    const echo = !frames;
    let remote = null;
    if (!echo) {
      remote = streamVideo(phone, PEER, frames, { rotation: 90 });
      streams.push(remote);
    }
    await sleep(4000);
    let sent = wire.frames(videoFrom);
    const first = sent[0];
    const configTypes = first?.config ? C.nalUnits(first.config).map((u) => u.type) : [];
    const dataTypes = first ? C.nalUnits(first.data).map((u) => u.type) : [];
    check('Computer sendet Bilder: erstes ein Schlüsselbild mit SPS/PPS als config', !!first && first.keyframe && configTypes.join() === '7,8' && first.config[3] === 1 && dataTypes.length > 0 && dataTypes.every((t) => t === 5), first ? `config ${configTypes}, Bild ${dataTypes}` : 'keine Bilder');
    const fps = sent.length / ((sent[sent.length - 1].at - sent[0].at) / 1000 || 1);
    check('Bilder 640×480 mit Profil-Bildrate, Fragmente ≤ maxPacket', sent.every((f) => f.width === 640 && f.height === 480 && f.fragments.every((p) => p.length <= FAST.maxPacket)) && fps > 15 && fps < 30, `${sent.length} Bilder, ${fps.toFixed(1)}/s`);
    const keys = sent.filter((f) => f.keyframe);
    check('Schlüsselbilder spätestens alle 2 s, jedes mit config, keine Zwischenbilder mit config', keys.every((f) => f.config) && sent.every((f) => f.keyframe || !f.config) && keys.length >= 2);
    const probe = decodableFrames(sent, dir);
    check('ffmpeg dekodiert die Bilder des Computers', !!probe && Number(probe.nb_read_frames) >= sent.length - 1 && probe.width === 640, probe ? `${probe.nb_read_frames} Bilder, ${probe.profile}` : 'ffprobe fehlt');
    if (echo) {
      remote = { stop() {} };
      for (const f of sent) for (const p of C.splitFrame({ ...f, rotation: 90 }, FAST.maxPacket)) phone.send({ t: 'event', e: 'cv', k: PEER, d: C.toBase64(p) });
      await sleep(1000);
    }
    const stats = await page.eval('({ ...CALL.video.stats, remote: CALL.video.remote, canvasHidden: CALL.canvas.hidden })');
    check('Eingehendes Video wird dekodiert und gezeichnet (Drehung 90°)', stats.decoded > 30 && stats.drawn > 30 && stats.remote?.rotation === 90 && !stats.canvasHidden, `dekodiert ${stats.decoded}, gezeichnet ${stats.drawn}`);
    const pixels = await page.eval("(() => { const c = CALL.canvas; const d = c.getContext('2d').getImageData(0, 0, c.width, c.height).data; let bright = 0; for (let i = 0; i < d.length; i += 4 * 97) if (d[i] + d[i + 1] + d[i + 2] > 150) bright++; return { w: c.width, h: c.height, bright }; })()");
    check('Zeichenfläche zeigt das Bild', pixels.w > 0 && pixels.bright > 100, `${pixels.w}×${pixels.h}, ${pixels.bright} helle Proben`);
    await page.shot(shots, '07-video');

    // Signale: Schlüsselbild auf Anforderung, Stau senkt die Bitrate, verworfenes Bild ebenso.
    await sleep(1100);
    videoFrom = wire.video.length;
    mark = Date.now();
    phone.send({ t: 'event', e: 'callKeyframe' });
    const keyAfter = await waitFor('Schlüsselbild auf Anforderung', () => wire.frames(videoFrom).find((f) => f.keyframe), 3000);
    check('callKeyframe: nächstes Bild ist ein Schlüsselbild', keyAfter.at - mark < 600, `${keyAfter.at - mark} ms`);
    phone.send({ t: 'event', e: 'callSlow' });
    await sleep(400);
    let bitrate = await page.eval('CALL.video.stats.bitrate');
    check('callSlow: Bitrate auf 70 %', bitrate === 560000, `${bitrate}`);
    await sleep(700);
    videoFrom = wire.video.length;
    const dropAt = Date.now();
    phone.send({ t: 'event', e: 'callVideoDrop' });
    await sleep(1500);
    bitrate = await page.eval('CALL.video.stats.bitrate');
    const afterDrop = wire.frames(videoFrom);
    const firstKey = afterDrop.findIndex((f) => f.keyframe);
    // Was schon unterwegs war, darf noch ankommen; danach erst wieder ab einem Schlüsselbild.
    const inFlight = afterDrop.slice(0, Math.max(0, firstKey)).every((f) => f.at - dropAt < 120);
    check('callVideoDrop: Bitrate weiter gesenkt, weiter erst mit Schlüsselbild', bitrate === 392000 && firstKey >= 0 && inFlight, `${bitrate}, ${firstKey} Bilder vor dem Schlüsselbild`);

    // Lücke im eingehenden Bild: der Computer fordert ein Schlüsselbild an.
    if (!echo) {
      mark = Date.now();
      remote.skip(2);
      const signal = await rpc('callSignal', mark, (r) => r.type === 8).catch(() => null);
      check('Lücke im eingehenden Bild: callSignal {type: 8} (KEYFRAME)', signal?.type === 8);
    }

    // Anderes Profil (Mesh-Node): kleineres Bild, kleinere Fragmente.
    update({ profile: RELAY });
    await sleep(1500);
    videoFrom = wire.video.length;
    await sleep(1500);
    sent = wire.frames(videoFrom);
    check('Profil über Mesh-Node: 480×352, Fragmente ≤ 16 KiB', sent.length > 10 && sent.every((f) => f.width === 480 && f.height === 352 && f.fragments.every((p) => p.length <= RELAY.maxPacket)), sent[0] ? `${sent[0].width}×${sent[0].height}, ${sent.length} Bilder` : 'keine Bilder');

    // Bluetooth: kein Video.
    update({ profile: null, transport: 'Bluetooth' });
    await sleep(500);
    count = wire.video.length;
    await sleep(800);
    check('Bluetooth (profile null): kein Bild, Hinweis', wire.video.length === count && (await page.eval("document.querySelector('#call-layer .call-notice')?.textContent")) === 'Kein Video über Bluetooth – nur Ton');
    update({ profile: FAST, transport: 'WLAN' });

    // Kamera der Gegenseite aus: Platzhalter.
    remote.stop();
    update({ remoteCamera: false, remotePaused: true });
    await waitFor('Platzhalter', () => page.eval("CALL.canvas.hidden && document.querySelector('.call-placeholder .call-notice')?.textContent === 'Video pausiert'"));
    check('Gegenseite pausiert: Profilbild mit „Video pausiert“', true);
    await page.shot(shots, '08-video-pausiert');

    // Eigene Kamera aus.
    await sleep(800);
    mark = Date.now();
    await page.click('#call-layer .call-pill .call-ctl:nth-child(2) button');
    const cam = await rpc('callCamera', mark);
    update({ cameraOn: false });
    await sleep(400);
    count = wire.video.length;
    await sleep(800);
    check('Kamera aus: callCamera {on: false}, keine Bilder, Vorschau weg', cam.on === false && wire.video.length === count && (await page.eval("document.querySelector('.call-preview').hidden")));

    mark = Date.now();
    await page.click('#call-layer .call-ctl.end button');
    await rpc('callHangUp', mark);
    lucasAudio.stop();
    phone.send({ t: 'event', e: 'call', call: null });
    await waitFor('Video aus', () => page.eval('!CALL.video && !MeshCallAudio.running'));

    // ------------------------------------------------------------ Gruppenanruf
    await page.eval("openChat('g1')");
    const groupCall = {
      ...voice,
      id: 'g-call',
      group: true,
      chat: 'g1',
      name: 'Schweden 2026',
      peerKey: null,
      caller: 'Tom',
      phase: 'incoming',
      participants: [
        { key: TOM, name: 'Tom', avatar: null, state: 'joined' },
        { key: STEVEN, name: 'Steven', avatar: null, state: 'joined' },
        { key: MIA, name: 'Mia', avatar: null, state: 'ringing' },
        { key: LENA, name: 'Lena', avatar: null, state: 'connecting' },
      ],
    };
    sendCall(groupCall);
    await waitFor('Gruppenanruf klingelt', () => page.eval("document.querySelector('#call-layer .call-status-text')?.textContent === 'Tom ruft an'"));
    check('Eingehender Gruppenanruf: „Tom ruft an“', true);
    await page.shot(shots, '09-gruppe-eingehend');
    mark = Date.now();
    await page.click('#call-layer .call-ctl.accept button');
    await rpc('callAccept', mark);
    update({ phase: 'connected', elapsed: 0, here: true, device: 'desktop' });
    const tom = streamAudio(phone, TOM, 300, 7000);
    const steven = streamAudio(phone, STEVEN, 0, 0);
    streams.push(tom, steven);
    await sleep(2500);
    const tiles = await page.eval("[...document.querySelectorAll('.call-tile')].map((t) => ({ key: t.dataset.callKey, speaking: t.classList.contains('speaking'), state: t.querySelector('.call-tile-state').textContent }))");
    const tile = (k) => tiles.find((x) => x.key === k);
    check('Kacheln: ich und vier Teilnehmer mit Zustand', tiles.length === 5 && tile(MIA)?.state === 'Klingelt …' && tile(LENA)?.state === 'Verbinde …' && tile(TOM)?.state === '', tiles.map((x) => `${x.key.slice(0, 4)}:${x.state || 'dabei'}`).join(' '));
    check('Sprech-Ring nur bei Tom (spricht), nicht bei Steven (still)', tile(TOM)?.speaking && !tile(STEVEN)?.speaking);
    await page.shot(shots, '10-gruppe');
    const mix = await page.eval('MeshCallAudio.last');
    check('Mischung: je Absender ein eigener Jitterpuffer, Ausgang hat Pegel', mix.peers.length === 2 && mix.out > 0.1, `${mix.peers.length} Absender, Ausgang ${mix.out.toFixed(2)}`);
    groupCall.participants[2] = { ...groupCall.participants[2], state: 'declined' };
    groupCall.participants[3] = { ...groupCall.participants[3], state: 'unreachable' };
    update({ participants: groupCall.participants });
    await sleep(200);
    const gone = (key, text) => page.eval(`document.querySelector('.call-tile[data-call-key="${key}"]').classList.contains('gone') && document.querySelector('.call-tile[data-call-key="${key}"] .call-tile-state').textContent === '${text}'`);
    check('Abgelehnt bzw. nicht erreichbar: Kachel abgeblendet mit Zustand', (await gone(MIA, 'Abgelehnt')) && (await gone(LENA, 'Nicht erreichbar')));
    mark = Date.now();
    await page.click('#call-layer .call-ctl.end button');
    await rpc('callHangUp', mark);
    tom.stop();
    steven.stop();
    phone.send({ t: 'event', e: 'call', call: null });
    await waitFor('Gruppenanruf zu', () => page.eval("!document.getElementById('call-layer') && !MeshCallAudio.running"));

    // ------------------------------------------------------------ Am Handy angenommen
    sendCall({ ...voice, id: 'v2' });
    await waitFor('Klingeln (2)', () => page.eval("MeshCallTones.mode === 'ring' && !!document.getElementById('call-layer')"));
    update({ phase: 'connected', elapsed: 0, here: false, device: 'phone' });
    await waitFor('Leiste nach Annehmen am Handy', () => page.eval("!!document.getElementById('call-bar') && !document.getElementById('call-layer')"));
    check('Am Handy angenommen: Klingeln aus, Ansicht schrumpft zur Leiste, kein Mikrofon', await page.eval('MeshCallTones.mode === null && !MeshCallAudio.running'));
    phone.send({ t: 'event', e: 'call', call: null });
    await waitFor('Leiste weg', () => page.eval("!document.getElementById('call-bar')"));

    // ------------------------------------------------------------ Anruf auf dem Handy, dann Verbindung weg
    sendCall({ ...voice, id: 'p1', phase: 'connected', elapsed: 65000, here: false, device: 'phone' });
    await waitFor('Leiste für Anruf auf dem Handy', () => page.eval("!!document.getElementById('call-bar') && /^1:0[5-6]$/.test(document.querySelector('#call-bar .call-status-text').textContent)"));
    check('Anruf läuft auf dem Handy: Leiste mit Zeit, „Hierher holen“ und „Auflegen“', await page.eval("document.querySelectorAll('#call-bar .call-bar-btn').length === 2"));
    // Neues Fenster bzw. neu geladene Oberfläche: Der Hauptprozess reicht den Stand nach.
    await page.send('Page.reload');
    await waitFor('Leiste nach dem Neuladen', () => page.eval("typeof CALL === 'object' && CALL.call?.id === 'p1' && /^1:[01]\\d$/.test(document.querySelector('#call-bar .call-status-text')?.textContent || '')"), 15000);
    check('Neu geladene Oberfläche kennt den laufenden Anruf (Zeit läuft weiter)', true);
    await page.shot(shots, '11-leiste-handy', true);
    phone.close();
    await waitFor('Verbindung weg', () => page.eval("!S.app.connected && !document.getElementById('call-bar')"));
    check('Handy getrennt: Leiste verschwindet', true);
    const problems = page.problems.filter((p) => !/Electron Security Warning/.test(p));
    check('Keine Fehler oder Warnungen in der Oberfläche', problems.length === 0, problems.slice(0, 5).join(' | '));
  } finally {
    streams.forEach((s) => s.stop());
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
