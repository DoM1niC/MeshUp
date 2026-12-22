#!/usr/bin/env node
'use strict';

/**
 * Startet einen MeshUp Mesh-Node.
 *
 *   node src/index.js [--port 47480] [--host ::] [--data ./data] [--name mesh-node1] [--status-port 47481]
 *                     [--directory on|off] [--fcm-port 47482] [--fcm-host 127.0.0.1] [--fcm-credentials <json>]
 *                     [--ws-port 47483] [--ws-host 127.0.0.1] [--ws-origins https://meshup.3xd.eu,http://localhost]
 *                     [--wake-hosts push-gateway.messenger.3dns.eu,ntfy.sh] [--fcm-hosts mesh-node1.3xd.eu]
 *                     [--stats-port 47484] [--stats-host 127.0.0.1] [--trusted-proxies 10.0.0.1,2002:dc3::1]
 *                     [--exempt-addresses 127.0.0.1,10.0.0.8] [--proxy socks5://127.0.0.1:9050]
 *                     [--mailbox off|on] [--mailbox-days 7] [--mailbox-mb 200] [--mailbox-box-mb 20] [--mailbox-box-items 300]
 *                     [--mailbox-sender-mb 8] [--mailbox-sender-items 100] [--mailbox-envelope-kb 768] [--mailbox-boxes 10000]
 *                     [--apns-port 47485] [--apns-host 127.0.0.1] [--apns-hosts mesh-node1.3xd.eu] [--apns-key <p8>]
 *                     [--apns-team <Team-ID>] [--apns-key-id <Key-ID>] [--apns-topic eu.threedns.meshup.ios] [--apns-sandbox on]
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
 * Läuft Caddy auf einem anderen Rechner (Node auf messenger, Caddy auf dem Router), lauschen FCM, WebSocket und
 * Statistik auf einer internen Adresse (--fcm-host, --ws-host, --stats-host) und --trusted-proxies nennt die Adressen,
 * von denen Caddy kommt: Nur deren X-Real-IP gilt (sonst nur die von localhost) – danach begrenzt der Node je Absender.
 * --exempt-addresses nimmt Absender (IPv6 je /64) von den Grenzen je Adresse für offene Tunnel-Token (pendingPerIp) und
 * Weckrufe (perIp) sowie für Steuerverbindungen, beobachtete Schlüssel und Postfächer aus – für ein Bridge-Gateway mit
 * Mandanten, dessen Instanzen alle von einer Adresse kommen. Standard: keine; Grenzen je Verbindung, Schlüssel bzw. Token gelten weiter.
 *
 * Mit --stats-port zählt der Node mit und zeigt eine öffentliche Statistik (stats.js; /stats und /stats.json,
 * davor Caddy unter https://mesh-node1.3xd.eu/stats): nur Zähler, keine Adressen, Schlüssel oder Kontakte;
 * gespeichert in data/stats.json.
 *
 * Mit --mailbox on bietet der Node ein Postfach an (mailbox.js): Absender legen Ende-zu-Ende-verschlüsselte Umschläge für
 * gerade nicht erreichbare Empfänger ab, die sie beim nächsten Verbinden abholen; gespeichert unter data/mailbox, höchstens
 * --mailbox-days Tage und --mailbox-mb MB insgesamt. Standard aus: Wer den Node betreibt, entscheidet, ob er Nachrichten
 * (verschlüsselt) aufbewahrt – das gehört dann in seine Datenschutzerklärung, und der Platz muss da sein.
 *
 * Mit --proxy (bzw. MESHUP_RELAY_PROXY oder MESHUP_PROXY) gehen die Verbindungen, die der Node selbst aufbaut – Weckrufe an
 * Push-Server und FCM bei Google –, über einen Proxy (socks5://[user:pass@]host:port oder http://…, proxy.js), ohne
 * Rückfall auf direkt. Eingehende Verbindungen (Geräte, WebSocket, Caddy) betrifft das nicht.
 */
const fs = require('node:fs');
const http = require('node:http');
const os = require('node:os');
const path = require('node:path');
const { KeyPair } = require('./noise');
const { Relay } = require('./relay');
const { FcmGateway } = require('./fcm');
const { ApnsGateway, DEFAULT_TOPIC: APNS_TOPIC } = require('./apns');
const { WakeProxy } = require('./wake');
const { DEFAULT_ORIGINS } = require('./ws');
const { NodeStats, StatsServer } = require('./stats');
const { parseProxy, proxyFetch, proxyUrl } = require('./proxy');

