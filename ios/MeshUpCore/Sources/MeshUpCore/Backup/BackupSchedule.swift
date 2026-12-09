import CryptoKit
import Foundation

/// Wie oft automatisch gesichert wird (BackupFrequency der App).
public enum BackupFrequency: Int, Sendable, CaseIterable {
    case off = 0
    case daily = 1
    case weekly = 7

    public var periodMs: Int64 { Int64(rawValue) * 24 * 3_600_000 }

    /// Spielraum des Systems: der Lauf startet irgendwann im letzten Viertel des Zeitraums.
    public var flexMs: Int64 { periodMs / 4 }

    /// Fällig? Nach dem letzten erfolgreichen automatischen Backup gut ein Zeitraum (mit Spielraum, aber nicht so viel, dass
    /// „Jetzt sichern“ und der nächste Lauf zwei Backups kurz hintereinander machen); eine zurückgestellte Uhr zählt als fällig.
    public func isDue(lastSuccess: Int64, now: Int64) -> Bool {
        self != .off && (lastSuccess <= 0 || now < lastSuccess || now - lastSuccess >= periodMs - flexMs - 3_600_000)
    }

    /// Frühester nächster Lauf (für BGProcessingTaskRequest.earliestBeginDate).
    public func nextRun(lastSuccess: Int64, now: Int64) -> Int64 {
        guard self != .off else { return .max }
        if isDue(lastSuccess: lastSuccess, now: now) { return now }
        return lastSuccess + periodMs - flexMs - 3_600_000
    }
}

/// Dateinamen der Backups und welche beim Aufräumen gehen (BackupNames der App). Der Name trägt eine kurze Kennung des Geräts,
/// damit sich zwei Geräte im selben Ordner nicht gegenseitig ihre Backups löschen; aufgeräumt wird nur, was die eigene trägt.
public enum BackupNames {
    public static let fileExtension = "meshup"
    static let prefix = "MeshUp-Backup-"
    static let part = ".part"
    static let stalePartMs: Int64 = 24 * 3_600_000

    /// Acht Hex-Zeichen aus einem Schlüssel: SHA-256("MeshUp-Backup-Name" ‖ Schlüssel), erste 4 Byte.
    public static func tag(publicKey: Data) -> String {
        Data(SHA256.hash(data: Data("MeshUp-Backup-Name".utf8) + publicKey)).prefix(4).hex
    }

    /// Kennung, wenn es noch keine gibt: aus dem Schlüssel – direkt nach dem Wiederherstellen zufällig (dann hätte dieses Gerät
    /// dieselbe wie das, von dem das Backup stammt).
    public static func initialTag(publicKey: Data, restored: Bool) -> String {
        restored ? Crypto.randomBytes(4).hex : tag(publicKey: publicKey)
    }

    public static func validTag(_ tag: String?) -> Bool {
        guard let tag, tag.count == 8 else { return false }
        return tag.allSatisfy { ("0"..."9").contains($0) || ("a"..."f").contains($0) }
    }

    private static func format(_ pattern: String, _ ms: Int64) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = .current
        f.dateFormat = pattern
        return f.string(from: Date(timeIntervalSince1970: Double(ms) / 1000))
    }

    /// „MeshUp-Backup-1a2b3c4d-20261003-143005.meshup“ – sortiert sich nach dem Zeitpunkt.
    public static func automatic(tag: String, at ms: Int64) -> String {
        prefix + tag + "-" + format("yyyyMMdd-HHmmss", ms) + "." + fileExtension
    }

    /// Von Hand: „MeshUp-Backup-2026-10-03.meshup“.
    public static func manual(at ms: Int64) -> String { prefix + format("yyyy-MM-dd", ms) + "." + fileExtension }

    /// Konto übertragen: „MeshUp-Konto-2026-10-03.meshup“.
    public static func transfer(at ms: Int64) -> String { "MeshUp-Konto-" + format("yyyy-MM-dd", ms) + "." + fileExtension }

    public static func partial(_ name: String) -> String { name + part }

    public static func isAutomatic(_ name: String, tag: String) -> Bool {
        name.hasPrefix(prefix + tag + "-") && name.hasSuffix("." + fileExtension)
    }

    /// Zu löschen: von den eigenen automatischen alle bis auf die [keep] neuesten, dazu eigene Teil-Dateien, älter als ein Tag.
    /// [files] = Name → letzte Änderung (ms).
    public static func toDelete(_ files: [String: Int64], tag: String, keep: Int, now: Int64) -> [String] {
        let complete = files.keys.filter { isAutomatic($0, tag: tag) }.sorted(by: >)
        let stale = files.filter { name, modified in
            name.hasSuffix(part) && isAutomatic(String(name.dropLast(part.count)), tag: tag) && now - modified > stalePartMs
        }.keys.sorted()
        return Array(complete.dropFirst(max(1, keep))) + stale
    }
}
