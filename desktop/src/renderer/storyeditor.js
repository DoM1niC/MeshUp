'use strict';
/* global h, icon, t, api, toast, errorText, canUse, lockTitle, closeFloating, openEmojiPanel, attachEmojiSuggest, fetchMedia,
   cachedMedia, itemBitmap, releaseFiles, S, MeshStoryLayers, MeshStoryCards, MeshStoryPickers, MeshTextFormat, MeshEmoticons, MeshLinks */

/*
 * Status-Editor am Computer wie in der App (ui/stories/StoryEditorScreen.kt): auf ein Foto, ein Video oder eine Farbfläche
 * kommen Texte (zehn Schriften, Schnitt, Ausrichtung, Farbe samt eigener, Umrandung, Kasten, Neon, Schatten, freie Größe),
 * Emojis und Sticker aus der eigenen Sammlung, weitere Fotos, eine Wetter- und eine Musikkarte und Zeichnungen (Stift, Marker,
 * Neon, Radierer). Eine Farbfläche öffnet sich gleich zum Schreiben; ein Klick daneben schreibt einen weiteren Text.
 *
 * Maus: Klick auf Text bearbeitet ihn, Klick auf eine Karte wechselt zwischen breit und 1:1, Ziehen verschiebt (rastet in der
 * Mitte ein; über dem Papierkorb unten losgelassen ist die Ebene weg), Griff unten rechts vergrößert, Griff oben dreht – oder
 * Mausrad bzw. Umschalt + Mausrad. Tastatur: Tab wählt die Ebenen der Reihe nach, Pfeiltasten verschieben, + und − ändern die
 * Größe, [ und ] drehen, Eingabe bzw. F2 bearbeitet Text bzw. wechselt die Karte, Entf entfernt, Strg+Z macht rückgängig.
 *
 * Gezeichnet wird mit denselben Maßen wie in der App (storylayers.js, Karten in storycards.js) von einer einzigen Routine
 * (paintAll) – für die Vorschau wie für das, was hinausgeht (render): Fotos und Farbflächen als fertiges Bild, das geht mit jedem
 * Handy; für Videos ein durchsichtiges Bild, das das Handy beim Umwandeln darüberlegt, ebenso Musik (Stufe 68, phonecompat.js
 * storyTools, storyOverlay). Kennt das Handy das noch nicht (Stufe 40 bis 67), bleibt es bei Videos beim alten Umfang (basic) und
 * die Ebenen gehen als Daten hinaus (requestOf). Wetter und Musik fragt das Handy ab, nie der Computer selbst.
 *
 * Der Entwurf hängt am Teil der Sendeansicht (item.story) – Wechsel zu einem anderen Teil und zurück behält ihn.
 */
