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
  assert.ok(C.API_LEVEL >= 40);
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
  // Die Deckkraft springt auf den Standard der neuen Art, Farbe und Stärke bleiben; dieselbe Art noch einmal ändert nichts.
  const outline = L.withKind({ ...none, color: 0xffe53935, weight: 'thick', alpha: 0.4 }, 'outline');
  assert.deepEqual(outline, { kind: 'outline', color: 0xffe53935, alpha: 1, weight: 'thick' });
  assert.equal(L.withKind({ ...outline, alpha: 0.35 }, 'outline').alpha, 0.35);
  assert.deepEqual([L.withKind(outline, 'box').alpha, L.withKind(outline, 'neon').alpha], [0.6, 1]);
  assert.deepEqual(L.KINDS.filter((kind) => L.weighted({ kind })), ['outline', 'neon', 'shadow'], 'nur der Kasten hat keine Stärke');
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
  assert.ok(L.hasContent({ layers: [], strokes: [{ points: [[0, 0]] }] }));
  assert.ok(!L.hasContent({ layers: [], strokes: [{ brush: 'eraser', points: [[0, 0]] }] }), 'nur radiert heißt: nichts gezeichnet');
  assert.ok(!L.hasContent({ layers: [], strokes: [] }));
  assert.ok(!L.hasContent(null));
});

// ---------------------------------------------------------------- Farbflächen, Schriften, Effekte, Karten (wie StoryCanvasTest.kt)

const blue = L.FILLS[0];
const typed = (extra = {}) => ({ ...L.textLayer(1, { text: 'Hallo', canvas: true }), ...extra });
const plain = (layers, { strokes = [], fill = blue } = {}) => L.plain({ layers, strokes, fill });

test('schlichter Text auf einer Farbe bleibt ein Textstatus', () => {
  assert.deepEqual(plain([typed()]), { text: 'Hallo', background: 0xff0078d4, font: 0 });
  assert.deepEqual(['classic', 'serif', 'hand'].map((font) => plain([typed({ format: L.withFont(L.CANVAS_FORMAT, font, false) })]).font), [0, 1, 2]);
  for (const c of L.BACKGROUNDS) assert.equal(plain([typed()], { fill: [c] }).background, c);
  assert.ok(plain([typed()], { strokes: [{ brush: 'eraser', width: 0.01, points: [[0, 0]] }] }), 'nur radiert heißt: nichts gezeichnet');
});

test('alles, was WhatsApp nicht darstellt, wird zum Bild', () => {
  const pen = { color: 0, width: 0.01, brush: 'pen', points: [[0, 0]] };
  const cut = (c) => ({ format: { ...L.CANVAS_FORMAT, ...c } });
  const cases = {
    leer: [[]],
    'zwei Texte': [[typed(), typed({ id: 2 })]],
    Emoji: [[L.emojiLayer(1, '😀')]],
    Sticker: [[L.stickerLayer(1, 'ab', 10, 10)]],
    Verlauf: [[typed()], { fill: L.FILLS.find((f) => f.length > 1) }],
    Weiß: [[typed()], { fill: [0xffffffff] }],
    Zeichnung: [[typed()], { strokes: [pen] }],
    Musik: [[typed(), { id: 2, kind: 'music', y: 0.7 }]],
    Größe: [[typed({ size: 1.2 })]],
    vergrößert: [[typed({ scale: 1.2 })]],
    gedreht: [[typed({ rotation: 10 })]],
    verschoben: [[typed({ y: 0.3 })]],
    Farbe: [[typed({ color: 0xfffdd835 })]],
    Effekt: [[typed({ highlight: L.withKind(null, 'outline') })]],
    fett: [[typed(cut({ bold: true }))]],
    linksbündig: [[typed(cut({ align: 'left' }))]],
    'eigene Schrift': [[typed(cut({ font: 'comic' }))]],
    'Text auf einem Foto': [[L.textLayer(1, { text: 'x' })]],
  };
  for (const [name, args] of Object.entries(cases)) assert.equal(plain(...args), null, name);
});

test('unter dem Bild stehen nur Texte mit Link oder Erwähnung', () => {
  const find = (text) => text.match(/https:\S+/g) || [];
  assert.equal(L.caption([typed()], find), '');
  assert.equal(L.caption([typed(), typed({ text: 'Schau https://3dns.eu an' }), typed({ text: 'Hey @Anna', mentions: [{ id: 'abc', start: 4, length: 5 }] })], find), 'Schau https://3dns.eu an\nHey @Anna');
});

