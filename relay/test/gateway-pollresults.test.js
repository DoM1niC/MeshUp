'use strict';

/**
 * Umfrageergebnisse über die Bridge (Bridge-Link 1.21, pollresults.v1) – für Netze, deren Stimmen nicht einzeln kommen
 * (Telegram, anonyme Umfragen):
 *
 *  - Das Gateway nennt pollresults.v1 im hello (Nebenversion 21) und im NetHello an die Geräte, sobald die Bridge es kann.
 *  - NetCommand „poll_results“ geht mit {chatId, eventId} unverändert an die Bridge; die Antwort {closed, totalVoters,
 *    answers [{id, voters, chosen}]} bekommt je Antwort den Index der Option, wie die App sie kennt (die Options-IDs merkt
 *    sich das Gateway aus dem net.event der Umfrage) – unbekannt -1.
 *  - Fehler der Bridge (not_found, not_logged_in) kommen mit Code und Text beim Gerät an.
 *  - Ohne pollresults.v1 bei der Bridge antwortet das Gateway selbst mit unsupported – der Befehl erreicht sie nie.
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
const { requiredFeature } = require('../src/gateway/bridges');
const { FakeBridge, SERVER } = require('./fake-bridge');
const { SimDevice, signedList, APP_FEATURES, NETWORKS } = require('./sim-device');
const { decodePayload } = require('../src/mesh/payload');

const wait = (ms) => new Promise((r) => setTimeout(r, ms));
/** CBOR der Bridge liest Maps ohne Prototyp – für deepEqual als gewöhnliche Objekte. */
const plain = (x) => JSON.parse(JSON.stringify(x));
/** Inhalt eines NetEvent fürs Gerät (Payload.Message). */
const decodePayloadOf = (ev) => decodePayload(ev.inner);

async function until(cond, timeoutMs = 5000, what = 'Bedingung') {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (await cond()) return;
    await wait(20);
  }
  throw new Error(`${what} nicht erfüllt`);
}

test('translate.pollResults: Index über die Options-IDs, unbrauchbare Einträge fallen weg, Zahlen nie negativ', () => {
  const data = {
    closed: true,
    totalVoters: 7,
    answers: [
      { id: 'b', voters: 3, chosen: true },
      { id: 'a', voters: 4, chosen: false },
      { id: 'x', voters: -2 },
      { voters: 1 },
      null,
      { id: 5, voters: 2.7, chosen: 'ja' },
    ],
  };
  assert.deepEqual(translate.pollResults(data, ['a', 'b', '5']), {
    closed: true,
    totalVoters: 7,
    answers: [
      { id: 'b', index: 1, voters: 3, chosen: true },
      { id: 'a', index: 0, voters: 4, chosen: false },
      { id: 'x', index: -1, voters: 0, chosen: false },
      { id: '5', index: 2, voters: 2, chosen: false },
    ],
  });
  // Unbekannte Umfrage (Gateway hat die IDs vergessen): index -1, die App ordnet nach der Reihenfolge.
  assert.deepEqual(translate.pollResults({ totalVoters: 1, answers: [{ id: 'a', voters: 1, chosen: true }] }, null).answers, [{ id: 'a', index: -1, voters: 1, chosen: true }]);
  // Leere bzw. kaputte Antwort der Bridge: offen, niemand hat abgestimmt.
  assert.deepEqual(translate.pollResults(null), { closed: false, totalVoters: 0, answers: [] });
  assert.deepEqual(translate.pollResults({ closed: 'yes', totalVoters: 'viele', answers: 'keine' }), { closed: false, totalVoters: 0, answers: [] });
  assert.equal(translate.pollResults({ answers: Array.from({ length: 50 }, (_, i) => ({ id: String(i), voters: 1 })) }).answers.length, 32);
});

