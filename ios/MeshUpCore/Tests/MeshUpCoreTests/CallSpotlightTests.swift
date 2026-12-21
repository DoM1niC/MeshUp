import XCTest
@testable import MeshUpCore

/// „Groß anzeigen“ im Gruppen-Videoanruf (Calls/CallSpotlight.swift) – wie der Spotlight in GroupCallScreen der App.
final class CallSpotlightTests: XCTestCase {
    func testTapShowsBigAndTapAgainGoesBack() {
        var s = CallSpotlight()
        s.toggle("a", camera: true, inCall: 2)
        XCTAssertEqual(s.key, "a")
        s.toggle("b", camera: true, inCall: 2)
        XCTAssertEqual(s.key, "b")
        s.toggle("b", camera: true, inCall: 2)
        XCTAssertNil(s.key)
    }

    func testOnlyWithPictureAndFromThreeTiles() {
        var s = CallSpotlight()
        s.toggle("a", camera: false, inCall: 2)
        XCTAssertNil(s.key, "ohne Bild nichts groß")
        s.toggle("a", camera: true, inCall: 1)
        XCTAssertNil(s.key, "zu zweit zeigt das Raster beide groß")
        XCTAssertFalse(CallSpotlight.available(inCall: 1))
        XCTAssertTrue(CallSpotlight.available(inCall: 2))
    }

    func testBackToTheGridWhenGoneOrCameraOff() {
        var s = CallSpotlight()
        s.toggle("a", camera: true, inCall: 2)
        s.update(cameras: ["a": true, "b": false], sharing: [])
        XCTAssertEqual(s.key, "a")
        s.update(cameras: ["a": false, "b": false], sharing: [])
        XCTAssertNil(s.key, "Kamera aus")
        s.toggle("a", camera: true, inCall: 2)
        s.update(cameras: ["a": true], sharing: [])
        XCTAssertNil(s.key, "nur noch zu zweit")
        s.toggle("b", camera: true, inCall: 2)
        s.update(cameras: ["a": true, "c": true], sharing: [])
        XCTAssertNil(s.key, "gegangen")
    }

    func testSharedScreenEndsTheSpotlight() {
        var s = CallSpotlight()
        s.toggle("a", camera: true, inCall: 2)
        s.update(cameras: ["a": true, "b": true], sharing: ["a"])
        XCTAssertEqual(s.key, "a")
        // Teilen vorbei – die Kamera läuft weiter, trotzdem zurück ins Raster.
        s.update(cameras: ["a": true, "b": true], sharing: [])
        XCTAssertNil(s.key)
        // Ohne Teilen gewählt: bleibt, solange die Kamera läuft.
        s.toggle("b", camera: true, inCall: 2)
        s.update(cameras: ["a": true, "b": true], sharing: [])
        XCTAssertEqual(s.key, "b")
    }
}
