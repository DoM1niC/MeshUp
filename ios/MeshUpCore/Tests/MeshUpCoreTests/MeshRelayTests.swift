import Foundation
import XCTest
@testable import MeshUpCore

/// „Nachrichten für andere weiterreichen“ (Engine/MeshRelay.swift) zwischen drei echten Kernen über Speicher-Ströme: Anna schreibt Cem,
/// der nicht da ist; Ben steht daneben, trägt den Umschlag und gibt ihn Cem, als er vorbeikommt. Die Quittung räumt überall auf.
final class MeshRelayTests: XCTestCase {
    private struct Peer {
        let key: String
        let core: Messenger
    }

    private var peers = [Peer]()

    override func tearDown() async throws {
        for p in peers { await p.core.stop() }
        peers = []
    }

    private func peer(_ name: String) async throws -> Peer {
        let keys = KeyPair.generate()
        let core = try Messenger(identity: keys, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        await core.setProfileName(name)
        await core.start()
        let p = Peer(key: keys.publicKey.hex, core: core)
        peers.append(p)
        return p
    }

    private func befriend(_ a: Peer, _ b: Peer) {
        for (x, y) in [(a, b), (b, a)] {
            x.core.store.upsert(Contact(key: y.key, name: "Kontakt", saved: true, createdAt: 1))
        }
    }

    private func link(_ a: Peer, _ b: Peer, kind: TransportKind = .lan) async {
        let (x, y) = MemoryStream.pair()
        let ea = await a.core.engine, eb = await b.core.engine
        async let one = ea.accept(stream: x, kind: kind, initiator: true)
        async let two = eb.accept(stream: y, kind: kind, initiator: false)
        _ = await (one, two)
    }

    private func unlink(_ a: Peer, _ b: Peer) async throws {
        await a.core.engine.disconnect(b.key)
        await b.core.engine.disconnect(a.key)
        try await waitFor("getrennt") {
            let one = await a.core.engine.hasLink(b.key), two = await b.core.engine.hasLink(a.key)
            return !one && !two
        }
    }

    private struct WaitTimeout: Error {}

    private func waitFor(_ what: String, timeout: TimeInterval = 15, _ condition: () async -> Bool) async throws {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if await condition() { return }
            try await Task.sleep(nanoseconds: 20_000_000)
        }
        XCTFail("Zeitüberschreitung: \(what)")
        throw WaitTimeout()
    }

    func testCarriedToAbsentRecipientAndCleanedUp() async throws {
        let anna = try await peer("Anna"), ben = try await peer("Ben"), cem = try await peer("Cem")
        befriend(anna, cem)
        await link(anna, ben)
        let id = try await anna.core.send(OutgoingMessage(text: "Bis gleich"), to: cem.key)
        // Neben der Nachricht geht an Cem auch das Profil hinaus – Ben trägt alles, was Anna für ihn hat.
        let tag = EnvelopeCrypto.tagFor(Data(hex: cem.key)!).hex
        try await waitFor("Ben trägt Annas Umschläge") {
            let own = Set(anna.core.store.envelopeIds(tag: tag, now: Store.now()))
            return !own.isEmpty && own == Set(ben.core.store.carriedIds(tag: tag, now: Store.now()))
        }
        XCTAssertNil(ben.core.store.message(id, chat: anna.key), "Ben kann ihn nicht lesen")
        XCTAssertNil(ben.core.store.message(id, chat: cem.key))
        try await waitFor("ein Haken") { anna.core.store.message(id, chat: cem.key)?.status == .sent }
        let receipt = anna.core.store.receipts(chat: cem.key, messageId: id).first
        XCTAssertEqual(receipt?.sentPath, RouteInfo.Via.relayed)

        // Anna ist weg, Ben trifft Cem.
        try await unlink(anna, ben)
        await link(ben, cem)
        try await waitFor("Cem hat die Nachricht") { cem.core.store.message(id, chat: anna.key)?.text == "Bis gleich" }
        try await waitFor("Ben räumt auf") { ben.core.store.carriedIds(tag: tag, now: Store.now()).isEmpty }

        // Ben trifft Anna wieder: Die Quittung kommt mit, und Cems Bestätigung reist denselben Weg zurück.
        await link(ben, anna)
        try await waitFor("zwei Haken") { (anna.core.store.message(id, chat: cem.key)?.status ?? .pending).rawValue >= MessageStatus.delivered.rawValue }
        try await waitFor("Anna räumt auf") { anna.core.store.envelopeIds(tag: tag, now: Store.now()).isEmpty }
    }

