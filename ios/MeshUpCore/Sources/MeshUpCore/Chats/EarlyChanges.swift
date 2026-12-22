import Foundation

/// „Für alle gelöscht“, Bearbeitungen und Endstände von Umfragen, die vor ihrer Nachricht ankommen (data.PendingChanges und
/// data.PendingPollCloses der App) – etwa wenn die Nachricht über einen Umweg (Weiterreichen, Postfach) kommt, die Änderung aber
/// direkt. Verworfen erschiene eine gelöschte Nachricht danach doch noch, eine bearbeitete bliebe in der alten Fassung. Gemerkt
/// wird höchstens [maxAgeMs] lang und höchstens [maxEntries] Stück, davon [maxPerSender] je Absender (die ältesten fallen zuerst
/// heraus); Endstände zählen für sich ([maxPollCloses]).
///
/// Gilt nur für Nachrichten desselben Absenders. Eine Löschung bleibt gemerkt, auch wenn die Nachricht schon einmal kam: Sie kann auf
/// mehreren Wegen eintreffen. Bearbeitung und Endstand gelten einmal; je Nachricht zählt die Bearbeitung mit dem neuesten Zeitpunkt.
/// Die App legt es in kleinen Dateien ab, iOS in der Datenbank – der Umschlag ist quittiert, er kommt nicht noch einmal.
enum EarlyChanges {
    /// So lange kann eine Nachricht unterwegs sein.
    static let maxAgeMs = Envelope.ttlMs
    static let maxEntries = 2_000
    static let maxPerSender = 400
    static let maxPollCloses = 100

    enum Kind: Int64 {
        case deleted = 0, edit = 1, pollClose = 2
    }
}

extension Store {
    static let earlyMigrations: [(name: String, statements: [String])] = [
        (name: "early-1", statements: [
            """
            CREATE TABLE IF NOT EXISTS early_changes(
              seq INTEGER PRIMARY KEY AUTOINCREMENT, sender TEXT NOT NULL, message_id TEXT NOT NULL, kind INTEGER NOT NULL,
              payload BLOB, edited_at INTEGER NOT NULL DEFAULT 0, received_at INTEGER NOT NULL, UNIQUE(sender, message_id, kind))
            """,
        ]),
    ]

    /// [ids] von [sender] sind gelöscht, bevor sie hier ankamen. Bearbeitungen dazu sind damit hinfällig.
    func addEarlyDeletes(sender: String, ids: [String], now: Int64 = Store.now(), maxEntries: Int = EarlyChanges.maxEntries,
                         maxPerSender: Int = EarlyChanges.maxPerSender) throws {
        guard !ids.isEmpty else { return }
        try db.transaction {
            try pruneEarly(now)
            for id in ids {
                try db.execute("DELETE FROM early_changes WHERE sender = ? AND message_id = ? AND kind IN (0, 1)", [.text(sender), .text(id)])
                try putEarly(.deleted, sender: sender, id: id, payload: nil, editedAt: 0, now: now)
            }
            try limitEarly(sender: sender, maxEntries: maxEntries, maxPerSender: maxPerSender)
        }
    }

    /// Bearbeitung [edit] kam vor ihrer Nachricht. false = nicht gemerkt (schon gelöscht oder eine neuere wartet schon).
    @discardableResult
    func addEarlyEdit(sender: String, _ edit: Payload, now: Int64 = Store.now(), maxEntries: Int = EarlyChanges.maxEntries,
                      maxPerSender: Int = EarlyChanges.maxPerSender) throws -> Bool {
        guard case .edit(let id, _, let editedAt, _) = edit else { return false }
        let payload = try edit.encode()
        return try db.transaction {
            try pruneEarly(now)
            let known = try db.query("SELECT kind, edited_at FROM early_changes WHERE sender = ? AND message_id = ? AND kind IN (0, 1)", [.text(sender), .text(id)])
            if known.contains(where: { $0.int("kind") == EarlyChanges.Kind.deleted.rawValue || $0.int("edited_at") >= editedAt }) { return false }
            try putEarly(.edit, sender: sender, id: id, payload: payload, editedAt: editedAt, now: now)
            try limitEarly(sender: sender, maxEntries: maxEntries, maxPerSender: maxPerSender)
            return true
        }
    }

    /// Endstand [close] kam vor seiner Umfrage; ein früherer derselben Umfrage vom selben Absender wird ersetzt.
    func addEarlyPollClose(sender: String, _ close: Payload, now: Int64 = Store.now(), maxEntries: Int = EarlyChanges.maxPollCloses) throws {
        guard case .pollClose(let id, _, _, _) = close else { return }
        let payload = try close.encode()
        try db.transaction {
            try pruneEarly(now)
            try putEarly(.pollClose, sender: sender, id: id, payload: payload, editedAt: 0, now: now)
            try db.execute("DELETE FROM early_changes WHERE kind = 2 AND seq NOT IN (SELECT seq FROM early_changes WHERE kind = 2 ORDER BY seq DESC LIMIT ?)",
                           [.int(Int64(maxEntries))])
        }
    }

