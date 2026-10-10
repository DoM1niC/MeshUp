'use strict';

// Nach dem Verbinden nicht doppelt anfragen, was das Handy ohnehin schickt (renderer/sessionpush.js).
const test = require('node:test');
const assert = require('node:assert/strict');
const { SessionPush, attach, PUSHED } = require('../src/renderer/sessionpush');

/** Zeitgeber zum Weiterdrehen von Hand. */
function clock() {
  const timers = [];
  return {
    setTimeout: (fn, ms) => timers.push({ fn, ms }),
    run: () => timers.splice(0).forEach((t) => t.fn()),
    get pending() {
      return timers.length;
    },
  };
}

test('Sitzung von Anfang an gesehen: was das Handy schickt, wird nicht angefragt', () => {
  const timers = clock();
  const push = new SessionPush({ timers });
  const fetched = [];
  push.event({ e: 'session', since: 100 });
  push.event({ e: 'chats', chats: [] });
  push.need('chats', 100, () => fetched.push('chats'));
  assert.equal(timers.pending, 0, 'schon da: nicht einmal warten');
  push.need('calls', 100, () => fetched.push('calls'));
  push.event({ e: 'calls', calls: [] });
  timers.run();
  assert.deepEqual(fetched, [], 'kam während des Wartens');
});

test('Bleibt das Ereignis aus (ältere App), wird nach dem Warten angefragt', () => {
  const timers = clock();
  const push = new SessionPush({ timers });
  const fetched = [];
  push.event({ e: 'session', since: 100 });
  push.need('netLogins', 100, () => fetched.push('netLogins'));
  assert.deepEqual(fetched, []);
  timers.run();
  assert.deepEqual(fetched, ['netLogins']);
});

test('Mitten in der Sitzung geladen (Neuladen): gleich anfragen', () => {
  const push = new SessionPush({ timers: clock() });
  const fetched = [];
  push.need('chats', 100, () => fetched.push('chats'));
  push.event({ e: 'session', since: 100 });
  push.need('sos', 200, () => fetched.push('sos-andere-sitzung'));
  push.need('liveMap', null, () => fetched.push('liveMap-ohne-sitzung'));
  assert.deepEqual(fetched, ['chats', 'sos-andere-sitzung', 'liveMap-ohne-sitzung']);
});

test('Neue Sitzung während des Wartens: die alte fragt nicht mehr', () => {
  const timers = clock();
  const push = new SessionPush({ timers });
  const fetched = [];
  push.event({ e: 'session', since: 100 });
  push.need('chats', 100, () => fetched.push('alt'));
  push.event({ e: 'session', since: 200 });
  push.event({ e: 'chats', chats: [] });
  timers.run();
  assert.deepEqual(fetched, []);
  assert.ok(push.has('chats'));
});

test('An window.meshup gehängt: Ereignisse kommen an', () => {
  let listener = null;
  const push = attach({ onEvent: (fn) => (listener = fn) });
  listener({ e: 'session', since: 5 });
  listener({ e: 'sos', alerts: [] });
  assert.ok(push.has('sos'));
  assert.ok(PUSHED.has('netLogins') && !PUSHED.has('profile'), 'das Profil schickt das Handy nur bei Änderungen');
  assert.ok(attach(null) instanceof SessionPush, 'ohne api: trotzdem eine Instanz');
});
