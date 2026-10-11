'use strict';

/**
 * Gateway-Modus des Mesh-Node-Codes (Plan §5.1): `node src/index.js --gateway [Befehl] [Schalter]`, im Betrieb über das
 * Skript meshup-gateway (deploy/gateway/install.sh).
 *
 *   run (Standard)   Dienst: Mesh-Node-Client mit Schlüssel B, Bridge-Link, Warteschlangen, Weckrufe
 *   pair [--replace] [--ttl <min>]   Kopplungslink/QR ausgeben (über den laufenden Dienst, sonst direkt im Datenordner)
 *   status           Zustand als JSON
 *   unpair           Kopplung aufheben
 *   notify <Text>    Nachricht an alle Geräte des Besitzers (weckt), etwa vor einer Wartung
 *
 * Schalter (oder Umgebung MESHUP_GATEWAY_<NAME>):
 *   --data <dir>            Zustandsverzeichnis (Standard ./data-gateway; auf messenger: /opt/meshup-gateway/data)
 *   --node <host:port,…>    Mesh-Node(s) (Standard mesh-node1.3xd.eu:47480)
 *   --listen <host:port>    zusätzlich LAN-Verbindungen annehmen (Standard aus)
 *   --advertise <a,…>       Adressen im Kopplungslink (Standard: die Nodes und --listen)
 *   --bridge-socket <pfad>[,<name>=<pfad>…]
 *                           Bridge-Link(s) (Standard /run/meshup-bridge/link.sock; „off“ = ohne). Mehrere Bridges – je
 *                           Bridge-Instanz ein Netz, etwa WhatsApp, Snapchat und Matrix – kommagetrennt, je mit Namen (a–z, 0–9,
 *                           „-“, „_“); ein Eintrag ohne Namen heißt „main“ (wie bisher die einzige). Der Name ist der
 *                           Schlüssel ihres Zustands in state.json und links.json; die erste bekommt Anfragen ohne Hinweis
 *                           auf ein Netz.
 *   --bridge-token <t>      link.token der ersten Bridge, falls gesetzt (besser: MESHUP_GATEWAY_BRIDGE_TOKEN)
 *   --bridge-token-file <pfad>|<name>=<pfad>[,…]
 *                           Token aus einer Datei (etwa systemd LoadCredential); ohne Namen für die erste Bridge
 *   Umgebung MESHUP_GATEWAY_BRIDGE_TOKEN_<NAME> (Name in Großbuchstaben, „-“ → „_“): Token der Bridge <name>.
 *   Vorrang je Bridge: Datei, dann MESHUP_GATEWAY_BRIDGE_TOKEN_<NAME>, dann (nur die erste) --bridge-token.
 *   --call-socket auto|off|<pfad>[,<name>=auto|off|<pfad>…]
 *                           Call-Link für Anrufe in MeshUp (call.v2, docs/call-link.md) je Bridge. Standard auto: den Pfad
 *                           nennt die Bridge in ihrem hello (calls.socket), nur dann gibt es einen. off: keine Anrufe über diese
 *                           Bridge (das Gateway nennt ihr call.v2 nicht). Ohne Namen gilt auto bzw. off für alle Bridges, ein
 *                           Pfad für die erste; <name>=… für eine bestimmte (Reihenfolge zählt: „off,main=auto“).
 *   --name <Name>           Name des Kontakts in der App (Standard MeshUp-Bridge)
 *   --compat on|off         Kompatibilitätsmodus (Standard off; Übergang bis zur App mit Bridge-Unterstützung)
 *   --wake-hosts <h,…>      Weckrufe nur an diese Rechner (Standard: alle mit https)
 *   --wake-insecure         Weckrufe auch an http:// (nur Tests, lokaler ntfy)
 *   --net-devices auto|all  Net*-Payloads nur an Geräte mit Hello.FEATURE_NETWORKS (Standard) bzw. an alle (Prüfung,
 *                           dass ältere Apps sie still verwerfen)
 *   --control <pfad>        Steuer-Socket für pair/status (Standard <data>/control.sock; systemd: /run/meshup-gateway/control.sock)
 *   --media-max <MiB>       Medien-Speicher für Netz-Chats (Standard 2048; das am längsten Ungenutzte fliegt zuerst)
 *   --media-ttl <Tage>      ungenutzte Medien so lange behalten (Standard 14; danach erneut von der Bridge)
 */
