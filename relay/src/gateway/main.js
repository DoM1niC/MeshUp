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
 * Mandanten (Bridge-Link 1.18, tenant.v1; tenants.js) – weitere MeshUp-Konten, je Konto eine eigene Gateway-Instanz
 * (eigener Schlüssel B_i, eigener Datenordner <data>/tenants/<id>/) im selben Prozess mit allen Netzen der Bridges, die
 * tenant.v1 nennen: eine Kopplung, eine Bridge in der App; den Kindprozess eines Netzes legt die Bridge erst an, wenn sich
 * der Mandant dort anmeldet:
 *   reserve [--ttl <min>]   neuen Mandanten anlegen und Kopplungslink/QR ausgeben wie pair (Standard 30 min). Ein
 *                    Bridge-Name dahinter (v1) wird ignoriert. Der Betreiber ist nicht an „open“ und die Grenzen der Seite
 *                    gebunden, wohl aber an --tenant-max.
 *   tenants          Mandanten als JSON (Zustand, Fristen, angelegte Netze, Geräte – ohne Konten und Token)
 *   tenant-delete <id> [--keep-login]  Mandanten löschen; Standard mit Abmelden in allen Netzen (WhatsApp: verknüpftes Gerät weg)
 *   open [on|off]    Notschalter für die Landingpage (provision.sock): neue Anbindungen über die Seite erlaubt? (gespeichert)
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
 *   --tenants on|off        Mandanten (Standard on – tut nichts, solange keine Bridge tenant.v1 nennt; off: keine
 *                           Mandanten-Instanzen, tenants.json bleibt, die Seite bekommt „closed“)
 *   --tenant-max <n>        höchstens so viele Mandanten (Konten) an diesem Gateway (Standard 15); die max der Bridges
 *                           (tenants.max) begrenzen nur, wie viele davon gleichzeitig bei ihrem Netz angemeldet sind
 *   --tenant-media-max <MiB>  Medien-Speicher je Mandant (Standard 256)
 *   --tenant-name <Name>    Name der Mandanten-Bridge in der App (Standard „MeshUp-Bridge“; {network} aus v1 wird zu „MeshUp“)
 *   --provision <pfad>|off  Socket für die Landingpage (Standard off; systemd: /run/meshup-gateway-provision/provision.sock,
 *                           eigener Laufzeitordner, siehe deploy/gateway/tenants.conf): eine
 *                           JSON-Zeile hin, eine zurück – nur {"cmd":"capacity"} und {"cmd":"reserve"}, ohne IDs, Konten
 *                           oder Token in den Antworten
 *   --provision-group <g>   Gruppe des Provision-Sockets (Modus 0660; Name oder Zahl, etwa meshup-provision); liegt er in
 *                           einem eigenen Ordner des Gateways, bekommt der dieselbe Gruppe und 0750
 *   --proxy <url>           ausgehend über einen Proxy (../proxy.js): socks5://[user:pass@]host:port oder http://…; ohne
 *                           Angabe MESHUP_GATEWAY_PROXY bzw. MESHUP_PROXY, „off“ = direkt. Gilt für die Verbindungen zu den
 *                           Nodes (Steuer- und Datenverbindungen, auch der Mandanten) und die Weckrufe – ohne Rückfall auf
 *                           direkt. Bridge-, Call-, Steuer- und Provision-Sockets sowie --listen (LAN) bleiben lokal.
 */
const fs = require('node:fs');
const net = require('node:net');
const path = require('node:path');
const { Gateway } = require('./gateway');
const { Pairing, links, terminalQr } = require('./pairing');
const { loadIdentity } = require('./store');
const { DEFAULT_SOCKET, NAME } = require('./bridges');
const { TenantManager, ERRORS: TENANT_ERRORS, DEFAULT_MAX: TENANT_MAX, DEFAULT_NAME: TENANT_NAME } = require('./tenants');
const { TENANT_ID } = require('./bridgelink');
const { parseProxy, proxyFetch, proxyUrl } = require('../proxy');

/** Provision-Socket: höchstens so viel bis zum Zeilenende, so lange je Verbindung, so viele gleichzeitig. */
const PROVISION_MAX_LINE = 1024;
const PROVISION_TIMEOUT_MS = 15000;
const PROVISION_CONNECTIONS = 32;
/** Befehle über den Steuer-Socket. */
const CONTROL_COMMANDS = ['pair', 'status', 'unpair', 'notify', 'reserve', 'tenants', 'tenant-delete', 'open'];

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
    tenants: on(opt(args, 'tenants', 'on', env)),
    tenantMax: Math.min(1000, Math.max(1, Math.floor(Number(opt(args, 'tenant-max', TENANT_MAX, env))) || TENANT_MAX)),
    tenantMediaMaxBytes: Math.max(16, Number(opt(args, 'tenant-media-max', 256, env)) || 256) * 1024 * 1024,
    tenantName: String(opt(args, 'tenant-name', TENANT_NAME, env) || TENANT_NAME),
    provision: provisionPath(opt(args, 'provision', 'off', env)),
    proxy: proxyOption(opt(args, 'proxy', env.MESHUP_PROXY ?? null, env)),
    provisionGroup: (() => {
      const g = opt(args, 'provision-group', null, env);
      return g === true || g == null || String(g).trim() === '' ? null : String(g).trim();
    })(),
  };
}

