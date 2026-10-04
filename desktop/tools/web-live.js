'use strict';

/**
 * MeshUp im Browser mit eigenem Mesh-Node zum Ausprobieren – mit einem echten Handy oder dem Emulator, ohne etwas
 * zu deployen: startet einen Mesh-Node (relay/src, TCP für das Handy, WebSocket für den Browser), baut die Seite und
 * liefert sie mit der strengen CSP unter http://127.0.0.1:<http-port>/web/ aus.
 *
 *   node tools/web-live.js [--relay-port 47580] [--ws-port 47583] [--http-port 47590] [--host ::] [--dir <Ordner>]
 *                          [--window --cdp-port 9391]   (Seite unsichtbar in Electron, steuerbar über HTTP)
 *
 * Am Handy unter Einstellungen → Mesh-Nodes die Adresse dieses Rechners mit --relay-port eintragen (Emulator:
 * 10.0.2.2:47580), dann im Browser die angezeigte Adresse öffnen und den QR-Code scannen.
 *
 * Mit --window läuft die Seite unsichtbar in Electron (wie in web-e2e.js), gesteuert über http://127.0.0.1:<http-port+1>:
 *   GET  /state            Zustand der Seite (window.meshup.state())
 *   POST /run              Rumpf = JavaScript (in der Seite ausgeführt), Antwort = Ergebnis als JSON
 *   GET  /shot?file=<Pfad> Bildschirmfoto der Seite (absoluter Pfad)
 *   POST /quit
 */
const fs = require('node:fs');
const http = require('node:http');
const os = require('node:os');
const path = require('node:path');
const { build } = require('./build-web');
const { Page, serveSite, startWindow } = require('./web-harness');
const { Relay } = require('../../relay/src/relay');
const { KeyPair } = require('../../relay/src/noise');

const ROOT = path.join(__dirname, '..');
const arg = (name, fallback) => {
  const i = process.argv.indexOf(`--${name}`);
  return i >= 0 ? process.argv[i + 1] : fallback;
};

async function main() {
  const dir = path.resolve(arg('dir', path.join(ROOT, 'build-test', 'web-live')));
  fs.mkdirSync(dir, { recursive: true });
  const relayPort = Number(arg('relay-port', 47580));
  const wsPort = Number(arg('ws-port', 47583));
  const httpPort = Number(arg('http-port', 47590));
  const host = arg('host', '::');

  const relay = new Relay({ identity: KeyPair.generate(), name: 'web-live', log: (m) => console.log(`[Node] ${m}`) });
  await relay.listen(relayPort, host);
  await relay.listenWs(wsPort, '127.0.0.1', { origins: [`http://127.0.0.1:${httpPort}`, `http://localhost:${httpPort}`] });
  const wsUrl = `ws://127.0.0.1:${wsPort}/ws`;
  const site = path.join(dir, 'site');
  await build({ out: site, relay: wsUrl });
  await serveSite(site, httpPort, wsUrl);
  const url = `http://127.0.0.1:${httpPort}/web/?relay=${encodeURIComponent(wsUrl)}`;
  const lan = Object.values(os.networkInterfaces()).flat().filter((a) => a && a.family === 'IPv4' && !a.internal).map((a) => `${a.address}:${relayPort}`);
  console.log(`Mesh-Node: TCP ${host}:${relayPort} (Handy: ${[...lan, `Emulator 10.0.2.2:${relayPort}`].join(', ')}), WebSocket ${wsUrl}`);
  console.log(`MeshUp im Browser: ${url}`);

  if (!process.argv.includes('--window')) return;
  const cdpPort = Number(arg('cdp-port', 9391));
  const downloads = path.join(dir, 'downloads');
  fs.mkdirSync(downloads, { recursive: true });
  const win = startWindow({ url, dir: path.join(dir, 'electron'), downloads, cdpPort, log: path.join(dir, 'electron.log') });
  const page = await Page.open(cdpPort);
  await page.reload();
  const control = http.createServer(async (req, res) => {
    const reply = (status, body) => {
      res.writeHead(status, { 'content-type': 'application/json; charset=utf-8' });
      res.end(JSON.stringify(body));
    };
    try {
      const u = new URL(req.url, 'http://x');
      if (u.pathname === '/state') return reply(200, await page.eval('window.meshup.state()', 15000));
      if (u.pathname === '/shot') {
        await page.shot(path.resolve(u.searchParams.get('file')));
        return reply(200, { ok: true });
      }
      if (u.pathname === '/run' && req.method === 'POST') {
        const chunks = [];
        for await (const c of req) chunks.push(c);
        return reply(200, { value: await page.eval(Buffer.concat(chunks).toString(), 20000), problems: page.problems.splice(0) });
      }
      if (u.pathname === '/quit') {
        reply(200, { ok: true });
        win.quit();
        relay.close();
        setTimeout(() => process.exit(0), 500);
        return undefined;
      }
      return reply(404, { error: 'unbekannt' });
    } catch (e) {
      return reply(500, { error: e.message });
    }
  });
  control.listen(httpPort + 1, '127.0.0.1', () => console.log(`Steuerung: http://127.0.0.1:${httpPort + 1}/state`));
}

main().catch((e) => {
  console.error(e);
  process.exit(1);
});
