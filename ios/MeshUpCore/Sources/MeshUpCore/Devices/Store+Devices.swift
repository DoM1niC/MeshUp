import Foundation

extension Store {
    /// Tabellen und Spalten des Bereichs Konto und Daten: mehrere Geräte, Backup, Kontakte finden, Datenschutz: benannte Schritte, je einmal ausgeführt (Store.migrateFeatures).
    static let deviceMigrations: [(name: String, statements: [String])] = [
        ("account-privacy-1", [
            // Gesperrte Chats (Privacy/ChatLock.swift) – auf diesem Gerät; Code und „ausblenden“ stehen in settings.
            "CREATE TABLE IF NOT EXISTS chat_locks(chat TEXT PRIMARY KEY, at INTEGER NOT NULL)",
        ]),
        ("account-devices-1", [
            // Geprüfte Gerätelisten von Kontakten (Devices/DeviceList.swift): Liste unverändert, wie empfangen.
            "CREATE TABLE IF NOT EXISTS device_lists(account TEXT PRIMARY KEY, version INTEGER NOT NULL, body BLOB NOT NULL, sig BLOB NOT NULL, at INTEGER NOT NULL)",
            // Wirksame Geräte je Konto – ein Schlüssel gehört höchstens zu einem Konto.
            "CREATE TABLE IF NOT EXISTS listed_devices(key TEXT PRIMARY KEY, account TEXT NOT NULL, kind INTEGER NOT NULL, flags INTEGER NOT NULL, added_at INTEGER NOT NULL)",
            "CREATE INDEX IF NOT EXISTS listed_devices_account ON listed_devices(account)",
            // Dauerhaft gesperrte Geräteschlüssel (auch wenn sie aus den letzten 32 Widerrufen fallen).
            "CREATE TABLE IF NOT EXISTS revoked_devices(key TEXT PRIMARY KEY, account TEXT NOT NULL, at INTEGER NOT NULL)",
        ]),
    ]
}
