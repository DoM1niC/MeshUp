import Foundation
import XCTest
@testable import MeshUpCore

/// Suchen rund um Gruppen und Communitys: Mitgliedersuche der Gruppeninfo, gefaltete Suche, „Alle Mitglieder“ einer Community
/// (Vectors/kotlin-members.json aus IosMembersVectorsTest.kt), Suche und Filter im Reiter „Communitys“ (CommunityFilterTest.kt)
/// und die Regeln der Kontaktanfrage aus einer Gruppe (ContactRequestsTest.kt).
final class MemberSearchTests: XCTestCase {
    private var vectors: [String: Any] {
        get throws { try Repo.json("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-members.json") }
    }

    private func texts(_ c: [String: Any]) -> [String?] {
        (c["texts"] as? [Any] ?? []).map { $0 as? String }
    }

    // ------------------------------------------------------------ Vektoren der App

    func testMemberSearchCasesOfTheApp() throws {
        let v = try vectors
        for c in v.list("memberMatch") {
            XCTAssertEqual(MemberSearch.matches(c.str("query"), texts(c)), c["expect"] as? Bool, c.str("name"))
        }
        for c in v.list("memberFilter") {
            let members = c.list("members")
            let found = MemberSearch.filter(members, query: c.str("query")) { texts($0) }.map { $0.str("name") }
            XCTAssertEqual(found, c["expect"] as? [String], c.str("name"))
        }
        for c in v.list("memberShows") {
            XCTAssertEqual(MemberSearch.shows(Int(c.int("count"))), c["expect"] as? Bool, "\(c.int("count")) Mitglieder")
        }
        for c in v.list("normalize") {
            XCTAssertEqual(MemberSearch.normalize(c.str("text")), c.str("normalized"), c.str("text"))
        }
        XCTAssertFalse(MemberSearch.matches("x", []))
        XCTAssertEqual(MemberSearch.clean("ab\ncd"), "abcd")
        XCTAssertEqual(MemberSearch.clean(String(repeating: "x", count: 80)).count, MemberSearch.maxQuery)
    }

    func testTextFoldLikeTheApp() throws {
        let v = try vectors
        for c in v.list("fold") {
            XCTAssertEqual(TextFold.fold(c.str("text")), c.str("folded"), c.str("text"))
        }
        for c in v.list("find") {
            let matches = TextFold.findAll(c.str("text"), c.str("query")).map { [$0.start, $0.end] }
            XCTAssertEqual(matches, c["matches"] as? [[Int]], "\(c.str("text")) / \(c.str("query"))")
        }
        for c in v.list("contains") {
            XCTAssertEqual(TextFold.contains(c.str("text"), c.str("query")), c["expect"] as? Bool, "\(c.str("text")) / \(c.str("query"))")
        }
        XCTAssertFalse(TextFold.contains(nil, "a"))
    }

    func testTextFoldRangesMarkTheOriginal() throws {
        let text = "Große Straße in Süd"
        let m = try XCTUnwrap(TextFold.find(text, "strasse"))
        XCTAssertEqual(TextFold.range(of: m, in: text).map { String(text[$0]) }, "Straße")
        let decomposed = "Jose\u{301} M\u{fc}ller"
        let j = try XCTUnwrap(TextFold.find(decomposed, "jose"))
        XCTAssertEqual(TextFold.range(of: j, in: decomposed).map { String(decomposed[$0]) }, "Jose\u{301}")
        let emoji = "🏃 Lauftreff"
        let l = try XCTUnwrap(TextFold.find(emoji, "lauf"))
        XCTAssertEqual(TextFold.range(of: l, in: emoji).map { String(emoji[$0]) }, "Lauf")
        XCTAssertNil(TextFold.find(text, ""))
        XCTAssertNil(TextFold.range(of: TextFold.Match(start: 0, end: 99), in: text))
    }

    func testCommunityMemberSearchLikeTheApp() throws {
        for c in try vectors.list("communityMembers") {
            let names = try XCTUnwrap(c["names"] as? [String])
            XCTAssertEqual(CommunityMemberSearch.search(names, query: c.str("query")) { $0 }, c["expect"] as? [String], c.str("query"))
        }
    }

    func testProfileWithViaGroupLikeTheApp() throws {
        for p in try vectors.list("payloads") {
            let decoded = try Payload.decode(hex(p.str("hex")))
            XCTAssertEqual(try decoded.encode().hex, p.str("hex"), p.str("name"))
            guard case .profile(let profile) = decoded else { return XCTFail("kein Profil") }
            XCTAssertEqual(profile.viaGroup, "6f1c3c1e-0000-4000-8000-000000000001")
            XCTAssertTrue(profile.intro)
        }
    }

