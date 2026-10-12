'use strict';

/**
 * „Gelesen“ auf einem Gerät räumt die anderen auf (Mehrgeräte): Das gespiegelte net-rr heißt „self“ und weckt – aber nur,
 * wenn in dem Chat seit dem letzten Spiegeln ein Ereignis geweckt hat (dort steht eine Benachrichtigung), und nur einmal.
 * Im Netz selbst gelesen (net.receipt des Besitzers) ebenso; Lesebestätigungen von Kontakten wecken nie.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { Gateway } = require('../src/gateway/gateway');

function gateway(t) {
  const dataDir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-readwake-${process.pid}-`));
  t.after(() => fs.rmSync(dataDir, { recursive: true, force: true }));
  const gw = new Gateway({ dataDir, nodes: [], bridgeSocket: path.join(dataDir, 'link.sock'), log: () => {} });
  t.after(() => gw.owner.json.flush());
  const sent = [];
  gw.deliver = (o) => {
    sent.push(o);
    return [];
  };
  gw.owner.devices = () => ['A', 'B'];
  gw.ownerIdFor = () => '@meshup_owner:bridge.meshup.invalid';
  // Eine Bridge ohne eigene Chat-IDs: nichts umzuschreiben.
  gw.bridges.mapIn = () => {};
  return { gw, sent };
}

test('gespiegeltes „gelesen“: als self an die anderen, weckt nur nach einem weckenden Ereignis und nur einmal', (t) => {
  const { gw, sent } = gateway(t);
  gw.mirrorRead('A', '!chat', '$e1', 5);
  assert.deepEqual(sent.at(-1).only, ['B']);
  assert.equal(sent.at(-1).forNet.reader, 'self');
  assert.equal(sent.at(-1).wake, false, 'ohne Benachrichtigung kein Weckruf');
  gw.wokeChats.add('!chat');
  gw.mirrorRead('A', '!chat', '$e2', 6);
  assert.equal(sent.at(-1).wake, true);
  gw.mirrorRead('A', '!chat', '$e2', 7);
  assert.equal(sent.at(-1).wake, false, 'nur einmal');
});

test('im Netz selbst gelesen weckt wie gespiegelt; Kontakte und Zustellungen nie', async (t) => {
  const { gw, sent } = gateway(t);
  gw.wokeChats.add('!chat');
  await gw.onBridgeDurable(null, { t: 'net.receipt', b: { chatId: '!chat', reader: '@whatsapp_lid-1:bridge.meshup.invalid', upTo: '$e', at: 1 } });
  assert.equal(sent.at(-1).wake, false);
  assert.equal(sent.at(-1).forNet.reader, '@whatsapp_lid-1:bridge.meshup.invalid');
  await gw.onBridgeDurable(null, { t: 'net.receipt', b: { chatId: '!chat', reader: '@meshup_owner:bridge.meshup.invalid', upTo: '$e', at: 1, delivered: true } });
  assert.equal(sent.at(-1).wake, false, 'Zustellung');
  await gw.onBridgeDurable(null, { t: 'net.receipt', b: { chatId: '!chat', reader: '@meshup_owner:bridge.meshup.invalid', upTo: '$e', at: 2 } });
  assert.equal(sent.at(-1).wake, true);
  assert.equal(sent.at(-1).forNet.reader, 'self');
  assert.equal(gw.wokeChats.has('!chat'), false);
});

test('ohne Lesebestätigungen (mirrorOnly): nichts ans Netz, aber an die anderen Geräte; Merkmal readmirror.v1', async (t) => {
  const { gw, sent } = gateway(t);
  const requests = [];
  gw.bridgeRequest = (type, body) => requests.push({ type, body });
  await gw.dispatch('A', { $type: 'net-read', chatId: '!chat', eventId: '$e', at: 5, mirrorOnly: true }, {});
  assert.deepEqual(requests, [], 'keine Lesebestätigung ins Netz');
  assert.equal(sent.at(-1).forNet.$type, 'net-rr');
  assert.deepEqual(sent.at(-1).only, ['B']);
  assert.ok(gw.netHello().features.includes('readmirror.v1'));
});
