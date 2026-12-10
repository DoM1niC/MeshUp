import Foundation

/// Speicher des Abgleichs eigener Geräte: logische Uhren (own_clocks der App), Zustände noch fehlender Nachrichten
/// (own_pending), Weitergaben des Hauptgeräts an ältere Gegenüber (own_relays) und Bearbeitungszeiten (für den Lückenfüller).
extension Store {
    // ---------------------------------------------------------------- Uhren

    func ownClock(_ item: String) -> Int64? {
        (try? db.query("SELECT at FROM own_clocks WHERE item = ?", [.text(item)]))?.first.map { $0.int("at") }
    }

    func setOwnClocks(_ items: [String], at: Int64) {
        guard !items.isEmpty else { return }
        _ = try? db.transaction {
            for item in items {
                try db.execute("INSERT INTO own_clocks(item, at) VALUES(?, ?) ON CONFLICT(item) DO UPDATE SET at = excluded.at", [.text(item), .int(at)])
            }
        }
    }

    /// Alle Uhren (bzw. die mit [prefix]).
    func ownClocks(prefix: String? = nil) -> [String: Int64] {
        let rows: [SQLiteDatabase.Row]
        if let prefix {
            rows = (try? db.query("SELECT item, at FROM own_clocks WHERE substr(item, 1, ?) = ?", [.int(Int64(prefix.count)), .text(prefix)])) ?? []
        } else {
            rows = (try? db.query("SELECT item, at FROM own_clocks")) ?? []
        }
        var out = [String: Int64]()
        for r in rows {
            if let item = r.text("item") { out[item] = r.int("at") }
        }
        return out
    }

    // ---------------------------------------------------------------- Zustände fehlender Nachrichten

    func addOwnPending(_ messageId: String, kind: Int, recipient: String = "", at: Int64) {
        try? db.execute("INSERT OR REPLACE INTO own_pending(message_id, kind, recipient, at, created_at) VALUES(?, ?, ?, ?, ?)",
                        [.text(messageId), .int(Int64(kind)), .text(recipient), .int(at), .int(Store.now())])
    }

    struct OwnPendingEntry: Equatable {
        var kind: Int
        var recipient: String
        var at: Int64
    }

    func ownPending(_ messageId: String) -> [OwnPendingEntry] {
        ((try? db.query("SELECT kind, recipient, at FROM own_pending WHERE message_id = ?", [.text(messageId)])) ?? []).compactMap { r in
            OwnPendingEntry(kind: Int(r.int("kind")), recipient: r.text("recipient") ?? "", at: r.int("at"))
        }
    }

    /// Hier „für mich“ gelöscht (OwnPending.deleted, so lange wie der Lückenfüller zurückschaut).
    func deletedForMe(_ ids: [String]) -> Set<String> {
        var out = Set<String>()
        for chunk in stride(from: 0, to: ids.count, by: 500).map({ Array(ids[$0..<min($0 + 500, ids.count)]) }) {
            let marks = Array(repeating: "?", count: chunk.count).joined(separator: ",")
            let rows = (try? db.query("SELECT message_id FROM own_pending WHERE kind = ? AND message_id IN (\(marks))",
                                      [.int(Int64(OwnPending.deleted))] + chunk.map { .text($0) })) ?? []
            for r in rows { if let id = r.text("message_id") { out.insert(id) } }
        }
        return out
    }

    /// Angekommen: die übrigen Zustände sind erledigt; „für mich gelöscht“ bleibt (der Lückenfüller fragt danach).
    func clearOwnPending(_ messageId: String) {
        try? db.execute("DELETE FROM own_pending WHERE message_id = ? AND kind != ?", [.text(messageId), .int(Int64(OwnPending.deleted))])
    }

    func pruneOwnPending(now: Int64) {
        try? db.execute("DELETE FROM own_pending WHERE (kind != ? AND created_at < ?) OR created_at < ?",
                        [.int(Int64(OwnPending.deleted)), .int(now - OwnPending.ttlMs), .int(now - OwnPending.deletedTtlMs)])
    }

