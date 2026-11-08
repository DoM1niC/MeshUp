'use strict';

/**
 * Ende-zu-Ende-Test: „Einmal ansehen“ vom Computer senden (Funktionsstufe 48, sendview.js, netcaps.js; Bridge-Link 1.24
 * viewoncesend.v1) ohne echtes Handy. Startet MeshUp unsichtbar und koppelt ein simuliertes Handy (phone-sim.js, Stufe 48)
 * mit drei Netz-Chats: WhatsApp (netCaps viewOnce: true – Fotos und Videos), Signal (viewOnce: true, viewOnceKinds ["image"])
 * und Snapchat (viewOnce: false). Geprüft wird über das DevTools-Protokoll:
 *
 *  - MeshUp-Chat: die Eins in der Bildunterschrift; an = Feld gesperrt („ohne Bildunterschrift“), Hinweis darüber, „Original“
 *    gesperrt und auf „Hoch“ gestellt; „sendMedia“ geht mit viewOnce: true und ohne Bildunterschrift ans Handy,
 *  - Netz-Chats je netCaps: WhatsApp Foto und Video mit Schalter (Video geht mit viewOnce), Signal nur das Foto, Snapchat keiner,
 *  - zwei Teile: kein Schalter; ohne Schalter geht viewOnce nicht mit,
 *  - ältere Handy-App (Stufe 47): kein Schalter.
 *
 *   node tools/viewonce-e2e.js [--dir <absoluter Datenordner>] [--port 47558] [--debug-port 9558] [--shots <Ordner>]
 */
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawn } = require('node:child_process');
const { KeyPair } = require('../src/main/noise');
const { connectPhone, parsePairing, demoHandler, demoPng } = require('./phone-sim');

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

/** Seite der Oberfläche über das DevTools-Protokoll (wie in netrich-e2e.js). */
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

