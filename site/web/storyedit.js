/*! MeshUp im Browser 0.1.0+2d569c3c – nachgeladen */

// ---- src/renderer/storylayers.js ----
"use strict";
(function(root, factory) {
  const api = factory();
  if (typeof module === "object" && module.exports) module.exports = api;
  else root.MeshStoryLayers = api;
})(globalThis, () => {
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
    SHADOW_DY: 0.04
  });
  const COLORS = Object.freeze([4294967295, 4278190080, 4293212469, 4294675456, 4294826037, 4282622023, 4280191205, 4287505578, 4293673082]);
  const HIGHLIGHT = Object.freeze({
    ALPHA_MIN: 0.1,
    ALPHA_STEP: 0.05,
    OUTLINE_ALPHA: 1,
    BOX_ALPHA: 0.6,
    BOX_ASCENT: 0.92,
    BOX_DESCENT: 0.32,
    BOX_PAD: 0.28,
    BOX_RADIUS: 0.22,
    WEIGHTS: Object.freeze({ thin: 0.08, medium: 0.14, thick: 0.22 })
  });
  const KINDS = Object.freeze(["none", "outline", "box"]);
  const WEIGHT_ORDER = Object.freeze(["thin", "medium", "thick"]);
  const GEOMETRY = Object.freeze({ MIN_SCALE: 0.3, MAX_SCALE: 6, SNAP_DEGREES: 5, SIZE_MIN: 0.5, SIZE_MAX: 3 });
  const LIMITS = Object.freeze({ LAYERS: 40, TEXT: 700, STROKES: 200, POINTS: 2e3, STROKE_MIN: 2e-3, STROKE_MAX: 0.1 });
  const BRUSHES = Object.freeze([6e-3, STYLE.STROKE_WIDTH, 0.024]);
  const BLACK = 4278190080;
  const WHITE = 4294967295;
  const CONTRAST_SWITCH = Math.sqrt(1.05 * 0.05) - 0.05;
  const clamp = (v, a, b) => Math.min(b, Math.max(a, v));
  const finite = (v) => typeof v === "number" && Number.isFinite(v);
  const round = (v, digits) => {
    const f = 10 ** digits;
    return Math.round(v * f) / f + 0;
  };
  const unsigned = (argb) => Number(argb) >>> 0;
  const signed = (argb) => Number(argb) | 0;
  const opaque = (argb) => (unsigned(argb) | BLACK) >>> 0;
  function css(argb) {
    const v = unsigned(argb);
    const a = v >>> 24 & 255;
    const rgb = `${v >>> 16 & 255}, ${v >>> 8 & 255}, ${v & 255}`;
    return a === 255 ? `rgb(${rgb})` : `rgba(${rgb}, ${round(a / 255, 3)})`;
  }
  function luminance(argb) {
    const v = unsigned(argb);
    const ch = (c) => {
      const x = c / 255;
      return x <= 0.04045 ? x / 12.92 : ((x + 0.055) / 1.055) ** 2.4;
    };
    return 0.2126 * ch(v >>> 16 & 255) + 0.7152 * ch(v >>> 8 & 255) + 0.0722 * ch(v & 255);
  }
  const noHighlight = () => ({ kind: "none", color: null, alpha: HIGHLIGHT.OUTLINE_ALPHA, weight: "medium" });
  const defaultAlpha = (kind) => kind === "box" ? HIGHLIGHT.BOX_ALPHA : HIGHLIGHT.OUTLINE_ALPHA;
  function nextHighlight(h) {
    const kind = KINDS[(KINDS.indexOf(h?.kind || "none") + 1) % KINDS.length];
    return { ...noHighlight(), ...h, kind, alpha: defaultAlpha(kind) };
  }
  const nextWeight = (w) => WEIGHT_ORDER[(Math.max(0, WEIGHT_ORDER.indexOf(w)) + 1) % WEIGHT_ORDER.length];
  const autoColor = (textColor) => luminance(textColor) > CONTRAST_SWITCH ? BLACK : WHITE;
  const highlightColor = (h, textColor) => opaque(h?.color ?? autoColor(textColor));
  const snapAlpha = (a) => clamp(round(Math.round(a / HIGHLIGHT.ALPHA_STEP) * HIGHLIGHT.ALPHA_STEP, 4), HIGHLIGHT.ALPHA_MIN, 1);
  const percent = (a) => Math.round(a * 100);
  const highlightOf = (layer) => layer?.kind === "text" && layer.highlight ? layer.highlight : noHighlight();
  const shadow = (layer) => layer?.kind === "text" && highlightOf(layer).kind === "none";
  const f32 = (a, b) => Math.fround(Math.fround(a) * Math.fround(b));
  const strokePx = (h, fontPx2) => f32(HIGHLIGHT.WEIGHTS[h?.weight] ?? HIGHLIGHT.WEIGHTS.medium, fontPx2);
  const boxRadius = (fontPx2) => HIGHLIGHT.BOX_RADIUS * fontPx2;
  function marginPx(h, fontPx2) {
    if (h?.kind === "outline") return Math.ceil(Math.fround(strokePx(h, fontPx2) / 2)) + 1;
    if (h?.kind === "box") return Math.ceil(f32(HIGHLIGHT.BOX_PAD, fontPx2)) + 1;
    return 0;
  }
  function boxes(lines, fontPx2) {
    return lines.filter((l) => l.right - l.left > 0.5).map((l) => ({
      left: l.left - HIGHLIGHT.BOX_PAD * fontPx2,
      top: l.baseline - HIGHLIGHT.BOX_ASCENT * fontPx2,
      right: l.right + HIGHLIGHT.BOX_PAD * fontPx2,
      bottom: l.baseline + HIGHLIGHT.BOX_DESCENT * fontPx2
    }));
  }
  const fontPx = (layer, width) => layer.kind === "emoji" ? STYLE.EMOJI_SIZE * width : STYLE.TEXT_SIZE * width * (layer.size || 1);
  const wrapPx = (width) => Math.max(1, Math.trunc(STYLE.TEXT_WIDTH * width));
  function stickerSize(width, w, h) {
    const scale = STYLE.STICKER_SIZE * width / Math.max(w || 1, h || 1, 1);
    return { w: (w || 1) * scale, h: (h || 1) * scale };
  }
  const font = (px) => `700 ${px}px "MeshUp Roboto", Roboto, "Noto Color Emoji", "Segoe UI Emoji", "Apple Color Emoji", sans-serif`;
  const SEGMENTER = typeof Intl !== "undefined" && Intl.Segmenter ? new Intl.Segmenter(void 0, { granularity: "grapheme" }) : null;
  const graphemes = (s) => SEGMENTER ? Array.from(SEGMENTER.segment(s), (x) => x.segment) : Array.from(s);
  const SPACE = /^\s+$/u;
  const SOLO = /\p{Extended_Pictographic}|\p{Script=Han}|\p{Script=Hiragana}|\p{Script=Katakana}|\p{Script=Hangul}/u;
  function tokens(paragraph) {
    const out = [];
    let cur = "";
    let space = false;
    for (const g of graphemes(paragraph)) {
      const isSpace = SPACE.test(g);
      if (space && !isSpace) {
        out.push(cur);
        cur = "";
        space = false;
      }
      if (!isSpace && SOLO.test(g)) {
        if (cur) out.push(cur);
        cur = g;
        continue;
      }
      if (cur && !space && !isSpace && SOLO.test(graphemes(cur).at(-1))) {
        out.push(cur);
        cur = "";
      }
      cur += g;
      if (isSpace) space = true;
      else if (g === "-" || g === "‐" || g === "–") {
        out.push(cur);
        cur = "";
      }
    }
    if (cur) out.push(cur);
    return out;
  }
  const trimEnd = (s) => s.replace(/\s+$/u, "");
  function wrapLines(text, wrap, measure) {
    const lines = [];
    const push = (s) => {
      const shown = trimEnd(s);
      lines.push({ text: shown, width: shown ? measure(shown) : 0 });
    };
    for (const paragraph of String(text).split("\n")) {
      let line = "";
      const fits = (s) => measure(trimEnd(s)) <= wrap + 0.01;
      const place = (tok) => {
        if (line && fits(line + tok)) {
          line += tok;
          return;
        }
        if (line) {
          push(line);
          line = "";
        }
        if (fits(tok)) {
          line = tok;
          return;
        }
        for (const g of graphemes(tok)) {
          if (line && !fits(line + g)) {
            push(line);
            line = "";
          }
          line += SPACE.test(g) && !line ? "" : g;
        }
      };
      for (const tok of tokens(paragraph)) place(tok);
      push(line);
    }
    return lines;
  }
  function layoutText(text, px, wrap, measure) {
    const lineH = STYLE.LINE_HEIGHT * px;
    const lines = wrapLines(text, wrap, measure).map((l, i) => {
      const left = (wrap - l.width) / 2;
      return { ...l, left, right: left + l.width, baseline: i * lineH + STYLE.ASCENT * px };
    });
    return { lines, width: Math.max(0, ...lines.map((l) => l.width)), height: lines.length * lineH, wrap, fontPx: px, lineHeight: lineH };
  }
  function layerSize(layer, width, measure) {
    if (layer.kind === "sticker") return stickerSize(width, layer.w, layer.h);
    const px = fontPx(layer, width);
    const lay = layoutText(layer.text, px, wrapPx(width), (s) => measure(s, px));
    const margin = marginPx(highlightOf(layer), px);
    return { w: lay.width + 2 * margin, h: lay.height + 2 * margin };
  }
  function rotate(v, deg) {
    const r = deg * Math.PI / 180;
    const c = Math.cos(r);
    const s = Math.sin(r);
    return { x: v.x * c - v.y * s, y: v.x * s + v.y * c };
  }
  const toScreen = (frame, x, y) => ({ x: frame.left + x * frame.width, y: frame.top + y * frame.height });
  const toImage = (frame, p) => ({ x: (p.x - frame.left) / frame.width, y: (p.y - frame.top) / frame.height });
  function hits(layer, size, frame, p, minTouch) {
    const c = toScreen(frame, layer.x, layer.y);
    const local = rotate({ x: p.x - c.x, y: p.y - c.y }, -layer.rotation);
    return Math.abs(local.x) <= Math.max(size.w * layer.scale, minTouch) / 2 && Math.abs(local.y) <= Math.max(size.h * layer.scale, minTouch) / 2;
  }
  function hitTest(layers, sizes, frame, p, minTouch) {
    for (let i = layers.length - 1; i >= 0; i--) {
      const size = sizes.get ? sizes.get(layers[i].id) : sizes[layers[i].id];
      if (size && hits(layers[i], size, frame, p, minTouch)) return layers[i];
    }
    return null;
  }
  const clampScale = (s) => clamp(finite(s) ? s : 1, GEOMETRY.MIN_SCALE, GEOMETRY.MAX_SCALE);
  function moved(layer, frame, dx, dy) {
    return { ...layer, x: clamp(layer.x + dx / frame.width, 0, 1), y: clamp(layer.y + dy / frame.height, 0, 1) };
  }
  const angleOf = (c, p) => Math.atan2(p.y - c.y, p.x - c.x) * 180 / Math.PI;
  function normAngle(a) {
    let v = a % 360;
    if (v > 180) v -= 360;
    if (v <= -180) v += 360;
    return v + 0;
  }
  function snap(raw, frame, distance) {
    const centerX = Math.abs((raw.x - 0.5) * frame.width) <= distance;
    const centerY = Math.abs((raw.y - 0.5) * frame.height) <= distance;
    const turn = Math.round(raw.rotation / 90) * 90;
    const angle = Math.abs(raw.rotation - turn) <= GEOMETRY.SNAP_DEGREES;
    return {
      layer: { ...raw, x: centerX ? 0.5 : raw.x, y: centerY ? 0.5 : raw.y, rotation: angle ? turn + 0 : raw.rotation },
      centerX,
      centerY,
      angle
    };
  }
  const sliderSize = (fraction) => GEOMETRY.SIZE_MIN * (GEOMETRY.SIZE_MAX / GEOMETRY.SIZE_MIN) ** clamp(fraction, 0, 1);
  const sliderFraction = (size) => size <= GEOMETRY.SIZE_MIN ? 0 : clamp(Math.log(size / GEOMETRY.SIZE_MIN) / Math.log(GEOMETRY.SIZE_MAX / GEOMETRY.SIZE_MIN), 0, 1);
  function textLayer(id, { text, color = WHITE, size = 1, highlight = null } = {}) {
    return { id, kind: "text", text: String(text ?? "").trim(), color: opaque(color), x: 0.5, y: 0.45, scale: 1, rotation: 0, size: clamp(size, GEOMETRY.SIZE_MIN, GEOMETRY.SIZE_MAX), highlight: highlight ? { ...noHighlight(), ...highlight } : noHighlight() };
  }
  const emojiLayer = (id, emoji) => ({ id, kind: "emoji", text: String(emoji), color: WHITE, x: 0.5, y: 0.4, scale: 1, rotation: 0, size: 1, highlight: noHighlight() });
  const stickerLayer = (id, sticker, w, h) => ({ id, kind: "sticker", text: "", sticker: String(sticker), color: WHITE, x: 0.5, y: 0.4, scale: 1, rotation: 0, size: 1, highlight: noHighlight(), w, h });
  function segmentDistance(p, a, b) {
    const dx = b[0] - a[0];
    const dy = b[1] - a[1];
    const len = dx * dx + dy * dy;
    const t = len ? clamp(((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / len, 0, 1) : 0;
    return Math.hypot(p[0] - (a[0] + t * dx), p[1] - (a[1] + t * dy));
  }
  function simplify(points, tolerance = 8e-4, max = LIMITS.POINTS) {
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
  function cut(text, n) {
    if (text.length <= n) return text;
    let out = "";
    for (const g of graphemes(text)) {
      if (out.length + g.length > n) break;
      out += g;
    }
    return out;
  }
  function layerJson(l) {
    const base = { kind: l.kind, x: round(clamp(l.x, 0, 1), 5), y: round(clamp(l.y, 0, 1), 5), scale: round(clampScale(l.scale), 4), rotation: round(normAngle(l.rotation || 0), 2) };
    if (l.kind === "sticker") return l.sticker ? { ...base, sticker: String(l.sticker) } : null;
    const text = cut(String(l.text ?? "").trim(), LIMITS.TEXT);
    if (!text) return null;
    if (l.kind === "emoji") return { ...base, text };
    if (l.kind !== "text") return null;
    const out = { ...base, text, color: signed(opaque(l.color ?? WHITE)), size: round(clamp(l.size || 1, GEOMETRY.SIZE_MIN, GEOMETRY.SIZE_MAX), 4) };
    const h = l.highlight;
    if (h && h.kind !== "none" && KINDS.includes(h.kind)) {
      out.highlight = { kind: h.kind, ...h.color != null ? { color: signed(opaque(h.color)) } : {}, alpha: round(snapAlpha(h.alpha ?? defaultAlpha(h.kind)), 2), weight: WEIGHT_ORDER.includes(h.weight) ? h.weight : "medium" };
    }
    return out;
  }
  function strokeJson(s) {
    const points = simplify(s.points || []).map((p) => [round(clamp(p[0], 0, 1), 4), round(clamp(p[1], 0, 1), 4)]);
    if (!points.length) return null;
    return { color: signed(opaque(s.color ?? COLORS[2])), width: round(clamp(s.width || STYLE.STROKE_WIDTH, LIMITS.STROKE_MIN, LIMITS.STROKE_MAX), 4), points };
  }
  function toRequest(layers, strokes) {
    const overlays = (layers || []).map(layerJson).filter(Boolean).slice(0, LIMITS.LAYERS);
    const lines = (strokes || []).map(strokeJson).filter(Boolean).slice(0, LIMITS.STROKES);
    if (!overlays.length && !lines.length) return {};
    return { overlays, strokes: lines };
  }
  const hasContent = (draft) => !!draft && ((draft.layers?.length || 0) > 0 || (draft.strokes?.length || 0) > 0);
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
      }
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
    history
  });
});


