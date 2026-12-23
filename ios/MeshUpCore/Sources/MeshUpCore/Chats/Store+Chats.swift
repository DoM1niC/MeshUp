import Foundation

/// Zustellstand einer eigenen Nachricht je Empfänger mit Zeitpunkten (receipts der App) – für die Nachrichteninfo. In
/// Einzelchats ist [peer] der Kontakt, in Gruppen das Mitglied. Zeiten in ms, 0 = (noch) nicht bzw. unbekannt.
public struct MessageReceipt: Sendable, Equatable {
    public var peer: String
    public var sentAt: Int64 = 0
    public var deliveredAt: Int64 = 0
    public var readAt: Int64 = 0
    /// Sprachnachricht abgespielt bzw. Einmal-Medium geöffnet.
    public var openedAt: Int64 = 0
    /// Eigener Weg beim Übergeben (RouteInfo.Via, -1 = unbekannt) und der vom Empfänger gemeldete ([routeVia], [routeHops]).
    public var sentPath = -1
    public var routeVia = -1
    public var routeHops = -1

    public init(peer: String) { self.peer = peer }
}

/// Eigene Liste der Chatliste („Neue Liste“ bei WhatsApp): Name, Emoji, Farbe (Index in [ChatListColors]) und die Chats darin.
public struct ChatList: Sendable, Equatable, Identifiable, Hashable {
    public var id: String
    public var name: String
    public var emoji: String
    public var color: Int
    public var position: Int
    public var chats: [String]

    public init(id: String, name: String, emoji: String, color: Int, position: Int, chats: [String]) {
        self.id = id
        self.name = name
        self.emoji = emoji
        self.color = color
        self.position = position
        self.chats = chats
    }
}

/// Thread einer Wurzel-Nachricht: Zahl der Antworten, letzte Antwort, ungelesene.
public struct ThreadSummary: Sendable, Equatable, Identifiable {
    public var root: String
    public var chat: String
    public var replies: Int
    public var unread: Int
    public var last: ChatMessage?
    /// Selbst darin geschrieben oder Wurzel von mir („Meine Threads“).
    public var mine: Bool
    public var id: String { root }
}

extension Store {
    /// Tabellen des Bereichs Chats (markierte Nachrichten, Zustellstand mit Zeiten, Favoriten und „ungelesen“, eigene Listen).
    static let chatMigrations: [(name: String, statements: [String])] = [
        (name: "chats-1", statements: [
            "CREATE TABLE IF NOT EXISTS starred(chat TEXT NOT NULL, id TEXT NOT NULL, at INTEGER NOT NULL, PRIMARY KEY(chat, id))",
            """
            CREATE TABLE IF NOT EXISTS receipts(
              chat TEXT NOT NULL, message_id TEXT NOT NULL, peer TEXT NOT NULL, sent_at INTEGER NOT NULL DEFAULT 0,
              delivered_at INTEGER NOT NULL DEFAULT 0, read_at INTEGER NOT NULL DEFAULT 0, opened_at INTEGER NOT NULL DEFAULT 0,
              sent_path INTEGER NOT NULL DEFAULT -1, route_via INTEGER NOT NULL DEFAULT -1, route_hops INTEGER NOT NULL DEFAULT -1,
              envelope TEXT, PRIMARY KEY(chat, message_id, peer))
            """,
            "CREATE INDEX IF NOT EXISTS receipts_envelope ON receipts(envelope)",
            "CREATE TABLE IF NOT EXISTS chat_flags(chat TEXT PRIMARY KEY, favorite INTEGER NOT NULL DEFAULT 0, unread_mark INTEGER NOT NULL DEFAULT 0)",
            """
            CREATE TABLE IF NOT EXISTS chat_lists(
              id TEXT PRIMARY KEY, name TEXT NOT NULL, emoji TEXT NOT NULL DEFAULT '', color INTEGER NOT NULL DEFAULT 0,
              position INTEGER NOT NULL DEFAULT 0)
            """,
            "CREATE TABLE IF NOT EXISTS chat_list_items(list TEXT NOT NULL, chat TEXT NOT NULL, PRIMARY KEY(list, chat))",
            "CREATE INDEX IF NOT EXISTS messages_thread ON messages(chat, thread)",
        ]),
    ] + stickerMigrations + scheduledMigrations + chatViewMigrations

    // ---------------------------------------------------------------- Markierte Nachrichten

