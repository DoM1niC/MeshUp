import XCTest
@testable import MeshUpCore

/// Maske des Sticker-Editors (Stickers/CutoutMask.swift): Pinsel, Motive wählen, Zuschnitt, Drehung – wie CutoutMaskTest.kt.
final class CutoutMaskTests: XCTestCase {
    /// Zwei getrennte Quadrate (links 10×10 ab 5,5, rechts 6×6 ab 30,20) in 50×40.
    private func twoSubjects() -> CutoutMask {
        var m = CutoutMask(width: 50, height: 40)
        for y in 5..<15 { for x in 5..<15 { m.alpha[y * 50 + x] = 255 } }
        for y in 20..<26 { for x in 30..<36 { m.alpha[y * 50 + x] = 255 } }
        return m
    }

    func testEraseAndRestoreWithASoftEdge() {
        var m = CutoutMask.full(width: 40, height: 40)
        m.brush(20, 20, radius: 8, restore: false)
        XCTAssertEqual(m[20, 20], 0)
        XCTAssertEqual(m[0, 0], 255)
        XCTAssert((1...254).contains(m[27, 20]), "Rand \(m[27, 20])")
        m.brush(20, 20, radius: 8, restore: true)
        XCTAssertEqual(m[20, 20], 255)
        // Außerhalb und Unsinn: keine Wirkung, kein Absturz.
        let before = m
        for (x, y, r) in [(-500.0, 5.0, 8.0), (5, 900, 8), (.nan, 5, 8), (5, 5, .infinity), (5, 5, -1), (1e300, 5, 3)] { m.brush(x, y, radius: r, restore: false) }
        m.stroke(from: (.nan, 0), to: (1, 1), radius: 3, restore: false)
        XCTAssertEqual(m, before)
    }

    func testStrokesLeaveNoGaps() {
        var m = CutoutMask.full(width: 100, height: 20)
        m.stroke(from: (5, 10), to: (95, 10), radius: 3, restore: false)
        for x in 5...95 { XCTAssertEqual(m[x, 10], 0, "x=\(x)") }
    }

    func testCountsSubjectsAndKeepsOnlyTheTappedOne() {
        var m = twoSubjects()
        XCTAssertEqual(m.subjectCount(), 2)
        XCTAssert(m.select(32, 22))
        XCTAssertEqual(m[10, 10], 0)
        XCTAssertEqual(m[32, 22], 255)
        XCTAssertEqual(m.subjectCount(), 1)
        XCTAssertEqual(m.bounds()?.x, 30)
        XCTAssertEqual(m.bounds()?.height, 6)
        XCTAssertNil(CutoutMask(width: 4, height: 4).bounds())
    }

    func testATapNextToASubjectStillFindsIt() {
        var m = twoSubjects()
        XCTAssert(m.select(16, 10, reach: 3))
        XCTAssertEqual(m[10, 10], 255)
        XCTAssertEqual(m[32, 22], 0)
        var other = twoSubjects()
        XCTAssertFalse(other.select(45, 2, reach: 2))
        XCTAssertEqual(other, twoSubjects())
    }

    /// Der weiche Rand des gewählten Motivs bleibt, der des anderen nicht.
    func testSelectKeepsTheSoftEdge() {
        var m = twoSubjects()
        m.alpha[4 * 50 + 8] = 60
        m.alpha[19 * 50 + 32] = 60
        XCTAssert(m.select(8, 8))
        XCTAssertEqual(m[8, 4], 60)
        XCTAssertEqual(m[32, 19], 0)
    }

    func testCropAndRotateFollowTheImage() {
        let c = twoSubjects().cropped(x: 30, y: 20, width: 6, height: 6)
        XCTAssertEqual(c.alpha.filter { $0 == 255 }.count, 36)
        let r = CutoutMask(width: 3, height: 2, alpha: [1, 2, 3, 4, 5, 6]).rotated()
        XCTAssertEqual(r.width, 2)
        XCTAssertEqual(r.height, 3)
        // Im Uhrzeigersinn: die linke Spalte (von unten nach oben) wird die oberste Zeile.
        XCTAssertEqual(r.alpha, [4, 1, 5, 2, 6, 3])
    }

    func testUnionTakesTheMaximum() {
        var a = CutoutMask(width: 2, height: 1, alpha: [10, 200])
        a.formUnion(CutoutMask(width: 2, height: 1, alpha: [100, 50]))
        XCTAssertEqual(a.alpha, [100, 200])
    }

    func testHistoryKeepsTheLastTwelve() {
        var h = EditHistory<Int>()
        XCTAssertNil(h.pop())
        for i in 0..<20 { h.push(i) }
        XCTAssertEqual((0..<12).compactMap { _ in h.pop() }, Array((8..<20).reversed()))
        XCTAssert(h.isEmpty)
    }

    // ---------------------------------------------------------------- Bild und Maske zusammen (Stickers/CutoutImage.swift)