    // ------------------------------------------------------------ Reiter „Communitys“ (CommunityFilterTest.kt)

    private func community(_ id: String, _ name: String, description: String? = nil, groups: [CommunityGroupEntry] = [],
                           dissolved: Bool = false, createdAt: Int64 = 0) -> CommunityInfo {
        var c = CommunityInfo(id: id, name: name, version: 1, createdAt: createdAt)
        c.description = description
        c.groups = groups
        c.active = !dissolved
        return c
    }

    private func entry(_ id: String, _ name: String, announcement: Bool = false, members: Int = 3) -> CommunityGroupEntry {
        CommunityGroupEntry(groupId: id, name: name, admins: [], members: members, announcement: announcement, position: 0)
    }

    private func chat(_ id: String, _ name: String, community: String, unread: Int = 0, at: Int64 = 0, active: Bool = true,
                      version: Int64 = 5) -> ChatSummary {
        var g = GroupInfo(id: id, name: name, version: version, active: active, createdAt: at)
        g.communityId = community
        var s = ChatSummary(contact: Contact(key: id, name: name, saved: true, createdAt: at), last: nil, unread: unread)
        s.group = g
        return s
    }

    func testOverviewBlocksAndOrder() {
        let familie = community("c", "Familie", description: "Nur wir",
                                groups: [entry("c0", "Familie", announcement: true), entry("c1", "Urlaubsplanung"), entry("c2", "Geburtstage"),
                                         entry("c3", "")])
        let alt = community("z", "Alt", groups: [entry("z1", "Alte Gruppe")], dissolved: true, createdAt: 99)
        let chats = [
            chat("c0", "Familie", community: "c", at: 5), chat("c1", "Urlaubsplanung", community: "c", unread: 2, at: 10),
            // Angefragt: Platzhalter ohne Stand.
            chat("c2", "Geburtstage", community: "c", active: false, version: 0),
            chat("z1", "Alte Gruppe", community: "z", unread: 4, at: 50),
            // Gehört laut eigenem Stand nicht (mehr) zur Community.
            chat("x1", "Fremd", community: "y"),
        ]
        let blocks = CommunityFilter.overview([alt, familie], chats: chats)
        XCTAssertEqual(blocks.map(\.community.name), ["Familie", "Alt"], "aufgelöste ans Ende")
        let f = blocks[0]
        XCTAssertEqual(f.announcement?.id, "c0")
        XCTAssertEqual(f.groups.map(\.id), ["c1"])
        XCTAssertEqual(f.count, 2)
        XCTAssertEqual(f.unread, 1)
        XCTAssertEqual(f.lastActivity, 10)
        XCTAssertEqual(f.unjoined.map(\.name), ["Geburtstage"], "ohne Ankündigungen, beigetretene und namenlose")
        XCTAssertTrue(f.unjoined[0].pending)
        // Gesperrte Chats stehen nicht in der Übersicht.
        XCTAssertNil(CommunityFilter.overview([familie], chats: chats, hidden: ["c0"])[0].announcement)
        // Mit Neuem zuerst, dann nach Namen.
        let a = community("a", "Anna", groups: [entry("a1", "A")]), b = community("b", "Bea", groups: [entry("b1", "B")])
        let order = CommunityFilter.overview([a, b], chats: [chat("a1", "A", community: "a", at: 1), chat("b1", "B", community: "b", at: 2)])
        XCTAssertEqual(order.map(\.community.name), ["Bea", "Anna"])
        XCTAssertEqual(CommunityFilter.overview([b, a], chats: []).map(\.community.name), ["Anna", "Bea"])
    }

    func testPreviewShowsThreeNewestGroups() {
        let c = community("v", "Verein", groups: (0..<5).map { entry("v\($0)", "Gruppe \($0)") })
        let chats = (0..<5).map { chat("v\($0)", "Gruppe \($0)", community: "v", at: Int64($0)) }
        let block = CommunityFilter.overview([c], chats: chats)[0]
        XCTAssertEqual(block.preview.map(\.id), ["v4", "v3", "v2"])
    }

    private var sample: [CommunityBlock] {
        let verein = community("a", "Sportverein", description: "Fußball und Tennis", groups: [entry("a1", "Training")])
        let familie = community("c", "Familie", description: "Nur wir", groups: [entry("c0", "Familie", announcement: true), entry("c1", "Urlaubsplanung")])
        return CommunityFilter.overview([verein, familie], chats: [
            chat("a1", "Training", community: "a", unread: 2, at: 3), chat("c0", "Familie", community: "c", at: 2),
            chat("c1", "Urlaubsplanung", community: "c", at: 1),
        ])
    }

