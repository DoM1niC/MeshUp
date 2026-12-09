'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { KeyPair } = require('../src/noise');
const { Relay } = require('../src/relay');
const { RelayClient } = require('../src/client');
const { WakeProxy } = require('../src/wake');
const { NodeStats } = require('../src/stats');
const { mailboxToken, parseEnvelope } = require('../src/mailbox');
const envelope = require('../src/mesh/envelope');

const wait = (ms) => new Promise((r) => setTimeout(r, ms));
const DAY = 24 * 3600 * 1000;
const hmac = (key, ...parts) => {
  const h = crypto.createHmac('sha256', key);
  for (const p of parts) h.update(p);
  return h.digest();
};

function tmpDir(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-mailbox-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  return dir;
}

/** Uhr zum Weiterstellen (Ablauf, Weckplan). */
function clock(start = Date.now()) {
  const c = { t: start, now: () => c.t, tick: (ms) => (c.t += ms) };
  return c;
}

async function start(t, { dir = null, limits = {}, now, waker = null, identity = KeyPair.generate(), meter = null } = {}) {
  const relay = new Relay({ identity, name: 'mbox-node', now, waker, meter, mailbox: { dir: dir && path.join(dir, 'mailbox'), limits } });
  const port = await relay.listen(0, '127.0.0.1');
  t.after(() => relay.close());
  return { relay, port, identity };
}

async function client(t, port, identity = KeyPair.generate()) {
  const c = await RelayClient.connect({ host: '127.0.0.1', port, identity });
  t.after(() => c.close());
  return Object.assign(c, { keys: identity });
}

/**
 * Was die App zu einem Postfach ableitet (mesh.MailboxKeys): Kennung und Schlüssel aus einem Geheimnis und dem Schlüssel des
 * Nodes, je Kontakt Label und Token.
 */
function mailboxOf(nodeKey, master = crypto.randomBytes(32)) {
  const key = hmac(master, Buffer.from('MeshUp-mailbox-key/1'), nodeKey);
  const id = hmac(master, Buffer.from('MeshUp-mailbox-id/1'), nodeKey).subarray(0, 16).toString('hex');
  const access = (contact) => {
    const label = hmac(master, Buffer.from('MeshUp-mailbox-label/1'), nodeKey, contact).subarray(0, 16);
    return { label: label.toString('hex'), token: mailboxToken(key, label).toString('hex') };
  };
  return { id, key: key.toString('hex'), access };
}

/** Echter Umschlag von sender an recipient (wie die App), Inhalt [size] Byte. */
function sealed(sender, recipient, size = 200, createdAt = Date.now()) {
  const { envelope: e, ackSecret } = envelope.seal(sender, recipient.publicKey, crypto.randomBytes(size), createdAt);
  return { bytes: e.encode(), id: e.id.toString('hex'), ackSecret };
}

test('Token: Ableitung wie in der App (gemeinsamer Vektor mit MailboxKeysTest.kt)', () => {
  const master = Buffer.alloc(32, 1);
  const nodeKey = Buffer.alloc(32, 2);
  const contact = Buffer.alloc(32, 3);
  const box = mailboxOf(nodeKey, master);
  assert.equal(box.key, 'e1350b5f29265fc6fe63a4731361c2280127702936e62128691025809713ab80');
  assert.equal(box.id, '57bb4dd960e0db2efc1767520c77d205');
  assert.deepEqual(box.access(contact), { label: '16d26e9bd3dd745f8fbd31bba8d67ce3', token: '3a04e2cd2928c53eac8c84473e62ceef' });
});

test('Ohne --mailbox: keine Fähigkeit, mbox-Nachrichten bleiben unbeantwortet; ältere Geräte merken nichts', async (t) => {
  const relay = new Relay({ identity: KeyPair.generate(), name: 'alt' });
  const port = await relay.listen(0, '127.0.0.1');
  t.after(() => relay.close());
  const c = await client(t, port);
  assert.deepEqual(c.info.features, ['gate', 'dir']);
  assert.equal(c.info.mbox, undefined);
  let answered = false;
  c.on('message', (m) => {
    if (m.t?.startsWith('mbox-')) answered = true;
  });
  c.send({ t: 'mbox-open', id: '00'.repeat(16), key: '11'.repeat(32), ref: 1 });
  c.send({ t: 'ping' });
  await c.next('pong');
  await wait(20);
  assert.equal(answered, false);
  assert.equal(relay.stats().mailbox, undefined);
  assert.equal(relay.usage().mailbox, undefined);
});

