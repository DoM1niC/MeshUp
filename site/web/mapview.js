/*! MeshUp im Browser 0.1.0+9dfc8bce – nachgeladen */

// ---- src/renderer/mapmath.js ----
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


// ---- src/renderer/map.js ----
'use strict';
/* global api, S, h, icon, t, toast, errorText, overlayRoot, isDark, javaHash, initialsOf, INITIALS_DARK, INITIALS_LIGHT, loadAvatar,
   fmtTime, fmtShort, sameDay, canUse, avatar, closeFloating, LOCALE, MeshMapMath, MeshMapPeople, LIVE */

/*
 * Karte am Computer wie in der App (ui.location.LocationViewScreen; Stufe 24, phonecompat.js „liveMap“): Ein Klick auf
 * einen Standort im Chat öffnet sie, „Live-Standorte“ im Menü zeigt alle, die gerade ihren Standort mit mir teilen.
 *
 *  - Kacheln von OpenStreetMap kommen vom Handy (api.mapTile → „mapTile“); die Oberfläche lädt nichts selbst aus dem
 *    Netz. Im Dunkeln dieselbe Umfärbung wie in der App (Helligkeit umgekehrt, Farbton behalten, abgedunkelt, blaugrau
 *    getönt), im Hellen leicht entsättigt. Sind Kartenausschnitte am Handy aus: neutrales Raster mit Hinweis.
 *  - Nadeln mit Profilbild (bzw. Initialen) in der Akzentfarbe, laufende Live-Standorte mit pulsierendem Ring, Veraltete
 *    und Beendete grau, Genauigkeitskreise, Namensschild über der gewählten; neue Positionen gleiten hin (MarkerOverlay).
 *  - Der eigene Standort als blauer Punkt: der dieses Computers (Browser-Standort, nur nach Erlaubnis, verlässt den
 *    Computer nicht – wie der Gerätestandort in der App), sonst die eigene Freigabe.
 *  - Rechts „Auf der Karte“ mit Status, Entfernung und „Beenden“ für die eigene Freigabe („liveStop“).
 *
 * Verschieben mit der Maus bzw. dem Finger, Zoomen mit dem Mausrad, Doppelklick, zwei Fingern, den Knöpfen und + / −.
 */

const MAPMATH = MeshMapMath;
const PEOPLE = MeshMapPeople;

// Laufende Live-Standorte und die offene Karte: LIVE in maplive.js (immer geladen; diese Datei kommt im Browser nach).

/** Kacheln: „z/x/y“ → Adresse; die zuletzt gebrauchten [TILE_KEEP] bleiben. off = Kartenausschnitte am Handy aus. */
const TILES = { urls: new Map(), failed: new Map(), inflight: new Set(), queue: [], wanted: new Set(), running: 0, off: false };
const TILE_KEEP = 600;
const TILE_PARALLEL = 6;
const TILE_RETRY_MS = 30000;

/** Maße der Nadeln und Punkte in CSS-Pixeln wie MarkerOverlay in der App (dp). */
const PIN = Object.freeze({ R: 21, TAIL: 9, PAD: 7, RING: 3, GAP: 1.5, SELECTED: 1.15, LABEL_MAX: 200, LABEL_SPACE: 40 });
const SELF = Object.freeze({ OUTER: 9.5, INNER: 6.5, TOUCH: 22 });
const PULSE = Object.freeze({ PERIOD: 2400, GROW: 1600, FROM: 6, TO: 34 });
const MOVE_MS = 900;
const MAX_GLIDE_M = 5000;
const CAMERA_MS = 650;
/**
 * Platz beim Einpassen wie OsmMapState.fit: an den Seiten, oben (Nadel samt Namensschild) und unten; rechts dazu die
 * Knopfleiste (.mv-controls, 52 px breit, 16 px vom Rand), damit keine Nadel darunter liegt.
 */
const FIT = Object.freeze({ SIDE: 40, RIGHT: 40 + 68, TOP: 8, BOTTOM: 44 });

// ------------------------------------------------------------------ Kacheln

function tileUrl(key) {
  const url = TILES.urls.get(key);
  if (!url) return null;
  // Zuletzt gebraucht: ans Ende, fliegt zuletzt raus.
  TILES.urls.delete(key);
  TILES.urls.set(key, url);
  return url;
}

/** Diese Kacheln werden gerade gezeigt (die wichtigsten zuerst): fehlende vom Handy holen, andere nicht mehr. */
function wantTiles(keys) {
  TILES.wanted = new Set(keys);
  const now = Date.now();
  TILES.queue = keys.filter((k) => !TILES.urls.has(k) && !TILES.inflight.has(k) && !(now - (TILES.failed.get(k) || 0) < TILE_RETRY_MS));
  pumpTiles();
}

function pumpTiles() {
  while (!TILES.off && TILES.running < TILE_PARALLEL && TILES.queue.length) {
    const key = TILES.queue.shift();
    if (!TILES.wanted.has(key) || TILES.urls.has(key) || TILES.inflight.has(key)) continue;
    TILES.running++;
    TILES.inflight.add(key);
    const [z, x, y] = key.split('/').map(Number);
    api
      .mapTile(z, x, y)
      .then((r) => {
        if (r?.off) {
          TILES.off = true;
          LIVE.view?.invalidate();
        } else if (r?.url) {
          TILES.urls.set(key, r.url);
          TILES.failed.delete(key);
          trimTiles();
          LIVE.view?.invalidate();
        }
      })
      .catch(() => TILES.failed.set(key, Date.now()))
      .finally(() => {
        TILES.running--;
        TILES.inflight.delete(key);
        pumpTiles();
      });
  }
}

function trimTiles() {
  while (TILES.urls.size > TILE_KEEP) {
    const [key, url] = TILES.urls.entries().next().value;
    TILES.urls.delete(key);
    if (url.startsWith('blob:')) URL.revokeObjectURL(url);
  }
}

