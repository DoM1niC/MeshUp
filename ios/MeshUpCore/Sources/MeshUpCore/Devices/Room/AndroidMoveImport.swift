import Foundation

/// Kontodatei der Android-App – ein Backup oder die Umzugsdatei beim direkten Umzug, beide schreibt backup.AccountBackup.export –
/// auf dieses iPhone. Derselbe Weg wie die Kopplungsdatei der App ([AndroidPairSource], Devices/Pairing/AndroidPairImport.swift),
/// nur mit allem, was beim Koppeln auf dem Hauptgerät bliebe (AndroidMessages.swift, AndroidNetworks.swift,
/// AndroidAccountExtras.swift; je Tabelle: RoomCoverage.swift).
///
/// Zwei Schritte: [unpack] entschlüsselt nichts selbst, sondern legt den schon geprüften Strom ab (mit AccountBackup.open: Manifest
/// zuerst, bis zum Ende gelesen, Schlüssel passt); [build] übernimmt die Room-Datenbank in eine neue iOS-Datenbank. Ersetzt wird
/// dabei nichts – kann die neue Datenbank nicht alles aufnehmen, scheitert [build], und das bisherige Konto bleibt.
enum AndroidMoveImport {
    /// Ausgepacktes der App während des Vorbereitens (danach weg).
    static let androidDirectory = "android"
    /// Geplante Beiträge älterer Versionen der App (eine Datei statt der Tabelle feed_scheduled).
    static let legacyFeedScheduled = "files/feed-scheduled"

    /// Test: so viele Seiten darf die neue Datenbank höchstens haben (voller Speicher).
    nonisolated(unsafe) static var maxPagesForTests: Int?

    /// Ausgepacktes Archiv: Datenbank und Dateien liegen unter [androidDirectory], Schlüssel und Einstellungen nur im Speicher.
    struct Unpacked: Sendable {
        var manifest: BackupManifest
        var key: Data
        var preferences = [String: DataStorePreferences.Value]()
        /// Eigene Pseudonyme: öffentlicher Schlüssel (Hex) → privater.
        var pseudonyms = [String: Data]()
    }

    /// Einträge nach dem Manifest [m] auspacken; Pfade nur unterhalb von [dir], Unbekanntes bleibt liegen.
    static func unpack(_ zip: ZipReader, manifest m: BackupManifest, into dir: URL, counter: AccountBackup.ProgressCounter) throws -> Unpacked {
        let android = dir.appendingPathComponent(androidDirectory, isDirectory: true)
        var key: Data?
        var out = Unpacked(manifest: m, key: Data())
        var database = false
        while let entry = try zip.next() {
            if entry.isDirectory { continue }
            let name = entry.name
            switch name {
            case AccountBackup.keyEntry:
                key = try zip.readAll(limit: 1024)
            case RoomArchive.dataStoreEntry:
                out.preferences = (try? DataStorePreferences.decode(try zip.readAll(limit: 4 << 20))) ?? [:]
            case pseudonymEntry:
                out.pseudonyms = pseudonyms(try zip.readAll(limit: 1 << 20))
            case AccountBackup.androidDatabaseEntry, AccountBackup.androidDatabaseEntry + "-wal":
                try AccountBackup.extract(zip, to: android.appendingPathComponent("meshup.db" + (name.hasSuffix("-wal") ? "-wal" : "")), counter: counter)
                database = database || name == AccountBackup.androidDatabaseEntry
            default:
                // Ein Pfad, der nicht unter den Ordner gehört, kommt nie aus der App: Dann stimmt mit der ganzen Datei etwas nicht.
                let target = try AccountBackup.safeTarget(android, name)
                if RoomArchive.moveAllowed(name) || name == legacyFeedScheduled { try AccountBackup.extract(zip, to: target, counter: counter) }
            }
        }
        guard let k = key else { throw BackupError(.incomplete, "Kontoschlüssel fehlt") }
        guard database else { throw BackupError(.incomplete, "Datenbank fehlt") }
        out.key = k
        return out
    }

