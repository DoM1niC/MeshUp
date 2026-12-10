import Foundation

/// Manifest eines Kontoarchivs (AccountBackup.Manifest der App, JSON). [platform] gibt es nur bei iOS-Archiven – die App
/// überliest unbekannte Felder.
public struct BackupManifest: Codable, Sendable, Equatable {
    public var format: Int
    public var createdAt: Int64
    public var publicKey: String
    public var name: String
    public var filesDir: String
    public var media: Bool
    public var dbVersion: Int
    public var videos: Bool?
    public var bytes: Int64?
    public var appVersion: String?
    public var secondary: Bool?
    public var device: String?
    public var mode: String?
    public var platform: String?

    public var isIOS: Bool { platform == "ios" }
}

/// Was ein Konto ausmacht, als eine Datei (backup/AccountBackup.kt): ZIP im verschlüsselten Container ([BackupFormat]).
///
/// Gemeinsame Einträge: `manifest.json` (zuerst), `keys/identity.key` (32 Byte), `keys/pseudonyms.json`. Die Daten selbst
/// sind je Plattform verschieden – Android legt `datastore/…`, `db/meshup.db` (Room) und `files/<Ordner>/…` ab, iOS
/// `ios/meshup.sqlite`, `ios/mailbox.key` und `ios/files/…`. Die App überspringt die iOS-Einträge; ein iOS-Backup lässt sich
/// darum auf Android nicht wiederherstellen (dort fehlt `db/meshup.db`), nur der Kontoschlüssel ist lesbar
/// (AccountBackup.readAccountKey). iOS stellt beides wieder her: iOS-Archive vollständig, Android-Archive mit Kontakten,
/// Einzelchats, Texten, Fotos und Sprachnachrichten ([AndroidImport]).
public enum AccountBackup {
    public static let format = 2
    static let manifestEntry = "manifest.json"
    static let keyEntry = "keys/identity.key"
    static let pseudonymsEntry = "keys/pseudonyms.json"
    static let iosDatabaseEntry = "ios/meshup.sqlite"
    static let iosMailboxEntry = "ios/mailbox.key"
    static let iosFilesPrefix = "ios/files/"
    static let androidDatabaseEntry = "db/meshup.db"

    // ---------------------------------------------------------------- Schreiben

