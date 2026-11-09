'use strict';

/**
 * Mitglieder einer Community (Bridge-Link 1.26, communitymembers.v1, docs/communities.md „Mitglieder sehen und einladen“)
 * durch das Gateway mit simulierter Bridge (fake-bridge.js) und simuliertem App-Gerät (sim-device.js):
 *
 *  - Das Gateway nennt communitymembers.v1 im hello (Nebenversion 26) und im NetHello, sobald die Bridge es kann.
 *  - NetChat des space: members (mit role moderator) und memberCount kommen 1:1 an.
 *  - community_invite_link und member invite am space gehen an die Bridge; ohne das Feature antwortet das Gateway selbst mit
 *    unsupported (nichts geht an die Bridge) – member invite an einer Gruppe bleibt bei member.v1.
 *  - Die Vektoren der Bridge (1.26) laufen 1:1 durch.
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
const { requiredFeature, chatFeature, requestTimeout } = require('../src/gateway/bridges');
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

const ANNA = `@whatsapp_lid-111:${SERVER}`;
const NEW = `@whatsapp_4915112345678:${SERVER}`;
let seq = 0;

async function setup(t, { feature = true } = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gw-cmm-${process.pid}-${seq++}-`));
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const bridge = new FakeBridge({ socketPath: path.join(dir, 'wa.sock') });
  bridge.features.push('member.v1', 'community.v1');
  bridge.caps = { ...bridge.caps, community: true };
  if (feature) {
    bridge.features.push('communitymembers.v1');
    bridge.caps.communityMembers = true;
  }
  await bridge.listen();
  const gw = new Gateway({ dataDir: path.join(dir, 'gw'), nodes: [`127.0.0.1:${port}`], name: 'Test-Bridge', compat: false, wakeInsecure: true, log: () => {}, bridgeSocket: bridge.socketPath });
  await gw.start();
  const B = gw.myKey;
  const aKeys = KeyPair.generate();
  const a = new SimDevice({ keys: aKeys, name: 'A', features: APP_FEATURES | NETWORKS, list: signedList(aKeys, 1, [{ keys: KeyPair.generate() }]), listVersion: 1 });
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
  const space = `!space${crypto.randomBytes(4).toString('hex')}:${SERVER}`;
  const grp = `!grp${crypto.randomBytes(4).toString('hex')}:${SERVER}`;
  const owner = { id: bridge.owner, membership: 'join', role: 'admin' };
  bridge.emitDurable('net.chat', {
    chatId: space, network: 'whatsapp', login: bridge.login, kind: 'space', name: 'Sportverein', selfAdmin: true, memberCount: 214,
    members: [owner, { id: ANNA, name: 'Anna', membership: 'join', role: 'moderator' }, { id: NEW, name: 'Neu', membership: 'invite', role: 'member' }],
  });
  bridge.emitDurable('net.chat', { chatId: grp, network: 'whatsapp', login: bridge.login, kind: 'group', name: 'Familie', members: [owner] });
  await until(() => gw.state.data.chats[space] && gw.state.data.chats[grp], 3000, 'Chats im Spiegel');
  return { gw, B, a, bridge, hello, space, grp };
}

const cmd = (ctx, id, name, args) => ctx.a.send(ctx.B, { $type: 'net-cmd', id, cmd: name, args: JSON.stringify(args) });
const resultOf = async (ctx, id) => (await ctx.a.waitFor((p) => p.$type === 'net-result' && p.id === id, 4000, `Antwort ${id}`)).payload;
const sentCmds = (b, name) => b.requests.filter((q) => q.t === 'net.cmd' && q.b.cmd === name).map((q) => plain(q.b.args));

test('communitymembers.v1: im hello an die Bridge (1.26), im NetHello und caps.communityMembers; NetChat des space 1:1', async (t) => {
  const ctx = await setup(t);
  const hello = ctx.bridge.hellos.at(-1);
  assert.ok(hello.features.includes('communitymembers.v1'), 'Gateway nennt communitymembers.v1');
  assert.ok(hello.minor >= 26, 'Gateway spricht mindestens 1.26');
  assert.ok(ctx.hello.features.includes('communitymembers.v1'), 'im NetHello');
  assert.equal(JSON.parse(ctx.hello.networks.find((n) => n.id === 'whatsapp').caps).communityMembers, true);
  const space = (await ctx.a.waitFor((p) => p.$type === 'net-chat' && p.chatId === ctx.space, 4000, 'Community')).payload;
  assert.equal(space.kind, 'space');
  assert.equal(space.memberCount, 214);
  assert.deepEqual(space.members.map((m) => [m.id, m.membership, m.role]), [[ctx.bridge.owner, 'join', 'admin'], [ANNA, 'join', 'moderator'], [NEW, 'invite', 'member']]);
});

test('Einladen am space und Einladungslink gehen an die Bridge, Antworten und Fehler zurück', async (t) => {
  const ctx = await setup(t);
  ctx.bridge.commands = {
    member: (args) => (args.member === NEW ? { chatId: args.chatId } : { error: { code: 'not_admin', message: 'Nur Admins der Community dürfen Mitglieder hinzufügen.', retryable: false } }),
    community_invite_link: (args) => (args.reset ? { link: 'https://chat.whatsapp.com/Neu123', resettable: true } : { link: 'https://chat.whatsapp.com/AbCdEf', resettable: true }),
  };
  cmd(ctx, 'm1', 'member', { chatId: ctx.space, member: NEW, action: 'invite' });
  let r = await resultOf(ctx, 'm1');
  assert.equal(r.ok, true, JSON.stringify(r.error));
  assert.deepEqual(JSON.parse(r.data), { chatId: ctx.space });
  cmd(ctx, 'm2', 'member', { chatId: ctx.space, member: ANNA, action: 'invite' });
  r = await resultOf(ctx, 'm2');
  assert.equal(r.error.code, 'not_admin');
  assert.equal(r.error.message, 'Nur Admins der Community dürfen Mitglieder hinzufügen.');
  cmd(ctx, 'l1', 'community_invite_link', { chatId: ctx.space });
  r = await resultOf(ctx, 'l1');
  assert.deepEqual(JSON.parse(r.data), { link: 'https://chat.whatsapp.com/AbCdEf', resettable: true });
  cmd(ctx, 'l2', 'community_invite_link', { chatId: ctx.space, reset: true });
  assert.equal(JSON.parse((await resultOf(ctx, 'l2')).data).link, 'https://chat.whatsapp.com/Neu123');
  assert.deepEqual(sentCmds(ctx.bridge, 'member'), [{ chatId: ctx.space, member: NEW, action: 'invite' }, { chatId: ctx.space, member: ANNA, action: 'invite' }]);
  assert.deepEqual(sentCmds(ctx.bridge, 'community_invite_link'), [{ chatId: ctx.space }, { chatId: ctx.space, reset: true }]);
});

test('Bridge ohne communitymembers.v1: invite am space und community_invite_link beantwortet das Gateway, invite an Gruppen bleibt', async (t) => {
  const ctx = await setup(t, { feature: false });
  assert.ok(!ctx.hello.features.includes('communitymembers.v1'), 'nicht im NetHello');
  ctx.bridge.commands = { member: (args) => ({ chatId: args.chatId }) };
  cmd(ctx, 'o1', 'member', { chatId: ctx.space, member: NEW, action: 'invite' });
  cmd(ctx, 'o2', 'community_invite_link', { chatId: ctx.space });
  for (const id of ['o1', 'o2']) {
    const r = await resultOf(ctx, id);
    assert.equal(r.ok, false, id);
    assert.equal(r.error.code, 'unsupported', id);
    assert.match(r.error.message, /communitymembers\.v1/, id);
  }
  await wait(100);
  assert.ok(!ctx.bridge.requests.some((q) => q.t === 'net.cmd'), 'nichts an die Bridge');
  cmd(ctx, 'o3', 'member', { chatId: ctx.grp, member: NEW, action: 'invite' });
  assert.equal((await resultOf(ctx, 'o3')).ok, true);
  cmd(ctx, 'o4', 'member', { chatId: ctx.space, member: ANNA, action: 'promote' });
  assert.equal((await resultOf(ctx, 'o4')).ok, true, 'promote am space bleibt bei community.v1');
});

test('Feature und Frist', () => {
  assert.equal(requiredFeature('net.cmd', { cmd: 'community_invite_link', args: {} }), 'communitymembers.v1');
  assert.equal(requestTimeout('net.cmd', { cmd: 'community_invite_link', args: {} }), 60000);
  const kinds = { '!s:x': 'space', '!g:x': 'group' };
  const kindOf = (id) => kinds[id] || null;
  assert.equal(chatFeature('net.cmd', { cmd: 'member', args: { chatId: '!s:x', action: 'invite' } }, kindOf), 'communitymembers.v1');
  assert.equal(chatFeature('net.cmd', { cmd: 'member', args: { chatId: '!g:x', action: 'invite' } }, kindOf), null);
  assert.equal(chatFeature('net.cmd', { cmd: 'member', args: { chatId: '!s:x', action: 'kick' } }, kindOf), null);
  assert.equal(chatFeature('net.cmd', { cmd: 'member', args: { chatId: '!unbekannt:x', action: 'invite' } }, kindOf), null);
  assert.equal(chatFeature('net.send', { chatId: '!s:x' }, kindOf), null);
  assert.equal(chatFeature('net.cmd', { cmd: 'member', args: { chatId: '!s:x', action: 'invite' } }), null);
});

/** Vektoren der Bridge (Bridge-Link 1.26, test/vectors/bridge-link.json). */
const BRIDGE = require('./vectors/bridge-link.json').filter((v) => /^1\.26 communitymembers/.test(v.comment));

