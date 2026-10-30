'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const http2 = require('node:http2');
const os = require('node:os');
const path = require('node:path');
const { ApnsGateway, PAYLOAD } = require('../src/apns');
const { WakeProxy } = require('../src/wake');

const TOKEN = 'a1'.repeat(32);

/** Ersatz für api.push.apple.com: HTTP/2 ohne TLS (h2c), antwortet nach [respond], merkt sich die Anfragen. */
async function fakeApple(t, respond = () => ({ status: 200 })) {
  const requests = [];
  const server = http2.createServer();
  server.on('stream', (stream, headers) => {
    const chunks = [];
    stream.on('data', (c) => chunks.push(c));
    stream.on('end', () => {
      const req = { headers, body: Buffer.concat(chunks).toString() };
      requests.push(req);
      const r = respond(req, requests.length);
      stream.respond({ ':status': r.status, 'content-type': 'application/json' });
      stream.end(r.reason ? JSON.stringify({ reason: r.reason }) : '');
    });
  });
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  t.after(() => server.close());
  return { origin: `http://127.0.0.1:${server.address().port}`, requests };
}

function keyPair() {
  const { privateKey, publicKey } = crypto.generateKeyPairSync('ec', { namedCurve: 'P-256' });
  return { pem: privateKey.export({ type: 'pkcs8', format: 'pem' }), publicKey };
}

function gateway(t, options) {
  const g = new ApnsGateway({ teamId: 'TEAM123456', keyId: 'KEY1234567', ...options });
  t.after(() => g.close());
  return g;
}

/** Prüft das Anmelde-Token wie Apple: ES256 über Kopf und Angaben, mit dem öffentlichen Schlüssel. */
function verifyJwt(token, publicKey) {
  const [h, c, s] = token.split('.');
  const header = JSON.parse(Buffer.from(h, 'base64url'));
  const claims = JSON.parse(Buffer.from(c, 'base64url'));
  const ok = crypto.verify('sha256', Buffer.from(`${h}.${c}`), { key: publicKey, dsaEncoding: 'ieee-p1363' }, Buffer.from(s, 'base64url'));
  return { header, claims, ok };
}

test('Weckruf: HTTP/2 an APNs mit Token, Thema, sichtbarer Benachrichtigung ohne Inhalt', async (t) => {
  const apple = await fakeApple(t);
  const key = keyPair();
  const g = gateway(t, { keyPem: key.pem, origin: apple.origin, topic: 'eu.threedns.meshup.ios' });
  assert.equal(g.ready, true);
  const port = await g.listen(0);
  const res = await fetch(`http://127.0.0.1:${port}/apns/${TOKEN}`, { method: 'POST', headers: { TTL: '60', Urgency: 'high' }, body: 'wake' });
  assert.equal(res.status, 200);
  assert.equal(apple.requests.length, 1);
  const { headers, body } = apple.requests[0];
  assert.equal(headers[':method'], 'POST');
  assert.equal(headers[':path'], `/3/device/${TOKEN}`);
  assert.equal(headers['apns-topic'], 'eu.threedns.meshup.ios');
  assert.equal(headers['apns-push-type'], 'alert');
  assert.equal(headers['apns-priority'], '10');
  assert.equal(headers['apns-collapse-id'], 'wake');
  const expiration = Number(headers['apns-expiration']);
  assert.ok(Math.abs(expiration - (Math.floor(Date.now() / 1000) + 60)) <= 2);
  // Nur loc-keys: kein Inhalt, kein Absender – Titel und Text stehen in der App.
  assert.equal(body, PAYLOAD);
  const payload = JSON.parse(body);
  assert.equal(payload.aps['mutable-content'], 1);
  assert.equal(payload.aps.alert['loc-key'], 'WAKE_BODY');
  const jwt = verifyJwt(headers.authorization.replace(/^bearer /, ''), key.publicKey);
  assert.ok(jwt.ok, 'Signatur');
  assert.deepEqual(jwt.header, { alg: 'ES256', kid: 'KEY1234567' });
  assert.equal(jwt.claims.iss, 'TEAM123456');
  assert.equal(g.stats().sent, 1);
});

