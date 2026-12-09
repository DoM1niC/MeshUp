import Foundation
import XCTest
@testable import MeshUpCore

/// Welche Einstellung „Gruppenanrufe“ nach einem Stand gilt (GroupCallsTest.kt, Format 3 des Gruppenstands). Den Abgleich
/// eigener Geräte (offAfterSync) gibt es auf iOS nicht.
final class GroupCallsTests: XCTestCase {
    func testNewVersionsDecideExplicitly() {
        XCTAssertTrue(GroupCalls.offAfter(calls: false, announce: false, wasOff: false, wasAnnounce: false))
        XCTAssertFalse(GroupCalls.offAfter(calls: true, announce: true, wasOff: true, wasAnnounce: true))
        // Neue Gruppe mit Format 3: wie angegeben.
        XCTAssertFalse(GroupCalls.offAfter(calls: true, announce: true, wasOff: nil, wasAnnounce: nil))
    }

    func testOlderVersionsKeepTheSetting() {
        // Stand ohne `calls` (Format 2 bzw. 1): bleibt, wie es ist.
        XCTAssertTrue(GroupCalls.offAfter(calls: nil, announce: true, wasOff: true, wasAnnounce: true))
        XCTAssertFalse(GroupCalls.offAfter(calls: nil, announce: false, wasOff: false, wasAnnounce: false))
        XCTAssertFalse(GroupCalls.offAfter(calls: nil, announce: nil, wasOff: false, wasAnnounce: true))
        // „Nur Admins senden“ wieder aus lässt Anrufe aus.
        XCTAssertTrue(GroupCalls.offAfter(calls: nil, announce: false, wasOff: true, wasAnnounce: true))
    }

    func testAnnounceSwitchedOnByAnOlderAdminSwitchesCallsOff() {
        XCTAssertTrue(GroupCalls.offAfter(calls: nil, announce: true, wasOff: false, wasAnnounce: false))
        // Neue Ankündigungsgruppe von einer Version mit Format 2: aus wie neue.
        XCTAssertTrue(GroupCalls.offAfter(calls: nil, announce: true, wasOff: nil, wasAnnounce: nil))
        XCTAssertFalse(GroupCalls.offAfter(calls: nil, announce: nil, wasOff: nil, wasAnnounce: nil))
    }

    func testNewGroups() {
        XCTAssertTrue(GroupCalls.offForNew(announce: true))
        XCTAssertFalse(GroupCalls.offForNew(announce: false))
    }
}
