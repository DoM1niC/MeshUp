'use strict';

/**
 * Mandanten v2 (Bridge-Link 1.18, tenant.v1; src/gateway/tenants.js): ein Mandant = ein MeshUp-Konto über alle Netze – eine
 * Gateway-Instanz mit eigenem Schlüssel und Datenordner, darin alle Bridges mit tenant.v1, zunächst schlafend. Simuliert mit
 * zwei FakeBridges (WhatsApp „main“, Signal „signal“), die je Mandant eine weitere FakeBridge als „Kindprozess“ mit eigenem
 * Token starten, echtem Mesh-Node und App-Geräten (sim-device.js).
 * Geprüft: Koppeln → NetHello mit allen Netzen (schlafend) → net-login-start weckt nur die Bridge des Netzes (tenant.create
 * nur dort) und der Login-Schritt kommt an; capacity beim Wecken → net-result mit Meldung; andere Anfragen wecken nicht;
 * Neustart (geweckte laufen, schlafende schlafen); Löschen an allen geweckten Bridges; Abgleich; Migration v1 → v2;
 * --tenant-max; Haken taken; Fristen mit Fake-Uhr; provision.sock, control.sock und dass ohne tenant.v1 alles wie bisher ist.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { KeyPair } = require('../src/noise');
const { Relay } = require('../src/relay');
const { Gateway } = require('../src/gateway/gateway');
const { TenantManager, hasLogin, template, tenantName } = require('../src/gateway/tenants');
const { FEATURES } = require('../src/gateway/bridgelink');
const { parse, options, serveControl, serveProvision, askControl } = require('../src/gateway/main');
const { FakeBridge } = require('./fake-bridge');
const { SimDevice, signedList, APP_FEATURES, NETWORKS } = require('./sim-device');

const wait = (ms) => new Promise((r) => setTimeout(r, ms));
const MIN = 60 * 1000;
const HOUR = 60 * MIN;
const DAY = 24 * HOUR;

async function until(cond, timeoutMs = 4000, what = 'Bedingung') {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (await cond()) return;
    await wait(20);
  }
  throw new Error(`${what} nicht erfüllt`);
}

let seq = 0;
const sha = (hex) => crypto.createHash('sha256').update(Buffer.from(hex, 'hex')).digest('hex');
const secretOf = (link) => Buffer.from(/[?&]s=([A-Za-z0-9_-]+)/.exec(link)[1], 'base64url');
const registry = (ctx) => JSON.parse(fs.readFileSync(path.join(ctx.dir, 'gw', 'tenants.json'), 'utf8'));

/**
 * Haupt-Gateway mit den Bridges „main“ (WhatsApp) und „signal“ (Signal) und TenantManager. tenants/signal: max der
 * jeweiligen Bridge (null = ohne tenant.v1); max: --tenant-max; relay: echter Mesh-Node für Geräte; clock: Fake-Uhr {t}
 * für den TenantManager und die Mandanten-Instanzen.
 */
async function setup(t, { tenants = 3, signal = 3, max = 15, relay = false, limits = {}, clock = null, dir = null } = {}) {
  dir ??= fs.mkdtempSync(path.join(os.tmpdir(), `mgt-${process.pid}-${seq++}-`));
  const ctx = { dir, logs: [], devices: [], clock, max };
  if (relay) {
    ctx.relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
    ctx.port = await ctx.relay.listen(0, '127.0.0.1');
  }
  ctx.wa = new FakeBridge({ socketPath: path.join(dir, 'wa.sock') });
  ctx.bridge = ctx.wa;
  if (tenants != null) ctx.wa.enableTenants({ max: tenants, dir: path.join(dir, 't-wa') });
  ctx.sig = new FakeBridge({
    socketPath: path.join(dir, 'sig.sock'),
    network: 'signal',
    displayName: 'Signal',
    login: '4915198765432',
    loginFlows: [{ id: 'qr', name: 'QR-Code' }],
    upstream: { 'go.mau.fi/mautrix-signal': 'v0.2610.0' },
  });
  ctx.sig.tenantDir = path.join(dir, 't-sig');
  if (signal != null) ctx.sig.enableTenants({ max: signal, dir: ctx.sig.tenantDir });
  await ctx.wa.listen();
  await ctx.sig.listen();
  ctx.nodes = relay ? [`127.0.0.1:${ctx.port}`] : [];
  ctx.limits = { unpairDelayMs: 50, ...limits };
  await start(ctx);
  t.after(async () => {
    for (const d of ctx.devices) d.close();
    await stop(ctx);
    ctx.wa.close();
    ctx.sig.close();
    ctx.relay?.close();
    fs.rmSync(dir, { recursive: true, force: true });
  });
  return ctx;
}

async function start(ctx) {
  const log = (m) => ctx.logs.push(m);
  ctx.gw = new Gateway({
    dataDir: path.join(ctx.dir, 'gw'),
    nodes: ctx.nodes,
    bridges: [
      { name: 'main', socketPath: ctx.wa.socketPath, token: 'wa-token' },
      { name: 'signal', socketPath: ctx.sig.socketPath, token: 'sig-token' },
    ],
    name: 'Test-Bridge',
    wakeInsecure: true,
    log,
  });
  ctx.tm = new TenantManager({
    dataDir: path.join(ctx.dir, 'gw'),
    owner: ctx.gw,
    base: { nodes: ctx.nodes, advertise: ctx.nodes, wakeInsecure: true },
    max: ctx.max,
    limits: ctx.limits,
    gatewayOptions: { wakeConnectMs: 5000 },
    log,
    ...(ctx.clock ? { now: () => ctx.clock.t } : {}),
  });
  await ctx.gw.start();
  await ctx.tm.start();
  await until(() => ctx.gw.bridges.get('main').connected && ctx.gw.bridges.get('signal').connected, 3000, 'Besitzer-Links');
  ctx.stopped = false;
}

async function stop(ctx) {
  if (ctx.stopped) return;
  ctx.stopped = true;
  await ctx.tm.stop();
  await ctx.gw.stop();
}

/** Mandant direkt binden (ohne Netz): bindOwner der Instanz mit dem Geheimnis aus dem Link. */
async function bindDirect(ctx, r, account = KeyPair.generate().publicKey.toString('hex')) {
  const inst = ctx.tm.gateway(r.id);
  const res = await inst.bindOwner(account, account, secretOf(r.link), 'Test');
  return { inst, account, res };
}

/** Bridge einer Instanz direkt wecken (wie net-login-start), bis ihr Link zum Kindprozess steht. */
async function wake(inst, name) {
  await inst.wakeBridge(inst.bridges.get(name));
  assert.equal(inst.bridges.get(name).connected, true);
}

/** Texte, die eine Instanz an ihre Geräte schickt. */
function spyTexts(inst) {
  const texts = [];
  const orig = inst.sendText.bind(inst);
  inst.sendText = (text, o) => {
    texts.push(text);
    return orig(text, o);
  };
  return texts;
}

/** App-Gerät mit Net*-Payloads, mit dem Mesh-Node verbunden und mit einer Sitzung zu key. */
async function device(ctx, key, name = 'A') {
  const keys = KeyPair.generate();
  const d = new SimDevice({ keys, name, features: APP_FEATURES | NETWORKS, list: signedList(keys, 1, [{ keys: KeyPair.generate() }]), listVersion: 1 });
  ctx.devices.push(d);
  await d.connectRelay(ctx.port, [key]);
  d.connectTo(key);
  await d.waitLink();
  return d;
}

