import Foundation

/// Dateien für ein Android-Handy aus diesem iPhone – genau, was die App selbst schreibt, darum liest sie sie wie ihre eigenen:
///
/// - Kopplungsdatei für ein Android-Zweitgerät (devices.PairingArchive.export der App): `manifest.json` (Modus „pair“),
///   `account/settings.json` (PendingSettings), `db/meshup.db` (Room, bereinigt wie CLEANUP), `files/…` (Bilder, Medien nach
///   [PairContent], Zustände des Feeds). Verschlüsselt an den Geräteschlüssel des neuen Geräts, ohne Kontoschlüssel.
/// - Umzugsdatei für ein Android-Handy (backup.AccountBackup.export der App, gelesen von stageImport): `manifest.json`,
///   `keys/identity.key`, `keys/pseudonyms.json`, `datastore/settings.preferences_pb` (Profil, Konto-Einstellungen),
///   `db/meshup.db`, `files/…`. Verschlüsselt an den Geräteschlüssel des neuen Handys.
///
/// Die Pfade in der Datenbank beginnen mit [RoomExport.filesDir]; das Manifest nennt ihn, das Zielgerät schreibt sie auf seinen
/// App-Ordner um (AccountBackup.prepareDatabase der App). Room-Version [RoomSchema.version]: Eine neuere App migriert beim
/// Öffnen, eine ältere lehnt ab (NEWER_DATABASE).
enum RoomArchive {
    static let settingsEntry = PairingArchive.androidSettingsEntry
    static let databaseEntry = AccountBackup.androidDatabaseEntry
    static let dataStoreEntry = "datastore/settings.preferences_pb"
    /// Ordner unter files/ im Umzug (PROFILE_DIRS + MEDIA_DIRS der App) und die Zustände des Feeds (STATE_FILES).
    static let moveDirs: Set<String> = ["avatars", "banners", "wallpaper", "cards", "stickers", "emoji", "media", "voice", "files", "scheduled"]

    /// account/settings.json (PendingSettings der App; kotlinx lässt Vorgabewerte weg).
    static func pendingJSON(account: RoomAccount, filesDir: String, names: [String: String], snapshotAt: Int64) -> String {
        var f: [(String, RoomExport.JSONValue)] = [("account", .raw(account.json)), ("filesDir", .string(filesDir))]
        if !names.isEmpty { f.append(("names", .raw(RoomExport.json(names.sorted { $0.key < $1.key }.map { ($0.key, .string($0.value)) })))) }
        if snapshotAt != 0 { f.append(("snapshotAt", .int(Int(snapshotAt)))) }
        return RoomExport.json(f)
    }

    /// Manifest wie AccountBackup.Manifest der App (ohne „platform“ – das liest nur iOS).
    static func manifest(account: String, name: String, media: Bool, videos: Bool, bytes: Int64, appVersion: String, mode: String?) -> BackupManifest {
        BackupManifest(format: AccountBackup.format, createdAt: Store.now(), publicKey: account, name: name, filesDir: RoomExport.filesDir, media: media,
                       dbVersion: RoomSchema.version, videos: videos, bytes: bytes, appVersion: appVersion, secondary: nil, device: nil, mode: mode,
                       platform: nil)
    }

    // ---------------------------------------------------------------- Koppeln

    /// Kopplungsdatei für das Android-Gerät mit Geräteschlüssel [device] nach [target]; Größe der Datei. [names] = Namen der
    /// eigenen Geräte, [snapshotAt] = Zeitpunkt des Schnappschusses. Bei Fehler bleibt nichts liegen.
    static func writePair(messenger: Messenger, device: Data, target: URL, names: [String: String], content: PairContent, snapshotAt: Int64,
                          appVersion: String) async throws -> Int64 {
        let fm = FileManager.default
        let work = fm.temporaryDirectory.appendingPathComponent("room-pair-\(UUID().uuidString)", isDirectory: true)
        defer { try? fm.removeItem(at: work) }
        do {
            let result = try await RoomExport.export(messenger, into: work, options: RoomExportOptions(purpose: .pair(content)))
            let manifest = manifest(account: messenger.myKey, name: result.account.name, media: content == .full, videos: false, bytes: result.bytes,
                                    appVersion: appVersion, mode: PairingArchive.mode)
            let pending = pendingJSON(account: result.account, filesDir: RoomExport.filesDir, names: names, snapshotAt: snapshotAt)
            try fm.createDirectory(at: target.deletingLastPathComponent(), withIntermediateDirectories: true)
            fm.createFile(atPath: target.path, contents: nil)
            let out = try FileHandle(forWritingTo: target)
            defer { try? out.close() }
            _ = try write(result, recipient: BackupFormat.recipientForKey(device), sink: { try out.write(contentsOf: $0) },
                          head: [(AccountBackup.manifestEntry, try encode(manifest)), (settingsEntry, Data(pending.utf8))],
                          allowed: PairingArchive.androidAllowed)
            try out.synchronize()
            return AccountBackup.fileSize(target)
        } catch {
            try? fm.removeItem(at: target)
            throw error
        }
    }

