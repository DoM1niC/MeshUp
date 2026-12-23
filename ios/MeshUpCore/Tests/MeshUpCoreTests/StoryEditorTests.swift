import CoreGraphics
import XCTest
@testable import MeshUpCore

/// Status-Editor ohne Oberfläche: Hervorhebung (StoryHighlightTest.kt), Ebenen (StoryLayersTest.kt), Collage (CollageTest.kt),
/// Leuchtdichte (StoryContrastTest.kt), Filter der Statusliste und die Anzeige von Erwähnungen (mention_cases.json, „display“).
final class StoryEditorTests: XCTestCase {
    private let black: UInt32 = 0xFF00_0000
    private let white: UInt32 = 0xFFFF_FFFF
    private let outline = TextHighlight(kind: .outline)
    private let box = TextHighlight(kind: .box, alpha: StoryHighlight.boxAlpha)

    // ---------------------------------------------------------------- Hervorhebung

    func testLayersWithoutHighlightAsBefore() {
        let o = StoryOverlay(id: 1, text: "Hallo", color: white, emoji: false)
        XCTAssertEqual(o.highlight.kind, .none)
        XCTAssertNil(o.highlight.color)
        XCTAssertTrue(StoryHighlight.shadow(emoji: false, kind: o.highlight.kind))
        XCTAssertEqual(StoryHighlight.marginPx(o.highlight, fontPx: 80), 0)
        // Emojis bekommen keine Hervorhebung und keinen Schatten, mit Hervorhebung auch Text keinen.
        let emoji = StoryOverlay(id: 1, text: "😀", color: white, emoji: true, highlight: box)
        XCTAssertEqual(StoryHighlight.of(emoji).kind, .none)
        XCTAssertFalse(StoryHighlight.shadow(emoji: true, kind: .none))
        XCTAssertEqual(StoryHighlight.of(StoryOverlay(id: 2, text: "Hallo", color: white, emoji: false, highlight: box)), box)
        XCTAssertFalse(StoryHighlight.shadow(emoji: false, kind: .outline))
        XCTAssertFalse(StoryHighlight.shadow(emoji: false, kind: .box))
        // Sticker sind keine Textebene.
        XCTAssertFalse(StoryOverlay(id: 3, text: "", color: white, emoji: false, sticker: "ab").isText)
    }

    func testDefaultColorContrastsTheText() {
        XCTAssertEqual(StoryHighlight.autoColor(white), black)
        XCTAssertEqual(StoryHighlight.autoColor(black), white)
        XCTAssertEqual(StoryHighlight.autoColor(0xFFFD_D835), black) // Gelb
        XCTAssertEqual(StoryHighlight.autoColor(0xFFFB_8C00), black) // Orange
        XCTAssertEqual(StoryHighlight.autoColor(0xFF8E_24AA), white) // Lila
        for c in StoryOverlayStyle.colors {
            let auto = StoryHighlight.autoColor(c)
            let other = auto == black ? white : black
            XCTAssertGreaterThanOrEqual(contrast(c, auto), contrast(c, other), String(format: "%08X", c))
            XCTAssertTrue(StoryOverlayStyle.colors.contains(auto))
        }
        // Umschlag genau dort, wo Schwarz und Weiß gleich viel Kontrast haben.
        let l = StoryHighlight.contrastSwitch
        XCTAssertEqual((l + 0.05) / 0.05, 1.05 / (l + 0.05), accuracy: 1e-9)
        XCTAssertEqual(l, 0.179, accuracy: 1e-3)
        // Gewählte Farbe gilt, automatische folgt der Schrift, gezeichnet immer deckend.
        let red: UInt32 = 0xFFE5_3935
        var h = outline
        XCTAssertEqual(StoryHighlight.color(h, textColor: white), black)
        XCTAssertEqual(StoryHighlight.color(h, textColor: black), white)
        h.color = red
        XCTAssertEqual(StoryHighlight.color(h, textColor: white), red)
        XCTAssertEqual(StoryHighlight.color(h, textColor: black), red)
        h.color = 0x80E5_3935
        XCTAssertEqual(StoryHighlight.color(h, textColor: white), red)
    }

    func testLuminanceLikeWcag() {
        XCTAssertEqual(StoryContrast.luminance(0xFFFF_FFFF), 1, accuracy: 1e-9)
        XCTAssertEqual(StoryContrast.luminance(0xFF00_0000), 0, accuracy: 1e-9)
        XCTAssertEqual(StoryContrast.luminance(0xFF77_7777), 0.184, accuracy: 1e-3)
        XCTAssertEqual(StoryContrast.luminance(0xFF00_FF00), 0.7152, accuracy: 1e-4)
        XCTAssertEqual(StoryContrast.luminance(0xFF00_78D4), StoryContrast.luminance(0x0000_78D4), accuracy: 1e-9)
    }

