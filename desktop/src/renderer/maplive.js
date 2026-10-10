'use strict';
/* global api, S, t, canUse, MeshMapPeople, MeshLazy, MapView */

/*
 * Laufende Live-Standorte (Stufe 24) und der Weg zur Karte – der Teil, den die Oberfläche immer braucht („Live-Standorte“
 * im Menü, Ereignis „liveMap“). Die Karte selbst (map.js samt mapmath.js) kommt im Browser erst beim Öffnen nach
 * (lazy.js, „map“); am Computer steht sie schon da.
 */

/** Laufende Live-Standorte vom Handy (Ereignis „liveMap“) und die offene Karte. */
const LIVE = { rows: [], view: null };

/** Ereignis „liveMap“ vom Handy: laufende Live-Standorte. */
function onLiveMapEvent(rows) {
  LIVE.rows = Array.isArray(rows) ? rows : [];
  LIVE.view?.refresh();
}

/** Stand vom Handy holen (neue Sitzung, Karte geöffnet) – das erste Ereignis kann die Oberfläche verpasst haben. */
function loadLiveMap() {
  if (!canUse('liveMap')) return;
  api
    .rpc('liveMap')
    .then((r) => onLiveMapEvent(r.live))
    .catch(() => {});
}

/** Teilt gerade jemand (auch ich) seinen Standort? Dann steht „Live-Standorte“ im Menü – wie in der App. */
function liveRunning() {
  return canUse('liveMap') && MeshMapPeople.anyRunning(LIVE.rows, Date.now());
}

/** Karte zu einer Standort-Nachricht im offenen Chat. */
function openMapView(m) {
  const focus = MeshMapPeople.fromMessage(m, S.open);
  if (!focus) return;
  if (focus.own) focus.name = S.profile?.name || t('you');
  MeshLazy.run('map', () => new MapView(focus).open());
}

/** Alle laufenden Live-Standorte (Menü „Live-Standorte“). */
function openLiveMap() {
  MeshLazy.run('map', () => new MapView(null).open());
}
