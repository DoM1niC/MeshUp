@testable import MeshUpCore
import XCTest

/// Videonotizen im Chat: Größe des Kreises und welche gerade stumm läuft (VideoNotesTest.kt der App).
final class VideoNotesTests: XCTestCase {
    typealias Seen = VideoNotes.Seen

    func testShare() {
        func share(_ offset: Double, _ size: Double, _ end: Double) -> Double { VideoNotes.share(offset: offset, size: size, viewportStart: 0, viewportEnd: end) }
        XCTAssertEqual(share(100, 300, 1000), 1)
        XCTAssertEqual(share(-150, 300, 1000), 0.5, accuracy: 0.0001)
        XCTAssertEqual(share(925, 300, 1000), 0.25, accuracy: 0.0001)
        XCTAssertEqual(share(1200, 300, 1000), 0)
        XCTAssertEqual(share(0, 0, 1000), 0)
        // Höher als die Liste: ganz im Bild, soweit es passt, zählt voll.
        XCTAssertEqual(share(-100, 600, 400), 1)
        XCTAssertEqual(share(200, 600, 400), 0.5, accuracy: 0.0001)
    }

    func testAutoplay() {
        let seen = [Seen(id: "neu", share: 0.8), Seen(id: "alt", share: 1), Seen(id: "halb", share: 0.5)]
        XCTAssertEqual(VideoNotes.autoplay(seen, scrolling: false), "alt")
        XCTAssertNil(VideoNotes.autoplay(seen, scrolling: true))
        XCTAssertEqual(VideoNotes.autoplay([Seen(id: "a", share: 1), Seen(id: "b", share: 1)], scrolling: false), "a")
        XCTAssertNil(VideoNotes.autoplay([Seen(id: "a", share: 0.7)], scrolling: false))
        XCTAssertNil(VideoNotes.autoplay([], scrolling: false))
        XCTAssertEqual(VideoNotes.visible([Seen(id: "a", share: 0.3), Seen(id: "b", share: 0.1)]), ["a"])
    }

    func testDiameter() {
        XCTAssertEqual(VideoNotes.diameter(width: 411, height: 891), 0.68 * 411, accuracy: 0.01)
        XCTAssertEqual(VideoNotes.diameter(width: 891, height: 411), 0.5 * 411, accuracy: 0.01)
        XCTAssertEqual(VideoNotes.diameter(width: 1280, height: 1200), VideoNotes.maxDiameter)
        XCTAssertEqual(VideoNotes.diameter(width: 200, height: 300), VideoNotes.minDiameter)
    }

    func testClockAndRing() {
        XCTAssertEqual(VideoNotes.clockMs(loud: false, positionMs: 1200, durationMs: 5000), 5000)
        XCTAssertEqual(VideoNotes.clockMs(loud: true, positionMs: 1200, durationMs: 5000), 1200)
        XCTAssertEqual(VideoNotes.progress(positionMs: 1200, durationMs: 5000), 0.24, accuracy: 0.0001)
        XCTAssertEqual(VideoNotes.progress(positionMs: 1200, durationMs: 0), 0)
        XCTAssertEqual(VideoNotes.progress(positionMs: 9000, durationMs: 5000), 1)
    }

    func testAudioTypeLabel() {
        XCTAssertEqual(AudioTypes.label(name: "Lied.mp3", mime: "audio/mpeg"), "MP3")
        XCTAssertEqual(AudioTypes.label(name: "Lied", mime: "audio/flac; q=1"), "FLAC")
        XCTAssertEqual(AudioTypes.label(name: "Lied.xyz", mime: "audio/unbekannt"), "XYZ")
        XCTAssertEqual(AudioTypes.label(name: "Lied", mime: "audio/unbekannt"), "AUDIO")
    }
}