function arg(name, fallback) {
  const i = process.argv.indexOf(`--${name}`);
  if (i >= 0 && process.argv[i + 1]) return process.argv[i + 1];
  return process.env[`MESHUP_RELAY_${name.toUpperCase().replace(/-/g, '_')}`] ?? fallback;
}

/** APNs-Schlüssel (.p8): ausdrücklich angegeben (--apns-key bzw. MESHUP_APNS_KEY), von systemd übergeben oder im Datenordner. */
function apnsKeyFile(dataDir) {
  const explicit = arg('apns-key', process.env.MESHUP_APNS_KEY || null);
  if (explicit) return explicit;
  const fromSystemd = process.env.CREDENTIALS_DIRECTORY && path.join(process.env.CREDENTIALS_DIRECTORY, 'meshup-apns.p8');
  if (fromSystemd && fs.existsSync(fromSystemd)) return fromSystemd;
  return path.join(dataDir, 'apns-key.p8');
}

/** Dienstkonto für FCM: ausdrücklich angegeben, von systemd übergeben oder im Datenordner. */
function fcmCredentials(dataDir) {
  const explicit = arg('fcm-credentials', null);
  if (explicit) return explicit;
  const fromSystemd = process.env.CREDENTIALS_DIRECTORY && path.join(process.env.CREDENTIALS_DIRECTORY, 'meshup-fcm.json');
  if (fromSystemd && fs.existsSync(fromSystemd)) return fromSystemd;
  return path.join(dataDir, 'firebase-service-account.json');
}

/** Schalter an/aus (on, yes, true, 1 bzw. off, no, false, 0); fehlt er, fallback. */
function flag(name, fallback) {
  const value = String(arg(name, fallback ? 'on' : 'off')).toLowerCase();
  return !['off', 'no', 'false', '0'].includes(value);
}

