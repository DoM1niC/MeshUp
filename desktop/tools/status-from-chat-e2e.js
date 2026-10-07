'use strict';

/**
 * Ende-zu-Ende-Test „Als Status posten“ am Computer ohne echtes Handy: Rechtsklick auf ein Foto bzw. Video im Chat öffnet
 * den Status-Editor mit genau der Datei vom Handy (panels.js messageStatus, storymedia.js fromMessage). Startet MeshUp
 * unsichtbar und koppelt ein simuliertes Handy (phone-sim.js), im Chat mit Lucas ein Foto, ein Video (ganz auf dem
 * Handy), eines, das dort erst lädt, ein PDF und ein Foto „Einmal ansehen“. Geprüft wird über das DevTools-Protokoll:
 *
 *  - „Als Status posten“ steht im Menü bei Foto und fertigem Video, nicht bei PDF, „Einmal ansehen“ und Unfertigem,
 *  - Foto: Editor mit dem Bild, gepostet mit Bildunterschrift und genau den Bytes vom Handy,
 *  - Video: Editor mit dem Video (Datei über „media-local“, ohne Umweg durch die IPC), gepostet als video/mp4 mit den
 *    Bytes vom Handy,
 *  - Handy unter Stufe 18 (kein Video-Status): der Eintrag beim Video gesperrt, beim Foto nicht.
 *
 *   node tools/status-from-chat-e2e.js [--dir <absoluter Datenordner>] [--port 47566] [--debug-port 9424] [--keep] [--shots <Ordner>]
 */
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawn, execFileSync } = require('node:child_process');
const { KeyPair } = require('../src/main/noise');
const { connectPhone, parsePairing, demoHandler, demoFiles, makeDemoVideos } = require('./phone-sim');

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

/** Seite der Oberfläche über das DevTools-Protokoll (wie in story-e2e.js). */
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

  async shot(dir, name) {
    if (!dir) return;
    await sleep(250);
    const r = await this.send('Page.captureScreenshot', { format: 'png' });
    fs.writeFileSync(path.join(dir, `${name}.png`), Buffer.from(r.data, 'base64'));
  }

  close() {
    this.ws.close();
  }
}

