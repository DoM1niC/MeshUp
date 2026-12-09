import Foundation

extension Store {
    /// Tabellen und Spalten des Bereichs verbundene Netze (net-*, über eine eigene Bridge): benannte Schritte, je einmal ausgeführt (Store.migrateFeatures).
    static let netMigrations: [(name: String, statements: [String])] = []
}
