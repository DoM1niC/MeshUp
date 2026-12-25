import Foundation

/// Lokale Speicherung in SQLite: Kontakte, Nachrichten, Umschläge (eigene, bis zur Quittung), Grabsteine (schon empfangene
/// Umschläge, gegen Doppeltes) und Einstellungen. Entspricht den Room-Tabellen contacts, messages, envelopes, tombstones der App
/// – im Umfang des MVP. Thread-sicher; jede Methode ist eine kurze Abfrage.
public final class Store: @unchecked Sendable {
    typealias V = SQLiteDatabase.Value
    let db: SQLiteDatabase
    private static let schemaVersion = 3

    /// [path] = nil: nur im Speicher (Tests).
    public init(path: String?) throws {
        db = try SQLiteDatabase(path: path)
        try migrate()
        try migrateFeatures(Store.featureMigrations)
    }

    /// Tabellen und Spalten weiterer Funktionen (Gruppen, Medien, Status …) als benannte Schritte statt einer fortlaufenden
    /// Nummer: unabhängig entwickelte Funktionen kommen sich so nicht in die Quere. Jeder Schritt läuft genau einmal, in einer
    /// Transaktion; die Reihenfolge der Liste gilt. Jede Funktion legt ihre Schritte in ihrer eigenen Datei ab
    /// (extension Store { static let …Migrations }); hier stehen sie nur aneinandergereiht.
    static var featureMigrations: [(name: String, statements: [String])] {
        groupMigrations + mediaMigrations + statusMigrations + callMigrations + deviceMigrations + communityMigrations + peerNodeMigrations
            + feedMigrations + netMigrations + chatMigrations + chatDeleteMigrations + earlyMigrations + relayMigrations
    }

    func migrateFeatures(_ steps: [(name: String, statements: [String])]) throws {
        try db.execute("CREATE TABLE IF NOT EXISTS migrations(name TEXT PRIMARY KEY, at INTEGER NOT NULL)")
        let done = Set(try db.query("SELECT name FROM migrations").compactMap { $0.text("name") })
        for step in steps where !done.contains(step.name) {
            try db.transaction {
                for sql in step.statements { try db.execute(sql) }
                try db.execute("INSERT INTO migrations(name, at) VALUES(?, ?)", [.text(step.name), .int(Store.now())])
            }
        }
    }