// ------------------------------------------------------------------ Gesichter und Farben

/** Profilbilder für die Nadeln: avatarId → geladenes Bild (bzw. null, solange es lädt oder fehlt). */
const FACES = new Map();

function faceOf(avatarId, onLoad) {
  if (!avatarId) return null;
  if (!FACES.has(avatarId)) {
    FACES.set(avatarId, null);
    loadAvatar(avatarId)
      ?.then((url) => {
        const img = new Image();
        img.onload = () => {
          FACES.set(avatarId, img);
          onLoad();
        };
        img.src = url;
      })
      .catch(() => {});
  }
  return FACES.get(avatarId);
}

/** Farben wie MapStyle.palette in der App. */
function mapPalette() {
  const dark = isDark();
  const css = getComputedStyle(document.documentElement);
  const v = (name, fallback) => css.getPropertyValue(name).trim() || fallback;
  return {
    dark,
    accent: v('--accent', '#1a73e8'),
    faded: dark ? '#7D8A93' : '#9AA4AB',
    pinFill: dark ? '#263238' : '#ffffff',
    label: v('--raised', dark ? '#2a3136' : '#ffffff'),
    onLabel: v('--text', dark ? '#e9edef' : '#111b21'),
    self: dark ? '#5E9DF8' : '#1A73E8',
    selfRing: '#ffffff',
    shadow: dark ? 'rgba(0, 0, 0, 0.6)' : 'rgba(0, 0, 0, 0.35)',
  };
}

function initialsColors(key, name) {
  const pairs = isDark() ? INITIALS_DARK : INITIALS_LIGHT;
  return pairs[(((javaHash(key || name || '') % pairs.length) + pairs.length) % pairs.length)];
}

/** Tropfenförmige Nadel mit Profilbild, Initialen oder Silhouette – als Bild, gezeichnet in der Pixeldichte [dpr]. */
function renderPin(m, colors, dpr) {
  const r = PIN.R;
  const w = Math.ceil(2 * (r + PIN.PAD));
  const hgt = Math.ceil(2 * r + PIN.TAIL + 2 * PIN.PAD);
  const cx = w / 2;
  const cy = PIN.PAD + r;
  const canvas = document.createElement('canvas');
  canvas.width = Math.ceil(w * dpr);
  canvas.height = Math.ceil(hgt * dpr);
  const g = canvas.getContext('2d');
  g.scale(dpr, dpr);
  // Erst die Form ohne Schatten (Kreis und Spitze in einer Farbe), dann mit Schatten als Ganzes – so gibt es keinen
  // dunkleren Streifen, wo sich die beiden überlappen.
  const shape = document.createElement('canvas');
  shape.width = canvas.width;
  shape.height = canvas.height;
  const s = shape.getContext('2d');
  s.scale(dpr, dpr);
  s.fillStyle = m.faded ? colors.faded : colors.accent;
  s.beginPath();
  s.arc(cx, cy, r, 0, Math.PI * 2);
  s.fill();
  const angle = Math.acos(r / (r + PIN.TAIL));
  const tx = r * Math.sin(angle);
  const ty = r * Math.cos(angle);
  s.beginPath();
  s.moveTo(cx - tx, cy + ty);
  s.lineTo(cx, cy + r + PIN.TAIL);
  s.lineTo(cx + tx, cy + ty);
  s.closePath();
  s.fill();
  g.save();
  g.shadowColor = colors.shadow;
  g.shadowBlur = 2.5 * 2 * dpr;
  g.shadowOffsetY = 1.2 * dpr;
  g.drawImage(shape, 0, 0, w, hgt);
  g.restore();
  g.fillStyle = colors.pinFill;
  g.beginPath();
  g.arc(cx, cy, r - PIN.RING, 0, Math.PI * 2);
  g.fill();
  drawFace(g, m, cx, cy, r - PIN.RING - PIN.GAP);
  return { canvas, w, hgt };
}

function drawFace(g, m, cx, cy, r) {
  g.save();
  g.beginPath();
  g.arc(cx, cy, r, 0, Math.PI * 2);
  g.clip();
  if (m.faded) g.filter = 'grayscale(1)';
  const img = m.face;
  if (img) {
    const scale = (2 * r) / Math.min(img.naturalWidth, img.naturalHeight);
    const iw = img.naturalWidth * scale;
    const ih = img.naturalHeight * scale;
    g.drawImage(img, cx - iw / 2, cy - ih / 2, iw, ih);
    g.restore();
    return;
  }
  const [bg, fg] = m.initials ? initialsColors(m.colorKey, m.title) : [isDark() ? '#3b4a54' : '#dfe5e7', isDark() ? '#aebac1' : '#ffffff'];
  g.fillStyle = bg;
  g.fillRect(cx - r, cy - r, 2 * r, 2 * r);
  g.fillStyle = fg;
  if (m.initials) {
    g.font = `500 ${r * (m.initials.length > 1 ? 0.74 : 0.88)}px Roboto, "Segoe UI", system-ui, sans-serif`;
    g.textAlign = 'center';
    g.textBaseline = 'middle';
    g.fillText(m.initials, cx, cy + r * 0.04);
  } else {
    // Wie der Platzhalter beim Profilbild: Kopf und Schultern.
    g.beginPath();
    g.arc(cx, cy - r * 0.2, r * 0.34, 0, Math.PI * 2);
    g.fill();
    g.beginPath();
    g.ellipse(cx, cy + r * 0.78, r * 0.64, r * 0.52, 0, 0, Math.PI * 2);
    g.fill();
  }
  g.restore();
}

// ------------------------------------------------------------------ Texte

function momentText(time, now) {
  return sameDay(time, now) ? fmtTime.format(time) : `${fmtShort.format(time)} ${fmtTime.format(time)}`;
}

