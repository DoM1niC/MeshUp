'use strict';

/**
 * Sammel-Ablage am Postfach (mbox-fan, docs/plan-sender-keys.md Etappe 1): ein Blob für viele Postfächer, je Gerät ein kleiner
 * Umschlag. Geprüft: einmal gespeichert, Token je Eintrag, Kontingente (Blob einmal je Adresse und Node, je Postfach mit),
 * Abholen mit Blob und in Teilen, Löschen mit dem letzten Verweis, Neustart, Ratenbremse, ältere Clients unverändert.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { KeyPair } = require('../src/noise');
const { Relay } = require('../src/relay');
const { RelayClient } = require('../src/client');
const { mailboxToken } = require('../src/mailbox');
const envelope = require('../src/mesh/envelope');

const wait = (ms) => new Promise((r) => setTimeout(r, ms));
const hmac = (key, ...parts) => {
  const h = crypto.createHmac('sha256', key);
  for (const p of parts) h.update(p);
  return h.digest();
};

function tmpDir(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-fan-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  return dir;
}

async function start(t, { dir = null, limits = {}, identity = KeyPair.generate() } = {}) {
  const relay = new Relay({ identity, name: 'fan-node', mailbox: { dir: dir && path.join(dir, 'mailbox'), limits } });
  const port = await relay.listen(0, '127.0.0.1');
  t.after(() => relay.close());
  return { relay, port, identity };
}

async function client(t, port, identity = KeyPair.generate()) {
  const c = await RelayClient.connect({ host: '127.0.0.1', port, identity });
  t.after(() => c.close());
  return Object.assign(c, { keys: identity });
}

/** Postfach wie in der App (mesh.MailboxKeys). */
function mailboxOf(nodeKey, master = crypto.randomBytes(32)) {
  const key = hmac(master, Buffer.from('MeshUp-mailbox-key/1'), nodeKey);
  const id = hmac(master, Buffer.from('MeshUp-mailbox-id/1'), nodeKey).subarray(0, 16).toString('hex');
  const access = (contact) => {
    const label = hmac(master, Buffer.from('MeshUp-mailbox-label/1'), nodeKey, contact).subarray(0, 16);
    return { label: label.toString('hex'), token: mailboxToken(key, label).toString('hex') };
  };
  return { id, key: key.toString('hex'), access };
}

/** Kleiner Umschlag (wie Payload.Shared, ~0,4 KB) von sender an recipient. */
function small(sender, recipient) {
  const { envelope: e } = envelope.seal(sender, recipient.publicKey, crypto.randomBytes(120), Date.now());
  return { bytes: e.encode(), id: e.id.toString('hex') };
}

/** [n] Empfänger mit Postfach am Node; sie bleiben verbunden (ihr Postfach) – [online] = false trennt sie danach. */
async function members(t, port, n, sender) {
  const out = [];
  for (let i = 0; i < n; i += 1) {
    const c = await client(t, port);
    const box = mailboxOf(c.relayKey);
    assert.equal((await c.request({ t: 'mbox-open', id: box.id, key: box.key })).ok, true);
    out.push({ c, box, access: box.access(sender.keys.publicKey) });
  }
  return out;
}

const item = (m, sender, extra = {}) => {
  const env = small(sender.keys, m.c.keys);
  return { entry: { id: m.box.id, ...m.access, env: env.bytes.toString('base64'), ...extra }, env };
};