const fs = require('node:fs');
const net = require('node:net');
const path = require('node:path');
const { Gateway } = require('./gateway');
const { Pairing, links, terminalQr } = require('./pairing');
const { loadIdentity } = require('./store');
const { DEFAULT_SOCKET, NAME } = require('./bridges');

function parse(argv) {
  const args = { _: [] };
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a === '--gateway') continue;
    if (a.startsWith('--')) {
      const name = a.slice(2);
      const next = argv[i + 1];
      if (next === undefined || next.startsWith('--')) args[name] = true;
      else {
        args[name] = next;
        i++;
      }
    } else args._.push(a);
  }
  return args;
}

function opt(args, name, fallback, env = process.env) {
  if (args[name] !== undefined) return args[name];
  const value = env[`MESHUP_GATEWAY_${name.toUpperCase().replace(/-/g, '_')}`];
  return value ?? fallback;
}

const list = (v) => (v == null || v === true ? [] : String(v).split(',').map((s) => s.trim()).filter(Boolean));
const on = (v) => ['on', 'an', 'yes', 'true', '1'].includes(String(v).toLowerCase());

/** „<name>=<wert>“ bzw. nur „<wert>“ (Name null); Pfade enthalten kein „=“ vor dem ersten „/“. */
function named(item) {
  const m = /^([^=/]+)=(.+)$/.exec(item);
  return m ? { name: m[1].trim().toLowerCase(), value: m[2].trim() } : { name: null, value: item };
}

/**
 * Bridges aus --bridge-socket und den Tokens (siehe Kopf): [{name, socketPath, token}]. Ohne Angabe eine Bridge „main“ am
 * Standard-Socket mit MESHUP_GATEWAY_BRIDGE_TOKEN – genau wie vor den mehreren Bridges. Wirft bei falschen Namen.
 */
function bridgeOptions(args, env = process.env) {
  const raw = opt(args, 'bridge-socket', DEFAULT_SOCKET, env);
  if (raw === true || String(raw).trim().toLowerCase() === 'off') return [];
  const out = [];
  list(raw).forEach((item, i) => {
    const { name: given, value } = named(item);
    const name = given || (out.some((b) => b.name === 'main') ? `bridge${i + 1}` : 'main');
    if (!NAME.test(name) || name === 'file') throw new Error(`--bridge-socket: ungültiger Name „${name}“ (a–z, 0–9, „-“, „_“)`);
    if (out.some((b) => b.name === name)) throw new Error(`--bridge-socket: Bridge „${name}“ doppelt`);
    out.push({ name, socketPath: value, token: '' });
  });
  const files = {};
  for (const item of list(opt(args, 'bridge-token-file', null, env))) {
    const { name, value } = named(item);
    const target = name || out[0]?.name;
    if (!target || !out.some((b) => b.name === target)) throw new Error(`--bridge-token-file: keine Bridge „${name}“`);
    files[target] = value;
  }
  out.forEach((b, i) => {
    let token = null;
    if (files[b.name]) {
      try {
        token = fs.readFileSync(files[b.name], 'utf8').trim();
      } catch (err) {
        throw new Error(`Token der Bridge „${b.name}“ unlesbar (${files[b.name]}): ${err.message}`);
      }
    }
    // Leer gesetzt (Vorlage) zählt wie nicht gesetzt.
    token ??= env[`MESHUP_GATEWAY_BRIDGE_TOKEN_${b.name.toUpperCase().replace(/-/g, '_')}`] || null;
    if (token == null && i === 0) {
      const first = opt(args, 'bridge-token', '', env);
      token = first === true ? '' : first;
    }
    b.token = token || '';
  });
  return out;
}

/**
 * Call-Link je Bridge aus --call-socket (siehe Kopf): {Name → „auto“ | „off“ | absoluter Pfad}. Wirft bei unbekannten
 * Bridges und relativen Pfaden.
 */
