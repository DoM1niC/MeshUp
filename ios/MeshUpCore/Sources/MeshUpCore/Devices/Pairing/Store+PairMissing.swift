import Foundation

/// Fotos und Sprachnachrichten, die ein Zweitgerät nur als Vorschau bzw. ohne Ton hat (Kopplung mit „Texte und
/// Vorschaubildern“, missingFullMedia der App) – und welches eigene Gerät sie beim Nachladen nicht hatte (UnavailableMedia der
/// App, Tabelle pair_missing).
extension Store {
    struct PairMissing: Equatable, Sendable {
        var chat: String
        var id: String
        var kind: Int
    }

    /// Nachricht [id] in [chat] hat ihr Medium hier noch nicht in voller Größe.
    func notePairMissing(chat: String, id: String, kind: Int, at: Int64) {
        try? db.execute("INSERT OR IGNORE INTO pair_missing(chat, id, kind, at) VALUES(?, ?, ?, ?)",
                        [.text(chat), .text(id), .int(Int64(kind)), .int(at)])
    }

    /// Medium ist jetzt da (oder die Nachricht weg).
    func clearPairMissing(chat: String, id: String) {
        try? db.execute("DELETE FROM pair_missing WHERE chat = ? AND id = ?", [.text(chat), .text(id)])
    }

    /// Was fehlt (älteste Nachrichten zuletzt: Neues zuerst holen) – ohne Gelöschtes und ohne, was [device] seit weniger als
    /// [retryMs] nicht hatte. Verwaistes fällt dabei weg.
    func pairMissing(device: String?, now: Int64, retryMs: Int64, limit: Int = 10_000) -> [PairMissing] {
        try? db.execute("DELETE FROM pair_missing WHERE NOT EXISTS (SELECT 1 FROM messages m WHERE m.chat = pair_missing.chat AND m.id = pair_missing.id AND m.deleted = 0)")
        let rows = (try? db.query("""
            SELECT p.chat, p.id, p.kind, p.unavailable_device, p.unavailable_since FROM pair_missing p
            JOIN messages m ON m.chat = p.chat AND m.id = p.id ORDER BY m.sent_at DESC LIMIT ?
            """, [.int(Int64(limit))])) ?? []
        return rows.compactMap { r in
            guard let chat = r.text("chat"), let id = r.text("id") else { return nil }
            if let device, r.text("unavailable_device") == device, (0..<retryMs).contains(now - r.int("unavailable_since")) { return nil }
            return PairMissing(chat: chat, id: id, kind: Int(r.int("kind")))
        }
    }

    /// [device] hatte diese nicht (UnavailableMedia.add der App).
    func notePairUnavailable(_ items: [PairMissing], device: String, at: Int64) {
        for m in items {
            try? db.execute("UPDATE pair_missing SET unavailable_device = ?, unavailable_since = ? WHERE chat = ? AND id = ?",
                            [.text(device), .int(at), .text(m.chat), .text(m.id)])
        }
    }

    func pairMissingCount() -> Int {
        Int((try? db.query("SELECT COUNT(*) AS n FROM pair_missing"))?.first?.int("n") ?? 0)
    }
}
