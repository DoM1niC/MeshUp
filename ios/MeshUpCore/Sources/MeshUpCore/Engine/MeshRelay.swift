import Foundation

/// Mesh-Weiterleitung („Nachrichten für andere weiterreichen“; MeshEngine.relayAllowed, enforceRelayLimit und envelopes mit own = 0 in
/// der App): Umschläge anderer, die ein Gerät in der Nähe anbietet, bewahrt dieses Gerät verschlüsselt auf und reicht sie weiter, bis
/// ihre Quittung kommt oder sie ablaufen. Lesen kann sie niemand – nur Empfänger-Tag, Zeiten und Größe sind sichtbar. Sie stehen in
/// einer eigenen Tabelle; alles, was „envelopes“ liest (Postfach, Zustellung, Wartendes), meint damit weiter nur eigene.
public struct RelayStats: Equatable, Sendable {
    public var count: Int
    public var bytes: Int64

    public init(count: Int = 0, bytes: Int64 = 0) {
        self.count = count
        self.bytes = bytes
    }
}

public enum MeshRelay {
    /// Auswahl unter „Speicher für Mesh-Weiterleitung“ in MB; Standard 64 (relayLimitMb der App).
    public static let limitChoices = [16, 64, 256, 1024]
    public static let defaultLimitMb = 64
    /// So oft wird ein Umschlag höchstens weitergereicht (MAX_HOPS).
    static let maxHops = 12
    /// Ist der Speicher voll, räumt er gleich bis hierhin auf – so folgt nicht auf jeden weiteren Umschlag die nächste Runde.
    static let lowWater = 0.9
    static let enabledSetting = "mesh.relay"
    static let limitSetting = "mesh.relayLimitMb"
}

/// Fremder Umschlag zum Weiterreichen.
struct CarriedEnvelope: Equatable, Sendable {
    var id: String
    var tag: String
    var ackHash: String
    var createdAt: Int64
    var expiresAt: Int64
    var hops: Int
    var data: Data
    /// Gerät, von dem er kam – ihm wird er nicht wieder angeboten.
    var receivedFrom: String
    var storedAt: Int64
}

extension Store {
    static let relayMigrations: [(name: String, statements: [String])] = [
        ("mesh.1-carried", [
            """
            CREATE TABLE carried_envelopes(
              id TEXT PRIMARY KEY, tag TEXT NOT NULL, ack_hash TEXT NOT NULL, created_at INTEGER NOT NULL, expires_at INTEGER NOT NULL,
              hops INTEGER NOT NULL, size INTEGER NOT NULL, received_from TEXT NOT NULL, stored_at INTEGER NOT NULL, data BLOB NOT NULL)
            """,
            "CREATE INDEX carried_envelopes_tag ON carried_envelopes(tag)",
            // Deckt Summe, Ältestes zuerst und das Inventar ab, ohne die Inhalte zu lesen.
            "CREATE INDEX carried_envelopes_heads ON carried_envelopes(stored_at, expires_at, id, tag, size, received_from)",
        ]),
    ]

    var relayEnabled: Bool { setting(MeshRelay.enabledSetting) != "0" }

    var relayLimitMb: Int { setting(MeshRelay.limitSetting).flatMap { Int($0) }.flatMap { $0 > 0 ? $0 : nil } ?? MeshRelay.defaultLimitMb }

    func carry(_ e: CarriedEnvelope) throws {
        try db.execute("""
            INSERT OR IGNORE INTO carried_envelopes(id, tag, ack_hash, created_at, expires_at, hops, size, received_from, stored_at, data)
            VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """, [.text(e.id), .text(e.tag), .text(e.ackHash), .int(e.createdAt), .int(e.expiresAt), .int(Int64(e.hops)), .int(Int64(e.data.count)),
                  .text(e.receivedFrom), .int(e.storedAt), .blob(e.data)])
    }

    func carried(_ id: String) -> CarriedEnvelope? {
        (try? db.query("SELECT * FROM carried_envelopes WHERE id = ?", [.text(id)]))?.first.map { r in
            CarriedEnvelope(id: id, tag: r.text("tag") ?? "", ackHash: r.text("ack_hash") ?? "", createdAt: r.int("created_at"), expiresAt: r.int("expires_at"),
                            hops: Int(r.int("hops")), data: r.blob("data") ?? Data(), receivedFrom: r.text("received_from") ?? "", storedAt: r.int("stored_at"))
        }
    }

