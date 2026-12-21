import Foundation

/// Umzugsdatei eines Android-Handys (backup.AccountBackup.export der App) beim Konto-Umzug auf dieses iPhone: statt der knappen
/// Übernahme ([AndroidImport]: Kontakte und Einzelchats mit Texten, Fotos, Sprachnachrichten) über denselben Weg wie die
/// Kopplungsdatei der App ([AndroidPairSource], [Messenger.importAndroidPair]) – mit Gruppen, Broadcast-Listen, Anrufliste,
/// Stickern, Chatlisten, Feed, Gerätelisten, Profil und Konto-Einstellungen (aus dem DataStore der App). Dazu, was beim Koppeln
/// auf dem Hauptgerät bliebe, beim Umzug aber mitgehört: Entwürfe, Sterne, geplante Nachrichten und fertige P2P-Dateien
/// (files/files/<ID>.bin – das alte Handy liefert sie danach nicht mehr).
///
/// Was bleibt: anonyme Gruppen samt Pseudonymen, Netz-Chats, Communitys selbst, Status, SOS, Hintergründe, geplante
/// Feed-Beiträge und Einstellungen nur der App (Design, Benachrichtigungen …).
enum AndroidMoveImport {
    /// Ausgepacktes der App während des Vorbereitens (danach weg).
    static let androidDirectory = "android"

    /// Ist die Datei [file] (verschlüsselt an [devicePrivate]) eine Umzugsdatei der App? Liest nur das Manifest (es steht vorn).
    static func isAndroid(file: URL, devicePrivate: Data) -> Bool {
        guard let handle = try? FileHandle(forReadingFrom: file) else { return false }
        defer { try? handle.close() }
        guard let plain = try? BackupFormat.open({ n in try handle.read(upToCount: n) ?? Data() }).decrypt(privateKey: devicePrivate) else { return false }
        let zip = ZipReader { try plain.read($0) }
        guard let entry = try? zip.next(), entry.name == AccountBackup.manifestEntry, let body = try? zip.readAll(limit: 1 << 20),
              let m = try? JSONDecoder().decode(BackupManifest.self, from: body) else { return false }
        return !m.isIOS
    }

