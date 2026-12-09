'use strict';

/**
 * Blockieren und Nutzersuche im Netz (Bridge-Link 1.21, block.v1 und search.v1) durch das Gateway mit simulierter Bridge
 * (fake-bridge.js) und simuliertem App-Gerät (sim-device.js). Geschrieben gegen die Formen im Vertrag
 * (link-1.21/vertrag.md §1, §2):
 *
 *  - Das Gateway nennt block.v1 und search.v1 im hello (Nebenversion 21) und im NetHello an die Geräte, sobald die Bridge
 *    sie nennt; die Netz-Fähigkeiten block, blockSpam und search kommen unverändert in NetNetwork.caps an.
 *  - net.chat eines Einzelchats mit blocked: true wird NetChat.blocked; ohne das Feld false – und dann bytegleich wie vorher.
 *  - NetCommand „block“ geht mit {chatId, block, reportSpam?} unverändert an die Bridge des Chats, {chatId, blocked} zurück,
 *    danach der neue Stand als NetChat. Fehler (unsupported mit deutscher Meldung, not_logged_in wiederholbar) kommen mit
 *    Code und Text beim Gerät an.
 *  - NetCommand „search_users“ geht mit {network, query} an die Bridge des Netzes (bei zwei Bridges die richtige), die
 *    Treffer {results[]} kommen unverändert zurück; bad_request (zu kurze Suche) ebenso.
 *  - Ohne block.v1 bzw. search.v1 bei der Bridge antwortet das Gateway selbst mit unsupported.
 *  - Beide Befehle dürfen bis 60 s dauern (requestTimeout).
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const crypto = require('node:crypto');
const { KeyPair } = require('../src/noise');
const { Relay } = require('../src/relay');
const { Gateway } = require('../src/gateway/gateway');
const { requestTimeout, requiredFeature } = require('../src/gateway/bridges');
const translate = require('../src/gateway/translate');
const payload = require('../src/mesh/payload');
const { FakeBridge, SERVER } = require('./fake-bridge');
const { SimDevice, signedList, APP_FEATURES, NETWORKS } = require('./sim-device');

const wait = (ms) => new Promise((r) => setTimeout(r, ms));
/** CBOR der Bridge liest Maps ohne Prototyp – für deepEqual als gewöhnliche Objekte. */
const plain = (x) => JSON.parse(JSON.stringify(x));

async function until(cond, timeoutMs = 5000, what = 'Bedingung') {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (await cond()) return;
    await wait(20);
  }
  throw new Error(`${what} nicht erfüllt`);
}

const ANNA = `@whatsapp_lid-111:${SERVER}`;
const TG_EVA = `@telegram_4711:${SERVER}`;
const TG_FINN = `@telegram_4712:${SERVER}`;

let seq = 0;

