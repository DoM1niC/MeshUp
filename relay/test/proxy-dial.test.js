'use strict';

/**
 * Ausgehend über einen Proxy (src/proxy.js) mit echten kleinen Proxys (testproxy.js): Angabe lesen, SOCKS5 und HTTP
 * CONNECT mit und ohne Anmeldung, das Ziel kommt als Name beim Proxy an (kein DNS beim Aufrufer), nichts geht verloren,
 * Fehler führen nie zum Direktweg; fetch über den Proxy (HTTP und HTTPS mit SNI); Gateway → Node über den Proxy.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const http = require('node:http');
const https = require('node:https');
const { ProxyError, parseProxy, proxyUrl, dialViaProxy, proxyFetch, socksAddress } = require('../src/proxy');
const { startSocksProxy, startHttpProxy, startEcho, listen, TLS_CERT, TLS_KEY } = require('./testproxy');
const { KeyPair } = require('../src/noise');
const { Relay } = require('../src/relay');
const { RelayClient } = require('../src/client');
const { options: gatewayOptions } = require('../src/gateway/main');
const { Peers } = require('../src/gateway/peers');

const wait = (ms) => new Promise((r) => setTimeout(r, ms));

/** Liest genau n Bytes von einem Socket ('data'). */
function readBytes(socket, n) {
  return new Promise((resolve, reject) => {
    let buf = Buffer.alloc(0);
    const onData = (d) => {
      buf = Buffer.concat([buf, d]);
      if (buf.length >= n) {
        socket.off('data', onData);
        resolve(buf);
      }
    };
    socket.on('data', onData);
    socket.once('error', reject);
  });
}

test('Angabe: URL und Objekt, Art, Port, Anmeldung, Fehler', () => {
  assert.deepEqual(parseProxy('socks5://127.0.0.1:9050'), { type: 'socks5', host: '127.0.0.1', port: 9050, username: '', password: '' });
  assert.deepEqual(parseProxy('SOCKS5H://Proxy.Example:1080'), { type: 'socks5', host: 'Proxy.Example', port: 1080, username: '', password: '' });
  assert.deepEqual(parseProxy('http://user%40x:p%3Aw%2F@[::1]:3128/'), { type: 'http', host: '::1', port: 3128, username: 'user@x', password: 'p:w/' });
  assert.deepEqual(parseProxy('http://proxy:80'), { type: 'http', host: 'proxy', port: 80, username: '', password: '' }, 'Port 80 ausdrücklich');
  assert.deepEqual(parseProxy({ type: 'socks5', host: 'h', port: '1080', username: 'u', password: 'p' }), { type: 'socks5', host: 'h', port: 1080, username: 'u', password: 'p' });
  for (const off of [null, undefined, '', 'off', 'OFF', 'direct', false]) assert.equal(parseProxy(off), null);
  for (const bad of ['socks5://host', 'http://host:', 'ftp://h:1', 'socks4://h:1', 'socks5://h:0', 'socks5://h:70000', 'h:1080', 'socks5://:1080', 'socks5://h:1/pfad', 'socks5://:pw@h:1']) {
    assert.throws(() => parseProxy(bad), (e) => e instanceof ProxyError && e.code === 'PROXY_INVALID', bad);
  }
  assert.throws(() => parseProxy({ type: 'socks5', host: 'h', port: 1, username: 'x'.repeat(256) }), /255 Byte/);
  assert.throws(() => parseProxy('socks5://u:geheim@h'), (e) => !e.message.includes('geheim'), 'Passwort nie in der Meldung');
  assert.equal(proxyUrl('socks5://u%20v:geheim@h:1'), 'socks5://u%20v:***@h:1');
  assert.equal(proxyUrl('socks5://u%20v:geheim@h:1', { secret: true }), 'socks5://u%20v:geheim@h:1');
  assert.equal(proxyUrl({ type: 'http', host: '::1', port: 8080 }), 'http://[::1]:8080');
  assert.equal(proxyUrl(null), '');
});

