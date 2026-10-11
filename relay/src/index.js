#!/usr/bin/env node
'use strict';

/**
 * Startet einen MeshUp Mesh-Node.
 *
 *   node src/index.js [--port 47480] [--host ::] [--data ./data] [--name mesh-node1] [--status-port 47481]
 *                     [--directory on|off] [--fcm-port 47482] [--fcm-host 127.0.0.1] [--fcm-credentials <json>]
 *                     [--ws-port 47483] [--ws-host 127.0.0.1] [--ws-origins https://meshup.3xd.eu,http://localhost]
 *                     [--wake-hosts push-gateway.messenger.3dns.eu,ntfy.sh] [--fcm-hosts mesh-node1.3xd.eu]
 *                     [--stats-port 47484] [--stats-host 127.0.0.1]
 *   node src/index.js --gateway [run|pair|status|unpair] …   Bridge-Gateway statt Node (src/gateway/main.js)
 *
 * Gespeichert werden der eigene Schlüssel des Nodes (data/identity.json) und – solange das
 * Verzeichnis an ist – data/directory.json: freiwillig eingetragene Prüfsummen von Telefonnummern
 * bzw. E-Mail-Adressen mit dem (verschlüsselten) Schlüssel dazu, siehe directory.js. Keine
 * Nachrichten, keine Kontakte, keine Liste der Geräte. Protokolliert werden nur Kurzkennungen und
 * Zähler, aus dem Verzeichnis nichts.
 *
 * Mit --fcm-port nimmt der Node außerdem Weckrufe für Handys mit Firebase Cloud Messaging an (fcm.js;
 * HTTP nur auf localhost, davor Caddy). Das Dienstkonto liest er aus --fcm-credentials, sonst aus den
 * systemd-Zugangsdaten (ImportCredential=meshup-fcm.json) bzw. aus <data>/firebase-service-account.json.
 * Fehlt es, antwortet der Endpunkt 503 und der Node läuft normal weiter.
 *
 * Mit --ws-port nimmt der Node Verbindungen auch per WebSocket an (ws.js, für MeshUp im Browser; nur auf
 * localhost, davor Caddy mit TLS unter wss://mesh-node1.3xd.eu/ws). --ws-origins: erlaubte Herkunft der
 * Seiten (Standard https://meshup.3xd.eu und localhost). Mit --wake-hosts bzw. --fcm-hosts weckt der Node
 * Handys im Auftrag eines Browsers (wake.js): an Push-Adressen auf diesen Rechnern bzw. an die eigenen
 * FCM-Adressen https://<fcm-host>/fcm/<token> (direkt über das FCM-Gateway, braucht --fcm-port).
 *
 * Mit --stats-port zählt der Node mit und zeigt eine öffentliche Statistik (stats.js; /stats und /stats.json,
 * davor Caddy unter https://mesh-node1.3xd.eu/stats): nur Zähler, keine Adressen, Schlüssel oder Kontakte;
 * gespeichert in data/stats.json.
 */
const fs = require('node:fs');
const http = require('node:http');
const os = require('node:os');
const path = require('node:path');
const { KeyPair } = require('./noise');
const { Relay } = require('./relay');
const { FcmGateway } = require('./fcm');
const { WakeProxy } = require('./wake');
const { DEFAULT_ORIGINS } = require('./ws');
const { NodeStats, StatsServer } = require('./stats');

function arg(name, fallback) {
  const i = process.argv.indexOf(`--${name}`);
  if (i >= 0 && process.argv[i + 1]) return process.argv[i + 1];
  return process.env[`MESHUP_RELAY_${name.toUpperCase().replace(/-/g, '_')}`] ?? fallback;
}

/** Dienstkonto für FCM: ausdrücklich angegeben, von systemd übergeben oder im Datenordner. */
function fcmCredentials(dataDir) {
  const explicit = arg('fcm-credentials', null);
  if (explicit) return explicit;
  const fromSystemd = process.env.CREDENTIALS_DIRECTORY && path.join(process.env.CREDENTIALS_DIRECTORY, 'meshup-fcm.json');
  if (fromSystemd && fs.existsSync(fromSystemd)) return fromSystemd;
  return path.join(dataDir, 'firebase-service-account.json');
}

/** Kommagetrennte Liste aus einem Schalter; fehlt er, fallback. */
function list(name, fallback = []) {
  const value = arg(name, null);
  if (value == null) return [...fallback];
  return String(value).split(',').map((s) => s.trim()).filter(Boolean);
}

function loadIdentity(dir) {
  fs.mkdirSync(dir, { recursive: true, mode: 0o700 });
  const file = path.join(dir, 'identity.json');
  try {
    return KeyPair.fromPrivate(Buffer.from(JSON.parse(fs.readFileSync(file, 'utf8')).key, 'hex'));
  } catch {
    const keys = KeyPair.generate();
    fs.writeFileSync(file, JSON.stringify({ key: keys.privateKey.toString('hex') }), { mode: 0o600 });
    return keys;
  }
}