async function startGateway(t, bridges, opts) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gw-bs-${process.pid}-${seq++}-`));
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
  const port = await relay.listen(0, '127.0.0.1');
  for (const b of bridges) {
    b.socketPath = path.join(dir, `${b.network}.sock`);
    await b.listen();
  }
  const gw = new Gateway({ dataDir: path.join(dir, 'gw'), nodes: [`127.0.0.1:${port}`], name: 'Test-Bridge', compat: false, wakeInsecure: true, log: () => {}, ...opts(bridges) });
  await gw.start();
  const B = gw.myKey;
  const aKeys = KeyPair.generate();
  const a = new SimDevice({ keys: aKeys, name: 'A', features: APP_FEATURES | NETWORKS, list: signedList(aKeys, 1, [{ keys: KeyPair.generate() }]), listVersion: 1 });
  t.after(async () => {
    a.close();
    await gw.stop();
    for (const b of bridges) b.close();
    relay.close();
    fs.rmSync(dir, { recursive: true, force: true });
  });
  await until(() => gw.bridges.list.every((c) => c.connected), 4000, 'Bridge-Links');
  await a.connectRelay(port, [B]);
  a.connectTo(B);
  await a.waitLink();
  await until(() => gw.peers.hasSession(a.key), 3000, 'Sitzung');
  const secret = Buffer.from(gw.startPairing().bridge.match(/s=([A-Za-z0-9_-]+)/)[1], 'base64url');
  a.send(B, { $type: 'net-pair', secret, name: 'A' });
  await a.waitFor((p) => p.$type === 'net-result' && p.id === 'net-pair' && p.ok, 4000, 'Kopplung');
  return { gw, B, a };
}

/** RoomFeatures eines WhatsApp-Einzelchats (Ausschnitt) – ohne no_unblock. */
const DM_CAPS = { reply: 2, reaction: 2 };

/** Gateway mit einer WhatsApp-Bridge (mit bzw. ohne die Features), Konto A gekoppelt, ein Einzelchat mit Anna. */
async function setup(t, { features = true } = {}) {
  const bridge = new FakeBridge({ socketPath: '' });
  if (features) bridge.features.push('block.v1', 'search.v1');
  // WhatsApp: blockieren ja, melden nein (lehnt report_spam ab), keine Suche über die Kontaktliste hinaus.
  bridge.caps = { ffmpeg: false, block: true };
  const ctx = await startGateway(t, [bridge], ([b]) => ({ bridgeSocket: b.socketPath }));
  const hello = (await ctx.a.waitFor((p) => p.$type === 'net-hello' && p.connected)).payload;
  const chatId = `!dm${crypto.randomBytes(4).toString('hex')}:${SERVER}`;
  bridge.emitDurable('net.chat', { chatId, network: 'whatsapp', kind: 'dm', login: bridge.login, name: 'Anna', dmWith: ANNA, caps: DM_CAPS, members: [{ id: bridge.owner }, { id: ANNA, name: 'Anna' }] });
  await until(() => ctx.gw.state.data.chats[chatId], 3000, 'Chat im Spiegel');
  await ctx.a.waitFor((p) => p.$type === 'net-chat' && p.chatId === chatId, 4000, 'NetChat');
  return { ...ctx, bridge, chatId, hello };
}

const cmd = (ctx, id, name, args) => ctx.a.send(ctx.B, { $type: 'net-cmd', id, cmd: name, args: JSON.stringify(args) });
const resultOf = async (ctx, id) => (await ctx.a.waitFor((p) => p.$type === 'net-result' && p.id === id, 4000, `Antwort ${id}`)).payload;

test('block.v1 und search.v1: im hello an die Bridge (1.21), im NetHello an die Geräte, Netz-Fähigkeiten unverändert', async (t) => {
  const ctx = await setup(t);
  const hello = ctx.bridge.hellos.at(-1);
  assert.ok(hello.features.includes('block.v1'), 'Gateway nennt block.v1');
  assert.ok(hello.features.includes('search.v1'), 'Gateway nennt search.v1');
  assert.ok(hello.minor >= 21, 'Gateway spricht mindestens 1.21');
  assert.ok(ctx.hello.features.includes('block.v1'), 'block.v1 im NetHello');
  assert.ok(ctx.hello.features.includes('search.v1'), 'search.v1 im NetHello');
  const caps = JSON.parse(ctx.hello.networks.find((n) => n.id === 'whatsapp').caps);
  assert.equal(caps.block, true);
  assert.equal(caps.blockSpam, undefined, 'WhatsApp meldet nicht');
  assert.equal(caps.search, undefined, 'WhatsApp sucht nur in der Kontaktliste');
});

test('Bridge ohne die Features: nicht im NetHello, das Gateway antwortet selbst mit unsupported', async (t) => {
  const ctx = await setup(t, { features: false });
  assert.ok(!ctx.hello.features.includes('block.v1'));
  assert.ok(!ctx.hello.features.includes('search.v1'));
  cmd(ctx, 'old-block', 'block', { chatId: ctx.chatId, block: true });
  const r = await resultOf(ctx, 'old-block');
  assert.equal(r.ok, false);
  assert.equal(r.error.code, 'unsupported');
  assert.match(r.error.message, /block\.v1/);
  cmd(ctx, 'old-search', 'search_users', { network: 'whatsapp', query: 'Anna' });
  const s = await resultOf(ctx, 'old-search');
  assert.equal(s.error.code, 'unsupported');
  assert.match(s.error.message, /search\.v1/);
  await wait(100);
  assert.ok(!ctx.bridge.requests.some((q) => q.t === 'net.cmd' && ['block', 'search_users'].includes(q.b.cmd)), 'nichts an die Bridge');
});

test('net.chat mit blocked: NetChat.blocked – ohne das Feld false und bytegleich wie vorher', () => {
  const base = { chatId: '!dm:x', network: 'whatsapp', kind: 'dm', dmWith: ANNA, members: [] };
  assert.equal(translate.netChat({ ...base, blocked: true }).blocked, true);
  for (const v of [undefined, null, false, 'ja', 1]) assert.equal(translate.netChat({ ...base, blocked: v }).blocked, false, String(v));
  const without = payload.encodePayload(translate.netChat(base));
  const { blocked, ...rest } = translate.netChat(base);
  assert.equal(blocked, false);
  assert.deepEqual(without, payload.encodePayload(rest));
  assert.equal(payload.decodePayload(payload.encodePayload(translate.netChat({ ...base, blocked: true }))).blocked, true);
  // Ältere Payloads ohne das Feld lesen sich als „nicht blockiert“.
  assert.equal(payload.decodePayload(without).blocked, false);
});

test('Blockieren: Befehl unverändert an die Bridge, {chatId, blocked} zurück, neuer Stand als NetChat.blocked', async (t) => {
  const ctx = await setup(t);
  const { bridge, chatId } = ctx;
  const got = [];
  bridge.commands = {
    block: (args) => {
      got.push(plain(args));
      // Wie die Bridge: erst die Antwort, der neue Stand kommt mit net.chat.
      setTimeout(() => {
        bridge.emitDurable('net.chat', {
          chatId,
          network: 'whatsapp',
          kind: 'dm',
          login: bridge.login,
          name: 'Anna',
          dmWith: ANNA,
          caps: DM_CAPS,
          members: [{ id: bridge.owner }, { id: ANNA, name: 'Anna' }],
          ...(args.block ? { blocked: true } : {}),
        });
      }, 30);
      return { chatId: args.chatId, blocked: !!args.block };
    },
  };
  cmd(ctx, 'block-1', 'block', { chatId, block: true });
  const r = await resultOf(ctx, 'block-1');
  assert.equal(r.ok, true);
  assert.deepEqual(JSON.parse(r.data), { chatId, blocked: true });
  assert.deepEqual(got, [{ chatId, block: true }]);
  const blocked = (await ctx.a.waitFor((p) => p.$type === 'net-chat' && p.chatId === chatId && p.blocked, 4000, 'blockiert')).payload;
  assert.equal(blocked.kind, 'dm');
  // Entsperren: der Stand ohne blocked.
  cmd(ctx, 'unblock-1', 'block', { chatId, block: false });
  const u = await resultOf(ctx, 'unblock-1');
  assert.deepEqual(JSON.parse(u.data), { chatId, blocked: false });
  await ctx.a.waitFor((p) => p.$type === 'net-chat' && p.chatId === chatId && !p.blocked, 4000, 'entsperrt');
  // „Auch melden“ geht mit, wenn die App es schickt.
  cmd(ctx, 'block-spam', 'block', { chatId, block: true, reportSpam: true });
  assert.equal((await resultOf(ctx, 'block-spam')).ok, true);
  assert.deepEqual(got.at(-1), { chatId, block: true, reportSpam: true });
});

test('Blockieren: Fehler der Bridge kommen mit Code, deutscher Meldung und „wiederholbar“ beim Gerät an', async (t) => {
  const ctx = await setup(t);
  const { bridge, chatId } = ctx;
  bridge.commands = {
    block: (args) => {
      if (args.reportSpam) return { error: { code: 'unsupported', message: 'WhatsApp nimmt keine Spam-Meldung über die Bridge an – nicht blockiert', retryable: false } };
      if (args.chatId !== chatId) return { error: { code: 'not_found', message: 'Chat nicht gefunden', retryable: false } };
      return { error: { code: 'not_logged_in', message: 'Bei WhatsApp nicht angemeldet', retryable: true } };
    },
  };
  cmd(ctx, 'spam', 'block', { chatId, block: true, reportSpam: true });
  const spam = await resultOf(ctx, 'spam');
  assert.equal(spam.ok, false);
  assert.equal(spam.error.code, 'unsupported');
  // Wörtlich, ohne „unsupported: “ davor – die App zeigt sie so an.
  assert.equal(spam.error.message, 'WhatsApp nimmt keine Spam-Meldung über die Bridge an – nicht blockiert');
  cmd(ctx, 'logged-out', 'block', { chatId, block: true });
  const out = await resultOf(ctx, 'logged-out');
  assert.equal(out.error.code, 'not_logged_in');
  assert.equal(out.error.retryable, true);
  // Unbekannter Chat (mit einer Bridge geht er trotzdem an sie): ihr not_found.
  cmd(ctx, 'gone', 'block', { chatId: `!nix:${SERVER}`, block: true });
  assert.equal((await resultOf(ctx, 'gone')).error.code, 'not_found');
});

test('Nutzersuche: search_users an die Bridge, Treffer unverändert zurück, zu kurze Suche als bad_request', async (t) => {
  const ctx = await setup(t);
  const { bridge, chatId } = ctx;
  const results = [
    { ghostId: ANNA, remoteId: '111@lid', name: 'Anna', identifiers: ['tel:+491701111111'], chatId },
    { ghostId: `@whatsapp_lid-333:${SERVER}`, remoteId: '333@lid', name: 'Annabell', identifiers: [], avatar: `mxc://${SERVER}/annabell`, isBot: false },
  ];
  bridge.commands = {
    search_users: (args) => (String(args.query || '').trim().length < 2 ? { error: { code: 'bad_request', message: 'Suche zu kurz', retryable: false } } : { results }),
  };
  cmd(ctx, 'search-1', 'search_users', { network: 'whatsapp', query: 'Ann' });
  const r = await resultOf(ctx, 'search-1');
  assert.equal(r.ok, true);
  assert.deepEqual(JSON.parse(r.data), { results });
  const sent = bridge.requests.filter((q) => q.t === 'net.cmd' && q.b.cmd === 'search_users').map((q) => plain(q.b.args));
  assert.deepEqual(sent, [{ network: 'whatsapp', query: 'Ann' }]);
  cmd(ctx, 'search-short', 'search_users', { network: 'whatsapp', query: 'A' });
  const short = await resultOf(ctx, 'search-short');
  assert.equal(short.ok, false);
  assert.equal(short.error.code, 'bad_request');
});