    func testFilterUnreadAndSearch() {
        let all = sample
        let names = { (key: String, q: String) in CommunityFilter.apply(all, key: key, query: q).map(\.community.name) }
        XCTAssertEqual(names(CommunityFilter.unread, ""), ["Sportverein"])
        XCTAssertEqual(CommunityFilter.unreadCount(all), 1)
        XCTAssertEqual(names(CommunityFilter.all, "  "), ["Sportverein", "Familie"])
        XCTAssertEqual(names(CommunityFilter.all, "tennis"), ["Sportverein"], "Beschreibung")
        XCTAssertEqual(names(CommunityFilter.all, "nur WIR"), ["Familie"])
        XCTAssertEqual(names(CommunityFilter.all, "urlaub"), ["Familie"], "Gruppenname")
        XCTAssertEqual(names(CommunityFilter.all, " Familie "), ["Familie"], "Ankündigungen")
        XCTAssertEqual(names(CommunityFilter.all, "FUSSBALL"), ["Sportverein"], "gefaltet")
        XCTAssertTrue(names(CommunityFilter.all, "gibtsnicht").isEmpty)
        XCTAssertTrue(names(CommunityFilter.unread, "urlaub").isEmpty, "Suche und Filter zusammen")
        XCTAssertEqual(CommunityFilter.active("net:matrix"), CommunityFilter.all, "unbekannter Chip: Alle")
        XCTAssertEqual(CommunityFilter.active(CommunityFilter.unread), CommunityFilter.unread)
        XCTAssertTrue(CommunityFilter.showsChips(all))
        XCTAssertFalse(CommunityFilter.showsChips(Array(all.prefix(1))))
    }

    func testDissolvedDoNotCountAsUnread() {
        let alt = community("z", "Alt", groups: [entry("z1", "Alte Gruppe")], dissolved: true)
        let neu = community("m", "Neu", groups: [entry("m1", "Neu")])
        let blocks = CommunityFilter.overview([alt, neu], chats: [chat("z1", "Alte Gruppe", community: "z", unread: 4, at: 9),
                                                                 chat("m1", "Neu", community: "m", unread: 1)])
        XCTAssertEqual(CommunityFilter.unreadCount(blocks), 1)
        XCTAssertEqual(CommunityFilter.apply(blocks, key: CommunityFilter.unread, query: "").map(\.community.name), ["Neu"])
        XCTAssertEqual(blocks.map(\.community.name), ["Neu", "Alt"])
    }

    func testHitsShowMatchingGroupsInsteadOfNewest() throws {
        let verein = community("v", "Verein", groups: [entry("v0", "Verein", announcement: true), entry("v1", "Vorstand"), entry("v2", "Jugend"),
                                                       entry("v3", "Senioren"), entry("v4", "Jugendtraining"), entry("x1", "Lauftreff Süd")])
        let chats = [chat("v0", "Verein", community: "v", at: 9)] + ["Vorstand", "Jugend", "Senioren", "Jugendtraining"].enumerated().map {
            chat("v\($0.offset + 1)", $0.element, community: "v", at: Int64(5 - $0.offset))
        }
        let block = CommunityFilter.overview([verein], chats: chats)[0]
        // Nur der Name der Community passt: normale Vorschau.
        XCTAssertNil(CommunityFilter.hits(block, query: "verein"))
        XCTAssertNil(CommunityFilter.hits(block, query: ""))
        XCTAssertEqual(CommunityFilter.hits(block, query: "jugend")?.groups.map(\.id), ["v2", "v4"])
        // Nicht beigetretene Gruppen (Community-Stand) werden gefunden.
        let hits = try XCTUnwrap(CommunityFilter.hits(block, query: "sud"))
        XCTAssertTrue(hits.groups.isEmpty)
        XCTAssertEqual(hits.unjoined.map(\.name), ["Lauftreff Süd"])
        XCTAssertEqual(CommunityFilter.apply([block], key: CommunityFilter.all, query: "sud").count, 1)
    }

    func testPageEntriesChatIdsAndMessages() {
        let entries = ["Ankündigungen", "Lauftreff Süd", "Intervall"]
        XCTAssertEqual(CommunityFilter.filterEntries(entries, query: "sud") { $0 }, ["Lauftreff Süd"])
        XCTAssertEqual(CommunityFilter.filterEntries(entries, query: " ") { $0 }, entries)
        XCTAssertEqual(CommunityFilter.chatIds(sample), ["a1", "c0", "c1"])
        XCTAssertFalse(CommunityFilter.searchesMessages(" a "))
        XCTAssertTrue(CommunityFilter.searchesMessages("ab"))
    }