test('Sammel-Ablage: Blob einmal gespeichert, je Postfach ein Eintrag, Abholen mit Blob, weg mit dem letzten Verweis', async (t) => {
  const dir = tmpDir(t);
  const { relay, port } = await start(t, { dir });
  const sender = await client(t, port);
  assert.deepEqual(sender.info.mbox.fan, { v: 1, items: 1024, blob: 768 * 1024, env: 16 * 1024, message: 2 * 1024 * 1024 });
  const group = await members(t, port, 5, sender);
  const blob = crypto.randomBytes(250 * 1024); // Foto, einmal verschlüsselt
  const blobId = crypto.createHash('sha256').update(blob).digest().subarray(0, 16).toString('hex');
  const items = group.map((m) => item(m, sender));
  const news = group.map((m) => m.c.next('mbox-new'));

  const reply = await sender.request({ t: 'mbox-fan', blob: blob.toString('base64'), items: items.map((i) => i.entry) });
  assert.equal(reply.t, 'mbox-fanned');
  assert.equal(reply.blob, 'stored');
  assert.deepEqual(reply.status, Array(5).fill('stored'));
  assert.deepEqual(reply.wake, Array(5).fill(false));
  for (const n of await Promise.all(news)) assert.equal(n.count, 1, 'verbundene Besitzer hören „neu“');

  // Einmal auf der Platte, je Postfach nur der kleine Umschlag.
  const store = path.join(dir, 'mailbox');
  assert.deepEqual(fs.readdirSync(path.join(store, 'blobs')), [`${blobId}.blob`]);
  const total = relay.mailbox.total;
  assert.ok(total < blob.length + 5 * 2000, `belegt ${total} statt 5 × 250 KB`);
  assert.equal(relay.stats().mailbox.blobs, 1);
  assert.equal(relay.stats().mailbox.fanItems, 5);
  // Jedes Postfach rechnet den Blob mit (der Besitzer lädt ihn).
  assert.ok(relay.mailbox.boxes.get(group[0].box.id).bytes > blob.length);

  for (let i = 0; i < group.length; i += 1) {
    const got = await group[i].c.requestAll({ t: 'mbox-fetch' }, 'mbox-fetched');
    assert.deepEqual(got.map((m) => m.t), ['mbox-item', 'mbox-fetched']);
    assert.ok(Buffer.from(got[0].env, 'base64').equals(items[i].env.bytes));
    assert.ok(Buffer.from(got[0].blob, 'base64').equals(blob), 'der Blob kommt mit dem Eintrag');
    // Der Empfänger öffnet den kleinen Umschlag wie jeden anderen.
    const opened = envelope.open(group[i].c.keys, envelope.Envelope.decode(Buffer.from(got[0].env, 'base64')));
    assert.ok(opened.senderKey.equals(sender.keys.publicKey));
    assert.equal((await group[i].c.request({ t: 'mbox-ack', ids: [items[i].env.id] })).removed, 1);
    if (i < group.length - 1) assert.equal(relay.mailbox.blobs.size, 1, 'bleibt, solange noch ein Eintrag ihn nennt');
  }
  await wait(30);
  assert.equal(relay.mailbox.blobs.size, 0);
  assert.equal(relay.mailbox.total, 0);
  assert.deepEqual(fs.readdirSync(path.join(store, 'blobs')), []);
});