    func testHighlightCyclesWithDefaultOpacityAndWeights() {
        let red: UInt32 = 0xFFE5_3935
        var h = TextHighlight(color: red, weight: .thick)
        h = StoryHighlight.next(h)
        XCTAssertEqual(h.kind, .outline)
        XCTAssertEqual(h.alpha, 1)
        h.alpha = 0.3
        h = StoryHighlight.next(h)
        XCTAssertEqual(h.kind, .box)
        XCTAssertEqual(h.alpha, 0.6)
        h = StoryHighlight.next(h)
        XCTAssertEqual(h.kind, .none)
        // Farbe und Stärke bleiben beim Umschalten.
        XCTAssertEqual(h.color, red)
        XCTAssertEqual(h.weight, .thick)
        XCTAssertEqual(TextHighlight().weight, .medium)
        XCTAssertEqual(StoryHighlight.nextWeight(.thin), .medium)
        XCTAssertEqual(StoryHighlight.nextWeight(.medium), .thick)
        XCTAssertEqual(StoryHighlight.nextWeight(.thick), .thin)
    }

    func testOpacityInFivePercentSteps() {
        XCTAssertEqual(StoryHighlight.alphaSteps, 17)
        let positions = (0...(StoryHighlight.alphaSteps + 1)).map {
            StoryHighlight.alphaMin + CGFloat($0) * (1 - StoryHighlight.alphaMin) / CGFloat(StoryHighlight.alphaSteps + 1)
        }
        XCTAssertEqual(positions.map { StoryHighlight.percent(StoryHighlight.snapAlpha($0)) }, Array(stride(from: 10, through: 100, by: 5)))
        XCTAssertEqual(StoryHighlight.snapAlpha(0), 0.1, accuracy: 1e-6)
        XCTAssertEqual(StoryHighlight.snapAlpha(1.3), 1, accuracy: 1e-6)
        XCTAssertEqual(StoryHighlight.snapAlpha(0.61), 0.6, accuracy: 1e-6)
        XCTAssertEqual(StoryHighlight.percent(StoryHighlight.boxAlpha), 60)
        XCTAssertEqual(StoryHighlight.alpha255(1), 255)
        XCTAssertEqual(StoryHighlight.alpha255(0), 0)
        XCTAssertEqual(StoryHighlight.alpha255(0.6), 153)
        XCTAssertEqual(StoryHighlight.alpha255(2), 255)
        let values = stride(from: 10, through: 100, by: 5).map { StoryHighlight.alpha255(CGFloat($0) / 100) }
        XCTAssertEqual(values.count, Set(values).count)
    }

    func testHighlightMeasuresFollowTheFont() {
        let strokes = TextHighlight.Weight.allCases.map { w -> CGFloat in
            var h = outline
            h.weight = w
            return StoryHighlight.strokePx(h, fontPx: 100)
        }
        for (expected, actual) in zip([8.0, 14.0, 22.0], strokes) { XCTAssertEqual(actual, expected, accuracy: 1e-3) }
        XCTAssertEqual(2 * StoryHighlight.strokePx(outline, fontPx: 50), StoryHighlight.strokePx(outline, fontPx: 100), accuracy: 1e-4)
        // Rand der Ebene deckt die Hervorhebung.
        let font: CGFloat = 81
        for w in TextHighlight.Weight.allCases {
            var h = outline
            h.weight = w
            XCTAssertGreaterThanOrEqual(StoryHighlight.marginPx(h, fontPx: font), StoryHighlight.strokePx(h, fontPx: font) / 2)
        }
        let margin = StoryHighlight.marginPx(box, fontPx: font)
        XCTAssertGreaterThanOrEqual(margin, StoryHighlight.boxPad * font)
        XCTAssertGreaterThanOrEqual(margin, (StoryHighlight.boxAscent - 0.93) * font)
        XCTAssertGreaterThanOrEqual(margin, (StoryHighlight.boxDescent - 0.24) * font)
        // Kasten je Zeile um die Schrift.
        let b = StoryHighlight.boxes([StoryHighlight.Line(left: 200, right: 600, baseline: 93)], fontPx: 100)
        XCTAssertEqual(b.count, 1)
        XCTAssertEqual(b[0].minX, 172, accuracy: 1e-3)
        XCTAssertEqual(b[0].maxX, 628, accuracy: 1e-3)
        XCTAssertEqual(b[0].minY, 1, accuracy: 1e-3)
        XCTAssertEqual(b[0].maxY, 125, accuracy: 1e-3)
        XCTAssertEqual(StoryHighlight.boxRadius(fontPx: 100), 22, accuracy: 1e-3)
        let half = StoryHighlight.boxes([StoryHighlight.Line(left: 200, right: 600, baseline: 93)], fontPx: 50)[0]
        XCTAssertEqual(half.minX, 200 - 14, accuracy: 1e-3)
        XCTAssertEqual(half.maxY, 93 + 16, accuracy: 1e-3)
        // Kästen untereinander gehen ineinander über, leere Zeilen bekommen keinen.
        let lines = [
            StoryHighlight.Line(left: 100, right: 700, baseline: 93),
            StoryHighlight.Line(left: 400, right: 400, baseline: 210),
            StoryHighlight.Line(left: 250, right: 550, baseline: 327),
            StoryHighlight.Line(left: 300, right: 500, baseline: 444),
        ]
        let boxes = StoryHighlight.boxes(lines, fontPx: 100)
        XCTAssertEqual(boxes.count, 3)
        XCTAssertLessThan(boxes[2].minY, boxes[1].maxY)
        XCTAssertTrue(boxes.allSatisfy { $0.width > 0 && $0.height > 0 })
        XCTAssertGreaterThan(StoryHighlight.boxAscent + StoryHighlight.boxDescent, 1.17)
    }

