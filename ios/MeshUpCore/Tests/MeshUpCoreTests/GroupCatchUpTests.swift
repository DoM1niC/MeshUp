import Foundation
import XCTest
@testable import MeshUpCore

/// Nachreichen an neue Gruppenmitglieder (GroupCatchUpTest.kt). iOS kennt keine Anrufe als Nachrichtenart; ein Foto ist eine
/// Nachricht mit `hasImage` statt der Art IMAGE.
final class GroupCatchUpTests: XCTestCase {
    private let hour: Int64 = 3_600_000
    private let now: Int64 = 1_800_000_000_000

    private func own(kind: MessageKind = .text, sentAt: Int64? = nil, status: MessageStatus = .delivered, deleted: Bool = false,
                     outgoing: Bool = true) -> ChatMessage {
        let at = sentAt ?? now
        return ChatMessage(id: "m", chat: "g", outgoing: outgoing, kind: kind, text: "Hallo", sentAt: at, receivedAt: at, status: status,
                           read: false, replyTo: nil, expiresAt: 0, edited: false, deleted: deleted)
    }

    func testSinceTheChangeAtTheAdminNothingFromBefore() {
        XCTAssertEqual(GroupCatchUp.since(version: now - hour, now: now), now - hour)
        // Stand aus der Zukunft (Uhr des Admins geht vor): dann eben nichts.
        XCTAssertEqual(GroupCatchUp.since(version: now + 5000, now: now), now + 5000)
    }

    func testAtMostOneDayBackEvenIfTheStateTookLonger() {
        XCTAssertEqual(GroupCatchUp.since(version: now - 3 * 24 * hour, now: now), now - GroupCatchUp.windowMs)
    }

    func testOnlyOwnSentMessages() {
        XCTAssertTrue(GroupCatchUp.eligible(own()))
        XCTAssertTrue(GroupCatchUp.eligible(own(status: .read)), "auch schon gelesene")
        var photo = own()
        photo.hasImage = true
        XCTAssertTrue(GroupCatchUp.eligible(photo), "Foto")
        XCTAssertFalse(GroupCatchUp.eligible(own(outgoing: false)), "fremde")
        XCTAssertFalse(GroupCatchUp.eligible(own(deleted: true)), "gelöscht")
        XCTAssertFalse(GroupCatchUp.eligible(own(sentAt: 0)), "nie gesendet (Vorbereitung gescheitert)")
        XCTAssertFalse(GroupCatchUp.eligible(own(status: .failed)), "fehlgeschlagen – „Erneut senden“ erreicht alle heutigen Mitglieder")
        XCTAssertFalse(GroupCatchUp.eligible(own(kind: .system)), "Hinweis")
    }

    func testOnlyToThoseWhoDoNotHaveItYet() {
        XCTAssertEqual(GroupCatchUp.targets(["cara", "dora"], haveIt: ["anna", "dora"]), ["cara"])
        XCTAssertEqual(GroupCatchUp.targets(["cara", "cara"], haveIt: []), ["cara"])
        XCTAssertTrue(GroupCatchUp.targets(["cara"], haveIt: ["cara"]).isEmpty)
    }
}