    private func migrate() throws {
        let version = try db.query("PRAGMA user_version").first?.int("user_version") ?? 0
        guard version < Store.schemaVersion else { return }
        try db.transaction {
            try db.execute("""
                CREATE TABLE IF NOT EXISTS contacts(
                  key TEXT PRIMARY KEY, name TEXT NOT NULL DEFAULT '', alias TEXT, saved INTEGER NOT NULL DEFAULT 0,
                  blocked INTEGER NOT NULL DEFAULT 0, verified INTEGER NOT NULL DEFAULT 0, nodes TEXT NOT NULL DEFAULT '',
                  mailboxes BLOB, profile_version INTEGER NOT NULL DEFAULT 0, profile_sent_version INTEGER NOT NULL DEFAULT 0,
                  last_seen INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL)
                """)
            try db.execute("""
                CREATE TABLE IF NOT EXISTS messages(
                  id TEXT NOT NULL, chat TEXT NOT NULL, outgoing INTEGER NOT NULL, kind INTEGER NOT NULL, text TEXT NOT NULL,
                  sent_at INTEGER NOT NULL, received_at INTEGER NOT NULL, status INTEGER NOT NULL, read INTEGER NOT NULL DEFAULT 0,
                  reply_to TEXT, expires_at INTEGER NOT NULL DEFAULT 0, edited INTEGER NOT NULL DEFAULT 0, deleted INTEGER NOT NULL DEFAULT 0,
                  PRIMARY KEY(chat, id))
                """)
            try db.execute("CREATE INDEX IF NOT EXISTS messages_chat_time ON messages(chat, received_at)")
            try db.execute("""
                CREATE TABLE IF NOT EXISTS envelopes(
                  id TEXT PRIMARY KEY, tag TEXT NOT NULL, ack_hash TEXT NOT NULL, created_at INTEGER NOT NULL, expires_at INTEGER NOT NULL,
                  hops INTEGER NOT NULL, data BLOB NOT NULL, recipient TEXT NOT NULL, message_id TEXT, stored_at INTEGER NOT NULL,
                  transmitted INTEGER NOT NULL DEFAULT 0, mailbox INTEGER NOT NULL DEFAULT 0)
                """)
            try db.execute("CREATE INDEX IF NOT EXISTS envelopes_tag ON envelopes(tag)")
            try db.execute("""
                CREATE TABLE IF NOT EXISTS tombstones(
                  id TEXT PRIMARY KEY, ack_secret BLOB, received_at INTEGER NOT NULL, expires_at INTEGER NOT NULL)
                """)
            try db.execute("CREATE TABLE IF NOT EXISTS settings(key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            if version < 2 {
                // Phase 1: Reaktionen, Umfragen, Linkvorschau, Threads, Weitergeleitet, Angepinnt; Chat-Einstellungen; Geplantes.
                for column in ["reactions TEXT", "poll TEXT", "votes TEXT", "poll_closed INTEGER NOT NULL DEFAULT 0", "link TEXT", "thread TEXT",
                               "forwarded INTEGER NOT NULL DEFAULT 0", "pinned_until INTEGER NOT NULL DEFAULT 0"] {
                    try db.execute("ALTER TABLE messages ADD COLUMN \(column)")
                }
                try db.execute("""
                    CREATE TABLE IF NOT EXISTS chats(
                      chat TEXT PRIMARY KEY, pinned INTEGER NOT NULL DEFAULT 0, archived INTEGER NOT NULL DEFAULT 0,
                      muted_until INTEGER NOT NULL DEFAULT 0, draft TEXT NOT NULL DEFAULT '', disappearing_ms INTEGER NOT NULL DEFAULT 0,
                      timer_at INTEGER NOT NULL DEFAULT 0)
                    """)
                try db.execute("CREATE TABLE IF NOT EXISTS scheduled(id TEXT PRIMARY KEY, chat TEXT NOT NULL, text TEXT NOT NULL, send_at INTEGER NOT NULL)")
            }
            if version < 3 {
                // Phase 2: Fotos (Bytes getrennt, damit Listen schnell bleiben).
                for column in ["has_image INTEGER NOT NULL DEFAULT 0", "image_width INTEGER NOT NULL DEFAULT 0", "image_height INTEGER NOT NULL DEFAULT 0"] {
                    try db.execute("ALTER TABLE messages ADD COLUMN \(column)")
                }
                try db.execute("CREATE TABLE IF NOT EXISTS media(chat TEXT NOT NULL, id TEXT NOT NULL, data BLOB NOT NULL, PRIMARY KEY(chat, id))")
            }
            try db.execute("PRAGMA user_version = \(Store.schemaVersion)")
        }
    }

    /// Foto einer Nachricht speichern bzw. lesen.
    public func setImage(chat: String, id: String, data: Data, width: Int, height: Int) {
        try? db.execute("INSERT OR REPLACE INTO media(chat, id, data) VALUES(?, ?, ?)", [.text(chat), .text(id), .blob(data)])
        try? db.execute("UPDATE messages SET has_image = 1, image_width = ?, image_height = ? WHERE chat = ? AND id = ?",
                        [.int(Int64(width)), .int(Int64(height)), .text(chat), .text(id)])
    }

    public func image(chat: String, id: String) -> Data? {
        // Kopie einer Rundnachricht: Bytes liegen beim Original (Store+Broadcast).
        (try? db.query("SELECT data FROM media WHERE chat = ? AND id = ?", [.text(chat), .text(id)]))?.first?.blob("data") ?? broadcastImage(chat: chat, id: id)
    }

    // ---------------------------------------------------------------- Einstellungen

    public func setting(_ key: String) -> String? {
        (try? db.query("SELECT value FROM settings WHERE key = ?", [.text(key)]))?.first?.text("value")
    }

    public func setSetting(_ key: String, _ value: String?) {
        if let value {
            try? db.execute("INSERT INTO settings(key, value) VALUES(?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value", [.text(key), .text(value)])
        } else {
            try? db.execute("DELETE FROM settings WHERE key = ?", [.text(key)])
        }
    }

    // ---------------------------------------------------------------- Kontakte

    public func contact(_ key: String) -> Contact? {
        (try? db.query("SELECT * FROM contacts WHERE key = ?", [.text(key)]))?.first.map(Store.contact)
    }

    public func contacts() -> [Contact] {
        ((try? db.query("SELECT * FROM contacts ORDER BY created_at")) ?? []).map(Store.contact)
    }

