import Foundation
import XCTest
@testable import MeshUpCore

/// Ein Backup aus dem Code der App (Vectors/kotlin-backup-room.json, IosBackupRoomVectorsTest.kt): als Backup mit Passwort und als
/// Umzug übernommen – mit demselben Ergebnis – und von hier wieder für ein Android-Handy geschrieben (Vectors/ios-backup-room.json;
/// dort vergleicht der Kotlin-Test Zeile für Zeile mit dem Anfang).
final class AndroidAccountVectorTests: XCTestCase {
    private struct Vector {
        let account: KeyPair
        let password: String
        /// „Jetzt“ beim Übernehmen: eine Minute nach dem Backup.
        let now: Int64
        let file: Data
        let expect: [String: Any]

        func e(_ k: String) -> String { expect.str(k) }
        func content(_ path: String) -> Data { hex(expect.dict("files").str(path)) }
    }

    private struct Account {
        let dir: URL
        let store: Store
        let secrets: MemorySecretStore
        let restored: AccountBackup.Restored
        var path: String { dir.appendingPathComponent("meshup.sqlite").path }
    }

    private var dirs = [URL]()

    override func tearDown() {
        for d in dirs { try? FileManager.default.removeItem(at: d) }
        dirs = []
        super.tearDown()
    }

    private func vector() throws -> Vector {
        let o = try Repo.json("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-backup-room.json")
        let account = try KeyPair.fromPrivate(Data(repeating: 0x11, count: 32))
        XCTAssertEqual(o.str("account"), account.publicKey.hex)
        return Vector(account: account, password: o.str("password"), now: o.int("at") + 60_000, file: hex(o.str("file")), expect: o.dict("expect"))
    }

    private func restore(_ v: Vector, moved: Bool) async throws -> Account {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("android-vector-\(UUID().uuidString)", isDirectory: true)
        dirs.append(dir)
        let secrets = MemorySecretStore()
        let opened = try AccountBackup.open(source: AndroidBackupFixture.source(v.file), password: v.password)
        defer { opened.discard() }
        let restored = try await AccountBackup.prepare(opened, moved: moved, now: v.now)
        try AccountBackup.apply(opened, databasePath: dir.appendingPathComponent("meshup.sqlite").path, secrets: secrets)
        return Account(dir: dir, store: try Store(path: dir.appendingPathComponent("meshup.sqlite").path), secrets: secrets, restored: restored)
    }