// Gateway-Modus (Bridge-Gateway, siehe src/gateway/main.js): eigener Prozess mit denselben Modulen, ohne Node-Server.
if (process.argv.includes('--gateway')) {
  require('./gateway/main')
    .main(process.argv.slice(2))
    .catch((e) => {
      console.error(e.message || e);
      process.exit(1);
    });
  return;
}

(async () => {
  const port = Number(arg('port', 47480));
  const host = arg('host', '::');
  const name = arg('name', os.hostname());
  const dataDir = arg('data', path.join(__dirname, '..', 'data'));
  const identity = loadIdentity(dataDir);
  const directory = !['off', 'no', 'false', '0'].includes(String(arg('directory', 'on')).toLowerCase());

  // FCM zuerst: Weckrufe im Auftrag von Browsern gehen an die eigenen FCM-Adressen direkt (wake.js).
  const fcmPort = Number(arg('fcm-port', 0));
  const fcm = fcmPort ? new FcmGateway({ credentialsFile: fcmCredentials(dataDir), log: (m) => console.log(m) }) : null;
  const waker = new WakeProxy({ hosts: list('wake-hosts'), fcmHosts: list('fcm-hosts'), fcm });

  // Statistik: Ereignisse vom Relay, Zahlen über usage() – erst abgefragt, wenn der Relay steht (meter.start()).
  const statsPort = Number(arg('stats-port', 0));
  const meter = statsPort
    ? new NodeStats({
        name,
        file: path.join(dataDir, 'stats.json'),
        features: [
          ...(directory ? ['directory'] : []),
          ...(Number(arg('ws-port', 0)) ? ['browser'] : []),
          ...(waker.enabled ? ['wake'] : []),
          ...(fcm ? ['fcm'] : []),
        ],
        log: (m) => console.log(m),
        source: () => relay.usage(),
        keys: () => relay.clients.keys(),
        wakes: () => (fcm?.counts.sent ?? 0) + waker.httpSent,
      })
    : null;
  meter?.load();

  const relay = new Relay({
    identity,
    name,
    log: (m) => console.log(m),
    directory,
    directoryFile: directory ? path.join(dataDir, 'directory.json') : null,
    waker,
    meter,
  });
  meter?.start();
  await relay.listen(port, host);
  console.log(`MeshUp Mesh-Node „${name}“ lauscht auf ${host}:${port}`);
  console.log(`Schlüssel: ${identity.publicKey.toString('hex')}`);
  const entries = relay.directory?.size ?? 0;
  console.log(directory ? `Verzeichnis an (${entries} ${entries === 1 ? 'Eintrag' : 'Einträge'})` : 'Verzeichnis aus');

  if (fcm) {
    const fcmHost = arg('fcm-host', '127.0.0.1');
    await fcm.listen(fcmPort, fcmHost);
    console.log(`FCM-Weckrufe auf ${fcmHost}:${fcmPort} (POST /fcm/<token>)${fcm.ready ? '' : ' – ohne Dienstkonto: 503'}`);
  }

  const wsPort = Number(arg('ws-port', 0));
  if (wsPort) {
    const wsHost = arg('ws-host', '127.0.0.1');
    const origins = list('ws-origins', DEFAULT_ORIGINS);
    await relay.listenWs(wsPort, wsHost, { origins });
    console.log(`WebSocket auf ${wsHost}:${wsPort} (Herkunft: ${origins.join(', ')})`);
  }
  if (relay.waker) console.log(`Weckrufe für Browser an: ${relay.waker.info().hosts.join(', ')}`);

  let statsServer = null;
  if (meter) {
    const statsHost = arg('stats-host', '127.0.0.1');
    statsServer = new StatsServer(meter);
    await statsServer.listen(statsPort, statsHost);
    console.log(`Statistik auf ${statsHost}:${statsPort} (/stats, /stats.json)`);
  }

  const statusPort = Number(arg('status-port', 0));
  if (statusPort) {
    http
      .createServer((_req, res) => {
        res.setHeader('content-type', 'application/json');
        res.end(JSON.stringify({ name, ...relay.stats(), ...(fcm ? { fcm: fcm.stats() } : {}) }));
      })
      .listen(statusPort, '127.0.0.1');
  }
  const stop = () => {
    relay.close();
    statsServer?.close();
    meter?.close();
    fcm?.close();
    process.exit(0);
  };
  process.on('SIGTERM', stop);
  process.on('SIGINT', stop);
})().catch((e) => {
  console.error(e);
  process.exit(1);
});
