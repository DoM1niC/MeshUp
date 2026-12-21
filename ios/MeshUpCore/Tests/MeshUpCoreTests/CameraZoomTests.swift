import XCTest
@testable import MeshUpCore

/// Zoom der eigenen Kamera (Calls/CameraZoom.swift) – die Fälle aus CameraZoomTest.kt der App, dazu die virtuelle Kamera von iOS.
final class CameraZoomTests: XCTestCase {
    // A063 hinten: Hauptkamera, Weitwinkel als eigene Kamera, dazu eine „logische“ Kamera ohne Zoombereich.
    private let a063Back = [Lens(id: 0, base: 1, min: 1, max: 8), Lens(id: 2, base: 0.603, min: 1, max: 8), Lens(id: 3, base: 1, min: 1, max: 1)]
    // Pixel hinten: eine Kamera, die über ihren Zoombereich selbst zwischen Weitwinkel, Haupt- und Telekamera umschaltet.
    private let pixelBack = [Lens(id: 0, base: 1, min: 0.5, max: 30)]

    private func picked(_ lenses: [Lens], _ zoom: Float) -> [Float]? {
        CameraZoom.pick(lenses, zoom: zoom).map { [Float($0.lens.id), $0.zoom] }
    }

    func testSeparateWideLensBecomesStep() {
        let lenses = CameraZoom.lenses(a063Back)
        // Die logische Kamera ohne Zoombereich zeigt dasselbe wie die Hauptkamera – diese bleibt.
        XCTAssertEqual(lenses.map(\.id), [2, 0])
        XCTAssertEqual(CameraZoom.steps(lenses), [0.603, 1, 2])
    }

    func testPickPrefersOpticsOverCrop() throws {
        let lenses = CameraZoom.lenses(a063Back)
        XCTAssertEqual(picked(lenses, 0.603), [2, 1])
        // Ab 1× die Hauptkamera – nicht das Weitwinkel mit Ausschnitt.
        XCTAssertEqual(picked(lenses, 1), [0, 1])
        XCTAssertEqual(picked(lenses, 2), [0, 2])
        // Zwischen den Objektiven: das Weitwinkel, etwas hineingezoomt.
        let between = try XCTUnwrap(CameraZoom.pick(lenses, zoom: 0.8))
        XCTAssertEqual(between.lens.id, 2)
        XCTAssertEqual(between.zoom, 0.8 / 0.603, accuracy: 0.001)
        // Außerhalb: so weit es geht.
        XCTAssertEqual(picked(lenses, 0.3), [2, 1])
        XCTAssertEqual(picked(lenses, 20), [0, 8])
        XCTAssertNil(CameraZoom.pick([], zoom: 1))
    }

    func testOneCameraSwitchingLensesItself() {
        let lenses = CameraZoom.lenses(pixelBack)
        // Weitwinkel (kleinster Zoom), Hauptkamera, 2× als Ausschnitt und das Tele, das die Kamera selbst einschaltet.
        XCTAssertEqual(CameraZoom.steps(lenses, optical: [0.5, 1, 5]), [0.5, 1, 2, 5])
        XCTAssertEqual(picked(lenses, 0.5), [0, 0.5])
        XCTAssertEqual(picked(lenses, 5), [0, 5])
        // Ein Tele jenseits der Grenze für Anrufe gibt keine Stufe.
        XCTAssertEqual(CameraZoom.steps(lenses, optical: [12]), [0.5, 1, 2])
    }

    func testFrontCameraWithWideAngle() {
        // Vorn mit Weitwinkel im Zoombereich (wie bei Pixel): „0,7×“ und „1×“, dazu der Ausschnitt.
        XCTAssertEqual(CameraZoom.steps(CameraZoom.lenses([Lens(id: 1, base: 1, min: 0.7, max: 6)])), [0.7, 1, 2])
        // Eine Kamera ganz ohne Zoom: nichts zu wählen.
        XCTAssertEqual(CameraZoom.steps(CameraZoom.lenses([Lens(id: 1, base: 1, min: 1, max: 1)])), [])
        XCTAssertEqual(CameraZoom.steps([]), [])
    }