/** Gerät koppeln (net-pair mit dem Geheimnis aus dem Link). */
async function pair(ctx, r) {
  const inst = ctx.tm.gateway(r.id);
  const a = await device(ctx, inst.myKey);
  a.send(inst.myKey, { $type: 'net-pair', secret: secretOf(r.link), name: 'A' });
  await a.waitFor((p) => p.$type === 'net-result' && p.id === 'net-pair' && p.ok, 4000, 'Kopplung');
  return { a, inst };
}

// ---------------------------------------------------------------- ohne Netz

test('Schalter: --tenants, --tenant-max, --tenant-media-max, --tenant-name, --provision, --provision-group', () => {
  const plain = options(parse(['--gateway', 'run']), {});
  assert.equal(plain.tenants, true, 'Standard an');
  assert.equal(plain.tenantMax, 15);
  assert.equal(plain.tenantMediaMaxBytes, 256 * 1024 * 1024);
  assert.equal(plain.tenantName, 'MeshUp-Bridge');
  assert.equal(plain.provision, null, 'Standard aus');
  assert.equal(plain.provisionGroup, null);
  const o = options(parse(['--tenants', 'off', '--tenant-max', '4', '--tenant-media-max', '64', '--tenant-name', 'Meine Bridge', '--provision', '/run/meshup-gateway-provision/provision.sock', '--provision-group', 'meshup-provision']), {});
  assert.deepEqual([o.tenants, o.tenantMax, o.tenantMediaMaxBytes, o.tenantName, o.provision, o.provisionGroup], [false, 4, 64 * 1024 * 1024, 'Meine Bridge', '/run/meshup-gateway-provision/provision.sock', 'meshup-provision']);
  const env = options(parse([]), { MESHUP_GATEWAY_PROVISION: 'off', MESHUP_GATEWAY_TENANTS: 'on', MESHUP_GATEWAY_TENANT_MAX: '0' });
  assert.deepEqual([env.provision, env.tenants, env.tenantMax], [null, true, 15]);
  // {network} (v1) gibt es nicht mehr: aus dem alten Standard wird der neue.
  assert.equal(tenantName('{network}-Bridge'), 'MeshUp-Bridge');
  assert.equal(tenantName(''), 'MeshUp-Bridge');
  // Das Gateway nennt tenant.v1 immer (Bridge-Link 1.18).
  assert.ok(FEATURES.includes('tenant.v1'));
});

test('Vorlage einer schlafenden Bridge: Netze, Abläufe, caps, Features – ohne Anrufe, tenant.v1, Besitzer, Instanz, seq', () => {
  const hello = {
    version: 'v1',
    sourceUrl: 'https://example.invalid',
    upstream: { a: 'b' },
    networks: [{ id: 'whatsapp', displayName: 'WhatsApp', loginFlows: [{ id: 'qr' }], caps: { ffmpeg: true } }],
    instance: 'abc',
    oldestSeq: 3,
    latestSeq: 9,
    owner: '@a_1234:bridge.meshup.invalid',
    features: ['login.v1', 'call.v2', 'media.v1', 'tenant.v1'],
    calls: { socket: '/run/x/call.sock', proto: 1 },
  };
  assert.deepEqual(template(hello), {
    version: 'v1',
    sourceUrl: 'https://example.invalid',
    upstream: { a: 'b' },
    networks: hello.networks,
    features: ['login.v1', 'media.v1'],
  });
  assert.equal(template(null), null);
});

test('Ohne tenant.v1 bei den Bridges: alles wie bisher – keine tenant.*-Anfragen, keine Plätze, hello mit 1.19', async (t) => {
  const ctx = await setup(t, { tenants: null, signal: null });
  const { wa, sig, gw, tm } = ctx;
  const hello = wa.hellos.at(-1);
  assert.equal(hello.minor, 27);
  assert.ok(hello.features.includes('tenant.v1'), 'das Gateway nennt es immer');
  assert.equal(gw.bridges.get('main').link.tenants, null);
  assert.deepEqual(tm.capacity(), { open: true, free: 0, max: 15, networks: [] });
  await assert.rejects(tm.reserve(), (err) => err.code === 'unknown');
  await assert.rejects(tm.reserve(null, { operator: true }), (err) => err.code === 'unknown');
  await tm.sweep();
  assert.ok(![...wa.requests, ...sig.requests].some((q) => q.t.startsWith('tenant.')));
  assert.ok(!fs.existsSync(path.join(ctx.dir, 'gw', 'tenants')));
  // Die Geräte sehen tenant.v1 nie (nur Gateway ↔ Bridge); das Haupt-Gateway hat keine schlafenden Bridges.
  assert.ok(!gw.netHello().features.includes('tenant.v1'));
  assert.ok(gw.bridges.list.every((c) => !c.sleeping && c.reachable === c.connected));
  assert.equal(gw.sleepersChanged(), false);
});

test('Plätze: --tenant-max zählt Konten, closed, busy, rate, unknown; reserve legt bei keiner Bridge etwas an', async (t) => {
  const clock = { t: Date.now() };
  const ctx = await setup(t, { tenants: 2, signal: 5, max: 3, clock, limits: { reservedMax: 2, perHour: 3 } });
  const { tm, wa, sig } = ctx;
  assert.deepEqual(tm.capacity(), {
    open: true,
    free: 3,
    max: 3,
    networks: [
      { network: 'whatsapp', name: 'WhatsApp', free: 2, max: 2 },
      { network: 'signal', name: 'Signal', free: 5, max: 5 },
    ],
  });
  const r1 = await tm.reserve('main');
  assert.match(r1.link, /^meshup:\/\/bridge\?k=[A-Za-z0-9_-]+&s=[A-Za-z0-9_-]{22}&n=MeshUp-Bridge&v=1$/);
  assert.equal(r1.name, 'MeshUp-Bridge');
  assert.deepEqual(r1.networks, ['whatsapp', 'signal']);
  assert.equal(r1.expiresAt, clock.t + 30 * MIN);
  // Noch kein Kindprozess irgendwo; je Netz bleibt alles frei, am Gateway ein Platz weniger.
  assert.deepEqual([wa.tenantCreates, sig.tenantCreates], [[], []]);
  assert.deepEqual(tm.tenants[r1.id].bridges, {});
  assert.deepEqual([tm.capacity().free, tm.capacity().networks.map((n) => n.free)], [2, [2, 5]]);
  await tm.reserve();
  // Zwei offene Reservierungen: die Seite muss warten, der Betreiber nicht.
  await assert.rejects(tm.reserve(), (err) => err.code === 'busy');
  const op = await tm.reserve(null, { operator: true, ttlMs: 5 * MIN });
  assert.equal(op.expiresAt, clock.t + 5 * MIN);
  // --tenant-max erreicht: auch der Betreiber bekommt full.
  assert.equal(tm.capacity().free, 0);
  await assert.rejects(tm.reserve(null, { operator: true }), (err) => err.code === 'full');
  // Notschalter: geschlossen für die Seite, gespeichert.
  tm.setOpen(false);
  await assert.rejects(tm.reserve(), (err) => err.code === 'closed');
  assert.equal(registry(ctx).open, false);
  tm.setOpen(true);
  // Aufräumen, dann je Stunde begrenzt: Abgelehntes (busy, closed) zählt nicht, die dritte Reservierung der Seite geht.
  for (const id of Object.keys(tm.tenants)) await tm.delete(id, { logout: false });
  assert.deepEqual([wa.tenantDeletes, sig.tenantDeletes], [[], []], 'nichts angelegt, nichts zu löschen');
  await tm.reserve();
  await assert.rejects(tm.reserve(), (err) => err.code === 'rate');
  clock.t += HOUR + 1;
  await tm.reserve();
  // Reservierungs-ID: 16 Zeichen 0–9a–f, Datenordner 0700, Registry 0600 (Version 2).
  const [id] = Object.keys(tm.tenants);
  assert.match(id, /^[0-9a-f]{16}$/);
  assert.equal(fs.statSync(path.join(ctx.dir, 'gw', 'tenants', id)).mode & 0o777, 0o700);
  assert.equal(fs.statSync(path.join(ctx.dir, 'gw', 'tenants.json')).mode & 0o777, 0o600);
  assert.equal(registry(ctx).version, 2);
  // Ohne verbundene Bridge mit tenant.v1: unknown, free 0.
  wa.tenantMax = null;
  sig.tenantMax = null;
  wa.features = wa.features.filter((f) => f !== 'tenant.v1');
  sig.features = sig.features.filter((f) => f !== 'tenant.v1');
  wa.client.destroy();
  sig.client.destroy();
  await until(() => !ctx.gw.bridges.get('main').connected && !ctx.gw.bridges.get('signal').connected, 2000, 'getrennt');
  await until(() => ctx.gw.bridges.get('main').connected && ctx.gw.bridges.get('signal').connected, 4000, 'wieder verbunden');
  assert.deepEqual(tm.capacity(), { open: true, free: 0, max: 3, networks: [] });
  await assert.rejects(tm.reserve(null, { operator: true }), (err) => err.code === 'unknown');
});

