'use strict';

// Neue Version von MeshUp im Browser erkennen (src/web/update.js) – Schnittstelle wie meshupUpdate am Computer.
const test = require('node:test');
const assert = require('node:assert/strict');
const { webUpdater } = require('../src/web/update');

function server(initial) {
  let reply = initial;
  const calls = [];
  const fetchImpl = async (url, opts) => {
    calls.push({ url, opts });
    if (reply instanceof Error) throw reply;
    if (typeof reply === 'number') return { ok: false, status: reply, json: async () => ({}) };
    return { ok: true, status: 200, json: async () => reply };
  };
  return { fetchImpl, calls, set: (r) => { reply = r; } };
}

test('Gleiche Version: aktuell; andere: Update bereit, Neuladen auf Wunsch', async () => {
  const srv = server({ version: '0.1.0+aaaa' });
  let reloaded = 0;
  const up = webUpdater({ version: '0.1.0+aaaa', fetchImpl: srv.fetchImpl, reload: () => reloaded++, win: null });
  const seen = [];
  up.onState((s) => seen.push(s.status));
  assert.deepEqual(await up.state(), { enabled: true, web: true, version: '0.1.0+aaaa', next: null, status: 'idle', error: null, reason: null });
  assert.equal((await up.check()).result, 'latest');
  // Ohne Zwischenspeicher gelesen, neben der Seite.
  assert.deepEqual(srv.calls[0], { url: 'version.json', opts: { cache: 'no-store' } });
  assert.equal(await up.install(), false, 'ohne Update lädt nichts neu');
  srv.set({ version: '0.1.0+bbbb' });
  const r = await up.check();
  assert.equal(r.result, 'available');
  assert.equal(r.state.status, 'ready');
  assert.equal(r.state.next, '0.1.0+bbbb');
  assert.equal(await up.install(), true);
  assert.equal(reloaded, 1);
  assert.deepEqual(seen, ['idle', 'ready']);
});

test('Server nicht erreichbar: Fehler, ein gefundenes Update bleibt stehen', async () => {
  const srv = server(new TypeError('Failed to fetch'));
  const up = webUpdater({ version: '1+a', fetchImpl: srv.fetchImpl, win: null });
  let r = await up.check();
  assert.deepEqual([r.result, r.error, r.state.status], ['error', 'OFFLINE', 'idle']);
  srv.set(404);
  assert.equal((await up.check()).error, 'NO_FEED');
  srv.set({ version: '1+b' });
  assert.equal((await up.check()).result, 'available');
  srv.set(new TypeError('Failed to fetch'));
  r = await up.check();
  assert.equal(r.state.status, 'ready');
  assert.equal(r.state.next, '1+b');
});

test('Entwicklungsstand ohne Build: keine Updates; gleichzeitige Abfragen nur einmal', async () => {
  const dev = webUpdater({ version: 'dev', fetchImpl: () => assert.fail('nicht abfragen'), win: null });
  const r = await dev.check();
  assert.equal(r.result, 'disabled');
  assert.equal(r.state.reason, 'dev');
  const srv = server({ version: '1+a' });
  const up = webUpdater({ version: '1+a', fetchImpl: srv.fetchImpl, win: null });
  await Promise.all([up.check(), up.check(), up.check()]);
  assert.equal(srv.calls.length, 1);
});

test('Prüft nach dem Start, regelmäßig, beim Zurückkommen und wenn das Netz wieder da ist', async () => {
  const timers = [];
  const handlers = {};
  const win = { setTimeout: (fn, ms) => timers.push(['once', ms, fn]), setInterval: (fn, ms) => timers.push(['every', ms, fn]), addEventListener: (e, fn) => (handlers[e] = fn) };
  const doc = { visibilityState: 'hidden', addEventListener: (e, fn) => (handlers[e] = fn) };
  const srv = server({ version: '1+a' });
  webUpdater({ version: '1+a', fetchImpl: srv.fetchImpl, win, doc, firstDelayMs: 30000, everyMs: 900000 });
  assert.deepEqual(timers.map(([k, ms]) => [k, ms]), [['once', 30000], ['every', 900000]]);
  handlers.visibilitychange();
  assert.equal(srv.calls.length, 0, 'verdeckt: nicht');
  doc.visibilityState = 'visible';
  handlers.visibilitychange();
  await new Promise((r) => setImmediate(r));
  handlers.online();
  await new Promise((r) => setImmediate(r));
  assert.equal(srv.calls.length, 2);
});
