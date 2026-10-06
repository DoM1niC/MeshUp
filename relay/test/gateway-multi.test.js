'use strict';

/**
 * Mehrere Bridges an einem Gateway (bridges.js): WhatsApp und Snapchat als zwei Bridge-Instanzen mit eigenem Socket, Token,
 * seq und Instanz – simuliert mit zwei FakeBridges (fake-bridge.js), echtem Mesh-Node und einem App-Gerät (sim-device.js).
 * Geprüft: Konfiguration, ein NetHello mit beiden Netzen, zusammengeführter Spiegel, Routing nach Chat/Login/Netz/Vorgang,
 * Features je Bridge, Ausfall einer Bridge, Chat-IDs, die es bei beiden gibt, Migration des Zustands mit einer Bridge und
 * Bridge-Link 1.11 (cookielogin.v1).
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { KeyPair } = require('../src/noise');
const { Relay } = require('../src/relay');
const { Gateway } = require('../src/gateway/gateway');
const { parse, options } = require('../src/gateway/main');
const { Bridges, migrate, aliasId } = require('../src/gateway/bridges');
const translate = require('../src/gateway/translate');
const payload = require('../src/mesh/payload');
const { FrameType } = require('../src/mesh/securelink');
const { FakeBridge, SERVER } = require('./fake-bridge');
const { SimDevice, signedList, APP_FEATURES, NETWORKS } = require('./sim-device');

const wait = (ms) => new Promise((r) => setTimeout(r, ms));
const JPEG = Buffer.from('ffd8ffe000104a46494600010100000100010000ffdb004300' + '08'.repeat(64) + 'ffd9', 'hex');

async function until(cond, timeoutMs = 4000, what = 'Bedingung') {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (await cond()) return;
    await wait(20);
  }
  throw new Error(`${what} nicht erfüllt`);
}

let seq = 0;
const tmp = () => fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gw-multi-${process.pid}-${seq++}-`));

// ---------------------------------------------------------------- ohne Netz

test('Konfiguration: wie bisher eine Bridge „main“; mehrere mit Namen, Token je Bridge aus Umgebung bzw. Datei', () => {
  const dir = tmp();
  try {
    // Unverändert: Standard-Socket, Token aus MESHUP_GATEWAY_BRIDGE_TOKEN.
    assert.deepEqual(options(parse(['--gateway', 'run']), { MESHUP_GATEWAY_BRIDGE_TOKEN: 'wa' }).bridges, [{ name: 'main', socketPath: '/run/meshup-bridge/link.sock', token: 'wa' }]);
    assert.deepEqual(options(parse(['--gateway', 'run', '--bridge-socket', '/x/link.sock', '--bridge-token', 't']), {}).bridges, [{ name: 'main', socketPath: '/x/link.sock', token: 't' }]);
    assert.deepEqual(options(parse(['--bridge-socket', 'off']), {}).bridges, []);
    // Zwei Bridges: die erste ohne Namen bleibt „main“ (ihr Zustand bleibt ihr), die zweite mit eigenem Token.
    const env = { MESHUP_GATEWAY_BRIDGE_SOCKET: '/run/meshup-bridge/link.sock,snapchat=/run/meshup-bridge-snapchat/link.sock', MESHUP_GATEWAY_BRIDGE_TOKEN: 'wa', MESHUP_GATEWAY_BRIDGE_TOKEN_SNAPCHAT: 'sc' };
    assert.deepEqual(options(parse([]), env).bridges, [
      { name: 'main', socketPath: '/run/meshup-bridge/link.sock', token: 'wa' },
      { name: 'snapchat', socketPath: '/run/meshup-bridge-snapchat/link.sock', token: 'sc' },
    ]);
    // Token aus einer Datei geht vor (systemd LoadCredential); MESHUP_GATEWAY_BRIDGE_TOKEN gilt nur für die erste.
    const file = path.join(dir, 'snap.token');
    fs.writeFileSync(file, 'aus-datei\n');
    const fromFile = options(parse(['--bridge-socket', 'whatsapp=/a.sock,snapchat=/b.sock', '--bridge-token-file', `snapchat=${file}`]), { MESHUP_GATEWAY_BRIDGE_TOKEN: 'wa', MESHUP_GATEWAY_BRIDGE_TOKEN_SNAPCHAT: 'env' }).bridges;
    assert.deepEqual(fromFile.map((b) => [b.name, b.token]), [['whatsapp', 'wa'], ['snapchat', 'aus-datei']]);
    assert.throws(() => options(parse(['--bridge-socket', 'a=/a.sock,a=/b.sock']), {}), /doppelt/);
    assert.throws(() => options(parse(['--bridge-socket', 'Snap Chat=/a.sock']), {}), /ungültiger Name/);
    assert.throws(() => options(parse(['--bridge-socket', '/a.sock', '--bridge-token-file', `x=${file}`]), {}), /keine Bridge „x“/);
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

/** state.json eines Gateways mit einer Bridge (vor den mehreren Bridges). */
function legacyState() {
  return {
    link: { instance: 'a'.repeat(32), lastSeq: 42 },
    bridge: { version: 'v0.9', networks: [{ id: 'whatsapp', displayName: 'WhatsApp' }], owner: '@a_00000000:x', features: ['media.v1'] },
    chats: { '!wa1:x': { chatId: '!wa1:x', network: 'whatsapp', kind: 'dm' } },
    ghosts: { '@whatsapp_1:x': { ghostId: '@whatsapp_1:x', network: 'whatsapp' } },
    logins: { 4935017672414: { login: '4935017672414', network: 'whatsapp', state: 'CONNECTED' } },
    held: {},
    outbox: { t1: { chatId: '!wa1:x', content: { type: 'msg', text: 'x' }, at: 1, tries: 0 } },
    compat: {},
    sentMedia: {},
    polls: {},
  };
}

