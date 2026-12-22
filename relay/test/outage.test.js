'use strict';

/**
 * Störungen und Grenzen: volle Platte, unlesbare Dateien und ein Rechner, der alles für sich beansprucht. Nichts davon darf
 * Daten kosten (Mandanten, Warteschlangen, Postfächer, der Schlüssel des Nodes), den Prozess beenden oder andere aussperren.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawnSync } = require('node:child_process');
const { KeyPair } = require('../src/noise');
const { Relay } = require('../src/relay');
const { RelayClient } = require('../src/client');
const { WakeProxy } = require('../src/wake');
const { mailboxToken } = require('../src/mailbox');
const envelope = require('../src/mesh/envelope');
const { JsonFile, GatewayState, readJson } = require('../src/gateway/store');
const { BridgeLink } = require('../src/gateway/bridgelink');
const { TenantManager } = require('../src/gateway/tenants');
const { EnvelopeQueue } = require('../src/gateway/queue');
const { Gateway } = require('../src/gateway/gateway');

const wait = (ms) => new Promise((r) => setTimeout(r, ms));

function tmp(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-outage-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  return dir;
}

/** Schreiben auf file scheitert (rename auf einen Ordner geht nicht) – steht für „Platte voll“. */
function block(file) {
  fs.rmSync(file, { force: true });
  fs.mkdirSync(file);
  return () => fs.rmdirSync(file);
}

async function node(t, options = {}) {
  const relay = new Relay({ identity: KeyPair.generate(), name: 'outage-node', ...options });
  const port = await relay.listen(0, '127.0.0.1');
  t.after(() => relay.close());
  const client = async (identity = KeyPair.generate()) => {
    const c = await RelayClient.connect({ host: '127.0.0.1', port, identity });
    t.after(() => c.close());
    return Object.assign(c, { keys: identity });
  };
  return { relay, port, client };
}

function boxOf() {
  const key = crypto.randomBytes(32);
  const label = crypto.randomBytes(16);
  return { id: crypto.randomBytes(16).toString('hex'), key: key.toString('hex'), access: { label: label.toString('hex'), token: mailboxToken(key, label).toString('hex') } };
}

const sealed = (from, to) => envelope.seal(from, to.publicKey, crypto.randomBytes(200), Date.now()).envelope.encode().toString('base64');

test('Schreiben scheitert: kein Absturz, die Änderung steht weiter an und wird nachgeholt', (t) => {
  t.mock.method(console, 'error', () => {});
  const dir = tmp(t);
  const file = path.join(dir, 'x.json');
  const json = new JsonFile(file, {});
  const free = block(file);
  json.data.a = 1;
  json.saveNow();
  assert.equal(json.dirty, true);
  assert.ok(json.timer, 'neuer Versuch geplant');
  free();
  json.flush();
  assert.equal(json.dirty, false);
  assert.deepEqual(readJson(file, null), { a: 1 });
  assert.deepEqual(fs.readdirSync(dir), ['x.json'], 'keine temporäre Datei übrig');

  const state = new GatewayState(dir);
  state.data.bridges = { main: { link: { instance: 'i', lastSeq: 7 } } };
  const freeState = block(state.file);
  state.save();
  assert.equal(state.saveLinks(), false, 'Spiegel nicht gespeichert – nicht bestätigen');
  freeState();
  const freeLinks = block(state.linksFile);
  assert.equal(state.saveLinks(), false);
  freeLinks();
  assert.equal(state.saveLinks(), true);
  assert.equal(readJson(state.linksFile, null).bridges.main.lastSeq, 7);
});

test('Bridge-Link: ohne gespeicherten Stand keine Bestätigung', (t) => {
  let ok = false;
  const sent = [];
  const link = new BridgeLink({ socketPath: '/nirgends', state: { instance: 'i', lastSeq: 5 }, saveState: () => ok, onDurable: () => {} });
  t.after(() => clearTimeout(link.ackTimer));
  link.sendRaw = (m) => sent.push(m);
  link.stopped = false;
  link.state.lastSeq = 6;
  link.flushAck();
  assert.deepEqual(sent, []);
  assert.ok(link.ackTimer, 'neuer Versuch geplant');
  ok = true;
  link.flushAck();
  assert.deepEqual(sent, [{ t: 'ack', b: { upTo: 6 } }]);
});

test('readJson: Lesefehler ist ein Fehler, Kaputtes geht zur Seite – mit strict bleibt es liegen', (t) => {
  const dir = tmp(t);
  fs.mkdirSync(path.join(dir, 'ordner.json'));
  assert.throws(() => readJson(path.join(dir, 'ordner.json'), {}), /nicht lesbar/);
  const file = path.join(dir, 'k.json');
  fs.writeFileSync(file, '{"a":');
  assert.throws(() => readJson(file, {}, { strict: true }), /beschädigt/);
  assert.equal(fs.readFileSync(file, 'utf8'), '{"a":');
  assert.deepEqual(readJson(file, { neu: 1 }), { neu: 1 });
  assert.ok(fs.readdirSync(dir).some((f) => f.startsWith('k.json.kaputt-')));
});