test('Haken in bindOwner: Besitzer des Haupt-Gateways und ein Konto mit Anbindung bekommen „taken“, die Kopplung bleibt offen', async (t) => {
  const ctx = await setup(t, { relay: true });
  const { tm, gw } = ctx;
  // Der Besitzer des Haupt-Gateways …
  const owner = KeyPair.generate();
  gw.owner.bind(owner.publicKey.toString('hex'));
  const r1 = await tm.reserve();
  const inst = tm.gateway(r1.id);
  // … koppelt über ein echtes Gerät (Hauptgerät = Konto) mit dem Link des Mandanten: abgelehnt mit Grund.
  const o = new SimDevice({ keys: owner, name: 'Besitzer', features: APP_FEATURES | NETWORKS });
  ctx.devices.push(o);
  await o.connectRelay(ctx.port, [inst.myKey]);
  o.connectTo(inst.myKey);
  await o.waitLink();
  o.send(inst.myKey, { $type: 'net-pair', secret: secretOf(r1.link), name: 'Besitzer' });
  const refused = (await o.waitFor((p) => p.$type === 'net-result' && p.id === 'net-pair', 4000, 'Ablehnung')).payload;
  assert.equal(refused.ok, false);
  assert.equal(refused.error.code, 'taken');
  assert.match(refused.error.message, /schon eine Anbindung/);
  assert.equal(inst.owner.bound, false);
  assert.equal(inst.pairing.active, true, 'Kopplung bleibt offen, kein Fehlversuch');
  assert.equal(tm.tenants[r1.id].state, 'reserved');
  // Ein anderes Konto koppelt mit demselben Link.
  const { account, res } = await bindDirect(ctx, r1);
  assert.equal(res.ok, true);
  assert.equal(tm.tenants[r1.id].state, 'bound');
  assert.equal(tm.tenants[r1.id].account, sha(account));
  // Dasselbe Konto ein zweites Mal (egal für welche Netze – ein Mandant hat alle): taken.
  const r2 = await tm.reserve();
  const again = await tm.gateway(r2.id).bindOwner(account, account, secretOf(r2.link), 'Test');
  assert.deepEqual([again.ok, again.code], [false, 'taken']);
  assert.equal(tm.tenants[r2.id].state, 'reserved');
  // Ohne Haken (Besitzer-Gateway): jedes Konto mit gültigem Geheimnis, wie bisher.
  const p = gw.startPairing({ replace: true });
  assert.equal((await gw.bindOwner(account, account, secretOf(p.bridge), 'Test')).ok, true);
});

// ---------------------------------------------------------------- Aufwecken

test('Mandant: koppeln → NetHello mit allen Netzen (schlafend) → net-login-start für Signal weckt nur Signal, Login-Schritt kommt an', async (t) => {
  const ctx = await setup(t, { relay: true });
  const { tm, wa, sig } = ctx;
  const r = await tm.reserve();
  const entry = tm.tenants[r.id];
  const inst = tm.gateway(r.id);
  assert.notEqual(inst.myKey, ctx.gw.myKey, 'eigener Schlüssel B_i');
  assert.ok(r.link.includes(`k=${Buffer.from(inst.myKey, 'hex').toString('base64url')}`));
  assert.deepEqual(inst.bridges.list.map((c) => [c.name, c.sleeping, c.reachable, c.connected]), [
    ['main', true, true, false],
    ['signal', true, true, false],
  ]);
  // Kindprozesse kommen auf Signal: den Login-Start beantwortet der Kindprozess mit einem Vorgang.
  sig.on('tenant-create', (x) => {
    x.child.replies['net.login.start'] = (b) => (b.flow === 'qr' ? { process: 'proc-sig-1' } : { error: { code: 'bad_request', message: 'flow' } });
  });
  const { a } = await pair(ctx, r);
  assert.equal(entry.state, 'bound');
  assert.equal(entry.account, sha(a.key));
  assert.ok(!fs.readFileSync(path.join(ctx.dir, 'gw', 'tenants.json'), 'utf8').includes(a.key), 'kein Konto im Klartext');
  // NetHello: beide Netze mit Abläufen, verbunden (die Besitzer-Links stehen), ohne tenant.v1; Name der Mandanten-Bridge.
  const hello = (await a.waitFor((p) => p.$type === 'net-hello', 4000, 'NetHello')).payload;
  assert.deepEqual(hello.networks.map((n) => [n.id, n.loginFlows.map((f) => f.id)]), [['whatsapp', ['phone']], ['signal', ['qr']]]);
  assert.equal(hello.connected, true);
  assert.ok(!hello.features.includes('tenant.v1') && !hello.features.includes('call.v2'));
  assert.ok(hello.features.includes('login.v1'));
  assert.equal(hello.name, 'MeshUp-Bridge');
  assert.equal(hello.owner, '', 'kein Besitzer der Bridge (der gehört dem Haupt-Gateway)');
  assert.equal((await a.waitFor((p) => p.$type === 'profile')).payload.name, 'MeshUp-Bridge');
  // Anfragen an schlafende Bridges wecken nicht: Kontakte leer, Befehle „nicht angemeldet“.
  a.send(inst.myKey, { $type: 'net-cmd', id: 'k', cmd: 'contacts', args: '{}' });
  const contacts = (await a.waitFor((p) => p.$type === 'net-result' && p.id === 'k', 4000, 'Kontakte')).payload;
  assert.deepEqual([contacts.ok, JSON.parse(contacts.data)], [true, { contacts: [] }]);
  a.send(inst.myKey, { $type: 'net-cmd', id: 'r', cmd: 'resolve_identifier', args: JSON.stringify({ network: 'whatsapp', identifier: '+491701234567' }) });
  const resolve = (await a.waitFor((p) => p.$type === 'net-result' && p.id === 'r', 4000, 'resolve')).payload;
  assert.deepEqual([resolve.ok, resolve.error.code], [false, 'not_logged_in']);
  assert.match(resolve.error.message, /WhatsApp/);
  assert.deepEqual([wa.tenantCreates, sig.tenantCreates], [[], []]);
  // Login bei Signal: weckt nur Signal (tenant.create nur dort), der Login-Start geht an den Kindprozess.
  a.send(inst.myKey, { $type: 'net-login-start', flow: 'qr', network: 'signal' });
  const started = (await a.waitFor((p) => p.$type === 'net-result' && p.id === 'net-login-start', 8000, 'Login gestartet')).payload;
  assert.equal(started.ok, true, JSON.stringify(started.error));
  assert.equal(JSON.parse(started.data).process, 'proc-sig-1');
  assert.deepEqual([wa.tenantCreates, sig.tenantCreates], [[], [r.id]]);
  const child = sig.tenants.get(r.id).child;
  assert.equal(child.hellos.at(-1).token, sig.tenants.get(r.id).token);
  assert.ok(child.requests.some((q) => q.t === 'net.login.start'));
  assert.ok(!wa.requests.some((q) => q.t === 'net.login.start'));
  assert.deepEqual(Object.keys(entry.bridges), ['signal']);
  assert.equal(entry.bridges.signal.socket, sig.tenants.get(r.id).socket);
  assert.deepEqual(inst.bridges.list.map((c) => [c.name, c.sleeping]), [['main', true], ['signal', false]]);
  // Der Login-Schritt (QR) des Kindprozesses kommt beim Gerät an.
  child.emitVolatile('net.login', { process: 'proc-sig-1', network: 'signal', flow: 'qr', type: 'display_and_wait', step: 'fi.mau.signal.qr', display: { type: 'qr', data: 'sgnl://linkdevice?x' } });
  const step = (await a.waitFor((p) => p.$type === 'net-login' && p.process === 'proc-sig-1', 4000, 'Login-Schritt')).payload;
  assert.deepEqual([step.network, step.type, step.display.data], ['signal', 'display_and_wait', 'sgnl://linkdevice?x']);
  // Netz-Nachricht vom Kindprozess kommt an; das Besitzer-Gateway sieht davon nichts.
  const dm = child.setupDm();
  const ev = child.incoming(dm.chatId, dm.ghostId, 'Hallo Mandant');
  await a.waitFor((p) => p.$type === 'net-ev' && p.eventId === ev, 4000, 'Ereignis');
  assert.equal(Object.keys(ctx.gw.state.data.chats).length, 0);
  // Je Netz: Signal hat einen Platz weniger, WhatsApp nicht.
  assert.deepEqual(tm.capacity().networks.map((n) => [n.network, n.free]), [['whatsapp', 3], ['signal', 2]]);
  assert.deepEqual(tm.list()[0].networks, ['signal']);
  // Kopplung in der App aufheben: Quittung, dann löschen mit Abmelden – nur bei Signal (WhatsApp schlief), Ordner weg.
  const { acked } = a.send(inst.myKey, { $type: 'net-unpair', at: Date.now() });
  await acked;
  await until(() => !tm.tenants[r.id], 4000, 'Eintrag weg');
  assert.deepEqual([wa.tenantDeletes, sig.tenantDeletes], [[], [{ id: r.id, logout: true }]]);
  assert.ok(!fs.existsSync(path.join(ctx.dir, 'gw', 'tenants', r.id)), 'Datenordner weg');
  assert.equal(tm.gateway(r.id), null);
  assert.equal(inst.stopped, true);
  assert.deepEqual(tm.capacity().networks.map((n) => n.free), [3, 3]);
});