    /// Eine Quittung, die einen Träger erreicht, sagt er seinen anderen Verbindungen weiter.
    func testReceiptIsPassedOn() async throws {
        let anna = try await peer("Anna"), ben = try await peer("Ben"), cem = try await peer("Cem")
        befriend(anna, cem)
        await link(anna, ben)
        await link(ben, cem)
        let id = try await anna.core.send(OutgoingMessage(text: "Über Ben"), to: cem.key)
        try await waitFor("Cem hat die Nachricht") { cem.core.store.message(id, chat: anna.key) != nil }
        try await waitFor("zwei Haken") { (anna.core.store.message(id, chat: cem.key)?.status ?? .pending).rawValue >= MessageStatus.delivered.rawValue }
    }

    func testNothingCarriedWhenOffOrOverNode() async throws {
        let anna = try await peer("Anna"), ben = try await peer("Ben"), cem = try await peer("Cem"), dora = try await peer("Dora")
        befriend(anna, cem)
        await ben.core.setMeshRelayEnabled(false)
        await link(anna, ben)
        await link(anna, dora, kind: .relay)
        let id = try await anna.core.send(OutgoingMessage(text: "Niemand trägt mich"), to: cem.key)
        try await Task.sleep(nanoseconds: 400_000_000)
        XCTAssertEqual(ben.core.store.relayStats().count, 0, "ausgeschaltet")
        XCTAssertEqual(dora.core.store.relayStats().count, 0, "über den Mesh-Node trägt niemand")
        XCTAssertEqual(anna.core.store.message(id, chat: cem.key)?.status, .pending)
        let hello = await ben.core.currentHello(), other = await dora.core.currentHello()
        XCTAssertFalse(hello.relay)
        XCTAssertTrue(other.relay)
    }

    private func carried(_ n: Int, size: Int, from: String = "x", expires: Int64 = .max) -> CarriedEnvelope {
        CarriedEnvelope(id: String(format: "%032d", n), tag: "t", ackHash: "h", createdAt: 1, expiresAt: expires, hops: 1, data: Data(count: size), receivedFrom: from, storedAt: Int64(n))
    }

    func testStorageLimitDropsOldestFirst() async throws {
        let ben = try await peer("Ben")
        let store = ben.core.store
        for n in 0..<100 { try store.carry(carried(n, size: 200_000)) }
        XCTAssertEqual(store.relayStats(), RelayStats(count: 100, bytes: 20_000_000))
        await ben.core.setMeshRelayLimitMb(16)
        let stats = await ben.core.meshRelayStats()
        XCTAssertLessThanOrEqual(stats.bytes, Int64(Double(16 << 20) * MeshRelay.lowWater))
        XCTAssertGreaterThan(stats.count, 50)
        XCTAssertNil(store.carried(carried(0, size: 0).id), "das Älteste zuerst")
        XCTAssertNotNil(store.carried(carried(99, size: 0).id))
        await ben.core.clearMeshRelay()
        XCTAssertEqual(store.relayStats(), RelayStats())
    }

    func testHeadsKnownAndExpiry() throws {
        let store = try Store(path: nil)
        try store.carry(carried(1, size: 10, from: "a"))
        try store.carry(carried(2, size: 20, from: "b", expires: 500))
        XCTAssertEqual(store.carriedHeads(except: "a", now: 100).map(\.size), [20])
        XCTAssertEqual(store.carriedHeads(except: "c", now: 600).map(\.size), [10])
        store.insertTombstone(id: "zz", ackSecret: nil, now: 1, expiresAt: 900)
        XCTAssertEqual(store.knownEnvelopes([carried(1, size: 0).id, "zz", "neu"]), [carried(1, size: 0).id, "zz"])
        store.dropExpiredCarried(now: 600)
        XCTAssertEqual(store.relayStats().count, 1)
        XCTAssertEqual(store.relayLimitMb, 64)
        XCTAssertTrue(store.relayEnabled)
    }
}
