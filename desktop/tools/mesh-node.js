'use strict';

/**
 * Ein echter Mesh-Node (Go, Repo meshup_node) als Prozess – für Tests und Werkzeuge, die einen Node brauchen:
 *
 *   const node = await startMeshNode({ ws: true, origins: ['http://127.0.0.1:47490'] });
 *   node.port      TCP (Handy, Computer)      node.wsPort   WebSocket (Browser)
 *   await node.status()                       {clients, tunnels, ws, …}
 *   await node.close()
 *
 * Die Binärdatei: MESHUP_NODE_BIN, sonst das gebaute Repo meshup_node neben diesem, sonst build/mesh-node von
 * tools/mesh-node.sh (Nightly).
 */
const fs = require('node:fs');
const net = require('node:net');
const os = require('node:os');
const path = require('node:path');
const { spawn } = require('node:child_process');

const REPO = path.join(__dirname, '..', '..');
const START_TIMEOUT_MS = 10000;

function binary() {
  const places = [process.env.MESHUP_NODE_BIN, path.join(REPO, '..', 'meshup-node', 'build', 'meshup-node'), path.join(REPO, 'build', 'mesh-node', 'meshup-node')];
  const found = places.find((p) => p && fs.existsSync(p));
  if (!found) throw new Error('Mesh-Node fehlt – tools/mesh-node.sh holt den Nightly-Build (oder MESHUP_NODE_BIN setzen)');
  return found;
}

/** Ein gerade freier Port auf 127.0.0.1 – für Dienste, deren Port der Node nicht selbst wählt und nennt. */
function freePort() {
  return new Promise((resolve, reject) => {
    const s = net.createServer();
    s.once('error', reject);
    s.listen(0, '127.0.0.1', () => {
      const { port } = s.address();
      s.close(() => resolve(port));
    });
  });
}

/**
 * name: so stellt er sich vor; port/wsPort: 0 = irgendein freier; ws: WebSocket für Browser mit diesen origins;
 * wakeHosts: an diese Push-Rechner darf er wecken (insecureWake: auch per http); proxy: seine eigenen Verbindungen darüber;
 * data: Datenordner (Schlüssel) – ohne Angabe ein Wegwerf-Ordner; env: weitere Umgebung; log: bekommt seine Ausgabe zeilenweise.
 */
async function startMeshNode({
  name = 'test-node', port = 0, host = '127.0.0.1', ws = false, wsPort = 0, origins = ['*'], wakeHosts = [], insecureWake = false,
  proxy = null, data = null, env = {}, log = null,
} = {}) {
  const file = binary();
  const dir = data || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-node-'));
  const [statusPort, webPort] = await Promise.all([freePort(), ws ? wsPort || freePort() : null]);
  const args = ['--port', String(port), '--host', host, '--name', name, '--data', dir, '--status-port', String(statusPort)];
  if (ws) args.push('--ws-port', String(webPort), '--ws-origins', origins.join(','));
  if (wakeHosts.length) args.push('--wake-hosts', wakeHosts.join(','));
  if (proxy) args.push('--proxy', proxy);
  // Nur die eigene Umgebung: MESHUP_RELAY_… des Rechners gilt hier nicht.
  const child = spawn(file, args, { env: { PATH: process.env.PATH, ...(insecureWake ? { MESHUP_TEST_INSECURE_WAKE: '1' } : {}), ...env }, stdio: ['ignore', 'pipe', 'pipe'] });
  // Endet der Test vorher, bleibt weder der Node noch sein Datenordner zurück.
  const cleanUp = () => {
    if (!data) fs.rmSync(dir, { recursive: true, force: true });
  };
  const discard = () => {
    child.kill('SIGKILL');
    cleanUp();
  };
  process.once('exit', discard);
  const exited = new Promise((resolve) => child.once('close', resolve));
  const status = async () => (await fetch(`http://127.0.0.1:${statusPort}/`)).json();

  let output = '';
  let logged = 0;
  const actual = await new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error(`Mesh-Node startet nicht:\n${output}`)), START_TIMEOUT_MS);
    const read = (chunk) => {
      output += chunk;
      for (let end; log && (end = output.indexOf('\n', logged)) >= 0; logged = end + 1) log(output.slice(logged, end));
    };
    child.stdout.on('data', read);
    child.stderr.on('data', read);
    child.once('error', reject);
    exited.then((code) => reject(new Error(`Mesh-Node beendet (${code}):\n${output}`)));
    // Der Zustand kommt als Letztes hoch: Antwortet er, lauschen TCP und WebSocket schon.
    const ask = () =>
      status().then(
        () => {
          clearTimeout(timer);
          resolve(Number(/lauscht auf .*:(\d+)\n/.exec(output)?.[1]));
        },
        () => child.exitCode === null && setTimeout(ask, 20),
      );
    ask();
  }).catch((e) => {
    process.off('exit', discard);
    discard();
    throw e;
  });

  let closing = null;
  return {
    name,
    port: actual,
    wsPort: webPort,
    data: dir,
    status,
    close() {
      closing ??= exited.then(() => {
        process.off('exit', discard);
        cleanUp();
      });
      child.kill('SIGTERM');
      return closing;
    },
  };
}

module.exports = { startMeshNode, freePort };