const MeshStoryEditor = (() => {
  const L = MeshStoryLayers;
  /** Mindest-Trefferfläche kleiner Ebenen (Maus: kleiner als die 48 dp am Handy). */
  const MIN_TOUCH = 28;
  /** Einrasten in der Mitte bis so weit daneben (Pixel). */
  const SNAP_PX = 6;
  /** Ab so viel Bewegung wird aus einem Klick ein Ziehen. */
  const DRAG_SLOP = 3;
  /** So lange nach dem Öffnen gilt ein Klick auf den Schleier noch dem vorigen (Doppelklick), nicht „Fertig“. */
  const VEIL_GUARD_MS = 350;
  /** Farben, für die es einen Namen gibt (die ersten der Palette); die übrigen heißen nach ihrem Wert. */
  const COLOR_NAMES = ['white', 'black', 'red', 'orange', 'yellow', 'green', 'blue', 'purple', 'pink'];
  /** Fertiges Bild: Farbfläche 1080 × 1920, Fotos höchstens so groß (wie decodeScaled am Handy). */
  const MAX_SIDE = 2048;
  /** Breite des Bilds über einem Video wie renderVideoOverlay in der App: quer bzw. hoch. */
  const OVERLAY_WIDTH = { wide: 1280, tall: 720 };

  // ------------------------------------------------------------------ Sticker und Schrift

  /** Bild aus Bytes – nie von einer meshup-media:-Adresse: Damit ließe das Canvas das fertige Bild nicht mehr heraus. */
  function imageOf(blob) {
    return new Promise((resolve, reject) => {
      const url = URL.createObjectURL(blob);
      const img = new Image();
      img.onload = () => {
        URL.revokeObjectURL(url);
        resolve(img);
      };
      img.onerror = () => {
        URL.revokeObjectURL(url);
        reject(new Error(t('photo_unavailable')));
      };
      img.src = url;
    });
  }

  /** Standbild eines Stickers aus der Sammlung des Handys („stickerMedia“ mit still) – wie StickerStore.image beim Einbrennen. */
  const STICKERS = new Map();
  function stickerImage(id) {
    if (!STICKERS.has(id)) {
      const params = { sticker: id, still: true };
      const load = async () => {
        if (api.mediaCachedBytes) return imageOf(new Blob([await api.mediaCachedBytes('stickerMedia', params)]));
        // Im Browser eine blob:-Adresse derselben Seite.
        const img = new Image();
        img.src = await cachedMedia(`sts:${id}`, () => fetchMedia('stickerMedia', params));
        await img.decode();
        return img;
      };
      const p = load().catch(() => {
        STICKERS.delete(id);
        throw new Error(t('story_sticker_failed'));
      });
      p.catch(() => {});
      STICKERS.set(id, p);
    }
    return STICKERS.get(id);
  }

  /** Breite eines Textes in Schrift px (format wie in storylayers.js, style = Stelle darin) – gemerkt je Schrift. */
  const measureCtx = document.createElement('canvas').getContext('2d');
  let measureFont = '';
  function measure(s, px, format = L.PHOTO_FORMAT, style = null) {
    const f = L.fontCss(format, px, style);
    if (f !== measureFont) {
      measureCtx.font = f;
      measureFont = f;
    }
    return measureCtx.measureText(s).width;
  }
  const parse = (text) => MeshTextFormat.parse(text);

  /** Schriften geladen (sonst mäße das Canvas mit einer Ersatzschrift und bräche anders um als am Ende). names: Schlüssel aus FONTS. */
  const FONT_LOADS = new Map();
  function fontsReady(names = ['classic']) {
    const one = (name) => {
      if (!FONT_LOADS.has(name)) {
        const base = { ...L.CANVAS_FORMAT, font: name };
        const cuts = [base, { ...base, bold: true }, ...(name === 'classic' ? [{ ...base, italic: true }] : [])];
        const p = document.fonts?.load
          ? Promise.all(cuts.map((f) => document.fonts.load(L.fontCss(f, 24), 'aÄĀ')))
              .catch(() => FONT_LOADS.delete(name))
              .then(() => {
                measureFont = '';
              })
          : Promise.resolve();
        FONT_LOADS.set(name, p);
      }
      return FONT_LOADS.get(name);
    };
    return Promise.all([...new Set(['classic', ...names])].map(one));
  }
  const fontsOf = (draft) => draft.layers.filter((l) => l.kind === 'text').map((l) => L.formatOf(l).font);

  // ------------------------------------------------------------------ Zeichnen

  /** Schatten unter Text ohne Hervorhebung wie setShadowLayer am Handy – im Canvas in Gerätepixeln, also selbst gedreht. */
  function setShadow(g, px, rotation, k) {
    const r = L.STYLE.SHADOW_RADIUS * px * k;
    const off = L.rotate({ x: 0, y: L.STYLE.SHADOW_DY * px * k }, rotation);
    g.shadowColor = 'rgba(0, 0, 0, 0.4)';
    // Skia: Unschärfe-Radius → Sigma 0,57735 · r + 0,5; das Canvas nimmt das Doppelte des Sigmas.
    g.shadowBlur = 2 * (0.57735 * r + 0.5);
    g.shadowOffsetX = off.x;
    g.shadowOffsetY = off.y;
  }

  function clearShadow(g) {
    g.shadowColor = 'transparent';
    g.shadowBlur = 0;
    g.shadowOffsetX = 0;
    g.shadowOffsetY = 0;
  }

  /** In einer eigenen, durchsichtigen Ebene zeichnen und als Ganzes mit alpha darüberlegen (x, y, w, hh in Pixeln von g; k = Gerätepixel je Pixel). */
  function withLayer(g, x, y, w, hh, k, alpha, draw) {
    const off = document.createElement('canvas');
    off.width = Math.max(1, Math.ceil(w * k));
    off.height = Math.max(1, Math.ceil(hh * k));
    const c = off.getContext('2d');
    c.scale(k, k);
    c.translate(-x, -y);
    draw(c);
    g.save();
    g.globalAlpha *= alpha;
    g.drawImage(off, x, y, off.width / k, off.height / k);
    g.restore();
  }

  /** Alle Zeilen in der Schrift der Ebene: each(text, x, y) je Stück gleichen Schnitts. */
  function eachPart(g, lay, each) {
    g.textAlign = 'left';
    g.textBaseline = 'alphabetic';
    for (const line of lay.lines) {
      for (const part of line.parts) {
        g.font = L.fontCss(lay.format, lay.px, part.style);
        each(part.text, part.left, line.baseline, part, line);
      }
    }
  }

  /** Buchstaben samt Linien (unter- bzw. durchgestrichen) in der gesetzten Füllfarbe. */
  function fillLines(g, lay) {
    eachPart(g, lay, (text, x, y) => g.fillText(text, x, y));
    const f = L.fontOf(lay.format);
    const rule = (from, width, y) => g.fillRect(from, y, width, Math.max(1, f.thick * lay.px));
    for (const line of lay.lines) {
      if (!line.text) continue;
      if (lay.format.underline) rule(line.left, line.width, line.baseline + f.under * lay.px);
      for (const part of line.parts) if (lay.format.strike || part.style?.strike) rule(part.left, part.width, line.baseline - f.strike * lay.px);
    }
  }

  /**
   * Effekt hinter dem gesetzten Text lay (oben links bei 0, 0) – wie drawTextHighlight in der App: Umrandung als Strich um dieselben
   * Buchstaben, Kasten hinter jeder Zeile, Neon als Leuchten um sie, Schatten als Block nach rechts unten; die Deckkraft gilt für den
   * Effekt als Ganzes. k = Gerätepixel je Pixel.
   */
  function drawHighlight(g, lay, hl, textColor, k) {
    const px = lay.fontPx;
    const color = L.css(L.highlightColor(hl, textColor));
    const alpha = Math.round(hl.alpha * 255) / 255;
    const draw = (c) => {
      c.fillStyle = color;
      if (hl.kind === 'outline') {
        c.lineWidth = L.strokePx(hl, px);
        c.lineJoin = 'round';
        c.lineCap = 'round';
        c.strokeStyle = color;
        eachPart(c, lay, (text, x, y) => c.strokeText(text, x, y));
      } else if (hl.kind === 'neon') {
        const reach = L.HIGHLIGHT.GLOW[hl.weight] * px;
        for (const part of [1, 0.6, 0.3]) {
          c.shadowColor = color;
          c.shadowBlur = 2 * (0.57735 * reach * part * k + 0.5);
          fillLines(c, lay);
        }
        clearShadow(c);
      } else if (hl.kind === 'shadow') {
        const depth = L.HIGHLIGHT.DEPTH[hl.weight] * px;
        const steps = L.HIGHLIGHT.SHADOW_STEPS;
        for (let i = steps; i >= 1; i--) {
          c.save();
          c.translate((depth * i) / steps, (depth * i) / steps);
          fillLines(c, lay);
          c.restore();
        }
      } else {
        // Ein Pfad, einmal gefüllt: Wo sich Kästen überlappen, wird es nicht dunkler.
        const f = L.fontOf(lay.format);
        c.beginPath();
        for (const b of L.boxes(lay.lines, px, f.ascent * f.scale, f.descent * f.scale)) c.roundRect(b.left, b.top, b.right - b.left, b.bottom - b.top, L.boxRadius(px));
        c.fill();
      }
    };
    if (alpha >= 1 || hl.kind === 'box') {
      g.save();
      g.globalAlpha *= alpha;
      draw(g);
      g.restore();
      return;
    }
    // Durchscheinend: erst deckend in eine eigene Ebene, dann als Ganzes – überlappende Striche werden nicht dunkler.
    const m = L.marginPx(hl, px);
    withLayer(g, -m, -m, lay.wrap + 2 * m, lay.height + 2 * m, k, alpha, draw);
  }

  /** Gesetzten Text (lay von L.layoutLayer, oben links bei 0, 0) zeichnen: Effekt, dann die Zeilen – Text auf Fotos ohne Effekt mit Schatten. */
  function drawTextBlock(g, layer, lay, k) {
    const hl = L.highlightOf(layer);
    if (hl.kind !== 'none') drawHighlight(g, lay, hl, layer.color, k);
    const code = layer.canvas ? lay.lines.flatMap((line) => line.parts.filter((p) => p.style?.code).map((p) => [p, line])) : [];
    const f = L.fontOf(lay.format);
    g.fillStyle = 'rgba(0, 0, 0, 0.2)';
    for (const [p, line] of code) g.fillRect(p.left, line.baseline - f.top * lay.px, p.width, (f.top + f.bottom) * lay.px);
    g.fillStyle = L.css(layer.kind === 'emoji' ? 0xffffffff : layer.color);
    if (!layer.canvas && L.shadow(layer)) setShadow(g, lay.fontPx, layer.rotation || 0, k);
    fillLines(g, lay);
    clearShadow(g);
  }

  /** Pinsel wie drawStoryStroke in der App: [Deckkraft, Breite im Verhältnis zur eingestellten, weiß]. */
  const BRUSH_PASSES = {
    pen: [[1, 1, false]],
    marker: [[0.45, 2.6, false]],
    neon: [[0.12, 3.6, false], [0.18, 2.6, false], [0.35, 1.8, false], [1, 1.15, false], [0.92, 0.55, true]],
    eraser: [[1, 2.6, false]],
  };

  function drawStrokes(g, W, H, strokes) {
    g.lineCap = 'round';
    g.lineJoin = 'round';
    for (const s of strokes) {
      if (!s.points.length) continue;
      const path = new Path2D();
      s.points.forEach(([x, y], i) => (i ? path.lineTo(x * W, y * H) : path.moveTo(x * W, y * H)));
      if (s.points.length === 1) path.lineTo(s.points[0][0] * W + 0.1, s.points[0][1] * H);
      const brush = BRUSH_PASSES[s.brush] ? s.brush : 'pen';
      g.save();
      if (brush === 'eraser') g.globalCompositeOperation = 'destination-out';
      for (const [alpha, width, white] of BRUSH_PASSES[brush]) {
        g.globalAlpha = alpha;
        g.strokeStyle = white ? '#fff' : L.css(brush === 'eraser' ? 0xff000000 : s.color);
        g.lineWidth = s.width * width * W;
        g.stroke(path);
      }
      g.restore();
    }
  }

  /** Farbe bzw. Verlauf einer Farbfläche, von oben links nach unten rechts (StoryCanvas.brush). */
  function fillStyle(g, W, H, fill) {
    if (fill.length === 1) return L.css(fill[0]);
    const gradient = g.createLinearGradient(0, 0, W, H);
    fill.forEach((c, i) => gradient.addColorStop(i / (fill.length - 1), L.css(c)));
    return gradient;
  }
  /** Dasselbe als CSS (Knöpfe der Auswahl; „to bottom right“ reicht für quadratische Felder). */
  const fillCss = (fill) => (fill.length === 1 ? L.css(fill[0]) : `linear-gradient(to bottom right, ${fill.map((c) => L.css(c)).join(', ')})`);

  /** Bild einer Karte im gewählten Format – einmal gezeichnet, für beide Formate gemerkt (cache teilen sich alle Kopien der Ebene). */
  function cardImage(layer) {
    const key = layer.square ? 'square' : 'wide';
    const { cache } = layer;
    if (!cache[key]) {
      const image = layer.kind === 'weather' ? MeshStoryCards.weather(layer.weather, layer.square) : MeshStoryCards.music(layer.music.track, layer.music.cover, layer.square);
      // Nach einem Neustart des Grafikprozesses ist sie leer: beim nächsten Zeichnen neu.
      image.addEventListener('contextlost', () => delete cache[key]);
      cache[key] = image;
    }
    return cache[key];
  }

  /**
   * Hintergrund, Striche und Ebenen in g (Bild W × H Pixel, dpr Gerätepixel je Pixel) wie drawStoryOverlays in der App: erst die
   * Farbfläche (nur draft.fill), dann die Striche, dann die Ebenen von hinten nach vorn, jede bei Maßstab 1 gesetzt, dann um ihre
   * Mitte gedreht und vergrößert. images: Sticker-ID → Bild (noch nicht geladen: ausgelassen); skip: Ebene, die gerade geschrieben
   * wird; fade: Ebene über dem Papierkorb.
   */
  function paintAll(g, W, H, dpr, draft, images, { skip = null, drawing = null, fade = null } = {}) {
    g.save();
    g.setTransform(dpr, 0, 0, dpr, 0, 0);
    if (draft.fill) {
      g.fillStyle = fillStyle(g, W, H, draft.fill);
      g.fillRect(0, 0, W, H);
    }
    const strokes = drawing ? [...draft.strokes, drawing] : draft.strokes;
    // Der Radierer nimmt nur Gezeichnetes weg: dann alle Striche in eine eigene Ebene.
    if (strokes.some((s) => s.brush === 'eraser')) withLayer(g, 0, 0, W, H, dpr, 1, (c) => drawStrokes(c, W, H, strokes));
    else drawStrokes(g, W, H, strokes);
    for (const raw of draft.layers) {
      if (raw.id === skip) continue;
      const layer = shownLayer(draft, raw);
      g.save();
      if (raw.id === fade) g.globalAlpha = 0.45;
      g.translate(layer.x * W, layer.y * H);
      g.rotate(((layer.rotation || 0) * Math.PI) / 180);
      g.scale(layer.scale, layer.scale);
      if (L.IMAGES.includes(layer.kind)) {
        const img = layer.kind === 'sticker' ? images.get(layer.sticker) : layer.kind === 'photo' ? layer.image : cardImage(layer);
        if (img) {
          const size = L.stickerSize(W, img.naturalWidth || img.width, img.naturalHeight || img.height);
          g.imageSmoothingQuality = 'high';
          g.drawImage(img, -size.w / 2, -size.h / 2, size.w, size.h);
        }
      } else {
        const lay = L.layoutLayer(layer, W, measure, parse);
        // Der Block steht mittig in der vollen Zeilenbreite – also mittig unter der Position.
        g.translate(-lay.wrap / 2, -lay.height / 2);
        drawTextBlock(g, layer, lay, layer.scale * dpr);
      }
      g.restore();
    }
    g.restore();
  }

  /** Ebene, wie sie gezeichnet wird: Text auf der Farbfläche mit seiner automatischen Größe und Farbe (L.shown). */
  const shownLayer = (draft, l) => (l.canvas ? L.shown(l, draft.fill, measure, parse) : l);

  // ------------------------------------------------------------------ Fertig zeichnen

  const canvasOf = (w, hh) => Object.assign(document.createElement('canvas'), { width: w, height: hh });
  const blobOf = (canvas, type, quality) => new Promise((resolve, reject) => canvas.toBlob((b) => (b ? resolve(b) : reject(new Error(t('photo_unavailable')))), type, quality));

  /** Bilder der Sticker im Entwurf (alle – fehlt eins, geht der Status nicht unvollständig hinaus). */
  async function stickersOf(draft) {
    const ids = [...new Set(draft.layers.filter((l) => l.kind === 'sticker').map((l) => l.sticker))];
    return new Map(await Promise.all(ids.map(async (id) => [id, await stickerImage(id)])));
  }

  /** Musik für „storyPost“ (Stufe 68) – nur die Kennung des Titels und der Ausschnitt; geholt wird er am Handy. maxMs: Länge des Videos. */
  function musicRequest(draft, maxMs = Infinity) {
    const m = L.musicOf(draft)?.music;
    if (!m) return {};
    const { id, title, artist, album, seconds } = m.track;
    return { music: { track: { id, title, artist, album, seconds }, startMs: m.range.startMs, endMs: Math.min(m.range.endMs, m.range.startMs + maxMs) } };
  }

  /**
   * Was von einem Teil der Sendeansicht hinausgeht, fertig für postStatuses (sendview.js):
   *  - {text, background, font}: schlichter Text auf einer Farbe – ein echter Textstatus.
   *  - {bytes, name, mime, size, …}: Farbfläche bzw. Foto als fertiges Bild; Texte mit Link stehen zusätzlich in der
   *    Bildunterschrift (im Bild ließe er sich nicht antippen).
   *  - {overlay, overlaySize …}: durchsichtiges Bild über dem Video (Stufe 68), bei älteren Handys {overlays, strokes}.
   * null: nichts darauf, das Teil geht, wie es ist.
   */
  async function render(item) {
    const draft = item.story;
    if (!draft || (!draft.fill && !L.hasContent(draft))) return null;
    if (item.as === 'video' && !canUse('storyOverlay')) return requestOf(item);
    const simple = draft.fill && L.plain(draft);
    if (simple) return { text: simple.text, background: hex(simple.background), font: simple.font };
    await fontsReady(fontsOf(draft));
    const images = await stickersOf(draft);
    if (item.as === 'video') {
      const aspect = draft.aspect || 9 / 16;
      const width = aspect >= 1 ? OVERLAY_WIDTH.wide : OVERLAY_WIDTH.tall;
      const canvas = canvasOf(width, Math.max(1, Math.trunc(width / aspect)));
      paintAll(canvas.getContext('2d'), canvas.width, canvas.height, 1, draft, images);
      const blob = await blobOf(canvas, 'image/png');
      return { overlay: new Uint8Array(await blob.arrayBuffer()), ...musicRequest(draft, videoMs(item)) };
    }
    let canvas;
    if (draft.fill) {
      canvas = canvasOf(L.CANVAS.WIDTH, L.CANVAS.HEIGHT);
    } else {
      const base = await itemBitmap(item);
      const k = Math.min(1, MAX_SIDE / Math.max(base.width, base.height));
      canvas = canvasOf(Math.max(1, Math.round(base.width * k)), Math.max(1, Math.round(base.height * k)));
      const g = canvas.getContext('2d');
      // Durchsichtiges auf Weiß, wie es der Editor zeigt.
      g.fillStyle = '#fff';
      g.fillRect(0, 0, canvas.width, canvas.height);
      g.imageSmoothingQuality = 'high';
      g.drawImage(base, 0, 0, canvas.width, canvas.height);
      base.close();
    }
    paintAll(canvas.getContext('2d'), canvas.width, canvas.height, 1, draft, images);
    const blob = await blobOf(canvas, 'image/jpeg', 0.95);
    const bytes = new Uint8Array(await blob.arrayBuffer());
    const file = { token: undefined, bytes, size: bytes.length, mime: 'image/jpeg', name: `${(item.name || 'status').replace(/\.[^.]*$/, '')}.jpg` };
    // Die Karte zum Link gehört zu einem Textstatus; unter einem Bild steht nur der Link selbst.
    return { ...file, ...(draft.fill ? { caption: L.caption(draft.layers, MeshLinks.findLinks), linkCard: false } : {}), ...musicRequest(draft) };
  }

  const hex = (c) => `#${(L.unsigned(c) & 0xffffff).toString(16).padStart(6, '0').toUpperCase()}`;
  /** Länge des Videos bzw. seines Ausschnitts, höchstens so lang wie ein Status. */
  function videoMs(item) {
    const max = S.profile?.storyVideoMaxMs || 90000;
    const ms = item.trim ? item.trim.endMs - item.trim.startMs : item.durationMs;
    return ms > 0 ? Math.min(ms, max) : max;
  }

  // ------------------------------------------------------------------ Editor

  /** Entwurf am Teil der Sendeansicht: Ebenen, Striche, Farbfläche (nur ohne Foto), nächste ID, Verlauf zum Rückgängigmachen. */
  function draftOf(item) {
    if (!item.story) item.story = { ...(item.as === 'canvas' ? { fill: item.fill || L.FILLS[0] } : {}), layers: [], strokes: [], nextId: 1, history: L.history() };
    return item.story;
  }

  /** Ebenen als Daten für „storyPost“ (Stufe 40) – nur für Videos an ein Handy unter Stufe 68, und nur, wenn es etwas gibt. */
  function requestOf(item) {
    if (!item?.story || !canUse('storyEditor')) return {};
    return L.toRequest(item.story.layers, item.story.strokes);
  }

  /** Angefangen? Dann fragt die Sendeansicht vor dem Verwerfen nach. */
  const started = (item) => L.hasContent(item?.story);

  /**
   * Eigenes Foto als Ebene: verkleinert, mit runden Ecken (StoryLayers.photo). Als ImageBitmap im Hauptspeicher (daher
   * willReadFrequently) – eine Fläche wäre nach einem Neustart des Grafikprozesses leer und das Foto damit weg.
   */
  async function photoImage(bitmap) {
    const k = Math.min(1, L.PHOTO.SIDE / Math.max(bitmap.width, bitmap.height));
    const canvas = canvasOf(Math.max(1, Math.round(bitmap.width * k)), Math.max(1, Math.round(bitmap.height * k)));
    const g = canvas.getContext('2d', { willReadFrequently: true });
    g.beginPath();
    g.roundRect(0, 0, canvas.width, canvas.height, L.PHOTO.RADIUS * Math.min(canvas.width, canvas.height));
    g.clip();
    g.imageSmoothingQuality = 'high';
    g.drawImage(bitmap, 0, 0, canvas.width, canvas.height);
    // Das Original in voller Größe gleich freigeben – übrig bleibt die verkleinerte Fassung.
    bitmap.close();
    return createImageBitmap(canvas);
  }

  /**
   * Editor an ein Teil der Sendeansicht hängen. item: das Teil (Entwurf in item.story); media: das gezeigte Medium – {img} für
   * ein Foto (der Editor legt es in einen Rahmen in seiner Größe), {frame, video} für ein Video (der Rahmen des Players, schon in
   * Videogröße) oder {fill: true} für eine Farbfläche; host: die Sendeansicht (dort liegen die Leisten beim Schreiben und
   * Zeichnen); onMode(mode): 'text', 'draw', 'fill' oder null; onChange(): Kopf neu (etwa Rückgängig); onEmptyClick(): Klick neben
   * die Ebenen ohne Auswahl (Video: abspielen bzw. anhalten); onPost(): Strg+Eingabe bzw. Senden beim Schreiben auf einer
   * Farbfläche. Liefert {el, tools(), escape(), hasLayers(), addPhoto(), destroy()} – el kommt an die Stelle des Mediums.
   */
  function attach({ item, media, host, onMode = () => {}, onChange = () => {}, onEmptyClick = null, onPost = () => {} }) {
    const draft = draftOf(item);
    const images = new Map();
    const canvas = h('canvas', { class: 'ste-canvas', 'aria-hidden': 'true' });
    const guideV = h('i', { class: 'ste-guide v', hidden: true });
    const guideH = h('i', { class: 'ste-guide h', hidden: true });
    const trash = h('div', { class: 'ste-trash', hidden: true, 'aria-hidden': 'true' }, icon('delete'));
    const hint = h('div', { class: 'ste-hint', hidden: true }, t('story_canvas_hint'));
    const del = h('button', { class: 'ste-del', type: 'button', title: t('remove'), 'aria-label': t('remove'), tabindex: '-1' }, icon('close'));
    const box = h(
      'div',
      { class: 'ste-select', hidden: true },
      h('span', { class: 'ste-h rotate', 'data-h': 'rotate', title: t('story_layer_rotate') }),
      h('span', { class: 'ste-h scale', 'data-h': 'scale', title: t('story_layer_scale') }),
      del,
    );
    const live = h('div', { class: 'ste-live', 'aria-live': 'polite' });
    const layerEl = h(
      'div',
      { class: 'ste-layer', tabindex: '0', role: 'group', 'aria-roledescription': t('story_layers'), 'aria-label': t('story_layers'), title: media.fill ? '' : t('story_layers_hint') },
      canvas,
      guideV,
      guideH,
      hint,
      trash,
      box,
      live,
    );
    let el;
    let frame;
    if (media.video) {
      frame = media.frame;
      // Über dem Video, unter Knopf und Leiste des Players (sie kommen danach).
      media.video.after(layerEl);
      el = null;
    } else {
      frame = h('div', { class: `ste-media${media.fill ? ' ste-fill' : ''}` }, media.img || null, layerEl);
      el = frame;
    }
    /** Video an ein Handy unter Stufe 68: nur, was es selbst einbrennen kann (Text, Umrandung, Kasten, Emojis, Sticker, Stift). */
    const basic = !!media.video && !canUse('storyOverlay');
    /** Auf Fotos und Farbflächen zeichnet der Computer selbst – das geht mit jedem Handy. */
    const usable = !media.video || canUse('storyEditor');

    let mode = null;
    let selected = null;
    let editingId = null;
    let drawing = null;
    let gesture = null;
    let modeEls = [];
    let destroyed = false;
    let drawColor = L.COLORS[2];
    let brush = 'pen';
    let strokeWidth = L.STYLE.STROKE_WIDTH;
    let customAt = { hue: 0.55, shade: 0.5 };
    let wheelBurst = 0;
    let keyBurst = 0;
    let frameRaf = 0;
    let sound = null;

    const W = () => layerEl.clientWidth;
    const H = () => layerEl.clientHeight;
    const geometry = () => ({ left: 0, top: 0, width: W(), height: H() });
    const aspectOf = () => (H() ? W() / H() : 9 / 16);
    const layerById = (id) => draft.layers.find((l) => l.id === id) || null;
    const point = (e) => {
      const r = layerEl.getBoundingClientRect();
      return { x: e.clientX - r.left, y: e.clientY - r.top };
    };
    function sizes() {
      const out = new Map();
      for (const l of draft.layers) {
        if (L.IMAGES.includes(l.kind) && !(l.w && l.h)) continue;
        out.set(l.id, L.layerSize(shownLayer(draft, l), W(), measure, parse));
      }
      return out;
    }

    /** Senkrechter Platz der Ebenen ohne except: [[von, bis], …] als Anteile der Bildhöhe (für neue Karten). */
    function taken(except = null) {
      const all = sizes();
      return draft.layers.flatMap((l) => {
        const size = l.id === except ? null : all.get(l.id);
        if (!size) return [];
        const a = ((l.rotation || 0) * Math.PI) / 180;
        const half = ((Math.abs(size.w * Math.sin(a)) + Math.abs(size.h * Math.cos(a))) * l.scale) / 2 / (H() || 1);
        return [[l.y - half, l.y + half]];
      });
    }

    function layerName(l) {
      if (!l) return '';
      if (l.kind === 'text') return t('story_layer_text', { text: l.text.length > 40 ? `${l.text.slice(0, 40)}…` : l.text });
      if (l.kind === 'emoji') return t('story_layer_emoji', { emoji: l.text });
      if (l.kind === 'photo') return t('photo');
      if (l.kind === 'weather') return [t('weather_layer'), l.weather.name].filter(Boolean).join(': ');
      if (l.kind === 'music') return `${t('dnsmusic_layer')}: ${l.music.track.title}`;
      return t('sticker');
    }

    // ---- Zeichnen und Auswahl

    function paint() {
      frameRaf = 0;
      if (destroyed) return;
      const w = W();
      const hh = H();
      if (!w || !hh) return;
      const dpr = Math.min(2, window.devicePixelRatio || 1);
      const cw = Math.round(w * dpr);
      const ch = Math.round(hh * dpr);
      if (canvas.width !== cw || canvas.height !== ch) {
        canvas.width = cw;
        canvas.height = ch;
      }
      const g = canvas.getContext('2d');
      g.clearRect(0, 0, cw, ch);
      paintAll(g, w, hh, dpr, draft, images, { skip: editingId, drawing, fade: gesture?.over ? gesture.id : null });
      hint.hidden = !media.fill || !!mode || L.hasContent(draft);
      if (!hint.hidden) hint.style.color = L.css(L.textColorOn(L.averageColor(draft.fill)));
      paintSelection();
    }

    function repaint() {
      if (!frameRaf) frameRaf = requestAnimationFrame(paint);
    }

    function paintSelection() {
      const l = mode ? null : layerById(selected);
      box.hidden = !l;
      if (!l) return;
      const size = sizes().get(l.id) || { w: MIN_TOUCH, h: MIN_TOUCH };
      Object.assign(box.style, {
        left: `${l.x * W()}px`,
        top: `${l.y * H()}px`,
        width: `${Math.max(size.w * l.scale, 16)}px`,
        height: `${Math.max(size.h * l.scale, 16)}px`,
        transform: `translate(-50%, -50%) rotate(${l.rotation || 0}deg)`,
      });
      // Drehgriff über der Ebene – läge er damit außerhalb des Bilds, auf der anderen Seite (nicht mitten im Drehen).
      if (gesture?.kind === 'rotate') return;
      const reach = L.rotate({ x: 0, y: Math.max(size.h * l.scale, 16) / 2 + 26 }, l.rotation || 0).y;
      const inside = (y) => y > 8 && y < H() - 8;
      box.classList.toggle('low', !inside(l.y * H() - reach) && inside(l.y * H() + reach));
    }

    function select(id, announce = true) {
      selected = id;
      layerEl.setAttribute('aria-label', id ? `${t('story_layers')}: ${layerName(layerById(id))}` : t('story_layers'));
      if (announce && id) live.textContent = layerName(layerById(id));
      paintSelection();
    }

    function guides(s) {
      guideV.hidden = !s?.centerX;
      guideH.hidden = !s?.centerY;
    }

    /** Vor jeder Änderung: Stand merken (Rückgängig), danach Kopf neu (der Knopf erscheint). */
    function remember() {
      draft.history.push(draft);
      onChange();
    }

    function replace(layer) {
      const i = draft.layers.findIndex((l) => l.id === layer.id);
      if (i >= 0) draft.layers[i] = layer;
    }

    function toFront(id) {
      const i = draft.layers.findIndex((l) => l.id === id);
      if (i >= 0 && i < draft.layers.length - 1) draft.layers.push(...draft.layers.splice(i, 1));
    }

    /** remembered: Der Stand davor ist schon gemerkt (über den Papierkorb gezogen). */
    function removeLayer(id, remembered = false) {
      if (!layerById(id)) return;
      if (!remembered) remember();
      draft.layers = draft.layers.filter((l) => l.id !== id);
      if (selected === id) select(null);
      live.textContent = t('story_layer_removed');
      changed();
    }

    /** Nach jeder Änderung an den Ebenen: neu zeichnen, Musik abgleichen, Kopf neu. */
    function changed() {
      repaint();
      syncMusic();
      onChange();
    }

    function undo() {
      const before = draft.history.undo();
      if (!before) return;
      draft.layers = before.layers;
      draft.strokes = before.strokes;
      if (draft.fill) draft.fill = before.fill;
      if (!layerById(selected)) select(null);
      for (const l of draft.layers) if (l.kind === 'sticker') loadSticker(l).catch(() => {});
      changed();
    }

    function full() {
      if (draft.layers.length < L.LIMITS.LAYERS) return false;
      toast(t('story_layers_full', { count: L.LIMITS.LAYERS }));
      return true;
    }

    function add(layer) {
      remember();
      draft.layers.push(layer);
      draft.nextId = Math.max(draft.nextId, layer.id + 1);
      select(layer.id);
      changed();
      layerEl.focus({ preventScroll: true });
    }

    function loadSticker(l) {
      if (images.has(l.sticker)) return Promise.resolve(images.get(l.sticker));
      return stickerImage(l.sticker).then((img) => {
        images.set(l.sticker, img);
        repaint();
        return img;
      });
    }

    function addEmoji(emoji) {
      if (!full()) add(L.emojiLayer(draft.nextId++, emoji));
    }

    function addSticker(id) {
      if (full()) return;
      stickerImage(id)
        .then((img) => {
          if (destroyed) return;
          images.set(id, img);
          add(L.stickerLayer(draft.nextId++, id, img.naturalWidth, img.naturalHeight));
        })
        .catch(() => toast(t('story_sticker_failed')));
    }

    /** Weiteres Foto als Ebene (file wie aus pickFiles bzw. der Zwischenablage). */
    async function addPhoto(file) {
      if (basic || !usable || full()) return;
      try {
        const image = await photoImage(await itemBitmap(file));
        if (destroyed) return;
        // Beim Schreiben eingefügt: der Text ist damit fertig.
        if (mode) closeMode();
        add(L.photoLayer(draft.nextId++, image));
      } catch (e) {
        toast(errorText(e));
      } finally {
        // Die Ebene hat ihr eigenes Bild.
        releaseFiles([file]);
      }
    }

    async function pickPhoto() {
      if (full()) return;
      try {
        const file = (await api.pickFiles({ media: true })).find((f) => /^image\//.test(f.mime));
        if (file) await addPhoto(file);
      } catch (e) {
        toast(errorText(e));
      }
    }

    // ---- Karten: Wetter und Musik (Stufe 68)

    /** Karte hinzufügen bzw. die vorhandene mit neuen Angaben ersetzen; allein auf leerer Farbfläche gleich 1:1. */
    async function putCard(kind, extra) {
      await fontsReady();
      if (destroyed) return;
      const old = kind === 'music' ? L.musicOf(draft) : null;
      if (old) {
        remember();
        replace({ ...old, ...extra, cache: {} });
        select(old.id);
        changed();
        return;
      }
      if (full()) return;
      const alone = !!draft.fill && !L.hasContent(draft);
      add(L.cardLayer(draft.nextId++, kind, { ...extra, cache: {} }, { alone, aspect: aspectOf(), taken: taken() }));
    }

    function switchCard(l) {
      remember();
      replace(L.switchCard(l, aspectOf(), taken(l.id)));
      select(l.id);
      live.textContent = t(l.square ? 'dnsmusic_wide' : 'dnsmusic_square');
      changed();
    }

    async function pickWeather() {
      if (full()) return;
      const weather = await MeshStoryPickers.weather();
      if (weather && !destroyed) await putCard('weather', { weather });
    }

    /** Musik aussuchen bzw. den Ausschnitt der vorhandenen ändern. */
    async function pickMusic() {
      const music = await MeshStoryPickers.music({ current: L.musicOf(draft)?.music || null, maxMs: videoMs(item), video: !!media.video });
      if (music && !destroyed) await putCard('music', { music });
    }

    /** Der gewählte Ausschnitt läuft im Editor in Schleife; ein Video ist solange stumm (wie später im Status). */
    function syncMusic() {
      const music = destroyed ? null : L.musicOf(draft)?.music || null;
      if (sound?.music === music) return;
      sound?.stop();
      sound = null;
      if (!music) return;
      const url = URL.createObjectURL(music.blob);
      const audio = new Audio(url);
      const video = media.video || null;
      const wasMuted = video?.muted;
      const from = music.range.startMs / 1000;
      const to = music.range.endMs / 1000;
      const rewind = () => {
        audio.currentTime = from;
        audio.play().catch(() => {});
      };
      const mute = () => {
        if (!video.muted) video.muted = true;
      };
      audio.addEventListener('loadedmetadata', rewind, { once: true });
      audio.addEventListener('timeupdate', () => audio.currentTime >= to - 0.03 && rewind());
      audio.addEventListener('ended', rewind);
      if (video) {
        mute();
        video.addEventListener('volumechange', mute);
      }
      sound = {
        music,
        audio,
        stop() {
          audio.pause();
          audio.removeAttribute('src');
          URL.revokeObjectURL(url);
          if (!video) return;
          video.removeEventListener('volumechange', mute);
          video.muted = wasMuted;
        },
      };
    }

    /** Emojis und Sticker wie im Editor der App: eine Auswahl mit den Reitern Emoji | Sticker (diese erst ab Stufe 35). */
    function openPicker(anchor) {
      if (document.querySelector('.emoji-panel:not(.leaving)')) return closeFloating();
      openEmojiPanel({
        anchor,
        onPick: (emoji) => addEmoji(emoji),
        stickers: canUse('stickers') ? { onPick: (s) => addSticker(s.id) } : null,
        onClose: () => layerEl.focus({ preventScroll: true }),
      });
      return undefined;
    }

    // ---- Maus

    layerEl.addEventListener('pointerdown', (e) => {
      if (e.button !== 0 || mode === 'text' || mode === 'fill') return;
      const p = point(e);
      if (mode === 'draw') {
        if (draft.strokes.length >= L.LIMITS.STROKES) {
          toast(t('story_strokes_full', { count: L.LIMITS.STROKES }));
          return;
        }
        e.preventDefault();
        layerEl.setPointerCapture(e.pointerId);
        drawing = { color: drawColor, width: strokeWidth, brush, points: [[clamp01(p.x / W()), clamp01(p.y / H())]] };
        repaint();
        return;
      }
      if (e.target === del || del.contains(e.target)) return;
      const handle = e.target.dataset?.h;
      const sel = layerById(selected);
      if (handle && sel) {
        e.preventDefault();
        layerEl.setPointerCapture(e.pointerId);
        const c = { x: sel.x * W(), y: sel.y * H() };
        gesture = { kind: handle, id: sel.id, start: { ...sel }, from: p, c, moved: false };
        return;
      }
      const hit = L.hitTest(draft.layers, sizes(), geometry(), p, MIN_TOUCH);
      if (!hit) {
        const had = selected != null;
        select(null);
        gesture = { kind: 'empty', had, from: p };
        return;
      }
      e.preventDefault();
      layerEl.focus({ preventScroll: true });
      layerEl.setPointerCapture(e.pointerId);
      select(hit.id);
      gesture = { kind: 'move', id: hit.id, start: { ...hit }, from: p, moved: false };
    });

    layerEl.addEventListener('pointermove', (e) => {
      const p = point(e);
      if (drawing) {
        const last = drawing.points.at(-1);
        const x = clamp01(p.x / W());
        const y = clamp01(p.y / H());
        if (Math.hypot((x - last[0]) * W(), (y - last[1]) * H()) >= 1) {
          drawing.points.push([x, y]);
          repaint();
        }
        return;
      }
      if (!gesture || gesture.kind === 'empty') return;
      if (!gesture.moved) {
        if (Math.hypot(p.x - gesture.from.x, p.y - gesture.from.y) < DRAG_SLOP) return;
        gesture.moved = true;
        remember();
        // Die bewegte Ebene kommt nach vorn – wie in der App.
        toFront(gesture.id);
      }
      const frameGeo = geometry();
      let raw;
      if (gesture.kind === 'move') {
        raw = L.moved(gesture.start, frameGeo, p.x - gesture.from.x, p.y - gesture.from.y);
      } else if (gesture.kind === 'scale') {
        const d0 = Math.max(4, Math.hypot(gesture.from.x - gesture.c.x, gesture.from.y - gesture.c.y));
        const d1 = Math.hypot(p.x - gesture.c.x, p.y - gesture.c.y);
        raw = { ...gesture.start, scale: L.clampScale(gesture.start.scale * (d1 / d0)) };
      } else {
        const turn = L.angleOf(gesture.c, p) - L.angleOf(gesture.c, gesture.from);
        raw = { ...gesture.start, rotation: L.normAngle(gesture.start.rotation + turn) };
      }
      // Einrasten wie in der App: beim Ziehen die Mitte, beim Drehen der Winkel; Alt hält es aus.
      const s = e.altKey || gesture.kind === 'scale' ? { layer: raw, centerX: false, centerY: false } : L.snap(raw, frameGeo, SNAP_PX);
      const next = gesture.kind === 'move' ? { ...s.layer, rotation: raw.rotation } : gesture.kind === 'rotate' ? { ...raw, rotation: s.layer.rotation } : s.layer;
      replace(next);
      if (gesture.kind === 'move') {
        gesture.over = L.overTrash(next);
        trash.hidden = false;
        trash.classList.toggle('over', gesture.over);
      }
      guides(gesture.kind === 'move' ? s : null);
      repaint();
    });

    const endPointer = (e) => {
      if (drawing) {
        const stroke = drawing;
        drawing = null;
        remember();
        draft.strokes.push(stroke);
        repaint();
        onChange();
        return;
      }
      const g = gesture;
      gesture = null;
      guides(null);
      trash.hidden = true;
      if (!g) return;
      const up = e.type === 'pointerup';
      if (g.kind === 'empty') {
        if (up && media.fill && usable) openText(null);
        else if (up && !g.had && onEmptyClick) onEmptyClick();
        return;
      }
      if (g.over && up) {
        removeLayer(g.id, true);
        return;
      }
      const l = layerById(g.id);
      if (g.moved) live.textContent = layerName(l);
      else if (up && g.kind === 'move' && l?.kind === 'text') openText(l);
      else if (up && g.kind === 'move' && L.CARDS.includes(l?.kind)) switchCard(l);
      repaint();
    };
    layerEl.addEventListener('pointerup', endPointer);
    layerEl.addEventListener('pointercancel', endPointer);

    del.addEventListener('click', (e) => {
      e.stopPropagation();
      if (selected != null) removeLayer(selected);
    });

    // Mausrad: Größe der Ebene unter dem Zeiger bzw. der gewählten; mit Umschalt drehen (der Browser macht daraus oft deltaX).
    layerEl.addEventListener(
      'wheel',
      (e) => {
        if (mode) return;
        const hit = L.hitTest(draft.layers, sizes(), geometry(), point(e), MIN_TOUCH) || layerById(selected);
        if (!hit) return;
        e.preventDefault();
        const delta = e.deltaY || e.deltaX;
        if (!delta) return;
        if (performance.now() - wheelBurst > 500) remember();
        wheelBurst = performance.now();
        select(hit.id, false);
        const next = e.shiftKey ? { ...hit, rotation: L.normAngle(hit.rotation + Math.sign(delta) * Math.min(15, Math.abs(delta) / 8)) } : { ...hit, scale: L.clampScale(hit.scale * Math.exp(-delta * 0.0015)) };
        replace(next);
        repaint();
      },
      { passive: false },
    );

    // ---- Tastatur (im Bild)

    layerEl.addEventListener('keydown', (e) => {
      if (mode || !usable) return;
      const l = layerById(selected);
      const step = (dx, dy) => {
        if (performance.now() - keyBurst > 600) remember();
        keyBurst = performance.now();
        replace(L.moved(l, geometry(), dx, dy));
      };
      if (e.key === 'Tab' && draft.layers.length) {
        // Tab wählt die Ebenen der Reihe nach; nach der letzten (bzw. vor der ersten) geht der Fokus weiter.
        const i = draft.layers.findIndex((x) => x.id === selected);
        const next = e.shiftKey ? (i < 0 ? draft.layers.length - 1 : i - 1) : i + 1;
        if (next < 0 || next >= draft.layers.length) {
          select(null);
          return;
        }
        e.preventDefault();
        select(draft.layers[next].id);
        return;
      }
      if (!l) {
        // Farbfläche ohne Auswahl: Eingabe schreibt einen weiteren Text (wie ein Klick daneben).
        if (e.key === 'Enter' && media.fill && !e.ctrlKey && !e.metaKey) {
          e.preventDefault();
          e.stopPropagation();
          openText(null);
        }
        return;
      }
      const big = e.shiftKey ? 10 : 1;
      const unit = Math.max(1, W() / 100) * big;
      if (e.key === 'Delete' || e.key === 'Backspace') removeLayer(l.id);
      else if (e.key === 'ArrowLeft') step(-unit, 0);
      else if (e.key === 'ArrowRight') step(unit, 0);
      else if (e.key === 'ArrowUp') step(0, -unit);
      else if (e.key === 'ArrowDown') step(0, unit);
      else if (e.key === '+' || e.key === '=' || e.key === '-') {
        if (performance.now() - keyBurst > 600) remember();
        keyBurst = performance.now();
        replace({ ...l, scale: L.clampScale(l.scale * (e.key === '-' ? 1 / 1.1 : 1.1)) });
      } else if (e.key === '[' || e.key === ']') {
        if (performance.now() - keyBurst > 600) remember();
        keyBurst = performance.now();
        replace({ ...l, rotation: L.normAngle(l.rotation + (e.key === '[' ? -15 : 15) / big) });
      } else if ((e.key === 'Enter' || e.key === 'F2') && !e.ctrlKey && !e.metaKey && l.kind === 'text') openText(l);
      else if (e.key === 'Enter' && !e.ctrlKey && !e.metaKey && L.CARDS.includes(l.kind)) switchCard(l);
      else return;
      e.preventDefault();
      e.stopPropagation();
      repaint();
    });

    // Strg+Z in der ganzen Ansicht (nicht in Eingabefeldern – dort macht es den Text rückgängig).
    const onDocKey = (e) => {
      if (destroyed || !(e.ctrlKey || e.metaKey) || e.altKey || e.key.toLowerCase() !== 'z' || e.shiftKey) return;
      if (e.target instanceof Element && e.target.closest('input:not([type="range"]), textarea, [contenteditable="true"]')) return;
      if (mode === 'text' || !draft.history.size) return;
      e.preventDefault();
      undo();
    };
    document.addEventListener('keydown', onDocKey);

    // ---- Modi

    function setMode(next) {
      for (const x of modeEls) x.remove();
      modeEls = [];
      mode = next;
      layerEl.classList.toggle('drawing', next === 'draw');
      host.classList.toggle('ste-mode', !!next);
      for (const m of ['text', 'draw', 'fill']) host.classList.toggle(`ste-mode-${m}`, next === m);
      closeFloating();
      paintSelection();
      repaint();
      onMode(next);
    }

    /** Knopf einer Auswahlreihe: genau einer ist gewählt. */
    const option = (on, label, cls, fn, ...content) =>
      h('button', { class: `${cls}${on ? ' on' : ''}`, type: 'button', role: 'radio', 'aria-checked': String(!!on), title: label, 'aria-label': label, onclick: fn }, ...content);
    /** Nach einem Klick baut sich die Reihe neu auf: Per Tastatur (detail 0) bleibt der Fokus auf demselben Knopf. */
    const refocus = (e, root, selector) => e?.detail === 0 && root.querySelector(selector)?.focus();

    /**
     * Farben zur Auswahl: die Palette, vorn auf Wunsch „Automatisch“ (auto: {on, pick}), am Ende eine eigene mit zwei Reglern
     * (Farbton, Helligkeit). current = gewählte Farbe (null = automatisch), onPick(farbe) bei jeder Änderung.
     */
    function colorPicker({ current, onPick, auto = null }) {
      let value = current;
      let custom = value != null && !L.PALETTE.includes(L.unsigned(value));
      const root = h('div', { class: 'ste-palette' });
      function pick(c, e, selector) {
        value = c;
        onPick(c);
        paintRow();
        refocus(e, root, selector);
      }
      function sliders() {
        const now = () => L.customColor(customAt.hue, customAt.shade);
        const slider = (key, label) => {
          const input = h('input', { class: `ste-custom ${key}`, type: 'range', min: '0', max: '1', step: '0.005', value: String(customAt[key]), 'aria-label': label });
          input.addEventListener('input', () => {
            customAt = { ...customAt, [key]: Number(input.value) };
            value = now();
            onPick(value);
            tint();
          });
          return input;
        };
        const wrap = h('div', { class: 'ste-customs' }, slider('hue', t('story_color_hue')), slider('shade', t('story_color_shade')));
        const tint = () => {
          wrap.style.setProperty('--pure', L.css(L.customColor(customAt.hue, 0.5)));
          root.querySelector('.ste-color.custom')?.style.setProperty('--own', L.css(now()));
        };
        queueMicrotask(tint);
        return wrap;
      }
      function paintRow() {
        const scrolled = root.querySelector('.ste-colors')?.scrollLeft || 0;
        root.replaceChildren(
          ...[
            custom ? sliders() : null,
            h(
              'div',
              { class: 'ste-colors', role: 'radiogroup', 'aria-label': t('story_color') },
              auto
                ? option(value == null, t('story_color_auto'), 'ste-color auto', (e) => {
                    custom = false;
                    pick(null, e, '.ste-color.auto');
                  }, 'A')
                : null,
              option(custom, t('story_color_custom'), 'ste-color custom', (e) => {
                custom = true;
                pick(L.customColor(customAt.hue, customAt.shade), e, '.ste-color.custom');
              }),
              L.PALETTE.map((c, i) => {
                const label = COLOR_NAMES[i] ? t(`story_color_${COLOR_NAMES[i]}`) : hex(c);
                const el = option(!custom && value != null && L.unsigned(value) === c, label, 'ste-color', (e) => {
                  custom = false;
                  pick(c, e, `.ste-color[data-c="${hex(c)}"]`);
                });
                el.dataset.c = hex(c);
                el.style.background = L.css(c);
                return el;
              }),
            ),
          ].filter(Boolean),
        );
        root.querySelector('.ste-colors').scrollLeft = scrolled;
      }
      paintRow();
      return root;
    }

    /** Senkrechter Keil-Regler wie in der App (Textgröße, Strichbreite): get/set als Stellung 0 unten … 1 oben, text = Wert zum Vorlesen. */
    function wedge({ label, get, set, text, after = () => {} }) {
      const knob = h('i', { class: 'ste-size-knob' });
      const root = h('div', { class: 'ste-size', role: 'slider', tabindex: '0', title: label, 'aria-label': label, 'aria-orientation': 'vertical', 'aria-valuemin': '0', 'aria-valuemax': '100' }, h('span', { class: 'ste-size-wedge' }), knob);
      root.sync = () => {
        const f = get();
        knob.style.top = `${(1 - f) * 100}%`;
        root.setAttribute('aria-valuenow', String(Math.round(f * 100)));
        root.setAttribute('aria-valuetext', text());
      };
      const put = (f) => {
        set(clamp01(f));
        root.sync();
      };
      root.addEventListener('pointerdown', (e) => {
        e.preventDefault();
        root.setPointerCapture(e.pointerId);
        const from = (ev) => {
          const r = root.getBoundingClientRect();
          put(1 - (ev.clientY - r.top - 14) / Math.max(1, r.height - 28));
        };
        from(e);
        const move = (ev) => from(ev);
        const up = () => {
          root.removeEventListener('pointermove', move);
          root.removeEventListener('pointerup', up);
          after();
        };
        root.addEventListener('pointermove', move);
        root.addEventListener('pointerup', up);
      });
      root.addEventListener('keydown', (e) => {
        const d = { ArrowUp: 0.05, ArrowRight: 0.05, ArrowDown: -0.05, ArrowLeft: -0.05, PageUp: 0.2, PageDown: -0.2 }[e.key];
        if (d != null) put(get() + d);
        else if (e.key === 'Home') put(0);
        else if (e.key === 'End') put(1);
        else return;
        e.preventDefault();
      });
      root.sync();
      return root;
    }

    const doneButton = (fn) => h('button', { class: 'ste-done', type: 'button', onclick: fn }, t('done'));

    /** Farben und Verläufe der Farbfläche; pick(fill) bei jeder Wahl. */
    function fillRow(pick) {
      const root = h('div', { class: 'ste-fills', role: 'radiogroup', 'aria-label': t('status_background') });
      const paintRow = () =>
        root.replaceChildren(
          ...L.FILLS.map((f, i) => {
            const el = option(draft.fill === f, `${t('status_background')} ${i + 1}`, 'ste-fill-dot', (e) => {
              if (draft.fill !== f) {
                pick(f);
                paintRow();
              }
              refocus(e, root, `.ste-fill-dot:nth-child(${i + 1})`);
            });
            el.style.background = fillCss(f);
            return el;
          }),
        );
      paintRow();
      return root;
    }

    /** Hintergrund wechseln: unten alle Farben und Verläufe, dahinter der Status, wie er damit aussieht. */
    function openFill() {
      select(null);
      setMode('fill');
      const row = fillRow((f) => {
        remember();
        draft.fill = f;
        repaint();
      });
      const bar = h('div', { class: 'ste-bar' }, h('span', { class: 'ste-bar-gap' }), doneButton(() => closeMode()));
      modeEls = [bar, h('div', { class: 'ste-panel' }, row)];
      host.append(...modeEls);
      row.querySelector('.on')?.focus({ preventScroll: true });
    }

    /** Zeichnen wie in der App: oben Rückgängig, die Pinsel und „Fertig“, links die Strichbreite, unten die Farben. */
    function openDraw() {
      if (!usable) return;
      select(null);
      setMode('draw');
      const undoBtn = h('button', { class: 'ste-round', type: 'button', title: t('story_undo'), 'aria-label': t('story_undo'), 'aria-keyshortcuts': 'Control+Z', onclick: () => undo() }, icon('undo'));
      const brushes = h('div', { class: 'ste-brushes', role: 'radiogroup', 'aria-label': t('story_brush') });
      const colors = colorPicker({
        current: drawColor,
        onPick: (c) => {
          drawColor = c;
          paintBrushes();
        },
      });
      const { MIN, MAX } = L.STROKE_RANGE;
      const width = wedge({
        label: t('story_brush_width'),
        get: () => (strokeWidth - MIN) / (MAX - MIN),
        set: (f) => {
          strokeWidth = MIN + f * (MAX - MIN);
          paintBrushes();
        },
        text: () => `${Math.round(((strokeWidth - MIN) / (MAX - MIN)) * 100)} %`,
      });
      const dot = h('i', { class: 'ste-width-dot' });
      width.append(dot);
      function paintBrushes() {
        const px = Math.max(3, strokeWidth * L.BRUSH_KINDS[brush] * W());
        Object.assign(dot.style, { width: `${px}px`, height: `${px}px`, background: brush === 'eraser' ? 'transparent' : L.css(drawColor), opacity: brush === 'marker' ? '0.45' : '1' });
        brushes.replaceChildren(
          ...(basic ? ['pen'] : Object.keys(L.BRUSH_KINDS)).map((b) =>
            option(b === brush, t(`story_brush_${b}`), `ste-round ste-brush ${b}`, (e) => {
              brush = b;
              paintBrushes();
              refocus(e, brushes, `.ste-brush.${b}`);
            }, icon({ pen: 'edit', marker: 'brush', neon: 'sparkle', eraser: 'eraser' }[b])),
          ),
        );
        // Der Radierer hat keine Farbe.
        colors.inert = brush === 'eraser';
        colors.classList.toggle('off', brush === 'eraser');
      }
      paintBrushes();
      const bar = h('div', { class: 'ste-bar' }, undoBtn, h('span', { class: 'ste-bar-gap' }), basic ? null : brushes, h('span', { class: 'ste-bar-gap' }), doneButton(() => closeMode()));
      modeEls = [bar, width, h('div', { class: 'ste-panel' }, colors)];
      host.append(...modeEls);
      layerEl.focus({ preventScroll: true });
    }

    function closeMode() {
      if (mode === 'text') modeEls.find((x) => x.classList.contains('ste-text'))?.finish?.();
      else setMode(null);
      layerEl.focus({ preventScroll: true });
    }

    /**
     * Text schreiben wie StoryTextEditor in der App: dahinter abgedunkelt, die Schrift so groß wie auf dem Bild bei Maßstab 1
     * (gleiche Zeilenbreite, gleiche Umbrüche), links der Regler für die Größe, unten Reiter für Schrift, Schnitt und Ausrichtung,
     * Farbe, Effekt und – auf einer Farbfläche – den Hintergrund. „Fertig“, Escape oder ein Klick daneben übernimmt; leer gelassen
     * fällt die Ebene weg.
     */
    function openText(layer = null) {
      if (!usable) return;
      if (!layer && full()) return;
      select(null);
      setMode('text');
      editingId = layer?.id ?? null;
      repaint();
      const onFill = layer ? !!layer.canvas : !!media.fill;
      let color = layer ? layer.color : onFill ? null : L.COLORS[0];
      let size = layer?.size ?? 1;
      let hl = { ...L.noHighlight(), ...(layer?.highlight || {}) };
      let format = { ...(onFill ? L.CANVAS_FORMAT : L.PHOTO_FORMAT), ...(layer?.format || {}) };
      let tab = basic ? 'color' : 'font';
      const opened = performance.now();
      const width = W();
      const area = h('textarea', {
        class: 'ste-input',
        rows: '1',
        maxlength: String(L.LIMITS.TEXT),
        spellcheck: 'true',
        'aria-label': t(onFill ? 'type_status' : 'story_text_tool'),
        placeholder: t(onFill ? 'type_status' : 'story_text_hint'),
      });
      area.value = layer?.text || '';
      attachEmojiSuggest(area, { box: () => block });
      const preview = h('canvas', { class: 'ste-input-paint', 'aria-hidden': 'true' });
      const block = h('div', { class: 'ste-input-block' }, preview, area);
      const sizeEl = wedge({
        label: t('story_text_size'),
        get: () => L.sliderFraction(size),
        set: (f) => {
          size = L.sliderSize(f);
          relayout();
        },
        text: () => `${Math.round(size * 100)} %`,
        after: () => area.focus(),
      });
      const top = h(
        'div',
        { class: 'ste-text-top' },
        doneButton(() => finish()),
        onFill ? h('button', { class: 'ste-round ste-post', type: 'button', title: t('post'), 'aria-label': t('post'), 'aria-keyshortcuts': 'Control+Enter', onclick: () => post() }, icon('send')) : null,
      );
      const row = h('div', { class: 'ste-tab-body' });
      const tabs = h('div', { class: 'ste-tabs', role: 'tablist' });
      // Dahinter abgedunkelt, damit man liest, was man schreibt – nur auf einer noch leeren Farbfläche nicht (wie dim in der App).
      const dim = !onFill || draft.layers.some((l) => l.id !== editingId) || draft.strokes.length > 0;
      const veil = h('div', { class: `ste-text${onFill ? ' on-fill' : ''}${dim ? ' dim' : ''}`, role: 'dialog', 'aria-label': t('story_text_tool') }, block, sizeEl, top, h('div', { class: 'ste-panel' }, row, tabs));

      /** Die Ebene mit dem, was gerade im Feld steht. */
      const current = (text) => ({ ...(layer || L.textLayer(0, { text: 'x', canvas: onFill })), text, color: color == null && !onFill ? L.COLORS[0] : color, size, highlight: hl, format, rotation: 0, scale: 1 });

      function relayout() {
        // Beim Schreiben steht der Text, wie er getippt ist (mit *…*); formatiert wird er nach „Fertig“.
        const text = area.value;
        const l = onFill ? L.shown(current(text || area.placeholder), draft.fill, measure) : current(text || ' ');
        const lay = L.layoutLayer({ ...l, text: text || ' ' }, width, measure);
        const sample = text ? lay : L.layoutLayer({ ...l, text: area.placeholder }, width, measure);
        const m = L.marginPx(hl, lay.fontPx);
        const f = L.fontOf(format);
        // Das Feld rechnet mit gleich hohen Zeilen, der gesetzte Text beginnt oben ohne halben Zeilenabstand.
        const lead = ((f.top + f.bottom) * lay.px - lay.lineHeight) / 2;
        Object.assign(area.style, {
          top: `${lead}px`,
          width: `${lay.wrap}px`,
          height: `${sample.lines.length * lay.lineHeight}px`,
          font: L.fontCss(format, lay.px),
          lineHeight: `${lay.lineHeight}px`,
          textAlign: format.align,
          // Auf einem hellen Kasten verschwände ein weißer Cursor – dort in der Farbe der Schrift.
          caretColor: hl.kind === 'box' || onFill ? L.css(l.color) : '#fff',
        });
        area.style.setProperty('--hint', onFill ? L.css(l.color) : '#fff');
        const fr = layerEl.getBoundingClientRect();
        const hr = host.getBoundingClientRect();
        const cx = fr.left + fr.width / 2 - hr.left;
        const cy = fr.top + fr.height / 2 - hr.top;
        Object.assign(block.style, { width: `${lay.wrap}px`, height: `${sample.height}px`, left: `${cx - lay.wrap / 2}px`, top: `${Math.max(onFill ? 8 : 72, cy - sample.height / 2)}px` });
        const dpr = Math.min(2, window.devicePixelRatio || 1);
        const pw = lay.wrap + 2 * m;
        const ph = lay.height + 2 * m;
        preview.width = Math.max(1, Math.ceil(pw * dpr));
        preview.height = Math.max(1, Math.ceil(ph * dpr));
        Object.assign(preview.style, { width: `${pw}px`, height: `${ph}px`, left: `${-m}px`, top: `${-m}px` });
        const g = preview.getContext('2d');
        g.setTransform(dpr, 0, 0, dpr, 0, 0);
        g.clearRect(0, 0, pw, ph);
        g.translate(m, m);
        if (text) drawTextBlock(g, { ...l, text }, lay, dpr);
        sizeEl.sync();
      }

      /** Nach einem Knopf: mit der Maus zurück in den Text, per Tastatur auf dem (neu gezeichneten) Knopf bleiben. */
      const keep = (e, selector) => (e?.detail === 0 ? veil.querySelector(selector)?.focus() : area.focus());

      const BODIES = {
        font: () => [
          h(
            'div',
            { class: 'ste-options ste-fonts', role: 'radiogroup', 'aria-label': t('font') },
            L.FONT_ORDER.map((name) => {
              const el = option(format.font === name, t(`story_font_${name}`), 'ste-option ste-font', (e) => {
                format = L.withFont(format, name, !onFill);
                paintTab();
                keep(e, `.ste-font[data-font="${name}"]`);
                fontsReady([name]).then(() => veil.isConnected && relayout());
              }, h('span', {}, t(`story_font_${name}`)));
              el.dataset.font = name;
              el.firstChild.style.font = L.fontCss({ ...L.CANVAS_FORMAT, font: name }, 16 * L.FONTS[name].scale);
              return el;
            }),
          ),
        ],
        format: () => [
          h(
            'div',
            { class: 'ste-options' },
            h(
              'div',
              { class: 'ste-group', role: 'group', 'aria-label': t('story_tab_format') },
              [['bold', 'formatBold'], ['italic', 'formatItalic'], ['underline', 'formatUnderline'], ['strike', 'formatStrike']].map(([key, glyph]) =>
                h('button', { class: `ste-option square ste-cut-${key}${format[key] ? ' on' : ''}`, type: 'button', 'aria-pressed': String(format[key]), title: t(`story_${key}`), 'aria-label': t(`story_${key}`), onclick: (e) => {
                  format = { ...format, [key]: !format[key] };
                  paintTab();
                  keep(e, `.ste-cut-${key}`);
                } }, icon(glyph)),
              ),
            ),
            h(
              'div',
              { class: 'ste-group', role: 'radiogroup', 'aria-label': t('story_align') },
              L.ALIGNS.map((a) =>
                option(format.align === a, t(`story_align_${a}`), `ste-option square ste-align-${a}`, (e) => {
                  format = { ...format, align: a };
                  paintTab();
                  keep(e, `.ste-align-${a}`);
                }, icon({ left: 'alignLeft', center: 'alignCenter', right: 'alignRight' }[a])),
              ),
            ),
          ),
        ],
        color: () => [
          colorPicker({
            current: color,
            auto: onFill,
            onPick: (c) => {
              color = c;
              paintTabs();
              relayout();
            },
          }),
        ],
        effect: () => {
          const kinds = h(
            'div',
            { class: 'ste-options', role: 'radiogroup', 'aria-label': t('story_tab_effect') },
            (basic ? L.BASIC_KINDS : L.KINDS).map((kind) =>
              option(hl.kind === kind, t(`story_highlight_${kind}`), `ste-option ste-kind-${kind}`, (e) => {
                hl = L.withKind(hl, kind);
                paintTab();
                keep(e, `.ste-kind-${kind}`);
              }, h('span', {}, t(`story_highlight_${kind}`))),
            ),
          );
          if (hl.kind === 'none') return [kinds];
          const range = h('input', { class: 'ste-opacity', type: 'range', min: '10', max: '100', step: '5', value: String(L.percent(hl.alpha)), 'aria-label': t('story_highlight_opacity') });
          const pct = h('span', { class: 'ste-pct' }, `${L.percent(hl.alpha)} %`);
          range.addEventListener('input', () => {
            hl = { ...hl, alpha: L.snapAlpha(Number(range.value) / 100) };
            pct.textContent = `${L.percent(hl.alpha)} %`;
            relayout();
          });
          const weights = L.weighted(hl)
            ? h(
                'div',
                { class: 'ste-group', role: 'radiogroup', 'aria-label': t('story_highlight_weight') },
                Object.keys(L.HIGHLIGHT.WEIGHTS).map((w) =>
                  option(hl.weight === w, `${t('story_highlight_weight')}: ${t(`story_size_${w}`)}`, `ste-option square ste-weight ${w}`, (e) => {
                    hl = { ...hl, weight: w };
                    paintTab();
                    keep(e, `.ste-weight.${w}`);
                  }, h('i', {})),
                ),
              )
            : null;
          return [
            h('div', { class: 'ste-alpha' }, weights, icon('opacity'), range, pct),
            colorPicker({
              current: hl.color,
              auto: true,
              onPick: (c) => {
                hl = { ...hl, color: c };
                relayout();
              },
            }),
            kinds,
          ];
        },
        fill: () => [
          fillRow((f) => {
            if (!veil.filled) remember();
            veil.filled = true;
            draft.fill = f;
            repaint();
            paintTabs();
            relayout();
          }),
        ],
      };
      const TABS = [
        ['font', 'font', () => h('span', { class: 'ste-aa' }, 'Aa')],
        ['format', 'story_tab_format', () => icon('alignCenter')],
        ['color', 'story_tab_color', () => h('i', { class: 'ste-dot', style: { background: L.css(color ?? L.textColorOn(L.averageColor(draft.fill || [0xff000000]))) } })],
        ['effect', 'story_tab_effect', () => icon('sparkle')],
        ['fill', 'status_background', () => h('i', { class: 'ste-dot square', style: { background: fillCss(draft.fill) } })],
      ].filter(([key]) => (basic ? key === 'color' || key === 'effect' : key !== 'fill' || onFill));

      function paintTabs() {
        tabs.replaceChildren(
          ...TABS.map(([key, label, glyph]) =>
            h('button', { class: `ste-tab ste-tab-${key}${tab === key ? ' on' : ''}`, type: 'button', role: 'tab', 'aria-selected': String(tab === key), title: t(label), 'aria-label': t(label), onclick: (e) => {
              tab = key;
              paintTab();
              keep(e, `.ste-tab-${key}`);
            } }, glyph()),
          ),
        );
      }

      function paintTab() {
        const scrolled = row.querySelector('.ste-fonts')?.scrollLeft || 0;
        row.replaceChildren(...BODIES[tab]().filter(Boolean));
        const fonts = row.querySelector('.ste-fonts');
        if (fonts) fonts.scrollLeft = scrolled;
        paintTabs();
        relayout();
      }

      function finish() {
        if (!veil.isConnected) return;
        // Getippte Emoticons, die noch dastehen, werden vorher zu Emojis (emoticons.js).
        const text = MeshEmoticons.finishField(area).trim();
        const old = layer ? layerById(layer.id) : null;
        editingId = null;
        setMode(null);
        if (old && !text) {
          removeLayer(old.id);
        } else if (old) {
          const next = { ...old, text, color, size, highlight: hl, format };
          if (JSON.stringify(next) !== JSON.stringify(old)) {
            remember();
            replace(next);
          }
          select(old.id);
        } else if (text) {
          add(L.textLayer(draft.nextId++, { text, color, size, highlight: hl, format, canvas: onFill, y: onFill ? L.textSpot(draft.layers) : null }));
        }
        repaint();
        layerEl.focus({ preventScroll: true });
      }
      veil.finish = finish;

      function post() {
        finish();
        onPost();
      }

      area.addEventListener('input', () => relayout());
      // Farben und Hintergründe mit der Maus gewählt: gleich weiterschreiben.
      row.addEventListener('click', (e) => {
        if (e.detail > 0 && e.target instanceof Element && e.target.closest('button')) area.focus();
      });
      veil.addEventListener('keydown', (e) => {
        if (e.key !== 'Enter' || !(e.ctrlKey || e.metaKey)) return;
        e.preventDefault();
        e.stopPropagation();
        if (onFill) post();
        else finish();
      });
      // Klick daneben (nicht auf Text und Knöpfe) übernimmt – wie „Fertig“; der zweite eines Doppelklicks zählt nicht.
      veil.addEventListener('pointerdown', (e) => {
        if (e.target !== veil) return;
        e.preventDefault();
        if (performance.now() - opened > VEIL_GUARD_MS) finish();
      });

      modeEls = [veil];
      host.append(veil);
      paintTab();
      fontsReady([format.font]).then(() => veil.isConnected && relayout());
      area.focus();
      area.setSelectionRange(area.value.length, area.value.length);
    }

    // ---- Größe

    function fitMedia() {
      const [mw, mh] = media.fill ? [L.CANVAS.WIDTH, L.CANVAS.HEIGHT] : [media.img?.naturalWidth, media.img?.naturalHeight];
      const stage = frame.parentElement;
      if (!mw || !mh || !stage) return;
      const cs = getComputedStyle(stage);
      const aw = stage.clientWidth - parseFloat(cs.paddingLeft) - parseFloat(cs.paddingRight);
      const ah = stage.clientHeight - parseFloat(cs.paddingTop) - parseFloat(cs.paddingBottom);
      if (aw <= 0 || ah <= 0) return;
      const scale = Math.min(aw / mw, ah / mh);
      frame.style.width = `${Math.max(1, Math.floor(mw * scale))}px`;
      frame.style.height = `${Math.max(1, Math.floor(mh * scale))}px`;
    }
    const resize = new ResizeObserver(() => {
      if (!media.video) fitMedia();
      repaint();
    });
    resize.observe(layerEl);
    // Nach einem Neustart des Grafikprozesses (Treiber, Absturz) ist die Fläche leer.
    canvas.addEventListener('contextrestored', repaint);
    if (!media.video) {
      if (media.fill || media.img.complete) fitMedia();
      else media.img.addEventListener('load', () => {
        fitMedia();
        repaint();
      }, { once: true });
      // Die Fläche selbst ändert sich mit dem Fenster.
      requestAnimationFrame(() => frame.parentElement && resize.observe(frame.parentElement));
    }
    for (const l of draft.layers) if (l.kind === 'sticker') loadSticker(l).catch(() => {});
    fontsReady(fontsOf(draft)).then(repaint);
    repaint();
    syncMusic();
    // Eine leere Farbfläche beginnt mit dem Schreiben – sobald sie im Fenster steht und ihre Größe hat.
    if (media.fill && !L.hasContent(draft)) {
      requestAnimationFrame(() => {
        if (destroyed || mode) return;
        fitMedia();
        openText(null);
      });
    }

    function tool(label, iconName, fn, { lock = null, cls = '', ...extra } = {}) {
      const why = !usable ? 'storyEditor' : lock;
      return h(
        'button',
        { class: `icon-btn ste-tool ${cls}`.trim(), type: 'button', title: why ? lockTitle(why, label) : label, 'aria-label': label, disabled: !!why, onclick: fn, ...extra },
        icon(iconName),
      );
    }

    return {
      el,
      /**
       * Werkzeuge für den Kopf der Sendeansicht wie oben rechts in der App. Wetter und Musik nur, wenn sie am Handy an sind
       * (S.storyTools); kennt das Handy sie noch nicht (vor Stufe 68), gesperrt mit Hinweis.
       */
      tools() {
        const old = !canUse('storyTools');
        const has = S.storyTools || {};
        return [
          draft.history.size && usable ? tool(t('story_undo'), 'undo', () => undo(), { 'aria-keyshortcuts': 'Control+Z' }) : null,
          media.fill ? tool(t('status_background'), 'palette', () => openFill(), { cls: 'ste-tool-fill' }) : null,
          old || has.music?.enabled ? tool(t(L.musicOf(draft) ? 'dnsmusic_trim_title' : 'dnsmusic_pick'), 'music', () => pickMusic(), { lock: old ? 'storyTools' : null, cls: 'ste-tool-music' }) : null,
          old || has.weather?.enabled ? tool(t('weather_pick'), 'weather', () => pickWeather(), { lock: old ? 'storyTools' : null, cls: 'ste-tool-weather' }) : null,
          tool(t('story_photo_tool'), 'addPhoto', () => pickPhoto(), { lock: basic ? 'storyOverlay' : null, cls: 'ste-tool-photo' }),
          tool(t('story_emoji_tool'), 'emoji', (e) => {
            e.stopPropagation();
            openPicker(e.currentTarget);
          }, { cls: 'ste-tool-emoji' }),
          tool(t('story_text_tool'), 'text', () => openText(null), { cls: 'ste-tool-text' }),
          tool(t('story_draw_tool'), 'edit', () => openDraw(), { cls: 'ste-tool-draw' }),
        ].filter(Boolean);
      },
      addPhoto,
      /** Laufender Ton (für Tests und die Sendeansicht); null = keine Musik. */
      get sound() {
        return sound;
      },
      /** Escape: erst den Modus beenden bzw. die Auswahl aufheben – true, wenn es etwas zu tun gab. */
      escape() {
        if (mode) {
          closeMode();
          return true;
        }
        if (selected != null) {
          select(null);
          return true;
        }
        return false;
      },
      get mode() {
        return mode;
      },
      hasLayers: () => L.hasContent(draft),
      destroy() {
        destroyed = true;
        if (frameRaf) cancelAnimationFrame(frameRaf);
        resize.disconnect();
        sound?.stop();
        sound = null;
        document.removeEventListener('keydown', onDocKey);
        for (const x of modeEls) x.remove();
        host.classList.remove('ste-mode', 'ste-mode-text', 'ste-mode-draw', 'ste-mode-fill');
        layerEl.remove();
      },
    };
  }

  const clamp01 = (v) => Math.min(1, Math.max(0, v));

  return Object.freeze({ attach, draftOf, requestOf, render, started, paintAll, stickerImage, fontsReady });
})();
