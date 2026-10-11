'use strict';

// Caddy auf einem anderen Rechner (--trusted-proxies): Nur dessen X-Real-IP gilt, sonst nur die von localhost.
const test = require('node:test');
const assert = require('node:assert/strict');
const { clientAddress, isTrustedProxy } = require('../src/ws');
const { FcmGateway } = require('../src/fcm');

const req = (remoteAddress, headers = {}) => ({ socket: { remoteAddress }, headers });

test('localhost ist immer Proxy, andere Adressen nur mit --trusted-proxies', () => {
  for (const local of ['127.0.0.1', '::1', '::ffff:127.0.0.1']) assert.ok(isTrustedProxy(local));
  assert.ok(!isTrustedProxy('10.0.0.1'));
  assert.ok(isTrustedProxy('10.0.0.1', ['10.0.0.1']));
  // IPv4 auf einem Dual-Stack-Socket kommt als ::ffff:… an – zählt wie die reine Adresse, in beide Richtungen.
  assert.ok(isTrustedProxy('::ffff:10.0.0.1', ['10.0.0.1']));
  assert.ok(isTrustedProxy('10.0.0.1', ['::ffff:10.0.0.1']));
  assert.ok(isTrustedProxy('2002:dc3::1', ['10.0.0.1', '2002:dc3::1']));
  assert.ok(!isTrustedProxy('10.0.0.2', ['10.0.0.1']));
  assert.ok(!isTrustedProxy('', ['10.0.0.1']));
});

test('WebSocket: X-Real-IP nur vom vertrauten Proxy', () => {
  const headers = { 'x-real-ip': '203.0.113.7' };
  assert.equal(clientAddress(req('10.0.0.1', headers)), '10.0.0.1', 'ohne Liste zählt die Verbindung selbst');
  assert.equal(clientAddress(req('10.0.0.1', headers), ['10.0.0.1']), '203.0.113.7');
  assert.equal(clientAddress(req('198.51.100.9', headers), ['10.0.0.1']), '198.51.100.9', 'Fremde geben nichts vor');
  assert.equal(clientAddress(req('10.0.0.1', { 'x-forwarded-for': '203.0.113.8, 203.0.113.9' }), ['10.0.0.1']), '203.0.113.9');
  assert.equal(clientAddress(req('127.0.0.1', headers)), '203.0.113.7', 'localhost wie bisher');
});

test('FCM: Absender hinter dem vertrauten Proxy, sonst die Verbindung', () => {
  const headers = { 'x-real-ip': '203.0.113.7' };
  const plain = new FcmGateway({ credentials: null });
  const behind = new FcmGateway({ credentials: null, trustedProxies: ['10.0.0.1'] });
  assert.equal(behind.clientOf(req('10.0.0.1', headers)), plain.clientOf(req('203.0.113.7')));
  assert.equal(plain.clientOf(req('10.0.0.1', headers)), plain.clientOf(req('10.0.0.1')));
  assert.equal(behind.clientOf(req('198.51.100.9', headers)), plain.clientOf(req('198.51.100.9')));
});
