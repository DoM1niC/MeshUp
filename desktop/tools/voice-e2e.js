'use strict';

/**
 * Ende-zu-Ende-Test der Sprachnachrichten am Computer ohne echtes Handy. Startet MeshUp unsichtbar,
 * als Mikrofon dient eine Sprachaufnahme (Chromium-Attrappe), und koppelt ein simuliertes Handy
 * (phone-sim.js) mit Sprachnachrichten in drei Formen: neue Wellenform, altes Format (48 Balken wie
 * bis f9d1dd8) und ohne Wellenform. Geprüft wird über das DevTools-Protokoll und an der Leitung:
 *
 *  - Blase: neue Wellenform unverändert; alte und fehlende rechnet die Oberfläche nach dem Laden der
 *    Tondatei selbst nach – das Ergebnis muss dem unter Node aus ffmpeg-PCM gerechneten entsprechen,
 *  - Abspielen mit fließendem Fortschritt (je Bild), Geschwindigkeit, Spulen durch Ziehen,
 *  - Aufnahme (Mikrofon neben dem leeren Eingabefeld): mitlaufende Wellenform, und die gesendete
 *    Wellenform passt zur gesendeten Aufnahme,
 *  - abgespielt → „played“ ans Handy; nicht gesendet → rotes Ausrufezeichen, erneut senden, löschen,
 *  - „Speichern unter …“ im Menü (Rechtsklick): Ogg/Opus mit denselben Bytes, benannt wie in der App
 *    (MeshUp_Sprachnachricht_JJJJMMTT_HHMMSS.ogg, ohne Dialog in <dir>/saved), auch für Funksprüche, nicht bei
 *    „Einmal ansehen“,
 *  - Kopf des Gesprächs: Gegenüber nimmt auf → „nimmt Sprachnachricht auf …“, danach ohne Online-Status (null,
 *    fehlend, leer) nur der Name – nicht „null“ wie bis 2026-10,
 *  - anonyme Gruppe: feste 16 kbit/s, Hinweis kurz vor der Höchstdauer, am Ende von selbst gesendet (mit
 *    verkürzten Grenzen; --anon-full nimmt die echten 3 Minuten auf und prüft, dass das Ogg in einen
 *    Umschlag passt), im Einzelchat weiter 24 kbit/s.
 *
 *   node tools/voice-e2e.js [--audio <sprache.wav>] [--record-ms 4500] [--shots <Ordner>] [--dir <Datenordner>]
 *        [--keep] [--port 47535] [--debug-port 9393] [--inspect-port 9394] [--root <desktop-Ordner>] [--before]
 *        [--anon-full]
 *
 * Ohne --audio spricht espeak-ng (falls installiert) einen deutschen Satz, sonst gibt es Tonfolgen
 * aus ffmpeg. --before prüft nichts, sondern nimmt nur auf und macht Bildschirmfotos – für den
 * Vergleich mit einem älteren Stand der Oberfläche unter --root. Braucht ffmpeg (für den genauen
 * Vergleich der Wellenformen mit libopus – wie Chromium und Android).
 */
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawn, execFileSync } = require('node:child_process');
const W = require('../src/renderer/voicewave');
const { KeyPair } = require('../src/main/noise');
const { connectPhone, parsePairing } = require('./phone-sim');

const arg = (name, fallback) => {
  const i = process.argv.indexOf(`--${name}`);
  return i >= 0 ? process.argv[i + 1] : fallback;
};
const flag = (name) => process.argv.includes(`--${name}`);
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const PEER = 'a1'.repeat(32);
const SHOWN = 46;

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

/** Seite der Oberfläche über das DevTools-Protokoll (wie in call-e2e.js). */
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
    // Die Farbprüfungen erwarten das helle Schema – unabhängig davon, ob das System gerade dunkel ist.
    await page.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: 'light' }] });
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

  click(selector) {
    return this.eval(`(() => { const el = document.querySelector(${JSON.stringify(selector)}); if (!el) throw new Error('nicht da: ${selector}'); el.click(); return true; })()`);
  }

  async mouse(type, x, y) {
    await this.send('Input.dispatchMouseEvent', { type, x, y, button: 'left', buttons: type === 'mouseReleased' ? 0 : 1, clickCount: 1 });
  }

  /** Bildschirmfoto nach dir/name.png (offscreen gezeichnet), hell oder dunkel. */
  async shot(dir, name, dark = false) {
    if (!dir) return;
    await this.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: dark ? 'dark' : 'light' }] });
    await sleep(dark ? 400 : 250);
    const r = await this.send('Page.captureScreenshot', { format: 'png' });
    fs.writeFileSync(path.join(dir, `${name}${dark ? '-dunkel' : ''}.png`), Buffer.from(r.data, 'base64'));
    if (dark) await this.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: 'light' }] });
  }
}

const ffmpeg = (args) => execFileSync('ffmpeg', ['-hide_banner', '-loglevel', 'error', '-y', ...args], { maxBuffer: 256 * 1024 * 1024 });

/** Sprache für Mikrofon und Nachrichten: --audio, espeak-ng oder Tonfolgen. */
function prepareAudio(dir) {
  let source = arg('audio', null);
  if (!source) {
    source = path.join(dir, 'sprache.wav');
    try {
      execFileSync('espeak-ng', ['-v', 'de', '-s', '150', '-w', source, 'Hallo Anna, ich komme heute etwas später. Die Bahn hat wieder Verspätung. Bis gleich!']);
    } catch {
      // Silben als Tonfolge: an, aus, an … mit verschiedener Lautstärke.
      ffmpeg(['-f', 'lavfi', '-i', "sine=frequency=180:sample_rate=48000,volume='if(lt(mod(t,0.9),0.5),0.6*(0.4+0.6*abs(sin(t*2))),0.003)':eval=frame", '-t', '6', source]);
    }
  }
  const mic = path.join(dir, 'mikrofon.wav');
  ffmpeg(['-i', source, '-af', 'aresample=48000,pan=mono|c0=c0,adelay=300|300,apad=pad_dur=1', '-ar', '48000', '-ac', '1', '-c:a', 'pcm_s16le', mic]);
  const ogg = path.join(dir, 'nachricht.ogg');
  ffmpeg(['-i', source, '-af', 'aresample=48000,pan=mono|c0=c0', '-c:a', 'libopus', '-b:a', '16k', '-ac', '1', ogg]);
  return { mic, ogg };
}

/**
 * Opus dekodiert ffmpeg hier mit libopus wie Chromium (decodeAudioData) und Android – dann stimmt die
 * Wellenform bis aufs Byte. ffmpegs eingebauter Opus-Decoder weicht in leisen Stellen um bis zu ein
 * Viertel des Pegels ab (Spitzen je Fenster bis 2,5 dB), das verschob einzelne Balken um bis zu 19/255.
 */
const LIBOPUS = (() => {
  try {
    return /^\s*A\S*\s+libopus\s/m.test(execFileSync('ffmpeg', ['-hide_banner', '-decoders'], { encoding: 'utf8' }));
  } catch {
    return false;
  }
})();
/** Ohne libopus nur ein grober Vergleich mit der gesendeten Aufnahme (eingebauter Decoder). */
const SENT_TOLERANCE = LIBOPUS ? 2 : 24;

