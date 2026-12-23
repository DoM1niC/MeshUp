import Foundation
import XCTest
@testable import MeshUpCore

/// Teilen und Weiterleiten: Auswahl „Zuletzt kontaktiert“ / „Weitere Chats“ (share.ChatTargets.contactedFirst) und Kopien einer
/// Datei mit demselben Manifest (sendFileCopy), die auch nach dem Löschen des Originals bleiben.
final class ChatTargetsTests: XCTestCase {
    private func summary(_ key: String, name: String, at: Int64?, blocked: Bool = false, group: Bool = false, active: Bool = true) -> ChatSummary {
        var contact = Contact(key: key, name: name, saved: true, createdAt: 1)
        contact.blocked = blocked
        var s = ChatSummary(contact: contact, last: nil, unread: 0)
        if let at {
            s.last = ChatMessage(id: "m-\(key)", chat: key, outgoing: false, kind: .text, text: "x", sentAt: at, receivedAt: at, status: .delivered,
                                 read: true, replyTo: nil, expiresAt: 0, edited: false, deleted: false)
        }
        if group { s.group = GroupInfo(id: key, name: name, version: 1, active: active, createdAt: 1) }
        return s
    }

    func testContactedFirstThenOthersByActivity() {
        let chats = [
            summary("a", name: "Anna", at: 100),
            summary("b", name: "Ben", at: 500),
            summary("c", name: "Clara", at: 300),
            summary("d", name: "Dora", at: nil),
            summary("g", name: "Gruppe", at: 900, group: true),
            summary("old", name: "Alte Gruppe", at: 950, group: true, active: false),
            summary("x", name: "Blockiert", at: 990, blocked: true),
            summary("l", name: "Gesperrt", at: 980),
            summary("x:bridge:1", name: "Netz weg", at: 970),
        ]
        let lastOwn: [String: Int64] = ["a": 50, "c": 200, "x": 999, "l": 990]
        let groups = ChatTargets.sections(chats, lastOwn: lastOwn, locked: ["l"], inactiveNet: ["x:bridge:1"], limit: 8)
        XCTAssertEqual(groups.map(\.section), [.contacted, .chats])
        // Zuletzt selbst geschrieben: Clara vor Anna; Blockierte und Gesperrte nie.
        XCTAssertEqual(groups[0].chats.map(\.id), ["c", "a"])
        // Übrige nach letzter Aktivität; verlassene Gruppen und beendete Netz-Chats fehlen; ohne Nachricht zuletzt.
        XCTAssertEqual(groups[1].chats.map(\.id), ["g", "b", "d"])
        // Mit entsperrten Chats ist der gesperrte wieder da.
        XCTAssertEqual(ChatTargets.sections(chats, lastOwn: lastOwn, inactiveNet: ["x:bridge:1"])[0].chats.map(\.id), ["l", "c", "a"])
        // Höchstens [limit] oben, der Rest rückt nach unten.
        let one = ChatTargets.sections(chats, lastOwn: lastOwn, locked: ["l"], limit: 1)
        XCTAssertEqual(one[0].chats.map(\.id), ["c"])
        XCTAssertTrue(one[1].chats.map(\.id).contains("a"))
        // Suche über die Namen, leere Abschnitte fallen weg.
        let found = ChatTargets.filter(groups, query: " gRUP ")
        XCTAssertEqual(found.map(\.section), [.chats])
        XCTAssertEqual(found[0].chats.map(\.id), ["g"])
    }

    /// „Status teilen“ (forStoryShare): keine Netz-Chats, keine Bridges, keine Pseudonyme.
    func testStoryTargets() {
        var hidden = summary("anon", name: "Anonym", at: 1, group: true)
        hidden.group?.selfKey = "p"
        let chats = [summary("a", name: "Anna", at: 1), summary("x:bridge:1", name: "WhatsApp", at: 1), summary("g", name: "Gruppe", at: 1, group: true),
                     summary("bridge", name: "Bridge", at: 1), hidden]
        XCTAssertEqual(chats.filter { ChatTargets.takesStory($0, bridges: ["bridge"]) }.map(\.id), ["a", "g"])
    }

    /// Kontakte der Netze ohne Chat: je Netz ein Abschnitt, nur beim Suchen, auch über die Nummer (netPeopleWithoutChat der App).
    func testNetworkPeopleOnlyWhileSearching() {
        func person(_ id: String, _ name: String, phone: String? = nil, favorite: Bool = false) -> NetPerson {
            var p = NetPerson(id: id, bridge: "b", network: "whatsapp", ghostId: id, name: name)
            p.identifiers = phone.map { ["tel:" + $0] } ?? []
            p.favorite = favorite
            return p
        }
        let groups = ChatTargets.people([
            ("WhatsApp", [person("1", "Zoe"), person("2", "Anton", phone: "+491701234567"), person("3", "Mit Chat"), person("4", " "),
                          person("5", "Mia", favorite: true), person("1", "Zoe")]),
            ("Discord", [person("6", "Kim")]),
        ], withChat: ["3"])
        XCTAssertEqual(groups.map(\.section), [.network("Discord"), .network("WhatsApp")])
        XCTAssertEqual(groups[1].people.map(\.name), ["Mia", "Anton", "Zoe"])
        let all = [TargetGroup(section: .chats, chats: [summary("a", name: "Anna", at: 1)])] + groups
        XCTAssertEqual(ChatTargets.filter(all, query: " ").map(\.section), [.chats])
        XCTAssertEqual(ChatTargets.filter(all, query: "an").flatMap { $0.chats.map(\.id) + $0.people.map(\.id) }, ["a", "2"])
        XCTAssertEqual(ChatTargets.filter(all, query: "0170 123").flatMap(\.people).map(\.id), ["2"])
        XCTAssertFalse(ChatTargets.phoneMatches("17", ["tel:+4917"]))
        XCTAssertFalse(ChatTargets.phoneMatches("a170", ["tel:+49170"]))
    }

