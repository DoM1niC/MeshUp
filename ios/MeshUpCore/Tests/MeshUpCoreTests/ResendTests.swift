import Foundation
import XCTest
@testable import MeshUpCore

/// „Erneut senden“ (ResendTest der App portiert, dazu mehrere Kerne ohne Netz): welche Nachrichten das rote Ausrufezeichen
/// tragen, dass eine abgelaufene Nachricht mit derselben ID genau einmal ankommt und in Gruppen nur an die geht, die sie noch
/// nicht haben.
final class ResendTests: XCTestCase {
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

    /// Wie beim Ablauf (Messenger.cleanup): Umschläge an [to] weg, Nachricht „fehlgeschlagen“.
    private func expire(_ from: Peer, to: Peer, chat: String, id: String) {
        for e in from.core.store.mailboxCandidates(recipient: to.key, now: Store.now()) { from.core.store.deleteEnvelope(e.id) }
        from.core.store.raiseStatus(chat: chat, ids: [id], to: .failed)
    }

    private func own(_ status: MessageStatus = .failed, outgoing: Bool = true, kind: MessageKind = .text, deleted: Bool = false) -> ChatMessage {
        ChatMessage(id: "m", chat: "c", outgoing: outgoing, kind: kind, text: "x", sentAt: 1_000, receivedAt: 1_000, status: status, read: true,
                    replyTo: nil, expiresAt: 0, edited: false, deleted: deleted)
    }

    func testOnlyFailedOwnMessagesCarryTheExclamationMark() {
        XCTAssertTrue(ResendRules.isFailed(own()))
        XCTAssertFalse(ResendRules.isFailed(own(outgoing: false)))
        XCTAssertFalse(ResendRules.isFailed(own(deleted: true)))
        XCTAssertFalse(ResendRules.isFailed(own(kind: .system)))
        for s in [MessageStatus.pending, .sent, .delivered, .read] { XCTAssertFalse(ResendRules.isFailed(own(s)), "Status \(s)") }
        var timed = own()
        timed.receivedAt = 10_000
        timed.expiresAt = 10_000 + 86_400_000
        XCTAssertEqual(ResendRules.expiresInMs(timed), 86_400_000)
        XCTAssertEqual(ResendRules.expiresInMs(own()), 0)
    }

    func testExpiredDirectMessagesGoAgainWithTheSameId() async throws {
        let alice = try await peer("Alice"), bob = try await peer("Bob")
        _ = await alice.core.ensureContact(bob.key, name: "Bob")
        _ = await bob.core.ensureContact(alice.key, name: "Alice")
        let text = try await alice.core.send(OutgoingMessage(text: "Hallo Bob", replyTo: nil), to: bob.key)
        var photo = OutgoingMessage(text: "Bild")
        photo.image = Data(repeating: 7, count: 300)
        photo.imageWidth = 20
        photo.imageHeight = 10
        let image = try await alice.core.send(photo, to: bob.key)
        expire(alice, to: bob, chat: bob.key, id: text)
        expire(alice, to: bob, chat: bob.key, id: image)
        XCTAssertTrue(ResendRules.isFailed(try XCTUnwrap(alice.core.store.message(text, chat: bob.key))))

        let r1 = await alice.core.resend(text, in: bob.key)
        let r2 = await alice.core.resend(image, in: bob.key)
        XCTAssertEqual([r1, r2], [.sent, .sent])
        XCTAssertEqual(alice.core.store.message(text, chat: bob.key)?.status, .pending, "Uhr statt Ausrufezeichen")
        try await deliver(alice, bob)

        let got = bob.core.store.messages(chat: alice.key).filter { $0.kind != .system }
        XCTAssertEqual(got.map(\.id).sorted(), [text, image].sorted(), "genau einmal, mit derselben ID")
        XCTAssertEqual(got.first { $0.id == text }?.text, "Hallo Bob")
        let received = try XCTUnwrap(got.first { $0.id == image })
        XCTAssertTrue(received.hasImage)
        XCTAssertEqual(received.text, "Bild")
        XCTAssertEqual(bob.core.store.image(chat: alice.key, id: image), Data(repeating: 7, count: 300))
        XCTAssertEqual(alice.core.store.message(text, chat: bob.key)?.status, .delivered)

        // Schon angekommen: kein neuer Umschlag.
        let again = await alice.core.resend(text, in: bob.key)
        XCTAssertEqual(again, .sent)
        XCTAssertTrue(alice.core.store.mailboxCandidates(recipient: bob.key, now: Store.now()).isEmpty)
    }

