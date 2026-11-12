'use strict';

/**
 * Proxy am Computer (Einstellungen → Proxy): main/proxy.js als wörtliche Kopie von relay/src/proxy.js, Einstellung und Wege
 * (main/proxynet.js) samt fail-closed, der Weiterleiter für Chromium, „Verbindung testen“ gegen einen echten Mesh-Node,
 * „Computer unterwegs“ nur über den Proxy (mit Kopplung durch den Tunnel und Neuverbinden beim Umstellen), die Regeln der Seite
 * (renderer/proxy.js) und ihre Texte. Die Oberfläche in Electron prüft tools/proxy-e2e.js.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const http = require('node:http');
const net = require('node:net');
const vm = require('node:vm');
const { once } = require('node:events');
const { ProxyNet, ProxyForwarder, normalize, toProxy, nodeAddress, DEFAULT_NODE } = require('../src/main/proxynet');
const P = require('../src/renderer/proxy');
const { Store } = require('../src/main/store');
const { DesktopServer } = require('../src/main/link');
const { KeyPair } = require('../src/shared/noise');
const bytes = require('../src/shared/bytes');
const { connectPhone, phoneAtRelay, parsePairing } = require('../tools/phone-sim');
const { Relay } = require('../../relay/src/relay');
const { KeyPair: RelayKeyPair } = require('../../relay/src/noise');
const { startSocksProxy, startHttpProxy, startEcho, listen } = require('../../relay/test/testproxy');

const wait = (ms) => new Promise((r) => setTimeout(r, ms));
async function waitFor(fn, timeout = 5000) {
  const until = Date.now() + timeout;
  while (!(await fn())) {
    if (Date.now() > until) throw new Error('Zeitüberschreitung');
    await wait(10);
  }
}

/** Store in einem Wegwerf-Ordner; codec wie safeStorage (hier nur erkennbar „verschlüsselt“). */
function tempStore(codec = { encrypt: (s) => Buffer.from(`enc:${Buffer.from(s).toString('hex')}`), decrypt: (b) => Buffer.from(b.toString().slice(4), 'hex').toString() }) {
  return new Store(fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-proxy-')), codec);
}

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

test('main/proxy.js ist eine wörtliche Kopie von relay/src/proxy.js', () => {
  const relay = path.join(__dirname, '..', '..', 'relay', 'src', 'proxy.js');
  const own = fs.readFileSync(path.join(__dirname, '..', 'src', 'main', 'proxy.js'), 'utf8');
  assert.equal(own, fs.readFileSync(relay, 'utf8'), 'nach Änderungen an relay/src/proxy.js: cp relay/src/proxy.js desktop/src/main/proxy.js');
});

test('Seite: Entwurf, Prüfung, Speichern nötig, Kurzform, Fehlertexte', () => {
  const state = { enabled: true, type: 'socks5', host: '127.0.0.1', port: 9050, username: '', password: '', active: true };
  const d = P.draftFrom(state);
  assert.deepEqual(d, { enabled: true, type: 'socks5', host: '127.0.0.1', port: '9050', username: '', password: '' });
  assert.equal(P.problem(d), null);
  assert.equal(P.dirty(d, state), false);
  assert.deepEqual(P.toSettings({ ...d, host: ' [::1] ', port: ' 1080 ' }, false), { enabled: false, type: 'socks5', host: '::1', port: 1080, username: '', password: '' });
  assert.equal(P.toSettings({ ...d, password: 'x' }).password, '', 'Passwort nur mit Nutzernamen');
  assert.deepEqual(P.problem({ ...d, host: '' }), { field: 'host', key: 'proxy_need_host' });
  assert.deepEqual(P.problem({ ...d, host: 'a b' }), { field: 'host', key: 'proxy_need_host' });
  for (const port of ['', '0', '65536', 'abc', '80a']) assert.deepEqual(P.problem({ ...d, port }), { field: 'port', key: 'proxy_need_port' }, port);
  assert.deepEqual(P.problem({ ...d, password: 'x' }), { field: 'username', key: 'proxy_need_user' });
  assert.deepEqual(P.problem({ ...d, type: 'http', username: 'a:b' }), { field: 'username', key: 'proxy_need_user_colon' });
  assert.equal(P.dirty({ ...d, port: '9150' }, state), true);
  assert.equal(P.dirty({ ...d, enabled: false }, state), false, 'der Schalter gilt sofort, nicht über Speichern');
  assert.equal(P.label(state), 'SOCKS5 · 127.0.0.1:9050');
  assert.equal(P.label({ ...state, type: 'http', host: '::1', port: 8080 }), 'HTTP · [::1]:8080');
  assert.deepEqual(P.summary(null), ['proxy_sub_off', {}]);
  assert.deepEqual(P.summary({ ...state, enabled: false }), ['proxy_sub_off', {}]);
  assert.deepEqual(P.summary({ ...state, active: false }), ['proxy_broken', {}]);
  assert.deepEqual(P.summary(state), ['proxy_sub_on', { proxy: 'SOCKS5 · 127.0.0.1:9050' }]);
  assert.equal(P.errorKey('PROXY_AUTH'), 'proxy_err_auth');
  assert.equal(P.errorKey('ECONNRESET'), 'proxy_err_failed');
});

test('Texte: jeder Schlüssel der Seite auf Deutsch und Englisch', () => {
  const source = fs.readFileSync(path.join(__dirname, '../src/renderer/proxy.js'), 'utf8');
  const keys = [...new Set([...source.matchAll(/'(proxy_[a-z_]+)'/g)].map((m) => m[1]))];
  assert.ok(keys.length > 30, `${keys.length} Schlüssel`);
  for (const language of ['de', 'en']) {
    const window = {};
    vm.runInNewContext(fs.readFileSync(path.join(__dirname, '../src/renderer/i18n.js'), 'utf8'), { navigator: { language }, document: { documentElement: {} }, window, Intl });
    const { t } = window.MeshI18n;
    for (const k of keys) assert.notEqual(t(k), k, `${language}: ${k}`);
    assert.ok(t('proxy_test_ok', { node: 'n', ms: 5 }).includes('5'));
  }
});

test('Nur am Computer: in index.html, nicht im Web-Build', () => {
  const html = fs.readFileSync(path.join(__dirname, '../src/renderer/index.html'), 'utf8');
  assert.match(html, /<script src="proxy\.js"><\/script>/);
  const { appScripts, DESKTOP_ONLY } = require('../tools/build-web');
  assert.ok(DESKTOP_ONLY.includes('proxy.js'));
  assert.ok(!appScripts().includes('proxy.js'));
  const preload = fs.readFileSync(path.join(__dirname, '../src/preload.js'), 'utf8');
  assert.match(preload, /exposeInMainWorld\('meshupProxy'/);
});

test('Einstellung: speichern (Passwort verschlüsselt), laden, prüfen; an, aber kaputt = gar nichts geht raus', async (t) => {
  const store = tempStore();
  const echo = await startEcho();
  t.after(() => echo.close());
  let pn = new ProxyNet({ store });
  assert.deepEqual(pn.state(), { ...normalize({}), active: false, error: null, label: '', node: DEFAULT_NODE });
  const r = await pn.set({ enabled: true, type: 'socks5', host: '127.0.0.1', port: 9050, username: 'anna', password: 'geh€im' });
  assert.equal(r.ok, true);
  assert.equal(r.state.label, 'socks5://anna:***@127.0.0.1:9050');
  const file = fs.readFileSync(path.join(store.dir, 'proxy.json'), 'utf8');
  assert.ok(!file.includes('geh€im') && JSON.parse(file).passwordEncrypted, 'Passwort nur verschlüsselt auf der Platte');
  assert.equal((fs.statSync(path.join(store.dir, 'proxy.json')).mode & 0o777).toString(8), '600');
  pn = new ProxyNet({ store });
  assert.equal(pn.state().password, 'geh€im');
  assert.equal(pn.state().active, true);
  // Ungültig und an: abgelehnt, das Gespeicherte bleibt.
  const bad = await pn.set({ enabled: true, type: 'socks5', host: '', port: 9050 });
  assert.deepEqual([bad.ok, bad.code], [false, 'PROXY_INVALID']);
  assert.equal(pn.state().host, '127.0.0.1');
  // Aus: Angaben dürfen fehlen; ohne Nutzernamen kein Passwort.
  const off = await pn.set({ enabled: false, type: 'http', host: '', port: '', username: '', password: 'rest' });
  assert.equal(off.ok, true);
  assert.deepEqual([off.state.active, off.state.password, off.state.port], [false, '', null]);
  // Von Hand kaputt gespeichert und an (oder Schlüsselbund weg): blockiert statt direkt.
  store.writeJson('proxy.json', { enabled: true, type: 'socks5', host: '', port: 1 });
  pn = new ProxyNet({ store });
  assert.deepEqual([pn.state().active, pn.state().error], [false, 'PROXY_INVALID']);
  await assert.rejects(pn.dial('127.0.0.1', echo.port), (e) => e.code === 'PROXY_INVALID');
  await assert.rejects(pn.fetch(`http://127.0.0.1:${echo.port}/`), (e) => e.code === 'PROXY_INVALID');
  assert.equal(echo.connections, 0, 'kein Direktversuch');
  assert.throws(() => toProxy({ type: 'socks5', host: 'h' }), /Port/);
  assert.deepEqual(nodeAddress('[::1]:47480'), { host: '::1', port: 47480, label: '[::1]:47480' });
  assert.equal(nodeAddress(null).label, DEFAULT_NODE);
});

test('Wege: dial und fetch über den Proxy (Name beim Proxy), aus = direkt', async (t) => {
  const echo = await startEcho({ greeting: 'HI' });
  const web = http.createServer((req, res) => res.end(`antwort ${req.headers.host}`));
  const webPort = await listen(web);
  const socks = await startSocksProxy({ hosts: { 'echo.test': '127.0.0.1', 'web.test': '127.0.0.1' } });
  const pn = new ProxyNet({ store: tempStore() });
  t.after(() => {
    pn.stop();
    echo.close();
    web.closeAllConnections();
    web.close();
    socks.close();
  });
  await pn.set({ enabled: true, type: 'socks5', host: '127.0.0.1', port: socks.port });
  const s = await pn.dial('echo.test', echo.port);
  assert.equal((await readBytes(s, 2)).toString(), 'HI');
  s.destroy();
  assert.equal(await (await pn.fetch(`http://web.test:${webPort}/x`)).text(), `antwort web.test:${webPort}`);
  assert.deepEqual(socks.seen.map((x) => x.host), ['echo.test', 'web.test']);
  await pn.set({ enabled: false });
  const direct = await pn.dial('127.0.0.1', echo.port);
  direct.destroy();
  assert.equal((await pn.fetch(`http://127.0.0.1:${webPort}/`)).status, 200);
  assert.equal(socks.seen.length, 2, 'aus: nichts über den Proxy');
});

test('Weiterleiter für Chromium: 407 ohne Zugangsdaten, CONNECT und Klartext über den echten Proxy, 502 ohne Proxy', async (t) => {
  const echo = await startEcho({ greeting: 'OK' });
  const web = http.createServer((req, res) => res.end(JSON.stringify({ url: req.url, host: req.headers.host, auth: req.headers['proxy-authorization'] || null })));
  const webPort = await listen(web);
  const socks = await startSocksProxy({ users: { u: 'p' }, hosts: { 'echo.test': '127.0.0.1', 'web.test': '127.0.0.1' } });
  let upstream = { type: 'socks5', host: '127.0.0.1', port: socks.port, username: 'u', password: 'p' };
  const fw = new ProxyForwarder(() => upstream);
  const port = await fw.start();
  t.after(() => {
    fw.stop();
    echo.close();
    web.closeAllConnections();
    web.close();
    socks.close();
  });
  assert.equal(fw.rules, `http://127.0.0.1:${port}`);
  const auth = `Basic ${Buffer.from(`${fw.username}:${fw.password}`).toString('base64')}`;
  assert.deepEqual(fw.loginFor({ isProxy: true, host: '127.0.0.1', port }), { username: fw.username, password: fw.password });
  assert.equal(fw.loginFor({ isProxy: true, host: '127.0.0.1', port: port + 1 }), null);
  assert.equal(fw.loginFor({ isProxy: false, host: '127.0.0.1', port }), null);
  assert.equal(fw.loginFor({ isProxy: true, host: 'example.org', port }), null);

  const connect = async (header) => {
    const s = net.connect(port, '127.0.0.1');
    await once(s, 'connect');
    s.write(`CONNECT echo.test:${echo.port} HTTP/1.1\r\nHost: echo.test:${echo.port}\r\n${header ? `Proxy-Authorization: ${header}\r\n` : ''}\r\n`);
    return s;
  };
  let s = await connect(null);
  assert.match((await readBytes(s, 12)).toString(), /^HTTP\/1\.1 407/);
  s.destroy();
  s = await connect('Basic d3Jvbmc6d3Jvbmc=');
  assert.match((await readBytes(s, 12)).toString(), /^HTTP\/1\.1 407/);
  s.destroy();
  s = await connect(auth);
  const head = (await readBytes(s, 41)).toString();
  assert.match(head, /^HTTP\/1\.1 200 Connection Established\r\n\r\nOK/);
  s.destroy();

  // Klartext in Proxy-Form: GET http://web.test/… – beim Ziel ohne Proxy-Kopfzeilen, beim echten Proxy als Tunnel.
  const get = (headers) =>
    new Promise((resolve, reject) => {
      http
        .get({ host: '127.0.0.1', port, path: `http://web.test:${webPort}/pfad?q=1`, headers: { Host: `web.test:${webPort}`, ...headers } }, (res) => {
          let body = '';
          res.on('data', (d) => (body += d));
          res.on('end', () => resolve({ status: res.statusCode, body }));
        })
        .on('error', reject);
    });
  assert.equal((await get({})).status, 407);
  const plain = await get({ 'Proxy-Authorization': auth });
  assert.equal(plain.status, 200);
  assert.deepEqual(JSON.parse(plain.body), { url: '/pfad?q=1', host: `web.test:${webPort}`, auth: null });
  assert.ok(socks.seen.every((x) => x.auth === 'u') && socks.seen.some((x) => x.host === 'web.test'));

  // Kein (gültiger) Proxy mehr: 502 statt direkt.
  upstream = null;
  s = await connect(auth);
  assert.match((await readBytes(s, 12)).toString(), /^HTTP\/1\.1 502/);
  s.destroy();
  assert.equal((await get({ 'Proxy-Authorization': auth })).status, 502);
});

test('„Verbindung testen“: über den Proxy zum Node mit Noise-Anmeldung; Fehler mit Code', async (t) => {
  const relay = new Relay({ identity: RelayKeyPair.generate(), name: 'test-node' });
  const nodePort = await relay.listen(0, '127.0.0.1');
  const socks = await startSocksProxy({ users: { u: 'p' }, hosts: { 'node.test': '127.0.0.1' } });
  const silent = http.createServer();
  const silentPort = await listen(silent);
  t.after(() => {
    relay.close();
    socks.close();
    silent.close();
  });
  const pn = new ProxyNet({ store: tempStore(), node: `node.test:${nodePort}` });
  const ok = await pn.test({ type: 'socks5', host: '127.0.0.1', port: socks.port, username: 'u', password: 'p' });
  assert.deepEqual([ok.ok, ok.name, ok.node], [true, 'test-node', `node.test:${nodePort}`]);
  assert.ok(ok.ms >= 0);
  assert.equal(socks.seen.at(-1).host, 'node.test');
  assert.equal((await pn.test({ type: 'socks5', host: '127.0.0.1', port: socks.port, username: 'u', password: 'x' })).code, 'PROXY_AUTH');
  assert.equal((await pn.test({ type: 'socks5', host: '127.0.0.1', port: socks.port })).code, 'PROXY_AUTH');
  assert.equal((await pn.test({ type: 'socks5', host: '', port: 1 })).code, 'PROXY_INVALID');
  silent.close();
  assert.equal((await pn.test({ type: 'http', host: '127.0.0.1', port: silentPort })).code, 'PROXY_UNREACHABLE');
  assert.equal(pn.state().enabled, false, 'Testen speichert nichts');
});

test('Computer unterwegs nur über den Proxy: Node, Kopplung durch den Tunnel, Umstellen verbindet neu', async (t) => {
  const relay = new Relay({ identity: RelayKeyPair.generate(), name: 'test-node' });
  const nodePort = await relay.listen(0, '127.0.0.1');
  const socks = await startSocksProxy({ hosts: { 'node.test': '127.0.0.1' } });
  const httpProxy = await startHttpProxy({ users: { u: 'p' }, hosts: { 'node.test': '127.0.0.1' } });
  const store = tempStore();
  const pn = new ProxyNet({ store, node: `node.test:${nodePort}` });
  await pn.set({ enabled: true, type: 'socks5', host: '127.0.0.1', port: socks.port });
  const server = new DesktopServer({ identity: store.identity(), store, name: 'Laptop', port: 0, relay: `node.test:${nodePort}`, dialNode: (host, port) => pn.dial(host, port) });
  pn.on('change', () => server.reconnectRelay());
  await server.start();
  const link = server.startRelay();
  const phoneKeys = KeyPair.generate();
  let phone = null;
  let conn = null;
  t.after(() => {
    conn?.close();
    phone?.close();
    server.stop();
    pn.stop();
    relay.close();
    socks.close();
    httpProxy.close();
  });
  await waitFor(() => link.state === 'online');
  assert.deepEqual(socks.seen.map((x) => x.host), ['node.test'], 'angemeldet über den Proxy, mit Namen');

  // Das Handy ist woanders: Tunnel über den Node, darin die Kopplung – der Computer öffnet die Datenverbindung über den Proxy.
  const pairing = parsePairing(server.pairing().uri);
  const computerKey = server.identity.publicKey.toString('hex');
  phone = await phoneAtRelay({ host: '127.0.0.1', port: nodePort, identity: phoneKeys, watch: [computerKey] });
  const session = once(server, 'session');
  conn = await connectPhone({ socket: await phone.tunnel(computerKey), desktopKey: pairing.key, identity: phoneKeys, secret: pairing.secret, name: 'Annas Handy', features: { api: 9 } });
  await session;
  assert.equal(store.phone.key, bytes.hex(phoneKeys.publicKey));
  assert.equal(socks.seen.length, 2, 'Datenverbindung des Tunnels ebenfalls über den Proxy');
  assert.equal(server.tunnels.size, 1);

  // Umstellen auf einen anderen Proxy (HTTP mit Anmeldung): Tunnel zu, Node-Verbindung neu über den neuen Weg.
  const closed = once(server, 'closed');
  await pn.set({ enabled: true, type: 'http', host: '127.0.0.1', port: httpProxy.port, username: 'u', password: 'p' });
  await closed;
  await waitFor(() => link.state === 'online' && httpProxy.seen.some((x) => x.host === 'node.test'));
  assert.equal(server.tunnels.size, 0);
  assert.equal(httpProxy.seen.at(-1).auth, 'u');

  // Proxy nicht erreichbar: „node.test“ gibt es nur beim Proxy – der Computer bleibt offline, statt es anders zu versuchen.
  await pn.set({ enabled: true, type: 'socks5', host: '127.0.0.1', port: 9 });
  await waitFor(() => link.state === 'offline', 8000);
  assert.match(String(link.error?.message), /Proxy 127\.0\.0\.1:9 nicht erreichbar/);
});