/** --proxy: Angabe → {type, host, port, …} bzw. null (keiner); wirft bei einer falschen Angabe, statt still direkt zu gehen. */
function proxyOption(v) {
  if (v === true) throw new Error('--proxy: Angabe fehlt (socks5://host:port, http://host:port oder off)');
  return parseProxy(v);
}

/** --provision: „off“ bzw. leer → null, sonst absoluter Pfad. */
function provisionPath(v) {
  if (v == null || v === true) return null;
  const t = String(v).trim();
  if (!t || ['off', 'aus', 'no', 'false', '0'].includes(t.toLowerCase())) return null;
  return path.resolve(t);
}

/** Gruppe → GID (Zahl oder Name aus /etc/group); null, wenn unbekannt. */
function groupId(group) {
  if (/^\d+$/.test(group)) return Number(group);
  try {
    for (const line of fs.readFileSync('/etc/group', 'utf8').split('\n')) {
      const [name, , gid] = line.split(':');
      if (name === group && /^\d+$/.test(gid || '')) return Number(gid);
    }
  } catch {
    // keine /etc/group
  }
  return null;
}

/** Eine Anfrage an den Steuer-Socket (siehe Kopf); liefert die Antwort. */
async function controlAnswer(gw, tenants, req) {
  switch (req.cmd) {
    case 'pair':
      return { ok: true, ...gw.startPairing({ ttlMs: req.ttlMs, replace: !!req.replace }) };
    case 'status':
      return { ok: true, status: { ...gw.status(), ...(tenants ? { tenants: tenants.summary() } : {}) } };
    case 'notify':
      if (!gw.owner.bound) throw new Error('Noch kein Besitzer');
      return { ok: true, envelopes: gw.sendText(String(req.text || '').slice(0, 4000), { wake: true }).length };
    case 'unpair':
      gw.unpair('unpair');
      return { ok: true };
    default:
      break;
  }
  if (!CONTROL_COMMANDS.includes(req.cmd)) return { ok: false, error: `unbekannter Befehl ${req.cmd}` };
  if (!tenants) throw new Error('Mandanten aus (--tenants off)');
  switch (req.cmd) {
    case 'reserve':
      // Ein Bridge-Name (v1) wird ignoriert: ein Mandant bekommt alle Netze.
      return { ok: true, tenant: true, ...(await tenants.reserve(null, { ttlMs: req.ttlMs, operator: true })) };
    case 'tenants': {
      const c = tenants.capacity();
      return { ok: true, open: tenants.open, free: c.free, max: c.max, tenants: tenants.list() };
    }
    case 'tenant-delete': {
      const id = String(req.id || '').toLowerCase();
      if (!TENANT_ID.test(id)) throw new Error('tenant-delete <id> (16 Zeichen 0–9a–f, siehe meshup-gateway tenants)');
      if (!tenants.tenants[id]) throw new Error(`Mandant ${id} unbekannt`);
      return { ok: true, ...(await tenants.delete(id, { logout: !req.keepLogin, reason: 'Betreiber' })) };
    }
    case 'open':
      return { ok: true, open: typeof req.on === 'boolean' ? tenants.setOpen(req.on) : tenants.open };
    default:
      return { ok: false, error: `unbekannter Befehl ${req.cmd}` };
  }
}

/**
 * Eine Zeile JSON von einem Unix-Socket lesen und mit answer(req) beantworten (eine Zeile zurück, dann Ende). Mehr als
 * maxLine ohne Zeilenende schließt die Verbindung.
 */
