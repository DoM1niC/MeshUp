import XCTest
@testable import MeshUpCore

/// Regeln der eigenen Kamera (CameraModesTest der App).
final class CameraModesTests: XCTestCase {
    func testModesPerPlace() {
        XCTAssertEqual(CameraModes.forChat(videos: true, notes: true), [.video, .photo, .videoNote])
        XCTAssertEqual(CameraModes.forChat(videos: true, notes: false), [.video, .photo])
        XCTAssertEqual(CameraModes.forChat(videos: false, notes: true), [.photo])
        XCTAssertEqual(CameraModes.initial([.photo], wanted: .videoNote), .photo)
        XCTAssertEqual(CameraModes.initial(CameraModes.status, wanted: .video), .video)
    }

    func testStepStaysAtTheEdge() {
        let all = CameraModes.forChat(videos: true, notes: true)
        XCTAssertEqual(CameraModes.step(all, from: .photo, by: 1), .videoNote)
        XCTAssertEqual(CameraModes.step(all, from: .videoNote, by: 1), .videoNote)
        XCTAssertEqual(CameraModes.step(all, from: .video, by: -1), .video)
        XCTAssertEqual(CameraModes.step([.photo], from: .video, by: 1), .video)
    }

    func testLight() {
        XCTAssertEqual(CameraModes.light(.photo, front: true, hasFlash: true), .screen)
        XCTAssertEqual(CameraModes.light(.photo, front: false, hasFlash: true), .flash)
        XCTAssertEqual(CameraModes.light(.video, front: false, hasFlash: true), .torch)
        XCTAssertEqual(CameraModes.light(.video, front: false, hasFlash: false), .none)
        XCTAssertEqual(PhotoFlash.off.next.next.next, .off)
    }

    func testClockAndSwipe() {
        XCTAssertEqual(CameraModes.clock(ms: 5_900), "00:05")
        XCTAssertEqual(CameraModes.clock(ms: 3_723_000), "1:02:03")
        XCTAssertEqual(CameraModes.swipe(dx: -80, dy: 10, swipe: 64), 1)
        XCTAssertEqual(CameraModes.swipe(dx: 80, dy: 10, swipe: 64), -1)
        XCTAssertEqual(CameraModes.swipe(dx: 80, dy: 70, swipe: 64), 0)
        XCTAssertEqual(CameraModes.swipe(dx: 20, dy: 0, swipe: 64), 0)
    }
}
