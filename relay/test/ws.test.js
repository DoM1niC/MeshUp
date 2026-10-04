'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const http = require('node:http');
const net = require('node:net');
const { KeyPair } = require('../src/noise');
const { Relay } = require('../src/relay');
const { RelayClient } = require('../src/client');
const { connectWs, acceptKey, originAllowed, frameHeader, OP } = require('../src/ws');
const { WakeProxy } = require('../src/wake');

const ORIGIN = 'https://meshup.3xd.eu';
const hex = (k) => k.publicKey.toString('hex');
const wait = (ms) => new Promise((r) => setTimeout(r, ms));

async function start(options = {}) {
  const relay = new Relay({ identity: KeyPair.generate(), name: 'ws-node', ...options.relay });
  const port = await relay.listen(0, '127.0.0.1');
  const wsPort = await relay.listenWs(0, '127.0.0.1', options.ws || {});
  return { relay, port, wsPort, url: `ws://127.0.0.1:${wsPort}/ws` };
}

/** Steuerverbindung wie ein Browser: per WebSocket, auch die Datenverbindungen. */
function wsClient(url, identity, origin = ORIGIN) {
  return RelayClient.connect({ identity, dial: () => connectWs(url, { origin }) });
}

/** Handshake von Hand – danach rohe Bytes, um kaputte Rahmen zu schicken. */
function rawUpgrade(port, { path = '/ws', origin = ORIGIN, version = '13', key = crypto.randomBytes(16).toString('base64') } = {}) {
  return new Promise((resolve, reject) => {
    const socket = net.connect({ host: '127.0.0.1', port });
    let buf = Buffer.alloc(0);
    socket.once('error', reject);
    socket.once('connect', () => {
      socket.write(
        [`GET ${path} HTTP/1.1`, `Host: 127.0.0.1:${port}`, 'Upgrade: websocket', 'Connection: Upgrade', `Sec-WebSocket-Key: ${key}`, `Sec-WebSocket-Version: ${version}`, ...(origin ? [`Origin: ${origin}`] : []), '', ''].join('\r\n'),
      );
    });
    const onData = (d) => {
      buf = Buffer.concat([buf, d]);
      const end = buf.indexOf('\r\n\r\n');
      if (end < 0) return;
      socket.off('data', onData);
      const head = buf.subarray(0, end).toString('latin1').split('\r\n');
      resolve({ socket, status: Number(head[0].split(' ')[1]), headers: head.slice(1), key, rest: buf.subarray(end + 4) });
    };
    socket.on('data', onData);
  });
}

/** Rahmen vom Client (maskiert, außer masked: false). */
function clientFrame(opcode, payload, { masked = true, fin = true, length = null } = {}) {
  const header = frameHeader(opcode, length ?? payload.length, masked);
  if (!fin) header[0] &= 0x7f;
  if (!masked) return Buffer.concat([header, payload]);
  const mask = crypto.randomBytes(4);
  const body = Buffer.from(payload);
  for (let i = 0; i < body.length; i++) body[i] ^= mask[i & 3];
  return Buffer.concat([header, mask, body]);
}

/** Liest den nächsten Rahmen vom Server (unmaskiert): {opcode, payload}. */
function readServerFrame(socket, initial = Buffer.alloc(0)) {
  return new Promise((resolve, reject) => {
    let buf = initial;
    const tryParse = () => {
      if (buf.length < 2) return false;
      let len = buf[1] & 0x7f;
      let off = 2;
      if (len === 126) {
        if (buf.length < 4) return false;
        len = buf.readUInt16BE(2);
        off = 4;
      } else if (len === 127) {
        if (buf.length < 10) return false;
        len = Number(buf.readBigUInt64BE(2));
        off = 10;
      }
      if (buf.length < off + len) return false;
      socket.off('data', onData);
      resolve({ opcode: buf[0] & 0x0f, payload: buf.subarray(off, off + len) });
      return true;
    };
    const onData = (d) => {
      buf = Buffer.concat([buf, d]);
      tryParse();
    };
    if (!tryParse()) socket.on('data', onData);
    socket.once('error', reject);
  });
}