test('Vektoren der Bridge: hello, space mit Mitgliedern und Rollen, Befehle und Antworten', () => {
  assert.ok(BRIDGE.length >= 10);
  const hello = BRIDGE.find((v) => v.name === 'hello-bridge-communitymembers').decoded.b;
  assert.ok(hello.features.includes('communitymembers.v1'));
  assert.equal(hello.bridge.networks[0].caps.communityMembers, true);
  for (const v of BRIDGE.filter((x) => x.type === 'net.chat')) {
    const b = v.decoded.b;
    const nc = translate.netChat(b);
    assert.equal(nc.kind, 'space', v.name);
    assert.equal(nc.memberCount, b.memberCount, v.name);
    assert.deepEqual(nc.members.map((m) => [m.id, m.membership, m.role]), b.members.map((m) => [m.id, m.membership, m.role]), v.name);
    const back = payload.decodePayload(payload.encodePayload(nc));
    assert.equal(back.memberCount, b.memberCount, `${v.name} Rundreise`);
    assert.deepEqual(back.members.map((m) => m.role), b.members.map((m) => m.role), `${v.name} Rollen`);
  }
  assert.ok(BRIDGE.some((v) => v.type === 'net.chat' && v.decoded.b.members.some((m) => m.role === 'moderator')), 'moderator');
  const cmds = BRIDGE.filter((v) => v.type === 'net.cmd').map((v) => v.decoded.b);
  assert.ok(cmds.some((c) => c.cmd === 'member' && c.args.action === 'invite'));
  for (const c of cmds.filter((x) => x.cmd === 'community_invite_link')) assert.equal(requiredFeature('net.cmd', c), 'communitymembers.v1');
  const links = BRIDGE.filter((v) => v.type === 'result' && v.decoded.b.ok && v.decoded.b.data?.link).map((v) => v.decoded.b.data);
  assert.deepEqual(links.map((l) => [l.resettable, l.joinRule ?? null]), [[true, null], [false, 'invite']]);
});