    // ------------------------------------------------------------ Kontaktanfrage aus einer Gruppe (ContactRequestsTest.kt)

    private let groupId = "6f1c3c1e-0000-4000-8000-000000000001"
    private let otherGroup = "6f1c3c1e-0000-4000-8000-000000000002"
    private let anna = String(repeating: "a", count: 64)
    private let ben = String(repeating: "b", count: 64)
    private let pseudonym = String(repeating: "c", count: 64)

    private var group: GroupInfo { GroupInfo(id: groupId, name: "Familie", version: 5, active: true, createdAt: 0) }

    private func member(_ key: String? = nil, anonymous: Bool = false) -> GroupMemberInfo {
        GroupMemberInfo(key: key ?? ben, name: "Ben aus der Gruppe", anonymous: anonymous)
    }

    private func contact(saved: Bool = false, blocked: Bool = false) -> Contact {
        var c = Contact(key: ben, name: "Ben", saved: saved, createdAt: 1)
        c.blocked = blocked
        return c
    }

    func testContactRequestOfferedForMembersThatAreNoSavedContact() {
        XCTAssertTrue(ContactRequests.offer(group: group, member: member(), contact: contact(), mine: false))
        XCTAssertTrue(ContactRequests.offer(group: group, member: member(), contact: nil, mine: false), "noch gar kein Kontakt")
        XCTAssertFalse(ContactRequests.offer(group: group, member: member(), contact: contact(saved: true), mine: false))
        XCTAssertFalse(ContactRequests.offer(group: group, member: member(), contact: contact(blocked: true), mine: false))
    }

    func testContactRequestNeverForMeAnonymousOrAsPseudonym() {
        XCTAssertFalse(ContactRequests.offer(group: group, member: member(anna), contact: nil, mine: true), "nicht ich")
        XCTAssertFalse(ContactRequests.offer(group: group, member: member(pseudonym, anonymous: true), contact: nil, mine: false))
        var anonymousSelf = group
        anonymousSelf.selfKey = pseudonym
        XCTAssertFalse(ContactRequests.offer(group: anonymousSelf, member: member(), contact: contact(), mine: false))
        XCTAssertNil(ContactRequests.viaGroup(anonymousSelf))
        // Kontakte im Netz, kein Mitglied, keine Gruppe.
        XCTAssertFalse(ContactRequests.offer(group: group, member: member("x:ac8bed5d:wa-gerda"), contact: nil, mine: false))
        XCTAssertFalse(ContactRequests.offer(group: group, member: nil, contact: nil, mine: false))
        XCTAssertFalse(ContactRequests.offer(group: nil, member: member(), contact: nil, mine: false))
        XCTAssertNil(ContactRequests.viaGroup(GroupInfo(id: "familie", name: "Familie", version: 1, active: true, createdAt: 0)))
        XCTAssertEqual(ContactRequests.viaGroup(group), groupId)
    }

    func testReceiverNamesOnlyAGroupItKnowsWithTheSenderInIt() {
        let members = [member(anna), member()]
        XCTAssertEqual(ContactRequests.groupTitle(viaGroup: groupId, group: group, members: members, sender: ben), "Familie")
        XCTAssertNil(ContactRequests.groupTitle(viaGroup: groupId, group: nil, members: members, sender: ben))
        XCTAssertNil(ContactRequests.groupTitle(viaGroup: otherGroup, group: group, members: members, sender: ben))
        XCTAssertNil(ContactRequests.groupTitle(viaGroup: nil, group: group, members: members, sender: ben))
        XCTAssertNil(ContactRequests.groupTitle(viaGroup: groupId, group: group, members: [member(anna)], sender: ben))
        XCTAssertNil(ContactRequests.groupTitle(viaGroup: groupId, group: group, members: [member(ben, anonymous: true)], sender: ben))
        var anonymousSelf = group
        anonymousSelf.selfKey = pseudonym
        XCTAssertNil(ContactRequests.groupTitle(viaGroup: groupId, group: anonymousSelf, members: members, sender: ben))
        var blank = group
        blank.name = " "
        XCTAssertNil(ContactRequests.groupTitle(viaGroup: groupId, group: blank, members: members, sender: ben))
        var renamed = group
        renamed.name = "Wandergruppe"
        XCTAssertEqual(ContactRequests.groupTitle(viaGroup: groupId, group: renamed, members: members, sender: ben), "Wandergruppe")
    }
}
