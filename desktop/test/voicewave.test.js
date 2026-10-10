'use strict';

// Wellenform der Sprachnachrichten am Computer – dieselben Regeln und Vektoren wie
// VoiceWaveformTest.kt in der App, damit beide Seiten bitgleich rechnen.
const test = require('node:test');
const assert = require('node:assert/strict');
const W = require('../src/renderer/voicewave');

const RATE = 16000;

/** Reproduzierbare Zufallszahlen (mulberry32). */
function random(seed) {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

const dbToAmp = (db) => Math.pow(10, db / 20);

function syllable(ms, db) {
  const n = Math.floor((RATE * ms) / 1000);
  const amp = dbToAmp(db);
  return Float32Array.from({ length: n }, (_, i) => {
    const env = Math.sin((Math.PI * i) / n) ** 2;
    const t = i / RATE;
    return amp * env * (0.6 * Math.sin(2 * Math.PI * 140 * t) + 0.3 * Math.sin(2 * Math.PI * 280 * t) + 0.1 * Math.sin(2 * Math.PI * 420 * t));
  });
}

const noise = (ms, db, rnd) => Float32Array.from({ length: Math.floor((RATE * ms) / 1000) }, () => (rnd() * 2 - 1) * dbToAmp(db));

function concat(parts) {
  const out = new Float32Array(parts.reduce((n, p) => n + p.length, 0));
  let at = 0;
  for (const p of parts) {
    out.set(p, at);
    at += p.length;
  }
  return out;
}

/** Sprache-artig: Silben mit kurzen Lücken, dazwischen Pausen mit Raumrauschen. */
function speech(seconds, db, noiseDb = -60, seed = 1) {
  const rnd = random(seed);
  const parts = [];
  let ms = 0;
  while (ms < seconds * 1000) {
    const words = 2 + Math.floor(rnd() * 4);
    for (let w = 0; w < words; w++) {
      const len = 120 + Math.floor(rnd() * 160);
      const syl = syllable(len, db - rnd() * 6);
      const bed = noise(len, noiseDb, rnd);
      parts.push(syl.map((v, i) => v + bed[i]), noise(40, noiseDb, rnd));
      ms += len + 40;
    }
    const pause = 250 + Math.floor(rnd() * 400);
    parts.push(noise(pause, noiseDb, rnd));
    ms += pause;
  }
  return concat(parts);
}

const frames = (pcm) => W.framesFromChannels([pcm], RATE);
const levels = (w) => Array.from(w, (v) => v / 255);
const std = (v) => {
  const mean = v.reduce((a, b) => a + b, 0) / v.length;
  return Math.sqrt(v.reduce((a, b) => a + (b - mean) ** 2, 0) / v.length);
};

test('Stille bleibt flach', () => {
  assert.deepEqual(Array.from(W.fromFrames(frames(new Float32Array(RATE * 3)))), new Array(64).fill(0));
  assert.deepEqual(Array.from(W.fromFrames(frames(noise(3000, -66, random(3))))), new Array(64).fill(0));
  assert.equal(W.fromFrames([]).length, 64);
});

test('Sprache: Silben hoch, Pausen flach', () => {
  const wave = levels(W.fromFrames(frames(speech(8, -8, -58))));
  assert.equal(wave.length, 64);
  assert.ok(Math.max(...wave) > 0.97);
  assert.ok(Math.min(...wave) < 0.05, `Pausen flach: ${Math.min(...wave)}`);
  assert.ok(std(wave) > 0.25, `std ${std(wave)}`);
});

test('leise und laut bleiben unterscheidbar', () => {
  const wave = levels(W.fromFrames(frames(concat([speech(6, -24, -62, 7), speech(6, -6, -62, 8)]))));
  const first = wave.slice(0, 30);
  const second = wave.slice(34);
  assert.ok(Math.max(...first) >= 0.3 && Math.max(...first) <= 0.8, `leise ${Math.max(...first)}`);
  assert.ok(Math.max(...second) > 0.95);
  const avg = (v) => v.reduce((a, b) => a + b, 0) / v.length;
  assert.ok(avg(second) > avg(first) + 0.2);
});

test('lange Nachrichten werden kein Block mehr', () => {
  const wave = levels(W.fromFrames(frames(speech(30, -8, -55, 5))));
  assert.ok(wave.filter((v) => v >= 0.75).length < 40);
  assert.ok(std(wave) > 0.2);
});

test('feste Vektoren wie in der App (VoiceWaveformTest.kt)', () => {
  const long = [
    410, 1149, 1661, 1843, 1661, 1149, 410, 25, 18, 23, 16, 20, 73, 204, 295, 328, 295, 204, 73, 23, 16, 20, 25, 18, 410,
    1149, 1661, 1843, 1661, 1149, 410, 20, 25, 18, 23, 16, 73, 204, 295, 328, 295, 204, 73, 18, 23, 16, 20, 25, 410, 1149,
    1661, 1843, 1661, 1149, 410, 16, 20, 25, 18, 23, 73, 204, 295, 328, 295, 204, 73, 25, 18, 23, 16, 20, 410, 1149, 1661,
    1843, 1661, 1149, 410, 23, 16, 20, 25, 18, 73, 204, 295, 328, 295, 204, 73, 20, 25, 18, 23, 16, 410, 1149, 1661, 1843,
  ];
  const longExpected = [
    144, 232, 255, 232, 144, 2, 4, 0, 71, 123, 126, 100, 21, 0, 3, 53, 218, 251, 247, 180, 1, 2, 4, 15, 111, 130, 111, 45, 1, 0, 3, 180,
    247, 251, 218, 50, 1, 2, 4, 71, 126, 123, 71, 6, 1, 0, 55, 232, 255, 232, 144, 1, 1, 2, 45, 111, 126, 100, 18, 6, 1, 0, 180, 251,
  ];
  const short = [1, 402, 760, 1034, 1194, 1223, 12, 12, 12, 173, 234, 616, 930, 1142, 1228, 12, 12, 12, 343, 62, 460, 807, 1066, 1207, 12, 12, 12, 506, 112, 294];
  const shortExpected = [
    0, 0, 52, 178, 199, 220, 231, 242, 247, 253, 254, 255, 134, 20, 0, 0, 0, 0, 9, 60, 117, 126, 137, 168, 201, 216, 231, 240, 247, 252, 254, 163,
    37, 0, 0, 0, 0, 4, 67, 158, 106, 61, 104, 165, 196, 215, 229, 239, 247, 251, 193, 58, 0, 0, 0, 0, 0, 60, 167, 146, 101, 108, 136, 150,
  ];
  assert.deepEqual(Array.from(W.fromFrames(Float32Array.from(long, (v) => v / 4096))), longExpected);
  assert.deepEqual(Array.from(W.fromFrames(Float32Array.from(short, (v) => v / 4096))), shortExpected);
  const legacy = Uint8Array.from({ length: 48 }, (_, i) => [0, 0, 120, 200, 230, 250, 255, 240, 180, 60, 0, 0][i % 12]);
  const legacyExpected = [0, 0, 0, 72, 152, 196, 226, 249, 255, 240, 194, 117, 18, 0, 0, 0];
  assert.deepEqual(Array.from(W.fromLegacy(legacy)), [...legacyExpected, ...legacyExpected, ...legacyExpected, ...legacyExpected]);
});

test('Neuberechnung bei fehlender, Platzhalter- und alter Wellenform', () => {
  assert.equal(W.needsAnalysis(null), true);
  assert.equal(W.needsAnalysis(new Uint8Array(0)), true);
  assert.equal(W.needsAnalysis(new Uint8Array(48)), true);
  assert.equal(W.needsAnalysis(new Uint8Array(64)), true);
  assert.equal(W.needsAnalysis(Uint8Array.from({ length: 48 }, (_, i) => 100 + i)), true);
  assert.equal(W.needsAnalysis(Uint8Array.from({ length: 64 }, (_, i) => i * 3)), false);
  assert.equal(W.needsAnalysis(new Uint8Array(64).fill(255)), false);
  assert.deepEqual(Array.from(W.forDisplay(null)), new Array(64).fill(0));
  assert.equal(W.forDisplay(new Uint8Array(48).fill(200)).length, 64);
  // Flache Netz-Wellenform (WhatsApp, früher durch 4 geteilt): Spitze auf voller Höhe.
  const quiet = W.forDisplay(Uint8Array.from({ length: 64 }, (_, i) => i % 26));
  assert.equal(Math.max(...quiet), 1);
  assert.deepEqual(Array.from(W.fromLegacy(new Uint8Array(48))), new Array(64).fill(0));
});

test('auf die verfügbare Breite bringen', () => {
  const alt = Float32Array.from({ length: 64 }, (_, i) => (i % 2 ? 0 : 1));
  for (const v of W.resample(alt, 32)) assert.ok(Math.abs(v - 0.5) < 1e-6);
  const ramp = Float32Array.from({ length: 64 }, (_, i) => i / 63);
  const up = Array.from(W.resample(ramp, 100));
  assert.ok(up.every((v, i) => i === 0 || v >= up[i - 1]));
  assert.ok(Math.abs(up[0]) < 1e-6 && Math.abs(up[99] - 1) < 1e-6);
  const odd = Array.from(W.resample(ramp, 37));
  assert.ok(odd.every((v, i) => i === 0 || v > odd[i - 1]));
  assert.equal(W.resample([], 10).length, 10);
});

test('Fenster aus PCM: Spitzen, mehrere Kanäle, halbes Fenster am Ende', () => {
  const sine = Float32Array.from({ length: 48000 }, (_, i) => 0.5 * Math.sin((2 * Math.PI * 440 * i) / 48000));
  const f = W.framesFromChannels([sine], 48000);
  assert.equal(f.length, 20);
  for (const v of f) assert.ok(Math.abs(v - 0.5) < 0.01);
  const left = new Float32Array(2000).fill(1000 / 32768);
  const right = Float32Array.from({ length: 2000 }, (_, i) => (i < 800 ? 0.5 : -0.25));
  assert.deepEqual(Array.from(W.framesFromChannels([left, right], 16000)), [0.5, 0.25, 0.25]);
  assert.equal(W.framesFromChannels([new Float32Array(300).fill(0.9)], 16000).length, 0);
});

test('Live-Pegel folgt dem Mikrofon', () => {
  assert.equal(W.liveLevel(0), 0);
  assert.equal(W.liveLevel(dbToAmp(-60)), 0);
  assert.equal(W.liveLevel(dbToAmp(-1)), 1);
  const steps = [];
  for (let db = -56; db <= -2; db += 2) steps.push(W.liveLevel(dbToAmp(db)));
  assert.ok(steps.every((v, i) => i === 0 || v > steps[i - 1]));
  assert.ok(W.liveLevel(dbToAmp(-12)) < 0.8);
});

test('Base64 hin und zurück', () => {
  const bytes = Uint8Array.from({ length: 64 }, (_, i) => (i * 37) % 256);
  assert.deepEqual(W.fromBase64(W.toBase64(bytes)), bytes);
  assert.equal(W.fromBase64('%%%'), null);
  assert.equal(W.fromBase64(null), null);
});