test('Aufwecken: alle Plätze eines Netzes belegt → net-result mit Meldung; die Bridge hat mit capacity das letzte Wort', async (t) => {
  const ctx = await setup(t, { relay: true, signal: 1 });
  const { tm, sig, wa } = ctx;
  // Ein anderer Mandant ist schon bei Signal angemeldet (der einzige Platz).
  const other = await tm.reserve();
  const { inst: o } = await bindDirect(ctx, other);
  await wake(o, 'signal');
  assert.deepEqual(sig.tenantCreates, [other.id]);
  const r = await tm.reserve();
  const { a, inst } = await pair(ctx, r);
  a.send(inst.myKey, { $type: 'net-login-start', flow: 'qr', network: 'signal' });
  const res = (await a.waitFor((p) => p.$type === 'net-result' && p.id === 'net-login-start', 6000, 'Ablehnung')).payload;
  assert.equal(res.ok, false);
  assert.equal(res.error.code, 'capacity');
  assert.equal(res.error.message, 'Für Signal sind gerade alle Plätze belegt – bitte später noch einmal');
  assert.deepEqual(sig.tenantCreates, [other.id], 'gar nicht erst gefragt');
  assert.equal(inst.bridges.get('signal').sleeping, true, 'schläft weiter');
  assert.deepEqual(tm.tenants[r.id].bridges, {});
  // WhatsApp hat Platz: geht.
  wa.on('tenant-create', (x) => {
    x.child.replies['net.login.start'] = () => ({ process: 'proc-wa-1' });
  });
  a.send(inst.myKey, { $type: 'net-login-start', flow: 'phone', network: 'whatsapp' });
  await a.waitFor((p) => p.$type === 'net-result' && p.id === 'net-login-start' && p.ok, 6000, 'WhatsApp-Login');
  assert.deepEqual(Object.keys(tm.tenants[r.id].bridges), ['main']);
  // Die Bridge selbst meldet capacity (etwa ein Mandant, den das Gateway nicht kennt): dieselbe Meldung, nichts eingetragen.
  const third = await tm.reserve();
  await bindDirect(ctx, third);
  wa.tenantMax = 1;
  await assert.rejects(tm.wake(third.id, 'main'), (err) => err.code === 'capacity' && /Für WhatsApp sind gerade alle Plätze belegt/.test(err.detail));
  assert.deepEqual(tm.tenants[third.id].bridges, {});
  // Besitzer-Link ohne tenant.v1 bzw. weg: „nicht verbunden“ wie sonst.
  await assert.rejects(tm.wake(third.id, 'nichtda'), (err) => err.code === 'network_error');
});

test('Schlafende Bridges gelten als erreichbar, solange der Besitzer-Link steht – sonst NetHello mit connected: false', async (t) => {
  const ctx = await setup(t);
  const { tm, wa, sig } = ctx;
  const r = await tm.reserve();
  const { inst } = await bindDirect(ctx, r);
  const hellos = [];
  const orig = inst.deliver.bind(inst);
  inst.deliver = (o) => {
    if (o.forNet?.$type === 'net-hello') hellos.push(o.forNet);
    return orig(o);
  };
  assert.equal(inst.netHello().connected, true);
  // Nur Signal weg: WhatsApp trägt noch – kein neues NetHello.
  sig.server.close();
  sig.client.destroy();
  await until(() => !inst.bridges.get('signal').reachable, 2000, 'Signal unerreichbar');
  assert.equal(inst.bridges.get('main').reachable, true);
  assert.equal(hellos.length, 0);
  // Auch WhatsApp weg: die Geräte sehen „nicht verbunden“.
  wa.server.close();
  wa.client.destroy();
  await until(() => hellos.length === 1, 2000, 'NetHello');
  assert.equal(hellos[0].connected, false);
  assert.deepEqual(hellos[0].networks.map((n) => n.id), ['whatsapp', 'signal'], 'die Netze bleiben');
  // Wieder da: verbunden.
  await wa.listen();
  await until(() => hellos.length === 2, 6000, 'NetHello wieder verbunden');
  assert.equal(hellos[1].connected, true);
  await sig.listen();
});

