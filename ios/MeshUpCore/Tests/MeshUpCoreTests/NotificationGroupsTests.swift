import XCTest
@testable import MeshUpCore

/// Gruppen der Benachrichtigungen (NotificationGroupsTest der App, auf iOS übertragen): feste Stapel je Art, Wegnehmen fasst
/// keine andere an, Ersetzen und erneutes Zeigen derselben Sache melden sich nie erneut (5e68ed38).
final class NotificationGroupsTests: XCTestCase {
    private let anna = String(repeating: "a1", count: 32)
    private let ben = String(repeating: "b2", count: 32)

    func testEveryKindHasItsFixedStack() {
        XCTAssertEqual(NotificationGroups.thread(.message(chat: anna, id: "m1"), concealed: false), anna)
        XCTAssertEqual(NotificationGroups.thread(.message(chat: anna, id: nil), concealed: false), anna)
        XCTAssertEqual(NotificationGroups.thread(.message(chat: anna, id: "m1"), concealed: true), NotificationKeys.concealedThread)
        XCTAssertEqual(NotificationGroups.thread(.message(chat: ben, id: "m1"), concealed: true), NotificationKeys.concealedThread)
        XCTAssertEqual(NotificationGroups.thread(.missedCall(chat: anna, entry: "c1"), concealed: false), anna)
        XCTAssertEqual(NotificationGroups.thread(.missedCall(chat: anna, entry: "c1"), concealed: true), anna)
        XCTAssertEqual(NotificationGroups.thread(.storyMention(author: anna, story: "s1"), concealed: false), "~status-mentions")
        XCTAssertEqual(NotificationGroups.thread(.feed(kind: 3, about: "p1"), concealed: false), "~feed")
        XCTAssertEqual(NotificationGroups.thread(.invite("i1"), concealed: false), "~community")
        XCTAssertNil(NotificationGroups.thread(.wake, concealed: false))
        XCTAssertNil(NotificationGroups.thread(.other, concealed: false))
        // Feed, Einladungen und Erwähnungen im Status stehen je für sich – nie im Stapel eines Chats.
        let own = [NotificationKeys.storyMentionThread, NotificationKeys.feedThread, NotificationKeys.inviteThread, NotificationKeys.concealedThread]
        XCTAssertEqual(Set(own).count, own.count)
        XCTAssertFalse(own.contains(anna))
    }

    func testTheSameThingNeverAlertsTwice() {
        // Neu: meldet sich.
        for kind: ShownNotification.Kind in [.message(chat: anna, id: "m1"), .missedCall(chat: anna, entry: "c1"), .storyMention(author: anna, story: "s1"),
                                             .feed(kind: 3, about: "p1"), .feed(kind: 1, about: "p1"), .invite("i1"), .other] {
            XCTAssertEqual(NotificationGroups.delivery(kind, identifier: "x", shown: false), .alert, "\(kind)")
        }
        // Dieselbe Nachricht, derselbe Anruf, dieselbe Erwähnung noch einmal: still ersetzen.
        XCTAssertEqual(NotificationGroups.delivery(.message(chat: anna, id: "m1"), identifier: "\(anna)-m1", shown: true), .silent)
        XCTAssertEqual(NotificationGroups.delivery(.missedCall(chat: anna, entry: "c1"), identifier: "call-c1", shown: true), .silent)
        XCTAssertEqual(NotificationGroups.delivery(.storyMention(author: anna, story: "s1"), identifier: "\(anna)-story:s1", shown: true), .silent)
        // „Anna und 2 weitere haben reagiert“: geklingelt hat es dafür schon. Ein weiterer Kommentar ist Neues.
        XCTAssertEqual(NotificationGroups.delivery(.feed(kind: 3, about: "p1"), identifier: "feed:3:p1", shown: true), .silent)
        XCTAssertEqual(NotificationGroups.delivery(.feed(kind: 1, about: "p1"), identifier: "feed:1:p1", shown: true), .alert)
        XCTAssertEqual(NotificationGroups.delivery(.invite("i1"), identifier: "invite:i1", shown: true), .alert)
    }

