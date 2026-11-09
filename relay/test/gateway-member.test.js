'use strict';

/**
 * Mitglieder einer Netz-Gruppe verwalten (Bridge-Link 1.14, member.v1) durch das Gateway mit simulierter Bridge
 * (fake-bridge.js) und simuliertem App-Gerät (sim-device.js):
 *
 *  - Das Gateway nennt member.v1 im hello (Nebenversion 14) und im NetHello an die Geräte, sobald die Bridge es kann.
 *  - NetCommand „member“ geht mit {chatId, member, action, reason?} unverändert an die Bridge, die Antwort {chatId}
 *    zurück; der neue Stand kommt als NetChat – Rollen, Gebannte (membership „ban“) und caps.member_actions unverändert.
 *  - Fehler der Bridge (not_allowed mit deutscher Meldung, not_found, unsupported) kommen mit Code und Text beim Gerät an.
 *  - Ohne member.v1 bei der Bridge antwortet das Gateway selbst mit unsupported – der Befehl erreicht sie nie.
 *  - Mit zwei Bridges geht der Befehl nach der Chat-ID an die zuständige.
 *  - memberCount (Zahl aller Mitglieder großer Gruppen, die Liste ist gekürzt) kommt im NetChat an; ohne Angabe 0.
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
const BEA = `@whatsapp_lid-222:${SERVER}`;
const CARL = `@matrix_carl=3aexample.org:${SERVER}`;
const DORA = `@matrix_dora=3aexample.org:${SERVER}`;

/** RoomFeatures wie bei mautrix-whatsapp (ohne ban) bzw. einem Matrix-Netz (mit ban). */
const WA_CAPS = { reply: 2, member_actions: { invite: 2, kick: 2, leave: 2 } };
const MATRIX_CAPS = { reply: 2, member_actions: { invite: 2, kick: 2, ban: 2, unban: 2, leave: 2 } };

let seq = 0;

