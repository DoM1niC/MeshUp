'use strict';

// Kacheln der Karte auf der Platte des Computers (src/main/maptiles.js).
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { TileCache } = require('../src/main/maptiles');

const png = Buffer.from('89504e470d0a1a0a', 'hex');

function setup(opts = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-tiles-'));
  const calls = [];
  let fail = null;
  const cache = new TileCache(dir, async (z, x, y) => {
    calls.push(`${z}/${x}/${y}`);
    await new Promise((r) => setTimeout(r, 5));
    if (fail) throw fail;
    return { mime: 'image/png', data: png.toString('base64') };
  }, opts);
  return { dir, calls, cache, setFail: (e) => { fail = e; } };
}

test('Holt beim Handy, merkt auf der Platte, gleichzeitige Anfragen nur einmal', async () => {
  const { cache, calls } = setup();
  const [a, b] = await Promise.all([cache.get(12, 2200, 1343), cache.get(12, 2200, 1343)]);
  assert.equal(a.file, b.file);
  assert.deepEqual(fs.readFileSync(a.file), png);
  assert.deepEqual(calls, ['12/2200/1343']);
  await cache.get(12, 2200, 1343);
  assert.equal(calls.length, 1, 'frisch von der Platte');
});

test('Älter als 7 Tage: neu holen; Handy weg: lieber die alte', async () => {
  let now = Date.now();
  const { cache, calls, setFail } = setup({ now: () => now });
  const { file } = await cache.get(3, 4, 2);
  now += 8 * 24 * 3600 * 1000;
  await cache.get(3, 4, 2);
  assert.equal(calls.length, 2);
  now += 8 * 24 * 3600 * 1000;
  setFail(Object.assign(new Error('weg'), { code: 'NOT_CONNECTED' }));
  assert.equal((await cache.get(3, 4, 2)).file, file);
  // Ohne alte Kachel: der Fehler.
  await assert.rejects(cache.get(3, 5, 2), /weg/);
});

test('„Kartenausschnitte laden“ aus: {off: true}; ungültige Kacheln gar nicht erst', async () => {
  const { cache, calls, setFail } = setup();
  setFail(Object.assign(new Error('aus'), { code: 'MAPS_OFF' }));
  assert.deepEqual(await cache.get(5, 1, 1), { off: true });
  for (const bad of [[20, 0, 0], [2, 4, 0], [2, 0, -1], ['x', 0, 0]]) await assert.rejects(cache.get(...bad), /Ungültige Kachel/);
  assert.equal(calls.length, 1);
});

test('Aufräumen: was 30 Tage niemand neu geholt hat', async () => {
  const { cache, dir } = setup();
  const { file } = await cache.get(1, 0, 0);
  const old = (Date.now() - 31 * 24 * 3600 * 1000) / 1000;
  fs.utimesSync(file, old, old);
  const keep = (await cache.get(1, 1, 1)).file;
  await cache.prune();
  assert.ok(!fs.existsSync(file));
  assert.ok(fs.existsSync(keep));
  assert.ok(fs.existsSync(dir));
});
