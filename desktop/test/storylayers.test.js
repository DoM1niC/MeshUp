'use strict';

// Status-Editor am Computer (Stufe 40): Maße, Zeilen, Hervorhebung, Geometrie und Anfrage wie im Editor der App
// (StoryOverlays.kt, StoryHighlight.kt, StoryLayers.kt) und wie DesktopStoryOverlays.kt sie liest. Die Seite des Handys prüft
// app/src/test/…/desktop/DesktopLevel40Test.kt (auch, dass die Zahlen hier dieselben sind).
const test = require('node:test');
const assert = require('node:assert/strict');
const L = require('../src/renderer/storylayers');
const C = require('../src/renderer/phonecompat');

/** Feste Breite je Zeichen (10 px bei Schrift 20) – genug, um Umbrüche zu prüfen. */
const mono = (s, px = 20) => L.graphemes(s).length * px * 0.5;

test('Stufe 40: Status-Editor erst ab dieser Stufe des Handys', () => {
  assert.equal(C.API_LEVEL, 40);
  assert.equal(C.FEATURE_LEVEL.storyEditor, 40);
  assert.ok(!C.supports(39, 'storyEditor'), 'ältere Handys überlesen overlays – Werkzeuge gesperrt');
  assert.ok(C.supports(40, 'storyEditor'));
  assert.equal(C.requiredLevel('storyPost'), 2, '„storyPost“ selbst bleibt Stufe 2 – nur Felder kommen dazu');
});

test('Maße relativ zur Bildbreite wie StoryOverlayStyle', () => {
  assert.equal(L.fontPx({ kind: 'text', size: 1 }, 1000), 75);
  assert.equal(L.fontPx({ kind: 'text', size: 2 }, 1000), 150);
  assert.equal(L.fontPx({ kind: 'emoji', size: 3 }, 1000), 160, 'Emojis ohne Regler');
  assert.equal(L.wrapPx(1000), 860);
  assert.equal(L.wrapPx(1081), 929, 'abgerundet wie (TEXT_WIDTH * width).toInt()');
  assert.equal(L.wrapPx(0), 1);
  assert.deepEqual(L.stickerSize(1000, 512, 256), { w: 400, h: 200 });
  assert.deepEqual(L.stickerSize(1000, 100, 400), { w: 100, h: 400 });
  assert.equal(L.COLORS.length, 9);
  assert.equal(L.COLORS[2], 0xffe53935, 'Pinsel beginnt in Rot wie in der App');
  assert.ok(Math.abs(L.STYLE.LINE_HEIGHT - 1.1719) < 1e-3, 'Zeilenhöhe von Roboto');
  assert.match(L.font(30), /^700 30px "MeshUp Roboto"/);
});

test('Zeilen wie StaticLayout: greedy, Leerraum hängt über, lange Wörter zeichenweise', () => {
  const wrap = 100; // 10 Zeichen bei Schrift 20
  assert.deepEqual(L.wrapLines('Hallo Welt wie geht es', wrap, mono).map((l) => l.text), ['Hallo Welt', 'wie geht', 'es']);
  assert.deepEqual(L.wrapLines('Hallo Welt wie geht es', wrap, mono).map((l) => l.width), [100, 80, 20], 'ohne Leerzeichen am Ende');
  assert.deepEqual(L.wrapLines('Donaudampfschifffahrt', wrap, mono).map((l) => l.text), ['Donaudampf', 'schifffahr', 't']);
  assert.deepEqual(L.wrapLines('a\n\nb', wrap, mono).map((l) => l.text), ['a', '', 'b'], 'Absätze bleiben, auch leere');
  assert.deepEqual(L.wrapLines('ein Fahrrad-Schloss', wrap, mono).map((l) => l.text), ['ein', 'Fahrrad-', 'Schloss'], 'nach dem Bindestrich');
  assert.deepEqual(L.wrapLines('👍🏽👍🏽👍🏽', 20, mono).map((l) => l.text), ['👍🏽👍🏽', '👍🏽'], 'Emojis mit Hautfarbe bleiben ganz');
  assert.deepEqual(L.tokens('Hi 😀 du'), ['Hi ', '😀 ', 'du']);
  assert.deepEqual(L.tokens('日本語'), ['日', '本', '語']);
});

