'use strict';

/*
 * Ebenen des Status-Editors am Computer (storyeditor.js) ohne DOM – Maße, Schriften, Zeilenumbruch, Effekte, Farbflächen,
 * Geometrie und was an „storyPost“ geht. Alles wie im Editor der App. Fotos und Farbflächen zeichnet der Computer selbst
 * fertig (dieselbe Routine wie die Vorschau) und schickt ein Foto; Ebenen als Daten (toRequest, Stufe 40, phonecompat.js
 * storyEditor) bekommt nur noch ein Handy unter Stufe 68 für ein Video:
 *
 *  - Maße relativ zur Bildbreite wie StoryOverlayStyle (ui/stories/StoryOverlays.kt): Schrift 0,075 · Breite mal der Größe
 *    vom Regler, Emojis 0,16, Sticker mit der längsten Seite 0,4, Zeilen bis 0,86 · Breite, Pinsel 0,012. Fett, mittig,
 *    einfacher Umbruch ohne Silbentrennung, Text ohne Hervorhebung mit leichtem Schatten. Zeilenhöhe und Grundlinie wie
 *    Roboto beim Einbrennen (StaticLayout ohne Rand) – dieselbe Schrift liegt dem Computer bei (fonts/, „MeshUp Roboto“).
 *  - Schriften, Schnitt und Ausrichtung wie StoryFont.kt (FONTS), Farben und eigene Farbe wie StoryPalette.kt, Pinsel wie
 *    StoryBrush (Stift, Marker, Neon, Radierer).
 *  - Effekt wie StoryHighlight.kt: keiner, Umrandung, Kasten hinter jeder Zeile, Neon oder Schatten (alle außer dem Kasten in
 *    drei Stärken), Farbe automatisch oder gewählt, Deckkraft 10 … 100 % in 5-%-Schritten.
 *  - Status ohne Foto wie StoryCanvas.kt: Farben und Verläufe (FILLS), Größe nach Länge, lesbare Schriftfarbe, was ein echter
 *    Textstatus bleibt (plain) und welche Texte zusätzlich unter dem Bild stehen (caption).
 *  - Geometrie wie StoryLayers.kt: Mitte relativ zum Bild (0..1), Vergrößerung 0,3 … 6, Drehung in Grad im Uhrzeigersinn,
 *    Einrasten in der Mitte und bei Vielfachen von 90°, Schriftgröße vom Regler 0,5 … 3 (logarithmisch).
 *  - Anfrage (toRequest): overlays [{kind: text|emoji|sticker, text, sticker, color, x, y, scale, rotation, size, highlight}]
 *    und strokes [{color, width, points}] – Farben als ARGB mit Vorzeichen wie Kotlin-Int, Zahlen gerundet, Striche
 *    vereinfacht; Grenzen wie DesktopStoryOverlays.kt (40 Ebenen, Text bis 700 Zeichen, 200 Striche, je 2000 Punkte).
 *
 * Eine Ebene: {id, kind, text, sticker, color, x, y, scale, rotation, size, highlight, format, canvas, wrap, w, h} – w/h nur
 * bei Bildern (Sticker, Foto, Karten; für das Seitenverhältnis), format (Schrift, Schnitt, Ausrichtung) nur bei Text, canvas =
 * Text auf einer Farbfläche (color null = passend zu ihr, wrap = seine Zeilenbreite). Fotos tragen ihr Bild (image), Karten
 * ihre Angaben (kind weather|music: data, square, moved; Musik dazu cover, range). Ein Strich: {color, width, brush,
 * points: [[x, y], …]}.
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
    /** Zeilenabstand auf einer Farbfläche wie im Textstatus (StoryOverlayStyle.CANVAS_LINE_HEIGHT). */
    CANVAS_LINE_HEIGHT: 1.2,
  });

  /** Farben wie StoryOverlayStyle.COLORS (ARGB, ohne Vorzeichen): Weiß, Schwarz, Rot, Orange, Gelb, Grün, Blau, Lila, Pink. */
  const COLORS = Object.freeze([0xffffffff, 0xff000000, 0xffe53935, 0xfffb8c00, 0xfffdd835, 0xff43a047, 0xff1e88e5, 0xff8e24aa, 0xffec407a]);

  /** Alle Farben wie StoryPalette.COLORS: vorn die obigen, dahinter Pastell, kräftige und Erdtöne. */
  const PALETTE = Object.freeze([
    ...COLORS,
    0xffff2d95, 0xff00e5ff, 0xff76ff03, 0xffffea00, 0xffff6d00,
    0xffffcdd2, 0xffffe0b2, 0xfffff9c4, 0xffc8e6c9, 0xffb3e5fc, 0xffd1c4e9,
    0xffb71c1c, 0xff1b5e20, 0xff0d47a1, 0xff4a148c, 0xff795548, 0xff9e9e9e, 0xff424242,
  ]);

  /**
   * Schriften wie StoryFont.kt: plain = Nummer im echten Textstatus (nur die ersten drei), scale = Größe relativ zur
   * eingestellten, ascent/descent = Kasten über und unter der Grundlinie; top/bottom = Zeilenhöhe der Datei (hhea), under,
   * strike und thick = Lage und Dicke der Linien beim Unter- und Durchstreichen (post, OS/2), alles je Schriftgröße. Die
   * Dateien liegen in fonts/ (dieselben wie res/font der App; Serifen und Handschrift sind die von Android).
   */
  const FONTS = Object.freeze({
    classic: { family: '"MeshUp Roboto", Roboto', plain: 0, scale: 1, ascent: 0.92, descent: 0.32, top: 1900 / 2048, bottom: 500 / 2048, under: 0.073, strike: 0.25, thick: 0.049 },
    serif: { family: '"MeshUp Serif", "Noto Serif", Georgia', plain: 1, scale: 1, ascent: 0.92, descent: 0.32, top: 1.069, bottom: 0.293, under: 0.1, strike: 0.322, thick: 0.05 },
    hand: { family: '"MeshUp Hand", "Dancing Script"', plain: 2, scale: 1, ascent: 0.92, descent: 0.32, top: 0.92, bottom: 0.28, under: 0.1, strike: 0.199, thick: 0.05 },
    poster: { family: '"MeshUp Poster"', plain: null, scale: 1, ascent: 1.1, descent: 0.24, top: 2409 / 2048, bottom: 674 / 2048, under: 0.15, strike: 0.439, thick: 0.05 },
    typewriter: { family: '"MeshUp Typewriter"', plain: null, scale: 0.95, ascent: 0.88, descent: 0.32, top: 1600 / 2048, bottom: 700 / 2048, under: 0.076, strike: 0.271, thick: 0.063 },
    brush: { family: '"MeshUp Brush"', plain: null, scale: 0.92, ascent: 1.12, descent: 0.52, top: 1.303, bottom: 0.453, under: 0.075, strike: 0.276, thick: 0.05 },
    comic: { family: '"MeshUp Comic"', plain: null, scale: 1.1, ascent: 1.06, descent: 0.2, top: 0.883, bottom: 0.181, under: 0.075, strike: 0.433, thick: 0.05 },
    elegant: { family: '"MeshUp Elegant"', plain: null, scale: 1, ascent: 0.95, descent: 0.32, top: 1.058, bottom: 0.291, under: 0.075, strike: 0.25, thick: 0.05 },
    round: { family: '"MeshUp Round"', plain: null, scale: 1.05, ascent: 0.95, descent: 0.28, top: 0.923, bottom: 0.22, under: 0.075, strike: 0.25, thick: 0.05 },
    pixel: { family: '"MeshUp Pixel"', plain: null, scale: 0.62, ascent: 1.2, descent: 0.14, top: 1, bottom: 0, under: 0.075, strike: 0.45, thick: 0.05 },
  });
  const FONT_ORDER = Object.freeze(Object.keys(FONTS));
  const ALIGNS = Object.freeze(['left', 'center', 'right']);
  /** Schnitt eines Textes wie StoryTextFormat: auf Fotos wie bisher (Grundschrift, fett, mittig), auf einer Farbfläche wie ein Textstatus. */
  const PHOTO_FORMAT = Object.freeze({ font: 'classic', bold: true, italic: false, underline: false, strike: false, align: 'center' });
  const CANVAS_FORMAT = Object.freeze({ ...PHOTO_FORMAT, bold: false });

  /** Pinsel wie StoryBrush: Strichbreite im Verhältnis zur eingestellten. Der Radierer nimmt nur Gezeichnetes weg. */
  const BRUSH_KINDS = Object.freeze({ pen: 1, marker: 2.6, neon: 1, eraser: 2.6 });
  /** Strichbreite vom Regler, relativ zur Bildbreite (StoryPalette.WIDTH_MIN/MAX). */
  const STROKE_RANGE = Object.freeze({ MIN: 0.004, MAX: 0.05 });

  /** Hervorhebung wie StoryHighlight.kt; WEIGHTS = Strichbreite der Umrandung, GLOW = Reichweite von Neon, DEPTH = Tiefe des Schattens, relativ zur Schriftgröße. */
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
    GLOW: Object.freeze({ thin: 0.18, medium: 0.32, thick: 0.5 }),
    DEPTH: Object.freeze({ thin: 0.05, medium: 0.09, thick: 0.15 }),
    /** Leuchten um weiße, graue oder schwarze Schrift – farbige leuchtet in ihrer eigenen Farbe. */
    NEON_COLOR: 0xffff2d95,
    SHADOW_STEPS: 10,
  });
  const KINDS = Object.freeze(['none', 'outline', 'box', 'neon', 'shadow']);
  /** Effekte, die ein Handy ab Stufe 40 als Daten versteht (DesktopStoryOverlays.kt). */
  const BASIC_KINDS = Object.freeze(['none', 'outline', 'box']);
  const WEIGHT_ORDER = Object.freeze(['thin', 'medium', 'thick']);

  /** Geometrie wie StoryLayers.kt. */
  const GEOMETRY = Object.freeze({ MIN_SCALE: 0.3, MAX_SCALE: 6, SNAP_DEGREES: 5, SIZE_MIN: 0.5, SIZE_MAX: 3 });

  /** Grenzen einer Anfrage wie DesktopStoryOverlays.kt; STROKE_MIN/MAX = Pinselbreite relativ zur Bildbreite. */
  const LIMITS = Object.freeze({ LAYERS: 40, TEXT: 700, STROKES: 200, POINTS: 2000, STROKE_MIN: 0.002, STROKE_MAX: 0.1 });

  /**
   * Status ohne Foto wie StoryCanvas.kt: 1080 × 1920, ein Text nimmt höchstens 80 % der Höhe ein. FILLS: zuerst die Farben des
   * Textstatus (Stories.BACKGROUNDS), dann Verläufe von oben links nach unten rechts, zuletzt Schwarz und Weiß.
   */
  const CANVAS = Object.freeze({ WIDTH: 1080, HEIGHT: 1920, ASPECT: 9 / 16, MAX_TEXT_HEIGHT: 0.8, MIN_FIT: 0.3, PHONE_WIDTH: 400, PADDING: 32 });
  const BACKGROUNDS = Object.freeze([0xff0078d4, 0xff7b47b8, 0xff1f7a72, 0xffb23a6b, 0xffe65100, 0xff2e7d4f, 0xff37474f, 0xffc2185b, 0xff5c6bc0, 0xff8d6e63]);
  const FILLS = Object.freeze([
    ...BACKGROUNDS.map((c) => Object.freeze([c])),
    ...[
      [0xfffeda75, 0xffd62976, 0xff4f5bd5],
      [0xffff512f, 0xffdd2476],
      [0xffff9966, 0xffff5e62],
      [0xfff7971e, 0xffffd200],
      [0xff11998e, 0xff38ef7d],
      [0xff00c6ff, 0xff0072ff],
      [0xff4776e6, 0xff8e54e9],
      [0xffda22ff, 0xff9733ee],
      [0xffffafbd, 0xffc9ffbf],
      [0xff0f2027, 0xff2c5364],
      [0xff434343, 0xff000000],
      [0xff000000],
      [0xffffffff],
    ].map(Object.freeze),
  ]);

  /** Bilder als Ebene: weiteres Foto (längste Seite höchstens SIDE Pixel, runde Ecken), Wetter- und Musikkarte (MusicCard in StoryMusic.kt). */
  const PHOTO = Object.freeze({ SIDE: 1280, RADIUS: 0.05, SCALE: 1.6, Y: 0.4 });
  const CARD = Object.freeze({
    WIDTH: 960,
    HEIGHT: 240,
    SCALE: 1.9,
    ALONE_Y: 0.45,
    /** Wohin eine Karte zuerst kommt, beste Stelle zuerst; tiefer als LOWEST reicht sie nicht von selbst. */
    SPOTS: Object.freeze([0.72, 0.82, 0.58, 0.42, 0.3, 0.18]),
    SQUARE_SPOTS: Object.freeze([0.05, 0.25, 0.35, 0.45, 0.55, 0.65, 0.75, 0.9]),
    LOWEST: 0.9,
  });
  const CARDS = Object.freeze(['weather', 'music']);
  const IMAGES = Object.freeze(['sticker', 'photo', ...CARDS]);
  /** Ausschnitt der Musik: Vorschlag zu einem Bild oder Text (StoryMusicRules.DEFAULT_MS). */
  const MUSIC_DEFAULT_MS = 30000;

  const BLACK = 0xff000000;
  const WHITE = 0xffffffff;
  /** Ab dieser Leuchtdichte gilt ein Grund als hell, die Schrift darauf wird dunkel (StoryContrast). */
  const LIGHT_LUMINANCE = 0.45;
  const DARK_TEXT = 0xff1c1c1c;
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

  /** Eigene Farbe wie StoryPalette.custom: hue 0..1 rund um den Farbkreis, shade 0 = weiß, 0,5 = reine Farbe, 1 = schwarz. */
  function customColor(hue, shade) {
    const turn = clamp(hue, 0, 1) * 6;
    const s = clamp(shade, 0, 1);
    const channel = (offset) => {
      const pure = clamp(Math.abs(((turn + offset) % 6) - 3) - 1, 0, 1);
      return Math.round((s <= 0.5 ? 1 + (pure - 1) * (s * 2) : pure * (2 - 2 * s)) * 255);
    };
    return ((0xff << 24) | (channel(0) << 16) | (channel(4) << 8) | channel(2)) >>> 0;
  }

  /** Mittlere Farbe eines Hintergrunds – danach richtet sich die Schrift. */
  function averageColor(colors) {
    const channel = (shift) => Math.trunc(colors.reduce((n, c) => n + ((c >>> shift) & 0xff), 0) / colors.length);
    return ((0xff << 24) | (channel(16) << 16) | (channel(8) << 8) | channel(0)) >>> 0;
  }

  /** Lesbare Schriftfarbe auf einem Grund: weiß, auf Hellem dunkel (StoryContrast.textColor). */
  const textColorOn = (argb) => (luminance(argb) >= LIGHT_LUMINANCE ? DARK_TEXT : WHITE);

  // ------------------------------------------------------------------ Hervorhebung

  /** Keine Hervorhebung (Standard, wie bisher: Text mit Schatten). */
  const noHighlight = () => ({ kind: 'none', color: null, alpha: HIGHLIGHT.OUTLINE_ALPHA, weight: 'medium' });

  /** Standard-Deckkraft je Art: Umrandung deckend, Kasten durchscheinend wie bei Instagram. */
  const defaultAlpha = (kind) => (kind === 'box' ? HIGHLIGHT.BOX_ALPHA : HIGHLIGHT.OUTLINE_ALPHA);

  /** Anderer Effekt gewählt: die Deckkraft springt auf den Standard der neuen Art, Farbe und Stärke bleiben. */
  const withKind = (h, kind) => ({ ...noHighlight(), ...h, ...(kind === (h?.kind || 'none') ? {} : { kind, alpha: defaultAlpha(kind) }) });

  /** Hat der Effekt eine Stärke? Der Kasten nicht. */
  const weighted = (h) => !!h && h.kind !== 'none' && h.kind !== 'box';

  /** Knopf „Stärke“: dünn → mittel → dick → dünn. */
  const nextWeight = (w) => WEIGHT_ORDER[(Math.max(0, WEIGHT_ORDER.indexOf(w)) + 1) % WEIGHT_ORDER.length];

  /** Standardfarbe zur Schrift: Schwarz um helle Schrift, Weiß um dunkle. */
  const autoColor = (textColor) => (luminance(textColor) > CONTRAST_SWITCH ? BLACK : WHITE);

  /** Standardfarbe des Effekts: im Kontrast zur Schrift, nur Neon leuchtet in der Farbe der Schrift (NEON_COLOR um farblose). */
  function effectColor(kind, textColor) {
    if (kind !== 'neon') return autoColor(textColor);
    const v = unsigned(textColor);
    const ch = [(v >>> 16) & 0xff, (v >>> 8) & 0xff, v & 0xff];
    return Math.max(...ch) - Math.min(...ch) < 48 ? HIGHLIGHT.NEON_COLOR : v;
  }

  /** Farbe, in der die Hervorhebung gezeichnet wird (deckend; die Deckkraft kommt über die ganze Ebene). */
  const highlightColor = (h, textColor) => opaque(h?.color ?? effectColor(h?.kind, textColor));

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
    // Das Leuchten läuft weich aus, darum etwas mehr als seine Reichweite.
    if (h?.kind === 'neon') return Math.ceil(f32(Math.fround(HIGHLIGHT.GLOW[h.weight] ?? HIGHLIGHT.GLOW.medium) * 1.5, fontPx)) + 1;
    if (h?.kind === 'shadow') return Math.ceil(f32(HIGHLIGHT.DEPTH[h.weight] ?? HIGHLIGHT.DEPTH.medium, fontPx)) + 1;
    return 0;
  }

  /** Kästen hinter den Zeilen (left, right, baseline in Pixeln); leere Zeilen bekommen keinen. ascent/descent je Schrift (FONTS). */
  function boxes(lines, fontPx, ascent = HIGHLIGHT.BOX_ASCENT, descent = HIGHLIGHT.BOX_DESCENT) {
    return lines
      .filter((l) => l.right - l.left > 0.5)
      .map((l) => ({
        left: l.left - HIGHLIGHT.BOX_PAD * fontPx,
        top: l.baseline - ascent * fontPx,
        right: l.right + HIGHLIGHT.BOX_PAD * fontPx,
        bottom: l.baseline + descent * fontPx,
      }));
  }

  // ------------------------------------------------------------------ Maße und Zeilen

  /** Schriftgröße in Pixeln bei Maßstab 1 für ein Bild der Breite width; size vom Regler (nur Text). */
  const fontPx = (layer, width) => (layer.kind === 'emoji' ? STYLE.EMOJI_SIZE * width : STYLE.TEXT_SIZE * width * (layer.size || 1));

  /** Zeilenbreite in Pixeln bei Maßstab 1 – in Vorschau und Einbrennen dieselbe Rundung. */
  const wrapPx = (width, wrap = STYLE.TEXT_WIDTH) => Math.max(1, Math.trunc(round(wrap * width, 6)));

  /** Größe eines Stickers (w × h Pixel) bei Maßstab 1 auf einem Bild der Breite width – längste Seite STICKER_SIZE. */
  function stickerSize(width, w, h) {
    const scale = (STYLE.STICKER_SIZE * width) / Math.max(w || 1, h || 1, 1);
    return { w: (w || 1) * scale, h: (h || 1) * scale };
  }

  /** Schrift für Canvas bzw. CSS: fett wie beim Einbrennen (Typeface.DEFAULT_BOLD = Roboto). */
  const EMOJI_FONTS = '"Noto Color Emoji", "Segoe UI Emoji", "Apple Color Emoji"';
  const font = (px) => `700 ${px}px "MeshUp Roboto", Roboto, ${EMOJI_FONTS}, sans-serif`;

  /** Schnitt einer Ebene (ohne Angabe der auf Fotos). */
  const formatOf = (layer) => layer?.format || PHOTO_FORMAT;
  const fontOf = (format) => FONTS[format?.font] || FONTS.classic;

  /** Andere Schrift gewählt: Fett ist nur die Grundschrift auf Fotos von sich aus – die anderen sind schon kräftig genug. */
  const withFont = (format, name, boldClassic) => ({ ...format, font: name, bold: name === 'classic' && !!boldClassic });

  /** Schrift für Canvas bzw. CSS: Gewicht wie StoryFont.weight – fett, sonst die Grundschrift halbfett und die anderen normal. style: Stelle im Text (fett, kursiv, Code). */
  function fontCss(format, px, style = null) {
    const f = fontOf(format);
    const weight = format?.bold || style?.bold ? 700 : f === FONTS.classic ? 500 : 400;
    const family = style?.code ? '"Roboto Mono", "DejaVu Sans Mono", Consolas, monospace' : f.family;
    return `${format?.italic || style?.italic ? 'italic ' : ''}${weight} ${px}px ${family}, ${EMOJI_FONTS}, ${f === FONTS.serif ? 'serif' : f === FONTS.hand ? 'cursive' : 'sans-serif'}`;
  }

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
   * viel wie passt (greedy) bis zur Zeilenbreite wrap; ein Wort, das allein zu breit ist, bricht zeichenweise. measure(a, b)
   * liefert die Breite der Stelle a..b in Pixeln; Leerraum am Zeilenende zählt nicht (er hängt über). → [{start, end, width}]
   * samt broken (mindestens ein Absatz brauchte mehr als eine Zeile).
   */
  function wrapRanges(text, wrap, measure) {
    const lines = [];
    let broken = false;
    const trimmed = (a, b) => a + trimEnd(text.slice(a, b)).length;
    const fits = (a, b) => measure(a, trimmed(a, b)) <= wrap + 0.01;
    const push = (a, b) => {
      const end = trimmed(a, b);
      lines.push({ start: a, end, width: end > a ? measure(a, end) : 0 });
    };
    let at = 0;
    for (const paragraph of text.split('\n')) {
      let start = at;
      let end = at;
      let pos = at;
      const first = lines.length;
      const place = (tok) => {
        const next = pos + tok.length;
        if (end > start && fits(start, next)) {
          end = next;
          return;
        }
        if (end > start) push(start, end);
        start = pos;
        end = pos;
        if (fits(pos, next)) {
          end = next;
          return;
        }
        // Allein zu breit: Zeichen für Zeichen, so viel wie passt.
        let p = pos;
        for (const g of graphemes(tok)) {
          if (end > start && !fits(start, p + g.length)) {
            push(start, end);
            start = p;
            end = p;
          }
          p += g.length;
          if (SPACE.test(g) && end === start) start = p;
          end = p;
        }
      };
      for (const tok of tokens(paragraph)) {
        place(tok);
        pos += tok.length;
      }
      push(start, end);
      if (lines.length - first > 1) broken = true;
      at += paragraph.length + 1;
    }
    return { lines, broken };
  }

  /** Zeilen eines Textes in einer Schrift: measure(s) liefert die Breite von s. → [{text, width}] */
  function wrapLines(text, wrap, measure) {
    const s = String(text);
    return wrapRanges(s, wrap, (a, b) => measure(s.slice(a, b))).lines.map((l) => ({ text: s.slice(l.start, l.end), width: l.width }));
  }

  /**
   * Gesetzter Text einer Ebene bei Maßstab 1 wie beim Einbrennen: Zeilen in einem Block, der mittig in der vollen Zeilenbreite
   * wrap steht, Höhe Zeilen · LINE_HEIGHT · Schrift. Liefert lines [{text, width, left, right, baseline}] (Pixel, oben links am
   * Kasten der Breite wrap), width = breiteste Zeile, height, wrap und fontPx.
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
   * Formatierung im Text auf einer Farbfläche wie im Textstatus (*fett*, _kursiv_, ~durchgestrichen~, `Code`): parse ist
   * MeshTextFormat.parse. → {text, styles: [{start, end, style}]} – ohne parse bleibt der Text, wie er ist.
   */
  function richText(text, parse) {
    if (!parse) return { text, styles: [] };
    const p = parse(text);
    const styles = p.spans.map((x) => ({ start: p.toDisplay(x.start), end: p.toDisplay(x.end), style: x.style === 'mono' ? 'code' : x.style })).filter((x) => x.end > x.start);
    return { text: p.display, styles };
  }

  /** Teile der Stelle a..b mit gleichem Schnitt: [{start, end, style: null | {bold, italic, strike, code}}]. */
  function runs(styles, a, b) {
    if (!styles.length) return b > a ? [{ start: a, end: b, style: null }] : [];
    const cuts = [...new Set([a, b, ...styles.flatMap((x) => [x.start, x.end]).filter((p) => p > a && p < b)])].sort((x, y) => x - y);
    return cuts.slice(0, -1).map((start, i) => {
      const on = styles.filter((x) => x.start <= start && x.end >= cuts[i + 1]).map((x) => x.style);
      return { start, end: cuts[i + 1], style: on.length ? Object.fromEntries(on.map((x) => [x, true])) : null };
    });
  }

  /**
   * Eine Text- bzw. Emoji-Ebene bei Maßstab 1 auf einem Bild der Breite width gesetzt wie layoutStoryText in der App: Schrift,
   * Schnitt und Ausrichtung der Ebene, auf einer Farbfläche mit Zeilenabstand 1,2 (oben und unten ohne den Überstand) und
   * formatiertem Text (parse). measure(s, px, format, style) → Breite. Lage der Zeilen wie bei layoutText, dazu je Zeile parts
   * [{text, left, width, style}]; px = gesetzte Schriftgröße (mit FONTS.scale), fontPx = Maß für Effekt und Schatten.
   */
  function layoutLayer(layer, width, measure, parse = null) {
    const size = fontPx(layer, width);
    if (layer.kind === 'emoji') {
      const lay = layoutText(layer.text, size, wrapPx(width), (s) => measure(s, size));
      return { ...lay, px: size, format: PHOTO_FORMAT, lines: lay.lines.map((l) => ({ ...l, parts: l.text ? [{ text: l.text, left: l.left, width: l.width, style: null }] : [] })) };
    }
    const format = formatOf(layer);
    const f = fontOf(format);
    const px = size * f.scale;
    const wrap = wrapPx(width, layer.wrap);
    const { text, styles } = richText(String(layer.text), layer.canvas ? parse : null);
    const span = (a, b) => runs(styles, a, b).reduce((n, r) => n + measure(text.slice(r.start, r.end), px, format, r.style), 0);
    const { lines, broken } = wrapRanges(text, wrap, span);
    const widest = Math.max(0, ...lines.map((l) => l.width));
    const block = broken ? wrap : widest;
    const from = (wrap - block) / 2;
    const natural = f.top + f.bottom;
    const lineH = (layer.canvas ? STYLE.CANVAS_LINE_HEIGHT : natural) * px;
    const out = lines.map((l, i) => {
      const left = from + (format.align === 'left' ? 0 : format.align === 'right' ? block - l.width : (block - l.width) / 2);
      let x = left;
      const parts = runs(styles, l.start, l.end).map((r) => {
        const s = text.slice(r.start, r.end);
        const w = measure(s, px, format, r.style);
        const part = { text: s, left: x, width: w, style: r.style };
        x += w;
        return part;
      });
      return { text: text.slice(l.start, l.end), width: l.width, left, right: left + l.width, baseline: i * lineH + f.top * px, parts };
    });
    return { lines: out, width: widest, height: (lines.length - 1) * lineH + natural * px, wrap, fontPx: size, px, format, lineHeight: lineH };
  }

  /** Automatische Schriftgröße eines Textstatus nach Länge (textStorySize, dp auf einem Handy) relativ zu TEXT_SIZE. */
  function autoSize(text) {
    const n = text.length;
    return (n <= 40 ? 38 : n <= 120 ? 30 : n <= 300 ? 24 : 19) / CANVAS.PHONE_WIDTH / STYLE.TEXT_SIZE;
  }

  /** Größter Faktor bis 1, bei dem height(Faktor) in limit passt; mindestens CANVAS.MIN_FIT (StoryCanvas.fit). */
  function fit(limit, height) {
    if (height(1) <= limit) return 1;
    let low = CANVAS.MIN_FIT;
    if (height(low) > limit) return low;
    let high = 1;
    for (let i = 0; i < 8; i++) {
      const mid = (low + high) / 2;
      if (height(mid) <= limit) low = mid;
      else high = mid;
    }
    return low;
  }

  /**
   * Eine Ebene so, wie sie gezeichnet wird (StoryCanvas.shown): Text auf der Farbfläche in der Größe eines Textstatus (autoSize
   * mal Regler; passt er in der Höhe nicht, kleiner) und ohne eigene Farbe in einer lesbaren zu fill. Alles andere bleibt.
   */
  function shown(layer, fill, measure, parse = null) {
    if (!layer.canvas) return layer;
    const sized = { ...layer, size: (layer.size || 1) * autoSize(layer.text), color: layer.color ?? textColorOn(averageColor(fill)) };
    const factor = fit(Math.trunc(CANVAS.HEIGHT * CANVAS.MAX_TEXT_HEIGHT), (k) => layoutLayer({ ...sized, size: sized.size * k }, CANVAS.WIDTH, measure, parse).height);
    return factor === 1 ? sized : { ...sized, size: sized.size * factor };
  }

  /**
   * Ungedrehte Größe einer Ebene bei Maßstab 1 in Pixeln eines Bildes der Breite width (für den Treffer-Test und den Rahmen
   * der Auswahl) – wie in der App die breiteste Zeile samt Rand der Hervorhebung. measure(s, px): Breite von s in Schrift px.
   */
  function layerSize(layer, width, measure, parse = null) {
    if (IMAGES.includes(layer.kind)) return stickerSize(width, layer.w, layer.h);
    const lay = layoutLayer(layer, width, measure, parse);
    const margin = marginPx(highlightOf(layer), lay.fontPx);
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

  /** Mitte der Ebene über dem Papierkorb (unten in der Mitte des Bildes)? Dort losgelassen, ist sie weg (StoryLayers.overTrash). */
  const overTrash = (layer) => layer.y > 0.86 && Math.abs(layer.x - 0.5) < 0.18;

  /** Stellung des Reglers (0 unten … 1 oben) → Schriftgröße, logarithmisch. */
  const sliderSize = (fraction) => GEOMETRY.SIZE_MIN * (GEOMETRY.SIZE_MAX / GEOMETRY.SIZE_MIN) ** clamp(fraction, 0, 1);

  /** Schriftgröße → Stellung des Reglers. */
  const sliderFraction = (size) => (size <= GEOMETRY.SIZE_MIN ? 0 : clamp(Math.log(size / GEOMETRY.SIZE_MIN) / Math.log(GEOMETRY.SIZE_MAX / GEOMETRY.SIZE_MIN), 0, 1));

  // ------------------------------------------------------------------ Ebenen anlegen

  /**
   * Textebene wie nach „Fertig“ im Editor der App: mittig, etwas über der Mitte. canvas: auf einer Farbfläche – Zeilenbreite wie
   * im Textstatus, Höhe y (freeSpot), color null = passend zum Grund.
   */
  function textLayer(id, { text, color = null, size = 1, highlight = null, format = null, canvas = false, y = null } = {}) {
    return {
      id,
      kind: 'text',
      text: String(text ?? '').trim(),
      color: color == null ? (canvas ? null : WHITE) : opaque(color),
      x: 0.5,
      y: y ?? (canvas ? 0.5 : 0.45),
      scale: 1,
      rotation: 0,
      size: clamp(size, GEOMETRY.SIZE_MIN, GEOMETRY.SIZE_MAX),
      highlight: highlight ? { ...noHighlight(), ...highlight } : noHighlight(),
      ...(format || canvas ? { format: { ...(canvas ? CANVAS_FORMAT : PHOTO_FORMAT), ...format } } : {}),
      ...(canvas ? { canvas: true, wrap: 1 - (2 * CANVAS.PADDING) / CANVAS.PHONE_WIDTH } : {}),
    };
  }

  /** Emoji wie in der App: weiß gesetzt, bei 0,4 der Höhe. */
  const emojiLayer = (id, emoji) => ({ id, kind: 'emoji', text: String(emoji), color: WHITE, x: 0.5, y: 0.4, scale: 1, rotation: 0, size: 1, highlight: noHighlight() });

  const imageLayer = (id, kind, w, h, extra = {}) => ({ id, kind, text: '', color: WHITE, x: 0.5, y: 0.4, scale: 1, rotation: 0, size: 1, highlight: noHighlight(), w, h, ...extra });

  /** Sticker aus der eigenen Sammlung (ID vom Handy); w/h = Größe seines Bildes. */
  const stickerLayer = (id, sticker, w, h) => imageLayer(id, 'sticker', w, h, { sticker: String(sticker) });

  /** Weiteres Foto; image = fertiges Bild (verkleinert, runde Ecken). */
  const photoLayer = (id, image) => imageLayer(id, 'photo', image.width, image.height, { image, y: PHOTO.Y, scale: PHOTO.SCALE });

  // ------------------------------------------------------------------ Farbfläche und Karten

  /** Höhe für einen neuen Text: die Mitte, sonst die erste Stelle, an der noch keine Ebene sitzt (StoryCanvas.freeSpot). */
  const textSpot = (layers) => [0.5, 0.7, 0.3, 0.85, 0.15].find((y) => layers.every((l) => Math.abs(l.y - y) >= 0.12)) ?? 0.5;

  /**
   * Höhe für eine Ebene, die um half nach oben und unten reicht: die erste der wanted, an der nichts von taken ([[von, bis], …])
   * liegt, sonst die mit der kleinsten Überdeckung.
   */
  function freeSpot(taken, half, wanted) {
    const cover = (y) => taken.reduce((n, [a, b]) => n + Math.max(0, Math.min(b, y + half) - Math.max(a, y - half)), 0);
    let best = wanted[0];
    let least = Infinity;
    for (const y of wanted) {
      const c = cover(y);
      if (c < least) {
        least = c;
        best = y;
      }
    }
    return best;
  }

  /** Größe des Bilds einer Karte. */
  const cardSize = (square) => ({ w: CARD.WIDTH, h: square ? CARD.WIDTH : CARD.HEIGHT });
  /** Halbe Höhe einer Karte im Verhältnis zur Bildhöhe; aspect = Breite durch Höhe des Bilds. */
  const cardHalf = (scale, square, aspect) => (STYLE.STICKER_SIZE * scale * aspect) / 2 / (square ? 1 : CARD.WIDTH / CARD.HEIGHT);
  /** Höhe y so verschoben, dass eine Karte mit halber Höhe half ganz im Bild und über der Zeile darunter liegt. */
  const cardInside = (y, half) => (2 * half >= CARD.LOWEST ? CARD.LOWEST / 2 : clamp(y, half, CARD.LOWEST - half));

  /**
   * Höhe der Karte nach dem Wechsel auf square: ganz im Bild, und lag sie vorher frei, möglichst nicht auf anderen Ebenen (taken).
   * Wer sie bewusst auf etwas gelegt hat, findet sie dort wieder.
   */
  function cardReshaped(y, scale, square, aspect, taken) {
    const half = cardHalf(scale, square, aspect);
    const here = cardInside(y, half);
    const before = cardHalf(scale, !square, aspect);
    if (taken.some(([a, b]) => a < y + before && b > y - before)) return here;
    return freeSpot(taken, half, [here, ...[...CARD.SQUARE_SPOTS].sort((a, b) => Math.abs(a - here) - Math.abs(b - here))].map((v) => cardInside(v, half)));
  }

  /** Neue Karte (weather|music): allein auf leerer Farbfläche gleich 1:1 in der Mitte, sonst breit, wo Platz ist. */
  function cardLayer(id, kind, extra, { alone, aspect, taken }) {
    const half = cardHalf(CARD.SCALE, alone, aspect);
    const y = alone ? CARD.ALONE_Y : cardInside(freeSpot(taken, half, CARD.SPOTS), half);
    const { w, h } = cardSize(alone);
    return imageLayer(id, kind, w, h, { ...extra, square: alone, moved: null, y, scale: CARD.SCALE });
  }

  /**
   * Karte zwischen breit und 1:1 wechseln; Größe und Drehung bleiben. Im Format 1:1 rückt sie so weit, dass es ganz zu sehen ist –
   * wieder breit geht sie an ihre alte Stelle zurück, wenn sie seitdem niemand bewegt hat (moved = [alte, neue Höhe]).
   */
  function switchCard(layer, aspect, taken) {
    const square = !layer.square;
    const back = layer.moved && layer.moved[1] === layer.y ? layer.moved[0] : null;
    const y = back ?? cardReshaped(layer.y, layer.scale, square, aspect, taken);
    return { ...layer, ...cardSize(square), square, y, moved: back == null && y !== layer.y ? [layer.y, y] : null };
  }

  /** Musik im Entwurf (höchstens eine Karte). */
  const musicOf = (draft) => draft?.layers?.find((l) => l.kind === 'music') || null;

  /** Ist gezeichnet worden? Nur radiert heißt: nichts. */
  const drawn = (strokes) => (strokes || []).some((s) => (s.brush || 'pen') !== 'eraser' && s.points?.length);

  /**
   * Ist das alles nur ein schlichter Text, wie ihn ein Textstatus darstellen kann (StoryCanvas.plain)? Genau eine Textebene in der
   * Mitte – nicht verschoben, gedreht oder vergrößert, Größe automatisch –, in einer seiner drei Schriften ohne Schnitt, Effekt oder
   * eigene Farbe, auf einer seiner Farben, ohne Zeichnung und Musik. → {text, background, font} oder null.
   */
  function plain(draft) {
    const l = draft.layers.length === 1 ? draft.layers[0] : null;
    if (!l || l.kind !== 'text' || !l.canvas || draft.fill?.length !== 1 || !BACKGROUNDS.includes(draft.fill[0])) return null;
    const format = formatOf(l);
    const number = fontOf(format).plain;
    if (number == null || format.bold || format.italic || format.underline || format.strike || format.align !== 'center') return null;
    if (l.color != null || l.size !== 1 || l.scale !== 1 || l.rotation !== 0 || l.x !== 0.5 || l.y !== 0.5 || highlightOf(l).kind !== 'none') return null;
    if (drawn(draft.strokes)) return null;
    return { text: l.text, background: draft.fill[0], font: number };
  }

  /**
   * Bildunterschrift zu einem Bild aus layers (StoryCanvas.caption): alle Texte mit einem Link (findLinks = MeshLinks.findLinks) oder
   * einer Erwähnung, denn im Bild lässt sich beides nicht antippen. Die anderen Texte stehen schon im Bild. Leer = keine.
   */
  const caption = (layers, findLinks) => layers.filter((l) => l.kind === 'text' && (l.mentions?.length || findLinks(l.text).length)).map((l) => l.text).join('\n');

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
    if (h && h.kind !== 'none' && BASIC_KINDS.includes(h.kind)) {
      out.highlight = { kind: h.kind, ...(h.color != null ? { color: signed(opaque(h.color)) } : {}), alpha: round(snapAlpha(h.alpha ?? defaultAlpha(h.kind)), 2), weight: WEIGHT_ORDER.includes(h.weight) ? h.weight : 'medium' };
    }
    return out;
  }

  /** Ein Strich für „storyPost“ – vereinfacht, Punkte auf 4 Stellen; null ohne Punkte. */
  function strokeJson(s) {
    const points = simplify(s.points || []).map((p) => [round(clamp(p[0], 0, 1), 4), round(clamp(p[1], 0, 1), 4)]);
    if (!points.length) return null;
    if ((s.brush || 'pen') !== 'pen') return null;
    return { color: signed(opaque(s.color ?? COLORS[2])), width: round(clamp(s.width || STYLE.STROKE_WIDTH, LIMITS.STROKE_MIN, LIMITS.STROKE_MAX), 4), points };
  }

  /**
   * Felder für „storyPost“ (Stufe 40): {overlays, strokes} – leer ({}), wenn es nichts gibt; so geht ein Status ohne Ebenen
   * genau wie bisher hinaus. Nur für Videos an ein Handy unter Stufe 68 – dort bietet der Editor auch nur an, was hier steht.
   */
  function toRequest(layers, strokes) {
    const overlays = (layers || []).map(layerJson).filter(Boolean).slice(0, LIMITS.LAYERS);
    const lines = (strokes || []).map(strokeJson).filter(Boolean).slice(0, LIMITS.STROKES);
    if (!overlays.length && !lines.length) return {};
    return { overlays, strokes: lines };
  }

  /** Gibt es etwas einzubrennen? */
  const hasContent = (draft) => !!draft && ((draft.layers?.length || 0) > 0 || drawn(draft.strokes));

  // ------------------------------------------------------------------ Rückgängig

  /**
   * Verlauf zum Rückgängigmachen: push() merkt vor jeder Änderung Ebenen, Striche und Hintergrund als Kopie, undo() liefert den
   * vorigen Stand bzw. null. Höchstens max Schritte.
   */
  function history(max = 60) {
    const past = [];
    const copy = (d) => ({ ...(d.fill ? { fill: d.fill } : {}), layers: (d.layers || []).map((l) => ({ ...l, highlight: l.highlight ? { ...l.highlight } : l.highlight })), strokes: (d.strokes || []).map((s) => ({ ...s, points: s.points.slice() })) });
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
    PALETTE,
    FONTS,
    FONT_ORDER,
    ALIGNS,
    PHOTO_FORMAT,
    CANVAS_FORMAT,
    BRUSH_KINDS,
    STROKE_RANGE,
    CANVAS,
    BACKGROUNDS,
    FILLS,
    PHOTO,
    CARD,
    CARDS,
    IMAGES,
    MUSIC_DEFAULT_MS,
    HIGHLIGHT,
    KINDS,
    BASIC_KINDS,
    WEIGHT_ORDER,
    GEOMETRY,
    LIMITS,
    unsigned,
    signed,
    opaque,
    css,
    luminance,
    customColor,
    averageColor,
    textColorOn,
    noHighlight,
    defaultAlpha,
    withKind,
    weighted,
    effectColor,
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
    formatOf,
    fontOf,
    withFont,
    fontCss,
    graphemes,
    tokens,
    wrapLines,
    layoutText,
    layoutLayer,
    autoSize,
    fit,
    shown,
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
    overTrash,
    sliderSize,
    sliderFraction,
    textLayer,
    emojiLayer,
    stickerLayer,
    photoLayer,
    textSpot,
    freeSpot,
    cardSize,
    cardHalf,
    cardInside,
    cardReshaped,
    cardLayer,
    switchCard,
    musicOf,
    drawn,
    plain,
    caption,
    simplify,
    cut,
    layerJson,
    strokeJson,
    toRequest,
    hasContent,
    history,
  });
});