async function startGateway(t, bridges, opts) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gw-mb-${process.pid}-${seq++}-`));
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

/** Gateway mit einer WhatsApp-Bridge (mit bzw. ohne member.v1), Konto A gekoppelt, eine Gruppe mit Anna und Bea. */
async function setup(t, { feature = true } = {}) {
  const bridge = new FakeBridge({ socketPath: '' });
  if (feature) bridge.features.push('member.v1');
  const ctx = await startGateway(t, [bridge], ([b]) => ({ bridgeSocket: b.socketPath }));
  const hello = (await ctx.a.waitFor((p) => p.$type === 'net-hello' && p.connected)).payload;
  const chatId = `!grp${crypto.randomBytes(4).toString('hex')}:${SERVER}`;
  bridge.emitDurable('net.chat', {
    chatId,
    network: 'whatsapp',
    kind: 'group',
    login: bridge.login,
    name: 'Familie',
    caps: WA_CAPS,
    members: [
      { id: bridge.owner, membership: 'join', role: 'admin' },
      { id: ANNA, name: 'Anna', membership: 'join', role: 'member' },
      { id: BEA, name: 'Bea', membership: 'join', role: 'member' },
    ],
  });
  await until(() => ctx.gw.state.data.chats[chatId], 3000, 'Chat im Spiegel');
  await ctx.a.waitFor((p) => p.$type === 'net-chat' && p.chatId === chatId, 4000, 'NetChat');
  return { ...ctx, bridge, chatId, hello };
}

const memberCmd = (ctx, id, args) => ctx.a.send(ctx.B, { $type: 'net-cmd', id, cmd: 'member', args: JSON.stringify(args) });
const resultOf = async (ctx, id) => (await ctx.a.waitFor((p) => p.$type === 'net-result' && p.id === id, 4000, `Antwort ${id}`)).payload;

test('member.v1: im hello an die Bridge (1.14) und im NetHello an die Geräte', async (t) => {
  const ctx = await setup(t);
  const hello = ctx.bridge.hellos.at(-1);
  assert.ok(hello.features.includes('member.v1'), 'Gateway nennt member.v1');
  assert.ok(hello.minor >= 14, 'Gateway spricht mindestens 1.14');
  assert.ok(ctx.hello.features.includes('member.v1'), 'member.v1 im NetHello');
});

test('Entfernen durch das Gateway: Befehl unverändert an die Bridge, {chatId} zurück, neuer Stand als NetChat', async (t) => {
  const ctx = await setup(t);
  const { bridge, chatId } = ctx;
  const got = [];
  bridge.commands = {
    member: (args) => {
      got.push(plain(args));
      // Wie die Bridge: erst die Antwort, der neue Stand kommt mit net.chat.
      setTimeout(() => {
        bridge.emitDurable('net.chat', {
          chatId,
          network: 'whatsapp',
          kind: 'group',
          login: bridge.login,
          name: 'Familie',
          caps: WA_CAPS,
          members: [{ id: bridge.owner, membership: 'join', role: 'admin' }, { id: BEA, name: 'Bea', membership: 'join', role: 'member' }, { id: ANNA, name: 'Anna', membership: 'leave', role: 'member' }],
        });
      }, 30);
      return { chatId: args.chatId };
    },
  };
  memberCmd(ctx, 'kick-1', { chatId, member: ANNA, action: 'kick' });
  const r = await resultOf(ctx, 'kick-1');
  assert.equal(r.ok, true);
  assert.deepEqual(JSON.parse(r.data), { chatId });
  assert.deepEqual(got, [{ chatId, member: ANNA, action: 'kick' }]);
  const chat = (await ctx.a.waitFor((p) => p.$type === 'net-chat' && p.chatId === chatId && p.members.some((m) => m.id === ANNA && m.membership === 'leave'), 4000, 'neuer Stand')).payload;
  assert.deepEqual(chat.members.map((m) => [m.id, m.membership, m.role]), [[bridge.owner, 'join', 'admin'], [BEA, 'join', 'member'], [ANNA, 'leave', 'member']]);
  assert.deepEqual(JSON.parse(chat.caps).member_actions, WA_CAPS.member_actions);
  // Der Grund geht mit, wenn die App einen nennt.
  memberCmd(ctx, 'kick-2', { chatId, member: BEA, action: 'kick', reason: 'Spam' });
  assert.equal((await resultOf(ctx, 'kick-2')).ok, true);
  assert.deepEqual(got[1], { chatId, member: BEA, action: 'kick', reason: 'Spam' });
});

test('Fehler der Bridge kommen mit Code und deutscher Meldung beim Gerät an', async (t) => {
  const ctx = await setup(t);
  const { bridge, chatId } = ctx;
  bridge.commands = {
    member: (args) => {
      if (args.action === 'ban') return { error: { code: 'unsupported', message: 'WhatsApp kennt kein Bannen', retryable: false } };
      if (args.member === BEA) return { error: { code: 'not_allowed', message: 'Nur Admins der Gruppe können Mitglieder entfernen', retryable: false } };
      return { error: { code: 'not_found', message: 'Mitglied nicht in der Gruppe', retryable: false } };
    },
  };
  memberCmd(ctx, 'no-admin', { chatId, member: BEA, action: 'kick' });
  const denied = await resultOf(ctx, 'no-admin');
  assert.equal(denied.ok, false);
  assert.equal(denied.error.code, 'not_allowed');
  // Wörtlich, ohne „not_allowed: “ davor – die App zeigt sie so an.
  assert.equal(denied.error.message, 'Nur Admins der Gruppe können Mitglieder entfernen');
  assert.equal(denied.error.retryable, false);
  memberCmd(ctx, 'ban-wa', { chatId, member: ANNA, action: 'ban', reason: 'nervt' });
  assert.equal((await resultOf(ctx, 'ban-wa')).error.code, 'unsupported');
  memberCmd(ctx, 'gone', { chatId, member: `@whatsapp_lid-999:${SERVER}`, action: 'kick' });
  assert.equal((await resultOf(ctx, 'gone')).error.code, 'not_found');
  assert.equal(bridge.requests.filter((q) => q.t === 'net.cmd' && q.b.cmd === 'member').length, 3);
});

test('Bridge ohne member.v1: das Gateway antwortet selbst mit unsupported, nichts geht an die Bridge', async (t) => {
  const ctx = await setup(t, { feature: false });
  assert.ok(!ctx.hello.features.includes('member.v1'), 'kein member.v1 im NetHello');
  memberCmd(ctx, 'old', { chatId: ctx.chatId, member: ANNA, action: 'kick' });
  const r = await resultOf(ctx, 'old');
  assert.equal(r.ok, false);
  assert.equal(r.error.code, 'unsupported');
  assert.match(r.error.message, /member\.v1/);
  await wait(100);
  assert.ok(!ctx.bridge.requests.some((q) => q.t === 'net.cmd' && q.b.cmd === 'member'), 'kein member an die Bridge');
});

test('Zwei Bridges: member geht nach der Chat-ID an die zuständige – Gebannte und Rollen kommen unverändert an', async (t) => {
  const wa = new FakeBridge({ socketPath: '' });
  wa.features.push('member.v1');
  const mx = new FakeBridge({ socketPath: '', network: 'matrix', displayName: 'Matrix', login: 'mx-login-1', loginFlows: [{ id: 'password', name: 'Passwort' }], version: 'v0.1.0-matrix' });
  mx.features.push('member.v1');
  const ctx = await startGateway(t, [wa, mx], ([w, m]) => ({
    bridges: [
      { name: 'main', socketPath: w.socketPath, token: 'wa' },
      { name: 'matrix', socketPath: m.socketPath, token: 'mx' },
    ],
  }));
  const waChat = `!wag${crypto.randomBytes(4).toString('hex')}:${SERVER}`;
  const mxChat = `!mxg${crypto.randomBytes(4).toString('hex')}:${SERVER}`;
  wa.emitDurable('net.chat', { chatId: waChat, network: 'whatsapp', kind: 'group', login: wa.login, name: 'Familie', caps: WA_CAPS, members: [{ id: wa.owner, membership: 'join', role: 'admin' }, { id: ANNA, name: 'Anna', membership: 'join', role: 'member' }] });
  mx.emitDurable('net.chat', {
    chatId: mxChat,
    network: 'matrix',
    kind: 'group',
    login: mx.login,
    name: 'Projekt',
    caps: MATRIX_CAPS,
    memberCount: 1234,
    members: [
      { id: mx.owner, membership: 'join', role: 'admin' },
      { id: CARL, name: 'Carl', membership: 'join', role: 'member' },
      { id: DORA, name: 'Dora', membership: 'ban', role: 'member' },
    ],
  });
  const chat = (await ctx.a.waitFor((p) => p.$type === 'net-chat' && p.chatId === mxChat, 4000, 'Matrix-Gruppe')).payload;
  assert.deepEqual(chat.members.map((m) => [m.id, m.membership, m.role]), [[mx.owner, 'join', 'admin'], [CARL, 'join', 'member'], [DORA, 'ban', 'member']]);
  assert.deepEqual(JSON.parse(chat.caps).member_actions, MATRIX_CAPS.member_actions);
  assert.equal(chat.memberCount, 1234, 'Zahl aller Mitglieder');
  assert.equal((await ctx.a.waitFor((p) => p.$type === 'net-chat' && p.chatId === waChat, 4000, 'WhatsApp-Gruppe')).payload.memberCount, 0, 'ohne Angabe 0');
  wa.commands = { member: (args) => ({ chatId: args.chatId }) };
  mx.commands = { member: (args) => ({ chatId: args.chatId }) };
  memberCmd(ctx, 'unban', { chatId: mxChat, member: DORA, action: 'unban' });
  assert.equal((await resultOf(ctx, 'unban')).ok, true);
  memberCmd(ctx, 'ban', { chatId: mxChat, member: CARL, action: 'ban', reason: 'Spam' });
  assert.equal((await resultOf(ctx, 'ban')).ok, true);
  memberCmd(ctx, 'invite', { chatId: waChat, member: BEA, action: 'invite' });
  assert.equal((await resultOf(ctx, 'invite')).ok, true);
  const sent = (b) => b.requests.filter((q) => q.t === 'net.cmd' && q.b.cmd === 'member').map((q) => plain(q.b.args));
  assert.deepEqual(sent(mx), [{ chatId: mxChat, member: DORA, action: 'unban' }, { chatId: mxChat, member: CARL, action: 'ban', reason: 'Spam' }]);
  assert.deepEqual(sent(wa), [{ chatId: waChat, member: BEA, action: 'invite' }]);
  // Unbekannter Chat: keine Bridge zuständig.
  memberCmd(ctx, 'nowhere', { chatId: `!nix:${SERVER}`, member: CARL, action: 'kick' });
  assert.equal((await resultOf(ctx, 'nowhere')).error.code, 'no_such_chat');
});

test('memberCount: nur brauchbare Zahlen, ohne Angabe 0 – und ohne das Feld bytegleich wie vorher', () => {
  const base = { chatId: '!g:x', network: 'matrix', kind: 'group', members: [] };
  assert.equal(translate.netChat({ ...base, memberCount: 1234 }).memberCount, 1234);
  for (const bad of [undefined, null, 0, -5, 'viele', Number.NaN]) assert.equal(translate.netChat({ ...base, memberCount: bad }).memberCount, 0, String(bad));
  assert.equal(translate.netChat({ ...base, memberCount: 12.7 }).memberCount, 12);
  assert.equal(translate.netChat({ ...base, memberCount: 1e12 }).memberCount, 2 ** 31 - 1);
  // Kodiert wie in der App: 0 fehlt (ältere Versionen sehen dieselben Bytes), sonst als Zahl – und zurück.
  const without = payload.encodePayload(translate.netChat(base));
  const { memberCount, ...rest } = translate.netChat(base);
  assert.equal(memberCount, 0);
  assert.deepEqual(without, payload.encodePayload(rest));
  assert.equal(payload.decodePayload(payload.encodePayload(translate.netChat({ ...base, memberCount: 777 }))).memberCount, 777);
});

/** Vektoren der Bridge (Bridge-Link 1.14, test/vectors/bridge-link.json): genau das, was sie schickt bzw. erwartet. */
// Ohne die von 1.26 (communitymembers.v1, Mitglieder einer Community – gateway-communitymembers.test.js).
const BRIDGE = require('./vectors/bridge-link.json').filter((v) => v.name.includes('member') && !/^1\.26/.test(v.comment));

test('Vektoren der Bridge: net.chat mit Rollen, Gebannten, Eingeladenen, member_actions und memberCount kommt 1:1 an', () => {
  const chats = BRIDGE.filter((v) => v.type === 'net.chat');
  assert.ok(chats.length >= 3);
  for (const v of chats) {
    const b = v.decoded.b;
    const c = translate.netChat(b);
    assert.equal(c.memberCount, b.memberCount || 0, v.name);
    assert.deepEqual(c.members.map((m) => [m.id, m.membership, m.role]), b.members.map((m) => [m.id, m.membership || 'join', m.role ?? null]), v.name);
    assert.deepEqual(JSON.parse(c.caps).member_actions, b.caps.member_actions, v.name);
    // So kommt es in der App an (CBOR wie in Kotlin) – memberCount bleibt.
    assert.equal(payload.decodePayload(payload.encodePayload(c)).memberCount, c.memberCount, v.name);
  }
  const matrix = chats.find((v) => v.name === 'net-chat-member-matrix').decoded.b;
  assert.equal(matrix.memberCount, 1500);
  assert.ok(matrix.members.some((m) => m.membership === 'ban'));
});

test('Vektoren der Bridge: was die App schickt, wird genau net.cmd member – Antworten samt Meldung zurück', async (t) => {
  const ctx = await setup(t);
  // Die Aktionen von member.v1; promote/demote (community.v1, Bridge-Link 1.23) prüft gateway-community.test.js.
  const cmds = BRIDGE.filter((v) => v.type === 'net.cmd' && v.decoded.b.cmd === 'member' && ['kick', 'ban', 'unban', 'invite'].includes(v.decoded.b.args.action));
  assert.ok(cmds.length >= 5);
  const results = new Map(BRIDGE.filter((v) => v.type === 'result').map((v) => [v.decoded.re, v.decoded.b]));
  // Wie die Bridge: je Befehl die Antwort aus den Vektoren (ohne eigene: Erfolg).
  const byKey = new Map(cmds.map((v) => [JSON.stringify(plain(v.decoded.b.args)), results.get(v.decoded.id) || { ok: true, data: { chatId: v.decoded.b.args.chatId } }]));
  ctx.bridge.commands = {
    member: (args) => {
      const r = byKey.get(JSON.stringify(plain(args)));
      return r.ok ? r.data : { error: r.error };
    },
  };
  for (const v of cmds) {
    const want = v.decoded.b;
    const before = ctx.bridge.requests.length;
    memberCmd(ctx, v.name, want.args);
    const r = await resultOf(ctx, v.name);
    const got = ctx.bridge.requests.slice(before).find((q) => q.t === 'net.cmd' && q.b.cmd === 'member');
    assert.deepEqual(plain(got.b), plain(want), v.name);
    const expected = results.get(v.decoded.id);
    if (!expected || expected.ok) {
      assert.equal(r.ok, true, v.name);
      assert.deepEqual(JSON.parse(r.data), { chatId: want.args.chatId }, v.name);
    } else {
      assert.equal(r.ok, false, v.name);
      assert.equal(r.error.code, expected.error.code, v.name);
      assert.equal(r.error.message, expected.error.message, v.name);
    }
  }
});
