/*! MeshUp im Browser 0.1.0+d1ea4123 – nachgeladen */

// ---- src/renderer/stickerview.js ----
"use strict";
const MeshStickerView = (() => {
  const RETRY_MS = 3e4;
  const failed = /* @__PURE__ */ new Map();
  const key = (m) => m.sticker.id ? `st:${m.sticker.id}` : `${m.id}#st`;
  const load = (m, urgent = true) => cachedMedia(key(m), () => fetchMedia("media", { message: m.id, sticker: true }), { urgent });
  function fill(box, m, visible = false) {
    const s = m.sticker;
    const img = box.querySelector("img");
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
      if (m.file?.thumb) loadMedia(`${m.id}#thumb`, { message: m.id, thumb: true }, { urgent: false }).then((url) => show(url, false), () => {
      });
      const k = m.id + s.ready;
      if (Date.now() - (failed.get(k) || 0) < RETRY_MS) return;
      if (s.ready && s.lottie) {
        MeshLazy.run("stickers", () => MeshStickerPanel.playLottie(box, img, m));
        return;
      }
      if (!s.ready) failed.set(k, Date.now());
      load(m, false).then(
        (url) => show(url, true),
        () => failed.set(k, Date.now())
      );
    };
    if (visible) go();
    else MeshMediaLoad.whenVisible(box, go);
  }
  return Object.freeze({ key, load, fill });
})();