test('neuer Text und neue Karten landen an einer freien Stelle', () => {
  assert.equal(L.textSpot([]), 0.5);
  assert.equal(L.textSpot([typed()]), 0.7);
  assert.equal(L.textSpot([typed({ y: 0.7 })]), 0.5);
  assert.equal(L.textSpot([0.5, 0.7, 0.3, 0.85, 0.15].map((y) => typed({ y }))), 0.5);

  const { SCALE, SPOTS } = L.CARD;
  const wide = L.cardHalf(SCALE, false, L.CANVAS.ASPECT);
  const square = L.cardHalf(SCALE, true, L.CANVAS.ASPECT);
  assert.ok(Math.abs(square / 4 - wide) < 1e-9);
  assert.equal(L.freeSpot([], wide, SPOTS), SPOTS[0]);
  assert.equal(L.freeSpot([[0.6, 0.72]], wide, SPOTS), 0.82);
  assert.equal(L.freeSpot([[0.2, 1]], wide, SPOTS), 0.18, 'alles belegt: dort, wo am wenigsten verdeckt wird');
  assert.ok(L.cardInside(0.82, square) + square <= 0.9001, 'das große Cover rückt ganz ins Bild');
  assert.equal(L.cardInside(0.05, square), square);
  assert.equal(L.cardInside(0.9, 0.6), 0.45, 'ein übergroßes sitzt mittig');
});

test('Karte zwischen breit und 1:1: verdeckt möglichst nichts und findet zurück', () => {
  const half = L.cardHalf(L.CARD.SCALE, true, L.CANVAS.ASPECT);
  const at = (y, ...taken) => L.cardReshaped(y, L.CARD.SCALE, true, L.CANVAS.ASPECT, taken);
  assert.equal(at(0.5), 0.5);
  assert.equal(at(0.82), L.cardInside(0.82, half));
  const above = at(0.72, [0.47, 0.53]);
  assert.ok(above + half <= 0.47 && above - half >= 0, String(above));
  assert.equal(at(0.72, [0.7, 0.75]), L.cardInside(0.72, half), 'schon vorher auf etwas gelegt: Absicht');

  const place = { alone: false, aspect: L.CANVAS.ASPECT, taken: [] };
  const wide = L.cardLayer(3, 'music', { music: {} }, place);
  assert.deepEqual([wide.w, wide.h, wide.square, wide.y], [960, 240, false, 0.72]);
  const big = L.switchCard(wide, L.CANVAS.ASPECT, []);
  assert.deepEqual([big.w, big.h, big.square], [960, 960, true]);
  assert.equal(L.switchCard(big, L.CANVAS.ASPECT, []).y, 0.72, 'unbewegt: zurück an die alte Stelle');
  assert.equal(L.switchCard({ ...big, y: 0.4 }, L.CANVAS.ASPECT, []).y, 0.4, 'bewegt: bleibt');
  const alone = L.cardLayer(4, 'weather', { weather: {} }, { ...place, alone: true });
  assert.deepEqual([alone.square, alone.y, alone.scale], [true, 0.45, 1.9], 'allein auf leerer Fläche gleich groß');
  assert.equal(L.musicOf({ layers: [alone, wide] }), wide);
  assert.equal(L.musicOf({ layers: [alone] }), null);
});

test('Text auf einer Farbfläche: Größe nach Länge, zu langer wird kleiner, lesbare Farbe', () => {
  assert.equal(L.fit(1000, (k) => 900 * k), 1);
  const k = L.fit(1000, (x) => 2000 * x);
  assert.ok(k >= 0.49 && k <= 0.5005, String(k));
  assert.equal(L.fit(1000, (x) => 90000 * x), 0.3);

  assert.ok(Math.abs(L.fontPx(L.shown(typed(), blue, mono), 1080) - (38 / 400) * 1080) < 1e-9, 'kurz: 38 dp auf 400 dp Breite wie ein Textstatus');
  const long = typed({ text: 'wort '.repeat(140).trim() });
  const tall = (l) => L.layoutLayer(l, L.CANVAS.WIDTH, mono).height;
  assert.ok(tall({ ...long, size: 2 * L.autoSize(long.text) }) > 1536, 'vergrößert zu hoch');
  assert.ok(tall(L.shown({ ...long, size: 2 }, blue, mono)) <= 1536, 'passt danach in 80 % der Höhe');
  const photo = L.textLayer(2, { text: 'x' });
  assert.equal(L.shown(photo, null, mono), photo, 'auf Fotos bleibt alles, wie es ist');

  assert.equal(L.averageColor([0xff010101, 0xffffffff]), 0xff808080);
  assert.equal(L.textColorOn(0xffffffff), 0xff1c1c1c);
  for (const fill of L.FILLS) {
    const [a, b] = [L.luminance(L.averageColor(fill)), L.luminance(L.shown(typed(), fill, mono).color)];
    assert.ok((Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05) >= 2, JSON.stringify(fill));
  }
});

