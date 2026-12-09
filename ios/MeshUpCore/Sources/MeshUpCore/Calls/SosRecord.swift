import Foundation

/// Ein Notruf (SosAlertEntity der App): eigener ([own]) oder empfangener, mit dem letzten Stand. Gespeichert als JSON in der
/// Tabelle „sos“ (Store.callMigrations).
public struct SosRecord: Codable, Equatable, Sendable, Identifiable {
    public var id: String
    public var senderKey: String
    public var name: String
    public var own: Bool
    public var text: String?
    public var startedAt: Int64
    /// Hier zuerst angekommen bzw. ausgelöst.
    public var receivedAt: Int64
    public var updatedAt: Int64
    public var seq = 0
    public var latitude: Double?
    public var longitude: Double?
    public var accuracy: Float = 0
    public var locatedAt: Int64 = 0
    /// 0 = läuft.
    public var endedAt: Int64 = 0
    /// Als Notfallkontakt (Umschlag) bzw. aus der Nähe (Bake) bekommen; eigener: an Notfallkontakte bzw. auch in die Nähe.
    public var direct = false
    public var nearby = false
    public var hops = 0
    /// Eigene Antwort auf einen empfangenen (0, SosReply.seen, SosReply.coming).
    public var response = 0
    /// Alarm angesehen (Ton aus); 0 = noch nicht.
    public var seenAt: Int64 = 0
    /// Eigener: alle, die ihn je bekommen haben (das Ende geht an sie alle).
    public var recipients = [String]()
    /// Eigener: Antworten der Helfer.
    public var responses = [SosResponse]()

    public var active: Bool { endedAt == 0 }
    public var hasLocation: Bool { latitude != nil && longitude != nil }
}

/// Antwort eines Helfers auf den eigenen Notruf (SosResponseEntity).
public struct SosResponse: Codable, Equatable, Sendable {
    public var key: String
    public var name: String
    public var kind: Int
    public var at: Int64
}

/// Antworten auf einen Notruf (Payload.SosReply).
public enum SosReply {
    public static let seen = 1
    public static let coming = 2
}

extension Store {
    func sosRecord(_ id: String) -> SosRecord? {
        (try? db.query("SELECT state FROM sos WHERE id = ? ORDER BY own DESC LIMIT 1", [.text(id)]))?.first.flatMap(Store.sosRecord)
    }

    func upsertSos(_ r: SosRecord) {
        guard let json = try? JSONEncoder().encode(r), let text = String(data: json, encoding: .utf8) else { return }
        try? db.execute("""
            INSERT OR REPLACE INTO sos(id, sender, own, started_at, updated_at, ended, state) VALUES(?, ?, ?, ?, ?, ?, ?)
            """, [.text(r.id), .text(r.senderKey), .bool(r.own), .int(r.startedAt), .int(r.updatedAt), .int(r.endedAt), .text(text)])
    }

    func activeOwnSos() -> SosRecord? {
        (try? db.query("SELECT state FROM sos WHERE own = 1 AND ended = 0 ORDER BY started_at DESC LIMIT 1"))?.first.flatMap(Store.sosRecord)
    }

    /// Empfangene: laufende und die seit [since] (beendete nach Ende) – neueste zuerst.
    func incomingSos(since: Int64) -> [SosRecord] {
        ((try? db.query("SELECT state FROM sos WHERE own = 0 AND (ended = 0 OR ended >= ?) ORDER BY started_at DESC", [.int(since)])) ?? [])
            .compactMap(Store.sosRecord)
    }

    func activeIncomingSos() -> [SosRecord] {
        ((try? db.query("SELECT state FROM sos WHERE own = 0 AND ended = 0")) ?? []).compactMap(Store.sosRecord)
    }

    /// Alte Notrufe löschen (beendet bzw. zuletzt geändert vor [before]).
    func deleteOldSos(before: Int64) {
        try? db.execute("DELETE FROM sos WHERE ended != 0 AND ended < ?", [.int(before)])
        try? db.execute("DELETE FROM sos WHERE updated_at < ?", [.int(before)])
    }

    /// Noch nicht übertragene eigene Umschläge zu [messageId] verwerfen (Notruf: nur der neueste Stand zählt).
    func deleteUnsentEnvelopes(messageId: String) {
        try? db.execute("DELETE FROM envelopes WHERE message_id = ? AND transmitted = 0 AND mailbox = ?",
                        [.text(messageId), .int(Int64(MailboxState.open))])
    }

    private static func sosRecord(_ r: SQLiteDatabase.Row) -> SosRecord? {
        guard let text = r.text("state") else { return nil }
        return try? JSONDecoder().decode(SosRecord.self, from: Data(text.utf8))
    }
}