    func testOverlayStyleSizes() {
        XCTAssertEqual(StoryOverlayStyle.fontPx(emoji: false, width: 1000), 75, accuracy: 1e-6)
        XCTAssertEqual(StoryOverlayStyle.fontPx(emoji: false, width: 1000, size: 2), 150, accuracy: 1e-6)
        XCTAssertEqual(StoryOverlayStyle.fontPx(emoji: true, width: 1000, size: 2), 160, accuracy: 1e-6)
        XCTAssertEqual(StoryOverlayStyle.wrapPx(width: 1001), 860)
        XCTAssertEqual(StoryOverlayStyle.wrapPx(width: 0), 1)
        let s = StoryOverlayStyle.stickerSize(width: 1000, w: 512, h: 256)
        XCTAssertEqual(s.width, 400, accuracy: 1e-6)
        XCTAssertEqual(s.height, 200, accuracy: 1e-6)
    }

    // ---------------------------------------------------------------- Ebenen

    /// Editorfläche 1000 × 2000, darin ein Querformat 1000 × 800 mittig.
    private let frame = StoryLayers.Frame(left: 0, top: 600, width: 1000, height: 800)
    private let minTouch: CGFloat = 132

    private func layer(_ id: Int = 1, x: CGFloat = 0.5, y: CGFloat = 0.5, scale: CGFloat = 1, rotation: CGFloat = 0, emoji: Bool = false) -> StoryOverlay {
        StoryOverlay(id: id, text: emoji ? "😀" : "Hallo", color: 0, emoji: emoji, x: x, y: y, scale: scale, rotation: rotation)
    }

    private func near(_ a: CGPoint, _ b: CGPoint, _ d: CGFloat = 1e-2, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertEqual(a.x, b.x, accuracy: d, file: file, line: line)
        XCTAssertEqual(a.y, b.y, accuracy: d, file: file, line: line)
    }

    func testScreenAndImageRoundTrip() {
        near(frame.toImage(CGPoint(x: 500, y: 1000)), CGPoint(x: 0.5, y: 0.5))
        near(frame.toImage(CGPoint(x: 0, y: 600)), .zero)
        near(frame.toScreen(0.25, 0.25), CGPoint(x: 250, y: 800))
        XCTAssertLessThan(frame.toImage(CGPoint(x: 500, y: 100)).y, 0)
        let p = CGPoint(x: 123, y: 1234)
        let i = frame.toImage(p)
        near(frame.toScreen(i.x, i.y), p)
        // y zeigt nach unten: rechts um 90° gedreht zeigt nach unten.
        near(StoryLayers.rotate(CGPoint(x: 100, y: 0), 90), CGPoint(x: 0, y: 100))
        near(StoryLayers.rotate(CGPoint(x: 0, y: 100), 90), CGPoint(x: -100, y: 0))
        near(StoryLayers.rotate(StoryLayers.rotate(CGPoint(x: 100, y: 0), 37), -37), CGPoint(x: 100, y: 0))
    }