test('Formen wie in den Vektoren der Bridge (net-event-poll-telegram, result-poll-results): Index über die Options-IDs des Connectors', async (t) => {
  const dataDir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-pollvec-${process.pid}-`));
  t.after(() => fs.rmSync(dataDir, { recursive: true, force: true }));
  const gw = new Gateway({ dataDir, nodes: [], bridgeSocket: path.join(dataDir, 'link.sock'), log: () => {} });
  t.after(() => gw.owner.json.flush());
  const ev = {
    at: 1792900000000,
    chatId: '!dGVsZWdyYW0tZ3J1cHBl:bridge.meshup.invalid',
    eventId: '$dGVsZWdyYW0tdW1mcmFnZQ:bridge.meshup.invalid',
    inner: { poll: { maxSelections: 1, options: [{ id: 'MA', text: 'Ja' }, { id: 'MQ', text: 'Nein' }, { id: 'Mg', text: 'Vielleicht' }] }, text: 'Grillen am Samstag?', type: 'msg' },
    network: 'telegram',
  };
  const msg = decodePayloadOf(gw.netEventPayload(ev));
  assert.deepEqual(msg.poll.options, ['Ja', 'Nein', 'Vielleicht']);
  const data = { answers: [{ chosen: true, id: 'MA', voters: 4 }, { chosen: false, id: 'MQ', voters: 2 }, { chosen: false, id: 'Mg', voters: 1 }], closed: false, totalVoters: 7 };
  assert.deepEqual(translate.pollResults(data, gw.pollIds(ev.eventId)), {
    closed: false,
    totalVoters: 7,
    answers: [
      { id: 'MA', index: 0, voters: 4, chosen: true },
      { id: 'MQ', index: 1, voters: 2, chosen: false },
      { id: 'Mg', index: 2, voters: 1, chosen: false },
    ],
  });
});

test('Eigene Umfrage aus MeshUp: die IDs „1“…„n“ gelten nach dem net.ack auch unter der Ereignis-ID', async (t) => {
  const dataDir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-pollack-${process.pid}-`));
  t.after(() => fs.rmSync(dataDir, { recursive: true, force: true }));
  const gw = new Gateway({ dataDir, nodes: [], bridgeSocket: path.join(dataDir, 'link.sock'), log: () => {} });
  t.after(() => gw.owner.json.flush());
  gw.deliver = () => [];
  gw.bridges.mapIn = () => {};
  gw.rememberPoll('txn-1', { options: [{ id: '1', text: 'Pizza' }, { id: '2', text: 'Pasta' }] });
  await gw.onBridgeDurable(null, { t: 'net.ack', b: { chatId: '!tg', txn: 'txn-1', eventId: '$own', ok: true } });
  assert.deepEqual(gw.pollIds('$own'), ['1', '2']);
  assert.deepEqual(translate.pollResults({ totalVoters: 1, answers: [{ id: '2', voters: 1, chosen: true }] }, gw.pollIds('$own')).answers[0].index, 1);
  // Gescheitert bzw. ohne Umfrage: nichts.
  await gw.onBridgeDurable(null, { t: 'net.ack', b: { chatId: '!tg', txn: 'txn-2', eventId: '$x', ok: true } });
  assert.equal(gw.pollIds('$x'), null);
});

test('poll_results braucht pollresults.v1 bei der Bridge; das Gateway nennt es (Link und NetHello)', () => {
  assert.equal(requiredFeature('net.cmd', { cmd: 'poll_results', args: {} }), 'pollresults.v1');
  const { FEATURES, LINK_ONLY } = require('../src/gateway/bridgelink');
  assert.ok(FEATURES.includes('pollresults.v1'));
  assert.equal(LINK_ONLY.has('pollresults.v1'), false);
});

