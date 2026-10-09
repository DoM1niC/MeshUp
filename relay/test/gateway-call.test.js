'use strict';

/**
 * Anrufe in Netz-Chats (Bridge-Link 1.9, call.v1): NetContent „call“ → NetEvent.call – Übersetzung, Vektoren der Bridge und
 * der App, der Weg durch das Gateway mit simulierter Bridge (fake-bridge.js) und simuliertem App-Gerät (sim-device.js). Bisher
 * kam ein WhatsApp-Anruf nur als englischer Hinweis an („Incoming call. Use the WhatsApp app to answer.“).
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { KeyPair } = require('../src/noise');
const { Relay } = require('../src/relay');
const { Gateway } = require('../src/gateway/gateway');
const translate = require('../src/gateway/translate');
const payload = require('../src/mesh/payload');
const cbor = require('../src/mesh/cbor');
const { FakeBridge } = require('./fake-bridge');
const { SimDevice, signedList, APP_FEATURES, NETWORKS } = require('./sim-device');

const wait = (ms) => new Promise((r) => setTimeout(r, ms));
const SERVER = 'bridge.meshup.invalid';

async function until(cond, timeoutMs = 4000, what = 'Bedingung') {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (await cond()) return;
    await wait(20);
  }
  throw new Error(`${what} nicht erfüllt`);
}

test('callInfo: nur bekannte Zustände, Dauer nur bei „beendet“, keine Standardwerte', () => {
  assert.deepEqual(translate.callInfo({ id: 'C1', state: 'ended', startedAt: 5, durationMs: 151000, elsewhere: true, reason: 'x' }), {
    id: 'C1', state: 'ended', startedAt: 5, durationMs: 151000, elsewhere: true,
  });
  assert.deepEqual(translate.callInfo({ id: 'C2', state: 'missed', video: true, group: false, durationMs: 9 }), { id: 'C2', state: 'missed', video: true });
  // In MeshUp geführt (call.v2): here bleibt, false fällt weg.
  assert.deepEqual(translate.callInfo({ id: 'C5', state: 'ended', durationMs: 151000, here: true }), { id: 'C5', state: 'ended', durationMs: 151000, here: true });
  assert.deepEqual(translate.callInfo({ id: 'C6', state: 'missed', here: false }), { id: 'C6', state: 'missed' });
  // Unsinnige Dauer fällt weg, der Anruf bleibt.
  assert.deepEqual(translate.callInfo({ id: 'C3', state: 'ended', durationMs: 90 * 24 * 3600 * 1000 }), { id: 'C3', state: 'ended' });
  for (const bad of [null, {}, { id: 'C4' }, { id: 'C4', state: 'connected' }, { id: '', state: 'missed' }, { id: 'mit Leerzeichen', state: 'missed' }, { id: 'x'.repeat(129), state: 'missed' }]) {
    assert.equal(translate.callInfo(bad), null, JSON.stringify(bad));
  }
});

test('Lesbare Zeilen für ältere Apps und den Kompatibilitätsmodus', () => {
  const t = (state, extra = {}, fromMe = false) => translate.callText({ id: 'C', state, ...extra }, fromMe);
  assert.equal(t('ringing'), 'Eingehender Sprachanruf');
  assert.equal(t('ringing', { video: true }), 'Eingehender Videoanruf');
  assert.equal(t('accepted_elsewhere', { elsewhere: true }), 'Sprachanruf · am Handy angenommen');
  assert.equal(t('ended', { elsewhere: true, durationMs: 151000 }), 'Sprachanruf · am Handy angenommen · 2:31');
  assert.equal(t('ended', { video: true, durationMs: 151000 }), 'Videoanruf · 2:31');
  assert.equal(t('missed'), 'Verpasster Sprachanruf');
  assert.equal(t('missed', { group: true, video: true }), 'Verpasster Gruppenanruf');
  assert.equal(t('missed', {}, true), 'Sprachanruf · keine Antwort');
  assert.equal(t('rejected', { elsewhere: true }), 'Sprachanruf · am Handy abgelehnt');
  assert.equal(t('rejected', {}, true), 'Sprachanruf abgelehnt');
  assert.equal(t('failed'), 'Sprachanruf fehlgeschlagen');
  assert.equal(translate.describeContent({ type: 'call', call: { id: 'C', state: 'missed', video: true } }), '📞 Verpasster Videoanruf');
  // In MeshUp geführt (call.v2): „in MeshUp“ statt „am Handy“, mit dem Netz davor, wenn es bekannt ist.
  const h = (state, extra = {}, fromMe = false, network = 'whatsapp') => translate.callText({ id: 'C', state, here: true, ...extra }, fromMe, network);
  assert.equal(h('ended', { durationMs: 151000 }), 'WhatsApp-Anruf in MeshUp · 2:31');
  assert.equal(h('ended', { durationMs: 151000 }, false, ''), 'Sprachanruf in MeshUp · 2:31');
  assert.equal(h('ended', { video: true, durationMs: 61000 }), 'WhatsApp-Videoanruf in MeshUp · 1:01');
  assert.equal(h('ended', { durationMs: 151000 }, true), 'WhatsApp-Anruf in MeshUp · 2:31');
  assert.equal(h('ringing', {}, true), 'WhatsApp-Anruf aus MeshUp');
  assert.equal(h('ringing'), 'Eingehender Sprachanruf');
  assert.equal(h('accepted_elsewhere'), 'WhatsApp-Anruf in MeshUp angenommen');
  assert.equal(h('rejected'), 'WhatsApp-Anruf in MeshUp abgelehnt');
  assert.equal(h('rejected', {}, true), 'Sprachanruf abgelehnt');
  assert.equal(h('failed', {}, true), 'WhatsApp-Anruf in MeshUp fehlgeschlagen');
  assert.equal(h('missed'), 'Verpasster Sprachanruf');
  assert.equal(translate.describeContent({ type: 'call', call: { id: 'C', state: 'ended', here: true, durationMs: 5000 } }, false, 'whatsapp'), '📞 WhatsApp-Anruf in MeshUp · 0:05');
  assert.equal(translate.describeContent({ type: 'call' }), '📞 Anruf');
});

test('Wie Bridge und App: Anruf-Vektoren der Bridge ergeben Byte für Byte die NetEvents aus Payload.kt', () => {
  const B = require('./vectors/bridge-link.json');
  const K = require('./vectors/kotlin.json');
  const bridgeEvent = (name) => {
    const env = cbor.decode(Buffer.from(B.find((v) => v.name === name).hex, 'hex'));
    return env.b;
  };
  const kotlin = (name) => K.payloads.find((v) => v.name === name).hex;
  // So baut gateway.js das NetEvent (netEventPayload), erstes Ereignis eines Anrufs mit Hinweis.
  const toDevice = (ev, withNotice) => {
    const { inner, notice, call } = translate.contentToPayload(ev);
    return {
      $type: 'net-ev', chatId: ev.chatId, eventId: ev.eventId, sender: ev.sender, at: ev.at || 0, network: ev.network || '', login: ev.login ?? null,
      fromMe: !!ev.fromMe, txn: ev.txn ?? null, inner, notice: withNotice ? notice : null, silent: !!ev.silent, call: call || null,
    };
  };
  const ended = bridgeEvent('net-event-call-ended');
  assert.equal(ended.inner.type, 'call');
  assert.equal(payload.encodePayload(toDevice(ended, true)).toString('hex'), kotlin('net-ev-call-ended'));
  const missed = bridgeEvent('net-event-call-missed-video');
  assert.equal(payload.encodePayload(toDevice(missed, false)).toString('hex'), kotlin('net-ev-call-missed-video'));
  // Und zurück, wie die App es liest.
  const back = payload.decodePayload(Buffer.from(kotlin('net-ev-call-ended'), 'hex'));
  // here (call.v2, Bridge-Link 1.15) fehlt in den Bytes und liest sich als false.
  assert.deepEqual(back.call, { id: '4F2A9C61E07B3D58A1C9E2F4B6D80A13', state: 'ended', video: false, group: false, startedAt: 1791200000000, durationMs: 151000, elsewhere: true, here: false });
  // Alle Anruf-Vektoren der Bridge taugen (eigener Anruf, Gruppe, klingelt …).
  for (const v of B.filter((x) => x.name.startsWith('net-event-call-'))) {
    const ev = cbor.decode(Buffer.from(v.hex, 'hex')).b;
    assert.ok(translate.callInfo(ev.inner.call), v.name);
  }
});

async function setup(t, { call = true, compat = false } = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gw-call-${process.pid}-`));
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const socketPath = path.join(dir, 'link.sock');
  const bridge = new FakeBridge({ socketPath });
  if (call) bridge.features.push('call.v1');
  await bridge.listen();
  const gw = new Gateway({ dataDir: path.join(dir, 'gw'), nodes: [`127.0.0.1:${port}`], bridgeSocket: socketPath, name: 'Test-Bridge', compat, wakeInsecure: true, log: () => {} });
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
  // Was das Gateway weckt: nur verpasste Anrufe.
  const woke = [];
  const deliver = gw.deliver.bind(gw);
  gw.deliver = (o) => {
    if (o.forNet?.call) woke.push([o.forNet.call.state, o.wake]);
    return deliver(o);
  };
  return { gw, bridge, a, chatId, ghostId, hello, woke };
}

test('Durch das Gateway: ein Anruf in seinen Zuständen, Hinweis nur am ersten, nur „verpasst“ weckt', async (t) => {
  const { bridge, a, chatId, ghostId, hello, woke } = await setup(t);
  assert.ok(hello.features.includes('call.v1'), 'call.v1 im NetHello');
  assert.ok(bridge.hellos.at(-1).features.includes('call.v1'), 'Gateway nennt call.v1');
  assert.ok(bridge.hellos.at(-1).minor >= 9, 'Gateway spricht mindestens 1.9');

  const started = Date.now();
  const emit = (eventId, call, extra = {}) =>
    bridge.emitDurable('net.event', { network: 'whatsapp', login: '4935017672414', chatId, eventId, sender: ghostId, at: Date.now(), inner: { type: 'call', call: { id: 'C1', startedAt: started, ...call } }, ...extra });
  const got = (eventId, what) => a.waitFor((p) => p.$type === 'net-ev' && p.eventId === eventId, 4000, what);

  emit(`$ring:${SERVER}`, { state: 'ringing' }, { silent: true });
  const ring = (await got(`$ring:${SERVER}`, 'klingelt')).payload;
  assert.deepEqual(ring.call, { id: 'C1', state: 'ringing', video: false, group: false, startedAt: started, durationMs: 0, elsewhere: false, here: false });
  assert.equal(ring.inner, null);
  assert.equal(ring.silent, true);
  assert.deepEqual(ring.notice, { kind: 'call', text: 'Eingehender Sprachanruf' }, 'Hinweis für ältere Apps am ersten Ereignis');

  emit(`$acc:${SERVER}`, { state: 'accepted_elsewhere', elsewhere: true }, { silent: true });
  const acc = (await got(`$acc:${SERVER}`, 'am Handy angenommen')).payload;
  assert.equal(acc.call.state, 'accepted_elsewhere');
  assert.equal(acc.notice, null, 'kein zweiter Hinweis');

  emit(`$end:${SERVER}`, { state: 'ended', elsewhere: true, durationMs: 151000 }, { silent: true });
  const end = (await got(`$end:${SERVER}`, 'beendet')).payload;
  assert.equal(end.call.durationMs, 151000);
  assert.equal(end.notice, null);

  // Ein verpasster Videoanruf: weckt, mit eigenem Hinweis (anderer Anruf).
  bridge.emitDurable('net.event', { network: 'whatsapp', chatId, eventId: `$miss:${SERVER}`, sender: ghostId, at: Date.now(), inner: { type: 'call', call: { id: 'C2', state: 'missed', video: true, reason: 'timeout' } } });
  const miss = (await got(`$miss:${SERVER}`, 'verpasst')).payload;
  assert.equal(miss.silent, false);
  assert.deepEqual(miss.notice, { kind: 'call', text: 'Verpasster Videoanruf' });
  // Eigener Anruf vom Handy: still, vom Besitzer.
  bridge.emitDurable('net.event', { network: 'whatsapp', chatId, eventId: `$own:${SERVER}`, sender: bridge.owner, fromMe: true, silent: true, at: Date.now(), inner: { type: 'call', call: { id: 'C3', state: 'ended', durationMs: 12000 } } });
  const own = (await got(`$own:${SERVER}`, 'eigener Anruf')).payload;
  assert.equal(own.fromMe, true);
  assert.deepEqual(own.notice, { kind: 'call', text: 'Sprachanruf · 0:12' });
  // Kaputter Anruf: weder Anruf noch Hinweis.
  bridge.emitDurable('net.event', { network: 'whatsapp', chatId, eventId: `$bad:${SERVER}`, sender: ghostId, at: Date.now(), inner: { type: 'call', call: { id: 'C4', state: 'connected' } } });
  const bad = (await got(`$bad:${SERVER}`, 'kaputter Anruf')).payload;
  assert.equal(bad.call, null);
  assert.equal(bad.notice, null);
  // In MeshUp geführt (call.v2): here kommt mit, der Hinweis für ältere Apps sagt es.
  bridge.emitDurable('net.event', { network: 'whatsapp', chatId, eventId: `$here:${SERVER}`, sender: ghostId, silent: true, at: Date.now(), inner: { type: 'call', call: { id: 'C5', state: 'ended', here: true, durationMs: 151000 } } });
  const here = (await got(`$here:${SERVER}`, 'in MeshUp geführt')).payload;
  assert.equal(here.call.here, true);
  assert.deepEqual(here.notice, { kind: 'call', text: 'WhatsApp-Anruf in MeshUp · 2:31' });

  assert.deepEqual(woke.slice(0, 5), [['ringing', false], ['accepted_elsewhere', false], ['ended', false], ['missed', true], ['ended', false]]);
});

test('Kompatibilitätsmodus: ein verpasster Anruf als lesbare Zeile', async (t) => {
  const { bridge, gw, chatId, ghostId } = await setup(t, { compat: true });
  const lines = [];
  const show = gw.compat.show.bind(gw.compat);
  gw.compat.show = (ev, chat, body, wake, replyTo) => {
    lines.push(body);
    return show(ev, chat, body, wake, replyTo);
  };
  bridge.emitDurable('net.event', { network: 'whatsapp', chatId, eventId: `$ring2:${SERVER}`, sender: ghostId, silent: true, at: Date.now(), inner: { type: 'call', call: { id: 'K1', state: 'ringing' } } });
  bridge.emitDurable('net.event', { network: 'whatsapp', chatId, eventId: `$miss2:${SERVER}`, sender: ghostId, at: Date.now(), inner: { type: 'call', call: { id: 'K1', state: 'missed' } } });
  await until(() => lines.length > 0, 4000, 'Zeile im Kompatibilitätsmodus');
  await wait(200);
  assert.deepEqual(lines, ['📞 Verpasster Sprachanruf'], 'Stilles (klingelt) zeigt der Kompatibilitätsmodus nicht');
});