/** Netz-Chats, wie DesktopApi sie ab Stufe 48 liefert (netCaps mit viewOnce/viewOnceKinds). */
function netChats(now) {
  const base = (id, title, network, netLabel, netCaps) => ({
    id,
    title,
    group: false,
    network,
    netLabel,
    netKind: 'dm',
    peerKey: null,
    avatarId: null,
    lastText: 'Hallo',
    lastKind: 0,
    lastOutgoing: false,
    lastStatus: 3,
    lastTime: now - 60000,
    unread: 0,
    muted: false,
    pinned: true,
    favorite: false,
    online: false,
    status: null,
    typing: false,
    netCaps,
  });
  const caps = { reply: true, react: true, edit: true, delete: true, poll: true, location: true, cards: true, images: true, videos: true, audio: true, voice: true, files: true, typing: true };
  return [
    base('x:ac8bed5d:wa', 'Oma Gerda', 'whatsapp', 'WhatsApp', { ...caps, viewOnce: true, viewOnceKinds: ['image', 'video'] }),
    base('x:ac8bed5d:sg', 'Mia Signal', 'signal', 'Signal', { ...caps, viewOnce: true, viewOnceKinds: ['image'] }),
    base('x:ac8bed5d:sc', 'Lucas Snap', 'snapchat', 'Snapchat', { ...caps, viewOnce: false }),
  ];
}

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-viewonce-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47558));
  const debugPort = Number(arg('debug-port', 9558));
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
    const nets = netChats(Date.now());
    // Der Simulator prüft viewOnce an „sendMedia“ gegen die netCaps dieser Chats (wie DesktopViewOnce.choice).
    demo.extraChats.push(...nets);
    const handler = async (req) => {
      if ((req.t === 'open' || req.t === 'more') && nets.some((c) => c.id === req.chat)) return { chat: req.chat, messages: [] };
      const r = await demo(req);
      if (req.t === 'chats') return { chats: [...nets, ...r.chats] };
      return r;
    };
    phone = await connectPhone({
      address: `127.0.0.1:${port}`,
      desktopKey: link.key,
      identity: KeyPair.generate(),
      secret: link.secret,
      name: 'Simuliertes Handy',
      handler,
      features: { calls: 1, api: 48, appVersion: '0.1.sim48' },
    });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1200, height: 860, deviceScaleFactor: 1, mobile: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true && S.app?.phoneApi === 48'), 15000);
    await waitFor('Ladebildschirm weg', () => page.eval("!document.getElementById('boot') && S.chats.length > 0"), 15000);
    await page.eval('MeshMotion.setEnabled(false)');
    const png = demoPng(320, 240, [40, 120, 200]).toString('base64');

    /** Sendeansicht im Chat [chat] mit Teilen der Arten [kinds] (image bzw. video) öffnen. */
    const openView = async (chat, kinds) => {
      await page.eval('document.querySelector(".send-dialog")?.closeView?.()');
      await page.eval(`openChat(${JSON.stringify(chat)})`);
      await waitFor(`Chat ${chat} offen`, () => page.eval(`S.open === ${JSON.stringify(chat)}`));
      await page.eval(`(() => {
        const raw = atob(${JSON.stringify(png)});
        const bytes = Uint8Array.from(raw, (c) => c.charCodeAt(0));
        const items = ${JSON.stringify(kinds)}.map((k, i) => k === 'image'
          ? attachment({ bytes, name: 'bild' + i + '.png', size: bytes.length, mime: 'image/png', url: URL.createObjectURL(new Blob([bytes], { type: 'image/png' })) })
          : attachment({ bytes, name: 'clip' + i + '.mp4', size: bytes.length, mime: 'video/mp4', url: URL.createObjectURL(new Blob([bytes], { type: 'video/mp4' })) }));
        openSendView({ items });
      })()`);
      await waitFor('Sendeansicht offen', () => page.eval("!!document.querySelector('.send-dialog .sd-capbox')"));
    };
    const toggle = () =>
      page.eval(`(() => { const b = document.querySelector('.send-dialog .sd-vo'); return b ? { shown: !b.hidden, on: b.getAttribute('aria-checked') === 'true', label: b.getAttribute('aria-label') } : null; })()`);
    const send = async () => {
      const before = demo.mediaSends.length;
      await page.eval("document.querySelector('.send-dialog .sd-send .send').click()");
      await waitFor('sendMedia am Handy', () => demo.mediaSends.length > before, 10000);
      return demo.mediaSends.at(-1);
    };

    // ------------------------------------------------------------ MeshUp-Chat
    await openView('aa11', ['image']);
    let t = await toggle();
    check('MeshUp-Chat: die Eins in der Bildunterschrift', t?.shown === true && t.on === false && t.label === 'Als „Einmal ansehen“ senden', JSON.stringify(t));
    // Bildunterschrift tippen, „Original“ wählen – dann einschalten.
    await page.eval("(() => { const c = document.querySelector('.send-dialog .sd-caption'); c.value = 'geheim'; c.dispatchEvent(new Event('input', { bubbles: true })); })()");
    await page.eval("[...document.querySelectorAll('.send-dialog .sd-quality button')].at(-1).click()");
    await page.eval("document.querySelector('.send-dialog .sd-vo').click()");
    t = await toggle();
    const state = await page.eval(`(() => {
      const v = document.querySelector('.send-dialog');
      const c = v.querySelector('.sd-caption');
      const q = [...v.querySelectorAll('.sd-quality button')];
      const note = v.querySelector('.sd-note');
      return { disabled: c.disabled, value: c.value, placeholder: c.placeholder, note: note && !note.hidden ? note.textContent : '',
        originalDisabled: q.at(-1).disabled, on: q.find((b) => b.classList.contains('on'))?.textContent, emojiHidden: v.querySelector('.sd-emoji')?.hidden };
    })()`);
    check('An: „Einmal ansehen“ ist an', t?.on === true && t.label === '„Einmal ansehen“ ist an', JSON.stringify(t));
    check('An: Bildunterschrift gesperrt und leer, Platzhalter wie in der App', state.disabled && state.value === '' && state.placeholder === 'Bei „Einmal ansehen“ ohne Bildunterschrift', JSON.stringify(state));
    check('An: Hinweis über der Bildunterschrift', /nur einmal öffnen/.test(state.note || ''), state.note);
    check('An: Foto nie im Original – „Original“ gesperrt, „Hoch“ gewählt', state.originalDisabled && state.on === 'Hoch', JSON.stringify(state));
    await page.shot(shots, 'viewonce-desktop-01-an');
    await page.shot(shots, 'viewonce-desktop-01-an', true);
    let sent = await send();
    check(
      'MeshUp-Chat: sendMedia mit viewOnce, ohne Bildunterschrift, Qualität „high“',
      sent.chat === 'aa11' && sent.viewOnce === true && sent.items.length === 1 && sent.items[0].caption === null && sent.quality === 'high',
      JSON.stringify({ chat: sent.chat, viewOnce: sent.viewOnce, quality: sent.quality, items: sent.items.map((i) => ({ as: i.as, caption: i.caption })) }),
    );

    // Zwei Teile: kein Schalter.
    await openView('aa11', ['image', 'image']);
    t = await toggle();
    check('Zwei Teile: kein Schalter', t?.shown === false, JSON.stringify(t));

    // ------------------------------------------------------------ Netz-Chats je netCaps
    await openView('x:ac8bed5d:wa', ['video']);
    t = await toggle();
    check('WhatsApp (viewOnce: true): Schalter am Video', t?.shown === true, JSON.stringify(t));
    await page.eval("document.querySelector('.send-dialog .sd-vo').click()");
    sent = await send();
    check('WhatsApp: Video geht mit viewOnce ans Handy', sent.chat === 'x:ac8bed5d:wa' && sent.viewOnce === true && sent.items[0].as === 'video', JSON.stringify({ chat: sent.chat, viewOnce: sent.viewOnce }));
    await openView('x:ac8bed5d:wa', ['image']);
    check('WhatsApp: Schalter am Foto', (await toggle())?.shown === true);
    await page.shot(shots, 'viewonce-desktop-02-whatsapp');

    await openView('x:ac8bed5d:sg', ['image']);
    check('Signal (viewOnceKinds ["image"]): Schalter am Foto', (await toggle())?.shown === true);
    await openView('x:ac8bed5d:sg', ['video']);
    check('Signal: kein Schalter am Video', (await toggle())?.shown === false);

    await openView('x:ac8bed5d:sc', ['image']);
    check('Snapchat (viewOnce: false): kein Schalter', (await toggle())?.shown === false);
    sent = await send();
    check('Ohne Schalter: sendMedia ohne viewOnce', sent.chat === 'x:ac8bed5d:sc' && sent.viewOnce === false, JSON.stringify({ chat: sent.chat, viewOnce: sent.viewOnce }));

    // ------------------------------------------------------------ Ältere Handy-App
    await page.eval('S.app.phoneApi = 47');
    await openView('aa11', ['image']);
    check('Ältere Handy-App (Stufe 47): kein Schalter', (await toggle())?.shown === false);
    await page.eval('S.app.phoneApi = 48');
    await page.eval('document.querySelector(".send-dialog")?.closeView?.()');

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
