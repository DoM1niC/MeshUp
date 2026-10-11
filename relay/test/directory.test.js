'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { KeyPair } = require('../src/noise');
const { Relay, addressBucket } = require('../src/relay');
const { RelayClient } = require('../src/client');
const { Directory, DailyQuota, directorySecret, DAY_MS } = require('../src/directory');

// Stellvertreter für die Argon2id-Prüfsumme der App (64 Hex-Zeichen) – der Node rechnet sie nie selbst.
const id = (s) => crypto.createHash('sha256').update(s).digest('hex');
const hex = (k) => k.publicKey.toString('hex');
const KEY_A = 'aa'.repeat(32);
const KEY_B = 'bb'.repeat(32);
const PHONE = id('tel:+4915123456789');
const MAIL = id('mail:max@example.org');

function clock(start = Date.UTC(2026, 9, 3, 12)) {
  let t = start;
  const now = () => t;
  now.advance = (ms) => {
    t += ms;
  };
  return now;
}

function tmpDir(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-dir-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  return dir;
}

function directory(options = {}) {
  return new Directory({ secret: crypto.randomBytes(32), now: clock(), ...options });
}

test('Verzeichnis: wer eine Kennung zuerst einträgt, behält sie', () => {
  const dir = directory();
  assert.deepEqual(dir.register(KEY_A, [PHONE]).accepted, [PHONE]);
  const b = dir.register(KEY_B, [PHONE, MAIL]);
  assert.deepEqual(b.taken, [PHONE]);
  assert.deepEqual(b.accepted, [MAIL]);
  assert.deepEqual(dir.lookup([PHONE, MAIL, id('unbekannt')]), [
    { id: PHONE, key: KEY_A },
    { id: MAIL, key: KEY_B },
  ]);
  // Erneuern ändert nichts am Besitz.
  assert.deepEqual(dir.register(KEY_A, [PHONE]).accepted, [PHONE]);
  assert.deepEqual(dir.register(KEY_B, [PHONE, MAIL]).taken, [PHONE]);
});

test('Verzeichnis: nach Ablauf oder Entfernen darf ein anderer Schlüssel übernehmen', () => {
  const now = clock();
  const dir = directory({ now });
  const { expires } = dir.register(KEY_A, [PHONE, MAIL]);
  assert.equal(expires % DAY_MS, 0, 'Ablauf auf ganze Tage gerundet');
  assert.ok(expires - now() >= 30 * DAY_MS && expires - now() <= 31 * DAY_MS);

  // Kurz vor Ablauf noch belegt, danach frei – auch ohne dass schon aufgeräumt wurde.
  now.advance(expires - now() - 1000);
  assert.deepEqual(dir.register(KEY_B, [PHONE]).taken, [PHONE]);
  now.advance(2000);
  assert.deepEqual(dir.lookup([PHONE]), []);
  assert.deepEqual(dir.register(KEY_B, [PHONE]).accepted, [PHONE]);
  assert.deepEqual(dir.lookup([PHONE]), [{ id: PHONE, key: KEY_B }]);

  // Entfernen gibt sofort frei.
  const fresh = directory();
  fresh.register(KEY_A, [PHONE, MAIL]);
  assert.equal(fresh.remove(KEY_A, [MAIL]), 1);
  assert.equal(fresh.remove(KEY_B), 0, 'fremde Einträge lassen sich nicht entfernen');
  assert.deepEqual(fresh.register(KEY_B, [MAIL]).accepted, [MAIL]);
  assert.equal(fresh.remove(KEY_A), 1);
  assert.deepEqual(fresh.register(KEY_B, [PHONE, MAIL]).accepted, [PHONE, MAIL]);
});