test('Gesetzter Text: Zeilen mittig in der vollen Zeilenbreite, Grundlinie und Höhe wie Roboto', () => {
  const lay = L.layoutText('Hallo Welt wie', 20, 100, mono);
  assert.equal(lay.lines.length, 2);
  assert.equal(lay.width, 100);
  assert.equal(lay.lines[1].left, 35, 'mittig: (100 − 30) / 2');
  assert.equal(lay.lines[1].right, 65);
  assert.ok(Math.abs(lay.lines[0].baseline - 20 * L.STYLE.ASCENT) < 1e-9);
  assert.ok(Math.abs(lay.lines[1].baseline - (20 * L.STYLE.LINE_HEIGHT + 20 * L.STYLE.ASCENT)) < 1e-9);
  assert.ok(Math.abs(lay.height - 2 * 20 * L.STYLE.LINE_HEIGHT) < 1e-9);
  // Größe der Ebene für den Treffer-Test: breiteste Zeile samt Rand der Hervorhebung.
  const text = L.textLayer(1, { text: 'Hallo', size: 1 });
  const measure = (s, px) => mono(s, px);
  const plain = L.layerSize(text, 400, measure);
  assert.deepEqual(plain, { w: 5 * 30 * 0.5, h: 30 * L.STYLE.LINE_HEIGHT });
  const boxed = L.layerSize({ ...text, highlight: { kind: 'box', alpha: 0.6, weight: 'medium', color: null } }, 400, measure);
  const m = L.marginPx({ kind: 'box' }, 30);
  assert.equal(boxed.w, plain.w + 2 * m);
  assert.deepEqual(L.layerSize(L.stickerLayer(2, 'ab', 512, 512), 400, measure), { w: 160, h: 160 });
});

test('Hervorhebung wie StoryHighlight: Umschalten, Farben im Kontrast, Deckkraft, Maße', () => {
  const none = L.noHighlight();
  assert.equal(none.kind, 'none');
  const outline = L.nextHighlight(none);
  assert.deepEqual([outline.kind, outline.alpha], ['outline', 1]);
  const box = L.nextHighlight(outline);
  assert.deepEqual([box.kind, box.alpha], ['box', 0.6]);
  assert.equal(L.nextHighlight(box).kind, 'none');
  assert.deepEqual(['thin', 'medium', 'thick'].map(L.nextWeight), ['medium', 'thick', 'thin']);
  assert.equal(L.autoColor(0xffffffff), 0xff000000, 'Schwarz um helle Schrift');
  assert.equal(L.autoColor(0xff000000), 0xffffffff, 'Weiß um dunkle');
  assert.equal(L.autoColor(0xfffdd835), 0xff000000, 'Gelb ist hell');
  assert.equal(L.autoColor(0xff1e88e5), 0xff000000, 'Blau gilt wie in der App als hell genug für Schwarz');
  assert.equal(L.autoColor(0xff8e24aa), 0xffffffff, 'Lila ist dunkel');
  assert.equal(L.highlightColor({ kind: 'box', color: 0x00ff0000 }, 0xffffffff), 0xffff0000, 'deckend');
  assert.equal(L.snapAlpha(0.62), 0.6);
  assert.equal(L.snapAlpha(0.01), 0.1);
  assert.equal(L.snapAlpha(1.4), 1);
  assert.equal(L.percent(0.35), 35);
  assert.equal(L.strokePx({ weight: 'thick' }, 100), 22);
  assert.equal(L.marginPx({ kind: 'outline', weight: 'medium' }, 100), 8, 'halber Strich aufgerundet + 1');
  assert.equal(L.marginPx({ kind: 'box' }, 100), 29);
  assert.equal(L.marginPx({ kind: 'none' }, 100), 0);
  const near = (r) => Object.fromEntries(Object.entries(r).map(([k, v]) => [k, Math.round(v * 1e6) / 1e6]));
  assert.deepEqual(L.boxes([{ left: 10, right: 60, baseline: 100 }, { left: 30, right: 30, baseline: 200 }], 10).map(near), [{ left: 7.2, top: 90.8, right: 62.8, bottom: 103.2 }]);
  assert.equal(L.boxRadius(50), 11);
  assert.ok(L.shadow(L.textLayer(1, { text: 'a' })), 'Text ohne Hervorhebung mit Schatten');
  assert.ok(!L.shadow(L.textLayer(1, { text: 'a', highlight: { kind: 'box' } })));
  assert.ok(!L.shadow(L.emojiLayer(2, '😀')), 'Emojis ohne Schatten');
  assert.equal(L.highlightOf({ kind: 'emoji', highlight: { kind: 'box' } }).kind, 'none');
});