    func testBackupFromTheAppIsTakenOver() async throws {
        let v = try vector()
        let a = try await restore(v, moved: false), store = a.store
        XCTAssertTrue(a.restored.fromAndroid)
        XCTAssertEqual(a.restored.messages, 10)
        XCTAssertEqual(a.restored.skipped, 0)
        XCTAssertEqual(try a.secrets.read(IdentityStore.identityName), v.account.privateKey)
        XCTAssertEqual(store.setting("profile.name"), "Anna")
        XCTAssertEqual(store.setting("privacy.readReceipts"), "0")

        // Anonyme Gruppe: mit dem Schlüssel aus keys/pseudonyms.json spricht dieses Gerät weiter für sein Mitglied.
        let p = try XCTUnwrap(store.pseudonym(v.e("pseudonym"))), anonymous = v.e("anonymous")
        XCTAssertEqual(PseudonymSeal.open(p.sealed, publicKey: hex(v.e("pseudonym")), identity: v.account)?.privateKey, hex(v.e("pseudonymPrivate")))
        XCTAssertEqual(store.group(anonymous)?.selfKey, v.e("pseudonym"))
        XCTAssertEqual(store.group(anonymous)?.active, true)
        XCTAssertEqual(store.pseudonymDevices(p.key).map(\.delivery), [v.e("delivery")])
        XCTAssertEqual(store.message("m-p1", chat: anonymous)?.outgoing, true)
        XCTAssertEqual(store.message("m-p2", chat: anonymous)?.read, false)

        // Community
        let community = try XCTUnwrap(store.community(v.e("community")))
        XCTAssertEqual([community.name, community.description], ["Hausgemeinschaft", "Alle Etagen"])
        XCTAssertEqual(community.announcement, v.e("announcements"))
        XCTAssertEqual(community.linked.map(\.groupId), [v.e("group")])
        XCTAssertEqual(store.communityAvatar(community.id), v.content("avatars/community.jpg"))
        XCTAssertEqual(store.communityTrust(community.id)?.adminState, hex(v.e("communityState")))
        XCTAssertEqual(store.communityTrust(community.id)?.lists.count, 1)
        XCTAssertEqual(store.groupTrust(v.e("group"))?.adminState, hex(v.e("groupAdminState")))
        XCTAssertEqual(store.group(v.e("announcements"))?.announce, true)
        XCTAssertEqual(store.communityInvite("einladung")?.name, "Chor")

        // Netz: ohne neue Kopplung
        let bridge = try XCTUnwrap(store.netBridge(v.e("bridge")))
        XCTAssertTrue(bridge.paired)
        XCTAssertEqual(bridge.networks.first?.loginFlows.map(\.id), ["qr"])
        XCTAssertEqual(store.netLogins(bridge.key).map(\.state), ["CONNECTED"])
        XCTAssertEqual(store.avatar(of: v.e("kim")), v.content("avatars/kim.jpg"))
        XCTAssertEqual(store.netChat(v.e("direct"))?.peer, v.e("kim"))
        let group = try XCTUnwrap(store.netChat(v.e("netGroup")))
        XCTAssertEqual(group.members.map(\.role), ["admin", "moderator", nil])
        XCTAssertEqual(group.parent, v.e("space"))
        let m = try XCTUnwrap(store.message("$g1:x", chat: group.id))
        XCTAssertEqual(m.sender, v.e("lee"))
        XCTAssertEqual(m.customEmojis.map(\.file), [v.e("emojiFile")])
        XCTAssertEqual(m.reactionImages[":kegel:"], v.e("emojiFile"))
        XCTAssertEqual(try Data(contentsOf: a.dir.appendingPathComponent("emoji/" + v.e("emojiFile"))), v.content("emoji/" + v.e("emojiFile")))
        XCTAssertEqual(store.image(chat: group.id, id: "$g2:x"), v.content("media/bahn.jpg"))
        XCTAssertEqual(store.netRef(chat: v.e("direct"), id: "$d2:x")?.txn, "txn-1")
        XCTAssertNil(store.netEventId(chat: v.e("direct"), id: "txn-2"))
        XCTAssertEqual(store.netReadMarks(chat: group.id).map(\.messageId), ["$g1:x"])
        XCTAssertEqual(store.netSpaceInvites().map(\.id), [v.e("invitedSpace")])

        // Status, Geplantes, Hintergründe
        XCTAssertEqual(Set(store.stories(now: v.now).map(\.id)), ["st-eigen", "st-foto", "st-netz"])
        XCTAssertEqual(store.storyImage("st-foto"), v.content("media/story.jpg"))
        XCTAssertEqual(store.storyViewers("st-eigen").map(\.liked), [true])
        XCTAssertEqual(store.scheduledMessage("s-text")?.mentions, [Mention(id: v.e("bert"), start: 0, length: 5)])
        let media = try XCTUnwrap(store.scheduledMessage("s-medien")?.media)
        XCTAssertEqual(media.parts.map(\.raw), [true, true])
        XCTAssertEqual(media.parts[1].clip?.endMs, 2_500)
        XCTAssertEqual(try Data(contentsOf: a.dir.appendingPathComponent("scheduled/s-medien/1.mp4")), v.content("scheduled/s-medien/1.mp4"))
        XCTAssertEqual(store.feedScheduled("f1")?.content.pollOptions, ["Ja", "Nein"])
        var wallpapers = [String: Data?]()
        WallpaperHandover.take(dataDirectory: a.dir) { wallpapers[$0.chat ?? "alle"] = $1 }
        XCTAssertEqual(wallpapers, ["alle": v.content("wallpaper/w.jpg"), v.e("bert"): v.content("wallpaper/chats/b.jpg")])

        // Zustellung: der wartende Umschlag unter derselben ID, Byte für Byte; Fremdes nicht.
        let envelopes = try store.db.query("SELECT id FROM envelopes").compactMap { $0.text("id") }
        XCTAssertEqual(Set(envelopes), [Data(repeating: 0x61, count: 16).hex, Data(repeating: 0x64, count: 16).hex])
        XCTAssertEqual(store.envelope(Data(repeating: 0x61, count: 16).hex)?.data, Data(repeating: 0x61, count: 40))
        XCTAssertEqual(store.message("m-b2", chat: v.e("bert"))?.status, .pending)
        XCTAssertEqual(store.sosRecord("sos1")?.responses.count, 1)
        XCTAssertEqual(store.setting("sos.settings").flatMap { try? JSONDecoder().decode(SosSettings.self, from: Data($0.utf8)) }?.contacts, [v.e("bert")])
    }