test('Accept-Schlüssel und Herkunft wie in RFC 6455', () => {
  assert.equal(acceptKey('dGhlIHNhbXBsZSBub25jZQ=='), 's3pPLMBiTxaQ9kYGzzhZRbK+xOo=');
  const allowed = ['https://meshup.3xd.eu', 'http://localhost', 'http://127.0.0.1'];
  assert.ok(originAllowed('https://meshup.3xd.eu', allowed));
  assert.ok(originAllowed('http://localhost:8080', allowed), 'localhost mit beliebigem Port');
  assert.ok(originAllowed('http://127.0.0.1:47490', allowed));
  assert.ok(!originAllowed('http://meshup.3xd.eu', allowed), 'nur https');
  assert.ok(!originAllowed('https://meshup.3xd.eu.evil.example', allowed));
  assert.ok(!originAllowed('https://evil.example', allowed));
  assert.ok(!originAllowed(undefined, allowed), 'ohne Origin nicht');
  assert.ok(!originAllowed('null', allowed));
  assert.ok(originAllowed(undefined, ['*']), 'mit * auch ohne Origin');
});

test('Handshake: richtige Antwort, falsche Herkunft, falscher Pfad, alte Version, kein Upgrade', async (t) => {
  const { relay, wsPort } = await start();
  t.after(() => relay.close());

  const ok = await rawUpgrade(wsPort);
  assert.equal(ok.status, 101);
  assert.ok(ok.headers.includes(`Sec-WebSocket-Accept: ${acceptKey(ok.key)}`));
  ok.socket.destroy();

  assert.equal((await rawUpgrade(wsPort, { origin: 'https://evil.example' })).status, 403);
  assert.equal((await rawUpgrade(wsPort, { origin: null })).status, 403, 'ohne Origin');
  assert.equal((await rawUpgrade(wsPort, { path: '/anders' })).status, 404);
  assert.equal((await rawUpgrade(wsPort, { version: '8' })).status, 426);
  assert.equal((await rawUpgrade(wsPort, { key: 'kurz' })).status, 400);

  const plain = await new Promise((resolve) => http.get(`http://127.0.0.1:${wsPort}/ws`, resolve));
  assert.equal(plain.statusCode, 426);
  plain.resume();

  await assert.rejects(connectWs(`ws://127.0.0.1:${wsPort}/ws`, { origin: 'https://evil.example' }), (e) => e.status === 403);
});

test('Steuerkanal über WebSocket: Anmeldung, gegenseitige Erreichbarkeit mit einem TCP-Gerät', async (t) => {
  const { relay, port, url } = await start();
  t.after(() => relay.close());
  const browser = KeyPair.generate();
  const phone = KeyPair.generate();
  const cb = await wsClient(url, browser);
  t.after(() => cb.close());
  assert.equal(cb.info.name, 'ws-node');
  assert.deepEqual(cb.relayKey, relay.identity.publicKey);

  cb.send({ t: 'watch', keys: [hex(phone)] });
  assert.deepEqual((await cb.next('online')).keys, []);
  const cp = await RelayClient.connect({ host: '127.0.0.1', port, identity: phone });
  t.after(() => cp.close());
  const presence = cb.next('presence');
  cp.send({ t: 'watch', keys: [hex(browser)] });
  assert.deepEqual((await cp.next('online')).keys, [hex(browser)]);
  assert.deepEqual(await presence, { t: 'presence', key: hex(phone), online: true });
  assert.equal(relay.stats().ws, 1);

  // Pings des Nodes beantwortet der Client (RelayClient), Pings des Clients der Node.
  cb.send({ t: 'ping' });
  await cb.next('pong');

  // Browser zu: Das Handy erfährt es wie bei TCP.
  const gone = cp.next('presence');
  cb.close();
  assert.deepEqual(await gone, { t: 'presence', key: hex(browser), online: false });
  await wait(20);
  assert.equal(relay.stats().ws, 0);
});

