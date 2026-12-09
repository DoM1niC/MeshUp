import Foundation

extension Store {
    /// Tabellen und Spalten des Bereichs Status (story, story-view, story-delete …): benannte Schritte, je einmal ausgeführt (Store.migrateFeatures).
    static let statusMigrations: [(name: String, statements: [String])] = []
}