test('Migration: Zustand einer Bridge kommt unter die bisherige Bridge – Instanz, seq, Chats, Sendungen; idempotent', () => {
  const configs = [
    { name: 'main', socketPath: '/run/meshup-bridge/link.sock', token: '' },
    { name: 'snapchat', socketPath: '/run/meshup-bridge-snapchat/link.sock', token: '' },
  ];
  const st = legacyState();
  assert.equal(migrate(st, configs), true);
  assert.equal(st.link, undefined);
  assert.equal(st.bridge, undefined);
  assert.deepEqual(st.bridges.main.link, { instance: 'a'.repeat(32), lastSeq: 42 });
  assert.equal(st.bridges.main.hello.version, 'v0.9');
  assert.equal(st.bridges.main.socket, '/run/meshup-bridge/link.sock');
  assert.deepEqual(st.bridges.snapchat, { socket: '/run/meshup-bridge-snapchat/link.sock', link: { instance: '', lastSeq: 0 }, hello: null });
  assert.equal(st.origin.chats['!wa1:x'], 'main');
  assert.equal(st.origin.logins['4935017672414'], 'main');
  assert.equal(st.outbox.t1.bridge, 'main');
  assert.equal(st.legacyBridge, 'main');
  const copy = JSON.stringify(st);
  assert.equal(migrate(st, configs), false, 'zweites Mal nichts');
  assert.equal(JSON.stringify(st), copy);

  // Heißt die bisherige Bridge jetzt wie ihr Netz und steht nicht mehr vorn: der Zustand findet sie trotzdem.
  const named = legacyState();
  migrate(named, [{ name: 'snapchat', socketPath: '/s.sock' }, { name: 'whatsapp', socketPath: '/w.sock' }]);
  assert.equal(named.bridges.whatsapp.link.lastSeq, 42);
  assert.equal(named.bridges.snapchat.link.lastSeq, 0);
  // Umbenannt (gleicher Socket): Zustand, Herkunft und Sendungen wandern mit.
  migrate(st, [{ name: 'whatsapp', socketPath: '/run/meshup-bridge/link.sock' }, configs[1]]);
  assert.equal(st.bridges.main, undefined);
  assert.equal(st.bridges.whatsapp.link.lastSeq, 42);
  assert.equal(st.origin.chats['!wa1:x'], 'whatsapp');
  assert.equal(st.outbox.t1.bridge, 'whatsapp');
});

test('Chat-IDs: Gleiche ID bei zwei Netzen → eigene, feste ID für die zweite Bridge; derselbe Chat wandert nur', () => {
  const st = legacyState();
  const b = new Bridges({ st, configs: [{ name: 'main', socketPath: '/w.sock' }, { name: 'snapchat', socketPath: '/s.sock' }] });
  const [wa, snap] = b.list;
  wa.data.hello = { networks: [{ id: 'whatsapp' }], features: [] };
  snap.data.hello = { networks: [{ id: 'snapchat' }], features: [] };
  // Neue ID: gehört ab jetzt Snapchat, bleibt, wie sie ist.
  assert.equal(b.inChat(snap, '!neu:x', 'snapchat'), '!neu:x');
  assert.equal(b.forChat('!neu:x'), snap);
  // Dieselbe ID wie ein WhatsApp-Chat, aber ein Snapchat-Chat: eigene ID, die WhatsApp-ID bleibt bei WhatsApp.
  const alias = b.inChat(snap, '!wa1:x', 'snapchat', { transfer: true });
  assert.notEqual(alias, '!wa1:x');
  assert.equal(alias, aliasId('snapchat', '!wa1:x'));
  assert.match(alias, /^![A-Za-z0-9_-]{22}:x$/);
  assert.equal(b.forChat('!wa1:x'), wa);
  assert.equal(b.forChat(alias), snap);
  assert.equal(b.inChat(snap, '!wa1:x'), alias, 'immer dieselbe');
  assert.equal(b.outChat(snap, alias), '!wa1:x');
  assert.deepEqual(b.mapOut(snap, { chatId: alias, args: { chatId: alias } }), { chatId: '!wa1:x', args: { chatId: '!wa1:x' } });
  assert.equal(b.outChat(wa, '!wa1:x'), '!wa1:x');
  // Über einen Neustart (aus state.json).
  const again = new Bridges({ st: JSON.parse(JSON.stringify(st)), configs: [{ name: 'main', socketPath: '/w.sock' }, { name: 'snapchat', socketPath: '/s.sock' }] });
  assert.equal(again.outChat(again.get('snapchat'), alias), '!wa1:x');
  // Derselbe Chat (gleiches Netz) von einer anderen Bridge: kein Alias; net.chat übernimmt ihn.
  const other = new Bridges({ st: legacyState(), configs: [{ name: 'alt', socketPath: '/a.sock' }, { name: 'neu', socketPath: '/n.sock' }] });
  other.get('neu').data.hello = { networks: [{ id: 'whatsapp' }] };
  assert.equal(other.inChat(other.get('neu'), '!wa1:x', 'whatsapp'), '!wa1:x');
  assert.equal(other.forChat('!wa1:x').name, 'alt');
  assert.equal(other.inChat(other.get('neu'), '!wa1:x', 'whatsapp', { transfer: true }), '!wa1:x');
  assert.equal(other.forChat('!wa1:x').name, 'neu');
});