test('Verzeichnis: eine Eintragung ersetzt die bisherigen Kennungen, Erneuern verlängert', () => {
  const now = clock();
  const dir = directory({ now });
  const first = dir.register(KEY_A, [PHONE, MAIL]);
  const newPhone = id('tel:+4917000000000');
  dir.register(KEY_A, [newPhone, MAIL]);
  assert.deepEqual(dir.lookup([PHONE]), [], 'alte Nummer ist frei');
  assert.deepEqual(dir.register(KEY_B, [PHONE]).accepted, [PHONE]);
  now.advance(20 * DAY_MS);
  const renewed = dir.register(KEY_A, [newPhone, MAIL]);
  assert.equal(renewed.expires - first.expires, 20 * DAY_MS);
  now.advance(20 * DAY_MS); // 40 Tage nach der ersten Eintragung, 20 nach der Erneuerung
  dir.sweep();
  assert.deepEqual(dir.lookup([newPhone, MAIL]).map((m) => m.key), [KEY_A, KEY_A]);
  assert.deepEqual(dir.lookup([PHONE]), [], 'nicht erneuerte Einträge laufen ab');
  // Ungültiges wird ignoriert, höchstens vier Kennungen je Gerät.
  const many = [1, 2, 3, 4, 5].map((n) => id(`tel:${n}`));
  assert.deepEqual(dir.register(KEY_A, ['xyz', PHONE.toUpperCase(), ...many]).accepted, many.slice(0, 4));
});

test('Verzeichnis: begrenzte Größe, riesige Listen kosten kaum Zeit', () => {
  const dir = directory({ maxEntries: 2 });
  dir.register(KEY_A, [PHONE, MAIL]);
  const r = dir.register(KEY_B, [id('tel:+4917011111111')]);
  assert.equal(r.full, true);
  assert.deepEqual(r.accepted, []);
  // Eine Nachricht kann bis 1 MiB groß sein (~15 000 Kennungen): nur die ersten zählen.
  const huge = Array.from({ length: 15000 }, (_, i) => id(`x${i}`));
  const started = process.hrtime.bigint();
  assert.equal(dir.remove(KEY_A, huge), 0);
  // Ersetzt Annas zwei Einträge; mehr als zwei passen nicht hinein.
  assert.deepEqual(dir.register(KEY_A, huge), { accepted: huge.slice(0, 2), taken: [], expires: dir.expiryFor(), full: true });
  assert.ok(Number(process.hrtime.bigint() - started) / 1e6 < 200);
});

test('Verzeichnis: atomar gespeichert, ohne Kennungen oder Schlüssel im Klartext, nach Neustart wieder da', (t) => {
  const file = path.join(tmpDir(t), 'directory.json');
  const secret = crypto.randomBytes(32);
  const now = clock();
  const dir = new Directory({ secret, file, now, saveDelayMs: 10 });
  dir.register(KEY_A, [PHONE, MAIL]);
  dir.register(KEY_B, [id('tel:+15555215604')], 2 * DAY_MS);
  dir.close();

  const raw = fs.readFileSync(file, 'utf8');
  assert.equal(fs.statSync(file).mode & 0o777, 0o600);
  assert.ok(!fs.existsSync(`${file}.tmp`), 'keine halbe Datei');
  for (const secretText of [PHONE, MAIL, KEY_A, KEY_B]) assert.ok(!raw.includes(secretText), 'kein Klartext in der Datei');
  assert.equal(JSON.parse(raw).entries.length, 3);

  const again = new Directory({ secret, file, now });
  again.load();
  assert.deepEqual(again.lookup([PHONE, MAIL]), [
    { id: PHONE, key: KEY_A },
    { id: MAIL, key: KEY_A },
  ]);
  assert.deepEqual(again.register(KEY_B, [PHONE]).taken, [PHONE], 'Besitz übersteht den Neustart');
  again.remove(KEY_A); // ersetzt nach dem Laden ebenfalls alles des Geräts
  assert.deepEqual(again.lookup([PHONE, MAIL]), []);

  // Anderes Geheimnis (anderer Node-Schlüssel): die Datei nützt nichts.
  const foreign = new Directory({ secret: crypto.randomBytes(32), file, now });
  foreign.load();
  assert.deepEqual(foreign.lookup([PHONE, MAIL]), []);

  // Abgelaufenes wird beim Laden verworfen.
  now.advance(3 * DAY_MS);
  const later = new Directory({ secret, file, now });
  later.load();
  assert.equal(later.size, 2);
});

test('Verzeichnis: kaputte Datei wird beiseitegelegt statt überschrieben', (t) => {
  const dirPath = tmpDir(t);
  const file = path.join(dirPath, 'directory.json');
  fs.writeFileSync(file, '{kaputt');
  const dir = new Directory({ secret: crypto.randomBytes(32), file });
  dir.load();
  assert.equal(dir.size, 0);
  assert.ok(fs.readdirSync(dirPath).some((f) => f.startsWith('directory.json.broken-')));
});