    // ---------------------------------------------------------------- Weitergaben (Hauptgerät für Zweitgeräte)

    func recordOwnRelay(envelope: String, recipient: String, messageId: String?, origin: String) {
        try? db.execute("INSERT OR REPLACE INTO own_relays(envelope_id, recipient, message_id, origin, created_at) VALUES(?, ?, ?, ?, ?)",
                        [.text(envelope), .text(recipient), messageId.map { .text($0) } ?? .null, .text(origin), .int(Store.now())])
    }

    /// Weitergabe zu Umschlag [envelope] (und gleich vergessen): Empfänger, Nachricht, Gerät, das sie geschickt hat.
    func takeOwnRelay(_ envelope: String) -> (recipient: String, messageId: String?, origin: String)? {
        guard let r = (try? db.query("SELECT recipient, message_id, origin FROM own_relays WHERE envelope_id = ?", [.text(envelope)]))?.first,
              let recipient = r.text("recipient"), let origin = r.text("origin") else { return nil }
        try? db.execute("DELETE FROM own_relays WHERE envelope_id = ?", [.text(envelope)])
        return (recipient, r.text("message_id"), origin)
    }

    func pruneOwnRelays(now: Int64) {
        try? db.execute("DELETE FROM own_relays WHERE created_at < ?", [.int(now - Envelope.ttlMs)])
    }

    // ---------------------------------------------------------------- Nachrichten

    /// Chat einer Nachricht (IDs sind über alle Chats eindeutig genug – wie die App).
    func chatOfMessage(_ id: String) -> String? {
        (try? db.query("SELECT chat FROM messages WHERE id = ? LIMIT 1", [.text(id)]))?.first?.text("chat")
    }

    /// Eingehende [ids] in [chat] als gelesen; liefert, was sich geändert hat.
    func markReadIds(chat: String, ids: [String]) -> [String] {
        var changed = [String]()
        for id in ids {
            guard let m = message(id, chat: chat), !m.outgoing, !m.read else { continue }
            try? db.execute("UPDATE messages SET read = 1 WHERE chat = ? AND id = ?", [.text(chat), .text(id)])
            changed.append(id)
        }
        return changed
    }

    /// Eigene Nachricht anderswo bearbeitet.
    func editOwnMessage(chat: String, id: String, text: String) {
        try? db.execute("UPDATE messages SET text = ?, edited = 1 WHERE chat = ? AND id = ? AND outgoing = 1 AND deleted = 0", [.text(text), .text(chat), .text(id)])
    }

    /// Zeit der letzten Bearbeitung (für den Zustand im Lückenfüller; 0 = nie bzw. unbekannt).
    func editedAt(_ id: String) -> Int64 {
        (try? db.query("SELECT at FROM own_edits WHERE message_id = ?", [.text(id)]))?.first.map { $0.int("at") } ?? 0
    }

    func noteEdited(_ id: String, at: Int64) {
        try? db.execute("INSERT INTO own_edits(message_id, at) VALUES(?, ?) ON CONFLICT(message_id) DO UPDATE SET at = max(at, excluded.at)",
                        [.text(id), .int(at)])
    }

    /// Eigene bzw. fremde Nachrichten bis [cutoff] (Empfangszeit hier) entfernen – „Chat leeren“ von einem anderen Gerät.
    func clearMessages(chat: String, upTo cutoff: Int64) -> [String] {
        let ids = ((try? db.query("SELECT id FROM messages WHERE chat = ? AND received_at <= ?", [.text(chat), .int(cutoff)])) ?? []).compactMap { $0.text("id") }
        try? db.execute("DELETE FROM messages WHERE chat = ? AND received_at <= ?", [.text(chat), .int(cutoff)])
        return ids
    }
}

/// own_clocks über den Store (OwnClocks für OwnStateRules und OwnEvents).
final class StoreOwnClocks: OwnClocks {
    let store: Store

    init(_ store: Store) { self.store = store }

    func clock(_ item: String) -> Int64? { store.ownClock(item) }
    func setClocks(_ items: [String], at: Int64) { store.setOwnClocks(items, at: at) }
}