test('Sammel-Ablage: Token je Eintrag geprüft, falsche fallen einzeln durch; weitere Anfragen nur mit blobId', async (t) => {
  const { relay, port } = await start(t);
  const sender = await client(t, port);
  const stranger = await client(t, port);
  const group = await members(t, port, 3, sender);
  const blob = crypto.randomBytes(4000);
  const a = item(group[0], sender);
  const b = item(group[1], sender, { token: 'ab'.repeat(16) }); // falsches Token
  const c = item(group[2], sender, { id: 'cd'.repeat(16) }); // kein solches Postfach
  const reply = await sender.request({ t: 'mbox-fan', blob: blob.toString('base64'), items: [a.entry, b.entry, c.entry, { id: 'x' }] });
  assert.deepEqual(reply.status, ['stored', 'denied', 'gone', 'invalid']);
  assert.equal(relay.mailbox.items, 1);

  // Zweiter Teil derselben Nachricht: nur noch der Verweis.
  const blobId = crypto.createHash('sha256').update(blob).digest().subarray(0, 16).toString('hex');
  const d = item(group[1], sender);
  const again = await sender.request({ t: 'mbox-fan', blobId, items: [d.entry, a.entry] });
  assert.equal(again.blob, 'duplicate');
  assert.deepEqual(again.status, ['stored', 'duplicate']);
  assert.equal(relay.mailbox.blobs.get(blobId).refs, 2);
  // Unbekannter Verweis: die App schickt dann die Daten.
  const missing = await sender.request({ t: 'mbox-fan', blobId: 'ee'.repeat(16), items: [item(group[2], sender).entry] });
  assert.equal(missing.blob, 'missing');
  // Wer kein Token hat, legt auch per Sammel-Ablage nichts ab.
  const guess = { ...item(group[0], stranger).entry, ...group[0].box.access(stranger.keys.publicKey), token: 'ab'.repeat(16) };
  const foreign = await stranger.request({ t: 'mbox-fan', blob: crypto.randomBytes(100).toString('base64'), items: [guess] });
  assert.deepEqual(foreign.status, ['denied']);
  assert.equal(foreign.blob, 'unused');
  assert.equal(relay.mailbox.blobs.size, 1, 'ein Blob ohne angenommenen Eintrag wird nicht gespeichert');
  // Zu groß bzw. kaputt.
  const big = await sender.request({ t: 'mbox-fan', blob: crypto.randomBytes(768 * 1024 + 1).toString('base64'), items: [item(group[2], sender).entry] });
  assert.equal(big.blob, 'too-large');
  assert.deepEqual((await sender.request({ t: 'mbox-fan', blob: 'AA==', items: [item(group[2], sender).entry] })).status, ['invalid']);
  assert.deepEqual((await sender.request({ t: 'mbox-fan', blob: blob.toString('base64'), items: [] })).blob, 'invalid');
});

test('Sammel-Ablage: Kontingente – Blob einmal je Adresse und Node, je Postfach mit; Ratenbremse je 32 Einträge', async (t) => {
  const blobSize = 100 * 1024;
  // Tageskontingent: einmal Blob + kleine Umschläge passt, zehnmal der Blob (Einzelablage wie bisher) nicht.
  const { relay, port } = await start(t, { limits: { bytesPerIpPerDay: 3 * blobSize, boxBytes: blobSize + 4096, putsPerMinute: 60 } });
  const sender = await client(t, port);
  const group = await members(t, port, 10, sender);
  const blob = crypto.randomBytes(blobSize);
  const reply = await sender.request({ t: 'mbox-fan', blob: blob.toString('base64'), items: group.map((m) => item(m, sender).entry) });
  assert.deepEqual(reply.status, Array(10).fill('stored'));
  assert.ok(relay.mailbox.total < 2 * blobSize);
  // Je Postfach zählt der Blob mit: ein zweiter Blob gleicher Größe passt nicht mehr in boxBytes.
  const second = await sender.request({ t: 'mbox-fan', blob: crypto.randomBytes(blobSize).toString('base64'), items: [item(group[0], sender).entry] });
  assert.deepEqual(second.status, ['full']);
  // Adresse: zwei weitere Blobs à 100 KB sprengen das Tageskontingent (3 × 100 KB), auch an frische Postfächer.
  const more = await members(t, port, 2, sender);
  const third = await sender.request({ t: 'mbox-fan', blob: crypto.randomBytes(blobSize).toString('base64'), items: [item(more[0], sender).entry] });
  assert.deepEqual(third.status, ['stored']);
  const fourth = await sender.request({ t: 'mbox-fan', blob: crypto.randomBytes(blobSize).toString('base64'), items: [item(more[1], sender).entry] });
  assert.equal(fourth.blob, 'limited');
  assert.ok(fourth.retryAfter > 0);

  // Ratenbremse: 1024 Einträge zählen wie 32 Ablagen.
  const fresh = await start(t, { limits: { putsPerMinute: 40 } });
  const s2 = await client(t, fresh.port);
  const one = await members(t, fresh.port, 1, s2);
  const many = Array.from({ length: 1024 }, () => ({ ...item(one[0], s2).entry, token: 'ab'.repeat(16) }));
  const r1 = await s2.request({ t: 'mbox-fan', blob: crypto.randomBytes(100).toString('base64'), items: many });
  assert.equal(r1.status.filter((x) => x === 'denied').length, 1024);
  const r2 = await s2.request({ t: 'mbox-fan', blob: crypto.randomBytes(100).toString('base64'), items: many.slice(0, 300) });
  assert.equal(r2.blob, 'limited', '32 + 10 Plätze > 40');
  // Ein gewöhnliches mbox-put hat noch Platz (32 + 1 ≤ 40) – ältere Clients merken nichts.
  const e = small(s2.keys, one[0].c.keys);
  const put = await s2.request({ t: 'mbox-put', id: one[0].box.id, ...one[0].access, env: e.bytes.toString('base64') });
  assert.equal(put.status, 'stored');
});