test('Farben: ARGB mit Vorzeichen wie Kotlin-Int, CSS', () => {
  assert.equal(L.signed(0xffffffff), -1);
  assert.equal(L.signed(0xffe53935), 0xffe53935 | 0);
  assert.equal(L.unsigned(-1), 0xffffffff);
  assert.equal(L.opaque(0x00123456), 0xff123456);
  assert.equal(L.css(0xffe53935), 'rgb(229, 57, 53)');
  assert.equal(L.css(0x66000000), 'rgba(0, 0, 0, 0.4)');
});

test('Geometrie wie StoryLayers: Treffer gedreht, Einrasten, Regler', () => {
  const frame = { left: 100, top: 50, width: 400, height: 800 };
  const layer = { ...L.textLayer(1, { text: 'x' }), x: 0.5, y: 0.5, rotation: 90, scale: 2 };
  const size = { w: 100, h: 20 };
  // Um 90° gedreht und doppelt so groß: 40 breit, 200 hoch um (300, 450).
  assert.ok(L.hits(layer, size, frame, { x: 300, y: 540 }, 10));
  assert.ok(!L.hits(layer, size, frame, { x: 380, y: 450 }, 10));
  assert.ok(L.hits({ ...layer, scale: 0.1 }, size, frame, { x: 315, y: 450 }, 48), 'kleine Ebenen mindestens minTouch');
  const top = { ...layer, id: 2, rotation: 0 };
  assert.equal(L.hitTest([layer, top], new Map([[1, size], [2, size]]), frame, { x: 300, y: 450 }, 10).id, 2, 'oberste zuerst');
  assert.equal(L.hitTest([layer], new Map(), frame, { x: 300, y: 450 }, 10), null, 'ohne Größe kein Treffer');
  const s = L.snap({ ...layer, x: 0.505, y: 0.6, rotation: 93 }, frame, 8);
  assert.deepEqual([s.centerX, s.centerY, s.angle, s.layer.x, s.layer.y, s.layer.rotation], [true, false, true, 0.5, 0.6, 90]);
  assert.equal(L.snap({ ...layer, rotation: -2 }, frame, 8).layer.rotation, 0);
  assert.deepEqual(L.moved(layer, frame, 400, -1000), { ...layer, x: 1, y: 0 }, 'die Mitte bleibt im Bild');
  assert.equal(L.clampScale(100), 6);
  assert.equal(L.clampScale(0.01), 0.3);
  assert.equal(L.normAngle(270), -90);
  assert.equal(L.normAngle(-540), 180);
  assert.equal(Math.round(L.angleOf({ x: 0, y: 0 }, { x: 0, y: 10 })), 90, 'im Uhrzeigersinn, y nach unten');
  assert.equal(L.sliderSize(0), 0.5);
  assert.equal(L.sliderSize(1), 3);
  assert.ok(Math.abs(L.sliderSize(L.sliderFraction(1.7)) - 1.7) < 1e-9);
  assert.equal(L.sliderFraction(0.2), 0);
});

