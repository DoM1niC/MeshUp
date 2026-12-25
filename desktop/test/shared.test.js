'use strict';

/*
 * Geteilter Protokoll-Code (src/shared) – am Computer (Node) und in der Browser-Variante: nicht exportierbarer
 * WebCrypto-Schlüssel, WebSocket statt TCP, Tunnel über einen echten Mesh-Node (tools/mesh-node.js) mit dem simulierten
 * Handy auf der anderen Seite (TCP wie die App).
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const http = require('node:http');
const net = require('node:net');
const os = require('node:os');
const path = require('node:path');
const bytes = require('../src/shared/bytes');
const { KeyPair, HandshakeState } = require('../src/shared/noise');
const { LinkEndpoint } = require('../src/shared/link');
const { RelayLink } = require('../src/shared/relay');
const { WebSocketSocket } = require('../src/shared/wssocket');
const { PhoneWaker } = require('../src/shared/wake');
const { connectPhone, phoneAtRelay, parsePairing } = require('../tools/phone-sim');
const { startMeshNode, freePort } = require('../tools/mesh-node');
const vector = require('./noise_xx_vector.json');

const once = (emitter, event) => new Promise((resolve) => emitter.once(event, (...args) => resolve(args)));
const wait = (ms) => new Promise((r) => setTimeout(r, ms));

/** Gespeichertes Handy im Speicher – wie WebStore im Browser bzw. Store am Computer. */
function memoryStore() {
  return {
    phone: null,
    setPhone(p) {
      this.phone = p;
    },
    touchPhone(name, details = {}) {
      if (this.phone) this.phone = { ...this.phone, ...details, name: name || this.phone.name, lastSeen: Date.now() };
    },
    clearPhone() {
      this.phone = null;
    },
  };
}

test('Bytes: Base64, Base64url, Hex wie Buffer, Vergleich in konstanter Zeit', () => {
  for (const n of [0, 1, 2, 3, 4, 31, 32, 33, 1000]) {
    const b = Buffer.from(Array.from({ length: n }, (_, i) => (i * 37 + n) & 0xff));
    assert.equal(bytes.base64(b), b.toString('base64'));
    assert.equal(bytes.base64url(b), b.toString('base64url'));
    assert.equal(bytes.hex(b), b.toString('hex'));
    assert.deepEqual(bytes.fromBase64(b.toString('base64')), b);
    assert.deepEqual(bytes.fromBase64(b.toString('base64url')), b);
    assert.deepEqual(bytes.fromHex(b.toString('hex')), b);
  }
  assert.ok(Buffer.isBuffer(bytes.concat([Uint8Array.of(1), Uint8Array.of(2)])), 'unter Node Buffer');
  assert.ok(bytes.equal(Uint8Array.of(1, 2), Buffer.from([1, 2])));
  assert.ok(!bytes.equal(Uint8Array.of(1, 2), Uint8Array.of(1, 3)));
  assert.ok(!bytes.equal(Uint8Array.of(1, 2), Uint8Array.of(1)));
  assert.ok(!bytes.equal(null, Uint8Array.of(1)));
  assert.throws(() => bytes.fromBase64('a$b'));
  assert.equal(bytes.text(bytes.utf8('Grüße 👋')), 'Grüße 👋');
});

test('Noise asynchron (Browser-Variante) liefert dieselben Bytes wie die cacophony-Testvektoren', async () => {
  const hex = (s) => Buffer.from(s, 'hex');
  const init = new HandshakeState({ initiator: true, prologue: hex(vector.init_prologue), s: KeyPair.fromPrivate(hex(vector.init_static)), e: KeyPair.fromPrivate(hex(vector.init_ephemeral)) });
  const resp = new HandshakeState({ initiator: false, prologue: hex(vector.resp_prologue), s: KeyPair.fromPrivate(hex(vector.resp_static)), e: KeyPair.fromPrivate(hex(vector.resp_ephemeral)) });
  for (let i = 0; i < 3; i++) {
    const m = vector.messages[i];
    const [sender, receiver] = i % 2 === 0 ? [init, resp] : [resp, init];
    assert.deepEqual(await sender.writeMessageAsync(hex(m.payload)), hex(m.ciphertext), `Nachricht ${i}`);
    assert.deepEqual(await receiver.readMessageAsync(hex(m.ciphertext)), hex(m.payload));
  }
  assert.deepEqual(init.handshakeHash, hex(vector.handshake_hash));
});