test('net-cmd poll_results: Ergebnis der Bridge mit Index an das fragende Gerät (ohne echte Bridge)', async (t) => {
  const dataDir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-pollres-${process.pid}-`));
  t.after(() => fs.rmSync(dataDir, { recursive: true, force: true }));
  const gw = new Gateway({ dataDir, nodes: [], bridgeSocket: path.join(dataDir, 'link.sock'), log: () => {} });
  t.after(() => gw.owner.json.flush());
  const sent = [];
  gw.deliver = (o) => {
    sent.push(o);
    return [];
  };
  gw.rememberPoll('$poll', { options: [{ id: 'o1', text: 'Ja' }, { id: 'o2', text: 'Nein' }] });
  const asked = [];
  gw.bridges.route = () => ({ name: 'main', sleeping: false });
  gw.requestVia = async (conn, type, body) => {
    asked.push({ type, body });
    return { closed: false, totalVoters: 3, answers: [{ id: 'o2', voters: 2, chosen: true }, { id: 'o1', voters: 1, chosen: false }] };
  };
  await gw.dispatch('A', { $type: 'net-cmd', id: 'pr-1', cmd: 'poll_results', args: JSON.stringify({ chatId: '!tg', eventId: '$poll' }) }, {});
  await until(() => sent.length, 2000, 'Antwort');
  assert.deepEqual(asked, [{ type: 'net.cmd', body: { cmd: 'poll_results', args: { chatId: '!tg', eventId: '$poll' } } }]);
  const r = sent.at(-1);
  assert.deepEqual(r.only, ['A']);
  assert.equal(r.forNet.$type, 'net-result');
  assert.equal(r.forNet.ok, true);
  assert.deepEqual(JSON.parse(r.forNet.data), {
    closed: false,
    totalVoters: 3,
    answers: [{ id: 'o2', index: 1, voters: 2, chosen: true }, { id: 'o1', index: 0, voters: 1, chosen: false }],
  });
});

test('poll_results darf verzögert kommen: das Gateway wartet bis zu 60 s darauf (andere Befehle wie bisher)', async (t) => {
  const dataDir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-pollslow-${process.pid}-`));
  t.after(() => fs.rmSync(dataDir, { recursive: true, force: true }));
  const gw = new Gateway({ dataDir, nodes: [], bridgeSocket: path.join(dataDir, 'link.sock'), log: () => {} });
  t.after(() => gw.owner.json.flush());
  const seen = [];
  const conn = { check: () => null, link: { request: async (type, body, opts) => seen.push([body.cmd, opts]) && {} } };
  gw.bridges.mapOut = (c, body) => body;
  gw.bridges.mapResult = (c, type, data) => data;
  await gw.requestVia(conn, 'net.cmd', { cmd: 'poll_results', args: { chatId: '!c', eventId: '$p' } });
  await gw.requestVia(conn, 'net.cmd', { cmd: 'contacts', args: {} });
  await gw.requestVia(conn, 'net.cmd', { cmd: 'poll_results', args: {} }, { timeoutMs: 5 });
  assert.deepEqual(seen, [['poll_results', { timeoutMs: 60000 }], ['contacts', undefined], ['poll_results', { timeoutMs: 5 }]]);
});

let seq = 0;