test('Ablegen, Abholen, Löschen nach Bestätigung – der Empfänger öffnet den Umschlag', async (t) => {
  const dir = tmpDir(t);
  const { relay, port } = await start(t, { dir });
  const owner = await client(t, port);
  const sender = await client(t, port);
  assert.ok(owner.info.features.includes('mbox'));
  assert.deepEqual(owner.info.mbox, {
    v: 1,
    max: 768 * 1024,
    days: 7,
    wake: false,
    slots: true,
    fan: { v: 1, items: 1024, blob: 768 * 1024, env: 16 * 1024, message: 2 * 1024 * 1024 },
  });

  // Ein Gerät ohne Postfach-Unterstützung nutzt den Node wie bisher.
  const old = await client(t, port);
  old.send({ t: 'watch', keys: [] });
  assert.deepEqual((await old.next('online')).keys, []);

  const box = mailboxOf(owner.relayKey);
  const opened = await owner.request({ t: 'mbox-open', id: box.id, key: box.key });
  assert.equal(opened.ok, true);
  assert.equal(opened.count, 0);
  assert.equal(opened.wake, false);

  const env = sealed(sender.keys, owner.keys, 500);
  const news = owner.next('mbox-new');
  const access = box.access(sender.keys.publicKey);
  const stored = await sender.request({ t: 'mbox-put', id: box.id, ...access, env: env.bytes.toString('base64') });
  assert.equal(stored.status, 'stored');
  assert.equal((await news).count, 1, 'der verbundene Besitzer erfährt es sofort');
  // Dieselbe ID noch einmal: nicht doppelt.
  const again = await sender.request({ t: 'mbox-put', id: box.id, ...access, env: env.bytes.toString('base64') });
  assert.equal(again.status, 'duplicate');
  assert.equal(relay.mailbox.items, 1);

  const files = fs.readdirSync(path.join(dir, 'mailbox', box.id));
  assert.deepEqual(files, [`${env.id}.mbx`]);
  assert.equal(fs.statSync(path.join(dir, 'mailbox', box.id, files[0])).mode & 0o777, 0o600);
  assert.equal(fs.statSync(path.join(dir, 'mailbox', box.id)).mode & 0o777, 0o700);

  // Nur der Besitzer holt ab – ein anderer Schlüssel bekommt nichts.
  const other = await sender.requestAll({ t: 'mbox-fetch' }, 'mbox-fetched');
  assert.deepEqual(other.map((m) => m.t), ['mbox-fetched']);
  assert.equal(other[0].count, 0);

  const got = await owner.requestAll({ t: 'mbox-fetch' }, 'mbox-fetched');
  assert.deepEqual(got.map((m) => m.t), ['mbox-item', 'mbox-fetched']);
  assert.equal(got[0].id, env.id);
  const bytes = Buffer.from(got[0].env, 'base64');
  assert.ok(bytes.equals(env.bytes));
  const opened2 = envelope.open(owner.keys, envelope.Envelope.decode(bytes));
  assert.ok(opened2.senderKey.equals(sender.keys.publicKey));
  assert.equal(got[1].more, false);

  // Ein fremder Schlüssel kann nichts bestätigen.
  assert.equal((await sender.request({ t: 'mbox-ack', ids: [env.id] })).removed, 0);
  const acked = await owner.request({ t: 'mbox-ack', ids: [env.id] });
  assert.equal(acked.removed, 1);
  await wait(30);
  assert.deepEqual(fs.readdirSync(path.join(dir, 'mailbox', box.id)), []);
  assert.equal(relay.mailbox.items, 0);
  assert.equal(relay.mailbox.total, 0);
  const empty = await owner.requestAll({ t: 'mbox-fetch' }, 'mbox-fetched');
  assert.equal(empty.length, 1);

  const s = relay.stats().mailbox;
  assert.equal(s.stored, 1);
  assert.equal(s.duplicate, 1);
  assert.equal(s.pickedUp, 1);
  assert.equal(s.boxes, 1);

  // Schließen: Postfach samt Inhalt weg, danach nimmt es nichts mehr an.
  await sender.request({ t: 'mbox-put', id: box.id, ...access, env: sealed(sender.keys, owner.keys).bytes.toString('base64') });
  assert.equal((await owner.request({ t: 'mbox-close' })).removed, 1);
  const gone = await sender.request({ t: 'mbox-put', id: box.id, ...access, env: sealed(sender.keys, owner.keys).bytes.toString('base64') });
  assert.equal(gone.status, 'gone');
  await wait(30);
  assert.equal(fs.existsSync(path.join(dir, 'mailbox', box.id)), false);
});

