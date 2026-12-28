'use strict';

/**
 * Ende-zu-Ende-Test der Musik im Chat ohne echtes Handy. Startet MeshUp unsichtbar und koppelt ein simuliertes Handy
 * (phone-sim.js) mit einem Chat voller Tondateien (mit ffmpeg erzeugt): MP3 mit Tags und Cover (file.music wie neuere
 * Apps), WAV 16 Bit/44,1 kHz (ohne file.music wie ältere Apps – erkannt am MIME) und 24 Bit/48 kHz, FLAC, Ogg Opus und
 * Vorbis, M4A, eine eigene, eine, die erst aufs Handy muss, und WMA (kann Chromium nicht). Dazu eine Sprachnachricht
 * und ein Video für „nur eine Tonquelle“. Geprüft wird über das DevTools-Protokoll:
 *
 *  - Blasen: Titel, Interpret, Cover, Typ und Größe; ohne Tags der Dateiname,
 *  - Abspielen für jedes Format (currentTime steigt), Spulen per Leiste (echte Maus) und Pfeiltasten, Geschwindigkeit,
 *  - nur eine Tonquelle: Musik ↔ Sprachnachricht ↔ Video halten sich gegenseitig an,
 *  - nicht auf dem Handy: das Handy lädt sie, dann spielt sie; nicht abspielbares Format: Hinweis,
 *  - „Speichern unter …“ (MESHUP_SAVE_DIR) liefert dieselben Bytes, „Öffnen“ (MESHUP_OPEN_LOG),
 *  - Sendedialog: Tondatei mit Spieler und Dauer,
 *  - hell und dunkel (Bildschirmfotos mit --shots).
 *
 *   node tools/music-e2e.js [--shots <Ordner>] [--dir <Arbeitsordner>] [--keep] [--port 47556] [--debug-port 9414]
 *
 * Tondateien und Datenordner liegen unter desktop/build-test/ (nicht /tmp – das liegt im Arbeitsspeicher) und werden
 * danach gelöscht (außer mit --keep oder eigenem --dir). Braucht ffmpeg.
 */
const fs = require('node:fs');
const path = require('node:path');
const { spawn, execFileSync } = require('node:child_process');
const { KeyPair } = require('../src/main/noise');
const { connectPhone, parsePairing, DemoFiles } = require('./phone-sim');
const { giveFiles } = require('./page-files');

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

  click(selector) {
    return this.eval(`(() => { const el = document.querySelector(${JSON.stringify(selector)}); if (!el) throw new Error('nicht da: ${selector}'); el.click(); return true; })()`);
  }

  async mouse(type, x, y) {
    await this.send('Input.dispatchMouseEvent', { type, x, y, button: type === 'mouseMoved' ? 'none' : 'left', buttons: type === 'mousePressed' ? 1 : 0, clickCount: 1 });
  }

  async key(key, code, keyCode) {
    await this.send('Input.dispatchKeyEvent', { type: 'keyDown', key, code, windowsVirtualKeyCode: keyCode, nativeVirtualKeyCode: keyCode });
    await this.send('Input.dispatchKeyEvent', { type: 'keyUp', key, code, windowsVirtualKeyCode: keyCode, nativeVirtualKeyCode: keyCode });
  }

  async theme(dark) {
    await this.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: dark ? 'dark' : 'light' }] });
    await sleep(dark ? 450 : 300);
  }

  async shot(dir, name) {
    if (!dir) return;
    const r = await this.send('Page.captureScreenshot', { format: 'png' });
    fs.writeFileSync(path.join(dir, `${name}.png`), Buffer.from(r.data, 'base64'));
  }
}

/**
 * Wie DemoFiles, dazu file.music (Titel, Interpret, Dauer, Typ, Cover) wie neuere Apps und das Cover über „media“ mit
 * „cover“. Ohne music wie ältere Apps.
 */
class MusicFiles extends DemoFiles {
  add(id, o) {
    super.add(id, o);
    const f = this.files.get(id);
    f.music = o.music || null;
    f.cover = o.cover || null;
  }

