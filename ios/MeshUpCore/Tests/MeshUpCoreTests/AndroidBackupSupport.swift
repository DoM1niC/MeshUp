import Foundation
import XCTest
@testable import MeshUpCore

/// Baut ein Backup der Android-App von Hand: Room-Datenbank aus der exportierten Schema-Datei (59.json), Einträge in der
/// Reihenfolge der App, verschlüsselt wie BackupFormat mit einem Passwort (kleine KDF-Kosten, damit es schnell geht). Den Beweis
/// mit einer Datei aus dem Code der App führen die Vektoren (AndroidAccountVectorTests).
final class AndroidBackupFixture {
    static let filesDir = "/data/user/0/eu.threedns.meshup/files"
    static let password = "Ein sicheres Passwort 1"

    let account = KeyPair.generate()
    let dir: URL
    let database: URL
    let db: SQLiteDatabase
    var files = [(name: String, data: Data)]()
    var pseudonyms = [(key: String, privateKey: String)]()
    var preferences = [String: DataStorePreferences.Value]()
    private var time: Int64 = 1_700_000_000_000

    init() throws {
        dir = FileManager.default.temporaryDirectory.appendingPathComponent("android-backup-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        database = dir.appendingPathComponent("android.db")
        db = try SQLiteDatabase(path: database.path)
        let schema = try Repo.json("app/schemas/eu.threedns.meshup.data.db.AppDatabase/59.json")
        for e in schema.dict("database").list("entities") {
            // NOT NULL weg: Ein Test füllt nur die Spalten, um die es ihm geht.
            try db.execute(e.str("createSql").replacingOccurrences(of: "${TABLE_NAME}", with: e.str("tableName")).replacingOccurrences(of: " NOT NULL", with: ""))
        }
    }

    var me: String { account.publicKey.hex }

    func remove() { try? FileManager.default.removeItem(at: dir) }

    static func path(_ relative: String) -> SQLiteDatabase.Value { .text(filesDir + "/" + relative) }

    func insert(_ table: String, _ values: [String: SQLiteDatabase.Value]) throws {
        let keys = values.keys.sorted()
        try db.execute("INSERT INTO \(table)(\(keys.map { "`\($0)`" }.joined(separator: ", "))) VALUES(\(keys.map { _ in "?" }.joined(separator: ", ")))",
                       keys.map { values[$0]! })
    }

    @discardableResult
    func contact(_ name: String, saved: Bool = true, _ extra: [String: SQLiteDatabase.Value] = [:]) throws -> String {
        let key = KeyPair.generate().publicKey.hex
        try insert("contacts", ["key": .text(key), "name": .text(name), "saved": .bool(saved), "createdAt": .int(1), "blocked": .int(0)].merging(extra) { $1 })
        return key
    }

    func direct(_ peer: String, _ extra: [String: SQLiteDatabase.Value] = [:]) throws {
        try insert("conversations", ["id": .text(peer), "type": .int(0), "peerKey": .text(peer), "active": .int(1)].merging(extra) { $1 })
    }

    /// Nachricht mit fortlaufender Zeit (je 1 s später); [from] nil = eigene.
    func message(_ id: String, in chat: String, from: String?, kind: Int64 = 0, text: String? = nil, _ extra: [String: SQLiteDatabase.Value] = [:]) throws {
        time += 1000
        var v: [String: SQLiteDatabase.Value] = ["id": .text(id), "conversationId": .text(chat), "senderKey": .text(from ?? me), "outgoing": .bool(from == nil),
                                                 "kind": .int(kind), "timestamp": .int(time), "sentAt": .int(time - 1), "status": .int(from == nil ? 1 : 2),
                                                 "read": .int(1)]
        if let text { v["text"] = .text(text) }
        try insert("messages", v.merging(extra) { $1 })
    }

    func manifest(_ change: (inout BackupManifest) -> Void = { _ in }) -> BackupManifest {
        var m = BackupManifest(format: 2, createdAt: 1, publicKey: me, name: "Anna", filesDir: Self.filesDir, media: true, dbVersion: 59, videos: true,
                               bytes: 0, appVersion: "test", secondary: nil, device: nil, mode: nil, platform: nil)
        change(&m)
        return m
    }

    /// Verschlüsselte Datei. [entries] ersetzt die Einträge nach dem Manifest (für kaputte Archive).
    func archive(_ change: (inout BackupManifest) -> Void = { _ in }, entries: [(String, Data)]? = nil, manifestFirst: Bool = true) throws -> Data {
        try db.execute("PRAGMA wal_checkpoint(TRUNCATE)")
        let recipient = try BackupFormat.recipient(for: Self.password, kdf: KdfParams(memoryKiB: 8 * 1024, iterations: 1, parallelism: 1))
        var out = Data()
        let writer = try BackupWriter(recipient: recipient, chunkSize: 4096) { out.append($0) }
        let zip = ZipWriter { try writer.write($0) }
        let keys = try JSONSerialization.data(withJSONObject: pseudonyms.map { ["key": $0.key, "privateKey": $0.privateKey] })
        let rest = try entries ?? [("keys/identity.key", account.privateKey), ("keys/pseudonyms.json", keys),
                                   ("datastore/settings.preferences_pb", DataStorePreferences.encode(preferences.sorted { $0.key < $1.key }.map { ($0.key, $0.value) })),
                                   ("db/meshup.db", Data(contentsOf: database))] + files.map { ("files/" + $0.name, $0.data) }
        let first = ("manifest.json", try JSONEncoder().encode(manifest(change)))
        for (name, data) in manifestFirst ? [first] + rest : rest + [first] { try zip.add(name, data: data, time: 1, compress: !name.hasPrefix("files/")) }
        try zip.finish()
        try writer.finish()
        return out
    }

    static func source(_ file: Data) -> (Int) throws -> Data {
        var rest = file
        return { n in
            let part = rest.prefix(n)
            rest = rest.dropFirst(part.count)
            return Data(part)
        }
    }

    /// Wiederhergestelltes Konto: Datenbank und Schlüssel in [dir]/ios…
    struct Target {
        let path: String
        let secrets: MemorySecretStore
        let restored: AccountBackup.Restored
        let store: Store
        var dir: URL { URL(fileURLWithPath: path).deletingLastPathComponent() }
    }

    /// [moved]: dieselbe Datei, wie sie der direkte Umzug übernimmt.
    func restore(_ file: Data? = nil, moved: Bool = false) async throws -> Target {
        let secrets = MemorySecretStore()
        let path = dir.appendingPathComponent("ios-\(UUID().uuidString.prefix(8))/meshup.sqlite").path
        let opened = try AccountBackup.open(source: Self.source(try file ?? archive()), password: Self.password)
        defer { opened.discard() }
        let restored = try await AccountBackup.prepare(opened, moved: moved)
        try AccountBackup.apply(opened, databasePath: path, secrets: secrets)
        return Target(path: path, secrets: secrets, restored: restored, store: try Store(path: path))
    }

    /// [target] zieht auf ein Android-Handy um (RoomArchive.writeMove) und von dort wieder auf ein iPhone.
    func roundTrip(_ target: Target) async throws -> Target {
        var app = MoveAppContent { AndroidNote.text($0.text) }
        WallpaperHandover.take(dataDirectory: target.dir) { app.wallpapers.append(.init($0, jpeg: $1)) }
        var file = Data()
        let recipient = try BackupFormat.recipient(for: Self.password, kdf: KdfParams(memoryKiB: 8 * 1024, iterations: 1, parallelism: 1))
        _ = try await RoomArchive.writeMove(messenger: core(target), secrets: target.secrets, recipient: recipient, media: true, videos: true, appVersion: "ios-test",
                                            app: app) { file.append($0) }
        return try await restore(file, moved: true)
    }

    /// Das übernommene Konto – und dasselbe noch einmal, nachdem es von dort auf ein Android-Handy und zurück umgezogen ist:
    /// Unterwegs darf nichts fehlen.
    func bothWays() async throws -> [(name: String, target: Target)] {
        let file = try archive()
        return [("übernommen", try await restore(file)), ("hin und zurück", try await roundTrip(try await restore(file)))]
    }

    /// Kern des übernommenen Kontos (nicht gestartet).
    func core(_ t: Target) throws -> Messenger {
        try Messenger(identity: account, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: t.path, nodes: []))
    }
}
