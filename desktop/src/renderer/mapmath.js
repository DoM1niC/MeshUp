'use strict';

/*
 * Rechnung der Karte am Computer (map.js) wie location.MapTiles und ui.location.OsmMap in der App: Web-Mercator mit
 * 256-px-Kacheln, stufenloser Zoom (gezeichnet mit den Kacheln der nächsten ganzen Stufe, passend skaliert), Einpassen
 * mehrerer Punkte, Verschieben um Bildschirmpixel, Zoomen um einen festen Punkt, Entfernungen wie in der App.
 *
 * Eine Kamera ist {lat, lon, zoom}; Bildschirmkoordinaten zählen ab der linken oberen Ecke der Karte.
 *
 * Läuft in der Oberfläche (window.MeshMapMath) und unter Node (test/mapmath.test.js).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshMapMath = api;
})(globalThis, () => {
  const TILE = 256;
  /** Höchste Stufe der OSM-Kacheln; weiter hinein wird die letzte vergrößert (wie osmdroid). */
  const TILE_MAX_ZOOM = 19;
  /** Grenzen der Kamera und des Einpassens wie OsmMapState in der App. */
  const MIN_ZOOM = 3;
  const MAX_ZOOM = 19;
  const FIT_MAX_ZOOM = 16.5;
  const FOCUS_ZOOM = 16;
  /** Beim Öffnen einer Standort-Nachricht: wer weiter weg ist, bleibt erst einmal außerhalb des Ausschnitts. */
  const NEARBY_FIT_M = 50000;
  /** Ohne jeden Standort: Deutschland. */
  const FALLBACK = Object.freeze({ lat: 51.1657, lon: 10.4515, zoom: 5 });
  const MAX_LATITUDE = 85.05112878;
  const EARTH_RADIUS_M = 6371008.8;
  const EQUATOR_M = 40075016.686;

  const clampLat = (lat) => Math.min(MAX_LATITUDE, Math.max(-MAX_LATITUDE, lat));
  const clampZoom = (z) => Math.min(MAX_ZOOM, Math.max(MIN_ZOOM, z));

  /** Längengrad in [-180, 180). */
  function wrapLon(lon) {
    return ((((lon + 180) % 360) + 360) % 360) - 180;
  }

  /** Weltkoordinate 0…1 (Westen → Osten bzw. Norden → Süden). */
  function unitX(lon) {
    return (wrapLon(lon) + 180) / 360;
  }

  function unitY(lat) {
    const s = Math.sin((clampLat(lat) * Math.PI) / 180);
    return Math.min(1, Math.max(0, 0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI)));
  }

  function unitToLat(y) {
    return (Math.atan(Math.sinh(Math.PI * (1 - 2 * Math.min(1, Math.max(0, y))))) * 180) / Math.PI;
  }

  function unitToLon(x) {
    return wrapLon(x * 360 - 180);
  }

  /** Kantenlänge der Weltkarte in Pixeln bei [zoom]. */
  function worldSize(zoom) {
    return TILE * 2 ** zoom;
  }

  /**
   * Punkt ([lat], [lon]) auf dem Bildschirm (Karte [w] × [h]) – über die Datumsgrenze hinweg an der näheren Stelle.
   */
  function toScreen(cam, w, h, lat, lon) {
    const world = worldSize(cam.zoom);
    let dx = (unitX(lon) - unitX(cam.lon)) * world;
    if (dx > world / 2) dx -= world;
    else if (dx < -world / 2) dx += world;
    return { x: w / 2 + dx, y: h / 2 + (unitY(lat) - unitY(cam.lat)) * world };
  }

  /** Was unter dem Bildschirmpunkt ([x], [y]) liegt. */
  function fromScreen(cam, w, h, x, y) {
    const world = worldSize(cam.zoom);
    return { lat: unitToLat(unitY(cam.lat) + (y - h / 2) / world), lon: unitToLon(unitX(cam.lon) + (x - w / 2) / world) };
  }

  /** Dieselbe Kamera, um [dx] × [dy] Bildschirmpixel verschoben (positiv: nach Osten bzw. Süden) – wie MapTiles.shift. */
  function shift(cam, dx, dy) {
    const world = worldSize(cam.zoom);
    return { lat: unitToLat(unitY(cam.lat) + dy / world), lon: unitToLon(unitX(cam.lon) + dx / world), zoom: cam.zoom };
  }

  /** Auf [zoom] zoomen, sodass der Bildschirmpunkt ([px], [py]) an seiner Stelle bleibt (Mausrad, Doppelklick). */
  function zoomAround(cam, w, h, px, py, zoom) {
    const z = clampZoom(zoom);
    const at = fromScreen(cam, w, h, px, py);
    const world = worldSize(z);
    return { lat: unitToLat(unitY(at.lat) - (py - h / 2) / world), lon: unitToLon(unitX(at.lon) - (px - w / 2) / world), zoom: z };
  }

  /**
   * Kamera, bei der alle [points] ({lat, lon}) in eine Fläche [w] × [h] passen – wie MapTiles.fit: Zoom höchstens
   * [maxZoom], mindestens [minZoom]. null ohne Punkte bzw. Fläche.
   */
  function fit(points, w, h, minZoom = MIN_ZOOM, maxZoom = FIT_MAX_ZOOM) {
    if (!points.length || w <= 0 || h <= 0) return null;
    const xs = points.map((p) => unitX(p.lon));
    const ys = points.map((p) => unitY(p.lat));
    const dx = Math.max(...xs) - Math.min(...xs);
    const dy = Math.max(...ys) - Math.min(...ys);
    const zx = dx > 0 ? Math.log2(w / (dx * TILE)) : Infinity;
    const zy = dy > 0 ? Math.log2(h / (dy * TILE)) : Infinity;
    const zoom = Math.max(minZoom, Math.min(zx, zy, maxZoom));
    return { lat: unitToLat((Math.max(...ys) + Math.min(...ys)) / 2), lon: unitToLon((Math.max(...xs) + Math.min(...xs)) / 2), zoom };
  }

  /**
   * Kacheln, die die Karte [w] × [h] bei [cam] zeigt: Stufe [z] (die nächste ganze, höchstens 19), Maßstab [scale] und je
   * Kachel {key, x (umgebrochen), y, left, top, size} in Bildschirmpixeln. Jenseits der Grenzbreite gibt es keine.
   */
  function tiles(cam, w, h) {
    const z = Math.max(0, Math.min(TILE_MAX_ZOOM, Math.round(cam.zoom)));
    const scale = 2 ** (cam.zoom - z);
    const size = TILE * scale;
    const count = 2 ** z;
    const cx = unitX(cam.lon) * count * TILE * scale;
    const cy = unitY(cam.lat) * count * TILE * scale;
    const left = cx - w / 2;
    const top = cy - h / 2;
    const out = [];
    for (let ty = Math.floor(top / size); ty <= Math.floor((top + h - 1) / size); ty++) {
      if (ty < 0 || ty >= count) continue;
      for (let tx = Math.floor(left / size); tx <= Math.floor((left + w - 1) / size); tx++) {
        const x = ((tx % count) + count) % count;
        out.push({ key: `${z}/${x}/${ty}`, z, x, y: ty, left: tx * size - left, top: ty * size - top, size });
      }
    }
    return { z, scale, tiles: out };
  }

  /** Meter je Bildschirmpixel bei [lat] und [zoom]. */
  function metersPerPixel(lat, zoom) {
    return (EQUATOR_M * Math.cos((clampLat(lat) * Math.PI) / 180)) / worldSize(zoom);
  }

  /** Entfernung in Metern wie distanceMeters in der App (Haversine). */
  function distanceMeters(lat1, lon1, lat2, lon2) {
    const rad = Math.PI / 180;
    const p1 = lat1 * rad;
    const p2 = lat2 * rad;
    const dp = p2 - p1;
    const dl = (lon2 - lon1) * rad;
    const a = Math.sin(dp / 2) ** 2 + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) ** 2;
    return 2 * EARTH_RADIUS_M * Math.asin(Math.sqrt(Math.min(1, a)));
  }

  /** „40 m“, „350 m“, „1,2 km“ bzw. „1.2 km“, „12 km“ – grob gerundet wie formatDistance in der App. */
  function formatDistance(meters, locale = 'de') {
    const m = Math.max(0, meters);
    if (m < 95) return `${Math.max(10, Math.round(m / 10) * 10)} m`;
    if (m < 975) return `${Math.round(m / 50) * 50} m`;
    if (m < 9950) return `${(m / 1000).toLocaleString(locale, { minimumFractionDigits: 1, maximumFractionDigits: 1 })} km`;
    return `${Math.round(m / 1000)} km`;
  }

  /** Kamera zwischen [a] und [b] beim Anteil [t] (0…1) – auf dem kürzeren Weg über die Datumsgrenze. */
  function between(a, b, t) {
    let dx = unitX(b.lon) - unitX(a.lon);
    if (dx > 0.5) dx -= 1;
    else if (dx < -0.5) dx += 1;
    return { lat: unitToLat(unitY(a.lat) + (unitY(b.lat) - unitY(a.lat)) * t), lon: unitToLon(unitX(a.lon) + dx * t), zoom: a.zoom + (b.zoom - a.zoom) * t };
  }

  return Object.freeze({
    TILE, TILE_MAX_ZOOM, MIN_ZOOM, MAX_ZOOM, FIT_MAX_ZOOM, FOCUS_ZOOM, NEARBY_FIT_M, FALLBACK, clampZoom, wrapLon, unitX, unitY,
    unitToLat, unitToLon, worldSize, toScreen, fromScreen, shift, zoomAround, fit, tiles, metersPerPixel, distanceMeters,
    formatDistance, between,
  });
});