/** Gateway mit einer Telegram-Bridge (mit bzw. ohne pollresults.v1), Konto A gekoppelt, ein Einzelchat. */
async function setup(t, { feature = true } = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gw-pr-${process.pid}-${seq++}-`));
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const socketPath = path.join(dir, 'link.sock');
  const bridge = new FakeBridge({ socketPath, network: 'telegram', displayName: 'Telegram', login: 'tg-login-1' });
  if (feature) bridge.features.push('rich.v1', 'pollresults.v1');
  await bridge.listen();
  const gw = new Gateway({ dataDir: path.join(dir, 'gw'), nodes: [`127.0.0.1:${port}`], bridgeSocket: socketPath, name: 'Test-Bridge', compat: false, wakeInsecure: true, log: () => {} });
  await gw.start();
  await until(() => gw.bridge.connected, 3000, 'Bridge-Link');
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
  await a.connectRelay(port, [B]);
  a.connectTo(B);
  await a.waitLink();
  const secret = Buffer.from(gw.startPairing().bridge.match(/s=([A-Za-z0-9_-]+)/)[1], 'base64url');
  a.send(B, { $type: 'net-pair', secret, name: 'A' });
  await a.waitFor((p) => p.$type === 'net-result' && p.id === 'net-pair' && p.ok, 4000, 'Kopplung');
  const hello = (await a.waitFor((p) => p.$type === 'net-hello' && p.connected)).payload;
  const { chatId, ghostId } = bridge.setupDm({ ghostId: `@telegram_111:${SERVER}` });
  await until(() => gw.state.data.chats[chatId], 3000, 'Chat im Spiegel');
  return { gw, bridge, B, a, chatId, ghostId, hello };
}

const pollCmd = (ctx, id, args) => ctx.a.send(ctx.B, { $type: 'net-cmd', id, cmd: 'poll_results', args: JSON.stringify(args) });
const resultOf = async (ctx, id) => (await ctx.a.waitFor((p) => p.$type === 'net-result' && p.id === id, 4000, `Antwort ${id}`)).payload;

test('Durch das Gateway: Umfrage aus Telegram, poll_results mit Index der Antworten zurück', async (t) => {
  const ctx = await setup(t);
  const hello = ctx.bridge.hellos.at(-1);
  assert.ok(hello.features.includes('pollresults.v1'), 'Gateway nennt pollresults.v1');
  assert.ok(hello.minor >= 21, 'Gateway spricht mindestens 1.21');
  assert.ok(ctx.hello.features.includes('pollresults.v1'), 'pollresults.v1 im NetHello');

  // Eine anonyme Umfrage aus Telegram: die Options-IDs des Netzes merkt sich das Gateway.
  const eventId = `$${crypto.randomBytes(12).toString('base64url')}:${SERVER}`;
  ctx.bridge.emitDurable('net.event', {
    network: 'telegram', chatId: ctx.chatId, eventId, sender: ctx.ghostId, at: Date.now(),
    inner: { type: 'msg', text: 'Pizza oder Pasta?', poll: { options: [{ id: 'AA', text: 'Pizza' }, { id: 'AB', text: 'Pasta' }, { id: 'AC', text: 'Beides' }], maxSelections: 1 } },
  });
  await ctx.a.waitFor((p) => p.$type === 'net-ev' && p.eventId === eventId, 4000, 'Umfrage');

  const got = [];
  ctx.bridge.commands = {
    poll_results: (args) => {
      got.push(plain(args));
      return { closed: true, totalVoters: 5, answers: [{ id: 'AA', voters: 3, chosen: false }, { id: 'AB', voters: 0, chosen: false }, { id: 'AC', voters: 2, chosen: true }] };
    },
  };
  pollCmd(ctx, 'pr-1', { chatId: ctx.chatId, eventId });
  const r = await resultOf(ctx, 'pr-1');
  assert.equal(r.ok, true);
  assert.deepEqual(got, [{ chatId: ctx.chatId, eventId }], 'Befehl unverändert an die Bridge');
  assert.deepEqual(JSON.parse(r.data), {
    closed: true,
    totalVoters: 5,
    answers: [
      { id: 'AA', index: 0, voters: 3, chosen: false },
      { id: 'AB', index: 1, voters: 0, chosen: false },
      { id: 'AC', index: 2, voters: 2, chosen: true },
    ],
  });

  // Fehler der Bridge mit Code und deutscher Meldung.
  ctx.bridge.commands = { poll_results: () => ({ error: { code: 'not_found', message: 'Umfrage nicht gefunden', retryable: false } }) };
  pollCmd(ctx, 'pr-2', { chatId: ctx.chatId, eventId: '$weg' });
  const e = await resultOf(ctx, 'pr-2');
  assert.equal(e.ok, false);
  assert.equal(e.error.code, 'not_found');
  assert.equal(e.error.message, 'Umfrage nicht gefunden');
});

test('Bridge ohne pollresults.v1: das Gateway antwortet selbst mit unsupported, nichts geht an die Bridge', async (t) => {
  const ctx = await setup(t, { feature: false });
  assert.ok(!ctx.hello.features.includes('pollresults.v1'), 'kein pollresults.v1 im NetHello');
  pollCmd(ctx, 'old', { chatId: ctx.chatId, eventId: '$p' });
  const r = await resultOf(ctx, 'old');
  assert.equal(r.ok, false);
  assert.equal(r.error.code, 'unsupported');
  assert.match(r.error.message, /pollresults\.v1/);
  await wait(100);
  assert.ok(!ctx.bridge.requests.some((q) => q.t === 'net.cmd' && q.b.cmd === 'poll_results'), 'kein poll_results an die Bridge');
});
