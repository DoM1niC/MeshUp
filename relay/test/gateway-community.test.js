'use strict';

/**
 * WhatsApp-Communities (Bridge-Link 1.23, community.v1, docs/communities.md) durch das Gateway mit simulierter Bridge
 * (fake-bridge.js) und simuliertem App-Gerät (sim-device.js):
 *
 *  - Das Gateway nennt community.v1 im hello (Nebenversion 23) und im NetHello an die Geräte, sobald die Bridge es kann.
 *  - net.chat announce, locked, defaultSub und selfAdmin kommen als NetChat-Felder an (fehlend = false, Bytes wie vorher).
 *  - Die neuen Befehle gehen unverändert an die Bridge, Antworten und Fehler (not_admin, not_found, bad_request,
 *    unsupported) zurück; create_group mit parent und member mit promote/demote brauchen community.v1.
 *  - Ohne community.v1 bei der Bridge antwortet das Gateway selbst mit unsupported – nichts geht an die Bridge.
 *  - group_info mit Bild: Base64 → media.put zur Bridge → net.cmd mit der mxc-URI; leeres avatar entfernt das Bild.
 *  - Mit zwei Bridges: nach chatId bzw. parent an die zuständige; Chat-IDs in groups[] übersetzt.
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
const COMMUNITY_CMDS = ['community_create', 'community_link', 'community_unlink', 'community_groups', 'community_join', 'group_settings', 'group_info'];

let seq = 0;

async function startGateway(t, bridges, opts) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gw-cm-${process.pid}-${seq++}-`));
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

const room = (s) => `!${s}${crypto.randomBytes(4).toString('hex')}:${SERVER}`;

/** Gateway mit einer WhatsApp-Bridge (mit bzw. ohne community.v1), eine Community, ihre Ankündigungsgruppe, eine Gruppe. */
async function setup(t, { feature = true } = {}) {
  const bridge = new FakeBridge({ socketPath: '' });
  if (feature) {
    bridge.features.push('member.v1', 'community.v1');
    bridge.caps = { ...bridge.caps, community: true };
  } else bridge.features.push('member.v1');
  const ctx = await startGateway(t, [bridge], ([b]) => ({ bridgeSocket: b.socketPath }));
  const hello = (await ctx.a.waitFor((p) => p.$type === 'net-hello' && p.connected)).payload;
  const space = room('space');
  const cag = room('cag');
  const grp = room('grp');
  const base = { network: 'whatsapp', login: bridge.login, members: [{ id: bridge.owner, membership: 'join', role: 'admin' }, { id: ANNA, name: 'Anna', membership: 'join', role: 'member' }] };
  bridge.emitDurable('net.chat', { ...base, chatId: space, kind: 'space', name: 'Sportverein', topic: 'Alles rund um den Verein', locked: true, selfAdmin: true });
  bridge.emitDurable('net.chat', { ...base, chatId: cag, kind: 'group', name: 'Sportverein', parent: space, announce: true, locked: true, defaultSub: true, selfAdmin: true });
  bridge.emitDurable('net.chat', { ...base, chatId: grp, kind: 'group', name: 'Familie' });
  await until(() => ctx.gw.state.data.chats[grp], 3000, 'Chats im Spiegel');
  return { ...ctx, bridge, space, cag, grp, hello };
}

const cmd = (ctx, id, name, args) => ctx.a.send(ctx.B, { $type: 'net-cmd', id, cmd: name, args: JSON.stringify(args) });
const resultOf = async (ctx, id) => (await ctx.a.waitFor((p) => p.$type === 'net-result' && p.id === id, 4000, `Antwort ${id}`)).payload;
const sentCmds = (b, name) => b.requests.filter((q) => q.t === 'net.cmd' && q.b.cmd === name).map((q) => plain(q.b.args));

test('community.v1: im hello an die Bridge (1.23), im NetHello an die Geräte und caps.community des Netzes', async (t) => {
  const ctx = await setup(t);
  const hello = ctx.bridge.hellos.at(-1);
  assert.ok(hello.features.includes('community.v1'), 'Gateway nennt community.v1');
  assert.ok(hello.minor >= 23, 'Gateway spricht mindestens 1.23');
  assert.ok(ctx.hello.features.includes('community.v1'), 'community.v1 im NetHello');
  const wa = ctx.hello.networks.find((n) => n.id === 'whatsapp');
  assert.equal(JSON.parse(wa.caps).community, true);
});