test('Mandanten: beschädigte tenants.json beendet den Start; fehlt sie, löscht der Abgleich niemanden, dessen Daten noch da sind', async (t) => {
  const dir = tmp(t);
  const file = path.join(dir, 'tenants.json');
  const make = () => new TenantManager({ dataDir: dir, owner: { bridges: new Map() }, log: (m) => logs.push(m) });
  const logs = [];
  fs.writeFileSync(file, '');
  assert.throws(make, /tenants\.json/);
  assert.equal(fs.readFileSync(file, 'utf8'), '', 'unberührt');
  fs.rmSync(file);

  const tm = make();
  const [known, stranger] = ['a', 'b'].map((c) => c.repeat(32));
  fs.mkdirSync(tm.dirOf(known), { recursive: true });
  const deleted = [];
  const link = { tenants: true, tenantList: async () => ({ tenants: [{ id: known }, { id: stranger }] }), tenantDelete: async (id) => deleted.push(id) };
  await tm.reconcile({ name: 'main', link });
  assert.deepEqual(deleted, [stranger]);
  assert.ok(logs.some((l) => /tenants\.json aus einer Sicherung/.test(l)));
});

test('Warteschlange: ohne devices.json bleiben die Umschläge liegen und sind nach dem nächsten Einreihen wieder da', (t) => {
  const dir = tmp(t);
  const secret = crypto.randomBytes(32);
  const device = 'cd'.repeat(32);
  const meta = { expiresAt: Date.now() + 60000, ackHash: '00', wake: true };
  const open = () => new EnvelopeQueue({ dir, secret });
  open().add(device, '01'.repeat(16), Buffer.alloc(200, 1), meta);
  fs.rmSync(path.join(dir, 'devices.json'));
  const q = open();
  assert.equal(q.count(device), 0);
  q.add(device, '02'.repeat(16), Buffer.alloc(200, 2), meta);
  assert.deepEqual(open().list(device).map((e) => e.id).sort(), ['01'.repeat(16), '02'.repeat(16)]);
  // Uralte ohne Gerät fallen weg.
  fs.rmSync(path.join(dir, 'devices.json'));
  const old = path.join(dir, device.slice(0, 16), `${'01'.repeat(16)}.q`);
  fs.utimesSync(old, new Date(0), new Date(0));
  open();
  assert.equal(fs.existsSync(old), false);
  assert.equal(fs.existsSync(path.join(dir, device.slice(0, 16), `${'02'.repeat(16)}.q`)), true);
});

test('Schlüssel des Nodes: eine beschädigte identity.json wird nicht durch einen neuen ersetzt', (t) => {
  const dir = tmp(t);
  const file = path.join(dir, 'identity.json');
  fs.writeFileSync(file, '{"key":');
  const r = spawnSync(process.execPath, [path.join(__dirname, '../src/index.js'), '--data', dir, '--port', '0', '--host', '127.0.0.1'], { timeout: 5000, encoding: 'utf8' });
  assert.equal(r.status, 1, r.stderr);
  assert.match(r.stderr, /identity\.json unlesbar/);
  assert.equal(fs.readFileSync(file, 'utf8'), '{"key":');
});

test('Verlauf: ein zu großes Ereignis verliert seine Bilder, notfalls fällt es allein weg – nicht der ganze Block', async () => {
  const sent = [];
  const big = Buffer.alloc(envelope.MAX_SIZE);
  const gw = {
    log() {},
    noteSync() {},
    inviteSource: () => null,
    prepareMedia: async () => null,
    emojiImages: async () => null,
    // e1: mit Emoji-Bildern zu groß; e2: immer zu groß.
    netEventPayload: (ev, prepared, preview, conn, emoji) => ({ eventId: ev.eventId, inner: ev.eventId === 'e2' || (ev.eventId === 'e1' && emoji) ? big : Buffer.alloc(10) }),
    deliver: (d) => sent.push(d.forNet),
  };
  const events = ['e0', 'e1', 'e2', 'e3'].map((eventId) => ({ eventId, inner: { type: 'msg' } }));
  await Gateway.prototype.onBackfill.call(gw, null, { chatId: '!c', events, more: false }, events.map(() => ({ emoji: Promise.resolve(new Map([['x', big]])) })));
  assert.deepEqual(sent.flatMap((p) => p.events.map((e) => e.eventId)), ['e0', 'e1', 'e3']);
  assert.equal(sent.at(-1).more, false);
});

