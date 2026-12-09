import Foundation

/// Status aus einem Netz (bzw. eigener, im Netz gepostet): wo er herkommt – für „gesehen“, Antworten und Löschen.
public struct NetStoryLink: Sendable, Equatable {
    public var storyId: String
    public var bridge: String
    /// x:-ID des Status-Chats.
    public var chat: String
    public var eventId: String
    public var network: String
}

/// Eigener MeshUp-Status, auch in einen Status-Chat im Netz gesendet (StoryNetLinkEntity): Kennung der Sendung, bestätigt
/// mit Ereignis-ID.
public struct NetStorySend: Sendable, Equatable {
    public var storyId: String
    /// x:-ID des Status-Chats.
    public var chat: String
    public var txn: String
    public var eventId: String?
}

/// Lesestand eines Mitglieds einer Netz-Gruppe (NetReadMarkEntity): bis zur Nachricht [messageId] von [upTo], gelesen um [readAt].
public struct NetReadMark: Sendable, Equatable {
    public var member: String
    public var upTo: Int64
    public var messageId: String
    public var readAt: Int64
}

extension Store {
    // ---------------------------------------------------------------- Status aus dem Netz

    func setNetStory(_ l: NetStoryLink) {
        try? db.execute("INSERT OR REPLACE INTO net_stories(story_id, bridge, chat, event_id, network) VALUES(?, ?, ?, ?, ?)",
                        [.text(l.storyId), .text(l.bridge), .text(l.chat), .text(l.eventId), .text(l.network)])
    }

    public func netStory(_ storyId: String) -> NetStoryLink? {
        (try? db.query("SELECT * FROM net_stories WHERE story_id = ?", [.text(storyId)]))?.first.map(Store.netStoryLink)
    }

    /// Alle Status aus Netzen (für Plaketten und Filter der Oberfläche) – nur noch laufende.
    func netStories() -> [NetStoryLink] {
        ((try? db.query("SELECT n.* FROM net_stories n JOIN stories s ON s.id = n.story_id")) ?? []).map(Store.netStoryLink)
    }

    /// Bridge entkoppelt: ihre Status verschwinden.
    func forgetNetStories(bridge: String) -> [String] {
        let ids = ((try? db.query("SELECT story_id FROM net_stories WHERE bridge = ?", [.text(bridge)])) ?? []).compactMap { $0.text("story_id") }
        try? db.execute("DELETE FROM net_stories WHERE bridge = ?", [.text(bridge)])
        return ids
    }

    /// Verknüpfungen abgelaufener bzw. gelöschter Status aufräumen.
    func purgeNetStories() {
        try? db.execute("DELETE FROM net_stories WHERE NOT EXISTS (SELECT 1 FROM stories s WHERE s.id = net_stories.story_id)")
        try? db.execute("DELETE FROM net_story_sends WHERE NOT EXISTS (SELECT 1 FROM stories s WHERE s.id = net_story_sends.story_id)")
    }

    // ---------------------------------------------------------------- Eigene Status, auch ins Netz gesendet

    /// Sendung in einen Status-Chat merken; schon eine für diesen Chat: false (jeder Chat nur einmal).
    @discardableResult
    func addNetStorySend(_ s: NetStorySend) -> Bool {
        guard (try? db.query("SELECT 1 FROM net_story_sends WHERE story_id = ? AND chat = ?", [.text(s.storyId), .text(s.chat)]))?.isEmpty ?? true else {
            return false
        }
        try? db.execute("INSERT OR REPLACE INTO net_story_sends(story_id, chat, txn, event_id) VALUES(?, ?, ?, ?)",
                        [.text(s.storyId), .text(s.chat), .text(s.txn), s.eventId.map { .text($0) } ?? .null])
        return true
    }

    public func netStorySends(story: String) -> [NetStorySend] {
        ((try? db.query("SELECT * FROM net_story_sends WHERE story_id = ?", [.text(story)])) ?? []).map(Store.netStorySend)
    }

    /// Alle Sendungen laufender eigener Status (für die Plakette „Auch auf WhatsApp“).
    func netStorySends() -> [NetStorySend] {
        ((try? db.query("SELECT n.* FROM net_story_sends n JOIN stories s ON s.id = n.story_id")) ?? []).map(Store.netStorySend)
    }

    func netStorySend(txn: String, chat: String) -> NetStorySend? {
        (try? db.query("SELECT * FROM net_story_sends WHERE txn = ? AND chat = ?", [.text(txn), .text(chat)]))?.first.map(Store.netStorySend)
    }

    func netStorySend(chat: String, eventId: String) -> NetStorySend? {
        (try? db.query("SELECT * FROM net_story_sends WHERE chat = ? AND event_id = ?", [.text(chat), .text(eventId)]))?.first.map(Store.netStorySend)
    }

