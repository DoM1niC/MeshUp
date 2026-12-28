'use strict';

// Sticker am Computer (renderer/stickermask.js): Ein- und Ausgaben der Modelle, die Automatik beim Freistellen (Flächen,
// Saatpunkte, IoU, Rückfall), Einpassen, Rand, Pinsel, Suche – und einmal die echten Modelle (ONNX Runtime unter Node) an
// einem gemalten Bild.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const M = require('../src/renderer/stickermask');

const MODELS_DIR = path.join(__dirname, '..', 'src', 'renderer');

/** Fläche w × h: 1, wo inside(x, y). */
function maskOf(w, h, inside, Type = Uint8ClampedArray, on = 255) {
  const a = new Type(w * h);
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) a[y * w + x] = inside(x, y) ? on : 0;
  return a;
}

/** Bild size × size (RGBA): rote Scheibe (Mitte cx, cy; Radius r) auf grauem Grund. */
function disc(size, cx, cy, r) {
  const rgba = new Uint8ClampedArray(size * size * 4);
  for (let y = 0; y < size; y++) {
    for (let x = 0; x < size; x++) rgba.set((x - cx) ** 2 + (y - cy) ** 2 < r * r ? [220, 30, 30, 255] : [128, 128, 128, 255], (y * size + x) * 4);
  }
  return rgba;
}

test('Modelle an einer Stelle: U²-Netp 320 (RGB/255, mean/std) und MagicTouch 512 (RGB/255 + Tipp-Ebene), beide im Repo', () => {
  const { saliency, touch } = M.MODELS;
  assert.ok(Object.isFrozen(M.MODELS) && Object.isFrozen(saliency) && Object.isFrozen(M.AUTO));
  for (const m of [saliency, touch]) assert.ok(fs.existsSync(path.join(MODELS_DIR, m.file)), `${m.file} liegt in src/renderer`);
  assert.equal(saliency.size, 320);
  assert.equal(touch.size, 512);
  // U²-Netp: nicht durch den größten Wert teilen – durch 255, dann (x − mean)/std, Ebenen nacheinander (NCHW).
  const small = { ...saliency, size: 2 };
  const rgba = new Uint8ClampedArray([200, 100, 0, 255, 100, 50, 0, 255, 0, 0, 0, 255, 255, 255, 255, 255]);
  const x = M.inputTensor(rgba, small);
  assert.equal(x.length, 12);
  assert.ok(Math.abs(x[0] - (200 / 255 - 0.485) / 0.229) < 1e-6);
  assert.ok(Math.abs(x[4] - (100 / 255 - 0.456) / 0.224) < 1e-6, 'G des ersten Pixels in der zweiten Ebene');
  assert.throws(() => M.inputTensor(new Uint8ClampedArray(4), small));
  // MagicTouch: RGB/255 ohne Normierung, vierte Ebene 1 im Kreis (Radius 5) um den Tipp.
  const y = M.inputTensor(new Uint8ClampedArray(512 * 512 * 4).fill(255), touch, { x: 0.5, y: 0.25 });
  const n = 512 * 512;
  assert.equal(y.length, 4 * n);
  assert.equal(y[0], 1);
  assert.equal(y[3 * n + 128 * 512 + 256], 1, 'Mitte des Tipps');
  assert.equal(y[3 * n + 128 * 512 + 262], 0, '6 Pixel daneben nicht mehr');
  let ones = 0;
  for (let i = 3 * n; i < 4 * n; i++) ones += y[i];
  assert.ok(ones > 60 && ones < 100, `Kreisfläche ≈ π·5² (${ones})`);
  assert.equal(M.inputTensor(new Uint8ClampedArray(512 * 512 * 4), touch).slice(3 * n).some((v) => v), false, 'ohne Tipp leer');
});

test('Masken: auf 0…1 begrenzt, bilinear vergrößert, Deckkraft linear zwischen den Kanten', () => {
  assert.deepEqual([...M.maskOf(new Float32Array([-0.1, 0.5, 1.2]))], [0, 0.5, 1]);
  const big = M.resizeMask(new Float32Array([0, 1, 0, 1]), 2, 2, 4, 4);
  assert.equal(big[0], 0);
  assert.equal(big[3], 1);
  assert.ok(big[1] > 0 && big[1] < 1, 'dazwischen weich');
  const a = M.alphaOf(new Float32Array([0, 0.03, 0.5, 0.97, 1]));
  assert.deepEqual([a[0], a[1], a[3], a[4]], [0, 0, 255, 255]);
  assert.equal(a[2], 128);
});

