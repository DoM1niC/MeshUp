'use strict';

/**
 * Schreibrechte (Bridge-Link 1.25, readonly.v1, docs/netze.md) durch das Gateway mit simulierter Bridge (fake-bridge.js) und
 * simuliertem App-Gerät (sim-device.js):
 *
 *  - Das Gateway nennt readonly.v1 im hello (Nebenversion 25).
 *  - net.chat readOnly kommt als NetChat.readOnly an (true bzw. false; fehlt = null, Bytes wie vorher), sendRole, sendLevel und
 *    ownLevel nur bei readOnly true, die Stufen nur zusammen; Unbrauchbares fällt weg.
 *  - Die Vektoren der Bridge (test/vectors/bridge-link.json) kommen 1:1 an und überstehen die Rundreise.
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
const { FEATURES } = require('../src/gateway/bridgelink');
const translate = require('../src/gateway/translate');
const payload = require('../src/mesh/payload');
const { FakeBridge, SERVER } = require('./fake-bridge');
const { SimDevice, signedList, APP_FEATURES, NETWORKS } = require('./sim-device');

const wait = (ms) => new Promise((r) => setTimeout(r, ms));

async function until(cond, timeoutMs = 5000, what = 'Bedingung') {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (await cond()) return;
    await wait(20);
  }
  throw new Error(`${what} nicht erfüllt`);
}

const room = (s) => `!${s}${crypto.randomBytes(4).toString('hex')}:${SERVER}`;
let seq = 0;

async function startGateway(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gw-ro-${process.pid}-${seq++}-`));
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const bridge = new FakeBridge({ socketPath: path.join(dir, 'whatsapp.sock') });
  bridge.features.push('readonly.v1');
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
  return { gw, B, a, bridge };
}

test('readonly.v1: im hello an die Bridge (1.25) und in den Features des Gateways', async (t) => {
  assert.ok(FEATURES.includes('readonly.v1'));
  const ctx = await startGateway(t);
  const hello = ctx.bridge.hellos.at(-1);
  assert.ok(hello.features.includes('readonly.v1'), 'Gateway nennt readonly.v1');
  assert.ok(hello.minor >= 25, 'Gateway spricht mindestens 1.25');
});

test('NetChat: readOnly mit Rolle und Stufen kommt beim Gerät an', async (t) => {
  const ctx = await startGateway(t);
  const base = { network: 'whatsapp', login: ctx.bridge.login, kind: 'group', members: [{ id: ctx.bridge.owner, membership: 'join', role: 'member' }] };
  const announce = room('ansage');
  const matrix = room('matrix');
  const free = room('frei');
  const old = room('alt');
  ctx.bridge.emitDurable('net.chat', { ...base, chatId: announce, name: 'Familie', announce: true, readOnly: true, sendRole: 'admin' });
  ctx.bridge.emitDurable('net.chat', { ...base, chatId: matrix, name: 'Redaktion', readOnly: true, sendLevel: 75, ownLevel: -1 });
  ctx.bridge.emitDurable('net.chat', { ...base, chatId: free, name: 'Offen', readOnly: false });
  ctx.bridge.emitDurable('net.chat', { ...base, chatId: old, name: 'Ältere Bridge' });
  const got = async (id) => (await ctx.a.waitFor((p) => p.$type === 'net-chat' && p.chatId === id, 4000, id)).payload;
  const a = await got(announce);
  assert.deepEqual([a.readOnly, a.sendRole, a.sendLevel, a.ownLevel, a.announce], [true, 'admin', null, null, true]);
  const m = await got(matrix);
  assert.deepEqual([m.readOnly, m.sendRole, m.sendLevel, m.ownLevel], [true, null, 75, -1]);
  const f = await got(free);
  assert.deepEqual([f.readOnly, f.sendRole, f.sendLevel, f.ownLevel], [false, null, null, null]);
  const o = await got(old);
  assert.deepEqual([o.readOnly, o.sendRole, o.sendLevel, o.ownLevel], [null, null, null, null]);
});

test('translate.netChat: readOnly dreiwertig, Rolle und Stufen nur bei readOnly true, ohne die Felder bytegleich', () => {
  const base = { chatId: '!g:x', network: 'matrix', kind: 'group', members: [] };
  const plainChat = translate.netChat(base);
  assert.deepEqual([plainChat.readOnly, plainChat.sendRole, plainChat.sendLevel, plainChat.ownLevel], [null, null, null, null]);
  const { readOnly, sendRole, sendLevel, ownLevel, ...rest } = plainChat;
  assert.deepEqual(payload.encodePayload(plainChat), payload.encodePayload(rest), 'ohne Angabe dieselben Bytes wie vor 1.25');
  const cases = [
    [{ readOnly: true, sendRole: 'moderator', sendLevel: 50, ownLevel: 0 }, [true, 'moderator', 50, 0]],
    [{ readOnly: true, sendRole: 'admin' }, [true, 'admin', null, null]],
    [{ readOnly: true, sendLevel: 0, ownLevel: -1 }, [true, null, 0, -1]],
    // nur eine Stufe, keine Zahl, unbekannte Rolle: weg
    [{ readOnly: true, sendRole: 'owner', sendLevel: 50 }, [true, null, null, null]],
    [{ readOnly: true, sendLevel: '50', ownLevel: 0 }, [true, null, null, null]],
    [{ readOnly: true, sendLevel: 2 ** 40, ownLevel: 0 }, [true, null, null, null]],
    // Rolle und Stufen ohne readOnly true: weg
    [{ readOnly: false, sendRole: 'admin', sendLevel: 50, ownLevel: 0 }, [false, null, null, null]],
    [{ sendRole: 'admin', sendLevel: 50, ownLevel: 0 }, [null, null, null, null]],
    [{ readOnly: 'ja' }, [null, null, null, null]],
  ];
  for (const [input, want] of cases) {
    const nc = translate.netChat({ ...base, ...input });
    assert.deepEqual([nc.readOnly, nc.sendRole, nc.sendLevel, nc.ownLevel], want, JSON.stringify(input));
    const back = payload.decodePayload(payload.encodePayload(nc));
    assert.deepEqual([back.readOnly, back.sendRole, back.sendLevel, back.ownLevel], want, `${JSON.stringify(input)} Rundreise`);
  }
});

/** Vektoren der Bridge (Bridge-Link 1.25, test/vectors/bridge-link.json): genau das, was sie schickt. */
const BRIDGE = require('./vectors/bridge-link.json').filter((v) => v.name.includes('readonly'));