function agoText(ago, now) {
  if (ago.kind === 'now') return t('map_ago_now');
  if (ago.kind === 'min') return t('map_ago_min', { n: ago.n });
  if (ago.kind === 'hours') return t('map_ago_hours', { n: ago.n });
  return momentText(ago.at, now);
}

/** Was unter dem Namen steht – wie statusText in der App. */
function mapStatusText(p, now) {
  const s = PEOPLE.status(p, now);
  switch (s.kind) {
    case 'ownChats':
      return t(s.shares === 1 ? 'map_status_own_chats_one' : 'map_status_own_chats', { n: s.shares, until: fmtTime.format(s.until) });
    case 'own':
      return t('map_status_own', { until: fmtTime.format(s.until) });
    case 'live':
      return t('map_status_live', { until: fmtTime.format(s.until), ago: agoText(s.ago, now) });
    case 'stale':
      return t('map_status_stale', { ago: agoText(s.ago, now) });
    case 'fixed':
      return t('map_status_fixed', { at: momentText(s.at, now) }) + (s.accuracy ? ` · ±${s.accuracy} m` : '');
    default:
      return t('map_status_ended', { at: momentText(s.at, now) });
  }
}

function osmUrl(lat, lon) {
  return `https://www.openstreetmap.org/?mlat=${lat}&mlon=${lon}#map=16/${lat}/${lon}`;
}

// ------------------------------------------------------------------ Ansicht

/**
 * Dunkle Kacheln wie MapStyle.darkTiles in der App: invert + hue-rotate(180°) ist genau die farbtonerhaltende Umkehrung,
 * brightness 0,82 der Faktor k – die Tönung (+14, +20, +28) legt .mv-tint mit „plus-lighter“ obendrauf.
 */
class MapView {
  constructor(focus) {
    this.focus = focus;
    this.cam = null;
    this.w = 0;
    this.h = 0;
    this.dpr = 1;
    this.items = new Map();
    this.markers = [];
    this.people = [];
    this.selectedId = focus ? null : null;
    this.followId = null;
    this.untouched = false;
    this.positioned = false;
    this.firstView = null;
    this.anim = null;
    this.myFix = null;
    this.watch = null;
    this.centerOnMe = false;
    this.frame = 0;
    this.timer = 0;
    this.pins = new Map();
    this.tileEls = new Map();
    this.pointers = new Map();
    this.drag = null;
    this.drawn = [];
    this.colors = mapPalette();
    this.now = Date.now();
  }

  open() {
    LIVE.view?.close();
    LIVE.view = this;
    closeFloating();
    // Kartenausschnitte könnten inzwischen wieder an sein.
    TILES.off = false;
    this.tiles = h('div', { class: 'mv-tiles' });
    this.canvas = h('canvas', { class: 'mv-markers' });
    this.offNote = h('div', { class: 'mv-off', hidden: true }, t('map_tiles_off'));
    this.locate = h('button', { class: 'icon-btn mv-locate', title: t('map_my_location'), 'aria-label': t('map_my_location'), onclick: () => this.myLocation() }, icon('locationSearching'));
    const ctrl = (name, label, fn) => h('button', { class: 'icon-btn', title: label, 'aria-label': label, onclick: fn }, icon(name));
    this.controls = h(
      'div',
      { class: 'mv-controls' },
      ctrl('add', t('map_zoom_in'), () => this.zoomBy(1)),
      ctrl('remove', t('map_zoom_out'), () => this.zoomBy(-1)),
      (this.showAllBtn = ctrl('zoomOutMap', t('map_show_all'), () => this.showAll())),
      this.locate,
    );
    this.surface = h(
      'div',
      { class: 'mv-map', tabindex: '0', 'aria-label': t('map_title_location') },
      h('div', { class: 'mv-layer' }, this.tiles, h('div', { class: 'mv-tint' })),
      this.canvas,
      this.offNote,
      h('button', { class: 'mv-attr', onclick: () => api.openExternal('https://www.openstreetmap.org/copyright') }, t('map_attribution')),
      this.controls,
    );
    this.titleEl = h('div', { class: 'mv-title' });
    this.count = h('span', { class: 'mv-count', hidden: true });
    this.list = h('div', { class: 'mv-list' });
    this.root = h(
      'div',
      { class: 'map-view', role: 'dialog', 'aria-modal': 'true' },
      h('div', { class: 'mv-head' }, h('button', { class: 'icon-btn', title: t('back'), 'aria-label': t('back'), onclick: () => this.close() }, icon('back')), this.titleEl),
      h('div', { class: 'mv-body' }, this.surface, h('div', { class: 'mv-side' }, h('div', { class: 'mv-side-head' }, h('span', {}, t('map_on_map')), this.count), this.list)),
    );
    overlayRoot().append(this.root);
    this.wire();
    this.resized = new ResizeObserver(() => this.onResize());
    this.resized.observe(this.surface);
    this.timer = setInterval(() => this.refresh(), 10000);
    // Hat der Browser den Standort schon erlaubt, gleich den blauen Punkt – sonst erst auf „Mein Standort“.
    navigator.permissions
      ?.query({ name: 'geolocation' })
      .then((p) => p.state === 'granted' && this.startLocating(false))
      .catch(() => {});
    this.refresh();
    loadLiveMap();
    this.surface.focus();
  }

  close() {
    if (LIVE.view !== this) return;
    LIVE.view = null;
    clearInterval(this.timer);
    cancelAnimationFrame(this.frame);
    clearTimeout(this.pulseTimer);
    this.resized?.disconnect();
    if (this.watch != null) navigator.geolocation?.clearWatch(this.watch);
    document.removeEventListener('keydown', this.onKey, true);
    this.root.remove();
    TILES.wanted = new Set();
    TILES.queue = [];
  }

