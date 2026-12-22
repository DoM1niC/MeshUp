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
/// (AccountBackup.readAccountKey). iOS stellt beides wieder her: iOS-Archive vollständig, Android-Archive über denselben Weg wie
/// den Umzug von einem Android-Handy (Devices/Room/AndroidMoveImport.swift, dort steht auch, was nicht mitkommt).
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
        var mediaFiles = [(name: String, url: URL, size: Int64)]()
        if includeMedia {
            mediaFiles = listFiles(filesDir).filter { !skipped.contains(String($0.relative.prefix { $0 != "/" })) }
                .map { (iosFilesPrefix + $0.relative, $0.url, $0.size) }
            // Neben der Datenbank: Bilder eigener Emoji, Medien geplanter Nachrichten und Beiträge.
            for folder in sideFolders {
                guard let root = await messenger.sideFolder(folder) else { continue }
                mediaFiles += listFiles(root).map { ("ios/\(folder)/" + $0.relative, $0.url, $0.size) }
            }
        }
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
            try addFile(zip, f.name, f.url, compress: !ZipWriter.isCompressed(f.name)) {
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
        /// Nachrichten eines Android-Backups, die sich nicht übernehmen ließen (unbekannte Art, kaputte Zeile).
        public var skipped = 0
    }

    /// Fortschritt beim Wiederherstellen; [fraction] fehlt, wenn die Größe unbekannt ist (ältere Backups).
    public struct RestoreProgress: Sendable, Equatable {
        public enum Step: Sendable { case reading, importing }
        public var step: Step
        public var fraction: Double?
    }

    public typealias OnProgress = @Sendable (RestoreProgress) -> Void

    /// Ein entschlüsseltes, bis zum Ende gelesenes und geprüftes Backup in einem eigenen Ordner – ersetzt ist noch nichts. Danach
    /// [prepare], dann [apply]; ohne sie [discard].
    public final class Opened: @unchecked Sendable {
        public let manifest: BackupManifest
        let directory: URL
        /// Ausgepacktes Android-Archiv, noch nicht übernommen; nil = iOS-Archiv.
        var android: AndroidMoveImport.Unpacked?
        var prepared = false

        init(manifest: BackupManifest, directory: URL, android: AndroidMoveImport.Unpacked?) {
            self.manifest = manifest
            self.directory = directory
            self.android = android
        }

        /// Ausgepacktes wegräumen (darin liegt der Kontoschlüssel).
        public func discard() {
            android = nil
            try? FileManager.default.removeItem(at: directory)
        }
    }

    /// Stellt ein Konto in [databasePath] (Datenbank, daneben `files/`) und [secrets] wieder her – vor dem Öffnen des Messengers
    /// (Einrichtung). Vorhandene Daten werden ersetzt. [source] liefert die verschlüsselte Datei. Alle Schritte auf einmal; die
    /// Oberfläche geht sie einzeln ([open], [prepare], [apply]), damit das bisherige Konto bis zum Tausch weiterläuft.
    public static func restore(source: @escaping (Int) throws -> Data, password: String, databasePath: String?, secrets: SecretStore,
                               progress: @escaping OnProgress = { _ in }) async throws -> Restored {
        let opened = try open(source: source, password: password, progress: progress)
        defer { opened.discard() }
        let result = try await prepare(opened, progress: progress)
        try apply(opened, databasePath: databasePath, secrets: secrets)
        return result
    }

    /// Name der Arbeitsordner fürs Wiederherstellen (im temporären Ordner).
    private static let workPrefix = "restore-"

    /// Reste abgebrochener Wiederherstellungen (App beendet) wegräumen – darin liegen Kontoschlüssel und Nachrichten.
    static func sweepWork() {
        let fm = FileManager.default
        for name in (try? fm.contentsOfDirectory(atPath: fm.temporaryDirectory.path)) ?? [] where name.hasPrefix(workPrefix) {
            try? fm.removeItem(at: fm.temporaryDirectory.appendingPathComponent(name))
        }
    }

    /// Erster Schritt: [source] entschlüsseln, prüfen und auspacken – bis zum Ende, vorher gilt nichts davon. Läuft am Stück (auch
    /// im Dateikoordinator) und bricht mit der Task ab.
    public static func open(source: @escaping (Int) throws -> Data, password: String, progress: @escaping OnProgress = { _ in }) throws -> Opened {
        let plain = try BackupFormat.open(source).decrypt(password: password)
        let work = FileManager.default.temporaryDirectory.appendingPathComponent(workPrefix + UUID().uuidString, isDirectory: true)
        return try open(plain: plain, into: work, progress: progress)
    }

    /// Wie oben mit schon geöffnetem Container [plain] nach [dir]. Bei Fehler bleibt nichts liegen.
    static func open(plain: BackupPlaintext, into dir: URL, progress: @escaping OnProgress = { _ in }) throws -> Opened {
        let fm = FileManager.default
        try? fm.removeItem(at: dir)
        do {
            try fm.createDirectory(at: dir, withIntermediateDirectories: true)
            let zip = ZipReader { try plain.read($0) }
            // Das Manifest steht vorn (alle Seiten schreiben es zuerst) – es entscheidet, ob und wie es weitergeht.
            guard let first = try zip.next(), first.name == manifestEntry else { throw BackupError(.incomplete, "Manifest fehlt") }
            let m = try readManifest(zip)
            let counter = ProgressCounter(total: m.bytes ?? 0, progress: progress)
            // Ausgepackt liegt alles noch einmal da: lieber gleich absagen als nach einer Viertelstunde.
            if let free = MoveOutgoing.freeSpace(dir), free < min(max(0, m.bytes ?? 0), Int64.max / 2) + spaceReserve { throw BackupError(.noSpace) }
            var android: AndroidMoveImport.Unpacked?
            let key: Data
            if m.isIOS {
                key = try unpackIOS(zip, into: dir, counter: counter)
            } else {
                let unpacked = try AndroidMoveImport.unpack(zip, manifest: m, into: dir, counter: counter)
                key = unpacked.key
                android = unpacked
            }
            // Bis zum Ende lesen: erst das letzte Stück beweist, dass nichts fehlt.
            try plain.drain()
            guard try KeyPair.fromPrivate(key).publicKey.hex == m.publicKey else { throw BackupError(.keyMismatch) }
            try key.write(to: dir.appendingPathComponent("identity.key"), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            try JSONEncoder().encode(m).write(to: dir.appendingPathComponent(manifestEntry), options: .atomic)
            return Opened(manifest: m, directory: dir, android: android)
        } catch {
            try? fm.removeItem(at: dir)
            throw storageError(error)
        }
    }

    static let spaceReserve: Int64 = 64 * 1024 * 1024

    /// Manifest lesen und prüfen (AccountBackup.checkManifest der App): zu neu, Zweitgerät, neuere Datenbank.
    private static func readManifest(_ zip: ZipReader) throws -> BackupManifest {
        let body = try zip.readAll(limit: 1 << 20)
        guard let m = try? JSONDecoder().decode(BackupManifest.self, from: body) else { throw BackupError(.corrupt, "Manifest unlesbar") }
        if m.format > format { throw BackupError(.newerVersion) }
        if m.secondary == true { throw BackupError(.incomplete, BackupError.secondaryBackup) }
        // Kopplungsdatei (ohne Kontoschlüssel): kein Backup.
        if m.mode == PairingArchive.mode { throw BackupError(.incomplete, "Kopplungsdatei") }
        if !m.isIOS && m.dbVersion > AndroidPairSource.maxDbVersion { throw BackupError(.newerDatabase) }
        return m
    }

    /// iOS-Archiv nach [dir]: `meshup.sqlite`, `files/`, dazu die Ordner neben der Datenbank ([sideFolders]). Liefert den Kontoschlüssel.
    private static func unpackIOS(_ zip: ZipReader, into dir: URL, counter: ProgressCounter) throws -> Data {
        let stagedDatabase = dir.appendingPathComponent("meshup.sqlite")
        var key: Data?
        var database = false
        while let entry = try zip.next() {
            if entry.isDirectory { continue }
            let name = entry.name
            switch name {
            case keyEntry:
                key = try zip.readAll(limit: 1024)
            case iosDatabaseEntry:
                try extract(zip, to: stagedDatabase, counter: counter)
                database = true
            default:
                if let folder = (["files"] + sideFolders).first(where: { name.hasPrefix("ios/\($0)/") }) {
                    let root = dir.appendingPathComponent(folder, isDirectory: true)
                    try extract(zip, to: try safeTarget(root, String(name.dropFirst("ios/\(folder)/".count))), counter: counter)
                }
                // Unbekannte Einträge (neuere Version, andere Plattform, ios/mailbox.key) überspringen.
            }
        }
        guard let k = key else { throw BackupError(.incomplete, "Kontoschlüssel fehlt") }
        guard database else { throw BackupError(.incomplete, "Datenbank fehlt") }
        return k
    }

    /// Zweiter Schritt: ein Android-Archiv in eine neue iOS-Datenbank übernehmen (ein iOS-Archiv: nur öffnen – Migrationen laufen
    /// hier, nicht erst nach dem Tausch). Ersetzt noch nichts; lässt sich etwas nicht schreiben, scheitert schon dieser Schritt.
    /// [moved] = Umzug statt Backup (das alte Handy setzt sich zurück); [now] = eigene Uhr (Abgelaufenes kommt nicht mit).
    public static func prepare(_ opened: Opened, moved: Bool = false, now: Int64 = Store.now(), progress: @escaping OnProgress = { _ in }) async throws -> Restored {
        do {
            var result = Restored(manifest: opened.manifest, fromAndroid: opened.android != nil)
            let database = opened.directory.appendingPathComponent("meshup.sqlite").path
            if let android = opened.android {
                let counts = try await AndroidMoveImport.build(android, in: opened.directory, moved: moved, now: now, progress: progress)
                result.contacts = counts.contacts
                result.messages = counts.messages
                result.skipped = counts.skipped
                opened.android = nil
            } else {
                let store = try Store(path: database)
                if !moved { try holdOverdue(store, now: now) }
            }
            opened.prepared = true
            return result
        } catch {
            throw storageError(error)
        }
    }

    /// Geplantes, das beim Wiederherstellen schon überfällig ist, hat das frühere Handy längst gesendet (oder tut es noch): Es geht
    /// nicht von selbst noch einmal hinaus, sondern bleibt in der Liste stehen.
    private static func holdOverdue(_ store: Store, now: Int64) throws {
        try store.db.execute("UPDATE scheduled SET sch_held = 1 WHERE send_at <= ?", [.int(now)])
        try store.db.execute("UPDATE fd_scheduled SET attempts = ? WHERE send_at <= ?", [.int(Int64(FeedSchedule.maxAttempts)), .int(now)])
    }

    /// Dritter Schritt: tauschen ([apply] unten). Scheitert er, steht das bisherige Konto wieder da.
    public static func apply(_ opened: Opened, databasePath: String?, secrets: SecretStore) throws {
        guard opened.prepared else { throw BackupError(.incomplete, "Nicht vorbereitet") }
        do {
            try apply(staged: opened.directory, databasePath: databasePath, secrets: secrets)
        } catch {
            throw storageError(error)
        }
    }

    /// Bereitstellen (stageImport der App): entschlüsselt, geprüft und – bei einem Android-Archiv – übernommen nach [dir]:
    /// `meshup.sqlite`, `files/`, `identity.key`. Ersetzt noch nichts; [apply] tauscht dann in einem Schritt. Nur für den Umzug: Er legt
    /// den Ordner so ab, dass er auch einen Neustart übersteht (Devices/Move/MoveIncoming.swift).
    static func stage(plain: BackupPlaintext, into dir: URL, now: Int64 = Store.now(), progress: @escaping OnProgress = { _ in }) async throws -> Restored {
        let opened = try open(plain: plain, into: dir, progress: progress)
        do {
            return try await prepare(opened, moved: true, now: now, progress: progress)
        } catch {
            opened.discard()
            throw error
        }
    }

    /// Voller Speicher heißt überall so, egal wer es merkt (Datei, SQLite).
    static func storageError(_ error: Error) -> Error {
        if let e = error as? SQLiteDatabase.SQLiteError {
            if e.isFull { return BackupError(.noSpace) }
            if e.isDamaged { return BackupError(.corrupt, e.description) }
        }
        var next: NSError? = error as NSError
        while let e = next {
            if (e.domain == NSCocoaErrorDomain && e.code == NSFileWriteOutOfSpaceError) || (e.domain == NSPOSIXErrorDomain && e.code == Int(ENOSPC)) {
                return BackupError(.noSpace)
            }
            next = e.userInfo[NSUnderlyingErrorKey] as? NSError
        }
        return error
    }

    /// Ordner neben der Datenbank, die zum Konto gehören: Bilder eigener Emoji der Netze, Medien geplanter Nachrichten und
    /// Beiträge.
    static let sideFolders = ["emoji", "scheduled", "feed-scheduled"]
    /// Bisheriges Konto während des Tauschs.
    private static let replacedName = "replaced"

    /// Bereitgestelltes aus [dir] ([stage]) übernehmen: Datenbank, Dateien und Schlüssel in [databasePath] bzw. [secrets] ersetzen –
    /// ganz oder gar nicht: Das bisherige Konto liegt so lange daneben und kommt bei einem Fehler zurück.
    /// Das Postfach-Geheimnis fällt weg (AccountBackup.applyPending der App): Dieses Gerät richtet ein neues Postfach ein, der Node
    /// zieht dabei das frühere desselben Kontoschlüssels hinein – mit dem alten Geheimnis gehörte die Kennung am Node womöglich
    /// einem anderen Schlüssel („taken“), und beim Umzug teilten sich altes und neues Handy dieselbe.
    static func apply(staged dir: URL, databasePath: String?, secrets: SecretStore) throws {
        let fm = FileManager.default
        let k = try Data(contentsOf: dir.appendingPathComponent("identity.key"))
        guard let databasePath else {
            try secrets.write(IdentityStore.identityName, k)
            try secrets.delete(IdentityStore.mailboxSecretName)
            return
        }
        let stagedDatabase = dir.appendingPathComponent("meshup.sqlite")
        try markTakeover(stagedDatabase)
        let base = URL(fileURLWithPath: databasePath).deletingLastPathComponent()
        let name = (databasePath as NSString).lastPathComponent
        try fm.createDirectory(at: base, withIntermediateDirectories: true)
        let aside = base.appendingPathComponent(replacedName, isDirectory: true)
        try? fm.removeItem(at: aside)
        try fm.createDirectory(at: aside, withIntermediateDirectories: true)
        var undo: [(from: URL, to: URL)] = []
        func move(_ from: URL, _ to: URL) throws {
            guard fm.fileExists(atPath: from.path) else { return }
            try fm.moveItem(at: from, to: to)
            undo.append((from, to))
        }
        do {
            let folders = ["files"] + sideFolders + [WallpaperHandover.directory]
            let files = Messenger.mediaDirectory(databasePath)
            for suffix in ["", "-wal", "-shm"] { try move(base.appendingPathComponent(name + suffix), aside.appendingPathComponent(name + suffix)) }
            for f in folders { try move(f == "files" ? files : base.appendingPathComponent(f), aside.appendingPathComponent(f)) }
            for suffix in ["", "-wal", "-shm"] { try move(URL(fileURLWithPath: stagedDatabase.path + suffix), base.appendingPathComponent(name + suffix)) }
            for f in folders { try move(dir.appendingPathComponent(f), f == "files" ? files : base.appendingPathComponent(f)) }
            try secrets.write(IdentityStore.identityName, k)
        } catch {
            for m in undo.reversed() { try? fm.moveItem(at: m.to, to: m.from) }
            try? fm.removeItem(at: aside)
            throw error
        }
        try secrets.delete(IdentityStore.mailboxSecretName)
        try? fm.removeItem(at: aside)
    }

    /// Vor dem Tausch in der vorbereiteten Datenbank: Danach stellt dieses Gerät die eigene Geräteliste neu aus (Übernahme,
    /// DeviceListRules.takeoverVersion) – ein früheres Hauptgerät erkennt daran, dass es ersetzt ist –, und automatische Backups
    /// bekommen eine eigene Kennung.
    private static func markTakeover(_ database: URL) throws {
        let store = try Store(path: database.path)
        for key in ["devices.takeover", "backup.restored"] {
            try store.db.execute("INSERT OR REPLACE INTO settings(key, value) VALUES(?, '1')", [.text(key)])
        }
        _ = try store.db.query("PRAGMA wal_checkpoint(TRUNCATE)")
    }

    /// Zählt Ausgepacktes und meldet höchstens jedes Prozent.
    final class ProgressCounter {
        private let total: Int64
        private let progress: OnProgress
        private var done: Int64 = 0
        private var shown: Int64 = -1

        init(total: Int64, progress: @escaping OnProgress) {
            self.total = total
            self.progress = progress
        }

        func add(_ n: Int) {
            done += Int64(n)
            guard total > 0 else {
                if shown < 0 { shown = 0; progress(.init(step: .reading, fraction: nil)) }
                return
            }
            let percent = min(100, done * 100 / total)
            guard percent > shown else { return }
            shown = percent
            progress(.init(step: .reading, fraction: Double(percent) / 100))
        }
    }

    static func extract(_ zip: ZipReader, to url: URL, counter: ProgressCounter) throws {
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        guard FileManager.default.createFile(atPath: url.path, contents: nil) else { throw CocoaError(.fileWriteUnknown) }
        let out = try FileHandle(forWritingTo: url)
        defer { try? out.close() }
        try zip.read { part in
            try Task.checkCancellation()
            try out.write(contentsOf: part)
            counter.add(part.count)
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

    /// Nur das Manifest – es steht ganz vorn (zum Prüfen und Anzeigen vor dem Ersetzen).
    public static func readManifest(source: @escaping (Int) throws -> Data, password: String) throws -> BackupManifest {
        let plain = try BackupFormat.open(source).decrypt(password: password)
        let zip = ZipReader { try plain.read($0) }
        guard let entry = try zip.next(), entry.name == manifestEntry else { throw BackupError(.incomplete, "Manifest fehlt") }
        guard let m = try? JSONDecoder().decode(BackupManifest.self, from: try zip.readAll(limit: 1 << 20)) else { throw BackupError(.corrupt, "Manifest unlesbar") }
        return m
    }
}

extension Messenger {
    var mediaDirectoryURL: URL { files.dir }

    /// Ordner [name] neben der Datenbank (AccountBackup.sideFolders); nil ohne Datenbankdatei.
    func sideFolder(_ name: String) -> URL? {
        configuration.databasePath.map { URL(fileURLWithPath: $0).deletingLastPathComponent().appendingPathComponent(name, isDirectory: true) }
    }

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
