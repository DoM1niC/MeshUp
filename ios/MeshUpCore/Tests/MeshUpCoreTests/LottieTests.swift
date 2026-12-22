import CoreGraphics
import Foundation
import XCTest
@testable import MeshUpCore

/// Lottie-Sticker (Lottie/): Werte über die Zeit, Formen, Ebenen, Masken und Matten – geprüft an den Farben einzelner Pixel –
/// und die Grenzen gegen kaputte und bösartige Dateien. Alle Dateien sind selbst gebaut; echte Telegram-/WhatsApp-Sticker liegen nicht im Repo.
final class LottieTests: XCTestCase {
    typealias J = [String: Any]

    // ---------------------------------------------------------------- Bausteine

    static func fixed(_ v: Any) -> J { ["a": 0, "k": v] }

    /// Lineare Keyframes (Zeit, Wert).
    static func keys(_ list: [(Double, Any)]) -> J {
        ["a": 1, "k": list.map { t, v -> J in
            ["t": t, "s": v is [Any] ? v : [v], "i": ["x": [1.0], "y": [1.0]] as J, "o": ["x": [0.0], "y": [0.0]] as J]
        }]
    }

    static func transform(p: Any = [0, 0], a: Any = [0, 0], s: Any = [100, 100], r: Any = 0, o: Any = 100) -> J {
        func value(_ v: Any) -> Any { v is J ? v : fixed(v) }
        return ["p": value(p), "a": value(a), "s": value(s), "r": value(r), "o": value(o)]
    }

    static func layer(_ shapes: [J], ks: J? = nil, _ more: J = [:]) -> J {
        var l: J = ["ty": 4, "ip": 0, "op": 60, "st": 0, "sr": 1, "ks": ks ?? transform(), "shapes": shapes]
        l.merge(more) { $1 }
        return l
    }

    static func group(_ items: [J], _ tr: J? = nil) -> J {
        var t = tr ?? transform()
        t["ty"] = "tr"
        return ["ty": "gr", "it": items + [t]]
    }

    static func rect(_ x: Double, _ y: Double, _ w: Double, _ h: Double) -> J {
        ["ty": "rc", "p": fixed([x + w / 2, y + h / 2]), "s": fixed([w, h]), "r": fixed(0)]
    }

    static func fill(_ c: [Double], o: Double = 100) -> J { ["ty": "fl", "c": fixed(c + [1]), "o": fixed(o), "r": 1] }
    static let red = [1.0, 0, 0], green = [0.0, 1, 0], blue = [0.0, 0, 1], white = [1.0, 1, 1]

    static func file(_ layers: [J], assets: [J] = [], _ more: J = [:]) -> Data {
        var root: J = ["v": "5.7.4", "fr": 30, "ip": 0, "op": 60, "w": 100, "h": 100, "layers": layers, "assets": assets]
        root.merge(more) { $1 }
        return try! JSONSerialization.data(withJSONObject: root)
    }

    /// Hüpfender Ball wie in desktop/tools/phone-sim.js.
    static func ball() -> Data {
        let ease: (Double, [Double]) -> J = { t, s in
            ["t": t, "s": s, "i": ["x": 0.5, "y": 1] as J, "o": ["x": 0.5, "y": 0] as J]
        }
        let p: J = ["a": 1, "k": [ease(0, [256, 150, 0]), ease(30, [256, 360, 0]), ["t": 60, "s": [256, 150, 0]] as J]]
        return file([layer([group([["ty": "el", "p": fixed([0, 0]), "s": fixed([200, 200])], fill([1, 0.55, 0])])], ks: transform(p: p))], [:].merging(["w": 512, "h": 512]) { $1 })
    }

    private static func file(_ layers: [J], _ more: J) -> Data { file(layers, assets: [], more) }

    /// Gezeichnetes Bild zum Ablesen; Ursprung links oben, Einheiten der Datei (100 × 100).
    struct Picture {
        let bytes: [UInt8]
        let side: Int

        func color(_ x: Double, _ y: Double) -> [Int] {
            let i = (Int(y / 100 * Double(side)) * side + Int(x / 100 * Double(side))) * 4
            return [Int(bytes[i]), Int(bytes[i + 1]), Int(bytes[i + 2]), Int(bytes[i + 3])]
        }
    }

