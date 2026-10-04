'use strict';

/**
 * Ende-zu-Ende-Test von MeshUp im Browser ohne Emulator: ein lokaler Mesh-Node mit WebSocket (relay/src, im selben
 * Prozess), der Web-Build (tools/build-web.js) hinter einem kleinen HTTP-Server mit derselben strengen CSP wie auf
 * meshup.3xd.eu, ein unsichtbares Electron-Fenster, das ihn als gewöhnliche Webseite lädt (ohne Preload,
 * tools/web-e2e-window.js), und das simulierte Handy (phone-sim.js), das sich wie die App über den Node verbindet.
 *
 *   node tools/web-e2e.js [--dir <Datenordner>] [--http-port 47490] [--debug-port 9390] [--keep] [--shots <Ordner>]
 *
 * Geprüft: Kopplung per QR-Inhalt über den Node, Chatliste, Senden und Empfangen, Bild und Datei herunterladen,
 * Benachrichtigung, Weckruf über den Node, Neuladen → Verbindung wieder da (ohne Geheimnis), zweiter Tab
 * („hier verwenden“), Abmelden (Handy erfährt es, alles gelöscht, neuer Schlüssel).
 */
const fs = require('node:fs');
const http = require('node:http');
const path = require('node:path');
const zlib = require('node:zlib');
const crypto = require('node:crypto');
const { spawn } = require('node:child_process');
const { KeyPair } = require('../src/shared/noise');
const { connectPhone, phoneAtRelay, parsePairing, demoHandler, DemoFiles } = require('./phone-sim');
const { build } = require('./build-web');
const { Relay } = require('../../relay/src/relay');
const { KeyPair: RelayKeyPair } = require('../../relay/src/noise');
const { WakeProxy } = require('../../relay/src/wake');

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

async function waitFor(what, fn, timeout = 10000, interval = 100) {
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

/** Kleines PNG ohne Abhängigkeiten: [pixel](x, y) → [r, g, b]. */
function png(width, height, pixel) {
  const raw = Buffer.alloc((width * 3 + 1) * height);
  for (let y = 0; y < height; y++) {
    raw[y * (width * 3 + 1)] = 0;
    for (let x = 0; x < width; x++) raw.set(pixel(x, y), y * (width * 3 + 1) + 1 + x * 3);
  }
  const chunk = (type, data) => {
    const head = Buffer.alloc(8);
    head.writeUInt32BE(data.length, 0);
    head.write(type, 4, 'ascii');
    const crc = Buffer.alloc(4);
    crc.writeUInt32BE(zlib.crc32(Buffer.concat([head.subarray(4), data])) >>> 0, 0);
    return Buffer.concat([head, data, crc]);
  };
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(width, 0);
  ihdr.writeUInt32BE(height, 4);
  ihdr.set([8, 2, 0, 0, 0], 8);
  return Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), chunk('IHDR', ihdr), chunk('IDAT', zlib.deflateSync(raw)), chunk('IEND', Buffer.alloc(0))]);
}

