import Foundation
import ImageIO
import OSLog
import UniformTypeIdentifiers

/// Kopplungsdatei (PairingArchive der App, Mehrgeräte Phase 2) für ein iOS-Gerät: Was das Hauptgerät dem neuen mitgibt – Profil
/// und Konto-Einstellungen, Kontakte, Gruppen, Verlauf und Feed. Dieselbe Technik wie Backups ([AccountBackup], Container 2),
/// aber an den Geräteschlüssel des neuen Geräts verschlüsselt ([BackupFormat.recipientForKey]) und **ohne Kontoschlüssel und
/// Pseudonyme**: Den privaten Kontoschlüssel hat nur das Hauptgerät; anonyme Gruppen bleiben auf dem Gerät, das beigetreten ist.
///
/// ZIP-Einträge:
/// ```
/// manifest.json        BackupManifest, mode = „pair“, platform = „ios“, publicKey = Konto, device = Geräteschlüssel
/// ios/pair.json        [Pending]: Namen der eigenen Geräte, Zeitpunkt des Schnappschusses
/// ios/meshup.sqlite    Schnappschuss der Datenbank, bereinigt ([cleanup])
/// ```
/// Fotos stehen unter iOS in der Datenbank (Tabelle media): Mit [PairContent.previews] werden sie im Schnappschuss verkleinert
/// (längste Seite 480 px, JPEG 70 – wie die Vorschaubilder der App) und Sprachnachrichten fallen weg; mit [PairContent.full]
/// bleiben beide wie sie sind. Videos und andere Dateien kommen nie mit: Das neue Gerät zeigt sie wie jede noch nicht geladene
/// P2P-Datei (Manifest und Schlüssel stehen im Schnappschuss) und lädt sie bei Bedarf von einem Gerät, das sie hat.
///
/// Am neuen Gerät: [stage] entschlüsselt und prüft in den Bereitstellungsordner, nach der neuen Liste ([PairIncoming]) kommen
/// Geräteschlüssel und Liste dazu, dann die Marke „ready“. Der nächste Start ([apply]) tauscht die Datenbank und richtet das
/// Gerät als Zweitgerät ein. Die Kopplungsdatei eines Android-Hauptgeräts (Room-Datenbank, `account/settings.json`, `files/…`)
/// übernimmt [stage] dabei gleich in eine neue iOS-Datenbank ([AndroidPairSource]). Koppelt ein iPhone als Hauptgerät ein
/// Android-Gerät, bekommt es statt dieser Datei die der App ([RoomArchive.writePair]) – die App liest keine iOS-Datenbank.
enum PairingArchive {
    static let mode = "pair"
    private static let log = Logger(subsystem: "eu.threedns.meshup.ios", category: "Pairing")
    static let pendingEntry = "ios/pair.json"
    static let previewSide = 480
    static let previewQuality = 0.7
    /// Geschätzte Größe eines Vorschaubilds (PREVIEW_ESTIMATE der App).
    static let previewEstimate: Int64 = 40 * 1024

    /// Was zum Konto gehört, aber hier nicht aus der Datenbank kommt (PendingSettings der App).
    struct Pending: Codable, Equatable {
        /// Geräteschlüssel → Name (am Hauptgerät vergeben bzw. beim Koppeln gemeldet).
        var names: [String: String]
        /// Zeitpunkt des Schnappschusses (OFFER.at, Uhr des Hauptgeräts): Was danach geschah, kommt nach.
        var snapshotAt: Int64
    }

