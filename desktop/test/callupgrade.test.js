'use strict';

// Wechsel zu Video im laufenden Sprachanruf am Computer (renderer/callupgrade.js, Stufe 33): Knopf, Anfrage, Vorschau, Hinweis.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const U = require('../src/renderer/callupgrade');

const call = (o = {}) => ({ id: 'c1', phase: 'connected', here: true, video: false, group: false, canVideo: true, videoHint: null, videoRequest: null, videoNotice: null, profile: { width: 640 }, cameraOn: false, ...o });

test('Knopf „Video“ im Sprachanruf: fragen, Kamera (Gruppe), abbrechen, annehmen, gesperrt mit Grund', () => {
  assert.deepEqual(U.videoButton(call(), true), { kind: 'request' });
  assert.deepEqual(U.videoButton(call({ group: true }), true), { kind: 'camera' });
  assert.deepEqual(U.videoButton(call({ videoRequest: 'sent', canVideo: false }), true), { kind: 'cancel' });
  assert.deepEqual(U.videoButton(call({ videoRequest: 'received', canVideo: false }), true), { kind: 'accept' });
  assert.deepEqual(U.videoButton(call({ canVideo: false, videoHint: 'Älteres MeshUp' }), true), { kind: 'locked', hint: 'Älteres MeshUp' });
  // Ältere Handys (unter Stufe 33) kennen das nicht: kein Knopf.
  assert.equal(U.videoButton(call(), false), null);
  // Nur im Sprachanruf, der hier läuft.
  assert.equal(U.videoButton(call({ video: true }), true), null);
  assert.equal(U.videoButton(call({ here: false }), true), null);
  assert.equal(U.videoButton(call({ phase: 'incoming' }), true), null);
  assert.equal(U.videoButton(call({ phase: 'ended' }), true), null);
  assert.equal(U.videoButton(null, true), null);
});

test('Anfrage des Gegenübers: Karte nur, wo der Anruf läuft', () => {
  assert.ok(U.requestShown(call({ videoRequest: 'received' }), true));
  assert.ok(!U.requestShown(call({ videoRequest: 'received' }), false));
  assert.ok(!U.requestShown(call({ videoRequest: 'received', here: false }), true));
  assert.ok(!U.requestShown(call({ videoRequest: 'received', video: true }), true));
  assert.ok(!U.requestShown(call({ videoRequest: 'sent' }), true));
});

test('Eigene Anfrage: Vorschau der Kamera, gesendet wird erst im Videoanruf', () => {
  const waiting = call({ videoRequest: 'sent', cameraOn: true });
  assert.ok(U.waiting(waiting));
  assert.ok(U.wantsVideo(waiting));
  assert.ok(!U.sending(waiting, false), 'Vorschau, kein Bild hinaus');
  const video = call({ video: true, cameraOn: true });
  assert.ok(U.wantsVideo(video));
  assert.ok(U.sending(video, false));
  assert.ok(U.sending({ ...video, cameraOn: false }, true), 'geteilter Bildschirm');
  assert.ok(!U.sending({ ...video, profile: null }, false), 'Bluetooth: kein Profil');
  assert.ok(!U.sending({ ...video, phase: 'reconnecting' }, false));
  assert.ok(!U.wantsVideo(call()));
  assert.ok(!U.wantsVideo(null));
  assert.ok(!U.waiting(call({ videoRequest: 'sent', phase: 'ended' })));
});

test('Hinweis nach Ablehnung bzw. ohne Antwort: genau einmal', () => {
  const before = call({ videoRequest: 'sent' });
  const after = call({ videoNotice: 'Video abgelehnt – weiter als Sprachanruf' });
  assert.equal(U.newNotice(before, after), 'Video abgelehnt – weiter als Sprachanruf');
  assert.equal(U.newNotice(after, { ...after, phase: 'connected' }), null, 'derselbe Hinweis nicht noch einmal');
  assert.equal(U.newNotice(null, after), 'Video abgelehnt – weiter als Sprachanruf');
  assert.equal(U.newNotice(after, call()), null);
  assert.equal(U.newNotice(after, { ...after, id: 'c2' }), 'Video abgelehnt – weiter als Sprachanruf', 'anderer Anruf');
});

test('Oberfläche: callupgrade.js vor call.js geladen, Texte in beiden Sprachen', () => {
  const html = fs.readFileSync(path.join(__dirname, '../src/renderer/index.html'), 'utf8');
  assert.ok(html.indexOf('callupgrade.js') > 0 && html.indexOf('callupgrade.js') < html.indexOf('"call.js"'));
  const i18n = fs.readFileSync(path.join(__dirname, '../src/renderer/i18n.js'), 'utf8');
  for (const key of ['call_video_switch', 'call_video_switch_unavailable', 'call_video_cancel', 'call_video_waiting', 'call_video_request_from', 'call_video_request_short', 'call_video_accept', 'call_video_decline']) {
    assert.equal(i18n.split(`    ${key}: `).length, 3, `${key} in en und de`);
  }
  const callJs = fs.readFileSync(path.join(__dirname, '../src/renderer/call.js'), 'utf8');
  for (const rpc of ["'callVideoRequest'", "'callVideoAnswer'"]) assert.ok(callJs.includes(rpc), rpc);
});
