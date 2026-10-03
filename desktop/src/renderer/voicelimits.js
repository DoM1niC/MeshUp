'use strict';

/*
 * Wie lang eine Sprachnachricht vom Computer sein darf – wie VoiceLimits.kt in der App. Lange gehen vom
 * Handy wie Videos als Datei, Schluss ist nach 30 Minuten (Schutz vor Versehen). In anonymen Gruppen gibt
 * es keine Dateien (die Blöcke liefen über Verbindungen mit der echten Identität): Dort bleibt es bei dem,
 * was in einen Umschlag passt – 3 Minuten. Dafür nimmt der Computer dort mit festen 16 statt 24 kbit/s auf
 * (wie die App); mit 24 kbit/s passten nur gut 2 Minuten. 15 Sekunden vor dem Ende kommt ein Hinweis.
 *
 * Läuft in der Oberfläche (window.MeshVoiceLimits) und unter Node (Tests).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshVoiceLimits = api;
})(globalThis, () => {
  /** Obergrenze einer Aufnahme (VoiceLimits.MAX_MS). */
  const MAX_MS = 30 * 60 * 1000;
  /** Ohne Dateien (anonyme Gruppen): was sicher in einen Umschlag passt (VoiceLimits.INLINE_MS). */
  const INLINE_MS = 3 * 60 * 1000;
  /** So lange vor dem Ende kommt der Hinweis (VoiceLimits.WARN_BEFORE_MS). */
  const WARN_BEFORE_MS = 15000;
  /**
   * Größte Tondatei, die das Handy annimmt (VoiceLimits.MAX_FILE_BYTES), mit etwas Luft: WebM braucht je
   * Paket ein paar Bytes mehr als das Ogg, in das das Handy umpackt – so bleibt das Ogg sicher darunter.
   */
  const MAX_BYTES = 6 * 1024 * 1024 - 64 * 1024;
  const BITRATE = 24000;
  /** Wie die App: 16 kbit/s, fest – 3 Minuten ergeben so immer ~360 KB Ton (VoiceLimits.INLINE_FILE_BYTES 380 KB). */
  const INLINE_BITRATE = 16000;

  /**
   * Grenzen einer Aufnahme in einem Chat; anonymous = als Pseudonym in einer anonymen Gruppe. bytes ist
   * dort null: Bei fester Bitrate begrenzt schon die Dauer die Größe (das WebM ist größer als der Ton darin).
   */
  function forChat(anonymous) {
    return anonymous
      ? { ms: INLINE_MS, bytes: null, bitrate: INLINE_BITRATE, mode: 'constant', warnBefore: WARN_BEFORE_MS }
      : { ms: MAX_MS, bytes: MAX_BYTES, bitrate: BITRATE, mode: 'variable', warnBefore: WARN_BEFORE_MS };
  }

  /** Zeit für den Hinweis kurz vor dem Ende? Dann die Restsekunden (mindestens 1), sonst 0. */
  function warning(elapsedMs, limit) {
    if (elapsedMs < limit.ms - limit.warnBefore || elapsedMs >= limit.ms) return 0;
    return Math.max(1, Math.ceil((limit.ms - elapsedMs) / 1000));
  }

  /** Ist Schluss – Höchstdauer oder (wo begrenzt) Höchstgröße erreicht? */
  function reached(elapsedMs, bytes, limit) {
    return elapsedMs >= limit.ms || (limit.bytes != null && bytes >= limit.bytes);
  }

  return { MAX_MS, INLINE_MS, WARN_BEFORE_MS, MAX_BYTES, BITRATE, INLINE_BITRATE, forChat, warning, reached };
});