    func carriedIds(tag: String, now: Int64) -> [String] {
        ((try? db.query("SELECT id FROM carried_envelopes WHERE tag = ? AND expires_at > ? ORDER BY stored_at", [.text(tag), .int(now)])) ?? [])
            .compactMap { $0.text("id") }
    }

    /// Köpfe fürs Inventar an [peer] – nicht, was von ihm selbst kam.
    func carriedHeads(except peer: String, now: Int64) -> [(id: String, tag: String, size: Int)] {
        ((try? db.query("SELECT id, tag, size FROM carried_envelopes WHERE expires_at > ? AND received_from <> ? ORDER BY stored_at",
                        [.int(now), .text(peer)])) ?? []).compactMap { r in
            guard let id = r.text("id"), let tag = r.text("tag") else { return nil }
            return (id, tag, Int(r.int("size")))
        }
    }

    func dropCarried(_ id: String) {
        try? db.execute("DELETE FROM carried_envelopes WHERE id = ?", [.text(id)])
    }

    func dropExpiredCarried(now: Int64) {
        try? db.execute("DELETE FROM carried_envelopes WHERE expires_at <= ?", [.int(now)])
    }

    func dropAllCarried() {
        try? db.execute("DELETE FROM carried_envelopes")
    }

    func relayStats() -> RelayStats {
        guard let r = (try? db.query("SELECT COUNT(*) AS n, COALESCE(SUM(size), 0) AS bytes FROM carried_envelopes"))?.first else { return RelayStats() }
        return RelayStats(count: Int(r.int("n")), bytes: r.int("bytes"))
    }

    /// Die ältesten fremden Umschläge löschen, bis höchstens [target] Byte belegt sind.
    func shrinkCarried(to target: Int64) {
        var stats = relayStats()
        while stats.bytes > target && stats.count > 0 {
            try? db.execute("DELETE FROM carried_envelopes WHERE id IN (SELECT id FROM carried_envelopes ORDER BY stored_at LIMIT 20)")
            let left = relayStats()
            // Löschen gescheitert (Speicher voll): nicht endlos versuchen.
            if left == stats { return }
            stats = left
        }
    }

    /// Welche von [ids] sind hier schon bekannt – eigener oder fremder Umschlag bzw. schon zugestellt?
    func knownEnvelopes(_ ids: [String]) -> Set<String> {
        var out = Set<String>()
        var start = 0
        while start < ids.count {
            let chunk = ids[start..<min(ids.count, start + 300)]
            start += 300
            let marks = chunk.map { _ in "?" }.joined(separator: ",")
            let values = chunk.map { SQLiteDatabase.Value.text($0) }
            for table in ["envelopes", "carried_envelopes", "tombstones"] {
                for r in (try? db.query("SELECT id FROM \(table) WHERE id IN (\(marks))", values)) ?? [] {
                    if let id = r.text("id") { out.insert(id) }
                }
            }
        }
        return out
    }
}

extension Messenger {
    /// „Nachrichten für andere weiterreichen“, Standard an.
    public var meshRelayEnabled: Bool { store.relayEnabled }

    public func setMeshRelayEnabled(_ on: Bool) async {
        store.setSetting(MeshRelay.enabledSetting, on ? "1" : "0")
        await engine.relayChanged()
    }

    /// So viele MB dürfen Nachrichten für andere höchstens belegen.
    public var meshRelayLimitMb: Int { store.relayLimitMb }

    public func setMeshRelayLimitMb(_ mb: Int) async {
        store.setSetting(MeshRelay.limitSetting, String(mb))
        await engine.relayChanged()
    }

    /// Was gerade für andere aufbewahrt wird.
    public func meshRelayStats() -> RelayStats { store.relayStats() }

    /// „Zwischenspeicher jetzt leeren“.
    public func clearMeshRelay() async {
        store.dropAllCarried()
        await engine.relayChanged()
    }
}
