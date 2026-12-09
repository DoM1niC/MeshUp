'use strict';

/**
 * Ende-zu-Ende-Test für den Proxy am Computer (main/proxynet.js, renderer/proxy.js): MeshUp startet unsichtbar mit einem
 * eingeschalteten SOCKS5-Proxy (proxy.json im eigenen Datenordner) und „Computer unterwegs“ an einem echten Mesh-Node
 * (relay/src, im Prozess) unter einem Namen, den nur der Testproxy kennt (node.test). Geprüft wird:
 *   - der Computer meldet sich über den Proxy am Node an (der Proxy sieht den Namen, kein DNS am Computer);
 *   - Chromium geht über den Weiterleiter und den Proxy (Abruf über die Netzwerkschicht des Fensters, CDP
 *     Network.loadNetworkResource – wie ein Update-Abruf), mit Anmeldung am Weiterleiter;
 *   - Einstellungen → Proxy: Zeile in der Liste, Schalter, Felder, „Verbindung testen“ (Ergebnis mit dem Namen des Nodes);
 *   - ausschalten in der Oberfläche: gespeichert, der Node ist danach nicht erreichbar (den Namen gibt es nur beim Proxy) und
 *     über den Proxy geht nichts mehr; wieder an: zurück über den Proxy.
 *
 *   node tools/proxy-e2e.js [--dir <Ordner>] [--port 47627] [--debug-port 9485] [--keep] [--shots <Ordner>]
 *
 * --shots legt Bildschirmfotos der Seite ab (hell und dunkel).
 */
const fs = require('node:fs');
const path = require('node:path');
const http = require('node:http');
const { spawn } = require('node:child_process');
const { Relay } = require('../../relay/src/relay');
const { KeyPair: RelayKeyPair } = require('../../relay/src/noise');
const { startSocksProxy, listen } = require('../../relay/test/testproxy');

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