test('Tageskontingent und Adress-Eimer', () => {
  const now = clock();
  const quota = new DailyQuota(5, now);
  assert.equal(quota.available('a'), 5);
  quota.consume('a', 4);
  assert.equal(quota.available('a'), 1);
  assert.equal(quota.available('b'), 5);
  assert.ok(quota.retryAfter('a') > 23 * 3600);
  now.advance(DAY_MS);
  assert.equal(quota.available('a'), 5);

  assert.equal(addressBucket('203.0.113.7'), '203.0.113.7');
  assert.equal(addressBucket('::ffff:203.0.113.7'), '203.0.113.7');
  assert.equal(addressBucket('2001:db8:1:2:aaaa:bbbb:cccc:dddd'), '2001:db8:1:2::/64');
  assert.equal(addressBucket('2001:db8:1:2::1'), '2001:db8:1:2::/64');
  assert.equal(addressBucket('2001:db8::1'), '2001:db8:0:0::/64');
  assert.equal(addressBucket('fe80::1%eth0'), 'fe80:0:0:0::/64');
  assert.equal(directorySecret(Buffer.alloc(32, 1)).length, 32);
});

async function start(t, options = {}) {
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node', ...options });
  const port = await relay.listen(0, '127.0.0.1');
  t.after(() => relay.close());
  return { relay, port };
}

async function connect(t, port, identity = KeyPair.generate()) {
  const c = await RelayClient.connect({ host: '127.0.0.1', port, identity });
  t.after(() => c.close());
  return c;
}

test('Node: Verzeichnis über die Steuerverbindung, an den angemeldeten Schlüssel gebunden', async (t) => {
  const { port, relay } = await start(t);
  const a = KeyPair.generate();
  const ca = await connect(t, port, a);
  const cb = await connect(t, port);
  assert.deepEqual(ca.info.features, ['gate', 'dir']);

  const reg = await ca.request({ t: 'dir-register', ids: [PHONE, MAIL], ttl: 30 * 86400 });
  assert.equal(reg.t, 'dir-registered');
  assert.deepEqual(reg.ids, [PHONE, MAIL]);
  assert.deepEqual(reg.taken, []);
  assert.ok(reg.expires > Date.now());
  assert.equal(relay.stats().directory, 2);

  const found = await cb.request({ t: 'dir-lookup', ids: [PHONE, id('niemand')] });
  assert.equal(found.t, 'dir-result');
  assert.deepEqual(found.matches, [{ id: PHONE, key: hex(a) }]);
  assert.equal(found.limited, undefined);

  // Ein anderer Schlüssel kann die Nummer weder übernehmen noch entfernen.
  assert.deepEqual((await cb.request({ t: 'dir-register', ids: [PHONE] })).taken, [PHONE]);
  assert.equal((await cb.request({ t: 'dir-remove', ids: [PHONE] })).removed, 0);
  assert.equal((await ca.request({ t: 'dir-remove' })).removed, 2);
  assert.deepEqual((await cb.request({ t: 'dir-register', ids: [PHONE] })).ids, [PHONE]);
});

test('Node: Nachschlagen begrenzt je Schlüssel, je Adresse und je Verbindung', async (t) => {
  const { port } = await start(t, { limits: { dirLookupsPerKeyPerDay: 3, dirLookupsPerIpPerDay: 5, dirLookupIds: 4 } });
  const owner = KeyPair.generate();
  const co = await connect(t, port, owner);
  await co.request({ t: 'dir-register', ids: [PHONE] });
  const ids = [id('1'), id('2'), PHONE, id('4')];

  const ca = await connect(t, port);
  const first = await ca.request({ t: 'dir-lookup', ids });
  assert.equal(first.limited, true, 'nur drei Kennungen je Schlüssel und Tag');
  assert.ok(first.retryAfter > 3600);
  assert.deepEqual(first.matches, [{ id: PHONE, key: hex(owner) }]);
  assert.equal((await ca.request({ t: 'dir-lookup', ids: [PHONE] })).matches.length, 0);

  // Neuer Schlüssel, gleiche Adresse: nur noch zwei übrig – neue Schlüssel helfen nicht.
  const cb = await connect(t, port);
  const second = await cb.request({ t: 'dir-lookup', ids: [id('x'), PHONE, id('y')] });
  assert.equal(second.limited, true);
  assert.deepEqual(second.matches, [{ id: PHONE, key: hex(owner) }]);
  const third = await cb.request({ t: 'dir-lookup', ids: [PHONE] });
  assert.equal(third.limited, true);
  assert.deepEqual(third.matches, []);

  // Zu viele auf einmal: nur die ersten dirLookupIds zählen, der Rest kommt in einer weiteren Anfrage.
  const { port: port2 } = await start(t);
  const cc = await connect(t, port2);
  const big = Array.from({ length: 1001 }, (_, i) => id(`n${i}`));
  const res = await cc.request({ t: 'dir-lookup', ids: big });
  assert.equal(res.limited, true);
  assert.equal(res.retryAfter, undefined);

  // Je Verbindung höchstens dirRequestsPerMinute Anfragen.
  const { port: port3 } = await start(t, { limits: { dirRequestsPerMinute: 2 } });
  const cd = await connect(t, port3);
  await cd.request({ t: 'dir-lookup', ids: [PHONE] });
  await cd.request({ t: 'dir-register', ids: [MAIL] });
  const blocked = await cd.request({ t: 'dir-lookup', ids: [MAIL] });
  assert.deepEqual(blocked, { t: 'dir-result', ref: blocked.ref, limited: true, retryAfter: 60, matches: [] });
});