    public func upsert(_ c: Contact) {
        let mailboxes = (try? JSONEncoder().encode(c.mailboxes)) ?? Data()
        try? db.execute("""
            INSERT INTO contacts(key, name, alias, saved, blocked, verified, nodes, mailboxes, profile_version, profile_sent_version,
                                 last_seen, created_at)
            VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(key) DO UPDATE SET name = excluded.name, alias = excluded.alias, saved = excluded.saved,
              blocked = excluded.blocked, verified = excluded.verified, nodes = excluded.nodes, mailboxes = excluded.mailboxes,
              profile_version = excluded.profile_version, profile_sent_version = excluded.profile_sent_version,
              last_seen = excluded.last_seen
            """, [
                .text(c.key), .text(c.name), .optionalText(c.alias), .bool(c.saved), .bool(c.blocked), .bool(c.verified),
                .text(c.nodes.joined(separator: ",")), .blob(mailboxes), .int(c.profileVersion), .int(c.profileSentVersion),
                .int(c.lastSeen), .int(c.createdAt),
            ])
    }

    private static func contact(_ r: SQLiteDatabase.Row) -> Contact {
        var c = Contact(key: r.text("key") ?? "", name: r.text("name") ?? "", saved: r.bool("saved"), createdAt: r.int("created_at"))
        c.alias = r.text("alias")
        c.blocked = r.bool("blocked")
        c.verified = r.bool("verified")
        c.nodes = (r.text("nodes") ?? "").split(separator: ",").map(String.init)
        c.mailboxes = r.blob("mailboxes").flatMap { try? JSONDecoder().decode([MailboxHint].self, from: $0) } ?? []
        c.profileVersion = r.int("profile_version")
        c.profileSentVersion = r.int("profile_sent_version")
        c.lastSeen = r.int("last_seen")
        return c
    }

    // ---------------------------------------------------------------- Nachrichten

    /// false = gab es schon (gleiche ID im selben Chat) oder ließ sich nicht speichern.
    @discardableResult
    public func insert(_ m: ChatMessage) -> Bool { (try? insertNew(m)) ?? false }

    /// Wie insert, wirft aber, wenn die Datenbank nicht schreiben konnte (voll, gesperrt): Eingehendes darf dann nicht quittiert
    /// werden – der Absender löschte es, und die Nachricht wäre weg. false = gab es schon.
    func insertNew(_ m: ChatMessage) throws -> Bool {
        try db.update("""
            INSERT OR IGNORE INTO messages(id, chat, outgoing, kind, text, sent_at, received_at, status, read, reply_to, expires_at, edited, deleted, sender)
            VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """, [
                .text(m.id), .text(m.chat), .bool(m.outgoing), .int(Int64(m.kind.rawValue)), .text(m.text), .int(m.sentAt),
                .int(m.receivedAt), .int(Int64(m.status.rawValue)), .bool(m.read), .optionalText(m.replyTo), .int(m.expiresAt),
                .bool(m.edited), .bool(m.deleted), .optionalText(m.sender),
            ]) > 0
    }

    public func message(_ id: String, chat: String) -> ChatMessage? {
        (try? db.query("SELECT * FROM messages WHERE chat = ? AND id = ?", [.text(chat), .text(id)]))?.first.map(Store.message)
    }

    /// Verlauf eines Chats, älteste zuerst; abgelaufene selbstlöschende fehlen.
    public func messages(chat: String, now: Int64 = Store.now(), limit: Int = 500) -> [ChatMessage] {
        let rows = (try? db.query("""
            SELECT * FROM (SELECT rowid AS seq, * FROM messages WHERE chat = ? AND (expires_at = 0 OR expires_at > ?)
                           ORDER BY received_at DESC, seq DESC LIMIT ?) ORDER BY received_at, seq
            """, [.text(chat), .int(now), .int(Int64(limit))])) ?? []
        return rows.map(Store.message)
    }

    /// [list] in der Reihenfolge des Chats (wie messages(chat:)): nach Ankunft, bei gleicher Millisekunde wie eingefügt – die Teile
    /// eines Albums und der Text danach kommen oft zusammen an. Was es nicht mehr gibt, steht hinten.
    func inChatOrder(_ list: [ChatMessage]) -> [ChatMessage] {
        list.enumerated().map { i, m -> (ChatMessage, (Int64, Int64, Int)) in
            let row = (try? db.query("SELECT rowid AS seq, received_at FROM messages WHERE chat = ? AND id = ?", [.text(m.chat), .text(m.id)]))?.first
            return (m, (row?.int("received_at") ?? .max, row?.int("seq") ?? .max, i))
        }.sorted { $0.1 < $1.1 }.map(\.0)
    }