test('Nicht exportierbarer WebCrypto-Schlüssel: Handshake geht, auslesen nicht', async () => {
  const browser = await KeyPair.generateNonExtractable();
  assert.ok(browser, 'WebCrypto X25519 verfügbar');
  assert.equal(browser.privateKey, null);
  assert.equal(browser.cryptoKey.extractable, false);
  await assert.rejects(globalThis.crypto.subtle.exportKey('pkcs8', browser.cryptoKey));
  assert.throws(() => browser.dh(KeyPair.generate().publicKey), /asynchron/);

  // Browser antwortet (wie gegenüber dem Handy), die Gegenseite rechnet synchron mit rohem Schlüssel.
  const phone = KeyPair.generate();
  const prologue = bytes.utf8('MeshUp-desktop/1');
  const init = new HandshakeState({ initiator: true, prologue, s: phone });
  const resp = new HandshakeState({ initiator: false, prologue, s: browser });
  await resp.readMessageAsync(init.writeMessage());
  assert.equal(bytes.text(init.readMessage(await resp.writeMessageAsync(bytes.utf8('{"name":"Browser"}')))), '{"name":"Browser"}');
  assert.equal(bytes.text(await resp.readMessageAsync(init.writeMessage(bytes.utf8('hallo')))), 'hallo');
  assert.deepEqual(init.remoteStaticKey, browser.publicKey);
  assert.deepEqual(resp.remoteStaticKey, phone.publicKey);
  const a = init.split();
  const b = resp.split();
  assert.equal(bytes.text(b.recv.decryptWithAd(new Uint8Array(0), a.send.encryptWithAd(new Uint8Array(0), bytes.utf8('x')))), 'x');
});

test('QR-Code des Browsers: ohne Adressen, mit r=1 – ältere Handys können ihn nicht nutzen', () => {
  const endpoint = new LinkEndpoint({ identity: KeyPair.generate(), store: memoryStore(), name: 'Browser (Firefox, Linux)', relay: 'mesh-node1.3xd.eu' });
  endpoint.rotateSecret();
  const p = endpoint.pairing();
  endpoint.stop();
  assert.match(p.uri, /^meshup:\/\/link\?k=[\w-]{43}&s=[\w-]{22}&r=1&n=Browser%20\(Firefox%2C%20Linux\)&v=1$/);
  assert.deepEqual(p.addresses, []);
  const parsed = parsePairing(p.uri);
  assert.ok(parsed.relay);
  assert.deepEqual(parsed.addresses, []);
  assert.equal(parsed.name, 'Browser (Firefox, Linux)');
});

/** Mesh-Node mit WebSocket wie auf dem Router; Browser per WebSocket (globales WebSocket wie im Browser). */
async function startNode(options = {}) {
  const node = await startMeshNode({ ws: true, ...options });
  return { node, port: node.port, url: `ws://127.0.0.1:${node.wsPort}/ws` };
}

/** Wie MeshUp im Browser: Schlüssel aus WebCrypto, LinkEndpoint, angemeldet am Node per WebSocket. */
async function startBrowser(url, { identity = null, store = memoryStore() } = {}) {
  const keys = identity || (await KeyPair.generateNonExtractable());
  const endpoint = new LinkEndpoint({ identity: keys, store, name: 'Browser (Test, Linux)', kind: 'browser', relay: 'test-node' });
  const link = new RelayLink({
    dial: () => WebSocketSocket.connect(url),
    identity: keys,
    onTunnel: (socket) => endpoint.accept(socket).catch((e) => {
      socket.destroy();
      endpoint.emit('rejected', e);
    }),
    backoff: [50, 100],
  });
  endpoint.rotateSecret();
  link.start();
  if (store.phone) link.watch([store.phone.key]);
  endpoint.on('paired', (s) => link.watch([s.phoneKey]));
  await waitFor(() => link.state === 'online');
  return { keys, endpoint, link, store, stop: () => (link.stop(), endpoint.stop()) };
}

async function waitFor(fn, timeout = 5000) {
  const until = Date.now() + timeout;
  while (!fn()) {
    if (Date.now() > until) throw new Error('Zeitüberschreitung');
    await wait(10);
  }
}