/** PCM (Float32, mono, 48 kHz) einer Datei über ffmpeg; Opus (Ogg, WebM) mit libopus, wenn vorhanden. */
function decode(file) {
  const opus = LIBOPUS && /\.(ogg|opus|webm)$/i.test(file) ? ['-c:a', 'libopus'] : [];
  const raw = ffmpeg([...opus, '-i', file, '-f', 'f32le', '-ac', '1', '-ar', '48000', '-']);
  return new Float32Array(raw.buffer, raw.byteOffset, Math.floor(raw.length / 4));
}

/** So rechnete die App bis f9d1dd8: Spitze je 100 ms in dB (−50…0) auf 0…1, 48 Balken, Maximum je Balken. */
function legacyWaveform(pcm) {
  const levels = [0];
  for (let i = 0; i + 4800 <= pcm.length; i += 4800) {
    let peak = 0;
    for (let k = i; k < i + 4800; k++) peak = Math.max(peak, Math.abs(pcm[k]));
    levels.push(peak > 0 ? Math.min(1, Math.max(0, (20 * Math.log10(peak) + 50) / 50)) : 0);
  }
  return Uint8Array.from({ length: 48 }, (_, i) => {
    const from = Math.floor((i * levels.length) / 48);
    const to = Math.max(from + 1, Math.floor(((i + 1) * levels.length) / 48));
    return Math.round(Math.max(...levels.slice(from, to)) * 255);
  });
}

const waveOf = (file) => W.fromFrames(W.framesFromChannels([decode(file)], 48000));
const shownHeights = (wave) => Array.from(W.resample(W.forDisplay(wave), SHOWN), (v) => Math.round(v * 1000) / 10);
const maxDiff = (a, b) => (a.length === b.length ? Math.max(...a.map((v, i) => Math.abs(v - b[i]))) : Infinity);
const stats = (wave) => {
  const v = Array.from(wave, (x) => x / 255);
  const mean = v.reduce((s, x) => s + x, 0) / v.length;
  const std = Math.sqrt(v.reduce((s, x) => s + (x - mean) ** 2, 0) / v.length);
  return `${wave.length} Balken, Mittel ${mean.toFixed(2)}, Streuung ${std.toFixed(2)}, ≥ ¾ hoch ${Math.round((v.filter((x) => x >= 0.75).length * 100) / v.length)} %`;
};