test('Falsches Token, gesperrte Kennung, fremdes Postfach, kaputte und zu große Umschläge', async (t) => {
  const { relay, port } = await start(t, { limits: { maxEnvelope: 4096 } });
  const owner = await client(t, port);
  const sender = await client(t, port);
  const stranger = await client(t, port);
  const box = mailboxOf(owner.relayKey);
  await owner.request({ t: 'mbox-open', id: box.id, key: box.key });
  const put = (c, extra) => c.request({ t: 'mbox-put', id: box.id, env: sealed(c.keys, owner.keys).bytes.toString('base64'), ...extra });

  const access = box.access(sender.keys.publicKey);
  assert.equal((await put(stranger, { label: access.label, token: 'ab'.repeat(16) })).status, 'denied');
  // Ein Token gilt nur zu seinem Label.
  const mine = box.access(stranger.keys.publicKey);
  assert.equal((await put(stranger, { label: mine.label, token: access.token })).status, 'denied');
  assert.equal((await put(sender, access)).status, 'stored');

  // Blockiert: Der Besitzer nennt das Label beim Einrichten – ab dann abgewiesen.
  await owner.request({ t: 'mbox-open', id: box.id, key: box.key, revoked: [access.label] });
  assert.equal((await put(sender, access)).status, 'denied');
  await owner.request({ t: 'mbox-open', id: box.id, key: box.key, revoked: [] });
  assert.equal((await put(sender, access)).status, 'stored');

  // Neuer Postfach-Schlüssel: alle bisherigen Token ungültig.
  const rekeyed = mailboxOf(owner.relayKey);
  await owner.request({ t: 'mbox-open', id: box.id, key: rekeyed.key });
  assert.equal((await put(sender, access)).status, 'denied');
  await owner.request({ t: 'mbox-open', id: box.id, key: box.key });

  // Unbekanntes Postfach, fremde Kennung belegen.
  assert.equal((await sender.request({ t: 'mbox-put', id: 'cd'.repeat(16), ...access, env: sealed(sender.keys, owner.keys).bytes.toString('base64') })).status, 'gone');
  const taken = await stranger.request({ t: 'mbox-open', id: box.id, key: mailboxOf(stranger.relayKey).key });
  assert.deepEqual([taken.ok, taken.error], [false, 'taken']);
  assert.equal((await stranger.request({ t: 'mbox-open', id: 'zz', key: box.key })).error, 'invalid');

  // ID passt nicht zum Inhalt, abgelaufen, zu groß, kein Base64-Umschlag.
  const forged = sealed(sender.keys, owner.keys);
  forged.bytes[5] ^= 1;
  assert.equal((await sender.request({ t: 'mbox-put', id: box.id, ...access, env: forged.bytes.toString('base64') })).status, 'invalid');
  const old = sealed(sender.keys, owner.keys, 100, Date.now() - 15 * DAY);
  assert.equal((await sender.request({ t: 'mbox-put', id: box.id, ...access, env: old.bytes.toString('base64') })).status, 'invalid');
  assert.equal((await put(sender, { ...access, env: sealed(sender.keys, owner.keys, 5000).bytes.toString('base64') })).status, 'too-large');
  assert.equal((await sender.request({ t: 'mbox-put', id: box.id, ...access, env: 'kein Umschlag' })).status, 'invalid');
  assert.equal((await sender.request({ t: 'mbox-put', id: box.id, label: access.label })).status, 'invalid');
  assert.equal(relay.mailbox.items, 2);
  assert.ok(relay.stats().mailbox.rejected >= 9);
});

test('Kontingente: je Postfach, je Absender, insgesamt und je Verbindung', async (t) => {
  const { relay, port } = await start(t, { limits: { boxItems: 5, senderItems: 3, totalBytes: 64 * 1024, putsPerMinute: 12 } });
  const owner = await client(t, port);
  const a = await client(t, port);
  const b = await client(t, port);
  const box = mailboxOf(owner.relayKey);
  await owner.request({ t: 'mbox-open', id: box.id, key: box.key });
  const put = (c, size = 200) => c.request({ t: 'mbox-put', id: box.id, ...box.access(c.keys.publicKey), env: sealed(c.keys, owner.keys, size).bytes.toString('base64') });
  // Ein Absender höchstens 3 – die anderen kommen trotzdem noch hinein.
  for (let i = 0; i < 3; i += 1) assert.equal((await put(a)).status, 'stored');
  assert.equal((await put(a)).status, 'full');
  assert.equal((await put(b)).status, 'stored');
  assert.equal((await put(b)).status, 'stored');
  // Postfach voll (5).
  assert.equal((await put(b)).status, 'full');
  assert.equal(relay.mailbox.items, 5);

  // Insgesamt 64 KiB: ein zweites Postfach bekommt keinen großen Umschlag mehr.
  const owner2 = await client(t, port);
  const box2 = mailboxOf(owner2.relayKey);
  await owner2.request({ t: 'mbox-open', id: box2.id, key: box2.key });
  const big = await a.request({ t: 'mbox-put', id: box2.id, ...box2.access(a.keys.publicKey), env: sealed(a.keys, owner2.keys, 70000).bytes.toString('base64') });
  assert.equal(big.status, 'full');

  // Zwölf Ablagen je Minute und Verbindung, danach mit Wartezeit.
  const c = await client(t, port);
  const box3 = mailboxOf(owner2.relayKey);
  let limited = null;
  for (let i = 0; i < 13 && !limited; i += 1) {
    const r = await c.request({ t: 'mbox-put', id: box3.id, ...box3.access(c.keys.publicKey), env: 'x' });
    if (r.status === 'limited') limited = r;
  }
  assert.ok(limited, 'begrenzt');
  assert.ok(limited.retryAfter >= 1);
});

