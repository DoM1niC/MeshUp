'use strict';

/**
 * Eigene Sendungen mit Medium (Echo an die anderen eigenen Geräte) liegen je Sendung in einer Datei (SentMediaStore), nicht
 * in state.json: Dort machten sie den Zustand 20 MB groß, und jedes Speichern ließ die Ereignisschleife stocken.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { SentMediaStore } = require('../src/gateway/store');
const { Gateway } = require('../src/gateway/gateway');

const tmp = () => fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-sentmedia-'));
const DAY = 24 * 3600 * 1000;

test('SentMediaStore: ablegen, lesen, nach Ablauf aufräumen', (t) => {
  const dir = tmp();
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  let now = 1_800_000_000_000;
  const store = new SentMediaStore(path.join(dir, 'sent-media'), () => now);
  store.put('txn/1', 'AAAA');
  store.put('txn-2', 'BBBB', now - 2 * DAY);
  assert.deepEqual(store.get('txn/1'), { inner: 'AAAA', at: now });
  assert.equal(store.get('txn-2').inner, 'BBBB');
  assert.equal(store.get('fehlt'), null);
  now += 2 * DAY;
  assert.equal(store.sweep(3 * DAY), 1);
  assert.equal(store.get('txn-2'), null);
  assert.equal(store.get('txn/1').inner, 'AAAA');
});

test('Gateway: alte Sendungen aus state.json ziehen in eigene Dateien um', (t) => {
  const dir = tmp();
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const dataDir = path.join(dir, 'gw');
  fs.mkdirSync(dataDir, { recursive: true });
  const at = Date.now() - DAY;
  fs.writeFileSync(path.join(dataDir, 'state.json'), JSON.stringify({ chats: {}, sentMedia: { 'txn-alt': { inner: 'Q0FU', at } } }));
  const gw = new Gateway({ dataDir, nodes: [], bridgeSocket: path.join(dir, 'bridge.sock'), name: 'Test-Bridge', compat: false, log: () => {} });
  assert.equal(gw.sentMedia.get('txn-alt').inner, 'Q0FU');
  assert.equal(Math.round(gw.sentMedia.get('txn-alt').at), at);
  const saved = JSON.parse(fs.readFileSync(path.join(dataDir, 'state.json'), 'utf8'));
  assert.equal(saved.sentMedia, undefined);
});
