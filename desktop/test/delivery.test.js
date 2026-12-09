'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const D = require('../src/renderer/delivery');

/** Die echten Texte der Oberfläche (i18n.js) in einer Sprache – i18n.js läuft sonst nur im Fenster. */
function i18n(language) {
  const window = {};
  const context = { navigator: { language }, document: { documentElement: {} }, window, Intl };
  vm.runInNewContext(fs.readFileSync(path.join(__dirname, '../src/renderer/i18n.js'), 'utf8'), context);
  return window.MeshI18n.t;
}

const de = i18n('de-DE');
const en = i18n('en-US');
const MIN = 60000;
const HOUR = 60 * MIN;
const DAY = 24 * HOUR;

test('Gründe aus der App (PendingReason.key) auf Deutsch', () => {
  const now = 100 * DAY;
  const r = (p) => D.reasonText(p, 'Ben', now, de);
  assert.equal(r({ reason: 'connected', via: 'wifi' }), 'Verbunden über WLAN – wird gerade zugestellt');
  assert.equal(r({ reason: 'connected', via: 'bluetooth' }), 'Verbunden über Bluetooth – wird gerade zugestellt');
  assert.equal(r({ reason: 'connected', via: 'node' }), 'Verbunden über Mesh-Node – wird gerade zugestellt');
  assert.equal(r({ reason: 'woken', at: now - 3 * MIN - 5000 }), 'Ben wurde vor 3 Min. per Push geweckt – kommt an, sobald sich das Handy meldet');
  assert.equal(r({ reason: 'woken', at: now - 20000 }), 'Ben wurde gerade eben per Push geweckt – kommt an, sobald sich das Handy meldet');
  assert.equal(r({ reason: 'waking' }), 'Ben wird per Push geweckt – kommt an, sobald sich das Handy meldet');
  assert.equal(r({ reason: 'notWakeable' }), 'Ben ist nicht per Push weckbar – kommt an, sobald Ben MeshUp öffnet oder ein anderes Gerät sie mitbringt');
  assert.equal(r({ reason: 'noInternet' }), 'Kein Internet – wartet auf ein Gerät in der Nähe');
  assert.equal(r({ reason: 'nodesOff' }), 'Mesh-Nodes ausgeschaltet – wartet auf ein Gerät in der Nähe');
  assert.equal(r({ reason: 'nodeUnreachable' }), 'Mesh-Node nicht erreichbar – wartet auf ein Gerät in der Nähe');
  assert.equal(r({ reason: 'nodeConnecting' }), 'Verbindet sich mit dem Mesh-Node – bis dahin nur über Geräte in der Nähe');
  assert.equal(r({ reason: 'expired' }), 'Abgelaufen – nicht angekommen. Du kannst sie erneut senden.');
});

test('… auf Englisch, unbekannte Gründe mit dem Text des Handys', () => {
  const now = 100 * DAY;
  assert.equal(D.reasonText({ reason: 'woken', at: now - 2 * HOUR }, 'Ben', now, en), 'Ben was woken by push 2 h ago – arrives as soon as the phone responds');
  assert.equal(D.reasonText({ reason: 'notWakeable' }, 'Ben', now, en), "Ben can't be woken by push – arrives as soon as Ben opens MeshUp or another device brings it along");
  // Ein neueres Handy kennt einen Grund, den dieser Computer nicht kennt: dessen Text.
  assert.equal(D.reasonText({ reason: 'zukunft', text: 'Text vom Handy' }, 'Ben', now, de), 'Text vom Handy');
  // Ältere Handys schicken keinen Grund: null – die Oberfläche bleibt beim bisherigen Text.
  assert.equal(D.reasonText(undefined, 'Ben', now, de), null);
  // Alle Gründe der App sind übersetzt (sonst stünde der Schlüssel da).
  for (const key of ['connected', 'woken', 'waking', 'nodeConnecting', 'notWakeable', 'nodeUnreachable', 'nodesOff', 'noInternet', 'expired']) {
    assert.ok(Object.hasOwn(D.REASONS, key), key);
    for (const t of [de, en]) assert.ok(!t(D.REASONS[key], { name: 'X', via: 'Y', ago: 'Z' }).startsWith('reason_'), key);
  }
});