    func testHitsFollowRotationScaleAndMinimum() {
        let size = CGSize(width: 400, height: 100)
        XCTAssertTrue(StoryLayers.hits(layer(), size: size, frame: frame, CGPoint(x: 690, y: 1040), minTouch: minTouch))
        XCTAssertFalse(StoryLayers.hits(layer(), size: size, frame: frame, CGPoint(x: 710, y: 1000), minTouch: minTouch))
        XCTAssertTrue(StoryLayers.hits(layer(), size: size, frame: frame, CGPoint(x: 500, y: 1064), minTouch: minTouch))
        XCTAssertFalse(StoryLayers.hits(layer(), size: size, frame: frame, CGPoint(x: 500, y: 1070), minTouch: minTouch))
        // Gedreht trifft man sie dort, wo sie zu sehen ist.
        let upright = layer(rotation: 90)
        XCTAssertTrue(StoryLayers.hits(upright, size: size, frame: frame, CGPoint(x: 500, y: 1180), minTouch: minTouch))
        XCTAssertFalse(StoryLayers.hits(upright, size: size, frame: frame, CGPoint(x: 680, y: 1000), minTouch: minTouch))
        XCTAssertFalse(StoryLayers.hits(layer(), size: size, frame: frame, CGPoint(x: 500, y: 1180), minTouch: minTouch))
        XCTAssertTrue(StoryLayers.hits(layer(), size: size, frame: frame, CGPoint(x: 680, y: 1000), minTouch: minTouch))
        let diagonal = layer(rotation: 45)
        XCTAssertTrue(StoryLayers.hits(diagonal, size: size, frame: frame, CGPoint(x: 630, y: 1130), minTouch: minTouch))
        XCTAssertFalse(StoryLayers.hits(diagonal, size: size, frame: frame, CGPoint(x: 630, y: 870), minTouch: minTouch))
        XCTAssertTrue(StoryLayers.hits(layer(rotation: 450), size: size, frame: frame, CGPoint(x: 500, y: 1180), minTouch: minTouch))
        // Vergrößert auch am Rand, verkleinert nie unter die Mindestgröße.
        XCTAssertTrue(StoryLayers.hits(layer(scale: 2), size: size, frame: frame, CGPoint(x: 890, y: 1090), minTouch: minTouch))
        XCTAssertFalse(StoryLayers.hits(layer(), size: size, frame: frame, CGPoint(x: 890, y: 1000), minTouch: minTouch))
        XCTAssertFalse(StoryLayers.hits(layer(scale: 0.5), size: size, frame: frame, CGPoint(x: 620, y: 1000), minTouch: minTouch))
        XCTAssertTrue(StoryLayers.hits(layer(scale: 0.5), size: size, frame: frame, CGPoint(x: 560, y: 1060), minTouch: minTouch))
        // Kleines Emoji: Mindest-Trefferfläche, gedreht mit der Ebene.
        let small = CGSize(width: 30, height: 30)
        let emoji = layer(scale: 0.5, emoji: true)
        XCTAssertTrue(StoryLayers.hits(emoji, size: small, frame: frame, CGPoint(x: 560, y: 1060), minTouch: minTouch))
        XCTAssertFalse(StoryLayers.hits(emoji, size: small, frame: frame, CGPoint(x: 570, y: 1000), minTouch: minTouch))
        XCTAssertFalse(StoryLayers.hits(emoji, size: small, frame: frame, CGPoint(x: 560, y: 1000), minTouch: 0))
        var turned = emoji
        turned.rotation = 45
        XCTAssertFalse(StoryLayers.hits(turned, size: small, frame: frame, CGPoint(x: 560, y: 1060), minTouch: minTouch))
        XCTAssertTrue(StoryLayers.hits(turned, size: small, frame: frame, CGPoint(x: 590, y: 1000), minTouch: minTouch))
        // Oberste gewinnt, ohne Größe keine.
        let back = layer(1, x: 0.4)
        let front = layer(2, x: 0.5)
        let sizes = [1: size, 2: size]
        XCTAssertEqual(StoryLayers.hitTest([back, front], sizes: sizes, frame: frame, CGPoint(x: 500, y: 1000), minTouch: minTouch)?.id, 2)
        XCTAssertEqual(StoryLayers.hitTest([front, back], sizes: sizes, frame: frame, CGPoint(x: 500, y: 1000), minTouch: minTouch)?.id, 1)
        XCTAssertEqual(StoryLayers.hitTest([back, front], sizes: sizes, frame: frame, CGPoint(x: 220, y: 1000), minTouch: minTouch)?.id, 1)
        XCTAssertNil(StoryLayers.hitTest([back, front], sizes: sizes, frame: frame, CGPoint(x: 900, y: 700), minTouch: minTouch))
        XCTAssertNil(StoryLayers.hitTest([back, front], sizes: [:], frame: frame, CGPoint(x: 500, y: 1000), minTouch: minTouch))
    }

    func testGestureMovesZoomsAndTurns() {
        let moved = StoryLayers.transform(layer(), frame: frame, from: CGPoint(x: 500, y: 1000), to: CGPoint(x: 600, y: 1100), zoom: 1, rotation: 0, anchored: true)
        XCTAssertEqual(moved.x, 0.6, accuracy: 1e-3)
        XCTAssertEqual(moved.y, 0.625, accuracy: 1e-3)
        XCTAssertEqual(moved.scale, 1, accuracy: 1e-3)
        // Erster Finger auf der Ebene, zweiter weit daneben – sie bleibt unter dem Finger.
        let o = layer(x: 0.3)
        let zoomed = StoryLayers.transform(o, frame: frame, from: CGPoint(x: 500, y: 1000), to: CGPoint(x: 600, y: 1000), zoom: 1.5, rotation: 0, anchored: true)
        XCTAssertEqual(zoomed.scale, 1.5, accuracy: 1e-3)
        near(frame.toScreen(zoomed.x, zoomed.y), CGPoint(x: 300, y: 1000))
        let turned = StoryLayers.transform(o, frame: frame, from: CGPoint(x: 500, y: 1000), to: CGPoint(x: 300, y: 1200), zoom: 1, rotation: 90, anchored: true)
        XCTAssertEqual(turned.rotation, 90, accuracy: 1e-3)
        near(frame.toScreen(turned.x, turned.y), CGPoint(x: 300, y: 1000))
        // Ohne Finger darauf: um die eigene Mitte, mit dem Schwerpunkt.
        let still = StoryLayers.transform(o, frame: frame, from: CGPoint(x: 700, y: 1600), to: CGPoint(x: 700, y: 1600), zoom: 2, rotation: 30, anchored: false)
        XCTAssertEqual(still.scale, 2, accuracy: 1e-3)
        XCTAssertEqual(still.rotation, 30, accuracy: 1e-3)
        XCTAssertEqual(still.x, 0.3, accuracy: 1e-3)
        XCTAssertEqual(still.y, 0.5, accuracy: 1e-3)
        let wander = StoryLayers.transform(o, frame: frame, from: CGPoint(x: 700, y: 1600), to: CGPoint(x: 750, y: 1560), zoom: 1, rotation: 0, anchored: false)
        near(frame.toScreen(wander.x, wander.y), CGPoint(x: 350, y: 960))
        // Größe in den Grenzen, die Mitte folgt nur dem angewandten Zoom.
        let big = StoryLayers.transform(layer(x: 0.6, scale: 5), frame: frame, from: CGPoint(x: 500, y: 1000), to: CGPoint(x: 500, y: 1000), zoom: 2, rotation: 0, anchored: true)
        XCTAssertEqual(big.scale, StoryLayers.maxScale, accuracy: 1e-3)
        XCTAssertEqual(big.x, 0.62, accuracy: 1e-3)
        let tiny = StoryLayers.transform(layer(scale: 0.4), frame: frame, from: CGPoint(x: 500, y: 1000), to: CGPoint(x: 500, y: 1000), zoom: 0.5, rotation: 0, anchored: true)
        XCTAssertEqual(tiny.scale, StoryLayers.minScale, accuracy: 1e-3)
        // Die Mitte bleibt im Bild.
        let far = StoryLayers.transform(layer(), frame: frame, from: CGPoint(x: 500, y: 1000), to: CGPoint(x: 3000, y: -500), zoom: 1, rotation: 0, anchored: true)
        XCTAssertEqual(far.x, 1, accuracy: 1e-3)
        XCTAssertEqual(far.y, 0, accuracy: 1e-3)
    }