async function main() {
  const root = path.resolve(arg('root', path.join(__dirname, '..')));
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-voice-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  // Jedes Mal frisch gekoppelt und ohne gemerkte Wellenformen.
  fs.rmSync(path.join(dir, 'data'), { recursive: true, force: true });
  const port = Number(arg('port', 47535));
  const debugPort = Number(arg('debug-port', 9393));
  const inspectPort = Number(arg('inspect-port', 9394));
  const shots = arg('shots', null);
  if (shots) fs.mkdirSync(shots, { recursive: true });
  const before = flag('before');
  // „Speichern unter …“ ohne Dialog hierhin (MESHUP_SAVE_DIR) – nie in den echten Download-Ordner.
  const saveDir = path.join(dir, 'saved');
  fs.rmSync(saveDir, { recursive: true, force: true });
  fs.mkdirSync(saveDir, { recursive: true });

  const audio = prepareAudio(dir);
  const oggBytes = fs.readFileSync(audio.ogg);
  const pcm = decode(audio.ogg);
  const ms = Math.round((pcm.length / 48000) * 1000);
  const fresh = waveOf(audio.ogg);
  const legacy = legacyWaveform(pcm);
  console.log(`Sprache: ${(ms / 1000).toFixed(1)} s · neu ${stats(fresh)} · bisher ${stats(legacy)}`);

  const log = fs.createWriteStream(path.join(dir, 'electron.log'));
  const env = {
    ...process.env,
    MESHUP_HIDDEN: '1',
    MESHUP_NO_TRAY: '1',
    MESHUP_NO_UPDATE: '1',
    MESHUP_PRINT_PAIRING: '1',
    MESHUP_DATA_DIR: path.join(dir, 'data'),
    MESHUP_SAVE_DIR: saveDir,
    MESHUP_PORT: String(port),
    MESHUP_EXTRA_ADDR: `10.0.2.2:${port}`,
  };
  delete env.ELECTRON_RUN_AS_NODE;
  const child = spawn(
    require(path.join(root, 'node_modules', 'electron')),
    [root, `--remote-debugging-port=${debugPort}`, `--inspect=${inspectPort}`, '--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream', `--use-file-for-fake-audio-capture=${audio.mic}`, '--lang=de'],
    { env, stdio: ['ignore', 'pipe', 'pipe'] },
  );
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
    const now = Date.now();
    const base = { sender: 'Lucas Brandt', senderKey: PEER, kind: 3, text: null, status: 3, deleted: false, edited: false, forwarded: false, system: false, image: null, file: null, link: null, location: null, reply: null, reactions: [] };
    const voice = (waveform, played) => ({ ms, waveform: waveform ? Buffer.from(waveform).toString('base64') : null, played });
    const messages = [
      { ...base, id: 'v-new', outgoing: false, time: now - 600000, voice: voice(fresh, false) },
      { ...base, id: 'v-old', outgoing: false, time: now - 540000, voice: voice(legacy, true) },
      { ...base, id: 'v-none', outgoing: false, time: now - 480000, voice: voice(null, true) },
      // Eigene, die Lucas schon abgespielt hat (heard): blaues Mikrofon; die nicht gesendete darunter bleibt grau.
      { ...base, id: 'v-out', outgoing: true, sender: 'Du', senderKey: 'ab'.repeat(32), time: now - 420000, voice: { ...voice(fresh, true), heard: true } },
      // Nicht gesendet (Status 4): rotes Ausrufezeichen mit „Erneut senden“ und „Löschen“.
      { ...base, id: 'v-fail', outgoing: true, sender: 'Du', senderKey: 'ab'.repeat(32), time: now - 360000, status: 4, voice: voice(fresh, true), canRevoke: true },
      { ...base, id: 't-fail', kind: 0, text: 'Bin gleich da!', outgoing: true, sender: 'Du', senderKey: 'ab'.repeat(32), time: now - 300000, status: 4, canRevoke: true },
    ];
    // Gruppe: Sprachnachrichten zweier Absender (Profilbild bzw. Initialen) und eine eigene, die noch nicht alle hörten.
    const groupMessages = [
      { ...base, id: 'g-mia', outgoing: false, sender: 'Mia Keller', senderKey: 'c3'.repeat(32), time: now - 200000, voice: voice(fresh, false) },
      { ...base, id: 'g-lucas', outgoing: false, time: now - 150000, voice: voice(fresh, true) },
      { ...base, id: 'g-out', outgoing: true, sender: 'Du', senderKey: 'ab'.repeat(32), time: now - 100000, status: 3, voice: { ...voice(fresh, true), heard: false } },
    ];
    const anonMessages = [];
    const media = [];
    const uploads = new Map();
    const sent = [];
    const played = [];
    const retried = [];
    const deleted = [];
    const pushMessages = () => setTimeout(() => phone.send({ t: 'event', e: 'messages', chat: 'aa11', messages }), 100);
    const chats = [
      { id: 'aa11', title: 'Lucas Brandt', group: false, peerKey: PEER, avatarId: null, lastText: '🎤 Sprachnachricht', lastKind: 3, lastOutgoing: true, lastStatus: 3, lastTime: now - 420000, unread: 0, muted: false, pinned: false, favorite: false, online: true, status: 'online', typing: false, active: true, admin: false },
      { id: 'grp1', title: 'Wandergruppe', group: true, avatarId: null, lastText: '🎤 Sprachnachricht', lastKind: 3, lastOutgoing: true, lastStatus: 3, lastTime: now - 100000, unread: 0, muted: false, pinned: false, favorite: false, online: false, status: null, typing: false, active: true, admin: false },
      // Anonyme Gruppe: als Pseudonym, ohne Dateien – Sprachnachrichten höchstens 3 Minuten.
      { id: 'anon1', title: 'Bergwacht anonym', group: true, avatarId: null, lastText: 'Fuchs: Wer ist dabei?', lastKind: 0, lastOutgoing: false, lastStatus: 3, lastTime: now - 900000, unread: 0, muted: false, pinned: false, favorite: false, online: false, status: null, typing: false, active: true, admin: false, anonymous: true },
    ];
    const handler = (req) => {
      switch (req.t) {
        case 'profile':
          return { name: 'Anna', about: '', key: 'ab'.repeat(32), shortId: 'abcd1234', avatarId: null };
        case 'chats':
          return { chats };
        case 'open':
          return { chat: req.chat, messages: req.chat === 'aa11' ? messages : req.chat === 'grp1' ? groupMessages : anonMessages };
        case 'more':
          return { chat: req.chat, messages: [] };
        case 'media':
          media.push(req.message);
          return { mime: 'audio/ogg', data: oggBytes.toString('base64') };
        case 'upload': {
          const data = Buffer.from(req.data, 'base64');
          const prev = uploads.get(req.upload) || Buffer.alloc(0);
          uploads.set(req.upload, Buffer.concat([prev.subarray(0, req.offset), data]));
          return { received: req.offset + data.length };
        }
        case 'sendVoice': {
          const bytes = uploads.get(req.upload);
          sent.push({ chat: req.chat, bytes, waveform: req.waveform, durationMs: req.durationMs, size: req.size });
          const list = req.chat === 'aa11' ? messages : anonMessages;
          list.push({ ...base, id: `v-sent-${sent.length}`, outgoing: true, sender: 'Du', senderKey: 'ab'.repeat(32), time: Date.now(), status: 1, voice: { ms: req.durationMs, waveform: req.waveform, played: true } });
          if (req.chat === 'aa11') pushMessages();
          else setTimeout(() => phone.send({ t: 'event', e: 'messages', chat: req.chat, messages: anonMessages }), 100);
          return { messageId: `v-sent-${sent.length}` };
        }
        case 'played': {
          // Wie DesktopApi.kt: als gehört markieren, die Liste kommt neu.
          played.push(req.message);
          const m = messages.find((x) => x.id === req.message);
          if (m?.voice) m.voice = { ...m.voice, played: true };
          pushMessages();
          return {};
        }
        case 'retry': {
          // Wie ChatRepository.retry: wieder „wird gesendet“.
          retried.push(req.message);
          const m = messages.find((x) => x.id === req.message);
          if (m) m.status = 0;
          pushMessages();
          return {};
        }
        case 'delete':
          deleted.push({ messages: req.messages, everyone: req.everyone });
          for (const id of req.messages) {
            const i = messages.findIndex((x) => x.id === id);
            if (i >= 0) messages.splice(i, 1);
          }
          pushMessages();
          return {};
        case 'read':
        case 'close':
        case 'typing':
          return {};
        default:
          throw new Error('Nur auf dem Handy');
      }
    };
    phone = await connectPhone({ address: `127.0.0.1:${port}`, desktopKey: link.key, identity: KeyPair.generate(), secret: link.secret, name: 'Simuliertes Handy', handler });
    page = await Page.open(debugPort);
    await waitFor('Chatliste', () => page.eval(`S.chats.length > 0 && !!document.querySelector('.chat-row')`), 20000, 200);
    await page.eval(`openChat('aa11')`);
    await waitFor('Sprachnachrichten', () => page.eval(`document.querySelectorAll('.voice').length >= 4`), 10000);
    await sleep(500);

    if (before) {
      await page.shot(shots, 'vorher-chat');
      await page.shot(shots, 'vorher-chat', true);
      await recordAndSend(page, shots, 'vorher', sent);
      const wave = W.fromBase64(sent[0].waveform);
      console.log(`Bisherige Oberfläche schickt: ${stats(wave)}`);
      console.log(`  Werte: ${Array.from(wave).join(' ')}`);
      fs.writeFileSync(path.join(dir, 'vorher-gesendet.webm'), sent[0].bytes);
      console.log(`  Aus derselben Aufnahme neu gerechnet: ${stats(waveOf(path.join(dir, 'vorher-gesendet.webm')))}`);
      await page.shot(shots, 'vorher-gesendet');
      return;
    }

    // ---------------------------------------------------------------- Blase
    const heights = (id, fill = false) =>
      page.eval(`Array.from(document.querySelectorAll('.voice[data-voice-id="${id}"] .wave-bars${fill ? '.fill' : ':not(.fill)'} i'), (i) => parseFloat(i.style.height))`);
    check('Neue Wellenform unverändert (64 Balken → 46 angezeigt)', maxDiff(await heights('v-new'), shownHeights(fresh)) < 0.05);
    check('Altes Format sofort umgerechnet angezeigt', maxDiff(await heights('v-old'), shownHeights(legacy)) < 0.05, 'bis die Tondatei da ist');
    check('Ohne Wellenform zunächst flach', (await heights('v-none')).every((v) => v === 0));
    await page.shot(shots, 'chat-vor-analyse');
    await waitFor('Tondateien für die Analyse', () => media.includes('v-old') && media.includes('v-none'), 10000);
    check('Neues Format lädt keine Tondatei zur Analyse', !media.includes('v-new') && !media.includes('v-out'), media.join(', '));
    const analyzed = await waitFor('Nachgerechnete Wellenformen', async () => {
      const [a, b] = [await heights('v-old'), await heights('v-none')];
      return maxDiff(a, shownHeights(legacy)) > 1 && b.some((v) => v > 0) ? [a, b] : null;
    }, 10000);
    const expected = shownHeights(fresh);
    check('Altes Format aus der Tondatei nachgerechnet = wie unter Node', maxDiff(analyzed[0], expected) <= 4, `größte Abweichung ${maxDiff(analyzed[0], expected).toFixed(1)} %`);
    check('Fehlende aus der Tondatei nachgerechnet = wie unter Node', maxDiff(analyzed[1], expected) <= 4, `größte Abweichung ${maxDiff(analyzed[1], expected).toFixed(1)} %`);
    const stored = await page.eval(`[localStorage.getItem('voicewave:v-old'), localStorage.getItem('voicewave:v-none'), localStorage.getItem('voicewave:v-new')]`);
    check('Nachgerechnete lokal gemerkt (localStorage)', !!stored[0] && !!stored[1] && !stored[2]);
    await page.shot(shots, 'chat');
    await page.shot(shots, 'chat', true);

    // ---------------------------------------------------------------- Aufbau wie bei WhatsApp
    const micColor = (id) => page.eval(`getComputedStyle(document.querySelector('.voice[data-voice-id="${id}"] .v-mic')).color`);
    const layout = await page.eval(`(() => {
      const box = (id, sel) => {
        const r = document.querySelector('.voice[data-voice-id="' + id + '"] ' + sel).getBoundingClientRect();
        return { x: r.x, r: r.right, y: r.y, b: r.bottom };
      };
      const parts = (id) => ({ play: box(id, '.play'), wave: box(id, '.wave'), mic: box(id, '.v-mic'), dur: box(id, '.dur') });
      // Zeit und Häkchen stehen wie in der App unter der Blase (bzw. der Gruppe), nicht mehr in der Sprachnachricht.
      const metaBelow = (id) => !!document.querySelector('.msg[data-id="' + id + '"] .meta-below .meta') && !document.querySelector('.voice[data-voice-id="' + id + '"] .meta');
      return {
        widths: ['v-new', 'v-old', 'v-out'].map((id) => document.querySelector('.msg[data-id="' + id + '"] .bubble').getBoundingClientRect().width),
        out: parts('v-out'),
        inc: parts('v-new'),
        photos: document.querySelectorAll('.voice .avatar').length,
        voices: document.querySelectorAll('.voice').length,
        knob: !!document.querySelector('.voice .knob'),
        button: getComputedStyle(document.querySelector('.voice[data-voice-id="v-old"] .play')).color,
        buttonBg: getComputedStyle(document.querySelector('.voice[data-voice-id="v-old"] .play')).backgroundColor,
        buttonRadius: getComputedStyle(document.querySelector('.voice[data-voice-id="v-old"] .play')).borderTopLeftRadius,
        below: ['v-new', 'v-out'].every(metaBelow),
        speed: getComputedStyle(document.querySelector('.voice[data-voice-id="v-old"] .speed')).visibility,
        state: [document.querySelector('.voice[data-voice-id="v-new"] .v-mic').getAttribute('aria-label'), document.querySelector('.voice[data-voice-id="v-out"] .v-mic').getAttribute('aria-label')],
      };
    })()`);
    check('Blase kompakt (260–310 px)', layout.widths.every((w) => w >= 260 && w <= 310), layout.widths.map((w) => w.toFixed(0)).join(', '));
    const { out, inc } = layout;
    check('Eigene wie fremde: Abspielknopf, daneben die Wellenform', out.play.r <= out.wave.x + 1 && inc.play.r <= inc.wave.x + 1);
    check(
      'Rechts neben der Wellenform Mikrofon und Dauer, Uhrzeit und Haken unter der Blase',
      [out, inc].every((p) => p.mic.x >= p.wave.r - 1 && p.mic.y < p.wave.b && p.mic.b > p.wave.y && p.dur.x >= p.mic.r) && layout.below,
      JSON.stringify({ wave: out.wave, mic: out.mic, dur: out.dur, below: layout.below }),
    );
    check('Kein Profilbild an Sprachnachrichten', layout.photos === 0, `${layout.photos} bei ${layout.voices}`);
    check(
      'Tonaler runder Abspielknopf, kein Punkt auf der Wellenform, Tempo-Pille erst beim Abspielen',
      layout.button === 'rgb(0, 120, 212)' && layout.buttonBg !== layout.button && layout.buttonRadius === '20px' && !layout.knob && layout.speed === 'hidden',
      `${layout.button} auf ${layout.buttonBg}, ${layout.buttonRadius}`,
    );
    const mics = { neu: await micColor('v-new'), gehört: await micColor('v-old'), abgespielt: await micColor('v-out'), offen: await micColor('v-fail') };
    check(
      'Mikrofon: grün ungehört, blau abgespielt (auch eigene), grau bei eigenen ohne Abspielen',
      mics.neu === 'rgb(29, 170, 97)' && mics.gehört === 'rgb(0, 120, 212)' && mics.abgespielt === mics.gehört && mics.offen === 'rgb(134, 150, 160)',
      JSON.stringify(mics),
    );
    check('Zustand für Bildschirmleser am Mikrofon', layout.state[0] === 'Noch nicht abgespielt' && layout.state[1] === 'Abgespielt', JSON.stringify(layout.state));
    await page.shot(shots, 'blasen');
    await page.shot(shots, 'blasen', true);

    // ---------------------------------------------------------------- Abspielen
    const unplayed = (id) => page.eval(`document.querySelector('.voice[data-voice-id="${id}"]').classList.contains('unplayed')`);
    check('Ungehörte Sprachnachricht markiert (grünes Mikrofon), gehörte nicht', (await unplayed('v-new')) && !(await unplayed('v-old')) && !(await unplayed('v-out')));
    await page.click('.voice[data-voice-id="v-new"] .play');
    await waitFor('spielt', () => page.eval(`!!document.querySelector('.voice[data-voice-id="v-new"].playing')`), 5000);
    await waitFor('„played“ am Handy', () => played.length > 0, 3000).catch(() => false);
    check('Abspielen meldet dem Handy „played“ (dort gehört)', JSON.stringify(played) === '["v-new"]', JSON.stringify(played));
    check('… das Mikrofon wird sofort blau', !(await unplayed('v-new')) && (await micColor('v-new')) === 'rgb(0, 120, 212)', await micColor('v-new'));
    const pill = await page.eval(`(() => {
      const el = document.querySelector('.voice[data-voice-id="v-new"]');
      const r = el.querySelector('.speed').getBoundingClientRect();
      const wave = el.querySelector('.wave').getBoundingClientRect();
      return [getComputedStyle(el.querySelector('.speed')).visibility, r.x >= wave.right && r.y < wave.bottom && r.bottom > wave.y];
    })()`);
    check('Tempo-Pille beim Abspielen rechts neben der Wellenform', pill[0] === 'visible' && pill[1], JSON.stringify(pill));
    // Die Pille fährt auf, die Wellenform rückt zusammen – mit weniger Strichen, keiner ragt unter die Pille.
    await sleep(400);
    const fit = await page.eval(`(() => {
      const el = document.querySelector('.voice[data-voice-id="v-new"]');
      const wave = el.querySelector('.wave').getBoundingClientRect();
      const bars = [...el.querySelectorAll('.wave-bars:not(.fill) i')];
      const pill = el.querySelector('.speed').getBoundingClientRect();
      return { count: bars.length, right: Math.max(...bars.map((b) => b.getBoundingClientRect().right)), wave: wave.right, pill: pill.left, width: pill.width };
    })()`);
    check('… Striche bleiben in der Wellenform (weniger, nicht unter der Pille)', fit.right <= fit.wave + 0.5 && fit.right <= fit.pill && fit.width > 30, JSON.stringify(fit));
    await page.shot(shots, 'abspielen');
    await page.shot(shots, 'abspielen', true);
    await sleep(300);
    const shape = await page.eval(`getComputedStyle(document.querySelector('.voice[data-voice-id="v-new"] .play')).borderTopLeftRadius`);
    check('… der Abspielknopf wird beim Abspielen zum abgerundeten Quadrat', shape === '12px', shape);
    await sleep(800);
    const frames = await page.eval(`new Promise((resolve) => {
      const el = document.querySelector('.voice[data-voice-id="v-new"]');
      const values = [];
      const t0 = performance.now();
      const step = () => {
        values.push(parseFloat(el.style.getPropertyValue('--p')));
        if (performance.now() - t0 < 800) requestAnimationFrame(step); else resolve(values);
      };
      requestAnimationFrame(step);
    })`);
    const distinct = new Set(frames).size;
    const rising = frames.every((v, i) => i === 0 || v >= frames[i - 1]);
    check('Fortschritt fließend je Bild', distinct >= frames.length * 0.8 && rising, `${distinct} verschiedene Werte in ${frames.length} Bildern (timeupdate gäbe ~3)`);
    await page.shot(shots, 'abspielen');
    await page.shot(shots, 'abspielen', true);
    const speeds = [];
    for (let i = 0; i < 3; i++) {
      await page.click('.voice[data-voice-id="v-new"] .speed');
      speeds.push(await page.eval(`[document.querySelector('.voice[data-voice-id="v-new"] .speed').textContent, S.audio.el.playbackRate]`));
    }
    check('Geschwindigkeit 1,5× → 2× → 1×', JSON.stringify(speeds) === JSON.stringify([['1,5×', 1.5], ['2×', 2], ['1×', 1]]), JSON.stringify(speeds));

    // Ziehen: von 20 % auf 65 %, beim Loslassen dorthin spulen.
    const rect = await page.eval(`(() => { const r = document.querySelector('.voice[data-voice-id="v-new"] .wave').getBoundingClientRect(); return { x: r.x, y: r.y, w: r.width, h: r.height }; })()`);
    const y = rect.y + rect.h / 2;
    // Erst darüber fahren: Das unsichtbare Fenster verwirft sonst manchmal den ersten Druck.
    await page.send('Input.dispatchMouseEvent', { type: 'mouseMoved', x: rect.x + rect.w * 0.2, y, button: 'none', buttons: 0 });
    await sleep(150);
    await page.mouse('mousePressed', rect.x + rect.w * 0.2, y);
    for (let f = 0.25; f <= 0.65; f += 0.05) await page.mouse('mouseMoved', rect.x + rect.w * f, y);
    const dragging = await page.eval(`[document.querySelector('.voice[data-voice-id="v-new"]').classList.contains('dragging'), parseFloat(document.querySelector('.voice[data-voice-id="v-new"]').style.getPropertyValue('--p'))]`);
    await page.mouse('mouseReleased', rect.x + rect.w * 0.65, y);
    await sleep(300);
    const position = await page.eval(`S.audio.el.currentTime / (Number.isFinite(S.audio.el.duration) ? S.audio.el.duration : ${ms / 1000})`);
    check('Ziehen zeigt die Stelle sofort', dragging[0] && Math.abs(dragging[1] - 0.65) < 0.03, `--p ${dragging[1].toFixed(3)}`);
    check('Loslassen spult dorthin', Math.abs(position - 0.65) < 0.06, `Position ${(position * 100).toFixed(1)} %`);
    await page.click('.voice[data-voice-id="v-new"] .play');
    await waitFor('angehalten', () => page.eval(`!document.querySelector('.voice.playing')`), 3000);
    // Gehörte (schon am Handy) und eigene melden nichts; dieselbe nur einmal, auch nach neuer Liste.
    // (Zwischen Start und Anhalten etwas warten: play() läuft noch, wenn die Blase schon „spielt“.)
    await page.click('.voice[data-voice-id="v-old"] .play');
    await waitFor('spielt', () => page.eval(`!!document.querySelector('.voice[data-voice-id="v-old"].playing')`), 5000);
    await sleep(400);
    await page.click('.voice[data-voice-id="v-old"] .play');
    await page.click('.voice[data-voice-id="v-new"] .play');
    await waitFor('spielt', () => page.eval(`!!document.querySelector('.voice[data-voice-id="v-new"].playing')`), 5000);
    await sleep(400);
    await page.click('.voice[data-voice-id="v-new"] .play');
    await waitFor('angehalten', () => page.eval(`!document.querySelector('.voice.playing')`), 3000);
    await sleep(300);
    check('„played“ nur einmal und nur für die ungehörte', JSON.stringify(played) === '["v-new"]' && !(await unplayed('v-new')), JSON.stringify(played));
    check(
      '… angehalten ohne Tempo-Pille',
      await page.eval(`getComputedStyle(document.querySelector('.voice[data-voice-id="v-new"] .speed')).visibility === 'hidden'`),
    );

    // ---------------------------------------------------------------- Weiterspielen (voicechain.js)
    // Wie in der App und bei WhatsApp: am Ende die direkt folgende desselben Absenders, gehört oder nicht – die eigene Antwort
    // dazwischen (v-out) beendet die Kette. Jeweils kurz vor das Ende springen, statt die ganze Aufnahme abzuwarten.
    const playingIds = () => page.eval(`[...document.querySelectorAll('.voice.playing')].map((el) => el.dataset.voiceId)`);
    const isPlaying = (id) => page.eval(`!!document.querySelector('.voice[data-voice-id="${id}"].playing')`);
    const toEnd = () =>
      page.eval(`(() => {
        const a = S.audio?.el;
        if (!a) return false;
        a.currentTime = Math.max(0, (Number.isFinite(a.duration) && a.duration > 0 ? a.duration : ${ms / 1000}) - 0.2);
        return true;
      })()`);
    const playsNext = (id) => waitFor(`weiter mit ${id}`, () => isPlaying(id), 5000).then(() => true, () => false);
    await page.click('.voice[data-voice-id="v-old"] .play');
    await waitFor('v-old spielt', () => isPlaying('v-old'), 5000);
    await sleep(300);
    await toEnd();
    check('Weiterspielen: danach die folgende desselben Absenders (schon gehört)', await playsNext('v-none'), JSON.stringify(await playingIds()));
    await sleep(300);
    await toEnd();
    await waitFor('v-none zu Ende', () => page.eval(`!document.querySelector('.voice.playing')`), 5000).catch(() => false);
    await sleep(1500);
    check('… die eigene Antwort danach spielt nicht von selbst', (await playingIds()).length === 0 && (await page.eval(`!S.audio`)), JSON.stringify(await playingIds()));
    await page.click('.voice[data-voice-id="v-out"] .play');
    await waitFor('v-out spielt', () => isPlaying('v-out'), 5000);
    await sleep(300);
    await toEnd();
    check('… eigene Sprachnachrichten am Stück ebenso', await playsNext('v-fail'), JSON.stringify(await playingIds()));
    await page.click('.voice[data-voice-id="v-fail"] .play');
    await waitFor('angehalten', () => page.eval(`!document.querySelector('.voice.playing')`), 3000);
    check('„played“ weiterhin nur für die ungehörte', JSON.stringify(played) === '["v-new"]', JSON.stringify(played));

    // ---------------------------------------------------------------- Gruppe
    await page.eval(`openChat('grp1')`);
    await waitFor('Sprachnachrichten der Gruppe', () => page.eval(`document.querySelectorAll('.voice').length === 3`), 10000);
    await sleep(400);
    const group = await page.eval(`[...document.querySelectorAll('.voice')].map((el) => [el.dataset.voiceId, getComputedStyle(el.querySelector('.v-mic')).color])`);
    check(
      'Gruppe: ungehörte grün, eigene grau, bis alle sie gehört haben',
      group[0][1] === 'rgb(29, 170, 97)' && group[1][1] === 'rgb(0, 120, 212)' && group[2][1] === 'rgb(134, 150, 160)',
      JSON.stringify(group),
    );
    await page.shot(shots, 'gruppe');
    await page.shot(shots, 'gruppe', true);
    await page.eval(`openChat('aa11')`);
    await waitFor('Sprachnachrichten', () => page.eval(`document.querySelectorAll('.voice').length >= 4`), 10000);
    await sleep(300);

    // ---------------------------------------------------------------- Nicht gesendet
    const marks = () => page.eval(`[...document.querySelectorAll('.msg .failed-mark')].map((b) => b.closest('.msg').dataset.id)`);
    const menuItems = () => page.eval(`[...document.querySelectorAll('.failed-menu:not(.leaving) button')].map((b) => b.textContent)`);
    const menuClick = (label) => page.eval(`[...document.querySelectorAll('.failed-menu:not(.leaving) button, .overlay:not(.leaving) .dialog button')].find((b) => b.textContent === ${JSON.stringify(label)}).click()`);
    check('Nicht gesendet: rotes Ausrufezeichen neben der Blase, sonst keins', JSON.stringify(await marks()) === '["v-fail","t-fail"]', JSON.stringify(await marks()));
    await page.shot(shots, 'nicht-gesendet');
    await page.shot(shots, 'nicht-gesendet', true);
    await page.click('.msg[data-id="v-fail"] .failed-mark');
    check('Klick zeigt „Erneut senden“ und „Löschen“', JSON.stringify(await menuItems()) === '["Erneut senden","Löschen"]', JSON.stringify(await menuItems()));
    await page.shot(shots, 'nicht-gesendet-menue');
    await page.shot(shots, 'nicht-gesendet-menue', true);
    await menuClick('Erneut senden');
    await waitFor('retry am Handy', () => retried.length > 0, 3000).catch(() => false);
    check('„Erneut senden“ schickt retry {message} ans Handy', JSON.stringify(retried) === '["v-fail"]', JSON.stringify(retried));
    await waitFor('Ausrufezeichen weg', async () => !(await marks()).includes('v-fail'), 3000).catch(() => false);
    check('… danach „wird gesendet“ statt Ausrufezeichen', JSON.stringify(await marks()) === '["t-fail"]' && (await page.eval(`!!document.querySelector('.msg[data-id="v-fail"] .meta .tick')`)));
    await page.click('.msg[data-id="t-fail"] .failed-mark');
    await menuClick('Löschen');
    await waitFor('Löschen-Dialog', () => page.eval(`!!document.querySelector('.overlay .dialog')`), 3000);
    await menuClick('Für mich löschen');
    await waitFor('delete am Handy', () => deleted.length > 0, 3000).catch(() => false);
    check('„Löschen“ fragt wie gewohnt und löscht über das Handy', JSON.stringify(deleted) === '[{"messages":["t-fail"],"everyone":false}]', JSON.stringify(deleted));
    await waitFor('Nachricht weg', () => page.eval(`!document.querySelector('.msg[data-id="t-fail"]')`), 3000).catch(() => false);
    check('… und die Nachricht ist weg', (await marks()).length === 0 && (await page.eval(`!document.querySelector('.msg[data-id="t-fail"]')`)));

    // ---------------------------------------------------------------- Speichern
    await saveVoice(page, shots, { messages, pushMessages, base, voice, fresh, oggBytes, now, ms, saveDir });

    // ---------------------------------------------------------------- Kopf des Gesprächs
    await headStatus(page, shots, { phone, chats });

    // ---------------------------------------------------------------- Aufnahme
    await recordAndSend(page, shots, 'aufnahme', sent);
    const file = path.join(dir, 'gesendet.webm');
    fs.writeFileSync(file, sent[0].bytes);
    const wave = W.fromBase64(sent[0].waveform);
    const reference = waveOf(file);
    const diff = Array.from(wave).map((v, i) => Math.abs(v - reference[i]));
    const worst = Math.max(...diff);
    check('Gesendete Wellenform: 64 Balken, nicht flach', wave.length === 64 && Math.max(...wave) === 255 && Math.min(...wave) < 30, stats(wave));
    check(
      `… gleich der aus der gesendeten Aufnahme (ffmpeg${LIBOPUS ? ' mit libopus' : ', ohne libopus nur grob'} + voicewave.js)`,
      worst <= SENT_TOLERANCE,
      `größte Abweichung ${worst}/255 (Balken ${diff.indexOf(worst)}), Mittel ${(diff.reduce((a, b) => a + b, 0) / diff.length).toFixed(1)}`,
    );
    await waitFor('gesendete Blase', () => page.eval(`!!document.querySelector('.voice[data-voice-id="v-sent-1"]')`), 5000);
    await page.shot(shots, 'gesendet');
    await page.shot(shots, 'gesendet', true);
    const normal = opusPackets(file);
    check('Einzelchat: weiter 24 kbit/s (veränderlich)', Math.abs(normal.kbps - 24) < 6 && normal.max > normal.min, `${normal.kbps.toFixed(1)} kbit/s, Pakete ${normal.min}…${normal.max} B`);

    // ---------------------------------------------------------------- Anonyme Gruppe: Höchstdauer
    await anonymousLimit(page, shots, sent, dir);

    // ---------------------------------------------------------------- Browser ohne WebM/Opus-Aufnahme
    const refused = await page.eval(`(async () => {
      const Recorder = window.MediaRecorder;
      const devices = navigator.mediaDevices;
      const ask = devices.getUserMedia.bind(devices);
      let stream = null;
      window.MediaRecorder = class { constructor() { throw new DOMException('kein WebM', 'NotSupportedError'); } };
      devices.getUserMedia = async (c) => (stream = await ask(c));
      if (!S.open) await openChat(S.chats[0].id);
      await startRecording().catch(() => {});
      window.MediaRecorder = Recorder;
      delete devices.getUserMedia;
      return { asked: !!stream, live: stream?.getTracks().filter((x) => x.readyState === 'live').length, recording: !!S.recording };
    })()`);
    check('Aufnahme geht nicht: Das Mikrofon ist wieder zu', refused.asked && refused.live === 0 && !refused.recording, JSON.stringify(refused));
    check('Keine Fehler in der Oberfläche', page.problems.length === 0, page.problems.slice(0, 3).join(' | '));
  } finally {
    page?.ws.close();
    phone?.close?.();
    child.kill();
    await Promise.race([exited, sleep(5000)]);
    if (!flag('keep') && !arg('dir', null)) fs.rmSync(dir, { recursive: true, force: true });
  }
  const failed = results.filter((r) => !r.ok);
  console.log(`\n${results.length - failed.length}/${results.length} bestanden`);
  if (failed.length) process.exitCode = 1;
}