test('Plätze: ein neuer Umschlag ersetzt den bisherigen desselben Absenders mit demselben Platz – auch nach einem Neustart', async (t) => {
  const dir = tmpDir(t);
  const identity = KeyPair.generate();
  const first = await start(t, { dir, identity, limits: { senderItems: 2 } });
  const owner = await client(t, first.port);
  const a = await client(t, first.port);
  const b = await client(t, first.port);
  const box = mailboxOf(owner.relayKey);
  await owner.request({ t: 'mbox-open', id: box.id, key: box.key });
  const put = (c, e, slot) => c.request({ t: 'mbox-put', id: box.id, ...box.access(c.keys.publicKey), env: e.bytes.toString('base64'), wake: false, ...(slot === undefined ? {} : { slot }) });
  const ids = async (c = owner) => (await c.requestAll({ t: 'mbox-fetch' }, 'mbox-fetched')).filter((m) => m.t === 'mbox-item').map((m) => m.id);

  const message = sealed(a.keys, owner.keys);
  const seen1 = sealed(a.keys, owner.keys);
  const seenB = sealed(b.keys, owner.keys);
  assert.equal((await put(a, message)).status, 'stored');
  assert.equal((await put(a, seen1, 'seen')).status, 'stored');
  assert.equal((await put(b, seenB, 'seen')).status, 'stored');
  // Ein Absender mit zwei Umschlägen hat sein Kontingent (2) voll – der neue Hinweis ersetzt trotzdem den alten.
  const seen2 = sealed(a.keys, owner.keys);
  assert.equal((await put(a, seen2, 'seen')).status, 'stored');
  assert.deepEqual(await ids(), [message.id, seenB.id, seen2.id], 'nur der neueste Hinweis von a, der von b bleibt');
  assert.equal(first.relay.mailbox.items, 3);
  assert.equal(first.relay.stats().mailbox.replaced, 1);
  await wait(30);
  assert.equal(fs.existsSync(path.join(dir, 'mailbox', box.id, `${seen1.id}.mbx`)), false, 'die Datei des alten ist weg');
  // Ohne Platz bleibt alles wie bisher: Das Kontingent gilt.
  assert.equal((await put(a, sealed(a.keys, owner.keys))).status, 'full');
  // Ungültige Plätze nimmt der Node nicht an.
  for (const slot of ['', 'SEEN', 'x'.repeat(17), 7, 'se-en']) assert.equal((await put(a, sealed(a.keys, owner.keys), slot)).status, 'invalid');

  // Nach einem Neustart kennt der Node die Plätze noch.
  owner.close();
  a.close();
  first.relay.close();
  const second = await start(t, { dir, identity, limits: { senderItems: 2 } });
  const owner2 = await client(t, second.port, owner.keys);
  await owner2.request({ t: 'mbox-open', id: box.id, key: box.key });
  const a2 = await client(t, second.port, a.keys);
  const seen3 = sealed(a2.keys, owner2.keys);
  assert.equal((await put(a2, seen3, 'seen')).status, 'stored');
  assert.deepEqual(await ids(owner2), [message.id, seenB.id, seen3.id]);
});

test('Abholen in Teilen: höchstens fetchItems je Anfrage, weiter mit after', async (t) => {
  const { port } = await start(t, { limits: { fetchItems: 2 } });
  const owner = await client(t, port);
  const sender = await client(t, port);
  const box = mailboxOf(owner.relayKey);
  await owner.request({ t: 'mbox-open', id: box.id, key: box.key });
  const ids = [];
  for (let i = 0; i < 5; i += 1) {
    const e = sealed(sender.keys, owner.keys);
    ids.push(e.id);
    await sender.request({ t: 'mbox-put', id: box.id, ...box.access(sender.keys.publicKey), env: e.bytes.toString('base64') });
  }
  const seen = [];
  let after;
  for (let round = 0; round < 5; round += 1) {
    const got = await owner.requestAll({ t: 'mbox-fetch', ...(after ? { after } : {}) }, 'mbox-fetched');
    const items = got.filter((m) => m.t === 'mbox-item');
    assert.ok(items.length <= 2);
    seen.push(...items.map((m) => m.id));
    if (!got.at(-1).more) break;
    after = items.at(-1).id;
  }
  assert.deepEqual(seen, ids, 'alle, in der Reihenfolge der Ablage');
  // Ohne Bestätigung bleibt alles da.
  assert.equal((await owner.request({ t: 'mbox-open', id: box.id, key: box.key })).count, 5);

  // Wie die App: je Runde bestätigen, was ging, und nach dem letzten Gelieferten weiter – auch wenn der schon gelöscht ist.
  const first = await owner.requestAll({ t: 'mbox-fetch' }, 'mbox-fetched');
  const firstItems = first.filter((m) => m.t === 'mbox-item');
  assert.ok(firstItems.every((m) => Number.isFinite(m.at)));
  await owner.request({ t: 'mbox-ack', ids: firstItems.map((m) => m.id) });
  const last = firstItems.at(-1);
  const next = await owner.requestAll({ t: 'mbox-fetch', after: last.id, afterAt: last.at }, 'mbox-fetched');
  assert.deepEqual(next.filter((m) => m.t === 'mbox-item').map((m) => m.id), ids.slice(2, 4));
});