function callSocketOptions(args, bridges, env = process.env) {
  const out = {};
  for (const b of bridges) out[b.name] = 'auto';
  const raw = opt(args, 'call-socket', 'auto', env);
  if (raw === true) return out;
  for (const item of list(raw)) {
    const { name, value } = named(item);
    const lower = value.toLowerCase();
    const v = lower === 'auto' || lower === 'off' ? lower : value;
    if (v !== 'auto' && v !== 'off' && !path.isAbsolute(v)) throw new Error(`--call-socket: „${value}“ ist weder auto, off noch ein absoluter Pfad`);
    if (name) {
      if (!(name in out)) throw new Error(`--call-socket: keine Bridge „${name}“`);
      out[name] = v;
    } else if (v === 'auto' || v === 'off') {
      for (const k of Object.keys(out)) out[k] = v;
    } else if (bridges[0]) {
      out[bridges[0].name] = v;
    }
  }
  return out;
}

function options(args, env = process.env) {
  const dataDir = path.resolve(opt(args, 'data', path.join(__dirname, '..', '..', 'data-gateway'), env));
  const nodes = list(opt(args, 'node', 'mesh-node1.3xd.eu:47480', env));
  const listen = opt(args, 'listen', null, env);
  const bridges = bridgeOptions(args, env);
  return {
    dataDir,
    nodes,
    listen: listen === true ? null : listen,
    advertise: list(opt(args, 'advertise', null, env)).length ? list(opt(args, 'advertise', null, env)) : [...nodes, ...(listen && listen !== true ? [listen] : [])],
    bridges,
    callSockets: callSocketOptions(args, bridges, env),
    name: opt(args, 'name', 'MeshUp-Bridge', env),
    compat: on(opt(args, 'compat', 'off', env)),
    wakeHosts: list(opt(args, 'wake-hosts', null, env)),
    netDevices: opt(args, 'net-devices', 'auto', env) === 'all' ? 'all' : 'auto',
    wakeInsecure: !!opt(args, 'wake-insecure', false, env) && opt(args, 'wake-insecure', false, env) !== 'off',
    control: path.resolve(opt(args, 'control', path.join(dataDir, 'control.sock'), env)),
    mediaMaxBytes: Math.max(64, Number(opt(args, 'media-max', 2048, env)) || 2048) * 1024 * 1024,
    mediaTtlMs: Math.max(1, Number(opt(args, 'media-ttl', 14, env)) || 14) * 24 * 3600 * 1000,
  };
}

/** Steuer-Socket: eine JSON-Zeile hin, eine zurück. Nur für den eigenen Benutzer (0600) bzw. root. */
function serveControl(gw, file) {
  try {
    fs.unlinkSync(file);
  } catch {
    // war nicht da
  }
  const server = net.createServer((socket) => {
    let buf = '';
    socket.setEncoding('utf8');
    socket.on('data', (d) => {
      buf += d;
      const nl = buf.indexOf('\n');
      if (nl < 0) {
        if (buf.length > 4096) socket.destroy();
        return;
      }
      let req;
      try {
        req = JSON.parse(buf.slice(0, nl));
      } catch {
        socket.end('{"ok":false,"error":"kein JSON"}\n');
        return;
      }
      let res;
      try {
        if (req.cmd === 'pair') res = { ok: true, ...gw.startPairing({ ttlMs: req.ttlMs, replace: !!req.replace }) };
        else if (req.cmd === 'status') res = { ok: true, status: gw.status() };
        else if (req.cmd === 'notify') {
          if (!gw.owner.bound) throw new Error('Noch kein Besitzer');
          res = { ok: true, envelopes: gw.sendText(String(req.text || '').slice(0, 4000), { wake: true }).length };
        }
        else if (req.cmd === 'unpair') {
          for (const d of gw.owner.devices()) gw.queue.clear(d);
          gw.owner.unbind();
          gw.compat.reset();
          gw.peers.updateWatch();
          res = { ok: true };
        } else res = { ok: false, error: `unbekannter Befehl ${req.cmd}` };
      } catch (err) {
        res = { ok: false, error: err.message };
      }
      socket.end(`${JSON.stringify(res)}\n`);
    });
    socket.on('error', () => {});
  });
  server.listen(file, () => {
    try {
      fs.chmodSync(file, 0o600);
    } catch {
      // egal
    }
  });
  return server;
}