test('NetChat: announce, locked, defaultSub und selfAdmin kommen an – ohne die Felder bytegleich wie vorher', async (t) => {
  const ctx = await setup(t);
  const space = (await ctx.a.waitFor((p) => p.$type === 'net-chat' && p.chatId === ctx.space, 4000, 'Community')).payload;
  assert.equal(space.kind, 'space');
  assert.equal(space.topic, 'Alles rund um den Verein');
  assert.deepEqual([space.announce, space.locked, space.defaultSub, space.selfAdmin], [false, true, false, true]);
  const cag = (await ctx.a.waitFor((p) => p.$type === 'net-chat' && p.chatId === ctx.cag, 4000, 'Ankündigungsgruppe')).payload;
  assert.equal(cag.parent, ctx.space);
  assert.deepEqual([cag.announce, cag.locked, cag.defaultSub, cag.selfAdmin], [true, true, true, true]);
  const grp = (await ctx.a.waitFor((p) => p.$type === 'net-chat' && p.chatId === ctx.grp, 4000, 'Gruppe')).payload;
  assert.deepEqual([grp.announce, grp.locked, grp.defaultSub, grp.selfAdmin], [false, false, false, false]);

  // Kodierung wie in der App: false fehlt (ältere Versionen sehen dieselben Bytes), true kommt zurück.
  const base = { chatId: '!g:x', network: 'whatsapp', kind: 'group', members: [] };
  const { announce, locked, defaultSub, selfAdmin, ...rest } = translate.netChat(base);
  assert.deepEqual([announce, locked, defaultSub, selfAdmin], [false, false, false, false]);
  assert.deepEqual(payload.encodePayload(translate.netChat(base)), payload.encodePayload(rest));
  const back = payload.decodePayload(payload.encodePayload(translate.netChat({ ...base, announce: true, defaultSub: true, selfAdmin: 'ja' })));
  assert.deepEqual([back.announce, back.locked, back.defaultSub, back.selfAdmin], [true, false, true, false]);
});

