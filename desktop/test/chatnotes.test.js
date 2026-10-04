'use strict';

// Benachrichtigungen je Chat im Hauptprozess (src/main/chatnotes.js) mit nachgebauter Notification.
const test = require('node:test');
const assert = require('node:assert/strict');
const { ChatNotifications, tagOf } = require('../src/main/chatnotes');

/** Nachgebaute Notification: schreibt mit, was gezeigt und geschlossen wird; emit löst Ereignisse aus. */
function fakes(platform = 'linux') {
  const log = [];
  const created = [];
  const create = (options, chat) => {
    const handlers = new Map();
    const note = {
      options,
      chat,
      on: (event, fn) => handlers.set(event, fn),
      show: () => log.push(['show', chat, options.body]),
      close: () => {
        log.push(['close', chat, options.body]);
        handlers.get('close')?.();
      },
      emit: (event) => handlers.get(event)?.(),
    };
    created.push(note);
    return note;
  };
  return { notes: new ChatNotifications({ create, platform }), log, created };
}

test('Kennung je Chat: kurz genug für Windows (Tag), fest und je Chat verschieden', () => {
  assert.equal(tagOf('aa11'), tagOf('aa11'));
  assert.notEqual(tagOf('aa11'), tagOf('bb22'));
  assert.ok(tagOf('x'.repeat(200)).length <= 16);
});

test('Linux: die nächste Nachricht schließt die alte Benachrichtigung des Chats und zeigt eine neue', () => {
  const { notes, log, created } = fakes('linux');
  notes.show('a', notes.begin('a', 'k1'), { title: 'A', body: 'eins' }, null, 'k1');
  notes.show('a', notes.begin('a', 'k2'), { title: 'A', body: 'zwei' }, null, 'k2');
  assert.deepEqual(log, [
    ['show', 'a', 'eins'],
    ['close', 'a', 'eins'],
    ['show', 'a', 'zwei'],
  ]);
  assert.equal(created[0].options.id, tagOf('a'));
  assert.deepEqual(notes.open(), ['a']);
});

test('Windows und macOS: gleiche Kennung ersetzt – die alte wird nicht geschlossen', () => {
  for (const platform of ['win32', 'darwin']) {
    const { notes, log, created } = fakes(platform);
    notes.show('a', notes.begin('a', 'k1'), { body: 'eins' }, null, 'k1');
    notes.show('a', notes.begin('a', 'k2'), { body: 'zwei' }, null, 'k2');
    assert.deepEqual(log, [
      ['show', 'a', 'eins'],
      ['show', 'a', 'zwei'],
    ]);
    assert.equal(created[0].options.id, created[1].options.id);
    // Das System meldet die ersetzte als geschlossen: Die neue bleibt gemerkt.
    created[0].emit('close');
    assert.deepEqual(notes.open(), ['a']);
  }
});

test('Dieselbe Nachricht zweimal: keine zweite Benachrichtigung', () => {
  const { notes, log } = fakes();
  notes.show('a', notes.begin('a', 'k1'), { body: 'eins' }, null, 'k1');
  assert.equal(notes.begin('a', 'k1'), null);
  assert.equal(notes.show('a', null, { body: 'eins' }, null, 'k1'), null);
  assert.equal(log.length, 1);
});

test('Gelesen, während das Profilbild noch lädt: Die Benachrichtigung erscheint nicht mehr', () => {
  const { notes, log } = fakes();
  const ticket = notes.begin('a', 'k1');
  notes.close('a');
  assert.equal(notes.show('a', ticket, { body: 'eins' }, null, 'k1'), null);
  assert.deepEqual(log, []);
});

test('Neuere Nachricht überholt eine noch ladende: nur die neuere erscheint', () => {
  const { notes, log } = fakes();
  const older = notes.begin('a', 'k1');
  const newer = notes.begin('a', 'k2');
  notes.show('a', newer, { body: 'zwei' }, null, 'k2');
  notes.show('a', older, { body: 'eins' }, null, 'k1');
  assert.deepEqual(log, [['show', 'a', 'zwei']]);
});

test('Schließen: nur der gelesene Chat; vom Nutzer weggeklickt ist schon vergessen', () => {
  const { notes, log, created } = fakes();
  notes.show('a', notes.begin('a', 'ka'), { body: 'a' }, null, 'ka');
  notes.show('b', notes.begin('b', 'kb'), { body: 'b' }, null, 'kb');
  assert.equal(notes.close('a'), true);
  assert.equal(notes.close('a'), false);
  assert.deepEqual(notes.open(), ['b']);
  created[1].emit('close');
  assert.equal(notes.close('b'), false);
  assert.deepEqual(log.filter((l) => l[0] === 'close'), [['close', 'a', 'a']]);
});

test('Klick: öffnet den Chat und vergisst die Benachrichtigung', () => {
  const { notes, created } = fakes();
  let clicked = 0;
  notes.show('a', notes.begin('a', 'k1'), { body: 'a' }, () => clicked++, 'k1');
  created[0].emit('click');
  assert.equal(clicked, 1);
  assert.deepEqual(notes.open(), []);
});

test('Alle schließen (abgemeldet, Beenden), auch noch ladende', () => {
  const { notes, log } = fakes();
  notes.show('a', notes.begin('a', 'ka'), { body: 'a' }, null, 'ka');
  notes.show('b', notes.begin('b', 'kb'), { body: 'b' }, null, 'kb');
  const pending = notes.begin('c', 'kc');
  assert.equal(notes.closeAll(), 2);
  assert.equal(notes.show('c', pending, { body: 'c' }, null, 'kc'), null);
  assert.deepEqual(notes.open(), []);
  assert.equal(log.filter((l) => l[0] === 'close').length, 2);
});
