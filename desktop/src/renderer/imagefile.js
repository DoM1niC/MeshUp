'use strict';

/*
 * Fotos als Datei – wie FileContent in MessageBubble.kt: Eine Datei-Nachricht mit Bild-MIME (Qualität „Original“, „Als
 * Dokument“ gesendet, Original von einem anderen Handy) zeigt die Blase als Bild mit dem Vorschaubild vom Handy statt
 * als Dateizeile. Das Vollbild zeigt die Datei selbst, wenn sie auf dem Handy liegt und das Format anzeigbar ist, sonst
 * das Vorschaubild. Dazu die Entscheidung beim Anhängen: Foto, Video oder Datei (Sendedialog, media.js), mit welcher
 * Qualität der Sendedialog öffnet und was „Bild kopieren“ im Vollbild nimmt.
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

  /** GIF? Geht unverändert als Datei (als Foto rechnete das Handy ein JPEG-Standbild daraus) und läuft in der Blase. */
  const isGif = (mime) => mimeOf(mime) === 'image/gif';

  /** Bis zu dieser Größe lädt die Blase ein GIF ganz und spielt es ab; größere zeigen das Vorschaubild (Vollbild: animiert). */
  const GIF_INLINE_MAX = 8 * 1024 * 1024;

  /**
   * GIF, das die Blase selbst abspielt: liegt ganz auf dem Handy (die Datei kommt über fileInfo/fileChunk – „media“ liefert
   * für Dateien nur das Vorschaubild) und ist nicht zu groß.
   */
  function inlineGif(file) {
    return !!file && isGif(file.mime) && file.complete === true && (Number(file.size) || 0) <= GIF_INLINE_MAX;
  }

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
    if (isGif(m)) return 'file';
    if (SENDABLE.test(m)) return 'image';
    if (/^video\//.test(m)) return 'video';
    return 'file';
  }

  /**
   * Datei-Nachricht, die als Bild erscheint: Bild-MIME und – wie in der App – ein Vorschaubild vom Handy (ohne bleibt
   * es die Dateizeile mit Typ und Größe). Gelöscht bzw. „Einmal ansehen“ nie. So kommen Fotos in „Original“ an: Das
   * Handy schickt sie unverändert als Datei (DesktopApi.sendItems, wie die App). Ein GIF ohne Vorschaubild nur, wenn die
   * Blase es selbst abspielen kann (inlineGif) – sonst bliebe sie leer.
   */
  function showsAsImage(m) {
    return !!m && m.kind === KIND_FILE && !m.deleted && !m.viewOnce && !!m.file && (m.file.thumb === true || inlineGif(m.file)) && isImageMime(m.file.mime);
  }

  /** Vollbild aus der Datei selbst: liegt sie ganz auf dem Handy und kann der Browser das Format anzeigen? */
  function fullImage(file) {
    return !!file && file.complete === true && VIEWABLE.test(mimeOf(file.mime));
  }

  /** Stufen im Sendedialog wie in der App (Reihenfolge von MediaQuality, Namen wie in „sendMedia“). */
  const QUALITIES = Object.freeze(['low', 'medium', 'high', 'original']);

  /**
   * Qualität, mit der ein neuer Sendedialog öffnet: wie in der App jedes Mal die Vorauswahl aus den Einstellungen des
   * Handys (mediaQuality im Profil, DesktopProtocol.qualityName) – eine Wahl im Dialog gilt nur für diesen. Ältere Handys
   * schicken sie nicht: dann „Mittel“, die Vorgabe der App.
   */
  function defaultQuality(profile) {
    const q = profile?.mediaQuality;
    return QUALITIES.includes(q) ? q : 'medium';
  }

  /**
   * „Bild kopieren“ bei einem Foto als Datei: die Datei selbst, sobald sie im Vollbild geladen ist (fullLoaded) und der
   * Browser sie anzeigen kann – sonst das Vorschaubild vom Handy (lädt nichts nach, die Datei kann groß sein).
   */
  function copySource(file, fullLoaded) {
    return fullLoaded && fullImage(file) ? 'file' : 'thumb';
  }

  /** Muss das Bild vor dem Kopieren in ein PNG umgerechnet werden? Die Zwischenablage am Computer nimmt nur PNG und JPEG. */
  function needsPng(mime) {
    return !/^image\/(png|jpeg)$/.test(mimeOf(mime));
  }

  /** Seitenverhältnis der Blase wie bei Fotos (0,6 … 1,9); ohne Maße quadratisch. */
  function ratio(file) {
    const w = Number(file?.w) || 0;
    const h = Number(file?.h) || 0;
    return w > 0 && h > 0 ? Math.min(1.9, Math.max(0.6, w / h)) : 1;
  }

  /**
   * blob:-Adressen, die einem Anhang der Sendeansicht allein gehören: die eines eingefügten Bildes bzw. des Zuschnitts (Bytes,
   * ohne Kennung) – auch die des Originals vor dem Zuschneiden. Die Sendeansicht gibt sie beim Schließen frei; sonst hielte
   * jede ein Bild im Speicher, solange MeshUp läuft. Adressen zu einer Kennung (Datei vom Computer; im Browser gehört die
   * Adresse dem Dateispeicher und gilt für dieselbe Datei wieder) und meshup-media: bleiben.
   */
  function ownedBlobUrls(item) {
    const out = new Set();
    for (const part of [item, item?.original]) {
      if (part && !part.token && typeof part.url === 'string' && part.url.startsWith('blob:')) out.add(part.url);
    }
    return [...out];
  }

  /**
   * Kennungen eines Anhangs samt seinem Original vor dem Zuschneiden – im Browser hält der Dateispeicher (web/files.js) dafür die
   * Datei fest, bei einem eingefügten Bild also alle seine Bytes. Nach dem Senden bzw. Verwerfen gibt media.js sie frei.
   */
  function tokensOf(item) {
    return [...new Set([item?.token, item?.original?.token].filter(Boolean))];
  }

  return { KIND_FILE, QUALITIES, GIF_INLINE_MAX, isImageMime, isGif, inlineGif, attachmentKind, showsAsImage, fullImage, defaultQuality, copySource, needsPng, ratio, ownedBlobUrls, tokensOf };
});