test('Anfrage für „storyPost“: Felder wie DesktopStoryOverlays.kt sie liest', () => {
  assert.deepEqual(L.toRequest([], []), {}, 'ohne Ebenen wie bisher – keine Felder');
  assert.deepEqual(L.toRequest([L.textLayer(1, { text: '   ' })], [{ color: 0xffe53935, width: 0.012, points: [] }]), {});
  const text = { ...L.textLayer(1, { text: '  Hallo  ', color: 0xff1e88e5, size: 1.73456 }), x: 0.123456789, y: 1.4, scale: 9, rotation: 400.123 };
  const boxed = { ...L.textLayer(2, { text: 'Box', highlight: { kind: 'box', color: 0xffffffff, alpha: 0.62, weight: 'thick' } }) };
  const outline = { ...L.textLayer(3, { text: 'Rand', highlight: { kind: 'outline' } }) };
  const r = L.toRequest([text, boxed, outline, L.emojiLayer(4, '😀'), L.stickerLayer(5, 'ab'.repeat(32), 512, 512)], [{ color: 0xff43a047, width: 0.012, points: [[0.1, 0.1], [0.2, 0.2], [0.3, 0.3], [0.3, 0.6]] }]);
  assert.deepEqual(r.overlays[0], { kind: 'text', x: 0.12346, y: 1, scale: 6, rotation: 40.12, text: 'Hallo', color: 0xff1e88e5 | 0, size: 1.7346 });
  assert.deepEqual(r.overlays[1].highlight, { kind: 'box', color: -1, alpha: 0.6, weight: 'thick' });
  assert.deepEqual(r.overlays[2].highlight, { kind: 'outline', alpha: 1, weight: 'medium' }, 'ohne Farbe: automatisch am Handy');
  assert.deepEqual(r.overlays[3], { kind: 'emoji', x: 0.5, y: 0.4, scale: 1, rotation: 0, text: '😀' });
  assert.deepEqual(r.overlays[4], { kind: 'sticker', x: 0.5, y: 0.4, scale: 1, rotation: 0, sticker: 'ab'.repeat(32) });
  assert.deepEqual(r.strokes, [{ color: 0xff43a047 | 0, width: 0.012, points: [[0.1, 0.1], [0.3, 0.3], [0.3, 0.6]] }], 'gerade Stücke zusammengefasst');
  // JSON wie es übers Netz geht – nur Zahlen, Texte und Listen.
  assert.deepEqual(JSON.parse(JSON.stringify(r)), r);
});

test('Grenzen: 40 Ebenen, Text bis 700 Zeichen (ohne halbe Emojis), 200 Striche, 2000 Punkte', () => {
  const many = Array.from({ length: 50 }, (_, i) => L.emojiLayer(i + 1, '😀'));
  assert.equal(L.toRequest(many, []).overlays.length, 40);
  const long = `${'a'.repeat(699)}👍🏽bbb`;
  assert.equal(L.toRequest([L.textLayer(1, { text: long })], []).overlays[0].text, 'a'.repeat(699));
  assert.equal(L.cut('abc', 2), 'ab');
  const strokes = Array.from({ length: 230 }, () => ({ color: 0xffe53935, width: 0.012, points: [[0.5, 0.5]] }));
  assert.equal(L.toRequest([], strokes).strokes.length, 200);
  // Zickzack ohne gerade Stücke: nur Ausdünnen hilft.
  const zigzag = Array.from({ length: 5000 }, (_, i) => [i / 5000, i % 2 ? 0.2 : 0.8]);
  const pts = L.toRequest([], [{ color: 0xffe53935, width: 0.012, points: zigzag }]).strokes[0].points;
  assert.equal(pts.length, 2000);
  assert.deepEqual(pts[0], [0, 0.8], 'Anfang bleibt');
  assert.deepEqual(pts.at(-1), [0.9998, 0.2], 'Ende bleibt');
  assert.equal(L.toRequest([], [{ color: 1, width: 5, points: [[0.2, 0.2]] }]).strokes[0].width, 0.1);
  assert.equal(L.toRequest([], [{ color: 1, width: 0.0001, points: [[0.2, 0.2]] }]).strokes[0].width, 0.002);
  assert.deepEqual(L.simplify([[0, 0], [NaN, 1], [1, 1]]), [[0, 0], [1, 1]], 'ungültige Punkte fallen weg');
});

test('Rückgängig: Kopien vor jeder Änderung, höchstens max Schritte', () => {
  const h = L.history(2);
  const draft = { layers: [L.textLayer(1, { text: 'a' })], strokes: [{ color: 1, width: 0.012, points: [[0, 0]] }] };
  h.push(draft);
  draft.layers[0].text = 'b';
  draft.strokes[0].points.push([1, 1]);
  h.push(draft);
  h.push({ layers: [], strokes: [] });
  assert.equal(h.size, 2);
  assert.deepEqual(h.undo(), { layers: [], strokes: [] });
  const before = h.undo();
  assert.equal(before.layers[0].text, 'b');
  assert.equal(before.strokes[0].points.length, 2);
  assert.equal(h.undo(), null);
  assert.ok(L.hasContent({ layers: [], strokes: [{}] }));
  assert.ok(!L.hasContent({ layers: [], strokes: [] }));
  assert.ok(!L.hasContent(null));
});