test('Neustart: geweckte Bridges laufen normal, schlafende schlafen weiter; Vorlage frisch aus dem hello der Besitzer-Bridge', async (t) => {
  const ctx = await setup(t, { relay: true });
  const { tm, sig, wa } = ctx;
  const r = await tm.reserve();
  const { a, inst } = await pair(ctx, r);
  await wake(inst, 'signal');
  const child = sig.tenants.get(r.id).child;
  child.emitDurable('net.state', { login: '4915198765432', network: 'signal', state: 'CONNECTED', at: Date.now() });
  await until(() => hasLogin(inst), 3000, 'Login im Spiegel');
  await stop(ctx);
  const creates = [wa.tenantCreates.length, sig.tenantCreates.length];
  await start(ctx);
  const again = ctx.tm.gateway(r.id);
  assert.notEqual(again, inst);
  assert.equal(again.myKey, inst.myKey, 'derselbe Schlüssel');
  await until(() => again.bridges.get('signal').connected, 6000, 'geweckte Bridge verbindet');
  assert.equal(again.bridges.get('main').sleeping, true);
  assert.equal(again.bridges.get('main').connected, false);
  assert.deepEqual([wa.tenantCreates.length, sig.tenantCreates.length], creates, 'kein neues tenant.create');
  assert.equal(hasLogin(again), true);
  assert.deepEqual(again.netHello().networks.map((n) => n.id), ['whatsapp', 'signal']);
  // Der Kindprozess kennt den Stand (Instanz, seq) – kein neuer Schnappschuss nötig, Nachrichten kommen an.
  const dm = child.setupDm();
  const ev = child.incoming(dm.chatId, dm.ghostId, 'Nach dem Neustart');
  await a.waitFor((p) => p.$type === 'net-ev' && p.eventId === ev, 4000, 'Ereignis');
  // Ändert sich das hello der Besitzer-Bridge (neuer Ablauf), bekommt die schlafende Bridge die neue Vorlage.
  wa.loginFlows = [{ id: 'phone', name: 'Pairing code' }, { id: 'qr', name: 'QR' }];
  wa.client.destroy();
  await until(() => again.bridges.get('main').hello.networks[0].loginFlows.length === 2, 6000, 'neue Vorlage');
  await a.waitFor((p) => p.$type === 'net-hello' && p.networks[0].loginFlows.length === 2, 4000, 'NetHello mit neuer Vorlage');
});

test('Bridge kann später Mandanten (tenant.v1 neu): laufende Instanzen starten mit ihr neu – schlafend', async (t) => {
  const ctx = await setup(t, { signal: null });
  const { tm, sig } = ctx;
  const r = await tm.reserve();
  const inst = tm.gateway(r.id);
  assert.deepEqual(inst.bridges.list.map((c) => c.name), ['main']);
  assert.deepEqual(r.networks, ['whatsapp']);
  sig.enableTenants({ max: 2, dir: sig.tenantDir });
  sig.client.destroy();
  await until(() => tm.gateway(r.id) && tm.gateway(r.id) !== inst, 6000, 'Neustart der Instanz');
  const again = tm.gateway(r.id);
  await until(() => again.bridges.get('signal'), 2000, 'Signal in der Instanz');
  assert.deepEqual(again.bridges.list.map((c) => [c.name, c.sleeping]), [['main', true], ['signal', true]]);
  assert.equal(again.myKey, inst.myKey);
  assert.equal(again.pairing.active, true, 'Kopplung der Reservierung bleibt offen');
  assert.ok(ctx.logs.some((l) => /kann jetzt Mandanten – Instanz startet neu/.test(l)));
});

// ---------------------------------------------------------------- Fristen und Löschen

test('Fristen: Reservierung abgelaufen, 6 h bei keinem Netz angemeldet – mit Hinweis, danach Löschen', async (t) => {
  const clock = { t: Date.now() };
  const ctx = await setup(t, { clock });
  const { tm, wa, sig } = ctx;
  const r1 = await tm.reserve();
  const r2 = await tm.reserve();
  const { inst } = await bindDirect(ctx, r2);
  const texts = spyTexts(inst);
  // 29 min: nichts. 31 min: Reservierung r1 weg (bei keiner Bridge angelegt), r2 ist gebunden und bleibt.
  clock.t += 29 * MIN;
  await tm.sweep();
  assert.ok(tm.tenants[r1.id]);
  clock.t += 2 * MIN;
  await tm.sweep();
  assert.ok(!tm.tenants[r1.id] && !fs.existsSync(tm.dirOf(r1.id)));
  assert.deepEqual([wa.tenantDeletes, sig.tenantDeletes], [[], []]);
  assert.equal(tm.tenants[r2.id].state, 'bound');
  // Bei Signal geweckt, aber nie angemeldet: 6 h nach dem Binden Hinweis, Löschen nach der Wartezeit (Gerät schläft).
  await wake(inst, 'signal');
  clock.t += 6 * HOUR;
  await tm.sweep();
  assert.equal(texts.length, 1);
  assert.match(texts[0], /bei keinem Netz eine Anmeldung/);
  assert.equal(tm.tenants[r2.id].deleteReason, 'nologin');
  assert.ok(inst.queue.count(inst.owner.account) > 0, 'Hinweis wartet auf das Gerät');
  await tm.sweep();
  assert.equal(sig.tenantDeletes.length, 0, 'noch in der Wartezeit');
  clock.t += 10 * MIN;
  await tm.sweep();
  assert.deepEqual([wa.tenantDeletes, sig.tenantDeletes], [[], [{ id: r2.id, logout: true }]]);
  assert.ok(!tm.tenants[r2.id] && !fs.existsSync(tm.dirOf(r2.id)));
});

test('Fristen über alle Netze: ein Login genügt; alle abgemeldet 7 d (Vorwarnung Tag 6), wieder angemeldet sagt ab; 30 d ohne Gerät', async (t) => {
  const clock = { t: Date.now() };
  const ctx = await setup(t, { clock });
  const { tm, wa, sig } = ctx;
  const r = await tm.reserve();
  const { inst } = await bindDirect(ctx, r);
  const texts = spyTexts(inst);
  await wake(inst, 'main');
  await wake(inst, 'signal');
  const waChild = wa.tenants.get(r.id).child;
  const sigChild = sig.tenants.get(r.id).child;
  const waState = (s) => waChild.emitDurable('net.state', { login: '4915112345678', network: 'whatsapp', state: s, at: Date.now() });
  const sigState = (s) => sigChild.emitDurable('net.state', { login: '4915198765432', network: 'signal', state: s, at: Date.now() });
  waState('CONNECTED');
  sigState('CONNECTED');
  await until(() => Object.keys(inst.state.data.logins).length === 2, 3000, 'zwei Logins im Spiegel');
  await tm.sweep();
  const e = tm.tenants[r.id];
  assert.equal(e.loginAt, clock.t);
  assert.equal(e.loggedIn, true);
  // Bei WhatsApp abgemeldet, Signal läuft: gilt als angemeldet.
  waState('LOGGED_OUT');
  await until(() => inst.state.data.logins['4915112345678'].state === 'LOGGED_OUT', 3000, 'WhatsApp abgemeldet');
  await tm.sweep();
  assert.equal(e.loggedOutAt, undefined);
  // Auch Signal abgemeldet: ab jetzt läuft die Frist.
  sigState('LOGGED_OUT');
  await until(() => !hasLogin(inst), 3000, 'alle abgemeldet');
  await tm.sweep();
  assert.equal(e.loggedOutAt, clock.t);
  clock.t += 6 * DAY;
  await tm.sweep();
  assert.equal(texts.length, 1);
  assert.match(texts[0], /bei keinem Netz mehr angemeldet.*in 1 Tag/);
  await tm.sweep();
  assert.equal(texts.length, 1, 'Vorwarnung nur einmal');
  clock.t += DAY;
  await tm.sweep();
  assert.equal(e.deleteReason, 'loggedout');
  assert.match(texts.at(-1), /7 Tage bei keinem Netz angemeldet/);
  // Binnen der Wartezeit bei Signal wieder angemeldet: abgesagt.
  sigState('CONNECTED');
  await until(() => hasLogin(inst), 3000, 'wieder angemeldet');
  clock.t += 5 * MIN;
  await tm.sweep();
  assert.equal(e.deleteAt, undefined);
  assert.equal(e.loggedOutAt, undefined);
  clock.t += 10 * MIN;
  await tm.sweep();
  assert.deepEqual([wa.tenantDeletes, sig.tenantDeletes], [[], []]);
  // 23 Tage kein Gerät: Hinweis (weckt). Ein Lebenszeichen setzt die Frist zurück.
  const n = texts.length;
  clock.t = e.lastActivity + 23 * DAY;
  await tm.sweep();
  assert.equal(texts.length, n + 1);
  assert.match(texts.at(-1), /Seit 23 Tagen.*in 7 Tagen entfernt/);
  inst.o.hooks.onActivity();
  assert.equal(e.lastActivity, clock.t);
  clock.t += 29 * DAY;
  await tm.sweep();
  assert.equal(texts.length, n + 2, 'neue Vorwarnung für die neue Frist');
  assert.equal(e.deleteAt, undefined);
  clock.t += DAY;
  await tm.sweep();
  assert.equal(e.deleteReason, 'inactive');
  clock.t += 10 * MIN;
  await tm.sweep();
  // Gelöscht an allen geweckten Bridges, mit Abmelden.
  assert.deepEqual([wa.tenantDeletes, sig.tenantDeletes], [[{ id: r.id, logout: true }], [{ id: r.id, logout: true }]]);
  assert.ok(!tm.tenants[r.id]);
});

