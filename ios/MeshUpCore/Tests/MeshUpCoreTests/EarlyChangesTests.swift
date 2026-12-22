import Foundation
import XCTest
@testable import MeshUpCore

/// Änderungen, die vor ihrer Nachricht ankommen (PendingChangesTest und PendingPollClosesTest der App), und Eingehendes, das die
/// Datenbank nicht speichern konnte: Es darf nicht als angekommen gelten.
final class EarlyChangesTests: XCTestCase {
    private let day: Int64 = 24 * 3_600_000
    private let now: Int64 = 1_800_000_000_000

    // ---------------------------------------------------------------- Speicher

    private func edit(_ id: String, _ text: String = "neu", at: Int64) -> Payload { .edit(id: id, text: text, editedAt: at) }

    private func text(_ list: [Payload]) -> String? {
        for case .edit(_, let text, _, _) in list { return text }
        return nil
    }

    private func count(_ s: Store) throws -> Int { Int(try s.db.query("SELECT count(*) AS n FROM early_changes").first?.int("n") ?? -1) }

    func testDeletedBeforeTheMessageHoldsForEveryWay() throws {
        let s = try Store(path: nil)
        try s.addEarlyDeletes(sender: "anna", ids: ["m1", "m2"], now: now)
        XCTAssertTrue(s.earlyDeleted(sender: "anna", id: "m1", now: now + 1000))
        XCTAssertTrue(s.earlyDeleted(sender: "anna", id: "m1", now: now + 2000), "auch beim zweiten Eintreffen")
        XCTAssertFalse(s.earlyDeleted(sender: "ben", id: "m1", now: now), "gleiche ID, anderer Absender")
        XCTAssertFalse(s.earlyDeleted(sender: "anna", id: "m3", now: now))
    }

    func testNewestEditCountsOnce() throws {
        let s = try Store(path: nil)
        XCTAssertTrue(try s.addEarlyEdit(sender: "anna", edit("m1", "zwei", at: now + 20), now: now))
        XCTAssertFalse(try s.addEarlyEdit(sender: "anna", edit("m1", "eins", at: now + 10), now: now), "ältere Fassung kommt später an")
        XCTAssertTrue(try s.addEarlyEdit(sender: "anna", edit("m1", "drei", at: now + 30), now: now))
        XCTAssertNil(text(s.takeEarly(sender: "ben", id: "m1", now: now)))
        XCTAssertEqual(text(s.takeEarly(sender: "anna", id: "m1", now: now)), "drei")
        XCTAssertNil(text(s.takeEarly(sender: "anna", id: "m1", now: now)), "nur einmal")
    }

    func testDeletingBeatsEditing() throws {
        let s = try Store(path: nil)
        try s.addEarlyEdit(sender: "anna", edit("m1", at: now), now: now)
        try s.addEarlyDeletes(sender: "anna", ids: ["m1"], now: now)
        XCTAssertNil(text(s.takeEarly(sender: "anna", id: "m1", now: now)))
        XCTAssertFalse(try s.addEarlyEdit(sender: "anna", edit("m1", at: now + 1), now: now))
        XCTAssertTrue(s.earlyDeleted(sender: "anna", id: "m1", now: now))
        XCTAssertEqual(try count(s), 1)
    }

    func testForgottenAfter14Days() throws {
        let s = try Store(path: nil)
        try s.addEarlyDeletes(sender: "anna", ids: ["m1"], now: now)
        XCTAssertTrue(s.earlyDeleted(sender: "anna", id: "m1", now: now + 14 * day))
        XCTAssertFalse(s.earlyDeleted(sender: "anna", id: "m1", now: now + 14 * day + 1))
        try s.addEarlyDeletes(sender: "ben", ids: ["b1"], now: now + 14 * day + 1)
        XCTAssertEqual(try count(s), 1)
    }