    /// Ausgepacktes in [dir] in eine neue Datenbank `meshup.sqlite` (daneben `files/` und AccountBackup.sideFolders) übernehmen; danach
    /// ist das Ausgepackte weg. [moved] = Umzug: Das alte Handy setzt sich gleich zurück; nach einem Backup kann es weiterlaufen.
    static func build(_ u: Unpacked, in dir: URL, moved: Bool, now: Int64, progress: @escaping AccountBackup.OnProgress = { _ in }) async throws -> AndroidPairCounts {
        let android = dir.appendingPathComponent(androidDirectory, isDirectory: true)
        defer { try? FileManager.default.removeItem(at: android) }
        let source = try AndroidPairSource(database: android.appendingPathComponent("meshup.db"), files: android.appendingPathComponent("files", isDirectory: true),
                                           filesDir: u.manifest.filesDir)
        guard source.isRoom else { throw BackupError(.corrupt, "Keine Datenbank der App") }
        // Kern als Hauptgerät des Kontos über der neuen Datenbank (nicht gestartet): dieselben Wege wie beim Abgleich.
        var config = MessengerConfiguration(databasePath: dir.appendingPathComponent("meshup.sqlite").path, nodes: [])
        config.lanBonjour = false
        let core = try Messenger(identity: try KeyPair.fromPrivate(u.key), mailboxSecret: Crypto.randomBytes(32), configuration: config)
        let db = core.store.db
        if let max = maxPagesForTests { _ = try db.query("PRAGMA max_page_count = \(max)") }
        // Noch gehört die Datenbank niemandem: ohne Warten auf den Speicher schreiben, erst am Ende einmal sichern.
        try db.execute("PRAGMA synchronous = OFF")
        let counts = try await core.importAndroidAccount(source, u, to: dir, moved: moved, now: now) { progress(.init(step: .importing, fraction: $0)) }
        // Viele Wege des Kerns verschlucken Fehler (`try?`): Hier zeigt sich, ob etwas fehlt – dann gilt die ganze Übernahme nicht.
        if let fault = db.fault { throw fault }
        if let fault = source.db.fault, fault.isEnvironment { throw fault.isFull ? fault : BackupError(.corrupt, fault.description) }
        try db.execute("PRAGMA synchronous = FULL")
        try db.execute("PRAGMA wal_checkpoint(TRUNCATE)")
        return counts
    }

    /// Eine P2P-Datei der App (files/<ID>.bin: Block i versiegelt an Stelle i·(Blockgröße+16)) nach [target] entschlüsseln; jeder
    /// Block muss seine Prüfsumme treffen (ohne Prüfsummen – Medien der Netze – genügt der Schlüssel). false = nicht vollständig
    /// bzw. nicht passend, dann bleibt nichts liegen; wirft, wenn sich [target] nicht schreiben lässt.
    static func openFile(sealed: URL, to target: URL, fileId: Data, key: Data, size: Int64, chunkSize: Int, hashes: Data) throws -> Bool {
        let fm = FileManager.default
        guard chunkSize > 0, size > 0 else { return false }
        let count = FileCrypto.chunkCount(size: size, chunkSize: chunkSize)
        guard count > 0, hashes.isEmpty || hashes.count == count * 32,
              AccountBackup.fileSize(sealed) == size + Int64(count * FileCrypto.tagSize),
              let input = try? FileHandle(forReadingFrom: sealed) else { return false }
        defer { try? input.close() }
        do {
            try fm.createDirectory(at: target.deletingLastPathComponent(), withIntermediateDirectories: true)
            guard fm.createFile(atPath: target.path, contents: nil) else { throw CocoaError(.fileWriteUnknown) }
            let out = try FileHandle(forWritingTo: target)
            defer { try? out.close() }
            for i in 0..<count {
                let good = try autoreleasepool { () throws -> Bool in
                    try Task.checkCancellation()
                    let length = FileCrypto.plainLength(index: i, size: size, chunkSize: chunkSize) + FileCrypto.tagSize
                    guard let block = try? input.read(upToCount: length), block.count == length,
                          hashes.isEmpty || Data(Crypto.sha256(block)) == hashes.subdata(in: i * 32..<(i + 1) * 32),
                          let plain = try? FileCrypto.open(key: key, fileId: fileId, index: i, sealed: block) else { return false }
                    try out.write(contentsOf: plain)
                    return true
                }
                guard good else {
                    try? fm.removeItem(at: target)
                    return false
                }
            }
            return true
        } catch {
            try? fm.removeItem(at: target)
            throw error
        }
    }
}

