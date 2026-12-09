'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const http2 = require('node:http2');
const os = require('node:os');
const path = require('node:path');
const { KeyPair } = require('../src/noise');
const { Relay } = require('../src/relay');
const { RelayClient } = require('../src/client');
const { WakeProxy } = require('../src/wake');
const { ApnsGateway, VOIP_PAYLOAD, VOIP_TTL_S } = require('../src/apns');
const { CallWaker, PAIR_GAP_MS, TARGET_MAX } = require('../src/callwake');

const VOIP = 'b2'.repeat(32);
const wait = (ms) => new Promise((r) => setTimeout(r, ms));
const hmac = (key, ...parts) => {
  const h = crypto.createHmac('sha256', key);
  for (const p of parts) h.update(p);
  return h.digest();
};

function clock(start = Date.now()) {
  const c = { t: start, now: () => c.t, tick: (ms) => (c.t += ms) };
  return c;
}

/** Ersatz für das APNs-Gateway: merkt sich die VoIP-Pushes, antwortet mit [status]. */
function fakeApns(status = () => 200) {
  const pushes = [];
  return { pushes, voip: async (token) => (pushes.push(token), { status: status(token) }) };
}

function waker(apns) {
  return new WakeProxy({ apnsHosts: ['push.test'], apns });
}

async function start(t, { apns = fakeApns(), dir = null, identity = KeyPair.generate() } = {}) {
  const relay = new Relay({ identity, name: 'call-node', waker: waker(apns), mailbox: { dir, limits: {} } });
  const port = await relay.listen(0, '127.0.0.1');
  t.after(() => relay.close());
  return { relay, port, apns };
}

async function client(t, port, identity = KeyPair.generate()) {
  const c = await RelayClient.connect({ host: '127.0.0.1', port, identity });
  t.after(() => c.close());
  return Object.assign(c, { keys: identity, key: identity.publicKey.toString('hex') });
}

/** Postfach wie die App (mesh.MailboxKeys) – nur Kennung und Schlüssel. */
function mailboxOf(nodeKey, master = crypto.randomBytes(32)) {
  const key = hmac(master, Buffer.from('MeshUp-mailbox-key/1'), nodeKey);
  const id = hmac(master, Buffer.from('MeshUp-mailbox-id/1'), nodeKey).subarray(0, 16).toString('hex');
  return { id, key: key.toString('hex') };
}

/** Ersatz für api.push.apple.com (h2c), merkt sich die Anfragen. */
async function fakeApple(t, respond = () => ({ status: 200 })) {
  const requests = [];
  const server = http2.createServer();
  server.on('stream', (stream, headers) => {
    const chunks = [];
    stream.on('data', (c) => chunks.push(c));
    stream.on('end', () => {
      requests.push({ headers, body: Buffer.concat(chunks).toString() });
      const r = respond(requests.length);
      stream.respond({ ':status': r.status, 'content-type': 'application/json' });
      stream.end(r.reason ? JSON.stringify({ reason: r.reason }) : '');
    });
  });
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  t.after(() => server.close());
  return { origin: `http://127.0.0.1:${server.address().port}`, requests };
}