test('Node: Verbindungen und beobachtete Schlüssel je Adresse begrenzt, --exempt-addresses ausgenommen', async (t) => {
  const limits = { clientsPerIp: 2, watchPerIp: 5 };
  const { relay, client } = await node(t, { limits });
  const a = await client();
  const b = await client();
  await assert.rejects(client());
  const keys = Array.from({ length: 4 }, () => crypto.randomBytes(32).toString('hex'));
  a.send({ t: 'watch', keys });
  b.send({ t: 'watch', keys });
  await wait(100);
  assert.equal(relay.watched, 5);
  a.close();
  await wait(100);
  assert.equal(relay.watched, 1);
  await client();
  b.close();
  await wait(100);
  assert.equal(relay.watched, 0);
  assert.equal(relay.byIp.get('127.0.0.1').clients, 1);

  const free = await node(t, { limits, exemptAddresses: ['127.0.0.1'] });
  for (let i = 0; i < 4; i += 1) await free.client();
});

test('Weckrufe: das Postfach hat einen eigenen Topf; viele Schlüssel von einer Adresse wecken nicht beliebig oft', async () => {
  const w = new WakeProxy({ hosts: ['push.example'], fetch: async () => ({ status: 200, headers: new Map() }), limits: { perAddress: 2, total: 3 } });
  const wake = (n, address, internal = false) => w.wake(`https://push.example/${n}`, { client: `c${n}`, address, internal }).then((r) => r.status);
  assert.deepEqual([await wake(1, 'x'), await wake(2, 'x'), await wake(3, 'x')], ['sent', 'sent', 'limited']);
  assert.deepEqual([await wake(4, 'y'), await wake(5, 'y')], ['sent', 'limited'], 'insgesamt');
  assert.equal(await wake(6, 'mailbox', true), 'sent');
});

test('Postfach: abgelehnter Weckruf zählt nicht und wird nach der Wartezeit nachgeholt', async (t) => {
  let now = Date.now();
  let limited = true;
  const calls = [];
  const waker = { enabled: true, info: () => ({ hosts: [] }), check: () => ({}), wake: async () => (calls.push(now), limited ? { status: 'limited', retryAfter: 60 } : { status: 'sent' }) };
  const { relay, client } = await node(t, { now: () => now, waker, mailbox: {} });
  const owner = await client();
  const sender = await client();
  const box = boxOf();
  await owner.request({ t: 'mbox-open', id: box.id, key: box.key, push: 'https://push.example/x' });
  owner.close();
  await wait(50);
  await sender.request({ t: 'mbox-put', id: box.id, ...box.access, env: sealed(sender.keys, owner.keys) });
  await wait(20);
  assert.equal(calls.length, 1);
  limited = false;
  relay.mailbox.sweep();
  assert.equal(calls.length, 1, 'erst nach der Wartezeit');
  now += 61000;
  relay.mailbox.sweep();
  await wait(20);
  assert.equal(calls.length, 2);
  assert.equal(relay.mailbox.boxes.get(box.id).wake.count, 1);
  assert.equal(relay.mailbox.counts.woken, 1);
});

test('Postfach: neue Postfächer je Adresse begrenzt, Ordner bei Bedarf neu angelegt, eine Abholung je Verbindung', async (t) => {
  const dir = tmp(t);
  const { relay, client } = await node(t, { mailbox: { dir, limits: { boxesPerIpPerDay: 1 } } });
  const owner = await client();
  const other = await client();
  const box = boxOf();
  const open = { t: 'mbox-open', id: box.id, key: box.key };
  assert.equal((await owner.request(open)).ok, true);
  assert.equal((await owner.request(open)).ok, true, 'Erneuern zählt nicht');
  const second = boxOf();
  const refused = await other.request({ t: 'mbox-open', id: second.id, key: second.key });
  assert.deepEqual([refused.ok, refused.error], [false, 'limited']);

  fs.rmSync(path.join(dir, box.id), { recursive: true });
  assert.equal((await other.request({ t: 'mbox-put', id: box.id, ...box.access, env: sealed(other.keys, owner.keys) })).status, 'stored');

  // Die erste Abholung hängt (nie ganz an das Netz übergeben): Die zweite heißt „busy“, nach der Frist wird getrennt.
  relay.mailbox.limits.fetchStallMs = 200;
  const sent = [];
  let closed = 0;
  const stuck = { key: owner.keys.publicKey.toString('hex'), address: 'x', send: (m) => sent.push(m), close: () => (closed++, relay.mailbox.disconnect(stuck)) };
  await relay.mailbox.fetch(stuck, {}, 1);
  assert.ok(relay.mailbox.inFlight > 0);
  await relay.mailbox.fetch(stuck, {}, 2);
  assert.equal(sent.at(-1).busy, true);
  await wait(300);
  assert.equal(closed, 1);
  assert.equal(relay.mailbox.inFlight, 0);
  assert.equal(relay.mailbox.inFlightByIp.size, 0);
});
