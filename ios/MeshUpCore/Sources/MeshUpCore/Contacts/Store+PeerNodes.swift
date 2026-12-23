import Foundation

/// Wie neu die Angabe eines Gegenübers zu seinen Nodes und Postfächern ist (data/PeerNodes.kt der App): Profil und Node-Hinweis nennen
/// beide den Zeitpunkt. Kommen sie vertauscht an, etwa eins aus dem Postfach und eins direkt, ersetzt das ältere nicht das neuere –
/// sonst ginge Post an ein Postfach, das es nicht mehr gibt.
extension Store {
    static let peerNodeMigrations: [(name: String, statements: [String])] = [
        (name: "peer-nodes-1", statements: ["CREATE TABLE IF NOT EXISTS peer_nodes(key TEXT PRIMARY KEY, version INTEGER NOT NULL)"]),
    ]

    /// Gilt eine Angabe von [key] mit diesem Zeitpunkt noch? Merkt ihn dann. Ohne Zeitpunkt (0) nur, solange keiner bekannt ist.
    func acceptNodes(of key: String, version: Int64) -> Bool {
        let known = (try? db.query("SELECT version FROM peer_nodes WHERE key = ?", [.text(key)]))?.first?.int("version") ?? 0
        guard version >= known else { return false }
        if version > known { try? db.execute("INSERT OR REPLACE INTO peer_nodes(key, version) VALUES(?, ?)", [.text(key), .int(version)]) }
        return true
    }
}