extension AndroidPairSource.AccountSettings {
    /// Aus dem DataStore der App (SettingsRepository.Keys) – was fehlt, bleibt nil (die Vorgabe gilt).
    init(preferences p: [String: DataStorePreferences.Value]) {
        typealias Key = RoomAccount.Key
        func string(_ k: String) -> String? { if case .string(let s) = p[k] { return s } else { return nil } }
        func bool(_ k: String) -> Bool? { if case .bool(let b) = p[k] { return b } else { return nil } }
        func int(_ k: String) -> Int? { if case .int(let i) = p[k] { return Int(i) } else { return nil } }
        func strings(_ k: String) -> [String]? { if case .strings(let s) = p[k] { return s } else { return nil } }
        self.init()
        name = string(Key.name)
        about = string(Key.about)
        avatarPath = string(Key.avatarPath)
        bannerPath = string(Key.bannerPath)
        if case .long(let v) = p[Key.version] { profileVersion = v }
        readReceipts = bool(Key.readReceipts)
        typingIndicators = bool(Key.typing)
        profilePhotoVisibility = int(Key.photo)
        aboutVisibility = int(Key.aboutVisibility)
        lastSeenVisibility = int(Key.lastSeen)
        onlineVisibility = int(Key.online)
        groupsAddPolicy = int(Key.groups)
        silenceUnknownCallers = bool(Key.silenceUnknown)
        if case .long(let v) = p[Key.defaultTimer] { defaultDisappearingMs = v }
        linkPreviews = bool(Key.linkPreviews)
        mapPreviews = bool(Key.mapPreviews)
        storyPrivacy = int(Key.storyPrivacy)
        storyExcept = strings(Key.storyExcept)
        storyOnly = strings(Key.storyOnly)
        storyAllowSave = bool(Key.storyAllowSave)
        storyMuted = strings(Key.storyMuted)
        chatFilterPositions = strings(Key.chatFilterPositions).map { ChatFilterOrder.decodePositions(Set($0)) }
        chatFiltersHidden = strings(Key.chatFiltersHidden)
    }
}