function askControl(file, req) {
  return new Promise((resolve, reject) => {
    const socket = net.connect(file);
    let buf = '';
    socket.setEncoding('utf8');
    socket.once('connect', () => socket.write(`${JSON.stringify(req)}\n`));
    socket.on('data', (d) => {
      buf += d;
    });
    socket.on('end', () => {
      try {
        resolve(JSON.parse(buf));
      } catch (err) {
        reject(err);
      }
    });
    socket.on('error', reject);
  });
}

function printPairing(r) {
  const until = new Date(r.expiresAt).toLocaleTimeString('de-DE', { hour: '2-digit', minute: '2-digit' });
  const qr = terminalQr(r.bridge);
  const out = [
    `Kopplung bis ${until} Uhr, für genau ein Konto. Bridge-Schlüssel ${r.key.slice(0, 16)}…`,
    '',
    'App mit Bridge-Unterstützung: Einstellungen → Erweitert → Verbundene Netze → Bridge koppeln, diesen Link bzw. QR-Code:',
    r.bridge,
    ...(qr ? ['', qr] : ['(QR-Code im Terminal: Paket qrencode installieren)']),
    'Ältere App (Übergang): den Kontakt hinzufügen und ihm danach diese Nachricht schicken:',
    `  Kontakt: ${r.contact}`,
    `  Nachricht: ${r.code}`,
  ];
  console.log(out.join('\n'));
}

async function main(argv = process.argv.slice(2)) {
  const args = parse(argv);
  const cmd = args._[0] || 'run';
  const o = options(args);
  if (cmd === 'pair' || cmd === 'status' || cmd === 'unpair' || cmd === 'notify') {
    const req = { cmd, replace: !!args.replace, ttlMs: args.ttl ? Number(args.ttl) * 60000 : undefined, text: args._.slice(1).join(' ') };
    let res;
    try {
      res = await askControl(o.control, req);
    } catch {
      res = null;
    }
    if (!res && cmd === 'pair') {
      // Kein Dienst erreichbar: direkt im Datenordner (der Dienst liest pairing.json bei der nächsten Kopplung neu) – aber
      // nicht als root in den Ordner eines anderen (flüchtigen) Benutzers, der könnte die Dateien dann nicht mehr lesen.
      const owner = fs.existsSync(o.dataDir) ? fs.statSync(o.dataDir).uid : null;
      if (process.getuid?.() === 0 && owner !== null && owner !== 0) throw new Error(`Gateway-Dienst nicht erreichbar (${o.control}) – erst starten: systemctl start meshup-gateway`);
      const identity = loadIdentity(o.dataDir);
      const owners = path.join(o.dataDir, 'owners.json');
      const bound = fs.existsSync(owners) && JSON.parse(fs.readFileSync(owners, 'utf8')).account;
      if (bound && !args.replace) throw new Error(`Schon gekoppelt mit ${bound.slice(0, 12)} – neu koppeln nur mit --replace`);
      const pairing = new Pairing(path.join(o.dataDir, 'pairing.json'));
      const { secret, expiresAt } = pairing.start({ ttlMs: req.ttlMs, replace: !!args.replace });
      res = { ok: true, ...links({ bridgeKey: identity.publicKey, secret, addresses: o.advertise, name: o.name }), expiresAt, key: identity.publicKey.toString('hex') };
    }
    if (!res) throw new Error(`Gateway nicht erreichbar (${o.control})`);
    if (!res.ok) throw new Error(res.error);
    if (cmd === 'pair') printPairing(res);
    else if (cmd === 'status') console.log(JSON.stringify(res.status, null, 2));
    else if (cmd === 'notify') console.log(`An ${res.envelopes} Gerät(e) unterwegs.`);
    else console.log('Kopplung aufgehoben.');
    return;
  }
  if (cmd !== 'run') throw new Error(`Unbekannter Befehl ${cmd} (run, pair, status, unpair)`);
  const gw = new Gateway(o);
  await gw.start();
  const control = serveControl(gw, o.control);
  const stop = async () => {
    control.close();
    await gw.stop();
    process.exit(0);
  };
  process.on('SIGTERM', stop);
  process.on('SIGINT', stop);
}

module.exports = { main, parse, options, bridgeOptions, callSocketOptions };