test('Browser ↔ Handy über den Mesh-Node: koppeln, anfragen, Erreichbarkeit, neu verbinden ohne Geheimnis', async (t) => {
  const node = await startNode();
  t.after(() => node.node.close());
  const browser = await startBrowser(node.url);
  t.after(() => browser.stop());
  const pairing = parsePairing(browser.endpoint.pairing().uri);
  assert.deepEqual(pairing.key, Buffer.from(browser.keys.publicKey));

  // Handy: am Node angemeldet (TCP), fragt einen Tunnel zum Browser an und koppelt darin mit dem Geheimnis.
  const phoneKeys = KeyPair.generate();
  const phoneKey = bytes.hex(phoneKeys.publicKey);
  const browserKey = bytes.hex(browser.keys.publicKey);
  const phone = await phoneAtRelay({ host: '127.0.0.1', port: node.port, identity: phoneKeys, watch: [browserKey] });
  t.after(() => phone.close());
  const handler = (req) => {
    if (req.t === 'chats') return { chats: [{ id: 'c1', title: 'Ben' }] };
    throw new Error('unbekannt');
  };
  const session = once(browser.endpoint, 'session');
  const first = await connectPhone({ socket: await phone.tunnel(browserKey), desktopKey: pairing.key, identity: phoneKeys, secret: pairing.secret, name: 'Annas Handy', handler, features: { api: 9, calls: 1 } });
  const [s] = await session;
  assert.equal(first.info.kind, 'browser', 'Art im Handshake');
  assert.equal(first.info.name, 'Browser (Test, Linux)');
  assert.equal(browser.store.phone.key, phoneKey);
  assert.match(s.address, /^127\.0\.0\.1:\d+$/, 'Tunnel über den Node');
  assert.deepEqual(await s.request('chats'), { chats: [{ id: 'c1', title: 'Ben' }] });

  // Gekoppelt: Beide beobachten einander und sehen sich am Node.
  await phone.waitOnline(browserKey);
  await waitFor(() => browser.link.isOnline(phoneKey));

  // Große Ereignisse in mehreren Stücken durch WebSocket und Tunnel.
  const big = 'ü'.repeat(200000);
  const event = once(s, 'event');
  first.send({ t: 'event', e: 'messages', chat: 'c1', messages: [{ text: big }] });
  assert.equal((await event)[0].messages[0].text, big);

  // Tunnel weg (Funkloch): Das Handy baut einen neuen auf, ohne Geheimnis.
  first.close();
  await once(browser.endpoint, 'closed');
  const again = once(browser.endpoint, 'session');
  const second = await connectPhone({ socket: await phone.tunnel(browserKey), desktopKey: pairing.key, identity: phoneKeys, secret: null, name: 'Annas Handy', handler, features: { api: 9 } });
  await again;
  assert.ok(browser.endpoint.session);

  // Abmelden im Browser: Das Handy erfährt es ({t: 'unlinked'}) und vergisst den Browser.
  const closed = once(browser.endpoint, 'closed');
  browser.endpoint.unlink({ notify: true });
  await second.closed;
  assert.ok(second.unlinkedByComputer);
  await closed;
  assert.equal(browser.store.phone, null);
});

test('Fremdes Handy über den Node wird abgewiesen; ohne Kopplung gilt nur das Geheimnis', async (t) => {
  const node = await startNode();
  t.after(() => node.node.close());
  const store = memoryStore();
  store.setPhone({ key: 'ab'.repeat(32), name: 'Annas Handy' });
  const browser = await startBrowser(node.url, { store });
  t.after(() => browser.stop());
  const browserKey = bytes.hex(browser.keys.publicKey);
  const stranger = KeyPair.generate();
  const phone = await phoneAtRelay({ host: '127.0.0.1', port: node.port, identity: stranger, watch: [browserKey] });
  t.after(() => phone.close());
  const rejected = once(browser.endpoint, 'rejected');
  const messages = [];
  const conn = await connectPhone({ socket: await phone.tunnel(browserKey), desktopKey: Buffer.from(browser.keys.publicKey), identity: stranger, secret: null });
  conn.onMessage((m) => messages.push(m));
  const [e] = await rejected;
  assert.equal(e.reason, 'unknown-phone');
  await conn.closed;
  assert.deepEqual(messages, [{ t: 'rejected', reason: 'unknown-phone' }]);
  // Erreichbarkeit sieht der Fremde nicht: Der Browser beobachtet nur sein Handy.
  await wait(50);
  assert.ok(!phone.online.has(browserKey));
});

