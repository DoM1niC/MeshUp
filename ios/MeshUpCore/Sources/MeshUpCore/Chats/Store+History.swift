import Foundation

/// Verlauf in Stücken (ChatViewModel der App: PAGE, ensureLoaded, search, oldestUnreadId): Der Chat lädt die neuesten Nachrichten und
/// beim Hochscrollen ältere dazu; Sprünge und Suche reichen über das Geladene hinaus.
extension Store {
    private static let alive = "(expires_at = 0 OR expires_at > ?)"

    /// Wie viele Nachrichten des Chats neuer sind als [id] (0 = die neueste); nil = gibt es dort nicht (mehr).
    public func position(of id: String, chat: String, now: Int64 = Store.now()) -> Int? {
        guard let r = (try? db.query("SELECT rowid AS seq, received_at FROM messages WHERE chat = ? AND id = ? AND \(Store.alive)",
                                     [.text(chat), .text(id), .int(now)]))?.first else { return nil }
        let at = r.int("received_at")
        return (try? db.query("""
            SELECT COUNT(*) AS n FROM messages WHERE chat = ? AND \(Store.alive) AND (received_at > ? OR (received_at = ? AND rowid > ?))
            """, [.text(chat), .int(now), .int(at), .int(at), .int(r.int("seq"))]))?.first.map { Int($0.int("n")) }
    }

    /// Ungelesene der Haupt-Timeline (ohne Thread-Antworten und Hinweise): Anzahl und die älteste – für den Trenner beim Öffnen.
    public func unreadInMain(chat: String, now: Int64 = Store.now()) -> (count: Int, oldest: String)? {
        let rows = (try? db.query("""
            SELECT id FROM messages WHERE chat = ? AND outgoing = 0 AND read = 0 AND kind != 1 AND (thread IS NULL OR thread = id) AND \(Store.alive)
            ORDER BY received_at, rowid
            """, [.text(chat), .int(now)])) ?? []
        return rows.first.map { (rows.count, $0.text("id") ?? "") }
    }

    /// Alle Absender im Chat (Gruppen, Netz-Gruppen) – auch aus dem nicht geladenen Verlauf.
    func senders(chat: String) -> Set<String> {
        Set(((try? db.query("SELECT DISTINCT sender FROM messages WHERE chat = ? AND sender IS NOT NULL", [.text(chat)])) ?? []).compactMap { $0.text("sender") })
    }

    /// Einzelne Nachrichten eines Chats (etwa Zitiertes, das älter ist als der geladene Verlauf).
    public func messages(chat: String, ids: [String], now: Int64 = Store.now()) -> [ChatMessage] {
        ids.compactMap { message($0, chat: chat) }.filter { $0.expiresAt == 0 || $0.expiresAt > now }
    }

    /// Treffer der Textsuche, neueste zuerst: Groß und klein egal (auch Umlaute), mit und ohne Markierungen der Formatierung
    /// („fett kursiv“ findet „*fett* _kursiv_“). [where] wählt die Nachrichten.
    func textHits(_ query: String, where filter: String, _ params: [V], limit: Int) -> [(chat: String, id: String)] {
        let q = query.trimmingCharacters(in: .whitespaces)
        guard !q.isEmpty else { return [] }
        // Vorauswahl in der Datenbank (looseLikePattern der App); genau prüft TextFormat.matches.
        let rows = (try? db.query("""
            SELECT id, chat, text FROM messages WHERE deleted = 0 AND kind != 1 AND \(Store.alive) AND text LIKE ? ESCAPE '\\' AND \(filter)
            ORDER BY received_at DESC, rowid DESC
            """, [.int(Store.now()), .text(Store.loosePattern(q))] + params)) ?? []
        var out = [(chat: String, id: String)]()
        for r in rows where TextFormat.matches(r.text("text") ?? "", q) {
            out.append((r.text("chat") ?? "", r.text("id") ?? ""))
            if out.count >= limit { break }
        }
        return out
    }

    /// Die Zeichen des Suchtexts in dieser Reihenfolge, dazwischen beliebiges. Andere als ASCII fehlen: LIKE kennt bei ihnen kein Groß
    /// und Klein („ü“ fände „Ü“ nicht).
    static func loosePattern(_ query: String) -> String {
        let plain = TextFormat.searchable(query).trimmingCharacters(in: .whitespaces)
        let parts = (plain.isEmpty ? query : plain).unicodeScalars.filter(\.isASCII).map { c -> String in
            ["%", "_", "\\"].contains(c) ? "\\\(c)" : String(c)
        }
        return "%" + parts.map { $0 + "%" }.joined()
    }

    /// Suche in einem Chat: IDs, neueste zuerst – in der Haupt-Timeline bzw. in einem Thread ([thread]), wie der Chat sie zeigt.
    public func searchIds(_ query: String, chat: String, thread: String? = nil, limit: Int = 1000) -> [String] {
        let hits = thread.map { textHits(query, where: "chat = ? AND (thread = ? OR id = ?)", [.text(chat), .text($0), .text($0)], limit: limit) }
            ?? textHits(query, where: "chat = ? AND (thread IS NULL OR thread = id)", [.text(chat)], limit: limit)
        return hits.map(\.id)
    }
}