test('Automatik, Flächen: über 0,5, groß genug (2 % bzw. 15 % der größten), höchstens drei, größte zuerst', () => {
  const S = 320;
  // Große (100 × 100), mittlere (60 × 60), Krümel (10 × 10), zwei weitere mittlere (50 × 50) – nur drei bleiben.
  const boxes = [
    [10, 10, 100, 100],
    [150, 10, 60, 60],
    [250, 250, 10, 10],
    [10, 200, 50, 50],
    [150, 200, 50, 50],
  ];
  const p = maskOf(S, S, (x, y) => boxes.some(([bx, by, bw, bh]) => x >= bx && x < bx + bw && y >= by && y < by + bh), Float32Array, 0.9);
  const list = M.parts(p, S);
  assert.deepEqual(list.map((x) => x.area), [10000, 3600, 2500]);
  assert.equal(list[0].mask[50 * S + 50], 1);
  assert.equal(list[0].mask[20 * S + 160], 0, 'nur die eigene Fläche');
  assert.deepEqual(M.parts(new Float32Array(S * S).fill(0.5), S), [], 'genau 0,5 zählt nicht');
});

test('Automatik, Saatpunkte: Mitte der Fläche, dann außerhalb des gesperrten Kreises; der Bildrand ist Hintergrund', () => {
  const w = 100;
  const h = 40;
  // Waagerechter Balken bis an den linken Rand: die Mitte liegt nicht am Rand.
  const bar = maskOf(w, h, (x, y) => x < 90 && y >= 10 && y < 30, Uint8Array, 1);
  const seeds = M.seedPoints(bar, w, h, 3, 0.35);
  assert.equal(seeds.length, 3);
  for (const s of seeds) assert.ok(Math.abs(s.y - 20 / h) < 0.03, 'in der Mitte des Balkens');
  // Auf dem flachen Rücken der Abstände gilt der erste Höchstwert (wie argmax) – zehn Pixel vom Bildrand, nicht am Rand.
  assert.equal(seeds[0].x * w, 9.5);
  const r = 0.35 * Math.sqrt(90 * 20);
  for (let i = 1; i < seeds.length; i++) assert.ok(Math.abs(seeds[i].x - seeds[0].x) * w > r - 1, 'außerhalb des gesperrten Kreises');
  assert.deepEqual(M.seedPoints(new Uint8Array(w * h), w, h), [], 'leere Fläche: keine');
  // Ein einzelnes Pixel: nur ein Punkt (danach ist nichts mehr übrig).
  assert.deepEqual(M.seedPoints(maskOf(w, h, (x, y) => x === 50 && y === 5, Uint8Array, 1), w, h), [{ x: 50.5 / w, y: 5.5 / h }]);
});

test('Automatik: beste IoU je Fläche aus MagicTouch, sonst die Maske von U²-Netp; ohne Flächen U²-Netp', async () => {
  const S = 320;
  const T = 512;
  const inside = (x, y, size) => (x / size - 0.5) ** 2 + (y / size - 0.5) ** 2 < 0.3 ** 2;
  const p = maskOf(S, S, (x, y) => inside(x, y, S), Float32Array, 0.8);
  // MagicTouch trifft (am ersten Punkt) die Scheibe.
  const asked = [];
  const good = await M.autoMask(p, async (seed) => {
    asked.push(seed);
    return maskOf(T, T, (x, y) => inside(x, y, T), Float32Array, 0.95);
  });
  assert.equal(good.size, T);
  assert.equal(good.parts.length, 1);
  assert.equal(good.parts[0].used, 'touch');
  assert.ok(good.parts[0].iou > 0.95);
  assert.ok(Math.abs(asked[0].x - 0.5) < 0.01 && Math.abs(asked[0].y - 0.5) < 0.01, 'erster Saatpunkt in der Mitte');
  assert.ok(Math.abs(good.mask[256 * T + 256] - 0.95) < 1e-6);
  // MagicTouch daneben: Rückfall auf U²-Netp in der (vergrößerten) Fläche.
  const bad = await M.autoMask(p, async () => maskOf(T, T, (x, y) => x < 40 && y < 40, Float32Array, 1));
  assert.equal(bad.parts[0].used, 'saliency');
  assert.ok(bad.parts[0].iou < 0.5);
  assert.ok(Math.abs(bad.mask[256 * T + 256] - 0.8) < 1e-6);
  assert.equal(bad.mask[10 * T + 10], 0, 'nichts außerhalb der Fläche');
  // MagicTouch fehlt: nur U²-Netp.
  assert.equal((await M.autoMask(p, null)).parts[0].used, 'saliency');
  // Kein Motiv: die Maske von U²-Netp selbst (320).
  const none = await M.autoMask(new Float32Array(S * S).fill(0.2), async () => assert.fail('nicht gefragt'));
  assert.equal(none.size, S);
  assert.ok(Math.abs(none.mask[0] - 0.2) < 1e-6);
  assert.equal(M.iou(new Uint8Array([1, 1, 0, 0]), new Uint8Array([0, 1, 1, 0])), 1 / 3);
  assert.deepEqual([...M.dilate(new Uint8Array([0, 0, 0, 0, 1, 0, 0, 0, 0]), 3, 3, 1)], [0, 1, 0, 1, 1, 1, 0, 1, 0], 'Kreuz, keine Ecken');
});