    /// Derselbe Weg: Als Umzug entsteht dieselbe Datenbank.
    func testMoveGivesTheSameAccount() async throws {
        let v = try vector()
        let backup = try await restore(v, moved: false), move = try await restore(v, moved: true)
        // JSON nach Schlüsseln geordnet; frisch versiegelt bzw. Uhrzeit des Schreibens zählt nicht.
        func text(_ v: SQLiteDatabase.Value?) -> String {
            if case .text(let t)? = v, t.hasPrefix("{") || t.hasPrefix("["), let o = try? JSONSerialization.jsonObject(with: Data(t.utf8)),
               let data = try? JSONSerialization.data(withJSONObject: o, options: [.sortedKeys]) { return String(decoding: data, as: UTF8.self) }
            return v.map { "\($0)" } ?? "-"
        }
        func dump(_ store: Store) throws -> [String: Set<String>] {
            var out = [String: Set<String>]()
            for table in try store.db.query("SELECT name FROM sqlite_master WHERE type = 'table'").compactMap({ $0.text("name") }) {
                let columns = try store.db.query("PRAGMA table_info(`\(table)`)").compactMap { $0.text("name") }
                    .filter { !["group_pseudonyms.sealed", "device_lists.at", "migrations.at"].contains("\(table).\($0)") }
                out[table] = Set(try store.db.query("SELECT * FROM `\(table)`").map { r in columns.map { "\($0)=\(text(r.value($0)))" }.joined(separator: "|") })
            }
            return out
        }
        let first = try dump(backup.store), second = try dump(move.store)
        XCTAssertGreaterThan(first.values.filter { !$0.isEmpty }.count, 25)
        for (table, rows) in first { XCTAssertEqual(rows, second[table], table) }
        XCTAssertEqual(first.keys.sorted(), second.keys.sorted())
    }

    /// Schreibt Vectors/ios-backup-room.json (MESHUP_WRITE_IOS_VECTORS=1): dasselbe Konto als Umzugsdatei für ein Android-Handy; sonst
    /// prüft er die eingecheckte. Den Vergleich mit dem Anfang macht IosBackupRoomVectorsTest.kt mit dem Code der App.
    func testMoveBackToAndroid() async throws {
        let v = try vector()
        let url = Repo.root.appendingPathComponent("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/ios-backup-room.json")
        let device = try KeyPair.fromPrivate(Data(repeating: 0x22, count: 32))
        if ProcessInfo.processInfo.environment["MESHUP_WRITE_IOS_VECTORS"] == "1" {
            let a = try await restore(v, moved: true)
            var app = MoveAppContent { AndroidNote.text($0.text) }
            WallpaperHandover.take(dataDirectory: a.dir) { app.wallpapers.append(.init($0, jpeg: $1)) }
            let core = try Messenger(identity: v.account, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: a.path, nodes: []))
            var move = Data()
            _ = try await RoomArchive.writeMove(messenger: core, secrets: a.secrets, recipient: BackupFormat.recipientForKey(device.publicKey), media: true, videos: true,
                                                appVersion: "ios-1.0", app: app, now: v.now) { move.append($0) }
            let json = ["account": v.account.publicKey.hex, "devicePrivate": device.privateKey.hex, "move": move.hex]
            try JSONSerialization.data(withJSONObject: json, options: [.prettyPrinted, .sortedKeys, .withoutEscapingSlashes]).write(to: url)
        }
        guard let data = try? Data(contentsOf: url) else { throw XCTSkip("Vectors/ios-backup-room.json fehlt") }
        let o = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        XCTAssertEqual(o.str("account"), v.account.publicKey.hex)
        let entries = try RoomArchiveTests.entries(hex(o.str("move")), devicePrivate: device.privateKey)
        XCTAssertEqual(entries.prefix(5).map(\.name), ["manifest.json", "keys/identity.key", "keys/pseudonyms.json", RoomArchive.dataStoreEntry, "db/meshup.db"])
        for e in entries.dropFirst(5) { XCTAssertTrue(RoomArchive.moveAllowed(e.name), e.name) }
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("android-vector-\(UUID().uuidString)", isDirectory: true)
        dirs.append(dir)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let path = dir.appendingPathComponent("room.db")
        try entries[4].data.write(to: path)
        let db = try SQLiteDatabase(path: path.path)
        XCTAssertEqual(try RoomExportTests.schemaProblems(db, version: RoomSchema.version), [])
        XCTAssertEqual(try db.query("SELECT COUNT(*) AS n FROM messages").first?.int("n"), 10)

        // Keine Tabelle bleibt leer, die im Backup etwas enthielt.
        let opened = try AccountBackup.open(source: AndroidBackupFixture.source(v.file), password: v.password)
        defer { opened.discard() }
        let before = try SQLiteDatabase(path: opened.directory.appendingPathComponent("android/meshup.db").path)
        func filled(_ db: SQLiteDatabase) throws -> Set<String> {
            try Set(RoomCoverage.imported.keys.filter { try db.query("SELECT COUNT(*) AS n FROM `\($0)`").first?.int("n") ?? 0 > 0 })
        }
        XCTAssertGreaterThan(try filled(before).count, 25)
        XCTAssertEqual(try filled(before).subtracting(try filled(db)), [])
    }
}
