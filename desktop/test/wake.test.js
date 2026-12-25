'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const { PhoneWaker, validEndpoint, GAPS_MS } = require('../src/main/wake');

test('Push-Adresse: nur https mit richtigem Hostnamen', () => {
  assert.equal(validEndpoint('https://push-gateway.messenger.3dns.eu/upAbC123?up=1'), 'https://push-gateway.messenger.3dns.eu/upAbC123?up=1');
  assert.equal(validEndpoint('http://push.example.org/up'), null);
  assert.equal(validEndpoint('https://localhost/up'), null);
  assert.equal(validEndpoint('https://router.local/up'), null);
  assert.equal(validEndpoint('https://192.168.1.2/up'), null);
  assert.equal(validEndpoint('https://[::1]/up'), null);
  assert.equal(validEndpoint('https://user:pw@push.example.org/up'), null);
  assert.equal(validEndpoint('https://intranet/up'), null);
  assert.equal(validEndpoint(null), null);
  assert.equal(validEndpoint(`https://push.example.org/${'x'.repeat(600)}`), null);
});

// FCM über den Mesh-Node (meshup_node, internal/push): Token mit Doppelpunkt, Base64url-Zeichen.
const FCM_ADDRESS = `https://mesh-node1.3xd.eu/fcm/dXk3c1RfTgS:APA91b${'Gx-_7'.repeat(28)}`;

test('Push-Adresse über FCM (Mesh-Node) gilt wie jede https-Adresse', () => {
  assert.equal(validEndpoint(FCM_ADDRESS), FCM_ADDRESS);
  assert.equal(validEndpoint('http://mesh-node1.3xd.eu/fcm/abc'), null, 'nur https');
});

test('Weckruf an die FCM-Adresse: derselbe POST wie an ntfy', async () => {
  const calls = [];
  const waker = new PhoneWaker({
    fetch: async (url, init) => {
      calls.push({ url, init });
      return { status: 200 };
    },
  });
  assert.equal(await waker.wake(FCM_ADDRESS), true);
  assert.equal(calls[0].url, FCM_ADDRESS);
  assert.equal(calls[0].init.method, 'POST');
  assert.equal(calls[0].init.headers.Urgency, 'high', 'der Node macht daraus android.priority HIGH');
  assert.equal(calls[0].init.headers.TTL, '60');
  // 410 (Token abgemeldet) bzw. 503 (Node ohne Dienstkonto): fehlgeschlagen, ohne Ausnahme.
  for (const status of [410, 503]) {
    const w = new PhoneWaker({ fetch: async () => ({ status }) });
    assert.equal(await w.wake(FCM_ADDRESS), false);
  }
});

test('Weckruf wie in der App: POST „wake“, dringend, kurze Lebensdauer', async () => {
  const calls = [];
  const waker = new PhoneWaker({
    fetch: async (url, init) => {
      calls.push({ url, init });
      return { status: 201 };
    },
  });
  assert.equal(await waker.wake('https://push.example.org/upX?up=1'), true);
  assert.equal(calls.length, 1);
  assert.equal(calls[0].url, 'https://push.example.org/upX?up=1');
  assert.equal(calls[0].init.method, 'POST');
  assert.equal(Buffer.from(calls[0].init.body).toString(), 'wake');
  assert.equal(calls[0].init.headers.Urgency, 'high');
  assert.equal(calls[0].init.redirect, 'manual');
  assert.equal(waker.last.ok, true);
  assert.equal(await waker.wake('http://unsicher.example.org/up'), null, 'ungültige Adresse: nichts senden');
});

test('Sparsam: wachsende Abstände, bis sich das Handy meldet', async () => {
  let now = 1_000_000;
  let sent = 0;
  const waker = new PhoneWaker({
    now: () => now,
    fetch: async () => {
      sent++;
      return { status: 200 };
    },
  });
  const url = 'https://push.example.org/up';
  assert.equal(await waker.wake(url), true, 'erster Weckruf sofort');
  assert.equal(await waker.wake(url), null, 'gleich danach nicht noch einmal');
  now += GAPS_MS[1];
  assert.equal(await waker.wake(url), true);
  now += GAPS_MS[2] - 1;
  assert.equal(await waker.wake(url), null);
  now += 1;
  assert.equal(await waker.wake(url), true);
  assert.equal(sent, 3);
  waker.reset();
  assert.equal(await waker.wake(url), true, 'nach dem Melden wieder sofort');
});

test('Von selbst nur begrenzt oft – sitzt jemand am Computer, alle 30 Minuten', async () => {
  let now = 0;
  const waker = new PhoneWaker({ now: () => now, fetch: async () => ({ status: 200 }) });
  const url = 'https://push.example.org/up';
  let automatic = 0;
  for (let i = 0; i < 20; i++) {
    if (await waker.wake(url)) automatic++;
    now += 30 * 60000;
  }
  assert.equal(automatic, GAPS_MS.length, 'danach nicht mehr von selbst');
  assert.equal(await waker.wake(url, { user: true }), true, 'Fenster geholt: doch wecken');
  now += 60000;
  assert.equal(await waker.wake(url, { user: true }), null, 'aber nicht öfter als alle 30 Minuten');
  now += 30 * 60000;
  assert.equal(await waker.wake(url, { user: true }), true);
});

test('Fehlschlag wird gemerkt, wirft aber nicht', async () => {
  const waker = new PhoneWaker({
    fetch: async () => {
      throw new Error('offline');
    },
  });
  assert.equal(await waker.wake('https://push.example.org/up'), false);
  assert.equal(waker.last.ok, false);
  const gone = new PhoneWaker({ fetch: async () => ({ status: 404 }) });
  assert.equal(await gone.wake('https://push.example.org/up'), false);
});
