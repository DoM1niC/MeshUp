import Foundation

extension Store {
    /// Tabellen und Spalten des Bereichs Communitys, Broadcast-Listen und Netze: benannte Schritte, je einmal ausgeführt (Store.migrateFeatures).
    static var communityMigrations: [(name: String, statements: [String])] { broadcastMigrations + socialPeerMigrations }
}
