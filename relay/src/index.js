#!/usr/bin/env node
'use strict';

/**
 * Startet einen MeshUp Mesh-Node.
 *
 *   node src/index.js [--port 47480] [--host ::] [--data ./data] [--name mesh-node1] [--status-port 47481]
 *                     [--directory on|off] [--fcm-port 47482] [--fcm-host 127.0.0.1] [--fcm-credentials <json>]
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
 */
const fs = require('node:fs');
const http = require('node:http');
const os = require('node:os');
const path = require('node:path');
const { KeyPair } = require('./noise');
const { Relay } = require('./relay');
const { FcmGateway } = require('./fcm');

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

(async () => {
  const port = Number(arg('port', 47480));
  const host = arg('host', '::');
  const name = arg('name', os.hostname());
  const dataDir = arg('data', path.join(__dirname, '..', 'data'));
  const identity = loadIdentity(dataDir);
  const directory = !['off', 'no', 'false', '0'].includes(String(arg('directory', 'on')).toLowerCase());
  const relay = new Relay({
    identity,
    name,
    log: (m) => console.log(m),
    directory,
    directoryFile: directory ? path.join(dataDir, 'directory.json') : null,
  });
  await relay.listen(port, host);
  console.log(`MeshUp Mesh-Node „${name}“ lauscht auf ${host}:${port}`);
  console.log(`Schlüssel: ${identity.publicKey.toString('hex')}`);
  const entries = relay.directory?.size ?? 0;
  console.log(directory ? `Verzeichnis an (${entries} ${entries === 1 ? 'Eintrag' : 'Einträge'})` : 'Verzeichnis aus');

  const fcmPort = Number(arg('fcm-port', 0));
  let fcm = null;
  if (fcmPort) {
    const fcmHost = arg('fcm-host', '127.0.0.1');
    fcm = new FcmGateway({ credentialsFile: fcmCredentials(dataDir), log: (m) => console.log(m) });
    await fcm.listen(fcmPort, fcmHost);
    console.log(`FCM-Weckrufe auf ${fcmHost}:${fcmPort} (POST /fcm/<token>)${fcm.ready ? '' : ' – ohne Dienstkonto: 503'}`);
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
    fcm?.close();
    process.exit(0);
  };
  process.on('SIGTERM', stop);
  process.on('SIGINT', stop);
})().catch((e) => {
  console.error(e);
  process.exit(1);
});