    public func setStarred(chat: String, id: String, _ on: Bool) {
        if on {
            try? db.execute("INSERT OR IGNORE INTO starred(chat, id, at) VALUES(?, ?, ?)", [.text(chat), .text(id), .int(Store.now())])
        } else {
            try? db.execute("DELETE FROM starred WHERE chat = ? AND id = ?", [.text(chat), .text(id)])
        }
    }

    /// IDs der markierten Nachrichten eines Chats.
    public func starredIds(chat: String) -> Set<String> {
        Set(((try? db.query("SELECT id FROM starred WHERE chat = ?", [.text(chat)])) ?? []).compactMap { $0.text("id") })
    }

    /// Markierte Nachrichten (eines Chats bzw. aller), zuletzt markierte zuerst; gelöschte fallen weg.
    public func starredMessages(chat: String? = nil) -> [ChatMessage] {
        let rows = chat.map { (try? db.query("SELECT chat, id FROM starred WHERE chat = ? ORDER BY at DESC", [.text($0)])) ?? [] }
            ?? ((try? db.query("SELECT chat, id FROM starred ORDER BY at DESC")) ?? [])
        return rows.compactMap { r in
            guard let m = message(r.text("id") ?? "", chat: r.text("chat") ?? ""), !m.deleted else { return nil }
            return m
        }
    }

    // ---------------------------------------------------------------- Zustellstand mit Zeiten

    func updateReceipt(chat: String, messageId: String, peer: String, _ change: (inout MessageReceipt) -> Void) {
        _ = try? db.transaction {
            var r = receipt(chat: chat, messageId: messageId, peer: peer) ?? MessageReceipt(peer: peer)
            change(&r)
            try db.execute("""
                INSERT INTO receipts(chat, message_id, peer, sent_at, delivered_at, read_at, opened_at, sent_path, route_via, route_hops)
                VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(chat, message_id, peer) DO UPDATE SET sent_at = excluded.sent_at, delivered_at = excluded.delivered_at,
                  read_at = excluded.read_at, opened_at = excluded.opened_at, sent_path = excluded.sent_path,
                  route_via = excluded.route_via, route_hops = excluded.route_hops
                """, [.text(chat), .text(messageId), .text(peer), .int(r.sentAt), .int(r.deliveredAt), .int(r.readAt), .int(r.openedAt),
                      .int(Int64(r.sentPath)), .int(Int64(r.routeVia)), .int(Int64(r.routeHops))])
        }
    }

    func setReceiptEnvelope(chat: String, messageId: String, peer: String, envelope: String) {
        try? db.execute("UPDATE receipts SET envelope = ? WHERE chat = ? AND message_id = ? AND peer = ?",
                        [.text(envelope), .text(chat), .text(messageId), .text(peer)])
    }

    /// (Chat, Nachricht, Empfänger) zu einem eigenen Umschlag.
    func receiptKey(envelope: String) -> (chat: String, messageId: String, peer: String)? {
        guard let r = (try? db.query("SELECT chat, message_id, peer FROM receipts WHERE envelope = ?", [.text(envelope)]))?.first else { return nil }
        return (r.text("chat") ?? "", r.text("message_id") ?? "", r.text("peer") ?? "")
    }

    func receipt(chat: String, messageId: String, peer: String) -> MessageReceipt? {
        guard let r = (try? db.query("SELECT * FROM receipts WHERE chat = ? AND message_id = ? AND peer = ?",
                                     [.text(chat), .text(messageId), .text(peer)]))?.first else { return nil }
        return Store.receipt(r)
    }

    public func receipts(chat: String, messageId: String) -> [MessageReceipt] {
        ((try? db.query("SELECT * FROM receipts WHERE chat = ? AND message_id = ?", [.text(chat), .text(messageId)])) ?? []).map(Store.receipt)
    }

    private static func receipt(_ r: SQLiteDatabase.Row) -> MessageReceipt {
        var x = MessageReceipt(peer: r.text("peer") ?? "")
        x.sentAt = r.int("sent_at")
        x.deliveredAt = r.int("delivered_at")
        x.readAt = r.int("read_at")
        x.openedAt = r.int("opened_at")
        x.sentPath = Int(r.int("sent_path"))
        x.routeVia = Int(r.int("route_via"))
        x.routeHops = Int(r.int("route_hops"))
        return x
    }

    // ---------------------------------------------------------------- Favoriten und „ungelesen“

    public struct ChatFlags: Sendable, Equatable {
        public var favorite = false
        public var unreadMark = false
        public init() {}
    }