test('Datentunnel zwischen Browser (WebSocket) und Handy (TCP) – große Mengen in beide Richtungen', async (t) => {
  const { relay, port, url } = await start();
  t.after(() => relay.close());
  const browser = KeyPair.generate();
  const phone = KeyPair.generate();
  const cb = await wsClient(url, browser);
  const cp = await RelayClient.connect({ host: '127.0.0.1', port, identity: phone });
  t.after(() => {
    cb.close();
    cp.close();
  });
  cb.send({ t: 'watch', keys: [] });
  await cb.next('online');

  // Das Handy fragt an (wie DesktopBridge über den Node), der Browser nimmt an.
  const incoming = cb.next('incoming');
  cp.send({ t: 'connect', key: hex(browser), ref: 1 });
  const ready = await cp.next('ready');
  const inc = await incoming;
  assert.equal(inc.from, hex(phone));
  const [sp, sb] = await Promise.all([cp.openData(ready.token), cb.openData(inc.token)]);
  t.after(() => {
    sp.destroy();
    sb.destroy();
  });

  const collect = (socket, n) =>
    new Promise((resolve) => {
      const parts = [];
      let got = 0;
      socket.on('data', (d) => {
        parts.push(d);
        got += d.length;
        if (got >= n) resolve(Buffer.concat(parts));
      });
    });
  const up = crypto.randomBytes(1536 * 1024);
  const down = crypto.randomBytes(3 * 1024 * 1024 + 17);
  const atPhone = collect(sp, up.length);
  const atBrowser = collect(sb, down.length);
  // In ungleichen Stücken – die Nachrichtengrenzen des WebSockets spielen keine Rolle.
  for (let i = 0; i < up.length; i += 70001) sb.write(up.subarray(i, i + 70001));
  sp.write(down);
  assert.ok((await atPhone).equals(up), 'Browser → Handy');
  assert.ok((await atBrowser).equals(down), 'Handy → Browser');
  assert.equal(relay.stats().tunnels, 1);

  // Schließt der Browser, ist auch der Tunnel zum Handy weg.
  const closed = new Promise((resolve) => sp.once('close', resolve));
  sb.destroy();
  await closed;
  await wait(10);
  assert.equal(relay.stats().tunnels, 0);
});

test('Ping vom Client bekommt Pong; ein stummer Browser wird getrennt', async (t) => {
  const { relay, wsPort } = await start({ ws: { socketOptions: { pingMs: 150, deadMs: 450 } } });
  t.after(() => relay.close());
  const { socket, rest } = await rawUpgrade(wsPort);
  t.after(() => socket.destroy());
  socket.write(clientFrame(OP.PING, Buffer.from('hallo')));
  const pong = await readServerFrame(socket, rest);
  assert.equal(pong.opcode, OP.PONG);
  assert.equal(pong.payload.toString(), 'hallo');
  // Nach 150 ms Stille pingt der Node selbst …
  const ping = await readServerFrame(socket);
  assert.equal(ping.opcode, OP.PING);
  // … und ohne jede Antwort trennt er nach 450 ms.
  await new Promise((resolve) => socket.once('close', resolve));
  assert.equal(relay.stats().ws, 0);
});

test('Kaputte Rahmen: Text, unmaskiert, zu groß, Fortsetzung ohne Anfang', async (t) => {
  const { relay, wsPort } = await start();
  t.after(() => relay.close());
  const closeCode = async (bytes) => {
    const { socket, rest } = await rawUpgrade(wsPort);
    socket.write(bytes);
    const f = await readServerFrame(socket, rest);
    socket.destroy();
    assert.equal(f.opcode, OP.CLOSE);
    return f.payload.readUInt16BE(0);
  };
  assert.equal(await closeCode(clientFrame(OP.TEXT, Buffer.from('{"t":"x"}'))), 1003);
  assert.equal(await closeCode(clientFrame(OP.BINARY, Buffer.from([0x4d, 0x53, 0x48, 0x52, 0x01]), { masked: false })), 1002);
  assert.equal(await closeCode(clientFrame(OP.BINARY, Buffer.alloc(0), { length: 64 * 1024 * 1024 })), 1009);
  assert.equal(await closeCode(clientFrame(OP.CONT, Buffer.from('x'))), 1002);
  // Close vom Client wird mit demselben Code beantwortet.
  assert.equal(await closeCode(clientFrame(OP.CLOSE, Buffer.from([0x03, 0xe8]))), 1000);
});

test('Geteilte Nachrichten und Steuerrahmen dazwischen ergeben den Bytestrom', async (t) => {
  const { relay, wsPort } = await start();
  t.after(() => relay.close());
  const { socket, rest } = await rawUpgrade(wsPort);
  t.after(() => socket.destroy());
  // „MSHR“ 0x02 + unbekanntes Token in drei Teilen, dazwischen ein Ping: Der Node liest 21 Byte und weist ab.
  const token = Buffer.alloc(16, 7);
  const rejected = new Promise((resolve) => relay.once('rejected', resolve));
  socket.write(clientFrame(OP.BINARY, Buffer.from([0x4d, 0x53]), { fin: false }));
  socket.write(clientFrame(OP.PING, Buffer.from('p')));
  socket.write(clientFrame(OP.CONT, Buffer.from([0x48, 0x52, 0x02, ...token.subarray(0, 4)]), { fin: false }));
  socket.write(clientFrame(OP.CONT, token.subarray(4)));
  const pong = await readServerFrame(socket, rest);
  assert.equal(pong.opcode, OP.PONG);
  assert.match((await rejected).message, /Unbekanntes Token/);
});