extension Store {
    /// Original einer Rundnachricht zur Kopie [id] in [chat] (nil = keine Kopie).
    func broadcastMaster(chat: String, id: String) -> String? {
        guard let master = (try? db.query("SELECT bc_id FROM messages WHERE chat = ? AND id = ?", [.text(chat), .text(id)]))?.first?.text("bc_id"),
              master != id else { return nil }
        return master
    }

    /// Verweis einer Kopie auf ihr Original samt Liste (Own.broadcast) – nil, wenn [id] keine Kopie ist.
    func broadcastRef(chat: String, id: String) -> OwnPayload.BroadcastRef? {
        guard let master = broadcastMaster(chat: chat, id: id),
              let list = (try? db.query("SELECT chat FROM messages WHERE id = ? AND bc_id = ? LIMIT 1", [.text(master), .text(master)]))?.first?.text("chat"),
              list.hasPrefix(BroadcastRules.idPrefix) else { return nil }
        return OwnPayload.BroadcastRef(list: String(list.dropFirst(BroadcastRules.idPrefix.count)), master: master)
    }
}

extension Store {
    /// Anrufliste bis [upTo] (Beginn) geleert – auf einem anderen eigenen Gerät; ältere kommen nicht zurück.
    func clearCalls(upTo: Int64) {
        guard upTo > 0 else { return }
        try? db.transaction {
            try db.execute("DELETE FROM calls WHERE started_at <= ?", [.int(upTo)])
            try db.execute("""
                INSERT INTO call_deletions(id, at) VALUES(?, ?)
                ON CONFLICT(id) DO UPDATE SET at = MAX(at, excluded.at)
                """, [.text(Store.allCallsDeleted), .int(upTo)])
        }
    }

    /// Bis wann die ganze Anrufliste gelöscht ist (0 = nie).
    func callsClearedUpTo() -> Int64 {
        (try? db.query("SELECT at FROM call_deletions WHERE id = ?", [.text(Store.allCallsDeleted)]))?.first.map { $0.int("at") } ?? 0
    }
}

extension Store {
    /// Zeile für den Vergleich des Lückenfüllers (OwnGapStore.entries): ohne Hinweise, ohne Abgelaufenes.
    struct GapRow {
        var id: String
        var chat: String
        var sentAt: Int64
        var outgoing: Bool
        var deleted: Bool
        var read: Bool
        var status: MessageStatus
        var hasImage: Bool
        var hasPoll: Bool
        var media: MessageMedia?
        var editedAt: Int64
    }

    /// Nachrichten, gesendet (laut Absender) zwischen [from] und [to]; Chats filtert der Aufrufer.
    func gapRows(from: Int64, to: Int64, now: Int64) -> [GapRow] {
        let rows = (try? db.query("""
            SELECT m.id, m.chat, m.sent_at, m.outgoing, m.deleted, m.read, m.status, m.has_image, m.poll IS NOT NULL AS has_poll, m.media,
                   COALESCE(e.at, 0) AS edited_at
            FROM messages m LEFT JOIN own_edits e ON e.message_id = m.id
            WHERE m.sent_at BETWEEN ? AND ? AND m.kind != ? AND (m.expires_at = 0 OR m.expires_at > ?)
            """, [.int(from), .int(to), .int(Int64(MessageKind.system.rawValue)), .int(now)])) ?? []
        let decoder = JSONDecoder()
        return rows.compactMap { r in
            guard let id = r.text("id"), let chat = r.text("chat") else { return nil }
            return GapRow(id: id, chat: chat, sentAt: r.int("sent_at"), outgoing: r.bool("outgoing"), deleted: r.bool("deleted"), read: r.bool("read"),
                          status: MessageStatus(rawValue: Int(r.int("status"))) ?? .pending, hasImage: r.bool("has_image"), hasPoll: r.bool("has_poll"),
                          media: r.text("media").flatMap { try? decoder.decode(MessageMedia.self, from: Data($0.utf8)) }, editedAt: r.int("edited_at"))
        }
    }
}
