import XCTest
@testable import MeshUpCore

/// Einstellungen und Anrufe wie die App (Vectors/kotlin-settingscalls.json aus IosSettingsCallsVectorsTest.kt): Standard-
/// Nachrichtendauer im Abgleich eigener Geräte, die Auswahl der Dauern und der App-Sperre, die Profile beim Teilen des
/// Bildschirms.
final class SettingsCallsVectorTests: XCTestCase {
    private var vectors: [String: Any] {
        get throws { try Repo.json("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-settingscalls.json") }
    }

    private func numbers(_ key: String) throws -> [Int64] {
        try XCTUnwrap(vectors[key] as? [NSNumber]).map(\.int64Value)
    }

    func testDefaultTimerNameAndOptionsMatchTheApp() throws {
        XCTAssertEqual(try vectors.str("defaultTimerKey"), AccountSync.defaultTimer)
        XCTAssertEqual(try numbers("timerOptions"), DefaultTimer.options)
        XCTAssertEqual(DefaultTimer.maxMs, try numbers("timerOptions").max())
    }

    func testDefaultTimerEncodesLikeTheApp() throws {
        for v in try vectors.list("timerEncode") {
            let store = try Store(path: nil)
            let ms = v.int("ms")
            store.setSetting(DefaultTimer.setting, ms > 0 ? String(ms) : nil)
            XCTAssertEqual(AccountSync.encode(store, AccountSync.defaultTimer), v.str("value"), "\(ms)")
        }
    }

    /// Was die App verwirft (null), lässt auch iOS liegen – die Einstellung bleibt dann, wie sie war.
    func testDefaultTimerDecodesLikeTheApp() throws {
        for v in try vectors.list("timerDecode") {
            let store = try Store(path: nil)
            store.setSetting(DefaultTimer.setting, "42")
            let value = v.str("value")
            let accepted = AccountSync.decode(store, AccountSync.defaultTimer, value)
            if let ms = v["ms"] as? NSNumber {
                XCTAssertTrue(accepted, "„\(value)“")
                XCTAssertEqual(AccountSync.encode(store, AccountSync.defaultTimer), String(ms.int64Value), "„\(value)“")
            } else {
                XCTAssertFalse(accepted, "„\(value)“")
                XCTAssertEqual(store.setting(DefaultTimer.setting), "42", "„\(value)“")
            }
        }
    }

    func testScreenProfilesMatchTheApp() throws {
        let cameras: [String: VideoProfile?] = Dictionary(uniqueKeysWithValues: [VideoProfile.low, VideoProfile.medium, VideoProfile.high].flatMap { q in [
            ("lan-\(q)", VideoProfile.forTransport(.lan, quality: q)),
            ("relay-\(q)", VideoProfile.forTransport(.relay, quality: q)),
            ("net-\(q)", VideoProfile.forNetCall(.relay, quality: q)),
            ("group-lan-\(q)", VideoProfile.forGroup([.lan], quality: q)),
            ("group-relay-\(q)", VideoProfile.forGroup([.relay], quality: q)),
        ] })
        func profile(_ d: [String: Any]) -> VideoProfile {
            VideoProfile(width: Int(d.int("width")), height: Int(d.int("height")), fps: Int(d.int("fps")), bitrate: Int(d.int("bitrate")),
                         maxPacket: Int(d.int("maxPacket")))
        }
        let list = try vectors.list("screenProfiles")
        XCTAssertEqual(Set(list.map { $0.str("name") }), Set(cameras.keys))
        for v in list {
            let name = v.str("name")
            let camera = try XCTUnwrap(cameras[name] ?? nil, name)
            XCTAssertEqual(camera, profile(v.dict("camera")), "\(name): Kamera")
            XCTAssertEqual(VideoProfile.screen(camera), profile(v.dict("screen")), "\(name): Bildschirm")
        }
        for v in try vectors.list("screenSizes") {
            let size = VideoProfile.screenSize(width: Int(v.int("width")), height: Int(v.int("height")), longSide: Int(v.int("longSide")))
            XCTAssertEqual([size.width, size.height], [Int(v.dict("size").int("width")), Int(v.dict("size").int("height"))], "\(v)")
        }
    }

    func testAppLockDelaysMatchTheApp() throws {
        XCTAssertEqual(try numbers("lockAfterOptions"), AppLockPolicy.options)
    }
}