  wire() {
    this.onKey = (e) => {
      if (LIVE.view !== this || document.querySelector('.overlay:not(.leaving)')) return;
      if (e.key === 'Escape') {
        e.preventDefault();
        e.stopPropagation();
        this.close();
        return;
      }
      if (document.activeElement !== this.surface) return;
      const step = { ArrowLeft: [-80, 0], ArrowRight: [80, 0], ArrowUp: [0, -80], ArrowDown: [0, 80] }[e.key];
      if (step) {
        e.preventDefault();
        this.userGesture();
        this.moveTo(MAPMATH.shift(this.cam, step[0], step[1]), true, 200);
      } else if (e.key === '+' || e.key === '=') {
        e.preventDefault();
        this.zoomBy(1);
      } else if (e.key === '-') {
        e.preventDefault();
        this.zoomBy(-1);
      }
    };
    document.addEventListener('keydown', this.onKey, true);
    const s = this.surface;
    s.addEventListener('pointerdown', (e) => this.onDown(e));
    s.addEventListener('pointermove', (e) => this.onMove(e));
    s.addEventListener('pointerup', (e) => this.onUp(e));
    s.addEventListener('pointercancel', (e) => this.onUp(e, true));
    s.addEventListener('wheel', (e) => this.onWheel(e), { passive: false });
    s.addEventListener('dblclick', (e) => {
      if (e.target.closest('button')) return;
      const r = s.getBoundingClientRect();
      this.userGesture();
      this.moveTo(MAPMATH.zoomAround(this.cam, this.w, this.h, e.clientX - r.left, e.clientY - r.top, Math.round(this.cam.zoom) + (e.shiftKey ? -1 : 1)), true);
    });
  }

  // -------------------------------------------------------------- Daten

  /** Neu rechnen, wer auf der Karte ist (neue Positionen, die Zeit läuft). */
  refresh() {
    this.now = Date.now();
    this.colors = mapPalette();
    this.people = PEOPLE.build(this.focus, LIVE.rows, this.now);
    const you = t('you');
    const me = this.people.find((p) => p.id === PEOPLE.ME);
    const markers = [];
    for (const p of this.people) {
      if (p.id === PEOPLE.ME) continue;
      const name = p.own ? S.profile?.name || you : p.name;
      markers.push({
        id: p.id,
        lat: p.lat,
        lon: p.lon,
        title: p.own ? you : p.name,
        kind: 'person',
        accuracy: p.accuracy || 0,
        live: p.freshness === 'live',
        faded: p.freshness === 'stale' || p.freshness === 'ended',
        avatarId: p.own ? S.profile?.avatarId : p.avatarId,
        initials: initialsOf(name),
        colorKey: p.key,
      });
    }
    const fix = this.myFix;
    if (fix || me) {
      markers.push({ id: PEOPLE.ME, lat: fix ? fix.lat : me.lat, lon: fix ? fix.lon : me.lon, title: you, kind: 'self', accuracy: fix ? fix.accuracy : me.accuracy || 0, live: !!me, faded: false });
    }
    const focused = this.people.find((p) => p.focused);
    // Erster Ausschnitt einer Nachricht: sie selbst und wer in der Nähe ist; die Übersicht zeigt alle.
    this.firstView = focused ? new Set(markers.filter((m) => MAPMATH.distanceMeters(m.lat, m.lon, focused.lat, focused.lon) <= MAPMATH.NEARBY_FIT_M).map((m) => m.id)) : null;
    if (this.selectedId == null && focused && !this.selectionSet) {
      this.selectedId = focused.id;
      this.selectionSet = true;
    }
    this.setMarkers(markers);
    this.renderTitle();
    this.renderList();
  }

  setMarkers(markers) {
    const before = this.markers;
    const now = performance.now();
    const wanted = new Set(markers.map((m) => m.id));
    for (const id of [...this.items.keys()]) if (!wanted.has(id)) this.items.delete(id);
    for (const m of markers) {
      const item = this.items.get(m.id);
      if (!item) {
        this.items.set(m.id, { marker: m, fromLat: m.lat, fromLon: m.lon, start: 0, lat: m.lat, lon: m.lon });
        continue;
      }
      if (item.marker.lat !== m.lat || item.marker.lon !== m.lon) {
        this.advance(item, now);
        // Große Sprünge (neue Gegend) nicht quer über die Karte gleiten lassen.
        const far = MAPMATH.distanceMeters(item.lat, item.lon, m.lat, m.lon) > MAX_GLIDE_M;
        item.fromLat = far ? m.lat : item.lat;
        item.fromLon = far ? m.lon : item.lon;
        item.start = far ? 0 : now;
      }
      item.marker = m;
    }
    this.markers = markers;
    // Was zum ersten Ausschnitt gehört: bei einer Nachricht sie und wer in der Nähe ist, sonst alle.
    const sig = [...(this.firstView || markers.map((m) => m.id))].sort().join('|');
    this.showAllBtn.disabled = !markers.length;
    if (!this.positioned) {
      this.position();
    } else if (this.untouched && this.viewSig !== sig) {
      // Kommt kurz nach dem Öffnen noch jemand dazu (etwa der eigene Standort), gehört er mit ins Bild.
      this.firstCamera(true);
    }
    this.viewSig = sig;
    // Mitgleiten, wenn sich der verfolgte Marker bewegt.
    const follow = this.followId && markers.find((m) => m.id === this.followId);
    const old = follow && before.find((m) => m.id === follow.id);
    if (follow && old && (old.lat !== follow.lat || old.lon !== follow.lon)) this.moveTo(this.centerOn(follow, this.cam.zoom), true, MOVE_MS);
    this.renderLocate();
    this.invalidate();
  }