    func testRemovingOneLeavesTheRemainingWhereItIs() {
        // Chat A gelesen: Die von B und C werden nicht angefasst (Android zeigte sie sonst „weg und wieder da“).
        let steps = NotificationGroups.plan([
            ("a", .message(chat: anna, id: "m1"), .remove),
            ("b", .message(chat: ben, id: "m2"), .keep),
            ("c", .missedCall(chat: ben, entry: "c1"), .keep),
        ])
        XCTAssertEqual(steps, [.remove(["a"])])
        XCTAssertEqual(NotificationGroups.plan([("b", .message(chat: ben, id: "m2"), .keep)]), [])
        XCTAssertEqual(NotificationGroups.plan([]), [])
    }

    func testSeveralAtOnceThenSilentReplacements() {
        let steps = NotificationGroups.plan([
            ("c", .message(chat: ben, id: "m3"), .conceal),
            ("a", .message(chat: anna, id: "m1"), .remove),
            ("b", .storyMention(author: anna, story: "s1"), .remove),
            ("a", .message(chat: anna, id: "m1"), .remove),
            ("d", .missedCall(chat: ben, entry: "c1"), .conceal),
            ("e", .feed(kind: 1, about: "p1"), .keep),
        ])
        XCTAssertEqual(steps, [.remove(["a", "b"]), .conceal(identifier: "c", thread: NotificationKeys.concealedThread),
                               .conceal(identifier: "d", thread: ben)])
    }

    /// Zufällige Abläufe gegen ein Modell der Mitteilungszentrale: Je Kennung höchstens eine, gemeldet wird nur, was dort noch
    /// nicht stand, und Benachrichtigungen, die bleiben, ändert kein Schritt.
    func testRandomSequencesNeverTouchWhatStaysAndNeverAlertTwice() {
        var random = NotificationSequenceRandom(seed: 42)
        let chats = [anna, ben]
        for _ in 0..<200 {
            var center = [String: (kind: ShownNotification.Kind, thread: String?, concealed: Bool)]()
            var alerts = 0
            var fresh = 0
            for _ in 0..<40 {
                let chat = chats[Int(random.next() % 2)]
                let id = "m\(random.next() % 4)"
                let identifier = NotificationKeys.message(chat: chat, id: id)
                if random.next() % 2 == 0 {
                    // Zeigen bzw. noch einmal zeigen.
                    let kind = ShownNotification.Kind.message(chat: chat, id: id)
                    let shown = center[identifier] != nil
                    if !shown { fresh += 1 }
                    if NotificationGroups.delivery(kind, identifier: identifier, shown: shown) == .alert { alerts += 1 }
                    if !shown { center[identifier] = (kind, NotificationGroups.thread(kind, concealed: false), false) }
                } else {
                    // Die Regeln entscheiden für alle Gezeigten; ein Teil geht bzw. wird verborgen.
                    let before = center
                    let decided = center.map { entry -> (identifier: String, kind: ShownNotification.Kind, action: NotificationAction) in
                        let action: NotificationAction = entry.value.concealed ? (random.next() % 3 == 0 ? .remove : .keep)
                            : [.keep, .remove, .conceal][Int(random.next() % 3)]
                        return (entry.key, entry.value.kind, action)
                    }
                    var touched = Set<String>()
                    for step in NotificationGroups.plan(decided) {
                        switch step {
                        case .remove(let ids):
                            ids.forEach { center[$0] = nil }
                            touched.formUnion(ids)
                        case .conceal(let identifier, let thread):
                            XCTAssertNotNil(center[identifier], "nur Gezeigtes wird ersetzt")
                            XCTAssertEqual(thread, NotificationKeys.concealedThread)
                            center[identifier]?.thread = thread
                            center[identifier]?.concealed = true
                            touched.insert(identifier)
                        }
                    }
                    for d in decided where d.action == .keep {
                        XCTAssertFalse(touched.contains(d.identifier), "was bleibt, fasst kein Schritt an")
                        XCTAssertEqual(center[d.identifier]?.thread, before[d.identifier]?.thread)
                    }
                }
            }
            XCTAssertEqual(alerts, fresh, "gemeldet wird nur Neues")
        }
    }
}

/// Wiederholbare Zufallsfolge für die Abläufe (SplitMix64).
private struct NotificationSequenceRandom: RandomNumberGenerator {
    private var state: UInt64

    init(seed: UInt64) { state = seed }

    mutating func next() -> UInt64 {
        state &+= 0x9E37_79B9_7F4A_7C15
        var z = state
        z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
        z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
        return z ^ (z >> 31)
    }
}
