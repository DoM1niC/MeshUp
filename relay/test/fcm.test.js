'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const http = require('node:http');
const os = require('node:os');
const path = require('node:path');
const { FcmGateway, parseServiceAccount, ttlSeconds, androidPriority, SCOPE } = require('../src/fcm');

// Ein RSA-Schlüssel für alle Tests – das Erzeugen dauert.
const { privateKey, publicKey } = crypto.generateKeyPairSync('rsa', { modulusLength: 2048 });
const PEM = privateKey.export({ type: 'pkcs8', format: 'pem' });
const TOKEN = `dXk3c1Rf:APA91b${'A'.repeat(120)}_x-Y`;

function clock(start = Date.UTC(2026, 9, 3, 12)) {
  let t = start;
  const now = () => t;
  now.advance = (ms) => {
    t += ms;
  };
  return now;
}

function decodeJwt(jwt) {
  const [h, c, s] = jwt.split('.');
  return {
    header: JSON.parse(Buffer.from(h, 'base64url')),
    claims: JSON.parse(Buffer.from(c, 'base64url')),
    valid: crypto.verify('sha256', Buffer.from(`${h}.${c}`), publicKey, Buffer.from(s, 'base64url')),
  };
}

/**
 * Nachgebauter Token-Endpunkt (OAuth 2.0) und FCM HTTP v1 in einem Server. [fcm] entscheidet je Anfrage:
 * ({body, auth}) → {status, json?, headers?}; Standard 200.
 */
async function fakeGoogle(t, { fcm = () => ({ status: 200, json: { name: 'projects/p/messages/1' } }), expiresIn = 3599 } = {}) {
  const calls = { token: [], send: [] };
  let issued = 0;
  const server = http.createServer((req, res) => {
    let body = '';
    req.on('data', (d) => {
      body += d;
    });
    req.on('end', () => {
      const send = (status, json, headers = {}) => {
        res.writeHead(status, { 'content-type': 'application/json', ...headers });
        res.end(JSON.stringify(json));
      };
      if (req.url === '/token') {
        const form = new URLSearchParams(body);
        calls.token.push({ grantType: form.get('grant_type'), jwt: decodeJwt(form.get('assertion')) });
        issued += 1;
        return send(200, { access_token: `zugang-${issued}`, expires_in: expiresIn, token_type: 'Bearer' });
      }
      const m = req.url.match(/^\/v1\/projects\/([^/]+)\/messages:send$/);
      if (m && req.method === 'POST') {
        const call = { project: decodeURIComponent(m[1]), auth: req.headers.authorization, body: JSON.parse(body) };
        calls.send.push(call);
        const r = fcm(call);
        return send(r.status, r.json ?? {}, r.headers);
      }
      send(404, {});
    });
  });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  t.after(() => server.close());
  const base = `http://127.0.0.1:${server.address().port}`;
  const credentials = JSON.stringify({
    type: 'service_account',
    project_id: 'meshup-test',
    private_key_id: 'schluessel-1',
    private_key: PEM,
    client_email: 'meshup@meshup-test.iam.gserviceaccount.com',
    token_uri: `${base}/token`,
  });
  return { base, calls, credentials };
}

function fcmError(status, errorCode, extra = {}) {
  return () => ({
    status,
    json: { error: { code: status, status: 'X', details: [{ '@type': 'type.googleapis.com/google.firebase.fcm.v1.FcmError', errorCode }] } },
    ...extra,
  });
}

/** Gateway samt HTTP-Listener; liefert eine post()-Hilfe wie ein Absender (PushManager/wake.js). */
async function gateway(t, google, options = {}) {
  const logs = [];
  const gw = new FcmGateway({ credentials: google?.credentials ?? null, fcmBase: google?.base, log: (m) => logs.push(m), ...options });
  const port = await gw.listen(0, '127.0.0.1');
  t.after(() => gw.close());
  const post = async (token, headers = {}, method = 'POST', rawPath = null) => {
    const r = await fetch(`http://127.0.0.1:${port}${rawPath ?? `/fcm/${token}`}`, {
      method,
      headers: { 'content-type': 'application/octet-stream', TTL: '3600', Urgency: 'high', ...headers },
      body: method === 'POST' ? 'wake' : undefined,
    });
    await r.text();
    return r;
  };
  return { gw, post, logs };
}