    // ---------------------------------------------------------------- Umziehen

    /// Umzugsdatei für ein Android-Handy an [recipient] nach [sink]; Größe. [media] = Fotos, Sprachnachrichten, Dateien;
    /// [videos] = auch empfangene Videos (eigene gehen mit Medien immer mit – sie sind die Quelle für andere). [app] = was nur die
    /// Oberfläche kennt.
    static func writeMove(messenger: Messenger, secrets: SecretStore, recipient: BackupRecipient, media: Bool, videos: Bool, appVersion: String,
                          app: MoveAppContent = MoveAppContent(), now: Int64 = Store.now(),
                          sink: @escaping (Data) throws -> Void, progress: @escaping @Sendable (Double) -> Void = { _ in }) async throws -> Int64 {
        // Nur ein Hauptgerät zieht um: Ohne Kontoschlüssel nimmt die App die Datei nicht (pair_backup_secondary).
        guard let keys = try IdentityStore(secrets: secrets).load(), keys.publicKey.hex == messenger.myKey else {
            throw BackupError(.incomplete, "Kein Kontoschlüssel")
        }
        let fm = FileManager.default
        let work = fm.temporaryDirectory.appendingPathComponent("room-move-\(UUID().uuidString)", isDirectory: true)
        defer { try? fm.removeItem(at: work) }
        let result = try await RoomExport.export(messenger, into: work, options: RoomExportOptions(purpose: .move(media: media, videos: videos), now: now, app: app))
        progress(0.2)
        let manifest = manifest(account: messenger.myKey, name: result.account.name, media: media, videos: media && videos, bytes: result.bytes,
                                appVersion: appVersion, mode: nil)
        let head: [(String, Data)] = [
            (AccountBackup.manifestEntry, try encode(manifest)),
            (AccountBackup.keyEntry, keys.privateKey),
            (AccountBackup.pseudonymsEntry, Data(("[" + result.pseudonyms.map {
                RoomExport.json([("key", .string($0.key)), ("privateKey", .string($0.privateKey.hex))])
            }.joined(separator: ",") + "]").utf8)),
            (dataStoreEntry, DataStorePreferences.encode(result.account.preferences + result.preferences)),
        ]
        return try write(result, recipient: recipient, sink: sink, head: head, allowed: moveAllowed) { progress(0.2 + 0.8 * $0) }
    }

    /// Darf [name] in die Umzugsdatei (stageImport der App übernimmt nur das)?
    static func moveAllowed(_ name: String) -> Bool {
        let parts = name.split(separator: "/", omittingEmptySubsequences: false).map(String.init)
        guard parts.first == "files", !name.contains("\\"), !parts.contains(where: { $0.isEmpty || $0 == "." || $0 == ".." }) else { return false }
        if parts.count == 2 { return PairingArchive.androidStateFiles.contains(parts[1]) }
        return parts.count >= 3 && moveDirs.contains(parts[1])
    }

    // ---------------------------------------------------------------- Archiv

    private static func encode(_ manifest: BackupManifest) throws -> Data {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
        return try encoder.encode(manifest)
    }

    /// ZIP im verschlüsselten Container wie die App: erst [head], dann die Datenbank (gepackt), dann die Dateien (ungepackt –
    /// Bilder und Medien sind es schon). Was [allowed] nicht zulässt, ist ein Fehler des Exports.
    private static func write(_ result: RoomExportResult, recipient: BackupRecipient, sink: @escaping (Data) throws -> Void, head: [(String, Data)],
                              allowed: (String) -> Bool, progress: (Double) -> Void = { _ in }) throws -> Int64 {
        let writer = try BackupWriter(recipient: recipient, sink: sink)
        let zip = ZipWriter { try writer.write($0) }
        let now = Store.now()
        for (name, data) in head { try zip.add(name, data: data, time: now) }
        var done: Int64 = 0
        let total = max(1, result.bytes)
        func add(_ name: String, _ url: URL, compress: Bool) throws {
            let input = try FileHandle(forReadingFrom: url)
            defer { try? input.close() }
            try zip.add(name, time: now, compress: compress) { write in
                while let chunk = try input.read(upToCount: 256 * 1024), !chunk.isEmpty {
                    try Task.checkCancellation()
                    try write(chunk)
                    done += Int64(chunk.count)
                }
            }
            progress(min(0.99, Double(done) / Double(total)))
        }
        try add(databaseEntry, result.database, compress: true)
        for relative in result.files {
            let name = "files/" + relative
            guard allowed(name) else { throw BackupError(.corrupt, "\(name) gehört nicht in die Datei") }
            try add(name, result.filesRoot.appendingPathComponent(relative), compress: false)
        }
        try zip.finish()
        try writer.finish()
        progress(1)
        return writer.bytesWritten
    }
}
