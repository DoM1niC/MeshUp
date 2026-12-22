import Foundation
import XCTest
@testable import MeshUpCore

/// Empfänger nehmen je Löschung 200 und je Lesebestätigung 500 IDs an: Mehr muss in Teilen hinausgehen, sonst bliebe der Rest stehen.
final class ChunkedControlTests: XCTestCase {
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

    /// [count] Nachrichten von [from] bei beiden, ohne sie einzeln zu verschicken.
    private func history(_ count: Int, _ from: Peer, _ to: Peer) -> [String] {
        let now = Store.now()
        return (0..<count).map { i in
            let id = "m\(i)"
            for (peer, chat, out) in [(from, to.key, true), (to, from.key, false)] {
                peer.core.store.insert(ChatMessage(id: id, chat: chat, outgoing: out, kind: .text, text: "Text \(i)", sentAt: now, receivedAt: now,
                                                   status: .delivered, read: out, replyTo: nil, expiresAt: 0, edited: false, deleted: false))
            }
            return id
        }
    }

    func testChunks() {
        XCTAssertEqual([Int]().chunks(of: 2), [])
        XCTAssertEqual([1, 2].chunks(of: 2), [[1, 2]])
        XCTAssertEqual([1, 2, 3, 4, 5].chunks(of: 2), [[1, 2], [3, 4], [5]])
    }

    func testManyDeletionsAllArrive() async throws {
        let alice = try await peer("Alice"), bob = try await peer("Bob")
        _ = await alice.core.ensureContact(bob.key, name: "Bob")
        _ = await bob.core.ensureContact(alice.key, name: "Alice")
        let ids = history(Messenger.maxDeleteIds + 5, alice, bob)

        try await alice.core.deleteForAll(ids, in: bob.key)
        let sent = try await deliver(alice, bob)
        XCTAssertEqual(sent, 2)
        XCTAssertEqual(ids.filter { bob.core.store.message($0, chat: alice.key)?.deleted != true }, [])
    }

    func testManyReadReceiptsAllArrive() async throws {
        let alice = try await peer("Alice"), bob = try await peer("Bob")
        _ = await alice.core.ensureContact(bob.key, name: "Bob")
        _ = await bob.core.ensureContact(alice.key, name: "Alice")
        let ids = history(Messenger.maxReadIds + 5, alice, bob)

        await bob.core.markRead(chat: alice.key)
        let sent = try await deliver(bob, alice)
        XCTAssertEqual(sent, 2)
        XCTAssertEqual(ids.filter { alice.core.store.message($0, chat: bob.key)?.status != .read }, [])
    }
}