    /// Ein Eintrag je Kontakt mit Nachrichten oder offener Anfrage, neueste zuerst.
    public func chatSummaries(now: Int64 = Store.now()) -> [ChatSummary] {
        let lastRows = (try? db.query("""
            SELECT m.* FROM messages m
            JOIN (SELECT chat, MAX(received_at) AS t FROM messages WHERE expires_at = 0 OR expires_at > ? GROUP BY chat) x
              ON m.chat = x.chat AND m.received_at = x.t
            """, [.int(now)])) ?? []
        var last = [String: ChatMessage]()
        for r in lastRows {
            let m = Store.message(r)
            last[m.chat] = m
        }
        var unread = [String: Int]()
        for r in (try? db.query("SELECT chat, COUNT(*) AS n FROM messages WHERE outgoing = 0 AND read = 0 AND kind != 1 GROUP BY chat")) ?? [] {
            unread[r.text("chat") ?? ""] = Int(r.int("n"))
        }
        let settings = allChatSettings()
        return contacts()
            // Blockierte bleiben mit ihrem Verlauf in der Liste (LISTED_CHAT der App); als Ziel zum Senden taugen sie nicht (sendable).
            .filter { last[$0.key] != nil || ($0.saved && !$0.blocked) }
            .map { ChatSummary(contact: $0, last: last[$0.key], unread: unread[$0.key] ?? 0, settings: settings[$0.key] ?? ChatSettings()) }
            .sorted {
                if $0.settings.pinned != $1.settings.pinned { return $0.settings.pinned }
                return ($0.last?.receivedAt ?? $0.contact.createdAt) > ($1.last?.receivedAt ?? $1.contact.createdAt)
            }
    }

    /// Ungelesene eingehende Nachrichten eines Chats als gelesen markieren; liefert ihre IDs (für die Lesebestätigung).
    public func markRead(chat: String) -> [String] {
        (try? db.transaction {
            // Thread-Antworten bleiben ungelesen, bis ihr Thread offen ist (Chats/Store+Chats.swift markThreadRead).
            let main = "(thread IS NULL OR thread = id)"
            let ids = try db.query("SELECT id FROM messages WHERE chat = ? AND outgoing = 0 AND read = 0 AND kind = 0 AND \(main)", [.text(chat)])
                .compactMap { $0.text("id") }
            try db.execute("UPDATE messages SET read = 1 WHERE chat = ? AND outgoing = 0 AND read = 0 AND \(main)", [.text(chat)])
            return ids
        }) ?? []
    }

    /// Zustand nur nach vorn (✓ → ✓✓ → gelesen); „fehlgeschlagen“ nur, solange nichts angekommen ist.
    public func raiseStatus(chat: String, ids: [String], to status: MessageStatus) {
        for id in ids {
            if status == .failed {
                try? db.execute("UPDATE messages SET status = ? WHERE chat = ? AND id = ? AND outgoing = 1 AND status <= ?",
                                [.int(Int64(status.rawValue)), .text(chat), .text(id), .int(Int64(MessageStatus.pending.rawValue))])
            } else {
                try? db.execute("UPDATE messages SET status = ? WHERE chat = ? AND id = ? AND outgoing = 1 AND status < ?",
                                [.int(Int64(status.rawValue)), .text(chat), .text(id), .int(Int64(status.rawValue))])
            }
        }
    }

    /// Lesebestätigung: alle zugestellten eigenen Nachrichten bis zur neuesten genannten gelten als gelesen (wie die App).
    public func markReadByPeer(chat: String, ids: [String]) -> Bool {
        let known = ids.compactMap { message($0, chat: chat) }.filter(\.outgoing)
        guard let newest = known.map(\.receivedAt).max() else { return false }
        try? db.execute("UPDATE messages SET status = ? WHERE chat = ? AND outgoing = 1 AND status >= ? AND status < ? AND received_at <= ?",
                        [.int(Int64(MessageStatus.read.rawValue)), .text(chat), .int(Int64(MessageStatus.sent.rawValue)),
                         .int(Int64(MessageStatus.read.rawValue)), .int(newest)])
        raiseStatus(chat: chat, ids: known.map(\.id), to: .read)
        return true
    }

    public func editMessage(chat: String, id: String, text: String) {
        try? db.execute("UPDATE messages SET text = ?, edited = 1 WHERE chat = ? AND id = ? AND outgoing = 0 AND deleted = 0",
                        [.text(text), .text(chat), .text(id)])
        dropStaleLink(chat: chat, id: id)
    }

    /// Von anderen für alle gelöscht (ChatRepository.applyDeletedByOthers): Mit der Nachricht geht ihr ganzer Inhalt.
    public func deleteMessages(chat: String, ids: [String]) { blank(chat: chat, ids: ids, outgoing: false) }