test('Dienstkonto: Pflichtfelder und Schlüssel werden geprüft', () => {
  const ok = parseServiceAccount(JSON.stringify({ type: 'service_account', project_id: 'p', private_key: PEM, client_email: 'a@b' }));
  assert.equal(ok.projectId, 'p');
  assert.equal(ok.tokenUri, 'https://oauth2.googleapis.com/token', 'ohne token_uri der Standard von Google');
  assert.throws(() => parseServiceAccount('{}'), /project_id/);
  assert.throws(() => parseServiceAccount(JSON.stringify({ project_id: 'p', private_key: 'kaputt', client_email: 'a@b' })));
  assert.throws(() => parseServiceAccount(JSON.stringify({ type: 'authorized_user', project_id: 'p', private_key: PEM, client_email: 'a' })), /Dienstkonto/);
});

test('TTL höchstens eine Stunde, Urgency → Android-Priorität', () => {
  assert.equal(ttlSeconds('60'), 60);
  assert.equal(ttlSeconds('86400'), 3600);
  assert.equal(ttlSeconds('0'), 0);
  assert.equal(ttlSeconds(undefined), 3600);
  assert.equal(ttlSeconds('-5'), 3600);
  assert.equal(androidPriority('high'), 'HIGH');
  assert.equal(androidPriority(undefined), 'HIGH');
  assert.equal(androidPriority('normal'), 'NORMAL');
  assert.equal(androidPriority('very-low'), 'NORMAL');
});

test('Weckruf: signiertes JWT, Daten-Nachricht ohne notification, hohe Priorität', async (t) => {
  const google = await fakeGoogle(t);
  const { post } = await gateway(t, google);
  const r = await post(TOKEN, { TTL: '86400' });
  assert.equal(r.status, 200);

  assert.equal(google.calls.token.length, 1);
  const { grantType, jwt } = google.calls.token[0];
  assert.equal(grantType, 'urn:ietf:params:oauth:grant-type:jwt-bearer');
  assert.ok(jwt.valid, 'RS256-Signatur passt zum öffentlichen Schlüssel');
  assert.deepEqual(jwt.header, { alg: 'RS256', typ: 'JWT', kid: 'schluessel-1' });
  assert.equal(jwt.claims.iss, 'meshup@meshup-test.iam.gserviceaccount.com');
  assert.equal(jwt.claims.scope, SCOPE);
  assert.equal(jwt.claims.aud, `${google.base}/token`);
  assert.equal(jwt.claims.exp - jwt.claims.iat, 3600);

  assert.equal(google.calls.send.length, 1);
  const send = google.calls.send[0];
  assert.equal(send.project, 'meshup-test');
  assert.equal(send.auth, 'Bearer zugang-1');
  assert.deepEqual(send.body, {
    message: { token: TOKEN, data: { t: 'wake' }, android: { priority: 'HIGH', ttl: '3600s', collapse_key: 'wake' } },
  });
  assert.equal(send.body.message.notification, undefined);
});

test('Zugriffstoken wird bis kurz vor Ablauf wiederverwendet, dann neu geholt', async (t) => {
  const now = clock();
  const google = await fakeGoogle(t, { expiresIn: 3600 });
  const { post } = await gateway(t, google, { now });
  const tokens = Array.from({ length: 3 }, (_, i) => `${TOKEN}${i}`);
  for (const tk of tokens) assert.equal((await post(tk)).status, 200);
  assert.equal(google.calls.token.length, 1, 'ein Abruf für alle drei Weckrufe');
  now.advance(54 * 60000);
  assert.equal((await post(`${TOKEN}a`)).status, 200);
  assert.equal(google.calls.token.length, 1, 'nach 54 Minuten noch gültig');
  now.advance(2 * 60000);
  assert.equal((await post(`${TOKEN}b`)).status, 200);
  assert.equal(google.calls.token.length, 2, '5 Minuten vor Ablauf erneuert');
  assert.equal(google.calls.send.at(-1).auth, 'Bearer zugang-2');
});

test('Gleichzeitige Weckrufe teilen sich einen Token-Abruf', async (t) => {
  const google = await fakeGoogle(t);
  const { post } = await gateway(t, google);
  const results = await Promise.all(Array.from({ length: 5 }, (_, i) => post(`${TOKEN}${i}`)));
  assert.deepEqual(results.map((r) => r.status), [200, 200, 200, 200, 200]);
  assert.equal(google.calls.token.length, 1);
});