test('Zwei Bridges: search_users nach dem Netz, block nach der Chat-ID an die zuständige', async (t) => {
  const wa = new FakeBridge({ socketPath: '' });
  wa.features.push('block.v1', 'search.v1');
  wa.caps = { block: true };
  const tg = new FakeBridge({ socketPath: '', network: 'telegram', displayName: 'Telegram', login: 'tg-login-1', loginFlows: [{ id: 'phone', name: 'Telefonnummer' }], version: 'v0.1.0-telegram' });
  tg.features.push('block.v1', 'search.v1');
  tg.caps = { block: true, blockSpam: true, search: true };
  const ctx = await startGateway(t, [wa, tg], ([w, g]) => ({
    bridges: [
      { name: 'main', socketPath: w.socketPath, token: 'wa' },
      { name: 'telegram', socketPath: g.socketPath, token: 'tg' },
    ],
  }));
  const hello = (await ctx.a.waitFor((p) => p.$type === 'net-hello' && p.connected && p.networks.length === 2, 4000, 'NetHello mit zwei Netzen')).payload;
  assert.deepEqual(JSON.parse(hello.networks.find((n) => n.id === 'telegram').caps), { block: true, blockSpam: true, search: true });
  const tgChat = `!tgdm${crypto.randomBytes(4).toString('hex')}:${SERVER}`;
  tg.emitDurable('net.chat', { chatId: tgChat, network: 'telegram', kind: 'dm', login: tg.login, name: 'Eva', dmWith: TG_EVA, blocked: true, members: [{ id: tg.owner }, { id: TG_EVA, name: 'Eva' }] });
  const chat = (await ctx.a.waitFor((p) => p.$type === 'net-chat' && p.chatId === tgChat, 4000, 'Telegram-Chat')).payload;
  assert.equal(chat.blocked, true);
  tg.commands = {
    search_users: () => ({ results: [{ ghostId: TG_EVA, remoteId: '4711', name: 'Eva', identifiers: ['telegram:eva'], chatId: tgChat }, { ghostId: TG_FINN, remoteId: '4712', name: 'Finn', identifiers: ['telegram:finn'], isBot: true }] }),
    block: (args) => ({ chatId: args.chatId, blocked: !!args.block }),
  };
  wa.commands = { search_users: () => ({ results: [] }) };
  cmd(ctx, 'tg-search', 'search_users', { network: 'telegram', query: 'ev' });
  const r = await resultOf(ctx, 'tg-search');
  assert.equal(r.ok, true);
  const data = JSON.parse(r.data);
  assert.deepEqual(data.results.map((x) => [x.ghostId, x.name, x.chatId ?? null, !!x.isBot]), [[TG_EVA, 'Eva', tgChat, false], [TG_FINN, 'Finn', null, true]]);
  cmd(ctx, 'tg-unblock', 'block', { chatId: tgChat, block: false });
  assert.deepEqual(JSON.parse((await resultOf(ctx, 'tg-unblock')).data), { chatId: tgChat, blocked: false });
  const sent = (b, name) => b.requests.filter((q) => q.t === 'net.cmd' && q.b.cmd === name).map((q) => plain(q.b.args));
  assert.deepEqual(sent(tg, 'search_users'), [{ network: 'telegram', query: 'ev' }]);
  assert.deepEqual(sent(tg, 'block'), [{ chatId: tgChat, block: false }]);
  assert.deepEqual(sent(wa, 'search_users'), []);
  assert.deepEqual(sent(wa, 'block'), []);
  // Fremdes Netz: keine Bridge zuständig.
  cmd(ctx, 'nowhere', 'search_users', { network: 'discord', query: 'abc' });
  assert.equal((await resultOf(ctx, 'nowhere')).error.code, 'bad_request');
});