    /// Schreibt das Konto verschlüsselt für [recipient] nach [sink]. Liefert die Größe der Datei. Ohne Erfolg fehlt das letzte
    /// Stück – die Datei ist als unvollständig erkennbar.
    /// [includeVideos] = false: mit Medien, aber ohne empfangene Videos (Optionen „Videos“ der App) – sie gelten nach dem
    /// Wiederherstellen als nicht geladen und kommen per P2P wieder; eigene bleiben drin (sie sind die Quelle für andere).
    public static func write(messenger: Messenger, secrets: SecretStore, recipient: BackupRecipient, includeMedia: Bool, includeVideos: Bool = true,
                             sink: @escaping (Data) throws -> Void, progress: @escaping @Sendable (Double) -> Void = { _ in }) async throws -> Int64 {
        let identities = IdentityStore(secrets: secrets)
        // Zweitgerät (BackupKeys der App): ohne Kontoschlüssel – den hat nur das Hauptgerät –, im Manifest als „secondary“ mit
        // seinem Geräteschlüssel. Wiederherstellen lässt sich daraus kein Konto (siehe [stage]).
        let secondary = try identities.loadSecondary()
        let keys = secondary == nil ? try identities.load() : nil
        guard let account = secondary?.account ?? keys?.publicKey.hex else { throw BackupError(.incomplete, "Keine Identität") }
        let mailbox = try identities.mailboxSecret()
        let work = FileManager.default.temporaryDirectory.appendingPathComponent("backup-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: work, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: work) }
        let snapshot = work.appendingPathComponent("meshup.sqlite")
        let videos = includeMedia && includeVideos
        try await messenger.backupSnapshot(to: snapshot, includeMedia: includeMedia, includeVideos: videos)
        let filesDir = await messenger.mediaDirectoryURL
        let skipped = includeMedia && !videos ? await messenger.receivedVideoDirs() : []
        let mediaFiles = includeMedia ? listFiles(filesDir).filter { !skipped.contains(String($0.relative.prefix { $0 != "/" })) } : []
        let dbSize = fileSize(snapshot)
        let total = mediaFiles.reduce(dbSize) { $0 + $1.size }
        let manifest = BackupManifest(format: format, createdAt: Store.now(), publicKey: account, name: await messenger.profileName,
                                      filesDir: "", media: includeMedia, dbVersion: 0, videos: videos, bytes: total,
                                      appVersion: "ios-" + (Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0"),
                                      secondary: secondary != nil ? true : nil, device: secondary?.device.publicKey.hex, mode: nil, platform: "ios")
        let writer = try BackupWriter(recipient: recipient, sink: sink)
        let zip = ZipWriter { try writer.write($0) }
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
        let now = Store.now()
        try zip.add(manifestEntry, data: try encoder.encode(manifest), time: now)
        if let keys { try zip.add(keyEntry, data: keys.privateKey, time: now) }
        try zip.add(pseudonymsEntry, data: Data("[]".utf8), time: now)
        try zip.add(iosMailboxEntry, data: mailbox, time: now)
        var done: Int64 = 0
        try addFile(zip, iosDatabaseEntry, snapshot, compress: true) { done += $0; progress(Double(done) / Double(max(1, total))) }
        for f in mediaFiles {
            try Task.checkCancellation()
            try addFile(zip, iosFilesPrefix + f.relative, f.url, compress: !ZipWriter.isCompressed(f.relative)) {
                done += $0
                progress(min(0.99, Double(done) / Double(max(1, total))))
            }
        }
        try zip.finish()
        try writer.finish()
        progress(1)
        return writer.bytesWritten
    }

    private static func addFile(_ zip: ZipWriter, _ name: String, _ url: URL, compress: Bool, count: (Int64) -> Void) throws {
        guard let input = try? FileHandle(forReadingFrom: url) else { return }
        defer { try? input.close() }
        let time = (try? FileManager.default.attributesOfItem(atPath: url.path)[.modificationDate] as? Date).map { Int64($0.timeIntervalSince1970 * 1000) } ?? Store.now()
        try zip.add(name, time: time, compress: compress) { write in
            while let chunk = try input.read(upToCount: 256 * 1024), !chunk.isEmpty {
                try write(chunk)
                count(Int64(chunk.count))
            }
        }
    }

    static func listFiles(_ root: URL) -> [(relative: String, url: URL, size: Int64)] {
        guard let e = FileManager.default.enumerator(at: root, includingPropertiesForKeys: [.isRegularFileKey, .fileSizeKey]) else { return [] }
        var out: [(String, URL, Int64)] = []
        let base = root.standardizedFileURL.path + "/"
        for case let url as URL in e {
            let values = try? url.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey])
            guard values?.isRegularFile == true, !url.lastPathComponent.hasSuffix(".part") else { continue }
            let path = url.standardizedFileURL.path
            guard path.hasPrefix(base) else { continue }
            out.append((String(path.dropFirst(base.count)), url, Int64(values?.fileSize ?? 0)))
        }
        return out.sorted { $0.0 < $1.0 }
    }

    static func fileSize(_ url: URL) -> Int64 {
        (try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? Int64) ?? 0
    }

    // ---------------------------------------------------------------- Wiederherstellen

    public struct Restored: Sendable {
        public var manifest: BackupManifest
        /// Aus einem Android-Backup übernommen (sonst ein iOS-Backup).
        public var fromAndroid: Bool
        public var contacts = 0
        public var messages = 0
        public var skipped = 0
    }

    /// Stellt ein Konto in [databasePath] (Datenbank, daneben `files/`) und [secrets] wieder her – vor dem Öffnen des Messengers
    /// (Einrichtung). Vorhandene Daten werden ersetzt. [source] liefert die verschlüsselte Datei.
    public static func restore(source: @escaping (Int) throws -> Data, password: String, databasePath: String?, secrets: SecretStore,
                               progress: @escaping @Sendable (Int64) -> Void = { _ in }) throws -> Restored {
        let plain = try BackupFormat.open(source).decrypt(password: password)
        return try restore(plain: plain, databasePath: databasePath, secrets: secrets, progress: progress)
    }

