import Foundation

extension Store {
    /// Tabellen und Spalten des Bereichs Medien (Dateiangebote, P2P-Übertragung, Sticker …): benannte Schritte, je einmal ausgeführt (Store.migrateFeatures).
    static let mediaMigrations: [(name: String, statements: [String])] = []
}