test('cookielogin.v1: NetLoginStep mit WebView-Angaben und Feldquellen – 1:1, CBOR hin und zurück', () => {
  const step = {
    process: 'p1',
    network: 'snapchat',
    flow: 'cookies',
    step: 'fi.mau.snapchat.cookies',
    type: 'cookies',
    url: 'https://accounts.snapchat.com/accounts/v2/login',
    userAgent: 'Mozilla/5.0 (X11; Linux x86_64) Test',
    waitForUrl: '^https://www\\.snapchat\\.com/web',
    extractJs: 'return JSON.stringify(localStorage)',
    hidden: true,
    fields: [
      {
        id: 'session',
        type: 'cookie',
        name: 'Sitzung',
        required: true,
        sources: [
          { type: 'cookie', name: '__Host-sc-a-auth-session', cookieDomain: 'accounts.snapchat.com' },
          { type: 'request_header', name: 'x-snap-access-token', requestUrlRegex: '^https://web\\.snapchat\\.com/' },
          { type: 'local_storage', name: 'token' },
          { type: 'request_body', name: 'auth', requestUrlRegex: '/login$' },
          { type: 'special', name: 'userAgent' },
        ],
      },
      { id: 'alt', type: 'cookie', name: 'Alt' },
    ],
  };
  const p = translate.netLoginStep(step);
  assert.equal(p.userAgent, step.userAgent);
  assert.equal(p.waitForUrl, step.waitForUrl);
  assert.equal(p.extractJs, step.extractJs);
  assert.equal(p.hidden, true);
  assert.equal(p.fields[0].required, true);
  assert.deepEqual(p.fields[0].sources[0], { type: 'cookie', name: '__Host-sc-a-auth-session', cookieDomain: 'accounts.snapchat.com', requestUrlRegex: null });
  assert.deepEqual(p.fields[0].sources[1], { type: 'request_header', name: 'x-snap-access-token', cookieDomain: null, requestUrlRegex: '^https://web\\.snapchat\\.com/' });
  assert.deepEqual([p.fields[1].required, p.fields[1].sources], [false, []]);
  const back = payload.decodePayload(payload.encodePayload(p));
  assert.equal(back.userAgent, step.userAgent);
  assert.equal(back.waitForUrl, step.waitForUrl);
  assert.equal(back.extractJs, step.extractJs);
  assert.equal(back.hidden, true);
  assert.deepEqual(back.fields[0].sources.map((s) => [s.type, s.name, s.cookieDomain, s.requestUrlRegex]), step.fields[0].sources.map((s) => [s.type, s.name, s.cookieDomain ?? null, s.requestUrlRegex ?? null]));
  // Ohne die neuen Felder (ältere Bridge): Kodierung genau wie vorher – nichts Neues im CBOR.
  const plain = translate.netLoginStep({ process: 'p2', type: 'user_input', fields: [{ id: 'phone', type: 'phone_number', name: 'Nummer' }] });
  const bytes = payload.encodePayload(plain).toString('latin1');
  for (const k of ['userAgent', 'waitForUrl', 'extractJs', 'hidden', 'required', 'sources']) assert.ok(!bytes.includes(k), k);
  // Kompatibilitätsmodus kennt Snapchat.
  assert.equal(translate.networkLabel('snapchat'), 'Snapchat');
});

// ---------------------------------------------------------------- mit zwei Bridges

const SNAP_SERVER = SERVER;

async function setup(t, { compat = false, bridgeDownMs = 300 } = {}) {
  const dir = tmp();
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const wa = new FakeBridge({ socketPath: path.join(dir, 'wa.sock') });
  wa.features.push('status.v1', 'presence.v1', 'favorites.v1', 'rich.v1', 'cookielogin.v1');
  // Die Snapchat-Bridge kann weniger: keine Chat-Befehle, kein Status, kein Online-Status, keine Umfragen.
  const snap = new FakeBridge({
    socketPath: path.join(dir, 'snap.sock'),
    network: 'snapchat',
    displayName: 'Snapchat',
    login: 'snap-user-1',
    loginFlows: [{ id: 'cookies', name: 'Snapchat im Browser' }],
    upstream: { 'go.mau.fi/mautrix-meta': 'v0.2609.0' },
    version: 'v0.1.0-snap',
  });
  snap.features = ['media.v1', 'login.v1', 'cmd.v1', 'cookielogin.v1'];
  await wa.listen();
  await snap.listen();
  const logs = [];
  const opts = {
    dataDir: path.join(dir, 'gw'),
    nodes: [`127.0.0.1:${port}`],
    bridges: [
      { name: 'main', socketPath: wa.socketPath, token: 'wa-token' },
      { name: 'snapchat', socketPath: snap.socketPath, token: 'snap-token' },
    ],
    name: 'Test-Bridge',
    compat,
    wakeInsecure: true,
    bridgeDownMs,
    log: (m) => logs.push(m),
  };
  const ctx = { dir, relay, port, wa, snap, logs, opts, devices: [] };
  ctx.gw = new Gateway(opts);
  await ctx.gw.start();
  t.after(async () => {
    for (const d of ctx.devices) d.close();
    await ctx.gw.stop();
    wa.close();
    snap.close();
    relay.close();
    fs.rmSync(dir, { recursive: true, force: true });
  });
  await until(() => ctx.gw.bridges.get('main').connected && ctx.gw.bridges.get('snapchat').connected, 4000, 'beide Bridge-Links');
  return ctx;
}

/** Gerät mit Net*-Payloads koppeln (NetPair). */
async function pairNet(ctx) {
  const keys = KeyPair.generate();
  const a = new SimDevice({ keys, name: 'A', features: APP_FEATURES | NETWORKS, list: signedList(keys, 1, [{ keys: KeyPair.generate() }]), listVersion: 1 });
  ctx.devices.push(a);
  await a.connectRelay(ctx.port, [ctx.gw.myKey]);
  a.connectTo(ctx.gw.myKey);
  await a.waitLink();
  await until(() => ctx.gw.peers.hasSession(a.key), 3000, 'Sitzung');
  const r = ctx.gw.startPairing();
  a.send(ctx.gw.myKey, { $type: 'net-pair', secret: Buffer.from(r.bridge.match(/s=([A-Za-z0-9_-]+)/)[1], 'base64url'), name: 'A' });
  await a.waitFor((p) => p.$type === 'net-result' && p.id === 'net-pair' && p.ok, 4000, 'Kopplung');
  return a;
}

const msg = (id, text, extra = {}) => payload.encodePayload({ $type: 'msg', id, sentAt: Date.now(), text, ...extra });