test('Sammel-Ablage: Abholen in Teilen – der Blob zählt für fetchBytes; ein Gerät ohne fan nutzt den Node wie bisher', async (t) => {
  const { relay, port } = await start(t, { limits: { fetchBytes: 300 * 1024 } });
  const sender = await client(t, port);
  const [m] = await members(t, port, 1, sender);
  // Drei Ankündigungen mit Foto (je 200 KB) und eine gewöhnliche Ablage.
  const blobs = [0, 1, 2].map(() => crypto.randomBytes(200 * 1024));
  for (const blob of blobs) {
    const r = await sender.request({ t: 'mbox-fan', blob: blob.toString('base64'), items: [item(m, sender).entry] });
    assert.deepEqual(r.status, ['stored']);
  }
  const plain = small(sender.keys, m.c.keys);
  assert.equal((await sender.request({ t: 'mbox-put', id: m.box.id, ...m.access, env: plain.bytes.toString('base64') })).status, 'stored');
  const rounds = [];
  let after;
  for (;;) {
    const got = await m.c.requestAll({ t: 'mbox-fetch', ...after }, 'mbox-fetched');
    const list = got.filter((x) => x.t === 'mbox-item');
    rounds.push(list.map((x) => (x.blob ? 'blob' : 'env')));
    const done = got.at(-1);
    if (!done.more) break;
    after = { after: list.at(-1).id, afterAt: list.at(-1).at };
  }
  // Je Runde höchstens ~300 KB: ein Blob je Runde, der gewöhnliche Umschlag kommt mit dem letzten.
  assert.deepEqual(rounds, [['blob'], ['blob'], ['blob', 'env']]);
  assert.equal(relay.mailbox.items, 4);
});

test('Sammel-Ablage: nach einem Neustart bleiben Blob und Verweise; verwaiste Blobs fallen weg', async (t) => {
  const dir = tmpDir(t);
  const identity = KeyPair.generate();
  const first = await start(t, { dir, identity });
  const sender = await client(t, first.port);
  const group = await members(t, first.port, 2, sender);
  const blob = crypto.randomBytes(9000);
  const items = group.map((m) => item(m, sender));
  await sender.request({ t: 'mbox-fan', blob: blob.toString('base64'), items: items.map((i) => i.entry) });
  for (const m of group) m.c.close();
  sender.close();
  first.relay.close();
  const blobDir = path.join(dir, 'mailbox', 'blobs');
  fs.writeFileSync(path.join(blobDir, `${'aa'.repeat(16)}.blob`), 'verwaist');
  fs.writeFileSync(path.join(blobDir, `${'bb'.repeat(16)}.blob.tmp`), 'halb');

  const second = await start(t, { dir, identity });
  assert.equal(second.relay.mailbox.items, 2);
  assert.equal(second.relay.mailbox.blobs.size, 1);
  assert.equal([...second.relay.mailbox.blobs.values()][0].refs, 2);
  await wait(30);
  assert.equal(fs.readdirSync(blobDir).length, 1);
  const owner = await client(t, second.port, group[0].c.keys);
  await owner.request({ t: 'mbox-open', id: group[0].box.id, key: group[0].box.key });
  const got = await owner.requestAll({ t: 'mbox-fetch' }, 'mbox-fetched');
  assert.ok(Buffer.from(got[0].blob, 'base64').equals(blob));
  await owner.request({ t: 'mbox-ack', ids: [items[0].env.id] });
  assert.equal(second.relay.mailbox.blobs.size, 1);
  // Ablauf des letzten Eintrags: der Blob geht mit.
  const box = second.relay.mailbox.boxes.get(group[1].box.id);
  for (const it of box.items.values()) it.exp = 1;
  second.relay.mailbox.sweep();
  await wait(30);
  assert.equal(second.relay.mailbox.blobs.size, 0);
  assert.deepEqual(fs.readdirSync(blobDir), []);
  assert.equal(second.relay.mailbox.total, 0);
});