test('Antworten von Apple: abgemeldet, ungültig, zu viele, Schlüsselfehler', async (t) => {
  const answers = {
    ['b2'.repeat(32)]: { status: 410, reason: 'Unregistered' },
    ['c3'.repeat(32)]: { status: 400, reason: 'BadDeviceToken' },
    ['d4'.repeat(32)]: { status: 429, reason: 'TooManyRequests' },
    ['e5'.repeat(32)]: { status: 403, reason: 'ExpiredProviderToken' },
  };
  const apple = await fakeApple(t, (req) => answers[req.headers[':path'].slice('/3/device/'.length)] || { status: 200 });
  const g = gateway(t, { keyPem: keyPair().pem, origin: apple.origin });
  assert.equal((await g.wake('b2'.repeat(32))).status, 410);
  assert.equal((await g.wake('c3'.repeat(32))).status, 404);
  const limited = await g.wake('d4'.repeat(32));
  assert.equal(limited.status, 429);
  assert.equal(limited.retryAfter, 60);
  const firstJwt = g.authToken();
  assert.equal((await g.wake('e5'.repeat(32))).status, 502);
  assert.notEqual(g.authToken(), firstJwt, 'abgelaufenes Anmelde-Token wird erneuert');
  // Abgemeldete Tokens beantwortet der Node eine Weile selbst, ohne Apple zu fragen.
  const before = apple.requests.length;
  assert.equal((await g.wake('b2'.repeat(32))).status, 410);
  assert.equal(apple.requests.length, before);
});

test('Ungültige Tokens, fehlender Schlüssel, Bündeln, Grenzen', async (t) => {
  const apple = await fakeApple(t);
  const withoutKey = gateway(t, { keyFile: path.join(os.tmpdir(), `fehlt-${crypto.randomUUID()}.p8`), origin: apple.origin });
  assert.equal(withoutKey.ready, false);
  assert.equal((await withoutKey.wake(TOKEN)).status, 503);
  const noTeam = gateway(t, { keyPem: keyPair().pem, teamId: null, origin: apple.origin });
  assert.equal((await noTeam.wake(TOKEN)).status, 503);

  const g = gateway(t, { keyPem: keyPair().pem, origin: apple.origin, limits: { perToken: 2 } });
  assert.equal((await g.wake('xyz')).status, 404);
  assert.equal((await g.wake('ab'.repeat(10))).status, 404, 'zu kurz');
  assert.equal(apple.requests.length, 0);
  // Zweimal kurz hintereinander: ein Weckruf (Gruppen, mehrere Absender).
  const [a, b] = await Promise.all([g.wake(TOKEN), g.wake(TOKEN)]);
  assert.equal(a.status, 200);
  assert.equal(b.status, 200);
  assert.equal(apple.requests.length, 1);
  // Großbuchstaben im Token sind dasselbe Gerät.
  assert.equal((await g.wake(TOKEN.toUpperCase())).status, 200);
  assert.equal(apple.requests.length, 1);
});

test('Anmelde-Token wird 50 Minuten wiederverwendet, danach neu', async (t) => {
  let now = Date.now();
  const g = gateway(t, { keyPem: keyPair().pem, now: () => now });
  const first = g.authToken();
  now += 49 * 60000;
  assert.equal(g.authToken(), first);
  now += 2 * 60000;
  assert.notEqual(g.authToken(), first);
});

test('Schlüssel aus Datei (.p8) – auch, wenn er erst später abgelegt wird', async (t) => {
  const file = path.join(os.tmpdir(), `meshup-apns-${crypto.randomUUID()}.p8`);
  t.after(() => fs.rmSync(file, { force: true }));
  let now = Date.now();
  const g = gateway(t, { keyFile: file, now: () => now });
  assert.equal(g.ready, false);
  fs.writeFileSync(file, keyPair().pem);
  assert.equal(g.ready, false, 'nicht bei jeder Anfrage auf die Platte');
  now += 61000;
  assert.equal(g.ready, true);
});

test('WakeProxy: APNs-Adressen dieses Nodes gehen ans Gateway, Handshake nennt sie', async (t) => {
  const apple = await fakeApple(t);
  const apns = gateway(t, { keyPem: keyPair().pem, origin: apple.origin });
  const waker = new WakeProxy({ apnsHosts: ['node.example'], apns, hosts: ['ntfy.sh'] });
  assert.equal(waker.enabled, true);
  assert.deepEqual(waker.info(), { hosts: ['ntfy.sh', 'node.example'], apns: ['node.example'] });
  assert.equal((await waker.wake(`https://node.example/apns/${TOKEN}`, { client: 'k', address: '127.0.0.1' })).status, 'sent');
  assert.equal(apple.requests.length, 1);
  // Fremde Rechner bzw. Pfade gelten nicht als APNs-Adresse.
  assert.equal(waker.check(`https://other.example/apns/${TOKEN}`).status, 'not-allowed');
  assert.equal(waker.check(`https://node.example/fcm/${TOKEN}`).status, 'not-allowed');
  // Ohne Gateway keine APNs-Hosts.
  assert.deepEqual(new WakeProxy({ apnsHosts: ['node.example'] }).info(), { hosts: [] });
});
