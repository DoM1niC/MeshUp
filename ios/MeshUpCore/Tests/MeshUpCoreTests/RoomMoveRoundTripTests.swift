import Foundation
import XCTest
@testable import MeshUpCore

/// Umzug iPhone → Android-Handy → iPhone, soweit es AndroidAccountImportTests (jede Übernahme dort auch hin und zurück) nicht schon
/// zeigt: was hier anders steht als in der App – Kennungen der Netze, Zurückgehaltenes, Hinweise als Satz, Ungelesen-Marke.
final class RoomMoveRoundTripTests: XCTestCase {
    private var fixtures = [AndroidBackupFixture]()
    private let now = Store.now()

    override func tearDown() {
        for f in fixtures { f.remove() }
        fixtures = []
        super.tearDown()
    }

    private func fixture() throws -> AndroidBackupFixture {
        let f = try AndroidBackupFixture()
        fixtures.append(f)
        return f
    }

    /// Einträge der Umzugsdatei von [core] und ihre Room-Datenbank.
    private func archive(_ f: AndroidBackupFixture, _ t: AndroidBackupFixture.Target, _ core: Messenger, app: MoveAppContent = MoveAppContent())
        async throws -> (entries: [String: Data], db: SQLiteDatabase) {
        let device = KeyPair.generate()
        var file = Data()
        _ = try await RoomArchive.writeMove(messenger: core, secrets: t.secrets, recipient: BackupFormat.recipientForKey(device.publicKey), media: true, videos: true,
                                            appVersion: "ios-test", app: app) { file.append($0) }
        let entries = Dictionary(try RoomArchiveTests.entries(file, devicePrivate: device.privateKey).map { ($0.name, $0.data) }) { a, _ in a }
        let path = f.dir.appendingPathComponent("room-\(UUID().uuidString.prefix(8)).db")
        try XCTUnwrap(entries["db/meshup.db"]).write(to: path)
        let db = try SQLiteDatabase(path: path.path)
        XCTAssertEqual(try RoomExportTests.schemaProblems(db, version: RoomSchema.version), [])
        return (entries, db)
    }