test('Sammel-Ablage an 255 Postfächer: eine Anfrage, ein Blob – statt 255 Ablagen mit je dem ganzen Foto', async (t) => {
  const { relay, port } = await start(t, { limits: { maxBoxes: 1000, boxesPerIpPerDay: 1000 } }); // alle von einer Adresse
  const sender = await client(t, port);
  // 255 Postfächer am Node – ohne 255 Verbindungen: eingerichtet von 255 Schlüsseln nacheinander, dann getrennt.
  const group = [];
  for (let i = 0; i < 255; i += 1) {
    const keys = KeyPair.generate();
    const c = await RelayClient.connect({ host: '127.0.0.1', port, identity: keys });
    const box = mailboxOf(c.relayKey);
    await c.request({ t: 'mbox-open', id: box.id, key: box.key });
    c.close();
    group.push({ c: { keys }, box, access: box.access(sender.keys.publicKey) });
  }
  const photo = crypto.randomBytes(250 * 1024);
  const entries = group.map((m) => item(m, sender).entry);
  const bytes = Buffer.byteLength(JSON.stringify({ t: 'mbox-fan', blob: photo.toString('base64'), items: entries }));
  assert.ok(bytes < 2 * 1024 * 1024, `eine Anfrage: ${bytes} Byte`);
  const reply = await sender.request({ t: 'mbox-fan', blob: photo.toString('base64'), items: entries });
  assert.equal(reply.status.filter((s) => s === 'stored').length, 255);
  assert.equal(relay.mailbox.blobs.size, 1);
  // Belegung am Node: ein Foto plus 255 kleine Umschläge (~0,5 KB) statt 255 × 250 KB.
  assert.ok(relay.mailbox.total < photo.length + 255 * 1024, `${relay.mailbox.total} Byte`);
});

test('Blob-ID wie in der App (gemeinsamer Vektor mit SharedContentTest.kt): SHA-256 des Blobs, gerechnet vom Node', async (t) => {
  // App: ChaCha20-Poly1305, Schlüssel 32 × 0x01, Nonce 0, AD „MeshUp-shared/1“, Inhalt „MeshUp-shared-vector“.
  const cipher = crypto.createCipheriv('chacha20-poly1305', Buffer.alloc(32, 1), Buffer.alloc(12), { authTagLength: 16 });
  cipher.setAAD(Buffer.from('MeshUp-shared/1'));
  const blob = Buffer.concat([cipher.update(Buffer.from('MeshUp-shared-vector')), cipher.final(), cipher.getAuthTag()]);
  assert.equal(blob.toString('hex'), '4c423eb9bb223bb16c9a1be8ca892d378aff007d7dc5e2d071beeabf1cf025177d8910bb');
  const { relay, port } = await start(t);
  const sender = await client(t, port);
  const [m] = await members(t, port, 1, sender);
  await sender.request({ t: 'mbox-fan', blob: blob.toString('base64'), items: [item(m, sender).entry] });
  assert.deepEqual([...relay.mailbox.blobs.keys()], ['136331057c609e3ef21db49e4a1d706e']);
});