test('Node: neue Kennungen je Adresse begrenzt, Erneuern kostet nichts', async (t) => {
  const { port } = await start(t, { limits: { dirClaimsPerIpPerDay: 2 } });
  const ca = await connect(t, port);
  assert.deepEqual((await ca.request({ t: 'dir-register', ids: [PHONE, MAIL] })).ids, [PHONE, MAIL]);
  assert.deepEqual((await ca.request({ t: 'dir-register', ids: [PHONE, MAIL] })).ids, [PHONE, MAIL]);
  const cb = await connect(t, port);
  const r = await cb.request({ t: 'dir-register', ids: [id('tel:+4917099999999')] });
  assert.equal(r.limited, true);
  assert.deepEqual(r.ids, []);
});

test('Node: Verzeichnis abschaltbar – Anfragen bleiben unbeantwortet wie bei älteren Nodes', async (t) => {
  const { port, relay } = await start(t, { directory: false });
  const c = await connect(t, port);
  assert.deepEqual(c.info.features, ['gate']);
  assert.equal(relay.stats().directory, undefined);
  let answered = false;
  c.on('message', (m) => {
    if (m.t.startsWith('dir-')) answered = true;
  });
  c.send({ t: 'dir-lookup', ids: [PHONE], ref: 1 });
  c.send({ t: 'ping' });
  await c.next('pong');
  assert.equal(answered, false);
});

test('Node: Verzeichnis übersteht einen Neustart (gleicher Schlüssel, gleiche Datei)', async (t) => {
  const file = path.join(tmpDir(t), 'directory.json');
  const identity = KeyPair.generate();
  const a = KeyPair.generate();
  const first = new Relay({ identity, directoryFile: file });
  const port = await first.listen(0, '127.0.0.1');
  const ca = await RelayClient.connect({ host: '127.0.0.1', port, identity: a });
  await ca.request({ t: 'dir-register', ids: [PHONE] });
  ca.close();
  first.close();

  const second = new Relay({ identity, directoryFile: file });
  const port2 = await second.listen(0, '127.0.0.1');
  t.after(() => second.close());
  const cb = await connect(t, port2);
  assert.deepEqual((await cb.request({ t: 'dir-lookup', ids: [PHONE] })).matches, [{ id: PHONE, key: hex(a) }]);
});

// Gleiche Werte wie DiscoveryIdsTest in der App (BouncyCastle) – hier gegen OpenSSL geprüft.
test('Prüfsumme der App: Argon2id-Vektoren', { skip: typeof crypto.argon2Sync !== 'function' && 'Node ohne crypto.argon2Sync' }, () => {
  const hash = (s) =>
    crypto
      .argon2Sync('argon2id', { message: Buffer.from(s), nonce: Buffer.from('MeshUp-directory/v1'), parallelism: 1, tagLength: 32, memory: 8192, passes: 2 })
      .toString('hex');
  assert.equal(hash('tel:+4915123456789'), '8352cc0250e64575405d96cc0018ed12af3dbb325e8d7cb06d5a6d7faf7780ef');
  assert.equal(hash('mail:max.mustermann@example.org'), '2980f696979e571043c68225a1aed968cec659de8620ddeecbe35fd6b1276885');
});
