import Foundation
import XCTest
@testable import MeshUpCore

/// Android-Backup auf iOS: Room-Datenbank nach dem Schema der App (app/schemas/…/59.json), Archiv wie AccountBackup.export
/// (Datenbank vor den Dateien), verschlüsselt wie BackupFormat – dann AccountBackup.restore.
final class AndroidImportTests: XCTestCase {
    private let filesDir = "/data/user/0/eu.threedns.meshup/files"

    private func androidDatabase(at url: URL, bea: String, dora: String, carl: String) throws {
        let schema = try Repo.json("app/schemas/eu.threedns.meshup.data.db.AppDatabase/59.json")
        let db = try SQLiteDatabase(path: url.path)
        for e in schema.dict("database").list("entities") {
            // NOT NULL weg: der Test füllt nur die Spalten, die der Import liest.
            try db.execute(e.str("createSql").replacingOccurrences(of: "${TABLE_NAME}", with: e.str("tableName")).replacingOccurrences(of: " NOT NULL", with: ""))
        }
        func insert(_ table: String, _ values: [String: SQLiteDatabase.Value]) throws {
            let keys = values.keys.sorted()
            try db.execute("INSERT INTO \(table)(\(keys.map { "`\($0)`" }.joined(separator: ", "))) VALUES(\(keys.map { _ in "?" }.joined(separator: ", ")))",
                           keys.map { values[$0]! })
        }
        try insert("contacts", ["key": .text(bea), "name": .text("Bea"), "saved": .int(1), "createdAt": .int(1), "alias": .text("Bea B."),
                                "verified": .int(1), "blocked": .int(0), "lastSeen": .int(1000)])
        try insert("contacts", ["key": .text(dora), "name": .text("Dora"), "saved": .int(0), "createdAt": .int(1), "blocked": .int(1)])
        try insert("contacts", ["key": .text(carl), "name": .text("Carl"), "saved": .int(0), "createdAt": .int(1), "blocked": .int(0)])
        try insert("peer_nodes", ["key": .text(bea), "nodes": .text("wss://a.example, wss://b.example"), "mailboxes": .text("[]")])
        try insert("conversations", ["id": .text("c-bea"), "type": .int(0), "peerKey": .text(bea), "pinned": .int(1), "archived": .int(0), "muted": .int(1),
                                     "draft": .text("Entwurf"), "disappearingMs": .int(86_400_000), "locked": .int(1)])
        try insert("conversations", ["id": .text("g1"), "type": .int(1)])
        func message(_ id: String, _ kind: Int64, _ text: String?, at: Int64, conversation: String = "c-bea", extra: [String: SQLiteDatabase.Value] = [:]) throws {
            var v: [String: SQLiteDatabase.Value] = ["id": .text(id), "conversationId": .text(conversation), "senderKey": .text(bea), "outgoing": .int(0),
                                                     "kind": .int(kind), "timestamp": .int(at), "sentAt": .int(at - 1), "status": .int(1), "read": .int(1),
                                                     "deleted": .int(0), "viewOnce": .int(0), "forwarded": .int(0)]
            if let text { v["text"] = .text(text) }
            v.merge(extra) { $1 }
            try insert("messages", v)
        }
        try message("m1", 0, "Hallo", at: 10)
        try message("m2", 1, "Foto", at: 20, extra: ["mediaPath": .text(filesDir + "/media/m2.jpg"), "mediaWidth": .int(2), "mediaHeight": .int(3)])
        try message("m3", 3, nil, at: 30, extra: ["mediaPath": .text(filesDir + "/voice/m3.ogg"), "mediaDuration": .int(1500),
                                                  "waveform": .blob(Data([1, 2, 3])), "played": .int(1)])
        try message("m4", 2, "Bea ist beigetreten", at: 40)
        try message("m5", 6, nil, at: 50, extra: ["latitude": .text("52.520008"), "longitude": .text("13.404954"), "liveUntil": .int(0)])
        try message("m6", 7, "Essen?", at: 60)
        try insert("polls", ["messageId": .text("m6"), "options": .text("[\"Pizza\",\"Pasta\"]"), "multiple": .int(0), "endsAt": .int(0), "closedAt": .int(0)])
        try insert("poll_votes", ["messageId": .text("m6"), "voterKey": .text(bea), "choices": .text("1"), "at": .int(61)])
        try message("m7", 5, "Bericht.pdf", at: 70)
        try message("m8", 1, "geheim", at: 80, extra: ["viewOnce": .int(1), "mediaPath": .text(filesDir + "/media/m8.jpg")])
        try message("m9", 0, "in der Gruppe", at: 90, conversation: "g1")
        try message("m10", 0, "Antwort im Thread", at: 100, extra: ["threadRootId": .text("m1"), "forwarded": .int(1), "outgoing": .int(1)])
        try insert("reactions", ["messageId": .text("m1"), "reactorKey": .text(bea), "emoji": .text("👍"), "at": .int(11)])
    }