    /// Eigene Nachrichten in Netz-Chats behalten hier ihre Kennung; in der App heißen sie nach dem Bestätigen wie das Ereignis – mit
    /// allem, was sich auf sie bezieht.
    func testNetworkMessagesTakeTheirEventId() async throws {
        let f = try fixture()
        let bridge = KeyPair.generate().publicKey.hex
        let chat = NetIds.chat(bridge, "!d:\(NetIds.server)"), kim = NetIds.ghost(bridge, "whatsapp", "@whatsapp_1:\(NetIds.server)")
        try f.insert("contacts", ["key": .text(bridge), "name": .text("Bridge"), "saved": .int(1), "createdAt": .int(1), "blocked": .int(0)])
        try f.insert("bridges", ["key": .text(bridge), "name": .text("Bridge"), "addresses": .text("wss://b.example"), "pairedAt": .int(5), "createdAt": .int(5)])
        try f.insert("ext_contacts", ["id": .text(kim), "bridgeKey": .text(bridge), "network": .text("whatsapp"), "remoteUserId": .text("@whatsapp_1:\(NetIds.server)"), "name": .text("Kim")])
        try f.insert("conversations", ["id": .text(chat), "type": .int(3), "peerKey": .text(kim), "network": .text("whatsapp"), "bridgeKey": .text(bridge), "active": .int(1),
                                       "remoteChatId": .text("!d:\(NetIds.server)"), "netKind": .text("dm")])
        let t = try await f.restore()
        let core = try f.core(t)
        func own(_ id: String, _ text: String, _ status: MessageStatus, reply: String? = nil) {
            let m = ChatMessage(id: id, chat: chat, outgoing: true, kind: .text, text: text, sentAt: now - 10, receivedAt: now - 10, status: status, read: true, replyTo: reply,
                                expiresAt: 0, edited: false, deleted: false)
            XCTAssertTrue(t.store.insert(m))
        }
        own("lokal-1", "bestätigt", .delivered)
        XCTAssertTrue(t.store.setReaction(chat: chat, messageId: "lokal-1", from: kim, emoji: "👍", at: 7))
        t.store.setNetRef(NetMessageRef(chat: chat, id: "lokal-1", eventId: "$e1:x", txn: "lokal-1"))
        own("lokal-2", "darauf", .pending, reply: "lokal-1")
        t.store.setNetRef(NetMessageRef(chat: chat, id: "lokal-2", eventId: nil, txn: "lokal-2"))

        let (_, db) = try await archive(f, t, core)
        let rows = Dictionary(uniqueKeysWithValues: try db.query("SELECT * FROM messages").map { ($0.text("id") ?? "", $0) })
        XCTAssertEqual(Set(rows.keys), ["$e1:x", "lokal-2"])
        XCTAssertEqual(rows["$e1:x"]?.text("netTxn"), "lokal-1")
        XCTAssertEqual(rows["lokal-2"]?.text("netTxn"), "lokal-2", "gleich der ID: noch nicht bestätigt")
        XCTAssertEqual(rows["lokal-2"]?.text("replyToId"), "$e1:x")
        XCTAssertEqual(try db.query("SELECT messageId FROM reactions").compactMap { $0.text("messageId") }, ["$e1:x"])
        XCTAssertEqual(try db.query("SELECT type, lastMessageId FROM conversations").first?.int("type"), 3)

        let back = try await f.roundTrip(t).store
        XCTAssertEqual(back.netRef(chat: chat, id: "$e1:x")?.txn, "lokal-1")
        XCTAssertEqual(back.message("$e1:x", chat: chat)?.reactions[kim]?.emoji, "👍")
        XCTAssertEqual(back.message("lokal-2", chat: chat)?.replyTo, "$e1:x")
        XCTAssertEqual(back.netBridge(bridge)?.pairedAt, 5, "ohne neue Kopplung")
    }