    func testChainedStepsEqualOneStep() {
        let o = layer(x: 0.3, y: 0.4, scale: 1.2, rotation: 10)
        let first = LayerMotion(from: CGPoint(x: 300, y: 900), to: CGPoint(x: 320, y: 890), zoom: 1.1, rotation: 5, anchored: true)
        let second = LayerMotion(from: CGPoint(x: 450, y: 1000), to: CGPoint(x: 460, y: 1030), zoom: 1.3, rotation: -12, anchored: true)
        func apply(_ o: StoryOverlay, _ m: LayerMotion) -> StoryOverlay {
            StoryLayers.transform(o, frame: frame, from: m.from, to: m.to, zoom: m.zoom, rotation: m.rotation, anchored: m.anchored)
        }
        let stepwise = apply(apply(o, first), second)
        let chained = apply(o, StoryLayers.chain(first, second))
        XCTAssertEqual(stepwise.x, chained.x, accuracy: 1e-3)
        XCTAssertEqual(stepwise.y, chained.y, accuracy: 1e-3)
        XCTAssertEqual(stepwise.scale, chained.scale, accuracy: 1e-3)
        XCTAssertEqual(stepwise.rotation, chained.rotation, accuracy: 1e-3)
    }

    func testSnapTrashAndSlider() {
        let near = StoryLayers.snap(layer(x: 0.505, y: 0.52), frame: frame, distance: 22)
        XCTAssertTrue(near.centerX)
        XCTAssertTrue(near.centerY)
        XCTAssertEqual(near.overlay.x, 0.5)
        XCTAssertEqual(near.overlay.y, 0.5)
        let off = StoryLayers.snap(layer(x: 0.53, y: 0.6), frame: frame, distance: 22)
        XCTAssertFalse(off.centerX)
        XCTAssertFalse(off.centerY)
        XCTAssertEqual(off.overlay.x, 0.53, accuracy: 1e-6)
        func snapped(_ r: CGFloat) -> StoryLayers.Snapped { StoryLayers.snap(layer(x: 0.2, y: 0.2, rotation: r), frame: frame, distance: 22) }
        XCTAssertEqual(snapped(3).overlay.rotation, 0)
        XCTAssertTrue(snapped(3).angle)
        XCTAssertEqual(snapped(-4.9).overlay.rotation, 0, accuracy: 1e-6)
        XCTAssertEqual(snapped(88).overlay.rotation, 90)
        XCTAssertEqual(snapped(-93).overlay.rotation, -90)
        XCTAssertEqual(snapped(176).overlay.rotation, 180)
        XCTAssertEqual(snapped(362).overlay.rotation, 360)
        XCTAssertFalse(snapped(6).angle)
        XCTAssertEqual(snapped(6).overlay.rotation, 6)
        XCTAssertFalse(snapped(45).angle)

        XCTAssertTrue(StoryLayers.overTrash(layer(x: 0.5, y: 0.9)))
        XCTAssertTrue(StoryLayers.overTrash(layer(x: 0.62, y: 1)))
        XCTAssertFalse(StoryLayers.overTrash(layer(x: 0.5, y: 0.8)))
        XCTAssertFalse(StoryLayers.overTrash(layer(x: 0.75, y: 0.95)))

        XCTAssertEqual(StoryLayers.sliderSize(0), StoryLayers.sizeMin, accuracy: 1e-6)
        XCTAssertEqual(StoryLayers.sliderSize(1), StoryLayers.sizeMax, accuracy: 1e-6)
        XCTAssertEqual(StoryLayers.sliderSize(0.5), (StoryLayers.sizeMin * StoryLayers.sizeMax).squareRoot(), accuracy: 1e-6)
        for size: CGFloat in [0.5, 0.8, 1, 2, 3] { XCTAssertEqual(StoryLayers.sliderSize(StoryLayers.sliderFraction(size)), size, accuracy: 1e-6) }
        XCTAssertEqual(StoryLayers.sliderFraction(6), 1)
        XCTAssertEqual(StoryLayers.sliderFraction(0.3), 0)
        XCTAssertEqual(StoryLayers.sliderSize(1.5), StoryLayers.sizeMax, accuracy: 1e-6)
    }

    // ---------------------------------------------------------------- Collage