    func testAndroidBackupRestoresChats() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("android-import-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let bea = KeyPair.generate().publicKey.hex
        let dora = KeyPair.generate().publicKey.hex
        let carl = KeyPair.generate().publicKey.hex
        let account = KeyPair.generate()
        let dbURL = dir.appendingPathComponent("android.db")
        try androidDatabase(at: dbURL, bea: bea, dora: dora, carl: carl)

        let manifest = BackupManifest(format: 2, createdAt: 1, publicKey: account.publicKey.hex, name: "Anna", filesDir: filesDir, media: true, dbVersion: 59,
                                      videos: true, bytes: 0, appVersion: "test", secondary: nil, device: nil, mode: nil, platform: nil)
        let photo = Data((0..<5000).map { UInt8($0 % 256) })
        let voice = Data("OggS-Sprachnachricht".utf8)
        let password = "Ein sicheres Passwort 1"
        let recipient = try BackupFormat.recipient(for: password, kdf: KdfParams(memoryKiB: 8 * 1024, iterations: 1, parallelism: 1))
        var file = Data()
        let writer = try BackupWriter(recipient: recipient, chunkSize: 4096) { file.append($0) }
        let zip = ZipWriter { try writer.write($0) }
        try zip.add("manifest.json", data: try JSONEncoder().encode(manifest), time: 1)
        try zip.add("keys/identity.key", data: account.privateKey, time: 1)
        try zip.add("keys/pseudonyms.json", data: Data("[]".utf8), time: 1)
        try zip.add("datastore/settings.preferences_pb", data: Data([0]), time: 1)
        try zip.add("db/meshup.db", data: try Data(contentsOf: dbURL), time: 1)
        try zip.add("files/media/m2.jpg", data: photo, time: 1, compress: false)
        try zip.add("files/media/m8.jpg", data: photo, time: 1, compress: false)
        try zip.add("files/voice/m3.ogg", data: voice, time: 1, compress: false)
        try zip.finish()
        try writer.finish()

        let secrets = MemorySecretStore()
        try secrets.write(IdentityStore.mailboxSecretName, Crypto.randomBytes(32))
        let path = dir.appendingPathComponent("ios/meshup.sqlite").path
        try FileManager.default.createDirectory(atPath: (path as NSString).deletingLastPathComponent, withIntermediateDirectories: true)
        var rest = file
        let restored = try AccountBackup.restore(source: { n in
            let part = rest.prefix(n)
            rest = rest.dropFirst(part.count)
            return Data(part)
        }, password: password, databasePath: path, secrets: secrets)
        XCTAssertTrue(restored.fromAndroid)
        XCTAssertEqual(restored.contacts, 2, "Bea (Chat) und Dora (blockiert), nicht Carl")
        XCTAssertEqual(restored.messages, 7)
        XCTAssertEqual(restored.skipped, 2, "Systemhinweis und „Einmal ansehen“")
        XCTAssertEqual(try secrets.read(IdentityStore.identityName), account.privateKey)
        XCTAssertNil(try secrets.read(IdentityStore.mailboxSecretName), "Postfach-Geheimnis gibt es auf Android nicht – neu erzeugen")

        let store = try Store(path: path)
        XCTAssertEqual(store.setting("profile.name"), "Anna")
        let b = try XCTUnwrap(store.contact(bea))
        XCTAssertEqual(b.name, "Bea")
        XCTAssertEqual(b.alias, "Bea B.")
        XCTAssertTrue(b.verified)
        XCTAssertEqual(b.lastSeen, 1000)
        XCTAssertEqual(b.nodes, ["wss://a.example", "wss://b.example"])
        XCTAssertEqual(store.contact(dora)?.blocked, true)
        XCTAssertNil(store.contact(carl))
        let settings = store.chatSettings(bea)
        XCTAssertTrue(settings.pinned)
        XCTAssertGreaterThan(settings.mutedUntil, Store.now())
        XCTAssertEqual(settings.draft, "Entwurf")
        XCTAssertEqual(settings.disappearingMs, 86_400_000)
        XCTAssertEqual(store.lockedChats(), [bea])

        let messages = Dictionary(uniqueKeysWithValues: store.messages(chat: bea, now: 0).map { ($0.id, $0) })
        XCTAssertEqual(Set(messages.keys), ["m1", "m2", "m3", "m5", "m6", "m7", "m10"])
        XCTAssertEqual(messages["m1"]?.text, "Hallo")
        XCTAssertEqual(messages["m1"]?.reactions[bea]?.emoji, "👍")
        XCTAssertEqual(messages["m2"]?.hasImage, true)
        XCTAssertEqual(store.image(chat: bea, id: "m2"), photo)
        XCTAssertEqual(store.attachment(chat: bea, id: "m3", kind: "audio"), voice)
        XCTAssertEqual(store.media(chat: bea, id: "m3")?.voice?.durationMs, 1500)
        XCTAssertEqual(store.media(chat: bea, id: "m5")?.location?.lat, 52.520008)
        XCTAssertEqual(messages["m6"]?.poll?.options, ["Pizza", "Pasta"])
        XCTAssertEqual(messages["m6"]?.votes[bea]?.choices, [1])
        XCTAssertEqual(messages["m7"]?.kind, .unsupported)
        XCTAssertEqual(messages["m10"]?.thread, "m1")
        XCTAssertEqual(messages["m10"]?.forwarded, true)
        XCTAssertEqual(messages["m10"]?.outgoing, true)
    }
}