    /// Bereinigen des Schnappschusses (CLEANUP der App, auf das iOS-Schema übertragen): anonyme Gruppen (Pseudonyme) samt
    /// Verlauf, Umschläge und Grabsteine, Geplantes, SOS, Status, Abgleich-Zustand dieses Geräts (own_pending, own_relays),
    /// Entwürfe und Sterne, „Einmal ansehen“; Verwaistes. Dateien gelten als nicht geladen und nicht eigen – das neue Gerät
    /// holt sie per P2P. Die logischen Uhren (own_clocks) kommen mit: Das neue Gerät hat genau diesen Stand.
    static let cleanup: [String] = [
        "DELETE FROM messages WHERE chat IN (SELECT id FROM groups WHERE pseudonym_self IS NOT NULL)",
        "DELETE FROM group_members WHERE group_id IN (SELECT id FROM groups WHERE pseudonym_self IS NOT NULL)",
        "DELETE FROM group_bans WHERE group_id IN (SELECT id FROM groups WHERE pseudonym_self IS NOT NULL)",
        "DELETE FROM groups WHERE pseudonym_self IS NOT NULL",
        "DELETE FROM group_pseudonyms",
        "DELETE FROM group_held",
        "DELETE FROM envelopes",
        "DELETE FROM tombstones",
        "DELETE FROM scheduled",
        // Geplante Feed-Beiträge bleiben wie geplante Nachrichten auf dem Gerät, das sie postet – sonst gingen sie doppelt raus.
        "DELETE FROM fd_scheduled",
        "DELETE FROM sos",
        "DELETE FROM story_views",
        "DELETE FROM stories",
        "DELETE FROM own_pending",
        "DELETE FROM own_relays",
        "DELETE FROM starred",
        "UPDATE chats SET draft = ''",
        // „Einmal ansehen“ ließe sich sonst auf jedem Gerät einmal öffnen.
        "DELETE FROM attachments WHERE kind = 'once'",
        "DELETE FROM media WHERE NOT EXISTS (SELECT 1 FROM messages m WHERE m.chat = media.chat AND m.id = media.id)",
        "DELETE FROM attachments WHERE NOT EXISTS (SELECT 1 FROM messages m WHERE m.chat = attachments.chat AND m.id = attachments.id)",
        "DELETE FROM receipts WHERE NOT EXISTS (SELECT 1 FROM messages m WHERE m.chat = receipts.chat AND m.id = receipts.message_id)",
        "DELETE FROM group_receipts WHERE NOT EXISTS (SELECT 1 FROM messages m WHERE m.chat = group_receipts.chat AND m.id = group_receipts.message_id)",
        "UPDATE files SET have = NULL, have_count = 0, complete = 0, wanted = 0, own = 0",
    ]

    /// Einstellungen nur dieses Geräts – sie kommen nicht mit (dazu die eines Backups, [Messenger.backupSnapshot]).
    static let deviceSettings: [String] = [
        "devices.kind", "devices.gap", "devices.customNames", "devices.removed", "devices.replaced", "devices.takeover",
        "devices.account", "devices.names", "devices.pairedSince", "feed.draft", MoveIncoming.noticeSetting, Store.mobileAutoKey,
    ]

    // ---------------------------------------------------------------- Hauptgerät: bauen