test('Zwei Bridges: ein NetHello mit beiden Netzen, Token und hello je Bridge, Logins, Chats und Ghosts zusammen', async (t) => {
  const ctx = await setup(t);
  const { wa, snap } = ctx;
  const w = wa.setupDm();
  const s = snap.setupDm({ name: 'Sina', remoteId: 'snap-conv-1' });
  await until(() => ctx.gw.state.data.chats[w.chatId] && ctx.gw.state.data.chats[s.chatId], 3000, 'beide Chats im Spiegel');
  // Jede Bridge bekommt ihr Token und ein hello mit cookielogin.v1 (Bridge-Link 1.11).
  assert.equal(wa.hellos[0].token, 'wa-token');
  assert.equal(snap.hellos[0].token, 'snap-token');
  for (const b of [wa, snap]) {
    assert.ok(b.hellos[0].features.includes('cookielogin.v1'));
    assert.ok(b.hellos[0].minor >= 11);
  }
  const a = await pairNet(ctx);
  const hello = (await a.waitFor((p) => p.$type === 'net-hello' && p.networks.length === 2, 4000, 'NetHello mit zwei Netzen')).payload;
  assert.deepEqual(hello.networks.map((n) => [n.id, n.displayName, n.loginFlows[0].id]), [['whatsapp', 'WhatsApp', 'phone'], ['snapchat', 'Snapchat', 'cookies']]);
  assert.equal(hello.connected, true);
  assert.equal(hello.version, 'v0.1.0-test / v0.1.0-snap');
  assert.deepEqual(Object.keys(hello.upstream).sort(), ['go.mau.fi/mautrix-meta', 'go.mau.fi/mautrix-whatsapp']);
  // Features, die eine der Bridges nennt – geprüft wird je Bridge beim Senden.
  for (const f of ['status.v1', 'presence.v1', 'cookielogin.v1']) assert.ok(hello.features.includes(f), f);
  assert.equal(hello.owner, wa.owner);
  for (const [login, network] of [['4935017672414', 'whatsapp'], ['snap-user-1', 'snapchat']]) await a.waitFor((p) => p.$type === 'net-state' && p.login === login && p.network === network, 4000, `Login ${network}`);
  for (const [chatId, network] of [[w.chatId, 'whatsapp'], [s.chatId, 'snapchat']]) await a.waitFor((p) => p.$type === 'net-chat' && p.chatId === chatId && p.network === network, 4000, `Chat ${network}`);
  for (const ghostId of [w.ghostId, s.ghostId]) await a.waitFor((p) => p.$type === 'net-ghost' && p.ghostId === ghostId, 4000, ghostId);
  // Ereignisse beider Netze kommen an; status nennt beide Bridges.
  const e1 = wa.incoming(w.chatId, w.ghostId, 'von WhatsApp');
  const e2 = snap.incoming(s.chatId, s.ghostId, 'von Snapchat');
  assert.equal((await a.waitFor((p) => p.$type === 'net-ev' && p.eventId === e1)).payload.network, 'whatsapp');
  assert.equal((await a.waitFor((p) => p.$type === 'net-ev' && p.eventId === e2)).payload.network, 'snapchat');
  const st = ctx.gw.status();
  assert.deepEqual(st.bridges.map((b) => [b.name, b.connected, b.networks, b.logins]), [['main', true, ['whatsapp'], 1], ['snapchat', true, ['snapchat'], 1]]);
  assert.equal(st.bridge.connected, true);
  // Zustand je Bridge: eigene Instanz und seq.
  const saved = ctx.gw.state.data.bridges;
  await until(() => saved.main.link.lastSeq === wa.seq && saved.snapchat.link.lastSeq === snap.seq, 3000, 'seq je Bridge');
  assert.equal(saved.main.link.instance, wa.instance);
  assert.equal(saved.snapchat.link.instance, snap.instance);
});