test('Ablauf: Umschläge nach der Aufbewahrung, Postfächer ohne Erneuerung nach 30 Tagen', async (t) => {
  const dir = tmpDir(t);
  const c = clock();
  const { relay, port } = await start(t, { dir, now: c.now, limits: { days: 2 } });
  const owner = await client(t, port);
  const sender = await client(t, port);
  const box = mailboxOf(owner.relayKey);
  await owner.request({ t: 'mbox-open', id: box.id, key: box.key });
  const e = sealed(sender.keys, owner.keys);
  await sender.request({ t: 'mbox-put', id: box.id, ...box.access(sender.keys.publicKey), env: e.bytes.toString('base64') });
  c.tick(DAY);
  relay.mailbox.sweep();
  assert.equal(relay.mailbox.items, 1);
  c.tick(DAY + 1000);
  relay.mailbox.sweep();
  assert.equal(relay.mailbox.items, 0);
  assert.equal(relay.mailbox.stats().expired, 1);
  await wait(30);
  assert.deepEqual(fs.readdirSync(path.join(dir, 'mailbox', box.id)), []);

  c.tick(31 * DAY);
  relay.mailbox.sweep();
  assert.equal(relay.mailbox.boxes.size, 0);
  await wait(30);
  assert.equal(fs.existsSync(path.join(dir, 'mailbox', box.id)), false);
  relay.mailbox.flush();
  assert.deepEqual(JSON.parse(fs.readFileSync(path.join(dir, 'mailbox', 'boxes.json'), 'utf8')).boxes, []);
});

test('Neustart: Postfächer und Umschläge bleiben, Halbes und Verwaistes fällt weg, die Datei verrät nichts im Klartext', async (t) => {
  const dir = tmpDir(t);
  const identity = KeyPair.generate();
  const push = 'https://push.example/abc123';
  const waker = new WakeProxy({ hosts: ['push.example'], fetch: async () => ({ status: 200, headers: new Map() }) });
  const first = await start(t, { dir, identity, waker });
  const owner = await client(t, first.port);
  const sender = await client(t, first.port);
  const box = mailboxOf(owner.relayKey);
  const opened = await owner.request({ t: 'mbox-open', id: box.id, key: box.key, push });
  assert.equal(opened.wake, true);
  const e1 = sealed(sender.keys, owner.keys);
  const e2 = sealed(sender.keys, owner.keys, 3000);
  const access = box.access(sender.keys.publicKey);
  for (const e of [e1, e2]) await sender.request({ t: 'mbox-put', id: box.id, ...access, env: e.bytes.toString('base64') });
  owner.close();
  sender.close();
  first.relay.close();

  const store = path.join(dir, 'mailbox');
  const text = fs.readFileSync(path.join(store, 'boxes.json'), 'utf8');
  for (const secret of [box.key, push, owner.keys.publicKey.toString('hex'), access.label, access.token]) {
    assert.ok(!text.includes(secret), `boxes.json enthält ${secret.slice(0, 12)}…`);
  }
  assert.equal(fs.statSync(path.join(store, 'boxes.json')).mode & 0o777, 0o600);
  // Liegengebliebenes: eine halb geschriebene Datei, ein fremdes Verzeichnis, ein kaputter Eintrag.
  fs.writeFileSync(path.join(store, box.id, `${'ee'.repeat(16)}.mbx.tmp`), 'halb');
  fs.writeFileSync(path.join(store, box.id, `${'dd'.repeat(16)}.mbx`), 'kaputt');
  fs.mkdirSync(path.join(store, 'ff'.repeat(16)));
  fs.writeFileSync(path.join(store, 'ff'.repeat(16), 'x.mbx'), 'verwaist');

  const second = await start(t, { dir, identity, waker });
  assert.equal(second.relay.mailbox.items, 2);
  assert.deepEqual(fs.readdirSync(path.join(store, box.id)).sort(), [`${e1.id}.mbx`, `${e2.id}.mbx`].sort());
  assert.equal(fs.existsSync(path.join(store, 'ff'.repeat(16))), false);
  const again = await client(t, second.port, owner.keys);
  const reopened = await again.request({ t: 'mbox-open', id: box.id, key: box.key, push });
  assert.equal(reopened.count, 2);
  const got = await again.requestAll({ t: 'mbox-fetch' }, 'mbox-fetched');
  const bytes = got.filter((m) => m.t === 'mbox-item').map((m) => Buffer.from(m.env, 'base64'));
  assert.ok(bytes[0].equals(e1.bytes) && bytes[1].equals(e2.bytes));
  // Das alte Token gilt weiter (Schlüssel aus der Datei).
  const s2 = await client(t, second.port, sender.keys);
  assert.equal((await s2.request({ t: 'mbox-put', id: box.id, ...access, env: sealed(s2.keys, owner.keys).bytes.toString('base64') })).status, 'stored');

  // Eine unlesbare boxes.json wird beiseitegelegt; die Umschläge sind dann verwaist.
  second.relay.close();
  fs.writeFileSync(path.join(store, 'boxes.json'), '{kaputt');
  const third = await start(t, { dir, identity });
  assert.equal(third.relay.mailbox.boxes.size, 0);
  assert.equal(third.relay.mailbox.items, 0);
  assert.ok(fs.readdirSync(store).some((f) => f.startsWith('boxes.json.broken-')));
});