    /// Zeile bleibt als „gelöscht“ stehen, Text, Foto, Anhänge, Umfrage, Linkvorschau, Erwähnungen und Reaktionen gehen. Die Datei
    /// räumt danach der Aufräumer weg (sweepOrphanedMedia), sofern sie sonst niemand mehr zeigt.
    private func blank(chat: String, ids: [String], outgoing: Bool) {
        for id in ids {
            guard ((try? db.update("""
                UPDATE messages SET text = '', deleted = 1, poll = NULL, votes = NULL, link = NULL, media = NULL, has_image = 0, mentions = NULL,
                    reactions = NULL, pinned_until = 0
                WHERE chat = ? AND id = ? AND outgoing = ?
                """, [.text(chat), .text(id), .bool(outgoing)])) ?? 0) > 0 else { continue }
            for table in ["media", "attachments"] {
                try? db.execute("DELETE FROM \(table) WHERE chat = ? AND id = ? AND NOT \(Store.copyShows(table))", [.text(chat), .text(id)])
            }
        }
    }

    /// Bearbeitet: Eine Linkvorschau bleibt nur, wenn ihr Link noch im Text steht (ChatRepository.applyEdit).
    func dropStaleLink(chat: String, id: String) {
        guard let m = message(id, chat: chat), let link = m.link, !link.belongs(to: m.text) else { return }
        try? db.execute("UPDATE messages SET link = NULL WHERE chat = ? AND id = ?", [.text(chat), .text(id)])
    }

    public func deleteExpiredMessages(now: Int64 = Store.now()) {
        try? db.execute("DELETE FROM messages WHERE expires_at > 0 AND expires_at <= ?", [.int(now)])
    }

    private static func message(_ r: SQLiteDatabase.Row) -> ChatMessage {
        var m = ChatMessage(
            id: r.text("id") ?? "", chat: r.text("chat") ?? "", outgoing: r.bool("outgoing"),
            kind: MessageKind(rawValue: Int(r.int("kind"))) ?? .text, text: r.text("text") ?? "", sentAt: r.int("sent_at"),
            receivedAt: r.int("received_at"), status: MessageStatus(rawValue: Int(r.int("status"))) ?? .pending, read: r.bool("read"),
            replyTo: r.text("reply_to"), expiresAt: r.int("expires_at"), edited: r.bool("edited"), deleted: r.bool("deleted")
        )
        m.reactions = json(r.text("reactions")) ?? [:]
        m.poll = json(r.text("poll"))
        m.votes = json(r.text("votes")) ?? [:]
        m.pollClosedAt = r.int("poll_closed")
        m.link = json(r.text("link"))
        m.thread = r.text("thread")
        m.forwarded = r.bool("forwarded")
        m.pinnedUntil = r.int("pinned_until")
        m.hasImage = r.bool("has_image")
        m.imageWidth = Int(r.int("image_width"))
        m.imageHeight = Int(r.int("image_height"))
        m.storyId = r.text("story_id")
        m.sharedStory = r.bool("shared_story")
        m.media = Store.decodeMedia(r.text("media"))
        m.sender = r.text("sender")
        m.mentions = json(r.text("mentions")) ?? []
        m.broadcastId = r.text("bc_id")
        m.customEmojis = CustomEmojis.shown(r.text("cv_emojis"), text: m.text)
        m.reactionImages = Store.reactionImages(r.text("cv_reaction_images"))
        return m
    }

    private static func json<T: Decodable>(_ text: String?) -> T? {
        guard let text, let data = text.data(using: .utf8) else { return nil }
        return try? JSONDecoder().decode(T.self, from: data)
    }

    private static func jsonText<T: Encodable>(_ value: T?) -> V {
        guard let value, let data = try? JSONEncoder().encode(value) else { return .null }
        return .text(String(decoding: data, as: UTF8.self))
    }

    // ---------------------------------------------------------------- Nachrichten: Phase 1

    /// Zusätze einer neuen Nachricht (Umfrage, Linkvorschau, Thread, Weitergeleitet) – nach [insert].
    public func setExtras(chat: String, id: String, poll: PollInfo?, link: LinkPreview?, thread: String?, forwarded: Bool) {
        try? db.execute("UPDATE messages SET poll = ?, link = ?, thread = ?, forwarded = ? WHERE chat = ? AND id = ?",
                        [Store.jsonText(poll), Store.jsonText(link), .optionalText(thread), .bool(forwarded), .text(chat), .text(id)])
    }