test('Befehle gehen unverändert an die Bridge, Antworten und Fehler zurück', async (t) => {
  const ctx = await setup(t);
  const { bridge, space, cag, grp } = ctx;
  const groups = [
    { id: '120363400000000001@g.us', chatId: cag, name: 'Sportverein', defaultSub: true, joined: true },
    { id: '120363400000000003@g.us', name: 'Fußball', defaultSub: false, joined: false },
  ];
  bridge.commands = {
    community_create: (args) => (args.name ? { chatId: space } : { error: { code: 'bad_request', message: 'Die Community braucht einen Namen.', retryable: false } }),
    community_link: (args) => (args.chatId === grp ? {} : { error: { code: 'not_admin', message: 'Nur Admins der Community dürfen Gruppen hinzufügen oder entfernen.', retryable: false } }),
    community_unlink: () => ({ error: { code: 'not_found', message: 'Die Gruppe gehört nicht zu dieser Community.', retryable: false } }),
    community_groups: () => ({ groups }),
    community_join: () => ({ error: { code: 'unsupported', message: 'WhatsApp lässt Gruppen einer Community über die Bridge nicht beitreten – bitte am Handy beitreten.', retryable: false } }),
    group_settings: () => ({}),
    group_info: () => ({}),
    create_group: (args) => ({ chatId: room('neu'), remoteId: '120363400000000002@g.us', parentSeen: args.parent }),
    member: (args) => ({ chatId: args.chatId }),
  };
  cmd(ctx, 'c1', 'community_create', { name: 'Sportverein', description: 'Alles rund um den Verein' });
  let r = await resultOf(ctx, 'c1');
  assert.equal(r.ok, true);
  assert.deepEqual(JSON.parse(r.data), { chatId: space });
  cmd(ctx, 'c1b', 'community_create', { name: '' });
  r = await resultOf(ctx, 'c1b');
  assert.equal(r.ok, false);
  assert.equal(r.error.code, 'bad_request');
  assert.equal(r.error.message, 'Die Community braucht einen Namen.');

  cmd(ctx, 'c2', 'community_link', { parent: space, chatId: grp });
  r = await resultOf(ctx, 'c2');
  assert.equal(r.ok, true);
  assert.deepEqual(JSON.parse(r.data), {});
  cmd(ctx, 'c3', 'community_link', { parent: space, chatId: cag });
  r = await resultOf(ctx, 'c3');
  assert.equal(r.error.code, 'not_admin');
  assert.equal(r.error.retryable, false);
  cmd(ctx, 'c4', 'community_unlink', { parent: space, chatId: grp });
  assert.equal((await resultOf(ctx, 'c4')).error.code, 'not_found');
  cmd(ctx, 'c5', 'community_groups', { chatId: space });
  r = await resultOf(ctx, 'c5');
  assert.deepEqual(JSON.parse(r.data), { groups });
  cmd(ctx, 'c6', 'community_join', { parent: space, id: groups[1].id });
  r = await resultOf(ctx, 'c6');
  assert.equal(r.error.code, 'unsupported');
  assert.match(r.error.message, /am Handy/);
  cmd(ctx, 'c7', 'group_settings', { chatId: grp, announce: true, locked: false });
  assert.equal((await resultOf(ctx, 'c7')).ok, true);
  cmd(ctx, 'c8', 'group_info', { chatId: grp, name: 'Familie 2026', description: '' });
  assert.equal((await resultOf(ctx, 'c8')).ok, true);
  cmd(ctx, 'c9', 'group_info', { chatId: grp, avatar: '' });
  assert.equal((await resultOf(ctx, 'c9')).ok, true);
  cmd(ctx, 'c10', 'create_group', { name: 'Jugend', participants: [ANNA], parent: space });
  r = await resultOf(ctx, 'c10');
  assert.equal(JSON.parse(r.data).parentSeen, space);
  cmd(ctx, 'c11', 'member', { chatId: grp, member: ANNA, action: 'promote' });
  assert.deepEqual(JSON.parse((await resultOf(ctx, 'c11')).data), { chatId: grp });
  cmd(ctx, 'c12', 'member', { chatId: grp, member: ANNA, action: 'demote' });
  assert.equal((await resultOf(ctx, 'c12')).ok, true);

  assert.deepEqual(sentCmds(bridge, 'community_create'), [{ name: 'Sportverein', description: 'Alles rund um den Verein' }, { name: '' }]);
  assert.deepEqual(sentCmds(bridge, 'community_link'), [{ parent: space, chatId: grp }, { parent: space, chatId: cag }]);
  assert.deepEqual(sentCmds(bridge, 'group_settings'), [{ chatId: grp, announce: true, locked: false }]);
  assert.deepEqual(sentCmds(bridge, 'group_info'), [{ chatId: grp, name: 'Familie 2026', description: '' }, { chatId: grp, avatar: '' }]);
  assert.deepEqual(sentCmds(bridge, 'member'), [{ chatId: grp, member: ANNA, action: 'promote' }, { chatId: grp, member: ANNA, action: 'demote' }]);
  assert.equal(bridge.uploaded.length, 0, 'ohne Bild kein Upload');
});