    func testFileCopySharesManifestAndSurvivesOriginal() async throws {
        let config = MessengerConfiguration(databasePath: nil, nodes: [])
        let a = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config)
        let b = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config)
        let c = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config)
        await a.setProfileName("Ada")
        await b.setProfileName("Bob")
        await c.setProfileName("Cleo")
        try await a.addContact(await b.contactCard())
        try await a.addContact(await c.contactCard())

        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("targets-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let url = dir.appendingPathComponent("Bericht.pdf")
        try Crypto.randomBytes(40_000).write(to: url)
        let first = try await a.sendFile(FileDraft(url: url, name: "Bericht.pdf", mime: "application/pdf", caption: "für Bob"), to: b.myKey)
        let copyId = try await a.sendFileCopy(of: first, in: b.myKey, to: c.myKey, caption: "für Cleo")
        let copy = try XCTUnwrap(copyId)
        let original = await a.messages(chat: b.myKey).first { $0.id == first }
        let copied = await a.messages(chat: c.myKey).first { $0.id == copy }
        XCTAssertEqual(copied?.media?.file?.fileId, original?.media?.file?.fileId)
        XCTAssertEqual(copied?.text, "für Cleo")
        XCTAssertEqual(copied?.forwarded, false)
        // Beide Chats zählen als „zuletzt kontaktiert“.
        let lastOwn = await a.lastOwnPerChat()
        XCTAssertNotNil(lastOwn[b.myKey])
        XCTAssertNotNil(lastOwn[c.myKey])

        // Original für mich gelöscht: Die Kopie hält die Datei, das Aufräumen lässt sie stehen.
        await a.deleteForMe([first], in: b.myKey)
        let fileId = try XCTUnwrap(original?.media?.file?.fileId)
        XCTAssertFalse(a.store.sweepOrphanedMedia().contains(fileId))
        let copiedAfter = await a.messages(chat: c.myKey).first { $0.id == copy }
        let copiedMessage = try XCTUnwrap(copiedAfter)
        let localURL = await a.fileURL(of: copiedMessage)
        let local = try XCTUnwrap(localURL)
        XCTAssertEqual(try Data(contentsOf: local).count, 40_000)
        // Kopie ebenfalls weg: jetzt ist die Datei verwaist.
        await a.deleteForMe([copy], in: c.myKey)
        XCTAssertTrue(a.store.sweepOrphanedMedia().contains(fileId))
    }

    func testSharedAlbumToSeveralChatsPreparesFileOnce() async throws {
        let config = MessengerConfiguration(databasePath: nil, nodes: [])
        let a = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config)
        let b = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config)
        let c = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config)
        await a.setProfileName("Ada")
        try await a.addContact(await b.contactCard())
        try await a.addContact(await c.contactCard())
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("shared-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let url = dir.appendingPathComponent("clip.mp4")
        try Crypto.randomBytes(30_000).write(to: url)
        let items: [AlbumItem] = [
            .photo(jpeg: Data([0xFF, 0xD8, 0xFF, 0xD9]), width: 4, height: 3, caption: "Erstes"),
            .file(FileDraft(url: url, name: "clip.mp4", mime: "video/mp4", caption: "Zweites", width: 640, height: 360, durationMs: 1000)),
        ]
        let failed = await a.sendShared(items, to: [b.myKey, c.myKey], asAlbum: true)
        XCTAssertEqual(failed, 0)
        let atB = await a.messages(chat: b.myKey).filter { $0.outgoing }
        let atC = await a.messages(chat: c.myKey).filter { $0.outgoing }
        XCTAssertEqual(atB.count, 2)
        XCTAssertEqual(atC.count, 2)
        // Je Chat ein eigenes Album mit zwei Teilen, Bildunterschrift je Teil.
        let albumB = Set(atB.compactMap { $0.media?.album?.id })
        let albumC = Set(atC.compactMap { $0.media?.album?.id })
        XCTAssertEqual(albumB.count, 1)
        XCTAssertEqual(albumC.count, 1)
        XCTAssertNotEqual(albumB, albumC)
        XCTAssertEqual(Set(atC.map(\.text)), ["Erstes", "Zweites"])
        // Das Video wurde einmal vorbereitet: dasselbe Manifest in beiden Chats.
        let fileB = atB.compactMap { $0.media?.file?.fileId }
        let fileC = atC.compactMap { $0.media?.file?.fileId }
        XCTAssertEqual(fileB.count, 1)
        XCTAssertEqual(fileB, fileC)
    }
}