test('gesetzter Text: Ausrichtung am Block, Formatierung in Teilen, Maße der Schrift', () => {
  const format = (c) => ({ ...L.CANVAS_FORMAT, ...c });
  const lay = (text, c = {}, parse = null) => L.layoutLayer(typed({ text, format: format(c) }), 1000, mono, parse);
  const lefts = (l) => l.lines.map((x) => Math.round(x.left));
  // Kein Umbruch: Der Block ist so breit wie die längste Zeile und steht mittig in der Zeilenbreite (840).
  const px = lay('aa').px;
  const w = (n) => mono('a'.repeat(n), px);
  assert.deepEqual(lefts(lay('aaaa\naa', { align: 'left' })), [Math.round((840 - w(4)) / 2), Math.round((840 - w(4)) / 2)]);
  assert.deepEqual(lay('aaaa\naa', { align: 'right' }).lines.map((x) => Math.round(x.right)), [Math.round((840 + w(4)) / 2), Math.round((840 + w(4)) / 2)]);
  // Mit Umbruch nimmt er die ganze Zeilenbreite ein.
  const wrapped = lay('aaaa '.repeat(12).trim(), { align: 'left' });
  assert.ok(wrapped.lines.length > 1);
  assert.deepEqual([...new Set(lefts(wrapped))], [0]);

  const parse = require('../src/renderer/textformat').parse;
  const rich = lay('Hallo *Welt*', {}, parse);
  assert.equal(rich.lines[0].text, 'Hallo Welt');
  assert.deepEqual(rich.lines[0].parts.map((p) => [p.text, p.style]), [['Hallo ', null], ['Welt', { bold: true }]]);
  assert.equal(lay('Hallo *Welt*').lines[0].text, 'Hallo *Welt*', 'ohne parse, wie getippt');

  const pixel = lay('a', { font: 'pixel' });
  assert.equal(pixel.fontPx, 75, 'Effekte rechnen mit der eingestellten Größe');
  assert.ok(Math.abs(pixel.px - 46.5) < 1e-9, 'gesetzt wird mit dem Faktor der Schrift');
  assert.match(L.fontCss(format({}), 20), /^500 20px "MeshUp Roboto"/, 'Grundschrift halbfett');
  assert.match(L.fontCss(format({ font: 'poster' }), 20), /^400 20px "MeshUp Poster"/);
  assert.match(L.fontCss(format({ font: 'serif', bold: true, italic: true }), 20), /^italic 700 20px "MeshUp Serif"/);
  assert.ok(L.withFont(L.withFont(L.PHOTO_FORMAT, 'poster', true), 'classic', true).bold, 'auf Fotos ist nur die Grundschrift von sich aus fett');
  assert.ok(!L.withFont(L.PHOTO_FORMAT, 'poster', true).bold);
  assert.deepEqual(L.FONT_ORDER.map((f) => L.FONTS[f].plain).filter((n) => n != null), [0, 1, 2]);
});

test('eigene Farbe von Weiß über die reine Farbe bis Schwarz, Palette ohne Doppelte', () => {
  assert.equal(L.customColor(0, 0.5), 0xffff0000);
  assert.equal(L.customColor(1 / 3, 0.5), 0xff00ff00);
  assert.equal(L.customColor(2 / 3, 0.5), 0xff0000ff);
  assert.equal(L.customColor(1, 0.5), 0xffff0000);
  assert.equal(L.customColor(0.4, 0), 0xffffffff);
  assert.equal(L.customColor(0.4, 1), 0xff000000);
  assert.deepEqual(L.PALETTE.slice(0, L.COLORS.length), L.COLORS);
  assert.equal(new Set(L.PALETTE).size, L.PALETTE.length);
  assert.equal(new Set(L.FILLS.map(String)).size, L.FILLS.length);
});

test('Neon leuchtet in der Farbe der Schrift, um farblose in Pink; Ränder reichen für jeden Effekt', () => {
  assert.equal(L.effectColor('neon', 0xff1e88e5), 0xff1e88e5);
  assert.equal(L.effectColor('neon', 0xffffffff), 0xffff2d95);
  assert.equal(L.effectColor('shadow', 0xffffffff), 0xff000000, 'die übrigen im Kontrast');
  assert.equal(L.highlightColor({ kind: 'neon', color: 0xff43a047 }, 0xffffffff), 0xff43a047);
  const margin = (kind, weight) => L.marginPx({ kind, weight }, 100);
  assert.deepEqual([margin('neon', 'thick'), margin('shadow', 'thin'), margin('outline', 'medium'), margin('none')], [76, 6, 8, 0]);
});

test('Papierkorb unten in der Mitte; Handys unter Stufe 68 bekommen nur, was sie einbrennen können', () => {
  assert.ok(L.overTrash({ x: 0.5, y: 0.9 }));
  assert.ok(!L.overTrash({ x: 0.8, y: 0.9 }) && !L.overTrash({ x: 0.5, y: 0.8 }));
  const pts = [[0.1, 0.1], [0.2, 0.2]];
  const r = L.toRequest([typed({ color: 0xffffffff, highlight: L.withKind(null, 'neon') })], [{ color: 0xffe53935, width: 0.01, brush: 'neon', points: pts }, { color: 0xffe53935, width: 0.01, brush: 'pen', points: pts }]);
  assert.equal(r.overlays[0].highlight, undefined);
  assert.equal(r.strokes.length, 1);
});