test('Routing: Senden, Lesen, Tippen, Befehle und Login gehen an die zuständige Bridge – nur mit ihren Features', async (t) => {
  const ctx = await setup(t);
  const { wa, snap, gw } = ctx;
  const w = wa.setupDm();
  const s = snap.setupDm({ name: 'Sina', remoteId: 'snap-conv-1', avatar: `mxc://${SNAP_SERVER}/dsnapavatar` });
  await until(() => gw.state.data.chats[w.chatId] && gw.state.data.chats[s.chatId], 3000, 'Chats');
  const a = await pairNet(ctx);
  const B = gw.myKey;
  // Senden: je an die Bridge des Chats, das Echo kommt mit seinem Netz.
  a.send(B, { $type: 'net-send', chatId: w.chatId, txn: 'txn-wa', inner: msg('txn-wa', 'an WhatsApp') });
  a.send(B, { $type: 'net-send', chatId: s.chatId, txn: 'txn-snap', inner: msg('txn-snap', 'an Snapchat') });
  await until(() => wa.sent.some((x) => x.txn === 'txn-wa') && snap.sent.some((x) => x.txn === 'txn-snap'), 3000, 'beide Sendungen');
  assert.ok(!wa.sent.some((x) => x.txn === 'txn-snap') && !snap.sent.some((x) => x.txn === 'txn-wa'));
  assert.equal((await a.waitFor((p) => p.$type === 'net-ev' && p.txn === 'txn-snap' && p.fromMe)).payload.network, 'snapchat');
  // Lesen und Tippen.
  a.send(B, { $type: 'net-read', chatId: s.chatId, eventId: '$x:y', at: Date.now() });
  await until(() => snap.requests.some((q) => q.t === 'net.read' && q.b.chatId === s.chatId), 3000, 'net.read an Snapchat');
  assert.ok(!wa.requests.some((q) => q.t === 'net.read'));
  const typing = [];
  snap.on('notify', (m) => m.t === 'net.typing' && typing.push(m.b));
  a.link.send(FrameType.NET_SIGNAL, payload.encodeClass('NetSignal', { chatId: s.chatId, typing: true, user: null, recording: false, timeoutMs: 0 }));
  await until(() => typing.length === 1, 3000, 'Tippen an Snapchat');
  // Befehle: Chat-Befehle nach dem Chat; was die Bridge nicht angekündigt hat, geht nicht an sie – der Fehler nennt das Netz.
  wa.commands = { mute: (args) => ({ chatId: args.chatId }), contacts: () => ({ contacts: [{ ghostId: w.ghostId, name: 'Dominic' }] }) };
  snap.commands = { contacts: () => ({ contacts: [{ ghostId: s.ghostId, name: 'Sina' }] }), leave: (args) => ({ chatId: args.chatId }) };
  a.send(B, { $type: 'net-cmd', id: 'mute-wa', cmd: 'mute', args: JSON.stringify({ chatId: w.chatId, until: -1 }) });
  assert.equal((await a.waitFor((p) => p.$type === 'net-result' && p.id === 'mute-wa')).payload.ok, true);
  a.send(B, { $type: 'net-cmd', id: 'mute-snap', cmd: 'mute', args: JSON.stringify({ chatId: s.chatId, until: -1 }) });
  const muted = (await a.waitFor((p) => p.$type === 'net-result' && p.id === 'mute-snap')).payload;
  assert.equal(muted.ok, false);
  assert.equal(muted.error.code, 'unsupported');
  assert.match(muted.error.message, /Snapchat/);
  a.send(B, { $type: 'net-cmd', id: 'fav-snap', cmd: 'favorite', args: JSON.stringify({ chatId: s.chatId, favorite: true }) });
  assert.equal((await a.waitFor((p) => p.$type === 'net-result' && p.id === 'fav-snap')).payload.error.code, 'unsupported');
  assert.ok(!snap.requests.some((q) => q.t === 'net.cmd' && ['mute', 'favorite'].includes(q.b.cmd)), 'nichts Unangekündigtes an Snapchat');
  a.send(B, { $type: 'net-cmd', id: 'leave-snap', cmd: 'leave', args: JSON.stringify({ chatId: s.chatId }) });
  assert.equal((await a.waitFor((p) => p.$type === 'net-result' && p.id === 'leave-snap')).payload.ok, true);
  // Kontakte ohne Netz: von beiden Bridges zusammen; mit Netz nur von dieser.
  a.send(B, { $type: 'net-cmd', id: 'contacts', cmd: 'contacts', args: '{}' });
  const all = JSON.parse((await a.waitFor((p) => p.$type === 'net-result' && p.id === 'contacts')).payload.data);
  assert.deepEqual(all.contacts.map((c) => c.name).sort(), ['Dominic', 'Sina']);
  a.send(B, { $type: 'net-cmd', id: 'contacts-snap', cmd: 'contacts', args: JSON.stringify({ network: 'snapchat' }) });
  assert.deepEqual(JSON.parse((await a.waitFor((p) => p.$type === 'net-result' && p.id === 'contacts-snap')).payload.data).contacts.map((c) => c.name), ['Sina']);
  // Ghost-Befehle nach dem Netz des Ghosts: ghost_info kann die Snapchat-Bridge nicht.
  a.send(B, { $type: 'net-cmd', id: 'gi', cmd: 'ghost_info', args: JSON.stringify({ ghostId: s.ghostId }) });
  assert.match((await a.waitFor((p) => p.$type === 'net-result' && p.id === 'gi')).payload.error.message, /Snapchat/);
  // Online-Status: nur an eine Bridge mit presence.v1.
  a.link.send(FrameType.NET_WATCH, payload.encodeClass('NetWatch', { chatId: s.chatId, watching: true }));
  a.link.send(FrameType.NET_WATCH, payload.encodeClass('NetWatch', { chatId: w.chatId, watching: true }));
  await until(() => wa.requests.some((q) => q.t === 'net.cmd' && q.b.cmd === 'presence' && q.b.args.chatId === w.chatId), 3000, 'presence an WhatsApp');
  await wait(100);
  assert.ok(!snap.requests.some((q) => q.b?.cmd === 'presence'));
  // Inhalte, die die Snapchat-Bridge nicht kann: abgelehnt, mit ihrem Netz im Fehler; nichts geht an sie.
  const before = snap.sent.length;
  a.send(B, { $type: 'net-send', chatId: s.chatId, txn: 'txn-poll', inner: msg('txn-poll', 'Pizza?', { poll: { options: ['Ja', 'Nein'], multiple: false } }) });
  const pollAck = (await a.waitFor((p) => p.$type === 'net-ack' && p.txn === 'txn-poll')).payload;
  assert.deepEqual([pollAck.ok, pollAck.error.code], [false, 'unsupported']);
  assert.match(pollAck.error.message, /Snapchat/);
  a.send(B, { $type: 'net-send', chatId: s.chatId, txn: 'txn-story', inner: payload.encodePayload({ $type: 'story', id: 'txn-story', sentAt: Date.now(), kind: 2, text: 'Status', expiresInMs: 86400000 }) });
  assert.match((await a.waitFor((p) => p.$type === 'net-ack' && p.txn === 'txn-story')).payload.error.message, /Status kann die Bridge für Snapchat nicht/);
  // An WhatsApp geht dieselbe Umfrage.
  a.send(B, { $type: 'net-send', chatId: w.chatId, txn: 'txn-poll-wa', inner: msg('txn-poll-wa', 'Pizza?', { poll: { options: ['Ja', 'Nein'], multiple: false } }) });
  await until(() => wa.sent.some((x) => x.txn === 'txn-poll-wa'), 3000, 'Umfrage an WhatsApp');
  assert.equal(snap.sent.length, before);
  // Unbekannter Chat bei mehreren Bridges: Fehler statt Raten.
  a.send(B, { $type: 'net-send', chatId: '!unbekannt:x', txn: 'txn-unknown', inner: msg('txn-unknown', 'wohin?') });
  assert.equal((await a.waitFor((p) => p.$type === 'net-ack' && p.txn === 'txn-unknown')).payload.error.code, 'no_such_chat');
  // Medien: von der Bridge, die sie ausgegeben hat – Bild im Snapchat-Chat, Profilbild des Snapchat-Ghosts.
  const uri = snap.addMedia(JPEG, 'image/jpeg', { uri: `mxc://${SNAP_SERVER}/dsnapbild` });
  snap.addMedia(JPEG, 'image/jpeg', { uri: `mxc://${SNAP_SERVER}/dsnapavatar` });
  const ev = '$snapbild:bridge.meshup.invalid';
  snap.emitDurable('net.event', { network: 'snapchat', chatId: s.chatId, eventId: ev, sender: s.ghostId, at: Date.now(), inner: { type: 'msg', media: { uri, kind: 'image', mime: 'image/jpeg', size: JPEG.length, w: 4, h: 3 } } });
  const pic = payload.decodePayload((await a.waitFor((p) => p.$type === 'net-ev' && p.eventId === ev)).payload.inner);
  assert.ok(Buffer.from(pic.image).equals(JPEG));
  a.send(B, { $type: 'net-cmd', id: 'av', cmd: 'avatar', args: JSON.stringify({ uri: `mxc://${SNAP_SERVER}/dsnapavatar` }) });
  assert.equal((await a.waitFor((p) => p.$type === 'net-result' && p.id === 'av')).payload.ok, true);
  assert.deepEqual(snap.mediaGets.map((g) => g.uri), [uri, `mxc://${SNAP_SERVER}/dsnapavatar`]);
  assert.equal(wa.mediaGets.length, 0);
});