test('APNs: VoIP-Push an <topic>.voip, sofort, 30 s gültig, ohne Anrufer; begrenzt je Token, abgemeldet heißt vergessen', async (t) => {
  let answer = { status: 200 };
  const apple = await fakeApple(t, () => answer);
  const { privateKey } = crypto.generateKeyPairSync('ec', { namedCurve: 'P-256' });
  const g = new ApnsGateway({
    keyPem: privateKey.export({ type: 'pkcs8', format: 'pem' }),
    teamId: 'TEAM123456',
    keyId: 'KEY1234567',
    origin: apple.origin,
    topic: 'eu.threedns.meshup.ios',
  });
  t.after(() => g.close());
  assert.deepEqual(await g.voip(VOIP), { status: 200 });
  const { headers, body } = apple.requests[0];
  assert.equal(headers[':path'], `/3/device/${VOIP}`);
  assert.equal(headers['apns-topic'], 'eu.threedns.meshup.ios.voip');
  assert.equal(headers['apns-push-type'], 'voip');
  assert.equal(headers['apns-priority'], '10');
  assert.equal(headers['apns-collapse-id'], undefined);
  assert.ok(Math.abs(Number(headers['apns-expiration']) - (Math.floor(Date.now() / 1000) + VOIP_TTL_S)) <= 2);
  assert.equal(body, VOIP_PAYLOAD);
  assert.deepEqual(JSON.parse(body), { t: 'call' });
  assert.equal(g.stats().voip, 1);

  // Jeder Anruf zählt (kein Bündeln) – bis zur Grenze je Token.
  for (let i = 1; i < 6; i++) assert.equal((await g.voip(VOIP)).status, 200);
  assert.equal((await g.voip(VOIP)).status, 429);
  assert.equal(apple.requests.length, 6);

  // Abgemeldet: 410, danach ohne Anfrage bei Apple. Der Weckruf an dasselbe Token ist davon unberührt.
  const other = 'c3'.repeat(32);
  answer = { status: 410, reason: 'Unregistered' };
  assert.equal((await g.voip(other)).status, 410);
  assert.equal((await g.voip(other)).status, 410);
  assert.equal(apple.requests.length, 7);
  assert.equal((await g.voip('kein-token')).status, 404);
});

test('Postfach: VoIP-Token nur mit eigenem APNs-Gateway, versiegelt gespeichert, nach Neustart wieder da', async (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-callwake-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const identity = KeyPair.generate();
  const phone = KeyPair.generate();

  // Ohne APNs (nur Web-Push-Rechner): wird nicht angenommen.
  const plain = new Relay({ identity: KeyPair.generate(), waker: new WakeProxy({ hosts: ['push.example'] }), mailbox: { dir: null } });
  const plainPort = await plain.listen(0, '127.0.0.1');
  t.after(() => plain.close());
  const p0 = await client(t, plainPort, phone);
  const b0 = mailboxOf(p0.relayKey);
  assert.equal((await p0.request({ t: 'mbox-open', ...b0, voip: VOIP })).voip, false);
  assert.equal(plain.callWake, null);

  const first = await start(t, { dir: path.join(dir, 'mailbox'), identity });
  const p1 = await client(t, first.port, phone);
  const box = mailboxOf(p1.relayKey);
  assert.equal((await p1.request({ t: 'mbox-open', ...box, voip: 'zz' })).voip, false);
  const opened = await p1.request({ t: 'mbox-open', ...box, voip: VOIP.toUpperCase() });
  assert.equal(opened.ok, true);
  assert.equal(opened.voip, true);
  assert.equal(first.relay.mailbox.voipFor(p1.key).token, VOIP);
  first.relay.close();
  const saved = fs.readFileSync(path.join(dir, 'mailbox', 'boxes.json'), 'utf8');
  assert.ok(!saved.includes(VOIP), 'Token nicht im Klartext');
  assert.ok(JSON.parse(saved).boxes[0].voip);

  const second = await start(t, { dir: path.join(dir, 'mailbox'), identity });
  assert.equal(second.relay.mailbox.voipFor(p1.key)?.token, VOIP);
  // Ohne Token eingerichtet: vergessen.
  const p2 = await client(t, second.port, phone);
  assert.equal((await p2.request({ t: 'mbox-open', ...box })).voip, false);
  assert.equal(second.relay.mailbox.voipFor(p1.key), null);
});

