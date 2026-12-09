import Foundation

/// Stand der Backups (Einstellungen → Chat-Backup).
public struct BackupStatus: Sendable, Equatable {
    /// Aus dem Passwort abgeleiteter Empfänger – Backups lassen sich damit ohne das Passwort schreiben.
    public var recipient: BackupRecipient?
    public var lastAt: Int64 = 0
    public var lastBytes: Int64 = 0
    public var lastName: String?

    public init() {}
}

/// Chat-Backup (BackupManager der App): Passwort einmal festlegen – gespeichert wird nur der öffentliche Schlüssel samt Salz
/// und Argon2-Parametern; das Passwort braucht erst das Wiederherstellen.
extension Messenger {
    static let backupRecipientKey = "backup.recipient"

    public var backupStatus: BackupStatus {
        var s = BackupStatus()
        s.recipient = store.setting(Self.backupRecipientKey).flatMap { Data(hex: $0) }.flatMap(BackupRecipient.decode)
        s.lastAt = Int64(store.setting("backup.lastAt") ?? "") ?? 0
        s.lastBytes = Int64(store.setting("backup.lastBytes") ?? "") ?? 0
        s.lastName = store.setting("backup.lastName")
        return s
    }

    /// Neues Passwort: Argon2id (langsam, außerhalb des Akteurs). Ältere Backups behalten ihr Passwort.
    public func setBackupPassword(_ password: String) async throws {
        let recipient = try await Task.detached(priority: .userInitiated) { try BackupFormat.recipient(for: password) }.value
        store.setSetting(Self.backupRecipientKey, recipient.encode().hex)
        emit(.changed(chat: nil))
    }

    /// „Passwort prüfen“: passt es zum festgelegten?
    public func checkBackupPassword(_ password: String) async -> Bool {
        guard let recipient = backupStatus.recipient else { return false }
        return await Task.detached(priority: .userInitiated) { BackupFormat.matches(password: password, recipient) }.value
    }

    public func noteBackup(name: String, bytes: Int64) {
        store.setSetting("backup.lastAt", String(Store.now()))
        store.setSetting("backup.lastBytes", String(bytes))
        store.setSetting("backup.lastName", name)
        emit(.changed(chat: nil))
    }

    /// Ungefähre Größe (Datenbank, mit [includeMedia] auch Fotos, Sprachnachrichten und Dateien).
    public func backupEstimate(includeMedia: Bool) -> Int64 {
        let db = configuration.databasePath.map { AccountBackup.fileSize(URL(fileURLWithPath: $0)) } ?? 0
        return db + (includeMedia ? AccountBackup.listFiles(files.dir).reduce(0) { $0 + $1.size } : 0)
    }

    /// Was davon empfangene Videos belegen (Größenhinweis bei „Videos mitnehmen“).
    public func backupVideoBytes() -> Int64 {
        let videos = receivedVideoDirs()
        return AccountBackup.listFiles(files.dir).filter { videos.contains(String($0.relative.prefix { $0 != "/" })) }.reduce(0) { $0 + $1.size }
    }

    /// Dateiname beim Speichern von Hand (BackupNames.manual der App): „MeshUp-Backup-2026-10-03.meshup“.
    public static func backupFileName(at date: Date = Date()) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyy-MM-dd"
        return "MeshUp-Backup-\(f.string(from: date)).meshup"
    }
}

extension Messenger {
    /// Kennung dieses Geräts in den Namen automatischer Backups (BackupNames.initialTag): einmal festgelegt; direkt nach dem
    /// Wiederherstellen zufällig neu, damit sich zwei Geräte mit demselben Schlüssel nicht ihre Backups löschen.
    public func backupTag() -> String {
        let restored = store.setting("backup.restored") == "1"
        if !restored, let tag = store.setting("backup.tag"), BackupNames.validTag(tag) { return tag }
        let tag = BackupNames.initialTag(publicKey: identity.publicKey, restored: restored)
        store.setSetting("backup.tag", tag)
        store.setSetting("backup.restored", nil)
        return tag
    }
}