test('Zeitangaben: vergangen abgerundet, verbleibend aufgerundet', () => {
  assert.deepEqual(D.elapsed(59999), { unit: 'now', n: 0 });
  assert.deepEqual(D.elapsed(MIN), { unit: 'minutes', n: 1 });
  assert.deepEqual(D.elapsed(DAY - 1), { unit: 'hours', n: 23 });
  assert.deepEqual(D.elapsed(14 * DAY - 1), { unit: 'days', n: 13 });
  assert.deepEqual(D.remaining(14 * DAY - 5 * MIN), { unit: 'days', n: 14 });
  assert.deepEqual(D.remaining(23 * HOUR), { unit: 'hours', n: 23 });
  assert.deepEqual(D.remaining(DAY - 1), { unit: 'days', n: 1 });
  assert.deepEqual(D.remaining(59 * MIN + 30000), { unit: 'hours', n: 1 });
  assert.deepEqual(D.remaining(0), { unit: 'minutes', n: 1 });
  assert.equal(D.ago(3 * DAY, de), 'vor 3 Tagen');
  assert.equal(D.ago(DAY, en), '1 day ago');
  assert.equal(D.since(5 * MIN, de), 'seit 5 Min.');
  assert.equal(D.since(1000, de), 'gerade gesendet');
  assert.equal(D.expiresIn(14 * DAY - MIN, de), 'läuft in 14 Tagen ab');
  assert.equal(D.expiresIn(-1, de), null);
});

test('Zweite Zeile: seit wann, mitgegeben, Ablauf', () => {
  const now = 50 * DAY;
  const p = { reason: 'notWakeable', since: now - 5 * MIN, expires: now + 14 * DAY - 5 * MIN, handedOn: false };
  assert.equal(D.detailsText(p, now, de), 'seit 5 Min. · läuft in 14 Tagen ab');
  assert.equal(D.detailsText({ ...p, handedOn: true }, now, de), 'seit 5 Min. · an andere Geräte mitgegeben · läuft in 14 Tagen ab');
  assert.equal(D.detailsText({ ...p, handedOn: true }, now, en), 'for 5 min · handed to other devices · expires in 14 days');
  assert.equal(D.detailsText({ reason: 'expired', since: null, expires: null }, now, de), '');
  assert.equal(D.detailsText(undefined, now, de), '');
});

test('Zustellweg mit Symbol', () => {
  assert.equal(D.routeText({ via: 'wifi' }, de), 'über WLAN');
  assert.equal(D.routeText({ via: 'bluetooth' }, de), 'über Bluetooth');
  assert.equal(D.routeText({ via: 'node' }, de), 'über Mesh-Node (Internet)');
  assert.equal(D.routeText({ via: 'address' }, de), 'über feste Adresse');
  assert.equal(D.routeText({ via: 'relayed' }, de), 'über andere Geräte weitergereicht');
  assert.equal(D.routeText({ via: 'relayed', stations: 1 }, de), 'über andere Geräte weitergereicht (1 Station)');
  assert.equal(D.routeText({ via: 'relayed', stations: 2, last: 'bluetooth' }, de), 'über andere Geräte weitergereicht (2 Stationen), zuletzt über Bluetooth');
  assert.equal(D.routeText({ via: 'relayed', stations: 3, last: 'node' }, en), 'passed on via other devices (3 stops), last via mesh node (internet)');
  assert.equal(D.routeText({ via: 'zukunft', text: 'vom Handy' }, de), 'vom Handy');
  assert.equal(D.routeText(null, de), null, 'ältere Handys: nichts');
  assert.deepEqual(['wifi', 'bluetooth', 'node', 'address', 'relayed'].map((via) => D.routeIcon({ via })), ['wifi', 'bluetooth', 'cloud', 'lan', 'devices']);
  assert.equal(D.routeIcon({ via: 'zukunft' }), null);
});