test('Löschen an allen geweckten Bridges – wiederholt, bis jede es bestätigt; bestätigte fallen aus bridges', async (t) => {
  const ctx = await setup(t);
  const { tm, wa, sig } = ctx;
  const r = await tm.reserve();
  const { inst } = await bindDirect(ctx, r);
  await wake(inst, 'main');
  await wake(inst, 'signal');
  const keep = await tm.reserve();
  const { inst: k } = await bindDirect(ctx, keep);
  await wake(k, 'signal');
  sig.replies['tenant.delete'] = () => ({ error: { code: 'internal', message: 'busy', retryable: true } });
  const res = await tm.delete(r.id, { logout: true });
  assert.equal(res.pending, true);
  assert.equal((await tm.delete(keep.id, { logout: false })).pending, true);
  const e = tm.tenants[r.id];
  assert.equal(e.state, 'deleting');
  assert.deepEqual(Object.keys(e.bridges), ['signal'], 'WhatsApp bestätigt, Signal noch nicht');
  assert.deepEqual(wa.tenantDeletes, [{ id: r.id, logout: true }]);
  assert.equal(tm.gateway(r.id), null, 'Instanz schon gestoppt');
  assert.ok(fs.existsSync(tm.dirOf(r.id)));
  // Löschende belegen keinen Platz am Gateway mehr, wohl aber bei Signal (bis die Bridge es bestätigt).
  assert.equal(tm.capacity().free, 15);
  assert.deepEqual(tm.capacity().networks.map((n) => n.free), [3, 1]);
  delete sig.replies['tenant.delete'];
  await tm.sweep();
  // Beim Wiederholen gilt, was beim ersten Mal gesagt wurde (ohne Abmelden bleibt ohne).
  assert.deepEqual(sig.tenantDeletes.sort((a, b) => (a.id === r.id ? -1 : b.id === r.id ? 1 : 0)), [{ id: r.id, logout: true }, { id: keep.id, logout: false }]);
  assert.equal(wa.tenantDeletes.length, 1, 'WhatsApp nicht noch einmal');
  assert.ok(!tm.tenants[r.id] && !fs.existsSync(tm.dirOf(r.id)));
  assert.ok(!tm.tenants[keep.id]);
  // Unbekannte ID: ok (idempotent).
  assert.deepEqual(await tm.delete('0123456789abcdef'), { ok: true, gone: true });
});

test('Abgleich nach Neustart: unbekannte bzw. dort nicht angelegte löschen, fehlende neu anlegen (Logins dieses Netzes abgemeldet, Hinweis)', async (t) => {
  const ctx = await setup(t);
  const { wa, sig } = ctx;
  const keep = await ctx.tm.reserve();
  const { inst: k } = await bindDirect(ctx, keep);
  await wake(k, 'main');
  const lost = await ctx.tm.reserve();
  const { inst, account } = await bindDirect(ctx, lost);
  await wake(inst, 'main');
  await wake(inst, 'signal');
  wa.tenants.get(lost.id).child.emitDurable('net.state', { login: '4915112345678', network: 'whatsapp', state: 'CONNECTED', at: Date.now() });
  sig.tenants.get(lost.id).child.emitDurable('net.state', { login: '4915198765432', network: 'signal', state: 'CONNECTED', at: Date.now() });
  await until(() => Object.keys(inst.state.data.logins).length === 2, 3000, 'Logins');
  const oldToken = wa.tenants.get(lost.id).token;
  const texts = () => ctx.tm.gateway(lost.id).queue.list(account).filter((x) => x.kind === 'text').length;
  const textsBefore = texts();
  await stop(ctx);
  // Währenddessen: WhatsApp verliert einen Mandanten und hat einen, den das Gateway nicht kennt; Signal hat einen
  // bekannten Mandanten, der dort nie angelegt wurde (Absturz zwischen tenant.create und Registry).
  wa.dropTenant(lost.id);
  const orphan = 'fedcba9876543210';
  wa.addTenant(orphan);
  sig.addTenant(keep.id);
  wa.tenantCreates.length = 0;
  sig.tenantCreates.length = 0;
  await start(ctx);
  await until(() => wa.tenantDeletes.some((d) => d.id === orphan), 4000, 'Verwaiste gelöscht');
  await until(() => sig.tenantDeletes.some((d) => d.id === keep.id), 4000, 'Nicht angelegte gelöscht');
  assert.deepEqual(wa.tenantDeletes, [{ id: orphan, logout: true }]);
  assert.deepEqual(sig.tenantDeletes, [{ id: keep.id, logout: true }]);
  await until(() => wa.tenants.has(lost.id), 4000, 'Fehlender neu angelegt');
  assert.deepEqual([wa.tenantCreates, sig.tenantCreates], [[lost.id], []], 'nur der fehlende');
  // Die FakeBridge kennt den Mandanten schon, sobald tenant.create bei ihr ankommt; den neuen Token trägt das Gateway erst
  // mit der Antwort ein (relink) – unter Last kann dazwischen Zeit vergehen. Auf den Zustand des Gateways warten.
  const entry = ctx.tm.tenants[lost.id];
  await until(() => entry.bridges.main?.token && entry.bridges.main.token !== oldToken, 4000, 'Neuer Token in der Registry');
  const again = ctx.tm.gateway(lost.id);
  await until(() => again.bridges.get('main').connected, 6000, 'Link mit neuem Token');
  assert.equal(wa.tenants.get(lost.id).child.hellos.at(-1).token, entry.bridges.main.token);
  // Der WhatsApp-Login gilt als abgemeldet, Signal bleibt; der Mandant bleibt gebunden.
  assert.equal(again.state.data.logins['4915112345678'].state, 'LOGGED_OUT');
  assert.equal(again.state.data.logins['4915198765432'].state, 'CONNECTED');
  assert.equal(entry.state, 'bound');
  assert.ok(ctx.logs.some((l) => /fehlt bei der Bridge „main“/.test(l)));
  // Hinweis an die Geräte (neu anmelden bei WhatsApp).
  await until(() => texts() === textsBefore + 1, 2000, 'Hinweis');
  // Der andere läuft unverändert weiter (bei Signal weiter schlafend).
  assert.deepEqual(Object.keys(ctx.tm.tenants[keep.id].bridges), ['main']);
  assert.equal(ctx.tm.gateway(keep.id).bridges.get('signal').sleeping, true);
});