    func testResendIsGoneForBlockedContactsAndMissingMedia() async throws {
        let alice = try await peer("Alice"), bob = try await peer("Bob")
        _ = await alice.core.ensureContact(bob.key, name: "Bob")
        var photo = OutgoingMessage(text: "")
        photo.image = Data(repeating: 1, count: 50)
        let image = try await alice.core.send(photo, to: bob.key)
        let text = try await alice.core.send(OutgoingMessage(text: "Hallo"), to: bob.key)
        expire(alice, to: bob, chat: bob.key, id: image)
        expire(alice, to: bob, chat: bob.key, id: text)
        // Foto auf diesem Gerät gelöscht (Speicher verwalten).
        try alice.core.store.db.execute("DELETE FROM media WHERE id = ?", [.text(image)])
        let noPhoto = await alice.core.resend(image, in: bob.key)
        XCTAssertEqual(noPhoto, .gone)
        await alice.core.setBlocked(bob.key, true)
        let blocked = await alice.core.resend(text, in: bob.key)
        XCTAssertEqual(blocked, .gone)
        XCTAssertEqual(alice.core.store.message(text, chat: bob.key)?.status, .failed)
        let incoming = await alice.core.resend("gibt-es-nicht", in: bob.key)
        XCTAssertEqual(incoming, .gone)
    }

    func testGroupResendReachesOnlyMembersWithoutIt() async throws {
        let alice = try await peer("Alice"), bob = try await peer("Bob"), carol = try await peer("Carol")
        _ = await alice.core.ensureContact(bob.key, name: "Bob")
        _ = await alice.core.ensureContact(carol.key, name: "Carol")
        let group = try await alice.core.createGroup(name: "Team", members: [bob.key, carol.key], description: "")
        try await deliver(alice, bob)
        try await deliver(alice, carol)
        for p in [bob, carol] { for q in [alice, bob, carol] where q.key != p.key { try await deliver(p, q) } }

        var draft = OutgoingMessage(text: "Treffen um 8", replyTo: nil)
        draft.thread = nil
        let id = try await alice.core.send(draft, to: group)
        try await deliver(alice, bob)
        expire(alice, to: carol, chat: group, id: id)
        XCTAssertEqual(alice.core.store.message(id, chat: group)?.status, .failed)

        let result = await alice.core.resend(id, in: group)
        XCTAssertEqual(result, .sent)
        let tag = Messenger.groupEnvelopeTag(chat: group, messageId: id)
        XCTAssertTrue(alice.core.store.mailboxCandidates(recipient: bob.key, now: Store.now()).filter { $0.messageId == tag }.isEmpty, "Bob hat sie schon")
        XCTAssertEqual(alice.core.store.mailboxCandidates(recipient: carol.key, now: Store.now()).filter { $0.messageId == tag }.count, 1)
        try await deliver(alice, carol)
        XCTAssertEqual(carol.core.store.messages(chat: group).filter { $0.id == id }.map(\.text), ["Treffen um 8"])
        XCTAssertEqual(bob.core.store.messages(chat: group).filter { $0.id == id }.count, 1)
        XCTAssertEqual(alice.core.store.message(id, chat: group)?.status, .delivered)
    }
}
