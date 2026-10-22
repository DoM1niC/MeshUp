'use strict';

/**
 * Mandanten (Bridge-Link 1.18, tenant.v1; src/gateway/tenants.js): weitere MeshUp-Konten an einer Bridge-Instanz, je Konto
 * eine eigene Gateway-Instanz mit eigenem Schlüssel und Datenordner. Simuliert mit einer FakeBridge, die je Mandant eine
 * weitere FakeBridge als „Kindprozess“ mit eigenem Token startet, echtem Mesh-Node und App-Geräten (sim-device.js).
 * Geprüft: Haken in bindOwner (taken), Reservieren → Koppeln → NetHello → net-unpair → Löschen samt Abmelden, Kapazität,
 * closed/busy/rate, Fristen mit Fake-Uhr, Abgleich mit tenant.list nach einem Neustart, provision.sock, control.sock und dass
 * ohne tenant.v1 alles wie bisher ist.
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
const { TenantManager, hasLogin } = require('../src/gateway/tenants');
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

/**
 * Haupt-Gateway mit Bridge „main“ (WhatsApp) und TenantManager. tenants: max der Bridge (null = ohne tenant.v1); relay:
 * echter Mesh-Node für Geräte; clock: Fake-Uhr {t} für den TenantManager und die Mandanten-Instanzen.
 */
async function setup(t, { tenants = 3, relay = false, limits = {}, clock = null, dir = null } = {}) {
  dir ??= fs.mkdtempSync(path.join(os.tmpdir(), `mgt-${process.pid}-${seq++}-`));
  const ctx = { dir, logs: [], devices: [], clock };
  if (relay) {
    ctx.relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
    ctx.port = await ctx.relay.listen(0, '127.0.0.1');
  }
  ctx.bridge = new FakeBridge({ socketPath: path.join(dir, 'wa.sock') });
  if (tenants != null) ctx.bridge.enableTenants({ max: tenants, dir: path.join(dir, 't') });
  await ctx.bridge.listen();
  ctx.nodes = relay ? [`127.0.0.1:${ctx.port}`] : [];
  ctx.limits = { unpairDelayMs: 50, ...limits };
  await start(ctx);
  t.after(async () => {
    for (const d of ctx.devices) d.close();
    await stop(ctx);
    ctx.bridge.close();
    ctx.relay?.close();
    fs.rmSync(dir, { recursive: true, force: true });
  });
  return ctx;
}

