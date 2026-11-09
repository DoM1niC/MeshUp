'use strict';

/**
 * Einladungen in Spaces als Anfrage (Bridge-Link 1.27, spaceinvite.v1, docs/communities.md „Einladungen in Spaces“) durch das
 * Gateway mit simulierter Bridge (fake-bridge.js) und simuliertem App-Gerät (sim-device.js):
 *
 *  - Das Gateway nennt spaceinvite.v1 im hello (Nebenversion 27) und im NetHello, sobald die Bridge es kann.
 *  - Der net.chat einer Einladung kommt als NetChat mit invite {by, byName, at} – nur an Geräte mit
 *    Hello.FEATURE_COMMUNITY_INVITES (1024); ältere bekommen ihn weder live noch im Schnappschuss, gewöhnliche Chats schon.
 *  - community_invite_accept bzw. community_invite_decline gehen an die Bridge (Frist 60 s), net.chat.gone erledigt die
 *    Einladung; ohne das Feature antwortet das Gateway selbst mit unsupported.
 *  - Die Vektoren der Bridge (1.27) laufen 1:1 durch.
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
const translate = require('../src/gateway/translate');
const payload = require('../src/mesh/payload');
const { requiredFeature, requestTimeout } = require('../src/gateway/bridges');
const { FEATURE_COMMUNITY_INVITES } = require('../src/gateway/owner');
const { FakeBridge, SERVER } = require('./fake-bridge');
const { SimDevice, signedList, APP_FEATURES, NETWORKS } = require('./sim-device');

const wait = (ms) => new Promise((r) => setTimeout(r, ms));
const plain = (x) => JSON.parse(JSON.stringify(x));

async function until(cond, timeoutMs = 5000, what = 'Bedingung') {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (await cond()) return;
    await wait(20);
  }
  throw new Error(`${what} nicht erfüllt`);
}

const BOB = `@matrix_bob=3aexample.org:${SERVER}`;
let seq = 0;

async function setup(t, { feature = true, invites = true } = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gw-inv-${process.pid}-${seq++}-`));
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const bridge = new FakeBridge({ socketPath: path.join(dir, 'mx.sock') });
  bridge.features.push('member.v1', 'community.v1');
  bridge.caps = { ...bridge.caps, community: true };
  if (feature) {
    bridge.features.push('spaceinvite.v1');
    bridge.caps.spaceInvites = true;
  }
  await bridge.listen();
  const gw = new Gateway({ dataDir: path.join(dir, 'gw'), nodes: [`127.0.0.1:${port}`], name: 'Test-Bridge', compat: false, wakeInsecure: true, log: () => {}, bridgeSocket: bridge.socketPath });
  await gw.start();
  const B = gw.myKey;
  const aKeys = KeyPair.generate();
  const features = APP_FEATURES | NETWORKS | (invites ? FEATURE_COMMUNITY_INVITES : 0);
  const a = new SimDevice({ keys: aKeys, name: 'A', features, list: signedList(aKeys, 1, [{ keys: KeyPair.generate() }]), listVersion: 1 });
  t.after(async () => {
    a.close();
    await gw.stop();
    bridge.close();
    relay.close();
    fs.rmSync(dir, { recursive: true, force: true });
  });
  await until(() => gw.bridges.list.every((c) => c.connected), 4000, 'Bridge-Link');
  await a.connectRelay(port, [B]);
  a.connectTo(B);
  await a.waitLink();
  await until(() => gw.peers.hasSession(a.key), 3000, 'Sitzung');
  const secret = Buffer.from(gw.startPairing().bridge.match(/s=([A-Za-z0-9_-]+)/)[1], 'base64url');
  a.send(B, { $type: 'net-pair', secret, name: 'A' });
  await a.waitFor((p) => p.$type === 'net-result' && p.id === 'net-pair' && p.ok, 4000, 'Kopplung');
  const hello = (await a.waitFor((p) => p.$type === 'net-hello' && p.connected)).payload;
  const room = `!rust${crypto.randomBytes(4).toString('hex')}:example.org`;
  const invite = `invite:${bridge.login}|${room}`;
  const grp = `!grp${crypto.randomBytes(4).toString('hex')}:${SERVER}`;
  bridge.emitDurable('net.chat', {
    chatId: invite, network: 'whatsapp', login: bridge.login, remoteId: room, kind: 'space', name: 'Rust-Treff', topic: 'Rust in der Region',
    invite: { by: BOB, byName: 'Bob', at: 1762650000000 },
  });
  bridge.emitDurable('net.chat', { chatId: grp, network: 'whatsapp', login: bridge.login, kind: 'group', name: 'Familie', members: [{ id: bridge.owner, membership: 'join' }] });
  await until(() => gw.state.data.chats[invite] && gw.state.data.chats[grp], 3000, 'Chats im Spiegel');
  return { gw, B, a, bridge, hello, invite, room, grp };
}

const cmd = (ctx, id, name, args) => ctx.a.send(ctx.B, { $type: 'net-cmd', id, cmd: name, args: JSON.stringify(args) });
const resultOf = async (ctx, id) => (await ctx.a.waitFor((p) => p.$type === 'net-result' && p.id === id, 4000, `Antwort ${id}`)).payload;
const sentCmds = (b, name) => b.requests.filter((q) => q.t === 'net.cmd' && q.b.cmd === name).map((q) => plain(q.b.args));

test('spaceinvite.v1: im hello an die Bridge (1.27), im NetHello; die Einladung kommt als NetChat mit invite', async (t) => {
  const ctx = await setup(t);
  const hello = ctx.bridge.hellos.at(-1);
  assert.ok(hello.features.includes('spaceinvite.v1'), 'Gateway nennt spaceinvite.v1');
  assert.ok(hello.minor >= 27, 'Gateway spricht mindestens 1.27');
  assert.ok(ctx.hello.features.includes('spaceinvite.v1'), 'im NetHello');
  const inv = (await ctx.a.waitFor((p) => p.$type === 'net-chat' && p.chatId === ctx.invite, 4000, 'Einladung')).payload;
  assert.equal(inv.kind, 'space');
  assert.equal(inv.remoteId, ctx.room);
  assert.equal(inv.name, 'Rust-Treff');
  assert.deepEqual(plain(inv.invite), { by: BOB, byName: 'Bob', at: 1762650000000 });
  // Gewöhnliche Chats tragen kein invite.
  const grp = (await ctx.a.waitFor((p) => p.$type === 'net-chat' && p.chatId === ctx.grp, 4000, 'Gruppe')).payload;
  assert.equal(grp.invite ?? null, null);
});

test('Annehmen und Ablehnen gehen an die Bridge, net.chat.gone erledigt die Einladung', async (t) => {
  const ctx = await setup(t);
  await ctx.a.waitFor((p) => p.$type === 'net-chat' && p.chatId === ctx.invite, 4000, 'Einladung');
  ctx.bridge.commands = {
    community_invite_accept: () => ({}),
    community_invite_decline: () => ({ error: { code: 'not_found', message: 'Diese Einladung gibt es nicht mehr.', retryable: false } }),
  };
  cmd(ctx, 'a1', 'community_invite_accept', { chatId: ctx.invite });
  let r = await resultOf(ctx, 'a1');
  assert.equal(r.ok, true, JSON.stringify(r.error));
  cmd(ctx, 'd1', 'community_invite_decline', { chatId: ctx.invite });
  r = await resultOf(ctx, 'd1');
  assert.equal(r.error.code, 'not_found');
  assert.deepEqual(sentCmds(ctx.bridge, 'community_invite_accept'), [{ chatId: ctx.invite }]);
  assert.deepEqual(sentCmds(ctx.bridge, 'community_invite_decline'), [{ chatId: ctx.invite }]);
  ctx.bridge.emitDurable('net.chat.gone', { chatId: ctx.invite, reason: 'invite_accepted' });
  const gone = (await ctx.a.waitFor((p) => p.$type === 'net-chat-gone' && p.chatId === ctx.invite, 4000, 'erledigt')).payload;
  assert.equal(gone.reason, 'invite_accepted');
  await until(() => !ctx.gw.state.data.chats[ctx.invite], 3000, 'aus dem Spiegel');
});

test('Gerät ohne FEATURE_COMMUNITY_INVITES: keine Einladung (weder live noch im Schnappschuss), gewöhnliche Chats schon', async (t) => {
  const ctx = await setup(t, { invites: false });
  await ctx.a.waitFor((p) => p.$type === 'net-chat' && p.chatId === ctx.grp, 4000, 'Gruppe');
  await wait(200);
  assert.ok(!ctx.a.inbox.some((i) => i.payload?.$type === 'net-chat' && i.payload.chatId === ctx.invite), 'keine Einladung an ein älteres Gerät');
  // Schnappschuss.
  ctx.gw.sendSnapshot(ctx.a.key);
  await wait(300);
  assert.ok(!ctx.a.inbox.some((i) => i.payload?.$type === 'net-chat' && i.payload.chatId === ctx.invite), 'auch nicht im Schnappschuss');
});

test('Bridge ohne spaceinvite.v1: Annehmen und Ablehnen beantwortet das Gateway', async (t) => {
  const ctx = await setup(t, { feature: false });
  assert.ok(!ctx.hello.features.includes('spaceinvite.v1'), 'nicht im NetHello');
  cmd(ctx, 'o1', 'community_invite_accept', { chatId: ctx.invite });
  cmd(ctx, 'o2', 'community_invite_decline', { chatId: ctx.invite });
  for (const id of ['o1', 'o2']) {
    const r = await resultOf(ctx, id);
    assert.equal(r.ok, false, id);
    assert.equal(r.error.code, 'unsupported', id);
    assert.match(r.error.message, /spaceinvite\.v1/, id);
  }
  await wait(100);
  assert.ok(!ctx.bridge.requests.some((q) => q.t === 'net.cmd'), 'nichts an die Bridge');
});

test('Feature, Frist und Übersetzung', () => {
  assert.equal(requiredFeature('net.cmd', { cmd: 'community_invite_accept', args: {} }), 'spaceinvite.v1');
  assert.equal(requiredFeature('net.cmd', { cmd: 'community_invite_decline', args: {} }), 'spaceinvite.v1');
  assert.equal(requestTimeout('net.cmd', { cmd: 'community_invite_accept', args: {} }), 60000);
  assert.equal(FEATURE_COMMUNITY_INVITES, 1024);
  assert.equal(translate.netChat({ chatId: 'x', kind: 'group', invite: { by: BOB } }).invite, null, 'nur an space');
  assert.deepEqual(translate.netChat({ chatId: 'x', kind: 'space', invite: { at: -5, byName: '  ' } }).invite, { by: null, byName: null, at: 0 });
  assert.equal(translate.netChat({ chatId: 'x', kind: 'space' }).invite, null);
});

/** Vektoren der Bridge (Bridge-Link 1.27, test/vectors/bridge-link.json). */
const BRIDGE = require('./vectors/bridge-link.json').filter((v) => /^1\.27 spaceinvite/.test(v.comment));

