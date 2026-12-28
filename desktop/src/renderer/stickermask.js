'use strict';

/*
 * Sticker am Computer – das Rechnen ohne Fenster (Pixel, Masken, Suche); die Oberfläche dazu steht in stickereditor.js
 * und stickerpanel.js:
 *
 *   MODELS, AUTO     – die Modelle zum Freistellen (Dateien, Eingaben, Ausgabe) und die Schritte der Automatik. NUR HIER
 *                      einstellen – Vor- und Nachverarbeitung lesen alles daraus.
 *   inputTensor      – Pixel (size × size, RGBA) → Eingabe eines Modells (Float32, NCHW; bei MagicTouch mit Tipp-Ebene)
 *   maskOf           – Ausgabe → Maske 0…1
 *   resizeMask       – Maske bilinear auf eine andere Größe (Bild, Vergleich)
 *   alphaOf          – Maske → Deckkraft 0…255 (Rauschen am Rand weg, EDGE)
 *   autoMask         – „Freistellen“: U²-Netp findet die Motive, MagicTouch schneidet jedes an seinen Saatpunkten aus
 *   parts, seedPoints, iou, dilate – die Schritte dazu
 *   components       – zusammenhängende Flächen (8er-Nachbarschaft)
 *   bounds, place    – Motiv im Bild finden und in 512 × 512 mit kleinem Rand einpassen
 *   outline          – weißer Rand (Sticker-Look) über den Abstand zum Motiv (Felzenszwalb)
 *   brush, stroke    – Radierer und Wiederherstellen mit weicher Kante
 *   searchStickers   – Sticker nach Emoji bzw. Suchwort (über die Emoji-Suche)
 *   createParams     – Angaben für „stickerCreate“
 *
 * Läuft in der Oberfläche (window.MeshStickerMask, kommt mit Auswahl bzw. Editor nach – renderer/lazy.js) und unter Node
 * (test/stickermask.test.js).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshStickerMask = api;
})(globalThis, () => {
  /**
   * Modelle (beide Apache-2.0, nach ONNX konvertiert, Gewichte FP16, gerechnet in FP32 – Hinweise in desktop/README.md):
   *  - saliency: U²-Netp (xuebinqin/U-2-Net) – das auffällige Motiv. Ganzes Bild auf 320 × 320 gestreckt (geglättet
   *    verkleinert), RGB/255, dann (x − mean)/std, NCHW; Ausgabe „mask“ 1 × 1 × 320 × 320, schon 0…1 (Sigmoid).
   *  - touch: MediaPipe MagicTouch – das Motiv an einem Punkt. 1 × 4 × 512 × 512: RGB/255 ohne Normierung, vierte Ebene die
   *    Tipp-Vorlage (0, im Kreis mit Radius prior um den Tipp 1); Ausgabe „mask“ 1 × 1 × 512 × 512, Wahrscheinlichkeit.
   */
  const MODELS = Object.freeze({
    saliency: Object.freeze({
      file: 'models/u2netp_320_fp16w.onnx',
      size: 320,
      scale: 255,
      mean: Object.freeze([0.485, 0.456, 0.406]),
      std: Object.freeze([0.229, 0.224, 0.225]),
      prior: 0,
      output: 0,
    }),
    touch: Object.freeze({
      file: 'models/magic_touch_512.onnx',
      size: 512,
      scale: 255,
      mean: Object.freeze([0, 0, 0]),
      std: Object.freeze([1, 1, 1]),
      prior: 5,
      output: 0,
    }),
  });
  /** Deckkraft wächst zwischen diesen Werten der Maske linear von 0 auf 255 (darunter bzw. darüber ganz). */
  const EDGE = Object.freeze([0.04, 0.96]);

  /**
   * „Freistellen“ ohne Tipp (wie die Referenz der App, auto_pipeline_reference.py): Maske von U²-Netp über threshold in
   * Flächen; behalten, was mindestens minArea des Bildes und relArea der größten hat, höchstens maxParts. Je Fläche bis zu
   * seeds Saatpunkte (nacheinander die Mitte – Maximum der Abstandstransformation, der Bildrand zählt als Hintergrund –,
   * danach ein Kreis mit seedRadius · √Fläche gesperrt), je Punkt MagicTouch; die Maske mit der besten Überdeckung (IoU)
   * mit der Fläche gilt. Unter minIou die Maske von U²-Netp in der um dilate Pixel vergrößerten Fläche. Alles zusammen:
   * je Pixel das Maximum.
   */
  const AUTO = Object.freeze({ threshold: 0.5, minArea: 0.02, relArea: 0.15, maxParts: 3, seeds: 3, seedRadius: 0.35, minIou: 0.5, dilate: 3 });

  /** Fertiger Sticker: 512 × 512 mit Durchsichtigkeit, Motiv mit kleinem Rand eingepasst, höchstens 100 KiB. */
  const SIDE = 512;
  const MARGIN = 16;
  const MAX_BYTES = 100 * 1024;
  /** Qualitäten für WebP, bis es passt (canvas.toBlob). */
  const WEBP_QUALITIES = Object.freeze([0.92, 0.85, 0.78, 0.7, 0.6, 0.5, 0.4, 0.3, 0.2]);
  /** Längste Seite, in der der Editor rechnet – für 512 × 512 reicht das, und Pinsel und Flächen bleiben flott. */
  const WORK_SIDE = 1024;
  /** Ab dieser Deckkraft gehört ein Pixel zu einem Motiv (Flächen, Umriss). */
  const SOLID = 32;
  /** Weißer Rand im fertigen Sticker (Pixel bei 512 × 512). */
  const OUTLINE = 9;

  const clamp01 = (v) => (v < 0 ? 0 : v > 1 ? 1 : v);

  /**
   * Pixel (RGBA, model.size², ganzes Bild gestreckt, Durchsichtiges auf Weiß – stickereditor.js) → Eingabe des Modells
   * (NCHW). tap {x, y} (0…1 im Bild): die Tipp-Vorlage als weitere Ebene (nur MagicTouch).
   */
  function inputTensor(rgba, model, tap = null) {
    const size = model.size;
    const n = size * size;
    if (!rgba || rgba.length < n * 4) throw new Error('Pixel fehlen');
    const out = new Float32Array((model.prior ? 4 : 3) * n);
    for (let c = 0; c < 3; c++) {
      const mean = model.mean[c];
      const std = model.std[c];
      for (let i = 0; i < n; i++) out[c * n + i] = (rgba[i * 4 + c] / model.scale - mean) / std;
    }
    if (model.prior && tap) {
      // Gefüllter Kreis um den Tipp (Pixelmitten im Abstand ≤ prior) wie ImageDraw.ellipse in der Referenz.
      const cx = tap.x * size;
      const cy = tap.y * size;
      const r = model.prior;
      for (let y = Math.max(0, Math.floor(cy - r - 1)); y <= Math.min(size - 1, Math.ceil(cy + r)); y++) {
        for (let x = Math.max(0, Math.floor(cx - r - 1)); x <= Math.min(size - 1, Math.ceil(cx + r)); x++) {
          if ((x + 0.5 - cx) ** 2 + (y + 0.5 - cy) ** 2 <= r * r) out[3 * n + y * size + x] = 1;
        }
      }
    }
    return out;
  }

  /** Ausgabe des Modells (eine Ebene) → Maske 0…1 (beide Modelle liefern schon Wahrscheinlichkeiten). */
  function maskOf(data) {
    const out = new Float32Array(data.length);
    for (let i = 0; i < data.length; i++) out[i] = clamp01(data[i]);
    return out;
  }

  /** Maske (sw × sh) bilinear auf dw × dh (Pixelmitten wie beim Skalieren eines Bildes). */
  function resizeMask(src, sw, sh, dw, dh) {
    const out = new Float32Array(dw * dh);
    const kx = sw / dw;
    const ky = sh / dh;
    for (let y = 0; y < dh; y++) {
      const fy = Math.min(sh - 1, Math.max(0, (y + 0.5) * ky - 0.5));
      const y0 = Math.floor(fy);
      const y1 = Math.min(sh - 1, y0 + 1);
      const wy = fy - y0;
      for (let x = 0; x < dw; x++) {
        const fx = Math.min(sw - 1, Math.max(0, (x + 0.5) * kx - 0.5));
        const x0 = Math.floor(fx);
        const x1 = Math.min(sw - 1, x0 + 1);
        const wx = fx - x0;
        const top = src[y0 * sw + x0] * (1 - wx) + src[y0 * sw + x1] * wx;
        const bottom = src[y1 * sw + x0] * (1 - wx) + src[y1 * sw + x1] * wx;
        out[y * dw + x] = top * (1 - wy) + bottom * wy;
      }
    }
    return out;
  }

  /** Maske 0…1 → Deckkraft 0…255: unter edge[0] durchsichtig, über edge[1] deckend, dazwischen linear. */
  function alphaOf(mask, edge = EDGE) {
    const [lo, hi] = edge;
    const out = new Uint8ClampedArray(mask.length);
    for (let i = 0; i < mask.length; i++) out[i] = Math.round(clamp01((mask[i] - lo) / (hi - lo)) * 255);
    return out;
  }

  /**
   * Zusammenhängende Flächen ab dem Wert min (8er-Nachbarschaft): labels je Pixel (0 = keine), count Flächen, sizes[label]
   * Pixel je Fläche.
   */
  function components(values, w, h, min = SOLID) {
    const labels = new Int32Array(w * h);
    const sizes = [0];
    const stack = new Int32Array(w * h);
    let count = 0;
    for (let start = 0; start < w * h; start++) {
      if (labels[start] || values[start] < min) continue;
      count++;
      let top = 0;
      let size = 0;
      stack[top++] = start;
      labels[start] = count;
      while (top) {
        const p = stack[--top];
        size++;
        const px = p % w;
        const py = (p - px) / w;
        for (let dy = -1; dy <= 1; dy++) {
          const ny = py + dy;
          if (ny < 0 || ny >= h) continue;
          for (let dx = -1; dx <= 1; dx++) {
            const nx = px + dx;
            if ((!dx && !dy) || nx < 0 || nx >= w) continue;
            const q = ny * w + nx;
            if (labels[q] || values[q] < min) continue;
            labels[q] = count;
            stack[top++] = q;
          }
        }
      }
      sizes.push(size);
    }
    return { labels, count, sizes };
  }

  /** Kleinstes Rechteck um alles ab der Deckkraft min innerhalb von rect (ganze Pixel); null = nichts zu sehen. */
  function bounds(alpha, w, h, min = 8, rect = { x: 0, y: 0, w, h }) {
    let x0 = Infinity;
    let y0 = Infinity;
    let x1 = -1;
    let y1 = -1;
    for (let y = rect.y; y < rect.y + rect.h; y++) {
      for (let x = rect.x; x < rect.x + rect.w; x++) {
        if (alpha[y * w + x] < min) continue;
        if (x < x0) x0 = x;
        if (x > x1) x1 = x;
        if (y < y0) y0 = y;
        if (y > y1) y1 = y;
      }
    }
    return x1 < 0 ? null : { x: x0, y: y0, w: x1 - x0 + 1, h: y1 - y0 + 1 };
  }

  /** Rechteck b eingepasst in side × side mit margin Rand ringsum, mittig: Maßstab und Lage. */
  function place(b, side = SIDE, margin = MARGIN) {
    const room = side - 2 * margin;
    const scale = Math.min(room / b.w, room / b.h);
    const w = b.w * scale;
    const h = b.h * scale;
    return { scale, x: (side - w) / 2, y: (side - h) / 2, w, h };
  }

  const FAR = 1e20;

  /** Eine Zeile der Abstandstransformation (Felzenszwalb & Huttenlocher): f → d, quadrierte Abstände. */
  function edt1d(f, n, d, v, z) {
    let k = 0;
    v[0] = 0;
    z[0] = -FAR;
    z[1] = FAR;
    for (let q = 1; q < n; q++) {
      let s = (f[q] + q * q - (f[v[k]] + v[k] * v[k])) / (2 * q - 2 * v[k]);
      while (s <= z[k]) {
        k--;
        s = (f[q] + q * q - (f[v[k]] + v[k] * v[k])) / (2 * q - 2 * v[k]);
      }
      k++;
      v[k] = q;
      z[k] = s;
      z[k + 1] = FAR;
    }
    k = 0;
    for (let q = 0; q < n; q++) {
      while (z[k + 1] < q) k++;
      d[q] = (q - v[k]) * (q - v[k]) + f[v[k]];
    }
  }

  /** Quadrierter Abstand jedes Pixels zum nächsten ab dem Wert min (0 = selbst so weit). */
  function distance2(values, w, h, min = 128) {
    const grid = new Float64Array(w * h);
    for (let i = 0; i < grid.length; i++) grid[i] = values[i] >= min ? 0 : FAR;
    const n = Math.max(w, h);
    const f = new Float64Array(n);
    const d = new Float64Array(n);
    const v = new Int32Array(n);
    const z = new Float64Array(n + 1);
    for (let x = 0; x < w; x++) {
      for (let y = 0; y < h; y++) f[y] = grid[y * w + x];
      edt1d(f, h, d, v, z);
      for (let y = 0; y < h; y++) grid[y * w + x] = d[y];
    }
    for (let y = 0; y < h; y++) {
      for (let x = 0; x < w; x++) f[x] = grid[y * w + x];
      edt1d(f, w, d, v, z);
      for (let x = 0; x < w; x++) grid[y * w + x] = d[x];
    }
    return grid;
  }

  /**
   * Weißer Rand um das Motiv: Deckkraft der Fläche bis radius Pixel um alles Deckende (geglättet), Motiv eingeschlossen.
   * Im Editor darunter weiß gemalt, darüber das Motiv.
   */
  function outline(alpha, w, h, radius = OUTLINE) {
    const d2 = distance2(alpha, w, h);
    const out = new Uint8ClampedArray(w * h);
    for (let i = 0; i < out.length; i++) out[i] = Math.round(clamp01(radius + 0.5 - Math.sqrt(d2[i])) * 255);
    return out;
  }

  /**
   * Pinsel bei (x, y) mit Radius r: erase macht durchsichtig, sonst kommt base (die Deckkraft des Originals) zurück.
   * Weiche Kante über ein Pixel. Ändert alpha selbst; liefert, ob sich etwas geändert hat.
   */
  function brush(alpha, base, w, h, x, y, r, erase) {
    let changed = false;
    const x0 = Math.max(0, Math.floor(x - r - 1));
    const x1 = Math.min(w - 1, Math.ceil(x + r + 1));
    const y0 = Math.max(0, Math.floor(y - r - 1));
    const y1 = Math.min(h - 1, Math.ceil(y + r + 1));
    for (let py = y0; py <= y1; py++) {
      for (let px = x0; px <= x1; px++) {
        const f = clamp01(r + 0.5 - Math.hypot(px + 0.5 - x, py + 0.5 - y));
        if (!f) continue;
        const i = py * w + px;
        const old = alpha[i];
        const target = erase ? 0 : base ? base[i] : 255;
        const next = erase ? Math.min(old, Math.round(old * (1 - f))) : Math.max(old, Math.round(old + (target - old) * f));
        if (next !== old) {
          alpha[i] = next;
          changed = true;
        }
      }
    }
    return changed;
  }

  /** Strich von (ax, ay) nach (bx, by): Pinsel in kleinen Abständen, damit schnelle Bewegungen keine Lücken lassen. */
  function stroke(alpha, base, w, h, ax, ay, bx, by, r, erase) {
    const len = Math.hypot(bx - ax, by - ay);
    const steps = Math.max(1, Math.ceil(len / Math.max(1, r / 3)));
    let changed = false;
    for (let s = 1; s <= steps; s++) changed = brush(alpha, base, w, h, ax + ((bx - ax) * s) / steps, ay + ((by - ay) * s) / steps, r, erase) || changed;
    return changed;
  }

  // ------------------------------------------------------------------ Freistellen ohne Tipp (AUTO)

  /** Flächen der Maske p (size²) über auto.threshold, groß genug (AUTO), größte zuerst: [{mask: Uint8Array 0/1, area}]. */
  function parts(p, size, auto = AUTO) {
    const bin = new Uint8Array(size * size);
    for (let i = 0; i < bin.length; i++) bin[i] = p[i] > auto.threshold ? 1 : 0;
    const { labels, count, sizes } = components(bin, size, size, 1);
    if (!count) return [];
    const order = Array.from({ length: count }, (_, i) => i + 1).sort((a, b) => sizes[b] - sizes[a]);
    const min = Math.max(auto.minArea * size * size, auto.relArea * sizes[order[0]]);
    return order
      .filter((l) => sizes[l] >= min)
      .slice(0, auto.maxParts)
      .map((l) => {
        const mask = new Uint8Array(size * size);
        for (let i = 0; i < mask.length; i++) if (labels[i] === l) mask[i] = 1;
        return { mask, area: sizes[l] };
      });
  }

  /**
   * Saatpunkte einer Fläche (mask 0/1, w × h): nacheinander der Punkt, der am weitesten vom Hintergrund liegt (der Bildrand
   * zählt als Hintergrund); danach ein Kreis mit radius · √Fläche gesperrt. [{x, y}] als Anteile 0…1 (Pixelmitte).
   */
  function seedPoints(mask, w, h, count = AUTO.seeds, radius = AUTO.seedRadius) {
    const pw = w + 2;
    const ph = h + 2;
    const background = new Uint8ClampedArray(pw * ph).fill(255);
    let area = 0;
    for (let y = 0; y < h; y++) {
      for (let x = 0; x < w; x++) {
        if (!mask[y * w + x]) continue;
        background[(y + 1) * pw + x + 1] = 0;
        area++;
      }
    }
    const d2 = distance2(background, pw, ph);
    const dt = new Float64Array(w * h);
    for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) dt[y * w + x] = mask[y * w + x] ? Math.sqrt(d2[(y + 1) * pw + x + 1]) : 0;
    const r2 = (radius * Math.sqrt(area)) ** 2;
    const out = [];
    for (let k = 0; k < count; k++) {
      let best = 0;
      let at = -1;
      for (let i = 0; i < dt.length; i++) {
        if (dt[i] > best) {
          best = dt[i];
          at = i;
        }
      }
      if (at < 0) break;
      const sx = at % w;
      const sy = (at - sx) / w;
      out.push({ x: (sx + 0.5) / w, y: (sy + 0.5) / h });
      for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) if ((x - sx) ** 2 + (y - sy) ** 2 <= r2) dt[y * w + x] = 0;
    }
    return out;
  }

  /** Überdeckung (Schnitt durch Vereinigung) zweier Masken 0/1 gleicher Größe. */
  function iou(a, b) {
    let both = 0;
    let any = 0;
    for (let i = 0; i < a.length; i++) {
      if (a[i] && b[i]) both++;
      if (a[i] || b[i]) any++;
    }
    return both / Math.max(any, 1);
  }

  /** Maske 0/1 um times Pixel wachsen lassen (Kreuz – wie binary_dilation mit Standardstruktur). */
  function dilate(mask, w, h, times = AUTO.dilate) {
    let cur = mask;
    for (let k = 0; k < times; k++) {
      const next = cur.slice();
      for (let y = 0; y < h; y++) {
        for (let x = 0; x < w; x++) {
          const i = y * w + x;
          if (cur[i]) continue;
          if ((x > 0 && cur[i - 1]) || (x < w - 1 && cur[i + 1]) || (y > 0 && cur[i - w]) || (y < h - 1 && cur[i + w])) next[i] = 1;
        }
      }
      cur = next;
    }
    return cur;
  }

  /**
   * „Freistellen“: p = Maske von U²-Netp (saliency.size²); touch(seed) → Promise der Maske von MagicTouch (touch.size²) an
   * einem Saatpunkt – null, wenn MagicTouch nicht da ist (dann nur U²-Netp in den Flächen). Liefert {mask, size, parts}:
   * die Maske 0…1 (size²) und je Fläche, was sie bestimmt hat ({seed, iou, used: 'touch' | 'saliency'}).
   */
  async function autoMask(p, touch, auto = AUTO) {
    const S = MODELS.saliency.size;
    const T = MODELS.touch.size;
    const list = parts(p, S, auto);
    if (!list.length) return { mask: p, size: S, parts: [] };
    const acc = new Float32Array(T * T);
    const report = [];
    for (const part of list) {
      let best = null;
      let bestIou = -1;
      let bestSeed = null;
      if (touch) {
        for (const seed of seedPoints(part.mask, S, S, auto.seeds, auto.seedRadius)) {
          const m = await touch(seed);
          const small = resizeMask(m, T, T, S, S);
          const bin = new Uint8Array(S * S);
          for (let i = 0; i < bin.length; i++) bin[i] = small[i] > auto.threshold ? 1 : 0;
          const v = iou(bin, part.mask);
          if (v > bestIou) {
            bestIou = v;
            best = m;
            bestSeed = seed;
          }
        }
      }
      let used = 'touch';
      if (!best || bestIou < auto.minIou) {
        const grown = dilate(part.mask, S, S, auto.dilate);
        const limited = new Float32Array(S * S);
        for (let i = 0; i < limited.length; i++) limited[i] = grown[i] ? p[i] : 0;
        best = resizeMask(limited, S, S, T, T);
        used = 'saliency';
      }
      for (let i = 0; i < acc.length; i++) if (best[i] > acc[i]) acc[i] = best[i];
      report.push({ seed: bestSeed, iou: Math.max(0, bestIou), used });
    }
    return { mask: acc, size: T, parts: report };
  }

  // ------------------------------------------------------------------ Suche

  /** Emoji ohne Varianten-Wähler und Hautfarbe – „❤️“ findet „❤“, „👍🏽“ findet „👍“. */
  function bareEmoji(s) {
    return String(s || '').replace(/[︎️]|\uD83C[\uDFFB-\uDFFF]/g, '');
  }

  const EMOJI_RE = /\p{Extended_Pictographic}|\p{Regional_Indicator}/u;

  /** Steht im Suchwort ein Emoji? Dann wird danach gesucht, sonst nach Wörtern (emojiSearch). */
  function hasEmoji(s) {
    return EMOJI_RE.test(String(s || ''));
  }

  /**
   * Sticker zu einer Suche, ohne doppelte: query mit Emoji – Sticker mit diesem Emoji; sonst Wörter über emojiSearch(query)
   * → passende Emojis (meist Treffer der Emoji-Suche, das Beste zuerst). lists: Listen von Stickern {id, emoji} in der
   * Reihenfolge, in der sie zählen (Zuletzt, Favoriten, Pakete).
   */
  function searchStickers(lists, query, emojiSearch = () => []) {
    const q = String(query || '').trim();
    if (!q) return [];
    const wanted = hasEmoji(q)
      ? [...new Intl.Segmenter(undefined, { granularity: 'grapheme' }).segment(q)].map((x) => bareEmoji(x.segment)).filter((x) => hasEmoji(x))
      : emojiSearch(q).map(bareEmoji).filter(Boolean);
    if (!wanted.length) return [];
    const rank = (s) => {
      const own = bareEmoji(s.emoji);
      return own ? wanted.findIndex((e) => own.includes(e)) : -1;
    };
    const seen = new Set();
    const hits = [];
    for (const list of lists) {
      for (const s of list || []) {
        if (!s?.id || seen.has(s.id)) continue;
        const r = rank(s);
        if (r < 0) continue;
        seen.add(s.id);
        hits.push({ s, r, i: hits.length });
      }
    }
    return hits.sort((a, b) => a.r - b.r || a.i - b.i).map((x) => x.s);
  }

  /**
   * Am Computer erstellter Sticker → Angaben für „stickerCreate“: nur Gesetztes, Texte gekürzt. Ohne pack/newPack und ohne fav
   * legt das Handy ihn in die Favoriten; send = gleich in diesen Chat senden (replyTo und thread – Stufe 36 – nur dann).
   */
  function createParams({ upload, size, name, emoji, pack, newPack, fav, send, replyTo, thread } = {}) {
    const p = { upload: String(upload), ...(Number(size) > 0 ? { size: Number(size) } : {}), name: String(name || 'sticker.webp').slice(0, 200) };
    if (emoji) p.emoji = String(emoji).slice(0, 32);
    if (pack) p.pack = String(pack);
    else if (newPack && String(newPack).trim()) p.newPack = String(newPack).trim().slice(0, 64);
    if (fav) p.fav = true;
    if (send) {
      p.send = String(send);
      if (replyTo) p.replyTo = String(replyTo);
      if (thread) p.thread = String(thread);
    }
    return p;
  }

  /** Gzip (etwa Telegram-Sticker, .tgs) – Lottie dann erst entpacken. */
  function isGzip(bytes) {
    return !!bytes && bytes.length > 2 && bytes[0] === 0x1f && bytes[1] === 0x8b;
  }

  /** So groß darf ein Lottie-Sticker entpackt sein – üblich sind unter 1 MB (Telegram: höchstens 64 KB gepackt). */
  const MAX_UNPACKED = 16 * 1024 * 1024;

  /**
   * Gzip entpacken, höchstens max Bytes: Der Sticker kommt von Fremden, und wenige Kilobyte können sich zu Gigabytes entpacken –
   * das ließe die Oberfläche abstürzen, sobald der Chat offen ist. Darüber ein Fehler (der Sticker gilt als nicht verfügbar).
   */
  async function gunzip(bytes, max = MAX_UNPACKED) {
    const reader = new Blob([bytes]).stream().pipeThrough(new DecompressionStream('gzip')).getReader();
    const parts = [];
    let size = 0;
    for (;;) {
      const { value, done } = await reader.read();
      if (done) break;
      size += value.length;
      if (size > max) {
        reader.cancel().catch(() => {});
        throw new Error('Sticker zu groß');
      }
      parts.push(value);
    }
    const out = new Uint8Array(size);
    let at = 0;
    for (const p of parts) {
      out.set(p, at);
      at += p.length;
    }
    return out;
  }

  return Object.freeze({
    MODELS,
    AUTO,
    EDGE,
    SIDE,
    MARGIN,
    MAX_BYTES,
    WEBP_QUALITIES,
    WORK_SIDE,
    SOLID,
    OUTLINE,
    inputTensor,
    maskOf,
    resizeMask,
    alphaOf,
    components,
    bounds,
    place,
    distance2,
    outline,
    brush,
    stroke,
    parts,
    seedPoints,
    iou,
    dilate,
    autoMask,
    bareEmoji,
    hasEmoji,
    searchStickers,
    createParams,
    isGzip,
    gunzip,
  });
});