extension Messenger {
    /// Backup und Umzug: das ganze Konto aus [source] in diesen (nicht gestarteten) Kern über der neuen Datenbank. Der Teil, den auch
    /// eine Kopplung übernimmt, steht in AndroidPairImport.swift. [dir] = Ordner der neuen Datenbank; [now] = eigene Uhr – was bis dahin
    /// abgelaufen ist, kommt nicht mit.
    func importAndroidAccount(_ source: AndroidPairSource, _ u: AndroidMoveImport.Unpacked, to dir: URL, moved: Bool, now: Int64,
                              progress: @escaping @Sendable (Double) -> Void) async throws -> AndroidPairCounts {
        var counts = AndroidPairCounts()
        var settings = AndroidPairSource.AccountSettings(preferences: u.preferences)
        if (settings.name ?? "").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { settings.name = u.manifest.name }
        importAndroidDeviceLists(source)
        counts.contacts = importAndroidContacts(source)
        importAndroidProfile(source, settings)
        try importAndroidPseudonyms(source, keys: u.pseudonyms)
        var chats = importAndroidChats(source, scope: .account, counts: &counts)
        importAndroidCommunities(source)
        importAndroidNetworks(source, chats: &chats, counts: &counts)
        try importAndroidEmoji(source, to: dir)
        importAndroidCalls(source, scope: .account)
        progress(0.05)
        let restored = try await restoreAndroidMessages(source, chats: chats, now: now) { progress(0.05 + 0.7 * $0) }
        counts.messages = restored.messages
        counts.skipped = restored.skipped
        // In der Anrufliste neu ist nur, was auch im Chat noch ungelesen steht.
        try store.db.execute("UPDATE calls SET seen = 1 WHERE NOT EXISTS (SELECT 1 FROM messages m WHERE m.id = 'call-' || calls.id AND m.read = 0)")
        importAndroidPins(source, chats: chats, now: now)
        importAndroidUnreadMarks(source, chats: chats)
        counts.stickers = importAndroidStickers(source)
        importAndroidChatLists(source, chats: chats)
        counts.posts = await importAndroidFeed(source, now: now)
        importAndroidFeedState(source)
        counts.stories = await importAndroidStories(source, now: now)
        progress(0.8)
        try importAndroidFiles(source) { progress(0.8 + 0.2 * $0) }
        try importAndroidScheduled(source, chats: chats, to: dir, moved: moved, now: now)
        try importAndroidFeedScheduled(source, to: dir, moved: moved, now: now)
        try importAndroidWallpapers(source, u.preferences, chats: chats, to: dir)
        importAndroidSos(source, now: now)
        importAndroidSosSettings(u.preferences)
        try importAndroidDelivery(source, chats: chats, now: now)
        importAndroidClocks(source)
        return counts
    }

    /// „Als ungelesen markiert“: der Chat zählt Ungelesenes, ohne dass eine Nachricht ungelesen ist.
    private func importAndroidUnreadMarks(_ source: AndroidPairSource, chats: [String: AndroidChat]) {
        for r in source.rows("SELECT id FROM conversations c WHERE unreadCount != 0 AND NOT EXISTS (SELECT 1 FROM messages m WHERE m.conversationId = c.id AND m.read = 0 AND m.outgoing = 0)") {
            if let id = r.text("id"), let chat = chats[id]?.id { store.updateChatFlags(chat) { $0.unreadMark = true } }
        }
    }

    /// Fertige P2P-Dateien (files/files/<ID>.bin): Das alte Gerät liefert sie nach einem Umzug nicht mehr. Was fehlt oder nicht
    /// passt, gilt als nicht geladen und kommt vom Absender. Eine nach der anderen; das Versiegelte verschwindet gleich, damit nicht
    /// alles doppelt liegt.
    private func importAndroidFiles(_ source: AndroidPairSource, progress: (Double) -> Void) throws {
        let rows = source.rows("SELECT fileId, path, own, size FROM files WHERE complete = 1 AND path IS NOT NULL")
        let total = rows.reduce(Int64(0)) { $0 + max(0, $1.int("size")) }
        var done: Int64 = 0
        for r in rows {
            try Task.checkCancellation()
            defer {
                done += max(0, r.int("size"))
                progress(Double(done) / Double(max(1, total)))
            }
            guard let id = r.text("fileId"), let fid = Data(hex: id), let f = store.file(id), !f.complete, let path = r.text("path"),
                  path.hasPrefix(source.filesDir + "/"),
                  let sealed = try? AccountBackup.safeTarget(source.files, String(path.dropFirst(source.filesDir.count + 1))) else { continue }
            let opened = try AndroidMoveImport.openFile(sealed: sealed, to: files.plainURL(fileId: id, name: f.name), fileId: fid, key: f.key, size: f.size,
                                                        chunkSize: f.chunkSize, hashes: f.hashes)
            try? FileManager.default.removeItem(at: sealed)
            guard opened else { continue }
            store.updateFileHave(id, have: Data(ChunkBits.full(f.chunkCount).bytes), count: f.chunkCount, complete: true)
            if r.bool("own") { try store.db.execute("UPDATE files SET own = 1 WHERE file_id = ?", [.text(id)]) }
        }
    }
}
