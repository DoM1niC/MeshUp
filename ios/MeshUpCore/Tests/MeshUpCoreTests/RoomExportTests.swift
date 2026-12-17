import Foundation
import XCTest
@testable import MeshUpCore

/// Room-Datenbank der App aus einem iPhone ([Messenger.roomExport]): Schema genau wie 59.json, und was die App selbst
/// geschrieben hat (Kopplungsdatei aus IosPairRoomVectorsTest.kt), kommt über iOS hin und zurück wieder als dieselben Zeilen an.
final class RoomExportTests: XCTestCase {
    private var dirs: [URL] = []

    override func tearDown() {
        for d in dirs { try? FileManager.default.removeItem(at: d) }
        super.tearDown()
    }

    private func tempDir() throws -> URL {
        let d = FileManager.default.temporaryDirectory.appendingPathComponent("room-export-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        dirs.append(d)
        return d
    }

    // ---------------------------------------------------------------- Schema

    /// Tabellen, Spalten (Typ, NOT NULL, Vorgabe, Schlüssel), Indizes, room_master_table und user_version wie 59.json.
    func testSchemaEqualsRoomJSON() throws {
        let dir = try tempDir()
        let url = dir.appendingPathComponent("meshup.db")
        let writer = try RoomWriter(url: url)
        try writer.finish()
        let db = try SQLiteDatabase(path: url.path)
        let problems = try RoomExportTests.schemaProblems(db, version: RoomSchema.version)
        XCTAssertEqual(problems, [])
    }

    /// Unterschiede zwischen der Datenbank [db] und app/schemas/…/[version].json (leer = gleich).
    static func schemaProblems(_ db: SQLiteDatabase, version: Int) throws -> [String] {
        let json = try Repo.json("app/schemas/eu.threedns.meshup.data.db.AppDatabase/\(version).json")
        let schema = try XCTUnwrap(json["database"] as? [String: Any])
        var problems = [String]()
        let entities = try XCTUnwrap(schema["entities"] as? [[String: Any]])
        let tables = Set(try db.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'").compactMap { $0.text("name") })
        let expectedTables = Set(entities.compactMap { $0["tableName"] as? String } + ["room_master_table"])
        if tables != expectedTables { problems.append("Tabellen: \(tables.symmetricDifference(expectedTables).sorted())") }
        for e in entities {
            let name = e.str("tableName")
            let info = try db.query("PRAGMA table_info(`\(name)`)")
            let fields = e["fields"] as? [[String: Any]] ?? []
            if info.count != fields.count { problems.append("\(name): \(info.count) statt \(fields.count) Spalten") }
            let pk = (e["primaryKey"] as? [String: Any])?["columnNames"] as? [String] ?? []
            for (i, f) in fields.enumerated() where i < info.count {
                let c = info[i]
                let col = f.str("columnName")
                if c.text("name") != col { problems.append("\(name)[\(i)]: \(c.text("name") ?? "-") statt \(col)") }
                if c.text("type") != f.str("affinity") { problems.append("\(name).\(col): Typ \(c.text("type") ?? "-")") }
                if c.bool("notnull") != (f["notNull"] as? Bool ?? false) { problems.append("\(name).\(col): NOT NULL") }
                if c.text("dflt_value") != f["defaultValue"] as? String { problems.append("\(name).\(col): Vorgabe \(c.text("dflt_value") ?? "nil")") }
                let pkIndex = Int(c.int("pk"))
                let expectedPk = pk.firstIndex(of: col).map { $0 + 1 } ?? 0
                if pkIndex != expectedPk { problems.append("\(name).\(col): Schlüssel \(pkIndex) statt \(expectedPk)") }
            }
            let indices = (e["indices"] as? [[String: Any]]) ?? []
            let list = try db.query("PRAGMA index_list(`\(name)`)").filter { $0.text("origin") == "c" }
            if Set(list.compactMap { $0.text("name") }) != Set(indices.map { $0.str("name") }) { problems.append("\(name): Indizes") }
            for i in indices {
                let index = i.str("name")
                guard let row = list.first(where: { $0.text("name") == index }) else { continue }
                if row.bool("unique") != (i["unique"] as? Bool ?? false) { problems.append("\(index): UNIQUE") }
                let cols = try db.query("PRAGMA index_info(`\(index)`)").sorted { $0.int("seqno") < $1.int("seqno") }.compactMap { $0.text("name") }
                if cols != i["columnNames"] as? [String] { problems.append("\(index): Spalten \(cols)") }
            }
        }
        let hash = try db.query("SELECT identity_hash FROM room_master_table WHERE id = 42").first?.text("identity_hash")
        if hash != schema["identityHash"] as? String { problems.append("Prüfsumme \(hash ?? "-")") }
        let userVersion = try db.query("PRAGMA user_version").first?.int("user_version")
        if userVersion != Int64(version) { problems.append("user_version \(userVersion ?? -1)") }
        return problems
    }

    // ---------------------------------------------------------------- Room → iOS → Room

    private var pairVector: [String: Any] { get throws { try Repo.json("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-pair-room.json") } }

    /// Room-Datenbank aus der Kopplungsdatei der App (verschlüsselt an den Geräteschlüssel) nach [to].
    static func androidDatabase(file: Data, devicePrivate: Data, to url: URL) throws {
        var offset = 0
        let plain = try BackupFormat.open { n in
            let part = file.subdata(in: offset..<min(file.count, offset + n))
            offset += part.count
            return part
        }.decrypt(privateKey: devicePrivate)
        let zip = ZipReader { try plain.read($0) }
        while let entry = try zip.next() {
            if entry.name == AccountBackup.androidDatabaseEntry { try zip.readAll().write(to: url) }
        }
    }

    /// Zeilen einer Tabelle als Text (SQL-Literal je Spalte, `quote()`), geschlüsselt nach [key].
    static func dump(_ db: SQLiteDatabase, _ table: String, key: [String], columns: [String], where condition: String = "1") throws -> [String: [String: String]] {
        let select = (key + columns).map { "quote(`\($0)`) AS `\($0)`" }.joined(separator: ", ")
        var out = [String: [String: String]]()
        for r in try db.query("SELECT \(select) FROM `\(table)` WHERE \(condition)") {
            let k = key.map { r.text($0) ?? "?" }.joined(separator: "|")
            out[k] = Dictionary(uniqueKeysWithValues: columns.map { ($0, r.text($0) ?? "?") })
        }
        return out
    }

    /// Die Kopplungsdatei der App übernimmt ein iPhone ([AndroidPairSource]); was es daraus als Room-Datenbank schreibt, hat für
    /// alles Übernommene dieselben Zeilen wie die Datenbank der App – Tabelle für Tabelle, Spalte für Spalte.
    func testAndroidArchiveSurvivesIosRoundTrip() async throws {
        let v = try pairVector
        let e = v.dict("expect")
        let dir = try tempDir()
        let file = hex(v.str("file"))
        let device = try keyPair(v.str("devicePrivate"))
        let account = v.str("account")
        let now = v.int("now")
        let original = dir.appendingPathComponent("android.db")
        try Self.androidDatabase(file: file, devicePrivate: device.privateKey, to: original)
        try file.write(to: dir.appendingPathComponent("in.meshup"))
        let staged = dir.appendingPathComponent("staged")
        let reason = await PairingArchive.stage(file: dir.appendingPathComponent("in.meshup"), device: device, account: account, into: staged, now: now)
        XCTAssertNil(reason)
        var config = MessengerConfiguration(databasePath: staged.appendingPathComponent("meshup.sqlite").path, nodes: [])
        config.lanBonjour = false
        let core = try Messenger(identity: device, account: account, mailboxSecret: Crypto.randomBytes(32), configuration: config)
        let work = dir.appendingPathComponent("export")
        let result = try await RoomExport.export(core, into: work, options: RoomExportOptions(purpose: .pair(.full), now: now))
        let out = try SQLiteDatabase(path: result.database.path)
        XCTAssertEqual(try Self.schemaProblems(out, version: RoomSchema.version), [])
        let android = try SQLiteDatabase(path: original.path)

        /// Für jede Zeile in [ours]: dieselben Werte wie in der App (fehlende Zeilen nennt [missing]).
        func same(_ table: String, key: [String], columns: [String], where condition: String = "1", expectAll: Bool = true,
                  except: [String: Set<String>] = [:], file: StaticString = #filePath, line: UInt = #line) throws {
            let ours = try Self.dump(out, table, key: key, columns: columns, where: condition)
            let theirs = try Self.dump(android, table, key: key, columns: columns, where: condition)
            XCTAssertFalse(ours.isEmpty, "\(table): nichts geschrieben", file: file, line: line)
            if expectAll {
                XCTAssertEqual(Set(ours.keys), Set(theirs.keys), "\(table): Zeilen", file: file, line: line)
            }
            for (k, row) in ours {
                guard let other = theirs[k] else {
                    XCTFail("\(table) \(k): gibt es in der App nicht", file: file, line: line)
                    continue
                }
                for c in columns where row[c] != other[c] && !(except[k]?.contains(c) ?? false) {
                    XCTFail("\(table) \(k).\(c): \(row[c] ?? "-") statt \(other[c] ?? "-")", file: file, line: line)
                }
            }
        }

        let (b, c, eve) = (e.str("B"), e.str("C"), e.str("E"))
        // Kontakte, die die Übernahme kennt (gespeichert, blockiert, im Chat bzw. in der Liste).
        try same("contacts", key: ["key"], columns: ["name", "alias", "about", "avatarHash", "profileVersion", "saved", "verified", "blocked", "lastSeen",
                                                    "createdAt", "profileSentVersion", "pushEndpoint"],
                 where: "`key` IN ('\(b)', '\(c)', '\(eve)')")
        try same("peer_nodes", key: ["key"], columns: ["nodes", "mailboxes"], where: "`key` = '\(b)'")
        // Unterhaltungen samt Schaltern, Gruppenstand und Liste.
        try same("conversations", key: ["id"], columns: ["type", "peerKey", "title", "pinned", "muted", "archived", "disappearingMs", "favorite", "locked",
                                                         "groupVersion", "active", "inviteSecret", "avatarHash", "pinAdminsOnly", "description", "announce",
                                                         "callsOff", "selfKey"],
                 where: "selfKey IS NULL AND type IN (0, 1, 2) AND (type != 0 OR peerKey != '\(eve)')")
        try same("group_members", key: ["groupId", "memberKey"], columns: ["name", "admin", "anonymous", "moderator"])
        try same("group_bans", key: ["groupId", "memberKey"], columns: ["name"])
        // Verlauf: jede Nachricht, die die Übernahme kennt (ohne Hinweise und Anrufe; ohne blockierte Absender).
        let messageColumns = ["conversationId", "senderKey", "outgoing", "kind", "text", "mediaWidth", "mediaHeight", "mediaDuration", "waveform", "played",
                              "fileId", "replyToId", "timestamp", "sentAt", "status", "read", "deleted", "forwarded", "linkUrl", "linkTitle",
                              "linkDescription", "latitude", "longitude", "accuracy", "expiresAt", "editedAt", "storyId", "albumId", "albumIndex",
                              "viewOnce", "radio", "requestState", "requestUntil", "mentions", "mentionsMe", "threadRootId", "videoNote", "replyFallback"]
        // Bekannte Unterschiede der Übernahme (nicht des Exports): „Einmal ansehen“ kommt ohne Medium und darum ohne Maße; den Status
        // einer eigenen Gruppennachricht leitet iOS aus den Häkchen der Mitglieder ab.
        try same("messages", key: ["id"], columns: messageColumns,
                 where: "kind NOT IN (2, 4) AND conversationId IN (SELECT id FROM conversations WHERE type IN (0, 1)) AND senderKey != '\(eve)'",
                 except: ["'m-b9'": ["mediaWidth", "mediaHeight"], "'m-g2'": ["status"]])
        try same("reactions", key: ["messageId", "reactorKey"], columns: ["emoji", "at"],
                 where: "messageId IN (SELECT id FROM messages WHERE senderKey != '\(eve)')")
        try same("polls", key: ["messageId"], columns: ["options", "multiple", "endsAt", "closedAt"])
        try same("poll_votes", key: ["messageId", "voterKey"], columns: ["choices", "at"])
        // Häkchen im Einzelchat hält iOS nur als Status der Nachricht – Zeilen gibt es für Gruppen.
        try same("receipts", key: ["messageId", "recipientKey"], columns: ["sentAt", "deliveredAt", "readAt", "openedAt"], expectAll: false)
        try same("files", key: ["fileId"], columns: ["messageId", "name", "mime", "size", "chunkSize", "chunkCount", "key", "hashes"],
                 where: "messageId NOT LIKE 'feed:%'")
        try same("pins", key: ["messageId"], columns: ["conversationId", "until"])
        try same("calls", key: ["id"], columns: ["peerKey", "outgoing", "startedAt", "durationSec", "status", "video", "groupId"])
        try same("stickers", key: ["id"], columns: ["mime", "emoji", "usedAt", "addedAt"])
        try same("sticker_packs", key: ["id"], columns: ["name", "publisher"])
        try same("sticker_pack_items", key: ["packId", "stickerId"], columns: ["position"])
        try same("chat_lists", key: ["id"], columns: ["name", "emoji", "color", "position"], where: "deleted = 0")
        try same("chat_list_members", key: ["listId", "conversationId"], columns: [])
        // Feed: Beiträge mit Signatur Byte für Byte, Personen, Reaktionen, Stimmen.
        try same("feed_posts", key: ["authorKey", "id"], columns: ["authorName", "at", "receivedAt", "text", "width", "height", "linkUrl", "linkTitle",
                                                                   "replyAuthor", "replyId", "boostAuthor", "boostId", "boostName", "via", "likes",
                                                                   "replies", "reactions", "myReaction", "liked", "durationMs", "quoteAuthor", "quoteId",
                                                                   "sentAt", "auth", "editedAt", "mentions", "tags", "comment", "pollOptions", "pollEndsAt",
                                                                   "pollCounts", "myVote", "votedAt", "pollMulti", "pollVoters", "pollClosedAt"])
        try same("feed_people", key: ["key"], columns: ["following", "followingAt", "follower", "followerAt", "muted", "requestAt"])
        try same("feed_likes", key: ["postId", "likerKey"], columns: ["liked", "at", "emoji"])
        // Gerätelisten und Uhren.
        try same("device_lists", key: ["accountKey"], columns: ["version", "issuedAt", "body", "signature"], where: "accountKey != '\(account)'")
        try same("devices", key: ["deviceKey"], columns: ["accountKey", "kind", "flags", "addedAt"], where: "accountKey != '\(account)'")
        try same("push_endpoints", key: ["deviceKey"], columns: ["accountKey", "endpoint"])
        try same("own_clocks", key: ["item"], columns: ["at"])

        // Vertrauensdaten der Gruppe: dieselben Felder, wie die App sie liest.
        let g = e.str("G")
        let ourTrust = try XCTUnwrap(try out.query("SELECT data FROM group_trust WHERE groupId = ?", [.text(g)]).first?.blob("data"))
        let theirTrust = try XCTUnwrap(try android.query("SELECT data FROM group_trust WHERE groupId = ?", [.text(g)]).first?.blob("data"))
        XCTAssertEqual(Messenger.androidGroupTrust(ourTrust), Messenger.androidGroupTrust(theirTrust))
        // Dateien: Profil- und Gruppenbilder, Fotos, Karten, Sticker liegen unter files/ und die Pfade zeigen auf den App-Ordner.
        let avatar = try XCTUnwrap(try out.query("SELECT avatarPath FROM contacts WHERE `key` = ?", [.text(b)]).first?.text("avatarPath"))
        XCTAssertTrue(avatar.hasPrefix(RoomExport.filesDir + "/avatars/"))
        XCTAssertTrue(result.files.contains(String(avatar.dropFirst(RoomExport.filesDir.count + 1))))
        XCTAssertEqual(try Data(contentsOf: result.filesRoot.appendingPathComponent(String(avatar.dropFirst(RoomExport.filesDir.count + 1)))),
                       hex(e.dict("images").str("avatars/contact_B.jpg")))
        for f in result.files { XCTAssertTrue(PairingArchive.androidAllowed("files/" + f), f) }
    }

    // ---------------------------------------------------------------- iOS → Room → iOS

    /// Kern über [path] als Zweitgerät [device] des Kontos [account] (nicht gestartet).
    private func core(_ path: URL, device: KeyPair, account: String) throws -> Messenger {
        var config = MessengerConfiguration(databasePath: path.path, nodes: [])
        config.lanBonjour = false
        return try Messenger(identity: device, account: account, mailboxSecret: Crypto.randomBytes(32), configuration: config)
    }

    /// Ein iPhone mit allem, was die Kopplungsdatei der App hergibt, und dazu, was iOS selbst schreibt (Linkvorschau mit Bild,
    /// Sprachnachricht mit Ton, eigenes Foto als P2P-Datei, Selbstlöschendes, Erwähnung, Anruf), schreibt seine Room-Datenbank;
    /// ein zweites iPhone übernimmt sie über [AndroidPairSource] – und hat dieselben Chats, Nachrichten, Gruppen und Beiträge.
    func testIosStoreSurvivesRoomRoundTrip() async throws {
        let v = try pairVector
        let e = v.dict("expect")
        let dir = try tempDir()
        let device = try keyPair(v.str("devicePrivate"))
        let account = v.str("account")
        let now = v.int("now")
        try hex(v.str("file")).write(to: dir.appendingPathComponent("in.meshup"))
        let staged = dir.appendingPathComponent("staged")
        let reason = await PairingArchive.stage(file: dir.appendingPathComponent("in.meshup"), device: device, account: account, into: staged, now: now)
        XCTAssertNil(reason)
        let first = try core(staged.appendingPathComponent("meshup.sqlite"), device: device, account: account)
        let (b, c, g) = (e.str("B"), e.str("C"), e.str("G"))
        try await first.roomTestAdditions(b: b, c: c, group: g, now: now)

        let result = try await RoomExport.export(first, into: dir.appendingPathComponent("export"), options: RoomExportOptions(purpose: .pair(.full), now: now))
        let source = try AndroidPairSource(database: result.database, files: result.filesRoot, filesDir: RoomExport.filesDir)
        XCTAssertTrue(source.isRoom)
        let second = try core(dir.appendingPathComponent("second.sqlite"), device: device, account: account)
        let settings = try JSONDecoder().decode(AndroidPairSource.AccountSettings.self, from: Data(result.account.json.utf8))
        let counts = await second.importAndroidPair(source, pending: .init(account: settings, filesDir: RoomExport.filesDir, names: nil, snapshotAt: nil),
                                                    now: now)
        XCTAssertGreaterThan(counts.messages, 0)
        XCTAssertNotNil(result.account.avatarPath, "eigenes Profilbild")

        // Tabelle für Tabelle des iOS-Schemas: dieselben Zeilen. Außer Acht: wann etwas eingetragen wurde, und was nur dieses
        // Gerät betrifft (welche Vorschauen es beim Hauptgerät nachlädt).
        let ignore: [String: Set<String>] = ["migrations": ["at"], "chat_locks": ["at"], "device_hints": ["at"], "device_lists": ["at"],
                                             "group_bans": ["at"], "files": ["created_at"], "pair_missing": ["*"]]
        // Grenzen der Übernahme auf iOS (nicht des Exports; die App liest beides): eine fertige P2P-Datei lädt iOS neu statt aus
        // files/<ID>.bin, der feste Standort bekommt die Uhr der Übernahme, „Einmal ansehen“ kommt ohne Maße.
        let fileId = try XCTUnwrap(try first.store.db.query("SELECT file_id FROM files WHERE message_id = 'ios-file'").first?.text("file_id"))
        let known = ["files '\(fileId)'.have_count", "files '\(fileId)'.complete", "files '\(fileId)'.own",
                     "messages '\(b)'|'m-b6'.media", "messages '\(b)'|'m-b9'.media"]
        let problems = try Self.storeDifferences(first.store.db, second.store.db, ignore: ignore).filter { p in !known.contains { p.hasPrefix($0) } }
        XCTAssertEqual(problems, [])
        // Die versiegelte Datei liegt bei: dieselben Blöcke, die das Angebot nennt.
        XCTAssertTrue(result.files.contains("files/\(fileId).bin"))
        XCTAssertTrue(FileManager.default.fileExists(atPath: result.filesRoot.appendingPathComponent("files/\(fileId).bin").path))

        // Passt die Datei nicht mehr zum Angebot, bleibt sie hier und gilt in der App als nicht geladen.
        var broken = try await first.roomExport(into: dir.appendingPathComponent("broken"), options: RoomExportOptions(purpose: .pair(.full), now: now))
        XCTAssertEqual(broken.seals.map(\.relative), ["files/\(fileId).bin"])
        broken.seals[0].hashes = Data(repeating: 0, count: broken.seals[0].hashes.count)
        try RoomExport.seal(&broken)
        XCTAssertFalse(broken.files.contains("files/\(fileId).bin"))
        XCTAssertFalse(FileManager.default.fileExists(atPath: broken.filesRoot.appendingPathComponent("files/\(fileId).bin").path))
        let row = try XCTUnwrap(try SQLiteDatabase(path: broken.database.path).query("SELECT complete, haveCount, length(have) AS n FROM files WHERE fileId = ?",
                                                                                    [.text(fileId)]).first)
        XCTAssertEqual([row.int("complete"), row.int("haveCount"), row.int("n")], [0, 0, 0])
    }

    /// Unterschiede zwischen zwei iOS-Datenbanken, Zeile für Zeile nach Primärschlüssel; JSON-Text wird vor dem Vergleich
    /// normalisiert (Reihenfolge der Felder). [ignore]: Tabelle → Spalten („*“ = ganze Tabelle).
    static func storeDifferences(_ one: SQLiteDatabase, _ two: SQLiteDatabase, ignore: [String: Set<String>]) throws -> [String] {
        func normal(_ s: String) -> String {
            let inner: Data
            if s.hasPrefix("'{") || s.hasPrefix("'["), s.hasSuffix("'") {
                inner = Data(String(s.dropFirst().dropLast()).replacingOccurrences(of: "''", with: "'").utf8)
            } else if s.hasPrefix("X'5B") || s.hasPrefix("X'7B"), let d = Data(hex: String(s.dropFirst(2).dropLast()).lowercased()) {
                inner = d
            } else {
                return s
            }
            guard let obj = try? JSONSerialization.jsonObject(with: inner),
                  let data = try? JSONSerialization.data(withJSONObject: obj, options: [.sortedKeys, .fragmentsAllowed]) else { return s }
            return String(decoding: data, as: UTF8.self)
        }
        var out = [String]()
        let tables = try one.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name").compactMap { $0.text("name") }
        for table in tables where !(ignore[table]?.contains("*") ?? false) {
            let info = try one.query("PRAGMA table_info(`\(table)`)")
            let columns = info.compactMap { $0.text("name") }.filter { !(ignore[table]?.contains($0) ?? false) }
            var key = info.filter { $0.int("pk") > 0 }.sorted { $0.int("pk") < $1.int("pk") }.compactMap { $0.text("name") }
            if key.isEmpty { key = columns }
            func rows(_ db: SQLiteDatabase) throws -> [String: [String: String]] {
                let all = Array(Set(key + columns))
                let select = all.map { "quote(`\($0)`) AS `\($0)`" }.joined(separator: ", ")
                var r = [String: [String: String]]()
                for row in try db.query("SELECT \(select) FROM `\(table)`") {
                    r[key.map { row.text($0) ?? "?" }.joined(separator: "|")] = Dictionary(uniqueKeysWithValues: columns.map { ($0, normal(row.text($0) ?? "?")) })
                }
                return r
            }
            let a = try rows(one)
            let b = try rows(two)
            for k in Set(a.keys).symmetricDifference(b.keys).sorted() {
                out.append("\(table) \(k.prefix(120)): nur \(a[k] == nil ? "danach" : "vorher")")
            }
            for (k, row) in a.sorted(by: { $0.key < $1.key }) {
                guard let other = b[k] else { continue }
                for c in columns where row[c] != other[c] {
                    out.append("\(table) \(k.prefix(120)).\(c): \(row[c]?.prefix(200) ?? "-") ≠ \(other[c]?.prefix(200) ?? "-")")
                }
            }
        }
        return out
    }
}

extension Messenger {
    /// Was iOS selbst in den Verlauf schreibt (für [RoomExportTests.testIosStoreSurvivesRoomRoundTrip]).
    func roomTestAdditions(b: String, c: String, group: String, now: Int64) async throws {
        func text(_ id: String, _ chat: String, outgoing: Bool, _ s: String, at: Int64, expires: Int64 = 0) {
            _ = store.insert(ChatMessage(id: id, chat: chat, outgoing: outgoing, kind: .text, text: s, sentAt: at, receivedAt: at,
                                         status: outgoing ? .read : .delivered, read: true, replyTo: nil, expiresAt: expires, edited: false, deleted: false))
        }
        // Linkvorschau mit Bild, weitergeleitet.
        text("ios-link", b, outgoing: true, "Schau https://example.org/a", at: now - 9_000)
        store.setExtras(chat: b, id: "ios-link", poll: nil, link: LinkPreview(url: "https://example.org/a", title: "Titel", description: "Mehr",
                                                                             image: Data([0xFF, 0xD8, 0xFF, 0xE0, 1, 2, 3])),
                        thread: nil, forwarded: true)
        // Sprachnachricht mit Ton und Wellenform, abgespielt.
        _ = store.insert(ChatMessage(id: "ios-voice", chat: b, outgoing: false, kind: .text, text: "", sentAt: now - 8_000, receivedAt: now - 8_000,
                                     status: .delivered, read: true, replyTo: nil, expiresAt: 0, edited: false, deleted: false))
        var voice = MessageMedia()
        voice.voice = .init(durationMs: 2_500, waveform: Data([1, 5, 9, 5, 1]))
        voice.opened = true
        store.setMedia(chat: b, id: "ios-voice", voice)
        store.setAttachment(chat: b, id: "ios-voice", kind: "audio", Data(repeating: 0x4F, count: 300))
        // Eigenes Foto als Datei (P2P, beim Koppeln in voller Größe neu versiegelt).
        let plain = FileManager.default.temporaryDirectory.appendingPathComponent("room-\(UUID().uuidString).jpg")
        try Data(repeating: 0xAB, count: 70_000).write(to: plain)
        defer { try? FileManager.default.removeItem(at: plain) }
        let (_, row) = try files.prepareOutgoing(source: plain, name: "bild.jpg", mime: "image/jpeg")
        _ = store.insert(ChatMessage(id: "ios-file", chat: b, outgoing: true, kind: .text, text: "", sentAt: now - 7_000, receivedAt: now - 7_000,
                                     status: .delivered, read: true, replyTo: nil, expiresAt: 0, edited: false, deleted: false))
        await files.registerOwn(row, chat: b, messageId: "ios-file")
        var file = MessageMedia()
        file.file = .init(fileId: row.fileId, name: row.name, mime: row.mime, size: row.size, width: 40, height: 30)
        store.setMedia(chat: b, id: "ios-file", file)
        // Selbstlöschend (läuft noch) und eine Erwähnung in der Gruppe.
        text("ios-exp", c, outgoing: true, "Gleich weg", at: now - 6_000, expires: Store.now() + 86_400_000)
        text("ios-g1", group, outgoing: true, "@Bert schau", at: now - 5_000)
        store.setGroupMessageInfo(chat: group, id: "ios-g1", sender: nil, mentions: [Mention(id: b, start: 0, length: 5)])
        // Konto: Tippen verborgen.
        store.setSetting("privacy.typing", "0")
        // Verpasster Videoanruf von C.
        let call = store.logCall(CallLogEntry(id: "ios-call", peerKey: c, outgoing: false, startedAt: now - 4_000, durationSec: 0, status: .missed, video: true))
        store.writeCallMessage(call)
    }
}