test('Einpassen: Motiv finden, in 512 × 512 mit Rand mittig, auch im Zuschnitt', () => {
  const w = 100;
  const h = 80;
  const alpha = maskOf(w, h, (x, y) => x >= 10 && x < 30 && y >= 20 && y < 60);
  assert.deepEqual(M.bounds(alpha, w, h), { x: 10, y: 20, w: 20, h: 40 });
  assert.deepEqual(M.bounds(alpha, w, h, 8, { x: 20, y: 0, w: 50, h: 80 }), { x: 20, y: 20, w: 10, h: 40 });
  assert.equal(M.bounds(alpha, w, h, 8, { x: 50, y: 0, w: 50, h: 80 }), null);
  const p = M.place({ x: 10, y: 20, w: 20, h: 40 });
  assert.equal(p.h, 512 - 2 * M.MARGIN, 'hoch: füllt die Höhe');
  assert.equal(p.w, p.h / 2);
  assert.equal(p.x, (512 - p.w) / 2);
  assert.equal(p.y, M.MARGIN);
  assert.equal(M.components(maskOf(w, h, (x) => x < 5 || x > 90), w, h).count, 2);
});

test('Weißer Rand: Abstand zum Motiv, rund und geglättet', () => {
  const w = 40;
  const h = 40;
  const alpha = maskOf(w, h, (x, y) => x === 20 && y === 20);
  const d2 = M.distance2(alpha, w, h);
  assert.equal(d2[20 * w + 20], 0);
  assert.equal(d2[20 * w + 25], 25);
  assert.equal(d2[23 * w + 24], 25);
  const ring = M.outline(alpha, w, h, 5);
  assert.equal(ring[20 * w + 24], 255);
  assert.equal(ring[20 * w + 30], 0);
  assert.ok(ring[24 * w + 24] < 255, 'Ecke (Abstand 5,66) weich bzw. draußen');
  assert.ok(M.outline(new Uint8ClampedArray(w * h), w, h, 5).every((v) => v === 0), 'ohne Motiv kein Rand');
});

test('Pinsel: Radierer macht durchsichtig, Wiederherstellen holt das Original zurück, Striche ohne Lücken', () => {
  const w = 50;
  const h = 20;
  const base = new Uint8ClampedArray(w * h).fill(255);
  base[10 * w + 40] = 128; // halb durchsichtig im Original (PNG)
  const alpha = base.slice();
  assert.ok(M.stroke(alpha, base, w, h, 5, 10, 45, 10, 3, true));
  for (let x = 5; x <= 45; x++) assert.equal(alpha[10 * w + x], 0, `Lücke bei ${x}`);
  assert.equal(alpha[2 * w + 20], 255, 'außerhalb unberührt');
  assert.ok(M.stroke(alpha, base, w, h, 5, 10, 45, 10, 3, false));
  assert.equal(alpha[10 * w + 20], 255);
  assert.equal(alpha[10 * w + 40], 128, 'nur bis zum Original');
  assert.equal(M.brush(alpha, base, w, h, 20, 10, 3, false), false, 'nichts mehr zu tun');
});