test('SOCKS5-Adressen: Name als ATYP 3, IP-Literale als 1 bzw. 4, IDN als Punycode', () => {
  assert.deepEqual([...socksAddress('10.1.2.3')], [1, 10, 1, 2, 3]);
  assert.deepEqual([...socksAddress('[2001:db8::1]')], [4, 0x20, 0x01, 0x0d, 0xb8, ...Array(11).fill(0), 1]);
  assert.deepEqual([...socksAddress('::ffff:10.0.0.1')], [4, ...Array(10).fill(0), 0xff, 0xff, 10, 0, 0, 1]);
  assert.deepEqual([...socksAddress('mesh.test')], [3, 9, ...Buffer.from('mesh.test')]);
  assert.deepEqual([...socksAddress('bücher.test')].slice(2), [...Buffer.from('xn--bcher-kva.test')]);
});

test('SOCKS5 ohne Anmeldung: Ziel als Name beim Proxy, Daten in beide Richtungen, nichts verschluckt', async (t) => {
  const echo = await startEcho({ greeting: 'HALLO' });
  const proxy = await startSocksProxy({ hosts: { 'echo.test': '127.0.0.1' }, eager: true });
  t.after(() => {
    echo.close();
    proxy.close();
  });
  const socket = await dialViaProxy(proxy.url(), 'echo.test', echo.port);
  assert.deepEqual(proxy.seen, [{ host: 'echo.test', port: echo.port, atyp: 3, auth: null }]);
  // Gruß des Ziels kam im selben Stück wie die Antwort des Proxys – er muss trotzdem beim Leser ankommen.
  const greeting = readBytes(socket, 5);
  assert.equal((await greeting).toString(), 'HALLO');
  const back = readBytes(socket, 4);
  socket.write('ping');
  assert.equal((await back).toString(), 'ping');
  socket.destroy();
});

test('SOCKS5 mit Anmeldung: richtig, falsch, fehlend', async (t) => {
  const echo = await startEcho();
  const proxy = await startSocksProxy({ users: { anna: 'g€heim:/@' }, hosts: { 'echo.test': '127.0.0.1' } });
  t.after(() => {
    echo.close();
    proxy.close();
  });
  const ok = await dialViaProxy({ type: 'socks5', host: '127.0.0.1', port: proxy.port, username: 'anna', password: 'g€heim:/@' }, 'echo.test', echo.port);
  ok.destroy();
  assert.equal(proxy.seen[0].auth, 'anna');
  const url = `socks5://anna:${encodeURIComponent('g€heim:/@')}@127.0.0.1:${proxy.port}`;
  (await dialViaProxy(url, 'echo.test', echo.port)).destroy();
  await assert.rejects(dialViaProxy(proxy.url('anna:falsch'), 'echo.test', echo.port), (e) => e.code === 'PROXY_AUTH');
  await assert.rejects(dialViaProxy(proxy.url(), 'echo.test', echo.port), (e) => e.code === 'PROXY_AUTH' && /verlangt eine Anmeldung/.test(e.message));
  assert.equal(echo.connections, 2, 'nur die angemeldeten Versuche kamen beim Ziel an');
});

test('HTTP CONNECT: Basic-Anmeldung, Ziel als Name, IPv6-Literal in Klammern, 407 und 502', async (t) => {
  const echo = await startEcho({ greeting: 'OK' });
  const proxy = await startHttpProxy({ users: { bea: 'pw:1' }, hosts: { 'echo.test': '127.0.0.1' }, eager: true });
  t.after(() => {
    echo.close();
    proxy.close();
  });
  const socket = await dialViaProxy(`http://bea:${encodeURIComponent('pw:1')}@127.0.0.1:${proxy.port}`, 'echo.test', echo.port);
  assert.equal((await readBytes(socket, 2)).toString(), 'OK');
  socket.destroy();
  assert.deepEqual(proxy.seen[0], { host: 'echo.test', port: echo.port, target: `echo.test:${echo.port}`, hostHeader: `echo.test:${echo.port}`, auth: 'bea' });
  await assert.rejects(dialViaProxy(proxy.url('bea:nein'), 'echo.test', echo.port), (e) => e.code === 'PROXY_AUTH' && /falsch/.test(e.message));
  await assert.rejects(dialViaProxy(proxy.url(), 'echo.test', echo.port), (e) => e.code === 'PROXY_AUTH');
  await assert.rejects(dialViaProxy(proxy.url('bea:pw%3A1'), 'gibts.nicht', 1), (e) => e.code === 'PROXY_TARGET' && /HTTP 502/.test(e.message));
  await assert.rejects(dialViaProxy(proxy.url('bea:pw%3A1'), '::1', 1), (e) => e.code === 'PROXY_TARGET');
  assert.equal(proxy.seen.at(-1).target, '[::1]:1');
});

