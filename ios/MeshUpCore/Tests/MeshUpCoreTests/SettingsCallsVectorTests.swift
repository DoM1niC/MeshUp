import XCTest
@testable import MeshUpCore

/// Einstellungen und Anrufe wie die App (Vectors/kotlin-settingscalls.json aus IosSettingsCallsVectorsTest.kt): Standard-
/// Nachrichtendauer im Abgleich eigener Geräte, die Auswahl der Dauern und der App-Sperre.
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

    func testAppLockDelaysMatchTheApp() throws {
        XCTAssertEqual(try numbers("lockAfterOptions"), AppLockPolicy.options)
    }
}