test('Migration v1 → v2: {bridge, link} wird bridges {[bridge]: link}; Reservierung ohne Link wird gelöscht – auch bei der Bridge', async (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `mgt-${process.pid}-${seq++}-`));
  const gwDir = path.join(dir, 'gw');
  fs.mkdirSync(gwDir, { recursive: true });
  // Die Bridge kennt den gebundenen v1-Mandanten schon (Kindprozess mit Token).
  const wa = new FakeBridge({ socketPath: path.join(dir, 'pre.sock') });
  wa.enableTenants({ max: 3, dir: path.join(dir, 't-wa') });
  const bound = '0011223344556677';
  const crashed = '8899aabbccddeeff';
  const child = wa.addTenant(bound);
  const now = Date.now();
  fs.writeFileSync(
    path.join(gwDir, 'tenants.json'),
    JSON.stringify({
      version: 1,
      open: true,
      tenants: {
        [bound]: { bridge: 'main', state: 'bound', name: 'WhatsApp-Bridge', network: 'WhatsApp', createdAt: now - DAY, boundAt: now - DAY, account: sha('aa'), lastActivity: now, link: { socket: child.socket, token: child.token }, loginAt: now - DAY },
        [crashed]: { bridge: 'main', state: 'reserved', name: 'WhatsApp-Bridge', network: 'WhatsApp', createdAt: now, expiresAt: now + HOUR },
        kaputt: { bridge: 'main', state: 'bound' },
      },
    }),
    { mode: 0o600 },
  );
  wa.close();
  wa.tenants.clear();
  // Beim Laden umgeschrieben (ohne Start, ohne Bridge).
  const logs = [];
  const pre = new TenantManager({ dataDir: gwDir, owner: null, log: (m) => logs.push(m) });
  const reg = JSON.parse(fs.readFileSync(path.join(gwDir, 'tenants.json'), 'utf8'));
  assert.equal(reg.version, 2);
  assert.deepEqual(Object.keys(reg.tenants).sort(), [bound, crashed].sort(), 'ungültige ID fällt weg');
  const e = reg.tenants[bound];
  assert.deepEqual(Object.keys(e).filter((k) => ['bridge', 'link', 'network', 'name'].includes(k)), []);
  assert.deepEqual(e.bridges, { main: { socket: child.socket, token: child.token, createdAt: now - DAY } });
  assert.deepEqual([e.state, e.account, e.boundAt, e.loginAt], ['bound', sha('aa'), now - DAY, now - DAY]);
  assert.deepEqual([reg.tenants[crashed].state, reg.tenants[crashed].logout, reg.tenants[crashed].bridges], ['deleting', false, { main: { socket: null, token: null, createdAt: now } }]);
  assert.ok(logs.some((l) => /von Version 1 auf 2 umgestellt \(2 Einträge/.test(l)));
  assert.deepEqual(Object.keys(pre.tenants).sort(), [bound, crashed].sort());
  // Ein zweites Laden ändert nichts mehr.
  new TenantManager({ dataDir: gwDir, owner: null, log: (m) => logs.push(m) });
  assert.deepEqual(JSON.parse(fs.readFileSync(path.join(gwDir, 'tenants.json'), 'utf8')), reg);
  // Start: die FakeBridge des Tests kennt den Mandanten noch nicht – so wie die echte Bridge nach einem Verlust.
  const ctx = await setup(t, { dir });
  // Die Instanz: WhatsApp geweckt (mit Socket und Token aus v1), Signal schlafend, neuer Name.
  const inst = ctx.tm.gateway(bound);
  assert.deepEqual(inst.bridges.list.map((c) => [c.name, c.sleeping, c.socketPath]), [['main', false, child.socket], ['signal', true, null]]);
  assert.equal(inst.name, 'MeshUp-Bridge');
  // Die Reservierung ohne Link (Absturz in v1) wird gelöscht – tenant.delete an ihre Bridge (ohne Abmelden).
  await until(() => !ctx.tm.tenants[crashed], 4000, 'Reservierung ohne Link gelöscht');
  assert.ok(ctx.wa.requests.some((q) => q.t === 'tenant.delete' && q.b.id === crashed && q.b.logout === false));
  // Der Abgleich legt den gebundenen bei der (neuen) Bridge an, die ihn nicht kennt: neu angelegt, neuer Token.
  await until(() => ctx.wa.tenants.has(bound), 4000, 'neu angelegt');
  await until(() => inst.bridges.get('main').connected, 6000, 'Link zum Kindprozess');
});

// ---------------------------------------------------------------- Sockets

test('provision.sock: nur capacity und reserve (bridge ignoriert), keine IDs, Konten oder Token; Modus 0660', async (t) => {
  const ctx = await setup(t, { tenants: 2, signal: 4, max: 2 });
  // Eigener Ordner (wie /run/meshup-gateway-provision, von systemd 0700 angelegt): bekommt die Gruppe und 0750.
  const pdir = path.join(ctx.dir, 'prov');
  fs.mkdirSync(pdir, { mode: 0o700 });
  const gid = process.getgid();
  const sock = path.join(pdir, 'p.sock');
  const server = serveProvision(ctx.tm, sock, { group: String(gid), log: () => {} });
  t.after(() => server.close());
  await until(() => fs.existsSync(sock) && (fs.statSync(sock).mode & 0o777) === 0o660 && (fs.statSync(pdir).mode & 0o777) === 0o750, 2000, 'Socket');
  assert.deepEqual([fs.statSync(sock).gid, fs.statSync(pdir).gid], [gid, gid]);
  const ask = (req) =>
    new Promise((resolve, reject) => {
      const s = require('node:net').connect(sock);
      let buf = '';
      s.setEncoding('utf8');
      s.on('connect', () => s.write(typeof req === 'string' ? req : `${JSON.stringify(req)}\n`));
      s.on('data', (d) => (buf += d));
      s.on('end', () => resolve(buf));
      s.on('error', reject);
    });
  const cap = JSON.parse(await ask({ cmd: 'capacity' }));
  assert.deepEqual(cap, {
    ok: true,
    open: true,
    free: 2,
    max: 2,
    networks: [
      { network: 'whatsapp', name: 'WhatsApp', free: 2, max: 2 },
      { network: 'signal', name: 'Signal', free: 4, max: 4 },
    ],
  });
  const raw = await ask({ cmd: 'reserve' });
  const res = JSON.parse(raw);
  assert.deepEqual(Object.keys(res).sort(), ['expiresAt', 'link', 'name', 'ok']);
  assert.equal(res.ok, true);
  assert.match(res.link, /^meshup:\/\/bridge\?k=/);
  assert.equal(res.name, 'MeshUp-Bridge');
  const [id] = Object.keys(ctx.tm.tenants);
  const key = ctx.tm.gateway(id).myKey;
  assert.ok(!raw.includes(id) && !raw.includes(key), 'keine ID, kein Schlüssel im Klartext');
  assert.equal(raw.split('\n').length, 2, 'genau eine Zeile');
  assert.equal(JSON.parse(await ask({ cmd: 'capacity' })).free, 1);
  // Ein Bridge-Name (v1) wird ignoriert – auch ein unbekannter.
  assert.equal(JSON.parse(await ask({ cmd: 'reserve', bridge: 'snapchat' })).ok, true);
  assert.deepEqual(JSON.parse(await ask({ cmd: 'reserve', bridge: 'main' })), { ok: false, error: 'full' });
  assert.deepEqual(JSON.parse(await ask({ cmd: 'tenants' })), { ok: false, error: 'bad_request' });
  assert.deepEqual(JSON.parse(await ask('kaputt\n')), { ok: false, error: 'bad_request' });
  ctx.tm.setOpen(false);
  assert.deepEqual(JSON.parse(await ask({ cmd: 'reserve' })), { ok: false, error: 'closed' });
  assert.equal(JSON.parse(await ask({ cmd: 'capacity' })).open, false);
  ctx.tm.setOpen(true);
  // Zu lang ohne Zeilenende: Verbindung zu, keine Antwort.
  assert.equal(await ask('x'.repeat(2000)), '');
  // Ohne Mandanten (--tenants off): geschlossen. Ein geteilter Ordner (hier mit gw/, wa.sock …) bleibt, wie er ist.
  const before = fs.statSync(ctx.dir).mode & 0o777;
  const off = path.join(ctx.dir, 'q.sock');
  const s2 = serveProvision(null, off, { group: String(gid), log: () => {} });
  t.after(() => s2.close());
  await until(() => fs.existsSync(off) && (fs.statSync(off).mode & 0o777) === 0o660, 2000, 'Socket');
  assert.equal(fs.statSync(ctx.dir).mode & 0o777, before);
  const ask2 = (req) =>
    new Promise((resolve) => {
      const s = require('node:net').connect(off);
      let buf = '';
      s.on('connect', () => s.write(`${JSON.stringify(req)}\n`));
      s.on('data', (d) => (buf += d));
      s.on('end', () => resolve(JSON.parse(buf)));
    });
  assert.deepEqual(await ask2({ cmd: 'capacity' }), { ok: true, open: false, free: 0, max: 0, networks: [] });
  assert.deepEqual(await ask2({ cmd: 'reserve' }), { ok: false, error: 'closed' });
});

