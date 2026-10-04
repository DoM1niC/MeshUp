'use strict';

/*
 * Fotos als Datei – wie FileContent in MessageBubble.kt: Eine Datei-Nachricht mit Bild-MIME (Qualität „Original“, „Als
 * Dokument“ gesendet, Original von einem anderen Handy) zeigt die Blase als Bild mit dem Vorschaubild vom Handy statt
 * als Dateizeile. Das Vollbild zeigt die Datei selbst, wenn sie auf dem Handy liegt und das Format anzeigbar ist, sonst
 * das Vorschaubild. Dazu die Entscheidung beim Anhängen: Foto, Video oder Datei (Sendedialog, media.js).
 *
 * Läuft in der Oberfläche (window.MeshImageFile) und unter Node (test/imagefile.test.js).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshImageFile = api;
})(globalThis, () => {
  /** MessageKind.FILE (wie KIND.FILE in app.js). */
  const KIND_FILE = 5;
  /** Fotos, die als Foto gesendet werden (das Handy rechnet sie in ein JPEG um). */
  const SENDABLE = /^image\/(jpeg|png|gif|webp|bmp|avif|heic|heif)$/;
  /** Formate, die Chromium selbst anzeigt – ohne SVG (könnte Skript enthalten), HEIC und TIFF kann es nicht. */
  const VIEWABLE = /^image\/(jpeg|png|gif|webp|bmp|avif)$/;

  const mimeOf = (value) => String(value || '').toLowerCase().split(';')[0].trim();

  /** Bild-MIME? (image/…, auch Formate, die der Browser nicht anzeigt – dafür gibt es das Vorschaubild.) */
  function isImageMime(mime) {
    return /^image\/[\w.+-]+$/.test(mimeOf(mime));
  }

  /**
   * Anhang im Sendedialog: 'image' (Foto, in der gewählten Qualität), 'video' oder 'file' (unverändert als Datei).
   * „Als Dokument“ (asDocument) schickt alles als Datei.
   */
  function attachmentKind(mime, asDocument = false) {
    if (asDocument) return 'file';
    const m = mimeOf(mime);
    if (SENDABLE.test(m)) return 'image';
    if (/^video\//.test(m)) return 'video';
    return 'file';
  }

  /**
   * Datei-Nachricht, die als Bild erscheint: Bild-MIME und – wie in der App – ein Vorschaubild vom Handy (ohne bleibt
   * es die Dateizeile mit Typ und Größe). Gelöscht bzw. „Einmal ansehen“ nie. So kommen Fotos in „Original“ an: Das
   * Handy schickt sie unverändert als Datei (DesktopApi.sendItems, wie die App).
   */
  function showsAsImage(m) {
    return !!m && m.kind === KIND_FILE && !m.deleted && !m.viewOnce && !!m.file && m.file.thumb === true && isImageMime(m.file.mime);
  }

  /** Vollbild aus der Datei selbst: liegt sie ganz auf dem Handy und kann der Browser das Format anzeigen? */
  function fullImage(file) {
    return !!file && file.complete === true && VIEWABLE.test(mimeOf(file.mime));
  }

  /** Seitenverhältnis der Blase wie bei Fotos (0,6 … 1,9); ohne Maße quadratisch. */
  function ratio(file) {
    const w = Number(file?.w) || 0;
    const h = Number(file?.h) || 0;
    return w > 0 && h > 0 ? Math.min(1.9, Math.max(0.6, w / h)) : 1;
  }

  return { KIND_FILE, isImageMime, attachmentKind, showsAsImage, fullImage, ratio };
});