/** Einträge des Nachrichtenmenüs nach Rechtsklick auf die Blase (wie onMessagesContextMenu); das Menü bleibt offen. */
async function contextMenu(page, id) {
  await page.eval(`(() => {
    closeFloating();
    const bubble = document.querySelector('.msg[data-id="${id}"] .bubble');
    const r = bubble.getBoundingClientRect();
    bubble.dispatchEvent(new MouseEvent('contextmenu', { bubbles: true, cancelable: true, clientX: r.x + 20, clientY: r.y + 10 }));
  })()`);
  return page.eval(`[...document.querySelectorAll('.menu.with-icons:not(.leaving) button')].map((b) => b.textContent)`);
}

const clickMenu = (page, label) => page.eval(`[...document.querySelectorAll('.menu.with-icons:not(.leaving) button')].find((b) => b.textContent === ${JSON.stringify(label)}).click()`);

const pad = (n) => String(n).padStart(2, '0');
/** Name wie ChatRepository.saveMedia in der App (Ortszeit der Nachricht). */
const voiceName = (time) => {
  const d = new Date(time);
  return `MeshUp_Sprachnachricht_${d.getFullYear()}${pad(d.getMonth() + 1)}${pad(d.getDate())}_${pad(d.getHours())}${pad(d.getMinutes())}${pad(d.getSeconds())}.ogg`;
};