    func testCollageLayoutsCoverTheWholeStatus() {
        for n in Collage.minPhotos...Collage.maxPhotos {
            let layouts = Collage.layouts(n)
            XCTAssertGreaterThanOrEqual(layouts.count, 2, "\(n) Fotos: mehrere Layouts")
            for (i, cells) in layouts.enumerated() {
                XCTAssertEqual(cells.count, n, "\(n) Fotos, Layout \(i): ein Feld je Foto")
                XCTAssertTrue(Collage.covers(cells), "\(n) Fotos, Layout \(i): ohne Lücken und Überlappung")
            }
            XCTAssertEqual(Set(layouts).count, layouts.count, "\(n) Fotos: keine doppelten Layouts")
        }
        XCTAssertTrue(Collage.layouts(1).isEmpty)
        XCTAssertTrue(Collage.layouts(7).isEmpty)
    }

    func testCollageLinesOnlyBetweenCells() {
        let two = Collage.layouts(2)[0]
        let a = Collage.box(two[0], w: 1080, h: 1920)
        let b = Collage.box(two[1], w: 1080, h: 1920)
        XCTAssertEqual(a.minX, 0, accuracy: 0.01)
        XCTAssertEqual(a.minY, 0, accuracy: 0.01)
        XCTAssertEqual(a.maxX, 1080, accuracy: 0.01)
        XCTAssertEqual(b.maxY, 1920, accuracy: 0.01)
        XCTAssertEqual(b.minY - a.maxY, 4, accuracy: 0.01)
        XCTAssertEqual(Collage.hit(two, w: 1080, h: 1920, x: 500, y: 100), 0)
        XCTAssertEqual(Collage.hit(two, w: 1080, h: 1920, x: 500, y: 1500), 1)
        XCTAssertEqual(Collage.hit(two, w: 1080, h: 1920, x: 500, y: 960), -1)
    }

    func testCollagePhotoAlwaysFillsItsCell() {
        let cell = CGRect(x: 0, y: 0, width: 540, height: 960)
        let placed = Collage.place(cell, iw: 400, ih: 300, pan: Collage.Pan())
        XCTAssertEqual(placed.height, 960, accuracy: 0.01)
        XCTAssertEqual(placed.width, 1280, accuracy: 0.01)
        XCTAssertEqual(placed.minX, -370, accuracy: 0.01)
        // Verschieben nur so weit, dass kein Rand frei wird; senkrecht gar nicht.
        let moved = Collage.gesture(Collage.Pan(), cell: cell, iw: 400, ih: 300, dx: 10_000, dy: 500, zoom: 1)
        XCTAssertEqual(Collage.place(cell, iw: 400, ih: 300, pan: moved).minX, 0, accuracy: 0.01)
        XCTAssertEqual(moved.y, 0, accuracy: 0.0001)
        XCTAssertEqual(Collage.gesture(Collage.Pan(), cell: cell, iw: 400, ih: 300, dx: 0, dy: 0, zoom: 0.2).zoom, 1, accuracy: 0.0001)
        XCTAssertEqual(Collage.gesture(Collage.Pan(), cell: cell, iw: 400, ih: 300, dx: 0, dy: 0, zoom: 50).zoom, Collage.maxZoom, accuracy: 0.0001)
        // Zoom und Versatz sind Anteile: in doppelter Auflösung liegt das Foto gleich.
        let zoomed = Collage.gesture(Collage.Pan(), cell: cell, iw: 400, ih: 300, dx: -100, dy: 50, zoom: 2)
        let big = Collage.place(CGRect(x: 0, y: 0, width: 1080, height: 1920), iw: 400, ih: 300, pan: zoomed)
        let small = Collage.place(cell, iw: 400, ih: 300, pan: zoomed)
        XCTAssertEqual(small.minX * 2, big.minX, accuracy: 0.05)
        XCTAssertEqual(small.minY * 2, big.minY, accuracy: 0.05)
    }

    // ---------------------------------------------------------------- Filter der Statusliste

    func testFilterByNetwork() {
        let anna = String(repeating: "a", count: 64)
        let wa = "x:0123abcd:whatsapp:4917012345"
        let sig = "x:0123abcd:signal:bob"
        XCTAssertNil(StoryLists.network(ofAuthor: anna))
        XCTAssertEqual(StoryLists.network(ofAuthor: wa), "whatsapp")
        XCTAssertNil(StoryLists.network(ofAuthor: "x:0123abcd:!chat"))
        XCTAssertEqual(StoryLists.networks([sig, anna, wa, "x:9999ffff:whatsapp:other"]), ["signal", "whatsapp"])
        XCTAssertEqual([anna, wa, sig].filter { StoryLists.matches($0, .all) }, [anna, wa, sig])
        XCTAssertEqual([anna, wa, sig].filter { StoryLists.matches($0, .meshup) }, [anna])
        XCTAssertEqual([anna, wa, sig].filter { StoryLists.matches($0, .network("whatsapp")) }, [wa])
        // Netz weg: zurück auf „Alle“.
        XCTAssertEqual(StoryLists.valid(.network("signal"), networks: ["whatsapp"]), .all)
        XCTAssertEqual(StoryLists.valid(.network("whatsapp"), networks: ["whatsapp"]), .network("whatsapp"))
        XCTAssertEqual(StoryLists.valid(.meshup, networks: []), .all)
    }

    // ---------------------------------------------------------------- Betrachter: Reihenfolge, helle Gründe, eigene Nummer

