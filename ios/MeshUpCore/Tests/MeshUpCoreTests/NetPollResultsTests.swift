import Foundation
import XCTest
@testable import MeshUpCore

/// Umfrageergebnisse über die Bridge (Port von NetPollResultsTest.kt): Antwort des Gateways lesen, wann nachgefragt wird, Anzeige mit der
/// eigenen Stimme aus MeshUp, Speicher je Umfrage – und der Zeitpunkt des Endes in der Datenbank.
final class NetPollResultsTests: XCTestCase {
    private func parse(_ json: String, _ options: Int, at: Int64 = 1) throws -> NetPollResult? {
        NetPollResults.parse(try JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any], options: options, at: at)
    }

    func testParsesAnswersByIndex() throws {
        let r = try XCTUnwrap(try parse(#"{"closed":true,"totalVoters":7,"answers":[{"id":"b","index":1,"voters":3,"chosen":true},{"id":"a","index":0,"voters":4},{"id":"x","index":-1,"voters":9}]}"#, 3, at: 100))
        XCTAssertEqual(r, NetPollResult(closed: true, totalVoters: 7, counts: [4, 3, 0], chosen: [1], at: 100))
    }

    func testWithoutAnyIndexTheOrderCounts() throws {
        let json = #"{"totalVoters":3,"answers":[{"id":"a","index":-1,"voters":1},{"id":"b","voters":2,"chosen":true}]}"#
        XCTAssertEqual(try parse(json, 2)?.counts, [1, 2])
        XCTAssertEqual(try parse(json, 2)?.chosen, [1])
        XCTAssertEqual(try parse(json, 3)?.counts, [0, 0, 0], "Passt die Zahl nicht, weiß niemand, welche Antwort gemeint ist")
    }

    func testBadValues() throws {
        let r = try XCTUnwrap(try parse(#"{"closed":"ja","totalVoters":-4,"answers":[{"index":0,"voters":-2},{"index":1,"voters":5.9,"chosen":"true"},{"index":7,"voters":3}]}"#, 2))
        XCTAssertEqual(r, NetPollResult(closed: false, totalVoters: 5, counts: [0, 5], chosen: [], at: 1))
        XCTAssertNil(NetPollResults.parse(nil, options: 2, at: 1))
        XCTAssertNil(try parse(#"{"answers":"keine"}"#, 2))
        XCTAssertNil(try parse(#"{"answers":[]}"#, 0))
        XCTAssertEqual(try parse(#"{"answers":[]}"#, 2)?.totalVoters, 0)
    }

    func testDue() {
        XCTAssertTrue(NetPollResults.due(nil, now: 1_000, force: false))
        XCTAssertFalse(NetPollResults.due(1_000, now: 30_999, force: false))
        XCTAssertTrue(NetPollResults.due(1_000, now: 31_000, force: false))
        XCTAssertTrue(NetPollResults.due(1_000, now: 2_000, force: true))
        XCTAssertFalse(NetPollResults.due(1_000, now: 1_999, force: true))
        XCTAssertTrue(NetPollResults.due(50_000, now: 1_000, force: false), "Uhr zurückgestellt")
    }

    func testViewUsesTheNewerOwnVote() {
        let r = NetPollResult(closed: false, totalVoters: 4, counts: [3, 1, 0], chosen: [0], at: 1_000)
        func view(_ r: NetPollResult, _ local: Set<Int>?, _ at: Int64) -> NetPollView { NetPollResults.view(r, local: local, localAt: at) }
        XCTAssertEqual(view(r, [2], 500), NetPollView(counts: [3, 1, 0], total: 4, mine: [0], closed: false))
        XCTAssertEqual(view(r, nil, 0), NetPollView(counts: [3, 1, 0], total: 4, mine: [0], closed: false))
        XCTAssertEqual(view(r, [2], 2_000), NetPollView(counts: [2, 1, 1], total: 4, mine: [2], closed: false))
        XCTAssertEqual(view(r, [], 2_000), NetPollView(counts: [2, 1, 0], total: 3, mine: [], closed: false))
        var none = r
        none.chosen = []
        XCTAssertEqual(view(none, [1], 2_000), NetPollView(counts: [3, 2, 0], total: 5, mine: [1], closed: false))
        XCTAssertEqual(view(none, [1, 9], 2_000).mine, [1])
    }

    func testCacheThrottlesAndKeepsTheNewest() {
        var cache = NetPollResultCache()
        XCTAssertTrue(cache.claim("p1", now: 1_000, force: false))
        XCTAssertFalse(cache.claim("p1", now: 2_000, force: false))
        XCTAssertFalse(cache.claim("p1", now: 1_500, force: true))
        XCTAssertTrue(cache.claim("p1", now: 2_000, force: true))
        let newer = NetPollResult(closed: false, totalVoters: 1, counts: [1, 0], chosen: [0], at: 5)
        cache.put("p1", newer)
        cache.put("p1", NetPollResult(closed: false, totalVoters: 9, counts: [1, 0], chosen: [0], at: 4))
        XCTAssertEqual(cache.results["p1"], newer)
        for i in 0..<NetPollResults.maxKept { _ = cache.claim("x\(i)", now: 3_000, force: false) }
        XCTAssertNil(cache.results["p1"])
        XCTAssertTrue(cache.claim("p1", now: 3_001, force: false))
    }

    func testClosedAtIsKept() throws {
        let store = try Store(path: nil), chat = String(repeating: "a", count: 64)
        for id in ["p", "q"] {
            store.insert(ChatMessage(id: id, chat: chat, outgoing: true, kind: .text, text: "Wann?", sentAt: 1, receivedAt: 1, status: .sent, read: true,
                                     replyTo: nil, expiresAt: 0, edited: false, deleted: false))
            store.setExtras(chat: chat, id: id, poll: PollInfo(options: ["a", "b"], multiple: false, endsAt: nil), link: nil, thread: nil, forwarded: false)
        }
        XCTAssertEqual(store.message("p", chat: chat)?.pollClosed, false)
        store.closePoll(chat: chat, pollId: "p", votes: [:], at: 5_000)
        XCTAssertEqual(store.message("p", chat: chat)?.pollClosedAt, 5_000)
        // Unbrauchbare Zeit (Zukunft): jetzt.
        store.closePoll(chat: chat, pollId: "q", votes: [:], at: .max)
        XCTAssertLessThanOrEqual(try XCTUnwrap(store.message("q", chat: chat)).pollClosedAt, Store.now())
        XCTAssertEqual(store.message("q", chat: chat)?.pollClosed, true)
    }
}