    func testLimitsPerSenderAndInTotal() throws {
        let s = try Store(path: nil)
        func add(_ sender: String, _ ids: [String]) throws { try s.addEarlyDeletes(sender: sender, ids: ids, now: now, maxEntries: 5, maxPerSender: 3) }
        try add("ben", ["b1"])
        try add("anna", (1...10).map { "a\($0)" })
        XCTAssertEqual(try count(s), 4, "wer viel schickt, verdrängt nur sich selbst")
        XCTAssertTrue(s.earlyDeleted(sender: "ben", id: "b1", now: now))
        XCTAssertTrue(s.earlyDeleted(sender: "anna", id: "a10", now: now))
        XCTAssertFalse(s.earlyDeleted(sender: "anna", id: "a7", now: now))
        try add("cleo", ["c1", "c2"])
        XCTAssertEqual(try count(s), 5)
        XCTAssertFalse(s.earlyDeleted(sender: "ben", id: "b1", now: now), "die ältesten zuerst")
    }

    func testPollClosesHaveTheirOwnLimit() throws {
        let s = try Store(path: nil)
        try s.addEarlyDeletes(sender: "anna", ids: ["m1"], now: now)
        for i in 1...4 { try s.addEarlyPollClose(sender: "anna", .pollClose(pollId: "p\(i)", closedAt: now, votes: []), now: now, maxEntries: 2) }
        XCTAssertEqual((1...4).map { s.takeEarly(sender: "anna", id: "p\($0)", now: now).count }, [0, 0, 1, 1])
        XCTAssertTrue(s.earlyDeleted(sender: "anna", id: "m1", now: now))
    }

    // ---------------------------------------------------------------- Im Ablauf

    private let anna = KeyPair.generate().publicKey.hex
    private let ben = KeyPair.generate().publicKey.hex

