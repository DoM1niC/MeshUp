'use strict';

/*
 * Teile der Oberfläche, die erst bei Bedarf da sein müssen: Emoji-Daten (Auswahl, „:“-Vorschläge), Ton und Bild der Anrufe
 * und die Karte. Am Computer lädt index.html alles gleich (lokale Dateien) – dann ist jedes Teil sofort bereit. Im Browser
 * (tools/build-web.js) stehen sie nicht in app.js, sondern in eigenen Dateien, die hier beim ersten Gebrauch nachkommen;
 * so bleibt der Start klein. Gleiches Teil zugleich nur einmal; schlägt das Laden fehl, versucht es der nächste Gebrauch neu.
 * Die Sticker (Stufe 35) kommen auch am Computer erst bei Bedarf – sie stehen nicht in index.html: Auswahl und Ansicht
 * (stickerpanel.js), der Editor (stickermask.js, stickereditor.js), ihre Stile (stickers.css, eine Datei .css wird als
 * Stylesheet eingehängt) und die fremden Bibliotheken aus tools/vendor.js (ONNX Runtime Web, lottie-web).
 *
 *   MeshLazy.ready('emoji')          → schon da?
 *   MeshLazy.load('emoji')           → Promise, wenn da
 *   MeshLazy.run('map', fn)          → fn gleich (wenn da) bzw. nach dem Laden; Fehler landen in der Konsole
 */
const MeshLazy = (() => {
  /* global MeshEmojiData, MeshCallCodec, MeshCallAudio, MeshVideoCall, MapView, MeshStickerPanel, MeshStickerEditor, lottie, ort */
  /** Teil → Dateien (der Reihe nach) und woran man erkennt, dass es da ist. */
  const PARTS = {
    emoji: { files: ['emojidata.js'], ready: () => typeof MeshEmojiData !== 'undefined' },
    callMedia: {
      files: ['callcodec.js', 'callmedia.js'],
      ready: () => typeof MeshCallCodec !== 'undefined' && typeof MeshCallAudio !== 'undefined' && typeof MeshVideoCall !== 'undefined',
    },
    map: { files: ['mapview.js'], ready: () => typeof MapView === 'function' },
    stickers: { files: ['stickers.css', 'stickermask.js', 'stickerpanel.js'], ready: () => typeof MeshStickerPanel !== 'undefined' },
    stickerEditor: { files: ['stickers.css', 'stickermask.js', 'stickereditor.js'], ready: () => typeof MeshStickerEditor !== 'undefined' },
    lottie: { files: ['vendor/lottie_light.min.js'], ready: () => typeof lottie !== 'undefined' },
    ort: { files: ['vendor/ort/ort.wasm.min.js'], ready: () => typeof ort !== 'undefined' },
  };
  const scripts = new Map();
  const parts = new Map();

  /** Skript bzw. (Endung .css) Stylesheet einhängen; erledigt, sobald es geladen ist. */
  function script(src) {
    if (!scripts.has(src)) {
      scripts.set(
        src,
        new Promise((resolve, reject) => {
          const css = /\.css$/.test(src);
          const el = document.createElement(css ? 'link' : 'script');
          if (css) {
            el.rel = 'stylesheet';
            el.href = src;
          } else {
            el.src = src;
          }
          el.onload = () => resolve();
          el.onerror = () => {
            scripts.delete(src);
            el.remove();
            reject(new Error(`${src} nicht geladen`));
          };
          document.head.append(el);
        }),
      );
    }
    return scripts.get(src);
  }

  function ready(name) {
    return !!PARTS[name]?.ready();
  }

  function load(name) {
    const part = PARTS[name];
    if (!part) return Promise.reject(new Error(`unbekannter Teil ${name}`));
    if (part.ready()) return Promise.resolve();
    if (!parts.has(name)) {
      const p = part.files
        .reduce((chain, file) => chain.then(() => script(file)), Promise.resolve())
        .then(() => {
          if (!part.ready()) throw new Error(`${name} unvollständig`);
        });
      p.catch(() => parts.delete(name));
      parts.set(name, p);
    }
    return parts.get(name);
  }

  function run(name, fn) {
    if (ready(name)) return fn();
    load(name)
      .then(fn)
      .catch((e) => console.warn(e?.message || e));
    return undefined;
  }

  return Object.freeze({ ready, load, run });
})();