    func testStepsStayApart() {
        // Ein Tele bei 1,9× und der Ausschnitt 2× wären fast dasselbe: Es bleibt, was näher an der Hauptkamera liegt.
        XCTAssertEqual(CameraZoom.steps([Lens(id: 0, base: 1, min: 1, max: 8)], optical: [1.9]), [1, 1.9])
        // Dicht an der Hauptkamera bleibt „1×“.
        XCTAssertEqual(CameraZoom.steps([Lens(id: 0, base: 1, min: 1, max: 8)], optical: [1.04, 0.97]), [1, 2])
    }

    func testBrokenValuesAreIgnored() {
        let lenses = CameraZoom.lenses([Lens(id: 0, base: 1, min: 1, max: 4), Lens(id: 1, base: 0, min: 1, max: 4),
                                        Lens(id: 2, base: .nan, min: 1, max: 4), Lens(id: 3, base: 0.5, min: 2, max: 1)])
        XCTAssertEqual(lenses.map(\.id), [0])
    }

    func testNearestStepByRatio() {
        let steps: [Float] = [0.5, 1, 2, 5]
        XCTAssertEqual(CameraZoom.nearest(steps, zoom: 1.3), 1)
        XCTAssertEqual(CameraZoom.nearest(steps, zoom: 1.6), 2)
        XCTAssertEqual(CameraZoom.nearest(steps, zoom: 0.6), 0.5)
        XCTAssertEqual(CameraZoom.nearest(steps, zoom: 9), 5)
        XCTAssertNil(CameraZoom.nearest([], zoom: 1))
    }

    func testLabels() {
        let de = Locale(identifier: "de_DE")
        XCTAssertEqual(CameraZoom.label(0.603, locale: de), "0,6×")
        XCTAssertEqual(CameraZoom.label(0.5, locale: Locale(identifier: "en_US")), "0.5×")
        XCTAssertEqual(CameraZoom.label(1, locale: de), "1×")
        XCTAssertEqual(CameraZoom.label(2, locale: de), "2×")
        // Ein Tele mit 4,9-fachem Ausschnitt heißt wie in der Kamera-App „5×“.
        XCTAssertEqual(CameraZoom.label(4.9, locale: de), "5×")
        XCTAssertEqual(CameraZoom.label(2.5, locale: de), "2,5×")
    }

    /// iPhone Pro hinten (builtInTripleCamera): videoZoomFactor 1 = Ultraweitwinkel, ab 2 die Hauptkamera, ab 6 das 3×-Tele.
    func testTripleCameraOfAnIPhone() throws {
        let v = CameraZoom.virtualDevice(minFactor: 1, maxFactor: 123, mainFactor: 2, switchOver: [2, 6])
        let lenses = CameraZoom.lenses([v.lens])
        XCTAssertEqual(CameraZoom.steps(lenses, optical: v.optical), [0.5, 1, 2, 3])
        // Zurück auf den Zoom der Kamera: × Hauptkamera.
        let pick = try XCTUnwrap(CameraZoom.pick(lenses, zoom: 3))
        XCTAssertEqual(pick.zoom * 2, 6)
        XCTAssertEqual(try XCTUnwrap(CameraZoom.pick(lenses, zoom: 1)).zoom * 2, 2)
        // Vorn ohne Weitwinkel: Hauptkamera und Ausschnitt.
        let front = CameraZoom.virtualDevice(minFactor: 1, maxFactor: 16, mainFactor: 1, switchOver: [])
        XCTAssertEqual(CameraZoom.steps(CameraZoom.lenses([front.lens]), optical: front.optical), [1, 2])
    }
}
