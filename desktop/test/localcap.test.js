'use strict';

// Gemerktes je Nachricht im localStorage begrenzen (renderer/localcap.js): Wellenformen und „Video hat Ton“.
const test = require('node:test');
const assert = require('node:assert/strict');
const Cap = require('../src/renderer/localcap');

/** localStorage wie im Browser, im Speicher. */
function storage(initial = {}) {
  const map = new Map(Object.entries(initial));
  return {
    map,
    get length() {
      return map.size;
    },
    key: (i) => [...map.keys()][i] ?? null,
    getItem: (k) => (map.has(k) ? map.get(k) : null),
    setItem: (k, v) => map.set(k, String(v)),
    removeItem: (k) => map.delete(k),
  };
}

test('Über max gehen die ältesten; erneut gemerkt rückt nach hinten', () => {
  const s = storage({ theme: 'dark' });
  for (let i = 0; i < 5; i++) Cap.set(s, 'voicewave:', `m${i}`, `w${i}`, 3);
  assert.deepEqual([...s.map.keys()].filter((k) => k.startsWith('voicewave:m')), ['voicewave:m2', 'voicewave:m3', 'voicewave:m4']);
  assert.equal(s.getItem('theme'), 'dark', 'anderes bleibt');
  Cap.set(s, 'voicewave:', 'm2', 'neu', 3);
  Cap.set(s, 'voicewave:', 'm5', 'w5', 3);
  assert.equal(Cap.get(s, 'voicewave:', 'm3'), null, 'm3 war jetzt der älteste');
  assert.equal(Cap.get(s, 'voicewave:', 'm2'), 'neu');
  assert.deepEqual(JSON.parse(s.getItem('voicewave:#index')), ['m4', 'm2', 'm5']);
});

test('Einträge von früher (ohne Verzeichnis) zählen mit', () => {
  const old = {};
  for (let i = 0; i < 10; i++) old[`videoaudio:v${i}`] = '1';
  const s = storage(old);
  Cap.set(s, 'videoaudio:', 'neu', '0', 4);
  const left = [...s.map.keys()].filter((k) => k.startsWith('videoaudio:') && !k.endsWith('#index'));
  assert.equal(left.length, 4);
  assert.ok(left.includes('videoaudio:neu'));
});

test('Gesperrter Speicher: nichts kaputt', () => {
  const broken = {
    get length() {
      throw new Error('gesperrt');
    },
    key: () => {
      throw new Error('gesperrt');
    },
    getItem: () => {
      throw new Error('gesperrt');
    },
    setItem: () => {
      throw new Error('gesperrt');
    },
    removeItem: () => {
      throw new Error('gesperrt');
    },
  };
  Cap.set(broken, 'voicewave:', 'm1', 'x', 3);
  assert.equal(Cap.get(broken, 'voicewave:', 'm1'), null);
  Cap.set(null, 'voicewave:', 'm1', 'x', 3);
});