test('cookielogin.v1 durch das Gateway: Login-Start nach Netz, Schritt 1:1 an das Gerät, Cookies an dieselbe Bridge', async (t) => {
  const ctx = await setup(t);
  const { wa, snap, gw } = ctx;
  const a = await pairNet(ctx);
  snap.replies['net.login.start'] = (b) => (b.flow === 'cookies' ? { process: 'proc-snap-1' } : { error: { code: 'bad_request', message: 'flow' } });
  a.send(gw.myKey, { $type: 'net-login-start', flow: 'cookies', network: 'snapchat' });
  await a.waitFor((p) => p.$type === 'net-result' && p.id === 'net-login-start' && p.ok, 4000, 'Login gestartet');
  assert.ok(!wa.requests.some((q) => q.t === 'net.login.start'));
  const step = {
    process: 'proc-snap-1',
    network: 'snapchat',
    flow: 'cookies',
    step: 'fi.mau.snapchat.cookies',
    type: 'cookies',
    url: 'https://accounts.snapchat.com/accounts/v2/login',
    userAgent: 'Mozilla/5.0 Test',
    waitForUrl: '^https://www\\.snapchat\\.com/web',
    extractJs: 'return 1',
    hidden: true,
    fields: [{ id: 'session', type: 'cookie', name: 'Sitzung', required: true, sources: [{ type: 'cookie', name: '__Host-sc-a-auth-session', cookieDomain: 'snapchat.com' }] }],
  };
  snap.emitVolatile('net.login', step);
  const got = (await a.waitFor((p) => p.$type === 'net-login' && p.process === 'proc-snap-1', 4000, 'Login-Schritt')).payload;
  assert.deepEqual([got.type, got.url, got.userAgent, got.waitForUrl, got.extractJs, got.hidden], ['cookies', step.url, step.userAgent, step.waitForUrl, step.extractJs, true]);
  assert.equal(got.fields[0].required, true);
  assert.deepEqual(got.fields[0].sources, [{ type: 'cookie', name: '__Host-sc-a-auth-session', cookieDomain: 'snapchat.com', requestUrlRegex: null }]);
  // Zurück: Cookies (Schlüssel = Feld-ID) an die Bridge des Vorgangs.
  a.send(gw.myKey, { $type: 'net-login-submit', process: 'proc-snap-1', cookies: { session: 'geheim' } });
  await until(() => snap.requests.some((q) => q.t === 'net.login.submit'), 3000, 'Submit an Snapchat');
  const submit = snap.requests.find((q) => q.t === 'net.login.submit').b;
  assert.equal(submit.process, 'proc-snap-1');
  assert.deepEqual({ ...submit.cookies }, { session: 'geheim' });
  assert.ok(!wa.requests.some((q) => q.t === 'net.login.submit'));
  // Abbrechen geht ebenso an Snapchat; ohne Netz, aber mit dem Ablauf „cookies“ findet das Gateway die Bridge auch.
  a.send(gw.myKey, { $type: 'net-login-cancel', process: 'proc-snap-1' });
  await until(() => snap.requests.some((q) => q.t === 'net.login.cancel'), 3000, 'Cancel an Snapchat');
  a.send(gw.myKey, { $type: 'net-login-start', flow: 'cookies' });
  await until(() => snap.requests.filter((q) => q.t === 'net.login.start').length === 2, 3000, 'Login-Start nach Ablauf');
  // Ein fremdes Netz: Fehler.
  a.send(gw.myKey, { $type: 'net-login-start', flow: 'qr', network: 'signal' });
  await a.waitFor((p) => p.$type === 'net-result' && p.id === 'net-login-start' && !p.ok && /signal/.test(p.error.message), 4000, 'Fehler für Signal');
});