test('Abgelaufenes Zugriffstoken (401): einmal neu anmelden und wiederholen', async (t) => {
  let first = true;
  const google = await fakeGoogle(t, {
    fcm: () => {
      if (first) {
        first = false;
        return { status: 401, json: { error: { code: 401, status: 'UNAUTHENTICATED' } } };
      }
      return { status: 200, json: {} };
    },
  });
  const { post } = await gateway(t, google);
  assert.equal((await post(TOKEN)).status, 200);
  assert.equal(google.calls.token.length, 2);
  assert.deepEqual(google.calls.send.map((c) => c.auth), ['Bearer zugang-1', 'Bearer zugang-2']);
});

test('Fehler von FCM: abgemeldet 410, ungültig 404, Kontingent 429, sonst 502', async (t) => {
  const cases = [
    [fcmError(404, 'UNREGISTERED'), 410],
    [fcmError(400, 'INVALID_ARGUMENT'), 404],
    [fcmError(403, 'SENDER_ID_MISMATCH'), 404],
    [fcmError(429, 'QUOTA_EXCEEDED', { headers: { 'retry-after': '120' } }), 429],
    [fcmError(503, 'UNAVAILABLE'), 502],
    [fcmError(500, 'INTERNAL'), 502],
    [() => ({ status: 404, json: {} }), 410],
  ];
  for (const [fcm, expected] of cases) {
    const google = await fakeGoogle(t, { fcm });
    const { post } = await gateway(t, google);
    const r = await post(TOKEN);
    assert.equal(r.status, expected, `${expected}`);
    if (expected === 429) assert.equal(r.headers.get('retry-after'), '120');
  }
});

test('Abgemeldete Tokens werden eine Weile ohne Rückfrage bei Google beantwortet', async (t) => {
  const google = await fakeGoogle(t, { fcm: fcmError(404, 'UNREGISTERED') });
  const { post } = await gateway(t, google);
  assert.equal((await post(TOKEN)).status, 410);
  assert.equal((await post(TOKEN)).status, 410);
  assert.equal(google.calls.send.length, 1);
});

test('Ungültige Tokens: 404, ohne Google zu fragen', async (t) => {
  const google = await fakeGoogle(t);
  const { post } = await gateway(t, google);
  for (const bad of ['kurz', 'mit%20leerzeichen-aber-lang-genug-1234', `${'x'.repeat(1100)}`, 'a/b-und-noch-viel-mehr-zeichen-hier', '']) {
    assert.equal((await post(bad)).status, 404, bad.slice(0, 20));
  }
  assert.equal((await post(null, {}, 'POST', '/fcm/%E0%A4%A')).status, 404, 'kaputte Prozent-Kodierung');
  assert.equal((await post(null, {}, 'POST', '/anderes/abc')).status, 404, 'anderer Pfad');
  const get = await post(TOKEN, {}, 'GET');
  assert.equal(get.status, 405);
  assert.equal(get.headers.get('allow'), 'POST');
  assert.equal(google.calls.send.length, 0);
  assert.equal(google.calls.token.length, 0);
});

test('Begrenzung je Token: eben erst geweckt zählt nicht doppelt, danach 429', async (t) => {
  const now = clock();
  const google = await fakeGoogle(t);
  const { post } = await gateway(t, google, { now, limits: { perToken: 3 } });
  assert.equal((await post(TOKEN)).status, 200);
  assert.equal((await post(TOKEN)).status, 200, 'binnen 3 s: kein zweiter Weckruf');
  assert.equal(google.calls.send.length, 1);
  for (let i = 0; i < 2; i++) {
    now.advance(4000);
    assert.equal((await post(TOKEN)).status, 200);
  }
  now.advance(4000);
  const limited = await post(TOKEN);
  assert.equal(limited.status, 429);
  assert.ok(Number(limited.headers.get('retry-after')) > 0);
  assert.equal(google.calls.send.length, 3);
  assert.equal((await post(`${TOKEN}2`)).status, 200, 'andere Tokens sind frei');
  now.advance(60000);
  assert.equal((await post(TOKEN)).status, 200, 'nach einer Minute wieder');
});

