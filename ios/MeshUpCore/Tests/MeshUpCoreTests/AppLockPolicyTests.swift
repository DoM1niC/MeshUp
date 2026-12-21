import XCTest
@testable import MeshUpCore

/// „Automatisch sperren“ (Privacy/AppLockPolicy.swift) – die Fälle aus AppLockTest.kt der App, soweit iOS sie kennt.
final class AppLockPolicyTests: XCTestCase {
    private var now: Int64 = 1_000_000

    func testImmediatelyLocksWhenLeaving() {
        var lock = AppLockPolicy()
        XCTAssertTrue(lock.onBackground(now: now, enabled: true, afterMs: 0))
        now += 1_000
        XCTAssertTrue(lock.onForeground(now: now, enabled: true, afterMs: 0))
    }

    func testAfterOneMinuteOnlyWhenAwayLongEnough() {
        var lock = AppLockPolicy()
        XCTAssertFalse(lock.onBackground(now: now, enabled: true, afterMs: 60_000))
        now += 30_000
        XCTAssertFalse(lock.onForeground(now: now, enabled: true, afterMs: 60_000))
        XCTAssertFalse(lock.onBackground(now: now, enabled: true, afterMs: 60_000))
        now += 61_000
        XCTAssertTrue(lock.onForeground(now: now, enabled: true, afterMs: 60_000))
    }

    func testThirtyMinutes() {
        var lock = AppLockPolicy()
        _ = lock.onBackground(now: now, enabled: true, afterMs: 1_800_000)
        now += 29 * 60_000
        XCTAssertFalse(lock.onForeground(now: now, enabled: true, afterMs: 1_800_000))
        _ = lock.onBackground(now: now, enabled: true, afterMs: 1_800_000)
        now += 30 * 60_000
        XCTAssertTrue(lock.onForeground(now: now, enabled: true, afterMs: 1_800_000))
    }

    func testTurnedOffNeverLocks() {
        var lock = AppLockPolicy()
        XCTAssertFalse(lock.onBackground(now: now, enabled: false, afterMs: 0))
        now += 3_600_000
        XCTAssertFalse(lock.onForeground(now: now, enabled: false, afterMs: 0))
    }

    /// Mehrfaches „aktiv“ ohne Hintergrund dazwischen (etwa nach der Face-ID-Abfrage) zählt nicht als Rückkehr.
    func testForegroundWithoutBackgroundDoesNothing() {
        var lock = AppLockPolicy()
        XCTAssertFalse(lock.onForeground(now: now, enabled: true, afterMs: 0))
        _ = lock.onBackground(now: now, enabled: true, afterMs: 60_000)
        // Ein zweites „Hintergrund“ verschiebt den Beginn nicht.
        now += 40_000
        _ = lock.onBackground(now: now, enabled: true, afterMs: 60_000)
        now += 21_000
        XCTAssertTrue(lock.onForeground(now: now, enabled: true, afterMs: 60_000))
        XCTAssertFalse(lock.onForeground(now: now, enabled: true, afterMs: 60_000))
    }

    func testUnknownDelayCountsAsImmediately() {
        XCTAssertEqual(AppLockPolicy.clamp(5_000), 0)
        XCTAssertEqual(AppLockPolicy.clamp(60_000), 60_000)
        var lock = AppLockPolicy()
        XCTAssertTrue(lock.onBackground(now: now, enabled: true, afterMs: 12_345))
    }
}