test('Fehler gehen nie direkt: Proxy weg, stumm, Ziel nicht erreichbar, Abbruch', async (t) => {
  const echo = await startEcho();
  const silent = await startSocksProxy({ silent: true });
  const refusing = await startSocksProxy({ hosts: {} });
  // Ein Port, an dem sicher niemand lauscht: kurz belegen und wieder freigeben.
  const free = http.createServer();
  const freePort = await listen(free);
  await new Promise((r) => free.close(r));
  t.after(() => {
    echo.close();
    silent.close();
    refusing.close();
  });
  await assert.rejects(dialViaProxy(`socks5://127.0.0.1:${freePort}`, '127.0.0.1', echo.port), (e) => e.code === 'PROXY_UNREACHABLE');
  await assert.rejects(dialViaProxy(silent.url(), '127.0.0.1', echo.port, { timeoutMs: 200 }), (e) => e.code === 'PROXY_TIMEOUT');
  await assert.rejects(dialViaProxy(refusing.url(), 'echo.test', echo.port), (e) => e.code === 'PROXY_TARGET' && /nicht erreichbar/.test(e.message));
  const ac = new AbortController();
  const pending = dialViaProxy(silent.url(), '127.0.0.1', echo.port, { signal: ac.signal });
  ac.abort(new Error('abgebrochen'));
  await assert.rejects(pending, /abgebrochen/);
  await assert.rejects(dialViaProxy(null, '127.0.0.1', echo.port), (e) => e.code === 'PROXY_INVALID');
  assert.equal(echo.connections, 0, 'kein einziger Direktversuch');
});

/** Kleiner HTTP-Server für fetch: /echo spiegelt Methode, Kopf und Rumpf, /weiter leitet um, /leer = 204. */
function handler(req, res) {
  const chunks = [];
  req.on('data', (c) => chunks.push(c));
  req.on('end', () => {
    if (req.url === '/weiter') return res.writeHead(302, { location: '/echo?von=weiter' }).end();
    if (req.url === '/weiter-post') return res.writeHead(303, { location: '/echo' }).end();
    if (req.url === '/leer') return res.writeHead(204).end();
    if (req.url === '/langsam') return setTimeout(() => res.end('spät'), 2000);
    res.writeHead(200, { 'content-type': 'application/json', 'set-cookie': ['a=1', 'b=2'], 'x-sni': req.socket.servername || '' });
    res.end(JSON.stringify({ method: req.method, url: req.url, host: req.headers.host, type: req.headers['content-type'] || null, body: Buffer.concat(chunks).toString() }));
  });
}

test('fetch über SOCKS5 und HTTP-Proxy: Methode, Rumpf, Kopf, Weiterleitungen, 204, Zeitlimit', async (t) => {
  const server = http.createServer(handler);
  const port = await listen(server);
  const socks = await startSocksProxy({ hosts: { 'web.test': '127.0.0.1' } });
  const httpProxy = await startHttpProxy({ users: { u: 'p' }, hosts: { 'web.test': '127.0.0.1' } });
  const viaSocks = proxyFetch(socks.url());
  const viaHttp = proxyFetch(httpProxy.url('u:p'));
  t.after(() => {
    viaSocks.close();
    viaHttp.close();
    server.closeAllConnections();
    server.close();
    socks.close();
    httpProxy.close();
  });
  for (const [label, f] of [['socks', viaSocks], ['http', viaHttp]]) {
    const r = await f(`http://web.test:${port}/echo?x=1`, { method: 'POST', headers: { 'Content-Type': 'text/plain' }, body: 'hallo' });
    assert.equal(r.status, 200, label);
    assert.equal(r.ok, true);
    assert.deepEqual(r.headers.getSetCookie(), ['a=1', 'b=2']);
    assert.deepEqual(await r.json(), { method: 'POST', url: '/echo?x=1', host: `web.test:${port}`, type: 'text/plain', body: 'hallo' });
    const form = await (await f(`http://web.test:${port}/echo`, { method: 'POST', body: new URLSearchParams({ a: 'b c' }) })).json();
    assert.equal(form.type, 'application/x-www-form-urlencoded;charset=UTF-8');
    assert.equal(form.body, 'a=b+c');
    const followed = await f(`http://web.test:${port}/weiter`);
    assert.equal((await followed.json()).url, '/echo?von=weiter');
    const manual = await f(`http://web.test:${port}/weiter`, { redirect: 'manual' });
    assert.equal(manual.status, 302);
    assert.equal(manual.headers.get('location'), '/echo?von=weiter');
    const post = await (await f(`http://web.test:${port}/weiter-post`, { method: 'POST', body: 'x' })).json();
    assert.equal(post.method, 'GET', '303 → GET ohne Rumpf');
    assert.equal(post.body, '');
    const empty = await f(`http://web.test:${port}/leer`);
    assert.equal(empty.status, 204);
    assert.equal(await empty.text(), '');
    await assert.rejects(f(`http://web.test:${port}/langsam`, { signal: AbortSignal.timeout(100) }), (e) => e.name === 'TimeoutError');
  }
  assert.ok(socks.seen.every((s) => s.host === 'web.test' && s.atyp === 3), 'nur Namen beim SOCKS-Proxy');
  assert.ok(httpProxy.seen.every((s) => s.target === `web.test:${port}`), 'auch Klartext-HTTP nur per CONNECT');
  await assert.rejects(proxyFetch(socks.url())('http://anders.test/'), (e) => e.code === 'PROXY_TARGET');
});

