'use strict';

/*
 * Rechenteil der Videos im Chat (video.js), ohne DOM: Zeitanzeige, Spulen mit Maus und Tastatur,
 * gepufferter Teil, wie viel einer Blase noch zu sehen ist (Scrollen hält an), ob ein Video Ton hat
 * und wann es wie ein GIF stumm in Schleife läuft.
 *
 * Läuft in der Oberfläche (window.MeshVideoState) und unter Node (test/videostate.test.js).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshVideoState = api;
})(globalThis, () => {
  /** Bis zu dieser Länge laufen Videos ohne Ton wie GIFs: stumm, in Schleife, von selbst. */
  const GIF_MAX_MS = 30000;
  /** GIF-artige laufen beim Sichtbarwerden nur von selbst, wenn sie höchstens so groß sind. */
  const GIF_AUTO_MAX_BYTES = 8 * 1024 * 1024;
  /** Spulen mit den Pfeiltasten. */
  const SEEK_STEP_S = 5;
  /** Weniger sichtbar (Anteil), und das Video hält an; GIFs laufen ab RESUME_SHARE weiter. */
  const PAUSE_SHARE = 0.25;
  const RESUME_SHARE = 0.5;
  /** Ab so viel Wiedergabe sagen Chromiums Zähler verlässlich, ob Ton dabei ist. */
  const AUDIO_PROBE_S = 0.6;

  const clamp = (v, lo, hi) => (v < lo ? lo : v > hi ? hi : v);
  const pad = (n) => String(n).padStart(2, '0');

  /** Sekunden → „0:07“, ab einer Stunde „1:02:07“ (total bestimmt die Form, damit nichts springt). */
  function clock(seconds, total = seconds) {
    const s = Math.floor(Number.isFinite(seconds) && seconds > 0 ? seconds : 0);
    const long = s >= 3600 || (Number.isFinite(total) && total >= 3600);
    if (long) return `${Math.floor(s / 3600)}:${pad(Math.floor((s % 3600) / 60))}:${pad(s % 60)}`;
    return `${Math.floor(s / 60)}:${pad(s % 60)}`;
  }

  /** Länge in Sekunden: vom Video, solange es die noch nicht kennt aus der Nachricht (ms). */
  function lengthOf(elementDuration, ms) {
    return Number.isFinite(elementDuration) && elementDuration > 0 ? elementDuration : Math.max(0, Number(ms) || 0) / 1000;
  }

  /** Stelle (0…1) unter dem Zeiger auf einer Leiste von left bis left + width. */
  function fraction(clientX, left, width) {
    return width > 0 ? clamp((clientX - left) / width, 0, 1) : 0;
  }

  /** Neue Position nach Spulen um delta Sekunden, innerhalb des Videos. */
  function seekBy(time, delta, total) {
    return clamp((Number(time) || 0) + delta, 0, Math.max(0, total || 0));
  }

  /** Ende des gepufferten Bereichs ([[start, end], …]), in dem time liegt – sonst time selbst. */
  function bufferedEnd(ranges, time) {
    for (const [start, end] of ranges) if (time >= start - 0.25 && time <= end) return end;
    return time;
  }

  /**
   * Taste bei fokussiertem Video → Aktion: Leertaste/K spielt bzw. hält an, ←/→ spulen 5 s, Pos1/Ende
   * an Anfang/Ende, M schaltet den Ton, F Vollbild. null = nicht unsere Taste.
   */
  function keyAction(key) {
    switch (key) {
      case ' ':
      case 'k':
      case 'K':
        return { type: 'toggle' };
      case 'ArrowLeft':
        return { type: 'seek', by: -SEEK_STEP_S };
      case 'ArrowRight':
        return { type: 'seek', by: SEEK_STEP_S };
      case 'Home':
        return { type: 'to', at: 0 };
      case 'End':
        return { type: 'to', at: 1 };
      case 'm':
      case 'M':
        return { type: 'mute' };
      case 'f':
      case 'F':
        return { type: 'full' };
      default:
        return null;
    }
  }

  /**
   * Sichtbarer Anteil einer Blase im Gesprächsbereich (aus dem IntersectionObserver). Hohe Videos
   * zählen gegen die Höhe des Bereichs – sonst wären sie nie „ganz“ zu sehen.
   */
  function visibleShare(visibleHeight, elementHeight, rootHeight) {
    const full = Math.min(elementHeight, rootHeight > 0 ? rootHeight : elementHeight);
    return full > 0 ? clamp(visibleHeight / full, 0, 1) : 0;
  }

  /**
   * Hat das Video Ton? Chromium zählt dekodierte Bytes je Spur; aussagekräftig erst, wenn schon Bild
   * dekodiert und etwas gespielt wurde (und nicht stumm geschaltet). true/false, null = noch unklar.
   */
  function hasAudio({ audioBytes, videoBytes, time, muted = false }) {
    if (audioBytes > 0) return true;
    if (muted || audioBytes === undefined || !(videoBytes > 0) || !(time >= AUDIO_PROBE_S)) return null;
    return false;
  }

  /** Läuft wie ein GIF? Kurz und ohne Ton (audio: true/false/null), oder vom Handy so markiert. */
  function gifLike(ms, audio, flagged = false) {
    if (flagged) return true;
    return audio === false && ms > 0 && ms <= GIF_MAX_MS;
  }

  /** Strichversatz des Ladekreises (Umfang c) für Fortschritt p (0…1). */
  function ringOffset(p, c) {
    return c * (1 - clamp(Number(p) || 0, 0, 1));
  }

  return {
    GIF_MAX_MS,
    GIF_AUTO_MAX_BYTES,
    SEEK_STEP_S,
    PAUSE_SHARE,
    RESUME_SHARE,
    clock,
    lengthOf,
    fraction,
    seekBy,
    bufferedEnd,
    keyAction,
    visibleShare,
    hasAudio,
    gifLike,
    ringOffset,
  };
});
