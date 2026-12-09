import Foundation
import XCTest
@testable import MeshUpCore

/// Sammel-Ablage durch den echten Code, ohne Netz: Die Gruppe versiegelt je Mitglied wie bisher und merkt sich den Inhalt einmal;
/// der kleine Umschlag samt Blob geht beim Empfänger durch Engine und Messenger wie aus dem Postfach – Inhalt, Grabstein für den
/// ersetzten Umschlag, Zustellweg mit Quittung (✓✓ beim Absender), der gewöhnliche Umschlag danach nur noch als „bekannt“.
final class FanMessengerTests: XCTestCase {

    private struct Peer {
        let keys: KeyPair
        let core: Messenger
        var key: String { core.myKey }
    }

    private func peer(_ name: String) async throws -> Peer {
        let keys = KeyPair.generate()
        let core = try Messenger(identity: keys, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        await core.setProfileName(name)
        // Ohne start(): Die Engine braucht ihren Delegierten, damit Umschläge aus dem „Postfach“ verarbeitet werden.
        await core.engine.setDelegate(core)
        return Peer(keys: keys, core: core)
    }

    /// Wartende Umschläge von [from] an [to] zustellen wie über einen Tunnel (Gruppe aufbauen).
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

    func testGroupMessageViaSharedBlobReachesMembersAndTicks() async throws {
        let alice = try await peer("Alice"), bob = try await peer("Bob"), carol = try await peer("Carol")
        _ = await alice.core.ensureContact(bob.key, name: "Bob")
        _ = await alice.core.ensureContact(carol.key, name: "Carol")
        let group = try await alice.core.createGroup(name: "Ankündigungen", members: [bob.key, carol.key])
        try await deliver(alice, bob)
        try await deliver(alice, carol)
        XCTAssertNotNil(bob.core.store.group(group))

        let id = try await alice.core.sendText("Treffen um acht", to: group)
        let box = await alice.core.mailbox
        let fans = box.fans
        let envelopes = [bob, carol].map { p in alice.core.store.mailboxCandidates(recipient: p.key, now: Store.now()).first { $0.messageId?.hasSuffix(id) == true }! }
        let refs = try envelopes.map { try XCTUnwrap(fans.ref($0.id)) }
        // Ein Inhalt für beide: ein Blob, je Empfänger ein Verweis.
        XCTAssertEqual(Set(refs.map(\.content)).count, 1)
        XCTAssertEqual(refs.map(\.device), [bob.key, carol.key])
        let content = try XCTUnwrap(fans.content(refs[0].content))

        // Bob holt den kleinen Umschlag samt Blob aus dem Postfach.
        let sealed = await box.sealShared(refs[0], now: Store.now())
        let small = try XCTUnwrap(sealed)
        XCTAssertLessThan(small.count, envelopes[0].data.count + 1)
        let intake = await bob.core.engine.receiveFromMailbox(small, blob: content.blob.data)
        XCTAssertEqual(intake, .accepted)
        XCTAssertTrue(bob.core.store.messages(chat: group).contains { $0.id == id && $0.text == "Treffen um acht" && !$0.outgoing })
        // Der ersetzte Umschlag gilt als zugestellt: Grabstein mit seinem Quittungsgeheimnis.
        let tomb = try XCTUnwrap(bob.core.store.tombstone(envelopes[0].id))
        XCTAssertTrue(EnvelopeCrypto.verifyAck(try XCTUnwrap(Data(hex: envelopes[0].ackHash)), try XCTUnwrap(tomb.ackSecret)))
        // Kommt der gewöhnliche Umschlag doch noch: nur bekannt, keine zweite Nachricht.
        let again = await bob.core.engine.receiveFromMailbox(envelopes[0].data)
        XCTAssertEqual(again, .known)
        XCTAssertEqual(bob.core.store.messages(chat: group).filter { $0.id == id }.count, 1)
        // Und noch einmal derselbe kleine: auch nichts Neues.
        let twice = await bob.core.engine.receiveFromMailbox(small, blob: content.blob.data)
        XCTAssertEqual(twice, .known)

        // Ohne passenden Blob: verworfen (quittiert), nichts verarbeitet.
        let sealedCarol = await box.sealShared(refs[1], now: Store.now())
        let smallCarol = try XCTUnwrap(sealedCarol)
        var wrong = content.blob.data
        wrong[wrong.startIndex] ^= 1
        _ = await carol.core.engine.receiveFromMailbox(smallCarol, blob: wrong)
        XCTAssertFalse(carol.core.store.messages(chat: group).contains { $0.id == id })
        XCTAssertNil(carol.core.store.tombstone(envelopes[1].id))

        // Bob meldet den Zustellweg samt Quittung des ersetzten Umschlags (gesammelt nach drei Sekunden).
        var route: StoredEnvelope?
        try await eventually("Zustellweg von Bob", timeout: 8) {
            route = bob.core.store.mailboxCandidates(recipient: alice.key, now: Store.now()).first { e in
                guard let opened = try? EnvelopeCrypto.open(alice.keys, try Envelope.decode(e.data)), case .route(let entries) = try? Payload.decode(opened.payload) else { return false }
                return entries.contains { $0.envelope.hex == envelopes[0].id && $0.via == RouteInfo.Via.mailbox && $0.ack?.count == 32 }
            }
            return route != nil
        }
        let opened = try EnvelopeCrypto.open(alice.keys, try Envelope.decode(route!.data))
        let arrival = EnvelopeArrival(envelopeId: route!.id, via: .relay, fromSender: false, hops: 1, expiresAt: route!.expiresAt, mailbox: true, ack: opened.ackSecret)
        try await alice.core.envelopeOpened(sender: bob.key, payload: opened.payload, arrival: arrival)
        XCTAssertNil(alice.core.store.envelope(envelopes[0].id), "nach der Quittung verworfen")
        XCTAssertEqual(alice.core.store.groupReceipts(chat: group, messageId: id)[bob.key], .delivered)
        XCTAssertNotNil(alice.core.store.envelope(envelopes[1].id), "Carols Umschlag wartet weiter")
    }

    func testPseudonymsAndSingleRecipientsKeepTheOldWay() async throws {
        let alice = try await peer("Alice"), bob = try await peer("Bob")
        _ = await alice.core.ensureContact(bob.key, name: "Bob")
        let fans = await alice.core.mailbox.fans
        // Von einem Pseudonym (anonyme Gruppe) nie – das Ablage-Token gehört zur Hauptidentität.
        let fromPseudonym = try await alice.core.seal(.lastSeen(at: 1), to: bob.key, messageId: nil, from: KeyPair.generate(), fan: true)
        XCTAssertNil(fans.ref(fromPseudonym))
        XCTAssertEqual(alice.core.store.envelope(fromPseudonym)?.mailbox, MailboxState.never)
        // Einzelnachricht: kein Verweis.
        let id = try await alice.core.sendText("Nur für dich", to: bob.key)
        let e = try XCTUnwrap(alice.core.store.mailboxCandidates(recipient: bob.key, now: Store.now()).first { $0.messageId == id })
        XCTAssertNil(fans.ref(e.id))
        // Ein Shared an ein Pseudonym wird verworfen (der Umschlag trotzdem quittiert).
        let blob = try SharedContent.seal(try Payload.message(MessagePayload(id: "x", sentAt: 1, text: "x")).encode())
        let shared = try Payload.shared(SharedContent.pointer(blob, replaces: Crypto.randomBytes(16), ack: Crypto.randomBytes(32))).encode()
        var arrival = EnvelopeArrival(envelopeId: "00", via: .relay, fromSender: false, hops: 1, expiresAt: Store.now() + 60_000, mailbox: true, ack: nil)
        arrival.recipient = KeyPair.generate().publicKey.hex
        arrival.blob = blob.data
        try await bob.core.envelopeOpened(sender: alice.key, payload: shared, arrival: arrival)
        XCTAssertFalse(bob.core.store.messages(chat: alice.key).contains { $0.id == "x" })
    }
}