  advance(item, now) {
    const tt = item.start === 0 ? 1 : Math.min(1, Math.max(0, (now - item.start) / MOVE_MS));
    const e = 1 - (1 - tt) ** 3;
    item.lat = item.fromLat + (item.marker.lat - item.fromLat) * e;
    item.lon = item.fromLon + (item.marker.lon - item.fromLon) * e;
    return tt < 1;
  }

  // -------------------------------------------------------------- Kamera

  /** Erste Kamera: sobald die Karte ihre Größe kennt; ohne jeden Standort Deutschland. */
  position() {
    if (this.positioned || !this.w || !this.h) return;
    if (!this.markers.length) {
      if (!this.cam) this.cam = { ...MAPMATH.FALLBACK };
      return;
    }
    this.positioned = true;
    this.untouched = true;
    this.firstCamera(false);
  }

  firstCamera(animated) {
    const id = this.followId;
    if (id && this.markers.some((m) => m.id === id)) this.center(id, true, animated);
    else this.fit(animated, this.firstView);
  }

  /** Alle Marker (bzw. die mit den IDs [only]) in den freien Bereich bringen – wie OsmMapState.fit. */
  fit(animated, only = null) {
    this.followId = null;
    let markers = only?.size ? this.markers.filter((m) => only.has(m.id)) : this.markers;
    if (!markers.length) markers = this.markers;
    if (!markers.length || !this.w) return;
    const top = FIT.TOP + (PIN.R * 2 + PIN.TAIL) * PIN.SELECTED + PIN.LABEL_SPACE;
    const width = this.w - FIT.SIDE - FIT.RIGHT;
    const height = this.h - top - FIT.BOTTOM;
    const cam = MAPMATH.fit(markers, width, height, MAPMATH.MIN_ZOOM, MAPMATH.FIT_MAX_ZOOM);
    if (!cam) return;
    // Die Mitte des Ausschnitts liegt in der Mitte des freien Bereichs, nicht der ganzen Karte.
    this.moveTo(MAPMATH.shift(cam, this.w / 2 - (FIT.SIDE + width / 2), this.h / 2 - (top + height / 2)), animated);
  }

  showAll() {
    this.untouched = false;
    this.fit(true, null);
  }

  /** Auf den Marker [id] zentrieren, mindestens auf Straßenebene; mit [follow] auch bei jeder Bewegung. */
  center(id, follow, animated = true) {
    const m = this.markers.find((x) => x.id === id);
    if (!m) return;
    this.followId = follow ? id : null;
    this.untouched = false;
    this.moveTo(this.centerOn(m, Math.max(this.cam?.zoom ?? 0, MAPMATH.FOCUS_ZOOM)), animated);
    this.renderLocate();
  }

  /** Kamera, bei der [m] mitten auf der Karte steht; Nadeln ragen nach oben und sitzen deshalb etwas tiefer. */
  centerOn(m, zoom) {
    const lift = m.kind === 'person' ? PIN.R + PIN.TAIL / 2 : 0;
    return MAPMATH.shift({ lat: m.lat, lon: m.lon, zoom }, 0, -lift);
  }

  moveTo(cam, animated, ms = CAMERA_MS) {
    const target = { ...cam, zoom: MAPMATH.clampZoom(cam.zoom) };
    if (!animated || !this.cam) {
      this.anim = null;
      this.cam = target;
    } else {
      this.anim = { from: this.cam, to: target, start: performance.now(), ms };
    }
    this.invalidate();
  }

  zoomBy(dz) {
    this.userGesture(false);
    const base = this.anim ? this.anim.to : this.cam;
    this.moveTo({ ...base, zoom: Math.round(base.zoom) + dz }, true, 250);
  }

  /** Der Nutzer bewegt die Karte selbst: nicht mehr folgen, nicht mehr nachführen. */
  userGesture(stopFollow = true) {
    if (stopFollow) this.followId = null;
    this.untouched = false;
    this.anim = null;
    this.renderLocate();
  }

  onResize() {
    const r = this.surface.getBoundingClientRect();
    this.w = Math.round(r.width);
    this.h = Math.round(r.height);
    this.dpr = window.devicePixelRatio || 1;
    this.canvas.width = Math.round(this.w * this.dpr);
    this.canvas.height = Math.round(this.h * this.dpr);
    this.pins.clear();
    if (!this.positioned) this.position();
    else if (this.untouched) this.firstCamera(false);
    this.invalidate();
  }

  // -------------------------------------------------------------- Bedienung

  onDown(e) {
    if (e.target.closest('button') || (e.pointerType === 'mouse' && e.button !== 0)) return;
    this.surface.setPointerCapture(e.pointerId);
    this.pointers.set(e.pointerId, { x: e.clientX, y: e.clientY });
    if (this.pointers.size === 1) this.drag = { x: e.clientX, y: e.clientY, moved: false };
    else this.drag = { ...this.drag, moved: true, pinch: this.pinchState() };
  }

  pinchState() {
    const [a, b] = [...this.pointers.values()];
    return { dist: Math.hypot(a.x - b.x, a.y - b.y), zoom: this.cam.zoom, mx: (a.x + b.x) / 2, my: (a.y + b.y) / 2 };
  }

  onMove(e) {
    const p = this.pointers.get(e.pointerId);
    if (!p || !this.drag) return;
    const dx = e.clientX - p.x;
    const dy = e.clientY - p.y;
    p.x = e.clientX;
    p.y = e.clientY;
    if (this.pointers.size >= 2 && this.drag.pinch) {
      const now = this.pinchState();
      const r = this.surface.getBoundingClientRect();
      const zoom = this.drag.pinch.zoom + Math.log2(now.dist / Math.max(1, this.drag.pinch.dist));
      this.cam = MAPMATH.zoomAround(MAPMATH.shift(this.cam, -(now.mx - this.drag.pinch.mx), -(now.my - this.drag.pinch.my)), this.w, this.h, now.mx - r.left, now.my - r.top, zoom);
      this.drag.pinch = { ...this.drag.pinch, mx: now.mx, my: now.my };
      this.invalidate();
      return;
    }
    if (!this.drag.moved && Math.hypot(e.clientX - this.drag.x, e.clientY - this.drag.y) < 4) return;
    if (!this.drag.moved) {
      this.drag.moved = true;
      this.userGesture();
      this.surface.classList.add('dragging');
    }
    this.cam = MAPMATH.shift(this.cam, -dx, -dy);
    this.invalidate();
  }