test('group_info mit Bild: Base64 → media.put zur Bridge → net.cmd mit der mxc-URI; falsche Bilder ohne Bridge', async (t) => {
  const ctx = await setup(t);
  const { bridge, grp } = ctx;
  let seen = null;
  bridge.commands = { group_info: (args) => ((seen = plain(args)), {}) };
  const jpeg = Buffer.concat([Buffer.from([0xff, 0xd8, 0xff, 0xe0]), crypto.randomBytes(2000)]);
  cmd(ctx, 'i1', 'group_info', { chatId: grp, name: 'Familie', avatar: jpeg.toString('base64') });
  const r = await resultOf(ctx, 'i1');
  assert.equal(r.ok, true, JSON.stringify(r.error));
  assert.equal(bridge.uploaded.length, 1);
  const up = bridge.uploaded[0];
  assert.deepEqual([up.name, up.mime], ['gruppenbild.jpg', 'image/jpeg']);
  assert.ok(up.bytes.equals(jpeg), 'die Bytes des Bilds');
  assert.deepEqual(seen, { chatId: grp, name: 'Familie', avatar: up.uri });
  // PNG geht auch.
  const png = Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), crypto.randomBytes(100)]);
  cmd(ctx, 'i2', 'group_info', { chatId: grp, avatar: png.toString('base64') });
  assert.equal((await resultOf(ctx, 'i2')).ok, true);
  assert.deepEqual([bridge.uploaded[1].name, bridge.uploaded[1].mime], ['gruppenbild.png', 'image/png']);
  // Kein JPEG/PNG, kein Base64, zu groß: das Gateway selbst, ohne Upload und ohne Befehl an die Bridge.
  const bad = [
    ['i3', Buffer.from('GIF89a……').toString('base64'), 'bad_request'],
    ['i4', 'kein base64 ✗', 'bad_request'],
    ['i5', Buffer.concat([Buffer.from([0xff, 0xd8, 0xff]), Buffer.alloc(520 * 1024)]).toString('base64'), 'too_large'],
  ];
  for (const [id, avatar, code] of bad) {
    cmd(ctx, id, 'group_info', { chatId: grp, avatar });
    const e = await resultOf(ctx, id);
    assert.equal(e.ok, false, id);
    assert.equal(e.error.code, code, id);
  }
  assert.equal(bridge.uploaded.length, 2);
  assert.equal(sentCmds(bridge, 'group_info').length, 2);
});

test('Bridge ohne community.v1: das Gateway antwortet selbst mit unsupported, nichts geht an die Bridge', async (t) => {
  const ctx = await setup(t, { feature: false });
  assert.ok(!ctx.hello.features.includes('community.v1'), 'kein community.v1 im NetHello');
  const tries = [
    ...COMMUNITY_CMDS.map((name) => [name, { chatId: ctx.grp, parent: ctx.space, name: 'X', id: 'x', announce: true }]),
    ['create_group', { name: 'X', participants: [ANNA], parent: ctx.space }],
    ['member', { chatId: ctx.grp, member: ANNA, action: 'promote' }],
    ['member', { chatId: ctx.grp, member: ANNA, action: 'demote' }],
    ['group_info', { chatId: ctx.grp, avatar: Buffer.from([0xff, 0xd8, 0xff, 1, 2, 3]).toString('base64') }],
  ];
  for (const [i, [name, args]] of tries.entries()) {
    cmd(ctx, `o${i}`, name, args);
    const r = await resultOf(ctx, `o${i}`);
    assert.equal(r.ok, false, name);
    assert.equal(r.error.code, 'unsupported', name);
    assert.match(r.error.message, /community\.v1/, name);
  }
  await wait(100);
  assert.ok(!ctx.bridge.requests.some((q) => q.t === 'net.cmd' || q.t === 'media.put'), 'nichts an die Bridge');
  // Ohne parent bzw. mit kick bleibt alles wie bisher.
  ctx.bridge.commands = { create_group: () => ({ chatId: room('neu') }), member: (args) => ({ chatId: args.chatId }) };
  cmd(ctx, 'old1', 'create_group', { name: 'X', participants: [ANNA] });
  assert.equal((await resultOf(ctx, 'old1')).ok, true);
  cmd(ctx, 'old2', 'member', { chatId: ctx.grp, member: ANNA, action: 'kick' });
  assert.equal((await resultOf(ctx, 'old2')).ok, true);
});