async function waitFor(what, fn, timeout = 10000, interval = 50) {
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

/** Seite der Oberfläche (bzw. mit main: der Hauptprozess über --inspect) über das DevTools-Protokoll. */
class Page {
  static async open(port, { main = false } = {}) {
    const target = await waitFor(
      main ? 'Hauptprozess' : 'Seite der Oberfläche',
      async () => (await (await fetch(`http://127.0.0.1:${port}/json/list`)).json()).find((t) => (main ? !!t.webSocketDebuggerUrl : t.type === 'page' && /index\.html$/.test(t.url))),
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
    ws.onmessage = (e) => {
      const m = JSON.parse(e.data);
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
    await this.eval("document.getElementById('boot')?.remove()");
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
 * Im Hauptprozess: ein unsichtbares Fenster lädt url (Chromium mit der Standardsitzung – die Oberfläche selbst darf wegen ihrer
 * CSP nichts laden), dazu, wohin die Sitzungen (Standard und electron-updater) Anfragen schicken würden.
 */
const CHROMIUM = (url) => `(async () => {
  const { BrowserWindow, session } = process.mainModule.require('electron');
  const w = new BrowserWindow({ show: false, webPreferences: { sandbox: true, contextIsolation: true } });
  let status = null;
  w.webContents.on('did-navigate', (_e, _url, code) => (status = code));
  let error = null;
  try {
    await w.loadURL(${JSON.stringify(url)});
  } catch (e) {
    error = e.message;
  }
  const text = error ? '' : await w.webContents.executeJavaScript('document.body.innerText');
  w.destroy();
  return { status, text, error, viaDefault: await session.defaultSession.resolveProxy(${JSON.stringify(url)}),
    viaUpdater: await session.fromPartition('electron-updater', { cache: false }).resolveProxy('https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/latest-linux.yml') };
})()`;

/** Einstellungen öffnen; page: null = Liste, 'proxy' = die Seite. */
const open = (page) => `(async () => {
  showSection('settings');
  openSettingsPage(${page ? `'${page}'` : 'null'});
  await new Promise((r) => setTimeout(r, 120));
  return true;
})()`;

const READ_ROW = `(() => {
  const row = [...document.querySelectorAll('#sidebar .set-row')].find((r) => r.dataset.icon === 'proxy');
  return row ? { title: row.querySelector('.set-title').textContent, sub: row.querySelector('.set-sub').textContent } : null;
})()`;

const READ_PAGE = `(() => {
  const toggle = document.querySelector('#sidebar .set-toggle input');
  const field = (n) => document.querySelector('#sidebar [data-proxy-field="' + n + '"]')?.value ?? null;
  const type = document.querySelector('#sidebar input[name="proxy-type"]:checked')?.value ?? null;
  return { title: document.querySelector('#sidebar .sub-head h2, #sidebar h2')?.textContent || '', checked: toggle?.checked ?? null,
    sub: toggle?.closest('.set-row').querySelector('.set-sub')?.textContent || '', type, host: field('host'), port: field('port'),
    result: document.querySelector('#sidebar .proxy-result')?.textContent || '' };
})()`;

async function main() {
  fs.mkdirSync(path.join(ROOT, 'build-test'), { recursive: true });
  const dir = path.resolve(arg('dir', null) || fs.mkdtempSync(path.join(ROOT, 'build-test', 'meshup-proxy-e2e-')));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47627));
  const debugPort = Number(arg('debug-port', 9485));
  const inspectPort = Number(arg('inspect-port', 9486));
  const shots = arg('shots', null);
  if (shots) fs.mkdirSync(shots, { recursive: true });

  const relay = new Relay({ identity: RelayKeyPair.generate(), name: 'e2e-node' });
  const nodePort = await relay.listen(0, '127.0.0.1');
  const socks = await startSocksProxy({ hosts: { 'node.test': '127.0.0.1', 'web.test': '127.0.0.1' } });
  const hits = [];
  const web = http.createServer((req, res) => {
    hits.push({ url: req.url, host: req.headers.host, proxyAuth: req.headers['proxy-authorization'] || null });
    res.writeHead(200, { 'content-type': 'text/plain; charset=utf-8' }).end('über den proxy');
  });
  const webPort = await listen(web);

  const data = path.join(dir, 'data');
  fs.mkdirSync(data, { recursive: true });
  // Gekoppelt (ohne verbundenes Handy), damit die Hauptansicht mit den Einstellungen erscheint; Proxy an.
  fs.writeFileSync(path.join(data, 'phone.json'), JSON.stringify({ key: 'ab'.repeat(32), name: 'Testhandy', pairedAt: Date.now(), lastSeen: Date.now() }));
  fs.writeFileSync(path.join(data, 'proxy.json'), JSON.stringify({ enabled: true, type: 'socks5', host: '127.0.0.1', port: socks.port, username: '' }));

  const env = { ...process.env };
  delete env.ELECTRON_RUN_AS_NODE;
  Object.assign(env, {
    MESHUP_HIDDEN: '1',
    MESHUP_NO_TRAY: '1',
    MESHUP_NO_UPDATE: '1',
    MESHUP_NO_DESKTOP_INTEGRATION: '1',
    MESHUP_DATA_DIR: data,
    MESHUP_PORT: String(port),
    MESHUP_RELAY: `node.test:${nodePort}`,
  });
  const logFile = path.join(dir, 'electron.log');
  const log = fs.createWriteStream(logFile);
  const child = spawn(require('electron'), [`--inspect=127.0.0.1:${inspectPort}`, ROOT, `--remote-debugging-port=${debugPort}`, '--lang=de'], { env, stdio: ['ignore', 'pipe', 'pipe'] });
  child.stdout.pipe(log);
  child.stderr.pipe(log);
  const exited = new Promise((resolve) => child.once('exit', resolve));
  let page = null;
  let main = null;
  try {
    page = await Page.open(debugPort);
    await waitFor('Oberfläche geladen', () => page.eval("document.readyState === 'complete' && !!window.meshupProxy"), 15000);

    // 1. Node nur über den Proxy.
    await waitFor('am Node angemeldet', () => relay.clients.size >= 1, 15000);
    check('Computer unterwegs: am Node angemeldet, über den Proxy', socks.seen.some((s) => s.host === 'node.test' && s.port === nodePort && s.atyp === 3), JSON.stringify(socks.seen));

    // 2. Chromium über Weiterleiter (mit Anmeldung über „login“) und Proxy.
    main = await Page.open(inspectPort, { main: true });
    const r = await main.eval(CHROMIUM(`http://web.test:${webPort}/chromium`));
    check('Chromium: Seite über den Weiterleiter und den Proxy geladen', r.status === 200 && r.text === 'über den proxy' && hits.some((h) => h.url === '/chromium' && h.host === `web.test:${webPort}`), JSON.stringify(r));
    check('… Sitzungen (Standard und electron-updater) zeigen auf den Weiterleiter', /^PROXY 127\.0\.0\.1:\d+$/.test(r.viaDefault) && r.viaUpdater === r.viaDefault, `${r.viaDefault} / ${r.viaUpdater}`);
    check('… beim Ziel ohne Zugangsdaten des Weiterleiters', hits.length > 0 && hits.every((h) => !h.proxyAuth));
    check('… der Proxy sah nur den Namen', socks.seen.some((s) => s.host === 'web.test' && s.atyp === 3));

    // 3. Oberfläche: Zeile in der Liste und die Seite.
    await waitFor('Seitenleiste', () => page.eval("!!document.getElementById('sidebar')"));
    await page.eval(open(null));
    const row = await waitFor('Zeile „Proxy“', () => page.eval(READ_ROW));
    check('Einstellungen: Zeile „Proxy“ mit Zustand', row.title === 'Proxy' && row.sub === `An – SOCKS5 · 127.0.0.1:${socks.port}`, JSON.stringify(row));
    await page.shot(shots, 'proxy-liste');
    await page.eval(open('proxy'));
    let st = await page.eval(READ_PAGE);
    check('Seite: Schalter an, SOCKS5, Server und Port', st.checked === true && st.type === 'socks5' && st.host === '127.0.0.1' && st.port === String(socks.port), JSON.stringify(st));
    check('Seite: Unterzeile nennt den Proxy', st.sub.includes(`127.0.0.1:${socks.port}`), st.sub);
    await page.eval("[...document.querySelectorAll('#sidebar .proxy-actions button')].find((b) => b.textContent.includes('Verbindung testen')).click()");
    st = await waitFor('Testergebnis', async () => {
      const s = await page.eval(READ_PAGE);
      return s.result && !s.result.startsWith('Verbinde') ? s : null;
    }, 20000);
    check('„Verbindung testen“: Node über den Proxy erreicht', /^Mesh-Node e2e-node über den Proxy erreicht \(\d+ ms\)$/.test(st.result), st.result);
    await page.shot(shots, 'proxy-seite');
    await page.shot(shots, 'proxy-seite', true);

    // 4. Aus in der Oberfläche: gespeichert, danach geht nichts mehr über den Proxy – und der Name ist direkt unbekannt.
    const before = socks.seen.length;
    await page.eval("document.querySelector('#sidebar .set-toggle input').click()");
    await waitFor('gespeichert: aus', () => JSON.parse(fs.readFileSync(path.join(data, 'proxy.json'), 'utf8')).enabled === false);
    st = await waitFor('Schalter aus', async () => {
      const s = await page.eval(READ_PAGE);
      return s.checked === false ? s : null;
    });
    check('Ausgeschaltet: gespeichert, Schalter aus', st.checked === false, st.sub);
    const toast = await waitFor('Hinweis', () => page.eval("document.getElementById('toast')?.textContent"));
    check('Hinweis nach dem Ausschalten', toast === 'Proxy aus – MeshUp verbindet sich direkt', toast);
    await waitFor('Node-Verbindung getrennt', () => relay.clients.size === 0, 10000);
    await sleep(2500);
    check('Aus: kein weiterer Weg über den Proxy, Node (nur beim Proxy bekannt) nicht erreichbar', socks.seen.length === before && relay.clients.size === 0, `${socks.seen.length - before} neue`);

    // 5. Wieder an: über den Proxy zurück.
    await page.eval("document.querySelector('#sidebar .set-toggle input').click()");
    await waitFor('gespeichert: an', () => JSON.parse(fs.readFileSync(path.join(data, 'proxy.json'), 'utf8')).enabled === true);
    await waitFor('wieder am Node', () => relay.clients.size >= 1, 70000, 200);
    check('Wieder an: zurück am Node, über den Proxy', socks.seen.length > before && socks.seen.at(-1).host === 'node.test');

    // 6. Aus: Chromium wieder wie das System (hier ohne Proxy-Einstellung: direkt).
    await page.eval("document.querySelector('#sidebar .set-toggle input').click()");
    await waitFor('gespeichert: aus', () => JSON.parse(fs.readFileSync(path.join(data, 'proxy.json'), 'utf8')).enabled === false);
    const direct = await main.eval(`process.mainModule.require('electron').session.defaultSession.resolveProxy('http://127.0.0.2:${webPort}/')`);
    check('Aus: Chromium nicht mehr über den Weiterleiter', !/^PROXY 127\.0\.0\.1/.test(direct), direct);
  } catch (e) {
    check('Ablauf', false, e.message);
  } finally {
    page?.close();
    main?.close();
    child.kill();
    await Promise.race([exited, sleep(5000)]);
    relay.close();
    socks.close();
    web.closeAllConnections();
    web.close();
    const failed = results.filter((r) => !r.ok);
    if (failed.length) console.log(`\nLog: ${logFile}\n${fs.readFileSync(logFile, 'utf8').split('\n').slice(-30).join('\n')}`);
    if (!process.argv.includes('--keep') && !failed.length) fs.rmSync(dir, { recursive: true, force: true });
    console.log(`\n${results.length - failed.length}/${results.length} bestanden`);
    process.exitCode = failed.length ? 1 : 0;
  }
}

main().catch((e) => {
  console.error(e);
  process.exit(1);
});