function lineServer(answer, { maxLine = 4096, timeoutMs = 0, badJson = { ok: false, error: 'kein JSON' } } = {}) {
  return net.createServer((socket) => {
    let buf = '';
    let done = false;
    socket.setEncoding('utf8');
    if (timeoutMs) socket.setTimeout(timeoutMs, () => socket.destroy());
    socket.on('data', (d) => {
      if (done) return;
      buf += d;
      const nl = buf.indexOf('\n');
      if (nl < 0) {
        if (buf.length > maxLine) {
          done = true;
          socket.destroy();
        }
        return;
      }
      done = true;
      let req;
      try {
        req = JSON.parse(buf.slice(0, nl));
      } catch {
        socket.end(`${JSON.stringify(badJson)}\n`);
        return;
      }
      Promise.resolve()
        .then(() => answer(req && typeof req === 'object' && !Array.isArray(req) ? req : {}))
        .catch((err) => ({ ok: false, error: err.message }))
        .then((res) => {
          if (!socket.destroyed) socket.end(`${JSON.stringify(res)}\n`);
        });
    });
    socket.on('error', () => {});
  });
}

/** Steuer-Socket: eine JSON-Zeile hin, eine zurück. Nur für den eigenen Benutzer (0600) bzw. root. */
function serveControl(gw, file, tenants = null) {
  try {
    fs.unlinkSync(file);
  } catch {
    // war nicht da
  }
  const server = lineServer((req) => controlAnswer(gw, tenants, req));
  server.listen(file, () => {
    try {
      fs.chmodSync(file, 0o600);
    } catch {
      // egal
    }
  });
  return server;
}

/**
 * Antwort des Provision-Sockets (nur für die Landingpage): capacity bzw. reserve – ohne IDs, Konten oder Token.
 * capacity: Plätze am Gateway (free/max, Konten) und je Netz der verbundenen Bridges mit tenant.v1 (free/max laut
 * tenants.max der Bridge). reserve: ein Feld bridge (v1) wird ignoriert; Fehler genau full, closed, busy, unknown (keine
 * Bridge mit tenant.v1), rate. Eine kaputte bzw. unbekannte Anfrage bad_request.
 */
async function provisionAnswer(tenants, req) {
  if (req.cmd === 'capacity') {
    if (!tenants) return { ok: true, open: false, free: 0, max: 0, networks: [] };
    const c = tenants.capacity();
    return { ok: true, open: c.open, free: c.free, max: c.max, networks: c.networks.map((n) => ({ network: n.network, name: n.name, free: n.free, max: n.max })) };
  }
  if (req.cmd === 'reserve') {
    if (!tenants) return { ok: false, error: 'closed' };
    try {
      const r = await tenants.reserve();
      return { ok: true, link: r.link, expiresAt: r.expiresAt, name: r.name };
    } catch (err) {
      return { ok: false, error: TENANT_ERRORS.has(err.code) ? err.code : 'busy' };
    }
  }
  return { ok: false, error: 'bad_request' };
}

/**
 * Provision-Socket für die Landingpage (site/server.js): eine JSON-Zeile hin, eine zurück, nichts sonst. Modus 0660, mit
 * group (--provision-group) dieser Gruppe – der Dienst der Seite ist ihr Mitglied (SupplementaryGroups), sonst niemand.
 * Liegt der Socket in einem eigenen Ordner des Gateways (systemd: RuntimeDirectory=meshup-gateway-provision, darin nur der
 * Socket), bekommt auch der Ordner diese Gruppe und 0750 – sonst käme die Seite nicht hinein (RuntimeDirectoryMode gilt für
 * alle Laufzeitordner der Unit, und der von control.sock bleibt 0700). Einen geteilten Ordner fasst das Gateway nicht an.
 */