test('Vektoren der Bridge: net.chat mit readOnly, sendRole und Stufen kommt 1:1 als NetChat an', () => {
  assert.ok(BRIDGE.length >= 7, `${BRIDGE.length} Vektoren`);
  const seen = new Set();
  for (const v of BRIDGE) {
    assert.equal(v.type, 'net.chat', v.name);
    const b = v.decoded.b;
    const nc = translate.netChat(b);
    assert.equal(nc.readOnly, b.readOnly, v.name);
    assert.equal(nc.sendRole, b.sendRole ?? null, v.name);
    assert.equal(nc.sendLevel, b.sendLevel ?? null, v.name);
    assert.equal(nc.ownLevel, b.ownLevel ?? null, v.name);
    const back = payload.decodePayload(payload.encodePayload(nc));
    for (const k of ['readOnly', 'sendRole', 'sendLevel', 'ownLevel', 'announce']) assert.equal(back[k], nc[k], `${v.name}.${k} Rundreise`);
    seen.add(`${nc.readOnly}/${nc.sendRole}/${nc.sendLevel !== null}`);
  }
  for (const want of ['true/moderator/true', 'true/admin/true', 'true/null/true', 'true/admin/false', 'true/null/false', 'false/null/false']) {
    assert.ok(seen.has(want), `Vektor für ${want}`);
  }
});