/** Eine Seite über das DevTools-Protokoll. */
class Page {
  static async open(port, exclude = []) {
    const target = await waitFor(
      'Seite von MeshUp im Browser',
      async () => (await (await fetch(`http://127.0.0.1:${port}/json/list`)).json()).find((t) => t.type === 'page' && /\/web\//.test(t.url) && !exclude.includes(t.id)),
      30000,
      250,
    );
    const ws = new WebSocket(target.webSocketDebuggerUrl);
    await new Promise((resolve, reject) => {
      ws.onopen = resolve;
      ws.onerror = reject;
    });
    const page = new Page(ws, target.id);
    await page.send('Runtime.enable');
    await page.send('Page.enable');
    // Benachrichtigungen: kein echtes Fenster auf dem Bildschirm – mitschreiben und als erlaubt melden.
    await page.send('Page.addScriptToEvaluateOnNewDocument', {
      source: `(() => {
        window.__notes = [];
        class FakeNotification {
          constructor(title, options = {}) { this.title = title; this.options = options; window.__notes.push({ title, body: options.body, tag: options.tag, icon: options.icon }); }
          close() {}
          static requestPermission() { return Promise.resolve('granted'); }
        }
        FakeNotification.permission = 'granted';
        window.Notification = FakeNotification;
      })();`,
    });
    return page;
  }

  constructor(ws, id) {
    this.ws = ws;
    this.id = id;
    this.next = 1;
    this.pending = new Map();
    this.problems = [];
    ws.onmessage = (e) => {
      const m = JSON.parse(e.data);
      if (m.method === 'Runtime.consoleAPICalled' && m.params.type === 'error') {
        this.problems.push(`error: ${m.params.args.map((a) => a.value ?? a.description ?? '').join(' ')}`);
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

  async eval(expression, timeoutMs = 8000) {
    const r = await Promise.race([
      this.send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true }),
      sleep(timeoutMs).then(() => {
        throw new Error('Seite antwortet nicht');
      }),
    ]);
    if (r.exceptionDetails) throw new Error(r.exceptionDetails.exception?.description || r.exceptionDetails.text);
    return r.result.value;
  }

  async reload() {
    await this.send('Page.reload', { ignoreCache: true });
  }

  async shot(file) {
    if (!file) return;
    const r = await this.send('Page.captureScreenshot', { format: 'png' });
    fs.writeFileSync(file, Buffer.from(r.data, 'base64'));
  }

  close() {
    this.ws.close();
  }
}

/** Web-Build ausliefern wie auf meshup.3xd.eu: unter /web/, mit der strengen CSP (Mesh-Node hier lokal). */
function serveSite(dir, port, wsUrl) {
  const types = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8', '.css': 'text/css; charset=utf-8', '.png': 'image/png', '.svg': 'image/svg+xml', '.webmanifest': 'application/manifest+json' };
  const csp = `default-src 'self'; connect-src 'self' ${wsUrl.replace(/\/ws$/, '')}; img-src 'self' blob: data:; media-src 'self' blob:; worker-src 'self' blob:; frame-ancestors 'none'; base-uri 'none'; form-action 'none'`;
  const server = http.createServer((req, res) => {
    const url = new URL(req.url, 'http://x');
    if (url.pathname === '/web') {
      res.writeHead(301, { location: '/web/' });
      return res.end();
    }
    const rel = url.pathname.startsWith('/web/') ? url.pathname.slice(5) || 'index.html' : null;
    const file = rel && !rel.includes('..') ? path.join(dir, rel) : null;
    if (!file || !fs.existsSync(file) || !fs.statSync(file).isFile() || rel === 'README.md') {
      res.writeHead(404);
      return res.end();
    }
    res.writeHead(200, {
      'content-type': types[path.extname(file)] || 'application/octet-stream',
      'content-security-policy': csp,
      'x-content-type-options': 'nosniff',
      'referrer-policy': 'no-referrer',
      'cache-control': 'no-cache',
      ...(rel === 'sw.js' ? { 'service-worker-allowed': '/web/' } : {}),
    });
    return fs.createReadStream(file).pipe(res);
  });
  return new Promise((resolve) => server.listen(port, '127.0.0.1', () => resolve({ server, csp })));
}

async function main() {
  const dir = path.resolve(arg('dir', null) || fs.mkdtempSync(path.join(ROOT, 'build-test', 'web-e2e-')));
  fs.mkdirSync(dir, { recursive: true });
  const httpPort = Number(arg('http-port', 47490));
  const debugPort = Number(arg('debug-port', 9390));
  const shots = arg('shots', null) ? path.resolve(arg('shots')) : null;
  if (shots) fs.mkdirSync(shots, { recursive: true });
  const downloads = path.join(dir, 'downloads');
  fs.rmSync(downloads, { recursive: true, force: true });
  fs.mkdirSync(downloads, { recursive: true });

  // Mesh-Node mit WebSocket; Weckrufe an push.example.test landen hier statt im Netz.
  const wakes = [];
  const waker = new WakeProxy({
    hosts: ['push.example.test'],
    fetch: async (url, options) => {
      wakes.push({ url, method: options.method, urgency: options.headers.Urgency });
      return new Response(null, { status: 201 });
    },
  });
  const relay = new Relay({ identity: RelayKeyPair.generate(), name: 'e2e-node', waker });
  const relayPort = await relay.listen(0, '127.0.0.1');
  const wsPort = await relay.listenWs(0, '127.0.0.1', { origins: [`http://127.0.0.1:${httpPort}`] });
  const wsUrl = `ws://127.0.0.1:${wsPort}/ws`;

  const site = path.join(dir, 'site');
  const built = await build({ out: site, relay: 'wss://mesh-node1.3xd.eu/ws', minify: false });
  const { server, csp } = await serveSite(site, httpPort, wsUrl);
  check('Web-Build und Auslieferung mit strenger CSP', built.files.includes('app.js') && built.files.includes('sw.js'), csp);

  const log = fs.createWriteStream(path.join(dir, 'electron.log'));
  const env = { ...process.env, MESHUP_HIDDEN: '1', MESHUP_NO_TRAY: '1' };
  delete env.ELECTRON_RUN_AS_NODE;
  const pageUrl = `http://127.0.0.1:${httpPort}/web/?relay=${encodeURIComponent(wsUrl)}`;
  const electron = spawn(require('electron'), [path.join(__dirname, 'web-e2e-window.js'), '--url', pageUrl, '--dir', path.join(dir, 'electron'), '--downloads', downloads, '--cdp-port', String(debugPort)], { env, stdio: ['pipe', 'pipe', 'pipe'] });
  const electronOut = [];
  electron.stdout.on('data', (d) => {
    electronOut.push(d.toString());
    log.write(d);
  });
  electron.stderr.pipe(log);

  // Handy: Demo-Chats plus ein Chat mit Bild und Datei.
  const base = demoHandler();
  const { chats } = await base({ t: 'chats' });
  chats.unshift({ id: 'web1', title: 'Web-Test', group: false, peerKey: 'e5'.repeat(32), avatarId: null, lastText: 'Bild und Datei', lastKind: 0, lastOutgoing: false, lastStatus: 3, lastTime: Date.now(), unread: 0, muted: false, pinned: false, favorite: false, online: true, status: 'online', typing: false });
  const image = png(64, 48, (x, y) => [x * 4, y * 5, 200]);
  const fileBytes = crypto.randomBytes(2 * 1024 * 1024 + 12345);
  const files = new DemoFiles();
  files.add('f1', { bytes: fileBytes, name: 'Bericht.pdf', mime: 'application/pdf' });
  const msg = (id, o) => ({ id, outgoing: false, sender: 'Web-Test', senderKey: 'e5'.repeat(32), kind: 0, text: '', time: Date.now() - 60000, status: 3, deleted: false, forwarded: false, system: false, image: null, voice: null, file: null, link: null, location: null, reply: null, reactions: [], ...o });
  const webMessages = [msg('w1', { text: 'Hallo Browser!' }), msg('img1', { kind: 1, image: { w: 64, h: 48 } }), msg('f1', { kind: 5, file: files.json('f1') })];
  const sent = [];
  const handler = async (req) => {
    const r = await files.handle(req);
    if (r !== undefined) return r;
    if (req.t === 'open' && req.chat === 'web1') return { chat: 'web1', messages: webMessages };
    if (req.t === 'media' && req.message === 'img1') return { mime: 'image/png', data: image.toString('base64') };
    if (req.t === 'send') {
      sent.push(req);
      webMessages.push(msg(`s${sent.length}`, { outgoing: true, sender: 'Du', text: req.text, time: Date.now(), status: 1 }));
    }
    return base(req);
  };
  const phoneKeys = KeyPair.generate();
  const features = { api: 9, calls: 1, appVersion: '0.1.web-e2e', push: 'https://push.example.test/upE2E?up=1' };
  let phone = null;
  let conn = null;

  /** Handy durch den Node mit dem Browser verbinden (wie DesktopBridge über RelayTransport). */
  const connect = async (desktopKey, secret) => {
    const socket = await phone.tunnel(desktopKey.toString('hex'));
    conn = await connectPhone({ socket, desktopKey, identity: phoneKeys, secret, name: 'Annas Handy', handler, features });
    conn.send({ t: 'event', e: 'chats', chats });
    return conn;
  };

  let page = null;
  let second = null;
  try {
    page = await Page.open(debugPort);
    await page.reload(); // erst jetzt greift der Ersatz für Benachrichtigungen
    const st = await waitFor('QR-Code', () => page.eval(`window.meshup.state().then((s) => s.paired === false && s.relay.state === 'online' && s)`), 20000);
    check('Kopplungsseite mit QR-Code, Mesh-Node erreichbar', /^data:image\/svg\+xml/.test(st.pairing.qr) && (await page.eval(`document.querySelector('.qr img')?.src.startsWith('data:image/svg+xml')`)), `${st.name} · ${st.relay.label}`);
    const notes = await page.eval(`[...document.querySelectorAll('.pair-web .pair-note')].map((n) => n.textContent)`);
    check('Hinweise im Browser: Mesh-Node, aktuelle App, Herkunft des Codes', notes.length === 3 && notes[2].includes(`http://127.0.0.1:${httpPort}`), notes.join(' | ').slice(0, 160));
    await page.shot(shots && path.join(shots, 'web-1-kopplung.png'));
    const pairing = parsePairing(st.pairing.uri);
    check('QR-Inhalt: ohne Adressen, über den Node (r=1)', pairing.relay && pairing.addresses.length === 0 && /^Browser \(/.test(pairing.name), st.pairing.uri.replace(/s=[^&]+/, 's=…'));
    const firstKey = pairing.key.toString('hex');
    const identity = await page.eval(`new Promise((resolve) => { const r = indexedDB.open('meshup-web'); r.onsuccess = () => { const g = r.result.transaction('kv').objectStore('kv').get('identity'); g.onsuccess = () => resolve({ extractable: g.result?.extractable, cryptoKey: !!g.result?.cryptoKey, keyExtractable: g.result?.cryptoKey?.extractable ?? null }); }; })`);
    check('Schlüssel nicht exportierbar in IndexedDB (WebCrypto X25519)', identity.cryptoKey && identity.extractable === false && identity.keyExtractable === false, JSON.stringify(identity));

    // Kopplung: Das Handy ist am Node, fragt einen Tunnel an und koppelt mit dem Geheimnis aus dem QR-Code.
    phone = await phoneAtRelay({ host: '127.0.0.1', port: relayPort, identity: phoneKeys, watch: [firstKey] });
    await connect(pairing.key, pairing.secret);
    await waitFor('Hauptansicht', () => page.eval(`S.layout === 'main' && S.app.connected && document.querySelectorAll('#chat-list .chat-row').length >= ${chats.length}`), 15000);
    check('Kopplung über den Mesh-Node', true, `Handy ${(await page.eval('S.app.phone.name'))}`);
    const titles = await page.eval(`[...document.querySelectorAll('#chat-list .chat-row .title')].map((e) => e.textContent).join(' | ')`);
    check('Chatliste vom Handy', chats.every((c) => titles.includes(c.title)), titles.slice(0, 120));
    await page.shot(shots && path.join(shots, 'web-2-chatliste.png'));

    // Senden und Empfangen.
    await page.eval(`openChat('web1')`);
    await waitFor('Chat offen', () => page.eval(`S.open === 'web1' && S.msgs.length >= 3 && !!document.getElementById('input')`));
    await page.eval(`(() => { const i = document.getElementById('input'); i.value = 'Hallo aus dem Browser 👋'; i.dispatchEvent(new Event('input', { bubbles: true })); i.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true })); })()`);
    await waitFor('Senden am Handy', () => sent.some((r) => r.chat === 'web1' && r.text === 'Hallo aus dem Browser 👋'));
    check('Senden: Text kommt am Handy an', true, JSON.stringify(sent.at(-1)));
    const incoming = msg('in1', { text: 'Antwort vom Handy 📱', time: Date.now() });
    webMessages.push(incoming);
    conn.send({ t: 'event', e: 'messages', chat: 'web1', messages: webMessages });
    await waitFor('Empfangene Nachricht', () => page.eval(`document.querySelector('#messages')?.textContent.includes('Antwort vom Handy 📱') || [...document.querySelectorAll('.msg')].some((m) => m.textContent.includes('Antwort vom Handy 📱'))`));
    check('Empfangen: Nachricht vom Handy erscheint', true);
    await page.shot(shots && path.join(shots, 'web-3-chat.png'));

    // Benachrichtigung: neue ungelesene Nachricht in einem anderen Chat.
    const lucas = chats.find((c) => c.id === 'aa11');
    conn.send({ t: 'event', e: 'chats', chats: chats.map((c) => (c.id === 'aa11' ? { ...c, unread: 1, lastText: 'Bist du da?' } : c)) });
    const note = await waitFor('Benachrichtigung', () => page.eval(`window.__notes.find((n) => n.body === 'Bist du da?')`));
    check('Benachrichtigung (Notification API)', note.title === lucas.title, JSON.stringify(note));

    // Bild herunterladen: „Speichern unter …“ am Bild.
    await page.eval(`saveMessageFile(S.msgs.find((m) => m.id === 'img1'))`);
    const imgFile = await waitFor('Bild im Download-Ordner', () => fs.readdirSync(downloads).find((f) => /^MeshUp_.*\.jpg$/.test(f) && electronOut.join('').includes(`DOWNLOAD completed ${f}`)), 10000);
    check('Bild herunterladen (Blob, Download)', fs.readFileSync(path.join(downloads, imgFile)).equals(image), `${imgFile}, ${image.length} Byte`);
    // Datei in Stücken (2 MiB) vom Handy und speichern.
    await page.eval(`saveMessageFile(S.msgs.find((m) => m.id === 'f1'))`);
    await waitFor('Datei im Download-Ordner', () => electronOut.join('').includes('DOWNLOAD completed Bericht.pdf'), 20000);
    check('Datei in Stücken herunterladen', fs.readFileSync(path.join(downloads, 'Bericht.pdf')).equals(fileBytes), `${fileBytes.length} Byte, ${files.log.filter((l) => l.t === 'fileChunk').length} Stücke`);

    // Entwurf bleibt über das Neuladen (localStorage).
    await page.eval(`(() => { const i = document.getElementById('input'); i.value = 'Entwurf 📝'; i.dispatchEvent(new Event('input', { bubbles: true })); })()`);
    await page.eval(`openChat('aa11')`);
    await sleep(500);

    // Neuladen: Die Seite meldet sich wieder am Node an, das Handy sieht das und verbindet sich ohne Geheimnis.
    conn.close();
    await page.reload();
    await waitFor('Browser wieder am Node', () => phone.online.has(firstKey) || false, 20000);
    await waitFor('Kein Handy verbunden', () => page.eval(`window.meshup.state().then((s) => s.paired && s.relay.state === 'online')`), 15000);
    await connect(pairing.key, null);
    await waitFor('Wieder verbunden', () => page.eval(`S.layout === 'main' && S.app.connected`), 15000);
    const keyAfter = (await page.eval(`window.meshup.state().then((s) => s.pairing.uri)`)).match(/k=([^&]+)/)[1];
    check('Neuladen → Verbindung wieder da (gleicher Schlüssel, ohne Geheimnis)', Buffer.from(keyAfter, 'base64url').toString('hex') === firstKey);
    const draft = await page.eval(`(openChat('web1'), new Promise((r) => setTimeout(() => r(document.getElementById('input')?.value), 800)))`);
    check('Entwurf übersteht das Neuladen', draft === 'Entwurf 📝', JSON.stringify(draft));

    // Weckruf über den Node: Handy ganz weg (nicht am Node) → „Handy wecken“.
    conn.close();
    phone.close();
    await waitFor('Handy weg', () => page.eval(`window.meshup.state().then((s) => !s.connected && !s.relay.phoneOnline && s.canWake)`), 15000);
    await page.eval(`document.querySelector('.offline .link-btn')?.click()`);
    await waitFor('Weckruf am Push-Server', () => wakes.length > 0, 15000);
    check('Weckruf über den Mesh-Node (CSP erlaubt keinen direkten POST)', wakes[0].url === features.push && wakes[0].urgency === 'high', JSON.stringify(wakes[0]));
    await page.shot(shots && path.join(shots, 'web-4-weckruf.png'));
    phone = await phoneAtRelay({ host: '127.0.0.1', port: relayPort, identity: phoneKeys, watch: [firstKey] });
    await phone.waitOnline(firstKey);
    await connect(pairing.key, null);
    await waitFor('Wieder verbunden nach Weckruf', () => page.eval(`S.app.connected`), 15000);

    // Zweiter Tab: zeigt den Hinweis, „Hier verwenden“ übernimmt; der erste zeigt dann den Hinweis.
    electron.stdin.write('open\n');
    second = await Page.open(debugPort, [page.id]);
    const cover = await waitFor('Hinweis im zweiten Tab', () => second.eval(`document.querySelector('.web-cover h2')?.textContent`), 15000);
    check('Zweiter Tab: „in anderem Tab geöffnet“', /anderen Tab|another tab/.test(cover), cover);
    await second.shot(shots && path.join(shots, 'web-5-zweiter-tab.png'));
    await second.eval(`document.querySelector('.web-cover button').click()`);
    await waitFor('Erster Tab gibt ab', () => page.eval(`!!document.querySelector('.web-cover') && !S.app.connected || !!document.querySelector('.web-cover')`), 15000);
    await waitFor('Erste Verbindung zu', () => conn.closed.then(() => true), 10000);
    await waitFor('Zweiter Tab am Node', () => second.eval(`window.meshup.state().then((s) => s.relay.state === 'online')`), 15000);
    await phone.waitOnline(firstKey);
    await connect(pairing.key, null);
    await waitFor('Zweiter Tab verbunden', () => second.eval(`S.layout === 'main' && S.app.connected`), 15000);
    check('„Hier verwenden“: zweiter Tab übernimmt die Verbindung', await page.eval(`!!document.querySelector('.web-cover')`));

    // Abmelden im zweiten Tab: Das Handy erfährt es, alles gelöscht, neuer Schlüssel.
    await second.eval(`document.querySelector('.side-head .icon-btn:last-child').click()`);
    await second.eval(`[...document.querySelectorAll('.menu button')].find((b) => /Abmelden|Log out/.test(b.textContent)).click()`);
    const dialogText = await second.eval(`document.querySelector('.dialog p')?.textContent`);
    await second.shot(shots && path.join(shots, 'web-6-abmelden.png'));
    await second.eval(`window.__vorAbmelden = true; document.querySelector('.dialog .buttons .danger').click()`);
    await conn.closed;
    check('Abmelden: Handy bekommt {t: unlinked}', conn.unlinkedByComputer, dialogText?.slice(0, 80));
    const after = await waitFor('Neue Kopplungsseite', () => second.eval(`!window.__vorAbmelden && window.meshup?.state && window.meshup.state().then((s) => !s.paired && s.relay.state === 'online' && s.pairing.uri)`), 20000);
    const newKey = Buffer.from(after.match(/k=([^&]+)/)[1], 'base64url').toString('hex');
    const left = await second.eval(`({ storage: localStorage.length, drafts: localStorage.getItem('meshup.drafts') })`);
    check('Abmelden: neuer Schlüssel, nichts mehr gespeichert', newKey !== firstKey && !left.drafts, `localStorage ${left.storage} Einträge`);

    const problems = [...page.problems, ...second.problems].filter((p) => !/Verbindung abgelehnt|Service Worker/.test(p));
    check('Keine Fehler in der Seite', problems.length === 0, problems.slice(0, 3).join(' | '));
  } catch (e) {
    check('Ablauf', false, e.message);
    await page?.shot(path.join(dir, 'fehler.png')).catch(() => {});
  } finally {
    page?.close();
    second?.close();
    conn?.close();
    phone?.close();
    electron.stdin.write('quit\n');
    setTimeout(() => electron.kill(), 3000).unref();
    server.close();
    relay.close();
  }
  const failed = results.filter((r) => !r.ok);
  console.log(`\n${results.length - failed.length}/${results.length} Prüfungen bestanden`);
  if (!process.argv.includes('--keep') && !failed.length && !arg('dir', null)) fs.rmSync(dir, { recursive: true, force: true });
  process.exit(failed.length ? 1 : 0);
}

main().catch((e) => {
  console.error(e);
  process.exit(1);
});
