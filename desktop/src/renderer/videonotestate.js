'use strict';

/*
 * Rechenteil der Videonotizen im Chat (videonote.js), ohne DOM – dieselben Regeln wie in der App (ui.chat.VideoNotes):
 * was eine Videonotiz ist (file.videoNote vom Handy), wie groß der Kreis ist, welche gerade stumm in Schleife läuft –
 * immer nur eine, die am weitesten sichtbare – und wann eine angetippte (größer, mit Ton) als weggescrollt gilt.
 *
 * Läuft in der Oberfläche (window.MeshVideoNoteState) und unter Node (test/videonotestate.test.js).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshVideoNoteState = api;
})(globalThis, () => {
  /** Ab diesem sichtbaren Anteil läuft eine Videonotiz stumm an. */
  const AUTOPLAY_SHARE = 0.75;
  /** Darunter gilt eine angetippte als weggescrollt: Ton aus, wieder klein. */
  const KEEP_SHARE = 0.25;
  /** Angetippt wird der Kreis so viel größer. */
  const EXPANDED_SCALE = 1.14;
  /** Durchmesser: dieser Anteil der Breite des Gesprächs bzw. der Höhe, in Grenzen (px). */
  const WIDTH_SHARE = 0.42;
  const HEIGHT_SHARE = 0.5;
  const MIN_PX = 160;
  const MAX_PX = 280;
  /** Nachrichtenart Datei (wie KIND.FILE in app.js). */
  const KIND_FILE = 5;

  const clamp = (v, lo, hi) => (v < lo ? lo : v > hi ? hi : v);

  /** Zeigt der Computer m als Videonotiz? Nur ein gekennzeichnetes Video – gelöscht bzw. „einmal ansehen“ nicht. */
  function isVideoNote(m) {
    return !!m && m.kind === KIND_FILE && !m.deleted && !m.viewOnce && m.file?.videoNote === true && /^video\//.test(m.file?.mime || '');
  }

  /** Durchmesser des Kreises für ein Gespräch von width × height px (height 0 = unbekannt). */
  function diameter(width, height = 0) {
    const byWidth = (Number(width) || 0) * WIDTH_SHARE;
    const byHeight = height > 0 ? height * HEIGHT_SHARE : byWidth;
    return Math.round(clamp(Math.min(byWidth, byHeight), MIN_PX, MAX_PX));
  }

  /**
   * Sichtbarer Anteil (0…1): sichtbare Höhe visible eines Kreises der Höhe height im Gespräch der Höhe rootHeight – gemessen an
   * dem, was davon überhaupt ins Bild passt.
   */
  function share(visible, height, rootHeight) {
    if (!(height > 0) || !(rootHeight > 0)) return 0;
    return clamp((Number(visible) || 0) / Math.min(height, rootHeight), 0, 1);
  }

  /** Welche stumm laufen soll: die am weitesten sichtbare ab AUTOPLAY_SHARE (seen: [{ id, share }]), bei Gleichstand die erste. */
  function pick(seen) {
    let best = null;
    for (const s of seen || []) if (s.share >= AUTOPLAY_SHARE && (!best || s.share > best.share)) best = s;
    return best ? best.id : null;
  }

  /** Läuft eine angetippte mit dem Anteil s noch weiter? */
  function keeps(s) {
    return s >= KEEP_SHARE;
  }

  /** Fortschritt für den Ring (Sekunden). */
  function progress(at, total) {
    return total > 0 ? clamp((Number(at) || 0) / total, 0, 1) : 0;
  }

  return { AUTOPLAY_SHARE, KEEP_SHARE, EXPANDED_SCALE, MIN_PX, MAX_PX, isVideoNote, diameter, share, pick, keeps, progress };
});
