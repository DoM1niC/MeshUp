import Foundation
import XCTest
@testable import MeshUpCore

/// „Zuletzt online“ ins Postfach (Contacts/Messenger+SeenNotes.swift): wer beim Schließen einen Hinweis bekommt, wer „nicht mehr
/// sichtbar“, und wie oft (SeenNoteRulesTest der App).
final class SeenNotesTests: XCTestCase {
    private let now: Int64 = 100 * 24 * 3_600_000

    func testRules() {
        var p = SeenNoteRules.plan(recent: ["b", "a", "b", "c"], allowed: ["a", "b"], notified: [:], now: now, round: true)
        XCTAssertEqual(p, .init(visible: ["b", "a"], hidden: [], notified: ["a": now, "b": now]))
        let many = (1...80).map { "k\($0)" }
        XCTAssertEqual(SeenNoteRules.plan(recent: many, allowed: Set(many), notified: [:], now: now, round: true).visible, Array(many.prefix(50)))
        // Zu kurz nach der letzten Runde: kein neuer Stand, „nicht mehr sichtbar“ sofort; längst Abgelaufene sind vergessen.
        p = SeenNoteRules.plan(recent: ["a"], allowed: ["a"], notified: ["a": now - 60_000, "gone": now - 60_000, "old": now - SeenNoteRules.keepMs], now: now, round: false)
        XCTAssertEqual(p, .init(visible: [], hidden: ["gone"], notified: ["a": now - 60_000]))
        XCTAssertEqual(SeenNoteRules.plan(recent: [], allowed: ["a"], notified: p.notified, now: now, round: false).hidden, [])
        XCTAssertTrue(SeenNoteRules.round(last: 0, now: now))
        XCTAssertFalse(SeenNoteRules.round(last: now - 60_000, now: now))
        XCTAssertTrue(SeenNoteRules.round(last: now - SeenNoteRules.minGapMs, now: now))
        XCTAssertTrue(SeenNoteRules.round(last: now + 3_600_000, now: now), "Uhr zurückgestellt")
    }

    private func notes(_ from: SocialPeer, _ to: SocialPeer) throws -> [Int64] {
        try from.core.store.mailboxCandidates(recipient: to.key, now: Store.now()).filter { $0.messageId == seenTag }.map { e in
            guard case .lastSeen(let at) = try Payload.decode(try EnvelopeCrypto.open(to.keys, try Envelope.decode(e.data)).payload) else { return -1 }
            return at
        }
    }

    func testClosingLeavesOneNotePerContact() async throws {
        let me = try await SocialPeer.make("Ich"), anna = try await SocialPeer.make("Anna"), ben = try await SocialPeer.make("Ben")
        await SocialPeer.befriend([me, anna, ben])
        var c = try XCTUnwrap(me.core.store.contact(anna.key))
        c.mailboxes = [MailboxHint(node: "node.example:7447", id: Crypto.randomBytes(16), label: Crypto.randomBytes(16), token: Crypto.randomBytes(16))]
        me.core.store.upsert(c)

        _ = await me.core.willSleep()
        let first = try notes(me, anna)
        XCTAssertEqual(first.count, 1)
        XCTAssertGreaterThan(first[0], Store.now() - 60_000)
        XCTAssertEqual(try notes(me, ben), [], "ohne Postfach")
        // Dafür baut niemand eine Verbindung auf – abgelegt wird es trotzdem.
        XCTAssertFalse(me.core.store.wantedRecipients(now: Store.now()).contains(anna.key))
        XCTAssertTrue(me.core.store.seenNoteRecipients(now: Store.now()).contains(anna.key))
        // Gleich noch einmal zu: keine neue Runde, der alte Hinweis bleibt der einzige.
        await me.core.didWake()
        _ = await me.core.willSleep()
        XCTAssertEqual(try notes(me, anna), first)

        // Beim Kontakt kommt der Stand an.
        try await SocialNet.settle([me, anna])
        let seen = anna.core.store.contact(me.key)?.lastSeen
        XCTAssertEqual(seen, first[0])

        // „Zuletzt online“ für niemanden mehr: einmal „nicht mehr sichtbar“.
        var p = await me.core.privacy
        p.lastSeen = .nobody
        await me.core.setPrivacy(p)
        await me.core.didWake()
        _ = await me.core.willSleep()
        XCTAssertEqual(try notes(me, anna), [0])
        try await SocialNet.settle([me, anna])
        XCTAssertEqual(anna.core.store.contact(me.key)?.lastSeen, 0)
        await me.core.didWake()
        _ = await me.core.willSleep()
        XCTAssertEqual(try notes(me, anna), [])
    }
}
