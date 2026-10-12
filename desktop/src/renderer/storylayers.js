'use strict';

/*
 * Ebenen des Status-Editors am Computer (storyeditor.js) ohne DOM – Maße, Zeilenumbruch, Hervorhebung, Geometrie und was an
 * „storyPost“ geht (Stufe 40, phonecompat.js Funktion storyEditor). Alles wie im Editor der App, damit das Handy genau das
 * einbrennt, was man am Computer sieht:
 *
 *  - Maße relativ zur Bildbreite wie StoryOverlayStyle (ui/stories/StoryOverlays.kt): Schrift 0,075 · Breite mal der Größe
 *    vom Regler, Emojis 0,16, Sticker mit der längsten Seite 0,4, Zeilen bis 0,86 · Breite, Pinsel 0,012. Fett, mittig,
 *    einfacher Umbruch ohne Silbentrennung, Text ohne Hervorhebung mit leichtem Schatten. Zeilenhöhe und Grundlinie wie
 *    Roboto beim Einbrennen (StaticLayout ohne Rand) – dieselbe Schrift liegt dem Computer bei (fonts/, „MeshUp Roboto“).
 *  - Hervorhebung wie StoryHighlight.kt: keine, Umrandung (drei Stärken) oder Kasten hinter jeder Zeile, Farbe automatisch im
 *    Kontrast zur Schrift oder gewählt, Deckkraft 10 … 100 % in 5-%-Schritten.
 *  - Geometrie wie StoryLayers.kt: Mitte relativ zum Bild (0..1), Vergrößerung 0,3 … 6, Drehung in Grad im Uhrzeigersinn,
 *    Einrasten in der Mitte und bei Vielfachen von 90°, Schriftgröße vom Regler 0,5 … 3 (logarithmisch).
 *  - Anfrage (toRequest): overlays [{kind: text|emoji|sticker, text, sticker, color, x, y, scale, rotation, size, highlight}]
 *    und strokes [{color, width, points}] – Farben als ARGB mit Vorzeichen wie Kotlin-Int, Zahlen gerundet, Striche
 *    vereinfacht; Grenzen wie DesktopStoryOverlays.kt (40 Ebenen, Text bis 700 Zeichen, 200 Striche, je 2000 Punkte).
 *
 * Eine Ebene: {id, kind, text, sticker, color, x, y, scale, rotation, size, highlight, w, h} – w/h nur bei Stickern (Größe
 * des Bildes, für das Seitenverhältnis). Ein Strich: {color, width, points: [[x, y], …]}.
 *
 * Läuft in der Oberfläche (window.MeshStoryLayers) und in Node (require) für die Tests.
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshStoryLayers = api;
})(globalThis, () => {
  /** Maße relativ zur Bildbreite wie StoryOverlayStyle in der App. */
  const STYLE = Object.freeze({
    TEXT_SIZE: 0.075,
    EMOJI_SIZE: 0.16,
    STICKER_SIZE: 0.4,
    TEXT_WIDTH: 0.86,
    STROKE_WIDTH: 0.012,
    /** Zeilenhöhe und Abstand der Grundlinie vom Zeilenanfang relativ zur Schriftgröße – Roboto (2048 Einheiten: 1900 über, 500 unter der Linie). */
    LINE_HEIGHT: 2400 / 2048,
    ASCENT: 1900 / 2048,
    /** Schatten unter Text ohne Hervorhebung: Unschärfe und Versatz nach unten relativ zur Schriftgröße, Farbe 0x66000000. */
    SHADOW_RADIUS: 0.08,
    SHADOW_DY: 0.04,
  });

  /** Farben wie StoryOverlayStyle.COLORS (ARGB, ohne Vorzeichen): Weiß, Schwarz, Rot, Orange, Gelb, Grün, Blau, Lila, Pink. */
  const COLORS = Object.freeze([0xffffffff, 0xff000000, 0xffe53935, 0xfffb8c00, 0xfffdd835, 0xff43a047, 0xff1e88e5, 0xff8e24aa, 0xffec407a]);

  /** Hervorhebung wie StoryHighlight.kt; WEIGHTS = Strichbreite der Umrandung relativ zur Schriftgröße. */
  const HIGHLIGHT = Object.freeze({
    ALPHA_MIN: 0.1,
    ALPHA_STEP: 0.05,
    OUTLINE_ALPHA: 1,
    BOX_ALPHA: 0.6,
    BOX_ASCENT: 0.92,
    BOX_DESCENT: 0.32,
    BOX_PAD: 0.28,
    BOX_RADIUS: 0.22,
    WEIGHTS: Object.freeze({ thin: 0.08, medium: 0.14, thick: 0.22 }),
  });
  const KINDS = Object.freeze(['none', 'outline', 'box']);
  const WEIGHT_ORDER = Object.freeze(['thin', 'medium', 'thick']);

  /** Geometrie wie StoryLayers.kt. */
  const GEOMETRY = Object.freeze({ MIN_SCALE: 0.3, MAX_SCALE: 6, SNAP_DEGREES: 5, SIZE_MIN: 0.5, SIZE_MAX: 3 });

  /** Grenzen einer Anfrage wie DesktopStoryOverlays.kt; STROKE_MIN/MAX = Pinselbreite relativ zur Bildbreite. */
  const LIMITS = Object.freeze({ LAYERS: 40, TEXT: 700, STROKES: 200, POINTS: 2000, STROKE_MIN: 0.002, STROKE_MAX: 0.1 });

  /** Pinselbreiten am Computer (die App kennt nur die mittlere): dünn, mittel (wie die App), dick. */
  const BRUSHES = Object.freeze([0.006, STYLE.STROKE_WIDTH, 0.024]);

  const BLACK = 0xff000000;
  const WHITE = 0xffffffff;
  /** Ab dieser Leuchtdichte der Schrift ist Schwarz der stärkere Kontrast (StoryHighlight.CONTRAST_SWITCH). */
  const CONTRAST_SWITCH = Math.sqrt(1.05 * 0.05) - 0.05;

  const clamp = (v, a, b) => Math.min(b, Math.max(a, v));
  const finite = (v) => typeof v === 'number' && Number.isFinite(v);
  const round = (v, digits) => {
    const f = 10 ** digits;
    // + 0: aus −0 wird 0 (JSON schreibt beides als 0, Tests vergleichen genau).
    return Math.round(v * f) / f + 0;
  };

  // ------------------------------------------------------------------ Farben

  /** ARGB ohne Vorzeichen (0 … 0xFFFFFFFF). */
  const unsigned = (argb) => Number(argb) >>> 0;
  /** ARGB mit Vorzeichen wie ein Kotlin-Int (so schickt der Computer Farben ans Handy). */
  const signed = (argb) => Number(argb) | 0;
  /** Deckend (Alpha 255). */
  const opaque = (argb) => (unsigned(argb) | BLACK) >>> 0;

  /** CSS-Farbe einer ARGB-Zahl. */
  function css(argb) {
    const v = unsigned(argb);
    const a = (v >>> 24) & 0xff;
    const rgb = `${(v >>> 16) & 0xff}, ${(v >>> 8) & 0xff}, ${v & 0xff}`;
    return a === 255 ? `rgb(${rgb})` : `rgba(${rgb}, ${round(a / 255, 3)})`;
  }

  /** Relative Leuchtdichte nach WCAG 2 (StoryContrast.luminance; Alpha zählt nicht). */
  function luminance(argb) {
    const v = unsigned(argb);
    const ch = (c) => {
      const x = c / 255;
      return x <= 0.04045 ? x / 12.92 : ((x + 0.055) / 1.055) ** 2.4;
    };
    return 0.2126 * ch((v >>> 16) & 0xff) + 0.7152 * ch((v >>> 8) & 0xff) + 0.0722 * ch(v & 0xff);
  }

  // ------------------------------------------------------------------ Hervorhebung

  /** Keine Hervorhebung (Standard, wie bisher: Text mit Schatten). */
  const noHighlight = () => ({ kind: 'none', color: null, alpha: HIGHLIGHT.OUTLINE_ALPHA, weight: 'medium' });

  /** Standard-Deckkraft je Art: Umrandung deckend, Kasten durchscheinend wie bei Instagram. */
  const defaultAlpha = (kind) => (kind === 'box' ? HIGHLIGHT.BOX_ALPHA : HIGHLIGHT.OUTLINE_ALPHA);

  /** Knopf „A“: keine → Umrandung → Kasten → keine; die Deckkraft springt auf den Standard der neuen Art. */
  function nextHighlight(h) {
    const kind = KINDS[(KINDS.indexOf(h?.kind || 'none') + 1) % KINDS.length];
    return { ...noHighlight(), ...h, kind, alpha: defaultAlpha(kind) };
  }

  /** Knopf „Stärke“: dünn → mittel → dick → dünn. */
  const nextWeight = (w) => WEIGHT_ORDER[(Math.max(0, WEIGHT_ORDER.indexOf(w)) + 1) % WEIGHT_ORDER.length];

  /** Standardfarbe zur Schrift: Schwarz um helle Schrift, Weiß um dunkle. */
  const autoColor = (textColor) => (luminance(textColor) > CONTRAST_SWITCH ? BLACK : WHITE);

  /** Farbe, in der die Hervorhebung gezeichnet wird (deckend; die Deckkraft kommt über die ganze Ebene). */
  const highlightColor = (h, textColor) => opaque(h?.color ?? autoColor(textColor));

  /** Deckkraft vom Regler auf 5-%-Schritte in ALPHA_MIN … 1. */
  const snapAlpha = (a) => clamp(round(Math.round(a / HIGHLIGHT.ALPHA_STEP) * HIGHLIGHT.ALPHA_STEP, 4), HIGHLIGHT.ALPHA_MIN, 1);

  const percent = (a) => Math.round(a * 100);

  /** Hervorhebung, die eine Ebene bekommt – nur Text, Emojis und Sticker nie. */
  const highlightOf = (layer) => (layer?.kind === 'text' && layer.highlight ? layer.highlight : noHighlight());

  /** Schatten unter dem Text nur ohne Hervorhebung, nie unter Emojis. */
  const shadow = (layer) => layer?.kind === 'text' && highlightOf(layer).kind === 'none';

  /** Produkt in Float wie in Kotlin – sonst rundet etwa 0,14 · 100 = 14,000000000000002 beim Aufrunden auf 15. */
  const f32 = (a, b) => Math.fround(Math.fround(a) * Math.fround(b));

  /** Strichbreite der Umrandung in Pixeln bei Schriftgröße fontPx. */
  const strokePx = (h, fontPx) => f32(HIGHLIGHT.WEIGHTS[h?.weight] ?? HIGHLIGHT.WEIGHTS.medium, fontPx);

  const boxRadius = (fontPx) => HIGHLIGHT.BOX_RADIUS * fontPx;

  /** So weit ragt die Hervorhebung über den Text hinaus (aufgerundet, ein Pixel Kantenglättung dazu). */
  function marginPx(h, fontPx) {
    if (h?.kind === 'outline') return Math.ceil(Math.fround(strokePx(h, fontPx) / 2)) + 1;
    if (h?.kind === 'box') return Math.ceil(f32(HIGHLIGHT.BOX_PAD, fontPx)) + 1;
    return 0;
  }

  /** Kästen hinter den Zeilen (left, right, baseline in Pixeln); leere Zeilen bekommen keinen. */
  function boxes(lines, fontPx) {
    return lines
      .filter((l) => l.right - l.left > 0.5)
      .map((l) => ({
        left: l.left - HIGHLIGHT.BOX_PAD * fontPx,
        top: l.baseline - HIGHLIGHT.BOX_ASCENT * fontPx,
        right: l.right + HIGHLIGHT.BOX_PAD * fontPx,
        bottom: l.baseline + HIGHLIGHT.BOX_DESCENT * fontPx,
      }));
  }

  // ------------------------------------------------------------------ Maße und Zeilen

  /** Schriftgröße in Pixeln bei Maßstab 1 für ein Bild der Breite width; size vom Regler (nur Text). */
  const fontPx = (layer, width) => (layer.kind === 'emoji' ? STYLE.EMOJI_SIZE * width : STYLE.TEXT_SIZE * width * (layer.size || 1));

  /** Zeilenbreite in Pixeln bei Maßstab 1 – in Vorschau und Einbrennen dieselbe Rundung. */
  const wrapPx = (width) => Math.max(1, Math.trunc(STYLE.TEXT_WIDTH * width));

  /** Größe eines Stickers (w × h Pixel) bei Maßstab 1 auf einem Bild der Breite width – längste Seite STICKER_SIZE. */
  function stickerSize(width, w, h) {
    const scale = (STYLE.STICKER_SIZE * width) / Math.max(w || 1, h || 1, 1);
    return { w: (w || 1) * scale, h: (h || 1) * scale };
  }

  /** Schrift für Canvas bzw. CSS: fett wie beim Einbrennen (Typeface.DEFAULT_BOLD = Roboto). */
  const font = (px) => `700 ${px}px "MeshUp Roboto", Roboto, "Noto Color Emoji", "Segoe UI Emoji", "Apple Color Emoji", sans-serif`;

  const SEGMENTER = typeof Intl !== 'undefined' && Intl.Segmenter ? new Intl.Segmenter(undefined, { granularity: 'grapheme' }) : null;

  /** Zeichen, wie man sie sieht (Emojis mit Hautfarbe und Familien bleiben ganz). */
  const graphemes = (s) => (SEGMENTER ? Array.from(SEGMENTER.segment(s), (x) => x.segment) : Array.from(s));

  /** Zeichen, nach dem (bzw. um das) eine Zeile umbrechen darf wie bei ICU: Leerraum, Bindestrich, Schriftzeichen, Emojis. */
  const SPACE = /^\s+$/u;
  const SOLO = /\p{Extended_Pictographic}|\p{Script=Han}|\p{Script=Hiragana}|\p{Script=Katakana}|\p{Script=Hangul}/u;

  /**
   * Teile eines Absatzes, zwischen denen umbrochen werden darf: ein Wort samt Leerraum danach, bis einschließlich Bindestrich,
   * Schriftzeichen und Emojis einzeln.
   */
  function tokens(paragraph) {
    const out = [];
    let cur = '';
    let space = false;
    for (const g of graphemes(paragraph)) {
      const isSpace = SPACE.test(g);
      if (space && !isSpace) {
        out.push(cur);
        cur = '';
        space = false;
      }
      if (!isSpace && SOLO.test(g)) {
        if (cur) out.push(cur);
        cur = g;
        continue;
      }
      if (cur && !space && !isSpace && SOLO.test(graphemes(cur).at(-1))) {
        out.push(cur);
        cur = '';
      }
      cur += g;
      if (isSpace) space = true;
      else if (g === '-' || g === '‐' || g === '–') {
        out.push(cur);
        cur = '';
      }
    }
    if (cur) out.push(cur);
    return out;
  }

  const trimEnd = (s) => s.replace(/\s+$/u, '');

  /**
   * Zeilen eines Textes wie StaticLayout am Handy (BREAK_STRATEGY_SIMPLE, ohne Silbentrennung): Absätze an „\n“, darin so
   * viel wie passt (greedy) bis zur Zeilenbreite wrap; ein Wort, das allein zu breit ist, bricht zeichenweise. measure(s)
   * liefert die Breite in Pixeln; Leerraum am Zeilenende zählt nicht (er hängt über). → [{text, width}]
   */
  function wrapLines(text, wrap, measure) {
    const lines = [];
    const push = (s) => {
      const shown = trimEnd(s);
      lines.push({ text: shown, width: shown ? measure(shown) : 0 });
    };
    for (const paragraph of String(text).split('\n')) {
      let line = '';
      const fits = (s) => measure(trimEnd(s)) <= wrap + 0.01;
      const place = (tok) => {
        if (line && fits(line + tok)) {
          line += tok;
          return;
        }
        if (line) {
          push(line);
          line = '';
        }
        if (fits(tok)) {
          line = tok;
          return;
        }
        // Allein zu breit: Zeichen für Zeichen, so viel wie passt.
        for (const g of graphemes(tok)) {
          if (line && !fits(line + g)) {
            push(line);
            line = '';
          }
          line += SPACE.test(g) && !line ? '' : g;
        }
      };
      for (const tok of tokens(paragraph)) place(tok);
      push(line);
    }
    return lines;
  }

  /**
   * Gesetzter Text einer Ebene bei Maßstab 1 wie beim Einbrennen: Zeilen mittig in der vollen Zeilenbreite wrap, Höhe
   * Zeilen · LINE_HEIGHT · Schrift. Liefert lines [{text, width, left, right, baseline}] (Pixel, oben links am Kasten
   * der Breite wrap), width = breiteste Zeile, height, wrap und fontPx.
   */
  function layoutText(text, px, wrap, measure) {
    const lineH = STYLE.LINE_HEIGHT * px;
    const lines = wrapLines(text, wrap, measure).map((l, i) => {
      const left = (wrap - l.width) / 2;
      return { ...l, left, right: left + l.width, baseline: i * lineH + STYLE.ASCENT * px };
    });
    return { lines, width: Math.max(0, ...lines.map((l) => l.width)), height: lines.length * lineH, wrap, fontPx: px, lineHeight: lineH };
  }

  /**
   * Ungedrehte Größe einer Ebene bei Maßstab 1 in Pixeln eines Bildes der Breite width (für den Treffer-Test und den Rahmen
   * der Auswahl) – wie in der App die breiteste Zeile samt Rand der Hervorhebung. measure(s, px): Breite von s in Schrift px.
   */
  function layerSize(layer, width, measure) {
    if (layer.kind === 'sticker') return stickerSize(width, layer.w, layer.h);
    const px = fontPx(layer, width);
    const lay = layoutText(layer.text, px, wrapPx(width), (s) => measure(s, px));
    const margin = marginPx(highlightOf(layer), px);
    return { w: lay.width + 2 * margin, h: lay.height + 2 * margin };
  }

  // ------------------------------------------------------------------ Geometrie

  /** Dreht v um deg Grad im Uhrzeigersinn auf dem Bildschirm (y nach unten). */
  function rotate(v, deg) {
    const r = (deg * Math.PI) / 180;
    const c = Math.cos(r);
    const s = Math.sin(r);
    return { x: v.x * c - v.y * s, y: v.x * s + v.y * c };
  }

  /** Wo das Bild liegt (Pixel): frame = {left, top, width, height}. */
  const toScreen = (frame, x, y) => ({ x: frame.left + x * frame.width, y: frame.top + y * frame.height });
  const toImage = (frame, p) => ({ x: (p.x - frame.left) / frame.width, y: (p.y - frame.top) / frame.height });

  /** Liegt p auf der Ebene? size = ungedrehte Größe bei Maßstab 1 (Bildschirmpixel); kleine zählen mindestens minTouch. */
  function hits(layer, size, frame, p, minTouch) {
    const c = toScreen(frame, layer.x, layer.y);
    const local = rotate({ x: p.x - c.x, y: p.y - c.y }, -layer.rotation);
    return Math.abs(local.x) <= Math.max(size.w * layer.scale, minTouch) / 2 && Math.abs(local.y) <= Math.max(size.h * layer.scale, minTouch) / 2;
  }

  /** Oberste Ebene unter p – layers von hinten nach vorn; sizes: id → Größe. */
  function hitTest(layers, sizes, frame, p, minTouch) {
    for (let i = layers.length - 1; i >= 0; i--) {
      const size = sizes.get ? sizes.get(layers[i].id) : sizes[layers[i].id];
      if (size && hits(layers[i], size, frame, p, minTouch)) return layers[i];
    }
    return null;
  }

  const clampScale = (s) => clamp(finite(s) ? s : 1, GEOMETRY.MIN_SCALE, GEOMETRY.MAX_SCALE);

  /** Ebene um (dx, dy) Bildschirmpixel verschoben, die Mitte bleibt im Bild. */
  function moved(layer, frame, dx, dy) {
    return { ...layer, x: clamp(layer.x + dx / frame.width, 0, 1), y: clamp(layer.y + dy / frame.height, 0, 1) };
  }

  /** Winkel (Grad, im Uhrzeigersinn) von c nach p – für den Drehgriff. */
  const angleOf = (c, p) => (Math.atan2(p.y - c.y, p.x - c.x) * 180) / Math.PI;

  /** Winkel in (−180, 180]. */
  function normAngle(a) {
    let v = a % 360;
    if (v > 180) v -= 360;
    if (v <= -180) v += 360;
    return v + 0;
  }

  /**
   * Leichtes Einrasten wie in der App: in der Mitte (bis distance Bildschirmpixel daneben) und bei Vielfachen von 90° (bis
   * SNAP_DEGREES daneben). raw ist die Lage ohne Einrasten. → {layer, centerX, centerY, angle}
   */
  function snap(raw, frame, distance) {
    const centerX = Math.abs((raw.x - 0.5) * frame.width) <= distance;
    const centerY = Math.abs((raw.y - 0.5) * frame.height) <= distance;
    const turn = Math.round(raw.rotation / 90) * 90;
    const angle = Math.abs(raw.rotation - turn) <= GEOMETRY.SNAP_DEGREES;
    return {
      layer: { ...raw, x: centerX ? 0.5 : raw.x, y: centerY ? 0.5 : raw.y, rotation: angle ? turn + 0 : raw.rotation },
      centerX,
      centerY,
      angle,
    };
  }

  /** Stellung des Reglers (0 unten … 1 oben) → Schriftgröße, logarithmisch. */
  const sliderSize = (fraction) => GEOMETRY.SIZE_MIN * (GEOMETRY.SIZE_MAX / GEOMETRY.SIZE_MIN) ** clamp(fraction, 0, 1);

  /** Schriftgröße → Stellung des Reglers. */
  const sliderFraction = (size) => (size <= GEOMETRY.SIZE_MIN ? 0 : clamp(Math.log(size / GEOMETRY.SIZE_MIN) / Math.log(GEOMETRY.SIZE_MAX / GEOMETRY.SIZE_MIN), 0, 1));

  // ------------------------------------------------------------------ Ebenen anlegen

  /** Textebene wie nach „Fertig“ im Editor der App: mittig, etwas über der Mitte. */
  function textLayer(id, { text, color = WHITE, size = 1, highlight = null } = {}) {
    return { id, kind: 'text', text: String(text ?? '').trim(), color: opaque(color), x: 0.5, y: 0.45, scale: 1, rotation: 0, size: clamp(size, GEOMETRY.SIZE_MIN, GEOMETRY.SIZE_MAX), highlight: highlight ? { ...noHighlight(), ...highlight } : noHighlight() };
  }

  /** Emoji wie in der App: weiß gesetzt, bei 0,4 der Höhe. */
  const emojiLayer = (id, emoji) => ({ id, kind: 'emoji', text: String(emoji), color: WHITE, x: 0.5, y: 0.4, scale: 1, rotation: 0, size: 1, highlight: noHighlight() });

  /** Sticker aus der eigenen Sammlung (ID vom Handy); w/h = Größe seines Bildes. */
  const stickerLayer = (id, sticker, w, h) => ({ id, kind: 'sticker', text: '', sticker: String(sticker), color: WHITE, x: 0.5, y: 0.4, scale: 1, rotation: 0, size: 1, highlight: noHighlight(), w, h });

  // ------------------------------------------------------------------ Striche

  /** Abstand von p zur Strecke a–b. */
  function segmentDistance(p, a, b) {
    const dx = b[0] - a[0];
    const dy = b[1] - a[1];
    const len = dx * dx + dy * dy;
    const t = len ? clamp(((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / len, 0, 1) : 0;
    return Math.hypot(p[0] - (a[0] + t * dx), p[1] - (a[1] + t * dy));
  }

  /**
   * Strich vereinfachen (Ramer–Douglas–Peucker, tolerance in Bildanteilen) und auf höchstens max Punkte ausdünnen – Anfang
   * und Ende bleiben. Punkte [[x, y], …].
   */
  function simplify(points, tolerance = 0.0008, max = LIMITS.POINTS) {
    const pts = points.filter((p) => Array.isArray(p) && finite(p[0]) && finite(p[1]));
    if (pts.length <= 2) return pts.map((p) => [p[0], p[1]]);
    const keep = new Uint8Array(pts.length);
    keep[0] = 1;
    keep[pts.length - 1] = 1;
    const stack = [[0, pts.length - 1]];
    while (stack.length) {
      const [a, b] = stack.pop();
      let far = -1;
      let best = tolerance;
      for (let i = a + 1; i < b; i++) {
        const d = segmentDistance(pts[i], pts[a], pts[b]);
        if (d > best) {
          best = d;
          far = i;
        }
      }
      if (far >= 0) {
        keep[far] = 1;
        stack.push([a, far], [far, b]);
      }
    }
    let out = pts.filter((_, i) => keep[i]).map((p) => [p[0], p[1]]);
    if (out.length > max) {
      const step = (out.length - 1) / (max - 1);
      out = Array.from({ length: max }, (_, i) => out[Math.round(i * step)]);
    }
    return out;
  }

  // ------------------------------------------------------------------ Anfrage

  /** Höchstens n Zeichen, ohne ein Zeichen (Emoji mit Hautfarbe …) zu zerteilen; gezählt in UTF-16 wie am Handy. */
  function cut(text, n) {
    if (text.length <= n) return text;
    let out = '';
    for (const g of graphemes(text)) {
      if (out.length + g.length > n) break;
      out += g;
    }
    return out;
  }

  /** Eine Ebene für „storyPost“ – null, wenn es nichts zu zeigen gibt. */
  function layerJson(l) {
    const base = { kind: l.kind, x: round(clamp(l.x, 0, 1), 5), y: round(clamp(l.y, 0, 1), 5), scale: round(clampScale(l.scale), 4), rotation: round(normAngle(l.rotation || 0), 2) };
    if (l.kind === 'sticker') return l.sticker ? { ...base, sticker: String(l.sticker) } : null;
    const text = cut(String(l.text ?? '').trim(), LIMITS.TEXT);
    if (!text) return null;
    if (l.kind === 'emoji') return { ...base, text };
    if (l.kind !== 'text') return null;
    const out = { ...base, text, color: signed(opaque(l.color ?? WHITE)), size: round(clamp(l.size || 1, GEOMETRY.SIZE_MIN, GEOMETRY.SIZE_MAX), 4) };
    const h = l.highlight;
    if (h && h.kind !== 'none' && KINDS.includes(h.kind)) {
      out.highlight = { kind: h.kind, ...(h.color != null ? { color: signed(opaque(h.color)) } : {}), alpha: round(snapAlpha(h.alpha ?? defaultAlpha(h.kind)), 2), weight: WEIGHT_ORDER.includes(h.weight) ? h.weight : 'medium' };
    }
    return out;
  }

  /** Ein Strich für „storyPost“ – vereinfacht, Punkte auf 4 Stellen; null ohne Punkte. */
  function strokeJson(s) {
    const points = simplify(s.points || []).map((p) => [round(clamp(p[0], 0, 1), 4), round(clamp(p[1], 0, 1), 4)]);
    if (!points.length) return null;
    return { color: signed(opaque(s.color ?? COLORS[2])), width: round(clamp(s.width || STYLE.STROKE_WIDTH, LIMITS.STROKE_MIN, LIMITS.STROKE_MAX), 4), points };
  }

  /**
   * Felder für „storyPost“ (Stufe 40): {overlays, strokes} – leer ({}), wenn es nichts gibt; so geht ein Status ohne Ebenen
   * genau wie bisher hinaus.
   */
  function toRequest(layers, strokes) {
    const overlays = (layers || []).map(layerJson).filter(Boolean).slice(0, LIMITS.LAYERS);
    const lines = (strokes || []).map(strokeJson).filter(Boolean).slice(0, LIMITS.STROKES);
    if (!overlays.length && !lines.length) return {};
    return { overlays, strokes: lines };
  }

  /** Gibt es etwas einzubrennen? */
  const hasContent = (draft) => !!draft && ((draft.layers?.length || 0) > 0 || (draft.strokes?.length || 0) > 0);

  // ------------------------------------------------------------------ Rückgängig

  /**
   * Verlauf zum Rückgängigmachen: snapshot() vor jeder Änderung merken (Ebenen und Striche als Kopie), undo() liefert den
   * vorigen Stand bzw. null. Höchstens max Schritte.
   */
  function history(max = 60) {
    const past = [];
    const copy = (d) => ({ layers: (d.layers || []).map((l) => ({ ...l, highlight: l.highlight ? { ...l.highlight } : l.highlight })), strokes: (d.strokes || []).map((s) => ({ ...s, points: s.points.slice() })) });
    return {
      push(draft) {
        past.push(copy(draft));
        if (past.length > max) past.shift();
      },
      undo() {
        return past.pop() || null;
      },
      get size() {
        return past.length;
      },
      clear() {
        past.length = 0;
      },
    };
  }

  return Object.freeze({
    STYLE,
    COLORS,
    HIGHLIGHT,
    KINDS,
    WEIGHT_ORDER,
    GEOMETRY,
    LIMITS,
    BRUSHES,
    unsigned,
    signed,
    opaque,
    css,
    luminance,
    noHighlight,
    defaultAlpha,
    nextHighlight,
    nextWeight,
    autoColor,
    highlightColor,
    snapAlpha,
    percent,
    highlightOf,
    shadow,
    strokePx,
    boxRadius,
    marginPx,
    boxes,
    fontPx,
    wrapPx,
    stickerSize,
    font,
    graphemes,
    tokens,
    wrapLines,
    layoutText,
    layerSize,
    rotate,
    toScreen,
    toImage,
    hits,
    hitTest,
    clampScale,
    moved,
    angleOf,
    normAngle,
    snap,
    sliderSize,
    sliderFraction,
    textLayer,
    emojiLayer,
    stickerLayer,
    simplify,
    cut,
    layerJson,
    strokeJson,
    toRequest,
    hasContent,
    history,
  });
});
