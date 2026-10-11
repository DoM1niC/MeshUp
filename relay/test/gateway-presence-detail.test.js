'use strict';

const test = require('node:test');
const assert = require('node:assert');
const translate = require('../src/gateway/translate');
const payload = require('../src/mesh/payload');

test('net.presence: Status und laufendes Spiel nur bei online, gekürzt, ältere Felder wie bisher', () => {
  const p = translate.netPresence({ ghostId: '@steam_1:x', online: true, status: 'away', activity: '  Counter-Strike 2 ', at: 5 }, 9);
  assert.deepStrictEqual(p, { ghostId: '@steam_1:x', online: true, lastSeen: 0, at: 5, status: 'away', activity: 'Counter-Strike 2' });
  const off = translate.netPresence({ ghostId: '@steam_1:x', online: false, lastSeen: 3, status: 'busy', activity: 'Dota 2' }, 9);
  assert.deepStrictEqual(off, { ghostId: '@steam_1:x', online: false, lastSeen: 3, at: 9 });
  assert.strictEqual(translate.netPresence({ ghostId: 'g', online: true, status: 'weird' }, 1).status, undefined);
  assert.strictEqual(translate.netPresence({ ghostId: 'g', online: true, activity: 'x'.repeat(500) }, 1).activity.length, 120);
  // Kodiert wie die App (Payload.NetPresence): ohne die neuen Felder bleiben die Bytes wie vorher.
  const plain = payload.decodeClass('NetPresence', payload.encodeClass('NetPresence', { ghostId: 'g', online: true, lastSeen: 0, at: 1 }));
  assert.strictEqual(plain.activity, null);
  const rich = payload.decodeClass('NetPresence', payload.encodeClass('NetPresence', p));
  assert.strictEqual(rich.activity, 'Counter-Strike 2');
  assert.strictEqual(rich.status, 'away');
});