test('Ausfall einer Bridge: die andere läuft weiter, Fehler nennen das Netz, Logins „unterbrochen“, danach geht alles nach', async (t) => {
  const ctx = await setup(t, { bridgeDownMs: 200 });
  const { wa, snap, gw } = ctx;
  const w = wa.setupDm();
  const s = snap.setupDm({ name: 'Sina', remoteId: 'snap-conv-1' });
  await until(() => gw.state.data.chats[w.chatId] && gw.state.data.chats[s.chatId], 3000, 'Chats');
  const a = await pairNet(ctx);
  const B = gw.myKey;
  snap.close();
  await until(() => !gw.bridges.get('snapchat').connected, 3000, 'Snapchat getrennt');
  // WhatsApp läuft weiter.
  const e1 = wa.incoming(w.chatId, w.ghostId, 'trotzdem da');
  await a.waitFor((p) => p.$type === 'net-ev' && p.eventId === e1, 4000, 'WhatsApp-Ereignis');
  a.send(B, { $type: 'net-send', chatId: w.chatId, txn: 'txn-wa-down', inner: msg('txn-wa-down', 'geht') });
  await a.waitFor((p) => p.$type === 'net-ack' && p.txn === 'txn-wa-down' && p.ok, 4000, 'WhatsApp-Sendung');
  // Snapchat: Befehle scheitern mit dem Netz im Fehler, Sendungen warten.
  a.send(B, { $type: 'net-cmd', id: 'leave-down', cmd: 'leave', args: JSON.stringify({ chatId: s.chatId }) });
  const err = (await a.waitFor((p) => p.$type === 'net-result' && p.id === 'leave-down')).payload.error;
  assert.equal(err.code, 'network_error');
  assert.match(err.message, /Bridge für Snapchat nicht verbunden/);
  a.send(B, { $type: 'net-send', chatId: s.chatId, txn: 'txn-snap-down', inner: msg('txn-snap-down', 'wartet') });
  await until(() => gw.state.data.outbox['txn-snap-down'], 3000, 'Sendung wartet');
  // NetHello bleibt „verbunden“; die Snapchat-Logins melden sich als unterbrochen.
  const down = (await a.waitFor((p) => p.$type === 'net-state' && p.login === 'snap-user-1' && p.state === 'BRIDGE_UNREACHABLE', 4000, 'Login unterbrochen')).payload;
  assert.match(down.message, /Snapchat/);
  const hello = a.inbox.filter((i) => i.payload.$type === 'net-hello').at(-1).payload;
  assert.equal(hello.connected, true);
  assert.equal(hello.networks.length, 2, 'das Netz verschwindet nicht');
  assert.ok(!a.inbox.some((i) => i.payload.$type === 'net-state' && i.payload.login === '4935017672414' && i.payload.state === 'BRIDGE_UNREACHABLE'));
  // Ein Gerät, das jetzt einen Schnappschuss bekommt, sieht es auch so.
  assert.equal(gw.loginState(gw.state.data.logins['snap-user-1']).state, 'BRIDGE_UNREACHABLE');
  // Bridge wieder da: die wartende Sendung geht raus, der Login ist wieder, wie er war.
  const mark = a.inbox.length;
  await snap.listen();
  await until(() => gw.bridges.get('snapchat').connected, 8000, 'Snapchat wieder verbunden');
  await until(() => snap.sent.some((x) => x.txn === 'txn-snap-down'), 3000, 'nachgeholte Sendung');
  await until(() => a.inbox.slice(mark).some((i) => i.payload.$type === 'net-state' && i.payload.login === 'snap-user-1' && i.payload.state === 'CONNECTED'), 4000, 'Login wieder verbunden');
  assert.equal(gw.bridges.get('snapchat').downNotified, false);
});

test('Gleiche Chat-ID bei beiden Bridges: WhatsApp behält seine, Snapchat bekommt eine eigene – hin und zurück, auch nach Neustart', async (t) => {
  const ctx = await setup(t);
  const { wa, snap } = ctx;
  const same = `!gleich:${SERVER}`;
  wa.setupDm({ chatId: same });
  await until(() => ctx.gw.state.data.chats[same], 3000, 'WhatsApp-Chat');
  const s = snap.setupDm({ chatId: same, name: 'Sina', remoteId: 'snap-conv-1' });
  const alias = aliasId('snapchat', same);
  await until(() => ctx.gw.state.data.chats[alias], 3000, 'Snapchat-Chat unter eigener ID');
  assert.equal(ctx.gw.state.data.chats[same].network, 'whatsapp');
  assert.equal(ctx.gw.state.data.chats[alias].network, 'snapchat');
  const a = await pairNet(ctx);
  await a.waitFor((p) => p.$type === 'net-chat' && p.chatId === alias && p.network === 'snapchat', 4000, 'Snapchat-Chat beim Gerät');
  await a.waitFor((p) => p.$type === 'net-chat' && p.chatId === same && p.network === 'whatsapp', 4000, 'WhatsApp-Chat beim Gerät');
  const ev = snap.incoming(same, s.ghostId, 'in Snapchat');
  assert.equal((await a.waitFor((p) => p.$type === 'net-ev' && p.eventId === ev)).payload.chatId, alias);
  a.send(ctx.gw.myKey, { $type: 'net-send', chatId: alias, txn: 'txn-alias', inner: msg('txn-alias', 'an Snapchat') });
  await until(() => snap.sent.some((x) => x.txn === 'txn-alias'), 3000, 'Sendung an Snapchat');
  assert.equal(snap.sent.find((x) => x.txn === 'txn-alias').chatId, same, 'die Bridge bekommt ihre eigene ID');
  assert.equal((await a.waitFor((p) => p.$type === 'net-ev' && p.txn === 'txn-alias' && p.fromMe)).payload.chatId, alias);
  a.send(ctx.gw.myKey, { $type: 'net-send', chatId: same, txn: 'txn-same', inner: msg('txn-same', 'an WhatsApp') });
  await until(() => wa.sent.some((x) => x.txn === 'txn-same'), 3000, 'Sendung an WhatsApp');
  assert.ok(ctx.logs.some((l) => l.includes('gibt es schon bei Bridge „main“')));
  // Neustart: dieselbe Zuordnung.
  await ctx.gw.stop();
  ctx.gw = new Gateway(ctx.opts);
  await ctx.gw.start();
  await until(() => ctx.gw.bridges.get('snapchat').connected, 4000, 'wieder verbunden');
  const ev2 = snap.incoming(same, s.ghostId, 'nach dem Neustart');
  await a.waitFor((p) => p.$type === 'net-ev' && p.eventId === ev2 && p.chatId === alias, 6000, 'gleiche ID nach Neustart');
});

