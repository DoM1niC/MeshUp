import Foundation
import XCTest
@testable import MeshUpCore

/// Weitergabe von Notrufen in der Nähe (SosFlood, wie SosFloodTest der App): Annahme je Stand einmal, Weiterreichen mit Hops,
/// Fälschungen, Eigenes, Fristen, Ratenbegrenzung und Nachreichen an neue Verbindungen.
final class SosFloodTests: XCTestCase {
    private var now: Int64 = 1_800_000_000_000
    private let me = KeyPair.generate()
    private let anna = KeyPair.generate()

    private func flood() -> SosFlood {
        SosFlood(myKey: me.publicKey.hex, clock: { [unowned self] in self.now })
    }

    private func beacon(_ key: KeyPair, id: Data = Data(repeating: 7, count: 16), seq: Int = 0, ended: Bool = false, maxHops: Int = 6,
                        hops: Int = 0, startedAgo: Int64 = 60_000) throws -> SosBeacon {
        var b = try SosBeacon(id: id, key: key.publicKey, name: "Anna", startedAt: now - startedAgo, seq: seq, sentAt: now, lat: 52.5, lon: 13.4,
                              accuracy: 10, locatedAt: now, text: "Hilfe", ended: ended, maxHops: maxHops).signed(privateKey: key.privateKey)
        b.hops = hops
        return b
    }

    private func accepted(_ r: SosFlood.Result) -> (SosBeacon, Data?, Bool)? {
        if case .accepted(let b, let f, let first) = r { return (b, f, first) }
        return nil
    }

    private func reason(_ r: SosFlood.Result) -> SosFlood.Reason? {
        if case .dropped(let reason) = r { return reason }
        return nil
    }

    func testAcceptsOnceAndForwardsWithOneMoreHop() throws {
        let f = flood()
        let b = try beacon(anna, hops: 2)
        let first = try XCTUnwrap(accepted(f.receive(peer: "p1", b.encode())))
        XCTAssertTrue(first.2)
        let forwarded = try XCTUnwrap(first.1.flatMap(SosBeacon.decode))
        XCTAssertEqual(forwarded.hops, 3)
        XCTAssertTrue(forwarded.verify(), "Hops sind nicht signiert")
        XCTAssertEqual(reason(f.receive(peer: "p2", b.encode())), .duplicate)
    }

    func testUpdatesForwardAtMostEvery20sButTheEndAlways() throws {
        let f = flood()
        XCTAssertNotNil(accepted(f.receive(peer: "p", try beacon(anna, seq: 0).encode()))?.1)
        now += 5_000
        let update = try XCTUnwrap(accepted(f.receive(peer: "p", try beacon(anna, seq: 1).encode())))
        XCTAssertNil(update.1, "zu bald nach dem letzten Weiterreichen")
        XCTAssertFalse(update.2)
        now += 1_000
        XCTAssertNotNil(accepted(f.receive(peer: "p", try beacon(anna, seq: 2, ended: true).encode()))?.1, "das Ende immer")
        XCTAssertEqual(reason(f.receive(peer: "p", try beacon(anna, seq: 3).encode())), .outdated, "nach dem Ende nichts mehr")
        XCTAssertEqual(reason(f.receive(peer: "p", try beacon(anna, seq: 1).encode())), .outdated)
    }

    func testHopLimitStopsForwarding() throws {
        let f = flood()
        let r = try XCTUnwrap(accepted(f.receive(peer: "p", try beacon(anna, maxHops: 3, hops: 3).encode())))
        XCTAssertNil(r.1)
    }

    func testDropsForgedOwnConflictingExpiredAndMalformed() throws {
        let f = flood()
        var forged = try beacon(anna)
        forged.text = "Falsch"
        XCTAssertEqual(reason(f.receive(peer: "p", forged.encode())), .badSignature)
        XCTAssertEqual(reason(f.receive(peer: "p", try beacon(me).encode())), .own)
        XCTAssertNotNil(accepted(f.receive(peer: "p", try beacon(anna).encode())))
        XCTAssertEqual(reason(f.receive(peer: "p", try beacon(KeyPair.generate(), seq: 1).encode())), .conflict, "die ID gehört Anna")
        XCTAssertEqual(reason(f.receive(peer: "p", try beacon(anna, id: Data(repeating: 9, count: 16), startedAgo: 49 * 3600_000).encode())), .expired)
        XCTAssertEqual(reason(f.receive(peer: "p", Data([1, 2, 3]))), .malformed)
    }

    func testRateLimitsPerLinkAndPerSender() throws {
        let f = flood()
        for i in 0..<SosFlood.linkBurst { _ = f.receive(peer: "spam", Data([UInt8(i)])) }
        XCTAssertEqual(reason(f.receive(peer: "spam", Data([0]))), .rateLink)
        now += SosFlood.linkRefillMs
        XCTAssertEqual(reason(f.receive(peer: "spam", Data([0]))), .malformed, "ein Token nachgefüllt")
        // Höchstens drei laufende Notrufe je Absender.
        for i in 0..<SosFlood.maxIdsPerKey {
            XCTAssertNotNil(accepted(f.receive(peer: "p\(i)", try beacon(anna, id: Data(repeating: UInt8(i), count: 16)).encode())))
        }
        XCTAssertEqual(reason(f.receive(peer: "q", try beacon(anna, id: Data(repeating: 99, count: 16)).encode())), .rateSender)
    }

    func testReplaysRunningAndRecentlyEndedToNewLinks() throws {
        let f = flood()
        let own = try beacon(me, id: Data(repeating: 1, count: 16))
        _ = f.originate(own)
        _ = f.receive(peer: "p", try beacon(anna).encode())
        XCTAssertEqual(f.replay().count, 2)
        XCTAssertEqual(reason(f.receive(peer: "p", own.encode())), .own, "das eigene Echo fällt weg")
        now += SosFlood.replayActiveMs + 1
        XCTAssertTrue(f.replay().isEmpty, "zu alt für neue Verbindungen")
    }
}
