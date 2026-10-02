#!/usr/bin/env node
'use strict';

/**
 * Startet einen MeshUp Mesh-Node.
 *
 *   node src/index.js [--port 47480] [--host ::] [--data ./data] [--name mesh-node1] [--status-port 47481]
 *                     [--directory on|off]
 *
 * Gespeichert werden der eigene Schlüssel des Nodes (data/identity.json) und – solange das
 * Verzeichnis an ist – data/directory.json: freiwillig eingetragene Prüfsummen von Telefonnummern
 * bzw. E-Mail-Adressen mit dem (verschlüsselten) Schlüssel dazu, siehe directory.js. Keine
 * Nachrichten, keine Kontakte, keine Liste der Geräte. Protokolliert werden nur Kurzkennungen und
 * Zähler, aus dem Verzeichnis nichts.
 */
const fs = require('node:fs');
const http = require('node:http');
const os = require('node:os');
const path = require('node:path');
const { KeyPair } = require('./noise');
const { Relay } = require('./relay');

function arg(name, fallback) {
  const i = process.argv.indexOf(`--${name}`);
  if (i >= 0 && process.argv[i + 1]) return process.argv[i + 1];
  return process.env[`MESHUP_RELAY_${name.toUpperCase().replace(/-/g, '_')}`] ?? fallback;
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

  const statusPort = Number(arg('status-port', 0));
  if (statusPort) {
    http
      .createServer((_req, res) => {
        res.setHeader('content-type', 'application/json');
        res.end(JSON.stringify({ name, ...relay.stats() }));
      })
      .listen(statusPort, '127.0.0.1');
  }
  const stop = () => {
    relay.close();
    process.exit(0);
  };
  process.on('SIGTERM', stop);
  process.on('SIGINT', stop);
})().catch((e) => {
  console.error(e);
  process.exit(1);
});