async function start(ctx) {
  const log = (m) => ctx.logs.push(m);
  ctx.gw = new Gateway({ dataDir: path.join(ctx.dir, 'gw'), nodes: ctx.nodes, bridges: [{ name: 'main', socketPath: ctx.bridge.socketPath, token: 'wa-token' }], name: 'Test-Bridge', wakeInsecure: true, log });
  ctx.tm = new TenantManager({
    dataDir: path.join(ctx.dir, 'gw'),
    owner: ctx.gw,
    base: { nodes: ctx.nodes, advertise: ctx.nodes, wakeInsecure: true },
    limits: ctx.limits,
    log,
    ...(ctx.clock ? { now: () => ctx.clock.t } : {}),
  });
  await ctx.gw.start();
  await ctx.tm.start();
  await until(() => ctx.gw.bridges.get('main').connected, 3000, 'Besitzer-Link');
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

// ---------------------------------------------------------------- ohne Netz

test('Schalter: --tenants, --tenant-media-max, --tenant-name, --provision, --provision-group', () => {
  const plain = options(parse(['--gateway', 'run']), {});
  assert.equal(plain.tenants, true, 'Standard an');
  assert.equal(plain.tenantMediaMaxBytes, 256 * 1024 * 1024);
  assert.equal(plain.tenantName, '{network}-Bridge');
  assert.equal(plain.provision, null, 'Standard aus');
  assert.equal(plain.provisionGroup, null);
  const o = options(parse(['--tenants', 'off', '--tenant-media-max', '64', '--tenant-name', 'MeshUp {network}', '--provision', '/run/meshup-gateway-provision/provision.sock', '--provision-group', 'meshup-provision']), {});
  assert.deepEqual([o.tenants, o.tenantMediaMaxBytes, o.tenantName, o.provision, o.provisionGroup], [false, 64 * 1024 * 1024, 'MeshUp {network}', '/run/meshup-gateway-provision/provision.sock', 'meshup-provision']);
  const env = options(parse([]), { MESHUP_GATEWAY_PROVISION: 'off', MESHUP_GATEWAY_TENANTS: 'on' });
  assert.deepEqual([env.provision, env.tenants], [null, true]);
  // Das Gateway nennt tenant.v1 immer (Bridge-Link 1.18).
  assert.ok(FEATURES.includes('tenant.v1'));
});

test('Ohne tenant.v1 bei der Bridge: alles wie bisher – keine tenant.*-Anfragen, keine Plätze, hello mit 1.18', async (t) => {
  const ctx = await setup(t, { tenants: null });
  const { bridge, gw, tm } = ctx;
  const hello = bridge.hellos.at(-1);
  assert.equal(hello.minor, 18);
  assert.ok(hello.features.includes('tenant.v1'), 'das Gateway nennt es immer');
  assert.equal(gw.bridges.get('main').link.tenants, null);
  assert.deepEqual(tm.capacity(), { open: true, bridges: [] });
  await assert.rejects(tm.reserve('main'), (err) => err.code === 'unknown');
  await assert.rejects(tm.reserve('main', { operator: true }), (err) => err.code === 'unknown');
  await tm.sweep();
  assert.ok(!bridge.requests.some((q) => q.t.startsWith('tenant.')));
  assert.ok(!fs.existsSync(path.join(ctx.dir, 'gw', 'tenants')));
  // Die Geräte sehen tenant.v1 nie (nur Gateway ↔ Bridge).
  assert.ok(!gw.netHello().features.includes('tenant.v1'));
});

test('Kapazität, closed, busy, rate und unknown – die Bridge hat das letzte Wort (capacity → full)', async (t) => {
  const clock = { t: Date.now() };
  const ctx = await setup(t, { tenants: 3, clock, limits: { reservedMax: 2, perHour: 3 } });
  const { tm, bridge } = ctx;
  assert.deepEqual(tm.capacity(), { open: true, bridges: [{ bridge: 'main', network: 'whatsapp', name: 'WhatsApp', free: 3, max: 3 }] });
  const r1 = await tm.reserve('main');
  assert.match(r1.link, /^meshup:\/\/bridge\?k=[A-Za-z0-9_-]+&s=[A-Za-z0-9_-]{22}&n=WhatsApp-Bridge&v=1$/);
  assert.equal(r1.name, 'WhatsApp-Bridge');
  assert.equal(r1.expiresAt, clock.t + 30 * MIN);
  assert.equal(tm.capacity().bridges[0].free, 2);
  await tm.reserve('main');
  // Zwei offene Reservierungen: die Seite muss warten, der Betreiber nicht.
  await assert.rejects(tm.reserve('main'), (err) => err.code === 'busy');
  const op = await tm.reserve('main', { operator: true, ttlMs: 5 * MIN });
  assert.equal(op.expiresAt, clock.t + 5 * MIN);
  // Alle drei Plätze belegt.
  assert.equal(tm.capacity().bridges[0].free, 0);
  await assert.rejects(tm.reserve('main', { operator: true }), (err) => err.code === 'full');
  // Notschalter: geschlossen für die Seite, gespeichert.
  tm.setOpen(false);
  await assert.rejects(tm.reserve('main'), (err) => err.code === 'closed');
  assert.equal(JSON.parse(fs.readFileSync(path.join(ctx.dir, 'gw', 'tenants.json'), 'utf8')).open, false);
  tm.setOpen(true);
  await assert.rejects(tm.reserve('snapchat'), (err) => err.code === 'unknown');
  await assert.rejects(tm.reserve('Nicht da!'), (err) => err.code === 'unknown');
  // Aufräumen, dann je Stunde begrenzt: Abgelehntes (busy, closed) zählt nicht, die dritte Reservierung der Seite geht.
  for (const id of Object.keys(tm.tenants)) await tm.delete(id, { logout: false });
  await tm.reserve('main');
  await assert.rejects(tm.reserve('main'), (err) => err.code === 'rate');
  clock.t += HOUR + 1;
  await tm.reserve('main');
  // Die Bridge hat keinen Platz mehr (etwa ein Mandant, den das Gateway nicht kennt): full, kein Rest in der Registry.
  bridge.tenantMax = 2;
  await assert.rejects(tm.reserve('main', { operator: true }), (err) => err.code === 'full');
  assert.equal(Object.keys(tm.tenants).length, 2);
  // Reservierungs-ID: 16 Zeichen 0–9a–f, Datenordner 0700, Registry 0600.
  const [id] = Object.keys(tm.tenants);
  assert.match(id, /^[0-9a-f]{16}$/);
  assert.equal(fs.statSync(path.join(ctx.dir, 'gw', 'tenants', id)).mode & 0o777, 0o700);
  assert.equal(fs.statSync(path.join(ctx.dir, 'gw', 'tenants.json')).mode & 0o777, 0o600);
});

test('Haken in bindOwner: Besitzer des Haupt-Gateways und ein Konto mit Platz bekommen „taken“, die Kopplung bleibt offen', async (t) => {
  const ctx = await setup(t, { relay: true });
  const { tm, gw } = ctx;
  // Der Besitzer des Haupt-Gateways …
  const owner = KeyPair.generate();
  gw.owner.bind(owner.publicKey.toString('hex'));
  const r1 = await tm.reserve('main');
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
  // Dasselbe Konto an derselben Bridge ein zweites Mal: taken.
  const r2 = await tm.reserve('main');
  const again = await tm.gateway(r2.id).bindOwner(account, account, secretOf(r2.link), 'Test');
  assert.deepEqual([again.ok, again.code], [false, 'taken']);
  assert.equal(tm.tenants[r2.id].state, 'reserved');
  // Ohne Haken (Besitzer-Gateway): jedes Konto mit gültigem Geheimnis, wie bisher.
  const p = gw.startPairing({ replace: true });
  assert.equal((await gw.bindOwner(account, account, secretOf(p.bridge), 'Test')).ok, true);
});

test('Mandant: reservieren → koppeln (Gerät) → NetHello mit Netz → net-unpair löscht samt Abmelden und Ordner', async (t) => {
  const ctx = await setup(t, { relay: true });
  const { tm, bridge } = ctx;
  const r = await tm.reserve('main');
  assert.deepEqual(bridge.tenantCreates, [r.id]);
  const entry = tm.tenants[r.id];
  assert.equal(entry.state, 'reserved');
  assert.equal(entry.link.socket, bridge.tenants.get(r.id).socket);
  const inst = tm.gateway(r.id);
  assert.notEqual(inst.myKey, ctx.gw.myKey, 'eigener Schlüssel B_i');
  assert.ok(r.link.includes(`k=${Buffer.from(inst.myKey, 'hex').toString('base64url')}`));
  // Die Instanz verbindet sich mit dem Kindprozess – mit dessen Token.
  const child = bridge.tenants.get(r.id).child;
  await until(() => inst.bridges.list[0].connected, 4000, 'Link zum Kindprozess');
  assert.equal(child.hellos.at(-1).token, bridge.tenants.get(r.id).token);
  assert.equal(child.rejected, 0);
  // Koppeln über ein App-Gerät.
  const a = await device(ctx, inst.myKey);
  a.send(inst.myKey, { $type: 'net-pair', secret: secretOf(r.link), name: 'A' });
  await a.waitFor((p) => p.$type === 'net-result' && p.id === 'net-pair' && p.ok, 4000, 'Kopplung');
  const hello = (await a.waitFor((p) => p.$type === 'net-hello' && p.networks.length === 1, 4000, 'NetHello')).payload;
  assert.deepEqual(hello.networks.map((n) => n.id), ['whatsapp']);
  assert.ok(!hello.features.includes('tenant.v1'));
  assert.equal(entry.state, 'bound');
  assert.equal(entry.account, sha(a.key));
  assert.ok(!fs.readFileSync(path.join(ctx.dir, 'gw', 'tenants.json'), 'utf8').includes(a.key), 'kein Konto im Klartext');
  // Profil mit dem Namen der Mandanten-Bridge.
  assert.equal((await a.waitFor((p) => p.$type === 'profile')).payload.name, 'WhatsApp-Bridge');
  // Netz-Nachricht vom Kindprozess kommt an.
  const dm = child.setupDm();
  const ev = child.incoming(dm.chatId, dm.ghostId, 'Hallo Mandant');
  await a.waitFor((p) => p.$type === 'net-ev' && p.eventId === ev, 4000, 'Ereignis');
  // Das Besitzer-Gateway sieht davon nichts.
  assert.equal(Object.keys(ctx.gw.state.data.chats).length, 0);
  // Kopplung in der App aufheben: Quittung, dann löschen mit Abmelden, Ordner weg.
  const { acked } = a.send(inst.myKey, { $type: 'net-unpair', at: Date.now() });
  await acked;
  await until(() => bridge.tenantDeletes.some((d) => d.id === r.id), 4000, 'tenant.delete');
  assert.deepEqual(bridge.tenantDeletes, [{ id: r.id, logout: true }]);
  await until(() => !tm.tenants[r.id], 2000, 'Eintrag weg');
  assert.ok(!fs.existsSync(path.join(ctx.dir, 'gw', 'tenants', r.id)), 'Datenordner weg');
  assert.equal(tm.gateway(r.id), null);
  assert.equal(inst.stopped, true);
  assert.equal(tm.capacity().bridges[0].free, 3);
});

test('Fristen: Reservierung abgelaufen, 6 h ohne Login – mit Hinweis, danach Löschen samt Abmelden', async (t) => {
  const clock = { t: Date.now() };
  const ctx = await setup(t, { clock });
  const { tm, bridge } = ctx;
  const r1 = await tm.reserve('main');
  const r2 = await tm.reserve('main');
  const { inst } = await bindDirect(ctx, r2);
  const texts = spyTexts(inst);
  // 29 min: nichts. 31 min: Reservierung r1 weg (ohne Abmelden), r2 ist gebunden und bleibt.
  clock.t += 29 * MIN;
  await tm.sweep();
  assert.equal(bridge.tenantDeletes.length, 0);
  clock.t += 2 * MIN;
  await tm.sweep();
  assert.deepEqual(bridge.tenantDeletes, [{ id: r1.id, logout: false }]);
  assert.ok(!tm.tenants[r1.id] && !fs.existsSync(tm.dirOf(r1.id)));
  assert.equal(tm.tenants[r2.id].state, 'bound');
  // 6 h nach dem Binden ohne Netz-Login: Hinweis an die Geräte, Löschen nach der Wartezeit (Gerät schläft).
  clock.t += 6 * HOUR;
  await tm.sweep();
  assert.equal(texts.length, 1);
  assert.match(texts[0], /keine Anmeldung bei WhatsApp/);
  assert.equal(tm.tenants[r2.id].deleteReason, 'nologin');
  assert.ok(inst.queue.count(inst.owner.account) > 0, 'Hinweis wartet auf das Gerät');
  await tm.sweep();
  assert.equal(bridge.tenantDeletes.length, 1, 'noch in der Wartezeit');
  clock.t += 10 * MIN;
  await tm.sweep();
  assert.deepEqual(bridge.tenantDeletes.at(-1), { id: r2.id, logout: true });
  assert.ok(!tm.tenants[r2.id] && !fs.existsSync(tm.dirOf(r2.id)));
});

test('Fristen: abgemeldet 7 d (Vorwarnung am Tag 6), wieder angemeldet sagt ab; 30 d ohne Gerät (Hinweis Tag 23)', async (t) => {
  const clock = { t: Date.now() };
  const ctx = await setup(t, { clock });
  const { tm, bridge } = ctx;
  const r = await tm.reserve('main');
  const { inst } = await bindDirect(ctx, r);
  const texts = spyTexts(inst);
  const child = bridge.tenants.get(r.id).child;
  await until(() => inst.bridges.list[0].connected, 4000, 'Link zum Kindprozess');
  const state = (s) => child.emitDurable('net.state', { login: '4915112345678', network: 'whatsapp', state: s, at: Date.now() });
  state('CONNECTED');
  await until(() => hasLogin(inst), 3000, 'Login im Spiegel');
  await tm.sweep();
  const e = tm.tenants[r.id];
  assert.equal(e.loginAt, clock.t);
  assert.equal(e.loggedIn, true);
  // Abgemeldet (am Handy entfernt): ab jetzt läuft die Frist.
  state('LOGGED_OUT');
  await until(() => !hasLogin(inst), 3000, 'abgemeldet im Spiegel');
  await tm.sweep();
  assert.equal(e.loggedOutAt, clock.t);
  clock.t += 6 * DAY;
  await tm.sweep();
  assert.equal(texts.length, 1);
  assert.match(texts[0], /abgemeldet.*in 1 Tag/);
  await tm.sweep();
  assert.equal(texts.length, 1, 'Vorwarnung nur einmal');
  clock.t += DAY;
  await tm.sweep();
  assert.equal(e.deleteReason, 'loggedout');
  assert.match(texts.at(-1), /7 Tage bei WhatsApp abgemeldet/);
  // Binnen der Wartezeit wieder angemeldet: abgesagt.
  state('CONNECTED');
  await until(() => hasLogin(inst), 3000, 'wieder angemeldet');
  clock.t += 5 * MIN;
  await tm.sweep();
  assert.equal(e.deleteAt, undefined);
  assert.equal(e.loggedOutAt, undefined);
  clock.t += 10 * MIN;
  await tm.sweep();
  assert.equal(bridge.tenantDeletes.length, 0);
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
  assert.deepEqual(bridge.tenantDeletes, [{ id: r.id, logout: true }]);
  assert.ok(!tm.tenants[r.id]);
});

test('Löschen wiederholt, bis die Bridge es bestätigt; Besitzer-Link weg → später', async (t) => {
  const ctx = await setup(t);
  const { tm, bridge } = ctx;
  const r = await tm.reserve('main');
  const keep = await tm.reserve('main');
  bridge.replies['tenant.delete'] = () => ({ error: { code: 'internal', message: 'busy', retryable: true } });
  const res = await tm.delete(r.id, { logout: true });
  assert.equal(res.pending, true);
  assert.equal((await tm.delete(keep.id, { logout: false })).pending, true);
  assert.equal(tm.tenants[r.id].state, 'deleting');
  assert.equal(tm.gateway(r.id), null, 'Instanz schon gestoppt');
  assert.ok(fs.existsSync(tm.dirOf(r.id)));
  delete bridge.replies['tenant.delete'];
  await tm.sweep();
  // Beim Wiederholen gilt, was beim ersten Mal gesagt wurde (ohne Abmelden bleibt ohne).
  assert.deepEqual(bridge.tenantDeletes.sort((a, b) => (a.id === r.id ? -1 : b.id === r.id ? 1 : 0)), [{ id: r.id, logout: true }, { id: keep.id, logout: false }]);
  assert.ok(!tm.tenants[r.id] && !fs.existsSync(tm.dirOf(r.id)));
  assert.ok(!tm.tenants[keep.id]);
  // Unbekannte ID: ok (idempotent).
  assert.deepEqual(await tm.delete('0123456789abcdef'), { ok: true, gone: true });
});

test('Abgleich nach Neustart: verwaiste bei der Bridge löschen, fehlende neu anlegen (Logins abgemeldet, Hinweis)', async (t) => {
  const ctx = await setup(t);
  const { bridge } = ctx;
  const keep = await ctx.tm.reserve('main');
  const lost = await ctx.tm.reserve('main');
  const { inst } = await bindDirect(ctx, lost);
  await until(() => inst.bridges.list[0].connected, 4000, 'Link zum Kindprozess');
  bridge.tenants.get(lost.id).child.emitDurable('net.state', { login: '4915112345678', network: 'whatsapp', state: 'CONNECTED', at: Date.now() });
  await until(() => hasLogin(inst), 3000, 'Login');
  const oldToken = bridge.tenants.get(lost.id).token;
  await stop(ctx);
  // Währenddessen: Die Bridge verliert einen Mandanten und hat einen, den das Gateway nicht kennt.
  bridge.dropTenant(lost.id);
  const orphan = 'fedcba9876543210';
  bridge.addTenant(orphan);
  bridge.tenantCreates.length = 0;
  await start(ctx);
  await until(() => bridge.tenantDeletes.some((d) => d.id === orphan), 4000, 'Verwaiste gelöscht');
  assert.deepEqual(bridge.tenantDeletes, [{ id: orphan, logout: true }]);
  await until(() => bridge.tenants.has(lost.id), 4000, 'Fehlender neu angelegt');
  assert.deepEqual(bridge.tenantCreates, [lost.id], 'nur der fehlende');
  const entry = ctx.tm.tenants[lost.id];
  assert.notEqual(entry.link.token, oldToken);
  const again = ctx.tm.gateway(lost.id);
  await until(() => again.bridges.list[0].connected, 6000, 'Link mit neuem Token');
  assert.equal(bridge.tenants.get(lost.id).child.hellos.at(-1).token, entry.link.token);
  // Der alte Login gilt als abgemeldet (die Frist für „abgemeldet“ läuft), der Mandant bleibt gebunden.
  assert.equal(again.state.data.logins['4915112345678'].state, 'LOGGED_OUT');
  assert.equal(hasLogin(again), false);
  assert.equal(entry.state, 'bound');
  assert.ok(ctx.logs.some((l) => /fehlt bei der Bridge/.test(l)));
  // Der andere läuft unverändert weiter.
  assert.equal(ctx.tm.tenants[keep.id].state, 'reserved');
  assert.ok(ctx.tm.gateway(keep.id));
});

test('provision.sock: nur capacity und reserve, keine IDs, Konten oder Token; Modus 0660', async (t) => {
  const ctx = await setup(t, { tenants: 2 });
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
  assert.deepEqual(cap, { ok: true, open: true, bridges: [{ bridge: 'main', network: 'whatsapp', name: 'WhatsApp', free: 2, max: 2 }] });
  const raw = await ask({ cmd: 'reserve', bridge: 'main' });
  const res = JSON.parse(raw);
  assert.deepEqual(Object.keys(res).sort(), ['expiresAt', 'link', 'name', 'ok']);
  assert.equal(res.ok, true);
  assert.match(res.link, /^meshup:\/\/bridge\?k=/);
  assert.equal(res.name, 'WhatsApp-Bridge');
  const [id] = Object.keys(ctx.tm.tenants);
  const { token } = ctx.tm.tenants[id].link;
  assert.ok(!raw.includes(id) && !raw.includes(token), 'keine ID, kein Token');
  assert.equal(raw.split('\n').length, 2, 'genau eine Zeile');
  assert.equal(JSON.parse(await ask({ cmd: 'capacity' })).bridges[0].free, 1);
  assert.deepEqual(JSON.parse(await ask({ cmd: 'reserve', bridge: 'snapchat' })), { ok: false, error: 'unknown' });
  assert.deepEqual(JSON.parse(await ask({ cmd: 'reserve' })), { ok: false, error: 'unknown' });
  assert.deepEqual(JSON.parse(await ask({ cmd: 'tenants' })), { ok: false, error: 'bad_request' });
  assert.deepEqual(JSON.parse(await ask('kaputt\n')), { ok: false, error: 'bad_request' });
  ctx.tm.setOpen(false);
  assert.deepEqual(JSON.parse(await ask({ cmd: 'reserve', bridge: 'main' })), { ok: false, error: 'closed' });
  assert.equal(JSON.parse(await ask({ cmd: 'capacity' })).open, false);
  ctx.tm.setOpen(true);
  await ctx.tm.reserve('main', { operator: true });
  assert.deepEqual(JSON.parse(await ask({ cmd: 'reserve', bridge: 'main' })), { ok: false, error: 'full' });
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
  assert.deepEqual(await ask2({ cmd: 'capacity' }), { ok: true, open: false, bridges: [] });
  assert.deepEqual(await ask2({ cmd: 'reserve', bridge: 'main' }), { ok: false, error: 'closed' });
});

test('control.sock: reserve, tenants (ohne Konten und Token), open (gespeichert), tenant-delete [--keep-login], status', async (t) => {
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
  assert.ok(r.expiresAt >= before + 5 * MIN && r.expiresAt <= Date.now() + 5 * MIN);
  // Ohne Bridge-Namen: die erste mit tenant.v1.
  const r2 = await askControl(sock, { cmd: 'reserve' });
  assert.equal(r2.bridge, 'main');
  const { account } = await bindDirect(ctx, r2);
  const list = await askControl(sock, { cmd: 'tenants' });
  assert.equal(list.ok, true);
  assert.deepEqual(list.tenants.map((x) => [x.id, x.state]).sort(), [[r.id, 'reserved'], [r2.id, 'bound']].sort());
  const text = JSON.stringify(list);
  assert.ok(!text.includes(account) && !text.includes(sha(account)), 'keine Konten');
  for (const id of [r.id, r2.id]) assert.ok(!text.includes(ctx.tm.tenants[id].link.token), 'keine Token');
  const status = await askControl(sock, { cmd: 'status' });
  assert.deepEqual([status.status.tenants.count, status.status.tenants.reserved, status.status.tenants.bound], [2, 1, 1]);
  // Notschalter für die Seite, gespeichert über einen Neustart.
  assert.deepEqual(await askControl(sock, { cmd: 'open', on: false }), { ok: true, open: false });
  assert.deepEqual(await askControl(sock, { cmd: 'open' }), { ok: true, open: false });
  const again = new TenantManager({ dataDir: path.join(ctx.dir, 'gw'), owner: ctx.gw, log: () => {} });
  assert.equal(again.open, false);
  // Löschen: Standard mit Abmelden, --keep-login ohne.
  assert.equal((await askControl(sock, { cmd: 'tenant-delete', id: r.id, keepLogin: true })).ok, true);
  assert.equal((await askControl(sock, { cmd: 'tenant-delete', id: r2.id })).ok, true);
  assert.deepEqual(ctx.bridge.tenantDeletes, [{ id: r.id, logout: false }, { id: r2.id, logout: true }]);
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
  assert.match((await askControl(sock2, { cmd: 'reserve', bridge: 'main' })).error, /Mandanten aus/);
  assert.equal((await askControl(sock2, { cmd: 'status' })).status.tenants, undefined);
});
