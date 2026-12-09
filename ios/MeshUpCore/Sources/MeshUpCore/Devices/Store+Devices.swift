import Foundation

extension Store {
    /// Tabellen und Spalten des Bereichs Konto und Daten: mehrere Geräte, Backup, Kontakte finden, Datenschutz: benannte Schritte, je einmal ausgeführt (Store.migrateFeatures).
    static let deviceMigrations: [(name: String, statements: [String])] = []
}