    public func chatFlags() -> [String: ChatFlags] {
        var out = [String: ChatFlags]()
        for r in (try? db.query("SELECT * FROM chat_flags")) ?? [] {
            var f = ChatFlags()
            f.favorite = r.bool("favorite")
            f.unreadMark = r.bool("unread_mark")
            out[r.text("chat") ?? ""] = f
        }
        return out
    }

    public func updateChatFlags(_ chat: String, _ change: (inout ChatFlags) -> Void) {
        var f = chatFlags()[chat] ?? ChatFlags()
        change(&f)
        try? db.execute("""
            INSERT INTO chat_flags(chat, favorite, unread_mark) VALUES(?, ?, ?)
            ON CONFLICT(chat) DO UPDATE SET favorite = excluded.favorite, unread_mark = excluded.unread_mark
            """, [.text(chat), .bool(f.favorite), .bool(f.unreadMark)])
    }

    /// Letzte eingehende Nachricht wieder als ungelesen (Chatliste: „Als ungelesen markieren“ ohne Nachricht nur die Marke).
    func markLastUnread(chat: String) {
        try? db.execute("""
            UPDATE messages SET read = 0 WHERE rowid = (SELECT rowid FROM messages WHERE chat = ? AND outgoing = 0 AND kind = 0 AND deleted = 0
            ORDER BY received_at DESC LIMIT 1)
            """, [.text(chat)])
    }

    // ---------------------------------------------------------------- Eigene Listen

    public func chatLists() -> [ChatList] {
        var items = [String: [String]]()
        for r in (try? db.query("SELECT list, chat FROM chat_list_items ORDER BY rowid")) ?? [] {
            items[r.text("list") ?? "", default: []].append(r.text("chat") ?? "")
        }
        return ((try? db.query("SELECT * FROM chat_lists ORDER BY position, rowid")) ?? []).map { r in
            let id = r.text("id") ?? ""
            return ChatList(id: id, name: r.text("name") ?? "", emoji: r.text("emoji") ?? "", color: Int(r.int("color")),
                            position: Int(r.int("position")), chats: items[id] ?? [])
        }
    }

    public func saveChatList(_ l: ChatList) {
        _ = try? db.transaction {
            try db.execute("""
                INSERT INTO chat_lists(id, name, emoji, color, position) VALUES(?, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET name = excluded.name, emoji = excluded.emoji, color = excluded.color, position = excluded.position
                """, [.text(l.id), .text(l.name), .text(l.emoji), .int(Int64(l.color)), .int(Int64(l.position))])
            try db.execute("DELETE FROM chat_list_items WHERE list = ?", [.text(l.id)])
            for c in l.chats { try db.execute("INSERT OR IGNORE INTO chat_list_items(list, chat) VALUES(?, ?)", [.text(l.id), .text(c)]) }
        }
    }

    public func deleteChatList(_ id: String) {
        try? db.execute("DELETE FROM chat_list_items WHERE list = ?", [.text(id)])
        try? db.execute("DELETE FROM chat_lists WHERE id = ?", [.text(id)])
    }

    public func addToChatList(_ id: String, chats: [String]) {
        for c in chats { try? db.execute("INSERT OR IGNORE INTO chat_list_items(list, chat) VALUES(?, ?)", [.text(id), .text(c)]) }
    }

    // ---------------------------------------------------------------- Threads

    /// Antworten im Thread der Wurzel [root], älteste zuerst.
    public func threadMessages(chat: String, root: String, now: Int64 = Store.now()) -> [ChatMessage] {
        ((try? db.query("""
            SELECT id FROM messages WHERE chat = ? AND thread = ? AND id != ? AND (expires_at = 0 OR expires_at > ?) ORDER BY received_at, rowid
            """, [.text(chat), .text(root), .text(root), .int(now)])) ?? []).compactMap { message($0.text("id") ?? "", chat: chat) }
    }

    /// Alle Threads eines Chats, neueste Aktivität zuerst.
    public func threads(chat: String, myKey: String, now: Int64 = Store.now()) -> [ThreadSummary] {
        let rows = (try? db.query("""
            SELECT thread, COUNT(*) AS n, SUM(CASE WHEN outgoing = 0 AND read = 0 THEN 1 ELSE 0 END) AS unread,
                   MAX(outgoing) AS wrote, MAX(received_at) AS t
            FROM messages WHERE chat = ? AND thread IS NOT NULL AND thread != id AND (expires_at = 0 OR expires_at > ?)
            GROUP BY thread ORDER BY t DESC
            """, [.text(chat), .int(now)])) ?? []
        return rows.compactMap { r in
            guard let root = r.text("thread") else { return nil }
            let last = (try? db.query("SELECT id FROM messages WHERE chat = ? AND thread = ? AND id != ? ORDER BY received_at DESC, rowid DESC LIMIT 1",
                                      [.text(chat), .text(root), .text(root)]))?.first.flatMap { message($0.text("id") ?? "", chat: chat) }
            let rootMessage = message(root, chat: chat)
            return ThreadSummary(root: root, chat: chat, replies: Int(r.int("n")), unread: Int(r.int("unread")), last: last,
                                 mine: r.int("wrote") != 0 || rootMessage?.outgoing == true)
        }
    }

