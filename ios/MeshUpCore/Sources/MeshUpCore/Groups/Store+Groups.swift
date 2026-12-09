import Foundation

extension Store {
    /// Tabellen und Spalten des Bereichs Gruppen (group, groupmod, Beitrittslinks …): benannte Schritte, je einmal ausgeführt (Store.migrateFeatures).
    static let groupMigrations: [(name: String, statements: [String])] = []
}