test('Begrenzung je Adresse: hinter Caddy zählt X-Real-IP bzw. X-Forwarded-For', async (t) => {
  const now = clock();
  const google = await fakeGoogle(t);
  const { post } = await gateway(t, google, { now, limits: { perIp: 2 } });
  const a = { 'X-Real-IP': '203.0.113.7' };
  assert.equal((await post(`${TOKEN}1`, a)).status, 200);
  assert.equal((await post('ungueltig', a)).status, 404, 'auch ungültige Anfragen zählen');
  assert.equal((await post(`${TOKEN}2`, a)).status, 429);
  // Andere Adresse, gleiches /64 bei IPv6 zählt zusammen.
  const v6a = { 'X-Forwarded-For': '198.51.100.1, 2001:db8:1:2::10' };
  const v6b = { 'X-Forwarded-For': '2001:db8:1:2:aaaa::1' };
  assert.equal((await post(`${TOKEN}3`, v6a)).status, 200);
  assert.equal((await post(`${TOKEN}4`, v6b)).status, 200);
  assert.equal((await post(`${TOKEN}5`, v6b)).status, 429);
  now.advance(60000);
  assert.equal((await post(`${TOKEN}6`, a)).status, 200);
});

test('--exempt-addresses: ausgenommene Absender (Bridge-Gateway mit Mandanten) ohne Grenze je Adresse, andere wie immer', async (t) => {
  const now = clock();
  const google = await fakeGoogle(t);
  const { post } = await gateway(t, google, { now, limits: { perIp: 1 }, exemptAddresses: ['10.0.0.8', '2001:db8:5::1'] });
  const gw = { 'X-Real-IP': '10.0.0.8' };
  for (let i = 0; i < 4; i++) assert.equal((await post(`${TOKEN}g${i}`, gw)).status, 200, `Gateway ${i}`);
  // IPv6: das ganze /64 ist ausgenommen.
  for (let i = 0; i < 2; i++) assert.equal((await post(`${TOKEN}v${i}`, { 'X-Real-IP': `2001:db8:5:0:${i + 1}::7` })).status, 200);
  // Alle anderen: Grenze wie bisher.
  const other = { 'X-Real-IP': '203.0.113.7' };
  assert.equal((await post(`${TOKEN}o1`, other)).status, 200);
  assert.equal((await post(`${TOKEN}o2`, other)).status, 429);
  // Je Token gilt weiter (hier: eben erst geweckt – kein zweiter, aber kein 429 wegen der Adresse).
  assert.equal(google.calls.send.length, 7);
});

test('Gesamtbegrenzung schont das Kontingent bei Google', async (t) => {
  const google = await fakeGoogle(t);
  const { post } = await gateway(t, google, { limits: { total: 2 } });
  assert.equal((await post(`${TOKEN}1`)).status, 200);
  assert.equal((await post(`${TOKEN}2`)).status, 200);
  assert.equal((await post(`${TOKEN}3`)).status, 429);
});

test('Ohne Dienstkonto: 503, einmal im Log, der Rest läuft weiter', async (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-fcm-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const now = clock();
  const file = path.join(dir, 'firebase-service-account.json');
  const { gw, post, logs } = await gateway(t, null, { credentialsFile: file, now });
  assert.equal(gw.ready, false);
  assert.equal((await post(TOKEN)).status, 503);
  assert.equal((await post(TOKEN)).status, 503);
  assert.equal(logs.filter((l) => l.includes('kein Dienstkonto')).length, 1);
  // Nachträglich abgelegt: nach spätestens einer Minute genutzt.
  const google = await fakeGoogle(t);
  fs.writeFileSync(file, google.credentials);
  gw.fcmBase = google.base;
  assert.equal((await post(TOKEN)).status, 503, 'nicht bei jeder Anfrage nachsehen');
  now.advance(61000);
  assert.equal((await post(TOKEN)).status, 200);
  assert.equal(gw.stats().ready, true);
});

test('Antwortet Google zu langsam, bekommt der Absender 202', async (t) => {
  const google = await fakeGoogle(t);
  const gw = new FcmGateway({
    credentials: google.credentials,
    fcmBase: google.base,
    responseWaitMs: 50,
    fetch: async (url, init) => {
      if (String(url).includes('messages:send')) await new Promise((r) => setTimeout(r, 300));
      return fetch(url, init);
    },
  });
  const port = await gw.listen(0, '127.0.0.1');
  t.after(() => gw.close());
  const r = await fetch(`http://127.0.0.1:${port}/fcm/${TOKEN}`, { method: 'POST', body: 'wake' });
  assert.equal(r.status, 202);
  await new Promise((resolve) => setTimeout(resolve, 400));
  assert.equal(gw.stats().sent, 1, 'der Weckruf ging trotzdem raus');
});