  json(id) {
    const j = super.json(id);
    const f = this.files.get(id);
    if (f.music) j.music = { title: null, artist: null, album: null, ms: 0, label: null, ...f.music, cover: !!f.cover };
    return j;
  }

  async handle(req) {
    if (req.t === 'media' && req.cover && this.files.has(req.message)) {
      this.log.push({ t: 'cover', id: req.message, at: Date.now() });
      const f = this.files.get(req.message);
      if (!f.cover) throw new Error('Kein Cover');
      return { mime: 'image/jpeg', data: f.cover.toString('base64') };
    }
    return super.handle(req);
  }
}

/** Tondateien (und ein kurzes Video) mit ffmpeg; schon vorhandene werden wiederverwendet. */
function makeAudio(dir) {
  fs.mkdirSync(dir, { recursive: true });
  const ffmpeg = (args) => execFileSync('ffmpeg', ['-hide_banner', '-loglevel', 'error', '-y', ...args]);
  // Abwechselnde Töne (eine Stufe je Sekunde) – Spulen hört man.
  const tone = (rate, seconds) => ['-f', 'lavfi', '-i', `aevalsrc=0.25*sin(2*PI*t*(330+110*mod(floor(t)\\,4))):s=${rate}:d=${seconds}`];
  const files = {
    'cover.jpg': ['-f', 'lavfi', '-i', 'gradients=s=400x400:c0=0x0078D4:c1=0xFF7F0D:d=1', '-frames:v', '1'],
    'Sommerwind.mp3': [...tone(44100, 30), '-i', 'COVER', '-map', '0:a', '-map', '1:v', '-c:a', 'libmp3lame', '-b:a', '128k', '-c:v', 'mjpeg', '-disposition:v', 'attached_pic', '-id3v2_version', '3', '-metadata', 'title=Sommerwind', '-metadata', 'artist=Die Testband'],
    'take16.wav': [...tone(44100, 8), '-c:a', 'pcm_s16le'],
    'take24.wav': [...tone(48000, 8), '-c:a', 'pcm_s24le'],
    'Verlustfrei.flac': [...tone(44100, 8), '-c:a', 'flac', '-sample_fmt', 's16'],
    'opus_eins.opus': [...tone(48000, 8), '-c:a', 'libopus', '-b:a', '64k'],
    'Vorbis_Walzer.ogg': [...tone(44100, 8), '-c:a', 'libvorbis', '-q:a', '3'],
    'Gartenparty.m4a': [...tone(44100, 8), '-c:a', 'aac', '-b:a', '96k'],
    'alt.wma': [...tone(44100, 4), '-c:a', 'wmav2', '-b:a', '64k'],
    // Lang genug zum Streamen (mehrere Stücke).
    'Lange_Reise.mp3': [...tone(44100, 120), '-c:a', 'libmp3lame', '-b:a', '128k', '-metadata', 'title=Lange Reise'],
    'voice.ogg': [...tone(48000, 3), '-c:a', 'libopus', '-b:a', '24k'],
    'clip.mp4': ['-f', 'lavfi', '-i', 'testsrc=size=480x270:rate=25', '-f', 'lavfi', '-i', 'sine=frequency=520:sample_rate=48000', '-t', '6', '-c:v', 'libx264', '-preset', 'veryfast', '-pix_fmt', 'yuv420p', '-movflags', '+faststart', '-c:a', 'aac', '-b:a', '64k'],
  };
  const out = {};
  for (const [name, args] of Object.entries(files)) {
    const file = path.join(dir, name);
    if (!fs.existsSync(file)) ffmpeg([...args.map((a) => (a === 'COVER' ? path.join(dir, 'cover.jpg') : a)), file]);
    out[name] = fs.readFileSync(file);
  }
  ffmpeg(['-i', path.join(dir, 'clip.mp4'), '-ss', '1', '-frames:v', '1', '-vf', 'scale=320:-2', path.join(dir, 'clip.jpg')]);
  out['clip.jpg'] = fs.readFileSync(path.join(dir, 'clip.jpg'));
  out.dir = dir;
  return out;
}