test('Vektoren der Bridge: hello, Einladung, Befehle, Ergebnisse und gone', () => {
  assert.ok(BRIDGE.length >= 7);
  const hello = BRIDGE.find((v) => v.name === 'hello-bridge-spaceinvite').decoded.b;
  assert.ok(hello.features.includes('spaceinvite.v1'));
  assert.equal(hello.bridge.networks[0].caps.spaceInvites, true);
  const chat = BRIDGE.find((v) => v.type === 'net.chat').decoded.b;
  const nc = translate.netChat(chat);
  assert.equal(nc.kind, 'space');
  assert.deepEqual(nc.invite, { by: chat.invite.by, byName: chat.invite.byName, at: chat.invite.at });
  const back = payload.decodePayload(payload.encodePayload(nc));
  assert.deepEqual(plain(back.invite), { by: chat.invite.by, byName: chat.invite.byName, at: chat.invite.at }, 'Rundreise');
  // Ein gewöhnlicher Chat bleibt ohne invite (dieselben Bytes wie bisher).
  const old = translate.netChat({ ...chat, chatId: '!x:y', invite: undefined });
  assert.equal(payload.decodePayload(payload.encodePayload(old)).invite ?? null, null);
  for (const c of BRIDGE.filter((v) => v.type === 'net.cmd').map((v) => v.decoded.b)) assert.equal(requiredFeature('net.cmd', c), 'spaceinvite.v1');
  const gone = BRIDGE.filter((v) => v.type === 'net.chat.gone').map((v) => v.decoded.b.reason);
  assert.deepEqual(gone, ['invite_accepted', 'invite_withdrawn']);
});