    /// Bereitstellen wie [AccountBackup.stage]: entschlüsselt und geprüft nach [dir] – `meshup.sqlite` (schon übernommen),
    /// `files/`, `identity.key`, `manifest.json`. [now] = eigene Uhr (Abgelaufenes kommt nicht mit).
    static func stage(plain: BackupPlaintext, into dir: URL, now: Int64 = Store.now()) async throws -> AccountBackup.Restored {
        let fm = FileManager.default
        try? fm.removeItem(at: dir)
        try fm.createDirectory(at: dir, withIntermediateDirectories: true)
        let android = dir.appendingPathComponent(androidDirectory, isDirectory: true)
        defer { try? fm.removeItem(at: android) }
        let zip = ZipReader { try plain.read($0) }
        var manifest: BackupManifest?
        var key: Data?
        var preferences = [String: DataStorePreferences.Value]()
        var database = false
        while let entry = try zip.next() {
            if entry.isDirectory { continue }
            let name = entry.name
            switch name {
            case AccountBackup.manifestEntry:
                let m = try JSONDecoder().decode(BackupManifest.self, from: try zip.readAll(limit: 1 << 20))
                if m.format > AccountBackup.format { throw BackupError(.newerVersion) }
                if m.secondary == true { throw BackupError(.incomplete, BackupError.secondaryBackup) }
                guard !m.isIOS else { throw BackupError(.corrupt, "Keine Umzugsdatei der App") }
                // Room-Datenbank einer neueren App: wie AccountBackup.checkManifest der App ablehnen.
                if m.dbVersion > AndroidPairSource.maxDbVersion { throw BackupError(.newerDatabase) }
                manifest = m
            case AccountBackup.keyEntry:
                key = try zip.readAll(limit: 1024)
            case RoomArchive.dataStoreEntry:
                preferences = (try? DataStorePreferences.decode(try zip.readAll(limit: 4 << 20))) ?? [:]
            case AccountBackup.androidDatabaseEntry, AccountBackup.androidDatabaseEntry + "-wal":
                try extract(zip, to: android.appendingPathComponent("meshup.db" + (name.hasSuffix("-wal") ? "-wal" : "")))
                database = database || name == AccountBackup.androidDatabaseEntry
            default:
                // Schlüssel der Pseudonyme bleiben ungelesen (anonyme Gruppen kommen nicht mit); Unbekanntes überspringen.
                if RoomArchive.moveAllowed(name) { try extract(zip, to: try AccountBackup.safeTarget(android, name)) }
            }
        }
        // Bis zum Ende lesen: erst das letzte Stück beweist, dass nichts fehlt.
        try plain.drain()
        guard let m = manifest else { throw BackupError(.incomplete, "Manifest fehlt") }
        guard let k = key else { throw BackupError(.incomplete, "Kontoschlüssel fehlt") }
        let keys = try KeyPair.fromPrivate(k)
        guard keys.publicKey.hex == m.publicKey else { throw BackupError(.keyMismatch) }
        guard database else { throw BackupError(.incomplete, "Datenbank fehlt") }

        let source = try AndroidPairSource(database: android.appendingPathComponent("meshup.db"), files: android.appendingPathComponent("files", isDirectory: true),
                                           filesDir: m.filesDir)
        guard source.isRoom else { throw BackupError(.corrupt, "Keine Datenbank der App") }
        var settings = AndroidPairSource.AccountSettings(preferences: preferences)
        if (settings.name ?? "").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { settings.name = m.name }
        // Kern als Hauptgerät des Kontos über der neuen Datenbank (nicht gestartet): dieselben Wege wie beim Abgleich.
        var config = MessengerConfiguration(databasePath: dir.appendingPathComponent("meshup.sqlite").path, nodes: [])
        config.lanBonjour = false
        let core = try Messenger(identity: keys, mailboxSecret: Crypto.randomBytes(32), configuration: config)
        let counts = await core.importAndroidPair(source, pending: AndroidPairSource.Pending(account: settings, filesDir: m.filesDir), now: now)
        await core.importAndroidMoveExtras(source)
        var result = AccountBackup.Restored(manifest: m, fromAndroid: true)
        result.contacts = counts.contacts
        result.messages = counts.messages
        try k.write(to: dir.appendingPathComponent("identity.key"), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        try JSONEncoder().encode(m).write(to: dir.appendingPathComponent(AccountBackup.manifestEntry), options: .atomic)
        return result
    }

    private static func extract(_ zip: ZipReader, to url: URL) throws {
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        FileManager.default.createFile(atPath: url.path, contents: nil)
        let out = try FileHandle(forWritingTo: url)
        defer { try? out.close() }
        try zip.read { try out.write(contentsOf: $0) }
    }

    /// Eine P2P-Datei der App (files/<ID>.bin: Block i versiegelt an Stelle i·(Blockgröße+16)) nach [target] entschlüsseln; jeder
    /// Block muss seine Prüfsumme treffen. false = nicht vollständig bzw. nicht passend (dann bleibt nichts liegen).
    static func openFile(sealed: URL, to target: URL, fileId: Data, key: Data, size: Int64, chunkSize: Int, hashes: Data) -> Bool {
        let fm = FileManager.default
        let count = FileCrypto.chunkCount(size: size, chunkSize: chunkSize)
        guard chunkSize > 0, count > 0, hashes.count == count * 32,
              AccountBackup.fileSize(sealed) == size + Int64(count * FileCrypto.tagSize),
              let input = try? FileHandle(forReadingFrom: sealed) else { return false }
        defer { try? input.close() }
        do {
            try fm.createDirectory(at: target.deletingLastPathComponent(), withIntermediateDirectories: true)
            fm.createFile(atPath: target.path, contents: nil)
            let out = try FileHandle(forWritingTo: target)
            defer { try? out.close() }
            for i in 0..<count {
                try autoreleasepool {
                    let length = FileCrypto.plainLength(index: i, size: size, chunkSize: chunkSize) + FileCrypto.tagSize
                    guard let block = try input.read(upToCount: length), block.count == length,
                          Data(Crypto.sha256(block)) == hashes.subdata(in: i * 32..<(i + 1) * 32) else { throw CocoaError(.fileReadCorruptFile) }
                    try out.write(contentsOf: try FileCrypto.open(key: key, fileId: fileId, index: i, sealed: block))
                }
            }
            return true
        } catch {
            try? fm.removeItem(at: target)
            return false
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
        mapPreviews = bool(Key.mapPreviews)
        storyPrivacy = int(Key.storyPrivacy)
        storyExcept = strings(Key.storyExcept)
        storyOnly = strings(Key.storyOnly)
        storyAllowSave = bool(Key.storyAllowSave)
        storyMuted = strings(Key.storyMuted)
    }
}

extension Messenger {
    /// Was beim Umzug zusätzlich zur Kopplungs-Übernahme mitkommt: Entwürfe, Sterne, geplante Nachrichten, fertige P2P-Dateien.
    /// Nachzuladen gibt es nichts – das alte Handy ist danach weg (Vorschauen bleiben, was sie sind).
    func importAndroidMoveExtras(_ source: AndroidPairSource) {
        var chats = [String: String]()
        for r in source.rows("SELECT id, type FROM conversations WHERE selfKey IS NULL AND type IN (0, 1, 2)") {
            guard let id = r.text("id") else { continue }
            let chat = r.int("type") == 2 ? BroadcastRules.idPrefix + id : id
            if r.int("type") == 2 ? store.broadcastList(chat) != nil : (isGroupChat(chat) || store.contact(chat) != nil) { chats[id] = chat }
        }
        for r in source.rows("SELECT id, draft FROM conversations WHERE draft IS NOT NULL AND draft != ''") {
            guard let id = r.text("id"), let chat = chats[id], let draft = r.text("draft") else { continue }
            store.updateChatSettings(chat) { $0.draft = String(draft.prefix(Messenger.maxText)) }
        }
        for r in source.rows("SELECT id, conversationId FROM messages WHERE starredAt > 0") {
            guard let id = r.text("id"), let c = r.text("conversationId"), let chat = chats[c], store.message(id, chat: chat) != nil else { continue }
            store.setStarred(chat: chat, id: id, true)
        }
        for r in source.rows("SELECT id, conversationId, text, sendAt FROM scheduled_messages") {
            guard let id = r.text("id"), let c = r.text("conversationId"), let chat = chats[c], let text = r.text("text"), !text.isEmpty else { continue }
            store.schedule(ScheduledMessage(id: id, chat: chat, text: String(text.prefix(Messenger.maxText)), sendAt: r.int("sendAt")))
        }
        for r in source.rows("SELECT fileId, path, own FROM files WHERE complete = 1 AND path IS NOT NULL") {
            guard let id = r.text("fileId"), let fid = Data(hex: id), let f = store.file(id), !f.complete, let path = r.text("path"),
                  path.hasPrefix(source.filesDir + "/"),
                  let sealed = try? AccountBackup.safeTarget(source.files, String(path.dropFirst(source.filesDir.count + 1))) else { continue }
            guard AndroidMoveImport.openFile(sealed: sealed, to: files.plainURL(fileId: id, name: f.name), fileId: fid, key: f.key, size: f.size,
                                             chunkSize: f.chunkSize, hashes: f.hashes) else { continue }
            store.updateFileHave(id, have: Data(ChunkBits.full(f.chunkCount).bytes), count: f.chunkCount, complete: true)
            if r.bool("own") { try? store.db.execute("UPDATE files SET own = 1 WHERE file_id = ?", [.text(id)]) }
        }
        try? store.db.execute("DELETE FROM pair_missing")
        try? store.db.execute("PRAGMA wal_checkpoint(TRUNCATE)")
    }
}