/** Nachrichten des Testchats; file kommt bei jeder Liste frisch aus MusicFiles (wie DesktopApi.kt). */
function chatMessages(now) {
  const min = 60000;
  const base = (id, o) => ({ id, outgoing: false, sender: 'Lucas Brandt', senderKey: PEER, kind: 5, text: null, time: now, status: 3, deleted: false, edited: false, forwarded: false, system: false, image: null, voice: null, file: null, link: null, location: null, reply: null, album: null, reactions: [], canEdit: false, forwardable: true, ...o });
  const mine = { outgoing: true, sender: 'Du', senderKey: ME };
  return [
    base('t1', { kind: 0, text: 'Neue Musik für die Fahrt 🎶', time: now - 30 * min }),
    base('mp3', { time: now - 29 * min }),
    base('w16', { time: now - 28 * min }),
    base('w24', { time: now - 27 * min }),
    base('flac', { time: now - 26 * min }),
    base('opus', { time: now - 25 * min }),
    base('ogg', { time: now - 24 * min }),
    base('m4a', { time: now - 23 * min, text: 'Die vom Grillen' }),
    base('own', { ...mine, time: now - 22 * min }),
    base('later', { time: now - 21 * min }),
    base('wma', { time: now - 20 * min }),
    base('voice', { kind: 3, time: now - 19 * min, voice: { ms: 3000, waveform: null, played: true, radio: false, ready: true } }),
    base('vid', { time: now - 18 * min }),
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
  const dir = path.resolve(arg('dir', null) || path.join(ROOT, 'build-test', `music-e2e-${process.pid}`));
  fs.mkdirSync(dir, { recursive: true });
  const dataDir = path.join(dir, 'data');
  const saveDir = path.join(dir, 'saved');
  const openLog = path.join(dir, 'opened.jsonl');
  fs.rmSync(dataDir, { recursive: true, force: true });
  fs.rmSync(saveDir, { recursive: true, force: true });
  fs.rmSync(openLog, { force: true });
  fs.mkdirSync(saveDir, { recursive: true });
  const port = Number(arg('port', 47556));
  const debugPort = Number(arg('debug-port', 9414));
  const shots = arg('shots', null) ? path.resolve(arg('shots', null)) : null;
  if (shots) fs.mkdirSync(shots, { recursive: true });

  console.log('Tondateien mit ffmpeg …');
  const a = makeAudio(path.join(dir, 'audio'));
  const now = Date.now();
  const messages = chatMessages(now);
  let phone = null;
  let pushTimer = null;
  const files = new MusicFiles(() => {
    clearTimeout(pushTimer);
    pushTimer = setTimeout(() => pushMessages(), 150);
  });
  files.add('mp3', { bytes: a['Sommerwind.mp3'], name: 'Sommerwind.mp3', mime: 'audio/mpeg', music: { title: 'Sommerwind', artist: 'Die Testband', ms: 30000, label: 'MP3' }, cover: a['cover.jpg'] });
  // Wie ältere Apps: ohne file.music – erkannt am MIME, Titel aus dem Dateinamen.
  files.add('w16', { bytes: a['take16.wav'], name: 'take16.wav', mime: 'audio/x-wav' });
  files.add('w24', { bytes: a['take24.wav'], name: 'Aufnahme_24bit_48k.wav', mime: 'audio/x-wav', music: { ms: 8000, label: 'WAV' } });
  files.add('flac', { bytes: a['Verlustfrei.flac'], name: 'Verlustfrei.flac', mime: 'audio/flac', music: { title: 'Verlustfrei', artist: 'FLAC Freunde', ms: 8000, label: 'FLAC' } });
  files.add('opus', { bytes: a['opus_eins.opus'], name: 'opus_eins.opus', mime: 'audio/ogg', music: { ms: 8000, label: 'OPUS' } });
  files.add('ogg', { bytes: a['Vorbis_Walzer.ogg'], name: 'Vorbis_Walzer.ogg', mime: 'audio/ogg' });
  // Vorschaubild statt Cover-Tag (wie ein Angebot mit thumbnail, ältere Apps liefern es über „thumb“).
  files.add('m4a', { bytes: a['Gartenparty.m4a'], name: 'Gartenparty.m4a', mime: 'audio/mp4', thumb: a['cover.jpg'] });
  files.add('own', { bytes: a['Sommerwind.mp3'], name: 'Sommerwind.mp3', mime: 'audio/mpeg', own: true, music: { title: 'Sommerwind', artist: 'Die Testband', ms: 30000, label: 'MP3' }, cover: a['cover.jpg'] });
  files.add('later', { bytes: a['Lange_Reise.mp3'], name: 'Lange_Reise.mp3', mime: 'audio/mpeg', onPhone: false, phoneMs: 60, music: { title: 'Lange Reise', ms: 120000, label: 'MP3' } });
  files.add('wma', { bytes: a['alt.wma'], name: 'alt.wma', mime: 'audio/x-ms-wma' });
  files.add('vid', { bytes: a['clip.mp4'], name: 'VID_clip.mp4', mime: 'video/mp4', thumb: a['clip.jpg'], w: 480, h: 270, ms: 6000, audio: true });
  const fresh = () => messages.map((m) => (files.files.has(m.id) ? { ...m, file: files.json(m.id) } : m));
  const pushMessages = () => phone?.send({ t: 'event', e: 'messages', chat: 'aa11', messages: fresh() });
  const chats = [
    { id: 'aa11', title: 'Lucas Brandt', group: false, peerKey: PEER, avatarId: null, lastText: '🎥 Video', lastKind: 5, lastOutgoing: false, lastStatus: 3, lastTime: now - 18 * 60000, unread: 0, muted: false, pinned: false, favorite: false, online: true, status: 'online', typing: false },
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
      case 'media':
        if (req.message === 'voice') return { mime: 'audio/ogg', data: a['voice.ogg'].toString('base64') };
        throw new Error('Nur auf dem Handy verfügbar');
      case 'read':
      case 'close':
      case 'typing':
      case 'played':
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
    MESHUP_SAVE_DIR: saveDir,
    MESHUP_OPEN_LOG: openLog,
  };
  delete env.ELECTRON_RUN_AS_NODE;
  // Ton ohne Lautsprecher: Chromium spielt ins Leere, die Zeit läuft trotzdem.
  const child = spawn(require(path.join(ROOT, 'node_modules', 'electron')), [ROOT, `--remote-debugging-port=${debugPort}`, '--lang=de', '--autoplay-policy=no-user-gesture-required'], { env, stdio: ['ignore', 'pipe', 'pipe'] });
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
    await waitFor('Tondateien im Chat', () => page.eval(`document.querySelectorAll('#messages .music[data-music-id]').length >= 10`), 10000);
    await run(page, { shots, files, saveDir, openLog, audio: a });
    check('Keine Fehler in der Oberfläche', page.problems.length === 0, page.problems.slice(0, 4).join(' | '));
  } catch (e) {
    if (page) {
      console.log('Meldungen der Oberfläche:', page.problems.slice(0, 8));
      console.log('Stand:', await page.eval(`JSON.stringify({ open: S.open, msgs: S.msgs.length, music: document.querySelectorAll('#messages .music').length, now: musicNow && { id: musicNow.id, loading: musicNow.loading, t: musicNow.el?.currentTime } })`).catch((x) => x.message));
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

/** Zustand einer Audio-Blase und – wenn sie spielt – des Spielers. */
function musicState(page, id) {
  return page.eval(`(() => {
    const el = document.querySelector('#messages .music[data-music-id="${id}"]');
    if (!el) return null;
    const a = musicNow && musicNow.id === '${id}' ? musicNow.el : null;
    return {
      cls: el.className,
      title: el.querySelector('.mu-title').textContent,
      artist: el.querySelector('.mu-artist')?.textContent || null,
      details: el.querySelector('.mu-details').textContent,
      cover: el.querySelector('.mu-cover img')?.naturalWidth || 0,
      dur: el.querySelector('.dur').textContent,
      actions: [...el.querySelectorAll('.a-actions button')].map((b) => b.title),
      time: a ? a.currentTime : null,
      paused: a ? a.paused : null,
      rate: a ? a.playbackRate : null,
      length: a ? a.duration : null,
      p: Number(el.style.getPropertyValue('--p') || 0),
    };
  })()`);
}

const playing = (page, id, timeout = 15000) =>
  waitFor(`${id} spielt`, async () => {
    const s = await musicState(page, id);
    return s && s.paused === false && s.time > 0.3 ? s : null;
  }, timeout, 100);

async function scrollTo(page, selector) {
  await page.eval(`document.querySelector(${JSON.stringify(selector)}).scrollIntoView({ block: 'center' })`);
  await sleep(300);
}

/** Klick auf die Leiste einer Blase bei fraction (echte Mausereignisse). */
async function seekBar(page, id, fraction) {
  const sel = `#messages .music[data-music-id="${id}"] .mu-seek`;
  await scrollTo(page, sel);
  const r = await page.eval(`(() => { const r = document.querySelector(${JSON.stringify(sel)}).getBoundingClientRect(); return { x: r.x, y: r.y, w: r.width, h: r.height }; })()`);
  const x = r.x + 6 + (r.w - 12) * fraction;
  const y = r.y + r.h / 2;
  await page.mouse('mouseMoved', x, y);
  await page.mouse('mousePressed', x, y);
  await page.mouse('mouseReleased', x, y);
  await sleep(500);
}

const toastText = (page) => page.eval(`(() => { const t = document.getElementById('toast'); return t && !t.hidden ? t.textContent : ''; })()`);

async function run(page, { shots, files, saveDir, openLog, audio }) {
  await page.theme(false);
  await page.eval(`document.getElementById('messages').scrollTop = 0`);
  await sleep(700);

  // ---------------------------------------------------------------- Blasen
  const mp3 = await waitFor('Cover geladen', async () => {
    const s = await musicState(page, 'mp3');
    return s && s.cover > 0 ? s : null;
  });
  check('MP3: Titel und Interpret aus den Tags, Cover', mp3.title === 'Sommerwind' && mp3.artist === 'Die Testband' && mp3.cover > 0, `„${mp3.title}“ – „${mp3.artist}“, Cover ${mp3.cover} px`);
  check('MP3: Typ, Größe und Dauer', /^MP3 · \d+(,\d)? (KB|MB)$/.test(mp3.details) && mp3.dur === '0:30', `„${mp3.details}“, „${mp3.dur}“`);
  check('Fertig auf dem Handy: Öffnen und Speichern unter …', mp3.actions.includes('Öffnen') && mp3.actions.includes('Speichern unter …'), mp3.actions.join(', '));
  const w16 = await musicState(page, 'w16');
  check('Ohne file.music (ältere App): am MIME erkannt, Titel aus dem Dateinamen', w16.title === 'take16' && w16.artist === null && /^WAV · /.test(w16.details), `„${w16.title}“, „${w16.details}“`);
  const m4a = await waitFor('Vorschaubild als Cover', async () => {
    const s = await musicState(page, 'm4a');
    return s && s.cover > 0 ? s : null;
  });
  check('M4A: Vorschaubild des Absenders als Cover (über „thumb“)', m4a.cover > 0 && m4a.title === 'Gartenparty');
  const caption = await page.eval(`document.querySelector('#messages .msg[data-id="m4a"] .bubble .text')?.textContent || ''`);
  check('Bildunterschrift unter der Blase', caption.includes('Die vom Grillen'));
  const later = await musicState(page, 'later');
  check('Noch nicht auf dem Handy: „Aufs Handy laden“', later.details.includes('noch nicht geladen') && later.actions.includes('Aufs Handy laden'), `„${later.details}“`);
  const quoteText = await page.eval(`replyText(S.msgs.find((m) => m.id === 'mp3'))`);
  check('Zitat einer Tondatei: „🎵 Titel – Interpret“', quoteText === '🎵 Sommerwind – Die Testband', `„${quoteText}“`);
  await page.shot(shots, 'musik-chat-hell');

  // ---------------------------------------------------------------- Abspielen, spulen, Geschwindigkeit
  await page.click('#messages .music[data-music-id="mp3"] .play');
  const first = await playing(page, 'mp3');
  await sleep(800);
  const going = await musicState(page, 'mp3');
  check('MP3 spielt (currentTime steigt)', going.time > first.time + 0.4 && going.cls.includes('playing'), `${first.time.toFixed(2)} s → ${going.time.toFixed(2)} s, Länge ${going.length?.toFixed(1)} s`);
  check('Zeit „0:01 / 0:30“ während der Wiedergabe', /^0:0\d \/ 0:30$/.test(going.dur), `„${going.dur}“`);
  await page.shot(shots, 'musik-spielt');
  await seekBar(page, 'mp3', 0.5);
  const sought = await musicState(page, 'mp3');
  check('Klick auf die Leiste spult (50 % → 15 s)', Math.abs(sought.time - 15) < 1.2 && !sought.paused, `${sought.time.toFixed(2)} s`);
  await page.eval(`document.querySelector('#messages .music[data-music-id="mp3"] .mu-seek').focus()`);
  const beforeKey = (await musicState(page, 'mp3')).time;
  await page.key('ArrowRight', 'ArrowRight', 39);
  await sleep(400);
  const afterKey = (await musicState(page, 'mp3')).time;
  check('Pfeil rechts: 5 s weiter', afterKey - beforeKey > 4 && afterKey - beforeKey < 6.5, `${beforeKey.toFixed(2)} s → ${afterKey.toFixed(2)} s`);
  await page.click('#messages .music[data-music-id="mp3"] .speed');
  await sleep(150);
  const fast = await musicState(page, 'mp3');
  check('Geschwindigkeit 1,5×', fast.rate === 1.5, `${fast.rate}`);
  await page.click('#messages .music[data-music-id="mp3"] .speed');
  await page.click('#messages .music[data-music-id="mp3"] .speed');
  await page.click('#messages .music[data-music-id="mp3"] .play');
  await sleep(200);
  check('Anhalten', (await musicState(page, 'mp3')).paused === true);

  // ---------------------------------------------------------------- Formate
  for (const [id, label] of [['w16', 'WAV 16 Bit/44,1 kHz'], ['w24', 'WAV 24 Bit/48 kHz'], ['flac', 'FLAC'], ['opus', 'Ogg Opus'], ['ogg', 'Ogg Vorbis'], ['m4a', 'M4A (AAC)'], ['own', 'eigene MP3']]) {
    await scrollTo(page, `#messages .music[data-music-id="${id}"]`);
    await page.click(`#messages .music[data-music-id="${id}"] .play`);
    try {
      const s = await playing(page, id);
      const others = await page.eval(`[...document.querySelectorAll('#messages .music.playing')].map((el) => el.dataset.musicId)`);
      check(`${label} spielt`, s.time > 0.3 && others.length === 1 && others[0] === id, `${s.time.toFixed(2)} s von ${s.length?.toFixed(1)} s`);
    } catch (e) {
      check(`${label} spielt`, false, e.message);
    }
  }
  await page.eval(`pauseMusic()`);

  // ---------------------------------------------------------------- Nicht abspielbar
  await scrollTo(page, '#messages .music[data-music-id="wma"]');
  await page.click('#messages .music[data-music-id="wma"] .play');
  const hint = await waitFor('Hinweis zum Format', async () => (await toastText(page)) || null, 15000, 100).catch(() => '');
  check('WMA: Hinweis „kann der Computer nicht abspielen“', /nicht abspielen/.test(hint), `„${hint}“`);

  // ---------------------------------------------------------------- Nur eine Tonquelle
  await scrollTo(page, '#messages .music[data-music-id="mp3"]');
  await page.click('#messages .music[data-music-id="mp3"] .play');
  await playing(page, 'mp3');
  await scrollTo(page, '#messages .voice[data-voice-id="voice"]');
  await page.click('#messages .voice[data-voice-id="voice"] .play');
  await waitFor('Sprachnachricht spielt', () => page.eval(`!!S.audio && S.audio.id === 'voice' && !S.audio.el.paused`), 8000, 100);
  check('Sprachnachricht hält die Musik an', (await musicState(page, 'mp3')).paused === true);
  await scrollTo(page, '#messages .music[data-music-id="mp3"]');
  await page.click('#messages .music[data-music-id="mp3"] .play');
  await playing(page, 'mp3');
  check('Musik hält die Sprachnachricht an', await page.eval(`S.audio.el.paused`));
  await scrollTo(page, '#messages [data-vid="vid"]');
  await page.click('#messages [data-vid="vid"]');
  await waitFor('Video spielt', () => page.eval(`(() => { const v = document.querySelector('#messages [data-vid="vid"] video'); return v && !v.paused && v.currentTime > 0.3; })()`), 15000, 100);
  check('Video hält die Musik an', (await musicState(page, 'mp3')).paused === true);
  await scrollTo(page, '#messages .music[data-music-id="mp3"]');
  await page.click('#messages .music[data-music-id="mp3"] .play');
  await playing(page, 'mp3');
  check('Musik hält das Video an', await page.eval(`document.querySelector('#messages [data-vid="vid"] video').paused`));
  await page.eval(`pauseMusic()`);

  // ---------------------------------------------------------------- Noch nicht auf dem Handy
  await scrollTo(page, '#messages .music[data-music-id="later"]');
  await page.click('#messages .music[data-music-id="later"] .play');
  const streamed = await playing(page, 'later', 30000).catch(() => null);
  const asked = files.log.some((e) => e.t === 'download' && e.id === 'later');
  check('Nicht auf dem Handy: es lädt sie, dann spielt sie', !!streamed && asked, streamed ? `${streamed.time.toFixed(2)} s` : 'spielt nicht');
  await page.eval(`pauseMusic()`);

  // ---------------------------------------------------------------- Speichern und Öffnen
  await scrollTo(page, '#messages .music[data-music-id="mp3"]');
  await page.click('#messages .music[data-music-id="mp3"] .a-actions button[title="Speichern unter …"]');
  const saved = path.join(saveDir, 'Sommerwind.mp3');
  await waitFor('gespeicherte Datei', () => fs.existsSync(saved) && fs.statSync(saved).size === audio['Sommerwind.mp3'].length, 15000, 100).catch(() => false);
  check('„Speichern unter …“ legt dieselben Bytes ab', fs.existsSync(saved) && fs.readFileSync(saved).equals(audio['Sommerwind.mp3']), saved);
  const savedToast = await toastText(page);
  check('Hinweis nach dem Speichern', /Sommerwind\.mp3/.test(savedToast), `„${savedToast}“`);
  await page.click('#messages .music[data-music-id="flac"] .a-actions button[title="Öffnen"]');
  const opened = await waitFor('Öffnen', () => (fs.existsSync(openLog) ? fs.readFileSync(openLog, 'utf8').trim() : ''), 15000, 100).catch(() => '');
  check('„Öffnen“ übergibt die Datei der Standard-App', /Verlustfrei\.flac/.test(opened), opened.slice(0, 120));

  // ---------------------------------------------------------------- Sendedialog
  await giveFiles(page, [path.join(audio.dir, 'Sommerwind.mp3')]);
  const send = await page.eval(`(() => {
    openSendDialog(TEST_FILES.map((f) => attachment(f)));
    return TEST_FILES[0].mime;
  })()`);
  const dialog = await waitFor('Spieler im Sendedialog', () => page.eval(`(() => { const a = document.querySelector('.send-dialog .sd-audio'); return a && a.readyState >= 1 ? { duration: a.duration, name: document.querySelector('.send-dialog .a-name')?.textContent } : null; })()`), 10000, 100).catch(() => null);
  check('Sendedialog: Tondatei mit Spieler und Dauer', send === 'audio/mpeg' && dialog && Math.abs(dialog.duration - 30) < 1, dialog ? `${dialog.name}, ${dialog.duration.toFixed(1)} s` : 'kein Spieler');
  await page.shot(shots, 'musik-senden');
  await page.eval(`document.querySelector('.send-dialog .sd-head .icon-btn').click()`);

  // ---------------------------------------------------------------- Dunkel
  await page.theme(true);
  await page.eval(`document.getElementById('messages').scrollTop = 0`);
  await scrollTo(page, '#messages .music[data-music-id="mp3"]');
  await page.click('#messages .music[data-music-id="mp3"] .play');
  await playing(page, 'mp3').catch(() => null);
  await sleep(500);
  await page.shot(shots, 'musik-chat-dunkel');
  await page.eval(`pauseMusic()`);
  await page.theme(false);
}

main().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
