import XCTest
@testable import MeshUpCore

/// Bildschirm teilen und Zoom im Videoanruf (Calls/CallManager+Screen.swift): zwei Kerne im WLAN über die Loopback-Adresse.
/// Beim Teilen geht das Bild mit VideoProfile.screen und FLAG_SCREEN – auch bei verdecktem Anrufbildschirm.
final class ScreenShareCallTests: XCTestCase {
    private final class Frames: @unchecked Sendable {
        private let lock = NSLock()
        private var list = [VideoFrame]()
        func add(_ f: VideoFrame) { lock.withLock { list.append(f) } }
        var all: [VideoFrame] { lock.withLock { list } }
    }

    private func peer(_ name: String) async throws -> Messenger {
        var config = MessengerConfiguration(databasePath: nil, nodes: [], allowLocalNodes: true, lanEnabled: true)
        config.lanPort = 0
        config.lanBonjour = false
        let m = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config)
        await m.setProfileName(name)
        await m.start()
        return m
    }

    func testScreenShareSendsScreenFramesWithItsProfileAndZoomResetsOnSwitch() async throws {
        let a = try await peer("Ada"), b = try await peer("Bob")
        defer { Task { await a.stop(); await b.stop() } }
        try await a.addContact(await b.contactCard())
        try await b.addContact(await a.contactCard())
        var port: UInt16?
        try await eventually("Port") {
            port = await a.lanPort()
            return port != nil
        }
        let connected = await b.connect(address: "127.0.0.1:\(port!)", remember: false)
        XCTAssertTrue(connected)
        try await eventually("verbunden") { await a.connectionStatus().linked.contains(b.myKey) }

        _ = try await a.callManager.startCall(b.myKey, video: true)
        try await eventually("klingelt bei Bob") { await b.callManager.state?.phase == .incoming }
        await b.callManager.accept()
        try await eventually("Anruf steht") {
            let pa = await a.callManager.state?.phase, pb = await b.callManager.state?.phase
            return pa == .connected && pb == .connected
        }
        let frames = Frames()
        b.callManager.media.setVideoSink { _, f in frames.add(f) }
        await b.callManager.setUiVisible(true)
        // Anrufbildschirm verdeckt: die Kamera sendet nicht.
        await a.callManager.setUiVisible(false)
        XCTAssertNil(a.callManager.media.videoTick().profile)

        await a.callManager.setScreenSharing(true)
        let sharingState = await a.callManager.state
        let sharing = try XCTUnwrap(sharingState)
        XCTAssertTrue(sharing.screenSharing)
        XCTAssertFalse(sharing.cameraWanted, "beim Teilen läuft die Kamera nicht")
        let camera = try XCTUnwrap(VideoProfile.forTransport(.lan))
        XCTAssertEqual(a.callManager.media.videoTick().profile, VideoProfile.screen(camera))
        try await eventually("Bob sieht ein Bild") { await b.callManager.state?.remoteCameraOn == true }
        let (w, h) = VideoProfile.screenSize(width: 1179, height: 2556, longSide: VideoProfile.screen(camera).width)
        try await eventually("Bildschirm bei Bob", timeout: 10) {
            if frames.all.isEmpty {
                _ = a.callManager.media.sendVideo(data: Data(repeating: 7, count: 5000), config: Data([0, 0, 0, 1, 0x67]), keyframe: true, rotation: 0,
                                                  width: w, height: h, screen: true)
            }
            return !frames.all.isEmpty
        }
        let got = try XCTUnwrap(frames.all.first)
        XCTAssertTrue(got.screen)
        XCTAssertEqual([got.width, got.height], [w, h])

        // Teilen vorbei, Anrufbildschirm weiter verdeckt: nichts mehr hinaus.
        await a.callManager.setScreenSharing(false)
        XCTAssertNil(a.callManager.media.videoTick().profile)
        try await eventually("Bob: kein Bild mehr") { await b.callManager.state?.remoteCameraOn == false }

        // Zoom: Stufen der Kamera, Wahl, beim Wechsel der Kamera zurück auf 1×.
        await a.callManager.onZoomSteps([0.5, 1, 2, 3])
        await a.callManager.setZoom(3)
        var state = await a.callManager.state
        var s = try XCTUnwrap(state)
        XCTAssertEqual(s.zoom, 3)
        XCTAssertEqual(s.zoomSteps, [0.5, 1, 2, 3])
        await a.callManager.switchCamera()
        state = await a.callManager.state
        s = try XCTUnwrap(state)
        XCTAssertEqual(s.zoom, 1)
        XCTAssertEqual(s.zoomSteps, [])
        XCTAssertFalse(s.frontCamera)
        await a.callManager.hangUp()
    }

    func testVoiceCallCannotShareTheScreen() async throws {
        let a = try await peer("Ada"), b = try await peer("Bob")
        defer { Task { await a.stop(); await b.stop() } }
        try await a.addContact(await b.contactCard())
        try await b.addContact(await a.contactCard())
        var port: UInt16?
        try await eventually("Port") {
            port = await a.lanPort()
            return port != nil
        }
        _ = await b.connect(address: "127.0.0.1:\(port!)", remember: false)
        try await eventually("verbunden") { await a.connectionStatus().linked.contains(b.myKey) }
        _ = try await a.callManager.startCall(b.myKey)
        try await eventually("Anruf") { await a.callManager.state != nil }
        await a.callManager.setScreenSharing(true)
        let s = await a.callManager.state
        XCTAssertEqual(s?.screenSharing, false)
        await a.callManager.hangUp()
    }
}
