import XCTest
@testable import MeshUpCore

/// Schnappschuss für die Widgets (Shared/WidgetSnapshot.swift): Vergleich ohne Schreibzeit, JSON hin und zurück, Bildnamen.
/// Ohne Dateizugriff – die App Group gibt es im Test nicht.
final class WidgetSnapshotTests: XCTestCase {
    private func sample(writtenAt: Int64) -> WidgetSnapshot {
        WidgetSnapshot(chats: [
            .init(id: "a", title: "Anna Berger", avatar: "0123.jpg", preview: "Bis gleich!", time: 1_000, unread: 2, ring: 1),
            .init(id: "g", title: "Familie", group: true, preview: "Ben: Kuchen", time: 900, pinned: true),
            .init(id: "x:0011aabb:wa", title: "Clara", time: 800, network: "WhatsApp"),
        ], unreadChats: 1, showPreviews: true, writtenAt: writtenAt)
    }

    func testSameContentIgnoresWriteTime() {
        XCTAssertTrue(sample(writtenAt: 1).sameContent(as: sample(writtenAt: 2)))
        var other = sample(writtenAt: 1)
        other.chats[0].unread = 3
        XCTAssertFalse(sample(writtenAt: 1).sameContent(as: other))
        other = sample(writtenAt: 1)
        other.showPreviews = false
        XCTAssertFalse(sample(writtenAt: 1).sameContent(as: other))
    }

    func testJsonRoundTrip() throws {
        let s = sample(writtenAt: 42)
        let back = try JSONDecoder().decode(WidgetSnapshot.self, from: JSONEncoder().encode(s))
        XCTAssertEqual(back, s)
        XCTAssertEqual(back.chat("g")?.title, "Familie")
        XCTAssertNil(back.chat("z"))
    }

    func testShortNameAndAvatarName() {
        XCTAssertEqual(sample(writtenAt: 0).chats[0].shortName, "Anna")
        XCTAssertEqual(WidgetSnapshot.Chat(id: "b", title: "Ben").shortName, "Ben")
        let a = WidgetSnapshot.avatarName(for: Data([1, 2, 3]))
        XCTAssertEqual(a, WidgetSnapshot.avatarName(for: Data([1, 2, 3])))
        XCTAssertNotEqual(a, WidgetSnapshot.avatarName(for: Data([1, 2, 4])))
        XCTAssertEqual(a.count, 24 + 4)
        XCTAssertTrue(a.hasSuffix(".jpg"))
    }
}
