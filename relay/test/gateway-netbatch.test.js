'use strict';

const test = require('node:test');
const assert = require('node:assert');
const payload = require('../src/mesh/payload');
const { batchPayloads } = require('../src/gateway/gateway');

test('net-batch: Bündel bis zur Grenze, zu große allein, Reihenfolge bleibt', () => {
  const b = (n) => Buffer.alloc(n, 1);
  const out = batchPayloads([b(10), b(10), b(30), b(100), b(5)], 40);
  assert.deepStrictEqual(out.map((x) => x.map((y) => y.length)), [[10, 10], [30], [100], [5]]);
  assert.deepStrictEqual(batchPayloads([], 40), []);
});

test('net-batch: packen, kodieren und wieder auspacken', () => {
  const items = [{ $type: 'net-chat-gone', chatId: 'x:1:a' }, { $type: 'net-chat-gone', chatId: 'x:1:b', reason: 'left' }].map((p) => payload.encodePayload(p));
  const bytes = payload.encodePayload({ $type: 'net-batch', items: payload.packBatch(items) });
  const back = payload.decodePayload(bytes);
  assert.strictEqual(back.$type, 'net-batch');
  const inner = payload.unpackBatch(back.items).map((x) => payload.decodePayload(x));
  assert.deepStrictEqual(inner.map((p) => p.chatId), ['x:1:a', 'x:1:b']);
  assert.strictEqual(payload.unpackBatch(back.items.subarray(0, back.items.length - 2)).length, 1);
});