    /// „Weiter“ nach dem letzten Status geht zum nächsten Verfasser, „Zurück“ zum vorigen – wer keine mehr hat, fällt weg.
    func testViewerRunsThroughTheAuthors() throws {
        let keys = ["a", "b", "c", "d"]
        XCTAssertEqual(StoryLists.queueAfter(keys, "b"), ["c", "d"])
        XCTAssertEqual(StoryLists.queueBefore(keys, "b"), ["a"])
        XCTAssertEqual(StoryLists.queueAfter(keys, "x"), [])
        XCTAssertEqual(StoryLists.queueBefore(keys, "a"), [])

        let start = StoryAuthors(current: "b", past: ["a"], next: ["c", "d"])
        let all: (String) -> Bool = { _ in true }
        XCTAssertEqual(start.forward(all), StoryAuthors(current: "c", past: ["a", "b"], next: ["d"]))
        XCTAssertEqual(start.forward { $0 != "c" }, StoryAuthors(current: "d", past: ["a", "b", "c"], next: []))
        XCTAssertNil(StoryAuthors(current: "d", past: keys, next: []).forward(all))
        XCTAssertEqual(start.backward(all), StoryAuthors(current: "a", past: [], next: ["b", "c", "d"]))
        XCTAssertNil(start.backward { _ in false })
        let back = try XCTUnwrap(StoryAuthors(current: "c", past: ["a", "b"], next: ["d"]).backward { $0 == "a" })
        XCTAssertEqual(back, StoryAuthors(current: "a", past: [], next: ["c", "d"]))
    }

    func testOwnStoriesStartAtTheFirstNewOne() {
        func story(_ at: Int64) -> Story { Story(id: "s\(at)", author: "me", kind: StoryKind.text, createdAt: at, sentAt: at, expiresAt: at + 100) }
        let own = [story(10), story(20), story(30)]
        XCTAssertEqual(StoryLists.firstUnseen(own: own, seenUpTo: 0), 0)
        XCTAssertEqual(StoryLists.firstUnseen(own: own, seenUpTo: 20), 2)
        XCTAssertEqual(StoryLists.firstUnseen(own: own, seenUpTo: 30), 0)
    }

    /// Farben des Editors behalten weiße Schrift, helle Gründe aus WhatsApp bekommen dunkle.
    func testLightBackgroundsGetDarkControls() {
        for c in StoryRules.backgrounds { XCTAssertFalse(StoryContrast.isLight(c), String(c, radix: 16)) }
        XCTAssertTrue(StoryContrast.isLight(Int(Int32(bitPattern: 0xFFFF_FFFF))))
        XCTAssertTrue(StoryContrast.isLight(Int(Int32(bitPattern: 0xFFFF_EB3B))))
        XCTAssertFalse(StoryContrast.isLight(Int(Int32(bitPattern: 0xFF00_0000))))
    }

    func testLoginLabelOnlyForSeveralLogins() {
        func login(_ id: String, phone: String? = nil, name: String? = nil, network: String = "whatsapp") -> NetLogin {
            NetLogin(bridge: "b", login: id, network: network, remoteName: name, phone: phone, state: "CONNECTED", updatedAt: 0)
        }
        let one = login("4917011112414", phone: "+49 170 1111 2414")
        let two = login("4917022223535")
        XCTAssertNil(NetLoginLabel.label(one.login, network: "whatsapp", logins: [one]))
        XCTAssertNil(NetLoginLabel.label(one.login, network: "whatsapp", logins: [one, login("x", network: "signal")]))
        XCTAssertNil(NetLoginLabel.label(nil, network: "whatsapp", logins: [one, two]))
        XCTAssertEqual(NetLoginLabel.label(one.login, network: "whatsapp", logins: [one, two]), "…\u{2060}2414")
        XCTAssertEqual(NetLoginLabel.label(two.login, network: "whatsapp", logins: [one, two]), "…\u{2060}3535")
        XCTAssertEqual(NetLoginLabel.label("abc", network: "signal", logins: [login("abc", name: "Privat", network: "signal"), login("d", network: "signal")]), "Privat")
    }

    // ---------------------------------------------------------------- Erwähnungen

    func testMentionDisplayCasesLikeTheApp() throws {
        let cases = try XCTUnwrap(try Repo.json("app/src/test/resources/mention_cases.json")["display"] as? [[String: Any]])
        XCTAssertFalse(cases.isEmpty)
        func spans(_ raw: Any?) -> [Mention] {
            (raw as? [[Any]] ?? []).map { Mention(id: $0[0] as! String, start: $0[1] as! Int, length: $0[2] as! Int) }
        }
        for c in cases {
            let text = c["text"] as! String
            let names = c["names"] as? [String: String] ?? [:]
            let shown = MentionEditing.display(text, spans(c["mentions"])) { names[$0] }
            XCTAssertEqual(shown.text, c["out"] as? String, text)
            XCTAssertEqual(shown.mentions, spans(c["spans"]), text)
        }
        // Kaputte Bereiche werfen nichts und bleiben weg.
        let broken = MentionEditing.display("@A", [Mention(id: "x", start: 1, length: 9), Mention(id: "y", start: -1, length: 2)]) { _ in "B" }
        XCTAssertEqual(broken.text, "@A")
        XCTAssertTrue(broken.mentions.isEmpty)
    }

