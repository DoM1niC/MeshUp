'use strict';

// Musik und andere Tondateien im Chat – dieselben Regeln wie AudioFiles.kt in der App.
const test = require('node:test');
const assert = require('node:assert/strict');
const M = require('../src/renderer/musicinfo');

test('Tondateien am MIME, Wiedergabelisten und Videos nicht', () => {
  for (const mime of ['audio/mpeg', 'audio/x-wav', 'audio/wav', 'audio/mp4', 'audio/aac', 'audio/ogg', 'audio/opus', 'audio/flac', 'application/ogg']) {
    assert.ok(M.isAudio(mime, 'datei'), mime);
  }
  assert.ok(M.isAudio('AUDIO/MPEG; charset=binary', null));
  assert.ok(!M.isAudio('audio/x-mpegurl', 'liste.m3u'));
  assert.ok(!M.isAudio('video/mp4', 'clip.mp4'));
  assert.ok(!M.isAudio('application/pdf', 'lied.mp3'));
});

test('Ohne brauchbaren MIME an der Endung', () => {
  for (const name of ['Lied.mp3', 'aufnahme.WAV', 'hoerbuch.m4b', 'x.m4a', 'x.opus', 'x.flac']) {
    assert.ok(M.isAudio('application/octet-stream', name), name);
    assert.ok(M.isAudio('', name), name);
  }
  assert.ok(!M.isAudio('application/octet-stream', 'daten.bin'));
  assert.ok(!M.isAudio('application/octet-stream', '.mp3'));
});

test('Kurzer Typ: Endung, sonst MIME, Angabe vom Handy hat Vorrang', () => {
  assert.equal(M.label('Lied.mp3', 'audio/mpeg'), 'MP3');
  assert.equal(M.label('a.flac', 'application/octet-stream'), 'FLAC');
  assert.equal(M.label('Aufnahme', 'audio/mp4'), 'M4A');
  assert.equal(M.label('Lied.bin', 'audio/mpeg'), 'MP3');
  assert.equal(M.label('Lied', 'audio/x-unbekannt'), 'AUDIO');
  assert.equal(M.label('Lied.mp3', 'audio/mpeg', 'WAV'), 'WAV');
});

test('Titel aus den Tags, sonst Dateiname ohne Endung', () => {
  assert.equal(M.title('  Bohemian   Rhapsody ', 'track01.mp3'), 'Bohemian Rhapsody');
  assert.equal(M.title(null, 'track01.mp3'), 'track01');
  assert.equal(M.title('', 'Live.at.Wembley.flac'), 'Live.at.Wembley');
  assert.equal(M.title(undefined, 'ohne_endung'), 'ohne_endung');
});

test('Zeile für Zitate: Titel – Interpret, sonst Titel bzw. Dateiname', () => {
  assert.equal(M.line('Bohemian Rhapsody', 'Queen', 'track01.mp3'), 'Bohemian Rhapsody – Queen');
  assert.equal(M.line('Bohemian Rhapsody', null, 'track01.mp3'), 'Bohemian Rhapsody');
  assert.equal(M.line(null, ' Queen ', 'track01.mp3'), 'track01 – Queen');
  assert.equal(M.line(null, null, 'track01.mp3'), 'track01');
});

test('Dauer und Stelle', () => {
  assert.equal(M.duration(0), '0:00');
  assert.equal(M.duration(42900), '0:42');
  assert.equal(M.duration(225000), '3:45');
  assert.equal(M.duration(3723000), '1:02:03');
  assert.equal(M.progress(83000, 225000), '1:23 / 3:45');
  assert.equal(M.progress(83000, 0), '1:23');
});
