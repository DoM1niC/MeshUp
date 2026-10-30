#!/usr/bin/env node
'use strict';

/**
 * Zum Ausprobieren der iOS-App ohne zweites Gerät: startet einen Mesh-Node mit Postfach auf diesem Rechner und eine
 * Gegenstelle („Anna“), die wie die Android-App spricht (MeshUpCore/Tests/Interop/peer.js, Protokoll aus relay/src/mesh).
 * Sie nimmt Tunnel an, begrüßt jeden neuen Kontakt, bestätigt das Lesen und antwortet auf Nachrichten.
 *
 *   node ios/tools/demo-peer.js [--port 47499] [--name Anna] [--link-file pfad]
 *
 * Die App startet man dann mit dem lokalen Node (nur Debug-Builds werten -MeshUpAllowLocalNodes aus):
 *   xcrun simctl launch booted eu.threedns.meshup.ios -MeshUpNode 127.0.0.1:47499 -MeshUpAllowLocalNodes YES
 * und fügt Anna über den ausgegebenen Einladungslink hinzu („Kontakt hinzufügen“ → „Scannen“ → Link einfügen).
 */
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { Peer, Relay, KeyPair, setOutput } = require('../MeshUpCore/Tests/Interop/peer.js');

const arg = (name, def) => {
  const i = process.argv.indexOf(`--${name}`);
  return i > 0 ? process.argv[i + 1] : def;
};
const port = Number(arg('port', 47499));
const name = arg('name', 'Anna');
const linkFile = arg('link-file', null);
const log = (...a) => console.log(new Date().toISOString().slice(11, 19), ...a);

function cardUri(keyHex, displayName) {
  const k = Buffer.from(keyHex, 'hex').toString('base64url');
  const n = encodeURIComponent(displayName).replace(/[!'()*]/g, (c) => '%' + c.charCodeAt(0).toString(16).toUpperCase());
  return `meshup://add?k=${k}&n=${n}`;
}

async function main() {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-demo-'));
  const relay = new Relay({ identity: KeyPair.generate(), name: 'demo-node', mailbox: { dir: path.join(dir, 'mailbox'), limits: {} } });
  await relay.listen(port, '127.0.0.1');
  const peer = new Peer(port, name);
  const greeted = new Set();
  const later = (ms, fn) => setTimeout(() => {
    try {
      fn();
    } catch (e) {
      log('Fehler:', e.message);
    }
  }, ms);
  setOutput((e) => {
    switch (e.event) {
      case 'link':
        log(`Verbunden mit ${e.remoteName} (${e.remoteKey.slice(0, 8)}…)`);
        if (!greeted.has(e.remoteKey)) {
          greeted.add(e.remoteKey);
          later(1500, () => peer.send(e.remoteKey, { type: 'msg', id: `demo-${Date.now()}`, text: `Hallo ${e.remoteName}! 👋 Schön, dass du da bist.` }));
          later(2500, () => peer.send(e.remoteKey, { type: 'msg', id: `demo-${Date.now()}`, text: 'Diese Nachricht kam Ende-zu-Ende-verschlüsselt über den Mesh-Node.' }));
        }
        break;
      case 'payload':
        log(`Von ${e.sender.slice(0, 8)}…: ${e.type}${e.fields.text ? ` „${e.fields.text}“` : ''}`);
        if (e.type === 'msg') {
          later(1000, () => peer.send(e.sender, { type: 'read', ids: [e.fields.id] }));
          later(2500, () => peer.send(e.sender, { type: 'msg', id: `demo-${Date.now()}`, text: `Angekommen und gelesen: „${e.fields.text}“` }));
        }
        break;
      case 'done':
        log(`Quittung für ${e.id.slice(0, 8)}…`);
        break;
      default:
        break;
    }
  });
  await peer.connect([], false);
  const link = cardUri(peer.key, name);
  if (linkFile) fs.writeFileSync(linkFile, link);
  log(`Mesh-Node auf 127.0.0.1:${port} (mit Postfach), Gegenstelle „${name}“`);
  log(`Einladungslink: ${link}`);
  const stop = () => {
    relay.close();
    fs.rmSync(dir, { recursive: true, force: true });
    process.exit(0);
  };
  process.on('SIGINT', stop);
  process.on('SIGTERM', stop);
}

main().catch((e) => {
  console.error(e);
  process.exit(1);
});