    /// Was hier nach einem Backup nicht mehr von selbst hinausgeht, darf es auch auf dem neuen Handy nicht.
    func testHeldItemsStayHeld() async throws {
        let f = try fixture()
        let bea = try f.contact("Bea")
        try f.direct(bea)
        f.files = [("scheduled/medien/0.jpg", Data("eins".utf8))]
        try f.insert("scheduled_messages", ["id": .text("text"), "conversationId": .text(bea), "text": .text("schon gesendet?"), "sendAt": .int(now - 5000), "createdAt": .int(3)])
        try f.insert("scheduled_messages", ["id": .text("medien"), "conversationId": .text(bea), "text": .text(""), "sendAt": .int(now - 5000), "createdAt": .int(3),
                                            "media": .text(#"{"parts":[{"file":"0.jpg","kind":"image","size":4}],"quality":"HIGH","attempts":0}"#)])
        try f.insert("feed_scheduled", ["id": .text("feed"), "sendAt": .int(now - 5000), "createdAt": .int(1), "text": .text("Gestern"), "attempts": .int(0), "content": .null])
        let t = try await f.restore()
        XCTAssertEqual(t.store.scheduledMessage("text")?.held, true)
        XCTAssertEqual(t.store.scheduledMessage("medien")?.held, true)

        let (entries, db) = try await archive(f, t, f.core(t))
        XCTAssertEqual(entries["files/scheduled/medien/0.jpg"], Data("eins".utf8))
        let media = try db.query("SELECT id, media FROM scheduled_messages")
        XCTAssertEqual(media.compactMap { $0.text("id") }, ["medien"], "die App sendet Fälliges beim Start")
        let content = try XCTUnwrap(JSONSerialization.jsonObject(with: Data((media.first?.text("media") ?? "").utf8)) as? [String: Any])
        XCTAssertEqual(content["attempts"] as? Int, ScheduledMedia.maxAttempts)
        XCTAssertEqual(content["quality"] as? String, "HIGH")

        let back = try await f.roundTrip(t)
        let core = try f.core(back)
        await core.sendDueScheduledMessages()
        await core.postDueScheduledFeed()
        let messages = back.store.messages(chat: bea)
        XCTAssertEqual(messages.map(\.text), ["schon gesendet?"])
        XCTAssertEqual(messages.first?.status, .failed)
        XCTAssertNotNil(back.store.scheduledMessage("medien"))
        XCTAssertEqual(back.store.feedScheduled("feed").map(FeedSchedule.failed), true)
        XCTAssertTrue(back.store.allFeedRows().isEmpty)
    }

    /// Hinweise im Verlauf kommen als der Satz an, den die Oberfläche hier zeigt; „als ungelesen markiert“ bleibt es.
    func testNotesAndUnreadMark() async throws {
        let f = try fixture()
        let bea = try f.contact("Bea")
        try f.direct(bea)
        try f.message("m1", in: bea, from: bea, text: "Hallo")
        let t = try await f.restore()
        for (id, text) in [("timer", "timer:86400000"), ("stumm", "ohne Satz")] {
            XCTAssertTrue(t.store.insert(ChatMessage(id: id, chat: bea, outgoing: true, kind: .system, text: text, sentAt: now, receivedAt: now, status: .sent, read: true,
                                                     replyTo: nil, expiresAt: 0, edited: false, deleted: false)))
        }
        let core = try f.core(t)
        await core.markUnread(bea)
        let (_, db) = try await archive(f, t, core, app: MoveAppContent { $0.text.hasPrefix("timer:") ? "Du hast selbstlöschende Nachrichten eingeschaltet" : nil })
        let note = try XCTUnwrap(try db.query("SELECT * FROM messages WHERE kind = 2").first)
        XCTAssertEqual(note.text("id"), "timer")
        XCTAssertEqual(note.text("text"), "Du hast selbstlöschende Nachrichten eingeschaltet")
        XCTAssertEqual(try db.query("SELECT COUNT(*) AS n FROM messages").first?.int("n"), 2)
        XCTAssertEqual(try db.query("SELECT unreadCount FROM conversations").first?.int("unreadCount"), 1)
    }

    /// Private Schlüssel der Pseudonyme gehen nur in ihren Eintrag im verschlüsselten Archiv – nicht in Datenbank oder Dateien.
    func testPseudonymKeysOnlyInTheirEntry() async throws {
        let f = try fixture()
        let me = KeyPair.generate(), g = UUID().uuidString.lowercased()
        try f.insert("conversations", ["id": .text(g), "type": .int(1), "title": .text("Lesekreis"), "active": .int(1), "groupVersion": .int(1), "selfKey": .text(me.publicKey.hex)])
        try f.insert("group_members", ["groupId": .text(g), "memberKey": .text(me.publicKey.hex), "name": .text("Fuchs"), "anonymous": .int(1)])
        try f.insert("identities", ["key": .text(me.publicKey.hex), "name": .text("Fuchs"), "groupId": .text(g), "createdAt": .int(7)])
        f.pseudonyms = [(me.publicKey.hex, me.privateKey.hex)]
        let t = try await f.restore()
        let (entries, db) = try await archive(f, t, f.core(t))
        let list = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(entries["keys/pseudonyms.json"])) as? [[String: String]])
        XCTAssertEqual(list, [["key": me.publicKey.hex, "privateKey": me.privateKey.hex]])
        XCTAssertEqual(try db.query("SELECT selfKey, active FROM conversations").first?.text("selfKey"), me.publicKey.hex)
        for (name, data) in entries where name != "keys/pseudonyms.json" {
            for key in [me.privateKey, Data(me.privateKey.hex.utf8)] { XCTAssertNil(data.range(of: key), name) }
            if name != "keys/identity.key" { XCTAssertNil(data.range(of: f.account.privateKey), name) }
        }
    }
}