test('Weckruf aus dem Browser über den Node (wake.js) – mit den Abständen des Computers', async (t) => {
  const seen = [];
  const push = http.createServer((req, res) => {
    seen.push({ url: req.url, urgency: req.headers.urgency });
    req.resume();
    res.writeHead(201);
    res.end();
  });
  await new Promise((resolve) => push.listen(0, '127.0.0.1', resolve));
  t.after(() => push.close());
  const host = `127.0.0.1:${push.address().port}`;
  const node = await startNode({ wakeHosts: [host], insecureWake: true });
  t.after(() => node.node.close());
  const browser = await startBrowser(node.url);
  t.after(() => browser.stop());
  assert.deepEqual(browser.link.wakeHosts, [host]);
  // validEndpoint verlangt https mit Hostnamen – der Test-Push-Server spricht http, darum direkt über den Node.
  assert.deepEqual(await browser.link.wake(`http://${host}/upX?up=1`), { status: 'sent', retryAfter: undefined });
  assert.deepEqual(seen, [{ url: '/upX?up=1', urgency: 'high' }]);
  assert.equal((await browser.link.wake('https://ntfy.example/up1')).status, 'not-allowed');

  // PhoneWaker mit send: dieselben Abstände wie am Computer, der POST geht über den Node.
  const sent = [];
  let now = 0;
  const waker = new PhoneWaker({ now: () => now, send: async (url) => (sent.push(url), true) });
  assert.equal(await waker.wake('https://push.example.org/upA?up=1'), true);
  assert.equal(await waker.wake('https://push.example.org/upA?up=1'), null, 'noch nicht fällig');
  now = 60000;
  assert.equal(await waker.wake('https://push.example.org/upA?up=1'), true);
  assert.deepEqual(sent, ['https://push.example.org/upA?up=1', 'https://push.example.org/upA?up=1']);
});

test('Node weg und wieder da: Der Browser meldet sich von selbst neu an und sieht sein Handy wieder', async (t) => {
  const data = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-node-'));
  t.after(() => fs.rmSync(data, { recursive: true, force: true }));
  // Derselbe Schlüssel (Datenordner) und dieselben Ports nach dem Neustart.
  let node = await startMeshNode({ ws: true, data, port: await freePort() });
  const { port, wsPort } = node;
  const url = `ws://127.0.0.1:${wsPort}/ws`;
  const phoneKeys = KeyPair.generate();
  const store = memoryStore();
  store.setPhone({ key: bytes.hex(phoneKeys.publicKey), name: 'Handy' });
  const browser = await startBrowser(url, { store });
  t.after(() => browser.stop());
  const browserKey = bytes.hex(browser.keys.publicKey);
  let phone = await phoneAtRelay({ host: '127.0.0.1', port, identity: phoneKeys, watch: [browserKey] });
  await waitFor(() => browser.link.isOnline(store.phone.key));

  const states = [];
  browser.link.on('state', (s) => states.push(s));
  phone.close();
  await node.close();
  await waitFor(() => browser.link.state !== 'online');
  assert.ok(!browser.link.isOnline(store.phone.key));

  node = await startMeshNode({ ws: true, data, port, wsPort });
  t.after(() => node.close());
  phone = await phoneAtRelay({ host: '127.0.0.1', port, identity: phoneKeys, watch: [browserKey] });
  t.after(() => phone.close());
  await waitFor(() => browser.link.isOnline(store.phone.key), 8000);
  assert.equal(browser.link.state, 'online');
  assert.ok(states.includes('connecting') || states.includes('offline'));
});

