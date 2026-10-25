'use strict';

/**
 * „Abgespielt“ (Bridge-Link 1.20, played.v1): net.receipt mit played geht als net-rr mit played an die Geräte (weckt nie, auch
 * nicht vom Besitzer), net-read mit played aus MeshUp nur an eine Bridge, die played.v1 nennt – und gespiegelt an die anderen
 * eigenen Geräte, ebenfalls ohne zu wecken. Ohne Lesebestätigungen (mirrorOnly) geht nichts ins Netz.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { Gateway } = require('../src/gateway/gateway');
const { encodePayload, decodePayload } = require('../src/mesh/payload');

const OWNER = '@meshup_owner:bridge.meshup.invalid';
const ANNA = '@whatsapp_lid-1:bridge.meshup.invalid';

function gateway(t, features) {
  const dataDir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-played-${process.pid}-`));
  t.after(() => fs.rmSync(dataDir, { recursive: true, force: true }));
  const gw = new Gateway({ dataDir, nodes: [], bridgeSocket: path.join(dataDir, 'link.sock'), log: () => {} });
  t.after(() => gw.owner.json.flush());
  const sent = [];
  gw.deliver = (o) => {
    sent.push(o);
    return [];
  };
  gw.owner.devices = () => ['A', 'B'];
  gw.ownerIdFor = () => OWNER;
  gw.bridges.mapIn = () => {};
  gw.bridges.forChat = () => ({ has: (f) => features.includes(f) });
  const requests = [];
  gw.bridgeRequest = (type, body) => requests.push({ type, body });
  return { gw, sent, requests };
}

test('net.receipt mit played: net-rr mit played an die Geräte, weckt nie, nicht im Kompatibilitätsmodus', async (t) => {
  const { gw, sent } = gateway(t, ['played.v1']);
  let compat = 0;
  gw.compat.onReceipt = () => compat++;
  gw.wokeChats.add('!chat');
  await gw.onBridgeDurable(null, { t: 'net.receipt', b: { chatId: '!chat', reader: ANNA, upTo: '$voice', at: 7, played: true } });
  assert.deepEqual(sent.at(-1).forNet, { $type: 'net-rr', chatId: '!chat', reader: ANNA, upTo: '$voice', at: 7, delivered: false, played: true });
  assert.equal(sent.at(-1).wake, false);
  // Selbst auf dem Handy abgespielt: als „self“, weckt trotzdem nicht (die Benachrichtigung räumt das „gelesen“ weg).
  await gw.onBridgeDurable(null, { t: 'net.receipt', b: { chatId: '!chat', reader: OWNER, upTo: '$voice', at: 8, played: true } });
  assert.equal(sent.at(-1).forNet.reader, 'self');
  assert.equal(sent.at(-1).forNet.played, true);
  assert.equal(sent.at(-1).wake, false);
  assert.equal(gw.wokeChats.has('!chat'), true, 'Weckmerker bleibt fürs „gelesen“');
  assert.equal(compat, 0, 'ältere Apps im Kompatibilitätsmodus sehen kein „abgespielt“ als „gelesen“');
  // Gewöhnliches „gelesen“ unverändert: ohne played.
  await gw.onBridgeDurable(null, { t: 'net.receipt', b: { chatId: '!chat', reader: ANNA, upTo: '$e', at: 9 } });
  assert.equal('played' in sent.at(-1).forNet, false);
  assert.equal(compat, 1);
});

test('net-read mit played: an eine Bridge mit played.v1, gespiegelt an die anderen Geräte ohne Weckruf', async (t) => {
  const { gw, sent, requests } = gateway(t, ['played.v1']);
  gw.wokeChats.add('!chat');
  await gw.dispatch('A', { $type: 'net-read', chatId: '!chat', eventId: '$voice', at: 5, played: true }, {});
  assert.deepEqual(requests, [{ type: 'net.read', body: { chatId: '!chat', eventId: '$voice', at: 5, played: true } }]);
  assert.deepEqual(sent.at(-1).forNet, { $type: 'net-rr', chatId: '!chat', reader: 'self', upTo: '$voice', at: 5, played: true });
  assert.deepEqual(sent.at(-1).only, ['B']);
  assert.equal(sent.at(-1).wake, false);
  // Gewöhnliches „gelesen“: ohne played-Feld an die Bridge.
  await gw.dispatch('A', { $type: 'net-read', chatId: '!chat', eventId: '$e', at: 6 }, {});
  assert.deepEqual(requests.at(-1).body, { chatId: '!chat', eventId: '$e', at: 6 });
  assert.equal(sent.at(-1).wake, true);
});

test('net-read mit played: nicht an eine Bridge ohne played.v1 und nicht ohne Lesebestätigungen – gespiegelt wird trotzdem', async (t) => {
  const { gw, sent, requests } = gateway(t, []);
  await gw.dispatch('A', { $type: 'net-read', chatId: '!matrix', eventId: '$voice', at: 5, played: true }, {});
  assert.deepEqual(requests, [], 'Netz ohne „abgespielt“');
  assert.equal(sent.at(-1).forNet.played, true);
  const other = gateway(t, ['played.v1']);
  await other.gw.dispatch('A', { $type: 'net-read', chatId: '!chat', eventId: '$voice', at: 5, played: true, mirrorOnly: true }, {});
  assert.deepEqual(other.requests, [], 'ohne Lesebestätigungen');
  assert.equal(other.sent.at(-1).forNet.played, true);
});

test('Payload: net-rr und net-read tragen played; ohne bleibt die Kodierung wie bisher', () => {
  const rr = decodePayload(encodePayload({ $type: 'net-rr', chatId: '!c', reader: ANNA, upTo: '$v', at: 1, delivered: false, played: true }));
  assert.equal(rr.played, true);
  const read = decodePayload(encodePayload({ $type: 'net-read', chatId: '!c', eventId: '$v', at: 1, played: true }));
  assert.equal(read.played, true);
  const plain = encodePayload({ $type: 'net-rr', chatId: '!c', reader: ANNA, upTo: '$v', at: 1 });
  assert.equal(decodePayload(plain).played, false);
  assert.deepEqual(plain, encodePayload({ $type: 'net-rr', chatId: '!c', reader: ANNA, upTo: '$v', at: 1, played: false }));
});

test('das Gateway beherrscht played.v1 (Link) und reicht es im NetHello an die Geräte (nicht LINK_ONLY)', () => {
  const { FEATURES, LINK_ONLY } = require('../src/gateway/bridgelink');
  assert.ok(FEATURES.includes('played.v1'));
  assert.equal(LINK_ONLY.has('played.v1'), false);
});