    /// Baut die Kopplungsdatei für Gerät [device] mit [content] nach [target]; liefert die Größe. Bei Fehler bleibt nichts liegen.
    static func write(messenger: Messenger, device: Data, target: URL, names: [String: String], content: PairContent,
                      snapshotAt: Int64, appVersion: String) async throws -> Int64 {
        let fm = FileManager.default
        let work = fm.temporaryDirectory.appendingPathComponent("pair-export-\(UUID().uuidString)", isDirectory: true)
        try fm.createDirectory(at: work, withIntermediateDirectories: true)
        defer { try? fm.removeItem(at: work) }
        do {
            let snapshot = work.appendingPathComponent("meshup.sqlite")
            try await messenger.backupSnapshot(to: snapshot, includeMedia: true)
            try clean(snapshot, content: content)
            let size = AccountBackup.fileSize(snapshot)
            let manifest = BackupManifest(format: AccountBackup.format, createdAt: snapshotAt, publicKey: messenger.myKey,
                                          name: await messenger.profileName, filesDir: "", media: content == .full, dbVersion: 0,
                                          videos: false, bytes: size, appVersion: appVersion, secondary: nil, device: device.hex,
                                          mode: mode, platform: "ios")
            try fm.createDirectory(at: target.deletingLastPathComponent(), withIntermediateDirectories: true)
            fm.createFile(atPath: target.path, contents: nil)
            let out = try FileHandle(forWritingTo: target)
            defer { try? out.close() }
            let writer = try BackupWriter(recipient: BackupFormat.recipientForKey(device)) { try out.write(contentsOf: $0) }
            let zip = ZipWriter { try writer.write($0) }
            let encoder = JSONEncoder()
            encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
            let now = Store.now()
            try zip.add(AccountBackup.manifestEntry, data: try encoder.encode(manifest), time: now)
            try zip.add(pendingEntry, data: try encoder.encode(Pending(names: names, snapshotAt: snapshotAt)), time: now)
            guard let input = try? FileHandle(forReadingFrom: snapshot) else { throw BackupError(.incomplete, "Schnappschuss fehlt") }
            defer { try? input.close() }
            try zip.add(AccountBackup.iosDatabaseEntry, time: now, compress: true) { write in
                while let chunk = try input.read(upToCount: 256 * 1024), !chunk.isEmpty {
                    try Task.checkCancellation()
                    try write(chunk)
                }
            }
            try zip.finish()
            try writer.finish()
            try out.synchronize()
            return AccountBackup.fileSize(target)
        } catch {
            try? fm.removeItem(at: target)
            throw error
        }
    }

    /// Schnappschuss [url] bereinigen ([cleanup], Einstellungen nur dieses Geräts) und Fotos bzw. Sprachnachrichten nach [content].
    static func clean(_ url: URL, content: PairContent) throws {
        let copy = try Store(path: url.path)
        for statement in cleanup {
            // Jede für sich: Scheitert eine, hält sie den Rest nicht auf.
            try? copy.db.execute(statement)
        }
        for key in deviceSettings { copy.setSetting(key, nil) }
        try? copy.db.execute("DELETE FROM settings WHERE key LIKE 'backup.%'")
        if content == .previews {
            // Das neue Gerät merkt sich, was es nur als Vorschau bzw. ohne Ton hat – „Fotos in voller Größe laden“ holt es nach.
            let now = Store.now()
            let voices = (try? copy.db.query("SELECT chat, id FROM attachments WHERE kind = 'audio'")) ?? []
            for row in voices {
                guard let chat = row.text("chat"), let id = row.text("id") else { continue }
                copy.notePairMissing(chat: chat, id: id, kind: GapRules.Kind.voice, at: now)
            }
            try? copy.db.execute("DELETE FROM attachments WHERE kind = 'audio'")
            let rows = (try? copy.db.query("SELECT chat, id FROM media")) ?? []
            for row in rows {
                guard let chat = row.text("chat"), let id = row.text("id"), let data = copy.image(chat: chat, id: id) else { continue }
                if let small = preview(data), small.count < data.count {
                    try? copy.db.execute("UPDATE media SET data = ? WHERE chat = ? AND id = ?", [.blob(small), .text(chat), .text(id)])
                    copy.notePairMissing(chat: chat, id: id, kind: GapRules.Kind.image, at: now)
                }
            }
        }
        try copy.db.execute("VACUUM")
    }

