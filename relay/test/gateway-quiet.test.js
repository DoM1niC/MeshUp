'use strict';

/**
 * Tote Tunnel nach Stille schnell erkennen (peers.js): Vor dem ersten Umschlag nach QUIET_MS geht ein PING raus; kommt binnen
 * QUIET_REPLY_MS nichts zurück, trennt tick() die Verbindung – statt bis zu 70 s ins Leere zu schreiben.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const { Peers, Session, QUIET_MS, QUIET_REPLY_MS } = require('../src/gateway/peers');
const { FrameType } = require('../src/mesh/securelink');
const { KeyPair } = require('../src/noise');

function fakeLink(lastReceived) {
  return {
    remoteKeyHex: 'ab'.repeat(32),
    remoteHello: { name: 'Handy' },
    lastReceived,
    closed: false,
    sent: [],
    send(type) {
      this.sent.push(type);
      return true;
    },
    close() {
      this.closed = true;
    },
  };
}

test('Umschlag nach Stille: erst PING, dann der Umschlag – nur einmal, solange die Frage offen ist', () => {
  const link = fakeLink(Date.now() - QUIET_MS - 1000);
  const s = new Session(link, 'relay');
  s.send(FrameType.ENVELOPE, Buffer.alloc(4));
  s.send(FrameType.ENVELOPE, Buffer.alloc(4));
  assert.deepEqual(link.sent, [FrameType.PING, FrameType.ENVELOPE, FrameType.ENVELOPE]);
  assert.ok(s.quietProbeAt > 0);
});

test('Umschlag auf lebendiger Verbindung bzw. anderer Frame: kein PING', () => {
  const link = fakeLink(Date.now() - 1000);
  const s = new Session(link, 'relay');
  s.send(FrameType.ENVELOPE, Buffer.alloc(4));
  const quiet = new Session(fakeLink(Date.now() - QUIET_MS - 1000), 'relay');
  quiet.send(FrameType.TYPING, Buffer.alloc(1));
  assert.deepEqual(link.sent, [FrameType.ENVELOPE]);
  assert.deepEqual(quiet.link.sent, [FrameType.TYPING]);
});

test('tick(): ohne Antwort nach der Frist getrennt, mit Antwort nicht', () => {
  const peers = new Peers({ identity: KeyPair.generate(), hello: () => ({}), shouldConnect: () => false, watchKeys: () => [] });
  const dead = new Session(fakeLink(Date.now() - QUIET_MS - QUIET_REPLY_MS - 2000), 'relay');
  dead.quietProbeAt = Date.now() - QUIET_REPLY_MS - 1000;
  const alive = new Session(Object.assign(fakeLink(Date.now() - 500), { remoteKeyHex: 'cd'.repeat(32) }), 'relay');
  alive.quietProbeAt = Date.now() - QUIET_REPLY_MS - 1000; // Antwort kam danach (lastReceived jünger)
  const waiting = new Session(Object.assign(fakeLink(Date.now() - QUIET_MS - 2000), { remoteKeyHex: 'ef'.repeat(32) }), 'relay');
  waiting.quietProbeAt = Date.now() - 1000; // Frist läuft noch
  for (const s of [dead, alive, waiting]) {
    s.lastPing = Date.now();
    peers.sessions.set(s.key, s);
  }
  peers.tick();
  assert.equal(dead.link.closed, true);
  assert.equal(alive.link.closed, false);
  assert.equal(waiting.link.closed, false);
});
