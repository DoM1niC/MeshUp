import Foundation
import XCTest
@testable import MeshUpCore

/// Angepinnte Nachrichten (PinsTest der App portiert): wer darf, wie lange, Reihenfolge der Änderungen und die Grenze von drei –
/// dazu zwei Kerne ohne Netz für die Leiste mit allen Pins.
final class PinRulesTests: XCTestCase {
    private let now: Int64 = 1_000_000_000
    private let day: Int64 = 24 * 3_600_000

    private struct Peer {
        let keys: KeyPair
        let core: Messenger
        var key: String { core.myKey }
    }

    private func peer(_ name: String) async throws -> Peer {
        let keys = KeyPair.generate()
        let core = try Messenger(identity: keys, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        await core.setProfileName(name)
        return Peer(keys: keys, core: core)
    }

    @discardableResult
    private func deliver(_ from: Peer, _ to: Peer) async throws -> Int {
        let pending = from.core.store.mailboxCandidates(recipient: to.key, now: Store.now())
        for e in pending {
            let opened = try EnvelopeCrypto.open(to.keys, try Envelope.decode(e.data))
            let arrival = EnvelopeArrival(envelopeId: e.id, via: .relay, fromSender: true, hops: 1, expiresAt: e.expiresAt, mailbox: false, ack: nil)
            try await to.core.envelopeOpened(sender: from.key, payload: opened.payload, arrival: arrival)
            await from.core.envelopeDelivered(e)
            from.core.store.deleteEnvelope(e.id)
        }
        return pending.count
    }

    private func message(kind: MessageKind = .text, deleted: Bool = false, viewOnce: Bool = false) -> ChatMessage {
        var m = ChatMessage(id: "m", chat: "c", outgoing: false, kind: kind, text: "Hallo", sentAt: 1, receivedAt: 1, status: .delivered, read: true,
                            replyTo: nil, expiresAt: 0, edited: false, deleted: deleted)
        if viewOnce {
            var media = MessageMedia()
            media.viewOnce = .init(kind: .photo)
            m.media = media
        }
        return m
    }

    func testDurationsLikeWhatsApp() {
        XCTAssertEqual(PinRules.durations, [day, 7 * day, 30 * day])
        XCTAssertTrue(PinRules.durations.contains(PinRules.defaultDuration))
        XCTAssertTrue(PinRules.durations.allSatisfy { $0 <= PinRules.maxDurationMs })
    }

    func testWhoMayPin() {
        XCTAssertTrue(PinRules.mayPin(group: false, member: false, admin: false, adminsOnly: false))
        XCTAssertTrue(PinRules.mayPin(group: true, member: true, admin: false, adminsOnly: false))
        XCTAssertTrue(PinRules.mayPin(group: true, member: true, admin: true, adminsOnly: true))
        XCTAssertFalse(PinRules.mayPin(group: true, member: true, admin: false, adminsOnly: true))
        XCTAssertFalse(PinRules.mayPin(group: true, member: false, admin: true, adminsOnly: false))
    }

    func testReceivedDurationCountsFromReceiptAndIsBounded() {
        XCTAssertEqual(PinRules.untilFor(0, now: now), 0)
        XCTAssertEqual(PinRules.untilFor(7 * day, now: now), now + 7 * day)
        XCTAssertNil(PinRules.untilFor(-1, now: now))
        XCTAssertNil(PinRules.untilFor(31 * day + 1, now: now))
    }

    func testOlderChangesNeverOverrideNewerOnes() {
        XCTAssertTrue(PinRules.isNewer(nil, at: 5))
        XCTAssertFalse(PinRules.isNewer(10, at: 9))
        XCTAssertFalse(PinRules.isNewer(10, at: 10))
        XCTAssertTrue(PinRules.isNewer(10, at: 11))
    }

    func testAFourthPinDisplacesTheOldest() {
        let active = ["c", "b", "a"] // neueste zuerst
        XCTAssertEqual(PinRules.displaced(active, messageId: "d"), ["a"])
        XCTAssertEqual(PinRules.displaced(active, messageId: "b"), [], "dieselbe erneut anpinnen verdrängt niemanden")
        XCTAssertEqual(PinRules.displaced(Array(active.prefix(2)), messageId: "d"), [])
    }

    func testOnlyRealMessagesCanBePinned() {
        XCTAssertTrue(PinRules.canPin(message()))
        XCTAssertFalse(PinRules.canPin(message(kind: .system)))
        XCTAssertFalse(PinRules.canPin(message(deleted: true)))
        XCTAssertFalse(PinRules.canPin(message(viewOnce: true)))
    }

    func testBothSidesKeepAtMostThreePinsNewestFirst() async throws {
        let alice = try await peer("Alice"), bob = try await peer("Bob")
        _ = await alice.core.ensureContact(bob.key, name: "Bob")
        _ = await bob.core.ensureContact(alice.key, name: "Alice")
        var ids = [String]()
        for i in 1...4 { ids.append(try await alice.core.sendText("Nachricht \(i)", to: bob.key)) }
        try await deliver(alice, bob)
        for id in ids {
            try await alice.core.pin(id, in: bob.key, durationMs: 7 * day)
            try await Task.sleep(nanoseconds: 3_000_000) // eigene Uhr: jeder Pin später
        }
        let p1 = await alice.core.pins(chat: bob.key).map(\.message.id)
        XCTAssertEqual(p1, [ids[3], ids[2], ids[1]], "die älteste fiel weg")
        try await deliver(alice, bob)
        let p2 = await bob.core.pins(chat: alice.key).map(\.message.id)
        XCTAssertEqual(p2, [ids[3], ids[2], ids[1]])

        // Verspätet ältere Änderung (Lösen von vorhin) überholt nicht; ungültige Dauer gilt nicht.
        let arrival = EnvelopeArrival(envelopeId: "e", via: .relay, fromSender: true, hops: 1, expiresAt: Store.now() + 60_000, mailbox: false, ack: nil)
        try await bob.core.envelopeOpened(sender: alice.key, payload: Payload.pin(messageId: ids[3], durationMs: 0, groupId: nil, at: 1).encode(),
                                          arrival: arrival)
        try await bob.core.envelopeOpened(sender: alice.key, payload: Payload.pin(messageId: ids[0], durationMs: 40 * day, groupId: nil, at: Store.now() + 1).encode(),
                                          arrival: arrival)
        let p3 = await bob.core.pins(chat: alice.key).map(\.message.id)
        XCTAssertEqual(p3, [ids[3], ids[2], ids[1]])

        // Lösen.
        try await alice.core.pin(ids[2], in: bob.key, durationMs: 0)
        try await deliver(alice, bob)
        let p4 = await bob.core.pins(chat: alice.key).map(\.message.id)
        XCTAssertEqual(p4, [ids[3], ids[1]])
    }
}
