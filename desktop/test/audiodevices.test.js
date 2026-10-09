'use strict';

// Audiogeräte (Einstellungen → Audio): gemerktes Gerät wiederfinden, Auswahl, getUserMedia-Bedingungen, Testton.
const test = require('node:test');
const assert = require('node:assert/strict');
const A = require('../src/renderer/audiodevices');

const dev = (kind, deviceId, label, groupId = '') => ({ kind, deviceId, label, groupId });

// So listet Chromium unter Windows: Verweise „default“ und „communications“, dann die echten Geräte.
const CHROMIUM = [
  dev('audioinput', 'default', 'Standard - Mikrofon (USB Audio)', 'g1'),
  dev('audioinput', 'communications', 'Kommunikation - Headset-Mikrofon (Jabra)', 'g2'),
  dev('audioinput', 'mic-usb', 'Mikrofon (USB Audio)', 'g1'),
  dev('audioinput', 'mic-jabra', 'Headset-Mikrofon (Jabra)', 'g2'),
  dev('audiooutput', 'default', 'Standard - Lautsprecher (Realtek)', 'g3'),
  dev('audiooutput', 'out-realtek', 'Lautsprecher (Realtek)', 'g3'),
  dev('audiooutput', 'out-jabra', 'Kopfhörer (Jabra)', 'g2'),
];

// Ohne Erlaubnis: Geräte ohne ID und Namen.
const BLIND = [dev('audioinput', '', ''), dev('audiooutput', '', '')];

test('Gemerktes Gerät: erst über die ID, nach neuer ID über den Namen, sonst Standard', () => {
  assert.equal(A.pick(null, CHROMIUM, 'audioinput'), '');
  assert.equal(A.pick({ id: 'mic-jabra', label: 'Headset-Mikrofon (Jabra)' }, CHROMIUM, 'audioinput'), 'mic-jabra');
  // Website-Daten gelöscht: neue IDs, derselbe Name.
  assert.equal(A.pick({ id: 'alt', label: 'Headset-Mikrofon (Jabra)' }, CHROMIUM, 'audioinput'), 'mic-jabra');
  // Headset abgezogen: Standard des Systems.
  assert.equal(A.pick({ id: 'mic-weg', label: 'Weg' }, CHROMIUM, 'audioinput'), '');
  // Die Richtung zählt: Eine Ausgabe-ID findet kein Mikrofon.
  assert.equal(A.pick({ id: 'out-jabra', label: 'Kopfhörer (Jabra)' }, CHROMIUM, 'audioinput'), '');
  assert.equal(A.pick({ id: 'out-jabra', label: 'Kopfhörer (Jabra)' }, CHROMIUM, 'audiooutput'), 'out-jabra');
});

test('Verweise „default“ und „communications“ sind nie das gemerkte Gerät', () => {
  assert.equal(A.pick({ id: 'default', label: '' }, CHROMIUM, 'audioinput'), '');
  assert.equal(A.pick({ id: 'communications', label: '' }, CHROMIUM, 'audioinput'), '');
});

test('Ohne Erlaubnis (keine IDs): die gemerkte ID wird versucht', () => {
  assert.ok(A.blindFor(BLIND, 'audioinput'));
  assert.ok(A.blindFor([], 'audiooutput'));
  assert.ok(!A.blindFor(CHROMIUM, 'audioinput'));
  assert.equal(A.pick({ id: 'mic-jabra', label: 'Headset-Mikrofon (Jabra)' }, BLIND, 'audioinput'), 'mic-jabra');
  assert.equal(A.pick({ id: '', label: 'Nur Name' }, BLIND, 'audioinput'), '');
});

test('Auswahl: echte Geräte ohne Verweise, Name des Standardgeräts aus „Standard – …“', () => {
  const inputs = A.choices(CHROMIUM, 'audioinput');
  assert.deepEqual(inputs.list.map((d) => d.id), ['mic-usb', 'mic-jabra']);
  assert.equal(inputs.defaultLabel, 'Mikrofon (USB Audio)');
  const outputs = A.choices(CHROMIUM, 'audiooutput');
  assert.deepEqual(outputs.list.map((d) => d.id), ['out-realtek', 'out-jabra']);
  assert.equal(outputs.defaultLabel, 'Lautsprecher (Realtek)');
});

test('Auswahl: das längste passende Ende gewinnt („USB-Mikrofon“ vor „Mikrofon“)', () => {
  const list = [dev('audioinput', 'default', 'Default - USB-Mikrofon'), dev('audioinput', 'a', 'Mikrofon'), dev('audioinput', 'b', 'USB-Mikrofon')];
  assert.equal(A.choices(list, 'audioinput').defaultLabel, 'USB-Mikrofon');
});

test('Auswahl ohne Eintrag „default“ (Firefox, Safari): das erste Gerät ist das Standardgerät', () => {
  const list = [dev('audioinput', 'x', 'MacBook-Mikrofon'), dev('audioinput', 'y', 'AirPods')];
  assert.equal(A.choices(list, 'audioinput').defaultLabel, 'MacBook-Mikrofon');
  assert.deepEqual(A.choices(BLIND, 'audioinput'), { list: [], defaultLabel: '' });
});

test('getUserMedia-Bedingungen: mit Gerät exakt, sonst unverändert', () => {
  const base = { echoCancellation: true, autoGainControl: false };
  assert.deepEqual(A.constraints(base, 'mic-usb'), { echoCancellation: true, autoGainControl: false, deviceId: { exact: 'mic-usb' } });
  assert.deepEqual(A.constraints(base, ''), base);
  assert.deepEqual(A.constraints(true, ''), {});
  assert.equal(base.deviceId, undefined, 'die Vorlage bleibt unberührt');
});

test('Testton: gültiges WAV (RIFF, 16 Bit mono), hörbar und ohne Übersteuern', () => {
  const wav = A.chimeWav(24000);
  const view = new DataView(wav.buffer);
  assert.equal(String.fromCharCode(...wav.slice(0, 4)), 'RIFF');
  assert.equal(String.fromCharCode(...wav.slice(8, 12)), 'WAVE');
  assert.equal(view.getUint16(22, true), 1);
  assert.equal(view.getUint32(24, true), 24000);
  assert.equal(view.getUint16(34, true), 16);
  assert.equal(view.getUint32(40, true), wav.length - 44);
  const pcm = new Int16Array(wav.buffer.slice(44));
  const peak = pcm.reduce((m, v) => Math.max(m, Math.abs(v)), 0);
  assert.ok(peak > 3000, 'hörbar');
  assert.ok(peak < 32767, 'nicht übersteuert');
});
