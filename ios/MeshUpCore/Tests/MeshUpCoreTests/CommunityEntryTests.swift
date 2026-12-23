@testable import MeshUpCore
import XCTest

/// Suche und Chips über MeshUp- und Netz-Communitys zusammen (CommunityFilterTest.kt der App).
final class CommunityEntryTests: XCTestCase {
    private func net(_ id: String, _ network: String, _ title: String, groups: [String] = [], topic: String? = nil, at: Int64 = 0) throws -> NetCommunityBlock {
        func info(_ id: String, _ title: String, _ kind: String) throws -> NetChatInfo {
            NetChatInfo(id: id, bridge: "b", remoteId: id, network: network, kind: kind, title: title, topic: kind == "space" ? topic : nil, createdAt: 0)
        }
        return try NetCommunityBlock(space: info(id, title, "space"), announcements: nil, groups: groups.map { try info(id + "/" + $0, $0, "group") }, lastActivity: at)
    }

    func testSourcesOnlyFromTwo() throws {
        let a = try net("x:1", "whatsapp", "Verein", at: 2), b = try net("x:2", "matrix", "Dorf", at: 5)
        XCTAssertEqual(CommunityFilter.sources(CommunityFilter.merge([], [(a, 0)])), [])
        let both = CommunityFilter.merge([], [(a, 1), (b, 0)])
        XCTAssertEqual(both.map(\.id), ["x:2", "x:1"], "Neueste zuerst")
        XCTAssertEqual(CommunityFilter.sources(both), ["net:matrix", "net:whatsapp"])
        XCTAssertEqual(CommunityFilter.sources(both) { $0 == "matrix" ? "Z" : "A" }, ["net:whatsapp", "net:matrix"], "nach angezeigtem Namen")
        XCTAssertEqual(CommunityFilter.unreadBySource(both), ["net:whatsapp": 1])
        XCTAssertEqual(CommunityFilter.unreadCount(both), 1)
    }

    func testActiveFallsBackToAll() {
        XCTAssertEqual(CommunityFilter.active("net:matrix", sources: ["mesh", "net:matrix"]), "net:matrix")
        XCTAssertEqual(CommunityFilter.active("net:matrix", sources: []), CommunityFilter.all)
        XCTAssertEqual(CommunityFilter.active(CommunityFilter.unread, sources: []), CommunityFilter.unread)
        XCTAssertEqual(CommunityFilter.network(of: "net:matrix"), "matrix")
        XCTAssertNil(CommunityFilter.network(of: "mesh"))
    }

    func testSearchAndFilter() throws {
        let a = try net("x:1", "whatsapp", "Verein", groups: ["Lauftreff Süd", "Tennis"], topic: "Sport im Ort"), b = try net("x:2", "matrix", "Dorf")
        let all = CommunityFilter.merge([], [(a, 0), (b, 2)])
        func ids(_ key: String, _ q: String) -> [String] { CommunityFilter.apply(all, key: key, query: q).map(\.id) }
        XCTAssertEqual(ids(CommunityFilter.all, "sud"), ["x:1"], "Gruppe, gefaltet")
        XCTAssertEqual(ids(CommunityFilter.all, "sport"), ["x:1"], "Beschreibung")
        XCTAssertEqual(ids(CommunityFilter.unread, ""), ["x:2"])
        XCTAssertEqual(ids("net:whatsapp", ""), ["x:1"])
        XCTAssertEqual(CommunityFilter.hits(a, query: "sud")?.map(\.title), ["Lauftreff Süd"])
        XCTAssertNil(CommunityFilter.hits(a, query: "verein"))
        XCTAssertEqual(CommunityFilter.chatIds(all), ["x:1/Lauftreff Süd", "x:1/Tennis"])
    }
}
