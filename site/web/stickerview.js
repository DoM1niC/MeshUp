/*! MeshUp im Browser 0.1.0+0a646210 – nachgeladen */

// ---- src/renderer/stickerview.js ----
'use strict';
/* global cachedMedia, cachedUrl, fetchMedia, loadMedia, MeshMediaLoad, MeshLazy, setImageSource, MeshStickerPanel */

/*
 * Bild eines Stickers im Verlauf (sticker.js zeichnet nur den Rahmen: Platz, Emoji, Pille) – nachgeladen mit dem ersten Sticker
 * (renderer/lazy.js, Teil „stickerView“, klein). Das Medium kommt über „media“ mit sticker: true (am Computer auf der Platte
 * gemerkt wie Fotos); bis dahin das Standbild einer Datei. Liegt es noch nicht auf dem Handy (ready: false), lässt die
 * Anfrage es laden – die Nachricht kommt dann mit ready: true wieder und wird neu gezeichnet. Lottie spielt stickerpanel.js.
 * Was scheitert, wird erst nach RETRY_MS wieder gefragt (neu gezeichnete Zeilen fragten sonst jedes Mal).
 */
const MeshStickerView = (() => {
  const RETRY_MS = 30000;
  /** Nachricht + ready → Zeitpunkt des letzten Fehlschlags bzw. der Bitte ans Handy, es zu laden. */
  const failed = new Map();

  /** Schlüssel im Bildspeicher: je Sticker (SHA-256) einmal – derselbe Sticker in vielen Nachrichten lädt nur einmal. */
  const key = (m) => (m.sticker.id ? `st:${m.sticker.id}` : `${m.id}#st`);

  /** Medium eines Stickers in einer Nachricht als Adresse. */
  const load = (m, urgent = true) => cachedMedia(key(m), () => fetchMedia('media', { message: m.id, sticker: true }), { urgent });

  /**
   * Bild in box (aus sticker.js: div.sticker mit img, Ersatztext im title); visible: box ist schon zu sehen. Sonst lädt es erst,
   * wenn sie (gleich) zu sehen ist – mit der Liste, in der sie gerade gebaut wird (MeshMediaLoad.withRoot).
   */
  function fill(box, m, visible = false) {
    const s = m.sticker;
    const img = box.querySelector('img');
    const show = (url, full) => {
      if (full) img.dataset.full = img.alt = box.title;
      if (full || !img.dataset.full) setImageSource(img, url);
    };
    const ready = !s.lottie && cachedUrl(key(m));
    if (ready) {
      show(ready, true);
      return;
    }
    const go = () => {
      if (m.file?.thumb) loadMedia(`${m.id}#thumb`, { message: m.id, thumb: true }, { urgent: false }).then((url) => show(url, false), () => {});
      const k = m.id + s.ready;
      if (Date.now() - (failed.get(k) || 0) < RETRY_MS) return;
      if (s.ready && s.lottie) {
        MeshLazy.run('stickers', () => MeshStickerPanel.playLottie(box, img, m));
        return;
      }
      if (!s.ready) failed.set(k, Date.now());
      load(m, false).then(
        (url) => show(url, true),
        () => failed.set(k, Date.now()),
      );
    };
    if (visible) go();
    else MeshMediaLoad.whenVisible(box, go);
  }

  return Object.freeze({ key, load, fill });
})();