    private func core() async throws -> Messenger {
        let core = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32),
                                 configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        for (key, name) in [(anna, "Anna"), (ben, "Ben")] {
            var c = await core.ensureContact(key, name: name)
            c.saved = true
            core.store.upsert(c)
        }
        return core
    }

    private func open(_ core: Messenger, from sender: String, _ payload: Payload) async throws {
        let arrival = EnvelopeArrival(envelopeId: Crypto.randomBytes(16).hex, via: .relay, fromSender: true, hops: 1,
                                      expiresAt: Store.now() + 3_600_000, mailbox: false, ack: nil)
        try await core.envelopeOpened(sender: sender, payload: try payload.encode(), arrival: arrival)
    }

    private func message(_ id: String, _ text: String, group: String? = nil, poll: PollInfo? = nil) -> Payload {
        var m = MessagePayload(id: id, sentAt: Store.now(), text: text)
        m.groupId = group
        m.poll = poll
        return .message(m)
    }

    /// Gruppe mit Anna und Ben, wie nach einem empfangenen Stand.
    private func group(_ core: Messenger, _ id: String) {
        core.store.upsertGroup(GroupInfo(id: id, name: "Team", version: 1, active: true, createdAt: 1))
        core.store.upsertGroupMembers(id, [
            GroupMemberInfo(key: core.myKey, name: "Ich"), GroupMemberInfo(key: anna, name: "Anna", admin: true), GroupMemberInfo(key: ben, name: "Ben"),
        ])
    }

    func testDirectChat() async throws {
        let core = try await core()
        // Gelöscht, bevor sie ankam: erscheint nie – auch nicht auf dem zweiten Weg.
        try await open(core, from: anna, .delete(ids: ["m1"]))
        for _ in 0..<2 { try await open(core, from: anna, message("m1", "weg")) }
        XCTAssertNil(core.store.message("m1", chat: anna))
        // Dieselbe ID von jemand anderem ist eine andere Nachricht.
        try await open(core, from: ben, message("m1", "da"))
        XCTAssertEqual(core.store.message("m1", chat: ben)?.text, "da")
        // Bearbeitet, bevor sie ankam: gleich in der neuen Fassung.
        try await open(core, from: anna, edit("m2", "neue Fassung", at: Store.now()))
        try await open(core, from: anna, message("m2", "alte Fassung"))
        let m2 = try XCTUnwrap(core.store.message("m2", chat: anna))
        XCTAssertEqual(m2.text, "neue Fassung")
        XCTAssertTrue(m2.edited)
        // Außerhalb des Zeitfensters gilt sie auch nachgeholt nicht.
        try await open(core, from: anna, edit("m3", "zu spät", at: Store.now() + Messenger.editWindowMs + 120_000))
        try await open(core, from: anna, message("m3", "bleibt"))
        XCTAssertEqual(core.store.message("m3", chat: anna)?.text, "bleibt")
        // Eine Löschung danach wirkt wie immer und wird nicht gemerkt.
        try await open(core, from: anna, .delete(ids: ["m2"]))
        XCTAssertEqual(core.store.message("m2", chat: anna)?.deleted, true)
        XCTAssertFalse(core.store.earlyDeleted(sender: anna, id: "m2"))
    }

    func testPollEndsBeforeItArrives() async throws {
        let core = try await core()
        let votes = [PollVote(voter: Data(hex: anna)!, choices: [1], at: Store.now())]
        try await open(core, from: anna, .pollClose(pollId: "p1", closedAt: Store.now(), votes: votes))
        try await open(core, from: anna, message("p1", "Wann?", poll: PollInfo(options: ["Mo", "Di"])))
        let p1 = try XCTUnwrap(core.store.message("p1", chat: anna))
        XCTAssertTrue(p1.pollClosed)
        XCTAssertEqual(p1.votes[anna]?.choices, [1])
        // Von jemand anderem gilt der Endstand nicht.
        try await open(core, from: ben, .pollClose(pollId: "p2", closedAt: Store.now(), votes: []))
        try await open(core, from: anna, message("p2", "Wo?", poll: PollInfo(options: ["Hier", "Dort"])))
        XCTAssertEqual(core.store.message("p2", chat: anna)?.pollClosed, false)
    }

    func testGroup() async throws {
        let core = try await core()
        let id = "01234567-89ab-4def-8123-456789abcdef"
        group(core, id)
        try await open(core, from: ben, .delete(ids: ["g1"]))
        try await open(core, from: ben, message("g1", "weg", group: id))
        XCTAssertNil(core.store.message("g1", chat: id))
        try await open(core, from: ben, edit("g2", "neu", at: Store.now()))
        try await open(core, from: ben, message("g2", "alt", group: id))
        XCTAssertEqual(core.store.message("g2", chat: id)?.text, "neu")
        try await open(core, from: ben, .pollClose(pollId: "g3", groupId: id, closedAt: Store.now(), votes: []))
        try await open(core, from: ben, message("g3", "Wer?", group: id, poll: PollInfo(options: ["Ich", "Du"])))
        XCTAssertEqual(core.store.message("g3", chat: id)?.pollClosed, true)
    }

    // ---------------------------------------------------------------- Datenbank kann nicht schreiben

    /// Die Datenbank lehnt Nachrichten mit dem Text „kaputt“ ab, bis der Trigger wieder weg ist.
    private func breakDatabase(_ store: Store) throws {
        try store.db.execute("CREATE TRIGGER kaputt BEFORE INSERT ON messages WHEN NEW.text = 'kaputt' BEGIN SELECT RAISE(ABORT, 'voll'); END")
    }

    private func repair(_ store: Store) throws { try store.db.execute("DROP TRIGGER kaputt") }

    func testHeldGroupMessagesSurviveAFailure() async throws {
        let core = try await core()
        let id = "01234567-89ab-4def-8123-456789abcdef"
        for (mid, text) in [("h1", "eins"), ("h2", "kaputt"), ("h3", "drei")] { try await open(core, from: ben, message(mid, text, group: id)) }
        XCTAssertEqual(PendingGroupMessages.decode(core.store.heldGroupMessages(), now: Store.now()).size, 3)
        group(core, id)
        try breakDatabase(core.store)
        _ = await core.adoptHeld(id)
        XCTAssertEqual(["h1", "h2", "h3"].map { core.store.message($0, chat: id)?.text }, ["eins", nil, "drei"])
        XCTAssertEqual(PendingGroupMessages.decode(core.store.heldGroupMessages(), now: Store.now()).entries.map(\.messageId), ["h2"])
        try repair(core.store)
        _ = await core.adoptHeld(id)
        XCTAssertEqual(core.store.message("h2", chat: id)?.text, "kaputt")
        XCTAssertNil(core.store.heldGroupMessages())
    }

    func testUnsavedMessagesAreNotAcknowledged() async throws {
        let core = try await core()
        try breakDatabase(core.store)
        // Der Umschlag wird nur quittiert, wenn envelopeOpened nicht wirft.
        do {
            try await open(core, from: anna, message("m1", "kaputt"))
            XCTFail("als angekommen gemeldet")
        } catch {}
        // Netz-Chat über die eigene Bridge.
        let bridge = KeyPair.generate().publicKey.hex
        var b = NetBridge(key: bridge, name: "Bridge", createdAt: 1)
        b.pairedAt = 1
        core.store.upsertNetBridge(b)
        var event = NetEvent(chatId: "!a:b", eventId: "$1", sender: "@whatsapp_1:b", at: Store.now())
        event.inner = try message("$1", "kaputt").encode()
        event.network = "whatsapp"
        do {
            try await open(core, from: bridge, .net(.event(event)))
            XCTFail("als angekommen gemeldet")
        } catch {}
        try repair(core.store)
        try await open(core, from: bridge, .net(.event(event)))
        XCTAssertEqual(core.store.message("$1", chat: NetIds.chat(bridge, "!a:b"))?.text, "kaputt")
    }

    // ---------------------------------------------------------------- Abgebrochenes Senden

    func testInterruptedSendsAreMarkedFailed() async throws {
        let core = try await core()
        let old = Store.now() - 3_600_000
        func own(_ id: String, _ chat: String, at: Int64, status: MessageStatus = .pending) {
            core.store.insert(ChatMessage(id: id, chat: chat, outgoing: true, kind: .text, text: "x", sentAt: at, receivedAt: at, status: status, read: true,
                                          replyTo: nil, expiresAt: 0, edited: false, deleted: false))
        }
        own("abgebrochen", anna, at: old)
        own("gesendet", anna, at: old, status: .sent)
        own("eben", anna, at: Store.now())
        own("uralt", anna, at: old - 40 * day)
        own("netz", "x:abc:whatsapp:1", at: old)
        // Wartet noch auf den Empfänger: Umschlag da.
        let waiting = try await core.send(OutgoingMessage(text: "wartet"), to: anna)
        try core.store.db.execute("UPDATE messages SET received_at = ? WHERE id = ?", [.int(old), .text(waiting)])
        await core.failInterruptedSends()
        func status(_ id: String, _ chat: String) -> MessageStatus? { core.store.message(id, chat: chat)?.status }
        XCTAssertEqual(status("abgebrochen", anna), .failed)
        XCTAssertEqual(status("gesendet", anna), .sent)
        XCTAssertEqual(status("eben", anna), .pending)
        XCTAssertEqual(status("uralt", anna), .pending)
        XCTAssertEqual(status("netz", "x:abc:whatsapp:1"), .pending)
        XCTAssertEqual(status(waiting, anna), .pending)
        // „Erneut senden“ geht.
        let again = await core.resend("abgebrochen", in: anna)
        XCTAssertEqual(again, .sent)
        XCTAssertEqual(status("abgebrochen", anna), .pending)
    }
}