    /// Vorschaubild (längste Seite [previewSide] px, JPEG [previewQuality]) – mit ImageIO, ohne UIKit.
    static func preview(_ data: Data) -> Data? {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil) else { return nil }
        let options: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceThumbnailMaxPixelSize: previewSide,
                                        kCGImageSourceCreateThumbnailWithTransform: true]
        guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { return nil }
        let out = NSMutableData()
        guard let dest = CGImageDestinationCreateWithData(out, UTType.jpeg.identifier as CFString, 1, nil) else { return nil }
        CGImageDestinationAddImage(dest, image, [kCGImageDestinationLossyCompressionQuality: previewQuality] as CFDictionary)
        guard CGImageDestinationFinalize(dest) else { return nil }
        return out as Data
    }

    /// Ungefähre Größe der Kopplungsdatei (PairingArchive.estimate der App): Datenbank ohne Fotos und Sprachnachrichten, dazu je
    /// Foto ein Vorschaubild bzw. alles in voller Größe.
    static func estimate(_ store: Store, databasePath: String?) -> PairSizes {
        func long(_ sql: String) -> Int64 { (try? store.db.query(sql))?.first?.int("n") ?? 0 }
        let db = ["", "-wal"].reduce(Int64(0)) { sum, suffix in sum + (databasePath.map { AccountBackup.fileSize(URL(fileURLWithPath: $0 + suffix)) } ?? 0) }
        let photos = long("SELECT COALESCE(SUM(LENGTH(data)), 0) AS n FROM media")
        let photoCount = long("SELECT COUNT(*) AS n FROM media")
        let voice = long("SELECT COALESCE(SUM(LENGTH(data)), 0) AS n FROM attachments WHERE kind = 'audio'")
        let bare = max(0, db - photos - voice)
        return PairSizes(previews: bare + photoCount * previewEstimate, full: bare + photos + voice)
    }

    // ---------------------------------------------------------------- neues Gerät: vorbereiten und übernehmen

    /// Empfangene Datei [file] mit dem Geräteschlüssel öffnen und nach [dir] vorbereiten (noch ohne Freigabe): `meshup.sqlite`,
    /// `pair.json`, `manifest.json`. [account] = Konto aus der Kopplung – die Datei muss dazu passen. nil = gut, sonst Grund.
    /// Die Datei eines Android-Hauptgeräts (Room, [AndroidPairSource]) wird dabei gleich in eine neue Datenbank übernommen.
    static func stage(file: URL, device: KeyPair, account: String, into dir: URL, now: Int64 = Store.now()) async -> Int? {
        let fm = FileManager.default
        try? fm.removeItem(at: dir)
        do {
            try fm.createDirectory(at: dir, withIntermediateDirectories: true)
            let handle = try FileHandle(forReadingFrom: file)
            defer { try? handle.close() }
            let plain = try BackupFormat.open { n in try handle.read(upToCount: n) ?? Data() }.decrypt(privateKey: device.privateKey)
            let zip = ZipReader { try plain.read($0) }
            let android = dir.appendingPathComponent(androidDirectory, isDirectory: true)
            var manifest: BackupManifest?
            var pending: Pending?
            var androidPending: AndroidPairSource.Pending?
            var database = false
            while let entry = try zip.next() {
                if entry.isDirectory { continue }
                if entry.name == AccountBackup.manifestEntry {
                    let m = try JSONDecoder().decode(BackupManifest.self, from: try zip.readAll(limit: 1 << 20))
                    if m.format > AccountBackup.format { throw BackupError(.newerVersion) }
                    guard m.mode == mode, m.publicKey == account else { throw BackupError(.corrupt, "Keine Kopplungsdatei dieses Kontos") }
                    // Room-Datenbank einer neueren App: wie AccountBackup.checkManifest der App ablehnen.
                    if !m.isIOS && m.dbVersion > AndroidPairSource.maxDbVersion { throw BackupError(.newerDatabase) }
                    manifest = m
                    continue
                }
                // Das Manifest steht vorn (beide Seiten schreiben es zuerst) – es entscheidet, was dazugehört.
                guard let m = manifest else { throw BackupError(.corrupt, "Manifest fehlt") }
                if m.isIOS {
                    switch entry.name {
                    case pendingEntry:
                        pending = try JSONDecoder().decode(Pending.self, from: try zip.readAll(limit: 1 << 20))
                    case AccountBackup.iosDatabaseEntry:
                        try extract(zip, to: dir.appendingPathComponent("meshup.sqlite"))
                        database = true
                    default:
                        // Alles andere (auch Schlüssel – die gehören nie hierher) bleibt liegen.
                        break
                    }
                } else if entry.name == androidSettingsEntry {
                    androidPending = try JSONDecoder().decode(AndroidPairSource.Pending.self, from: try zip.readAll(limit: 4 << 20))
                } else if entry.name == AccountBackup.androidDatabaseEntry || entry.name == AccountBackup.androidDatabaseEntry + "-wal" {
                    try extract(zip, to: android.appendingPathComponent("meshup.db" + (entry.name.hasSuffix("-wal") ? "-wal" : "")))
                    database = database || entry.name == AccountBackup.androidDatabaseEntry
                } else if androidAllowed(entry.name) {
                    try extract(zip, to: try AccountBackup.safeTarget(android, entry.name))
                }
                // Sonst (auch Schlüssel, Einstellungen des Geräts): liegen lassen wie PairingArchive.stage der App.
            }
            try plain.drain()
            guard let m = manifest, database else { throw BackupError(.incomplete, "Kopplungsdatei unvollständig") }
            if m.isIOS {
                guard pending != nil else { throw BackupError(.incomplete, "Kopplungsdatei unvollständig") }
                // Prüfen, dass sich die Datenbank öffnen lässt (Migrationen laufen hier, nicht erst beim Start).
                _ = try Store(path: dir.appendingPathComponent("meshup.sqlite").path)
            } else {
                guard let settings = androidPending else { throw BackupError(.incomplete, "Einstellungen fehlen") }
                let counts = try await importAndroid(dir: dir, android: android, device: device, account: account, pending: settings, now: now)
                log.info("Kopplungsdatei (Android) übernommen: \(counts.contacts) Kontakte, \(counts.groups) Gruppen, \(counts.lists) Listen, \(counts.messages) Nachrichten, \(counts.posts) Beiträge, \(counts.stickers) Sticker")
                pending = Pending(names: settings.names ?? [:], snapshotAt: settings.snapshotAt ?? 0)
                try? fm.removeItem(at: android)
            }
            try JSONEncoder().encode(m).write(to: dir.appendingPathComponent(AccountBackup.manifestEntry), options: .atomic)
            try JSONEncoder().encode(pending).write(to: dir.appendingPathComponent("pair.json"), options: .atomic)
            return nil
        } catch let e as BackupError {
            try? fm.removeItem(at: dir)
            switch e.reason {
            case .newerVersion, .newerDatabase: return PairProtocol.Reason.newerVersion
            case .noSpace: return PairProtocol.Reason.noSpace
            default: return PairProtocol.Reason.failed
            }
        } catch {
            try? fm.removeItem(at: dir)
            let ns = error as NSError
            if ns.domain == NSCocoaErrorDomain && ns.code == NSFileWriteOutOfSpaceError { return PairProtocol.Reason.noSpace }
            return PairProtocol.Reason.failed
        }
    }

    /// Ausgepacktes eines Android-Hauptgeräts während des Vorbereitens (danach weg).
    static let androidDirectory = "android"
    /// PendingSettings der App (account/settings.json).
    static let androidSettingsEntry = "account/settings.json"
    /// Ordner unter files/, die eine Kopplungsdatei der App enthalten darf (IMAGE_DIRS + MEDIA_DIRS), und die kleinen Zustände
    /// des Feeds (AccountBackup.STATE_FILES).
    static let androidDirs: Set<String> = ["avatars", "banners", "stickers", "emoji", "media", "cards", "voice", "files"]
    static let androidStateFiles: Set<String> = ["feed-seen", "feed-follow-policy", "feed-settings", "feed-draft"]

    /// Darf [name] aus der Kopplungsdatei der App übernommen werden (PairingArchive.allowedEntry, ohne die Datenbank)?
    static func androidAllowed(_ name: String) -> Bool {
        let parts = name.split(separator: "/", omittingEmptySubsequences: false).map(String.init)
        guard parts.first == "files", !name.contains("\\") else { return false }
        if parts.count == 2 { return androidStateFiles.contains(parts[1]) }
        return parts.count >= 3 && androidDirs.contains(parts[1]) && !parts.contains(where: { $0.isEmpty || $0 == "." || $0 == ".." })
    }

    /// Room-Datenbank und Dateien aus [android] in eine neue Datenbank in [dir] übernehmen – mit einem nicht gestarteten Kern
    /// als Zweitgerät dieses Kontos (Geräteschlüssel [device]): dieselben Wege wie beim Abgleich eigener Geräte.
    private static func importAndroid(dir: URL, android: URL, device: KeyPair, account: String, pending: AndroidPairSource.Pending,
                                      now: Int64) async throws -> AndroidPairCounts {
        let source = try AndroidPairSource(database: android.appendingPathComponent("meshup.db"), files: android.appendingPathComponent("files", isDirectory: true),
                                           filesDir: pending.filesDir)
        guard source.isRoom else { throw BackupError(.corrupt, "Keine Datenbank der App") }
        var config = MessengerConfiguration(databasePath: dir.appendingPathComponent("meshup.sqlite").path, nodes: [])
        config.lanBonjour = false
        let core = try Messenger(identity: device, account: account, mailboxSecret: Crypto.randomBytes(32), configuration: config)
        return await core.importAndroidPair(source, pending: pending, now: now)
    }

    private static func extract(_ zip: ZipReader, to url: URL) throws {
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        FileManager.default.createFile(atPath: url.path, contents: nil)
        let out = try FileHandle(forWritingTo: url)
        defer { try? out.close() }
        try zip.read { try out.write(contentsOf: $0) }
    }

    /// Freigeben (finalize der App): neue Liste und Geräteschlüssel zum Bereitgestellten, dann die Marke [readyMarker] – ab hier
    /// übernimmt der nächste Start. Der Geräteschlüssel liegt bis dahin im Schlüsselbund unter [pendingDeviceName].
    static func finalize(dir: URL, list: VerifiedDeviceList, device: KeyPair, secrets: SecretStore) -> Int? {
        guard FileManager.default.fileExists(atPath: dir.appendingPathComponent("meshup.sqlite").path) else { return PairProtocol.Reason.failed }
        do {
            try DeviceListFrame.encode(body: list.body, sig: list.sig)
                .write(to: dir.appendingPathComponent("list.bin"), options: .atomic)
            try secrets.write(pendingDeviceName, device.privateKey)
            try Data([1]).write(to: dir.appendingPathComponent(readyMarker), options: .atomic)
            return nil
        } catch {
            try? FileManager.default.removeItem(at: dir)
            try? secrets.delete(pendingDeviceName)
            return PairProtocol.Reason.failed
        }
    }

    static let readyMarker = "ready"
    /// Schlüsselbund: Geräteschlüssel eines fertig gekoppelten, noch nicht übernommenen Geräts.
    static let pendingDeviceName = "pair-device"

    /// Übernehmen (AccountBackup.applyPending im Modus „pair“ und PairingArchive.applyPending der App): Datenbank tauschen,
    /// Geräteschlüssel und Konto speichern (Zweitgerät), die neue Liste übernehmen, Gerätenamen und Zeitpunkt des Schnappschusses
    /// merken. Die eigene Identität dieses Geräts (falls es eine gab) und das Postfach-Geheimnis fallen weg.
    static func apply(staged dir: URL, databasePath: String, secrets: SecretStore) throws {
        let fm = FileManager.default
        guard fm.fileExists(atPath: dir.appendingPathComponent(readyMarker).path) else { throw BackupError(.incomplete, "Nichts vorbereitet") }
        // Erst die Marke weg: Scheitert der Tausch mittendrin, versucht der nächste Start kein halbes Konto noch einmal.
        try? fm.removeItem(at: dir.appendingPathComponent(readyMarker))
        let manifest = try JSONDecoder().decode(BackupManifest.self, from: Data(contentsOf: dir.appendingPathComponent(AccountBackup.manifestEntry)))
        let pending = try JSONDecoder().decode(Pending.self, from: Data(contentsOf: dir.appendingPathComponent("pair.json")))
        guard let signed = DeviceListFrame.decode(try Data(contentsOf: dir.appendingPathComponent("list.bin"))),
              case .success(let list) = DeviceListRules.check(account: manifest.publicKey, body: signed.body, sig: signed.sig),
              let raw = try secrets.read(pendingDeviceName), let account = Data(hex: manifest.publicKey) else {
            throw BackupError(.incomplete, "Liste oder Geräteschlüssel fehlt")
        }
        let device = try KeyPair.fromPrivate(raw)
        guard list.devices.contains(where: { $0.key == device.publicKey.hex && !$0.primary }) else { throw BackupError(.keyMismatch) }
        for suffix in ["", "-wal", "-shm"] { try? fm.removeItem(atPath: databasePath + suffix) }
        try? fm.removeItem(at: Messenger.mediaDirectory(databasePath))
        try fm.createDirectory(at: URL(fileURLWithPath: databasePath).deletingLastPathComponent(), withIntermediateDirectories: true)
        let staged = dir.appendingPathComponent("meshup.sqlite").path
        for suffix in ["", "-wal", "-shm"] where fm.fileExists(atPath: staged + suffix) {
            try fm.moveItem(atPath: staged + suffix, toPath: databasePath + suffix)
        }
        // Dateien, die beim Vorbereiten angelegt wurden (Übernahme von Android: Verzeichnis neben der Datenbank).
        let stagedFiles = dir.appendingPathComponent("files", isDirectory: true)
        if fm.fileExists(atPath: stagedFiles.path) {
            let filesDir = Messenger.mediaDirectory(databasePath)
            try fm.createDirectory(at: filesDir.deletingLastPathComponent(), withIntermediateDirectories: true)
            try fm.moveItem(at: stagedFiles, to: filesDir)
        }
        let store = try Store(path: databasePath)
        let previous = store.listedDevices(manifest.publicKey).map(\.key)
        let listed = Set(list.devices.map(\.key))
        let dropped = previous.filter { !listed.contains($0) }
        store.applyDeviceList(list, devices: list.devices, newlyRevoked: Set(list.revoked + dropped).subtracting([manifest.publicKey]), wasDevice: Set(dropped))
        store.setSetting("devices.ownVersion", String(list.version))
        if let data = try? JSONEncoder().encode(pending.names.filter { listed.contains($0.key) }) {
            store.setSetting("devices.names", String(decoding: data, as: UTF8.self))
        }
        if let primary = list.devices.first(where: \.primary)?.key, pending.snapshotAt > 0 {
            Messenger.notePaired(store, device: primary, since: pending.snapshotAt)
        }
        store.setSetting(PairIncoming.noticeSetting, "1")
        try secrets.write(IdentityStore.mailboxSecretName, Crypto.randomBytes(32))
        try IdentityStore(secrets: secrets).saveSecondary(device: device, account: account)
        try? secrets.delete(pendingDeviceName)
        try? fm.removeItem(at: dir)
    }
}

extension Messenger {
    /// Gekoppelt mit [device], Schnappschuss von [since] (OwnDeviceNotes.setPaired der App): Was danach am Hauptgerät geschah,
    /// kommt nach. Einstellung „devices.pairedSince“ (Geräteschlüssel → Zeitpunkt), nur auf diesem Gerät.
    static func notePaired(_ store: Store, device: String, since: Int64) {
        var map = pairedSince(store)
        map[device] = since
        if let data = try? JSONEncoder().encode(map) { store.setSetting("devices.pairedSince", String(decoding: data, as: UTF8.self)) }
    }

    static func pairedSince(_ store: Store) -> [String: Int64] {
        guard let raw = store.setting("devices.pairedSince"), let map = try? JSONDecoder().decode([String: Int64].self, from: Data(raw.utf8)) else { return [:] }
        return map
    }
}