/** Ogg mit Opus? Kopf „OggS“ und „OpusHead“, und ffprobe erkennt einen Opus-Tonstrom. */
function oggOpus(file) {
  const bytes = fs.readFileSync(file);
  let codec = '';
  try {
    codec = execFileSync('ffprobe', ['-v', 'error', '-select_streams', 'a', '-show_entries', 'stream=codec_name', '-of', 'csv=p=0', file], { encoding: 'utf8' }).trim();
  } catch {
    codec = 'unlesbar';
  }
  return { ok: bytes.subarray(0, 4).toString('latin1') === 'OggS' && bytes.includes(Buffer.from('OpusHead')) && codec === 'opus', codec };
}

/**
 * „Speichern unter …“ im Menü einer Sprachnachricht: dieselben Bytes wie vom Handy, als Ogg/Opus mit dem Namen aus der
 * App; Funksprüche ebenso, „Einmal ansehen“ ohne Speichern.
 */
async function saveVoice(page, shots, { messages, pushMessages, base, voice, fresh, oggBytes, now, ms, saveDir }) {
  // Funkspruch (Funkgerät am Handy) und eine Sprachnachricht „Einmal ansehen“ (das Handy schickt dann kein „voice“).
  messages.push(
    { ...base, id: 'v-radio', outgoing: false, time: now - 240000, voice: { ...voice(fresh, true), radio: true } },
    { ...base, id: 'v-once', outgoing: false, time: now - 230000, voice: null, viewOnce: { kind: 'voice', opened: false, ms } },
  );
  pushMessages();
  await waitFor('Funkspruch und „Einmal ansehen“', () => page.eval(`!!document.querySelector('.voice[data-voice-id="v-radio"]') && !!document.querySelector('.msg[data-id="v-once"]')`), 5000);

  const items = await contextMenu(page, 'v-new');
  check('Menü einer Sprachnachricht: „Speichern unter …“', items.includes('Speichern unter …'), items.join(', '));
  await page.shot(shots, 'speichern-menue');
  await page.shot(shots, 'speichern-menue', true);
  await clickMenu(page, 'Speichern unter …');
  const name = voiceName(now - 600000);
  const file = path.join(saveDir, name);
  await waitFor('gespeicherte Sprachnachricht', () => fs.existsSync(file) && fs.statSync(file).size === oggBytes.length, 10000, 100).catch(() => false);
  check('… speichert dieselben Bytes wie vom Handy', fs.existsSync(file) && fs.readFileSync(file).equals(oggBytes), fs.readdirSync(saveDir).join(', '));
  check('… Name wie in der App (MeshUp_Sprachnachricht_JJJJMMTT_HHMMSS.ogg)', fs.existsSync(file), name);
  const valid = fs.existsSync(file) ? oggOpus(file) : { ok: false, codec: '–' };
  check('… gültige Ogg/Opus-Datei', valid.ok, `Codec ${valid.codec}`);
  const toast = await waitFor('Hinweis', () => page.eval(`document.getElementById('toast')?.textContent || ''`), 3000).catch(() => '');
  check('… Hinweis „Gespeichert: …“', toast.startsWith('Gespeichert: ') && toast.endsWith(name), `„${toast}“`);

  const radio = await contextMenu(page, 'v-radio');
  check('Funkspruch: ebenfalls „Speichern unter …“', radio.includes('Speichern unter …'), radio.join(', '));
  await clickMenu(page, 'Speichern unter …');
  const radioFile = path.join(saveDir, voiceName(now - 240000));
  await waitFor('gespeicherter Funkspruch', () => fs.existsSync(radioFile) && fs.statSync(radioFile).size === oggBytes.length, 10000, 100).catch(() => false);
  check('… und speichert ihn als Ogg/Opus', fs.existsSync(radioFile) && oggOpus(radioFile).ok, path.basename(radioFile));

  const once = await contextMenu(page, 'v-once');
  check('„Einmal ansehen“: kein „Speichern unter …“', once.length > 0 && !once.includes('Speichern unter …'), once.join(', '));
  await page.eval('closeFloating()');
}