/** Positive Zahl aus einem Schalter, sonst fallback. */
function number(name, fallback) {
  const value = Number(arg(name, fallback));
  return Number.isFinite(value) && value > 0 ? value : fallback;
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
  } catch (err) {
    // Nur ohne Datei ein neuer Schlüssel: Die Geräte kennen den Node an seinem Schlüssel, und Postfächer wie Verzeichnis hängen daran.
    if (err.code !== 'ENOENT') throw new Error(`${file} unlesbar: ${err.message} – bitte aus einer Sicherung zurückholen`);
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
  const mailbox = flag('mailbox', false);
  const MB = 1024 * 1024;
  const mailboxLimits = {
    days: number('mailbox-days', 7),
    totalBytes: Math.round(number('mailbox-mb', 200) * MB),
    boxBytes: Math.round(number('mailbox-box-mb', 20) * MB),
    boxItems: Math.round(number('mailbox-box-items', 300)),
    senderBytes: Math.round(number('mailbox-sender-mb', 8) * MB),
    senderItems: Math.round(number('mailbox-sender-items', 100)),
    maxEnvelope: Math.round(Math.min(number('mailbox-envelope-kb', 768), 768) * 1024),
    maxBoxes: Math.round(number('mailbox-boxes', 10000)),
  };

  // Ausgehendes HTTP (Weckrufe an Push-Server, FCM bei Google) über einen Proxy: --proxy bzw. MESHUP_RELAY_PROXY oder
  // MESHUP_PROXY (proxy.js). Ohne Rückfall auf direkt; eine falsche Angabe beendet den Start.
  const proxy = parseProxy(arg('proxy', process.env.MESHUP_PROXY ?? null));
  const outbound = proxy ? proxyFetch(proxy) : undefined;
  if (proxy) console.log(`Ausgehendes HTTP (Weckrufe, FCM, APNs) über den Proxy ${proxyUrl(proxy)}`);

  // FCM zuerst: Weckrufe im Auftrag von Browsern gehen an die eigenen FCM-Adressen direkt (wake.js).
  const fcmPort = Number(arg('fcm-port', 0));
  // Caddy auf einem anderen Rechner (etwa dem Router): dessen X-Real-IP gilt für Weckrufe und WebSocket wie die von localhost.
  const trustedProxies = list('trusted-proxies');
  // Bridge-Gateway mit Mandanten (alle Instanzen von einer Adresse): ohne Grenzen je Adresse.
  const exemptAddresses = list('exempt-addresses');
  const fcm = fcmPort ? new FcmGateway({ credentialsFile: fcmCredentials(dataDir), log: (m) => console.log(m), trustedProxies, exemptAddresses, fetch: outbound }) : null;
  // APNs für MeshUp auf dem iPhone (HTTP/2 zu Apple, mit --proxy durch den Proxy): .p8-Schlüssel, Team-ID und Key-ID aus dem
  // Apple-Entwicklerkonto (Kommandozeile bzw. Umgebung).
  const apnsPort = Number(arg('apns-port', 0));
  const apns = apnsPort
    ? new ApnsGateway({
        keyFile: apnsKeyFile(dataDir),
        teamId: arg('apns-team', process.env.MESHUP_APNS_TEAM_ID || null),
        keyId: arg('apns-key-id', process.env.MESHUP_APNS_KEY_ID || null),
        topic: arg('apns-topic', process.env.MESHUP_APNS_TOPIC || APNS_TOPIC),
        sandbox: flag('apns-sandbox', ['1', 'true', 'on'].includes(String(process.env.MESHUP_APNS_SANDBOX || '').toLowerCase())),
        log: (m) => console.log(m),
        trustedProxies,
        exemptAddresses,
        proxy,
      })
    : null;
  const waker = new WakeProxy({ hosts: list('wake-hosts'), fcmHosts: list('fcm-hosts'), fcm, apnsHosts: list('apns-hosts'), apns, fetch: outbound, exemptAddresses });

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
          ...(apns ? ['apns'] : []),
          ...(mailbox ? ['mailbox'] : []),
        ],
        log: (m) => console.log(m),
        source: () => relay.usage(),
        keys: () => relay.clients.keys(),
        wakes: () => (fcm?.counts.sent ?? 0) + (apns?.counts.sent ?? 0) + waker.httpSent,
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
    mailbox: mailbox ? { dir: path.join(dataDir, 'mailbox'), limits: mailboxLimits } : false,
    exemptAddresses,
  });
  if (exemptAddresses.length) console.log(`Ohne Grenzen je Adresse: ${exemptAddresses.join(', ')}`);
  meter?.start();
  await relay.listen(port, host);
  console.log(`MeshUp Mesh-Node „${name}“ lauscht auf ${host}:${port}`);
  console.log(`Schlüssel: ${identity.publicKey.toString('hex')}`);
  const entries = relay.directory?.size ?? 0;
  console.log(directory ? `Verzeichnis an (${entries} ${entries === 1 ? 'Eintrag' : 'Einträge'})` : 'Verzeichnis aus');
  if (relay.mailbox) {
    const m = relay.mailbox.stats();
    const l = relay.mailbox.limits;
    console.log(
      `Postfach an (${m.boxes} Postfächer, ${m.items} Umschläge, ${(m.bytes / MB).toFixed(1)} MB; ` +
        `höchstens ${l.days} Tage, ${Math.round(l.totalBytes / MB)} MB, je Postfach ${Math.round(l.boxBytes / MB)} MB bzw. ${l.boxItems} Umschläge)` +
        (relay.waker ? '' : ' – ohne Weckrufe (--wake-hosts bzw. --fcm-hosts)'),
    );
  } else {
    console.log('Postfach aus');
  }

  if (apns) {
    const apnsHost = arg('apns-host', '127.0.0.1');
    await apns.listen(apnsPort, apnsHost);
    console.log(`APNs-Weckrufe auf ${apnsHost}:${apnsPort} (POST /apns/<token>, Thema ${apns.topic})${apns.ready ? '' : ' – ohne Schlüssel, Team-ID bzw. Key-ID: 503'}`);
  }

  if (fcm) {
    const fcmHost = arg('fcm-host', '127.0.0.1');
    await fcm.listen(fcmPort, fcmHost);
    console.log(`FCM-Weckrufe auf ${fcmHost}:${fcmPort} (POST /fcm/<token>)${fcm.ready ? '' : ' – ohne Dienstkonto: 503'}`);
  }

  const wsPort = Number(arg('ws-port', 0));
  if (wsPort) {
    const wsHost = arg('ws-host', '127.0.0.1');
    const origins = list('ws-origins', DEFAULT_ORIGINS);
    await relay.listenWs(wsPort, wsHost, { origins, trustedProxies });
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
        res.end(JSON.stringify({ name, ...relay.stats(), ...(fcm ? { fcm: fcm.stats() } : {}), ...(apns ? { apns: apns.stats() } : {}) }));
      })
      .on('error', (e) => console.error(`Status-Listener: ${e.code || e.message}`))
      .listen(statusPort, '127.0.0.1');
  }
  const stop = () => {
    relay.close();
    statsServer?.close();
    meter?.close();
    fcm?.close();
    apns?.close();
    process.exit(0);
  };
  process.on('SIGTERM', stop);
  process.on('SIGINT', stop);
})().catch((e) => {
  console.error(e);
  process.exit(1);
});