test('provision.sock: unknown ohne Bridge mit tenant.v1', async (t) => {
  const ctx = await setup(t, { tenants: null, signal: null });
  const sock = path.join(ctx.dir, 'p.sock');
  const server = serveProvision(ctx.tm, sock, { log: () => {} });
  t.after(() => server.close());
  await until(() => fs.existsSync(sock), 2000, 'Socket');
  const ask = (req) =>
    new Promise((resolve) => {
      const s = require('node:net').connect(sock);
      let buf = '';
      s.on('connect', () => s.write(`${JSON.stringify(req)}\n`));
      s.on('data', (d) => (buf += d));
      s.on('end', () => resolve(JSON.parse(buf)));
    });
  assert.deepEqual(await ask({ cmd: 'capacity' }), { ok: true, open: true, free: 0, max: 15, networks: [] });
  assert.deepEqual(await ask({ cmd: 'reserve' }), { ok: false, error: 'unknown' });
});

test('control.sock: reserve (Bridge ignoriert), tenants (angelegte Netze, ohne Konten und Token), open, tenant-delete, status', async (t) => {
  const ctx = await setup(t);
  const sock = path.join(ctx.dir, 'c.sock');
  const server = serveControl(ctx.gw, sock, ctx.tm);
  t.after(() => server.close());
  await until(() => fs.existsSync(sock), 2000, 'Socket');
  const before = Date.now();
  const r = await askControl(sock, { cmd: 'reserve', bridge: 'main', ttlMs: 5 * MIN });
  assert.equal(r.ok, true);
  assert.equal(r.tenant, true);
  assert.match(r.id, /^[0-9a-f]{16}$/);
  assert.match(r.link, /^meshup:\/\/bridge\?/);
  assert.deepEqual(r.networks, ['whatsapp', 'signal']);
  assert.ok(r.expiresAt >= before + 5 * MIN && r.expiresAt <= Date.now() + 5 * MIN);
  const r2 = await askControl(sock, { cmd: 'reserve' });
  assert.equal(r2.ok, true);
  const { account, inst } = await bindDirect(ctx, r2);
  await wake(inst, 'signal');
  const list = await askControl(sock, { cmd: 'tenants' });
  assert.deepEqual([list.ok, list.free, list.max], [true, 13, 15]);
  assert.deepEqual(list.tenants.map((x) => [x.id, x.state, x.networks]).sort(), [[r.id, 'reserved', []], [r2.id, 'bound', ['signal']]].sort());
  const b = list.tenants.find((x) => x.id === r2.id);
  assert.deepEqual(b.bridges.map((x) => [x.bridge, x.networks, x.connected]), [['signal', ['signal'], true]]);
  const text = JSON.stringify(list);
  assert.ok(!text.includes(account) && !text.includes(sha(account)), 'keine Konten');
  assert.ok(!text.includes(ctx.tm.tenants[r2.id].bridges.signal.token), 'keine Token');
  const status = await askControl(sock, { cmd: 'status' });
  const st = status.status.tenants;
  assert.deepEqual([st.count, st.reserved, st.bound, st.free, st.max], [2, 1, 1, 13, 15]);
  assert.deepEqual(st.networks.map((n) => [n.network, n.free]), [['whatsapp', 3], ['signal', 2]]);
  // status der Instanz: schlafende Bridges gekennzeichnet.
  assert.deepEqual(inst.status().bridges.map((x) => [x.name, !!x.sleeping]), [['main', true], ['signal', false]]);
  // Notschalter für die Seite, gespeichert über einen Neustart.
  assert.deepEqual(await askControl(sock, { cmd: 'open', on: false }), { ok: true, open: false });
  assert.deepEqual(await askControl(sock, { cmd: 'open' }), { ok: true, open: false });
  const again = new TenantManager({ dataDir: path.join(ctx.dir, 'gw'), owner: ctx.gw, log: () => {} });
  assert.equal(again.open, false);
  // Löschen: Standard mit Abmelden, --keep-login ohne; nur dort, wo angelegt.
  assert.equal((await askControl(sock, { cmd: 'tenant-delete', id: r.id, keepLogin: true })).ok, true);
  assert.equal((await askControl(sock, { cmd: 'tenant-delete', id: r2.id })).ok, true);
  assert.deepEqual([ctx.wa.tenantDeletes, ctx.sig.tenantDeletes], [[], [{ id: r2.id, logout: true }]]);
  assert.deepEqual(Object.keys(ctx.tm.tenants), []);
  assert.match((await askControl(sock, { cmd: 'tenant-delete', id: r.id })).error, /unbekannt/);
  assert.match((await askControl(sock, { cmd: 'tenant-delete', id: 'zz' })).error, /16 Zeichen/);
  // Besitzer-Befehle wie bisher.
  assert.equal((await askControl(sock, { cmd: 'pair' })).ok, true);
  // Ohne Mandanten (--tenants off).
  const sock2 = path.join(ctx.dir, 'd.sock');
  const s2 = serveControl(ctx.gw, sock2, null);
  t.after(() => s2.close());
  await until(() => fs.existsSync(sock2), 2000, 'Socket');
  assert.match((await askControl(sock2, { cmd: 'reserve' })).error, /Mandanten aus/);
  assert.equal((await askControl(sock2, { cmd: 'status' })).status.tenants, undefined);
});