test('fetch über den Proxy mit HTTPS: TLS mit dem Ziel, SNI = Name, Zertifikat wird geprüft', async (t) => {
  const server = https.createServer({ cert: TLS_CERT, key: TLS_KEY }, handler);
  const port = await listen(server);
  const socks = await startSocksProxy({ hosts: { 'tls.test': '127.0.0.1', 'falsch.test': '127.0.0.1' } });
  const trusted = proxyFetch(socks.url(), { tls: { ca: TLS_CERT } });
  const plain = proxyFetch(socks.url());
  t.after(() => {
    trusted.close();
    plain.close();
    server.closeAllConnections();
    server.close();
    socks.close();
  });
  const r = await trusted(`https://tls.test:${port}/echo`, { method: 'POST', body: Buffer.from('über tls') });
  assert.equal(r.headers.get('x-sni'), 'tls.test');
  assert.deepEqual(await r.json(), { method: 'POST', url: '/echo', host: `tls.test:${port}`, type: null, body: 'über tls' });
  await assert.rejects(plain(`https://tls.test:${port}/echo`), /self-signed|certificate/i);
  await assert.rejects(trusted(`https://falsch.test:${port}/echo`), /altnames|does not match/i);
});

test('Mesh-Node über den Proxy: Steuer- und Datenverbindung (RelayClient mit dial)', async (t) => {
  const relay = new Relay({ identity: KeyPair.generate(), name: 'proxy-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const proxy = await startSocksProxy({ users: { gw: 'pw' }, hosts: { 'node.test': '127.0.0.1' } });
  t.after(() => {
    relay.close();
    proxy.close();
  });
  const dial = () => dialViaProxy(proxy.url('gw:pw'), 'node.test', port);
  const a = await RelayClient.connect({ host: 'node.test', port, identity: KeyPair.generate(), dial });
  assert.equal(a.info.name, 'proxy-node');
  assert.equal(proxy.seen.length, 1);
  await a.openData('AAAA').then((s) => s.destroy());
  assert.equal(proxy.seen.length, 2, 'Datenverbindung ebenfalls über den Proxy');
  assert.ok(proxy.seen.every((s) => s.host === 'node.test' && s.auth === 'gw'));
  a.close();
});

test('Gateway: --proxy bzw. MESHUP_GATEWAY_PROXY/MESHUP_PROXY, Peers verbinden darüber', async (t) => {
  const opts = (args, env = {}) => gatewayOptions({ _: [], ...args }, env);
  assert.equal(opts({}).proxy, null);
  assert.deepEqual(opts({ proxy: 'socks5://127.0.0.1:9050' }).proxy, { type: 'socks5', host: '127.0.0.1', port: 9050, username: '', password: '' });
  assert.equal(opts({}, { MESHUP_PROXY: 'http://p:1' }).proxy.type, 'http');
  assert.equal(opts({}, { MESHUP_PROXY: 'http://p:1', MESHUP_GATEWAY_PROXY: 'socks5://q:2' }).proxy.host, 'q');
  assert.equal(opts({ proxy: 'off' }, { MESHUP_PROXY: 'http://p:1' }).proxy, null, '--proxy off geht vor');
  assert.throws(() => opts({ proxy: true }), /Angabe fehlt/);
  assert.throws(() => opts({ proxy: 'socks5://p' }), /Port fehlt/);

  const relay = new Relay({ identity: KeyPair.generate(), name: 'gw-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const proxy = await startSocksProxy({ hosts: { 'node.test': '127.0.0.1' } });
  const proxied = { type: 'socks5', host: '127.0.0.1', port: proxy.port };
  const peers = new Peers({
    identity: KeyPair.generate(),
    hello: () => ({ name: 'gw', relay: false, features: 0 }),
    nodes: [`node.test:${port}`],
    shouldConnect: () => false,
    watchKeys: () => [],
    dial: (host, p) => dialViaProxy(proxied, host, p),
  });
  t.after(() => {
    peers.stop();
    relay.close();
    proxy.close();
  });
  await peers.start();
  const end = Date.now() + 3000;
  while (!peers.relays.get(`node.test:${port}`)?.client && Date.now() < end) await wait(20);
  assert.ok(peers.relays.get(`node.test:${port}`)?.client, 'am Node angemeldet');
  assert.deepEqual(proxy.seen.map((s) => s.host), ['node.test']);
});

test('Gateway: Proxy weg → Node nicht erreichbar, kein Direktversuch', async (t) => {
  const relay = new Relay({ identity: KeyPair.generate(), name: 'gw-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-proxy-'));
  const logs = [];
  let direct = 0;
  relay.servers[0].on('connection', () => direct++);
  const peers = new Peers({
    identity: KeyPair.generate(),
    hello: () => ({ name: 'gw', relay: false, features: 0 }),
    nodes: [`127.0.0.1:${port}`],
    shouldConnect: () => false,
    watchKeys: () => [],
    log: (m) => logs.push(m),
    dial: (host, p) => dialViaProxy({ type: 'socks5', host: '127.0.0.1', port: 9 }, host, p, { timeoutMs: 500 }),
  });
  t.after(() => {
    peers.stop();
    relay.close();
    fs.rmSync(dir, { recursive: true, force: true });
  });
  await peers.start();
  const end = Date.now() + 3000;
  while (!logs.length && Date.now() < end) await wait(20);
  assert.match(logs[0] || '', /nicht erreichbar: Proxy 127\.0\.0\.1:9/);
  assert.equal(relay.clients.size, 0);
  assert.equal(direct, 0);
});

test('Node: Weckrufe (WakeProxy) über den Proxy – Proxy weg heißt gescheitert, nicht direkt', async (t) => {
  const { WakeProxy } = require('../src/wake');
  const hits = [];
  const ntfy = http.createServer((req, res) => {
    hits.push(`${req.method} ${req.url} ${req.headers.host}`);
    req.resume();
    req.on('end', () => res.writeHead(200).end('{}'));
  });
  const port = await listen(ntfy);
  const socks = await startSocksProxy({ hosts: { 'push.test': '127.0.0.1' } });
  const viaProxy = proxyFetch(socks.url());
  const broken = proxyFetch({ type: 'socks5', host: '127.0.0.1', port: 9 }, { timeoutMs: 500 });
  t.after(() => {
    viaProxy.close();
    broken.close();
    ntfy.closeAllConnections();
    ntfy.close();
    socks.close();
  });
  const ok = new WakeProxy({ hosts: [`push.test:${port}`], insecure: true, fetch: viaProxy });
  assert.deepEqual(await ok.wake(`http://push.test:${port}/up123`, { client: 'a' }), { status: 'sent' });
  assert.deepEqual(hits, [`POST /up123 push.test:${port}`]);
  assert.deepEqual(socks.seen.map((s) => s.host), ['push.test']);
  const off = new WakeProxy({ hosts: [`push.test:${port}`], insecure: true, fetch: broken });
  assert.equal((await off.wake(`http://push.test:${port}/up456`, { client: 'b' })).status, 'failed');
  assert.equal(hits.length, 1, 'kein Direktversuch');
});