  onUp(e, cancelled = false) {
    if (!this.pointers.has(e.pointerId)) return;
    this.pointers.delete(e.pointerId);
    if (this.pointers.size) {
      // Ein Finger bleibt: von hier aus weiter verschieben.
      this.drag = { x: 0, y: 0, moved: true };
      return;
    }
    const drag = this.drag;
    this.drag = null;
    this.surface.classList.remove('dragging');
    if (cancelled || !drag || drag.moved) return;
    const r = this.surface.getBoundingClientRect();
    const hit = this.hitTest(e.clientX - r.left, e.clientY - r.top);
    if (hit) this.onMarker(hit);
    else {
      this.selectedId = null;
      this.renderList();
      this.invalidate();
    }
  }

  onWheel(e) {
    e.preventDefault();
    const r = this.surface.getBoundingClientRect();
    const delta = -e.deltaY * (e.deltaMode === 1 ? 0.05 : e.deltaMode === 2 ? 1 : 0.0025);
    if (!delta) return;
    this.userGesture(false);
    const base = this.cam;
    this.cam = MAPMATH.zoomAround(base, this.w, this.h, e.clientX - r.left, e.clientY - r.top, base.zoom + Math.max(-1, Math.min(1, delta)));
    // Wer folgt, bleibt dabei – nur die Mitte rückt nicht mehr nach, solange er zoomt.
    if (this.followId) this.followId = null;
    this.invalidate();
  }

  onMarker(id) {
    this.selectedId = id;
    this.renderList();
    this.list.querySelector(`[data-id="${CSS.escape(id)}"]`)?.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
    this.invalidate();
  }

  /** Person in der Liste gewählt: dorthin, laufenden Live-Standorten folgen. */
  select(id) {
    this.selectedId = id;
    const p = this.people.find((x) => x.id === id);
    this.center(id, !p || p.freshness === 'live');
    this.renderList();
  }

  /** Oberster Marker unter dem Zeiger. */
  hitTest(x, y) {
    for (const d of [...this.drawn].reverse()) {
      const m = d.item.marker;
      const scale = m.id === this.selectedId ? PIN.SELECTED : 1;
      const hit = m.kind === 'self' ? Math.hypot(x - d.x, y - d.y) <= SELF.TOUCH : Math.hypot(x - d.x, y - (d.y - (PIN.R + PIN.TAIL) * scale)) <= PIN.R * scale + 6;
      if (hit) return m.id;
    }
    return null;
  }

  // -------------------------------------------------------------- Eigener Standort

  /** „Mein Standort“ wie in der App: erst bestimmen (Erlaubnis), dann dorthin und mitgehen. */
  myLocation() {
    const me = this.markers.find((m) => m.id === PEOPLE.ME);
    if (this.watch == null && !this.myFix) {
      this.centerOnMe = true;
      this.startLocating(true);
      if (me) this.center(PEOPLE.ME, true);
      return;
    }
    if (me) {
      this.selectedId = this.people.some((p) => p.id === PEOPLE.ME) ? PEOPLE.ME : this.selectedId;
      this.center(PEOPLE.ME, true);
      this.renderList();
    } else {
      this.centerOnMe = true;
      toast(t('map_locating'));
    }
  }

  startLocating(user) {
    if (this.watch != null) return;
    if (!navigator.geolocation) {
      if (user) toast(t('map_location_unavailable'));
      return;
    }
    if (user) toast(t('map_locating'));
    this.watch = navigator.geolocation.watchPosition(
      (pos) => {
        if (LIVE.view !== this) return;
        this.myFix = { lat: pos.coords.latitude, lon: pos.coords.longitude, accuracy: pos.coords.accuracy || 0 };
        this.refresh();
        if (this.centerOnMe) {
          this.centerOnMe = false;
          this.center(PEOPLE.ME, true);
        }
      },
      () => {
        if (LIVE.view !== this) return;
        navigator.geolocation.clearWatch(this.watch);
        this.watch = null;
        if (user || this.centerOnMe) toast(t('map_location_unavailable'));
        this.centerOnMe = false;
      },
      { enableHighAccuracy: false, maximumAge: 60000, timeout: 30000 },
    );
  }

  // -------------------------------------------------------------- Zeichnen

  invalidate() {
    if (LIVE.view !== this || this.frame) return;
    this.frame = requestAnimationFrame(() => {
      this.frame = 0;
      this.draw();
    });
  }

  draw() {
    if (!this.w || !this.h || !this.cam) return;
    const now = performance.now();
    let moving = false;
    if (this.anim) {
      const tt = Math.min(1, (now - this.anim.start) / this.anim.ms);
      const e = tt < 0.5 ? 4 * tt ** 3 : 1 - (-2 * tt + 2) ** 3 / 2;
      this.cam = MAPMATH.between(this.anim.from, this.anim.to, e);
      if (tt >= 1) this.anim = null;
      else moving = true;
    }
    this.drawTiles();
    moving = this.drawMarkers(now) || moving;
    if (moving) this.invalidate();
  }