test('Netz-Chats: Hinweise, was das Netz nicht meldet (NetReceipts.Hint der App)', () => {
  // Dieselben Schlüssel wie networks.NetReceipts.Hint.key in der App (NetReceiptsTest.hintKeysAreStableForTheComputer).
  assert.deepEqual(Object.keys(D.NET_HINTS), ['nothingYet', 'nobodyRead', 'noGroupDelivery', 'noPlayed', 'readReceiptsOff', 'oldPhone']);
  const hint = (key) => D.netHintText({ key, text: 'vom Handy' }, 'WhatsApp', de);
  assert.equal(hint('nothingYet'), 'WhatsApp hat noch keine Zustellung gemeldet.');
  assert.equal(hint('nobodyRead'), 'WhatsApp hat noch keine Lesebestätigung gemeldet.');
  assert.equal(hint('noGroupDelivery'), 'WhatsApp meldet in Gruppen nur, wer gelesen hat – nicht, an wen zugestellt wurde.');
  assert.equal(hint('noPlayed'), 'Ob und wann die Sprachnachricht abgespielt wurde, gibt die Bridge aus WhatsApp nicht weiter.');
  assert.equal(hint('readReceiptsOff'), 'Deine Lesebestätigungen sind aus – dann siehst du auch keine von anderen.');
  assert.equal(hint('oldPhone'), 'Genaueres zu Chats über WhatsApp zeigt erst ein neueres MeshUp auf dem Handy.');
  assert.equal(D.netHintText({ key: 'noGroupDelivery' }, 'WhatsApp', en), 'In groups, WhatsApp only reports who read a message – not who received it.');
  // Neueres Handy mit unbekanntem Hinweis: dessen Text.
  assert.equal(hint('zukunft'), 'vom Handy');
  assert.equal(D.netHintText(null, 'WhatsApp', de), '');
});

test('Netz-Einzelchat: nur, was gemeldet wurde – sonst „Gesendet“ allein', () => {
  const time = (at) => (at ? `t${at}` : '–');
  const rows = (net) => D.netDirectRows(net, time, de).map((r) => `${r.kind}:${r.label}=${r.value}`);
  assert.deepEqual(rows({ sent: 1 }), ['sent:Gesendet=t1']);
  assert.deepEqual(rows({ sent: 1, delivered: 2 }), ['read:Gelesen=–', 'delivered:Zugestellt=t2', 'sent:Gesendet=t1']);
  assert.deepEqual(rows({ sent: 1, delivered: 2, read: 3 }), ['read:Gelesen=t3', 'delivered:Zugestellt=t2', 'sent:Gesendet=t1']);
  // Blau aus der Zeit vor dem Update: ohne Zeitpunkt, nicht „–“.
  assert.deepEqual(rows({ sent: 1, readUnknown: true, deliveredUnknown: true }), ['read:Gelesen=Zeitpunkt nicht bekannt', 'delivered:Zugestellt=Zeitpunkt nicht bekannt', 'sent:Gesendet=t1']);
  // Abgespielt nur, wenn ein Netz es meldet.
  assert.equal(rows({ sent: 1, delivered: 2, read: 3, played: 4 })[0], 'played:Abgespielt=t4');
});

test('Netz-Chat mit älterem Handy (ohne „net“): Stand laut Häkchen und Hinweis aufs Update', () => {
  const chat = { network: 'whatsapp', netLabel: 'WhatsApp', group: false };
  assert.deepEqual(D.netLegacy({ status: 3, time: 42 }, chat), { network: 'whatsapp', label: 'WhatsApp', state: 'sent', error: null, sent: 42, hints: [{ key: 'oldPhone' }] });
  assert.equal(D.netLegacy({ status: 0, time: 42 }, chat).state, 'sending');
  assert.equal(D.netLegacy({ status: 0, time: 42 }, chat).sent, null);
  assert.equal(D.netLegacy({ status: 4, time: 42 }, chat).state, 'failed');
  assert.equal(D.netLegacy({ status: 1, time: 42 }, { network: 'signal' }).label, 'signal');
});

test('stillPending: eben geschriebene Nachricht bleibt, bis das Handy sie in der Liste hat', () => {
  const now = 1_000_000_000_000;
  const p = { id: 'pending-1', outgoing: true, text: 'Hallo', time: now - 2000 };
  const older = { id: 'm1', outgoing: false, text: 'Na?', time: now - 60 * MIN };
  // Liste vom Handy, bevor es die Nachricht gespeichert hat (etwa wegen einer Lesebestätigung): bleibt stehen.
  assert.deepEqual(D.stillPending([older, p], [older], now), [p]);
  // Mit der Nachricht vom Handy (seine Uhr eine halbe Minute nach): übernommen.
  assert.deepEqual(D.stillPending([older, p], [older, { id: 'm2', outgoing: true, text: 'Hallo', time: now - 30000 }], now), []);
  // Fremde Nachricht mit demselben Text übernimmt nicht.
  assert.deepEqual(D.stillPending([p], [{ id: 'm3', outgoing: false, text: 'Hallo', time: now }], now), [p]);
  // Nach dem Zeitfenster fällt sie weg (das Handy hat sie nie gemeldet).
  assert.deepEqual(D.stillPending([p], [], now + D.PENDING_WINDOW), []);
});