test('Neue Kennung desselben Besitzers: Inhalt zieht mit um', async (t) => {
  const dir = tmpDir(t);
  const { relay, port } = await start(t, { dir });
  const owner = await client(t, port);
  const sender = await client(t, port);
  const box = mailboxOf(owner.relayKey);
  await owner.request({ t: 'mbox-open', id: box.id, key: box.key });
  const e = sealed(sender.keys, owner.keys);
  await sender.request({ t: 'mbox-put', id: box.id, ...box.access(sender.keys.publicKey), env: e.bytes.toString('base64') });
  const fresh = mailboxOf(owner.relayKey);
  const opened = await owner.request({ t: 'mbox-open', id: fresh.id, key: fresh.key });
  assert.equal(opened.count, 1);
  assert.equal(relay.mailbox.boxes.size, 1);
  assert.equal(relay.mailbox.items, 1);
  assert.ok(fs.existsSync(path.join(dir, 'mailbox', fresh.id, `${e.id}.mbx`)));
  assert.equal(fs.existsSync(path.join(dir, 'mailbox', box.id)), false);
  const got = await owner.requestAll({ t: 'mbox-fetch' }, 'mbox-fetched');
  assert.equal(got[0].id, e.id);
});

test('Wecken: abwesender Besitzer nach einer Ablage und nach Plan, Bestätigungen nie, ungültige Adresse vergessen', async (t) => {
  const c = clock();
  const posts = [];
  let status = 200;
  const waker = new WakeProxy({
    hosts: ['push.example'],
    now: c.now,
    fetch: async (url, init) => {
      posts.push({ url, body: String(init.body) });
      return { status, headers: new Map() };
    },
  });
  const { relay, port } = await start(t, { now: c.now, waker });
  const owner = await client(t, port);
  const sender = await client(t, port);
  const box = mailboxOf(owner.relayKey);
  // Nur Rechner, an die der Node wecken darf.
  assert.equal((await owner.request({ t: 'mbox-open', id: box.id, key: box.key, push: 'https://evil.example/x' })).wake, false);
  assert.equal((await owner.request({ t: 'mbox-open', id: box.id, key: box.key, push: 'https://push.example/topic' })).wake, true);
  const access = box.access(sender.keys.publicKey);
  const put = (wake) => sender.request({ t: 'mbox-put', id: box.id, ...access, env: sealed(sender.keys, owner.keys).bytes.toString('base64'), ...(wake === undefined ? {} : { wake }) });

  // Verbunden: kein Weckruf, sondern mbox-new.
  const news = owner.next('mbox-new');
  assert.deepEqual(await put(), { t: 'mbox-stored', ref: 1, status: 'stored', wake: true });
  await news;
  assert.equal(posts.length, 0);
  owner.close();
  await wait(30);

  // Weg: Bestätigung weckt nicht, Inhalt schon – aber nicht zweimal binnen 30 s.
  await put(false);
  await wait(10);
  assert.equal(posts.length, 0);
  await put();
  await put();
  await wait(10);
  assert.equal(posts.length, 1);
  assert.equal(posts[0].url, 'https://push.example/topic');
  assert.equal(posts[0].body, 'wake');

  // Nach Plan: 2 min, dann 10 min.
  c.tick(60000);
  relay.mailbox.sweep();
  await wait(5);
  assert.equal(posts.length, 1);
  c.tick(61000);
  relay.mailbox.sweep();
  await wait(5);
  assert.equal(posts.length, 2);
  c.tick(5 * 60000);
  relay.mailbox.sweep();
  await wait(5);
  assert.equal(posts.length, 2);
  c.tick(6 * 60000);
  relay.mailbox.sweep();
  await wait(5);
  assert.equal(posts.length, 3);

  // Adresse abgemeldet: vergessen, bis der Besitzer eine neue nennt.
  status = 410;
  c.tick(31 * 60000);
  relay.mailbox.sweep();
  await wait(10);
  assert.equal(posts.length, 4);
  assert.equal(relay.mailbox.boxes.get(box.id).push, null);
  c.tick(3 * 3600000);
  relay.mailbox.sweep();
  await wait(5);
  assert.equal(posts.length, 4);

  // Abgeholt: nichts Weckendes mehr – der Plan endet.
  const back = await client(t, port, owner.keys);
  status = 200;
  await back.request({ t: 'mbox-open', id: box.id, key: box.key, push: 'https://push.example/topic' });
  const got = await back.requestAll({ t: 'mbox-fetch' }, 'mbox-fetched');
  await back.request({ t: 'mbox-ack', ids: got.filter((m) => m.t === 'mbox-item').map((m) => m.id) });
  back.close();
  await wait(20);
  c.tick(24 * 3600000);
  relay.mailbox.sweep();
  await wait(5);
  assert.equal(posts.length, 4);
});