test('Migration: Gateway mit einer Bridge läuft mit zwei Bridges weiter – ohne neues Koppeln, ohne Schnappschuss', async (t) => {
  const dir = tmp();
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const wa = new FakeBridge({ socketPath: path.join(dir, 'wa.sock') });
  await wa.listen();
  const snap = new FakeBridge({ socketPath: path.join(dir, 'snap.sock'), network: 'snapchat', displayName: 'Snapchat', login: 'snap-user-1' });
  await snap.listen();
  const devices = [];
  let gw = null;
  t.after(async () => {
    for (const d of devices) d.close();
    await gw?.stop();
    wa.close();
    snap.close();
    relay.close();
    fs.rmSync(dir, { recursive: true, force: true });
  });
  const dataDir = path.join(dir, 'gw');
  // 1) Wie bisher: eine Bridge (bridgeSocket), gekoppelt, Chats im Spiegel, alles bestätigt.
  gw = new Gateway({ dataDir, nodes: [`127.0.0.1:${port}`], bridgeSocket: wa.socketPath, name: 'Test-Bridge', wakeInsecure: true, log: () => {} });
  await gw.start();
  await until(() => gw.bridge.connected, 3000, 'Bridge-Link');
  const w = wa.setupDm();
  const ctx = { gw, port, devices };
  const a = await pairNet(ctx);
  await a.waitFor((p) => p.$type === 'net-chat' && p.chatId === w.chatId, 4000, 'Chat');
  await until(() => wa.outbox.length === 0, 3000, 'alles bestätigt');
  await gw.stop();
  gw = null;
  // So sah state.json vor den mehreren Bridges aus (link, bridge oben, keine Herkunft) – samt einer offenen Sendung.
  const file = path.join(dataDir, 'state.json');
  const st = JSON.parse(fs.readFileSync(file, 'utf8'));
  const old = { ...st, link: st.bridges.main.link, bridge: st.bridges.main.hello };
  for (const k of ['bridges', 'origin', 'aliases', 'version', 'legacyBridge']) delete old[k];
  old.outbox = { 'txn-alt': { chatId: w.chatId, content: { type: 'msg', text: 'aus der Warteschlange' }, device: a.key, at: Date.now(), tries: 0 } };
  fs.writeFileSync(file, JSON.stringify(old));
  const lastSeq = old.link.lastSeq;
  assert.ok(lastSeq > 0);
  const snapshots = wa.requests.filter((q) => q.t === 'snapshot').length;
  const hellos = wa.hellos.length;
  // 2) Neu: zwei Bridges, die bisherige ohne Namen vorn (wie in der Doku für messenger).
  const logs = [];
  gw = new Gateway({
    dataDir,
    nodes: [`127.0.0.1:${port}`],
    bridges: [{ name: 'main', socketPath: wa.socketPath }, { name: 'snapchat', socketPath: snap.socketPath }],
    name: 'Test-Bridge',
    wakeInsecure: true,
    log: (m) => logs.push(m),
  });
  ctx.gw = gw;
  await gw.start();
  await until(() => gw.bridges.get('main').connected && gw.bridges.get('snapchat').connected, 4000, 'beide Bridges');
  assert.ok(logs.some((l) => l.includes('Zustand der bisherigen Bridge übernommen als Bridge „main“')));
  // WhatsApp: gleiche Instanz und seq im hello → kein Schnappschuss; Snapchat ist neu und holt einen.
  assert.equal(wa.hellos.length, hellos + 1);
  assert.equal(wa.hellos.at(-1).instance, wa.instance);
  assert.equal(wa.hellos.at(-1).lastSeq, lastSeq);
  await until(() => snap.requests.some((q) => q.t === 'snapshot'), 3000, 'Schnappschuss von Snapchat');
  await wait(100);
  assert.equal(wa.requests.filter((q) => q.t === 'snapshot').length, snapshots, 'kein Schnappschuss von WhatsApp');
  // Die offene Sendung geht an WhatsApp, Besitzer und Geräte bleiben gekoppelt.
  await until(() => wa.sent.some((x) => x.txn === 'txn-alt'), 3000, 'Sendung aus dem Altzustand');
  assert.equal(gw.owner.account, a.key);
  const ev = wa.incoming(w.chatId, w.ghostId, 'nach der Umstellung');
  await a.waitFor((p) => p.$type === 'net-ev' && p.eventId === ev, 6000, 'Ereignis ohne neues Koppeln');
  await a.waitFor((p) => p.$type === 'net-hello' && p.networks.length === 2, 6000, 'NetHello mit Snapchat');
  const saved = JSON.parse(JSON.stringify(gw.state.data));
  assert.equal(saved.link, undefined);
  assert.equal(saved.bridge, undefined);
  assert.equal(saved.origin.chats[w.chatId], 'main');
  assert.ok(saved.bridges.main.link.lastSeq >= lastSeq);
  assert.equal(saved.bridges.main.link.instance, wa.instance);
});

test('Kompatibilitätsmodus mit zwei Bridges: [WA] und [Snapchat], Antwort geht an die Bridge des Chats', async (t) => {
  const ctx = await setup(t, { compat: true });
  const { wa, snap, gw } = ctx;
  const w = wa.setupDm();
  const s = snap.setupDm({ name: 'Sina', remoteId: 'snap-conv-1' });
  await until(() => gw.state.data.chats[w.chatId] && gw.state.data.chats[s.chatId], 3000, 'Chats');
  const keys = KeyPair.generate();
  const a = new SimDevice({ keys, name: 'Alt' });
  ctx.devices.push(a);
  await a.connectRelay(ctx.port, [gw.myKey]);
  a.connectTo(gw.myKey);
  await a.waitLink();
  const r = gw.startPairing();
  a.send(gw.myKey, { $type: 'msg', id: 'pair', sentAt: Date.now(), text: r.code });
  await a.waitFor((p) => p.$type === 'msg' && p.text.startsWith('✓ Gekoppelt'), 4000, 'Begrüßung');
  wa.incoming(w.chatId, w.ghostId, 'Hallo');
  const ev = snap.incoming(s.chatId, s.ghostId, 'Hi');
  await a.waitFor((p) => p.text === '[WA] Dominic: Hallo', 4000, 'WhatsApp als Text');
  await a.waitFor((p) => p.text === '[Snapchat] Sina: Hi', 4000, 'Snapchat als Text');
  a.send(gw.myKey, { $type: 'msg', id: 'reply-1', sentAt: Date.now(), text: 'Antwort', replyTo: ev });
  await until(() => snap.sent.some((x) => x.txn === 'reply-1'), 3000, 'Antwort an Snapchat');
  a.send(gw.myKey, { $type: 'msg', id: 'help', sentAt: Date.now(), text: '/hilfe' });
  assert.match((await a.waitFor((p) => p.text?.startsWith('Befehle der Bridge'))).payload.text, /\[WA\]\/\[Snapchat\]/);
  a.send(gw.myKey, { $type: 'msg', id: 'status', sentAt: Date.now(), text: '/status' });
  const status = (await a.waitFor((p) => p.text?.startsWith('Bridge „Test-Bridge“'))).payload.text;
  assert.match(status, /meshup-bridge v0\.1\.0-test für WhatsApp: verbunden/);
  assert.match(status, /für Snapchat: verbunden/);
});