test('Feature und Frist je Befehl', () => {
  for (const name of COMMUNITY_CMDS) {
    assert.equal(requiredFeature('net.cmd', { cmd: name, args: {} }), 'community.v1', name);
    assert.equal(requestTimeout('net.cmd', { cmd: name, args: {} }), 60000, name);
  }
  assert.equal(requiredFeature('net.cmd', { cmd: 'create_group', args: { name: 'x' } }), 'cmd.v1');
  assert.equal(requiredFeature('net.cmd', { cmd: 'create_group', args: { name: 'x', parent: '!s:x' } }), 'community.v1');
  assert.equal(requestTimeout('net.cmd', { cmd: 'create_group', args: { parent: '!s:x' } }), 60000);
  assert.equal(requestTimeout('net.cmd', { cmd: 'create_group', args: {} }), null);
  assert.equal(requiredFeature('net.cmd', { cmd: 'member', args: { action: 'kick' } }), 'member.v1');
  assert.equal(requiredFeature('net.cmd', { cmd: 'member', args: { action: 'promote' } }), 'community.v1');
  assert.equal(requiredFeature('net.cmd', { cmd: 'member', args: { action: 'demote' } }), 'community.v1');
  assert.equal(requestTimeout('net.cmd', { cmd: 'member', args: { action: 'demote' } }), 60000);
  // Bridge-Link 1.30: Moderatoren wie promote/demote.
  for (const action of ['moderator', 'unmoderator']) {
    assert.equal(requiredFeature('net.cmd', { cmd: 'member', args: { action } }), 'community.v1', action);
    assert.equal(requestTimeout('net.cmd', { cmd: 'member', args: { action } }), 60000, action);
  }
});

test('Zwei Bridges: nach chatId bzw. parent an die zuständige, Chat-IDs in groups[] übersetzt', async (t) => {
  const wa = new FakeBridge({ socketPath: '' });
  wa.features.push('community.v1');
  const mx = new FakeBridge({ socketPath: '', network: 'matrix', displayName: 'Matrix', login: 'mx-login-1', loginFlows: [{ id: 'password', name: 'Passwort' }], version: 'v0.1.0-matrix' });
  const ctx = await startGateway(t, [wa, mx], ([w, m]) => ({
    bridges: [
      { name: 'main', socketPath: w.socketPath, token: 'wa' },
      { name: 'matrix', socketPath: m.socketPath, token: 'mx' },
    ],
  }));
  const space = room('space');
  const grp = room('grp');
  const mxRoom = room('mx');
  wa.emitDurable('net.chat', { chatId: space, network: 'whatsapp', kind: 'space', login: wa.login, name: 'Sportverein', selfAdmin: true });
  wa.emitDurable('net.chat', { chatId: grp, network: 'whatsapp', kind: 'group', login: wa.login, name: 'Jugend', parent: space });
  mx.emitDurable('net.chat', { chatId: mxRoom, network: 'matrix', kind: 'space', login: mx.login, name: 'Matrix-Space' });
  await until(() => ctx.gw.state.data.chats[mxRoom] && ctx.gw.state.data.chats[grp], 3000, 'Chats im Spiegel');
  wa.commands = {
    community_join: (args) => ({ chatId: grp, gotParent: args.parent }),
    community_groups: () => ({
      groups: [
        { id: 'g1', chatId: grp, name: 'Jugend', defaultSub: false, joined: true },
        // Bridge-Link 1.29: Bild einer nicht beigetretenen Gruppe.
        { id: 'g2', name: 'Zeltlager', defaultSub: false, joined: false, avatar: `mxc://${SERVER}/ZeltlagerBild` },
      ],
    }),
    create_group: (args) => ({ chatId: grp, gotParent: args.parent }),
  };
  // community_join hat kein chatId – parent wählt die Bridge.
  ctx.a.send(ctx.B, { $type: 'net-cmd', id: 'j', cmd: 'community_join', args: JSON.stringify({ parent: space, id: 'g1' }) });
  let r = await resultOf(ctx, 'j');
  assert.deepEqual(JSON.parse(r.data), { chatId: grp, gotParent: space });
  ctx.a.send(ctx.B, { $type: 'net-cmd', id: 'g', cmd: 'community_groups', args: JSON.stringify({ chatId: space }) });
  r = await resultOf(ctx, 'g');
  assert.equal(JSON.parse(r.data).groups[0].chatId, grp);
  // 1.29: avatar kommt unverändert an, und das Gateway weiß, welche Bridge das Bild hat (für NetCommand avatar).
  assert.equal(JSON.parse(r.data).groups[1].avatar, `mxc://${SERVER}/ZeltlagerBild`);
  assert.equal(ctx.gw.bridgeForUri(`mxc://${SERVER}/ZeltlagerBild`)?.name, 'main');
  ctx.a.send(ctx.B, { $type: 'net-cmd', id: 'cg', cmd: 'create_group', args: JSON.stringify({ name: 'Neu', participants: [], parent: space }) });
  assert.equal(JSON.parse((await resultOf(ctx, 'cg')).data).gotParent, space);
  // Ein Matrix-Space: dessen Bridge kann community.v1 nicht.
  ctx.a.send(ctx.B, { $type: 'net-cmd', id: 'mx', cmd: 'community_groups', args: JSON.stringify({ chatId: mxRoom }) });
  r = await resultOf(ctx, 'mx');
  assert.equal(r.error.code, 'unsupported');
  assert.ok(!mx.requests.some((q) => q.t === 'net.cmd'), 'nichts an die Matrix-Bridge');
  // Unbekannte Community: keine Bridge zuständig.
  ctx.a.send(ctx.B, { $type: 'net-cmd', id: 'nix', cmd: 'community_join', args: JSON.stringify({ parent: `!nix:${SERVER}`, id: 'g1' }) });
  assert.equal((await resultOf(ctx, 'nix')).error.code, 'no_such_chat');
});