    /// Undurchsichtiges Bild, unten rechts ein rotes Viertel, sonst blau.
    private func image(_ w: Int, _ h: Int) throws -> CGImage {
        let c = try XCTUnwrap(CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4, space: CGColorSpace(name: CGColorSpace.sRGB)!,
                                        bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
        c.setFillColor(CGColor(srgbRed: 0, green: 0, blue: 1, alpha: 1))
        c.fill(CGRect(x: 0, y: 0, width: w, height: h))
        c.setFillColor(CGColor(srgbRed: 1, green: 0, blue: 0, alpha: 1))
        c.fill(CGRect(x: w / 2, y: 0, width: w - w / 2, height: h / 2))
        return try XCTUnwrap(c.makeImage())
    }

    /// Bildpunkt von oben links gezählt: r, g, b, a.
    private func pixel(_ image: CGImage, _ x: Int, _ y: Int) throws -> [Int] {
        var data = [UInt8](repeating: 0, count: image.width * image.height * 4)
        try data.withUnsafeMutableBytes { p in
            let c = try XCTUnwrap(CGContext(data: p.baseAddress, width: image.width, height: image.height, bitsPerComponent: 8, bytesPerRow: image.width * 4,
                                            space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
            c.draw(image, in: CGRect(x: 0, y: 0, width: image.width, height: image.height))
        }
        let i = (y * image.width + x) * 4
        return data[i..<i + 4].map(Int.init)
    }

    func testMaskCutsTheImageTheRightWayUp() throws {
        var m = CutoutMask(width: 40, height: 20)
        for y in 10..<20 { for x in 20..<40 { m.alpha[y * 40 + x] = 255 } }
        let cut = try XCTUnwrap(m.applied(to: image(40, 20)))
        XCTAssertEqual(try pixel(cut, 30, 15), [255, 0, 0, 255])
        XCTAssertEqual(try pixel(cut, 5, 5)[3], 0)
        XCTAssertEqual(try pixel(cut, 30, 5)[3], 0)
        // Das fertige Motiv: nur das sichtbare Viertel.
        let motif = try XCTUnwrap(m.motif(of: image(40, 20)))
        XCTAssertEqual([motif.width, motif.height], [20, 10])
        XCTAssertEqual(try pixel(motif, 0, 0), [255, 0, 0, 255])
        XCTAssertNil(CutoutMask(width: 40, height: 20).motif(of: try image(40, 20)))
    }

    /// Bild und Maske bleiben beim Drehen und Zuschneiden deckungsgleich.
    func testCropKeepsImageAndMaskTogether() throws {
        let picture = try image(40, 20)
        var m = CutoutMask(width: 40, height: 20)
        for y in 10..<20 { for x in 20..<40 { m.alpha[y * 40 + x] = 255 } }
        for turns in 0..<4 {
            for crop in [CGRect(x: 0, y: 0, width: 1, height: 1), CGRect(x: 0.25, y: 0.1, width: 0.5, height: 0.8)] {
                let i = try XCTUnwrap(CutoutMask.transformed(picture, turns: turns, crop: crop))
                let t = m.transformed(turns: turns, crop: crop)
                XCTAssertEqual([i.width, i.height], [t.width, t.height], "\(turns) \(crop)")
                for (x, y) in [(1, 1), (t.width - 2, 1), (1, t.height - 2), (t.width - 2, t.height - 2)] {
                    XCTAssertEqual(try pixel(i, x, y)[0] > 128, t[x, y] > 128, "\(turns) \(crop) \(x),\(y)")
                }
            }
        }
        // Gegen den Uhrzeigersinn: unten rechts kommt nach oben rechts.
        let left = m.transformed(turns: 1, crop: CGRect(x: 0, y: 0, width: 1, height: 1))
        XCTAssertEqual([left.width, left.height], [20, 40])
        XCTAssertGreaterThan(left[18, 1], 128)
        XCTAssertEqual(left[1, 1], 0)
        // Unsinniger Ausschnitt: alles bleibt.
        XCTAssertEqual(m.transformed(turns: 0, crop: CGRect(x: 2, y: 2, width: 1, height: 1)), m)
    }

    func testPicksTheSubjectUnderTheFinger() {
        var a = CutoutMask(width: 100, height: 100), b = a
        a.brush(25, 50, radius: 15, restore: true, soft: 0)
        b.brush(75, 50, radius: 15, restore: true, soft: 0)
        XCTAssertEqual(CutoutMask.pick([a, b], 25, 50), 0)
        XCTAssertEqual(CutoutMask.pick([a, b], 75, 50), 1)
        // Knapp daneben zählt noch, weit daneben nicht.
        XCTAssertEqual(CutoutMask.pick([a, b], 57, 50), 1)
        XCTAssertNil(CutoutMask.pick([a, b], 50, 5))
        XCTAssertNil(CutoutMask.pick([], 50, 50))
        XCTAssertEqual(CutoutMask.pick([a, b], 500, -20, reach: 200), 1)
    }
}