function serveProvision(tenants, file, { group = null, log = (m) => console.log(m) } = {}) {
  try {
    fs.unlinkSync(file);
  } catch {
    // war nicht da
  }
  const server = lineServer((req) => provisionAnswer(tenants, req), { maxLine: PROVISION_MAX_LINE, timeoutMs: PROVISION_TIMEOUT_MS, badJson: { ok: false, error: 'bad_request' } });
  server.maxConnections = PROVISION_CONNECTIONS;
  server.listen(file, () => {
    try {
      fs.chmodSync(file, 0o660);
      if (group) {
        const gid = groupId(group);
        if (gid == null) log(`Provision-Socket: Gruppe „${group}“ unbekannt – nur für den eigenen Benutzer`);
        else {
          fs.chownSync(file, -1, gid);
          const dir = path.dirname(file);
          const own = fs.statSync(dir).uid === process.getuid?.();
          const alone = fs.readdirSync(dir).every((n) => n === path.basename(file));
          if (own && alone) {
            fs.chownSync(dir, -1, gid);
            fs.chmodSync(dir, 0o750);
          } else log(`Provision-Socket: Ordner ${dir} ist kein eigener – bleibt, wie er ist (die Seite braucht dort x)`);
        }
      }
    } catch (err) {
      log(`Provision-Socket ${file}: ${err.message}`);
    }
    log(`Provision-Socket für die Seite: ${file}${group ? ` (Gruppe ${group})` : ''}`);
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
  // reserve: der Kopplungslink steht unter link (pair: bridge).
  const link = r.tenant ? r.link : r.bridge;
  const qr = terminalQr(link);
  const out = [
    ...(r.tenant
      ? [`Mandant ${r.id} („${r.name}“, Netze: ${(r.networks || []).join(', ') || '–'}) – löschen mit: meshup-gateway tenant-delete ${r.id}`]
      : []),
    `Kopplung bis ${until} Uhr, für genau ein Konto. Bridge-Schlüssel ${r.key.slice(0, 16)}…`,
    '',
    'App mit Bridge-Unterstützung: Einstellungen → Erweitert → Verbundene Netze → Bridge koppeln, diesen Link bzw. QR-Code:',
    link,
    ...(qr ? ['', qr] : ['(QR-Code im Terminal: Paket qrencode installieren)']),
    // Mandanten ohne Kompatibilitätsmodus: ältere Apps können damit nichts anfangen.
    ...(r.tenant
      ? []
      : ['Ältere App (Übergang): den Kontakt hinzufügen und ihm danach diese Nachricht schicken:', `  Kontakt: ${r.contact}`, `  Nachricht: ${r.code}`]),
  ];
  console.log(out.join('\n'));
}

async function main(argv = process.argv.slice(2)) {
  const args = parse(argv);
  const cmd = args._[0] || 'run';
  const o = options(args);
  if (CONTROL_COMMANDS.includes(cmd)) {
    const req = { cmd, replace: !!args.replace, ttlMs: args.ttl ? Number(args.ttl) * 60000 : undefined, text: args._.slice(1).join(' ') };
    if (cmd === 'tenant-delete') {
      req.id = args._[1] || '';
      req.keepLogin = !!args['keep-login'];
    }
    if (cmd === 'open' && args._[1] !== undefined) {
      const v = String(args._[1]).toLowerCase();
      if (!['on', 'off', 'an', 'aus'].includes(v)) throw new Error('open on|off');
      req.on = v === 'on' || v === 'an';
    }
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
    if (cmd === 'pair' || cmd === 'reserve') printPairing(res);
    else if (cmd === 'status') console.log(JSON.stringify(res.status, null, 2));
    else if (cmd === 'notify') console.log(`An ${res.envelopes} Gerät(e) unterwegs.`);
    else if (cmd === 'tenants') console.log(JSON.stringify({ open: res.open, free: res.free, max: res.max, tenants: res.tenants }, null, 2));
    else if (cmd === 'tenant-delete') console.log(res.pending ? 'Wird gelöscht – die Bridge bestätigt es noch nicht, das Gateway versucht es weiter.' : 'Mandant gelöscht.');
    else if (cmd === 'open') console.log(`Neue Anbindungen über die Seite: ${res.open ? 'offen' : 'geschlossen'}`);
    else console.log('Kopplung aufgehoben.');
    return;
  }
  if (cmd !== 'run') throw new Error(`Unbekannter Befehl ${cmd} (run, ${CONTROL_COMMANDS.join(', ')})`);
  // Ein gemeinsamer fetch über den Proxy für das Gateway und alle Mandanten (eine Verbindungsreserve).
  if (o.proxy) {
    o.fetch = proxyFetch(o.proxy);
    console.log(`Ausgehend (Mesh-Node, Weckrufe) über den Proxy ${proxyUrl(o.proxy)}`);
  }
  const gw = new Gateway(o);
  const tenants = o.tenants
    ? new TenantManager({
        dataDir: o.dataDir,
        owner: gw,
        base: { nodes: o.nodes, advertise: o.advertise, wakeHosts: o.wakeHosts, wakeInsecure: o.wakeInsecure, netDevices: o.netDevices, proxy: o.proxy, fetch: o.fetch },
        name: o.tenantName,
        max: o.tenantMax,
        mediaMaxBytes: o.tenantMediaMaxBytes,
      })
    : null;
  if (!tenants && fs.existsSync(path.join(o.dataDir, 'tenants.json'))) console.log('Mandanten aus (--tenants off): die Mandanten in tenants.json laufen nicht');
  await gw.start();
  await tenants?.start();
  const control = serveControl(gw, o.control, tenants);
  const provision = o.provision ? serveProvision(tenants, o.provision, { group: o.provisionGroup }) : null;
  const stop = async () => {
    control.close();
    provision?.close();
    await tenants?.stop();
    await gw.stop();
    process.exit(0);
  };
  process.on('SIGTERM', stop);
  process.on('SIGINT', stop);
}

module.exports = { main, parse, options, bridgeOptions, callSocketOptions, serveControl, serveProvision, askControl, controlAnswer, provisionAnswer, groupId };