test('Suche: nach Emoji (ohne Varianten und Hautfarbe) und nach Wörtern über die Emoji-Suche, ohne doppelte', () => {
  const recent = [{ id: 'a', emoji: '😂' }, { id: 'b', emoji: '❤️' }];
  const favorites = [{ id: 'b', emoji: '❤️' }, { id: 'c', emoji: '👍🏽' }, { id: 'd', emoji: null }];
  const pack = [{ id: 'e', emoji: '❤😍' }, { id: 'f', emoji: '🐶' }];
  const ids = (list) => list.map((s) => s.id);
  assert.deepEqual(ids(M.searchStickers([recent, favorites, pack], '❤')), ['b', 'e']);
  assert.deepEqual(ids(M.searchStickers([recent, favorites, pack], '👍')), ['c']);
  const words = { liebe: ['😍', '❤️'], hund: ['🐶'] };
  assert.deepEqual(ids(M.searchStickers([recent, favorites, pack], 'liebe', (q) => words[q] || [])), ['e', 'b'], 'bester Treffer zuerst');
  assert.deepEqual(M.searchStickers([recent], '  '), []);
  assert.deepEqual(M.searchStickers([recent], 'xyz', () => []), []);
  assert.ok(M.hasEmoji('ich ❤️ dich') && !M.hasEmoji('Herz'));
  assert.ok(M.isGzip(new Uint8Array([0x1f, 0x8b, 8])) && !M.isGzip(new TextEncoder().encode('{"v":"5"}')));
});

// Die Modelle des Repos wirklich laufen lassen (ONNX Runtime Web unter Node, ein Thread – wie im Browser): eine rote Scheibe
// auf grauem Grund ist das Motiv, für U²-Netp, für MagicTouch am Tipp und für die ganze Automatik.
test('Freistellen mit den echten Modellen: Scheibe deckend, Grund durchsichtig', async () => {
  const ort = require('onnxruntime-web');
  ort.env.wasm.numThreads = 1;
  ort.env.logLevel = 'error';
  const sessions = {};
  for (const [name, m] of Object.entries(M.MODELS)) sessions[name] = await ort.InferenceSession.create(fs.readFileSync(path.join(MODELS_DIR, m.file)), { executionProviders: ['wasm'] });
  const run = async (name, rgba, tap = null) => {
    const m = M.MODELS[name];
    const s = sessions[name];
    const out = await s.run({ [s.inputNames[0]]: new ort.Tensor('float32', M.inputTensor(rgba, m, tap), [1, m.prior ? 4 : 3, m.size, m.size]) });
    const t = out[s.outputNames[m.output]];
    assert.deepEqual(t.dims.slice(-2), [m.size, m.size]);
    return M.maskOf(t.data);
  };
  try {
    const p = await run('saliency', disc(320, 160, 160, 90));
    assert.ok(p[160 * 320 + 160] > 0.9, `U²-Netp: Mitte (${p[160 * 320 + 160]})`);
    assert.ok(p[5 * 320 + 5] < 0.1, 'U²-Netp: Ecke');
    const big = disc(512, 256, 256, 144);
    const touch = await run('touch', big, { x: 0.5, y: 0.5 });
    assert.ok(touch[256 * 512 + 256] > 0.9, `MagicTouch: am Tipp (${touch[256 * 512 + 256]})`);
    assert.ok(touch[8 * 512 + 8] < 0.1, 'MagicTouch: Ecke');
    const auto = await M.autoMask(p, (seed) => run('touch', big, seed));
    assert.equal(auto.parts.length, 1);
    assert.equal(auto.parts[0].used, 'touch', JSON.stringify(auto.parts));
    const alpha = M.alphaOf(M.resizeMask(auto.mask, auto.size, auto.size, 200, 200));
    assert.ok(alpha[100 * 200 + 100] > 230 && alpha[3 * 200 + 3] < 20);
    assert.equal(M.components(alpha, 200, 200).count, 1);
  } finally {
    for (const s of Object.values(sessions)) await s.release();
  }
});

test('Lottie-Sticker entpacken: höchstens so viel wie erlaubt (Zip-Bombe eines Fremden)', async () => {
  const zlib = require('node:zlib');
  const small = Buffer.from('{"v":"5.7","layers":[]}');
  assert.equal(Buffer.from(await M.gunzip(zlib.gzipSync(small))).toString(), small.toString());
  // 64 MB Nullen sind gepackt 64 KB.
  const bomb = zlib.gzipSync(Buffer.alloc(64 * 1024 * 1024));
  assert.ok(bomb.length < 100 * 1024);
  await assert.rejects(M.gunzip(bomb), /zu groß/);
  await assert.rejects(M.gunzip(zlib.gzipSync(Buffer.alloc(1001)), 1000), /zu groß/);
  assert.equal((await M.gunzip(zlib.gzipSync(Buffer.alloc(1000)), 1000)).length, 1000);
  await assert.rejects(M.gunzip(Buffer.from([0x1f, 0x8b, 0, 0])), 'kaputt: ein Fehler, kein Hängen');
});