test('Statistik: Ablagen, Abholungen und Belegung – nur Gesamtwerte, keine Kennungen', async (t) => {
  let relay;
  const stats = new NodeStats({ name: 'mbox-node', features: ['mailbox'], source: () => relay.usage(), keys: () => relay.clients.keys() });
  const started = await start(t, { meter: stats });
  relay = started.relay;
  stats.start();
  t.after(() => stats.close());
  const owner = await client(t, started.port);
  const sender = await client(t, started.port);
  const box = mailboxOf(owner.relayKey);
  await owner.request({ t: 'mbox-open', id: box.id, key: box.key });
  const access = box.access(sender.keys.publicKey);
  const ids = [];
  for (let i = 0; i < 3; i += 1) {
    const e = sealed(sender.keys, owner.keys, 1000);
    ids.push(e.id);
    await sender.request({ t: 'mbox-put', id: box.id, ...access, env: e.bytes.toString('base64') });
  }
  await owner.request({ t: 'mbox-ack', ids: [ids[0]] });
  stats.sample();
  assert.equal(stats.totals.deposits, 3);
  assert.equal(stats.totals.pickups, 1);
  assert.deepEqual(Object.keys(relay.usage().mailbox), ['items', 'bytes']);
  const view = stats.view();
  assert.equal(view.today.deposits, 3);
  assert.equal(view.today.pickups, 1);
  assert.equal(view.mailbox.items, 3, 'Höchststand der Viertelstunde');
  assert.ok(view.mailbox.bytes > 3000);
  const all = JSON.stringify(view) + stats.page('de') + stats.page('en');
  for (const secret of [box.id, box.key, access.label, access.token, ...ids, owner.keys.publicKey.toString('hex').slice(0, 12), sender.keys.publicKey.toString('hex').slice(0, 12)]) {
    assert.ok(!all.includes(secret), `Statistik enthält ${secret.slice(0, 12)}`);
  }
  assert.ok(stats.page('de').includes('Im Postfach'));
  assert.ok(stats.page('en').includes('In the mailbox'));
});

test('parseEnvelope prüft Version, Größe, ID und Zeiten wie die App', () => {
  const a = KeyPair.generate();
  const b = KeyPair.generate();
  const now = Date.now();
  const e = sealed(a, b, 100, now);
  assert.deepEqual(parseEnvelope(e.bytes, now), { id: e.id, expiresAt: now + envelope.TTL_MS });
  assert.equal(parseEnvelope(e.bytes, now + envelope.TTL_MS), null, 'abgelaufen');
  assert.equal(parseEnvelope(sealed(a, b, 100, now + 2 * DAY).bytes, now), null, 'aus der Zukunft');
  const v2 = Buffer.from(e.bytes);
  v2[0] = 2;
  assert.equal(parseEnvelope(v2, now), null);
  assert.equal(parseEnvelope(e.bytes.subarray(0, 100), now), null);
  const hops = Buffer.from(e.bytes);
  hops[65] = 9; // Weiterreichungen zählen nicht zur ID
  assert.equal(parseEnvelope(hops, now).id, e.id);
});

test('Großer Umschlag (fast 768 KiB) passt durch die Steuerverbindung; zu viel unterwegs heißt „busy“', async (t) => {
  const { relay, port } = await start(t);
  const owner = await client(t, port);
  const sender = await client(t, port);
  const box = mailboxOf(owner.relayKey);
  await owner.request({ t: 'mbox-open', id: box.id, key: box.key });
  const big = sealed(sender.keys, owner.keys, 786000);
  assert.ok(big.bytes.length > 760 * 1024 && big.bytes.length <= 768 * 1024);
  const stored = await sender.request({ t: 'mbox-put', id: box.id, ...box.access(sender.keys.publicKey), env: big.bytes.toString('base64') });
  assert.equal(stored.status, 'stored');
  relay.mailbox.limits.inFlightBytes = 1000;
  const busy = await owner.requestAll({ t: 'mbox-fetch' }, 'mbox-fetched');
  assert.deepEqual([busy.length, busy[0].busy, busy[0].more], [1, true, true]);
  relay.mailbox.limits.inFlightBytes = 16 * 1024 * 1024;
  const got = await owner.requestAll({ t: 'mbox-fetch' }, 'mbox-fetched');
  assert.ok(Buffer.from(got[0].env, 'base64').equals(big.bytes));
  await wait(20);
  assert.equal(relay.mailbox.inFlight, 0, 'nach dem Senden nichts mehr unterwegs');
});