  drawTiles() {
    const dark = this.colors.dark;
    this.root.classList.toggle('dark', dark);
    this.offNote.hidden = !TILES.off;
    this.surface.classList.toggle('tiles-off', TILES.off);
    if (TILES.off) {
      for (const el of this.tileEls.values()) el.remove();
      this.tileEls.clear();
      return;
    }
    const { tiles, z } = MAPMATH.tiles(this.cam, this.w, this.h);
    // Die mittleren zuerst holen.
    const cx = this.w / 2;
    const cy = this.h / 2;
    const order = [...tiles].sort((a, b) => Math.hypot(a.left + a.size / 2 - cx, a.top + a.size / 2 - cy) - Math.hypot(b.left + b.size / 2 - cx, b.top + b.size / 2 - cy));
    wantTiles(order.map((x) => x.key));
    const seen = new Set();
    for (const tile of tiles) {
      // Dieselbe Kachel kann bei schmaler Welt zweimal zu sehen sein: je Lage ein Element.
      const slot = `${tile.key}@${Math.round(tile.left)}`;
      seen.add(slot);
      let el = this.tileEls.get(slot);
      if (!el) {
        el = h('div', { class: 'mv-tile' });
        this.tileEls.set(slot, el);
        this.tiles.append(el);
      }
      el.style.transform = `translate(${tile.left}px, ${tile.top}px)`;
      el.style.width = el.style.height = `${tile.size + 0.5}px`;
      let url = tileUrl(tile.key);
      let size = tile.size;
      let ox = 0;
      let oy = 0;
      // Noch nicht da: solange die vergröberte Kachel einer kleineren Stufe, wenn es sie schon gibt.
      for (let k = 1; !url && k <= 4 && z - k >= 0; k++) {
        url = tileUrl(`${z - k}/${tile.x >> k}/${tile.y >> k}`);
        if (url) {
          size = tile.size * 2 ** k;
          ox = -(tile.x % 2 ** k) * tile.size;
          oy = -(tile.y % 2 ** k) * tile.size;
        }
      }
      if (!url) {
        el.replaceChildren();
        continue;
      }
      let img = el.firstChild;
      if (!img) {
        img = h('img', { alt: '', draggable: 'false' });
        el.append(img);
      }
      if (img.getAttribute('src') !== url) img.src = url;
      img.style.width = img.style.height = `${size + 0.5}px`;
      img.style.transform = `translate(${ox}px, ${oy}px)`;
    }
    for (const [slot, el] of this.tileEls) {
      if (seen.has(slot)) continue;
      el.remove();
      this.tileEls.delete(slot);
    }
  }

  /** Marker zeichnen; true, solange etwas gleitet oder pulsiert. */
  drawMarkers(now) {
    const g = this.canvas.getContext('2d');
    const colors = this.colors;
    g.setTransform(this.dpr, 0, 0, this.dpr, 0, 0);
    g.clearRect(0, 0, this.w, this.h);
    let gliding = false;
    const placed = [...this.items.values()].map((item) => {
      gliding = this.advance(item, now) || gliding;
      const p = MAPMATH.toScreen(this.cam, this.w, this.h, item.lat, item.lon);
      return { item, x: p.x, y: p.y };
    });
    for (const p of placed) this.drawAccuracy(g, p, colors);
    const phase = (now % PULSE.PERIOD) / PULSE.GROW;
    let pulsing = false;
    for (const p of placed) {
      const m = p.item.marker;
      if (!m.live || m.faded) continue;
      pulsing = true;
      if (phase < 1) {
        const eased = 1 - (1 - phase) ** 2;
        g.globalAlpha = (110 / 255) * (1 - phase);
        g.fillStyle = m.kind === 'self' ? colors.self : colors.accent;
        g.beginPath();
        g.arc(p.x, p.y, PULSE.FROM + (PULSE.TO - PULSE.FROM) * eased, 0, Math.PI * 2);
        g.fill();
        g.globalAlpha = 1;
      }
    }
    const selves = placed.filter((p) => p.item.marker.kind === 'self');
    // Südliche Nadeln vorn, die gewählte ganz vorn.
    const pins = placed.filter((p) => p.item.marker.kind === 'person').sort((a, b) => Number(a.item.marker.id === this.selectedId) - Number(b.item.marker.id === this.selectedId) || a.y - b.y);
    for (const p of selves) this.drawSelf(g, p, colors);
    for (const p of pins) this.drawPin(g, p, colors);
    const chosen = [...selves, ...pins].find((p) => p.item.marker.id === this.selectedId);
    if (chosen) this.drawLabel(g, chosen, colors);
    this.drawn = [...selves, ...pins];
    // Puls: in der Wachsphase jedes Bild, danach erst zur nächsten Runde wieder.
    clearTimeout(this.pulseTimer);
    if (pulsing && phase >= 1 && !gliding) this.pulseTimer = setTimeout(() => this.invalidate(), PULSE.PERIOD - (now % PULSE.PERIOD));
    return gliding || (pulsing && phase < 1);
  }

  drawAccuracy(g, p, colors) {
    const m = p.item.marker;
    if (!(m.accuracy > 0)) return;
    const radius = m.accuracy / MAPMATH.metersPerPixel(p.item.lat, this.cam.zoom);
    // Kleiner als der Punkt bzw. die Nadel: sieht man ohnehin nicht.
    if (radius < 10) return;
    const color = m.kind === 'self' ? colors.self : m.faded ? colors.faded : colors.accent;
    g.fillStyle = color;
    g.strokeStyle = color;
    g.lineWidth = 1;
    g.beginPath();
    g.arc(p.x, p.y, radius, 0, Math.PI * 2);
    g.globalAlpha = 0x24 / 255;
    g.fill();
    g.globalAlpha = 0x70 / 255;
    g.stroke();
    g.globalAlpha = 1;
  }