    /// Reaktion von [from] (leer = zurückgenommen); ältere als die gespeicherte zählen nicht. false = Nachricht unbekannt.
    @discardableResult
    public func setReaction(chat: String, messageId: String, from: String, emoji: String, at: Int64) -> Bool {
        (try? db.transaction {
            guard var m = message(messageId, chat: chat), !m.deleted, m.kind != .system else { return false }
            // Eine Uhr, die vorgeht, sperrte sonst jede spätere Änderung.
            let at = min(at, Store.now())
            if let old = m.reactions[from], old.at > at { return true }
            if emoji.isEmpty { m.reactions[from] = nil } else { m.reactions[from] = .init(emoji: emoji, at: at) }
            try db.execute("UPDATE messages SET reactions = ? WHERE chat = ? AND id = ?", [Store.jsonText(m.reactions), .text(chat), .text(messageId)])
            return true
        }) ?? false
    }

    /// Stimme von [voter] (vollständige Auswahl, leer = zurückgezogen); nicht nach dem Ende der Umfrage.
    @discardableResult
    public func setVote(chat: String, pollId: String, voter: String, choices: [Int], at: Int64) -> Bool {
        (try? db.transaction {
            guard var m = message(pollId, chat: chat), let poll = m.poll, !m.pollClosed else { return false }
            // Abgelaufene Umfrage (PollInfo.endsAt): Stimmen nach dem Ende zählen nicht mehr (Chats/Messenger+Polls.swift).
            if let end = poll.endsAt, end > 0, at > end { return false }
            if let old = m.votes[voter], old.at > at { return true }
            let valid = Array(Set(choices.filter { $0 >= 0 && $0 < poll.options.count })).sorted()
            let clean = poll.multiple ? valid : Array(valid.prefix(1))
            if clean.isEmpty { m.votes[voter] = nil } else { m.votes[voter] = .init(choices: clean, at: at) }
            try db.execute("UPDATE messages SET votes = ? WHERE chat = ? AND id = ?", [Store.jsonText(m.votes), .text(chat), .text(pollId)])
            return true
        }) ?? false
    }

    /// Endstand des Erstellers übernehmen; [at] = wann beendet (unbrauchbare Zeiten: jetzt).
    public func closePoll(chat: String, pollId: String, votes: [String: ChatMessage.Vote], at: Int64 = 0) {
        let now = Store.now()
        try? db.execute("UPDATE messages SET votes = ?, poll_closed = ? WHERE chat = ? AND id = ? AND poll IS NOT NULL",
                        [Store.jsonText(votes), .int((1...now).contains(at) ? at : now), .text(chat), .text(pollId)])
    }

    /// Nachgereichte Linkvorschau – nur, solange die Nachricht noch keine hat, nur zu einem Link, der wirklich in ihrem Text steht,
    /// und nur vom Absender selbst ([own]: eigene Nachricht, sonst eine eingegangene). true = eingetragen.
    @discardableResult
    public func addLinkPreview(chat: String, id: String, link: LinkPreview, own: Bool) -> Bool {
        guard let m = message(id, chat: chat), m.outgoing == own, !m.deleted, m.link == nil, link.belongs(to: m.text) else { return false }
        try? db.execute("UPDATE messages SET link = ? WHERE chat = ? AND id = ? AND link IS NULL", [Store.jsonText(link), .text(chat), .text(id)])
        return true
    }

    public func setPinned(chat: String, id: String, until: Int64) {
        try? db.execute("UPDATE messages SET pinned_until = ? WHERE chat = ? AND id = ?", [.int(until), .text(chat), .text(id)])
    }

    /// Eigene Nachricht bearbeitet bzw. für alle gelöscht.
    public func editOwn(chat: String, id: String, text: String) {
        try? db.execute("UPDATE messages SET text = ?, edited = 1 WHERE chat = ? AND id = ? AND outgoing = 1 AND deleted = 0",
                        [.text(text), .text(chat), .text(id)])
        dropStaleLink(chat: chat, id: id)
    }

    public func deleteOwn(chat: String, ids: [String]) { blank(chat: chat, ids: ids, outgoing: true) }

    /// Nur auf diesem Gerät löschen.
    public func removeMessages(chat: String, ids: [String]) {
        for part in ids.chunks(of: 500) {
            let marks = part.map { _ in "?" }.joined(separator: ",")
            try? db.execute("DELETE FROM messages WHERE chat = ? AND id IN (\(marks))", [.text(chat)] + part.map { .text($0) })
        }
    }

    /// Volltextsuche (Groß-/Kleinschreibung und Formatierung egal, Chats/Store+History.swift) in allen Chats bzw. einem; neueste zuerst.
    public func search(_ query: String, chat: String? = nil, limit: Int = 100) -> [ChatMessage] {
        (chat.map { textHits(query, where: "chat = ?", [.text($0)], limit: limit) } ?? textHits(query, where: "1", [], limit: limit))
            .compactMap { message($0.id, chat: $0.chat) }
    }