    static func picture(_ image: CGImage) -> Picture {
        let side = image.width
        var bytes = [UInt8](repeating: 0, count: side * image.height * 4)
        bytes.withUnsafeMutableBytes {
            let ctx = CGContext(data: $0.baseAddress, width: side, height: image.height, bitsPerComponent: 8, bytesPerRow: side * 4,
                                space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
            ctx.draw(image, in: CGRect(x: 0, y: 0, width: side, height: image.height))
        }
        return Picture(bytes: bytes, side: side)
    }

    private func draw(_ data: Data, _ frame: Double = 0) throws -> Picture {
        Self.picture(try XCTUnwrap(LottieRenderer.image(try LottieAnimation.load(data), frame: frame, maxPixel: 200)))
    }

    private func assertColor(_ p: Picture, _ x: Double, _ y: Double, _ rgba: [Int], _ tolerance: Int = 6, line: UInt = #line) {
        let c = p.color(x, y)
        XCTAssert(zip(c, rgba).allSatisfy { abs($0 - $1) <= tolerance }, "(\(x), \(y)): \(c) statt \(rgba)", line: line)
    }

    private let clear = [0, 0, 0, 0], r = [255, 0, 0, 255], g = [0, 255, 0, 255], b = [0, 0, 255, 255]

    // ---------------------------------------------------------------- Werte

    func testCurve() {
        XCTAssertEqual(LottieCurve.linear.value(0.3), 0.3, accuracy: 1e-9)
        let ease = LottieCurve(0.42, 0, 0.58, 1) // ease-in-out aus CSS
        XCTAssertEqual(ease.value(0.5), 0.5, accuracy: 1e-4)
        XCTAssertEqual(ease.value(0.25), 0.1292, accuracy: 1e-3)
        XCTAssertEqual(ease.value(0), 0)
        XCTAssertEqual(ease.value(1), 1)
        // Überschwingen bleibt möglich; senkrechte Tangenten und Unsinn liefern endliche Zahlen.
        XCTAssertGreaterThan(LottieCurve(0.3, 1.6, 0.6, 1.4).value(0.6), 1)
        for x in stride(from: 0.0, through: 1, by: 0.05) {
            XCTAssert(LottieCurve(0, 1, 0, 1).value(x).isFinite)
            XCTAssert(LottieCurve(1, 0, 0, 1).value(x).isFinite)
            XCTAssert(LottieCurve(-5, 1e9, 9, -1e9).value(x).isFinite)
        }
    }

    func testPropertiesOldNewAndHold() throws {
        // Neu: der nächste Keyframe liefert das Ende; „h“ hält.
        let new = Self.file([Self.layer([Self.group([Self.rect(0, 0, 10, 10), Self.fill(Self.red)])], ks: Self.transform(p: [
            "a": 1, "k": [["t": 0, "s": [0, 0], "h": 1] as J, ["t": 10, "s": [50, 0], "i": ["x": 1, "y": 1] as J, "o": ["x": 0, "y": 0] as J] as J,
                          ["t": 20, "s": [50, 40]] as J],
        ] as J))])
        let a = try LottieAnimation.load(new).root.layers[0].transform.position
        XCTAssertEqual(a.value(at: -5), LottiePoint(0, 0))
        XCTAssertEqual(a.value(at: 9.9), LottiePoint(0, 0))
        XCTAssertEqual(a.value(at: 15).y, 20, accuracy: 1e-6)
        XCTAssertEqual(a.value(at: 99), LottiePoint(50, 40))
        // Alt: „s“ und „e“, der letzte hat nur die Zeit.
        let old = Self.file([Self.layer([Self.group([Self.rect(0, 0, 10, 10), Self.fill(Self.red)])], ks: Self.transform(o: [
            "a": 1, "k": [["t": 0, "s": [0], "e": [100], "i": ["x": [1], "y": [1]] as J, "o": ["x": [0], "y": [0]] as J] as J, ["t": 10] as J],
        ] as J))])
        let o = try LottieAnimation.load(old).root.layers[0].transform.opacity
        XCTAssertEqual(o.value(at: 5), 50, accuracy: 1e-6)
        XCTAssertEqual(o.value(at: 10), 100)
    }

    /// Bewegung auf gekrümmter Bahn läuft nach Bogenlänge.
    func testSpatialPath() {
        let k = 100 * LottiePath.circle
        let half = LottieArc.point(LottiePoint(0, 100), LottiePoint(0, 100 - k), LottiePoint(100 - k, 0), LottiePoint(100, 0), at: 0.5)
        XCTAssertEqual(half.x, 100 - 70.7, accuracy: 0.5)
        XCTAssertEqual(half.y, 100 - 70.7, accuracy: 0.5)
        XCTAssertEqual(LottieArc.point(LottiePoint(0, 0), LottiePoint(0, 0), LottiePoint(10, 0), LottiePoint(10, 0), at: 1.5).x, 15, accuracy: 1e-6)
    }

    func testTrimRanges() {
        XCTAssertNil(LottieTrim.ranges(start: 0, end: 1, offset: 0.3))
        XCTAssertEqual(LottieTrim.ranges(start: 0.5, end: 0.5, offset: 0), [])
        XCTAssertEqual(LottieTrim.ranges(start: 0.25, end: 0.5, offset: 0), [0.25...0.5])
        let wrap = LottieTrim.ranges(start: 0.75, end: 1, offset: 0.125) ?? []
        XCTAssertEqual(wrap.count, 2)
        XCTAssertEqual(wrap[0].upperBound, 0.125, accuracy: 1e-9)
        XCTAssertEqual(LottieTrim.ranges(start: 0, end: 0.25, offset: -0.25), [0.75...1])
    }

    // ---------------------------------------------------------------- Zeichnen

    func testBall() throws {
        let a = try LottieAnimation.load(Self.ball())
        XCTAssertEqual(a.size, CGSize(width: 512, height: 512))
        XCTAssertEqual(a.duration, 2)
        XCTAssertFalse(a.incomplete)
        let top = Self.picture(try XCTUnwrap(LottieRenderer.image(a, frame: 0, maxPixel: 200)))
        assertColor(top, 50, 150 / 5.12, [255, 140, 0, 255])
        assertColor(top, 50, 85, clear)
        let bottom = Self.picture(try XCTUnwrap(LottieRenderer.image(a, frame: 30, maxPixel: 200)))
        assertColor(bottom, 50, 360 / 5.12, [255, 140, 0, 255])
        assertColor(bottom, 50, 10, clear)
    }

    func testLayerOrderParentAndTiming() throws {
        let back = Self.layer([Self.rect(0, 0, 100, 100), Self.fill(Self.blue)])
        // Kind: Quadrat um seinen Anker, die Eltern-Ebene (ohne Inhalt) verschiebt und skaliert.
        let child = Self.layer([Self.rect(0, 0, 10, 10), Self.fill(Self.red)], ks: Self.transform(p: [5, 5], a: [5, 5]), ["parent": 7])
        let null: J = ["ty": 3, "ind": 7, "ip": 0, "op": 60, "st": 0, "ks": Self.transform(p: [40, 40], s: [200, 200])]
        let late = Self.layer([Self.rect(0, 0, 20, 20), Self.fill(Self.green)], ["ip": 30])
        let p = try draw(Self.file([late, child, null, back]))
        assertColor(p, 50, 50, r)
        assertColor(p, 38, 38, b)
        assertColor(p, 62, 62, b)
        assertColor(p, 10, 10, b)
        assertColor(try draw(Self.file([late, child, null, back]), 30), 10, 10, g)
    }

    func testRotationAndScale() throws {
        // Im Uhrzeigersinn um den Anker (Bild: y nach unten): der Balken nach rechts zeigt dann nach unten.
        let bar = Self.layer([Self.rect(0, -5, 40, 10), Self.fill(Self.red)], ks: Self.transform(p: [50, 50], r: 90))
        let p = try draw(Self.file([bar]))
        assertColor(p, 50, 80, r)
        assertColor(p, 80, 50, clear)
        assertColor(p, 50, 20, clear)
    }

    func testLayerOpacityAppliesOnce() throws {
        // Zwei überlappende Rechtecke in einer halb durchsichtigen Ebene: die Überlappung ist nicht dunkler.
        let l = Self.layer([Self.group([Self.rect(0, 0, 60, 100), Self.fill(Self.red)]), Self.group([Self.rect(40, 0, 60, 100), Self.fill(Self.red)])],
                           ks: Self.transform(o: 50))
        let p = try draw(Self.file([l]))
        for x in [20.0, 50, 80] { assertColor(p, x, 50, [128, 0, 0, 128]) }
    }

    func testStrokeTrimAndDash() throws {
        let line: J = ["ty": "sh", "ks": Self.fixed(["c": false, "v": [[10, 50], [90, 50]], "i": [[0, 0], [0, 0]], "o": [[0, 0], [0, 0]]] as J)]
        let stroke: J = ["ty": "st", "c": Self.fixed([1, 0, 0, 1]), "o": Self.fixed(100), "w": Self.fixed(10), "lc": 1, "lj": 1]
        let trim: J = ["ty": "tm", "s": Self.fixed(25), "e": Self.fixed(75), "o": Self.fixed(0), "m": 1]
        // Trimmen steht unter der Kontur und wirkt trotzdem.
        let p = try draw(Self.file([Self.layer([line, stroke, trim])]))
        assertColor(p, 50, 50, r)
        assertColor(p, 20, 50, clear)
        assertColor(p, 80, 50, clear)
        assertColor(p, 50, 60, clear)
        var dashed = stroke
        dashed["d"] = [["n": "d", "v": Self.fixed(20)] as J, ["n": "g", "v": Self.fixed(20)] as J, ["n": "o", "v": Self.fixed(0)] as J]
        let q = try draw(Self.file([Self.layer([line, dashed])]))
        assertColor(q, 20, 50, r)
        assertColor(q, 40, 50, clear)
        assertColor(q, 60, 50, r)
    }

    /// Trimmen über einen geschlossenen Pfad mit Versatz: Kreis ab oben, im Uhrzeigersinn.
    func testTrimWraps() throws {
        let circle: J = ["ty": "el", "p": Self.fixed([50, 50]), "s": Self.fixed([80, 80])]
        let stroke: J = ["ty": "st", "c": Self.fixed([1, 0, 0, 1]), "o": Self.fixed(100), "w": Self.fixed(10), "lc": 1, "lj": 2]
        let quarter = try draw(Self.file([Self.layer([circle, ["ty": "tm", "s": Self.fixed(0), "e": Self.fixed(25), "o": Self.fixed(0)], stroke])]))
        assertColor(quarter, 50 + 28.3, 50 - 28.3, r)
        assertColor(quarter, 50 - 28.3, 50 - 28.3, clear)
        assertColor(quarter, 50 + 28.3, 50 + 28.3, clear)
        let around = try draw(Self.file([Self.layer([circle, ["ty": "tm", "s": Self.fixed(0), "e": Self.fixed(50), "o": Self.fixed(-90)], stroke])]))
        assertColor(around, 50 + 28.3, 50 - 28.3, r)
        assertColor(around, 50 - 28.3, 50 - 28.3, r)
        assertColor(around, 50, 10, r)
        assertColor(around, 50, 90, clear)
    }

    func testFillCoversOnlyShapesAbove() throws {
        let p = try draw(Self.file([Self.layer([Self.rect(0, 0, 50, 100), Self.fill(Self.red), Self.rect(50, 0, 50, 100)])]))
        assertColor(p, 25, 50, r)
        assertColor(p, 75, 50, clear)
        // Eine Füllung nach einer Gruppe gilt auch für deren Pfade (samt Verschiebung der Gruppe).
        let q = try draw(Self.file([Self.layer([Self.group([Self.rect(0, 0, 20, 20)], Self.transform(p: [60, 60])), Self.fill(Self.green)])]))
        assertColor(q, 70, 70, g)
        assertColor(q, 10, 10, clear)
    }

    func testGradients() throws {
        let linear: J = ["ty": "gf", "o": Self.fixed(100), "t": 1, "s": Self.fixed([0, 0]), "e": Self.fixed([100, 0]),
                         "g": ["p": 2, "k": Self.fixed([0, 1, 0, 0, 1, 0, 0, 1])] as J]
        let p = try draw(Self.file([Self.layer([Self.rect(0, 0, 100, 100), linear])]))
        assertColor(p, 1, 50, r, 8)
        assertColor(p, 50, 50, [128, 0, 128, 255], 8)
        assertColor(p, 98, 50, b, 8)
        // Eigene Deckkraft-Stopps: rechts durchsichtig.
        var fading = linear
        fading["g"] = ["p": 2, "k": Self.fixed([0, 1, 0, 0, 1, 1, 0, 0, 0, 1, 1, 0])] as J
        let q = try draw(Self.file([Self.layer([Self.rect(0, 0, 100, 100), fading])]))
        assertColor(q, 1, 50, r, 8)
        assertColor(q, 98, 50, clear, 8)
        let radial: J = ["ty": "gf", "o": Self.fixed(50), "t": 2, "s": Self.fixed([50, 50]), "e": Self.fixed([100, 50]),
                         "g": ["p": 2, "k": Self.fixed([0, 0, 1, 0, 1, 0, 0, 1])] as J]
        let s = try draw(Self.file([Self.layer([Self.rect(0, 0, 100, 100), radial])]))
        assertColor(s, 50, 50, [0, 128, 0, 128], 8)
        assertColor(s, 99, 50, [0, 0, 128, 128], 8)
    }

    func testRepeater() throws {
        let rp: J = ["ty": "rp", "c": Self.fixed(3), "o": Self.fixed(0), "m": 1,
                     "tr": ["p": Self.fixed([30, 0]), "a": Self.fixed([0, 0]), "s": Self.fixed([100, 100]), "r": Self.fixed(0), "so": Self.fixed(100),
                            "eo": Self.fixed(0)] as J]
        let p = try draw(Self.file([Self.layer([Self.rect(0, 0, 20, 20), Self.fill(Self.red), rp])]))
        assertColor(p, 10, 10, r)
        assertColor(p, 25, 10, clear)
        assertColor(p, 40, 10, [128, 0, 0, 128])
        assertColor(p, 70, 10, clear)
    }

    func testMergeModes() throws {
        func merged(_ mode: Int) throws -> Picture {
            try draw(Self.file([Self.layer([Self.rect(0, 0, 60, 100), Self.rect(40, 0, 60, 100), ["ty": "mm", "mm": mode], Self.fill(Self.red)])]))
        }
        let sub = try merged(3), both = try merged(4), either = try merged(5)
        assertColor(sub, 20, 50, r)
        assertColor(sub, 50, 50, clear)
        assertColor(sub, 80, 50, clear)
        assertColor(both, 20, 50, clear)
        assertColor(both, 50, 50, r)
        assertColor(either, 20, 50, r)
        assertColor(either, 50, 50, clear)
        assertColor(either, 80, 50, r)
    }

    static func box(_ x: Double, _ y: Double, _ w: Double, _ h: Double) -> J {
        let zero = [[0, 0], [0, 0], [0, 0], [0, 0]]
        return fixed(["c": true, "v": [[x, y], [x + w, y], [x + w, y + h], [x, y + h]], "i": zero, "o": zero] as J)
    }

    func testMasks() throws {
        func masked(_ masks: [J]) throws -> Picture {
            try draw(Self.file([Self.layer([Self.rect(0, 0, 100, 100), Self.fill(Self.red)], ["hasMask": true, "masksProperties": masks])]))
        }
        let add: J = ["mode": "a", "inv": false, "pt": Self.box(20, 20, 60, 60), "o": Self.fixed(100)]
        let hole: J = ["mode": "s", "inv": false, "pt": Self.box(40, 40, 20, 20), "o": Self.fixed(100)]
        let one = try masked([add])
        assertColor(one, 50, 50, r)
        assertColor(one, 10, 50, clear)
        let two = try masked([add, hole])
        assertColor(two, 30, 30, r)
        assertColor(two, 50, 50, clear)
        assertColor(two, 10, 10, clear)
        var inverted = add
        inverted["inv"] = true
        let three = try masked([inverted])
        assertColor(three, 50, 50, clear)
        assertColor(three, 10, 10, r)
        var half = add
        half["o"] = Self.fixed(50)
        assertColor(try masked([half]), 50, 50, [128, 0, 0, 128])
        let four = try masked([add, ["mode": "i", "inv": false, "pt": Self.box(50, 0, 50, 100), "o": Self.fixed(100)]])
        assertColor(four, 30, 50, clear)
        assertColor(four, 70, 50, r)
        assertColor(four, 90, 50, clear)
        // „n“ = keine Wirkung.
        var none = add
        none["mode"] = "n"
        assertColor(try masked([none]), 5, 5, r)
    }

    func testMattes() throws {
        func matted(_ tt: Int, _ color: [Double] = LottieTests.white, _ more: J = [:]) throws -> Picture {
            var top: J = ["td": 1]
            top.merge(more) { $1 }
            return try draw(Self.file([Self.layer([Self.rect(0, 0, 50, 100), Self.fill(color)], top),
                                       Self.layer([Self.rect(0, 0, 100, 100), Self.fill(Self.red)], ["tt": tt])]))
        }
        let alpha = try matted(1)
        assertColor(alpha, 25, 50, r)
        assertColor(alpha, 75, 50, clear)
        let inverted = try matted(2)
        assertColor(inverted, 25, 50, clear)
        assertColor(inverted, 75, 50, r)
        assertColor(try matted(3), 25, 50, r)
        assertColor(try matted(3, [0, 0, 0]), 25, 50, clear)
        assertColor(try matted(4, [0, 0, 0]), 25, 50, r)
        // Matte mit Nummer („tp“), nicht direkt darüber.
        let p = try draw(Self.file([Self.layer([Self.rect(0, 0, 50, 100), Self.fill(Self.white)], ["td": 1, "ind": 9]),
                                    Self.layer([Self.rect(90, 0, 10, 10), Self.fill(Self.green)], ["ind": 2]),
                                    Self.layer([Self.rect(0, 0, 100, 100), Self.fill(Self.red)], ["tt": 1, "tp": 9, "ind": 3])]))
        assertColor(p, 25, 50, r)
        assertColor(p, 75, 50, clear)
        assertColor(p, 95, 5, g)
    }

    func testPrecompStretchAndRemap() throws {
        // Innen läuft ein Quadrat in 60 Bildern von links nach rechts.
        let inner = Self.layer([Self.rect(0, 0, 10, 10), Self.fill(Self.red)], ks: Self.transform(p: Self.keys([(0, [0, 0]), (60, [60, 0])])))
        let assets: [J] = [["id": "c", "layers": [inner]]]
        func comp(_ more: J) -> J {
            var l: J = ["ty": 0, "refId": "c", "w": 100, "h": 50, "ip": 0, "op": 60, "st": 0, "sr": 1, "ks": Self.transform()]
            l.merge(more) { $1 }
            return l
        }
        assertColor(try draw(Self.file([comp([:])], assets: assets), 30), 35, 5, r)
        assertColor(try draw(Self.file([comp(["st": 10])], assets: assets), 30), 25, 5, r)
        assertColor(try draw(Self.file([comp(["sr": 2])], assets: assets), 30), 20, 5, r)
        // Zeitumkehr in Sekunden: bleibt bei 1 s = Bild 30.
        assertColor(try draw(Self.file([comp(["tm": Self.fixed(1)])], assets: assets), 50), 35, 5, r)
        // Auf die Größe der Komposition beschnitten.
        let clipped = Self.file([comp(["h": 5])], assets: assets)
        assertColor(try draw(clipped), 5, 2, r)
        assertColor(try draw(clipped), 5, 8, clear)
    }

    func testSolidImageAndUnknown() throws {
        let solid: J = ["ty": 1, "sw": 50, "sh": 100, "sc": "#00ff00", "ip": 0, "op": 60, "st": 0, "ks": Self.transform()]
        let png = StickerTests.png(side: 8, seed: 10) // (10, 30, 200)
        let image: J = ["ty": 2, "refId": "i", "ip": 0, "op": 60, "st": 0, "ks": Self.transform(p: [50, 0])]
        let text: J = ["ty": 5, "ip": 0, "op": 60, "st": 0, "ks": Self.transform()]
        let assets: [J] = [["id": "i", "w": 50, "h": 100, "p": "data:image/png;base64," + png.base64EncodedString(), "e": 1]]
        let a = try LottieAnimation.load(Self.file([text, solid, image], assets: assets))
        XCTAssert(a.incomplete)
        let p = Self.picture(try XCTUnwrap(LottieRenderer.image(a, frame: 0, maxPixel: 200)))
        assertColor(p, 25, 50, g)
        assertColor(p, 75, 50, [10, 30, 200, 255], 12)
        // Ein Bild mit Verweis nach draußen wird nie geladen.
        let outside: [J] = [["id": "i", "w": 50, "h": 100, "u": "https://example.org/", "p": "a.png", "e": 0]]
        XCTAssertThrowsError(try LottieAnimation.load(Self.file([image], assets: outside)))
    }

    // ---------------------------------------------------------------- Dateien

    func testPackedFiles() throws {
        let json = Self.ball()
        var gzip = Data([0x1f, 0x8b, 8, 8, 0, 0, 0, 0, 0, 3]) + Data("sticker.json".utf8) + Data([0])
        gzip.append(try DeflateStream().process(json, final: true))
        var crc = CRC32()
        crc.update(json)
        gzip.append(Data(count: 8))
        XCTAssertEqual(try LottieAnimation.load(gzip).size.width, 512)
        var zip = Data()
        let writer = ZipWriter { zip.append($0) }
        try writer.add("animation/readme.txt", data: Data("x".utf8), time: 0)
        try writer.add("animation/animation.json", data: json, time: 0)
        try writer.finish()
        XCTAssertEqual(try LottieAnimation.load(zip).size.width, 512)
        XCTAssert(LottieParser.looksLikeLottie(json))
        XCTAssertFalse(LottieParser.looksLikeLottie(gzip))
    }

    /// Gepackte Bombe: entpackt nur bis zur Grenze.
    func testBomb() throws {
        var gzip = Data([0x1f, 0x8b, 8, 0, 0, 0, 0, 0, 0, 3])
        let stream = try DeflateStream()
        gzip.append(try stream.process(Data(count: 32 * 1024 * 1024), final: true))
        gzip.append(Data(count: 8))
        XCTAssertLessThan(gzip.count, LottieLimits.maxBytes)
        XCTAssertThrowsError(try LottieAnimation.load(gzip)) { XCTAssertEqual($0 as? LottieError, .tooLarge) }
        XCTAssertThrowsError(try LottieAnimation.load(Data(count: LottieLimits.maxBytes + 1))) { XCTAssertEqual($0 as? LottieError, .tooLarge) }
    }

    func testMalformed() {
        let good = Self.file([Self.layer([Self.rect(0, 0, 10, 10), Self.fill(Self.red)])])
        for bad in [Data(), Data("{".utf8), Data("[]".utf8), Data("{}".utf8), Data([0x1f, 0x8b, 8, 0, 0]), good.prefix(good.count / 2), Data("null".utf8),
                    Data([0x50, 0x4b, 3, 4, 0, 0, 0]), Data([0x1f, 0x8b] + [UInt8](repeating: 0xff, count: 60)),
                    Data(String(repeating: "[", count: 1_000_000).utf8), Self.file([]), Self.file([[:]]),
                    Self.file([Self.layer([])], assets: [], ["w": 0]), Self.file([Self.layer([])], assets: [], ["w": 1e9]),
                    Self.file([Self.layer([])], assets: [], ["fr": 0]), Self.file([Self.layer([])], assets: [], ["op": -4]),
                    Self.file([Self.layer([])], assets: [], ["layers": "x"])] {
            XCTAssertThrowsError(try LottieAnimation.load(bad), String(decoding: bad.prefix(40), as: UTF8.self))
        }
    }

    /// Falsche Arten und Unsinn an jeder Stelle: Es gibt ein Bild oder einen Fehler, aber keinen Absturz.
    func testJunkValuesNeverCrash() throws {
        let line: J = ["ty": "st", "c": Self.fixed([0, 0, 1, 1]), "o": Self.fixed(80), "w": Self.keys([(0, 2), (60, 9)]), "lc": 2, "lj": 1, "ml": 4,
                       "d": [["n": "d", "v": Self.fixed(4)] as J]]
        let layers: [J] = [
            Self.layer([Self.rect(0, 0, 10, 10), Self.fill(Self.white)], ["td": 1]),
            Self.layer([Self.group([Self.rect(5, 5, 60, 60), ["ty": "el", "p": Self.fixed([50, 50]), "s": Self.keys([(0, [10, 10]), (60, [90, 90])])],
                                    ["ty": "sr", "sy": 1, "pt": Self.fixed(5), "p": Self.fixed([50, 50]), "r": Self.fixed(0), "ir": Self.fixed(10),
                                     "is": Self.fixed(0), "or": Self.fixed(30), "os": Self.fixed(20)],
                                    ["ty": "rd", "r": Self.fixed(4)], ["ty": "tm", "s": Self.fixed(10), "e": Self.fixed(80), "o": Self.fixed(30), "m": 2],
                                    Self.fill(Self.red), line, ["ty": "mm", "mm": 2]]),
                        ["ty": "rp", "c": Self.fixed(3), "o": Self.fixed(0), "tr": Self.transform(p: [10, 0])]],
                       ks: Self.transform(p: Self.keys([(0, [0, 0]), (60, [10, 10])]), r: Self.keys([(0, 0), (60, 90)])),
                       ["tt": 1, "ind": 4, "parent": 5, "masksProperties": [["mode": "a", "pt": Self.box(0, 0, 90, 90), "o": Self.fixed(60)] as J]]),
            ["ty": 0, "refId": "c", "w": 100, "h": 100, "ip": 0, "op": 60, "st": 0, "ind": 5, "ks": Self.transform(), "tm": Self.keys([(0, 0), (60, 2)])],
        ]
        let root = try XCTUnwrap(JSONSerialization.jsonObject(with: Self.file(layers, assets: [["id": "c", "layers": [Self.layer([Self.rect(0, 0, 9, 9), line])]]])) as? J)
        let junk: [Any] = [NSNull(), "x", -1, 1e308, -1e308, 0, 1e-300, [Any](), J(), [1e308, -1e308, 1e308], true, [["t": 0] as J, ["t": 0] as J], [["t": 5, "s": "?"] as J]]
        var n = 0
        /// Ersetzt der Reihe nach jeden Wert im Baum.
        func mutate(_ v: Any, _ put: (Any) -> Any) {
            for j in junk {
                n += 1
                guard n % 7 == 0, JSONSerialization.isValidJSONObject(put(j)), let data = try? JSONSerialization.data(withJSONObject: put(j)) else { continue }
                if let a = try? LottieAnimation.load(data) {
                    _ = LottieRenderer.image(a, frame: 17, maxPixel: 24)
                }
            }
            if let o = v as? J {
                for (k, inner) in o {
                    mutate(inner) { x in
                        var c = o
                        c[k] = x
                        return put(c)
                    }
                }
            } else if let list = v as? [Any] {
                for (i, inner) in list.enumerated() {
                    mutate(inner) { x in
                        var c = list
                        c[i] = x
                        return put(c)
                    }
                }
            }
        }
        mutate(root) { $0 }
        XCTAssertGreaterThan(n, 1000)
    }

    func testCyclesAndLimits() throws {
        // Komposition, die sich selbst enthält; Eltern und Matten im Kreis.
        let loop: J = ["ty": 0, "refId": "a", "w": 100, "h": 100, "ip": 0, "op": 60, "st": 0, "ks": Self.transform()]
        let dot = Self.layer([Self.rect(0, 0, 20, 20), Self.fill(Self.red)])
        let own = try draw(Self.file([loop, dot], assets: [["id": "a", "layers": [loop, dot]]]))
        assertColor(own, 10, 10, r)
        var a = dot, b = dot
        a.merge(["ind": 1, "parent": 2, "tt": 1, "tp": 2]) { $1 }
        b.merge(["ind": 2, "parent": 1, "tt": 1, "tp": 1]) { $1 }
        _ = try? draw(Self.file([a, b, dot]))
        // Verdoppelung über 30 Stufen (2^30 Ebenen): gekappt.
        var assets: [J] = [["id": "0", "layers": [dot]]]
        for i in 1...30 {
            var up = loop
            up["refId"] = "\(i - 1)"
            assets.append(["id": "\(i)", "layers": [up, up]])
        }
        var top = loop
        top["refId"] = "30"
        let deep = try LottieAnimation.load(Self.file([top, dot], assets: assets))
        XCTAssert(deep.incomplete)
        XCTAssertLessThanOrEqual(deep.root.expanded, LottieLimits.maxExpandedLayers)
        XCTAssertNotNil(LottieRenderer.image(deep, frame: 0, maxPixel: 50))
        // Lange Kette von Kompositionen (kein Stapelüberlauf), tiefe Gruppen, viele Ebenen.
        var chain: [J] = []
        for i in 0..<20_000 { chain.append(["id": "\(i)", "layers": [["ty": 0, "refId": "\(i + 1)"] as J]]) }
        XCTAssertNotNil(try LottieAnimation.load(Self.file([["ty": 0, "refId": "0", "ks": J()], dot], assets: chain)))
        var nested = Self.rect(0, 0, 10, 10)
        for _ in 0..<100 { nested = ["ty": "gr", "it": [nested]] }
        XCTAssert(try LottieAnimation.load(Self.file([Self.layer([nested, Self.fill(Self.red)])])).incomplete)
        let many = try LottieAnimation.load(Self.file([dot] + Array(repeating: ["ty": 3] as J, count: 5000), assets: []))
        XCTAssertEqual(many.root.layers.count, LottieLimits.maxLayers)
    }

    /// Ineinander geschachtelte Wiederholer (200^4 Kopien) und Tausende Flächen: Das Bild kommt trotzdem in kurzer Zeit.
    func testCostIsBounded() throws {
        let rp: J = ["ty": "rp", "c": Self.fixed(100_000), "o": Self.fixed(0), "tr": Self.transform(p: [1, 0])]
        let bomb = Self.file([Self.layer([Self.rect(0, 0, 50, 50), Self.fill(Self.red), rp, rp, rp, rp])])
        let flood = Self.file([Self.layer((0..<8000).flatMap { _ in [Self.rect(0, 0, 100, 100), Self.fill(Self.red, o: 1)] })])
        for data in [bomb, flood] where data.count <= LottieLimits.maxBytes {
            let a = try LottieAnimation.load(data)
            let start = Date()
            XCTAssertNotNil(LottieRenderer.image(a, frame: 0, maxPixel: 480))
            XCTAssertLessThan(Date().timeIntervalSince(start), 10)
        }
        // Dauer und Bildrate begrenzt.
        let long = try LottieAnimation.load(Self.file([Self.layer([Self.rect(0, 0, 1, 1), Self.fill(Self.red)])], assets: [], ["fr": 1e6, "op": 1e12]))
        XCTAssertLessThanOrEqual(long.duration, LottieLimits.maxSeconds)
        XCTAssertLessThanOrEqual(long.frameRate, LottieLimits.maxFrameRate)
    }

    /// Zum Einschätzen: Zeit je Bild eines Balls in Chatgröße (nur Ausgabe).
    func testSpeedOfBall() throws {
        let a = try LottieAnimation.load(Self.ball())
        let start = Date()
        for i in 0..<60 { _ = LottieRenderer.image(a, frame: Double(i), maxPixel: 480) }
        print("Lottie: \(String(format: "%.2f", Date().timeIntervalSince(start) / 60 * 1000)) ms je Bild")
    }
}
