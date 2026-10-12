'use strict';
/* global h, icon, t, toast, canUse, lockTitle, closeFloating, openEmojiPanel, fetchMedia, cachedMedia, MeshStoryLayers */

/*
 * Status-Editor am Computer wie in der App (ui/stories/StoryEditorScreen.kt, Stufe 40 – phonecompat.js storyEditor): auf ein
 * Foto bzw. Video kommen Text („Text“: Farben, Größe am Regler links, Hervorhebung „A“ mit Umrandung oder Hintergrund, deren
 * Farbe und Deckkraft), Emojis und Sticker aus der eigenen Sammlung (Emoji-Auswahl mit dem Reiter „Sticker“) und Zeichnungen
 * (Farben, drei Pinselstärken, Rückgängig). Die Ebenen lassen sich mit der Maus wählen und ziehen, am Griff unten rechts
 * vergrößern und am Griff oben drehen – oder mit dem Mausrad (Umschalt + Mausrad dreht); Entf bzw. Rücktaste entfernt die
 * gewählte, ein Doppelklick auf Text schreibt ihn neu. Wie in der App rasten Ebenen in der Mitte und bei 0°, 90° … ein.
 * Per Tastatur: Tab wählt die Ebenen der Reihe nach, Pfeiltasten verschieben, + und − ändern die Größe, [ und ] drehen,
 * Eingabe bzw. F2 bearbeitet Text, Strg+Z macht rückgängig.
 *
 * Gezeigt wird mit denselben Maßen wie in der App (storylayers.js: Schrift, Zeilenbreite, Umbrüche, Hervorhebung, Schatten,
 * Sticker-Größe) in einem Canvas genau über dem Bild bzw. über dem laufenden Video. Eingebrannt wird auf dem Handy: Die
 * Ebenen gehen mit „storyPost“ hinaus (overlays/strokes, MeshStoryLayers.toRequest) – so sieht der Status aus wie hier.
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
  const COLOR_NAMES = ['white', 'black', 'red', 'orange', 'yellow', 'green', 'blue', 'purple', 'pink'];
  const BRUSH_NAMES = ['thin', 'medium', 'thick'];

  // ------------------------------------------------------------------ Sticker und Schrift

  /** Standbild eines Stickers aus der Sammlung des Handys („stickerMedia“ mit still) – wie StickerStore.image beim Einbrennen. */
  const STICKERS = new Map();
  function stickerImage(id) {
    if (!STICKERS.has(id)) {
      const p = cachedMedia(`sts:${id}`, () => fetchMedia('stickerMedia', { sticker: id, still: true })).then(
        (url) =>
          new Promise((resolve, reject) => {
            const img = new Image();
            img.onload = () => resolve(img);
            img.onerror = () => reject(new Error(t('story_sticker_failed')));
            img.src = url;
          }),
      );
      p.catch(() => STICKERS.delete(id));
      STICKERS.set(id, p);
    }
    return STICKERS.get(id);
  }

  /** Breite eines Textes in Schrift px – gemerkt je Schrift (das Canvas löst die Schrift beim Setzen auf). */
  const measureCtx = document.createElement('canvas').getContext('2d');
  let measureFont = '';
  function measure(s, px) {
    const f = L.font(px);
    if (f !== measureFont) {
      measureCtx.font = f;
      measureFont = f;
    }
    return measureCtx.measureText(s).width;
  }

  /** Roboto fett geladen (sonst mäße das Canvas mit einer Ersatzschrift und bräche anders um als das Handy). */
  let fontLoad = null;
  function fontsReady() {
    if (!fontLoad) {
      fontLoad = (document.fonts?.load ? Promise.all([document.fonts.load(L.font(24)), document.fonts.load(L.font(24), 'ÄĀ')]) : Promise.resolve())
        .catch(() => {})
        .then(() => {
          measureFont = '';
        });
    }
    return fontLoad;
  }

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

  /**
   * Hervorhebung hinter dem gesetzten Text lay (oben links bei 0, 0) – wie drawTextHighlight in der App: Umrandung als Strich um
   * dieselben Buchstaben, Kasten hinter jeder Zeile; die Deckkraft gilt für die Ebene als Ganzes. k = Gerätepixel je Pixel.
   */
  function drawHighlight(g, lay, hl, textColor, px, k) {
    const color = L.css(L.highlightColor(hl, textColor));
    const alpha = Math.round(hl.alpha * 255) / 255;
    const draw = (c) => {
      if (hl.kind === 'outline') {
        c.font = L.font(px);
        c.textBaseline = 'alphabetic';
        c.lineWidth = L.strokePx(hl, px);
        c.lineJoin = 'round';
        c.lineCap = 'round';
        c.strokeStyle = color;
        for (const line of lay.lines) if (line.text) c.strokeText(line.text, line.left, line.baseline);
      } else {
        // Ein Pfad, einmal gefüllt: Wo sich Kästen überlappen, wird es nicht dunkler.
        c.fillStyle = color;
        c.beginPath();
        for (const b of L.boxes(lay.lines, px)) c.roundRect(b.left, b.top, b.right - b.left, b.bottom - b.top, L.boxRadius(px));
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
    // Durchscheinende Umrandung: erst deckend in eine eigene Ebene, dann als Ganzes – überlappende Striche werden nicht dunkler.
    const m = L.marginPx(hl, px);
    const w = lay.wrap + 2 * m;
    const hh = lay.height + 2 * m;
    const off = document.createElement('canvas');
    off.width = Math.max(1, Math.ceil(w * k));
    off.height = Math.max(1, Math.ceil(hh * k));
    const c = off.getContext('2d');
    c.scale(k, k);
    c.translate(m, m);
    draw(c);
    g.save();
    g.globalAlpha *= alpha;
    g.drawImage(off, -m, -m, w, hh);
    g.restore();
  }

  /** Gesetzten Text (lay, oben links bei 0, 0) zeichnen: Hervorhebung, dann die Zeilen – Text ohne Hervorhebung mit Schatten. */
  function drawTextBlock(g, layer, lay, px, k) {
    const hl = L.highlightOf(layer);
    if (hl.kind !== 'none') drawHighlight(g, lay, hl, layer.color, px, k);
    g.font = L.font(px);
    g.textAlign = 'left';
    g.textBaseline = 'alphabetic';
    g.fillStyle = L.css(layer.kind === 'emoji' ? 0xffffffff : layer.color);
    if (L.shadow(layer)) setShadow(g, px, layer.rotation || 0, k);
    for (const line of lay.lines) if (line.text) g.fillText(line.text, line.left, line.baseline);
    clearShadow(g);
  }

  /**
   * Striche und Ebenen in g (Bild W × H Pixel, dpr Gerätepixel je Pixel) wie drawStoryOverlays in der App: erst die Striche,
   * dann die Ebenen von hinten nach vorn, jede bei Maßstab 1 gesetzt, dann um ihre Mitte gedreht und vergrößert. images: Sticker-ID
   * → Bild (noch nicht geladen: ausgelassen); skip: Ebene, die gerade geschrieben wird.
   */
  function paintAll(g, W, H, dpr, draft, images, { skip = null, drawing = null } = {}) {
    g.save();
    g.setTransform(dpr, 0, 0, dpr, 0, 0);
    g.lineCap = 'round';
    g.lineJoin = 'round';
    const strokes = drawing ? [...draft.strokes, drawing] : draft.strokes;
    for (const s of strokes) {
      if (!s.points.length) continue;
      g.strokeStyle = L.css(s.color);
      g.lineWidth = s.width * W;
      g.beginPath();
      s.points.forEach(([x, y], i) => (i ? g.lineTo(x * W, y * H) : g.moveTo(x * W, y * H)));
      if (s.points.length === 1) g.lineTo(s.points[0][0] * W + 0.1, s.points[0][1] * H);
      g.stroke();
    }
    for (const layer of draft.layers) {
      if (layer.id === skip) continue;
      g.save();
      g.translate(layer.x * W, layer.y * H);
      g.rotate(((layer.rotation || 0) * Math.PI) / 180);
      g.scale(layer.scale, layer.scale);
      if (layer.kind === 'sticker') {
        const img = images.get(layer.sticker);
        if (img) {
          const size = L.stickerSize(W, img.naturalWidth, img.naturalHeight);
          g.imageSmoothingQuality = 'high';
          g.drawImage(img, -size.w / 2, -size.h / 2, size.w, size.h);
        }
      } else {
        const px = L.fontPx(layer, W);
        const lay = L.layoutText(layer.text, px, L.wrapPx(W), (s) => measure(s, px));
        // Jede Zeile mittig in der vollen Zeilenbreite – also mittig unter der Position.
        g.translate(-lay.wrap / 2, -lay.height / 2);
        drawTextBlock(g, layer, lay, px, layer.scale * dpr);
      }
      g.restore();
    }
    g.restore();
  }

  // ------------------------------------------------------------------ Editor

  /** Entwurf am Teil der Sendeansicht: Ebenen, Striche, nächste ID, Verlauf zum Rückgängigmachen. */
  function draftOf(item) {
    if (!item.story) item.story = { layers: [], strokes: [], nextId: 1, history: L.history() };
    return item.story;
  }

  /** Felder für „storyPost“ (Stufe 40) – nur, wenn das Handy sie kennt und es etwas gibt. */
  function requestOf(item) {
    if (!item?.story || !canUse('storyEditor')) return {};
    return L.toRequest(item.story.layers, item.story.strokes);
  }

  /**
   * Editor an ein Teil der Sendeansicht hängen. item: das Teil (Entwurf in item.story); media: das gezeigte Medium – {img} für
   * ein Foto (der Editor legt es in einen Rahmen in seiner Größe) oder {frame, video} für ein Video (der Rahmen des Players,
   * schon in Videogröße); host: die Sendeansicht (dort liegen die Leisten beim Schreiben und Zeichnen); onMode(mode): 'text',
   * 'draw' oder null; onChange(): Kopf neu (etwa Rückgängig); onEmptyClick(): Klick neben die Ebenen ohne Auswahl (Video:
   * abspielen bzw. anhalten). Liefert {el, tools(), escape(), hasLayers(), destroy()} – el kommt an die Stelle des Mediums.
   */
  function attach({ item, media, host, onMode = () => {}, onChange = () => {}, onEmptyClick = null }) {
    const draft = draftOf(item);
    const images = new Map();
    const canvas = h('canvas', { class: 'ste-canvas', 'aria-hidden': 'true' });
    const guideV = h('i', { class: 'ste-guide v', hidden: true });
    const guideH = h('i', { class: 'ste-guide h', hidden: true });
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
      { class: 'ste-layer', tabindex: '0', role: 'group', 'aria-roledescription': t('story_layers'), 'aria-label': t('story_layers'), title: t('story_layers_hint') },
      canvas,
      guideV,
      guideH,
      box,
      live,
    );
    let el;
    let frame;
    if (media.img) {
      frame = h('div', { class: 'ste-media' }, media.img, layerEl);
      el = frame;
    } else {
      frame = media.frame;
      // Über dem Video, unter Knopf und Leiste des Players (sie kommen danach).
      media.video.after(layerEl);
      el = null;
    }

    let mode = null;
    let selected = null;
    let editingId = null;
    let drawing = null;
    let gesture = null;
    let modeEls = [];
    let destroyed = false;
    let drawColor = L.COLORS[2];
    let brush = 1;
    let wheelBurst = 0;
    let keyBurst = 0;
    let frameRaf = 0;

    const W = () => layerEl.clientWidth;
    const H = () => layerEl.clientHeight;
    const geometry = () => ({ left: 0, top: 0, width: W(), height: H() });
    const layerById = (id) => draft.layers.find((l) => l.id === id) || null;
    const point = (e) => {
      const r = layerEl.getBoundingClientRect();
      return { x: e.clientX - r.left, y: e.clientY - r.top };
    };
    function sizes() {
      const out = new Map();
      for (const l of draft.layers) {
        if (l.kind === 'sticker' && !(l.w && l.h)) continue;
        out.set(l.id, L.layerSize(l, W(), measure));
      }
      return out;
    }

    function layerName(l) {
      if (!l) return '';
      if (l.kind === 'text') return t('story_layer_text', { text: l.text.length > 40 ? `${l.text.slice(0, 40)}…` : l.text });
      if (l.kind === 'emoji') return t('story_layer_emoji', { emoji: l.text });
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
      paintAll(g, w, hh, dpr, draft, images, { skip: editingId, drawing });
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

    function removeLayer(id) {
      if (!layerById(id)) return;
      remember();
      draft.layers = draft.layers.filter((l) => l.id !== id);
      if (selected === id) select(null);
      live.textContent = t('story_layer_removed');
      repaint();
      onChange();
    }

    function undo() {
      const before = draft.history.undo();
      if (!before) return;
      draft.layers = before.layers;
      draft.strokes = before.strokes;
      if (!layerById(selected)) select(null);
      for (const l of draft.layers) if (l.kind === 'sticker') loadSticker(l).catch(() => {});
      repaint();
      onChange();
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
      repaint();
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
      if (e.button !== 0 || mode === 'text') return;
      const p = point(e);
      if (mode === 'draw') {
        if (draft.strokes.length >= L.LIMITS.STROKES) {
          toast(t('story_strokes_full', { count: L.LIMITS.STROKES }));
          return;
        }
        e.preventDefault();
        layerEl.setPointerCapture(e.pointerId);
        drawing = { color: drawColor, width: L.BRUSHES[brush], points: [[clamp01(p.x / W()), clamp01(p.y / H())]] };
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
        return;
      }
      const g = gesture;
      gesture = null;
      guides(null);
      if (!g) return;
      if (g.kind === 'empty' && e.type === 'pointerup' && !g.had && onEmptyClick) onEmptyClick();
      if (g.moved) live.textContent = layerName(layerById(g.id));
      paintSelection();
    };
    layerEl.addEventListener('pointerup', endPointer);
    layerEl.addEventListener('pointercancel', endPointer);

    layerEl.addEventListener('dblclick', (e) => {
      if (mode) return;
      const hit = L.hitTest(draft.layers, sizes(), geometry(), point(e), MIN_TOUCH);
      if (hit?.kind === 'text') openText(hit);
    });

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
      if (mode) return;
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
      if (!l) return;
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
      } else if ((e.key === 'Enter' || e.key === 'F2') && l.kind === 'text') openText(l);
      else return;
      e.preventDefault();
      e.stopPropagation();
      repaint();
    });

    // Strg+Z in der ganzen Ansicht (nicht in Eingabefeldern – dort macht es den Text rückgängig).
    const onDocKey = (e) => {
      if (destroyed || !(e.ctrlKey || e.metaKey) || e.altKey || e.key.toLowerCase() !== 'z' || e.shiftKey) return;
      if (e.target instanceof Element && e.target.closest('input, textarea, [contenteditable="true"]')) return;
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
      host.classList.toggle('ste-mode-text', next === 'text');
      host.classList.toggle('ste-mode-draw', next === 'draw');
      closeFloating();
      paintSelection();
      onMode(next);
    }

    function swatches(current, onPick, vertical = false) {
      return h(
        'div',
        { class: `ste-colors${vertical ? ' vertical' : ''}`, role: 'radiogroup', 'aria-label': t('story_color') },
        L.COLORS.map((c, i) =>
          h('button', {
            class: `ste-color${L.unsigned(current) === c ? ' on' : ''}`,
            type: 'button',
            role: 'radio',
            'aria-checked': String(L.unsigned(current) === c),
            title: t(`story_color_${COLOR_NAMES[i]}`),
            'aria-label': t(`story_color_${COLOR_NAMES[i]}`),
            style: { background: L.css(c) },
            onclick: (e) => onPick(c, e, i),
          }),
        ),
      );
    }

    /** Zeichnen wie in der App: oben Rückgängig und „Fertig“, rechts die Farben, darunter die Pinselstärke. */
    function openDraw() {
      if (!canUse('storyEditor')) return;
      select(null);
      setMode('draw');
      const undoBtn = h('button', { class: 'ste-round', type: 'button', title: t('story_undo'), 'aria-label': t('story_undo'), 'aria-keyshortcuts': 'Control+Z', onclick: () => undo() }, icon('undo'));
      const bar = h('div', { class: 'ste-bar' }, undoBtn, h('span', { class: 'ste-bar-gap' }), h('button', { class: 'ste-done', type: 'button', onclick: () => closeMode() }, t('done')));
      const side = h('div', { class: 'ste-side' });
      const paintSide = () => {
        side.replaceChildren(
          swatches(
            drawColor,
            (c, e, i) => {
              drawColor = c;
              paintSide();
              if (e?.detail === 0) side.querySelector(`.ste-color:nth-child(${i + 1})`)?.focus();
            },
            true,
          ),
          h(
            'div',
            { class: 'ste-brushes', role: 'radiogroup', 'aria-label': t('story_brush') },
            L.BRUSHES.map((w, i) =>
              h(
                'button',
                { class: `ste-brush${i === brush ? ' on' : ''}`, type: 'button', role: 'radio', 'aria-checked': String(i === brush), title: t(`story_size_${BRUSH_NAMES[i]}`), 'aria-label': `${t('story_brush')}: ${t(`story_size_${BRUSH_NAMES[i]}`)}`, onclick: (e) => {
                  brush = i;
                  paintSide();
                  if (e.detail === 0) side.querySelector(`.ste-brush:nth-child(${i + 1})`)?.focus();
                } },
                h('i', { style: { width: `${6 + i * 6}px`, height: `${6 + i * 6}px`, background: L.css(drawColor) } }),
              ),
            ),
          ),
        );
      };
      paintSide();
      modeEls = [bar, side];
      host.append(bar, side);
      layerEl.focus({ preventScroll: true });
    }

    function closeMode() {
      if (mode === 'text') modeEls.find((x) => x.classList.contains('ste-text'))?.finish?.();
      else setMode(null);
    }

    /**
     * Text schreiben wie TextInputLayer in der App: abgedunkelt, die Schrift so groß wie auf dem Bild bei Maßstab 1 (gleiche
     * Zeilenbreite, gleiche Umbrüche), links der Regler für die Größe, oben das „A“ (keine Hervorhebung, Umrandung oder
     * Hintergrund) und bei der Umrandung ihre Stärke, unten wofür die Farben gelten, die Deckkraft und die Farben.
     * „Fertig“, Escape oder ein Klick daneben übernimmt; leer gelassen fällt die Ebene weg.
     */
    function openText(layer = null) {
      if (!canUse('storyEditor')) return;
      if (!layer && full()) return;
      select(null);
      setMode('text');
      editingId = layer?.id ?? null;
      repaint();
      let color = layer?.color ?? L.COLORS[0];
      let size = layer?.size ?? 1;
      let hl = { ...L.noHighlight(), ...(layer?.highlight || {}) };
      let paintHl = false;
      const width = W();
      const area = h('textarea', { class: 'ste-input', rows: '1', maxlength: String(L.LIMITS.TEXT), spellcheck: 'true', 'aria-label': t('story_text_tool'), placeholder: t('story_text_hint') });
      area.value = layer?.text || '';
      const preview = h('canvas', { class: 'ste-input-paint', 'aria-hidden': 'true' });
      const block = h('div', { class: 'ste-input-block' }, preview, area);
      const sizeKnob = h('i', { class: 'ste-size-knob' });
      const sizeEl = h('div', { class: 'ste-size', role: 'slider', tabindex: '0', 'aria-label': t('story_text_size'), 'aria-orientation': 'vertical', 'aria-valuemin': '0', 'aria-valuemax': '100' }, h('span', { class: 'ste-size-wedge' }), sizeKnob);
      const top = h('div', { class: 'ste-text-top' });
      const bottom = h('div', { class: 'ste-text-bottom' });
      const veil = h('div', { class: 'ste-text', role: 'dialog', 'aria-label': t('story_text_tool') }, block, sizeEl, top, bottom);

      function relayout() {
        const px = L.fontPx({ kind: 'text', size }, width);
        const wrap = L.wrapPx(width);
        const text = area.value;
        const lay = L.layoutText(text || ' ', px, wrap, (s) => measure(s, px));
        const m = L.marginPx(hl, px);
        Object.assign(area.style, {
          width: `${wrap}px`,
          height: `${lay.height}px`,
          font: L.font(px),
          lineHeight: `${lay.lineHeight}px`,
          // Auf einem hellen Kasten verschwände ein weißer Cursor – dort in der Farbe der Schrift.
          caretColor: hl.kind === 'box' ? L.css(color) : '#fff',
        });
        const fr = layerEl.getBoundingClientRect();
        const hr = host.getBoundingClientRect();
        const cx = fr.left + fr.width / 2 - hr.left;
        const cy = fr.top + fr.height / 2 - hr.top;
        Object.assign(block.style, { width: `${wrap}px`, height: `${lay.height}px`, left: `${cx - wrap / 2}px`, top: `${Math.max(72, cy - lay.height / 2)}px` });
        const dpr = Math.min(2, window.devicePixelRatio || 1);
        const pw = wrap + 2 * m;
        const ph = lay.height + 2 * m;
        preview.width = Math.max(1, Math.ceil(pw * dpr));
        preview.height = Math.max(1, Math.ceil(ph * dpr));
        Object.assign(preview.style, { width: `${pw}px`, height: `${ph}px`, left: `${-m}px`, top: `${-m}px` });
        const g = preview.getContext('2d');
        g.setTransform(dpr, 0, 0, dpr, 0, 0);
        g.clearRect(0, 0, pw, ph);
        g.translate(m, m);
        if (text) drawTextBlock(g, { kind: 'text', text, color, size, highlight: hl, rotation: 0 }, L.layoutText(text, px, wrap, (s) => measure(s, px)), px, dpr);
        const f = L.sliderFraction(size);
        sizeKnob.style.top = `${(1 - f) * 100}%`;
        sizeEl.setAttribute('aria-valuenow', String(Math.round(f * 100)));
        sizeEl.setAttribute('aria-valuetext', `${Math.round(size * 100)} %`);
      }

      /** Nach einem Knopf: mit der Maus zurück in den Text, per Tastatur auf dem (neu gezeichneten) Knopf bleiben. */
      const keep = (e, selector) => (e?.detail === 0 ? veil.querySelector(selector)?.focus() : area.focus());

      function paintTop() {
        const label = t(`story_highlight_${hl.kind}`);
        const a = h(
          'button',
          { class: `ste-round ste-a ${hl.kind}`, type: 'button', title: `${t('story_highlight')}: ${label}`, 'aria-label': t('story_highlight'), 'aria-description': label, onclick: (e) => {
            hl = L.nextHighlight(hl);
            if (hl.kind === 'none') paintHl = false;
            paintTop();
            paintBottom();
            relayout();
            keep(e, '.ste-a');
          } },
          h('span', { 'aria-hidden': 'true' }, 'A'),
        );
        const weight = hl.kind === 'outline'
          ? h(
              'button',
              { class: 'ste-round ste-weight', type: 'button', title: `${t('story_highlight_weight')}: ${t(`story_size_${hl.weight}`)}`, 'aria-label': t('story_highlight_weight'), 'aria-description': t(`story_size_${hl.weight}`), onclick: (e) => {
                hl = { ...hl, weight: L.nextWeight(hl.weight) };
                paintTop();
                relayout();
                keep(e, '.ste-weight');
              } },
              h('i', { class: hl.weight }),
            )
          : null;
        top.replaceChildren(...[a, weight, h('button', { class: 'ste-done', type: 'button', onclick: () => finish() }, t('done'))].filter(Boolean));
      }

      function paintBottom() {
        const parts = [];
        if (hl.kind !== 'none') {
          const chip = (on, label, c, fn) =>
            h('button', { class: `ste-chip${on ? ' on' : ''}`, type: 'button', role: 'radio', 'aria-checked': String(on), onclick: fn }, h('i', { style: { background: L.css(c) } }), h('span', {}, label));
          parts.push(
            h(
              'div',
              { class: 'ste-targets', role: 'radiogroup', 'aria-label': t('story_color') },
              chip(!paintHl, t('story_highlight_text'), color, (e) => {
                paintHl = false;
                paintBottom();
                keep(e, '.ste-chip:nth-child(1)');
              }),
              chip(paintHl, t(`story_highlight_${hl.kind}`), L.highlightColor(hl, color), (e) => {
                paintHl = true;
                paintBottom();
                keep(e, '.ste-chip:nth-child(2)');
              }),
            ),
          );
          const range = h('input', { class: 'ste-opacity', type: 'range', min: '10', max: '100', step: '5', value: String(L.percent(hl.alpha)), 'aria-label': t('story_highlight_opacity') });
          const pct = h('span', { class: 'ste-pct' }, `${L.percent(hl.alpha)} %`);
          range.addEventListener('input', () => {
            hl = { ...hl, alpha: L.snapAlpha(Number(range.value) / 100) };
            pct.textContent = `${L.percent(hl.alpha)} %`;
            relayout();
          });
          parts.push(h('div', { class: 'ste-alpha' }, icon('opacity'), range, pct));
        }
        parts.push(
          swatches(paintHl ? L.highlightColor(hl, color) : color, (c, e, i) => {
            if (paintHl) hl = { ...hl, color: c };
            else color = c;
            paintBottom();
            relayout();
            keep(e, `.ste-colors .ste-color:nth-child(${i + 1})`);
          }),
        );
        bottom.replaceChildren(...parts);
      }

      function setSize(fraction) {
        size = L.sliderSize(fraction);
        relayout();
      }
      sizeEl.addEventListener('pointerdown', (e) => {
        e.preventDefault();
        sizeEl.setPointerCapture(e.pointerId);
        const from = (ev) => {
          const r = sizeEl.getBoundingClientRect();
          setSize(1 - (ev.clientY - r.top - 14) / Math.max(1, r.height - 28));
        };
        from(e);
        const move = (ev) => from(ev);
        const up = () => {
          sizeEl.removeEventListener('pointermove', move);
          sizeEl.removeEventListener('pointerup', up);
          area.focus();
        };
        sizeEl.addEventListener('pointermove', move);
        sizeEl.addEventListener('pointerup', up);
      });
      sizeEl.addEventListener('keydown', (e) => {
        const f = L.sliderFraction(size);
        const d = { ArrowUp: 0.05, ArrowRight: 0.05, ArrowDown: -0.05, ArrowLeft: -0.05, PageUp: 0.2, PageDown: -0.2 }[e.key];
        if (d != null) setSize(f + d);
        else if (e.key === 'Home') setSize(0);
        else if (e.key === 'End') setSize(1);
        else return;
        e.preventDefault();
      });

      function finish() {
        if (!veil.isConnected) return;
        const text = area.value.trim();
        const old = layer ? layerById(layer.id) : null;
        editingId = null;
        setMode(null);
        if (old && !text) {
          removeLayer(old.id);
        } else if (old) {
          const next = { ...old, text, color, size, highlight: hl };
          if (JSON.stringify(next) !== JSON.stringify(old)) {
            remember();
            replace(next);
          }
          select(old.id);
        } else if (text) {
          add(L.textLayer(draft.nextId++, { text, color, size, highlight: hl }));
        }
        repaint();
        layerEl.focus({ preventScroll: true });
      }
      veil.finish = finish;

      area.addEventListener('input', () => relayout());
      area.addEventListener('keydown', (e) => {
        if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) {
          e.preventDefault();
          finish();
        }
      });
      // Klick daneben (nicht auf Text und Knöpfe) übernimmt – wie „Fertig“.
      veil.addEventListener('pointerdown', (e) => {
        if (e.target === veil) {
          e.preventDefault();
          finish();
        }
      });

      paintTop();
      paintBottom();
      modeEls = [veil];
      host.append(veil);
      relayout();
      fontsReady().then(() => veil.isConnected && relayout());
      area.focus();
      area.setSelectionRange(area.value.length, area.value.length);
    }

    // ---- Größe

    function fitImage() {
      const img = media.img;
      const stage = frame.parentElement;
      if (!img?.naturalWidth || !stage) return;
      const cs = getComputedStyle(stage);
      const aw = stage.clientWidth - parseFloat(cs.paddingLeft) - parseFloat(cs.paddingRight);
      const ah = stage.clientHeight - parseFloat(cs.paddingTop) - parseFloat(cs.paddingBottom);
      if (aw <= 0 || ah <= 0) return;
      const scale = Math.min(aw / img.naturalWidth, ah / img.naturalHeight);
      frame.style.width = `${Math.max(1, Math.floor(img.naturalWidth * scale))}px`;
      frame.style.height = `${Math.max(1, Math.floor(img.naturalHeight * scale))}px`;
    }
    const resize = new ResizeObserver(() => {
      if (media.img) fitImage();
      repaint();
    });
    resize.observe(layerEl);
    if (media.img) {
      if (media.img.complete) fitImage();
      else media.img.addEventListener('load', () => {
        fitImage();
        repaint();
      }, { once: true });
      // Die Fläche selbst ändert sich mit dem Fenster.
      requestAnimationFrame(() => frame.parentElement && resize.observe(frame.parentElement));
    }
    for (const l of draft.layers) if (l.kind === 'sticker') loadSticker(l).catch(() => {});
    fontsReady().then(repaint);
    repaint();

    function tool(label, iconName, fn, extra = {}) {
      const locked = !canUse('storyEditor');
      return h(
        'button',
        { class: 'icon-btn ste-tool', type: 'button', title: locked ? lockTitle('storyEditor', label) : label, 'aria-label': label, disabled: locked, onclick: fn, ...extra },
        icon(iconName),
      );
    }

    return {
      el,
      /** Werkzeuge für den Kopf der Sendeansicht wie oben rechts in der App: Emojis und Sticker, Text, Zeichnen, Rückgängig. */
      tools() {
        return [
          draft.history.size && canUse('storyEditor') ? tool(t('story_undo'), 'undo', () => undo(), { 'aria-keyshortcuts': 'Control+Z' }) : null,
          tool(t('story_emoji_tool'), 'emoji', (e) => {
            e.stopPropagation();
            openPicker(e.currentTarget);
          }),
          tool(t('story_text_tool'), 'text', () => openText(null)),
          tool(t('story_draw_tool'), 'edit', () => openDraw()),
        ].filter(Boolean);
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
        document.removeEventListener('keydown', onDocKey);
        for (const x of modeEls) x.remove();
        host.classList.remove('ste-mode', 'ste-mode-text', 'ste-mode-draw');
        layerEl.remove();
      },
    };
  }

  const clamp01 = (v) => Math.min(1, Math.max(0, v));

  return Object.freeze({ attach, draftOf, requestOf, paintAll, stickerImage });
})();