test('Zwei Bridges, WhatsApp nicht die erste: community_create ohne Hinweis geht an die Bridge mit community.v1', async (t) => {
  const mx = new FakeBridge({ socketPath: '', network: 'matrix', displayName: 'Matrix', login: 'mx-login-1', loginFlows: [{ id: 'password', name: 'Passwort' }], version: 'v0.1.0-matrix' });
  const wa = new FakeBridge({ socketPath: '' });
  wa.features.push('community.v1');
  const ctx = await startGateway(t, [mx, wa], ([m, w]) => ({
    bridges: [
      { name: 'matrix', socketPath: m.socketPath, token: 'mx' },
      { name: 'main', socketPath: w.socketPath, token: 'wa' },
    ],
  }));
  const space = room('space');
  wa.commands = { community_create: () => ({ chatId: space }) };
  ctx.a.send(ctx.B, { $type: 'net-cmd', id: 'cc', cmd: 'community_create', args: JSON.stringify({ name: 'Chor' }) });
  const r = await resultOf(ctx, 'cc');
  assert.equal(r.ok, true, JSON.stringify(r.error));
  assert.deepEqual(JSON.parse(r.data), { chatId: space });
  assert.ok(!mx.requests.some((q) => q.t === 'net.cmd'), 'nichts an die Matrix-Bridge');
  // Mit network: an die Bridge dieses Netzes (Matrix kann es nicht – unsupported vom Gateway).
  ctx.a.send(ctx.B, { $type: 'net-cmd', id: 'cm', cmd: 'community_create', args: JSON.stringify({ name: 'Chor', network: 'matrix' }) });
  assert.equal((await resultOf(ctx, 'cm')).error.code, 'unsupported');
});

test('WhatsApp und Matrix mit community.v1: community_create ohne network geht an das Netz ohne communityCmds-Einschränkung', async (t) => {
  const mx = new FakeBridge({ socketPath: '', network: 'matrix', displayName: 'Matrix', login: 'mx-login-1', loginFlows: [{ id: 'password', name: 'Passwort' }], version: 'v0.1.0-matrix' });
  const wa = new FakeBridge({ socketPath: '' });
  mx.features.push('community.v1');
  wa.features.push('community.v1');
  // Matrix nennt seine Befehle (Spaces), WhatsApp keine Liste = alle.
  mx.caps = { ...mx.caps, community: true, communityCmds: ['community_create', 'create_group', 'community_groups', 'group_info'] };
  wa.caps = { ...wa.caps, community: true };
  const ctx = await startGateway(t, [mx, wa], ([m, w]) => ({
    bridges: [
      { name: 'matrix', socketPath: m.socketPath, token: 'mx' },
      { name: 'main', socketPath: w.socketPath, token: 'wa' },
    ],
  }));
  const space = room('space');
  const mxSpace = room('mxspace');
  wa.commands = { community_create: () => ({ chatId: space }) };
  mx.commands = { community_create: () => ({ chatId: mxSpace }) };
  ctx.a.send(ctx.B, { $type: 'net-cmd', id: 'cc', cmd: 'community_create', args: JSON.stringify({ name: 'Chor' }) });
  const r = await resultOf(ctx, 'cc');
  assert.equal(r.ok, true, JSON.stringify(r.error));
  assert.deepEqual(JSON.parse(r.data), { chatId: space }, 'WhatsApp, nicht der erste (Matrix)');
  assert.ok(!mx.requests.some((q) => q.t === 'net.cmd'), 'nichts an die Matrix-Bridge');
  // Mit network: Matrix legt einen Space an.
  ctx.a.send(ctx.B, { $type: 'net-cmd', id: 'cm', cmd: 'community_create', args: JSON.stringify({ name: 'Chor', network: 'matrix' }) });
  const m = await resultOf(ctx, 'cm');
  assert.equal(m.ok, true, JSON.stringify(m.error));
  assert.deepEqual(JSON.parse(m.data), { chatId: mxSpace });
});

