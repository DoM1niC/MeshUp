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
}
