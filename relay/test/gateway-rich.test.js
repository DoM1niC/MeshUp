'use strict';

/**
 * P7 (Bridge-Link 1.3, rich.v1): Standort mit Name, Adresse und Live-Kennung, Kontakte (vCard), Termine (iCalendar),
 * Umfragen und Stimmen in beide Richtungen – Übersetzung NetContent ⇄ Payload und der Weg durch das Gateway mit
 * simulierter Bridge (fake-bridge.js) und simuliertem App-Gerät (sim-device.js).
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
const { FakeBridge } = require('./fake-bridge');
const { SimDevice, signedList, APP_FEATURES, NETWORKS } = require('./sim-device');

const wait = (ms) => new Promise((r) => setTimeout(r, ms));
const sha = (s) => crypto.createHash('sha256').update(s).digest('hex');
const VCARD = 'BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Erika Mustermann\r\nTEL;TYPE=CELL:+49 170 1234567\r\nEND:VCARD\r\n';
const ICS = 'BEGIN:VCALENDAR\r\nVERSION:2.0\r\nBEGIN:VEVENT\r\nUID:x\r\nDTSTART;TZID=Europe/Berlin:20261010T180000\r\nSUMMARY:Grillen\\, mit Salat\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n';

async function until(cond, timeoutMs = 4000, what = 'Bedingung') {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (await cond()) return;
    await wait(20);
  }
  throw new Error(`${what} nicht erfüllt`);
}

test('NetContent → Payload: Standort mit Name, Adresse und Live-Kennung statt Text, Kontakte, Termin, Stimme', () => {
  const ev = { eventId: '$e:x', at: 5, chatId: '!c:x' };
  // Der Fehlerbericht: ein Standort wurde zur Textblase „📍 Standort: …“. Jetzt: nur der Standort, ohne Text.
  const loc = translate.contentToPayload({ ...ev, inner: { type: 'msg', location: { lat: 50.95265, lon: 13.96065, name: 'Zwinger', address: 'Theaterplatz 1' } } }).inner;
  assert.deepEqual(loc, { $type: 'msg', id: '$e:x', sentAt: 5, text: null, location: { lat: 50.95265, lon: 13.96065, name: 'Zwinger', address: 'Theaterplatz 1' } });
  const back = payload.decodePayload(payload.encodePayload(loc));
  assert.deepEqual([back.location.name, back.location.address, back.location.liveInNetwork], ['Zwinger', 'Theaterplatz 1', false]);
  const live = translate.contentToPayload({ ...ev, inner: { type: 'msg', text: 'Bin unterwegs', location: { lat: 1.5, lon: 2.5, accuracy: 12, live: true } } }).inner;
  assert.deepEqual([live.text, live.location.liveInNetwork, live.location.accuracy, live.location.liveUntil], ['Bin unterwegs', true, 12, undefined]);
  assert.equal(payload.decodePayload(payload.encodePayload(live)).location.liveInNetwork, true);
  // Kontakte und Termin: Karte im eigenen Feld, lesbarer Text für Apps ohne Karten.
  const card = translate.contentToPayload({ ...ev, inner: { type: 'msg', vcard: VCARD } }).inner;
  assert.deepEqual([card.vcard, card.text], [VCARD, '👤 Erika Mustermann']);
  const cal = translate.contentToPayload({ ...ev, inner: { type: 'msg', ics: ICS } }).inner;
  assert.deepEqual([cal.ics, cal.text], [ICS, '📅 Grillen, mit Salat – 10.10.2026, 18:00']);
  assert.equal(payload.decodePayload(payload.encodePayload(cal)).ics, ICS);
  // Stimme: Options-IDs des Netzes → Index; ohne bekannte Umfrage nichts.
  const pollIds = (id) => (id === '$poll:x' ? [sha('Ja'), sha('Nein')] : null);
  const vote = translate.contentToPayload({ ...ev, inner: { type: 'vote', pollId: '$poll:x', choices: [sha('Nein'), 'unbekannt'] } }, null, { pollIds }).inner;
  assert.deepEqual(vote, { $type: 'vote', pollId: '$poll:x', choices: [1], at: 5 });
  assert.deepEqual(payload.decodePayload(payload.encodePayload(vote)).choices, [1]);
  assert.deepEqual(translate.contentToPayload({ ...ev, inner: { type: 'vote', pollId: '$other:x', choices: ['a'] } }, null, { pollIds }), { inner: null, notice: null });
  // Live-Standort ohne Rohdaten: Hinweis mit eigener Art, die App übersetzt ihn.
  assert.deepEqual(translate.contentToPayload({ ...ev, inner: { type: 'notice', kind: 'live_location', text: 'Bin unterwegs' } }).notice, { kind: 'live_location', text: 'Bin unterwegs' });
  // Kompatibilitätsmodus beschreibt alles lesbar.
  assert.equal(translate.messageText({ location: { lat: 1, lon: 2, name: 'Zwinger' } }), '📍 Standort: Zwinger – 1.00000, 2.00000');
  assert.equal(translate.messageText({ vcard: VCARD }), '👤 Erika Mustermann');
});

test('Payload → NetContent: Umfrage mit IDs, Grenzen und ohne Laufzeit, Stimme, Karten nur mit rich.v1, kein Live-Standort', () => {
  const poll = translate.payloadToContent({ $type: 'msg', id: 'm', sentAt: 1, text: 'Wann?', poll: { options: ['Mo', 'Di', 'Mi'], multiple: true } });
  assert.deepEqual(poll, { type: 'msg', text: 'Wann?', poll: { options: [{ id: '1', text: 'Mo' }, { id: '2', text: 'Di' }, { id: '3', text: 'Mi' }], maxSelections: 3 } });
  assert.equal(translate.payloadToContent({ $type: 'msg', id: 'm', sentAt: 1, text: 'Ja?', poll: { options: ['Ja', 'Nein'], multiple: false } }).poll.maxSelections, 1);
  assert.throws(() => translate.payloadToContent({ $type: 'msg', id: 'm', sentAt: 1, text: 'Q', poll: { options: ['a', 'b'], endsAt: 99 } }), translate.Unsupported);
  const many = Array.from({ length: 13 }, (_, i) => `O${i}`);
  assert.throws(() => translate.payloadToContent({ $type: 'msg', id: 'm', sentAt: 1, text: 'Q', poll: { options: many } }), translate.Unsupported);
  assert.throws(() => translate.payloadToContent({ $type: 'msg', id: 'm', sentAt: 1, text: 'Q', poll: { options: ['a', 'x'.repeat(101)] } }), translate.Unsupported);
  const pollIds = (id) => (id === '$p:x' ? ['1', '2', '3'] : null);
  assert.deepEqual(translate.payloadToContent({ $type: 'vote', pollId: '$p:x', choices: [2, 0], at: 3 }, null, { pollIds }), { type: 'vote', pollId: '$p:x', choices: ['3', '1'] });
  assert.deepEqual(translate.payloadToContent({ $type: 'vote', pollId: '$p:x', choices: [], at: 3 }, null, { pollIds }), { type: 'vote', pollId: '$p:x', choices: [] });
  assert.throws(() => translate.payloadToContent({ $type: 'vote', pollId: '$?', choices: [0], at: 3 }, null, { pollIds }), translate.Unsupported);
  assert.throws(() => translate.payloadToContent({ $type: 'msg', id: 'm', sentAt: 1, text: '👤 Erika', vcard: VCARD }), translate.Unsupported);
  assert.deepEqual(translate.payloadToContent({ $type: 'msg', id: 'm', sentAt: 1, text: '👤 Erika', vcard: VCARD, replyTo: '$r' }, null, { rich: true }), { type: 'msg', vcard: VCARD, replyTo: '$r' });
  assert.deepEqual(translate.payloadToContent({ $type: 'msg', id: 'm', sentAt: 1, text: '📅 Grillen', ics: ICS }, null, { rich: true }), { type: 'msg', ics: ICS });
  assert.deepEqual(translate.payloadToContent({ $type: 'msg', id: 'm', sentAt: 1, location: { lat: 1.5, lon: 2.5, accuracy: 7 } }), { type: 'msg', location: { lat: 1.5, lon: 2.5, accuracy: 7 } });
  assert.throws(() => translate.payloadToContent({ $type: 'msg', id: 'm', sentAt: 1, location: { lat: 1.5, lon: 2.5, liveUntil: 99 } }), translate.Unsupported);
});

test('Durch das Gateway: Umfrage und Stimmen in beide Richtungen, Kontakte, Termin und Standort senden', async (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gw-rich-${process.pid}-`));
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const socketPath = path.join(dir, 'link.sock');
  const bridge = new FakeBridge({ socketPath });
  bridge.features.push('rich.v1');
  await bridge.listen();
  const gw = new Gateway({ dataDir: path.join(dir, 'gw'), nodes: [`127.0.0.1:${port}`], bridgeSocket: socketPath, name: 'Test-Bridge', compat: false, wakeInsecure: true, log: () => {} });
  await gw.start();
  const devices = [];
  t.after(async () => {
    for (const d of devices) d.close();
    await gw.stop();
    bridge.close();
    relay.close();
    fs.rmSync(dir, { recursive: true, force: true });
  });
  await until(() => gw.bridge.connected, 3000, 'Bridge-Link');
  const { chatId, ghostId } = bridge.setupDm();
  const aKeys = KeyPair.generate();
  const a = new SimDevice({ keys: aKeys, name: 'A', features: APP_FEATURES | NETWORKS, list: signedList(aKeys, 1, [{ keys: KeyPair.generate() }]), listVersion: 1 });
  devices.push(a);
  await a.connectRelay(port, [gw.myKey]);
  a.connectTo(gw.myKey);
  await a.waitLink();
  const r = gw.startPairing();
  a.send(gw.myKey, { $type: 'net-pair', secret: Buffer.from(r.bridge.match(/s=([A-Za-z0-9_-]+)/)[1], 'base64url'), name: 'A' });
  await a.waitFor((p) => p.$type === 'net-result' && p.id === 'net-pair' && p.ok, 4000, 'Kopplung');
  const hello = (await a.waitFor((p) => p.$type === 'net-hello')).payload;
  assert.ok(hello.features.includes('rich.v1'), 'rich.v1 im NetHello');

  // 1) Umfrage aus WhatsApp (Options-IDs = sha256 der Antwort) und eine Stimme dazu.
  const pollId = `$poll${crypto.randomBytes(4).toString('hex')}:bridge.meshup.invalid`;
  bridge.emitDurable('net.event', { network: 'whatsapp', chatId, eventId: pollId, sender: ghostId, at: Date.now(),
    inner: { type: 'msg', text: 'Pizza?', poll: { maxSelections: 1, options: [{ id: sha('Ja'), text: 'Ja' }, { id: sha('Nein'), text: 'Nein' }] } } });
  const pollEv = await a.waitFor((p) => p.$type === 'net-ev' && p.eventId === pollId, 4000, 'Umfrage');
  const pollMsg = payload.decodePayload(pollEv.payload.inner);
  assert.deepEqual([pollMsg.text, pollMsg.poll.options, pollMsg.poll.multiple], ['Pizza?', ['Ja', 'Nein'], false]);
  bridge.emitDurable('net.event', { network: 'whatsapp', chatId, eventId: `$v1:bridge.meshup.invalid`, sender: ghostId, at: Date.now(), inner: { type: 'vote', pollId, choices: [sha('Nein')] } });
  const voteEv = await a.waitFor((p) => p.$type === 'net-ev' && p.eventId === '$v1:bridge.meshup.invalid', 4000, 'Stimme');
  assert.deepEqual(payload.decodePayload(voteEv.payload.inner), { $type: 'vote', pollId, choices: [1], groupId: null, at: voteEv.payload.at });

  // 2) Abstimmen aus MeshUp: Index → Options-ID.
  const send = (txn, inner) => a.send(gw.myKey, { $type: 'net-send', chatId, txn, inner: payload.encodePayload(inner) });
  const sentInner = (txn) => JSON.parse(JSON.stringify(bridge.sent.find((s) => s.txn === txn).inner));
  send('txn-vote', { $type: 'vote', pollId, choices: [0], at: Date.now() });
  await until(() => bridge.sent.some((s) => s.txn === 'txn-vote'), 3000, 'Stimme an die Bridge');
  assert.deepEqual(sentInner('txn-vote'), { type: 'vote', pollId, choices: [sha('Ja')] });

  // 3) Eigene Umfrage; danach eine Stimme aus WhatsApp darauf (IDs „1“…„n“) und die eigene Stimme.
  send('txn-poll', { $type: 'msg', id: 'txn-poll', sentAt: Date.now(), text: 'Wann?', poll: { options: ['Mo', 'Di'], multiple: true } });
  await until(() => bridge.sent.some((s) => s.txn === 'txn-poll'), 3000, 'Umfrage an die Bridge');
  assert.deepEqual(sentInner('txn-poll').poll, { options: [{ id: '1', text: 'Mo' }, { id: '2', text: 'Di' }], maxSelections: 2 });
  const echo = await a.waitFor((p) => p.$type === 'net-ev' && p.txn === 'txn-poll' && p.fromMe, 4000, 'Echo der Umfrage');
  bridge.emitDurable('net.event', { network: 'whatsapp', chatId, eventId: '$v2:bridge.meshup.invalid', sender: ghostId, at: Date.now(), inner: { type: 'vote', pollId: echo.payload.eventId, choices: ['2'] } });
  const v2 = await a.waitFor((p) => p.$type === 'net-ev' && p.eventId === '$v2:bridge.meshup.invalid', 4000, 'Stimme auf die eigene Umfrage');
  assert.deepEqual(payload.decodePayload(v2.payload.inner).choices, [1]);
  send('txn-vote-own', { $type: 'vote', pollId: echo.payload.eventId, choices: [0, 1], at: Date.now() });
  await until(() => bridge.sent.some((s) => s.txn === 'txn-vote-own'), 3000, 'eigene Stimme');
  assert.deepEqual(sentInner('txn-vote-own').choices, ['1', '2']);

  // 4) Kontakte, Termin und Standort senden; Live-Standort wird abgelehnt (NetAck mit unsupported).
  send('txn-vcard', { $type: 'msg', id: 'txn-vcard', sentAt: Date.now(), text: '👤 Erika Mustermann', vcard: VCARD });
  send('txn-ics', { $type: 'msg', id: 'txn-ics', sentAt: Date.now(), text: '📅 Grillen', ics: ICS });
  send('txn-loc', { $type: 'msg', id: 'txn-loc', sentAt: Date.now(), location: { lat: 52.52, lon: 13.405, accuracy: 4.5 } });
  send('txn-live', { $type: 'msg', id: 'txn-live', sentAt: Date.now(), location: { lat: 52.52, lon: 13.405, liveUntil: Date.now() + 60000 } });
  await until(() => ['txn-vcard', 'txn-ics', 'txn-loc'].every((txn) => bridge.sent.some((s) => s.txn === txn)), 3000, 'Karten und Standort');
  assert.deepEqual(sentInner('txn-vcard'), { type: 'msg', vcard: VCARD });
  assert.deepEqual(sentInner('txn-ics'), { type: 'msg', ics: ICS });
  assert.deepEqual(sentInner('txn-loc'), { type: 'msg', location: { lat: 52.52, lon: 13.405, accuracy: 5 } });
  const nack = await a.waitFor((p) => p.$type === 'net-ack' && p.txn === 'txn-live', 4000, 'Ablehnung des Live-Standorts');
  assert.deepEqual([nack.payload.ok, nack.payload.error.code], [false, 'unsupported']);
  assert.ok(!bridge.sent.some((s) => s.txn === 'txn-live'));
  // Das Echo der Kontakte trägt die vCard wieder (für die anderen eigenen Geräte).
  const cardEcho = await a.waitFor((p) => p.$type === 'net-ev' && p.txn === 'txn-vcard' && p.fromMe, 4000, 'Echo der Kontakte');
  assert.equal(payload.decodePayload(cardEcho.payload.inner).vcard, VCARD);
});
