import Foundation

/// Regeln für Fotos und Sprachnachrichten, die das gefragte eigene Gerät beim Nachladen selbst nicht hatte (UnavailableMedia der
/// App, Mehrgeräte Phase 5b): dauerhaft gemerkt (Spalten unavailable_* von `pair_missing`), damit „Fotos in voller Größe laden“
/// sie nicht nach jedem Neustart wieder zählt und anfragt. Gelegentlich wird es doch wieder versucht ([retryMs]: vielleicht hat
/// das Gerät sie inzwischen nachgeladen) und immer, wenn ein anderes Gerät gefragt wird (etwa nach einem Wechsel des Hauptgeräts).
public enum UnavailableMedia {
    /// So lange nicht noch einmal beim selben Gerät anfragen.
    public static let retryMs: Int64 = 3 * 24 * 3600_000
    /// Höchstens so viele merken (die ältesten fallen heraus).
    public static let maxEntries = 20_000

    /// Bei [asked] gerade nicht zu holen: [device] hatte es seit [since] (eigene Uhr) nicht – nicht zählen, nicht anfragen.
    static func blocked(device: String?, since: Int64, asked: String, now: Int64, retryMs: Int64 = retryMs) -> Bool {
        guard let device, device == asked else { return false }
        return (0..<retryMs).contains(now - since)
    }
}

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

    /// Liegt [id] in [chat] hier nur als Vorschau bzw. ohne Ton?
    func isPairMissing(chat: String, id: String) -> Bool {
        (try? db.query("SELECT 1 AS n FROM pair_missing WHERE chat = ? AND id = ?", [.text(chat), .text(id)]))?.isEmpty == false
    }

    /// Fehlendes zu Nachricht [id] (Chat und Art) – nil, wenn sie hier vollständig ist.
    func pairMissingEntry(_ id: String) -> PairMissing? {
        guard let r = (try? db.query("SELECT chat, kind FROM pair_missing WHERE id = ? LIMIT 1", [.text(id)]))?.first, let chat = r.text("chat") else {
            return nil
        }
        return PairMissing(chat: chat, id: id, kind: Int(r.int("kind")))
    }

    /// Was fehlt (älteste Nachrichten zuletzt: Neues zuerst holen) – ohne Gelöschtes und ohne, was [device] seit weniger als
    /// [retryMs] nicht hatte. Verwaistes fällt dabei weg.
    func pairMissing(device: String?, now: Int64, retryMs: Int64 = UnavailableMedia.retryMs, limit: Int = 10_000) -> [PairMissing] {
        dropOrphanedPairMissing()
        let rows = (try? db.query("""
            SELECT p.chat, p.id, p.kind, p.unavailable_device, p.unavailable_since FROM pair_missing p
            JOIN messages m ON m.chat = p.chat AND m.id = p.id ORDER BY m.sent_at DESC
            """)) ?? []
        var out = [PairMissing]()
        for r in rows {
            guard let chat = r.text("chat"), let id = r.text("id") else { continue }
            if let device, UnavailableMedia.blocked(device: r.text("unavailable_device"), since: r.int("unavailable_since"), asked: device, now: now,
                                                    retryMs: retryMs) { continue }
            out.append(PairMissing(chat: chat, id: id, kind: Int(r.int("kind"))))
            if out.count >= limit { break }
        }
        return out
    }

    /// Wie viel fehlt, ohne was [device] gerade nicht hat (missingFullMedia der App).
    func pairMissingCount(device: String?, now: Int64, retryMs: Int64 = UnavailableMedia.retryMs) -> Int {
        dropOrphanedPairMissing()
        let total = Int((try? db.query("SELECT COUNT(*) AS n FROM pair_missing"))?.first?.int("n") ?? 0)
        guard let device else { return total }
        let blocked = (try? db.query("""
            SELECT COUNT(*) AS n FROM pair_missing WHERE unavailable_device = ? AND ? - unavailable_since >= 0 AND ? - unavailable_since < ?
            """, [.text(device), .int(now), .int(now), .int(retryMs)]))?.first?.int("n") ?? 0
        return max(0, total - Int(blocked))
    }

    /// Nachrichten, die es nicht mehr gibt (oder für alle gelöscht sind), brauchen nichts mehr.
    private func dropOrphanedPairMissing() {
        try? db.execute("DELETE FROM pair_missing WHERE NOT EXISTS (SELECT 1 FROM messages m WHERE m.chat = pair_missing.chat AND m.id = pair_missing.id AND m.deleted = 0)")
    }

    /// [device] hatte diese nicht (UnavailableMedia.add der App); höchstens [UnavailableMedia.maxEntries] bleiben gemerkt – die
    /// ältesten fallen heraus. true = etwas hat sich geändert.
    @discardableResult
    func notePairUnavailable(_ items: [PairMissing], device: String, at: Int64, maxEntries: Int = UnavailableMedia.maxEntries) -> Bool {
        var changed = false
        for m in items {
            try? db.execute("""
                UPDATE pair_missing SET unavailable_device = ?, unavailable_since = ?
                WHERE chat = ? AND id = ? AND NOT (unavailable_device IS ? AND unavailable_since = ?)
                """, [.text(device), .int(at), .text(m.chat), .text(m.id), .text(device), .int(at)])
            if db.changes > 0 { changed = true }
        }
        let count = Int((try? db.query("SELECT COUNT(*) AS n FROM pair_missing WHERE unavailable_device IS NOT NULL"))?.first?.int("n") ?? 0)
        if count > maxEntries {
            try? db.execute("""
                UPDATE pair_missing SET unavailable_device = NULL, unavailable_since = 0 WHERE rowid IN (
                  SELECT rowid FROM pair_missing WHERE unavailable_device IS NOT NULL ORDER BY unavailable_since, rowid LIMIT ?)
                """, [.int(Int64(count - maxEntries))])
            changed = true
        }
        return changed
    }

    /// Aufräumen (UnavailableMedia.prune der App): Was zum erneuten Versuch fällig ist, gilt nicht mehr als „nicht verfügbar“ (was
    /// nicht mehr fehlt, ist mit seiner Zeile schon weg). true = geändert.
    @discardableResult
    func prunePairUnavailable(now: Int64, retryMs: Int64 = UnavailableMedia.retryMs) -> Bool {
        dropOrphanedPairMissing()
        try? db.execute("""
            UPDATE pair_missing SET unavailable_device = NULL, unavailable_since = 0
            WHERE unavailable_device IS NOT NULL AND NOT (? - unavailable_since >= 0 AND ? - unavailable_since < ?)
            """, [.int(now), .int(now), .int(retryMs)])
        return db.changes > 0
    }

    /// Foto in voller Größe statt der Vorschau vom Koppeln (replacePreview der App).
    func replacePairPreview(chat: String, id: String, data: Data, width: Int, height: Int) {
        if (try? db.query("SELECT 1 AS n FROM media WHERE chat = ? AND id = ?", [.text(chat), .text(id)]))?.isEmpty == false {
            try? db.execute("UPDATE media SET data = ? WHERE chat = ? AND id = ?", [.blob(data), .text(chat), .text(id)])
        } else {
            setImage(chat: chat, id: id, data: data, width: width, height: height)
        }
    }

    /// Als Original gesendete Fotos (P2P-Dateien), die hier noch nicht geladen sind – etwa nach dem Koppeln (incompleteImages der
    /// App).
    func incompletePairImages() -> [String] {
        let rows = (try? db.query("""
            SELECT f.file_id FROM files f WHERE f.complete = 0 AND f.mime LIKE 'image/%' AND EXISTS (
              SELECT 1 FROM messages m WHERE m.chat = f.chat AND m.id = f.message_id AND m.deleted = 0
                AND (m.media IS NULL OR json_extract(m.media, '$.viewOnce') IS NULL))
            """)) ?? []
        return rows.compactMap { $0.text("file_id") }
    }

    func pairMissingCount() -> Int {
        Int((try? db.query("SELECT COUNT(*) AS n FROM pair_missing"))?.first?.int("n") ?? 0)
    }
}