// ---- src/renderer/storyeditor.js ----
"use strict";
const MeshStoryEditor = (() => {
  const L = MeshStoryLayers;
  const MIN_TOUCH = 28;
  const SNAP_PX = 6;
  const DRAG_SLOP = 3;
  const COLOR_NAMES = ["white", "black", "red", "orange", "yellow", "green", "blue", "purple", "pink"];
  const BRUSH_NAMES = ["thin", "medium", "thick"];
  const STICKERS = /* @__PURE__ */ new Map();
  function stickerImage(id) {
    if (!STICKERS.has(id)) {
      const p = cachedMedia(`sts:${id}`, () => fetchMedia("stickerMedia", { sticker: id, still: true })).then(
        (url) => new Promise((resolve, reject) => {
          const img = new Image();
          img.onload = () => resolve(img);
          img.onerror = () => reject(new Error(t("story_sticker_failed")));
          img.src = url;
        })
      );
      p.catch(() => STICKERS.delete(id));
      STICKERS.set(id, p);
    }
    return STICKERS.get(id);
  }
  const measureCtx = document.createElement("canvas").getContext("2d");
  let measureFont = "";
  function measure(s, px) {
    const f = L.font(px);
    if (f !== measureFont) {
      measureCtx.font = f;
      measureFont = f;
    }
    return measureCtx.measureText(s).width;
  }
  let fontLoad = null;
  function fontsReady() {
    if (!fontLoad) {
      fontLoad = (document.fonts?.load ? Promise.all([document.fonts.load(L.font(24)), document.fonts.load(L.font(24), "ÄĀ")]) : Promise.resolve()).catch(() => {
      }).then(() => {
        measureFont = "";
      });
    }
    return fontLoad;
  }
  function setShadow(g, px, rotation, k) {
    const r = L.STYLE.SHADOW_RADIUS * px * k;
    const off = L.rotate({ x: 0, y: L.STYLE.SHADOW_DY * px * k }, rotation);
    g.shadowColor = "rgba(0, 0, 0, 0.4)";
    g.shadowBlur = 2 * (0.57735 * r + 0.5);
    g.shadowOffsetX = off.x;
    g.shadowOffsetY = off.y;
  }
  function clearShadow(g) {
    g.shadowColor = "transparent";
    g.shadowBlur = 0;
    g.shadowOffsetX = 0;
    g.shadowOffsetY = 0;
  }
  function drawHighlight(g, lay, hl, textColor, px, k) {
    const color = L.css(L.highlightColor(hl, textColor));
    const alpha = Math.round(hl.alpha * 255) / 255;
    const draw = (c2) => {
      if (hl.kind === "outline") {
        c2.font = L.font(px);
        c2.textBaseline = "alphabetic";
        c2.lineWidth = L.strokePx(hl, px);
        c2.lineJoin = "round";
        c2.lineCap = "round";
        c2.strokeStyle = color;
        for (const line of lay.lines) if (line.text) c2.strokeText(line.text, line.left, line.baseline);
      } else {
        c2.fillStyle = color;
        c2.beginPath();
        for (const b of L.boxes(lay.lines, px)) c2.roundRect(b.left, b.top, b.right - b.left, b.bottom - b.top, L.boxRadius(px));
        c2.fill();
      }
    };
    if (alpha >= 1 || hl.kind === "box") {
      g.save();
      g.globalAlpha *= alpha;
      draw(g);
      g.restore();
      return;
    }
    const m = L.marginPx(hl, px);
    const w = lay.wrap + 2 * m;
    const hh = lay.height + 2 * m;
    const off = document.createElement("canvas");
    off.width = Math.max(1, Math.ceil(w * k));
    off.height = Math.max(1, Math.ceil(hh * k));
    const c = off.getContext("2d");
    c.scale(k, k);
    c.translate(m, m);
    draw(c);
    g.save();
    g.globalAlpha *= alpha;
    g.drawImage(off, -m, -m, w, hh);
    g.restore();
  }
  function drawTextBlock(g, layer, lay, px, k) {
    const hl = L.highlightOf(layer);
    if (hl.kind !== "none") drawHighlight(g, lay, hl, layer.color, px, k);
    g.font = L.font(px);
    g.textAlign = "left";
    g.textBaseline = "alphabetic";
    g.fillStyle = L.css(layer.kind === "emoji" ? 4294967295 : layer.color);
    if (L.shadow(layer)) setShadow(g, px, layer.rotation || 0, k);
    for (const line of lay.lines) if (line.text) g.fillText(line.text, line.left, line.baseline);
    clearShadow(g);
  }
  function paintAll(g, W, H, dpr, draft, images, { skip = null, drawing = null } = {}) {
    g.save();
    g.setTransform(dpr, 0, 0, dpr, 0, 0);
    g.lineCap = "round";
    g.lineJoin = "round";
    const strokes = drawing ? [...draft.strokes, drawing] : draft.strokes;
    for (const s of strokes) {
      if (!s.points.length) continue;
      g.strokeStyle = L.css(s.color);
      g.lineWidth = s.width * W;
      g.beginPath();
      s.points.forEach(([x, y], i) => i ? g.lineTo(x * W, y * H) : g.moveTo(x * W, y * H));
      if (s.points.length === 1) g.lineTo(s.points[0][0] * W + 0.1, s.points[0][1] * H);
      g.stroke();
    }
    for (const layer of draft.layers) {
      if (layer.id === skip) continue;
      g.save();
      g.translate(layer.x * W, layer.y * H);
      g.rotate((layer.rotation || 0) * Math.PI / 180);
      g.scale(layer.scale, layer.scale);
      if (layer.kind === "sticker") {
        const img = images.get(layer.sticker);
        if (img) {
          const size = L.stickerSize(W, img.naturalWidth, img.naturalHeight);
          g.imageSmoothingQuality = "high";
          g.drawImage(img, -size.w / 2, -size.h / 2, size.w, size.h);
        }
      } else {
        const px = L.fontPx(layer, W);
        const lay = L.layoutText(layer.text, px, L.wrapPx(W), (s) => measure(s, px));
        g.translate(-lay.wrap / 2, -lay.height / 2);
        drawTextBlock(g, layer, lay, px, layer.scale * dpr);
      }
      g.restore();
    }
    g.restore();
  }
  function draftOf(item) {
    if (!item.story) item.story = { layers: [], strokes: [], nextId: 1, history: L.history() };
    return item.story;
  }
  function requestOf(item) {
    if (!item?.story || !canUse("storyEditor")) return {};
    return L.toRequest(item.story.layers, item.story.strokes);
  }
  function attach({ item, media, host, onMode = () => {
  }, onChange = () => {
  }, onEmptyClick = null }) {
    const draft = draftOf(item);
    const images = /* @__PURE__ */ new Map();
    const canvas = h("canvas", { class: "ste-canvas", "aria-hidden": "true" });
    const guideV = h("i", { class: "ste-guide v", hidden: true });
    const guideH = h("i", { class: "ste-guide h", hidden: true });
    const del = h("button", { class: "ste-del", type: "button", title: t("remove"), "aria-label": t("remove"), tabindex: "-1" }, icon("close"));
    const box = h(
      "div",
      { class: "ste-select", hidden: true },
      h("span", { class: "ste-h rotate", "data-h": "rotate", title: t("story_layer_rotate") }),
      h("span", { class: "ste-h scale", "data-h": "scale", title: t("story_layer_scale") }),
      del
    );
    const live = h("div", { class: "ste-live", "aria-live": "polite" });
    const layerEl = h(
      "div",
      { class: "ste-layer", tabindex: "0", role: "group", "aria-roledescription": t("story_layers"), "aria-label": t("story_layers"), title: t("story_layers_hint") },
      canvas,
      guideV,
      guideH,
      box,
      live
    );
    let el;
    let frame;
    if (media.img) {
      frame = h("div", { class: "ste-media" }, media.img, layerEl);
      el = frame;
    } else {
      frame = media.frame;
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
      const out = /* @__PURE__ */ new Map();
      for (const l of draft.layers) {
        if (l.kind === "sticker" && !(l.w && l.h)) continue;
        out.set(l.id, L.layerSize(l, W(), measure));
      }
      return out;
    }
    function layerName(l) {
      if (!l) return "";
      if (l.kind === "text") return t("story_layer_text", { text: l.text.length > 40 ? `${l.text.slice(0, 40)}…` : l.text });
      if (l.kind === "emoji") return t("story_layer_emoji", { emoji: l.text });
      return t("sticker");
    }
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
      const g = canvas.getContext("2d");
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
        transform: `translate(-50%, -50%) rotate(${l.rotation || 0}deg)`
      });
    }
    function select(id, announce = true) {
      selected = id;
      layerEl.setAttribute("aria-label", id ? `${t("story_layers")}: ${layerName(layerById(id))}` : t("story_layers"));
      if (announce && id) live.textContent = layerName(layerById(id));
      paintSelection();
    }
    function guides(s) {
      guideV.hidden = !s?.centerX;
      guideH.hidden = !s?.centerY;
    }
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
      live.textContent = t("story_layer_removed");
      repaint();
      onChange();
    }
    function undo() {
      const before = draft.history.undo();
      if (!before) return;
      draft.layers = before.layers;
      draft.strokes = before.strokes;
      if (!layerById(selected)) select(null);
      for (const l of draft.layers) if (l.kind === "sticker") loadSticker(l).catch(() => {
      });
      repaint();
      onChange();
    }
    function full() {
      if (draft.layers.length < L.LIMITS.LAYERS) return false;
      toast(t("story_layers_full", { count: L.LIMITS.LAYERS }));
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
      stickerImage(id).then((img) => {
        if (destroyed) return;
        images.set(id, img);
        add(L.stickerLayer(draft.nextId++, id, img.naturalWidth, img.naturalHeight));
      }).catch(() => toast(t("story_sticker_failed")));
    }
    function openPicker(anchor) {
      if (document.querySelector(".emoji-panel:not(.leaving)")) return closeFloating();
      openEmojiPanel({
        anchor,
        onPick: (emoji) => addEmoji(emoji),
        stickers: canUse("stickers") ? { onPick: (s) => addSticker(s.id) } : null,
        onClose: () => layerEl.focus({ preventScroll: true })
      });
      return void 0;
    }
    layerEl.addEventListener("pointerdown", (e) => {
      if (e.button !== 0 || mode === "text") return;
      const p = point(e);
      if (mode === "draw") {
        if (draft.strokes.length >= L.LIMITS.STROKES) {
          toast(t("story_strokes_full", { count: L.LIMITS.STROKES }));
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
        gesture = { kind: "empty", had, from: p };
        return;
      }
      e.preventDefault();
      layerEl.focus({ preventScroll: true });
      layerEl.setPointerCapture(e.pointerId);
      select(hit.id);
      gesture = { kind: "move", id: hit.id, start: { ...hit }, from: p, moved: false };
    });
    layerEl.addEventListener("pointermove", (e) => {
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
      if (!gesture || gesture.kind === "empty") return;
      if (!gesture.moved) {
        if (Math.hypot(p.x - gesture.from.x, p.y - gesture.from.y) < DRAG_SLOP) return;
        gesture.moved = true;
        remember();
        toFront(gesture.id);
      }
      const frameGeo = geometry();
      let raw;
      if (gesture.kind === "move") {
        raw = L.moved(gesture.start, frameGeo, p.x - gesture.from.x, p.y - gesture.from.y);
      } else if (gesture.kind === "scale") {
        const d0 = Math.max(4, Math.hypot(gesture.from.x - gesture.c.x, gesture.from.y - gesture.c.y));
        const d1 = Math.hypot(p.x - gesture.c.x, p.y - gesture.c.y);
        raw = { ...gesture.start, scale: L.clampScale(gesture.start.scale * (d1 / d0)) };
      } else {
        const turn = L.angleOf(gesture.c, p) - L.angleOf(gesture.c, gesture.from);
        raw = { ...gesture.start, rotation: L.normAngle(gesture.start.rotation + turn) };
      }
      const s = e.altKey || gesture.kind === "scale" ? { layer: raw, centerX: false, centerY: false } : L.snap(raw, frameGeo, SNAP_PX);
      const next = gesture.kind === "move" ? { ...s.layer, rotation: raw.rotation } : gesture.kind === "rotate" ? { ...raw, rotation: s.layer.rotation } : s.layer;
      replace(next);
      guides(gesture.kind === "move" ? s : null);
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
      if (g.kind === "empty" && e.type === "pointerup" && !g.had && onEmptyClick) onEmptyClick();
      if (g.moved) live.textContent = layerName(layerById(g.id));
      paintSelection();
    };
    layerEl.addEventListener("pointerup", endPointer);
    layerEl.addEventListener("pointercancel", endPointer);
    layerEl.addEventListener("dblclick", (e) => {
      if (mode) return;
      const hit = L.hitTest(draft.layers, sizes(), geometry(), point(e), MIN_TOUCH);
      if (hit?.kind === "text") openText(hit);
    });
    del.addEventListener("click", (e) => {
      e.stopPropagation();
      if (selected != null) removeLayer(selected);
    });
    layerEl.addEventListener(
      "wheel",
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
        const next = e.shiftKey ? { ...hit, rotation: L.normAngle(hit.rotation + Math.sign(delta) * Math.min(15, Math.abs(delta) / 8)) } : { ...hit, scale: L.clampScale(hit.scale * Math.exp(-delta * 15e-4)) };
        replace(next);
        repaint();
      },
      { passive: false }
    );
    layerEl.addEventListener("keydown", (e) => {
      if (mode) return;
      const l = layerById(selected);
      const step = (dx, dy) => {
        if (performance.now() - keyBurst > 600) remember();
        keyBurst = performance.now();
        replace(L.moved(l, geometry(), dx, dy));
      };
      if (e.key === "Tab" && draft.layers.length) {
        const i = draft.layers.findIndex((x) => x.id === selected);
        const next = e.shiftKey ? i < 0 ? draft.layers.length - 1 : i - 1 : i + 1;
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
      if (e.key === "Delete" || e.key === "Backspace") removeLayer(l.id);
      else if (e.key === "ArrowLeft") step(-unit, 0);
      else if (e.key === "ArrowRight") step(unit, 0);
      else if (e.key === "ArrowUp") step(0, -unit);
      else if (e.key === "ArrowDown") step(0, unit);
      else if (e.key === "+" || e.key === "=" || e.key === "-") {
        if (performance.now() - keyBurst > 600) remember();
        keyBurst = performance.now();
        replace({ ...l, scale: L.clampScale(l.scale * (e.key === "-" ? 1 / 1.1 : 1.1)) });
      } else if (e.key === "[" || e.key === "]") {
        if (performance.now() - keyBurst > 600) remember();
        keyBurst = performance.now();
        replace({ ...l, rotation: L.normAngle(l.rotation + (e.key === "[" ? -15 : 15) / big) });
      } else if ((e.key === "Enter" || e.key === "F2") && l.kind === "text") openText(l);
      else return;
      e.preventDefault();
      e.stopPropagation();
      repaint();
    });
    const onDocKey = (e) => {
      if (destroyed || !(e.ctrlKey || e.metaKey) || e.altKey || e.key.toLowerCase() !== "z" || e.shiftKey) return;
      if (e.target instanceof Element && e.target.closest('input, textarea, [contenteditable="true"]')) return;
      if (mode === "text" || !draft.history.size) return;
      e.preventDefault();
      undo();
    };
    document.addEventListener("keydown", onDocKey);
    function setMode(next) {
      for (const x of modeEls) x.remove();
      modeEls = [];
      mode = next;
      layerEl.classList.toggle("drawing", next === "draw");
      host.classList.toggle("ste-mode", !!next);
      host.classList.toggle("ste-mode-text", next === "text");
      host.classList.toggle("ste-mode-draw", next === "draw");
      closeFloating();
      paintSelection();
      onMode(next);
    }
    function swatches(current, onPick, vertical = false) {
      return h(
        "div",
        { class: `ste-colors${vertical ? " vertical" : ""}`, role: "radiogroup", "aria-label": t("story_color") },
        L.COLORS.map(
          (c, i) => h("button", {
            class: `ste-color${L.unsigned(current) === c ? " on" : ""}`,
            type: "button",
            role: "radio",
            "aria-checked": String(L.unsigned(current) === c),
            title: t(`story_color_${COLOR_NAMES[i]}`),
            "aria-label": t(`story_color_${COLOR_NAMES[i]}`),
            style: { background: L.css(c) },
            onclick: (e) => onPick(c, e, i)
          })
        )
      );
    }
    function openDraw() {
      if (!canUse("storyEditor")) return;
      select(null);
      setMode("draw");
      const undoBtn = h("button", { class: "ste-round", type: "button", title: t("story_undo"), "aria-label": t("story_undo"), "aria-keyshortcuts": "Control+Z", onclick: () => undo() }, icon("undo"));
      const bar = h("div", { class: "ste-bar" }, undoBtn, h("span", { class: "ste-bar-gap" }), h("button", { class: "ste-done", type: "button", onclick: () => closeMode() }, t("done")));
      const side = h("div", { class: "ste-side" });
      const paintSide = () => {
        side.replaceChildren(
          swatches(
            drawColor,
            (c, e, i) => {
              drawColor = c;
              paintSide();
              if (e?.detail === 0) side.querySelector(`.ste-color:nth-child(${i + 1})`)?.focus();
            },
            true
          ),
          h(
            "div",
            { class: "ste-brushes", role: "radiogroup", "aria-label": t("story_brush") },
            L.BRUSHES.map(
              (w, i) => h(
                "button",
                { class: `ste-brush${i === brush ? " on" : ""}`, type: "button", role: "radio", "aria-checked": String(i === brush), title: t(`story_size_${BRUSH_NAMES[i]}`), "aria-label": `${t("story_brush")}: ${t(`story_size_${BRUSH_NAMES[i]}`)}`, onclick: (e) => {
                  brush = i;
                  paintSide();
                  if (e.detail === 0) side.querySelector(`.ste-brush:nth-child(${i + 1})`)?.focus();
                } },
                h("i", { style: { width: `${6 + i * 6}px`, height: `${6 + i * 6}px`, background: L.css(drawColor) } })
              )
            )
          )
        );
      };
      paintSide();
      modeEls = [bar, side];
      host.append(bar, side);
      layerEl.focus({ preventScroll: true });
    }
    function closeMode() {
      if (mode === "text") modeEls.find((x) => x.classList.contains("ste-text"))?.finish?.();
      else setMode(null);
    }
    function openText(layer = null) {
      if (!canUse("storyEditor")) return;
      if (!layer && full()) return;
      select(null);
      setMode("text");
      editingId = layer?.id ?? null;
      repaint();
      let color = layer?.color ?? L.COLORS[0];
      let size = layer?.size ?? 1;
      let hl = { ...L.noHighlight(), ...layer?.highlight || {} };
      let paintHl = false;
      const width = W();
      const area = h("textarea", { class: "ste-input", rows: "1", maxlength: String(L.LIMITS.TEXT), spellcheck: "true", "aria-label": t("story_text_tool"), placeholder: t("story_text_hint") });
      area.value = layer?.text || "";
      const preview = h("canvas", { class: "ste-input-paint", "aria-hidden": "true" });
      const block = h("div", { class: "ste-input-block" }, preview, area);
      const sizeKnob = h("i", { class: "ste-size-knob" });
      const sizeEl = h("div", { class: "ste-size", role: "slider", tabindex: "0", "aria-label": t("story_text_size"), "aria-orientation": "vertical", "aria-valuemin": "0", "aria-valuemax": "100" }, h("span", { class: "ste-size-wedge" }), sizeKnob);
      const top = h("div", { class: "ste-text-top" });
      const bottom = h("div", { class: "ste-text-bottom" });
      const veil = h("div", { class: "ste-text", role: "dialog", "aria-label": t("story_text_tool") }, block, sizeEl, top, bottom);
      function relayout() {
        const px = L.fontPx({ kind: "text", size }, width);
        const wrap = L.wrapPx(width);
        const text = area.value;
        const lay = L.layoutText(text || " ", px, wrap, (s) => measure(s, px));
        const m = L.marginPx(hl, px);
        Object.assign(area.style, {
          width: `${wrap}px`,
          height: `${lay.height}px`,
          font: L.font(px),
          lineHeight: `${lay.lineHeight}px`,
          // Auf einem hellen Kasten verschwände ein weißer Cursor – dort in der Farbe der Schrift.
          caretColor: hl.kind === "box" ? L.css(color) : "#fff"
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
        const g = preview.getContext("2d");
        g.setTransform(dpr, 0, 0, dpr, 0, 0);
        g.clearRect(0, 0, pw, ph);
        g.translate(m, m);
        if (text) drawTextBlock(g, { kind: "text", text, color, size, highlight: hl, rotation: 0 }, L.layoutText(text, px, wrap, (s) => measure(s, px)), px, dpr);
        const f = L.sliderFraction(size);
        sizeKnob.style.top = `${(1 - f) * 100}%`;
        sizeEl.setAttribute("aria-valuenow", String(Math.round(f * 100)));
        sizeEl.setAttribute("aria-valuetext", `${Math.round(size * 100)} %`);
      }
      const keep = (e, selector) => e?.detail === 0 ? veil.querySelector(selector)?.focus() : area.focus();
      function paintTop() {
        const label = t(`story_highlight_${hl.kind}`);
        const a = h(
          "button",
          { class: `ste-round ste-a ${hl.kind}`, type: "button", title: `${t("story_highlight")}: ${label}`, "aria-label": t("story_highlight"), "aria-description": label, onclick: (e) => {
            hl = L.nextHighlight(hl);
            if (hl.kind === "none") paintHl = false;
            paintTop();
            paintBottom();
            relayout();
            keep(e, ".ste-a");
          } },
          h("span", { "aria-hidden": "true" }, "A")
        );
        const weight = hl.kind === "outline" ? h(
          "button",
          { class: "ste-round ste-weight", type: "button", title: `${t("story_highlight_weight")}: ${t(`story_size_${hl.weight}`)}`, "aria-label": t("story_highlight_weight"), "aria-description": t(`story_size_${hl.weight}`), onclick: (e) => {
            hl = { ...hl, weight: L.nextWeight(hl.weight) };
            paintTop();
            relayout();
            keep(e, ".ste-weight");
          } },
          h("i", { class: hl.weight })
        ) : null;
        top.replaceChildren(...[a, weight, h("button", { class: "ste-done", type: "button", onclick: () => finish() }, t("done"))].filter(Boolean));
      }
      function paintBottom() {
        const parts = [];
        if (hl.kind !== "none") {
          const chip = (on, label, c, fn) => h("button", { class: `ste-chip${on ? " on" : ""}`, type: "button", role: "radio", "aria-checked": String(on), onclick: fn }, h("i", { style: { background: L.css(c) } }), h("span", {}, label));
          parts.push(
            h(
              "div",
              { class: "ste-targets", role: "radiogroup", "aria-label": t("story_color") },
              chip(!paintHl, t("story_highlight_text"), color, (e) => {
                paintHl = false;
                paintBottom();
                keep(e, ".ste-chip:nth-child(1)");
              }),
              chip(paintHl, t(`story_highlight_${hl.kind}`), L.highlightColor(hl, color), (e) => {
                paintHl = true;
                paintBottom();
                keep(e, ".ste-chip:nth-child(2)");
              })
            )
          );
          const range = h("input", { class: "ste-opacity", type: "range", min: "10", max: "100", step: "5", value: String(L.percent(hl.alpha)), "aria-label": t("story_highlight_opacity") });
          const pct = h("span", { class: "ste-pct" }, `${L.percent(hl.alpha)} %`);
          range.addEventListener("input", () => {
            hl = { ...hl, alpha: L.snapAlpha(Number(range.value) / 100) };
            pct.textContent = `${L.percent(hl.alpha)} %`;
            relayout();
          });
          parts.push(h("div", { class: "ste-alpha" }, icon("opacity"), range, pct));
        }
        parts.push(
          swatches(paintHl ? L.highlightColor(hl, color) : color, (c, e, i) => {
            if (paintHl) hl = { ...hl, color: c };
            else color = c;
            paintBottom();
            relayout();
            keep(e, `.ste-colors .ste-color:nth-child(${i + 1})`);
          })
        );
        bottom.replaceChildren(...parts);
      }
      function setSize(fraction) {
        size = L.sliderSize(fraction);
        relayout();
      }
      sizeEl.addEventListener("pointerdown", (e) => {
        e.preventDefault();
        sizeEl.setPointerCapture(e.pointerId);
        const from = (ev) => {
          const r = sizeEl.getBoundingClientRect();
          setSize(1 - (ev.clientY - r.top - 14) / Math.max(1, r.height - 28));
        };
        from(e);
        const move = (ev) => from(ev);
        const up = () => {
          sizeEl.removeEventListener("pointermove", move);
          sizeEl.removeEventListener("pointerup", up);
          area.focus();
        };
        sizeEl.addEventListener("pointermove", move);
        sizeEl.addEventListener("pointerup", up);
      });
      sizeEl.addEventListener("keydown", (e) => {
        const f = L.sliderFraction(size);
        const d = { ArrowUp: 0.05, ArrowRight: 0.05, ArrowDown: -0.05, ArrowLeft: -0.05, PageUp: 0.2, PageDown: -0.2 }[e.key];
        if (d != null) setSize(f + d);
        else if (e.key === "Home") setSize(0);
        else if (e.key === "End") setSize(1);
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
      area.addEventListener("input", () => relayout());
      area.addEventListener("keydown", (e) => {
        if (e.key === "Enter" && (e.ctrlKey || e.metaKey)) {
          e.preventDefault();
          finish();
        }
      });
      veil.addEventListener("pointerdown", (e) => {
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
      else media.img.addEventListener("load", () => {
        fitImage();
        repaint();
      }, { once: true });
      requestAnimationFrame(() => frame.parentElement && resize.observe(frame.parentElement));
    }
    for (const l of draft.layers) if (l.kind === "sticker") loadSticker(l).catch(() => {
    });
    fontsReady().then(repaint);
    repaint();
    function tool(label, iconName, fn, extra = {}) {
      const locked = !canUse("storyEditor");
      return h(
        "button",
        { class: "icon-btn ste-tool", type: "button", title: locked ? lockTitle("storyEditor", label) : label, "aria-label": label, disabled: locked, onclick: fn, ...extra },
        icon(iconName)
      );
    }
    return {
      el,
      /** Werkzeuge für den Kopf der Sendeansicht wie oben rechts in der App: Emojis und Sticker, Text, Zeichnen, Rückgängig. */
      tools() {
        return [
          draft.history.size && canUse("storyEditor") ? tool(t("story_undo"), "undo", () => undo(), { "aria-keyshortcuts": "Control+Z" }) : null,
          tool(t("story_emoji_tool"), "emoji", (e) => {
            e.stopPropagation();
            openPicker(e.currentTarget);
          }),
          tool(t("story_text_tool"), "text", () => openText(null)),
          tool(t("story_draw_tool"), "edit", () => openDraw())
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
        document.removeEventListener("keydown", onDocKey);
        for (const x of modeEls) x.remove();
        host.classList.remove("ste-mode", "ste-mode-text", "ste-mode-draw");
        layerEl.remove();
      }
    };
  }
  const clamp01 = (v) => Math.min(1, Math.max(0, v));
  return Object.freeze({ attach, draftOf, requestOf, paintAll, stickerImage });
})();