    // ---------------------------------------------------------------- Chat-Einstellungen

    public func chatSettings(_ chat: String) -> ChatSettings {
        guard let r = (try? db.query("SELECT * FROM chats WHERE chat = ?", [.text(chat)]))?.first else { return ChatSettings() }
        return Store.settings(r)
    }

    func allChatSettings() -> [String: ChatSettings] {
        var out = [String: ChatSettings]()
        for r in (try? db.query("SELECT * FROM chats")) ?? [] { out[r.text("chat") ?? ""] = Store.settings(r) }
        return out
    }

    public func updateChatSettings(_ chat: String, _ change: (inout ChatSettings) -> Void) {
        var s = chatSettings(chat)
        change(&s)
        try? db.execute("""
            INSERT INTO chats(chat, pinned, archived, muted_until, draft, disappearing_ms, timer_at) VALUES(?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(chat) DO UPDATE SET pinned = excluded.pinned, archived = excluded.archived, muted_until = excluded.muted_until,
              draft = excluded.draft, disappearing_ms = excluded.disappearing_ms, timer_at = excluded.timer_at
            """, [.text(chat), .bool(s.pinned), .bool(s.archived), .int(s.mutedUntil), .text(s.draft), .int(s.disappearingMs), .int(s.timerAt)])
    }

    private static func settings(_ r: SQLiteDatabase.Row) -> ChatSettings {
        var s = ChatSettings()
        s.pinned = r.bool("pinned")
        s.archived = r.bool("archived")
        s.mutedUntil = r.int("muted_until")
        s.draft = r.text("draft") ?? ""
        s.disappearingMs = r.int("disappearing_ms")
        s.timerAt = r.int("timer_at")
        return s
    }

    // ---------------------------------------------------------------- Geplante Nachrichten

    public func schedule(_ m: ScheduledMessage) {
        saveScheduled(m) // samt Antwort, Erwähnungen und Medien (Chats/Store+Scheduled.swift)
    }

    public func scheduled(chat: String? = nil) -> [ScheduledMessage] {
        let rows = chat.map { (try? db.query("SELECT * FROM scheduled WHERE chat = ? ORDER BY send_at", [.text($0)])) ?? [] }
            ?? ((try? db.query("SELECT * FROM scheduled ORDER BY send_at")) ?? [])
        return rows.map(Store.scheduledRow)
    }

    public func unschedule(_ id: String) {
        try? db.execute("DELETE FROM scheduled WHERE id = ?", [.text(id)])
    }

    // ---------------------------------------------------------------- Umschläge

    func insert(_ e: StoredEnvelope) throws {
        try db.execute("""
            INSERT OR IGNORE INTO envelopes(id, tag, ack_hash, created_at, expires_at, hops, data, recipient, message_id, stored_at, transmitted, mailbox)
            VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """, [
                .text(e.id), .text(e.tag), .text(e.ackHash), .int(e.createdAt), .int(e.expiresAt), .int(Int64(e.hops)), .blob(e.data),
                .text(e.recipient), .optionalText(e.messageId), .int(e.storedAt), .bool(e.transmitted), .int(Int64(e.mailbox)),
            ])
    }

    func envelope(_ id: String) -> StoredEnvelope? {
        (try? db.query("SELECT * FROM envelopes WHERE id = ?", [.text(id)]))?.first.map(Store.envelope)
    }

    func envelopeIds(tag: String, now: Int64) -> [String] {
        ((try? db.query("SELECT id FROM envelopes WHERE tag = ? AND expires_at > ? ORDER BY stored_at, rowid", [.text(tag), .int(now)])) ?? [])
            .compactMap { $0.text("id") }
    }

    /// Empfänger, für die noch etwas wartet (ohne reine Bestätigungen) – zu ihnen fragt der Mesh-Node einen Tunnel an.
    func pendingRecipients(now: Int64) -> Set<String> {
        Set(((try? db.query("SELECT DISTINCT recipient FROM envelopes WHERE expires_at > ? AND \(Store.notStory)", [.int(now)])) ?? []).compactMap { $0.text("recipient") })
    }

    /// Kandidaten fürs Postfach: eigene, noch nicht abgelegte Umschläge an [recipient].
    func mailboxCandidates(recipient: String, now: Int64) -> [StoredEnvelope] {
        ((try? db.query("SELECT * FROM envelopes WHERE recipient = ? AND mailbox = ? AND expires_at > ? AND \(Store.notStory) ORDER BY stored_at, rowid",
                        [.text(recipient), .int(Int64(MailboxState.open)), .int(now)])) ?? []).map(Store.envelope)
    }