/** Handy mit Fotos und Videos im Chat mit Lucas (aa11); merkt sich Anfragen und hochgeladene Stücke. */
function mediaPhone(dir) {
  // Die Demo-Videos (demoHandler zeigt sie bei Mama), dazu die für den Chat mit Lucas.
  const files = demoFiles(path.join(dir, 'videos'));
  const videos = makeDemoVideos(path.join(dir, 'videos'));
  const clip = videos['clip.mp4'];
  files.add('vid1', { bytes: clip.bytes, name: 'Ausflug.mp4', mime: 'video/mp4', thumb: clip.thumb, w: clip.w, h: clip.h, ms: clip.ms });
  files.add('vid2', { bytes: clip.bytes, name: 'Unterwegs.mp4', mime: 'video/mp4', thumb: clip.thumb, w: clip.w, h: clip.h, ms: clip.ms, onPhone: false });
  files.add('doc1', { bytes: Buffer.from('%PDF-1.4\n% Demo\n'), name: 'Packliste.pdf', mime: 'application/pdf' });
  const photo = path.join(dir, 'foto.jpg');
  execFileSync('ffmpeg', ['-v', 'error', '-y', '-f', 'lavfi', '-i', 'testsrc2=size=96x64', '-frames:v', '1', photo]);
  const photoBytes = fs.readFileSync(photo);
  const demo = demoHandler(null, null, files);
  const now = Date.now();
  const min = 60000;
  const msg = (id, o) => ({ id, outgoing: false, sender: 'Lucas Brandt', senderKey: 'a1'.repeat(32), kind: 0, text: '', time: now, status: 3, deleted: false, forwarded: false, system: false, image: null, voice: null, file: null, link: null, location: null, reply: null, reactions: [], ...o });
  const messages = () => [
    msg('img1', { kind: 1, image: { w: 96, h: 64 }, text: 'Am See', time: now - 9 * min }),
    msg('vid1', { kind: 5, file: files.json('vid1'), time: now - 8 * min }),
    msg('vid2', { kind: 5, file: files.json('vid2'), time: now - 7 * min }),
    msg('doc1', { kind: 5, file: files.json('doc1'), time: now - 6 * min }),
    msg('once1', { kind: 1, image: null, viewOnce: true, time: now - 5 * min }),
  ];
  const rpcs = [];
  const uploads = new Map();
  const handler = async (req) => {
    rpcs.push(req);
    switch (req.t) {
      case 'open':
        if (req.chat === 'aa11') return { chat: req.chat, messages: messages() };
        return demo(req);
      case 'media':
        if (req.message === 'img1' && !req.thumb) return { mime: 'image/jpeg', data: photoBytes.toString('base64') };
        return demo(req);
      case 'upload': {
        const parts = uploads.get(req.upload) || [];
        parts.push(Buffer.from(req.data || '', 'base64'));
        uploads.set(req.upload, parts);
        return {};
      }
      case 'storyPost':
        return { story: `st${rpcs.length}` };
      default:
        return demo(req);
    }
  };
  return { handler, rpcs, uploads, photoBytes, videoBytes: clip.bytes };
}

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-status-chat-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47566));
  const debugPort = Number(arg('debug-port', 9424));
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
    const sim = mediaPhone(dir);
    const identity = KeyPair.generate();
    const connect = async (secret, api) => {
      phone = await connectPhone({ address: `127.0.0.1:${port}`, desktopKey: link.key, identity, secret, name: 'Simuliertes Handy', handler: sim.handler, features: { calls: 1, api, appVersion: `0.1.sim${api}` } });
    };
    await connect(link.secret, 23);
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1100, height: 720, deviceScaleFactor: 1, mobile: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true'), 15000);
    await page.eval('MeshMotion.setEnabled(false)');
    await page.eval("openChat('aa11')");
    await waitFor('Fotos und Videos im Chat', () => page.eval("document.querySelectorAll('.msg[data-id]').length >= 5"), 10000);

    /** Rechtsklick auf die Blase; liefert die Einträge des Menüs (Text und gesperrt). */
    const menuOf = async (id) => {
      await page.eval('closeFloating()');
      return page.eval(`(() => {
        const b = document.querySelector('.msg[data-id="${id}"] .bubble') || document.querySelector('.msg[data-id="${id}"]');
        b.scrollIntoView({ block: 'center' });
        const r = b.getBoundingClientRect();
        b.dispatchEvent(new MouseEvent('contextmenu', { bubbles: true, cancelable: true, clientX: r.left + 20, clientY: r.top + 20 }));
        return [...document.querySelectorAll('.menu.with-icons:not(.leaving) button')].map((x) => ({ text: x.textContent, disabled: x.disabled }));
      })()`);
    };
    const statusItem = (items) => items.find((x) => x.text === 'Als Status posten');
    const clickStatus = () => page.eval("[...document.querySelectorAll('.menu.with-icons:not(.leaving) button')].find((x) => x.textContent === 'Als Status posten').click()");

    // ------------------------------------------------------------ Wo der Eintrag steht
    const img = await menuOf('img1');
    check('Foto: „Als Status posten“ im Menü', statusItem(img) && !statusItem(img).disabled, img.map((x) => x.text).join('|'));
    const vid = await menuOf('vid1');
    check('Video (ganz auf dem Handy): „Als Status posten“ im Menü', statusItem(vid) && !statusItem(vid).disabled, vid.map((x) => x.text).join('|'));
    await page.shot(shots, 'menue-video');
    for (const [id, what] of [['vid2', 'Video, das erst lädt'], ['doc1', 'PDF'], ['once1', '„Einmal ansehen“']]) {
      const items = await menuOf(id);
      check(`${what}: kein „Als Status posten“`, !statusItem(items), items.map((x) => x.text).join('|'));
    }
    await page.eval('closeFloating()');

    // ------------------------------------------------------------ Foto
    await menuOf('img1');
    await clickStatus();
    const photo = await waitFor('Foto im Status-Editor', () => page.eval(`(() => {
      const img = document.querySelector('.send-dialog.sd-status .sd-stage img');
      return img?.complete && img.naturalWidth ? { w: img.naturalWidth, h: img.naturalHeight, caption: document.querySelector('.send-dialog .sd-caption').value } : null;
    })()`), 8000).catch(() => null);
    check('Foto: Status-Editor mit dem Bild vom Handy, ohne Bildunterschrift der Nachricht', photo?.w === 96 && photo.h === 64 && photo.caption === '', JSON.stringify(photo));
    await page.shot(shots, 'editor-foto');
    await page.eval(`(() => { const c = document.querySelector('.send-dialog .sd-caption'); c.value = 'Vom See 🌊'; c.dispatchEvent(new Event('input')); document.querySelector('.send-dialog .send').click(); })()`);
    const photoPost = await waitFor('Foto-Status gepostet', () => sim.rpcs.find((r) => r.t === 'storyPost'), 10000).catch(() => null);
    const photoUp = photoPost ? Buffer.concat(sim.uploads.get(photoPost.upload) || []) : Buffer.alloc(0);
    check('… gepostet mit Bildunterschrift und genau den Bytes vom Handy', photoPost?.caption === 'Vom See 🌊' && photoUp.equals(sim.photoBytes), JSON.stringify({ caption: photoPost?.caption, bytes: photoUp.length, expected: sim.photoBytes.length }));

    // ------------------------------------------------------------ Video
    await waitFor('Editor zu', () => page.eval("!document.querySelector('.send-dialog')"), 8000).catch(() => null);
    await menuOf('vid1');
    await clickStatus();
    const video = await waitFor('Video im Status-Editor', () => page.eval("(() => { const v = document.querySelector('.send-dialog.sd-status .lp video'); return v && v.readyState >= 1 ? { w: v.videoWidth, h: v.videoHeight, src: v.currentSrc.split(':')[0] } : null; })()"), 15000).catch(() => null);
    check('Video: Status-Editor mit dem Video vom Handy (Datei, nicht durch die IPC)', video?.w === 640 && video.h === 360 && video.src === 'meshup-media', JSON.stringify(video));
    await page.shot(shots, 'editor-video');
    await page.eval("document.querySelector('.send-dialog .send').click()");
    const videoPost = await waitFor('Video-Status gepostet', () => sim.rpcs.find((r) => r.t === 'storyPost' && /^video\//.test(r.mime || '')), 20000).catch(() => null);
    const videoUp = videoPost ? Buffer.concat(sim.uploads.get(videoPost.upload) || []) : Buffer.alloc(0);
    check('… gepostet als video/mp4 mit genau den Bytes vom Handy', videoPost?.mime === 'video/mp4' && videoUp.equals(sim.videoBytes), JSON.stringify({ mime: videoPost?.mime, bytes: videoUp.length, expected: sim.videoBytes.length }));

    // ------------------------------------------------------------ Älteres Handy (Stufe 17): kein Video-Status
    await waitFor('Editor zu', () => page.eval("!document.querySelector('.send-dialog')"), 8000).catch(() => null);
    phone.close();
    await waitFor('getrennt', () => page.eval('S.app?.connected === false'), 15000);
    // Schon gekoppelt: ohne Geheimnis verbinden (wie story-e2e.js).
    await connect(null, 17);
    await waitFor('wieder verbunden (Stufe 17)', () => page.eval('S.app?.connected === true && S.app?.phoneApi === 17'), 15000);
    await page.eval("openChat('aa11')");
    await waitFor('Chat wieder da', () => page.eval("!!document.querySelector('.msg[data-id=\"vid1\"]')"), 10000);
    const oldVid = statusItem(await menuOf('vid1'));
    const oldImg = statusItem(await menuOf('img1'));
    check('Stufe 17: beim Video gesperrt, beim Foto nicht', oldVid?.disabled === true && oldImg?.disabled === false, JSON.stringify({ oldVid, oldImg }));
    await page.eval('closeFloating()');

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
    console.error('Abbruch:', e.stack || e.message);
    process.exit(2);
  },
);