/** Kleinster WebSocket-Server unter /ws: schickt jeden Binär-Rahmen (unter 126 Byte) zurück, bestätigt das Schließen. */
function echoServer() {
  const server = http.createServer((req, res) => res.writeHead(426).end());
  server.on('upgrade', (req, socket) => {
    if (req.url !== '/ws') return socket.end('HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n');
    const accept = crypto.createHash('sha1').update(`${req.headers['sec-websocket-key']}258EAFA5-E914-47DA-95CA-C5AB0DC85B11`).digest('base64');
    socket.write(`HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ${accept}\r\n\r\n`);
    let buf = Buffer.alloc(0);
    socket.on('error', () => {});
    socket.on('data', (chunk) => {
      buf = Buffer.concat([buf, chunk]);
      for (let size; buf.length >= 6 && buf.length >= (size = 6 + (buf[1] & 0x7f)); buf = buf.subarray(size)) {
        const mask = buf.subarray(2, 6);
        const data = Buffer.from(buf.subarray(6, size)).map((b, i) => b ^ mask[i % 4]);
        socket.write(Buffer.concat([Buffer.from([buf[0], data.length]), data]));
        if ((buf[0] & 0x0f) === 0x8) return socket.end();
      }
    });
    return undefined;
  });
  return server;
}

test('Socket-Adapter: WebSocket des Browsers verhält sich wie ein net.Socket', async (t) => {
  const server = echoServer();
  const port = await new Promise((resolve) => server.listen(0, '127.0.0.1', () => resolve(server.address().port)));
  t.after(() => server.close());
  const socket = await WebSocketSocket.connect(`ws://127.0.0.1:${port}/ws`);
  assert.equal(socket.label, `127.0.0.1:${port}`);
  const got = [];
  socket.on('data', (d) => got.push(d));
  assert.ok(socket.write(bytes.utf8('hallo ')));
  socket.write(bytes.utf8('welt'));
  await waitFor(() => bytes.text(bytes.concat(got)) === 'hallo welt');
  assert.ok(Buffer.isBuffer(got[0]));
  const closed = once(socket, 'close');
  socket.end(bytes.utf8('!'));
  await closed;
  assert.equal(socket.write(bytes.utf8('zu spät')), false);
  await assert.rejects(WebSocketSocket.connect(`ws://127.0.0.1:${port}/falsch`), /Mesh-Node/);
  // Ein Port ohne Dienst: sauberer Fehler statt Hänger.
  const free = net.createServer();
  await new Promise((r) => free.listen(0, '127.0.0.1', r));
  const freePort = free.address().port;
  free.close();
  await assert.rejects(WebSocketSocket.connect(`ws://127.0.0.1:${freePort}/ws`, { timeoutMs: 2000 }), (e) => e.code === 'NODE_UNREACHABLE' || e.code === 'NODE_TIMEOUT');
});

test('Computer unterwegs (Vorschau): MeshUp am Computer zusätzlich über den Mesh-Node (TCP), QR-Code mit a= und r=1', async (t) => {
  const fs = require('node:fs');
  const os = require('node:os');
  const path = require('node:path');
  const { DesktopServer } = require('../src/main/link');
  const { Store } = require('../src/main/store');
  const node = await startNode();
  t.after(() => node.node.close());
  const store = new Store(fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-unterwegs-')));
  const server = new DesktopServer({ identity: store.identity(), store, name: 'Laptop', port: 0, relay: `127.0.0.1:${node.port}` });
  await server.start();
  t.after(() => server.stop());
  const link = server.startRelay();
  await waitFor(() => link.state === 'online');
  const pairing = parsePairing(server.pairing().uri);
  assert.ok(pairing.relay && pairing.addresses.length > 0, 'Adressen im lokalen Netz und Mesh-Node');

  // Das Handy ist nicht im selben Netz: Tunnel über den Node, darin die Kopplung mit dem Geheimnis.
  const phoneKeys = KeyPair.generate();
  const computerKey = server.identity.publicKey.toString('hex');
  const phone = await phoneAtRelay({ host: '127.0.0.1', port: node.port, identity: phoneKeys, watch: [computerKey] });
  t.after(() => phone.close());
  const session = once(server, 'session');
  const conn = await connectPhone({ socket: await phone.tunnel(computerKey), desktopKey: pairing.key, identity: phoneKeys, secret: pairing.secret, name: 'Annas Handy', features: { api: 9 } });
  t.after(() => conn.close());
  await session;
  assert.equal(store.phone.key, bytes.hex(phoneKeys.publicKey));
  // Gekoppelt: Der Computer beobachtet das Handy am Node – beide sehen sich.
  await phone.waitOnline(computerKey);
  await waitFor(() => link.isOnline(store.phone.key));
});
