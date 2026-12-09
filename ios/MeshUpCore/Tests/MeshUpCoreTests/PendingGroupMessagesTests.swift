import Foundation
import XCTest
@testable import MeshUpCore

/// Gruppennachrichten, die vor dem passenden Gruppenstand ankommen (PendingGroupMessagesTest.kt): Entscheidung beim Eintreffen
/// (GroupArrival) und Puffer. iOS hat keine Pseudonyme als eigene Identität – der Puffer kennt kein `self`, und der Fall „andere
/// eigene Identität“ beim Übernehmen fehlt; gespeichert wird als JSON statt CBOR.
final class PendingGroupMessagesTests: XCTestCase {
    private typealias Action = GroupArrival.Action
    private typealias Entry = PendingGroupMessages.Entry

    private let day: Int64 = 24 * 3_600_000
    private let now: Int64 = 1_800_000_000_000
    private let group = "11111111-2222-3333-4444-555555555555"
    private let other = "66666666-7777-8888-9999-000000000000"

    private func entry(_ id: String, sender: String = "cara", at: Int64? = nil, groupId: String? = nil, size: Int = 10,
                       quiet: Bool = false) -> Entry {
        Entry(groupId: groupId ?? group, senderKey: sender, messageId: id, payload: Data((0..<size).map { UInt8(truncatingIfNeeded: $0) }),
              receivedAt: at ?? now, quiet: quiet)
    }

    private func ids(_ list: [Entry]) -> [String] { list.map(\.messageId) }

    // ------------------------------------------------------------ Entscheidung beim Eintreffen

    func testOnlyMembersOfAGroupWithValidStateAreStored() {
        XCTAssertEqual(GroupArrival.decide(known: true, ours: true, banned: false, member: true, version: 5, main: true), .store)
        XCTAssertEqual(GroupArrival.decide(known: true, ours: true, banned: false, member: true, version: 5, main: false), .store,
                       "anonym in der Gruppe: genauso")
    }

    func testNewMemberBeforeTheGroupStateIsHeld() {
        // Zurückhalten statt verwerfen oder benachrichtigen.
        XCTAssertEqual(GroupArrival.decide(known: true, ours: true, banned: false, member: false, version: 5, main: true), .hold)
        XCTAssertEqual(GroupArrival.decide(known: true, ours: true, banned: false, member: false, version: 5, main: false), .hold,
                       "auch an ein Pseudonym")
    }

    func testWithoutOwnGroupStateEvenKnownMembersWait() {
        // Nach dem Einladungslink (Version 0) bzw. abgelehnt (-1): Die Mitglieder kennt erst der Stand des Admins.
        XCTAssertEqual(GroupArrival.decide(known: true, ours: true, banned: false, member: false, version: 0, main: true), .hold)
        XCTAssertEqual(GroupArrival.decide(known: true, ours: true, banned: false, member: true, version: 0, main: true), .hold)
        XCTAssertEqual(GroupArrival.decide(known: true, ours: true, banned: false, member: false, version: -1, main: true), .hold)
    }

    func testUnknownGroupMainIdentityWaitsPseudonymNever() {
        // Gerade hinzugefügt, ein anderes Mitglied schreibt schon: kein Platzhalter mit falschem Admin.
        XCTAssertEqual(GroupArrival.decide(known: false, ours: false, banned: false, member: false, version: 0, main: true), .hold)
        XCTAssertEqual(GroupArrival.decide(known: false, ours: false, banned: false, member: false, version: 0, main: false), .drop)
    }

    func testForeignIdentityOrBannedIsDropped() {
        XCTAssertEqual(GroupArrival.decide(known: true, ours: false, banned: false, member: true, version: 5, main: true), .drop,
                       "Gruppe gehört einer anderen eigenen Identität")
        XCTAssertEqual(GroupArrival.decide(known: true, ours: true, banned: true, member: false, version: 5, main: true), .drop)
        XCTAssertEqual(GroupArrival.decide(known: true, ours: true, banned: true, member: true, version: 5, main: true), .drop,
                       "gesperrt schlägt Mitglied")
    }

    // ------------------------------------------------------------ Puffer