    static func restore(plain: BackupPlaintext, databasePath: String?, secrets: SecretStore, progress: @escaping @Sendable (Int64) -> Void) throws -> Restored {
        let work = FileManager.default.temporaryDirectory.appendingPathComponent("restore-\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: work) }
        let result = try stage(plain: plain, into: work, progress: progress)
        try apply(staged: work, databasePath: databasePath, secrets: secrets)
        return result
    }

    /// Bereitstellen (stageImport der App): entschlüsselt und geprüft nach [dir] – `meshup.sqlite` (ein Android-Archiv schon
    /// übernommen), `files/`, `identity.key`. Ersetzt noch nichts; [apply] tauscht dann in einem Schritt. Der Konto-Umzug legt
    /// den Ordner so ab, dass er auch einen Neustart übersteht (Devices/Move/MoveIncoming.swift).
    static func stage(plain: BackupPlaintext, into dir: URL, progress: @escaping @Sendable (Int64) -> Void) throws -> Restored {
        let fm = FileManager.default
        try? fm.removeItem(at: dir)
        try fm.createDirectory(at: dir, withIntermediateDirectories: true)
        let zip = ZipReader { try plain.read($0) }
        let stagedFiles = dir.appendingPathComponent("files", isDirectory: true)
        let stagedDatabase = dir.appendingPathComponent("meshup.sqlite")
        var manifest: BackupManifest?
        var key: Data?
        var iosDatabase: URL?
        var android: AndroidImport?
        var read: Int64 = 0
        while let entry = try zip.next() {
            if entry.isDirectory { continue }
            let name = entry.name
            switch name {
            case manifestEntry:
                let m = try JSONDecoder().decode(BackupManifest.self, from: try zip.readAll(limit: 1 << 20))
                if m.format > format { throw BackupError(.newerVersion) }
                if m.secondary == true { throw BackupError(.incomplete, BackupError.secondaryBackup) }
                manifest = m
            case keyEntry:
                key = try zip.readAll(limit: 1024)
            case iosDatabaseEntry:
                try extract(zip, to: stagedDatabase) { read += $0; progress(read) }
                iosDatabase = stagedDatabase
            case androidDatabaseEntry:
                let url = dir.appendingPathComponent("android.db")
                try extract(zip, to: url) { read += $0; progress(read) }
                guard let m = manifest else { throw BackupError(.incomplete, "Manifest fehlt") }
                android = try AndroidImport(database: url, manifest: m)
            default:
                if name.hasPrefix(iosFilesPrefix) {
                    let relative = String(name.dropFirst(iosFilesPrefix.count))
                    try extract(zip, to: try safeTarget(stagedFiles, relative)) { read += $0; progress(read) }
                } else if name.hasPrefix("files/"), let a = android, a.wants(name) {
                    a.take(name, try zip.readAll(limit: 64 * 1024 * 1024))
                    read += 1
                    progress(read)
                }
                // Unbekannte Einträge (neuere Version, andere Plattform, ios/mailbox.key) überspringen.
            }
        }
        // Bis zum Ende lesen: erst das letzte Stück beweist, dass nichts fehlt.
        try plain.drain()
        guard let m = manifest else { throw BackupError(.incomplete, "Manifest fehlt") }
        guard let k = key else { throw BackupError(.incomplete, "Kontoschlüssel fehlt") }
        guard try KeyPair.fromPrivate(k).publicKey.hex == m.publicKey else { throw BackupError(.keyMismatch) }
        guard iosDatabase != nil || android != nil else { throw BackupError(.incomplete, "Datenbank fehlt") }

        var result = Restored(manifest: m, fromAndroid: iosDatabase == nil)
        if iosDatabase == nil, let android {
            // Android-Archiv: gleich in eine neue Datenbank im Bereitstellungsordner übernehmen.
            let store = try Store(path: stagedDatabase.path)
            let counts = android.importInto(store)
            result.contacts = counts.contacts
            result.messages = counts.messages
            result.skipped = counts.skipped
            store.setSetting("profile.name", m.name)
        }
        try? fm.removeItem(at: dir.appendingPathComponent("android.db"))
        try k.write(to: dir.appendingPathComponent("identity.key"), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        try JSONEncoder().encode(m).write(to: dir.appendingPathComponent(manifestEntry), options: .atomic)
        return result
    }

    /// Bereitgestelltes aus [dir] ([stage]) übernehmen: Datenbank, Dateien und Schlüssel in [databasePath] bzw. [secrets] ersetzen.
    /// Das Postfach-Geheimnis fällt weg (AccountBackup.applyPending der App): Dieses Gerät richtet ein neues Postfach ein, der Node
    /// zieht dabei das frühere desselben Kontoschlüssels hinein – mit dem alten Geheimnis gehörte die Kennung am Node womöglich
    /// einem anderen Schlüssel („taken“), und beim Umzug teilten sich altes und neues Handy dieselbe.
    static func apply(staged dir: URL, databasePath: String?, secrets: SecretStore) throws {
        let fm = FileManager.default
        let k = try Data(contentsOf: dir.appendingPathComponent("identity.key"))
        let stagedDatabase = dir.appendingPathComponent("meshup.sqlite")
        let stagedFiles = dir.appendingPathComponent("files", isDirectory: true)
        if let databasePath {
            for suffix in ["", "-wal", "-shm"] { try? fm.removeItem(atPath: databasePath + suffix) }
            let filesDir = Messenger.mediaDirectory(databasePath)
            try? fm.removeItem(at: filesDir)
            try fm.createDirectory(at: URL(fileURLWithPath: databasePath).deletingLastPathComponent(), withIntermediateDirectories: true)
            for suffix in ["", "-wal", "-shm"] where fm.fileExists(atPath: stagedDatabase.path + suffix) {
                try fm.moveItem(atPath: stagedDatabase.path + suffix, toPath: databasePath + suffix)
            }
            if fm.fileExists(atPath: stagedFiles.path) {
                try fm.createDirectory(at: filesDir.deletingLastPathComponent(), withIntermediateDirectories: true)
                try fm.moveItem(at: stagedFiles, to: filesDir)
            }
            if let store = try? Store(path: databasePath) {
                // Danach stellt dieses Gerät die eigene Geräteliste neu aus (Übernahme, DeviceListRules.takeoverVersion) – ein
                // früheres Hauptgerät erkennt daran, dass es ersetzt ist –, und automatische Backups bekommen eine eigene Kennung.
                store.setSetting("devices.takeover", "1")
                store.setSetting("backup.restored", "1")
            }
        }
        try secrets.write(IdentityStore.identityName, k)
        try secrets.delete(IdentityStore.mailboxSecretName)
    }

    private static func extract(_ zip: ZipReader, to url: URL, count: (Int64) -> Void) throws {
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        FileManager.default.createFile(atPath: url.path, contents: nil)
        let out = try FileHandle(forWritingTo: url)
        defer { try? out.close() }
        try zip.read { part in
            try out.write(contentsOf: part)
            count(Int64(part.count))
        }
    }

    /// Ziel im Bereitstellungsordner – nie außerhalb (Zip-Slip).
    static func safeTarget(_ root: URL, _ relative: String) throws -> URL {
        let parts = relative.split(separator: "/", omittingEmptySubsequences: false)
        guard !relative.hasPrefix("/"), !relative.contains("\\"), !parts.contains(where: { $0.isEmpty || $0 == "." || $0 == ".." }) else {
            throw BackupError(.corrupt, "Ungültiger Eintrag: \(relative)")
        }
        return root.appendingPathComponent(relative)
    }

    /// Nur Manifest und Kontoschlüssel – sie stehen ganz vorn (zum Prüfen vor dem Ersetzen).
    public static func readManifest(source: @escaping (Int) throws -> Data, password: String) throws -> BackupManifest {
        let plain = try BackupFormat.open(source).decrypt(password: password)
        let zip = ZipReader { try plain.read($0) }
        while let entry = try zip.next() {
            if entry.name == manifestEntry { return try JSONDecoder().decode(BackupManifest.self, from: try zip.readAll(limit: 1 << 20)) }
        }
        throw BackupError(.incomplete, "Manifest fehlt")
    }
}

extension Messenger {
    var mediaDirectoryURL: URL { files.dir }

    /// Schnappschuss der Datenbank (VACUUM INTO): ohne Einstellungen nur dieses Geräts, ohne Medien auf Wunsch.
    func backupSnapshot(to url: URL, includeMedia: Bool, includeVideos: Bool = true) throws {
        try? FileManager.default.removeItem(at: url)
        try store.db.execute("VACUUM INTO ?", [.text(url.path)])
        let copy = try Store(path: url.path)
        for key in Messenger.deviceOnlySettings.union(Messenger.backupExcludedSettings) { copy.setSetting(key, nil) }
        if !includeMedia {
            try copy.db.execute("DELETE FROM media")
            try copy.db.execute("DELETE FROM attachments WHERE kind IN ('audio', 'once')")
            try copy.db.execute("UPDATE files SET have = NULL, have_count = 0, complete = 0, wanted = 0 WHERE own = 0")
            try copy.db.execute("VACUUM")
        } else if !includeVideos {
            try copy.db.execute("UPDATE files SET have = NULL, have_count = 0, complete = 0, wanted = 0 WHERE own = 0 AND mime LIKE 'video/%'")
        }
    }

    /// Ordner (= Datei-ID) empfangener Videos unter files/ – ohne sie, wenn das Backup keine Videos mitnimmt.
    func receivedVideoDirs() -> Set<String> {
        Set(((try? store.db.query("SELECT file_id FROM files WHERE own = 0 AND mime LIKE 'video/%'")) ?? []).compactMap { $0.text("file_id") })
    }

    /// Nicht ins Backup: Push-Anmeldung dieses Geräts.
    static let backupExcludedSettings: Set<String> = ["apns.token", "push.endpoint", "privacy.lastActive"]
}
