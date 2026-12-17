import Foundation
import XCTest
@testable import MeshUpCore

/// Dateien eines iPhones für ein Android-Handy ([RoomArchive]): Kopplungsdatei und Umzugsdatei mit den Einträgen, die die App
/// selbst schreibt (PairingArchive.export bzw. AccountBackup.export), Manifest, Einstellungen und Room-Datenbank – und was ein
/// Gerät, das sie wie die App liest, daraus hat.
final class RoomArchiveTests: XCTestCase {
    private var dirs: [URL] = []

    override func tearDown() {
        for d in dirs { try? FileManager.default.removeItem(at: d) }
        super.tearDown()
    }

    private func tempDir() throws -> URL {
        let d = FileManager.default.temporaryDirectory.appendingPathComponent("room-archive-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        dirs.append(d)
        return d
    }

    /// iPhone-Hauptgerät mit Kontoschlüssel in [secrets].
    static func primary(_ path: URL, secrets: MemorySecretStore) throws -> Messenger {
        let identities = IdentityStore(secrets: secrets)
        let keys = try identities.load() ?? identities.create()
        var config = MessengerConfiguration(databasePath: path.path, nodes: [])
        config.lanBonjour = false
        return try Messenger(identity: keys, mailboxSecret: try identities.mailboxSecret(), configuration: config)
    }

    /// Einträge der verschlüsselten Datei [file] in ihrer Reihenfolge (entschlüsselt mit dem privaten Geräteschlüssel).
    static func entries(_ file: Data, devicePrivate: Data) throws -> [(name: String, data: Data)] {
        let plain = try BackupFormat.open(data: file).decrypt(privateKey: devicePrivate)
        let zip = ZipReader { try plain.read($0) }
        var out = [(String, Data)]()
        while let e = try zip.next() { out.append((e.name, try zip.readAll(limit: 1 << 26))) }
        return out
    }

    /// Nachrichten, die ein Android-Gerät haben soll (ohne Hinweiszeilen – die schreibt die App selbst –, Anrufe schon).
    static func transferable(_ store: Store, chat: String) -> [String] {
        store.messages(chat: chat).filter { $0.kind != .system || $0.id.hasPrefix("call-") }.map(\.id).sorted()
    }

    func testPairArchiveIsWhatTheAppWrites() async throws {
        let dir = try tempDir()
        let m = try Self.primary(dir.appendingPathComponent("a.sqlite"), secrets: MemorySecretStore())
        await m.ensureOwnList()
        let d = try await m.fillRoomTestData(dir: dir)
        let device = KeyPair.generate()
        let file = dir.appendingPathComponent("pair.meshup")
        let names = [m.myKey: "iPhone", device.publicKey.hex: "Pixel"]
        let size = try await RoomArchive.writePair(messenger: m, device: device.publicKey, target: file, names: names, content: .full, snapshotAt: 1234,
                                                   appVersion: "ios-test")
        XCTAssertEqual(size, AccountBackup.fileSize(file))
        let entries = try Self.entries(Data(contentsOf: file), devicePrivate: device.privateKey)
        // Wie PairingArchive.write der App: Manifest, Einstellungen, Datenbank, dann Dateien – nie Schlüssel.
        XCTAssertEqual(entries.prefix(3).map(\.name), ["manifest.json", "account/settings.json", "db/meshup.db"])
        for e in entries.dropFirst(3) { XCTAssertTrue(PairingArchive.androidAllowed(e.name), e.name) }
        let manifestJSON = try XCTUnwrap(JSONSerialization.jsonObject(with: entries[0].data) as? [String: Any])
        XCTAssertNil(manifestJSON["platform"], "die App liest es als ihre eigene Datei")
        let manifest = try JSONDecoder().decode(BackupManifest.self, from: entries[0].data)
        XCTAssertEqual(manifest.mode, "pair")
        XCTAssertEqual(manifest.publicKey, m.myKey)
        XCTAssertEqual(manifest.dbVersion, RoomSchema.version)
        XCTAssertEqual(manifest.filesDir, RoomExport.filesDir)
        XCTAssertEqual(manifest.format, AccountBackup.format)
        XCTAssertEqual(manifest.media, true)
        XCTAssertEqual(manifest.name, "Anna")
        XCTAssertGreaterThan(manifest.bytes ?? 0, 0)
        let pending = try JSONDecoder().decode(AndroidPairSource.Pending.self, from: entries[1].data)
        XCTAssertEqual(pending.filesDir, RoomExport.filesDir)
        XCTAssertEqual(pending.names, names)
        XCTAssertEqual(pending.snapshotAt, 1234)
        XCTAssertEqual(pending.account.name, "Anna")
        XCTAssertEqual(pending.account.about, "Unterwegs")
        XCTAssertEqual(pending.account.readReceipts, false)
        XCTAssertNil(pending.account.typingIndicators, "Vorgabe weggelassen wie kotlinx")
        let avatar = try XCTUnwrap(pending.account.avatarPath)
        XCTAssertTrue(avatar.hasPrefix(RoomExport.filesDir + "/avatars/me_"))
        XCTAssertEqual(entries.first { $0.name == "files/" + avatar.dropFirst(RoomExport.filesDir.count + 1) }?.data, m.store.avatar(of: m.myKey))
        let db = dir.appendingPathComponent("room.db")
        try entries[2].data.write(to: db)
        XCTAssertEqual(try RoomExportTests.schemaProblems(try SQLiteDatabase(path: db.path), version: RoomSchema.version), [])

        // Ein Gerät, das sie wie die App liest (iOS über AndroidPairSource), hat dieselben Chats, Nachrichten, Gruppen und Beiträge.
        let staged = dir.appendingPathComponent("staged")
        let reason = await PairingArchive.stage(file: file, device: device, account: m.myKey, into: staged)
        XCTAssertNil(reason)
        let copy = try Store(path: staged.appendingPathComponent("meshup.sqlite").path)
        for chat in [d.bert, d.carla, d.group, d.list] {
            XCTAssertEqual(Self.transferable(copy, chat: chat), Self.transferable(m.store, chat: chat), chat)
        }
        XCTAssertEqual(copy.image(chat: d.bert, id: d.ids["photo"]!), m.store.image(chat: d.bert, id: d.ids["photo"]!), "Foto in voller Größe")
        XCTAssertEqual(copy.message(d.ids["poll"]!, chat: d.bert)?.votes[d.bert]?.choices, [0])
        XCTAssertEqual(copy.message("in-1", chat: d.bert)?.reactions[m.myKey]?.emoji, "👍")
        XCTAssertEqual(copy.message(d.ids["group"]!, chat: d.group)?.mentions, [Mention(id: d.bert, start: 0, length: 5)])
        XCTAssertEqual(copy.groupMembers(d.group).map(\.key).sorted(), m.store.groupMembers(d.group).map(\.key).sorted())
        XCTAssertEqual(copy.groupTrust(d.group), m.store.groupTrust(d.group))
        XCTAssertEqual(copy.broadcastList(d.list)?.recipients, [d.bert, d.carla])
        XCTAssertEqual(copy.calls().map(\.id), ["call-1"])
        XCTAssertEqual(copy.chatLists().first?.chats.sorted(), [d.bert, d.group].sorted())
        XCTAssertEqual(copy.myStickers().map(\.id), m.store.myStickers().map(\.id))
        XCTAssertGreaterThan(copy.message(d.ids["reply"]!, chat: d.bert)?.pinnedUntil ?? 0, 0, "angeheftet")
        XCTAssertEqual(copy.allFeedRows().map(\.id), [d.post])
        XCTAssertEqual(copy.allFeedRows().first?.signed, true, "eigene Beiträge mit Signatur")
        XCTAssertEqual(copy.feedPeople().first { $0.key == d.bert }?.following, .following)
        XCTAssertEqual(copy.setting("profile.name"), "Anna")
        XCTAssertEqual(copy.setting("privacy.readReceipts"), "0")
        XCTAssertEqual(copy.avatar(of: m.myKey), m.store.avatar(of: m.myKey))
    }

    func testMoveArchiveIsWhatTheAppWrites() async throws {
        let dir = try tempDir()
        let secrets = MemorySecretStore()
        let m = try Self.primary(dir.appendingPathComponent("a.sqlite"), secrets: secrets)
        await m.ensureOwnList()
        let d = try await m.fillRoomTestData(dir: dir)
        let device = KeyPair.generate()
        var file = Data()
        let size = try await RoomArchive.writeMove(messenger: m, secrets: secrets, recipient: BackupFormat.recipientForKey(device.publicKey), media: true,
                                                   videos: true, appVersion: "ios-test") { file.append($0) }
        XCTAssertEqual(size, Int64(file.count))
        let entries = try Self.entries(file, devicePrivate: device.privateKey)
        // Wie AccountBackup.export der App: Manifest, Schlüssel, Pseudonyme, DataStore, dann Datenbank und Dateien.
        XCTAssertEqual(entries.prefix(5).map(\.name), ["manifest.json", "keys/identity.key", "keys/pseudonyms.json", "datastore/settings.preferences_pb",
                                                       "db/meshup.db"])
        for e in entries.dropFirst(5) { XCTAssertTrue(RoomArchive.moveAllowed(e.name), e.name) }
        let manifest = try JSONDecoder().decode(BackupManifest.self, from: entries[0].data)
        XCTAssertNil(manifest.mode)
        XCTAssertNil(manifest.platform)
        XCTAssertNil(manifest.secondary)
        XCTAssertEqual(manifest.publicKey, m.myKey)
        XCTAssertEqual(manifest.videos, true)
        XCTAssertEqual(try KeyPair.fromPrivate(entries[1].data).publicKey.hex, m.myKey)
        XCTAssertEqual(String(decoding: entries[2].data, as: UTF8.self), "[]")
        let prefs = try DataStorePreferences.decode(entries[3].data)
        XCTAssertEqual(prefs["onboarded"], .bool(true))
        XCTAssertEqual(prefs["profile_name"], .string("Anna"))
        XCTAssertEqual(prefs["profile_about"], .string("Unterwegs"))
        XCTAssertEqual(prefs["read_receipts"], .bool(false))
        XCTAssertEqual(prefs["privacy_typing"], .bool(true))
        XCTAssertNil(prefs["push_endpoint"], "das neue Handy meldet seine eigene an")
        guard case .string(let avatar) = prefs["profile_avatar_path"] else { return XCTFail("Profilbild fehlt") }
        XCTAssertNotNil(entries.first { $0.name == "files/" + avatar.dropFirst(RoomExport.filesDir.count + 1) })
        // Beim Umzug kommt alles mit: Entwürfe, Sterne, Geplantes, die ganze Datei.
        let db = dir.appendingPathComponent("room.db")
        try entries[4].data.write(to: db)
        let room = try SQLiteDatabase(path: db.path)
        XCTAssertEqual(try RoomExportTests.schemaProblems(room, version: RoomSchema.version), [])
        let fileRow = try XCTUnwrap(try room.query("SELECT fileId, complete, own FROM files").first)
        XCTAssertEqual(fileRow.int("complete"), 1)
        XCTAssertEqual(fileRow.int("own"), 1, "eigene Datei: das neue Handy liefert sie weiter")
        XCTAssertNotNil(entries.first { $0.name == "files/files/\(fileRow.text("fileId") ?? "").bin" })
        XCTAssertEqual(try room.query("SELECT COUNT(*) AS n FROM conversations WHERE id IN (?, ?, ?)",
                                      [.text(d.bert), .text(d.group), .text(String(d.list.dropFirst(BroadcastRules.idPrefix.count)))]).first?.int("n"), 3)
    }

    /// Kontoschlüssel fehlt (Zweitgerät): keine Umzugsdatei – die App nähme sie nicht.
    func testMoveNeedsTheAccountKey() async throws {
        let dir = try tempDir()
        let m = try Self.primary(dir.appendingPathComponent("a.sqlite"), secrets: MemorySecretStore())
        do {
            _ = try await RoomArchive.writeMove(messenger: m, secrets: MemorySecretStore(), recipient: BackupFormat.recipientForKey(KeyPair.generate().publicKey),
                                                media: false, videos: false, appVersion: "ios-test") { _ in }
            XCTFail("ohne Kontoschlüssel geschrieben")
        } catch let e as BackupError {
            XCTAssertEqual(e.reason, .incomplete)
        }
    }

    /// DataStore der App: jede Art von Wert hin und zurück, Unbekanntes überlesen, Kaputtes erkannt.
    func testDataStorePreferences() throws {
        let entries: [(String, DataStorePreferences.Value)] = [
            ("b", .bool(true)), ("f", .float(1.5)), ("i", .int(-3)), ("l", .long(1_797_000_000_000)), ("s", .string("Grüße")),
            ("set", .strings(["a", "b"])), ("d", .double(2.25)), ("x", .bytes(Data([1, 2]))),
        ]
        let data = DataStorePreferences.encode(entries)
        let back = try DataStorePreferences.decode(data)
        XCTAssertEqual(back.count, entries.count)
        for (k, v) in entries { XCTAssertEqual(back[k], v, k) }
        // Negatives int32 wie protobuf: 10 Byte.
        XCTAssertEqual(DataStorePreferences.encode([("i", .int(-1))]).count, 2 + 3 + 2 + 1 + 10)
        // Ein Feld, das es (noch) nicht gibt, wird überlesen.
        var extra = data
        extra.append(contentsOf: [0x10, 0x05])
        XCTAssertEqual(try DataStorePreferences.decode(extra).count, entries.count)
        XCTAssertThrowsError(try DataStorePreferences.decode(Data([0x0A, 0x7F, 0x01])))
    }

    /// Schreibt Vectors/ios-room.json (MESHUP_WRITE_IOS_VECTORS=1): Kopplungs- und Umzugsdatei eines iPhones mit Konto 0x11 an
    /// den Geräteschlüssel 0x21, gefüllt wie [fillRoomTestData] – IosRoomVectorsTest.kt öffnet beide mit dem Code der App
    /// (Manifest, Einstellungen, DataStore, Schema gegen 59.json, Zeilen mit der Bedeutung der DAOs, CLEANUP). Sonst prüft er die
    /// eingecheckte Datei mit dem Core: Einträge, Schema, und dass sie sich wie eine Datei der App bereitstellen lassen.
    func testIosRoomFilesForAndroid() async throws {
        let url = Repo.root.appendingPathComponent("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/ios-room.json")
        let device = try KeyPair.fromPrivate(Data(repeating: 0x21, count: 32))
        if ProcessInfo.processInfo.environment["MESHUP_WRITE_IOS_VECTORS"] == "1" {
            let dir = try tempDir()
            let secrets = MemorySecretStore()
            try secrets.write(IdentityStore.identityName, Data(repeating: 0x11, count: 32))
            let m = try Self.primary(dir.appendingPathComponent("a.sqlite"), secrets: secrets)
            await m.ensureOwnList()
            let d = try await m.fillRoomTestData(dir: dir)
            let snapshotAt: Int64 = 1_791_727_402_000
            let names = [m.myKey: "iPhone von Anna", device.publicKey.hex: "Pixel 8"]
            let pair = dir.appendingPathComponent("pair.meshup")
            _ = try await RoomArchive.writePair(messenger: m, device: device.publicKey, target: pair, names: names, content: .full,
                                                snapshotAt: snapshotAt, appVersion: "ios-1.0")
            var move = Data()
            _ = try await RoomArchive.writeMove(messenger: m, secrets: secrets, recipient: BackupFormat.recipientForKey(device.publicKey), media: true,
                                                videos: true, appVersion: "ios-1.0") { move.append($0) }
            let fileId = try XCTUnwrap(m.store.message(d.ids["file"]!, chat: d.bert)?.media?.file?.fileId)
            let original = try XCTUnwrap(m.store.file(fileId))
            let plain = try Data(contentsOf: await m.files.plainURL(fileId: fileId, name: original.name))
            let expect: [String: Any] = [
                "bert": d.bert, "carla": d.carla, "group": d.group, "list": String(d.list.dropFirst(BroadcastRules.idPrefix.count)),
                "chatList": d.chatList, "post": d.post, "ids": d.ids, "fileId": fileId, "fileSha256": Crypto.sha256(plain).hex,
                "fileName": original.name,
            ]
            let json: [String: Any] = [
                "account": m.myKey, "device": device.publicKey.hex, "devicePrivate": device.privateKey.hex, "filesDir": RoomExport.filesDir,
                "snapshotAt": snapshotAt, "names": names, "pair": try Data(contentsOf: pair).hex, "move": move.hex, "expect": expect,
            ]
            try JSONSerialization.data(withJSONObject: json, options: [.prettyPrinted, .sortedKeys, .withoutEscapingSlashes]).write(to: url)
        }
        guard let data = try? Data(contentsOf: url) else { throw XCTSkip("Vectors/ios-room.json fehlt") }
        let o = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        let account = o.str("account")
        let e = o.dict("expect")
        let dir = try tempDir()

        // Kopplungsdatei: wie PairingArchive.write der App, Schema 59; bereitgestellt wie eine Datei der App.
        let pairEntries = try Self.entries(hex(o.str("pair")), devicePrivate: device.privateKey)
        XCTAssertEqual(pairEntries.prefix(3).map(\.name), ["manifest.json", "account/settings.json", "db/meshup.db"])
        let pairManifest = try JSONDecoder().decode(BackupManifest.self, from: pairEntries[0].data)
        XCTAssertEqual(pairManifest.mode, "pair")
        XCTAssertEqual(pairManifest.publicKey, account)
        XCTAssertEqual(pairManifest.dbVersion, RoomSchema.version)
        let pairDB = dir.appendingPathComponent("pair.db")
        try pairEntries[2].data.write(to: pairDB)
        XCTAssertEqual(try RoomExportTests.schemaProblems(try SQLiteDatabase(path: pairDB.path), version: RoomSchema.version), [])
        let pairFile = dir.appendingPathComponent("pair.meshup")
        try hex(o.str("pair")).write(to: pairFile)
        let staged = dir.appendingPathComponent("staged")
        let reason = await PairingArchive.stage(file: pairFile, device: device, account: account, into: staged)
        XCTAssertNil(reason)
        let copy = try Store(path: staged.appendingPathComponent("meshup.sqlite").path)
        XCTAssertNotNil(copy.message(e.dict("ids").str("photo"), chat: e.str("bert")))
        XCTAssertTrue(Set(copy.groupMembers(e.str("group")).map(\.key)).isSuperset(of: [e.str("bert"), e.str("carla")]))

        // Umzugsdatei: wie AccountBackup.export der App, mit Kontoschlüssel; bereitgestellt wie eine Umzugsdatei der App.
        let moveEntries = try Self.entries(hex(o.str("move")), devicePrivate: device.privateKey)
        XCTAssertEqual(moveEntries.prefix(5).map(\.name), ["manifest.json", "keys/identity.key", "keys/pseudonyms.json", RoomArchive.dataStoreEntry,
                                                           "db/meshup.db"])
        XCTAssertEqual(try KeyPair.fromPrivate(moveEntries[1].data).publicKey.hex, account)
        XCTAssertNotNil(moveEntries.first { $0.name == "files/files/\(e.str("fileId")).bin" })
        let plain = try BackupFormat.open(data: hex(o.str("move"))).decrypt(privateKey: device.privateKey)
        let restored = try await AndroidMoveImport.stage(plain: plain, into: dir.appendingPathComponent("moved"))
        XCTAssertEqual(restored.manifest.publicKey, account)
        XCTAssertGreaterThan(restored.messages, 0)
    }
}