    /// Bestätigt: Ereignis-ID der Sendung; false = schon so bzw. unbekannt.
    @discardableResult
    func linkNetStorySend(story: String, chat: String, eventId: String) -> Bool {
        guard let old = netStorySends(story: story).first(where: { $0.chat == chat }), old.eventId != eventId else { return false }
        try? db.execute("UPDATE net_story_sends SET event_id = ? WHERE story_id = ? AND chat = ?", [.text(eventId), .text(story), .text(chat)])
        return true
    }

    func deleteNetStorySends(story: String, chat: String? = nil) {
        if let chat {
            try? db.execute("DELETE FROM net_story_sends WHERE story_id = ? AND chat = ?", [.text(story), .text(chat)])
        } else {
            try? db.execute("DELETE FROM net_story_sends WHERE story_id = ?", [.text(story)])
        }
    }

    private static func netStorySend(_ r: SQLiteDatabase.Row) -> NetStorySend {
        NetStorySend(storyId: r.text("story_id") ?? "", chat: r.text("chat") ?? "", txn: r.text("txn") ?? "", eventId: r.text("event_id"))
    }

    private static func netStoryLink(_ r: SQLiteDatabase.Row) -> NetStoryLink {
        NetStoryLink(storyId: r.text("story_id") ?? "", bridge: r.text("bridge") ?? "", chat: r.text("chat") ?? "", eventId: r.text("event_id") ?? "",
                     network: r.text("network") ?? "")
    }

    // ---------------------------------------------------------------- Mitglieder und Lesestände von Netz-Gruppen

    /// Seit wann die Mitglieder zählen (Mitglied → Zeit, 0 = von Anfang an).
    func netMemberJoins(chat: String) -> [String: Int64] {
        var out = [String: Int64]()
        for r in (try? db.query("SELECT member, joined_at FROM net_members WHERE chat = ?", [.text(chat)])) ?? [] {
            if let m = r.text("member") { out[m] = r.int("joined_at") }
        }
        return out
    }

    func setNetMemberJoins(chat: String, _ joins: [String: Int64]) {
        try? db.transaction {
            try db.execute("DELETE FROM net_members WHERE chat = ?", [.text(chat)])
            for (member, at) in joins {
                try db.execute("INSERT INTO net_members(chat, member, joined_at) VALUES(?, ?, ?)", [.text(chat), .text(member), .int(at)])
            }
        }
    }

    public func netReadMarks(chat: String) -> [NetReadMark] {
        ((try? db.query("SELECT * FROM net_read_marks WHERE chat = ?", [.text(chat)])) ?? []).map {
            NetReadMark(member: $0.text("member") ?? "", upTo: $0.int("up_to"), messageId: $0.text("message_id") ?? "", readAt: $0.int("read_at"))
        }
    }

    /// Lesestand nur nach vorn (NetReadMarks.advances); false = unverändert.
    @discardableResult
    func advanceNetReadMark(chat: String, _ mark: NetReadMark) -> Bool {
        let current = (try? db.query("SELECT up_to FROM net_read_marks WHERE chat = ? AND member = ?", [.text(chat), .text(mark.member)]))?.first?.int("up_to")
        guard NetReceiptRules.advances(current: current, time: mark.upTo) else { return false }
        try? db.execute("INSERT OR REPLACE INTO net_read_marks(chat, member, up_to, message_id, read_at) VALUES(?, ?, ?, ?, ?)",
                        [.text(chat), .text(mark.member), .int(mark.upTo), .text(mark.messageId), .int(mark.readAt)])
        return true
    }

    /// Zeit der neuesten Nachricht im Chat (für „seit wann zählt ein neues Mitglied“); 0 = keine.
    func newestMessageTime(chat: String) -> Int64 {
        (try? db.query("SELECT MAX(received_at) AS t FROM messages WHERE chat = ?", [.text(chat)]))?.first?.int("t") ?? 0
    }

    /// Eigene, noch nicht blaue Nachrichten bis [upTo] (Zeiten, neueste zuerst, höchstens [limit]).
    func netUnreadOwn(chat: String, upTo: Int64, limit: Int) -> [Int64] {
        ((try? db.query("""
            SELECT received_at FROM messages WHERE chat = ? AND outgoing = 1 AND status >= ? AND status < ? AND received_at <= ? AND deleted = 0
            ORDER BY received_at DESC LIMIT ?
            """, [.text(chat), .int(Int64(MessageStatus.sent.rawValue)), .int(Int64(MessageStatus.read.rawValue)), .int(upTo), .int(Int64(limit))])) ?? [])
            .map { $0.int("received_at") }
    }

    /// Eigene Nachrichten bis [upTo] gelesen (blau).
    func markNetOwnRead(chat: String, upTo: Int64) {
        try? db.execute("UPDATE messages SET status = ? WHERE chat = ? AND outgoing = 1 AND status >= ? AND status < ? AND received_at <= ?",
                        [.int(Int64(MessageStatus.read.rawValue)), .text(chat), .int(Int64(MessageStatus.sent.rawValue)),
                         .int(Int64(MessageStatus.read.rawValue)), .int(upTo)])
    }
}