/**
 * Kopf des Gesprächs bei neuer Chatliste (Ereignis „chats“, etwa nach Tippen oder Präsenz): Bis 2026-10 stand dort
 * „null“, sobald der Kontakt keinen Online-Status hatte – replaceChildren machte aus dem leeren Platz Text.
 */
async function headStatus(page, shots, { phone, chats }) {
  const head = () =>
    page.eval(`(() => {
      const who = document.querySelector('.conv-head .who');
      return { text: who.textContent, status: who.querySelector('.status')?.textContent ?? null, nodes: [...who.childNodes].map((n) => n.nodeName).join() };
    })()`);
  const push = async (o) => {
    const before = JSON.stringify(await page.eval('S.chats'));
    phone.send({ t: 'event', e: 'chats', chats: chats.map((c) => (c.id === 'aa11' ? { ...c, ...o } : c)) });
    await waitFor('neue Chatliste', async () => JSON.stringify(await page.eval('S.chats')) !== before, 3000).catch(() => false);
  };
  await push({ online: false, status: null, typing: true, recording: true });
  const recording = await head();
  check('Kopf: Gegenüber nimmt auf → „nimmt Sprachnachricht auf …“', recording.status === 'nimmt Sprachnachricht auf …', JSON.stringify(recording));
  for (const [label, o] of [['null', { status: null }], ['fehlt', { status: undefined }], ['leer', { status: '' }]]) {
    await push({ online: false, typing: false, recording: false, ...o });
    const shown = await head();
    if (label === 'null') await page.shot(shots, 'kopf-ohne-status');
    check(`… danach ohne Online-Status (${label}): nur der Name, kein „null“`, shown.text === 'Lucas Brandt' && shown.status === null && shown.nodes === 'DIV', JSON.stringify(shown));
  }
  const words = await page.eval(`[...document.body.innerText.matchAll(/.{0,25}\\b(null|undefined)\\b.{0,25}/g)].map((m) => m[0])`);
  check('Nirgends „null“ oder „undefined“ als Text auf der Seite', words.length === 0, words.join(' | '));
  await push({ online: true, status: 'online', typing: false, recording: false });
  check('… mit Online-Status wieder „online“', (await head()).status === 'online');
}