/** Vektoren der Bridge (Bridge-Link 1.23, test/vectors/bridge-link.json): genau das, was sie schickt bzw. erwartet. */
// Ohne die von 1.26 (communitymembers.v1 – gateway-communitymembers.test.js), 1.27 und 1.29 (unten).
const BRIDGE = require('./vectors/bridge-link.json').filter((v) => /community|group-|member-(promote|demote)/.test(v.name) && !/^1\.2[679]/.test(v.comment));

test('Vektoren der Bridge: net.chat mit den Feldern von community.v1 kommt 1:1 als NetChat an', () => {
  const chats = BRIDGE.filter((v) => v.type === 'net.chat');
  assert.ok(chats.length >= 4);
  for (const v of chats) {
    const b = v.decoded.b;
    const nc = translate.netChat(b);
    for (const k of ['announce', 'locked', 'defaultSub', 'selfAdmin']) assert.equal(nc[k], b[k] === true, `${v.name}.${k}`);
    assert.equal(nc.parent, b.parent ?? null, v.name);
    assert.equal(nc.kind, b.kind, v.name);
    const back = payload.decodePayload(payload.encodePayload(nc));
    for (const k of ['announce', 'locked', 'defaultSub', 'selfAdmin']) assert.equal(back[k], nc[k], `${v.name}.${k} Rundreise`);
  }
  const hello = BRIDGE.find((v) => v.name === 'hello-bridge-community').decoded.b;
  assert.ok(hello.features.includes('community.v1'));
  assert.equal(hello.bridge.networks[0].caps.community, true);
  const cmds = BRIDGE.filter((v) => v.type === 'net.cmd').map((v) => v.decoded.b.cmd);
  for (const name of COMMUNITY_CMDS) assert.ok(cmds.includes(name), name);
  // Was die Bridge erwartet, verlangt im Gateway community.v1.
  for (const v of BRIDGE.filter((x) => x.type === 'net.cmd')) assert.equal(requiredFeature('net.cmd', v.decoded.b), 'community.v1', v.name);
});

test('Vektoren 1.29: member kick am space braucht kein Feature der Community, community_groups trägt avatar', () => {
  const all = require('./vectors/bridge-link.json').filter((v) => /^1\.29/.test(v.comment));
  assert.ok(all.length >= 6);
  const kick = all.find((v) => v.name === 'net-cmd-member-kick-community').decoded.b;
  assert.equal(kick.args.action, 'kick');
  // Wie kick an Gruppen: member.v1 – eine Bridge ohne „remove“ antwortet selbst unsupported.
  assert.equal(requiredFeature('net.cmd', kick), 'member.v1');
  const hello = all.find((v) => v.name === 'hello-bridge-community-remove').decoded.b;
  assert.ok(hello.bridge.networks[0].caps.communityCmds.includes('remove'));
  const groups = all.find((v) => v.name === 'result-community-groups-avatar').decoded.b.data.groups;
  assert.equal(groups.find((g) => !g.joined && g.avatar)?.avatar, 'mxc://bridge.meshup.invalid/LauftreffBild');
  assert.ok(!groups.find((g) => g.joined).avatar, 'beigetretene ohne avatar');
  assert.equal(all.find((v) => v.name === 'result-member-kick-community-unsupported').decoded.b.error.code, 'unsupported');
});