test('Weckruf über den Node: nur erlaubte Rechner, wie die App, begrenzt, eigene FCM-Adressen direkt', async (t) => {
  const seen = [];
  let status = 201;
  const push = http.createServer((req, res) => {
    const body = [];
    req.on('data', (d) => body.push(d));
    req.on('end', () => {
      seen.push({ url: req.url, method: req.method, ttl: req.headers.ttl, urgency: req.headers.urgency, body: Buffer.concat(body).toString() });
      res.writeHead(status);
      res.end();
    });
  });
  await new Promise((resolve) => push.listen(0, '127.0.0.1', resolve));
  t.after(() => push.close());
  const pushHost = `127.0.0.1:${push.address().port}`;
  let clock = 1_000_000;
  const fcmCalls = [];
  const fcm = { wake: async (token, opts) => (fcmCalls.push({ token, ...opts }), { status: 200 }) };
  const waker = new WakeProxy({ hosts: [pushHost], fcmHosts: ['mesh-node1.3xd.eu'], fcm, insecure: true, now: () => clock, limits: { perUrl: 2 } });
  const { relay, url } = await start({ relay: { waker } });
  t.after(() => relay.close());
  const cb = await wsClient(url, KeyPair.generate());
  t.after(() => cb.close());
  assert.ok(cb.info.features.includes('wake'));
  assert.deepEqual(cb.info.wake.hosts.sort(), [pushHost, 'mesh-node1.3xd.eu'].sort());

  const target = `http://${pushHost}/upAbC?up=1`;
  assert.deepEqual(await cb.request({ t: 'wake', push: target }), { t: 'woken', ref: 1, status: 'sent' });
  assert.deepEqual(seen.at(-1), { url: '/upAbC?up=1', method: 'POST', ttl: '60', urgency: 'high', body: 'wake' });

  // Gleich noch einmal (zweiter Tab): kein zweiter POST.
  assert.equal((await cb.request({ t: 'wake', push: target })).status, 'sent');
  assert.equal(seen.length, 1);

  clock += 5000;
  status = 410;
  assert.equal((await cb.request({ t: 'wake', push: target })).status, 'gone', 'abgemeldete Adresse');
  clock += 5000;
  const limited = await cb.request({ t: 'wake', push: target });
  assert.equal(limited.status, 'limited');
  assert.ok(limited.retryAfter > 0);

  assert.equal((await cb.request({ t: 'wake', push: 'https://evil.example/hook' })).status, 'not-allowed');
  assert.equal((await cb.request({ t: 'wake', push: 'https://user:pw@mesh-node1.3xd.eu/fcm/x' })).status, 'invalid');
  assert.equal((await cb.request({ t: 'wake', push: 'kein-link' })).status, 'invalid');

  const token = 'fcmToken_abc:DEF-123.xyz_0123456789';
  assert.equal((await cb.request({ t: 'wake', push: `https://mesh-node1.3xd.eu/fcm/${token}` })).status, 'sent');
  assert.equal(fcmCalls.length, 1);
  assert.equal(fcmCalls[0].token, token);
  assert.equal(fcmCalls[0].priority, 'HIGH');
  assert.equal(fcmCalls[0].ttl, 60);
  assert.equal(seen.length, 2, 'FCM direkt, ohne HTTP');
});

test('Ohne Weckrufe kündigt der Node sie nicht an und ignoriert die Bitte', async (t) => {
  const { relay, url } = await start();
  t.after(() => relay.close());
  const cb = await wsClient(url, KeyPair.generate());
  t.after(() => cb.close());
  assert.ok(!cb.info.features.includes('wake'));
  assert.equal(cb.info.wake, undefined);
  cb.send({ t: 'wake', push: 'https://ntfy.sh/up1', ref: 1 });
  cb.send({ t: 'ping' });
  const next = await cb.next('message');
  assert.equal(next.t, 'pong', 'keine Antwort auf wake');
});