/** Opus-Pakete einer Aufnahme (ffprobe): Größen und mittlere Bitrate des Tons ohne Behälter. */
function opusPackets(file) {
  const out = execFileSync('ffprobe', ['-v', 'error', '-select_streams', 'a', '-show_entries', 'packet=size,duration_time', '-of', 'csv=p=0', file], { encoding: 'utf8' });
  const packets = out
    .trim()
    .split('\n')
    .map((line) => line.split(','))
    .map(([dur, size]) => ({ size: Number(size), dur: Number(dur) || 0.02 }));
  const sizes = packets.map((p) => p.size);
  const bytes = sizes.reduce((a, b) => a + b, 0);
  const seconds = packets.reduce((a, p) => a + p.dur, 0);
  // Erstes und letztes Paket weichen oft ab – für fest/veränderlich zählen die übrigen.
  const body = sizes.slice(1, -1);
  return { count: sizes.length, bytes, seconds, kbps: (bytes * 8) / seconds / 1000, min: Math.min(...body), max: Math.max(...body) };
}

/**
 * Anonyme Gruppe: Ohne Dateien geht nur, was in einen Umschlag passt – 3 Minuten mit festen 16 kbit/s.
 * Standardmäßig mit verkürzten Grenzen (Ende nach 6 s, Hinweis 3 s vorher); mit --anon-full die echten
 * 3 Minuten, dann muss das Ogg (wie es das Handy umpackt) unter 380 KB bleiben.
 */
