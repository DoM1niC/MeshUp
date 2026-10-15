'use strict';

/**
 * Einzelteile des Bridge-Gateways ohne Netz: Übersetzung NetContent ⇄ Payload, Kopplungscode aus Text, Weckrufe
 * (Abstand, erlaubte Adressen), Warteschlange (Verschlüsselung, Grenzen, Neustart), Ziele im Kompatibilitätsmodus.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const crypto = require('node:crypto');
const translate = require('../src/gateway/translate');
const { secretFromText, links, Pairing } = require('../src/gateway/pairing');
const { Waker } = require('../src/gateway/waker');
const { EnvelopeQueue } = require('../src/gateway/queue');
const { Compat } = require('../src/gateway/compat');
const payload = require('../src/mesh/payload');

const tmp = () => fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gw-parts-${process.pid}-`));

test('NetContent → Payload: Text, Antwort, Umfrage, Bearbeiten, Reaktion, Timer, Hinweise', () => {
  const ev = { eventId: '$e:x', at: 5, chatId: '!c:x' };
  const msg = translate.contentToPayload({ ...ev, inner: { type: 'msg', text: 'Hallo', replyTo: '$o:x', forwarded: true, expiresInMs: 86400000 } }).inner;
  assert.deepEqual(msg, { $type: 'msg', id: '$e:x', sentAt: 5, text: 'Hallo', replyTo: '$o:x', forwarded: true, expiresInMs: 86400000 });
  // In MeshUp kodierbar.
  assert.equal(payload.decodePayload(payload.encodePayload(msg)).text, 'Hallo');
  const poll = translate.contentToPayload({ ...ev, inner: { type: 'msg', text: 'Klappt es?', poll: { maxSelections: 1, options: [{ id: '1', text: 'Ja' }, { id: '2', text: 'Nein' }] } } }).inner;
  assert.deepEqual(poll.poll, { options: ['Ja', 'Nein'], multiple: false });
  const voice = translate.contentToPayload({ ...ev, inner: { type: 'msg', media: { kind: 'audio', voice: true, durationMs: 3006, uri: 'mxc://x/d' } } }).inner;
  assert.equal(voice.text, '🎤 Sprachnachricht (0:03)');
  const image = translate.contentToPayload({ ...ev, inner: { type: 'msg', text: 'Urlaub', media: { kind: 'image', uri: 'mxc://x/d' } } }).inner;
  assert.equal(image.text, '📷 Bild – Urlaub');
  assert.deepEqual(translate.contentToPayload({ ...ev, inner: { type: 'edit', id: '$o:x', text: 'neu', editedAt: 9 } }).inner, { $type: 'edit', id: '$o:x', text: 'neu', editedAt: 9 });
  assert.deepEqual(translate.contentToPayload({ ...ev, inner: { type: 'react', messageId: '$o:x' } }).inner, { $type: 'react', messageId: '$o:x', emoji: '', at: 5 });
  // Ohne Ziel (zurückgenommene Reaktion einer älteren Bridge): nichts – sonst scheiterte das Kodieren.
  assert.deepEqual(translate.contentToPayload({ ...ev, inner: { type: 'react' } }), { inner: null, notice: null });
  assert.deepEqual(translate.contentToPayload({ ...ev, inner: { type: 'timer', disappearingMs: 604800000 } }).inner, { $type: 'timer', disappearingMs: 604800000, at: 5 });
  assert.deepEqual(translate.contentToPayload({ ...ev, inner: { type: 'notice', kind: 'call', text: 'Anruf' } }), { inner: null, notice: { kind: 'call', text: 'Anruf' } });
  // Status (P6): Payload.Story; ein Status, dessen Medium sich nicht vorbereiten ließ, bleibt ein Hinweis.
  assert.equal(translate.contentToPayload({ ...ev, inner: { type: 'story', text: 'S' } }).inner.$type, 'story');
  assert.equal(translate.contentToPayload({ ...ev, inner: { type: 'story', media: { kind: 'image', uri: 'mxc://x/d' } } }).notice.kind, 'story');
  assert.equal(translate.describeContent({ type: 'timer', disappearingMs: 86400000 }), '⏱ Verschwindende Nachrichten: 24 Stunden');
  assert.equal(translate.networkLabel('whatsapp'), 'WA');
  assert.equal(translate.networkLabel('matrix'), 'Matrix');
});

test('Payload → NetContent: Text, Bearbeiten, Löschen, Reaktion; Medien noch nicht', () => {
  assert.deepEqual(translate.payloadToContent({ $type: 'msg', id: 'm', sentAt: 1, text: 'Hi', replyTo: '$o:x', location: null }), { type: 'msg', text: 'Hi', replyTo: '$o:x' });
  assert.deepEqual(translate.payloadToContent({ $type: 'msg', id: 'm', sentAt: 1, location: { lat: 1.5, lon: 2.5 } }), { type: 'msg', location: { lat: 1.5, lon: 2.5 } });
  assert.deepEqual(translate.payloadToContent({ $type: 'edit', id: '$e', text: 't', editedAt: 3 }), { type: 'edit', id: '$e', text: 't', editedAt: 3 });
  assert.deepEqual(translate.payloadToContent({ $type: 'delete', ids: ['$e'] }), { type: 'delete', ids: ['$e'] });
  assert.deepEqual(translate.payloadToContent({ $type: 'react', messageId: '$e', emoji: '👍', at: 4 }), { type: 'react', messageId: '$e', emoji: '👍', at: 4 });
  assert.throws(() => translate.payloadToContent({ $type: 'msg', id: 'm', sentAt: 1, image: Buffer.alloc(3) }), translate.Unsupported);
  assert.throws(() => translate.payloadToContent({ $type: 'profile', name: 'x', version: 1 }), translate.Unsupported);
});

test('Kopplungscode: aus „/pair …“, aus dem eingefügten Link oder allein; Links im richtigen Format', () => {
  const secret = crypto.randomBytes(16);
  const code = secret.toString('base64url');
  assert.deepEqual(secretFromText(`/pair ${code}`), secret);
  assert.deepEqual(secretFromText(`  /koppeln ${code} `), secret);
  assert.deepEqual(secretFromText(`meshup://bridge?k=abc&s=${code}&n=x&v=1`), secret);
  assert.deepEqual(secretFromText(code), secret);
  assert.equal(secretFromText(`Hallo ${code} du`), null);
  assert.equal(secretFromText('/pair zu-kurz'), null);
  const l = links({ bridgeKey: Buffer.alloc(32, 1), secret, addresses: ['mesh-node1.3xd.eu:47480'], name: 'Meine Bridge' });
  assert.equal(l.bridge, `meshup://bridge?k=${Buffer.alloc(32, 1).toString('base64url')}&s=${code}&a=mesh-node1.3xd.eu%3A47480&n=Meine%20Bridge&v=1`);
  assert.equal(l.code, `/pair ${code}`);
  // Ablauf und Fehlversuche.
  let now = 1000;
  const dir = tmp();
  const p = new Pairing(path.join(dir, 'pairing.json'), { now: () => now });
  const { secret: s1 } = p.start({ ttlMs: 60000 });
  for (let i = 0; i < 4; i++) assert.equal(p.verify(crypto.randomBytes(16)).ok, false);
  assert.equal(p.verify(s1).ok, true);
  assert.equal(p.verify(s1).ok, false, 'verbraucht');
  const { secret: s2 } = p.start({ ttlMs: 60000 });
  now += 61000;
  assert.equal(p.verify(s2).ok, false, 'abgelaufen');
  const { secret: s3 } = p.start({ ttlMs: 60000 });
  for (let i = 0; i < 5; i++) p.verify(crypto.randomBytes(16));
  assert.equal(p.verify(s3).ok, false, 'nach fünf Fehlversuchen gesperrt');
  fs.rmSync(dir, { recursive: true, force: true });
});

test('Weckrufe: nur https (außer insecure), erlaubte Rechner, höchstens einer je Abstand, 410 vergisst die Adresse', async () => {
  const calls = [];
  const gone = [];
  let status = 200;
  const fetch = async (url, init) => {
    calls.push({ url, init });
    return { status };
  };
  let now = 0;
  const w = new Waker({ fetch, now: () => now, interval: 30000, onGone: (d) => gone.push(d) });
  assert.equal(w.wake('d1', 'http://ntfy.local/up1'), false, 'http nur mit insecure');
  assert.equal(w.wake('d1', 'https://user:pw@ntfy.example/up1'), false, 'keine Zugangsdaten in der Adresse');
  assert.equal(w.wake('d1', 'https://ntfy.example/up1?up=1'), true);
  assert.equal(w.wake('d1', 'https://ntfy.example/up1?up=1'), false, 'innerhalb des Abstands');
  now = 30001;
  assert.equal(w.wake('d1', 'https://ntfy.example/up1?up=1'), true);
  await new Promise((r) => setImmediate(r));
  assert.equal(calls.length, 2);
  assert.equal(calls[0].init.method, 'POST');
  assert.equal(calls[0].init.headers.TTL, '60');
  assert.equal(calls[0].init.headers.Urgency, 'high');
  assert.equal(calls[0].init.redirect, 'manual');
  assert.equal(String(calls[0].init.body), 'wake');
  status = 410;
  now = 70000;
  w.wake('d1', 'https://ntfy.example/up1?up=1');
  await new Promise((r) => setImmediate(r));
  assert.deepEqual(gone, ['d1']);
  const strict = new Waker({ fetch, hosts: ['push-gateway.messenger.3dns.eu'] });
  assert.equal(strict.wake('d2', 'https://ntfy.sh/up2'), false);
  assert.equal(strict.wake('d2', 'https://push-gateway.messenger.3dns.eu/up2?up=1'), true);
  w.close();
  strict.close();
});

test('Warteschlange: verschlüsselt auf der Platte, übersteht einen Neustart, stille Einträge fallen zuerst weg', () => {
  const dir = tmp();
  const secret = crypto.randomBytes(32);
  const device = 'ab'.repeat(32);
  let now = 1000;
  const q = new EnvelopeQueue({ dir, secret, now: () => now, maxPerDevice: 3 });
  const env = (s) => Buffer.from(`UMSCHLAG ${s}`.padEnd(200, '.'));
  q.add(device, '01'.repeat(16), env('eins'), { expiresAt: 5000, ackHash: '00', wake: true });
  q.add(device, '02'.repeat(16), env('zwei'), { expiresAt: 5000, ackHash: '00', wake: false });
  q.add(device, '03'.repeat(16), env('drei'), { expiresAt: 9000, ackHash: '00', wake: true });
  for (const f of fs.readdirSync(path.join(dir, device.slice(0, 16)))) assert.ok(!fs.readFileSync(path.join(dir, device.slice(0, 16), f)).includes(Buffer.from('UMSCHLAG')));
  // Voll: der stille Eintrag fällt zuerst weg, nicht der älteste.
  q.add(device, '04'.repeat(16), env('vier'), { expiresAt: 9000, ackHash: '00', wake: true });
  assert.deepEqual(q.list(device).map((e) => e.id), ['01', '03', '04'].map((x) => x.repeat(16)));
  // Neustart mit demselben Schlüssel: alles wieder da; mit einem anderen: unlesbar, entfernt.
  const q2 = new EnvelopeQueue({ dir, secret, now: () => now });
  assert.equal(q2.count(device), 3);
  assert.equal(q2.read('03'.repeat(16)).toString().slice(0, 13), 'UMSCHLAG drei');
  assert.ok(q2.wakeSince(device));
  now = 6000;
  assert.equal(q2.sweep().length, 1);
  assert.equal(q2.count(device), 2);
  const q3 = new EnvelopeQueue({ dir, secret: crypto.randomBytes(32), now: () => now });
  assert.equal(q3.count(device), 0);
  fs.rmSync(dir, { recursive: true, force: true });
});

test('Kompatibilitätsmodus: Ziele nach Name, Teil, Nummer, Telefonnummer, Anführungszeichen; Mehrdeutiges wird gemeldet', () => {
  const chats = {
    '!a:x': { chatId: '!a:x', kind: 'dm', network: 'whatsapp', name: 'Dominic', dmWith: '@g1:x' },
    '!b:x': { chatId: '!b:x', kind: 'dm', network: 'whatsapp', name: 'Dominik Alt', dmWith: '@g2:x' },
    '!c:x': { chatId: '!c:x', kind: 'group', network: 'whatsapp', name: 'Familie Müller' },
    '!s:x': { chatId: '!s:x', kind: 'status', network: 'whatsapp', name: 'Status' },
  };
  const ghosts = { '@g1:x': { ghostId: '@g1:x', name: 'Dominic', identifiers: ['tel:+491701234567'] }, '@g2:x': { ghostId: '@g2:x', identifiers: ['tel:+4915112345'] } };
  const gw = { state: { data: { chats, ghosts }, save() {} }, now: () => 1 };
  const c = new Compat(gw, {}, { enabled: true });
  assert.deepEqual(c.parseTarget('Familie Müller: Hallo zusammen'), { chatId: '!c:x', rest: 'Hallo zusammen' });
  assert.deepEqual(c.parseTarget('dominic Hallo'), { chatId: '!a:x', rest: 'Hallo' });
  assert.deepEqual(c.parseTarget('"Dominik Alt" Text'), { chatId: '!b:x', rest: 'Text' });
  assert.deepEqual(c.parseTarget('fam Hallo'), { chatId: '!c:x', rest: 'Hallo' });
  assert.deepEqual(c.parseTarget('+49170 1234567 Hallo').chatId ?? c.parseTarget('01701234567 Hallo').chatId, '!a:x');
  assert.match(c.parseTarget('Domi Hallo').error, /mehrere Chats/);
  assert.match(c.parseTarget('Status Hallo').error, /Keinen Chat/);
  c.chatList('');
  assert.equal(c.resolve('1').chat.chatId, c.data.list[0]);
  assert.match(c.chatList(''), /Familie Müller \(Gruppe\) \[WA\]/);
  assert.match(c.chatList(''), /Dominic \(\+491701234567\) \[WA\]/);
  // Textzeilen.
  assert.equal(c.line({ network: 'whatsapp', sender: '@g1:x' }, chats['!a:x'], 'Hi'), '[WA] Dominic: Hi');
  assert.equal(c.line({ network: 'whatsapp', sender: '@g1:x' }, chats['!c:x'], 'Hi'), '[WA] Familie Müller › Dominic: Hi');
  assert.equal(c.line({ network: 'whatsapp', fromMe: true }, chats['!a:x'], 'Hi'), '[WA] Ich → Dominic: Hi');
});