    /// Hat [sender] seine Nachricht [id] schon gelöscht? Bleibt gemerkt.
    func earlyDeleted(sender: String, id: String, now: Int64 = Store.now()) -> Bool {
        (try? db.query("SELECT 1 AS n FROM early_changes WHERE sender = ? AND message_id = ? AND kind = 0 AND received_at >= ?",
                       [.text(sender), .text(id), .int(now - EarlyChanges.maxAgeMs)]))?.isEmpty == false
    }

    /// Bearbeitung und Endstand der eben eingetroffenen Nachricht [id] von [sender] herausnehmen – leer, wenn nichts wartet.
    func takeEarly(sender: String, id: String, now: Int64 = Store.now()) -> [Payload] {
        let rows = (try? db.query("SELECT payload FROM early_changes WHERE sender = ? AND message_id = ? AND kind IN (1, 2) AND received_at >= ? ORDER BY kind",
                                  [.text(sender), .text(id), .int(now - EarlyChanges.maxAgeMs)])) ?? []
        guard !rows.isEmpty else { return [] }
        try? db.execute("DELETE FROM early_changes WHERE sender = ? AND message_id = ? AND kind IN (1, 2)", [.text(sender), .text(id)])
        return rows.compactMap { $0.blob("payload").flatMap { try? Payload.decode($0) } }
    }

    private func putEarly(_ kind: EarlyChanges.Kind, sender: String, id: String, payload: Data?, editedAt: Int64, now: Int64) throws {
        try db.execute("INSERT OR REPLACE INTO early_changes(sender, message_id, kind, payload, edited_at, received_at) VALUES(?, ?, ?, ?, ?, ?)",
                       [.text(sender), .text(id), .int(kind.rawValue), payload.map { .blob($0) } ?? .null, .int(editedAt), .int(now)])
    }

    private func pruneEarly(_ now: Int64) throws {
        try db.execute("DELETE FROM early_changes WHERE received_at < ?", [.int(now - EarlyChanges.maxAgeMs)])
    }

    /// Je Absender und zusammen begrenzt – sonst verdrängte einer, der Unsinn schickt, alle anderen.
    private func limitEarly(sender: String, maxEntries: Int, maxPerSender: Int) throws {
        try db.execute("""
            DELETE FROM early_changes WHERE kind IN (0, 1) AND sender = ?
              AND seq NOT IN (SELECT seq FROM early_changes WHERE kind IN (0, 1) AND sender = ? ORDER BY seq DESC LIMIT ?)
            """, [.text(sender), .text(sender), .int(Int64(maxPerSender))])
        try db.execute("""
            DELETE FROM early_changes WHERE kind IN (0, 1)
              AND seq NOT IN (SELECT seq FROM early_changes WHERE kind IN (0, 1) ORDER BY seq DESC LIMIT ?)
            """, [.int(Int64(maxEntries))])
    }
}

extension Messenger {
    /// So viele Stimmen nimmt ein Endstand mit (MAX_POLL_VOTES der App).
    static let maxPollVotes = 4096

    /// Von [sender] gelöscht, aber in keinem Chat da: merken ([EarlyChanges]).
    func rememberEarlyDeletes(_ sender: String, _ ids: [String]) throws {
        let early = ids.filter { $0.range(of: Messenger.groupMessageIdPattern, options: .regularExpression) != nil && store.message($0, chat: sender) == nil }
        try store.addEarlyDeletes(sender: sender, ids: early)
    }

    /// Bearbeitung einer Nachricht, die noch nirgends da ist: merken und anwenden, sobald sie kommt ([applyEarly]).
    func rememberEarlyEdit(_ sender: String, _ edit: Payload) throws {
        guard case .edit(let id, let text, _, _) = edit, id.range(of: Messenger.groupMessageIdPattern, options: .regularExpression) != nil,
              text.utf16.count <= Messenger.maxText, store.message(id, chat: sender) == nil, store.groupMessages(id: id).isEmpty else { return }
        try store.addEarlyEdit(sender: sender, edit)
    }

    /// Endstand einer Umfrage, die noch nicht da ist.
    func rememberEarlyPollClose(_ sender: String, _ close: Payload) throws {
        guard case .pollClose(let id, _, _, let votes) = close, id.range(of: Messenger.groupMessageIdPattern, options: .regularExpression) != nil,
              votes.count <= Messenger.maxPollVotes else { return }
        try store.addEarlyPollClose(sender: sender, close)
        log.info("Endstand einer Umfrage vor der Umfrage angekommen – gemerkt")
    }

    /// Was zur eben gespeicherten Nachricht [id] von [sender] schon vorher kam, gilt jetzt – mit denselben Prüfungen wie sonst.
    /// Liefert den Text, wenn er dadurch ein anderer ist (für die Benachrichtigung).
    func applyEarly(_ sender: String, id: String, stored: String, chat: String, me: String? = nil) async throws -> String? {
        let early = store.takeEarly(sender: sender, id: id)
        guard !early.isEmpty else { return nil }
        let before = store.message(stored, chat: chat)?.text
        for p in early {
            if isGroupChat(chat) { _ = try await groupContent(sender, p, me: me) } else { try directChange(sender, p) }
        }
        let after = store.message(stored, chat: chat)?.text
        return after == before ? nil : after
    }
}