    func testOutgoingMentionsOnlyForTheAudience() {
        let bea = String(repeating: "b", count: 64)
        let cem = String(repeating: "c", count: 64)
        // Außen Leerraum weg, die Bereiche rücken mit; „@alle“ und wer den Status nicht sieht, fallen weg.
        let raw = "  @Bea @Cem @alle hallo "
        let (text, mentions) = StoryRules.outgoingMentions(raw, [Mention(id: bea, start: 2, length: 4), Mention(id: cem, start: 7, length: 4),
                                                                  Mention(id: Mention.all, start: 12, length: 5)], audience: [bea])
        XCTAssertEqual(text, "@Bea @Cem @alle hallo")
        XCTAssertEqual(mentions, [Mention(id: bea, start: 0, length: 4)])
        XCTAssertNil(StoryRules.outgoingMentions("   ", [], audience: []).text)
        // Wie StoryMentionsTest.kt: Ben darf den Status nicht sehen – er bleibt Text.
        let anna = String(repeating: "a1", count: 32)
        let ben = String(repeating: "b2", count: 32)
        let ms = [Mention(id: anna, start: 6, length: 5), Mention(id: ben, start: 16, length: 4), Mention(id: Mention.all, start: 2, length: 3)]
        let kt = StoryRules.outgoingMentions("  Mit @Anna und @Ben am See  ", ms, audience: [anna])
        XCTAssertEqual(kt.text, "Mit @Anna und @Ben am See")
        XCTAssertEqual(kt.mentions, [Mention(id: anna, start: 4, length: 5)])
        let empty = StoryRules.outgoingMentions("   ", ms, audience: [anna])
        XCTAssertNil(empty.text)
        XCTAssertTrue(empty.mentions.isEmpty)
        XCTAssertNil(StoryRules.outgoingMentions(nil, [], audience: []).text)
        // Gekürzt: was nicht mehr ganz drin steht, fällt weg.
        let long = String(repeating: "x", count: StoryRules.maxText - 2) + " @Bea"
        let cut = StoryRules.outgoingMentions(long, [Mention(id: bea, start: StoryRules.maxText - 1, length: 4)], audience: [bea])
        XCTAssertEqual(cut.text?.utf16.count, StoryRules.maxText)
        XCTAssertTrue(cut.mentions.isEmpty)
    }

    /// Zwei Kerne: Erwähnt werden kann, wer den Status sieht; beim Empfänger kommen die Bereiche passend zum gekürzten Text an,
    /// der Betrachter kennt die Namen.
    func testStoryMentionsTravelToTheMentioned() async throws {
        let (a, aKeys) = try core()
        let (b, bKeys) = try core()
        a.store.upsert(Contact(key: b.myKey, name: "Bea", saved: true, createdAt: 1))
        b.store.upsert(Contact(key: a.myKey, name: "A", saved: true, createdAt: 1))
        let other = String(repeating: "9", count: 64)
        var hidden = Contact(key: other, name: "Cem", saved: true, createdAt: 1)
        hidden.blocked = true
        a.store.upsert(hidden)
        let people = await a.storyMentionPeople()
        XCTAssertEqual(Array(people.keys), [b.myKey])
        XCTAssertEqual(people[b.myKey]?.label, "Bea")
        XCTAssertEqual(people[b.myKey]?.openable, true)

        var draft = StoryDraft.photo(Data(repeating: 0xAB, count: 500), width: 10, height: 10, caption: " Mit @Bea und @Cem ")
        draft.mentions = [Mention(id: b.myKey, start: 5, length: 4), Mention(id: other, start: 14, length: 4)]
        let id = try await a.postStory(draft)
        let own = await a.story(id)
        XCTAssertEqual(own?.text, "Mit @Bea und @Cem")
        XCTAssertEqual(own?.mentions, [Mention(id: b.myKey, start: 4, length: 4)])
        try await deliver(a, aKeys, to: b, bKeys)
        let got = await b.story(id)
        XCTAssertEqual(got?.mentions, [Mention(id: b.myKey, start: 4, length: 4)])
        // Mich selbst nennt der Betrachter nicht um.
        let names = await b.storyMentionNames([b.myKey, a.myKey, a.myKey])
        XCTAssertEqual(Array(names.keys), [a.myKey])
    }

    // ---------------------------------------------------------------- Hilfen

    private func contrast(_ a: UInt32, _ b: UInt32) -> Double {
        let la = StoryContrast.luminance(a)
        let lb = StoryContrast.luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    private func core() throws -> (Messenger, KeyPair) {
        let keys = KeyPair.generate()
        let m = try Messenger(identity: keys, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []).unmetered())
        return (m, keys)
    }

    /// Alles, was [from] an [to] versiegelt hat, bei [to] öffnen – wie über eine direkte Verbindung.
    private func deliver(_ from: Messenger, _ fromKeys: KeyPair, to: Messenger, _ toKeys: KeyPair) async throws {
        let tag = EnvelopeCrypto.tagFor(toKeys.publicKey).hex
        for id in from.store.envelopeIds(tag: tag, now: Store.now()) {
            let stored = try XCTUnwrap(from.store.envelope(id))
            let envelope = try Envelope.decode(stored.data)
            let opened = try EnvelopeCrypto.open(toKeys, envelope)
            let arrival = EnvelopeArrival(envelopeId: id, via: .lan, fromSender: true, hops: 0, expiresAt: envelope.expiresAt, mailbox: false, ack: nil)
            try await to.envelopeOpened(sender: from.myKey, payload: opened.payload, arrival: arrival)
            from.store.deleteEnvelope(id)
        }
    }
}
