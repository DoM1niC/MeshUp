'use strict';

/**
 * Werkzeuge für Tests von MeshUp im Browser (web-e2e.js, web-live.js): Web-Build ausliefern wie auf meshup.3xd.eu
 * (mit strenger CSP), ein unsichtbares Electron-Fenster als gewöhnliche Webseite starten (web-e2e-window.js) und
 * die Seite über das DevTools-Protokoll steuern.
 */
const fs = require('node:fs');
const http = require('node:http');
const path = require('node:path');
const zlib = require('node:zlib');
const { spawn } = require('node:child_process');

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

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
  /** Seite unter /web/ finden (ohne die in exclude); notifications: Benachrichtigungen mitschreiben statt zeigen. */
  static async open(port, { exclude = [], notifications = true } = {}) {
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
    if (notifications) {
      // Kein echtes Fenster auf dem Bildschirm des Nutzers – mitschreiben und als erlaubt melden.
      await page.send('Page.addScriptToEvaluateOnNewDocument', {
        source: `(() => {
          window.__notes = [];
          window.__closed = [];
          class FakeNotification {
            constructor(title, options = {}) { this.title = title; this.options = options; window.__notes.push({ title, body: options.body, tag: options.tag, icon: options.icon, renotify: options.renotify }); }
            close() { window.__closed.push(this.options.tag || null); this.onclose?.(); }
            static requestPermission() { return Promise.resolve('granted'); }
          }
          FakeNotification.permission = 'granted';
          window.Notification = FakeNotification;
          // Verstöße gegen die CSP mitschreiben (stehen sonst nur im Log des Browsers).
          window.__csp = [];
          document.addEventListener('securitypolicyviolation', (e) => window.__csp.push(e.violatedDirective + ' ' + e.blockedURI));
        })();`,
      });
    }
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

/**
 * CSP wie für https://meshup.3xd.eu/web/ (meshup_landing: server.js, web/README.md) – mit dem Mesh-Node relayOrigin, ohne
 * upgrade-insecure-requests (hier läuft alles über http://127.0.0.1 und ws://).
 */
function cspFor(relayOrigin) {
  return `default-src 'none'; script-src 'self' 'wasm-unsafe-eval'; style-src 'self'; img-src 'self' blob: data:; font-src 'self'; manifest-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'; connect-src 'self' ${relayOrigin}; worker-src 'self' blob:; media-src 'self' blob:`;
}

/** Web-Build ausliefern wie auf meshup.3xd.eu: unter /web/, mit der strengen CSP (Mesh-Node wsUrl). */
function serveSite(dir, port, wsUrl, host = '127.0.0.1') {
  const types = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8', '.css': 'text/css; charset=utf-8', '.png': 'image/png', '.svg': 'image/svg+xml', '.webmanifest': 'application/manifest+json', '.json': 'application/json', '.woff2': 'font/woff2', '.txt': 'text/plain; charset=utf-8', '.mjs': 'text/javascript; charset=utf-8', '.wasm': 'application/wasm' };
  const csp = cspFor(new URL(wsUrl).origin);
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
    });
    return fs.createReadStream(file).pipe(res);
  });
  return new Promise((resolve) => server.listen(port, host, () => resolve({ server, csp })));
}

/**
 * Unsichtbares Electron-Fenster mit der Seite (web-e2e-window.js). dir: eigener Datenordner (absolut), downloads:
 * Ordner für Downloads, log: Datei für die Ausgabe. open() öffnet ein weiteres Fenster (zweiter Tab).
 */
function startWindow({ url, dir, downloads, cdpPort, log }) {
  const env = { ...process.env, MESHUP_HIDDEN: '1', MESHUP_NO_TRAY: '1' };
  delete env.ELECTRON_RUN_AS_NODE;
  const child = spawn(require('electron'), [path.join(__dirname, 'web-e2e-window.js'), '--url', url, '--dir', dir, '--downloads', downloads, '--cdp-port', String(cdpPort)], { env, stdio: ['pipe', 'pipe', 'pipe'] });
  const out = [];
  const logStream = log ? fs.createWriteStream(log) : null;
  child.stdout.on('data', (d) => {
    out.push(d.toString());
    logStream?.write(d);
  });
  if (logStream) child.stderr.pipe(logStream);
  return {
    child,
    output: () => out.join(''),
    open: () => child.stdin.write('open\n'),
    quit: () => {
      child.stdin.write('quit\n');
      setTimeout(() => child.kill(), 3000).unref();
    },
  };
}

module.exports = { Page, serveSite, startWindow, cspFor, waitFor, sleep, png };
