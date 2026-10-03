'use strict';

// Runde Profilbilder für Benachrichtigungen (src/main/notifyicon.js) mit nachgebautem nativeImage.
const test = require('node:test');
const assert = require('node:assert/strict');
const { NotificationIcons, circleMask, SIZE } = require('../src/main/notifyicon');

const alpha = (pixels, width, x, y) => pixels[(y * width + x) * 4 + 3];

test('Kreis: Ecken durchsichtig, Mitte unverändert, Rand geglättet', () => {
  const w = 16;
  const pixels = Buffer.alloc(w * w * 4, 200);
  circleMask(pixels, w, w);
  for (const [x, y] of [
    [0, 0],
    [w - 1, 0],
    [0, w - 1],
    [w - 1, w - 1],
  ]) {
    assert.equal(alpha(pixels, w, x, y), 0, `Ecke ${x},${y}`);
    assert.deepEqual([...pixels.subarray((y * w + x) * 4, (y * w + x) * 4 + 3)], [0, 0, 0], 'vormultipliziert: auch die Farbe 0');
  }
  assert.equal(alpha(pixels, w, 8, 8), 200);
  assert.equal(alpha(pixels, w, 7, 7), 200);
  // Mitte der Kanten liegt im Kreis.
  assert.ok(alpha(pixels, w, 0, 8) > 150, `linker Rand ${alpha(pixels, w, 0, 8)}`);
  // Auf der Diagonalen dazwischen: teilweise bedeckt.
  const edge = alpha(pixels, w, 2, 2);
  assert.ok(edge > 0 && edge < 200, `Diagonale ${edge}`);
  // Symmetrisch.
  for (let y = 0; y < w; y++) for (let x = 0; x < w; x++) assert.equal(alpha(pixels, w, x, y), alpha(pixels, w, w - 1 - x, y));
});

/** Nachgebautes nativeImage: merkt sich Zuschnitt und Größe; „kaputt“ lässt sich nicht lesen. */
function fakeNative() {
  const log = { crops: [], resizes: [], bitmaps: [] };
  const image = (width, height, empty = false) => ({
    isEmpty: () => empty,
    getSize: () => ({ width, height }),
    crop(rect) {
      log.crops.push(rect);
      return image(rect.width, rect.height);
    },
    resize({ width: w, height: h }) {
      log.resizes.push([w, h]);
      return image(w, h);
    },
    toBitmap: () => Buffer.alloc(width * height * 4, 255),
  });
  const nativeImage = {
    createFromBuffer: (bytes) => (bytes.toString() === 'kaputt' ? image(0, 0, true) : image(200, 100)),
    createFromBitmap(pixels, size) {
      log.bitmaps.push(size);
      return { round: true, pixels, size };
    },
  };
  return { nativeImage, log };
}

const reply = (text) => ({ data: Buffer.from(text).toString('base64'), mime: 'image/jpeg' });

test('Profilbild: mittig quadratisch zugeschnitten, verkleinert, rund; danach aus dem Zwischenspeicher', async () => {
  const { nativeImage, log } = fakeNative();
  const asked = [];
  const icons = new NotificationIcons({ nativeImage, request: async (id) => (asked.push(id), reply('jpeg')), fallback: 'icon.png' });
  const icon = await icons.get('anna.jpg');
  assert.equal(icon.round, true);
  assert.deepEqual(log.crops, [{ x: 50, y: 0, width: 100, height: 100 }]);
  assert.deepEqual(log.resizes, [[SIZE, SIZE]]);
  assert.deepEqual(log.bitmaps, [{ width: SIZE, height: SIZE }]);
  assert.equal(alpha(icon.pixels, SIZE, 0, 0), 0, 'Ecke durchsichtig');
  assert.equal(alpha(icon.pixels, SIZE, SIZE / 2, SIZE / 2), 255, 'Mitte deckend');
  assert.equal(await icons.get('anna.jpg'), icon);
  assert.deepEqual(asked, ['anna.jpg'], 'nur einmal beim Handy gefragt');
});

test('Ohne Profilbild, nicht verbunden, Fehler oder unlesbar: Symbol von MeshUp', async () => {
  const { nativeImage } = fakeNative();
  let calls = 0;
  const icons = new NotificationIcons({
    nativeImage,
    request: (id) => {
      calls++;
      if (id === 'weg.jpg') return null;
      if (id === 'fehler.jpg') return Promise.reject(new Error('Datei weg'));
      if (id === 'leer.jpg') return Promise.resolve({});
      return Promise.resolve(reply('kaputt'));
    },
    fallback: 'icon.png',
  });
  assert.equal(await icons.get(null), 'icon.png');
  assert.equal(await icons.get(''), 'icon.png');
  assert.equal(calls, 0, 'ohne ID keine Anfrage');
  for (const id of ['weg.jpg', 'fehler.jpg', 'leer.jpg', 'kaputt.jpg']) assert.equal(await icons.get(id), 'icon.png', id);
  // Fehlgeschlagenes wird beim nächsten Mal neu versucht.
  await icons.get('kaputt.jpg');
  assert.equal(calls, 5);
});

test('Langsames Handy: Benachrichtigung wartet nicht, das Bild hat dann die nächste', async () => {
  const { nativeImage } = fakeNative();
  let release;
  let calls = 0;
  const icons = new NotificationIcons({
    nativeImage,
    request: () => {
      calls++;
      return new Promise((resolve) => {
        release = () => resolve(reply('jpeg'));
      });
    },
    fallback: 'icon.png',
    timeoutMs: 20,
  });
  assert.equal(await icons.get('ben.jpg'), 'icon.png');
  release();
  await new Promise((resolve) => setTimeout(resolve, 5));
  const icon = await icons.get('ben.jpg');
  assert.equal(icon.round, true);
  assert.equal(calls, 1);
});

test('Neue Verbindung leert den Zwischenspeicher; höchstens max Bilder', async () => {
  const { nativeImage } = fakeNative();
  const asked = [];
  const icons = new NotificationIcons({ nativeImage, request: async (id) => (asked.push(id), reply('jpeg')), fallback: 'icon.png', max: 2 });
  await icons.get('a.jpg');
  await icons.get('b.jpg');
  await icons.get('c.jpg');
  assert.equal(icons.cache.size, 2);
  assert.ok(!icons.cache.has('a.jpg'), 'das älteste fliegt raus');
  icons.clear();
  await icons.get('b.jpg');
  assert.deepEqual(asked, ['a.jpg', 'b.jpg', 'c.jpg', 'b.jpg']);
});
