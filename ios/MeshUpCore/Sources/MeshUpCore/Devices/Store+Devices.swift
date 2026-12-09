import Foundation

extension Store {
    /// Tabellen und Spalten des Bereichs Konto und Daten: mehrere Geräte, Backup, Kontakte finden, Datenschutz: benannte Schritte, je einmal ausgeführt (Store.migrateFeatures).
    static let deviceMigrations: [(name: String, statements: [String])] = [
        ("account-privacy-1", [
            // Gesperrte Chats (Privacy/ChatLock.swift) – auf diesem Gerät; Code und „ausblenden“ stehen in settings.
            "CREATE TABLE IF NOT EXISTS chat_locks(chat TEXT PRIMARY KEY, at INTEGER NOT NULL)",
        ]),
    ]
}