async function anonymousLimit(page, shots, sent, dir) {
  const full = flag('anon-full');
  await page.eval(`openChat('anon1')`);
  await waitFor('anonyme Gruppe offen', () => page.eval(`S.open === 'anon1' && !!document.getElementById('input')`), 5000);
  if (!full) {
    await page.eval(`(() => {
      const real = MeshVoiceLimits.forChat;
      MeshVoiceLimits.forChat = (anonymous) => (anonymous ? { ...real(true), ms: 6000, warnBefore: 3000 } : real(false));
    })()`);
  }
  await page.eval(`(() => {
    window.__toasts = [];
    const el = document.getElementById('toast');
    new MutationObserver(() => window.__toasts.push([Math.round(performance.now() - (S.recording?.started ?? performance.now())), el.textContent])).observe(el, { childList: true, characterData: true, subtree: true });
  })()`);
  const count = sent.length;
  const startedAt = Date.now();
  await clickMic(page);
  await waitFor('Aufnahmeleiste', () => page.eval(`!!document.querySelector('.compose-row.recording')`), 5000);
  const limitMs = full ? 180000 : 6000;
  const warnMs = full ? 15000 : 3000;
  await waitFor('Hinweis kurz vor dem Ende', () => page.eval('window.__toasts.length > 0'), limitMs + 5000, 100);
  const warning = (await page.eval('window.__toasts'))[0];
  const expected = full ? 'Noch 15 s – Sprachnachrichten sind hier höchstens 3:00 lang' : 'Noch 3 s – Sprachnachrichten sind hier höchstens 0:06 lang';
  check('Anonyme Gruppe: Hinweis kurz vor der Höchstdauer', warning[1] === expected && Math.abs(warning[0] - (limitMs - warnMs)) < 400, `nach ${(warning[0] / 1000).toFixed(1)} s: ${warning[1]}`);
  await page.shot(shots, 'anonym-hinweis');
  await page.shot(shots, 'anonym-hinweis', true);
  await waitFor('von selbst gesendet', () => sent.length > count, limitMs + 20000, 100);
  const took = Date.now() - startedAt;
  const voice = sent[sent.length - 1];
  check('… am Ende ohne Klick gesendet, nicht länger als erlaubt', voice.chat === 'anon1' && voice.durationMs <= limitMs && voice.durationMs > limitMs - 1500 && took < limitMs + 8000, `${voice.durationMs} ms`);
  const sentToast = `window.__toasts.some(([, text]) => text === 'Höchstlänge erreicht – Sprachnachricht gesendet')`;
  await waitFor('Hinweis „gesendet“', () => page.eval(sentToast), 5000).catch(() => false);
  check('… mit Hinweis „Höchstlänge erreicht – Sprachnachricht gesendet“', await page.eval(sentToast));
  check('… Aufnahmeleiste wieder zu', await page.eval(`!document.querySelector('.compose-row.recording') && !S.recording`));
  const file = path.join(dir, 'anonym.webm');
  fs.writeFileSync(file, voice.bytes);
  const p = opusPackets(file);
  check('… mit festen 16 kbit/s aufgenommen', p.min === p.max && Math.abs(p.kbps - 16) < 1, `${p.kbps.toFixed(1)} kbit/s, Pakete ${p.min}…${p.max} B (${p.count})`);
  if (full) {
    // So packt das Handy um (VoiceRemux: gleicher Ton, Ogg statt WebM).
    const ogg = path.join(dir, 'anonym.ogg');
    ffmpeg(['-i', file, '-c:a', 'copy', ogg]);
    const size = fs.statSync(ogg).size;
    check('3 Minuten als Ogg passen in einen Umschlag (unter 380 KB wie VoiceLimits.INLINE_FILE_BYTES)', size < 380 * 1024, `WebM ${Math.round(voice.bytes.length / 1024)} KB, Ogg ${Math.round(size / 1024)} KB`);
  }
  await page.shot(shots, 'anonym-gesendet');
}

/**
 * Aufnahme mit dem Mikrofon rechts neben dem leeren Eingabefeld starten. Bis 638a837 (für --before) war es
 * der Senden-Knopf im Mikrofon-Zustand.
 */
async function clickMic(page) {
  await page.eval(`(() => {
    const mic = document.getElementById('mic-btn') || document.getElementById('send-btn');
    if (!mic || mic.disabled || mic.inert) throw new Error('Mikrofon nicht bereit');
    mic.click();
  })()`);
}

/** Aufnahme über die Oberfläche: starten, mitlaufende Wellenform prüfen, senden. */
async function recordAndSend(page, shots, name, sent) {
  await clickMic(page);
  await waitFor('Aufnahmeleiste', () => page.eval(`!!document.querySelector('.compose-row.recording')`), 5000);
  await sleep(Number(arg('record-ms', 4500)));
  const drawn = await page.eval(`(() => {
    const c = document.getElementById('rec-wave');
    if (!c || !c.width) return null;
    const d = c.getContext('2d').getImageData(0, 0, c.width, c.height).data;
    let filled = 0;
    for (let i = 3; i < d.length; i += 4) if (d[i] > 0) filled++;
    return filled / (c.width * c.height);
  })()`);
  if (drawn !== null) check('Mitlaufende Wellenform gezeichnet', drawn > 0.05, `${Math.round(drawn * 100)} % der Fläche`);
  await page.shot(shots, name);
  await page.shot(shots, name, true);
  await page.click('.compose-row.recording .send');
  await waitFor('sendVoice am Handy', () => sent.length > 0, 15000);
}

main().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