test('stillPending: zweimal dasselbe – eine ältere eigene Nachricht übernimmt nicht, jede nur eine', () => {
  const now = 1_000_000_000_000;
  const a = { id: 'pending-1', outgoing: true, text: 'ok', time: now - 3000 };
  const b = { id: 'pending-2', outgoing: true, text: 'ok', time: now - 1000 };
  const earlier = { id: 'm0', outgoing: true, text: 'ok', time: now - 4 * MIN };
  assert.deepEqual(D.stillPending([a, b], [earlier], now), [a, b]);
  assert.deepEqual(D.stillPending([a, b], [earlier, { id: 'm1', outgoing: true, text: 'ok', time: now - 2500 }], now), [b]);
  // Gespeicherte Nachrichten (keine wartenden) gibt es hier nie zurück.
  assert.deepEqual(D.stillPending([earlier], [], now), []);
});

test('Sprachnachricht nicht gesendet: bleibt liegen (je Chat der Reihe nach, begrenzt) bis „Erneut senden“ bzw. „Löschen“', () => {
  const a = { chat: 'c', durationMs: 1000 };
  const b = { chat: 'c', durationMs: 2000 };
  let list = D.keepFailed(undefined, a);
  list = D.keepFailed(list, b);
  assert.deepEqual(list, [a, b]);
  assert.deepEqual(D.takeFailed(list), { first: a, rest: [b] }, 'die älteste zuerst');
  assert.deepEqual(D.takeFailed([b]), { first: b, rest: [] });
  assert.deepEqual(D.takeFailed(undefined), { first: null, rest: [] });
  // Jede hält ihre Bytes im Speicher: höchstens FAILED_KEEP, die ältesten fallen weg.
  let many = [];
  for (let i = 0; i < D.FAILED_KEEP + 3; i++) many = D.keepFailed(many, { n: i });
  assert.equal(many.length, D.FAILED_KEEP);
  assert.equal(many.at(-1).n, D.FAILED_KEEP + 2);
});

test('Bearbeitung nicht gespeichert: zurück ins Bearbeiten-Feld, ohne etwas zu überschreiben oder zu verlieren', () => {
  const message = { id: 'm1', canEdit: true };
  const free = { message, field: true, fieldText: '' };
  assert.equal(D.editRetry(free), 'resume', 'Feld frei: gleich wieder bearbeiten');
  assert.equal(D.editRetry({ ...free, fieldText: '  \n' }), 'resume');
  // Inzwischen etwas anderes im Feld, eine andere Bearbeitung, eine Aufnahme, kein Feld (Hinweis statt Eingabe): warten.
  assert.equal(D.editRetry({ ...free, fieldText: 'neuer Text' }), 'wait');
  assert.equal(D.editRetry({ ...free, editing: true }), 'wait');
  assert.equal(D.editRetry({ ...free, recording: true }), 'wait');
  assert.equal(D.editRetry({ ...free, field: false }), 'wait');
  // Chat wieder betreten: auch über einem Entwurf (der bleibt gemerkt) – aber nie über einer anderen Bearbeitung.
  assert.equal(D.editRetry({ ...free, fieldText: 'Entwurf', enter: true }), 'resume');
  assert.equal(D.editRetry({ ...free, editing: true, enter: true }), 'wait');
  // Nachricht (noch) nicht da: solange der Verlauf lädt bzw. Älteres fehlt, warten – sonst gibt es sie nicht mehr.
  assert.equal(D.editRetry({ message: null, loading: true, field: true }), 'wait');
  assert.equal(D.editRetry({ message: null, hasMore: true, field: true }), 'wait');
  assert.equal(D.editRetry({ message: null, field: true }), 'draft');
  // Gelöscht bzw. nicht mehr bearbeitbar (Frist um): der Text geht in den Entwurf.
  assert.equal(D.editRetry({ ...free, message: { id: 'm1', canEdit: true, deleted: true } }), 'draft');
  assert.equal(D.editRetry({ ...free, message: { id: 'm1', canEdit: false } }), 'draft');
  assert.equal(D.editRetry({ ...free, message: { id: 'm1' } }), 'draft');
});
