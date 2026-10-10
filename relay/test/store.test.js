'use strict';

/**
 * Ablage des Gateways (store.js): nur schreiben, was sich geändert hat, ohne Einrückung; Zustand in drei Dateien
 * (state.json, hot.json, links.json) samt Umzug aus dem alten Format und Zurückrollen.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { JsonFile, GatewayState, SeenStore } = require('../src/gateway/store');
const { Owner } = require('../src/gateway/owner');
const { Compat } = require('../src/gateway/compat');

let seq = 0;
function tmp(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-store-${process.pid}-${seq++}-`));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  return dir;
}

const read = (file) => JSON.parse(fs.readFileSync(file, 'utf8'));
/** Änderungszeit setzen (Sekunden seit 1970) – um zu zeigen, welche Datei „neuer“ ist. */
const age = (file, s) => fs.utimesSync(file, s, s);

test('JsonFile: schreibt nur Geändertes, ohne Einrückung; touch geht mit dem nächsten Schreiben mit', (t) => {
  const dir = tmp(t);
  const file = path.join(dir, 'x.json');
  const j = new JsonFile(file, { a: 1 });
  j.flush();
  assert.ok(!fs.existsSync(file), 'unverändert: nichts geschrieben');
  j.data.a = 2;
  j.saveNow();
  assert.equal(fs.readFileSync(file, 'utf8'), '{"a":2}');
  fs.rmSync(file);
  j.flush();
  assert.ok(!fs.existsSync(file), 'nach dem Schreiben wieder sauber');
  j.data.b = 3;
  j.touch();
  assert.ok(!j.timer, 'touch plant kein Schreiben');
  j.flush();
  assert.deepEqual(read(file), { a: 2, b: 3 });
});

test('GatewayState: seq nur in links.json, heißer Zustand nur in hot.json, Spiegel nur bei Änderung', (t) => {
  const dir = tmp(t);
  const st = new GatewayState(dir);
  Object.assign(st.data, { chats: { c1: { chatId: 'c1' } }, outbox: {}, held: {}, polls: {}, compat: {}, bridges: { main: { link: { instance: 'i1', lastSeq: 0 } } } });
  st.saveNow();
  const mirror = fs.readFileSync(path.join(dir, 'state.json'), 'utf8');
  assert.ok(!mirror.includes('\n'), 'ohne Einrückung');
  const mirrorAt = fs.statSync(path.join(dir, 'state.json')).mtimeMs;
  // Bestätigung an die Bridge: nur links.json.
  st.data.bridges.main.link = { instance: 'i1', lastSeq: 42 };
  st.saveLinks();
  assert.deepEqual(read(path.join(dir, 'links.json')), { bridges: { main: { instance: 'i1', lastSeq: 42 } } });
  // Offene Sendung: nur hot.json.
  st.data.outbox.t1 = { chatId: 'c1' };
  st.save('hot');
  st.flush();
  assert.deepEqual(read(path.join(dir, 'hot.json')).outbox, { t1: { chatId: 'c1' } });
  assert.equal(fs.readFileSync(path.join(dir, 'state.json'), 'utf8'), mirror, 'state.json unverändert');
  assert.equal(fs.statSync(path.join(dir, 'state.json')).mtimeMs, mirrorAt);
  // Nichts geändert: flush schreibt nichts.
  fs.rmSync(path.join(dir, 'hot.json'));
  st.flush();
  assert.ok(!fs.existsSync(path.join(dir, 'hot.json')));
  // Ändert eine bestätigte Nachricht den Spiegel, ist er vor der Bestätigung gespeichert (wie früher).
  st.data.chats.c2 = { chatId: 'c2' };
  st.save('mirror');
  st.data.bridges.main.link = { instance: 'i1', lastSeq: 43 };
  st.saveLinks();
  assert.ok(read(path.join(dir, 'state.json')).chats.c2, 'Spiegel vor dem ack geschrieben');
  assert.ok(!st.timer);
  // Beim Beenden bekommt state.json die letzte seq (und den heißen Zustand) mit – fürs Zurückrollen.
  st.data.bridges.main.link = { instance: 'i1', lastSeq: 44 };
  st.saveLinks();
  st.close();
  const full = read(path.join(dir, 'state.json'));
  assert.equal(full.bridges.main.link.lastSeq, 44);
  assert.deepEqual(full.outbox, { t1: { chatId: 'c1' } });
  // Neu laden: alles da.
  const again = new GatewayState(dir);
  assert.equal(again.data.bridges.main.link.lastSeq, 44);
  assert.deepEqual(again.data.outbox, { t1: { chatId: 'c1' } });
});