test('Postfach-Ordner im Datenordner: Fremdes daneben bleibt beim Aufräumen unberührt', async (t) => {
  const dir = tmpDir(t);
  const store = path.join(dir, 'mailbox');
  fs.mkdirSync(store, { recursive: true });
  fs.writeFileSync(path.join(store, 'notiz.txt'), 'bleibt');
  fs.mkdirSync(path.join(store, 'eigenes'));
  await start(t, { dir });
  assert.equal(fs.readFileSync(path.join(store, 'notiz.txt'), 'utf8'), 'bleibt');
  assert.ok(fs.existsSync(path.join(store, 'eigenes')));
});

test('Gleichzeitige Ablagen: was noch geschrieben wird, zählt für die Grenzen je Postfach und Absender mit', async (t) => {
  const dir = tmpDir(t);
  const { relay, port } = await start(t, { dir, limits: { senderItems: 3, senderBytes: 4000, boxBytes: 6000 } });
  const owner = await client(t, port);
  const a = await client(t, port);
  const b = await client(t, port);
  const box = mailboxOf(owner.relayKey);
  await owner.request({ t: 'mbox-open', id: box.id, key: box.key });
  const put = (c, size = 200) => c.request({ t: 'mbox-put', id: box.id, ...box.access(c.keys.publicKey), env: sealed(c.keys, owner.keys, size).bytes.toString('base64') });
  // Acht auf einmal (die Dateien werden nebenher geschrieben): höchstens drei je Absender.
  const first = await Promise.all(Array.from({ length: 8 }, () => put(a)));
  assert.equal(first.filter((r) => r.status === 'stored').length, 3);
  assert.equal(first.filter((r) => r.status === 'full').length, 5);
  assert.equal(relay.mailbox.boxes.get(box.id).items.size, 3);
  // Bytes: b darf 4000 je Absender, das Postfach fasst noch gut 4000 – von vier großen auf einmal passt nur einer.
  const second = await Promise.all(Array.from({ length: 4 }, () => put(b, 2500)));
  assert.equal(second.filter((r) => r.status === 'stored').length, 1);
  assert.ok(relay.mailbox.boxes.get(box.id).bytes <= 6000);
  assert.equal(fs.readdirSync(path.join(dir, 'mailbox', box.id)).length, 4, 'keine Dateien über die gezählten hinaus');
});

test('Postfach zieht während einer Ablage um: keine ungezählte Datei im neuen Ordner', async (t) => {
  const dir = tmpDir(t);
  const { relay } = await start(t, { dir });
  const mbox = relay.mailbox;
  const fake = (keys) => ({ key: keys.publicKey.toString('hex'), address: '127.0.0.1', closed: false, send() {} });
  // early: Umzug, bevor die Datei angelegt ist; sonst, sobald die halb geschriebene Datei da ist.
  for (const early of [true, false, false, false]) {
    const ownerKeys = KeyPair.generate();
    const senderKeys = KeyPair.generate();
    const owner = fake(ownerKeys);
    const box = mailboxOf(relay.identity.publicKey);
    assert.equal(mbox.open(owner, { id: box.id, key: box.key }).ok, true);
    const e = sealed(senderKeys, ownerKeys, 300000);
    const before = mbox.items;
    const pending = mbox.put(fake(senderKeys), { id: box.id, ...box.access(senderKeys.publicKey), env: e.bytes.toString('base64') });
    const file = path.join(dir, 'mailbox', box.id, `${e.id}.mbx`);
    if (!early) {
      for (let i = 0; i < 100000 && !fs.existsSync(`${file}.tmp`) && !fs.existsSync(file); i += 1) await new Promise((r) => setImmediate(r));
    }
    const fresh = mailboxOf(relay.identity.publicKey);
    assert.equal(mbox.open(owner, { id: fresh.id, key: fresh.key }).ok, true);
    const status = (await pending).status;
    assert.ok(['gone', 'stored'].includes(status), status);
    await wait(100);
    // Im neuen Ordner liegt genau, was gezählt ist – nichts Halbes, nichts Verwaistes.
    const counted = mbox.items - before;
    assert.equal(counted, status === 'stored' ? 1 : 0);
    assert.deepEqual(fs.readdirSync(path.join(dir, 'mailbox', fresh.id)), counted ? [`${e.id}.mbx`] : []);
    assert.equal(fs.existsSync(path.join(dir, 'mailbox', box.id)), false);
  }
});
