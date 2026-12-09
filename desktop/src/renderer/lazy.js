'use strict';

/*
 * Teile der Oberfläche, die erst bei Bedarf da sein müssen: Emoji-Daten (Auswahl, „:“-Vorschläge), Ton und Bild der Anrufe,
 * die Karte und der Status-Editor. Am Computer lädt index.html alles gleich (lokale Dateien) – dann ist jedes Teil sofort bereit. Im Browser
 * (tools/build-web.js) stehen sie nicht in app.js, sondern in eigenen Dateien, die hier beim ersten Gebrauch nachkommen;
 * so bleibt der Start klein. Gleiches Teil zugleich nur einmal; schlägt das Laden fehl, versucht es der nächste Gebrauch neu.
 *
 *   MeshLazy.ready('emoji')          → schon da?
 *   MeshLazy.load('emoji')           → Promise, wenn da
 *   MeshLazy.run('map', fn)          → fn gleich (wenn da) bzw. nach dem Laden; Fehler landen in der Konsole
 */
const MeshLazy = (() => {
  /* global MeshEmojiData, MeshCallCodec, MeshCallAudio, MeshVideoCall, MapView, MeshStickerView, MeshStickerPanel, MeshStickerEditor, MeshStoryEditor */
  /** Sticker: auch am Computer erst bei Bedarf (nicht in index.html), .css wird Stylesheet. */
  const STICKERS = ['stickerview.js', 'stickertexts.js', 'stickers.css', 'stickermask.js'];
  /** Teil → Dateien (der Reihe nach) und woran man erkennt, dass es da ist. */
  const PARTS = {
    emoji: { files: ['emojidata.js'], ready: () => typeof MeshEmojiData !== 'undefined' },
    callMedia: {
      files: ['callcodec.js', 'callmedia.js'],
      ready: () => typeof MeshCallCodec !== 'undefined' && typeof MeshCallAudio !== 'undefined' && typeof MeshVideoCall !== 'undefined',
    },
    map: { files: ['mapview.js'], ready: () => typeof MapView === 'function' },
    // Status-Editor (sendview.js): am Computer gleich da (index.html), im Browser erst beim ersten Status.
    storyEditor: { files: ['storyedit.js'], ready: () => typeof MeshStoryEditor !== 'undefined' },
    stickerView: { files: STICKERS.slice(0, 1), ready: () => typeof MeshStickerView !== 'undefined' },
    stickers: { files: [...STICKERS, 'stickerpanel.js'], ready: () => typeof MeshStickerPanel !== 'undefined' },
    stickerEditor: { files: [...STICKERS, 'stickereditor.js'], ready: () => typeof MeshStickerEditor !== 'undefined' },
  };
  const scripts = new Map();
  const parts = new Map();

  function script(src) {
    if (!scripts.has(src)) {
      scripts.set(
        src,
        new Promise((resolve, reject) => {
          const el = document.createElement(/\.css$/.test(src) ? 'link' : 'script');
          if (el.tagName === 'LINK') Object.assign(el, { rel: 'stylesheet', href: src });
          else el.src = src;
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

  return Object.freeze({ ready, load, run, file: script });
})();