    func testTakenOnlyOnceTheSenderIsAMember() {
        var p = PendingGroupMessages()
        XCTAssertTrue(p.add(entry("m1"), now: now))
        XCTAssertTrue(p.add(entry("m2", at: now + 1), now: now + 1))
        XCTAssertTrue(p.take(other, members: ["cara"], banned: [], now: now + 2).isEmpty, "andere Gruppe")
        XCTAssertTrue(p.take(group, members: ["anna", "ben"], banned: [], now: now + 2).isEmpty, "noch kein Mitglied")
        XCTAssertEqual(p.size, 2)
        XCTAssertEqual(ids(p.take(group, members: ["anna", "cara"], banned: [], now: now + 3)), ["m1", "m2"],
                       "in der Reihenfolge des Eintreffens")
        XCTAssertEqual(p.size, 0, "nur einmal")
    }

    func testOnlyConfirmedSendersAreTakenTheOthersKeepWaiting() {
        var p = PendingGroupMessages()
        p.add(entry("c1", sender: "cara"), now: now)
        p.add(entry("d1", sender: "dora"), now: now)
        XCTAssertEqual(ids(p.take(group, members: ["cara"], banned: [], now: now)), ["c1"])
        XCTAssertEqual(ids(p.take(group, members: ["cara", "dora"], banned: [], now: now)), ["d1"])
    }

    func testBannedSenderIsDroppedInsteadOfWaiting() {
        var p = PendingGroupMessages()
        p.add(entry("c1", sender: "cara"), now: now)
        XCTAssertTrue(p.take(group, members: ["anna"], banned: ["cara"], now: now).isEmpty)
        XCTAssertEqual(p.size, 0)
    }

    func testSenderWhoNeverJoinsExpiresAfterFourteenDays() {
        var p = PendingGroupMessages()
        p.add(entry("alt", at: now), now: now)
        p.add(entry("neu", at: now + 10 * day), now: now + 10 * day)
        XCTAssertEqual(PendingGroupMessages.maxAgeMs, 14 * day)
        XCTAssertFalse(p.prune(now: now + 14 * day), "genau 14 Tage: noch da")
        XCTAssertTrue(p.prune(now: now + 14 * day + 1))
        XCTAssertEqual(ids(p.take(group, members: ["cara"], banned: [], now: now + 14 * day + 1)), ["neu"])
    }

    func testSameMessageTwiceIsKeptOnce() {
        var p = PendingGroupMessages()
        p.add(entry("m1", size: 10), now: now)
        p.add(entry("m1", at: now + 5, size: 20), now: now + 5)
        XCTAssertEqual(p.size, 1)
        XCTAssertEqual(p.bytes, 20)
        // Gleiche ID von einem anderen Absender ist eine andere Nachricht.
        p.add(entry("m1", sender: "dora"), now: now + 6)
        XCTAssertEqual(p.size, 2)
    }

    func testAtMostMaxEntriesTheOldestFallOut() {
        var p = PendingGroupMessages(maxEntries: 3, maxPerSender: 10)
        for i in 1...5 { p.add(entry("m\(i)", sender: "s\(i)", at: now + Int64(i)), now: now + Int64(i)) }
        XCTAssertEqual(p.size, 3)
        XCTAssertEqual(ids(p.take(group, members: Set((1...5).map { "s\($0)" }), banned: [], now: now + 10)), ["m3", "m4", "m5"])
    }

    func testPerSenderLimitKeepsOthers() {
        var p = PendingGroupMessages(maxEntries: 10, maxPerSender: 2)
        p.add(entry("b1", sender: "ben"), now: now)
        for i in 1...5 { p.add(entry("x\(i)", sender: "fremd", at: now + Int64(i)), now: now + Int64(i)) }
        XCTAssertEqual(p.size, 3)
        XCTAssertEqual(ids(p.take(group, members: ["ben"], banned: [], now: now + 10)), ["b1"])
        XCTAssertEqual(ids(p.take(group, members: ["fremd"], banned: [], now: now + 10)), ["x4", "x5"],
                       "die neuesten des Vielschreibers bleiben")
    }