test('Frist: block und search_users dürfen 60 s dauern, die übrigen Befehle wie bisher', () => {
  assert.equal(requestTimeout('net.cmd', { cmd: 'block' }), 60000);
  assert.equal(requestTimeout('net.cmd', { cmd: 'search_users' }), 60000);
  assert.equal(requestTimeout('net.cmd', { cmd: 'member' }), null);
  assert.equal(requestTimeout('net.send', { cmd: 'block' }), null);
  assert.equal(requiredFeature('net.cmd', { cmd: 'block' }), 'block.v1');
  assert.equal(requiredFeature('net.cmd', { cmd: 'search_users' }), 'search.v1');
});

test('Frist: das Gateway gibt dem Link 60 s für block (nicht 30 s)', async (t) => {
  const ctx = await setup(t);
  const conn = ctx.gw.bridges.primary;
  const seen = [];
  const orig = conn.link.request.bind(conn.link);
  conn.link.request = (tt, body, opts) => {
    seen.push([tt, body?.cmd, opts?.timeoutMs ?? null]);
    return orig(tt, body, opts);
  };
  ctx.bridge.commands = { block: (args) => ({ chatId: args.chatId, blocked: true }), search_users: () => ({ results: [] }), mute: () => ({}) };
  cmd(ctx, 'b', 'block', { chatId: ctx.chatId, block: true });
  await resultOf(ctx, 'b');
  cmd(ctx, 's', 'search_users', { network: 'whatsapp', query: 'xy' });
  await resultOf(ctx, 's');
  cmd(ctx, 'm', 'mute', { chatId: ctx.chatId, mutedUntil: -1 });
  await resultOf(ctx, 'm');
  assert.deepEqual(seen.filter((x) => x[0] === 'net.cmd'), [['net.cmd', 'block', 60000], ['net.cmd', 'search_users', 60000], ['net.cmd', 'mute', null]]);
});
