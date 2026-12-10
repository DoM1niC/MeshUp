import Foundation

/// Kontodaten dieses Geräts löschen, wie nach einer Neuinstallation (devices/AccountReset.kt der App) – hier nach einem Umzug:
/// Das alte Handy hält fest, sobald das neue alles vorbereitet hat ([schedule]), und löscht dann bzw. beim nächsten Start
/// ([applyPending]), bevor irgendetwas Datenbank oder Schlüssel öffnet: den ganzen Datenordner (Datenbank, Medien, Umzugsdateien)
/// und Identität samt Postfach-Geheimnis im Schlüsselbund. Danach beginnt die App mit der Einrichtung.
///
/// Solange ein Umzug läuft bzw. das Zurücksetzen ansteht, liegt eine Marke neben der Datenbank: Die Erweiterungen
/// (Mitteilungen, Teilen) starten ihren Kern dann haltend ([Messenger.start] → [MoveMarkers]) – sie holen nichts aus dem Postfach,
/// was ans neue Handy gehört.
public enum AccountReset {
    static let marker = "move-reset"

    /// Zurücksetzen vormerken (übersteht ein Beenden der App).
    public static func schedule(dataDirectory: URL) throws {
        try FileManager.default.createDirectory(at: dataDirectory, withIntermediateDirectories: true)
        try Data([1]).write(to: dataDirectory.appendingPathComponent(marker), options: .atomic)
    }

    public static func isScheduled(dataDirectory: URL) -> Bool {
        FileManager.default.fileExists(atPath: dataDirectory.appendingPathComponent(marker).path)
    }

    /// Beim Start der App: vorgemerktes Zurücksetzen ausführen; true = zurückgesetzt. Der Messenger darf dabei nicht laufen. Ein
    /// Umzug übersteht keinen Neustart (die Datei lag nur im laufenden Prozess): Eine übrige Marke „hält“ fällt weg.
    @discardableResult
    public static func applyPending(dataDirectory: URL, secrets: SecretStore) -> Bool {
        guard isScheduled(dataDirectory: dataDirectory) else {
            try? FileManager.default.removeItem(at: dataDirectory.appendingPathComponent(MoveMarkers.hold))
            return false
        }
        perform(dataDirectory: dataDirectory, secrets: secrets)
        return true
    }

    /// Alles im Datenordner und die Identität löschen; die Marke zuletzt (bricht es ab, geht es beim nächsten Start weiter).
    public static func perform(dataDirectory: URL, secrets: SecretStore) {
        let fm = FileManager.default
        let markerURL = dataDirectory.appendingPathComponent(marker)
        for item in (try? fm.contentsOfDirectory(at: dataDirectory, includingPropertiesForKeys: nil)) ?? [] where item.lastPathComponent != marker {
            try? fm.removeItem(at: item)
        }
        try? IdentityStore(secrets: secrets).reset()
        HandoverStore.forgetKeys(secrets: secrets)
        try? fm.removeItem(at: markerURL)
    }
}

/// Marken des Umzugs neben der Datenbank (für andere Prozesse derselben App Group sichtbar).
enum MoveMarkers {
    static let hold = "move-hold"

    static func directory(_ databasePath: String?) -> URL? {
        databasePath.map { URL(fileURLWithPath: $0).deletingLastPathComponent() }
    }

    /// Dieses Konto zieht gerade um bzw. ist umgezogen: nichts annehmen, nichts senden.
    static func blocks(_ databasePath: String?) -> Bool {
        guard let dir = directory(databasePath) else { return false }
        return FileManager.default.fileExists(atPath: dir.appendingPathComponent(hold).path) || AccountReset.isScheduled(dataDirectory: dir)
    }

    static func setHold(_ on: Bool, databasePath: String?) {
        guard let dir = directory(databasePath) else { return }
        let url = dir.appendingPathComponent(hold)
        if on {
            try? Data([1]).write(to: url, options: .atomic)
        } else {
            try? FileManager.default.removeItem(at: url)
        }
    }
}