test('GatewayState: Umzug aus dem alten Format und Zurückrollen – die neuere Datei gilt, bei gleicher Instanz die höhere seq', (t) => {
  const dir = tmp(t);
  const stateFile = path.join(dir, 'state.json');
  // Altes Format (eine Datei, eingerückt): wird unverändert gelesen.
  fs.writeFileSync(stateFile, JSON.stringify({ chats: { c1: {} }, outbox: { alt: { chatId: 'c1' } }, bridges: { main: { link: { instance: 'i1', lastSeq: 10 } } } }, null, 1));
  let st = new GatewayState(dir);
  assert.deepEqual(st.data.outbox, { alt: { chatId: 'c1' } });
  assert.equal(st.data.bridges.main.link.lastSeq, 10);
  // Neues Gateway läuft: seq 20, Sendung „neu“.
  st.data.bridges.main.link = { instance: 'i1', lastSeq: 20 };
  st.saveLinks();
  st.data.outbox = { neu: { chatId: 'c1' } };
  st.save('hot');
  st.flush();
  age(stateFile, 1000);
  age(path.join(dir, 'hot.json'), 2000);
  age(path.join(dir, 'links.json'), 2000);
  st = new GatewayState(dir);
  assert.deepEqual(st.data.outbox, { neu: { chatId: 'c1' } }, 'hot.json ist neuer');
  assert.equal(st.data.bridges.main.link.lastSeq, 20);
  // Zurückgerollt: ein älteres Gateway schrieb danach nur state.json (seq 30, andere Sendung).
  fs.writeFileSync(stateFile, JSON.stringify({ chats: { c1: {} }, outbox: { zurueck: { chatId: 'c1' } }, bridges: { main: { link: { instance: 'i1', lastSeq: 30 } } } }));
  age(stateFile, 3000);
  st = new GatewayState(dir);
  assert.deepEqual(st.data.outbox, { zurueck: { chatId: 'c1' } }, 'state.json ist neuer: dessen Sendungen');
  assert.equal(st.data.bridges.main.link.lastSeq, 30, 'gleiche Instanz: die höhere seq');
  // Gleiche Instanz, links.json älter, aber höher: trotzdem die höhere seq (beide schon verarbeitet).
  fs.writeFileSync(path.join(dir, 'links.json'), JSON.stringify({ bridges: { main: { instance: 'i1', lastSeq: 50 } } }));
  age(path.join(dir, 'links.json'), 500);
  assert.equal(new GatewayState(dir).data.bridges.main.link.lastSeq, 50);
  // Andere Instanz: die Datei, die zuletzt geschrieben wurde.
  fs.writeFileSync(path.join(dir, 'links.json'), JSON.stringify({ bridges: { main: { instance: 'i2', lastSeq: 5 } } }));
  age(path.join(dir, 'links.json'), 500);
  assert.deepEqual(new GatewayState(dir).data.bridges.main.link, { instance: 'i1', lastSeq: 30 });
  age(path.join(dir, 'links.json'), 4000);
  assert.deepEqual(new GatewayState(dir).data.bridges.main.link, { instance: 'i2', lastSeq: 5 });
  // Spiegel verloren (kaputt): links.json gilt nicht – sonst bliebe der Spiegel ohne Schnappschuss leer.
  fs.writeFileSync(stateFile, '{kaputt');
  st = new GatewayState(dir);
  assert.equal(st.data.bridges, undefined);
  assert.deepEqual(st.data.outbox, { neu: { chatId: 'c1' } }, 'Sendungen aus hot.json überleben');
});

test('seen.json und owners.json: gebündelt statt je Umschlag', (t) => {
  const dir = tmp(t);
  let now = 1_000_000;
  const seen = new SeenStore(path.join(dir, 'seen.json'), () => now);
  assert.ok(seen.json.delayMs >= 1000);
  seen.add('a'.repeat(32), Buffer.alloc(32, 1), now + 1000);
  seen.add('b'.repeat(32), Buffer.alloc(32, 2), now + 1000);
  assert.ok(!fs.existsSync(path.join(dir, 'seen.json')), 'noch nicht geschrieben');
  seen.json.flush();
  assert.equal(Object.keys(read(path.join(dir, 'seen.json'))).length, 2);
  // „Zuletzt da“: im Speicher genau, in der Datei grob.
  const account = 'c'.repeat(64);
  const owner = new Owner(path.join(dir, 'owners.json'), { now: () => now });
  owner.bind(account);
  owner.json.flush();
  owner.seen(account);
  assert.ok(owner.json.timer, 'erstes Mal: wird geschrieben');
  owner.json.flush();
  now += 60 * 1000;
  owner.seen(account);
  assert.equal(owner.info(account).lastSeen, now);
  assert.ok(!owner.json.timer, 'gleich danach: kein eigenes Schreiben');
  owner.json.flush();
  assert.equal(read(path.join(dir, 'owners.json')).devices[account].lastSeen, now, 'geht beim nächsten Schreiben mit');
  now += 11 * 60 * 1000;
  owner.seen(account);
  assert.ok(owner.json.timer, 'nach zehn Minuten wieder');
  owner.json.flush();
});

test('Kompatibilitätsmodus: Aufräumen speichert nur, wenn sich etwas änderte', () => {
  let saves = 0;
  const gw = { now: () => Date.now(), state: { data: { outbox: {} }, save: () => saves++ } };
  const compat = new Compat(gw, {});
  compat.sweep();
  assert.equal(saves, 0);
  compat.data.byEvent.$weg = 'txn-unbekannt';
  compat.sweep();
  assert.equal(saves, 1);
  assert.deepEqual(compat.data.byEvent, {});
});
