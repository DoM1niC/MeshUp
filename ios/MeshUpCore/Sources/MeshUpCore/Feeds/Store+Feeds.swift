import Foundation

extension Store {
    /// Tabellen und Spalten des Bereichs Feed (Beiträge an Follower): benannte Schritte, je einmal ausgeführt (Store.migrateFeatures).
    static let feedMigrations: [(name: String, statements: [String])] = []
}