    /// Ungelesene Thread-Antworten eines Chats als gelesen markieren (nur [root] bzw. alle); liefert die IDs je Absender.
    func markThreadRead(chat: String, root: String?) -> [(id: String, sender: String?, root: String)] {
        (try? db.transaction {
            var sql = "SELECT id, sender, thread FROM messages WHERE chat = ? AND outgoing = 0 AND read = 0 AND thread IS NOT NULL AND thread != id"
            var params: [V] = [.text(chat)]
            if let root {
                sql += " AND thread = ?"
                params.append(.text(root))
            }
            let rows = try db.query(sql, params).map { (id: $0.text("id") ?? "", sender: $0.text("sender"), root: $0.text("thread") ?? "") }
            for r in rows { try db.execute("UPDATE messages SET read = 1 WHERE chat = ? AND id = ?", [.text(chat), .text(r.id)]) }
            return rows
        }) ?? []
    }

    // ---------------------------------------------------------------- Medien eines Chats

    /// Nachrichten eines Chats mit Fotos, Medien bzw. Links (für „Medien, Links und Doks“), neueste zuerst.
    public func mediaMessages(chat: String, limit: Int = 2000, now: Int64 = Store.now()) -> [ChatMessage] {
        ((try? db.query("""
            SELECT id FROM messages WHERE chat = ? AND deleted = 0 AND (expires_at = 0 OR expires_at > ?)
              AND (has_image = 1 OR media IS NOT NULL OR link IS NOT NULL OR text LIKE '%.%')
            ORDER BY received_at DESC LIMIT ?
            """, [.text(chat), .int(now), .int(Int64(limit))])) ?? []).compactMap { message($0.text("id") ?? "", chat: chat) }
    }

    /// Fotos, Videos, Dateien und Links ohne Einmal-Ansicht, Sticker und Sprachnachrichten (Messages.observeGalleryTotal der App).
    private static let galleryRow = """
        chat = ? AND deleted = 0 AND (expires_at = 0 OR expires_at > ?)
          AND (media IS NULL OR (json_extract(media, '$.viewOnce') IS NULL AND json_extract(media, '$.sticker') IS NULL
                                 AND json_extract(media, '$.voice') IS NULL))
        """

    /// Zahl neben „Medien, Links und Doks“ – gezählt, ohne die Nachrichten zu laden.
    public func mediaCount(chat: String, now: Int64 = Store.now()) -> Int {
        Int((try? db.query("""
            SELECT COUNT(*) AS n FROM messages WHERE \(Self.galleryRow)
              AND (has_image = 1 OR link IS NOT NULL OR json_extract(media, '$.file') IS NOT NULL)
            """, [.text(chat), .int(now)]))?.first?.int("n") ?? 0)
    }

    /// Vorschauleiste daneben: die neuesten Fotos und Videos.
    public func mediaStrip(chat: String, limit: Int = 20, now: Int64 = Store.now()) -> [ChatMessage] {
        ((try? db.query("""
            SELECT id FROM messages WHERE \(Self.galleryRow)
              AND (has_image = 1 OR ((json_extract(media, '$.file.mime') LIKE 'image/%' OR json_extract(media, '$.file.mime') LIKE 'video/%')
                                     AND COALESCE(json_extract(media, '$.file.videoNote'), 0) = 0))
            ORDER BY received_at DESC, rowid DESC LIMIT ?
            """, [.text(chat), .int(now), .int(Int64(limit))])) ?? []).compactMap { message($0.text("id") ?? "", chat: chat) }
    }

    /// Wie viele Nachrichten des Chats markiert sind.
    public func starredCount(chat: String) -> Int {
        Int((try? db.query("SELECT COUNT(*) AS n FROM starred s JOIN messages m ON m.chat = s.chat AND m.id = s.id WHERE s.chat = ? AND m.deleted = 0",
                           [.text(chat)]))?.first?.int("n") ?? 0)
    }
}