    /// Empfänger eigener Umschläge, die weder übertragen noch im Postfach abgelegt sind.
    func unsentRecipients(now: Int64) -> Set<String> {
        Set(((try? db.query("SELECT DISTINCT recipient FROM envelopes WHERE expires_at > ? AND transmitted = 0 AND mailbox = ? AND \(Store.notStory) AND (message_id IS NULL OR message_id <> '\(seenTag)')",
                            [.int(now), .int(Int64(MailboxState.open))])) ?? []).compactMap { $0.text("recipient") })
    }

    /// Eigene Umschläge seit [since], die der Empfänger noch nicht quittiert hat (quittierte sind gelöscht) und die nicht im Postfach
    /// liegen. Auch schon übertragene: Ob der Tunnel noch lebte, zeigt erst die Quittung. Was nie ins Postfach darf (Pseudonyme),
    /// zählt nur, bis es übertragen ist.
    func undelivered(since: Int64, now: Int64) -> Int {
        ((try? db.query("SELECT id FROM envelopes WHERE stored_at >= ? AND expires_at > ? AND (mailbox = ? OR (mailbox = ? AND transmitted = 0)) AND \(Store.notStory) AND (message_id IS NULL OR message_id <> '\(seenTag)')",
                        [.int(since), .int(now), .int(Int64(MailboxState.open)), .int(Int64(MailboxState.never))])) ?? []).count
    }

    func setMailbox(_ id: String, _ state: Int) {
        try? db.execute("UPDATE envelopes SET mailbox = ? WHERE id = ?", [.int(Int64(state)), .text(id)])
    }

    func markTransmitted(_ id: String) {
        try? db.execute("UPDATE envelopes SET transmitted = 1 WHERE id = ?", [.text(id)])
    }

    func deleteEnvelope(_ id: String) {
        try? db.execute("DELETE FROM envelopes WHERE id = ?", [.text(id)])
    }

    /// Abgelaufene eigene Umschläge entfernen; liefert sie (ihre Nachrichten gelten dann als fehlgeschlagen).
    func removeExpiredEnvelopes(now: Int64) -> [StoredEnvelope] {
        let expired = ((try? db.query("SELECT * FROM envelopes WHERE expires_at <= ?", [.int(now)])) ?? []).map(Store.envelope)
        try? db.execute("DELETE FROM envelopes WHERE expires_at <= ?", [.int(now)])
        try? db.execute("DELETE FROM tombstones WHERE expires_at <= ?", [.int(now)])
        return expired
    }

    private static func envelope(_ r: SQLiteDatabase.Row) -> StoredEnvelope {
        StoredEnvelope(
            id: r.text("id") ?? "", tag: r.text("tag") ?? "", ackHash: r.text("ack_hash") ?? "", createdAt: r.int("created_at"),
            expiresAt: r.int("expires_at"), hops: Int(r.int("hops")), data: r.blob("data") ?? Data(), recipient: r.text("recipient") ?? "",
            messageId: r.text("message_id"), storedAt: r.int("stored_at"), transmitted: r.bool("transmitted"), mailbox: Int(r.int("mailbox"))
        )
    }

    // ---------------------------------------------------------------- Grabsteine

    func insertTombstone(id: String, ackSecret: Data?, now: Int64, expiresAt: Int64) {
        try? db.execute("INSERT OR IGNORE INTO tombstones(id, ack_secret, received_at, expires_at) VALUES(?, ?, ?, ?)",
                        [.text(id), ackSecret.map { .blob($0) } ?? .null, .int(now), .int(expiresAt)])
    }

    /// (vorhanden, Quittungsgeheimnis) – nil = unbekannt.
    func tombstone(_ id: String) -> (exists: Bool, ackSecret: Data?)? {
        guard let r = (try? db.query("SELECT ack_secret FROM tombstones WHERE id = ?", [.text(id)]))?.first else { return nil }
        return (true, r.blob("ack_secret"))
    }

    /// Quittungen seit [since] (für den Abgleich beim Verbinden), höchstens [limit].
    func tombstones(since: Int64, limit: Int) -> [(id: String, ackSecret: Data)] {
        ((try? db.query("SELECT id, ack_secret FROM tombstones WHERE received_at >= ? AND ack_secret IS NOT NULL ORDER BY received_at LIMIT ?",
                        [.int(since), .int(Int64(limit))])) ?? []).compactMap { r in
            guard let id = r.text("id"), let s = r.blob("ack_secret"), s.count == 32 else { return nil }
            return (id, s)
        }
    }

    public static func now() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }
}
