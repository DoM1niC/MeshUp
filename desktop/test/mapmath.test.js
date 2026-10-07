'use strict';

// Rechnung der Karte am Computer (src/renderer/mapmath.js) – wie location.MapTiles und ui.location.OsmMap in der App.
const test = require('node:test');
const assert = require('node:assert/strict');
const M = require('../src/renderer/mapmath');

const near = (a, b, eps = 1e-6) => Math.abs(a - b) <= eps;

test('Mercator hin und zurück, Datumsgrenze', () => {
  for (const [lat, lon] of [[52.52, 13.405], [-33.86, 151.21], [0, -179.9], [70, 179.99]]) {
    assert.ok(near(M.unitToLat(M.unitY(lat)), lat, 1e-9), `${lat}`);
    assert.ok(near(M.unitToLon(M.unitX(lon)), lon, 1e-9), `${lon}`);
  }
  assert.equal(M.wrapLon(190), -170);
  assert.equal(M.wrapLon(-180), -180);
  // Pole: an der Grenzbreite bleibt die Weltkarte quadratisch.
  assert.equal(M.unitY(90), 0);
  assert.equal(M.unitY(-90), 1);
});

test('Bildschirm: Mitte ist die Kamera, verschieben und zurückrechnen', () => {
  const cam = { lat: 52.52, lon: 13.405, zoom: 12.5 };
  const p = M.toScreen(cam, 800, 600, cam.lat, cam.lon);
  assert.ok(near(p.x, 400) && near(p.y, 300));
  const q = M.toScreen(cam, 800, 600, 52.53, 13.42);
  const back = M.fromScreen(cam, 800, 600, q.x, q.y);
  assert.ok(near(back.lat, 52.53, 1e-9) && near(back.lon, 13.42, 1e-9));
  // Um 100 px nach Osten verschoben: Der Punkt, der dort lag, ist jetzt in der Mitte.
  const east = M.fromScreen(cam, 800, 600, 500, 300);
  const moved = M.shift(cam, 100, 0);
  assert.ok(near(moved.lat, east.lat, 1e-9) && near(moved.lon, east.lon, 1e-9));
  // Über die Datumsgrenze: der nähere Weg.
  const dl = { lat: 0, lon: 179.9, zoom: 10 };
  assert.ok(M.toScreen(dl, 800, 600, 0, -179.9).x > 400);
});

test('Zoomen um einen Punkt: er bleibt an seiner Stelle', () => {
  const cam = { lat: 48.137, lon: 11.575, zoom: 11 };
  const at = M.fromScreen(cam, 900, 700, 120, 610);
  const z = M.zoomAround(cam, 900, 700, 120, 610, 13.25);
  assert.equal(z.zoom, 13.25);
  const p = M.toScreen(z, 900, 700, at.lat, at.lon);
  assert.ok(near(p.x, 120, 1e-6) && near(p.y, 610, 1e-6), JSON.stringify(p));
  // Grenzen wie in der App: 3 … 19.
  assert.equal(M.zoomAround(cam, 900, 700, 0, 0, 30).zoom, 19);
  assert.equal(M.zoomAround(cam, 900, 700, 0, 0, 1).zoom, 3);
});

test('Einpassen wie MapTiles.fit: alle Punkte in der Fläche, höchstens 16,5', () => {
  const pts = [{ lat: 52.5, lon: 13.3 }, { lat: 52.55, lon: 13.5 }];
  const cam = M.fit(pts, 600, 400);
  for (const p of pts) {
    const s = M.toScreen(cam, 600, 400, p.lat, p.lon);
    assert.ok(s.x >= -1e-6 && s.x <= 600 + 1e-6 && s.y >= -1e-6 && s.y <= 400 + 1e-6, JSON.stringify(s));
  }
  // Ein Punkt allein: Straßenebene, nicht unendlich nah.
  assert.equal(M.fit([pts[0]], 600, 400).zoom, M.FIT_MAX_ZOOM);
  assert.equal(M.fit([], 600, 400), null);
  // Weit auseinander: nicht unter Stufe 3.
  assert.equal(M.fit([{ lat: 80, lon: -170 }, { lat: -80, lon: 170 }], 100, 100).zoom, 3);
});

test('Kacheln: nächste ganze Stufe, skaliert, decken die Karte ab, x umgebrochen', () => {
  const cam = { lat: 52.52, lon: 13.405, zoom: 12.4 };
  const t = M.tiles(cam, 800, 600);
  assert.equal(t.z, 12);
  assert.ok(near(t.scale, 2 ** 0.4, 1e-9));
  const minL = Math.min(...t.tiles.map((x) => x.left));
  const minT = Math.min(...t.tiles.map((x) => x.top));
  const maxR = Math.max(...t.tiles.map((x) => x.left + x.size));
  const maxB = Math.max(...t.tiles.map((x) => x.top + x.size));
  assert.ok(minL <= 0 && minT <= 0 && maxR >= 800 && maxB >= 600, JSON.stringify({ minL, minT, maxR, maxB }));
  // Berlin auf Stufe 12 liegt in Kachel 2200/1343.
  assert.ok(t.tiles.some((x) => x.key === '12/2200/1343'));
  // Datumsgrenze: Kacheln von beiden Seiten, x immer 0 … 2^z − 1.
  const w = M.tiles({ lat: 0, lon: 180, zoom: 3 }, 800, 600);
  assert.ok(w.tiles.some((x) => x.x === 0) && w.tiles.some((x) => x.x === 7));
  assert.ok(w.tiles.every((x) => x.x >= 0 && x.x < 8 && x.y >= 0 && x.y < 8));
  // Über Stufe 19 hinaus: Kacheln von 19, vergrößert.
  assert.equal(M.tiles({ lat: 0, lon: 0, zoom: 19 }, 100, 100).z, 19);
});

test('Entfernungen und Text wie in der App', () => {
  // Berlin – München, rund 504 km.
  const d = M.distanceMeters(52.52, 13.405, 48.137, 11.575);
  assert.ok(d > 500000 && d < 508000, String(d));
  assert.equal(M.formatDistance(3), '10 m');
  assert.equal(M.formatDistance(42), '40 m');
  assert.equal(M.formatDistance(330), '350 m');
  assert.equal(M.formatDistance(1234, 'de'), '1,2 km');
  assert.equal(M.formatDistance(1234, 'en'), '1.2 km');
  assert.equal(M.formatDistance(12345), '12 km');
  // Genauigkeitskreis: Meter je Pixel halbieren sich mit jeder Stufe.
  assert.ok(near(M.metersPerPixel(0, 1) / M.metersPerPixel(0, 2), 2, 1e-9));
});

test('Kamera-Übergang: auf dem kürzeren Weg über die Datumsgrenze', () => {
  const a = { lat: 0, lon: 170, zoom: 5 };
  const b = { lat: 10, lon: -170, zoom: 7 };
  const mid = M.between(a, b, 0.5);
  assert.ok(Math.abs(Math.abs(mid.lon) - 180) < 1e-6, String(mid.lon));
  assert.equal(mid.zoom, 6);
  assert.deepEqual(M.between(a, b, 1).zoom, 7);
});
