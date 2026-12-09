import Foundation

extension Store {
    /// Tabellen und Spalten des Bereichs Communitys, Broadcast-Listen und Netze: benannte Schritte, je einmal ausgeführt (Store.migrateFeatures).
    static let communityMigrations: [(name: String, statements: [String])] = []
}