test('Node: wiederholte Tunnel-Anfragen an ein abwesendes iPhone → ein VoIP-Push; einzelne Anfragen nie', async (t) => {
  const { relay, port, apns } = await start(t);
  const c = clock();
  relay.callWake.now = c.now;
  const phone = await client(t, port);
  const box = mailboxOf(phone.relayKey);
  assert.equal((await phone.request({ t: 'mbox-open', ...box, voip: VOIP })).voip, true);
  phone.close();
  await wait(50);
  const caller = await client(t, port);

  // Eine Anfrage (wartende Nachricht): nichts. Eine zweite zu schnell hinterher (Wiederverbinden): auch nicht.
  assert.equal((await caller.request({ t: 'connect', key: phone.key })).t, 'unavailable');
  c.tick(500);
  assert.equal((await caller.request({ t: 'connect', key: phone.key })).t, 'unavailable');
  assert.deepEqual(apns.pushes, []);
  // Im Anruf alle 5 s: beim zweiten Mal klingelt es.
  c.tick(5000);
  await caller.request({ t: 'connect', key: phone.key });
  await wait(20);
  assert.deepEqual(apns.pushes, [VOIP]);
  // Weiter angefragt: höchstens ein Push je Minute und Paar.
  for (let i = 0; i < 4; i++) {
    c.tick(5000);
    await caller.request({ t: 'connect', key: phone.key });
  }
  await wait(20);
  assert.equal(apns.pushes.length, 1);
  // Nach einer Minute wieder (der Anruf läuft noch, die App war nicht zu wecken).
  c.tick(PAIR_GAP_MS);
  await caller.request({ t: 'connect', key: phone.key });
  c.tick(5000);
  await caller.request({ t: 'connect', key: phone.key });
  await wait(20);
  assert.equal(apns.pushes.length, 2);

  // Wer kein VoIP-Token hinterlegt hat, wird nie gepusht.
  for (let i = 0; i < 3; i++) {
    c.tick(5000);
    await caller.request({ t: 'connect', key: crypto.randomBytes(32).toString('hex') });
  }
  await wait(20);
  assert.equal(apns.pushes.length, 2);
  assert.deepEqual(relay.stats().callWake, { pushed: 2, limited: 0, failed: 0 });
});

test('Node: angemeldetes iPhone, das schweigt (iOS hat die App angehalten) → VoIP-Push; antwortet es, nicht', async (t) => {
  const { relay, port, apns } = await start(t);
  const phone = await client(t, port);
  const box = mailboxOf(phone.relayKey);
  assert.equal((await phone.request({ t: 'mbox-open', ...box, voip: VOIP })).voip, true);
  const caller = await client(t, port);

  // Wach: Der Node fragt per ping nach, das Telefon antwortet – kein Push, der Tunnel kommt ganz normal.
  const incoming = phone.next('incoming');
  assert.equal((await caller.request({ t: 'connect', key: phone.key })).t, 'ready');
  assert.equal((await incoming).from, caller.key);
  await wait(2100);
  await caller.request({ t: 'connect', key: phone.key });
  await wait(50);
  assert.deepEqual(apns.pushes, []);

  // Angehalten: liest nichts mehr (die Verbindung bleibt offen) – das ping bleibt unbeantwortet.
  phone.socket.pause();
  await wait(2100);
  await caller.request({ t: 'connect', key: phone.key });
  await wait(2100);
  await caller.request({ t: 'connect', key: phone.key });
  await wait(50);
  assert.deepEqual(apns.pushes, [VOIP]);
});

test('CallWaker: je Gerät höchstens drei Pushes in zehn Minuten; ungültiges Token wird vergessen', async () => {
  const c = clock();
  let forgotten = null;
  const box = { id: 'box' };
  const mailbox = {
    voipFor: (key) => (key.startsWith('dead') ? { box, token: 'dead' } : { box, token: VOIP }),
    forgetVoip: (b, token) => (forgotten = [b, token]),
  };
  const apns = fakeApns((token) => (token === 'dead' ? 410 : 200));
  const w = new CallWaker({ mailbox, apns, now: c.now });
  const target = 'a'.repeat(64);
  for (let caller = 0; caller < TARGET_MAX + 2; caller++) {
    const from = String(caller).repeat(64);
    w.connect(from, target, null);
    c.tick(3000);
    await w.connect(from, target, null);
  }
  assert.equal(apns.pushes.length, TARGET_MAX);
  assert.equal(w.stats().limited, 2);
  // Sich selbst anrufen zählt nicht.
  w.connect(target, target, null);
  c.tick(3000);
  assert.equal(w.connect(target, target, null), null);

  const dead = 'dead'.padEnd(64, '0');
  w.connect('1'.repeat(64), dead, null);
  c.tick(3000);
  assert.equal((await w.connect('1'.repeat(64), dead, null)).status, 410);
  assert.deepEqual(forgotten, [box, 'dead']);
  // Aufräumen nach einer Weile.
  c.tick(20 * 60000);
  w.sweep();
  assert.equal(w.pairs.size, 0);
  assert.equal(w.targets.size, 0);
});
