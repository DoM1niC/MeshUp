'use strict';

/*
 * Musik und andere Tondateien im Chat – wie AudioFiles.kt in der App: erkennen (am MIME, ist der unbrauchbar, an der
 * Endung), kurzer Typ („MP3“, „FLAC“ …), Titel mit Rückfall auf den Dateinamen, Dauer („3:45“, ab einer Stunde
 * „1:02:03“). Titel, Interpret und Dauer liefert neuere Apps im Nachrichten-JSON (file.music); ältere nicht – dann
 * zählen MIME und Dateiname.
 *
 * Läuft in der Oberfläche (window.MeshMusicInfo) und unter Node (Tests).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshMusicInfo = api;
})(globalThis, () => {
  /** Endungen der Formate, die abspielbar sind (wie AudioFiles.EXTENSIONS). */
  const EXTENSIONS = new Set(['mp3', 'mp2', 'mpga', 'wav', 'wave', 'm4a', 'm4b', 'aac', 'ogg', 'oga', 'opus', 'flac', 'amr', 'awb', '3ga', 'mka', 'weba']);
  /** MIME → kurzer Typ, auch in Schreibweisen anderer Apps. */
  const LABELS = {
    'audio/mpeg': 'MP3', 'audio/mp3': 'MP3', 'audio/mpeg3': 'MP3', 'audio/x-mpeg': 'MP3',
    'audio/x-wav': 'WAV', 'audio/wav': 'WAV', 'audio/wave': 'WAV', 'audio/vnd.wave': 'WAV',
    'audio/mp4': 'M4A', 'audio/x-m4a': 'M4A', 'audio/m4a': 'M4A',
    'audio/aac': 'AAC', 'audio/x-aac': 'AAC', 'audio/aac-adts': 'AAC',
    'audio/ogg': 'OGG', 'application/ogg': 'OGG', 'audio/vorbis': 'OGG', 'audio/opus': 'OPUS',
    'audio/flac': 'FLAC', 'audio/x-flac': 'FLAC',
    'audio/amr': 'AMR', 'audio/amr-wb': 'AMR', 'audio/3gpp': '3GP', 'audio/webm': 'WEBM', 'audio/x-matroska': 'MKA',
  };
  /** „audio/…“, aber keine Tondatei: Wiedergabelisten. */
  const PLAYLISTS = new Set(['audio/x-mpegurl', 'audio/mpegurl', 'audio/x-scpls', 'audio/scpls']);

  const normalized = (mime) => String(mime || '').toLowerCase().split(';')[0].trim();

  /** Endung in Kleinbuchstaben; '' ohne (auch bei „.versteckt“). */
  function extension(name) {
    const n = String(name || '').trim();
    const dot = n.lastIndexOf('.');
    return dot <= 0 || dot === n.length - 1 ? '' : n.slice(dot + 1).toLowerCase();
  }

  /** Sagt der MIME nichts über den Inhalt? */
  function isVague(mime) {
    const m = normalized(mime);
    return !m || m.endsWith('octet-stream') || m.includes('*') || m === 'application/unknown';
  }

  /** Eine Tondatei? Am MIME; ist der unbrauchbar, an der Endung. */
  function isAudio(mime, name) {
    const m = normalized(mime);
    if (PLAYLISTS.has(m)) return false;
    if (m.startsWith('audio/') || m === 'application/ogg' || m === 'application/x-ogg') return true;
    return isVague(m) && EXTENSIONS.has(extension(name));
  }

  /** Kurzer Typ: nach der Endung, sonst nach dem MIME; [given] (vom Handy) hat Vorrang. */
  function label(name, mime, given) {
    if (given) return String(given);
    const ext = extension(name);
    if (EXTENSIONS.has(ext)) return ext.toUpperCase();
    if (LABELS[normalized(mime)]) return LABELS[normalized(mime)];
    return ext && ext.length <= 5 ? ext.toUpperCase() : 'AUDIO';
  }

  /** Titel aus den Tags, sonst der Dateiname ohne kurze Endung. */
  function title(tagTitle, name) {
    const tag = String(tagTitle || '').trim().replace(/\s+/g, ' ');
    if (tag) return tag;
    const n = String(name || '').trim();
    const ext = extension(n);
    return ext && ext.length <= 5 ? n.slice(0, n.length - ext.length - 1) : n;
  }

  /** Eine Zeile für Zitate: „Titel – Interpret“, ohne Interpret nur der Titel (wie AudioFiles.label). */
  function line(tagTitle, artist, name) {
    const t = title(tagTitle, name);
    const by = String(artist || '').trim().replace(/\s+/g, ' ');
    if (!by) return t;
    return t ? `${t} – ${by}` : by;
  }

  /** „0:42“, „3:45“, ab einer Stunde „1:02:03“. */
  function duration(ms) {
    const s = Math.max(0, Math.floor((Number(ms) || 0) / 1000));
    const pad = (n) => String(n).padStart(2, '0');
    return s >= 3600 ? `${Math.floor(s / 3600)}:${pad(Math.floor(s / 60) % 60)}:${pad(s % 60)}` : `${Math.floor(s / 60)}:${pad(s % 60)}`;
  }

  /** Während der Wiedergabe „1:23 / 3:45“; ohne bekannte Dauer nur die Stelle. */
  function progress(positionMs, durationMs) {
    return durationMs > 0 ? `${duration(positionMs)} / ${duration(durationMs)}` : duration(positionMs);
  }

  return Object.freeze({ extension, isVague, isAudio, label, title, line, duration, progress });
});