    func testPerSenderLimitCountsEachGroupSeparately() {
        var p = PendingGroupMessages(maxEntries: 10, maxPerSender: 1)
        p.add(entry("g1", groupId: group), now: now)
        p.add(entry("g2", groupId: other), now: now)
        XCTAssertEqual(p.size, 2)
    }

    func testAtMostMaxBytesTooLargeNeverOtherwiseTheOldestFallOut() {
        var p = PendingGroupMessages(maxBytes: 100)
        XCTAssertFalse(p.add(entry("riesig", size: 101), now: now), "allein zu groß")
        XCTAssertEqual(p.size, 0)
        p.add(entry("a", at: now, size: 40), now: now)
        p.add(entry("b", at: now + 1, size: 40), now: now + 1)
        p.add(entry("c", at: now + 2, size: 40), now: now + 2)
        XCTAssertEqual(p.bytes, 80)
        XCTAssertEqual(ids(p.take(group, members: ["cara"], banned: [], now: now + 3)), ["b", "c"])
    }

    func testDeletedBeforeTakingNeverArrives() {
        var p = PendingGroupMessages()
        p.add(entry("m1"), now: now)
        p.add(entry("m2"), now: now)
        XCTAssertFalse(p.remove(senderKey: "dora", messageIds: ["m1"]), "nur der Absender selbst")
        XCTAssertTrue(p.remove(senderKey: "cara", messageIds: ["m1", "unbekannt"]))
        XCTAssertFalse(p.remove(senderKey: "cara", messageIds: []))
        XCTAssertEqual(ids(p.take(group, members: ["cara"], banned: [], now: now)), ["m2"])
    }

    func testNotifiesOnlyWhatIsFreshAndNotDeliveredLate() {
        let window = PendingGroupMessages.notifyWindowMs
        XCTAssertTrue(PendingGroupMessages.notifies(entry("m", at: now), now: now))
        XCTAssertTrue(PendingGroupMessages.notifies(entry("m", at: now), now: now + window), "genau an der Grenze")
        XCTAssertFalse(PendingGroupMessages.notifies(entry("m", at: now), now: now + window + 1), "zu lange gewartet: still übernehmen")
        XCTAssertFalse(PendingGroupMessages.notifies(entry("m", quiet: true), now: now), "nachgeliefert")
        XCTAssertTrue(PendingGroupMessages.notifies(entry("m", at: now + 5000), now: now), "Uhr zurückgestellt: trotzdem frisch")
    }

    func testSurvivesARestartWithTheMessageUnchanged() throws {
        var message = MessagePayload(id: "m1", sentAt: now, text: "Hallo", groupId: group)
        message.image = Data([1, 2, 3])
        let bytes = try Payload.message(message).encode()
        var p = PendingGroupMessages()
        p.add(Entry(groupId: group, senderKey: "cara", messageId: "m1", payload: bytes, receivedAt: now, quiet: true), now: now)
        p.add(entry("alt", at: now - 15 * day), now: now - 15 * day)
        var restored = PendingGroupMessages.decode(p.encode(), now: now + 1000)
        XCTAssertEqual(restored.size, 1, "zu alte fallen beim Laden heraus")
        let taken = restored.take(group, members: ["cara"], banned: [], now: now + 1000)
        XCTAssertEqual(taken.count, 1)
        let e = try XCTUnwrap(taken.first)
        XCTAssertEqual(e.senderKey, "cara")
        XCTAssertTrue(e.quiet)
        XCTAssertEqual(e.payload, bytes)
        guard case .message(let back) = try Payload.decode(e.payload) else { return XCTFail("keine Nachricht") }
        XCTAssertEqual(back.text, "Hallo")
        XCTAssertEqual(back.image, Data([1, 2, 3]))
    }

    func testEmptyOrBrokenFileHoldsNothing() {
        XCTAssertEqual(PendingGroupMessages().encode().count, 0)
        XCTAssertEqual(PendingGroupMessages.decode(nil, now: now).size, 0)
        XCTAssertEqual(PendingGroupMessages.decode(Data(), now: now).size, 0)
        XCTAssertEqual(PendingGroupMessages.decode(Data([9, 9, 9, 9]), now: now).size, 0)
    }
}