  drawSelf(g, p, colors) {
    const scale = p.item.marker.id === this.selectedId ? PIN.SELECTED : 1;
    g.save();
    g.shadowColor = colors.shadow;
    g.shadowBlur = 6;
    g.shadowOffsetY = 1;
    g.fillStyle = colors.selfRing;
    g.beginPath();
    g.arc(p.x, p.y, SELF.OUTER * scale, 0, Math.PI * 2);
    g.fill();
    g.restore();
    g.fillStyle = colors.self;
    g.beginPath();
    g.arc(p.x, p.y, SELF.INNER * scale, 0, Math.PI * 2);
    g.fill();
  }

  drawPin(g, p, colors) {
    const m = p.item.marker;
    const face = faceOf(m.avatarId, () => {
      this.pins.clear();
      this.invalidate();
    });
    const key = JSON.stringify([m.avatarId, !!face, m.initials, m.colorKey, m.faded, colors, this.dpr]);
    let pin = this.pins.get(m.id);
    if (!pin || pin.key !== key) {
      pin = { key, ...renderPin({ ...m, face }, colors, this.dpr) };
      this.pins.set(m.id, pin);
    }
    const scale = m.id === this.selectedId ? PIN.SELECTED : 1;
    // Die Spitze der Nadel zeigt genau auf den Ort.
    const tip = PIN.PAD + 2 * PIN.R + PIN.TAIL;
    g.save();
    g.translate(p.x, p.y);
    g.scale(scale, scale);
    g.drawImage(pin.canvas, -pin.w / 2, -tip, pin.w, pin.hgt);
    g.restore();
  }

  drawLabel(g, p, colors) {
    const m = p.item.marker;
    if (!m.title) return;
    g.font = '500 13px Roboto, "Segoe UI", system-ui, sans-serif';
    let text = m.title;
    while (text.length > 1 && g.measureText(text).width > PIN.LABEL_MAX) text = text.slice(0, -1);
    if (text !== m.title) text = `${text.trimEnd()}…`;
    const pad = 10;
    const height = 13 + 12;
    const width = g.measureText(text).width + 2 * pad;
    const above = m.kind === 'self' ? SELF.OUTER * PIN.SELECTED : (2 * PIN.R + PIN.TAIL) * PIN.SELECTED;
    const bottom = p.y - above - 6;
    g.save();
    g.shadowColor = colors.shadow;
    g.shadowBlur = 8;
    g.shadowOffsetY = 1;
    g.fillStyle = colors.label;
    g.beginPath();
    g.roundRect(p.x - width / 2, bottom - height, width, height, height / 2);
    g.fill();
    g.restore();
    g.fillStyle = colors.onLabel;
    g.textAlign = 'center';
    g.textBaseline = 'middle';
    g.fillText(text, p.x, bottom - height / 2 + 0.5);
  }

  // -------------------------------------------------------------- Kopf und Liste

  renderTitle() {
    const f = this.focus;
    let key = 'live_locations';
    if (f) key = f.until > this.now ? 'map_title_live' : f.until > 0 ? 'map_title_live_ended' : 'map_title_location';
    this.titleEl.textContent = t(key);
  }

  renderLocate() {
    const following = this.followId === PEOPLE.ME;
    this.locate.classList.toggle('on', following);
    this.locate.replaceChildren(icon(following ? 'myLocation' : 'locationSearching'));
  }

  renderList() {
    const now = this.now;
    const you = t('you');
    const fix = this.myFix;
    const me = this.markers.find((m) => m.id === PEOPLE.ME);
    const mine = fix ? { lat: fix.lat, lon: fix.lon } : me ? { lat: me.lat, lon: me.lon } : null;
    this.count.hidden = !this.people.length;
    this.count.textContent = String(this.people.length);
    if (!this.people.length) {
      this.list.replaceChildren(h('div', { class: 'mv-empty' }, t('map_nobody')));
      return;
    }
    const rows = this.people.map((p) => {
      const name = p.own ? you : p.name;
      const avatarName = p.own ? S.profile?.name || you : p.name;
      const distance = mine && p.id !== PEOPLE.ME ? MAPMATH.formatDistance(MAPMATH.distanceMeters(mine.lat, mine.lon, p.lat, p.lon), LOCALE) : null;
      let action;
      if (p.id === PEOPLE.ME) {
        action = h('button', { class: 'mv-stop', title: t('map_stop_sharing'), 'aria-label': t('map_stop_sharing'), onclick: (e) => { e.stopPropagation(); this.stop(); } }, t('map_stop'));
      } else {
        action = h('button', { class: 'icon-btn', title: t('open_in_osm'), 'aria-label': t('open_in_osm'), onclick: (e) => { e.stopPropagation(); api.openExternal(osmUrl(p.lat, p.lon)); } }, icon('map'));
      }
      return h(
        'div',
        { class: `mv-row${p.id === this.selectedId ? ' selected' : ''}`, 'data-id': p.id, role: 'button', tabindex: '0', onclick: () => this.select(p.id), onkeydown: (e) => e.key === 'Enter' && this.select(p.id) },
        h('div', { class: `mv-ring ${p.freshness}` }, avatar(p.own ? S.profile?.avatarId : p.avatarId, 42, avatarName, p.key)),
        h(
          'div',
          { class: 'mv-text' },
          h('div', { class: 'mv-line' }, h('span', { class: 'mv-name' }, name), distance ? h('span', { class: 'mv-dist' }, distance) : null),
          h('div', { class: `mv-status${p.freshness === 'stale' ? ' stale' : ''}` }, mapStatusText(p, now)),
        ),
        action,
      );
    });
    this.list.replaceChildren(...rows);
  }

  /** Eigene Freigabe beenden wie „Beenden“ in der App: die geöffnete, wenn sie läuft – sonst alle eigenen. */
  stop() {
    const own = this.focus?.own && this.focus.until > Date.now() ? this.focus.message : undefined;
    api.rpc('liveStop', own ? { message: own } : {}).catch((e) => toast(errorText(e)));
  }
}

